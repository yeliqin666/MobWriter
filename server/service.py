"""MobWriter's private account and Markdown synchronization API."""
import hashlib
from html import escape
from urllib.parse import urlencode
import os
import re
import secrets
import sqlite3
import time
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path

from flask import Flask, abort, g, jsonify, request
from werkzeug.exceptions import HTTPException
from werkzeug.security import check_password_hash, generate_password_hash


def create_app(database=None):
    app = Flask(__name__)
    app.config["MAX_CONTENT_LENGTH"] = 8 * 1024 * 1024
    file = Path(database or os.environ.get("MOBWRITER_DATABASE", "data/mobwriter.sqlite3"))
    file.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with sqlite3.connect(file) as db:
        db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS users (
                id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, password TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sessions (
                digest TEXT PRIMARY KEY, owner TEXT NOT NULL REFERENCES users(id), expires INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS versions (
                seq INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL REFERENCES users(id),
                doc TEXT NOT NULL, rev INTEGER NOT NULL, kind TEXT NOT NULL,
                title TEXT NOT NULL, markdown TEXT NOT NULL, saved TEXT NOT NULL,
                UNIQUE(owner, doc, rev)
            );
            CREATE TABLE IF NOT EXISTS heads (
                owner TEXT NOT NULL, doc TEXT NOT NULL, seq INTEGER NOT NULL REFERENCES versions(seq),
                PRIMARY KEY(owner, doc)
            );
            CREATE INDEX IF NOT EXISTS head_changes ON heads(owner, seq);
            CREATE TABLE IF NOT EXISTS attempts (key TEXT PRIMARY KEY, start INTEGER NOT NULL, total INTEGER NOT NULL);
        """)

    def connection():
        if 'db' not in g:
            g.db = sqlite3.connect(file, timeout=10, isolation_level=None)
            g.db.row_factory = sqlite3.Row
            g.db.execute("PRAGMA foreign_keys=ON")
        return g.db

    @contextmanager
    def transaction():
        db = connection()
        db.execute("BEGIN IMMEDIATE")
        try:
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise

    @app.teardown_appcontext
    def close(_):
        if 'db' in g:
            g.db.close()

    @app.after_request
    def private(response):
        response.headers['Cache-Control'] = 'no-store'
        return response

    @app.errorhandler(HTTPException)
    def error(exc):
        return jsonify(error=exc.description), exc.code

    def payload():
        data = request.get_json()
        if not isinstance(data, dict):
            abort(400, "请求需要 JSON 对象。")
        return data

    def auth():
        header = request.headers.get("Authorization", "")
        if not header.startswith("Bearer ") or len(header) > 128:
            abort(401, "请登录同步账号。")
        digest = hashlib.sha256(header[7:].encode()).hexdigest()
        session = connection().execute("SELECT owner FROM sessions WHERE digest=? AND expires>?", (digest, time.time())).fetchone()
        if not session:
            abort(401, "登录已过期，请重新登录。")
        return session[0], digest

    def credentials():
        data = payload()
        username, password = data.get('username'), data.get('password')
        if not isinstance(username, str) or not re.fullmatch(r"[a-zA-Z0-9_.-]{3,64}", username):
            abort(400, "账号名需为 3 至 64 个字母、数字、点、短横线或下划线。")
        if not isinstance(password, str) or not 10 <= len(password) <= 256:
            abort(400, "密码需为 10 至 256 个字符。")
        now = int(time.time())
        # Never rely on client-supplied forwarding headers.
        key = hashlib.sha256((request.path + (request.remote_addr or "")).encode()).hexdigest()
        with transaction() as db:
            db.execute("DELETE FROM attempts WHERE start<=?", (now - 300,))
            entry = db.execute("SELECT total FROM attempts WHERE key=?", (key,)).fetchone()
            if entry and entry[0] >= 40:
                abort(429, "尝试次数过多，稍后再试。")
            db.execute("""INSERT INTO attempts VALUES(?,?,1) ON CONFLICT(key)
                          DO UPDATE SET total=total+1""", (key, now))
        return username.lower(), password

    def session_for(db, owner, username):
        token = secrets.token_urlsafe(32)
        now = int(time.time())
        db.execute("DELETE FROM sessions WHERE expires<=?", (now,))
        db.execute("INSERT INTO sessions VALUES(?,?,?)", (hashlib.sha256(token.encode()).hexdigest(), owner, now + 30 * 86400))
        return jsonify(userId=owner, username=username, token=token)

    @app.get("/")
    def landing():
        public = os.environ.get("MOBWRITER_PUBLIC_URL", "")
        if not public:
            return "MobWriter 同步服务已启动。"
        url = escape("mobwriter://connect/server?" + urlencode({"url": public}), quote=True)
        return ('<!doctype html><html lang="zh"><meta charset="utf-8">'
                '<meta name="viewport" content="width=device-width,initial-scale=1"><title>MobWriter</title>'
                '<main><h1>MobWriter</h1><p>安装 Android 测试包后，在手机上打开此链接。</p>'
                f'<p><a href="{url}">在 MobWriter 中连接此服务器</a></p></main></html>')

    @app.get("/health")
    def health():
        connection().execute("SELECT 1")
        return jsonify(status="ok")

    @app.post("/v1/accounts")
    def register():
        username, password = credentials()
        hashed = generate_password_hash(password)
        owner = str(uuid.uuid4())
        with transaction() as db:
            try:
                db.execute("INSERT INTO users VALUES(?,?,?)", (owner, username, hashed))
            except sqlite3.IntegrityError:
                abort(409, "这个账号名已经有人使用。")
            return session_for(db, owner, username), 201

    dummy_password = generate_password_hash(secrets.token_urlsafe(24))

    @app.post("/v1/sessions")
    def login():
        username, password = credentials()
        user = connection().execute("SELECT * FROM users WHERE username=?", (username,)).fetchone()
        valid = check_password_hash(user['password'] if user else dummy_password, password)
        if not user or not valid:
            abort(401, "账号名或密码错误。")
        with transaction() as db:
            return session_for(db, user['id'], username)

    @app.delete("/v1/sessions/current")
    def logout():
        _, digest = auth()
        connection().execute("DELETE FROM sessions WHERE digest=?", (digest,))
        return '', 204

    def record(row):
        return dict(id=row['doc'], revision=row['rev'], title=row['title'], kind=row['kind'],
                    updatedAt=row['saved'], markdown=row['markdown'])

    def current(db, owner, doc):
        return db.execute("""SELECT v.* FROM heads h JOIN versions v USING(seq)
                             WHERE h.owner=? AND h.doc=?""", (owner, str(doc))).fetchone()

    @app.get("/v1/documents")
    def changes():
        owner, _ = auth()
        after = request.args.get('after', '0')
        if not re.fullmatch(r"[0-9]{1,18}", after):
            abort(400, "同步位置无效。")
        rows = connection().execute("""SELECT h.seq,h.doc,v.rev FROM heads h JOIN versions v USING(seq)
                         WHERE h.owner=? AND h.seq>? ORDER BY h.seq LIMIT 65""", (owner, int(after))).fetchall()
        page = rows[:64]
        return jsonify(changes=[dict(id=r['doc'], revision=r['rev']) for r in page],
                       cursor=page[-1]['seq'] if page else int(after), more=len(rows) > len(page))

    @app.get("/v1/documents/<uuid:doc>")
    def read_document(doc):
        owner, _ = auth()
        row = current(connection(), owner, doc)
        if row is None:
            abort(404, "没有找到文稿。")
        return jsonify(record(row))

    @app.put("/v1/documents/<uuid:doc>")
    def save(doc):
        owner, _ = auth()
        data = payload()
        base, kind, title, md = (data.get(k) for k in ('baseRevision', 'kind', 'title', 'markdown'))
        if type(base) is not int or base < 0 or kind not in ('draft', 'manuscript') or not isinstance(title, str) or len(title) > 1024 or not isinstance(md, str):
            abort(400, "文稿格式无效。")
        if len(md.encode('utf-8')) > 2 * 1024 * 1024:
            abort(413, "单篇 Markdown 超过 2 MiB。")
        with transaction() as db:
            row = current(db, owner, doc)
            revision = row['rev'] if row else 0
            if row and (kind, title, md) == (row['kind'], row['title'], row['markdown']):
                return jsonify(record(row))
            if base != revision:
                if row:
                    return jsonify(record(row)), 409
                abort(409, "找不到用于修改的旧版本。")
            saved = datetime.now(timezone.utc).isoformat()
            seq = db.execute("INSERT INTO versions(owner,doc,rev,kind,title,markdown,saved) VALUES(?,?,?,?,?,?,?)",
                             (owner, str(doc), revision + 1, kind, title, md, saved)).lastrowid
            db.execute("INSERT INTO heads VALUES(?,?,?) ON CONFLICT(owner,doc) DO UPDATE SET seq=excluded.seq",
                       (owner, str(doc), seq))
            return jsonify(record(current(db, owner, doc)))
    from providers import install
    install(app, connection, transaction, auth)
    return app
