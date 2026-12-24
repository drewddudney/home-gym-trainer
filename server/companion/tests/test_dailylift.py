"""Daily Lift plan rules, ids, revision ledger and write budget (synthetic catalog)."""
from pathlib import Path
import datetime
import sys
import tempfile
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import builder  # noqa: E402
import dailylift  # noqa: E402
import fake_backend as fb  # noqa: E402

CATALOG = {m['id']: m for m in fb.CATALOG}
FAMILIAR = dailylift.familiar_movements(fb.movement_stats())
PLAN = {'title': 'Upper strength', 'description': 'Two supersets.',
        'blocks': [{'rounds': 3, 'restSec': 60, 'items': [{'movementId': fb.BAR, 'reps': 8},
                                                           {'movementId': fb.ONE_SIDED, 'reps': 10, 'restSec': 30}]}]}


def plan(**changes):
    out = {'title': PLAN['title'], 'blocks': [dict(b, items=[dict(i) for i in b['items']]) for b in PLAN['blocks']]}
    out.update(changes)
    return out


class FamiliarTests(unittest.TestCase):
    def test_familiar_needs_sets_and_a_recorded_weight(self):
        self.assertEqual(FAMILIAR, {fb.BAR, fb.ONE_SIDED})       # HANDLE has sets but no weight; OFF none


