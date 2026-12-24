"""Companion API: the household server reshaped for phones and tool clients. Python 3 stdlib only.

It runs next to the backend and talks to it only over loopback with the backend's own Host header, so the backend's
loopback-only gates stay exactly as they are. Backend sessions are opened and refreshed here and never leave this
process; no client ever sees a backend token.

Who is calling (config identity.modes):
  "loopback-dev"     every request is identity.dev_user (development only: it must be the only mode, and the server
                     refuses to listen off loopback)
  "tailscale-serve"  `tailscale serve` adds Tailscale-User-Login; the login must be in identity.users and the TCP peer
                     must be loopback (only the serve proxy can reach the port)
  "token"            Authorization: Bearer <token>; tokens are stored only as SHA-256 hashes in identity.tokens_file
                     (0600, outside the code folder), each with {name, read[], write[]} (see tokens.py)
"tailscale-serve" and "token" may be on together; a request that carries Authorization is then judged by its token
alone.

Before any of that, every request must name this companion in Host (loopback names and addresses, the listen address,
or listen.allowed_hosts; else 421) and must not come from a web page (an Origin header not in listen.allowed_origins;
else 403). That keeps DNS-rebinding and cross-site pages away from a companion that trusts loopback.

Endpoints (JSON; pounds, seconds, joules; ISO-8601 times). See README.md for shapes.
  GET    /v1/health                                  GET  /v1/status                      GET /v1/me
  GET    /v1/movements                               GET  /v1/assets/{assetId}?w=&h=      (PNG)
  GET    /v1/profiles/{p}/summary                    GET  /v1/profiles/{p}/activities?limit=&offset=
  GET    /v1/profiles/{p}/activities/{activityId}    GET  /v1/profiles/{p}/movements
  GET    /v1/profiles/{p}/movements/{movementId}     GET  /v1/profiles/{p}/readiness
  GET    /v1/profiles/{p}/preferences                GET  /v1/profiles/{p}/custom-workouts
  GET    /v1/profiles/{p}/custom-workouts/{id}       POST /v1/profiles/{p}/custom-workouts      (builder request)
  DELETE /v1/profiles/{p}/custom-workouts/{id}       (only workouts this companion created)
  GET    /v1/profiles/{p}/daily-lift?from=&to=       PUT|POST|DELETE /v1/profiles/{p}/daily-lift/{YYYY-MM-DD}
  POST   /v1/profiles/{p}/daily-lift/{YYYY-MM-DD}/validate   (dry run; changes nothing)
  GET    /v1/profiles/{p}/daily-lift/settings?date=  PUT /v1/profiles/{p}/daily-lift/settings   (dailysettings.py)
  GET    /v1/profiles/{p}/live                       reserved: 501
Daily Lift plans (and tool clients' custom workouts) may carry modes (warmUpSet, lastSet, eccentric, chains,
spotter) and a planned durationSec (dailylift.py); the builder lays the per-round modes out (builder.py);
/v1/status lists companion.dailyLiftFeatures.

  python3 companion_api.py CONFIG.json               serve
  python3 companion_api.py tokens mint|list|revoke --config CONFIG.json ...   (see tokens.py)
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import collections
import datetime
import hashlib
import http.client
import ipaddress
import json
import os
import re
import sys
import threading
import time
import urllib.parse

HERE = Path(__file__).resolve().parent
if __package__:
    from . import builder, dailylift, dailysettings, tokens, units
else:  # started on its own
    import builder, dailylift, dailysettings, tokens, units

API_VERSION = 1            # the `version` field clients check
DEVICE = 'home-gym-phones'  # how this service signs in at the trainer server
API_LEVEL = 2              # the `apiVersion` field: 2 has provenance, readiness and the Daily Lift
COMPANION_VERSION = '2.2.0'    # clients read what plans may carry from dailyLiftFeatures, not from this
ID = r'[A-Za-z0-9_-]{1,128}'
DATE = r'\d{4}-\d{2}-\d{2}'
GENERIC_PREFIX = '00000000-0000-0000-0000-0000000000'
IDENTITY_MODES = ('loopback-dev', 'tailscale-serve', 'token')
REQUESTED_BY_RE = re.compile(r'[^A-Za-z0-9 ._@-]')
PROVENANCE_TEXT_RE = re.compile(r'[A-Za-z0-9 ._:/@+-]{1,64}')
UUID_ANY = re.compile(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}')
# A Host header: a bracketed IPv6 address or a name / IPv4 address, then an optional port.
HOST_HEADER_RE = re.compile(r'(?:\[([0-9A-Fa-f:.]{2,45})\]|([A-Za-z0-9](?:[A-Za-z0-9.-]{0,252})))(?::([0-9]{1,5}))?')
ORIGIN_RE = re.compile(r'(?i)https?://(?:\[[0-9a-f:.]{2,45}\]|[a-z0-9](?:[a-z0-9.-]{0,252}))(?::[0-9]{1,5})?')
LOOPBACK_NAMES = frozenset(('localhost',))
CONTENT_LENGTH_RE = re.compile(r'[0-9]{1,7}')
MAX_BODY = 256_000
MAX_JSON_DEPTH = 32         # a plan nests 5 deep; anything far deeper is refused before it is looked at


class ApiError(Exception):
    def __init__(self, status, message, headers=None, extra=None, backend_status=None, backend_body=None):
        super().__init__(message)
        self.status, self.message = status, message
        self.headers = headers or {}
        self.extra = extra or {}
        self.backend_status = backend_status
        self.backend_body = backend_body if isinstance(backend_body, dict) else {}


# --------------------------------------------------------------------------------------------------- backend client

class Backend:
    """Loopback client for the backend. Holds one session per profile; never logs tokens."""

    def __init__(self, base, host_header, device_id, timeout=20, *, household=None):
        parsed = urllib.parse.urlsplit(base)
        if parsed.hostname not in ('127.0.0.1', '::1', 'localhost'):
            raise SystemExit('backend.base must be loopback')
        self.host, self.port = parsed.hostname, parsed.port or 80
        self.host_header, self.device_id, self.timeout = host_header, device_id, timeout
        self.household = household
        self.lock = threading.Lock()
        self.sessions = {}   # backend profile id -> {"access", "refresh", "expires"}

    def raw(self, method, path, headers=None, body=None):
        conn = http.client.HTTPConnection(self.host, self.port, timeout=self.timeout)
        try:
            conn.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            conn.putheader('Host', self.host_header)
            if self.household:
                conn.putheader('X-HomeGym-Target', self.household)
            data = None
            if body is not None:
                data = json.dumps(body, ensure_ascii=False, allow_nan=False).encode()
                conn.putheader('Content-Type', 'application/json')
                conn.putheader('Content-Length', str(len(data)))
            for key, value in (headers or {}).items():
                conn.putheader(key, value)
            conn.endheaders(data)
            response = conn.getresponse()
            return response.status, {k.lower(): v for k, v in response.getheaders()}, response.read()
        except OSError as error:
            raise ApiError(502, 'The trainer backend is not answering') from error
        finally:
            conn.close()

    def _session(self, profile_id, fresh=False):
        with self.lock:
            now = time.time()
            current = self.sessions.get(profile_id)
            if current and not fresh and current['expires'] - 120 > now:
                return current['access']
            token = None
            if current and current.get('refresh'):
                status, _, data = self.raw('POST', '/oauth/token',
                                           body={'grant_type': 'refresh_token', 'refresh_token': current['refresh']})
                if status == 200:
                    token = json.loads(data)
            if token is None:
                status, _, data = self.raw('POST', '/local/profiles/select',
                                           body={'profileId': profile_id, 'device': self.device_id})
                if status != 200:
                    raise ApiError(502, 'The trainer backend refused the profile')
                token = json.loads(data)
            self.sessions[profile_id] = {'access': token['access_token'],
                                         'refresh': token.get('refresh_token') or (current or {}).get('refresh'),
                                         'expires': now + int(token.get('expires_in') or 3600)}
            return token['access_token']

    def call(self, method, path, profile_id=None, headers=None, body=None, ok=(200,)):
        """JSON call as a profile (or anonymous). Retries once on 401 with a new session."""
        for attempt in (0, 1):
            extra = dict(headers or {})
            if profile_id is not None:
                extra['Authorization'] = 'Bearer ' + self._session(profile_id, fresh=attempt == 1)
            status, reply_headers, data = self.raw(method, path, extra, body)
            if status == 401 and profile_id is not None and attempt == 0:
                continue
            reply_headers[':status'] = str(status)
            if status not in ok:
                raise ApiError(status if status in (400, 404, 409, 501) else 502,
                               _backend_message(status, data), backend_status=status, backend_body=_json_or_none(data))
            if not data:
                return None, reply_headers
            try:
                return json.loads(data), reply_headers
            except ValueError as error:
                raise ApiError(502, 'The trainer backend sent something unreadable') from error
        raise ApiError(502, 'The trainer backend refused the session')


def _json_or_none(data):
    try:
        return json.loads(data)
    except (ValueError, TypeError):
        return None


def _backend_message(status, data):
    try:
        text = json.loads(data).get('error')
    except (ValueError, AttributeError):
        text = None
    return f'Trainer backend: {text or "HTTP %d" % status}'


# --------------------------------------------------------------------------------------------------- reshaping

def _num(value):
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def _first_begin(row):
    for group in row.get('movementSets') or []:
        for item in group.get('sets') or []:
            if item.get('beginTime'):
                return item['beginTime']
    return None


def activity_row(row):
    return {
        'id': row.get('id'), 'workoutId': row.get('workoutId'),
        'title': row.get('name') or 'Workout',
        'start': row.get('UTCTimestamp') or row.get('timestamp') or _first_begin(row),
        'end': row.get('endTime'),
        'durationSec': _num(row.get('duration')), 'volumeLb': _num(row.get('totalVolume')),
        'reps': _num(row.get('totalReps')), 'workJ': _num(row.get('totalWork')),
        'workoutType': row.get('workoutType'), 'targetArea': row.get('targetArea'),
        'hasSets': bool(row.get('movementSets')),
    }


def set_row(item):
    weight = _num(item.get('weight'))
    reps = _num(item.get('repCount'))
    volume = _num(item.get('totalVolume'))
    if volume is None and weight is not None and reps is not None:
        volume = round(weight * reps)
    return {
        'round': _num(item.get('repetition')), 'rounds': _num(item.get('repetitionTotal')),
        'reps': reps, 'repGoal': _num(item.get('repGoal')), 'weightLb': weight, 'volumeLb': volume,
        'durationSec': _num(item.get('duration')), 'oneRepMaxLb': _num(item.get('oneRepMax')),
        'warmUp': bool(item.get('warmUp')), 'dropSet': bool(item.get('dropSet')), 'burnout': bool(item.get('burnout')),
        'spotter': item.get('spotterMode') == 'SPOTTER',
        'eccentric': (_num(item.get('eccWeight')) or 0) > 0, 'chains': (_num(item.get('chainsWeight')) or 0) > 0,
        'start': item.get('beginTime'),
    }


def movement_group(group, names):
    sets = [set_row(s) for s in group.get('sets') or []]
    weights = [s['weightLb'] for s in sets if s['weightLb'] and not s['warmUp']] or [s['weightLb'] for s in sets if s['weightLb']]
    return {
        'movementId': group.get('movementId'),
        'name': group.get('movementName') or names.get(group.get('movementId')) or 'Movement',
        'block': _num(group.get('blockNumber')), 'volumeLb': _num(group.get('totalVolume')),
        'reps': _num(group.get('reps')) if group.get('reps') is not None else sum(s['reps'] or 0 for s in sets),
        'avgWeightLb': _num(group.get('avgWeight')), 'topWeightLb': max(weights) if weights else None,
        'offMachine': bool(group.get('offMachine')), 'sets': sets,
    }


def _shown_groups(body):
    """The movement groups an activity detail shows (the built-in rest movement is left out)."""
    return [g for g in body.get('movementSets') or [] if g.get('movementId')
            and not str(g.get('movementId')).startswith(GENERIC_PREFIX + '05')]


def activity_detail(body, names):
    row = activity_row(body)
    calories = [c.get('caloriesBurned') for c in body.get('calories') or [] if isinstance(c, dict)]
    row.update({
        'calories': _num(calories[0]) if calories else None,
        'movements': [movement_group(g, names) for g in _shown_groups(body)],
    })
    return row


def movement_compact(m):
    return {
        'id': m.get('id'), 'name': m.get('name'), 'shortName': m.get('shortName'),
        'muscleGroups': m.get('muscleGroups') or [], 'bodyRegion': m.get('bodyRegionDisplay'),
        'family': m.get('familyDisplay'), 'onMachine': bool(m.get('onMachine')), 'countReps': bool(m.get('countReps')),
        'twoSided': bool(m.get('isTwoSided')), 'imageAssetId': m.get('imageAssetId'),
        'accessory': (m.get('onMachineInfo') or {}).get('accessory'),
    }


def movement_stat(stat, movement):
    one = stat.get('maxOneRepMax') or {}
    power = stat.get('maxConcentricPower') or {}
    block = stat.get('maxBlockVolume') or {}
    movement = movement or {}
    return {
        'movementId': stat.get('movementId'), 'name': movement.get('name') or 'Movement',
        'muscleGroups': movement.get('muscleGroups') or [], 'bodyRegion': movement.get('bodyRegion'),
        'onMachine': movement.get('onMachine', True), 'imageAssetId': movement.get('imageAssetId'),
        'totalSets': _num(stat.get('totalSets')) or 0, 'lastPerformed': stat.get('lastPerformedDate'),
        'best1RMLb': _num(one.get('value')), 'best1RMDate': one.get('date'), 'latest1RMLb': _num(stat.get('latest1RM')),
        'bestBlockVolumeLb': _num(block.get('value')), 'bestPowerW': _num(power.get('value')),
    }


def session_row(entry, names):
    groups = [movement_group(g, names) for g in entry.get('movementSets') or []]
    sets = [s for g in groups for s in g['sets']]
    weights = [s['weightLb'] for s in sets if s['weightLb'] and not s['warmUp']] or [s['weightLb'] for s in sets if s['weightLb']]
    return {
        'date': next((s['start'] for s in sets if s['start']), None),
        'topWeightLb': max(weights) if weights else None,
        'reps': sum(s['reps'] or 0 for s in sets), 'volumeLb': sum(g['volumeLb'] or 0 for g in groups),
        'sets': sets,
    }


# --------------------------------------------------------------------------------------------------- additions (v2)

def provenance(headers):
    """The backend's X-Local-* labels of one answer, camelCased (`x-local-data-source` -> dataSource) and summarised:
    frozen (an answer that does not change), estimated (a model, not a measurement)."""
    out = {}
    for key, value in sorted((headers or {}).items()):
        key = key.lower()
        if not key.startswith('x-local-') or not isinstance(value, str):
            continue
        words = key[len('x-local-'):].split('-')
        out[words[0] + ''.join(w.title() for w in words[1:])] = UUID_ANY.sub(':id', value)[:200]
    if out:
        source = out.get('dataSource', '')
        out['frozen'] = any(k.endswith('FrozenAt') for k in out)
        out['estimated'] = 'estimate' in source
    return out


def movement_compact_v2(m):
    """The catalog entry plus the facts a coach needs."""
    out = movement_compact(m)
    info = m.get('onMachineInfo') if isinstance(m.get('onMachineInfo'), dict) else {}
    accessories = m.get('offMachineAccessories')
    out.update({
        'alternating': bool(m.get('isAlternating')), 'bilateral': bool(m.get('isBilateral')),
        'disabledModes': sorted(k[:-len('Disabled')] for k, v in info.items()
                                if isinstance(k, str) and k.endswith('Disabled') and v is True),
        'planModes': dailylift.plan_modes(m),       # the machine modes a Daily Lift plan may set
        'offMachineAccessories': [a for a in accessories if isinstance(a, str)] if isinstance(accessories, list) else [],
        'secondsPerRep': _num(m.get('secondsPerRep')), 'hideReps': bool(m.get('hideReps')),
        'skillLevel': _num(m.get('skillLevel')), 'pushPull': m.get('pushPull') if isinstance(m.get('pushPull'), str) else None,
        'inFreeLift': bool(m.get('inFreeLift')), 'hiddenInMovePicker': bool(m.get('hiddenInMovePicker')),
        'generic': bool(m.get('isGeneric')), 'publishState': m.get('publishState'),
        'bodyRegionKey': m.get('bodyRegion'), 'familyKey': m.get('family'),
    })
    out.update(dailysettings.arm_fields(m))          # armHeight, armAngle: high | middle | low | null
    return out


def heart_rate_summary(body):
    """The workout's heart rate as the backend recorded it ({avgBpm, maxBpm, minBpm, samples}), or None."""
    heart = body.get('workoutHeartRate')
    if not isinstance(heart, dict):
        return None
    values = heart.get('workoutHeartRateValues')
    out = {'avgBpm': _num(heart.get('avgHeartRate')), 'maxBpm': _num(heart.get('maxHeartRate')),
           'minBpm': _num(heart.get('minHeartRate')), 'samples': len(values) if isinstance(values, list) else None}
    if not any(v is not None for v in out.values()):
        return None
    source = heart.get('heartRateSource')
    out['source'] = source if isinstance(source, str) else None
    return out


