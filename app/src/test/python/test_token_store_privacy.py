import json
import os
import sys
import tempfile
import types
import unittest
from pathlib import Path

# Load the stdlib-only auth module without importing evaconnect.__init__,
# which eagerly imports the HTTP client and its optional httpx dependency.
package = types.ModuleType("evaconnect")
package.__path__ = [str(Path(__file__).resolve().parents[2] / "main" / "python" / "evaconnect")]
sys.modules["evaconnect"] = package

from evaconnect.auth import ENV_ACCESS, ENV_REFRESH, TokenStore
from evaconnect.models import AuthTokens


class TokenStorePrivacyTest(unittest.TestCase):
    def setUp(self):
        self.old_access = os.environ.pop(ENV_ACCESS, None)
        self.old_refresh = os.environ.pop(ENV_REFRESH, None)

    def tearDown(self):
        os.environ.pop(ENV_ACCESS, None)
        os.environ.pop(ENV_REFRESH, None)
        if self.old_access is not None:
            os.environ[ENV_ACCESS] = self.old_access
        if self.old_refresh is not None:
            os.environ[ENV_REFRESH] = self.old_refresh

    def test_in_memory_store_does_not_copy_tokens_to_process_environment(self):
        store = TokenStore(path=None)
        store.apply_tokens(AuthTokens(
            access_token="access-private",
            refresh_token="refresh-private",
        ))

        self.assertEqual(store.access_token, "access-private")
        self.assertEqual(store.refresh_token, "refresh-private")
        self.assertNotIn(ENV_ACCESS, os.environ)
        self.assertNotIn(ENV_REFRESH, os.environ)

    def test_file_backed_store_still_persists_rotated_tokens_securely(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "credentials.json"
            store = TokenStore(path=path)
            store.apply_tokens(AuthTokens(
                access_token="access-private",
                refresh_token="refresh-private",
            ))

            self.assertEqual(os.environ.get(ENV_ACCESS), "access-private")
            self.assertEqual(os.environ.get(ENV_REFRESH), "refresh-private")
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            saved = json.loads(path.read_text(encoding="utf-8"))
            self.assertEqual(saved["accessToken"], "access-private")
            self.assertEqual(saved["refreshToken"], "refresh-private")


if __name__ == "__main__":
    unittest.main()
