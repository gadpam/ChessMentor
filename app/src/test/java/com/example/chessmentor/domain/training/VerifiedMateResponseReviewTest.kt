package com.example.chessmentor.domain.training

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.domain.analysis.verifiedMateResponse
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedMateResponseReviewTest {
    private fun evidence() = requireNotNull(verifiedMateResponse(
        Board(), Move(Square.F2, Square.F3),
        AnalysisLine("a7a6", 99700, 3, listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4"), depth = 12), 12
    ))

    @Test fun reviewContainsIndependentStartAndEveryPlyThroughMate() {
        val evidence = evidence()
        val steps = verifiedMateResponseReview(evidence)
        assertEquals(6, steps.size)
        assertEquals(evidence.startFen, steps.first().fen)
        assertEquals("Старт", steps.first().moveLabel)
        assertEquals("1... a6", steps[1].moveLabel)
        assertEquals("3... Qh4#", steps.last().moveLabel)
        assertEquals(evidence.movesUci, steps.drop(1).map { it.lastMoveUci })
        assertTrue(Board().apply { loadFromFen(steps.last().fen) }.isMated)
        // Building/reviewing independent FENs cannot mutate evidence or the starting board.
        assertEquals("1... a6 2. a3 e5 3. g4 Qh4#", evidence.numberedSan)
    }

    @Test fun incompleteIllegalExtraAndMismatchedEvidenceIsRejected() {
        val evidence = evidence()
        val malformed = listOf(
            evidence.copy(startFen = "not a fen"),
            evidence.copy(movesUci = emptyList()),
            evidence.copy(movesUci = evidence.movesUci.dropLast(1)),
            evidence.copy(movesUci = evidence.movesUci + "e1e2"),
            evidence.copy(movesUci = listOf("a7a6", "a2a5")),
            evidence.copy(numberedSan = "1... a6")
        )
        for (candidate in malformed) {
            assertTrue("Corrupted evidence must not produce partial steps: $candidate", verifiedMateResponseReview(candidate).isEmpty())
        }
    }
}
