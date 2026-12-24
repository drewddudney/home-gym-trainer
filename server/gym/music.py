"""AirPlay music for the trainer app: what the phone plays, its sound, its cover, and the buttons back to the phone.

shairport-sync, a separate program, is the AirPlay speaker. It hands over raw sound (16 bit, 44.1 kHz, stereo) on one
loopback port, and what is playing as JSON lines on a second one:

    shairport-sync -o stdout | python3 music.py feed --port 8746
    python3 music.py feed-metadata --port 8747 --pipe /tmp/shairport-sync-metadata

Without them the app gets the idle answers. extras/airplay runs this same file on the trainer.
"""
import argparse
import base64
import collections
import hmac
import json
import queue
import re
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.parse

NAME = 'Home Gym'
PASS = '/v6/api/users/authenticate'
ROUTES = {PASS: 'POST', '/local/cast/state': 'GET', '/local/cast/now': 'GET', '/local/cast/art': 'GET',
          '/local/cast/media': 'GET', '/local/cast/control': 'POST'}
IDLE, PLAYING, PAUSED = 'NO_MEDIA_PRESENT', 'PLAYING', 'PAUSED_PLAYBACK'
PCM_TYPE = 'audio/x-tonal-pcm; format=s16le; rate=44100; channels=2'    # the app checks this exact name
RATE = 44100
BLOCK_BYTES = RATE * 4 // 100       # 10 ms
CUSHION_BLOCKS = 30                 # a new connection starts 0.3 s back, so a small delay is not heard
READER_BLOCKS = 400                 # a connection this far behind (4 s) is ended; the app opens a new one
PAUSE_AFTER, STOP_AFTER = 2.0, 60.0     # seconds without sound: paused, then no phone
LONGEST_WAIT = 25.0                 # one long poll
MAX_BODY, MAX_TEXT = 4096, 300
MAX_COVER = 1536 * 1024
MAX_LINE = 3 * 1024 * 1024          # one metadata line or item: a cover in base64
NO_TEXT = {'title': 'AirPlay', 'artist': '', 'album': 'From your phone'}
PARTS = {'title': str, 'artist': str, 'album': str, 'cover': str, 'durationMs': int, 'positionMs': int, 'playing': bool}
REMOTE = {'next': 'Next', 'previous': 'Previous', 'play': 'Play', 'pause': 'Pause'}


