package com.kazumaproject.custom_keyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyActionMapperVoiceInputTest {

    @Test
    fun voiceInputTypesRoundTripWithLegacyCompatibleSerialization() {
        assertEquals("VoiceInput", KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.AUTO)))
        assertEquals("VoiceInput:ja-JP", KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.JAPANESE)))
        assertEquals("VoiceInput:en-US", KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.ENGLISH)))

        assertEquals(KeyAction.VoiceInput(VoiceInputType.AUTO), KeyActionMapper.toKeyAction("VoiceInput"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.JAPANESE), KeyActionMapper.toKeyAction("VoiceInput:ja-JP"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.ENGLISH), KeyActionMapper.toKeyAction("VoiceInput:en-US"))
    }

    @Test
    fun aliasesAndUnknownValuesNormalizeSafely() {
        assertEquals(KeyAction.VoiceInput(VoiceInputType.AUTO), KeyActionMapper.toKeyAction("VoiceInput:"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.AUTO), KeyActionMapper.toKeyAction("VoiceInput:unknown"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.JAPANESE), KeyActionMapper.toKeyAction("VoiceInput:ja"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.JAPANESE), KeyActionMapper.toKeyAction("VoiceInput:JAPANESE"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.ENGLISH), KeyActionMapper.toKeyAction("VoiceInput:en"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.ENGLISH), KeyActionMapper.toKeyAction("VoiceInput:en-CA"))
        assertEquals(KeyAction.VoiceInput(VoiceInputType.ENGLISH), KeyActionMapper.toKeyAction("VoiceInput:ENGLISH"))
    }

    @Test
    fun distinctIconsAreMappedAndAllowListed() {
        assertEquals(
            com.kazumaproject.core.R.drawable.settings_voice_24px,
            KeyActionMapper.iconResIdForAction(KeyAction.VoiceInput(VoiceInputType.AUTO))
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.settings_voice_ja_24px,
            KeyActionMapper.iconResIdForAction(KeyAction.VoiceInput(VoiceInputType.JAPANESE))
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.settings_voice_en_24px,
            KeyActionMapper.iconResIdForAction(KeyAction.VoiceInput(VoiceInputType.ENGLISH))
        )

        assertTrue(KeyIconBuiltInDrawable.isAllowed("settings_voice_24px"))
        assertTrue(KeyIconBuiltInDrawable.isAllowed("settings_voice_ja_24px"))
        assertTrue(KeyIconBuiltInDrawable.isAllowed("settings_voice_en_24px"))
    }
}
