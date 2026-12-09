package com.kazumaproject.markdownhelperkeyboard.converter.glide

import android.content.Context
import com.kazumaproject.qwerty_keyboard.glide.QwertyInputPointers
import com.kazumaproject.qwerty_keyboard.glide.QwertyKeyboardProximityInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class RomajiGlideNativeEngineOverrideTest {

    @Test
    fun englishGlideSkipsBundledAssetWhenEnglishDictionaryOverrideIsActive() {
        runBlocking {
            val context = mock<Context>()
            val engine = RomajiGlideNativeEngine(
                appContext = context,
                isBundledEnglishDictionaryActive = { false },
            )
            assertFalse(engine.ensureEnglishLoaded())
            val result = engine.getEnglishGlideCandidates(
                inputPointers = QwertyInputPointers(emptyList()),
                proximityInfo = QwertyKeyboardProximityInfo(
                    keys = emptyList(),
                    keyboardWidth = 1080,
                    keyboardHeight = 500,
                    averageKeyWidth = 100f,
                    averageKeyHeight = 100f,
                ),
                limit = 12,
            )
            assertTrue(result.isEmpty())
            verify(context, never()).assets
        }
    }
}
