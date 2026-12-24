"""Builder requests the way the phone's builder sends them (only every-round mode flags), with a synthetic
catalog. test_builder.py checks that they keep giving the same workout (pinned sha256 of the JSON)."""
import uuid

from fake_backend import tid

NATIVE = tid('native-builder')
SQUAT, RAISE, PRESS, PLANK = tid('mv-squat'), tid('mv-raise'), tid('mv-press'), tid('mv-plank')
CATALOG = {
    SQUAT: {'id': SQUAT, 'name': 'Test Squat', 'muscleGroups': ['Glutes', 'Quads'], 'bodyRegionDisplay': 'LOWER BODY',
            'onMachineInfo': {'accessory': 'Handles'}},
    RAISE: {'id': RAISE, 'name': 'Test Raise', 'muscleGroups': ['Calves'], 'bodyRegionDisplay': 'LOWER BODY',
            'onMachineInfo': {'accessory': 'AnkleStraps'}},
    PRESS: {'id': PRESS, 'name': 'Test Press', 'muscleGroups': ['Chest', 'Triceps'], 'bodyRegionDisplay': 'UPPER BODY',
            'onMachineInfo': {'accessory': 'StraightBar'}},
    PLANK: {'id': PLANK, 'name': 'Test Plank', 'muscleGroups': ['Abs'], 'bodyRegionDisplay': 'CORE',
            'onMachineInfo': {'accessory': 'Handles'}},
}
NAMES = {k: v['name'] for k, v in CATALOG.items()}
WID = str(uuid.UUID(int=0x1234))

PHONE_REQUESTS = {
    'legs': ({'title': 'Leg Day', 'blocks': [{'rounds': 3, 'restSec': 30, 'items': [
        {'movementId': SQUAT, 'reps': 9, 'warmUp': True}, {'movementId': RAISE, 'reps': 14, 'eccentric': True}]}]},
             {'workout_id': WID}),
    'mixed': ({'title': 'Mixed', 'description': 'Two blocks.\nTimed finish.', 'blocks': [
        {'rounds': 4, 'restSec': 45, 'items': [
            {'movementId': PRESS, 'reps': 6, 'spotter': True, 'chains': True},
            {'movementId': SQUAT, 'reps': 10, 'restSec': 0, 'burnout': True},
            {'movementId': RAISE, 'reps': 15, 'dropSet': True, 'eccentric': True}]},
        {'rounds': 1, 'restSec': 0, 'items': [
            {'movementId': PLANK, 'seconds': 40},
            {'movementId': PRESS, 'reps': 12, 'warmUp': True, 'eccentric': True, 'chains': True, 'burnout': True,
             'spotter': True, 'dropSet': True}]}]},
              {'workout_id': str(uuid.UUID(int=0x5678)), 'chips': [{'label': 'Daily Lift'}]}),
    'plain': ({'title': 'Plain', 'blocks': [{'rounds': 2, 'items': [{'movementId': PRESS, 'reps': 8}]},
                                            {'items': [{'movementId': SQUAT, 'reps': 5, 'restSec': 90}]}]},
              {'workout_id': str(uuid.UUID(int=0x9abc))}),
}
