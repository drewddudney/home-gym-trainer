"""AirPlay 2 speaker on the server, relayed to the trainer. Python 3.11, standard library only.

phone --AirPlay 2--> shairport-sync (started from here) --sound + metadata--> this relay --one TCP link--> the trainer

The trainer opens the link (homegym_airplay_service.py). Every frame: 1 type byte, 4 bytes length (big-endian), payload.
   to the trainer:    P  raw sound     M  one metadata item, as shairport-sync wrote it
                      C  answer to a button {id, ok, via, status}
   from the trainer:  C  button {id, action}
   both ways:         H  heartbeat     S  who I am
Only the addresses in --allow may connect, and the newest link replaces the older one. A link that is silent for 10 s is
closed. A new link first gets the current song: texts, cover, position, playing or not.

shairport-sync runs only while the trainer is connected, and a short while longer. So the phone never offers a speaker
that plays into nothing.

Buttons go through shairport-sync's D-Bus remote control. If that call fails, the relay asks the phone directly (DACP).
The sound, the phone's remote-control token and song names are never logged.
"""
import argparse
import base64
import calendar
import collections
import datetime
import http.client
import json
import os
import plistlib
import re
import signal
import socket
import struct
import subprocess
import sys
import threading
import time

HEAD = struct.Struct('>cI')
RATE = 44100
QUEUE_MAX = 4 * RATE * 4         # 4 s of sound may wait for a slow link before the oldest is dropped
HEARTBEAT = 2.0
LINK_TIMEOUT = 10.0
ITEM_MAX = 6 * 1024 * 1024       # one metadata item (a cover is a few hundred KB of base64)
IDLE_WAIT, MUSIC_WAIT = 20.0, 60.0    # the speaker stays this long after the link is lost, without and with music
MUSIC_WINDOW = 10.0              # "with music" = sound this recently
ITEM_HEAD = re.compile(rb'<item><type>([0-9a-f]{8})</type><code>([0-9a-f]{8})</code><length>(\d{1,8})</length>')
DATA_RE = re.compile(rb'<data encoding="base64">\s*([A-Za-z0-9+/=\s]*?)\s*</data>', re.S)
METHODS = {'next': 'Next', 'previous': 'Previous', 'play': 'Play', 'pause': 'Pause'}
DACP_COMMANDS = {'next': 'nextitem', 'previous': 'previtem', 'pause': 'pause', 'play': 'play'}
REMOTE_CONTROL = 'org.gnome.ShairportSync.RemoteControl'
DBUS_CALL = ['dbus-send', '--system', '--print-reply', '--reply-timeout=2000', '--dest=org.gnome.ShairportSync',
             '/org/gnome/ShairportSync']
SAFE = re.compile(r'[^A-Za-z0-9._:=/-]')

_log_lock = threading.Lock()


def log(message):
    with _log_lock:
        sys.stderr.write(message + '\n')
        sys.stderr.flush()


def safe(text, limit=80):
    return SAFE.sub('_', str(text))[:limit]


# ---- shairport-sync's metadata

def item(kind, code, data=b''):
    """One item in shairport-sync's pipe format."""
    head = b'<item><type>%s</type><code>%s</code><length>%d</length>' % (kind.hex().encode(), code.hex().encode(),
                                                                         len(data))
    if data:
        head += b'\n<data encoding="base64">\n' + base64.b64encode(data) + b'</data>'
    return head + b'</item>\n'


class ItemSplitter:
    """shairport-sync's metadata pipe bytes -> whole items (type, code, raw bytes). Partial items wait for the rest."""

    def __init__(self):
        self.buffer = b''

    def feed(self, data):
        self.buffer += data
        out = []
        while True:
            start = self.buffer.find(b'<item>')
            if start < 0:
                self.buffer = self.buffer[-5:]
                return out
            end = self.buffer.find(b'</item>', start)
            if end < 0:
                self.buffer = self.buffer[start:]
                if len(self.buffer) > ITEM_MAX:
                    self.buffer = b''
                return out
            stop = end + 7
            if self.buffer[stop:stop + 1] == b'\n':
                stop += 1
            raw, self.buffer = self.buffer[start:stop], self.buffer[stop:]
            match = ITEM_HEAD.match(raw)
            if match and len(raw) <= ITEM_MAX:
                out.append((bytes.fromhex(match.group(1).decode()), bytes.fromhex(match.group(2).decode()), raw))


