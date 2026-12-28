package com.kazumaproject.custom_keyboard.data

import android.content.Context
import com.kazumaproject.custom_keyboard.R

data class DisplayAction(
    val action: KeyAction,
    val displayName: String,
    val iconResId: Int? = null // アイコンがない場合はnull
)

object KeyActionMapper {
    private const val MOVE_TO_CUSTOM_KEYBOARD_PREFIX = "MoveToCustomKeyboard:"
    private const val VOICE_INPUT_PREFIX = "VoiceInput:"
    private const val TEXT_PREFIX = "Text:"
    private const val INPUT_TEXT_PREFIX = "InputText:"

    fun displayNameForVoiceInputType(context: Context, type: VoiceInputType): String = when (type) {
        VoiceInputType.AUTO -> context.getString(R.string.voice_input_type_auto)
        VoiceInputType.JAPANESE -> context.getString(R.string.voice_input_type_japanese)
        VoiceInputType.ENGLISH -> context.getString(R.string.voice_input_type_english)
    }

    fun displayNameForAction(context: Context, action: KeyAction?): String? = when (action) {
        is KeyAction.VoiceInput -> when (action.type) {
            VoiceInputType.AUTO -> context.getString(R.string.voice_input)
            VoiceInputType.JAPANESE,
            VoiceInputType.ENGLISH -> context.getString(
                R.string.voice_input_with_type,
                displayNameForVoiceInputType(context, action.type)
            )
        }
        null -> null
        else -> getDisplayActions(context)
            .firstOrNull { it.action::class == action::class }
            ?.displayName
    }

