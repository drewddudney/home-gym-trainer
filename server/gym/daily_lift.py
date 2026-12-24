"""One workout a day that somebody planned for a person: on a phone, or a program that writes plans.

Such a plan comes from outside, so it has to keep to narrow limits. It never says a weight: that is the starting rule's
job (weights.py).
"""
import datetime as dt
import json
import re

from . import wire
from .checks import (REST, UUID, BadRequest, Conflict, Missing, NotAllowed, dump, line, need, now, number, stamp, valid_id,
                     when)

BACK, AHEAD = 1, 14                  # days that can be planned
LONGEST_LIST = 400
OPEN_FOR = dt.timedelta(hours=12)    # a workout nobody ended is not going on for ever
RULES = 'daily-lift-1'
MODES = {'eccentric': 'eccentricDisabled', 'chains': 'chainsDisabled', 'burnout': 'burnoutDisabled',
         'spotter': 'spotterDisabled', 'dropSet': 'dropSetsDisabled'}
NEVER = ('flex', 'calibration', 'progressive', 'practice', 'finalSet')
WARM_UP = 60                         # percent of the weight
SETUP, SLOW_SETUP, PER_REP, SLACK = 20, 240, 4, 60       # seconds
_LINK = re.compile(r'(?i)[a-z][a-z0-9+.-]*://|www\.')


class NotSafe(BadRequest):
    """A plan outside the limits, with everything that is wrong with it."""

    def __init__(self, problems):
        super().__init__('The workout does not keep to the rules of a daily lift')
        self.problems = problems[:20]


def _set_problems(row, movement, new):
    """What is wrong with one set that is not a rest."""
    if movement is None:
        yield 'the movement is not in the list'
        return
    warm, percent = bool(row.get('warmUp')), row.get('weightPercentage', 100)
    if percent != (WARM_UP if warm else 100):
        yield 'weightPercentage must be %d' % (WARM_UP if warm else 100)
    if warm and (row.get('repetition') != 1 or row.get('burnout') or row.get('dropSet')):
        yield 'a warm-up is a plain first round'
    if sum(bool(row.get(flag)) for flag in ('burnout', 'spotter', 'dropSet')) > 1:
        yield 'only one of burnout, spotter and dropSet'
    machine = movement.get('onMachineInfo') if movement.get('onMachine') else None
    for flag, off in MODES.items():
        if row.get(flag) and (not machine or machine.get('resistanceType') != 'Standard' or machine.get(off) is not False):
            yield 'this movement does not allow ' + flag
    if any(row.get(flag) for flag in NEVER):
        yield 'a mode that plans cannot use'
    if any(row.get(key) is not None for key in ('prescribedResistanceLevel', 'progressiveType')) or (
            new and any(row.get(key) for key in ('originalMovementId', 'modelId', 'autoReplacementReason', 'description',
                                                 'focus'))):
        yield 'a field that plans cannot use'
    reps, seconds, side = row.get('prescribedReps'), row.get('prescribedDuration'), row.get('movementSide') or 'Both'
    if (reps is None) == (seconds is None):
        yield 'repetitions or seconds, one of them'
    elif not (1 <= reps <= 30 if reps is not None else 10 <= seconds <= 120):
        yield '1-30 repetitions or 10-120 seconds'
    if side != 'Both' and (new or side not in ('Left', 'Right') or not movement.get('isTwoSided')):
        yield 'the side must be Both'


