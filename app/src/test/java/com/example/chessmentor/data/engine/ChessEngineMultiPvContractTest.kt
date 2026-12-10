package com.example.chessmentor.data.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChessEngineMultiPvContractTest {
    @Test
    fun defaultMultiPvImplementationRejectsOutOfRangeCountWithoutSearching() = runBlocking {
        var searchCalls = 0
        val engine = object : ChessEngine {
            override suspend fun init() = true
            override suspend fun evaluate(fen: String, depthLimit: Int) = 0
            override suspend fun getBestMove(fen: String, depthLimit: Int) = "e2e4"
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine {
                searchCalls++
                return AnalysisLine("e2e4", 0, null, listOf("e2e4"))
            }
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }

        assertNull(engine.getMultiPvLines("startpos", count = 0))
        assertNull(engine.getMultiPvLines("startpos", count = ChessEngine.MAX_MULTI_PV_COUNT + 1))
        assertEquals("Invalid requests must not reach an engine search", 0, searchCalls)

        assertEquals(1, engine.getMultiPvLines("startpos", count = 1)?.size)
        assertEquals(1, searchCalls)
    }
}
