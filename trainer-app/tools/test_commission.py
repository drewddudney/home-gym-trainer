"""commission.py and release.py against a made-up trainer and a made-up GitHub. Nothing here reaches adb or the internet.
python3 -B trainer-app/tools/test_commission.py"""
import argparse
import contextlib
import hashlib
import http.server
import io
import json
import os
from pathlib import Path
import re
import shlex
import struct
import tempfile
import threading
import unittest
from unittest import mock
import zipfile

import commission
import release
from commission import DEFAULTS, FILES, MAKER, PACKAGE, SERVICE, STAGES, USB, permit, previous, proof, proofs, validate, write_json

OURS, OTHERS = 'b' * 64, 'c' * 64
LINE = 'ask=%s up=9 level=%s cap=%s link=1 readings=50 racked=50 docked=%s base=5.0 app=%s guard=%s code=%s key=%s permit=%s verdict=%s'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def manifest(package, code, name, debug):
    """What Android's compiler makes of the first lines of a manifest."""
    words = ['versionCode', 'versionName', 'debuggable', 'package', 'manifest', 'application', package, name]
    pool = b''.join(struct.pack('<H', len(w)) + w.encode('utf-16-le') + b'\0\0' for w in words)
    at, starts = 0, []
    for w in words:
        starts.append(at)
        at += 4 + 2 * len(w)
    pool += b'\0' * (-len(pool) % 4)
    strings = struct.pack('<HHI5I', 1, 28, 28 + 4 * len(words) + len(pool), len(words), 0, 0, 28 + 4 * len(words), 0) + struct.pack('<%dI' % len(words), *starts) + pool
    ids = struct.pack('<HHI3I', 0x180, 8, 20, 0x0101021b, 0x0101021c, 0x0101000f)

    def element(word, *rows):
        body = b''.join(struct.pack('<IIIHBBI', 0xffffffff, key, 0xffffffff, 8, 0, form, value) for key, form, value in rows)
        return struct.pack('<HHIIIIIHHHHHH', 0x102, 16, 36 + len(body), 1, 0xffffffff, 0xffffffff, words.index(word), 20, 20, len(rows), 0, 0, 0) + body
    body = strings + ids + element('manifest', (0, 0x10, code), (1, 3, 7), (3, 3, 6)) + element('application', *([(2, 0x12, 0xffffffff)] if debug else []))
    return struct.pack('<HHI', 3, 8, 8 + len(body)) + body


def app(code=40, package=PACKAGE, debug=False, **also):
    """An app file. also: what the made-up trainer finds out about it: its signer, and answers=False for one that doesn't work."""
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, 'w') as out:
        out.writestr(zipfile.ZipInfo('AndroidManifest.xml'), manifest(package, code, '0.%d' % code, debug))
        out.writestr(zipfile.ZipInfo('about'), json.dumps(dict(dict(code=code, signer=OURS, answers=True, cap=2000), **also)))
    return raw.getvalue()


def about(raw):
    with zipfile.ZipFile(io.BytesIO(raw)) as apk:
        return json.loads(apk.read('about'))


