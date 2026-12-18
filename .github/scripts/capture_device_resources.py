#!/usr/bin/env python3
"""Sample Android/host memory and selected processes during a diagnostic run.

Samples are observations, not peak measurements. RSS includes shared pages and
must not be interpreted as PSS or summed as unique memory consumption.
"""
from __future__ import annotations

import argparse
import json
import signal
import subprocess
import sys
import threading
import time
from datetime import datetime, timezone
from pathlib import Path

INTERVAL_SECONDS = 3.0
ADB_TIMEOUT_SECONDS = 5
MAX_SAMPLES = 1200
MEM_KEYS = ('MemTotal', 'MemFree', 'MemAvailable', 'SwapTotal', 'SwapFree')


def parse_meminfo(text: str) -> dict[str, int]:
    result = {}
    for line in text.splitlines():
        parts = line.split()
        if len(parts) >= 3 and parts[0].rstrip(':') in MEM_KEYS and parts[1].isdigit() and parts[2] == 'kB':
            result[parts[0].rstrip(':')] = int(parts[1])
    return result


def parse_processes(text: str) -> list[dict[str, object]]:
    result = []
    for line in text.splitlines():
        fields = line.split(maxsplit=2)
        if len(fields) != 3 or not fields[0].isdigit() or not fields[1].isdigit():
            continue
        pid, rss, name = fields
        if (name == 'system_server' or name == 'com.example.chessmentor'
            or name.startswith('com.example.chessmentor:') or name == 'com.example.chessmentor.test'
            or name == 'com.google.android.gms' or name.startswith('com.google.android.gms:')):
            result.append({'pid': int(pid), 'rss_kb': int(rss), 'name': name})
    return result


def adb_output(*args: str) -> str:
    result = subprocess.run(['adb', 'shell', *args], text=True, encoding='utf-8', errors='replace',
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            timeout=ADB_TIMEOUT_SECONDS, check=False)
    if result.returncode:
        raise RuntimeError(f'adb exited {result.returncode}')
    return result.stdout


def sample() -> dict[str, object]:
    errors = []
    try:
        host = parse_meminfo(Path('/proc/meminfo').read_text(encoding='utf-8'))
    except OSError:
        host = {}
        errors.append('host_meminfo_unavailable')
    try:
        device = parse_meminfo(adb_output('cat', '/proc/meminfo'))
        if 'MemAvailable' not in device:
            errors.append('device_meminfo_incomplete')
    except (OSError, subprocess.TimeoutExpired, RuntimeError):
        device = {}
        errors.append('device_meminfo_unavailable')
    try:
        processes = parse_processes(adb_output('ps', '-A', '-o', 'PID,RSS,NAME'))
        if not any(p['name'] == 'system_server' for p in processes):
            errors.append('system_server_not_observed')
    except (OSError, subprocess.TimeoutExpired, RuntimeError):
        processes = []
        errors.append('device_processes_unavailable')
    return {'timestamp_utc': datetime.now(timezone.utc).isoformat(timespec='seconds'),
            'host_mem_kb': host, 'device_mem_kb': device, 'processes': processes, 'errors': errors}


def capture(path: Path, stop: threading.Event, *, interval: float = INTERVAL_SECONDS,
            max_samples: int = MAX_SAMPLES) -> bool:
    start = time.monotonic()
    with path.open('w', encoding='utf-8') as output:
        for _ in range(max_samples):
            if stop.is_set():
                return True
            record = sample()
            record['elapsed_seconds'] = round(time.monotonic() - start, 2)
            output.write(json.dumps(record, separators=(',', ':')) + '\n')
            output.flush()
            if stop.wait(interval):
                return True
        print('Resource sampling reached its limit; later data is missing.', file=sys.stderr, flush=True)
        return False


def read_samples(path: Path) -> list[dict[str, object]]:
    try:
        records = [json.loads(line) for line in path.read_text(encoding='utf-8').splitlines() if line.strip()]
    except (OSError, ValueError) as exc:
        raise ValueError(f'Cannot read resource samples: {exc}') from exc
    if not records or any(not isinstance(record, dict) for record in records):
        raise ValueError('No resource samples were collected or records are invalid')
    return records


