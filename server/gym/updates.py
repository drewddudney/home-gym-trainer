"""A new version of the trainer app, for a household that asked for it.

Off until the owner turns it on: `manage_gym.py --data D updates on`. Then this computer asks GitHub once a day, and when somebody
taps "Look now" on the trainer. It is an ordinary download. No name, number or key of the household goes along.
The trainer never talks to the internet: it gets the checked file from here, checks it again and installs only on a tap.
"""
from contextlib import contextmanager
from datetime import timedelta
import errno
import fcntl
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import ssl
import sys
import threading
import time
import traceback

from . import VERSION
from .checks import Missing, Refused, line, now, parse, stamp, when
from .household import write_private

FILE, FOLDER = 'updates.json', 'updates'        # what the owner wants; what was found, with the file itself
HOME = Path(__file__).resolve().parents[2] / 'release.json'      # the one place that says where the releases of this project are
OFF, NONE, READY, FAILED, TOO_OLD = 'off', 'none', 'ready', 'failed', 'server-too-old'

ADDRESS = re.compile(r'https://(github\.com|api\.github\.com|(?:[a-z0-9-]+\.)+githubusercontent\.com)(/[!-"$-\[\]-~]*)')
OWNER_AND_NAME = re.compile(r'[A-Za-z0-9][A-Za-z0-9-]{0,38}/(?!\.)[A-Za-z0-9._-]{1,100}')
NUMBERS = r'[0-9]{1,6}(?:\.[0-9]{1,6}){1,3}'
MOST_JSON, MOST_APP, SPARE = 64 * 1024, 60 * 1024 * 1024, 64 * 1024 * 1024
REDIRECTS, QUIET, FOR_JSON, FOR_APP = 5, 20, 60, 1800       # how often, and seconds: of silence, for a text, for the app
DAY, AGAIN, SOON = timedelta(days=1), timedelta(hours=1), timedelta(minutes=1)

NOWHERE = 'This server does not know where its releases are. Write it into release.json, or turn updates on with --repository.'
NO_ROOM = 'There is not enough room on the computer with the server.'
NO_ANSWER = 'GitHub does not answer. Is the computer with the server on the internet?'
BROKEN_OFF = 'The connection to GitHub broke off. Try again later.'
ANOTHER = 'The downloaded file is not the one that was announced. It was thrown away.'
UNREADABLE = 'The release on GitHub cannot be read.'


class Failed(Exception):
    """Why there is no new file, for people. `wait`: how long GitHub wants to be left alone."""

    def __init__(self, words, wait=None):
        super().__init__(words)
        self.words, self.wait = words, wait


class Busy(Exception):
    """Somebody else looks at this moment."""


class NotFound(Exception):
    pass


def connect(host):
    return http.client.HTTPSConnection(host, timeout=QUIET, context=ssl.create_default_context())


def fetch(url, most, seconds, go_on):
    """The parts of one file. Only https and only GitHub, also after a redirect."""
    end = time.monotonic() + seconds
    for _ in range(REDIRECTS + 1):
        address = ADDRESS.fullmatch(url)
        if not address:
            raise Failed('The download leads away from GitHub. Nothing was downloaded.')
        connection, answer = connect(address[1]), None
        try:
            connection.request('GET', address[2], headers={'User-Agent': 'home-gym', 'Accept': '*/*'})
            answer = connection.getresponse()
            if answer.status in (301, 302, 303, 307, 308):
                url = answer.headers.get('Location', '')
                continue
            if answer.status == 404:
                raise NotFound
            if answer.status in (403, 429):
                raise Failed('GitHub wants no more questions for a while. Try again later.', _patience(answer.headers))
            if answer.status != 200:
                raise Failed('GitHub answered with error %d. Try again later.' % answer.status)
            length = answer.headers.get('Content-Length')
            got = 0
            while True:
                part = answer.read1(65536)
                got += len(part)
                if got > most or part and time.monotonic() > end:
                    raise Failed('The file on GitHub is too large.' if got > most else 'GitHub is too slow now. Try again later.')
                if not go_on():
                    raise Failed('It was stopped.')
                if not part:
                    break
                yield part
            if length is not None and length != str(got):
                raise Failed(BROKEN_OFF)
            return
        except ssl.SSLCertVerificationError:
            raise Failed('The server cannot tell whether this is really GitHub (certificate check).') from None
        except (OSError, http.client.HTTPException):
            raise Failed(BROKEN_OFF if answer else NO_ANSWER) from None
        finally:
            connection.close()
    raise Failed('The download leads from one address to the next. Nothing was downloaded.')


def _patience(headers):
    after, until = headers.get('Retry-After', ''), headers.get('X-RateLimit-Reset', '')
    seconds = int(after) if re.fullmatch('[0-9]{1,6}', after) else \
        int(until) - time.time() if re.fullmatch('[0-9]{1,12}', until) else 3600
    return timedelta(seconds=min(max(seconds, 60), 86400))


def _object(raw):
    try:
        found = parse(raw)
    except Refused:
        found = None
    if not isinstance(found, dict):
        raise Failed(UNREADABLE)
    return found


