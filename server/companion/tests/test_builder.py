"""Builder tests (synthetic catalog). Run from the package folder: python3 -m unittest discover -s tests"""
from pathlib import Path
import json
import sys
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import builder  # noqa: E402
from fake_backend import tid  # noqa: E402

NATIVE = tid('native-builder')
SQUAT, RAISE = tid('mv-squat'), tid('mv-raise')
CATALOG = {
    SQUAT: {'id': SQUAT, 'name': 'Test Squat', 'muscleGroups': ['Glutes', 'Quads'], 'bodyRegionDisplay': 'LOWER BODY',
            'onMachineInfo': {'accessory': 'Handles'}},
    RAISE: {'id': RAISE, 'name': 'Test Raise', 'muscleGroups': ['Calves'], 'bodyRegionDisplay': 'LOWER BODY',
            'onMachineInfo': {'accessory': 'AnkleStraps'}},
}
REQUEST = {'title': 'Leg Day', 'blocks': [{'rounds': 3, 'restSec': 30, 'items': [
    {'movementId': SQUAT, 'reps': 9, 'warmUp': True}, {'movementId': RAISE, 'reps': 14, 'eccentric': True}]}]}
WID = str(uuid.UUID(int=0x1234))


class BuilderTests(unittest.TestCase):
    def test_round_by_round_layout(self):
        w = builder.expand(REQUEST, CATALOG, NATIVE, workout_id=WID)
        layout = [(s['movementId'], s['round'], s['setGroup'], s['blockStart'], s['prescribedReps'],
                   s['prescribedDuration']) for s in w['sets']]
        self.assertEqual(layout[:4], [(SQUAT, 1, 1, True, 9, None), (builder.REST_MOVEMENT, 1, 2, False, None, 30),
                                      (RAISE, 1, 3, False, 14, None), (builder.REST_MOVEMENT, 1, 4, False, None, 30)])
        self.assertEqual(len(w['sets']), 11)                       # 3 rounds x 4 slots, no rest after the very last set
        self.assertEqual(w['sets'][-1]['movementId'], RAISE)
        self.assertTrue(all(s['repetitionTotal'] == 3 and s['workoutId'] == w['id'] for s in w['sets']))
        self.assertEqual([s['sortOrder'] for s in w['sets']], list(range(11)))
        self.assertEqual(w['targetArea'], 'LOWER BODY')
        self.assertEqual(w['accessories'], ['Handles', 'AnkleStraps'])
        self.assertEqual(w['bodyRegions'], ['Glutes', 'Quads', 'Calves'])
        self.assertTrue(w['sets'][0]['warmUp'] and w['sets'][2]['eccentric'])
        self.assertTrue(all(s['weightPercentage'] == 100 for s in w['sets']))
        self.assertEqual(w['duration'] % 60, 0)
        self.assertEqual(w['chips'], [{'label': 'Custom'}])

    def test_duration_estimate(self):
        w = builder.expand(REQUEST, CATALOG, NATIVE, workout_id=WID)
        work = 3 * ((20 + 4 * 9) + (20 + 4 * 14))
        rests = 5 * 30
        self.assertEqual(w['duration'], int(round((work + rests) / 60.0)) * 60)

    def test_deterministic_ids(self):
        a = builder.expand(REQUEST, CATALOG, NATIVE, workout_id=WID)
        b = builder.expand(REQUEST, CATALOG, NATIVE, workout_id=WID)
        self.assertEqual(a, b)
        self.assertEqual(len({s['id'] for s in a['sets']}), len(a['sets']))

    def test_chip_override_keeps_type(self):
        w = builder.expand(REQUEST, CATALOG, NATIVE, workout_id=WID, chips=[{'label': 'Planned'}])
        self.assertEqual(w['chips'], [{'label': 'Planned'}])
        self.assertEqual(w['type'], 'Custom')

    def test_rejections(self):
        bad = [
            {'title': '', 'blocks': REQUEST['blocks']},
            {'title': 'x\ny', 'blocks': REQUEST['blocks']},
            {'title': 'x', 'blocks': []},
            {'title': 'x', 'blocks': [{'rounds': 11, 'items': [{'movementId': SQUAT, 'reps': 5}]}]},
            {'title': 'x', 'blocks': [{'items': [{'movementId': SQUAT}]}]},
            {'title': 'x', 'blocks': [{'items': [{'movementId': SQUAT, 'reps': 5, 'seconds': 30}]}]},
            {'title': 'x', 'blocks': [{'items': [{'movementId': str(uuid.uuid4()), 'reps': 5}]}]},
            {'title': 'x', 'blocks': [{'items': [{'movementId': builder.REST_MOVEMENT, 'seconds': 30}]}]},
            {'title': 'x', 'blocks': [{'items': [{'movementId': SQUAT, 'reps': 5, 'weight': 50}]}]},
            {'title': 'x', 'extra': 1, 'blocks': REQUEST['blocks']},
        ]
        for request in bad:
            with self.assertRaises(builder.BuilderError, msg=json.dumps(request)[:80]):
                builder.expand(request, CATALOG, NATIVE)

    def test_blocks_round_trip(self):
        w = builder.expand(REQUEST, CATALOG, NATIVE)
        blocks = builder.blocks_from_workout(w, {SQUAT: 'Test Squat', RAISE: 'Test Raise'})
        self.assertEqual(len(blocks), 1)
        self.assertEqual(blocks[0]['rounds'], 3)
        self.assertEqual([(i['name'], i['reps'], i['restSec']) for i in blocks[0]['items']],
                         [('Test Squat', 9, 30), ('Test Raise', 14, 30)])




