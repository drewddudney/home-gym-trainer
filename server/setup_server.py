#!/usr/bin/env python3
"""Make the private folder of one household.

    python3 setup_server.py --data ~/home-gym-data --time-zone Europe/London --person Alex --person Sam \\
        --trainer-serial YOUR_SERIAL

Everybody begins with the starter movements and workouts. Phones and bikes are optional: --trainer-only leaves them out,
--upgrade adds them later to a folder made without them.
"""
import argparse
import os
from pathlib import Path
import shlex
import sys
import unicodedata

from companion import installation
from gym import household
from gym.people import MOST, People, spoken


REPO = Path(__file__).resolve().parents[1]


def outside(data):
    """Refuses a place inside this repository: git would offer the private data for a commit."""
    if any(folder.exists() and folder.samefile(REPO) for folder in (data, *data.parents)):
        raise ValueError('Choose a folder outside this repository, for example ~/home-gym-data. Its private data must not '
                         'get into git')


def create(data, *, time_zone, people, serial=None, port=8744, host_name=None):
    settings = household.new(time_zone, serial, port, host_name)
    for folder in (data, data / 'private'):
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        folder.chmod(0o700)
    register = People(data / 'private' / 'people.sqlite3')
    for name in people:
        register.create(name)
    household.save(data, settings)


def names(values):
    people = [unicodedata.normalize('NFC', name.strip()) for name in values]
    if not 1 <= len(people) <= MOST:
        raise ValueError('Give one to %d names with --person' % MOST)
    if any(not 1 <= len(name) <= 64 or not name.isprintable() for name in people):
        raise ValueError('Each name needs 1 to 64 printable characters')
    if len({spoken(name) for name in people}) != len(people):
        raise ValueError('Give each person a distinct name')
    return people


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--data', required=True, type=Path, help='private folder for this household')
    parser.add_argument('--time-zone', help='for example Europe/London or America/New_York')
    parser.add_argument('--person', action='append', help='one name per person, up to %d people' % MOST)
    parser.add_argument('--trainer-serial', help='the serial number of your trainer (adb get-serialno)')
    parser.add_argument('--port', type=installation.port, help='private port for the trainer (default 8744)')
    parser.add_argument('--tunnel-name', help='the name your PRIVATE tunnel gives this computer, if the trainer asks for it '
                        'by name (the server itself only listens on this computer)')
    parser.add_argument('--trainer-only', action='store_true', help='leave out the access for phones and bikes')
    parser.add_argument('--upgrade', action='store_true', help='add it to a folder made with --trainer-only')
    parser.add_argument('--start', action='store_true', help='start the server as soon as the folder is ready')
    parser.add_argument('--dashboard', action='store_true', help='start it and print a private link to the settings')
    installation.options(parser)
    args = parser.parse_args()
    data = args.data.expanduser().resolve()
    if args.trainer_only and any((args.upgrade, args.tailscale, args.existing_serve, args.url, args.cert, args.key, args.bind,
                                  args.dashboard)):
        parser.error('--trainer-only leaves out the phones, so their options do not fit')
    if args.upgrade and any((args.time_zone, args.person, args.trainer_serial, args.port, args.tunnel_name)):
        parser.error('--upgrade keeps the people and the settings of the trainer')
    try:
        outside(data)
        if args.upgrade:
            port = household.load(data)['port']
        else:
            if not args.time_zone or not args.person:
                parser.error('a new household needs --time-zone and at least one --person')
            if data.exists() and any(data.iterdir()):
                parser.error('Use a new or empty folder. --upgrade adds phone access to a household that is there.')
            port, people = args.port or 8744, names(args.person)
            household.new(args.time_zone, args.trainer_serial, port, args.tunnel_name)
            if args.tunnel_name and not household.NAME.fullmatch(args.tunnel_name):
                parser.error('--tunnel-name is a plain host name, without http:// or a port')
        if not args.trainer_only:
            installation.validate_data(data)
            network = installation.network_options(args, port)
        if not args.upgrade:
            create(data, time_zone=args.time_zone, people=people, serial=args.trainer_serial, port=port,
                   host_name=args.tunnel_name)
        if not args.trainer_only:
            installation.install(data, network)
    except (KeyError, OSError, ValueError) as error:
        parser.error(str(error))
    folder = shlex.quote(str(data))
    if not args.trainer_only:
        print('Address for phones:', network['url'] or 'only this computer, until you choose a private HTTPS address')
        print(f'Manage people and devices with  python3 server/manage_gym.py --data {folder} dashboard')
    if not args.upgrade and not args.trainer_serial:
        print('Without --trainer-serial the trainer cannot save workouts. Add it later with  manage_gym.py trainer SERIAL')
    if args.start or args.dashboard:
        sys.stdout.flush()
        os.execv(sys.executable, [sys.executable, '-B', str(Path(__file__).with_name('run_server.py')), '--data', str(data),
                                  *(['--dashboard'] if args.dashboard else [])])
    print(f'Start with  python3 server/run_server.py --data {folder}')


if __name__ == '__main__':
    main()
