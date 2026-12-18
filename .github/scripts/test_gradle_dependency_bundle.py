import io
import os
import tarfile
import tempfile
import unittest
from pathlib import Path

import gradle_dependency_bundle as bundle


class GradleDependencyBundleTest(unittest.TestCase):
    def test_round_trip_includes_metadata_and_excludes_local_locks(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / 'source'
            (source / 'files-2.1' / 'org.example').mkdir(parents=True)
            (source / 'files-2.1' / 'org.example' / 'lib.jar').write_bytes(b'jar')
            (source / 'metadata-2.106').mkdir()
            (source / 'metadata-2.106' / 'module.bin').write_bytes(b'metadata')
            (source / 'metadata-2.106' / 'metadata.lock').write_bytes(b'lock')
            (source / 'gc.properties').write_text('local')
            archive = root / 'cache.tar.gz'
            bundle.pack(source, archive)
            destination = root / 'destination'
            bundle.restore(archive, destination)
            self.assertEqual(b'jar', (destination / 'files-2.1' / 'org.example' / 'lib.jar').read_bytes())
            self.assertEqual(b'metadata', (destination / 'metadata-2.106' / 'module.bin').read_bytes())
            self.assertFalse((destination / 'metadata-2.106' / 'metadata.lock').exists())
            self.assertFalse((destination / 'gc.properties').exists())

    def test_missing_cache_and_symlink_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(ValueError):
                bundle.pack(root / 'missing', root / 'cache.tar.gz')
            cache = root / 'cache'
            (cache / 'files-2.1').mkdir(parents=True)
            os.symlink(root, cache / 'files-2.1' / 'link')
            with self.assertRaises(ValueError):
                bundle.pack(cache, root / 'cache.tar.gz')

    def test_rejects_traversal_and_archive_links(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for index, name in enumerate(('../outside', '/absolute', 'files-2.1/link')):
                archive = root / f'{index}.tar.gz'
                with tarfile.open(archive, 'w:gz') as tar:
                    member = tarfile.TarInfo(name)
                    if name.endswith('link'):
                        member.type = tarfile.SYMTYPE
                        member.linkname = '/tmp'
                        tar.addfile(member)
                    else:
                        member.size = 1
                        tar.addfile(member, io.BytesIO(b'x'))
                with self.assertRaises(ValueError):
                    bundle.restore(archive, root / f'out-{index}')
            self.assertFalse((root / 'outside').exists())

    def test_rejects_existing_destination_symlink(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cache = root / 'source'
            (cache / 'files-2.1').mkdir(parents=True)
            (cache / 'files-2.1' / 'lib').write_bytes(b'jar')
            archive = root / 'cache.tar.gz'
            bundle.pack(cache, archive)
            destination = root / 'destination'
            destination.mkdir()
            os.symlink(root, destination / 'files-2.1')
            with self.assertRaises(ValueError):
                bundle.restore(archive, destination)
            self.assertFalse((root / 'lib').exists())


if __name__ == '__main__':
    unittest.main()
