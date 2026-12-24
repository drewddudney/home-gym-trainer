#!/usr/bin/env python3
"""Plays Home Gym through once on an emulator: a new household with two made-up people, a server on this computer, a simulated
trainer. Nothing here talks to a real trainer, and it refuses every device that is not an emulator.

  python3 trainer-app/tools/try_it.py [--serial emulator-5554] [--pictures DIR] [--keep] [STEP ...]
  python3 trainer-app/tools/try_it.py [--serial emulator-5554] --pull 10

Before it: an emulator with Android 6 (API 23, 1080 x 1920) that is running, and both builds:
  cd trainer-app && ./gradlew :app:assembleDebug :simulator:assembleDebug
adb comes from ANDROID_HOME or the path.
It installs the app there and clears what the app has stored on that emulator. Without steps it does them all, in this order:
people, program, free, build, workout, partner, crash. --keep leaves server and app running.
--pull is for trying it by hand: in the workout that is open, weight on with the button of the handle, that many reps, weight off.
"""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

REPO = Path(__file__).resolve().parents[2]
APP, SIMULATOR = 'app.homegym', 'local.locallift.pc.mcb.simulator'
APKS = {APP: REPO / 'trainer-app/app/build/outputs/apk/debug/app-debug.apk',
        SIMULATOR: REPO / 'simulator/build/outputs/apk/debug/simulator-debug.apk'}
SETTINGS = REPO / 'trainer-app/trainer.json'
PEOPLE = 'Alex', 'Sam'
REST = '00000000-0000-0000-0000-000000000005'            # the row of a break in a workout
TABLET = 'test-tablet'                                    # what the app calls itself on an emulator
WORKOUT = 'Try It'
MOVES = 'Bench Press', 'Seated Row'
PROGRAM = 'First Month'                                   # of starter/programs.json
PILL = 540, 1286                                          # the button above the dial of the workout page
STEPS = {}


def step(f):
    STEPS[f.__name__] = f
    return f


def wait(test, seconds, what):
    end = time.time() + seconds
    while True:
        value = test()
        if value:
            return value
        if time.time() > end:
            raise AssertionError('waited %d s for %s; on screen: %s; the app says: %s'
                                 % (seconds, what, [t for t, _ in tablet.labels()][:25], log.lines[-6:]))
        time.sleep(.15)


