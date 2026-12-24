#!/usr/bin/env python3
"""Writes the made-up data of the unit tests into app/src/test/resources.

Nothing here was measured. The motions of the handles are cosine curves, and what a test expects follows from the curve
or from the rule, written down here a second time in Python. Two versions of a rule that agree are the point: change a
rule in the app and here, then run this script and the tests.

    python3 tools/make_test_data.py
"""
import itertools
import json
import math
from pathlib import Path
import random
import struct

OUT = Path(__file__).resolve().parents[1] / 'app/src/test/resources'
STEP = 20                                              # ms between two readings


# ---------------------------------------------------------------- motions and what the rep counter makes of them

class Hands:
    """The way of the handles, one row per reading: ms, inches of cable, inches a second."""

    def __init__(self):
        self.rows, self.at = [], 0.0

    def now(self):
        return self.rows[-1][0] if self.rows else 0

    def go(self, seconds, to):
        """Smoothly to another place. Returns the time it began and ended."""
        begin, start, count = self.now(), self.at, max(1, round(seconds * 1000 / STEP))
        for i in range(1, count + 1):
            part = i / count
            self.rows.append([self.now() + STEP, round(start + (to - start) * (1 - math.cos(math.pi * part)) / 2, 2) + 0.0,
                              round((to - start) * math.pi / 2 * math.sin(math.pi * part) / seconds, 2) + 0.0])
        self.at = to
        return [begin, self.now()]


def motion(name, reps, low=12, far=56, start='low', arms=2, base=20.0, ecc=0.0, spring=0, up=1.0, hold=.2, down=1.6, rest=.3,
           parts=(), pauses=(), dock_after=0, dock=False, halfway=0, rack=0, spot=None, count=None):
    """A set. parts {rep: share of the way}; pauses {rep: seconds after it}; halfway: this rep stops for 2 s in the middle;
    dock_after: the handles hang in the trainer for 4 s after that rep; rack: ms after the end at which the weight goes off."""
    parts, pauses, hands, each = dict(parts), dict(pauses), Hands(), []
    begin, end = (low, far) if start == 'low' else (far, low)
    first, second = (up, down) if start == 'low' else (down, up)
    hands.go(1 if start == 'low' else 1.2, begin)
    hands.go(.5, begin)
    for rep in range(1, reps + 1):
        there = begin + (end - begin) * parts.get(rep, 1)
        if rep == halfway:
            out = [hands.go(first / 2, (begin + there) / 2)[0], 0]
            hands.go(2, hands.at)
            out[1] = hands.go(first / 2, there)[1]
        else:
            out = hands.go(first, there)
        if hold:
            hands.go(hold, there)
        back = hands.go(second, begin)
        each.append({'low': low, 'high': max(there, begin) if start == 'low' else far,
                     'up': out if start == 'low' else back, 'down': back if start == 'low' else out})
        if rest:
            hands.go(rest, begin)
        if rep in pauses:
            hands.go(pauses[rep], begin)
        if rep == dock_after:
            hands.go(1, 0)
            hands.go(4, 0)
            hands.go(1, begin)
    exact = not parts and not halfway and not dock_after
    row = {'name': name, 'start': start, 'arms': arms, 'base': base, 'ecc': ecc, 'spring': spring, 'rows': hands.rows}
    if spot:                                           # from this rep on the board takes weight away
        row['spot'] = [each[spot[0] - 1]['up'][0], spot[1]]
    row['reps'] = reps if count is None else count
    if exact and count is None:
        row['each'] = each
    if dock:
        hands.go(1, 0)
        docked = hands.now()
        hands.go(11, 0)
        ends = [(r['down'] if start == 'low' else r['up'])[1] for r in each]
        over = docked
        while over - docked <= patience(reps, reps, (ends[-1] - ends[0]) / (reps - 1), low, spring, over):
            over += STEP
        row['over'] = over
    row['rack_at'] = (docked + 11000 if dock else hands.now()) + STEP
    return row


