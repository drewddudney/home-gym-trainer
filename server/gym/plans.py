"""The plan the trainer is about to lift, kept as it was handed out.

The app asks for a timeline right before it starts a workout, alone or for two people. A plan can be edited on a phone
while the trainer is offline, so the version it holds may be an older one. The version that was asked for is kept here
and the start that follows is stored with it: history shows what was lifted, not what the plan became later.
"""
from datetime import timedelta
import json
import uuid

from .checks import FREE_LIFTS, Conflict, NotAllowed, WrongPerson, dump, need, now, stamp, valid_id, when

MOST_SETS = 1024
JOIN_AGE = timedelta(hours=12)
KEPT = 20                                # plans kept per person and workout; an upload can be days late
_IDS = uuid.UUID('6c1d6a52-5f0c-4d57-9d4b-3c4a9f0f2b11')
_FLAGS = ('blockStart', 'burnout', 'spotter', 'eccentric', 'chains', 'flex', 'progressive', 'warmUp', 'dropSet')
_NUMBERS = ('prescribedReps', 'prescribedDuration', 'prescribedResistanceLevel', 'blockNumber', 'repetition',
            'repetitionTotal', 'round', 'setGroup', 'sideNumber')
_WORDS = ('title', 'shortDescription', 'description', 'level', 'targetArea', 'coachId', 'assetId')


def _row(row):
    """What is lifted in one set. A field that is missing, null, 0 or false says the same."""
    side = row.get('movementSide')
    return (row.get('id'), row.get('movementId'), row.get('originalMovementId') or None,
            None if side in (None, '', 'Both') else side,
            100 if row.get('weightPercentage') is None else row['weightPercentage'],
            tuple(row.get(key) or 0 for key in _NUMBERS), tuple(bool(row.get(key)) for key in _FLAGS))


def _recipe(plan):
    return [_row(row) for row in plan['sets']]


def _words(plan):
    return [plan.get(key) or None for key in _WORDS]


def _checked(sent):
    rows = sent.get('sets') if isinstance(sent, dict) else None
    need(isinstance(rows, list) and 1 <= len(rows) <= MOST_SETS and all(isinstance(row, dict) for row in rows),
         'A workout with its sets is required')
    valid_id(sent.get('id'))
    for row in rows:
        valid_id(row.get('id'))
        valid_id(row.get('movementId'))
    need(len({row['id'] for row in rows}) == len(rows) and sent['id'] not in FREE_LIFTS, 'Each set needs its own id')
    return sent


