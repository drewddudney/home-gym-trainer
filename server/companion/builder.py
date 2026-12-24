"""Builder request -> the workout the trainer reads, for a new Custom workout (pure; no I/O).

A client sends a compact request:
  {"title": "Upper body", "description": "optional",
   "blocks": [{"rounds": 3, "restSec": 30,
               "items": [{"movementId": "<movementId>", "reps": 10},            # or "seconds": 45 for a timed movement
                         {"movementId": "<movementId>", "reps": 12, "restSec": 0}]}]}

and this expands it into single sets: within a block the sets go round by
round (round 1 of every slot, then round 2, ...); after each movement comes a rest set (the reserved rest movement id,
prescribedDuration = rest seconds) unless its rest is 0; `setGroup` is the slot within the block (movements and rests
both count), `round` = `repetition` = the round, `repetitionTotal` = the block's rounds, and `blockStart` is true only
on the block's first set. No rest is added after the workout's very last movement. Every set keeps
weightPercentage 100 and no load-changing flag except the mode flags the request names (see FLAGS); the backend's own
starting-weight rule picks every load.

Mode flags (FLAGS) given as true are on in every round of the movement, as the phone's builder sends them. Two
item keys set a mode for one round only:
  "warmUpSet": true              round 1 of the movement is a warm-up set: warmUp on, weightPercentage 60; needs
                                 2+ rounds
  "lastSet": "burnout"|"dropSet" the movement's last round gets that mode; a burnout set has no spotter (eccentric and
                                 chains stay as given), a drop set has no other mode
Neither can be combined with warmUp, burnout or dropSet set for every round. The duration estimate counts a warm-up set like any other set.
"""
import re
import uuid

REST_MOVEMENT = '00000000-0000-0000-0000-000000000005'
MAX_SETS = 512
FLAGS = ('warmUp', 'eccentric', 'chains', 'burnout', 'spotter', 'dropSet')
LAST_SET_MODES = ('burnout', 'dropSet')          # values of an item's lastSet
WARM_UP_PERCENTAGE = 60                          # weightPercentage of a warmUpSet's first set
TOP_KEYS = {'title', 'description', 'blocks'}
BLOCK_KEYS = {'rounds', 'restSec', 'items'}
ITEM_KEYS = {'movementId', 'reps', 'seconds', 'restSec', 'warmUpSet', 'lastSet'} | set(FLAGS)
UUID_RE = re.compile(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}')
# Seconds the trainer spends per rep and per set change-over, for the tile's duration estimate only.
SECONDS_PER_REP = 4
SETUP_SECONDS = 20
# The slowest change-over a planned duration may assume (duration_range's upper end).
MAX_SETUP_SECONDS = 240


class BuilderError(ValueError):
    """The request cannot become a workout; the message is safe to show the user."""


def _int(value, low, high, what):
    if type(value) is not int or not low <= value <= high:
        raise BuilderError(f'{what} must be a whole number from {low} to {high}')
    return value


def _text(value, limit, what, required):
    if value is None and not required:
        return ''
    if not isinstance(value, str) or (required and not value.strip()) or len(value) > limit:
        raise BuilderError(f'{what} must be text up to {limit} characters')
    if any(ord(c) < 32 and c not in '\n\t' or ord(c) == 127 for c in value):
        raise BuilderError(f'{what} contains control characters')
    return value.strip()


def validate(request, catalog):
    """Check the request against the movement catalog ({id: movement}); returns a cleaned copy."""
    if not isinstance(request, dict) or set(request) - TOP_KEYS:
        raise BuilderError('Unknown fields in the workout')
    title = _text(request.get('title'), 200, 'Title', True)
    if any(ord(c) < 32 for c in title):
        raise BuilderError('Title must be one line')
    description = _text(request.get('description'), 2000, 'Description', False)
    blocks = request.get('blocks')
    if not isinstance(blocks, list) or not 1 <= len(blocks) <= 20:
        raise BuilderError('A workout needs 1 to 20 blocks')
    clean = []
    for b, block in enumerate(blocks, 1):
        if not isinstance(block, dict) or set(block) - BLOCK_KEYS:
            raise BuilderError(f'Block {b} has unknown fields')
        rounds = _int(block.get('rounds', 1), 1, 10, f'Block {b} rounds')
        rest = _int(block.get('restSec', 30), 0, 600, f'Block {b} rest')
        items = block.get('items')
        if not isinstance(items, list) or not 1 <= len(items) <= 12:
            raise BuilderError(f'Block {b} needs 1 to 12 movements')
        out = []
        for i, item in enumerate(items, 1):
            where = f'Block {b} movement {i}'
            if not isinstance(item, dict) or set(item) - ITEM_KEYS:
                raise BuilderError(f'{where} has unknown fields')
            ident = item.get('movementId')
            if not isinstance(ident, str) or not UUID_RE.fullmatch(ident) or ident == REST_MOVEMENT:
                raise BuilderError(f'{where} needs a movement')
            movement = catalog.get(ident)
            if movement is None:
                raise BuilderError(f'{where} is not in the movement catalog')
            reps, seconds = item.get('reps'), item.get('seconds')
            if (reps is None) == (seconds is None):
                raise BuilderError(f'{where} needs reps or seconds (one of them)')
            if reps is not None:
                _int(reps, 1, 100, f'{where} reps')
            else:
                _int(seconds, 5, 600, f'{where} seconds')
            flags = {}
            for flag in FLAGS:
                value = item.get(flag, False)
                if type(value) is not bool:
                    raise BuilderError(f'{where} {flag} must be true or false')
                flags[flag] = value
            warm, last = item.get('warmUpSet', False), item.get('lastSet')
            if type(warm) is not bool:
                raise BuilderError(f'{where} warmUpSet must be true or false')
            if last is not None and last not in LAST_SET_MODES:
                raise BuilderError(f'{where} lastSet must be "burnout", "dropSet" or null')
            every_round = [f for f in ('warmUp', 'burnout', 'dropSet') if flags[f]]
            if warm and rounds < 2:
                raise BuilderError(f'{where} warmUpSet needs at least 2 rounds (the warm-up, then a working set)')
            if (warm or last) and every_round:
                raise BuilderError(f'{where} {"warmUpSet" if warm else "lastSet"} cannot be combined with '
                                   f'{every_round[0]} on every round')
            out.append(dict(movementId=ident, reps=reps, seconds=seconds,
                            restSec=_int(item.get('restSec', rest), 0, 600, f'{where} rest'), **flags,
                            warmUpSet=warm, lastSet=last))
        clean.append({'rounds': rounds, 'items': out})
    return {'title': title, 'description': description, 'blocks': clean}


