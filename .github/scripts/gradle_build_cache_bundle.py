#!/usr/bin/env python3
"""Transfer bounded new Gradle local-build-cache entries within one CI run.

Only content-addressed Gradle cache files produced during preparation are shared;
locks, metadata, symlinks, dependencies, project files and credentials are excluded.
Gradle still validates cache keys and executes every non-cacheable task normally.
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import stat
import sys
import tarfile
from pathlib import Path

KEY = re.compile(r'[0-9a-f]{32}\Z')
MAX_BYTES = 256 * 1024 * 1024
MAX_FILES = 20_000


def entries(cache: Path) -> list[Path]:
    if cache.is_symlink() or not cache.is_dir():
        raise ValueError(f'Unsafe build cache directory: {cache}')
    found = []
    for item in cache.iterdir():
        if KEY.fullmatch(item.name):
            if not stat.S_ISREG(item.lstat().st_mode):
                raise ValueError(f'Unsafe build cache entry: {item}')
            found.append(item)
    if len(found) > MAX_FILES:
        raise ValueError('Too many build cache entries')
    return found


def snapshot(cache: Path, output: Path) -> None:
    cache.mkdir(parents=True, exist_ok=True)
    output.write_text(''.join(f'{p.name}\n' for p in sorted(entries(cache))), encoding='ascii')


def pack(cache: Path, before: Path, archive: Path) -> tuple[int, int]:
    existing = set(before.read_text(encoding='ascii').splitlines())
    if any(not KEY.fullmatch(name) for name in existing):
        raise ValueError('Invalid build cache snapshot')
    candidates = [p for p in entries(cache) if p.name not in existing]
    # Newest outputs tend to be needed by the consumers. Never exceed the cap.
    candidates.sort(key=lambda p: (-p.stat().st_mtime_ns, p.name))
    selected = []
    total = 0
    for item in candidates:
        size = item.stat().st_size
        if size <= 0 or total + size > MAX_BYTES:
            continue
        selected.append(item)
        total += size
    archive.unlink(missing_ok=True)
    if selected:
        archive.parent.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive, 'w') as tar:
            for item in selected:
                tar.add(item, arcname=item.name, recursive=False)
    return len(selected), total


def restore(archive: Path, cache: Path) -> tuple[int, int]:
    cache.mkdir(parents=True, exist_ok=True)
    if cache.is_symlink() or not cache.is_dir():
        raise ValueError(f'Unsafe build cache directory: {cache}')
    count = total = 0
    seen: set[str] = set()
    with tarfile.open(archive, 'r:') as tar:
        for member in tar:
            if (not KEY.fullmatch(member.name) or not member.isfile() or
                    member.name in seen or member.size <= 0):
                raise ValueError(f'Unsafe build cache archive entry: {member.name!r}')
            seen.add(member.name)
            count += 1
            total += member.size
            if count > MAX_FILES or total > MAX_BYTES:
                raise ValueError('Build cache archive exceeds transfer limits')
            dest = cache / member.name
            if dest.is_symlink() or (dest.exists() and not dest.is_file()):
                raise ValueError(f'Unsafe build cache destination: {dest}')
            if dest.exists():
                continue
            source = tar.extractfile(member)
            if source is None:
                raise ValueError(f'Cannot read build cache entry: {member.name}')
            # Exclusive creation avoids following a symlink or clobbering a cache entry.
            with source, dest.open('xb') as output:
                shutil.copyfileobj(source, output)
    if not count:
        raise ValueError('Empty build cache archive')
    return count, total


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('snapshot', 'pack', 'restore'))
    parser.add_argument('cache', type=Path)
    parser.add_argument('file', type=Path, help='Snapshot file or archive, according to action')
    parser.add_argument('--before', type=Path)
    args = parser.parse_args()
    try:
        if args.action == 'snapshot':
            snapshot(args.cache, args.file)
        elif args.action == 'pack':
            if args.before is None:
                raise ValueError('pack requires --before')
            count, total = pack(args.cache, args.before, args.file)
            print(f'Packed {count} new build-cache entries ({total} bytes); cap {MAX_BYTES}')
        else:
            count, total = restore(args.file, args.cache)
            print(f'Restored {count} build-cache entries ({total} bytes)')
    except (OSError, ValueError, tarfile.TarError) as error:
        print(f'Build cache transfer failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
