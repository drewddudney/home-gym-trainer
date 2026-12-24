"""The whole way of the music on one computer: a stand-in for shairport-sync, the real relay, the real trainer service,
and the HTTP answers the trainer app reads. Loopback only.

    python3.11 -B extras/airplay/test_airplay.py
"""
import http.client
import json
import os
from pathlib import Path
import plistlib
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
for folder in (HERE / 'server', HERE / 'trainer', HERE.parents[1] / 'server/gym'):
    sys.path.insert(0, str(folder))
import airplay2_relay as relay_module
import homegym_airplay_service as service

# Writes numbered stereo frames at the speed of music, in pieces that cut frames in two, until it is stopped.
RECEIVER = '''#!%s
import sys, time
open(%r, 'a').write(sys.argv[sys.argv.index('-a') + 1] + '\\n')
frame, began, rest = 1, time.monotonic(), b''
while True:
    until = int((time.monotonic() - began + .5) * 44100)
    rest += b''.join(n.to_bytes(4, 'little') for n in range(frame, until))
    frame = max(frame, until)
    whole = len(rest) // 1001 * 1001
    sys.stdout.buffer.write(rest[:whole]); sys.stdout.buffer.flush()
    rest = rest[whole:]
    time.sleep(.03)
'''


def text(code, value):
    return relay_module.item(b'core', code, value.encode())


class AirPlayTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.started = self.folder / 'started'
        receiver = self.folder / 'receiver'
        receiver.write_text(RECEIVER % (sys.executable, str(self.started)))
        receiver.chmod(0o700)
        service._log_path = str(self.folder / 'service.log')
        self.lines = []
        logs = patch.object(relay_module, 'log', self.lines.append)
        logs.start()
        self.addCleanup(logs.stop)
        self.relay = relay_module.Relay(relay_module.parse_args(
            ['--shairport', str(receiver), '--run-dir', str(self.folder), '--listen', '127.0.0.1:0',
             '--name', 'Test Gym', '--allow', '127.0.0.1']))
        thread = threading.Thread(target=self.relay.run, daemon=True)
        thread.start()
        self.until(lambda: self.relay.server)
        self.addCleanup(self.relay.shutdown)
        self.stop = threading.Event()
        self.addCleanup(self.stop.set)

    def until(self, check, seconds=10):
        end = time.monotonic() + seconds
        while not (value := check()):
            self.assertLess(time.monotonic(), end, (self.lines, self.log()))
            time.sleep(0.02)
        return value

    def log(self):
        path = self.folder / 'service.log'
        return path.read_text() if path.exists() else ''

    def ask(self, path, body=None):
        conn = http.client.HTTPConnection('127.0.0.1', self.port, timeout=15)
        self.addCleanup(conn.close)
        headers = {'Authorization': 'Bearer ' + self.token} if self.token else {}
        if body is not None:
            headers['Content-Type'] = 'application/json'
        conn.request('GET' if body is None else 'POST', path, None if body is None else json.dumps(body), headers)
        return conn.getresponse()

    def json(self, path, body=None):
        return json.loads(self.ask(path, body).read())

    def from_phone(self, *items):
        with open(self.folder / 'metadata', 'wb', buffering=0) as pipe:
            pipe.write(b''.join(items))

    def test_the_whole_way(self):
        time.sleep(1.2)
        self.assertFalse(self.started.exists())                     # no trainer, no speaker
        server = service.serve('127.0.0.1', self.relay.server.getsockname()[1], 'Test Gym', 0, self.stop)
        self.addCleanup(server.server_close)
        self.addCleanup(server.cast.close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True).start()
        self.port, self.token = server.server_port, None
        self.assertEqual(401, self.ask('/local/cast/state').status)
        self.token = self.json('/v6/api/users/authenticate', {'kid': 'LOCAL_PC_ONLY'})['token']
        idle = self.json('/local/cast/state?since=-1&wait=0')
        self.assertEqual(('Test Gym', False), (idle['friendlyName'], idle['live']))
        self.until(self.started.exists)
        self.assertEqual('Test Gym\n', self.started.read_text())

        began = time.monotonic()
        state = self.json('/local/cast/state?since=%d&wait=20' % idle['version'])
        self.assertEqual('PLAYING', state['transportState'])
        self.assertTrue(1 < time.monotonic() - began < 5)           # the jitter buffer filled first
        sound = self.ask(state['livePcmPath'])
        self.assertTrue(sound.headers['Content-Type'].startswith('audio/'))
        self.check_sound(sound, seconds=2)

        song = {'kMRMediaRemoteNowPlayingInfoDuration': 200.0, 'kMRMediaRemoteNowPlayingInfoElapsedTime': 50.0}
        cover = b'\xff\xd8\xff' + os.urandom(200000)
        self.from_phone(relay_module.item(b'ssnc', b'mdst'), text(b'minm', 'Song'), text(b'asar', 'Band'),
                        relay_module.item(b'ssnc', b'mden'), relay_module.item(b'ssnc', b'prsm'),
                        relay_module.item(b'ssnc', b'copl', plistlib.dumps({
                            'type': 'updateMRNowPlayingInfo', 'params': {
                                'type': 'npi-text', 'mergePolicy': 'replace', 'params': song}})))
        self.from_phone(relay_module.item(b'ssnc', b'PICT', cover))
        now = self.until(lambda: (n := self.json('/local/cast/now'))['artVersion'] and n)
        self.assertEqual((200000, True), (now['durationMs'], now['playing']))
        self.assertTrue(50000 <= now['positionMs'] < 53000, now)
        self.assertEqual(cover, self.ask('/local/cast/art?v=%d' % now['artVersion']).read())
        self.assertEqual(('Song', 'Band'), tuple(self.json('/local/cast/state')[key] for key in ('title', 'artist')))

        button = {'action': 'next', 'mediaVersion': state['mediaVersion']}
        done = subprocess.CompletedProcess([], 0, b'boolean true', b'')
        with patch.object(subprocess, 'run', return_value=done) as run:
            self.assertEqual(200, self.ask('/local/cast/control', button).status)
            self.assertEqual('org.gnome.ShairportSync.RemoteControl.Next', run.call_args_list[0].args[0][-1])
        with patch.object(subprocess, 'run', return_value=subprocess.CompletedProcess([], 1, b'', b'no')):
            self.assertEqual(409, self.ask('/local/cast/control', button).status)

        self.relay.link.close('test')                               # the Wi-Fi was away
        self.until(lambda: self.log().count('LINK_UP') == 2)
        state = self.until(lambda: (s := self.json('/local/cast/state'))['live'] and s)
        self.check_sound(self.ask(state['livePcmPath']), seconds=4, gaps=1)     # the cushion first, then new sound
        self.until(lambda: self.json('/local/cast/now')['playing'])     # the relay told it again

        self.relay.proc.send_signal(19 if sys.platform != 'darwin' else 17)     # SIGSTOP: the phone pauses
        self.from_phone(relay_module.item(b'ssnc', b'pfls'))
        self.until(lambda: self.json('/local/cast/state')['transportState'] == 'PAUSED_PLAYBACK', 5)
        self.relay.proc.kill()
        self.assertNotIn('Song', self.log() + ''.join(self.lines))

    def check_sound(self, sound, seconds, gaps=0):
        """Every number once and in order. Lost sound is one jump ahead, a frame cut in two a jump every time."""
        data = sound.read(int(44100 * seconds) * 4)
        numbers = [int.from_bytes(data[at:at + 4], 'little') for at in range(0, len(data), 4)]
        jumps = [(a, b) for a, b in zip(numbers, numbers[1:]) if b != a + 1]
        self.assertEqual(gaps, len(jumps), jumps[:5])
        self.assertTrue(all(b > a for a, b in jumps), jumps[:5])

    def test_strangers_are_sent_away(self):
        self.relay.allow = {'192.0.2.1'}
        conn = service.socket.create_connection(self.relay.server.getsockname(), timeout=5)
        self.addCleanup(conn.close)
        self.assertEqual(b'', conn.recv(1))
        self.assertIsNone(self.relay.link)

    def test_covers_never_push_out_the_sound_and_never_pile_up(self):
        closed = []
        link = relay_module.Link(service.socket.socket(), 'trainer', type('Relay', (), {'link_closed': closed.append}))
        for _ in range(4):
            link.send(b'P', bytes(4 * 44100), droppable=True)
        link.send(b'M', bytes(5 * 1024 * 1024))
        self.assertEqual(0, link.dropped)
        link.send(b'P', bytes(4 * 44100), droppable=True)
        self.assertEqual(4 * 44100, link.dropped)
        for _ in range(3):
            link.send(b'M', bytes(5 * 1024 * 1024))
        self.assertEqual('metadata-backlog', link.reason)
        self.assertEqual([link], closed)


if __name__ == '__main__':
    unittest.main()
