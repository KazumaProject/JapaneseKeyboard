package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updateLayoutParams
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.DialogFragment
import com.afollestad.materialdialogs.color.R as ColorPickerR
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.KeyboardPetView
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.PetAppearance
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.PetKind
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.PetPattern
import com.kazumaproject.markdownhelperkeyboard.keyboard_pet.PetSettings
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle

@get:StringRes
internal val PetPattern.titleRes: Int
    get() = when (this) {
        PetPattern.PLAIN -> R.string.keyboard_pet_plain
        PetPattern.STRIPES -> R.string.keyboard_pet_stripes
        PetPattern.PATCHES -> R.string.keyboard_pet_patches
        PetPattern.SPOTS -> R.string.keyboard_pet_spots
    }

/** Switching pets, trying keys and cancelling never change the live IME. */
class KeyboardPetDialog : DialogFragment() {
    companion object {
        internal const val KEY = "keyboard_pet_settings"
    }

    private lateinit var draft: PetSettings
    private var colorPicker: Dialog? = null
    private val sideBySide get() = resources.configuration.run {
        screenWidthDp >= 600 && screenHeightDp < 600
    }

    override fun onStart() {
        super.onStart()
        if (sideBySide) {
            val width = minOf(resources.configuration.screenWidthDp, 720)
            dialog?.window?.setLayout(requireContext().dpToPx(width), WRAP_CONTENT)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        draft = PetSettings.read(requireContext())
        if (savedInstanceState != null) {
            fun restore(kind: PetKind) = PetAppearance(
                kind = kind,
                color = savedInstanceState.getInt("color_$kind", kind.defaultColor),
                pattern = PetPattern.entries.firstOrNull { it.name == savedInstanceState.getString("pattern_$kind") }
                    ?: PetPattern.PLAIN
            )
            draft = draft.copy(
                enabled = savedInstanceState.getBoolean("enabled"),
                selected = PetKind.entries.firstOrNull { it.name == savedInstanceState.getString("selected") }
                    ?: draft.selected,
                cat = restore(PetKind.CAT),
                dog = restore(PetKind.DOG),
                chameleon = restore(PetKind.CHAMELEON),
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("enabled", draft.enabled)
        outState.putString("selected", draft.selected.name)
        for (pet in listOf(draft.cat, draft.dog, draft.chameleon)) {
            outState.putInt("color_${pet.kind}", pet.color)
            outState.putString("pattern_${pet.kind}", pet.pattern.name)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        fun dp(value: Int) = context.dpToPx(value)
        fun column() = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = column()
        val panel = if (sideBySide) column() else header
        fun label(@StringRes title: Int) = MaterialTextView(context).apply {
            setText(title)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        header.addView(MaterialSwitch(context).apply {
            setText(R.string.keyboard_pet_enable)
            minimumHeight = dp(48)
            isChecked = draft.enabled
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(enabled = checked) }
        }, MATCH_PARENT, WRAP_CONTENT)
        if (!sideBySide) {
            header.addView(MaterialTextView(context).apply {
                setText(R.string.keyboard_pet_hint)
                setPadding(0, 0, 0, dp(12))
            })
        }

        val pet = KeyboardPetView(context)
        val keyHeight = dp(48)
        header.addView(preview(context, pet, keyHeight), MATCH_PARENT, dp(if (sideBySide) 118 else 136))
        header.addView(MaterialTextView(context).apply {
            setText(R.string.keyboard_pet_try)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }, MATCH_PARENT, WRAP_CONTENT)
        val animals = choices(context, PetKind.entries.map { it.choiceRes }, twoLines = true)
        panel.addView(animals, MATCH_PARENT, WRAP_CONTENT)

        val custom = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.keyboard_pet_color_custom)
            isAllCaps = false
            strokeWidth = 0
            setPaddingRelative(dp(8), 0, dp(8), 0)
            iconTint = null
            iconSize = dp(18)
        }
        panel.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(R.string.keyboard_pet_color), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(custom)
        })
        val colors = intArrayOf(
            PetKind.CAT.defaultColor, 0xff946244.toInt(), PetKind.DOG.defaultColor,
            0xfff5e5c9.toInt(), PetKind.CHAMELEON.defaultColor, 0xff729aaf.toInt(), 0xffc97f91.toInt(),
        )
        val palette = LinearLayout(context)
        panel.addView(palette, MATCH_PARENT, WRAP_CONTENT)
        panel.addView(label(R.string.keyboard_pet_pattern).apply {
            if (!sideBySide) setPadding(0, dp(10), 0, dp(4))
        })
        val patterns = choices(context, PetPattern.entries.map { it.titleRes })
        panel.addView(patterns, MATCH_PARENT, WRAP_CONTENT)

        fun render() {
            val selected = draft.appearance
            animals.check(animals.getChildAt(selected.kind.ordinal).id)
            patterns.check(patterns.getChildAt(selected.pattern.ordinal).id)
            custom.icon = inkColorSwatch(context, selected.color)
            ViewCompat.setStateDescription(custom, inkColorLabel(context, selected.color))
            colors.forEachIndexed { index, color ->
                val swatch = palette.getChildAt(index) as FrameLayout
                swatch.isSelected = selected.color == color
                (swatch.getChildAt(0) as MaterialTextView).text = if (swatch.isSelected) "✓" else ""
            }
            pet.showPreview(selected, keyHeight)
        }

        fun setColor(color: Int) {
            draft = draft.withAppearance(draft.appearance.copy(color = color or Color.BLACK))
            render()
        }
        colors.forEach { color ->
            palette.addView(swatch(context, color).apply {
                setOnClickListener { setColor(color) }
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        custom.setOnClickListener {
            colorPicker = showKeyboardThemeColorPicker(
                context, draft.appearance.color, allowTransparent = false,
                onReset = { setColor(draft.selected.defaultColor) }, onColorSelected = ::setColor,
            ).apply {
                setOnDismissListener { colorPicker = null }
                // The picker's fixed 36dp labels wrap three-digit RGB values at large font sizes.
                window?.decorView?.doOnPreDraw { root ->
                    for (id in intArrayOf(ColorPickerR.id.red_value, ColorPickerR.id.green_value, ColorPickerR.id.blue_value)) {
                        val value = root.findViewById<TextView>(id) ?: continue
                        value.updateLayoutParams {
                            width = maxOf(width, value.paint.measureText("888").toInt() + dp(6))
                        }
                    }
                }
            }
        }
        PetKind.entries.forEach { kind ->
            animals.getChildAt(kind.ordinal).setOnClickListener {
                draft = draft.copy(selected = kind)
                render()
                pet.pat()
            }
        }
        PetPattern.entries.forEach { pattern ->
            patterns.getChildAt(pattern.ordinal).setOnClickListener {
                draft = draft.withAppearance(draft.appearance.copy(pattern = pattern))
                render()
            }
        }
        render()
        // Keep the pet in view while scrolling the controls on short, wide displays.
        fun scroll(content: View) = ScrollView(context).apply { addView(content) }
        val content = if (sideBySide) {
            LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(scroll(header), LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
                addView(scroll(panel), LinearLayout.LayoutParams(0, WRAP_CONTENT, 3f).apply {
                    marginStart = dp(16)
                })
            }
        } else {
            scroll(panel)
        }
        val vertical = if (sideBySide) 0 else dp(4)
        content.setPadding(dp(22), vertical, dp(22), vertical)
        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.keyboard_pet_title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ink_editor_apply) { _, _ ->
                draft.save(context)
                parentFragmentManager.setFragmentResult(KEY, Bundle.EMPTY)
            }.create()
    }

    override fun onDestroyView() {
        colorPicker?.dismiss()
        colorPicker = null
        super.onDestroyView()
    }

    private fun choices(context: Context, titles: List<Int>, twoLines: Boolean = false) = MaterialButtonToggleGroup(context).apply {
        isSingleSelection = true
        isSelectionRequired = true
        for (title in titles) {
            val weight = if (title == R.string.keyboard_pet_chameleon_choice) 1.5f else 1f
            val button = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                setText(title)
                isAllCaps = false
                minimumHeight = context.dpToPx(48)
                setPaddingRelative(context.dpToPx(2), 0, context.dpToPx(2), 0)
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, 14, 1, TypedValue.COMPLEX_UNIT_SP)
            }
            val height = if (twoLines) context.dpToPx(60) else WRAP_CONTENT
            addView(button, LinearLayout.LayoutParams(0, height, weight))
            // MaterialButtonToggleGroup forces one line when the button is added.
            if (twoLines) {
                button.setSingleLine(false)
                button.setLines(2)
                button.gravity = Gravity.CENTER
            }
        }
    }

