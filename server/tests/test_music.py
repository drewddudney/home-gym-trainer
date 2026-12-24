"""The music part as the trainer app uses it, over real HTTP and the two real loopback ports. No speaker, no phone."""
import base64
import http.client
import http.server
import io
import json
import socket
import subprocess
import threading
import time
import unittest
from unittest.mock import patch

from gym import music

JPEG = b'\xff\xd8\xff' + bytes(range(256)) * 900
PNG = b'\x89PNG\r\n\x1a\n' + b'picture'
TONE = b'\x01\x02\x03\x04' * 441            # 10 ms


def free_port():
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        return probe.getsockname()[1]


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def do_GET(self):
        if music.handles(self.command, self.path):
            music.handle(self)
        else:
            self.reply(404, b'{}', {})
    do_POST = do_GET

    def reply(self, status, raw, headers):
        self.send_response(status)
        for name, value in {'Content-Type': 'application/json', 'Content-Length': str(len(raw)), **headers}.items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(raw)

    def signed_in(self):
        return self.headers.get('Authorization') == 'Bearer a-person'

    def log_message(self, *args):
        pass


def item(kind, code, data=b''):
    """One entry of shairport-sync's metadata pipe."""
    head = '<item><type>%s</type><code>%s</code><length>%d</length>' % (kind.encode().hex(), code.encode().hex(),
                                                                        len(data))
    body = '\n<data encoding="base64">\n%s</data>' % base64.b64encode(data).decode() if data else ''
    return (head + body + '</item>\n').encode()


