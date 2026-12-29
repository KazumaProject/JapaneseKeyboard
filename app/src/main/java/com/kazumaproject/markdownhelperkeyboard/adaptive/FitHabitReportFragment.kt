package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPresentationContext
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle
import com.kazumaproject.adaptive_keyboard.view.AdaptiveHabitReportView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardKeyPresentation
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.SumireSpecialKeyRepository
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Displays the user's privacy-safe Finger Habit Report:
 * - Tap density heatmap overlaid on the adapted organic Voronoi layout
 * - Aggregate sample counts, correction-supervised refinements, Backspace rollbacks,
 *   function-key guard preventions, average flick tilt, and top expanded keys.
 */
@AndroidEntryPoint
class FitHabitReportFragment : Fragment() {

    @Inject lateinit var sumireKeys: SumireSpecialKeyRepository
    private lateinit var layoutKind: AdaptiveLayoutKind
    private var contentContainer: View? = null
    private var reportView: AdaptiveHabitReportView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kindName = arguments?.getString(BaseFitPreferenceFragment.ARG_LAYOUT_KIND)
        layoutKind = runCatching { AdaptiveLayoutKind.valueOf(kindName ?: "") }
            .getOrDefault(AdaptiveLayoutKind.TENKEY)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ScrollView(requireContext())

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val root = view as ScrollView
        val prefs = AdaptivePreferences(requireContext())
        if (layoutKind == AdaptiveLayoutKind.TENKEY && prefs.isFitSumire) {
            loadFitSumireGuide(sumireKeys, root) { bindReport(root, prefs, it) }
        } else bindReport(root, prefs, null)
    }

    private fun bindReport(root: ScrollView, prefs: AdaptivePreferences, guide: FitSumireGuide?) {
        val ctx = requireContext()
        val surface = AdaptivePreferences.currentOrientationSurface(ctx)
        val active = prefs.activeProfile(layoutKind, surface)
        val profile = guide?.display(active) ?: active
        val settings = prefs.settings(layoutKind)
        val keyboardContext = KeyboardPresentationContext.create(ctx)
        val theme = KeyboardVisualStyle.read(keyboardContext).adaptiveTheme(keyboardContext, layoutKind)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(24f))
        }

        val title = TextView(ctx).apply {
            text = getString(R.string.fit_report_header, profile.name)
            setTextColor(theme.textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4f))
        }
        val privacyNote = TextView(ctx).apply {
            text = getString(R.string.fit_report_privacy_note)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.subTextColor)
            setPadding(0, 0, 0, dp(12f))
        }
        content.addView(title)
        content.addView(privacyNote)

        val heatmap = AdaptiveHabitReportView(ctx).apply {
            keyAppearance = when {
                guide != null -> fitSumireAppearance()
                layoutKind == AdaptiveLayoutKind.TENKEY -> KeyboardKeyPresentation.adaptiveTenkeyAppearance(
                    fitGuide = settings.showFlickGuide,
                )
                else -> KeyboardKeyPresentation.adaptiveQwertyAppearance()
            }
            if (guide != null) iconResolver = guide::icon
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(236f),
            ).apply { bottomMargin = dp(14f) }
            bind(profile, settings, theme)
        }
        reportView = heatmap
        content.addView(heatmap)

        val s = profile.habitSummary
        val topExpanded = profile.keys
            .filter { it.sizeWeight > 1.03f }
            .sortedByDescending { it.sizeWeight }
            .take(3)
            .joinToString(" / ") {
                val label = if (guide != null) it.label else heatmap.keyAppearance.previewLabel(ctx, layoutKind, it)
                "$label +${((it.sizeWeight - 1f) * 100f).roundToInt()}%"
            }
            .ifEmpty { getString(R.string.fit_report_no_expansion) }

        val metrics = listOf(
            getString(R.string.fit_report_metric_samples) to getString(R.string.fit_report_count_unit, s.totalSamples),
            getString(R.string.fit_report_metric_tilt) to String.format(Locale.US, "%.1f°", s.avgFlickTiltDeg),
            getString(R.string.fit_report_metric_expanded) to topExpanded,
        )

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = GradientDrawable().apply {
                setColor(theme.fieldPalette.keyArgb)
                cornerRadius = 14f * density
                setStroke(dp(1f), theme.fieldPalette.borderArgb)
            }
        }
        for ((label, value) in metrics) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6f), 0, dp(6f))
            }
            row.addView(TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(theme.subTextColor)
            })
            row.addView(TextView(ctx).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.textColor)
            })
            card.addView(row)
        }
        content.addView(card)

        contentContainer = content
        ResponsiveSettingsLayout.applyCenteredMaxWidth(content)
        root.setBackgroundColor(theme.fieldPalette.backgroundArgb)
        root.addView(content)
    }

    override fun onDestroyView() {
        ResponsiveSettingsLayout.detach(contentContainer)
        contentContainer = null
        reportView = null
        super.onDestroyView()
    }
}