def summarize(path: Path) -> tuple[str, str | None]:
    records = read_samples(path)
    available = [r.get('device_mem_kb', {}).get('MemAvailable') for r in records]
    available = [n for n in available if isinstance(n, int)]
    swap_free = [r.get('device_mem_kb', {}).get('SwapFree') for r in records]
    swap_free = [n for n in swap_free if isinstance(n, int)]
    host_available = [r.get('host_mem_kb', {}).get('MemAvailable') for r in records]
    host_available = [n for n in host_available if isinstance(n, int)]
    processes = [p for r in records for p in r.get('processes', [])]
    app_rss = [p['rss_kb'] for p in processes if p.get('name') == 'com.example.chessmentor' and isinstance(p.get('rss_kb'), int)]
    test_rss = [p['rss_kb'] for p in processes if p.get('name') == 'com.example.chessmentor.test' and isinstance(p.get('rss_kb'), int)]
    system_rss = [p['rss_kb'] for p in processes if p.get('name') == 'system_server' and isinstance(p.get('rss_kb'), int)]
    app_pids = {p['pid'] for p in processes if p.get('name') == 'com.example.chessmentor' and isinstance(p.get('pid'), int)}
    system_pids = sorted({p['pid'] for p in processes if p.get('name') == 'system_server' and isinstance(p.get('pid'), int)})
    incomplete = sum(bool(r.get('errors')) for r in records)
    fmt = lambda xs: str(min(xs)) if xs else 'unknown'
    high = lambda xs: str(max(xs)) if xs else 'unknown'
    summary = (f'Samples={len(records)}; device MemAvailable min={fmt(available)} kB; '
               f'device SwapFree min={fmt(swap_free)} kB; host MemAvailable min={fmt(host_available)} kB; '
               f'app RSS max={high(app_rss)} kB ({len(app_pids)} observed PIDs); '
               f'test RSS max={high(test_rss)} kB; system_server RSS max={high(system_rss)} kB; '
               f'system_server PIDs={system_pids[:12]}; '
               'sampled observations, not peaks or PSS')
    warning = None
    if incomplete or not available or not system_pids:
        warning = f'{incomplete}/{len(records)} samples have missing data; inspect resource-samples.jsonl.'
    return summary, warning


def timeline(path: Path, limit: int = 24) -> list[str]:
    """Bounded sampled timeline, retaining endpoints and memory extremes."""
    records = read_samples(path)
    if limit < 2:
        raise ValueError('Timeline limit must be at least 2')
    if len(records) <= limit:
        indices = set(range(len(records)))
    else:
        indices = {round(i * (len(records) - 1) / (limit - 1)) for i in range(limit)}
    available = [(r.get('device_mem_kb', {}).get('MemAvailable'), i) for i, r in enumerate(records)]
    available = [(value, i) for value, i in available if isinstance(value, int)]
    if available:
        indices.add(min(available)[1])
    app_rss = [(p.get('rss_kb'), i) for i, r in enumerate(records) for p in r.get('processes', [])
               if p.get('name') == 'com.example.chessmentor' and isinstance(p.get('rss_kb'), int)]
    if app_rss:
        indices.add(max(app_rss)[1])
    lines = []
    for i in sorted(indices):
        record = records[i]
        mem = record.get('device_mem_kb', {})
        processes = record.get('processes', [])
        def proc(name: str) -> str:
            matches = [f"{p.get('pid')}:{p.get('rss_kb')}" for p in processes if p.get('name') == name]
            return ','.join(matches[:3]) if matches else '?'
        lines.append(
            f"{record.get('timestamp_utc', '?')} (+{record.get('elapsed_seconds', '?')}s) "
            f"avail={mem.get('MemAvailable', '?')} swap={mem.get('SwapFree', '?')} "
            f"app={proc('com.example.chessmentor')} test={proc('com.example.chessmentor.test')} "
            f"system={proc('system_server')} (kB; pid:rss)"
        )
    return [' | '.join(lines[offset:offset + 4]) for offset in range(0, len(lines), 4)]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('capture', 'summary'))
    parser.add_argument('path', type=Path)
    args = parser.parse_args()
    if args.action == 'summary':
        try:
            result, warning = summarize(args.path)
            chunks = timeline(args.path)
        except ValueError as exc:
            print(f'::warning title=ResourceProfile::{exc}')
            return 1
        print(f'::notice title=ResourceProfile::{result}')
        for chunk in chunks:
            chunk = chunk[:1800].replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
            print(f'::notice title=ResourceTimeline::{chunk}')
        if warning:
            print(f'::warning title=ResourceProfile::{warning}')
        return 0
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda _signum, _frame: stop.set())
    signal.signal(signal.SIGINT, lambda _signum, _frame: stop.set())
    return 0 if capture(args.path, stop) else 1


if __name__ == '__main__':
    sys.exit(main())
