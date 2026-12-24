"""Single-home registry. Only a local administrator can issue or change access.

The trainer owns names, colours and stable profile IDs. Companion keys are stable even
when a person is renamed. Each household has its own UUID namespace.
"""
from contextlib import contextmanager
import hmac
import json
import os
from pathlib import Path
import secrets
import sqlite3
import stat
import sys
import time
import uuid

from gym import people

from . import installation, tokens

SCHEMA = """
CREATE TABLE IF NOT EXISTS home (
    singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
    id TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS access (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL CHECK(kind IN ('phone', 'tailscale', 'bike')),
    name TEXT NOT NULL,
    preferred TEXT,
    reads TEXT NOT NULL,
    writes TEXT NOT NULL,
    digest TEXT UNIQUE,
    login TEXT,
    created INTEGER NOT NULL,
    revoked INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS active_login ON access(login) WHERE revoked IS NULL;
CREATE TABLE IF NOT EXISTS watch_slots (
    machine TEXT NOT NULL CHECK(machine IN ('bike', 'tonal')),
    slot INTEGER NOT NULL CHECK(slot IN (0,1)),
    rider TEXT NOT NULL,
    PRIMARY KEY(machine, slot), UNIQUE(machine, rider)
);
"""


def text(value, limit=64):
    if not isinstance(value, str) or not value.strip() or len(value.strip()) > limit or not value.isprintable():
        raise ValueError(f'Use 1 to {limit} printable characters')
    return value.strip()


def private_path(path):
    info = path.stat()
    if info.st_uid != os.getuid() or info.st_mode & 0o077 or path.is_symlink():
        raise PermissionError(f'{path.name} must be private and owned by this user')


class TrainerDirectory:
    """The trainer owns profiles. A phone-service outage only costs it the optional Watch slots."""

    def __init__(self, data, identities, home):
        self.data = data
        self.home = home
        self.identities = identities
        self.namespace = uuid.UUID(home['householdId'])
        self.folder = data / 'private' / 'companion'
        self.path = self.folder / 'home.sqlite3'

    def key_for(self, profile_id):
        return 'p' + uuid.uuid5(self.namespace, profile_id).hex

    def people(self):
        return {self.key_for(row['id']): row for row in self.identities.directory()}

    def _slots(self):
        if not self.path.is_file():
            return []
        private_path(self.folder)
        private_path(self.path)
        db = sqlite3.connect(self.path.as_uri() + '?mode=ro', uri=True, timeout=0.15)
        try:
            return db.execute('''SELECT machine,slot,rider FROM watch_slots
                                 WHERE (SELECT id FROM home WHERE singleton=1)=?''',
                              (str(self.namespace),)).fetchall()
        finally:
            db.close()

    def assigned(self, machine=None):
        people = self.people()
        try:
            slots = self._slots()
        except (OSError, sqlite3.Error):
            # Never guess from names or row order when the optional registry is unavailable.
            print('Watch assignments unavailable', file=sys.stderr)
            return people
        for equipment, slot, rider in slots:
            if rider in people and machine in (None, equipment):
                people[rider][equipment + 'Slot'] = slot
        return people


