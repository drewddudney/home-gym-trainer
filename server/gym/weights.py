"""The weight a set starts with, from what this person lifted before. The person can always change it on the trainer.

The rule: take the newest sets of the movement, prefer the ones with the same goal. All repetitions done: a little more.
Missed: a little less, twice in a row twice as much less. Long ago, helped by the spotter, done at the very limit or begun
with less than the weight at its end: the same again. Another goal changes the weight only so far, and after a miss never
upwards. A movement without history gets no answer, and the app starts it at its lowest weight.
"""
from datetime import timedelta
import math

from .checks import BadRequest, need, now, number, valid_id, when
from .summary import curve

STANDARD = 10                        # weight mode: the same weight in both directions of the movement
UP_POUNDS, UP_SHARE = 1.0, .02
LESS, MUCH_LESS = .95, .90
HARD = .95                           # effort of the hardest set, 0 to 1
LONG_AGO = 56                        # days
LOWEST = .5
LIGHTEST = 5                         # pounds, the trainer has no less
MOST = 1.15                          # as much more as fewer repetitions may bring


def _percent(row):
    percent = row.get('weightPercentage', 100)
    return percent if type(percent) is int and 0 < percent <= 200 else None


def _plain(row):
    return not any(row.get(flag) for flag in ('calibration', 'progressive', 'practice'))


def _full_reps(done):
    """How many repetitions had at least the weight the set ended with. It can change in a break."""
    lighter = sum(rep['baseWeight'] < done['baseWeight'] for rep in done.get('reps') or ())
    return (done.get('repCount') or 0) - lighter


def lifts(infos, sets):
    """The sets of one workout the rule can learn from, in short. `infos` = plan, `sets` = {id: what was done}."""
    found = []
    for ident, done in sets.items():
        info = infos.get(ident) or done
        # A share of the weight that came out at the trainer's lowest says nothing about the whole.
        if (_plain(info) and not info.get('warmUp') and _percent(info) and done.get('weightControlMode') == STANDARD
                and number(done.get('baseWeight')) and done['baseWeight'] > (LIGHTEST if _percent(info) < 100 else 0)
                and (done.get('duration') or 0) > 0
                and type(info.get('prescribedReps')) is int and info['prescribedReps'] > 0 and done.get('endTime')):
            found.append({'movement': info['movementId'], 'set': [info.get('setId'), info.get('repetition'), info.get('round')],
                          'goal': info['prescribedReps'], 'reps': done.get('repCount') or 0, 'full': _full_reps(done),
                          'percent': _percent(info), 'base': done['baseWeight'], 'end': done['endTime'],
                          'effort': done.get('strugglingScore'), 'helped': bool(done.get('maxSpottedWeight'))})
    return found


def _missed(rows, alternating):
    # An alternating movement may count both arms or one of them: half the goal is then no miss.
    return any(row['goal'] - row['reps'] >= min(2, row['goal']) and not (alternating and row['reps'] * 2 == row['goal'])
               for row in rows)


def _raised(rows):
    """Not all repetitions were done with the weight at the end of the set."""
    return any(row['full'] < min(row['reps'], row['goal']) for row in rows)


def _most(rows, alternating):
    return 1 if _missed(rows, alternating) or _raised(rows) else MOST


def _last(rows):
    return max(when(row['end']) for row in rows)


def _full(row):
    """The weight at 100 percent."""
    return row['base'] * 100 / row['percent']


def _telling(rows):
    """The newest set, or the newest nearest to the whole weight when that one was lighter."""
    ends = lambda row: when(row['end'])
    return min(max(rows, key=ends), max(rows, key=lambda row: (row['percent'], ends(row))), key=_full)


def _half(value):
    return max(LOWEST, round(value * 2) / 2)


def _direction(workouts, today, alternating):
    """(factor, whether a little more is right) from the newest workouts with the movement."""
    newest = workouts[0]
    if _missed(newest, alternating):
        return (MUCH_LESS if len(workouts) > 1 and _missed(workouts[1], alternating) else LESS), False
    efforts = [row['effort'] for row in newest if number(row['effort'])]
    hold = ((today - _last(newest)).days >= LONG_AGO or any(row['helped'] for row in newest)
            or (efforts and max(efforts) >= HARD))
    return 1, not hold