class Tablet:
    def __init__(self, serial, pictures):
        home = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
        self.adb_ = str(Path(home) / 'platform-tools/adb') if home else shutil.which('adb')
        self.serial, self.pictures, self.count = serial, pictures, 0
        if not serial.startswith('emulator-') or self.sh('getprop ro.hardware').strip() not in ('ranchu', 'goldfish'):
            raise SystemExit(serial + ' is not a running emulator. This script never touches anything else.')
        if self.sh('getprop ro.build.version.sdk').strip() != '23':
            print('Note: the app is made for Android 6 (API 23), this emulator has something else.')

    def adb(self, *args, raw=False, timeout=180):
        r = subprocess.run([self.adb_, '-s', self.serial, *map(str, args)], capture_output=True, timeout=timeout)
        return r.stdout if raw else (r.stdout + r.stderr).decode('utf-8', 'replace').replace('\r', '')

    def sh(self, command):
        return self.adb('shell', command)

    def install(self, package):
        apk = APKS[package]
        if not apk.is_file():
            raise SystemExit('No %s. Build it first, see the top of this file.' % apk)
        said = self.adb('install', '-r', apk)
        if 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' in said:   # signed with another computer's debug key
            self.adb('uninstall', package)
            said = self.adb('install', '-r', apk)
        assert 'Success' in said, said[-300:]

    def labels(self):
        """[(words, box)] of everything on the screen."""
        raw = self.sh('uiautomator dump --compressed /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml')
        try:
            nodes = ET.fromstring(raw[raw.find('<?xml'):]).iter('node')
        except ET.ParseError:
            return []
        return [(t, tuple(map(int, re.findall(r'\d+', n.get('bounds', ''))))) for n in nodes
                for t in dict.fromkeys((n.get('content-desc'), n.get('text'))) if t]

    def see(self, text, seconds=10):
        """The box of what begins with these words, the shortest match first."""
        def there():
            hits = [x for x in self.labels() if x[0].lower().startswith(text.lower()) and x[1][3] - x[1][1] > 8]
            return min(hits, key=lambda x: len(x[0]))[1] if hits else None
        return wait(there, seconds, repr(text))

    def shows(self, text):
        return any(text.lower() in t.lower() for t, _ in self.labels())

    def tap(self, *where):
        if isinstance(where[0], str):
            b = self.see(*where)
            where = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
        self.sh('input tap %d %d' % where)
        time.sleep(.35)

    def back(self):
        self.sh('input keyevent 4')
        time.sleep(.5)

    def type(self, text):
        """On the app's own keyboard."""
        for c in text:
            self.tap('Space' if c == ' ' else c)

    def picture(self, name):
        if self.pictures:
            self.count += 1
            (self.pictures / ('%02d_%s.png' % (self.count, name))).write_bytes(self.adb('exec-out', 'screencap', '-p', raw=True))

    def open(self, person, look=False):
        self.sh('am force-stop ' + APP)
        self.sh('input keyevent 224')
        said = self.sh('am start -W -n %s/.MainActivity' % APP)
        assert 'Status: ok' in said, said
        wait(lambda: self.shows('Start as ' + person) or self.shows('End Workout'), 25, 'the first page')
        if self.shows('The app was restarted'):
            self.back()
        if self.shows('End Workout'):                       # one that was cut off opens again, paused
            self.tap('End Workout')
            self.tap('Discard workout')
            if self.shows('Discard workout?'):              # asks again when something was lifted
                self.tap('Discard workout')
            wait(lambda: self.labels() and not self.shows('End Workout') and not self.shows('Discard workout'), 10, 'the end of the workout')
            time.sleep(1)
            return self.open(person, look)
        if look:
            time.sleep(1)
            self.picture('people')
        self.tap('Start as ' + person)

    def workout(self):
        """The newest workout as the app has it on its disk: dict(id, ended, turns, at, left, activities)."""
        with tempfile.TemporaryDirectory() as folder:
            for end in ('', '-wal', '-shm'):
                raw = self.adb('exec-out', 'run-as', APP, 'cat', 'databases/lift.db' + end, raw=True)
                if raw and b'No such file' not in raw[:200]:
                    (Path(folder) / ('lift.db' + end)).write_bytes(raw)
            try:
                db = sqlite3.connect(Path(folder) / 'lift.db')
                row = db.execute('SELECT id,ended,checkpoint FROM workout ORDER BY began DESC LIMIT 1').fetchone()
                mine = db.execute('SELECT id FROM activity WHERE workout=? ORDER BY lifter', row[:1]).fetchall() if row else []
            except sqlite3.DatabaseError:                 # the three files were not read at one moment
                return None
            finally:
                db.close()
        if not row:
            return None
        return dict(json.loads(row[2] or '{}'), id=row[0], ended=row[1], activities=[m[0] for m in mine])


class Log:
    """What the app says while it runs: "phase READY turn 3" of the motor link, "stage REST turn 4" of the workout page."""
    def __init__(self):
        self.lines = []
        self.reader = subprocess.Popen([tablet.adb_, '-s', tablet.serial, 'logcat', '-v', 'raw', '-T', '1', '-s', 'HomeGymMotor:I',
                                        'HomeGymLift:I', 'HomeGymGuard:I', 'AndroidRuntime:E'],
                                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, errors='replace')
        threading.Thread(target=lambda: self.lines.extend(iter(lambda: self.reader.stdout.readline().rstrip() or None, None)),
                         daemon=True).start()

    def last(self, kind):
        return next((l for l in reversed(self.lines) if l.startswith(kind + ' ')), '')