def expand(request, catalog, native_id, workout_id=None, chips=None):
    """Validated request -> WorkoutJson (no createdAt; the backend stamps it). Deterministic for a given workout_id.

    `chips` replaces the default [{'label': 'Custom'}] tile chip (a list of {label, icon?}); the type stays Custom."""
    request = validate(request, catalog)
    workout_id = workout_id or str(uuid.uuid4())
    root = uuid.UUID(workout_id)
    sets, duration = [], 0
    last_block = len(request['blocks'])
    for b, block in enumerate(request['blocks'], 1):
        rounds, items = block['rounds'], block['items']
        first = True
        for r in range(1, rounds + 1):
            slot = 0
            for i, item in enumerate(items):
                slot += 1
                sets.append(_set(root, workout_id, len(sets), b, slot, r, rounds, first, *_round_modes(item, r, rounds)))
                first = False
                duration += SETUP_SECONDS + (item['reps'] * SECONDS_PER_REP if item['reps'] else item['seconds'])
                is_last = b == last_block and r == rounds and i == len(items) - 1
                if item['restSec'] and not is_last:
                    slot += 1
                    sets.append(_set(root, workout_id, len(sets), b, slot, r, rounds, False,
                                     dict(movementId=REST_MOVEMENT, reps=None, seconds=item['restSec'],
                                          **{f: False for f in FLAGS})))
                    duration += item['restSec']
    if len(sets) > MAX_SETS:
        raise BuilderError(f'That is {len(sets)} sets; the trainer allows {MAX_SETS}')
    moves = [catalog[s['movementId']] for s in sets if s['movementId'] != REST_MOVEMENT]
    regions = {m.get('bodyRegionDisplay') for m in moves if m.get('bodyRegionDisplay')}
    muscles = []
    for m in moves:
        for group in m.get('muscleGroups') or []:
            if group not in muscles:
                muscles.append(group)
    accessories = []
    for m in moves:
        accessory = (m.get('onMachineInfo') or {}).get('accessory')
        if isinstance(accessory, str) and accessory and accessory not in accessories:
            accessories.append(accessory)
    return {
        'id': workout_id, 'title': request['title'], 'shortDescription': '', 'description': request['description'],
        'chips': [dict(c) for c in chips] if chips else [{'label': 'Custom'}], 'level': '', 'assetId': None, 'duration': int(round(duration / 60.0)) * 60,
        'tags': [], 'bodyRegions': muscles, 'groupIds': [], 'coachId': None, 'programId': None, 'programWeek': None,
        'programDay': None, 'workoutNumber': None,
        'targetArea': regions.pop() if len(regions) == 1 else 'FULL BODY',
        'type': 'Custom', 'userId': native_id, 'trainingTypeIds': [], 'sets': sets, 'goalIds': [],
        'publishedAt': None, 'isImported': False, 'live': False, 'programWorkoutId': None, 'recoveryWeight': False,
        'playbackType': 'MiniDemo', 'trainingEffectGoals': [], 'createdSource': 'WorkoutBuilder',
        'accessories': accessories, 'estimatedVolume': None,
    }


