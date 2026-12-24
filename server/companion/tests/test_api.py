"""End-to-end: the companion in front of the fake backend (synthetic data). No network beyond 127.0.0.1."""
from http.server import ThreadingHTTPServer
from pathlib import Path
import copy
import datetime
import http.client
import io
import json
import os
import re
import sys
import tempfile
import threading
import unittest
import uuid

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))
import builder  # noqa: E402
import companion_api as C  # noqa: E402
import dailylift  # noqa: E402
import fake_backend as fb  # noqa: E402
import tokens  # noqa: E402

NATIVE_A = fb.PROFILES['profile-a']['native']
NATIVE_B = fb.PROFILES['profile-b']['native']
USER = {'name': 'Person A', 'profile': 'alpha', 'read': ['alpha', 'beta'], 'write': ['alpha']}
DEV = {'modes': ['loopback-dev'], 'dev_user': 'Person A', 'users': {'Person A': USER}}
PLAN = {'title': 'Upper strength', 'blocks': [{'rounds': 2, 'restSec': 45, 'items': [
    {'movementId': fb.BAR, 'reps': 8}, {'movementId': fb.ONE_SIDED, 'reps': 10}]}]}


class LockedLog(io.StringIO):
    def __init__(self):
        super().__init__()
        self.lock = threading.Lock()

    def write(self, text):
        with self.lock:
            return super().write(text)


class Running:
    """One companion (real Handler, real Companion) on an ephemeral loopback port."""

    def __init__(self, backend, folder, identity, **extra):
        self.config = {'listen': {'host': '127.0.0.1', 'port': 0},
                       'backend': {'base': 'http://127.0.0.1:%d' % backend.port,
                                   'host_header': '127.0.0.1:%d' % backend.port},
                       'profiles': {'alpha': 'profile-a', 'beta': 'profile-b'}, 'identity': identity,
                       'state_dir': str(Path(folder) / 'state')}
        self.config.update(extra)
        self.companion = C.Companion(self.config)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), C.Handler)
        self.server.companion = self.companion
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.state = Path(self.config['state_dir'])

    def close(self):
        self.server.shutdown()
        self.server.server_close()

    def request(self, method, path, body=None, headers=None, raw=None):
        conn = http.client.HTTPConnection('127.0.0.1', self.port, timeout=30)
        try:
            data = raw if raw is not None else (None if body is None else json.dumps(body).encode())
            sent = dict(headers or {})
            if data is not None and 'Content-Type' not in sent:
                sent['Content-Type'] = 'application/json'
            conn.request(method, path, body=data, headers=sent)
            response = conn.getresponse()
            payload = response.read()
            kind = response.getheader('Content-Type') or ''
            value = json.loads(payload) if payload and kind.startswith('application/json') else payload
            return response.status, {k.lower(): v for k, v in response.getheaders()}, value
        finally:
            conn.close()

    def audit(self):
        path = self.state / 'writes.jsonl'
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []


# These tests mix several kinds of gear in one block, so they run with block setup "any"; test_settings_api.py covers
# the default "same".
ANY_GEAR = {'default_block_setup': 'any'}


class Base(unittest.TestCase):
    identity = DEV
    extra = {'daily_lift': dict(ANY_GEAR)}

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.backend = fb.FakeBackend().__enter__()
        self.log = LockedLog()
        self._stderr, sys.stderr = sys.stderr, self.log
        self.app = Running(self.backend, self.tmp.name, self.identity_for(), **self.extra)

    def identity_for(self):
        return self.identity

    def tearDown(self):
        self.app.close()
        self.backend.__exit__()
        sys.stderr = self._stderr
        self.tmp.cleanup()

    def get(self, path, **headers):
        status, _, value = self.app.request('GET', path, headers=headers)
        self.assertEqual(status, 200, value)
        return value

    def today(self):
        return self.backend.state.today.isoformat()


