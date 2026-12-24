"""End to end against the fake backend (synthetic data): the settings routes, the next day from history, the arm
fields of movement answers and the block setup rule of the Daily Lift plan check."""
from pathlib import Path
import copy
import datetime
import json
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import fake_backend as fb  # noqa: E402
import test_api as T  # noqa: E402

PRESS, FLY, ROPE, ROW, CURL, SQUAT, CRUNCH, NOARM = (fb.tid('mv-setup-%s' % n) for n in (
    'press', 'fly', 'rope', 'row', 'curl', 'squat', 'crunch', 'noarm'))


def armed(movement, height, angle, groups=None):
    out = copy.deepcopy(movement)
    if height:
        out['onMachineInfo'].update(cartHeight=height, armAngle=angle)
    if groups:
        out['muscleGroups'] = groups
    return out


SETUP_CATALOG = [armed(m, 'Low', 'Low') if m['id'] == fb.BAR else m for m in fb.CATALOG] + [
    armed(fb.movement(PRESS, 'Press move', 'Handles'), 'Middle', 'Middle', ['Chest', 'Triceps', 'Abs']),
    armed(fb.movement(FLY, 'Fly move', 'Handles'), 'Middle', 'Middle', ['Chest', 'Shoulders']),
    armed(fb.movement(ROPE, 'Rope move', 'Rope'), 'High', 'High', ['Triceps']),
    armed(fb.movement(ROW, 'Row move', 'Handles'), 'Low', 'Low', ['Back', 'Biceps', 'Abs']),
    armed(fb.movement(CURL, 'Curl move', 'StraightBar'), 'Low', 'Low', ['Biceps', 'Forearms']),
    armed(fb.movement(SQUAT, 'Squat move', 'StraightBar'), 'Low', 'Low', ['Quads', 'Glutes', 'Abs']),
    armed(fb.movement(CRUNCH, 'Crunch move', 'Rope'), 'High', 'High', ['Abs', 'Obliques']),
    fb.movement(NOARM, 'Unmapped move', 'Handles', muscleGroups=['Chest']),
]
SETTINGS = '/v1/profiles/alpha/daily-lift/settings'


def block(*moves, rounds=2):
    return {'rounds': rounds, 'restSec': 40, 'items': [{'movementId': m, 'reps': 8} for m in moves]}


def plan(*blocks):
    return {'title': 'Setup test', 'blocks': list(blocks)}


def home_row(native, day, groups, ident):
    start = datetime.datetime.combine(day, datetime.time(12, 0), datetime.timezone.utc)
    return {'id': fb.tid(ident), 'workoutId': fb.tid('wk-' + ident), 'name': 'Home ' + ident, 'workoutType': 'Custom',
            'UTCTimestamp': fb._iso(start, 0), 'endTime': fb._iso(start, 40), 'duration': 2400, 'userId': native,
            'movementSets': [{'movementId': movement, 'blockNumber': n + 1,
                              'sets': [{'weight': 20, 'repCount': 8, 'beginTime': fb._iso(start, n + k)}
                                       for k in range(count)]} for n, (movement, count) in enumerate(groups)]}


class Base(T.Base):
    extra = {'daily_lift': {'policy': {'familiar_movements_only': False}}}

    def setUp(self):
        super().setUp()
        self.backend.state.catalog = SETUP_CATALOG

    def put(self, settings, expect=200, path=SETTINGS, **headers):
        status, _, value = self.app.request('PUT', path, {'settings': settings}, headers=headers)
        self.assertEqual(status, expect, value)
        return value

    def history(self, native, rows):
        self.backend.state.histories[native] = rows


