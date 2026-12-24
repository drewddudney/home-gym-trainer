# Home Gym on a trainer

> [!CAUTION]
> **The app runs on one real trainer, ours.** It got there by the same four stages, but with our older tools. The tool described here,
> `commission.py`, is new and has not been used on a real trainer yet. Another
> unit, another motor board or another version of its software can behave differently, and then the weight can come on
> when it shouldn't, or stay on. Read [SAFETY.md](../SAFETY.md) first. Try everything on an emulator before
> ([TRY_IT.md](TRY_IT.md)). You do this at your own risk.

The app starts read-only and gets three more stages, one after the other. Each is a build of its own. The tool
`trainer-app/tools/commission.py` builds and installs a stage only when the one before it was checked by you, on this trainer, with this
installation. There is no switch to jump over a stage.

| Stage | What the app may do | What you check |
| --- | --- | --- |
| `watch` | Only reads. The most it sends is a question for the board's version. | The numbers on the screen are the ones of the machine. |
| `neutral` | Also puts the setting to 5 lb. Never turns weight on. No workouts yet. | Five pounds are set and the weight stays off. |
| `trial` | Turns weight on, 5 lb per arm at most. | Weight on and off, and every way it has to go off by itself. |
| `full` | Everything. A new installation still starts with a limit of 5 lb, which you raise yourself. | More weight, step by step. |

## What you need

- **A first Tonal ("Tonal 1")**, the one with Android 6 (`mt8163`). Not a Tonal 2. It has to come with the motor service `com.riptlabs.mcb.service` and the motor board `500-0102` with
  firmware `5.2.18.0`. The tool and the app check this and refuse everything else. If yours is different, please stop here: the
  messages to the motor may mean something else on it.
- **Root on the trainer**, with `su -c "command"` working from `adb shell`. How to get it isn't part of this project. Make a full backup of
  the trainer first, and try to put it back.
- **The maker's own app stays installed.** It's your way back. The tool only switches it off and on.
- A computer with a USB cable to the trainer, Python 3.11 or newer, JDK 17 and the Android SDK with its build tools (`ANDROID_HOME` set).
- The household server, made for this trainer: `python3 server/setup_server.py ... --trainer-serial SERIAL`, with the serial that
  `adb shell getprop ro.serialno` prints. See [HOUSEHOLD.md](HOUSEHOLD.md).
- A second person for the checks with weight, who stands at the plug.

## 1. A signing key of your own

Android takes updates only from the same key, and the proofs belong to this key. Keep the file and its password; without them you start
again with `watch`.

    keytool -genkeypair -keystore ~/home-gym.jks -alias homegym -keyalg RSA -keysize 3072 -validity 20000

## 2. Tell the project which trainer it is

Look at the motor service yourself first. The app will work with exactly this file and lock when it changes.

    adb shell pm path com.riptlabs.mcb.service           # package:/the/path.apk
    adb pull /the/path.apk motor-service.apk
    shasum -a 256 motor-service.apk

    cd trainer-app
    python3 tools/commission.py pair --motor-sha THE_SHA256 --owner-approved

This makes `trainer-app/trainer.json`. It holds hashes of the serial number and of the motor service, your signing key's fingerprint, the stage and
two ports. Git ignores it. Don't publish it, and don't write the hashes in by hand.

| Setting | Meaning |
| --- | --- |
| `stage` | What the next build is: `watch`, `neutral`, `trial` or `full` |
| `serverPort` | The port of the household server, usually 8744. The same number on the trainer and on the server |
| `musicPort` | The port of the optional music part, usually 8758 |
| `otherApps` | Package names of other training apps you've put on this trainer. While one of them is switched on, Home Gym doesn't touch the motor |

The debug build always stays read-only on a trainer, whatever the file says. It has tools that make the app crash and hang.

## 3. The way to the server

The app talks to `127.0.0.1:8744` on the trainer itself, and a private way has to lead from there to the server. The simplest one, while the USB
cable is connected to the computer with the server:

    adb reverse tcp:8744 tcp:8744

