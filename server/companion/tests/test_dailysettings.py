"""Daily Lift settings (dailysettings.py): validation, goals, length, the next day of a rotation, block setup.
Synthetic data only."""
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import dailysettings as S  # noqa: E402

DAY = '2037-03-12'          # a Thursday


def ago(days):
    return {1: '2037-03-11', 2: '2037-03-10', 3: '2037-03-09', 4: '2037-03-08', 5: '2037-03-07', 9: '2037-03-03',
            14: '2037-02-26', 15: '2037-02-25'}[days]


class MergeTests(unittest.TestCase):
    def merge(self, given, current=None):
        return S.merge(current, given)

    def refused(self, given, words, current=None):
        with self.assertRaises(S.SettingsError) as caught:
            self.merge(given, current)
        self.assertIn(words, str(caught.exception))

    def test_defaults(self):
        self.assertEqual(S.normalize(None), {'split': {'type': 'auto', 'rotation': []}, 'goal': 'tonal',
                                             'length': {'source': 'tonal', 'minMinutes': None, 'maxMinutes': None},
                                             'blockSetup': 'same'})
        self.assertEqual(S.normalize(None, S.defaults('any'))['blockSetup'], 'any')
        complete = self.merge({'blockSetup': 'same_gear'})
        self.assertEqual(S.normalize(complete, S.defaults('any')), complete)     # complete settings keep their values

    def test_partial_changes_keep_the_rest(self):
        first = self.merge({'goal': 'strength'})
        second = self.merge({'split': {'type': 'push_pull_legs'}}, first)
        self.assertEqual(second['goal'], 'strength')
        self.assertEqual(second['split'], {'type': 'push_pull_legs', 'rotation': ['push', 'pull', 'legs']})
        self.assertEqual(S.changed_keys(first, second), ['split'])
        self.assertEqual(S.changed_keys(second, second), [])

    def test_splits(self):
        self.assertEqual(self.merge({'split': {'type': 'body_part'}})['split']['rotation'],
                         ['chest', 'back', 'legs', 'shoulders', 'arms'])
        self.assertEqual(self.merge({'split': {'type': 'upper_lower', 'rotation': ['upper', 'lower']}})['split'],
                         {'type': 'upper_lower', 'rotation': ['upper', 'lower']})
        self.assertEqual(self.merge({'split': {'type': 'custom', 'rotation': ['legs', 'core', 'upper']}})['split'],
                         {'type': 'custom', 'rotation': ['legs', 'core', 'upper']})
        self.assertEqual(self.merge({'split': {'type': 'auto', 'rotation': []}})['split'],
                         {'type': 'auto', 'rotation': []})

    def test_split_refusals(self):
        self.refused({'split': 'push_pull_legs'}, 'settings.split must be an object')
        self.refused({'split': {'type': 'bro'}}, 'settings.split.type must be one of')
        self.refused({'split': {'type': 'custom'}}, 'rotation is required for a custom split')
        self.refused({'split': {'type': 'custom', 'rotation': []}}, 'needs 1 to 7 day types')
        self.refused({'split': {'type': 'custom', 'rotation': ['push'] * 8}}, 'needs 1 to 7 day types')
        self.refused({'split': {'type': 'custom', 'rotation': ['push', 'cardio']}}, 'needs 1 to 7 day types')
        self.refused({'split': {'type': 'custom', 'rotation': ['push', 'pull', 'push']}}, 'lists "push" twice')
        self.refused({'split': {'type': 'push_pull_legs', 'rotation': ['legs', 'push', 'pull']}},
                     'use type "custom" for another rotation')
        self.refused({'split': {'type': 'auto', 'rotation': ['push']}}, 'must be empty for auto')
        self.refused({'split': {'type': 'auto', 'days': 3}}, 'settings.split.days: unknown field')
        self.refused({'split': {'type': 'custom', 'rotation': 'push'}}, 'must be a list of day types')

    def test_goal_length_setup_refusals(self):
        self.refused({'goal': 'speed'}, 'settings.goal must be one of tonal, strength, muscle, endurance')
        self.refused({'blockSetup': 'mixed'}, 'settings.blockSetup must be one of same, same_gear, any')
        self.refused({'length': 45}, 'settings.length must be an object')
        self.refused({'length': {'minMinutes': 30, 'maxMinutes': 40}}, 'settings.length.source must be')
        self.refused({'length': {'source': 'custom'}}, 'needs minMinutes and maxMinutes for a custom length')
        self.refused({'length': {'source': 'custom', 'minMinutes': 30}}, 'needs both minMinutes and maxMinutes')
        self.refused({'length': {'source': 'custom', 'minMinutes': 9, 'maxMinutes': 40}}, 'whole number of minutes')
        self.refused({'length': {'source': 'custom', 'minMinutes': 30, 'maxMinutes': 121}}, 'whole number of minutes')
        self.refused({'length': {'source': 'custom', 'minMinutes': 30.0, 'maxMinutes': 40}}, 'whole number')
        self.refused({'length': {'source': 'custom', 'minMinutes': True, 'maxMinutes': 40}}, 'whole number')
        self.refused({'length': {'source': 'custom', 'minMinutes': 50, 'maxMinutes': 40}}, 'must not be more than')
        self.refused({'length': {'source': 'tonal', 'hours': 1}}, 'settings.length.hours: unknown field')
        self.refused({'colour': 'red'}, 'settings.colour: unknown field')
        self.refused(['goal'], 'settings must be an object')

    def test_length_keeps_custom_minutes_across_a_switch(self):
        custom = self.merge({'length': {'source': 'custom', 'minMinutes': 30, 'maxMinutes': 40}})
        tonal = self.merge({'length': {'source': 'tonal'}}, custom)
        self.assertEqual(tonal['length'], {'source': 'tonal', 'minMinutes': 30, 'maxMinutes': 40})
        back = self.merge({'length': {'source': 'custom'}}, tonal)
        self.assertEqual(back['length'], {'source': 'custom', 'minMinutes': 30, 'maxMinutes': 40})

    def test_damaged_storage_falls_back_to_defaults(self):
        broken = {'split': {'type': 'custom', 'rotation': ['push', 'push']}, 'goal': 7,
                  'length': {'source': 'custom', 'minMinutes': 90, 'maxMinutes': 30}, 'blockSetup': None}
        self.assertEqual(S.normalize(broken), S.defaults())
        self.assertEqual(S.normalize('nonsense'), S.defaults())


