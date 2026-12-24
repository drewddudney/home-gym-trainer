"""Token store and CLI: hashed storage, 0600, outside the code folder, constant-time verify, read/write grants."""
from pathlib import Path
import contextlib
import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))
import tokens  # noqa: E402


class StoreTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / 'private' / 'tokens.json'
        self.store = tokens.TokenStore(self.path, HERE)

    def tearDown(self):
        self.tmp.cleanup()

    def test_mode_is_checked_on_every_read(self):
        token, _ = self.store.mint('tool one', ['p1'], [], ['p1', 'p2'])
        self.assertIsNotNone(self.store.verify(token))
        os.chmod(self.path, 0o640)            # no content change: the mtime and size stay the same
        with self.assertRaises(tokens.TokenFileError):
            self.store.verify(token)
        os.chmod(self.path, 0o600)
        self.assertIsNotNone(self.store.verify(token))

    def test_mint_stores_only_a_hash_with_0600(self):
        token, entry = self.store.mint('tool one', ['p1'], [], ['p1', 'p2'])
        self.assertRegex(token, tokens.TOKEN_RE)
        text = self.path.read_text()
        self.assertNotIn(token, text)
        self.assertNotIn(token[len(tokens.PREFIX):], text)
        self.assertIn(tokens.digest(token), text)
        self.assertEqual(stat.S_IMODE(os.stat(self.path).st_mode), 0o600)
        self.assertNotIn('sha256', entry)
        self.assertEqual((entry['read'], entry['write']), (['p1'], []))

    def test_verify(self):
        token, _ = self.store.mint('tool', ['p1'], [], ['p1'])
        self.assertEqual(self.store.verify(token)['name'], 'tool')
        self.assertIsNone(self.store.verify(token[:-1] + ('A' if token[-1] != 'A' else 'B')))
        self.assertIsNone(self.store.verify('not-a-token'))
        self.assertIsNone(self.store.verify(None))

    def test_write_implies_read_and_unknown_profiles_refused(self):
        _, entry = self.store.mint('w', [], ['p2'], ['p1', 'p2'])
        self.assertEqual((entry['read'], entry['write']), (['p2'], ['p2']))
        with self.assertRaises(ValueError):
            self.store.mint('bad', ['p9'], [], ['p1'])
        with self.assertRaises(ValueError):
            self.store.mint('bad name!', ['p1'], [], ['p1'])
        with self.assertRaises(ValueError):
            self.store.mint('none', [], [], ['p1'])

    def test_revoke_and_reload(self):
        token, entry = self.store.mint('tool', ['p1'], [], ['p1'])
        reader = tokens.TokenStore(self.path, HERE)                 # a second reader (the server) sees changes
        self.assertIsNotNone(reader.verify(token))
        self.assertEqual(self.store.revoke(ident=entry['id']), 1)
        self.assertIsNone(reader.verify(token))
        self.assertEqual(self.store.revoke(ident=entry['id']), 0)
        listed = self.store.listing()
        self.assertTrue(listed[0]['revoked'])
        self.assertNotIn('sha256', listed[0])

    def test_unsafe_files_refused(self):
        self.store.mint('tool', ['p1'], [], ['p1'])
        os.chmod(self.path, 0o644)
        with self.assertRaises(tokens.TokenFileError):
            tokens.TokenStore(self.path, HERE).entries()
        with self.assertRaises(tokens.TokenFileError):
            tokens.TokenStore('relative/tokens.json', HERE)
        with self.assertRaises(tokens.TokenFileError):
            tokens.TokenStore(HERE / 'tokens.json', HERE)
        with self.assertRaises(tokens.TokenFileError):
            tokens.TokenStore(HERE / 'tests' / 'tokens.json', HERE)

    def test_malformed_file_refused(self):
        self.path.parent.mkdir(parents=True)
        fd = os.open(self.path, os.O_WRONLY | os.O_CREAT, 0o600)
        os.write(fd, json.dumps({'format': tokens.FORMAT, 'tokens': [{'id': 'x'}]}).encode())
        os.close(fd)
        with self.assertRaises(tokens.TokenFileError):
            self.store.entries()

    def test_missing_file_means_no_tokens(self):
        self.assertEqual(self.store.entries(), [])
        self.assertIsNone(self.store.verify(tokens.new_token()))


class CliTests(unittest.TestCase):
    def test_mint_prints_once_list_and_revoke(self):
        with tempfile.TemporaryDirectory() as folder:
            config = Path(folder) / 'config.json'
            token_file = Path(folder) / 'secret' / 'tokens.json'
            config.write_text(json.dumps({'profiles': {'p1': 'profile-a', 'p2': 'profile-b'},
                                          'identity': {'modes': ['token'], 'tokens_file': str(token_file)}}))
            run = lambda *args: subprocess.run([sys.executable, '-B', str(HERE / 'companion_api.py'), 'tokens', *args,  # noqa: E731
                                                '--config', str(config)], capture_output=True, text=True, timeout=60)
            minted = run('mint', '--name', 'planner', '--read', 'p1,p2', '--write', 'p1')
            self.assertEqual(minted.returncode, 0, minted.stderr)
            token = minted.stdout.strip()
            self.assertRegex(token, tokens.TOKEN_RE)
            self.assertNotIn(token, minted.stderr)
            listed = run('list')
            self.assertEqual(listed.returncode, 0, listed.stderr)
            self.assertNotIn(token, listed.stdout)
            self.assertNotIn(tokens.digest(token), listed.stdout)
            rows = json.loads(listed.stdout)
            self.assertEqual((rows[0]['name'], rows[0]['read'], rows[0]['write']), ('planner', ['p1', 'p2'], ['p1']))
            self.assertEqual(json.loads(run('revoke', '--name', 'planner').stdout), {'revoked': 1})
            self.assertEqual(run('revoke', '--name', 'planner').returncode, 1)
            self.assertNotEqual(run('mint', '--name', 'x', '--read', 'nobody').returncode, 0)


class MainCompatTests(unittest.TestCase):
    def test_no_arguments_prints_usage(self):
        sys.path.insert(0, str(HERE))
        import companion_api
        with contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(companion_api.main([]), 2)
        self.assertIn('companion_api.py', err.getvalue())


if __name__ == '__main__':
    unittest.main()
