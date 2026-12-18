package com.example.chessmentor.domain.training

import com.example.chessmentor.data.engine.AnalysisLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionBreadthClassifierTest {
    private val legalMoves = listOf("e2e4", "d2d4", "g1f3")

    private fun line(
        move: String,
        score: Int,
        depth: Int = 12,
        bound: String? = null,
        mateIn: Int? = null
    ) = AnalysisLine(move, score, mateIn, listOf(move), depth = depth, bound = bound)

    private fun classify(
        candidates: List<AnalysisLine>?,
        legal: Collection<String> = legalMoves,
        requestedCount: Int = 3,
        minimumDepth: Int = 10
    ) = DecisionBreadthClassifier.classify(legal, candidates, requestedCount, minimumDepth)

    @Test fun oneReturnedLineAmongSeveralLegalMovesIsNotAnOnlyMoveVerdict() {
        val result = classify(listOf(line("e2e4", 20)), requestedCount = 1)

        assertEquals(DecisionBreadth.INSUFFICIENT_DATA, result.breadth)
        assertEquals(DecisionBreadthIssue.TOO_FEW_CANDIDATES, result.issue)
        assertFalse(result.coversAllLegalMoves)
    }

    @Test fun nearEqualShortlistDoesNotClaimThatTheSetCoversEveryLegalMove() {
        val result = classify(
            candidates = listOf(line("d2d4", 25), line("e2e4", 50)),
            requestedCount = 2
        )

        assertEquals(DecisionBreadth.MULTIPLE_NEAR_EQUAL_ENGINE_CANDIDATES, result.breadth)
        assertEquals(listOf("e2e4", "d2d4"), result.candidateMovesUci)
        assertEquals(25, result.topGapCp)
        assertFalse(result.coversAllLegalMoves)
        assertNull(result.issue)
    }

    @Test fun clearEnginePreferenceAndIntermediateGapRemainDistinctFromOnlyMove() {
        val clearLeader = classify(
            candidates = listOf(line("e2e4", 120), line("d2d4", 20)),
            requestedCount = 2
        )
        val unresolved = classify(
            candidates = listOf(line("e2e4", 100), line("d2d4", 1)),
            requestedCount = 2
        )
        val justOutsideNearEqual = classify(
            candidates = listOf(line("e2e4", 26), line("d2d4", 0)),
            requestedCount = 2
        )
        val negativeScores = classify(
            candidates = listOf(line("d2d4", -120), line("e2e4", -20)),
            requestedCount = 2
        )

        assertEquals(DecisionBreadth.CLEAR_ENGINE_LEADER, clearLeader.breadth)
        assertEquals(100, clearLeader.topGapCp)
        assertEquals(DecisionBreadth.UNRESOLVED_SCORE_GAP, unresolved.breadth)
        assertEquals(99, unresolved.topGapCp)
        assertEquals(DecisionBreadth.UNRESOLVED_SCORE_GAP, justOutsideNearEqual.breadth)
        assertEquals(26, justOutsideNearEqual.topGapCp)
        assertEquals(DecisionBreadth.CLEAR_ENGINE_LEADER, negativeScores.breadth)
        assertEquals(100, negativeScores.topGapCp)
        assertEquals(listOf("e2e4", "d2d4"), negativeScores.candidateMovesUci)
        assertFalse(clearLeader.coversAllLegalMoves)
    }

    @Test fun singletonLegalMoveIsAnExactFactIndependentOfEngineResponse() {
        val result = classify(
            candidates = null,
            legal = listOf("e2e4"),
            requestedCount = 0,
            minimumDepth = 0
        )

        assertEquals(DecisionBreadth.SINGLE_LEGAL_MOVE, result.breadth)
        assertFalse(result.coversAllLegalMoves)
        assertTrue(result.candidateMovesUci.isEmpty())
        assertNull(result.topGapCp)
        assertNull(result.issue)
    }

    @Test fun malformedSingletonMoveCannotBecomeAnExactLegalityFact() {
        val result = classify(candidates = null, legal = listOf("not-uci"))

        assertEquals(DecisionBreadth.INSUFFICIENT_DATA, result.breadth)
        assertEquals(DecisionBreadthIssue.INVALID_LEGAL_MOVE_SET, result.issue)
    }

    @Test fun emptyBlankAndDuplicateLegalMoveSetsFailClosed() {
        val cases = listOf(
            emptyList<String>(),
            listOf(" "),
            listOf("e2e4", " E2E4 ")
        )

        cases.forEach { legal ->
            val result = classify(candidates = null, legal = legal)
            assertEquals(DecisionBreadth.INSUFFICIENT_DATA, result.breadth)
            assertEquals(DecisionBreadthIssue.INVALID_LEGAL_MOVE_SET, result.issue)
        }
    }

    @Test fun normalizedLegalUciAndCompleteEngineCoverageAreReported() {
        val result = classify(
            candidates = listOf(line("e2e4", 30), line("d2d4", 20)),
            legal = listOf(" E2E4 ", "D2D4"),
            requestedCount = 2
        )

        assertEquals(DecisionBreadth.MULTIPLE_NEAR_EQUAL_ENGINE_CANDIDATES, result.breadth)
        assertTrue(result.coversAllLegalMoves)
        assertEquals(listOf("e2e4", "d2d4"), result.candidateMovesUci)
    }

    @Test fun invalidRequestCountAndOversizedResponseFailClosed() {
        val invalidCount = classify(
            candidates = listOf(line("e2e4", 20), line("d2d4", 10)),
            requestedCount = DecisionBreadthClassifier.MAX_REQUESTED_CANDIDATES + 1
        )
        val oversizedResponse = classify(
            candidates = listOf(line("e2e4", 20), line("d2d4", 10), line("g1f3", 5)),
            requestedCount = 2
        )

        assertEquals(DecisionBreadthIssue.INVALID_REQUESTED_COUNT, invalidCount.issue)
        assertEquals(DecisionBreadthIssue.INCOMPLETE_RESPONSE, oversizedResponse.issue)
        assertEquals(DecisionBreadth.INSUFFICIENT_DATA, invalidCount.breadth)
        assertEquals(DecisionBreadth.INSUFFICIENT_DATA, oversizedResponse.breadth)
    }

    @Test fun insufficientDepthAndInvalidMinimumDepthFailClosed() {
        val shallow = classify(
            candidates = listOf(line("e2e4", 20, depth = 9), line("d2d4", 15)),
            requestedCount = 2,
            minimumDepth = 10
        )
        val invalidRequirement = classify(
            candidates = listOf(line("e2e4", 20), line("d2d4", 15)),
            requestedCount = 2,
            minimumDepth = 0
        )

        assertEquals(DecisionBreadth.INSUFFICIENT_DATA, shallow.breadth)
        assertEquals(DecisionBreadthIssue.INSUFFICIENT_DEPTH, shallow.issue)
        assertEquals(DecisionBreadthIssue.INVALID_MINIMUM_DEPTH, invalidRequirement.issue)
    }

    @Test fun incompleteInvalidBoundAndMateDataFailClosed() {
        val cases = listOf(
            classify(null) to DecisionBreadthIssue.MISSING_CANDIDATES,
            classify(listOf(line("e2e4", 1))) to DecisionBreadthIssue.INCOMPLETE_RESPONSE,
            classify(listOf(line("e2e4", 1, depth = 0), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.INVALID_DEPTH,
            classify(listOf(line("e2e4", 1), line("d2d4", 0, depth = 11)), requestedCount = 2)
                to DecisionBreadthIssue.MIXED_DEPTHS,
            classify(listOf(line("e2e4", 1, bound = "lowerbound"), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.BOUNDED_SCORE,
            classify(listOf(line("e2e4", 1, bound = "unknown"), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.BOUNDED_SCORE,
            classify(listOf(line("e2e4", 90_000), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.MATE_SCORE_NOT_CLASSIFIED,
            classify(listOf(line("e2e4", -90_000), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.MATE_SCORE_NOT_CLASSIFIED,
            classify(listOf(line("e2e4", 50, mateIn = 2), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.MATE_SCORE_NOT_CLASSIFIED,
            classify(listOf(line("", 1), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.BLANK_CANDIDATE_MOVE,
            classify(listOf(line("e2e4", 1), line("e2e4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.DUPLICATE_CANDIDATE_MOVE,
            classify(listOf(line("a1a8", 1), line("d2d4", 0)), requestedCount = 2)
                to DecisionBreadthIssue.ILLEGAL_CANDIDATE_MOVE
        )

        cases.forEach { (result, expectedIssue) ->
            assertEquals(expectedIssue, result.issue)
            assertEquals(DecisionBreadth.INSUFFICIENT_DATA, result.breadth)
            assertTrue(result.candidateMovesUci.isEmpty())
            assertNull(result.topGapCp)
        }
    }
}
