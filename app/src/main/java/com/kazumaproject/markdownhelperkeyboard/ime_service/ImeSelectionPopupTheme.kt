package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.textfield.TextInputLayout
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors

/** Resolved color palette shared by every IME popup dialog (lists, switchers, inline forms). */
internal data class ImeSelectionPopupColors(
    @param:ColorInt val containerBackground: Int,
    @param:ColorInt val headerBackground: Int,
    @param:ColorInt val borderColor: Int,
    val borderWidthPx: Int,
    @param:ColorInt val textPrimary: Int,
    @param:ColorInt val textSecondary: Int,
    @param:ColorInt val badgeBackground: Int,
    @param:ColorInt val itemSelectedBackground: Int,
    @param:ColorInt val itemSelectedText: Int,
    @param:ColorInt val itemRippleColor: Int,
    @param:ColorInt val accent: Int,
    @param:ColorInt val onAccent: Int,
    @param:ColorInt val secondaryButtonBackground: Int,
    @param:ColorInt val dangerText: Int,
    val isDarkSurface: Boolean,
)

internal object ImeSelectionPopupTheme {
    private const val GLASS_MIN_ALPHA = 210
    private const val GLASS_MAX_ALPHA = 250
    private const val DEFAULT_GLASS_ALPHA = 235

    fun resolve(
        panelColors: CandidatePanelColors,
        customBorderEnabled: Boolean = false,
        @ColorInt customBorderColor: Int? = null,
        customBorderWidthPx: Int = 1,
        liquidGlassEnabled: Boolean = false,
        glassAlpha: Int = DEFAULT_GLASS_ALPHA,
    ): ImeSelectionPopupColors {
        val opaquePanelBg = ColorUtils.setAlphaComponent(panelColors.background, 255)
        val opaqueCandidate = if (Color.alpha(panelColors.candidate) < 255) {
            null
        } else {
            panelColors.candidate
        }

        val opaqueContainer = when {
            panelColors.cupertinoClassic -> ColorUtils.blendARGB(opaquePanelBg, Color.WHITE, 0.55f)
            opaqueCandidate != null -> opaqueCandidate
            else -> opaquePanelBg
        }

        val opaqueText = ColorUtils.setAlphaComponent(panelColors.text, 255)
        val isDarkSurface = ColorUtils.calculateLuminance(opaqueContainer) < 0.5

        val opaqueHeader = if (opaquePanelBg == opaqueContainer) {
            ColorUtils.blendARGB(opaqueContainer, opaqueText, 0.06f)
        } else {
            opaquePanelBg
        }

        val resolvedAlpha = if (liquidGlassEnabled) {
            glassAlpha.coerceIn(GLASS_MIN_ALPHA, GLASS_MAX_ALPHA)
        } else {
            255
        }
        val containerBackground = ColorUtils.setAlphaComponent(opaqueContainer, resolvedAlpha)
        val headerBackground = ColorUtils.setAlphaComponent(opaqueHeader, resolvedAlpha)

        val borderColor = if (customBorderEnabled && customBorderColor != null) {
            customBorderColor
        } else {
            ColorUtils.setAlphaComponent(opaqueText, if (isDarkSurface) 44 else 32)
        }
        val borderWidthPx = customBorderWidthPx.coerceAtLeast(1)

        val opaquePressed = if (Color.alpha(panelColors.pressed) < 255) {
            ColorUtils.compositeColors(panelColors.pressed, opaqueContainer)
        } else {
            panelColors.pressed
        }
        val badgeBackground = if (opaquePressed != opaqueContainer) {
            opaquePressed
        } else {
            ColorUtils.blendARGB(opaqueContainer, opaqueText, 0.10f)
        }

        val accent = ColorUtils.setAlphaComponent(panelColors.selection, 255)
        val onAccent = ColorUtils.setAlphaComponent(panelColors.selectionText, 255)
        val dangerText = if (isDarkSurface) {
            Color.parseColor("#FFB4AB")
        } else {
            Color.parseColor("#BA1A1A")
        }

        return ImeSelectionPopupColors(
            containerBackground = containerBackground,
            headerBackground = headerBackground,
            borderColor = borderColor,
            borderWidthPx = borderWidthPx,
            textPrimary = opaqueText,
            textSecondary = ColorUtils.setAlphaComponent(opaqueText, 180),
            badgeBackground = badgeBackground,
            itemSelectedBackground = accent,
            itemSelectedText = onAccent,
            itemRippleColor = ColorUtils.setAlphaComponent(opaqueText, 36),
            accent = accent,
            onAccent = onAccent,
            secondaryButtonBackground = badgeBackground,
            dangerText = dangerText,
            isDarkSurface = isDarkSurface,
        )
    }
}

internal object ImeSelectionPopupStyler {
    private const val CONTAINER_CORNER_RADIUS_DP = 16f
    private const val ROW_CORNER_RADIUS_DP = 10f
    private const val PILL_CORNER_RADIUS_DP = 999f

