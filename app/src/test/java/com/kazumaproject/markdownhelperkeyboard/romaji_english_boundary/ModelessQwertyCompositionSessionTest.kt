package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import java.io.File
import java.util.Locale

class ModelessQwertyCompositionSessionTest {
    private fun loadEngine(): RomajiEnglishBoundaryEngine {
        val bytes = listOf(
            File("src/main/assets/boundary/romaji_english_boundary_v1.smbd"),
            File("app/src/main/assets/boundary/romaji_english_boundary_v1.smbd"),
        ).first { it.isFile }.readBytes()
        return RomajiEnglishBoundaryEngine().also { assertTrue(it.loadFromBytes(bytes)) }
    }

    private val basicTable = mapOf(
        "kyo" to "きょ", "kyou" to "きょう", "ha" to "は", "ni" to "に", "no" to "の",
        "de" to "で", "wo" to "を", "su" to "す", "ru" to "る", "tsu" to "つ", "ku" to "く",
        "ka" to "か", "wa" to "わ", "ta" to "た", "shi" to "し", "mi" to "み", "re" to "れ",
        "te" to "て", "i" to "い", "ma" to "ま", "a" to "あ", "u" to "う", "e" to "え", "o" to "お",
        "mo" to "も", "ya" to "や", "ga" to "が", "na" to "な", "sa" to "さ", "ki" to "き",
        "ra" to "ら", "ri" to "り", "ko" to "こ", "so" to "そ", "to" to "と", "go" to "ご",
        "n" to "ん",
    )

