"""One-time, operator-issued GitHub App registration links."""
import hashlib
from html import escape
import json
import os
import re
import secrets
import sqlite3
import time
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen

from cryptography.fernet import Fernet
from flask import abort, request


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def issue(database, public_url, repository_url):
    repo = urlsplit(repository_url)
    if repo.scheme != "https" or repo.netloc != "github.com" or not re.fullmatch(r"/[\w.-]+/[\w.-]+", repo.path):
        raise ValueError("Invalid project repository")
    ticket = secrets.token_urlsafe(32)
    with sqlite3.connect(database) as db:
        db.execute("DELETE FROM github_setup")
        db.execute("INSERT INTO github_setup(ticket,repo,expires) VALUES(?,?,?)",
                   (digest(ticket), repository_url, int(time.time()) + 86400))
    return public_url.rstrip("/") + "/v1/oauth/setup/github/open/" + ticket


def install(app, connection, transaction):
    with app.app_context():
        connection().executescript("""
            CREATE TABLE IF NOT EXISTS github_setup(ticket TEXT PRIMARY KEY, repo TEXT NOT NULL,
                expires INTEGER NOT NULL, state TEXT, browser TEXT);
            CREATE TABLE IF NOT EXISTS github_app(id INTEGER PRIMARY KEY CHECK (id=1), settings BLOB NOT NULL);
        """)
    callback_path = "/v1/oauth/setup/github/complete"

    @app.get("/v1/oauth/setup/github/open/<ticket>")
    def setup_form(ticket):
        public = os.environ["MOBWRITER_PUBLIC_URL"].rstrip("/")
        state, browser = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        with transaction() as db:
            row = db.execute("SELECT repo FROM github_setup WHERE ticket=? AND expires>?",
                             (digest(ticket), time.time())).fetchone()
            if row is None:
                abort(410, "登记链接已过期。")
            db.execute("UPDATE github_setup SET state=?, browser=? WHERE ticket=?",
                       (digest(state), digest(browser), digest(ticket)))
        manifest = dict(name="MobWriter Blog", url=row[0], public=True, hook_attributes={"active": False},
                        default_permissions={"contents": "write"}, callback_urls=[public + "/v1/oauth/github/callback"],
                        redirect_url=public + callback_path)
        body = ('<!doctype html><html lang="zh"><meta charset="utf-8">'
                '<meta name="viewport" content="width=device-width,initial-scale=1"><title>开通 GitHub 绑定</title>'
                '<main><h1>开通 MobWriter 的 GitHub 绑定</h1><p>请使用项目所有者账号在 GitHub 确认创建应用。</p>'
                '<form action="https://github.com/settings/apps/new?' + urlencode({"state": state}) + '" method="post">'
                '<input type="hidden" name="manifest" value="' + escape(json.dumps(manifest), quote=True) + '">'
                '<button type="submit">前往 GitHub 创建应用</button></form></main></html>')
        result = app.make_response(body)
        result.set_cookie("mw_setup", browser, httponly=True, secure=True, samesite="Lax", path=callback_path)
        result.headers["Referrer-Policy"] = "no-referrer"
        result.headers["Content-Security-Policy"] = "default-src 'none'; form-action https://github.com; frame-ancestors 'none'"
        return result

    @app.get(callback_path)
    def setup_complete():
        state, browser = request.args.get("state", ""), request.cookies.get("mw_setup", "")
        code = request.args.get("code", "")
        if not re.fullmatch(r"[A-Za-z0-9_-]{8,256}", code):
            abort(400, "GitHub 没有返回登记信息。")
        with transaction() as db:
            row = db.execute("SELECT ticket,repo FROM github_setup WHERE state=? AND browser=? AND expires>?",
                             (digest(state), digest(browser), time.time())).fetchone()
            if row is None:
                abort(403, "请在打开登记页的浏览器中完成操作。")
            db.execute("UPDATE github_setup SET state=NULL,browser=NULL WHERE ticket=?", (row[0],))
        req = Request("https://api.github.com/app-manifests/" + code + "/conversions", data=b"",
                      headers={"Accept": "application/vnd.github+json", "User-Agent": "MobWriter"})
        try:
            with urlopen(req, timeout=20) as response:
                registration = json.load(response)
        except (OSError, ValueError):
            abort(502, "无法取得 GitHub 的登记结果。")
        expected_owner = urlsplit(row[1]).path.split("/")[1]
        if registration["owner"]["login"].casefold() != expected_owner.casefold():
            abort(403, "请用项目所属的 GitHub 账号登记。")
        settings = {key: registration[field] for key, field in
                    (("CLIENT_ID", "client_id"), ("CLIENT_SECRET", "client_secret"), ("APP_SLUG", "slug"))}
        encrypted = Fernet(os.environ["MOBWRITER_GRANT_KEY"]).encrypt(json.dumps(settings).encode())
        with transaction() as db:
            if not db.execute("DELETE FROM github_setup WHERE ticket=? AND expires>?", (row[0], time.time())).rowcount:
                abort(410)
            db.execute("INSERT OR REPLACE INTO github_app VALUES(1,?)", (encrypted,))
        result = app.make_response("GitHub 绑定已开通。请回到 MobWriter，打开「我的 → 绑定托管账号 → GitHub」。")
        result.delete_cookie("mw_setup", path=callback_path)
        result.headers["Referrer-Policy"] = "no-referrer"
        return result


def settings(connection):
    row = connection().execute("SELECT settings FROM github_app WHERE id=1").fetchone()
    return json.loads(Fernet(os.environ["MOBWRITER_GRANT_KEY"]).decrypt(row[0])) if row else {}


if __name__ == "__main__":
    import sys
    print(issue(os.environ.get("MOBWRITER_DATABASE", "data/mobwriter.sqlite3"),
                os.environ["MOBWRITER_PUBLIC_URL"], sys.argv[1]))
