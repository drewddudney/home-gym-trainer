"""What people say about themselves: body, goals and how they like to train."""
import datetime as dt
import json
import re

from .checks import dump, line, need, number, stamp, valid_id, when

GENDERS = ('MALE', 'FEMALE', 'NON-BINARY', '')
_NUMBERS = {'workoutsPerWeek': (0, 14), 'workoutDurationMin': (0, 14400), 'workoutDurationMax': (0, 14400),
            'heightInches': (0, 120), 'weightPounds': (0, 1000)}
_WORDS = ('firstName', 'lastName', 'level')
_IDS = ('goalId', 'primaryGoalId', 'secondaryGoalId')


def _checked(changes):
    need(isinstance(changes, dict) and changes and not set(changes) - {*_NUMBERS, *_WORDS, *_IDS, 'gender', 'dateOfBirth'},
         'This cannot be changed here')
    for key, value in changes.items():
        if value is None:
            continue
        if key in _NUMBERS:
            low, high = _NUMBERS[key]
            need(number(value) and low <= value <= high, key + ' is out of range')
        elif key in _WORDS:
            line(value, 128, empty=True)
        elif key in _IDS:
            valid_id(value)
        elif key == 'gender':
            need(value in GENDERS, 'Unknown gender')
        else:
            need(isinstance(value, str) and re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}', value), 'A date looks like 1990-01-31')
            try:
                dt.date.fromisoformat(value)
            except ValueError:
                need(False, 'This date does not exist')
    return changes


class Accounts:
    def __init__(self, store, people, zone):
        self.store, self.people, self.zone = store, people, zone

    def _saved(self, uid):
        with self.store.read() as db:
            row = db.execute('SELECT body FROM accounts WHERE uid=?', (uid,)).fetchone()
        return json.loads(row['body']) if row else {}

    def profile(self, uid):
        person = self.people.find(uid)
        made = stamp(when(person['created_at']))
        return {'id': uid, 'createdAt': made, 'updatedAt': made, 'email': '', 'firstName': person['name'], 'lastName': '',
                'goals': [], **self._saved(uid)}

    def _save(self, uid, changes):
        self.people.find(uid)
        with self.store.write() as db:           # first the lock, then the look: two changes may come at once
            db.execute('INSERT OR REPLACE INTO accounts VALUES(?,?)', (uid, dump({**self._saved(uid), **changes})))

    def change(self, uid, changes):
        self._save(uid, _checked(changes))
        return self.profile(uid)

    def set_goals(self, uid, rows):
        need(isinstance(rows, list) and len(rows) <= 8 and all(
            isinstance(row, dict) and row.get('tier') in (1, 2, 3) for row in rows), 'Up to eight goals')
        self._save(uid, {'goals': [{'goalID': valid_id(row.get('goalID')), 'tier': row['tier'], 'userID': uid}
                                   for row in rows]})

    def settings(self, uid):
        return {'userId': uid, 'timeZone': str(self.zone)}
