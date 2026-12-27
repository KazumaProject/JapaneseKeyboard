package com.kazumaproject.core.ui.input_mode_witch

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.util.AttributeSet
import androidx.appcompat.content.res.AppCompatResources
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.ui.KeyLabelInk
import com.kazumaproject.core.ui.ScalableKeyLabelButton
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot

data class TenKeySpecialKeyLabelScales(
    val threeStateModePercent: Int = DEFAULT_PERCENT,
    val twoStateModePercent: Int = DEFAULT_PERCENT,
    val twoStateKanaReturnPercent: Int = DEFAULT_PERCENT,
    val twoStateEnglishReturnPercent: Int = DEFAULT_PERCENT,
    val numberKeyPercent: Int = DEFAULT_PERCENT,
    val symbolKeyPercent: Int = DEFAULT_PERCENT,
) {
    companion object {
        const val MIN_PERCENT = 60
        const val MAX_PERCENT = 200
        const val DEFAULT_PERCENT = 100

        fun uniform(percent: Int): TenKeySpecialKeyLabelScales {
            val clamped = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)
            return TenKeySpecialKeyLabelScales(
                threeStateModePercent = clamped,
                twoStateModePercent = clamped,
                twoStateKanaReturnPercent = clamped,
                twoStateEnglishReturnPercent = clamped,
                numberKeyPercent = clamped,
                symbolKeyPercent = clamped,
            )
        }
    }
}

class InputModeSwitch(context: Context, attrs: AttributeSet) :
    ScalableKeyLabelButton(context, attrs), KeyboardFontAware {

    private var currentInputMode: InputMode = InputMode.ModeJapanese
    private var isGojuonMode = false
    private var useThreeStateKeyboard = true
    private var numberReturnTarget = TwoStateNumberReturnTarget.Japanese
    private var fontSnapshot = KeyboardFontSnapshot()
    private var skinSelectedLabelColor: Int? = null
    private var skinIdleLabelColor: Int? = null
    private var tenKeyThreeStateLabelScale: Float? = null
    private var tenKeyTwoStateLabelScale: Float? = null
    private var tenKeyKanaReturnLabelScale: Float? = null
    private var tenKeyEnglishReturnLabelScale: Float? = null

    init {
        labelInk = KeyLabelInk.THREE_STATE
    }

    fun setInputMode(inputMode: InputMode, isGojuon: Boolean) {
        setInputMode(inputMode, isGojuon, useThreeStateKeyboard = true)
    }

    fun setInputMode(
        inputMode: InputMode,
        isGojuon: Boolean,
        useThreeStateKeyboard: Boolean,
        twoStateNumberReturnTarget: TwoStateNumberReturnTarget = TwoStateNumberReturnTarget.Japanese
    ) {
        currentInputMode = inputMode
        this.isGojuonMode = isGojuon
        this.useThreeStateKeyboard = useThreeStateKeyboard
        this.numberReturnTarget = twoStateNumberReturnTarget
        renderModeIcon()
    }

    /** Uses separately colored mode labels while a keyboard skin is active. */
    fun setSkinModeLabelColors(selectedColor: Int?, idleColor: Int?) {
        require((selectedColor == null) == (idleColor == null)) {
            "Selected and idle label colors must both be set or both be cleared"
        }
        if (skinSelectedLabelColor == selectedColor && skinIdleLabelColor == idleColor) return
        skinSelectedLabelColor = selectedColor
        skinIdleLabelColor = idleColor
        renderModeIcon()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        if (fontSnapshot == snapshot) return
        fontSnapshot = snapshot
        renderModeIcon()
    }

    /** Sets independent TenKey label scales for each mode-switch icon state. */
    fun setTenKeyLabelScales(
        threeStateScale: Float,
        twoStateScale: Float,
        twoStateKanaReturnScale: Float,
        twoStateEnglishReturnScale: Float,
    ) {
        tenKeyThreeStateLabelScale = threeStateScale
        tenKeyTwoStateLabelScale = twoStateScale
        tenKeyKanaReturnLabelScale = twoStateKanaReturnScale
        tenKeyEnglishReturnLabelScale = twoStateEnglishReturnScale
        applyResolvedTenKeyLabelScale()
    }

    private fun applyResolvedTenKeyLabelScale(
        resId: Int = resolveInputModeSwitchIconResId(
            inputMode = currentInputMode,
            isGojuon = isGojuonMode,
            useThreeStateKeyboard = useThreeStateKeyboard,
            twoStateNumberReturnTarget = numberReturnTarget,
        )
    ) {
        if (isGojuonMode) {
            labelScale = 1f
            return
        }
        val resolved = when {
            useThreeStateKeyboard -> tenKeyThreeStateLabelScale
            resId == R.drawable.input_mode_japanese_select_custom -> tenKeyKanaReturnLabelScale
            resId == R.drawable.input_mode_english_custom -> tenKeyEnglishReturnLabelScale
            else -> tenKeyTwoStateLabelScale
        }
        if (resolved != null) {
            labelScale = resolved
        }
    }

    private fun renderModeIcon() {
        val resId = resolveInputModeSwitchIconResId(
            inputMode = currentInputMode,
            isGojuon = isGojuonMode,
            useThreeStateKeyboard = useThreeStateKeyboard,
            twoStateNumberReturnTarget = numberReturnTarget,
        )
        val icon = createInputModeSwitchIcon(
            context, resId, currentInputMode, fontSnapshot, skinSelectedLabelColor, skinIdleLabelColor, isGojuonMode
        )
        if (!isGojuonMode) {
            labelInk = icon.ink
        }
        applyResolvedTenKeyLabelScale(resId)
        setImageDrawable(icon.drawable)
    }
}