    /**
     * Generates a list of DisplayAction objects using localized strings.
     * @param context The context needed to access string resources.
     * @return A list of DisplayAction objects.
     */
    fun getDisplayActions(context: Context): List<DisplayAction> {
        return listOf(
            DisplayAction(
                KeyAction.DoNothing,
                context.getString(R.string.action_do_nothing),
                iconResIdForAction(KeyAction.DoNothing)
            ),
            DisplayAction(
                KeyAction.Delete,
                context.getString(R.string.action_delete),
                com.kazumaproject.core.R.drawable.backspace_24px
            ),
            DisplayAction(
                KeyAction.DeleteUntilSymbol,
                context.getString(R.string.action_delete_until_symbol),
                com.kazumaproject.core.R.drawable.backspace_24px_until_symbol
            ),
            DisplayAction(
                KeyAction.DeleteAfterCursorUntilSymbol,
                context.getString(R.string.action_delete_after_cursor),
                com.kazumaproject.core.R.drawable.backspace_24px_after_cursor
            ),
            DisplayAction(
                KeyAction.DeleteAfterCursor,
                context.getString(R.string.action_delete_after_cursor_one),
                com.kazumaproject.core.R.drawable.backspace_24px_after_cursor
            ),
            DisplayAction(
                KeyAction.Space,
                context.getString(R.string.action_space),
                com.kazumaproject.core.R.drawable.baseline_space_bar_24
            ),
            DisplayAction(
                KeyAction.CommitAndInsertSpace,
                context.getString(R.string.action_commit_and_insert_space),
                com.kazumaproject.core.R.drawable.baseline_space_bar_24
            ),
            DisplayAction(
                KeyAction.ForceHalfWidthSpace,
                context.getString(R.string.action_force_half_width_space),
                com.kazumaproject.core.R.drawable.baseline_space_bar_24
            ),
            DisplayAction(
                KeyAction.ForceFullWidthSpace,
                context.getString(R.string.action_force_full_width_space),
                com.kazumaproject.core.R.drawable.baseline_space_bar_24
            ),
            DisplayAction(
                KeyAction.Convert,
                context.getString(R.string.action_convert),
                com.kazumaproject.core.R.drawable.henkan
            ),
            DisplayAction(
                KeyAction.Enter,
                context.getString(R.string.action_enter),
                com.kazumaproject.core.R.drawable.baseline_keyboard_return_24
            ),
            DisplayAction(KeyAction.ForceNewLine, context.getString(R.string.action_new_line)),
            DisplayAction(
                KeyAction.Cut,
                context.getString(R.string.action_cut),
                com.kazumaproject.core.R.drawable.content_cut_24dp
            ),
            DisplayAction(
                KeyAction.Paste,
                context.getString(R.string.action_paste),
                com.kazumaproject.core.R.drawable.content_paste_24px
            ),
            DisplayAction(
                KeyAction.Copy,
                context.getString(R.string.action_copy),
                com.kazumaproject.core.R.drawable.content_copy_24dp
            ),
            DisplayAction(
                KeyAction.SwitchToNextIme,
                context.getString(R.string.action_switch_to_next_ime),
                com.kazumaproject.core.R.drawable.language_24dp
            ),
            DisplayAction(
                KeyAction.ShowEmojiKeyboard,
                context.getString(R.string.action_show_emoji_keyboard),
                com.kazumaproject.core.R.drawable.baseline_emoji_emotions_24
            ),
            DisplayAction(
                KeyAction.ToggleDakuten,
                context.getString(R.string.action_toggle_dakuten),
                com.kazumaproject.core.R.drawable.custom_key_kana_case_24
            ),
            DisplayAction(
                KeyAction.ToggleDakutenOnly,
                context.getString(R.string.action_toggle_dakuten_only),
                com.kazumaproject.core.R.drawable.custom_key_kana_case_24
            ),
            DisplayAction(
                KeyAction.ToggleHandakutenOnly,
                context.getString(R.string.action_toggle_handakuten_only),
                com.kazumaproject.core.R.drawable.custom_key_kana_case_24
            ),
            DisplayAction(
                KeyAction.ToggleCase,
                context.getString(R.string.action_toggle_case),
                com.kazumaproject.core.R.drawable.custom_key_english_case_24
            ),
            DisplayAction(
                KeyAction.ShiftKey,
                context.getString(R.string.action_shift_key),
                com.kazumaproject.core.R.drawable.shift_24px
            ),
            DisplayAction(
                KeyAction.CapLockKey,
                context.getString(R.string.action_cap_lock_key),
                com.kazumaproject.core.R.drawable.caps_lock
            ),
            DisplayAction(
                KeyAction.SwitchDirectMode,
                context.getString(R.string.action_switch_direct_mode_key),
                com.kazumaproject.core.R.drawable.language_japanese_kana_left_24px
            ),
            DisplayAction(
                KeyAction.SwitchRomajiEnglish,
                context.getString(R.string.action_switch_romaji_english),
                com.kazumaproject.core.R.drawable.language_japanese_kana_24px
            ),
            DisplayAction(
                KeyAction.MoveCustomKeyboardTab,
                context.getString(R.string.action_move_custom_keyboard_tab),
                com.kazumaproject.core.R.drawable.keyboard_command_key_24px
            ),
            DisplayAction(
                KeyAction.MoveToCustomKeyboard(""),
                context.getString(R.string.action_move_to_custom_keyboard),
                com.kazumaproject.core.R.drawable.keyboard_24px
            ),
            DisplayAction(
                KeyAction.MoveCursorLeft,
                context.getString(R.string.action_move_cursor_left),
                com.kazumaproject.core.R.drawable.baseline_arrow_left_24
            ),
            DisplayAction(
                KeyAction.MoveCursorUp,
                context.getString(R.string.action_move_cursor_up),
                com.kazumaproject.core.R.drawable.outline_arrow_drop_up_24
            ),
            DisplayAction(
                KeyAction.MoveCursorDown,
                context.getString(R.string.action_move_cursor_down),
                com.kazumaproject.core.R.drawable.outline_arrow_drop_down_24
            ),
            DisplayAction(
                KeyAction.MoveCursorRight,
                context.getString(R.string.action_move_cursor_right),
                com.kazumaproject.core.R.drawable.baseline_arrow_right_24
            ),
            DisplayAction(KeyAction.Tab, context.getString(R.string.action_tab), com.kazumaproject.core.R.drawable.keyboard_tab_24px),
            DisplayAction(KeyAction.Escape, context.getString(R.string.action_escape)),
            DisplayAction(
                KeyAction.Home,
                context.getString(R.string.action_home),
                iconResIdForAction(KeyAction.Home)
            ),
            DisplayAction(KeyAction.End, context.getString(R.string.action_end)),
            DisplayAction(KeyAction.PageUp, context.getString(R.string.action_page_up)),
            DisplayAction(KeyAction.PageDown, context.getString(R.string.action_page_down)),
            DisplayAction(KeyAction.NextField, context.getString(R.string.action_next_field)),
            DisplayAction(KeyAction.PreviousField, context.getString(R.string.action_previous_field)),
            DisplayAction(KeyAction.SelectLeft, context.getString(R.string.action_select_left), com.kazumaproject.core.R.drawable.outline_arrow_left_alt_24),
            DisplayAction(KeyAction.SelectRight, context.getString(R.string.action_select_right), com.kazumaproject.core.R.drawable.outline_arrow_right_alt_24),
            DisplayAction(KeyAction.UndoLastDelete, context.getString(R.string.action_undo_last_delete), com.kazumaproject.core.R.drawable.undo_24px),
            DisplayAction(KeyAction.CtrlLock, context.getString(R.string.action_ctrl), com.kazumaproject.core.R.drawable.custom_key_ctrl),
            DisplayAction(KeyAction.AltLock, context.getString(R.string.action_alt), com.kazumaproject.core.R.drawable.custom_key_alt),
            DisplayAction(
                KeyAction.SelectAll,
                context.getString(R.string.action_select_all),
                com.kazumaproject.core.R.drawable.text_select_start_24dp
            ),
            DisplayAction(
                KeyAction.SwitchToKanaLayout,
                context.getString(R.string.action_switch_to_hiragana_mode),
                iconResIdForAction(KeyAction.SwitchToKanaLayout)
            ),
            DisplayAction(
                KeyAction.SwitchToEnglishLayout,
                context.getString(R.string.switch_qwerty),
                com.kazumaproject.core.R.drawable.input_mode_english_custom
            ),
            DisplayAction(
                KeyAction.SwitchToNumberLayout,
                context.getString(R.string.switch_number),
                com.kazumaproject.core.R.drawable.input_mode_number_select_custom
            ),
            DisplayAction(
                KeyAction.ToggleKatakana,
                "カタカナ",
                com.kazumaproject.core.R.drawable.katakana
            ),
            DisplayAction(
                KeyAction.VoiceInput(),
                context.getString(R.string.voice_input),
                com.kazumaproject.core.R.drawable.settings_voice_24px
            )
        )
    }

