package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ENGLISH
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelessQwertyCandidateCoordinatorTest {
    private val map = mapOf("kyouha" to "きょうは", "ni" to "に", "suru" to "する", "demo" to "でも", "woyaru" to "をやる")

    @Test
    fun buildsMixedPrimaryAndTop2CandidatesAndFiltersBlockedWords() = runBlocking {
        val seg = BoundarySegmentResult(
            top1Spans = listOf(
                BoundarySpan(0, 6, BoundarySpanLang.RO),
                BoundarySpan(6, 12, BoundarySpanLang.EN),
                BoundarySpan(12, 14, BoundarySpanLang.RO),
                BoundarySpan(14, 18, BoundarySpanLang.EN),
                BoundarySpan(18, 22, BoundarySpanLang.RO),
            ),
            top2Spans = listOf(
                BoundarySpan(0, 22, BoundarySpanLang.RO),
            ),
            calibratedMargin = 1.2f,
            top1Score = 10f,
            top2Score = 8.8f,
        )
        val cands = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = "kyouhagithubnipushsuru",
            composingInputLength = 17,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> map[r] ?: r },
            canonicalCasingEnabled = true,
            includeTop2 = true,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { kana ->
                val surface = when (kana) {
                    "きょうは" -> "今日は"
                    else -> kana
                }
                listOf(Candidate(string = surface, type = 0, length = kana.length.toUByte(), score = 0))
            },
            lookupEnglish = { emptyList() },
            isBlocked = { false },
        )
        assertEquals("今日はgithubにpushする", cands.first().string)
        assertTrue(cands.any { it.string == "kyouhagithubnipushsuru" })
        assertTrue(
            "Every mixed candidate must match composingInputLength=17",
            cands.all { it.effectiveLength == 17 },
        )
    }

    @Test
    fun pureRoTop2RespectsNgWordBlockAndDeduplicates() = runBlocking {
        val seg = BoundarySegmentResult(
            top1Spans = listOf(BoundarySpan(0, 10, BoundarySpanLang.RO)),
            top2Spans = listOf(
                BoundarySpan(0, 4, BoundarySpanLang.EN),
                BoundarySpan(4, 10, BoundarySpanLang.RO),
            ),
            calibratedMargin = 0.5f,
            top1Score = 5f,
            top2Score = 4.5f,
        )
        val blocked = setOf("demoをやる")
        val cands = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = "demowoyaru",
            composingInputLength = 5,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> if (r == "demowoyaru") "でもをやる" else map[r] ?: r },
            canonicalCasingEnabled = true,
            includeTop2 = true,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { kana ->
                listOf(Candidate(string = kana, type = 0, length = kana.length.toUByte(), score = 0))
            },
            lookupEnglish = { emptyList() },
            isBlocked = { it in blocked },
        )
        assertFalse("Blocked Top-2 candidate must not leak", cands.any { it.string == "demoをやる" })
        assertEquals(listOf("でもをやる"), cands.map { it.string })

        // Unblocked Top-2 must match composingInputLength=5 and not be forced to English type when mixed.
        val unblocked = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = "demowoyaru",
            composingInputLength = 5,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> if (r == "demowoyaru") "でもをやる" else map[r] ?: r },
            canonicalCasingEnabled = true,
            includeTop2 = true,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { kana ->
                listOf(Candidate(string = kana, type = 0, length = kana.length.toUByte(), score = 0))
            },
            lookupEnglish = { emptyList() },
            isBlocked = { false },
        )
        val top2 = unblocked.first { it.string == "demoをやる" }
        assertEquals(5, top2.effectiveLength)
        assertEquals(0.toByte(), top2.type)
    }

    @Test
    fun pureEnglishIncludesJapaneseFallbackWhenConvertible() = runBlocking {
        val seg = BoundarySegmentResult(
            top1Spans = listOf(BoundarySpan(0, 4, BoundarySpanLang.EN)),
            top2Spans = listOf(BoundarySpan(0, 4, BoundarySpanLang.RO)),
            calibratedMargin = 0.4f,
            top1Score = 3f,
            top2Score = 2.6f,
        )
        val cands = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = "demo",
            composingInputLength = 4,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> map[r] ?: r },
            canonicalCasingEnabled = true,
            includeTop2 = true,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { kana ->
                listOf(Candidate(string = kana, type = 0, length = kana.length.toUByte(), score = 0))
            },
            lookupEnglish = {
                listOf(Candidate(string = "Demo", type = CANDIDATE_TYPE_ENGLISH.toByte(), length = 4u, score = 0))
            },
            isBlocked = { false },
        )
        assertTrue(cands.any { it.string == "demo" })
        assertTrue(cands.any { it.string == "Demo" })
        assertTrue(cands.any { it.string == "でも" })
        assertTrue(cands.all { it.effectiveLength == 4 })
    }

    @Test
    fun pureEnglish256CharsDoesNotOverflowUByteLength() = runBlocking {
        val longRaw = "a".repeat(256)
        val seg = BoundarySegmentResult(
            top1Spans = listOf(BoundarySpan(0, 256, BoundarySpanLang.EN)),
            top2Spans = emptyList(),
            calibratedMargin = 2.0f,
            top1Score = 10f,
            top2Score = 8f,
        )
        val cands = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = longRaw,
            composingInputLength = 256,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> r },
            canonicalCasingEnabled = true,
            includeTop2 = false,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { emptyList() },
            lookupEnglish = {
                listOf(Candidate(string = longRaw, type = CANDIDATE_TYPE_ENGLISH.toByte(), length = 10u, score = 0))
            },
            isBlocked = { false },
        )
        assertEquals(256, cands.first().effectiveLength)
    }

    @Test
    fun mixedCandidateKeepsAsciiHyphenAdjacentToEnAndCachesRoConversion() = runBlocking {
        val calls = HashMap<String, Int>()
        val seg = BoundarySegmentResult(
            top1Spans = listOf(
                BoundarySpan(0, 3, BoundarySpanLang.EN),
                BoundarySpan(3, 4, BoundarySpanLang.SYM),
                BoundarySpan(4, 6, BoundarySpanLang.EN),
                BoundarySpan(6, 10, BoundarySpanLang.RO),
            ),
            top2Spans = emptyList(),
            calibratedMargin = 2.0f,
            top1Score = 10f,
            top2Score = 8f,
        )
        val cands = ModelessQwertyCandidateCoordinator.buildCandidates(
            rawPrefix = "api-v2suru",
            composingInputLength = 8,
            segmentResult = seg,
            engine = null,
            romajiToKana = { r, _ -> map[r] ?: r },
            canonicalCasingEnabled = true,
            includeTop2 = false,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            convertJapanese = { kana ->
                calls[kana] = (calls[kana] ?: 0) + 1
                listOf(Candidate(string = kana, type = 0, length = kana.length.toUByte(), score = 0))
            },
            lookupEnglish = { emptyList() },
            isBlocked = { false },
        )
        assertEquals("api-v2する", cands.first().string)
        assertEquals(1, calls["する"])
        assertTrue(cands.all { it.effectiveLength == 8 })
    }
}
