package com.kazumaproject.custom_keyboard.data

import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyIconResolverVoiceInputContentDescriptionTest {

    @Test
    fun contentDescriptionForVoiceKeysUsesLocalizedNamesInsteadOfRawToString() {
        val baseContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val jaConfig = Configuration(baseContext.resources.configuration).apply {
            setLocale(Locale.JAPANESE)
        }
        val jaContext = baseContext.createConfigurationContext(jaConfig)

        val autoKey = KeyData(
            label = "",
            row = 0,
            column = 0,
            isFlickable = false,
            isSpecialKey = true,
            action = KeyAction.VoiceInput(VoiceInputType.AUTO),
            drawableResId = com.kazumaproject.core.R.drawable.settings_voice_24px
        )
        val jaKey = autoKey.copy(
            label = "VoiceInput(type=JAPANESE)",
            action = KeyAction.VoiceInput(VoiceInputType.JAPANESE),
            keyType = KeyType.CROSS_FLICK,
            drawableResId = com.kazumaproject.core.R.drawable.settings_voice_ja_24px
        )
        val enKey = autoKey.copy(
            label = "VoiceInput:en-US",
            action = KeyAction.VoiceInput(VoiceInputType.ENGLISH),
            drawableResId = com.kazumaproject.core.R.drawable.settings_voice_en_24px
        )

        assertEquals(
            jaContext.getString(R.string.voice_input),
            KeyIconResolver.contentDescriptionForKey(autoKey, jaContext)
        )
        assertEquals(
            "音声入力（日本語）",
            KeyIconResolver.contentDescriptionForKey(jaKey, jaContext)
        )
        assertEquals(
            "音声入力（英語）",
            KeyIconResolver.contentDescriptionForKey(enKey, jaContext)
        )
    }
}