def problems(body, movement, new=True):
    """Everything that keeps a workout from being a daily lift. `new` = made for this day, not an own workout."""
    found, blocks, working, quick, slow = [], {}, 0, 0, 0
    if new:
        if len(body['title']) > 60 or any(len(body.get(key) or '') > 300 or _LINK.search(body.get(key) or '')
                                          for key in ('description', 'shortDescription')):
            found.append('a title of at most 60 and a description of at most 300 characters without links')
    if body.get('tags') or body.get('estimatedVolume') is not None or body.get('recoveryWeight'):
        found.append('tags, estimatedVolume and recoveryWeight must be empty')
    for place, row in enumerate(body['sets'], 1):
        rounds, block = row.get('repetitionTotal') or 0, row.get('blockNumber') or 0
        if block < 1 or not 1 <= rounds <= 5 or blocks.setdefault(block, rounds) != rounds or any(
                not 1 <= (row.get(key) or 0) <= rounds for key in ('round', 'repetition')):
            found.append('set %d: 1-5 rounds, the same for the whole block' % place)
        seconds = row.get('prescribedDuration') or 0
        if row['movementId'] == REST:
            if row.get('prescribedReps') is not None or seconds > 180 or any(row.get(flag) for flag in (
                    *MODES, *NEVER, 'warmUp')):
                found.append('set %d: a rest has 0-180 seconds and nothing else' % place)
            quick, slow = quick + seconds, slow + seconds
            continue
        working += 1
        work = (row.get('prescribedReps') or 0) * PER_REP or seconds
        quick, slow = quick + SETUP + work, slow + SLOW_SETUP + work
        found += ['set %d: %s' % (place, what) for what in _set_problems(row, movement(row['movementId']), new)]
    if not 1 <= working <= 60 or not 1 <= len(blocks) <= 8:
        found.append('1-8 blocks and 1-60 working sets')
    if new and not round(quick / 60) * 60 - SLACK <= body['duration'] <= round(slow / 60) * 60 + SLACK:
        found.append('duration must be between %d and %d seconds' % (round(quick / 60) * 60, round(slow / 60) * 60))
    return found


def _source(value):
    """Notes about where the plan came from: a few short values."""
    value = {} if value is None else value
    need(isinstance(value, dict) and len(value) <= 16 and len(dump(value)) <= 4096, 'Too much provenance')
    for key, item in value.items():
        need(re.fullmatch('[A-Za-z][A-Za-z0-9_]{0,31}', key) and (
            item is None or isinstance(item, bool) or number(item) or isinstance(item, str)), 'Provenance is short text')
        if isinstance(item, str):
            line(item, 500, empty=True)
    return value


def _day(value):
    try:
        need(re.fullmatch('[0-9]{4}-[0-9]{2}-[0-9]{2}', value), 'A day looks like 2030-01-31')
        return dt.date.fromisoformat(value)
    except (TypeError, ValueError):
        raise BadRequest('A day looks like 2030-01-31') from None