class SettingsRouteTests(Base):
    def test_defaults_for_both_profiles(self):
        for key in ('alpha', 'beta'):
            answer = self.get('/v1/profiles/%s/daily-lift/settings' % key)
            self.assertEqual(list(answer), ['profile', 'settings', 'effective', 'options', 'updatedAt'])
            self.assertEqual(answer['profile'], key)
            self.assertEqual(answer['settings'], {'split': {'type': 'auto', 'rotation': []}, 'goal': 'tonal',
                                                  'length': {'source': 'tonal', 'minMinutes': 30, 'maxMinutes': 45},
                                                  'blockSetup': 'same'})
            self.assertEqual(answer['effective'], {
                'date': self.today(), 'goal': 'muscle', 'goalSource': 'tonal', 'tonalGoal': 'Synthetic goal',
                'minMinutes': 30, 'maxMinutes': 45, 'lengthSource': 'tonal', 'blockSetup': 'same', 'nextDay': None})
            self.assertIsNone(answer['updatedAt'])
            self.assertEqual(answer['options']['minutes'], {'min': 10, 'max': 120})

    def test_put_changes_stores_and_audits(self):
        answer = self.put({'split': {'type': 'push_pull_legs'}, 'goal': 'strength',
                           'length': {'source': 'custom', 'minMinutes': 40, 'maxMinutes': 55}})
        self.assertEqual(answer['settings']['split'], {'type': 'push_pull_legs', 'rotation': ['push', 'pull', 'legs']})
        self.assertEqual((answer['effective']['goal'], answer['effective']['goalSource']), ('strength', 'settings'))
        self.assertEqual((answer['effective']['minMinutes'], answer['effective']['maxMinutes'],
                          answer['effective']['lengthSource']), (40, 55, 'settings'))
        self.assertEqual(answer['effective']['nextDay']['type'], 'push')       # no history in the window
        self.assertRegex(answer['updatedAt'], r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$')
        again = self.get(SETTINGS)
        self.assertEqual(again['settings'], answer['settings'])
        self.assertEqual(again['updatedAt'], answer['updatedAt'])
        self.assertEqual(self.get('/v1/profiles/beta/daily-lift/settings')['settings']['goal'], 'tonal')
        stored = json.loads((self.app.state / 'daily-lift-settings.json').read_text())
        self.assertEqual(sorted(stored), ['alpha'])
        self.assertFalse(any(p.suffix == '.tmp' for p in self.app.state.iterdir()))
        audit = [a for a in self.app.audit() if a['action'] == 'daily-lift-settings']
        self.assertEqual(len(audit), 1)
        self.assertEqual({k: audit[0][k] for k in ('by', 'via', 'profile', 'result', 'changed')},
                         {'by': 'Person A', 'via': 'loopback-dev', 'profile': 'alpha', 'result': 'saved',
                          'changed': ['split', 'goal', 'length']})
        same = self.put({'goal': 'strength'})
        self.assertEqual(same['updatedAt'], answer['updatedAt'])
        self.assertEqual(self.app.audit()[-1]['result'], 'unchanged')

    def test_partial_put_keeps_other_settings(self):
        self.put({'goal': 'endurance'})
        answer = self.put({'blockSetup': 'same_gear'})
        self.assertEqual((answer['settings']['goal'], answer['settings']['blockSetup']), ('endurance', 'same_gear'))
        self.assertEqual(answer['effective']['blockSetup'], 'same_gear')

    def test_invalid_puts(self):
        cases = [({'goal': 'speed'}, 'settings.goal must be one of'),
                 ({'split': {'type': 'custom'}}, 'rotation is required'),
                 ({'length': {'source': 'custom', 'minMinutes': 5, 'maxMinutes': 30}}, 'whole number of minutes'),
                 ({'blockSetup': 'mixed'}, 'settings.blockSetup must be one of'),
                 ({'weights': True}, 'unknown field')]
        for settings, words in cases:
            status, _, value = self.app.request('PUT', SETTINGS, {'settings': settings})
            self.assertEqual(status, 400, settings)
            self.assertEqual(list(value), ['error'])
            self.assertIn(words, value['error'])
        for body in ({'goal': 'strength'}, {'settings': {}, 'extra': 1}, ['settings']):
            status, _, value = self.app.request('PUT', SETTINGS, body)
            self.assertEqual(status, 400, body)
            self.assertIn('Send {"settings": {...}}', value['error'])
        self.assertFalse((self.app.state / 'daily-lift-settings.json').exists())
        self.assertEqual([a for a in self.app.audit() if a['action'] == 'daily-lift-settings'], [])

    def test_read_only_profile_and_other_methods(self):
        status, _, value = self.app.request('PUT', '/v1/profiles/beta/daily-lift/settings', {'settings': {}})
        self.assertEqual((status, value), (403, {'error': 'You cannot change this profile'}))
        self.assertEqual(self.app.request('DELETE', SETTINGS)[0], 404)
        self.assertEqual(self.app.request('POST', SETTINGS, {'settings': {}})[0], 404)
        self.assertEqual(self.app.request('GET', '/v1/profiles/gamma/daily-lift/settings')[0], 404)

    def test_date_query(self):
        tomorrow = (self.backend.state.today + datetime.timedelta(days=1)).isoformat()
        self.assertEqual(self.get(SETTINGS + '?date=' + tomorrow)['effective']['date'], tomorrow)
        far = (self.backend.state.today + datetime.timedelta(days=40)).isoformat()
        for query in ('?date=' + far, '?date=tomorrow', '?date=%s&date=%s' % (tomorrow, tomorrow)):
            status, _, value = self.app.request('GET', SETTINGS + query)
            self.assertEqual(status, 400, query)

    def test_tonal_values_missing(self):
        self.backend.state.goal_name = None
        self.backend.state.duration = None
        effective = self.get(SETTINGS)['effective']
        self.assertEqual((effective['goal'], effective['goalSource'], effective['tonalGoal']), ('muscle', 'default', None))
        self.assertEqual((effective['minMinutes'], effective['maxMinutes'], effective['lengthSource']),
                         (20, 60, 'default'))

    def test_damaged_settings_file_means_defaults(self):
        (self.app.state / 'daily-lift-settings.json').write_text('{not json')
        self.assertEqual(self.get(SETTINGS)['settings']['split']['type'], 'auto')
        self.put({'goal': 'strength'})
        self.assertEqual(self.get(SETTINGS)['settings']['goal'], 'strength')


class SettingsBudgetTests(Base):
    extra = {'daily_lift': {'policy': {'familiar_movements_only': False}, 'settings_writes_per_profile_per_day': 2,
                            'writes_per_profile_per_day': 3}}

    def test_settings_have_their_own_cap(self):
        before = self.get('/v1/status')['profiles'][0]['writeBudget']
        self.put({'goal': 'strength'})
        self.put({'goal': 'muscle'})
        self.put({'goal': 'muscle'})                        # unchanged: not counted
        status, headers, value = self.app.request('PUT', SETTINGS, {'settings': {'goal': 'endurance'}})
        self.assertEqual(status, 429)
        self.assertEqual(headers.get('retry-after'), '3600')
        self.assertIn('Settings change limit', value['error'])
        self.assertEqual(self.get(SETTINGS)['settings']['goal'], 'muscle')
        self.assertEqual(self.get('/v1/status')['profiles'][0]['writeBudget'], before)      # the plan budget is untouched
        self.assertEqual(self.app.audit()[-1]['result'], 'refused-budget')
        status, _, _ = self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + self.today(), plan(block(PRESS, FLY)))
        self.assertEqual(status, 201)