def _stamp(value):
    try:
        parsed = datetime.datetime.fromisoformat(str(value).replace('Z', '+00:00'))
    except ValueError:
        return None
    return parsed if parsed.tzinfo else parsed.replace(tzinfo=datetime.timezone.utc)


def mask_path(path):
    """A request path for logs: no profile keys, ids, dates or query."""
    path = path.split('?', 1)[0]
    path = re.sub(r'^/v1/profiles/[^/]+', '/v1/profiles/:p', path)
    path = UUID_ANY.sub(':id', path)
    path = re.sub(DATE, ':date', path)
    path = re.sub(r'/[A-Za-z0-9_-]{16,}', '/:id', path)
    return re.sub(r'\d{5,}', ':n', path)[:120]


def _ref(value):
    return hashlib.sha256(str(value).encode('utf-8')).hexdigest()[:12] if value else None


def system_time_zone():
    """The IANA name of this machine's zone, or None."""
    env = os.environ.get('TZ', '').lstrip(':')
    if '/' in env and not env.startswith('/'):
        return env
    try:
        target = os.path.realpath('/etc/localtime')
    except OSError:
        return None
    marker = 'zoneinfo/'
    return target.split(marker, 1)[1] if marker in target else None


def zone_today(zone):
    try:
        from zoneinfo import ZoneInfo
        return datetime.datetime.now(ZoneInfo(zone)).date() if zone else datetime.date.today()
    except Exception:  # unknown zone or no tz database: the machine's own date
        return datetime.date.today()


def _requested_by(user):
    """Who asked, for the backend's X-Local-Requested-By header (its own rule: [A-Za-z0-9 ._@-]{1,64})."""
    text = REQUESTED_BY_RE.sub('', str(user.get('name') or ''))[:64].strip()
    return text or 'companion'


def host_name(value):
    """The host part of a Host header or allow-list entry, lower case, without a trailing dot or the port
    ('127.0.0.1', '::1', 'name.example'); None when it is missing or malformed."""
    if not isinstance(value, str):
        return None
    match = HOST_HEADER_RE.fullmatch(value.strip())
    if not match:
        return None
    if match.group(1) is not None:
        try:
            return str(ipaddress.IPv6Address(match.group(1)))
        except ValueError:
            return None
    name = match.group(2).lower().rstrip('.')
    return name or None


def host_allow_list(listen):
    """The host names this companion answers for: loopback names (any loopback address is accepted too), the listen
    address when it is a specific one, and listen.allowed_hosts (for example the name `tailscale serve` or a reverse
    proxy is reached under). Ports are not compared."""
    allowed = set(LOOPBACK_NAMES)
    host = str((listen or {}).get('host') or '').strip()
    if host:
        try:
            address = ipaddress.ip_address(host)
            if not address.is_unspecified:
                allowed.add(str(address))
        except ValueError:
            if host_name(host):
                allowed.add(host_name(host))
    extra = (listen or {}).get('allowed_hosts', [])
    if not isinstance(extra, list) or not all(isinstance(h, str) and host_name(h) for h in extra):
        raise SystemExit('listen.allowed_hosts must be a list of host names (no scheme, no path), for example '
                         '["trainer.example.org"]')
    allowed.update(host_name(h) for h in extra)
    return frozenset(allowed)


def origin_allow_list(listen):
    """Browser origins allowed to call (listen.allowed_origins, exact "scheme://host[:port]"; default none)."""
    extra = (listen or {}).get('allowed_origins', [])
    if not isinstance(extra, list) or not all(isinstance(o, str) and ORIGIN_RE.fullmatch(o.strip().rstrip('/'))
                                              for o in extra):
        raise SystemExit('listen.allowed_origins must be a list of origins such as "https://app.example.org"')
    return frozenset(o.strip().rstrip('/').lower() for o in extra)


def nests_deeper_than(value, limit):
    """True when the JSON value nests objects/arrays more than `limit` levels deep (checked without recursion)."""
    stack = [(value, 1)] if isinstance(value, (dict, list)) else []
    while stack:
        item, depth = stack.pop()
        if depth > limit:
            return True
        children = item.values() if isinstance(item, dict) else item
        stack.extend((child, depth + 1) for child in children if isinstance(child, (dict, list)))
    return False


# --------------------------------------------------------------------------------------------------- the service

