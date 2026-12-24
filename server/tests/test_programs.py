"""The starter programs: what everybody finds, and two people who begin, follow, finish, change and leave them."""
from datetime import datetime, timedelta, timezone
import json
import tempfile
import unittest
from unittest.mock import patch
import uuid

from gym import starter
from gym.checks import REST
from test_household import Home
from trainer_client import BASE, Person, record

MINE = '/v6/api/users/{me}/program-subscriptions'


class ProgramTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.h = Home(temp.name)
        self.h.setup()
        self.began = datetime.now(timezone.utc) - timedelta(days=25)

    def people(self):
        people = [Person(self.h, name) for name in ('River', 'Kai')]
        self.catalog = {row['id']: row for row in people[0].call('/v6/api/movements')}
        self.ids = {tile['title']: tile['programId'] for tile in people[0].call('/v6/api/program-tiles?limit=100&offset=0')}
        return people

    def current(self, person):
        return person.call(MINE + '/current', expected=(200, 204)) or None

    def begin(self, person, title):
        return person.call(MINE, {'programId': self.ids[title]})

    def lift(self, people, workout, *, program_of=None, **more):
        """Everybody of `program_of` whose next day this is, is in his program with it. That is what the app sends."""
        self.began += timedelta(hours=8)
        places = []
        for person in people:
            held = self.current(person) if program_of is None or person in program_of else None
            places.append({'programId': held['programId'], 'programEnrollmentId': held['id'],
                           'programWorkoutId': held['nextProgramWorkoutId']}
                          if held and held['nextWorkoutId'] == workout['id'] else None)
        return record(people, workout, self.catalog, 10, self.began, places=places, **more)

    def next_day(self, person):
        return person.call('/v6/api/program-workouts/%s/workout' % self.current(person)['nextProgramWorkoutId'])

    def number(self, person):
        held = self.current(person)
        return held and held['nextWorkoutNumber']

    def card(self, person):
        """The program's card on Home."""
        day, = person.call('/v6/users/{me}/calendar/home?includeDailyLift=true')['dailySchedules']
        return next((tile for tile in day['tiles'] if tile['type'] == 'PROGRAM_WORKOUT'), None)

    def test_a_program_trains_what_all_its_workouts_train(self):
        with self.h.running():
            self.people()
        read = starter._read
        for days, area in (['legs'], 'LOWER BODY'), (['push', 'pull'], 'UPPER BODY'), (['push', 'legs'], 'FULL BODY'):
            made_up = {'programs': [dict(read('programs.json')['programs'][0], days=days)]}
            with patch.object(starter, '_read', lambda name: made_up if name == 'programs.json' else read(name)):
                (program, _), = starter.programs(self.catalog)
            self.assertEqual(area, program['targetArea'].upper(), days)

    def test_what_everybody_finds(self):
        source = json.loads((starter.STARTER / 'programs.json').read_bytes())['programs']
        with self.h.running():
            river, kai = self.people()
            tiles = river.call('/v6/api/program-tiles?limit=100&offset=0')
            self.assertEqual([row['title'] for row in source], [tile['title'] for tile in tiles])
            self.assertEqual([], river.call('/v6/api/program-tiles?limit=100&offset=100'))
            self.assertEqual([], river.call('/v6/api/program-tiles?Completed=true&limit=100&offset=0'))
            self.assertEqual([{tile['programId'] for tile in tiles}],
                             [{tile['programId'] for tile in rail['tiles']} for rail in river.call('/v6/api/explore/programs')])
            for tile, row in zip(tiles, source):
                program = river.call('/v6/programs/' + tile['programId'])
                self.assertEqual(program, kai.call('/v6/programs/' + tile['programId']))
                self.assertEqual((row['title'], row['description'], row['level']),
                                 (program['name'], program['description'], program['level']))
                self.assertEqual((len(row['weeks']), len(row['days'])), (tile['weeks'], tile['workoutsPerWeek']))
                areas = {workout['targetArea'] for workout in program['workouts']}
                self.assertEqual(areas.pop() if len(areas) == 1 else 'FULL BODY', program['targetArea'])
                self.assertEqual(program['targetArea'], tile['targetArea'])
                days = river.call('/v6/api/program-workouts?programId=' + tile['programId'])
                self.assertEqual(program['programWorkouts'], days)
                self.assertEqual(list(range(1, tile['weeks'] * tile['workoutsPerWeek'] + 1)),
                                 [day['workoutNumber'] for day in days])
                self.assertEqual([day['id'] for day in days], [day['programWorkoutId'] for day in program['workouts']])
                self.assertEqual(len(days), len({day['workoutId'] for day in days}))
                for day in days:
                    workout = river.call('/v6/api/program-workouts/%s/workout' % day['id'])
                    self.assertEqual(workout, kai.call('/v6/api/program-workouts/%s/workout' % day['id']))
                    self.assertEqual((day['workoutId'], day['id'], day['workoutTitle'], day['duration']), (
                        workout['id'], workout['programWorkoutId'], workout['title'], workout['duration']))
                    plain = river.call('/v6/api/workouts/' + workout['id'])
                    self.assertEqual((workout['sets'], None), (plain['sets'], plain['userId']))
                    self.assertTrue({each['movementId'] for each in workout['sets']} <= set(self.catalog))
                    self.assertEqual({100}, {each['weightPercentage'] for each in workout['sets']})
                    self.assertEqual({}, river.weights(workout))
            self.assertNotIn(tiles[0]['title'], river.custom())
            river.call('/v6/programs/' + str(uuid.uuid4()), expected=404)
            river.call('/v6/api/program-workouts?programId=nonsense', expected=404)
            river.call('/v6/api/program-workouts/%s/workout' % uuid.uuid4(), expected=404)
            workout = river.call('/v6/api/workouts/' + days[0]['workoutId'])
            river.call('/v6/user-workouts/' + workout['id'], workout, 'PUT', expected=401)
            river.call('/v6/user-workouts/' + workout['id'], method='DELETE', expected=404)

    def test_weeks_add_repetitions_and_rounds(self):
        catalog = {row['id']: row for row in starter.movements()}
        found = {program['name']: bodies for program, bodies in starter.programs(catalog)}
        goals = lambda body: [each.get('prescribedReps') or -each['prescribedDuration'] for each in body['sets']
                              if each['movementId'] != REST]
        rounds = lambda body: [each['repetitionTotal'] for each in body['sets'] if each['blockStart']]
        first = found['First Month']
        self.assertEqual([[2, 2, 2, 1], [3, 3, 3, 2]], [rounds(first[0]), rounds(first[2])])
        self.assertEqual([goal + 2 for goal in goals(first[2])], goals(first[6]))
        self.assertEqual([12] * 9 + [-30] * 2, [min(goal, 12) for goal in goals(first[7])])       # seconds stay as they are
        four = found['Four Days a Week']
        self.assertEqual([3, 4], [rounds(four[1])[0], rounds(four[13])[0]])

    def test_two_people_follow_and_finish(self):
        with self.h.running():
            river, kai = self.people()
            self.assertIsNone(self.current(river))
            self.assertIsNone(self.card(river))
            first, second = self.begin(river, 'First Month'), self.begin(kai, 'Press, Row, Legs')
            self.assertEqual(first, self.begin(river, 'First Month'))                 # the same request once more
            self.assertEqual([[first], [second]], [river.call(MINE), kai.call(MINE)])
            self.assertEqual(('STARTED', 1, []), (first['status'], first['nextWorkoutNumber'], first['completedWorkouts']))
            for number in range(1, 9):
                self.assertEqual(number, self.number(river))
                workout, card = self.next_day(river), self.card(river)
                self.assertEqual((workout['id'], workout['title'], 'First Month', workout['programWorkoutId']), (
                    card['workoutId'], card['title'], card['programWorkoutsData']['programName'],
                    card['programWorkoutsData']['programWorkoutId']))
                if number == 3:                      # neither thrown away, nor lifted outside the program
                    self.lift([river], workout, discard=True)
                    self.lift([river], workout, program_of=[])
                    self.assertEqual(3, self.number(river))
                self.lift([river], workout)
                if number <= 4:
                    self.lift([kai], self.next_day(kai))
            self.assertEqual((None, None), (self.current(river), self.card(river)))
            self.assertEqual(5, self.number(kai))
        with self.h.running():
            river, kai = self.people()
            done, = river.call(MINE)
            self.assertEqual(('COMPLETED', 8), (done['status'], len(done['completedWorkouts'])))
            self.assertEqual([1, 0], [person.call('/v6/api/users/{me}/statistics')['programs']['total'] for person in (river, kai)])
            finished = river.call('/v6/api/program-tiles?Completed=true&limit=100&offset=0')
            self.assertEqual(['First Month'], [tile['title'] for tile in finished])
            self.assertTrue(finished[0]['completed'])
            self.assertEqual([1, 2, 3, 4], [day['workoutNumber'] for day in self.current(kai)['completedWorkouts']])
            last = kai.call('/v6/api/formatted/users/{me}/workout-summaries')[0]
            self.assertEqual(('Press Day', True, self.ids['Press, Row, Legs']), (last['name'], last['isInProgram'], last['programId']))
            again = self.begin(river, 'First Month')
            self.assertNotEqual(done['id'], again['id'])
            self.assertEqual((1, 'Press Day'), (self.number(river), self.lifted_today(kai)))

    def lifted_today(self, person):
        self.lift([person], person.workout('Press Day'))               # his own copy: the program does not move
        self.assertEqual(5, self.number(person))
        return person.call('/v6/api/formatted/users/{me}/workout-summaries')[0]['name']

    def test_together(self):
        """A partner lifts along. Each one's own program moves on, and only where it is that person's next day."""
        with self.h.running():
            river, kai = self.people()
            self.begin(river, 'Four Days a Week')
            self.lift([river, kai], self.next_day(river))
            self.assertEqual((2, None), (self.number(river), self.current(kai)))
            self.begin(kai, 'Four Days a Week')
            self.lift([river, kai], self.next_day(kai))                # River has done it: only Kai moves on
            self.assertEqual((2, 2), (self.number(river), self.number(kai)))
            self.lift([kai, river], self.next_day(kai))
            self.assertEqual((3, 3), (self.number(river), self.number(kai)))
            self.assertEqual([3, 2], [person.call('/v6/api/users/{me}/statistics')['workouts']['total'] - extra
                                      for person, extra in ((river, 0), (kai, 1))])

    def test_change_and_leave(self):
        with self.h.running():
            river, kai = self.people()
            old, his = self.begin(river, 'First Month'), self.begin(kai, 'First Month')
            self.lift([river], self.next_day(river))
            new = self.begin(river, 'Press, Row, Legs')                # the app begins the new one and then ends the old one
            self.assertEqual(new, self.current(river))
            self.assertEqual(['STARTED'] * 2, [row['status'] for row in river.call(MINE)])
            kai.call(f'{MINE}/{old["id"]}', method='DELETE', expected=404)
            river.call(f'{MINE}/{old["id"]}', method='DELETE', expected=204)
            river.call(f'{MINE}/{old["id"]}', method='DELETE', expected=204)
            self.assertEqual([(new['id'], 'STARTED'), (old['id'], 'STOPPED')],
                             [(row['id'], row['status']) for row in river.call(MINE)])
            self.lift([river], self.next_day(river))
            river.call(f'{MINE}/{new["id"]}', method='DELETE', expected=204)
            again = self.begin(river, 'Press, Row, Legs')              # from the beginning
            self.assertEqual((1, []), (again['nextWorkoutNumber'], again['completedWorkouts']))
            river.call(f'{MINE}/{again["id"]}', method='DELETE', expected=204)
            self.assertEqual((None, None), (self.current(river), self.card(river)))
            self.assertEqual(2, river.call('/v6/api/users/{me}/statistics')['workouts']['total'])
            self.assertEqual(his, self.current(kai))
            river.call(MINE, {'programId': str(uuid.uuid4())}, expected=404)
            river.call(MINE, ['nothing'], expected=400)

    def test_own_copies_do_not_change_a_program(self):
        with self.h.running():
            river, _ = self.people()
            self.begin(river, 'First Month')
            before = self.next_day(river)
            mine = river.workout('Whole Body, Day A')
            river.call('/v6/user-workouts/' + mine['id'], dict(mine, title='Mine', sets=mine['sets'][:1]), 'PUT')
            river.call('/v6/user-workouts/' + river.custom()['Whole Body, Day B']['workoutId'], method='DELETE', expected=204)
            self.assertEqual(before, self.next_day(river))
            self.lift([river], before)
            self.assertEqual('Whole Body, Day B', self.next_day(river)['title'])
            both = river.call('/v6/api/homegym-workouts?ids=%s,%s' % (before['id'], mine['id']), headers={
                'X-HomeGym-Snapshot': 'v1'})
            self.assertEqual([('Whole Body, Day A', None), ('Mine', river.id)], [(row['title'], row['userId']) for row in both])

    def test_a_program_is_lifted_after_the_server_was_away(self):
        """The trainer then starts without asking for a timeline and sends everything later."""
        with self.h.running():
            river, _ = self.people()
            self.begin(river, 'First Month')
            self.lift([river], self.next_day(river), plan=False)
            self.assertEqual(2, self.number(river))
            river.call('/v6/api/workout-timelines/generate?initialTimeline=true', self.next_day(river), base=BASE)


if __name__ == '__main__':
    unittest.main()
