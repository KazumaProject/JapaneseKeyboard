package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.ColorDrawable
import android.util.AttributeSet
import android.widget.LinearLayout
import androidx.core.view.updateLayoutParams
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuEditBarPreviewBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuBandItem
import com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar.BunsetsuEditBarWindow
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardCandidateColors
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPresentationContext
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlin.math.roundToInt

/** Keep the sample in sync while the size slider moves, including in the legacy settings list. */
class BunsetsuEditBarPreviewView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    companion object {
        const val KEY = "bunsetsu_edit_bar_preview"
    }

    private val binding by lazy { ViewBunsetsuEditBarPreviewBinding.bind(this) }
    private lateinit var colors: CandidatePanelColors
    private val sample = listOf(BunsetsuBandItem("雨が", "あめが"), BunsetsuBandItem("降る", "ふる"))
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (isAttachedToWindow && (key == null || key.startsWith("bunsetsu_edit_bar_"))) render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val keyboardContext = KeyboardPresentationContext.create(context)
        colors = KeyboardCandidateColors.resolve(keyboardContext, AppPreference.keyboardSkin)
        binding.previewBar.applyThemeColors(colors)
        binding.previewCandidates.setTextColor(colors.text)
        binding.previewCandidates.setBackgroundColor(colors.background)
        preferences.registerOnSharedPreferenceChangeListener(listener)
        render()
    }

    override fun onDetachedFromWindow() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onDetachedFromWindow()
    }

    private fun render() {
        val config = BunsetsuEditBarConfig.from(AppPreference)
        val density = resources.displayMetrics.density
        val gap = if (config.floating) (6 * density).roundToInt() else 0
        binding.previewBar.apply {
            setReadOnly(true)
            updateLayoutParams<LinearLayout.LayoutParams> { setMargins(gap, 0, gap, gap) }
            background = if (config.floating) {
                BunsetsuEditBarWindow.background(context, colors)
            } else {
                ColorDrawable(colors.background)
            }
            clipToOutline = config.floating
            elevation = gap.toFloat()
            render(
                items = sample,
                focusedIndex = 0,
                undoSegmentIndex = -1,
                maxLines = config.maxLines,
                showHiragana = config.showHiragana,
                tapToSplit = config.tapToSplit,
                textSizeSp = config.textSizeSp,
            )
        }
    }
}