class Companion:
    def __init__(self, config, code_dir=HERE, *, household=None):
        self.config = config
        self.backend = Backend(config['backend']['base'], config['backend']['host_header'], DEVICE,
                               household=config['backend'].get('household'))
        self.household = household
        self._profiles = config['profiles']          # static map for standalone deployments
        self.identity = config['identity']
        self.modes = identity_modes(self.identity)
        listen = config.get('listen') or {}
        self.allowed_hosts = host_allow_list(listen)
        self.allowed_origins = origin_allow_list(listen)
        self.tokens = None
        if 'token' in self.modes and household is None:
            path = self.identity.get('tokens_file')
            if not path:
                raise SystemExit('identity mode "token" needs identity.tokens_file')
            try:
                self.tokens = tokens.TokenStore(path, code_dir)
                self.tokens.entries()               # refuse to start on an unsafe file
            except tokens.TokenFileError as error:
                raise SystemExit('token file: %s' % error)
        self.state = Path(config['state_dir'])
        self.state.mkdir(parents=True, exist_ok=True)
        self.made_path = self.state / 'made-here.json'
        self.lock = threading.Lock()
        self._catalog = None
        self._catalog_at = 0
        self._catalog_headers = {}
        self._goals = None
        self._goals_at = 0
        self._natives = {}
        self._recorded = collections.OrderedDict()   # (native, activity id) -> {setActivityId: (volume, reps, side)}
        self._windows = {}                           # profile id -> [(start, end, activity id)] of home rows
        lift = dict(config.get('daily_lift') or {})
        self.daily_lift_on = lift.get('enabled', True) is not False
        self.plan_rules = dailylift.policy(lift.get('policy'))
        self.chip_label = lift.get('chip_label', 'Daily Lift')
        self.date_window = (int(lift.get('days_back', 1)), int(lift.get('days_ahead', 14)))
        self.ledger = dailylift.Ledger(self.state / 'daily-lift-ledger.json')
        self.budget = dailylift.WriteBudget(self.state / 'write-budget.json',
                                            int(lift.get('writes_per_profile_per_day', 5)))
        self._write_locks = {}                       # profile key -> lock: one Daily Lift write per profile at a time
        # Daily Lift settings (dailysettings.py), per profile, with their own small daily write cap.
        self.settings_store = dailysettings.SettingsStore(self.state / 'daily-lift-settings.json')
        self.settings_budget = dailylift.WriteBudget(self.state / 'settings-budget.json',
                                                     _whole(lift.get('settings_writes_per_profile_per_day', 20), 1,
                                                            1000, 'daily_lift.settings_writes_per_profile_per_day'))
        self.default_minutes = _minutes_pair(lift.get('default_minutes', list(dailysettings.DEFAULT_MINUTES)))
        default_setup = lift.get('default_block_setup', 'same')
        if default_setup not in dailysettings.BLOCK_SETUP_VALUES:
            raise SystemExit('daily_lift.default_block_setup must be one of %s'
                             % ', '.join(dailysettings.BLOCK_SETUP_VALUES))
        self.settings_base = dailysettings.defaults(default_setup)
        self._settings_locks = {}
        self.calendar_zone = (config.get('calendar') or {}).get('time_zone')
        self.readiness_window = (config.get('readiness') or {}).get('window_hours', 96)
        # The personal Custom group of /v6/api/explore/custom-workouts: config custom_workouts_group_id when set,
        # else found at runtime (the group whose workouts the profile owns) and remembered per profile.
        self.custom_group_id = config.get('custom_workouts_group_id')
        self._custom_groups = {}

    # ---- who may call
    @property
    def profiles(self):
        if self.household is not None:
            return {key: p['id'] for key, p in self.household.people().items()}
        return self._profiles

    def host_allowed(self, name):
        if name in self.allowed_hosts:
            return True
        try:
            return ipaddress.ip_address(name).is_loopback
        except ValueError:
            return False

    def check_caller(self, handler):
        """Refuses a request that names another host (a DNS-rebinding page reaches a loopback port under its own
        name: 421) or that a web page sent (an Origin header not in listen.allowed_origins: 403). Runs before the
        identity check, so no identity mode answers such a request."""
        hosts = handler.headers.get_all('Host') or []
        if len(hosts) != 1:
            raise ApiError(400, 'Send exactly one Host header')
        name = host_name(hosts[0])
        if name is None or not self.host_allowed(name):
            raise ApiError(421, 'This companion does not answer for that host name (see listen.allowed_hosts)')
        origins = handler.headers.get_all('Origin') or []
        if origins and (len(origins) > 1 or origins[0].strip().rstrip('/').lower() not in self.allowed_origins):
            raise ApiError(403, 'Requests from web pages are refused (see listen.allowed_origins)')
        if len(handler.headers.get_all('Authorization') or []) > 1:
            raise ApiError(400, 'Send only one authorization header')

    # ---- identity
    def user(self, handler):
        auth = handler.headers.get('Authorization')
        if auth is not None and 'token' in self.modes:
            scheme, _, value = auth.strip().partition(' ')
            challenge = {'WWW-Authenticate': 'Bearer'}
            if scheme.lower() != 'bearer' or not value.strip():
                raise ApiError(401, 'Send Authorization: Bearer <token>', challenge)
            if self.household is not None:
                user = self.household.identify(token=value.strip())
                if user is None:
                    raise ApiError(401, 'Unknown or revoked token', challenge)
                return user
            try:
                entry = self.tokens.verify(value.strip())
            except tokens.TokenFileError as error:
                sys.stderr.write('%s token file unusable: %s\n' % (time.strftime('%H:%M:%S'), error))
                raise ApiError(500, 'Token check unavailable') from error
            if entry is None:
                raise ApiError(401, 'Unknown or revoked token', challenge)
            return {'name': entry['name'], 'profile': None, 'read': entry['read'], 'write': entry['write'],
                    'login': 'token:' + entry['id'], 'via': 'token'}
        if 'loopback-dev' in self.modes:
            name = self.identity['dev_user']
            return dict(self.identity['users'][name], login=name, via='loopback-dev')
        if 'tailscale-serve' in self.modes:
            peer = ipaddress.ip_address(handler.client_address[0])
            if not peer.is_loopback:
                raise ApiError(403, 'Use the tailnet address')
            login = handler.headers.get('Tailscale-User-Login')
            if self.household is not None:
                if len(handler.headers.get_all('Tailscale-User-Login') or []) != 1:
                    raise ApiError(401, 'A network login or bearer token is required')
                proxy = handler.server.tailnet
                if proxy is None or proxy.poll() is not None:
                    raise ApiError(403, 'Tailscale Serve is unavailable')
                user = self.household.identify(login=login)
                if not user:
                    raise ApiError(403, 'This network login has no access')
                return user
            entry = self.identity.get('users', {}).get(login or '')
            if entry is None:
                raise ApiError(403, 'This tailnet user is not in the household list')
            return dict(entry, login=login, via='tailscale-serve')
        if 'token' in self.modes:
            raise ApiError(401, 'A bearer token is required', {'WWW-Authenticate': 'Bearer'})
        raise ApiError(500, 'identity mode not configured')

    def profile(self, user, key, write=False):
        profiles = self.profiles
        if key not in profiles:
            raise ApiError(404, 'No such profile')
        if key not in user.get('read', profiles):
            raise ApiError(403, 'You cannot see this profile')
        if write and key not in user.get('write', []):
            raise ApiError(403, 'You cannot change this profile')
        return profiles[key]

    def readable(self, user):
        profiles = self.profiles
        return [k for k in profiles if k in user.get('read', profiles)]

    def native_id(self, profile_id):
        if profile_id not in self._natives:
            data, _ = self.backend.call('GET', '/local/profiles')
            colours, _ = self.backend.call('GET', '/local/profiles/colors')
            for p in data.get('profiles') or []:
                native = p.get('nativeUserId')
                if native is None:
                    # Older shape: the colours map is keyed by native id with display names.
                    matches = [k for k, v in (colours.get('names') or {}).items() if v == p.get('displayName')]
                    native = matches[0] if len(matches) == 1 else None
                self._natives[p['id']] = native
        native = self._natives.get(profile_id)
        if not native:
            raise ApiError(502, 'The trainer backend does not know this profile')
        return native

    # ---- catalogs (read at runtime, cached 6 h)
    def catalog(self):
        with self.lock:
            if self._catalog is None or time.time() - self._catalog_at > 6 * 3600:
                any_profile = next(iter(self.profiles.values()))
                data, headers = self.backend.call('GET', '/v6/api/movements', any_profile)
                self._catalog = {m['id']: m for m in data if isinstance(m, dict) and m.get('id')}
                self._catalog_headers = headers
                self._catalog_at = time.time()
            return self._catalog

    def names(self):
        return {k: v.get('name') for k, v in self.catalog().items()}

    def goal_names(self):
        """{goal id: name} from the backend's goal catalogs (primary goals and training goals)."""
        with self.lock:
            if self._goals is None or time.time() - self._goals_at > 6 * 3600:
                any_profile = next(iter(self.profiles.values()))
                names = {}
                for path, key in (('/v6/api/goals', None), ('/v6/api/training-effect-goals', 'goals')):
                    try:
                        data, _ = self.backend.call('GET', path, any_profile)
                    except ApiError:
                        continue
                    rows = data.get(key) if key and isinstance(data, dict) else data
                    for row in rows if isinstance(rows, list) else []:
                        if isinstance(row, dict) and isinstance(row.get('id'), str) and isinstance(row.get('name'), str):
                            names[row['id']] = row['name']
                self._goals, self._goals_at = names, time.time()
            return self._goals

    # ---- made-here ledger (workouts this companion created; only these can be deleted from the phone)
    def made(self):
        try:
            return json.loads(self.made_path.read_text())
        except (OSError, ValueError):
            return {}

    def remember(self, workout_id, entry):
        with self.lock:
            made = self.made()
            if entry is None:
                made.pop(workout_id, None)
            else:
                made[workout_id] = entry
            tmp = self.made_path.with_suffix('.tmp')
            tmp.write_text(json.dumps(made, indent=1, sort_keys=True))
            tmp.replace(self.made_path)

    def audit(self, **entry):
        """One line per write in state/writes.jsonl: who (identity name and how it signed in), which profile, what,
        the outcome. Never a token, header, title, plan or free text; workout ids only as a short hash (workoutRef)."""
        entry = {k: v for k, v in entry.items() if v is not None}
        with self.lock, open(self.state / 'writes.jsonl', 'a') as f:
            f.write(json.dumps(dict(entry, at=time.strftime('%Y-%m-%dT%H:%M:%S%z')), sort_keys=True) + '\n')

    # ---- calendar ("today" for the Daily Lift)
    def calendar(self, hint=None):
        """{date, timeZone, source}: the backend's own calendar when it says, else config, else this machine."""
        if isinstance(hint, dict) and isinstance(hint.get('today'), str) and re.fullmatch(DATE, hint['today']):
            return {'date': hint['today'], 'timeZone': hint.get('timeZone'), 'source': 'backend'}
        zone = self.calendar_zone or system_time_zone()
        return {'date': zone_today(zone).isoformat(), 'timeZone': zone,
                'source': 'config' if self.calendar_zone else 'system'}

    # ---- routes
    def route(self, handler, method, path, query, body):
        if self.household is not None and method == 'POST' and path == '/v1/bike/pair':
            return 201, self.household.bikes.pair(body)
        user = self.user(handler)
        if self.household is not None:
            allowed = self.readable(user)
            if not allowed:
                raise ApiError(403, 'No active profiles for this login')
            if user['kind'] == 'bike':
                if method == 'GET' and path == '/v1/bike':
                    return 200, self.household.bikes.directory(allowed)
                if method == 'PUT' and path == '/v1/bike/rides':
                    return 200, self.household.bikes.upload(user['login'], allowed, body)
                raise ApiError(403, 'Bike access is limited to ride sync')
            if path.startswith('/v1/bike'):
                raise ApiError(403, 'Pair a bike to use this route')
            if path == '/v1/rides' and method == 'GET':
                return 200, self.household.bikes.feed(allowed, query)
        if method == 'GET' and path == '/v1/health':
            status, _, _ = self.backend.raw('GET', '/generate_204')
            return 200, {'ok': True, 'version': API_VERSION, 'backend': status in (200, 204), 'apiVersion': API_LEVEL}
        if method == 'GET' and path == '/v1/status':
            return 200, self.status(user)
        if method == 'GET' and path == '/v1/me':
            return 200, self.me(user)
        if method == 'GET' and path == '/v1/movements':
            catalog = self.catalog()
            return 200, {'items': sorted((movement_compact_v2(m) for m in catalog.values()), key=lambda m: m['name'] or ''),
                         'provenance': provenance(self._catalog_headers)}
        m = re.fullmatch(r'/v1/assets/(%s)' % ID, path)
        if method == 'GET' and m:
            return self.asset(m.group(1), query)
        m = re.fullmatch(r'/v1/profiles/(%s)(/.*)?' % ID, path)
        if not m:
            raise ApiError(404, 'Unknown path')
        key, rest = m.group(1), m.group(2) or ''
        dry_run = method == 'POST' and re.fullmatch(r'/daily-lift/(%s)/validate' % DATE, rest)
        write = method in ('POST', 'PUT', 'DELETE') and not dry_run
        profile_id = self.profile(user, key, write)
        native = self.native_id(profile_id)
        if method == 'GET' and rest == '/summary':
            return 200, self.summary(profile_id, native)
        if method == 'GET' and rest == '/activities':
            return 200, self.activities(profile_id, native, query)
        mm = re.fullmatch(r'/activities/(%s)' % ID, rest)
        if method == 'GET' and mm:
            return 200, self.activity(profile_id, native, mm.group(1))
        if method == 'GET' and rest == '/movements':
            return 200, self.movement_stats(profile_id, native)
        mm = re.fullmatch(r'/movements/(%s)' % ID, rest)
        if method == 'GET' and mm:
            return 200, self.movement_detail(profile_id, native, mm.group(1), query)
        if method == 'GET' and rest == '/readiness':
            return 200, self.readiness(profile_id, native)
        if method == 'GET' and rest == '/preferences':
            return 200, self.preferences(profile_id, native)
        if rest == '/custom-workouts' and method == 'GET':
            return 200, self.custom_list(profile_id, native)
        if rest == '/custom-workouts' and method == 'POST':
            return 201, self.custom_create(user, key, profile_id, native, body)
        mm = re.fullmatch(r'/custom-workouts/(%s)' % ID, rest)
        if mm and method == 'GET':
            return 200, self.custom_detail(profile_id, mm.group(1))
        if mm and method == 'DELETE':
            return self.custom_delete(user, key, profile_id, mm.group(1))
        if rest == '/daily-lift' and method == 'GET':
            return 200, self.daily_lift_list(profile_id, native, query)
        if rest == '/daily-lift/settings' and method in ('GET', 'PUT'):
            result = (self.daily_lift_settings(key, profile_id, native, query) if method == 'GET'
                      else self.daily_lift_settings_put(user, key, profile_id, native, query, body))
            return 200, dict(result, profile=key)
        mm = re.fullmatch(r'/daily-lift/(%s)(/validate)?' % DATE, rest)
        if mm and mm.group(2) and method == 'POST':
            return 200, self.daily_lift_validate(key, profile_id, native, mm.group(1), body)
        if mm and not mm.group(2) and method in ('PUT', 'POST', 'DELETE'):
            return self.daily_lift_write(method, user, key, profile_id, native, mm.group(1), body,
                                         only_if_empty=_if_none_match(handler, method))
        if rest == '/live' and method == 'GET':
            raise ApiError(501, 'Live workout data is not available yet')
        raise ApiError(404, 'Unknown path')

    def me(self, user):
        if self.household is not None:
            rows = [{'key': key, 'name': row['displayName'], 'nativeUserId': row['nativeUserId'],
                     'color': row['color'], 'canWrite': key in user['write'],
                     **{field: row[field] for field in ('bikeSlot', 'tonalSlot') if field in row}}
                    for key, row in self.household.assigned().items() if key in user['read']]
            identity = {field: user[field] for field in ('name', 'profile', 'via')}
            return {'user': identity, 'profiles': rows, 'version': API_VERSION, 'apiVersion': API_LEVEL, 'rideFeed': True}
        data, _ = self.backend.call('GET', '/local/profiles')
        colours, _ = self.backend.call('GET', '/local/profiles/colors')
        names = {p['id']: p.get('displayName') for p in data.get('profiles') or []}
        out = []
        for key, profile_id in self.profiles.items():
            if key not in user.get('read', list(self.profiles)):
                continue
            native = self.native_id(profile_id)
            out.append({'key': key, 'name': names.get(profile_id) or key.title(), 'nativeUserId': native,
                        'color': (colours.get('colors') or {}).get(native), 'canWrite': key in user.get('write', [])})
        return {'user': {'name': user.get('name'), 'profile': user.get('profile'), 'via': user.get('via')},
                'profiles': out, 'version': API_VERSION, 'apiVersion': API_LEVEL}

    def daily_lift_features(self):
        """The plan features this companion accepts: "modes" (warmUpSet, lastSet, eccentric, chains, spotter; policy
        modes) and "durationSec" (a planned length)."""
        return (['modes'] if self.plan_rules.get('modes') else []) + ['durationSec']

    def status(self, user):
        started = time.monotonic()
        engine = None
        try:
            health, headers, _ = self.backend.raw('GET', '/generate_204')
            engine = headers.get('x-homegym-engine')
        except ApiError:
            health = None
        reachable = health in (200, 204)
        profiles, hint, supported = [], None, None
        for key, profile_id in self.profiles.items():
            if key not in user.get('read', [key]):
                continue
            entry = {'key': key, 'openWorkout': None, 'openWorkoutSource': 'unavailable', 'dailyLift': None}
            day = None
            if reachable and self.daily_lift_on:
                try:
                    native = self.native_id(profile_id)
                    answer = self._daily_lift_backend_list(profile_id, native, None, None)
                    supported = True
                    hint = hint or answer
                    flag = _open_flag(answer)
                    if flag is not None:
                        entry.update(openWorkout=flag, openWorkoutSource='backend')
                    day = self.calendar(answer)['date']
                    assigned = [i for i in _assignments(answer) if i['date'] == day]
                    entry['dailyLift'] = {'date': day, 'assigned': bool(assigned),
                                          'workoutId': assigned[0]['workoutId'] if assigned else None}
                except ApiError as error:
                    if error.backend_status == 501:
                        supported = False
            day = day or self.calendar()['date']
            used = self.budget.used(key, day)
            entry['writeBudget'] = {'date': day, 'limit': self.budget.limit, 'used': used,
                                    'remaining': max(0, self.budget.limit - used)}
            profiles.append(entry)
        return {'ok': reachable, 'apiVersion': API_LEVEL,
                'companion': {'version': COMPANION_VERSION, 'identityModes': list(self.modes),
                              'you': {'name': user.get('name'), 'via': user.get('via')},
                              # What Daily Lift plans may carry here (modes only while policy modes is on).
                              'dailyLiftFeatures': self.daily_lift_features()},
                'backend': {'reachable': reachable, 'status': health, 'dailyLiftRoutes': supported,
                            **({'engine': engine} if engine and reachable else {})},
                'calendar': self.calendar(hint), 'profiles': profiles,
                'tookMs': round((time.monotonic() - started) * 1000, 1)}

    def asset(self, asset_id, query):
        w = query.get('w', ['400'])[0]
        h = query.get('h', [w])[0]
        if not (w.isdigit() and h.isdigit() and 16 <= int(w) <= 1600 and 16 <= int(h) <= 1600):
            raise ApiError(400, 'w and h must be 16..1600')
        status, headers, data = self.backend.raw('GET', f'/v6/api/assets/{asset_id}?width={w}&height={h}')
        if status != 200:
            raise ApiError(404 if status == 404 else 502, 'No such image')
        return 200, (headers.get('content-type', 'image/png'), data)

    def summary(self, profile_id, native):
        dashboard, _ = self.backend.call('GET', f'/local/home/dashboard/{native}', profile_id)
        stats, stats_headers = self.backend.call('GET', f'/v6/api/users/{native}/statistics', profile_id)
        streak_headers = {}
        try:
            streak, streak_headers = self.backend.call('GET', f'/v6/users/{native}/streaks/current', profile_id)
        except ApiError:
            streak = {}
        volume, workouts = stats.get('volume') or {}, stats.get('workouts') or {}
        return {
            'dashboard': {k: dashboard.get(k) for k in ('weeks', 'days', 'trend', 'lifts', 'bests', 'mix', 'recent', 'summary')},
            'streak': {'currentWeeks': _num((streak or {}).get('currentStreak')), 'maxWeeks': _num((streak or {}).get('maxStreak'))},
            'totals': {'volumeLb': _num(volume.get('total')), 'workouts': _num(workouts.get('total')),
                       'durationSec': _num(workouts.get('totalDuration')),
                       'avgWorkoutsPerWeek': _num(workouts.get('avgWorkoutsPerWeek')),
                       'movements': _num((stats.get('movements') or {}).get('total'))},
            'provenance': {'totals': provenance(stats_headers), 'streak': provenance(streak_headers)},
        }

    def activities(self, profile_id, native, query):
        limit = _bounded(query, 'limit', 30, 1, 100)
        offset = _bounded(query, 'offset', 0, 0, 100000)
        data, headers = self.backend.call('GET', f'/v6/api/formatted/users/{native}/workout-summaries', profile_id,
                                          headers={'Pg-Limit': str(limit), 'Pg-Offset': str(offset)})
        total = headers.get('pg-total')
        items = []
        for r in data or []:
            if isinstance(r, dict):
                items.append(dict(activity_row(r), source=units.HOME))
        return {'total': int(total) if total and total.isdigit() else None, 'offset': offset, 'limit': limit,
                'items': items, 'provenance': provenance(headers)}

    # ---- the raw recording of activities (per-set volume and per-side reps), cached by activity
    def recorded(self, profile_id, native, activity_id):
        key = (native, activity_id)
        with self.lock:
            if key in self._recorded:
                self._recorded.move_to_end(key)
                return self._recorded[key]
        try:
            data, _ = self.backend.call('GET', f'/v6/users/{native}/workout-activities/{activity_id}', profile_id)
        except ApiError:
            return None
        value = units.recorded_sets(data)
        with self.lock:
            self._recorded[key] = value
            while len(self._recorded) > 512:
                self._recorded.popitem(last=False)
        return value

    def home_activity_at(self, profile_id, native, moment):
        """The activity whose [start, end] contains `moment` (a set's begin time), from the history list."""
        def find(windows):
            return next((ident for start, end, ident in windows
                         if start and end and start - datetime.timedelta(seconds=1) <= moment <= end + datetime.timedelta(seconds=1)), None)
        with self.lock:
            cached = list(self._windows.get(profile_id) or [])
        found = find(cached)
        if found:
            return found
        windows, offset = [], 0
        while True:
            data, headers = self.backend.call('GET', f'/v6/api/formatted/users/{native}/workout-summaries', profile_id,
                                              headers={'Pg-Limit': '50', 'Pg-Offset': str(offset)})
            rows = [r for r in data or [] if isinstance(r, dict)]
            windows += [(_stamp(r.get('UTCTimestamp')), _stamp(r.get('endTime')), r.get('id')) for r in rows]
            total = headers.get('pg-total')
            offset += 50
            oldest = _stamp(rows[-1].get('UTCTimestamp')) if rows else None
            if not rows or (oldest and oldest < moment) or not (total and total.isdigit() and offset < int(total)):
                break
        with self.lock:
            self._windows[profile_id] = windows
        return find(windows)

    def activity(self, profile_id, native, activity_id):
        data, headers = self.backend.call('GET', f'/v6/api/formatted/users/{native}/workout-summaries/{activity_id}',
                                          profile_id)
        row = activity_detail(data, self.names())
        recorded = self.recorded(profile_id, native, activity_id)
        catalog = self.catalog()
        for group, shown in zip(_shown_groups(data), row['movements']):
            self._add_units(group, shown, catalog.get(group.get('movementId')), recorded)
        row.update(source=units.HOME, heartRateSummary=heart_rate_summary(data), provenance=provenance(headers))
        return row

    @staticmethod
    def _add_units(group, shown, movement, recorded):
        set_units = [units.set_units(item, movement, units.recorded_for(item, recorded))
                     for item in group.get('sets') or []]
        for out, value in zip(shown['sets'], set_units):
            out['units'] = value
        shown['units'] = units.group_units(group, movement, set_units)

    def movement_stats(self, profile_id, native):
        data, headers = self.backend.call('GET', f'/v6/api/users/{native}/statistics/movements', profile_id)
        catalog = self.catalog()
        items = []
        for s in data or []:
            if not isinstance(s, dict) or str(s.get('movementId', '')).startswith(GENERIC_PREFIX):
                continue
            raw = catalog.get(s.get('movementId'))
            item = movement_stat(s, movement_compact(raw) if raw is not None else None)
            item.update(accessory=units.accessory(raw), twoSided=bool((raw or {}).get('isTwoSided')),
                        alternating=bool((raw or {}).get('isAlternating')), countReps=bool((raw or {}).get('countReps')))
            item.update(dailysettings.arm_fields(raw))
            items.append(item)
        items.sort(key=lambda s: (-(s['totalSets'] or 0), s['name']))
        return {'items': items, 'provenance': provenance(headers)}

    def movement_detail(self, profile_id, native, movement_id, query):
        limit = _bounded(query, 'limit', 30, 1, 100)
        stat, stat_headers = self.backend.call('GET', f'/v6/api/users/{native}/statistics/movements/{movement_id}', profile_id)
        sessions, headers = self.backend.call('GET', f'/v6/api/users/{native}/movements/{movement_id}/summaries', profile_id,
                                              headers={'Pg-Limit': str(limit), 'Pg-Offset': '0'})
        catalog = self.catalog()
        raw = catalog.get(movement_id)
        movement = movement_compact(raw) if raw is not None else None
        names = self.names()
        entries = [e for e in sessions or [] if isinstance(e, dict)]
        out = {'stat': movement_stat(stat or {'movementId': movement_id}, movement),
               'movement': movement_compact_v2(raw) if raw is not None else None,
               'sessions': [session_row(e, names) for e in entries],
               'provenance': {'stat': provenance(stat_headers), 'sessions': provenance(headers)}}
        for entry, session in zip(entries, out['sessions']):
            recorded = None
            if session['date']:
                moment = _stamp(session['date'])
                activity_id = self.home_activity_at(profile_id, native, moment) if moment else None
                recorded = self.recorded(profile_id, native, activity_id) if activity_id else None
            flat = []
            for group in entry.get('movementSets') or []:
                group_movement = catalog.get(group.get('movementId'))
                flat += [units.set_units(item, group_movement, units.recorded_for(item, recorded))
                         for item in group.get('sets') or []]
            for item_out, value in zip(session['sets'], flat):
                item_out['units'] = value
            working = [u for s, u in zip(session['sets'], flat) if not s['warmUp']]

            def top(key, rows=working, everything=flat):
                values = [u[key] for u in rows if u[key]] or [u[key] for u in everything if u[key]]
                return max(values) if values else None
            session.update(source=units.HOME, units={
                'weightBasis': units.weight_basis(raw), 'topPerMotorLb': top('perMotorLb'),
                'topDisplayedLb': top('displayedLb'),
                'volumeLb': round(sum(_num(g.get('totalVolume')) or 0 for g in entry.get('movementSets') or []), 2)})
        return out

    def readiness(self, profile_id, native):
        data, headers = self.backend.call('GET', f'/v6/users/{native}/muscle-readiness/current', profile_id)
        prov = provenance(headers)
        source = prov.get('dataSource', '')
        basis = ('estimated' if 'estimate' in source else 'frozen' if prov.get('frozen')
                 else 'default' if 'default' in source else 'unknown')
        count = prov.get('readinessWorkouts')
        window = None
        if basis == 'estimated':
            hours = prov.get('readinessWindowHours')
            window = ({'hours': float(hours), 'source': 'backend'} if hours and hours.replace('.', '', 1).isdigit()
                      else {'hours': self.readiness_window, 'source': 'companion-config'})
        return {'muscles': [{'muscle': k, 'readiness': v} for k, v in (data or {}).items()
                            if isinstance(k, str) and _num(v) is not None],
                'scale': '0-100, 100 = fully recovered', 'basis': basis,
                'workoutsInWindow': int(count) if count and count.isdigit() else None,
                'window': window, 'frozenAt': prov.get('statsFrozenAt'), 'provenance': prov}

    def preferences(self, profile_id, native):
        """Only training preferences (whitelist): level, goals, workouts per week, workout length. Nothing personal."""
        data, headers = self.backend.call('GET', f'/v6/api/users/{native}', profile_id)
        data = data if isinstance(data, dict) else {}
        names = self.goal_names()
        primary = data.get('goalId') if isinstance(data.get('goalId'), str) else None
        goals = []
        for row in data.get('goals') or []:
            if isinstance(row, dict) and isinstance(row.get('goalID'), str):
                goals.append({'goalId': row['goalID'], 'name': names.get(row['goalID']), 'tier': _num(row.get('tier'))})
        goals.sort(key=lambda g: (g['tier'] is None, g['tier'] or 0))
        return {'level': data.get('level') if isinstance(data.get('level'), str) else None,
                'primaryGoal': {'goalId': primary, 'name': names.get(primary)} if primary else None,
                'goals': goals, 'workoutsPerWeek': _num(data.get('workoutsPerWeek')),
                'durationMinSec': _num(data.get('workoutDurationMin')),
                'durationMaxSec': _num(data.get('workoutDurationMax')),
                'provenance': provenance(headers)}

    def _custom_group(self, profile_id, native):
        data, _ = self.backend.call('GET', '/v6/api/explore/custom-workouts', profile_id)
        groups = [g for g in data or [] if isinstance(g, dict)]
        wanted = self.custom_group_id or self._custom_groups.get(profile_id)
        for group in groups:
            if wanted and group.get('id') == wanted:
                return group.get('tiles') or []
        if self.custom_group_id:
            return []
        for group in groups:                       # the group whose first Custom workout this profile owns
            tile = next((t for t in group.get('tiles') or [] if isinstance(t, dict)
                         and t.get('type') == 'CUSTOM_WORKOUT' and isinstance(t.get('workoutId'), str)), None)
            if tile is None or not re.fullmatch(ID, tile['workoutId']):
                continue
            try:
                body, _ = self.backend.call('GET', '/v6/api/workouts/' + tile['workoutId'], profile_id)
            except ApiError:
                continue
            if isinstance(body, dict) and body.get('type') == 'Custom' and body.get('userId') == native:
                self._custom_groups[profile_id] = group.get('id')
                return group.get('tiles') or []
        return []

    def custom_list(self, profile_id, native):
        made = self.made()
        items = []
        for tile in self._custom_group(profile_id, native):
            if tile.get('type') != 'CUSTOM_WORKOUT':
                continue
            wid = tile.get('workoutId')
            items.append({'workoutId': wid, 'title': tile.get('title'), 'durationSec': _num(tile.get('duration')),
                          'targetArea': tile.get('targetArea'), 'completed': bool(tile.get('completed')),
                          'lastCompletedAt': tile.get('lastCompletedAt'), 'assetId': tile.get('assetId'),
                          'madeHere': wid in made and made[wid].get('profile') == profile_id})
        return {'items': items}

    def custom_detail(self, profile_id, workout_id):
        data, headers = self.backend.call('GET', f'/v6/api/workouts/{workout_id}', profile_id)
        if data.get('type') not in ('Custom', 'DailyLift'):
            raise ApiError(404, 'Not a custom workout')
        return {'workoutId': data.get('id'), 'title': data.get('title'), 'description': data.get('description'),
                'durationSec': _num(data.get('duration')), 'targetArea': data.get('targetArea'),
                'blocks': builder.blocks_from_workout(data, self.names()),
                'madeHere': workout_id in self.made(), 'provenance': provenance(headers)}

    def custom_create(self, user, key, profile_id, native, body):
        day = planned = None
        if user.get('via') == 'token' and user.get('kind') != 'phone':
            # Tool clients never set a load, and modes only as plans may: their custom workouts follow the plan
            # rules too, a planned durationSec included.
            body, planned = self._token_custom_request(body, profile_id, native)
        try:
            workout = builder.expand(body, self.catalog(), native)
        except builder.BuilderError as error:
            raise ApiError(400, str(error)) from error
        if planned is not None:
            workout['duration'] = planned
        if user.get('via') == 'token' and user.get('kind') != 'phone':
            day = self._budget_day(profile_id, native)
            self._take_budget(user, key, day)
        try:
            # The backend's custom-workout create route reads X-HomeGym-Requested-By (its Daily Lift routes read
            # X-Local-Requested-By; see daily_lift_write).
            saved, _ = self.backend.call('POST', f'/local/companion/users/{native}/custom-workouts', profile_id,
                                         headers={'Request-Tag': native,
                                                  'X-HomeGym-Requested-By': _requested_by(user)},
                                         body=workout, ok=(200, 201))
        except ApiError as error:
            if day:
                self._refund_budget(key, day, error)
            raise
        self.remember(saved['id'], {'profile': profile_id, 'by': user.get('name'), 'title': saved['title'],
                                    'createdAt': saved.get('createdAt')})
        self.audit(action='create', by=user.get('name'), via=user.get('via'), profile=key,
                   workoutRef=_ref(saved['id']), sets=len(saved.get('sets') or []))
        return {'workoutId': saved['id'], 'title': saved['title'], 'durationSec': saved.get('duration'),
                'sets': len(saved.get('sets') or [])}

    def _token_custom_request(self, body, profile_id, native):
        """(builder request, planned duration or None) of a tool client's custom workout (the plan rules)."""
        try:
            clean, _ = dailylift.validate_plan(body, self.catalog(), self._familiar(profile_id, native), self.plan_rules)
        except dailylift.PlanError as error:
            raise ApiError(400, 'The workout is not allowed: ' + error.errors[0], extra={'errors': error.errors}) from error
        planned = builder.to_minute(clean['durationSec']) if 'durationSec' in clean else None
        return dailylift.builder_request(clean), planned

    def custom_delete(self, user, key, profile_id, workout_id):
        entry = self.made().get(workout_id)
        if not entry or entry.get('profile') != profile_id:
            raise ApiError(403, 'Only workouts made in HOMEGYM can be deleted here')
        day = None
        if user.get('via') == 'token' and user.get('kind') != 'phone':
            day = self._budget_day(profile_id, self.native_id(profile_id))
            self._take_budget(user, key, day)
        try:
            self.backend.call('DELETE', f'/v6/user-workouts/{workout_id}', profile_id, ok=(200, 204))
        except ApiError as error:
            if day:
                self._refund_budget(key, day, error)
            raise
        self.remember(workout_id, None)
        self.audit(action='delete', by=user.get('name'), via=user.get('via'), profile=key, workoutRef=_ref(workout_id))
        return 204, None

    # ---- Daily Lift (the backend's slot: /local/companion/users/{native}/daily-lift[/{date}])
    def _familiar(self, profile_id, native):
        if not self.plan_rules['familiar_movements_only']:
            return None
        data, _ = self.backend.call('GET', f'/v6/api/users/{native}/statistics/movements', profile_id)
        return dailylift.familiar_movements(data)

    def _check_date(self, date, today):
        try:
            day = dailylift.parse_date(date)
            base = dailylift.parse_date(today)
        except ValueError as error:
            raise ApiError(400, str(error)) from error
        back, ahead = self.date_window
        if not base - datetime.timedelta(days=back) <= day <= base + datetime.timedelta(days=ahead):
            raise ApiError(400, 'The date must be from %s to %s' % (
                (base - datetime.timedelta(days=back)).isoformat(), (base + datetime.timedelta(days=ahead)).isoformat()))

    def _budget_day(self, profile_id, native):
        """The calendar day write budgets count in: the backend's own date when it says, else config or this
        machine (the same day the Daily Lift routes and /v1/status use)."""
        if self.daily_lift_on:
            try:
                return self.calendar(self._daily_lift_backend_list(profile_id, native, None, None))['date']
            except ApiError:
                pass
        return self.calendar()['date']

    def _take_budget(self, user, key, today=None):
        today = today or self.calendar()['date']
        allowed, used = self.budget.take(key, today)
        if not allowed:
            self.audit(action='refused-budget', by=user.get('name'), via=user.get('via'), profile=key, date=today)
            raise ApiError(429, 'Write limit reached for this profile today (%d)' % self.budget.limit,
                           {'Retry-After': '3600'})
        return used

    def _refund_budget(self, key, today, error):
        """A write the backend refused outright (it answered 4xx, so nothing changed) gives its budget unit back. A
        write whose outcome is unknown (no answer, a 5xx, an unreadable reply) keeps it."""
        status = getattr(error, 'backend_status', None)
        if isinstance(status, int) and 400 <= status < 500:
            self.budget.refund(key, today)

    def _profile_lock(self, key):
        with self.lock:
            return self._write_locks.setdefault(key, threading.Lock())

    def _daily_lift_backend_list(self, profile_id, native, start, end):
        query = urllib.parse.urlencode([(k, v) for k, v in (('from', start), ('to', end)) if v])
        data, headers = self.backend.call('GET', f'/local/companion/users/{native}/daily-lift' + ('?' + query if query else ''),
                                          profile_id, headers={'Request-Tag': native})
        if isinstance(data, dict):
            return dict(data, _headers=headers)
        return {'assignments': data if isinstance(data, list) else [], '_headers': headers}

    def _today(self, profile_id, native):
        if not self.daily_lift_on:
            raise ApiError(404, 'Daily Lift routes are turned off')
        try:
            return self.calendar(self._daily_lift_backend_list(profile_id, native, None, None))
        except ApiError as error:
            if error.backend_status == 501:
                raise ApiError(501, 'This backend has no Daily Lift slot (it needs a backend with the daily-lift routes)') from error
            raise

    def daily_lift_list(self, profile_id, native, query):
        cal = self._today(profile_id, native)
        today = dailylift.parse_date(cal['date'])
        try:
            start = dailylift.parse_date(query.get('from', [(today - datetime.timedelta(days=1)).isoformat()])[0])
            end = dailylift.parse_date(query.get('to', [(today + datetime.timedelta(days=14)).isoformat()])[0])
        except ValueError as error:
            raise ApiError(400, str(error)) from error
        if end < start or (end - start).days > 62:
            raise ApiError(400, 'from..to must be in order and at most 62 days')
        answer = self._daily_lift_backend_list(profile_id, native, start.isoformat(), end.isoformat())
        done = self._completed_workouts(profile_id, native)
        items = []
        for row in _assignments(answer):
            if not start.isoformat() <= row['date'] <= end.isoformat():
                continue
            activity = done.get(row['workoutId'])
            items.append(dict(row, status='completed' if activity else 'planned', activityId=activity))
        return {'from': start.isoformat(), 'to': end.isoformat(), 'today': cal['date'], 'timeZone': cal['timeZone'],
                'calendarSource': cal['source'], 'items': items, 'provenance': provenance(answer.get('_headers'))}

    def _completed_workouts(self, profile_id, native):
        """{workoutId: newest activity id} over the newest 100 history rows."""
        data, _ = self.backend.call('GET', f'/v6/api/formatted/users/{native}/workout-summaries', profile_id,
                                    headers={'Pg-Limit': '100', 'Pg-Offset': '0'})
        out = {}
        for r in data or []:
            if isinstance(r, dict) and r.get('workoutId') and r.get('workoutId') not in out:
                out[r['workoutId']] = r.get('id')
        return out

    def _plan_from(self, body, profile_id, native, key=None):
        if not isinstance(body, dict):
            raise ApiError(400, 'Send a plan object', extra={'errors': ['the plan must be a JSON object']})
        body = dict(body)
        given = body.pop('provenance', None)
        try:
            clean, summary = dailylift.validate_plan(body, self.catalog(), self._familiar(profile_id, native),
                                                     self.plan_rules)
        except dailylift.PlanError as error:
            raise ApiError(400, 'The plan is not allowed: ' + error.errors[0], extra={'errors': error.errors}) from error
        if key is not None:                          # the profile's block setup rule
            problems = dailysettings.setup_problems(clean, self.catalog(), self.block_setup(key))
            if problems:
                raise ApiError(400, 'The plan is not allowed: ' + problems[0], extra={'errors': problems})
        return clean, summary, _clean_provenance(given)

    def daily_lift_validate(self, key, profile_id, native, date, body):
        """A dry run of the companion's own plan rules (nothing is written). It works even when the backend has no
        Daily Lift slot yet; `dailyLiftRoutes` then says false and `calendar` comes from config or this machine."""
        routes = True
        try:
            cal = self._today(profile_id, native)
        except ApiError as error:
            if error.status != 501:
                raise
            cal, routes = self.calendar(), False
        errors = []
        try:
            self._check_date(date, cal['date'])
        except ApiError as error:
            errors.append('date: ' + error.message)
        try:
            clean, summary, _ = self._plan_from(body, profile_id, native, key)
        except ApiError as error:
            return {'ok': False, 'errors': errors + error.extra.get('errors', [error.message]), 'summary': None,
                    'today': cal['date'], 'calendarSource': cal['source'], 'dailyLiftRoutes': routes}
        revision, reused = self.ledger.revision_for(key, date, dailylift.plan_sha(clean))
        return {'ok': not errors, 'errors': errors, 'summary': summary,
                'workoutId': dailylift.workout_id(native, date, revision), 'revision': revision,
                'sameAsEarlier': reused, 'today': cal['date'], 'calendarSource': cal['source'],
                'dailyLiftRoutes': routes}

    def daily_lift_write(self, method, user, key, profile_id, native, date, body, only_if_empty=False):
        """PUT (assign an existing workout), POST (a plan becomes a new Custom workout, assigned) or DELETE for one
        date. One Daily Lift write per profile at a time. Each write counts against the profile's daily write budget;
        a write the backend refuses outright (it answers 4xx, so nothing changed) gives its unit back. With
        If-None-Match: * (only_if_empty) a POST or PUT never replaces another Daily Lift on that date (412 instead);
        sending the same plan or workout again stays a no-op."""
        cal = self._today(profile_id, native)
        self._check_date(date, cal['date'])
        day = cal['date']
        path = f'/local/companion/users/{native}/daily-lift/{date}'
        # The backend's Daily Lift routes record the requester from X-Local-Requested-By.
        requester = _requested_by(user)
        headers = {'Request-Tag': native, 'X-Local-Requested-By': requester}
        who = {'by': user.get('name'), 'via': user.get('via'), 'profile': key, 'date': date}
        with self._profile_lock(key):
            if method == 'DELETE':
                self._take_budget(user, key, day)
                try:
                    self.backend.call('DELETE', path, profile_id, headers=headers, ok=(200, 204))
                except ApiError as error:
                    self._refund_budget(key, day, error)
                    self.audit(action='daily-lift-clear', result='refused-%d' % error.status, **who)
                    raise
                self.audit(action='daily-lift-clear', **who)
                return 204, None
            if method == 'PUT':
                if not isinstance(body, dict) or set(body) - {'workoutId', 'provenance'} or \
                        not isinstance(body.get('workoutId'), str) or not dailylift.UUID_RE.fullmatch(body['workoutId']):
                    raise ApiError(400, 'Send {"workoutId": "<id>", "provenance": {...}?}')
                given = _clean_provenance(body.get('provenance'))
                if only_if_empty:
                    self._refuse_if_taken(profile_id, native, date, body['workoutId'], 'daily-lift-assign', who)
                self._take_budget(user, key, day)
                try:
                    saved, reply = self.backend.call('PUT', path, profile_id, headers=headers, ok=(200, 201),
                                                     body={'workoutId': body['workoutId'],
                                                           'provenance': dict(given, requestedBy=requester)})
                except ApiError as error:
                    self._refund_budget(key, day, error)
                    self.audit(action='daily-lift-assign', workoutRef=_ref(body['workoutId']),
                               result='refused-%d' % error.status, **who)
                    raise _with_problems(error)
                result = _result(reply, saved, 'assigned')
                self.audit(action='daily-lift-assign', workoutRef=_ref(body['workoutId']), result=result, **who)
                return (200 if result == 'unchanged' else 201), {'date': date, 'workoutId': body['workoutId'],
                                                                 'result': result}
            clean, summary, given = self._plan_from(body, profile_id, native, key)
            sha = dailylift.plan_sha(clean)
            revision, _ = self.ledger.revision_for(key, date, sha)
            if only_if_empty:
                self._refuse_if_taken(profile_id, native, date, dailylift.workout_id(native, date, revision),
                                      'daily-lift-create', who)
            self._take_budget(user, key, day)
            request = dailylift.builder_request(clean)
            chips = [{'label': self.chip_label}] if self.chip_label else None
            for _ in range(20):
                wid = dailylift.workout_id(native, date, revision)
                try:
                    workout = builder.expand(request, self.catalog(), native, workout_id=wid, chips=chips)
                except builder.BuilderError as error:
                    self.budget.refund(key, day)
                    raise ApiError(400, str(error)) from error
                workout['duration'] = dailylift.planned_duration(clean, workout)      # durationSec, if given
                try:
                    saved, reply = self.backend.call('POST', path, profile_id, headers=headers, ok=(200, 201),
                                                     body={'workout': workout,
                                                           'provenance': dict(given, requestedBy=requester)})
                except ApiError as error:
                    if error.status == 409 and 'already used' in error.message.lower():
                        self.ledger.skip(key, date, revision, wid)       # someone else's content under this id
                        revision += 1
                        continue
                    self._refund_budget(key, day, error)
                    self.audit(action='daily-lift-create', revision=revision, workoutRef=_ref(wid),
                               result='refused-%d' % error.status, **who)
                    raise _with_problems(error)
                result = _result(reply, saved, 'created')
                self.ledger.record(key, date, revision, sha, wid)
                self.audit(action='daily-lift-create', revision=revision, workoutRef=_ref(wid),
                           sets=len(workout['sets']), result=result, **who)
                return (200 if result == 'unchanged' else 201), {
                    'date': date, 'workoutId': wid, 'revision': revision, 'title': clean['title'],
                    'durationSec': workout['duration'], 'sets': len(workout['sets']),
                    'workingSets': summary['workingSets'], 'result': result}
            self.budget.refund(key, day)
            raise ApiError(409, 'No free workout id for this date (20 revisions used)')

    # ---- Daily Lift settings
    def settings_of(self, key):
        """(complete settings, updatedAt) of a profile: stored ones, else the defaults."""
        stored, updated = self.settings_store.get(key)
        return dailysettings.normalize(stored, self.settings_base), updated

    def block_setup(self, key):
        """The profile's block setup rule for plans ('same' unless settings or config say otherwise)."""
        return self.settings_of(key)[0]['blockSetup']

    def _settings_lock(self, key):
        with self.lock:
            return self._settings_locks.setdefault(key, threading.Lock())

    def _settings_calendar(self, profile_id, native):
        """Today as the Daily Lift routes see it; config or this machine when the backend has no Daily Lift slot."""
        try:
            return self.calendar(self._daily_lift_backend_list(profile_id, native, None, None))
        except ApiError as error:
            if error.backend_status == 501:
                return self.calendar()
            raise

    def _settings_day(self, query, cal):
        values = query.get('date')
        if not values:
            return cal['date']
        if len(values) > 1:
            raise ApiError(400, 'Send one date')
        self._check_date(values[0], cal['date'])
        return values[0]

    def _recent_workouts(self, profile_id, native, day, zone_name, window=dailysettings.NEXT_DAY_WINDOW):
        """[(local YYYY-MM-DD, [primary muscle group of each working set])] for the completed workouts of the
        `window` days before `day`, read from the history list."""
        end = dailylift.parse_date(day)
        start = end - datetime.timedelta(days=window)
        catalog = self.catalog()
        out, offset = [], 0
        for _ in range(6):
            data, headers = self.backend.call('GET', f'/v6/api/formatted/users/{native}/workout-summaries', profile_id,
                                              headers={'Pg-Limit': '50', 'Pg-Offset': str(offset)})
            rows = [r for r in data or [] if isinstance(r, dict)]
            older = False
            for r in rows:
                local = _local_day(_stamp(r.get('UTCTimestamp') or r.get('timestamp') or _first_begin(r)), zone_name)
                if local is None or local >= end:
                    continue
                if local < start:
                    older = True
                    continue
                out.append((local.isoformat(), _set_primaries(r.get('movementSets'), catalog)))
            total = headers.get('pg-total')
            offset += 50
            if not rows or older or not (total and total.isdigit() and offset < int(total)):
                break
        return out

    def _settings_answer(self, key, profile_id, native, settings, updated_at, cal, day):
        prefs = self.preferences(profile_id, native)
        rotation = dailysettings.rotation_of(settings)
        upcoming = None
        if rotation:
            upcoming = dailysettings.next_day(
                rotation, self._recent_workouts(profile_id, native, day, cal.get('timeZone')), day)
        eff = dailysettings.effective(settings, prefs, day, upcoming, self.default_minutes)
        return {'profile': key, 'settings': dailysettings.shown(settings, eff), 'effective': eff,
                'options': dailysettings.options(), 'updatedAt': updated_at}

    def daily_lift_settings(self, key, profile_id, native, query):
        if not self.daily_lift_on:
            raise ApiError(404, 'Daily Lift routes are turned off')
        cal = self._settings_calendar(profile_id, native)
        day = self._settings_day(query, cal)
        current, updated = self.settings_of(key)
        return self._settings_answer(key, profile_id, native, current, updated, cal, day)

    def daily_lift_settings_put(self, user, key, profile_id, native, query, body):
        """Changes some settings (the others keep their value). The answer is built before anything is stored, so a
        failed backend read changes nothing. A change counts against the settings cap (not the plan budget); the
        same settings sent again are a no-op. Every PUT that passes validation gets an audit line."""
        if not self.daily_lift_on:
            raise ApiError(404, 'Daily Lift routes are turned off')
        if not isinstance(body, dict) or set(body) != {'settings'}:
            raise ApiError(400, 'Send {"settings": {...}} with some of: %s' % ', '.join(dailysettings.SETTINGS_KEYS))
        cal = self._settings_calendar(profile_id, native)
        day = self._settings_day(query, cal)
        who = {'by': user.get('name'), 'via': user.get('via'), 'profile': key}
        with self._settings_lock(key):
            current, updated = self.settings_of(key)
            try:
                new = dailysettings.merge(current, body['settings'])
            except dailysettings.SettingsError as error:
                raise ApiError(400, str(error)) from error
            changed = dailysettings.changed_keys(current, new)
            answer = self._settings_answer(key, profile_id, native, new, updated, cal, day)
            if not changed:
                self.audit(action='daily-lift-settings', result='unchanged', **who)
                return answer
            allowed, _ = self.settings_budget.take(key, cal['date'])
            if not allowed:
                self.audit(action='daily-lift-settings', result='refused-budget', **who)
                raise ApiError(429, 'Settings change limit reached for this profile today (%d)'
                               % self.settings_budget.limit, {'Retry-After': '3600'})
            now = datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
            self.settings_store.put(key, new, now)
            self.audit(action='daily-lift-settings', changed=changed, result='saved', **who)
            answer['updatedAt'] = now
            return answer

    def _refuse_if_taken(self, profile_id, native, date, workout_id, action, who):
        """412 when `date` already holds a Daily Lift other than `workout_id` (If-None-Match: *)."""
        answer = self._daily_lift_backend_list(profile_id, native, date, date)
        taken = [row for row in _assignments(answer)
                 if row['date'] == date and row['workoutId'].lower() != workout_id.lower()]
        if taken:
            self.audit(action=action, workoutRef=_ref(taken[0]['workoutId']), result='refused-412', **who)
            raise ApiError(412, 'That date already has a Daily Lift; nothing was changed (clear it first)')


