# Home Gym on a trainer

> [!CAUTION]
> **The app runs on one real trainer, ours.** It got there by the same four stages, but with our older tools. The tool described here,
> `commission.py`, and the file it writes for the app are new and have not been used on a real trainer yet. Another
> unit, another motor board or another version of its software can behave differently, and then the weight can come on
> when it shouldn't, or stay on. Read [SAFETY.md](../SAFETY.md) first. Try everything on an emulator before
> ([TRY_IT.md](TRY_IT.md)). You do this at your own risk.

There is one app file for everybody. What it may do on your trainer is in a small file there, the **permit**, which only the tool on your computer
writes. Without a permit the app leaves the motor alone. It starts read-only and gets three more stages, one after the other. The
tool opens a stage only when the one before it was checked by you, on this trainer, with this installation. There is no switch to jump over a stage.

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
- A computer with a USB cable to the trainer, Python 3.11 or newer, and `adb` from Android's "SDK Platform Tools", in the PATH or below `ANDROID_HOME`. Nothing else: no
  Android SDK, no Java, no key of your own.
- The household server, made for this trainer: `python3 server/setup_server.py ... --trainer-serial SERIAL`, with the serial that
  `adb shell getprop ro.serialno` prints. See [HOUSEHOLD.md](HOUSEHOLD.md).
- A second person for the checks with weight, who stands at the plug.

All commands below are typed in the folder `trainer-app`. `--owner-approved` means: it is your trainer, nobody is using it, and you stand beside it.

## 1. Tell the tool which trainer it is

    python3 tools/commission.py pair --owner-approved

It says which motor service the trainer has, with its SHA-256. The app will work with exactly this file and lock when it changes. Nobody has replaced
it? Then the same once more, with the number it printed:

    python3 tools/commission.py pair --owner-approved --motor-sha THE_SHA256

## 2. The way to the server

The app talks to `127.0.0.1:8744` on the trainer itself, and a private way has to lead from there to the server. The simplest one, while the USB
cable is connected to the computer with the server:

    adb reverse tcp:8744 tcp:8744

