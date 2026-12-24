"""Unit normalisation (synthetic sets): load per motor, displayed load, recorded volume, reps per side."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import units  # noqa: E402

BAR = {'id': 'bar', 'onMachine': True, 'onMachineInfo': {'accessory': 'StraightBar'}, 'isTwoSided': False}
HANDLES = {'id': 'h', 'onMachine': True, 'onMachineInfo': {'accessory': 'Handles'}, 'isTwoSided': False}
ONE_SIDED = {'id': 'o', 'onMachine': True, 'onMachineInfo': {'accessory': 'Handles'}, 'isTwoSided': True}
OFF = {'id': 'off', 'onMachine': False, 'onMachineInfo': None}
NO_ACCESSORY = {'id': 'x', 'onMachine': True, 'onMachineInfo': {}}


class SetUnitTests(unittest.TestCase):
    def test_bar_shows_both_motors(self):
        u = units.set_units({'weight': 40}, BAR, {'volume': 800, 'sideReps': [10]})
        self.assertEqual(u, {'perMotorLb': 40.0, 'displayedLb': 80.0, 'volumeLb': 800.0, 'weightBasis': 'per-motor',
                             'repsPerSide': None})

    def test_handles_show_one(self):
        u = units.set_units({'weight': 25}, HANDLES)
        self.assertEqual((u['perMotorLb'], u['displayedLb'], u['weightBasis']), (25.0, 25.0, 'per-motor'))

    def test_volume_only_from_the_recording(self):
        self.assertIsNone(units.set_units({'weight': 25, 'repCount': 10}, HANDLES)['volumeLb'])
        self.assertEqual(units.set_units({'weight': 25}, HANDLES, {'volume': 512.5, 'sideReps': [10]})['volumeLb'], 512.5)

    def test_off_machine_and_unknown(self):
        self.assertEqual(units.set_units({'weight': 10}, OFF)['weightBasis'], 'off-machine')
        self.assertIsNone(units.set_units({'weight': 10}, OFF)['perMotorLb'])
        self.assertEqual(units.set_units({'weight': 10}, None)['weightBasis'], 'unknown')
        self.assertEqual(units.set_units({'weight': 10}, NO_ACCESSORY)['weightBasis'], 'unknown')
        self.assertIsNone(units.set_units({'weight': True}, HANDLES)['perMotorLb'])

    def test_reps_per_side(self):
        both = {'volume': 1, 'sideReps': [6, 5]}
        self.assertEqual(units.set_units({'weight': 15}, ONE_SIDED, both)['repsPerSide'], [6, 5])
        self.assertIsNone(units.set_units({'weight': 15}, HANDLES, both)['repsPerSide'])     # not a one-sided move
        self.assertIsNone(units.set_units({'weight': 15}, ONE_SIDED)['repsPerSide'])


class RecordingTests(unittest.TestCase):
    READBACK = {'workoutSetActivity': [{'id': 'a', 'volume': 100.0, 'repCount': 10, 'sideNumber': 0},
                                       {'id': 'b', 'volume': 60.0, 'repCount': 6, 'sideNumber': 2},
                                       {'id': 'c', 'volume': 50.0, 'repCount': 5, 'sideNumber': 1},
                                       {'id': 'd', 'repCount': 5}]}

    def test_sides_sorted_and_volume_summed(self):
        recorded = units.recorded_sets(self.READBACK)
        self.assertEqual(units.recorded_for({'associatedSetActivityIds': ['b', 'c']}, recorded),
                         {'volume': 110.0, 'sideReps': [5, 6]})
        self.assertEqual(units.recorded_for({'associatedSetActivityIds': ['a']}, recorded),
                         {'volume': 100.0, 'sideReps': [10]})

    def test_missing_parts_give_none(self):
        recorded = units.recorded_sets(self.READBACK)
        self.assertIsNone(units.recorded_for({'associatedSetActivityIds': ['a', 'zz']}, recorded))
        self.assertIsNone(units.recorded_for({}, recorded))
        self.assertIsNone(units.recorded_for({'associatedSetActivityIds': ['a']}, None))
        self.assertIsNone(units.recorded_for({'associatedSetActivityIds': ['d']}, recorded)['volume'])


class GroupUnitTests(unittest.TestCase):
    def test_top_values_skip_warm_ups(self):
        group = {'totalVolume': 1200, 'sets': [{'weight': 100, 'warmUp': True}, {'weight': 80}, {'weight': 90}]}
        set_units = [units.set_units(s, BAR) for s in group['sets']]
        g = units.group_units(group, BAR, set_units)
        self.assertEqual((g['topPerMotorLb'], g['topDisplayedLb'], g['volumeLb']), (90.0, 180.0, 1200.0))
        self.assertEqual((g['weightBasis'], g['accessory'], g['twoSided']), ('per-motor', 'StraightBar', False))

    def test_only_warm_ups(self):
        group = {'sets': [{'weight': 30, 'warmUp': True}]}
        g = units.group_units(group, HANDLES, [units.set_units(s, HANDLES) for s in group['sets']])
        self.assertEqual(g['topPerMotorLb'], 30.0)
        self.assertIsNone(g['volumeLb'])


if __name__ == '__main__':
    unittest.main()
