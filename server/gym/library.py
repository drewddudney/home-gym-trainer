"""Movements and workouts: the starter list with its programs, and what people make themselves."""
import json

from . import starter, wire
from .checks import FREE_LIFTS, REST, BadRequest, Conflict, Missing, NotAllowed, dump, now, same, stamp
from .store import LIBRARY, Store

HOLDING = frozenset(('Abs', 'Obliques', 'Forearms'))    # they work in nearly every movement and say little about it
MOST_SUGGESTIONS = 4
OWN_SHELF = '2f9f1d5e-6f0a-4a0b-8d43-9a5f0f6a7c11'


class Library:
    def __init__(self, path):
        self.store = Store(path, LIBRARY)
        self._movements = {row['id']: row for row in starter.movements()}
        self.programs, self._shared = {}, {}             # the workouts of the programs belong to nobody
        for program, bodies in starter.programs(self._movements):
            self.programs[program['id']] = program
            self._shared.update((body['id'], body) for body in bodies)

    # ------------------------------------------------------------ movements
    def catalog(self):
        """{id: movement}"""
        return self._movements

    def movement(self, _uid, ident):
        """Always an answer: a workout that was lifted stays readable when its movement has left the list."""
        return self.catalog().get(ident) or {'id': ident, 'name': 'Movement', 'onMachine': False, 'onMachineInfo': None,
                                             'countReps': True, 'isTwoSided': False, 'isAlternating': False,
                                             'isGeneric': False, 'muscleGroups': [], 'family': None}

    def replacements(self, ident):
        """What can stand in for a movement: the same muscles first, then the same handle and direction."""
        rows, source = self.catalog(), self.catalog().get(ident)
        muscles = lambda row: frozenset(row.get('muscleGroups') or ())
        main = lambda row: muscles(row) - HOLDING or muscles(row)
        share = lambda a, b: len(a & b) / len(a | b) if a and b else 0
        handle = lambda row: (row.get('onMachineInfo') or {}).get('accessory') if row.get('onMachine') else None
        found = []
        for row in rows.values() if source and muscles(source) else ():
            common = share(muscles(source), muscles(row))
            if (row is source or not common or row.get('publishState') != 'published' or row.get('customMovement')
                    or row.get('isGeneric') or row.get('hiddenInMovePicker') or row.get('family') == 'Rest'
                    or row.get('family') == starter.WARM_UP != source.get('family')):
                continue
            close = 3 if main(source) == main(row) and common >= .5 else 2 if share(main(source), main(row)) >= .5 else 1
            found.append(((-close, handle(source) != handle(row), source.get('pushPull') != row.get('pushPull'),
                           not row.get('onMachine'), -common, source.get('family') != row.get('family'),
                           row.get('sortOrder') or 0, row['name'], row['id']), row))
        best = [row for _, row in sorted(found, key=lambda each: each[0])][:MOST_SUGGESTIONS]
        return {'suggestions': [{'movementId': row['id'], 'reasons': ['Best Matches'], 'rank': round(1 - .1 * place, 1)}
                                for place, row in enumerate(best)],
                'reasons': ['Best Matches', 'All Movements'] if best else ['All Movements']}

    # ------------------------------------------------------------ workouts
    def _own(self, db, uid, ident):
        row = db.execute('SELECT * FROM workouts WHERE id=?', (ident,)).fetchone()
        if row is not None and row['uid'] != uid:
            raise NotAllowed()
        return row

    def workout(self, uid, ident):
        """One workout this person can open."""
        if ident in FREE_LIFTS:
            return wire.free_lift(ident)
        with self.store.read() as db:
            row = self._own(db, uid, ident)
        if row is not None:
            if row['body'] is None:
                raise Missing('This workout was deleted')
            return json.loads(row['body'])
        if ident not in self._shared:
            raise Missing('No such workout')
        return self._shared[ident]

    def versions(self, uid, ident):
        """Every state an own workout had, the newest first."""
        with self.store.read() as db:
            if self._own(db, uid, ident) is None:
                return []
            rows = db.execute('SELECT body FROM versions WHERE workout_id=? ORDER BY seq DESC', (ident,)).fetchall()
        return [json.loads(row['body']) for row in rows]

    def shelf(self, uid, *, daily=False):
        """The own workouts of a person, the newest first."""
        with self.store.read() as db:
            rows = db.execute("SELECT body FROM workouts WHERE uid=? AND body IS NOT NULL AND (origin='daily')=? "
                              'ORDER BY created_at DESC, id', (uid, daily)).fetchall()
        return [json.loads(row['body']) for row in rows]

    def rails(self, uid, done):
        """The rows of the workout page. `done` = {workout id: when it was last finished}."""
        rows = [wire.tile(body, done.get(body['id'])) for body in self.shelf(uid)]
        if not rows:
            return []
        return [{'id': OWN_SHELF, 'title': 'Custom Workouts', 'type': 'WORKOUTS', 'tiles': rows, 'total': len(rows),
                 'filterItemId': None, 'filterItemIds': [], 'sortOrder': 1, 'tileSize': 'Small'}]

    def known(self, ident):
        return ident == REST or ident in self.catalog()

    def checked_edit(self, uid, ident, sent):
        """A version of an own workout that this server never saw, if its owner could have saved it."""
        with self.store.read() as db:
            row = self._own(db, uid, ident)
        if row is None or row['body'] is None:
            raise BadRequest('The workout differs from the library')
        return wire.check_workout(sent, ident=ident, uid=uid, known=self.known)

    @staticmethod
    def _keep(db, ident, body):
        db.execute('INSERT INTO versions(workout_id,at,body) VALUES(?,?,?)', (ident, stamp(now()), body))

    def _insert(self, db, uid, body, origin, made):
        text = dump(dict(body, createdAt=made))
        db.execute('INSERT INTO workouts VALUES(?,?,?,?,?,?)', (body['id'], uid, origin, made, text, dump(body)))
        self._keep(db, body['id'], text)
        return json.loads(text)

    def create(self, uid, body, origin='app', db=None):
        """(workout, whether it is new). The same request may come twice."""
        wire.check_workout(body, ident=body.get('id') if isinstance(body, dict) else None, uid=uid, known=self.known)
        if db is None:
            with self.store.write() as db:
                return self.create(uid, body, origin, db)
        row = db.execute('SELECT * FROM workouts WHERE id=?', (body['id'],)).fetchone()
        if row is None:
            return self._insert(db, uid, body, origin, stamp(now())), True
        if row['uid'] != uid or row['body'] is None or row['first_body'] != dump(body):
            raise Conflict('This id is already used')
        return json.loads(row['body']), False

    def change(self, uid, ident, body):
        wire.check_workout(body, ident=ident, uid=uid, known=self.known)
        with self.store.write() as db:
            row = self._own(db, uid, ident)
            if row is None or row['body'] is None:
                raise Missing('No such workout')
            body = dict(body, createdAt=row['created_at'])
            if not same(json.loads(row['body']), body):
                db.execute('UPDATE workouts SET body=? WHERE id=?', (dump(body), ident))
                self._keep(db, ident, dump(body))
        return body

    def delete(self, uid, ident):
        with self.store.write() as db:
            row = self._own(db, uid, ident)
            if row is None:
                raise Missing('No such workout')
            db.execute('UPDATE workouts SET body=NULL WHERE id=?', (ident,))

    # ------------------------------------------------------------ what a person begins with
    def settle(self, uid):
        """Offers the starter workouts. Each only once: deleted is deleted."""
        with self.store.read() as db:
            seen = {row[0] for row in db.execute('SELECT workout_key FROM starter_offers WHERE uid=?', (uid,))}
        offers = [(key, body) for key, body in starter.workouts(uid, self.catalog()) if key not in seen]
        if not offers:
            return
        with self.store.write() as db:
            for place, (key, body) in enumerate(offers):
                if db.execute('INSERT OR IGNORE INTO starter_offers VALUES(?,?)', (uid, key)).rowcount:
                    self._insert(db, uid, body, 'starter', '2000-01-01T00:00:%02d.000Z' % (59 - place))

