"""Browser-based authorizations are linked to a signed-in MobWriter account."""
import base64
import hashlib
import json
import os
import re
import secrets
import time
from urllib.error import URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen

from cryptography.fernet import Fernet
from flask import abort, jsonify, redirect, request

PROVIDERS = {
    'github': ('https://github.com/login/oauth/authorize', 'https://github.com/login/oauth/access_token'),
    'cloudflare': ('https://dash.cloudflare.com/oauth2/auth', 'https://dash.cloudflare.com/oauth2/token'),
    'vercel': ('https://vercel.com/integrations/', 'https://api.vercel.com/v2/oauth/access_token'),
}


def install(app, connection, transaction, auth):
    with app.app_context():
        connection().executescript("""
            CREATE TABLE IF NOT EXISTS grants(owner TEXT NOT NULL, provider TEXT NOT NULL,
                secret BLOB NOT NULL, PRIMARY KEY(owner,provider));
            CREATE TABLE IF NOT EXISTS pending_grants(receipt TEXT PRIMARY KEY, session TEXT NOT NULL,
                provider TEXT NOT NULL, secret BLOB NOT NULL, expires INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS oauth_flow(ticket TEXT PRIMARY KEY, state TEXT UNIQUE NOT NULL,
                owner TEXT NOT NULL, session TEXT NOT NULL, provider TEXT NOT NULL, verifier TEXT NOT NULL,
                expires INTEGER NOT NULL, opened INTEGER NOT NULL DEFAULT 0);
        """)

    import github_setup
    github_setup.install(app, connection, transaction)

    def config(provider):
        if provider not in PROVIDERS:
            abort(404)
        prefix = 'MOBWRITER_' + provider.upper() + '_'
        options = {k: os.environ.get(prefix + k, '') for k in ('CLIENT_ID', 'CLIENT_SECRET', 'SCOPE', 'SLUG', 'APP_SLUG')}
        if provider == 'github' and not (options['CLIENT_ID'] and options['CLIENT_SECRET']):
            options.update(github_setup.settings(connection))
        return options

    def base():
        return os.environ.get('MOBWRITER_PUBLIC_URL', '').rstrip('/')

    def enabled(provider):
        opts = config(provider)
        return bool(urlsplit(base()).scheme == 'https' and os.environ.get('MOBWRITER_GRANT_KEY') and
                    opts['CLIENT_ID'] and opts['CLIENT_SECRET'] and
                    (provider != 'vercel' or re.fullmatch(r'[a-z0-9-]+', opts['SLUG'])) and
                    (provider != 'cloudflare' or opts['SCOPE']))

    def callback(provider):
        return base() + '/v1/oauth/' + provider + '/callback'

    @app.get('/v1/providers')
    def providers():
        owner, _ = auth()
        linked = {r[0] for r in connection().execute('SELECT provider FROM grants WHERE owner=?', (owner,))}
        return jsonify([dict(provider=p, available=enabled(p), linked=p in linked) for p in PROVIDERS])

    @app.post('/v1/providers/<provider>')
    def start(provider):
        owner, session = auth()
        if not enabled(provider):
            abort(503, '测试服务器尚未配置这个平台的授权应用。')
        ticket, state, verifier = (secrets.token_urlsafe(32) for _ in range(3))
        with transaction() as db:
            db.execute('DELETE FROM oauth_flow WHERE expires<=? OR (session=? AND provider=?)', (time.time(), session, provider))
            db.execute('INSERT INTO oauth_flow VALUES(?,?,?,?,?,?,?,0)',
                       (ticket, state, owner, session, provider, verifier, int(time.time()) + 600))
        return jsonify(url=base() + '/v1/oauth/start/' + ticket)

    @app.get('/v1/oauth/start/<ticket>')
    def authorize(ticket):
        with transaction() as db:
            flow = db.execute('SELECT * FROM oauth_flow WHERE ticket=? AND opened=0 AND expires>?', (ticket, time.time())).fetchone()
            if not flow:
                abort(400, '授权链接已失效，请回到 MobWriter 重试。')
            db.execute('UPDATE oauth_flow SET opened=1 WHERE ticket=?', (ticket,))
        p = flow['provider']
        opts = config(p)
        url = PROVIDERS[p][0]
        params = dict(state=flow['state'])
        if p == 'vercel':
            url += opts['SLUG'] + '/new'
        else:
            params.update(client_id=opts['CLIENT_ID'], redirect_uri=callback(p), response_type='code')
            if p != 'github' or not opts['APP_SLUG']:
                params['scope'] = opts['SCOPE'] or 'public_repo'
            if p == 'github':
                challenge = hashlib.sha256(flow['verifier'].encode()).digest()
                params.update(code_challenge=base64.urlsafe_b64encode(challenge).decode().rstrip('='), code_challenge_method='S256')
        result = redirect(url + '?' + urlencode(params))
        result.set_cookie('mw_oauth_' + p, ticket, secure=True, httponly=True, samesite='Lax', max_age=600,
                          path=urlsplit(callback(p)).path)
        result.headers['Referrer-Policy'] = 'no-referrer'
        return result

    @app.get('/v1/oauth/<provider>/callback')
    def finish(provider):
        opts = config(provider)
        with transaction() as db:
            row = db.execute("""SELECT f.* FROM oauth_flow f JOIN sessions s ON s.digest=f.session
                WHERE state=? AND ticket=? AND provider=? AND opened=1 AND f.expires>? AND s.expires>?""",
                (request.args.get('state'), request.cookies.get('mw_oauth_' + provider), provider, time.time(), time.time())).fetchone()
            if not row:
                abort(400, '授权已失效，请从 MobWriter 重新打开。')
            db.execute('DELETE FROM oauth_flow WHERE ticket=?', (row['ticket'],))
        code = request.args.get('code')
        if not code:
            return '授权已取消。可以返回 MobWriter。', 400
        data = dict(client_id=opts['CLIENT_ID'], client_secret=opts['CLIENT_SECRET'], code=code,
                    grant_type='authorization_code', redirect_uri=callback(provider))
        if provider == 'github':
            data['code_verifier'] = row['verifier']
        req = Request(PROVIDERS[provider][1], data=urlencode(data).encode(), headers={'Accept': 'application/json'})
        try:
            with urlopen(req, timeout=20) as response:
                grant = json.load(response)
            if not isinstance(grant.get('access_token'), str) or not grant['access_token']:
                abort(400, '平台未授予访问权限，请重试。')
        except (URLError, ValueError):
            abort(502, '平台授权失败，请返回 MobWriter 重试。')
        encrypted = Fernet(os.environ['MOBWRITER_GRANT_KEY']).encrypt(json.dumps(grant).encode())
        receipt = secrets.token_urlsafe(32)
        with transaction() as db:
            db.execute('DELETE FROM pending_grants WHERE expires<=?', (time.time(),))
            db.execute('INSERT INTO pending_grants VALUES(?,?,?,?,?)',
                       (hashlib.sha256(receipt.encode()).hexdigest(), row['session'], provider, encrypted, int(time.time()) + 300))
        # Only the signed-in app on the returning device can complete this handoff.
        result = app.make_response(
            '<!doctype html><html lang="zh"><meta charset="utf-8">'
            '<meta name="viewport" content="width=device-width,initial-scale=1">'
            '<title>返回 MobWriter</title><p>授权完成，请返回 MobWriter。</p>'
            '<a id="finish" href="mobwriter://oauth/finish?receipt=' + receipt +
            '">返回 MobWriter 完成绑定</a>'
            '<script>location.replace(document.getElementById("finish").href)</script></html>'
        )
        result.headers['Referrer-Policy'] = 'no-referrer'
        return result

    @app.post('/v1/oauth/finish')
    def confirm():
        owner, session = auth()
        data = request.get_json()
        receipt = data.get('receipt') if isinstance(data, dict) else None
        if not isinstance(receipt, str) or len(receipt) != 43:
            abort(400)
        digest = hashlib.sha256(receipt.encode()).hexdigest()
        with transaction() as db:
            grant = db.execute('SELECT * FROM pending_grants WHERE receipt=? AND session=? AND expires>?',
                               (digest, session, time.time())).fetchone()
            if not grant:
                abort(400, '请在开始授权的 MobWriter 账号中重试。')
            db.execute('DELETE FROM pending_grants WHERE receipt=?', (digest,))
            db.execute('INSERT OR REPLACE INTO grants VALUES(?,?,?)', (owner, grant['provider'], grant['secret']))
        return '', 204

    @app.delete('/v1/providers/<provider>')
    def disconnect(provider):
        owner, _ = auth()
        config(provider)
        with transaction() as db:
            db.execute('DELETE FROM pending_grants WHERE provider=? AND session IN (SELECT digest FROM sessions WHERE owner=?)', (provider, owner))
            db.execute('DELETE FROM grants WHERE owner=? AND provider=?', (owner, provider))
            db.execute('DELETE FROM oauth_flow WHERE owner=? AND provider=?', (owner, provider))
        return '', 204
