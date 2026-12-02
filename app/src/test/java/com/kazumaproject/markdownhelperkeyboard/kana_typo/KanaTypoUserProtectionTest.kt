package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TEXT_MACRO
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_TEMPLATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KanaTypoUserProtectionTest {

    @Test
    fun protectsExactUserDictionaryAndLearnedEntries() {
        val userWord = Candidate(
            string = "推しキャラ名",
            type = CANDIDATE_TYPE_USER_DICTIONARY,
            length = 5u,
            score = 1000,
            yomi = "おしきゃら",
        )
        val learnedWord = Candidate(
            string = "特定スラング",
            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
            length = 5u,
            score = 1200,
            yomi = "すらんぐー",
        )
        val partialLearned = Candidate(
            string = "部分一致",
            type = CANDIDATE_TYPE_PARTIAL,
            length = 2u,
            score = 500,
        )
        val normalConv = Candidate(
            string = "通常変換",
            type = CANDIDATE_TYPE_CONVERSION,
            length = 5u,
            score = 8000,
        )

        assertTrue(KanaTypoUserProtection.isProtectedByOriginalCandidates("おしきゃら", listOf(userWord, normalConv)))
        assertTrue(KanaTypoUserProtection.isProtectedByOriginalCandidates("すらんぐー", listOf(normalConv, learnedWord)))
        assertFalse(KanaTypoUserProtection.isProtectedByOriginalCandidates("おしきゃら", listOf(partialLearned, normalConv)))
    }

    @Test
    fun protectsUserTemplateAndTextMacroAndNeverHijacksRank1InMerger() {
        val template = Candidate(
            string = "お世話になっております。田中です。",
            type = CANDIDATE_TYPE_USER_TEMPLATE,
            length = 4u,
            score = 100,
            yomi = "おせわ",
        )
        val macro = Candidate(
            string = "user@example.com",
            type = CANDIDATE_TYPE_TEXT_MACRO,
            length = 4u,
            score = 100,
            yomi = "めあど",
        )
        assertTrue(KanaTypoUserProtection.isProtectedCandidate(template))
        assertTrue(KanaTypoUserProtection.isProtectedCandidate(macro))

        val correction = Candidate(
            string = "誤爆候補",
            type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
            length = 4u,
            score = KanaTypoCandidateMerger.SCORE_PRIMARY_CORRECTION_BASE,
            yomi = "ごばく",
        )
        val merged = KanaTypoCandidateMerger.mergeWithOriginal(
            originalCandidates = listOf(template),
            correctionCandidates = listOf(correction),
        )
        assertEquals("Protected Rank #1 must never be displaced by neural correction", template.string, merged.first().string)
    }
}