def far(low):
    return min(max((low - 6.7) / 33.3, 0), 1)


def patience(reps, goal, interval, low, spring=0, ran=0):
    """Handles that hang in the trainer for so long, ms, end the set. A spring is planned for 60 s."""
    if spring:
        return max(1000, 6000 * (1 - .9 * far(low)) * (1 - .5 * min(ran / 60000, 1)))
    if reps < 2:
        return 10000
    return min(10000, (.5 if reps >= goal else 1) * (1 - .9 * far(low)) * 2 * interval)


def motions():
    return [
        motion('five plain reps', 5),
        motion('one rep alone may be picking up the handles', 1, count=0),
        motion('two reps', 2),
        motion('two half reps in the middle do not count', 7, parts={4: .5, 5: .5}, count=5),
        motion('two reps of 70 percent count', 7, parts={4: .7, 5: .7}, count=7),
        motion('so slow that nothing is a pull', 3, far=32, up=6, hold=1, down=6, rest=1, count=0),
        motion('six inches are too short', 6, far=18, up=.5, hold=.1, down=.6, rest=.2, count=0),
        motion('nine inches are enough', 6, far=21, up=.5, hold=.1, down=.6, rest=.2, count=6),
        motion('a stop half way up', 5, halfway=3, count=5),
        motion('twelve seconds after the third rep', 5, pauses={3: 12}),
        motion('twelve seconds after the first rep, which is forgotten', 5, pauses={1: 12}, count=4),
        motion('starting with the cables out', 5, start='high', base=30.0),
        motion('one arm', 5, low=8, far=30, arms=1),
        motion('the board takes weight away', 8, base=19.5, spot=(6, -2.5)),
        motion('handles in the trainer for a moment', 6, dock_after=3, count=6),
        motion('eccentric, then the handles go back', 6, low=6, far=34, base=47.5, ecc=12.0, dock=True),
        motion('starting high, then the handles go back', 6, low=6, far=34, start='high', base=37.0, ecc=9.5, dock=True),
        motion('a spring, then the handles go back', 10, low=8, far=36, base=5.0, spring=.18, dock=True),
    ]


def volume(base, chains, flex, ecc, spotted, rep, arms):
    """Pounds one rep adds. Chains and flex count from the third rep on, eccentric from the second."""
    extra, pounds = chains or flex, base + spotted
    if extra and rep > 2 and (chains or not ecc):
        lost = min(-spotted, extra)
        pounds = base + (extra - lost) / 2 + spotted + lost
    if ecc and rep > 1 and (chains or not flex):
        pounds += ecc / 2
    return pounds * arms


