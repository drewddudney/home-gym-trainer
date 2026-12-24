"""Black-box acceptance for a new household, using both real HTTP entrypoints."""
import contextlib
import http.client
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import unittest

from gym import VERSION

ROOT = Path(__file__).resolve().parents[1]


def free_port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


class Home:
    def __init__(self, folder):
        self.data = Path(folder) / 'gym data'
        self.trainer = free_port()
        self.mobile = free_port()
        while self.trainer == self.mobile:
            self.mobile = free_port()
        self.log = Path(folder) / 'service.log'
        self.tls = None

    def command(self, script, *args):
        return [sys.executable, '-B', str(ROOT / script), '--data', str(self.data), *args]

    def cli(self, script, *args, ok=True):
        result = subprocess.run(self.command(script, *args), capture_output=True, text=True, timeout=25)
        if (result.returncode == 0) != ok:
            raise AssertionError(f'{script} exited {result.returncode}: {result.stderr}')
        return result.stdout.strip()

    def setup(self, *args):
        self.cli('setup_server.py', '--time-zone', 'Europe/London', '--trainer-serial', 'FICTIONAL_33',
                 '--person', 'River', '--person', 'Kai', '--person', 'Toni', '--port', str(self.trainer),
                 '--companion-port', str(self.mobile), *args)

    def admin(self, *args, **kwargs):
        return self.cli('manage_gym.py', *args, **kwargs)

    @contextlib.contextmanager
    def running(self, *args):
        trainer_only = args == ('--service', 'trainer')
        with self.log.open('ab') as log:
            process = subprocess.Popen(self.command('run_server.py', *args), stdout=log, stderr=log)
            try:
                for _ in range(300):
                    if process.poll() is not None:
                        raise AssertionError(self.log.read_text()[-1800:])
                    try:
                        if (self.get('/generate_204', trainer=True)[0] == 204 if trainer_only
                                else self.get('/v1/me')[0] == 401):
                            break
                    except OSError:
                        pass
                    time.sleep(.05)
                else:
                    raise AssertionError('The requested service did not become ready')
                yield
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=8)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
                        raise
        if process.returncode != 0:
            raise AssertionError(f'Unclean shutdown: {process.returncode}')

    def get(self, path, token=None, *, method='GET', body=None, headers=None, trainer=False, response_headers=None):
        headers = dict(headers or {})
        if token:
            headers['Authorization'] = 'Bearer ' + token
        if body is not None:
            body = json.dumps(body)
            headers['Content-Type'] = 'application/json'
        port = self.trainer if trainer else self.mobile
        if self.tls and not trainer:
            conn = http.client.HTTPSConnection('127.0.0.1', port, timeout=8, context=self.tls)
        else:
            conn = http.client.HTTPConnection('127.0.0.1', port, timeout=8)
        try:
            conn.request(method, path, body, headers)
            response = conn.getresponse()
            if response_headers is not None:
                response_headers.extend(response.getheaders())
            raw = response.read()
            return response.status, json.loads(raw) if raw else {}
        finally:
            conn.close()


class InstallationTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Home(temp.name)

    def test_separate_services_keep_their_own_lifetimes_and_household(self):
        h = self.home
        h.setup()
        with h.running('--service', 'trainer'):
            code, first = h.get('/local/homegym/v1/local/profiles', trainer=True)
            self.assertEqual(200, code)
            self.assertEqual(3, len(first['profiles']))
            token = h.admin('phone', 'River')
            with h.running('--service', 'companion'):
                self.assertTrue(h.get('/v1/health', token)[1]['backend'])
                h.admin('slots', '--trainer', 'Kai', 'River')
                self.assertEqual(1, h.get('/v1/me', token)[1]['profiles'][0]['tonalSlot'])
            # The trainer serves its own profiles and saved slots across a mobile restart.
            second = h.get('/local/profiles', trainer=True)[1]
            self.assertEqual(1, second['profiles'][0]['tonalSlot'])
            self.assertEqual(409, h.get('/local/profiles', trainer=True, method='POST',
                                       headers={'X-HomeGym-Target': 'wrong-household'},
                                       body={'displayName': 'Wrong home'})[0])
            self.assertEqual(second, h.get('/local/profiles', trainer=True)[1])
        with h.running('--service', 'companion'):
            self.assertFalse(h.get('/v1/status', token)[1]['ok'])
            self.assertEqual('River', h.get('/v1/me', token)[1]['profiles'][0]['name'])
            with h.running('--service', 'trainer'):
                status = h.get('/v1/status', token)[1]
                self.assertTrue(status['ok'])
                self.assertEqual(VERSION, status['backend']['engine'])
        # A corrupt mobile registry must not cause an inferred slot or prevent a local save.
        (h.data / 'private/companion/home.sqlite3').write_bytes(b'broken')
        with h.running('--service', 'trainer'):
            self.assertEqual(first, h.get('/local/homegym/v1/local/profiles', trainer=True)[1])

    def test_real_install_restart_and_access_boundary(self):
        h = self.home
        h.setup('--url', 'https://gym.example.org/family')
        issued = h.admin('phone', 'River', '--read', 'Kai')
        self.assertTrue(issued.startswith('hgc_'))
        with h.running():
            self.assertEqual(401, h.get('/v1/me', headers={'Tailscale-User-Login': 'attacker'})[0])
            self.assertEqual(421, h.get('/v1/me', issued, headers={'Host': 'another.example.org'})[0])
            self.assertEqual(403, h.get('/v1/me', issued, headers={'Origin': 'https://gym.example.org'})[0])
            self.assertEqual(404, h.get('/local/profiles', issued)[0])
            code, account = h.get('/v1/me', issued, headers={'Host': 'gym.example.org'})
            self.assertEqual(200, code)
            self.assertEqual('token', account['user']['via'])
            a, b = account['profiles']
            self.assertEqual([('River', True), ('Kai', False)], [(p['name'], p['canWrite']) for p in (a, b)])
            self.assertEqual(account['user']['profile'], a['key'])
            self.assertNotEqual(a['nativeUserId'], b['nativeUserId'])
            self.assertEqual(200, h.get('/v1/status', issued)[0])
            self.assertTrue(h.get('/v1/health', issued)[1]['backend'])
            for p in (a, b):
                for route in ('summary', 'activities', 'custom-workouts', 'daily-lift', 'daily-lift/settings'):
                    self.assertEqual(200, h.get(f"/v1/profiles/{p['key']}/{route}", issued)[0], route)
            for p, code in [(a, 200), (b, 403)]:
                self.assertEqual(code, h.get(f"/v1/profiles/{p['key']}/daily-lift/settings", issued,
                                             method='PUT', body={'settings': {'goal': 'strength'}})[0])
        h.cli('setup_server.py', '--person', 'New', '--time-zone', 'UTC', ok=False)
        with h.running():
            self.assertEqual(account, h.get('/v1/me', issued)[1])
            info = json.loads(h.admin('status', '--json'))
            self.assertEqual(3, len(info['people']))
            self.assertEqual('https://gym.example.org/family', info['url'])
            h.admin('revoke', info['access'][0]['id'])
            self.assertEqual(401, h.get('/v1/me', issued)[0])
        for path in (h.log, *h.data.rglob('*')):
            if path.is_file():
                self.assertFalse(issued.encode() in path.read_bytes(), path)
        self.assertEqual(0, os.stat(h.data).st_mode & 0o077)

    def test_phone_access_comes_later(self):
        h = self.home
        h.cli('setup_server.py', '--trainer-only', '--person', 'Casey', '--time-zone', 'UTC', '--port', str(h.trainer))
        h.admin('trainer', 'FICTIONAL_35')
        h.admin('add', 'Robin')
        h.admin('edit', 'Robin', 'Robyn')
        self.assertIn('Robyn', h.admin('status'))
        for refused in (('phone', 'Casey'), ('bike', 'Studio', '--all'), ('network', '--url', 'https://gym.example.org')):
            h.admin(*refused, ok=False)
        why = subprocess.run(h.command('manage_gym.py', 'phone', 'Casey'), capture_output=True, text=True).stderr
        self.assertIn('--upgrade', why)
        original = (h.data / 'household.json').read_bytes()
        h.cli('setup_server.py', '--upgrade', '--companion-port', str(h.mobile))
        token = h.admin('phone', 'Casey')
        with h.running():
            self.assertEqual('Casey', h.get('/v1/me', token)[1]['profiles'][0]['name'])
        self.assertEqual('FICTIONAL_35', json.loads(original)['trainerSerial'])
        self.assertEqual(original, (h.data / 'household.json').read_bytes())

    def test_private_https_and_independent_households(self):
        h = self.home
        key = h.data.parent / 'local.key'
        cert = h.data.parent / 'local.pem'
        subprocess.run(['openssl', 'req', '-x509', '-nodes', '-days', '1', '-newkey', 'rsa:2048',
                        '-keyout', str(key), '-out', str(cert), '-subj', '/CN=localhost',
                        '-addext', 'subjectAltName=IP:127.0.0.1'], check=True, capture_output=True)
        h.setup('--url', f'https://127.0.0.1:{h.mobile}', '--bind', '127.0.0.1', '--key', str(key),
                '--cert', str(cert))
        h.tls = ssl.create_default_context(cafile=str(cert))
        first = h.admin('phone', 'River')
        with tempfile.TemporaryDirectory() as temp:
            other = Home(temp)
            other.setup()
            second = other.admin('phone', 'River')
            with h.running(), other.running():
                self.assertEqual(401, h.get('/v1/me', second)[0])
                self.assertEqual(401, other.get('/v1/me', first)[0])
                p = h.get('/v1/me', first)[1]['profiles'][0]
                q = other.get('/v1/me', second)[1]['profiles'][0]
                self.assertNotEqual(p['key'], q['key'])
                self.assertNotEqual(p['nativeUserId'], q['nativeUserId'])
                self.assertEqual(404, h.get(f"/v1/profiles/{q['key']}/activities", first)[0])
                self.assertEqual(200, h.get(f"/v1/profiles/{p['key']}/activities", first)[0])

    def test_private_data_never_goes_into_the_repository(self):
        """git would offer it for a commit."""
        for place in (ROOT / 'never', ROOT.parent / 'a' / 'b', ROOT.parent, Path(self.home.data.parent) / 'link' / 'c'):
            self.home.data = place
            if place.parent.name == 'link':
                place.parent.symlink_to(ROOT.parent)
            for more in ((), ('--trainer-only',)):
                result = subprocess.run(self.home.command('setup_server.py', '--time-zone', 'UTC', '--person', 'River', *more),
                                        capture_output=True, text=True, timeout=25)
                self.assertEqual(2, result.returncode)
                self.assertIn('outside this repository', result.stderr)
        self.assertFalse(any((ROOT.parent / name).exists() for name in ('server/never', 'a', 'c')))

    def test_invalid_options_leave_no_household(self):
        h = self.home
        for extra in (['--url', 'http://gym.example.org'], ['--url', 'https://user@gym.example.org'],
                      ['--url', 'https://gym.example.org/../private'], ['--person', 'river'],
                      ['--person', 'Ｒｉｖｅｒ'], ['--person', 'Rıver'],
                      ['--companion-port', str(h.trainer)], ['--bind', '0.0.0.0']):
            h.cli('setup_server.py', '--time-zone', 'UTC', '--port', str(h.trainer), '--person', 'River',
                  *extra, ok=False)
            self.assertFalse(h.data.exists())
