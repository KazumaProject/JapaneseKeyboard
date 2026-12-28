package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputLanguageTest {

    @Test
    fun catalogHasMajorLanguagesWithDistinctTagsAndPromptNames() {
        assertTrue(VoiceInputLanguage.entries.size >= 15)
        val tags = VoiceInputLanguage.entries.map { it.bcp47Tag.lowercase() }
        assertEquals(tags.size, tags.distinct().size)
        assertEquals("Japanese", VoiceInputLanguage.promptLanguageNameFor("ja-JP"))
        assertEquals("Korean", VoiceInputLanguage.promptLanguageNameFor("ko-KR"))
        assertEquals("Simplified Chinese", VoiceInputLanguage.promptLanguageNameFor("zh-CN"))
        assertEquals("Traditional Chinese", VoiceInputLanguage.promptLanguageNameFor("zh-TW"))
        assertEquals("Spanish", VoiceInputLanguage.promptLanguageNameFor("es-ES"))
        assertEquals("English", VoiceInputLanguage.promptLanguageNameFor("en-GB"))
    }

    @Test
    fun normalizationAndLookupHandleCaseUnderscoresAndUnknownTags() {
        assertEquals(VoiceInputLanguage.JAPANESE, VoiceInputLanguage.fromExactTag("ja_jp"))
        assertEquals("ko-KR", VoiceInputLanguage.normalizeTag("ko_kr"))
        assertEquals("ja-JP", VoiceInputLanguage.normalizeTag("   "))
        assertEquals("ja-JP", VoiceInputLanguage.normalizeTag(null))
        assertEquals("sv-SE", VoiceInputLanguage.normalizeTag("sv-SE"))
        assertNull(VoiceInputLanguage.fromExactTag("sv-SE"))
        assertEquals("SV", VoiceInputLanguage.shortLabelFor("sv-SE"))
        assertEquals("EN(UK)", VoiceInputLanguage.shortLabelFor("en-GB"))
        assertEquals("日本語", VoiceInputLanguage.shortLabelFor("ja-JP"))
    }

    @Test
    fun parseAndSerializeQuickLanguagesPreserveOrderDedupeAndFallback() {
        assertEquals(
            listOf("ko-KR", "ja-JP", "en-GB"),
            VoiceInputLanguage.parseQuickLanguages("ko_kr, ja-JP, KO-KR, , en-gb"),
        )
        assertEquals(
            VoiceInputLanguage.DEFAULT_QUICK_TAGS,
            VoiceInputLanguage.parseQuickLanguages(""),
        )
        assertEquals(
            VoiceInputLanguage.DEFAULT_QUICK_TAGS,
            VoiceInputLanguage.parseQuickLanguages(null),
        )
        assertEquals(
            "ko-KR,en-US",
            VoiceInputLanguage.serializeQuickLanguages(listOf("ko-KR", "ko_kr", "en-US")),
        )
        assertEquals(
            VoiceInputLanguage.DEFAULT_QUICK_TAGS_RAW,
            VoiceInputLanguage.serializeQuickLanguages(emptyList()),
        )
    }

    @Test
    fun nextQuickLanguageCyclesOrderedFavoritesAndHandlesEdgeCases() {
        val three = listOf("ja-JP", "en-US", "ko-KR")
        assertEquals("en-US", VoiceInputLanguage.nextQuickLanguage("ja-JP", three))
        assertEquals("ko-KR", VoiceInputLanguage.nextQuickLanguage("en-US", three))
        assertEquals("ja-JP", VoiceInputLanguage.nextQuickLanguage("ko-KR", three))
        // Non-favorite current language jumps to first favorite.
        assertEquals("ja-JP", VoiceInputLanguage.nextQuickLanguage("fr-FR", three))
        // Single favorite stays on that language.
        assertEquals("ko-KR", VoiceInputLanguage.nextQuickLanguage("ko-KR", listOf("ko-KR")))
        assertEquals("ko-KR", VoiceInputLanguage.nextQuickLanguage("ja-JP", listOf("ko-KR")))
    }

    @Test
    fun resolvePreferredEnglishTagAndSegmentSpacing() {
        assertEquals("en-GB", VoiceInputLanguage.resolvePreferredEnglishTag("en-GB", listOf("ja-JP", "en-US")))
        assertEquals("en-AU", VoiceInputLanguage.resolvePreferredEnglishTag("ja-JP", listOf("ja-JP", "en-AU")))
        assertEquals("en-US", VoiceInputLanguage.resolvePreferredEnglishTag("ko-KR", listOf("ja-JP", "ko-KR")))

        assertFalse(VoiceInputLanguage.usesSpaceBetweenSegments("ja-JP"))
        assertFalse(VoiceInputLanguage.usesSpaceBetweenSegments("zh-CN"))
        assertFalse(VoiceInputLanguage.usesSpaceBetweenSegments("zh-TW"))
        assertFalse(VoiceInputLanguage.usesSpaceBetweenSegments("th-TH"))
        assertTrue(VoiceInputLanguage.usesSpaceBetweenSegments("en-US"))
        assertTrue(VoiceInputLanguage.usesSpaceBetweenSegments("ko-KR"))
        assertTrue(VoiceInputLanguage.usesSpaceBetweenSegments("fr-FR"))
    }
}
