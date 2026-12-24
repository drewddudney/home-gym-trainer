"""Authenticated bike enrollment, summary ingestion and the mobile ride feed.

The bike owns each session UUID. Only explicit deletes remove records. Deletion wins
over every old or duplicated upload, even a first upload racing a delete.
"""
from datetime import datetime, timezone
import hmac
import json
import math
import re
import secrets
import time

from . import tokens
from .companion_api import ApiError
from .household import text

SCHEMA = """
CREATE TABLE IF NOT EXISTS pairing (
    singleton INTEGER PRIMARY KEY CHECK(singleton=1),
    digest TEXT NOT NULL, expires INTEGER NOT NULL, attempts INTEGER NOT NULL,
    label TEXT NOT NULL, riders TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS bikes (
    access_id TEXT PRIMARY KEY, device TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS rides (
    id TEXT PRIMARY KEY, rider TEXT NOT NULL, device TEXT NOT NULL,
    revision INTEGER NOT NULL, completed INTEGER NOT NULL, summary TEXT
);
CREATE INDEX IF NOT EXISTS recent_rides ON rides(completed DESC, id) WHERE summary IS NOT NULL;
CREATE INDEX IF NOT EXISTS rider_history ON rides(rider, completed DESC, id) WHERE summary IS NOT NULL;
CREATE TABLE IF NOT EXISTS preferences (
    rider TEXT PRIMARY KEY, settings TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS competition (
    singleton INTEGER PRIMARY KEY CHECK(singleton=1),
    dollars INTEGER NOT NULL, first_month TEXT
);
"""

MAX_PAGE = 100
MAX_DAY = 86_400_000
METERS_PER_SECOND = 79.615 * .44704   # same 2500 W ceiling as the bike and RideCore
FIELDS = {'id', 'rider', 'completedAtMs', 'durationMs', 'measuredMs', 'workJoules', 'distanceMeters',
          'averageCadence', 'maxWatts', 'averageHeart', 'maxHeart', 'zoneMs', 'zoneMax', 'title', 'mode', 'revision'}
PREFERENCES = {'goalMinutes', 'fundName', 'fundTarget'}


def invalid(message):
    raise ApiError(400, message)


def shape(value, fields):
    if not isinstance(value, dict) or value.keys() - fields:
        invalid('Unexpected fields in request')


def integer(value, key, low, high):
    if type(value) is not int or not low <= value <= high:
        invalid(f'Invalid {key}')
    return value


def clean(value, key, length):
    try:
        return text(value, length)
    except ValueError:
        invalid(f'Invalid {key}')


def rider_of(row, allowed):
    rider = row.get('rider')
    if not isinstance(rider, str):
        invalid('Expected a rider key')
    if rider not in allowed:
        raise ApiError(403, 'That rider is not assigned to this bike')
    return rider


