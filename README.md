# Home Gym

An app and a small server that run a wall-mounted cable trainer from your own home, without a subscription and without the internet.

> [!CAUTION]
> **This software controls a motor that pulls on you.** A bug, a wrong setting or a different machine can hurt you badly.
> We lift with this app on **our own** trainer, and that is the only one it has run on. **Two parts are new in this public version and
> have only run on an emulator:** the server, and the tool that installs the app and opens the weight step by step. Nobody has
> checked any of it on your trainer. There is no support and no promise that it works. Read [SAFETY.md](SAFETY.md) before you connect anything to a machine.

> [!IMPORTANT]
> **Not made by Tonal, not approved by Tonal, no connection with Tonal.** The name appears here only to say which hardware this
> works with. Rooting a trainer or changing its software can break it and can affect your warranty and your agreement with
> its maker. This repository contains no videos, pictures, classes, texts or software of theirs.

<p align="center">
  <img src="docs/pictures/people.jpg" width="19%" alt="Who's lifting?">
  <img src="docs/pictures/movements.jpg" width="19%" alt="The list of movements with our own drawings">
  <img src="docs/pictures/lifting.jpg" width="19%" alt="A set with weight on, two people">
  <img src="docs/pictures/rest.jpg" width="19%" alt="The rest after a set">
  <img src="docs/pictures/summary.jpg" width="19%" alt="The summary of a workout">
</p>
<p align="center"><sub>Taken on an emulator with simulated weight. Alex and Sam are made up.</sub></p>

**Beat a best** and it takes over the whole screen. One-rep max, power, volume, or several at once:

<p align="center">
  <img src="docs/pictures/moving/best-one-rep-max.webp" width="24%" alt="A new best in your one-rep max: the number cracks the screen">
  <img src="docs/pictures/moving/best-power.webp" width="24%" alt="A new best in power: lightning strikes">
  <img src="docs/pictures/moving/best-volume.webp" width="24%" alt="A new best in volume: water rises over your old best">
  <img src="docs/pictures/moving/best-several.webp" width="24%" alt="Several new bests at once: they land one after another and end in fireworks">
</p>

**Play music** and the workout moves with it. Eight lights: Pulse, Disco, Flight, Edge, Band, Keys, Strings and Drums:

<p align="center">
  <img src="docs/pictures/moving/light-pulse.webp" width="24%" alt="The light Pulse moving to a beat">
  <img src="docs/pictures/moving/light-disco.webp" width="24%" alt="The light Disco moving to a beat">
  <img src="docs/pictures/moving/light-flight.webp" width="24%" alt="The light Flight moving to a beat">
  <img src="docs/pictures/moving/light-edge.webp" width="24%" alt="The light Edge moving to a beat">
</p>
<p align="center">
  <img src="docs/pictures/moving/light-band.webp" width="24%" alt="The light Band moving to a beat">
  <img src="docs/pictures/moving/light-keys.webp" width="24%" alt="The light Keys moving to a beat">
  <img src="docs/pictures/moving/light-strings.webp" width="24%" alt="The light Strings moving to a beat">
  <img src="docs/pictures/moving/light-drums.webp" width="24%" alt="The light Drums moving to a beat">
</p>
<p align="center"><sub>Drawn by the app's own code, with made-up numbers and a made-up beat.</sub></p>

## What you get

- **Lift:** free lift, your own workouts, weight modes, a rep counter, rest timer, records and a "ghost" of your last time.
- **Together:** two people take turns on one machine, each with their own weights and history.
- **Plan:** a workout builder, eight short workouts, three programs of four weeks and 63 movements with drawings of our own.
- **Look back:** history, volume, records and which muscles you worked.
- **New bests:** beat your one-rep max, power or volume and it takes over the whole screen, with a different animation for each.
- **Yours:** everything is saved on the trainer and on a computer in your home. If the network drops, you keep lifting and
  it catches up later.
- **Music (optional):** the trainer shows up as an AirPlay speaker, with lights and lyrics that follow the song.
- **Apple Watch (optional):** heart rate on the trainer, and the weight, pause, skip and music on your wrist.

No coaches, no classes, no videos. The phone and bike apps that can talk to the server aren't part of this repository.

## What is in here

| Folder | What it is |
| --- | --- |
| `trainer-app/` | The Android app that runs on the trainer |
| `server/` | The household server: people, workouts, history, suggested weights. Python 3.11+, nothing to install |
| `starter/` | Our movements, starter workouts and programs. Easy to read and to extend |
| `simulator/` | A stand-in for the trainer's motor service, so you can try everything on a computer |
| `extras/airplay/` | Optional music part for a small Linux computer such as a Raspberry Pi |
| `watch-app/` | Optional Apple Watch app. You build it yourself with Xcode: [watch-app/README.md](watch-app/README.md) |
| `docs/` | Setting up the server, the trainer, and how it works |

## Try it on a computer first

You don't need a trainer for this. You need Python 3.11 or newer, JDK 17 and the Android SDK with an Android 6 emulator.

1. Make a household and start the server:

       python3 server/setup_server.py --data ~/home-gym-try --time-zone Europe/London --person Alex --person Sam --trainer-serial test-tablet
       python3 server/run_server.py --data ~/home-gym-try

2. Build the app and the simulator, start an emulator and try a workout with simulated repetitions:
   see [docs/TRY_IT.md](docs/TRY_IT.md).

## Put it on a trainer

Only if you are used to working with `adb` and root, and only after reading [SAFETY.md](SAFETY.md). You don't have to build anything: a tool on your
computer fetches the newest release and puts it on the trainer with Python and `adb`. The app starts **read-only**. Each step
towards real weight has to be proven before the next one opens. The steps are in [docs/TRAINER.md](docs/TRAINER.md).

**Only for the first Tonal ("Tonal 1"), not for Tonal 2.** It expects Android 6, the `mt8163` board and the motor service `com.riptlabs.mcb.service`
that is already on them. The app never replaces that service and never writes firmware.

## Your data

Everything lives in the `--data` folder on your computer and in the app's own storage on the trainer. Nothing is sent anywhere, with two
exceptions you turn on yourself: looking up lyrics sends the song's name to [lrclib.net](https://lrclib.net), and looking for a new version is an
ordinary download from GitHub. The data folder holds private health data. Keep it out of any repository and back it up.

**The trainer's port has no password.** Never put it on the internet. [docs/HOUSEHOLD.md](docs/HOUSEHOLD.md) shows private ways to connect.

## Helping out

Reports from other machines are the most useful thing you can send, above all "it refused to start on mine, and this is what it said".
Please leave out names, serial numbers and history files. New movements are welcome: one line in `starter/build.py`, in your own words.
Don't send anything taken from the maker's app, website or videos.

### Tests

    cd server      && python3 -m unittest discover -s tests && python3 -m unittest discover -s companion/tests
    cd trainer-app && ./gradlew :app:testDebugUnitTest :simulator:testDebugUnitTest
    python3 trainer-app/tools/test_commission.py # the tool that puts the app on a trainer, against a made-up one
    python3 trainer-app/tools/try_it.py          # the whole app on an emulator, about ten minutes
    cd watch-app/LiftCore && swift test          # what the watch says and understands; a Mac with Xcode

None of them needs a trainer. Whatever changes a weight or how weight goes on and off needs a test that fails without the change.

## License

MIT, see [LICENSE](LICENSE). Fonts and other parts by other people are listed in [THIRD_PARTY.md](THIRD_PARTY.md).
