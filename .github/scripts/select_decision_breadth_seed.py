#!/usr/bin/env python3
"""Select a deterministic, unlabelled pilot from a Lichess puzzle CSV stream.

The output is a candidate manifest only: it does not validate chess legality,
resolve the target FEN, or provide ground-truth DecisionBreadth labels.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import heapq
import json
import re
import sys
from collections import Counter
from datetime import date
from typing import Iterable, TextIO

DEFAULT_SEED = "decision-breadth-annotation-pilot-v1"
DEFAULT_COUNT = 60
REQUIRED_COLUMNS = {"PuzzleId", "FEN", "Moves", "GameUrl"}
UCI_MOVE = re.compile(r"^[a-h][1-8][a-h][1-8][qrbn]?$", re.IGNORECASE)
SHA256_HEX = re.compile(r"^[0-9a-f]{64}$", re.IGNORECASE)


def _date(value: str) -> str:
    try:
        date.fromisoformat(value)
    except ValueError as exc:
        raise argparse.ArgumentTypeError("must be an ISO date YYYY-MM-DD") from exc
    return value


def _has_fen_shape(source_fen: str) -> bool:
    fields = source_fen.split()
    if len(fields) != 6:
        return False
    board, side, castling, en_passant, halfmove, fullmove = fields
    ranks = board.split("/")
    if len(ranks) != 8:
        return False
    for rank in ranks:
        if not rank or any(char not in "pnbrqkPNBRQK12345678" for char in rank):
            return False
        if sum(int(char) if char.isdigit() else 1 for char in rank) != 8:
            return False
    if side not in {"w", "b"}:
        return False
    if castling != "-" and (
        any(char not in "KQkq" for char in castling) or len(set(castling)) != len(castling)
    ):
        return False
    if en_passant != "-" and re.fullmatch(r"[a-h][36]", en_passant) is None:
        return False
    if not halfmove.isdigit() or not fullmove.isdigit() or int(fullmove) < 1:
        return False
    return True


def _eligible_record(row: dict[str, str]) -> tuple[dict[str, object] | None, str | None]:
    puzzle_id = (row.get("PuzzleId") or "").strip()
    source_fen = (row.get("FEN") or "").strip()
    raw_moves = (row.get("Moves") or "").strip()
    game_url = (row.get("GameUrl") or "").strip()

    if not puzzle_id:
        return None, "missing_puzzle_id"
    if not source_fen or not _has_fen_shape(source_fen):
        return None, "missing_or_malformed_source_fen"
    if not game_url:
        return None, "missing_game_url"

    moves = raw_moves.split()
    if len(moves) < 2:
        return None, "fewer_than_two_moves"
    if any(UCI_MOVE.fullmatch(move) is None for move in moves):
        return None, "malformed_uci_move"

    return {
        "puzzleId": puzzle_id,
        "sourceFen": source_fen,
        "sourceMovesUci": moves,
        "gameUrl": game_url,
        "themes": (row.get("Themes") or "").strip().split(),
        "rating": (row.get("Rating") or "").strip() or None,
        "ratingDeviation": (row.get("RatingDeviation") or "").strip() or None,
        "popularity": (row.get("Popularity") or "").strip() or None,
        "nbPlays": (row.get("NbPlays") or "").strip() or None,
        "openingTags": (row.get("OpeningTags") or "").strip().split(),
        "dailyDate": (row.get("DailyDate") or "").strip() or None,
    }, None


def _priority(seed: str, puzzle_id: str) -> tuple[int, str]:
    digest = hashlib.sha256(f"{seed}\0{puzzle_id}".encode("utf-8")).hexdigest()
    return int(digest, 16), digest


def select_candidates(
    rows: Iterable[dict[str, str]], count: int, seed: str
) -> tuple[list[dict[str, object]], Counter[str], int]:
    """Return bottom-k by SHA-256(seed, PuzzleId), independent of CSV row order."""
    if count <= 0:
        raise ValueError("count must be positive")
    heap: list[tuple[int, str, str]] = []
    rejected: Counter[str] = Counter()
    eligible_count = 0

    for row in rows:
        record, reason = _eligible_record(row)
        if reason is not None:
            rejected[reason] += 1
            continue
        assert record is not None
        eligible_count += 1
        puzzle_id = str(record["puzzleId"])
        score, _ = _priority(seed, puzzle_id)
        serialized = json.dumps(record, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
        # The smallest hashes win; negation makes heap[0] the current largest hash.
        item = (-score, puzzle_id, serialized)
        if len(heap) < count:
            heapq.heappush(heap, item)
        elif item > heap[0]:
            heapq.heapreplace(heap, item)

    selected = []
    for negative_score, puzzle_id, serialized in heap:
        score = -negative_score
        record = json.loads(serialized)
        record["sampling"] = {
            "algorithm": "bottom-k-sha256-v1",
            "seed": seed,
            "sampleSize": count,
            "scoreSha256": f"{score:064x}",
        }
        selected.append(record)

    selected.sort(key=lambda record: (record["sampling"]["scoreSha256"], record["puzzleId"]))
    ids = [record["puzzleId"] for record in selected]
    if len(ids) != len(set(ids)):
        raise ValueError("duplicate PuzzleId among selected rows; inspect this source snapshot")
    return selected, rejected, eligible_count


def _read_csv(stream: TextIO) -> Iterable[dict[str, str]]:
    reader = csv.DictReader(stream)
    if reader.fieldnames:
        reader.fieldnames[0] = reader.fieldnames[0].removeprefix("\ufeff")
    if not reader.fieldnames or not REQUIRED_COLUMNS.issubset(reader.fieldnames):
        missing = sorted(REQUIRED_COLUMNS - set(reader.fieldnames or []))
        raise ValueError(f"CSV header is missing required columns: {', '.join(missing)}")
    return reader


def _arguments() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--count", type=int, default=DEFAULT_COUNT)
    parser.add_argument("--seed", default=DEFAULT_SEED)
    parser.add_argument("--source-page-last-updated", required=True, type=_date)
    parser.add_argument("--archive-retrieved-at", required=True, type=_date)
    parser.add_argument("--archive-sha256", required=True)
    args = parser.parse_args()
    if args.count <= 0:
        parser.error("--count must be positive")
    if not args.seed.strip():
        parser.error("--seed must not be empty")
    if not SHA256_HEX.fullmatch(args.archive_sha256):
        parser.error("--archive-sha256 must be a 64-character hexadecimal SHA-256")
    return args


def main() -> int:
    args = _arguments()
    try:
        selected, rejected, eligible_count = select_candidates(
            _read_csv(sys.stdin), args.count, args.seed
        )
    except (csv.Error, ValueError) as exc:
        print(f"seed selection failed: {exc}", file=sys.stderr)
        return 2

    if len(selected) != args.count:
        print(
            f"seed selection failed: requested {args.count}, found only {len(selected)} eligible rows",
            file=sys.stderr,
        )
        return 2

    snapshot = {
        "source": "lichess_db_puzzle.csv.zst",
        "license": "CC0-1.0",
        "sourcePageLastUpdated": args.source_page_last_updated,
        "archiveRetrievedAt": args.archive_retrieved_at,
        "archiveSha256": args.archive_sha256.lower(),
    }
    for record in selected:
        moves = record.pop("sourceMovesUci")
        output = {
            "caseId": f"lichess-puzzle:{record['puzzleId']}",
            "provenance": {**snapshot, **record, "sourceMovesUci": moves},
            "positionTransform": {
                "setupMoveUci": moves[0],
                "solverStartsAtMoveIndex": 1,
                "targetPositionValidated": False,
            },
        }
        print(json.dumps(output, ensure_ascii=False, sort_keys=True))

    summary = {
        "eligibleRows": eligible_count,
        "selectedRows": len(selected),
        "rejectedRowsByReason": dict(sorted(rejected.items())),
        "selection": "bottom-k SHA-256(seed + NUL + PuzzleId)",
    }
    print(json.dumps(summary, sort_keys=True), file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