class ValidateTests(unittest.TestCase):
    def errors(self, value, familiar=FAMILIAR, rules=None):
        with self.assertRaises(dailylift.PlanError) as caught:
            dailylift.validate_plan(value, CATALOG, familiar, rules)
        return caught.exception.errors

    def test_valid_plan_and_summary(self):
        clean, summary = dailylift.validate_plan(PLAN, CATALOG, FAMILIAR)
        self.assertEqual(clean['blocks'][0]['items'][1]['restSec'], 30)
        self.assertEqual(clean['blocks'][0]['items'][0]['restSec'], 60)
        self.assertEqual(summary['workingSets'], 6)
        self.assertEqual(summary['movements'], 2)
        expected = 3 * ((20 + 32) + (20 + 40)) + 3 * 60 + 2 * 30
        self.assertEqual(summary['estimatedDurationSec'], int(round(expected / 60.0)) * 60)

    def test_weights_and_modes_are_named(self):
        bad = plan()
        bad['weight'] = 50
        bad['blocks'][0]['weightPercentage'] = 90
        bad['blocks'][0]['items'][0]['warmUp'] = True             # a raw trainer flag, with the plan field's hint
        bad['blocks'][0]['items'][1]['weightLb'] = 20
        errors = self.errors(bad)
        self.assertEqual(len([e for e in errors if 'never carry weights' in e]), 3)
        self.assertIn('blocks[0].items[0].warmUp: plans never carry warmUp; for a warm-up first set use warmUpSet: true '
                      'on the movement', errors)

    def test_unknown_fields(self):
        bad = plan(extra=1)
        bad['blocks'][0]['items'][0]['note'] = 'x'
        errors = self.errors(bad)
        self.assertIn('extra: unknown field', errors)
        self.assertIn('blocks[0].items[0].note: unknown field', errors)

    def test_text_rules(self):
        self.assertTrue(any(e.startswith('title') for e in self.errors(plan(title='x' * 61))))
        self.assertTrue(any(e.startswith('title') for e in self.errors(plan(title='two\nlines'))))
        self.assertTrue(any(e.startswith('title') for e in self.errors(plan(title='   '))))
        self.assertTrue(any(e.startswith('title') for e in self.errors(plan(title='see https://example.invalid'))))
        self.assertTrue(any(e.startswith('description') for e in self.errors(plan(description='www.example.invalid'))))
        self.assertTrue(any(e.startswith('description') for e in self.errors(plan(description='y' * 301))))
        dailylift.validate_plan(plan(description='Line one.\nLine two.'), CATALOG, FAMILIAR)

    def test_scheme_links_and_invisible_characters(self):
        for field, value in (('title', 'Open javascript:alert(1)'), ('title', 'data:text/html,x'),
                             ('description', 'Mail mailto:someone'), ('description', 'Call tel:+15550100'),
                             ('title', 'Line\u2028separator'), ('description', 'Para\u2029separator'),
                             ('title', 'Zero\u200bwidth'), ('description', 'Bidi\u202eoverride'),
                             ('title', 'Bell\x07'), ('description', 'Delete\x7f')):
            with self.subTest(field=field, value=value):
                self.assertTrue(any(e.startswith(field) for e in self.errors(plan(**{field: value}))))
        for fine in ('Training data: three sessions', 'Pace 3:30 per round', 'Push:Pull', 'Tempo - slow'):
            with self.subTest(fine=fine):
                dailylift.validate_plan(plan(title=fine, description=fine), CATALOG, FAMILIAR)
        self.assertIsNone(dailylift.text_problem('Line one.\n\tLine two.', 300, False))
        self.assertIsNotNone(dailylift.text_problem('Line one.\nLine two.', 300, True))

    def test_ranges(self):
        cases = [
            plan(blocks=[]),
            plan(blocks=[{'rounds': 6, 'items': [{'movementId': fb.BAR, 'reps': 5}]}]),
            plan(blocks=[{'restSec': 181, 'items': [{'movementId': fb.BAR, 'reps': 5}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': 31}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': 0}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'seconds': 9}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'seconds': 121}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': 5, 'seconds': 30}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': 5.0}]}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': True}]}]),
            plan(blocks=[{'items': []}]),
            plan(blocks=[{'items': [{'movementId': fb.BAR, 'reps': 5}]}] * 9),
        ]
        for case in cases:
            with self.subTest(case=str(case)[:120]):
                self.errors(case)

    def test_working_set_cap(self):
        many = [{'movementId': fb.BAR, 'reps': 5}] * 12
        errors = self.errors(plan(blocks=[{'rounds': 5, 'items': many}, {'rounds': 1, 'items': [many[0]]}]))
        self.assertTrue(any('61 working sets' in e for e in errors))

    def test_movement_rules(self):
        for ident, words in ((str(uuid.uuid4()), 'not in the movement catalog'),
                             (fb.REST, 'movementId from the movement catalog'),
                             ('not-an-id', 'movementId from the movement catalog'),
                             (fb.GENERIC_MOVE, 'generic placeholder'),
                             (fb.OFF, 'on-machine movement with rep counting'),
                             (fb.NEW, 'no recorded weight')):
            with self.subTest(words=words):
                errors = self.errors(plan(blocks=[{'items': [{'movementId': ident, 'reps': 5}]}]))
                self.assertTrue(any(words in e for e in errors), errors)

    def test_familiar_policy_can_be_turned_off(self):
        rules = dailylift.policy({'familiar_movements_only': False})
        dailylift.validate_plan(plan(blocks=[{'items': [{'movementId': fb.NEW, 'reps': 5}]}]), CATALOG, None, rules)

    def test_turning_familiar_off_keeps_the_machine_rules(self):
        """familiar_movements_only=false widens only the recorded-weight rule: on-machine with rep counting and no
        generic placeholders stay required."""
        rules = dailylift.policy({'familiar_movements_only': False})
        timed = dict(CATALOG[fb.HANDLE], id=fb.tid('mv-timed'), countReps=False)
        catalog = dict(CATALOG, **{timed['id']: timed})
        for ident, words in ((fb.OFF, 'on-machine movement with rep counting'),
                             (timed['id'], 'on-machine movement with rep counting'),
                             (fb.GENERIC_MOVE, 'generic placeholder')):
            with self.subTest(words=words, ident=ident):
                with self.assertRaises(dailylift.PlanError) as caught:
                    dailylift.validate_plan(plan(blocks=[{'items': [{'movementId': ident, 'seconds': 30}]}]),
                                            catalog, None, rules)
                self.assertTrue(any(words in e for e in caught.exception.errors), caught.exception.errors)

    def test_collects_every_error(self):
        bad = plan(title='', blocks=[{'rounds': 9, 'restSec': -1, 'items': [{'movementId': fb.NEW, 'reps': 99}]}])
        self.assertGreaterEqual(len(self.errors(bad)), 5)

    def test_policy_only_narrows(self):
        self.assertEqual(dailylift.policy({'reps': [5, 12]})['reps'], (5, 12))
        for bad in ({'reps': [0, 12]}, {'reps': [1, 40]}, {'working_sets_max': 61}, {'nope': 1},
                    {'familiar_movements_only': 'yes'}):
            with self.assertRaises(ValueError):
                dailylift.policy(bad)

    def test_builder_request_never_sets_a_mode(self):
        clean, _ = dailylift.validate_plan(PLAN, CATALOG, FAMILIAR)
        workout = builder.expand(dailylift.builder_request(clean), CATALOG, fb.tid('n'), workout_id=str(uuid.UUID(int=7)))
        for item in workout['sets']:
            self.assertEqual(item['weightPercentage'], 100)
            for flag in ('warmUp', 'eccentric', 'chains', 'burnout', 'spotter', 'dropSet', 'flex', 'calibration',
                         'progressive', 'practice', 'finalSet'):
                self.assertIs(item[flag], False)
        self.assertEqual(fb._plan_problems(workout, CATALOG), [])


