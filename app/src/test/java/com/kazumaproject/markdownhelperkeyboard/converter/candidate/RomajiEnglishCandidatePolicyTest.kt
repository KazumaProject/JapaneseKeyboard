package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RomajiEnglishCandidatePolicyTest {

    private fun cand(text: String, type: Byte = 1, score: Int = 1000, len: Int = 4): Candidate =
        Candidate(string = text, type = type, length = len.toUByte(), score = score, fullLength = len)

    @Test
    fun googleWithInteriorLatinPromotesExactEnglishRightAfterLiteralReading() {
        val base = listOf(
            cand("ごおgぇ", type = 3, score = 6000),
            cand("5おgぇ", type = 1, score = 7000),
            cand("後おgぇ", type = 1, score = 7100),
            cand("google", type = 31, score = 29001),
            cand("Google", type = 31, score = 29003),
        )
        val merged = RomajiEnglishCandidatePolicy.injectEnglishCandidates(
            input = "ごおgぇ",
            rawRomaji = "google",
            dictionaryMatches = listOf("google", "Google"),
            candidates = base,
        )
        assertEquals(listOf("ごおgぇ", "google", "Google", "5おgぇ", "後おgぇ"), merged.map { it.string })
        val googleCand = merged.first { it.string == "google" }
        assertEquals(4, googleCand.fullLength)
        assertEquals(4, googleCand.length.toInt())
        assertEquals(31.toByte(), googleCand.type)
    }

    @Test
    fun nonDictionaryInteriorLatinWordStillSurfacesRawTyping() {
        val base = listOf(cand("こtぃn", type = 3, len = 4), cand("個tぃn", type = 1, len = 4))
        val merged = RomajiEnglishCandidatePolicy.injectEnglishCandidates(
            input = "こtぃn",
            rawRomaji = "kotlin",
            dictionaryMatches = emptyList(),
            candidates = base,
        )
        assertEquals(listOf("こtぃn", "kotlin", "Kotlin", "個tぃn"), merged.map { it.string })
    }

    @Test
    fun dualHitPureKanaWordStaysBehindTopTwoJapaneseCandidates() {
        val base = listOf(
            cand("負け", type = 1, len = 2),
            cand("まけ", type = 3, len = 2),
            cand("負", type = 1, len = 2),
        )
        val merged = RomajiEnglishCandidatePolicy.injectEnglishCandidates(
            input = "まけ",
            rawRomaji = "make",
            dictionaryMatches = listOf("make", "Make"),
            candidates = base,
        )
        assertEquals(listOf("負け", "まけ", "make", "Make", "負"), merged.map { it.string })
    }

    @Test
    fun shortTwoLetterWordsAndNormalJapaneseAreUntouched() {
        val particleBase = listOf(cand("の", type = 3, len = 1), cand("野", type = 1, len = 1))
        assertEquals(
            particleBase,
            RomajiEnglishCandidatePolicy.injectEnglishCandidates(
                input = "の",
                rawRomaji = "no",
                dictionaryMatches = listOf("no", "No"),
                candidates = particleBase,
            ),
        )
        val japaneseBase = listOf(cand("餡子", type = 1, len = 3), cand("あんこ", type = 3, len = 3))
        assertEquals(
            japaneseBase,
            RomajiEnglishCandidatePolicy.injectEnglishCandidates(
                input = "あんこ",
                rawRomaji = "anko",
                dictionaryMatches = emptyList(),
                candidates = japaneseBase,
            ),
        )
    }

    @Test
    fun respectsUserPrioritizedEntriesAndNgWordBlocking() {
        val learnedGoogle = cand("Google", type = CANDIDATE_TYPE_LEARNED_DICTIONARY, score = 100)
        val base = listOf(learnedGoogle, cand("ごおgぇ", type = 3), cand("5おgぇ", type = 1))
        val merged = RomajiEnglishCandidatePolicy.injectEnglishCandidates(
            input = "ごおgぇ",
            rawRomaji = "google",
            dictionaryMatches = listOf("google", "Google"),
            candidates = base,
            isBlocked = { it == "google" },
        )
        assertEquals(listOf("Google", "ごおgぇ", "5おgぇ"), merged.map { it.string })
        assertFalse(merged.any { it.string == "google" })
    }

    @Test
    fun unlikelyJapaneseReadingDetectsSmallKanaStartsAndSokuonSmallKana() {
        assertTrue(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("ごおgぇ"))
        assertTrue(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("あっpぇ"))
        assertTrue(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("ぃね"))
        assertTrue(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("ぉぎn"))
        assertTrue(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("へっぉ"))
        assertFalse(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("かn"))
        assertFalse(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("たべr"))
        assertFalse(RomajiEnglishCandidatePolicy.isUnlikelyJapaneseReading("あんこ"))
    }

    @Test
    fun mixedCaseCanonicalDictionaryWordDoesNotAddRedundantTitleCase() {
        val base = listOf(cand("いpほね", type = 3, len = 4), cand("意pほね", type = 1, len = 4))
        val merged = RomajiEnglishCandidatePolicy.injectEnglishCandidates(
            input = "いpほね",
            rawRomaji = "iphone",
            dictionaryMatches = listOf("iPhone"),
            candidates = base,
        )
        assertEquals(listOf("いpほね", "iPhone", "iphone", "意pほね"), merged.map { it.string })
    }

    @Test
    fun pureLatinCapsLockOrFullWidthInputIsLeftUntouched() {
        val asciiBase = listOf(
            cand("GOOGLE", type = 1, len = 6),
            cand("google", type = 1, len = 6),
            cand("Google", type = 1, len = 6),
            cand("ＧＯＯＧＬＥ", type = 1, len = 6),
        )
        assertEquals(
            asciiBase,
            RomajiEnglishCandidatePolicy.injectEnglishCandidates(
                input = "GOOGLE",
                rawRomaji = "GOOGLE",
                dictionaryMatches = listOf("google", "Google"),
                candidates = asciiBase,
            ),
        )

        val fullWidthBase = listOf(
            cand("GOOGLE", type = 1, len = 6),
            cand("ＧＯＯＧＬＥ", type = 3, len = 6),
        )
        assertEquals(
            fullWidthBase,
            RomajiEnglishCandidatePolicy.injectEnglishCandidates(
                input = "ＧＯＯＧＬＥ",
                rawRomaji = "GOOGLE",
                dictionaryMatches = listOf("google", "Google"),
                candidates = fullWidthBase,
            ),
        )
    }
}