class GoalAndLengthTests(unittest.TestCase):
    def test_goal_words(self):
        cases = {'Build Muscle': 'muscle', 'Muscle Growth': 'muscle', 'Strength': 'strength',
                 'Get Stronger': 'strength', 'Build Strength': 'strength', 'Powerlifting': 'strength',
                 'Endurance': 'endurance', 'Lose Weight': 'endurance', 'Burn Fat': 'endurance',
                 'Burn calories': 'endurance', 'Get Lean': 'endurance', 'General Fitness': 'endurance',
                 'Cardio': 'endurance', 'Conditioning': 'endurance', 'Tone Up': 'endurance', 'Toning': 'endurance',
                 'Hypertrophy': 'muscle', 'Gain Size': 'muscle', 'Feel better': 'muscle', '': 'muscle',
                 'Downsize': 'muscle', None: 'muscle'}
        for name, goal in cases.items():
            self.assertEqual(S.goal_from_name(name), goal, name)

    def test_effective_goal(self):
        prefs = {'primaryGoal': {'goalId': 'g', 'name': 'Build Muscle'}, 'durationMinSec': 2700, 'durationMaxSec': 3600}
        eff = S.effective(S.defaults(), prefs, DAY, None)
        self.assertEqual({k: eff[k] for k in ('goal', 'goalSource', 'tonalGoal')},
                         {'goal': 'muscle', 'goalSource': 'tonal', 'tonalGoal': 'Build Muscle'})
        eff = S.effective(S.merge(None, {'goal': 'endurance'}), prefs, DAY, None)
        self.assertEqual((eff['goal'], eff['goalSource'], eff['tonalGoal']), ('endurance', 'settings', 'Build Muscle'))
        eff = S.effective(S.defaults(), {'primaryGoal': None}, DAY, None)
        self.assertEqual((eff['goal'], eff['goalSource'], eff['tonalGoal']), ('muscle', 'default', None))

    def test_effective_length(self):
        prefs = {'durationMinSec': 2700, 'durationMaxSec': 3600}
        eff = S.effective(S.defaults(), prefs, DAY, None)
        self.assertEqual((eff['minMinutes'], eff['maxMinutes'], eff['lengthSource']), (45, 60, 'tonal'))
        custom = S.merge(None, {'length': {'source': 'custom', 'minMinutes': 25, 'maxMinutes': 35}})
        eff = S.effective(custom, prefs, DAY, None)
        self.assertEqual((eff['minMinutes'], eff['maxMinutes'], eff['lengthSource']), (25, 35, 'settings'))
        eff = S.effective(S.defaults(), {}, DAY, None, (30, 50))
        self.assertEqual((eff['minMinutes'], eff['maxMinutes'], eff['lengthSource']), (30, 50, 'default'))
        self.assertEqual(S.tonal_minutes({'durationMinSec': 9000, 'durationMaxSec': 60}), (10, 120))
        self.assertIsNone(S.tonal_minutes({'durationMinSec': 0, 'durationMaxSec': 1800}))
        self.assertIsNone(S.tonal_minutes({'durationMinSec': True, 'durationMaxSec': 1800}))

    def test_shown_fills_minutes(self):
        eff = S.effective(S.defaults(), {'durationMinSec': 2700, 'durationMaxSec': 3600}, DAY, None)
        self.assertEqual(S.shown(S.defaults(), eff)['length'], {'source': 'tonal', 'minMinutes': 45, 'maxMinutes': 60})

    def test_options(self):
        options = S.options()
        self.assertEqual([s['type'] for s in options['splits']],
                         ['auto', 'push_pull_legs', 'upper_lower', 'full_body', 'body_part', 'custom'])
        self.assertEqual(options['goals'], [{'value': 'tonal', 'label': 'Follow my trainer goal'},
                                            {'value': 'strength', 'label': 'Strength'},
                                            {'value': 'muscle', 'label': 'Build muscle'},
                                            {'value': 'endurance', 'label': 'Calorie burn'}])
        self.assertEqual(options['blockSetups'], [{'value': 'same', 'label': 'Same gear and arm position'},
                                                  {'value': 'same_gear', 'label': 'Same gear'},
                                                  {'value': 'any', 'label': 'No rule'}])
        self.assertEqual(options['minutes'], {'min': 10, 'max': 120})
        days = {d['type']: d['muscleGroups'] for d in options['dayTypes']}
        self.assertEqual(days['push'], ['Chest', 'Shoulders', 'Triceps'])
        self.assertEqual(days['pull'], ['Back', 'Biceps', 'Forearms'])
        self.assertEqual(days['legs'], ['Quads', 'Glutes', 'Hamstrings', 'Calves'])
        self.assertEqual(days['upper'], days['push'] + days['pull'])
        self.assertEqual(days['lower'], days['legs'])
        self.assertEqual(len(days['full']), 12)
        self.assertEqual(days['arms'], ['Biceps', 'Triceps', 'Forearms'])
        self.assertEqual(days['core'], ['Abs', 'Obliques'])


