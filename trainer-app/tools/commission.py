#!/usr/bin/env python3
"""Puts the app on your trainer and opens the weight one supervised stage at a time: watch (only reads), neutral (5 lb setting, weight
never on), trial (weight on, 5 lb at most), full. Read docs/TRAINER.md first. It has not been used on a real trainer yet.
Needs Python 3.11 and adb, nothing else.

  commission.py pair [--motor-sha SHA256]     says which trainer and motor service these are. With the SHA-256 they go into trainer.json
  commission.py install [--apk APP.apk]       the newest release, or this file, as stage watch. --again: once more from the beginning
  commission.py check                         only looks: the version, the stage, whether the weight is off, and what comes next
  commission.py attest --stage watch --firmware 5.2.18.0 --supervised-pass
                                              after your check of this stage: keeps the proof and opens the next stage
  commission.py apply                         gives the app the ports and other apps of trainer.json, or ends what a pulled cable cut off
  commission.py update [--apk APP.apk]        a newer version for an app at full. The old one comes back when the new one does not answer
  commission.py back [--unseen]               weight proven off, Home Gym off, the maker's app on
  commission.py forth                         weight proven off, the maker's app off, Home Gym on

What the app may do is in one file on the trainer, the permit, which only root can write. Everything that talks to the trainer needs
--owner-approved and a USB cable (or --device with the name "adb devices" shows).
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import time
import uuid

import release
from release import PACKAGE, need

STAGES = ('watch', 'neutral', 'trial', 'full')
DEFAULTS = dict(format=2, unit='', motor='', signer='', installed='', repository='', serverPort=8744, musicPort=8758, otherApps=[])
DATA = '/data/data/' + PACKAGE + '/'
FILES = DATA + 'files/'
SERVICE = 'com.riptlabs.mcb.service'
MAKER = 'com.tonal.apps.machineclient2.beta'
HELPER = '/data/adb/homegym/update'                     # there while tools/device/helper.sh installs a version itself
FIRMWARE = '5.2.18.0'                                   # the only motor board this was ever used with
SETTINGS = Path(__file__).resolve().parents[1] / 'trainer.json'
OLD = 'from the older tool, which built the app once for each stage. Those proofs do not count for this app. Move trainer.json and trainer-proofs.json away, then begin with pair'
AGAIN = 'To begin again with watch: install --again'
REFUSED = dict(UPDATE_INCOMPATIBLE='the app there is signed with another key. "adb uninstall %s" removes it, and with it every workout your home server does not have yet' % PACKAGE,
               VERSION_DOWNGRADE='the app there is a newer version', NO_CERTIFICATES='this file is not signed')
NEXT = dict(watch='Check the list "watch" in docs/TRAINER.md, then: attest --stage watch',
            neutral='Check the list "neutral" in docs/TRAINER.md, then: attest --stage neutral',
            trial='Check the list "trial" in docs/TRAINER.md, two of you, then: attest --stage trial',
            full='The weight limit in the app is 5 lb until you raise it. Do it step by step, with the list "full" in docs/TRAINER.md')

# Beside the old permit a new one is made ready: owner root, readable for the app, its label like that of its folder, because SELinux keeps the
# app from everything else. The rename is the moment, and whatever goes wrong before leaves the old one. The app is stopped before and after,
# so that none of its processes goes on with what it has read earlier.
GIVE = '''cd {files} && test ! -e workout-open && am force-stop {app} && rm -f permit.new && umask 077 && like= &&
for word in $(ls -dZ {files}); do case $word in u:object_r:*) like=$word;; esac; done && test -n "$like" &&
printf '%s\\n' {text} > permit.new && chown 0:$(stat -c %u {files}) permit.new && chmod 0640 permit.new && chcon $like permit.new && sync &&
test "$(cat permit.new)" = {text} && mv -f permit.new permit && sync && am force-stop {app} && echo given'''

# A newer version may change how the app stores things, and then the older one cannot read them. So a copy lies beside it until the new one works.
# The folder with the copy is also the sign for the helper on the trainer that the computer is at work, and the helper's own folder is its sign. Each
# makes its own first and then looks for the other's, so that never both go on.
KEEP = '''cd {data} && rm -rf before && mkdir -m 0700 before && if test -e {helper}; then rm -rf before; echo busy; exit; fi && am force-stop {app} && rm -f files/install-request &&
for d in databases shared_prefs; do test ! -d $d || cp -a $d before/ || exit 1; done; sync; echo kept'''
RESTORE = '''cd {data} && test -d before && am force-stop {app} && like= && for word in $(ls -dZ files); do case $word in u:object_r:*) like=$word;; esac; done && test -n "$like" &&
chcon -R $like before && for d in databases shared_prefs; do if test -d before/$d; then rm -rf $d.new; test ! -d $d || mv $d $d.new; mv before/$d $d || exit 1; fi; done;
rm -rf databases.new shared_prefs.new before; sync; echo restored'''


class WeightOn(ValueError):
    """Nothing may stop or replace the app now: it is what takes the weight off."""


class Busy(ValueError):
    """The helper on the trainer installs a version at this moment. Hands off."""
    def __init__(self):
        super().__init__('the trainer itself is installing a version. Wait a few minutes. If it stays like that, restart the trainer: then it finishes, or goes back')


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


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


# ---- the settings, the proofs and the permit. No device

def validate(raw):
    need(isinstance(raw, dict), 'trainer.json must hold one object')
    need(not raw or 'stage' not in raw and raw.get('format') == 2, 'this file is ' + OLD)
    unknown = sorted(raw.keys() - DEFAULTS.keys())
    need(not unknown, 'unknown setting ' + ', '.join(unknown))
    c = {**DEFAULTS, **raw}
    for key, usual in DEFAULTS.items():
        need(type(c[key]) is type(usual), key + ' must be ' + type(usual).__name__)
    for key in ('unit', 'motor', 'signer', 'installed'):
        need(not c[key] or re.fullmatch('[a-f0-9]{64}', c[key]), key + ' must be a SHA-256: 64 lowercase hexadecimal characters')
    need(not c['repository'] or re.fullmatch(release.REPOSITORY, c['repository'], re.A), 'repository must be a name like somebody/home-gym-trainer')
    for key in ('serverPort', 'musicPort'):
        need(1 <= c[key] <= 65535, key + ' must be between 1 and 65535')
    need(c['serverPort'] != c['musicPort'], 'serverPort and musicPort must differ')
    for app in c['otherApps']:
        need(isinstance(app, str) and re.fullmatch(r'[A-Za-z]\w*(\.[A-Za-z]\w*)+', app, re.A) and app not in (PACKAGE, SERVICE),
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
    need(all(pins), 'the app was not installed with this tool yet')
    return sha('|'.join(pins).encode('ascii'))


def previous(path, c):
    """The proofs so far. Each belongs to this trainer, motor service, signing key, installation and app file, or none counts."""
    if not path.exists():
        return []
    said = json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=unique)
    need(isinstance(said, dict) and said.get('format') == 2, path.name + ' is ' + OLD)
    rows = said.get('proofs')
    need(isinstance(rows, list) and 1 <= len(rows) <= 3, 'the proofs are damaged. ' + AGAIN)
    for i, row in enumerate(rows):
        need(isinstance(row, dict) and row.get('stage') == STAGES[i] and row.get('binding') == binding(c)
             and row.get('proof') == 'OFF' and row.get('supervised') is True and row.get('firmware') == FIRMWARE
             and all(row.get(k) == rows[0].get(k) for k in ('enrollment', 'apk')) and re.fullmatch('[a-f0-9]{32}', str(row.get('enrollment'))),
             'the proofs belong to another trainer, service, key or installation. ' + AGAIN)
    return rows


def permit(path, c, stage):
    """What the app gets for a stage, from the proofs on the disk. Refuses a stage without the proof of every one before it."""
    need(stage in STAGES, 'unknown stage')
    rows = previous(proofs(path), c)
    need(len(rows) >= STAGES.index(stage), 'the supervised proof of "%s" is missing' % STAGES[len(rows)])
    need(c['unit'] and c['motor'], 'pair the trainer first')
    text = '\n'.join('%s=%s' % row for row in (
        ('permit', 1), ('unit', c['unit']), ('motor', c['motor']), ('enrollment', rows[0]['enrollment'] if rows else ''), ('stage', stage),
        ('server', c['serverPort']), ('music', c['musicPort']), ('others', ','.join(c['otherApps']))))
    need(len(text) < 4096, 'otherApps is too long')
    return text


def words(line):
    pairs = [word.split('=', 1) for word in line.split()]
    need(all(len(x) == 2 for x in pairs) and len(dict(pairs)) == len(pairs), 'unreadable proof')
    return dict(pairs)


def proof(line, nonce, stage, signer='', alive=False):
    """One line of the app's reader (WeightProof). It has to be new, and to say that the weight is off. alive: and that the app itself runs
    with its guard, for the reader is a process of its own."""
    if ' verdict=ON' in line:
        raise WeightOn('the weight is on: press the button on a handle first. Still on? Pull the plug')
    said = words(line)
    need(said.get('ask') == nonce and said.get('verdict') == 'OFF' and said.get('docked') == '1',
         'the weight is not proven off with the handles docked')
    need(not signer or said.get('key') == signer, 'the app there is signed with another key')
    if stage is None:
        return said
    need(said.get('level') == ('FULL' if stage == 'trial' else stage.upper()) and said.get('permit') == stage, 'another stage is running: ' + said.get('permit', 'an older app'))
    if stage != 'full':
        need(said.get('cap') == '50', 'this stage must be limited to 5 lb')
    if stage in ('neutral', 'trial'):
        need(said.get('base') == '5.0', 'the trainer does not hold 5 lb')
    need(not alive or said.get('app') == 'ok' and said.get('guard') == 'armed', 'the app is open, but it or its guard does not hold the motor')
    return said


# ---- the trainer

def command(*args):
    result = subprocess.run([str(a) for a in args], capture_output=True, timeout=180)
    need(result.returncode == 0, Path(args[0]).name + ' failed: ' + (result.stderr or result.stdout).decode('utf-8', 'replace').strip()[-300:])
    return result.stdout


def find_adb():
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or ''
    found = shutil.which('adb') or shutil.which('adb', path=str(Path(sdk) / 'platform-tools') if sdk else '')
    need(found, 'adb is missing. It is part of the "SDK Platform Tools" of Android: put it into the PATH, or set ANDROID_HOME')
    return found


def source(c):
    """Where the releases are: what trainer.json says, or release.json."""
    found = c['repository'] or release.repository()
    need(found, 'this copy does not know where its releases are. Write "repository": "OWNER/NAME" into release.json, or download the app yourself and name it with --apk')
    return found


class USB:
    def __init__(self, device):
        need(not os.environ.get('HOMEGYM_NO_TRAINER'), 'HOMEGYM_NO_TRAINER is set: the trainer is disabled here')
        self.args = [find_adb(), *(['-s', device] if device else ['-d'])]

    def adb(self, *args):
        return command(*self.args, *args)

    def read(self, text):
        return self.adb('shell', text).decode('utf-8', 'replace').strip()

    def root(self, text):
        return self.read('su -c ' + shlex.quote(text))

    def on(self):
        return {row[8:] for row in self.read('pm list packages -e').splitlines()}

    def there(self):
        return 'package:' + PACKAGE in self.read('pm list packages').splitlines()

    def file(self, package):
        row = self.read('pm path ' + package)
        need(re.fullmatch(r'package:/[\w./=-]+\.apk', row), package + ' is not there as one file')
        raw = self.adb('exec-out', 'cat', row[8:])
        need(raw.startswith(b'PK'), 'the installed file cannot be read')
        return raw

    def digest(self, package):
        return sha(self.file(package))

    def idle(self, others):
        on = self.on()
        need(SERVICE in on, 'the motor service is not there')
        need(not on & {MAKER, *others}, 'another training app is switched on')
        said = self.root('if test -e {0}; then echo busy; elif test ! -e {1}workout-open; then echo idle; fi'.format(HELPER, FILES))
        if said == 'busy':
            raise Busy
        need(said == 'idle', 'a workout is open, or there is no root')

    def text(self, name):
        return self.root('if test -f {0}; then cat {0}; fi'.format(FILES + name))

    def ask(self, nonce):
        self.root('am startservice -n ' + PACKAGE + '/app.homegym.WeightProof --es ask ' + nonce)
        for _ in range(50):
            time.sleep(.2)
            line = self.text('weight-proof')
            if line.startswith('ask=' + nonce + ' '):
                return line
        return ''

    def prove(self, stage, signer='', alive=False, tries=1):
        """The app's proof that the weight is off, and that it runs at this stage. After a start it gets more than one try."""
        while True:
            nonce, tries = uuid.uuid4().hex, tries - 1
            try:
                line = self.ask(nonce)
                need(line, 'the app does not say whether the weight is off')
                return proof(line, nonce, stage, signer, alive)
            except WeightOn:
                raise
            except ValueError:
                if not tries:
                    raise
                time.sleep(2)

    def released(self, unseen, signer=''):
        """Before the app is stopped for good. unseen: the owner has looked, because it does not say anything. Never when it says "on"."""
        nonce = uuid.uuid4().hex
        line = self.ask(nonce)
        if unseen and (not line or line.endswith(' verdict=UNKNOWN')):
            return {}
        need(line, 'the app does not answer. If the weight is off and the handles are docked, use --unseen')
        return proof(line, nonce, None, signer)

    def put(self, apk, *how):
        """Android puts the file there as a whole or not at all."""
        try:
            said = self.adb('install', *how, apk)
            need(b'Success' in said, 'Android refused the app: ' + said.decode('utf-8', 'replace').strip()[-300:])
            self.root('sync')                              # Android leaves the file in memory for half a minute, and without it the app is gone after a power cut
        except ValueError as error:
            for word, why in REFUSED.items():
                need(word not in str(error), why)
            raise

    def give(self, text):
        need(self.root(GIVE.format(files=FILES[:-1], app=PACKAGE, text=shlex.quote(text))).endswith('given'), 'the permit could not be written. "check" says what counts now')

    def keep(self):
        said = self.root(KEEP.format(data=DATA[:-1], app=PACKAGE, helper=HELPER))
        if said.endswith('busy'):
            raise Busy
        need(said.endswith('kept'), 'there is no room for a copy of what the app has stored')

    def restore(self):
        need(self.root(RESTORE.format(data=DATA[:-1], app=PACKAGE)).endswith('restored'), 'what the app had stored did not come back')

    def forget(self):
        self.root('rm -rf ' + DATA + 'before')

    def take(self):
        """No permit, no motor."""
        need(self.root('am force-stop {1}; rm -f {0}permit {0}permit.new; sync; test ! -e {0}permit && echo taken'.format(FILES, PACKAGE)).endswith('taken'), 'the permit could not be removed')

    def open(self, package):
        self.read('input keyevent 224; monkey -p ' + package + ' -c android.intent.category.LAUNCHER 1')