class ReadTests(Base):
    def test_health_and_me_keep_version_one_fields(self):
        self.assertEqual(self.get('/v1/health'), {'ok': True, 'version': 1, 'backend': True, 'apiVersion': 2})
        me = self.get('/v1/me')
        self.assertEqual(me['version'], 1)
        self.assertEqual(me['apiVersion'], 2)
        self.assertEqual(me['user'], {'name': 'Person A', 'profile': 'alpha', 'via': 'loopback-dev'})
        self.assertEqual(me['profiles'], [
            {'key': 'alpha', 'name': 'Person A', 'nativeUserId': NATIVE_A, 'color': '#3366ff', 'canWrite': True},
            {'key': 'beta', 'name': 'Person B', 'nativeUserId': NATIVE_B, 'color': '#ff6633', 'canWrite': False}])

    def test_activity_list(self):
        page = self.get('/v1/profiles/alpha/activities?limit=3&offset=1')
        self.assertEqual((page['total'], page['offset'], page['limit'], len(page['items'])), (8, 1, 3, 3))
        first = page['items'][0]
        self.assertEqual({k: first[k] for k in ('title', 'durationSec', 'volumeLb', 'reps', 'workJ', 'hasSets', 'source')},
                         {'title': 'Home workout 1', 'durationSec': 1800, 'volumeLb': 1040, 'reps': 26, 'workJ': 5000,
                          'hasSets': True, 'source': 'home'})
        self.assertEqual(page['items'][1]['title'], 'Home workout 2')
        everything = self.get('/v1/profiles/alpha/activities?limit=100')['items']
        self.assertTrue(all(row['hasSets'] and row['source'] == 'home' for row in everything))
        self.assertEqual(page['provenance']['dataSource'], 'all-workouts')
        status, _, _ = self.app.request('GET', '/v1/profiles/alpha/activities?limit=0')
        self.assertEqual(status, 400)

    def test_home_detail_units_from_the_recording(self):
        ident = fb.tid('profile-a-home-0')
        detail = self.get('/v1/profiles/alpha/activities/' + ident)
        self.assertEqual(detail['source'], 'home')
        self.assertEqual(detail['calories'], 150)
        self.assertEqual(detail['heartRateSummary'],
                         {'avgBpm': 110, 'maxBpm': 140, 'minBpm': 70, 'samples': 3, 'source': 'Synthetic'})
        self.assertEqual([m['movementId'] for m in detail['movements']], [fb.BAR, fb.ONE_SIDED])   # no rest group
        bar, one = detail['movements']
        self.assertEqual(bar['sets'][0]['weightLb'], 40)                # the row's own weight
        self.assertEqual(bar['sets'][0]['volumeLb'], 400)               # weight x reps
        self.assertEqual(bar['sets'][0]['units'], {'perMotorLb': 40.0, 'displayedLb': 80.0, 'volumeLb': 800.0,
                                                   'weightBasis': 'per-motor', 'repsPerSide': None})
        self.assertEqual(bar['units']['topDisplayedLb'], 80.0)
        self.assertEqual(one['sets'][0]['units']['repsPerSide'], [8, 7])
        self.assertEqual(one['sets'][0]['units']['volumeLb'], 240.0)
        self.assertEqual(detail['provenance']['dataSource'], 'native-saved-local-recording')

    def test_movement_catalog_extended(self):
        items = self.get('/v1/movements')['items']
        self.assertEqual([m['name'] for m in items], sorted(m['name'] for m in fb.CATALOG))
        bar = next(m for m in items if m['id'] == fb.BAR)
        self.assertEqual({k: bar[k] for k in ('accessory', 'onMachine', 'countReps', 'twoSided', 'bodyRegion', 'family')},
                         {'accessory': 'StraightBar', 'onMachine': True, 'countReps': True, 'twoSided': False,
                          'bodyRegion': 'UPPER BODY', 'family': 'Press'})
        self.assertEqual(bar['disabledModes'], ['chains', 'spotter'])
        self.assertEqual(bar['planModes'], ['eccentric', 'burnout', 'dropSet'])          # what a plan may set
        off = next(m for m in items if m['id'] == fb.OFF)
        self.assertEqual((off['offMachineAccessories'], off['accessory'], off['disabledModes']), (['Mat'], None, []))
        self.assertEqual(off['planModes'], [])
        self.assertTrue(next(m for m in items if m['id'] == fb.GENERIC_MOVE)['generic'])

    def test_plan_modes_follow_the_backend_rule(self):
        import dailylift
        base = fb.movement(fb.BAR, 'Movement A', 'StraightBar')
        self.assertEqual(dailylift.plan_modes(base), ['eccentric', 'burnout', 'dropSet'])
        missing = dict(base, onMachineInfo={k: v for k, v in base['onMachineInfo'].items() if k != 'burnoutDisabled'})
        self.assertEqual(dailylift.plan_modes(missing), ['eccentric', 'dropSet'])        # a missing key allows nothing
        odd = dict(base, onMachineInfo=dict(base['onMachineInfo'], eccentricDisabled=0, resistanceType='Standard'))
        self.assertEqual(dailylift.plan_modes(odd), ['burnout', 'dropSet'])              # exactly false only
        other = dict(base, onMachineInfo=dict(base['onMachineInfo'], resistanceType='Isokinetic'))
        self.assertEqual(dailylift.plan_modes(other), [])                               # standard resistance only
        self.assertEqual(dailylift.plan_modes(dict(base, onMachine=False)), [])
        self.assertEqual(dailylift.plan_modes(None), [])

    def test_movement_stats_and_detail(self):
        stats = self.get('/v1/profiles/alpha/movements')
        self.assertEqual([s['movementId'] for s in stats['items']], [fb.BAR, fb.ONE_SIDED, fb.HANDLE, fb.OFF])
        self.assertEqual(stats['items'][0]['best1RMLb'], 120)
        self.assertEqual(stats['items'][0]['accessory'], 'StraightBar')
        detail = self.get('/v1/profiles/alpha/movements/' + fb.BAR)
        self.assertEqual(detail['stat']['totalSets'], 20)
        self.assertEqual(detail['movement']['disabledModes'], ['chains', 'spotter'])
        self.assertEqual([s['source'] for s in detail['sessions']], ['home'] * 8)
        for session in detail['sessions']:
            self.assertEqual(session['sets'][0]['units']['volumeLb'], 800.0)     # found through the activity window
            self.assertEqual(session['units'], {'weightBasis': 'per-motor', 'topPerMotorLb': 40.0, 'topDisplayedLb': 80.0,
                                                'volumeLb': 800})
            self.assertEqual(session['topWeightLb'], 40)

    def test_summary(self):
        summary = self.get('/v1/profiles/alpha/summary')
        self.assertEqual(sorted(summary['dashboard']), sorted(['weeks', 'days', 'trend', 'lifts', 'bests', 'mix',
                                                               'recent', 'summary']))
        self.assertEqual(summary['streak'], {'currentWeeks': 2, 'maxWeeks': 5})
        self.assertEqual(summary['totals']['volumeLb'], 12345)
        self.assertTrue(summary['provenance']['streak']['frozen'])
        self.assertFalse(summary['provenance']['totals']['frozen'])

    def test_readiness(self):
        value = self.get('/v1/profiles/alpha/readiness')
        self.assertEqual(value['muscles'], [{'muscle': 'Chest', 'readiness': 80}, {'muscle': 'Back', 'readiness': 100},
                                            {'muscle': 'Legs', 'readiness': 92.5}])
        self.assertEqual((value['basis'], value['workoutsInWindow']), ('estimated', 2))
        self.assertEqual(value['window'], {'hours': 96, 'source': 'companion-config'})

    def test_preferences_whitelist(self):
        status, _, raw = self.app.request('GET', '/v1/profiles/alpha/preferences')
        self.assertEqual(status, 200)
        text = json.dumps(raw)
        for private in fb.PRIVATE_USER_VALUES + ('heightInches', 'weightPounds', 'email', 'dateOfBirth'):
            self.assertNotIn(private, text)
        self.assertEqual(raw['level'], 'Intermediate')
        self.assertEqual(raw['primaryGoal'], {'goalId': fb.tid('goal-1'), 'name': 'Synthetic goal'})
        self.assertEqual(raw['goals'], [{'goalId': fb.tid('teg-1'), 'name': 'Synthetic training goal', 'tier': 1}])
        self.assertEqual((raw['workoutsPerWeek'], raw['durationMinSec'], raw['durationMaxSec']), (3, 1800, 2700))

    def test_other_profile_and_unknown_paths(self):
        self.assertEqual(self.app.request('GET', '/v1/profiles/gamma/summary')[0], 404)
        self.assertEqual(self.app.request('GET', '/v1/nothing')[0], 404)
        self.assertEqual(self.app.request('GET', '/v1/profiles/alpha/live')[0], 501)
        self.assertEqual(self.get('/v1/profiles/beta/summary')['totals']['workouts'], 8)
        status, headers, value = self.app.request('GET', '/v1/assets/' + fb.tid('img') + '?w=64')
        self.assertEqual((status, headers['content-type'], headers['cache-control']), (200, 'image/png', 'private, max-age=86400'))

    def test_backend_gates_respected(self):
        self.get('/v1/profiles/alpha/summary')
        for method, path, headers in self.backend.state.requests:
            self.assertEqual(headers.get('Host'), '127.0.0.1:%d' % self.backend.port, path)
            self.assertNotIn('Origin', headers)


