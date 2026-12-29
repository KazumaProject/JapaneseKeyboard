package com.kazumaproject.adaptive_keyboard.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.SparseArray
import android.util.TypedValue
import androidx.core.graphics.ColorUtils
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.extensions.qwertyRomajiEnglishSwitchLabel
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.ui.KeyLabelInk
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.input_mode_witch.InputModeSwitchIcon
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales
import com.kazumaproject.core.ui.input_mode_witch.createInputModeSwitchIcon
import com.kazumaproject.core.ui.input_mode_witch.resolveInputModeSwitchIconResId
import kotlin.math.ceil

/** Per-keyboard drawable instances. The host owns the Canvas position and rotation. */
internal class AdaptiveKeyIcons(private val context: Context) {
    private val icons = SparseArray<Drawable>()
    private var currentTheme: AdaptiveRenderTheme? = null
    private var modeIcon: InputModeSwitchIcon? = null
    private var qwertyModeLabel: StaticLayout? = null
    private var romaji = true
    private var modeResId = 0
    private var modeColor: Int? = null
    private var enterSource: Drawable? = null
    private var enterIcon: Drawable? = null

    fun clear() {
        icons.clear()
        currentTheme = null
        modeIcon = null
        qwertyModeLabel = null
        enterSource = null
        enterIcon = null
    }

    fun draw(
        canvas: Canvas,
        layoutKind: AdaptiveLayoutKind,
        keyId: String,
        label: String,
        widthPx: Int,
        heightPx: Int,
        color: Int,
        theme: AdaptiveRenderTheme,
        appearance: AdaptiveKeyAppearance = AdaptiveKeyAppearance(),
        overrideResId: Int? = null,
    ): Boolean {
        if (currentTheme !== theme) {
            clear()
            currentTheme = theme
        }
        val tenKey = layoutKind == AdaptiveLayoutKind.TENKEY
        if (keyId == AdaptivePresets.KEY_ID_MODE) {
            if (tenKey) drawMode(canvas, widthPx, heightPx, color, theme, appearance)
            else drawQwertyMode(canvas, widthPx, heightPx, color, theme, appearance)
            return true
        }
        val resId = overrideResId ?: when (keyId) {
            AdaptivePresets.KEY_ID_CURSOR_LEFT -> R.drawable.baseline_arrow_left_24
            AdaptivePresets.KEY_ID_CURSOR_RIGHT -> R.drawable.baseline_arrow_right_24
            AdaptivePresets.KEY_ID_PREV -> R.drawable.undo_24px
            AdaptivePresets.KEY_ID_DELETE -> R.drawable.baseline_backspace_24
            AdaptivePresets.KEY_ID_GLOBE -> R.drawable.language_24dp
            AdaptivePresets.KEY_ID_SHIFT -> shiftResource(label)
            AdaptivePresets.KEY_ID_NUMBER -> R.drawable.input_mode_number_select_custom
            AdaptivePresets.KEY_ID_SYM -> if (tenKey) R.drawable.symbol else return false
            AdaptivePresets.KEY_ID_SPACE -> when {
                !tenKey -> return false
                label == "変換" -> R.drawable.henkan
                else -> R.drawable.baseline_space_bar_24
            }
            AdaptivePresets.KEY_ID_ENTER -> if (tenKey) R.drawable.baseline_keyboard_return_24 else return false
            AdaptivePresets.KEY_ID_DAKUTEN -> when (label) {
                "🌐" -> R.drawable.language_24dp
                "⇧", "⬆", "⇪" -> shiftResource(label)
                "a/A" -> R.drawable.english_small
                "()[]" -> R.drawable.number_small
                "(" -> R.drawable.open_bracket
                else -> R.drawable.kana_small
            }
            else -> return false
        }
        val editorIcon = if (keyId == AdaptivePresets.KEY_ID_ENTER && label != "確定") {
            // The original may be attached to TenKey. Never change its bounds, callback or tint.
            if (enterSource !== appearance.editorEnterDrawable) {
                enterSource = appearance.editorEnterDrawable
                enterIcon = enterSource?.constantState?.newDrawable(context.resources)?.mutate()
            }
            enterIcon
        } else null
        val icon = editorIcon ?: icons[resId] ?: requireNotNull(
            KeyboardFontGlyphDrawable.create(context, resId, theme.iconFont)
        ).mutate().also { icons.put(resId, it) }
        icon.setTint(color)
        val w = icon.intrinsicWidth
        val h = icon.intrinsicHeight
        if (!tenKey) {
            // QWERTY fits its icon inside the requested square, preserving the artwork's aspect ratio.
            val size = minOf(context.dpToPx(appearance.specialIconSizeDp), widthPx, heightPx).coerceAtLeast(1)
            val scale = size.toFloat() / maxOf(w, h)
            drawCentered(canvas, icon, scale)
        } else if (keyId == AdaptivePresets.KEY_ID_DAKUTEN && icon is KeyboardFontGlyphDrawable) {
            // TenKey uses CENTER for its 100dp small-key artwork and explicit sp overrides.
            val size = appearance.smallKeyTextSizeSp
            val save = canvas.save()
            canvas.clipRect(-widthPx / 2f, -heightPx / 2f, widthPx / 2f, heightPx / 2f)
            icon.setBounds(-w / 2, -h / 2, w - w / 2, h - h / 2)
            if (size == null) icon.draw(canvas) else icon.drawSmallKey(canvas, size, widthPx, heightPx)
            canvas.restoreToCount(save)
        } else {
            val scales = appearance.tenKeyScales
            val scale = when (keyId) {
                AdaptivePresets.KEY_ID_NUMBER -> labelScale(icon, widthPx, heightPx, scales.numberKeyPercent, KeyLabelInk.NUMBER)
                AdaptivePresets.KEY_ID_SYM -> labelScale(icon, widthPx, heightPx, scales.symbolKeyPercent, KeyLabelInk.SYMBOL)
                else -> minOf(1f, widthPx.toFloat() / w, heightPx.toFloat() / h)
            }
            drawCentered(canvas, icon, scale)
        }
        return true
    }

