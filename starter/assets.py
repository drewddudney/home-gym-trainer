#!/usr/bin/env python3
"""Writes what the trainer app carries of movements.json: which muscles a movement works, and which drawing shows it.

Muscle points for each repetition are our own rule of thumb: 1.5 for a main muscle, 0.9 for one that helps, 0.4 for a little.
A workout fills a muscle at 100 points, so about 67 repetitions of one movement for its main muscle."""
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
TO = HERE.parent / 'trainer-app/app/src/main/assets'
GROUPS = ('Back', 'Forearms', 'Shoulders', 'Triceps', 'Chest', 'Biceps', 'Abs', 'Obliques', 'Quads', 'Glutes', 'Hamstrings', 'Calves')
POINTS = {3: 1.5, 2: .9, 1: .4}


def muscles(rows):
    """{"groups": [...], "perRep": {id: [group, points, group, points, ...]}}"""
    return {'groups': GROUPS, 'perRep': {m['id']: [x for name in GROUPS if name in m['muscles']
                                                   for x in (GROUPS.index(name), POINTS[m['muscles'][name]])] for m in rows}}


def figures(rows):
    return {'version': 1, 'figures': {m['id']: m['figure'] for m in rows}}


def main():
    rows = json.loads((HERE / 'movements.json').read_text(encoding='utf-8'))['movements']
    for name, value in (('muscles.json', muscles(rows)), ('figures.json', figures(rows))):
        (TO / name).write_text(json.dumps(value, separators=(',', ':')) + '\n', encoding='utf-8')
        print(name, len(rows), 'movements')


if __name__ == '__main__':
    main()
