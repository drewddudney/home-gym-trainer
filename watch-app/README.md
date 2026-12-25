# The watch app

An optional app for the Apple Watch. It links to the trainer over Bluetooth, without a phone in between and without pairing.

> [!CAUTION]
> **The watch can turn the weight on.** Read [SAFETY.md](../SAFETY.md) first. Stand where you can see the trainer's screen, and
> look that nobody else has the cables in their hands.

**Not tried yet:** this app was cut out of a larger one that we lift with. This version has been built, its messages are
tested against the trainer app's, and its pages have been looked at in the watch simulator with made-up data. It has not yet
run on a watch or with a trainer. Begin with the lowest weight.

## What it does

- **Weight:** the movement and its weight. Change it with − and + or the Digital Crown between sets, turn it on and off. Below
  it your heart rate, or the time left of your rest.
- **Controls** (swipe right): pause, skip, back, end, Water Lock.
- **Music** (swipe left): the trainer's player. When it isn't playing, what plays on your phone or watch.
- **Taps** on your wrist for the last two reps or seconds of a set, and a longer one when it's done.
- **Heart rate** goes to the trainer about once a second, active calories every ten seconds.
- **Apple Health:** your lift is saved as a strength workout if you allow it. It starts, pauses and ends with your workout on the
  trainer.

When two people train, each has their own watch. The weight belongs to the one whose set it is; weight off and pause always work
for both.

It never turns weight on by itself. One tap counts for one picture of the trainer that is less than two seconds old, and
is never sent again: if the link drops or the trainer says no, you tap again. The trainer decides, not the watch.

## What you need

- a Mac with Xcode 27 or newer. An older one may do, but we haven't tried it
- an Apple Watch with watchOS 10 or newer, and the iPhone it is paired with to install the app
- an Apple Account. With a free one the app stops working after 7 days and has to be installed again; with a paid
  developer account it lasts a year
- a trainer with the Home Gym app and Bluetooth on, see [docs/TRAINER.md](../docs/TRAINER.md)

There is no download and no App Store version. You build it for your own watch.

## Install it

1. Connect the iPhone to the Mac with a cable and trust the Mac. Keep the watch on your wrist, unlocked.
2. Open `watch-app/HomeGymWatch.xcodeproj` in Xcode.
3. **Xcode → Settings → Apple Accounts:** add your account.
4. Click the project at the top left, then the target **HomeGym**, then **Signing & Capabilities**. Choose your **Team** and change
   the **Bundle Identifier** from `org.homegym.watch` to one of your own, such as `org.example.yourname.gym`.
5. Choose your watch at the top of the window. Is it missing, or does Xcode ask for Developer Mode? Turn that on in **Settings →
   Privacy & Security → Developer Mode**, on the iPhone and on the watch.
6. Press **Run**. The first time takes several minutes. If the watch doesn't trust the developer, allow it in **Settings → General →
   VPN & Device Management**.
7. Open **Home Gym** on the watch. Allow Bluetooth and Health.

Without Health the controls work, but there is no heart rate and nothing is saved. watchOS then also puts the app to
sleep when you lower your arm, and the link drops until you look at it again.

After 7 days with a free account: connect the iPhone and press **Run** again. Your settings stay.

## Whose watch is it?

The trainer has two places for watches, and the server knows who has them. On the computer with the server:

    python3 server/manage_gym.py --data ~/home-gym-data slots --trainer Alex Sam

Alex now has the first place and Sam the second. On Alex's watch choose **Watch 1**, on Sam's **Watch 2**. The app asks when it is opened
for the first time; later you find it behind the gear at the top left. A dash leaves a place empty: `slots --trainer Sam -`.

A wrong choice sends your heart rate to the other person and gives you their turn at the weight. To check it, open **Bluetooth** in the
trainer's controls (the small line at the top of its screen): each watch is listed with its person.

## Using it

Open the app on the watch before you begin. It starts with your workout on the trainer. Nothing can wake it when it's closed, but you
can open it in the middle of a workout too. **Start lift** starts it by hand.

**End** asks first, ends your workout on the trainer as well, and keeps your sets there. A partner goes on. A workout that somebody
forgot ends after four hours.

When the link drops, the lift goes on and the watch looks for the trainer by itself. **Reconnect to trainer** starts that over. What the
link is doing is in the Mac's Console app under the category `link`.

**The trainer holds three Bluetooth links at most.** During a workout it therefore ends the links of phones that only listen, and
once the watches of everybody who lifts are linked, no other device can find it. When a watch drops out, it can be found again at once.

## For developers

| Part | What it is |
| --- | --- |
| `App/` | The app: SwiftUI, HealthKit and CoreBluetooth, no other packages |
| `LiftCore/` | A Swift package with everything that can be tested on a Mac: the messages, one-time weight on, the rest, when a lift ends |
| `tools/make_icon.py` | Draws the icon |

    cd watch-app/LiftCore && swift test
    xcodebuild -project watch-app/HomeGymWatch.xcodeproj -scheme HomeGym -destination 'generic/platform=watchOS Simulator' build

The messages are described in `LiftCore/Sources/LiftCore/TrainerLinkProtocol.swift`. The other end is `WatchPackets.java` in the trainer
app. Both are tested against the same file, `trainer-app/app/src/test/resources/watch.json`, so change both or neither.
`trainer-app/tools/make_test_data.py` writes that file.

In the simulator there is no Bluetooth. A debug build shows any page with made-up data when it's started with `-demo` and one of
`place`, `home`, `settings`, `off`, `on`, `rest`, `partner`, `reconnect`, `controls`, `music` or `summary`.

`TrainerLink.swift` (Bluetooth), `TrainerControls.swift` (buttons and crown) and `LiftWorkout.swift` (Health) have no tests of their own.