    fun iconResIdForAction(action: KeyAction?): Int? {
        return when (action) {
            KeyAction.DoNothing -> null
            KeyAction.Delete -> com.kazumaproject.core.R.drawable.backspace_24px
            KeyAction.DeleteUntilSymbol -> com.kazumaproject.core.R.drawable.backspace_24px_until_symbol
            KeyAction.DeleteAfterCursorUntilSymbol -> com.kazumaproject.core.R.drawable.backspace_24px_after_cursor
            KeyAction.DeleteAfterCursor -> com.kazumaproject.core.R.drawable.backspace_24px_after_cursor
            KeyAction.Space,
            KeyAction.CommitAndInsertSpace,
            KeyAction.ForceHalfWidthSpace,
            KeyAction.ForceFullWidthSpace -> com.kazumaproject.core.R.drawable.baseline_space_bar_24
            KeyAction.Convert -> com.kazumaproject.core.R.drawable.henkan
            KeyAction.Enter -> com.kazumaproject.core.R.drawable.baseline_keyboard_return_24
            KeyAction.Cut -> com.kazumaproject.core.R.drawable.content_cut_24dp
            KeyAction.Paste -> com.kazumaproject.core.R.drawable.content_paste_24px
            KeyAction.Copy -> com.kazumaproject.core.R.drawable.content_copy_24dp
            KeyAction.SwitchToNextIme -> com.kazumaproject.core.R.drawable.language_24dp
            KeyAction.ShowEmojiKeyboard -> com.kazumaproject.core.R.drawable.baseline_emoji_emotions_24
            KeyAction.ToggleDakuten,
            KeyAction.ToggleDakutenOnly,
            KeyAction.ToggleHandakutenOnly -> com.kazumaproject.core.R.drawable.custom_key_kana_case_24
            KeyAction.ToggleCase -> com.kazumaproject.core.R.drawable.custom_key_english_case_24
            KeyAction.ShiftKey -> com.kazumaproject.core.R.drawable.shift_24px
            KeyAction.CapLockKey -> com.kazumaproject.core.R.drawable.caps_lock
            KeyAction.SwitchDirectMode -> com.kazumaproject.core.R.drawable.language_japanese_kana_left_24px
            KeyAction.SwitchRomajiEnglish -> com.kazumaproject.core.R.drawable.language_japanese_kana_24px
            KeyAction.MoveCustomKeyboardTab -> com.kazumaproject.core.R.drawable.keyboard_command_key_24px
            is KeyAction.MoveToCustomKeyboard -> com.kazumaproject.core.R.drawable.keyboard_24px
            KeyAction.MoveCursorLeft -> com.kazumaproject.core.R.drawable.baseline_arrow_left_24
            KeyAction.MoveCursorUp -> com.kazumaproject.core.R.drawable.outline_arrow_drop_up_24
            KeyAction.MoveCursorDown -> com.kazumaproject.core.R.drawable.outline_arrow_drop_down_24
            KeyAction.MoveCursorRight -> com.kazumaproject.core.R.drawable.baseline_arrow_right_24
            KeyAction.Tab -> com.kazumaproject.core.R.drawable.keyboard_tab_24px
            KeyAction.Home -> com.kazumaproject.core.R.drawable.keyboard_home_24px
            KeyAction.SelectLeft -> com.kazumaproject.core.R.drawable.outline_arrow_left_alt_24
            KeyAction.SelectRight -> com.kazumaproject.core.R.drawable.outline_arrow_right_alt_24
            KeyAction.UndoLastDelete -> com.kazumaproject.core.R.drawable.undo_24px
            KeyAction.CtrlLock -> com.kazumaproject.core.R.drawable.custom_key_ctrl
            KeyAction.AltLock -> com.kazumaproject.core.R.drawable.custom_key_alt
            KeyAction.SelectAll -> com.kazumaproject.core.R.drawable.text_select_start_24dp
            KeyAction.SwitchToKanaLayout -> com.kazumaproject.core.R.drawable.input_mode_japanese_select_custom
            KeyAction.SwitchToEnglishLayout -> com.kazumaproject.core.R.drawable.input_mode_english_custom
            KeyAction.SwitchToNumberLayout -> com.kazumaproject.core.R.drawable.input_mode_number_select_custom
            KeyAction.ToggleKatakana -> com.kazumaproject.core.R.drawable.katakana
            is KeyAction.VoiceInput -> when (action.type) {
                VoiceInputType.AUTO -> com.kazumaproject.core.R.drawable.settings_voice_24px
                VoiceInputType.JAPANESE -> com.kazumaproject.core.R.drawable.settings_voice_ja_24px
                VoiceInputType.ENGLISH -> com.kazumaproject.core.R.drawable.settings_voice_en_24px
            }
            else -> null
        }
    }

