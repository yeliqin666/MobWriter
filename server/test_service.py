import io
import os
import tempfile
import unittest
import uuid
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from cryptography.fernet import Fernet
from service import create_app


class ServiceTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.client = create_app(folder.name + "/test.db").test_client()
        login = self.client.post("/v1/accounts", json=dict(username="writer", password=uuid.uuid4().hex))
        self.assertEqual(login.status_code, 201)
        self.auth = {"Authorization": "Bearer " + login.json["token"]}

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


if __name__ == "__main__":
    unittest.main()