def payload_of(raw):
    match = DATA_RE.search(raw)
    if not match:
        return b''
    try:
        return base64.b64decode(b''.join(match.group(1).split()), validate=True)
    except ValueError:
        return b''


class MetaCache:
    """What a newly connected trainer needs to know about the song, and the phone's own remote-control fields."""

    def __init__(self, clock=time.monotonic):
        self.lock = threading.Lock()
        self.clock = clock
        self.track = []
        self.pending, self.pending_bytes = None, 0
        self.picture = b''
        self.progress = None           # (start, current, end) in sound frames
        self.flowing = False
        self.flow_since = 0.0
        self.flowed = 0.0              # seconds of music since the last position
        self.dacp = {}

    def update(self, kind, code, raw):
        with self.lock:
            now = self.clock()
            if kind == b'core':
                if self.pending is not None:
                    self.pending_bytes += len(raw)
                    if self.pending_bytes <= ITEM_MAX // 2 and len(self.pending) < 512:
                        self.pending.append(raw)
                    else:                                   # no song has this much text
                        self.pending = None
            elif kind != b'ssnc':
                return
            elif code == b'mdst':
                self.pending, self.pending_bytes = [raw], len(raw)
            elif code == b'mden':
                if self.pending is not None:
                    self.track = self.pending + [raw]
                self.pending = None
            elif code == b'PICT':
                self.picture = raw
            elif code == b'prgr':
                try:
                    start, current, end = (int(part) for part in payload_of(raw).decode('ascii').split('/'))
                    self.progress = start, current, end
                except ValueError:
                    self.progress = None
                self.flow_since, self.flowed = now, 0.0
            elif code in (b'pbeg', b'prsm'):
                if not self.flowing:
                    self.flowing, self.flow_since = True, now
            elif code == b'pfls':
                if self.flowing:
                    self.flowed += now - self.flow_since
                self.flowing = False
            elif code == b'pend':
                self.track, self.pending, self.picture, self.progress = [], None, b'', None
                self.flowing, self.flowed = False, 0.0
                self.dacp = {}
            elif code in (b'daid', b'acre', b'clip'):
                self.dacp[code.decode()] = payload_of(raw).decode('ascii', 'replace').strip()

    def replay(self):
        with self.lock:
            out = list(self.track)
            if self.picture:
                out.append(self.picture)
            if self.progress:
                start, current, end = self.progress
                flowed = self.flowed + ((self.clock() - self.flow_since) if self.flowing else 0.0)
                moved = (current + int(flowed * RATE)) % (1 << 32)
                out.append(item(b'ssnc', b'prgr', ('%d/%d/%d' % (start, moved, end)).encode()))
            if self.flowing:
                out.append(item(b'ssnc', b'prsm'))
            return out

    def dacp_fields(self):
        with self.lock:
            return dict(self.dacp)


class NowPlaying:
    """With AirPlay 2 the phone sends a property list (item "copl"). shairport-sync turns it into texts and a cover, but
    writes no position. This makes that item, "prgr" = start/current/end in sound frames, from the same list."""

    def __init__(self, wall=time.time):
        self.info = {}
        self.wall = wall

    @staticmethod
    def _merge(base, changes):
        for key, value in changes.items():
            if isinstance(value, dict) and isinstance(base.get(key), dict):
                NowPlaying._merge(base[key], value)
            else:
                base[key] = value

    def feed(self, raw_item):
        try:
            command = plistlib.loads(payload_of(raw_item))
        except Exception:   # a damaged list raises all sorts of errors; then there is no position
            return None
        if not isinstance(command, dict) or command.get('type') != 'updateMRNowPlayingInfo':
            return None
        params = command.get('params')
        if (not isinstance(params, dict) or params.get('type') != 'npi-text'
                or not isinstance(params.get('params'), dict)):
            return None
        if params.get('mergePolicy') == 'replace':
            self.info = {}
        self._merge(self.info, params['params'])
        duration = self.info.get('kMRMediaRemoteNowPlayingInfoDuration')
        elapsed = self.info.get('kMRMediaRemoteNowPlayingInfoElapsedTime')
        if (not isinstance(duration, (int, float)) or not isinstance(elapsed, (int, float))
                or not 0 < duration < 12 * 3600):
            return None
        rate = self.info.get('kMRMediaRemoteNowPlayingInfoPlaybackRate')
        stamp = self.info.get('kMRMediaRemoteNowPlayingInfoTimestamp')
        if isinstance(rate, (int, float)) and rate > 0 and isinstance(stamp, datetime.datetime):
            since = self.wall() - calendar.timegm(stamp.utctimetuple()) - stamp.microsecond / 1e6
            if 0 <= since <= 60:          # the clocks of phone and server agree well enough
                elapsed += since * rate
        elapsed = min(max(0.0, float(elapsed)), float(duration))
        return item(b'ssnc', b'prgr', ('0/%d/%d' % (int(elapsed * RATE), int(duration * RATE))).encode())

    def clear(self):
        self.info = {}


