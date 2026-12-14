#!/usr/bin/env python3
"""Transfer only the public Gradle module cache between jobs of one CI run.

Gradle's cache locks and garbage-collection markers are local to the producer and
must not be transferred. No credentials, wrapper distributions or build outputs
are included. Unexpected archive links and paths are rejected on restore.
"""
from __future__ import annotations

import argparse
import os
import shutil
import stat
import sys
import tarfile
from pathlib import Path, PurePosixPath

MAX_FILES = 300_000
MAX_UNCOMPRESSED_BYTES = 3 * 1024**3


def excluded(name: str) -> bool:
    return name.endswith('.lock') or name == 'gc.properties'


def pack(cache: Path, archive: Path) -> None:
    if not cache.is_dir() or cache.is_symlink():
        raise ValueError(f'Gradle module cache is missing or unsafe: {cache}')
    if not (cache / 'files-2.1').is_dir():
        raise ValueError('Gradle module file cache is missing')
    archive.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    total = 0
    with tarfile.open(archive, 'w:gz', compresslevel=1) as tar:
        for directory, dirs, files in os.walk(cache, followlinks=False):
            dirs[:] = sorted(name for name in dirs if not excluded(name))
            files.sort()
            for name in [*dirs, *files]:
                if excluded(name):
                    continue
                path = Path(directory) / name
                mode = path.lstat().st_mode
                if not (stat.S_ISREG(mode) or stat.S_ISDIR(mode)):
                    raise ValueError(f'Unexpected non-regular cache entry: {path}')
                count += 1
                if stat.S_ISREG(mode):
                    total += path.stat().st_size
                if count > MAX_FILES or total > MAX_UNCOMPRESSED_BYTES:
                    raise ValueError('Gradle cache exceeds transfer limits')
                tar.add(path, arcname=path.relative_to(cache).as_posix(), recursive=False)
    if count == 0:
        raise ValueError('Gradle module cache is empty')
    print(f'Packaged {count} module-cache entries ({total} bytes uncompressed)')


def restore(archive: Path, cache: Path) -> None:
    cache.mkdir(parents=True, exist_ok=True)
    if cache.is_symlink():
        raise ValueError('Gradle cache destination must not be a symlink')
    count = 0
    total = 0
    seen: set[str] = set()
    with tarfile.open(archive, 'r:gz') as tar:
        for member in tar:
            name = member.name
            path = PurePosixPath(name)
            if (not name or path.is_absolute() or '\\' in name or
                any(part in ('', '.', '..') for part in path.parts) or
                not path.parts or excluded(path.name) or name in seen or
                not (member.isdir() or member.isfile())):
                raise ValueError(f'Unsafe Gradle cache archive entry: {name!r}')
            seen.add(name)
            count += 1
            total += member.size
            if count > MAX_FILES or total > MAX_UNCOMPRESSED_BYTES:
                raise ValueError('Gradle cache exceeds transfer limits')
            destination = cache
            for part in path.parts:
                destination = destination / part
                if destination.is_symlink():
                    raise ValueError(f'Symlink in Gradle cache destination: {destination}')
            if member.isdir():
                destination.mkdir(parents=True, exist_ok=True)
            else:
                destination.parent.mkdir(parents=True, exist_ok=True)
                source = tar.extractfile(member)
                if source is None:
                    raise ValueError(f'Cannot read archive entry: {name}')
                with source, destination.open('wb') as output:
                    shutil.copyfileobj(source, output)
    if count == 0 or not (cache / 'files-2.1').is_dir():
        raise ValueError('Restored Gradle module cache is empty or incomplete')
    print(f'Restored {count} module-cache entries ({total} bytes uncompressed)')


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('pack', 'restore'))
    parser.add_argument('cache', type=Path)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    try:
        if args.action == 'pack':
            pack(args.cache, args.archive)
        else:
            restore(args.archive, args.cache)
    except (OSError, ValueError, tarfile.TarError) as error:
        print(f'Gradle dependency transfer failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
