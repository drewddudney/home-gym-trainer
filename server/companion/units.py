"""Normalised units for recorded sets: the one place that decides what a set's numbers mean. Pure; no I/O.

A set's `weight` is the load on one motor: per handle, strap or rope, per side for a one-sided move, and for a straight
bar one of the two motors that pull on it. Normalised fields, all pounds:

  perMotorLb   the load on one motor
  displayedLb  what the trainer displays: per motor x 2 for a straight bar, per motor x 1 for everything else
  volumeLb     the volume as the trainer recorded it (every motor in use); never recomputed from weight x reps
  weightBasis  what the row's own `weight` is: "per-motor", "off-machine" or "unknown"
  repsPerSide  for one-sided ("two-sided") moves only: the reps of each side in recorded order, else null
"""

HOME = 'home'                       # the `source` of every workout: recorded by this household's server
BAR = 'StraightBar'


def number(value):
    """A JSON number (never a bool), else None."""
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def _round(value):
    return None if value is None else round(float(value), 2)


def accessory(movement):
    info = (movement or {}).get('onMachineInfo')
    value = info.get('accessory') if isinstance(info, dict) else None
    return value if isinstance(value, str) and value else None


def weight_basis(movement):
    """What a recorded set's `weight` means for this movement."""
    if not isinstance(movement, dict):
        return 'unknown'
    if not movement.get('onMachine'):
        return 'off-machine'
    return 'per-motor' if accessory(movement) else 'unknown'


def set_units(item, movement, recorded=None):
    """Normalised units of one summary set row.

    item      the set as the backend's workout summary has it (`weight`, `repCount` ...)
    movement  the catalog movement (or None when the catalog does not have it)
    recorded  what the raw recording says: {'volume': float or None, 'sideReps': [int, ...]}, or None
    """
    weight = number((item if isinstance(item, dict) else {}).get('weight'))
    recorded = recorded if isinstance(recorded, dict) else {}
    basis = weight_basis(movement)
    per_motor = weight if basis == 'per-motor' else None
    displayed = per_motor * 2 if per_motor is not None and accessory(movement) == BAR else per_motor
    return {'perMotorLb': _round(per_motor), 'displayedLb': _round(displayed),
            'volumeLb': _round(number(recorded.get('volume'))), 'weightBasis': basis,
            'repsPerSide': reps_per_side(movement, recorded)}


def reps_per_side(movement, recorded):
    """[reps of side 1, reps of side 2] for a one-sided move when the record says it, else None (never a guess)."""
    reps = recorded.get('sideReps')
    if not isinstance(movement, dict) or not movement.get('isTwoSided') or not isinstance(reps, list) or not reps \
            or any(number(r) is None for r in reps):
        return None
    return [int(r) for r in reps]


def group_units(group, movement, units):
    """Movement-level units: the top working-set values (warm-ups only when nothing else has a weight) and the
    recorded movement volume. `units` are the set_units of the group's sets, in order."""
    sets = [s for s in (group or {}).get('sets') or []]
    pairs = [(s if isinstance(s, dict) else {}, u) for s, u in zip(sets, units)]
    working = [u for s, u in pairs if not s.get('warmUp')]

    def top(key):
        values = [u[key] for u in working if u[key]] or [u[key] for _, u in pairs if u[key]]
        return max(values) if values else None
    return {'weightBasis': weight_basis(movement), 'accessory': accessory(movement),
            'twoSided': bool((movement or {}).get('isTwoSided')),
            'topPerMotorLb': top('perMotorLb'), 'topDisplayedLb': top('displayedLb'),
            'volumeLb': _round(number((group or {}).get('totalVolume')))}


def recorded_sets(readback):
    """The raw recording of an activity -> {setActivityId: (volume, repCount, sideNumber)}."""
    out = {}
    for activity in (readback or {}).get('workoutSetActivity') or []:
        if isinstance(activity, dict) and isinstance(activity.get('id'), str):
            out[activity['id']] = (number(activity.get('volume')), number(activity.get('repCount')),
                                   number(activity.get('sideNumber')) or 0)
    return out


def recorded_for(item, recorded):
    """What the raw recording says about one summary set (its `associatedSetActivityIds`), or None."""
    ids = (item or {}).get('associatedSetActivityIds')
    if not isinstance(ids, list) or not ids or recorded is None:
        return None
    rows = [recorded.get(i) for i in ids]
    if any(r is None for r in rows):
        return None
    rows.sort(key=lambda r: r[2])
    volumes = [r[0] for r in rows]
    return {'volume': sum(volumes) if all(v is not None for v in volumes) else None,
            'sideReps': [r[1] for r in rows]}