class Simulator:
    """The pretended trainer. Every command is answered with one line of JSON; its log is the judge of what the weight did."""
    def __init__(self, fresh=True):
        self.token = 'T' + secrets.token_hex(20)
        if fresh:
            tablet.sh('am force-stop ' + SIMULATOR)
        tablet.sh('setprop debug.locallift.pc.test_reps ' + self.token)
        tablet.sh('am startservice -n %s/.SimulatedMcbService' % SIMULATOR)
        self.port = int(tablet.adb('forward', 'tcp:0', 'localabstract:homegym-sim'))
        wait(self.answers, 15, 'the simulator')
        if fresh:
            self.do('clear;reset;set ramp=0')

    def answers(self):
        try:
            return self.ask('state')
        except (OSError, ValueError):
            return None

    def ask(self, command):
        with socket.create_connection(('127.0.0.1', self.port), 5) as s:
            s.settimeout(10)
            s.sendall(('%s %s\n' % (self.token, command)).encode())
            data = b''
            while not data.endswith(b'\n'):
                part = s.recv(65536)
                if not part:
                    raise OSError('the simulator hung up')
                data += part
        return json.loads(data)

    def do(self, commands):
        for one in commands.split(';'):
            said = self.ask(one)
            assert said['ok'], (one, said)

    @property
    def state(self):
        return self.ask('state')

    def off(self):
        return self.state['racked']

    def log(self, start):
        """What happened since byte `start` of its log, see state['log']."""
        with socket.create_connection(('127.0.0.1', self.port), 5) as s:
            s.settimeout(10)
            s.sendall(('%s log %d\n' % (self.token, start)).encode())
            data = b''
            while part := s.recv(262144):
                data += part
        return [json.loads(l) for l in data.decode().splitlines() if l.startswith('{') and l.endswith('}')]


class Server:
    """A new household in its own folder and its server on this computer."""
    def __init__(self, folder, port):
        self.port, tools = port, REPO / 'server'
        people = [x for p in PEOPLE for x in ('--person', p)]
        subprocess.run([sys.executable, '-B', tools / 'setup_server.py', '--data', folder / 'household', '--time-zone', 'UTC', *people,
                        '--trainer-serial', TABLET, '--port', str(port), '--trainer-only'], check=True, stdout=subprocess.DEVNULL)
        self.words = folder / 'server.log'
        self.process = subprocess.Popen([sys.executable, '-B', tools / 'run_server.py', '--data', folder / 'household'],
                                        stdout=self.words.open('wb'), stderr=subprocess.STDOUT, start_new_session=True)
        end = time.time() + 40
        while True:
            try:
                self.people = {p['displayName']: p for p in self.call('/local/profiles')['profiles']}
                break
            except OSError:
                if self.process.poll() is not None or time.time() > end:
                    raise SystemExit('The server does not start:\n' + self.words.read_text()[-1500:])
                time.sleep(.3)

    def call(self, path, body=None, person=None):
        headers = {'Content-Type': 'application/json'}
        if person:
            headers.update({'Authorization': 'Bearer ' + self.sign_in(person), 'Request-Tag': self.people[person]['nativeUserId']})
        raw = None if body is None else json.dumps(body).encode()
        with urllib.request.urlopen(urllib.request.Request('http://127.0.0.1:%d%s' % (self.port, path), raw, headers), timeout=20) as r:
            return json.loads(r.read() or b'null')

    def sign_in(self, person):
        return self.call('/local/profiles/select', dict(profileId=self.people[person]['id'], device=TABLET))['access_token']

    def summary(self, person, activity):
        """What the server shows of a finished workout, None = not there yet."""
        try:
            return self.call('/v6/api/formatted/users/%s/workout-summaries/%s' % (self.people[person]['nativeUserId'], activity), person=person)
        except urllib.error.HTTPError:
            return None

    def stop(self):
        if self.process.poll() is None:
            os.killpg(self.process.pid, signal.SIGTERM)
            self.process.wait(20)


# ---- lifting

def ready(turn):
    wait(lambda: log.last('phase').startswith('phase READY turn %d' % turn['id']), 15, 'the weight of turn %d' % turn['id'])
    time.sleep(1.1)                                        # right after weight off the app refuses weight on purpose