    private fun simpleRomajiToKana(raw: String, flushTrailingN: Boolean): String {
        val sb = StringBuilder()
        var i = 0
        val lower = raw.lowercase()
        while (i < lower.length) {
            if (i + 1 < lower.length && lower[i] == lower[i + 1] && lower[i] in "kstcp") {
                sb.append('っ')
                i++
                continue
            }
            var matched = false
            for (len in 4 downTo 1) {
                if (i + len > lower.length) continue
                val key = lower.substring(i, i + len)
                if (key == "n" && !(flushTrailingN && i + 1 == lower.length)) continue
                val kana = basicTable[key]
                if (kana != null) {
                    sb.append(kana)
                    i += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                sb.append(lower[i])
                i++
            }
        }
        return sb.toString()
    }

    @Test
    fun incrementalTypingAndBackspaceResegmentCleanly() {
        loadEngine().use { engine ->
            val session = ModelessQwertyCompositionSession()
            var rendered = ""
            for (ch in "githubnipushsuru") {
                val out = session.appendChar(
                    ch = ch,
                    leftContext = "",
                    engine = engine,
                    romajiToKana = ::simpleRomajiToKana,
                    canonicalCasingEnabled = true,
                    halfWidthNumber = false,
                    halfWidthSymbol = false,
                    currentInput = rendered,
                    currentTail = "",
                )
                rendered = out.renderedPrefix
            }
            assertEquals("githubnipushsuru", session.rawPrefix)
            // Completed EN spans receive canonical casing once followed by subsequent spans.
            assertTrue("Expected GitHub in '$rendered'", rendered.contains("GitHub"))
            assertTrue("Expected push in '$rendered'", rendered.contains("push"))
            assertTrue("Expected に in '$rendered'", rendered.contains("に"))
            assertTrue("Expected する in '$rendered'", rendered.contains("する"))

            val deleted = session.deleteLastChar(
                leftContext = "",
                engine = engine,
                romajiToKana = ::simpleRomajiToKana,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
            )
            assertNotNull(deleted)
            assertEquals("githubnipushsur", deleted!!.rawPrefix)
        }
    }

    @Test
    fun midWordEnglishPreservesLowercaseUntilFinalized() {
        loadEngine().use { engine ->
            val session = ModelessQwertyCompositionSession()
            var rendered = ""
            for (ch in "github") {
                rendered = session.appendChar(
                    ch = ch,
                    leftContext = "",
                    engine = engine,
                    romajiToKana = ::simpleRomajiToKana,
                    canonicalCasingEnabled = true,
                    halfWidthNumber = false,
                    halfWidthSymbol = false,
                    currentInput = rendered,
                    currentTail = "",
                ).renderedPrefix
            }
            assertEquals("github", rendered)
            assertTrue(session.isHighConfidencePureEnglish(engine = engine))

            val finalized = ModelessQwertyCompositionSession.renderSpans(
                raw = session.rawPrefix,
                spans = session.lastResult!!.top1Spans,
                engine = engine,
                romajiToKana = ::simpleRomajiToKana,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
                finalizeTrailingSpan = true,
            )
            assertEquals("GitHub", finalized)
        }
    }

    @Test
    fun japanesePunctuationAndOutOfBandSyncCheckWork() {
        val roPunct = ModelessQwertyCompositionSession.renderSpans(
            raw = "ha,de.ta-",
            spans = listOf(
                BoundarySpan(0, 2, BoundarySpanLang.RO),
                BoundarySpan(2, 3, BoundarySpanLang.SYM),
                BoundarySpan(3, 5, BoundarySpanLang.RO),
                BoundarySpan(5, 6, BoundarySpanLang.SYM),
                BoundarySpan(6, 8, BoundarySpanLang.RO),
                BoundarySpan(8, 9, BoundarySpanLang.SYM),
            ),
            engine = null,
            romajiToKana = ::simpleRomajiToKana,
            canonicalCasingEnabled = false,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            finalizeTrailingSpan = true,
        )
        assertEquals("は、で。たー", roPunct)

        val enPunct = ModelessQwertyCompositionSession.renderSpans(
            raw = "api-v2",
            spans = listOf(
                BoundarySpan(0, 3, BoundarySpanLang.EN),
                BoundarySpan(3, 4, BoundarySpanLang.SYM),
                BoundarySpan(4, 6, BoundarySpanLang.EN),
            ),
            engine = null,
            romajiToKana = ::simpleRomajiToKana,
            canonicalCasingEnabled = false,
            halfWidthNumber = false,
            halfWidthSymbol = false,
            finalizeTrailingSpan = true,
        )
        assertEquals("api-v2", enPunct)

        val session = ModelessQwertyCompositionSession()
        session.appendChar(
            ch = 'a', leftContext = "", engine = null, romajiToKana = ::simpleRomajiToKana,
            canonicalCasingEnabled = true, halfWidthNumber = false, halfWidthSymbol = false,
            currentInput = "", currentTail = "",
        )
        assertTrue(session.isActive())
        assertFalse(session.syncCheck("external_edit", ""))
        assertFalse(session.isActive())
    }

    @Test
    fun realZenkakuRomajiConverterConvertsMixedAndFlushesTrailingNBeforeEn() {
        val defaultZenkakuRules = RomajiMapRepository(mock()).getDefaultMapData().mapKeys { it.key.toZenkaku() }
        val converter = RomajiKanaConverter(defaultZenkakuRules)
        fun convertReal(romaji: String, flushTrailingN: Boolean): String {
            val converted = converter.convertQWERTYZenkaku(romaji.lowercase(Locale.ROOT).toZenkaku())
            return if (flushTrailingN) converter.flushZenkaku(converted).first else converted
        }

        loadEngine().use { engine ->
            assertEquals("わたしはすみれをつかっています", convertReal("watashihasumirewotsukatteimasu", true))
            assertEquals("きった", convertReal("kitta", true))
            assertEquals("かんじ", convertReal("kanji", true))

            val mixedSeg = engine.segment("", "kyouhagithubnipushsuru")!!
            val mixedRendered = ModelessQwertyCompositionSession.renderSpans(
                raw = "kyouhagithubnipushsuru",
                spans = mixedSeg.top1Spans,
                engine = engine,
                romajiToKana = ::convertReal,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
                finalizeTrailingSpan = true,
            )
            assertEquals("きょうはGitHubにpushする", mixedRendered)

            // Trailing 'n' of a completed RO span must flush to 'ん' even before vowel-starting EN span.
            val nihonIphone = ModelessQwertyCompositionSession.renderSpans(
                raw = "nihoniphone",
                spans = listOf(
                    BoundarySpan(0, 5, BoundarySpanLang.RO),
                    BoundarySpan(5, 11, BoundarySpanLang.EN),
                ),
                engine = engine,
                romajiToKana = ::convertReal,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
                finalizeTrailingSpan = true,
            )
            assertEquals("にほんiPhone", nihonIphone)
        }
    }

    @Test
    fun snapshotIfMatchesIsNonMutatingAndAcceptFlushedPrefixWorks() {
        val session = ModelessQwertyCompositionSession()
        assertFalse(ModelessQwertyCompositionSession.isModelessInputChar(' '))
        assertTrue(ModelessQwertyCompositionSession.isModelessInputChar('a'))
        assertTrue(ModelessQwertyCompositionSession.isModelessInputChar('~'))

        session.appendChar(
            ch = 'n', leftContext = "", engine = null,
            romajiToKana = { raw, flush -> if (flush && raw == "n") "ん" else "GitHubにへんかｎ" },
            canonicalCasingEnabled = true, halfWidthNumber = false, halfWidthSymbol = false,
            currentInput = "", currentTail = "",
        )
        assertTrue(session.isActive())
        assertNull(session.snapshotIfMatches("stale", ""))
        // Non-mutating check must keep the active session intact.
        assertTrue(session.isActive())
        val matched = session.snapshotIfMatches("GitHubにへんかｎ", "")
        assertNotNull(matched)
        assertTrue(session.acceptFlushedRenderedPrefix("GitHubにへんかｎ", "GitHubにへんかん"))
        assertEquals("GitHubにへんかん", session.renderedPrefix)
        assertFalse(session.acceptFlushedRenderedPrefix("wrong", "other"))
    }

    @Test
    fun canonicalRuleAppliesToHyphenatedWordAndPreservesExplicitUppercase() {
        loadEngine().use { engine ->
            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "next-js",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                        canonicalDisplay = "Next.js",
                    ),
                ),
            )
            val canonHyphen = ModelessQwertyCompositionSession.renderSpans(
                raw = "next-js",
                spans = listOf(BoundarySpan(0, 7, BoundarySpanLang.EN)),
                engine = engine,
                romajiToKana = ::simpleRomajiToKana,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
                finalizeTrailingSpan = true,
            )
            assertEquals("Next.js", canonHyphen)

