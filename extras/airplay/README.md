# Music from your phone (AirPlay 2)

This makes the trainer show up as a speaker on an iPhone, iPad or Mac. The trainer app plays the music and shows the
song, its cover and the buttons. It is optional: everything else works without it. Video and screen mirroring do not
work.

    phone --AirPlay 2--> server: shairport-sync + airplay2_relay.py --Wi-Fi--> trainer: homegym_airplay_service.py --> app

Please note: the maintainer has used this with one trainer and one Raspberry Pi (Debian 12) only, and that was an
earlier version. The version here has passed the test at the end of this page, but has not run on a trainer yet. Yours
may need other steps.

## What you need

- The server: a Linux computer with systemd on the same network as the trainer, for example a Raspberry Pi. macOS will
  not do.
- [nqptp](https://github.com/mikebrady/nqptp) (tried with 1.2.9) and
  [shairport-sync](https://github.com/mikebrady/shairport-sync) (tried with 5.6.3), both built by you. The
  shairport-sync package of Debian 12 has no AirPlay 2.
- The trainer: root access with Magisk, and Python 3.11 for 64-bit ARM Linux with its own C library in one folder
  (`lib/ld-linux-aarch64.so.1`, the other libraries in `lib`, `usr/bin/python3.11`, `usr/lib/python3.11`). It is not
  part of this repository.

## On the server

1. Install the packages. The old shairport-sync package stays switched off. It is only there for its user account and
   for the permission (D-Bus) that the next and pause buttons need.

       sudo apt install avahi-daemon shairport-sync
       sudo systemctl disable --now shairport-sync

2. Build nqptp as its own guide says, with `--with-systemd-startup`. Then `sudo systemctl enable --now nqptp`.
3. Build shairport-sync with these options. Its guide lists the packages it needs.

       ./configure --prefix=/opt/homegym-airplay --sysconfdir=/opt/homegym-airplay/etc --with-airplay-2 --with-avahi \
         --with-ssl=openssl --with-stdout --with-pipe --with-metadata --with-metadata-pipe --with-dbus-interface
       make
       sudo install -D -m 755 shairport-sync /opt/homegym-airplay/bin/shairport-sync

4. In `extras/airplay/server`, write the trainer's address into `homegym-airplay.env`. Then, in that folder:

       sudo mkdir -p /opt/homegym-airplay/etc
       sudo cp airplay2_relay.py /opt/homegym-airplay/
       sudo cp shairport-sync.conf homegym-airplay.env /opt/homegym-airplay/etc/
       sudo cp homegym-airplay.service /etc/systemd/system/
       sudo systemctl daemon-reload
       sudo systemctl enable --now homegym-airplay

The relay opens port 8766 on your network. It only talks to the address in the settings file.

## On the trainer (as root)

1. Copy to `/data/adb/homegym-airplay/`: `homegym_airplay_service.py`, `run.sh` and `homegym-airplay.env` from
   `extras/airplay/trainer`, and `music.py` from `server/gym`. Put Python into its folder `python`.
2. Write the server's address into `homegym-airplay.env`, for example `HOMEGYM_RELAY=10.0.0.5:8766`.
3. Copy `homegym-airplay-boot.sh` to `/data/adb/service.d/` and make it executable. Magisk runs it at every start.
4. Switch it on:

       touch /data/adb/homegym-airplay/enabled
       sh /data/adb/service.d/homegym-airplay-boot.sh

The app looks for the service on port 8758 (`musicPort` in its settings).

## The short way: only a tunnel

If the trainer already reaches the household server through a tunnel, the server can hand over the music itself. Then the
trainer needs neither Python nor the relay. The sound has less protection against weak Wi-Fi. This way passes our test
with made-up sound, but nobody has listened to it on a trainer yet.

1. Do steps 1 to 3 of "On the server", on the computer with the household server.
2. Stop the household server and change the line `music` in `household.json` in your data folder:

       "music": {"name": "Home Gym", "soundPort": 8746, "infoPort": 8747}

3. Start it again, and then, with the `shairport-sync.conf` of this folder and `pipe_name` changed to
   `/tmp/shairport-sync-metadata`:

       /opt/homegym-airplay/bin/shairport-sync -a "Home Gym" -c shairport-sync.conf | python3 server/gym/music.py feed --port 8746
       python3 server/gym/music.py feed-metadata --port 8747 --pipe /tmp/shairport-sync-metadata

4. Lead the trainer's port 8758 to port 8744 of the server, for example with a second `-L 127.0.0.1:8758:127.0.0.1:8744` in
   the tunnel.

## Another speaker name

Change `HOMEGYM_SPEAKER_NAME` in `/opt/homegym-airplay/etc/homegym-airplay.env` and run `sudo systemctl restart
homegym-airplay`. This is the name on the phone. Change it in the trainer's file too and restart the trainer, so both
say the same. With the short way it's the `name` in `household.json` and the one behind `-a`.

## If it does not work

- **The speaker is missing.** It is hidden while the trainer is not connected. Look for `LINK_UP` in
  `/data/adb/homegym-airplay/service.log` and in `journalctl -u homegym-airplay`. `LINK_REFUSED` shows another address
  than the one in the settings.
- **It is there but silent.** Open the trainer app and check its volume. The app stays silent while another training
  app is switched on.
- **The music drops out.** `JITTER` lines with `underruns` above 0 in `service.log` mean weak Wi-Fi at the trainer.

## Undo

On the server: `sudo systemctl disable --now homegym-airplay nqptp`, then delete
`/etc/systemd/system/homegym-airplay.service` and `/opt/homegym-airplay`. On the trainer: delete
`/data/adb/service.d/homegym-airplay-boot.sh` and `/data/adb/homegym-airplay`, then restart it.

To check the programs without a phone or a trainer: `python3.11 -B extras/airplay/test_airplay.py`
