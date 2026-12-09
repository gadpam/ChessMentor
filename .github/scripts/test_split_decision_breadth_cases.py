import json
import subprocess
import sys
import unittest
from pathlib import Path

from split_decision_breadth_cases import PILOT_SEED, SplitError, assign_splits


SCRIPT = Path(__file__).with_name("split_decision_breadth_cases.py")
BASE_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 "


def kings_only_fen(index: int) -> str:
    board = ["1"] * 64
    white_square = index % 64
    black_square = (white_square + 32) % 64
    board[white_square] = "K"
    board[black_square] = "k"
    ranks = []
    for rank in range(7, -1, -1):
        encoded = ""
        empty = 0
        for file in range(8):
            piece = board[rank * 8 + file]
            if piece == "1":
                empty += 1
            else:
                if empty:
                    encoded += str(empty)
                    empty = 0
                encoded += piece
        if empty:
            encoded += str(empty)
        ranks.append(encoded)
    return "/".join(ranks) + " w - - 0 1"


def record(case_id: str, index: int, game_id: str | None = None, fen: str | None = None):
    return {
        "caseId": case_id,
        "position": {"fen": fen or kings_only_fen(index), "legalMovesUci": ["e2e4"]},
        "positionTransform": {"targetPositionValidated": True},
        "provenance": {"sourceFen": BASE_FEN + "1", "sourceMovesUci": ["e2e4", "e7e5"]},
        "grouping": {"gameId": game_id or f"game{index:04d}"},
    }


class DecisionBreadthGroupedSplitTest(unittest.TestCase):
    def test_split_assignment_is_deterministic_and_independent_of_input_order(self):
        cases = [record(f"case-{i:03d}", i) for i in range(60)]
        first, first_summary = assign_splits(cases, "frozen-benchmark-v1")
        shuffled, shuffled_summary = assign_splits(list(reversed(cases)), "frozen-benchmark-v1")

        first_map = {case["caseId"]: case["split"] for case in first}
        shuffled_map = {case["caseId"]: case["split"] for case in shuffled}
        self.assertEqual(first_map, shuffled_map)
        self.assertEqual(first_summary, shuffled_summary)
        self.assertEqual({"development", "validation", "test"}, set(first_map.values()))
        self.assertEqual("sha256-group-keys-v1", first_summary["assignment"])

    def test_same_game_and_transitively_repeated_fen_never_cross_splits(self):
        shared_fen = f"{BASE_FEN}777"
        cases = [record("same-game-a", 0, "sameGame", f"{BASE_FEN}100"),
                 record("same-game-b", 1, "sameGame", shared_fen),
                 record("same-fen-c", 2, "otherGame", shared_fen)]
        cases.extend(record(f"independent-{i:03d}", i + 3) for i in range(80))

        assigned, _ = assign_splits(cases, "grouping-check-v1")
        split_by_id = {case["caseId"]: case["split"] for case in assigned}

        self.assertEqual(split_by_id["same-game-a"], split_by_id["same-game-b"])
        self.assertEqual(split_by_id["same-game-b"], split_by_id["same-fen-c"])

    def test_same_board_state_with_different_move_counters_stays_grouped(self):
        board_core = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq -"
        first = record("clock-a", 1, "game-clock-a", f"{board_core} 0 1")
        second = record("clock-b", 2, "game-clock-b", f"{board_core} 42 17")

        assigned, _ = assign_splits(
            [first, second] + [record(f"filler-{i:03d}", i + 3) for i in range(80)],
            "position-state-v1",
        )
        split_by_id = {case["caseId"]: case["split"] for case in assigned}

        self.assertEqual(split_by_id["clock-a"], split_by_id["clock-b"])

    def test_calibration_pilot_is_explicitly_refused(self):
        pilot = record("pilot-case", 1)
        pilot["provenance"]["sampling"] = {"seed": PILOT_SEED}
        with self.assertRaisesRegex(SplitError, "calibration_pilot_must_not_be_split"):
            assign_splits([pilot, record("case-b", 2), record("case-c", 3)], "seed")

    def test_unvalidated_and_duplicate_case_rows_fail_closed(self):
        unvalidated = record("unvalidated", 1)
        unvalidated["positionTransform"]["targetPositionValidated"] = False
        with self.assertRaisesRegex(SplitError, "target_position_not_validated"):
            assign_splits([unvalidated], "seed")

        duplicate = [record("duplicate", 1), record("duplicate", 2)]
        with self.assertRaisesRegex(SplitError, "duplicate_case_id"):
            assign_splits(duplicate, "seed")

    def test_cli_emits_split_manifest_and_summary(self):
        cases = [record(f"case-{i:03d}", i) for i in range(60)]
        payload = "\n".join(json.dumps(case) for case in cases) + "\n"
        result = subprocess.run(
            [sys.executable, str(SCRIPT), "--seed", "cli-benchmark-v1"],
            input=payload,
            text=True,
            capture_output=True,
            check=False,
        )

        self.assertEqual(0, result.returncode, result.stderr)
        output = [json.loads(line) for line in result.stdout.splitlines()]
        summary = json.loads(result.stderr)
        self.assertEqual(60, len(output))
        self.assertTrue(all(case["split"] in {"development", "validation", "test"} for case in output))
        self.assertEqual(60, sum(summary["caseCountBySplit"].values()))


if __name__ == "__main__":
    unittest.main()