def read_release(raw, tag):
    """update.json of a release. Every value is checked, because it comes from outside."""
    found = _object(raw)
    whole = {key: found.get(key) for key in ('code', 'size', 'motorRevision')}
    texts = {key: found.get(key) for key in ('version', 'file', 'sha256', 'signer', 'server')}
    notes = found.get('notes')
    if found.get('format') != 1:
        raise Failed('This release needs a newer server. Update the server first.')
    if not (all(type(value) is int and value > 0 for value in whole.values()) and whole['code'] < 1 << 31
            and all(isinstance(value, str) for value in texts.values())
            and re.fullmatch(NUMBERS, texts['version']) and tag == 'v' + texts['version']
            and texts['file'] == 'home-gym-%s.apk' % texts['version'] and re.fullmatch(NUMBERS, texts['server'])
            and all(re.fullmatch('[0-9a-f]{64}', texts[key]) for key in ('sha256', 'signer'))
            and isinstance(notes, list) and len(notes) <= 20):
        raise Failed(UNREADABLE)
    if whole['size'] > MOST_APP:
        raise Failed('The file on GitHub is too large.')
    try:
        return {**whole, **texts, 'notes': [line(note, 300) for note in notes]}
    except Refused:
        raise Failed(UNREADABLE) from None


def _number(version):
    parts = [int(part) for part in version.split('.')]
    while parts and not parts[-1]:
        parts.pop()
    return parts


def repository():
    """owner/name of release.json, None when it does not say."""
    try:
        found = json.loads(HOME.read_bytes())['repository']
        return found if OWNER_AND_NAME.fullmatch(found) else None
    except (OSError, ValueError, KeyError, TypeError):
        return None