# ---- what this tool does

def pair(usb, path, c, reviewed):
    serial = usb.read('getprop ro.serialno')
    unit = sha(serial.encode())
    need(serial and c['unit'] in ('', unit), 'this is another trainer than the one in trainer.json')
    motor = usb.digest(SERVICE)
    if not reviewed:
        return ('This trainer has the motor service %s\n%s\nSHA-256 %s\nThe app will work with exactly this file. Is this your trainer, and has nobody changed that service? Then:\n'
                '  pair --owner-approved --motor-sha %s' % (SERVICE, usb.read('pm path ' + SERVICE)[8:], motor, motor))
    need(reviewed == motor, 'the motor service is not the file you looked at')
    need(c['motor'] in ('', motor), 'the motor service has changed since this trainer was paired. No proof counts for the new one: read "When the motor service has changed" in docs/TRAINER.md')
    write_json(path, dict(c, unit=unit, motor=motor))
    return 'Paired. Next: install'


def install(usb, path, c, new, again, unseen):
    rows = [] if again else previous(proofs(path), c)
    usb.idle(c['otherApps'])
    there = usb.there()
    if there:
        now = usb.text('permit')
        need(again or not rows and (not now or '\nstage=watch\n' in now), 'the app is there and further than watch. A newer version: update. ' + AGAIN)
        if now or usb.text('watch-enrollment'):             # it was allowed to talk to the motor once
            usb.released(unseen)
    else:
        need(not rows, 'the proofs here are for an installation that is gone. ' + AGAIN)
    usb.take()
    usb.put(new.path, *(['-r'] if there else []))
    need(usb.digest(PACKAGE) == new.digest, 'the installed file is another one')
    # From here on it is a new installation for everybody: with another enrollment no earlier proof and no earlier permit counts.
    usb.root('rm -f ' + FILES + 'watch-enrollment')
    proofs(path).unlink(missing_ok=True)
    line = usb.ask(uuid.uuid4().hex)                        # this also makes the app's folder, with the right owner
    said = words(line)
    need(said.get('permit') == 'none' and said.get('code') == str(new.code) and re.fullmatch('[a-f0-9]{64}', said.get('key', '')), 'the app does not answer as it should: ' + (line or 'nothing'))
    need(new.signer in ('', said['key']), 'the app is not signed with the key of this release')
    c = dict(c, signer=said['key'], installed=new.digest)
    write_json(path, c)
    usb.read('appops set {0} WRITE_SETTINGS allow; pm grant {0} android.permission.ACCESS_COARSE_LOCATION'.format(PACKAGE))    # brightness, names of the Wi-Fi networks
    usb.give(permit(path, c, 'watch'))
    usb.open(PACKAGE)
    for _ in range(3):
        said = words(usb.ask(uuid.uuid4().hex))
        if said.get('permit') == 'watch' and said.get('level') == 'WATCH' and re.fullmatch('[a-f0-9]{32}', usb.text('watch-enrollment')):
            return 'Version %s is there at stage watch: it only reads. %s' % (new.version or new.code, NEXT['watch'])
        time.sleep(2)
    raise ValueError('the app is there but does not come up at stage watch. Look at its first page, then run install once more')