class CustomWorkoutTests(Base):
    def test_list_found_at_runtime(self):
        items = self.get('/v1/profiles/alpha/custom-workouts')['items']
        self.assertEqual([i['workoutId'] for i in items], [fb.tid('custom-1')])
        self.assertFalse(items[0]['madeHere'])
        self.assertEqual(self.get('/v1/profiles/beta/custom-workouts')['items'], [])

    def test_create_detail_delete_and_masked_audit(self):
        request = {'title': 'Phone made', 'blocks': [{'rounds': 2, 'items': [{'movementId': fb.BAR, 'reps': 8,
                                                                               'eccentric': True}]}]}
        status, _, made = self.app.request('POST', '/v1/profiles/alpha/custom-workouts', request)
        self.assertEqual(status, 201, made)
        listed = self.get('/v1/profiles/alpha/custom-workouts')['items']
        self.assertTrue(next(i for i in listed if i['workoutId'] == made['workoutId'])['madeHere'])
        detail = self.get('/v1/profiles/alpha/custom-workouts/' + made['workoutId'])
        self.assertTrue(detail['blocks'][0]['items'][0]['eccentric'])
        self.assertEqual(self.app.request('DELETE', '/v1/profiles/alpha/custom-workouts/' + fb.tid('custom-1'))[0], 403)
        self.assertEqual(self.app.request('DELETE', '/v1/profiles/alpha/custom-workouts/' + made['workoutId'])[0], 204)
        self.assertEqual(self.app.request('GET', '/v1/profiles/alpha/custom-workouts/' + fb.tid('program-1'))[0], 404)
        self.assertEqual(self.app.request('POST', '/v1/profiles/beta/custom-workouts', request)[0], 403)
        audit = self.app.audit()
        self.assertEqual([a['action'] for a in audit], ['create', 'delete'])
        text = json.dumps(audit)
        self.assertNotIn(made['workoutId'], text)
        self.assertNotIn('Phone made', text)
        self.assertEqual(audit[0]['workoutRef'], C._ref(made['workoutId']))

    def test_phone_request_with_round_modes(self):
        # The phone's builder may send warmUpSet / lastSet too (it does not yet); the detail reads them back.
        request = {'title': 'Phone modes', 'blocks': [{'rounds': 3, 'items': [
            {'movementId': fb.BAR, 'reps': 8, 'warmUpSet': True, 'lastSet': 'dropSet', 'eccentric': True}]}]}
        status, _, made = self.app.request('POST', '/v1/profiles/alpha/custom-workouts', request)
        self.assertEqual(status, 201, made)
        stored = self.backend.state.workouts[made['workoutId']]
        self.assertEqual([(x['warmUp'], x['dropSet'], x['eccentric'], x['weightPercentage']) for x in stored['sets']
                          if x['movementId'] == fb.BAR], [(True, False, True, 60), (False, False, True, 100),
                                                          (False, True, False, 100)])
        item = self.get('/v1/profiles/alpha/custom-workouts/' + made['workoutId'])['blocks'][0]['items'][0]
        self.assertEqual((item['warmUpSet'], item['lastSet'], item['warmUp'], item['dropSet'], item['eccentric']),
                         (True, 'dropSet', True, True, True))


class ConfiguredGroupTests(Base):
    extra = {'custom_workouts_group_id': fb.PERSONAL_GROUP}

    def test_configured_group_needs_no_lookup(self):
        items = self.get('/v1/profiles/alpha/custom-workouts')['items']
        self.assertEqual([i['workoutId'] for i in items], [fb.tid('custom-1')])
        self.assertFalse([p for _, p, _ in self.backend.state.requests if p.startswith('/v6/api/workouts/')])