def _round_modes(item, rnd, rounds):
    """(the item with this round's mode flags, its weightPercentage): FLAGS as given, plus warmUpSet (round 1)
    and lastSet (the last round)."""
    if not item.get('warmUpSet') and not item.get('lastSet'):
        return item, 100
    flags, percentage = {f: item[f] for f in FLAGS}, 100
    if item['warmUpSet'] and rnd == 1:
        flags['warmUp'], percentage = True, WARM_UP_PERCENTAGE
    if item['lastSet'] and rnd == rounds:
        flags[item['lastSet']] = True
        flags['spotter'] = False                       # one of burnout, spotter, drop set per set
        if item['lastSet'] == 'dropSet':
            flags['eccentric'] = flags['chains'] = False
    return dict(item, **flags), percentage


def estimate_seconds(sets, setup=SETUP_SECONDS):
    """The duration estimate of expanded sets: `setup` plus 4 s per rep (or the set's seconds) per working set, plus
    every rest set. With the default setup this is exactly what expand() puts in `duration` before rounding."""
    total = 0
    for s in sets:
        if s.get('movementId') == REST_MOVEMENT:
            total += s.get('prescribedDuration') or 0
        else:
            reps = s.get('prescribedReps')
            total += setup + (reps * SECONDS_PER_REP if reps else (s.get('prescribedDuration') or 0))
    return total


def to_minute(seconds):
    """Seconds rounded to the minute, the way the builder rounds `duration`."""
    return int(round(seconds / 60.0)) * 60


def duration_range(sets):
    """(builder estimate, the same plan at MAX_SETUP_SECONDS per working set), both rounded to the minute. A
    planned duration (Daily Lift durationSec) must lie within this range widened by 60 s on both ends."""
    return to_minute(estimate_seconds(sets)), to_minute(estimate_seconds(sets, MAX_SETUP_SECONDS))


def _set(root, workout_id, index, block, slot, rnd, rounds, block_start, item, percentage=100):
    return {
        'id': str(uuid.uuid5(root, f'set:{index}')), 'workoutId': workout_id, 'movementId': item['movementId'],
        'prescribedReps': item['reps'], 'prescribedDuration': item['seconds'], 'blockStart': block_start,
        'sortOrder': index, 'repetition': rnd, 'repetitionTotal': rounds, 'blockNumber': block,
        'burnout': item['burnout'], 'spotter': item['spotter'], 'eccentric': item['eccentric'], 'chains': item['chains'],
        'flex': False, 'skipSetup': False, 'skipDemo': False, 'finalSet': False, 'practice': False,
        'calibration': False, 'progressive': False, 'weightPercentage': percentage, 'warmUp': item['warmUp'],
        'setGroup': slot, 'round': rnd, 'description': '', 'movementSide': 'Both', 'dropSet': item['dropSet'],
    }


def blocks_from_workout(workout, names=None):
    """WorkoutFull -> the compact block view the app shows (best effort, for any Custom workout).

    An item's six mode booleans are true when ANY of its sets has the flag, and two keys say where a mode sits: `warmUpSet`
    (only the movement's first set is a warm-up) and `lastSet` ("burnout"/"dropSet": only its last set has that
    mode). For sets without a setGroup only round 1 is read."""
    names = names or {}
    blocks = {}
    later = {}           # (block, setGroup) -> every working set of that slot (flags of all rounds)
    for s in sorted(workout.get('sets') or [], key=lambda s: (s.get('blockNumber') or 0, s.get('sortOrder') or 0)):
        number = s.get('blockNumber') or 1
        block = blocks.setdefault(number, {'number': number, 'rounds': s.get('repetitionTotal') or 1, 'items': {}})
        if s.get('movementId') != REST_MOVEMENT and s.get('setGroup'):
            later.setdefault((number, s['setGroup']), []).append(s)
        if s.get('round') not in (None, 1) and s.get('repetition') not in (None, 1):
            continue  # later rounds repeat round 1's slots
        movement = s.get('movementId')
        slot = s.get('setGroup') or len(block['items']) + 1
        if movement == REST_MOVEMENT:
            prev = max((k for k in block['items'] if k < slot), default=None)
            if prev is not None:
                block['items'][prev]['restSec'] = s.get('prescribedDuration') or 0
            continue
        block['items'][slot] = {'movementId': movement, 'name': names.get(movement), 'reps': s.get('prescribedReps'),
                                'seconds': s.get('prescribedDuration'), 'restSec': 0,
                                **{f: bool(s.get(f)) for f in FLAGS}, 'warmUpSet': False, 'lastSet': None}
    for (number, slot), group in later.items():
        item = blocks[number]['items'].get(slot)
        if item is None:
            continue
        group = sorted((s for s in group if s.get('movementId') == item['movementId']),
                       key=lambda s: (s.get('round') or s.get('repetition') or 0, s.get('sortOrder') or 0))
        if not group:
            continue
        item.update({f: any(bool(s.get(f)) for s in group) for f in FLAGS})
        if len(group) >= 2:
            item['warmUpSet'] = bool(group[0].get('warmUp')) and not any(s.get('warmUp') for s in group[1:])
            item['lastSet'] = next((f for f in LAST_SET_MODES
                                    if group[-1].get(f) and not any(s.get(f) for s in group[:-1])), None)
    return [{'number': b['number'], 'rounds': b['rounds'], 'items': [b['items'][k] for k in sorted(b['items'])]}
            for _, b in sorted(blocks.items())]
