#!/usr/bin/env python3
"""Writes movements.json from the table below. The list, the ids, the texts and the muscle values are our own.

Columns: key | name | figure | region | push or pull | stance | accessory | sides | height | arm | muscles (3 main, 2 helps, 1 a little) | level | with | how
  sides   both = both cables together, one = one side after the other, alt = left and right in turn, none = no cable
  height  low, mid, high: where the arms sit on their rails.   arm  down, flat, up: where they point.
  A number after a time movement's level (t30) is a sensible time in seconds."""
import json
import uuid
from pathlib import Path

SPACE = uuid.UUID('6f1c3c52-5f0e-4f0b-9a35-1d2a6f3b7c10')     # our own; a movement keeps its id as long as its key stays
ROWS = '''
bench-press | Bench Press | lying-press | upper | push | lying | Handles | both | low | flat | Chest 3, Triceps 2, Shoulders 1 | 1 | Bench | Lie on the bench with the handles beside your chest. Press straight up until your arms are long, then lower until your elbows are level with the bench.
bar-bench-press | Bar Bench Press | lying-press | upper | push | lying | StraightBar | both | low | flat | Chest 3, Triceps 2, Shoulders 1 | 1 | Bench | Lie on the bench, hands a little wider than your shoulders. Press the bar up over your chest and bring it back down with control.
chest-fly | Lying Chest Fly | lying-fly | upper | push | lying | Handles | both | low | flat | Chest 3, Shoulders 1 | 2 | Bench | Start with long arms over your chest and a small bend in the elbows. Open wide until you feel your chest, then hug the handles back together.
standing-press | Standing Chest Press | standing-press | upper | push | split | Handles | both | mid | flat | Chest 3, Triceps 2, Shoulders 1, Abs 1 | 1 | | Face away from the trainer, one foot in front. Press both handles forward from your ribs until your arms are long and come back slowly.
one-arm-press | Single-Arm Chest Press | standing-press | upper | push | split | Handles | one | mid | flat | Chest 3, Triceps 2, Obliques 2 | 2 | | Face away from the trainer in a split stance. Press one handle forward and keep your hips and chest square.
standing-fly | Standing Fly | standing-fly | upper | push | split | Handles | both | mid | flat | Chest 3, Shoulders 1 | 2 | | Face away from the trainer with your arms open and soft at the elbows. Sweep the handles together in front of your chest.
overhead-press | Standing Shoulder Press | overhead-press | upper | push | standing | Handles | both | low | flat | Shoulders 3, Triceps 2, Abs 1 | 2 | | Hold the handles at your shoulders and brace your belly. Press up until your arms are beside your ears, then lower to your shoulders.
seated-press | Seated Shoulder Press | overhead-press | upper | push | seated | Handles | both | low | flat | Shoulders 3, Triceps 2 | 1 | Bench | Sit tall on the bench with the handles at your shoulders. Press up without leaning back and lower with control.
bar-overhead-press | Bar Shoulder Press | overhead-press | upper | push | standing | StraightBar | both | low | flat | Shoulders 3, Triceps 2, Abs 1 | 2 | | Rest the bar at your collarbones. Press it up close to your face and finish with your head between your arms.
lateral-raise | Lateral Raise | lateral-raise | upper | push | standing | Handles | one | low | flat | Shoulders 3 | 1 | | Stand sideways to the trainer with the handle by your thigh. Raise your arm out to the side to shoulder height and lower slowly.
front-raise | Front Raise | front-raise | upper | push | standing | Handles | alt | low | flat | Shoulders 3, Chest 1 | 1 | | Face away from the trainer and let your arms hang. Raise one long arm in front of you to shoulder height, lower it and change sides.
pressdown | Triceps Pressdown | pressdown | upper | push | standing | Rope | both | high | down | Triceps 3 | 1 | | Tuck your elbows into your sides. Push the rope down until your arms are long and let it rise to the height of your elbows.
overhead-extension | Overhead Triceps Extension | overhead-extension | upper | push | split | Rope | both | low | flat | Triceps 3, Abs 1 | 2 | | Face away, hold the rope behind your neck and point your elbows up. Stretch your arms and keep your elbows still.
skull-crusher | Lying Triceps Extension | lying-extension | upper | push | lying | StraightBar | both | low | flat | Triceps 3 | 2 | Bench | Lie down with the bar over your shoulders. Bend only your elbows until the bar is near your forehead, then stretch your arms again.
push-up | Push-Up | push-up | upper | push | plank | | none | | | Chest 3, Triceps 2, Abs 1 | 1 | Mat | Hands under your shoulders, body in one line. Lower your chest to the floor and push it away.
seated-row | Seated Row | seated-row | upper | pull | seated | Handles | both | low | flat | Back 3, Biceps 2 | 1 | Mat | Sit tall facing the trainer with soft knees. Pull the handles to your ribs, squeeze your shoulder blades and reach forward again.
bent-row | Bent-Over Row | bent-row | upper | pull | hinge | StraightBar | both | low | flat | Back 3, Biceps 2, Hamstrings 1 | 2 | | Fold at your hips with a long back. Pull the bar to your belly and lower it until your arms are long.
one-arm-row | Single-Arm Row | bent-row | upper | pull | split | Handles | one | low | flat | Back 3, Biceps 2, Obliques 1 | 1 | | Lean forward in a split stance. Pull the handle to your hip, elbow close to your side, and don't let your chest turn.
standing-row | Standing Row | standing-row | upper | pull | standing | Handles | both | mid | flat | Back 3, Biceps 2 | 1 | | Face the trainer with soft knees. Pull both handles to your ribs without leaning back.
lat-pulldown | Kneeling Pulldown | pulldown | upper | pull | kneeling | StraightBar | both | high | down | Back 3, Biceps 2 | 1 | Mat | Kneel facing the trainer with your arms up. Pull the bar to your collarbones and let it rise until your arms are long.
alt-pulldown | Alternating Pulldown | pulldown | upper | pull | kneeling | Handles | alt | high | down | Back 3, Biceps 2, Abs 1 | 2 | Mat | Kneel facing the trainer with both arms up. Pull one elbow down to your side, return and change sides.
straight-arm-pulldown | Straight-Arm Pulldown | straight-arm | upper | pull | standing | StraightBar | both | high | down | Back 3, Triceps 1, Abs 1 | 2 | | Lean forward a little with long arms. Sweep the bar down to your thighs without bending your elbows.
face-pull | Face Pull | face-pull | upper | pull | standing | Rope | both | high | flat | Shoulders 3, Back 2 | 1 | | Pull the rope toward your forehead with your elbows high and your hands apart, then reach forward slowly.
reverse-fly | Reverse Fly | reverse-fly | upper | pull | standing | Handles | both | mid | flat | Shoulders 3, Back 2 | 2 | | Face the trainer and hold the opposite cables. Open your arms wide until they're level with your shoulders.
upright-row | Upright Row | upright-row | upper | pull | standing | StraightBar | both | low | flat | Shoulders 3, Back 1, Biceps 1 | 2 | | Hold the bar at your thighs. Lead with your elbows and draw it up to the bottom of your chest.
shrug | Shrug | shrug | upper | pull | standing | StraightBar | both | low | flat | Back 3, Forearms 2 | 1 | | Stand tall with the bar at your thighs. Lift your shoulders toward your ears, pause and let them sink.
biceps-curl | Biceps Curl | curl | upper | pull | standing | Handles | both | low | flat | Biceps 3, Forearms 1 | 1 | | Keep your elbows at your sides and your palms up. Curl the handles to your shoulders and lower all the way.
alt-curl | Alternating Curl | curl | upper | pull | standing | Handles | alt | low | flat | Biceps 3, Forearms 1 | 1 | | Curl one handle to your shoulder while the other arm stays long, then change sides.
bar-curl | Bar Curl | curl | upper | pull | standing | StraightBar | both | low | flat | Biceps 3, Forearms 1 | 1 | | Hold the bar with your palms up. Curl it to your chest without swinging and lower until your arms are long.
hammer-curl | Rope Hammer Curl | curl | upper | pull | standing | Rope | both | low | flat | Biceps 3, Forearms 2 | 1 | | Hold the rope with your thumbs up. Curl it to your shoulders with your elbows still.
goblet-squat | Goblet Squat | goblet-squat | lower | push | standing | Rope | both | low | flat | Quads 3, Glutes 2, Abs 1 | 1 | | Hold the rope at your chest, feet a little wider than your hips. Sit down between your knees and stand tall.
front-squat | Front Squat | front-squat | lower | push | standing | StraightBar | both | low | flat | Quads 3, Glutes 2, Abs 1 | 2 | | Rest the bar on the front of your shoulders with high elbows. Sit down, keep your chest up and drive through your feet.
sumo-squat | Wide Squat | goblet-squat | lower | push | wide | Rope | both | low | flat | Glutes 3, Quads 2, Hamstrings 1 | 1 | | Stand wide with your toes out and the rope between your legs. Lower your hips straight down and stand up.
split-squat | Split Squat | split-squat | lower | push | split | Handles | one | low | flat | Quads 3, Glutes 2 | 2 | | One foot in front, one behind. Sink straight down until your rear knee almost touches the floor, then push up through your front foot.
reverse-lunge | Reverse Lunge | split-squat | lower | push | standing | Handles | alt | low | flat | Quads 3, Glutes 3, Hamstrings 1 | 2 | | Step back and lower until both knees are bent, push back to standing and change legs.
lateral-lunge | Side Lunge | side-lunge | lower | push | wide | Handles | one | low | flat | Glutes 3, Quads 2 | 2 | | Step wide to one side and sit back into that hip. Keep the other leg long and push back up.
deadlift | Bar Deadlift | deadlift | lower | pull | standing | StraightBar | both | low | flat | Hamstrings 3, Glutes 3, Back 2 | 2 | | Stand close with the bar at your shins and a long back. Push the floor away and finish tall.
romanian-deadlift | Romanian Deadlift | hinge | lower | pull | standing | StraightBar | both | low | flat | Hamstrings 3, Glutes 2, Back 1 | 2 | | Start tall with soft knees. Push your hips back and slide the bar down your thighs, then bring your hips forward.
single-leg-deadlift | Single-Leg Deadlift | single-leg-hinge | lower | pull | one-leg | Handles | one | low | flat | Hamstrings 3, Glutes 3, Abs 1 | 3 | | Stand on one leg with a soft knee. Tip forward while the other leg reaches back, then stand up.
hip-thrust | Hip Thrust | hip-thrust | lower | push | seated | StraightBar | both | low | flat | Glutes 3, Hamstrings 2 | 2 | Bench | Shoulders on the bench, bar over your hips. Lift your hips until your body is flat like a table and lower slowly.
glute-bridge | Glute Bridge | bridge | lower | push | lying | StraightBar | both | low | flat | Glutes 3, Hamstrings 2 | 1 | Mat | Lie on your back with bent knees and the bar over your hips. Lift your hips and squeeze at the top.
pull-through | Pull-Through | hinge | lower | pull | standing | Rope | both | low | flat | Glutes 3, Hamstrings 2 | 1 | | Face away with the rope between your legs. Push your hips back, then snap them forward to stand tall.
calf-raise | Calf Raise | calf-raise | lower | push | standing | StraightBar | both | low | flat | Calves 3 | 1 | | Hold the bar at your thighs. Rise onto your toes, pause and lower your heels slowly.
leg-curl | Lying Leg Curl | leg-curl | lower | pull | prone | AnkleStraps | both | low | flat | Hamstrings 3, Calves 1 | 1 | Mat | Lie face down with the straps on your ankles. Bend your knees and bring your heels toward you.
leg-extension | Seated Leg Extension | leg-extension | lower | push | seated | AnkleStraps | both | low | flat | Quads 3 | 1 | Bench | Sit facing away with the straps on your ankles. Stretch your knees until your legs are long and lower slowly.
kickback | Glute Kickback | kickback | lower | push | one-leg | AnkleStraps | one | low | flat | Glutes 3, Hamstrings 1 | 1 | | Face the trainer and hold on lightly. Press one leg back without arching your back.
hip-abduction | Standing Leg Raise Out | leg-out | lower | push | one-leg | AnkleStraps | one | low | flat | Glutes 3 | 1 | | Stand sideways with the strap on your outer ankle. Lift that leg out to the side and lower slowly.
pallof-press | Pallof Press | pallof | core | push | standing | Handles | one | mid | flat | Obliques 3, Abs 2 | 1 | | Stand sideways and hold the handle at your chest with both hands. Press it forward and don't let the cable turn you.
high-chop | High-to-Low Chop | chop-down | core | pull | standing | Handles | one | high | down | Obliques 3, Abs 2, Shoulders 1 | 2 | | Stand sideways with both hands up at the handle. Pull it across your body to your far hip and turn through your back foot.
low-lift | Low-to-High Lift | chop-up | core | push | standing | Handles | one | low | flat | Obliques 3, Abs 2, Shoulders 1 | 2 | | Stand sideways with both hands low at the handle. Bring it across your body and up over your far shoulder.
rotation | Standing Rotation | rotation | core | push | standing | Handles | one | mid | flat | Obliques 3, Abs 1 | 1 | | Stand sideways, long arms at chest height. Turn your chest away from the trainer and come back slowly.
kneeling-crunch | Kneeling Crunch | kneeling-crunch | core | pull | kneeling | Rope | both | high | down | Abs 3 | 1 | Mat | Kneel facing the trainer with the rope beside your head. Curl your ribs toward your hips and come up slowly.
squat | Bodyweight Squat | squat | lower | push | standing | | none | | | Quads 3, Glutes 2 | 1 | | Feet a little wider than your hips. Sit down and back with your chest up, then stand tall.
plank | Plank | plank | core | push | plank | | none | | | Abs 3, Shoulders 1 | 1 t30 | Mat | Forearms under your shoulders, body in one line. Squeeze your belly and breathe.
side-plank | Side Plank | side-plank | core | push | side | | none | | | Obliques 3, Abs 1 | 2 t20 | Mat | Prop yourself on one forearm and lift your hips until your body is one line. Change sides next time.
dead-bug | Dead Bug | dead-bug | core | push | lying | | none | | | Abs 3 | 1 t30 | Mat | Lie on your back, arms and knees up. Lower the opposite arm and leg, keep your back flat and change sides.
bird-dog | Bird Dog | bird-dog | core | push | all-fours | | none | | | Abs 2, Back 2, Glutes 1 | 1 t30 | Mat | On hands and knees, reach one arm forward and the opposite leg back. Hold for a breath and change sides.
crunch | Crunch | crunch | core | push | lying | | none | | | Abs 3 | 1 t30 | Mat | Lie on your back with bent knees. Curl your shoulders off the floor and lower slowly.
bicycle | Bicycle Crunch | bicycle | core | push | lying | | none | | | Abs 3, Obliques 2 | 2 t30 | Mat | Bring one elbow toward the opposite knee while the other leg stretches out, then change sides.
mountain-climber | Mountain Climber | mountain-climber | core | push | plank | | none | | | Abs 3, Shoulders 1, Quads 1 | 2 t30 | Mat | From a high plank, drive one knee to your chest, then the other, at a steady pace.
jumping-jack | Jumping Jack | jumping-jack | lower | push | standing | | none | | | Calves 1, Shoulders 1 | 1 t30 | | Jump your feet wide as your arms swing up, then jump back together. Easy pace to warm up.
hip-opener | Kneeling Hip Stretch | hip-stretch | lower | push | kneeling | | none | | | Quads 1, Glutes 1 | 1 t30 | Mat | Kneel on one knee and shift your hips forward until you feel the front of your hip. Breathe and change sides next time.
cat-cow | Cat and Cow | cat-cow | core | push | all-fours | | none | | | Back 1, Abs 1 | 1 t30 | Mat | On hands and knees, round your back up as you breathe out and let it sink as you breathe in.
'''
MUSCLES = ('Back', 'Forearms', 'Shoulders', 'Triceps', 'Chest', 'Biceps', 'Abs', 'Obliques', 'Quads', 'Glutes', 'Hamstrings', 'Calves')
FIELDS = ('key', 'name', 'figure', 'region', 'direction', 'stance', 'accessory', 'sides', 'height', 'arm')