class DailyLiftTests(Base):
    def post_plan(self, plan=PLAN, date=None, **extra):
        body = dict(plan, **extra)
        return self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + (date or self.today()), body)

    def test_plan_create_retry_revise_complete_clear(self):
        today = self.today()
        listing = self.get('/v1/profiles/alpha/daily-lift')
        self.assertEqual((listing['items'], listing['today'], listing['calendarSource']), ([], today, 'backend'))
        expected = dailylift.workout_id(NATIVE_A, today, 1)
        status, _, check = self.app.request('POST', '/v1/profiles/alpha/daily-lift/%s/validate' % today, PLAN)
        self.assertEqual((status, check['ok'], check['workoutId'], check['summary']['workingSets']), (200, True, expected, 4))
        self.assertEqual(self.backend.state.assignments, {})              # a dry run writes nothing
        status, _, first = self.post_plan(provenance={'model': 'test-model', 'rationale': 'Light day.'})
        self.assertEqual((status, first['workoutId'], first['revision'], first['result']), (201, expected, 1, 'created'))
        stored = self.backend.state.workouts[expected]
        self.assertEqual(stored['chips'], [{'label': 'Daily Lift'}])
        self.assertEqual(stored['type'], 'Custom')
        self.assertTrue(all(s['weightPercentage'] == 100 for s in stored['sets']))
        status, _, again = self.post_plan(provenance={'model': 'test-model', 'rationale': 'Light day.'})
        self.assertEqual((status, again['workoutId'], again['result']), (200, expected, 'unchanged'))
        row = self.backend.state.assignments[(NATIVE_A, today)]
        self.assertEqual(row['provenance'], {'source': 'companion', 'model': 'test-model', 'rationale': 'Light day.',
                                             'requestedBy': 'Person A'})
        self.assertEqual(row['requestedBy'], 'Person A')        # the slot's own requester column, from the header
        listing = self.get('/v1/profiles/alpha/daily-lift')
        self.assertEqual([(i['date'], i['workoutId'], i['status']) for i in listing['items']], [(today, expected, 'planned')])
        self.assertEqual(listing['items'][0]['requestedBy'], 'Person A')
        done = dict(self.backend.state.histories[NATIVE_A][0], id=fb.tid('done-row'), workoutId=expected)
        self.backend.state.histories[NATIVE_A].insert(0, done)
        item = self.get('/v1/profiles/alpha/daily-lift')['items'][0]
        self.assertEqual((item['status'], item['activityId']), ('completed', fb.tid('done-row')))
        changed = dict(PLAN, title='Upper strength, shorter')
        status, _, second = self.post_plan(changed)
        self.assertEqual((status, second['revision']), (201, 2))
        self.assertEqual(second['workoutId'], dailylift.workout_id(NATIVE_A, today, 2))
        status, _, back = self.post_plan()                               # the first plan again: its own id
        self.assertEqual((status, back['workoutId'], back['revision'], back['result']), (201, expected, 1, 'assigned'))
        self.assertEqual(self.app.request('DELETE', '/v1/profiles/alpha/daily-lift/' + today)[0], 204)
        self.assertEqual(self.get('/v1/profiles/alpha/daily-lift')['items'], [])
        writes = [(m, h) for m, p, h in self.backend.state.requests if '/daily-lift/' in p and m != 'GET']
        self.assertTrue(writes)
        for method, headers in writes:
            # The Daily Lift slot reads the requester from X-Local-Requested-By only.
            self.assertEqual((headers.get('Request-Tag'), headers.get('X-Local-Requested-By')), (NATIVE_A, 'Person A'))
            self.assertNotIn('X-HomeGym-Requested-By', headers)
        actions = [a['action'] for a in self.app.audit()]
        self.assertEqual(actions.count('daily-lift-create'), 4)
        self.assertEqual(actions[-1], 'daily-lift-clear')
        audit_text = json.dumps(self.app.audit())
        for secret in (expected, 'Light day.', 'Upper strength', 'test-model'):
            self.assertNotIn(secret, audit_text)

    def test_assign_existing_custom(self):
        today = self.today()
        body = {'workoutId': fb.tid('custom-1'), 'provenance': {'source': 'phone'}}
        status, _, value = self.app.request('PUT', '/v1/profiles/alpha/daily-lift/' + today, body)
        self.assertEqual((status, value['result']), (201, 'assigned'))
        self.assertEqual(self.backend.state.assignments[(NATIVE_A, today)]['requestedBy'], 'Person A')
        self.assertEqual(self.app.request('PUT', '/v1/profiles/alpha/daily-lift/' + today, body)[2]['result'], 'unchanged')
        status, _, value = self.app.request('PUT', '/v1/profiles/alpha/daily-lift/' + today, {'workoutId': fb.tid('nope')})
        self.assertEqual(status, 404)
        self.assertEqual(self.app.request('PUT', '/v1/profiles/alpha/daily-lift/' + today, {'id': 'x'})[0], 400)

    def test_refusals(self):
        today = self.backend.state.today
        far = (today.toordinal() + 15)
        status, _, value = self.post_plan(date=datetime.date.fromordinal(far).isoformat())
        self.assertEqual(status, 400)
        heavy = {'title': 'Heavy', 'blocks': [{'items': [{'movementId': fb.BAR, 'reps': 5, 'weight': 100}]}]}
        status, _, value = self.post_plan(heavy)
        self.assertEqual(status, 400)
        self.assertTrue(any('weight' in e for e in value['errors']), value)
        status, _, value = self.post_plan(blocks=[{'items': [{'movementId': fb.NEW, 'reps': 5}]}])
        self.assertEqual(status, 400)
        self.assertTrue(any('no recorded weight' in e for e in value['errors']))
        self.assertEqual(self.post_plan(provenance={'rationale': 'two\nlines'})[0], 400)
        self.assertEqual(self.post_plan(provenance={'secret': 'x'})[0], 400)
        self.assertEqual(self.post_plan(provenance={'rationale': 'see https://example.invalid'})[0], 400)
        for rationale in ('open javascript:alert(1)', 'call tel:+15550100', 'one\u2028two', 'zero\u200bwidth'):
            self.assertEqual(self.post_plan(provenance={'rationale': rationale})[0], 400, rationale)
        self.assertEqual(self.post_plan(title='Upper\u2029strength')[0], 400)
        self.assertEqual(self.app.request('POST', '/v1/profiles/beta/daily-lift/' + today.isoformat(), PLAN)[0], 403)
        self.assertEqual(self.backend.state.assignments, {})

    def test_open_workout_conflict_passes_through(self):
        status, _, first = self.post_plan()
        self.backend.state.open_workouts.add(first['workoutId'])
        status, _, value = self.post_plan(dict(PLAN, title='Something else'))
        self.assertEqual(status, 409)
        self.assertIn('in progress', value['error'])
        self.assertEqual(self.app.request('DELETE', '/v1/profiles/alpha/daily-lift/' + self.today())[0], 409)

    def test_if_none_match_never_replaces_another_daily_lift(self):
        today = self.today()
        path = '/v1/profiles/alpha/daily-lift/' + today
        only_if_empty = {'If-None-Match': '*'}
        status, _, first = self.app.request('POST', path, PLAN, only_if_empty)
        self.assertEqual((status, first['result']), (201, 'created'))
        status, _, again = self.app.request('POST', path, PLAN, only_if_empty)        # the same plan: still a no-op
        self.assertEqual((status, again['workoutId'], again['result']), (200, first['workoutId'], 'unchanged'))
        used = self.get('/v1/status')['profiles'][0]['writeBudget']['used']
        status, _, value = self.app.request('POST', path, dict(PLAN, title='Another plan'), only_if_empty)
        self.assertEqual(status, 412, value)
        self.assertIn('already has a Daily Lift', value['error'])
        status, _, value = self.app.request('PUT', path, {'workoutId': fb.tid('custom-1')}, only_if_empty)
        self.assertEqual(status, 412, value)
        self.assertEqual(self.backend.state.assignments[(NATIVE_A, today)]['workoutId'], first['workoutId'])
        self.assertEqual(self.get('/v1/status')['profiles'][0]['writeBudget']['used'], used)   # refusals cost nothing
        self.assertEqual(self.app.audit()[-1]['result'], 'refused-412')
        self.assertEqual(self.app.request('POST', path, PLAN, {'If-None-Match': '"abc"'})[0], 400)
        self.assertEqual(self.app.request('DELETE', path, headers=only_if_empty)[0], 400)
        status, _, value = self.app.request('PUT', path, {'workoutId': fb.tid('custom-1')})   # no header: replaces
        self.assertEqual((status, value['result']), (201, 'assigned'))
        future = (self.backend.state.today + datetime.timedelta(days=2)).isoformat()
        status, _, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + future, PLAN, only_if_empty)
        self.assertEqual(status, 201, value)                                            # an empty date is fine

    def test_id_taken_by_other_content_moves_to_next_revision(self):
        today = self.today()
        taken = dailylift.workout_id(NATIVE_A, today, 1)
        self.backend.state.workouts[taken] = {'id': taken, 'type': 'Custom', 'title': 'Other', 'userId': NATIVE_A,
                                              'sets': []}
        status, _, value = self.post_plan()
        self.assertEqual((status, value['revision']), (201, 2))
        self.assertEqual(value['workoutId'], dailylift.workout_id(NATIVE_A, today, 2))


MODE_PLAN = {'title': 'Push', 'durationSec': 2400, 'blocks': [{'rounds': 4, 'restSec': 30, 'items': [
    {'movementId': fb.BAR, 'reps': 8, 'warmUpSet': True, 'lastSet': 'burnout', 'eccentric': True, 'spotter': True},
    {'movementId': fb.ONE_SIDED, 'reps': 10, 'lastSet': 'dropSet', 'eccentric': True}]}]}


