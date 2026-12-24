#!/usr/bin/env python3
"""Brings the app onto your trainer one supervised stage at a time: watch (only reads), neutral (5 lb setting, weight never on),
trial (weight on, 5 lb at most), full. Read docs/TRAINER.md first. It has only been used on the trainer of its authors.

  commission.py pair    --motor-sha SHA256    this trainer and its motor service go into trainer.json
  commission.py signer  --apk APP.apk         the key your releases are signed with goes into trainer.json
  commission.py install --apk APP.apk         puts a signed release of the next stage, or an update of a full one, on the trainer
  commission.py attest  --apk APP.apk --firmware 5.2.18.0 --supervised-pass      after your check: the proof the next stage needs
  commission.py back [--unseen]               weight proven off, Home Gym off, the maker's app on
  commission.py forth                         weight proven off, the maker's app off, Home Gym on
  commission.py check                         for the build: prints the settings, or says which proof is missing

Everything that talks to the trainer needs --owner-approved and a USB cable (or --device with the name "adb devices" shows).
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import time
import uuid

STAGES = ('watch', 'neutral', 'trial', 'full')
DEFAULTS = dict(unit='', motor='', signer='', installed='', stage='watch', serverPort=8744, musicPort=8758, otherApps=[])
PACKAGE = 'app.homegym'
FILES = '/data/data/' + PACKAGE + '/files/'
SERVICE = 'com.riptlabs.mcb.service'
MAKER = 'com.tonal.apps.machineclient2.beta'
FIRMWARE = '5.2.18.0'                                   # the only motor board this was ever used with
SETTINGS = Path(__file__).resolve().parents[1] / 'trainer.json'


def need(ok, reason):
    if not ok:
        raise ValueError(reason)


def unique(fields):
    need(len(dict(fields)) == len(fields), 'the same key is there twice')
    return dict(fields)


def write_json(path, value):
    fresh = path.with_name(path.name + '.new')
    with open(fresh, 'w', encoding='utf-8') as out:
        os.chmod(fresh, 0o600)
        json.dump(value, out, indent=1)
        out.write('\n')
        out.flush()
        os.fsync(out.fileno())
    os.replace(fresh, path)


# ---- the settings and the gate. No device

def validate(raw):
    need(isinstance(raw, dict), 'trainer.json must hold one object')
    unknown = sorted(raw.keys() - DEFAULTS.keys())
    need(not unknown, 'unknown setting ' + ', '.join(unknown))
    c = {**DEFAULTS, **raw}
    for key, usual in DEFAULTS.items():
        need(type(c[key]) is type(usual), key + ' must be ' + type(usual).__name__)
    for key in ('unit', 'motor', 'signer', 'installed'):
        need(not c[key] or re.fullmatch('[a-f0-9]{64}', c[key]), key + ' must be a SHA-256: 64 lowercase hexadecimal characters')
    need(c['stage'] in STAGES, 'stage must be one of ' + ', '.join(STAGES))
    for key in ('serverPort', 'musicPort'):
        need(1 <= c[key] <= 65535, key + ' must be between 1 and 65535')
    need(c['serverPort'] != c['musicPort'], 'serverPort and musicPort must differ')
    for app in c['otherApps']:
        need(isinstance(app, str) and re.fullmatch(r'[A-Za-z]\w*(\.[A-Za-z]\w*)+', app) and app not in (PACKAGE, SERVICE),
             'otherApps lists package names of other training apps')
    return c


def load(path):
    if not path.exists():
        return validate({})
    try:
        return validate(json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=unique))
    except (OSError, ValueError) as error:
        raise ValueError('%s: %s' % (path.name, error)) from None


def proofs(path):
    return path.with_name(path.stem + '-proofs.json')


def binding(c):
    pins = [c['unit'], c['motor'], c['signer']]
    need(all(pins), 'pair the trainer and name your signing key first')
    return hashlib.sha256('|'.join(pins).encode('ascii')).hexdigest()


def previous(path, c):
    """The proofs so far. Each belongs to this trainer, motor service, key and installation, or none counts."""
    if not path.exists():
        return []
    rows = json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=unique)
    need(isinstance(rows, list) and 1 <= len(rows) <= 3, 'the proofs are damaged')
    for i, row in enumerate(rows):
        need(isinstance(row, dict) and row.get('stage') == STAGES[i] and row.get('binding') == binding(c)
             and row.get('enrollment') == rows[0].get('enrollment') and row.get('proof') == 'OFF' and row.get('supervised') is True,
             'the proofs belong to another trainer, service, key or installation: start again with watch')
    return rows


def build(c, path, stage):
    """What the app is built with. Refuses a stage without the proof of every one before it."""
    need(stage in STAGES, 'unknown stage')
    result = {k: c[k] for k in ('unit', 'motor', 'serverPort', 'musicPort', 'otherApps')}
    result.update(stage=stage, enrollment='')
    if stage != 'watch':
        rows = previous(proofs(path), c)
        need(len(rows) >= STAGES.index(stage), 'the supervised proof of "%s" is missing' % STAGES[len(rows)])
        need(re.fullmatch('[a-f0-9]{32}', str(rows[0]['enrollment'])), 'the proofs are damaged')
        result['enrollment'] = rows[0]['enrollment']
    return result


def proof(line, nonce, stage):
    """One line of the app's reader (WeightProof). It has to be new, and to say that the weight is off."""
    pairs = [word.split('=', 1) for word in line.split()]
    need(all(len(x) == 2 for x in pairs) and len(dict(pairs)) == len(pairs), 'unreadable proof')
    said = dict(pairs)
    need(said.get('ask') == nonce and said.get('verdict') == 'OFF' and said.get('docked') == '1',
         'the weight is not proven off with the handles docked')
    if stage is None:
        return
    need(said.get('level') == ('FULL' if stage == 'trial' else stage.upper()), 'another stage is running')
    if stage != 'full':
        need(said.get('cap') == '50', 'this stage must be limited to 5 lb')
    if stage in ('neutral', 'trial'):
        need(said.get('base') == '5.0', 'the trainer does not hold 5 lb')