class Updates:
    def __init__(self, data, clock=now):
        self.file, self.folder, self.now = Path(data) / FILE, Path(data) / FOLDER, clock
        self._wish, self._over, self._lost = threading.Event(), False, None

    # ---- what the owner wants
    def settings(self):
        usual = {'on': False, 'repository': repository()}
        try:
            found = json.loads(self.file.read_bytes())
            own = found['repository']                    # None: release.json counts
            if type(found['on']) is bool and (own is None or OWNER_AND_NAME.fullmatch(own)):
                return {'on': found['on'], 'repository': own or usual['repository']}
        except FileNotFoundError:
            return usual
        except (OSError, ValueError, KeyError, TypeError):
            pass
        print('%s cannot be read: updates are off' % FILE, file=sys.stderr, flush=True)
        return usual

    def turn(self, on, repository=None):
        """`repository`: one of the household's own, '' = the one of release.json again, None = as before."""
        try:
            own = json.loads(self.file.read_bytes())['repository'] if repository is None else repository or None
        except (OSError, ValueError, KeyError, TypeError):
            own = None
        if own is not None and not (isinstance(own, str) and OWNER_AND_NAME.fullmatch(own)):
            raise ValueError('Write the repository as owner/name')
        write_private(self.file, {'on': on, 'repository': own})

    # ---- what was found
    def _found(self, settings):
        empty = {'repository': settings['repository'], 'triedAt': None, 'checkedAt': None, 'done': False, 'why': '',
                 'waitUntil': None, 'release': None}
        try:
            found = dict(self._lost) if self._lost else json.loads((self.folder / 'found.json').read_bytes())
            for key in ('triedAt', 'checkedAt', 'waitUntil'):
                found[key] = found[key] and when(found[key])
            return found if set(found) == set(empty) and found['repository'] == settings['repository'] else empty
        except (OSError, ValueError, KeyError, TypeError):
            return empty

    def _keep(self, found):
        text = {key: stamp(value) if key in ('triedAt', 'checkedAt', 'waitUntil') and value else value
                for key, value in found.items()}
        try:
            write_private(self.folder / 'found.json', text)
            self._lost = None
        except OSError:                          # a full disk: it is known until the server stops
            self._lost = text

    def _path(self, release):
        return self.folder / release['file']

    def _fits(self, release):
        return _number(release['server']) <= _number(VERSION)

    def _here(self, release):
        try:
            return self._path(release).stat().st_size == release['size']
        except OSError:
            return False

    def status(self, code=None):
        """For the trainer. `code`: the version it has now."""
        settings = self.settings()
        checking = self._wish.is_set()
        if not settings['on']:
            return {'state': OFF, 'checking': False}
        found = self._found(settings)
        release, why = found['release'], found['why']
        if release and code is not None and release['code'] <= code:
            release = None
        state = READY if release else FAILED if why else NONE
        if release and not self._fits(release):
            state = TOO_OLD
        elif release and not self._here(release):
            state, why, release = FAILED, why or 'The new version is not on the server yet. Look again.', None
        return {'state': state, 'checking': checking, 'why': why, 'checkedAt': found['checkedAt'] and stamp(found['checkedAt']),
                **({key: release[key] for key in ('version', 'code', 'size', 'sha256', 'motorRevision', 'server', 'notes')}
                   if release else {})}

    def app(self):
        """The file, open."""
        settings = self.settings()
        release = self._found(settings)['release'] if settings['on'] else None
        if not release or not self._here(release):
            raise Missing('No new version is ready')
        return open(self._path(release), 'rb')

    # ---- a look
    @contextmanager
    def _alone(self):
        self.folder.mkdir(mode=0o700, exist_ok=True)
        with open(self.folder / 'lock', 'w') as lock:          # the system lets go of it when a process ends
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                raise Busy from None
            yield

    def due(self):
        settings = self.settings()
        if not settings['on']:
            return False
        found, at = self._found(settings), self.now()
        tried = found['triedAt']
        return tried is None or tried > at + SOON or \
            at >= max(tried + (DAY if self._settled(found) else AGAIN), found['waitUntil'] or tried)

    def _settled(self, found):
        """The last look got its answer, and what it found is here."""
        release = found['release']
        return found['done'] and (not release or not self._fits(release) or self._here(release))

    def look(self):
        """Asks GitHub now and downloads what is new. Ends with the answer on the disk, whatever happens."""
        with self._alone():
            settings = self.settings()
            found, at = self._found(settings), self.now()
            if not settings['on'] or found['waitUntil'] and at < found['waitUntil'] <= at + DAY:
                return
            found.update(triedAt=at, done=False, waitUntil=None)
            self._keep(found)                    # also when this process is ended in the middle, the next look is an hour away
            try:
                found.update(release=self._latest(settings['repository']), done=True, why='', checkedAt=self.now())
            except Failed as error:
                found.update(why=error.words, waitUntil=error.wait and self.now() + error.wait)
            except Exception:
                found.update(why='The server could not look. Its log says why.')
                raise
            finally:
                self._keep(found)
            left = {'lock', 'found.json', *([found['release']['file']] if found['release'] else [])}
            for path in self.folder.iterdir():
                if path.name not in left and path.is_file():
                    path.unlink(missing_ok=True)

    def _go_on(self):
        return not self._over and self.settings()['on']

    def _text(self, url):
        return b''.join(fetch(url, MOST_JSON, FOR_JSON, self._go_on))

    def _latest(self, repository):
        """The newest release, with its file here. None: there is none. One that was withdrawn is forgotten."""
        if not repository:
            raise Failed(NOWHERE)
        try:
            page = _object(self._text('https://api.github.com/repos/%s/releases/latest' % repository))
        except NotFound:
            return None
        rows = page.get('assets')
        assets = {str(row.get('name')): str(row.get('browser_download_url'))
                  for row in (rows if isinstance(rows, list) else ()) if isinstance(row, dict)}
        if 'update.json' not in assets:
            return None                          # a release of the source code only
        try:
            release = read_release(self._text(assets['update.json']), page.get('tag_name'))
            if self._fits(release) and not self._same(release):
                if release['file'] not in assets:
                    raise NotFound               # still being uploaded
                self._download(assets[release['file']], release)
            return release
        except NotFound:
            raise Failed('The release on GitHub is not complete yet. Try again later.') from None

    def _same(self, release):
        if not self._here(release):
            return False
        with open(self._path(release), 'rb') as file:
            return hashlib.file_digest(file, 'sha256').hexdigest() == release['sha256']

    def _download(self, url, release):
        path = self._path(release)
        part, digest, got = path.with_name(path.name + '.part'), hashlib.sha256(), 0
        try:
            if shutil.disk_usage(self.folder).free < release['size'] + SPARE:
                raise Failed(NO_ROOM)
            with open(part, 'wb') as out:
                for piece in fetch(url, MOST_APP, FOR_APP, self._go_on):
                    out.write(piece)
                    digest.update(piece)
                    got += len(piece)
                    if got > release['size']:
                        raise Failed(ANOTHER)
                out.flush()
                os.fsync(out.fileno())
            if got != release['size'] or digest.hexdigest() != release['sha256']:
                raise Failed(ANOTHER)
            os.replace(part, path)
        except OSError as error:
            raise Failed(NO_ROOM if error.errno in (errno.ENOSPC, errno.EDQUOT)
                         else 'The server cannot save the file: %s' % error.strerror) from None
        finally:
            try:
                part.unlink(missing_ok=True)
            except OSError:
                pass

    # ---- in the server
    def start(self):
        threading.Thread(target=self._run, name='home-gym-updates', daemon=True).start()

    def stop(self):
        self._over = True
        self._wish.set()

    def ask(self):
        """Somebody taps "Look now". The answer comes later: status() says `checking` until then."""
        settings = self.settings()
        found, at = self._found(settings), self.now()
        fresh = self._settled(found) and found['checkedAt'] and at - SOON < found['checkedAt'] <= at
        if settings['on'] and not fresh and not (found['waitUntil'] and at < found['waitUntil'] <= at + DAY):
            self._wish.set()

    def _run(self):
        while not self._over:
            asked = self._wish.wait(SOON.total_seconds())
            try:
                if not self._over and (asked or self.due()):
                    self._wish.set()
                    self.look()
            except Busy:
                pass
            except Exception:                    # whatever it is, the household's server goes on
                print(traceback.format_exc(), file=sys.stderr, flush=True)
            if not self._over:
                self._wish.clear()
