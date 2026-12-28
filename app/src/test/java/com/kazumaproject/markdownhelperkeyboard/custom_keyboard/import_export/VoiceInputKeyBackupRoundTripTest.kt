package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export

import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.VoiceInputType
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FullKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyDefinition
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyWithFlicks
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.toDbStrings
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.toFlickAction
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceInputKeyBackupRoundTripTest {

    @Test
    fun exportImportPreservesVoiceInputTypesAcrossAllActionSlotsAndLegacyKeys() {
        val jaFlick = FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.JAPANESE)).toDbStrings()
        val enFlick = FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.ENGLISH)).toDbStrings()
        val autoFlick = FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.AUTO)).toDbStrings()

        val fullLayout = FullKeyboardLayout(
            layout = CustomKeyboardLayout(
                layoutId = 900,
                name = "Voice types",
                columnCount = 2,
                rowCount = 1,
                stableId = "backup-voice-types"
            ),
            keysWithFlicks = listOf(
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 901,
                        ownerLayoutId = 900,
                        label = "",
                        row = 0,
                        column = 0,
                        keyType = KeyType.CROSS_FLICK,
                        isSpecialKey = true,
                        keyIdentifier = "voice-multi",
                        action = KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.JAPANESE)),
                        doubleTapAction = KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.ENGLISH)),
                        longPressAction = KeyActionMapper.fromKeyAction(KeyAction.VoiceInput(VoiceInputType.ENGLISH))
                    ),
                    flicks = listOf(
                        FlickMapping(
                            ownerKeyId = 901,
                            flickDirection = FlickDirection.TAP,
                            actionType = jaFlick.first,
                            actionValue = jaFlick.second
                        ),
                        FlickMapping(
                            ownerKeyId = 901,
                            flickDirection = FlickDirection.UP,
                            actionType = enFlick.first,
                            actionValue = enFlick.second
                        ),
                        FlickMapping(
                            ownerKeyId = 901,
                            flickDirection = FlickDirection.DOWN,
                            actionType = autoFlick.first,
                            actionValue = autoFlick.second
                        )
                    ),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                ),
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 902,
                        ownerLayoutId = 900,
                        label = "",
                        row = 0,
                        column = 1,
                        keyType = KeyType.NORMAL,
                        isSpecialKey = true,
                        keyIdentifier = "voice-legacy",
                        action = "VoiceInput"
                    ),
                    flicks = emptyList(),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                )
            ),
            spacers = emptyList()
        )

        val exported = KeyboardLayoutJsonExporter.toJson(listOf(fullLayout))
        val imported = (KeyboardLayoutJsonImporter.parse(exported) as KeyboardLayoutImportResult.Success)
            .layouts.single()

        val multiKey = imported.keysWithFlicks.first { it.key.keyIdentifier == "voice-multi" }
        assertEquals(
            KeyAction.VoiceInput(VoiceInputType.JAPANESE),
            KeyActionMapper.toKeyAction(multiKey.key.action)
        )
        assertEquals(
            KeyAction.VoiceInput(VoiceInputType.ENGLISH),
            KeyActionMapper.toKeyAction(multiKey.key.doubleTapAction)
        )
        assertEquals(
            KeyAction.VoiceInput(VoiceInputType.ENGLISH),
            KeyActionMapper.toKeyAction(multiKey.key.longPressAction)
        )
        val flicksByDirection = multiKey.flicks.associate { it.flickDirection to it.toFlickAction() }
        assertEquals(
            FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.JAPANESE), label = null),
            flicksByDirection[FlickDirection.TAP]
        )
        assertEquals(
            FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.ENGLISH), label = null),
            flicksByDirection[FlickDirection.UP]
        )
        assertEquals(
            FlickAction.Action(KeyAction.VoiceInput(VoiceInputType.AUTO), label = null),
            flicksByDirection[FlickDirection.DOWN]
        )

        val legacyKey = imported.keysWithFlicks.first { it.key.keyIdentifier == "voice-legacy" }
        assertEquals("VoiceInput", legacyKey.key.action)
        assertEquals(
            KeyAction.VoiceInput(VoiceInputType.AUTO),
            KeyActionMapper.toKeyAction(legacyKey.key.action)
        )
    }
}
