#!/usr/bin/env python3
"""Walks commission.py from the first install to an update that doesn't work, on an emulator with Android 6 (API 23) and root in its adb.

  cd trainer-app && ./gradlew :app:assembleRelease :simulator:assembleRelease
  python3 tools/try_commission.py --serial emulator-5554

It signs both with a key it throws away, so it needs JDK and Android SDK (ANDROID_HOME), and it removes Home Gym and the simulated trainer from that
emulator first. Real here: Android's installer, SELinux, the permit with its owner and mode, the app reading it, the proof line. Made up: the
kind of tablet, su (adb itself is root there), and level, cap and the 5 lb in the proof line, because the app gives an emulator everything whatever its permit says."""
import argparse
import io
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import tempfile
import uuid
import zipfile

import commission
import release
from commission import FILES, MAKER, PACKAGE, SERVICE, command

REPO = Path(__file__).resolve().parents[2]
SIMULATOR, STANDIN = 'local.locallift.pc.mcb.simulator', 'com.android.calculator2'     # they play the motor service and the maker's app
BUILT = {PACKAGE: REPO / 'trainer-app/app/build/outputs/apk/release/app-release-unsigned.apk', SIMULATOR: REPO / 'simulator/build/outputs/apk/release/simulator-release-unsigned.apk'}


class Emulator(commission.USB):
    def __init__(self, serial):
        commission.need(serial.startswith('emulator-'), 'only an emulator')
        self.args = [commission.find_adb(), '-s', serial]
        super().adb('root')
        super().adb('wait-for-device')

    def adb(self, *args):
        said = super().adb(*(str(a).replace(SERVICE, SIMULATOR).replace(MAKER, STANDIN) if args[0] == 'shell' else a for a in args))
        return said.replace(SIMULATOR.encode(), SERVICE.encode()).replace(STANDIN.encode(), MAKER.encode()) if args[0] == 'shell' else said

    def file(self, package):
        path = self.read('pm path ' + package)[8:].replace(SERVICE, SIMULATOR)
        return super().adb('exec-out', 'cat', path) if path else super().file(package)

    def read(self, text):
        return 'mt8163' if text == 'getprop ro.hardware' else super().read(text)

    def root(self, text):
        return self.read('sh -c ' + shlex.quote(text))

    def ask(self, nonce):
        self.line = line = super().ask(nonce)
        stage = commission.words(line).get('permit', '')
        for key, value in dict(level=dict(trial='FULL', none='WATCH', damaged='WATCH').get(stage, stage.upper()), cap='1000' if stage == 'full' else '50', base='5.0').items():
            line = re.sub(r'\b%s=\S+' % key, key + '=' + value, line)
        return line

    def open(self, package):
        super().open(package)
        if 'stage=watch' in self.text('permit') and not self.text('watch-enrollment'):      # the app only does this on a trainer
            self.root('cd {0} && echo {1} > watch-enrollment && chown $(stat -c %u:%g .) watch-enrollment'.format(FILES, uuid.uuid4().hex))


class Signer:
    def __init__(self, folder):
        self.folder, self.key = folder, folder / 'throwaway.jks'
        self.tools = sorted((Path(os.environ['ANDROID_HOME']) / 'build-tools').glob('[0-9]*'))[-1]
        command('keytool', '-genkeypair', '-keystore', self.key, '-storepass', 'throwaway', '-alias', 'a', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '30', '-dname', 'CN=throwaway')

    def sign(self, name, raw):
        path = self.folder / name
        path.with_suffix('.raw').write_bytes(raw)
        command(self.tools / 'zipalign', '-f', '4', path.with_suffix('.raw'), path)
        command(self.tools / 'apksigner', 'sign', '--ks', self.key, '--ks-pass', 'pass:throwaway', path)
        return path


def changed(raw, code, works=True):
    """The same app with another version code. works=False: without its program, so that it crashes at once."""
    out = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as old, zipfile.ZipFile(out, 'w') as new:
        now = struct.pack('<HBBI', 8, 0, 0x10, release.manifest(old.read('AndroidManifest.xml'))['versionCode'])
        for one in old.infolist():
            data = old.read(one)
            if one.filename == 'AndroidManifest.xml':
                at = data.index(now)                       # the version is the first number in there
                data = data[:at + 4] + struct.pack('<I', code) + data[at + 8:]
            if works or not one.filename.endswith('.dex'):
                new.writestr(one, data)
    return out.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--serial', default='emulator-5554')
    usb = Emulator(parser.parse_args().serial)
    with tempfile.TemporaryDirectory() as folder:
        folder = Path(folder)
        try:
            walk(usb, folder)
        finally:
            usb.root('pm enable ' + MAKER)