    // KeyActionオブジェクトをDB保存用の文字列に変換
    fun fromKeyAction(keyAction: KeyAction?): String? {
        return when (keyAction) {
            is KeyAction.DoNothing -> "DoNothing"
            is KeyAction.Delete -> "Delete"
            is KeyAction.Backspace -> "Backspace"
            is KeyAction.Space -> "Space"
            is KeyAction.CommitAndInsertSpace -> "CommitAndInsertSpace"
            is KeyAction.NewLine -> "NewLine"
            is KeyAction.ForceNewLine -> "ForceNewLine"
            is KeyAction.Enter -> "Enter"
            is KeyAction.Convert -> "Convert"
            is KeyAction.Confirm -> "Confirm"
            is KeyAction.MoveCursorLeft -> "MoveCursorLeft"
            is KeyAction.MoveCursorUp -> "MoveCursorUp"
            is KeyAction.MoveCursorDown -> "MoveCursorDown"
            is KeyAction.MoveCursorRight -> "MoveCursorRight"
            is KeyAction.SelectLeft -> "SelectLeft"
            is KeyAction.SelectRight -> "SelectRight"
            is KeyAction.Tab -> "Tab"
            is KeyAction.Escape -> "Escape"
            is KeyAction.Home -> "Home"
            is KeyAction.End -> "End"
            is KeyAction.PageUp -> "PageUp"
            is KeyAction.PageDown -> "PageDown"
            is KeyAction.NextField -> "NextField"
            is KeyAction.PreviousField -> "PreviousField"
            is KeyAction.UndoLastDelete -> "UndoLastDelete"
            is KeyAction.CtrlLock -> "CtrlLock"
            is KeyAction.AltLock -> "AltLock"
            is KeyAction.SelectAll -> "SelectAll"
            is KeyAction.Cut -> "Cut"
            is KeyAction.Paste -> "Paste"
            is KeyAction.Copy -> "Copy"
            is KeyAction.ChangeInputMode -> "ChangeInputMode"
            is KeyAction.ShowEmojiKeyboard -> "^_^"
            is KeyAction.SwitchToNextIme -> "SwitchToNextIme"
            is KeyAction.ToggleDakuten -> "小゛゜"
            is KeyAction.ToggleDakutenOnly -> "ToggleDakutenOnly"
            is KeyAction.ToggleHandakutenOnly -> "ToggleHandakutenOnly"
            is KeyAction.ToggleCase -> "a/A"
            is KeyAction.SwitchToKanaLayout -> "SwitchToKana"
            is KeyAction.SwitchToEnglishLayout -> "SwitchToEnglish"
            is KeyAction.SwitchToNumberLayout -> "SwitchToNumber"
            is KeyAction.ShiftKey -> "ShiftKeyPressed"
            is KeyAction.CapLockKey -> "CapLockKey"
            is KeyAction.Text -> "$TEXT_PREFIX${keyAction.text}"
            is KeyAction.InputText -> "$INPUT_TEXT_PREFIX${keyAction.text}"
            is KeyAction.SwitchRomajiEnglish -> "SwitchRomajiEnglish"
            is KeyAction.MoveCustomKeyboardTab -> "MoveCustomKeyboardTab"
            is KeyAction.MoveToCustomKeyboard -> keyAction.stableId
                .takeIf { it.isNotBlank() }
                ?.let { "$MOVE_TO_CUSTOM_KEYBOARD_PREFIX$it" }

            is KeyAction.DeleteUntilSymbol -> "DeleteUntilSymbol"
            is KeyAction.DeleteAfterCursorUntilSymbol -> "DeleteAfterCursorUntilSymbol"
            is KeyAction.DeleteAfterCursor -> "DeleteAfterCursor"
            is KeyAction.ToggleKatakana -> "SwitchKatakana"
            is KeyAction.VoiceInput -> keyAction.type.serializedValue
                ?.let { "$VOICE_INPUT_PREFIX$it" }
                ?: "VoiceInput"
            is KeyAction.SwitchDirectMode -> "SwitchDirectMode"
            is KeyAction.ForceHalfWidthSpace -> "ForceHalfWidthSpace"
            is KeyAction.ForceFullWidthSpace -> "ForceFullWidthSpace"
            else -> null
        }
    }