def lift(turn, reps, then='button'):
    """One set: the button on the handle turns the weight on, then the reps, then the button again."""
    ready(turn)
    rules = turn['rules']
    side = 'both' if rules['together'] or rules['bar'] else 'alt' if rules['alternating'] else 'right' if turn['side'] == 1 else 'left'
    size = 9 if rules['smallRange'] else 44 if side in ('both', 'alt') else 24
    pull(reps, size, side, rules['startsLow'], rules['bar'], then)
    wait(lambda: not simulator.off(), 6, 'weight on')


def pull(reps, size=44, side='both', low=True, bar=False, then='button'):
    simulator.do('stop;dock s=.3')
    time.sleep(.5)
    simulator.do('reps n=%d range=%d low=5 up=.6 hold=.1 down=.8 rest=.15 side=%s start=%s part=%s on=button delay=300 wait=.4 then=%s'
                 % (reps, size, side, 'low' if low else 'high', 'bar' if bar else 'handle', then))


def begin(*how):
    """Taps, and waits for the workout that starts."""
    before = (tablet.workout() or {}).get('id')
    for label in how:
        tablet.tap(label)
    return wait(lambda: (lambda w: w if w and w['id'] != before and w.get('turns') else None)(tablet.workout()), 20, 'the start')


def free_lift(reps, then='button'):
    """Opens a free lift and does one set. The app stores nothing of it before the first weight, so the page's log says when it is there."""
    seen = len(log.lines)
    tablet.tap('Free lift,')
    wait(lambda: any(l.startswith('stage READY') for l in log.lines[seen:]), 20, 'the free lift')
    before = (tablet.workout() or {}).get('id')
    lift(dict(id=1, side=0, rules=dict(together=True, bar=False, alternating=False, smallRange=False, startsLow=True)), reps, then)
    return wait(lambda: (lambda w: w if w and w['id'] != before else None)(tablet.workout()), 10, 'the free lift on the disk')


def play(now):
    """The workout to its end, every rest skipped. Returns {person: reps}."""
    done = {}
    while not now['ended']:
        turn = next(t for t in now['turns'] if t['id'] == now['at'])
        on = lambda: (lambda w: w if w and (w['ended'] or w['at'] != turn['id']) else None)(tablet.workout())
        if turn['kind'] == 'REST':
            tablet.tap(*PILL)
            now = wait(on, turn['seconds'] + 5, 'the end of the rest')
            continue
        wait(lambda: log.last('stage').split()[1] in ('READY', 'HANDOVER') and log.last('stage').endswith(' %d' % turn['id']), 15, 'the next set')
        if log.last('stage').startswith('stage HANDOVER'):
            if len(done) == 1:
                tablet.picture('partner_handover')
            tablet.tap(*PILL)
        if not done:
            tablet.picture('set_ready')
        lift(turn, turn['goal'])
        if not done:
            time.sleep(4)
            tablet.picture('set_weight_on')
        now = wait(on, turn['goal'] * 3 + 15, 'the end of the set')
        assert simulator.off(), 'the weight is still on after a set'
        done[turn['lifter']] = done.get(turn['lifter'], 0) + turn['goal']
        if len(done) == 1 and sum(done.values()) == turn['goal']:
            time.sleep(.6)
            tablet.picture('set_done')
    return done


def saved(person, activity, reps):
    """The server's summary of this workout, once it has it; the reps have to be the ones that were lifted."""
    s = wait(lambda: server.summary(person, activity), 40, 'the workout on the server')
    assert s['totalReps'] == reps, ('the server counts', s['totalReps'], 'instead of', reps)
    return s


# ---- the steps

@step
def people():
    """Both are on the first page. Home, the shelves and the history of a new household have something to say."""
    tablet.open(PEOPLE[0], look=True)
    for name, taps, sign in (('home', (), 'Find your first workout'), ('workouts', ['Browse workouts'], 'Custom Workouts'),
                             ('programs', ['Programs'], PROGRAM), ('custom', ['Custom'], 'All Movements'),
                             ('history', ['Home', 'Weight lifted over'], 'No workouts yet')):
        for t in taps:
            tablet.tap(t, 20)
        tablet.see(sign, 20)
        time.sleep(1.2)
        tablet.picture(name)
    return '%s and %s; Home, Workouts, Programs, Custom, History' % PEOPLE