class NextDayTests(Base):
    def test_rotation_from_history(self):
        native, today = T.NATIVE_A, self.backend.state.today
        day = lambda n: today - datetime.timedelta(days=n)   # noqa: E731
        self.history(native, [
            home_row(native, day(1), [(ROW, 3), (CURL, 3), (CRUNCH, 3)], 'pull'),
            home_row(native, day(2), [(SQUAT, 5)], 'legs'),
            home_row(native, day(3), [(PRESS, 3), (FLY, 3), (ROPE, 3), (CRUNCH, 2)], 'push'),
            home_row(native, day(20), [(SQUAT, 5)], 'old')])
        answer = self.put({'split': {'type': 'push_pull_legs'}})
        nxt = answer['effective']['nextDay']
        self.assertEqual((nxt['type'], nxt['label']), ('push', 'Push'))
        self.assertEqual(nxt['lastDone'], {'push': day(3).isoformat(), 'pull': day(1).isoformat(),
                                           'legs': day(2).isoformat()})
        self.assertIn('last done 3 days ago', nxt['reason'])
        self.assertEqual(self.get(SETTINGS + '?date=' + day(1).isoformat())['effective']['nextDay']['type'], 'pull')
        self.assertEqual(self.put({'split': {'type': 'custom', 'rotation': ['legs', 'core']}})
                         ['effective']['nextDay']['type'], 'legs')
        self.assertIsNone(self.put({'split': {'type': 'auto'}})['effective']['nextDay'])


class MovementFieldTests(Base):
    def test_arm_fields_are_added_last(self):
        items = {m['id']: m for m in self.get('/v1/movements')['items']}
        self.assertEqual(list(items[PRESS])[-2:], ['armHeight', 'armAngle'])
        self.assertEqual((items[PRESS]['armHeight'], items[PRESS]['armAngle']), ('middle', 'middle'))
        self.assertEqual((items[ROPE]['armHeight'], items[ROPE]['armAngle']), ('high', 'high'))
        self.assertEqual((items[NOARM]['armHeight'], items[NOARM]['armAngle']), (None, None))
        self.assertEqual((items[fb.OFF]['armHeight'], items[fb.OFF]['armAngle']), (None, None))
        stats = {m['movementId']: m for m in self.get('/v1/profiles/alpha/movements')['items']}
        self.assertEqual(list(stats[fb.BAR])[-2:], ['armHeight', 'armAngle'])
        self.assertEqual((stats[fb.BAR]['armHeight'], stats[fb.BAR]['armAngle']), ('low', 'low'))
        detail = self.get('/v1/profiles/alpha/movements/' + fb.BAR)
        self.assertEqual(list(detail['movement'])[-2:], ['armHeight', 'armAngle'])
        self.assertNotIn('armHeight', detail['stat'])


