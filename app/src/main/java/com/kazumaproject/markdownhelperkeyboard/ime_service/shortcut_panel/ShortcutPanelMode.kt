package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

enum class ShortcutPanelMode {
    TEMPLATE,
    TEXT_MACRO,
    DATE_PICKER,
}

data class ShortcutPanelState(
    val mode: ShortcutPanelMode? = null,
)
