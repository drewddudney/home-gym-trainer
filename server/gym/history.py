"""Everything a person has finished, as one list.

The list is kept in memory in short form, one entry per workout, and read again when a file has changed. Whole workouts
are read from the files page by page.
"""
from collections import defaultdict
import datetime as dt
import threading

from .checks import FREE_LIFTS, Damaged, Missing, number, pages, stamp, when
from .summary import RECORD_MODES

WEEK = dt.timedelta(days=7)


def amount(row, key):
    value = row.get(key)
    return value if number(value) and value > 0 else 0


def _better(held, value, at, **more):
    return dict(date=at, value=value, **more) if value > 0 and (held is None or value > held['value']) else held


class Entry:
    """One finished workout in short."""
    __slots__ = ('id', 'at', 'top', 'moves', 'lifts')

    def __init__(self, row, lifts):
        self.id, self.at, self.lifts = row['id'], when(row['UTCTimestamp']), lifts
        self.top = {key: row.get(key) for key in (
            'workoutId', 'name', 'duration', 'timeUnderTension', 'totalReps', 'totalVolume', 'totalWork', 'targetArea',
            'workoutType')}
        self.moves = {}
        for group in row['movementSets']:
            self._add(group)

    def _add(self, group):
        lines = group['sets']
        move = self.moves.setdefault(group['movementId'], {
            'name': group['movementName'], 'sets': 0, 'reps': 0, 'seconds': 0, 'top': None, 'last': '', 'max': None,
            'newest': None, 'power': None, 'blocks': {}, 'machine': not group.get('offMachine')})
        move['reps'] += amount(group, 'reps') or sum(amount(line, 'repCount') for line in lines)
        block = move['blocks'].setdefault(group.get('blockNumber'), [0, ''])
        block[0] += amount(group, 'totalVolume')
        for line in lines:
            at = line['endTime']
            move['sets'] += len(line['associatedSetActivityIds'])
            move['seconds'] += amount(line, 'duration')
            move['last'], block[1] = max(move['last'], at), max(block[1], at)
            if move['machine'] and not line.get('warmUp') and amount(line, 'weight'):
                move['top'] = max(move['top'] or 0, line['weight'])
            if line.get('weightControlMode') in RECORD_MODES:
                most = amount(line, 'oneRepMax')
                move['max'] = _better(move['max'], most, at)
                if most and (move['newest'] is None or at > move['newest'][0]):
                    move['newest'] = at, most
                move['power'] = _better(move['power'], amount(line, 'maxConPower'), at,
                                        velocity=amount(line, 'velAtMaxConPower'), weight=amount(line, 'weightAtMaxConPower'))


