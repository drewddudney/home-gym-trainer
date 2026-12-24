"""Refusals with their HTTP answer, and the few checks every part needs."""
from datetime import datetime, timezone
import json
import math
import re
import unicodedata

REST = '00000000-0000-0000-0000-000000000005'            # the pause between two sets, written like a movement
FREE_LIFTS = ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000006')

ID = r'[A-Za-z0-9_-]{1,128}'
UUID = r'[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}'


class Refused(ValueError):
    """An answer other than 200. The words are for people, the number is for the app."""
    status, words = 503, 'This could not be read. Try again'

    def __init__(self, words=None):
        super().__init__(words or self.words)
        self.words = words or self.words


class BadRequest(Refused):
    status, words = 400, 'Invalid request'


class WrongPerson(Refused):
    """No session, or the session of somebody else."""
    status, words = 401, 'Choose the matching person'


class NotAllowed(Refused):
    status, words = 403, 'This belongs to somebody else'


class Missing(Refused):
    status, words = 404, 'Not found'


class Conflict(Refused):
    status, words = 409, 'This was changed or used already'


class NotYet(Refused):
    """A time that lies ahead. Only the trainer's clock is wrong, so the app sends it again later."""
    status, words = 425, 'This time has not come yet'


class NotHere(Refused):
    """Nothing is wrong, this household simply does not have it."""
    status, words = 501, 'This server does not have it'


class Damaged(Refused):
    """Saved data that fails its own check. Never an empty answer instead."""


def need(condition, words):
    if not condition:
        raise BadRequest(words)


def _pairs(rows):
    found = dict(rows)
    if len(found) != len(rows):
        raise ValueError('a field is there twice')
    return found


def _constant(_):
    raise ValueError('not a number')


def _whole(digits):
    found = int(digits)
    if abs(found) >= 1 << 63:
        raise ValueError('no file can keep it')
    return found


def _decimal(digits):
    found = float(digits)
    return found if math.isfinite(found) else _constant(digits)


def parse(raw):
    """JSON without double fields, without NaN, and without numbers and letters that cannot be written down again."""
    try:
        found = json.loads(raw.decode(), object_pairs_hook=_pairs, parse_constant=_constant, parse_int=_whole,
                           parse_float=_decimal)
        if b'\\u' in raw:
            dump(found).encode()             # half of a letter in two parts
        return found
    except (ValueError, RecursionError) as error:
        raise BadRequest('Invalid JSON') from error


def dump(value):
    """One text per value, so that equal things compare equal. 1 and true stay different."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, allow_nan=False, separators=(',', ':'))


def same(left, right):
    return dump(left) == dump(right)


def valid_id(value):
    need(isinstance(value, str) and re.fullmatch(ID, value), 'Invalid id')
    return value


def when(value):
    """A time with its zone, as UTC."""
    try:
        found = datetime.fromisoformat(value.replace('Z', '+00:00'))
        if found.tzinfo is None or not 1971 <= found.year <= 9000:
            raise ValueError
        return found.astimezone(timezone.utc)
    except (AttributeError, TypeError, ValueError):
        raise BadRequest('Invalid time') from None


def stamp(value):
    return value.astimezone(timezone.utc).isoformat(timespec='milliseconds').replace('+00:00', 'Z')


def now():
    return datetime.now(timezone.utc)


def number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def line(value, longest, *, empty=False):
    """One line of text without control characters."""
    need(isinstance(value, str) and len(value) <= longest and (empty or value.strip())
         and not any(unicodedata.category(c) in ('Cc', 'Cf', 'Cs', 'Zl', 'Zp') for c in value), 'Invalid text')
    return value


def text(value, longest):
    """Text that may have several lines."""
    need(isinstance(value, str) and len(value) <= longest
         and not any(unicodedata.category(c) in ('Cc', 'Cs') and c not in '\n\t' for c in value), 'Invalid text')
    return value


def pages(headers, most=100):
    """The page asked for: (how many, from where)."""
    limit, offset = headers.get('Pg-Limit', '20'), headers.get('Pg-Offset', '0')
    need(re.fullmatch('[1-9][0-9]{0,3}', limit) and int(limit) <= most and re.fullmatch('0|[1-9][0-9]{0,6}', offset),
         'Invalid page')
    return int(limit), int(offset)


def paged(rows, headers):
    limit, offset = pages(headers)
    return rows[offset:offset + limit], {'pg-total': str(len(rows)), 'pg-limit': str(limit), 'pg-offset': str(offset)}

