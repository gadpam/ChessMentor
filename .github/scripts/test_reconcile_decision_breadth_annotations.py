import copy
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import chess

from prepare_decision_breadth_annotation_packet import make_packet
from reconcile_decision_breadth_annotations import (
    ReconciliationError,
    agreement_summary,
    reconcile,
)


SALT = b"0123456789abcdef0123456789abcdef"
SCRIPT = Path(__file__).with_name("reconcile_decision_breadth_annotations.py")


def make_reviewed_pair():
    packet, _ = make_packet(
        [
            {
                "caseId": "case-source-private",
                "position": {
                    "fen": "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
                    "sideToMove": "w",
                    "legalMovesUci": sorted(
                        move.uci()
                        for move in chess.Board(
                            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
                        ).legal_moves
                    ),
                },
                "positionTransform": {"targetPositionValidated": True},
                "provenance": {"sourceMovesUci": ["e2e4", "e7e5"]},
            }
        ],
        SALT,
        "rubric-v0.1",
        "tactical-puzzle",
        "Review every legal first move.",
    )
    template = packet[0]
    return copy.deepcopy(template), copy.deepcopy(template)


def fill_review(case, annotator_id, statuses, label=None):
    review = case["review"]
    review["annotatorId"] = annotator_id
    reviewed_all = True
    for judgement in review["moveJudgements"]:
        move = judgement["moveUci"]
        status = statuses.get(move)
        if status is None:
            judgement.update(reviewed=False, status=None, rationale="", confidence=None)
            reviewed_all = False
        else:
            judgement.update(
                reviewed=True,
                status=status,
                rationale=f"Reasoning for {move}.",
                confidence="HIGH",
            )
    review["allLegalMovesReviewed"] = reviewed_all
    review["breadthLabel"] = label
    return case


