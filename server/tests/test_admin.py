"""Exercise common home changes with a running trainer and no live accounts."""
import json
import tempfile
import unittest

from test_household import Home
from test_rides import ride
from trainer_client import Person, record


class ManagementTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.h = Home(folder.name)

    def test_rename_and_removal(self):
        h = self.h
        h.setup()
        token = h.admin('phone', 'Kai', '--read', 'River')
        with h.running():
            kai = Person(h, 'Kai')
            catalog = {row['id']: row for row in kai.call('/v6/api/movements')}
            ident, = record([kai], kai.workout('Press Day'), catalog)
        h.admin('edit', 'Kai', 'Kim', '--color', '#123abc')
        h.admin('add', 'Kai')
        with h.running():
            user = h.get('/v1/me', token)[1]
            person = next(p for p in user['profiles'] if p['key'] == user['user']['profile'])
            self.assertEqual(('Kim', kai.id, '#123ABC'), (person['name'], person['nativeUserId'], person['color']))
            for name, rows in (('Kim', [ident]), ('Kai', [])):
                history = Person(h, name).call('/v6/api/formatted/users/{me}/workout-summaries')
                self.assertEqual(rows, [row['id'] for row in history])
            self.assertEqual(200, h.get('/local/profiles/remove', trainer=True, method='POST',
                                        body={'nativeUserId': kai.id})[0])
            self.assertEqual(401, h.get('/v1/me', token)[0])
        with h.running():
            self.assertEqual(401, h.get('/v1/me', token)[0])
            self.assertNotIn(kai.id, json.dumps(h.get('/local/profiles', trainer=True)[1]))
            taken = dict(profileId=kai.profile, displayName='Kim', color='#123ABC', device='FICTIONAL_33')
            self.assertEqual(400, h.get('/local/homegym/v1/local/profiles', trainer=True, method='POST', body=taken)[0])

    def test_permissions_take_effect_on_current_connections(self):
        h = self.h
        h.setup()
        phone = h.admin('phone', 'Kai', '--read', 'River')
        with h.running():
            code = h.admin('bike', 'Studio', '--person', 'Kai')
            h.admin('cancel-pairing')
            body = {'code': code, 'deviceId': 'b' * 32}
            self.assertEqual(401, h.get('/v1/bike/pair', method='POST', body=body)[0])
            body['code'] = h.admin('bike', 'Studio', '--person', 'Kai')
            bike = h.get('/v1/bike/pair', method='POST', body=body)[1]['token']
            state = json.loads(h.admin('status', '--json'))
            first, second = (g['id'] for g in state['access'])
            river, kai, toni = (row['key'] for row in state['people'])
            h.admin('permissions', first, '--read', 'River', ok=False)
            h.admin('permissions', first, '--read', 'Kai', '--read', 'Toni')
            h.admin('permissions', second, '--write', 'Kai', ok=False)
            h.admin('permissions', second, '--read', 'River', '--read', 'Toni')
            self.assertEqual([river, toni], [p['key'] for p in h.get('/v1/bike', bike)[1]['profiles']])
            self.assertEqual([(kai, False), (toni, False)],
                             [(p['key'], p['canWrite']) for p in h.get('/v1/me', phone)[1]['profiles']])
            for target, expected in [(kai, 403), (toni, 200)]:
                self.assertEqual(expected, h.get('/v1/bike/rides', bike, method='PUT',
                                                  body={'items': [ride(target, 1)]})[0])
            self.assertEqual(1, h.get('/v1/rides', phone)[1]['total'])
            self.assertEqual(403, h.get(f'/v1/profiles/{river}/summary', phone)[0])
            self.assertEqual(403, h.get(f'/v1/profiles/{kai}/daily-lift/settings', phone, method='PUT',
                                        body={'settings': {'goal': 'strength'}})[0])

    def test_connect_trainer_and_phone_after_first_install(self):
        h = self.h
        h.cli('setup_server.py', '--time-zone', 'UTC', '--person', 'Kai', '--port', str(h.trainer),
              '--companion-port', str(h.mobile))
        token = h.admin('phone', 'Kai')
        with h.running():
            self.assertEqual(404, h.get('/local/homegym/v1/generate_204', trainer=True)[0])
            before = h.get('/v1/me', token)[1]
        h.admin('trainer', 'not a serial', ok=False)
        h.admin('trainer', 'FICTIONAL_33')
        h.admin('trainer', 'FICTIONAL_32', ok=False)
        h.admin('network', '--url', 'http://gym.example.net', ok=False)
        h.admin('network', '--url', 'https://gym.example.net', '--companion-port', str(h.mobile))
        with h.running():
            self.assertEqual(204, h.get('/local/homegym/v1/generate_204', trainer=True)[0])
            self.assertEqual(before, h.get('/v1/me', token, headers={'Host': 'gym.example.net'})[1])
            self.assertTrue(json.loads(h.admin('status', '--json'))['trainer'])