class Trainer(USB):
    """The trainer behind adb. Everything of USB is the real thing down to the adb command."""
    def __init__(self):
        self.prop = {'ro.serialno': '00004567', 'ro.hardware': 'mt8163', 'ro.build.version.sdk': '23'}
        self.apps, self.off, self.data = {SERVICE: b'PK motor', MAKER: b'PK maker'}, set(), {}
        self.word, self.verdict, self.docked, self.up, self.workout, self.log = None, 'OFF', 1, False, False, []
        self.left, self.lost, self.made = None, False, 0
        self.stored, self.before, self.helper = 'as ever', None, False
        self.after = lambda: None                                # something that happens as soon as the app is opened

    def adb(self, *args):
        if self.left == 0 and not self.lost:
            raise ValueError('adb failed: no devices/emulators found')
        try:
            return self.answer(args)
        finally:
            if self.left is not None:
                self.left -= 1
                if self.left < 0:                                # it was done, but the answer never came
                    self.left, self.lost = 0, False
                    raise ValueError('adb failed: device offline')

    def answer(self, args):
        self.log.append(' '.join(map(str, args)))
        if args[0] == 'install':
            return self.install(args[1:-1], Path(args[-1]).read_bytes())
        if args[0] == 'exec-out':
            return self.apps[args[2].split('/')[3]]
        text = args[1]
        if text.startswith('su -c '):
            (_, _, script), said = shlex.split(text), None
            return (self.root_says(script) + '\n').encode()
        return (self.says(text) + '\r\n').encode()

    def says(self, text):
        if text.startswith('getprop '): return self.prop[text[8:]]
        if text.startswith('pm list packages'): return '\n'.join('package:' + p for p in self.apps if '-e' not in text or p not in self.off)
        if text.startswith('pm path '): return 'package:/data/app/%s/base.apk' % text[8:] if text[8:] in self.apps else ''
        if 'monkey -p ' + PACKAGE in text: self.start(True)
        return ''

    def root_says(self, script):
        if script.startswith('cd ' + FILES[:-1]):                # the permit
            text, again = shlex.split(script[script.index('printf'):])[2], shlex.split(script[script.index('"$(cat permit.new)" = '):])[2]
            assert text == again and script.index('test ! -e workout-open') < script.index('am force-stop') < script.index('chmod 0640') < script.index('mv -f permit.new permit')
            assert 'chown 0:$(stat' in script and 'chcon $like' in script and script.rstrip().endswith('am force-stop ' + PACKAGE + ' && echo given')
            if self.workout:
                return ''
            self.stop()
            self.data['permit'] = text + '\n'
            return 'given'
        if script.startswith('cd ' + commission.DATA[:-1] + ' '):  # what the app has stored
            if 'cp -a' in script and self.helper:
                assert script.index('mkdir') < script.index('test -e ' + commission.HELPER) < script.index('exit') < script.index('am force-stop')
                self.before = None
                return 'busy'
            self.stop()
            if 'cp -a' in script:
                self.before = self.stored
                return 'kept'
            assert script.index('chcon -R') < script.index('mv before/')
            self.stored, self.before = self.before, None
            return 'restored'
        if script.startswith('rm -rf ' + commission.DATA + 'before'):
            self.before = None
            return ''
        if 'startservice' in script:
            self.answer_ask(script.split()[-1])
            return ''
        if script.startswith('if test -f '): return self.data.get(script.split('/')[-1].split(';')[0], '')
        if 'workout-open' in script: return 'busy' if self.helper else '' if self.workout else 'idle'
        for part in script.split('; '):
            what = part.split()
            if part.startswith('am force-stop ' + PACKAGE): self.stop()
            if part.startswith('pm disable-user --user 0 '): self.off.add(what[-1])
            if part.startswith('pm enable '): self.off.discard(what[-1])
            if part.startswith('rm -f '): [self.data.pop(f.split('/')[-1], None) for f in what[2:]]
        return 'taken' if script.endswith('echo taken') else ''

    def install(self, how, raw):
        old, new = self.apps.get(PACKAGE), about(raw)
        if old and '-r' not in how: return b'Failure [INSTALL_FAILED_ALREADY_EXISTS]'
        if old and about(old)['signer'] != new['signer']: return b'Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]'
        if old and about(old)['code'] > new['code'] and '-d' not in how: return b'Failure [INSTALL_FAILED_VERSION_DOWNGRADE]'
        self.stop()
        self.apps[PACKAGE] = raw
        return b'Success'

    # ---- the app

    def stop(self):
        assert self.verdict != 'ON', 'nothing may stop the app now'
        self.word, self.up = None, False

    def level(self):
        """What the app makes of the permit when it starts."""
        if 'permit' not in self.data: return 'none'
        p = dict(row.split('=', 1) for row in self.data['permit'].splitlines())
        if p['unit'] != sha(self.prop['ro.serialno'].encode()) or p['motor'] != sha(self.apps[SERVICE]): return 'watch'
        return p['stage'] if p['stage'] == 'watch' or p['enrollment'] == self.data.get('watch-enrollment') else 'watch'

    def start(self, page):
        self.word = self.word or self.level()                    # each process reads it only once
        if about(self.apps[PACKAGE]).get('newer'): self.stored = 'in a new way'
        if page:
            self.up = True
            if self.word == 'watch' and not self.data.get('watch-enrollment'):
                self.made += 1
                self.data['watch-enrollment'] = '%032x' % self.made
            self.after()

    def answer_ask(self, nonce):
        if PACKAGE not in self.apps or PACKAGE in self.off or not about(self.apps[PACKAGE])['answers']: return
        if self.stored != 'as ever' and not about(self.apps[PACKAGE]).get('newer'): return      # it cannot read that
        self.start(False)
        me, works = about(self.apps[PACKAGE]), self.word != 'none'
        self.data['weight-proof'] = LINE % (nonce, 'FULL' if self.word == 'trial' else 'WATCH' if not works else self.word.upper(), me['cap'] if self.word == 'full' else 50, self.docked,
                                            'ok' if self.up else '-', 'armed' if self.up and self.word != 'watch' else '-', me['code'], me['signer'], self.word, self.verdict if works else 'UNKNOWN')