import hashlib  # noqa: E402

import phone_requests as PR  # noqa: E402

# sha256 of json.dumps(expand(...)) and of json.dumps(blocks_from_workout(...)) for the phone-style requests in
# phone_requests.py: what phones send must keep giving the same workout.
GOLDEN = {
    'legs': ('f7c38b795193940510b4f6556409357aee30c0927d0b0c611ad8929229d311ed',
             '4d32eeb511b7ade62314d3e4a22d6489f940190bfd73d903e11d35f36f676186'),
    'mixed': ('d8ec401e52207ed84c7a230b260669cb1624eef29c666154ea3c5273c3bb64cd',
              '6d9921fe77c35ce10c308d2a0e82f9bdc9ce0ecdfd9d25dc9e32633bffd8d41d'),
    'plain': ('786ff6ab7be555127b2898264168ee563049213c439edc3dd0ce8a582247f4ea',
              '6630475a70f91f738feb0dd5faecf90b33d57e7ff16fab6770cb6990c978102a'),
}


def digest(value):
    return hashlib.sha256(json.dumps(value).encode()).hexdigest()


def without_round_modes(blocks):
    return [dict(b, items=[{k: v for k, v in i.items() if k not in ('warmUpSet', 'lastSet')} for i in b['items']])
            for b in blocks]


class PhoneCompatibilityTests(unittest.TestCase):
    """Requests without per-round modes (the phone's builder) keep giving the same bytes, and read back with warmUpSet
    false and lastSet null."""

    def test_pinned_output(self):
        for name, (request, kwargs) in PR.PHONE_REQUESTS.items():
            with self.subTest(name=name):
                w = builder.expand(request, PR.CATALOG, PR.NATIVE, **kwargs)
                blocks = builder.blocks_from_workout(w, PR.NAMES)
                self.assertEqual(digest(w), GOLDEN[name][0])
                self.assertEqual(digest(without_round_modes(blocks)), GOLDEN[name][1])
                self.assertEqual({(i['warmUpSet'], i['lastSet']) for b in blocks for i in b['items']}, {(False, None)})


def item_sets(workout, movement):
    return [s for s in workout['sets'] if s['movementId'] == movement]


def modes(s):
    return {f for f in builder.FLAGS if s[f]}


