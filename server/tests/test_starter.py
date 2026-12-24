"""A new household: what everybody finds, builds, lifts alone and together, and sees again after a restart."""
import json
import tempfile
import unittest
import uuid
from datetime import datetime, timedelta, timezone

from gym import starter
from test_household import Home
from trainer_client import BASE, REST, Person, record

FREE = '00000000-0000-0000-0000-000000000001'


class StarterTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.h = Home(temp.name)
        self.h.setup()

    def people(self, *names):
        return [Person(self.h, name) for name in names]

    def catalog(self, person):
        return {row['id']: row for row in person.call('/v6/api/movements')}

    def test_movements_and_picker(self):
        source = json.loads((starter.STARTER / 'movements.json').read_bytes())['movements']
        with self.h.running():
            river, = self.people('River')
            rows = river.call('/v6/api/movements')
            self.assertEqual({row['id'] for row in source}, {row['id'] for row in rows if not row['isGeneric']})
            self.assertEqual(len(rows), len({row['id'] for row in rows}))
            by_name = {row['name']: row for row in rows}
            for row in source:
                served = by_name[row['name']]
                self.assertEqual(row['sides'] != 'none', served['onMachine'])
                self.assertEqual(row['seconds'] is None, served['countReps'])
                self.assertEqual(row['sides'] == 'one', served['isTwoSided'])
                self.assertEqual(row['sides'] == 'alt', served['isAlternating'])
                info = served['onMachineInfo']
                if info is None:
                    continue
                # Whatever adds weight, or takes help away, is off for a movement nobody has tried on this machine.
                self.assertEqual([True] * 5, [info[key] for key in (
                    'eccentricDisabled', 'chainsDisabled', 'smartFlexDisabled', 'isometricDisabled', 'isokineticDisabled')])
                self.assertFalse(info['spotterDisabled'] or info['autoWeightOffDisabled'])
            ident = by_name['Goblet Squat']['id']
            self.assertEqual(ident, river.call('/v6/api/movements/' + ident)['id'])
            found = river.call('/v6/users/{me}/movements/suggestions?replace=' + ident)['suggestions']
            self.assertEqual(4, len(found))
            self.assertNotIn(ident, [row['movementId'] for row in found])
            for path in ('/v6/api/goals', '/v6/api/coaches', '/v6/api/training-types', '/v6/api/explore/workouts',
                         '/v6/api/program-tiles?Completed=true&limit=50&offset=0', '/v6/api/users/{me}/favorites',
                         '/v6/api/users/{me}/calibration-activities', '/v6/api/users/{me}/program-subscriptions',
                         '/v6/api/movements/form-feedback?id=' + ident, '/v6/api/users/{me}/user-workouts?types=DailyLift'):
                self.assertEqual([], river.call(path), path)
            river.call('/v6/api/users/{me}/program-subscriptions/current', expected=204)

    def test_everybody_can_change_and_delete_the_starter_workouts(self):
        titles = [row['title'] for row in json.loads((starter.STARTER / 'workouts.json').read_bytes())['workouts']]
        self.assertTrue(6 <= len(titles) <= 8)
        with self.h.running():
            river, kai = self.people('River', 'Kai')
            for person in (river, kai):
                self.assertEqual(titles, list(person.custom()))
            workout = river.workout('Leg Day')
            self.assertNotEqual(workout['id'], kai.workout('Leg Day')['id'])
            kai.call('/v6/api/workouts/' + workout['id'], expected=403)
            river.call('/v6/user-workouts/' + workout['id'], dict(workout, title='My Legs'), 'PUT')
            kai.call('/v6/user-workouts/' + workout['id'], dict(workout, title='Not mine'), 'PUT', expected=401)
            river.call('/v6/user-workouts/' + river.custom()['Press Day']['workoutId'], method='DELETE', expected=204)
        with self.h.running():
            river, kai = self.people('River', 'Kai')
            self.assertEqual([{'Leg Day': 'My Legs'}.get(name, name) for name in titles if name != 'Press Day'],
                             list(river.custom()))
            self.assertEqual(titles, list(kai.custom()))

    def test_no_weight_is_proposed_before_the_first_lift(self):
        """The app then starts at its lowest weight and the person chooses."""
        with self.h.running():
            river, = self.people('River')
            for title in river.custom():
                workout = river.workout(title)
                self.assertEqual({}, river.weights(workout), title)
                for row in workout['sets']:
                    self.assertEqual(100, row['weightPercentage'])
                    self.assertFalse(any(row[key] for key in ('burnout', 'dropSet', 'eccentric', 'chains', 'flex', 'spotter')))

    def test_one_person_lifts_every_starter_workout(self):
        with self.h.running():
            river, = self.people('River')
            catalog, day = self.catalog(river), datetime.now(timezone.utc) - timedelta(days=9)
            for place, title in enumerate(river.custom()):
                ident, = record([river], river.workout(title), catalog, 12, day + timedelta(days=place))
                found = river.call('/v6/api/formatted/users/{me}/workout-summaries/' + ident)
                self.assertEqual(title, found['name'])
            rows = river.call('/v6/api/formatted/users/{me}/workout-summaries')
            self.assertEqual(list(reversed(river.custom())), [row['name'] for row in rows])
            self.assertTrue(all(tile['completed'] for tile in river.custom().values()))
            score = river.call('/v6/api/users/{me}/strength-estimate', base=BASE)
            self.assertEqual(([], 100), (score['missing'], score['current']['overall']))

    def test_two_people_lift_an_own_workout_and_see_it_after_a_restart(self):
        with self.h.running():
            river, kai = self.people('River', 'Kai')
            catalog = self.catalog(river)
            by_name = {row['name']: row['id'] for row in catalog.values()}
            workout = dict(river.workout('Strong Middle'), id=str(uuid.uuid4()), title='Ours')
            row, = [row for row in workout['sets'] if row['sortOrder'] == 1]
            workout['sets'] = [dict(row, id=str(uuid.uuid4()), workoutId=workout['id'], movementId=by_name[name],
                                    sortOrder=place, prescribedReps=8, prescribedDuration=None)
                               for place, name in enumerate(('Bench Press', 'Seated Row', 'Biceps Curl'))]
            for key in ('createdAt', 'updatedAt'):
                workout.pop(key, None)
            create = '/local/companion/users/{me}/custom-workouts'
            saved = river.call(create, workout, expected=201)
            self.assertEqual(saved, river.call(create, workout))
            self.assertEqual(saved, river.workout('Ours'))
            ids = record([river, kai], saved, catalog, 20)

        def check(person, ident, partner):
            self.assertEqual([ident], [row['id'] for row in person.call('/v6/api/formatted/users/{me}/workout-summaries')])
            found = person.call('/v6/api/formatted/users/{me}/workout-summaries/' + ident, base=BASE)
            self.assertEqual((24, 480), (found['totalReps'], found['totalVolume']))
            self.assertEqual({by_name[name] for name in ('Bench Press', 'Seated Row', 'Biceps Curl')},
                             {group['movementId'] for group in found['movementSets']})
            raw = person.call('/v6/users/{me}/workout-activities/' + ident, base=BASE)
            self.assertEqual([partner], raw['partnerActivityIds'])
            self.assertTrue(raw['completed'])
            person.call('/v6/users/{me}/workout-activities/' + partner, expected=401)
            totals = person.call('/v6/api/users/{me}/statistics')
            self.assertEqual((1, 480, 3), (totals['workouts']['total'], totals['volume']['total'], totals['movements']['total']))
            best = person.call('/v6/api/users/{me}/statistics/movements/' + by_name['Bench Press'])
            self.assertEqual(1, best['totalSets'])
            self.assertGreater(best['maxOneRepMax']['value'], 20)
            history = person.call('/v6/api/users/{me}/movements/%s/summaries' % by_name['Bench Press'])
            self.assertEqual(8, history[0]['movementSets'][0]['sets'][0]['repCount'])
            self.assertEqual(1, person.call('/local/home/dashboard/{me}')['summary']['totalWorkouts'])
            self.assertEqual(1, person.call('/v6/users/{me}/streaks/current')['currentStreak'])
            self.assertLess(person.call('/v6/users/{me}/muscle-readiness/current')['Chest'], 100)
            self.assertEqual(['lower', 'core'],
                             person.call('/v6/api/users/{me}/strength-estimate', base=BASE)['missing'])

        with self.h.running():
            river, kai = self.people('River', 'Kai')
            check(river, ids[0], ids[1])
            check(kai, ids[1], ids[0])
            self.assertNotIn('Ours', kai.custom())
            self.assertGreaterEqual(river.weights(saved)[by_name['Bench Press']], 20)

    def test_somebody_joins_a_running_workout(self):
        with self.h.running():
            river, kai = self.people('River', 'Kai')
            catalog, workout = self.catalog(river), river.workout('Twenty Minutes')
            alone = []
            record([river], workout, catalog, 10, stop_after=3, seen=alone)
            activity, done = alone[0], alone[1:]
            request = dict(ownerUserId=river.id, newcomerUserId=kai.id, ownerActivityId=activity, workoutId=workout['id'],
                           doneSetIds=done)
            river.call('/local/partner-join', request, base=BASE)
            graph = river.call('/v6/api/workout-timelines/tandem-generate?userIds=%s&userIds=%s&initialTimeline=true'
                               % (river.id, kai.id), workout, base=BASE)
            left = [row['workoutSet']['id'] for row in graph['sections'] if row['name'] == 'WorkoutSet']
            self.assertEqual([row['id'] for row in workout['sets'] if row['id'] not in done], left)
            rest = dict(workout, sets=[row for row in workout['sets'] if row['id'] in left])
            ids = record([river, kai], rest, catalog, 10, datetime.now(timezone.utc) - timedelta(minutes=20), plan=False)
            self.assertEqual(ids[1], kai.call('/v6/api/formatted/users/{me}/workout-summaries')[0]['id'])

    def test_free_lift_knows_the_movements(self):
        with self.h.running():
            river, = self.people('River')
            catalog = self.catalog(river)
            self.assertEqual([], river.call('/v6/api/workouts/' + FREE)['sets'])
            free = [row for row in catalog.values() if row['inFreeLift'] and not row['isGeneric']]
            self.assertEqual(sum(row['onMachine'] for row in catalog.values() if not row['isGeneric']), len(free))
            self.assertTrue(all(row['onMachine'] for row in free))
            self.assertIn(REST, catalog)


if __name__ == '__main__':
    unittest.main()