def mine(usb, path, c):
    """The proofs, if the app there is still the one they are about."""
    rows = previous(proofs(path), c)
    need(c['signer'] and usb.there(), 'the app was not installed with this tool yet')
    # An app at full may have updated itself. Android takes only the same key for that, and the reader names it.
    need(len(rows) == 3 or usb.digest(PACKAGE) == c['installed'], 'the app was changed since it was installed with this tool. ' + AGAIN)
    enrollment = usb.text('watch-enrollment')
    need(re.fullmatch('[a-f0-9]{32}', enrollment), 'the app did not come up at stage watch yet. Run install once more')
    need(not rows or enrollment == rows[0]['enrollment'], 'this is another installation than the one that was checked. ' + AGAIN)
    return rows, enrollment


def bring(usb, path, c, stage):
    """Weight is proven off. The app stops, gets the permit of this stage and has to say so; if it does not, it gets back the one it had."""
    text, before = permit(path, c, stage), usb.text('permit')
    usb.give(text)
    usb.open(PACKAGE)
    try:
        return usb.prove(stage, c['signer'], alive=stage != 'watch', tries=5)
    except WeightOn:
        raise
    except ValueError as why:
        if stage == 'watch' or before == text:
            raise
        usb.give(before) if before else usb.take()
        usb.open(PACKAGE)
        raise ValueError('the app does not run at stage %s (%s). It has the permit from before again' % (stage, why)) from None


