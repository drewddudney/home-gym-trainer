"""One finished workout as the pages of the app and the phones show it.

Only what was measured counts. A planned set nobody did is not in it.
"""
import math

from .checks import REST, Damaged

VERSION = 2                            # raise it when the same recording gives another summary
JOULES = 4.4482216152605 * 0.0254      # per pound-inch
RECORD_MODES = frozenset((10, 11, 12, 13, 15, 16))     # weight modes whose sets count for the records of a movement


def curve(reps):
    """The share of the best single that goes `reps` times. The trainer app draws the same line."""
    return .3 + .7 * math.exp(-.048609 * (reps - 1))


def half_up(value):
    return math.floor(value + .5)


def _sum(rows, key):
    return sum(row[key] for row in rows)


def _mean(rows, key):
    return _sum(rows, key) / len(rows)


def one_rep_max(done, movement):
    """What one arm could lift once, judged by this set. None without repetitions or weight.

    The weight can change in a break: four repetitions with 30 pounds and six with 45 are ten with 30 or six with 45, but
    never ten with 45. Each weight counts with the repetitions that had at least as much, and the best one is it."""
    weights = {rep['baseWeight']: rep for rep in done['reps']}          # the last repetition with each
    if len(weights) < 2:
        return _single(done, done['repCount'], movement)
    return max(filter(None, (_single(rep, sum(other['baseWeight'] >= base for other in done['reps']), movement)
                             for base, rep in weights.items())), default=None)


def _single(done, reps, movement):
    base = done['baseWeight']
    if not base or not reps:
        return None
    # The extra weight of the modes is there only for a part of the repetitions.
    extra = max(reps - 1, 0) / reps * .25 * done['eccentricWeight'] + max(reps - 2, 0) / reps * .35 * (
        done['chainsWeight'] + done['romWeight'])
    each = reps / 2 if movement['isAlternating'] and movement['countReps'] else reps
    return (base + extra) / curve(each)


def is_bar(movement):
    return (movement.get('onMachineInfo') or {}).get('accessory') == 'StraightBar'


def _records(pairs, movement, whole):
    found = {}
    if not whole:                      # a total for both sides does not say how many each side did
        single = [x for x in (one_rep_max(done, movement) for _, done in pairs) if x]
        if single:
            found['oneRepMax'] = half_up(max(single) * (2 if is_bar(movement) else 1))
    reps = [rep for _, done in pairs for rep in done['reps']]
    best = max(reps, key=lambda rep: rep['maxConcentricPower'], default=None)
    if best and best['maxConcentricPower'] > 0 and best['speedAtMaxConcentricPower'] > 0 < best[
            'weightAtMaxConcentricPower']:
        found.update(maxConPower=best['maxConcentricPower'], velAtMaxConPower=best['speedAtMaxConcentricPower'],
                     weightAtMaxConPower=best['weightAtMaxConcentricPower'])
    return found


def _line(pairs, movement, whole):
    """One set as one line, however many sides it had."""
    pairs = sorted(pairs, key=lambda pair: pair[0].get('sideNumber') or 0)
    plan, sides = pairs[0][0], [done for _, done in pairs]
    times = 2 if whole else 1
    line = {
        'repetition': plan['repetition'], 'repetitionTotal': plan['repetitionTotal'],
        'repCount': _sum(sides, 'repCount'), 'cvRepCount': _sum(sides, 'cvRepCount'),
        'repGoal': times * sum(p.get('prescribedReps') or p.get('durationBasedRepGoal') or 0 for p, _ in pairs),
        'duration': half_up(_sum(sides, 'duration')),
        'durationGoal': times * sum(p.get('prescribedDuration') or 0 for p, _ in pairs),
        'weight': half_up(_mean(sides, 'baseWeight')), 'chainsWeight': _mean(sides, 'chainsWeight'),
        'eccWeight': _mean(sides, 'eccentricWeight'), 'flexWeight': _mean(sides, 'romWeight'),
        # Help of the spotter is written as weight taken away, so it is negative.
        'spottedWeight': max(side['maxSpottedWeight'] for side in sides),
        'spotterMode': sides[0]['spotterMode'], 'weightControlMode': sides[0]['weightControlMode'],
        'prs': list(dict.fromkeys(record for side in sides for record in side['prs'])),
        'associatedSetActivityIds': [p['id'] for p, _ in pairs],
        'beginTime': min(side['beginTime'] for side in sides), 'endTime': max(side['endTime'] for side in sides),
        'warmUp': plan['warmUp'], 'dropSet': plan['dropSet'],
        'offMachineModifiedWeight': half_up(_mean(sides, 'offMachineModifiedWeight')),
        'offMachineModifiedRepCount': half_up(_sum(sides, 'offMachineModifiedRepCount')),
        'totalWork': half_up(_sum(sides, 'concentricWork') * JOULES),
        'resistanceLevel': half_up(max(side['resistanceLevel'] for side in sides)),
        'triggeredFeedback': [cue for side in sides for cue in side['triggeredFeedback']]}
    arms = 2 if is_bar(movement) else 1
    if arms == 2:
        line['barWeight'] = half_up(2 * _mean(sides, 'baseWeight'))              # the number on the dial
    if any(rep['baseWeight'] != side['baseWeight'] for side in sides for rep in side['reps']):
        used = [rep['baseWeight'] * arms for side in sides for rep in side['reps']]
        line['weightRange'] = [half_up(min(used)), half_up(max(used))]           # changed in a break: from and to
    most = [rep['maxWeight'] for side in sides for rep in side['reps']]
    if most:
        line['avgMaxWeight'] = half_up(sum(most) / len(most))
    line.update(_records(pairs, movement, whole))
    return line


