"""Rules for workouts entered by hand: the app counts what people say they did and nothing is measured.

Two people take turns, and the app sends both workouts once they are over. So a start says already which sets follow,
their order is fixed, and nobody is finished before the sets of both are here. Somebody who was removed from the
household meanwhile sends nothing any more, and the other one's workout is saved without him.
"""
import hashlib
import re

from .checks import REST, UUID, Conflict, Missing, NotAllowed, need, same, valid_id, when

SOURCE = 'homegym-manual'
KINDS = ('Linear', 'DailyLift', 'PT', 'Custom')
LONGEST = 7 * 86400
_NOTHING = ('cvRepCount', 'concentricWork', 'chainsWeight', 'eccentricWeight', 'maxSpottedWeight', 'romWeight',
            'weightControlMode', 'offMachineModifiedWeight', 'offMachineModifiedRepCount', 'resistanceLevel')
_EMPTY = ('reps', 'prs', 'triggeredFeedback')
_FIELDS = {'id', 'baseWeight', 'beginTime', 'endTime', 'duration', 'repCount', 'volume', 'spotterMode', *_NOTHING, *_EMPTY}


def _uuid(value):
    need(isinstance(value, str) and re.fullmatch(UUID, value), 'Invalid id')
    return value


def _count(value, low=0, high=2 ** 31 - 1):
    need(type(value) is int and low <= value <= high, 'A number is out of range')
    return value


def _goal(row):
    seconds, reps = _count(row.get('prescribedDuration') or 0, 0, 3600), _count(row.get('prescribedReps') or 0, 0, 1000)
    need(bool(seconds) != bool(reps), 'Repetitions or seconds')
    return seconds, reps


def _turns(start):
    """{user id: his place in the workout}"""
    return {person['userId']: person for person in start['contentCard']['recordingParticipants']}


def _expected(start):
    """The planned rows that were done, in their order."""
    rows = {row['id']: row for row in start['workoutSetActivity']}
    return [rows[key] for key in _turns(start)[start['userId']]['setActivityIds']]


# ------------------------------------------------------------ the start
def check_start(body, uid):
    card = body.get('contentCard')
    need(isinstance(card, dict) and card.get('recordingSource') == SOURCE and card.get('isGuidedWorkout') is False
         and body.get('isDemo') is False and body.get('workoutType') in KINDS
         and not any(key in body for key in ('programId', 'programEnrollmentId', 'programWorkoutId')), 'Kind of workout')
    session, workout = _uuid(body.get('workoutSessionId')), valid_id(body.get('workoutId'))
    need(card.get('recordingSessionId') == session and re.fullmatch('[a-f0-9]{64}', str(card.get('recipeDigest'))), 'Session')
    when(body.get('beginTime'))
    _count(card.get('recordingRestSeconds', 0), 0, LONGEST)
    people, used = card.get('recordingParticipants'), {session}
    need(isinstance(people, list) and 1 <= len(people) <= 2, 'One or two people')
    for person in people:
        need(isinstance(person, dict) and set(person) == {'userId', 'activityId', 'setActivityIds'}
             and isinstance(person['setActivityIds'], list) and 1 <= len(person['setActivityIds']) <= 1024, 'Person')
        valid_id(person['userId'])
        for ident in (person['activityId'], *person['setActivityIds']):
            need(_uuid(ident) not in used, 'An id is used twice')
            used.add(ident)
    mine = _turns(body).get(uid)
    need(len(_turns(body)) == len(people) and mine and mine['activityId'] == body['id'], 'Whose workout this is')
    need(body.get('partnerActivityIds') == [p['activityId'] for p in people if p['userId'] != uid], 'Partner')
    need(len(people[0]['setActivityIds']) - len(people[-1]['setActivityIds']) in (0, 1), 'A turn is missing')
    _check_rows(body, workout, mine['setActivityIds'], used)


def _check_rows(body, workout, done, used):
    rows, seen, sets, place = body.get('workoutSetActivity'), set(), set(), 0
    need(isinstance(rows, list) and 1 <= len(rows) <= 1024, 'Planned sets')
    digest = hashlib.sha256(body['workoutType'].encode())
    for row in rows:
        need(isinstance(row, dict), 'Planned set')
        key, ident, movement = _uuid(row.get('id')), valid_id(row.get('setId')), valid_id(row.get('movementId'))
        need(row.get('workoutActivityId') == body['id'] and row.get('workoutId') == workout and key not in seen
             and ident not in sets, 'Planned set')
        seen.add(key)
        sets.add(ident)
        if movement == REST or place == len(done):
            need(key not in used, 'A set nobody did has the id of a done one')
            continue
        need(key == done[place] and not row.get('practice') and not row.get('calibration'), 'Order of the sets')
        _goal(row)
        place += 1
        digest.update(('/%s/%s/%s' % (key, ident, movement)).encode())
    need(place == len(done) and digest.hexdigest() == body['contentCard'].get('setMappingDigest'), 'Order of the sets')


def _planned(start):
    return [{key: value for key, value in row.items() if key not in ('id', 'workoutActivityId')}
            for row in start['workoutSetActivity']]


