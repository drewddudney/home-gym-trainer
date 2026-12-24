"""The people of this household and who is lifting. There are no passwords: whoever stands at the trainer picks a name.

So the port this belongs to stays on this computer, see docs/HOUSEHOLD.md. A sign-in lasts an hour, its renewal thirty
days, and every renewal starts the thirty days again.
"""
import base64
import hashlib
import hmac
import json
from pathlib import Path
import re
import secrets
import sqlite3
import time
import unicodedata
import uuid

from .checks import BadRequest, Conflict, Missing, WrongPerson, line, need, now
from .store import PEOPLE, Store

MOST = 32
HOUR, MONTH = 3600, 30 * 86400
PROFILE = re.compile(r'profile-[A-Za-z0-9_-]{1,64}')
CHOSEN = re.compile(r'profile-hg-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}')      # made up by the app, so it can ask again
_IDS = uuid.UUID('2a0b9f8e-60c6-4c39-9f0b-5a1cd3b1e7d4')


def spoken(name):
    """Two names that look the same on the trainer are the same name. Only for that question, never for ownership."""
    folded = unicodedata.normalize('NFKC', name).casefold().replace('\u0131', 'i').replace('i\u0307', 'i')
    return ' '.join(folded.split())


def person_id(profile_id):
    return str(uuid.uuid5(_IDS, profile_id))


def _color(value):
    need(isinstance(value, str) and re.fullmatch('#[0-9A-Fa-f]{6}', value), 'A color looks like #347FCA')
    return value.upper()


class Directory:
    """Reads the people. For the phone service, which must not change them while the trainer runs."""

    def __init__(self, path):
        self.path = Path(path)

    def _reading(self):
        db = sqlite3.connect(self.path.resolve().as_uri() + '?mode=ro', uri=True, timeout=10)
        db.row_factory = sqlite3.Row
        return db

    def directory(self):
        db = self._reading()
        try:
            rows = db.execute('SELECT profile_id,uid,name,color FROM people ORDER BY rowid').fetchall()
        finally:
            db.close()
        return [{'id': r['profile_id'], 'displayName': r['name'], 'nativeUserId': r['uid'], 'color': r['color']}
                for r in rows]


