"""One app file: what is in it, and how the newest one comes from GitHub. For commission.py. Needs nothing but Python."""
import collections
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import time
from urllib.parse import urlsplit
import urllib.request
import zipfile

HOME = Path(__file__).resolve().parents[2] / 'release.json'       # the one place that says where the releases of this project are
REPOSITORY = r'[A-Za-z0-9-]+/[A-Za-z0-9][\w.-]*'
LATEST = 'https://api.github.com/repos/%s/releases/latest'
JSON_MOST, APP_MOST, SECONDS = 64 << 10, 60 << 20, 900
PACKAGE = 'app.homegym'

# signer, server (the oldest home server it works with) and notes are only known of a release from GitHub. Of a file Android says who signed it once it is there
Release = collections.namedtuple('Release', 'path digest code version signer server notes', defaults=('', '', '', ()))


def need(ok, reason):
    if not ok:
        raise ValueError(reason)


# ---- from GitHub

def repository():
    """OWNER/NAME of release.json, '' when it does not say."""
    try:
        said = json.loads(HOME.read_text(encoding='utf-8'))['repository']
    except (OSError, ValueError, KeyError, TypeError):
        return ''
    return said if isinstance(said, str) and re.fullmatch(REPOSITORY, said, re.A) else ''


def allowed(url):
    where = urlsplit(url)
    host = where.hostname or ''
    return where.scheme == 'https' and where.netloc == host and (host in ('github.com', 'api.github.com') or host.endswith('.githubusercontent.com'))


class Careful(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, answer, code, message, headers, url):
        need(allowed(url), 'GitHub leads somewhere else: ' + url[:100])
        return super().redirect_request(request, answer, code, message, headers, url)


def pieces(url, most):
    need(allowed(url), 'not an address of GitHub: ' + url[:100])
    end, size = time.monotonic() + SECONDS, 0
    ask = urllib.request.Request(url, headers={'User-Agent': 'home-gym'})
    with urllib.request.build_opener(Careful).open(ask, timeout=20) as answer:
        while piece := answer.read(1 << 16):
            size += len(piece)
            need(size <= most and time.monotonic() < end, 'the answer of GitHub is too long')
            yield piece


def read_json(url):
    value = json.loads(b''.join(pieces(url, JSON_MOST)))
    need(isinstance(value, dict), 'GitHub answered something else')
    return value


def latest(repository, folder):
    """The newest release, checked and lying in the folder."""
    try:
        there = {a['name']: a['browser_download_url'] for a in read_json(LATEST % repository)['assets']}
        info = read_json(there['update.json'])
        version, code, size, digest, signer, server = (info[k] for k in ('version', 'code', 'size', 'sha256', 'signer', 'server'))
        need(info['format'] == 1 and all(re.fullmatch(r'\d+(\.\d+){1,3}', x, re.A) for x in (version, server)) and info['file'] == 'home-gym-%s.apk' % version
             and type(code) is int and code > 0 and type(size) is int and 0 < size <= APP_MOST
             and all(re.fullmatch('[a-f0-9]{64}', x) for x in (digest, signer)), 'the newest release does not say what it is')
        path = folder / info['file']
        if not (path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == digest):
            part, sha, got = path.with_name(path.name + '.part'), hashlib.sha256(), 0
            with open(part, 'wb') as out:
                for piece in pieces(there[info['file']], size):
                    out.write(piece)
                    sha.update(piece)
                    got += len(piece)
                out.flush()
                os.fsync(out.fileno())
            need(got == size and sha.hexdigest() == digest, 'the app came damaged. Try again')
            os.replace(part, path)
    except (KeyError, TypeError) as odd:
        raise ValueError('the newest release is incomplete: %s' % odd) from None
    except OSError as gone:
        raise ValueError('the release could not be fetched (%s). Download it yourself and name it with --apk' % gone) from None
    release = look(path)
    need(release.code == code, 'the newest release holds another version than it says')
    return release._replace(version=version, signer=signer, server=server, notes=tuple(n for n in info.get('notes', ()) if isinstance(n, str) and n.isprintable()))


# ---- an app file

def look(path):
    """Is it Home Gym, no debug build, and which version. Whether the signature is good, Android says."""
    need(path and path.is_file(), 'there is no such file: %s' % path)
    try:
        with zipfile.ZipFile(path) as apk, apk.open('AndroidManifest.xml') as raw:
            says = manifest(raw.read(1 << 20))
    except (zipfile.BadZipFile, KeyError, IndexError, struct.error, UnicodeDecodeError):
        raise ValueError(path.name + ' is not an Android app') from None
    need(says.get('package') == PACKAGE, path.name + ' is not Home Gym')
    need(not says.get('debuggable'), 'use a release of Home Gym. A debug build only reads')
    need(says.get('versionCode', 0) > 0, path.name + ' has no version')
    return Release(path, hashlib.sha256(path.read_bytes()).hexdigest(), says['versionCode'], str(says.get('versionName', '')))


def manifest(raw):
    """package, versionCode, versionName and debuggable out of a compiled AndroidManifest.xml."""
    names, ids, said, at = [], [], {}, 8
    known = {0x0101021b: 'versionCode', 0x0101021c: 'versionName', 0x0101000f: 'debuggable'}
    while at < len(raw):
        kind, head, size = struct.unpack_from('<HHI', raw, at)
        if size < 8:
            raise IndexError
        if kind == 1:
            count, _, flags, start = struct.unpack_from('<4I', raw, at + 8)
            for offset in struct.unpack_from('<%dI' % count, raw, at + head):
                names.append(text(raw, at + start + offset, flags & 0x100))
        elif kind == 0x180:
            ids = struct.unpack_from('<%dI' % ((size - head) // 4), raw, at + head)
        elif kind == 0x102:
            _, name, first, step, count = struct.unpack_from('<IIHHH', raw, at + head)
            if names[name] in ('manifest', 'application'):
                for i in range(count):
                    _, key, _, _, _, form, value = struct.unpack_from('<IIIHBBI', raw, at + head + first + i * step)
                    word = known.get(ids[key]) if key < len(ids) else names[key] if names[key] == 'package' else None
                    if word:
                        said[word] = names[value] if form == 3 else value
        at += size
    return said


def text(raw, at, short):
    """A string of the pool: its length in one or two units, then the letters."""
    if short:
        for _ in range(2):                                 # the letters, then the bytes
            size, at = raw[at], at + 1
            if size & 0x80:
                size, at = (size & 0x7f) << 8 | raw[at], at + 1
        return raw[at:at + size].decode('utf-8')
    size, = struct.unpack_from('<H', raw, at)
    at += 2
    if size & 0x8000:
        size, at = (size & 0x7fff) << 16 | struct.unpack_from('<H', raw, at)[0], at + 2
    return raw[at:at + 2 * size].decode('utf-16-le')
