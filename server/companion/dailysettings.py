"""Daily Lift settings: what a person picks for the model-made Daily Lift, what it means on a date, and the block
setup rule for plans. Pure, apart from one small JSON file (SettingsStore).

Settings (one set per profile; these defaults when nothing is stored):

  split       {"type": "auto", "rotation": []}
              auto            no rotation: the planner balances recent training itself
              push_pull_legs  push, pull, legs              upper_lower  upper, lower
              full_body       full                          body_part    chest, back, legs, shoulders, arms
              custom          rotation = 1 to 7 day types, each at most once
  goal        "tonal"         follow the trainer profile's primary goal (mapped by GOAL_WORDS), or
              "strength" | "muscle" | "endurance"
  length      {"source": "tonal"}  the trainer profile's workout length, or
              {"source": "custom", "minMinutes": 10..120, "maxMinutes": 10..120}
  blockSetup  "same"       every move in a block uses the same gear, arm height and arm angle
              "same_gear"  every move in a block uses the same gear
              "any"        no rule

Day types and their muscle groups (the catalog's own muscle group names):
  push  Chest, Shoulders, Triceps      pull  Back, Biceps, Forearms     legs  Quads, Glutes, Hamstrings, Calves
  upper push + pull                    lower legs                       full  every group
  chest Chest   back Back   shoulders Shoulders   arms Biceps, Triceps, Forearms   core Abs, Obliques

A movement belongs to a day type when its primary muscle group (the first one the catalog lists) is one of the day's
groups. The catalog lists Abs or Obliques as a helper group of many presses, rows and squats, so only the primary group
counts.

The next day of a rotation (next_day):
  1. Every completed workout of the 14 days before the date is read; each working set counts once, for the primary
     muscle group of its movement. Sets whose primary group is Abs or Obliques are left out, unless the rotation has
     the core day: short core work may finish any day without changing what kind of day it was.
  2. A workout counts for every day type of the rotation that got at least 30% of its counted sets, and always for the
     day type that got the most (ties: all of them). So an upper-body day counts as push and as pull.
  3. The next day is the day type whose last counting workout is the oldest. A day type with no workout in the 14 days
     counts as the oldest of all; ties go by the order of the rotation.
  After push on Monday, legs on Tuesday and pull on Wednesday, the next day is push.
"""
import datetime
import re

if __package__:
    from . import dailylift
else:
    import dailylift

CORE_GROUPS = ('Abs', 'Obliques')
ALL_GROUPS = ('Chest', 'Shoulders', 'Triceps', 'Back', 'Biceps', 'Forearms', 'Quads', 'Glutes', 'Hamstrings',
              'Calves', 'Abs', 'Obliques')
PUSH = ('Chest', 'Shoulders', 'Triceps')
PULL = ('Back', 'Biceps', 'Forearms')
LEGS = ('Quads', 'Glutes', 'Hamstrings', 'Calves')
DAY_TYPES = (
    ('push', 'Push', PUSH),
    ('pull', 'Pull', PULL),
    ('legs', 'Legs', LEGS),
    ('upper', 'Upper body', PUSH + PULL),
    ('lower', 'Lower body', LEGS),
    ('full', 'Full body', ALL_GROUPS),
    ('chest', 'Chest', ('Chest',)),
    ('back', 'Back', ('Back',)),
    ('shoulders', 'Shoulders', ('Shoulders',)),
    ('arms', 'Arms', ('Biceps', 'Triceps', 'Forearms')),
    ('core', 'Core', CORE_GROUPS),
)
DAY = {name: {'label': label, 'muscleGroups': list(groups)} for name, label, groups in DAY_TYPES}
SPLITS = (
    ('auto', 'No split: the planner balances the week', ()),
    ('push_pull_legs', 'Push, pull, legs', ('push', 'pull', 'legs')),
    ('upper_lower', 'Upper and lower body', ('upper', 'lower')),
    ('full_body', 'Full body', ('full',)),
    ('body_part', 'One body part a day', ('chest', 'back', 'legs', 'shoulders', 'arms')),
    ('custom', 'Custom', ()),
)
SPLIT = {name: list(rotation) for name, _, rotation in SPLITS}
GOALS = (('tonal', 'Follow my trainer goal'), ('strength', 'Strength'), ('muscle', 'Build muscle'),
         ('endurance', 'Calorie burn'))
