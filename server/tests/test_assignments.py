"""The phone, trainer and bike must see the same per-machine assignments."""
import json
import tempfile
import unittest

from test_household import Home


class AssignmentTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.h = Home(temp.name)
        self.h.setup()
        self.enterContext(self.h.running())
        self.token = self.h.admin('phone', 'River', '--read', 'Kai', '--read', 'Toni')

    def people(self):
        return self.h.get('/v1/me', self.token)[1]['profiles']

    def test_atomic_independent_mappings(self):
        h = self.h
        original = self.people()
        self.assertTrue(all('tonalSlot' not in p and 'bikeSlot' not in p for p in original))
        h.admin('slots', '--bike', 'Kai', 'River', '--trainer', 'River', 'Toni')
        a, b, c = self.people()
        self.assertEqual((1, 0), (a['bikeSlot'], a['tonalSlot']))
        self.assertEqual((0, None), (b['bikeSlot'], b.get('tonalSlot')))
        self.assertEqual((None, 1), (c.get('bikeSlot'), c['tonalSlot']))
        code = h.admin('bike', 'Bike', '--person', 'River', '--person', 'Toni')
        pair = h.get('/v1/bike/pair', method='POST', body={'code': code, 'deviceId': 'f' * 32})[1]
        self.assertEqual([(a['key'], 1), (c['key'], None)], [(p['key'], p.get('bikeSlot')) for p in pair['profiles']])
        self.assertNotIn(b['key'], json.dumps(pair))
        self.assertNotIn('tonalSlot', json.dumps(pair))
        trainer = h.get('/local/profiles', trainer=True)[1]
        self.assertEqual(1, trainer['watchAssignments'])
        self.assertEqual([(p['nativeUserId'], p.get('tonalSlot')) for p in (a, b, c)],
                         [(p['nativeUserId'], p.get('tonalSlot')) for p in trainer['profiles']])
        h.admin('slots', '--bike', 'River', 'Kai', '--trainer', 'River', 'River', ok=False)
        self.assertEqual([a, b, c], self.people())
        h.admin('slots', '--bike', '-', b['key'])
        self.assertEqual([None, 1, None], [p.get('bikeSlot') for p in self.people()])
        self.assertEqual([0, None, 1], [p.get('tonalSlot') for p in self.people()])
        self.assertNotIn('bikeSlot', json.dumps(h.get('/v1/bike', pair['token'])[1]))
        h.admin('slots', '--trainer', '-', '-')
        self.assertNotIn('tonalSlot', json.dumps(self.people()))

    def test_new_profile_cannot_inherit_grants_slots_or_owner_data(self):
        h = self.h
        h.admin('slots', '--bike', 'River', 'Kai', '--trainer', 'Kai', 'River')
        a, b, c = self.people()
        h.admin('add', 'Vale')
        self.assertEqual([a, b, c], self.people())
        self.assertEqual(200, h.get('/local/profiles/remove', trainer=True, method='POST',
                                    body={'nativeUserId': b['nativeUserId']})[0])
        replacement = h.admin('add', 'Kai')
        self.assertNotEqual(b['key'], replacement)
        self.assertEqual([a, c], self.people())
        kai = h.admin('phone', replacement)
        new, = h.get('/v1/me', kai)[1]['profiles']
        self.assertNotIn('bikeSlot', new)
        self.assertNotIn('tonalSlot', new)
        self.assertNotEqual(new['nativeUserId'], b['nativeUserId'])
        self.assertEqual(403, h.get('/v1/profiles/' + replacement + '/summary', self.token)[0])
