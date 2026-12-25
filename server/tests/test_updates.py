"""New versions of the trainer app: only when the owner wants it, only from GitHub, only the file that was announced."""
from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
import errno
import http.client
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import manage_gym
from gym import VERSION, serve, updates
from gym.updates import AGAIN, DAY, Updates
from made_up_github import API, FILES, GitHub
from test_household import Home

APP = b'PK' + bytes(range(256)) * 700
URL = '/home-gym-0.18.0.apk?signed=yes'


class UpdatesTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder, self.data = Path(temp.name), Path(temp.name) / 'data'
        self.data.mkdir()
        self.github = GitHub(self.folder)
        self.addCleanup(self.github.close)
        self.enterContext(self.github.patched())
        self.time = datetime(2030, 1, 1, 12, tzinfo=timezone.utc)
        self.updates = Updates(self.data, lambda: self.time)
        self.updates.turn(True)

    def look(self):
        self.updates.look()
        return self.updates.status(35)

    def files(self):
        return sorted(p.name for p in (self.data / 'updates').iterdir())

    def fails(self, words):
        found = self.look()
        self.assertEqual('failed', found['state'], found)
        self.assertIn(words, found['why'])
        self.assertNotIn('version', found)
        self.assertEqual(['found.json', 'lock'], self.files())
        return found


