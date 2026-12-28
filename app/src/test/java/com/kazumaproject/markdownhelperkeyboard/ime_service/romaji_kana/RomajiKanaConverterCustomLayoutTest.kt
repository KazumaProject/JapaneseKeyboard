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
    fun customUppercaseAndDigitRules_convertMappedMultiCharChordsWhileKeepingUnmappedLiterals() {
        val rules = defaultHalfWidthRules + mapOf("1" to ("いち" to 1), "A" to ("えー" to 1))
        val converter = CustomRomajiScreenConverter(rules)
        // Mapped custom rules combined with other mapped rules convert when unshifted,
        // and stay literal when Shift/CapsLock is active.
        for ((chord, expected) in listOf(
            "a1" to "あいち",
            "1a" to "いちあ",
            "Aa" to "えーあ",
            "aA" to "あえー",
            "Aっ" to "えーっ",
            "A-" to "えーー",
        )) {
            assertTrue("Expected romaji conversion for [$chord]", converter.shouldConvertCustomMultiChar(chord, false))
            assertFalse("Expected shift to bypass [$chord]", converter.shouldConvertCustomMultiChar(chord, true))
            assertEquals(chord, expected, converter.convertAppend("", chord))
        }
        // Unmapped capitals/digits/symbols/punctuation still stay literal.
        for (literal in listOf("a2", "2a", "Ba", "aB", "A2", "AB", "API", "SHI", "Ka", "Bっ", "A ", "-A", "A.com")) {
            assertFalse("Expected literal for [$literal]", converter.shouldConvertCustomMultiChar(literal, false))
        }
    }

    @Test
    fun customRomajiScreenConverter_supportsUppercaseMultiCharFlickChordsStandaloneAndAfterPendingConsonant() {
        val minimalRules = mapOf(
            "a" to ("あ" to 1),
            "A" to ("や" to 1),
            "x" to ("っ" to 1),
            "ca" to ("か" to 2),
            "cA" to ("きゃ" to 2),
        )
        val mergedWithDefaultRules = defaultHalfWidthRules + minimalRules

        for ((label, rules) in listOf("minimal" to minimalRules, "merged-default" to mergedWithDefaultRules)) {
            val converter = CustomRomajiScreenConverter(rules, autoSokuon = true, autoN = true)

            // Standalone "Ax" -> "やっ"
            assertTrue("$label: standalone Ax", converter.shouldConvertCustomMultiChar("Ax", false, ""))
            assertFalse("$label: shifted Ax", converter.shouldConvertCustomMultiChar("Ax", true, ""))
            assertEquals("$label: Ax", "やっ", converter.convertAppend("", "Ax"))

            // Pending "c" + "Ax" -> "きゃっ"
            assertTrue("$label: c + Ax", converter.shouldConvertCustomMultiChar("Ax", false, "c"))
            assertFalse("$label: shifted c + Ax", converter.shouldConvertCustomMultiChar("Ax", true, "c"))
            assertEquals("$label: c + Ax", "きゃっ", converter.convertAppend("c", "Ax"))

            // Preceding kana + pending "c" + "Ax" -> "あきゃっ"
            assertTrue("$label: あc + Ax", converter.shouldConvertCustomMultiChar("Ax", false, "あc"))
            assertEquals("$label: あc + Ax", "あきゃっ", converter.convertAppend("あc", "Ax"))

            // Lowercase multi-char "ax" still works standalone and after "c"
            assertTrue("$label: standalone ax", converter.shouldConvertCustomMultiChar("ax", false, ""))
            assertEquals("$label: ax", "あっ", converter.convertAppend("", "ax"))
            assertTrue("$label: c + ax", converter.shouldConvertCustomMultiChar("ax", false, "c"))
            assertEquals("$label: c + ax", "かっ", converter.convertAppend("c", "ax"))

            // Uppercase + kana chord "Aっ" works standalone and after "c"
            assertTrue("$label: standalone Aっ", converter.shouldConvertCustomMultiChar("Aっ", false, ""))
            assertEquals("$label: Aっ", "やっ", converter.convertAppend("", "Aっ"))
            assertTrue("$label: c + Aっ", converter.shouldConvertCustomMultiChar("Aっ", false, "c"))
            assertEquals("$label: c + Aっ", "きゃっ", converter.convertAppend("c", "Aっ"))

            // Double consonant before pending "c" + "Ax" -> "っきゃっ"
            assertEquals("$label: cc + Ax", "っきゃっ", converter.convertAppend(converter.convertAppend("c", "c"), "Ax"))

            // Unmapped uppercase snippets still stay literal
            for (literal in listOf("Bx", "cB", "AB", "API", "SHI", "- ", "@gmail.com", "https://")) {
                assertFalse("$label: Expected literal [$literal]", converter.shouldConvertCustomMultiChar(literal, false, ""))
            }
        }

        // Even when "A" has no standalone rule (only "cA" -> "きゃ" and "x" -> "っ"),
        // pending "c" + "Ax" converts to "きゃっ", while standalone "Ax" stays literal.
        val prefixOnlyConverter = CustomRomajiScreenConverter(
            rules = mapOf("cA" to ("きゃ" to 2), "x" to ("っ" to 1)),
            autoSokuon = true,
            autoN = true,
        )
        assertFalse("standalone Ax without standalone A rule stays literal", prefixOnlyConverter.shouldConvertCustomMultiChar("Ax", false, ""))
        assertTrue("c + Ax matches cA + x", prefixOnlyConverter.shouldConvertCustomMultiChar("Ax", false, "c"))
        assertEquals("きゃっ", prefixOnlyConverter.convertAppend("c", "Ax"))

        // All-uppercase multi-char chord ("AX" with "A"->"や", "X"->"っ", "cA"->"きゃ")
        val allUpperConverter = CustomRomajiScreenConverter(
            rules = mapOf("A" to ("や" to 1), "X" to ("っ" to 1), "cA" to ("きゃ" to 2)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(allUpperConverter.shouldConvertCustomMultiChar("AX", false, ""))
        assertEquals("やっ", allUpperConverter.convertAppend("", "AX"))
        assertTrue(allUpperConverter.shouldConvertCustomMultiChar("AX", false, "c"))
        assertEquals("きゃっ", allUpperConverter.convertAppend("c", "AX"))

        // Full-width custom uppercase rules ("Ａ"->"や", "ｘ"->"っ", "ｃＡ"->"きゃ")
        val fullWidthCustomConverter = CustomRomajiScreenConverter(
            rules = mapOf("Ａ" to ("や" to 1), "ｘ" to ("っ" to 1), "ｃＡ" to ("きゃ" to 2)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(fullWidthCustomConverter.shouldConvertCustomMultiChar("Ａｘ", false, ""))
        assertEquals("やっ", fullWidthCustomConverter.convertAppend("", "Ａｘ"))
        assertTrue(fullWidthCustomConverter.shouldConvertCustomMultiChar("Ａｘ", false, "ｃ"))
        assertEquals("きゃっ", fullWidthCustomConverter.convertAppend("ｃ", "Ａｘ"))

        // Pending prefix + uppercase chord + trailing kana or punctuation ("c" + "Aー", "c" + "A-")
        val prefixPlusPunctConverter = CustomRomajiScreenConverter(
            rules = mapOf("cA" to ("きゃ" to 2), "-" to ("ー" to 1)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(prefixPlusPunctConverter.shouldConvertCustomMultiChar("Aー", false, "c"))
        assertEquals("きゃー", prefixPlusPunctConverter.convertAppend("c", "Aー"))
        assertTrue(prefixPlusPunctConverter.shouldConvertCustomMultiChar("A-", false, "c"))
        assertEquals("きゃー", prefixPlusPunctConverter.convertAppend("c", "A-"))
        assertFalse(prefixPlusPunctConverter.shouldConvertCustomMultiChar("A-", false, ""))

        // Long pure-kana boilerplate stays literal without converting
        val longKana = "あいうえお".repeat(40)
        assertFalse(prefixPlusPunctConverter.shouldConvertCustomMultiChar(longKana, false, ""))

        // Leading ASCII symbol continuation with uppercase custom rules (z + .A, d + 'A)
        // while keeping standalone .A, unmapped z + .B, and custom shortcut + unmapped ;B literal.
        val symbolAndUpperConverter = CustomRomajiScreenConverter(
            rules = mapOf(
                "z." to ("…" to 2),
                "d'A" to ("ぢゃ" to 3),
                "A" to ("や" to 1),
                ";" to ("ん" to 1),
            ),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(symbolAndUpperConverter.shouldConvertCustomMultiChar(".A", false, "z"))
        assertEquals("…や", symbolAndUpperConverter.convertAppend("z", ".A"))
        assertTrue(symbolAndUpperConverter.shouldConvertCustomMultiChar("'A", false, "d"))
        assertEquals("ぢゃ", symbolAndUpperConverter.convertAppend("d", "'A"))
        assertTrue(symbolAndUpperConverter.shouldConvertCustomMultiChar(";A", false, ""))
        assertEquals("んや", symbolAndUpperConverter.convertAppend("", ";A"))
        assertFalse(symbolAndUpperConverter.shouldConvertCustomMultiChar(".A", false, ""))
        assertFalse(symbolAndUpperConverter.shouldConvertCustomMultiChar(".B", false, "z"))
        assertFalse(symbolAndUpperConverter.shouldConvertCustomMultiChar(";B", false, ""))

        // Chord detection follows the default converter's active sokuon set.
        val defaultConverter = RomajiKanaConverter(
            mapOf("kA" to ("きゃ" to 2), "aA" to ("あ" to 2), "xA" to ("ちゃ" to 2)),
        )
        assertTrue(defaultConverter.shouldConvertCustomMultiChar("kkA", false))
        assertEquals("っきゃ", defaultConverter.convertCustomLayout("kkA"))
        assertFalse(defaultConverter.shouldConvertCustomMultiChar("aaA", false))
        assertEquals(
            defaultConverter.convertCustomLayout("xxA") == "っちゃ",
            defaultConverter.shouldConvertCustomMultiChar("xxA", false),
        )
        val customScreenWithXAOn = CustomRomajiScreenConverter(
            rules = mapOf("xA" to ("ちゃ" to 2)),
            autoSokuon = true,
            autoN = false,
        )
        assertTrue(customScreenWithXAOn.shouldConvertCustomMultiChar("xxA", false, ""))
        assertEquals("っちゃ", customScreenWithXAOn.convertAppend("", "xxA"))
        val customScreenWithXAOff = CustomRomajiScreenConverter(
            rules = mapOf("xA" to ("ちゃ" to 2)),
            autoSokuon = false,
            autoN = false,
        )
        assertFalse(customScreenWithXAOff.shouldConvertCustomMultiChar("xxA", false, ""))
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

    @Test
    fun uppercaseAutoNCarryPrefixAndTrailingPunctuation_workConsistentlyAcrossBothConverters() {
        val customRules = defaultHalfWidthRules + mapOf(
            "A" to ("や" to 1),
            "x" to ("っ" to 1),
            "ca" to ("か" to 2),
            "cA" to ("きゃ" to 2),
        )
        val screenConverter = CustomRomajiScreenConverter(customRules, autoSokuon = true, autoN = true)

        // 1) autoN with mapped uppercase multi-char chords (standalone and after pending 'n')
        assertTrue(screenConverter.shouldConvertCustomMultiChar("nA", false, ""))
        assertEquals("んや", screenConverter.convertAppend("", "nA"))
        assertTrue(screenConverter.shouldConvertCustomMultiChar("nAx", false, ""))
        assertEquals("んやっ", screenConverter.convertAppend("", "nAx"))
        assertTrue(screenConverter.shouldConvertCustomMultiChar("Ax", false, "n"))
        assertEquals("んやっ", screenConverter.convertAppend("n", "Ax"))

        // Minimal map without any "n*" prefix rules still carries pending 'n' when autoN = true
        val minimalAutoN = CustomRomajiScreenConverter(
            rules = mapOf("A" to ("や" to 1), "x" to ("っ" to 1), "-" to ("ー" to 1)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(minimalAutoN.shouldConvertCustomMultiChar("Ax", false, "n"))
        assertEquals("んやっ", minimalAutoN.convertAppend("n", "Ax"))
        assertTrue(minimalAutoN.shouldConvertCustomMultiChar("Ax-", false, "n"))
        assertEquals("んやっー", minimalAutoN.convertAppend("n", "Ax-"))
        assertFalse(minimalAutoN.shouldConvertCustomMultiChar("Bx", false, "n"))

        // Explicit "nA" rule takes priority over autoN
        val nARuleConverter = CustomRomajiScreenConverter(
            rules = customRules + ("nA" to ("にゃ" to 2)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(nARuleConverter.shouldConvertCustomMultiChar("nAx", false, ""))
        assertEquals("にゃっ", nARuleConverter.convertAppend("", "nAx"))
        assertTrue(nARuleConverter.shouldConvertCustomMultiChar("Ax", false, "n"))
        assertEquals("にゃっ", nARuleConverter.convertAppend("n", "Ax"))

        // autoN = false keeps multi-char "nAx" literal and leaves pending 'n' untouched before "Ax"
        val autoNOff = CustomRomajiScreenConverter(customRules, autoSokuon = true, autoN = false)
        assertFalse(autoNOff.shouldConvertCustomMultiChar("nAx", false, ""))
        assertTrue(autoNOff.shouldConvertCustomMultiChar("Ax", false, "n"))
        assertEquals("nやっ", autoNOff.convertAppend("n", "Ax"))

        // Unmapped uppercase / digit / symbol after 'n' stays literal
        for (literal in listOf("nB", "nBx", "nAPI", "n1", "n!")) {
            assertFalse("Expected literal [$literal]", screenConverter.shouldConvertCustomMultiChar(literal, false, ""))
        }

        // 2) Trailing mapped punctuation after complete multi-char chords (standalone and after pending prefix)
        for ((prefix, chord, expected) in listOf(
            Triple("", "Ax-", "やっー"),
            Triple("c", "Ax-", "きゃっー"),
            Triple("", "Ax.", "やっ。"),
            Triple("", "Ax,", "やっ、"),
            Triple("c", "Ax.", "きゃっ。"),
            Triple("", "ax-", "あっー"),
            Triple("c", "ax-", "かっー"),
            Triple("", "あAx-", "あやっー"),
            Triple("", "aっ-", "あっー"),
            Triple("", "Aっ-", "やっー"),
        )) {
            assertTrue(
                "Expected trailing-punct chord [$prefix]+[$chord] to convert",
                screenConverter.shouldConvertCustomMultiChar(chord, false, prefix),
            )
            assertFalse(
                "Expected shift to bypass [$prefix]+[$chord]",
                screenConverter.shouldConvertCustomMultiChar(chord, true, prefix),
            )
            assertEquals("$prefix+$chord", expected, screenConverter.convertAppend(prefix, chord))
        }

        // Prefix-only "cA" + "x" + "-" converts only when completing pending "c" directly
        val prefixOnlyPunct = CustomRomajiScreenConverter(
            rules = mapOf("cA" to ("きゃ" to 2), "x" to ("っ" to 1), "-" to ("ー" to 1)),
            autoSokuon = true,
            autoN = true,
        )
        assertTrue(prefixOnlyPunct.shouldConvertCustomMultiChar("Ax-", false, "c"))
        assertEquals("きゃっー", prefixOnlyPunct.convertAppend("c", "Ax-"))
        assertFalse(prefixOnlyPunct.shouldConvertCustomMultiChar("Ax-", false, ""))
        assertFalse(prefixOnlyPunct.shouldConvertCustomMultiChar("あAx-", false, "c"))

        // Incomplete stems, English abbreviations, HTML/code hyphen prefixes, brackets, and repeated punctuation stay literal
        for (literal in listOf(
            "API-", "Bx-", "ok.", "an.", "in.", "on.", "k.", "etc.", "Mr.",
            "data-", "meta-", "aria-", "todo-", "sudo-", "api-", "uri-", "node-",
            "[a]", "a-.", "Ax--", "です-", "ます.",
        )) {
            assertFalse("Expected literal [$literal]", screenConverter.shouldConvertCustomMultiChar(literal, false, ""))
            assertFalse("Expected default literal [$literal]", defaultHalfWidthKeyedConverter.shouldConvertCustomMultiChar(literal, false, ""))
        }

        // 3) RomajiKanaConverter.shouldConvertCustomMultiChar stays aligned with convertCustomLayout Rule 1 (autoN)
        val layoutConverter = RomajiKanaConverter(
            customRules + mapOf("yA" to ("や" to 2), ";" to ("っ" to 1)),
        )
        for ((chord, expected) in listOf(
            "nAx" to "んやっ",
            "nyyA" to "んっや",
            "n;" to "んっ",
            "Ax-" to "やっー",
        )) {
            assertTrue("RomajiKanaConverter shouldConvert($chord)", layoutConverter.shouldConvertCustomMultiChar(chord, false, ""))
            assertEquals("RomajiKanaConverter convert($chord)", expected, layoutConverter.convertCustomLayout(chord))
        }
        assertTrue(layoutConverter.shouldConvertCustomMultiChar("Ax-", false, "c"))
        assertEquals("きゃっー", layoutConverter.convertCustomLayoutAppend("c", "Ax-"))
        for (literal in listOf("nB", "n!", "n1", "nAPI", "ok.", "an.", "API-")) {
            assertFalse("RomajiKanaConverter literal [$literal]", layoutConverter.shouldConvertCustomMultiChar(literal, false, ""))
        }

        // Minimal RomajiKanaConverter carry-prefix parity for sokuon + autoN
        val minimalLayoutConverter = RomajiKanaConverter(
            mapOf("A" to ("や" to 1), "kA" to ("きゃ" to 2), "x" to ("っ" to 1)),
        )
        assertTrue(minimalLayoutConverter.shouldConvertCustomMultiChar("Ax", false, "n"))
        assertEquals("んやっ", minimalLayoutConverter.convertCustomLayoutAppend("n", "Ax"))
        assertTrue(minimalLayoutConverter.shouldConvertCustomMultiChar("kAx", false, "k"))
        assertEquals("っきゃっ", minimalLayoutConverter.convertCustomLayoutAppend("k", "kAx"))
    }
}
