#!/usr/bin/env python3
"""Household administration. Run on the computer holding the private data folder."""
import argparse
import json
import os
from pathlib import Path
import sqlite3

from companion import installation
from companion.household import local_household
from gym.updates import NOWHERE, Busy, Updates

PLACES = {None: '-', 0: 'first', 1: 'second'}          # who a machine wakes the watch of


def overview(home):
    state = home.status()
    print('\nHome Gym   ' + (state['url'] or ('No access for phones' if state['mode'] == 'none' else 'Local only')))
    print('Trainer configured' if state['trainer'] else 'No trainer configured')
    if state['pairing']:
        print('Bike pairing pending for', state['pairing']['label'])
    prize = state['competition']
    if prize['monthlyDollars']:
        print('Monthly prize $%d from %s' % (prize['monthlyDollars'], prize['prizeStartMonth']))
    print('\nPeople')
    names = {p['key']: p['name'] for p in state['people']}
    for p in state['people']:
        bike, trainer = PLACES[p['bikeSlot']], PLACES[p['tonalSlot']]
        print(f"  {p['name']:<24}  Bike {bike} · Trainer {trainer}  {p['key']}")
    print('\nAccess')
    for grant in state['access']:
        permissions = ', '.join(f"{names.get(key, 'Removed')} ({'edit' if key in grant['writes'] else 'view'})"
                                for key in grant['reads'])
        print(f"  {grant['id']}  {grant['kind']}  {grant['login'] or grant['name']}   {permissions}")
    if not state['access']:
        print('  No devices or accounts have access yet.')


