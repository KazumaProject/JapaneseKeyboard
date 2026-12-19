package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

import com.google.gson.JsonParser
import com.kazumaproject.core.domain.extensions.toZenkaku
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RomajiKanaConverterCustomLayoutTest {
    private val defaultHalfWidthRules: Map<String, Pair<String, Int>> =
        JsonParser.parseString(javaClass.getResource("/romaji/default-312.json")!!.readText())
            .asJsonObject
            .entrySet()
            .associate { (key, value) ->
                key to (value.asJsonArray[0].asString to value.asJsonArray[1].asInt)
            }

    private val defaultZenkakuKeyedConverter = RomajiKanaConverter(
        defaultHalfWidthRules.mapKeys { (key, _) ->
            buildString(key.length) { for (ch in key) append(ch.toZenkaku()) }
        }
    )

    private val defaultHalfWidthKeyedConverter = RomajiKanaConverter(defaultHalfWidthRules)

    private val bothConverters = listOf(
        "zenkaku-keyed" to defaultZenkakuKeyedConverter,
        "halfwidth-keyed" to defaultHalfWidthKeyedConverter,
    )

    @Test
    fun convertCustomLayout_preservesReportedSymbolsWithoutNfkcCorruption() {
        val preservedInputs = listOf(
            "…",      // U+2026 horizontal ellipsis (must not become "。。。")
            "‥",      // U+2025 two dot leader (must not become "。。")
            "：",     // U+FF1A full-width colon (must not become ":")
            "！",     // U+FF01 full-width exclamation (must not become "!")
            "？",     // U+FF1F full-width question (must not become "?")
            "ｰ ",     // U+FF70 half-width katakana prolonged sound + space (must not become "ー ")
            "……",     // two ellipses
            "（）",   // full-width parentheses
            "「」",   // corner brackets
            "－",     // U+FF0D full-width hyphen-minus
            "．",     // U+FF0E full-width full stop
            "，",     // U+FF0C full-width comma
            "　",     // U+3000 full-width space
            "Ａ",     // U+FF21 full-width uppercase A
            "①㎡㈱",  // NFKC-decomposable compatibility symbols
        )
        for ((label, converter) in bothConverters) {
            for (input in preservedInputs) {
                assertEquals("$label: convertCustomLayout($input)", input, converter.convertCustomLayout(input))
                assertEquals("$label: convertCustomLayoutAppend(\"\", $input)", input, converter.convertCustomLayoutAppend("", input))
            }
        }
    }

    @Test
    fun convertCustomLayout_keepsStandardHalfWidthAndFullWidthRomajiConversion() {
        val cases = listOf(
            "konnnichiha" to "こんにちは",
            "chotto" to "ちょっと",
            "yappari" to "やっぱり",
            "gakkou" to "がっこう",
            "kanntann" to "かんたん",
            "z." to "…",
            "z-" to "〜",
            "z/" to "・",
            "-" to "ー",
            "." to "。",
            "," to "、",
            "[" to "「",
            "]" to "」",
            "d'yu" to "でゅ",
            "xtsu" to "っ",
            "nn" to "ん",
            // Full-width lowercase Latin letters still convert to kana
            "ｋｏｎｎｎｉｃｈｉｈａ" to "こんにちは",
            "ｃｈｏｔｔｏ" to "ちょっと",
            "ｇｒｅａｔ" to "ｇれあｔ",
            // Single trailing 'n' must stay pending (regression for d8652c56b)
            "n" to "n",
            "ka" to "か",
            "kan" to "かn",
        )
        for ((label, converter) in bothConverters) {
            for ((input, expected) in cases) {
                assertEquals("$label: $input", expected, converter.convertCustomLayout(input))
            }
        }
    }

    @Test
    fun convertCustomLayoutAppend_incrementalTypingMatchesExpectedKana() {
        val incrementalCases = listOf(
            "konnnichiha" to "こんにちは",
            "chotto" to "ちょっと",
            "yappari" to "やっぱり",
            "d'yu" to "でゅ",
            "xtsu" to "っ",
            "z." to "…",
            "nn" to "ん",
            "ｔａ" to "た",
            "ｔｔａ" to "った",
        )
        for ((label, converter) in bothConverters) {
            for ((input, expected) in incrementalCases) {
                var state = ""
                for (ch in input) {
                    state = converter.convertCustomLayoutAppend(state, ch.toString())
                }
                assertEquals("$label: incremental($input)", expected, state)
            }
        }
    }

    @Test
    fun convertCustomLayoutAppend_doesNotRetroactivelyRewritePriorSymbols() {
        val converter = defaultZenkakuKeyedConverter

        // Markdown list marker "- " entered literally, then typing Japanese "aka"
        var state = "- "
        for (ch in "aka") {
            state = converter.convertCustomLayoutAppend(state, ch.toString())
        }
        assertEquals("- あか", state)

        // Shifted literal "-" followed by romaji "a" must stay "-あ", not "ーあ"
        assertEquals("-あ", converter.convertCustomLayoutAppend("-", "a"))

        // Existing literal "." followed by "a" must stay ".あ", not "。あ"
        assertEquals(".あ", converter.convertCustomLayoutAppend(".", "a"))

        // Existing "…" followed by "ka" must stay "…か", not "。。。か"
        state = "…"
        for (ch in "ka") {
            state = converter.convertCustomLayoutAppend(state, ch.toString())
        }
        assertEquals("…か", state)

        // Existing "…z" followed by "." must combine trailing "z." into "……"
        assertEquals("……", converter.convertCustomLayoutAppend("…z", "."))

        // Existing full-width punctuation and half-width prolonged mark followed by romaji
        assertEquals("：か", converter.convertCustomLayoutAppend("：k", "a"))
        assertEquals("！あ", converter.convertCustomLayoutAppend("！", "a"))
        assertEquals("？あ", converter.convertCustomLayoutAppend("？", "a"))
        assertEquals("ｰ か", converter.convertCustomLayoutAppend("ｰ k", "a"))

        // Pending "n" followed by symbol preserves both without corrupting symbol
        assertEquals("n…", converter.convertCustomLayoutAppend("n", "…"))
    }

    @Test
    fun convertCustomLayout_handlesMalformedConsumeSafely() {
        for (consume in listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE)) {
            val converter = RomajiKanaConverter(mapOf("a" to ("あ" to consume)))
            assertEquals("！あ", converter.convertCustomLayout("！a"))
        }
    }

    @Test
    fun shouldConvertCustomMultiCharInRomajiMode_onlyConvertsUnshiftedLowercaseLatin() {
        // Multi-char symbol/spacing/punctuation outputs must NOT be routed through romaji conversion
        val literalOutputs = listOf(
            "",
            "- ",
            "ｰ ",
            "* ",
            "+ ",
            "……",
            "（）",
            "「」",
            "[]",
            "...",
            "---",
            "->",
            "こんにちは",
            "SHI",
            "Ka",
            "a1",
            "a ",
        )
        for (output in literalOutputs) {
            assertFalse("Expected literal for [$output]", shouldConvertCustomMultiCharInRomajiMode(output, isShiftOrCapsActive = false))
            assertFalse("Expected literal with shift for [$output]", shouldConvertCustomMultiCharInRomajiMode(output, isShiftOrCapsActive = true))
        }

        // Pure lowercase Latin sequences (half- or full-width) convert only when unshifted
        for (romaji in listOf("ka", "shi", "tsu", "ｋａ", "ｓｈｉ")) {
            assertTrue("Expected romaji conversion for [$romaji]", shouldConvertCustomMultiCharInRomajiMode(romaji, isShiftOrCapsActive = false))
            assertFalse("Expected shift to bypass romaji conversion for [$romaji]", shouldConvertCustomMultiCharInRomajiMode(romaji, isShiftOrCapsActive = true))
        }
    }

    @Test
    fun customRomajiScreenConverter_convertAppendPreservesPriorSymbolsAndSupportsMultiCharRules() {
        val converter = CustomRomajiScreenConverter(defaultHalfWidthRules, autoSokuon = true, autoN = true)
        assertEquals("- あ", converter.convertAppend("- ", "a"))
        assertEquals("-あ", converter.convertAppend("-", "a"))
        assertEquals("んk", converter.convertAppend("n", "k"))
        assertEquals("っp", converter.convertAppend("p", "p"))
        assertEquals("…か", converter.convertAppend("…k", "a"))

        // Custom multi-char symbol rule ("--" -> "―") still works across keystrokes
        val customSymbolConverter = CustomRomajiScreenConverter(
            rules = mapOf("--" to ("―" to 2), "a" to ("あ" to 1)),
            autoSokuon = true,
            autoN = true,
        )
        assertEquals("―", customSymbolConverter.convertAppend("-", "-"))
        assertEquals("- あ", customSymbolConverter.convertAppend("- ", "a"))
    }

    @Test
    fun flushCustomLayout_handlesBothHalfWidthAndFullWidthLowercaseNWithoutCorruptingSymbols() {
        val converter = defaultZenkakuKeyedConverter
        assertEquals("かん", converter.flushCustomLayout("かn"))
        assertEquals("かん", converter.flushCustomLayout("かｎ"))
        assertEquals("かN", converter.flushCustomLayout("かN"))
        assertEquals("かＮ", converter.flushCustomLayout("かＮ"))
        assertEquals("…", converter.flushCustomLayout("…"))
        assertEquals("ｰ ", converter.flushCustomLayout("ｰ "))
    }

    @Test
    fun convertCustomLayoutAppend_matchesFullConversionAcrossAll312RulesAndGemination() {
        val inputs = defaultHalfWidthRules.keys.flatMap { key ->
            val wideKey = buildString(key.length) {
                for (ch in key) append(if (ch in 'a'..'z') (ch.code + 0xFEE0).toChar() else ch)
            }
            buildList {
                add(key)
                add(wideKey)
                if (key.first() in "kstcpbdfghjmqrvwz") {
                    add(key.first() + key)
                }
            }
        }
        for ((label, converter) in bothConverters) {
            for (input in inputs) {
                var fullState = ""
                var appendState = ""
                for ((idx, ch) in input.withIndex()) {
                    val s = ch.toString()
                    fullState = converter.convertCustomLayout(fullState + s)
                    appendState = converter.convertCustomLayoutAppend(appendState, s)
                    assertEquals("$label: parity mismatch on [$input] at index $idx", fullState, appendState)
                }
            }
        }
    }

    @Test
    fun customRomajiScreenConverter_convertAppendMatchesFullConvertAcrossAllSettingsAndRules() {
        val sampleKeys = defaultHalfWidthRules.keys.flatMap { key ->
            buildList {
                add(key)
                if (key.first() in "kstcpbdfghljmqrvwxyz") {
                    add(key.first() + key)
                    add("n$key")
                }
            }
        }
        for (autoSokuon in listOf(false, true)) {
            for (autoN in listOf(false, true)) {
                val converter = CustomRomajiScreenConverter(
                    rules = defaultHalfWidthRules,
                    autoSokuon = autoSokuon,
                    autoN = autoN,
                )
                for (input in sampleKeys) {
                    var fullState = ""
                    var appendState = ""
                    for ((idx, ch) in input.withIndex()) {
                        val s = ch.toString()
                        fullState = converter.convert(fullState + s)
                        appendState = converter.convertAppend(appendState, s)
                        assertEquals(
                            "sokuon=$autoSokuon n=$autoN parity mismatch on [$input] at index $idx",
                            fullState,
                            appendState,
                        )
                    }
                }
            }
        }
    }
}
