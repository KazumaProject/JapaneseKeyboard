package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.slider.TickVisibilityMode
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.skin.KeyboardSkinId.INK_CUSTOM
import com.kazumaproject.core.ui.skin.InkPalette
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SkinFlowSettings
import com.kazumaproject.markdownhelperkeyboard.setting_activity.InkThemePreferences

@get:StringRes
internal val KeyboardSkinId.inkPresetTitle: Int
    get() = when (this) {
        KeyboardSkinId.INDIGO_INK -> R.string.keyboard_skin_indigo_ink
        KeyboardSkinId.NIGHT_SAKURA -> R.string.keyboard_skin_night_sakura
        KeyboardSkinId.JADE_INK -> R.string.keyboard_skin_jade_ink
        INK_CUSTOM -> R.string.theme_custom
        else -> error("Not an ink preset: $this")
    }

internal fun showInkThemeDialog(
    context: Context,
    initialId: KeyboardSkinId,
    onApply: (SkinFlowSettings, InkPalette) -> Unit,
) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val presets = KeyboardSkinId.entries.filter { it.isInk }
    val drafts = mutableMapOf<KeyboardSkinId, SkinFlowSettings>()
    var settings = SkinFlowSettings.read(prefs, initialId)
    var custom = InkThemePreferences.readPalette(prefs)
    fun palette() = if (settings.id == INK_CUSTOM) custom else InkPalette.fromPreset(settings.id)
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(12), dp(24), dp(8))
    }
    fun choices(label: Int, titles: List<Int>): Spinner {
        val spinner = Spinner(context).apply {
            id = View.generateViewId()
            minimumHeight = dp(48)
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item,
                titles.map { context.getString(it) }).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        panel.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(MaterialTextView(context).apply { setText(label); labelFor = spinner.id },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(spinner, LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        })
        return spinner
    }
    fun colorButton(label: Int) = MaterialButton(context, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setText(label)
        isAllCaps = false
        minimumHeight = dp(48)
        iconTint = null
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        setPaddingRelative(dp(6), 0, dp(6), 0)
    }
    fun pair(left: View, right: View) {
        panel.addView(LinearLayout(context).apply {
            addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginEnd = dp(8) })
            addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        })
    }
    fun toggle(label: Int) = MaterialSwitch(context).apply {
        setText(label)
        minimumHeight = dp(48)
        panel.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    val preview = InkPalettePreview(context)
    panel.addView(preview, MATCH_PARENT, dp(120))
    val preset = choices(R.string.ink_editor_palette, presets.map { it.inkPresetTitle })
    val background = colorButton(R.string.ink_editor_background)
    val keys = colorButton(R.string.ink_editor_keys)
    val special = colorButton(R.string.ink_editor_special)
    val text = colorButton(R.string.ink_editor_text)
    pair(background, keys)
    pair(special, text)
    val transparency = Slider(context).apply {
        id = View.generateViewId()
        valueTo = 100f
        stepSize = 1f
        tickVisibilityMode = TickVisibilityMode.TICK_VISIBILITY_HIDDEN
        setLabelFormatter { "${it.toInt()}%" }
    }
    val transparencyLabel = MaterialTextView(context).apply {
        setPadding(0, dp(10), 0, 0)
        labelFor = transparency.id
    }
    panel.addView(transparencyLabel)
    panel.addView(transparency)
    panel.addView(MaterialTextView(context).apply {
        setText(R.string.flow_effects)
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        ViewCompat.setAccessibilityHeading(this, true)
    })
    val inside = toggle(R.string.flow_inside)
    val outside = toggle(R.string.flow_outside)
    val ink = colorButton(R.string.flow_ink_color)
    panel.addView(ink, MATCH_PARENT, WRAP_CONTENT)
    val motion = choices(R.string.flow_motion,
        listOf(R.string.flow_bleed, R.string.flow_swirl, R.string.flow_ripples))
    val strength = choices(R.string.flow_strength,
        listOf(R.string.flow_low, R.string.flow_medium, R.string.flow_high))

    fun snapshot() = settings.copy(
        inside = inside.isChecked,
        outside = outside.isChecked,
        motion = motion.selectedItemPosition,
        strength = strength.selectedItemPosition,
    )
    fun updateEffects() {
        val enabled = inside.isChecked || outside.isChecked
        ink.isEnabled = enabled
        motion.isEnabled = enabled
        strength.isEnabled = enabled
    }
    fun inkColor() = settings.inkColor ?: checkNotNull(settings.inkPreset.defaultInkColor)
    fun updateInk() {
        ink.icon = inkColorSwatch(context, inkColor())
        ink.text = context.getString(R.string.flow_ink_color_value, inkColorLabel(context, settings.inkColor))
    }
    fun updatePreview() {
        preview.render(if (settings.id == INK_CUSTOM) KeyboardSkinRegistry.previewInk(custom)
            else checkNotNull(KeyboardSkinRegistry.find(settings.id)))
        transparencyLabel.text = context.getString(R.string.ink_editor_transparency, transparency.value.toInt())
    }
    // A palette edit copies the preset, including its effects, without writing to its saved slot.
    fun editPalette(next: InkPalette) {
        if (next == palette()) return
        if (settings.id != INK_CUSTOM) {
            drafts[settings.id] = snapshot()
            settings = settings.copy(id = INK_CUSTOM)
            preset.setSelection(presets.indexOf(INK_CUSTOM))
        }
        custom = next
        updatePreview()
    }
    fun MaterialButton.bindColor(initial: Int, change: (Int) -> InkPalette) {
        var color = initial
        fun refresh() {
            icon = inkColorSwatch(context, color)
            ViewCompat.setStateDescription(this, inkColorLabel(context, color))
        }
        refresh()
        setOnClickListener {
            showKeyboardThemeColorPicker(context, color, allowTransparent = false) {
                color = it or Color.BLACK
                editPalette(change(color))
                refresh()
            }
        }
    }
    fun showPreset() {
        preset.setSelection(presets.indexOf(settings.id))
        val colors = palette()
        background.bindColor(colors.background) { palette().copy(background = it) }
        keys.bindColor(colors.key) { palette().copy(key = it) }
        special.bindColor(colors.specialKey) { palette().copy(specialKey = it) }
        text.bindColor(colors.text) { palette().copy(text = it) }
        transparency.value = 100f - colors.keyOpacity
        inside.isChecked = settings.inside
        outside.isChecked = settings.outside
        motion.setSelection(settings.motion)
        strength.setSelection(settings.strength)
        updateEffects()
        updateInk()
        updatePreview()
    }

    showPreset()
    preset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>) = Unit
        override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
            val selected = presets[position]
            if (selected == settings.id) return
            drafts[settings.id] = snapshot()
            settings = drafts[selected] ?: SkinFlowSettings.read(prefs, selected)
            showPreset()
        }
    }
    transparency.addOnChangeListener { _, value, fromUser ->
        if (fromUser) editPalette(palette().copy(keyOpacity = 100 - value.toInt()))
    }
    inside.setOnCheckedChangeListener { _, _ -> updateEffects() }
    outside.setOnCheckedChangeListener { _, _ -> updateEffects() }
    ink.setOnClickListener {
        chooseInkColor(context, inkColor()) {
            settings = settings.copy(inkColor = it)
            updateInk()
        }
    }
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.keyboard_skin_ink)
        .setView(ScrollView(context).apply { addView(panel) })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.ink_editor_apply) { _, _ -> onApply(snapshot(), palette()) }
        .show()
}