def attest(usb, path, c, stage, firmware, passed):
    need(stage in STAGES[:3], 'name the stage you have checked: --stage watch, neutral or trial')
    need(passed and firmware == FIRMWARE, 'only after your supervised check, and only for motor board firmware ' + FIRMWARE)
    usb.idle(c['otherApps'])
    rows, enrollment = mine(usb, path, c)
    i = STAGES.index(stage)
    need(len(rows) >= i, 'the stages go in order: check "%s" first' % STAGES[len(rows)])
    said = usb.prove(stage, c['signer'])
    rows = rows[:i] + [dict(stage=stage, binding=binding(c), enrollment=enrollment, proof='OFF', supervised=True, firmware=firmware, apk=c['installed'], code=said.get('code'))]
    write_json(proofs(path), dict(format=2, proofs=rows))   # first here: a stage never runs without its proof
    bring(usb, path, c, STAGES[i + 1])
    return 'The proof of %s is kept. The app is at stage %s now. %s' % (stage, STAGES[i + 1], NEXT[STAGES[i + 1]])


def apply(usb, path, c, unseen):
    usb.idle(c['otherApps'])
    rows, _ = mine(usb, path, c)
    if not usb.released(unseen, c['signer']):               # nobody but the owner has seen that it is off: reading has to prove it first
        usb.take()
        bring(usb, path, c, 'watch')
    stage = STAGES[len(rows)]
    bring(usb, path, c, stage)
    return 'The app has the settings of trainer.json and is at stage %s. %s' % (stage, NEXT[stage])