PPL = ['push', 'pull', 'legs']


def sets(**groups):
    out = []
    for group, count in groups.items():
        out += [group] * count
    return out


class NextDayTests(unittest.TestCase):
    def test_push_after_push_legs_pull(self):
        workouts = [(ago(1), sets(Back=6, Biceps=3, Abs=4)),          # pull + a core finisher
                    (ago(2), sets(Quads=6, Glutes=4)),                # legs
                    (ago(3), sets(Chest=6, Triceps=3, Abs=3))]        # push
        nxt = S.next_day(PPL, workouts, DAY)
        self.assertEqual((nxt['type'], nxt['label'], nxt['muscleGroups']), ('push', 'Push', ['Chest', 'Shoulders',
                                                                                             'Triceps']))
        self.assertEqual(nxt['lastDone'], {'push': ago(3), 'pull': ago(1), 'legs': ago(2)})
        self.assertIn('last done 3 days ago, longer ago than pull (yesterday) and legs (2 days ago)', nxt['reason'])

    def test_never_done_counts_as_oldest_and_ties_go_by_rotation(self):
        nxt = S.next_day(PPL, [(ago(1), sets(Chest=5))], DAY)
        self.assertEqual(nxt['type'], 'pull')
        self.assertIn('pull and legs have no workout in the last 14 days', nxt['reason'])
        nxt = S.next_day(PPL, [(ago(1), sets(Chest=5)), (ago(2), sets(Back=5))], DAY)
        self.assertEqual(nxt['type'], 'legs')
        self.assertIn('it has no workout in the last 14 days', nxt['reason'])
        nxt = S.next_day(PPL, [], DAY)
        self.assertEqual(nxt['type'], 'push')
        self.assertIn('so the rotation starts at its first day', nxt['reason'])

    def test_window_and_future_workouts(self):
        nxt = S.next_day(PPL, [(ago(15), sets(Back=5)), (DAY, sets(Chest=5)), (ago(14), sets(Quads=5))], DAY)
        self.assertEqual(nxt['lastDone'], {'push': None, 'pull': None, 'legs': ago(14)})
        self.assertEqual(nxt['type'], 'push')

    def test_upper_day_counts_as_push_and_pull(self):
        nxt = S.next_day(PPL, [(ago(1), sets(Chest=5, Back=5)), (ago(4), sets(Quads=8))], DAY)
        self.assertEqual(nxt['lastDone'], {'push': ago(1), 'pull': ago(1), 'legs': ago(4)})
        self.assertEqual(nxt['type'], 'legs')

    def test_same_day_ties(self):
        nxt = S.next_day(PPL, [(ago(2), sets(Chest=4, Back=4, Quads=4))], DAY)
        self.assertEqual(nxt['type'], 'push')
        self.assertIn('were last done together', nxt['reason'])

    def test_small_share_does_not_count(self):
        nxt = S.next_day(PPL, [(ago(1), sets(Chest=9, Biceps=2)), (ago(2), sets(Back=6)), (ago(3), sets(Quads=6))],
                         DAY)
        self.assertEqual(nxt['lastDone']['pull'], ago(2))
        self.assertEqual(nxt['type'], 'legs')

    def test_core_only_counts_with_a_core_day(self):
        workouts = [(ago(1), sets(Abs=6)), (ago(2), sets(Chest=6)), (ago(3), sets(Quads=6))]
        self.assertEqual(S.next_day(['push', 'legs'], workouts, DAY)['lastDone'], {'push': ago(2), 'legs': ago(3)})
        self.assertEqual(S.next_day(['push', 'legs', 'core'], workouts, DAY)['lastDone'],
                         {'push': ago(2), 'legs': ago(3), 'core': ago(1)})
        self.assertEqual(S.next_day(['push', 'legs', 'core'], workouts, DAY)['type'], 'legs')

    def test_upper_lower_body_part_full(self):
        self.assertEqual(S.next_day(['upper', 'lower'], [(ago(1), sets(Back=5, Chest=5))], DAY)['type'], 'lower')
        rotation = ['chest', 'back', 'legs', 'shoulders', 'arms']
        workouts = [(ago(1), sets(Chest=6)), (ago(2), sets(Back=6)), (ago(3), sets(Quads=6)),
                    (ago(4), sets(Shoulders=6)), (ago(5), sets(Biceps=3, Triceps=3))]
        self.assertEqual(S.next_day(rotation, workouts, DAY)['type'], 'arms')
        full = S.next_day(['full'], workouts, DAY)
        self.assertEqual(full['type'], 'full')
        self.assertIn('the only day in this split', full['reason'])

    def test_auto_has_no_next_day(self):
        self.assertIsNone(S.next_day([], [(ago(1), sets(Chest=5))], DAY))
        self.assertEqual(S.rotation_of(S.defaults()), [])

    def test_primary_group(self):
        self.assertEqual(S.primary_group(['Chest', 'Triceps', 'Abs']), 'Chest')
        self.assertIsNone(S.primary_group([]))
        self.assertIsNone(S.primary_group(None))
        self.assertEqual(S.counts_for(sets(Chest=3, Abs=9), PPL), ['push'])        # helper core sets are left out
        self.assertEqual(S.counts_for(sets(Abs=9), PPL), [])


