"""Requests nobody means to send, and two at the same moment. The answer is a refusal with a reason, never a lost change."""
from concurrent.futures import ThreadPoolExecutor
import http.client
import json
import tempfile
import unittest
import uuid

from gym import serve
from gym.checks import BadRequest, parse
from test_household import Home
from trainer_client import Person

LARGE, BROKEN = '1e999', '"\\ud800"'         # JSON has both, but no number and no file can keep them


class OddRequestTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.h = Home(temp.name)
        self.h.setup()

    def raw(self, person, method, path, text):
        """The answer to a body that json.dumps would not write."""
        conn = http.client.HTTPConnection('127.0.0.1', self.h.trainer, timeout=8)
        try:
            conn.request(method, path.replace('{me}', person.id), text, {
                'Content-Type': 'application/json', 'Authorization': 'Bearer ' + person.token, 'Request-Tag': person.id})
            response = conn.getresponse()
            return response.status, json.loads(response.read() or b'null')
        finally:
            conn.close()

    def test_what_cannot_be_kept_is_refused(self):
        for text in (LARGE, '-1e999', '1' + '0' * 30, BROKEN, '{"a":[%s]}' % BROKEN, '{%s:1}' % BROKEN, '"a\\ud83dz"', b'"\xff"'):
            with self.assertRaises(BadRequest, msg=text):
                parse(text if isinstance(text, bytes) else text.encode())
        self.assertEqual(['\U0001f600', '\u00e9', 1.5, -7], parse('["\\ud83d\\ude00","\u00e9",1.5,-7]'.encode()))

    def test_an_odd_body_gets_a_refusal(self):
        with self.h.running():
            river = Person(self.h, 'River')
            workout = river.workout('Strong Middle')
            timed = dict(workout['sets'][0], prescribedReps=None, prescribedDuration=0)
            weights = json.dumps(dict(workout=dict(id=workout['id'], sets=[timed])))
            for method, path, text in (
                    ('POST', '/v6/api/users/{me}/workout-suggested-weights', weights.replace('Duration": 0', 'Duration": ' + LARGE)),
                    ('POST', '/v6/api/users/{me}/workout-suggested-weights', '{"setId":[],"workout":{"sets":[]}}'),
                    ('POST', '/local/companion/users/{me}/custom-workouts',
                     json.dumps(dict(workout, id=str(uuid.uuid4()), description='?')).replace('"?"', BROKEN)),
                    ('POST', '/local/profiles/color', '{"nativeUserId":[],"color":"#347fca"}'),
                    ('POST', '/local/profiles/remove', '{"nativeUserId":{}}'),
                    ('POST', '/oauth/revoke', '{"token":%s}' % BROKEN)):
                self.assertEqual(400, self.raw(river, method, path, text)[0], (path, text[:60]))
            chosen = '{"device":"FICTIONAL_33","profileId":%s}'
            self.assertIn(self.raw(river, 'POST', '/local/profiles/select', chosen % '[]')[0], (400, 401))
        self.assertNotIn('Traceback', self.h.log.read_text())

    def test_a_refused_daily_lift_says_what_is_wrong(self):
        with self.h.running():
            river = Person(self.h, 'River')
            day = river.call('/local/companion/users/{me}/daily-lift')['today']
            workout = dict(river.workout('Strong Middle'), id=str(uuid.uuid4()), duration=1)
            workout['sets'] = [dict(row, id=str(uuid.uuid4()), workoutId=workout['id']) for row in workout['sets']]
            for key in ('createdAt', 'updatedAt'):
                workout.pop(key, None)
            answer = river.call('/local/companion/users/{me}/daily-lift/' + day, workout, expected=400)
            self.assertIn('duration must be', ' '.join(answer['problems']))

    def test_two_changes_at_the_same_moment_are_both_kept(self):
        gym = serve.Gym(self.h.data)
        uid = gym.people.directory()[0]['nativeUserId']
        with ThreadPoolExecutor(2) as both:
            for n in range(1, 60):
                one = both.submit(gym.accounts.change, uid, {'weightPounds': n})
                other = both.submit(gym.accounts.set_goals, uid, [{'goalID': 'goal-%d' % n, 'tier': 1}])
                one.result(), other.result()
                found = gym.accounts.profile(uid)
                self.assertEqual((n, 'goal-%d' % n), (found['weightPounds'], found['goals'][0]['goalID']))

    def test_a_program_begins_once(self):
        gym = serve.Gym(self.h.data)
        uid, programs = gym.people.directory()[0]['nativeUserId'], list(gym.library.programs)
        with ThreadPoolExecutor(2) as both:
            for n in range(40):
                twice = [both.submit(gym.programs.begin, uid, {'programId': programs[n % len(programs)]}) for _ in range(2)]
                self.assertEqual(1, len({each.result()['id'] for each in twice}))
                self.assertEqual(n + 1, len(gym.programs.enrollments(uid)))
                gym.programs.leave(uid, twice[0].result()['id'])


if __name__ == '__main__':
    unittest.main()