def look_for_updates(updates, what, repository):
    if repository is not None and what != 'on':
        raise ValueError('--repository belongs to "updates on"')
    if what != 'check':
        updates.turn(what == 'on', repository)
        if what == 'off':
            print('Updates are off. This computer does not contact GitHub.')
            return
        if not updates.settings()['repository']:
            updates.turn(False)
            raise ValueError(NOWHERE)
        print('Updates are on. Once a day the server asks github.com/%s for a new version of the trainer app and downloads it.\n'
              'GitHub sees the internet address of this home, as with every download, and nothing about your household.\n'
              'Nothing is installed until somebody taps Install on the trainer. Look now: updates check'
              % updates.settings()['repository'])
        return
    if not updates.settings()['on']:
        raise ValueError('Updates are off. Turn them on with: updates on')
    try:
        updates.look()
    except Busy:
        raise ValueError('The server is looking at this moment. Try again in a minute.') from None
    found = updates.status()
    if found['why']:
        raise ValueError(found['why'])
    print({'none': 'There is no ready-made version yet.',
           'ready': 'Version %s of the trainer app is ready here. Install it on the trainer: Controls, Update.',
           'server-too-old': 'Version %s of the trainer app needs a newer server. Update this server first.'}[found['state']]
          % (() if found['state'] == 'none' else found['version']))


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data', required=True, type=Path)
    commands = parser.add_subparsers(dest='action')
    dashboard = commands.add_parser('dashboard', help='open local household settings in a browser')
    dashboard.add_argument('--port', type=installation.port, default=0, help='fixed loopback port for SSH forwarding')
    commands.add_parser('trainer', help='attach the first trainer while the server is stopped').add_argument('serial')
    network = commands.add_parser('network', help='replace the mobile network settings and keep access grants')
    installation.options(network)
    state = commands.add_parser('status', help='show people and active access')
    state.add_argument('--json', action='store_true')
    add = commands.add_parser('add', help='create a new empty trainer profile')
    add.add_argument('name')
    add.add_argument('--color', help='profile colour as #RRGGBB')
    edit = commands.add_parser('edit', help='edit a profile without changing its identity or access')
    edit.add_argument('person')
    edit.add_argument('name')
    edit.add_argument('--color')
    for kind, hint in [('phone', 'issue one phone token'), ('login', 'allow a Tailscale login')]:
        grant = commands.add_parser(kind, help=hint)
        grant.add_argument('owner', help='profile name or key')
        if kind == 'login':
            grant.add_argument('login', help='exact Tailscale login')
        grant.add_argument('--name', help='device label for the access list')
        grant.add_argument('--read', action='append', default=[], help='allow viewing another person (repeatable)')
        grant.add_argument('--write', action='append', default=[], help='allow editing another person (repeatable)')
        grant.add_argument('--read-only', action='store_true', help='disable edits even for the owner')
    commands.add_parser('revoke', help='disable a credential immediately').add_argument('id')
    access = commands.add_parser('permissions', help='replace the full list, including the owner')
    access.add_argument('id')
    access.add_argument('--read', action='append', default=[], help='view a profile, or allow a bike rider')
    access.add_argument('--write', action='append', default=[], help='view and edit a profile')
    commands.add_parser('cancel-pairing', help='cancel a pending bike code')
    slots = commands.add_parser('slots', help='assign Watch slots by profile name or key, - for unassigned')
    for machine in ('bike', 'trainer'):
        slots.add_argument('--' + machine, nargs=2, metavar=('FIRST', 'SECOND'))
    bike = commands.add_parser('bike', help='show a one-time bike pairing code valid for ten minutes')
    bike.add_argument('name', help='device label')
    allowed = bike.add_mutually_exclusive_group(required=True)
    allowed.add_argument('--person', action='append', help='one allowed rider (repeatable)')
    allowed.add_argument('--all', action='store_true', help='include everyone currently in this household')
    updates = commands.add_parser('updates', help='look on GitHub once a day for a new version of the trainer app, or stop that')
    updates.add_argument('what', choices=('on', 'off', 'check'))
    updates.add_argument('--repository', help='owner/name of a fork that makes its own releases; empty = the one of release.json')
    race = commands.add_parser('competition', help='set a prize or disable it with zero')
    race.add_argument('--monthly-dollars', type=int, required=True)
    race.add_argument('--start', help='first prize month, YYYY-MM')
    args = parser.parse_args()
    try:
        home = local_household(args.data)
        if args.action == 'dashboard':
            from companion.dashboard import serve
            serve(home, args.port)
        elif args.action == 'network':
            if not (args.url or args.tailscale or args.existing_serve or args.bind or args.key or args.cert or args.https_port):
                parser.error('Choose --url or --tailscale to configure access')
            print('Restart the server to use', installation.reconfigure(home.data, args))
        elif args.action == 'trainer':
            installation.connect_trainer(home.data, args.serial)
            print('Start the server to accept recordings from this trainer.')
        elif args.action == 'add':
            print(home.add(args.name, args.color))
        elif args.action == 'edit':
            home.edit(args.person, args.name, args.color)
            print('Profile updated.')
        elif args.action in ('phone', 'login'):
            token = home.grant(args.owner, read=args.read, write=args.write, label=args.name,
                               read_only=args.read_only, login=getattr(args, 'login', None))
            print(token or 'Login allowed.')
        elif args.action == 'revoke':
            home.revoke(args.id)
            print('Access revoked.')
        elif args.action == 'permissions':
            home.permissions(args.id, read=args.read, write=args.write)
            print('Access updated.')
        elif args.action == 'cancel-pairing':
            home.bikes.cancel()
            print('Pairing cancelled.')
        elif args.action == 'slots':
            home.set_slots(bike=args.bike, tonal=args.trainer)
            overview(home)
        elif args.action == 'bike':
            print(home.bikes.code(args.name, list(home.people()) if args.all else args.person))
        elif args.action == 'competition':
            home.bikes.competition(args.monthly_dollars, args.start)
            print('Competition updated.')
        elif args.action == 'updates':
            look_for_updates(Updates(home.data), args.what, args.repository)
        elif args.action == 'status' and args.json:
            print(json.dumps(home.status()))
        else:
            overview(home)
    except (KeyError, ValueError, OSError, sqlite3.Error) as exc:
        parser.error(str(exc))


if __name__ == '__main__':
    main()
