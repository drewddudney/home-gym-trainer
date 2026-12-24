"""The weight proposed for the next set must never be a surprise: a real motor pulls with it."""
from datetime import datetime, timedelta, timezone
import tempfile
import unittest

from gym import weights
from test_household import Home
from trainer_client import Person, record, stamp

NOW = datetime.now(timezone.utc)


def lifted(pounds, goal, reps, days=2, **changes):
    """One set of the past, as weights.lifts() gives it."""
    return {'movement': 'row', 'set': ['set', 1, 1], 'goal': goal, 'reps': reps, 'percent': 100, 'base': pounds,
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

    def test_a_share_at_the_lowest_weight_says_nothing_about_the_whole(self):
        """A tenth of 20 pounds is lifted with 5, because the trainer has no less. That does not make 20 into 50."""
        def done(percent, pounds):
            info = dict(movementId='row', setId='set', repetition=1, round=1, prescribedReps=10, weightPercentage=percent)
            what = dict(weightControlMode=10, baseWeight=pounds, duration=30, repCount=10, endTime=stamp(NOW))
            return weights.lifts({'one': info}, {'one': what})
        self.assertEqual([], done(10, 5))
        self.assertEqual([5, 20], [row['base'] for row in done(100, 5) + done(50, 20)])


class WeightAnswerTests(unittest.TestCase):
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
