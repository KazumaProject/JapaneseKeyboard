package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.view.View
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.SpecialKeyColorStyle
import com.kazumaproject.markdownhelperkeyboard.ime_service.editor.EditorEnterAction
import com.kazumaproject.markdownhelperkeyboard.ime_service.editor.EditorEnterPolicy
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.SumireLayoutPresentation
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.ModeKeySizing
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.SumireSpecialKeyRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Profile IDs identify editable slots. A drag or swap changes even baseX/baseY, so
// always look up the slot in the original grid, never in the edited coordinates.
private val slots = AdaptivePresets.createTenkeyBase().sortedWith(compareBy({ it.baseY }, { it.baseX }))
private const val COLUMNS = 5
private const val ROWS = 4
private val columnStep = slots[1].baseX - slots[0].baseX
private val rowStep = slots[COLUMNS].baseY - slots[0].baseY

private fun KeyData.fitRole() = when (action) {
    KeyAction.Enter, KeyAction.NewLine, KeyAction.Confirm, KeyAction.ForceNewLine -> AdaptiveKeyRole.ACTION
    else -> if (isSpecialKey && specialKeyColorStyle == SpecialKeyColorStyle.SPECIAL) {
        AdaptiveKeyRole.SPECIAL
    } else AdaptiveKeyRole.CHAR
}

/** Keep the exact child order built by FlickKeyboardView from Sumire's final placements. */
internal fun fitSumireKeys(layout: KeyboardLayout, profile: AdaptiveProfile): List<AdaptiveKeySpec> {
    val anchors = profile.keys.associateBy { it.id }
    val columns = COLUMNS.toFloat() / layout.columnUnitCount
    val rows = ROWS.toFloat() / layout.rowUnitCount
    return layout.items.map { item ->
        val key = (item as KeyItem).keyData
        val placement = item.placement
        val cx = (placement.columnUnits + placement.columnSpanUnits / 2f) * columns - 0.5f
        val cy = (placement.rowUnits + placement.rowSpanUnits / 2f) * rows - 0.5f
        // A two-row key uses the lower anchor, shifted up by half a row. The other
        // slot remains available to layouts with separate keys in these two cells.
        val column = cx.roundToInt().coerceIn(0, COLUMNS - 1)
        val row = cy.roundToInt().coerceIn(0, ROWS - 1)
        val slot = slots[row * COLUMNS + column]
        val anchor = anchors[slot.id] ?: slot
        val dx = (cx - column) * columnStep
        val dy = (cy - row) * rowStep
        anchor.copy(
            label = key.label,
            role = key.fitRole(),
            x = anchor.x + dx, y = anchor.y + dy,
            baseX = anchor.baseX + dx, baseY = anchor.baseY + dy,
            halfSegX = (placement.columnSpanUnits * columns - 1f).coerceAtLeast(0f) * columnStep / 2f,
            halfSegY = (placement.rowSpanUnits * rows - 1f).coerceAtLeast(0f) * rowStep / 2f,
        ).sanitized()
    }
}

/** Shared Hiragana presentation for the Fit editor, calibration guides and habit report. */
internal class FitSumireGuide(private val layout: KeyboardLayout, titles: Map<KeyAction, String>) {
    // Calibration measures all 20 slots. Both halves of a tall key represent the same action.
    private val bySlot = buildMap<String, KeyData> {
        for (item in layout.items.filterIsInstance<KeyItem>()) {
            val p = item.placement
            for (row in p.rowUnits until p.rowUnits + p.rowSpanUnits step 2) {
                for (col in p.columnUnits until p.columnUnits + p.columnSpanUnits step 2) {
                    put(slots[row / 2 * COLUMNS + col / 2].id, item.keyData)
                }
            }
        }
    }
    val calibrationKeys = slots.map { slot ->
        val key = bySlot[slot.id] ?: return@map slot.copy(label = "")
        val title = if (key.drawableResId != null) titles[key.action] else null
        slot.copy(label = title ?: key.label, role = key.fitRole())
    }
    private val labels = calibrationKeys.associate { it.id to it.label }

    fun icon(key: AdaptiveKeySpec): Int? = bySlot[key.id]?.drawableResId

    fun display(profile: AdaptiveProfile): AdaptiveProfile = profile.copy(
        keys = fitSumireKeys(layout, profile).map { it.copy(label = labels.getValue(it.id)) },
    )
}

internal fun fitSumireAppearance() = AdaptiveKeyAppearance(
    keyTextSizeSp = ModeKeySizing.sumireCenter(KeyboardInputMode.HIRAGANA),
    specialKeyTextSizeSp = AppPreference.flick_special_key_text_size_sp ?: 12f,
)

internal fun Fragment.loadFitSumireGuide(
    repository: SumireSpecialKeyRepository,
    content: View,
    onReady: (FitSumireGuide) -> Unit,
) {
    val root = requireView()
    val ctx = requireContext()
    content.visibility = View.INVISIBLE
    viewLifecycleOwner.lifecycleScope.launch {
        val mode = KeyboardInputMode.HIRAGANA
        val type = AppPreference.sumire_input_method
        val actions = repository.observeActionOverrides(type, mode.name).first()
        val placements = repository.observePlacementOverrides(type, mode.name).first()
        if (view !== root) return@launch
        val initialStates = mapOf(
            "enter_key" to EditorEnterPolicy.keyStateIndex(EditorEnterAction.Enter),
            "dakuten_toggle_key" to 0, "katakana_toggle_key" to 0, "space_convert_key" to 0,
        )
        val layout = SumireLayoutPresentation.create(
            ctx, mode, initialStates, actions, placements, layoutTypeOverride = type,
        )
        val titles = KeyActionMapper.getDisplayActions(ctx).associate { it.action to it.displayName }
        onReady(FitSumireGuide(layout, titles))
        content.visibility = View.VISIBLE
    }
}

/** Persist geometry edits and retain any slot hidden by a spanning key. */
internal fun AdaptiveProfile.withSumireEdits(
    displayed: List<AdaptiveKeySpec>,
    edited: AdaptiveProfile,
): AdaptiveProfile {
    val original = displayed.associateBy { it.id }
    return copy(
        updatedAtEpochMs = edited.updatedAtEpochMs,
        keys = keys.map { anchor ->
            val before = original[anchor.id] ?: return@map anchor
            val after = edited.keyById(anchor.id) ?: return@map anchor
            anchor.copy(
                x = anchor.x + (after.x - before.x),
                y = anchor.y + (after.y - before.y),
                baseX = anchor.baseX + (after.baseX - before.baseX),
                baseY = anchor.baseY + (after.baseY - before.baseY),
                sizeWeight = after.sizeWeight,
                angleDeg = after.angleDeg,
                flickScale = after.flickScale,
                flickVectors = after.flickVectors,
                manualFrame = after.manualFrame,
            ).sanitized()
        },
    )
}