class IdTests(unittest.TestCase):
    def test_deterministic_and_distinct(self):
        a = dailylift.workout_id('native-x', '2037-01-02', 1)
        self.assertEqual(a, dailylift.workout_id('native-x', '2037-01-02', 1))
        self.assertEqual(a, str(uuid.uuid5(dailylift.NAMESPACE, 'native-x:2037-01-02:1')))
        self.assertNotEqual(a, dailylift.workout_id('native-x', '2037-01-02', 2))
        self.assertNotEqual(a, dailylift.workout_id('native-y', '2037-01-02', 1))
        self.assertNotEqual(a, dailylift.workout_id('native-x', '2037-01-03', 1))

    def test_dates(self):
        self.assertEqual(str(dailylift.parse_date('2037-02-28')), '2037-02-28')
        for bad in ('2037-2-28', '2037-02-30', None, '20370228'):
            with self.assertRaises(ValueError):
                dailylift.parse_date(bad)


class LedgerAndBudgetTests(unittest.TestCase):
    def test_same_plan_same_revision_new_plan_next(self):
        day = datetime.date.today().isoformat()
        with tempfile.TemporaryDirectory() as folder:
            ledger = dailylift.Ledger(Path(folder) / 'ledger.json')
            self.assertEqual(ledger.revision_for('p1', day, 'aaa'), (1, False))
            ledger.record('p1', day, 1, 'aaa', 'w1')
            self.assertEqual(ledger.revision_for('p1', day, 'aaa'), (1, True))
            self.assertEqual(ledger.revision_for('p1', day, 'bbb'), (2, False))
            ledger.skip('p1', day, 2, 'w2')
            self.assertEqual(ledger.revision_for('p1', day, 'bbb'), (3, False))
            self.assertEqual(ledger.revision_for('p2', day, 'aaa'), (1, False))

    def test_old_days_are_dropped(self):
        old = (datetime.date.today() - datetime.timedelta(days=200)).isoformat()
        with tempfile.TemporaryDirectory() as folder:
            ledger = dailylift.Ledger(Path(folder) / 'ledger.json')
            ledger.record('p1', old, 1, 'aaa', 'w1')
            self.assertEqual(ledger.load(), {'p1': {}})

    def test_budget(self):
        with tempfile.TemporaryDirectory() as folder:
            budget = dailylift.WriteBudget(Path(folder) / 'budget.json', 2)
            self.assertEqual(budget.take('p1', '2037-01-02'), (True, 1))
            self.assertEqual(budget.take('p1', '2037-01-02'), (True, 2))
            self.assertEqual(budget.take('p1', '2037-01-02'), (False, 2))
            self.assertEqual(budget.take('p2', '2037-01-02'), (True, 1))
            self.assertEqual(budget.take('p1', '2037-01-03'), (True, 1))
            self.assertEqual(budget.used('p1', '2037-01-02'), 2)
            budget.refund('p1', '2037-01-02')
            self.assertEqual(budget.used('p1', '2037-01-02'), 1)
            self.assertEqual(budget.take('p1', '2037-01-02'), (True, 2))
            budget.refund('p9', '2037-01-02')                    # nothing counted: nothing to give back
            self.assertEqual(budget.used('p9', '2037-01-02'), 0)




import copy  # noqa: E402
import json  # noqa: E402