def update(usb, path, c, new):
    usb.idle(c['otherApps'])
    rows, _ = mine(usb, path, c)
    need(len(rows) == 3, 'only an app at full is updated. Finish its stages, or begin again with the newer version: install --again')
    kept, there, limit, stored = path.with_name('home-gym-before.apk'), usb.file(PACKAGE), 0, False
    if sha(there) != new.digest:
        said = usb.prove('full', c['signer'])
        limit = int(said['cap'])
        need(new.code > int(said['code']), 'the app there is version code %s, this one is %d: nothing newer' % (said['code'], new.code))
        need(new.signer in ('', c['signer']), 'this release is signed with another key than the app there')
        part = kept.with_name(kept.name + '.part')
        part.write_bytes(there)
        os.replace(part, kept)
        try:
            usb.keep()
            stored = True
            usb.put(new.path, '-r')
        except Busy:
            raise
        except ValueError:
            usb.forget()
            usb.open(PACKAGE)                              # the old one is still there
            raise
    try:
        need(usb.digest(PACKAGE) == new.digest, 'the installed file is another one')
        usb.open(PACKAGE)
        said = usb.prove('full', c['signer'], alive=True, tries=5)
        need(said.get('code') == str(new.code), 'another version answers')
    except WeightOn:
        raise
    except ValueError as why:
        need(kept.is_file(), 'the new version does not answer (%s), and there is no older one here to put back. Use "back"' % why)
        try:
            if stored:                                     # by this very run: an older copy would lose what was lifted since
                usb.restore()
            usb.put(kept, '-r', '-d')
            usb.open(PACKAGE)
            usb.prove('full', c['signer'], alive=True, tries=5)
        except (ValueError, subprocess.SubprocessError) as worse:
            raise ValueError('the new version does not answer (%s), and with the one before it does not work either (%s). Nobody lifts now. Look at the trainer, '
                             'switch it off and on, then use "back"' % (why, worse)) from None
        raise ValueError('the new version does not answer (%s). The one before is back, and the weight is off' % why) from None
    usb.forget()
    write_json(path, dict(c, installed=new.digest))
    less = ' The weight limit is 5 lb per arm again, because this version controls weight in a new way.' if limit > int(said['cap']) else ''
    return 'Version %s is there and the weight is off.%s Begin with a light set.' % (new.version or new.code, less)


