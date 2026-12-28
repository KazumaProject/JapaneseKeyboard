package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwertyDownFlickInputContractTest {

    @Test
    fun qwertyDownFlickUsesAppendOnlyFlickPath() {
        val callback = qwertyContractSource().standardQwertyListener()
            .qwertyBlock("override fun onFlickDownQWERTYKey(")

        assertTrue(callback.contains("handleFlick(character, inputString.value"))
        assertFalse(callback.contains("handleTap(character, inputString.value"))
    }
}