GOAL_VALUES = tuple(value for value, _ in GOALS)
BLOCK_SETUPS = (('same', 'Same gear and arm position'), ('same_gear', 'Same gear'), ('any', 'No rule'))
BLOCK_SETUP_VALUES = tuple(value for value, _ in BLOCK_SETUPS)
LENGTH_SOURCES = ('tonal', 'custom')
MINUTES = (10, 120)
MAX_ROTATION = 7
DEFAULT_MINUTES = (20, 60)          # when the trainer profile has no workout length (config may change it)
NEXT_DAY_WINDOW = 14                # days of completed workouts read for the next day
COVER_SHARE = 0.3                   # a workout counts for a day type that got at least this share of its sets
ARM_VALUES = ('high', 'middle', 'low')
SETTINGS_KEYS = ('split', 'goal', 'length', 'blockSetup')
# The trainer profile's goal name -> a goal, by the first group with a word that starts with one of its stems.
GOAL_WORDS = (
    ('strength', ('strength', 'stronger', 'power')),
    ('muscle', ('muscle', 'growth', 'hypertrophy', 'build', 'size')),
    ('endurance', ('weight', 'fat', 'calorie', 'lean', 'endurance', 'fitness', 'cardio', 'condition', 'tone',
                   'toning')),
)
FALLBACK_GOAL = 'muscle'


class SettingsError(ValueError):
    pass


def defaults(block_setup='same'):
    """The settings of a profile that has stored none. An install may change the block setup default (companion
    config daily_lift.default_block_setup); the contract default is "same"."""
    return {'split': {'type': 'auto', 'rotation': []}, 'goal': 'tonal',
            'length': {'source': 'tonal', 'minMinutes': None, 'maxMinutes': None}, 'blockSetup': block_setup}


def options(minutes=MINUTES):
    return {'splits': [{'type': name, 'label': label, 'rotation': list(rotation)} for name, label, rotation in SPLITS],
            'dayTypes': [{'type': name, 'label': label, 'muscleGroups': list(groups)}
                         for name, label, groups in DAY_TYPES],
            'goals': [{'value': value, 'label': label} for value, label in GOALS],
            'blockSetups': [{'value': value, 'label': label} for value, label in BLOCK_SETUPS],
            'minutes': {'min': minutes[0], 'max': minutes[1]}}


def _whole(value, low=MINUTES[0], high=MINUTES[1]):
    return type(value) is int and low <= value <= high


def normalize(stored, base=None):
    """Stored settings (possibly missing, old or damaged) -> complete settings; anything unusable is the default
    (`base`, else defaults()). Complete settings come back unchanged whatever the base."""
    out = json_copy(base) if base else defaults()
    if not isinstance(stored, dict):
        return out
    split = stored.get('split')
    if isinstance(split, dict) and split.get('type') in SPLIT:
        kind = split['type']
        rotation = split.get('rotation')
        if kind != 'custom':
            out['split'] = {'type': kind, 'rotation': list(SPLIT[kind])}
        elif isinstance(rotation, list) and 1 <= len(rotation) <= MAX_ROTATION and \
                all(r in DAY for r in rotation) and len(set(rotation)) == len(rotation):
            out['split'] = {'type': 'custom', 'rotation': list(rotation)}
    if stored.get('goal') in GOAL_VALUES:
        out['goal'] = stored['goal']
    length = stored.get('length')
    if isinstance(length, dict):
        low, high = length.get('minMinutes'), length.get('maxMinutes')
        numbers = _whole(low) and _whole(high) and low <= high
        if length.get('source') == 'custom' and numbers:
            out['length'] = {'source': 'custom', 'minMinutes': low, 'maxMinutes': high}
        elif length.get('source') == 'tonal':
            out['length'] = {'source': 'tonal', 'minMinutes': low if numbers else None,
                             'maxMinutes': high if numbers else None}
    if stored.get('blockSetup') in BLOCK_SETUP_VALUES:
        out['blockSetup'] = stored['blockSetup']
    return out


