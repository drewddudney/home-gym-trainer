"""What the trainer app says to the server, for tests: sign in, read the shelves, record a workout set by set."""
from datetime import datetime, timedelta, timezone
import json
import uuid

DEVICE = 'FICTIONAL_33'
BASE = '/local/homegym/v3'
REST = '00000000-0000-0000-0000-000000000005'
FLAGS = ('blockStart', 'burnout', 'spotter', 'dropSet', 'eccentric', 'chains', 'flex', 'skipSetup', 'skipDemo',
         'finalSet', 'warmUp', 'progressive')


def stamp(when):
    return when.isoformat(timespec='milliseconds').replace('+00:00', 'Z')


def measured(row, begin, reps, pounds, seconds=30):
    """One lifted set as the app reports it. Numbers only, no trainer is involved. pounds may be a list, one for each repetition."""
    if isinstance(pounds, list):
        done = measured(row, begin, reps, pounds[-1], seconds)
        for rep, base in zip(done['reps'], pounds, strict=True):
            rep.update(baseWeight=base, avgWeight=base, maxWeight=base, volume=base, concentricWork=base * 10,
                       maxConcentricPower=5 * base, weightAtMaxConcentricPower=base)
        return dict(done, avgWeight=sum(pounds) / reps, volume=sum(pounds), concentricWork=10 * sum(pounds))
    begin_at, end_at = stamp(begin), stamp(begin + timedelta(seconds=seconds))
    weight = dict(baseWeight=pounds, avgWeight=pounds, chainsWeight=0, eccentricWeight=0, romWeight=0,
                  maxSpottedWeight=0, isoModeSpeed=0)
    each = [dict(weight, id=str(uuid.uuid5(uuid.UUID(row), str(n))), workoutSetActivityId=row, repNum=n, validRep=True,
                 beginTime=begin_at, endTime=end_at, beginTimeMcb=1000 * n, endTimeMcb=1000 * n + 900,
                 maxWeight=pounds, volume=pounds, concentricWork=pounds * 10,
                 avgSpeed=2, maxConSpeed=5, maxEccSpeed=-5, meanConSpeed=3, meanEccSpeed=-3, meanMcbConSpeed=3,
                 maxConcentricPower=5 * pounds, speedAtMaxConcentricPower=5, weightAtMaxConcentricPower=pounds,
                 maxPowerTimeMCB=1000 * n + 100, minPos=0, maxPos=20, maxRom=20, maxROMTimeMCB=1000 * n + 400,
                 totalDistanceTraveled=40, conBeginPosition=0, conEndPosition=20, eccBeginPosition=20,
                 eccEndPosition=0, conBeginTimeMcb=1000 * n, conEndTimeMcb=1000 * n + 400,
                 eccBeginTimeMcb=1000 * n + 400, eccEndTimeMcb=1000 * n + 900,
                 minPosRelativeToBaselineNormalized=0, maxPosRelativeToBaselineNormalized=1,
                 leftArmUsage='ExtendedMoving', rightArmUsage='ExtendedMoving') for n in range(1, reps + 1)]
    return dict(weight, id=row, beginTime=begin_at, endTime=end_at, beginTimeMcb=1000, endTimeMcb=1000 * reps + 900,
                volume=pounds * reps, concentricWork=pounds * 10 * reps,
                duration=seconds, repCount=reps, chainsWeightFrac=0, eccentricWeightFrac=0, romWeightFrac=0,
                romWeightMode=0, spotterMode='OFF', weightControlMode=10, progressiveMaxWeight=0, cvRepCount=0,
                offMachineModifiedWeight=0, offMachineModifiedRepCount=0, resistanceLevel=0,
                suggestedResistanceLevel=0, rememberedWeight=-1, suggestedWeight=-1, rom=20 if reps else 0,
                strugglingScore=0, inconsistencyScore=0, romStrugglingScore=0, romInconsistencyScore=0,
                durationStrugglingScore=0, durationInconsistencyScore=0, maxVelStrugglingScore=0,
                maxVelInconsistencyScore=0, prs=[], triggeredFeedback=[], reps=each)


