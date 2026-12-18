import csv
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).parent
SELECTOR = SCRIPTS / "select_decision_breadth_seed.py"
VALIDATOR = SCRIPTS / "validate_decision_breadth_candidates.py"
PACKET = SCRIPTS / "prepare_decision_breadth_annotation_packet.py"
RECONCILER = SCRIPTS / "reconcile_decision_breadth_annotations.py"
CSV_COLUMNS = [
    "PuzzleId", "FEN", "Moves", "Rating", "RatingDeviation", "Popularity",
    "NbPlays", "Themes", "GameUrl", "OpeningTags", "DailyDate",
]
START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"


class DecisionBreadthAnnotationPipelineTest(unittest.TestCase):
    def test_snapshot_candidate_to_blind_dual_review_keeps_solution_out(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            csv_path = root / "puzzles.csv"
            candidates_path = root / "candidates.jsonl"
            exclusions_path = root / "excluded.jsonl"
            validated_path = root / "validated.jsonl"
            salt_path = root / "alias.salt"
            instruction_path = root / "instruction.txt"
            crosswalk_path = root / "private-crosswalk.jsonl"
            packet_path = root / "blind-packet.jsonl"
            review_a_path = root / "review-a.jsonl"
            review_b_path = root / "review-b.jsonl"
            reconciled_path = root / "reconciled.jsonl"
            summary_path = root / "agreement.json"

            row = {
                "PuzzleId": "PrivatePuzzleId",
                "FEN": START_FEN,
                "Moves": "e2e4 e7e5 g1f3",
                "Rating": "1800",
                "RatingDeviation": "80",
                "Popularity": "90",
                "NbPlays": "1000",
                "Themes": "fork middlegame",
                "GameUrl": "https://lichess.org/AbCd1234/white#1",
                "OpeningTags": "",
                "DailyDate": "",
            }
            with csv_path.open("w", newline="", encoding="utf-8") as stream:
                writer = csv.DictWriter(stream, fieldnames=CSV_COLUMNS)
                writer.writeheader()
                writer.writerow(row)

            with csv_path.open(encoding="utf-8") as stream:
                selected = subprocess.run(
                    [
                        sys.executable,
                        str(SELECTOR),
                        "--count", "1",
                        "--seed", "integration-test-seed",
                        "--source-page-last-updated", "2026-12-02",
                        "--archive-retrieved-at", "2026-12-08",
                        "--archive-sha256", "a" * 64,
                    ],
                    stdin=stream,
                    text=True,
                    capture_output=True,
                    check=False,
                )
            self.assertEqual(0, selected.returncode, selected.stderr)
            candidates_path.write_text(selected.stdout, encoding="utf-8")

            with candidates_path.open(encoding="utf-8") as source:
                validated = subprocess.run(
                    [sys.executable, str(VALIDATOR), "--excluded", str(exclusions_path)],
                    stdin=source,
                    text=True,
                    capture_output=True,
                    check=False,
                )
            self.assertEqual(0, validated.returncode, validated.stderr)
            validated_path.write_text(validated.stdout, encoding="utf-8")

            salt_path.write_bytes(b"0123456789abcdef0123456789abcdef")
            instruction_path.write_text(
                "Review the acceptability of each legal first move.", encoding="utf-8"
            )
            with validated_path.open(encoding="utf-8") as source:
                packet_result = subprocess.run(
                    [
                        sys.executable,
                        str(PACKET),
                        "--salt-file", str(salt_path),
                        "--crosswalk", str(crosswalk_path),
                        "--protocol-version", "test-rubric-v0",
                        "--context", "tactical-puzzle",
                        "--instruction-file", str(instruction_path),
                    ],
                    stdin=source,
                    text=True,
                    capture_output=True,
                    check=False,
                )
            self.assertEqual(0, packet_result.returncode, packet_result.stderr)
            packet = json.loads(packet_result.stdout)
            self.assertNotIn("PrivatePuzzleId", packet_result.stdout)
            self.assertNotIn("e2e4 e7e5 g1f3", packet_result.stdout)

            # Synthetic unresolved entries exercise the workflow only; they are not benchmark labels.
            review_a = json.loads(json.dumps(packet))
            review_b = json.loads(json.dumps(packet))
            for review, annotator_id in (
                (review_a["review"], "reviewer-a"),
                (review_b["review"], "reviewer-b"),
            ):
                review["annotatorId"] = annotator_id
                review["allLegalMovesReviewed"] = True
                review["breadthLabel"] = "UNRESOLVED"
                review["confidence"] = "LOW"
                for judgement in review["moveJudgements"]:
                    judgement.update(
                        reviewed=True,
                        status="UNCERTAIN",
                        rationale="Synthetic pipeline test only.",
                        confidence="LOW",
                    )
            review_a_path.write_text(json.dumps(review_a) + "\n", encoding="utf-8")
            review_b_path.write_text(json.dumps(review_b) + "\n", encoding="utf-8")

            reconciled = subprocess.run(
                [
                    sys.executable,
                    str(RECONCILER),
                    "--annotator-a", str(review_a_path),
                    "--annotator-b", str(review_b_path),
                ],
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(0, reconciled.returncode, reconciled.stderr)
            reconciled_path.write_text(reconciled.stdout, encoding="utf-8")
            summary_path.write_text(reconciled.stderr, encoding="utf-8")

            final_case = json.loads(reconciled_path.read_text(encoding="utf-8"))
            summary = json.loads(summary_path.read_text(encoding="utf-8"))
            crosswalk = json.loads(crosswalk_path.read_text(encoding="utf-8"))
            crosswalk_mode = crosswalk_path.stat().st_mode & 0o777

        self.assertEqual("UNRESOLVED", final_case["consensus"]["breadthLabel"])
        self.assertTrue(final_case["consensus"]["allLegalMovesReviewedByBoth"])
        self.assertEqual(1, summary["caseCount"])
        self.assertEqual("PrivatePuzzleId", crosswalk["caseId"].split(":", 1)[-1])
        self.assertEqual(0o600, crosswalk_mode)
        self.assertNotIn("sourceMovesUci", reconciled.stdout)
        self.assertNotIn("PrivatePuzzleId", reconciled.stdout)
        self.assertNotIn("e2e4 e7e5 g1f3", reconciled.stdout)


if __name__ == "__main__":
    unittest.main()
