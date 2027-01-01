package com.kazumaproject.markdownhelperkeyboard.converter.candidate

/**
 * Layer 4 display cap for whole-sentence `CANDIDATE_TYPE_CONVERSION` candidates on longer
 * readings, keeping the candidate strip concise without removing user/learned/template/macro,
 * literal kana/katakana echoes, standalone unigrams, partial/prediction/symbol/emoji items,
 * numeral orthography twins of kept candidates, or the sole exact non-tail-prediction conversion.
 */
object WholeSentenceDisplayLimitPolicy {
    const val MIN_CAP_READING_LENGTH: Int = 6
    const val MEDIUM_READING_MAX_LENGTH: Int = 9
    const val LONG_READING_MAX_LENGTH: Int = 13
    const val DEFAULT_MEDIUM_CAP: Int = 10
    const val DEFAULT_LONG_CAP: Int = 12
    const val DEFAULT_VERY_LONG_CAP: Int = 14
    const val LM_GATED_LONG_CAP: Int = 16
    const val LM_GATED_VERY_LONG_CAP: Int = 20

    fun defaultCapForReadingLength(
        length: Int,
        lmGateApplied: Boolean = false,
    ): Int = when {
        length < MIN_CAP_READING_LENGTH -> Int.MAX_VALUE
        length <= MEDIUM_READING_MAX_LENGTH -> DEFAULT_MEDIUM_CAP
        length <= LONG_READING_MAX_LENGTH -> if (lmGateApplied) LM_GATED_LONG_CAP else DEFAULT_LONG_CAP
        else -> if (lmGateApplied) LM_GATED_VERY_LONG_CAP else DEFAULT_VERY_LONG_CAP
    }

    fun apply(
        reading: String,
        candidates: List<Candidate>,
        lmGateApplied: Boolean = false,
        maxWholeSentenceCount: Int = defaultCapForReadingLength(reading.length, lmGateApplied),
    ): List<Candidate> {
        if (maxWholeSentenceCount == Int.MAX_VALUE || candidates.size <= maxWholeSentenceCount) {
            return candidates
        }
        val cap = maxWholeSentenceCount.coerceAtLeast(1)
        val out = ArrayList<Candidate>(candidates.size)
        val keptNumeralRefs = ArrayList<Candidate>(4)
        var keptCappedCount = 0
        var keptExactNonTailPred = false

        for (c in candidates) {
            if (!isCappedWholeSentenceCandidate(reading, c)) {
                out.add(c)
                if (NumeralCounterOrthography.mayContainNumeralChar(c.string)) {
                    keptNumeralRefs.add(c)
                }
                continue
            }
            val isExactNonTailPred = (c.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0
            val isNumeralTwin = NumeralCounterOrthography.mayContainNumeralChar(c.string) &&
                keptNumeralRefs.any { ref ->
                    NumeralCounterOrthography.isNumeralOrthographyPair(
                        surfaceA = c.string,
                        surfaceB = ref.string,
                        reading = c.yomi?.takeIf { it.isNotEmpty() } ?: reading,
                    )
                }
            if (keptCappedCount < cap || isNumeralTwin || (isExactNonTailPred && !keptExactNonTailPred)) {
                out.add(c)
                if (!isNumeralTwin) keptCappedCount++
                if (isExactNonTailPred) keptExactNonTailPred = true
                if (NumeralCounterOrthography.mayContainNumeralChar(c.string)) {
                    keptNumeralRefs.add(c)
                }
            }
        }
        return out
    }

    private fun isCappedWholeSentenceCandidate(reading: String, c: Candidate): Boolean {
        if (c.type != CANDIDATE_TYPE_CONVERSION) return false
        val isFullLength = c.fullLength == reading.length ||
            (c.fullLength < 0 && c.length.toInt() == reading.length)
        if (!isFullLength) return false
        if (c.standaloneUnigramMatched) return false
        if (CandidateDictionaryOrigin.USER_DICTIONARY in c.dictionaryOrigins ||
            CandidateDictionaryOrigin.LEARNED_DICTIONARY in c.dictionaryOrigins ||
            CandidateDictionaryOrigin.USER_TEMPLATE in c.dictionaryOrigins
        ) {
            return false
        }
        if (c.string == reading || isKatakanaEchoOfReading(c.string, reading)) return false
        return true
    }

    private fun isKatakanaEchoOfReading(surface: String, reading: String): Boolean {
        if (surface.length != reading.length || surface.isEmpty()) return false
        for (i in surface.indices) {
            val rc = reading[i]
            val expected = if (rc in '\u3041'..'\u3096') (rc.code + 0x60).toChar() else rc
            if (surface[i] != expected) return false
        }
        return true
    }
}