class Refused(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def phone_remote(action):
    """Presses a button on the phone, through shairport-sync's D-Bus service. True = shairport-sync took it."""
    try:
        return subprocess.run(['/usr/bin/dbus-send', '--system', '--print-reply', '--reply-timeout=3000',
                               '--dest=org.gnome.ShairportSync', '/org/gnome/ShairportSync',
                               'org.gnome.ShairportSync.RemoteControl.' + REMOTE[action]],
                              capture_output=True, timeout=5).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


def clean(text):
    return ' '.join(''.join(c if c.isprintable() else ' ' for c in text).split())[:MAX_TEXT]


def shut(sock):
    """close() alone does not wake a thread that waits on this socket, and then the port stays taken."""
    try:
        sock.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass
    sock.close()


class Music:
    """The one speaker. ``version`` changes with every change (the long poll waits for it), ``media_version`` when the
    app has to open the sound again: old sound in its buffers would play late."""

    def __init__(self, name=NAME, remote=None, clock=time.monotonic):
        self.name, self.remote, self.clock = name, remote or phone_remote, clock
        self.changed = threading.Condition()        # guards everything below
        self.closed = False
        # Whoever reaches this port may ask for the pass. It keeps out web pages, which cannot read the answer.
        self.token = secrets.token_urlsafe(32)
        self.version = int(time.time() * 1000)      # no number from before a restart comes back
        self.media_version = 0
        self.flow = IDLE                            # the sound itself
        self.transport = IDLE                       # what the app is told; its own pause changes only this
        self.last_sound = 0.0
        self.text = dict(NO_TEXT)
        self.readers, self.recent, self.rest = set(), collections.deque(maxlen=CUSHION_BLOCKS), b''
        self.cover, self.cover_type, self.cover_version = b'', '', 0
        self.length_ms, self.base_ms, self.base_at, self.moving = 0, 0, clock(), False
        self.doors, self.sender = [], None
        threading.Thread(target=self._watch, daemon=True, name='music-watch').start()

    def _bump(self):
        self.version += 1
        self.changed.notify_all()

    # ---- sound in
    def sound(self, chunk, sender=None):
        """Raw sound as it arrives. Digital silence counts as none."""
        with self.changed:
            if sender is not self.sender or self.closed:
                return
            if chunk.strip(b'\0'):
                self.last_sound = self.clock()
                if self.flow != PLAYING:
                    self._forget_sound()
                    self.flow = PLAYING
                    self._play()
            if self.flow != PLAYING:
                return
            self.rest += chunk
            whole = len(self.rest) - len(self.rest) % BLOCK_BYTES
            for at in range(0, whole, BLOCK_BYTES):
                self._publish(self.rest[at:at + BLOCK_BYTES])
            self.rest = self.rest[whole:]

    def _play(self):
        self.media_version += 1
        self.transport = PLAYING
        self._bump()

    def _publish(self, block):
        self.recent.append(block)
        for reader in list(self.readers):
            try:
                reader.put_nowait(block)
            except queue.Full:
                self._end(reader)

    def _end(self, reader):
        self.readers.discard(reader)
        while True:
            try:
                return reader.put_nowait(None)
            except queue.Full:
                try:
                    reader.get_nowait()
                except queue.Empty:
                    pass

    def _forget_sound(self):
        self.recent.clear()
        self.rest = b''
        for reader in list(self.readers):
            self._end(reader)

    def _finish(self):
        """The phone left, or has been silent for a long time."""
        self._forget_sound()
        self.text = dict(NO_TEXT)
        self.flow = IDLE
        if self.transport != IDLE:
            self.transport = IDLE
            self._bump()

    def _watch(self):
        with self.changed:
            while not self.closed:
                silent = self.clock() - self.last_sound
                if self.flow == PLAYING and silent > PAUSE_AFTER:
                    self.flow = PAUSED
                    if self.transport == PLAYING:
                        self.transport = PAUSED
                        self._bump()
                elif self.flow == PAUSED and silent > STOP_AFTER:
                    self._finish()
                self.changed.wait(None if self.flow == IDLE else 0.25)

    # ---- what is playing
    def tell(self, value):
        """Any of PARTS. ``cover`` is a JPEG or PNG in base64, '' = none. False = not understood."""
        if not isinstance(value, dict) or any(type(part) is not PARTS.get(key) for key, part in value.items()):
            return False
        with self.changed:
            if 'cover' in value:
                self._set_cover(value['cover'])
            self.base_ms = value.get('positionMs', self._position())
            self.base_at = self.clock()
            self.length_ms = max(0, value.get('durationMs', self.length_ms))
            self.moving = value.get('playing', self.moving)
            text = {key: clean(value.get(key, old)) for key, old in self.text.items()}
            text['title'] = text['title'] or NO_TEXT['title']
            if text != self.text:
                self.text = text
                if self.transport != IDLE:
                    self._bump()
        return True

    def _set_cover(self, encoded):
        try:
            data = base64.b64decode(encoded, validate=True)
        except ValueError:
            data = b''
        kind = 'image/jpeg' if data[:3] == b'\xff\xd8\xff' else 'image/png' if data[:8] == b'\x89PNG\r\n\x1a\n' else ''
        if not kind or len(data) > MAX_COVER:
            data, kind = b'', ''
        if data and data != self.cover:
            self.cover_version += 1
        self.cover, self.cover_type = data, kind

    def _position(self):
        return self.base_ms + ((self.clock() - self.base_at) * 1000 if self.moving else 0)

    # ---- answers to the app
    def state(self, since=None, wait=0.0):
        """The state, at once when it is another one than ``since``, else after up to ``wait`` seconds."""
        end = time.monotonic() + wait
        with self.changed:
            while self.version == since and not self.closed and time.monotonic() < end:
                self.changed.wait(end - time.monotonic())
            live = self.transport != IDLE
            return {'version': self.version, 'mediaVersion': self.media_version, 'hasMedia': live, 'live': live,
                    'transportState': self.transport, **(self.text if live else dict.fromkeys(self.text, '')),
                    'volume': 100, 'mute': False,       # the phone's volume is already in the sound
                    'friendlyName': self.name,
                    'livePcmPath': '/local/cast/media?v=%d&format=pcm' % self.media_version if live else None}

    def now(self):
        with self.changed:
            return {'artVersion': self.cover_version if self.cover else 0, 'durationMs': self.length_ms,
                    'positionMs': int(min(self._position(), self.length_ms)), 'playing': self.moving}

    def art(self, version):
        with self.changed:
            if not self.cover or version != self.cover_version:
                raise Refused(404, 'No cover')
            return self.cover, self.cover_type

    def control(self, body):
        if not isinstance(body, dict) or set(body) != {'action', 'mediaVersion'} \
                or str(body['action']) not in REMOTE or type(body['mediaVersion']) is not int:
            raise Refused(400, 'Invalid music button')
        action = body['action']
        with self.changed:
            if self.transport == IDLE or body['mediaVersion'] != self.media_version:
                raise Refused(409, 'The music changed')
        reached = self.remote(action)               # may take seconds, so not under the lock
        if action in ('next', 'previous'):
            if not reached:
                raise Refused(409, 'The phone cannot be reached')
        else:                                       # the trainer obeys even when the phone does not
            with self.changed:
                if self.transport == IDLE:
                    raise Refused(409, 'The music changed')
                if action == 'play':
                    self._play()
                elif self.transport == PLAYING:
                    self.transport = PAUSED
                    self._bump()
        return self.state()

    def open(self, version):
        """A queue of sound blocks. None in it = the end."""
        with self.changed:
            if self.transport == IDLE or version != self.media_version:
                raise Refused(409, 'The music changed')
            reader = queue.Queue(READER_BLOCKS)
            for block in self.recent:
                reader.put_nowait(block)
            self.readers.add(reader)
            return reader

    # ---- the two loopback ports
    def listen(self, port, take):
        door = socket.create_server(('127.0.0.1', port), backlog=2)

        def accept():
            while not self.closed:
                try:
                    conn, _ = door.accept()
                except OSError:
                    time.sleep(0.1)
                    continue
                threading.Thread(target=take, args=(conn,), daemon=True, name=thread.name + '-in').start()
        thread = threading.Thread(target=accept, daemon=True, name='music-port-%d' % port)
        self.doors.append((door, thread))
        thread.start()

    def take_sound(self, conn):
        """One sender at a time; a new one replaces the old one."""
        with self.changed:
            old, self.sender, self.rest = self.sender, conn, b''
        if old is not None:
            shut(old)
        try:
            while chunk := conn.recv(65536):
                self.sound(chunk, conn)
        except OSError:
            pass
        with self.changed:
            if self.sender is conn:
                self.sender = None
                self._finish()
        shut(conn)

    def take_text(self, conn):
        try:
            with conn, conn.makefile('rb') as lines:
                while line := lines.readline(MAX_LINE):
                    try:
                        self.tell(json.loads(line))
                    except ValueError:
                        pass
        except OSError:
            pass

    def close(self):
        with self.changed:
            self.closed = True
            self._finish()
            self.changed.notify_all()
            sender = self.sender
        for door, _ in self.doors:
            shut(door)
        if sender is not None:
            shut(sender)
        for _, thread in self.doors:
            thread.join(2)


# ---- HTTP

def attach(server, *, pcm_port=0, meta_port=0, name=NAME):
    """Sets server.cast. Without pcm_port the app only ever sees "no phone"."""
    if meta_port and not pcm_port:
        raise ValueError('The port for what is playing needs the sound port too')
    cast = Music(name)
    try:
        if pcm_port:
            cast.listen(pcm_port, cast.take_sound)
        if meta_port:
            cast.listen(meta_port, cast.take_text)
    except OSError:
        cast.close()
        raise
    server.cast = cast
    return cast


def handles(method, path):
    return ROUTES.get(urllib.parse.urlsplit(path).path) == method


def handle(handler):
    cast = handler.server.cast
    try:
        # A web page may reach a loopback port too. The app sends no Origin and always calls 127.0.0.1.
        host = handler.headers.get('Host', '').rpartition(':')[0]
        if handler.headers.get('Origin') is not None or host != '127.0.0.1':
            raise Refused(403, 'Only the trainer app may ask')
        url = urllib.parse.urlsplit(handler.path)
        if url.path == PASS:
            _body(handler)
            value = {'token': cast.token}
        else:
            _check_pass(handler, cast)
            value = _answer(handler, cast, url.path, dict(urllib.parse.parse_qsl(url.query)))
        if value is not None:
            handler.reply(200, json.dumps(value).encode(), {})
    except Refused as error:
        handler.close_connection = True             # a body may be left unread
        handler.reply(error.status, json.dumps({'error': str(error)}).encode(), {})


def _check_pass(handler, cast):
    """The app's own pass, or a signed-in person's."""
    given = handler.headers.get('Authorization', '')
    if hmac.compare_digest(given.encode('utf-8', 'replace'), b'Bearer ' + cast.token.encode()):
        return
    if not handler.signed_in():
        raise Refused(401, 'A pass is needed')


def _body(handler):
    try:
        length = int(handler.headers.get('Content-Length', ''))
        if handler.headers.get_content_type() != 'application/json' or not 0 < length <= MAX_BODY:
            raise ValueError
        return json.loads(handler.rfile.read(length))
    except ValueError:
        raise Refused(400, 'A small JSON body is needed') from None


def _answer(handler, cast, path, query):
    if path == '/local/cast/control':
        return cast.control(_body(handler))
    if path == '/local/cast/now':
        return cast.now()
    try:
        if path == '/local/cast/state':
            wait = float(query.get('wait', 0))
            if not 0 <= wait <= LONGEST_WAIT:
                raise ValueError
            return cast.state(int(query.get('since', -1)), wait)
        version = int(query['v'])
        if path == '/local/cast/media' and query.get('format') != 'pcm':
            raise ValueError
    except (KeyError, ValueError):
        raise Refused(400, 'Invalid music request') from None
    if path == '/local/cast/art':
        data, kind = cast.art(version)
        _head(handler, kind, len(data))
        handler.wfile.write(data)
    else:
        _send_sound(handler, cast, version)
    return None


def _head(handler, kind, length=None):
    handler.send_response(200)
    handler.send_header('Content-Type', kind)
    if length is not None:
        handler.send_header('Content-Length', str(length))
    handler.send_header('Cache-Control', 'no-store')
    handler.end_headers()


def _send_sound(handler, cast, version):
    """Until the sound ends or starts anew, or the app hangs up."""
    reader = cast.open(version)
    handler.close_connection = True
    try:
        handler.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        _head(handler, PCM_TYPE)
        while True:
            try:
                blocks = [reader.get(timeout=1)]
            except queue.Empty:
                if cast.media_version != version:
                    return
                continue
            while len(blocks) < 32 and blocks[-1] is not None:      # what is waiting goes out in one write
                try:
                    blocks.append(reader.get_nowait())
                except queue.Empty:
                    break
            handler.wfile.write(b''.join(block for block in blocks if block))
            if blocks[-1] is None:
                return
    except OSError:
        pass
    finally:
        with cast.changed:
            cast.readers.discard(reader)


# ---- shairport-sync's metadata

class Metadata:
    """shairport-sync's metadata pipe (XML items, base64 data, cut anywhere) -> values for Music.tell."""
    HEAD = re.compile(rb'<item>\s*<type>([0-9a-fA-F]{8})</type>\s*<code>([0-9a-fA-F]{8})</code>')
    TEXT = {b'minm': 'title', b'asar': 'artist', b'asal': 'album'}
    FLOW = {b'pbeg': {'playing': True}, b'prsm': {'playing': True}, b'pfls': {'playing': False},
            b'pend': {'cover': '', 'durationMs': 0, 'positionMs': 0, 'playing': False}}

    def __init__(self):
        self.buffer, self.text = b'', {}

    def feed(self, data):
        self.buffer += data
        values = []
        while (start := self.buffer.find(b'<item>')) >= 0 and (end := self.buffer.find(b'</item>', start)) >= 0:
            value = self._read(self.buffer[start:end])
            self.buffer = self.buffer[end + 7:]
            if value:
                values.append(value)
        if len(self.buffer) > MAX_LINE:             # only a cover can be this large
            self.buffer = b''
            values.append({'cover': ''})
        return values

    def _read(self, item):
        head = self.HEAD.match(item)
        if not head:
            return None
        kind, code = (bytes.fromhex(part.decode()) for part in head.groups())
        start, end = item.find(b'<data encoding="base64">'), item.rfind(b'</data>')
        encoded = b''.join(item[start + 24:end].split()) if 0 <= start < end else b''
        if (kind, code) == (b'ssnc', b'PICT'):
            return {'cover': encoded.decode('ascii', 'replace')}
        try:
            data = base64.b64decode(encoded, validate=True)
        except ValueError:
            return None
        if kind == b'core':                         # a song's texts come one by one, between mdst and mden
            if code in self.TEXT:
                self.text[self.TEXT[code]] = data.decode('utf-8', 'replace')
        elif code == b'mdst':
            self.text = {}
        elif code == b'mden':
            value, self.text = self.text, {}
            return value
        elif code == b'prgr':
            return self._progress(data)
        elif code in self.FLOW:
            return self.FLOW[code]
        return None

    @staticmethod
    def _progress(data):
        """Start, current and end of the song in sound frames: 32-bit counters that wrap around."""
        try:
            start, current, end = (int(part) for part in data.decode('ascii').split('/'))
        except ValueError:
            return None
        length, at = (end - start) % (1 << 32), (current - start) % (1 << 32)
        if at > length or length > 12 * 3600 * RATE:
            length = at = 0
        return {'durationMs': length * 1000 // RATE, 'positionMs': at * 1000 // RATE}


def feed(port, source):
    with socket.create_connection(('127.0.0.1', port)) as conn:
        while chunk := source.read1(65536):
            conn.sendall(chunk)


def feed_metadata(port, path):
    parser = Metadata()
    with open(path, 'rb', buffering=0) as pipe, socket.create_connection(('127.0.0.1', port)) as conn:
        while True:
            data = pipe.read(65536)
            if not data:                            # shairport-sync is restarting
                time.sleep(0.2)
            for value in parser.feed(data):
                conn.sendall(json.dumps(value).encode() + b'\n')


def main():
    parser = argparse.ArgumentParser(description='Connect shairport-sync to the server.')
    commands = parser.add_subparsers(dest='command', required=True)
    sound = commands.add_parser('feed', help='raw sound from standard input')
    sound.add_argument('--port', type=int, default=8746)
    text = commands.add_parser('feed-metadata', help='what is playing, from the metadata pipe')
    text.add_argument('--port', type=int, default=8747)
    text.add_argument('--pipe', default='/tmp/shairport-sync-metadata')
    options = parser.parse_args()
    if options.command == 'feed':
        feed(options.port, sys.stdin.buffer)
    else:
        feed_metadata(options.port, options.pipe)


if __name__ == '__main__':
    main()
