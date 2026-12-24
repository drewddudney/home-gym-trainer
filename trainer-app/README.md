# The trainer's app

Android 6, 1080 x 1920, plain Java, no libraries. JDK 17, Android SDK 35 and the Gradle wrapper in this folder.

    ./gradlew :app:assembleDebug :simulator:assembleDebug          # for an emulator, see docs/TRY_IT.md
    ./gradlew :app:testDebugUnitTest :simulator:testDebugUnitTest
    python3 tools/test_commission.py

| Where | What |
| --- | --- |
| `app/` | The app. `MotorLink`, `LoadTurn` and `Arming` turn weight on and off. `GuardService` is a second process that takes it off when the first one dies |
| `../simulator/` | Plays the trainer's motor service on an emulator |
| `tools/try_it.py` | Plays the whole app through on an emulator |
| `tools/commission.py` | The only way to a build that may move weight, one checked stage at a time: [docs/TRAINER.md](../docs/TRAINER.md) |
| `tools/device/helper.sh` | Optional, on the trainer: sleep, restart, the maker's app |
| `tools/figures/` | Looks at the drawings on a computer |
| `tools/make_test_data.py` | Makes the pretended readings and answers for the unit tests |

Without `trainer.json` a build only reads on a trainer. The debug build never does more than that there, because it can make the app crash and hang on purpose.
`trainer.json` is made by `commission.py` and stays out of Git.

`app/src/main/assets/muscles.json` and `figures.json` are generated from `starter/` by `python3 starter/assets.py`. Change `starter/build.py`, not them.

On this slow hardware a page may never make a `Path`, `Paint`, `Shader` or `Bitmap` while it draws. Android 6 also leaks a changed `Path` for good.
