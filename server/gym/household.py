"""The settings of one household: household.json in its data folder, written once by setup_server.py."""
import json
import os
from pathlib import Path
import re
import tempfile
import uuid
import zoneinfo

SCHEMA = 'home-gym/1'
FILE = 'household.json'
FIELDS = {'schema', 'householdId', 'timeZone', 'trainerSerial', 'port', 'hostNames', 'music'}
NAME = re.compile(r'[A-Za-z0-9.-]{1,253}')


def write_private(path, value):
    """JSON that only the owner can read. The old file stays until the new one is complete."""
    path = Path(path)
    handle, half = tempfile.mkstemp(dir=path.parent, prefix='.' + path.name)
    try:
        with os.fdopen(handle, 'w', encoding='utf-8') as out:
            out.write(json.dumps(value, indent=2, ensure_ascii=False) + '\n')
            out.flush()
            os.fsync(out.fileno())
        os.replace(half, path)
    except BaseException:
        os.unlink(half)
        raise


def trainer_serial(value):
    if not isinstance(value, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', value):
        raise ValueError('Invalid trainer serial')
    return value


def new(time_zone, serial=None, port=8744, host_name=None):
    zoneinfo.ZoneInfo(time_zone)
    return {'schema': SCHEMA, 'householdId': str(uuid.uuid4()), 'timeZone': time_zone,
            'trainerSerial': None if serial is None else trainer_serial(serial), 'port': port,
            'hostNames': [host_name] if host_name else [],
            'music': {'name': 'Home Gym', 'soundPort': 0, 'infoPort': 0}}


def load(data):
    """The settings, checked. ValueError says what is wrong with them."""
    found = json.loads((Path(data) / FILE).read_bytes())
    if not isinstance(found, dict) or found.get('schema') != SCHEMA or set(found) != FIELDS:
        raise ValueError('household.json is not one of this server')
    uuid.UUID(found['householdId'])
    zoneinfo.ZoneInfo(found['timeZone'])
    if found['trainerSerial'] is not None:
        trainer_serial(found['trainerSerial'])
    ports = found['port'], found['music']['soundPort'], found['music']['infoPort']
    if not all(type(number) is int and 0 <= number < 65536 for number in ports) or not found['port']:
        raise ValueError('household.json has an invalid port')
    if not all(isinstance(name, str) and NAME.fullmatch(name) for name in found['hostNames']):
        raise ValueError('household.json has an invalid host name')
    return found


def save(data, settings):
    write_private(Path(data) / FILE, settings)