def _whole(value, low, high, name):
    if type(value) is not int or not low <= value <= high:
        raise SystemExit('%s must be a whole number %d..%d' % (name, low, high))
    return value


def _minutes_pair(value):
    low, high = dailysettings.MINUTES
    if not (isinstance(value, list) and len(value) == 2 and all(type(v) is int and low <= v <= high for v in value)
            and value[0] <= value[1]):
        raise SystemExit('daily_lift.default_minutes must be [min, max] whole minutes, %d..%d' % (low, high))
    return tuple(value)


def _local_day(stamp, zone_name):
    """The calendar day of an aware datetime in the named zone (this machine's zone when unknown)."""
    if stamp is None:
        return None
    zone = None
    if zone_name:
        try:
            from zoneinfo import ZoneInfo
            zone = ZoneInfo(zone_name)
        except Exception:  # unknown zone or no tz database
            zone = None
    return (stamp.astimezone(zone) if zone else stamp.astimezone()).date()


def _set_primaries(groups, catalog):
    """The primary muscle group of every working set of a workout's movement groups (warm-ups left out)."""
    out = []
    for group in groups if isinstance(groups, list) else []:
        if not isinstance(group, dict):
            continue
        movement = catalog.get(group.get('movementId'))
        primary = dailysettings.primary_group((movement or {}).get('muscleGroups'))
        if primary is None:
            continue
        sets = [s for s in group.get('sets') or [] if isinstance(s, dict) and not s.get('warmUp')]
        out.extend([primary] * len(sets))
    return out


