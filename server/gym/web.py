"""What the server answers to the trainer app and, on the same private port, to the phone service.

The app sends a workout under a prefix that says how it was made: v1 and v2 entered by hand, v3 measured by the trainer.
A prefix answers only the requests of a workout, and only when this household has a trainer.
"""
from collections import namedtuple
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import re
import shutil
import sqlite3
import sys
import traceback
from urllib.parse import parse_qsl, urlsplit

from . import VERSION, by_hand, home, muscles, music, powered, weights
from .checks import (ID, BadRequest, Missing, NotAllowed, Refused, WrongPerson, dump, need, now, paged, parse, valid_id,
                     when)
from .daily_lift import OPEN_FOR, RULES, NotSafe
from .people import CHOSEN

STORE = 'pi-v1'                          # the name under which the app knows the household's own server
PHONES = 'home-gym-phones'               # how the phone service signs in
BY_HAND, MEASURED = by_hand.SOURCE, powered.SOURCE
PREFIXES = {'/local/homegym/v1': BY_HAND, '/local/homegym/v2': BY_HAND, '/local/homegym/v3': MEASURED}
MOST_BYTES = 4 * 1024 * 1024
MOST_AT_ONCE, MOST_DETAILS = 8, 512 * 1024

Answer = namedtuple('Answer', 'value status headers', defaults=(200, {}))
Route = namedtuple('Route', 'method pattern call where')
NOTHING = Answer(None, 204)
ROUTES = []


def route(method, path, where=''):
    """{me} is the signed-in person, {id} any id. `where`: a = also under every prefix, 1 = under v1 and v2, 3 = under v3,
    ! = only there."""
    pattern = re.compile(re.escape(path).replace(r'\{me\}', '(?P<me>%s)' % ID).replace(r'\{id\}', '(%s)' % ID))

    def keep(call):
        ROUTES.append(Route(method, pattern, call, where))
        return call
    return keep


class Ask:
    """One request."""

    def __init__(self, handler, source):
        self.handler, self.gym, self.source = handler, handler.server.gym, source
        url = urlsplit(handler.path)
        self.query = dict(parse_qsl(url.query, keep_blank_values=True))
        self.pairs = parse_qsl(url.query, keep_blank_values=True)
        self.headers, self._uid = handler.headers, None

    @property
    def uid(self):
        """The signed-in person."""
        if self._uid is None:
            self._uid = self.gym.people.signed_in(self.headers.get('Authorization'))
        return self._uid

    def of(self, uid):
        """The path or the request names a person: it must be the one who is signed in."""
        if uid != self.uid or self.headers.get('Request-Tag', uid) != uid:
            raise WrongPerson()
        return uid

    def snapshot(self):
        return self.headers.get('X-HomeGym-Snapshot') == 'v1'

    def body(self, most=MOST_BYTES):
        return self.handler.json_body(most)


# ---------------------------------------------------------------- people
@route('GET', '/generate_204', 'a')
def alive(_ask):
    return NOTHING


@route('GET', '/local/profiles', 'a')
def directory(ask):
    return {'profiles': ask.gym.directory(), 'loginRequired': False, **({'watchAssignments': 1} if ask.gym.phones else {})}


@route('GET', '/local/profiles/colors', '1')
def colors(ask):
    rows = ask.gym.people.directory()
    return {'colors': {row['nativeUserId']: row['color'] for row in rows if row['color']},
            'names': {row['nativeUserId']: row['displayName'] for row in rows}}


@route('POST', '/local/profiles', '1')
def new_person(ask):
    body = ask.body(4096)
    if ask.source is None:
        need(isinstance(body, dict) and set(body) == {'displayName'}, 'A name is needed')
        made = ask.gym.people.create(body['displayName'])
    else:
        need(isinstance(body, dict) and set(body) == {'profileId', 'displayName', 'color', 'device'}
             and all(isinstance(value, str) for value in body.values()) and CHOSEN.fullmatch(body['profileId']),
             'Invalid profile request')
        if body['device'] != ask.gym.trainer:
            raise NotAllowed('Another trainer')
        made = ask.gym.people.create(body['displayName'], body['color'], body['profileId'])
    ask.gym.library.settle(made['nativeUserId'])
    return Answer({'profile': {'id': made['id'], 'displayName': made['displayName']}, 'profiles': ask.gym.directory()}, 201)