@step
def program():
    """A program is started. Its first workout stands on Home, and the server knows of it."""
    tablet.open(PEOPLE[0])
    for t in 'Browse workouts', 'Programs', PROGRAM:
        tablet.tap(t, 20)
    tablet.see('Start Program', 20)
    time.sleep(1.2)
    tablet.picture('program')
    tablet.tap('Start Program')
    tablet.see('Continue', 20)
    path = '/v6/api/users/%s/program-subscriptions/current' % server.people[PEOPLE[0]]['nativeUserId']
    wait(lambda: server.call(path, person=PEOPLE[0]), 20, 'the program on the server')
    tablet.open(PEOPLE[0])
    tablet.see(PROGRAM + ', your program', 20)
    time.sleep(1.2)
    tablet.picture('program_home')
    tablet.tap('Browse')
    tablet.tap('Programs')
    tablet.see(PROGRAM + ', your program', 20)
    time.sleep(1.2)
    tablet.picture('program_own')
    return '"%s" is started, on the server too' % PROGRAM


@step
def free():
    """A free lift of five reps."""
    tablet.open(PEOPLE[0])
    tablet.tap('Custom', 20)
    now = free_lift(5)
    time.sleep(4)
    tablet.picture('free_lift')
    wait(simulator.off, 20, 'weight off by the button')
    tablet.tap('End Workout')
    tablet.tap('Finish and save')
    tablet.see('Done', 20)
    saved(PEOPLE[0], now['activities'][0], 5)
    return '5 reps, on the server too'


@step
def build():
    """A workout of two movements, three sets each, saved on the server."""
    tablet.open(PEOPLE[0])
    tablet.tap('Custom', 20)
    tablet.tap('Create workout')
    tablet.tap('Add your first movement')
    tablet.see('Search')
    time.sleep(1)
    tablet.picture('movements')
    for name in MOVES:
        tablet.tap('Search')
        if any(t == 'Clear the search' for t, _ in tablet.labels()):
            tablet.tap('Clear the search')
        tablet.type(name.lower()[:9])
        tablet.tap('Hide the keyboard')
        tablet.tap(name)
        tablet.see(name + ', chosen')
    tablet.tap('Each on its own')
    time.sleep(1)
    tablet.picture('builder')
    tablet.tap('Save workout')
    tablet.type(WORKOUT.lower())
    tablet.tap('Done')
    tablet.see('Start workout', 20)
    time.sleep(1.2)
    tablet.picture('workout')
    shelf = lambda: [t for g in server.call('/v6/api/explore/custom-workouts', person=PEOPLE[0]) for t in g['tiles'] if t.get('title', '').lower() == WORKOUT.lower()]
    tile = wait(shelf, 30, 'the workout on the server')[0]
    sets = [r for r in server.call('/v6/api/workouts/' + tile['workoutId'], person=PEOPLE[0])['sets'] if r['movementId'] != REST]
    assert len({r['movementId'] for r in sets}) == 2, sets
    return '"%s", %d sets of %s' % (tile['title'], len(sets), ' and '.join(MOVES))


def finish(now, people):
    done = play(now)
    tablet.see('Done', 20)
    time.sleep(2)
    tablet.picture('summary')
    for n, person in enumerate(people):
        saved(person, now['activities'][n], done[n])
    return done


@step
def workout():
    """The workout that was built, every rep of it. Afterwards it is in the history."""
    tablet.open(PEOPLE[0])
    tablet.tap('Custom', 20)
    tablet.tap(WORKOUT)
    done = finish(begin('Start workout'), PEOPLE[:1])
    tablet.tap('Done')
    tablet.open(PEOPLE[0])
    tablet.tap('Weight lifted over', 20)
    tablet.see(WORKOUT, 20)
    tablet.picture('history')
    return '%d reps, in the history and on the server' % done[0]


@step
def partner():
    """The same workout by two people in turn."""
    tablet.open(PEOPLE[0])
    tablet.tap('Custom', 20)
    tablet.tap(WORKOUT)
    tablet.tap('Choose workout partner')
    tablet.tap('Start Partner Workout')
    tablet.tap('Select ' + PEOPLE[1])
    done = finish(begin('Start partner workout'), PEOPLE)
    return ', '.join('%s %d reps' % (p, done[n]) for n, p in enumerate(PEOPLE))


