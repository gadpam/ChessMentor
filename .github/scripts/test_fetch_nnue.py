import hashlib
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("fetch-nnue.sh")


class FetchNnueTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.bin_dir = self.root / "bin"
        self.bin_dir.mkdir()
        self.cache = self.root / "cache"
        self.payload = b"deterministic test NNUE payload\x00"
        self.digest = hashlib.sha256(self.payload).hexdigest()
        self.curl_marker = self.root / "curl-called"
        fake_curl = self.bin_dir / "curl"
        fake_curl.write_text(
            "#!/usr/bin/env python3\n"
            "import os, pathlib, sys\n"
            "pathlib.Path(os.environ['CURL_MARKER']).write_text('called')\n"
            "args=sys.argv[1:]\n"
            "out=args[args.index('-o')+1]\n"
            "pathlib.Path(out).write_bytes(bytes.fromhex(os.environ['MOCK_PAYLOAD_HEX']))\n"
        )
        fake_curl.chmod(0o755)

    def tearDown(self):
        self.temp.cleanup()

    def run_fetch(self, *, required="false", payload=None):
        env = os.environ.copy()
        env.update(
            {
                "PATH": f"{self.bin_dir}{os.pathsep}{env['PATH']}",
                "NNUE_NET_NAME": "nn-test.nnue",
                "NNUE_SHA256": self.digest,
                "NNUE_CACHE_DIR": str(self.cache),
                "NNUE_REQUIRED": required,
                "CURL_MARKER": str(self.curl_marker),
                "MOCK_PAYLOAD_HEX": (payload if payload is not None else self.payload).hex(),
            }
        )
        return subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True, check=False)

    def test_full_sha256_validates_existing_cache_without_network(self):
        self.cache.mkdir()
        target = self.cache / "nn-test.nnue"
        target.write_bytes(self.payload)
        result = self.run_fetch(required="true")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("full SHA-256 verified", result.stdout)
        self.assertFalse(self.curl_marker.exists())

    def test_corrupt_cache_is_discarded_and_replaced_by_verified_download(self):
        self.cache.mkdir()
        target = self.cache / "nn-test.nnue"
        target.write_bytes(b"corrupt cache")
        result = self.run_fetch(required="true")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(target.read_bytes(), self.payload)
        self.assertTrue(self.curl_marker.exists())

    def test_required_download_with_wrong_digest_fails_closed(self):
        result = self.run_fetch(required="true", payload=b"wrong content")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("no valid copy could be obtained", result.stderr)
        self.assertFalse((self.cache / "nn-test.nnue").exists())

    def test_rejects_truncated_or_non_hex_digest(self):
        env = os.environ.copy()
        env.update(NNUE_NET_NAME="nn-test.nnue", NNUE_SHA256="1a298aa575a0", NNUE_CACHE_DIR=str(self.cache))
        result = subprocess.run(["bash", str(SCRIPT)], env=env, capture_output=True, text=True, check=False)
        self.assertEqual(result.returncode, 2)
        self.assertIn("64 hexadecimal characters", result.stderr)


if __name__ == "__main__":
    unittest.main()