def _if_none_match(handler, method):
    """True for If-None-Match: * on a Daily Lift POST or PUT ("only if that date is empty"); other forms are refused."""
    values = handler.headers.get_all('If-None-Match') or []
    if not values:
        return False
    if method not in ('POST', 'PUT') or len(values) > 1 or values[0].strip() != '*':
        raise ApiError(400, 'Only If-None-Match: * is supported, on Daily Lift POST and PUT')
    return True


def _with_problems(error):
    """The backend's plan-rule problems (a 400 with `problems`) as this API's `errors` list."""
    problems = error.backend_body.get('problems')
    if isinstance(problems, list) and problems:
        error.extra = dict(error.extra, errors=[str(p)[:200] for p in problems[:20]])
    window = {k: error.backend_body.get(k) for k in ('from', 'to') if isinstance(error.backend_body.get(k), str)}
    if window:
        error.extra = dict(error.extra, window=window)
    return error


def _result(reply_headers, saved, new_word):
    """'created' (a new workout), 'assigned' (an existing workout became the day's) or 'unchanged', from the
    backend's workoutCreated / assignmentChanged flags, else from its status (201 = something new)."""
    if isinstance(saved, dict):
        created, changed = saved.get('workoutCreated'), saved.get('assignmentChanged')
        if isinstance(created, bool) or isinstance(changed, bool):
            return 'created' if created else ('assigned' if changed else 'unchanged')
    return new_word if (reply_headers or {}).get(':status') == '201' else 'unchanged'