class People(Directory):
    def __init__(self, path):
        super().__init__(path)
        self.store = Store(path, PEOPLE)
        with self.store.write() as db:
            db.execute('INSERT OR IGNORE INTO config VALUES(?,?)', ('key', secrets.token_bytes(32)))
            self.key = bytes(db.execute("SELECT value FROM config WHERE name='key'").fetchone()[0])

    # ------------------------------------------------------------ the list
    def find(self, uid):
        with self.store.read() as db:
            row = db.execute('SELECT * FROM people WHERE uid=?', (uid,)).fetchone()
        if row is None:
            raise Missing('Nobody here has this id')
        return dict(row)

    def _unused(self, db, name, profile_id=None):
        rows = db.execute('SELECT profile_id,name FROM people').fetchall()
        if any(spoken(r['name']) == spoken(name) and r['profile_id'] != profile_id for r in rows):
            raise Conflict('Another person already uses this name')
        return len(rows)

    def create(self, name, color=None, profile_id=None):
        """A new, empty person. With an id of the app's own the same request may come twice."""
        name = line(name, 64).strip()
        color = None if color is None else _color(color)
        chosen, profile_id = profile_id, profile_id or 'profile-' + uuid.uuid4().hex
        need(PROFILE.fullmatch(profile_id), 'Invalid profile id')
        receipt, wanted = 'made:' + profile_id, json.dumps([name, color]).encode()
        with self.store.write() as db:
            before = db.execute('SELECT value FROM config WHERE name=?', (receipt,)).fetchone()
            here = db.execute('SELECT name,color FROM people WHERE profile_id=?', (profile_id,)).fetchone()
            if before or here:
                # The receipt outlives the person: an id never comes back with somebody else's history.
                if chosen and here and before and bytes(before[0]) == wanted and tuple(here) == (name, color):
                    return self._entry(profile_id, name)
                raise Conflict('This profile id is used already')
            if self._unused(db, name) >= MOST:
                raise Conflict('This household is full')
            db.execute('INSERT INTO config VALUES(?,?)', (receipt, wanted))
            db.execute('INSERT INTO people VALUES(?,?,?,?,?)',
                       (profile_id, person_id(profile_id), name, color, now().isoformat()))
        return self._entry(profile_id, name)

    @staticmethod
    def _entry(profile_id, name):
        return {'id': profile_id, 'displayName': name, 'nativeUserId': person_id(profile_id)}

    def rename(self, profile_id, name, color=None):
        name = line(name, 64).strip()
        color = None if color is None else _color(color)
        with self.store.write() as db:
            self._unused(db, name, profile_id)
            if not db.execute('UPDATE people SET name=?, color=COALESCE(?,color) WHERE profile_id=?',
                              (name, color, profile_id)).rowcount:
                raise Missing('Nobody here has this id')

    def paint(self, uid, color):
        with self.store.write() as db:
            if not db.execute('UPDATE people SET color=? WHERE uid=?', (_color(color), uid)).rowcount:
                raise Missing('Nobody here has this id')

    def remove(self, uid):
        """Off the list. What was lifted stays in the files, out of reach, and the id is never given again."""
        with self.store.write() as db:
            row = db.execute('SELECT profile_id FROM people WHERE uid=?', (uid,)).fetchone()
            if row is None:
                raise Missing('Nobody here has this id')
            db.execute('INSERT OR IGNORE INTO config VALUES(?,?)', ('made:' + row[0], b'removed'))
            db.execute('DELETE FROM sessions WHERE uid=?', (uid,))
            db.execute('DELETE FROM people WHERE uid=?', (uid,))

    # ------------------------------------------------------------ who is lifting
    def select(self, profile_id):
        with self.store.write() as db:
            row = db.execute('SELECT uid FROM people WHERE profile_id=?', (profile_id,)).fetchone()
            if row is None:
                raise WrongPerson('Nobody here has this id')
            refresh, session = secrets.token_urlsafe(48), secrets.token_urlsafe(18)
            db.execute('DELETE FROM sessions WHERE expires<?', (int(time.time()),))
            db.execute('INSERT INTO sessions VALUES(?,?,?,?)',
                       (session, row['uid'], self._hash(refresh), int(time.time()) + MONTH))
        return self._tokens(row['uid'], session, refresh)

    def renew(self, refresh):
        if not isinstance(refresh, str):
            raise WrongPerson()
        with self.store.write() as db:
            row = db.execute('SELECT id,uid FROM sessions WHERE refresh_hash=? AND expires>?',
                             (self._hash(refresh), int(time.time()))).fetchone()
            if row is None:
                raise WrongPerson('Choose who is lifting again')
            db.execute('UPDATE sessions SET expires=? WHERE id=?', (int(time.time()) + MONTH, row['id']))
        return self._tokens(row['uid'], row['id'], refresh)

    def leave(self, refresh):
        if not isinstance(refresh, str):
            raise BadRequest()
        with self.store.write() as db:
            db.execute('DELETE FROM sessions WHERE refresh_hash=?', (self._hash(refresh),))

    @staticmethod
    def _hash(refresh):
        return hashlib.sha256(refresh.encode()).hexdigest()

    def _sign(self, body):
        return base64.urlsafe_b64encode(hmac.new(self.key, body.encode(), hashlib.sha256).digest()).decode().rstrip('=')

    def _tokens(self, uid, session, refresh):
        body = '%s.%d' % (session, int(time.time()) + HOUR)
        token = body + '.' + self._sign(body)
        return {'id_token': token, 'access_token': token, 'refresh_token': refresh, 'token_type': 'Bearer',
                'expires_in': HOUR}

    def signed_in(self, authorization):
        """The person of a bearer token."""
        match = re.fullmatch(r'Bearer (([A-Za-z0-9_-]{10,64})\.([0-9]{1,12}))\.([A-Za-z0-9_-]{43})', authorization or '')
        if not match or not hmac.compare_digest(match[4], self._sign(match[1])) or int(match[3]) <= time.time():
            raise WrongPerson()
        with self.store.read() as db:
            row = db.execute('SELECT uid FROM sessions WHERE id=? AND expires>?', (match[2], int(time.time()))).fetchone()
        if row is None:
            raise WrongPerson()
        return row['uid']