def json_copy(value):
    if isinstance(value, dict):
        return {k: json_copy(v) for k, v in value.items()}
    if isinstance(value, list):
        return [json_copy(v) for v in value]
    return value


def _listed(values):
    return ', '.join(values)


def _unknown(where, given, allowed):
    extra = sorted(str(k) for k in given if k not in allowed)
    if extra:
        raise SettingsError('%s.%s: unknown field (allowed: %s)' % (where, extra[0], _listed(allowed)))


def merge(current, given, base=None):
    """The settings after a change: `given` holds some of split, goal, length and blockSetup (the others keep their
    current value). Raises SettingsError naming the first problem."""
    if not isinstance(given, dict):
        raise SettingsError('settings must be an object with some of: %s' % _listed(SETTINGS_KEYS))
    _unknown('settings', given, SETTINGS_KEYS)
    out = normalize(current, base)
    if 'split' in given:
        split = given['split']
        if not isinstance(split, dict):
            raise SettingsError('settings.split must be an object: {"type": ..., "rotation": [...]}')
        _unknown('settings.split', split, ('type', 'rotation'))
        kind = split.get('type')
        if kind not in SPLIT:
            raise SettingsError('settings.split.type must be one of %s' % _listed(SPLIT))
        rotation = split.get('rotation')
        if rotation is not None and not isinstance(rotation, list):
            raise SettingsError('settings.split.rotation must be a list of day types')
        if kind == 'custom':
            if rotation is None:
                raise SettingsError('settings.split.rotation is required for a custom split (1 to %d day types)'
                                    % MAX_ROTATION)
            if not 1 <= len(rotation) <= MAX_ROTATION or not all(isinstance(r, str) and r in DAY for r in rotation):
                raise SettingsError('settings.split.rotation needs 1 to %d day types from: %s'
                                    % (MAX_ROTATION, _listed(DAY)))
            twice = next((r for i, r in enumerate(rotation) if r in rotation[:i]), None)
            if twice:
                raise SettingsError('settings.split.rotation lists "%s" twice; each day type may appear once (the '
                                    'next day is always the one done longest ago)' % twice)
            out['split'] = {'type': 'custom', 'rotation': list(rotation)}
        else:
            if rotation is not None and rotation != SPLIT[kind]:
                if kind == 'auto':
                    raise SettingsError('settings.split.rotation must be empty for auto')
                raise SettingsError('settings.split.rotation of %s is always %s; use type "custom" for another '
                                    'rotation' % (kind, _listed(SPLIT[kind])))
            out['split'] = {'type': kind, 'rotation': list(SPLIT[kind])}
    if 'goal' in given:
        if given['goal'] not in GOAL_VALUES:
            raise SettingsError('settings.goal must be one of %s' % _listed(GOAL_VALUES))
        out['goal'] = given['goal']
    if 'length' in given:
        length = given['length']
        if not isinstance(length, dict):
            raise SettingsError('settings.length must be an object: {"source": ..., "minMinutes": ..., '
                                '"maxMinutes": ...}')
        _unknown('settings.length', length, ('source', 'minMinutes', 'maxMinutes'))
        source = length.get('source')
        if source not in LENGTH_SOURCES:
            raise SettingsError('settings.length.source must be tonal or custom')
        low, high = length.get('minMinutes'), length.get('maxMinutes')
        for name, value in (('minMinutes', low), ('maxMinutes', high)):
            if value is not None and not _whole(value):
                raise SettingsError('settings.length.%s must be a whole number of minutes, %d to %d'
                                    % ((name,) + MINUTES))
        if (low is None) != (high is None):
            raise SettingsError('settings.length needs both minMinutes and maxMinutes, or neither')
        if low is None:
            low, high = out['length']['minMinutes'], out['length']['maxMinutes']
        if source == 'custom' and low is None:
            raise SettingsError('settings.length needs minMinutes and maxMinutes for a custom length')
        if low is not None and low > high:
            raise SettingsError('settings.length.minMinutes must not be more than maxMinutes')
        out['length'] = {'source': source, 'minMinutes': low, 'maxMinutes': high}
    if 'blockSetup' in given:
        if given['blockSetup'] not in BLOCK_SETUP_VALUES:
            raise SettingsError('settings.blockSetup must be one of %s' % _listed(BLOCK_SETUP_VALUES))
        out['blockSetup'] = given['blockSetup']
    return out


