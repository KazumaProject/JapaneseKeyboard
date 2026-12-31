package com.kazumaproject.markdownhelperkeyboard.kana_typo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwertyTypoDecoderTest {

    @Test
    fun englishLeftContextNormalizationKeepsLastThreeWordsWithinBudget() {
        assertEquals("", QwertyTypoDecoder.normalizeEnLeftContext("   "))
        assertEquals("see_you", QwertyTypoDecoder.normalizeEnLeftContext("See you!"))
        assertEquals(
            "doing_very_well",
            QwertyTypoDecoder.normalizeEnLeftContext("I am doing very well"),
        )
        val longCtx = QwertyTypoDecoder.normalizeEnLeftContext("internationalization extraordinary communication")
        assertEquals(QwertyTypoDecoder.MAX_EN_LEFT_CTX_CHARS, longCtx.length)
        assertTrue(longCtx.endsWith("communication"))
    }

    @Test
    fun inputValidationFiltersOutInvalidAndShortStrings() {
        assertFalse(QwertyTypoDecoder.isValidEnglishWordInput("to"))
        assertFalse(QwertyTypoDecoder.isValidEnglishWordInput("abc123"))
        assertFalse(QwertyTypoDecoder.isValidEnglishWordInput("---"))
        assertTrue(QwertyTypoDecoder.isValidEnglishWordInput("don't"))
        assertTrue(QwertyTypoDecoder.isValidEnglishWordInput("well-known"))

        assertFalse(QwertyTypoDecoder.isValidRomajiInput("ka"))
        assertFalse(QwertyTypoDecoder.isValidRomajiInput("あいうえお"))
        assertTrue(QwertyTypoDecoder.isValidRomajiInput("arigatou"))
        assertTrue(QwertyTypoDecoder.isValidRomajiInput("konnichiwa,"))
    }

    @Test
    fun safeEncodeInputSetsBosSepAndEditOffset() {
        val enEnc = QwertyTypoDecoder.safeEncodeInput(
            task = QwertyTypoTask.ENGLISH,
            leftCtx = "see_you",
            src = "Tomorow",
            maxLen = 56,
        )
        assertEquals(QwertyTypoDecoder.BOS_EN_ID, enEnc.ids[0])
        assertEquals(1 + "see_you".length, enEnc.editOffset)
        assertEquals(QwertyTypoDecoder.SEP_ID, enEnc.ids[enEnc.editOffset])
        assertEquals("tomorow", enEnc.clippedSrc)

        val roEnc = QwertyTypoDecoder.safeEncodeInput(
            task = QwertyTypoTask.ROMAJI,
            leftCtx = "ignored",
            src = "Arigatpu",
            maxLen = 84,
        )
        assertEquals(QwertyTypoDecoder.BOS_RO_ID, roEnc.ids[0])
        assertEquals(0, roEnc.editOffset)
        assertEquals("arigatpu", roEnc.clippedSrc)
    }

    @Test
    fun romajiConversionAndBrokenClusterDetectionMatchSumireRules() {
        assertEquals("ありがとう", QwertyTypoDecoder.romajiToKana("arigatou"))
        assertEquals("すみませn", QwertyTypoDecoder.romajiToKana("sumimasen"))
        assertEquals("すみませんね", QwertyTypoDecoder.romajiToKana("sumimasennne"))
        assertEquals("こんにちは", QwertyTypoDecoder.romajiToKana("konnnichiha"))
        assertEquals("きょうは", QwertyTypoDecoder.romajiToKana("kyouha"))
        assertEquals("ちょっと", QwertyTypoDecoder.romajiToKana("chotto"))
        assertEquals("しんぶn", QwertyTypoDecoder.romajiToKana("shinbun"))
        assertEquals("しんぶんを", QwertyTypoDecoder.romajiToKana("shinbunwo"))

        assertTrue(QwertyTypoDecoder.isValidCompleteRomaji("arigatou"))
        assertFalse(QwertyTypoDecoder.hasBrokenRomajiCluster("arigatou"))
        assertTrue(QwertyTypoDecoder.hasBrokenRomajiCluster("arigatpu"))
        assertTrue(QwertyTypoDecoder.hasBrokenRomajiCluster("sumimasebn"))
        assertFalse(QwertyTypoDecoder.isValidCompleteRomaji("arigatpu"))
        assertFalse(QwertyTypoDecoder.isValidCompleteRomaji("sumimasebn"))
    }

    @Test
    fun unambiguousContractionDropsAreProtected() {
        assertTrue(QwertyTypoDecoder.isUnambiguousContractionDrop("dont"))
        assertTrue(QwertyTypoDecoder.isUnambiguousContractionDrop("cant"))
        assertFalse(QwertyTypoDecoder.isUnambiguousContractionDrop("well"))
        assertFalse(QwertyTypoDecoder.isUnambiguousContractionDrop("were"))
    }

    @Test
    fun applyInputCasingPreservesAllCapsTitleAndCanonicalCasing() {
        assertEquals("tomorrow", QwertyTypoDecoder.applyInputCasing("tomorow", "tomorrow"))
        assertEquals("Tomorrow", QwertyTypoDecoder.applyInputCasing("Tomorow", "tomorrow"))
        assertEquals("TOMORROW", QwertyTypoDecoder.applyInputCasing("TOMOROW", "tomorrow"))
        assertEquals("Monday", QwertyTypoDecoder.applyInputCasing("mondy", "monday", canonicalMatch = "Monday"))
        assertEquals("Monday", QwertyTypoDecoder.applyInputCasing("Mondy", "monday", canonicalMatch = "Monday"))
        assertEquals("MONDAY", QwertyTypoDecoder.applyInputCasing("MONDY", "monday", canonicalMatch = "Monday"))
    }

    @Test
    fun decodeEnBlocksOutOfVocabWhenNotConfirmedPrefix() {
        val src = "tomorow"
        // Force tag=KEEP everywhere except position 5 ('o' -> append 'r' after 'o' -> "tomorrow").
        val logits = Array(src.length + 1) {
            FloatArray(QwertyTypoDecoder.NUM_TAGS) { -10f }.apply {
                this[QwertyTypoDecoder.KEEP_TAG_ID] = 5f
            }
        }
        val appendRTag = QwertyTypoDecoder.APPEND_BASE_ID + ('r' - 'a')
        logits[5][QwertyTypoDecoder.KEEP_TAG_ID] = -5f
        logits[5][appendRTag] = 10f

        val accepted = QwertyTypoDecoder.decodeEnProduction(
            src = src,
            editLogits = logits,
            isWordInVocab = { it == "tomorrow" },
            isPrefixInVocab = { "tomorrow".startsWith(it) },
            params = QwertyTypoDecodeParams.enV2Default(),
        )
        assertTrue(accepted.changed)
        assertEquals("tomorrow", accepted.autoCorrect)

        val rejected = QwertyTypoDecoder.decodeEnProduction(
            src = src,
            editLogits = logits,
            isWordInVocab = { false },
            isPrefixInVocab = { false },
            params = QwertyTypoDecodeParams.enV2Default(),
        )
        assertFalse(rejected.changed)
        assertEquals(src, rejected.autoCorrect)
    }

    @Test
    fun romajiGlideSegmentTrackerGuardsOnlyMatchingGlidedSegments() {
        val tracker = com.kazumaproject.markdownhelperkeyboard.converter.glide.RomajiGlideSegmentTracker()
        assertFalse(tracker.hasActiveSegmentFor(""))
        assertFalse(tracker.hasActiveSegmentFor("arigatpu"))

        tracker.recordAppendedSegment(prefixLength = 0, text = "hello")
        assertTrue(tracker.hasActiveSegmentFor("hello"))
        assertTrue(tracker.hasActiveSegmentFor("hellos"))
        assertFalse(tracker.hasActiveSegmentFor("hell"))
        assertFalse(tracker.hasActiveSegmentFor("world"))

        assertEquals("hello", tracker.popTrailingSegmentIfMatches("hello")?.text)
        assertFalse(tracker.hasActiveSegmentFor("hello"))

        tracker.recordAppendedSegment(prefixLength = 0, text = "ありがとう")
        assertTrue(tracker.hasActiveSegmentFor("ありがとう"))
        tracker.clear()
        assertFalse(tracker.hasActiveSegmentFor("ありがとう"))
    }
}