def check_session(body, others, here):
    """Both say the same about the workout. The first of the two comes first. `here(uid)`: still in the household."""
    card = body['contentCard']
    for other in others:
        theirs = other.start.get('contentCard')
        need(all(body.get(key) == other.start.get(key) for key in (
            'workoutId', 'workoutType', 'deviceId', 'beginTime', 'workoutPlaybackType'))
             and all(same(card.get(key), theirs.get(key)) for key in (
                 'recordingSource', 'recordingParticipants', 'recordingRestSeconds', 'recipeDigest'))
             and same(_planned(body), _planned(other.start)), 'The two starts differ')
    first = card['recordingParticipants'][0]
    if first['userId'] != body['userId'] and first['activityId'] not in {other.id for other in others} and here(first['userId']):
        raise NotAllowed('The first person comes first')


def fits(start, plan):
    rows, sent = plan['sets'], start['workoutSetActivity']
    return len(rows) == len(sent) and plan.get('type') == start['workoutType'] and all(
        row['id'] == mine['setId'] and row['movementId'] == mine['movementId']
        and all((row.get(key) or None) == (mine.get(key) or None) for key in (
            'prescribedReps', 'prescribedDuration', 'sideNumber', 'movementSide')) for row, mine in zip(rows, sent))


def both_sides(_start, plan, movement):
    """The sets whose number stands for both sides together."""
    return [row['id'] for row in plan['sets'] if row['movementId'] != REST and movement(row['movementId'])['isTwoSided']
            and row.get('sideNumber') is None and row.get('movementSide') in (None, '', 'Both')]


# ------------------------------------------------------------ sets
def check_info(_recording, _body):
    raise Missing('The sets of this workout are fixed')


def check_set(recording, body):
    rows = _expected(recording.start)
    place = next((n for n, row in enumerate(rows) if row['id'] == body.get('id')), None)
    need(place is not None, 'Unknown set')
    if body['id'] not in recording.sets:
        need(place == len(recording.sets), 'The sets come in their order')
        before = list(recording.sets.values())
        _measure(recording, rows[place], body, when(before[-1]['endTime'] if before else recording.start['beginTime']))
    return body


def _measure(recording, info, body, earliest):
    need(set(body) == _FIELDS and body['spotterMode'] == 'OFF' and all(body[key] == [] for key in _EMPTY)
         and all(type(body[key]) is int and body[key] == 0 for key in _NOTHING), 'Only what a person can count')
    seconds, goal = _goal(info)
    machine = recording.movement(info['movementId']).get('onMachineInfo')
    loaded = bool(goal and machine)
    need(not loaded or machine['resistanceType'] == 'Standard', 'This movement needs the trainer')
    weight = _count(body['baseWeight'], 1, 100) if loaded else _count(body['baseWeight'], 0, 0)
    reps, duration = _count(body['repCount'], 0, 1000), _count(body['duration'], 1)
    start, end = when(body['beginTime']), when(body['endTime'])
    need(earliest <= start < end and duration <= (end - start).total_seconds() + 1, 'Time of the set')
    longest = seconds * (2 if info['setId'] in recording.both_sides else 1)
    need(_count(body['volume']) == weight * reps and (not reps and duration <= longest if seconds else reps > 0),
         'Totals of the set')


def check_repeat(held, body):
    if not same(held, body):
        raise Conflict('This set is saved with other numbers')
    return True


def new_samples(_recording, _body):
    raise Missing('Nothing is measured in this workout')


# ------------------------------------------------------------ the end
def check_finish(recording, body, others, here):
    both = {row.id: row.sets for row in (recording, *others)}
    people = recording.start['contentCard']['recordingParticipants']
    turns, planned = [], sum(len(person['setActivityIds']) for person in people)
    for who, person in enumerate(people):
        sets = both.get(person['activityId'], {})
        need(list(sets) == person['setActivityIds'] or not here(person['userId']), 'Sets are missing')
        turns += [(place, who, row) for place, row in enumerate(sets.values())]
    begin = before = when(recording.start['beginTime'])
    for _, _, row in sorted(turns, key=lambda turn: turn[:2]):
        need(before <= when(row['beginTime']), 'The turns overlap')
        before = when(row['endTime'])
    total = recording.start['contentCard'].get('recordingRestSeconds', 0) + sum(row['duration'] for _, _, row in turns)
    if len(turns) < planned:             # how long the sets took that never came, only the app knows
        total = _count(body.get('totalDuration'), total)
    end, sets = when(body.get('endTime')), recording.sets.values()
    need(before <= end and total <= (end - begin).total_seconds() + planned, 'Duration')
    active = sum(row['duration'] for row in sets)
    need(same(body, dict(
        endTime=body['endTime'], discarded=False, totalDuration=total, activeDuration=active, restDuration=total - active,
        totalSets=len(sets), totalMovements=len({recording.infos[key]['movementId'] for key in recording.sets}),
        totalReps=sum(row['repCount'] for row in sets))), 'Totals')