class Person:
    """One signed-in person at the trainer. ``home`` is test_household.Home."""

    def __init__(self, home, name):
        self.home = home
        profile = next(p for p in home.get('/local/profiles', trainer=True)[1]['profiles'] if p['displayName'] == name)
        self.id, self.profile, self.name = profile['nativeUserId'], profile['id'], name
        self.token = None
        self.token = self.call('/local/profiles/select', body=dict(profileId=self.profile, device=DEVICE))['access_token']

    def call(self, path, body=None, method=None, expected=200, base='', headers=None):
        path = path.replace('{me}', self.id)
        code, answer = self.home.get(base + path, self.token, trainer=True, body=body,
                                     method=method or ('GET' if body is None else 'POST'),
                                     headers=dict({'Request-Tag': self.id} if self.token else {}, **headers or {}))
        if code not in (expected if isinstance(expected, tuple) else (expected,)):
            raise AssertionError(f'{method or ""} {path}: {code} instead of {expected}: {json.dumps(answer)[:300]}')
        return answer

    def custom(self):
        """{title: tile} of the custom workouts on this person's shelf."""
        return {tile['title']: tile for group in self.call('/v6/api/explore/custom-workouts')
                for tile in group['tiles'] if tile['type'] == 'CUSTOM_WORKOUT'}

    def workout(self, title):
        return self.call('/v6/api/workouts/' + self.custom()[title]['workoutId'])

    def weights(self, workout):
        """{movement: pounds per arm the server proposes, None = none}."""
        asked = dict(resistanceProfileVersion='', workout=dict(id=workout['id'], sets=workout['sets']))
        return {row['movementId']: row.get('weight')
                for row in self.call('/v6/api/users/{me}/workout-suggested-weights', asked)}


def record(people, workout, catalog, pounds=10, began=None, *, plan=True, stop_after=None, seen=None, places=None, discard=False):
    """Everybody plays every set of the workout. Returns the activity ids, in the order of ``people``. Without ``plan`` the
    timeline was asked for already. With ``stop_after`` it is left running, and ``seen`` gets its id and the finished sets.
    ``places`` says for each person where in his program this is, or None."""
    began = began or datetime.now(timezone.utc) - timedelta(hours=1)
    session = str(uuid.uuid4())
    ids = [str(uuid.uuid4()) for _ in people]
    if not plan:
        pass
    elif len(people) == 1:
        people[0].call('/v6/api/workout-timelines/generate?initialTimeline=true', workout, base=BASE)
    else:
        people[0].call('/v6/api/workout-timelines/tandem-generate?userIds=%s&userIds=%s&initialTimeline=true'
                       % tuple(p.id for p in people), workout, base=BASE)
    route = '/v6/users/{me}/workout-activities'
    for person, activity, place in zip(people, ids, places or [None] * len(people)):
        others = [i for i in ids if i != activity]
        rows = []
        for source in workout['sets']:
            sides = (0, 1) if catalog[source['movementId']]['isTwoSided'] else (None,)
            for side in sides:
                row = dict(id=str(uuid.uuid4()), workoutActivityId=activity, workoutId=workout['id'],
                           setId=source['id'], movementId=source['movementId'], movementSide='Both',
                           focus=source.get('focus') or '', durationBasedRepGoal=round((source.get('prescribedDuration')
                                                                                       or 0) / 3.5),
                           calibration=False, practice=False, description=source.get('description') or '')
                row.update({k: source[k] for k in FLAGS})
                row.update({k: source[k] for k in ('weightPercentage', 'blockNumber', 'repetition', 'repetitionTotal',
                                                   'round', 'sortOrder', 'setGroup')})
                row.update({k: source[k] for k in ('prescribedReps', 'prescribedDuration') if source.get(k)})
                if side is not None:
                    row['sideNumber'] = side
                rows.append(row)
        start = dict(id=activity, userId=person.id, deviceId=DEVICE, workoutSessionId=session, workoutId=workout['id'],
                     workoutType=workout['type'], workoutPlaybackType='MiniDemo', beginTime=stamp(began),
                     partnerActivityIds=others, hasAppleWatch=False, recoveryWeight=False, isDemo=False,
                     resistanceProfileVersion='', mcbServiceVersion='', workoutSetActivity=rows,
                     contentCard=dict(recordingSource='homegym-powered', workoutTitle=workout['title'], style='',
                                      isGuidedWorkout=False, isActiveRecovery=False, tags=[], goalIds=[], groupIds=[],
                                      trainingTypeIds=[]), **place or {})
        if others:
            start['partnerActivityId'] = others[0]
        person.call(route, start, expected=204, base=BASE)
        moment, reps, moves = began, 0, set()
        for row in rows[:stop_after]:
            move = catalog[row['movementId']]
            count = row.get('prescribedReps', 0) if move['onMachine'] else 0
            result = measured(row['id'], moment, count, 0 if not count else pounds(count) if callable(pounds) else pounds)
            person.call(f'{route}/{activity}/set-activities/{row["id"]}', result, 'PUT', 204, BASE)
            moment, reps = moment + timedelta(seconds=31), reps + count
            moves.add(row['movementId'])
        if stop_after:
            seen += [activity, *(row['setId'] for row in rows[:stop_after])]
            continue
        person.call(f'{route}/{activity}/complete',
                    dict(endTime=stamp(moment), discarded=discard, **({'discardReason': 'UserChoice'} if discard else {}), totalDuration=int((moment - began).total_seconds()),
                         activeDuration=30 * len(rows), restDuration=0, totalMovements=len(moves),
                         totalSets=len(rows), totalReps=reps), 'PUT', 204, BASE)
    return ids
