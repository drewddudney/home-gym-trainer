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

## Backup, moving, updating

- **Backup:** stop the server, copy the whole data folder, start it again. It holds private health data, so keep the
  copy private too.
- **Another computer:** stop the server here, copy the folder there, start it there. Never run both.
- **Update:** stop, back up, `git pull`, start.
- **Music from a phone** is a separate part: [extras/airplay](../extras/airplay/README.md).

## When something doesn't work

| What you see | What it means |
| --- | --- |
| The trainer says "Offline copy" and new workouts don't arrive | The way in step 3 is down, or the serial isn't the one of this trainer. `manage_gym.py ... status` says whether a trainer is set. A wrong serial: stop the server, correct `trainerSerial` in `household.json`, start it |
| `Address already in use` | Another program, or a second server, has the port. Stop it, or make the household with `--port` and build the app with the same `serverPort` |
| `No household in ...` | `--data` points to another folder |
| `household.json is not one of this server` | The folder was made by something else, or changed by hand |
| A phone gets "unauthorized" | Its key was taken back, or it was copied incompletely. Make a new one |