class PerRoundModeTests(unittest.TestCase):
    def expand(self, *items, rounds=4, rest=30):
        request = {'title': 'Modes', 'blocks': [{'rounds': rounds, 'restSec': rest, 'items': list(items)}]}
        return builder.expand(request, PR.CATALOG, PR.NATIVE, workout_id=PR.WID)

    def test_warm_up_first_round_at_60_percent(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': True, 'spotter': True, 'eccentric': True},
                        {'movementId': PR.SQUAT, 'reps': 10})
        press = item_sets(w, PR.PRESS)
        self.assertEqual([(s['round'], s['warmUp'], s['weightPercentage']) for s in press],
                         [(1, True, 60), (2, False, 100), (3, False, 100), (4, False, 100)])
        self.assertEqual(modes(press[0]), {'warmUp', 'spotter', 'eccentric'})       # the item's flags stay on
        self.assertTrue(all(modes(s) == {'spotter', 'eccentric'} for s in press[1:]))
        squat = item_sets(w, PR.SQUAT)
        self.assertTrue(all(s['weightPercentage'] == 100 and not modes(s) for s in squat))
        rests = [s for s in w['sets'] if s['movementId'] == builder.REST_MOVEMENT]
        self.assertTrue(all(s['weightPercentage'] == 100 and not modes(s) for s in rests))
        self.assertTrue(all(s['repetitionTotal'] == 4 for s in w['sets']))

    def test_burnout_last_set_drops_only_the_spotter(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8, 'lastSet': 'burnout', 'spotter': True, 'chains': True})
        press = item_sets(w, PR.PRESS)
        self.assertEqual([modes(s) for s in press], [{'spotter', 'chains'}] * 3 + [{'burnout', 'chains'}])
        self.assertTrue(all(s['weightPercentage'] == 100 for s in press))

    def test_drop_set_last_set_goes_alone(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': True, 'lastSet': 'dropSet', 'spotter': True,
                         'eccentric': True}, rounds=3)
        press = item_sets(w, PR.PRESS)
        self.assertEqual([modes(s) for s in press],
                         [{'warmUp', 'spotter', 'eccentric'}, {'spotter', 'eccentric'}, {'dropSet'}])
        self.assertEqual([s['weightPercentage'] for s in press], [60, 100, 100])

    def test_two_rounds_warm_up_then_burnout(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': True, 'lastSet': 'burnout'}, rounds=2)
        self.assertEqual([modes(s) for s in item_sets(w, PR.PRESS)], [{'warmUp'}, {'burnout'}])

    def test_single_round_last_set(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8, 'lastSet': 'burnout'}, rounds=1)
        self.assertEqual([modes(s) for s in item_sets(w, PR.PRESS)], [{'burnout'}])

    def test_duration_counts_a_warm_up_like_any_set(self):
        plain = self.expand({'movementId': PR.PRESS, 'reps': 8}, {'movementId': PR.SQUAT, 'reps': 10})
        warm = self.expand({'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': True, 'lastSet': 'burnout'},
                           {'movementId': PR.SQUAT, 'reps': 10, 'lastSet': 'dropSet'})
        self.assertEqual(warm['duration'], plain['duration'])
        self.assertEqual(len(warm['sets']), len(plain['sets']))
        self.assertEqual(builder.to_minute(builder.estimate_seconds(warm['sets'])), warm['duration'])

    def test_duration_range(self):
        w = self.expand({'movementId': PR.PRESS, 'reps': 8}, {'movementId': PR.SQUAT, 'reps': 10}, rounds=3, rest=0)
        work = 3 * (8 + 10) * 4
        self.assertEqual(builder.duration_range(w['sets']),
                         (builder.to_minute(6 * 20 + work), builder.to_minute(6 * 240 + work)))
        self.assertEqual(builder.duration_range(w['sets'])[0], w['duration'])

    def test_rejections(self):
        for item, rounds, words in (
                ({'warmUpSet': True}, 1, 'warmUpSet needs at least 2 rounds'),
                ({'warmUpSet': True, 'warmUp': True}, 3, 'warmUpSet cannot be combined with warmUp'),
                ({'warmUpSet': True, 'burnout': True}, 3, 'warmUpSet cannot be combined with burnout'),
                ({'warmUpSet': True, 'dropSet': True}, 3, 'warmUpSet cannot be combined with dropSet'),
                ({'lastSet': 'burnout', 'burnout': True}, 3, 'lastSet cannot be combined with burnout'),
                ({'lastSet': 'dropSet', 'dropSet': True}, 3, 'lastSet cannot be combined with dropSet'),
                ({'lastSet': 'burnout', 'warmUp': True}, 3, 'lastSet cannot be combined with warmUp'),
                ({'lastSet': 'eccentric'}, 3, 'lastSet must be'),
                ({'lastSet': True}, 3, 'lastSet must be'),
                ({'warmUpSet': 'yes'}, 3, 'warmUpSet must be true or false')):
            with self.subTest(item=item):
                with self.assertRaises(builder.BuilderError) as caught:
                    self.expand(dict({'movementId': PR.PRESS, 'reps': 8}, **item), rounds=rounds)
                self.assertIn(words, str(caught.exception))
        self.expand({'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': False, 'lastSet': None}, rounds=1)


