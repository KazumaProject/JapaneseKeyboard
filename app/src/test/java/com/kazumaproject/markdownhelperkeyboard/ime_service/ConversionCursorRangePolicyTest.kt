package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionCursorRangePolicyTest {

    @Test
    fun shouldResizeRangeRespectsFeatureFlagAndDedicatedModes() {
        assertFalse(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = false,
                isHenkan = true,
                isBunsetsuSessionActive = false,
            ),
        )
        assertFalse(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = true,
                isHenkan = false,
                isBunsetsuSessionActive = false,
            ),
        )
        assertFalse(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = true,
                isHenkan = true,
                isBunsetsuSessionActive = true,
            ),
        )
        assertFalse(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = true,
                isHenkan = true,
                isBunsetsuSessionActive = false,
                fromPhysicalKeyboard = true,
                isPhysicalFloatingCandidateActive = true,
            ),
        )
        assertTrue(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = true,
                isHenkan = true,
                isBunsetsuSessionActive = false,
                fromPhysicalKeyboard = true,
                isPhysicalFloatingCandidateActive = false,
            ),
        )
        assertTrue(
            ConversionCursorRangePolicy.shouldResizeRangeOnCursorKey(
                cursorResizeRangeEnabled = true,
                isHenkan = true,
                isBunsetsuSessionActive = false,
            ),
        )
    }

    @Test
    fun resolveResizeStepShrinksAndExtendsOneCharAtATimeAndClampsAtBounds() {
        val s1 = ConversionCursorRangePolicy.resolveResizeStep(
            input = "きょうは",
            tail = "",
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
        )
        assertEquals(PreeditSnapshot("きょう", "は"), s1)

        val s2 = ConversionCursorRangePolicy.resolveResizeStep(
            input = s1!!.input,
            tail = s1.tail,
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
        )
        assertEquals(PreeditSnapshot("きょ", "うは"), s2)

        val s3 = ConversionCursorRangePolicy.resolveResizeStep(
            input = s2!!.input,
            tail = s2.tail,
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
        )
        assertEquals(PreeditSnapshot("き", "ょうは"), s3)

        // Clamped at minimum 1 character in conversion mode
        assertNull(
            ConversionCursorRangePolicy.resolveResizeStep(
                input = s3!!.input,
                tail = s3.tail,
                direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            ),
        )

        val e1 = ConversionCursorRangePolicy.resolveResizeStep(
            input = s3.input,
            tail = s3.tail,
            direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
        )
        assertEquals(PreeditSnapshot("きょ", "うは"), e1)

        val e2 = ConversionCursorRangePolicy.resolveResizeStep(
            input = "きょう",
            tail = "は",
            direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
        )
        assertEquals(PreeditSnapshot("きょうは", ""), e2)

        // Clamped when tail is empty
        assertNull(
            ConversionCursorRangePolicy.resolveResizeStep(
                input = "きょうは",
                tail = "",
                direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
            ),
        )
        assertNull(
            ConversionCursorRangePolicy.resolveResizeStep(
                input = "",
                tail = "は",
                direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            ),
        )
    }

    @Test
    fun resolveResizeStepStartsFromHighlightedPartialCandidateBoundary() {
        val shrunk = ConversionCursorRangePolicy.resolveResizeStep(
            input = "きょうは",
            tail = "",
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            highlightedPartialLength = 3,
        )
        assertEquals(PreeditSnapshot("きょ", "うは"), shrunk)

        val extended = ConversionCursorRangePolicy.resolveResizeStep(
            input = "きょうは",
            tail = "",
            direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
            highlightedPartialLength = 3,
        )
        assertEquals(PreeditSnapshot("きょうは", ""), extended)

        val withTail = ConversionCursorRangePolicy.resolveResizeStep(
            input = "きょうは",
            tail = "です",
            direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
            highlightedPartialLength = 2,
        )
        assertEquals(PreeditSnapshot("きょう", "はです"), withTail)
    }

    @Test
    fun resolveResizeStepPreservesUtf16SurrogatePairs() {
        val surrogate = "\uD842\uDF9F" // 𠮟 (U+20B9F)
        val shrunk = ConversionCursorRangePolicy.resolveResizeStep(
            input = "${surrogate}る",
            tail = "よ",
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
        )
        assertEquals(PreeditSnapshot(surrogate, "るよ"), shrunk)

        // Single surrogate pair counts as 1 character and clamps
        assertNull(
            ConversionCursorRangePolicy.resolveResizeStep(
                input = surrogate,
                tail = "るよ",
                direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            ),
        )

        val extended = ConversionCursorRangePolicy.resolveResizeStep(
            input = "あ",
            tail = "${surrogate}る",
            direction = ConversionCursorResizeDirection.EXTEND_RIGHT,
        )
        assertEquals(PreeditSnapshot("あ$surrogate", "る"), extended)

        // Mid-surrogate highlightedPartialLength is safely ignored
        val safePartial = ConversionCursorRangePolicy.resolveResizeStep(
            input = "${surrogate}る",
            tail = "",
            direction = ConversionCursorResizeDirection.SHRINK_LEFT,
            highlightedPartialLength = 1,
        )
        assertEquals(PreeditSnapshot(surrogate, "る"), safePartial)
    }

    @Test
    fun allImeServiceCursorHandlersWithHenkanBranchGuardConversionRangeResize() {
        val candidates = listOf(
            java.io.File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            java.io.File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        )
        val imeFile = candidates.first { it.exists() }
        val lines = imeFile.readLines()
        val triggers = listOf(
            "MoveCursorLeft ->",
            "MoveCursorRight ->",
            "SideKeyCursorLeft ->",
            "SideKeyCursorRight ->",
            "QWERTYKeyCursorLeft ->",
            "QWERTYKeyCursorRight ->",
            "CURSOR_LEFT ->",
            "CURSOR_RIGHT ->",
            "onCursorLeftStep()",
            "onCursorRightStep()",
        )
        val missing = mutableListOf<String>()
        for (i in lines.indices) {
            val line = lines[i]
            if (triggers.none { line.contains(it) }) continue
            val block = lines.subList(i, (i + 20).coerceAtMost(lines.size)).joinToString("\n")
            if (block.contains("isHenkan.get()") && !block.contains("shouldResizeConversionRangeOnCursorKey")) {
                missing += "Line ${i + 1}: ${line.trim()}"
            }
        }
        assertTrue(
            "Found cursor key handler(s) branching on isHenkan.get() without guarding shouldResizeConversionRangeOnCursorKey:\n" +
                missing.joinToString("\n"),
            missing.isEmpty(),
        )
    }
}