    private fun shiftResource(label: String) = when (label) {
        "⇪" -> R.drawable.caps_lock
        "⬆" -> R.drawable.shift_fill_24px
        "#+=" -> R.drawable.qwerty_symbol
        "123" -> R.drawable.qwerty_number
        else -> R.drawable.shift_24px
    }

    private fun drawQwertyMode(
        canvas: Canvas, widthPx: Int, heightPx: Int, color: Int,
        theme: AdaptiveRenderTheme, appearance: AdaptiveKeyAppearance,
    ) {
        val japanese = appearance.inputMode == InputMode.ModeJapanese
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, appearance.specialKeyTextSizeSp, context.resources.displayMetrics
        )
        if (romaji != japanese || qwertyModeLabel?.paint?.textSize != sizePx) {
            romaji = japanese
            val text = qwertyRomajiEnglishSwitchLabel(japanese)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = theme.iconFont.typeface
                textSize = sizePx
            }
            val width = ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceAtLeast(1)
            qwertyModeLabel = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
        }
        val layout = requireNotNull(qwertyModeLabel)
        layout.paint.color = color
        val save = canvas.save()
        val fit = minOf(1f, widthPx.toFloat() / layout.width, heightPx.toFloat() / layout.height)
        if (fit < 1f) canvas.scale(fit, fit)
        canvas.translate(-layout.width / 2f, -layout.height / 2f)
        layout.draw(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawMode(
        canvas: Canvas, widthPx: Int, heightPx: Int, color: Int,
        theme: AdaptiveRenderTheme, appearance: AdaptiveKeyAppearance,
    ) {
        val resId = resolveInputModeSwitchIconResId(
            appearance.inputMode, false, appearance.useThreeStateKeyboard, appearance.numberReturnTarget
        )
        val selectedColor = color.takeIf { theme.useModeLabelColors || it != theme.specialTextColor }
        if (modeIcon == null || modeResId != resId || modeColor != selectedColor) {
            modeResId = resId
            modeColor = selectedColor
            modeIcon = createInputModeSwitchIcon(
                context, resId, appearance.inputMode, theme.iconFont,
                selectedColor,
                selectedColor?.let { theme.modeIdleLabelColor ?: ColorUtils.setAlphaComponent(it, 150) },
            )
        }
        val icon = requireNotNull(modeIcon)
        val scales = appearance.tenKeyScales
        val percent = when {
            appearance.useThreeStateKeyboard -> scales.threeStateModePercent
            resId == R.drawable.input_mode_japanese_select_custom -> scales.twoStateKanaReturnPercent
            resId == R.drawable.input_mode_english_custom -> scales.twoStateEnglishReturnPercent
            else -> scales.twoStateModePercent
        }
        val scale = labelScale(icon.drawable, widthPx, heightPx, percent, icon.ink)
        drawCentered(canvas, icon.drawable, scale)
    }

    private fun labelScale(
        icon: Drawable, width: Int, height: Int, percent: Int, ink: KeyLabelInk,
    ): Float {
        val x = width.toFloat() / icon.intrinsicWidth
        val y = height.toFloat() / icon.intrinsicHeight
        val scale = percent.coerceIn(TenKeySpecialKeyLabelScales.MIN_PERCENT, TenKeySpecialKeyLabelScales.MAX_PERCENT) / 100f
        return ink.fitScale(
            minOf(1f, x, y) * scale, width.toFloat(), height.toFloat(),
            icon.intrinsicWidth.toFloat(), icon.intrinsicHeight.toFloat()
        )
    }

    private fun drawCentered(canvas: Canvas, icon: Drawable, scale: Float) {
        val save = canvas.save()
        canvas.scale(scale, scale)
        val width = icon.intrinsicWidth
        val height = icon.intrinsicHeight
        canvas.translate(-width / 2f, -height / 2f)
        icon.setBounds(0, 0, width, height)
        icon.draw(canvas)
        canvas.restoreToCount(save)
    }
}
