#!/usr/bin/env python3
"""Start the server for a household made by setup_server.py.

    python3 run_server.py --data ~/home-gym-data

The trainer's port stays on this computer and has no password: never put it on the internet. When phone access is
installed, a second service with its own keys starts beside it.
"""
import argparse
import contextlib
import os
from pathlib import Path
import signal
import sys
import threading

from companion import installation
from companion.household import TrainerDirectory, local_household
from companion.service import mobile_service
from gym import VERSION, household, serve
from gym.people import Directory


@contextlib.contextmanager
def trainer(data, phones):
    """The server the trainer talks to."""
    settings = household.load(data)
    watches = TrainerDirectory(data, Directory(data / 'private' / 'people.sqlite3'), settings) if phones else None
    server = serve.start(data, watches)
    print('Home Gym %s for the trainer on 127.0.0.1:%d' % (VERSION, settings['port']), flush=True)
    try:
        yield
    finally:
        serve.stop(server)


@contextlib.contextmanager
def phone_access(data, dashboard, read_only):
    home = local_household(data, read_only_profiles=read_only)
    with mobile_service(home, home.home['port']):
        if not dashboard:
            yield
            return
        from companion.dashboard import startup_session
        with startup_session(home):
            yield


def main():
    if sys.version_info < (3, 11):
        raise SystemExit('Python 3.11 or newer is needed.')
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--version', action='version', version='Home Gym server ' + VERSION)
    parser.add_argument('--data', required=True, type=Path, help='the private folder of the household')
    parser.add_argument('--service', choices=('all', 'trainer', 'companion'), default='all',
                        help='run both services together, or each in a process of its own')
    parser.add_argument('--dashboard', action='store_true', help='print a private one-time link to the settings')
    options = parser.parse_args()
    os.umask(0o077)
    if options.service != 'all' and options.dashboard:
        parser.error('Use manage_gym.py dashboard while the services run on their own')
    data = options.data.expanduser().resolve()
    if not (data / household.FILE).is_file():
        raise SystemExit('No household in %s. Run setup_server.py first.' % data)
    phones = (data / installation.CONFIG).is_file()
    if not phones and (options.dashboard or options.service == 'companion'):
        raise SystemExit('Install phone access with setup_server.py --upgrade first.')
    stopped = threading.Event()
    for signum in (signal.SIGINT, signal.SIGTERM):
        signal.signal(signum, lambda *_: stopped.set())
    try:
        with contextlib.ExitStack() as services:
            if options.service != 'companion':
                services.enter_context(trainer(data, phones))
            if phones and options.service != 'trainer':
                services.enter_context(phone_access(data, options.dashboard, options.service == 'companion'))
            stopped.wait()
    except (KeyError, OSError, ValueError) as error:
        raise SystemExit('Home Gym did not start. %s' % error) from error


if __name__ == '__main__':
    main()