    // DBから読み込んだ文字列をKeyActionオブジェクトに変換
    fun toKeyAction(actionString: String?): KeyAction? {
        if (actionString?.startsWith(MOVE_TO_CUSTOM_KEYBOARD_PREFIX) == true) {
            val stableId = actionString.removePrefix(MOVE_TO_CUSTOM_KEYBOARD_PREFIX)
            return stableId.takeIf { it.isNotBlank() }?.let { KeyAction.MoveToCustomKeyboard(it) }
        }
        if (actionString?.startsWith(VOICE_INPUT_PREFIX) == true) {
            val rawType = actionString.removePrefix(VOICE_INPUT_PREFIX)
            return KeyAction.VoiceInput(VoiceInputType.fromSerializedValue(rawType))
        }
        if (actionString?.startsWith(TEXT_PREFIX) == true) {
            return KeyAction.Text(actionString.removePrefix(TEXT_PREFIX))
        }
        if (actionString?.startsWith(INPUT_TEXT_PREFIX) == true) {
            return KeyAction.InputText(actionString.removePrefix(INPUT_TEXT_PREFIX))
        }
        return when (actionString) {
            "DoNothing" -> KeyAction.DoNothing
            "Delete" -> KeyAction.Delete
            "Backspace" -> KeyAction.Backspace
            "Space" -> KeyAction.Space
            "CommitAndInsertSpace" -> KeyAction.CommitAndInsertSpace
            "NewLine" -> KeyAction.NewLine
            "Enter" -> KeyAction.Enter
            "Convert" -> KeyAction.Convert
            "Confirm" -> KeyAction.Confirm
            "MoveCursorLeft" -> KeyAction.MoveCursorLeft
            "MoveCursorUp" -> KeyAction.MoveCursorUp
            "MoveCursorDown" -> KeyAction.MoveCursorDown
            "MoveCursorRight" -> KeyAction.MoveCursorRight
            "SelectLeft" -> KeyAction.SelectLeft
            "SelectRight" -> KeyAction.SelectRight
            "Tab" -> KeyAction.Tab
            "Escape" -> KeyAction.Escape
            "Home" -> KeyAction.Home
            "End" -> KeyAction.End
            "PageUp" -> KeyAction.PageUp
            "PageDown" -> KeyAction.PageDown
            "NextField" -> KeyAction.NextField
            "PreviousField" -> KeyAction.PreviousField
            "UndoLastDelete" -> KeyAction.UndoLastDelete
            "CtrlLock" -> KeyAction.CtrlLock
            "AltLock" -> KeyAction.AltLock
            "SelectAll" -> KeyAction.SelectAll
            "Cut" -> KeyAction.Cut
            "Paste" -> KeyAction.Paste
            "Copy" -> KeyAction.Copy
            "ChangeInputMode" -> KeyAction.ChangeInputMode
            "^_^" -> KeyAction.ShowEmojiKeyboard
            "SwitchToNextIme" -> KeyAction.SwitchToNextIme
            "小゛゜" -> KeyAction.ToggleDakuten
            "ToggleDakutenOnly" -> KeyAction.ToggleDakutenOnly
            "ToggleHandakutenOnly" -> KeyAction.ToggleHandakutenOnly
            "a/A" -> KeyAction.ToggleCase
            "SwitchToKana" -> KeyAction.SwitchToKanaLayout
            "SwitchToEnglish" -> KeyAction.SwitchToEnglishLayout
            "SwitchToNumber" -> KeyAction.SwitchToNumberLayout
            "ShiftKeyPressed" -> KeyAction.ShiftKey
            "CapLockKey" -> KeyAction.CapLockKey
            "MoveCustomKeyboardTab" -> KeyAction.MoveCustomKeyboardTab
            "DeleteUntilSymbol" -> KeyAction.DeleteUntilSymbol
            "DeleteAfterCursorUntilSymbol" -> KeyAction.DeleteAfterCursorUntilSymbol
            "DeleteAfterCursor" -> KeyAction.DeleteAfterCursor
            "SwitchKatakana" -> KeyAction.ToggleKatakana
            "SwitchRomajiEnglish" -> KeyAction.SwitchRomajiEnglish
            "VoiceInput" -> KeyAction.VoiceInput()
            "ForceNewLine" -> KeyAction.ForceNewLine
            "SwitchDirectMode" -> KeyAction.SwitchDirectMode
            "ForceHalfWidthSpace" -> KeyAction.ForceHalfWidthSpace
            "ForceFullWidthSpace" -> KeyAction.ForceFullWidthSpace
            else -> null
        }
    }

}