# ---- the link to the trainer

class Link:
    def __init__(self, sock, peer, relay):
        self.sock, self.peer, self.relay = sock, peer, relay
        self.cond = threading.Condition()
        self.queue = collections.deque()
        self.queued_audio = self.queued_meta = 0
        self.closed = threading.Event()
        self.since = self.rx_at = time.monotonic()
        self.sent = self.dropped = 0            # bytes of sound
        self.reason = ''

    def start(self):
        for target, name in ((self._writer, 'link-out'), (self._reader, 'link-in'), (self._beat, 'link-beat')):
            threading.Thread(target=target, daemon=True, name=name).start()
        return self

    def send(self, kind, payload, droppable=False):
        with self.cond:
            if self.closed.is_set():
                return
            if droppable or (self.queued_meta + len(payload) <= 2 * ITEM_MAX and len(self.queue) < 4096):
                self._enqueue(kind, payload, droppable)
                return
        # Better a new link with the current song than a skipped pause or an endless row of covers.
        self.close('metadata-backlog')          # not under our lock: close takes the relay's lock

    def _enqueue(self, kind, payload, droppable):
        self.queue.append((kind, payload, droppable))
        # Only sound may be dropped. A cover can be larger than the whole budget for sound, so it does not count there.
        if droppable:
            self.queued_audio += len(payload)
        else:
            self.queued_meta += len(payload)
        while self.queued_audio > QUEUE_MAX:
            at = next(n for n, frame in enumerate(self.queue) if frame[2])
            size = len(self.queue[at][1])
            del self.queue[at]
            self.queued_audio -= size
            self.dropped += size
        self.cond.notify()

    def close(self, reason):
        if self.closed.is_set():
            return
        self.reason = self.reason or reason
        self.closed.set()
        with self.cond:
            self.cond.notify_all()
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass
        self.relay.link_closed(self)

    def _writer(self):
        try:
            while not self.closed.is_set():
                with self.cond:
                    while not self.queue and not self.closed.is_set():
                        self.cond.wait(1.0)
                    batch, size = [], 0
                    while self.queue and size < 65536:
                        kind, payload, droppable = self.queue.popleft()
                        if droppable:
                            self.queued_audio -= len(payload)
                            self.sent += len(payload)
                        else:
                            self.queued_meta -= len(payload)
                        batch.append(HEAD.pack(kind, len(payload)) + payload)
                        size += len(payload) + HEAD.size
                if batch:
                    self.sock.sendall(b''.join(batch))
        except OSError as error:
            self.close('send-%s' % type(error).__name__)

    def _recv(self, n):
        data = b''
        while len(data) < n:
            chunk = self.sock.recv(n - len(data))
            if not chunk:
                raise EOFError
            data += chunk
        return data

    def _reader(self):
        try:
            while not self.closed.is_set():
                kind, length = HEAD.unpack(self._recv(HEAD.size))
                if length > 65536:
                    raise ValueError('frame too long')
                payload = self._recv(length)
                self.rx_at = time.monotonic()
                if kind == b'C':
                    threading.Thread(target=self.relay.control, args=(self, json.loads(payload)), daemon=True,
                                     name='control').start()
                elif kind == b'S':
                    log('LINK_HELLO peer=%s %s' % (self.peer, safe(payload.decode('utf-8', 'replace'))))
                elif kind != b'H':
                    raise ValueError('unknown frame')
        except EOFError:
            self.close('peer-closed')
        except (OSError, ValueError, struct.error) as error:
            self.close('recv-%s' % type(error).__name__)

    def _beat(self):
        while not self.closed.wait(HEARTBEAT):
            if time.monotonic() - self.rx_at > LINK_TIMEOUT:
                self.close('silent')
                return
            self.send(b'H', b'')