class ModeTests(Base):
    """Daily Lift plans with modes and a planned duration."""

    def setUp(self):
        super().setUp()
        allowed = dict(fb.CATALOG[0], onMachineInfo=dict(fb.CATALOG[0]['onMachineInfo'], spotterDisabled=False))
        self.backend.state.catalog = [allowed] + list(fb.CATALOG[1:])
        self.app.companion._catalog = None                    # read the changed catalog

    def path(self, suffix=''):
        return '/v1/profiles/alpha/daily-lift/' + self.today() + suffix

    def test_validate_reports_the_modes_and_the_duration(self):
        status, _, value = self.app.request('POST', self.path('/validate'), MODE_PLAN)
        self.assertEqual((status, value['ok']), (200, True), value)
        summary = value['summary']
        self.assertEqual((summary['workingSets'], summary['warmUpSets'], summary['estimatedDurationSec'],
                          summary['estimatedMin']), (8, 1, 2400, 40))
        self.assertEqual(summary['builderEstimateSec'], builder.to_minute(8 * 20 + 4 * (8 + 10) * 4 + 7 * 30))

    def test_write_lays_out_the_modes(self):
        status, _, value = self.app.request('POST', self.path(), MODE_PLAN)
        self.assertEqual(status, 201, value)
        self.assertEqual((value['durationSec'], value['workingSets']), (2400, 8))
        stored = self.backend.state.workouts[value['workoutId']]
        self.assertEqual(stored['duration'], 2400)
        def flags(movement):
            return [({f for f in builder.FLAGS if x[f]}, x['weightPercentage']) for x in stored['sets']
                    if x['movementId'] == movement]
        self.assertEqual(flags(fb.BAR), [({'warmUp', 'eccentric', 'spotter'}, 60), ({'eccentric', 'spotter'}, 100),
                                         ({'eccentric', 'spotter'}, 100), ({'burnout', 'eccentric'}, 100)])
        self.assertEqual(flags(fb.ONE_SIDED), [({'eccentric'}, 100)] * 3 + [({'dropSet'}, 100)])
        listing = self.get('/v1/profiles/alpha/daily-lift')['items'][0]
        self.assertEqual(listing['workoutId'], value['workoutId'])
        status, _, again = self.app.request('POST', self.path(), MODE_PLAN)
        self.assertEqual((status, again['result']), (200, 'unchanged'))
        status, _, other = self.app.request('POST', self.path(), dict(MODE_PLAN, durationSec=2430))
        self.assertEqual((status, other['revision'], other['durationSec']), (201, 2, 2400))   # rounded

    def test_disabled_mode_is_refused_before_the_backend(self):
        bad = copy.deepcopy(MODE_PLAN)
        bad['blocks'][0]['items'][1]['spotter'] = True
        status, _, value = self.app.request('POST', self.path(), bad)
        self.assertEqual(status, 400, value)
        self.assertTrue(any('Movement C does not allow spotter' in e for e in value['errors']), value)
        self.assertEqual(self.backend.state.assignments, {})


class ModesOffTests(Base):
    extra = {'daily_lift': dict(ANY_GEAR, policy={'modes': False})}

    def test_modes_off(self):
        self.assertEqual(self.get('/v1/status')['companion']['dailyLiftFeatures'], ['durationSec'])
        path = '/v1/profiles/alpha/daily-lift/%s/validate' % self.today()
        status, _, value = self.app.request('POST', path, MODE_PLAN)
        self.assertEqual((status, value['ok']), (200, False), value)
        self.assertTrue(value['errors'] and all('modes are turned off' in e for e in value['errors']), value)
        status, _, value = self.app.request('POST', path, dict(PLAN, durationSec=600))
        self.assertEqual((status, value['ok']), (200, True), value)


class BudgetTests(Base):
    extra = {'daily_lift': dict(ANY_GEAR, writes_per_profile_per_day=2)}

    def budget(self, key='alpha'):
        return next(p['writeBudget'] for p in self.get('/v1/status')['profiles'] if p['key'] == key)

    def test_write_budget(self):
        today = self.today()
        self.assertEqual(self.budget(), {'date': today, 'limit': 2, 'used': 0, 'remaining': 2})
        for title in ('One', 'Two'):
            self.assertEqual(self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + today, dict(PLAN, title=title))[0], 201)
        status, headers, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + today, dict(PLAN, title='Three'))
        self.assertEqual(status, 429)
        self.assertEqual(headers.get('retry-after'), '3600')
        self.assertEqual(self.app.audit()[-1]['action'], 'refused-budget')
        self.assertEqual(self.budget(), {'date': today, 'limit': 2, 'used': 2, 'remaining': 0})
        self.assertEqual(self.budget('beta'), {'date': today, 'limit': 2, 'used': 0, 'remaining': 2})

    def test_backend_refusals_give_the_unit_back(self):
        path = '/v1/profiles/alpha/daily-lift/' + self.today()
        self.assertEqual(self.app.request('PUT', path, {'workoutId': fb.tid('nope')})[0], 404)        # backend 404
        status, _, first = self.app.request('POST', path, PLAN)
        self.assertEqual(status, 201)
        self.backend.state.open_workouts.add(first['workoutId'])
        self.assertEqual(self.app.request('POST', path, dict(PLAN, title='Other'))[0], 409)          # in progress
        self.assertEqual(self.app.request('DELETE', path)[0], 409)
        self.backend.state.fail_writes = 400
        self.assertEqual(self.app.request('POST', path, dict(PLAN, title='Other'))[0], 400)
        self.assertEqual(self.budget()['used'], 1)                     # only the write that changed something
        results = [a.get('result') for a in self.app.audit()]
        self.assertEqual(results.count('refused-409'), 2)

    def test_unknown_outcomes_keep_the_unit(self):
        path = '/v1/profiles/alpha/daily-lift/' + self.today()
        self.backend.state.fail_writes = 503                            # the backend may or may not have saved it
        status, _, value = self.app.request('POST', path, PLAN)
        self.assertEqual(status, 502, value)
        self.assertEqual(self.budget()['used'], 1)


class OlderBackendTests(Base):
    def setUp(self):
        super().setUp()
        self.backend.state.daily_lift = False

    def test_no_slot(self):
        status, _, value = self.app.request('GET', '/v1/profiles/alpha/daily-lift')
        self.assertEqual(status, 501)
        self.assertIn('Daily Lift', value['error'])
        status, _, value = self.app.request('POST', '/v1/profiles/alpha/daily-lift/%s/validate' % self.today(), PLAN)
        self.assertEqual((status, value['ok'], value['dailyLiftRoutes']), (200, True, False))
        status_value = self.get('/v1/status')
        self.assertIs(status_value['backend']['dailyLiftRoutes'], False)
        self.assertIn(status_value['calendar']['source'], ('system', 'config'))


