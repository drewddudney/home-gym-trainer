"""The three files of a household in its private folder. Each opens with one transaction and closes again."""
from contextlib import contextmanager
from pathlib import Path
import sqlite3

PEOPLE = '''
CREATE TABLE IF NOT EXISTS config(name TEXT PRIMARY KEY, value BLOB NOT NULL);
CREATE TABLE IF NOT EXISTS people(
    profile_id TEXT PRIMARY KEY, uid TEXT UNIQUE NOT NULL, name TEXT NOT NULL, color TEXT, created_at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(
    id TEXT PRIMARY KEY, uid TEXT NOT NULL, refresh_hash TEXT UNIQUE NOT NULL, expires INTEGER NOT NULL);
'''

# What was lifted. Events are only ever added: a correction is a later event, not a change.
WORKOUTS = '''
CREATE TABLE IF NOT EXISTS recordings(
    id TEXT PRIMARY KEY, uid TEXT NOT NULL, workout_id TEXT NOT NULL, session_id TEXT NOT NULL, state TEXT NOT NULL,
    began_at TEXT NOT NULL, start TEXT NOT NULL, plan TEXT NOT NULL, both_sides TEXT, finish TEXT);
CREATE INDEX IF NOT EXISTS recordings_person ON recordings(uid, began_at);
CREATE INDEX IF NOT EXISTS recordings_session ON recordings(session_id);
CREATE TABLE IF NOT EXISTS events(
    seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL, kind TEXT NOT NULL, item TEXT NOT NULL,
    at TEXT NOT NULL, body TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS events_recording ON events(recording, kind, item);
CREATE TRIGGER IF NOT EXISTS events_stay BEFORE UPDATE ON events BEGIN SELECT RAISE(ABORT, 'events stay'); END;
CREATE TRIGGER IF NOT EXISTS events_never_go BEFORE DELETE ON events BEGIN SELECT RAISE(ABORT, 'events stay'); END;
CREATE TABLE IF NOT EXISTS summaries(recording TEXT PRIMARY KEY, seq INTEGER NOT NULL, version INTEGER NOT NULL,
    body TEXT NOT NULL, lifts TEXT NOT NULL);
'''

# What was planned, and what people say about themselves.
LIBRARY = '''
CREATE TABLE IF NOT EXISTS workouts(
    id TEXT PRIMARY KEY, uid TEXT NOT NULL, origin TEXT NOT NULL, created_at TEXT NOT NULL, body TEXT,
    first_body TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS workouts_person ON workouts(uid, created_at);
CREATE TABLE IF NOT EXISTS versions(
    seq INTEGER PRIMARY KEY AUTOINCREMENT, workout_id TEXT NOT NULL, at TEXT NOT NULL, body TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS versions_workout ON versions(workout_id);
CREATE TABLE IF NOT EXISTS starter_offers(uid TEXT NOT NULL, workout_key TEXT NOT NULL, PRIMARY KEY(uid, workout_key));
CREATE TABLE IF NOT EXISTS plans(
    seq INTEGER PRIMARY KEY AUTOINCREMENT, uid TEXT NOT NULL, workout_id TEXT NOT NULL, timeline_id TEXT NOT NULL,
    people TEXT NOT NULL, set_ids TEXT NOT NULL, body TEXT NOT NULL, UNIQUE(uid, workout_id, timeline_id));
CREATE TABLE IF NOT EXISTS joins(
    recording TEXT PRIMARY KEY, uid TEXT NOT NULL, partner TEXT NOT NULL, workout_id TEXT NOT NULL,
    done TEXT NOT NULL, at TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS daily_lifts(
    uid TEXT NOT NULL, day TEXT NOT NULL, workout_id TEXT NOT NULL, at TEXT NOT NULL, requested_by TEXT,
    provenance TEXT NOT NULL, PRIMARY KEY(uid, day));
CREATE TABLE IF NOT EXISTS accounts(uid TEXT PRIMARY KEY, body TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS enrollments(
    id TEXT PRIMARY KEY, uid TEXT NOT NULL, program_id TEXT NOT NULL, began_at TEXT NOT NULL, ended_at TEXT);
'''


class Store:
    def __init__(self, path, schema):
        self.path = Path(path)
        self.path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        if not self.path.exists():
            self.path.touch(mode=0o600)
        with self._open('rw') as db:
            db.executescript(schema)

    @contextmanager
    def _open(self, mode):
        db = sqlite3.connect('%s?mode=%s' % (self.path.resolve().as_uri(), mode), uri=True, timeout=10,
                             isolation_level=None)
        db.row_factory = sqlite3.Row
        try:
            yield db
        finally:
            db.close()

    @contextmanager
    def _transaction(self, mode, begin):
        with self._open(mode) as db:
            db.execute(begin)
            try:
                yield db
            except BaseException:
                db.rollback()
                raise
            db.commit()

    def read(self):
        return self._transaction('ro', 'BEGIN')

    def write(self):
        return self._transaction('rw', 'BEGIN IMMEDIATE')