def mode_catalog():
    """fb's catalog with Movement A allowing every mode, Movement C refusing burnout too (chains and spotter are
    off for every fb movement) and Movement B on the machine without onMachineInfo."""
    out = {m['id']: copy.deepcopy(m) for m in fb.CATALOG}
    out[fb.BAR]['onMachineInfo'].update(chainsDisabled=False, spotterDisabled=False)
    out[fb.ONE_SIDED]['onMachineInfo'].update(burnoutDisabled=True)
    out[fb.HANDLE]['onMachineInfo'] = None
    out[fb.NEW]['onMachineInfo'].update(resistanceType='Spring', spotterDisabled=False)
    return out


MODES = mode_catalog()


def mode_plan(**item):
    return {'title': 'Push', 'blocks': [{'rounds': 4, 'restSec': 30, 'items': [
        dict({'movementId': fb.BAR, 'reps': 8}, **item), {'movementId': fb.ONE_SIDED, 'reps': 10}]}]}


def problems(plan, rules=None, catalog=MODES, familiar=FAMILIAR):
    try:
        dailylift.validate_plan(plan, catalog, familiar, rules)
    except dailylift.PlanError as error:
        return error.errors
    return []


class ModeTests(unittest.TestCase):
    def test_modes_layout(self):
        clean, summary = dailylift.validate_plan(
            mode_plan(warmUpSet=True, lastSet='burnout', eccentric=True, spotter=True, chains=False), MODES, FAMILIAR)
        self.assertEqual(clean['blocks'][0]['items'][0], {'movementId': fb.BAR, 'reps': 8, 'seconds': None,
                                                          'restSec': 30, 'warmUpSet': True, 'eccentric': True,
                                                          'spotter': True, 'lastSet': 'burnout'})
        self.assertEqual(clean['blocks'][0]['items'][1], {'movementId': fb.ONE_SIDED, 'reps': 10, 'seconds': None,
                                                          'restSec': 30})
        request = dailylift.builder_request(clean)
        self.assertEqual(request['blocks'][0]['items'][0], {'movementId': fb.BAR, 'reps': 8, 'restSec': 30,
                                                            'warmUpSet': True, 'lastSet': 'burnout',
                                                            'eccentric': True, 'spotter': True})
        self.assertEqual((summary['workingSets'], summary['warmUpSets']), (8, 1))          # warm-ups count as sets
        workout = builder.expand(request, MODES, fb.tid('n'), workout_id=str(uuid.UUID(int=7)))
        bar = [s for s in workout['sets'] if s['movementId'] == fb.BAR]
        self.assertEqual([(s['weightPercentage'], s['warmUp'], s['burnout'], s['spotter'], s['eccentric']) for s in bar],
                         [(60, True, False, True, True), (100, False, False, True, True),
                          (100, False, False, True, True), (100, False, True, False, True)])
        self.assertEqual(fb._plan_problems(workout, MODES), [])

    def test_never_two_spotter_modes_on_one_set(self):
        for last in ('burnout', 'dropSet'):
            clean, _ = dailylift.validate_plan(mode_plan(lastSet=last, spotter=True, warmUpSet=True), MODES, FAMILIAR)
            workout = builder.expand(dailylift.builder_request(clean), MODES, fb.tid('n'),
                                     workout_id=str(uuid.UUID(int=6)))
            self.assertTrue(all(sum(s[f] for f in ('burnout', 'spotter', 'dropSet')) <= 1 for s in workout['sets']))
            self.assertEqual(fb._plan_problems(workout, MODES), [])

    def test_drop_set_last(self):
        clean, _ = dailylift.validate_plan(mode_plan(lastSet='dropSet', eccentric=True), MODES, FAMILIAR)
        workout = builder.expand(dailylift.builder_request(clean), MODES, fb.tid('n'), workout_id=str(uuid.UUID(int=8)))
        last = [s for s in workout['sets'] if s['movementId'] == fb.BAR][-1]
        self.assertEqual({f for f in builder.FLAGS if last[f]}, {'dropSet'})
        self.assertEqual(fb._plan_problems(workout, MODES), [])

    def test_false_and_null_modes_are_the_same_plan(self):
        bare, _ = dailylift.validate_plan(mode_plan(), MODES, FAMILIAR)
        same, _ = dailylift.validate_plan(mode_plan(warmUpSet=False, lastSet=None, eccentric=False, chains=False,
                                                    spotter=False), MODES, FAMILIAR)
        self.assertEqual(same, bare)
        self.assertEqual(dailylift.plan_sha(same), dailylift.plan_sha(bare))

    def test_mode_rules(self):
        for item, rounds, words in (
                ({'warmUpSet': True}, 1, 'blocks[0].items[0].warmUpSet: the block needs at least 2 rounds'),
                ({'eccentric': True, 'chains': True}, 4, 'eccentric and chains cannot both be on one movement'),
                ({'lastSet': 'eccentric'}, 4, 'lastSet: must be "burnout", "dropSet" or null'),
                ({'lastSet': True}, 4, 'lastSet: must be "burnout", "dropSet" or null'),
                ({'warmUpSet': 1}, 4, 'warmUpSet: must be true or false'),
                ({'spotter': 'yes'}, 4, 'spotter: must be true or false'),
                ({'burnout': True}, 4, 'plans never carry burnout; for a burnout last set use lastSet: "burnout"'),
                ({'dropSet': True}, 4, 'plans never carry dropSet; for a drop set last set use lastSet: "dropSet"'),
                ({'flex': True}, 4, 'blocks[0].items[0].flex: plans never carry that trainer mode'),
                ({'weightPercentage': 60}, 4, 'plans never carry weights')):
            with self.subTest(item=item):
                plan = mode_plan(**item)
                plan['blocks'][0]['rounds'] = rounds
                self.assertTrue(any(words in e for e in problems(plan)), problems(plan))

    def test_catalog_disabled_modes_name_the_movement(self):
        for movement, item, words in (
                (fb.ONE_SIDED, {'chains': True}, 'chains: Movement C does not allow chains on the trainer'),
                (fb.ONE_SIDED, {'spotter': True}, 'spotter: Movement C does not allow spotter on the trainer'),
                (fb.ONE_SIDED, {'lastSet': 'burnout'}, 'lastSet: Movement C does not allow burnout on the trainer'),
                (fb.HANDLE, {'eccentric': True}, 'eccentric: Movement B has no machine modes'),
                (fb.NEW, {'spotter': True}, 'spotter: Movement E has no machine modes (they need standard resistance)'),
                (fb.OFF, {'lastSet': 'burnout'}, 'lastSet: Movement D has no machine modes')):
            with self.subTest(item=item):
                plan = mode_plan()
                plan['blocks'][0]['items'][1] = dict({'movementId': movement, 'reps': 10}, **item)
                self.assertTrue(any(words in e for e in problems(plan, familiar=None)), problems(plan, familiar=None))
        drop = MODES[fb.BAR]['onMachineInfo']
        catalog = dict(MODES, **{fb.BAR: dict(MODES[fb.BAR], onMachineInfo=dict(drop, dropSetsDisabled=True))})
        self.assertTrue(any('Movement A does not allow a drop set' in e
                            for e in problems(mode_plan(lastSet='dropSet'), catalog=catalog)))
        # A missing disable key does not allow the mode.
        missing = {k: v for k, v in drop.items() if k != 'burnoutDisabled'}
        catalog = dict(MODES, **{fb.BAR: dict(MODES[fb.BAR], onMachineInfo=missing)})
        self.assertTrue(any('Movement A does not allow burnout' in e
                            for e in problems(mode_plan(lastSet='burnout'), catalog=catalog)))
        # A warm-up set has no disable key: fine on a movement without onMachineInfo.
        plan = mode_plan()
        plan['blocks'][0]['items'][1] = {'movementId': fb.HANDLE, 'reps': 10, 'warmUpSet': True}
        self.assertEqual(problems(plan, familiar=None), [])

    def test_policy_modes_off_refuses_the_five_fields(self):
        rules = dailylift.policy({'modes': False})
        self.assertEqual(problems(mode_plan(), rules), [])
        errors = problems(mode_plan(warmUpSet=True, lastSet='burnout', eccentric=False, chains=False, spotter=True), rules)
        self.assertEqual(sorted(e.split(':')[0] for e in errors),
                         ['blocks[0].items[0].%s' % k for k in sorted(dailylift.MODE_KEYS)])
        self.assertTrue(all('modes are turned off for plans' in e for e in errors))
        self.assertEqual(problems(dict(mode_plan(), durationSec=1500), rules), [])     # durationSec stays allowed
        with self.assertRaises(ValueError):
            dailylift.policy({'modes': 'no'})
        self.assertIs(dailylift.policy()['modes'], True)


