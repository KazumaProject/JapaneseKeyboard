package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

import com.kazumaproject.core.domain.extensions.toRomajiQwertyOutputChar
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

class ComposingRomajiTrackerTest {

    private val defaultHalfWidthRules = RomajiMapRepository(mock()).getDefaultMapData()
    private val defaultZenkakuRules = defaultHalfWidthRules.mapKeys { (key, _) ->
        buildString(key.length) { for (ch in key) append(ch.toZenkaku()) }
    }
    private val defaultConverter = RomajiKanaConverter(defaultZenkakuRules)

    private fun typeCustom(tracker: ComposingRomajiTracker, word: String, initial: String = "", tail: String = ""): String {
        var input = initial
        for (ch in word) {
            val s = ch.toString()
            val next = defaultConverter.convertCustomLayoutAppend(input, s)
            tracker.recordTransition(input, next, s, tail)
            tracker.onEdit(input, next, tail)
            input = next
        }
        return input
    }

    private fun typeStdQwerty(tracker: ComposingRomajiTracker, word: String): String {
        var input = ""
        for (ch in word) {
            val wide = ch.toRomajiQwertyOutputChar(useHankakuNumber = false, useHankakuSymbol = false)
            val next = defaultConverter.convertQWERTYZenkaku(input + wide)
            tracker.recordTransition(input, next, ch.toString(), "")
            tracker.onEdit(input, next, "")
            input = next
        }
        return input
    }

    @Test
    fun tracksExactRawRomajiAcrossReportedWordsOnCustomAndStandardQwerty() {
        val words = listOf(
            "google" to ("ごおgぇ" to "ごおｇぇ"),
            "apple" to ("あっpぇ" to "あっｐぇ"),
            "hello" to ("へっぉ" to "へっぉ"),
            "line" to ("ぃね" to "ぃね"),
            "linux" to ("ぃぬx" to "ぃぬｘ"),
            "login" to ("ぉぎn" to "ぉぎｎ"),
            "slack" to ("sぁck" to "ｓぁｃｋ"),
            "claude" to ("cぁうで" to "ｃぁうで"),
            "english" to ("えんgぃsh" to "えんｇぃｓｈ"),
            "anko" to ("あんこ" to "あんこ"),
            "yappari" to ("やっぱり" to "やっぱり"),
            "kan." to ("かん。" to "かん。"),
        )
        for ((word, expectedSurfaces) in words) {
            val customTracker = ComposingRomajiTracker()
            val customSurface = typeCustom(customTracker, word)
            assertEquals("custom surface for $word", expectedSurfaces.first, customSurface)
            assertEquals("custom raw for $word", word, customTracker.rawRomajiFor(customSurface))

            val stdTracker = ComposingRomajiTracker()
            val stdSurface = typeStdQwerty(stdTracker, word)
            assertEquals("std surface for $word", expectedSurfaces.second, stdSurface)
            assertEquals("std raw for $word", word, stdTracker.rawRomajiFor(stdSurface))
        }
    }

    @Test
    fun preservesRawRomajiAcrossFlushBackspaceCursorMoveAndTailPromotion() {
        val tracker = ComposingRomajiTracker()
        val surface = typeCustom(tracker, "login")
        assertEquals("ぉぎn", surface)
        assertEquals("login", tracker.rawRomajiFor("ぉぎn"))

        // Space/Enter trailing n -> ん flush keeps raw "login"
        val flushed = defaultConverter.flushCustomLayout(surface)
        assertEquals("ぉぎん", flushed)
        tracker.recordFlush(surface, flushed, "")
        tracker.onEdit(surface, flushed, "")
        assertEquals("login", tracker.rawRomajiFor("ぉぎん"))

        // Cursor shrinkLeft moves 'ん' into tail; focused "ぉぎ" maps to "logi"
        tracker.onEdit("ぉぎん", "ぉぎ", "ん")
        assertEquals("logi", tracker.rawRomajiFor("ぉぎ"))

        // Extend back right restores full "login"
        tracker.onEdit("ぉぎ", "ぉぎん", "")
        assertEquals("login", tracker.rawRomajiFor("ぉぎん"))

        // Backspace trims "ん", retype "n" restores "login"
        tracker.onEdit("ぉぎん", "ぉぎ", "")
        assertEquals("logi", tracker.rawRomajiFor("ぉぎ"))
        val retyped = typeCustom(tracker, "n", initial = "ぉぎ")
        assertEquals("ぉぎn", retyped)
        assertEquals("login", tracker.rawRomajiFor("ぉぎn"))

        // Split and promoteTail keeps suffix spans
        tracker.onEdit("ぉぎn", "ぉ", "ぎn")
        assertEquals("lo", tracker.rawRomajiFor("ぉ"))
        tracker.onEdit("ぉ", "ぎn", "")
        assertEquals("gin", tracker.rawRomajiFor("ぎn"))
    }