class StatusTests(Base):
    def test_status(self):
        value = self.get('/v1/status')
        self.assertEqual((value['ok'], value['apiVersion']), (True, 2))
        self.assertEqual(value['companion']['identityModes'], ['loopback-dev'])
        self.assertEqual(value['companion']['you'], {'name': 'Person A', 'via': 'loopback-dev'})
        self.assertEqual(value['companion']['version'], '2.2.0')
        self.assertEqual(value['companion']['dailyLiftFeatures'], ['modes', 'durationSec'])
        self.assertIs(value['backend']['dailyLiftRoutes'], True)
        self.assertEqual(value['calendar'], {'date': self.today(), 'timeZone': 'Etc/UTC', 'source': 'backend'})
        self.assertEqual([p['key'] for p in value['profiles']], ['alpha', 'beta'])
        self.assertEqual((value['profiles'][0]['openWorkout'], value['profiles'][0]['openWorkoutSource']),
                         (None, 'unavailable'))
        self.assertEqual(value['profiles'][0]['dailyLift'], {'date': self.today(), 'assigned': False, 'workoutId': None})
        self.assertEqual(value['profiles'][0]['writeBudget'], {'date': self.today(), 'limit': 5, 'used': 0, 'remaining': 5})


class HttpTests(Base):
    def test_body_rules(self):
        today = self.today()
        self.assertEqual(self.app.request('PUT', '/v1/profiles/alpha/daily-lift/' + today, raw=b'{"workoutId":"x"}',
                                          headers={'Content-Type': 'text/plain'})[0], 415)
        self.assertEqual(self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + today, raw=b'{x',
                                          headers={'Content-Type': 'application/json'})[0], 400)
        conn = http.client.HTTPConnection('127.0.0.1', self.app.port, timeout=10)
        conn.request('POST', '/v1/profiles/alpha/custom-workouts')
        self.assertEqual(conn.getresponse().status, 400)
        conn.close()

    def raw_request(self, method, path, headers, body=None):
        conn = http.client.HTTPConnection('127.0.0.1', self.app.port, timeout=10)
        try:
            conn.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            for key, value in headers:
                conn.putheader(key, value)
            conn.endheaders(body)
            response = conn.getresponse()
            return response.status, response.read()
        finally:
            conn.close()

    def test_deep_json_is_refused_not_a_crash(self):
        path = '/v1/profiles/alpha/daily-lift/' + self.today()
        json_type = {'Content-Type': 'application/json'}
        deep = b'[' * 100000 + b']' * 100000                          # past the parser's recursion limit
        status, _, value = self.app.request('POST', path, raw=deep, headers=json_type)
        # Python 3.14 can parse this input iteratively. Our own depth limit still rejects it.
        self.assertEqual(status, 400)
        self.assertIn(value['error'], ('Body is not JSON', 'Body nests too deeply'))
        nested = json.dumps(json.loads('[' * 40 + ']' * 40)).encode()  # parses, but nests 40 deep
        status, _, value = self.app.request('POST', path, raw=nested, headers=json_type)
        self.assertEqual((status, value['error']), (400, 'Body nests too deeply'))
        self.assertEqual(self.backend.state.assignments, {})
        self.assertNotIn('ERROR', self.log.getvalue())

    def test_content_length_forms(self):
        host = ('Host', '127.0.0.1:%d' % self.app.port)
        json_type = ('Content-Type', 'application/json')
        path = '/v1/profiles/alpha/daily-lift/' + self.today()
        for lengths in (['\u00b2'], ['0', '0'], ['-1'], ['300000']):
            with self.subTest(lengths=lengths):
                status, _ = self.raw_request('POST', path, [host, json_type] + [('Content-Length', n) for n in lengths])
                self.assertEqual(status, 400)
        self.assertNotIn('ERROR', self.log.getvalue())

    def test_logs_are_masked(self):
        today = self.today()
        self.get('/v1/profiles/alpha/activities/' + fb.tid('profile-a-home-0'))
        self.app.request('POST', '/v1/profiles/alpha/daily-lift/' + today, PLAN)
        self.app.request('GET', '/v1/profiles/alpha/daily-lift?from=%s&to=%s' % (today, today))
        text = self.log.getvalue()
        self.assertIn('/v1/profiles/:p/activities/:id', text)
        self.assertIn('/v1/profiles/:p/daily-lift/:date', text)
        for secret in self.backend.state.issued + [NATIVE_A, fb.tid('profile-a-home-0'), today, 'alpha', 'Bearer',
                                                   'Authorization']:
            self.assertNotIn(secret, text)


class CallerGateTests(Base):
    """DNS rebinding and web pages (loopback-dev, the mode with no sign-in at all): a Host that does not name this
    companion is 421 and any Origin header is 403, before the identity check, and nothing reaches the backend."""

    def status(self, method='GET', path='/v1/me', body=None, **headers):
        return self.app.request(method, path, body, headers)[0]

    def test_host_names(self):
        port = self.app.port
        for host in ('127.0.0.1:%d' % port, '127.0.0.1', 'localhost:%d' % port, 'LocalHost', 'localhost.',
                     '[::1]:%d' % port, '127.0.0.2'):
            self.assertEqual(self.status(Host=host), 200, host)
        before = len(self.backend.state.requests)
        for host in ('rebind.example:%d' % port, 'localhost.rebind.example', '127.0.0.1.rebind.example',
                     '10.0.0.5:%d' % port, '', 'two words', '[::1', 'evil.example:99999'):
            self.assertEqual(self.status(Host=host), 421, host)
        self.assertEqual(len(self.backend.state.requests), before)

    def test_two_host_headers(self):
        conn = http.client.HTTPConnection('127.0.0.1', self.app.port, timeout=10)
        try:
            conn.putrequest('GET', '/v1/me', skip_host=True)
            conn.putheader('Host', '127.0.0.1:%d' % self.app.port)
            conn.putheader('Host', 'rebind.example')
            conn.endheaders()
            self.assertEqual(conn.getresponse().status, 400)
        finally:
            conn.close()

    def test_web_pages_are_refused(self):
        path = '/v1/profiles/alpha/daily-lift/' + self.today()
        for origin in ('https://evil.example', 'null', 'http://127.0.0.1:%d' % self.app.port):
            self.assertEqual(self.status(Origin=origin), 403, origin)
            self.assertEqual(self.status('POST', path, PLAN, Origin=origin), 403, origin)
        self.assertEqual(self.status('POST', path, PLAN, Host='rebind.example'), 421)
        self.assertEqual(self.status('DELETE', path, Host='rebind.example'), 421)
        self.assertEqual(self.backend.state.assignments, {})
        self.assertEqual(self.app.audit(), [])