class DurationTests(unittest.TestCase):
    def setUp(self):
        self.plan = mode_plan()
        _, summary = dailylift.validate_plan(self.plan, MODES, FAMILIAR)
        self.lo = summary['builderEstimateSec']
        sets = 8
        work = 4 * (8 + 10) * 4
        rests = 7 * 30
        self.assertEqual(self.lo, builder.to_minute(sets * 20 + work + rests))
        self.hi = builder.to_minute(sets * 240 + work + rests)

    def summary(self, seconds):
        return dailylift.validate_plan(dict(self.plan, durationSec=seconds), MODES, FAMILIAR)

    def test_range_ends_are_accepted(self):
        for seconds in (self.lo - 60, self.lo, self.hi, self.hi + 60):
            with self.subTest(seconds=seconds):
                clean, summary = self.summary(seconds)
                self.assertEqual(clean['durationSec'], seconds)
                self.assertEqual(summary['estimatedDurationSec'], seconds)
                self.assertEqual(summary['estimatedMin'], seconds // 60)
                self.assertEqual(summary['builderEstimateSec'], self.lo)

    def test_outside_the_range_is_refused(self):
        for seconds in (self.lo - 61, self.hi + 61):
            with self.subTest(seconds=seconds):
                with self.assertRaises(dailylift.PlanError) as caught:
                    self.summary(seconds)
                self.assertIn('durationSec: must be %d to %d for this plan' % (self.lo - 60, self.hi + 60),
                              caught.exception.errors[0])

    def test_rounded_to_the_minute_and_in_the_plan_sha(self):
        clean, summary = self.summary(self.lo + 100)
        self.assertEqual(summary['estimatedDurationSec'], self.lo + 120)
        workout = builder.expand(dailylift.builder_request(clean), MODES, fb.tid('n'), workout_id=str(uuid.UUID(int=9)))
        self.assertEqual(workout['duration'], self.lo)                                   # the builder's own estimate
        workout['duration'] = dailylift.planned_duration(clean, workout)
        self.assertEqual(workout['duration'], self.lo + 120)
        self.assertEqual(fb._plan_problems(workout, MODES), [])
        bare, _ = dailylift.validate_plan(self.plan, MODES, FAMILIAR)
        self.assertNotIn('durationSec', bare)
        self.assertNotIn('durationSec', dailylift.builder_request(clean))
        self.assertNotEqual(dailylift.plan_sha(clean), dailylift.plan_sha(bare))

    def test_bad_values(self):
        for value in (True, 59, 0, -60, 2700.0, '2700', None):
            with self.subTest(value=value):
                with self.assertRaises(dailylift.PlanError) as caught:
                    self.summary(value)
                self.assertIn('durationSec: must be a whole number of seconds (60 or more)', caught.exception.errors)


# The plan_sha of plans without modes: it decides whether a plan is a new revision, so it must not change.
PLANS = {
    'upper': ({'title': 'Upper strength', 'description': 'Two supersets.', 'blocks': [{'rounds': 3, 'restSec': 60, 'items': [
        {'movementId': fb.BAR, 'reps': 8}, {'movementId': fb.ONE_SIDED, 'reps': 10, 'restSec': 30}]}]},
              'af60ffe95b5fac5e154d178e25df23dd802fc571058a442c5775ccf6e459bb2a'),
    'timed': ({'title': '  Mixed day ', 'blocks': [{'rounds': 2, 'items': [{'movementId': fb.ONE_SIDED, 'seconds': 40,
                                                                           'restSec': 0}]},
                                                  {'restSec': 90, 'items': [{'movementId': fb.BAR, 'reps': 12}]}]},
              '06cba6d938e61d6eb8663032e47d345172b67b67ff7ef50d046831df99e1806e'),
}
class PlanCompatibilityTests(unittest.TestCase):
    def test_pinned_plan_sha(self):
        for name, (plan_, sha) in PLANS.items():
            with self.subTest(name=name):
                clean, summary = dailylift.validate_plan(plan_, CATALOG, FAMILIAR)
                self.assertEqual(dailylift.plan_sha(clean), sha)
                self.assertEqual(summary['warmUpSets'], 0)
                self.assertEqual(summary['builderEstimateSec'], summary['estimatedDurationSec'])


if __name__ == '__main__':
    unittest.main()