def _clean_provenance(given):
    """{source?, model?, rationale?} from a client: short labels and at most 300 characters of plain text."""
    if given is None:
        return {'source': 'companion'}
    if not isinstance(given, dict) or set(given) - {'source', 'model', 'rationale'}:
        raise ApiError(400, 'provenance may hold only source, model and rationale')
    out = {'source': 'companion'}
    for key in ('source', 'model'):
        value = given.get(key)
        if value is not None:
            if not isinstance(value, str) or not PROVENANCE_TEXT_RE.fullmatch(value):
                raise ApiError(400, 'provenance.%s must be a short label' % key)
            out[key] = value
    rationale = given.get('rationale')
    if rationale is not None:
        if dailylift.text_problem(rationale, 300, True):
            raise ApiError(400, 'provenance.rationale must be one paragraph of plain text up to 300 characters, '
                                'without links')
        out['rationale'] = rationale
    return out


def _assignments(answer):
    """Backend Daily Lift assignments -> [{date, workoutId, assignedAt, requestedBy, provenance}] (tolerant reader)."""
    rows = answer.get('assignments') if isinstance(answer, dict) else answer
    if rows is None and isinstance(answer, dict):
        rows = answer.get('items')
    out = []
    for row in rows if isinstance(rows, list) else []:
        if not isinstance(row, dict):
            continue
        date = row.get('date', row.get('day'))
        workout = row.get('workoutId', row.get('workout_id'))
        if not (isinstance(date, str) and re.fullmatch(DATE, date) and isinstance(workout, str)):
            continue
        given = row.get('provenance')
        out.append({'date': date, 'workoutId': workout, 'assignedAt': row.get('assignedAt', row.get('assigned_at')),
                    'requestedBy': row.get('requestedBy', row.get('requested_by')),
                    'title': row.get('title') if isinstance(row.get('title'), str) else None,
                    'durationSec': _num(row.get('duration')),
                    'live': row.get('live') if isinstance(row.get('live'), bool) else None,
                    'modelMade': row.get('modelMade') if isinstance(row.get('modelMade'), bool) else None,
                    'provenance': given if isinstance(given, dict) else None})
    out.sort(key=lambda r: r['date'])
    return out


