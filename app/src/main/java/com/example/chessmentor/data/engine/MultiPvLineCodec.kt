package com.example.chessmentor.data.engine

/** Decodes the private JNI wire format for MultiPV results. Pure Kotlin so its contract is JVM-testable. */
internal object MultiPvLineCodec {
    private const val FIELD_COUNT = 8
    private val knownBounds = setOf("lowerbound", "upperbound")
    private val whitespaceRegex = Regex("\\s+")

    /**
     * Wire format: one candidate per line with fields
     * `bestMove\tscore\tpv\tdepth\tbound\twin\tdraw\tloss`.
     * A malformed candidate is dropped; malformed W/D/L is retained as unknown (`null`).
     */
    fun decode(encoded: String): List<AnalysisLine> {
        val candidates = encoded.lineSequence().mapNotNull(::decodeLine).toList()
        val commonDepth = candidates.firstOrNull()?.depth ?: return emptyList()
        val hasMixedDepths = candidates.any { it.depth != commonDepth }
        val hasDuplicateMoves = candidates.map { it.bestMove }.toSet().size != candidates.size
        return candidates.takeUnless { hasMixedDepths || hasDuplicateMoves }.orEmpty()
    }

    private fun decodeLine(row: String): AnalysisLine? {
        val fields = row.trimEnd('\r').split('\t', limit = FIELD_COUNT)
        if (fields.size != FIELD_COUNT) return null

        val bestMove = fields[0].trim().takeIf(String::isNotEmpty) ?: return null
        val score = fields[1].toIntOrNull()
            ?.takeIf { it in -ChessEngine.MATE_VALUE..ChessEngine.MATE_VALUE }
            ?: return null
        val pv = fields[2].trim().split(whitespaceRegex).filter(String::isNotEmpty)
        if (pv.isEmpty() || pv.first() != bestMove) return null

        val depth = fields[3].toIntOrNull()?.takeIf { it in 1..64 } ?: return null
        val rawBound = fields[4].trim()
        if (rawBound.isNotEmpty() && rawBound !in knownBounds) return null

        val wdlValues = fields.drop(5).map { it.trim().toIntOrNull() }
        val wdl = if (wdlValues.all { it != null }) {
            val (win, draw, loss) = wdlValues.filterNotNull()
            WdlStats(win, draw, loss).takeIf(WdlStats::isValid)
        } else {
            null
        }

        return AnalysisLine(
            bestMove = bestMove,
            score = score,
            mateIn = if (ChessEngine.isMateScore(score)) ChessEngine.getMateInMoves(score) else null,
            principalVariation = pv,
            depth = depth,
            bound = rawBound.takeIf(String::isNotEmpty),
            wdl = wdl
        )
    }
}
