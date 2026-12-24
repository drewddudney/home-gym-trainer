"""The movements, workouts and programs every household has, from the repository's ``starter`` folder.

``movements.json`` describes a movement in words. This module turns the words into the fields the server and the
trainer app read. docs/MOVEMENTS.md explains every choice, above all the ones that decide how weight behaves.
"""
import json
from pathlib import Path
import uuid

from .checks import REST

STARTER = Path(__file__).resolve().parents[2] / 'starter'
STAMP = '2000-01-01T00:00:00.000Z'
# The app opens these by number when somebody lifts without choosing a movement.
OPEN_MOVES = {'00000000-0000-0000-0000-000000000002': ('Any Move with Handles', 'Handles'),
              '00000000-0000-0000-0000-000000000003': ('Any Move with the Bar', 'StraightBar'),
              '00000000-0000-0000-0000-000000000004': ('Any Move with the Rope', 'Rope'),
              '00000000-0000-0000-0000-000000000006': ('Any Move with Ankle Straps', 'AnkleStraps')}
REGIONS = {'upper': ('UpperBody', 'UPPER BODY'), 'lower': ('LowerBody', 'LOWER BODY'), 'core': ('Core', 'CORE')}
SUPPORT = {'lying': 'Supine', 'prone': 'Prone', 'seated': 'Seated', 'split': 'StaggerStance', 'hinge': 'BentOver',
           'kneeling': 'TallKneeling', 'one-leg': 'OneLegStanding', 'side': 'SideLaying', 'all-fours': 'Quadruped'}
# Where the arms belong. The trainer's own detents: height 1 (floor) to 9 (top), angle 2 (down) to 6 (up).
HEIGHT = {'low': ('Low', 1), 'mid': ('Middle', 5), 'high': ('High', 9)}
ANGLE = {'down': ('Low', 2), 'flat': ('Middle', 4), 'up': ('High', 6)}
# These begin with long cables: the first way of a repetition goes back toward the trainer.
FAR_START = frozenset(('lying-fly', 'lying-extension', 'goblet-squat', 'front-squat', 'split-squat', 'side-lunge',
                       'hinge', 'single-leg-hinge'))
_PROGRAMS = uuid.UUID('b0c6a1de-52a7-4c0e-9d3f-6e1b7f2a9c84')
WARM_UP = 'ActiveRecovery'          # the family word for stretches, which are never offered in place of an exercise


def _machine(ident, accessory, *, height=None, arm=None, together=True, far=False, to_failure=False):
    """Weight behaviour. Whatever adds weight on top of the dial is off; docs/MOVEMENTS.md has the reasons."""
    place, turn = HEIGHT.get(height, (None, 0)), ANGLE.get(arm, (None, 0))
    return {'id': str(uuid.uuid5(uuid.UUID(ident), 'machine')), 'accessory': accessory, 'resistanceType': 'Standard',
            'trainerArmsPulledAtSameTime': together, 'repStartsOnMin': not far,
            'cartHeight': place[0], 'cartHeightPosition': place[1], 'armAngle': turn[0], 'armAnglePosition': turn[1],
            'armRotationPositions': [], 'autoWeightOffDisabled': False, 'spotterDisabled': False,
            'burnoutDisabled': not to_failure, 'dropSetsDisabled': not to_failure,
            'eccentricDisabled': True, 'chainsDisabled': True, 'smartFlexDisabled': True, 'romWeightMode': 0,
            'isometricDisabled': True, 'isokineticDisabled': True}


def _row(ident, name, order, **fields):
    row = {'id': ident, 'createdAt': STAMP, 'updatedAt': STAMP, 'name': name, 'shortName': name, 'descriptionHow': '',
           'descriptionWhy': '', 'muscleGroups': [], 'onMachine': False, 'onMachineInfo': None, 'countReps': True,
           'isTwoSided': False, 'isBilateral': True, 'isAlternating': False, 'inFreeLift': False, 'skillLevel': 1,
           'family': None, 'familyDisplay': None, 'bodyRegion': None, 'bodyRegionDisplay': None, 'pushPull': None,
           'baseOfSupport': 'BasePosition', 'offMachineAccessories': [], 'secondsPerRep': 4, 'sortOrder': order,
           'imageAssetId': None, 'publishState': 'published', 'customMovement': False, 'isGeneric': False,
           'hiddenInMovePicker': False, 'compatibilityStatus': {'status': 'supported', 'lockedReason': None}}
    row.update(fields)
    row['hideReps'] = not row['countReps']
    return row


