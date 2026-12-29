package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwertyDownFlickInputContractTest {

    @Test
    fun qwertyDownFlickUsesAppendOnlyFlickPath() {
        val callback = qwertyContractSource().standardQwertyListener()
            .qwertyBlock("override fun onFlickDownQWERTYKey(")

        assertTrue(callback.contains("val currentInput = inputString.value"))
        assertTrue(callback.contains("prepareEnglishQwertyAutoSpaceBeforeCharInput(character, currentInput)"))
        assertTrue(callback.contains("handleFlick(character, nextInputForFlick,"))
        assertFalse(callback.contains("handleTap("))
    }
}