@route('POST', '/local/profiles/select', 'a')
def select(ask):
    body = ask.body(4096)
    need(isinstance(body, dict), 'A profile is needed')
    if body.get('device') not in (PHONES, ask.gym.trainer or PHONES):
        raise WrongPerson('Another trainer')
    found = ask.gym.people.select(valid_id(body.get('profileId')))
    ask.gym.library.settle(ask.gym.people.signed_in('Bearer ' + found['access_token']))
    return found


@route('POST', '/local/profiles/color')
def paint(ask):
    body = ask.body(4096)
    need(isinstance(body, dict), 'A color is needed')
    ask.gym.people.paint(valid_id(body.get('nativeUserId')), body.get('color'))
    return colors(ask)


@route('POST', '/local/profiles/remove')
def remove(ask):
    body = ask.body(4096)
    need(isinstance(body, dict), 'A person is needed')
    ask.gym.people.remove(valid_id(body.get('nativeUserId')))
    return {'profiles': ask.gym.directory()}


@route('POST', '/oauth/token')
def renew(ask):
    body = ask.body(4096)
    need(isinstance(body, dict) and body.get('grant_type') == 'refresh_token', 'A renewal is needed')
    return ask.gym.people.renew(body.get('refresh_token'))


@route('POST', '/oauth/revoke', 'a')
def leave(ask):
    body = ask.body(4096)
    ask.gym.people.leave(body.get('token') if isinstance(body, dict) else None)
    return {}


@route('GET', '/v6/api/users/userinfo', 'a')
def who_am_i(ask):
    found = ask.gym.accounts.profile(ask.of(ask.uid))
    marked = ask.snapshot() and ask.headers.get('X-HomeGym-Catalogue') == 'v1' and ask.gym.trainer
    return Answer(found, headers={'X-HomeGym-Catalogue': ask.gym.stamp()} if marked else {})


@route('GET', '/v6/api/users/{me}')
def account(ask):
    return ask.gym.accounts.profile(ask.uid)


@route('PATCH', '/v6/api/users/{me}')
def change_account(ask):
    return ask.gym.accounts.change(ask.uid, ask.body())


@route('PUT', '/v6/api/users/{me}/goals')
def goals_of(ask):
    ask.gym.accounts.set_goals(ask.uid, ask.body())
    return NOTHING


@route('GET', '/v6/api/users/{me}/user-settings')
def settings(ask):
    return ask.gym.accounts.settings(ask.uid)


# ---------------------------------------------------------------- movements and workouts
@route('GET', '/v6/api/movements', 'a')
def movements(ask):
    return list(ask.gym.library.catalog().values())


@route('GET', '/v6/api/movements/form-feedback')
def nothing_yet(_ask):
    """Lists the app asks for that this server never fills."""
    return []


for path in ('/v6/api/users/{me}/favorites', '/v6/api/users/{me}/calibration-activities', '/v6/api/goals', '/v6/api/coaches',
             '/v6/api/training-types', '/v6/api/explore/workouts'):
    route('GET', path)(nothing_yet)
route('GET', '/v6/api/training-effect-goals')(lambda _ask: {'goals': [], 'relations': []})


@route('GET', '/v6/api/movements/{id}')
def one_movement(ask, ident):
    found = ask.gym.library.catalog().get(ident)
    if found is None:
        raise Missing('No such movement')
    return found


@route('GET', '/v6/users/{me}/movements/suggestions')
def replacements(ask):
    return ask.gym.library.replacements(valid_id(ask.query.get('replace')))


@route('GET', '/v6/api/workouts/{id}', 'a')
def workout(ask, ident):
    return ask.gym.library.workout(ask.uid, ident)