def move(name, accessory, height=None, angle=None):
    info = {'accessory': accessory}
    if height:
        info.update(cartHeight=height, armAngle=angle)
    return {'name': name, 'onMachineInfo': info}


CATALOG = {'a': move('Press A', 'Handles', 'Middle', 'Middle'), 'b': move('Fly B', 'Handles', 'Middle', 'Middle'),
           'c': move('Extension C', 'Rope', 'High', 'High'), 'd': move('Row D', 'Handles', 'Low', 'Low'),
           'e': move('Odd E', 'Handles')}


def plan(*blocks):
    return {'title': 't', 'description': '', 'blocks': [
        {'rounds': 2, 'restSec': 30, 'items': [{'movementId': m, 'reps': 8, 'seconds': None, 'restSec': 30}
                                               for m in block]} for block in blocks]}


class SetupTests(unittest.TestCase):
    def test_arm_values(self):
        self.assertEqual(S.arm_fields(CATALOG['a']), {'armHeight': 'middle', 'armAngle': 'middle'})
        self.assertEqual(S.arm_fields(CATALOG['e']), {'armHeight': None, 'armAngle': None})
        self.assertEqual(S.arm_fields({'onMachineInfo': {'cartHeight': 'Floor', 'armAngle': ' high '}}),
                         {'armHeight': None, 'armAngle': 'high'})
        self.assertEqual(S.arm_fields({'onMachineInfo': None}), {'armHeight': None, 'armAngle': None})
        self.assertEqual(S.arm_fields(None), {'armHeight': None, 'armAngle': None})

    def test_same(self):
        self.assertEqual(S.setup_problems(plan(['a', 'b'], ['c'], ['d', 'd']), CATALOG, 'same'), [])
        errors = S.setup_problems(plan(['a', 'c'], ['a', 'd']), CATALOG, 'same')
        self.assertEqual(len(errors), 2)
        self.assertTrue(errors[0].startswith('blocks[0]: block setup "same" means one gear and arm position per '
                                             'block, but this block mixes Press A (Handles, arm height middle, arm '
                                             'angle middle); Extension C (Rope, arm height high, arm angle high)'))
        self.assertIn('blocks[1]:', errors[1])
        self.assertIn('Row D (Handles, arm height low, arm angle low)', errors[1])

    def test_unknown_arm_data_must_be_alone(self):
        self.assertEqual(S.setup_problems(plan(['e'], ['e', 'e']), CATALOG, 'same'), [])
        errors = S.setup_problems(plan(['a', 'e']), CATALOG, 'same')
        self.assertEqual(len(errors), 1)
        self.assertIn('Odd E has no arm position in the catalog, so it must be alone in a block', errors[0])
        self.assertIn('nope', S.setup_problems(plan(['a', 'nope']), CATALOG, 'same')[0])

    def test_same_gear_and_any(self):
        self.assertEqual(S.setup_problems(plan(['a', 'd', 'e']), CATALOG, 'same_gear'), [])
        errors = S.setup_problems(plan(['a', 'c']), CATALOG, 'same_gear')
        self.assertEqual(errors, ['blocks[0]: block setup "same_gear" means one gear per block, but this block '
                                  'mixes Press A (Handles); Extension C (Rope); split it into blocks of one setup '
                                  'each'])
        self.assertEqual(S.setup_problems(plan(['a', 'c', 'e']), CATALOG, 'any'), [])


class StoreTests(unittest.TestCase):
    def test_store_round_trip(self):
        with tempfile.TemporaryDirectory() as folder:
            store = S.SettingsStore(Path(folder) / 'settings.json')
            self.assertEqual(store.get('p1'), (None, None))
            store.put('p1', S.merge(None, {'goal': 'strength'}), '2037-01-01T00:00:00Z')
            stored, updated = store.get('p1')
            self.assertEqual((stored['goal'], updated), ('strength', '2037-01-01T00:00:00Z'))
            self.assertEqual(store.get('p2'), (None, None))
            self.assertEqual(sorted(p.name for p in Path(folder).iterdir()), ['settings.json'])


if __name__ == '__main__':
    unittest.main()