def check(usb, path, c):
    rows, _ = mine(usb, path, c)
    said = words(usb.ask(uuid.uuid4().hex))
    need(said, 'the app does not answer')
    stage = said.get('permit', 'an older app')
    lines = ['Home Gym, version code %s, stage %s.' % (said.get('code'), stage),
             dict(OFF='The weight is off' + (' and the handles are docked.' if said.get('docked') == '1' else ', but the handles are not docked.'), ON='THE WEIGHT IS ON.')
             .get(said.get('verdict'), 'The app cannot say whether the weight is off.'),
             'The app and its guard hold the motor.' if said.get('app') == 'ok' and said.get('guard') == 'armed' else '']
    if said.get('key') != c['signer']:
        lines.append('It is signed with another key than the one that was installed here.')
    elif stage not in STAGES:
        lines.append('What it may do cannot be read, so it leaves the motor alone. Next: apply')
    elif stage != STAGES[len(rows)]:
        lines.append('The proofs here are for stage %s. Next: apply' % STAGES[len(rows)])
    else:
        lines.append(NEXT[stage])
    return '\n'.join(filter(None, lines))


def back(usb, unseen):
    if PACKAGE in usb.on():
        usb.released(unseen)
    else:
        need(unseen, 'Home Gym is switched off already. If the weight is off and the handles are docked, use --unseen')
    usb.root('am force-stop %s; pm disable-user --user 0 %s; pm enable %s' % (PACKAGE, PACKAGE, MAKER))
    on = usb.on()
    need(MAKER in on and PACKAGE not in on, "the maker's app could not be switched on")
    usb.open(MAKER)
    return "The maker's app has the trainer. Home Gym keeps its stage: forth"