@route('GET', '/v6/api/homegym-workouts')
def some_workouts(ask):
    if not ask.snapshot():
        raise Missing()
    uid, idents = ask.uid, ask.query.get('ids', '').split(',')
    need(len(idents) <= MOST_AT_ONCE and len(set(idents)) == len(idents) and all(map(valid_id, idents)), 'Up to eight ids')
    found = []
    for ident in idents:
        try:
            found.append(ask.gym.library.workout(uid, ident))
        except Missing:
            found.append(None)
    return found if len(dump(found)) <= MOST_DETAILS else Answer({'error': 'Ask for one at a time'}, 413)


@route('GET', '/v6/api/explore/custom-workouts')
def own_workouts(ask):
    rows = ask.gym.library.rails(ask.uid, ask.gym.history.past(ask.uid).last_done())
    return Answer(rows, headers={'X-HomeGym-Details': 'v1'} if ask.snapshot() else {})


@route('POST', '/local/companion/users/{me}/custom-workouts')
def make_workout(ask):
    made, new = ask.gym.library.create(ask.uid, ask.body())
    return Answer(made, 201 if new else 200)


@route('PUT', '/v6/user-workouts/{id}')
def change_workout(ask, ident):
    return ask.gym.library.change(ask.uid, ident, ask.body())


@route('DELETE', '/v6/user-workouts/{id}')
def delete_workout(ask, ident):
    ask.gym.library.delete(ask.uid, ident)
    return NOTHING


@route('POST', '/v6/api/users/{me}/workout-suggested-weights')
def suggested_weights(ask):
    body, uid = ask.body(), ask.uid
    workout = body.get('workout') if isinstance(body, dict) else None
    ident = workout.get('id') if isinstance(workout, dict) else None
    running = [row for each in ask.gym.recordings.running(uid)
               if each.start['workoutId'] == ident and when(each.start['beginTime']) >= now() - OPEN_FOR
               for row in weights.lifts(each.infos, each.sets)]
    return weights.suggest(body, ask.gym.history.past(uid).lifts, running, lambda move: ask.gym.library.movement(uid, move))


# ---------------------------------------------------------------- programs
@route('GET', '/v6/api/explore/programs')
def program_shelf(ask):
    return ask.gym.programs.shelf(ask.uid)


@route('GET', '/v6/api/program-tiles')
def program_tiles(ask):
    rows = ask.gym.programs.tiles(ask.uid, ask.query.get('Completed') == 'true')
    rows, more = paged(rows, {'Pg-' + key.title(): ask.query[key] for key in ('limit', 'offset') if key in ask.query})
    return Answer(rows, headers=more)


@route('GET', '/v6/api/program-workouts')
def program_days(ask):
    return ask.gym.programs.days(ask.query.get('programId'))


@route('GET', '/v6/api/program-workouts/{id}/workout')
def program_day(ask, ident):
    return ask.gym.programs.day(ask.uid, ident)


@route('GET', '/v6/programs/{id}')
def program(ask, ident):
    return ask.gym.programs.one(ident)


@route('GET', '/v6/api/users/{me}/program-subscriptions')
def enrollments(ask):
    return ask.gym.programs.enrollments(ask.uid)


@route('GET', '/v6/api/users/{me}/program-subscriptions/current')
def running_program(ask):
    return ask.gym.programs.current(ask.uid) or NOTHING


@route('POST', '/v6/api/users/{me}/program-subscriptions')
def begin_program(ask):
    return ask.gym.programs.begin(ask.uid, ask.body())


@route('DELETE', '/v6/api/users/{me}/program-subscriptions/{id}')
def leave_program(ask, ident):
    ask.gym.programs.leave(ask.uid, ident)
    return NOTHING


@route('GET', '/v6/users/{me}/calendar/home')
def calendar(ask):
    return ask.gym.programs.calendar(ask.uid, ask.gym.daily.today(), ask.gym.daily.due(ask.uid))


# ---------------------------------------------------------------- a workout is lifted
@route('POST', '/v6/api/workout-timelines/generate', 'a!')
def timeline(ask):
    return ask.gym.plans.timeline(ask.uid, ask.body(), ())