class Household(TrainerDirectory):
    def __init__(self, data, identities):
        self.config, home = installation.load(data)
        super().__init__(data, identities, home)
        self.network = self.config['network']
        self.folder.mkdir(mode=0o700, exist_ok=True)
        for folder in (data, data / 'private', self.folder):
            private_path(folder)
        if not self.path.exists():
            self.path.touch(mode=0o600)
        with self.connect() as db:
            db.executescript(SCHEMA)
            db.execute('INSERT OR IGNORE INTO home VALUES(1, ?)', (str(self.namespace),))
            if db.execute('SELECT id FROM home').fetchone()[0] != str(self.namespace):
                raise ValueError('The access database belongs to another household')
        from .rides import Bikes
        self.bikes = Bikes(self)

    @contextmanager
    def connect(self, *, write=False):
        private_path(self.path)
        if not stat.S_ISREG(self.path.stat().st_mode):
            raise PermissionError('Expected a private database file')
        db = sqlite3.connect(self.path.as_uri() + '?mode=rw', uri=True, timeout=8)
        db.row_factory = sqlite3.Row
        try:
            with db:
                db.execute('BEGIN IMMEDIATE' if write else 'BEGIN')
                yield db
        finally:
            db.close()

    def _slots(self):
        with self.connect() as db:
            return db.execute('SELECT machine,slot,rider FROM watch_slots').fetchall()

    def set_slots(self, *, bike=None, tonal=None):
        """Validate and commit a whole map. Swapping two people must never publish a half update."""
        if bike is None and tonal is None:
            raise ValueError('Select a machine to assign')
        with self.connect(write=True) as db:
            for machine, slots in (('bike', bike), ('tonal', tonal)):
                if slots is None:
                    continue
                if len(slots) != 2:
                    raise ValueError('Each machine has two Watch slots')
                rows = [(machine, slot, self.resolve(key)) for slot, key in enumerate(slots) if key not in (None, '-')]
                if len({r[2] for r in rows}) != len(rows):
                    raise ValueError('A person may occupy only one slot per machine')
                db.execute('DELETE FROM watch_slots WHERE machine=?', (machine,))
                db.executemany('INSERT INTO watch_slots VALUES(?, ?, ?)', rows)

    def resolve(self, selector):
        if not isinstance(selector, str):
            raise ValueError('Choose a current person')
        people = self.people()
        if selector in people:
            return selector
        matches = [k for k, row in people.items() if row['displayName'].casefold() == selector.strip().casefold()]
        if len(matches) != 1:
            raise ValueError('Choose a current person by unique name or profile key')
        return matches[0]

    def add(self, name, color=None):
        return self.key_for(self.identities.create(text(name), color)['id'])

    def edit(self, person, name, color=None):
        key = self.resolve(person)
        self.identities.rename(self.people()[key]['id'], text(name), color)

    def needs_phone_access(self):
        if self.network['mode'] == 'none':
            raise ValueError(installation.NO_PHONES)

    def grant(self, owner, *, read=(), write=(), label=None, read_only=False, login=None):
        self.needs_phone_access()
        person = self.resolve(owner)
        people = self.people()
        name = text(label or people[person]['displayName'])
        if read_only and write:
            raise ValueError('Read-only access does not take write grants')
        writes = [] if read_only else list(dict.fromkeys([person, *map(self.resolve, write)]))
        reads = list(dict.fromkeys([person, *map(self.resolve, read), *writes]))
        if login is not None:
            if self.network['mode'] != 'tailscale':
                raise ValueError('Network logins require the managed Tailscale Serve listener')
            login = text(login, 254)
        token = None if login else tokens.new_token()
        with self.connect(write=True) as db:
            if login and db.execute('SELECT 1 FROM access WHERE login=? AND revoked IS NULL', (login,)).fetchone():
                raise ValueError('Revoke the old login before assigning it again')
            self.issue(db, 'tailscale' if login else 'phone', name, person, reads, writes, token, login)
        return token

    @staticmethod
    def issue(db, kind, name, person, reads, writes, token, login=None):
        ident = secrets.token_hex(6)
        db.execute('''INSERT INTO access(id,kind,name,preferred,reads,writes,digest,login,created)
                      VALUES(?,?,?,?,?,?,?,?,?)''',
                   (ident, kind, name, person, json.dumps(reads), json.dumps(writes),
                    tokens.digest(token) if token else None, login, int(time.time())))
        return ident

    def revoke(self, ident):
        with self.connect(write=True) as db:
            changed = db.execute('UPDATE access SET revoked=? WHERE id=? AND revoked IS NULL',
                                 (int(time.time()), ident)).rowcount
            if not changed:
                raise ValueError('No active access with this ID')

    def permissions(self, ident, *, read, write=()):
        """Replace one grant in place. A credential never changes hands."""
        writes = list(dict.fromkeys(map(self.resolve, write)))
        reads = list(dict.fromkeys([*map(self.resolve, read), *writes]))
        if not reads:
            raise ValueError('Select at least one person or revoke access')
        with self.connect(write=True) as db:
            grant = db.execute('SELECT kind,preferred FROM access WHERE id=? AND revoked IS NULL', (ident,)).fetchone()
            if not grant:
                raise ValueError('No active access with this ID')
            if grant['kind'] == 'bike':
                if writes:
                    raise ValueError('Bikes can only sync rides for their assigned riders')
            elif grant['preferred'] is not None and grant['preferred'] not in reads:
                raise ValueError('Keep the owner selected or revoke the credential')
            db.execute('UPDATE access SET reads=?, writes=? WHERE id=?',
                       (json.dumps(reads), json.dumps(writes), ident))

    def access(self):
        with self.connect() as db:
            rows = db.execute('''SELECT id,kind,name,preferred,reads,writes,login,created FROM access
                                 WHERE revoked IS NULL ORDER BY rowid''').fetchall()
        return [dict(row, reads=json.loads(row['reads']), writes=json.loads(row['writes'])) for row in rows]

    def status(self):
        """No contact with equipment and no raw credentials, even when a code is pending."""
        with self.connect() as db:
            competition = self.bikes.prize(db)
            competition['participants'] = sorted(self.bikes.competitors(db))
        return {
            'url': self.network['url'], 'mode': self.network['mode'], 'timeZone': self.home['timeZone'],
            'trainer': self.home['trainerSerial'] is not None,
            'people': [{'key': key, 'name': p['displayName'], 'color': p['color'],
                        'bikeSlot': p.get('bikeSlot'), 'tonalSlot': p.get('tonalSlot')}
                       for key, p in self.assigned().items()],
            'access': self.access(), 'competition': competition, 'pairing': self.bikes.pending(),
        }

    def identify(self, *, token=None, login=None):
        """Check the credential on every request. The service filters grants against live profiles."""
        found = None
        with self.connect() as db:
            if token and tokens.TOKEN_RE.fullmatch(token):
                digest = tokens.digest(token)
                for row in db.execute('SELECT * FROM access WHERE revoked IS NULL AND digest IS NOT NULL'):
                    if hmac.compare_digest(row['digest'], digest):
                        found = row
            elif login and self.network['mode'] == 'tailscale':
                found = db.execute('SELECT * FROM access WHERE login=? AND revoked IS NULL', (login,)).fetchone()
        if found is None or (found['preferred'] and found['preferred'] not in self.people()):
            return None
        return {'name': found['name'], 'profile': found['preferred'], 'login': found['id'],
                'via': 'tailscale-serve' if login else 'token', 'kind': found['kind'],
                'read': json.loads(found['reads']), 'write': json.loads(found['writes'])}


def local_household(data, *, read_only_profiles=False):
    """For management on this computer, and for a phone service in a process of its own (which only reads the people)."""
    data = Path(data).expanduser().resolve()
    installation.load(data)
    private_path(data)
    private_path(data / 'private')
    register = people.Directory if read_only_profiles else people.People
    return Household(data, register(data / 'private' / 'people.sqlite3'))
