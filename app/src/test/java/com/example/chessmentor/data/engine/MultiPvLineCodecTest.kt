package com.example.chessmentor.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPvLineCodecTest {
    @Test
    fun decodesCandidatesAndKeepsPerspectiveMetadata() {
        val result = MultiPvLineCodec.decode(
            listOf(
                "e2e4\t34\te2e4 e7e5 g1f3\t12\t\t510\t280\t210",
                "d2d4\t21\td2d4 d7d5 c2c4\t12\tlowerbound\t480\t300\t220"
            ).joinToString("\n")
        )

        assertEquals(2, result.size)
        assertEquals("e2e4", result[0].bestMove)
        assertEquals(listOf("e2e4", "e7e5", "g1f3"), result[0].principalVariation)
        assertEquals(12, result[0].depth)
        assertNull(result[0].bound)
        assertEquals(WdlStats(510, 280, 210), result[0].wdl)
        assertEquals("lowerbound", result[1].bound)
        assertEquals(WdlStats(480, 300, 220), result[1].wdl)
    }

    @Test
    fun rejectsCandidateSetsFromMixedSearchDepths() {
        val result = MultiPvLineCodec.decode(
            listOf(
                "e2e4\t34\te2e4 e7e5\t12\t\t510\t280\t210",
                "d2d4\t21\td2d4 d7d5\t11\t\t480\t300\t220"
            ).joinToString("\n")
        )

        assertTrue("Mixed-depth candidates must never be treated as one MultiPV result", result.isEmpty())
    }

    @Test
    fun rejectsDuplicateCandidateMoves() {
        val result = MultiPvLineCodec.decode(
            listOf(
                "e2e4\t34\te2e4 e7e5\t12\t\t510\t280\t210",
                "e2e4\t31\te2e4 c7c5\t12\t\t500\t300\t200"
            ).joinToString("\n")
        )

        assertTrue("Duplicate root moves cannot represent distinct candidates", result.isEmpty())
    }

    @Test
    fun invalidWdlBecomesUnknownAndMateScoreIsDecoded() {
        val line = MultiPvLineCodec.decode(
            "e2e4\t${ChessEngine.MATE_VALUE - 300}\te2e4 e7e5\t8\tupperbound\t500\t500\t500"
        ).single()

        assertEquals(3, line.mateIn)
        assertEquals("upperbound", line.bound)
        assertNull("Malformed W/D/L must not discard otherwise valid engine analysis", line.wdl)
    }

    @Test
    fun rejectsMalformedRowsAndInconsistentPrincipalVariation() {
        val result = MultiPvLineCodec.decode(
            listOf(
                "not-a-full-row",
                "\t10\te2e4\t8\t\t500\t300\t200",
                "e2e4\t10\td2d4 d7d5\t8\t\t500\t300\t200",
                "e2e4\t10\te2e4 e7e5\t8\tunknown-bound\t500\t300\t200",
                "e2e4\t2147483647\te2e4 e7e5\t8\t\t500\t300\t200",
                "e2e4\t10\te2e4 e7e5\t65\t\t500\t300\t200",
                "g1f3\t10\tg1f3 d7d5\t8\t\t-1\t1001\t0\r"
            ).joinToString("\n")
        )

        assertEquals(1, result.size)
        assertEquals("g1f3", result.single().bestMove)
        assertNull(result.single().wdl)
        assertFalse(WdlStats(-1, 1001, 0).isValid())
        assertTrue(WdlStats(0, 1000, 0).isValid())
    }
}
