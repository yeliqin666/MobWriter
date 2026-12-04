import json
import io
import os
import sqlite3
import tempfile
import threading
import unittest
import uuid
from html import unescape
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from cryptography.fernet import Fernet
from service import create_app
from werkzeug.security import generate_password_hash


class ServiceTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.database = folder.name + "/test.db"
        self.client = create_app(self.database).test_client()
        login = self.client.post("/v1/accounts", json=dict(username="writer", password=uuid.uuid4().hex))
        self.assertEqual(login.status_code, 201)
        self.auth = {"Authorization": "Bearer " + login.json["token"]}

    def test_operator_registration_enables_github_binding(self):
        from github_setup import issue
        import re
        with patch.dict(os.environ, {
            "MOBWRITER_PUBLIC_URL": "https://localhost",
            "MOBWRITER_GRANT_KEY": Fernet.generate_key().decode(),
            "MOBWRITER_GITHUB_CLIENT_ID": "", "MOBWRITER_GITHUB_CLIENT_SECRET": "",
        }):
            link = issue(self.database, "https://localhost", "https://github.com/example/project")
            form = self.client.get(link)
            self.assertEqual(form.status_code, 200)
            manifest = json.loads(unescape(re.search(r'name="manifest" value="([^"]+)"', form.text)[1]))
            self.assertEqual(manifest["name"], "MobWriter")
            self.assertEqual(manifest["url"], "https://github.com/example/project")
            self.assertNotIn("hook_attributes", manifest)
            state = re.search(r"apps/new\?state=([A-Za-z0-9_-]+)", form.text)[1]
            callback = "https://localhost/v1/oauth/setup/github/complete"
            query = {"state": state, "code": uuid.uuid4().hex}
            self.assertEqual(self.client.application.test_client().get(callback, query_string=query).status_code, 403)
            result = {"owner": {"login": "example"}, "client_id": "test-id", "slug": "test-app",
                      "client_secret": uuid.uuid4().hex}
            with patch("github_setup.urlopen", return_value=io.BytesIO(json.dumps(result).encode())):
                self.assertEqual(self.client.get(callback, query_string=query).status_code, 200)
            self.assertEqual(self.client.get(link).status_code, 410)
            start = self.client.post("/v1/providers/github", headers=self.auth)
            self.assertEqual(start.status_code, 200)
            authorize = self.client.get(start.json["url"])
            target = urlsplit(authorize.location)
            self.assertEqual((target.hostname, target.path), ("github.com", "/login/oauth/authorize"))
            self.assertEqual(parse_qs(target.query)["client_id"], ["test-id"])

    def test_register_then_login(self):
        details = dict(username="new_writer", password=uuid.uuid4().hex)
        created = self.client.post("/v1/accounts", json={**details, "createSession": False})
        self.assertEqual(created.status_code, 201)
        self.assertEqual(created.json, {"username": "new_writer"})
        self.assertEqual(self.client.get("/v1/documents").status_code, 401)
        login = self.client.post("/v1/sessions", json=details)
        self.assertEqual(login.status_code, 200)
        auth = {"Authorization": "Bearer " + login.json["token"]}
        self.assertEqual(self.client.get("/v1/documents", headers=auth).status_code, 200)

    def test_profile_nickname_avatar_and_username_change_limit(self):
        auth = self.auth
        updated = self.client.patch("/v1/profile", headers=auth, json={"nickname": "笔友", "avatar": "data:image/png;base64,AAAA"})
        self.assertEqual(updated.status_code, 200)
        self.assertEqual(updated.json["nickname"], "笔友")
        self.assertEqual(updated.json["avatar"], "data:image/png;base64,AAAA")
        fetched = self.client.get("/v1/profile", headers=auth)
        self.assertEqual(fetched.status_code, 200)
        self.assertEqual(fetched.json["nickname"], "笔友")
        # Username may be changed at most once per year; a second change within the year is rejected.
        first = self.client.patch("/v1/profile", headers=auth, json={"username": "writer_two"})
        self.assertEqual(first.status_code, 200)
        second = self.client.patch("/v1/profile", headers=auth, json={"username": "writer_three"})
        self.assertEqual(second.status_code, 409)

    def test_unchanged_username_after_a_rename_does_not_hit_the_year_limit(self):
        auth = self.auth
        renamed = self.client.patch("/v1/profile", headers=auth, json={"username": "writer_two"})
        self.assertEqual(renamed.status_code, 200)
        # Nickname-only save that also echoes the current username must succeed.
        saved = self.client.patch(
            "/v1/profile",
            headers=auth,
            json={"username": "writer_two", "nickname": "只改昵称"},
        )
        self.assertEqual(saved.status_code, 200)
        self.assertEqual(saved.json["username"], "writer_two")
        self.assertEqual(saved.json["nickname"], "只改昵称")
        fetched = self.client.get("/v1/profile", headers=auth)
        self.assertEqual(fetched.json["nickname"], "只改昵称")
        blocked = self.client.patch("/v1/profile", headers=auth, json={"username": "writer_three"})
        self.assertEqual(blocked.status_code, 409)

    def test_register_allows_a_leading_digit_and_login_keeps_legacy_names(self):
        created = self.client.post("/v1/accounts", json={"username": "1writer", "password": "abcdefgh", "createSession": False})
        self.assertEqual(created.status_code, 201)
        self.assertEqual(created.json["username"], "1writer")
        dotted = self.client.post("/v1/accounts", json={"username": "new.writer", "password": "abcdefgh"})
        self.assertEqual(dotted.status_code, 400)
        password = "legacy-pass"
        with sqlite3.connect(self.database) as db:
            db.execute(
                "INSERT INTO users(id, username, password) VALUES(?,?,?)",
                ("legacy-user", "new.writer", generate_password_hash(password)),
            )
        login = self.client.post("/v1/sessions", json={"username": "new.writer", "password": password})
        self.assertEqual(login.status_code, 200)
        self.assertEqual(login.json["username"], "new.writer")
        renamed = self.client.patch(
            "/v1/profile",
            headers={"Authorization": "Bearer " + login.json["token"]},
            json={"username": "2writer"},
        )
        self.assertEqual(renamed.status_code, 200)
        self.assertEqual(renamed.json["username"], "2writer")

    def test_password_minimum_is_eight_characters(self):
        short = self.client.post("/v1/accounts", json={"username": "shorty_one", "password": "1234567"})
        self.assertEqual(short.status_code, 400)

    def test_private_utf8_and_retry(self):
        url = "/v1/documents/" + str(uuid.uuid4())
        body = dict(baseRevision=0, kind="manuscript", title="原稿", markdown="---\r\n---\r\n```mermaid\nA-->B\n```\n")
        saved = self.client.put(url, headers=self.auth, json=body)
        self.assertEqual(saved.json["markdown"], body["markdown"])
        self.assertEqual(self.client.put(url, headers=self.auth, json=body).json["revision"], 1)
        self.assertEqual(self.client.get(url).status_code, 401)
        self.assertEqual(self.client.put(url, headers=self.auth, json={**body, "markdown":"different"}).status_code, 409)
        self.assertEqual(self.client.delete("/v1/sessions/current", headers=self.auth).status_code, 204)
        self.assertEqual(self.client.get(url, headers=self.auth).status_code, 401)

    def test_revision_prune_keeps_twenty_and_the_document_head(self):
        url = "/v1/documents/" + str(uuid.uuid4())
        for revision in range(21):
            body = dict(baseRevision=revision, kind="manuscript", title="修订", markdown=f"v{revision + 1}")
            saved = self.client.put(url, headers=self.auth, json=body)
            self.assertEqual(saved.status_code, 200, saved.get_json())
            self.assertEqual(saved.json["revision"], revision + 1)
        current = self.client.get(url, headers=self.auth)
        self.assertEqual(current.status_code, 200)
        self.assertEqual(current.json["revision"], 21)
        self.assertEqual(current.json["markdown"], "v21")
        self.assertEqual(current.json["title"], "修订")
        with sqlite3.connect(self.database) as db:
            count = db.execute("SELECT COUNT(*) FROM versions").fetchone()[0]
            revs = [row[0] for row in db.execute("SELECT rev FROM versions ORDER BY rev")]
        self.assertEqual(count, 20)
        self.assertEqual(revs, list(range(2, 22)))

    def test_browser_callback_needs_confirmation_by_original_session(self):
        with patch.dict(os.environ, {
            "MOBWRITER_PUBLIC_URL": "https://localhost",
            "MOBWRITER_GITHUB_CLIENT_ID": "fixture",
            "MOBWRITER_GITHUB_CLIENT_SECRET": uuid.uuid4().hex,
            "MOBWRITER_GRANT_KEY": Fernet.generate_key().decode(),
        }):
            start = self.client.post("/v1/providers/github", headers=self.auth)
            redirect = self.client.get(start.json["url"])
            state = parse_qs(urlsplit(redirect.location).query)["state"][0]
            with patch("providers.urlopen", return_value=io.BytesIO(b'{"access_token":"fixture-grant"}')):
                completed = self.client.get("https://localhost/v1/oauth/github/callback", query_string={"state":state,"code":"fixture"})
            self.assertEqual(completed.status_code, 200)
            receipt = completed.get_data(as_text=True).split("receipt=")[1].split('"')[0]
            def linked():
                states = self.client.get("/v1/providers", headers=self.auth).json
                return next(p["linked"] for p in states if p["provider"] == "github")
            self.assertFalse(linked())
            self.assertEqual(self.client.post("/v1/oauth/finish", json={"receipt":receipt}).status_code, 401)
            self.assertEqual(self.client.post("/v1/oauth/finish", headers=self.auth, json={"receipt":receipt}).status_code, 204)
            self.assertTrue(linked())
            self.assertEqual(self.client.post("/v1/oauth/finish", headers=self.auth, json={"receipt":receipt}).status_code, 400)
            self.client.delete("/v1/providers/github", headers=self.auth)
            self.assertFalse(linked())

    def test_github_token_refresh_and_repositories(self):
        with patch.dict(os.environ, {
            "MOBWRITER_PUBLIC_URL": "https://localhost",
            "MOBWRITER_GITHUB_CLIENT_ID": "fixture-id",
            "MOBWRITER_GITHUB_CLIENT_SECRET": uuid.uuid4().hex,
            "MOBWRITER_GITHUB_APP_SLUG": "mobwriter",
            "MOBWRITER_GRANT_KEY": Fernet.generate_key().decode(),
        }):
            start = self.client.post("/v1/providers/github", headers=self.auth)
            redirect = self.client.get(start.json["url"])
            state = parse_qs(urlsplit(redirect.location).query)["state"][0]
            expired_grant = {"access_token": "old-token", "refresh_token": "ref-1", "expires_in": 1}
            with patch("providers.urlopen", return_value=io.BytesIO(json.dumps(expired_grant).encode())):
                completed = self.client.get("https://localhost/v1/oauth/github/callback", query_string={"state": state, "code": "fixture"})
            receipt = completed.get_data(as_text=True).split("receipt=")[1].split('"')[0]
            self.assertEqual(self.client.post("/v1/oauth/finish", headers=self.auth, json={"receipt": receipt}).status_code, 204)

            refreshed = {"access_token": "fresh-token", "refresh_token": "ref-2", "expires_in": 28800}
            with patch("providers.urlopen", return_value=io.BytesIO(json.dumps(refreshed).encode())):
                tok = self.client.get("/v1/providers/github/token", headers=self.auth)
            self.assertEqual(tok.status_code, 200)
            self.assertEqual(tok.json["accessToken"], "fresh-token")
            self.assertEqual(tok.json["installUrl"], "https://github.com/apps/mobwriter/installations/new")

            def fake_github_app(req, timeout=20):
                url = req.full_url
                if url.endswith("/user/installations?per_page=50"):
                    return io.BytesIO(json.dumps({"installations": [{"id": 7}]}).encode())
                if url.endswith("/user/installations/7/repositories?per_page=100"):
                    return io.BytesIO(json.dumps({"repositories": [
                        {"owner": {"login": "alice"}, "name": "notes", "default_branch": "main", "private": True, "has_pages": False, "homepage": ""},
                        {"owner": {"login": "alice"}, "name": "docs", "default_branch": "main", "private": False, "has_pages": True, "homepage": "https://docs.example.org"},
                        {"owner": {"login": "alice"}, "name": "alice.github.io", "default_branch": "main", "private": False, "has_pages": True, "homepage": ""},
                    ]}).encode())
                raise AssertionError(f"Unexpected URL: {url}")

            with patch("providers.urlopen", side_effect=fake_github_app):
                repos = self.client.get("/v1/providers/github/repositories", headers=self.auth)
            self.assertEqual(repos.status_code, 200)
            names = [r["name"] for r in repos.json["repositories"]]
            self.assertEqual(names, ["alice.github.io", "docs", "notes"])

        with patch.dict(os.environ, {
            "MOBWRITER_PUBLIC_URL": "https://localhost",
            "MOBWRITER_GITHUB_CLIENT_ID": "fixture-id",
            "MOBWRITER_GITHUB_CLIENT_SECRET": uuid.uuid4().hex,
            "MOBWRITER_GITHUB_APP_SLUG": "",
            "MOBWRITER_GRANT_KEY": Fernet.generate_key().decode(),
        }):
            start = self.client.post("/v1/providers/github", headers=self.auth)
            redirect = self.client.get(start.json["url"])
            state = parse_qs(urlsplit(redirect.location).query)["state"][0]
            grant = {"access_token": "oauth-token"}
            with patch("providers.urlopen", return_value=io.BytesIO(json.dumps(grant).encode())):
                completed = self.client.get("https://localhost/v1/oauth/github/callback", query_string={"state": state, "code": "fixture"})
            receipt = completed.get_data(as_text=True).split("receipt=")[1].split('"')[0]
            self.assertEqual(self.client.post("/v1/oauth/finish", headers=self.auth, json={"receipt": receipt}).status_code, 204)

            def fake_oauth_repos(req, timeout=20):
                if "/user/repos?" in req.full_url:
                    return io.BytesIO(json.dumps([
                        {"owner": {"login": "alice"}, "name": "blog-src", "default_branch": "main", "private": True, "has_pages": False, "homepage": ""},
                        {"owner": {"login": "alice"}, "name": "alice.github.io", "default_branch": "main", "private": False, "has_pages": True, "homepage": ""},
                    ]).encode())
                raise AssertionError(f"Unexpected URL: {req.full_url}")

            with patch("providers.urlopen", side_effect=fake_oauth_repos):
                repos = self.client.get("/v1/providers/github/repositories", headers=self.auth)
            self.assertEqual(repos.status_code, 200)
            self.assertEqual([r["name"] for r in repos.json["repositories"]], ["alice.github.io", "blog-src"])


