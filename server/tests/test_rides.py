"""Exercise the bike-to-server-to-phone path on a real empty household with no physical devices."""
import concurrent.futures
import json
import tempfile
import unittest

from test_household import Home


def ride(key, number, **edits):
    return {'id': f'ride-{number:03}', 'rider': key, 'completedAtMs': 1738108800123 + number,
            'durationMs': 600000, 'measuredMs': 599001, 'workJoules': 83015.25, 'distanceMeters': 4500.2,
            'zoneMs': [40000, 0, 250000, 201000, 100000], 'zoneMax': 191, 'averageHeart': 145,
            'maxHeart': 172, 'title': 'Winter miles', **edits}


class RideTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        h = self.h = Home(temp.name)
        h.setup()
        self.enterContext(h.running())
        self.river = h.admin('phone', 'River')
        self.kai = h.admin('phone', 'Kai', '--read', 'River')
        me = h.get('/v1/me', self.kai)[1]
        self.assertIs(me['rideFeed'], True)
        self.r, self.k = (p['key'] for p in me['profiles'])
        self.toni = json.loads(h.admin('status', '--json'))['people'][2]['key']
        self.pairing = {'code': h.admin('bike', 'Home', '--person', 'River', '--person', 'Kai'), 'deviceId': 'f' * 32}
        status, pair = h.get('/v1/bike/pair', method='POST', body=self.pairing)
        self.assertEqual(status, 201)
        self.bike = pair['token']
        self.assertEqual([p['key'] for p in pair['profiles']], [self.r, self.k])

    def send(self, items, **extra):
        return self.h.get('/v1/bike/rides', self.bike, method='PUT', body={'items': items, **extra})[0]

    def feed(self, token, query=''):
        status, result = self.h.get('/v1/rides' + query, token)
        self.assertEqual(200, status)
        return result

    def test_retry_pages_permissions_and_tombstones(self):
        rides = [ride(self.r if n % 2 else self.k, n) for n in range(101)]
        for _ in range(2):
            self.assertEqual(200, self.send(rides[:100]))
        self.assertEqual(200, self.send(rides[100:], preferences=[{'rider': self.r, 'goalMinutes': 90},
                                                                   {'rider': self.k, 'fundName': 'Travel', 'fundTarget': 100}]))
        self.h.admin('competition', '--monthly-dollars', '20', '--start', '2025-01')
        first = self.feed(self.kai, '?limit=100&offset=0')
        last = self.feed(self.kai, '?limit=100&offset=100')
        self.assertEqual((101, 101, 100, 100, 1), (first['total'], last['total'], len(first['items']),
                                                   last['offset'], len(last['items'])))
        self.assertEqual([r['id'] for r in reversed(rides)], [r['id'] for r in first['items'] + last['items']])
        last_ride = last['items'][0]
        self.assertIn('.123Z', last_ride['completedAt'])
        for key in ('zoneMs', 'zoneMax', 'measuredMs', 'distanceMeters', 'workJoules', 'averageHeart', 'maxHeart'):
            self.assertEqual(rides[0][key], last_ride[key])
        single = self.feed(self.river)
        self.assertEqual(50, single['total'])
        self.assertNotIn(self.k, json.dumps(single))
        self.assertEqual({self.r: 90}, single['settings']['goalMinutes'])
        self.assertEqual({self.k: 'Travel'}, first['settings']['fundName'])
        self.assertEqual(20, first['settings']['monthlyDollars'])
        self.assertEqual(200, self.send([dict(rides[0], title='Corrected', revision=2)]))
        self.assertEqual(200, self.send([rides[0]]))
        self.assertEqual('Corrected', self.feed(self.kai, '?offset=100')['items'][0]['title'])
        self.assertEqual(200, self.send([], deleted=[{'id': rides[0]['id'], 'rider': self.k}]))
        self.assertEqual(200, self.send([rides[0]]))
        self.assertEqual(100, self.feed(self.kai)['total'])

    def test_pairing_and_device_scope(self):
        h = self.h
        self.assertEqual(401, h.get('/v1/bike/pair', method='POST', body=self.pairing)[0])
        self.assertEqual(200, h.get('/v1/bike', self.bike)[0])
        for path in ('/v1/me', '/v1/rides', f'/v1/profiles/{self.r}/summary', '/v1/status'):
            self.assertEqual(403, h.get(path, self.bike)[0])
        self.assertEqual(403, h.get('/v1/bike/rides', self.kai, method='PUT', body={'items': []})[0])
        self.assertEqual(403, self.send([ride(self.toni, 1)]))
        self.assertEqual(0, self.feed(self.kai)['total'])
        access = json.loads(h.admin('status', '--json'))['access']
        h.admin('revoke', next(row['id'] for row in access if row['kind'] == 'bike'))
        self.assertEqual(401, self.send([ride(self.r, 2)]))
        for value in (self.pairing['code'], self.bike):
            self.assertFalse(value in h.log.read_text())

    def test_prize_requires_the_same_competition_roster(self):
        h = self.h
        h.admin('competition', '--monthly-dollars', '45', '--start', '2026-12')
        self.assertEqual(45, self.feed(self.kai)['settings']['monthlyDollars'])
        self.assertEqual(0, self.feed(self.river)['settings']['monthlyDollars'])
        all_members = h.admin('phone', 'River', '--read', 'Kai', '--read', 'Toni')
        self.assertEqual(0, self.feed(all_members)['settings']['monthlyDollars'])
        grant = next(row for row in json.loads(h.admin('status', '--json'))['access'] if row['kind'] == 'bike')
        h.admin('permissions', grant['id'], '--read', 'River', '--read', 'Kai', '--read', 'Toni')
        self.assertEqual(45, self.feed(all_members)['settings']['monthlyDollars'])
        partial = self.feed(self.kai)
        self.assertEqual(0, partial['settings']['monthlyDollars'])
        self.assertNotIn(self.toni, json.dumps(partial))

    def test_no_partial_batch_and_no_owner_changes(self):
        sample = ride(self.k, 1)
        self.assertEqual(200, self.send([sample]))
        for edits in ({'zoneMs': [400000] * 5}, {'zoneMs': [0, 0, 0, 1]}, {'zoneMax': 10},
                      {'durationMs': True}, {'workJoules': float('inf')}, {'classURL': 'file://private'},
                      {'completedAtMs': -1}, {'qa_simulated': True}, {'workJoules': 2e10},
                      {'measuredMs': 0}, {'rider': []}, {'title': '\ud800'}):
            self.assertEqual(400, self.send([ride(self.r, 3), ride(self.r, 2, **edits)]), edits)
        self.assertEqual(409, self.send([ride(self.r, 1)]))
        self.assertEqual(409, self.send([], deleted=[{'id': sample['id'], 'rider': self.r}]))
        self.assertEqual(1, self.feed(self.kai)['total'])
        self.assertEqual(0, self.feed(self.river)['total'])
        for query in ('?limit=101', '?offset=-1', '?offset=0&offset=10'):
            self.assertEqual(400, self.h.get('/v1/rides' + query, self.kai)[0])

    def test_two_claims_and_concurrent_retries(self):
        code = self.h.admin('bike', 'Second', '--all')
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            codes = list(pool.map(lambda device: self.h.get('/v1/bike/pair', method='POST',
                              body={'code': code, 'deviceId': device * 32})[0], 'abcd'))
            self.assertEqual([201, 401, 401, 401], sorted(codes))
            statuses = list(pool.map(lambda _: self.send([ride(self.r, 1)]), range(10)))
            self.assertEqual([200] * 10, statuses)
        self.assertEqual(1, self.feed(self.kai)['total'])