def walk(usb, folder):
    signer, raw = Signer(folder), BUILT[PACKAGE].read_bytes()
    first = signer.sign('first.apk', raw)
    code = release.look(first).code
    older, newer, dead = (signer.sign(name + '.apk', changed(raw, code + more, works)) for name, more, works in (('older', -1, True), ('newer', 1, True), ('dead', 2, False)))

    def do(action, refused='', **more):
        print('--- ' + action, *('%s=%s' % (k, v.name if k == 'apk' else v) for k, v in more.items()))
        args = dict(settings=folder / 'trainer.json', apk=None, motor_sha=None, stage=None, firmware=commission.FIRMWARE, owner_approved=True, supervised_pass=True, unseen=False, again=False)
        try:
            print(commission.run(argparse.Namespace(action=action, **{**args, **more}), usb))
        except ValueError as why:
            print('Stopped: %s' % why)
            assert refused and refused in str(why), 'this should have worked'
        else:
            assert not refused, 'this should have been refused'

    def said(what, permit):
        usb.root('am force-stop ' + PACKAGE)
        usb.ask(uuid.uuid4().hex)
        got = commission.words(usb.line).get('permit')
        print('%s: permit=%s' % (what, got))
        assert got == permit, usb.line

    for package in (PACKAGE, SIMULATOR):
        usb.read('pm uninstall ' + package)
    usb.root('pm enable ' + MAKER)
    command(*usb.args, 'install', signer.sign('simulator.apk', BUILT[SIMULATOR].read_bytes()))
    print('SELinux:', usb.read('getenforce'))
    do('pair')
    do('pair', motor_sha=usb.digest(SERVICE))
    do('install', 'another training app', apk=first)
    usb.root('pm disable-user --user 0 ' + MAKER)
    do('install', apk=first)
    print(usb.line)
    print(usb.root('ls -lZ {0}permit; cat {0}permit'.format(FILES)))
    permit = FILES + 'permit'
    user = usb.root('stat -c %u ' + FILES[:-1])
    for what, how in (('of the app itself', 'chown %s %s' % (user, permit)), ('of the app itself, only to read', 'chmod 0440 ' + permit), ('of root again', 'chown 0 {0}; chmod 0640 {0}'.format(permit)),
                      ('writable for the app', 'chmod 0660 ' + permit), ('right again', 'chmod 0640 ' + permit),
                      ('a link to the right one', 'mv {0} {0}.real; ln -s {0}.real {0}'.format(permit)), ('in its place again', 'mv -f {0}.real {0}'.format(permit)),
                      ('cut in half', 'cp {0} {0}.real; dd if={0}.real of={0} bs=180 count=1'.format(permit)), ('gone', 'rm {0} {0}.real'.format(permit))):
        usb.root(how)
        said('the permit ' + what, 'watch' if 'again' in what else 'none' if what == 'gone' else 'damaged')
    text = '\\n'.join(commission.permit(folder / 'trainer.json', commission.load(folder / 'trainer.json'), 'watch').replace('stage=watch', 'stage=full').splitlines()).replace('enrollment=', 'enrollment=' + 'a' * 32)
    usb.read("su %s sh -c \"umask 077; printf '%s\\n' > %s\"" % (user, text, permit))
    print(usb.root('ls -lZ ' + permit))
    said('one for full that the app wrote', 'damaged')
    do('check')
    do('apply', unseen=True)
    do('attest', 'in order', stage='neutral')
    for stage in commission.STAGES[:3]:
        do('attest', stage=stage)
        print(usb.line)
        do('attest', 'another stage', stage=stage)
    do('check')
    read = usb.read('logcat -d -s HomeGymPermit').splitlines()
    for process in ('', ':guard', ':proof'):
        last = [row for row in read if ' %s%s: ' % (PACKAGE, process) in row][-1]
        print(last)
        assert last.endswith(': full')
    do('update', 'nothing newer', apk=older)
    do('update', apk=newer)
    usb.root("cd {0} && mkdir -p shared_prefs && echo '<map />' > shared_prefs/try.xml && chown -R {1}:{1} shared_prefs && chcon -R $(ls -dZ files | grep -o 'u:object[^ ]*') shared_prefs"
             .format(commission.DATA, user))
    do('update', 'one before is back', apk=dead)
    labels = usb.root('ls -dZ {0}files {0}databases {0}databases/* {0}shared_prefs {0}shared_prefs/*'.format(commission.DATA)).splitlines()
    print(*labels, sep='\n')
    assert len({row.split()[3] for row in labels}) == 1 and any('try.xml' in row for row in labels) and not any('before' in row for row in usb.root('ls ' + commission.DATA).split()), labels
    do('check')
    do('back')
    do('forth')
    do('install', 'newer version', apk=first, again=True)
    do('apply', unseen=True)
    print('Everything as it should be')


if __name__ == '__main__':
    main()