class Plans:
    def __init__(self, library, people):
        self.library, self.people, self.store = library, people, library.store

    def _version(self, uid, sent):
        """The version of the plan the trainer holds."""
        wanted = _recipe(sent)
        newest = (self.programs.day(uid, sent['programWorkoutId']) if sent.get('programWorkoutId')
                  else self.library.workout(uid, sent['id']))
        need(newest['id'] == sent['id'], 'Another workout')
        same = [plan for plan in (newest, *self.library.versions(uid, sent['id'])) if _recipe(plan) == wanted]
        if same:
            return next((plan for plan in same if _words(plan) == _words(sent)), same[0])
        # A version this server never saw, as after a restored backup. It must pass what an edit by its owner has to pass.
        return self.library.checked_edit(uid, sent['id'], sent)

    def timeline(self, uid, sent, others):
        """What is lifted, in order. `others` = the partner's id, or nobody."""
        sent = _checked(sent)
        people = [uid, *others]
        if len(set(people)) != len(people):
            raise NotAllowed('Two different people are needed')
        for person in others:
            self.people.find(person)
        plan = self._version(uid, sent)
        done = set(self._done_before(people, sent['id'])) if others else ()
        rows = [row for row in plan['sets'] if row['id'] not in done]
        need(rows, 'No set of this workout is left')
        ident = str(uuid.uuid5(_IDS, dump([people, [row['id'] for row in rows], plan])))
        self._keep(people, sent['id'], ident, [row['id'] for row in rows], plan)
        sections = [{'name': 'TandemUser', 'title': person} for person in people] if others else []
        sections += [{'name': 'WorkoutSet', 'workoutSet': row} for row in rows]
        return {'id': ident, 'workoutId': sent['id'], 'sections': sections}

    def _keep(self, people, workout, timeline, set_ids, plan):
        with self.store.write() as db:
            for person in people:
                db.execute('DELETE FROM plans WHERE uid=? AND workout_id=? AND timeline_id=?', (person, workout, timeline))
                db.execute('INSERT INTO plans(uid,workout_id,timeline_id,people,set_ids,body) VALUES(?,?,?,?,?,?)',
                           (person, workout, timeline, dump(people), dump(set_ids), dump(plan)))
                db.execute('DELETE FROM plans WHERE uid=? AND workout_id=? AND seq NOT IN (SELECT seq FROM plans WHERE uid=? '
                           'AND workout_id=? ORDER BY seq DESC LIMIT ?)', (person, workout, person, workout, KEPT))

    def _done_before(self, people, workout):
        """The sets of the running workout that were over when the second person joined it."""
        with self.store.read() as db:
            rows = db.execute('SELECT recording,done,at FROM joins WHERE uid=? AND partner=? AND workout_id=? '
                              'ORDER BY at DESC', (*people, workout)).fetchall()
        for row in rows:
            if when(row['at']) >= now() - JOIN_AGE and self.recordings.find(people[0], row['recording']).open:
                return json.loads(row['done'])
        return []

    def of_start(self, uid, start, fits):
        """The plan handed out for this start, or None. Two people need one that was made for both."""
        with self.store.read() as db:
            rows = db.execute('SELECT people,set_ids,body FROM plans WHERE uid=? AND workout_id=? ORDER BY seq DESC',
                              (uid, start['workoutId'])).fetchall()
        found = []
        for row in rows:
            ids, plan = set(json.loads(row['set_ids'])), json.loads(row['body'])
            plan['sets'] = [each for each in plan['sets'] if each['id'] in ids]
            if (len(json.loads(row['people'])) == 2) == bool(start['partnerActivityIds']) and fits(start, plan):
                found.append(plan)
        goals = {row['setId']: _goal(row) for row in start['workoutSetActivity']}
        exact = [plan for plan in found
                 if all(_goal(row) == goals[row['id']] for row in plan['sets'] if row['id'] in goals)]
        return (exact or found or [None])[0]

    def join(self, uid, request):
        """Somebody joins a running workout. The timeline for both that is asked next has only the sets that are left."""
        need(isinstance(request, dict) and set(request) == {'ownerUserId', 'newcomerUserId', 'ownerActivityId',
                                                            'workoutId', 'doneSetIds'}, 'Invalid request')
        owner, partner, ident, workout = (valid_id(request[key]) for key in (
            'ownerUserId', 'newcomerUserId', 'ownerActivityId', 'workoutId'))
        done = request['doneSetIds']
        need(isinstance(done, list) and len(done) <= MOST_SETS and len(set(map(str, done))) == len(done), 'Finished sets')
        if owner != uid:
            raise WrongPerson()
        if partner == uid:
            raise NotAllowed('Two different people are needed')
        self.people.find(partner)
        running = self.recordings.find(uid, ident)
        if not running.open:
            raise Conflict('This workout is over')
        if running.start['workoutId'] != workout or workout in FREE_LIFTS:
            raise NotAllowed('Another workout is running')
        need(not running.start['partnerActivityIds'], 'Two people lift this workout already')
        known = {row['setId'] for row in running.start['workoutSetActivity']}
        finished = {running.infos[key]['setId'] for key in running.sets}
        if (known - finished) & set(done):
            raise Conflict('A finished set was not saved yet')
        need(set(done) <= finished, 'A finished set is not in this workout')
        with self.store.write() as db:
            db.execute('INSERT OR REPLACE INTO joins VALUES(?,?,?,?,?,?)',
                       (ident, owner, partner, workout, dump(done), stamp(now())))
        return {'ownerActivityId': ident, 'newcomerUserId': partner, 'finishedSets': len(done)}


def _goal(row):
    return row.get('prescribedReps') or 0, row.get('prescribedDuration') or 0