    private fun swatch(context: Context, color: Int) = FrameLayout(context).apply {
        contentDescription = inkColorLabel(context, color)
        isFocusable = true
        val size = context.dpToPx(28)
        addView(MaterialTextView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = inkColorSwatch(context, color)
            gravity = Gravity.CENTER
            textSize = 18f
            setTextColor(if (ColorUtils.calculateLuminance(color) > .18) Color.BLACK else Color.WHITE)
        }, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
    }

    /** Use the current key palette without creating an input connection for the sample keys. */
    private fun preview(context: Context, pet: KeyboardPetView, keyHeight: Int): View {
        val theme = KeyboardVisualStyle.read(context).adaptiveTheme(context, AdaptiveLayoutKind.TENKEY)
        val frame = FrameLayout(context).apply {
            background = theme.skin?.keyboardDrawable(resources, floating = true) ?: GradientDrawable().apply {
                setColor(theme.fieldPalette.backgroundArgb)
                cornerRadius = context.dpToPx(16).toFloat()
            }
            clipToOutline = true
        }
        val keys = LinearLayout(context)
        val gap = context.dpToPx(2)
        keys.setPadding(gap, 0, gap, gap)
        for (letter in "あかさたな") {
            keys.addView(MaterialTextView(context).apply {
                text = letter.toString()
                setTextColor(theme.textColor)
                gravity = Gravity.CENTER
                textSize = 18f
                isFocusable = true
                background = theme.skin?.keyDrawable(resources) ?: GradientDrawable().apply {
                    cornerRadius = context.dpToPx(9).toFloat()
                    setColor(theme.fieldPalette.keyArgb)
                }
                setOnClickListener { pet.reach(x + width / 2f, keys.y + y + height / 2f) }
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(gap, gap, gap, gap) })
        }
        frame.addView(keys, FrameLayout.LayoutParams(MATCH_PARENT, keyHeight, Gravity.BOTTOM))
        frame.addView(pet, MATCH_PARENT, MATCH_PARENT)
        frame.addView(View(context).apply {
            contentDescription = getString(R.string.keyboard_pet_try)
            isFocusable = true
            setOnClickListener { pet.pat() }
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { bottomMargin = keyHeight })
        return frame
    }
}
