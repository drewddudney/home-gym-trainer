# Access for phones and bikes

A small HTTP service next to the household server. It gives phones, bikes and tool clients (for example a planning
assistant) their own keys and a clean view: history, movement statistics, readiness, training preferences, custom
workouts, rides, and a "Daily Lift" for each day that a client can fill with a checked plan. Python's standard library
is all it needs.

`setup_server.py` installs it and `run_server.py` starts it, see [docs/HOUSEHOLD.md](../../docs/HOUSEHOLD.md). It can also
run on its own with a configuration file, for development or next to another server that answers the same routes; the
section "Configuration" is only about that. "The backend" below is the household server.

- **Backend access.** It reaches the backend only over loopback, with the backend's own `Host` header and no `Origin`,
  so the backend's loopback-only gates stay as they are. It opens and refreshes the backend sessions itself
  (`/local/profiles/select`, `/oauth/token`); clients never see a backend token.
- **Who may call.** Every request must name this companion in `Host` and must not come from a web page (see "Host
  and Origin"). Identity modes can be combined (see below). Every caller has a list of readable profiles and a list of
  writable ones; a token is read-only unless it was minted with a write grant.
- **What it writes.** Custom workouts (through the backend's create route), Daily Lift plans and assignments (through
  the backend's daily-lift routes), and a few small files of its own (a made-here ledger, a Daily Lift revision
  ledger and the Daily Lift settings of each profile). Every write is one line in `state/writes.jsonl`,
  without titles, plan text or tokens.
- **Loads.** It never sends a weight. Every set is at weight percentage 100 except a plan's warm-up set (60), and a planned
  workout carries only the modes its plan names. The backend's starting-weight rule picks every load.

## Run it on its own

```
python3 companion_api.py config.json                      # serve (see config.example.*.json)
python3 companion_api.py tokens mint --config config.json --name planner --read p1 --write p1
python3 companion_api.py tokens list --config config.json
python3 companion_api.py tokens revoke --config config.json --name planner
```

## Configuration

`config.example.loopback-dev.json` (development on one machine) and `config.example.tailnet-token.json` (a server
reached through `tailscale serve`, plus bearer tokens) show every key. The keys:

| Key | Meaning |
|---|---|
| `listen.host`, `listen.port` | where the companion listens (loopback-dev refuses anything but loopback) |
| `listen.allowed_hosts` | extra host names (or addresses) clients reach the companion under, for example the name `tailscale serve` or a reverse proxy answers on; loopback names and addresses and a specific `listen.host` are always allowed (default `[]`) |
| `listen.allowed_origins` | browser origins (`https://app.example.org`) allowed to call; default `[]`: every request with an `Origin` header is refused |
| `backend.base`, `backend.host_header` | the backend's loopback address and the exact `Host` it expects |
| `profiles` | `{profileKey: backendProfileId}`; keys are what clients use in paths |
| `identity.modes` | `["loopback-dev"]` alone (development), or `tailscale-serve` and/or `token`; `loopback-dev` cannot be combined with any other mode |
| `identity.users` | `{login or dev name: {name, profile, read[], write[]}}` for `loopback-dev` / `tailscale-serve` |
| `identity.dev_user` | the identity every request has in `loopback-dev` |
| `identity.tokens_file` | absolute path of the token file, outside the code folder (token mode) |
| `state_dir` | the companion's own small files |
| `custom_workouts_group_id` | optional: the id of the personal custom-workout group in `/v6/api/explore/custom-workouts`; without it the companion finds the group whose workouts the profile owns |
| `daily_lift.enabled` | `false` turns the Daily Lift routes off (404) |
| `daily_lift.policy` | optional narrowing of the plan rules (ranges can only get narrower); `familiar_movements_only` (default `true`) is the one rule that can be turned off, and turning it off widens what may be planned (see "Daily Lift"); `modes` `false` (default `true`) refuses the five mode fields of plans and drops `modes` from `dailyLiftFeatures` |
| `daily_lift.writes_per_profile_per_day` | write budget per profile and calendar day (default 5; see "Write budget"); over it: 429 + `Retry-After` |
| `daily_lift.chip_label` | the tile chip of planned workouts (default `Daily Lift`; the workout type stays Custom) |
| `daily_lift.days_back`, `daily_lift.days_ahead` | the date window (default 1 and 14; keep it inside the backend's) |
| `daily_lift.default_block_setup` | the block setup rule of a profile that has stored no settings: `same` (default), `same_gear` or `any` |
| `daily_lift.settings_writes_per_profile_per_day` | settings changes per profile and calendar day (default 20, 1 to 1000); over it: 429 + `Retry-After`; separate from the plan budget |
| `daily_lift.default_minutes` | `[min, max]` workout minutes used when the trainer profile has no workout length (default `[20, 60]`) |
| `calendar.time_zone` | IANA zone used for "today" only when the backend does not say (it does on its daily-lift routes) |
| `readiness.window_hours` | the readiness window to report when the backend does not send one (default 96) |

### Host and Origin

Before any identity check, every request must carry exactly one `Host` that names this companion: `localhost`, a
loopback address (`127.0.0.1`, `[::1]`), the specific `listen.host`, or an entry of `listen.allowed_hosts` (ports are
not compared; case and a trailing dot are ignored). Anything else is **421**: a page that rebinds its own domain name
to this machine's loopback address still sends its own name. Every request with an `Origin` header (browsers add it to
cross-site and scripted requests) is **403** unless that exact origin is in `listen.allowed_origins`. Native apps and
tool clients send no `Origin`. Behind `tailscale serve` or a reverse proxy, add the name clients use (for example the
machine's tailnet name) to `listen.allowed_hosts`, then check that a request with that `Host` answers 200 before
relying on it.

### Identity modes

- `loopback-dev`: every request is `identity.dev_user`. For development only: it must be the only identity mode, and
  the server refuses to listen off loopback.
- `tailscale-serve`: run behind `tailscale serve`; the TCP peer must be loopback and the `Tailscale-User-Login`
  header must be a key of `identity.users`.
- `token`: `Authorization: Bearer <token>`. Tokens are `hgc_` plus 43 base64url characters (32 random bytes). The
  token file keeps only SHA-256 hashes with `{id, name, read[], write[], created, revoked}`; it must be owned by the
  user that runs the companion, readable by that user only (`chmod 600`) and outside the code folder, or the
  companion will not start; the owner and mode are checked again on every token check (a later `chmod` turns token
  checks into 500 "Token check unavailable" until it is fixed). Presented tokens are compared in constant time
  against every stored hash. The file is re-read when it changes, so minting and revoking need no restart. `mint`
  prints the new token once, on stdout; nothing else ever prints, stores or logs it. `write` implies `read`.

With `tailscale-serve` and `token` both on, a request that carries `Authorization` is judged by its token alone (an
invalid token is a 401 with `WWW-Authenticate: Bearer`, even if a tailnet login is present); otherwise the tailnet
login applies.

The companion has no rate limit of its own on reads (writes have the budget below). A tool client's own limit (for
example an MCP server's calls-per-minute cap, which counts per process) does not protect the companion from other
callers: keep it on loopback or behind the tailnet, and give tool clients read-only tokens unless they must write.

## Routes of a household

These exist when the service was installed with `setup_server.py`. A phone learns the stable profile keys from `GET
/v1/me`. With `rideFeed: true` it can read ride history here. `bikeSlot` and `tonalSlot` of a profile are 0 or 1: the place
its watch has in the Bluetooth signal of the bike or the trainer. A missing field means no place.

| Request | Who can use it | Result |
| --- | --- | --- |
| `POST /v1/bike/pair` | Bike with a one-time code | Send `code` as eight digits in a string and `deviceId` as 32 random lowercase hex characters persisted by that bike. A 201 response contains the bike directory and a new `token`. Pairing the same device again revokes its prior token. |
| `GET /v1/bike` | Bike token | Returns `version`, `householdId`, permitted `profiles` with their keys, names, colors and bike slots, and `settings`. Refresh between rides. |
| `PUT /v1/bike/rides` | Bike token | Send arrays of saved summaries in `items`, removed rides in `deleted` and per-rider settings in `preferences`. A successful batch returns the accepted ride change count and preference count. |
| `GET /v1/rides?limit=100&offset=0` | Phone credential | Returns `total`, `offset` and `items`, ordered by completion time descending then ID. The first page also has `settings`. Only authorized riders appear. |

A summary requires a stable `id`, a server profile key in `rider`, `completedAtMs` since the Unix epoch and `durationMs`. Include `measuredMs` for actual work and distance, `workJoules`, `distanceMeters`, `zoneMs` in zone order 1–5 and `zoneMax` when available. Optional fields include `averageCadence`, `maxWatts`, `averageHeart`, `maxHeart`, `mode` and `title`. No raw traces or URLs are accepted as fields. Phones receive an ISO-8601 UTC `completedAt`. The server keeps no scores: clients work out standings themselves.

Supply at most 100 ride changes per batch and at most one preference row per rider. A preference row replaces that rider's settings and contains `rider` plus any of `goalMinutes`, `fundName` and `fundTarget`. Retry a lost response with the original IDs and revision. A revision starts at 1 and must increase to change a ride. Ownership stays fixed. A deletion carries only `id` and `rider` and takes precedence over later retries. An omitted ride is never deleted. A conflict rejects the entire batch.

## Endpoints

JSON; pounds, seconds, joules; ISO-8601 times. Errors are `{error, errors?}` with 400, 401, 403, 404, 409, 412, 415, 421, 429, 501 or 502. Request
bodies are JSON objects of 2 bytes to 256 KB (`Content-Type: application/json`), nested at most 32 levels deep.

| Method + path | Returns |
|---|---|
| `GET /v1/health` | `{ok, version: 1, backend, apiVersion: 2}` |
| `GET /v1/status` | `{ok, apiVersion, companion{version, identityModes, you, dailyLiftFeatures[] ("modes", "durationSec")}, backend{reachable, status, dailyLiftRoutes}, calendar{date, timeZone, source}, profiles[{key, openWorkout, openWorkoutSource, dailyLift{date, assigned, workoutId}, writeBudget{date, limit, used, remaining}}]}` |
| `GET /v1/me` | `{user{name, profile, via}, profiles[{key, name, nativeUserId, color, canWrite}], version, apiVersion}` |
| `GET /v1/movements` | `{items[{id, name, shortName, muscleGroups, bodyRegion, family, onMachine, countReps, twoSided, imageAssetId, accessory, alternating, bilateral, disabledModes[], planModes[], offMachineAccessories[], secondsPerRep, hideReps, skillLevel, pushPull, inFreeLift, hiddenInMovePicker, generic, publishState, bodyRegionKey, familyKey, armHeight, armAngle}], provenance}` (read from the backend's catalog at run time) |
| `GET /v1/assets/{assetId}?w=&h=` | PNG, 16..1600 px |
| `GET /v1/profiles/{p}/summary` | `{dashboard, streak, totals, provenance{totals, streak}}` |
| `GET /v1/profiles/{p}/activities?limit=1..100&offset=` | `{total, offset, limit, items[{id, workoutId, title, start, end, durationSec, volumeLb, reps, workJ, workoutType, targetArea, hasSets, source}], provenance}` |
| `GET /v1/profiles/{p}/activities/{id}` | the row plus `calories`, `movements[{..., sets[{..., units}], units}]`, `source`, `heartRateSummary{avgBpm, maxBpm, minBpm, samples, source}`, `provenance` |
| `GET /v1/profiles/{p}/movements` | `{items[{movementId, name, ..., accessory, twoSided, alternating, countReps, armHeight, armAngle}], provenance}` |
| `GET /v1/profiles/{p}/movements/{id}?limit=` | `{stat, movement, sessions[{date, topWeightLb, reps, volumeLb, sets[{..., units}], source, units}], provenance}` |
| `GET /v1/profiles/{p}/readiness` | `{muscles[{muscle, readiness}], scale, basis (estimated / frozen / default / unknown), workoutsInWindow, window{hours, source}, frozenAt, provenance}` |
| `GET /v1/profiles/{p}/preferences` | `{level, primaryGoal{goalId, name}, goals[{goalId, name, tier}], workoutsPerWeek, durationMinSec, durationMaxSec, provenance}` (a whitelist: nothing personal) |
| `GET /v1/profiles/{p}/custom-workouts` | `{items[{workoutId, title, durationSec, targetArea, completed, lastCompletedAt, assetId, madeHere}]}` |
| `GET /v1/profiles/{p}/custom-workouts/{id}` | `{workoutId, title, description, durationSec, targetArea, blocks, madeHere, provenance}` (an item's six mode booleans say whether any of its sets has the mode, plus `warmUpSet` and `lastSet`) |
| `POST /v1/profiles/{p}/custom-workouts` | builder request → 201 `{workoutId, title, durationSec, sets}` (token callers: the plan rules below apply, `durationSec` included; see "Builder request") |
| `DELETE /v1/profiles/{p}/custom-workouts/{id}` | 204, only for workouts this companion created |
| `GET /v1/profiles/{p}/daily-lift?from=&to=` | `{from, to, today, timeZone, calendarSource, items[{date, workoutId, title, durationSec, live, modelMade, assignedAt, requestedBy, provenance, status (planned / completed), activityId}], provenance}` |
| `POST /v1/profiles/{p}/daily-lift/{date}` | plan (+ optional `provenance{source?, model?, rationale?}`) → 201 / 200 `{date, workoutId, revision, title, durationSec, sets, workingSets, result (created / assigned / unchanged)}`; with `If-None-Match: *`, 412 when the date holds another Daily Lift |
| `POST /v1/profiles/{p}/daily-lift/{date}/validate` | dry run (read permission is enough) → `{ok, errors[], summary{workingSets, totalSets, movements, estimatedDurationSec, estimatedMin, warmUpSets, builderEstimateSec}, workoutId, revision, sameAsEarlier, today, calendarSource, dailyLiftRoutes}` |
| `PUT /v1/profiles/{p}/daily-lift/{date}` | `{workoutId, provenance?}` → assign an existing custom workout of the profile: 201 / 200 `{date, workoutId, result}`; `If-None-Match: *` as for POST |
| `DELETE /v1/profiles/{p}/daily-lift/{date}` | 204 (the workout itself stays) |
| `GET /v1/profiles/{p}/daily-lift/settings?date=` | read permission: `{profile, settings{split{type, rotation}, goal, length{source, minMinutes, maxMinutes}, blockSetup}, effective{date, goal, goalSource, tonalGoal, minMinutes, maxMinutes, lengthSource, blockSetup, nextDay}, options{splits, dayTypes, goals, blockSetups, minutes}, updatedAt}` (see "Daily Lift settings") |
| `PUT /v1/profiles/{p}/daily-lift/settings?date=` | write permission: `{"settings": {some of split, goal, length, blockSetup}}` → 200 with the same answer as GET; 400 `{error}` names the first invalid value |
| `GET /v1/profiles/{p}/live` | 501, reserved |

`hasSets` means that the history row itself carries sets. `source` is always `home`: recorded by this household's server.

## Units

`units.py` is the one place that decides what a recorded set's numbers mean. A set's `weight` is the load on one motor,
also with the straight bar, where two motors pull. Per set:

| Field | Meaning |
|---|---|
| `perMotorLb` | load on one motor |
| `displayedLb` | what the trainer displays: per motor × 2 for a straight bar, × 1 otherwise |
| `volumeLb` | the volume the trainer recorded (the sum over the raw recording's set activities); never weight × reps |
| `weightBasis` | what the row's own `weight` is: `per-motor`, `off-machine` or `unknown` |
| `repsPerSide` | for one-sided moves, the reps of each side as recorded, else `null` |

Movement groups and movement-history sessions get `units{weightBasis, accessory, twoSided, topPerMotorLb,
topDisplayedLb, volumeLb}` (top values skip warm-ups unless nothing else has a weight). Values
are rounded to 0.01. Nothing is guessed: missing parts stay `null`.

## Provenance

Answers that come with backend `X-Local-*` labels carry them as `provenance` (camelCased, ids masked), plus `frozen`
(an answer that no longer changes) and `estimated` (a model, not a measurement).

## Daily Lift

The backend keeps, per profile and calendar day, which custom workout is that day's Daily Lift
(`/local/companion/users/{nativeUserId}/daily-lift[/{date}]`). "Today" is the backend's calendar date; the window is
today − 1 … today + 14. Without those backend routes the daily-lift routes answer 501, except `validate`.

A plan:

```
{"title": "Upper strength",                 one line, 1-60 characters
 "description": "optional",                 up to 300 characters, no links
 "durationSec": 2700,                       optional, see "Modes and length"
 "blocks": [{"rounds": 4, "restSec": 30,    1-8 blocks, 1-5 rounds, rest 0-180 s
             "items": [{"movementId": "<movementId>", "reps": 8},          reps 1-30 or seconds 10-120 (one of them)
                       {"movementId": "<movementId>", "seconds": 40, "restSec": 30},
                       {"movementId": "<movementId>", "reps": 10,          optional modes:
                        "warmUpSet": true, "lastSet": "burnout",           first round a warm-up, last a burnout
                        "eccentric": true, "spotter": true}]}]}            on in every round
```

Rules checked here (all problems come back at once in `errors`):

- the shape: 1-8 blocks, 1-5 rounds, at most 60 working sets (warm-up sets count), reps 1-30 or seconds 10-120 (one of
  them), rest 0-180 s; unknown fields are refused; weights, weight percentages and the trainer's raw flags (`warmUp`,
  `burnout`, `dropSet`, `flex`, ...) are refused by name, with a pointer to the plan field that does the same where
  there is one (`warmUpSet`, `lastSet`);
- modes, see below;
- movements: in the catalog, not a generic placeholder, used on the machine, with rep counting (always), and, with
  `familiar_movements_only` (the default), already done by the profile with a recorded weight, so the backend has a
  starting weight for it. Turning `familiar_movements_only` off drops only that last rule: plans may then use
  on-machine, rep-counted movements the profile has never done, and the backend picks their first load on its own;
- text: the title is one line, the description and `provenance.rationale` at most 300 characters; no control,
  invisible (format), surrogate or line/paragraph-separator characters (the description may hold line breaks), no web
  addresses and no `scheme:` links such as `javascript:`, `data:`, `mailto:` or `tel:`;
- the block setup rule of the profile's settings (after every rule above passes): with `same`, every movement of a
  block uses the same gear (`accessory`), arm height and arm angle; with `same_gear`, the same gear; `any` has no
  rule. A movement whose catalog entry has no arm position (or no gear, for `same_gear`) must be alone in its block.
  Each problem names the block, its movements and their setups, for example `blocks[1]: block setup "same" means one
  gear and arm position per block, but this block mixes A (Handles, arm height low, arm angle low); B (Rope, arm
  height high, arm angle high); split it into blocks of one setup each`. A refused plan costs no write budget.

The backend's Daily Lift routes check again, on their own (POST and PUT): the Custom type with no tags, no estimated
volume and no recovery weight; only known set fields; every set at 100 % (a warm-up set at 60 %) with only the modes below
and no resistance level or progressive type; block, round and repetition numbering with 1-5 rounds (the same within a block); rest sets
of 0-180 s with no side; movements in its catalog; exactly one of reps (1-30) or seconds (10-120) per set; sides
(Both, or Left/Right for a two-sided movement); at least one movement, 1-8 blocks and at most 60 working sets. For a
new plan (POST) it also checks a one-line title of 1-60 characters without control characters, descriptions of at
most 300 characters without `scheme://` or `www.` links, every side Both, the fields a plan never sets (swap and model
fields, set texts) empty, and the duration against the range below; an existing workout
assigned with PUT gets only the first list. The movement rules (generic placeholders, on the machine, rep counting, recorded weight) and the
invisible-character and `scheme:` text rules are checked only here, so a client that writes to the backend directly
skips them.

Each accepted plan becomes an ordinary custom workout with a new id: `uuid5(NAMESPACE, "<nativeUserId>:<date>:<revision>")`
(`dailylift.NAMESPACE`). Sending the same plan again for the same date reuses its revision (a safe retry); a different
plan takes the next revision, so an id never changes content. If the backend already holds other content under an id
(409 "already used"), the next revision is tried. A day whose workout is in progress cannot be changed (the backend
answers 409; it is passed through). `status` in the list is `completed` when one of the newest 100 history rows ran
that workout.

A request with `If-None-Match: *` (POST or PUT) never replaces a different Daily Lift: when the date already holds
another workout the answer is 412 and nothing changes (sending the same plan or workout again stays a 200 no-op).
Tool clients that only fill empty days should send it; the phone, which replaces on purpose, does not. Daily Lift
writes for one profile run one at a time.

`/v1/status` reports `openWorkout: null` with `openWorkoutSource: "unavailable"` until the backend exposes an
open-workout flag. `null` means unknown, not idle: the backend refuses changes only to a day whose own assigned
workout is open, so a client that must never write during any workout has to treat `null` as "maybe busy" (the
workout MCP server refuses changes to today's Daily Lift then, unless it is told otherwise).

### Modes and length

`/v1/status` lists what plans may carry here in `companion.dailyLiftFeatures`: `"modes"` (unless `daily_lift.policy`
turns them off) and `"durationSec"`. If the backend refuses a plan, its reasons come back in `errors` and the write budget
is given back.

Mode fields of a plan item:

- `"warmUpSet": true`: the movement's first round is a warm-up set (warmUp on, weight percentage 60, so the trainer
  asks for 60 % of the working weight); its block needs at least 2 rounds; it counts as a working set (`warmUpSets` in
  the summary says how many);
- `"lastSet": "burnout"` or `"dropSet"`: the movement's last round gets that mode; a burnout set has no spotter
  (eccentric and chains stay), a drop set no other mode;
- `"eccentric"`, `"chains"`, `"spotter"`: on in every round (eccentric and chains not together).

The five machine modes (eccentric, chains, spotter, burnout, drop set) need an on-machine movement with standard
resistance (`onMachineInfo.resistanceType` `Standard`) whose catalog key for the mode (`eccentricDisabled`,
`chainsDisabled`, `spotterDisabled`, `burnoutDisabled`, `dropSetsDisabled`) is present and false; otherwise the plan
is refused, naming the movement (`/v1/movements` lists the disabled ones in `disabledModes`, and `planModes` exactly the machine modes a plan may set). The layout never puts
two of burnout, spotter and drop set on one set. `false` / `null` values are the same as leaving a field out, so such
a plan is the same plan.

`durationSec` is the length the trainer shows, for a client that knows how fast the person really lifts. It must lie
from the builder estimate − 60 s to the slow end + 60 s, where the builder estimate is 20 s per set plus 4 s per rep
(or the set's seconds) plus the rests, and the slow end is the same sum with 240 s per set, both rounded to the
minute; the workout's duration is `durationSec` rounded to the minute. The summary reports it as
`estimatedDurationSec`/`estimatedMin`, with the builder's own estimate in `builderEstimateSec`. Without it the
duration is the builder estimate. A different `durationSec` is a different plan (the next revision).

### Builder request (custom workouts)

`POST /v1/profiles/{p}/custom-workouts` takes `{title, description?, blocks[{rounds 1-10, restSec 0-600, items[
{movementId, reps 1-100 | seconds 5-600, restSec?, warmUp?, eccentric?, chains?, burnout?, spotter?, dropSet?}]}]}`.
The six mode booleans are on in every round, as the phone's builder sends them. There are also the per-round keys
`warmUpSet` (2+ rounds) and `lastSet` (`"burnout"` / `"dropSet"`) with the meaning above; neither may be combined with
`warmUp`, `burnout` or `dropSet` set for every round. Token
callers follow the plan rules (so their workouts may carry `durationSec`); other callers are not limited by them.

### Daily Lift settings

What a person picks for the model-made Daily Lift. One set per profile, stored in `state/daily-lift-settings.json`
(written atomically); a profile that stored nothing has the defaults, and a damaged file reads as the defaults.

| Setting | Values (default first) |
|---|---|
| `split` | `{"type": "auto"}` (no rotation: the planner balances recent training), `push_pull_legs` (push, pull, legs), `upper_lower` (upper, lower), `full_body` (full), `body_part` (chest, back, legs, shoulders, arms), or `custom` with `rotation`: 1 to 7 day types, each at most once |
| `goal` | `tonal` (follow the trainer profile's primary goal), `strength`, `muscle`, `endurance` (shown as "Calorie burn") |
| `length` | `{"source": "tonal"}` (the trainer profile's workout length) or `{"source": "custom", "minMinutes", "maxMinutes"}`, whole minutes 10 to 120 |
| `blockSetup` | `same` (one gear and arm position per block; `daily_lift.default_block_setup` may change this default), `same_gear`, `any` |

A PUT sends some of the four; the others keep their value. Sending the stored settings again is a no-op (200, no
budget used). Every PUT that passes validation writes an audit line (`action: daily-lift-settings`, the changed keys,
`saved` / `unchanged` / `refused-budget`), never the values. A changed setting counts against
`daily_lift.settings_writes_per_profile_per_day`, not against the plan budget. Unknown fields, a rotation for a fixed
split, a repeated day type, half a length or minimum above maximum are 400; a caller without write permission gets
403.

`effective` is what the settings mean on `date` (default: the backend's today; `?date=` must be inside the Daily Lift
window):

- `goal` and `goalSource`: the chosen goal (`settings`); with `tonal`, the trainer profile's primary goal mapped by
  its words (`tonal`): for example strength or power → `strength`; muscle, build or size → `muscle`; weight, fat,
  calorie, lean, endurance or tone → `endurance`; a name with none of these words → `muscle`. Without a trainer goal
  the goal is `muscle` (`default`). `tonalGoal` is the trainer goal's own name, or null.
- `minMinutes`, `maxMinutes`, `lengthSource`: the custom length (`settings`), the trainer profile's workout length
  (`tonal`), else `daily_lift.default_minutes` (`default`).
- `blockSetup`: the rule plan checks use for this profile.
- `nextDay`: null for `auto`; else `{type, label, muscleGroups, reason}` of the rotation's next day type.

Day types and their muscle groups (the catalog's own names): push = Chest, Shoulders, Triceps; pull = Back, Biceps,
Forearms; legs = Quads, Glutes, Hamstrings, Calves; upper = push + pull; lower = legs; full = every group; chest, back,
shoulders; arms = Biceps, Triceps, Forearms; core = Abs, Obliques. A movement belongs to a day type when its primary
muscle group (the first one the catalog lists) is one of the day's groups.

The next day: every completed workout of the 14 days before the date is read, and each working set counts once, for
the primary group of its movement (Abs and Obliques sets are left out unless the rotation has the core day). A workout
counts for every day type of the rotation that got at least 30% of its counted sets, and always for the one that got
the most. The next day is the day type whose last counting workout is the oldest; a day type with no workout in the 14
days is the oldest of all; ties go by the order of the rotation. After push on Monday, legs on Tuesday and pull on
Wednesday, the next day is push.

### Write budget

Every Daily Lift write (POST, PUT, DELETE) counts against `daily_lift.writes_per_profile_per_day` for that profile,
from any caller (the phone and tool clients share it), on the backend's calendar date. Custom-workout creates and
deletes count only for token callers; the phone's custom workouts are not budgeted. A write the backend refuses
outright (it answers 4xx, so nothing changed) and a request this companion refuses before writing (412, 400) cost
nothing; a write whose outcome is unknown (no answer, 5xx) keeps its unit. `/v1/status` shows `writeBudget{date,
limit, used, remaining}` per profile. The count lives in `state/write-budget.json` of this companion.

## Logs and audit

The request log has the method, the path with profile keys, ids and dates masked (`/v1/profiles/:p/activities/:id`),
the status and the time taken; never a query, a header, a body or a token. `state/writes.jsonl` has one line per
write: `{at, action, by, via, profile, date?, revision?, workoutRef (sha256 of the id, 12 hex), sets?, result?}`.
Daily Lift writes send the caller's name (letters, digits, space and `._@-`, at most 64) to the backend in
`X-Local-Requested-By`, which the backend stores as the assignment's `requestedBy`.
