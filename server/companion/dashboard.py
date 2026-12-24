"""Single-session local owner controls. Never mounted on either equipment API."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import secrets
import sqlite3
import threading
import time

FILES = Path(__file__).with_name('settings')
ASSETS = {'/': ('index.html', 'text/html'), '/gym.css': ('gym.css', 'text/css'),
          '/gym.js': ('gym.js', 'text/javascript')}
IDLE_SECONDS = 30 * 60
POLICY = ("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; "
          "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")


def _people(value, field):
    result = value.get(field, [])
    if not isinstance(result, list) or len(result) > 32 or not all(isinstance(k, str) for k in result):
        raise ValueError('Choose people from this household')
    return result


def apply(home, request):
    """The UI uses the same operations and restrictions as the local commands."""
    action = request['action']
    result = {}
    if action == 'add':
        home.add(request['name'], request.get('color'))
    elif action == 'edit':
        home.edit(request['person'], request['name'], request.get('color'))
    elif action in ('phone', 'login'):
        read_only = request.get('readOnly', False)
        if type(read_only) is not bool:
            raise ValueError('Choose how much access to allow')
        login = request.get('login') if action == 'login' else None
        if action == 'login' and not login:
            raise ValueError('Enter the Tailscale login')
        token = home.grant(request['owner'], read=_people(request, 'read'), write=_people(request, 'write'),
                           read_only=read_only, label=request.get('label'), login=login)
        if token:
            result['token'] = token
    elif action == 'bike':
        result['code'] = home.bikes.code(request['label'], _people(request, 'read'))
    elif action == 'cancel':
        home.bikes.cancel()
    elif action == 'permissions':
        home.permissions(request['id'], read=_people(request, 'read'), write=_people(request, 'write'))
    elif action == 'revoke':
        home.revoke(request['id'])
    elif action == 'slots':
        bike, tonal = request['bike'], request['tonal']
        if not isinstance(bike, list) or not isinstance(tonal, list):
            raise ValueError('Check the Watch assignments')
        home.set_slots(bike=bike, tonal=tonal)
    elif action == 'competition':
        home.bikes.competition(request['dollars'], request.get('month'))
    elif action != 'status':
        raise ValueError('Unknown action')
    return dict(result, state=home.status())


class OwnerServer(ThreadingHTTPServer):
    """Rotate the launch key at first use. A stale tab or copied link cannot open another session."""
    def __init__(self, home, port=0):
        super().__init__(('127.0.0.1', port), OwnerHandler)
        self.name = f'127.0.0.1:{self.server_port}'
        self.home = home
        self.lock = threading.Lock()
        self.opened = False
        self.closed = threading.Event()
        self.secret = secrets.token_urlsafe(32)
        self.expires = time.monotonic() + IDLE_SECONDS
        self.timeout = 0.5

    def run(self):
        with self:
            while not self.closed.is_set() and time.monotonic() < self.expires:
                self.handle_request()

    def announce(self):
        print('Open this one-time link on the server. Keep it private.')
        print(f'http://{self.name}/#{self.secret}', flush=True)
        print('Lock the page when finished. Expires after 30 minutes of inactivity.', flush=True)


class OwnerHandler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(8)

    def log_message(self, *_):
        pass

    def reply(self, code, data, mime='application/json'):
        if not isinstance(data, bytes):
            data = json.dumps(data, allow_nan=False, separators=(',', ':')).encode()
        self.send_response(code)
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Type', mime + '; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Content-Security-Policy', POLICY)
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Cross-Origin-Resource-Policy', 'same-origin')
        self.send_header('Cross-Origin-Opener-Policy', 'same-origin')
        self.send_header('X-Frame-Options', 'DENY')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.end_headers()
        self.wfile.write(data)

    def local(self):
        return self.client_address[0] == '127.0.0.1' and self.headers.get_all('Host') == [self.server.name]

    def do_GET(self):
        if not self.local() or self.path not in ASSETS:
            return self.reply(404, {})
        name, mime = ASSETS[self.path]
        self.reply(200, (FILES / name).read_bytes(), mime)

    def do_POST(self):
        server = self.server
        if (not self.local() or self.path != '/manage' or 'Transfer-Encoding' in self.headers
                or self.headers.get_all('Origin') != ['http://' + server.name]
                or self.headers.get_all('Content-Type') != ['application/json']
                or len(self.headers.get_all('Authorization', [])) != 1):
            return self.reply(403, {'error': 'Use the private dashboard link on this computer.'})
        sizes = self.headers.get_all('Content-Length', [])
        if len(sizes) != 1 or not re.fullmatch('[1-9][0-9]{0,4}', sizes[0]) or int(sizes[0]) > 16384:
            return self.reply(400, {'error': 'Invalid request size.'})
        try:
            raw = self.rfile.read(int(sizes[0]))
            if len(raw) != int(sizes[0]):
                raise ValueError()
            payload = json.loads(raw)
            if not isinstance(payload, dict) or not isinstance(payload.get('action'), str):
                raise ValueError()
        except (ValueError, RecursionError):
            return self.reply(400, {'error': 'Invalid request.'})
        try:
            with server.lock:
                status, answer = self.authorized(payload)
        except (KeyError, TypeError, sqlite3.InterfaceError, sqlite3.ProgrammingError):
            status, answer = 400, {'error': 'Check the fields and try again.'}
        except ValueError as error:
            status, answer = 400, {'error': str(error)}
        except (sqlite3.Error, OSError):
            status, answer = 503, {'error': 'Could not open the household. Check the server and refresh.'}
        self.reply(status, answer)
        if status == 200 and payload['action'] == 'lock':
            server.closed.set()

    def authorized(self, payload):
        server, action = self.server, payload['action']
        supplied = self.headers['Authorization'].encode('latin-1')
        correct_step = action != 'open' if server.opened else action == 'open'
        if (not server.secret or time.monotonic() >= server.expires or not correct_step
                or not secrets.compare_digest(supplied, ('Bearer ' + server.secret).encode())):
            return 401, {'error': 'This session has ended. Run the dashboard command again.'}
        server.expires = time.monotonic() + IDLE_SECONDS
        if action == 'open':
            state = server.home.status()
            server.opened = True
            server.secret = secrets.token_urlsafe(32)
            return 200, {'session': server.secret, 'state': state}
        if action == 'lock':
            server.secret = None
            return 200, {}
        return 200, apply(server.home, payload)


def serve(home, port=0):
    server = OwnerServer(home, port)
    server.announce()
    try:
        server.run()
    except KeyboardInterrupt:
        pass


@contextmanager
def startup_session(home):
    """The ephemeral settings listener may exit before the rest of the household."""
    server = OwnerServer(home)
    worker = threading.Thread(target=server.run, name='homegym-settings', daemon=True)
    worker.start()
    try:
        server.announce()
        yield
    finally:
        server.closed.set()
        worker.join()