class LookTests(UpdatesTest):
    def test_the_file_that_was_announced_is_kept_and_offered(self):
        told = self.github.publish(APP)
        found = self.look()
        self.assertEqual(('ready', '0.18.0', 38, len(APP), told['sha256'], 1, told['notes'], '', False),
                         tuple(found[key] for key in ('state', 'version', 'code', 'size', 'sha256', 'motorRevision', 'notes', 'why', 'checking')))
        with self.updates.app() as file:
            self.assertEqual(APP, file.read())
        self.assertEqual(0, os.stat(self.data / 'updates').st_mode & 0o077)

    def test_nothing_about_the_household_goes_along(self):
        self.github.publish(APP)
        self.look()
        self.assertEqual(['api.github.com', 'github.com', FILES[8:], 'github.com', FILES[8:]], [row[0] for row in self.github.asked])
        for host, _path, headers in self.github.asked:
            self.assertEqual({'Host': host, 'Accept-Encoding': 'identity', 'User-Agent': 'home-gym', 'Accept': '*/*'}, headers)

    def test_off_until_somebody_turns_it_on(self):
        fresh = Updates(self.folder / 'other', lambda: self.time)
        (self.folder / 'other').mkdir()
        self.github.publish(APP)
        self.assertFalse(fresh.due())
        fresh.look()
        self.assertEqual({'state': 'off', 'checking': False}, fresh.status())
        self.look()
        self.updates.turn(False)
        asked = len(self.github.asked)
        self.assertFalse(self.updates.due())
        self.assertEqual({'state': 'off', 'checking': False}, self.look())
        with self.assertRaises(updates.Missing):
            self.updates.app()
        for damaged in ('{', '{"on": 1, "repository": "a/b"}', '{"on": true, "repository": "../x"}', '[]'):
            (self.data / 'updates.json').write_text(damaged)
            with redirect_stderr(io.StringIO()):
                self.assertEqual('off', self.look()['state'])
        self.assertEqual(asked, len(self.github.asked))

    def test_only_github_and_only_https(self):
        for bad in ('https://github.com.example.org/x', 'http://github.com/x', 'https://example.org/x', 'https://github.com' + '@example.org/x',
                    'https://api.github.com:444/x', 'https://githubusercontent.com/x', 'https://evilgithubusercontent.com/x', '/relative',
                    'https://github.com\\@example.org/x', 'https://github.com/x\r\nX-More: 1', 'https://GITHUB.com/x', '', 'https://127.0.0.1/x'):
            for place in ('/update.json', '/home-gym-0.18.0.apk'):
                with self.subTest(bad, place=place):
                    self.github.publish(APP)
                    path = next(key for key in self.github.pages if key[0] == 'github.com' and key[1].endswith(place))
                    if '\n' in bad:                      # not possible in a header: the answer names it as the address of the file
                        self.rename(place[1:], bad)
                    else:
                        self.github.pages[path] = 302, {'Location': bad}, b''
                    self.fails('leads away from GitHub')
        self.assertLessEqual({row[0] for row in self.github.asked}, {'api.github.com', 'github.com', FILES[8:]})

    def rename(self, name, url):
        status, headers, body = self.github.pages['api.github.com', API]
        page = json.loads(body)
        next(row for row in page['assets'] if row['name'] == name)['browser_download_url'] = url
        self.github.pages['api.github.com', API] = status, headers, json.dumps(page).encode()

    def test_a_circle_of_redirects_ends(self):
        self.github.publish(APP)
        self.github.pages[FILES[8:], URL] = 302, {'Location': FILES + URL}, b''
        self.fails('from one address to the next')

    def test_another_certificate_is_not_github(self):
        self.github.publish(APP)
        self.github.trust = updates.ssl.create_default_context()
        self.fails('really GitHub')

    def test_a_file_that_is_not_the_announced_one(self):
        for app in (b'PK' + b'x' * (len(APP) - 2), APP[:-1], APP + b'x', b''):
            self.github.publish(APP)
            self.github.pages[FILES[8:], URL] = 200, {}, app
            self.fails('not the one that was announced')
        self.github.publish(APP, size=len(APP) - 1)
        self.fails('not the one that was announced')

    def test_too_large(self):
        self.github.publish(APP, size=updates.MOST_APP + 1)
        self.fails('too large')
        self.github.publish(APP, notes=['x' * 299] * 300)
        self.fails('too large')
        self.github.publish(APP)
        self.github.pages['api.github.com', API] = 200, {}, b' ' * (updates.MOST_JSON + 1)
        self.fails('too large')
        self.assertFalse([row for row in self.github.asked if row[1] == URL])

    def test_a_connection_that_breaks_off(self):
        def cut(handler):
            handler.send_response(200)
            handler.send_header('Content-Length', str(len(APP)))
            handler.end_headers()
            handler.wfile.write(APP[:100000])
        def cut_in_parts(handler):
            handler.protocol_version = 'HTTP/1.1'
            handler.send_response(200)
            handler.send_header('Transfer-Encoding', 'chunked')
            handler.end_headers()
            handler.wfile.write(b'100\r\n' + APP[:100])
        for page, words in ((cut, 'broke off'), (cut_in_parts, 'broke off'), (lambda handler: None, 'does not answer')):
            self.github.publish(APP)
            self.github.pages[FILES[8:], URL] = page
            self.fails(words)

    def test_silence_and_slowness_end(self):
        self.github.quiet = .3
        self.github.publish(APP)
        self.github.pages[FILES[8:], URL] = lambda _handler: time.sleep(1)
        self.fails('does not answer')

        def drip(handler):
            handler.send_response(200)
            handler.end_headers()
            for _ in range(40):
                handler.wfile.write(b'x')
                time.sleep(.05)
        self.github.pages[FILES[8:], URL] = drip
        with patch.object(updates, 'FOR_APP', .3):
            self.fails('too slow')
        self.github.close()
        self.fails('does not answer')

    def test_unreadable_answers(self):
        self.github.publish(APP)
        for body in (b'', b'{', b'[]', b'\xff', b'{"a":1,"a":2}', b'[' * 60000, b'{"tag_name":"v0.18.0","assets":"x"} x'):
            self.github.pages['api.github.com', API] = 200, {}, body
            self.fails('cannot be read')
        for wrong in ({'version': '0.18.1'}, {'version': '../../x'}, {'version': None}, {'code': '38'}, {'code': True}, {'code': 0}, {'code': 1 << 31},
                      {'file': '../x.apk'}, {'file': 'home-gym-0.17.0.apk'}, {'size': -1}, {'size': 1.5}, {'sha256': 'AB' * 32}, {'sha256': 'ab'},
                      {'signer': None}, {'motorRevision': None}, {'server': 'new'}, {'notes': 'x'}, {'notes': [1]}, {'notes': ['a\nb']}, {'notes': ['x'] * 21}):
            with self.subTest(str(wrong)):
                told = self.github.publish(APP)
                self.github.pages[FILES[8:], '/update.json?signed=yes'] = 200, {}, json.dumps({**told, **wrong}).encode()
                self.fails('cannot be read')
        self.github.publish(APP, format=2)
        self.fails('needs a newer server')

    def test_a_release_of_the_source_alone_or_none_at_all(self):
        self.assertEqual(('none', self.time.isoformat(timespec='milliseconds').replace('+00:00', 'Z')),
                         tuple(self.look()[key] for key in ('state', 'checkedAt')))
        self.github.pages['api.github.com', API] = 200, {}, json.dumps(
            {'tag_name': 'v1.0', 'assets': [{'name': ['odd']}, 7, {'name': 'other.zip', 'browser_download_url': None}]}).encode()
        self.assertEqual('none', self.look()['state'])
        self.github.publish(APP)
        del self.github.pages[FILES[8:], URL]
        self.fails('not complete yet')

    def test_github_wants_to_be_left_alone(self):
        self.github.publish(APP)
        for headers, wait in (({'Retry-After': '7200'}, 7200), ({}, 3600), ({'Retry-After': 'soon'}, 3600), ({'Retry-After': '999999'}, 86400),
                              ({'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': str(int(time.time()) + 1800)}, 1800),
                              ({'X-RateLimit-Reset': '1'}, 60)):
            with self.subTest(headers):
                self.github.pages['api.github.com', API] = 403, headers, b'{}'
                self.fails('no more questions')
                asked = len(self.github.asked)
                self.time += timedelta(seconds=wait - 5)
                self.look()
                self.updates.ask()
                self.assertFalse(self.updates.due() or self.updates.status()['checking'])
                self.assertEqual(asked, len(self.github.asked))
                self.time += timedelta(seconds=7)
                self.look()
                self.assertEqual(asked + 1, len(self.github.asked))
                self.time += timedelta(days=2)
        self.github.pages['api.github.com', API] = 500, {}, b''
        self.fails('error 500')

    def test_the_same_or_an_older_version_is_nothing_new(self):
        self.github.publish(APP)
        self.look()
        for mine, state in ((37, 'ready'), (38, 'none'), (40, 'none'), (None, 'ready')):
            self.assertEqual(state, self.updates.status(mine)['state'])
        self.assertNotIn('version', self.updates.status(38))
        asked = len(self.github.asked)
        self.time += DAY
        self.assertEqual('ready', self.look()['state'])
        self.assertEqual(asked + 3, len(self.github.asked))                   # the file is here already
        (self.data / 'updates/home-gym-0.18.0.apk').write_bytes(APP[:-1] + b'x')
        self.look()
        with self.updates.app() as file:                                      # damaged on this disk: fetched again
            self.assertEqual(APP, file.read())

    def test_a_withdrawn_version_is_no_longer_offered(self):
        self.github.publish(APP, '0.18.1', 39)
        self.assertEqual('0.18.1', self.look()['version'])
        self.github.publish(APP + b'older', '0.18.0', 38)
        self.assertEqual('0.18.0', self.look()['version'])
        self.assertEqual(['found.json', 'home-gym-0.18.0.apk', 'lock'], self.files())
        self.github.pages.clear()
        self.assertEqual('none', self.look()['state'])
        self.assertEqual(['found.json', 'lock'], self.files())

    def test_a_failed_look_keeps_what_was_ready(self):
        self.github.publish(APP)
        self.look()
        self.github.publish(APP, '0.19.0', 40, sha256='0' * 64)
        found = self.look()
        self.assertEqual(('ready', '0.18.0'), (found['state'], found['version']))
        self.assertIn('not the one that was announced', found['why'])
        (self.data / 'updates/home-gym-0.18.0.apk').unlink()
        self.assertEqual('failed', self.updates.status()['state'])
        with self.assertRaises(updates.Missing):
            self.updates.app()

    def test_a_version_for_a_newer_server(self):
        self.github.publish(APP, server='9.0')
        found = self.look()
        self.assertEqual(('server-too-old', '0.18.0', '9.0'), (found['state'], found['version'], found['server']))
        self.assertEqual(['found.json', 'lock'], self.files())
        self.assertFalse([row for row in self.github.asked if row[1] == URL])
        self.assertEqual('none', self.updates.status(38)['state'])
        with patch.object(updates, 'VERSION', '9.0.0'):                       # the server was updated: the file is still missing
            self.assertEqual('failed', self.updates.status()['state'])
            self.time += AGAIN
            self.assertTrue(self.updates.due())
            self.assertEqual('ready', self.look()['state'])

    def test_a_full_disk(self):
        self.github.publish(APP)
        with patch.object(updates.shutil, 'disk_usage', return_value=SimpleNamespace(free=1000)):
            self.fails('not enough room')
        full = OSError(errno.ENOSPC, 'No space left on device')
        with patch.object(updates.os, 'fsync', side_effect=full):
            found = self.look()                                               # neither the file nor the answer can be kept
            self.assertEqual('failed', found['state'])
            self.assertIn('not enough room', found['why'])
            self.assertEqual(found, self.updates.status(35))
        self.assertEqual('ready', self.look()['state'])

    def test_two_looks_at_once(self):
        begun, go_on = threading.Event(), threading.Event()

        def slowly(handler):
            begun.set()
            go_on.wait(5)
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(APP)
        self.github.publish(APP)
        self.github.pages[FILES[8:], URL] = slowly
        first = threading.Thread(target=self.updates.look)
        first.start()
        self.assertTrue(begun.wait(5))
        with self.assertRaises(updates.Busy):
            Updates(self.data).look()                                         # manage_gym.py beside the server
        go_on.set()
        first.join()
        self.assertEqual('ready', self.updates.status()['state'])
        self.assertEqual(1, sum(row[1] == URL for row in self.github.asked))

    def test_turning_it_off_ends_a_download(self):
        def slowly(handler):
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(APP[:70000])
            self.updates.turn(False)
            handler.wfile.write(APP[70000:])
        self.github.publish(APP)
        self.github.pages[FILES[8:], URL] = slowly
        self.assertEqual({'state': 'off', 'checking': False}, self.look())
        self.assertEqual(['found.json', 'lock'], self.files())

    def test_a_process_that_was_ended_in_the_middle(self):
        """The half file goes, nothing hangs, and the next look is an hour away, not a second."""
        begun = threading.Event()

        def endless(handler):
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(APP[:70000])
            handler.wfile.flush()
            begun.set()
            time.sleep(1)
        self.github.publish(APP)
        self.github.pages[FILES[8:], URL] = endless
        child = os.fork()
        if not child:
            try:
                self.updates.look()
            finally:
                os._exit(0)
        self.assertTrue(begun.wait(5))
        time.sleep(.2)
        os.kill(child, 9)
        os.waitpid(child, 0)
        self.assertIn('home-gym-0.18.0.apk.part', self.files())
        again = Updates(self.data, lambda: self.time)
        self.assertEqual(('none', False), (again.status()['state'], again.status()['checking']))
        self.assertFalse(again.due())
        self.time += AGAIN
        self.assertTrue(again.due())
        self.github.publish(APP)
        self.assertEqual('ready', self.look()['state'])
        self.assertNotIn('home-gym-0.18.0.apk.part', self.files())

    def test_once_a_day(self):
        self.assertTrue(self.updates.due())
        self.look()
        self.time += DAY - timedelta(minutes=1)
        self.assertFalse(self.updates.due())
        self.time += timedelta(minutes=1)
        self.assertTrue(self.updates.due())
        self.github.pages['api.github.com', API] = 500, {}, b''
        self.look()
        self.time += AGAIN - timedelta(minutes=1)
        self.assertFalse(self.updates.due())
        self.time += timedelta(minutes=1)
        self.assertTrue(self.updates.due())
        self.time -= timedelta(days=400)                                      # the clock was wrong
        self.assertTrue(self.updates.due())

    def test_another_repository_starts_anew(self):
        self.github.publish(APP)
        self.look()
        with self.assertRaises(ValueError):
            self.updates.turn(True, 'https://github.com/a/b')
        self.updates.turn(True, 'somebody/home-gym-fork')
        self.assertEqual(('none', None), (self.updates.status()['state'], self.updates.status()['checkedAt']))
        self.assertTrue(self.updates.due())
        self.look()
        self.assertEqual('/repos/somebody/home-gym-fork/releases/latest', self.github.asked[-1][1])
        self.updates.turn(False)
        self.updates.turn(True)                                               # the choice stays
        self.assertEqual('somebody/home-gym-fork', self.updates.settings()['repository'])
        self.updates.turn(True, '')
        self.assertEqual({'on': True, 'repository': updates.repository()}, self.updates.settings())

    def test_where_the_releases_are(self):
        self.assertRegex(updates.repository(), updates.OWNER_AND_NAME)
        home = self.folder / 'release.json'
        with patch.object(updates, 'HOME', home):
            for text in ('{"repository": "a/.."}', '{"repository": "https://github.com/a/b"}', '{"repository": 1}', '{}', '[]', '{', None):
                home.unlink(missing_ok=True) if text is None else home.write_text(text)
                self.time += timedelta(days=2)
                self.look()
                self.assertEqual(('failed', updates.NOWHERE), (self.updates.status()['state'], self.updates.status()['why']))
            self.assertEqual([], self.github.asked)
            home.write_text('{"repository": "a/b"}')
            self.look()
            self.assertEqual('/repos/a/b/releases/latest', self.github.asked[-1][1])


