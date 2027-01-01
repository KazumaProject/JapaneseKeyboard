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
    }

    @Test
    fun safeEncodeInputSetsBosSepAndEditOffset() {
        val enEnc = QwertyTypoDecoder.safeEncodeInput(
            leftCtx = "see_you",
            src = "Tomorow",
            maxLen = 56,
        )
        assertEquals(QwertyTypoDecoder.BOS_EN_ID, enEnc.ids[0])
        assertEquals(1 + "see_you".length, enEnc.editOffset)
        assertEquals(QwertyTypoDecoder.SEP_ID, enEnc.ids[enEnc.editOffset])
        assertEquals("tomorow", enEnc.clippedSrc)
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
}
