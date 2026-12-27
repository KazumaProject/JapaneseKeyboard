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
            "konbanwa" to "こんばんわ",
            "anko" to "あんこ",
            "kanta" to "かんた",
            "chotto" to "ちょっと",
            "yappari" to "やっぱり",
            "gakkou" to "がっこう",
            "kanntann" to "かんたん",
            "hello" to "へっぉ",
            "xxa" to "っぁ",
            "yya" to "っや",
            "nyya" to "んっや",
            "kan." to "かん。",
            "kan," to "かん、",
            "kan!" to "かん!",
            "kan1" to "かん1",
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
            "ａｎｋｏ" to "あんこ",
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
            "anko" to "あんこ",
            "kanta" to "かんた",
            "konbanwa" to "こんばんわ",
            "kan." to "かん。",
            "kan," to "かん、",
            "hello" to "へっぉ",
            "xxa" to "っぁ",
            "yya" to "っや",
            "nyya" to "んっや",
            "chotto" to "ちょっと",
            "yappari" to "やっぱり",
            "d'yu" to "でゅ",
            "xtsu" to "っ",
            "nn" to "ん",
            "ｔａ" to "た",
            "ｔｔａ" to "った",
            "ａｎｋｏ" to "あんこ",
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

        // Pending "n" followed by punctuation/symbol commits "ん" without corrupting symbol
        assertEquals("ん…", converter.convertCustomLayoutAppend("n", "…"))
        assertEquals("かん。", converter.convertCustomLayoutAppend("かn", "."))
        assertEquals("かん、", converter.convertCustomLayoutAppend("かn", ","))
        assertEquals("あNこ", converter.convertCustomLayoutAppend("あN", "ko"))

        // Explicit custom rule starting with 'n' (e.g. "n'") retains priority over auto-n
        val nQuoteConverter = RomajiKanaConverter(defaultHalfWidthRules + ("n'" to ("ん" to 2)))
        assertEquals("んあ", nQuoteConverter.convertCustomLayout("n'a"))
        assertEquals("んあ", nQuoteConverter.convertCustomLayoutAppend(nQuoteConverter.convertCustomLayoutAppend("n", "'"), "a"))
    }

    @Test
    fun hiraganaToRomaji_prefersStandardKanaMappingAndHandlesAsciiSokuon() {
        for ((label, converter) in bothConverters) {
            fun rev(input: String): String =
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.buildRomajiCandidates(
                    readingLength = input.length,
                    romaji = converter.hiraganaToRomaji(input),
                )[1].string
            assertEquals("$label: karaoke", "karaoke", rev("からおけ"))
            assertEquals("$label: fuji", "fuji", rev("ふじ"))
            assertEquals("$label: jira", "jira", rev("じら"))
            assertEquals("$label: ascii sokuon half-width", "appxe", rev("あっpぇ"))
            assertEquals("$label: ascii sokuon full-width", "appxe", rev("あっｐぇ"))
        }
    }

    @Test
    fun convertCustomLayout_handlesMalformedConsumeSafely() {
        for (consume in listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE)) {
            val converter = RomajiKanaConverter(mapOf("a" to ("あ" to consume)))
            assertEquals("！あ", converter.convertCustomLayout("！a"))
        }
    }

    @Test
    fun shouldConvertCustomMultiCharInRomajiMode_allowsGodAzikAndRomajiRulesWhilePreservingLiteralSymbols() {
        // Multi-char symbol/spacing/punctuation/uppercase/digit/URL outputs must NOT be routed through romaji conversion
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
            "です",
            "ます",
            "こんにちは",
            "SHI",
            "Ka",
            "Ａっ",
            "a1",
            "a１",
            "a ",
            "a　",
            "- [x] ",
            "-a",
            "--help",
            ".git",
            "[a]",
            "/usr/bin",
            "@gmail.com",
            "www.example.com",
            "example.jp",
            "foo/bar",
            "foo-bar",
            "（＾o＾）",
            "（o）",
            "https://",
            "a+b",
            "<!-- -->",
        )
        for ((label, converter) in bothConverters) {
            for (output in literalOutputs) {
                assertFalse(
                    "$label: Expected literal for [$output]",
                    converter.shouldConvertCustomMultiChar(output, isShiftOrCapsActive = false),
                )
                assertFalse(
                    "$label: Expected literal with shift for [$output]",
                    converter.shouldConvertCustomMultiChar(output, isShiftOrCapsActive = true),
                )
            }
        }

        // Pure lowercase Latin, GodAZIK vowel+kana/prolonged-mark chords, and rule-symbol romaji convert only when unshifted
        val convertibleOutputs = listOf(
            "ka", "shi", "tsu", "ｋａ", "ｓｈｉ",
            // All 20 GodAZIK vowel flick multi-char keys
            "ai", "aっ", "aー", "aん",
            "ii", "iっ", "iー", "iん",
            "uu", "uっ", "uー", "uん",
            "ei", "eっ", "eー", "eん",
            "ou", "oっ", "oー", "oん",
            // Full-width lowercase + kana/prolonged mark and Japanese punctuation suffixes
            "ａっ", "ｕー", "ａん", "a、", "a。", "a！", "a？", "a…", "っa",
            // Default 312 romaji rules containing ASCII symbols and vowel+punctuation chords
            "t'i", "t'yu", "t'u", "d'i", "d'yu", "d'u",
            "z.", "z,", "z-", "z/", "z[", "z]",
            "a-", "a,", "a.", "t'iー",
        )
        for ((label, converter) in bothConverters) {
            for (romaji in convertibleOutputs) {
                assertTrue(
                    "$label: Expected romaji conversion for [$romaji]",
                    converter.shouldConvertCustomMultiChar(romaji, isShiftOrCapsActive = false),
                )
                assertFalse(
                    "$label: Expected shift to bypass romaji conversion for [$romaji]",
                    converter.shouldConvertCustomMultiChar(romaji, isShiftOrCapsActive = true),
                )
            }
        }

        // Leading ASCII symbol multi-char key converts only when continuing a valid pending prefix
        for ((label, converter) in bothConverters) {
            assertFalse("$label: bare 'yu must stay literal", converter.shouldConvertCustomMultiChar("'yu", false, ""))
            assertTrue("$label: d + 'yu continues d'yu", converter.shouldConvertCustomMultiChar("'yu", false, "d"))
            assertTrue("$label: あd + 'yuー continues d'yu", converter.shouldConvertCustomMultiChar("'yuー", false, "あd"))
            assertFalse("$label: bare .a must stay literal", converter.shouldConvertCustomMultiChar(".a", false, ""))
            assertTrue("$label: z + .a continues z.", converter.shouldConvertCustomMultiChar(".a", false, "z"))
        }
    }

    @Test
    fun godAzikVowelChords_convertCorrectlyStandaloneAndAfterConsonants() {
        val vowelRows = listOf(
            Triple("a", "あ", listOf("ai" to "あい", "aっ" to "あっ", "aー" to "あー", "aん" to "あん")),
            Triple("i", "い", listOf("ii" to "いい", "iっ" to "いっ", "iー" to "いー", "iん" to "いん")),
            Triple("u", "う", listOf("uu" to "うう", "uっ" to "うっ", "uー" to "うー", "uん" to "うん")),
            Triple("e", "え", listOf("ei" to "えい", "eっ" to "えっ", "eー" to "えー", "eん" to "えん")),
            Triple("o", "お", listOf("ou" to "おう", "oっ" to "おっ", "oー" to "おー", "oん" to "おん")),
        )
        val consonantSamples = listOf(
            Triple("k", "aー", "かー"),
            Triple("s", "uー", "すー"),
            Triple("p", "aー", "ぱー"),
            Triple("j", "aん", "じゃん"),
            Triple("sh", "iっ", "しっ"),
            Triple("ch", "oー", "ちょー"),
            Triple("ky", "uん", "きゅん"),
            Triple("ts", "uっ", "つっ"),
            Triple("xts", "uー", "っー"),
            Triple("n", "aっ", "なっ"),
            Triple("n", "oん", "のん"),
            Triple("k", "ei", "けい"),
            Triple("t", "ou", "とう"),
        )
        val customConverter = CustomRomajiScreenConverter(defaultHalfWidthRules, autoSokuon = true, autoN = true)

        for ((label, converter) in bothConverters) {
            for ((_, _, chords) in vowelRows) {
                for ((chord, expected) in chords) {
                    assertTrue("$label: shouldConvert($chord)", converter.shouldConvertCustomMultiChar(chord, false))
                    assertEquals("$label: standalone($chord)", expected, converter.convertCustomLayoutAppend("", chord))
                }
            }
            for ((prefix, chord, expected) in consonantSamples) {
                assertTrue("$label: shouldConvert($prefix+$chord)", converter.shouldConvertCustomMultiChar(chord, false, prefix))
                assertEquals("$label: $prefix+$chord", expected, converter.convertCustomLayoutAppend(prefix, chord))
            }
        }

        for ((_, _, chords) in vowelRows) {
            for ((chord, expected) in chords) {
                assertTrue("custom: shouldConvert($chord)", customConverter.shouldConvertCustomMultiChar(chord, false))
                assertEquals("custom: standalone($chord)", expected, customConverter.convertAppend("", chord))
            }
        }
        for ((prefix, chord, expected) in consonantSamples) {
            assertTrue("custom: shouldConvert($prefix+$chord)", customConverter.shouldConvertCustomMultiChar(chord, false, prefix))
            assertEquals("custom: $prefix+$chord", expected, customConverter.convertAppend(prefix, chord))
        }
    }

    @Test
    fun customSingleDigitOrCapitalRule_doesNotTurnMixedTextIntoARomajiKey() {
        val rules = defaultHalfWidthRules + mapOf("1" to ("いち" to 1), "A" to ("えー" to 1))
        val converter = CustomRomajiScreenConverter(rules)
        for (literal in listOf("a1", "1a", "Aa", "aA")) {
            assertFalse(literal, converter.shouldConvertCustomMultiChar(literal, false))
        }
    }

    @Test
    fun customRomajiScreenConverter_supportsAzikStyleSymbolRulesWhileGuardingMarkdownLiterals() {
        val azikRules = defaultHalfWidthRules + mapOf(
            ";" to ("っ" to 1),
            "k;" to ("きん" to 2),
            "--" to ("―" to 2),
        )
        val converter = CustomRomajiScreenConverter(azikRules, autoSokuon = true, autoN = true)

        assertTrue(converter.shouldConvertCustomMultiChar("a;", false))
        assertEquals("あっ", converter.convertAppend("", "a;"))

        assertTrue(converter.shouldConvertCustomMultiChar("k;", false))
        assertEquals("きん", converter.convertAppend("", "k;"))

        assertTrue(converter.shouldConvertCustomMultiChar(";a", false))
        assertEquals("っあ", converter.convertAppend("", ";a"))

        assertTrue(converter.shouldConvertCustomMultiChar("--", false))
        assertEquals("―", converter.convertAppend("", "--"))

        // Markdown / CLI / URL literals remain untouched even with custom rules active
        for (literal in listOf("- ", "ｰ ", "* ", "+ ", "[]", "...", "---", "-a", "--help", "@gmail.com", "https://")) {
            assertFalse("Expected literal [$literal]", converter.shouldConvertCustomMultiChar(literal, false))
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
                if (key.first() in "kstcpbdfghljmqrvwxyz") {
                    add(key.first() + key)
                    add("n$key")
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