class Past:
    """All entries of one person, the newest first."""

    def __init__(self, entries):
        self.entries = sorted(entries, key=lambda entry: (entry.at, entry.id), reverse=True)
        self.by_id = {entry.id: entry for entry in self.entries}
        self.by_movement = defaultdict(list)
        for entry in self.entries:
            for ident in entry.moves:
                self.by_movement[ident].append(entry)

    def lifts(self, movement):
        """For the starting weights: the sets of a movement, a list per workout, the newest first."""
        found = ([row for row in entry.lifts if row['movement'] == movement] for entry in self.entries if entry.lifts)
        return [rows for rows in found if rows]

    def last_done(self):
        """{workout id: when it was last finished}"""
        done = {}
        for entry in reversed(self.entries):
            done[entry.top['workoutId']] = stamp(entry.at)
        return done

    def movement(self, ident):
        """The records of one movement."""
        found = {'movementId': ident, 'lastPerformedDate': None, 'totalSets': 0, 'maxOneRepMax': None,
                 'maxConcentricPower': None, 'maxBlockVolume': None}
        newest = None
        for entry in reversed(self.by_movement.get(ident, ())):
            move = entry.moves[ident]
            found['totalSets'] += move['sets']
            found['lastPerformedDate'] = max(found['lastPerformedDate'] or '', move['last'])
            for key, record in (('maxOneRepMax', move['max']), ('maxConcentricPower', move['power'])):
                if record and (found[key] is None or record['value'] > found[key]['value']):
                    found[key] = record
            for volume, at in move['blocks'].values():
                found['maxBlockVolume'] = _better(found['maxBlockVolume'], volume, at)
            if move['newest'] and (newest is None or move['newest'] > newest):
                newest = move['newest']
        return dict(found, latest1RM=newest[1]) if newest else found

    # ------------------------------------------------------------ totals and weeks
    def weeks(self, zone):
        """{the Monday a week begins with: its entries}"""
        weeks = defaultdict(list)
        for entry in self.entries:
            day = entry.at.astimezone(zone).date()
            weeks[day - dt.timedelta(days=day.weekday())].append(entry)
        return weeks

    def statistics(self, zone, programs=0):
        rows, weeks = [entry.top for entry in self.entries], self.weeks(zone)
        count, total = len(rows), lambda key: sum(amount(row, key) for row in rows)
        most = lambda key: round(max((amount(row, key) for row in rows), default=0))
        span = max(1, int((self.entries[0].at - self.entries[-1].at) / WEEK)) if rows else 1
        moves = sorted(ident for ident in self.by_movement if not ident.startswith('00000000-0000-0000-0000-'))
        free = sum(row['workoutId'] in FREE_LIFTS for row in rows)
        return {
            'volume': {'total': round(total('totalVolume')), 'maxVolumeInWorkout': most('totalVolume'),
                       'maxVolumeInAWeek': round(max((sum(amount(entry.top, 'totalVolume') for entry in week)
                                                      for week in weeks.values()), default=0)),
                       'avgVolumePerWorkout': round(total('totalVolume') / max(count, 1)),
                       'avgVolumePerWeek': round(total('totalVolume') / span)},
            'workouts': {'total': count, 'maxWorkoutDuration': most('duration'),
                         'avgWorkoutDuration': round(total('duration') / max(count, 1)), 'totalDuration': total('duration'),
                         'totalTimeUnderTension': total('timeUnderTension'),
                         'maxWorkoutsPerWeek': max(map(len, weeks.values()), default=0),
                         'avgWorkoutsPerWeek': round(count / span, 1), 'totalFreeliftWorkouts': free,
                         'totalCustomWorkouts': sum(row['workoutType'] == 'Custom' for row in rows) - free},
            'movements': {'total': len(moves), 'movementIds': moves}, 'programs': {'total': programs}}

    def streak(self, uid, zone, now):
        """Weeks in a row with a workout. This week counts as soon as it has one, and is no gap before that."""
        weeks = sorted(self.weeks(zone))
        runs = []
        for week in weeks:
            if runs and week - runs[-1][-1] == WEEK:
                runs[-1].append(week)
            else:
                runs.append([week])
        today = now.astimezone(zone).date()
        going = bool(runs) and runs[-1][-1] >= today - dt.timedelta(days=today.weekday()) - WEEK
        best, midnight = max(runs, key=len, default=[]), lambda day: day.isoformat() + 'T00:00:00Z'
        return {'userId': uid, 'currentStreak': len(runs[-1]) if going else 0,
                'currentStreakStartDate': midnight(runs[-1][0]) if going else None,
                'lastUpdatedWeek': midnight(weeks[-1]) if weeks else None, 'maxStreak': len(best),
                'maxStreakStartDate': midnight(best[0]) if best else None,
                'updatedByActivityId': self.entries[0].id if self.entries else None}


class History:
    def __init__(self, recordings):
        self.recordings, self._kept, self._lock = recordings, {}, threading.Lock()

    def past(self, uid):
        key = self.recordings.stamp(uid)
        held = self._kept.get(uid)
        if held and held[0] == key:
            return held[1]
        with self._lock:                 # reading it once is enough when four requests come together
            held = self._kept.get(uid)
            if held and held[0] == key:
                return held[1]
            past = Past([Entry(row, lifts) for row, lifts in self.recordings.summaries(uid)])
            self._kept[uid] = key, past
        return past

    def _whole(self, uid, entry):
        found = self.recordings.summary(uid, entry.id)
        if found is None:
            raise Damaged('A finished workout is missing')
        return found

    def page(self, uid, headers):
        """A page of the history list, without the single heart rates."""
        entries = self.past(uid).entries
        limit, offset = pages(headers)
        rows = [{key: value for key, value in self._whole(uid, entry).items() if key != 'workoutHeartRate'}
                for entry in entries[offset:offset + limit]]
        return rows, {'pg-total': str(len(entries)), 'pg-limit': str(limit), 'pg-offset': str(offset)}

    def one(self, uid, ident):
        entry = self.past(uid).by_id.get(ident)
        if entry is None:
            raise Missing('No such workout')
        return self._whole(uid, entry)

    def heart(self, uid, ident):
        found = self.one(uid, ident).get('workoutHeartRate')
        if not found:
            raise Missing('No heart rate in this workout')
        return found

    def of_movement(self, uid, ident, headers):
        """A page of the workouts with one movement: only what was done with it."""
        entries = self.past(uid).by_movement.get(ident, [])
        limit, offset = pages(headers)
        rows = [{'movementSets': [group for group in self._whole(uid, entry)['movementSets'] if group['movementId'] == ident]}
                for entry in entries[offset:offset + limit]]
        return rows, {'pg-total': str(len(entries)), 'pg-limit': str(limit), 'pg-offset': str(offset)}

