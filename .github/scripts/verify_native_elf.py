#!/usr/bin/env python3
"""Verify Stockfish ELF LOAD alignment and required Android ABI coverage."""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Iterable

MIN_LOAD_ALIGNMENT = 0x4000
EXPECTED_ABIS = frozenset({"arm64-v8a", "x86_64"})
LOAD_START_RE = re.compile(r"^\s*LOAD\b")
PROGRAM_HEADER_START_RE = re.compile(r"^\s*[A-Z][A-Z0-9_]*\s+0x[0-9a-fA-F]+")
HEX_VALUE_RE = re.compile(r"0x[0-9a-fA-F]+")


class NativeElfError(ValueError):
    """Raised when the native library set or ELF alignment is invalid."""


@dataclass(frozen=True)
class NativeElfSummary:
    library_count: int
    abis: tuple[str, ...]


def parse_load_alignments(readelf_output: str) -> list[int]:
    lines = readelf_output.splitlines()
    alignments: list[int] = []
    for index, line in enumerate(lines):
        if not LOAD_START_RE.match(line):
            continue

        block = [line]
        for following in lines[index + 1 :]:
            if PROGRAM_HEADER_START_RE.match(following):
                break
            block.append(following)

        values = HEX_VALUE_RE.findall(" ".join(block))
        # A LOAD record contains offset, virtual/physical addresses, file/memory
        # sizes, then p_align. The last hexadecimal field is the alignment.
        if len(values) >= 6:
            alignments.append(int(values[-1], 16))
    return alignments


def verify_native_elfs(
    elf_paths: Iterable[Path],
    readelf_output_for: Callable[[Path], str],
) -> NativeElfSummary:
    paths = list(elf_paths)
    if not paths:
        raise NativeElfError("No libstockfish-lib.so files found")

    found_abis = {path.parent.name for path in paths}
    missing_abis = EXPECTED_ABIS - found_abis
    if missing_abis:
        raise NativeElfError(
            f"Missing expected native ABI(s): {sorted(missing_abis)}; found {sorted(found_abis)}"
        )

    for path in paths:
        try:
            alignments = parse_load_alignments(readelf_output_for(path))
        except (OSError, subprocess.SubprocessError) as exc:
            raise NativeElfError(f"Could not inspect {path}: {exc}") from exc
        if not alignments:
            raise NativeElfError(f"No LOAD segments found in {path}")
        invalid = [alignment for alignment in alignments if alignment < MIN_LOAD_ALIGNMENT]
        if invalid:
            raise NativeElfError(
                f"{path} has LOAD alignment below 16 KB: {[hex(value) for value in invalid]}"
            )
    return NativeElfSummary(len(paths), tuple(sorted(found_abis)))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("readelf", type=Path, help="Path to llvm-readelf")
    parser.add_argument("elf_files", nargs="+", type=Path, help="Merged libstockfish-lib.so files")
    args = parser.parse_args(argv)

    def inspect(path: Path) -> str:
        return subprocess.check_output([str(args.readelf), "-l", str(path)], text=True)

    try:
        summary = verify_native_elfs(args.elf_files, inspect)
    except NativeElfError as exc:
        print(f"::error title=ELF16KB::{exc}", file=sys.stderr)
        return 1

    print(
        f"::notice title=ELF16KB::Verified {summary.library_count} native library file(s), "
        f"ABIs={','.join(summary.abis)}, LOAD alignment >=16 KB"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