class DecisionBreadthAnnotationReconciliationTest(unittest.TestCase):
    def _unanimous_statuses(self, accepted_moves):
        return {
            move.uci(): "ACCEPTABLE" if move.uci() in accepted_moves else "NOT_ACCEPTABLE"
            for move in chess.Board(
                "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
            ).legal_moves
        }

    def test_unanimous_fully_reviewed_single_move_yields_single_label(self):
        statuses = self._unanimous_statuses({"e2e4"})
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses, "SINGLE_ACCEPTABLE_MOVE")
        second = fill_review(second, "annotator-b", statuses, "SINGLE_ACCEPTABLE_MOVE")

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]

        self.assertEqual("SINGLE_ACCEPTABLE_MOVE", result["consensus"]["breadthLabel"])
        self.assertFalse(result["consensus"]["adjudicationRequired"])
        self.assertTrue(result["consensus"]["allLegalMovesReviewedByBoth"])

    def test_two_agreed_acceptable_moves_can_be_labeled_without_exhaustive_review(self):
        statuses = {"e2e4": "ACCEPTABLE", "d2d4": "ACCEPTABLE"}
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        second = fill_review(second, "annotator-b", statuses, "MULTIPLE_ACCEPTABLE_MOVES")

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]

        self.assertEqual("MULTIPLE_ACCEPTABLE_MOVES", result["consensus"]["breadthLabel"])
        self.assertFalse(result["consensus"]["allLegalMovesReviewedByBoth"])
        self.assertEqual(["d2d4", "e2e4"], result["consensus"]["agreedAcceptableMovesUci"])

    def test_any_move_level_disagreement_remains_unresolved_for_adjudication(self):
        first_statuses = self._unanimous_statuses({"e2e4"})
        second_statuses = dict(first_statuses)
        second_statuses["d2d4"] = "UNCERTAIN"
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", first_statuses, "SINGLE_ACCEPTABLE_MOVE")
        second = fill_review(second, "annotator-b", second_statuses, "UNRESOLVED")

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]

        self.assertEqual("UNRESOLVED", result["consensus"]["breadthLabel"])
        self.assertEqual("MOVE_LEVEL_DISAGREEMENT", result["consensus"]["reason"])
        self.assertTrue(result["consensus"]["adjudicationRequired"])
        self.assertTrue(result["consensus"]["disagreements"])

    def test_one_accepted_move_with_unreviewed_legal_moves_is_unresolved(self):
        statuses = {"e2e4": "ACCEPTABLE"}
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses)
        second = fill_review(second, "annotator-b", statuses)

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]

        self.assertEqual("UNRESOLVED", result["consensus"]["breadthLabel"])
        self.assertEqual("INCOMPLETE_OR_UNCERTAIN_REVIEW", result["consensus"]["reason"])

    def test_submitted_label_that_conflicts_with_move_judgements_is_not_trusted(self):
        statuses = self._unanimous_statuses({"e2e4"})
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        second = fill_review(second, "annotator-b", statuses, "SINGLE_ACCEPTABLE_MOVE")

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]

        self.assertEqual("UNRESOLVED", result["consensus"]["breadthLabel"])
        self.assertEqual("SUBMITTED_LABEL_CONFLICT", result["consensus"]["reason"])
        self.assertTrue(result["consensus"]["adjudicationRequired"])
        self.assertEqual(1, len(result["consensus"]["submittedLabelMismatches"]))

    def test_packets_must_be_identical_and_annotator_ids_distinct(self):
        first, second = make_reviewed_pair()
        statuses = {"e2e4": "ACCEPTABLE", "d2d4": "ACCEPTABLE"}
        first = fill_review(first, "same-id", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        second = fill_review(second, "same-id", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        with self.assertRaisesRegex(ReconciliationError, "annotator_ids_must_be_distinct"):
            reconcile([json.dumps(first)], [json.dumps(second)])

        second["review"]["annotatorId"] = "annotator-b"
        second["instruction"] = "different task"
        with self.assertRaisesRegex(ReconciliationError, "packets_differ_in_instruction"):
            reconcile([json.dumps(first)], [json.dumps(second)])

    def test_malformed_json_types_fail_closed_without_type_errors(self):
        first, second = make_reviewed_pair()
        first["review"]["annotatorId"] = "annotator-a"
        first["review"]["breadthLabel"] = []
        second["review"]["annotatorId"] = "annotator-b"
        with self.assertRaisesRegex(ReconciliationError, "invalid_submitted_breadth_label"):
            reconcile([json.dumps(first)], [json.dumps(second)])

        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", {"e2e4": "ACCEPTABLE"})
        second = fill_review(second, "annotator-b", {"e2e4": "ACCEPTABLE"})
        first["review"]["moveJudgements"][0].update(
            reviewed=True,
            status={"not": "a string"},
            rationale="reason",
            confidence="HIGH",
        )
        with self.assertRaisesRegex(ReconciliationError, "invalid_reviewed_status"):
            reconcile([json.dumps(first)], [json.dumps(second)])

    def test_reconciliation_output_is_source_free_even_if_input_has_extra_fields(self):
        statuses = self._unanimous_statuses({"e2e4"})
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses, "SINGLE_ACCEPTABLE_MOVE")
        second = fill_review(second, "annotator-b", statuses, "SINGLE_ACCEPTABLE_MOVE")
        first["sourceSolution"] = "e2e4 e7e5"
        first["position"]["hiddenRating"] = 2400
        second["position"]["hiddenRating"] = 2400
        first["review"]["engineAnalysis"] = {"score": 999}

        result = reconcile([json.dumps(first)], [json.dumps(second)])[0]
        encoded = json.dumps(result)

        self.assertNotIn("sourceSolution", encoded)
        self.assertNotIn("hiddenRating", encoded)
        self.assertNotIn("engineAnalysis", encoded)

    def test_different_case_sets_and_duplicate_moves_are_rejected(self):
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", {"e2e4": "ACCEPTABLE"})
        second = fill_review(second, "annotator-b", {"e2e4": "ACCEPTABLE"})
        second["annotationCaseId"] = "case-other"
        with self.assertRaisesRegex(ReconciliationError, "case_sets_differ"):
            reconcile([json.dumps(first)], [json.dumps(second)])

        first, second = make_reviewed_pair()
        statuses = {"e2e4": "ACCEPTABLE", "d2d4": "ACCEPTABLE"}
        first = fill_review(first, "annotator-a", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        second = fill_review(second, "annotator-b", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        first["review"]["moveJudgements"].append(first["review"]["moveJudgements"][0])
        with self.assertRaisesRegex(ReconciliationError, "duplicate_move_judgement"):
            reconcile([json.dumps(first)], [json.dumps(second)])

    def test_agreement_summary_uses_only_jointly_reviewed_moves_and_reports_denominators(self):
        first_statuses = self._unanimous_statuses({"e2e4"})
        second_statuses = dict(first_statuses)
        second_statuses["d2d4"] = "UNCERTAIN"
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", first_statuses)
        second = fill_review(second, "annotator-b", second_statuses)
        result = reconcile([json.dumps(first)], [json.dumps(second)])

        summary = agreement_summary(result)

        self.assertEqual(20, summary["totalLegalMoveRows"])
        self.assertEqual(20, summary["reviewedMovePairs"])
        self.assertEqual(0.95, summary["rawMoveAgreementRate"])
        self.assertEqual(1, summary["completeReviewCases"])
        self.assertEqual(0, summary["completeMoveProfileAgreement"]["count"])
        self.assertEqual(1, summary["derivedLabelConfusionMatrix"]["SINGLE_ACCEPTABLE_MOVE"]["UNRESOLVED"])
        self.assertEqual(
            "initial_inter_annotator_agreement_not_classifier_accuracy",
            summary["metric"],
        )

    def test_partial_review_is_not_reported_as_full_case_agreement(self):
        statuses = {"e2e4": "ACCEPTABLE", "d2d4": "ACCEPTABLE"}
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses)
        second = fill_review(second, "annotator-b", statuses)
        summary = agreement_summary(reconcile([json.dumps(first)], [json.dumps(second)]))

        self.assertEqual(0, summary["completeReviewCases"])
        self.assertEqual(0, summary["completeMoveProfileAgreement"]["count"])
        self.assertIsNone(summary["completeMoveProfileAgreement"]["rate"])
        self.assertEqual(2, summary["reviewedMovePairs"])
        self.assertEqual(18, summary["moveRowsNotReviewedByBoth"])

    def test_cli_reconciles_two_jsonl_review_sheets(self):
        statuses = {"e2e4": "ACCEPTABLE", "d2d4": "ACCEPTABLE"}
        first, second = make_reviewed_pair()
        first = fill_review(first, "annotator-a", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        second = fill_review(second, "annotator-b", statuses, "MULTIPLE_ACCEPTABLE_MOVES")
        with tempfile.TemporaryDirectory() as directory:
            first_path = Path(directory) / "a.jsonl"
            second_path = Path(directory) / "b.jsonl"
            first_path.write_text(json.dumps(first) + "\n", encoding="utf-8")
            second_path.write_text(json.dumps(second) + "\n", encoding="utf-8")
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--annotator-a",
                    str(first_path),
                    "--annotator-b",
                    str(second_path),
                ],
                text=True,
                capture_output=True,
                check=False,
            )

        self.assertEqual(0, result.returncode, result.stderr)
        merged = json.loads(result.stdout)
        self.assertEqual("MULTIPLE_ACCEPTABLE_MOVES", merged["consensus"]["breadthLabel"])


if __name__ == "__main__":
    unittest.main()