    fun styleListPopupContainer(
        popupView: View,
        colors: ImeSelectionPopupColors,
        title: String? = null,
        itemCount: Int? = null,
        fontSnapshot: KeyboardFontSnapshot? = null,
    ) {
        val density = popupView.resources.displayMetrics.density
        styleSurfaceContainer(popupView, colors, density)
        popupView.outlineProvider = ViewOutlineProvider.BACKGROUND
        popupView.clipToOutline = true

        val headerContainer = popupView.findViewById<ViewGroup?>(R.id.popup_header_container)
        val headerTitle = popupView.findViewById<TextView?>(R.id.popup_header_title)
        val headerCount = popupView.findViewById<TextView?>(R.id.popup_header_count)
        val headerDivider = popupView.findViewById<View?>(R.id.popup_header_divider)

        val hasTitle = !title.isNullOrBlank()
        headerContainer?.isVisible = hasTitle
        headerDivider?.isVisible = hasTitle

        if (hasTitle) {
            headerContainer?.setBackgroundColor(colors.headerBackground)
            headerTitle?.apply {
                text = title
                setTextColor(colors.textPrimary)
                if (fontSnapshot != null) {
                    KeyboardFontApplicator.apply(this, fontSnapshot)
                }
            }
            headerCount?.apply {
                if (itemCount != null) {
                    isVisible = true
                    text = resources.getString(R.string.shortcut_popup_count, itemCount)
                    setTextColor(colors.textSecondary)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = PILL_CORNER_RADIUS_DP * density
                        setColor(colors.badgeBackground)
                    }
                    if (fontSnapshot != null) {
                        KeyboardFontApplicator.apply(this, fontSnapshot)
                    }
                } else {
                    isVisible = false
                }
            }
            headerDivider?.setBackgroundColor(colors.borderColor)
        }

        popupView.findViewById<ListView?>(R.id.popup_listview)?.apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = (2f * density).toInt().coerceAtLeast(1)
            selector = ColorDrawable(Color.TRANSPARENT)
            cacheColorHint = Color.TRANSPARENT
        }
    }

    fun styleListRow(
        rowView: View,
        textView: TextView,
        colors: ImeSelectionPopupColors,
        checked: Boolean = false,
        checkView: ImageView? = null,
    ) {
        val density = rowView.resources.displayMetrics.density
        val radius = ROW_CORNER_RADIUS_DP * density
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(if (checked) colors.itemSelectedBackground else Color.TRANSPARENT)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        rowView.background = RippleDrawable(
            ColorStateList.valueOf(colors.itemRippleColor),
            content,
            mask,
        )
        textView.setTextColor(if (checked) colors.itemSelectedText else colors.textPrimary)
        if (checkView != null) {
            checkView.isVisible = checked
            checkView.imageTintList = ColorStateList.valueOf(colors.itemSelectedText)
        }
    }

    fun styleFormPopupContainer(
        popupView: View,
        colors: ImeSelectionPopupColors,
    ) {
        val density = popupView.resources.displayMetrics.density
        styleSurfaceContainer(popupView, colors, density)
    }

    fun styleTextInputLayout(
        inputLayout: TextInputLayout,
        editText: EditText,
        colors: ImeSelectionPopupColors,
    ) {
        val strokeStates = arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(-android.R.attr.state_focused),
        )
        val strokeColors = intArrayOf(
            colors.accent,
            ColorUtils.setAlphaComponent(colors.textPrimary, if (colors.isDarkSurface) 90 else 72),
        )
        inputLayout.setBoxStrokeColorStateList(ColorStateList(strokeStates, strokeColors))
        inputLayout.defaultHintTextColor = ColorStateList.valueOf(colors.textSecondary)
        inputLayout.hintTextColor = ColorStateList.valueOf(colors.accent)
        editText.setTextColor(colors.textPrimary)
        editText.setHintTextColor(colors.textSecondary)
    }

    fun styleRadioButton(
        radioButton: RadioButton,
        colors: ImeSelectionPopupColors,
    ) {
        radioButton.setTextColor(colors.textPrimary)
        radioButton.buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(colors.accent, colors.textSecondary),
        )
    }

    fun styleCheckBox(
        checkBox: CheckBox,
        colors: ImeSelectionPopupColors,
    ) {
        checkBox.setTextColor(colors.textPrimary)
        checkBox.buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(-android.R.attr.state_checked)),
            intArrayOf(colors.accent, colors.textSecondary),
        )
    }

    fun stylePrimaryButton(
        button: TextView,
        colors: ImeSelectionPopupColors,
    ) {
        val density = button.resources.displayMetrics.density
        button.setTextColor(colors.onAccent)
        button.backgroundTintList = null
        button.background = RippleDrawable(
            ColorStateList.valueOf(colors.itemRippleColor),
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = PILL_CORNER_RADIUS_DP * density
                setColor(colors.accent)
            },
            null,
        )
    }

    fun styleSecondaryButton(
        button: TextView,
        colors: ImeSelectionPopupColors,
    ) {
        val density = button.resources.displayMetrics.density
        button.setTextColor(colors.textPrimary)
        button.backgroundTintList = null
        button.background = RippleDrawable(
            ColorStateList.valueOf(colors.itemRippleColor),
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = PILL_CORNER_RADIUS_DP * density
                setColor(colors.secondaryButtonBackground)
            },
            null,
        )
    }

    private fun styleSurfaceContainer(
        view: View,
        colors: ImeSelectionPopupColors,
        density: Float,
    ) {
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = CONTAINER_CORNER_RADIUS_DP * density
            setColor(colors.containerBackground)
            setStroke(colors.borderWidthPx.coerceAtLeast(1), colors.borderColor)
        }
    }
}
