import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from validate_decision_breadth_candidates import validate_candidate


SCRIPT = Path(__file__).with_name("validate_decision_breadth_candidates.py")
START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"


def candidate(
    source_fen: str = START_FEN,
    moves: list[str] | None = None,
    game_url: str = "https://lichess.org/AbCd1234/white#1",
) -> dict[str, object]:
    source_moves = moves or ["e2e4", "e7e5", "g1f3"]
    return {
        "caseId": "lichess-puzzle:test-id",
        "provenance": {
            "sourceFen": source_fen,
            "sourceMovesUci": source_moves,
            "gameUrl": game_url,
        },
        "positionTransform": {
            "setupMoveUci": source_moves[0],
            "solverStartsAtMoveIndex": 1,
            "targetPositionValidated": False,
        },
    }


class DecisionBreadthCandidateValidationTest(unittest.TestCase):
    def test_applies_setup_move_and_lists_every_legal_move_at_target(self):
        result = validate_candidate(candidate())

        self.assertEqual(
            "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1",
            result["position"]["fen"],
        )
        self.assertEqual("b", result["position"]["sideToMove"])
        self.assertIn("e7e5", result["position"]["legalMovesUci"])
        self.assertEqual(20, len(result["position"]["legalMovesUci"]))
        self.assertEqual("AbCd1234", result["grouping"]["gameId"])
        self.assertTrue(result["positionTransform"]["allSourceMovesLegal"])

    def test_rejects_illegal_move_in_entire_recorded_source_sequence(self):
        with self.assertRaisesRegex(ValueError, "illegal_source_move_at_index_1"):
            validate_candidate(candidate(moves=["e2e4", "e2e5"]))

    def test_rejects_invalid_position_even_if_fen_is_parseable(self):
        invalid = "8/8/8/8/8/8/8/8 w - - 0 1"
        with self.assertRaisesRegex(ValueError, "not_a_valid_chess_position"):
            validate_candidate(candidate(source_fen=invalid))

    def test_requires_setup_move_to_match_unmodified_source_moves(self):
        item = candidate()
        item["positionTransform"]["setupMoveUci"] = "d2d4"
        with self.assertRaisesRegex(ValueError, "setup_move_does_not_match"):
            validate_candidate(item)

    def test_rejects_noncanonical_or_unexpected_game_urls(self):
        for url in (
            "http://lichess.org/AbCd1234/white#1",
            "https://example.org/AbCd1234/white#1",
            "https://lichess.org/AbCd1234/analysis",
        ):
            with self.subTest(url=url), self.assertRaises(ValueError):
                validate_candidate(candidate(game_url=url))

    def test_cli_keeps_validation_failures_in_exclusion_output(self):
        valid = candidate()
        invalid = candidate(moves=["e2e4", "e2e5"])
        with tempfile.TemporaryDirectory() as directory:
            exclusions = Path(directory) / "excluded.jsonl"
            result = subprocess.run(
                [sys.executable, str(SCRIPT), "--excluded", str(exclusions)],
                input="\n".join((json.dumps(valid), json.dumps(invalid), "not-json")) + "\n",
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            validated = json.loads(result.stdout)
            excluded_lines = [
                json.loads(line)
                for line in exclusions.read_text(encoding="utf-8").splitlines()
            ]

        self.assertTrue(validated["positionTransform"]["targetPositionValidated"])
        self.assertEqual("illegal_source_move_at_index_1", excluded_lines[0]["reason"])
        self.assertEqual("invalid_candidate_json", excluded_lines[1]["reason"])
        self.assertIn('"validated": 1', result.stderr)
        self.assertIn('"input": 3', result.stderr)


if __name__ == "__main__":
    unittest.main()
