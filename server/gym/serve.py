"""Puts the parts of one household together and serves them."""
import hashlib
from pathlib import Path
import secrets
import sqlite3
import sys
import threading
import zoneinfo

from . import household, music
from .account import Accounts
from .checks import Refused, now
from .daily_lift import DailyLift
from .history import History
from .library import Library
from .people import People
from .plans import Plans
from .programs import Programs
from .recordings import Recordings
from .updates import Updates
from .web import Server

MORNING = 5                              # hour; the first look after it gets fresh numbers


class Gym:
    """`watches` is the phone service's list of people with their places on the trainer's watch link, when it is installed."""

    def __init__(self, data, watches=None):
        self.data, settings = Path(data), household.load(data)
        private = self.data / 'private'
        self.settings, self.id, self.trainer = settings, settings['householdId'], settings['trainerSerial']
        self.zone, self.now = zoneinfo.ZoneInfo(settings['timeZone']), now
        self.hosts = {'127.0.0.1', 'localhost', *settings['hostNames']}
        self.people = People(private / 'people.sqlite3')
        self.library = Library(private / 'library.sqlite3')
        self.plans = Plans(self.library, self.people)
        self.recordings = Recordings(private / 'workouts.sqlite3', self.plans, self.library, self.trainer)
        self.programs = Programs(self.library, self.recordings)
        self.plans.recordings, self.plans.programs = self.recordings, self.programs
        self.history = History(self.recordings)
        self.accounts = Accounts(self.library.store, self.people, self.zone)
        self.daily = DailyLift(self.library, self.recordings, self.zone)
        self.updates = Updates(self.data)
        self.watches, self.phones, self._start = watches, watches is not None, secrets.token_hex(16)

    def directory(self):
        rows = self.people.directory()
        if self.watches is None:
            return rows
        places = {row['id']: row['tonalSlot'] for row in self.watches.assigned('tonal').values() if 'tonalSlot' in row}
        return [dict(row, tonalSlot=places[row['id']]) if row['id'] in places else row for row in rows]

    def stamp(self):
        """Another value as soon as anything the app keeps a copy of may be different. The same for all people."""
        files = [self.data / household.FILE, self.library.store.path, self.recordings.store.path]
        facts = [(path.stat().st_mtime_ns, path.stat().st_size) for path in files]
        local = self.now().astimezone(self.zone)
        return hashlib.sha256(repr((self._start, facts, self.people.directory(), local.date(),
                                    local.hour >= MORNING)).encode()).hexdigest()

    def prepare(self):
        """Work the first request would have to wait for."""
        for row in self.people.directory():
            try:
                self.library.settle(row['nativeUserId'])
                self.history.past(row['nativeUserId'])
            except (Refused, OSError, sqlite3.Error) as error:
                print('Not ready for one person: %s' % error, file=sys.stderr, flush=True)


def start(data, watches=None):
    """The server, already listening. Close it with stop()."""
    gym = Gym(data, watches)
    gym.recordings.refresh()
    server = Server(gym.settings['port'], gym)
    speaker = gym.settings['music']
    try:
        music.attach(server, pcm_port=speaker['soundPort'], meta_port=speaker['infoPort'], name=speaker['name'])
    except BaseException:
        server.server_close()
        raise
    threading.Thread(target=gym.prepare, name='home-gym-prepare', daemon=True).start()
    threading.Thread(target=server.serve_forever, name='home-gym-trainer', daemon=True).start()
    gym.updates.start()
    return server


def stop(server):
    server.gym.updates.stop()
    server.shutdown()
    server.cast.close()
    server.server_close()
