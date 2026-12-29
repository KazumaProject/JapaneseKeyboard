package com.kazumaproject.adaptive_keyboard.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveHabitSummary
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge

/**
 * Visual card view for the Habit Report screen: draws the adapted Voronoi layout overlaid with
 * a privacy-safe tap density heatmap and per-key flick skew arrows.
 */
class AdaptiveHabitReportView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val renderer = AdaptiveKeyboardRenderer(context)
    var iconResolver: ((AdaptiveKeySpec) -> Int?)? = null
    var keyAppearance = AdaptiveKeyAppearance()
        set(value) {
            field = value
            invalidate()
        }
    private val heatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cellRect = RectF()

    private var profile: AdaptiveProfile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
    private var settings: AdaptiveSettings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY)
    private var theme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)

    fun bind(profile: AdaptiveProfile, settings: AdaptiveSettings, theme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)) {
        this.profile = profile
        this.settings = settings
        this.theme = theme
        renderer.invalidateCache()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        renderer.drawKeyboard(
            canvas = canvas,
            widthPx = width,
            heightPx = height,
            density = density,
            keys = keyAppearance.previewKeys(profile),
            layoutKind = profile.layoutKind,
            settings = settings,
            theme = theme,
            appearance = keyAppearance,
            labelResolver = { if (iconResolver != null) it.label else keyAppearance.previewLabel(context, profile.layoutKind, it) },
            iconResolver = iconResolver,
            subLabelsResolver = { key ->
                if (iconResolver != null) return@drawKeyboard null
                val entry = AdaptivePresets.TENKEY_KANA_MAP[key.id] ?: return@drawKeyboard null
                buildMap {
                    entry.left?.let { put(com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection.LEFT, it) }
                    entry.top?.let { put(com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection.TOP, it) }
                    entry.right?.let { put(com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection.RIGHT, it) }
                    entry.bottom?.let { put(com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection.BOTTOM, it) }
                }
            },
            forceFullVisual = true,
            showFlickAxesOverlay = iconResolver == null,
        )

        // Overlay 16x10 heatmap density bubbles
        val bins = profile.habitSummary.heatmapBins
        val maxVal = bins.maxOrNull() ?: 0
        if (maxVal > 0) {
            val cols = AdaptiveHabitSummary.HEATMAP_COLS
            val rows = AdaptiveHabitSummary.HEATMAP_ROWS
            val cellW = width.toFloat() / cols
            val cellH = height.toFloat() / rows
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val count = bins.getOrElse(r * cols + c) { 0 }
                    if (count <= 0) continue
                    val norm = (count.toFloat() / maxVal.toFloat()).coerceIn(0.08f, 1f)
                    val alpha = (norm * 150f).toInt().coerceIn(22, 165)
                    heatPaint.color = ColorUtils.setAlphaComponent(theme.accentColor, alpha)
                    val cx = (c + 0.5f) * cellW
                    val cy = (r + 0.5f) * cellH
                    val radius = (minOf(cellW, cellH) * (0.45f + norm * 0.45f))
                    cellRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
                    canvas.drawOval(cellRect, heatPaint)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        renderer.release()
        super.onDetachedFromWindow()
    }
}