class ReadBackTests(unittest.TestCase):
    def test_modes_of_every_round_and_where_they_sit(self):
        request = {'title': 'Modes', 'blocks': [{'rounds': 4, 'restSec': 30, 'items': [
            {'movementId': PR.PRESS, 'reps': 8, 'warmUpSet': True, 'lastSet': 'burnout', 'spotter': True},
            {'movementId': PR.SQUAT, 'reps': 10, 'lastSet': 'dropSet', 'eccentric': True},
            {'movementId': PR.RAISE, 'reps': 12, 'chains': True}]}]}
        w = builder.expand(request, PR.CATALOG, PR.NATIVE, workout_id=PR.WID)
        items = builder.blocks_from_workout(w, PR.NAMES)[0]['items']
        self.assertEqual([(i['name'], i['warmUpSet'], i['lastSet']) for i in items],
                         [('Test Press', True, 'burnout'), ('Test Squat', False, 'dropSet'), ('Test Raise', False, None)])
        self.assertEqual([{f for f in builder.FLAGS if i[f]} for i in items],
                         [{'warmUp', 'burnout', 'spotter'}, {'dropSet', 'eccentric'}, {'chains'}])
        self.assertEqual([i['restSec'] for i in items], [30, 30, 30])

    def test_uneven_layout(self):
        """An uneven layout: a lead movement warms up in round 1, a second one starts in round 2, burnouts on
        some rounds only (not only the last), sets without setGroup are read from round 1."""
        sets = []
        def add(block, rnd, rep, total, group, movement, **flags):
            sets.append(dict({'blockNumber': block, 'round': rnd, 'repetition': rep, 'repetitionTotal': total,
                              'setGroup': group, 'movementId': movement, 'prescribedReps': 8,
                              'sortOrder': len(sets)}, **flags))
        add(1, 1, 1, 3, 1, PR.PRESS, warmUp=True)
        add(1, 2, 2, 3, 1, PR.PRESS)
        add(1, 2, 1, 2, 2, PR.SQUAT)
        add(1, 3, 3, 3, 1, PR.PRESS, burnout=True)
        add(1, 3, 2, 2, 2, PR.SQUAT)
        add(2, 1, 1, 4, 1, PR.RAISE)
        add(2, 2, 2, 4, 1, PR.RAISE, burnout=True)
        add(2, 3, 3, 4, 1, PR.RAISE, burnout=True)
        add(2, 4, 4, 4, 1, PR.RAISE, burnout=True)
        add(3, 1, 1, 2, None, PR.PLANK)
        add(3, 2, 2, 2, None, PR.PLANK, burnout=True)
        blocks = builder.blocks_from_workout({'sets': sets}, PR.NAMES)
        view = [[(i['name'], i['warmUp'], i['burnout'], i['warmUpSet'], i['lastSet']) for i in b['items']] for b in blocks]
        self.assertEqual(view, [[('Test Press', True, True, True, 'burnout'), ('Test Squat', False, False, False, None)],
                                [('Test Raise', False, True, False, None)],
                                [('Test Plank', False, False, False, None)]])


if __name__ == '__main__':
    unittest.main()
