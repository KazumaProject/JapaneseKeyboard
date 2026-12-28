package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IMEServiceQwertyShiftContractTest {

    @Test
    fun softwareQwertyShiftDoesNotOverwritePhysicalShiftState() {
        val source = qwertyContractSource()
        val releaseHandler = source.standardQwertyListener().functionBody(
            start = "override fun onReleasedQWERTYKey(",
            end = "override fun onQWERTYShiftStateChanged("
        )

        assertTrue(releaseHandler.contains("handleQwertyKeyRelease(qwertyKey, tap, variations, GestureType.Tap)"))
        val shift = releaseHandler.functionBody("QWERTYKey.QWERTYKeyShift ->", "QWERTYKey.QWERTYKeyDelete ->")
        assertTrue(shift.contains("softwareQwertyShiftPressed = true"))
        assertFalse(shift.contains("hardKeyboardShiftPressd"))
        assertTrue(source.contains("get() = hardKeyboardShiftPressd || softwareQwertyShiftPressed"))
    }

    @Test
    fun capsLockOffClearsOnlySoftwareQwertyShiftState() {
        val callback = qwertyContractSource().standardQwertyListener().functionBody(
            start = "override fun onQWERTYShiftStateChanged(",
            end = "override fun onLongPressQWERTYKey("
        )

        assertTrue(callback.contains("softwareQwertyCapsLockOn = capsLockOn"))
        assertTrue(callback.contains("if (!capsLockOn && !shiftOn)"))
        assertTrue(callback.contains("softwareQwertyShiftPressed = false"))
        assertFalse(callback.contains("hardKeyboardShiftPressd = false"))
    }

    @Test
    fun compositionAndDeleteBoundariesPreserveCapsLockButClearOneShotLatch() {
        val source = qwertyContractSource()

        assertTrue(source.contains("private var softwareQwertyCapsLockOn = false"))
        assertTrue(source.contains("private fun resetSoftwareQwertyShiftAfterCompositionBoundary()"))
        assertTrue(source.contains("softwareQwertyShiftPressed = if (isDefaultRomajiHenkanMap)"))
        assertTrue(source.contains("resetSoftwareQwertyShiftAfterCompositionBoundary()"))

        val qwertyReleaseHandler = source.standardQwertyListener().functionBody(
            start = "override fun onReleasedQWERTYKey(",
            end = "override fun onQWERTYShiftStateChanged("
        )
        val deleteStart = qwertyReleaseHandler.indexOf("QWERTYKey.QWERTYKeyDelete ->")
        val deleteEnd = qwertyReleaseHandler.indexOf(
            "QWERTYKey.QWERTYKeySwitchDefaultLayout ->",
            deleteStart
        )
        require(deleteStart >= 0 && deleteEnd > deleteStart)
        val deleteHandler = qwertyReleaseHandler.substring(deleteStart, deleteEnd)
        assertTrue(deleteHandler.contains("resetSoftwareQwertyShiftAfterCompositionBoundary()"))
        assertFalse(deleteHandler.contains("softwareQwertyShiftPressed = false"))
    }

    @Test
    fun splitStateStoresCapsLockAlongsideSoftwareShiftState() {
        val source = qwertyContractSource()

        assertTrue(source.contains("var softwareQwertyCapsLock: Boolean = false"))
        assertTrue(source.contains("softwareQwertyCapsLock = softwareQwertyCapsLockOn"))
        assertTrue(source.contains("softwareQwertyCapsLockOn = state.softwareQwertyCapsLock"))
    }

    @Test
    fun physicalShiftStillSetsThePhysicalShiftState() {
        val handler = qwertyContractSource().functionBody(
            start = "private fun handleJapaneseShiftPressed(",
            end = "private fun handleJapaneseCtrlPressed("
        )

        assertTrue(handler.contains("hardKeyboardShiftPressd = true"))
        assertFalse(handler.contains("softwareQwertyShiftPressed"))
    }

    private fun String.functionBody(start: String, end: String): String {
        val startIndex = indexOf(start)
        require(startIndex >= 0) { "Missing start marker: $start" }
        val endIndex = indexOf(end, startIndex + start.length)
        require(endIndex >= 0) { "Missing end marker: $end" }
        return substring(startIndex, endIndex)
    }
}