# ---- the release and the trainer

def command(*args):
    result = subprocess.run([str(a) for a in args], capture_output=True, timeout=120)
    need(result.returncode == 0, Path(args[0]).name + ' failed: ' + result.stderr.decode('utf-8', 'replace').strip()[-300:])
    return result.stdout


def inspect(sdk, apk):
    """(signing certificate, stage) of a release."""
    tools = sorted((sdk / 'build-tools').glob('[0-9]*'))
    need(tools, 'install the Android SDK build tools')
    said = command(tools[-1] / 'apksigner', 'verify', '--print-certs', apk).decode()
    pins = re.findall(r'Signer(?: #\d+|:) certificate SHA-256 digest: ([a-f0-9]{64})', said)
    need(len(pins) == 1, 'the release needs one signer')
    info = command(tools[-1] / 'aapt', 'dump', 'badging', apk).decode()
    need("package: name='" + PACKAGE + "'" in info and 'application-debuggable' not in info, 'use a signed release of Home Gym')
    tree = command(tools[-1] / 'aapt', 'dump', 'xmltree', apk, 'AndroidManifest.xml').decode()
    stage = re.search(r'"app.homegym.stage"[^\n]*\n[^\n]*android:value[^\n]*?="(watch|neutral|trial|full)"', tree)
    need(stage, 'the release does not name its stage')
    return pins[0], stage[1]


class USB:
    def __init__(self, sdk, device):
        need(not os.environ.get('HOMEGYM_NO_TRAINER'), 'HOMEGYM_NO_TRAINER is set: the trainer is disabled here')
        self.args = [sdk / 'platform-tools/adb', *(['-s', device] if device else ['-d'])]

    def adb(self, *args):
        return command(*self.args, *args)

    def read(self, text):
        return self.adb('shell', text).decode().strip()

    def root(self, text):
        return self.read('su -c ' + shlex.quote(text))

    def on(self):
        return {row[8:] for row in self.read('pm list packages -e').splitlines()}

    def digest(self, package):
        row = self.read('pm path ' + package)
        need(re.fullmatch(r'package:/[\w./=-]+\.apk', row), package + ' is not there as one file')
        raw = self.adb('exec-out', 'cat', row[8:])
        need(raw.startswith(b'PK'), 'the installed file cannot be read')
        return hashlib.sha256(raw).hexdigest()

    def idle(self, others):
        on = self.on()
        need(SERVICE in on, 'the motor service is not there')
        need(not on & {MAKER, *others}, 'another training app is switched on')
        need(self.root('test ! -e ' + FILES + 'workout-open && echo idle') == 'idle', 'a workout is open, or there is no root')

    def ask(self, nonce):
        self.root('am startservice -n ' + PACKAGE + '/app.homegym.WeightProof --es ask ' + nonce)
        for _ in range(50):
            time.sleep(.2)
            line = self.root('if test -f ' + FILES + 'weight-proof; then cat ' + FILES + 'weight-proof; fi')
            if line.startswith('ask=' + nonce + ' '):
                return line
        return ''

    def prove(self, stage):
        nonce = uuid.uuid4().hex
        line = self.ask(nonce)
        need(line, 'the app does not say whether the weight is off')
        proof(line, nonce, stage)

    def open(self, package):
        self.read('monkey -p ' + package + ' -c android.intent.category.LAUNCHER 1')


def pair(usb, path, c, reviewed):
    serial = usb.read('getprop ro.serialno')
    unit = hashlib.sha256(serial.encode()).hexdigest()
    need(serial and c['unit'] in ('', unit), 'this is another trainer')
    motor = usb.digest(SERVICE)
    need(reviewed == motor and c['motor'] in ('', motor), 'the motor service is not the file you looked at')
    write_json(path, dict(c, unit=unit, motor=motor))