def changed_keys(before, after, base=None):
    before, after = normalize(before, base), normalize(after, base)
    return [key for key in SETTINGS_KEYS if before[key] != after[key]]


def rotation_of(settings):
    return list(normalize(settings)['split']['rotation'])


# ------------------------------------------------------------------------------------------------ goals and length
def goal_from_name(name):
    """The trainer profile's goal name -> strength, muscle or endurance (FALLBACK_GOAL when no word matches)."""
    words = re.findall(r'[a-z]+', name.lower()) if isinstance(name, str) else []
    for goal, stems in GOAL_WORDS:
        if any(word.startswith(stem) for word in words for stem in stems):
            return goal
    return FALLBACK_GOAL


def tonal_minutes(preferences):
    """(min, max) whole minutes from the trainer profile's workout length (seconds), or None."""
    prefs = preferences if isinstance(preferences, dict) else {}
    low, high = prefs.get('durationMinSec'), prefs.get('durationMaxSec')
    if not all(isinstance(v, (int, float)) and not isinstance(v, bool) and v > 0 for v in (low, high)):
        return None
    low, high = sorted((int(round(low / 60.0)), int(round(high / 60.0))))
    low, high = max(MINUTES[0], min(MINUTES[1], low)), max(MINUTES[0], min(MINUTES[1], high))
    return low, high


def tonal_goal_name(preferences):
    primary = (preferences or {}).get('primaryGoal') if isinstance(preferences, dict) else None
    name = primary.get('name') if isinstance(primary, dict) else None
    return name.strip()[:80] if isinstance(name, str) and name.strip() else None


def effective(settings, preferences, day, next_day, default_minutes=DEFAULT_MINUTES):
    """What the settings mean on `day`: goal, length, block setup and the next day of the rotation."""
    settings = normalize(settings)
    tonal_goal = tonal_goal_name(preferences)
    if settings['goal'] != 'tonal':
        goal, goal_source = settings['goal'], 'settings'
    elif tonal_goal:
        goal, goal_source = goal_from_name(tonal_goal), 'tonal'
    else:
        goal, goal_source = FALLBACK_GOAL, 'default'
    length = settings['length']
    tonal = tonal_minutes(preferences)
    if length['source'] == 'custom':
        minutes, length_source = (length['minMinutes'], length['maxMinutes']), 'settings'
    elif tonal:
        minutes, length_source = tonal, 'tonal'
    else:
        minutes, length_source = tuple(default_minutes), 'default'
    return {'date': day, 'goal': goal, 'goalSource': goal_source, 'tonalGoal': tonal_goal,
            'minMinutes': minutes[0], 'maxMinutes': minutes[1], 'lengthSource': length_source,
            'blockSetup': settings['blockSetup'], 'nextDay': next_day}


