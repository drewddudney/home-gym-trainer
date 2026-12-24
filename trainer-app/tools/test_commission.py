"""The gates of commission.py, against a made-up trainer. Nothing here reaches adb.   python3 -B trainer-app/tools/test_commission.py"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import commission
from commission import DEFAULTS, MAKER, PACKAGE, SERVICE, STAGES, USB, build, previous, proof, proofs, validate, write_json

LINE = 'ask={0} up=9 level={1} cap={2} link=1 readings=50 racked=50 docked=1 base=5.0 app=ok guard=armed verdict=OFF'


def sha(data):
    return hashlib.sha256(data).hexdigest()


class Trainer:
    """What the tool sees of a trainer."""
    def __init__(self):
        self.prop = {'ro.serialno': '00004567', 'ro.hardware': 'mt8163', 'ro.build.version.sdk': '23'}
        self.files, self.off, self.workout = {SERVICE: b'PK motor', MAKER: b'PK maker'}, set(), False
        self.enrollment, self.stage, self.word, self.log = '', None, {}, []

    def on(self): return self.files.keys() - self.off
    def digest(self, package): return sha(self.files[package])

    def read(self, text):
        if text.startswith('getprop '): return self.prop[text[8:]]
        if text == 'pm list packages': return '\n'.join('package:' + p for p in self.files)
        self.log.append(text)
        return ''

    def root(self, text):
        self.log.append(text)
        for part in text.split('; '):
            if part.startswith('pm disable-user --user 0 '): self.off.add(part.split()[-1])
            if part.startswith('pm enable '): self.off.discard(part.split()[-1])
        if 'watch-enrollment' in text: return self.enrollment
        if 'workout-open' in text: return '' if self.workout else 'idle'
        return ''

    def adb(self, *args):
        self.files[PACKAGE] = Path(args[-1]).read_bytes()
        self.stage = self.files[PACKAGE].split()[-1].decode()
        self.enrollment = self.enrollment or 'a' * 32
        return b'Success'

    def ask(self, nonce):
        line = LINE.format(nonce, 'FULL' if self.stage == 'trial' else self.stage.upper(), 2000 if self.stage == 'full' else 50)
        return ' '.join('%s=%s' % (k, self.word.get(k, v)) for k, v in (w.split('=') for w in line.split())) if self.word is not None else ''

    prove = USB.prove
    idle = USB.idle
    open = USB.open


class Commissioning(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder, self.path, self.t = Path(folder.name), Path(folder.name) / 'trainer.json', Trainer()
        patch = mock.patch.object(commission, 'inspect', lambda sdk, apk: ('b' * 64, apk.read_bytes().split()[-1].decode()))
        patch.start()
        self.addCleanup(patch.stop)

    def do(self, action, stage=None, **more):
        args = dict(settings=self.path, apk=None, device='', motor_sha=None, firmware='5.2.18.0', owner_approved=True, supervised_pass=True, unseen=False)
        if stage:
            args['apk'] = self.folder / 'app.apk'
            args['apk'].write_bytes(b'PK ' + more.pop('text', '').encode() + b' ' + stage.encode())
        commission.run(argparse.Namespace(action=action, **{**args, **more}), self.t)

    def refuse(self, why, *args, **more):
        before = dict(self.t.files), self.path.read_text() if self.path.exists() else None
        with self.assertRaisesRegex(ValueError, why):
            self.do(*args, **more)
        self.assertEqual(before, (self.t.files, self.path.read_text() if self.path.exists() else None))

    def paired(self):
        self.do('pair', motor_sha=self.t.digest(SERVICE))
        self.do('signer', 'watch')
        self.t.off.add(MAKER)

    def test_the_whole_way_in_order(self):
        self.refuse('not the file', 'pair', motor_sha='c' * 64)
        self.refuse('owner', 'pair', motor_sha=self.t.digest(SERVICE), owner_approved=False)
        self.paired()
        for i, stage in enumerate(STAGES):
            for wrong in STAGES[i + 1:]:
                self.refuse('missing', 'install', wrong)
            self.do('install', stage)
            if stage == 'full':
                break
            self.refuse('order|missing', 'attest', STAGES[i + 1])
            self.refuse('supervised', 'attest', stage, supervised_pass=False)
            self.refuse('firmware', 'attest', stage, firmware='5.2.19.0')
            for key, value in dict(verdict='UNKNOWN', docked='0', level='OTHER', cap='2000').items():
                self.t.word = {key: value}
                self.refuse('', 'attest', stage)
            self.t.word = {}
            self.do('attest', stage)
        self.assertEqual(3, len(json.loads(proofs(self.path).read_text())))
        self.do('install', 'full', text='newer')                 # an update, from the file that was installed with this tool
        self.t.files[PACKAGE] = b'PK from elsewhere full'
        self.refuse('not the one installed', 'install', 'full', text='newest')

    def test_it_stops_when_something_is_in_the_way(self):
        self.refuse('pair|another', 'install', 'watch')
        self.paired()
        self.t.off.clear()
        self.refuse('another training app', 'install', 'watch')
        self.t.off.add(MAKER)
        self.t.workout = True
        self.refuse('workout', 'install', 'watch')
        self.t.workout = False
        self.t.prop['ro.serialno'] = '00004568'
        self.refuse('another trainer', 'install', 'watch')
        self.t.prop.update({'ro.serialno': '00004567', 'ro.hardware': 'other'})
        self.refuse('kind of trainer', 'install', 'watch')

    def test_a_new_installation_starts_again(self):
        self.paired()
        self.do('install', 'watch')
        self.do('attest', 'watch')
        self.t.enrollment = 'c' * 32                             # removed and installed once more
        self.refuse('another installation', 'install', 'neutral')
        self.t.enrollment = 'a' * 32
        self.t.word = {'verdict': 'ON'}
        self.refuse('not proven off', 'install', 'neutral')

    def test_back_and_forth(self):
        self.paired()
        self.do('install', 'watch')
        self.t.word = {'verdict': 'ON'}
        for unseen in (False, True):
            self.refuse('weight is on', 'back', unseen=unseen)
        self.t.word = None                                       # the app does not answer
        self.refuse('--unseen', 'back')
        self.do('back', unseen=True)
        self.assertEqual({SERVICE, MAKER}, self.t.on())
        self.refuse('does not say', 'forth')
        self.assertEqual({SERVICE, MAKER}, self.t.on())
        self.t.word = {}
        self.do('forth')
        self.assertEqual({SERVICE, PACKAGE}, self.t.on())
        self.do('back')
        self.assertEqual({SERVICE, MAKER}, self.t.on())

    def test_the_build_asks_for_every_proof(self):
        c = validate(dict(unit='1' * 64, motor='a' * 64, signer='b' * 64))
        rows = []
        for i, stage in enumerate(STAGES):
            self.assertEqual(bool(build(c, self.path, stage)['enrollment']), i > 0)
            if i == 3:
                break
            for later in STAGES[i + 1:]:
                with self.assertRaisesRegex(ValueError, 'missing'):
                    build(c, self.path, later)
            rows.append(dict(stage=stage, binding=commission.binding(c), enrollment='a' * 32, proof='OFF', supervised=True))
            write_json(proofs(self.path), rows)
        for key in ('unit', 'motor', 'signer'):
            with self.assertRaises(ValueError):
                build(dict(c, **{key: 'd' * 64}), self.path, 'full')
        for key, value in dict(supervised=False, proof='ON', stage='watch', enrollment='e' * 32).items():
            write_json(proofs(self.path), rows[:-1] + [dict(rows[-1], **{key: value})])
            with self.assertRaises(ValueError):
                previous(proofs(self.path), c)

    def test_settings(self):
        self.assertEqual(DEFAULTS, validate({}))
        for bad in (dict(stage='FULL'), dict(unit='123'), dict(serverPort='8744'), dict(serverPort=0), dict(serverPort=8758), dict(what=1),
                    dict(otherApps=['no package']), dict(otherApps=[PACKAGE]), []):
            with self.assertRaises(ValueError):
                validate(bad)
        self.path.write_text('{"stage": "watch", "stage": "full"}')
        with self.assertRaisesRegex(ValueError, 'twice'):
            commission.load(self.path)

    def test_a_proof_is_new_and_limited(self):
        good = LINE.format('once', 'FULL', 50)
        proof(good, 'once', 'trial')
        for bad in ('ask=old', 'verdict=UNKNOWN', 'verdict=ON', 'docked=0', 'level=WATCH', 'base=6.0', 'cap=100'):
            with self.assertRaises(ValueError):
                proof(' '.join(bad if w.split('=')[0] == bad.split('=')[0] else w for w in good.split()), 'once', 'trial')

    def test_a_computer_without_a_trainer(self):
        with mock.patch.dict(os.environ, HOMEGYM_NO_TRAINER='1'), self.assertRaisesRegex(ValueError, 'disabled'):
            USB(Path('/nowhere'), '')


if __name__ == '__main__':
    unittest.main()
