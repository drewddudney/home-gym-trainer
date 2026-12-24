"""Daily Lift plans: validation, deterministic workout ids, the revision ledger and the write budget. Pure + small files.

A plan is what a model (or any client) may send for one profile and one date:

  {"title": "...",                      one line, 1..60 characters
   "description": "...",                optional, up to 300 characters, no links
   "durationSec": 2700,                 optional: the planned length, see below
   "blocks": [{"rounds": 1..5, "restSec": 0..180,
               "items": [{"movementId": "<movementId from the catalog>", "reps": 1..30 | "seconds": 10..120,
                          "restSec": 0..180 (optional; the block's restSec otherwise),
                          "warmUpSet": true, "lastSet": "burnout" | "dropSet",      optional modes, see below
                          "eccentric": true, "chains": true, "spotter": true}]}]}
                                                                         1..8 blocks, <= 60 working sets

A plan never carries a weight or a weight percentage: there are no fields for them, and any unknown field is refused.
Loads keep coming from the backend's own starting-weight rule. Every movement must be a catalog movement that is not a
generic placeholder, used on the machine, with rep counting (always). By default (policy familiar_movements_only) it
must also be one the profile has already done with a recorded weight, so the backend has a starting weight for it;
turning that policy off drops only the recorded-weight rule.

Modes (policy `modes`, on by default; off refuses the five fields by name): `warmUpSet` makes the movement's first round a warm-up set (warmUp on, weightPercentage 60; the
block needs 2+ rounds), `lastSet` gives its last round a burnout or a drop set (a burnout set has no spotter, a drop
set no other mode), `eccentric`, `chains` and `spotter` are on in every round (not eccentric and chains together).
Those five machine modes need an on-machine movement with standard resistance (onMachineInfo
resistanceType "Standard") whose catalog key for the mode (eccentricDisabled, chainsDisabled, spotterDisabled,
burnoutDisabled, dropSetsDisabled) is present and false; otherwise the plan is refused, naming the movement. A warm-up
set has no such rule. The builder's layout never puts two of burnout, spotter and drop set on one set (the backend's
one-spotter-mode rule). Raw trainer flags (warmUp, burnout, dropSet, flex, progressive ...) stay refused by name.

`durationSec`: the length to show for the workout, for a client that knows the person's own pace. It must lie
within [lo - 60, hi + 60]: lo is the builder estimate (20 s per set + 4 s per rep or the set's seconds, plus rests,
rounded to the minute), hi the same with 240 s per set; the workout's duration is it rounded to the minute. Without
it, the builder estimate.

Text (title, description, provenance rationale) is plain: no control, format, surrogate or line/paragraph separator
characters (the description may hold newlines and tabs), no web addresses, and no "scheme:" links such as
javascript:, data:, mailto: or tel:.

Each accepted plan becomes an ordinary Custom workout with a NEW id per change:
  workoutId = uuid5(NAMESPACE, "<nativeUserId>:<YYYY-MM-DD>:<revision>")
The same plan sent again for the same date reuses its revision (so a retry is a no-op); a different plan takes the
next revision, so a workout id never changes content.
"""
from pathlib import Path
import datetime
import hashlib
import json
import re
import threading
import unicodedata
import uuid

if __package__:
    from . import builder
else:
    import builder

# A fixed namespace for this project's Daily Lift ids (random, generated once; not tied to any install).
NAMESPACE = uuid.UUID('6f0c3a52-58b4-4d0e-9a8e-2f1d7c4b9e31')
DATE_RE = re.compile(r'\d{4}-\d{2}-\d{2}')
UUID_RE = builder.UUID_RE
RESERVED_PREFIX = '00000000-0000-0000-0000-'

PLAN_KEYS = ('title', 'description', 'durationSec', 'blocks')
BLOCK_KEYS = ('rounds', 'restSec', 'items')
MODE_KEYS = ('warmUpSet', 'lastSet', 'eccentric', 'chains', 'spotter')           # policy modes
ITEM_KEYS = ('movementId', 'reps', 'seconds', 'restSec') + MODE_KEYS
LAST_SET_MODES = builder.LAST_SET_MODES
# The catalog flag (onMachineInfo) that turns each plan mode off for a movement.
DISABLED_BY = {'eccentric': 'eccentricDisabled', 'chains': 'chainsDisabled', 'spotter': 'spotterDisabled',
               'burnout': 'burnoutDisabled', 'dropSet': 'dropSetsDisabled'}
