package com.kazumaproject.core.ui.delete_scrubber

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.kazumaproject.core.R
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Color palette used to draw the ruler scrubber overlay. */
data class DeleteScrubberThemeColors(
    @ColorInt val trackFill: Int,
    @ColorInt val trackStroke: Int,
    @ColorInt val tickMinor: Int,
    @ColorInt val tickMajor: Int,
    @ColorInt val sweptFill: Int,
    @ColorInt val sweptTick: Int,
    @ColorInt val thumbFill: Int,
    @ColorInt val thumbIconTint: Int,
    @ColorInt val thumbRingColor: Int,
    @ColorInt val edgeGlowColor: Int,
) {
    companion object {
        private const val DEFAULT_ACCENT_LIGHT = 0xFF1A73E8.toInt()
        private const val DEFAULT_ACCENT_DARK = 0xFF4C9AFF.toInt()

        fun resolveDefault(
            context: Context,
            isDark: Boolean,
            @ColorInt accentColor: Int? = null,
            @ColorInt trackBaseColor: Int? = null,
        ): DeleteScrubberThemeColors {
            val accent = accentColor ?: if (isDark) DEFAULT_ACCENT_DARK else DEFAULT_ACCENT_LIGHT
            val baseTrack = trackBaseColor ?: if (isDark) 0xFF2B2F36.toInt() else 0xFFD9DEE4.toInt()
            val stroke = if (isDark) {
                ColorUtils.setAlphaComponent(Color.WHITE, 46)
            } else {
                ColorUtils.setAlphaComponent(Color.BLACK, 38)
            }
            val neutralTick = if (isDark) 0xFFD0D6DE.toInt() else 0xFF5F6670.toInt()
            val onAccent = if (ColorUtils.calculateLuminance(accent) > 0.55) {
                0xFF111318.toInt()
            } else {
                Color.WHITE
            }
            return DeleteScrubberThemeColors(
                trackFill = baseTrack,
                trackStroke = stroke,
                tickMinor = ColorUtils.setAlphaComponent(neutralTick, 130),
                tickMajor = ColorUtils.setAlphaComponent(neutralTick, 215),
                sweptFill = ColorUtils.setAlphaComponent(accent, if (isDark) 78 else 64),
                sweptTick = accent,
                thumbFill = accent,
                thumbIconTint = onAccent,
                thumbRingColor = ColorUtils.setAlphaComponent(onAccent, 185),
                edgeGlowColor = ColorUtils.setAlphaComponent(accent, 115),
            )
        }
    }
}

/** Per-frame geometry and animation parameters rendered by [DeleteScrubberTrackDrawer]. */
data class DeleteScrubberDrawState(
    val fullTrackRect: RectF,
    val deleteKeyRect: RectF,
    val expandProgress: Float,
    val thumbLeftPx: Float,
    val thumbWidthPx: Float,
    val anchorSide: DeleteScrubberAnchorSide,
    val tickScrollOffsetPx: Float,
    val detentScale: Float,
    val autoScrollActive: Boolean,
)

/**
 * Stateless Canvas renderer for the delete-key ruler scrubber track.
 *
 * Reused by both keyboard `dispatchDraw` overlays and the settings animated preview card.
 */
class DeleteScrubberTrackDrawer(context: Context) {

    private val density = context.resources.displayMetrics.density
    private val cornerRadiusPx = 10f * density
    private val strokeWidthPx = max(1f, 1f * density)
    private val minorTickWidthPx = max(1.25f, 1.4f * density)
    private val majorTickWidthPx = max(1.5f, 1.8f * density)
    private val ringStrokeWidthPx = max(1.2f, 1.5f * density)
    private val iconSizePx = (22f * density).roundToInt()