class ServerTests(UpdatesTest):
    def setUp(self):
        super().setUp()
        self.h = Home(self.folder / 'home')
        (self.folder / 'home').mkdir()
        self.h.setup()

    def command(self, *words):
        out, error = io.StringIO(), io.StringIO()
        with patch.object(sys, 'argv', ['manage_gym.py', '--data', str(self.h.data), 'updates', *words]), \
                redirect_stdout(out), redirect_stderr(error):
            try:
                manage_gym.main()
            except SystemExit:
                return error.getvalue()
        return out.getvalue()

    def test_from_the_command_to_the_trainer(self):
        self.github.publish(APP)
        mask = os.umask(0o077)
        self.addCleanup(os.umask, mask)
        self.assertIn('Turn them on', self.command('check'))
        server = serve.start(self.h.data)
        try:
            ask = lambda path, method='GET', **more: self.h.get(path, trainer=True, method=method, **more)
            self.assertEqual((200, {'state': 'off', 'checking': False}), ask('/local/update?code=35'))
            self.assertEqual((200, {'state': 'off', 'checking': False}), ask('/local/update/check', 'POST'))
            self.assertEqual([], self.github.asked)
            said = self.command('on')
            self.assertIn('github.com/' + updates.repository(), said)
            self.assertEqual('none', ask('/local/update?code=35')[1]['state'])
            self.assertTrue(ask('/local/update/check', 'POST')[1]['checking'])
            for _ in range(100):
                found = ask('/local/update?code=35')[1]
                if not found['checking']:
                    break
                time.sleep(.05)
            self.assertEqual(('ready', 38), (found['state'], found['code']))
            count = len(self.github.asked)
            self.assertFalse(ask('/local/update/check', 'POST')[1]['checking'])       # it was a moment ago
            conn = http.client.HTTPConnection('127.0.0.1', self.h.trainer, timeout=8)
            conn.request('GET', '/local/update/app')
            answer = conn.getresponse()
            self.assertEqual((200, str(len(APP)), APP), (answer.status, answer.headers['Content-Length'], answer.read()))
            conn.request('GET', '/local/update?code=38')                              # the same connection goes on
            self.assertEqual('none', json.loads(conn.getresponse().read())['state'])
            conn.close()
            self.assertEqual(400, ask('/local/update?code=x')[0])
            self.assertEqual(403, ask('/local/update/check', 'POST', headers={'Origin': 'https://example.org'})[0])
            self.assertEqual(404, ask('/local/homegym/v1/local/update')[0])
            self.assertEqual(count, len(self.github.asked))
            self.assertIn('0.18.0', self.command('check'))
            self.assertIn('does not contact', self.command('off'))
            self.assertEqual(404, ask('/local/update/app')[0])
        finally:
            serve.stop(server)
        self.assertEqual('1.1', VERSION)

    def test_a_look_that_breaks_never_ends_the_server(self):
        self.command('on')
        with patch.object(Updates, '_latest', side_effect=RuntimeError('odd')), redirect_stderr(io.StringIO()) as log:
            server = serve.start(self.h.data)
            try:
                self.h.get('/local/update/check', trainer=True, method='POST')
                for _ in range(100):
                    found = self.h.get('/local/update', trainer=True)[1]
                    if not found['checking']:
                        break
                    time.sleep(.05)
                self.assertEqual('failed', found['state'])
                self.assertIn('RuntimeError', log.getvalue())
                self.assertEqual(204, self.h.get('/generate_204', trainer=True)[0])
            finally:
                serve.stop(server)


if __name__ == '__main__':
    unittest.main()
