"""The weight proposed for the next set must never be a surprise: a real motor pulls with it."""
from datetime import datetime, timedelta, timezone
import tempfile
import unittest
import uuid

from gym import summary, weights
from test_household import Home
from trainer_client import Person, measured, record, stamp

NOW = datetime.now(timezone.utc)


def lifted(pounds, goal, reps, days=2, **changes):
    """One set of the past, as weights.lifts() gives it."""
    return {'movement': 'row', 'set': ['set', 1, 1], 'goal': goal, 'reps': reps, 'full': reps, 'percent': 100, 'base': pounds,
            'end': stamp(NOW - timedelta(days=days)), 'effort': 0, 'helped': False, **changes}


def asked(goals, past=(), running=(), alternating=False):
    """The answers for one workout with a set of the same movement for each goal."""
    rows = [dict(id=f'set-{n}', movementId='row', prescribedReps=goal) for n, goal in enumerate(goals)]
    movement = dict(countReps=True, onMachine=True, isAlternating=alternating)
    return [row['weight'] for row in weights.suggest(dict(workout=dict(sets=rows)), lambda _: past, running, lambda _: movement)]


class WeightRuleTests(unittest.TestCase):
    def test_half_of_the_goal_is_a_miss(self):
        """Five of ten means too heavy. Only an alternating movement may count one arm of two."""
        self.assertLess(asked([10], [[lifted(100, 10, 5)]])[0], 100)
        self.assertLess(asked([8], [[lifted(100, 8, 4)]])[0], 100)
        self.assertGreater(asked([10], [[lifted(100, 10, 5)]], alternating=True)[0], 100)

    def test_a_failed_set_never_leads_to_a_heavier_one(self):
        """Three of ten at 100 pounds: a set of five is no reason for more than 100."""
        self.assertLess(asked([5], [[lifted(100, 10, 3)]])[0], 100)
        self.assertLessEqual(asked([10, 5], [[lifted(100, 10, 3)]])[1], 100)
        self.assertLessEqual(asked([5], running=[lifted(100, 10, 3, 0)])[0], 100)

    def test_few_repetitions_after_many_are_no_leap(self):
        """The same limit for every set of the workout, not only for its first one."""
        first, = asked([1], [[lifted(40, 30, 30)]])
        self.assertLessEqual(first, 46)
        self.assertLessEqual(asked([30, 1], [[lifted(40, 30, 30)]])[1], 47)
        self.assertLessEqual(asked([1], running=[lifted(40, 30, 30, 0)])[0], 46)

    def test_an_old_best_does_not_win_over_last_week(self):
        past = [[lifted(40, 12, 12, 7)], [lifted(100, 10, 10, 730)]]
        self.assertLess(asked([10], past)[0], 47)
        past = [[lifted(90, 12, 12, 7)], [lifted(100, 10, 10, 14)]]
        self.assertEqual(102, asked([10], past)[0])

    def test_nothing_lifted_is_a_miss(self):
        self.assertLess(asked([1], [[lifted(100, 1, 0)]])[0], 100)

    def test_a_raised_light_set_does_not_raise_the_whole_weight(self):
        """40 pounds, then a set planned with half of it that somebody lifts with 30: the whole weight is still 40, not 60."""
        rows = [lifted(40, 10, 10, set=['one', 1, 1]), lifted(30, 10, 10, 1.9, percent=50, set=['two', 1, 1])]
        self.assertLessEqual(asked([10], [rows])[0], 41)
        self.assertLessEqual(asked([10], running=rows)[0], 40)
        rows[1]['base'] = 10                    # a set made lighter counts
        self.assertLess(asked([10], [rows])[0], 22)
        self.assertEqual(20, asked([10], running=rows)[0])

    def test_a_rest_with_more_weight_is_no_reason_for_even_more(self):
        """Four repetitions with 30 pounds, weight off, and six with 45: the next set gets the 45 this person chose."""
        mixed = [30] * 4 + [45] * 6

        def done(pounds, goal=10):
            row, info = str(uuid.uuid4()), dict(movementId='row', setId='set', repetition=1, round=1, prescribedReps=goal)
            return weights.lifts({row: info}, {row: measured(row, NOW - timedelta(days=2), len(pounds), pounds)})
        self.assertEqual([(45, 10, 6)], [(row['base'], row['reps'], row['full']) for row in done(mixed)])
        self.assertEqual(46, asked([10], [done([45] * 10)])[0])
        self.assertEqual(45, asked([10], [done(mixed)])[0])
        self.assertLessEqual(asked([5], [done(mixed)])[0], 45)
        self.assertLessEqual(asked([10, 5], [done(mixed)])[1], 45)
        self.assertLessEqual(asked([5], running=done(mixed))[0], 45)
        self.assertEqual(46, asked([6], [done(mixed, 6)])[0], 'the goal was reached with the 45 alone')
        self.assertEqual(31, asked([10], [done(mixed[::-1])])[0], 'made lighter: all ten had that much')

    def test_a_share_at_the_lowest_weight_says_nothing_about_the_whole(self):
        """A tenth of 20 pounds is lifted with 5, because the trainer has no less. That does not make 20 into 50."""
        def done(percent, pounds):
            info = dict(movementId='row', setId='set', repetition=1, round=1, prescribedReps=10, weightPercentage=percent)
            what = dict(weightControlMode=10, baseWeight=pounds, duration=30, repCount=10, endTime=stamp(NOW))
            return weights.lifts({'one': info}, {'one': what})
        self.assertEqual([], done(10, 5))
        self.assertEqual([5, 20], [row['base'] for row in done(100, 5) + done(50, 20)])