    private val trackFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringStrokeWidthPx
    }
    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val trackRect = RectF()
    private val sweepRect = RectF()
    private val thumbRect = RectF()
    private val edgeGlowRect = RectF()
    private val clipPath = Path()

    private var cachedGlowLeft = Float.NaN
    private var cachedGlowRight = Float.NaN
    private var cachedGlowColor = 0
    private var cachedGlowSide: DeleteScrubberAnchorSide? = null

    private val backspaceDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.backspace_24px)?.mutate()

    fun draw(canvas: Canvas, state: DeleteScrubberDrawState, colors: DeleteScrubberThemeColors) {
        val progress = state.expandProgress.coerceIn(0f, 1f)
        if (progress <= 0.001f) return

        val full = state.fullTrackRect
        val del = state.deleteKeyRect
        if (full.width() <= 0f || full.height() <= 0f) return

        val currentLeft = DeleteScrubberMath.computeExpandedTrackLeft(
            anchorSide = state.anchorSide,
            fullLeft = full.left,
            fullRight = full.right,
            deleteLeft = del.left,
            deleteRight = del.right,
            expandProgress = progress,
        )
        val currentRight = DeleteScrubberMath.computeExpandedTrackRight(
            anchorSide = state.anchorSide,
            fullLeft = full.left,
            fullRight = full.right,
            deleteLeft = del.left,
            deleteRight = del.right,
            expandProgress = progress,
        )

        trackRect.set(currentLeft, full.top, currentRight, full.bottom)
        val radius = min(cornerRadiusPx, trackRect.height() * 0.5f)
        val alphaMultiplier = (progress * 1.15f).coerceIn(0f, 1f)

        // Track fill clipped to expanding bounds
        trackFillPaint.color = scaleAlpha(colors.trackFill, alphaMultiplier)
        val saveCount = canvas.save()
        canvas.drawRoundRect(trackRect, radius, radius, trackFillPaint)

        // Clip interior details to the rounded track
        clipPath.reset()
        clipPath.addRoundRect(trackRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Compute thumb geometry inside full track
        val clampedThumbWidth = min(state.thumbWidthPx, max(1f, full.width()))
        val thumbLeft = state.thumbLeftPx.coerceIn(full.left, max(full.left, full.right - clampedThumbWidth))
        val thumbRight = thumbLeft + clampedThumbWidth
        val thumbCenterX = (thumbLeft + thumbRight) * 0.5f

        // Swept highlight between thumb center and anchored edge
        sweepRect.set(
            if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) thumbCenterX else trackRect.left,
            trackRect.top,
            if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) trackRect.right else thumbCenterX,
            trackRect.bottom,
        )
        if (sweepRect.width() > 0f) {
            sweepPaint.color = scaleAlpha(colors.sweptFill, alphaMultiplier)
            canvas.drawRect(sweepRect, sweepPaint)
        }

        // Edge auto-scroll glow on the far edge
        if (state.autoScrollActive && progress > 0.6f) {
            val glowWidth = min(32f * density, trackRect.width() * 0.25f)
            val gl = if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) trackRect.left else trackRect.right - glowWidth
            val gr = if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) trackRect.left + glowWidth else trackRect.right
            edgeGlowRect.set(gl, trackRect.top, gr, trackRect.bottom)
            if (cachedGlowLeft != gl || cachedGlowRight != gr || cachedGlowColor != colors.edgeGlowColor || cachedGlowSide != state.anchorSide) {
                edgeGlowPaint.shader = LinearGradient(
                    if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) gl else gr,
                    0f,
                    if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) gr else gl,
                    0f,
                    colors.edgeGlowColor,
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
                cachedGlowLeft = gl
                cachedGlowRight = gr
                cachedGlowColor = colors.edgeGlowColor
                cachedGlowSide = state.anchorSide
            }
            canvas.drawRect(edgeGlowRect, edgeGlowPaint)
        }

        // Ruler ticks (tall tick every 4th mark)
        val trackWidth = full.width()
        val spacing = (trackWidth / 22f).coerceIn(10f * density, 20f * density)
        val count = floor(trackWidth / spacing).toInt() + 4
        val direction = if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) -1f else 1f
        val baseX = if (state.anchorSide == DeleteScrubberAnchorSide.RIGHT) {
            full.right - min(clampedThumbWidth * 0.5f, 24f * density)
        } else {
            full.left + min(clampedThumbWidth * 0.5f, 24f * density)
        }
        val offsetMod = ((state.tickScrollOffsetPx % spacing) + spacing) % spacing
        val centerY = trackRect.centerY()

        for (i in -2 until count) {
            val x = baseX + direction * (i * spacing) - direction * offsetMod
            if (x < trackRect.left - majorTickWidthPx || x > trackRect.right + majorTickWidthPx) continue
            val virtualIdx = i - floor(state.tickScrollOffsetPx / spacing).toInt()
            val isMajor = (((virtualIdx % 4) + 4) % 4) == 0
            val halfH = trackRect.height() * (if (isMajor) 0.25f else 0.11f)
            val halfW = (if (isMajor) majorTickWidthPx else minorTickWidthPx) * 0.5f
            val isSwept = when (state.anchorSide) {
                DeleteScrubberAnchorSide.RIGHT -> x >= thumbCenterX
                DeleteScrubberAnchorSide.LEFT -> x <= thumbCenterX
            }
            val baseColor = when {
                isSwept -> colors.sweptTick
                isMajor -> colors.tickMajor
                else -> colors.tickMinor
            }
            tickPaint.color = scaleAlpha(baseColor, alphaMultiplier)
            canvas.drawRoundRect(
                x - halfW,
                centerY - halfH,
                x + halfW,
                centerY + halfH,
                halfW,
                halfW,
                tickPaint,
            )
        }

        canvas.restoreToCount(saveCount)

        // Track outer stroke
        trackStrokePaint.color = scaleAlpha(colors.trackStroke, alphaMultiplier)
        canvas.drawRoundRect(trackRect, radius, radius, trackStrokePaint)

        // Active thumb handle (drawn outside clip so detent scale & subtle shadow stay crisp)
        val thumbTop = full.top
        val thumbBottom = full.bottom
        thumbRect.set(thumbLeft, thumbTop, thumbRight, thumbBottom)
        val scale = state.detentScale.coerceIn(0.95f, 1.12f)
        val thumbSave = canvas.save()
        if (scale != 1f) {
            canvas.scale(scale, scale, thumbRect.centerX(), thumbRect.centerY())
        }

        // Subtle shadow behind thumb
        val shadowOffset = 1.5f * density
        thumbShadowPaint.color = ColorUtils.setAlphaComponent(Color.BLACK, (42f * alphaMultiplier).roundToInt())
        canvas.drawRoundRect(
            thumbRect.left,
            thumbRect.top + shadowOffset,
            thumbRect.right,
            thumbRect.bottom + shadowOffset,
            radius,
            radius,
            thumbShadowPaint,
        )

        thumbPaint.color = scaleAlpha(colors.thumbFill, alphaMultiplier)
        canvas.drawRoundRect(thumbRect, radius, radius, thumbPaint)

        // Concentric touch ring outline
        val ringRadius = min(thumbRect.width(), thumbRect.height()) * 0.40f
        thumbRingPaint.color = scaleAlpha(colors.thumbRingColor, alphaMultiplier)
        canvas.drawCircle(thumbRect.centerX(), thumbRect.centerY(), ringRadius, thumbRingPaint)

        // Backspace icon
        backspaceDrawable?.let { icon ->
            val iconHalf = min(iconSizePx, (min(thumbRect.width(), thumbRect.height()) * 0.56f).roundToInt()) / 2
            val cx = thumbRect.centerX().roundToInt()
            val cy = thumbRect.centerY().roundToInt()
            icon.setBounds(cx - iconHalf, cy - iconHalf, cx + iconHalf, cy + iconHalf)
            icon.setTint(scaleAlpha(colors.thumbIconTint, alphaMultiplier))
            icon.draw(canvas)
        }

        canvas.restoreToCount(thumbSave)
    }

    private fun scaleAlpha(@ColorInt color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(color, alpha)
    }
}
