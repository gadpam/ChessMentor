#!/usr/bin/env python3
"""Validate two blinded review sheets and derive conservative initial labels.

This tool does not adjudicate disagreement. Any move-level disagreement stays
UNRESOLVED and is flagged for an independent third reviewer.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from typing import Any

MOVE_STATUSES = {"ACCEPTABLE", "NOT_ACCEPTABLE", "UNCERTAIN"}
CONFIDENCE = {"HIGH", "MEDIUM", "LOW"}
BREADTH_LABELS = {"SINGLE_ACCEPTABLE_MOVE", "MULTIPLE_ACCEPTABLE_MOVES", "UNRESOLVED"}
UCI_MOVE = re.compile(r"^[a-h][1-8][a-h][1-8][qrbn]?$")


class ReconciliationError(ValueError):
    pass


def _read_cases(lines: list[str], source_name: str) -> dict[str, dict[str, Any]]:
    cases: dict[str, dict[str, Any]] = {}
    for line_number, line in enumerate(lines, start=1):
        if not line.strip():
            continue
        try:
            case = json.loads(line)
        except json.JSONDecodeError as exc:
            raise ReconciliationError(f"{source_name}:line_{line_number}:invalid_json") from exc
        if not isinstance(case, dict):
            raise ReconciliationError(f"{source_name}:line_{line_number}:case_must_be_an_object")
        alias = case.get("annotationCaseId")
        if not isinstance(alias, str) or not alias.strip():
            raise ReconciliationError(f"{source_name}:line_{line_number}:missing_annotation_case_id")
        alias = alias.strip()
        if alias in cases:
            raise ReconciliationError(f"{source_name}:duplicate_annotation_case_id:{alias}")
        cases[alias] = case
    return cases


def _review_map(case: dict[str, Any], alias: str) -> tuple[str, dict[str, dict[str, Any]]]:
    review = case.get("review")
    position = case.get("position")
    if not isinstance(review, dict) or not isinstance(position, dict):
        raise ReconciliationError(f"{alias}:missing_review_or_position")
    fen = position.get("fen")
    side_to_move = position.get("sideToMove")
    if (
        not isinstance(fen, str)
        or not fen.strip()
        or not isinstance(side_to_move, str)
        or side_to_move not in {"w", "b"}
    ):
        raise ReconciliationError(f"{alias}:malformed_position_fields")
    annotator_id = review.get("annotatorId")
    if not isinstance(annotator_id, str) or not annotator_id.strip():
        raise ReconciliationError(f"{alias}:missing_annotator_id")
    legal_moves = position.get("legalMovesUci")
    if not isinstance(legal_moves, list) or not legal_moves:
        raise ReconciliationError(f"{alias}:missing_legal_moves")
    normalized_legal = [move.strip().lower() for move in legal_moves if isinstance(move, str)]
    if (
        len(normalized_legal) != len(legal_moves)
        or len(set(normalized_legal)) != len(legal_moves)
        or any(UCI_MOVE.fullmatch(move) is None for move in normalized_legal)
    ):
        raise ReconciliationError(f"{alias}:malformed_or_duplicate_legal_moves")

    judgements = review.get("moveJudgements")
    if not isinstance(judgements, list):
        raise ReconciliationError(f"{alias}:move_judgements_must_be_a_list")
    judgement_map: dict[str, dict[str, Any]] = {}
    for judgement in judgements:
        if not isinstance(judgement, dict):
            raise ReconciliationError(f"{alias}:move_judgement_must_be_an_object")
        move = judgement.get("moveUci")
        if not isinstance(move, str):
            raise ReconciliationError(f"{alias}:move_judgement_missing_uci")
        move = move.strip().lower()
        if move in judgement_map:
            raise ReconciliationError(f"{alias}:duplicate_move_judgement:{move}")
        if move not in normalized_legal:
            raise ReconciliationError(f"{alias}:judgement_for_illegal_move:{move}")
        reviewed = judgement.get("reviewed")
        status = judgement.get("status")
        rationale = judgement.get("rationale")
        confidence = judgement.get("confidence")
        if not isinstance(reviewed, bool):
            raise ReconciliationError(f"{alias}:{move}:reviewed_must_be_boolean")
        if reviewed:
            if not isinstance(status, str) or status not in MOVE_STATUSES:
                raise ReconciliationError(f"{alias}:{move}:invalid_reviewed_status")
            if not isinstance(rationale, str) or not rationale.strip():
                raise ReconciliationError(f"{alias}:{move}:rationale_required")
            if not isinstance(confidence, str) or confidence not in CONFIDENCE:
                raise ReconciliationError(f"{alias}:{move}:invalid_confidence")
        elif status is not None or (isinstance(rationale, str) and rationale.strip()) or confidence is not None:
            raise ReconciliationError(f"{alias}:{move}:unreviewed_move_has_review_data")
        judgement_map[move] = judgement

    if set(judgement_map) != set(normalized_legal):
        raise ReconciliationError(f"{alias}:judgements_must_cover_exact_legal_move_set")
    all_reviewed = all(item["reviewed"] for item in judgement_map.values())
    if review.get("allLegalMovesReviewed") is not all_reviewed:
        raise ReconciliationError(f"{alias}:all_legal_moves_reviewed_flag_mismatch")
    label = review.get("breadthLabel")
    if label is not None and (not isinstance(label, str) or label not in BREADTH_LABELS):
        raise ReconciliationError(f"{alias}:invalid_submitted_breadth_label")
    rationale = review.get("rationale")
    if rationale is not None and not isinstance(rationale, str):
        raise ReconciliationError(f"{alias}:invalid_overall_rationale")
    confidence = review.get("confidence")
    if confidence is not None and (not isinstance(confidence, str) or confidence not in CONFIDENCE):
        raise ReconciliationError(f"{alias}:invalid_overall_confidence")
    return annotator_id.strip(), judgement_map


def _public_review(
    case: dict[str, Any], judgement_map: dict[str, dict[str, Any]], derived_label: str
) -> dict[str, Any]:
    review = case["review"]
    return {
        "annotatorId": review["annotatorId"].strip(),
        "allLegalMovesReviewed": review["allLegalMovesReviewed"],
        "moveJudgements": [
            {
                "moveUci": move,
                "reviewed": judgement_map[move]["reviewed"],
                "status": judgement_map[move]["status"],
                "rationale": judgement_map[move].get("rationale", ""),
                "confidence": judgement_map[move].get("confidence"),
            }
            for move in sorted(judgement_map)
        ],
        "breadthLabel": review.get("breadthLabel"),
        "derivedBreadthLabel": derived_label,
        "rationale": review.get("rationale", ""),
        "confidence": review.get("confidence"),
    }


def _derive_label(judgements: dict[str, dict[str, Any]]) -> str:
    accepted = sum(item.get("status") == "ACCEPTABLE" for item in judgements.values())
    if accepted >= 2:
        return "MULTIPLE_ACCEPTABLE_MOVES"
    if accepted == 1 and all(item.get("reviewed") for item in judgements.values()):
        if all(item.get("status") in {"ACCEPTABLE", "NOT_ACCEPTABLE"} for item in judgements.values()):
            return "SINGLE_ACCEPTABLE_MOVE"
    return "UNRESOLVED"


def reconcile(
    first_lines: list[str], second_lines: list[str]
) -> list[dict[str, Any]]:
    first = _read_cases(first_lines, "annotator_a")
    second = _read_cases(second_lines, "annotator_b")
    if not first or not second:
        raise ReconciliationError("both_annotator_sheets_must_contain_cases")
    if set(first) != set(second):
        missing_first = sorted(set(second) - set(first))
        missing_second = sorted(set(first) - set(second))
        raise ReconciliationError(
            f"case_sets_differ:missing_from_a={missing_first}:missing_from_b={missing_second}"
        )

    output: list[dict[str, Any]] = []
    for alias in sorted(first):
        case_a, case_b = first[alias], second[alias]
        for field in ("protocolVersion", "context", "instruction", "position"):
            if case_a.get(field) != case_b.get(field):
                raise ReconciliationError(f"{alias}:annotator_packets_differ_in_{field}")
            if field != "position" and (
                not isinstance(case_a.get(field), str) or not case_a[field].strip()
            ):
                raise ReconciliationError(f"{alias}:missing_{field}")
        annotator_a, judgements_a = _review_map(case_a, alias)
        annotator_b, judgements_b = _review_map(case_b, alias)
        if annotator_a == annotator_b:
            raise ReconciliationError(f"{alias}:annotator_ids_must_be_distinct")

        derived_a = _derive_label(judgements_a)
        derived_b = _derive_label(judgements_b)
        label_mismatches = []
        for case, annotator_id, derived in (
            (case_a, annotator_a, derived_a),
            (case_b, annotator_b, derived_b),
        ):
            submitted = case["review"].get("breadthLabel")
            if submitted is not None and submitted != derived:
                label_mismatches.append(
                    {"annotatorId": annotator_id, "submitted": submitted, "derived": derived}
                )

        disagreements = []
        consensus_judgements: dict[str, dict[str, Any]] = {}
        for move in sorted(judgements_a):
            a, b = judgements_a[move], judgements_b[move]
            if a["reviewed"] != b["reviewed"] or a["status"] != b["status"]:
                disagreements.append(
                    {
                        "moveUci": move,
                        "annotatorA": {"reviewed": a["reviewed"], "status": a["status"]},
                        "annotatorB": {"reviewed": b["reviewed"], "status": b["status"]},
                    }
                )
            consensus_judgements[move] = {
                "reviewed": a["reviewed"] and b["reviewed"],
                "status": a["status"] if a["status"] == b["status"] else None,
            }

        if disagreements:
            label = "UNRESOLVED"
            reason = "MOVE_LEVEL_DISAGREEMENT"
        elif label_mismatches:
            label = "UNRESOLVED"
            reason = "SUBMITTED_LABEL_CONFLICT"
        else:
            label = _derive_label(consensus_judgements)
            if label == "UNRESOLVED":
                reason = "INCOMPLETE_OR_UNCERTAIN_REVIEW"
            else:
                reason = None

        output.append(
            {
                "annotationCaseId": alias,
                "protocolVersion": case_a["protocolVersion"],
                "context": case_a["context"],
                "position": {
                    "fen": " ".join(case_a["position"]["fen"].split()),
                    "sideToMove": case_a["position"]["sideToMove"],
                    "legalMovesUci": sorted(judgements_a),
                },
                "initialReviews": [
                    _public_review(case_a, judgements_a, derived_a),
                    _public_review(case_b, judgements_b, derived_b),
                ],
                "consensus": {
                    "breadthLabel": label,
                    "reason": reason,
                    "adjudicationRequired": bool(disagreements or label_mismatches),
                    "submittedLabelMismatches": label_mismatches,
                    "allLegalMovesReviewedByBoth": all(
                        item["reviewed"] for item in consensus_judgements.values()
                    ),
                    "agreedAcceptableMovesUci": sorted(
                        move
                        for move, item in consensus_judgements.items()
                        if item["status"] == "ACCEPTABLE"
                    ),
                    "disagreements": disagreements,
                },
            }
        )
    return output


def agreement_summary(results: list[dict[str, Any]]) -> dict[str, Any]:
    labels = ("ACCEPTABLE", "NOT_ACCEPTABLE", "UNCERTAIN")
    breadth_labels = ("SINGLE_ACCEPTABLE_MOVE", "MULTIPLE_ACCEPTABLE_MOVES", "UNRESOLVED")
    confusion = {left: {right: 0 for right in labels} for left in labels}
    label_confusion = {left: {right: 0 for right in breadth_labels} for left in breadth_labels}
    compared = 0
    total_move_rows = 0
    move_agreements = 0
    complete_cases = 0
    complete_profile_agreements = 0
    derived_label_agreements = 0

    for case in results:
        reviews = case["initialReviews"]
        review_a, review_b = reviews
        label_a = review_a["derivedBreadthLabel"]
        label_b = review_b["derivedBreadthLabel"]
        label_confusion[label_a][label_b] += 1
        if label_a == label_b:
            derived_label_agreements += 1
        map_a = {item["moveUci"]: item for item in review_a["moveJudgements"]}
        map_b = {item["moveUci"]: item for item in review_b["moveJudgements"]}
        total_move_rows += len(map_a)
        profile_agrees = True
        all_reviewed_by_both = True
        for move in sorted(map_a):
            a, b = map_a[move], map_b[move]
            if a["reviewed"] != b["reviewed"] or a["status"] != b["status"]:
                profile_agrees = False
            if not (a["reviewed"] and b["reviewed"]):
                all_reviewed_by_both = False
            else:
                confusion[a["status"]][b["status"]] += 1
                compared += 1
                if a["status"] == b["status"]:
                    move_agreements += 1
        if all_reviewed_by_both:
            complete_cases += 1
            if profile_agrees:
                complete_profile_agreements += 1

    expected_agreement = None
    observed_agreement = (move_agreements / compared) if compared else None
    if compared:
        marginals_a = {label: sum(confusion[label].values()) for label in labels}
        marginals_b = {
            label: sum(confusion[row][label] for row in labels) for label in labels
        }
        expected = sum(marginals_a[label] * marginals_b[label] for label in labels) / (compared * compared)
        expected_agreement = expected
    kappa = None
    if observed_agreement is not None and expected_agreement is not None and expected_agreement < 1:
        kappa = (observed_agreement - expected_agreement) / (1 - expected_agreement)

    return {
        "metric": "initial_inter_annotator_agreement_not_classifier_accuracy",
        "caseCount": len(results),
        "completeReviewCases": complete_cases,
        "completeMoveProfileAgreement": {
            "count": complete_profile_agreements,
            "rate": (complete_profile_agreements / complete_cases) if complete_cases else None,
        },
        "derivedLabelAgreement": {
            "count": derived_label_agreements,
            "rate": (derived_label_agreements / len(results)) if results else None,
        },
        "totalLegalMoveRows": total_move_rows,
        "reviewedMovePairs": compared,
        "moveRowsNotReviewedByBoth": total_move_rows - compared,
        "rawMoveAgreementRate": observed_agreement,
        "cohenKappa": kappa,
        "moveConfusionMatrix": confusion,
        "derivedLabelConfusionMatrix": label_confusion,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--annotator-a", required=True, type=argparse.FileType("r", encoding="utf-8"))
    parser.add_argument("--annotator-b", required=True, type=argparse.FileType("r", encoding="utf-8"))
    args = parser.parse_args()
    try:
        result = reconcile(args.annotator_a.readlines(), args.annotator_b.readlines())
    except ReconciliationError as exc:
        print(f"annotation reconciliation failed: {exc}", file=sys.stderr)
        return 2
    for case in result:
        print(json.dumps(case, ensure_ascii=False, sort_keys=True))
    print(json.dumps(agreement_summary(result), ensure_ascii=False, sort_keys=True), file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