            val explicitUpper = ModelessQwertyCompositionSession.renderSpans(
                raw = "GITHUB",
                spans = listOf(BoundarySpan(0, 6, BoundarySpanLang.EN)),
                engine = engine,
                romajiToKana = ::simpleRomajiToKana,
                canonicalCasingEnabled = true,
                halfWidthNumber = false,
                halfWidthSymbol = false,
                finalizeTrailingSpan = true,
            )
            assertEquals("GITHUB", explicitUpper)
        }
    }

    @Test
    fun normalizeLeftContextResetsAtNewlineAndPreventsCrossLineEnglishBias() {
        assertEquals("", ModelessQwertyCompositionSession.normalizeLeftContext("GitHub app\n"))
        assertEquals("今日は", ModelessQwertyCompositionSession.normalizeLeftContext("line1\r\n今日は"))
        assertEquals(
            "6789012345678901",
            ModelessQwertyCompositionSession.normalizeLeftContext("123456789012345678901"),
        )

        loadEngine().use { engine ->
            engine.setDynamicRules(
                listOf(
                    BoundaryDynamicRule(
                        key = "demo",
                        targetLang = BoundarySpanLang.EN,
                        strength = BoundaryRuleStrength.HARD,
                        scope = BoundaryRuleScope.SEGMENT_BOUNDARY,
                    ),
                ),
            )
            val ctx = ModelessQwertyCompositionSession.normalizeLeftContext("GitHub app\n")
            val demoSession = ModelessQwertyCompositionSession()
            var demoRendered = ""
            for (ch in "demowoyaru") {
                demoRendered = demoSession.appendChar(
                    ch = ch,
                    leftContext = ctx,
                    engine = engine,
                    romajiToKana = { r, flush ->
                        when (r) {
                            "woyaru" -> "をやる"
                            else -> simpleRomajiToKana(r, flush)
                        }
                    },
                    canonicalCasingEnabled = true,
                    halfWidthNumber = false,
                    halfWidthSymbol = false,
                    currentInput = demoRendered,
                    currentTail = "",
                ).renderedPrefix
            }
            assertEquals("demoをやる", demoRendered)

            val roSession = ModelessQwertyCompositionSession()
            var roRendered = ""
            for (ch in "watashi") {
                roRendered = roSession.appendChar(
                    ch = ch,
                    leftContext = ctx,
                    engine = engine,
                    romajiToKana = ::simpleRomajiToKana,
                    canonicalCasingEnabled = true,
                    halfWidthNumber = false,
                    halfWidthSymbol = false,
                    currentInput = roRendered,
                    currentTail = "",
                ).renderedPrefix
            }
            assertEquals("わたし", roRendered)
        }
    }
}