class ProfileMigrationTests(unittest.TestCase):
    def legacy_database(self, columns=""):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        path = folder.name + "/legacy.db"
        with sqlite3.connect(path) as db:
            db.execute(
                "CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, "
                "password TEXT NOT NULL" + columns + ")"
            )
            db.execute("INSERT INTO users(id, username, password) VALUES('user-1', 'writer', 'hash')")
        # Switch journals before concurrent startup. Two processes changing a rollback
        # database to WAL can get SQLITE_BUSY immediately, without waiting out the timeout.
        with sqlite3.connect(path) as db:
            mode = db.execute("PRAGMA journal_mode=WAL").fetchone()[0]
        self.assertEqual(str(mode).lower(), "wal")
        return path

    def column_names(self, path):
        with sqlite3.connect(path) as db:
            return [row[1] for row in db.execute("PRAGMA table_info(users)")]

    def test_legacy_database_gains_profile_columns_and_keeps_rows(self):
        path = self.legacy_database()
        create_app(path)
        self.assertEqual(
            self.column_names(path),
            ["id", "username", "password", "nickname", "avatar", "username_changed_at"],
        )
        with sqlite3.connect(path) as db:
            row = db.execute("SELECT username, nickname, avatar, username_changed_at FROM users").fetchone()
        self.assertEqual(row, ("writer", "", "", 0))
        create_app(path)
        self.assertEqual(self.column_names(path)[-3:], ["nickname", "avatar", "username_changed_at"])

    def test_partial_legacy_schema_adds_only_the_missing_columns(self):
        path = self.legacy_database(", nickname TEXT NOT NULL DEFAULT ''")
        create_app(path)
        self.assertEqual(
            self.column_names(path),
            ["id", "username", "password", "nickname", "avatar", "username_changed_at"],
        )

    def test_concurrent_startups_add_legacy_profile_columns_once(self):
        path = self.legacy_database()
        real_connect = sqlite3.connect
        # Both starters pass the unlocked schema check and reach this gate before either
        # ALTER. The migration has to lock and look again; otherwise both add the column.
        gate = threading.Barrier(2)

        class GatedConnection(sqlite3.Connection):
            def execute(self, sql, parameters=()):
                outside_transaction = (
                    isinstance(sql, str) and "table_info(users)" in sql and not self.in_transaction
                )
                result = super().execute(sql, parameters)
                if outside_transaction:
                    gate.wait(timeout=5)
                return result

        def connect(database, *args, **kwargs):
            if os.path.abspath(database) == os.path.abspath(path):
                kwargs["factory"] = GatedConnection
            return real_connect(database, *args, **kwargs)

        errors = []
        started = threading.Barrier(2)

        def start():
            try:
                started.wait(timeout=5)
                create_app(path)
            except Exception as error:
                errors.append(f"{type(error).__name__}: {error}")

        with patch("service.sqlite3.connect", connect):
            threads = [threading.Thread(target=start) for _ in range(2)]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join()
        self.assertEqual(errors, [])
        self.assertIn("nickname", self.column_names(path))
        self.assertIn("avatar", self.column_names(path))
        self.assertIn("username_changed_at", self.column_names(path))
        with sqlite3.connect(path) as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM users").fetchone()[0], 1)


if __name__ == "__main__":
    unittest.main()
