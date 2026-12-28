package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import org.junit.Assert.assertEquals
import org.junit.Test

class BunsetsuRubySplitterTest {

    @Test
    fun splitsMixedKanjiAndKanaRuns() {
        assertEquals(
            listOf(
                RubySegment("良", "よ"),
                RubySegment("い", ""),
                RubySegment("天気", "てんき"),
                RubySegment("を", ""),
            ),
            BunsetsuRubySplitter.split("良い天気を", "よいてんきを"),
        )
    }

    @Test
    fun attachesFullReadingToPureKanjiCompound() {
        assertEquals(
            listOf(RubySegment("吉田製作所", "よしだせいさくしょ")),
            BunsetsuRubySplitter.split("吉田製作所", "よしだせいさくしょ"),
        )
    }

    @Test
    fun stripsTrailingParticleFromRuby() {
        assertEquals(
            listOf(
                RubySegment("履物", "はきもの"),
                RubySegment("を", ""),
            ),
            BunsetsuRubySplitter.split("履物を", "はきものを"),
        )
    }

    @Test
    fun omitsRubyWhenSurfaceMatchesReadingOrIsAllKana() {
        assertEquals(
            listOf(RubySegment("iPhone", "")),
            BunsetsuRubySplitter.split("iPhone", "iPhone"),
        )
        assertEquals(
            listOf(RubySegment("コーヒー", "")),
            BunsetsuRubySplitter.split("コーヒー", "こーひー"),
        )
        assertEquals(
            listOf(RubySegment("ひらがな", "")),
            BunsetsuRubySplitter.split("ひらがな", "ひらがな"),
        )
    }

    @Test
    fun handlesRepeatedKanaSubstringsDeterministically() {
        assertEquals(
            listOf(
                RubySegment("か", ""),
                RubySegment("顔", "かお"),
                RubySegment("か", ""),
            ),
            BunsetsuRubySplitter.split("か顔か", "かかおか"),
        )
    }

    @Test
    fun handlesSurrogatePairsWithoutSplittingCodePoints() {
        // U+20B9F (𠮟) is a supplementary kanji encoded as a UTF-16 surrogate pair.
        assertEquals(
            listOf(
                RubySegment("\uD842\uDF9F", "しか"),
                RubySegment("る", ""),
            ),
            BunsetsuRubySplitter.split("\uD842\uDF9Fる", "しかる"),
        )
    }

    @Test
    fun fallsBackGracefullyForIrregularReadings() {
        assertEquals(
            listOf(
                RubySegment("お", ""),
                RubySegment("大人", "おとな"),
            ),
            BunsetsuRubySplitter.split("お大人", "おおとな"),
        )
        // Non-matching irregular reading keeps matching affixes empty and places remainder on middle.
        assertEquals(
            listOf(
                RubySegment("今日", "きょう"),
                RubySegment("は", ""),
            ),
            BunsetsuRubySplitter.split("今日は", "きょうは"),
        )
        assertEquals(
            listOf(
                RubySegment("食", "た"),
                RubySegment("べ", ""),
                RubySegment("物", "もの"),
            ),
            BunsetsuRubySplitter.split("食べ物", "たべもの"),
        )
        assertEquals(
            listOf(RubySegment("一人", "ひとり")),
            BunsetsuRubySplitter.split("一人", "ひとり"),
        )
        assertEquals(
            listOf(
                RubySegment("あ", ""),
                RubySegment("X", "い"),
                RubySegment("う", ""),
            ),
            BunsetsuRubySplitter.split("あXう", "あいう"),
        )
    }

    @Test
    fun handlesEmptyInputsAndLongAdversarialStringsQuickly() {
        assertEquals(emptyList<RubySegment>(), BunsetsuRubySplitter.split("", "よみ"))
        assertEquals(listOf(RubySegment("漢字", "")), BunsetsuRubySplitter.split("漢字", ""))

        val repeatedSurface = "漢あ".repeat(60) + "字"
        val repeatedReading = "ああ".repeat(60) + "X"
        val result = BunsetsuRubySplitter.split(repeatedSurface, repeatedReading)
        assertEquals(repeatedSurface, result.joinToString("") { it.base })
    }
}
