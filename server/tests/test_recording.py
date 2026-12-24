"""The standalone trainer's local save protocol, through the real service and phone history API."""
import hashlib
import json
import tempfile
import unittest
import uuid
from datetime import datetime, timedelta, timezone

from gym import by_hand, household, serve, starter
from test_household import Home
from trainer_client import Person


DEVICE = 'FICTIONAL_33'
FREE = '00000000-0000-0000-0000-000000000001'
HANDLE = '00000000-0000-0000-0000-000000000002'
ROW = next(row['id'] for row in starter.movements() if row['name'] == 'Seated Row')


def uid():
    return str(uuid.uuid4())


def manual_pair(workout, people):
    """The app sends one create per person, both referring to the original plan and session."""
    session = uid()
    members = [dict(userId=person, activityId=uid(), setActivityIds=[uid()]) for person in people]
    begin = (datetime.now(timezone.utc) - timedelta(minutes=1)).isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    source, = workout['sets']
    for member, partner in zip(members, reversed(members)):
        activity, entry = member['activityId'], member['setActivityIds'][0]
        row = dict(source, id=entry, setId=source['id'], workoutActivityId=activity)
        mapping = f"Custom/{entry}/{row['setId']}/{row['movementId']}"
        card = dict(isGuidedWorkout=False, recordingSource='homegym-manual', recordingSessionId=session,
                    recordingRestSeconds=0, recordingParticipants=members, recipeDigest='a' * 64,
                    setMappingDigest=hashlib.sha256(mapping.encode()).hexdigest(), sourceSetIds=[source['id']])
        yield dict(id=activity, userId=member['userId'], deviceId=DEVICE, workoutSessionId=session,
                   workoutId=workout['id'], workoutType='Custom', workoutPlaybackType='MiniDemo',
                   beginTime=begin, partnerActivityIds=[partner['activityId']], hasAppleWatch=False,
                   isDemo=False, recoveryWeight=False, resistanceProfileVersion='', contentCard=card,
                   workoutSetActivity=[row])


def lift(person, *, completed=None):
    """One set with a handle, as the trainer app would send it."""
    activity, row = uid(), uid()
    now = completed or datetime.now(timezone.utc) - timedelta(seconds=1)
    begin = (now - timedelta(seconds=5)).isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    end = now.isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    start = dict(id=activity, userId=person, deviceId=DEVICE, workoutSessionId=uid(), workoutId=FREE,
                 workoutType='Custom', workoutPlaybackType='MiniDemo', beginTime=begin, partnerActivityIds=[],
                 hasAppleWatch=False, recoveryWeight=False, isDemo=False, resistanceProfileVersion='',
                 mcbServiceVersion='', workoutSetActivity=[], contentCard=dict(
                     recordingSource='homegym-powered', workoutTitle='Morning circuit', isGuidedWorkout=False,
                     isActiveRecovery=False, style='', tags=[], goalIds=[], groupIds=[], trainingTypeIds=[]))
    plan = dict(id=row, workoutActivityId=activity, workoutId=FREE, setId=uid(), movementId=HANDLE,
                movementSide='Both', focus='', blockNumber=1, blockStart=True, sortOrder=0, repetition=1,
                repetitionTotal=1, round=1, setGroup=0, weightPercentage=100, durationBasedRepGoal=0,
                burnout=False, spotter=False, dropSet=False, eccentric=False, chains=False, flex=False,
                progressive=False, skipSetup=False, skipDemo=False, finalSet=True, warmUp=False,
                calibration=False, practice=False)
    weight = dict(beginTime=begin, endTime=end, beginTimeMcb=1000, endTimeMcb=6000, baseWeight=10, avgWeight=10,
                  chainsWeight=0, eccentricWeight=0, romWeight=0, maxSpottedWeight=0, isoModeSpeed=0,
                  volume=10, concentricWork=100)
    rep = dict(**weight, id=uid(), workoutSetActivityId=row, repNum=1, validRep=True, maxWeight=10,
               avgSpeed=2, maxConSpeed=5, maxEccSpeed=-5, meanConSpeed=3, meanEccSpeed=-3, meanMcbConSpeed=3,
               maxConcentricPower=50, speedAtMaxConcentricPower=5, weightAtMaxConcentricPower=10,
               maxPowerTimeMCB=2000, minPos=0, maxPos=10, maxRom=10, maxROMTimeMCB=3500,
               totalDistanceTraveled=20, conBeginPosition=0, conEndPosition=10, eccBeginPosition=10,
               eccEndPosition=0, conBeginTimeMcb=1000, conEndTimeMcb=3500, eccBeginTimeMcb=3500,
               eccEndTimeMcb=6000, minPosRelativeToBaselineNormalized=0, maxPosRelativeToBaselineNormalized=1,
               leftArmUsage='Grounded', rightArmUsage='ExtendedMoving')
    result = dict(**weight, id=row, duration=5, repCount=1, chainsWeightFrac=0, eccentricWeightFrac=0,
                  romWeightFrac=0, romWeightMode=0, spotterMode='OFF', weightControlMode=10, progressiveMaxWeight=0,
                  cvRepCount=0, offMachineModifiedWeight=0, offMachineModifiedRepCount=0, resistanceLevel=0,
                  suggestedResistanceLevel=0, rememberedWeight=10, suggestedWeight=10, rom=10,
                  strugglingScore=0, inconsistencyScore=0, romStrugglingScore=0, romInconsistencyScore=0,
                  durationStrugglingScore=0, durationInconsistencyScore=0, maxVelStrugglingScore=0,
                  maxVelInconsistencyScore=0, prs=[], triggeredFeedback=[], reps=[rep])
    finish = dict(endTime=end, discarded=False, totalDuration=5, activeDuration=5, restDuration=0,
                  totalMovements=1, totalSets=1, totalReps=1)
    return start, plan, result, finish


class RecordingTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.h = Home(temp.name)
        self.h.setup()

    def local(self, path, *, expected=200, store=True, **kw):
        headers = []
        code, body = self.h.get(path, trainer=True, response_headers=headers, **kw)
        self.assertEqual(expected, code, path)
        authority = [v for k, v in headers if k.lower() == 'x-homegym-store']
        self.assertEqual(['pi-v1'] if store else [], authority, path)
        return body

    def test_namespace_and_receipts(self):
        with self.h.running():
            for version in (1, 2, 3):
                self.local(f'/local/homegym/v{version}/generate_204', expected=204)
            self.local('/generate_204', expected=204, store=False)
            self.local('/local/homegym/v1/generate_204', headers={'Origin': 'null'}, expected=404, store=False)
            self.local('/local/homegym/v1/local/profiles/remove', body={}, method='POST', expected=404, store=False)
            self.local('/local/homegym/v3/local/profiles', body={}, method='POST', expected=404, store=False)
            self.local('/local/profiles', headers={'X-HomeGym-Snapshot': 'v1'})
            self.local('/v6/users/any/workout-activities', body={}, method='POST', expected=404, store=False)
            self.local('/generate_204', headers={'Origin': 'http://example.org'}, expected=403, store=False)
            self.local('/generate_204', headers={'Host': 'example.org'}, expected=403, store=False)
            req = dict(profileId='profile-hg-' + uid(), displayName='Rain', color='#347fca', device=DEVICE)
            add = '/local/homegym/v1/local/profiles'
            self.local(add, method='POST', body=dict(req, device='another'), expected=403)
            for _ in range(2):
                saved = self.local(add, method='POST', body=req, expected=201)
                self.assertEqual(req['profileId'], saved['profile']['id'])
            self.local(add, method='POST', body=dict(req, displayName='Someone else'), expected=409)
            self.h.admin('add', 'RAIN', ok=False)
            people = self.local('/local/homegym/v1/local/profiles')['profiles']
            self.assertEqual(1, sum(p['displayName'] == 'Rain' for p in people))

    def test_catalogue_accepts_only_verified_snapshots_and_invalidates_after_mobile_write(self):
        h = self.h
        phone = h.admin('phone', 'River')
        snapshot = {'X-HomeGym-Snapshot': 'v1', 'X-HomeGym-Catalogue': 'v1'}
        info = '/v6/api/users/userinfo'

        def validator(token, expected=200, headers=snapshot):
            fields = []
            code, _ = h.get(info, token, trainer=True, headers=headers, response_headers=fields)
            self.assertEqual(expected, code)
            return dict(fields).get('X-HomeGym-Catalogue')

        def select(row):
            return self.local('/local/homegym/v1/local/profiles/select', method='POST',
                              body=dict(profileId=row['id'], device=DEVICE))

        with h.running():
            river, kai, _ = self.local('/local/homegym/v1/local/profiles')['profiles']
            session = select(river)
            a, b = session['access_token'], select(kai)['access_token']
            self.assertIsNone(validator(None, 401))
            self.assertIsNone(validator(a, headers={'X-HomeGym-Catalogue': 'v1'}))
            before = validator(a)
            self.assertRegex(before, '^[a-f0-9]{64}$')
            self.assertEqual(before, validator(b))
            key = h.get('/v1/me', phone)[1]['user']['profile']
            draft = dict(title='Row', blocks=[dict(rounds=1, restSec=0,
                         items=[dict(movementId=ROW, reps=8)])])
            code, saved = h.get(f'/v1/profiles/{key}/custom-workouts', phone, method='POST', body=draft)
            self.assertEqual(201, code)
            after = validator(a)
            self.assertRegex(after, '^[a-f0-9]{64}$')
            self.assertNotEqual(before, after)
            self.assertEqual(after, validator(b))
            fields = []
            h.get('/v6/api/explore/custom-workouts', a, headers=snapshot, response_headers=fields, trainer=True)
            self.assertEqual('v1', dict(fields)['X-HomeGym-Details'])
            wid = saved['workoutId']
            path = '/v6/api/homegym-workouts?ids=' + wid
            single = h.get('/v6/api/workouts/' + wid, a, trainer=True)[1]
            self.assertEqual((200, [single, None]), h.get(path + ',' + uid(), a, trainer=True, headers=snapshot))
            self.assertEqual(404, h.get(path, a, trainer=True)[0])
            for suffix, token, status in (('', b, 403), ('', None, 401), (',' + wid, a, 400),
                                          (',2,3,4,5,6,7,8,9', a, 400)):
                self.assertEqual(status, h.get(path + suffix, token, trainer=True, headers=snapshot)[0])
            h.get('/oauth/revoke', trainer=True, method='POST', body={'token': session['refresh_token']})
            self.assertIsNone(validator(a, 401))
            self.assertEqual(401, h.get(path, a, trainer=True, headers=snapshot)[0])
        with h.running():
            self.assertNotEqual(after, validator(select(river)['access_token']))

    def test_late_offline_completion_preserves_the_newer_fractional_second(self):
        h = self.h
        phone = h.admin('phone', 'River')
        base = '/local/homegym/v3'
        latest = datetime.now(timezone.utc).replace(microsecond=649000) - timedelta(hours=1)
        ids = []
        with h.running():
            key = h.get('/v1/me', phone)[1]['user']['profile']
            person = self.local(base + '/local/profiles')['profiles'][0]
            owner = person['nativeUserId']
            token = self.local(base + '/local/profiles/select', method='POST',
                               body=dict(profileId=person['id'], device=DEVICE))['access_token']
            route = base + '/v6/users/' + owner + '/workout-activities'
            for end in (latest, latest.replace(microsecond=0)):
                start, plan, result, finish = lift(owner, completed=end)
                ids.append(start['id'])
                activity = route + '/' + start['id']
                sets = activity + '/set-activities'
                for method, path, data in [('POST', route, start), ('POST', sets, plan),
                                           ('PUT', sets + '/' + result['id'], result),
                                           ('PUT', activity + '/complete', finish)]:
                    self.local(path, token=token, headers={'Request-Tag': owner}, method=method,
                               body=data, expected=204)
        with h.running():
            rows = h.get(f'/v1/profiles/{key}/activities', phone)[1]['items']
            self.assertEqual(ids, [r['id'] for r in rows])

    def test_catalogue_changes_at_midnight_and_in_the_morning(self):
        household.save(self.h.data, dict(household.load(self.h.data), timeZone='Asia/Kolkata'))
        gym, seen = serve.Gym(self.h.data), []
        for hour, minute in ((4, 59), (5, 0), (23, 59), (24, 0)):
            midnight = datetime(2030, 7, 15, tzinfo=gym.zone)
            gym.now = lambda at=midnight + timedelta(hours=hour, minutes=minute): at
            seen.append(gym.stamp())
        self.assertNotEqual(seen[0], seen[1])
        self.assertEqual(seen[1], seen[2])
        self.assertNotEqual(seen[2], seen[3])

    def test_estimate_is_owned_and_never_fills_in_missing_training(self):
        with self.h.running():
            base = '/local/homegym/v3'
            owner, other, _ = self.local(base + '/local/profiles')['profiles']
            token = self.local(base + '/local/profiles/select', method='POST',
                               body=dict(profileId=owner['id'], device=DEVICE))['access_token']
            path = base + '/v6/api/users/{}/strength-estimate'
            uid = owner['nativeUserId']
            auth = dict(token=token, headers={'Request-Tag': uid})
            self.local(path.format(uid), token=token, headers={'Request-Tag': other['nativeUserId']}, expected=401)
            self.local(path.format(other['nativeUserId']), expected=401, **auth)
            score = self.local(path.format(uid), **auth)
            self.assertEqual([], score['history'])
            self.assertIsNone(score['current'])
            self.assertCountEqual(['upper', 'lower', 'core'], score['missing'])

    def test_phone_routine_and_partner_recording(self):
        h = self.h
        owner = h.admin('phone', 'River')
        partner = h.admin('phone', 'Kai', '--read', 'River')
        with h.running():
            river, kai = h.get('/v1/me', partner)[1]['profiles']
            routines = '/v1/profiles/{}/custom-workouts'
            create = routines.format(river['key'])
            draft = dict(title='Morning practice', blocks=[dict(rounds=1, restSec=0,
                         items=[dict(movementId=ROW, reps=8)])])
            self.assertEqual(403, h.get(create, partner, method='POST', body=draft)[0])
            status, saved = h.get(create, owner, method='POST', body=draft)
            self.assertEqual(201, status)

        with h.running():
            self.assertNotIn(saved['workoutId'], json.dumps(h.get(routines.format(kai['key']), partner)[1]))
            self.assertIn(saved['workoutId'], json.dumps(h.get(create, owner)[1]))
            base = '/local/homegym/v1'
            people = [river['nativeUserId'], kai['nativeUserId']]
            directory = self.local(base + '/local/profiles')
            profiles = {p['nativeUserId']: p['id'] for p in directory['profiles']}
            sessions = []
            for who in people:
                response = self.local(base + '/local/profiles/select', method='POST',
                                      body=dict(profileId=profiles[who], device=DEVICE))
                sessions.append(dict(token=response['access_token'], headers={'Request-Tag': who}))
            workout = self.local(base + '/v6/api/workouts/' + saved['workoutId'], **sessions[0])
            timelines = base + '/v6/api/workout-timelines/'
            solo = self.local(timelines + 'generate?initialTimeline=true', method='POST', body=workout, **sessions[0])
            self.assertEqual(workout['id'], solo['workoutId'])
            tandem = timelines + f'tandem-generate?userIds={people[0]}&userIds={people[1]}&initialTimeline=true'
            graph = self.local(tandem, method='POST', body=workout, **sessions[0])
            self.assertEqual(people, [s['title'] for s in graph['sections'] if s['name'] == 'TandemUser'])
            first, second = manual_pair(workout, people)
            path = base + '/v6/users/{}/workout-activities'
            self.local(path.format(people[1]), method='POST', body=second, **sessions[1], expected=403)
            self.assertFalse(any(p['openWorkout'] for p in h.get('/v1/status', partner)[1]['profiles']))
            for person, session, start in zip(people, sessions, [first, second]):
                self.local(path.format(person), method='POST', body=start, **session, expected=204)
                stored = self.local(path.format(person) + '/' + start['id'], **session)
                self.assertEqual((person, workout['id']), (stored['userId'], stored['workoutId']))
            self.assertNotIn(saved['workoutId'], json.dumps(h.get(routines.format(kai['key']), partner)[1]))
            self.assertTrue(all(p['openWorkout'] for p in h.get('/v1/status', partner)[1]['profiles']))

    def test_a_workout_of_two_is_saved_without_somebody_who_was_removed(self):
        """Written down by hand and sent late. Whoever is still there keeps the workout, the first or the second of the two."""
        base = '/local/homegym/v1'
        route = '/v6/users/{me}/workout-activities'
        with self.h.running():
            for stays, goes in ((0, 1), (1, 0)):
                pair = [Person(self.h, 'River'), Person(self.h, ('Kai', 'Toni')[stays])]
                workout = dict(pair[stays].workout('Press Day'), id=uid(), title='Row')
                source = dict(workout['sets'][0], workoutId=workout['id'], movementId=ROW, prescribedReps=8)
                workout = pair[0].call('/local/companion/users/{me}/custom-workouts',
                                       {k: v for k, v in dict(workout, sets=[source], userId=pair[0].id).items() if k != 'createdAt'},
                                       expected=201)
                pair[0].call('/v6/api/workout-timelines/tandem-generate?userIds=%s&userIds=%s&initialTimeline=true'
                             % tuple(person.id for person in pair), workout, base=base)
                starts = list(manual_pair(workout, [person.id for person in pair]))
                me, start = pair[stays], starts[stays]
                own, = start['contentCard']['recordingParticipants'][stays]['setActivityIds']
                begin = datetime.fromisoformat(start['beginTime'])
                at = lambda seconds: (begin + timedelta(seconds=seconds)).isoformat(timespec='milliseconds').replace('+00:00', 'Z')
                done = dict.fromkeys(by_hand._NOTHING, 0) | dict(
                    id=own, baseWeight=20, beginTime=at(20 * stays), endTime=at(20 * stays + 10), duration=10, repCount=8,
                    volume=160, spotterMode='OFF', reps=[], prs=[], triggeredFeedback=[])
                finish = dict(endTime=at(40), discarded=False, totalDuration=25, activeDuration=10, restDuration=15,
                              totalSets=1, totalMovements=1, totalReps=8)
                mine = f'{route}/{start["id"]}'
                if stays:
                    me.call(route, start, base=base, expected=403)               # the first of the two comes first
                else:
                    me.call(route, start, base=base, expected=204)
                    me.call(f'{mine}/set-activities/{own}', done, 'PUT', 204, base)
                    me.call(f'{mine}/complete', finish, 'PUT', 400, base)         # the other one may still send his sets
                self.local('/local/profiles/remove', method='POST', body={'nativeUserId': pair[goes].id}, store=False)
                me.call(route, start, base=base, expected=204)
                me.call(f'{mine}/set-activities/{own}', done, 'PUT', 204, base)
                me.call(f'{mine}/complete', dict(finish, totalDuration=5, restDuration=-5), 'PUT', 400, base)
                me.call(f'{mine}/complete', dict(finish, totalDuration=99, restDuration=89), 'PUT', 400, base)
                for _ in range(2):
                    me.call(f'{mine}/complete', finish, 'PUT', 204, base)
                found = me.call('/v6/api/formatted/users/{me}/workout-summaries/' + start['id'], base=base)
                self.assertEqual((8, 160, 25), (found['totalReps'], found['totalVolume'], found['duration']))

    def test_save_reopen_and_retries_for_new_member(self):
        with self.h.running():
            self.h.admin('add', 'Mika')
            saved = self.check_first_lift()
        self.check_reopen(*saved)

    def check_first_lift(self):
        h = self.h
        phone = h.admin('phone', 'Mika')
        key = h.get('/v1/me', phone)[1]['user']['profile']
        self.assertEqual(0, h.get(f'/v1/profiles/{key}/summary', phone)[1]['totals']['workouts'])
        observer = h.admin('phone', 'River')
        directory = self.local('/local/homegym/v1/local/profiles')
        profile = next(p for p in directory['profiles'] if p['displayName'] == 'Mika')
        base = '/local/homegym/v3'
        select = dict(profileId=profile['id'], device=DEVICE)
        self.local(base + '/local/profiles/select', method='POST', body=dict(select, device='other'), expected=401)
        auth = self.local(base + '/local/profiles/select', method='POST', body=select)['access_token']
        who = self.local(base + '/v6/api/users/userinfo', token=auth)['id']
        self.assertEqual(profile['nativeUserId'], who)
        start, plan, result, finish = lift(who)
        route = base + '/v6/users/' + who + '/workout-activities'
        current = route + '/' + start['id']
        rows = current + '/set-activities'
        entry = rows + '/' + result['id']
        activity = f'/v1/profiles/{key}/activities'
        self.assertEqual([], h.get(activity, phone)[1]['items'])
        session = dict(token=auth, headers={'Request-Tag': who})
        self.local(route, method='POST', body=start, expected=401)
        self.local(route, **session, method='POST', body=dict(start, deviceId='other'), expected=403)
        for method, path, data in [('POST', route, start), ('POST', rows, plan),
                                   ('PUT', entry, result), ('PUT', current + '/complete', finish)]:
            for _ in range(2):
                self.local(path, **session, method=method, body=data, expected=204)
            complete = path.endswith('/complete')
            me, = h.get('/v1/status', phone)[1]['profiles']
            self.assertEqual((key, 'backend', not complete), (me['key'], me['openWorkoutSource'], me['openWorkout']))
            self.assertFalse(h.get('/v1/status', observer)[1]['profiles'][0]['openWorkout'])
            summary = h.get(f'/v1/profiles/{key}/summary', phone)
            self.assertEqual(200, summary[0])
            self.assertEqual(int(complete), summary[1]['totals']['workouts'])
        self.assertEqual(result['id'], self.local(entry, **session)['id'])
        self.assertEqual(403, h.get(activity, observer)[0])
        self.assertEqual(1, len(h.get(activity, phone)[1]['items']))
        return phone, key, start['id']

    def check_reopen(self, phone, key, ident):
        h = self.h
        activity = f'/v1/profiles/{key}/activities'
        with h.running():
            item, = h.get(activity, phone)[1]['items']
            self.assertEqual((ident, 1, 10), (item['id'], item['reps'], item['volumeLb']))
            self.assertEqual(200, h.get(activity + '/' + ident, phone)[0])
            self.assertEqual(1, h.get(f'/v1/profiles/{key}/summary', phone)[1]['totals']['workouts'])