For every day you want a tunnel without a cable: see step 3 of [HOUSEHOLD.md](HOUSEHOLD.md#3-connect-the-trainer). **Never open the port to your network or
the internet: it has no password.** Without a server the app keeps workouts on the trainer and sends them later.

## 4. One round for each stage

**Build and sign.** Android Studio can do this too, but it has to be the release build.

    ./gradlew :app:assembleRelease
    zipalign -f 4 app/build/outputs/apk/release/app-release-unsigned.apk home-gym-aligned.apk
    apksigner sign --ks ~/home-gym.jks --out home-gym-watch.apk home-gym-aligned.apk
    python3 tools/commission.py signer --apk home-gym-watch.apk        # only once, with the first one

**Install.** Nobody at the trainer, handles on the arms, no workout open, the maker's app switched off:

    adb shell su -c '"pm disable-user --user 0 com.tonal.apps.machineclient2.beta"'
    python3 tools/commission.py install --apk home-gym-watch.apk --owner-approved

The very first time also give the app its two permissions, for brightness and sleep time and for the names of the Wi-Fi networks nearby:

    adb shell appops set app.homegym WRITE_SETTINGS allow
    adb shell pm grant app.homegym android.permission.ACCESS_COARSE_LOCATION

**Check**, with the list of this stage below.

**Say that it passed.** Handles on the arms, weight off. The tool asks the app for a fresh reading; when that doesn't say "weight off, handles
docked", there is no proof.

    python3 tools/commission.py attest --apk home-gym-watch.apk --firmware 5.2.18.0 --supervised-pass --owner-approved

The firmware: hold **HOME GYM** on the first page, then **Sensor monitor**, **Open monitor**, **Check link**. "FRESH BOARD INFO" means that the board
is the one this app knows. "FIRMWARE CHANGED" means that it is another one: stop there.

**Next stage.** Change `"stage"` in `trainer.json`, build, sign, install, check. Without the proof the build itself stops and names the missing one.
Don't uninstall in between: a new installation is a new beginning, and old proofs don't count for it.

## 5. What to check

The whole time: the plug within reach, beside the arms and not in front of them, no children, no pets, no bar on the first day.

**Stop for the day** when the pull isn't what the screen says or goes on for more than two seconds after "off", at a jerk, a grinding noise or a
smell, when a red page says "Weight may still be on", or when the screen stands still. Press the button on a handle, let the handles go back slowly.
Still pulling? Pull the plug.

**watch**
1. Open the sensor monitor. It says that the handles are docked and the weight is off. Pull a handle out a little: the numbers follow at once.
2. **Check link** says "FRESH BOARD INFO".
3. Leave it open for ten minutes. The numbers keep moving, and there's no message about a lost connection.

**neutral**
1. Stay on the home page of a person for five minutes. The weight stays off, and the controls (the small line at the top of the screen) show no
   trouble with the trainer.
2. Press the button on a handle. If the trainer turns weight on, the app takes it off again at once.
3. `attest` also checks that the trainer really holds the 5 lb.

**trial**, with nobody holding anything until the last step
1. Handles on the arms. Weight on with the dial, count to five, weight off. Five times.
2. Weight on, then pause, end the workout, sleep. Each time the weight goes off first.
3. Weight on, then end only the app: `adb shell su -c '"kill -9 PID"'` with the PID that `adb shell ps` shows for `app.homegym`, not the one of
   `app.homegym:guard`. That second process has to take the weight off within about two seconds. Should both ever end at the same moment,
   nothing of ours is left to do it. Then only the button on the handle and the plug help.
4. Now with one handle held close to the arm: weight on, pull a little, off with the dial. Then off with the button on the handle.
   At 5 lb you hardly feel a difference, because the cable always pulls about that much. That is normal.

**full**
1. The weight limit still says 5 lb. Raise it to 10 and later to 25 lb: hold **HOME GYM** on the first page. Repeat the last step of `trial` at 10 lb.
   Now the pull has to be clear, and gone at once.
2. Slow repetitions for more than a minute. The count is right, and the weight stays on without a message.
3. The spotter, then each weight mode, one light set each, before anybody uses it with real weight.
4. A light set with the bar. Tilt it slowly in the last repetition: the weight goes off.
5. Two people with clearly different weights, one set each. Each time the right name, and the right pull.

Only then choose "No limit".

## 6. Going back, and coming again

    python3 tools/commission.py back  --owner-approved        # weight proven off, Home Gym off, the maker's app on
    python3 tools/commission.py forth --owner-approved        # the other way round

Never have both switched on. If Home Gym doesn't answer any more, the weight is off and the handles are on the arms: `back --unseen`. If even
that fails, this is all it does:

    adb shell su -c '"pm disable-user --user 0 app.homegym; pm enable com.tonal.apps.machineclient2.beta"'

A later version of the app is an update of `full`: raise `versionCode`, build, sign, `install`, and start again with a light set.

## 7. Optional: sleep, restart and the start by itself

An app may not put the trainer to sleep or restart it. The small script `trainer-app/tools/device/helper.sh` does that as root, only on a tap in the app
and only after the weight is proven off. It also opens Home Gym after a restart, and brings back the maker's app when somebody taps **Original
App**. How to put it on the trainer is in its first lines. It needs a root solution that runs scripts in `/data/adb/service.d`.

## When something counts wrong

The app can write down what the machine says during a workout, so that a wrong repetition can be looked into. It only listens.

    adb shell su -c '"am startservice -n app.homegym/.ReadingRecorder --ei minutes 60"'
    adb shell su -c '"am stopservice -n app.homegym/.ReadingRecorder"'

The files are in `/data/data/app.homegym/files/readings`. They contain your workout, so look at them before you give them to anybody.
