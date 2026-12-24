"""Run the same owner command printed by the installer and exercise the HTTP trust boundary."""
import http.client
import json
import re
import subprocess
import tempfile
import unittest
from urllib.parse import urlsplit

from test_household import Home


class DashboardTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.h = Home(directory.name)

    def launch(self, *command):
        self.process = subprocess.Popen(self.h.command(*command), stdout=subprocess.PIPE, text=True,
                                        stderr=subprocess.STDOUT)
        self.addCleanup(self.stop)
        link = next((line for line in self.process.stdout if line.startswith('http://127.0.0.1:') and '/#' in line), '')
        address = urlsplit(link.strip())
        self.assertEqual('127.0.0.1', address.hostname)
        self.address = address
        self.origin = 'http://' + address.netloc
        self.key = address.fragment
        self.assertTrue(bool(re.fullmatch('[-_A-Za-z0-9]{43}', self.key)))

    def stop(self):
        if self.process.poll() is None:
            self.process.terminate()
            self.process.wait(timeout=5)
        self.process.stdout.close()

    def request(self, action=None, *, path='/manage', expected=200, headers=None, **body):
        conn = http.client.HTTPConnection('127.0.0.1', self.address.port, timeout=4)
        try:
            if action:
                auth = {'Origin': self.origin, 'Authorization': 'Bearer ' + self.key,
                        'Content-Type': 'application/json', **(headers or {})}
                conn.request('POST', path, json.dumps(dict(body, action=action)), auth)
            else:
                conn.request('GET', path, headers=headers or {})
            res = conn.getresponse()
            raw = res.read()
            self.assertEqual(expected, res.status)
            self.assertEqual('no-store', res.getheader('Cache-Control'))
            self.assertIn("frame-ancestors 'none'", res.getheader('Content-Security-Policy'))
            self.assertIsNone(res.getheader('Access-Control-Allow-Origin'))
            self.assertFalse(self.key.encode() in raw)
            return json.loads(raw) if action else raw
        finally:
            conn.close()

    def test_launch_rotation_credential_visibility_and_lock(self):
        self.h.setup()
        self.launch('manage_gym.py', 'dashboard')
        for path in ('/', '/gym.css', '/gym.js'):
            self.assertFalse(b'River' in self.request(path=path))
        self.request(path='/manage', expected=404)
        self.request(path='/../household.json', expected=404)
        self.request('status', expected=401)
        self.request('open', headers={'Host': 'gym.example.org'}, expected=403)
        self.request('open', headers={'Origin': 'http://127.0.0.1'}, expected=403)
        self.request('open', headers={'Authorization': 'Bearer wrong'}, expected=401)
        opened = self.request('open')
        self.request('status', expected=401)  # The launch URL is spent.
        self.key = opened['session']
        self.request('open', expected=401)
        self.request('add', name='Sky')
        self.request('add', name='Sky', expected=400)
        state = self.request('slots', bike=['Sky', 'River'], tonal=['Kai', None])['state']
        sky = next(p for p in state['people'] if p['name'] == 'Sky')
        self.assertEqual(0, sky['bikeSlot'])
        self.assertIsNone(sky['tonalSlot'])
        reply = self.request('phone', owner=sky['key'], label='Sky phone', read=['River'])
        token = reply['token']
        grant, = reply['state']['access']
        self.assertNotIn('digest', grant)
        self.assertFalse(token in json.dumps(reply['state']))
        with self.h.running():
            self.assertEqual(200, self.h.get('/v1/me', token)[0])
            self.assertEqual(404, self.h.get('/manage', token)[0])
            self.assertEqual(401, self.h.get('/v1/me', self.key)[0])
            self.request('revoke', id=grant['id'], headers={'Authorization': 'Bearer ' + token}, expected=401)
            self.request('revoke', id=grant['id'])
            self.assertEqual(401, self.h.get('/v1/me', token)[0])
        issued = self.request('bike', label='Garage', read=['Sky'])
        self.assertFalse(issued['code'] in json.dumps(issued['state']))
        self.assertIsNone(self.request('cancel')['state']['pairing'])
        self.assertEqual([], self.request('status')['state']['access'])
        self.request('lock')
        self.assertEqual(0, self.process.wait(timeout=5))
        for path in self.h.data.rglob('*'):
            if path.is_file():
                raw = path.read_bytes()
                self.assertFalse(any(value.encode() in raw for value in (self.key, self.address.fragment, token)), path)

    def test_single_command_setup_lock_keeps_both_services_running(self):
        h = self.h
        self.launch('setup_server.py', '--person', 'Lee', '--time-zone', 'UTC', '--port', str(h.trainer),
                    '--companion-port', str(h.mobile), '--dashboard')
        self.key = self.request('open')['session']
        self.request('add', name='Sid')
        token = self.request('phone', owner='Sid')['token']
        self.request('lock')
        self.assertEqual(204, h.get('/generate_204', trainer=True)[0])
        self.assertEqual(['Sid'], [row['name'] for row in h.get('/v1/me', token)[1]['profiles']])
        self.assertEqual(200, h.get('/v1/status', token)[0])
        self.process.terminate()
        self.assertEqual(0, self.process.wait(timeout=8))
