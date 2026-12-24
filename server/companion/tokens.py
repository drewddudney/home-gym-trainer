"""Bearer tokens for tool clients (identity mode "token"). Python 3 stdlib only.

A token is 32 random bytes, base64url, with the prefix "hgc_". It is printed once when it is minted and never stored:
the token file keeps only its SHA-256 hash, mapped to {id, name, read[], write[], created, revoked}. A token reads
only the profiles in `read` and changes only the profiles in `write` (read-only unless `write` names a profile).

The token file must be an absolute path outside the code folder, owned by the user that runs the companion, and
readable by that user only (0600); the companion refuses a file that is not, at start and on every token check (so a
later chmod or chown turns token checks off until it is fixed). The companion re-reads it when it changes, so minting
and revoking take effect without a restart. Presented tokens are compared in constant time against every stored hash.
Nothing here logs a token, a hash or a header.

    python3 companion_api.py tokens mint   --config CONFIG --name NAME --read p1,p2 [--write p1]
    python3 companion_api.py tokens list   --config CONFIG
    python3 companion_api.py tokens revoke --config CONFIG (--id ID | --name NAME)
"""
from pathlib import Path
import base64
import contextlib
import datetime
import hashlib
import hmac
import json
import os
import re
import secrets
import threading

FORMAT = 'homegym-companion-tokens/1'
PREFIX = 'hgc_'
TOKEN_RE = re.compile(r'hgc_[A-Za-z0-9_-]{43}')
NAME_RE = re.compile(r'[A-Za-z0-9 ._@-]{1,64}')
ID_RE = re.compile(r'[0-9a-f]{8}')
HEX64 = re.compile(r'[0-9a-f]{64}')


class TokenFileError(Exception):
    """The token file is missing a safety property or is unreadable; the message names the rule, never a value."""


def new_token():
    return PREFIX + base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b'=').decode('ascii')


def digest(token):
    return hashlib.sha256(token.encode('ascii')).hexdigest()


def _now():
    return datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')


def check_location(path, code_dir):
    """Absolute and outside the code folder (a token file must never be committed or deployed with the code)."""
    path = Path(path)
    if not path.is_absolute():
        raise TokenFileError('identity.tokens_file must be an absolute path')
    resolved = Path(os.path.realpath(path))
    code = Path(os.path.realpath(code_dir))
    if resolved == code or code in resolved.parents:
        raise TokenFileError('identity.tokens_file must be outside the code folder')
    return path


def check_mode(st):
    if st.st_mode & 0o077:
        raise TokenFileError('the token file must be readable by its owner only (chmod 600)')
    if hasattr(os, 'getuid') and st.st_uid != os.getuid():
        raise TokenFileError('the token file must be owned by the user that runs the companion')


def _clean_entry(entry):
    if not isinstance(entry, dict):
        raise TokenFileError('the token file has an entry that is not an object')
    ident, name, hashed = entry.get('id'), entry.get('name'), entry.get('sha256')
    read, write = entry.get('read'), entry.get('write')
    if not (isinstance(ident, str) and ID_RE.fullmatch(ident) and isinstance(name, str) and NAME_RE.fullmatch(name)
            and isinstance(hashed, str) and HEX64.fullmatch(hashed)
            and isinstance(read, list) and all(isinstance(k, str) for k in read)
            and isinstance(write, list) and all(isinstance(k, str) for k in write)):
        raise TokenFileError('the token file has a malformed entry')
    return {'id': ident, 'name': name, 'sha256': hashed, 'read': list(read), 'write': list(write),
            'created': entry.get('created'), 'revoked': entry.get('revoked')}


