"""What was lifted, set by set, as the trainer app sends it.

A recording begins with its start and grows by events; nothing is ever changed or removed in the file. The same request
may come twice, because the app sends it again until it hears that it was saved.
"""
import json

from . import by_hand, powered, summary, weights
from .checks import (FREE_LIFTS, Conflict, Missing, NotAllowed, NotHere, WrongPerson, dump, need, now, same, stamp,
                     when)
from .shapes import shape
from .store import WORKOUTS, Store

RULES = {rules.SOURCE: rules for rules in (powered, by_hand)}
_INFO = ('setId', 'workoutId', 'blockId', 'movementId', 'originalMovementId', 'movementSide', 'repetition',
         'repetitionTotal', 'setGroup', 'round', 'blockNumber', 'sortOrder', 'blockStart', 'prescribedReps',
         'prescribedDuration', 'durationBasedRepGoal', 'weightPercentage', 'sideNumber')
_MEASURED = ('weightControlMode', 'baseWeight', 'maxSpottedWeight', 'eccentricWeight', 'chainsWeight', 'beginTime',
             'endTime', 'duration', 'repCount', 'spotterMode', 'suggestedWeight', 'volume', 'concentricWork',
             'resistanceLevel', 'suggestedResistanceLevel', 'prs', 'triggeredFeedback')


class Recording:
    """One workout of one person, as its events say."""

    def __init__(self, row, events, movement):
        self.id, self.uid, self.state, self.movement = row['id'], row['uid'], row['state'], movement
        self.start, self.plan = json.loads(row['start']), json.loads(row['plan'])
        self.both_sides = json.loads(row['both_sides'] or '[]')
        self.finish = json.loads(row['finish']) if row['finish'] else None
        self.source = self.start['contentCard']['recordingSource']
        self.infos = {info['id']: info for info in self.start['workoutSetActivity']}
        self.sets, self.removed, self.weight_off = {}, set(), {}
        self.burned, self.beats, self.samples = {}, None, {}
        for event in events:
            self._add(event['kind'], event['item'], json.loads(event['body']))

    def _add(self, kind, item, body):
        if kind == 'info':
            self.infos[item] = body
            self.removed.discard(item)
        elif kind == 'set':
            self.sets[item] = body
        elif kind == 'removed':
            self.removed.add(item)
            self.sets.pop(item, None)
        elif kind == 'weight-off':
            self.weight_off[item] = body
        elif kind == 'calories':
            self.burned[item] = body
        elif kind == 'heart':
            self.beats = body
        elif kind == 'samples':
            self.samples.update((when(row['timestamp']), row) for row in body)

    @property
    def open(self):
        return self.state == 'open'

    def calories(self):
        return list(self.burned.values())

    def heart(self):
        if self.beats is None:
            return None
        rows = [{'timestamp': row['timestamp'], 'heartRate': row['heartRate']} for _, row in sorted(self.samples.items())]
        return dict(self.beats, workoutActivityId=self.id, workoutHeartRateValues=rows or None)

    def shown(self):
        """The workout with every set that was done, without its single repetitions."""
        rows = []
        for ident, done in self.sets.items():
            info = self.infos[ident]
            row = {'id': ident, 'workoutActivityID': self.id, 'userId': self.uid}
            row.update((key, info[key]) for key in _INFO if key in info)
            row.update((key, done[key]) for key in _MEASURED if key in done)
            off = [body for key, body in self.weight_off.items() if key.startswith(ident + '/')]
            rows.append(dict(row, timedWeightOffInfo=off) if off else row)
        start = {key: value for key, value in self.start.items() if key != 'workoutSetActivity'}
        return dict(start, deletedAt=None, **(self.finish or {}), completed=self.finish is not None,
                    workoutSetActivity=rows, calories=self.calories(), workoutHeartRate=self.heart())


