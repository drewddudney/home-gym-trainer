# Try it on a computer

The app runs on an Android 6 emulator, and a small second app plays the trainer. Nothing here reaches a real machine: on an emulator the app only
talks to that simulator.

You need Python 3.11 or newer, JDK 17, and the Android SDK with platform 35, build tools and the emulator. Set `ANDROID_HOME` to the SDK.

## 1. An emulator like the trainer's screen

Take `arm64-v8a` on a Mac with an Apple chip or another ARM computer, otherwise `x86_64`:

    sdkmanager "system-images;android-23;default;arm64-v8a"
    avdmanager create avd --name home-gym --package "system-images;android-23;default;arm64-v8a"

Set these four lines in `~/.android/avd/home-gym.avd/config.ini`, then start it:

    hw.lcd.width=1080
    hw.lcd.height=1920
    hw.lcd.density=213
    hw.ramSize=3072

    emulator -avd home-gym

## 2. Build both apps

    cd trainer-app
    ./gradlew :app:assembleDebug :simulator:assembleDebug
    cd ..

Both have to be built on the same computer: the app only accepts a simulator that is signed with its own key.

## 3. Let the script play it through

    python3 trainer-app/tools/try_it.py --pictures /tmp/home-gym-pictures

It makes a new household with two made-up people, starts a server for it, installs both apps and then uses the app like a person would: a program is
started, a free lift, a workout put together from two movements, that workout done rep by rep, the same with a partner, and at last the app dies and
hangs with weight on to see that the weight goes off. That takes about ten minutes. Each step ends with a line that starts with `ok` or `WRONG`. It refuses anything that isn't an emulator, and it
clears what the app has stored on it.

With another emulator than the first one add `--serial emulator-5556`. `try_it.py free` does only one step, `--keep` leaves everything running
so that you can look around.

## Or by hand

    python3 server/setup_server.py --data ~/home-gym-try --time-zone Europe/London --person Alex --person Sam \
        --trainer-serial test-tablet --trainer-only
    python3 server/run_server.py --data ~/home-gym-try

and in another terminal:

    adb reverse tcp:8744 tcp:8744
    adb install -r simulator/build/outputs/apk/debug/simulator-debug.apk
    adb install -r trainer-app/app/build/outputs/apk/debug/app-debug.apk

`test-tablet` is what the app calls itself on an emulator. A household for a real trainer doesn't take lifts from it, so the pretended ones never get into
your history.

Somebody has to pull the simulated cables. When a set is ready on the screen, this turns the weight on with the button of the handle, does ten
repetitions and turns it off again:

    python3 trainer-app/tools/try_it.py --pull 10

**Practice mode** (hold **HOME GYM** on the first page) needs neither a server nor a simulator.