    @Test
    fun backspaceOnGoogleAndAppleStaysSpanAlignedAndRestoresExactWord() {
        val tracker = ComposingRomajiTracker()
        assertEquals("ごおgぇ", typeCustom(tracker, "google"))
        tracker.onEdit("ごおgぇ", "ごおg", "")
        assertEquals("goog", tracker.rawRomajiFor("ごおg"))
        assertEquals("ごおgぇ", typeCustom(tracker, "le", initial = "ごおg"))
        assertEquals("google", tracker.rawRomajiFor("ごおgぇ"))

        tracker.clear()
        assertEquals("あっpぇ", typeCustom(tracker, "apple"))
        tracker.onEdit("あっpぇ", "あっp", "")
        assertEquals("app", tracker.rawRomajiFor("あっp"))
        tracker.onEdit("あっp", "あっ", "")
        assertEquals("ap", tracker.rawRomajiFor("あっ"))
        assertEquals("あっpぇ", typeCustom(tracker, "ple", initial = "あっ"))
        assertEquals("apple", tracker.rawRomajiFor("あっpぇ"))
    }

    @Test
    fun shiftedFirstLetterAndSnapshotRestoreWorkWithoutSharingMutableState() {
        val tracker = ComposingRomajiTracker()
        tracker.recordTransition("", "G", "G", "")
        tracker.onEdit("", "G", "")
        val surface = typeCustom(tracker, "oogle", initial = "G")
        assertEquals("Gおおgぇ", surface)
        assertEquals("Google", tracker.rawRomajiFor(surface))

        val snap = tracker.snapshot()
        assertFalse(snap.isNullOrEmpty())
        tracker.onEdit(surface, "", "")
        assertTrue(tracker.isEmpty())
        assertNull(tracker.rawRomajiFor(surface))

        tracker.restore(snap)
        assertEquals("Google", tracker.rawRomajiFor(surface))
    }

    @Test
    fun unexpectedEditClearsTrackerAndExcessivelyLongInputDoesNotGrowUnboundedly() {
        val tracker = ComposingRomajiTracker()
        val surface = typeCustom(tracker, "google")
        assertEquals("google", tracker.rawRomajiFor(surface))

        // Arbitrary unrelated rewrite (e.g. dakuten or voice replacement) invalidates tracker
        tracker.onEdit(surface, "こおgぇ", "")
        assertTrue(tracker.isEmpty())
        assertNull(tracker.rawRomajiFor("こおgぇ"))

        // Replacing full preedit with a coincidental trailing suffix (no tail) must clear, not promote
        assertEquals("ごおgぇ", typeCustom(tracker, "google"))
        tracker.onEdit("ごおgぇ", "ぇ", "")
        assertTrue(tracker.isEmpty())
        assertNull(tracker.rawRomajiFor("ぇ"))

        // Ultra-long composing input clears safely rather than growing without bound
        var current = ""
        repeat(600) {
            val next = defaultConverter.convertCustomLayoutAppend(current, "a")
            tracker.recordTransition(current, next, "a", "")
            current = next
        }
        assertTrue("Tracker must clear past max capacity", tracker.isEmpty())
    }
}
