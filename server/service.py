"""MobWriter's private account and Markdown synchronization API."""
import hashlib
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

# Revisions retained per document; older revisions are pruned after each save to keep the table bounded.
VERSIONS_PER_DOCUMENT = 20
# New accounts and renames: a letter, digit, or underscore, then only those characters.
NEW_USERNAME = re.compile(r"[A-Za-z0-9_]{3,64}")
# Login keeps the previous alphabet so names such as "new.writer" still sign in.
LEGACY_USERNAME = re.compile(r"[A-Za-z0-9_.-]{3,64}")
NEW_USERNAME_ERROR = "账号名需以字母、数字或下划线组成，共 3 至 64 位。"
LEGACY_USERNAME_ERROR = "账号名需为 3 至 64 个字母、数字、点、短横线或下划线。"


def create_app(database=None):
    app = Flask(__name__)
    app.config["MAX_CONTENT_LENGTH"] = 8 * 1024 * 1024
    file = Path(database or os.environ.get("MOBWRITER_DATABASE", "data/mobwriter.sqlite3"))
    file.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with sqlite3.connect(file, timeout=10) as db:
        db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS users (
                id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, password TEXT NOT NULL,
                nickname TEXT NOT NULL DEFAULT '', avatar TEXT NOT NULL DEFAULT '',
                username_changed_at INTEGER NOT NULL DEFAULT 0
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
        # Existing databases predate the profile columns. Read first so an already
        # migrated file does not take a writer lock at startup. When any column is
        # missing, hold a reserved lock across a second check and the ALTER so two
        # processes opening one old file cannot both add the same column.
        profile_columns = (
            ("nickname", "ALTER TABLE users ADD COLUMN nickname TEXT NOT NULL DEFAULT ''"),
            ("avatar", "ALTER TABLE users ADD COLUMN avatar TEXT NOT NULL DEFAULT ''"),
            ("username_changed_at", "ALTER TABLE users ADD COLUMN username_changed_at INTEGER NOT NULL DEFAULT 0"),
        )

        def missing_profile_columns():
            existing = {row[1] for row in db.execute("PRAGMA table_info(users)").fetchall()}
            return [ddl for column, ddl in profile_columns if column not in existing]

        if missing_profile_columns():
            db.execute("BEGIN IMMEDIATE")
            try:
                for ddl in missing_profile_columns():
                    db.execute(ddl)
                db.commit()
            except BaseException:
                db.rollback()
                raise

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

    def credentials(username_rule, username_error):
        data = payload()
        username, password = data.get('username'), data.get('password')
        if not isinstance(username, str) or not username_rule.fullmatch(username):
            abort(400, username_error)
        if not isinstance(password, str) or not 8 <= len(password) <= 256:
            abort(400, "密码需为 8 至 256 个字符。")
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
        row = db.execute("SELECT username, nickname, avatar FROM users WHERE id=?", (owner,)).fetchone()
        return jsonify(userId=owner, username=username, nickname=row['nickname'], avatar=row['avatar'], token=token)

    def profile_payload(row):
        return dict(userId=row['id'], username=row['username'], nickname=row['nickname'], avatar=row['avatar'])

    @app.get("/v1/profile")
    def profile_get():
        owner, _ = auth()
        row = connection().execute("SELECT id, username, nickname, avatar FROM users WHERE id=?", (owner,)).fetchone()
        if not row:
            abort(404, "账号不存在。")
        return jsonify(profile_payload(row))

    @app.patch("/v1/profile")
    def profile_update():
        owner, _ = auth()
        data = payload()
        nickname = data.get('nickname')
        avatar = data.get('avatar')
        new_username = data.get('username')
        db = connection()
        if nickname is not None:
            if not isinstance(nickname, str) or len(nickname) > 40:
                abort(400, "昵称需为 40 个字符以内。")
            nickname = nickname.strip()
        if avatar is not None:
            if not isinstance(avatar, str) or len(avatar.encode('utf-8')) > 256 * 1024:
                abort(400, "头像过大，请选择较小的图片。")
            if avatar and not avatar.startswith("data:image/"):
                abort(400, "头像格式无效。")
        change_username = isinstance(new_username, str) and new_username.strip()
        if change_username:
            new_username = new_username.strip().lower()
        with transaction() as tx:
            if change_username:
                current = tx.execute("SELECT username, username_changed_at FROM users WHERE id=?", (owner,)).fetchone()
                if not current:
                    abort(404, "账号不存在。")
                # An unchanged name is not a rename. Skip the yearly limit so nickname
                # and avatar saves can still send the current username.
                if new_username == current['username']:
                    change_username = False
                else:
                    if not NEW_USERNAME.fullmatch(new_username):
                        abort(400, NEW_USERNAME_ERROR)
                    year_ago = int(time.time()) - 365 * 86400
                    if current['username_changed_at'] >= year_ago:
                        abort(409, "账号名一年内只能修改一次。")
                    clash = tx.execute("SELECT id FROM users WHERE username=?", (new_username,)).fetchone()
                    if clash:
                        abort(409, "这个账号名已经有人使用。")
            sets, values = [], []
            if nickname is not None:
                sets.append("nickname=?"); values.append(nickname)
            if avatar is not None:
                sets.append("avatar=?"); values.append(avatar)
            if change_username:
                sets.append("username=?"); values.append(new_username)
                sets.append("username_changed_at=?"); values.append(int(time.time()))
            if sets:
                values.append(owner)
                tx.execute("UPDATE users SET " + ", ".join(sets) + " WHERE id=?", values)
            row = tx.execute("SELECT id, username, nickname, avatar FROM users WHERE id=?", (owner,)).fetchone()
        return jsonify(profile_payload(row))

    @app.get("/")
    def landing():
        return "MobWriter 账号服务已启动。"

    @app.get("/health")
    def health():
        connection().execute("SELECT 1")
        return jsonify(status="ok")

    @app.post("/v1/accounts")
    def register():
        username, password = credentials(NEW_USERNAME, NEW_USERNAME_ERROR)
        hashed = generate_password_hash(password)
        owner = str(uuid.uuid4())
        with transaction() as db:
            try:
                db.execute("INSERT INTO users(id, username, password) VALUES(?,?,?)", (owner, username, hashed))
            except sqlite3.IntegrityError:
                abort(409, "这个账号名已经有人使用。")
            if payload().get("createSession") is False:
                return jsonify(username=username), 201
            return session_for(db, owner, username), 201

    dummy_password = generate_password_hash(secrets.token_urlsafe(24))

    @app.post("/v1/sessions")
    def login():
        username, password = credentials(LEGACY_USERNAME, LEGACY_USERNAME_ERROR)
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
            # Keep only the most recent revisions per document; old revisions are never read back through heads.
            # Nest the SELECT so SQLite does not refuse to modify versions from a subquery on the same table.
            db.execute("""DELETE FROM versions WHERE owner=? AND doc=? AND seq NOT IN (
                             SELECT seq FROM (
                                 SELECT seq FROM versions WHERE owner=? AND doc=? ORDER BY rev DESC LIMIT ?
                             ) AS kept
                         )""", (owner, str(doc), owner, str(doc), VERSIONS_PER_DOCUMENT))
            return jsonify(record(current(db, owner, doc)))
    from providers import install
    install(app, connection, transaction, auth)
    return app