def movements():
    seen = set()
    for line in ROWS.strip().splitlines():
        cell = [c.strip() for c in line.split('|')]
        assert len(cell) == 14, line
        m = {'id': str(uuid.uuid5(SPACE, 'movement/' + cell[0])), **dict(zip(FIELDS, cell))}
        m['muscles'] = {n: int(v) for n, v in (x.rsplit(' ', 1) for x in cell[10].split(', '))}
        level, _, seconds = cell[11].partition(' t')
        m.update(level=int(level), seconds=int(seconds) if seconds else None, needs=cell[12] or None, how=cell[13])
        assert set(m['muscles']) <= set(MUSCLES) and m['level'] in (1, 2, 3) and m['region'] in ('upper', 'lower', 'core')
        assert m['sides'] in ('both', 'one', 'alt', 'none') and (m['sides'] == 'none') == (not m['accessory'])
        assert not {m['key'], m['name']} & seen, line
        seen |= {m['key'], m['name']}
        yield m


if __name__ == '__main__':
    rows = list(movements())
    text = json.dumps({'version': 1, 'movements': rows}, indent=1, ensure_ascii=False) + '\n'
    Path(__file__).with_name('movements.json').write_text(text, encoding='utf-8')
    print(len(rows), 'movements,', len({m['figure'] for m in rows}), 'figures')
