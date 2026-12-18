from pathlib import Path
import unittest

from verify_native_elf import NativeElfError, parse_load_alignments, verify_native_elfs


VALID_READELF = """
Program Headers:
  Type           Offset             VirtAddr           PhysAddr
  LOAD           0x0000000000000000 0x0000000000000000 0x0000000000000000
                 0x0000000000001000 0x0000000000001000  R E    0x4000
  LOAD           0x0000000000002000 0x0000000000002000 0x0000000000002000
                 0x0000000000000800 0x0000000000000800  RW     0x4000
"""


class VerifyNativeElfTest(unittest.TestCase):
    def test_parse_extracts_load_segment_alignment(self):
        self.assertEqual([0x4000, 0x4000], parse_load_alignments(VALID_READELF))

    def test_accepts_both_required_abis_when_every_segment_is_aligned(self):
        paths = [
            Path("build/debug/lib/arm64-v8a/libstockfish-lib.so"),
            Path("build/release/lib/arm64-v8a/libstockfish-lib.so"),
            Path("build/debug/lib/x86_64/libstockfish-lib.so"),
        ]
        summary = verify_native_elfs(paths, lambda _path: VALID_READELF)
        self.assertEqual(3, summary.library_count)
        self.assertEqual(("arm64-v8a", "x86_64"), summary.abis)

    def test_rejects_missing_abi_low_alignment_and_missing_load_segments(self):
        arm_only = [Path("build/lib/arm64-v8a/libstockfish-lib.so")]
        with self.assertRaisesRegex(NativeElfError, "Missing expected native ABI"):
            verify_native_elfs(arm_only, lambda _path: VALID_READELF)

        both = arm_only + [Path("build/lib/x86_64/libstockfish-lib.so")]
        low_alignment = VALID_READELF.replace("0x4000", "0x1000", 1)
        with self.assertRaisesRegex(NativeElfError, "below 16 KB"):
            verify_native_elfs(both, lambda _path: low_alignment)

        with self.assertRaisesRegex(NativeElfError, "No LOAD segments"):
            verify_native_elfs(both, lambda _path: "There are no program headers.")

    def test_rejects_empty_library_list(self):
        with self.assertRaisesRegex(NativeElfError, "No libstockfish-lib.so"):
            verify_native_elfs([], lambda _path: VALID_READELF)


if __name__ == "__main__":
    unittest.main()
