package com.example.chessmentor.data.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisLineCodecTest {
    @Test
    fun decodesDepthAndBoundMetadataFromTheNativeSinglePvFormat() {
        val result = AnalysisLineCodec.decode("e2e4\t34\te2e4 e7e5 g1f3\t12\tupperbound")

        assertEquals("e2e4", result?.bestMove)
        assertEquals(34, result?.score)
        assertEquals(listOf("e2e4", "e7e5", "g1f3"), result?.principalVariation)
        assertEquals(12, result?.depth)
        assertEquals("upperbound", result?.bound)
        assertFalse(requireNotNull(result).isUnboundedAtDepth(12))

        val completed = requireNotNull(AnalysisLineCodec.decode("e2e4\t34\te2e4\t12\t"))
        assertTrue(completed.isUnboundedAtDepth(12))
        assertFalse(completed.isUnboundedAtDepth(13))
    }

    @Test
    fun legacyAndTerminalRowsRemainRepresentableWithoutInventingDepth() {
        val legacy = AnalysisLineCodec.decode("e2e4\t25\te2e4 e7e5")
        val terminal = AnalysisLineCodec.decode("\t-99900\t\t0\t")

        assertEquals(0, legacy?.depth)
        assertNull(legacy?.bound)
        assertEquals("e2e4", legacy?.bestMove)
        assertEquals(-1, terminal?.mateIn)
        assertEquals(0, terminal?.depth)
        assertEquals("", terminal?.bestMove)
        assertEquals(emptyList<String>(), terminal?.principalVariation)
    }

    @Test
    fun malformedOrInconsistentRowsFailClosed() {
        listOf(
            "e2e4\t999999\te2e4\t10\t",
            "e2e4\t20\td2d4 d7d5\t10\t",
            "e2e4\t20\te2e4\t65\t",
            "e2e4\t20\te2e4\t10\tunknown-bound",
            "e2e4\t20\te2e4\t10",
            "e2e4\t20\te2e4\tdepth\t"
        ).forEach { row -> assertNull("Expected malformed row to fail: $row", AnalysisLineCodec.decode(row)) }
    }
}