For every day you want a tunnel without a cable: see step 3 of [HOUSEHOLD.md](HOUSEHOLD.md#3-connect-the-trainer). **Never open the port to your network or
the internet: it has no password.** Without a server the app keeps workouts on the trainer and sends them later.

## 3. Put the app on it

Nobody at the trainer, handles on the arms, no workout open, the maker's app switched off:

    adb shell su -c '"pm disable-user --user 0 com.tonal.apps.machineclient2.beta"'
    python3 tools/commission.py install --owner-approved

This fetches the newest release from the place on GitHub where you cloned this project, checks it, and puts the app there at stage `watch`. Rather download it yourself, or no `git clone`?
Name the file with `--apk FILE`.
It also gives the app two permissions of Android, for brightness and sleep time and for the names of the Wi-Fi networks nearby.

## 4. Check, say so, next stage

**Check** the stage with its list below. The first page of the app says in yellow what it may do so far, and `python3 tools/commission.py check --owner-approved` says it too, with
what comes next.

**Say that it passed.** Handles on the arms, weight off. The tool asks the app for a fresh reading; when that doesn't say "weight off, handles
docked", there is no proof. Then it stops the app, opens the next stage and looks again. If the app doesn't run there, it goes back to the stage it had.
Nobody touches the trainer until the tool is done.

    python3 tools/commission.py attest --stage watch --firmware 5.2.18.0 --supervised-pass --owner-approved

After the next checks the same with `--stage neutral`, and then with `--stage trial`. After that it's `full`.

The firmware: hold **Home Gym** on the first page, then **Sensor monitor**, **Open monitor**, **Check link**. "FRESH BOARD INFO" means that the board
is the one this app knows. "FIRMWARE CHANGED" means that it is another one: stop there.

Don't uninstall in between: a new installation is a new beginning, and old proofs don't count for it. If the cable falls out in the middle, nothing is open that you
haven't checked. `check` says where you are, and `apply` finishes what was cut off.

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

## 6. A newer version

    python3 tools/commission.py update --owner-approved

It wants an app at `full`, the weight proven off and no workout open. It fetches the newest release (or takes `--apk FILE`), which has to be signed with the same key as the
one you have, copies the old file to your computer, installs the new one and asks it whether the weight is off. If the new one doesn't answer, the old one comes back, with
everything it had stored. The stage stays.
**Start again with a light set.** Your weight limit stays as you set it. Only when a version controls weight in a new way, is it 5 lb again until you raise it, and the app says so on its first page.

## 7. Going back, and coming again

    python3 tools/commission.py back  --owner-approved        # weight proven off, Home Gym off, the maker's app on
    python3 tools/commission.py forth --owner-approved        # the other way round

Never have both switched on. If Home Gym doesn't answer any more, the weight is off and the handles are on the arms: `back --unseen`. If even
that fails, this is all it does:

    adb shell su -c '"pm disable-user --user 0 app.homegym; pm enable com.tonal.apps.machineclient2.beta"'

`install` and `apply` know `--unseen` too, for the same case. It never helps while the app says that the weight is on.

## 8. Optional: sleep, restart, new versions and the start by itself

An app may not put the trainer to sleep or restart it. The small script `trainer-app/tools/device/helper.sh` does that as root, only on a tap in the app
and only after the weight is proven off. It also opens Home Gym after a restart, and brings back the maker's app when somebody taps **Original
App**. How to put it on the trainer is in its first lines. It needs a root solution that runs scripts in `/data/adb/service.d`.

Stand clear of the handles whenever the trainer restarts: the cables may pull in hard.

It also installs a new version of the app when somebody taps **Install** on the page **Update**. How the trainer hears of one is in
[HOUSEHOLD.md](HOUSEHOLD.md#updating). The helper:

1. copies the app that runs and the new one, and looks whether there is enough room;
2. looks for itself whether the weight is off and no workout is open. Until then the app takes the request back when weight comes on, when
   somebody opens a workout, and when you tap **Cancel** or leave the page. After that Android installs, and no weight comes on;
3. ends the app, copies its databases and settings, and lets Android install the new one. Android refuses a file that is signed with another key;
4. opens it and waits up to 90 seconds until it runs and says its version;
5. otherwise puts the old one back, with the databases and settings as they were, and says so on the page.

You can pull the plug at any point: after the next start it finishes, or goes back. The permit, the stage and your weight limit stay; only a version that
controls weight in a new way begins with 5 lb again. It only does this for an app at stage `full`. What it did is in `/data/adb/homegym/helper.log`.

The helper and `commission.py` never install at the same time: whoever comes second refuses. If the trainer still says so after a cut cable, run
`commission.py update` once more. If the computer still says so, restart the trainer.

The version from before stays in `/data/adb/homegym/before.apk`. To go back to it later, with the handles docked and nobody at the trainer:

    adb shell su -c '"cp /data/adb/homegym/before.apk /data/local/tmp/before.apk; chmod 644 /data/local/tmp/before.apk"'
    adb shell su -c '"pm install -r -d /data/local/tmp/before.apk"'

Your workouts stay. If the newer version had changed how it stores them, the old one may not open them; then install the newer one again.

The helper is not part of the app. When the notes of a version say that it changed, delete the old one, copy the new one to the same place and restart the
trainer.

## What the tool remembers

`trainer-app/trainer.json` holds hashes of the serial number, the motor service, the app file and its signing key, and four settings. `trainer-proofs.json` holds what you have checked. Git
ignores both. Keep them, don't publish them, and don't write the hashes in by hand. After a change of a setting: `python3 tools/commission.py apply --owner-approved`.

| Setting | Meaning |
| --- | --- |
| `serverPort` | The port of the household server, usually 8744. The same number on the trainer and on the server |
| `musicPort` | The port of the optional music part, usually 8758 |
| `otherApps` | Package names of other training apps you've put on this trainer. While one of them is switched on, Home Gym doesn't touch the motor |
| `repository` | Where releases come from on GitHub, as `OWNER/NAME`. Empty: what `release.json` in the top folder says |

The permit on the trainer is `/data/data/app.homegym/files/permit`. Root owns it and the app can only read it. It names this trainer, its motor service, this installation, the
stage and the settings above. If anything about it is odd, the app leaves the motor alone or only reads.

**Lost these two files, or another computer?** The app goes on as it is. To change anything, begin again: `pair`, then `install --again`, then the stages.

**Files of the older tool**, which built the app once for each stage, are refused: those proofs were made for another app file. Move them away and
begin again with `pair`. An app signed with a key of your own has to be uninstalled first. Before you do that, let it send its workouts to the server.

## When the motor service has changed

The app says so on its first page and gives no weight, and the tool refuses everything but `back`. An update of the trainer's own software may have done it, and may
have brought other firmware too. Our app knows only the old one, so the right thing is `back`. If you are sure that it is only the file: move
`trainer.json` and `trainer-proofs.json` away, `pair` with a look at the new file, `install --again`, and every stage from the beginning.

## A build of your own

You need JDK 17, the Android SDK with its build tools and a signing key. Keep the key and its password: Android takes updates only from the same key.

    keytool -genkeypair -keystore ~/home-gym.jks -alias homegym -keyalg RSA -keysize 3072 -validity 20000
    ./gradlew :app:assembleRelease
    zipalign -f 4 app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
    apksigner sign --ks ~/home-gym.jks --out home-gym-own.apk aligned.apk
    python3 tools/commission.py install --apk home-gym-own.apk --owner-approved

From there on everything is the same, with `--apk`. Raise `versionCode` for each update. When you change code around the weight, a test
fails and asks whether the trainer pulls in another way now. Only if you say so there (`MotorCode.REVISION`) is the weight limit 5 lb again after the update.

The debug build always stays read-only on a trainer, whatever the permit says. It has tools that make the app crash and hang.

## When something counts wrong

The app can write down what the machine says during a workout, so that a wrong repetition can be looked into. It only listens.

    adb shell su -c '"am startservice -n app.homegym/.ReadingRecorder --ei minutes 60"'
    adb shell su -c '"am stopservice -n app.homegym/.ReadingRecorder"'

The files are in `/data/data/app.homegym/files/readings`. They contain your workout, so look at them before you give them to anybody.