def shown(settings, eff):
    """Settings as answered: a length without stored minutes shows the effective ones."""
    out = normalize(settings)
    out['split'] = dict(out['split'], rotation=list(out['split']['rotation']))
    if out['length']['minMinutes'] is None:
        out['length'] = dict(out['length'], minMinutes=eff['minMinutes'], maxMinutes=eff['maxMinutes'])
    return out


# ------------------------------------------------------------------------------------------------ the next day
def primary_group(groups):
    """The first muscle group a catalog movement lists, or None."""
    for group in groups if isinstance(groups, list) else []:
        if isinstance(group, str) and group:
            return group
    return None


def counts_for(primaries, rotation):
    """The rotation day types one workout counts for, from the primary muscle group of each working set."""
    types = list(dict.fromkeys(rotation))
    with_core = any(set(DAY[t]['muscleGroups']) <= set(CORE_GROUPS) for t in types)
    counted = [g for g in primaries if isinstance(g, str) and (with_core or g not in CORE_GROUPS)]
    if not counted:
        return []
    shares = {t: sum(1 for g in counted if g in DAY[t]['muscleGroups']) / float(len(counted)) for t in types}
    top = max(shares.values())
    if top <= 0:
        return []
    return [t for t in types if shares[t] >= COVER_SHARE or shares[t] == top]


def _names(types):
    labels = [DAY[t]['label'].lower() for t in types]
    if len(labels) <= 2:
        return ' and '.join(labels)
    return ', '.join(labels[:-1]) + ' and ' + labels[-1]


def next_day(rotation, workouts, day, window=NEXT_DAY_WINDOW):
    """{type, label, muscleGroups, reason, lastDone} for `day`, or None without a rotation.
    workouts: [(YYYY-MM-DD, [primary muscle group per working set])], completed before `day`."""
    types = list(dict.fromkeys(rotation or []))
    if not types:
        return None
    first = (dailylift.parse_date(day) - datetime.timedelta(days=window)).isoformat()
    last = {t: None for t in types}
    for date, primaries in workouts or []:
        if not (isinstance(date, str) and first <= date < day):
            continue
        for t in counts_for(primaries, types):
            if last[t] is None or date > last[t]:
                last[t] = date
    pick = min(types, key=lambda t: (last[t] is not None, last[t] or '', types.index(t)))
    label = DAY[pick]['label']
    never = [t for t in types if last[t] is None]
    if len(types) == 1:
        reason = '%s is next: it is the only day in this split.' % label
    elif last[pick] is None and len(never) == len(types):
        reason = ('%s is next: no workout of the last %d days matched %s, so the rotation starts at its first day.'
                  % (label, window, _names(types)))
    elif last[pick] is None and len(never) == 1:
        reason = '%s is next: it has no workout in the last %d days.' % (label, window)
    elif last[pick] is None:
        reason = ('%s is next: %s have no workout in the last %d days, and %s comes first in the rotation.'
                  % (label, _names(never), window, label.lower()))
    else:
        tied = [t for t in types if last[t] == last[pick]]
        others = [t for t in types if t not in tied]
        if len(tied) > 1:
            reason = ('%s is next: %s were last done together %s, and %s comes first in the rotation.'
                      % (label, _names(tied), _ago(last[pick], day), label.lower()))
        else:
            reason = ('%s is next: it was last done %s, longer ago than %s.'
                      % (label, _ago(last[pick], day), _names_with_dates(others, last, day)))
    return {'type': pick, 'label': label, 'muscleGroups': list(DAY[pick]['muscleGroups']), 'reason': reason,
            'lastDone': {t: last[t] for t in types}}


def _ago(date, day):
    """How long before `day` (the plan's date) `date` was, in words: 'yesterday', '3 days ago'."""
    days = (dailylift.parse_date(day) - dailylift.parse_date(date)).days
    return 'yesterday' if days == 1 else '%d days ago' % days