def forth(usb, path, c):
    rows, _ = mine(usb, path, c)
    usb.root('pm enable ' + PACKAGE)
    try:
        said = usb.prove(None, c['signer'])
        need(said.get('permit') in STAGES[:len(rows) + 1], 'the permit of the app is not one the proofs here allow. Run apply with the other app off')
    except ValueError:
        usb.root('pm disable-user --user 0 ' + PACKAGE)
        raise
    usb.root('pm disable-user --user 0 %s; am force-stop %s' % (MAKER, MAKER))
    need(MAKER not in usb.on(), "the maker's app is still switched on")
    usb.open(PACKAGE)
    return 'Home Gym has the trainer, stage %s.' % said['permit']


def run(args, usb=None):
    path = args.settings.resolve()
    c = load(path)
    need(args.owner_approved, 'needs --owner-approved: your trainer, idle, and you beside it')
    usb = usb or USB(args.device)
    need(usb.read('getprop ro.hardware') == 'mt8163' and usb.read('getprop ro.build.version.sdk') == '23',
         'this is not the kind of trainer this app knows')
    if args.action == 'pair':
        return pair(usb, path, c, args.motor_sha)
    need(sha(usb.read('getprop ro.serialno').encode()) == c['unit'], 'this is another trainer, or it was not paired yet: pair')
    if args.action == 'back':                               # the way home stays open, whatever has changed
        return back(usb, args.unseen)
    need(usb.digest(SERVICE) == c['motor'], 'the motor service has changed since this trainer was paired. Read "When the motor service has changed" in docs/TRAINER.md')
    if args.action == 'check':
        return check(usb, path, c)
    if args.action == 'attest':
        return attest(usb, path, c, args.stage, args.firmware, args.supervised_pass)
    if args.action == 'apply':
        return apply(usb, path, c, args.unseen)
    if args.action == 'forth':
        return forth(usb, path, c)
    new = release.look(args.apk) if args.apk else release.latest(source(c), path.parent)
    if new.server:
        print('\n- '.join(('Version %s. It works with home server %s or newer. New:' % (new.version, new.server), *new.notes)), flush=True)
    if args.action == 'install':
        return install(usb, path, c, new, args.again, args.unseen)
    return update(usb, path, c, new)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('action', choices=('pair', 'install', 'check', 'attest', 'apply', 'update', 'back', 'forth'))
    parser.add_argument('--settings', type=Path, default=SETTINGS)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--device', default='')
    parser.add_argument('--motor-sha')
    parser.add_argument('--stage', choices=STAGES[:3])
    parser.add_argument('--firmware')
    parser.add_argument('--owner-approved', action='store_true')
    parser.add_argument('--supervised-pass', action='store_true')
    parser.add_argument('--again', action='store_true')
    parser.add_argument('--unseen', action='store_true')
    try:
        print(run(parser.parse_args()))
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit('Stopped: ' + str(error))


if __name__ == '__main__':
    main()
