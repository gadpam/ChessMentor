package com.example.chessmentor.data.engine

/** Decoder for the JNI single-PV result format; kept JVM-testable. */
internal object AnalysisLineCodec {
    private val whitespaceRegex = Regex("\\s+")
    private val knownBounds = setOf("lowerbound", "upperbound")

    /**
     * Wire format: `bestMove\tscore\tpv\tdepth\tbound`. The legacy three-field form is
     * accepted with unknown depth/bound metadata. Terminal positions may have an empty move/PV
     * and depth zero; callers that need a completed search must enforce their own minimum depth.
     */
    fun decode(encoded: String): AnalysisLine? {
        val fields = encoded.split('\t', limit = 5)
        if (fields.size < 3 || fields.size == 4) return null

        val bestMove = fields[0].trim()
        val score = fields[1].toIntOrNull()
            ?.takeIf { it in -ChessEngine.MATE_VALUE..ChessEngine.MATE_VALUE }
            ?: return null
        val pv = fields[2].trim().split(whitespaceRegex).filter(String::isNotEmpty)
        if (pv.isNotEmpty() && (bestMove.isEmpty() || pv.first() != bestMove)) return null

        val depth = if (fields.size == 5) {
            fields[3].toIntOrNull()?.takeIf { it in 0..64 } ?: return null
        } else {
            0
        }
        val bound = if (fields.size == 5) {
            fields[4].trim().takeIf(String::isNotEmpty)?.also {
                if (it !in knownBounds) return null
            }
        } else {
            null
        }
        val normalizedPv = when {
            pv.isNotEmpty() -> pv
            bestMove.isNotEmpty() -> listOf(bestMove)
            else -> emptyList()
        }

        return AnalysisLine(
            bestMove = bestMove,
            score = score,
            mateIn = if (ChessEngine.isMateScore(score)) ChessEngine.getMateInMoves(score) else null,
            principalVariation = normalizedPv,
            depth = depth,
            bound = bound
        )
    }
}
