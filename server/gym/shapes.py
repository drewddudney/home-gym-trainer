"""Form and range of what the trainer app sends, from recording_schema.json.

Only the part of JSON Schema that file uses, turned into functions once: a set of 12 repetitions has 500 numbers and is
checked while somebody waits.
"""
import json
import math
from pathlib import Path
import re

from .checks import BadRequest

_DEFINITIONS = json.loads(Path(__file__).with_name('recording_schema.json').read_bytes())['$defs']
_KNOWN = {'type', 'const', 'enum', 'minimum', 'maximum', 'multipleOf', 'pattern', 'maxLength', 'items', 'minItems',
          'maxItems', 'uniqueItems', 'properties', 'required', 'additionalProperties'}
_CHECKS = {}


def _compile(spec):
    if '$ref' in spec:
        target = spec['$ref'].rsplit('/', 1)[1]
        return lambda value, at: _CHECKS[target](value, at)
    if set(spec) - _KNOWN:
        raise ValueError('schema words not supported: %s' % sorted(set(spec) - _KNOWN))
    kind = spec.get('type')
    if 'const' in spec or 'enum' in spec:
        allowed = [spec['const']] if 'const' in spec else spec['enum']

        def choice(value, at):
            # true is not 1 and 1.0 is 1, as in JSON
            if not any(value == a and (type(value) is bool) == (type(a) is bool) for a in allowed):
                raise BadRequest(at + ' is not allowed')
        return choice
    return {'number': _number, 'integer': _number, 'boolean': _boolean, 'string': _text, 'array': _list,
            'object': _record}[kind](spec)


def _number(spec):
    low, high, step = spec.get('minimum', -math.inf), spec.get('maximum', math.inf), spec.get('multipleOf')
    types = (int,) if spec['type'] == 'integer' else (int, float)

    def check(value, at):
        if type(value) not in types or not low <= value <= high or (step and value / step != int(value / step)):
            raise BadRequest(at + ' is out of range')
    return check


def _boolean(_):
    def check(value, at):
        if type(value) is not bool:
            raise BadRequest(at + ' is not true or false')
    return check


def _text(spec):
    pattern, longest = re.compile(spec['pattern']) if 'pattern' in spec else None, spec.get('maxLength', 65536)

    def check(value, at):
        if not isinstance(value, str) or len(value) > longest or (pattern and not pattern.search(value)):
            raise BadRequest(at + ' is not the expected text')
    return check


def _list(spec):
    item, low, high = _compile(spec['items']), spec.get('minItems', 0), spec.get('maxItems', 1 << 20)
    unique = spec.get('uniqueItems')

    def check(value, at):
        if not isinstance(value, list) or not low <= len(value) <= high:
            raise BadRequest(at + ' is not the expected list')
        for row in value:
            item(row, at)
        if unique and len(set(map(str, value))) != len(value):
            raise BadRequest(at + ' has something twice')
    return check


def _record(spec):
    fields = {key: _compile(row) for key, row in spec['properties'].items()}
    required, closed = frozenset(spec['required']), spec.get('additionalProperties') is False

    def check(value, at):
        if not isinstance(value, dict) or not required <= value.keys():
            raise BadRequest('%s is incomplete' % at)
        for key, row in value.items():
            if key in fields:
                fields[key](row, key)
            elif closed:
                raise BadRequest('%s has an unknown field' % at)
    return check


_CHECKS.update((name, _compile(spec)) for name, spec in _DEFINITIONS.items())


def shape(name, body):
    _CHECKS[name](body, name)
