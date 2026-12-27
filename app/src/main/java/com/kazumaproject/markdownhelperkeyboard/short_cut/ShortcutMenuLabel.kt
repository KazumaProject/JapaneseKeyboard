package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.content.Context
import com.kazumaproject.markdownhelperkeyboard.R

internal fun ShortcutType.menuLabel(context: Context): String = context.getString(
    when (this) {
        ShortcutType.SETTINGS -> R.string.setting_fragment_title
        ShortcutType.EMOJI -> R.string.emoji
        ShortcutType.TEMPLATE -> R.string.user_template_title
        ShortcutType.FLOATING_LEARN_DICTIONARY -> R.string.floating_dictionary_learn
        ShortcutType.FLOATING_USER_DICTIONARY -> R.string.floating_dictionary_user
        ShortcutType.FLOATING_USER_TEMPLATE -> R.string.shortcut_menu_template_panel
        ShortcutType.FLOATING_CLIPBOARD -> R.string.shortcut_menu_clipboard_panel
        ShortcutType.TEXT_MACRO -> R.string.setting_category_text_macro_title
        ShortcutType.KEYBOARD_PICKER -> R.string.special_key_category_keyboard
        ShortcutType.KEYBOARD_LAYOUT_EDIT -> R.string.shortcut_menu_adjust_keyboard
        ShortcutType.KEYBOARD_FLOATING_TOGGLE -> R.string.shortcut_menu_float_keyboard
        ShortcutType.INPUT_BEHAVIOR_TOGGLE -> R.string.shortcut_menu_direct_input
        ShortcutType.LIVE_CONVERSION_TOGGLE -> R.string.settings_engine_live_title
        ShortcutType.LEARNING_PAUSE -> R.string.shortcut_menu_pause_learning
        ShortcutType.SELECT_ALL -> R.string.physical_keyboard_shortcut_action_select_all
        ShortcutType.COPY -> R.string.physical_keyboard_shortcut_action_copy
        ShortcutType.PASTE -> R.string.physical_keyboard_shortcut_action_paste
        ShortcutType.MUSHROOM -> R.string.shortcut_menu_mushroom
        ShortcutType.DATE_PICKER -> R.string.text_macro_variable_date_title
        ShortcutType.VOICE_INPUT -> R.string.setting_category_voice_input_title
        ShortcutType.GEMMA_IMAGE -> R.string.gemma_shortcut_image
        ShortcutType.GEMMA_AUDIO -> R.string.gemma_shortcut_audio
        ShortcutType.GEMMA_HANDWRITING -> R.string.shortcut_menu_ai_handwriting
        ShortcutType.FLOATING_CURSOR -> R.string.shortcut_menu_cursor_panel
        ShortcutType.CLIP_BOARD -> R.string.settings_gboard_cat_clipboard
    }
)