def install(usb, path, c, stage, digest, apk):
    rows = previous(proofs(path), c)
    build(c, path, stage)
    usb.idle(c['otherApps'])
    there = 'package:' + PACKAGE in usb.read('pm list packages').splitlines()
    if there:
        old = usb.digest(PACKAGE)
        update = stage == 'full' and len(rows) == 3 and old == c['installed']
        need(update or rows and old == rows[-1]['apk'] and STAGES[len(rows)] == stage, 'the stage before this one is not the one installed and proven')
        need(usb.root('cat ' + FILES + 'watch-enrollment') == rows[0]['enrollment'], 'this is another installation')
        usb.prove('full' if update and old != rows[-1]['apk'] else rows[-1]['stage'])
    else:
        need(stage == 'watch' and not rows, 'the first one on a trainer only reads: stage watch')
    need(b'Success' in usb.adb('install', *(['-r'] if there else []), str(apk)), 'Android refused the app')
    need(usb.digest(PACKAGE) == digest, 'the installed file is another one')
    write_json(path, dict(c, installed=digest))


def attest(usb, path, c, stage, digest, firmware, passed):
    rows = previous(proofs(path), c)
    build(c, path, stage)
    need(len(rows) < 3 and STAGES[len(rows)] == stage, 'the stages go in order')
    need(passed and firmware == FIRMWARE, 'only after your supervised check, and only for motor board firmware ' + FIRMWARE)
    usb.idle(c['otherApps'])
    need(usb.digest(PACKAGE) == digest, 'another app file is installed')
    enrollment = usb.root('cat ' + FILES + 'watch-enrollment')
    need(re.fullmatch('[a-f0-9]{32}', enrollment) and (not rows or enrollment == rows[0]['enrollment']),
         'the app was never opened as watch, or this is another installation')
    usb.prove(stage)
    rows.append(dict(stage=stage, binding=binding(c), enrollment=enrollment, proof='OFF', supervised=True, apk=digest))
    write_json(proofs(path), rows)


def back(usb, unseen):
    nonce = uuid.uuid4().hex
    line = usb.ask(nonce) if PACKAGE in usb.on() else ''
    need(' verdict=ON' not in line, 'the weight is on: press the button on a handle first')
    if not (unseen and (not line or line.endswith('verdict=UNKNOWN'))):
        need(line, 'the app does not answer. If the weight is off and the handles are docked, use --unseen')
        proof(line, nonce, None)
    usb.root('am force-stop %s; pm disable-user --user 0 %s; pm enable %s' % (PACKAGE, PACKAGE, MAKER))
    on = usb.on()
    need(MAKER in on and PACKAGE not in on, "the maker's app could not be switched on")
    usb.open(MAKER)


def forth(usb, c):
    need(usb.digest(PACKAGE) == c['installed'], 'this app file was not installed with this tool')
    usb.root('pm enable ' + PACKAGE)
    try:
        usb.prove(None)
    except ValueError:
        usb.root('pm disable-user --user 0 ' + PACKAGE)
        raise
    usb.root('pm disable-user --user 0 %s; am force-stop %s' % (MAKER, MAKER))
    need(MAKER not in usb.on(), "the maker's app is still switched on")
    usb.open(PACKAGE)


def run(args, usb=None):
    path = args.settings.resolve()
    c = load(path)
    if args.action == 'check':
        print(json.dumps(build(c, path, c['stage'])))
        return
    sdk = Path(os.environ.get('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
    signer = stage = digest = None
    if args.action in ('signer', 'install', 'attest'):
        need(args.apk and args.apk.is_file(), 'name the signed release with --apk')
        signer, stage = inspect(sdk, args.apk)
        digest = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    if args.action == 'signer':
        need(stage == 'watch' and c['signer'] in ('', signer), 'use the first release, stage watch, signed with your own key')
        write_json(path, dict(c, signer=signer))
        return
    need(args.owner_approved, 'needs --owner-approved: your trainer, idle, and you beside it')
    usb = usb or USB(sdk, args.device)
    need(usb.read('getprop ro.hardware') == 'mt8163' and usb.read('getprop ro.build.version.sdk') == '23',
         'this is not the kind of trainer this app knows')
    if args.action == 'pair':
        pair(usb, path, c, args.motor_sha)
        return
    need(hashlib.sha256(usb.read('getprop ro.serialno').encode()).hexdigest() == c['unit'] and usb.digest(SERVICE) == c['motor'],
         'another trainer or another motor service: pair it first')
    if args.action == 'back':
        back(usb, args.unseen)
    elif args.action == 'forth':
        forth(usb, c)
    else:
        need(signer == c['signer'], 'signed with another key')
        if args.action == 'install':
            install(usb, path, c, stage, digest, args.apk)
        else:
            attest(usb, path, c, stage, digest, args.firmware, args.supervised_pass)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('action', choices=('pair', 'signer', 'install', 'attest', 'back', 'forth', 'check'))
    parser.add_argument('--settings', type=Path, default=SETTINGS)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--device', default='')
    parser.add_argument('--motor-sha')
    parser.add_argument('--firmware')
    parser.add_argument('--owner-approved', action='store_true')
    parser.add_argument('--supervised-pass', action='store_true')
    parser.add_argument('--unseen', action='store_true')
    try:
        run(parser.parse_args())
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit('Stopped: ' + str(error))


if __name__ == '__main__':
    main()
