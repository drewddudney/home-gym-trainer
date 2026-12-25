"""A made-up GitHub on this computer, for tests of the updates. Real names and real certificate checks, but no connection leaves
the computer: `patched()` leads every address here."""
import contextlib
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import http.client
import json
import socket
import ssl
import subprocess
import threading
from unittest.mock import patch

from gym import updates

API = '/repos/%s/releases/latest' % updates.repository()
FILES = 'https://release-assets.githubusercontent.com'


class GitHub:
    """`pages`: {(host, path): (status, headers, body)}, or a function that gets the handler."""

    def __init__(self, folder):
        key, cert = folder / 'local.key', folder / 'local.pem'
        subprocess.run(['openssl', 'req', '-x509', '-nodes', '-days', '1', '-newkey', 'rsa:2048', '-keyout', str(key),
                        '-out', str(cert), '-subj', '/CN=made up', '-addext',
                        'subjectAltName=DNS:github.com,DNS:api.github.com,DNS:*.githubusercontent.com'], check=True, capture_output=True)
        self.pages, self.asked, self.trust = {}, [], ssl.create_default_context(cafile=str(cert))
        self.quiet = 3
        github = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                github.asked.append((self.headers['Host'], self.path, dict(self.headers)))
                page = github.pages.get((self.headers['Host'], self.path), (404, {}, b'{}'))
                if callable(page):
                    return page(self)
                status, headers, body = page
                self.send_response(status)
                for name, value in {'Content-Length': len(body), **headers}.items():
                    self.send_header(name, str(value))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_args):
                pass

        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.server.handle_error = lambda *_: None
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(cert, key)
        self.server.socket = tls.wrap_socket(self.server.socket, server_side=True, do_handshake_on_connect=False)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()

    def connect(self, host):
        found = http.client.HTTPSConnection(host, timeout=self.quiet, context=self.trust)
        found._create_connection = lambda _address, *more: socket.create_connection(self.server.server_address, *more)
        return found

    @contextlib.contextmanager
    def patched(self):
        with patch.object(updates, 'connect', self.connect):
            yield self

    def publish(self, app, version='0.18.0', code=38, **other):
        """A release like the real script makes it. `other` replaces values of update.json."""
        file = 'home-gym-%s.apk' % version
        told = {'format': 1, 'version': version, 'code': code, 'file': file, 'size': len(app),
                'sha256': hashlib.sha256(app).hexdigest(), 'signer': 'ab' * 32, 'motorRevision': 1, 'server': '1.1',
                'notes': ['A quieter rest page', 'The ghost follows partner sets'], **other}
        self.pages.clear()
        base = '/%s/releases/download/v%s/' % (updates.repository(), version)
        self.pages['api.github.com', API] = 200, {}, json.dumps({
            'tag_name': 'v' + version, 'name': version, 'body': 'Words for people',
            'assets': [{'name': name, 'browser_download_url': 'https://github.com' + base + name} for name in ('update.json', file)],
        }).encode()
        for name, body in (('update.json', json.dumps(told).encode()), (file, app)):
            self.pages['github.com', base + name] = 302, {'Location': FILES + '/' + name + '?signed=yes'}, b''
            self.pages[FILES[8:], '/' + name + '?signed=yes'] = 200, {}, body
        return told
