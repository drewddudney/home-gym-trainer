"""A small fake trainer backend for the tests: synthetic data only, the same gates as the real loopback routes.

Every id is a uuid5 of a test namespace; every name is made up ("Movement A", "Person A"). Nothing here comes from
a real trainer, catalog or household.

Gates it enforces like the real backend: Host must be exactly 127.0.0.1:<port>, no Origin header, a Bearer token issued
by /local/profiles/select for profile routes, the route's native id must be the token's, Request-Tag (when sent) must
equal it. It records every request (method, path, headers) so tests can check what the companion sent.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import copy
import datetime
import json
import re
import secrets
import threading
import urllib.parse
import uuid

NS = uuid.UUID('9b1d5c3e-7a2f-4e61-8c0d-2f4a6b8c0e13')
REQUESTED_BY = re.compile(r'[A-Za-z0-9 ._@-]{1,64}')     # the Daily Lift slot's rule for X-Local-Requested-By


def tid(label):
    return str(uuid.uuid5(NS, label))


DEVICE = 'home-gym-phones'
PERSONAL_GROUP = tid('personal-group')                          # the fake's personal Custom group
PUBLIC_GROUP = tid('public-group')
REST = '00000000-0000-0000-0000-000000000005'
GENERIC_SET = '00000000-0000-0000-0000-000000000003'

BAR, HANDLE, ONE_SIDED, OFF, NEW, GENERIC_MOVE = (tid('mv-bar'), tid('mv-handle'), tid('mv-one-sided'), tid('mv-off'),
                                                   tid('mv-new'), tid('mv-generic'))
PROFILES = {
    'profile-a': {'displayName': 'Person A', 'native': tid('native-a'), 'color': '#3366ff'},
    'profile-b': {'displayName': 'Person B', 'native': tid('native-b'), 'color': '#ff6633'},
}
PRIVATE_USER_VALUES = ('private-contact-value', '1990-01-01', 'Somewhere Street 1', 'Synthetic Lastname')


def movement(ident, name, accessory, on_machine=True, count_reps=True, two_sided=False, **extra):
    info = {'accessory': accessory, 'chainsDisabled': True, 'eccentricDisabled': False, 'spotterDisabled': True,
            'burnoutDisabled': False, 'dropSetsDisabled': False, 'resistanceType': 'Standard'}
    out = {'id': ident, 'name': name, 'shortName': name.split()[-1], 'muscleGroups': ['Chest'],
           'bodyRegion': 'Upper', 'bodyRegionDisplay': 'UPPER BODY', 'family': 'press', 'familyDisplay': 'Press',
           'onMachine': on_machine, 'countReps': count_reps, 'isTwoSided': two_sided, 'isAlternating': False,
           'isBilateral': not two_sided, 'imageAssetId': tid('img-' + name), 'secondsPerRep': 3, 'hideReps': False,
           'skillLevel': 1, 'pushPull': 'Push', 'inFreeLift': True, 'hiddenInMovePicker': False, 'isGeneric': False,
           'publishState': 'published', 'offMachineAccessories': [],
           'onMachineInfo': info if on_machine else None}
    out.update(extra)
    return out


CATALOG = [
    movement(BAR, 'Movement A', 'StraightBar'),
    movement(HANDLE, 'Movement B', 'Handles'),
    movement(ONE_SIDED, 'Movement C', 'Handles', two_sided=True),
    movement(OFF, 'Movement D', None, on_machine=False, count_reps=False, offMachineAccessories=['Mat']),
    movement(NEW, 'Movement E', 'Handles'),
    movement(GENERIC_MOVE, 'Movement F', 'Handles', isGeneric=True),
]


def _iso(base, minutes):
    return (base + datetime.timedelta(minutes=minutes)).strftime('%Y-%m-%dT%H:%M:%S.000Z')


def history(native, salt):
    """Eight rows, newest first: two of the last days and six older ones. With the raw recordings."""
    base = datetime.datetime(2037, 1, 20, 10, 0, tzinfo=datetime.timezone.utc)
    rows, readbacks = [], {}
    for n in range(8):
        start = base - datetime.timedelta(days=n if n < 2 else 8 + n)
        ident = tid('%s-home-%d' % (salt, n))
        ids = [tid('%s-sa-%d-%d' % (salt, n, k)) for k in range(3)]
        rows.append({
            'id': ident, 'workoutId': tid('wk-home-%d' % n), 'name': 'Home workout %d' % n, 'workoutType': 'Custom',
            'UTCTimestamp': _iso(start, 0), 'endTime': _iso(start, 30), 'duration': 1800, 'totalVolume': 1040,
            'totalReps': 26, 'totalWork': 5000, 'targetArea': 'UPPER BODY', 'userId': native,
            'calories': [{'caloriesBurned': 150}],
            'workoutHeartRate': {'avgHeartRate': 110, 'maxHeartRate': 140, 'minHeartRate': 70,
                                 'heartRateSource': 'Synthetic', 'workoutHeartRateValues': [100, 110, 120]},
            'movementSets': [
                {'movementId': BAR, 'blockNumber': 1, 'blockStart': True, 'totalVolume': 800, 'avgWeight': 40,
                 'sets': [{'weight': 40, 'repCount': 10, 'repetition': 1, 'repetitionTotal': 1, 'repGoal': 10,
                           'beginTime': _iso(start, 1), 'associatedSetActivityIds': [ids[0]], 'cvRepCount': 10}]},
                {'movementId': ONE_SIDED, 'blockNumber': 2, 'blockStart': True, 'totalVolume': 240, 'avgWeight': 15,
                 'sets': [{'weight': 15, 'repCount': 16, 'repetition': 1, 'repetitionTotal': 1,
                           'beginTime': _iso(start, 5), 'associatedSetActivityIds': [ids[2], ids[1]],
                           'cvRepCount': 16}]},
                {'movementId': REST, 'blockNumber': 2, 'sets': [{'duration': 30}]},
            ]})
        readbacks[ident] = {'id': ident, 'workoutSetActivity': [
            {'id': ids[0], 'volume': 800.0, 'repCount': 10, 'sideNumber': 0},
            {'id': ids[1], 'volume': 120.0, 'repCount': 8, 'sideNumber': 1},
            {'id': ids[2], 'volume': 120.0, 'repCount': 7, 'sideNumber': 2}]}
    return rows, readbacks


def movement_stats():
    return [
        {'movementId': BAR, 'totalSets': 20, 'lastPerformedDate': '2037-01-20', 'maxOneRepMax': {'value': 120, 'date': '2037-01-10'},
         'latest1RM': 110, 'maxBlockVolume': {'value': 900}, 'maxConcentricPower': {'value': 300}},
        {'movementId': ONE_SIDED, 'totalSets': 10, 'lastPerformedDate': '2037-01-20', 'latest1RM': 30},
        {'movementId': HANDLE, 'totalSets': 4, 'maxOneRepMax': {'value': 0}, 'latest1RM': 0},
        {'movementId': OFF, 'totalSets': 3},
        {'movementId': REST, 'totalSets': 99},
    ]


class State:
    """Everything the fake backend holds; tests may change it between requests."""

    def __init__(self, today=None, time_zone='Etc/UTC'):
        self.today = today or datetime.datetime.now(datetime.timezone.utc).date()
        self.time_zone = time_zone
        self.daily_lift = True                 # False: the daily-lift routes answer 501
        self.catalog = list(CATALOG)            # what /v6/api/movements answers (tests may swap it)
        self.goal_name = 'Synthetic goal'       # the primary goal's name in /v6/api/goals (None: no such goal)
        self.duration = (1800, 2700)            # workoutDurationMin / Max of /v6/api/users/{id} (None: left out)
        self.lock = threading.Lock()
        self.requests = []                      # (method, path, {header: value})
        self.tokens = {}                        # access token -> profile id
        self.issued = []                        # every token handed out (tests check none leaks)
        self.workouts = {}                      # id -> stored WorkoutJson (with userId)
        self.assignments = {}                   # (native, day) -> row
        self.open_workouts = set()              # workout ids with an open activity
        self.fail_writes = None                 # an HTTP status: Daily Lift writes answer it and change nothing
        self.histories, self.readbacks = {}, {}
        for pid, info in PROFILES.items():
            rows, reads = history(info['native'], pid)
            self.histories[info['native']] = rows
            self.readbacks.update(reads)
        custom = {'id': tid('custom-1'), 'title': 'Synthetic custom', 'type': 'Custom', 'duration': 1200,
                  'description': 'made up', 'targetArea': 'UPPER BODY', 'userId': PROFILES['profile-a']['native'],
                  'sets': [{'movementId': BAR, 'blockNumber': 1, 'sortOrder': 0, 'repetitionTotal': 2, 'round': 1,
                            'repetition': 1, 'setGroup': 1, 'prescribedReps': 8},
                           {'movementId': REST, 'blockNumber': 1, 'sortOrder': 1, 'repetitionTotal': 2, 'round': 1,
                            'repetition': 1, 'setGroup': 2, 'prescribedDuration': 45}]}
        self.workouts[custom['id']] = custom
        self.workouts[tid('program-1')] = {'id': tid('program-1'), 'type': 'Program', 'title': 'Not custom', 'sets': []}

    def native_of(self, profile_id):
        return PROFILES[profile_id]['native']


NEVER_FLAGS = ('flex', 'calibration', 'progressive', 'practice', 'finalSet')
DISABLED_BY = {'eccentric': 'eccentricDisabled', 'chains': 'chainsDisabled', 'spotter': 'spotterDisabled',
               'burnout': 'burnoutDisabled', 'dropSet': 'dropSetsDisabled'}


def _plan_problems(body, catalog):
    """A subset of the backend's Daily Lift plan rules, enough to check what the companion sends. `catalog` is a set
    of movement ids or {id: movement} (then the movement's disabled modes are checked too): warm-up sets at 60 % on a
    movement's first round only (never with a burnout or drop set), the five machine modes only on a standard-resistance movement whose disable key is present and false, at
    most one of burnout, spotter and drop set per set, and a duration within [estimate - 60, the same plan at 240 s per
    set + 60]."""
    problems = []
    if not isinstance(body, dict) or body.get('type') != 'Custom' or not isinstance(body.get('sets'), list):
        return ['workout must be a Custom WorkoutJson']
    if body.get('tags') not in (None, []) or body.get('estimatedVolume') is not None:
        problems.append('tags/estimatedVolume')
    title = body.get('title')
    if not isinstance(title, str) or not title.strip() or len(title) > 60:
        problems.append('title must be one line of 1-60 characters')
    estimate = slow = 0
    for number, item in enumerate(body['sets'], 1):
        warm = item.get('warmUp') is True
        if item.get('weightPercentage', 100) != (60 if warm else 100):
            problems.append('set %d: weightPercentage must be %s' % (number, '60 on a warm-up set' if warm else '100'))
        for flag in NEVER_FLAGS:
            if item.get(flag, False) is not False:
                problems.append('set %d: %s must be false' % (number, flag))
        if warm and (item.get('repetition') != 1 or item.get('burnout') or item.get('dropSet')):
            problems.append('set %d: a warm-up set is a first round, without burnout or drop set' % number)
        if sum(item.get(f) is True for f in ('burnout', 'spotter', 'dropSet')) > 1:
            problems.append('set %d: only one of burnout, spotter and dropSet per set' % number)
        reps, seconds = item.get('prescribedReps'), item.get('prescribedDuration')
        if item.get('movementId') == REST:
            estimate += seconds or 0
            slow += seconds or 0
            continue
        if item.get('movementId') not in catalog:
            problems.append('set %d: movementId is not in the movement catalog' % number)
        elif isinstance(catalog, dict):
            info = catalog[item['movementId']].get('onMachineInfo')
            used = [flag for flag in DISABLED_BY if item.get(flag) is True]
            if used and (catalog[item['movementId']].get('onMachine') is not True or not isinstance(info, dict)
                         or info.get('resistanceType') != 'Standard'):
                problems.append('set %d: %s needs an on-machine movement with standard resistance' % (number, used[0]))
            else:
                for flag in used:
                    if info.get(DISABLED_BY[flag]) is not False:
                        problems.append('set %d: the movement does not allow %s' % (number, flag))
        if (reps is None) == (seconds is None):
            problems.append('set %d: needs reps or seconds (exactly one)' % number)
        else:
            estimate += 20 + (4 * reps if reps is not None else seconds)
            slow += 240 + (4 * reps if reps is not None else seconds)
        if item.get('movementSide') not in (None, 'Both'):
            problems.append('set %d: movementSide must be Both' % number)
    expected = int(round(estimate / 60.0)) * 60
    duration = body.get('duration') or 0
    if not expected - 60 <= duration <= int(round(slow / 60.0)) * 60 + 60:
        problems.append('duration must be within the builder estimate range')
    return problems


class Handler(BaseHTTPRequestHandler):
    server_version = 'FakeTrainer/1'

    def log_message(self, fmt, *args):
        pass

    # ---- plumbing
    def reply(self, status, value=None, headers=None, raw=None, kind='application/json'):
        data = raw if raw is not None else (b'' if value is None else json.dumps(value).encode())
        self.send_response(status)
        if data:
            self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(data)))
        for key, item in (headers or {}).items():
            self.send_header(key, item)
        self.end_headers()
        if data:
            self.wfile.write(data)

    def body(self):
        length = int(self.headers.get('Content-Length') or 0)
        return json.loads(self.rfile.read(length)) if length else None

    def profile(self):
        auth = self.headers.get('Authorization') or ''
        return self.server.state.tokens.get(auth[len('Bearer '):]) if auth.startswith('Bearer ') else None

    def do_GET(self):
        self.dispatch('GET')

    def do_POST(self):
        self.dispatch('POST')

    def do_PUT(self):
        self.dispatch('PUT')

    def do_DELETE(self):
        self.dispatch('DELETE')

    def dispatch(self, method):
        state = self.server.state
        with state.lock:
            state.requests.append((method, self.path, {k: v for k, v in self.headers.items()}))
        if self.headers.get('Host') != '127.0.0.1:%d' % self.server.server_address[1] or self.headers.get('Origin'):
            return self.reply(403, {'error': 'Native local request required'})
        parsed = urllib.parse.urlsplit(self.path)
        path, query = parsed.path, urllib.parse.parse_qs(parsed.query)
        try:
            self.route(method, path, query, state)
        except KeyError:
            self.reply(404, {'error': 'Not found'})

    def route(self, method, path, query, state):
        if path == '/generate_204':
            return self.reply(204)
        if method == 'POST' and path == '/local/profiles/select':
            body = self.body()
            if body.get('profileId') not in PROFILES or body.get('device') != DEVICE:
                return self.reply(400, {'error': 'Unknown profile'})
            return self.issue(body['profileId'])
        if method == 'POST' and path == '/oauth/token':
            return self.reply(400, {'error': 'refresh not supported in the fake'})
        if path == '/local/profiles':
            return self.reply(200, {'profiles': [{'id': k, 'displayName': v['displayName']} for k, v in PROFILES.items()]})
        if path == '/local/profiles/colors':
            return self.reply(200, {'colors': {v['native']: v['color'] for v in PROFILES.values()},
                                    'names': {v['native']: v['displayName'] for v in PROFILES.values()}})
        m = re.fullmatch(r'/v6/api/assets/([A-Za-z0-9_-]+)', path)
        if m:
            return self.reply(200, raw=b'\x89PNG synthetic', kind='image/png')
        m = re.fullmatch(r'/local/home/dashboard/([0-9a-f-]{36})', path)
        if m:                                         # a loopback route without a profile token, like the real one
            return self.reply(200, {'weeks': [1], 'days': [], 'trend': {}, 'lifts': [], 'bests': [], 'mix': [],
                                    'recent': [], 'summary': {'n': 1}, 'notShown': True})
        if path == '/v6/api/goals':
            goals = [] if state.goal_name is None else [{'id': tid('goal-1'), 'name': state.goal_name,
                                                          'description': 'x', 'active': True}]
            return self.reply(200, goals)
        profile = self.profile()
        if profile is None:
            return self.reply(401, {'error': 'Choose the matching local profile'})
        native = state.native_of(profile)
        m = re.match(r'/(?:v6|v6/api|v6/api/formatted|local/home/dashboard|local/companion)/(?:users/|api/users/)?([0-9a-f-]{36})', path)
        owner = re.search(r'/(?:users|dashboard)/([0-9a-f-]{36})', path)
        if owner and owner.group(1) != native:
            return self.reply(403, {'error': 'Belongs to another profile'})
        if self.headers.get('Request-Tag', native) != native:
            return self.reply(400, {'error': 'Request tag differs'})
        del m
        if path == '/v6/api/movements':
            return self.reply(200, state.catalog, {'X-Local-Data-Source': 'verified-published-movement-catalog'})
        if path == '/v6/api/training-effect-goals':
            return self.reply(200, {'goals': [{'id': tid('teg-1'), 'name': 'Synthetic training goal'}], 'relations': []})
        if path == '/v6/api/explore/custom-workouts':
            tiles = [{'type': 'CUSTOM_WORKOUT', 'workoutId': w['id'], 'title': w['title'], 'duration': w.get('duration'),
                      'targetArea': w.get('targetArea'), 'completed': False, 'assetId': None}
                     for w in state.workouts.values() if w.get('type') == 'Custom' and w.get('userId') == native]
            return self.reply(200, [
                {'id': PUBLIC_GROUP, 'title': 'Public', 'type': 'WORKOUTS',
                 'tiles': [{'type': 'CUSTOM_WORKOUT', 'workoutId': tid('public-1'), 'title': 'Public one'}]},
                {'id': PERSONAL_GROUP, 'title': 'Mine', 'type': 'WORKOUTS', 'tiles': tiles + [{'type': 'OTHER'}]}])
        if path == '/v6/api/users/%s/statistics' % native:
            return self.reply(200, {'volume': {'total': 12345}, 'workouts': {'total': 8, 'totalDuration': 18000,
                                                                              'avgWorkoutsPerWeek': 1.5},
                                    'movements': {'total': 4}},
                              {'X-Local-Data-Source': 'all-workouts',
                               'X-Local-Stats-Mode': 'authentic'})
        if path == '/v6/users/%s/streaks/current' % native:
            return self.reply(200, {'currentStreak': 2, 'maxStreak': 5},
                              {'X-Local-Data-Source': 'an-old-answer', 'X-Local-Stats-Frozen-At': '2037-01-01'})
        rows = state.histories[native]
        if path == '/v6/api/formatted/users/%s/workout-summaries' % native:
            limit, offset = int(self.headers.get('Pg-Limit', 20)), int(self.headers.get('Pg-Offset', 0))
            return self.reply(200, rows[offset:offset + limit],
                              {'Pg-Total': str(len(rows)), 'X-Local-Data-Source': 'all-workouts'})
        m = re.fullmatch(r'/v6/api/formatted/users/%s/workout-summaries/([0-9a-f-]{36})' % native, path)
        if m:
            row = next(r for r in rows if r['id'] == m.group(1))
            return self.reply(200, row, {'X-Local-Data-Source': 'native-saved-local-recording'})
        m = re.fullmatch(r'/v6/users/%s/workout-activities/([0-9a-f-]{36})' % native, path)
        if m:
            return self.reply(200, state.readbacks[m.group(1)], {'X-Local-Data-Source': 'native-local-recording'})
        if path == '/v6/api/users/%s/statistics/movements' % native:
            return self.reply(200, movement_stats(), {'X-Local-Data-Source': 'all-workouts'})
        m = re.fullmatch(r'/v6/api/users/%s/statistics/movements/([0-9a-f-]{36})' % native, path)
        if m:
            return self.reply(200, next(s for s in movement_stats() if s['movementId'] == m.group(1)))
        m = re.fullmatch(r'/v6/api/users/%s/movements/([0-9a-f-]{36})/summaries' % native, path)
        if m:
            entries = []
            for row in rows:
                groups = [g for g in row['movementSets'] if g['movementId'] == m.group(1)]
                if groups:
                    entries.append({'movementSets': copy.deepcopy(groups)})
            return self.reply(200, entries, {'Pg-Total': str(len(entries))})
        if path == '/v6/users/%s/muscle-readiness/current' % native:
            return self.reply(200, {'Chest': 80, 'Back': 100, 'Legs': 92.5},
                              {'X-Local-Data-Source': 'local-readiness-estimated-from-workouts',
                               'X-Local-Readiness-Workouts': '2'})
        if path == '/v6/api/users/' + native:
            user = {'id': native, 'level': 'Intermediate', 'goalId': tid('goal-1'),
                    'goals': [{'id': tid('ug-1'), 'userID': native, 'goalID': tid('teg-1'), 'tier': 1}],
                    'workoutsPerWeek': 3, 'workoutDurationMin': 1800, 'workoutDurationMax': 2700,
                    'email': PRIVATE_USER_VALUES[0], 'dateOfBirth': PRIVATE_USER_VALUES[1],
                    'address': PRIVATE_USER_VALUES[2], 'lastName': PRIVATE_USER_VALUES[3],
                    'heightInches': 70, 'weightPounds': 180}
            if state.duration is None:
                user.pop('workoutDurationMin')
                user.pop('workoutDurationMax')
            else:
                user['workoutDurationMin'], user['workoutDurationMax'] = state.duration
            return self.reply(200, user)
        m = re.fullmatch(r'/v6/api/workouts/([0-9a-f-]{36})', path)
        if m:
            workout = state.workouts.get(m.group(1))
            if workout is None:
                return self.reply(503, {'error': 'Local content validation failed'})
            return self.reply(200, workout, {'X-Local-Data-Source': 'owned-local-custom-routine'})
        if method == 'POST' and path == '/local/companion/users/%s/custom-workouts' % native:
            body = self.body()
            stored = state.workouts.get(body['id'])
            if stored is not None:
                same = {k: v for k, v in stored.items() if k != 'createdAt'} == body
                return self.reply(200, stored) if same else self.reply(409, {'error': 'Workout id already used'})
            stored = dict(body, createdAt='2037-01-21T00:00:00Z')
            state.workouts[body['id']] = stored
            return self.reply(201, stored)
        m = re.fullmatch(r'/v6/user-workouts/([0-9a-f-]{36})', path)
        if method == 'DELETE' and m:
            state.workouts.pop(m.group(1), None)
            return self.reply(204)
        if path.startswith('/local/companion/users/%s/daily-lift' % native):
            return self.daily_lift(method, path, query, state, native)
        return self.reply(404, {'error': 'Not found'})

    def issue(self, profile_id):
        token = secrets.token_urlsafe(24)
        with self.server.state.lock:
            self.server.state.tokens[token] = profile_id
            self.server.state.issued.append(token)
        return self.reply(200, {'access_token': token, 'refresh_token': secrets.token_urlsafe(24), 'expires_in': 3600})

    # ---- the Daily Lift slot 
    def daily_lift(self, method, path, query, state, native):
        if not state.daily_lift:
            return self.reply(501, {'error': 'Local route not implemented'})
        today = state.today
        first, last = today - datetime.timedelta(days=1), today + datetime.timedelta(days=14)
        extra = {'X-Local-Data-Source': 'local-daily-lift-assignment'}
        if method == 'GET' and path == '/local/companion/users/%s/daily-lift' % native:
            start = query.get('from', [first.isoformat()])[0]
            end = query.get('to', [last.isoformat()])[0]
            rows = [dict(r, day=day) for (who, day), r in sorted(state.assignments.items())
                    if who == native and start <= day <= end]
            for row in rows:
                workout = state.workouts.get(row['workoutId'])
                row.update(live=workout is not None, title=(workout or {}).get('title'),
                           duration=(workout or {}).get('duration'))
            return self.reply(200, {'today': today.isoformat(), 'timeZone': state.time_zone, 'from': start, 'to': end,
                                    'window': {'from': first.isoformat(), 'to': last.isoformat()},
                                    'assignments': rows}, extra)
        m = re.fullmatch(r'/local/companion/users/%s/daily-lift/(\d{4}-\d{2}-\d{2})' % native, path)
        if not m:
            return self.reply(400, {'error': 'Invalid Daily Lift request'})
        day = m.group(1)
        if not first.isoformat() <= day <= last.isoformat():
            return self.reply(400, {'error': 'Day is outside the Daily Lift window', 'from': first.isoformat(),
                                    'to': last.isoformat()}, extra)
        current = state.assignments.get((native, day))
        if state.fail_writes:
            if method != 'DELETE':
                self.body()                     # read it, so the reply is not cut off
            return self.reply(state.fail_writes, {'error': 'Injected failure'})
        if method == 'DELETE':
            if current and current['workoutId'] in state.open_workouts:
                return self.reply(409, {'error': "That day's Daily Lift is in progress"})
            state.assignments.pop((native, day), None)
            return self.reply(204, headers=dict(extra, **{'X-Local-Daily-Lift': 'cleared' if current else 'none'}))
        body = self.body()
        # Like the real slot: the requester comes only from X-Local-Requested-By, kept when it fits its rule.
        requested_by = self.headers.get('X-Local-Requested-By')
        if not (isinstance(requested_by, str) and REQUESTED_BY.fullmatch(requested_by)):
            requested_by = None
        created = False
        if method == 'PUT':
            workout = state.workouts.get(body.get('workoutId'))
            if workout is None or workout.get('type') != 'Custom' or workout.get('userId') != native:
                return self.reply(404, {'error': 'Workout is not a live Custom workout of this profile'}, extra)
            workout_id, provenance = body['workoutId'], body.get('provenance') or {}
        else:
            workout, provenance = (body['workout'], body.get('provenance') or {}) if 'workout' in body else (body, {})
            problems = _plan_problems(workout, {m['id']: m for m in state.catalog})
            if problems:
                return self.reply(400, {'error': 'Workout does not meet the Daily Lift plan rules',
                                        'rules': 'daily-lift-plan-v2', 'problems': problems}, extra)
            workout_id = workout['id']
            stored = state.workouts.get(workout_id)
            if stored is not None and {k: v for k, v in stored.items() if k != 'createdAt'} != workout:
                return self.reply(409, {'error': 'Workout id already used'})
            if current and current['workoutId'] != workout_id and current['workoutId'] in state.open_workouts:
                return self.reply(409, {'error': "That day's Daily Lift is in progress"})
            if stored is None:
                state.workouts[workout_id] = dict(workout, createdAt='2037-01-21T00:00:00Z')
                created = True
        changed = current is None or current['workoutId'] != workout_id
        if changed and current and current['workoutId'] in state.open_workouts:
            return self.reply(409, {'error': "That day's Daily Lift is in progress"})
        if changed:
            state.assignments[(native, day)] = {'workoutId': workout_id, 'assignedAt': '2037-01-21T00:00:00Z',
                                                'requestedBy': requested_by, 'provenance': provenance,
                                                'modelMade': method == 'POST'}
        return self.reply(201 if (changed or created) else 200,
                          {'day': day, 'workoutId': workout_id, 'assignmentChanged': changed,
                           'workoutCreated': created, 'today': today.isoformat(), 'timeZone': state.time_zone}, extra)


class FakeBackend:
    def __init__(self, **state_options):
        self.state = State(**state_options)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.server.state = self.state
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.server.shutdown()
        self.server.server_close()