@route('POST', '/v6/api/workout-timelines/tandem-generate', 'a!')
def timeline_for_two(ask):
    people = [value for key, value in ask.pairs if key == 'userIds']
    need(len(people) == 2, 'Two people are needed')
    return ask.gym.plans.timeline(ask.of(people[0]), ask.body(), (people[1],))


@route('POST', '/local/partner-join', '3!')
def join(ask):
    return ask.gym.plans.join(ask.uid, ask.body())


@route('POST', '/v6/users/{me}/workout-activities', 'a!')
def begin(ask):
    ask.gym.recordings.begin(ask.uid, ask.body(), ask.source)
    return NOTHING


@route('GET', '/v6/users/{me}/workout-activities/{id}', 'a')
def recording(ask, ident):
    return Answer(ask.gym.recordings.find(ask.uid, ident).shown(), headers={'X-Local-Data-Source': 'native-local-recording'})


@route('GET', '/v6/users/{me}/workout-activities/{id}/set-activities/{id}', '3')
def recorded_set(ask, ident, set_id):
    return ask.gym.recordings.one_set(ask.uid, ident, set_id)


def upload(method, tail, action, where):
    """One step of a running workout."""
    def call(ask, ident, set_id=''):
        body = None if method == 'DELETE' else ask.body()
        ask.gym.recordings.add(ask.uid, ident, action, set_id, body, ask.source)
        return NOTHING
    route(method, '/v6/users/{me}/workout-activities/{id}' + tail, where)(call)


upload('PUT', '/set-activities/{id}', 'set', 'a!')
upload('PUT', '/complete', 'finish', 'a!')
upload('POST', '/set-activities', 'info', '3!')
upload('DELETE', '/set-activities/{id}', 'remove', '3!')
upload('POST', '/set-activities/{id}/infos', 'weight_off', '3!')
upload('POST', '/calories', 'calories', '3!')
upload('POST', '/heart-rates', 'heart', '3!')
upload('POST', '/heart-rate-values', 'samples', '3!')


# ---------------------------------------------------------------- looking back
@route('GET', '/v6/api/formatted/users/{me}/workout-summaries')
def summaries(ask):
    rows, more = ask.gym.history.page(ask.uid, ask.headers)
    return Answer(rows, headers=more)


@route('GET', '/v6/api/formatted/users/{me}/workout-summaries/{id}', 'a')
def summary(ask, ident):
    return Answer(ask.gym.history.one(ask.uid, ident), headers={'X-Local-Data-Source': 'native-saved-local-recording'})


@route('GET', '/v6/api/users/{me}/workout-activities/{id}/heart-rates', '3')
def heart(ask, ident):
    return ask.gym.history.heart(ask.uid, ident)


@route('GET', '/local/home/dashboard/{me}')
def dashboard(ask):
    return home.dashboard(ask.gym.history.past(ask.uid), ask.gym.zone, ask.gym.now())


@route('GET', '/v6/api/users/{me}/statistics')
def statistics(ask):
    return dict(ask.gym.history.past(ask.uid).statistics(ask.gym.zone, len(ask.gym.programs.finished(ask.uid))), userId=ask.uid)


route('GET', '/v6/users/{me}/statistics')(statistics)


@route('GET', '/v6/api/users/{me}/statistics/movements')
def movement_statistics(ask):
    past = ask.gym.history.past(ask.uid)
    return [past.movement(ident) for ident in sorted(past.by_movement)]


@route('GET', '/v6/api/users/{me}/statistics/movements/{id}')
def movement_statistic(ask, ident):
    return ask.gym.history.past(ask.uid).movement(ident)


@route('GET', '/v6/api/users/{me}/movements/{id}/summaries')
def movement_history(ask, ident):
    rows, more = ask.gym.history.of_movement(ask.uid, ident, ask.headers)
    return Answer(rows, headers=more)


@route('GET', '/v6/users/{me}/streaks/current')
def streak(ask):
    return ask.gym.history.past(ask.uid).streak(ask.uid, ask.gym.zone, ask.gym.now())