def _reached(infos, sets, both):
    """Percent of the planned repetitions and seconds that were done. Every side of every set counts the same."""
    parts = []
    for info in infos:
        times = 2 if info['setId'] in both else 1
        goal, key = ((info.get('prescribedDuration') or 0, 'duration') if info.get('prescribedDuration')
                     else (info.get('prescribedReps') or 0, 'repCount'))
        if goal and info['movementId'] != REST:
            parts.append(min(1, sets.get(info['id'], {}).get(key, 0) / (goal * times)))
    return int(100 * sum(parts) / len(parts) + 1e-9) if parts else 0


def summarize(recording, finish, movement):
    """`movement(id)` gives the movement of the list."""
    start, plan, both = recording.start, recording.plan, set(recording.both_sides)
    groups = {}
    for ident, done in recording.sets.items():
        info = recording.infos[ident]
        key = info['movementId'], info['blockNumber'], info.get('setGroup')
        groups.setdefault(key, {}).setdefault(info['setId'], []).append((info, done))
    shown, volume, work = [], 0, 0
    for (move, block, _), lines in groups.items():
        about, pairs = movement(move), [pair for each in lines.values() for pair in each]
        lifted, joules = sum(d['volume'] for _, d in pairs), sum(d['concentricWork'] for _, d in pairs)
        reps = sum(d['repCount'] for _, d in pairs)
        volume, work = volume + lifted, work + joules
        if move == REST and not (lifted or reps):
            continue
        first = pairs[0][0]
        shown.append({
            'movementId': move, 'movementName': about['name'], 'totalVolume': half_up(lifted),
            'totalWork': half_up(joules * JOULES), 'blockStart': first['blockStart'], 'blockNumber': block,
            'sets': [_line(each, about, ident in both) for ident, each in lines.items()],
            'description': first.get('description'), 'genericMovement': about['isGeneric'],
            'offMachine': not about['onMachine'], 'countReps': about['countReps'], 'reps': reps,
            'avgWeight': lifted / reps if reps else 0})
    if finish['totalSets'] != len(recording.sets) or finish['totalReps'] != sum(g['reps'] for g in shown):
        raise Damaged('The totals of this workout differ from its sets')
    return {
        'id': start['id'], 'userId': start['userId'], 'workoutId': start['workoutId'],
        'isGuidedWorkout': start['contentCard']['isGuidedWorkout'], 'isInProgram': bool(start.get('programId')),
        'isBaselineWorkout': False, 'programId': start.get('programId'), 'programWorkoutId': start.get('programWorkoutId'),
        'duration': finish['totalDuration'], 'timeUnderTension': finish['activeDuration'],
        'repGoalPercentage': _reached([i for i in recording.infos.values() if i['id'] not in recording.removed],
                                      recording.sets, both),
        'totalReps': finish['totalReps'], 'movementSets': shown, 'movementAdvancedMetrics': [], 'name': plan['title'],
        'UTCTimestamp': start['beginTime'], 'endTime': finish['endTime'], 'totalVolume': half_up(volume),
        'totalWork': half_up(work * JOULES), 'targetArea': plan.get('targetArea'), 'level': plan.get('level') or '',
        'groupIds': plan.get('groupIds') or [], 'workoutType': start['workoutType'], 'assetID': plan.get('assetId'),
        'completed': True, 'overallStrengthScore': None, 'lastWorkoutSummary': None, 'userAchievements': [],
        'calories': recording.calories(), 'workoutAdjustmentIds': [],
        'trainingTypeIds': plan.get('trainingTypeIds') or []}

