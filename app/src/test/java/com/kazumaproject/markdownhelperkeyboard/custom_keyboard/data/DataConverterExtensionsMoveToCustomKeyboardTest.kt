package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data

import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.CircularFlickDirection
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.VoiceInputType
import org.junit.Assert.assertEquals
import org.junit.Test

class DataConverterExtensionsMoveToCustomKeyboardTest {

    @Test
    fun newSpecialActionsRoundTripThroughDbStrings() {
        val cases = listOf(
            KeyAction.ToggleDakutenOnly to "ToggleDakutenOnly",
            KeyAction.ToggleHandakutenOnly to "ToggleHandakutenOnly",
            KeyAction.ForceHalfWidthSpace to "ForceHalfWidthSpace",
            KeyAction.ForceFullWidthSpace to "ForceFullWidthSpace",
            KeyAction.DeleteAfterCursor to "DeleteAfterCursor",
            KeyAction.CommitAndInsertSpace to "CommitAndInsertSpace",
            KeyAction.MoveCursorUp to "MOVE_CURSOR_UP",
            KeyAction.MoveCursorDown to "MOVE_CURSOR_DOWN",
            KeyAction.Cut to "CUT",
            KeyAction.SelectAll to "SELECT_ALL",
            KeyAction.DoNothing to "DoNothing"
        )

        cases.forEach { (action, actionType) ->
            val dbStrings = FlickAction.Action(action).toDbStrings()

            assertEquals(actionType, dbStrings.first)
            assertEquals(null, dbStrings.second)

            val flickRestored = FlickMapping(
                ownerKeyId = 1L,
                stateIndex = 0,
                flickDirection = FlickDirection.TAP,
                actionType = dbStrings.first,
                actionValue = dbStrings.second
            ).toFlickAction()
            assertEquals(FlickAction.Action(action), flickRestored)

            val circularRestored = CircularFlickMapping(
                ownerKeyId = 1L,
                stateIndex = 0,
                circularDirection = CircularFlickDirection.SLOT_0,
                actionType = dbStrings.first,
                actionValue = dbStrings.second
            ).toFlickAction()
            assertEquals(FlickAction.Action(action), circularRestored)
        }
    }

    @Test
    fun moveToCustomKeyboardRoundTripsThroughDbStrings() {
        val stableId = "stable-target"
        val dbStrings = FlickAction.Action(KeyAction.MoveToCustomKeyboard(stableId)).toDbStrings()

        assertEquals("MoveToCustomKeyboard", dbStrings.first)
        assertEquals(stableId, dbStrings.second)

        val restored = FlickMapping(
            ownerKeyId = 1L,
            stateIndex = 0,
            flickDirection = FlickDirection.TAP,
            actionType = dbStrings.first,
            actionValue = dbStrings.second
        ).toFlickAction()

        assertEquals(FlickAction.Action(KeyAction.MoveToCustomKeyboard(stableId)), restored)

        val circularRestored = CircularFlickMapping(
            ownerKeyId = 1L,
            stateIndex = 0,
            circularDirection = CircularFlickDirection.SLOT_0,
            actionType = dbStrings.first,
            actionValue = dbStrings.second
        ).toFlickAction()

        assertEquals(FlickAction.Action(KeyAction.MoveToCustomKeyboard(stableId)), circularRestored)
    }

    @Test
    fun existingMoveCustomKeyboardTabStillRoundTripsThroughDbStrings() {
        val dbStrings = FlickAction.Action(KeyAction.MoveCustomKeyboardTab).toDbStrings()

        assertEquals("MoveCustomKeyboardTab", dbStrings.first)
        assertEquals(CircularFlickSlotActionMapper.SWITCH_MAP_LABEL, dbStrings.second)

        val restored = FlickMapping(
            ownerKeyId = 1L,
            stateIndex = 0,
            flickDirection = FlickDirection.TAP,
            actionType = dbStrings.first,
            actionValue = dbStrings.second
        ).toFlickAction()

        assertEquals(
            FlickAction.Action(
                KeyAction.MoveCustomKeyboardTab,
                label = CircularFlickSlotActionMapper.SWITCH_MAP_LABEL
            ),
            restored
        )
    }

    @Test
    fun voiceInputTypesRoundTripWithoutLeakingActionValueAsLabel() {
        val cases = listOf(
            VoiceInputType.AUTO to null,
            VoiceInputType.JAPANESE to "ja-JP",
            VoiceInputType.ENGLISH to "en-US"
        )
        cases.forEach { (type, expectedValue) ->
            val action = KeyAction.VoiceInput(type)
            val dbStrings = FlickAction.Action(action).toDbStrings()

            assertEquals("VoiceInput", dbStrings.first)
            assertEquals(expectedValue, dbStrings.second)

            val flickRestored = FlickMapping(
                ownerKeyId = 1L,
                stateIndex = 0,
                flickDirection = FlickDirection.TAP,
                actionType = dbStrings.first,
                actionValue = dbStrings.second
            ).toFlickAction()
            assertEquals(FlickAction.Action(action, label = null), flickRestored)

            val circularRestored = CircularFlickMapping(
                ownerKeyId = 1L,
                stateIndex = 0,
                circularDirection = CircularFlickDirection.SLOT_0,
                actionType = dbStrings.first,
                actionValue = dbStrings.second
            ).toFlickAction()
            assertEquals(FlickAction.Action(action, label = null), circularRestored)
        }
    }
}
