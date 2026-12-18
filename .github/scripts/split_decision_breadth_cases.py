#!/usr/bin/env python3
"""Assign frozen benchmark cases to leakage-safe splits before annotation/evaluation.

Records connected by exact target FEN, source game ID, or optional family ID are
kept in the same split. Assignment is deterministic and label-blind. Calibration
pilot manifests are explicitly refused and must never become benchmark splits.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from collections import Counter
from typing import Any

PILOT_SEED = "decision-breadth-annotation-pilot-v1"


class SplitError(ValueError):
    pass


def _required_record_fields(record: Any, line_number: int) -> tuple[str, str, dict[str, Any]]:
    if not isinstance(record, dict):
        raise SplitError(f"line_{line_number}:candidate_must_be_an_object")
    case_id = record.get("caseId")
    if not isinstance(case_id, str) or not case_id.strip():
        raise SplitError(f"line_{line_number}:missing_case_id")
    provenance = record.get("provenance")
    position = record.get("position")
    transform = record.get("positionTransform")
    grouping = record.get("grouping")
    if not all(isinstance(item, dict) for item in (provenance, position, transform, grouping)):
        raise SplitError(f"line_{line_number}:missing_validated_manifest_fields")
    fen = position.get("fen")
    if not isinstance(fen, str) or not fen.strip():
        raise SplitError(f"line_{line_number}:missing_target_fen")
    fen_fields = fen.split()
    if len(fen_fields) != 6:
        raise SplitError(f"line_{line_number}:target_fen_must_have_six_fields")
    if transform.get("targetPositionValidated") is not True:
        raise SplitError(f"line_{line_number}:target_position_not_validated")
    sampling = provenance.get("sampling")
    if isinstance(sampling, dict) and sampling.get("seed") == PILOT_SEED:
        raise SplitError("calibration_pilot_must_not_be_split")
    game_id = grouping.get("gameId")
    family_id = grouping.get("familyId")
    keys = [
        f"fen:{' '.join(fen_fields)}",
        f"board-state:{' '.join(fen_fields[:4])}",
    ]
    if isinstance(game_id, str) and game_id.strip():
        keys.append(f"game:{game_id.strip()}")
    if isinstance(family_id, str) and family_id.strip():
        keys.append(f"family:{family_id.strip()}")
    return case_id.strip(), fen, {"record": record, "keys": keys}


def _split_name(group_keys: list[str], seed: str, dev_pct: int, val_pct: int) -> str:
    canonical = json.dumps(sorted(group_keys), ensure_ascii=False, separators=(",", ":"))
    digest = hashlib.sha256(f"{seed}\0{canonical}".encode("utf-8")).digest()
    bucket = int.from_bytes(digest[:8], "big") % 100
    if bucket < dev_pct:
        return "development"
    if bucket < dev_pct + val_pct:
        return "validation"
    return "test"


def assign_splits(
    records: list[dict[str, Any]],
    seed: str,
    development_percent: int = 70,
    validation_percent: int = 15,
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    if not seed.strip():
        raise SplitError("seed_must_not_be_empty")
    if not (1 <= development_percent <= 98):
        raise SplitError("development_percent_out_of_range")
    if not (1 <= validation_percent <= 98):
        raise SplitError("validation_percent_out_of_range")
    if development_percent + validation_percent >= 100:
        raise SplitError("development_and_validation_must_leave_test_share")
    if not records:
        raise SplitError("no_cases_provided")

    parsed: list[tuple[str, dict[str, Any], list[str]]] = []
    ids: set[str] = set()
    parent: list[int] = []
    key_owner: dict[str, int] = {}

    def find(index: int) -> int:
        while parent[index] != index:
            parent[index] = parent[parent[index]]
            index = parent[index]
        return index

    def union(left: int, right: int) -> None:
        root_left, root_right = find(left), find(right)
        if root_left != root_right:
            parent[max(root_left, root_right)] = min(root_left, root_right)

    for line_number, record in enumerate(records, start=1):
        case_id, _fen, details = _required_record_fields(record, line_number)
        if case_id in ids:
            raise SplitError(f"duplicate_case_id:{case_id}")
        ids.add(case_id)
        index = len(parsed)
        parent.append(index)
        keys = details["keys"]
        parsed.append((case_id, details["record"], keys))
        for key in keys:
            previous = key_owner.setdefault(key, index)
            union(index, previous)

    components: dict[int, set[str]] = {}
    members: dict[int, list[int]] = {}
    for index, (_case_id, _record, keys) in enumerate(parsed):
        root = find(index)
        components.setdefault(root, set()).update(keys)
        members.setdefault(root, []).append(index)

    if len(components) < 3:
        raise SplitError("need_at_least_three_independent_groups_before_splitting")

    assigned: list[dict[str, Any]] = []
    counts: Counter[str] = Counter()
    group_counts: Counter[str] = Counter()
    for root, indexes in members.items():
        group_keys = sorted(components[root])
        split = _split_name(group_keys, seed, development_percent, validation_percent)
        counts[split] += len(indexes)
        group_counts[split] += 1
        for index in indexes:
            _case_id, record, _keys = parsed[index]
            output = dict(record)
            output["split"] = split
            assigned.append(output)

    if any(counts[name] == 0 for name in ("development", "validation", "test")):
        raise SplitError(
            "at_least_one_split_is_empty; increase the frozen dataset or choose a new seed before annotation"
        )

    assigned.sort(key=lambda record: str(record["caseId"]))
    summary = {
        "assignment": "sha256-group-keys-v1",
        "seed": seed,
        "sharesPercent": {
            "development": development_percent,
            "validation": validation_percent,
            "test": 100 - development_percent - validation_percent,
        },
        "caseCountBySplit": dict(sorted(counts.items())),
        "groupCountBySplit": dict(sorted(group_counts.items())),
        "independentGroupCount": len(components),
        "groupingKeys": [
            "exact_target_fen",
            "position_state_fen_fields_1_to_4",
            "source_game_id",
            "optional_family_id",
        ],
    }
    return assigned, summary


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", required=True)
    parser.add_argument("--development-percent", type=int, default=70)
    parser.add_argument("--validation-percent", type=int, default=15)
    args = parser.parse_args()

    records: list[dict[str, Any]] = []
    try:
        for line_number, line in enumerate(sys.stdin, start=1):
            if not line.strip():
                continue
            try:
                record = json.loads(line)
            except json.JSONDecodeError as exc:
                raise SplitError(f"line_{line_number}:invalid_json") from exc
            records.append(record)
        assigned, summary = assign_splits(
            records,
            args.seed,
            development_percent=args.development_percent,
            validation_percent=args.validation_percent,
        )
    except SplitError as exc:
        print(f"split assignment failed: {exc}", file=sys.stderr)
        return 2

    for record in assigned:
        print(json.dumps(record, ensure_ascii=False, sort_keys=True))
    print(json.dumps(summary, ensure_ascii=False, sort_keys=True), file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
