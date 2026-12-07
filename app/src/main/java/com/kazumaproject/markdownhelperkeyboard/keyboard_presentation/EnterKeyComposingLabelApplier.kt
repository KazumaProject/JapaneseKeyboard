package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.copyWithKeys

/**
 * Replaces the label of the Enter key's composing state (「確定」) with a user-defined label.
 * A blank label keeps the built-in layout unchanged.
 */
internal object EnterKeyComposingLabelApplier {
    const val ENTER_KEY_ID = "enter_key"

    /** Index of the composing (確定) state in the Sumire Enter key's dynamic states. */
    const val COMPOSING_STATE_INDEX = 5

    fun apply(layout: KeyboardLayout, label: String, currentStateIndex: Int?): KeyboardLayout {
        val customLabel = label.trim()
        if (customLabel.isEmpty()) return layout
        if (layout.keys.none { it.keyId == ENTER_KEY_ID && it.dynamicStates != null }) return layout
        return layout.copyWithKeys(layout.keys.map { it.withComposingLabel(customLabel, currentStateIndex) })
    }

    private fun KeyData.withComposingLabel(customLabel: String, currentStateIndex: Int?): KeyData {
        if (keyId != ENTER_KEY_ID) return this
        val states = dynamicStates ?: return this
        val composing = states.getOrNull(COMPOSING_STATE_INDEX) ?: return this
        val newStates = states.toMutableList().apply {
            this[COMPOSING_STATE_INDEX] = composing.copy(label = customLabel, drawableResId = null)
        }
        val showingComposing = currentStateIndex == COMPOSING_STATE_INDEX
        return copy(
            dynamicStates = newStates,
            label = if (showingComposing) customLabel else label,
            drawableResId = if (showingComposing) null else drawableResId,
        )
    }
}