class BestSingleTests(unittest.TestCase):
    BAR = dict(isAlternating=False, countReps=True, onMachineInfo=dict(accessory='StraightBar'))
    HANDLES = dict(BAR, onMachineInfo=None)

    def single(self, pounds, **more):
        return summary.one_rep_max(dict(measured(str(uuid.uuid4()), NOW, len(pounds), pounds), **more), self.HANDLES)

    def test_each_weight_counts_with_its_own_repetitions(self):
        curve = summary.curve
        self.assertAlmostEqual(45 / curve(10), self.single([45] * 10))
        self.assertAlmostEqual(45 / curve(6), self.single([30] * 4 + [45] * 6))
        self.assertAlmostEqual(45 / curve(6), self.single([45] * 6 + [30] * 4))
        self.assertAlmostEqual(30 / curve(10), self.single([30] * 9 + [35]))
        self.assertAlmostEqual(40 / curve(5), self.single([20] + [40] * 5 + [20]))
        self.assertIsNone(self.single([45], reps=[], repCount=0))
        self.assertAlmostEqual(45 / curve(8), self.single([45], reps=[], repCount=8), msg='written in by hand')

    def test_the_line_of_the_set_says_from_and_to(self):
        plan = dict(id='a', repetition=1, repetitionTotal=1, warmUp=False, dropSet=False, prescribedReps=10)
        for movement, arms in ((self.HANDLES, 1), (self.BAR, 2)):
            def line(pounds):
                return summary._line([(plan, measured(str(uuid.uuid4()), NOW, len(pounds), pounds))], movement, False)
            mixed, same = line([30] * 4 + [45] * 6), line([45] * 10)
            self.assertEqual(([30 * arms, 45 * arms], 45, 10), (mixed['weightRange'], mixed['weight'], mixed['repCount']))
            self.assertEqual(round(45 / summary.curve(6) * arms), mixed['oneRepMax'])
            self.assertNotIn('weightRange', same)
            self.assertEqual(90 if arms == 2 else None, same.get('barWeight'))


class WeightAnswerTests(unittest.TestCase):
    def test_a_set_made_heavier_in_a_break_is_saved_and_read_as_it_was(self):
        with tempfile.TemporaryDirectory() as folder:
            home = Home(folder)
            home.setup()
            with home.running():
                river = Person(home, 'River')
                catalog = {row['id']: row for row in river.call('/v6/api/movements')}
                workout = river.workout('Strong Middle')
                move = next(row['movementId'] for row in workout['sets']
                            if (row.get('prescribedReps') or 0) > 4 and catalog[row['movementId']]['onMachine'])
                goal = next(row['prescribedReps'] for row in workout['sets'] if row['movementId'] == move)
                for days, pounds in ((9, lambda n: [45] * n), (5, lambda n: [30] * (n - 3) + [50] * 3)):
                    record([river], workout, catalog, pounds, datetime.now(timezone.utc) - timedelta(days=days))
                best = {row['movementId']: row for row in river.call('/v6/api/users/{me}/statistics/movements')}[move]
                single = max(summary.one_rep_max(measured(str(uuid.uuid4()), NOW, reps, pounds), catalog[move])
                             for reps, pounds in ((goal, 45), (3, 50)))
                arms = 2 if summary.is_bar(catalog[move]) else 1
                self.assertAlmostEqual(single, best['maxOneRepMax']['value'] / arms, delta=.6)
                self.assertEqual(50, river.weights(workout)[move])

    def test_a_workout_nobody_ended_does_not_fix_the_weight(self):
        """The app lost its data in the middle of a workout: the server keeps it open, but it is not going on any more."""
        with tempfile.TemporaryDirectory() as folder:
            home = Home(folder)
            home.setup()
            with home.running():
                river = Person(home, 'River')
                catalog = {row['id']: row for row in river.call('/v6/api/movements')}
                workout, today = river.workout('Strong Middle'), datetime.now(timezone.utc)
                move = next(row['movementId'] for row in workout['sets']
                            if row.get('prescribedReps') and catalog[row['movementId']]['onMachine'])
                record([river], workout, catalog, 80, today - timedelta(days=90), stop_after=len(workout['sets']), seen=[])
                record([river], workout, catalog, 20, today - timedelta(days=3))
                self.assertLess(river.weights(workout)[move], 25)
                record([river], workout, catalog, 30, today - timedelta(hours=1), stop_after=len(workout['sets']), seen=[])
                self.assertEqual(30, river.weights(workout)[move])


if __name__ == '__main__':
    unittest.main()