def _names_with_dates(types, last, day):
    parts = ['%s (%s)' % (DAY[t]['label'].lower(), _ago(last[t], day)) for t in types]
    if len(parts) <= 2:
        return ' and '.join(parts)
    return ', '.join(parts[:-1]) + ' and ' + parts[-1]


# ------------------------------------------------------------------------------------------------ block setup
def arm_value(value):
    """A catalog arm label ('High', 'Middle', 'Low') -> 'high' | 'middle' | 'low', else None."""
    if isinstance(value, str) and value.strip().lower() in ARM_VALUES:
        return value.strip().lower()
    return None


def arm_fields(movement):
    """{armHeight, armAngle} of a backend catalog movement (onMachineInfo.cartHeight / armAngle)."""
    info = movement.get('onMachineInfo') if isinstance(movement, dict) else None
    info = info if isinstance(info, dict) else {}
    return {'armHeight': arm_value(info.get('cartHeight')), 'armAngle': arm_value(info.get('armAngle'))}


def setup_of(movement):
    info = movement.get('onMachineInfo') if isinstance(movement, dict) else None
    info = info if isinstance(info, dict) else {}
    accessory = info.get('accessory') if isinstance(info.get('accessory'), str) and info.get('accessory') else None
    return dict(arm_fields(movement), accessory=accessory)


def describe_setup(setup):
    return '%s, arm height %s, arm angle %s' % (setup['accessory'] or 'gear unknown', setup['armHeight'] or 'unknown',
                                                setup['armAngle'] or 'unknown')


def setup_problems(plan, catalog, rule):
    """Problems of a checked plan under a block setup rule: 'same' (gear + arm height + arm angle per block),
    'same_gear' (gear per block) or 'any' (none). Each names the block, its moves and their setups."""
    if rule not in ('same', 'same_gear'):
        return []
    errors = []
    what = 'gear and arm position' if rule == 'same' else 'gear'
    for b, block in enumerate(plan.get('blocks') or []):
        moves = list(dict.fromkeys(item.get('movementId') for item in block.get('items') or []))
        if len(moves) < 2:
            continue
        rows = []
        for ident in moves:
            movement = catalog.get(ident) or {}
            setup = setup_of(movement)
            key = (setup['accessory'],) if rule == 'same_gear' else (setup['accessory'], setup['armHeight'],
                                                                     setup['armAngle'])
            rows.append((movement.get('name') or ident, setup, key))
        unknown = [row for row in rows if None in row[2]]
        listed = '; '.join('%s (%s)' % (name, describe_setup(setup) if rule == 'same' else setup['accessory'] or
                                        'gear unknown') for name, setup, _ in rows)
        if unknown:
            errors.append('blocks[%d]: %s %s no %s in the catalog, so %s must be alone in a block (block setup '
                          '"%s"); this block has: %s' % (
                              b, ', '.join(name for name, _, _ in unknown), 'has' if len(unknown) == 1 else 'have',
                              'arm position' if rule == 'same' else 'gear',
                              'it' if len(unknown) == 1 else 'each', rule, listed))
        elif len(set(key for _, _, key in rows)) > 1:
            errors.append('blocks[%d]: block setup "%s" means one %s per block, but this block mixes %s; split it '
                          'into blocks of one setup each' % (b, rule, what, listed))
    return errors


# ------------------------------------------------------------------------------------------------ storage
class SettingsStore(dailylift._JsonFile):
    """{profileKey: {"settings": {...}, "updatedAt": "<ISO>"}}, written atomically."""

    def get(self, profile):
        with self.lock:
            entry = self.load().get(profile)
        if not isinstance(entry, dict):
            return None, None
        stored = entry.get('settings') if isinstance(entry.get('settings'), dict) else None
        updated = entry.get('updatedAt') if isinstance(entry.get('updatedAt'), str) else None
        return stored, updated

    def put(self, profile, settings, updated_at):
        with self.lock:
            value = self.load()
            value[profile] = {'settings': normalize(settings), 'updatedAt': updated_at}
            self.save(value)