DURATION_SLACK = 60
STANDARD_RESISTANCE = 'Standard'          # onMachineInfo.resistanceType the machine modes need
# Fields a model might try that would touch load or motor modes: named in the error so a repair round can drop them.
# Trainer flags are refused too, with a hint where a plan field does the same.
LOAD_FIELDS = frozenset(('weight', 'weightLb', 'weightLbs', 'weightPercentage', 'load', 'resistance',
                         'resistanceLevel', 'prescribedResistanceLevel', 'burnout',
                         'dropSet', 'dropSets', 'warmUp', 'progressive', 'calibration', 'flex', 'smartFlex', 'mode',
                         'modes', 'weightControlMode', 'isometric', 'isokinetic'))
WEIGHT_FIELDS = frozenset(('weight', 'weightLb', 'weightLbs', 'weightPercentage', 'load', 'resistance',
                           'resistanceLevel', 'prescribedResistanceLevel'))
LOAD_HINTS = {'warmUp': 'for a warm-up first set use warmUpSet: true on the movement',
              'burnout': 'for a burnout last set use lastSet: "burnout" on the movement',
              'dropSet': 'for a drop set last set use lastSet: "dropSet" on the movement',
              'dropSets': 'for a drop set last set use lastSet: "dropSet" on the movement',
              'mode': 'a movement may carry warmUpSet, lastSet, eccentric, chains or spotter',
              'modes': 'a movement may carry warmUpSet, lastSet, eccentric, chains or spotter'}
URL_RE = re.compile(r'(?i)(?:[a-z][a-z0-9+.-]*://|www\.|\b[a-z0-9-]+\.(?:com|net|org|io|app|dev|ts\.net)\b)')
# "scheme:" links without "//" (javascript:alert, data:text/html, mailto:x, tel:+1...). Only when the colon is followed
# by something other than a space, so ordinary prose ("Training data: three sessions") still passes.
SCHEME_RE = re.compile(r'(?i)\b(?:javascript|vbscript|data|mailto|tel|sms|file|ftp|blob|intent|https?|wss?):(?=\S)')
# Unicode categories plain text may not hold: control, format (invisible), surrogate, line and paragraph separators.
BAD_TEXT_CATEGORIES = frozenset(('Cc', 'Cf', 'Cs', 'Zl', 'Zp'))

DEFAULT_POLICY = {
    'title_max': 60, 'description_max': 300, 'blocks': (1, 8), 'rounds': (1, 5), 'rest_sec': (0, 180),
    'reps': (1, 30), 'seconds': (10, 120), 'items_per_block': (1, 12), 'working_sets_max': 60,
    'familiar_movements_only': True, 'modes': True,
}


class PlanError(ValueError):
    def __init__(self, errors):
        super().__init__('; '.join(errors))
        self.errors = list(errors)


def policy(overrides=None):
    """The plan policy: DEFAULT_POLICY narrowed by config. Config may only make the ranges narrower."""
    result = dict(DEFAULT_POLICY)
    for key, value in (overrides or {}).items():
        if key not in DEFAULT_POLICY:
            raise ValueError('unknown daily_lift.policy key: %s' % key)
        default = DEFAULT_POLICY[key]
        if isinstance(default, tuple):
            low, high = value
            if not (type(low) is int and type(high) is int and default[0] <= low <= high <= default[1]):
                raise ValueError('daily_lift.policy.%s must stay within %s' % (key, list(default)))
            result[key] = (low, high)
        elif isinstance(default, bool):
            if type(value) is not bool:
                raise ValueError('daily_lift.policy.%s must be true or false' % key)
            result[key] = value
        else:
            if not (type(value) is int and 1 <= value <= default):
                raise ValueError('daily_lift.policy.%s must be 1..%d' % (key, default))
            result[key] = value
    return result


