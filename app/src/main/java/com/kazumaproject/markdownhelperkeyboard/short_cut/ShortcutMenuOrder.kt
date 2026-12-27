package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.content.Context

/** A draft confined to one open menu. Only the check button persists changes. */
internal class ShortcutMenuOrder(
    configured: List<ShortcutType>,
    hasGemma: Boolean,
    handwritingAvailable: Boolean,
    composing: Boolean,
    gridOrder: List<ShortcutType> = emptyList(),
) {
    // Keep a position for every tool, including pinned and temporarily unavailable ones.
    // This lets changes from Settings flow into the grid without duplicating pinned tools.
    private val originalGridOrder = (gridOrder + listOf(
        ShortcutType.CLIP_BOARD, ShortcutType.EMOJI, ShortcutType.VOICE_INPUT,
        ShortcutType.TEMPLATE, ShortcutType.TEXT_MACRO, ShortcutType.DATE_PICKER,
        ShortcutType.SELECT_ALL, ShortcutType.COPY, ShortcutType.PASTE,
        ShortcutType.LIVE_CONVERSION_TOGGLE, ShortcutType.INPUT_BEHAVIOR_TOGGLE, ShortcutType.LEARNING_PAUSE,
        ShortcutType.KEYBOARD_PICKER, ShortcutType.KEYBOARD_LAYOUT_EDIT, ShortcutType.KEYBOARD_FLOATING_TOGGLE,
        ShortcutType.FLOATING_USER_DICTIONARY, ShortcutType.FLOATING_LEARN_DICTIONARY, ShortcutType.FLOATING_USER_TEMPLATE,
        ShortcutType.FLOATING_CLIPBOARD, ShortcutType.FLOATING_CURSOR, ShortcutType.MUSHROOM,
        ShortcutType.SETTINGS,
    ) + ShortcutType.entries).distinct()
    private var gridOrder = originalGridOrder
    val tools = originalGridOrder.filter { type ->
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
    val grid: List<ShortcutType>
        get() = gridOrder.filter { it in tools && it !in shortcuts }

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
        shortcuts = shortcuts.reorderVisible(visible, type, index)
    }

    /** [index] is the final position in the unpinned grid. */
    fun placeInGrid(type: ShortcutType, index: Int): Boolean {
        if (type !in tools || (type in shortcuts && !remove(type))) return false
        gridOrder = gridOrder.reorderVisible(grid, type, index)
        return true
    }

    private fun List<ShortcutType>.reorderVisible(
        shown: List<ShortcutType>, type: ShortcutType, index: Int,
    ): List<ShortcutType> {
        val reordered = (shown - type).toMutableList()
        reordered.add(index.coerceIn(0, reordered.size), type)
        val remaining = reordered.iterator()
        return map { old -> if (old in shown) remaining.next() else old }
    }

    fun saveGridOrder(context: Context) {
        if (gridOrder == originalGridOrder) return
        preferences(context).edit().putString(GRID_ORDER, gridOrder.joinToString(",") { it.id }).apply()
    }

    companion object {
        private const val GRID_ORDER = "grid_order"

        private fun preferences(context: Context) =
            context.getSharedPreferences("shortcut_menu", Context.MODE_PRIVATE)

        fun loadGridOrder(context: Context): List<ShortcutType> =
            preferences(context).getString(GRID_ORDER, null).orEmpty().split(',')
                .mapNotNull(ShortcutType::fromId)
    }
}