class Recordings:
    """`plans` finds the plan of a start, `library` the movements, `trainer` is the number of the machine."""

    def __init__(self, path, plans, library, trainer):
        self.store, self.plans, self.library, self.trainer = Store(path, WORKOUTS), plans, library, trainer

    # ------------------------------------------------------------ reading
    def _find(self, db, uid, ident):
        row = db.execute('SELECT * FROM recordings WHERE id=?', (ident,)).fetchone()
        if row is None:
            raise Missing('No such workout')
        if row['uid'] != uid:
            raise WrongPerson()
        return self._build(db, row)

    def _build(self, db, row):
        events = db.execute('SELECT kind,item,body FROM events WHERE recording=? ORDER BY seq', (row['id'],))
        return Recording(row, events, lambda ident: self.library.movement(row['uid'], ident))

    def find(self, uid, ident):
        with self.store.read() as db:
            return self._find(db, uid, ident)

    def one_set(self, uid, ident, set_id):
        """The set as it was sent, with every repetition."""
        found = self.find(uid, ident).sets.get(set_id)
        if found is None:
            raise Missing('No such set')
        return found

    def summaries(self, uid):
        """(summary, lifts for the starting weights) of every finished workout."""
        with self.store.read() as db:
            rows = db.execute('SELECT s.body,s.lifts FROM summaries s JOIN recordings r ON r.id=s.recording WHERE r.uid=?',
                              (uid,)).fetchall()
        return [(json.loads(row['body']), json.loads(row['lifts'])) for row in rows]

    def summary(self, uid, ident):
        """One finished workout with its heart rates."""
        with self.store.read() as db:
            recording = self._find(db, uid, ident)
            row = db.execute('SELECT body FROM summaries WHERE recording=?', (ident,)).fetchone()
        return dict(json.loads(row['body']), workoutHeartRate=recording.heart()) if row else None

    def stamp(self, uid):
        """Another value as soon as one summary of this person is new or different."""
        with self.store.read() as db:
            return tuple(db.execute('SELECT COUNT(*), COALESCE(SUM(s.seq),0), COALESCE(MAX(s.seq),0) FROM summaries s JOIN '
                                    'recordings r ON r.id=s.recording WHERE r.uid=?', (uid,)).fetchone())

    def running(self, uid):
        with self.store.read() as db:
            rows = db.execute("SELECT * FROM recordings WHERE uid=? AND state='open' ORDER BY began_at DESC", (uid,)).fetchall()
            return [self._build(db, row) for row in rows]

    # ------------------------------------------------------------ writing
    def begin(self, uid, body, source):
        """A new workout. `source` says whether it is measured or entered by hand."""
        rules = RULES[source]
        need(isinstance(body, dict), 'A workout')
        if body.get('userId') != uid:
            raise WrongPerson()
        rules.check_start(body, uid)
        if self.trainer is None or body.get('deviceId') != self.trainer:
            raise NotAllowed('Another trainer')
        with self.store.write() as db:
            held = db.execute('SELECT uid,start FROM recordings WHERE id=?', (body['id'],)).fetchone()
            if held:
                if held['uid'] != uid:
                    raise WrongPerson()
                if held['start'] != dump(body):
                    raise Conflict('This workout began in another way')
                return
            others = [self._build(db, row) for row in db.execute(
                'SELECT * FROM recordings WHERE session_id=? AND id<>?', (body['workoutSessionId'], body['id'])).fetchall()]
            rules.check_session(body, others, self._here)
            plan = self._plan(uid, body, rules)
            both = rules.both_sides(body, plan, lambda ident: self.library.movement(uid, ident))
            shown = {key: value for key, value in plan.items() if key != 'sets'}
            db.execute('INSERT INTO recordings VALUES(?,?,?,?,?,?,?,?,?,NULL)',
                       (body['id'], uid, body['workoutId'], body['workoutSessionId'], 'open', stamp(when(body['beginTime'])),
                        dump(body), dump(shown), json.dumps(list(both))))

    def _here(self, uid):
        """Whether this person is still in the household."""
        return any(row['nativeUserId'] == uid for row in self.plans.people.directory())

    def _plan(self, uid, start, rules):
        if start['workoutId'] in FREE_LIFTS:
            return self._free_lift(uid, start)
        found = self.plans.of_start(uid, start, rules.fits)
        if found is None:
            try:
                found = self.library.workout(uid, start['workoutId'])
            except (Missing, NotAllowed) as error:
                raise NotHere('This workout is not in the library') from error
            need(rules.fits(start, found), 'The workout differs from the library')
        return found

    def _free_lift(self, uid, start):
        """A free lift. The app also sends a workout this way whose plan nobody has any more; its card has the name."""
        source, card = self.library.workout(uid, start['workoutId']), start['contentCard']
        if not card['workoutTitle'].strip() or card['workoutTitle'] in ('Free Lift', source['title']):
            return source
        return dict(source, title=card['workoutTitle'],
                    **{key: card[key] for key in ('level', 'targetArea', 'assetId') if key in card})

    def _event(self, db, recording, kind, item, body):
        db.execute('INSERT INTO events(recording,kind,item,at,body) VALUES(?,?,?,?,?)',
                   (recording.id, kind, item, stamp(now()), dump(body)))
        recording._add(kind, item, body)
        if recording.state == 'finished':
            self._summarize(db, recording)

    def _summarize(self, db, recording):
        body = summary.summarize(recording, recording.finish, recording.movement)
        seq = db.execute('SELECT COALESCE(MAX(seq),0) FROM events WHERE recording=?', (recording.id,)).fetchone()[0]
        lifts = weights.lifts(recording.infos, recording.sets)
        db.execute('INSERT OR REPLACE INTO summaries VALUES(?,?,?,?,?)',
                   (recording.id, seq, summary.VERSION, dump(body), dump(lifts)))

    def add(self, uid, ident, action, item, body, source):
        """One upload to a running workout, or what a watch says after it."""
        with self.store.write() as db:
            recording = self._find(db, uid, ident)
            if recording.source != source:
                raise Missing('No such workout')
            getattr(self, '_' + action)(db, recording, item, body, RULES[source])

    def _info(self, db, recording, _item, body, rules):
        rules.check_info(recording, body)
        if body['id'] not in recording.removed and same(recording.infos.get(body['id']), body):
            return
        if not recording.open:
            raise Conflict('This workout is over')
        self._event(db, recording, 'info', body['id'], body)

    def _set(self, db, recording, item, body, rules):
        need(isinstance(body, dict) and body.get('id') == item, 'Another set')
        body = rules.check_set(recording, body)
        if item in recording.sets and rules.check_repeat(recording.sets[item], body):
            return
        if not recording.open:
            raise Conflict('This workout is over')
        self._event(db, recording, 'set', item, body)

    def _remove(self, db, recording, item, _body, _rules):
        if item not in recording.infos:
            raise Missing('No such set')
        if item in recording.removed:
            return
        if not recording.open:
            raise Conflict('This workout is over')
        self._event(db, recording, 'removed', item, {})

    def _weight_off(self, db, recording, item, body, _rules):
        shape('timedWeightOff', body)
        need(body['workoutSetActivityId'] == item and item in recording.infos, 'Unknown set')
        key = '%s/%s' % (item, body['type'])
        if not same(recording.weight_off.get(key), body):
            self._event(db, recording, 'weight-off', key, body)

    def _calories(self, db, recording, _item, body, _rules):
        shape('calories', body)
        if not same(recording.burned.get(body['algorithm']), body):
            self._event(db, recording, 'calories', body['algorithm'], body)

    def _heart(self, db, recording, _item, body, _rules):
        shape('heartRates', body)
        need(body['minHeartRate'] <= body['avgHeartRate'] <= body['maxHeartRate'], 'Heart rates')
        if not same(recording.beats, body):
            self._event(db, recording, 'heart', '', body)

    def _samples(self, db, recording, _item, body, rules):
        fresh = rules.new_samples(recording, body)
        if fresh:
            self._event(db, recording, 'samples', '', fresh)

    def _finish(self, db, recording, _item, body, rules):
        if recording.finish is not None:
            if same(recording.finish, body):
                return
            raise Conflict('This workout is over')
        others = [self._build(db, row) for row in db.execute(
            'SELECT * FROM recordings WHERE session_id=? AND id<>?',
            (recording.start['workoutSessionId'], recording.id)).fetchall()]
        rules.check_finish(recording, body, others, self._here)
        recording.finish, recording.state = body, 'discarded' if body['discarded'] else 'finished'
        db.execute('UPDATE recordings SET state=?, finish=? WHERE id=?', (recording.state, dump(body), recording.id))
        if recording.state == 'finished':
            self._summarize(db, recording)

    def refresh(self):
        """Builds the summaries again that an older version of this program wrote."""
        with self.store.read() as db:
            old = [tuple(row) for row in db.execute(
                "SELECT r.uid,r.id FROM recordings r LEFT JOIN summaries s ON s.recording=r.id WHERE r.state='finished' AND "
                'COALESCE(s.version,0)<>?', (summary.VERSION,))]
        for uid, ident in old:
            with self.store.write() as db:
                self._summarize(db, self._find(db, uid, ident))