@route('GET', '/v6/users/{me}/muscle-readiness/current')
def readiness(ask):
    found, count = muscles.readiness(ask.gym.history.past(ask.uid).entries, ask.gym.now())
    return Answer(found, headers={'X-Local-Data-Source': 'muscle-estimate', 'X-Local-Readiness-Workouts': str(count),
                                  'X-Local-Readiness-Window-Hours': str(muscles.FRESH_AFTER)})


@route('GET', '/v6/api/users/{me}/strength-estimate', '3')
def strength(ask):
    return muscles.strength(ask.gym.history.past(ask.uid).entries, ask.gym.library.catalog())


# ---------------------------------------------------------------- the workout of the day
def _by(ask):
    name = ask.headers.get('X-Local-Requested-By')
    need(name is None or re.fullmatch('[A-Za-z0-9 ._@-]{1,64}', name), 'Invalid name in X-Local-Requested-By')
    return name


@route('GET', '/v6/api/users/{me}/user-workouts')
def due_today(ask):
    return ask.gym.daily.due(ask.uid) if ask.query.get('types') == 'DailyLift' else ask.gym.library.shelf(ask.uid)


@route('GET', '/local/companion/users/{me}/daily-lift')
def daily_lifts(ask):
    return ask.gym.daily.list(ask.uid, ask.query.get('from'), ask.query.get('to'))


@route('PUT', '/local/companion/users/{me}/daily-lift/{id}')
def choose_daily_lift(ask, day):
    return ask.gym.daily.choose(ask.uid, day, ask.body(), _by(ask))


@route('POST', '/local/companion/users/{me}/daily-lift/{id}')
def make_daily_lift(ask, day):
    found = ask.gym.daily.make(ask.uid, day, ask.body(), _by(ask))
    return Answer(found, 201 if found['workoutCreated'] or found['assignmentChanged'] else 200)


@route('DELETE', '/local/companion/users/{me}/daily-lift/{id}')
def clear_daily_lift(ask, day):
    return {'cleared': ask.gym.daily.clear(ask.uid, day)}


# ---------------------------------------------------------------- a new version of the app
@route('GET', '/local/update')
def update(ask):
    code = ask.query.get('code')
    need(code is None or re.fullmatch('[0-9]{1,10}', code), 'Invalid version')
    return ask.gym.updates.status(code and int(code))


@route('POST', '/local/update/check')
def look_for_update(ask):
    ask.gym.updates.ask()
    return ask.gym.updates.status()


@route('GET', '/local/update/app')
def new_app(ask):
    return ask.gym.updates.app()