def _int(value, bounds):
    return type(value) is int and bounds[0] <= value <= bounds[1]


def _load_field(where, key):
    """The refusal of a weight or trainer-flag field, with the plan field that does the same where there is one."""
    if key in WEIGHT_FIELDS:
        return '%s: plans never carry weights (the starting-weight rule picks every load); remove it' % where
    hint = LOAD_HINTS.get(key)
    if hint:
        return '%s: plans never carry %s; %s' % (where, key, hint)
    return '%s: plans never carry that trainer mode; remove it' % where


def plan_modes(movement):
    """The machine modes a plan may give this catalog movement (on the machine, standard resistance, the mode's disable key present and exactly false), in the order eccentric, chains, spotter, burnout,
    dropSet. warmUpSet has no such rule. The catalog's disabledModes lists only keys that are true, so a client that
    plans needs this list (/v1/movements planModes) to know what the backend takes."""
    info = movement.get('onMachineInfo') if isinstance(movement, dict) else None
    if (not isinstance(info, dict) or movement.get('onMachine') is not True
            or info.get('resistanceType') != STANDARD_RESISTANCE):
        return []
    return [mode for mode in ('eccentric', 'chains', 'spotter', 'burnout', 'dropSet') if info.get(DISABLED_BY[mode]) is False]


def _mode_problems(here, item, rounds, movement, rules):
    """(clean mode fields of one item, [problems]) for warmUpSet, lastSet, eccentric, chains and spotter."""
    given = [k for k in MODE_KEYS if k in item]
    if not given:
        return {}, []
    if not rules.get('modes', True):
        return {}, ['%s.%s: modes are turned off for plans (policy modes); remove it' % (here, k) for k in given]
    errors, clean = [], {}
    for key in ('warmUpSet', 'eccentric', 'chains', 'spotter'):
        value = item.get(key, False)
        if type(value) is not bool:
            errors.append('%s.%s: must be true or false' % (here, key))
        elif value:
            clean[key] = True
    last = item.get('lastSet')
    if last is not None and last not in LAST_SET_MODES:
        errors.append('%s.lastSet: must be "burnout", "dropSet" or null' % here)
    elif last is not None:
        clean['lastSet'] = last
    if clean.get('warmUpSet') and rounds < 2:
        errors.append('%s.warmUpSet: the block needs at least 2 rounds (the warm-up, then a working set)' % here)
    if clean.get('eccentric') and clean.get('chains'):
        errors.append('%s: eccentric and chains cannot both be on one movement; keep one' % here)
    if movement is None:
        return clean, errors              # the movement's own problem is reported already
    name = movement.get('name') or 'This movement'
    info = movement.get('onMachineInfo')
    used = [k for k in ('eccentric', 'chains', 'spotter') if clean.get(k)] + ([last] if last in LAST_SET_MODES else [])
    if used and (movement.get('onMachine') is not True or not isinstance(info, dict)
                 or info.get('resistanceType') != STANDARD_RESISTANCE):
        # These modes only on an on-machine movement with standard resistance (warmUpSet has no rule).
        errors.append('%s.%s: %s has no machine modes (they need standard resistance); remove it' % (
            here, 'lastSet' if used[0] in LAST_SET_MODES else used[0], name))
    elif used:
        for mode in used:
            if info.get(DISABLED_BY[mode]) is not False:              # a missing key does not allow it
                errors.append('%s.%s: %s does not allow %s on the trainer; remove it' % (
                    here, 'lastSet' if mode in LAST_SET_MODES else mode, name,
                    'a drop set' if mode == 'dropSet' else mode))
    return clean, errors


def text_problem(value, limit, one_line):
    """Why `value` is not acceptable plain text (a short reason), or None. Multi-line text may hold \\n and \\t."""
    if not isinstance(value, str):
        return 'must be text'
    if len(value) > limit:
        return 'must be at most %d characters' % limit
    if any(unicodedata.category(c) in BAD_TEXT_CATEGORIES and (one_line or c not in '\n\t') for c in value):
        return ('must be one line without control or invisible characters' if one_line
                else 'contains control or invisible characters')
    if URL_RE.search(value) or SCHEME_RE.search(value):
        return 'must not contain links'
    return None