class AllowListGateTests(Base):
    extra = {'listen': {'host': '127.0.0.1', 'port': 0, 'allowed_hosts': ['Trainer.Example.org'],
                        'allowed_origins': ['https://app.example.org']}}

    def status(self, **headers):
        return self.app.request('GET', '/v1/me', headers=headers)[0]

    def test_configured_names_and_origins(self):
        for headers in ({'Host': 'trainer.example.org'}, {'Host': 'TRAINER.example.org.:443'},
                        {'Origin': 'https://app.example.org'}, {'Host': 'trainer.example.org', 'Origin': 'https://APP.example.org/'}):
            self.assertEqual(self.status(**headers), 200, headers)
        for headers, code in (({'Host': 'other.example.org'}, 421), ({'Host': 'trainer.example.org.rebind.example'}, 421),
                              ({'Origin': 'https://app.example.org.evil.example'}, 403),
                              ({'Origin': 'http://app.example.org'}, 403), ({'Origin': 'https://app.example.org:8443'}, 403)):
            self.assertEqual(self.status(**headers), code, headers)


class LegacyIdentityTests(Base):
    identity = {'mode': 'loopback-dev', 'dev_user': 'Person A', 'users': {'Person A': USER}}

    def test_single_mode_config_still_works(self):
        self.assertEqual(self.get('/v1/me')['user']['via'], 'loopback-dev')


class TokenTests(Base):
    def identity_for(self):
        self.token_file = Path(self.tmp.name) / 'private' / 'tokens.json'
        store = tokens.TokenStore(self.token_file, HERE)
        self.reader, _ = store.mint('reader', ['alpha'], [], ['alpha', 'beta'])
        self.writer, self.writer_entry = store.mint('planner', ['alpha'], ['alpha'], ['alpha', 'beta'])
        self.store = store
        return {'modes': ['tailscale-serve', 'token'], 'tokens_file': str(self.token_file),
                'users': {'login-person-a': USER}}

    def call(self, method, path, token=None, body=None, login=None):
        headers = {}
        if token is not None:
            headers['Authorization'] = 'Bearer ' + token
        if login is not None:
            headers['Tailscale-User-Login'] = login
        return self.app.request(method, path, body, headers)

    def test_tailnet_and_tokens_together(self):
        self.assertEqual(self.call('GET', '/v1/me')[0], 403)
        status, _, me = self.call('GET', '/v1/me', login='login-person-a')
        self.assertEqual((status, me['user']['via']), (200, 'tailscale-serve'))
        status, _, me = self.call('GET', '/v1/me', token=self.reader)
        self.assertEqual((status, me['user'], [p['key'] for p in me['profiles']]),
                         (200, {'name': 'reader', 'profile': None, 'via': 'token'}, ['alpha']))
        status, headers, _ = self.call('GET', '/v1/me', token='hgc_' + 'A' * 43, login='login-person-a')
        self.assertEqual((status, headers.get('www-authenticate')), (401, 'Bearer'))
        status, _, _ = self.app.request('GET', '/v1/me', headers={'Authorization': 'Basic abc'})
        self.assertEqual(status, 401)

    def test_read_only_token(self):
        today = self.today()
        self.assertEqual(self.call('GET', '/v1/profiles/alpha/summary', self.reader)[0], 200)
        self.assertEqual(self.call('GET', '/v1/profiles/beta/summary', self.reader)[0], 403)
        self.assertEqual(self.call('POST', '/v1/profiles/alpha/daily-lift/' + today, self.reader, PLAN)[0], 403)
        self.assertEqual(self.call('PUT', '/v1/profiles/alpha/daily-lift/' + today, self.reader,
                                   {'workoutId': fb.tid('custom-1')})[0], 403)
        self.assertEqual(self.call('DELETE', '/v1/profiles/alpha/daily-lift/' + today, self.reader)[0], 403)
        status, _, value = self.call('POST', '/v1/profiles/alpha/daily-lift/%s/validate' % today, self.reader, PLAN)
        self.assertEqual((status, value['ok']), (200, True))

    def test_write_token_and_plan_rules_for_custom_workouts(self):
        today = self.today()
        status, _, value = self.call('POST', '/v1/profiles/alpha/daily-lift/' + today, self.writer, PLAN)
        self.assertEqual(status, 201, value)
        flagged = {'title': 'x', 'blocks': [{'items': [{'movementId': fb.BAR, 'reps': 8, 'chains': True}]}]}
        status, _, value = self.call('POST', '/v1/profiles/alpha/custom-workouts', self.writer, flagged)
        self.assertEqual(status, 400)
        self.assertTrue(any('Movement A does not allow chains' in e for e in value['errors']), value)
        raw = {'title': 'x', 'blocks': [{'rounds': 2, 'items': [{'movementId': fb.BAR, 'reps': 8, 'warmUp': True}]}]}
        status, _, value = self.call('POST', '/v1/profiles/alpha/custom-workouts', self.writer, raw)
        self.assertEqual(status, 400)
        self.assertTrue(any('use warmUpSet: true' in e for e in value['errors']), value)
        # plan modes and a planned duration are fine for tool clients too
        moded = {'title': 'Tool modes', 'durationSec': 610, 'blocks': [{'rounds': 2, 'items': [
            {'movementId': fb.BAR, 'reps': 8, 'warmUpSet': True, 'eccentric': True}]}]}
        status, _, value = self.call('POST', '/v1/profiles/alpha/custom-workouts', self.writer, moded)
        self.assertEqual(status, 201, value)
        stored = self.backend.state.workouts[value['workoutId']]
        self.assertEqual(stored['duration'], 600)
        self.assertEqual([(x['warmUp'], x['eccentric'], x['weightPercentage']) for x in stored['sets']
                          if x['movementId'] == fb.BAR], [(True, True, 60), (False, True, 100)])
        plain = {'title': 'Tool made', 'blocks': [{'items': [{'movementId': fb.BAR, 'reps': 8}]}]}
        self.assertEqual(self.call('POST', '/v1/profiles/alpha/custom-workouts', self.writer, plain)[0], 201)
        self.assertEqual(self.backend.state.assignments[(NATIVE_A, today)]['requestedBy'], 'planner')
        audit = self.app.audit()
        self.assertEqual({(a['by'], a['via']) for a in audit}, {('planner', 'token')})
        text = json.dumps(audit) + self.log.getvalue()
        for secret in (self.reader, self.writer, tokens.digest(self.writer)):
            self.assertNotIn(secret, text)

    def test_foreign_host_and_origin_refused_before_identity(self):
        for signed_in in ({'Tailscale-User-Login': 'login-person-a'}, {'Authorization': 'Bearer ' + self.writer}):
            self.assertEqual(self.app.request('GET', '/v1/me', headers=signed_in)[0], 200)
            self.assertEqual(self.app.request('GET', '/v1/me', headers=dict(signed_in, Host='rebind.example'))[0], 421)
            self.assertEqual(self.app.request('GET', '/v1/me', headers=dict(signed_in, Origin='https://evil.example'))[0],
                             403)
            path = '/v1/profiles/alpha/daily-lift/' + self.today()
            self.assertEqual(self.app.request('POST', path, PLAN, dict(signed_in, Host='rebind.example'))[0], 421)
        self.assertEqual(self.backend.state.assignments, {})

    def test_token_file_mode_is_checked_on_every_request(self):
        self.assertEqual(self.call('GET', '/v1/me', self.writer)[0], 200)
        os.chmod(self.token_file, 0o644)                  # no content change: the mtime and size stay the same
        try:
            status, _, value = self.call('GET', '/v1/me', self.writer)
            self.assertEqual((status, value['error']), (500, 'Token check unavailable'))
        finally:
            os.chmod(self.token_file, 0o600)
        self.assertEqual(self.call('GET', '/v1/me', self.writer)[0], 200)

    def test_revoked_token(self):
        self.assertEqual(self.call('GET', '/v1/me', self.writer)[0], 200)
        self.store.revoke(ident=self.writer_entry['id'])
        self.assertEqual(self.call('GET', '/v1/me', self.writer)[0], 401)

    def test_non_loopback_peer_refused(self):
        class Peer:
            client_address = ('203.0.113.9', 5000)
            headers = {'Tailscale-User-Login': 'login-person-a'}
        with self.assertRaises(C.ApiError) as caught:
            self.app.companion.user(Peer())
        self.assertEqual(caught.exception.status, 403)


