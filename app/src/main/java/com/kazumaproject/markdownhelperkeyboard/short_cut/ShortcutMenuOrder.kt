package com.kazumaproject.markdownhelperkeyboard.short_cut

/** A draft confined to one open menu. Only the check button persists changes. */
internal class ShortcutMenuOrder(
    configured: List<ShortcutType>,
    hasGemma: Boolean,
    handwritingAvailable: Boolean,
    composing: Boolean,
) {
    // Keep tools in predictable groups as the user reorders the strip. On a phone each
    // group of three occupies one row. New types remain discoverable at the end.
    val tools = (listOf(
        ShortcutType.CLIP_BOARD, ShortcutType.EMOJI, ShortcutType.VOICE_INPUT,
        ShortcutType.TEMPLATE, ShortcutType.TEXT_MACRO, ShortcutType.DATE_PICKER,
        ShortcutType.SELECT_ALL, ShortcutType.COPY, ShortcutType.PASTE,
        ShortcutType.LIVE_CONVERSION_TOGGLE, ShortcutType.INPUT_BEHAVIOR_TOGGLE, ShortcutType.LEARNING_PAUSE,
        ShortcutType.KEYBOARD_PICKER, ShortcutType.KEYBOARD_LAYOUT_EDIT, ShortcutType.KEYBOARD_FLOATING_TOGGLE,
        ShortcutType.FLOATING_USER_DICTIONARY, ShortcutType.FLOATING_LEARN_DICTIONARY, ShortcutType.FLOATING_USER_TEMPLATE,
        ShortcutType.FLOATING_CLIPBOARD, ShortcutType.FLOATING_CURSOR, ShortcutType.MUSHROOM,
        ShortcutType.SETTINGS,
    ) + ShortcutType.entries).distinct().filter { type ->
        when (type) {
            ShortcutType.GEMMA_HANDWRITING -> hasGemma && handwritingAvailable
            ShortcutType.GEMMA_AUDIO, ShortcutType.GEMMA_IMAGE -> hasGemma
            ShortcutType.SELECT_ALL, ShortcutType.INPUT_BEHAVIOR_TOGGLE,
            ShortcutType.TEMPLATE, ShortcutType.DATE_PICKER -> !composing
            else -> true
        }
    }
    var visible = configured.filter { it in tools }
        private set
    var shortcuts = configured
        private set(value) {
            field = value
            visible = value.filter { it in tools }
        }

    fun remove(type: ShortcutType): Boolean {
        if (type !in visible || visible.size <= 1) return false
        shortcuts = shortcuts - type
        return true
    }

    /** [index] is a visible slot. Keep unavailable shortcuts in the saved order. */
    fun place(type: ShortcutType, index: Int) {
        if (type !in tools) return
        if (type !in shortcuts) {
            val before = visible.getOrNull(index.coerceAtLeast(0))
            val position = before?.let(shortcuts::indexOf) ?: shortcuts.size
            shortcuts = shortcuts.toMutableList().apply { add(position, type) }
            return
        }
        val reordered = (visible - type).toMutableList()
        reordered.add(index.coerceIn(0, reordered.size), type)
        val remaining = reordered.iterator()
        shortcuts = shortcuts.map { old -> if (old in tools) remaining.next() else old }
    }
}
