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
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveHabitReportView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.roundToInt

/**
 * Displays the user's privacy-safe Finger Habit Report:
 * - Tap density heatmap overlaid on the adapted organic Voronoi layout
 * - Aggregate sample counts, correction-supervised refinements, Backspace rollbacks,
 *   function-key guard preventions, average flick tilt, and top expanded keys.
 */
@AndroidEntryPoint
class FitHabitReportFragment : Fragment() {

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
    ): View {
        val ctx = requireContext()
        val prefs = AdaptivePreferences(ctx)
        val profile = prefs.activeProfile(layoutKind, AdaptiveSurfaceKey.PORTRAIT)
        val settings = prefs.settings(layoutKind)
        val theme = AdaptiveSkinBridge.resolve(ctx)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(24f))
        }

        val title = TextView(ctx).apply {
            text = "指の癖カルテ — ${profile.name}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4f))
        }
        val privacyNote = TextView(ctx).apply {
            text = "入力文字列は一切保存せず、キーごとの座標・傾き・密度の数値のみ端末内で集計しています。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.subTextColor)
            setPadding(0, 0, 0, dp(12f))
        }
        content.addView(title)
        content.addView(privacyNote)

        val heatmap = AdaptiveHabitReportView(ctx).apply {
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
            .joinToString(" / ") { "「${it.label}」+${((it.sizeWeight - 1f) * 100f).roundToInt()}%" }
            .ifEmpty { "まだ大きな拡張はありません" }

        val metrics = listOf(
            "学習した総打鍵サンプル数" to "${s.totalSamples} 回",
            "誤字補正からの教師あり自動調整" to "${s.correctionSupervisedUpdates} 回",
            "直後削除（⌫）による誤入力除外" to "${s.backspaceRollbacks} 回",
            "機能キー誤爆ガードによる保護" to "${s.guardPreventedCount} 回",
            "平均フリック／キー傾き" to "${String.format("%.1f", s.avgFlickTiltDeg)}°",
            "自動拡張された上位キー" to topExpanded,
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
        return ScrollView(ctx).apply {
            setBackgroundColor(theme.fieldPalette.backgroundArgb)
            addView(content)
        }
    }

    override fun onDestroyView() {
        ResponsiveSettingsLayout.detach(contentContainer)
        contentContainer = null
        reportView = null
        super.onDestroyView()
    }
}
