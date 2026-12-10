#!/usr/bin/env python3
"""Create a blinded, source-free annotation packet and a private crosswalk.

The packet is an allowlist projection of validated cases. Lichess IDs, solution
moves, themes, ratings, popularity, game URLs, engine data and classifier output
are never copied. Keep --crosswalk private from annotators until their initial
labels are locked.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import sys
from pathlib import Path
from typing import Any

try:
    import chess
except ImportError as exc:  # pragma: no cover - exercised by CLI environment
    raise SystemExit(
        "python-chess is required; install .github/scripts/requirements-decision-breadth.txt"
    ) from exc

UCI_MOVE = re.compile(r"^[a-h][1-8][a-h][1-8][qrbn]?$")


class PacketError(ValueError):
    pass


def make_packet(
    records: list[dict[str, Any]],
    salt: bytes,
    protocol_version: str,
    context: str,
    instruction: str,
) -> tuple[list[dict[str, Any]], list[dict[str, str]]]:
    if len(salt) < 32:
        raise PacketError("salt_must_contain_at_least_32_bytes")
    if not protocol_version.strip() or not instruction.strip():
        raise PacketError("protocol_version_and_instruction_are_required")
    if context not in {"tactical-puzzle", "game-retry", "plan-choice"}:
        raise PacketError("unsupported_annotation_context")

    packet: list[dict[str, Any]] = []
    crosswalk: list[dict[str, str]] = []
    seen_ids: set[str] = set()
    seen_aliases: set[str] = set()

    for line_number, record in enumerate(records, start=1):
        if not isinstance(record, dict):
            raise PacketError(f"line_{line_number}:case_must_be_an_object")
        case_id = record.get("caseId")
        position = record.get("position")
        transform = record.get("positionTransform")
        if not isinstance(case_id, str) or not case_id.strip():
            raise PacketError(f"line_{line_number}:missing_case_id")
        if not isinstance(position, dict) or not isinstance(transform, dict):
            raise PacketError(f"line_{line_number}:missing_validated_position")
        if transform.get("targetPositionValidated") is not True:
            raise PacketError(f"line_{line_number}:target_position_not_validated")

        fen = position.get("fen")
        side_to_move = position.get("sideToMove")
        legal_moves = position.get("legalMovesUci")
        if not isinstance(fen, str) or not fen.strip():
            raise PacketError(f"line_{line_number}:missing_target_fen")
        if side_to_move not in {"w", "b"}:
            raise PacketError(f"line_{line_number}:invalid_side_to_move")
        fen_fields = fen.split()
        if len(fen_fields) != 6:
            raise PacketError(f"line_{line_number}:target_fen_must_have_six_fields")
        try:
            board = chess.Board(fen)
        except ValueError as exc:
            raise PacketError(f"line_{line_number}:invalid_target_fen") from exc
        if not board.is_valid():
            raise PacketError(f"line_{line_number}:target_position_not_rules_valid")
        expected_side = "w" if board.turn == chess.WHITE else "b"
        if side_to_move != expected_side:
            raise PacketError(f"line_{line_number}:side_to_move_disagrees_with_fen")
        if (
            not isinstance(legal_moves, list)
            or not legal_moves
            or not all(isinstance(move, str) and move.strip() for move in legal_moves)
        ):
            raise PacketError(f"line_{line_number}:missing_complete_legal_move_list")
        normalized_legal_moves = [move.strip().lower() for move in legal_moves]
        if any(UCI_MOVE.fullmatch(move) is None for move in normalized_legal_moves):
            raise PacketError(f"line_{line_number}:malformed_legal_uci")
        normalized_legal_moves.sort()
        if len(set(normalized_legal_moves)) != len(normalized_legal_moves):
            raise PacketError(f"line_{line_number}:duplicate_legal_moves")
        expected_legal_moves = sorted(move.uci() for move in board.legal_moves)
        if normalized_legal_moves != expected_legal_moves:
            raise PacketError(f"line_{line_number}:legal_move_list_not_complete_or_consistent")

        normalized_case_id = case_id.strip()
        if normalized_case_id in seen_ids:
            raise PacketError(f"duplicate_case_id:{normalized_case_id}")
        seen_ids.add(normalized_case_id)
        digest = hmac.new(salt, normalized_case_id.encode("utf-8"), hashlib.sha256).hexdigest()[:24]
        alias = f"case-{digest}"
        if alias in seen_aliases:
            raise PacketError("anonymous_id_collision")
        seen_aliases.add(alias)

        packet.append(
            {
                "annotationCaseId": alias,
                "protocolVersion": protocol_version.strip(),
                "context": context,
                "instruction": instruction.strip(),
                "position": {
                    "fen": " ".join(fen.split()),
                    "sideToMove": side_to_move,
                    "legalMovesUci": normalized_legal_moves,
                },
                "review": {
                    "annotatorId": "",
                    "allLegalMovesReviewed": False,
                    "moveJudgements": [
                        {
                            "moveUci": move,
                            "reviewed": False,
                            "status": None,
                            "rationale": "",
                            "confidence": None,
                        }
                        for move in normalized_legal_moves
                    ],
                    "breadthLabel": None,
                    "rationale": "",
                    "confidence": None,
                },
            }
        )
        crosswalk.append({"annotationCaseId": alias, "caseId": normalized_case_id})

    if not packet:
        raise PacketError("no_cases_provided")
    packet.sort(key=lambda row: row["annotationCaseId"])
    crosswalk.sort(key=lambda row: row["annotationCaseId"])
    return packet, crosswalk


def _read_jsonl() -> list[dict[str, Any]]:
    records = []
    for line_number, line in enumerate(sys.stdin, start=1):
        if not line.strip():
            continue
        try:
            record = json.loads(line)
        except json.JSONDecodeError as exc:
            raise PacketError(f"line_{line_number}:invalid_json") from exc
        if not isinstance(record, dict):
            raise PacketError(f"line_{line_number}:case_must_be_an_object")
        records.append(record)
    return records


def _write_private_crosswalk(path: Path, rows: list[dict[str, str]]) -> None:
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    descriptor = os.open(path, flags, 0o600)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as stream:
            for row in rows:
                stream.write(json.dumps(row, ensure_ascii=False, sort_keys=True) + "\n")
    except Exception:
        path.unlink(missing_ok=True)
        raise


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--salt-file", required=True, type=Path)
    parser.add_argument("--crosswalk", required=True, type=Path)
    parser.add_argument("--protocol-version", required=True)
    parser.add_argument("--context", required=True, choices=("tactical-puzzle", "game-retry", "plan-choice"))
    parser.add_argument("--instruction-file", required=True, type=Path)
    args = parser.parse_args()

    try:
        salt = args.salt_file.read_bytes()
        instruction = args.instruction_file.read_text(encoding="utf-8")
        packet, crosswalk = make_packet(
            _read_jsonl(), salt, args.protocol_version, args.context, instruction
        )
        _write_private_crosswalk(args.crosswalk, crosswalk)
    except (OSError, PacketError) as exc:
        print(f"annotation packet preparation failed: {exc}", file=sys.stderr)
        return 2

    for record in packet:
        print(json.dumps(record, ensure_ascii=False, sort_keys=True))
    print(
        json.dumps(
            {
                "packetCaseCount": len(packet),
                "crosswalkPath": str(args.crosswalk),
                "crosswalkPermissions": "created with mode 0600; keep private until initial labels are locked",
                "sourceAndEngineFieldsIncluded": False,
            },
            ensure_ascii=False,
            sort_keys=True,
        ),
        file=sys.stderr,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