def median(values):
    row = sorted(values)
    return (row[(len(row) - 1) // 2] + row[len(row) // 2]) / 2


def scores(ends, ranges, speeds):
    """How hard and how uneven the last six reps were, 0 to 1."""
    def late(row):
        return sum(row[-2:]) / 2 / median(row) - 1

    def uneven(row):
        middle = median(row)
        return median([abs(v - middle) for v in row]) / middle

    def limit(value):
        return min(max(value, 0), 1)
    times, ranges, speeds = [b - a for a, b in zip(ends[-6:], ends[-5:])], ranges[-6:], speeds[-6:]
    slower, shorter, weaker = late(times), late(ranges), late(speeds)
    hard = max(limit(.5 + slower / (.54 if slower > 0 else .24)), limit(.5 - shorter / (.4 if shorter > 0 else .2)),
               limit(.5 - weaker / (.8 if weaker < 0 else .4)))
    return hard, .6 * limit(uneven(speeds) / .18) + .2 * limit(uneven(times) / .13) + .2 * limit(uneven(ranges) / .1)


def curve(reps):
    """Share of the best single that can be lifted this often."""
    return .3 + .7 * math.exp(-.048609 * (reps - 1))


def total(base, ecc, rom, reps):
    """What a set with something on top of the dial is worth."""
    return base + (.25 * (reps - 1) / reps * ecc + .35 * max(reps - 2, 0) / reps * rom if reps else 0)


def rep_rules():
    dice = random.Random(1)
    sets = []
    for number in range(20):
        base, arms = 10 + 2 * number, 1 + number % 2
        ecc, chains, flex = [(0, 0, 0), (0, 4, 0), (3, 0, 0), (0, 0, 6), (3, 5, 0)][number % 5]
        ends, ranges, speeds, reps = [], [], [], []
        for rep in range(1, 10):
            tired = 1 + max(rep - 5, 0) * dice.uniform(-.02, .12)
            ends.append(round((ends[-1] if ends else 0) + 2400 * tired * dice.uniform(.93, 1.07)))
            ranges.append(round(24 / tired * dice.uniform(.95, 1.05), 2))
            speeds.append(round(30 / tired * dice.uniform(.9, 1.1), 2))
            spotted = -2 if number % 7 == 3 and rep > 7 else 0
            hard, uneven = scores(ends, ranges, speeds) if rep > 6 else (-1, -1)
            reps.append({'spotted': spotted, 'volume': volume(base, chains, flex, ecc, spotted, rep, arms), 'end': ends[-1],
                         'range': ranges[-1], 'speed': speeds[-1], 'hard': hard, 'uneven': uneven})
        sets.append({'base': base, 'ecc': ecc, 'chains': chains, 'flex': flex, 'arms': arms, 'reps': reps})
    singles = []
    for number, (reps, (ecc, chains, flex)) in enumerate(itertools.product(range(1, 13), [(0, 0, 0), (4, 0, 0), (0, 5, 0), (0, 0, 6)])):
        base, alternating, bar = 10 + number, number % 5 == 0, number % 3 == 0
        singles.append({'base': base, 'ecc': ecc, 'chains': chains, 'flex': flex, 'reps': reps, 'alternating': alternating, 'bar': bar,
                        'best': total(base, ecc, chains + flex, reps) / curve(reps / 2 if alternating else reps) * (2 if bar else 1)})
    waits = [{'reps': reps, 'goal': goal, 'interval': interval, 'low': low, 'ms': patience(reps, goal or 11, interval, low)}
             for reps, goal, interval, low in itertools.product((0, 1, 2, 5, 8, 12), (0, 8), (900, 3100), (0, 20, 45))]
    return {'sets': sets, 'singles': singles, 'waits': waits}


# ---------------------------------------------------------------- weights

def setting(want, reps, ecc, chains, flex, bar, top=100):
    """The setting whose whole set is worth `want` pounds: every weight of the dial is tried."""
    unit, best = .5 if bar else 1, None

    def added(pounds):                                 # half up, and never nothing where something was asked
        return 0 if pounds <= 0 else max(math.floor(pounds / unit + .5 + 1e-9), 1) * unit
    for step in range(round(5 / unit), round(top / unit) + 1):
        base = step * unit
        heavy, more = added(base * ecc), added(base * (chains + flex))
        miss = abs(total(base, heavy, more, reps) - want)
        if base + heavy + more <= top and (best is None or miss < best[0] - 1e-9):
            best = (miss, base, heavy, more)
    return best[1:]


def weights():
    rows, dice = [], random.Random(2)
    modes = [(0, 0, 0), (.25, 0, 0), (0, .25, 0), (0, 0, .25), (.25, .25, 0), (.2, 0, 0), (0, .1, 0)]
    for number in range(240):
        ecc, chains, flex = modes[number % len(modes)]
        want, reps, bar = round(dice.uniform(8, 60) * 4) / 4, dice.choice([1, 2, 3, 5, 6, 8, 10, 12, 15, 20]), number % 2 == 1
        rows.append([want, reps, bar, ecc, chains, flex, *map(float, setting(want, reps, ecc, chains, flex, bar))])
    return rows


def carries():
    """The same effort in a later set: along the curve (15 % more at most) and the percentages, to half a pound."""
    dice, rows = random.Random(3), []
    for number in range(240):
        pounds, alternating, bar = dice.randint(6, 99), number % 3 == 1, number % 3 == 2
        sets = [(0, dice.choice([20, 30, 40])) if dice.random() < .3 else (dice.choice([5, 6, 8, 10, 12, 15, 20]), 0) for _ in 'ab']
        shares = [dice.choice([60, 80, 90, 100, 100]) for _ in 'ab']
        reps = [goal or round(seconds / 3.5) for goal, seconds in sets]
        ratio = 1 if reps[0] == reps[1] else curve(reps[1] / (2 if alternating else 1)) / curve(reps[0] / (2 if alternating else 1))
        then = max(round(pounds * shares[1] / shares[0] * min(ratio, 1.15) * 2) / 2, .5)
        rows.append([pounds, *sets[0], shares[0], *sets[1], shares[1], int(alternating), int(bar), then])
    return rows


def bars():
    """Movements with the bar: how they count, where they start, what they do not allow."""
    rows = []
    for number, (counts, two_sided, alternating, low, curve_mode) in enumerate(
            itertools.product((True, False), (False, True), (False, True), (True, False), (3, 2, 4, 1))):
        if two_sided and alternating:
            continue
        machine = {'accessory': 'StraightBar', 'resistanceType': 'Standard', 'repStartsOnMin': low, 'trainerArmsPulledAtSameTime': True,
                   'isometricDisabled': True, 'isokineticDisabled': True}
        if counts:
            machine['romWeightMode'] = curve_mode
            if curve_mode == 2:
                machine.update(spotterDisabled=True, burnoutDisabled=True, dropSetsDisabled=True)
            if curve_mode == 4:
                machine['dropSetsDisabled'] = True
            if curve_mode == 1:
                machine['smartFlexDisabled'] = True
        else:
            machine.update({key + 'Disabled': True for key in ('spotter', 'burnout', 'dropSets', 'chains', 'eccentric', 'smartFlex')})
        rows.append({'id': 'bar%d' % (number + 1), 'onMachine': True, 'countReps': counts, 'isTwoSided': two_sided, 'isAlternating': alternating,
                     'onMachineInfo': machine})
    return rows


# ---------------------------------------------------------------- the motor service

def message(kind, body):
    return json.dumps({'body': body, 'msgtype': kind, 'timestampMcbMs': 0, 'timestampServiceMs': 0}, sort_keys=True, separators=(',', ':'))


def profile(base=5.0, ecc=0.0, rom=0.0, curve_mode=0, spotter=0, spring=None):
    return message(19, {
        'base_weight_lbs': base, 'control_mode': 10 if spring is None else 26, 'dropset_reduction_percent': 8, 'dropset_speed_threshold': 80,
        'ecc_weight_lbs': ecc, 'flywheel_drag': 75, 'flywheel_in_pulse_width': 50, 'flywheel_in_speed_factor': .035, 'flywheel_mass': 10,
        'flywheel_out_inertia_factor': 1.15, 'flywheel_type': 1, 'frequency_hz': 2.0, 'inward_speed_ips': 0.0, 'location': 2, 'max_weight_lbs': 0.0,
        'number_reps': 0, 'outward_speed_ips': 0.0, 'pilates_max_weight': 200.0 if spring is None else 75.0,
        'pilates_spring_constant': 1.0 if spring is None else spring, 'rom_weight_lbs': rom, 'rom_weight_mode': curve_mode, 'spotter_mode': spotter})


def counting(starts, arms, alternating=False, short=False):
    """starts: -1 at the trainer, 1 with the cables out, 0 = rest."""
    return message(20, {
        'ext_max_speed_for_bottom_ips': -.5 if short else -1.5, 'ext_min_dist_bet_opposite_ext_in': 1.5 if short else 7.0,
        'ext_min_speed_for_top_ips': 3.0 if short else 9.0, 'ext_speed_smoothing_span_ips': 15.0 if short else 20.0,
        'ext_std_multiplier_bottom_ips': .3 if short else .5, 'ext_std_multiplier_top_ips': .3 if short else .5, 'location': 2,
        'mov_alternating': alternating, 'mov_concentric_min_rom_in': .6, 'mov_dual_sided': arms == 2, 'mov_eccentric_min_rom_in': .65,
        'mov_eccentric_over_rep': 3, 'mov_eccentric_over_rom_in': 1.35, 'mov_idle_max_speed_th_ips': 6.0, 'mov_idle_min_speed_th_ips': -3.0,
        'mov_is_single_or_dual': arms, 'mov_max_rom_ratio_diff_in': .5, 'mov_max_time_bet_oppos_ext_ms': 10000, 'mov_predicted_pos_high_in': -1.0,
        'mov_predicted_pos_low_in': -1.0, 'mov_predicted_rom_high_in': -1.0, 'mov_predicted_rom_low_in': -1.0, 'mov_start_at_min_or_max': starts})


SPRINGS = [.02, .065, .13, .18, .275, .4, .57, .75, 1.0, 1.25]     # pounds per inch, level 1 to 10


def messages():
    rows = [('nothing set', profile()), ('nothing set, spotter', profile(spotter=2))]
    for number in range(24):
        ecc, rom, mode = [(0.0, 0.0, 0), (2.5 + number / 2, 0.0, 0), (0.0, 3.0 + number / 2, 0), (0.0, 4.0 + number / 2, 1 + number // 4 % 4)][number % 4]
        rows.append(('setting %d' % (number + 1), profile(10.0 + 2.5 * number, ecc, rom, mode, [0, 1, 2, 4][number % 5 % 4])))
    rows += [('weight off', message(4136, {'location': 2, 'rack_en': True})), ('weight on', message(4136, {'location': 2, 'rack_en': False})),
             ('end of a set', message(18, {'location': 2})), ('count nothing', counting(0, 0))]
    rows += [('count %d %d %s' % (starts, arms, way), counting(starts, arms, way == 'in turn', way == 'short'))
             for starts, arms, way in itertools.product((-1, 1), (1, 2), ('plain', 'in turn', 'short'))]
    rows += [('tilt %d' % on, message(4138, {'feature_en': on, 'feature_type': 1, 'feature_value': 0, 'location': 2})) for on in (1, 0)]
    rows.append(('no clock', message(4138, {'feature_en': 0, 'feature_type': 6, 'feature_value': 65535, 'location': 2})))
    rows += [('ask feature %d' % kind, message(4139, {'feature_type': kind, 'location': 2})) for kind in (1, 3, 6)]
    rows += [('ask part %d' % kind, message(4134, {'component_type': kind})) for kind in (3, 4, 5, 6)]
    rows += [('spring %d, %d' % (level, arms), profile(spring=pull / arms)) for level, pull in enumerate(SPRINGS, 1) for arms in (1, 2)]
    return [{'id': name, 'json': text} for name, text in rows]


def readings():
    """Racked readings with all the fields there are, and how the weight comes up: 17.5 lb a second from 5 lb."""
    dice = random.Random(4)

    def body(**changed):
        row = {key: 0 for key in ('ecc_weight_applied_lbs', 'extremum', 'position_cable_left_in', 'position_cable_right_in', 'position_motor_in',
                                  'rack_weight_applied_lbs', 'ramp_weight_applied_lbs', 'rep_alg_phase', 'rep_count', 'rep_mean_concentric_speed_ips',
                                  'rep_phase', 'rep_range_of_motion_length_in', 'rep_range_of_motion_pct', 'rom_weight_applied_lbs', 'rom_weight_mode',
                                  'speed_cable_left_ips', 'speed_cable_right_ips', 'speed_motor_ips', 'spotted_weight_applied_lbs', 'spotter_mode')}
        row.update(base_weight_applied_lbs=5, control_mode=10, is_cart_unlocked=False, is_grounded=True, is_racked=True, motor_linked=True,
                   motor_tension_lbs=4.8, total_weight_applied_lbs=5)
        return dict(row, **changed)
    racked = []
    for number in range(16):
        left, right = round(dice.uniform(-.02, .1), 2), round(dice.uniform(-.02, .1), 2)
        racked.append(body(position_cable_left_in=left, position_cable_right_in=right, position_motor_in=round(left + right, 2),
                           speed_motor_ips=round(dice.uniform(-.4, 4.4), 2), motor_tension_lbs=round(dice.uniform(3.8, 5), 2),
                           is_grounded=number % 5 != 4))
    ramp = [[base, min(base, 5 + 17.5 * ms / 1000), ms] for base, ms in ((10, 100), (12, 400), (25, 600), (50, 2200), (75, 4000), (100, 5000))]
    return {'event': {'msgtype': 4132, 'timestamp-mcb': 0, 'timestamp-service': 0, 'body': body()}, 'racked': racked, 'ramp': ramp}


# ---------------------------------------------------------------- the watch link

def utf8(text):
    """At most 60 characters, counted as Java does; half a character becomes a question mark."""
    raw = text.replace('\n', ' ').strip().encode('utf-16-le')[:120]
    return raw.decode('utf-16-le', 'surrogatepass').encode('utf-8', 'surrogatepass').replace(b'\xed\xa0\xbd', b'?').replace(b'\xed\xa0\xbe', b'?')


class Watch:
    """What the watches read, once more in Python. Numbers are little endian, weights in half pounds."""
    STATE, LIVE, TEXT, CUE = 3, 4, 6, 7

    def __init__(self):
        self.state, self.live, self.words = bytes((2, 0, 0)), bytes([3] + 18 * [0]), (b'', b'', b'')
        self.moves = self.songs = self.cues = self.rests = self.rest = self.flags = self.ends = self.left = 0

    def put(self, v, watches, now):
        told, was = [], self.live
        state = bytes((2, v['open'], v['people']))
        if state != self.state:
            self.state = state
            told.append(self.STATE)
        words = (utf8(v['move'] if v['open'] else ''), utf8(v['title']), utf8(v['artist']))
        self.moves += words[0] != self.words[0]
        self.songs += words[1:] != self.words[1:]
        self.words = words
        self.breathe(v, now)
        flags = (v['open'] | (v['open'] and v['paused']) << 1 | v['lifting'] << 2 | v['on'] << 3 | v['mayChange'] << 4 | v['known'] << 5
                 | (v['known'] and v['bar']) << 6)
        music = (v['loaded'] or v['playing']) | v['playing'] << 1 | v['phone'] << 2
        half = [math.floor(v[key] * 2 + .5) if v['known'] else 0 for key in ('weight', 'low', 'high')]
        self.live = struct.pack('<BBBB3HBBBBB4x', 3, flags, music, v['people'], *half, self.moves & 255, self.songs & 255, v['mode'],
                                v['turn'] if v['open'] else 0, watches)
        self.live = self.clock(now)
        if self.live[:16] + self.live[18:] != was[:16] + was[18:]:     # the seconds alone are no news
            told.append(self.LIVE)
        return told

    def breathe(self, v, now):
        """A rest that begins, stops, goes on or is moved by more than half a second is news."""
        if not v['open'] or not v['rest']:
            self.flags = self.rest = 0
            return
        frozen = bool(self.flags & 2)
        if v['rest'] != self.rest or not self.flags:
            self.rest, self.ends = v['rest'], now + v['restLeft'] if v['frozen'] else v['restEnds']
            self.left = max(0, self.ends - now)
            self.rests += 1
        elif not v['frozen'] and not frozen and abs(v['restEnds'] - self.ends) > 500:
            self.ends = v['restEnds']
            self.rests += 1
        if v['frozen'] and not frozen:
            self.left = max(0, v['restLeft'])
            self.rests += 1
        elif not v['frozen'] and frozen:
            self.ends = v['restEnds']
            self.rests += 1
        self.flags = 1 | v['frozen'] << 1

    def clock(self, now):
        ms = 0 if not self.flags else self.left if self.flags & 2 else max(0, self.ends - now)
        return self.live[:15] + struct.pack('<BHB', self.flags, min(65535, (ms + 50) // 100), self.rests & 255)

    def text(self):
        return bytes((6, self.moves & 255, self.songs & 255)) + b'\n'.join(self.words) if self.moves or self.songs else bytes((6, 0, 0))

    def cue(self, seconds, left, people):
        self.cues += 1
        return bytes((5, seconds, left, people, self.cues & 255))


def watch_link():
    dice, watch, steps, now = random.Random(5), Watch(), [], 1000000
    choices = {'move': ['', 'Chest Press', 'Incline Chest Press', 'Goblet Squat \U0001f4aa with a line of words that is much longer than sixty \U0001f4aa\U0001f4aa',
                        'x' * 59 + '\U0001f4aa', 'Überzug „breit“\n einarmig '],
               'title': ['', 'Two\nLines', 'A Song'], 'artist': ['', 'Somebody'], 'people': [0, 1, 2, 3], 'turn': [0, 1, 2, 3], 'mode': [0, 1],
               'weight': [5, 20, 42.5, 98.25, 200, 354], 'low': [0, 5, 10], 'high': [100, 200, 226.5], 'rest': [0, 0, 1, 2, 3], 'watches': [1, 1, 3]}
    for key in ('open', 'paused', 'lifting', 'on', 'mayChange', 'known', 'bar', 'loaded', 'playing', 'phone', 'frozen'):
        choices[key] = [False, True]
    shown = {key: values[0] for key, values in choices.items()}
    shown.update(weight=20, high=100, restLeft=0, restEnds=now)
    for number in range(320):
        now += dice.randint(600, 6000)
        if number % 8 == 7:
            seconds, left, people = dice.random() < .5, dice.randint(0, 2), dice.randint(1, 3)
            steps.append({'cue': [int(seconds), left, people], 'told': [[watch.CUE, watch.cue(seconds, left, people).hex()]]})
            continue
        for key in dice.sample(sorted(choices), dice.randint(1, 4)):
            shown[key] = dice.choice(choices[key])
        if dice.random() < .4:
            shown['restLeft'] = dice.randint(0, 120000)
        shown['restEnds'] = now + shown['restLeft']
        told = watch.put(shown, shown['watches'], now)
        read = {watch.STATE: watch.state, watch.LIVE: watch.clock(now)}
        later = now + dice.randint(20, 250)
        steps.append({'t': now, 'in': dict(shown), 'told': [[digit, read[digit].hex()] for digit in told], 'state': watch.state.hex(),
                      'live': watch.clock(now).hex(), 'text': watch.text().hex(), 't2': later, 'live2': watch.clock(later).hex()})
    now += 300
    asks, okay, refused, unknown = [], 0, 257, 131
    for digit, value in ((watch.STATE, watch.state), (watch.LIVE, watch.clock(now)), (watch.TEXT, watch.text()), (watch.CUE, bytes((5, 0, 0, 0, 0)))):
        for offset in (0, 1, len(value) // 2, len(value), len(value) + 1):
            asks.append({'read': digit, 'offset': offset, 't': now, 'answer': [okay, value[offset:].hex()] if offset <= len(value) else [refused, '']})
    hello, heart, command = 8, 2, 5
    for digit, value, answer in ((hello, '070000', okay), (hello, '0701004120', okay), (hello, '070200', refused), (hello, '0700', refused),
                                 (hello, '060000', refused), (hello, '07000150', okay), (hello, '', refused), (hello, '07ff00', refused),
                                 (hello, '07000057', okay), (heart, '010078', okay), (heart, '0100', refused), (heart, '020078', refused),
                                 (heart, '', refused), (heart, '010978', okay), (heart, '010000', okay), (heart, '0100ff', okay),
                                 (heart, '01001d', okay), (heart, '0100e7', okay), (heart, '01005a0707', okay), (command, '0401', unknown),
                                 (command, '04', unknown), (command, '', unknown), (command, '0301000000', unknown), (command, '0400000000', unknown),
                                 (command, '040d000000', unknown), (command, '0463000100', unknown), (command, '04c801', unknown)):
        asks.append({'write': digit, 'value': value, 't': now, 'answer': [answer, '']})
    for digit in (watch.STATE, watch.LIVE, watch.CUE):
        for value in ('0000', '0100', '0200', '0300', '', '01'):
            listens = bool(value) and int(value[:2], 16) & 1
            asks.append({'cccd': digit, 'value': value, 't': now, 'answer': [okay, ''], 'after': [okay, '%02x00' % listens]})
    read, write, quick, notify = 2, 8, 4, 16
    ports = {2: write | quick, 3: read | notify, 4: read | notify, 5: write, 6: read, 7: read | notify, 8: write}
    ids = 'c0de100%d-7269-6465-746f-676574686572'
    # Weight on from the wrist: the trainer hands out a number that is good once, the watch sends it back.
    live = struct.pack('<BBBB3HBBBBB4x', 3, 0xf1, 7, 3, 165, 20, 400, 0x23, 0x45, 1, 2, 3)
    proof = struct.pack('<BBQ', 0xab, 254, 0xefcdab8967452301)
    challenge = struct.pack('<BBBB', 9, live[1] & 127, live[2] | live[3] << 3 | live[13] << 5 | 1 << 7, live[12] | live[14] << 2) + live[4:6] + live[8:12] + proof
    return {'service': ids % 1, 'characteristics': [{'id': ids % digit, 'properties': ways, 'permissions': 1 if ways & read else 16, 'tells': bool(ways & notify)}
                                                    for digit, ways in sorted(ports.items())], 'steps': steps, 'asks': asks,
            'on': {'optIn': '080101', 'live': live.hex(), 'challenge': challenge.hex(), 'on': (bytes((10, 1, 1)) + proof).hex(), 'off': '04020100',
                   'pause': '040301', 'oldOn': '04020101'}, 'sends': watch_sends(),
            'refusals': {'notInWorkout': 128, 'notNow': 129, 'failed': 130, 'unknown': 131, 'partnersSet': 132}}


def watch_sends():
    """What the watch app writes, and what it means. Its own tests (watch-app/LiftCore) read this too: they must make these bytes."""
    made = []
    for wearer in (0, 1):
        for halves in (0, 10, 105, 400, 800):                          # half pounds
            made.append({'command': [1, wearer, halves], 'bytes': struct.pack('<BBBH', 4, 1, wearer, halves).hex()})
        made.append({'command': [2, wearer, 0], 'bytes': bytes((4, 2, wearer, 0)).hex()})
        for what in (3, 4, 5, 6, 7, 8, 9, 10, 12):
            made.append({'command': [what, wearer, 0], 'bytes': bytes((4, what, wearer)).hex()})
        for calories in (0, 1, 313, 5000):
            made.append({'command': [11, wearer, calories], 'bytes': struct.pack('<BBBH', 4, 11, wearer, calories).hex()})
        for beats in (30, 128, 230):
            made.append({'heart': [wearer, beats], 'bytes': bytes((1, wearer, beats)).hex()})
        for name in ('', 'Apple Watch', 'Sam\u2019s watch', '\u00e9' * 20):
            made.append({'hello': [wearer, name], 'bytes': (bytes((7, wearer, 0)) + name.encode()).hex()})
    return made


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, data in (('motions', motions()), ('rep_rules', rep_rules()), ('weights', weights()), ('carries', carries()), ('bars', bars()),
                       ('messages', messages()), ('readings', readings()), ('watch', watch_link())):
        text = json.dumps({name: data} if isinstance(data, list) else data, ensure_ascii=False, separators=(',', ':'))
        (OUT / (name + '.json')).write_text(text + '\n', encoding='utf-8')
        print('%s.json  %d KB' % (name, len(text) // 1000 + 1))


if __name__ == '__main__':
    main()
