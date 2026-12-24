"""Rules for workouts lifted with weight. recording_schema.json has the form of each body, here is what its numbers must
have to do with each other: one impossible number would spoil the records of a movement for good.
"""
from datetime import timedelta

from .checks import FREE_LIFTS, REST, Conflict, NotYet, need, now, same, when
from .shapes import shape

SOURCE = 'homegym-powered'
SPRING = 26                              # weight mode in which the pull grows with the way, from level 1 to 10
_AHEAD = timedelta(seconds=120)          # two clocks in one house, and the way in between
MOST_SAMPLES = 100000


def _past(*moments):
    if moments and max(moments) > now() + _AHEAD:
        raise NotYet("The trainer's clock is ahead")


def _close(a, b, share, least):
    return abs(a - b) <= max(least, share * max(abs(a), abs(b)))


# ------------------------------------------------------------ the start
def check_start(body, uid):
    shape('start', body)
    _past(when(body['beginTime']))
    rows, partners = body['workoutSetActivity'], body['partnerActivityIds']
    need(all(row['workoutActivityId'] == body['id'] and row['workoutId'] == body['workoutId'] for row in rows)
         and len({row['id'] for row in rows}) == len(rows), 'Planned sets')
    need(rows or body['workoutId'] in FREE_LIFTS, 'No planned sets')         # a free lift plans while lifting
    need(body['id'] not in partners and body.get('partnerActivityId') == (partners[0] if partners else None), 'Partner')


def check_session(body, others, _here):
    """`others` are the recordings with the same session. One other person, and one of the two names the other: whoever
    joins names somebody who began alone."""
    if len(others) > 1 or any(other.id not in body['partnerActivityIds'] and body['id'] not in
                              other.start['partnerActivityIds'] for other in others):
        raise Conflict('This session is used already')


# ------------------------------------------------------------ while lifting
def check_info(recording, body):
    shape('setInfo', body)
    need(body['workoutActivityId'] == recording.id and body['workoutId'] == recording.start['workoutId'], 'Planned set')
    if body['workoutId'] in FREE_LIFTS:
        return
    known = {row.get(key) for row in recording.infos.values() if row['setId'] == body['setId']
             for key in ('movementId', 'originalMovementId')} - {None}
    need({body['movementId'], body.get('originalMovementId')} & known, 'This set is not in this workout')


def check_set(recording, body):
    """Returns the set as it is kept."""
    shape('poweredSet', body)
    info = recording.infos.get(body['id'])
    need(info is not None and body['id'] not in recording.removed, 'Unknown set')
    start, end = when(body['beginTime']), when(body['endTime'])
    need(when(recording.start['beginTime']) - timedelta(seconds=5) <= start < end, 'Set time')
    _past(end)
    need(body['duration'] <= (end - start).total_seconds() + 1, 'Set duration')
    spring = body['weightControlMode'] == SPRING
    need(bool(body['resistanceLevel']) == spring and (spring or not body['suggestedResistanceLevel']), 'Spring level')
    need(not spring or body['baseWeight'] == 5 and body['spotterMode'] == 'OFF' and not (
        body['chainsWeight'] or body['eccentricWeight'] or body['romWeight'] or body['romWeightMode']), 'Spring weight')
    need(body['repCount'] == len(body['reps']), 'Count of the repetitions')
    if body['reps']:
        need(info['movementId'] != REST, 'Repetitions in a rest')
        _check_reps(body, start, end, spring)
    else:
        need(body['volume'] == 0 and body['concentricWork'] == 0 and not body['prs'], 'Numbers without repetitions')
    # Less than a second is one second: a set that was done takes time.
    return dict(body, duration=max(body['duration'], 1))


def _check_reps(body, start, end, spring):
    prior, ids, reps = start, set(), body['reps']
    for place, rep in enumerate(reps, 1):
        need(rep['repNum'] == place and rep['workoutSetActivityId'] == body['id'] and rep['id'] not in ids,
             'Order of the repetitions')
        ids.add(rep['id'])
        first, last = when(rep['beginTime']), when(rep['endTime'])
        need(prior <= first < last <= end, 'Time of a repetition')
        prior = first
        need(_close(rep['maxConcentricPower'], rep['speedAtMaxConcentricPower'] * rep['weightAtMaxConcentricPower'],
                    .01, .5), 'Power of a repetition')
        base = rep['baseWeight']
        most = 150 if spring else 2 * (base + rep['chainsWeight'] + rep['romWeight'] + rep['eccentricWeight'] / 2)
        need(base + rep['maxSpottedWeight'] - .6 <= rep['volume'] <= most + .6, 'Volume of a repetition')
    need(body['baseWeight'] == reps[-1]['baseWeight'] and
         all(_close(body[key], reps[-1][key], 0, .01) for key in ('chainsWeight', 'eccentricWeight', 'romWeight')),
         'Weight of the set')
    need(_close(body['maxSpottedWeight'], min(rep['maxSpottedWeight'] for rep in reps), 0, .01), 'Help of the spotter')
    if spring:                          # counted by its time, not by its repetitions
        need(body['volume'] <= 75 * (body['duration'] + 1) and body['concentricWork'] <= body['volume'] * 200 + 1,
             'Volume of the set')
        return
    need(_close(body['volume'], sum(rep['volume'] for rep in reps), .002, .5), 'Volume of the set')
    need(_close(body['concentricWork'], sum(rep['concentricWork'] for rep in reps), .002, 1), 'Work of the set')


def new_samples(recording, body):
    """The heart rates that are not kept yet."""
    shape('heartRateValues', body)
    times = [when(sample['timestamp']) for sample in body]
    _past(*times)
    begin, end = when(recording.start['beginTime']), recording.finish and when(recording.finish['endTime'])
    held, fresh = {at: row['heartRate'] for at, row in recording.samples.items()}, []
    for at, sample in zip(times, body):
        need(begin <= at and (not end or at <= end), 'Heart rate outside the workout')
        if at in held:
            need(held[at] == sample['heartRate'], 'Two heart rates at one moment')
            continue
        held[at] = sample['heartRate']
        fresh.append(sample)
    need(len(held) <= MOST_SAMPLES, 'Too many heart rates')
    return fresh


# ------------------------------------------------------------ the end
def check_finish(recording, body, _others, _here):
    shape('completion', body)
    begin, end, sets = when(recording.start['beginTime']), when(body['endTime']), recording.sets
    need(end >= begin, 'End before the start')
    _past(end)
    if body['discarded']:               # shown nowhere, whatever was measured before
        need('discardReason' in body, 'Reason')
        return
    need('discardReason' not in body and sets, 'Nothing was lifted')
    need(body['totalSets'] == len(sets) and body['totalReps'] == sum(row['repCount'] for row in sets.values())
         and body['totalMovements'] == len({recording.infos[key]['movementId'] for key in sets}), 'Totals')
    need(body['totalDuration'] <= (end - begin).total_seconds() + 5, 'Duration')


def fits(start, plan):
    """Every planned row of the start is a set of this plan. One-sided movements have a row for each side."""
    planned = {row['id']: {row['movementId'], row.get('originalMovementId')} for row in plan['sets']}
    return all(row['movementId'] in planned.get(row['setId'], ()) for row in start['workoutSetActivity'])


def both_sides(_start, _plan, _movement):
    return ()                            # each side is a row of its own


def check_repeat(held, body):
    """A set may be sent again with corrected numbers until the workout is over."""
    return same(held, body)

