# The household server

The server keeps the people, the workouts, the history and the suggested weights of one household. It runs on a computer
in your home: a Mac, a Linux computer or a Raspberry Pi. So far it has only been run on a Mac; the Linux and tunnel steps below are
written from the manuals and not tried. It needs Python 3.11 or newer and nothing else. The trainer app
also works while the server is off; it sends its workouts later.

Run all commands from the top folder of this repository.

## 1. Make a household

    python3 server/setup_server.py --data ~/home-gym-data --time-zone Europe/London \
        --person Alex --person Sam --trainer-serial YOUR_SERIAL --trainer-only

- `--data`: a new folder outside this repository. Everything private goes there.
- `--time-zone`: decides when a day begins. Any name from the
  [list](https://en.wikipedia.org/wiki/List_of_tz_database_time_zones).
- `--person`: once for each person, up to 32. More can be added later, here or on the trainer.
- `--trainer-serial`: what `adb shell getprop ro.serialno` prints. Workouts are only accepted from this trainer. For the
  emulator it is `test-tablet`. Don't have it yet? Leave it out and add it later, with the server stopped:
  `python3 server/manage_gym.py --data ~/home-gym-data trainer YOUR_SERIAL`
- `--trainer-only`: no access for phones. That can come later, see step 5.

Everybody begins with the same 63 movements, eight short workouts and three programs, and with no weights: see
[MOVEMENTS.md](MOVEMENTS.md).

## 2. Start it

    python3 server/run_server.py --data ~/home-gym-data

It says `Home Gym ... for the trainer on 127.0.0.1:8744`. Stop it with Ctrl-C.

On a Linux computer that is always on, let systemd start it. Save this as `~/.config/systemd/user/home-gym.service` with your
own folders (`%h` is your home folder):

    [Unit]
    Description=Home Gym

    [Service]
    ExecStart=/usr/bin/python3 -B %h/home-gym/server/run_server.py --data %h/home-gym-data
    Restart=on-failure

    [Install]
    WantedBy=default.target

Then switch it on. The second line lets it run while nobody is signed in:

    systemctl --user enable --now home-gym
    sudo loginctl enable-linger $USER

Run only one server for a data folder.

## 3. Connect the trainer

**The trainer's port has no password.** Whoever reaches it can read and change everything. That's why the server only
listens on its own computer. Never open the port to your network or the internet. Bring the trainer to it by a private way:

- **USB cable**, for trying: `adb reverse tcp:8744 tcp:8744`
- **SSH tunnel**, for every day. The trainer opens it to the server, and the app finds the server on its own
  `127.0.0.1:8744`: `ssh -N -L 127.0.0.1:8744:127.0.0.1:8744 you@your-server`. Android has no `ssh` of its own, so you
  need one that runs on the trainer, started as root and started again after a drop. Give it a key of its own that may do
  nothing else: in the server's `authorized_keys` file, put this in front of it:
  `restrict,port-forwarding,permitopen="127.0.0.1:8744"`
- **A private network such as WireGuard or Tailscale** with a forwarder on the server also works. If it calls the server by
  another name than `127.0.0.1`, give that name to `setup_server.py` with `--tunnel-name`.

How the app gets onto the trainer is in [TRAINER.md](TRAINER.md).

## 4. Watches (optional)

An Apple Watch links to the trainer over Bluetooth and needs neither a phone nor this server while you lift. The app is in
[watch-app](../watch-app/README.md). Each machine has two places for watches, and you choose who gets them. The first name is
`Watch 1` in the watch app and the second is `Watch 2`; a dash leaves a place empty:

    python3 server/manage_gym.py --data ~/home-gym-data slots --trainer Alex Sam

## 5. Phones and bikes (optional)

Nothing on the trainer needs this. The apps for them aren't part of this repository, but the interface is, and it's
described in [server/companion/README.md](../server/companion/README.md). It is a second service with its own port, and
here every device needs a key.

    python3 server/setup_server.py --data ~/home-gym-data --upgrade --tailscale

Do this while the server is stopped. Choose one way to reach it, always with HTTPS:

| Option | For |
| --- | --- |
| `--tailscale` | A private [Tailscale](https://tailscale.com) network. This computer has to be signed in. It takes a port of its own, 8443, and leaves your other Tailscale settings alone |
| `--url https://gym.example.org/home` | Your own private proxy. It forwards to `http://127.0.0.1:8750`, takes `/home` away and passes on the `Authorization` header |
| `--url ... --bind ... --cert ... --key ...` | HTTPS straight from this server on a private address, with your own certificate |
| none of them | Only programs on this computer |

You can change it later with `manage_gym.py ... network` and one of the first three.

**Give a device access.** The easiest way is the settings page. It prints a link that works once, on this computer only:

    python3 server/manage_gym.py --data ~/home-gym-data dashboard

On a computer without a screen, add `--port 8790` and open the link on your own computer through
`ssh -L 127.0.0.1:8790:127.0.0.1:8790 you@your-server`.

There you add and rename people, make a key for a phone, choose whose workouts it may see or change, pair a bike with a
code that works once for ten minutes, and take a key back when a phone gets lost. Taking it back can't delete what is
already on that phone.

You also choose there who gets the two places for watches on each machine.

## The same without a browser

    python3 server/manage_gym.py --data ~/home-gym-data status
    python3 server/manage_gym.py --data ~/home-gym-data add Casey --color '#22634D'
    python3 server/manage_gym.py --data ~/home-gym-data edit Casey 'Casey Lee'
    python3 server/manage_gym.py --data ~/home-gym-data phone Alex --name 'Alex phone' --read Sam
    python3 server/manage_gym.py --data ~/home-gym-data login Sam TAILSCALE_LOGIN --read Alex
    python3 server/manage_gym.py --data ~/home-gym-data permissions DEVICE_ID --write Alex --read Sam
    python3 server/manage_gym.py --data ~/home-gym-data revoke DEVICE_ID
    python3 server/manage_gym.py --data ~/home-gym-data slots --trainer Alex Sam --bike Sam -
    python3 server/manage_gym.py --data ~/home-gym-data bike Studio --person Alex --person Sam
    python3 server/manage_gym.py --data ~/home-gym-data competition --monthly-dollars 25 --start 2027-01

`login` works only with `--tailscale`. `permissions` replaces the whole list, and `--write` includes reading. With `slots`
the first name gets the first place, and a dash leaves a place empty. A key is shown once, when it's made: don't keep it in a log.

## Backup and moving

- **Backup:** stop the server, copy the whole data folder, start it again. It holds private health data, so keep the
  copy private too.
- **Another computer:** stop the server here, copy the folder there, start it there. Never run both.
- **Music from a phone** is a separate part: [extras/airplay](../extras/airplay/README.md).

## Updating

**First the server, then the app.** A new app may need a newer server; a newer server also works with the app you have.

**The server.** Nobody should be lifting. Stop it, copy the data folder as above, then get the new version and start it again:

    git pull
    python3 server/run_server.py --data ~/home-gym-data

With systemd: `systemctl --user stop home-gym`, copy, `git pull`, `systemctl --user start home-gym`.

**The app on the trainer.** You can let the server look for new versions. That is off until you turn it on, and it needs no restart:

    python3 server/manage_gym.py --data ~/home-gym-data updates on
    python3 server/manage_gym.py --data ~/home-gym-data updates check
    python3 server/manage_gym.py --data ~/home-gym-data updates off

- `on`: while it runs, the server asks GitHub once a day for the newest release of this project, and also when somebody taps **Look now** on the
  trainer. After a failure it tries again an hour later. `check` looks right away and says what it found.
- Only the computer with the server contacts GitHub (`api.github.com`, `github.com` and `*.githubusercontent.com`, always HTTPS). It is an ordinary
  download: GitHub sees your internet address, as with every page you open, and the name `home-gym`. No name, serial number, workout or key goes
  along. The trainer itself never contacts the internet; it gets the file from your server.
- The file waits in the folder `updates` of your data folder. `off` stops the questions.
- Where the releases are is in `release.json` in the top folder. A copy of this project with its own releases changes that one line, and both the server and
  `commission.py` follow. For your home only: `updates on --repository OWNER/NAME`, and `--repository ''` for the usual ones again.

When there is one, the trainer has a small mark at **Update** in the controls (pull down from the top). Nothing else happens, and nothing installs
by itself. The page says what is new. **Install** works only while no workout is open and the weight is off. The app then looks at the file once more: it
has to be the announced one, newer, and signed with the same key as the app that runs. An app you signed yourself therefore only takes your own
builds: [TRAINER.md](TRAINER.md) says how to update it.

Installing needs the small helper that also does sleep and restart, see step 8 of [TRAINER.md](TRAINER.md).
Without it, or if you like it better, do it from the computer: `python3 trainer-app/tools/commission.py update --owner-approved`.

Your weight limit stays as you set it. Should a version change how weight is controlled, the page says so before you install, and the limit is 5 lb again until you raise it.

**Going back.** If the new app does not start properly, the helper puts the one from before back by itself, with everything it had stored, and the page
says so. If it starts but you don't like it, [TRAINER.md](TRAINER.md) says how to put the old one back by hand. The server: stop it, `git checkout`
the version you had, and use the copy of the data folder you made before. What was lifted in between is only in the newer folder.

## When something doesn't work

| What you see | What it means |
| --- | --- |
| The trainer says "Offline copy" and new workouts don't arrive | The way in step 3 is down, or the serial isn't the one of this trainer. `manage_gym.py ... status` says whether a trainer is set. A wrong serial: stop the server, correct `trainerSerial` in `household.json`, start it |
| `Address already in use` | Another program, or a second server, has the port. Stop it, or make the household with `--port`, write the same `serverPort` into `trainer-app/trainer.json` and run `commission.py apply` ([TRAINER.md](TRAINER.md)) |
| `No household in ...` | `--data` points to another folder |
| `household.json is not one of this server` | The folder was made by something else, or changed by hand |
| **Update** on the trainer says "That did not work" | The page has the reason under it. "Does not answer": the computer with the server is not on the internet, or a firewall keeps `github.com`, `api.github.com` or `*.githubusercontent.com` away. "Certificate check": its clock is wrong, or it is missing the usual certificates |
| It says "Update your home server first" | `git pull` and a restart of the server, see [Updating](#updating) |
| It says "The helper did not do it" | The helper is not on the trainer or not running (step 8 of [TRAINER.md](TRAINER.md)), or it could not prove that the weight is off: put the handles back |
| A phone gets "unauthorized" | Its key was taken back, or it was copied incompletely. Make a new one |