def _open_flag(answer):
    """Whether the backend says a workout is open for this profile, if its Daily Lift answer says it."""
    if not isinstance(answer, dict):
        return None
    for key in ('openWorkout', 'workoutOpen', 'inProgress', 'openActivity'):
        value = answer.get(key)
        if isinstance(value, bool):
            return value
        if isinstance(value, dict):
            return True
        if value is None and key in answer:
            return False
    return None


def _bounded(query, key, default, low, high):
    raw = query.get(key, [str(default)])[0]
    if not raw.isdigit() or not low <= int(raw) <= high:
        raise ApiError(400, f'{key} must be {low}..{high}')
    return int(raw)


def identity_modes(identity):
    modes = identity.get('modes')
    if modes is None:
        modes = [identity['mode']] if identity.get('mode') else []
    if not isinstance(modes, list) or not modes or any(m not in IDENTITY_MODES for m in modes):
        raise SystemExit('identity.modes must list some of %s' % ', '.join(IDENTITY_MODES))
    if 'loopback-dev' in modes and len(set(modes)) > 1:
        # loopback-dev answers every caller as dev_user; next to a real identity mode it would undo that mode.
        raise SystemExit('loopback-dev is for development only and cannot be on together with another identity mode')
    return tuple(dict.fromkeys(modes))


