"""The form of a workout and its sets, as the app and the phones write them."""
from .checks import FREE_LIFTS, NotHere, WrongPerson, need, valid_id

MOST_SETS = 512
_TEXTS = ('title', 'shortDescription', 'description', 'level', 'assetId', 'coachId', 'targetArea', 'userId', 'type',
          'publishState', 'style', 'playbackType', 'publishedAt', 'createdSource')
_LISTS = ('tags', 'bodyRegions', 'groupIds', 'trainingTypeIds', 'goalIds', 'supportedDevices', 'trainingEffectGoals',
          'accessories', 'chips')
_PROGRAM = ('programId', 'programWorkoutId', 'programWeek', 'programDay', 'workoutNumber')      # never in an own workout
_REST = ('id', 'duration', 'sets', 'isImported', 'live', 'recoveryWeight', 'estimatedVolume', 'createdAt')
_SET_TEXTS = ('originalMovementId', 'modelId', 'description', 'movementSide', 'progressiveType', 'autoReplacementReason',
              'focus')
_SET_FLAGS = ('blockStart', 'burnout', 'spotter', 'eccentric', 'chains', 'flex', 'skipSetup', 'skipDemo', 'finalSet',
              'practice', 'calibration', 'progressive', 'warmUp', 'dropSet')
_SET_NUMBERS = ('prescribedReps', 'prescribedDuration', 'prescribedResistanceLevel', 'sortOrder', 'repetition',
                'repetitionTotal', 'blockNumber', 'setGroup', 'round', 'weightPercentage')

_FIELDS = {*_TEXTS, *_LISTS, *_PROGRAM, *_REST}
_SET_FIELDS = {'id', 'workoutId', 'movementId', *_SET_TEXTS, *_SET_FLAGS, *_SET_NUMBERS}


def _optional(row, keys, kind, what):
    for key in keys:
        value = row.get(key)
        need(value is None or type(value) is kind and (kind is not str or len(value) <= 8000), '%s of the %s' % (key, what))


def _check_set(row, ident, known):
    need(isinstance(row, dict) and not set(row) - _SET_FIELDS, 'A set has unknown fields')
    valid_id(row.get('id'))
    valid_id(row.get('movementId'))
    need(row.get('workoutId') == ident, 'A set belongs to another workout')
    _optional(row, _SET_TEXTS, str, 'set')
    _optional(row, _SET_FLAGS, bool, 'set')
    _optional(row, _SET_NUMBERS, int, 'set')
    need(all(0 <= (row.get(key) or 0) <= 100000 for key in _SET_NUMBERS), 'A number of a set is out of range')
    if not known(row['movementId']):
        raise NotHere('A movement of this workout is not in the list')


def check_workout(body, *, ident, uid, known):
    """An own workout. `known(id)` says whether the household has a movement."""
    need(isinstance(body, dict) and not set(body) - _FIELDS, 'The workout has unknown fields')
    need(valid_id(body.get('id')) == ident and ident not in FREE_LIFTS, 'The id of the workout differs')
    if body.get('userId') != uid:
        raise WrongPerson()
    need(body.get('type') == 'Custom', 'Only own workouts can be changed')
    _optional(body, _TEXTS, str, 'workout')
    _optional(body, _LISTS, list, 'workout')
    title = body.get('title')
    need(title and title.strip() and len(title) <= 200 and title.isprintable(), 'A workout needs a title of one line')
    need(type(body.get('duration')) is int and 0 <= body['duration'] <= 604800, 'Duration of the workout')
    need(all(body.get(key) is None for key in _PROGRAM) and not body.get('live'), 'An own workout is not part of a program')
    sets = body.get('sets')
    need(isinstance(sets, list) and 1 <= len(sets) <= MOST_SETS, 'A workout has 1 to %d sets' % MOST_SETS)
    for row in sets:
        _check_set(row, ident, known)
    need(len({row['id'] for row in sets}) == len(sets), 'Two sets have the same id')
    return body


def tile(body, done=None):
    """The card of a workout. `done` is when it was last finished."""
    return {'type': 'CUSTOM_WORKOUT' if body.get('type') == 'Custom' else 'WORKOUT', 'workoutId': body['id'],
            'title': body['title'], 'description': body.get('description') or '', 'assetId': body.get('assetId'),
            'chips': body.get('chips') or [{'label': 'Custom'}], 'completed': done is not None, 'coachId': None,
            'duration': body.get('duration') or 0, 'targetArea': body.get('targetArea'), 'level': body.get('level') or '',
            'isActiveRecovery': False, 'lastCompletedAt': done, 'filterItemIds': []}


def free_lift(ident):
    return {'id': ident, 'title': 'Free Lift', 'shortDescription': '', 'description': '', 'type': 'Custom', 'userId': None,
            'level': '', 'targetArea': None, 'assetId': None, 'duration': 0, 'tags': [], 'groupIds': [],
            'trainingTypeIds': [], 'chips': [], 'accessories': [], 'playbackType': 'MiniDemo', 'recoveryWeight': False,
            'sets': []}