# ---- the relay

class Relay:
    def __init__(self, args, clock=time.monotonic):
        self.args, self.clock = args, clock
        self.allow = {a.strip() for a in args.allow.split(',') if a.strip()}
        self.lock = threading.RLock()
        self.link = None
        self.link_lost_at = None
        self.music_at_loss = False
        self.cache = MetaCache(clock)
        self.splitter = ItemSplitter()
        self.playing = NowPlaying()
        self.proc = None
        self.restart_at = 0.0
        self.offered = False
        self.last_pcm = -1e9
        self.stop = threading.Event()
        self.server = None
        self.fifo = os.path.join(args.run_dir, 'metadata')

    # ---- shairport-sync
    def wanted(self):
        with self.lock:
            if self.link is not None:
                return True
            if self.link_lost_at is None:
                return False
            return self.clock() - self.link_lost_at < (MUSIC_WAIT if self.music_at_loss else IDLE_WAIT)

    def start_receiver(self):
        command = [self.args.shairport, '-c', self.args.config, '-a', self.args.name]
        self.proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, stdin=subprocess.DEVNULL)
        log('RECEIVER_STARTED pid=%d name=%s' % (self.proc.pid, self.args.name))
        threading.Thread(target=self._pcm, args=(self.proc,), daemon=True, name='pcm').start()
        threading.Thread(target=self._stderr, args=(self.proc,), daemon=True, name='receiver-log').start()

    def stop_receiver(self, why):
        proc, self.proc = self.proc, None
        if proc is None:
            return
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(5)
        log('RECEIVER_STOPPED why=%s code=%s' % (why, proc.returncode))

    def supervise(self):
        while not self.stop.wait(0.5):
            want = self.wanted()
            if want != self.offered:
                self.offered = want
                log('SPEAKER %s' % ('offered' if want else 'hidden'))
            if self.proc is not None and self.proc.poll() is not None:
                log('RECEIVER_EXITED code=%s' % self.proc.returncode)
                self.proc = None
                self.restart_at = self.clock() + 3.0
            if want and self.proc is None and self.clock() >= self.restart_at:
                try:
                    self.start_receiver()
                except OSError as error:
                    log('RECEIVER_START_FAILED %s' % type(error).__name__)
                    self.restart_at = self.clock() + 10.0
            elif not want and self.proc is not None:
                self.stop_receiver('no-trainer')

    def _pcm(self, proc):
        tail = b''
        while True:
            try:
                chunk = proc.stdout.read1(65536)
            except (OSError, ValueError):
                break
            if not chunk:
                break
            # Only whole stereo frames go on. A dropped piece must never swap left and right or turn sound into noise.
            chunk = tail + chunk
            whole = len(chunk) // 4 * 4
            chunk, tail = chunk[:whole], chunk[whole:]
            if chunk.strip(b'\x00'):
                self.last_pcm = self.clock()
            link = self.link
            if link is not None and chunk:
                link.send(b'P', chunk, droppable=True)

    def _stderr(self, proc):
        last, repeats = None, 0
        for raw in iter(proc.stderr.readline, b''):
            line = raw.decode('utf-8', 'replace').rstrip()[:300]
            if line == last:            # one bad sender can print the same line hundreds of times a second
                repeats += 1
                if repeats % 1000 == 0:
                    log('receiver: (last line repeated %d times so far)' % repeats)
                continue
            if repeats:
                log('receiver: (last line repeated %d times)' % repeats)
            last, repeats = line, 0
            log('receiver: ' + line)

    def metadata(self):
        """The pipe is held open for reading and writing: shairport-sync always finds a reader, and reads never end."""
        fd = os.open(self.fifo, os.O_RDWR)
        while not self.stop.is_set():
            data = os.read(fd, 65536)
            for kind, code, raw in self.splitter.feed(data):
                if kind == b'ssnc' and code == b'copl':
                    raw = self.playing.feed(raw)      # the list can be large; the trainer needs only the position
                    if raw is None:
                        continue
                    code = b'prgr'
                elif kind == b'ssnc' and code == b'pend':
                    self.playing.clear()
                with self.lock:   # a link coming up gets the replay first, then every later item, in order
                    self.cache.update(kind, code, raw)
                    link = self.link
                    if link is not None:
                        link.send(b'M', raw)

    # ---- links
    def serve(self):
        host, port = self.args.listen.rsplit(':', 1)
        self.server = server = socket.create_server((host, int(port)), backlog=4)
        log('RELAY_READY listen=%s allow=%s name=%s' % (self.args.listen, ','.join(sorted(self.allow)), self.args.name))
        refused_at = -1e9
        while not self.stop.is_set():
            try:
                sock, addr = server.accept()
            except OSError:
                if self.stop.is_set():
                    return
                time.sleep(0.2)
                continue
            if addr[0] not in self.allow:
                if self.clock() - refused_at > 60:
                    log('LINK_REFUSED peer=%s' % addr[0])
                    refused_at = self.clock()
                sock.close()
                continue
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            sock.settimeout(LINK_TIMEOUT + 5)
            link = Link(sock, addr[0], self)
            with self.lock:
                old, self.link = self.link, link
                self.link_lost_at = None
                if old is not None:
                    old.close('replaced')
                log('LINK_UP peer=%s receiver=%s' % (addr[0], 'running' if self.proc is not None else 'starting'))
                link.start()
                link.send(b'S', json.dumps({'name': self.args.name}).encode())
                for raw in self.cache.replay():
                    link.send(b'M', raw)

    def link_closed(self, link):
        with self.lock:
            if self.link is not link:
                return
            self.link = None
            self.link_lost_at = self.clock()
            self.music_at_loss = self.link_lost_at - self.last_pcm < MUSIC_WINDOW
        log('LINK_DOWN peer=%s reason=%s secs=%d pcmSent=%d dropped=%d music=%s' % (
            link.peer, link.reason, int(time.monotonic() - link.since), link.sent, link.dropped,
            'yes' if self.music_at_loss else 'no'))

    # ---- buttons
    def control(self, link, request):
        try:
            ident, action = int(request.get('id')), request.get('action')
        except (TypeError, ValueError, AttributeError):
            return
        if action not in METHODS:
            ok, via, status = False, 'none', 'bad-action'
        else:
            ok, via, status = self.dbus(action)
            if not ok:
                ok, dacp_status = self.dacp(action)
                via, status = 'dacp', '%s/dbus=%s' % (dacp_status, status)
        log('CONTROL action=%s via=%s status=%s' % (safe(action), via, safe(status)))
        link.send(b'C', json.dumps({'id': ident, 'ok': ok, 'via': via, 'status': safe(status)}).encode())

    def dbus(self, action):
        """shairport-sync has two ways to the phone. "Available" tells about one of them only, so it is just logged."""
        try:
            result = subprocess.run(DBUS_CALL + [REMOTE_CONTROL + '.' + METHODS[action]],
                                    capture_output=True, timeout=3)
            if result.returncode != 0:
                return False, 'dbus', 'error:' + safe(result.stderr.decode('utf-8', 'replace').split('\n')[0], 60)
            available = subprocess.run(DBUS_CALL + ['org.freedesktop.DBus.Properties.Get', 'string:' + REMOTE_CONTROL,
                                                    'string:Available'], capture_output=True, timeout=3)
        except (OSError, subprocess.TimeoutExpired) as error:
            return False, 'dbus', type(error).__name__
        dacp = 'yes' if b'boolean true' in available.stdout else 'no' if b'boolean false' in available.stdout else '?'
        return True, 'dbus', 'ok/dacp=' + dacp

    def dacp(self, action):
        fields = self.cache.dacp_fields()
        dacp_id, remote, client = fields.get('daid'), fields.get('acre'), fields.get('clip')
        if not (dacp_id and remote and client):
            return False, 'no-dacp-fields'
        port = mdns_srv_port('iTunes_Ctrl_%s._dacp._tcp.local' % dacp_id)
        if not port:
            return False, 'dacp-port-not-found'
        if client.lower().startswith('fe80') and '%' not in client:
            client += '%' + self.args.interface     # such an address is only valid together with an interface
        try:
            conn = http.client.HTTPConnection(client, port, timeout=3)
            conn.request('GET', '/ctrl-int/1/' + DACP_COMMANDS[action], headers={'Active-Remote': remote})
            status = conn.getresponse().status
            conn.close()
        except (OSError, http.client.HTTPException) as error:
            return False, 'dacp-' + type(error).__name__
        return status in (200, 204), 'http-%d' % status

    def run(self):
        if not os.path.exists(self.fifo):   # before shairport-sync can start
            os.mkfifo(self.fifo, 0o600)
        threading.Thread(target=self.metadata, daemon=True, name='metadata').start()
        threading.Thread(target=self.supervise, daemon=True, name='supervise').start()
        try:
            self.serve()
        finally:
            self.shutdown()

    def shutdown(self):
        self.stop.set()
        if self.server is not None:
            self.server.close()
        link = self.link
        if link is not None:
            link.close('shutdown')
        self.stop_receiver('shutdown')