/** Original mode artwork and the visible bounds used to scale it inside a key. */
class InputModeSwitchIcon(
    val drawable: Drawable,
    val ink: KeyLabelInk,
)

/** Shared by the ImageButton and Canvas keyboards, including two-state number return labels. */
fun createInputModeSwitchIcon(
    context: Context,
    resId: Int,
    inputMode: InputMode,
    fontSnapshot: KeyboardFontSnapshot,
    selectedColor: Int?,
    idleColor: Int?,
    isGojuon: Boolean = false,
): InputModeSwitchIcon {
    val icon = if (fontSnapshot.typeface == null && selectedColor == null) {
        requireNotNull(AppCompatResources.getDrawable(context, resId))
    } else {
        InputModeSwitchIconDrawable(context, resId, fontSnapshot.typeface, selectedColor, idleColor, inputMode)
    }
    if (isGojuon) return InputModeSwitchIcon(icon, KeyLabelInk.THREE_STATE)
    return when (resId) {
        R.drawable.input_mode_japanese_select_custom,
        R.drawable.input_mode_english_custom -> InputModeSwitchIcon(TenKeyReturnLabelIcon(icon), KeyLabelInk.NUMBER_RETURN)
        R.drawable.language_japanese_kana_left_bold_24px,
        R.drawable.language_japanese_kana_right_bold_24px -> InputModeSwitchIcon(icon, KeyLabelInk.TWO_STATE)
        else -> InputModeSwitchIcon(icon, KeyLabelInk.THREE_STATE)
    }
}

private class TenKeyReturnLabelIcon(private val icon: Drawable) : DrawableWrapper(icon) {
    // Scale the 24dp artwork to 34dp and trim its vertical margins to a 17dp box.
    override fun getIntrinsicWidth() = icon.intrinsicWidth * 34 / 24
    override fun getIntrinsicHeight() = intrinsicWidth / 2

    override fun onBoundsChange(bounds: Rect) {
        val top = bounds.top - (bounds.width() - bounds.height()) / 2
        icon.setBounds(bounds.left, top, bounds.right, top + bounds.width())
    }
}

fun resolveInputModeSwitchIconResId(
    inputMode: InputMode,
    isGojuon: Boolean,
    useThreeStateKeyboard: Boolean,
    twoStateNumberReturnTarget: TwoStateNumberReturnTarget = TwoStateNumberReturnTarget.Japanese
): Int {
    return if (useThreeStateKeyboard) {
        when (inputMode) {
            InputMode.ModeJapanese -> if (isGojuon) {
                R.drawable.input_mode_japanese_select_gojuon
            } else {
                R.drawable.input_mode_japanese_select
            }

            InputMode.ModeEnglish -> if (isGojuon) {
                R.drawable.input_mode_english_select_gojuon
            } else {
                R.drawable.input_mode_english_select
            }

            InputMode.ModeNumber -> if (isGojuon) {
                R.drawable.input_mode_number_select_gojuon
            } else {
                R.drawable.input_mode_number_select
            }
        }
    } else {
        when (inputMode) {
            InputMode.ModeJapanese -> R.drawable.language_japanese_kana_left_bold_24px
            InputMode.ModeEnglish -> R.drawable.language_japanese_kana_right_bold_24px
            InputMode.ModeNumber -> when (twoStateNumberReturnTarget) {
                TwoStateNumberReturnTarget.Japanese -> R.drawable.input_mode_japanese_select_custom
                TwoStateNumberReturnTarget.English -> R.drawable.input_mode_english_custom
            }
        }
    }
}
