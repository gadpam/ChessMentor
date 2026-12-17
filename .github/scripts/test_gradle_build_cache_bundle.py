import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from gradle_build_cache_bundle import pack, restore, snapshot


class BuildCacheBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.cache = self.root / 'cache'
        self.cache.mkdir()
        self.before = self.root / 'before.txt'
        self.archive = self.root / 'cache.tar'
        self.a, self.b = 'a' * 32, 'b' * 32

    def test_only_new_entries_are_transferred_without_overwriting(self):
        (self.cache / self.a).write_bytes(b'old')
        snapshot(self.cache, self.before)
        (self.cache / self.b).write_bytes(b'new')
        (self.cache / 'build-cache-1.lock').write_bytes(b'lock')
        self.assertEqual((1, 3), pack(self.cache, self.before, self.archive))
        destination = self.root / 'destination'
        self.assertEqual((1, 3), restore(self.archive, destination))
        self.assertEqual(b'new', (destination / self.b).read_bytes())
        self.assertFalse((destination / self.a).exists())
        (destination / self.b).write_bytes(b'existing')
        restore(self.archive, destination)
        self.assertEqual(b'existing', (destination / self.b).read_bytes())

    def test_no_new_entries_produces_no_archive(self):
        snapshot(self.cache, self.before)
        self.archive.write_bytes(b'stale')
        self.assertEqual((0, 0), pack(self.cache, self.before, self.archive))
        self.assertFalse(self.archive.exists())

    def test_size_cap_skips_oversized_entries(self):
        snapshot(self.cache, self.before)
        (self.cache / self.a).write_bytes(b'large')
        (self.cache / self.b).write_bytes(b'ok')
        with patch('gradle_build_cache_bundle.MAX_BYTES', 2):
            self.assertEqual((1, 2), pack(self.cache, self.before, self.archive))

    def test_rejects_traversal_links_and_duplicate_archive_entries(self):
        for names, kind in ((['../evil'], 'file'), ([self.a], 'link'), ([self.a, self.a], 'file')):
            with self.subTest(names=names, kind=kind):
                with tarfile.open(self.archive, 'w') as tar:
                    for name in names:
                        entry = tarfile.TarInfo(name)
                        if kind == 'link':
                            entry.type = tarfile.SYMTYPE
                            entry.linkname = '../evil'
                            tar.addfile(entry)
                        else:
                            entry.size = 1
                            tar.addfile(entry, io.BytesIO(b'x'))
                with self.assertRaises(ValueError):
                    restore(self.archive, self.root / 'destination')

    def test_rejects_symlink_cache_entries_and_destinations(self):
        (self.cache / self.a).symlink_to(self.root / 'outside')
        with self.assertRaises(ValueError):
            snapshot(self.cache, self.before)
        (self.cache / self.a).unlink()
        snapshot(self.cache, self.before)
        (self.cache / self.a).write_bytes(b'ok')
        pack(self.cache, self.before, self.archive)
        dest = self.root / 'destination'
        dest.mkdir()
        (dest / self.a).symlink_to(self.root / 'outside')
        with self.assertRaises(ValueError):
            restore(self.archive, dest)


if __name__ == '__main__':
    unittest.main()