_text_problem = text_problem      # the older private name


def familiar_movements(movement_stats):
    """Movement ids the profile has done with a recorded weight, from the backend's movement statistics rows."""
    out = set()
    for row in movement_stats or []:
        if not isinstance(row, dict) or not isinstance(row.get('movementId'), str):
            continue
        best = row.get('maxOneRepMax') or {}
        latest = row.get('latest1RM')
        sets = row.get('totalSets')
        weighted = (isinstance(best, dict) and isinstance(best.get('value'), (int, float)) and best['value'] > 0) or \
                   (isinstance(latest, (int, float)) and not isinstance(latest, bool) and latest > 0)
        if isinstance(sets, int) and sets > 0 and weighted:
            out.add(row['movementId'])
    return out


def validate_plan(plan, catalog, familiar=None, rules=None):
    """-> (clean plan, summary) or raises PlanError with every problem found (paths like blocks[1].items[0].reps)."""
    rules = rules or DEFAULT_POLICY
    errors = []
    if not isinstance(plan, dict):
        raise PlanError(['the plan must be a JSON object'])
    for key in plan:
        if key in LOAD_FIELDS:
            errors.append(_load_field(key, key))
        elif key not in PLAN_KEYS:
            errors.append('%s: unknown field' % key)
    planned = plan.get('durationSec')
    if 'durationSec' in plan and (type(planned) is not int or planned < 60):
        errors.append('durationSec: must be a whole number of seconds (60 or more)')
        planned = None
    title = plan.get('title')
    problem = text_problem(title, rules['title_max'], True) if title is not None else 'is required'
    if problem is None and not title.strip():
        problem = 'must not be blank'
    if problem:
        errors.append('title: ' + problem)
    description = plan.get('description')
    if description is not None:
        problem = text_problem(description, rules['description_max'], False)
        if problem:
            errors.append('description: ' + problem)
    blocks = plan.get('blocks')
    clean_blocks, working = [], 0
    if not isinstance(blocks, list) or not rules['blocks'][0] <= len(blocks) <= rules['blocks'][1]:
        errors.append('blocks: needs %d to %d blocks' % rules['blocks'])
        blocks = blocks if isinstance(blocks, list) else []
    for b, block in enumerate(blocks):
        where = 'blocks[%d]' % b
        if not isinstance(block, dict):
            errors.append(where + ': must be an object')
            continue
        for key in block:
            if key in LOAD_FIELDS:
                errors.append(_load_field('%s.%s' % (where, key), key))
            elif key not in BLOCK_KEYS:
                errors.append('%s.%s: unknown field' % (where, key))
        rounds = block.get('rounds', 1)
        if not _int(rounds, rules['rounds']):
            errors.append('%s.rounds: must be a whole number %d..%d' % ((where,) + rules['rounds']))
            rounds = 1
        rest = block.get('restSec', 30)
        if not _int(rest, rules['rest_sec']):
            errors.append('%s.restSec: must be a whole number %d..%d' % ((where,) + rules['rest_sec']))
            rest = 0
        items = block.get('items')
        if not isinstance(items, list) or not rules['items_per_block'][0] <= len(items) <= rules['items_per_block'][1]:
            errors.append('%s.items: needs %d to %d movements' % ((where,) + rules['items_per_block']))
            items = items if isinstance(items, list) else []
        clean_items = []
        for i, item in enumerate(items):
            here = '%s.items[%d]' % (where, i)
            if not isinstance(item, dict):
                errors.append(here + ': must be an object')
                continue
            for key in item:
                if key in LOAD_FIELDS:
                    errors.append(_load_field('%s.%s' % (here, key), key))
                elif key not in ITEM_KEYS:
                    errors.append('%s.%s: unknown field' % (here, key))
            ident = item.get('movementId')
            movement = None
            if not isinstance(ident, str) or not UUID_RE.fullmatch(ident) or ident.startswith(RESERVED_PREFIX):
                errors.append(here + '.movementId: must be a movementId from the movement catalog')
            else:
                movement = catalog.get(ident)
                if movement is None:
                    errors.append(here + '.movementId: not in the movement catalog')
                elif movement.get('isGeneric'):
                    errors.append(here + '.movementId: a generic placeholder movement cannot be planned')
                elif not (movement.get('onMachine') and movement.get('countReps')):
                    errors.append(here + '.movementId: must be an on-machine movement with rep counting')
                elif rules['familiar_movements_only'] and familiar is not None and ident not in familiar:
                    errors.append(here + '.movementId: this profile has no recorded weight for it yet')
            reps, seconds = item.get('reps'), item.get('seconds')
            if (reps is None) == (seconds is None):
                errors.append(here + ': needs reps or seconds (exactly one)')
            elif reps is not None and not _int(reps, rules['reps']):
                errors.append('%s.reps: must be a whole number %d..%d' % ((here,) + rules['reps']))
            elif seconds is not None and not _int(seconds, rules['seconds']):
                errors.append('%s.seconds: must be a whole number %d..%d' % ((here,) + rules['seconds']))
            item_rest = item.get('restSec', rest)
            if not _int(item_rest, rules['rest_sec']):
                errors.append('%s.restSec: must be a whole number %d..%d' % ((here,) + rules['rest_sec']))
            modes, problems = _mode_problems(here, item, rounds, movement, rules)
            errors.extend(problems)
            # Only the modes that are on are kept, so a plan without them has the same plan_sha as one that says false.
            clean_items.append(dict({'movementId': ident, 'reps': reps, 'seconds': seconds, 'restSec': item_rest},
                                    **modes))
        working += rounds * len(clean_items)
        clean_blocks.append({'rounds': rounds, 'restSec': rest, 'items': clean_items})
    if working > rules['working_sets_max']:
        errors.append('blocks: %d working sets; at most %d' % (working, rules['working_sets_max']))
    if errors:
        raise PlanError(errors)
    clean = {'title': title.strip(), 'description': (description or '').strip(), 'blocks': clean_blocks}
    if planned is not None:
        lo, hi = duration_range(clean, catalog)
        if not lo - DURATION_SLACK <= planned <= hi + DURATION_SLACK:
            raise PlanError(['durationSec: must be %d to %d for this plan (the builder estimate is %d s; the same plan '
                             'at %d s per set is %d s)' % (max(60, lo - DURATION_SLACK), hi + DURATION_SLACK, lo,
                                                           builder.MAX_SETUP_SECONDS, hi)])
        clean['durationSec'] = planned
    return clean, summarize(clean, catalog)


