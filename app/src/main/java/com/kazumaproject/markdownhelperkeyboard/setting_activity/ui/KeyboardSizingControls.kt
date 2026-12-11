package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui

import android.os.Bundle
import android.view.View
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.markdownhelperkeyboard.R

internal enum class SizingField { CENTER, GUIDE, SMALL_KEY, WIDTH, HEIGHT, ICON, SPECIAL, SPECIAL_WIDTH, SPECIAL_HEIGHT }
internal data class KeyboardSizingValues(
    val center: Float, val guide: Float, val width: Float, val height: Float,
    val icon: Float = 80f, val special: Float = 12f,
    val specialWidth: Float = 100f, val specialHeight: Float = 100f,
    // Preserve absence of an override, including while a slider has an unsaved touch value.
    val centerOverride: Float? = null, val guideOverride: Float? = null,
    val smallKey: Float = 16f, val smallKeyOverride: Float? = null,
) {
    fun value(field: SizingField): Float = when (field) {
        SizingField.CENTER -> center; SizingField.GUIDE -> guide
        SizingField.SMALL_KEY -> smallKey
        SizingField.WIDTH -> width; SizingField.HEIGHT -> height
        SizingField.ICON -> icon; SizingField.SPECIAL -> special
        SizingField.SPECIAL_WIDTH -> specialWidth; SizingField.SPECIAL_HEIGHT -> specialHeight
    }
    fun with(field: SizingField, value: Float): KeyboardSizingValues = when (field) {
        SizingField.CENTER -> copy(center = value, centerOverride = value); SizingField.GUIDE -> copy(guide = value, guideOverride = value)
        SizingField.SMALL_KEY -> copy(smallKey = value, smallKeyOverride = value)
        SizingField.WIDTH -> copy(width = value); SizingField.HEIGHT -> copy(height = value)
        SizingField.ICON -> copy(icon = value); SizingField.SPECIAL -> copy(special = value)
        SizingField.SPECIAL_WIDTH -> copy(specialWidth = value); SizingField.SPECIAL_HEIGHT -> copy(specialHeight = value)
    }
}

