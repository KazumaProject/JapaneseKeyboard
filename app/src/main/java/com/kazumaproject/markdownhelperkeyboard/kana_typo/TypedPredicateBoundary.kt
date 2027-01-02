package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion.CASE_PARTICLES

/** Evidence shared by dictionary flick search and the second-pass edit verifier. */
internal object TypedPredicateBoundary {
    // The two surfaces have already been checked for a common ending. Sentence
    // punctuation is not part of an inflection. Internal punctuation breaks it.
    fun kanaEndingLength(text: String, stem: Int): Int {
        var end = text.length
        while (end > stem + 1) {
            when (text[end - 1].category) {
                CharCategory.OTHER_PUNCTUATION, CharCategory.END_PUNCTUATION,
                CharCategory.FINAL_QUOTE_PUNCTUATION -> end--
                else -> break
            }
        }
        for (i in stem + 1 until end) if (text[i] !in 'ぁ'..'ん') return 0
        return end - stem - 1
    }

    fun hasFinalPunctuation(text: String): Boolean = when (text.lastOrNull()?.category) {
        CharCategory.OTHER_PUNCTUATION, CharCategory.END_PUNCTUATION,
        CharCategory.FINAL_QUOTE_PUNCTUATION -> true
        else -> false
    }

    // A dictionary correction can already be first before the neural verifier
    // sees the typed reading. Resolve only a near tie between adjacent paths.
    fun preferLiteral(input: String, candidates: List<Candidate>, flickCost: Int): List<Candidate> {
        if (candidates.size < 2 || flickCost <= 0) return candidates
        val edit = candidates[0]
        val literal = candidates[1]
        if (edit.correctionMask != ConversionCorrection.JAPANESE_FLICK ||
            literal.correctionMask != 0 || literal.yomi != input ||
            edit.rightId == null || literal.rightId != edit.rightId ||
            edit.effectiveLength != input.length || literal.effectiveLength != input.length ||
            edit.type != CANDIDATE_TYPE_CONVERSION || literal.type != CANDIDATE_TYPE_CONVERSION ||
            edit.dictionaryOrigins.isNotEmpty() || literal.dictionaryOrigins.isNotEmpty() ||
            edit.isManualLearnedScore || literal.isManualLearnedScore ||
            edit.hasProperNounPerson || literal.hasProperNounPerson ||
            edit.initialParticleDiscount != literal.initialParticleDiscount
        ) return candidates
        // Same uncertainty window as the native center-tap surcharge (25%).
        if (literal.score.toLong() - edit.score !in 0L..(flickCost / 4).toLong()) return candidates
        val reading = edit.yomi ?: return candidates
        val a = literal.string
        val b = edit.string
        if (literal.tailIncompleteSignal && (!edit.tailIncompleteSignal || !hasFinalPunctuation(a))) {
            return candidates
        }
        if (!sameInflection(input, reading, a, b)) return candidates
        return candidates.toMutableList().apply {
            this[0] = literal
            this[1] = edit
        }
    }

    fun sameInflection(input: String, reading: String, a: String, b: String): Boolean {
        if (a.length != b.length || input.length != reading.length) return false
        val stem = a.commonPrefixWith(b).length
        if (stem < 2 || stem == a.length || a[stem - 2] !in '一'..'鿿' ||
            a[stem - 1] !in CASE_PARTICLES + "はも" || a[stem] !in '一'..'鿿' ||
            b[stem] !in 'ぁ'..'ん' || kanaEndingLength(a, stem) < 2 ||
            !a.regionMatches(stem + 1, b, stem + 1, a.lastIndex - stem)
        ) return false
        // Align the case marker, single-kana stem and entire inflection
        // against both readings. Never infer an edit from the scripts alone.
        val index = input.length - (a.length - stem)
        if (index < 1 || reading[index] != b[stem] || input[index] == reading[index] ||
            input[index - 1] != a[stem - 1] || !input.regionMatches(0, reading, 0, index) ||
            !input.regionMatches(index + 1, a, stem + 1, a.lastIndex - stem) ||
            !input.regionMatches(index + 1, reading, index + 1, input.lastIndex - index)
        ) return false
        return true
    }
}