class Case(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder, self.path, self.t = Path(folder.name), Path(folder.name) / 'trainer.json', Trainer()
        patch = mock.patch.object(commission.time, 'sleep', lambda s: None)
        patch.start()
        self.addCleanup(patch.stop)

    def do(self, action, raw=None, **more):
        args = dict(settings=self.path, apk=None, device='', motor_sha=None, stage=None, firmware='5.2.18.0', owner_approved=True, supervised_pass=True, unseen=False, again=False)
        if raw:
            args['apk'] = self.folder / 'app.apk'
            args['apk'].write_bytes(raw)
        return commission.run(argparse.Namespace(action=action, **{**args, **more}), self.t)

    def state(self):
        return (dict(self.t.apps), set(self.t.off), self.t.stored, self.t.before, {k: v for k, v in self.t.data.items() if k != 'weight-proof'},
                *(p.read_text() if p.exists() else None for p in (self.path, proofs(self.path))))

    def refuse(self, why, *args, **more):
        before = self.state()
        with self.assertRaisesRegex(ValueError, why):
            self.do(*args, **more)
        self.assertEqual(before, self.state())

    def rows(self):
        return json.loads(proofs(self.path).read_text())['proofs'] if proofs(self.path).exists() else []

    def paired(self):
        self.do('pair', motor_sha=sha(self.t.apps[SERVICE]))
        self.t.off.add(MAKER)

    def at(self, stage, raw=None):
        """A trainer that came to this stage in the right way."""
        self.paired()
        self.do('install', raw or app())
        for one in STAGES[:STAGES.index(stage)]:
            self.do('attest', stage=one)
        self.assertEqual(stage, self.t.level())


class TheWay(Case):
    def test_the_whole_way_in_order(self):
        self.refuse('not paired', 'install', app())
        self.assertIn(sha(b'PK motor'), self.do('pair'))
        self.assertFalse(self.path.exists())
        self.refuse('not the file', 'pair', motor_sha='c' * 64)
        self.refuse('owner', 'pair', motor_sha=sha(b'PK motor'), owner_approved=False)
        self.paired()
        self.assertIn('stage watch', self.do('install', app()))
        for i, stage in enumerate(STAGES[:3]):
            self.assertEqual((stage, i), (self.t.level(), len(self.rows())))
            self.assertIn('attest --stage ' + stage, self.do('check'))
            for other in STAGES[:3]:
                if other != stage:
                    self.refuse('in order|another stage', 'attest', stage=other)
            self.refuse('name the stage', 'attest')
            self.refuse('supervised', 'attest', stage=stage, supervised_pass=False)
            self.refuse('firmware', 'attest', stage=stage, firmware='5.2.19.0')
            self.refuse('Finish its stages', 'update', app(41))
            for key, value in dict(verdict='UNKNOWN', docked=0, workout=True).items():
                usual = getattr(self.t, key)
                setattr(self.t, key, value)
                self.refuse('', 'attest', stage=stage)
                setattr(self.t, key, usual)
            self.do('attest', stage=stage)
        self.assertEqual(('full', 3), (self.t.level(), len(self.rows())))
        self.assertIn('stage full', self.do('check'))
        self.refuse('update', 'install', app(41))

    def test_it_stops_when_something_is_in_the_way(self):
        self.at('neutral')
        everything = [('install', app(), {}), ('install', app(), dict(again=True)), ('attest', None, dict(stage='neutral')), ('apply', None, {}), ('apply', None, dict(unseen=True)), ('update', app(41), {})]
        for name, change, why in (('the other app', lambda t: t.off.clear(), 'another training app'), ('a workout', lambda t: setattr(t, 'workout', True), 'workout'),
                                  ('its helper', lambda t: setattr(t, 'helper', True), 'itself is installing'),
                                  ('another trainer', lambda t: t.prop.update({'ro.serialno': '00004568'}), 'another trainer'),
                                  ('another kind', lambda t: t.prop.update({'ro.hardware': 'other'}), 'kind of trainer'),
                                  ('another Android', lambda t: t.prop.update({'ro.build.version.sdk': '28'}), 'kind of trainer'),
                                  ('another motor service', lambda t: t.apps.update({SERVICE: b'PK newer'}), 'motor service has changed')):
            usual = dict(self.t.prop), dict(self.t.apps), set(self.t.off)
            change(self.t)
            for action, raw, more in everything:
                with self.subTest(name, action=action):
                    self.refuse(why, action, raw, **more)
            (self.t.prop, self.t.apps, self.t.off), self.t.workout, self.t.helper = usual, False, False
        self.do('attest', stage='neutral')

    def test_nothing_stops_the_app_while_the_weight_is_on(self):
        for stage in STAGES:
            self.setUp()
            self.at(stage)
            self.t.verdict = 'ON'                                # Trainer.stop fails the test now
            for action, raw, more in (('install', app(), {}), ('install', app(), dict(again=True)), ('attest', None, dict(stage='trial')), ('apply', None, {}), ('update', app(41), {}), ('back', None, {})):
                for unseen in (False, True):
                    with self.subTest(stage, action=action, unseen=unseen):
                        self.refuse('', action, raw, unseen=unseen, **more)
            self.assertIn('THE WEIGHT IS ON', self.do('check'))

    def test_somebody_turns_the_weight_on_while_the_app_comes_back(self):
        for action, raw, more in (('attest', None, dict(stage='trial')), ('update', app(41), {})):
            self.setUp()
            self.at('trial' if action == 'attest' else 'full')
            self.t.after = lambda: setattr(self.t, 'verdict', 'ON')  # and again: Trainer.stop fails the test
            with self.subTest(action), self.assertRaisesRegex(ValueError, 'weight is on'):
                self.do(action, raw, **more)

    def test_a_new_installation_starts_again(self):
        self.at('trial')
        old = self.t.data['permit'], self.t.data['watch-enrollment']
        del self.t.apps[PACKAGE]                                 # removed, and with it its folder
        self.t.data.clear()
        self.refuse('installation that is gone', 'install', app())
        self.assertIn('stage watch', self.do('install', app(), again=True))
        self.assertEqual(('watch', []), (self.t.level(), self.rows()))
        self.t.data['permit'] = old[0]                           # a permit from a backup
        self.t.stop()
        self.assertEqual('watch', self.t.level())
        self.t.data['watch-enrollment'] = old[1]                 # everything from a backup: the proofs on the computer are gone
        self.refuse('another stage', 'attest', stage='watch')
        self.refuse('in order', 'attest', stage='trial')
        self.assertIn('Next: apply', self.do('check'))
        self.do('apply')
        self.assertEqual('watch', self.t.level())

    def test_proofs_of_another_installation_or_file_do_not_count(self):
        self.at('neutral')
        self.t.data['watch-enrollment'] = 'c' * 32
        self.refuse('another installation', 'attest', stage='neutral')
        self.refuse('another installation', 'apply')
        self.setUp()
        self.at('neutral')
        self.t.apps[PACKAGE] = app(41)                           # changed without this tool
        for action in ('attest', 'apply', 'forth', 'check'):
            self.refuse('was changed', action, stage='neutral')

    def test_again_from_the_beginning(self):
        self.at('full')
        self.refuse('--again', 'install', app(41))
        before = self.t.data['watch-enrollment']
        self.assertIn('stage watch', self.do('install', app(41), again=True))
        self.assertEqual(('watch', []), (self.t.level(), self.rows()))
        self.assertNotEqual(before, self.t.data['watch-enrollment'])
        with mock.patch.object(Trainer, 'install', lambda t, how, raw: t.apps.update({PACKAGE: app(41, cap=9)}) or b'Success'), self.assertRaisesRegex(ValueError, 'another one'):
            self.do('install', app(41))
        self.assertEqual('none', self.t.level())

    def test_installing_over_an_app_of_another_key(self):
        self.at('full')
        with self.assertRaisesRegex(ValueError, 'another key'):
            self.do('install', app(41, signer=OTHERS), again=True)
        self.assertEqual(('none', 3), (self.t.level(), len(self.rows())))
        self.do('apply', unseen=True)                            # what was there and proven comes back
        self.assertEqual('full', self.t.level())
        self.do('back')

    def test_a_damaged_or_missing_permit(self):
        self.at('trial')
        self.t.data.pop('permit')
        self.t.stop()
        self.assertIn('Next: apply', self.do('check'))
        self.refuse('another stage|not proven', 'attest', stage='trial')
        self.refuse('not proven off', 'apply')
        self.t.log.clear()
        self.do('apply', unseen=True)
        self.assertEqual('trial', self.t.level())
        given = [re.search('stage=([a-z]+)', row)[1] for row in self.t.log if 'permit.new permit' in row]
        self.assertEqual(['watch', 'trial'], given)              # reading has to say that the weight is off before more is allowed

    def test_a_stage_that_does_not_run_goes_back(self):
        self.at('neutral')
        before, prove = self.t.data['permit'], Trainer.answer_ask
        with mock.patch.object(Trainer, 'answer_ask', lambda t, nonce: None if t.level() == 'trial' else prove(t, nonce)), self.assertRaisesRegex(ValueError, 'permit from before'):
            self.do('attest', stage='neutral')
        self.assertEqual(before, self.t.data['permit'])
        self.do('apply')                                         # its proof is there: the next try needs no other check
        self.assertEqual('trial', self.t.level())

    def test_the_settings_reach_the_app(self):
        self.at('full')
        c = json.loads(self.path.read_text())
        write_json(self.path, dict(c, serverPort=9001, musicPort=9002, otherApps=['org.example.gym', 'org.example.two']))
        self.do('apply')
        self.assertTrue(self.t.data['permit'].endswith('stage=full\nserver=9001\nmusic=9002\nothers=org.example.gym,org.example.two\n'))
        self.t.apps['org.example.two'] = b'PK'
        self.refuse('another training app', 'apply')

    def test_back_and_forth(self):
        self.at('neutral')
        self.t.verdict = 'UNKNOWN'
        self.refuse('not proven off', 'back')
        self.do('back', unseen=True)
        self.assertEqual({SERVICE, MAKER}, self.t.on())
        self.refuse('switched off already', 'back')
        self.do('back', unseen=True)
        self.refuse('not proven off', 'forth')
        self.assertEqual({SERVICE, MAKER}, self.t.on())
        self.t.verdict = 'OFF'
        self.do('forth')
        self.assertEqual(({SERVICE, PACKAGE}, 'neutral'), (self.t.on(), self.t.level()))
        self.t.apps[SERVICE] = b'PK newer'                       # the way back is always open
        self.do('back')
        self.refuse('motor service has changed', 'forth')
        self.assertEqual({SERVICE, MAKER}, self.t.on())


class Pulled(Case):
    """The cable is pulled at every single command, once before it was done and once before its answer came."""
    def points(self, stage, act):
        for lost in (False, True):
            for left in range(400):
                self.setUp()
                self.at(stage)
                self.t.left, self.t.lost = left, lost
                try:
                    act()
                except ValueError:
                    pass
                else:
                    self.assertGreater(left, 15)
                    break
                self.t.left = None
                self.t.stop()                                    # whoever comes next begins with what is written there
                with self.subTest(left=left, lost=lost):
                    self.assertLessEqual(STAGES.index(self.t.level().replace('none', 'watch')), len(self.rows()))
                    yield

    def test_while_a_stage_is_opened(self):
        for i, stage in enumerate(STAGES[:3]):
            for _ in self.points(stage, lambda: self.do('attest', stage=stage)):
                self.assertIn(self.t.level(), STAGES[i:i + 2])
                self.assertIn(len(self.rows()), (i, i + 1))
                self.do('apply')
                self.assertEqual(STAGES[len(self.rows())], self.t.level())
                if not self.rows()[i:]:
                    self.do('attest', stage=stage)
                self.refuse('another stage|in order|name the', 'attest', stage=stage)     # the same words again never open one more

    def test_while_it_is_installed(self):
        for stage in ('watch', 'full'):
            for _ in self.points(stage, lambda: self.do('install', app(41), again=True)):
                self.do('install', app(41), again=True, unseen=True)
                self.assertEqual(('watch', []), (self.t.level(), self.rows()))
                self.assertEqual(app(41), self.t.apps[PACKAGE])

    def test_while_the_settings_are_given(self):
        for _ in self.points('full', lambda: self.do('apply')):
            self.do('apply', unseen=True)
            self.assertEqual('full', self.t.level())

    def test_while_it_is_updated(self):
        for _ in self.points('full', lambda: self.do('update', app(41))):
            self.assertEqual(('full', 3), (self.t.level(), len(self.rows())))
            self.do('update', app(41))
            self.assertEqual((app(41), 'full'), (self.t.apps[PACKAGE], self.t.level()))
            self.assertEqual(sha(app(41)), json.loads(self.path.read_text())['installed'])


class Updates(Case):
    def setUp(self):
        super().setUp()
        self.at('full')

    def test_a_newer_version(self):
        permit = self.t.data['permit']
        self.assertNotIn('limit', self.do('update', app(41)))
        self.assertIn('limit is 5 lb', self.do('update', app(42, cap=50)))
        self.assertEqual((app(42, cap=50), permit), (self.t.apps[PACKAGE], self.t.data['permit']))
        self.assertEqual((app(41), None), ((self.folder / 'home-gym-before.apk').read_bytes(), self.t.before))
        self.refuse('nothing newer', 'update', app(41))
        self.t.docked = 0
        self.refuse('not proven off', 'update', app(43))

    def test_one_with_another_key_or_no_release(self):
        before = self.t.apps[PACKAGE]
        for why, raw in (('another key', app(41, signer=OTHERS)), ('not Home Gym', app(41, package='org.example.gym')), ('debug', app(41, debug=True)), ('not an Android app', b'PK')):
            with self.assertRaisesRegex(ValueError, why):
                self.do('update', raw)
            self.assertEqual((before, 'full', None), (self.t.apps[PACKAGE], self.t.level(), self.t.before))

    def test_the_old_one_comes_back(self):
        before = self.state()
        for new in (app(41, answers=False), app(41, answers=False, newer=True)):
            with self.assertRaisesRegex(ValueError, 'one before is back'):
                self.do('update', new)
            self.assertEqual(before, self.state())
        self.assertTrue(self.t.up)
        self.do('check')

    def test_an_old_copy_never_comes_back(self):
        (self.folder / 'home-gym-before.apk').write_bytes(self.t.apps[PACKAGE])     # the cable was pulled right after an update, and nobody noticed
        self.t.before, self.t.stored, self.t.apps[PACKAGE] = 'as ever', 'in a new way', app(41, answers=False, newer=True)
        with self.assertRaisesRegex(ValueError, 'does not work either'):
            self.do('update', app(41, answers=False, newer=True))
        self.assertEqual('in a new way', self.t.stored)          # weeks of workouts

    def test_the_helper_begins_at_the_same_moment(self):
        real = Trainer.prove
        def prove(t, *args, **more):
            t.helper = True                                      # somebody has tapped Install after this tool had looked
            return real(t, *args, **more)
        self.t.log.clear()
        with mock.patch.object(Trainer, 'prove', prove):
            self.refuse('itself is installing', 'update', app(41))
        self.assertTrue(self.t.up)
        self.assertFalse([row for row in self.t.log if 'monkey' in row or 'install' == row.split()[0]])

    def test_neither_works(self):
        real = Trainer.install
        with mock.patch.object(Trainer, 'install', lambda t, how, raw: b'Failure [NO_SPACE]' if '-d' in how else real(t, how, raw)), self.assertRaisesRegex(ValueError, 'Nobody lifts now'):
            self.do('update', app(41, answers=False))

    def test_an_app_that_updated_itself(self):
        self.t.apps[PACKAGE] = app(41)
        self.assertIn('version code 41', self.do('check'))
        self.do('update', app(42))
        self.t.apps[PACKAGE] = app(43, signer=OTHERS)
        self.t.stop()
        self.refuse('another key', 'update', app(44))


class Papers(Case):
    def test_a_permit_asks_for_every_proof(self):
        c = validate(dict(format=2, unit='1' * 64, motor='a' * 64, signer=OURS))
        rows = []
        for i, stage in enumerate(STAGES):
            self.assertEqual('permit=1\nunit=%s\nmotor=%s\nenrollment=%s\nstage=%s\nserver=8744\nmusic=8758\nothers=' % ('1' * 64, 'a' * 64, 'a' * 32 if i else '', stage), permit(self.path, c, stage))
            if i == 3:
                break
            for later in STAGES[i + 1:]:
                with self.assertRaisesRegex(ValueError, 'missing'):
                    permit(self.path, c, later)
            rows.append(dict(stage=stage, binding=commission.binding(c), enrollment='a' * 32, proof='OFF', supervised=True, apk='d' * 64, firmware='5.2.18.0'))
            write_json(proofs(self.path), dict(format=2, proofs=rows))
        for key in ('unit', 'motor', 'signer'):
            with self.assertRaises(ValueError):
                permit(self.path, dict(c, **{key: 'd' * 64}), 'full')
        for key, value in dict(supervised=False, proof='ON', stage='watch', enrollment='e' * 32, apk='e' * 64, firmware='').items():
            write_json(proofs(self.path), dict(format=2, proofs=rows[:-1] + [dict(rows[-1], **{key: value})]))
            with self.assertRaises(ValueError):
                previous(proofs(self.path), c)

    def test_settings(self):
        self.assertEqual(DEFAULTS, validate({}))
        for bad in (dict(unit='123'), dict(serverPort='8744'), dict(serverPort=0), dict(serverPort=8758), dict(what=1), dict(format=3), dict(repository='https://example.org/a'),
                    dict(repository='a/..'), dict(otherApps=['no package']), dict(otherApps=[PACKAGE]), dict(otherApps=['org.example\n'])):
            with self.assertRaises(ValueError, msg=str(bad)):
                validate(dict(dict(format=2), **bad))
        with self.assertRaises(ValueError):
            validate([])
        self.path.write_text('{"format": 2, "serverPort": 1, "serverPort": 2}')
        with self.assertRaisesRegex(ValueError, 'twice'):
            commission.load(self.path)

    def test_where_the_releases_are(self):
        self.assertRegex(release.repository(), '^' + release.REPOSITORY + '$')            # of this project
        home = self.folder / 'release.json'
        with mock.patch.object(release, 'HOME', home):
            for text in ('{"repository": "a/.."}', '{"repository": "https://github.com/a/b"}', '{"repository": 1}', '{}', '[]', '{', None):
                home.unlink(missing_ok=True) if text is None else home.write_text(text)
                with self.assertRaisesRegex(ValueError, 'does not know where'):
                    commission.source(DEFAULTS)
            home.write_text('{"repository": "some-body/home-gym"}')
            self.assertEqual('some-body/home-gym', commission.source(DEFAULTS))
            self.assertEqual('a/b', commission.source(dict(DEFAULTS, repository='a/b')))

    def test_the_older_tool(self):
        self.path.write_text(json.dumps(dict(unit='1' * 64, stage='full')))
        self.refuse('older tool', 'check')
        self.path.unlink()
        self.at('neutral')
        proofs(self.path).write_text(json.dumps(self.rows()))    # a plain list was the older way
        self.refuse('older tool', 'attest', stage='neutral')

    def test_a_proof_is_new_and_limited(self):
        good = LINE % ('once', 'FULL', 50, 1, 'ok', 'armed', 40, OURS, 'trial', 'OFF')
        proof(good, 'once', 'trial', OURS, True)
        for bad in ('ask=old', 'verdict=UNKNOWN', 'verdict=ON', 'docked=0', 'level=WATCH', 'base=6.0', 'cap=100', 'permit=full', 'key=' + OTHERS, 'app=-', 'guard=-'):
            with self.assertRaises(ValueError):
                proof(' '.join(bad if w.split('=')[0] == bad.split('=')[0] else w for w in good.split()), 'once', 'trial', OURS, True)
        for bad in (good + ' verdict=OFF', good + ' what', ''):
            with self.assertRaises(ValueError):
                proof(bad, 'once', 'trial')

    def test_a_computer_without_a_trainer(self):
        with mock.patch.dict(os.environ, HOMEGYM_NO_TRAINER='1'), self.assertRaisesRegex(ValueError, 'disabled'):
            USB('')

    def test_where_adb_is(self):
        tools = self.folder / 'sdk' / 'platform-tools'
        tools.mkdir(parents=True)
        (tools / 'adb').write_text('#!/bin/sh\n')
        (tools / 'adb').chmod(0o755)
        for where in (dict(PATH=str(tools)), dict(PATH='', ANDROID_HOME=str(tools.parent)), dict(PATH='', ANDROID_SDK_ROOT=str(tools.parent))):
            with mock.patch.dict(os.environ, where, clear=True):
                self.assertEqual([str(tools / 'adb'), '-d'], USB('').args)
                self.assertEqual([str(tools / 'adb'), '-s', 'emulator-5570'], USB('emulator-5570').args)
        with mock.patch.dict(os.environ, dict(PATH=''), clear=True), self.assertRaisesRegex(ValueError, 'adb is missing'):
            USB('')


class GitHub(http.server.BaseHTTPRequestHandler):
    pages, seen = {}, []

    def do_GET(self):
        self.seen.append((self.path, dict(self.headers)))
        body = self.pages.get(self.path)
        if isinstance(body, str):
            self.send_response(302)
            self.send_header('Location', body)
            body = b''
        else:
            self.send_response(200 if body is not None else 404)
        self.end_headers()
        self.wfile.write(body or b'')

    def log_message(self, *args): pass


class Releases(Case):
    def setUp(self):
        super().setUp()
        server = http.server.HTTPServer(('127.0.0.1', 0), GitHub)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.here = 'http://127.0.0.1:%d' % server.server_port
        for name, value in dict(LATEST=self.here + '/repos/%s/releases/latest', allowed=lambda url: url.startswith(self.here)).items():
            patch = mock.patch.object(release, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        patch = mock.patch.object(release, 'repository', lambda: 'somebody/home-gym-trainer')
        patch.start()
        self.addCleanup(patch.stop)
        self.raw = app(41)
        self.publish()

    def publish(self, raw=None, assets=None, **other):
        raw = raw or self.raw
        info = dict(dict(format=1, version='0.41', code=41, file='home-gym-0.41.apk', size=len(self.raw), sha256=sha(self.raw), signer=OURS, motorRevision=1, server='1.1', notes=['New', 7, 'odd\x1b[2J']), **other)
        assets = assets or [dict(name=n, browser_download_url=self.here + '/d/' + n) for n in ('update.json', info['file'])]
        GitHub.pages, GitHub.seen = {'/repos/somebody/home-gym-trainer/releases/latest': json.dumps(dict(assets=assets)).encode(),
                                     '/d/update.json': json.dumps(info).encode(), '/d/' + info['file']: '/objects/1', '/objects/1': raw}, []

    def latest(self):
        return release.latest('somebody/home-gym-trainer', self.folder)

    def test_install_and_update_fetch_it(self):
        self.paired()
        with contextlib.redirect_stdout(io.StringIO()) as said:
            self.assertIn('Version 0.41', self.do('install'))
        self.assertEqual('Version 0.41. It works with home server 1.1 or newer. New:\n- New\n', said.getvalue())
        self.assertEqual(self.raw, self.t.apps[PACKAGE])
        self.assertEqual({('User-Agent', 'home-gym')}, {(k, v) for _, headers in GitHub.seen for k, v in headers.items() if k not in ('Host', 'Accept-Encoding', 'Connection')})
        GitHub.seen.clear()
        self.assertEqual(self.raw, self.latest().path.read_bytes())
        self.assertNotIn('/objects/1', [path for path, _ in GitHub.seen])       # it is here already

    def test_one_signed_by_somebody_else(self):
        self.publish(signer=OTHERS)
        self.paired()
        with self.assertRaisesRegex(ValueError, 'not signed with the key of this release'), contextlib.redirect_stdout(io.StringIO()):
            self.do('install')
        self.assertEqual('none', self.t.level())

    def test_what_is_refused(self):
        for why, more in (('damaged', dict(raw=self.raw[:-1])), ('too long', dict(raw=self.raw + b'x')), ('damaged', dict(raw=b'x' * len(self.raw))), ('what it is', dict(file='../evil.apk')),
                          ('what it is', dict(size=61 << 20)), ('what it is', dict(format=2)), ('what it is', dict(code='41')), ('another version', dict(code=42)), ('too long', dict(notes=['x' * (65 << 10)])),
                          ('incomplete', dict(assets=[dict(name='update.json', browser_download_url=self.here + '/d/update.json')])),
                          ('not an address', dict(assets=[dict(name='update.json', browser_download_url='http://localhost/update.json')])), ('fetched', dict(assets=[dict(name='update.json', browser_download_url=self.here + '/gone')]))):
            self.publish(**more)
            with self.subTest(more.keys()), self.assertRaisesRegex(ValueError, why):
                self.latest()
            [p.unlink() for p in self.folder.glob('home-gym-0.41.apk') if 'code' in more]
            self.assertEqual([], list(self.folder.glob('*.apk')))
        self.publish()
        GitHub.pages['/d/home-gym-0.41.apk'] = 'http://localhost/objects/1'
        with self.assertRaisesRegex(ValueError, 'somewhere else'):
            self.latest()


class Addresses(unittest.TestCase):
    def test_only_github(self):
        for good in ('https://github.com/a', 'https://api.github.com/a', 'https://objects.githubusercontent.com/a?b'):
            self.assertTrue(release.allowed(good))
        for bad in ('http://github.com/a', 'https://github.com.example.org/a', 'https://githubusercontent.com.example.org', 'https://evilgithubusercontent.com', 'https://:@github.com/', 'https://github.com:444/', 'file:///etc/hosts', ''):
            self.assertFalse(release.allowed(bad), bad)


if __name__ == '__main__':
    unittest.main()