class PlanRuleTests(Base):
    def validate(self, body):
        status, _, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/%s/validate' % self.today(), body)
        self.assertEqual(status, 200, value)
        return value

    def test_same_is_the_default(self):
        good = self.validate(plan(block(PRESS, FLY), block(ROPE, CRUNCH), block(ROW, CURL)))
        self.assertEqual((good['ok'], good['errors']), (False, [good['errors'][0]]))
        self.assertIn('blocks[2]', good['errors'][0])              # Row (Handles) and Curl (StraightBar) differ
        ok = self.validate(plan(block(PRESS, FLY), block(ROPE, CRUNCH), block(CURL, SQUAT)))
        self.assertEqual((ok['ok'], ok['errors']), (True, []))
        mixed = self.validate(plan(block(PRESS, ROPE), block(NOARM, PRESS)))
        self.assertFalse(mixed['ok'])
        self.assertEqual(len(mixed['errors']), 2)
        self.assertIn('blocks[0]: block setup "same" means one gear and arm position per block, but this block '
                      'mixes Press move (Handles, arm height middle, arm angle middle); Rope move (Rope, arm height '
                      'high, arm angle high)', mixed['errors'][0])
        self.assertIn('Unmapped move has no arm position in the catalog, so it must be alone', mixed['errors'][1])
        self.assertTrue(self.validate(plan(block(NOARM), block(PRESS)))['ok'])

    def test_post_follows_the_rule_and_spends_nothing_when_refused(self):
        before = self.get('/v1/status')['profiles'][0]['writeBudget']['used']
        status, _, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + self.today(),
                                            plan(block(PRESS, ROPE)))
        self.assertEqual(status, 400)
        self.assertTrue(value['error'].startswith('The plan is not allowed: blocks[0]: block setup "same"'))
        self.assertEqual(len(value['errors']), 1)
        self.assertEqual(self.get('/v1/status')['profiles'][0]['writeBudget']['used'], before)
        status, _, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + self.today(),
                                            plan(block(PRESS, FLY), block(ROPE)))
        self.assertEqual(status, 201, value)

    def test_same_gear_and_any(self):
        self.put({'blockSetup': 'same_gear'})
        self.assertTrue(self.validate(plan(block(PRESS, ROW, NOARM)))['ok'])
        refused = self.validate(plan(block(PRESS, ROPE)))
        self.assertIn('mixes Press move (Handles); Rope move (Rope)', refused['errors'][0])
        self.put({'blockSetup': 'any'})
        self.assertTrue(self.validate(plan(block(PRESS, ROPE, NOARM)))['ok'])

    def test_d2_errors_come_first(self):
        value = self.validate(plan(block(PRESS, ROPE, rounds=9)))
        self.assertEqual(value['errors'], ['blocks[0].rounds: must be a whole number 1..5'])

    def test_rule_is_per_profile(self):
        self.put({'blockSetup': 'any'})
        status, _, value = self.app.request('POST', '/v1/profiles/beta/daily-lift/%s/validate' % self.today(),
                                            plan(block(PRESS, ROPE)))
        self.assertEqual(status, 200)
        self.assertFalse(value['ok'])


class OldRuleConfigTests(Base):
    extra = {'daily_lift': {'policy': {'familiar_movements_only': False}, 'default_block_setup': 'any'}}

    def test_config_default(self):
        self.assertEqual(self.get(SETTINGS)['settings']['blockSetup'], 'any')
        self.assertTrue(self.validate_ok(plan(block(PRESS, ROPE))))
        self.put({'blockSetup': 'same'})
        self.assertFalse(self.validate_ok(plan(block(PRESS, ROPE))))

    def validate_ok(self, body):
        return self.app.request('POST', '/v1/profiles/alpha/daily-lift/%s/validate' % self.today(), body)[2]['ok']


class OlderBackendSettingsTests(Base):
    def test_settings_work_without_a_daily_lift_slot(self):
        self.backend.state.daily_lift = False
        answer = self.get(SETTINGS)
        self.assertEqual(answer['effective']['date'], self.app.companion.calendar()['date'])
        self.assertEqual(self.put({'goal': 'strength'})['settings']['goal'], 'strength')


class TurnedOffTests(Base):
    extra = {'daily_lift': {'enabled': False}}

    def test_settings_routes_follow_the_switch(self):
        status, _, value = self.app.request('GET', SETTINGS)
        self.assertEqual((status, value), (404, {'error': 'Daily Lift routes are turned off'}))


class ConfigTests(unittest.TestCase):
    def test_bad_settings_config_is_refused(self):
        import tempfile
        for lift in ({'default_block_setup': 'mixed'}, {'default_minutes': [50, 40]}, {'default_minutes': [5, 40]},
                     {'settings_writes_per_profile_per_day': 0}):
            with tempfile.TemporaryDirectory() as folder, fb.FakeBackend() as backend:
                with self.assertRaises(SystemExit):
                    T.Running(backend, folder, T.DEV, daily_lift=lift)


if __name__ == '__main__':
    unittest.main()