class MusicTests(unittest.TestCase):
    def setUp(self):
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.server.daemon_threads = True
        self.port = self.server.server_port
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.token = None

    def attach(self, **options):
        cast = music.attach(self.server, **options)
        self.addCleanup(cast.close)
        self.assertIs(cast, self.server.cast)
        code, answer = self.ask('/v6/api/users/authenticate', {'kid': 'LOCAL_PC_ONLY', 'timestamp': '',
                                                               'hmac': 'home-gym-music', 'authID': 'home-gym-music'})
        self.assertEqual(200, code)
        self.token = answer['token']
        return cast

    def live(self):
        self.pcm, self.meta = free_port(), free_port()
        cast = self.attach(pcm_port=self.pcm, meta_port=self.meta)
        self.phone = self.sender()
        return cast

    def sender(self, port=None):
        conn = socket.create_connection(('127.0.0.1', port or self.pcm), timeout=5)
        self.addCleanup(conn.close)
        return conn

    def open(self, path, body=None, token=None, **headers):
        conn = http.client.HTTPConnection('127.0.0.1', self.port, timeout=10)
        self.addCleanup(conn.close)
        if token or self.token:
            headers['Authorization'] = 'Bearer ' + (token or self.token)
        if body is not None:
            headers['Content-Type'] = 'application/json'
        conn.request('GET' if body is None else 'POST', path, None if body is None else json.dumps(body), headers)
        return conn.getresponse()

    def ask(self, path, body=None, **options):
        answer = self.open(path, body, **options)
        return answer.status, json.loads(answer.read())

    def state(self, since=-1, wait=0):
        code, answer = self.ask('/local/cast/state?since=%d&wait=%d' % (since, wait))
        self.assertEqual(200, code)
        return answer

    def until(self, wanted, seconds=5):
        state, end = self.state(), time.monotonic() + seconds
        while not all(state[key] == value for key, value in wanted.items()):
            self.assertLess(time.monotonic(), end, (wanted, state))
            state = self.state(state['version'], 1)
        return state

    def press(self, action, version):
        return self.ask('/local/cast/control', {'action': action, 'mediaVersion': version})[0]

    def test_without_a_speaker_the_app_sees_no_phone(self):
        self.attach()
        state = self.state()
        self.assertEqual(('NO_MEDIA_PRESENT', False, False, 100, False, '', None, 'Home Gym'),
                         tuple(state[key] for key in ('transportState', 'hasMedia', 'live', 'volume', 'mute', 'title',
                                                      'livePcmPath', 'friendlyName')))
        began = time.monotonic()
        self.assertEqual(state, self.state(state['version'], 1))        # nothing new: the full wait
        self.assertGreater(time.monotonic() - began, 0.9)
        self.assertEqual({'artVersion': 0, 'durationMs': 0, 'positionMs': 0, 'playing': False},
                         self.ask('/local/cast/now')[1])
        self.assertEqual(409, self.press('play', state['mediaVersion']))
        self.assertEqual(409, self.ask('/local/cast/media?v=0&format=pcm')[0])
        self.assertEqual(404, self.ask('/local/cast/art?v=0')[0])
        self.assertEqual(400, self.ask('/local/cast/state?wait=99')[0])
        self.assertEqual(400, self.ask('/local/cast/control', {'action': ['next'], 'mediaVersion': 0})[0])
        self.assertFalse(music.handles('GET', '/local/cast/control'))
        self.assertFalse(music.handles('POST', '/local/cast/report'))

    def test_only_the_app_gets_an_answer(self):
        self.attach(name='Garage')
        self.assertEqual('Garage', self.state()['friendlyName'])
        self.assertEqual(200, self.ask('/local/cast/state', token='a-person')[0])
        for path, body in (('state?since=-1&wait=0', None), ('now', None), ('art?v=1', None),
                           ('media?v=1&format=pcm', None), ('control', {'action': 'next', 'mediaVersion': 0})):
            self.assertEqual(401, self.ask('/local/cast/' + path, body, token='wrong')[0], path)
        self.token = None
        self.assertEqual(401, self.ask('/local/cast/state')[0])
        self.assertEqual(403, self.ask('/v6/api/users/authenticate', {}, Origin='http://example.org')[0])
        self.assertEqual(403, self.ask('/v6/api/users/authenticate', {}, Host='example.org:80')[0])

    def test_the_long_poll_answers_when_sound_starts(self):
        self.live()
        idle, seen = self.state(), []
        waiting = threading.Thread(target=lambda: seen.append((self.state(idle['version'], 20), time.monotonic())))
        waiting.start()
        time.sleep(0.2)
        self.phone.sendall(bytes(4410))                                 # silence is no music
        time.sleep(0.2)
        self.assertEqual([], seen)
        began = time.monotonic()
        self.phone.sendall(TONE)
        waiting.join(5)
        state, answered = seen[0]
        self.assertLess(answered - began, 1)
        self.assertTrue(state['live'] and state['hasMedia'])
        self.assertEqual(('PLAYING', 'AirPlay'), (state['transportState'], state['title']))
        self.assertEqual('/local/cast/media?v=%d&format=pcm' % state['mediaVersion'], state['livePcmPath'])

    def test_the_sound_arrives_complete_and_ends_with_the_phone(self):
        self.live()
        self.phone.sendall(TONE)
        state = self.until({'transportState': 'PLAYING'})
        sound = self.open(state['livePcmPath'])
        self.assertEqual(200, sound.status)
        self.assertTrue(sound.headers['Content-Type'].startswith(music.PCM_TYPE.split(';')[0]))
        counted = b''.join(n.to_bytes(4, 'little') for n in range(1, 44101))
        for at in range(0, len(counted), 5001):                         # pieces that cut a frame in two
            self.phone.sendall(counted[at:at + 5001])
        self.assertEqual(TONE + counted, sound.read(len(TONE) + len(counted)))
        self.phone.close()
        self.assertEqual(b'', sound.read())
        self.until({'transportState': 'NO_MEDIA_PRESENT', 'livePcmPath': None, 'title': ''})
        self.assertEqual(409, self.ask(state['livePcmPath'])[0])

    def test_silence_pauses_and_a_new_phone_takes_over(self):
        with patch.object(music, 'PAUSE_AFTER', 0.3):
            self.live()
            self.phone.sendall(TONE)
            first = self.until({'transportState': 'PLAYING'})
            self.until({'transportState': 'PAUSED_PLAYBACK', 'mediaVersion': first['mediaVersion']})
            self.phone.sendall(TONE)
            again = self.until({'transportState': 'PLAYING'})
            self.assertGreater(again['mediaVersion'], first['mediaVersion'])
            with patch.object(music, 'STOP_AFTER', 0.6):
                self.until({'transportState': 'NO_MEDIA_PRESENT'})
            other = self.sender()
            other.sendall(TONE)
            self.until({'transportState': 'PLAYING'})
            self.assertEqual(b'', self.phone.recv(1))                   # the old one was sent away

    def test_what_is_playing_with_its_cover(self):
        self.live()
        self.phone.sendall(TONE)
        song = (item('ssnc', 'mdst') + item('core', 'minm', 'Größe'.encode()) + item('core', 'asar', b'Band')
                + item('core', 'asal', b'Record') + item('ssnc', 'mden') + item('ssnc', 'PICT', JPEG)
                + item('ssnc', 'prgr', b'4294967000/%d/%d' % (30 * 44100 - 296, 180 * 44100 - 296))
                + item('ssnc', 'prsm'))
        parser, wire = music.Metadata(), self.sender(self.meta)
        for at in range(0, len(song), 4096):                            # as the pipe delivers it
            for value in parser.feed(song[at:at + 4096]):
                wire.sendall(json.dumps(value).encode() + b'\n')
        wire.sendall(b'no json\n{"title":7}\n{"other":1}\n')
        self.until({'title': 'Größe', 'artist': 'Band', 'album': 'Record'})
        now, end = {}, time.monotonic() + 5
        while not now.get('playing') and time.monotonic() < end:
            now = self.ask('/local/cast/now')[1]
        self.assertEqual((1, 180000, True), (now['artVersion'], now['durationMs'], now['playing']))
        self.assertTrue(30000 <= now['positionMs'] < 32000, now)
        time.sleep(0.1)
        self.assertGreater(self.ask('/local/cast/now')[1]['positionMs'], now['positionMs'])
        picture = self.open('/local/cast/art?v=1')
        self.assertEqual((200, 'image/jpeg', JPEG), (picture.status, picture.headers['Content-Type'], picture.read()))
        self.assertEqual(404, self.ask('/local/cast/art?v=2')[0])
        cast = self.server.cast
        self.assertTrue(cast.tell({'cover': base64.b64encode(PNG).decode()}))
        self.assertEqual('image/png', self.open('/local/cast/art?v=2').headers['Content-Type'])
        for value in parser.feed(item('ssnc', 'pend')):
            cast.tell(value)
        self.assertEqual({'artVersion': 0, 'durationMs': 0, 'positionMs': 0, 'playing': False},
                         self.ask('/local/cast/now')[1])
        self.assertTrue(cast.tell({'cover': 'AAAA'}) and cast.cover == b'')     # not a picture

    def test_a_cover_that_is_too_large_removes_the_old_one(self):
        parser = music.Metadata()
        with patch.object(music, 'MAX_LINE', 50000):
            self.assertIn({'cover': ''}, parser.feed(item('ssnc', 'PICT', JPEG)[:60000]))
        self.assertEqual([{'playing': False}], parser.feed(b'AAAA</data></item>\n' + item('ssnc', 'pfls')))

    def test_the_buttons_reach_the_phone(self):
        self.live()
        self.phone.sendall(TONE)
        version = self.until({'transportState': 'PLAYING'})['mediaVersion']
        done, failed = subprocess.CompletedProcess([], 0), subprocess.CompletedProcess([], 1)
        with patch.object(subprocess, 'run', return_value=done) as run:
            self.assertEqual(200, self.press('next', version))
            self.assertEqual('org.gnome.ShairportSync.RemoteControl.Next', run.call_args.args[0][-1])
            self.assertEqual(409, self.press('next', version - 1))
            self.assertEqual(1, run.call_count)
            self.assertEqual(200, self.press('pause', version))
            self.assertEqual('org.gnome.ShairportSync.RemoteControl.Pause', run.call_args.args[0][-1])
            self.assertEqual('PAUSED_PLAYBACK', self.state()['transportState'])
        with patch.object(subprocess, 'run', return_value=failed):
            self.assertEqual(409, self.press('previous', version))
            self.assertEqual(200, self.press('play', version))          # the trainer goes on by itself
        state = self.state()
        self.assertEqual(('PLAYING', version + 1), (state['transportState'], state['mediaVersion']))
        with patch.object(subprocess, 'run', side_effect=OSError):
            self.assertEqual(409, self.press('next', version + 1))

    def test_close_frees_the_ports_and_ends_the_waiting(self):
        cast = self.live()
        self.phone.sendall(TONE)
        state = self.until({'transportState': 'PLAYING'})
        sound, ended = self.open(state['livePcmPath']), []
        waiting = threading.Thread(target=lambda: ended.append(self.state(state['version'], 20)))
        waiting.start()
        time.sleep(0.2)
        cast.close()
        waiting.join(3)
        self.assertEqual('NO_MEDIA_PRESENT', ended[0]['transportState'])
        sound.read()
        for port in (self.pcm, self.meta):
            with self.assertRaises(OSError):
                socket.create_connection(('127.0.0.1', port), timeout=1)
        music.attach(self.server, pcm_port=self.pcm, meta_port=self.meta).close()
        with self.assertRaises(ValueError):
            music.attach(self.server, meta_port=self.meta)

    def test_the_feed_command_copies_the_sound(self):
        self.live()
        self.phone.close()
        with patch.object(music, 'PAUSE_AFTER', 9):
            state, copied = self.state(), []
            thread = threading.Thread(target=lambda: copied.append(self.state(state['version'], 5)))
            thread.start()
            time.sleep(0.2)
            music.feed(self.pcm, io.BufferedReader(io.BytesIO(TONE)))
            thread.join(6)
        self.assertGreater(copied[0]['mediaVersion'], state['mediaVersion'])


if __name__ == '__main__':
    unittest.main()
