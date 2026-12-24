# Movements, starter workouts and programs

Every new household begins with 63 movements, eight short workouts and three programs. The lists are in `starter/`, in words. The
server turns the words into the numbers the trainer and the app work with (`server/gym/starter.py`).

## How weight behaves in these movements

Nobody has measured these movements on your trainer. So wherever a setting decides how the weight behaves, the careful
value was taken. The dial on the trainer always has the last word.

| Setting | Value | Why |
| --- | --- | --- |
| Weight type | normal: the same weight up and down | What people expect, and the easiest to stop |
| First weight | none is suggested | A movement without history starts at the lowest weight of the app. You turn it up yourself |
| Eccentric, chains, smart flex | off for every movement | They add weight on top of what the dial says |
| Speed limit and hold modes | off for every movement | They need a tested range of motion |
| Weight that changes along the way | off | The same reason |
| Spotter | allowed | It only takes weight away when you slow down |
| Burnout and drop sets | only for movements of level 1 | They only take weight away, but they take you to your limit. That belongs in movements that are easy to stop |
| Weight goes off by itself | always on | No movement turns this off |
| Both cables together or one at a time | from the column "sides" | With one side at a time the app counts and saves each side |
| Where a repetition begins | near the trainer. For squats, hinges, lunges, lying flies and lying triceps extensions it begins with long cables | This tells the counter which way is the first half. It never turns weight on or off |
| Counting | off for movements by time and without a cable | There is nothing to count |

Want eccentric or chains for a movement you know well? Change `_machine` in `server/gym/starter.py` for your own server.
Please don't send that as a change for everybody.

## Where the arms go

The trainer has numbered positions. Our words mean these:

| Word | Height, 1 (floor) to 9 (top) | Word | Arm angle, 2 (down) to 6 (up) |
| --- | --- | --- | --- |
| low | 1 | down | 2 |
| mid | 5 | flat | 4 |
| high | 9 | up | 6 |

They are a place to begin. If another position fits you better, use it: nothing in the app depends on it. How far the
arms are turned to the side isn't in the list.

## Add a movement

Add one line to the table in `starter/build.py`. The columns are explained at its top. Then:

    python3 starter/build.py        # writes starter/movements.json
    python3 starter/assets.py       # writes what the app carries: muscles and drawings

Restart the server, and everybody has it. For the muscles and the drawing, build the app again.

- Write the name and the text yourself. Don't take them from an app, a website or a video.
- The first column is the key. The id is made from it, so never change the key of a movement somebody has used: their
  history would no longer find it. The name can change at any time.
- `level` 1 also allows burnout and drop sets. When you aren't sure, take 2.
- Look at the drawings that exist (the column "figure") before you ask for a new one.

## Starter workouts

They are in `starter/workouts.json`: rounds, rest in seconds, and movements by their key. No weights. Everybody gets a
copy, as ordinary workouts of their own. They can start, change and delete them. A workout you add to the file is
offered to everybody once. A change to an old one reaches only people who are added later, and deleted stays deleted.

## Programs

They are in `starter/programs.json`. A program is a list of starter workouts, one for each day of a week, repeated for some
weeks. It has no dates: the next workout waits until you lift it. A week can say how it differs from the starter workout:

| Week | Meaning |
| --- | --- |
| `{}` | just as the starter workout is |
| `{"reps": 2}` | two more repetitions in every set. Exercises held for a time stay as they are |
| `{"rounds": 1}` | one more round of every block. `-1` is one less, but never none |

No weights here either: the weight you start with comes from your own last sets, like in every other workout.

Add your own at the end of the list, with a new key, and restart the server. Don't change the key, the days or the number of
weeks of a program somebody is in, or their place in it no longer fits. A program follows `workouts.json`, not the copy
somebody has changed for themselves.