def builder_request(clean):
    """A validated plan -> the builder's request. Only the plan's own modes are passed on: warmUpSet and lastSet
    as they are, eccentric/chains/spotter as every-round flags; no other mode flag is ever set. `durationSec` is not a
    builder field (see planned_duration)."""
    return {'title': clean['title'], 'description': clean['description'],
            'blocks': [{'rounds': b['rounds'], 'restSec': b['restSec'],
                        'items': [dict({k: v for k, v in (('movementId', i['movementId']), ('reps', i['reps']),
                                                          ('seconds', i['seconds']), ('restSec', i['restSec']))
                                        if v is not None}, **{k: i[k] for k in MODE_KEYS if k in i})
                                  for i in b['items']]} for b in clean['blocks']]}


def _probe(clean, catalog):
    return builder.expand(builder_request(clean), catalog, 'preview', workout_id=str(uuid.UUID(int=0)))


def duration_range(clean, catalog):
    """(builder estimate, the same plan at builder.MAX_SETUP_SECONDS per set), rounded to the minute."""
    return builder.duration_range(_probe(clean, catalog)['sets'])


def planned_duration(clean, workout):
    """The workout's `duration`: the plan's durationSec rounded to the minute, else the builder's own."""
    planned = clean.get('durationSec')
    return builder.to_minute(planned) if planned is not None else workout['duration']


