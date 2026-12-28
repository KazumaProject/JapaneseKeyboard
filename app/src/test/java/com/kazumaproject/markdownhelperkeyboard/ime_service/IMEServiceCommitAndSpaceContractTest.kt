package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IMEServiceCommitAndSpaceContractTest {

    @Test
    fun commitAndInsertSpaceUsesRawComposingTextAndKeepsTheRightTail() {
        val function = imeServiceSource().functionBody(
            start = "private fun handleCommitAndInsertSpace()",
            end = "private fun setSpaceKeyActionEnglishAndNumberEmpty"
        )

        val directSpace = function.indexOf("dispatchDirectSpaceIfNeeded()")
        val reading = function.indexOf("val committedReading = inputString.value")
        val commit = function.indexOf("if (!commitRawTextAndInsertSpace(committedReading, stringInTail.get())) return")
        assertTrue(directSpace >= 0)
        assertTrue(reading > directSpace)
        assertTrue(commit > reading)
        assertTrue(function.indexOf("clearSuggestionStateAfterCommit()") > commit)
        assertTrue(function.indexOf("resetFlagsEnterKeyNotHenkan()") > commit)
    }

    @Test
    fun commitAndInsertSpaceIsTapOnly() {
        val source = imeServiceSource()
        val longPress = source.functionBody(
            start = "override fun onActionLongPress",
            end = "override fun onActionUpAfterLongPress"
        )
        val flickLongPress = source.functionBody(
            start = "override fun onFlickActionLongPress",
            end = "override fun onFlickActionUpAfterLongPress"
        )

        assertTrue(longPress.contains("KeyAction.CommitAndInsertSpace -> {}"))
        assertTrue(flickLongPress.contains("KeyAction.CommitAndInsertSpace -> {}"))
    }

    private fun imeServiceSource(): String =
        listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt")
        ).first { it.isFile }.readText()

    private fun String.functionBody(start: String, end: String): String {
        val startIndex = indexOf(start)
        require(startIndex >= 0) { "Missing start marker: $start" }
        val endIndex = indexOf(end, startIndex + start.length)
        require(endIndex >= 0) { "Missing end marker: $end" }
        return substring(startIndex, endIndex)
    }
}
