#!/usr/bin/env python3
"""Validate candidate FENs and Lichess move transformations with python-chess.

Reads selector JSONL from stdin, emits validated JSONL to stdout, exclusions to
--excluded, and a summary to stderr. This checks chess legality only; it does
not create labels or assign benchmark splits.
"""

from __future__ import annotations

import argparse
import json
import platform
import re
import sys
from collections import Counter
from typing import TextIO
from urllib.parse import urlparse

try:
    import chess
except ImportError as exc:  # pragma: no cover - exercised by CLI environment
    raise SystemExit(
        "python-chess is required; install .github/scripts/requirements-decision-breadth.txt"
    ) from exc

GAME_ID = re.compile(r"^[A-Za-z0-9]{8}$")


def _game_id(game_url: str) -> str:
    parsed = urlparse(game_url)
    if parsed.scheme != "https" or parsed.netloc.lower() != "lichess.org":
        raise ValueError("game_url_not_canonical_lichess_https")
    parts = parsed.path.strip("/").split("/")
    if not parts or GAME_ID.fullmatch(parts[0]) is None:
        raise ValueError("game_url_missing_standard_game_id")
    if len(parts) > 2 or (len(parts) == 2 and parts[1] not in {"white", "black"}):
        raise ValueError("game_url_has_unexpected_path")
    return parts[0]


def validate_candidate(candidate: dict[str, object]) -> dict[str, object]:
    provenance = candidate.get("provenance")
    transform = candidate.get("positionTransform")
    if not isinstance(provenance, dict) or not isinstance(transform, dict):
        raise ValueError("candidate_missing_provenance_or_transform")

    source_fen = provenance.get("sourceFen")
    raw_moves = provenance.get("sourceMovesUci")
    game_url = provenance.get("gameUrl")
    if not isinstance(source_fen, str) or not isinstance(raw_moves, list) or not raw_moves:
        raise ValueError("candidate_missing_source_fen_or_moves")
    if not all(isinstance(move, str) for move in raw_moves):
        raise ValueError("source_moves_must_be_uci_strings")
    if not isinstance(game_url, str):
        raise ValueError("candidate_missing_game_url")

    try:
        board = chess.Board(source_fen)
    except ValueError as exc:
        raise ValueError("source_fen_parse_error") from exc
    if not board.is_valid():
        raise ValueError("source_fen_is_not_a_valid_chess_position")

    expected_setup_move = raw_moves[0]
    if transform.get("setupMoveUci") != expected_setup_move:
        raise ValueError("setup_move_does_not_match_raw_source_moves")

    moves: list[chess.Move] = []
    for index, move_uci in enumerate(raw_moves):
        try:
            move = chess.Move.from_uci(move_uci)
        except ValueError as exc:
            raise ValueError(f"invalid_uci_at_source_move_{index}") from exc
        if move not in board.legal_moves:
            raise ValueError(f"illegal_source_move_at_index_{index}")
        moves.append(move)
        board.push(move)

    target_board = chess.Board(source_fen)
    target_board.push(moves[0])
    target_fen = target_board.fen(en_passant="fen")
    legal_moves = sorted(move.uci() for move in target_board.legal_moves)
    resolved_game_id = _game_id(game_url)

    result = dict(candidate)
    result["position"] = {
        "fen": target_fen,
        "sideToMove": "w" if target_board.turn == chess.WHITE else "b",
        "legalMovesUci": legal_moves,
    }
    result["positionTransform"] = {
        **transform,
        "setupMoveUci": expected_setup_move,
        "solverStartsAtMoveIndex": 1,
        "targetPositionValidated": True,
        "validator": f"python-chess-{chess.__version__}",
        "pythonVersion": platform.python_version(),
        "allSourceMovesLegal": True,
    }
    result["grouping"] = {"gameId": resolved_game_id}
    return result


def _arguments() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--excluded",
        required=True,
        type=argparse.FileType("w", encoding="utf-8"),
        help="path for excluded candidate JSONL with reason (do not overwrite source)",
    )
    return parser.parse_args()


def _emit(stream: TextIO, record: dict[str, object]) -> None:
    stream.write(json.dumps(record, ensure_ascii=False, sort_keys=True) + "\n")


def main() -> int:
    args = _arguments()
    excluded: TextIO = args.excluded
    counts: Counter[str] = Counter()
    for line_number, line in enumerate(sys.stdin, start=1):
        if not line.strip():
            continue
        counts["input"] += 1
        try:
            candidate = json.loads(line)
            if not isinstance(candidate, dict):
                raise ValueError("candidate_json_must_be_an_object")
            validated = validate_candidate(candidate)
        except (json.JSONDecodeError, ValueError) as exc:
            reason = "invalid_candidate_json" if isinstance(exc, json.JSONDecodeError) else str(exc)
            _emit(excluded, {"line": line_number, "reason": reason, "raw": line.rstrip("\n")})
            counts[f"excluded:{reason}"] += 1
            continue
        _emit(sys.stdout, validated)
        counts["validated"] += 1

    print(json.dumps(dict(sorted(counts.items())), sort_keys=True), file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