def _movement(source, order):
    strongest = max(source['muscles'].values())
    main = sorted((name for name, much in source['muscles'].items() if much > 1 or strongest == 1),
                  key=lambda name: -source['muscles'][name])
    region, shown = REGIONS[source['region']]
    machine, sides, counts = source['sides'] != 'none', source['sides'], source['seconds'] is None
    family, title = (WARM_UP, 'Warm-Up') if strongest == 1 else (main[0], main[0])
    return _row(
        source['id'], source['name'], order, descriptionHow=source['how'], muscleGroups=main, onMachine=machine,
        onMachineInfo=_machine(source['id'], source['accessory'], height=source['height'], arm=source['arm'],
                               together=sides == 'both', far=source['figure'] in FAR_START,
                               to_failure=source['level'] == 1) if machine else None,
        countReps=counts, isTwoSided=sides == 'one', isBilateral=sides != 'one', isAlternating=sides == 'alt',
        inFreeLift=machine, skillLevel=source['level'], family=family, familyDisplay=title, bodyRegion=region,
        bodyRegionDisplay=shown, pushPull=source['direction'].title(),
        baseOfSupport=SUPPORT.get(source['stance'], 'BasePosition'),
        offMachineAccessories=[source['needs']] if source['needs'] else [])


def _read(name):
    return json.loads((STARTER / name).read_bytes())


def movements():
    """The rows of /v6/api/movements."""
    rows = [_movement(source, order) for order, source in enumerate(_read('movements.json')['movements'], 1)]
    rows += [_row(ident, name, 1000 + order, onMachine=True, inFreeLift=True, isGeneric=True,
                  onMachineInfo=_machine(ident, accessory))
             for order, (ident, (name, accessory)) in enumerate(OPEN_MOVES.items())]
    rows.append(_row(REST, 'Rest', 1100, countReps=False, family='Rest', familyDisplay='Rest', isGeneric=True,
                     hiddenInMovePicker=True))
    return rows


def muscle_words():
    """{movement id: {muscle: 3 main, 2 helps, 1 a little}}, for estimates of what a workout trained."""
    return {row['id']: dict(row['muscles']) for row in _read('movements.json')['movements']}


def workouts(uid, catalog):
    """(key, workout) for each starter workout, written for one person."""
    for source in _read('workouts.json')['workouts']:
        yield source['key'], _workout(source, catalog, uid, str(uuid.uuid5(uuid.UUID(uid), 'starter-workout:' + source['key'])))


def _workout(source, catalog, uid, ident, rounds=0, reps=0):
    """`rounds` and `reps` are added to what the source says. Something held for a time stays as long as it is."""
    from companion import builder
    idents = {row['key']: row['id'] for row in _read('movements.json')['movements']}
    item = lambda row: {**{key: row[key] + reps if key == 'reps' else row[key] for key in row if key != 'movement'},
                        'movementId': idents[row['movement']]}
    blocks = [dict(block, rounds=max(1, block['rounds'] + rounds), items=[item(row) for row in block['items']])
              for block in source['blocks']]
    return builder.expand(dict(title=source['title'], description=source['description'], blocks=blocks), catalog, uid, ident)


def programs(catalog):
    """(program, its workouts) for each program. They belong to nobody and have the same ids for everybody: that way two
    people in one program can lift its next workout together, and both move on."""
    sources = {row['key']: row for row in _read('workouts.json')['workouts']}
    for source in _read('programs.json')['programs']:
        ident = lambda *place: str(uuid.uuid5(_PROGRAMS, '/'.join(map(str, (source['key'], *place)))))
        days, bodies = [], []
        for week, more in enumerate(source['weeks'], 1):
            for day, key in enumerate(source['days'], 1):
                body = dict(_workout(sources[key], catalog, None, ident(week, day, 'workout'), **more), type='Linear', chips=[])
                bodies.append(body)
                days.append({'id': ident(week, day), 'programId': ident(), 'workoutId': body['id'], 'workoutTitle': body['title'],
                             'workoutNumber': len(bodies), 'programWeek': week, 'programDay': day, 'duration': body['duration']})
        areas = {body['targetArea'] for body in bodies}      # together, the way builder.expand says it of one workout
        yield {'id': ident(), 'name': source['title'], 'description': source['description'], 'level': source['level'],
               'assetId': None, 'targetArea': areas.pop() if len(areas) == 1 else 'FULL BODY',
               'coachId': None, 'weeks': len(source['weeks']), 'workoutsPerWeek': len(source['days']),
               'goalIds': [], 'accessories': list(dict.fromkeys(name for body in bodies for name in body['accessories'])),
               'programWorkouts': days,
               'workouts': [{'programWorkoutId': day['id'], 'title': body['title'], 'targetArea': body['targetArea']}
                            for day, body in zip(days, bodies)]}, bodies