class Handler(BaseHTTPRequestHandler):
    server_version = 'HomeGymCompanion/2'
    sys_version = ''

    def log_message(self, fmt, *args):  # http.server's own messages: masked; never headers or bodies
        sys.stderr.write('%s %s\n' % (time.strftime('%H:%M:%S'), mask_path(str(fmt % args))[:160]))

    def log_request(self, code='-', size='-'):
        took = (time.monotonic() - getattr(self, '_started', time.monotonic())) * 1000
        sys.stderr.write('%s %s %s %s %.0fms\n' % (time.strftime('%H:%M:%S'), self.command,
                                                    mask_path(urllib.parse.urlsplit(self.path).path), code, took))

    def handle_any(self, method):
        self._started = time.monotonic()
        companion = self.server.companion
        parsed = urllib.parse.urlsplit(self.path)
        extra_headers = {}
        try:
            body, raw = None, None
            if method in ('POST', 'PUT'):
                lengths = self.headers.get_all('Content-Length') or []
                if len(lengths) == 1 and CONTENT_LENGTH_RE.fullmatch(lengths[0].strip()) and \
                        2 <= int(lengths[0]) <= MAX_BODY:
                    # Read before any refusal, so the refusal is not cut off by a reset on unread data.
                    raw = self.rfile.read(int(lengths[0]))
            companion.check_caller(self)              # Host and Origin first: 400 / 421 / 403
            if method in ('POST', 'PUT'):
                if raw is None:
                    raise ApiError(400, 'JSON body required (up to 256 KB)')
                if self.headers.get('Content-Type', '').split(';')[0].strip() != 'application/json':
                    raise ApiError(415, 'Send application/json')
                try:
                    body = json.loads(raw)
                except (ValueError, RecursionError) as error:
                    raise ApiError(400, 'Body is not JSON') from error
                if nests_deeper_than(body, MAX_JSON_DEPTH):
                    raise ApiError(400, 'Body nests too deeply')
            status, payload = companion.route(self, method, parsed.path, urllib.parse.parse_qs(parsed.query), body)
        except ApiError as error:
            status, payload = error.status, dict({'error': error.message}, **error.extra)
            extra_headers = error.headers
        except Exception as error:  # keep serving; the detail goes to stderr only
            sys.stderr.write('ERROR %s %s %s\n' % (method, mask_path(parsed.path), type(error).__name__))
            status, payload = 500, {'error': 'Companion error'}
        self.send(status, payload, extra_headers)

    def send(self, status, payload, extra_headers=None):
        if isinstance(payload, tuple):
            kind, data = payload
            cache = 'private, max-age=86400'
        elif payload is None:
            kind, data, cache = None, b'', 'no-store'
        else:
            kind, data, cache = 'application/json', json.dumps(payload, ensure_ascii=False).encode(), 'no-store'
        self.send_response(status)
        if kind:
            self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', cache)
        for key, value in (extra_headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if data:
            self.wfile.write(data)

    def do_GET(self):
        self.handle_any('GET')

    def do_POST(self):
        self.handle_any('POST')

    def do_PUT(self):
        self.handle_any('PUT')

    def do_DELETE(self):
        self.handle_any('DELETE')


def serve(path):
    config = json.loads(Path(path).read_text())
    listen = config['listen']
    modes = identity_modes(config['identity'])
    if 'loopback-dev' in modes and not ipaddress.ip_address(listen['host']).is_loopback:
        raise SystemExit('loopback-dev identity must listen on loopback only')
    companion = Companion(config)
    server = ThreadingHTTPServer((listen['host'], int(listen['port'])), Handler)
    server.companion = companion
    sys.stderr.write('companion %s on %s:%s (%s)\n' % (COMPANION_VERSION, listen['host'], listen['port'], ', '.join(modes)))
    server.serve_forever()


def tokens_cli(argv):
    import argparse
    parser = argparse.ArgumentParser(prog='companion_api.py tokens', description='Manage bearer tokens (token mode).')
    sub = parser.add_subparsers(dest='command', required=True)
    for name in ('mint', 'list', 'revoke'):
        p = sub.add_parser(name)
        p.add_argument('--config', required=True)
        if name == 'mint':
            p.add_argument('--name', required=True)
            p.add_argument('--read', default='')
            p.add_argument('--write', default='')
        if name == 'revoke':
            group = p.add_mutually_exclusive_group(required=True)
            group.add_argument('--id')
            group.add_argument('--name')
    args = parser.parse_args(argv)
    config = json.loads(Path(args.config).read_text())
    path = (config.get('identity') or {}).get('tokens_file')
    if not path:
        raise SystemExit('the config has no identity.tokens_file')
    try:
        store = tokens.TokenStore(path, HERE)
        if args.command == 'mint':
            split = lambda text: [k for k in (t.strip() for t in text.split(',')) if k]  # noqa: E731
            token, entry = store.mint(args.name, split(args.read), split(args.write), list(config['profiles']))
            sys.stderr.write('New token for %r (id %s; read %s; write %s). It is shown once; store it now.\n'
                             % (entry['name'], entry['id'], ','.join(entry['read']), ','.join(entry['write']) or '-'))
            print(token)
        elif args.command == 'list':
            print(json.dumps(store.listing(), indent=1))
        else:
            count = store.revoke(ident=args.id, name=args.name)
            print(json.dumps({'revoked': count}))
            if not count:
                return 1
    except (tokens.TokenFileError, ValueError) as error:
        raise SystemExit('tokens: %s' % error)
    return 0


def main(argv):
    if argv and argv[0] == 'tokens':
        return tokens_cli(argv[1:])
    path = argv[0] if argv else os.environ.get('HOMEGYM_COMPANION_CONFIG')
    if not path or path.startswith('-'):
        sys.stderr.write(__doc__)
        return 2
    serve(path)
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