/** Owns view state only. Programmatic slider updates never write preferences. */
internal class KeyboardSizingControls(
    private val root: View,
    savedState: Bundle?,
    private val tenkey: Boolean,
    private val modeSpecific: Boolean = true,
    private val guideControls: Boolean = true,
    private val specialKeyControls: Boolean = false,
    private val specialLabelScaleControl: Boolean = false,
    private val smallKeyControl: Boolean = false,
    private val read: (KeyboardInputMode, Boolean) -> KeyboardSizingValues,
    private val save: (KeyboardInputMode, SizingField, Float) -> Unit,
    private val render: (KeyboardInputMode, Boolean, KeyboardSizingValues) -> Unit,
    private val reset: (KeyboardInputMode?) -> Unit,
    private val inherited: (KeyboardInputMode) -> Boolean,
    private val onUserFieldChanged: ((KeyboardInputMode, SizingField) -> Unit)? = null,
) {
    private val modeButtons = root.findViewById<MaterialButtonToggleGroup>(R.id.sizingModes)
    private val guideSwitch = root.findViewById<MaterialSwitch>(R.id.sizingGuidePreview)
    private var mode = savedState?.getString("sizingMode")?.let { name ->
        KeyboardInputMode.entries.firstOrNull { it.name == name }
    } ?: KeyboardInputMode.HIRAGANA
    private var values = read(mode, savedState?.getBoolean("sizingGuides") ?: false)
    private val fields = linkedMapOf(
        SizingField.CENTER to (R.id.sizingCenter to R.id.sizingCenterValue),
        SizingField.WIDTH to (R.id.sizingWidth to R.id.sizingWidthValue),
        SizingField.HEIGHT to (R.id.sizingHeight to R.id.sizingHeightValue),
    ).apply {
        if (guideControls) put(SizingField.GUIDE, R.id.sizingGuide to R.id.sizingGuideValue)
        if (smallKeyControl) put(SizingField.SMALL_KEY, R.id.sizingSmallKey to R.id.sizingSmallKeyValue)
        if (!tenkey || specialKeyControls) {
            put(SizingField.ICON, R.id.sizingIcon to R.id.sizingIconValue)
        }
        if (!tenkey || specialKeyControls || specialLabelScaleControl) {
            put(SizingField.SPECIAL, R.id.sizingSpecial to R.id.sizingSpecialValue)
        }
        if (specialKeyControls) {
            put(SizingField.SPECIAL_WIDTH, R.id.sizingSpecialWidth to R.id.sizingSpecialWidthValue)
            put(SizingField.SPECIAL_HEIGHT, R.id.sizingSpecialHeight to R.id.sizingSpecialHeightValue)
        }
    }

    init {
        guideSwitch?.isChecked = savedState?.getBoolean("sizingGuides") ?: false
        fields.forEach { (field, ids) ->
            val slider = root.findViewById<Slider>(ids.first)
            val range = when (field) {
                // Legacy guide labels start at 11 sp and the old delta could be -7 sp.
                SizingField.CENTER -> if (tenkey && guideControls) 4f..40f else 8f..32f
                SizingField.GUIDE -> 6f..16f
                SizingField.SMALL_KEY -> 4f..40f
                SizingField.SPECIAL -> if (specialLabelScaleControl) 60f..150f else 8f..32f
                SizingField.ICON -> if (specialKeyControls) 40f..200f else 40f..220f
                else -> if (tenkey) 60f..140f else 40f..220f
            }
            slider.valueFrom = range.start
            slider.valueTo = range.endInclusive
            slider.stepSize = if (usesPercent(field) ||
                (field == SizingField.GUIDE && !modeSpecific)) 1f else 0f
            slider.setLabelFormatter { format(field, it) }
            var touchChanged = false
            slider.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    touchChanged = true
                    values = values.with(field, value)
                    syncInheritedSmallKey(field, value)
                    if (!slider.isPressed) {
                        save(mode, field, value)
                        touchChanged = false
                    }
                    onUserFieldChanged?.invoke(mode, field)
                    updateLabels()
                    render(mode, (guideSwitch?.isChecked ?: false), values)
                }
            }
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit
                override fun onStopTrackingTouch(slider: Slider) {
                    if (touchChanged) {
                        values = values.with(field, slider.value)
                        syncInheritedSmallKey(field, slider.value)
                        save(mode, field, slider.value)
                        touchChanged = false
                        updateLabels()
                    }
                }
            })

        }
        modeButtons.check(buttonFor(mode))
        modeButtons.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                mode = when (id) {
                    R.id.sizingEnglish -> KeyboardInputMode.ENGLISH
                    R.id.sizingNumbers -> KeyboardInputMode.SYMBOLS
                    else -> KeyboardInputMode.HIRAGANA
                }
                reload()
            }
        }
        guideSwitch?.setOnCheckedChangeListener { _, _ -> reload() }
        if (!modeSpecific) {
            modeButtons.visibility = View.GONE
            root.findViewById<View>(R.id.sizingModeLabel).visibility = View.GONE
            root.findViewById<View>(R.id.sizingResetMode).visibility = View.GONE
        }
        root.findViewById<MaterialButton>(R.id.sizingResetMode).setOnClickListener {
            reset(mode); reload()
        }
        root.findViewById<MaterialButton>(R.id.sizingResetAll).setOnClickListener {
            MaterialAlertDialogBuilder(root.context)
                .setTitle(R.string.sizing_reset_all).setMessage(R.string.sizing_reset_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.sizing_reset) { _, _ -> reset(null); reload() }.show()
        }
        reload()
    }

    fun saveState(out: Bundle) {
        out.putString("sizingMode", mode.name)
        out.putBoolean("sizingGuides", (guideSwitch?.isChecked ?: false))
    }

    fun selectMode(target: KeyboardInputMode) {
        if (mode == target) return
        modeButtons.check(buttonFor(target))
    }

    fun refreshPreview() {
        render(mode, (guideSwitch?.isChecked ?: false), values)
    }

    private fun syncInheritedSmallKey(field: SizingField, value: Float) {
        if (smallKeyControl && mode == KeyboardInputMode.SYMBOLS &&
            field == SizingField.CENTER && values.smallKeyOverride == null
        ) {
            values = values.copy(smallKey = value)
            val smallIds = fields[SizingField.SMALL_KEY] ?: return
            val smallSlider = root.findViewById<Slider>(smallIds.first)
            smallSlider.value = value.coerceIn(smallSlider.valueFrom, smallSlider.valueTo)
        }
    }

    private fun reload() {
        values = read(mode, (guideSwitch?.isChecked ?: false))
        fields.forEach { (field, ids) ->
            val slider = root.findViewById<Slider>(ids.first)
            slider.value = values.value(field).coerceIn(slider.valueFrom, slider.valueTo)
        }
        updateLabels()
        render(mode, (guideSwitch?.isChecked ?: false), values)
    }

    private fun updateLabels() {
        fields.forEach { (field, ids) ->
            root.findViewById<TextView>(ids.second).text = format(field, values.value(field))
        }
        root.findViewById<View>(R.id.sizingInherited).visibility =
            if (modeSpecific && inherited(mode)) View.VISIBLE else View.GONE
    }

    private fun usesPercent(field: SizingField): Boolean = when (field) {
        SizingField.WIDTH, SizingField.HEIGHT, SizingField.ICON,
        SizingField.SPECIAL_WIDTH, SizingField.SPECIAL_HEIGHT -> true
        SizingField.SPECIAL -> specialLabelScaleControl
        else -> false
    }

    private fun format(field: SizingField, value: Float): String =
        if (usesPercent(field)) root.context.getString(R.string.sizing_percent, value.toInt())
        else root.context.getString(R.string.sizing_sp, value)

    private fun buttonFor(mode: KeyboardInputMode): Int = when (mode) {
        KeyboardInputMode.HIRAGANA -> R.id.sizingJapanese
        KeyboardInputMode.ENGLISH -> R.id.sizingEnglish
        KeyboardInputMode.SYMBOLS -> R.id.sizingNumbers
    }
}
