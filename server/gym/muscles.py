"""Two estimates for the pages about the body. They are only shown and never choose a weight."""
from collections import defaultdict
import datetime as dt

from . import starter
from .checks import stamp
from .summary import curve

REGIONS = {'upper': ('Back', 'Chest', 'Shoulders', 'Biceps', 'Triceps', 'Forearms'), 'core': ('Abs', 'Obliques'),
           'lower': ('Glutes', 'Quads', 'Hamstrings', 'Calves')}
GROUPS = tuple(name for names in REGIONS.values() for name in names)
# How much one repetition tires a muscle, in percent: main, helping, a little.
PER_REP = {3: 1.5, 2: .9, 1: .4}
SECONDS_PER_REP = 4                  # held positions
FRESH_AFTER = 72                     # hours
UP, DOWN = .5, .25                   # how far a level follows a better or a weaker day


def _tires():
    return {ident: {name: PER_REP[much] for name, much in muscles.items() if name in GROUPS}
            for ident, muscles in starter.muscle_words().items()}


def readiness(entries, now):
    """({muscle: 0 to 100 percent rested}, how many workouts say so)"""
    tires, tired, count = _tires(), dict.fromkeys(GROUPS, 0), 0
    for entry in entries:
        hours = (now - entry.at) / dt.timedelta(hours=1)
        if not 0 <= hours < FRESH_AFTER:
            continue
        count += 1
        for ident, move in entry.moves.items():
            times = move['reps'] or move['seconds'] / SECONDS_PER_REP
            for name, much in tires.get(ident, {}).items():
                tired[name] += times * much * (1 - hours / FRESH_AFTER)
    return {name: round(100 - min(100, much)) for name, much in tired.items()}, count


def _mean(values):
    return sum(values) / len(values)


def strength(entries, catalog):
    """How strong this person is compared with the beginning: every movement starts at 100. A muscle is the middle of the
    movements that train it most, a region the middle of its muscles."""
    level, first, muscles, history = {}, {}, defaultdict(dict), []
    for entry in reversed(entries):
        best = {}
        for row in entry.lifts:
            if row['full'] > 0:
                full = row['base'] / curve(min(row['full'], 20))
                best[row['movement']] = max(full, best.get(row['movement'], 0))
        for ident, most in best.items():
            held = level.get(ident)
            level[ident] = most if held is None else held + (UP if most > held else DOWN) * (most - held)
            first.setdefault(ident, most)
            for name in (catalog.get(ident) or {}).get('muscleGroups') or ():
                muscles[name][ident] = 100 * level[ident] / first[ident]
        scores = {region: _mean([_mean(list(muscles[name].values())) for name in names if muscles.get(name)])
                  for region, names in REGIONS.items() if any(muscles.get(name) for name in names)}
        if best and len(scores) == len(REGIONS):
            history.append({'activityTime': stamp(entry.at), 'workoutActivityId': entry.id, 'estimated': True,
                            **{region: round(score) for region, score in scores.items()},
                            'overall': round(_mean(list(scores.values())))})
    missing = [region for region in ('upper', 'lower', 'core') if not any(muscles.get(name) for name in REGIONS[region])]
    now = dict(history[-1], muscles={name: round(_mean(list(moves.values()))) for name, moves in muscles.items()
                                     if moves and name in GROUPS}) if history else None
    return {'version': 1, 'current': now, 'missing': missing, 'anchored': False, 'history': history}