class TokenStore:
    def __init__(self, path, code_dir):
        self.path = check_location(path, code_dir)
        self._lock = threading.Lock()
        self._key = None
        self._entries = []

    # ---- reading (the server)
    def entries(self):
        """Every entry (revoked ones included), re-read when the file changes. Missing file = no tokens."""
        with self._lock:
            try:
                st = os.stat(self.path)
            except FileNotFoundError:
                self._key, self._entries = None, []
                return []
            check_mode(st)          # every time: a chmod or chown changes neither the mtime nor the size
            key = (st.st_mtime_ns, st.st_size, st.st_ino)
            if key != self._key:
                try:
                    data = json.loads(self.path.read_text())
                except (OSError, ValueError) as error:
                    raise TokenFileError('the token file is not readable JSON') from error
                if not isinstance(data, dict) or data.get('format') != FORMAT or not isinstance(data.get('tokens'), list):
                    raise TokenFileError('the token file has an unknown format')
                self._entries = [_clean_entry(e) for e in data['tokens']]
                self._key = key
            return list(self._entries)

    def verify(self, token):
        """The live entry whose hash matches, else None. Every stored hash is compared (constant time each)."""
        if not isinstance(token, str) or not TOKEN_RE.fullmatch(token):
            return None
        presented = digest(token)
        found = None
        for entry in self.entries():
            if hmac.compare_digest(presented, entry['sha256']) and not entry.get('revoked'):
                found = entry
        return found

    # ---- writing (the CLI; never the server)
    @contextlib.contextmanager
    def _exclusive(self):
        self.path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        lock_path = self.path.with_name(self.path.name + '.lock')
        fd = os.open(str(lock_path), os.O_WRONLY | os.O_CREAT, 0o600)
        try:
            try:
                import fcntl
                fcntl.flock(fd, fcntl.LOCK_EX)
            except ImportError:  # not POSIX: single-writer assumption
                pass
            yield
        finally:
            os.close(fd)

    def _read_for_write(self):
        if not self.path.exists():
            return []
        check_mode(os.stat(self.path))
        data = json.loads(self.path.read_text())
        if not isinstance(data, dict) or data.get('format') != FORMAT or not isinstance(data.get('tokens'), list):
            raise TokenFileError('the token file has an unknown format')
        return [_clean_entry(e) for e in data['tokens']]

    def _write(self, entries):
        tmp = self.path.with_name('.%s.%s.tmp' % (self.path.name, secrets.token_hex(4)))
        fd = os.open(str(tmp), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        try:
            with os.fdopen(fd, 'w') as handle:
                json.dump({'format': FORMAT, 'tokens': entries}, handle, indent=1, sort_keys=True)
                handle.write('\n')
                handle.flush()
                os.fsync(handle.fileno())
            os.replace(str(tmp), str(self.path))
        finally:
            if tmp.exists():
                tmp.unlink()
        self._key = None

    def mint(self, name, read, write, known_profiles):
        """-> (token, public entry). The token is returned once and never written anywhere."""
        if not isinstance(name, str) or not NAME_RE.fullmatch(name):
            raise ValueError('name must be 1-64 of letters, digits, space . _ @ -')
        read, write = list(dict.fromkeys(read)), list(dict.fromkeys(write))
        unknown = sorted((set(read) | set(write)) - set(known_profiles))
        if unknown:
            raise ValueError('unknown profile key(s): %s' % ', '.join(unknown))
        read = read + [k for k in write if k not in read]       # write implies read
        if not read:
            raise ValueError('a token needs at least one readable profile')
        token = new_token()
        with self._exclusive():
            entries = self._read_for_write()
            ids = {e['id'] for e in entries}
            ident = secrets.token_hex(4)
            while ident in ids:
                ident = secrets.token_hex(4)
            entry = {'id': ident, 'name': name, 'sha256': digest(token), 'read': read, 'write': write,
                     'created': _now(), 'revoked': None}
            self._write(entries + [entry])
        return token, public(entry)

    def revoke(self, ident=None, name=None):
        """Marks matching live entries revoked (kept for the record); returns how many."""
        with self._exclusive():
            entries = self._read_for_write()
            count = 0
            for entry in entries:
                if entry.get('revoked'):
                    continue
                if (ident is not None and entry['id'] == ident) or (name is not None and entry['name'] == name):
                    entry['revoked'] = _now()
                    count += 1
            if count:
                self._write(entries)
        return count

    def listing(self):
        with self._exclusive():
            return [public(e) for e in self._read_for_write()]


def public(entry):
    """An entry without its hash."""
    return {k: entry.get(k) for k in ('id', 'name', 'read', 'write', 'created', 'revoked')}
