import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import chess

from prepare_decision_breadth_annotation_packet import PacketError, make_packet


SCRIPT = Path(__file__).with_name("prepare_decision_breadth_annotation_packet.py")
SALT = b"0123456789abcdef0123456789abcdef"


def record(case_id="lichess-puzzle:private-id", moves=None):
    fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    move_list = sorted(move.uci() for move in chess.Board(fen).legal_moves) if moves is None else moves
    return {
        "caseId": case_id,
        "position": {
            "fen": fen,
            "sideToMove": "w",
            "legalMovesUci": move_list,
        },
        "positionTransform": {"targetPositionValidated": True},
        "provenance": {
            "sourceMovesUci": ["e2e4", "e7e5", "g1f3"],
            "puzzleId": "private-id",
            "themes": ["fork", "middlegame"],
            "rating": "1800",
            "popularity": "99",
            "gameUrl": "https://lichess.org/AbCd1234/white#1",
        },
        "engineSnapshot": {"lines": [{"move": "e2e4", "score": 12}]},
        "classifierOutput": "CLEAR_ENGINE_LEADER",
    }


class DecisionBreadthAnnotationPacketTest(unittest.TestCase):
    def test_packet_is_allowlisted_and_does_not_leak_source_or_engine_fields(self):
        packet, crosswalk = make_packet(
            [record()], SALT, "rubric-v0.1", "tactical-puzzle", "Review every legal first move independently."
        )

        encoded = json.dumps(packet)
        self.assertEqual(1, len(packet))
        self.assertNotIn("lichess-puzzle", encoded)
        self.assertNotIn("private-id", encoded)
        self.assertNotIn("sourceMovesUci", encoded)
        self.assertNotIn("themes", encoded)
        self.assertNotIn("rating", encoded)
        self.assertNotIn("engineSnapshot", encoded)
        self.assertNotIn("classifierOutput", encoded)
        self.assertEqual("lichess-puzzle:private-id", crosswalk[0]["caseId"])
        self.assertTrue(packet[0]["annotationCaseId"].startswith("case-"))
        expected_moves = sorted(move.uci() for move in chess.Board(packet[0]["position"]["fen"]).legal_moves)
        self.assertEqual(expected_moves, packet[0]["position"]["legalMovesUci"])
        self.assertEqual(
            expected_moves,
            [judgement["moveUci"] for judgement in packet[0]["review"]["moveJudgements"]],
        )
        self.assertTrue(all(not item["reviewed"] and item["status"] is None
                            for item in packet[0]["review"]["moveJudgements"]))

    def test_anonymous_alias_is_stable_for_same_secret_and_changes_with_secret(self):
        first, _ = make_packet([record()], SALT, "v1", "tactical-puzzle", "Instruction")
        repeated, _ = make_packet([record()], SALT, "v1", "tactical-puzzle", "Instruction")
        different, _ = make_packet([record()], b"x" * 32, "v1", "tactical-puzzle", "Instruction")

        self.assertEqual(first[0]["annotationCaseId"], repeated[0]["annotationCaseId"])
        self.assertNotEqual(first[0]["annotationCaseId"], different[0]["annotationCaseId"])

    def test_requires_validated_complete_position_and_sufficient_salt(self):
        unvalidated = record()
        unvalidated["positionTransform"]["targetPositionValidated"] = False
        with self.assertRaisesRegex(PacketError, "target_position_not_validated"):
            make_packet([unvalidated], SALT, "v1", "tactical-puzzle", "Instruction")
        with self.assertRaisesRegex(PacketError, "salt_must_contain"):
            make_packet([record()], b"short", "v1", "tactical-puzzle", "Instruction")
        with self.assertRaisesRegex(PacketError, "missing_complete_legal_move_list"):
            make_packet([record(moves=[])], SALT, "v1", "tactical-puzzle", "Instruction")
        with self.assertRaisesRegex(PacketError, "legal_move_list_not_complete_or_consistent"):
            make_packet([record(moves=["e2e4"])], SALT, "v1", "tactical-puzzle", "Instruction")
        with self.assertRaisesRegex(PacketError, "malformed_legal_uci"):
            make_packet([record(moves=["not-a-move"])], SALT, "v1", "tactical-puzzle", "Instruction")

    def test_duplicate_cases_and_unsupported_context_fail_closed(self):
        with self.assertRaisesRegex(PacketError, "duplicate_case_id"):
            make_packet([record(), record()], SALT, "v1", "tactical-puzzle", "Instruction")
        with self.assertRaisesRegex(PacketError, "unsupported_annotation_context"):
            make_packet([record()], SALT, "v1", "unknown", "Instruction")

    def test_cli_writes_restricted_crosswalk_and_blinded_packet(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            salt_path = root / "salt.bin"
            instruction_path = root / "instruction.txt"
            crosswalk_path = root / "crosswalk.jsonl"
            salt_path.write_bytes(SALT)
            instruction_path.write_text("Review each legal first move.", encoding="utf-8")
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--salt-file",
                    str(salt_path),
                    "--crosswalk",
                    str(crosswalk_path),
                    "--protocol-version",
                    "rubric-v0.1",
                    "--context",
                    "tactical-puzzle",
                    "--instruction-file",
                    str(instruction_path),
                ],
                input=json.dumps(record()) + "\n",
                text=True,
                capture_output=True,
                check=False,
            )
            packet = json.loads(result.stdout)
            crosswalk = json.loads(crosswalk_path.read_text(encoding="utf-8"))
            mode = crosswalk_path.stat().st_mode & 0o777

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(0o600, mode)
        self.assertNotIn("private-id", json.dumps(packet))
        self.assertEqual("lichess-puzzle:private-id", crosswalk["caseId"])
        self.assertIn('"sourceAndEngineFieldsIncluded": false', result.stderr)

    def test_cli_never_overwrites_an_existing_crosswalk(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            salt_path = root / "salt.bin"
            instruction_path = root / "instruction.txt"
            crosswalk_path = root / "crosswalk.jsonl"
            salt_path.write_bytes(SALT)
            instruction_path.write_text("Review each legal first move.", encoding="utf-8")
            crosswalk_path.write_text("preserve", encoding="utf-8")
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--salt-file",
                    str(salt_path),
                    "--crosswalk",
                    str(crosswalk_path),
                    "--protocol-version",
                    "v1",
                    "--context",
                    "tactical-puzzle",
                    "--instruction-file",
                    str(instruction_path),
                ],
                input=json.dumps(record()) + "\n",
                text=True,
                capture_output=True,
                check=False,
            )
            preserved = crosswalk_path.read_text(encoding="utf-8")

        self.assertEqual(2, result.returncode)
        self.assertEqual("preserve", preserved)
        self.assertEqual("", result.stdout)


if __name__ == "__main__":
    unittest.main()