class TokenOnlyTests(Base):
    def identity_for(self):
        path = Path(self.tmp.name) / 'private' / 'tokens.json'
        self.token, _ = tokens.TokenStore(path, HERE).mint('tool', ['alpha'], ['alpha'], ['alpha', 'beta'])
        return {'modes': ['token'], 'tokens_file': str(path)}

    def test_token_required(self):
        status, headers, _ = self.app.request('GET', '/v1/health')
        self.assertEqual((status, headers.get('www-authenticate')), (401, 'Bearer'))

    def test_foreign_host_and_origin_refused(self):
        bearer = {'Authorization': 'Bearer ' + self.token}
        self.assertEqual(self.app.request('GET', '/v1/me', headers=bearer)[0], 200)
        self.assertEqual(self.app.request('GET', '/v1/me', headers=dict(bearer, Host='rebind.example'))[0], 421)
        self.assertEqual(self.app.request('GET', '/v1/me', headers=dict(bearer, Origin='https://evil.example'))[0], 403)
        self.assertEqual(self.app.request('GET', '/v1/me', headers={'Host': 'rebind.example'})[0], 421)   # gate first


class ConfigRefusalTests(unittest.TestCase):
    def test_bad_identity_configs(self):
        for modes in (['loopback-dev', 'tailscale-serve'], ['loopback-dev', 'token'], ['token', 'loopback-dev']):
            with self.subTest(modes=modes), self.assertRaises(SystemExit):
                C.identity_modes({'modes': modes})
        self.assertEqual(C.identity_modes({'modes': ['tailscale-serve', 'token']}), ('tailscale-serve', 'token'))
        with self.assertRaises(SystemExit):
            C.identity_modes({'modes': ['magic']})
        with self.assertRaises(SystemExit):
            C.identity_modes({})
        self.assertEqual(C.identity_modes({'mode': 'tailscale-serve'}), ('tailscale-serve',))

    def test_bad_allow_lists(self):
        for listen in ({'allowed_hosts': 'trainer.example.org'}, {'allowed_hosts': ['https://trainer.example.org']},
                       {'allowed_hosts': ['a/b']}, {'allowed_hosts': [5]}, {'allowed_hosts': ['under_score.example']},
                       {'allowed_origins': ['app.example.org']}, {'allowed_origins': ['ftp://app.example.org']},
                       {'allowed_origins': ['https://app.example.org/path']}, {'allowed_origins': ['null']}):
            with self.subTest(listen=listen), self.assertRaises(SystemExit):
                C.host_allow_list(listen)
                C.origin_allow_list(listen)
        self.assertEqual(C.host_allow_list({'host': '0.0.0.0'}), frozenset({'localhost'}))
        self.assertEqual(C.host_allow_list({'host': '127.0.0.1', 'allowed_hosts': ['Name.Example.']}),
                         frozenset({'localhost', '127.0.0.1', 'name.example'}))

    def test_requester_fits_the_slot_rule(self):
        self.assertEqual(C._requested_by({'name': 'Person A'}), 'Person A')
        self.assertEqual(C._requested_by({'name': 'Pers\u00f6n <A>!'}), 'Persn A')
        self.assertEqual(C._requested_by({'name': '<<>>'}), 'companion')
        self.assertEqual(C._requested_by({'name': 'x' * 100}), 'x' * 64)
        self.assertTrue(fb.REQUESTED_BY.fullmatch(C._requested_by({'name': 'a.b@c-d_e f'})))

    def test_unsafe_token_file_stops_start(self):
        with tempfile.TemporaryDirectory() as folder, fb.FakeBackend() as backend:
            path = Path(folder) / 'tokens.json'
            tokens.TokenStore(path, HERE).mint('x', ['alpha'], [], ['alpha'])
            os.chmod(path, 0o640)
            with self.assertRaises(SystemExit):
                Running(backend, folder, {'modes': ['token'], 'tokens_file': str(path)})

    def test_masking(self):
        self.assertEqual(C.mask_path('/v1/profiles/someone/movements/%s?limit=5' % uuid.uuid4()),
                         '/v1/profiles/:p/movements/:id')
        self.assertEqual(C.mask_path('/v1/profiles/x/daily-lift/2037-01-02/validate'),
                         '/v1/profiles/:p/daily-lift/:date/validate')
        self.assertFalse(re.search(r'\d{4}-\d{2}-\d{2}', C.mask_path('/v1/a/2037-01-02')))


class ExampleConfigTests(unittest.TestCase):
    def test_examples_load(self):
        for name in ('config.example.loopback-dev.json', 'config.example.tailnet-token.json'):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as folder, fb.FakeBackend() as backend:
                text = ((HERE / name).read_text().replace('BACKEND_PORT', str(backend.port))
                        .replace('/path/to/companion-state', str(Path(folder) / 'state'))
                        .replace('/path/outside/the/code/folder/tokens.json', str(Path(folder) / 'private' / 'tokens.json')))
                companion = C.Companion(json.loads(text))
                self.assertTrue(companion.modes)
                self.assertEqual(companion.budget.limit, 5)
                self.assertIn('127.0.0.1', companion.allowed_hosts)
                self.assertEqual(companion.allowed_origins, frozenset())


if __name__ == '__main__':
    unittest.main()