def summary(row, allowed, deleted):
    shape(row, {'id', 'rider'} if deleted else FIELDS)
    rider = rider_of(row, allowed)
    ident = row.get('id')
    if not isinstance(ident, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', ident):
        invalid('Invalid session ID')
    if deleted:
        return ident, rider, 0, 0, None
    revision = integer(row.get('revision', 1), 'revision', 1, 2**53 - 1)
    completed = integer(row.get('completedAtMs'), 'completion time', 1, int(time.time() * 1000) + 300_000)
    duration = integer(row.get('durationMs'), 'duration', 1000, MAX_DAY)
    measured = integer(row.get('measuredMs', 0), 'measured time', 0, duration + 2000)
    out = dict(row)
    out.pop('revision', None)
    out.pop('completedAtMs')
    stamp = datetime.fromtimestamp(completed / 1000, timezone.utc)
    out['completedAt'] = stamp.isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    for key, maximum in [('workJoules', measured * 2.5), ('distanceMeters', measured * METERS_PER_SECOND / 1000 + 1),
                         ('averageCadence', 500), ('maxWatts', 2500)]:
        if key in out:
            v = out[key]
            if type(v) not in (int, float) or not 0 <= v <= maximum or not math.isfinite(v):
                invalid(f'Invalid {key}')
    for key in ('maxHeart', 'averageHeart', 'zoneMax'):
        if key in out:
            integer(out[key], key, 120 if key == 'zoneMax' else 30, 230)
    if out.get('averageHeart', 0) > out.get('maxHeart', 230):
        invalid('Average heart rate exceeds peak')
    if 'zoneMs' in out:
        zones = out['zoneMs']
        if not isinstance(zones, list) or len(zones) != 5:
            invalid('Supply five heart-rate zones')
        if sum(integer(n, 'zone duration', 0, duration + 2000) for n in zones) > duration + 2000:
            invalid('Zone durations exceed the ride')
    for key, size in [('mode', 40), ('title', 256)]:
        if key in out:
            out[key] = clean(out[key], key, size)
    return ident, rider, revision, completed, json.dumps(out, separators=(',', ':'), sort_keys=True)


def preferences(row, allowed):
    shape(row, {'rider'} | PREFERENCES)
    key = rider_of(row, allowed)
    values = {}
    for field, maximum in [('goalMinutes', 10_080), ('fundTarget', 1_000_000_000)]:
        if field in row:
            values[field] = integer(row[field], field, 1, maximum)
    if 'fundName' in row:
        values['fundName'] = clean(row['fundName'], 'fundName', 128)
    return key, json.dumps(values, sort_keys=True)


def page_number(query, name, default, low, high):
    if name not in query:
        return default
    values = query[name]
    if len(values) != 1 or not re.fullmatch(r'[0-9]{1,10}', values[0]):
        invalid(f'Invalid {name}')
    return integer(int(values[0]), name, low, high)


class Bikes:
    def __init__(self, home):
        self.home = home
        with home.connect() as db:
            db.executescript(SCHEMA)

    def competition(self, dollars, month):
        if type(dollars) is not int or not 0 <= dollars <= 1_000_000:
            raise ValueError('The monthly prize must be between 0 and 1000000')
        if month is not None and not re.fullmatch(r'[2-9][0-9]{3}-(0[1-9]|1[0-2])', month):
            raise ValueError('Choose a month such as 2027-01')
        if dollars and not month:
            raise ValueError('Specify the first prize month with --start')
        with self.home.connect(write=True) as db:
            db.execute('INSERT OR REPLACE INTO competition VALUES(1, ?, ?)', (dollars, month))

    def code(self, name, people):
        self.home.needs_phone_access()
        riders = list(dict.fromkeys(map(self.home.resolve, people)))
        if not riders:
            raise ValueError('Allow at least one rider')
        code = f'{secrets.randbelow(100_000_000):08d}'
        with self.home.connect(write=True) as db:
            db.execute('INSERT OR REPLACE INTO pairing VALUES(1, ?, ?, 5, ?, ?)',
                       (tokens.digest(code), int(time.time()) + 600, text(name), json.dumps(riders)))
        return code

    def pending(self):
        with self.home.connect() as db:
            row = db.execute('SELECT label,expires FROM pairing WHERE expires>? AND attempts>0',
                             (int(time.time()),)).fetchone()
        return dict(row) if row else None

    def cancel(self):
        with self.home.connect(write=True) as db:
            db.execute('DELETE FROM pairing')

    def pair(self, body):
        shape(body, {'code', 'deviceId'})
        code, device = body.get('code'), body.get('deviceId')
        if not isinstance(device, str) or not re.fullmatch(r'[a-f0-9]{32}', device):
            invalid('Supply a random bike ID')
        if not isinstance(code, str) or not re.fullmatch(r'[0-9]{8}', code):
            invalid('Enter the eight digits shown on the server')
        grant = None
        with self.home.connect(write=True) as db:
            pending = db.execute('SELECT * FROM pairing WHERE expires>? AND attempts>0', (int(time.time()),)).fetchone()
            if pending is not None:
                if hmac.compare_digest(pending['digest'], tokens.digest(code)):
                    db.execute('DELETE FROM pairing')
                    token = tokens.new_token()
                    keys = [key for key in self.home.people() if key in json.loads(pending['riders'])]
                    if keys:
                        db.execute('''UPDATE access SET revoked=? WHERE revoked IS NULL AND id IN
                                      (SELECT access_id FROM bikes WHERE device=?)''', (int(time.time()), device))
                        grant = self.home.issue(db, 'bike', pending['label'], None, keys, [], token)
                        db.execute('INSERT INTO bikes VALUES(?, ?)', (grant, device))
                else:
                    db.execute('UPDATE pairing SET attempts=attempts-1')
        # Report a failed claim after committing its attempt counter.
        if grant is None:
            raise ApiError(401, 'Code is invalid or expired')
        return dict(self.directory(keys), token=token)

    def directory(self, allowed):
        members = [{'key': k, 'name': p['displayName'], 'color': p['color'],
                    **({'bikeSlot': p['bikeSlot']} if 'bikeSlot' in p else {})}
                   for k, p in self.home.assigned('bike').items() if k in allowed]
        with self.home.connect() as db:
            settings = self.settings(db, allowed)
        return {'version': 1, 'householdId': str(self.home.namespace), 'profiles': members, 'settings': settings}

    @staticmethod
    def prize(db):
        row = db.execute('SELECT * FROM competition').fetchone()
        result = {'monthlyDollars': row['dollars'] if row else 0}
        if row and row['first_month']:
            result['prizeStartMonth'] = row['first_month']
        return result

    def competitors(self, db):
        riders = {key for row in db.execute("SELECT reads FROM access WHERE kind='bike' AND revoked IS NULL")
                  for key in json.loads(row['reads'])}
        if not riders:
            # Disconnecting a bike must not erase previously earned prizes.
            riders = {row['rider'] for row in db.execute('SELECT DISTINCT rider FROM rides WHERE summary IS NOT NULL')}
        return riders.intersection(self.home.people())

    def settings(self, db, keys):
        result = self.prize(db)
        # A phone works out prizes from everybody it can see. One person more changes
        # what a race between two is worth. Never award a partial race
        # or reveal the identities of people outside this device's permissions.
        if result['monthlyDollars'] and (len(keys) < 2 or set(keys) != self.competitors(db)):
            result = {'monthlyDollars': 0}
        for row in db.execute('SELECT * FROM preferences'):
            if row['rider'] in keys:
                for field, value in json.loads(row['settings']).items():
                    result.setdefault(field, {})[row['rider']] = value
        return result

    def feed(self, keys, query):
        limit = page_number(query, 'limit', MAX_PAGE, 1, MAX_PAGE)
        offset = page_number(query, 'offset', 0, 0, 2**31 - 1)
        if not keys:
            raise ApiError(403, 'No readable profiles')
        predicate = ' FROM rides WHERE summary IS NOT NULL AND rider IN (' + ','.join('?' for _ in keys) + ')'
        with self.home.connect() as db:
            total = db.execute('SELECT count(*)' + predicate, keys).fetchone()[0]
            rows = db.execute('SELECT summary' + predicate + ' ORDER BY completed DESC, id LIMIT ? OFFSET ?',
                              [*keys, limit, offset])
            result = {'total': total, 'offset': offset, 'items': [json.loads(r[0]) for r in rows]}
            if offset == 0:
                result['settings'] = self.settings(db, keys)
            return result

    def upload(self, grant, keys, body):
        shape(body, {'items', 'deleted', 'preferences'})
        items, deleted, prefs = (body.get(field, []) for field in ('items', 'deleted', 'preferences'))
        if not all(isinstance(group, list) for group in (items, deleted, prefs)):
            invalid('Use lists of rides, deletions and preferences')
        if len(items) + len(deleted) > MAX_PAGE or len(prefs) > 32 or not (items or deleted or prefs):
            invalid('Send up to 100 ride changes or profile settings')
        rows = [summary(r, keys, False) for r in items] + [summary(r, keys, True) for r in deleted]
        changes = [preferences(r, keys) for r in prefs]
        for batch in (rows, changes):
            if len({r[0] for r in batch}) != len(batch):
                invalid('Duplicate ID in batch')
        with self.home.connect(write=True) as db:
            bike = db.execute('''SELECT device,reads FROM bikes JOIN access ON access_id=id
                                 WHERE access_id=? AND revoked IS NULL''', (grant,)).fetchone()
            if bike is None:
                raise ApiError(401, 'This bike has been disconnected')
            if not set(keys).issubset(json.loads(bike['reads'])):
                raise ApiError(403, 'Rider permissions changed. Refresh the bike directory')
            for row in rows:
                self._apply(db, bike['device'], *row)
            db.executemany('''INSERT INTO preferences VALUES(?, ?) ON CONFLICT(rider)
                              DO UPDATE SET settings=excluded.settings WHERE settings!=excluded.settings''', changes)
        return {'accepted': len(rows), 'preferences': len(changes)}

    @staticmethod
    def _apply(db, device, ident, rider, revision, completed, payload):
        old = db.execute('SELECT * FROM rides WHERE id=?', (ident,)).fetchone()
        if old:
            if (old['rider'], old['device']) != (rider, device):
                raise ApiError(409, 'Session already belongs to another rider or bike')
            if old['summary'] is None:
                return
            if payload is not None:
                if old['revision'] == revision and old['summary'] != payload:
                    raise ApiError(409, 'Give the edited ride a later revision')
                if old['revision'] >= revision:
                    return
        db.execute('INSERT OR REPLACE INTO rides VALUES(?,?,?,?,?,?)',
                   (ident, rider, device, revision, completed, payload))