# ---------------------------------------------------------------- HTTP
class Handler(BaseHTTPRequestHandler):
    protocol_version, server_version, sys_version = 'HTTP/1.1', 'HomeGym/' + VERSION, ''
    timeout = 75                         # an idle connection

    def setup(self):
        super().setup()
        self.connection.setsockopt(6, 1, 1)      # TCP_NODELAY: small answers go out at once

    def _serve(self):
        self.from_app, self.taken = {}, self.headers.get('Content-Length', '0') == '0'
        try:
            if music.handles(self.command, self.path):
                self.taken = True                # the music part reads and answers for itself
                return music.handle(self)
            found = self._find()
            answer = found if isinstance(found, Answer) else Answer(found)
        except Refused as error:
            answer = Answer({'error': error.words, **({'rules': RULES, 'problems': error.problems}
                                                      if isinstance(error, NotSafe) else {})}, error.status)
        except (OSError, sqlite3.Error) as error:
            if isinstance(error, ConnectionError):
                raise
            answer = self._broken(503)
        except Exception:
            answer = self._broken(500)
        self._note(answer)
        if not self.taken:
            self.close_connection = True         # nobody read the body, the next request would begin inside it
        if hasattr(answer.value, 'read'):
            return self.reply_file(answer.value)
        raw = b'' if answer.status == 204 else json.dumps(answer.value, ensure_ascii=False, allow_nan=False,
                                                          separators=(',', ':')).encode()
        self.reply(answer.status, raw, {**self.from_app, **answer.headers})

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = _serve

    def _broken(self, status):
        print(traceback.format_exc(), file=sys.stderr, flush=True)
        return Answer({'error': 'The server could not answer. Its log says why'}, status)

    def _note(self, answer):
        """A refused save must leave a trace. Ids and names stay out of the log."""
        if answer.status >= 400 and self.command != 'GET':
            path = re.sub(r'(?<=/)(?=[^/]*[0-9])(?!v[0-9]+(?:/|$))[^/?]+', '…', urlsplit(self.path).path)
            print('%s %s %d %s' % (self.command, path, answer.status, answer.value.get('error', '')), file=sys.stderr, flush=True)

    def _find(self):
        """The answer of the route for this request."""
        gym, headers = self.server.gym, self.headers
        prefix = next((each for each in PREFIXES if self.path.startswith(each + '/')), None)
        host = headers.get('Host', '').rpartition(':')[0]
        single = all(len(headers.get_all(name, ())) < 2 for name in (
            'Host', 'Content-Length', 'Authorization', 'Request-Tag', 'Content-Type'))
        # A web page can reach a port of this computer too, but it cannot leave out its Origin.
        clean = single and host in gym.hosts and 'Origin' not in headers and 'Transfer-Encoding' not in headers
        if prefix:
            if not clean or gym.trainer is None:
                raise Missing()
            self.path, source = self.path[len(prefix):], PREFIXES[prefix]
        elif not clean:
            raise NotAllowed('Only the trainer and this computer may ask')
        else:
            source = None
        if headers.get('X-HomeGym-Target', gym.id) != gym.id:
            return Answer({'error': 'This is another household'}, 409)
        path = urlsplit(self.path).path
        for each in ROUTES:
            match = each.pattern.fullmatch(path)
            if match and each.method == self.command and _open(each.where, source):
                if gym.trainer and (source or headers.get('X-HomeGym-Snapshot')):
                    self.from_app = {'X-HomeGym-Store': STORE}
                ask = Ask(self, source)
                if 'me' in match.groupdict():
                    ask.of(match['me'])
                    return each.call(ask, *match.groups()[1:])
                return each.call(ask, *match.groups())
        raise Missing()

    def json_body(self, most):
        length = self.headers.get('Content-Length', '')
        need(re.fullmatch('[1-9][0-9]{0,8}', length) and self.headers.get_content_type() == 'application/json', 'JSON is needed')
        if int(length) > most:
            raise BadRequest('The request is too large')
        raw = self.rfile.read(int(length))
        if len(raw) != int(length):
            raise ConnectionResetError
        self.taken = True
        return parse(raw)

    def signed_in(self):
        """For the music part: whether somebody of this household asks."""
        try:
            return bool(self.server.gym.people.signed_in(self.headers.get('Authorization')))
        except Refused:
            return False

    def reply_file(self, file):
        with file:
            self.reply(200, None, {'Content-Type': 'application/octet-stream',
                                   'Content-Length': str(os.fstat(file.fileno()).st_size)})
            shutil.copyfileobj(file, self.wfile, 65536)

    def reply(self, status, raw, headers):
        """raw None: the caller sends it."""
        self.send_response(status)
        if status != 204 and raw is not None:
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(raw)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-HomeGym-Engine', VERSION)
        for name, value in headers.items():
            self.send_header(name, value)
        if self.close_connection:
            self.send_header('Connection', 'close')
        self.end_headers()
        self.wfile.write(raw or b'')

    def log_message(self, *_args):
        pass


def _open(where, source):
    if source is None:
        return not where.endswith('!')
    return 'a' in where or ('1' if source == BY_HAND else '3') in where


class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 64

    def __init__(self, port, gym):
        self.gym = gym
        super().__init__(('127.0.0.1', port), Handler)

    def handle_error(self, request, client_address):
        if not isinstance(sys.exc_info()[1], (ConnectionError, TimeoutError)):
            super().handle_error(request, client_address)