@step
def crash():
    """The app dies, and the app hangs, both in the middle of a set: its second process takes the weight off."""
    said = []
    if 'uid=0' not in tablet.sh('id'):                     # an emulator without the Play Store lets adb be root
        tablet.adb('root')
        time.sleep(1.5)
        tablet.adb('wait-for-device')
    root = 'uid=0' in tablet.sh('id')
    for name, harm in (('killed', 'kill'), ('hanging page', 'ui 9000'), ('hanging motor thread', 'motor 9000'))[:3 if root else 1]:
        tablet.open(PEOPLE[1])
        tablet.tap('Custom', 20)
        free_lift(20, 'stay')
        time.sleep(2)
        mark = simulator.state
        assert not mark['racked']
        if harm == 'kill':
            pid = next(l.split()[1] for l in tablet.sh('ps').splitlines() if l.split()[-1:] == [APP])
            tablet.sh('run-as %s kill -9 %s' % (APP, pid))
        else:
            tablet.sh("am broadcast -n %s/.LiftBench --es do '%s'" % (APP, harm))
        off = wait(lambda: [l for l in simulator.log(mark['log']) if l['ev'] == 'racked' and l['racked']], 8, 'weight off by the guard')[0]
        said.append('%s: weight off within %.1f s' % (name, (off['up'] - mark['up']) / 1000))
        simulator.do('stop;dock s=.3')
        time.sleep(3)
        tablet.picture(name.replace(' ', '_'))
    log.lines = [l for l in log.lines if 'FATAL' not in l]
    return '; '.join(said) + ('' if root else '; the emulator gives no root, so the app was not made to hang')


def main():
    global tablet, simulator, server, log
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--serial', default='emulator-5554')
    p.add_argument('--pictures', type=Path)
    p.add_argument('--keep', action='store_true')
    p.add_argument('--pull', type=int, metavar='REPS')
    p.add_argument('steps', nargs='*', metavar='STEP')
    a = p.parse_args()
    odd = [s for s in a.steps if s not in STEPS]
    if odd:
        p.error('no such step: ' + ', '.join(odd))
    if a.pictures:
        a.pictures.mkdir(parents=True, exist_ok=True)
    tablet = Tablet(a.serial, a.pictures)
    if a.pull:
        log, simulator = Log(), Simulator(fresh=False)
        pull(a.pull)
        return 0
    port = json.loads(SETTINGS.read_text()).get('serverPort', 8744) if SETTINGS.is_file() else 8744
    folder = Path(tempfile.mkdtemp(prefix='homegym-try-'))
    server, failed = Server(folder, port), 0
    try:
        for package in APKS:
            tablet.install(package)
        tablet.sh('pm clear ' + APP)                        # an emulator's own data from the last try
        tablet.sh('svc power stayon true')
        tablet.adb('reverse', 'tcp:%d' % port, 'tcp:%d' % port)
        log, simulator = Log(), Simulator()
        for name in a.steps or STEPS:
            began = time.time()
            try:
                said = STEPS[name]()
                print('ok    %-8s %4.0f s  %s' % (name, time.time() - began, said), flush=True)
            except Exception as e:                          # the next step starts from the first page again
                failed += 1
                print('WRONG %-8s %4.0f s  %s: %s' % (name, time.time() - began, type(e).__name__, e), flush=True)
                tablet.picture('wrong_' + name)
        crashes = [l for l in log.lines if 'FATAL' in l]
        if crashes:
            failed += 1
            print('WRONG the app crashed %d times: %s' % (len(crashes), crashes[0]))
        print('all good' if not failed else '%d wrong' % failed)
    finally:
        if a.keep:
            print('Still running: server %d on port %d, its folder %s' % (server.process.pid, port, folder))
        else:
            tablet.sh('am force-stop ' + APP)
            tablet.sh('am force-stop ' + SIMULATOR)
            server.stop()
            shutil.rmtree(folder)
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())