class DailyLift:
    def __init__(self, library, recordings, zone):
        self.library, self.recordings, self.zone, self.store = library, recordings, zone, library.store

    def today(self):
        return now().astimezone(self.zone).date()

    def _window(self):
        today = self.today()
        return today - dt.timedelta(days=BACK), today + dt.timedelta(days=AHEAD)

    def _going(self, uid, workout=None):
        """Whether this person lifts right now."""
        return any(when(each.start['beginTime']) >= now() - OPEN_FOR and workout in (None, each.start['workoutId'])
                   for each in self.recordings.running(uid))

    def _live(self, uid, ident):
        try:
            found = self.library.workout(uid, ident)
        except (Missing, NotAllowed):
            return None
        return found if found.get('userId') == uid and found.get('type') == 'Custom' else None

    def _shown(self, uid, row):
        body, notes = self._live(uid, row['workout_id']), json.loads(row['provenance'])
        return {'day': row['day'], 'workoutId': row['workout_id'], 'assignedAt': row['at'],
                'requestedBy': row['requested_by'], 'provenance': notes['from'], 'route': notes['route'], 'rules': RULES,
                'live': body is not None, 'title': body and body['title'], 'duration': body and body['duration'],
                'modelMade': notes['made']}

    def list(self, uid, start=None, end=None):
        first, last = self._window()
        begin, until = _day(start) if start else first, _day(end) if end else last
        need(begin <= until <= begin + dt.timedelta(days=LONGEST_LIST), 'Too many days')
        with self.store.read() as db:
            rows = db.execute('SELECT * FROM daily_lifts WHERE uid=? AND day BETWEEN ? AND ? ORDER BY day',
                              (uid, begin.isoformat(), until.isoformat())).fetchall()
        return {'today': self.today().isoformat(), 'timeZone': str(self.zone), 'from': begin.isoformat(),
                'to': until.isoformat(), 'window': {'from': first.isoformat(), 'to': last.isoformat()},
                'assignments': [self._shown(uid, row) for row in rows], 'openWorkout': self._going(uid)}

    def due(self, uid):
        """Today's workout as a list, for the app."""
        with self.store.read() as db:
            row = db.execute('SELECT workout_id FROM daily_lifts WHERE uid=? AND day=?',
                             (uid, self.today().isoformat())).fetchone()
        body = self._live(uid, row['workout_id']) if row else None
        return [body] if body else []

    def _open_day(self, value):
        day, (first, last) = _day(value), self._window()
        need(first <= day <= last, 'Only from %s to %s' % (first, last))
        return day.isoformat()

    def _assign(self, uid, day, ident, by, notes):
        """(whether something changed, the workout that was there before)"""
        with self.store.read() as db:
            row = db.execute('SELECT workout_id FROM daily_lifts WHERE uid=? AND day=?', (uid, day)).fetchone()
        before = row and row['workout_id']
        if before == ident:
            return False, before
        if before and self._going(uid, before):
            raise Conflict("That day's workout is in progress")
        with self.store.write() as db:
            db.execute('DELETE FROM daily_lifts WHERE uid=? AND day=?', (uid, day))
            if ident:
                db.execute('INSERT INTO daily_lifts VALUES(?,?,?,?,?,?)', (uid, day, ident, stamp(now()), by, dump(notes)))
        return True, before

    def _answer(self, day, ident, before, changed, created):
        return {'day': day, 'workoutId': ident, 'previousWorkoutId': before, 'assignmentChanged': changed,
                'workoutCreated': created, 'today': self.today().isoformat(), 'timeZone': str(self.zone)}

    def choose(self, uid, day, body, by):
        """An own workout becomes the one of a day."""
        need(isinstance(body, dict) and 'workoutId' in body and set(body) <= {'workoutId', 'provenance'}, 'A workoutId')
        day, ident, source = self._open_day(day), valid_id(body['workoutId']), _source(body.get('provenance'))
        workout = self._live(uid, ident)
        if workout is None:
            raise Missing('No such workout of this person')
        self._check(workout, False)
        changed, before = self._assign(uid, day, ident, by, {'from': source, 'route': 'PUT', 'made': False})
        return self._answer(day, ident, before, changed, False)

    def _check(self, workout, new):
        found = problems(workout, self.library.catalog().get, new)
        if found:
            raise NotSafe(found)

    def make(self, uid, day, body, by):
        """A new workout, only for this day."""
        both = isinstance(body, dict) and 'workout' in body and set(body) <= {'workout', 'provenance'}
        workout, source = (body['workout'], _source(body.get('provenance'))) if both else (body, {})
        day = self._open_day(day)
        need(isinstance(workout, dict) and re.fullmatch(UUID, str(workout.get('id'))), 'A workout with its id')
        wire.check_workout(workout, ident=workout['id'], uid=uid, known=self.library.known)
        self._check(workout, True)
        before = next((row['workoutId'] for row in self.list(uid, day, day)['assignments']), None)
        if before not in (None, workout['id']) and self._going(uid, before):
            raise Conflict("That day's workout is in progress")
        saved, created = self.library.create(uid, workout, 'daily')
        changed, before = self._assign(uid, day, workout['id'], by, {'from': source, 'route': 'POST', 'made': True})
        return dict(self._answer(day, workout['id'], before, changed, created), workout=saved)

    def clear(self, uid, day):
        return self._assign(uid, self._open_day(day), None, None, None)[0]