# ---- the port of the phone's remote control (mDNS)

def _dns_name(data, at):
    labels, jumped, end = [], False, at
    for _ in range(64):
        length = data[at]
        if length & 0xC0 == 0xC0:
            if not jumped:
                end = at + 2
            at, jumped = ((length & 0x3F) << 8) | data[at + 1], True
            continue
        if length == 0:
            return '.'.join(labels), (end if jumped else at + 1)
        labels.append(data[at + 1:at + 1 + length].decode('utf-8', 'replace'))
        at += 1 + length
    raise ValueError('bad name')


def _srv_port(data, name):
    if not struct.unpack('>H', data[2:4])[0] & 0x8000:
        return None
    counts = struct.unpack('>HHHH', data[4:12])
    at = 12
    for _ in range(counts[0]):
        _, at = _dns_name(data, at)
        at += 4
    for _ in range(counts[1] + counts[2] + counts[3]):
        rname, at = _dns_name(data, at)
        rtype, _, _, rdlen = struct.unpack('>HHIH', data[at:at + 10])
        at += 10
        if rtype == 33 and rname.lower() == name.lower():
            return struct.unpack('>HHH', data[at:at + 6])[2]
        at += rdlen
    return None


def mdns_srv_port(name, timeout=2.0):
    """Asked from a port of our own, so the phone answers us directly. Port 5353 belongs to avahi-daemon."""
    question = b''.join(bytes([len(p)]) + p.encode() for p in name.split('.')) + b'\x00' + struct.pack('>HH', 33, 1)
    packet = struct.pack('>HHHHHH', 0x1d1d, 0, 1, 0, 0, 0) + question
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.settimeout(0.25)
        deadline, resend = time.time() + timeout, 0.0
        while time.time() < deadline:
            if time.time() >= resend:
                sock.sendto(packet, ('224.0.0.251', 5353))
                resend = time.time() + 1.0
            try:
                data, _ = sock.recvfrom(9000)
            except socket.timeout:
                continue
            try:
                port = _srv_port(data, name)
            except (ValueError, IndexError, struct.error):
                continue
            if port:
                return port
        return None
    except OSError as error:
        log('MDNS_QUERY_FAILED %s' % type(error).__name__)
        return None
    finally:
        sock.close()


def parse_args(argv=None):
    p = argparse.ArgumentParser(description='AirPlay 2 speaker on this computer, relayed to the trainer.')
    p.add_argument('--shairport', default='/opt/homegym-airplay/bin/shairport-sync')
    p.add_argument('--config', default='/opt/homegym-airplay/etc/shairport-sync.conf')
    p.add_argument('--run-dir', default='/run/homegym-airplay')
    p.add_argument('--listen', default='0.0.0.0:8766')
    p.add_argument('--name', default='Home Gym', help='the speaker name on the phone')
    p.add_argument('--allow', required=True, help="the trainer's address; several with commas")
    p.add_argument('--interface', default='eth0', help='network interface that leads to the phone')
    a = p.parse_args(argv)
    if not a.name.strip() or not a.allow.strip(' ,'):
        p.error("the speaker name and the trainer's address must not be empty")
    return a


def main():
    relay = Relay(parse_args())
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    relay.run()


if __name__ == '__main__':
    main()
