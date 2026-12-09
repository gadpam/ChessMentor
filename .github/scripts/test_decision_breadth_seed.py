import csv
import io
import json
import subprocess
import sys
import unittest
from pathlib import Path

from select_decision_breadth_seed import _read_csv, select_candidates


CSV_COLUMNS = ["PuzzleId", "FEN", "Moves", "Rating", "RatingDeviation", "Popularity", "NbPlays", "Themes", "GameUrl", "OpeningTags", "DailyDate"]
FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"


def row(puzzle_id: str, **changes: str) -> dict[str, str]:
    result = {
        "PuzzleId": puzzle_id,
        "FEN": FEN,
        "Moves": "e2e4 e7e5 g1f3",
        "Rating": "1500",
        "RatingDeviation": "80",
        "Popularity": "90",
        "NbPlays": "42",
        "Themes": "middlegame short",
        "GameUrl": f"https://lichess.org/{puzzle_id}/white#1",
        "OpeningTags": "",
        "DailyDate": "",
    }
    result.update(changes)
    return result


class DecisionBreadthSeedSelectionTest(unittest.TestCase):
    def test_bottom_k_selection_is_repeatable_and_independent_of_csv_order(self):
        rows = [row(f"puzzle-{index:03d}") for index in range(40)]

        first, _, eligible = select_candidates(rows, count=8, seed="fixed-pilot-seed-v1")
        shuffled, _, _ = select_candidates(list(reversed(rows)), count=8, seed="fixed-pilot-seed-v1")

        self.assertEqual(40, eligible)
        self.assertEqual(
            [(item["puzzleId"], item["sampling"]["scoreSha256"]) for item in first],
            [(item["puzzleId"], item["sampling"]["scoreSha256"]) for item in shuffled],
        )
        self.assertEqual(8, len({item["puzzleId"] for item in first}))

    def test_seed_changes_the_selected_candidate_set(self):
        rows = [row(f"puzzle-{index:03d}") for index in range(40)]
        first, _, _ = select_candidates(rows, count=8, seed="seed-a")
        second, _, _ = select_candidates(rows, count=8, seed="seed-b")

        self.assertNotEqual(
            {item["puzzleId"] for item in first},
            {item["puzzleId"] for item in second},
        )

    def test_rows_without_provenance_or_solver_move_are_excluded_and_counted(self):
        rows = [
            row("ok-1"),
            row("missing-url", GameUrl=""),
            row("one-move", Moves="e2e4"),
            row("invalid-uci", Moves="e2e4 nope"),
            row("bad-fen", FEN="8/8/8/8/8/8/8/8 w - - 0"),
        ]

        selected, rejected, eligible = select_candidates(rows, count=1, seed="seed")

        self.assertEqual(1, eligible)
        self.assertEqual(1, len(selected))
        self.assertEqual(1, rejected["missing_game_url"])
        self.assertEqual(1, rejected["fewer_than_two_moves"])
        self.assertEqual(1, rejected["malformed_uci_move"])
        self.assertEqual(1, rejected["missing_or_malformed_source_fen"])

    def test_manifest_candidate_retains_source_and_transform_inputs(self):
        selected, _, _ = select_candidates([row("puzzle-1")], count=1, seed="seed")
        candidate = selected[0]

        self.assertEqual(FEN, candidate["sourceFen"])
        self.assertEqual(["e2e4", "e7e5", "g1f3"], candidate["sourceMovesUci"])
        self.assertEqual("e2e4", candidate["sourceMovesUci"][0])
        self.assertEqual("bottom-k-sha256-v1", candidate["sampling"]["algorithm"])

    def test_csv_header_with_utf8_bom_is_accepted(self):
        output = io.StringIO()
        writer = csv.DictWriter(output, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        writer.writerow(row("puzzle-1"))
        stream = io.StringIO("\ufeff" + output.getvalue())

        records = list(_read_csv(stream))

        self.assertEqual("puzzle-1", records[0]["PuzzleId"])

    def test_cli_emits_a_manifest_candidate_with_a_pinned_snapshot(self):
        output = io.StringIO()
        writer = csv.DictWriter(output, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        writer.writerow(row("puzzle-1"))
        script = Path(__file__).with_name("select_decision_breadth_seed.py")

        result = subprocess.run(
            [
                sys.executable,
                str(script),
                "--count",
                "1",
                "--source-page-last-updated",
                "2026-12-02",
                "--archive-retrieved-at",
                "2026-12-08",
                "--archive-sha256",
                "a" * 64,
            ],
            input=output.getvalue(),
            text=True,
            capture_output=True,
            check=False,
        )

        self.assertEqual(0, result.returncode, result.stderr)
        manifest = json.loads(result.stdout)
        self.assertEqual("lichess-puzzle:puzzle-1", manifest["caseId"])
        self.assertEqual("a" * 64, manifest["provenance"]["archiveSha256"])
        self.assertEqual(1, manifest["provenance"]["sampling"]["sampleSize"])
        self.assertFalse(manifest["positionTransform"]["targetPositionValidated"])


if __name__ == "__main__":
    unittest.main()