def summarize(clean, catalog):
    """Working sets, total sets and the duration (the plan's durationSec when given, else the builder estimate) of a
    validated plan (no ids needed)."""
    probe = _probe(clean, catalog)
    working = sum(b['rounds'] * len(b['items']) for b in clean['blocks'])
    movements = len({i['movementId'] for b in clean['blocks'] for i in b['items']})
    duration = planned_duration(clean, probe)
    return {'workingSets': working, 'totalSets': len(probe['sets']), 'movements': movements,
            'estimatedDurationSec': duration, 'estimatedMin': round(duration / 60),
            'warmUpSets': sum(1 for b in clean['blocks'] for i in b['items'] if i.get('warmUpSet')),
            'builderEstimateSec': probe['duration']}


def plan_sha(clean):
    return hashlib.sha256(json.dumps(clean, sort_keys=True, separators=(',', ':')).encode('utf-8')).hexdigest()


def workout_id(native_user_id, date, revision):
    return str(uuid.uuid5(NAMESPACE, '%s:%s:%d' % (native_user_id, date, revision)))


def parse_date(text):
    if not isinstance(text, str) or not DATE_RE.fullmatch(text):
        raise ValueError('dates are YYYY-MM-DD')
    return datetime.date.fromisoformat(text)


class _JsonFile:
    """A small JSON object file, written atomically (tmp + rename)."""

    def __init__(self, path):
        self.path = Path(path)
        self.lock = threading.Lock()

    def load(self):
        try:
            value = json.loads(self.path.read_text())
            return value if isinstance(value, dict) else {}
        except (OSError, ValueError):
            return {}

    def save(self, value):
        tmp = self.path.with_suffix('.tmp')
        tmp.write_text(json.dumps(value, indent=1, sort_keys=True))
        tmp.replace(self.path)


class Ledger(_JsonFile):
    """{profileKey: {date: [{revision, planSha, workoutId, at}]}}: which revision a plan got, so retries reuse it."""

    def revision_for(self, profile, date, sha):
        """(revision, reused) for this plan: its earlier revision if the same plan was accepted, else the next one."""
        with self.lock:
            rows = self.load().get(profile, {}).get(date, [])
        for row in rows:
            if row.get('planSha') == sha:
                return row['revision'], True
        return (max((row.get('revision') or 0) for row in rows) + 1 if rows else 1), False

    def skip(self, profile, date, revision, workout):
        """Marks a revision as taken by something else (an id the backend already holds with other content)."""
        self.record(profile, date, revision, None, workout)

    def record(self, profile, date, revision, sha, workout):
        with self.lock:
            value = self.load()
            rows = value.setdefault(profile, {}).setdefault(date, [])
            rows[:] = [r for r in rows if r.get('revision') != revision]
            rows.append({'revision': revision, 'planSha': sha, 'workoutId': workout,
                         'at': datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')})
            rows.sort(key=lambda r: r['revision'])
            cutoff = (datetime.date.today() - datetime.timedelta(days=120)).isoformat()
            for key in list(value):
                for day in [d for d in value[key] if d < cutoff]:
                    del value[key][day]
            self.save(value)


class WriteBudget(_JsonFile):
    """At most `limit` writes per profile per calendar day: {date: {profileKey: count}} (today and yesterday kept)."""

    def __init__(self, path, limit):
        super().__init__(path)
        self.limit = limit

    def take(self, profile, today):
        """Counts one write; returns (allowed, used). A write refused here is not counted."""
        with self.lock:
            value = self.load()
            keep = {today, (datetime.date.fromisoformat(today) - datetime.timedelta(days=1)).isoformat()}
            value = {d: v for d, v in value.items() if d in keep and isinstance(v, dict)}
            used = int(value.get(today, {}).get(profile, 0))
            if used >= self.limit:
                return False, used
            value.setdefault(today, {})[profile] = used + 1
            self.save(value)
            return True, used + 1

    def refund(self, profile, today):
        """Gives back one counted write (the backend refused it, so nothing changed)."""
        with self.lock:
            value = self.load()
            used = int(value.get(today, {}).get(profile, 0))
            if used > 0:
                value[today][profile] = used - 1
                self.save(value)

    def used(self, profile, today):
        with self.lock:
            return int(self.load().get(today, {}).get(profile, 0))