def starting(workouts, goal, percent, today, alternating=False):
    """Pounds per arm, or None. `workouts` = the lifts of one movement, a list per workout, the newest first."""
    if not workouts:
        return None
    since = _last(workouts[0]) - timedelta(days=LONG_AGO)
    same = next((rows for rows in workouts if any(row['goal'] == goal for row in rows) and _last(rows) > since), None)
    rows = same or workouts[0]
    last = _telling([row for row in rows if not same or row['goal'] == goal])
    source = min((row for row in rows if row['set'] == last['set']), key=_full)          # the weaker side decides
    factor, more = _direction(workouts[workouts.index(rows):], today, alternating)
    weight = _full(source) * percent / 100
    if not same:
        weight *= min(max((1 + min(source['goal'], 20) / 30) / (1 + min(goal, 20) / 30), .85), _most(rows, alternating))
    elif more and not _raised([row for row in rows if row['set'] == last['set']]):
        weight += max(UP_POUNDS, UP_SHARE * weight)
    return _half(weight * factor)


def _goal(row):
    """Repetitions the app reckons with: a set by the clock counts one for each 3.5 seconds."""
    reps, seconds = row.get('prescribedReps'), row.get('prescribedDuration')
    if type(reps) is int and reps > 0:
        return reps
    return math.floor(seconds / 3.5 + .5) if number(seconds) and seconds > 0 else 0


def _answer(row, pounds):
    percent = _percent(row)
    return {'setId': row['id'], 'movementId': row['movementId'], 'prescribedReps': _goal(row), 'prevSuggestedWeightState': '',
            'weight': pounds * 100 / percent, 'setWeightPercentage': percent, 'resistanceLevel': None}


def suggest(body, past, running, movement):
    """The answer for a workout or one set of it. `past(movement id)` gives the lifts of finished workouts, `running` the
    ones of this workout so far, `movement(id)` the movement."""
    workout = body.get('workout') if isinstance(body, dict) else None
    rows = workout.get('sets') if isinstance(workout, dict) else None
    need(isinstance(rows, list) and len(rows) <= 1024 and all(isinstance(row, dict) for row in rows), 'A workout is needed')
    for row in rows:
        valid_id(row.get('id'))
        valid_id(row.get('movementId'))
    wanted = body.get('setId')
    if wanted is not None and valid_id(wanted) not in {row['id'] for row in rows}:
        raise BadRequest('This set is not in the workout')
    today, anchors, planned = now(), {}, {}
    lifted = {ident: _telling([row for row in running if row['movement'] == ident])
              for ident in {row['movement'] for row in running}}
    for row in rows:
        about = movement(row['movementId'])
        if not (_plain(row) and _percent(row) and _goal(row) and row.get('prescribedResistanceLevel') is None
                and about['countReps'] and about['onMachine']):
            continue
        # On the curve of the app an alternating movement counts half: each arm does half of the repetitions.
        half = 2 if about['isAlternating'] else 1
        move = lambda full, first, goal, most: full * min(curve(goal / half) / curve(first / half), most)
        ident, goal, percent = row['movementId'], _goal(row), _percent(row)
        if ident in lifted:
            done = lifted[ident]
            planned[row['id']] = _half(move(_full(done), done['goal'], goal, _most([done], half == 2)) * percent / 100)
        elif ident not in anchors:
            rows_before = past(ident)
            pounds = starting(rows_before, goal, percent, today, half == 2)
            anchors[ident] = pounds and (pounds * 100 / percent, goal, _most(rows_before[0], half == 2))
            if pounds:
                planned[row['id']] = pounds
        elif anchors[ident]:
            full, first, most = anchors[ident]
            planned[row['id']] = _half(move(full, first, goal, most) * percent / 100)
    return [_answer(row, planned[row['id']]) for row in rows if row['id'] in planned and wanted in (None, row['id'])]

