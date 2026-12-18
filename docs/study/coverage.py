#!/usr/bin/env python3
"""Maintain a conservative, hash-aware inventory of repository study coverage."""
import argparse
import csv
import hashlib
import subprocess
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
INDEX = ROOT / 'docs/study/coverage.tsv'
FIELDS = ('path', 'category', 'status', 'sha256', 'note')
STATUSES = ('unknown', 'overview', 'full')


def category(path):
    if path.startswith('app/src/main/cpp/stockfish/'):
        return 'third-party-stockfish'
    if path.startswith('app/src/test/'):
        return 'jvm-test'
    if path.startswith('app/src/androidTest/'):
        return 'android-test'
    if path.startswith(('app/src/main/java/', 'app/src/debug/', 'app/src/release/')):
        return 'app-kotlin'
    if path.startswith('app/src/main/res/'):
        return 'resource'
    if path.startswith('docs/'):
        return 'documentation'
    return 'configuration-or-other'


def digest(path):
    p = ROOT / path
    return hashlib.sha256(p.read_bytes()).hexdigest() if p.is_file() else ''


def files():
    raw = subprocess.check_output(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'], cwd=ROOT)
    return sorted(set(x for x in raw.decode().split('\0') if x and not x.startswith('docs/study/') and x not in ('docs/study-progress.md', 'AGENTS.md')))


def load():
    if not INDEX.exists():
        return {}
    with INDEX.open(encoding='utf-8', newline='') as f:
        return {r['path']: r for r in csv.DictReader(f, delimiter='\t')}


def save(rows):
    with INDEX.open('w', encoding='utf-8', newline='') as f:
        w = csv.DictWriter(f, fieldnames=FIELDS, delimiter='\t', lineterminator='\n')
        w.writeheader()
        w.writerows(rows[p] for p in sorted(rows))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    sub.add_parser('sync', help='Add current repository files without changing existing study statuses')
    sub.add_parser('report', help='Show counts and missing or changed files')
    mark = sub.add_parser('mark', help='Record an explicitly verified reading')
    mark.add_argument('status', choices=STATUSES)
    mark.add_argument('path', help='Exact repository-relative path')
    mark.add_argument('--note', required=True, help='Evidence or scope of reading')
    args = parser.parse_args()
    rows = load()
    if args.command == 'sync':
        new = 0
        for p in files():
            if p not in rows:
                rows[p] = dict(path=p, category=category(p), status='unknown', sha256='', note='')
                new += 1
        save(rows)
        print(f'Inventory: {len(rows)} entries; added {new}; existing entries preserved.')
    elif args.command == 'mark':
        if args.path not in rows or not (ROOT / args.path).is_file():
            parser.error('Path must be an existing file already in the inventory; run sync first')
        rows[args.path].update(status=args.status, sha256=digest(args.path) if args.status != 'unknown' else '', note=args.note)
        save(rows)
        print(f'{args.path}: {args.status}')
    else:
        current = set(files())
        print('Recorded:', len(rows), dict(sorted(Counter(r['status'] for r in rows.values()).items())))
        print('Categories:', dict(sorted(Counter(r['category'] for r in rows.values()).items())))
        for label, paths in (
            ('Not inventoried', current - rows.keys()),
            ('Missing', rows.keys() - current),
            ('Changed since recorded reading', {p for p, r in rows.items() if p in current and r['sha256'] and r['sha256'] != digest(p)}),
        ):
            print(f'{label}: {len(paths)}')
            for p in sorted(paths): print('  ' + p)


if __name__ == '__main__':
    main()
