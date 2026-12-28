package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberAnchorSide
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberDrawState
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberThemeColors
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberTrackDrawer
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Side-by-side animated comparison preview comparing Classic (continuous repeat delete) and
 * New (delete-key long-press ruler scrubber). Uses the real [DeleteScrubberTrackDrawer] from `:core`
 * so the settings preview faithfully matches keyboard rendering.
 */
class DeleteLongPressPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    var onModeSelected: ((useScrubber: Boolean) -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val classicCard: MaterialCardView
    private val scrubberCard: MaterialCardView
    private val classicBadge: TextView
    private val scrubberBadge: TextView
    private val classicCanvasView: MiniDeleteDemoCanvasView
    private val scrubberCanvasView: MiniDeleteDemoCanvasView

    private var useScrubberSelected: Boolean = false
    private var loopAnimator: ValueAnimator? = null
    private var animPhase: Float = 0.42f

    @ColorInt private val primaryColor: Int
    @ColorInt private val onPrimaryColor: Int
    @ColorInt private val surfaceColor: Int
    @ColorInt private val surfaceVariantColor: Int
    @ColorInt private val outlineColor: Int
    @ColorInt private val onSurfaceColor: Int
    @ColorInt private val onSurfaceVariantColor: Int
    @ColorInt private val errorColor: Int
    private val isDark: Boolean

    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        primaryColor = MaterialColors.getColor(
            this,
            androidx.appcompat.R.attr.colorPrimary,
            if (isDark) 0xFF4C9AFF.toInt() else 0xFF1A73E8.toInt(),
        )
        onPrimaryColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnPrimary,
            if (ColorUtils.calculateLuminance(primaryColor) > 0.55) 0xFF111318.toInt() else Color.WHITE,
        )
        surfaceColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            if (isDark) 0xFF1E2128.toInt() else 0xFFF7F8FA.toInt(),
        )
        surfaceVariantColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            if (isDark) 0xFF2B303A.toInt() else 0xFFE6EAF0.toInt(),
        )
        outlineColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOutlineVariant,
            if (isDark) 0xFF3E4451.toInt() else 0xFFC8CFD8.toInt(),
        )
        onSurfaceColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface,
            if (isDark) 0xFFF3F4F6.toInt() else 0xFF111827.toInt(),
        )
        onSurfaceVariantColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            if (isDark) 0xFF9CA3AF.toInt() else 0xFF6B7280.toInt(),
        )
        errorColor = if (isDark) 0xFFEF5350.toInt() else 0xFFDC2626.toInt()

        val palette = DemoPalette(
            isDark = isDark,
            primary = primaryColor,
            onPrimary = onPrimaryColor,
            surface = surfaceColor,
            trackBase = surfaceVariantColor,
            outline = outlineColor,
            text = onSurfaceColor,
            mutedText = onSurfaceVariantColor,
            error = errorColor,
        )

        val classicBuilt = buildModeCard(
            title = context.getString(R.string.delete_key_long_press_preview_classic_title),
            caption = context.getString(R.string.delete_key_long_press_preview_classic_caption),
            isScrubber = false,
            palette = palette,
        )
        classicCard = classicBuilt.card
        classicBadge = classicBuilt.badge
        classicCanvasView = classicBuilt.canvasView

        val scrubberBuilt = buildModeCard(
            title = context.getString(R.string.delete_key_long_press_preview_scrubber_title),
            caption = context.getString(R.string.delete_key_long_press_preview_scrubber_caption),
            isScrubber = true,
            palette = palette,
        )
        scrubberCard = scrubberBuilt.card
        scrubberBadge = scrubberBuilt.badge
        scrubberCanvasView = scrubberBuilt.canvasView

        val gap = (10f * density).roundToInt()
        addView(
            classicCard,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap / 2 },
        )
        addView(
            scrubberCard,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap / 2 },
        )

        classicCard.setOnClickListener {
            if (useScrubberSelected) {
                setSelectedMode(false)
                onModeSelected?.invoke(false)
            }
        }
        scrubberCard.setOnClickListener {
            if (!useScrubberSelected) {
                setSelectedMode(true)
                onModeSelected?.invoke(true)
            }
        }

        setSelectedMode(false)
    }

    fun setSelectedMode(useScrubber: Boolean) {
        useScrubberSelected = useScrubber
        applySelectionStyle(classicCard, classicBadge, selected = !useScrubber)
        applySelectionStyle(scrubberCard, scrubberBadge, selected = useScrubber)
        classicCard.contentDescription = context.getString(R.string.delete_key_long_press_preview_classic_title)
        scrubberCard.contentDescription = context.getString(R.string.delete_key_long_press_preview_scrubber_title)
        classicCard.isSelected = !useScrubber
        scrubberCard.isSelected = useScrubber
    }

    fun getSelectedMode(): Boolean = useScrubberSelected

    private fun applySelectionStyle(
        card: MaterialCardView,
        badge: TextView,
        selected: Boolean,
    ) {
        card.strokeWidth = (if (selected) 2f else 1f).let { (it * density).roundToInt().coerceAtLeast(1) }
        card.strokeColor = if (selected) primaryColor else outlineColor
        card.setCardBackgroundColor(
            if (selected) ColorUtils.blendARGB(surfaceColor, primaryColor, if (isDark) 0.14f else 0.06f)
            else surfaceColor,
        )
        badge.visibility = if (selected) View.VISIBLE else View.INVISIBLE
    }

    private data class BuiltCard(
        val card: MaterialCardView,
        val badge: TextView,
        val canvasView: MiniDeleteDemoCanvasView,
    )

    private fun buildModeCard(
        title: String,
        caption: String,
        isScrubber: Boolean,
        palette: DemoPalette,
    ): BuiltCard {
        val card = MaterialCardView(context).apply {
            radius = 14f * density
            cardElevation = 0f
            isClickable = true
            isFocusable = true
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primaryColor, 32))
        }
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (10f * density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(context).apply {
            text = title
            setTextColor(onSurfaceColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (4f * density).roundToInt()
            }
        }
        val badgeBg = GradientDrawable().apply {
            cornerRadius = 99f * density
            setColor(primaryColor)
        }
        val badge = TextView(context).apply {
            text = context.getString(R.string.delete_key_long_press_preview_selected_badge)
            background = badgeBg
            setTextColor(onPrimaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            val bh = (6f * density).roundToInt()
            val bv = (2f * density).roundToInt()
            setPadding(bh, bv, bh, bv)
            includeFontPadding = false
            maxLines = 1
        }
        header.addView(titleView)
        header.addView(badge)

        val demoView = MiniDeleteDemoCanvasView(context, isScrubber, palette).apply {
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (92f * density).roundToInt(),
            ).apply {
                topMargin = (8f * density).roundToInt()
                bottomMargin = (6f * density).roundToInt()
            }
        }

        val captionView = TextView(context).apply {
            text = caption
            setTextColor(onSurfaceVariantColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 2
            minLines = 2
        }

        inner.addView(header)
        inner.addView(demoView)
        inner.addView(captionView)
        card.addView(inner)
        return BuiltCard(card, badge, demoView)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationPlayback()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationPlayback()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationPlayback()
    }

    private fun updateAnimationPlayback() {
        val shouldRun = isAttachedToWindow &&
            visibility == View.VISIBLE &&
            windowVisibility == View.VISIBLE &&
            ValueAnimator.areAnimatorsEnabled()
        if (shouldRun) {
            startAnimation()
        } else {
            stopAnimation()
            classicCanvasView.setPhase(0.50f)
            scrubberCanvasView.setPhase(0.48f)
        }
    }

    private fun startAnimation() {
        if (loopAnimator?.isRunning == true) return
        loopAnimator?.cancel()
        loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                animPhase = anim.animatedValue as Float
                classicCanvasView.setPhase(animPhase)
                scrubberCanvasView.setPhase(animPhase)
            }
            start()
        }
    }

    private fun stopAnimation() {
        loopAnimator?.cancel()
        loopAnimator = null
    }

    @VisibleForTesting
    internal fun isAnimationRunningForTest(): Boolean = loopAnimator?.isRunning == true

    private data class DemoPalette(
        val isDark: Boolean,
        @ColorInt val primary: Int,
        @ColorInt val onPrimary: Int,
        @ColorInt val surface: Int,
        @ColorInt val trackBase: Int,
        @ColorInt val outline: Int,
        @ColorInt val text: Int,
        @ColorInt val mutedText: Int,
        @ColorInt val error: Int,
    )

    private class MiniDeleteDemoCanvasView(
        context: Context,
        private val isScrubber: Boolean,
        private val palette: DemoPalette,
    ) : View(context) {

        private val density = context.resources.displayMetrics.density
        private val drawer = if (isScrubber) DeleteScrubberTrackDrawer(context) else null
        private val scrubberColors = DeleteScrubberThemeColors.resolveDefault(
            context = context,
            isDark = palette.isDark,
            accentColor = palette.primary,
            trackBaseColor = palette.trackBase,
        )
        private val backspaceIcon: Drawable? =
            ContextCompat.getDrawable(context, CoreR.drawable.backspace_24px)?.mutate()

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * density
        }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9.5f * density
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        private val strikePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.error
            strokeWidth = max(1.2f, 1.5f * density)
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()
        private val fullTrackRect = RectF()
        private val delRect = RectF()

        private var phase: Float = 0.45f
        private val sample = "駅前のカフェで"

        fun setPhase(p: Float) {
            phase = p.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val pad = 2f * density
            // 1) Mini editor pill at top
            val pillH = 26f * density
            rect.set(pad, pad, w - pad, pad + pillH)
            paint.style = Paint.Style.FILL
            paint.color = if (palette.isDark) 0xFF14171D.toInt() else Color.WHITE
            canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, 0.9f * density)
            paint.color = palette.outline
            canvas.drawRoundRect(rect, pillH * 0.5f, pillH * 0.5f, paint)
            paint.style = Paint.Style.FILL

            // 2) Keyboard row area at bottom
            val rowH = 30f * density
            val rowTop = h - rowH - pad
            val rowBottom = h - pad
            val trackLeft = pad
            val trackRight = w - pad
            val delW = min(38f * density, (trackRight - trackLeft) * 0.25f)
            delRect.set(trackRight - delW, rowTop, trackRight, rowBottom)
            fullTrackRect.set(trackLeft, rowTop, trackRight, rowBottom)

            if (isScrubber) {
                drawScrubberDemo(canvas, pad, pillH, rowTop, rowBottom, trackLeft, trackRight, delW)
            } else {
                drawClassicDemo(canvas, pad, pillH, rowTop, rowBottom, trackLeft, trackRight, delW)
            }
        }

        private fun drawClassicDemo(
            canvas: Canvas,
            pad: Float,
            pillH: Float,
            rowTop: Float,
            rowBottom: Float,
            trackLeft: Float,
            trackRight: Float,
            delW: Float,
        ) {
            val deleteCount = when {
                phase < 0.14f -> 0
                phase < 0.72f -> (((phase - 0.14f) / 0.58f) * 5f).toInt().coerceIn(0, 4)
                phase < 0.88f -> 4
                else -> 0
            }
            val shown = sample.take(sample.length - deleteCount)
            drawTextAndCaret(canvas, pad + 8f * density, pad + pillH * 0.5f, shown, pending = "")

            // Mini status hint strip
            val midY = (pad + pillH + rowTop) * 0.5f
            textPaint.color = palette.mutedText
            textPaint.textSize = 9.5f * density
            val isJapanese = resources.configuration.locales.get(0)?.language == "ja"
            val label = when {
                deleteCount > 0 && isJapanese -> "−${deleteCount}文字（連続削除）"
                deleteCount > 0 -> "−${deleteCount} (repeat)"
                isJapanese -> "長押しで連続削除"
                else -> "Hold to repeat"
            }
            canvas.drawText(label, pad + 4f * density, midY + 3f * density, textPaint)
            textPaint.textSize = 11f * density

            // Draw sibling mini keys
            val keyGap = 4f * density
            val keysRight = delRect.left - keyGap
            val keyCount = 4
            val keyW = (keysRight - trackLeft - keyGap * (keyCount - 1)) / keyCount
            for (i in 0 until keyCount) {
                val kl = trackLeft + i * (keyW + keyGap)
                rect.set(kl, rowTop, kl + keyW, rowBottom)
                paint.color = palette.surface
                canvas.drawRoundRect(rect, 6f * density, 6f * density, paint)
                paint.style = Paint.Style.STROKE
                paint.color = palette.outline
                canvas.drawRoundRect(rect, 6f * density, 6f * density, paint)
                paint.style = Paint.Style.FILL
            }

            // Delete key (pressed highlight while deleting)
            val held = phase in 0.12f..0.80f
            paint.color = if (held) ColorUtils.blendARGB(palette.trackBase, palette.primary, 0.28f) else palette.trackBase
            canvas.drawRoundRect(delRect, 7f * density, 7f * density, paint)
            drawBackspaceIcon(canvas, delRect, if (held) palette.primary else palette.text)
            if (held) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                paint.color = ColorUtils.setAlphaComponent(palette.primary, 165)
                canvas.drawCircle(delRect.centerX(), delRect.centerY(), delW * 0.38f, paint)
                paint.style = Paint.Style.FILL
            }
        }

        private fun drawScrubberDemo(
            canvas: Canvas,
            pad: Float,
            pillH: Float,
            rowTop: Float,
            rowBottom: Float,
            trackLeft: Float,
            trackRight: Float,
            delW: Float,
        ) {
            val expand: Float
            val scrubFrac: Float
            val committed: Boolean
            when {
                phase < 0.10f -> {
                    expand = 0f; scrubFrac = 0f; committed = false
                }
                phase < 0.22f -> {
                    expand = ((phase - 0.10f) / 0.12f).coerceIn(0f, 1f)
                    scrubFrac = 0f; committed = false
                }
                phase < 0.50f -> {
                    expand = 1f
                    scrubFrac = ((phase - 0.22f) / 0.28f).coerceIn(0f, 1f) * 0.72f
                    committed = false
                }
                phase < 0.66f -> {
                    expand = 1f
                    scrubFrac = 0.72f - ((phase - 0.50f) / 0.16f) * 0.22f
                    committed = false
                }
                phase < 0.78f -> {
                    expand = 1f; scrubFrac = 0.50f; committed = false
                }
                phase < 0.90f -> {
                    expand = 1f - ((phase - 0.78f) / 0.12f).coerceIn(0f, 1f)
                    scrubFrac = 0f; committed = true
                }
                else -> {
                    expand = 0f; scrubFrac = 0f; committed = true
                }
            }

            val pendingCount = if (committed) 0 else (scrubFrac * 6f).roundToInt().coerceIn(0, 4)
            val kept = if (committed) sample.take(sample.length - 3) else sample.take(sample.length - pendingCount)
            val pending = if (committed) "" else sample.takeLast(pendingCount)
            drawTextAndCaret(canvas, pad + 8f * density, pad + pillH * 0.5f, kept, pending)

            // Mini IME preview bar between pill and row while scrubbing
            val barTop = pad + pillH + 4f * density
            val barBottom = rowTop - 4f * density
            if (!committed && expand > 0.4f && pendingCount > 0) {
                rect.set(trackLeft, barTop, trackRight, barBottom)
                paint.color = palette.trackBase
                canvas.drawRoundRect(rect, 5f * density, 5f * density, paint)
                val badgeText = "−${pendingCount}"
                val badgeW = max(22f * density, badgeTextPaint.measureText(badgeText) + 10f * density)
                rect.set(trackLeft + 2f * density, barTop + 2f * density, trackLeft + 2f * density + badgeW, barBottom - 2f * density)
                paint.color = palette.error
                canvas.drawRoundRect(rect, 4f * density, 4f * density, paint)
                badgeTextPaint.color = Color.WHITE
                canvas.drawText(
                    badgeText,
                    rect.centerX(),
                    rect.centerY() + 3.5f * density,
                    badgeTextPaint,
                )
                val pStart = trackLeft + badgeW + 6f * density
                textPaint.textSize = 9.5f * density
                textPaint.color = palette.mutedText
                val baseY = (barTop + barBottom) * 0.5f + 3.5f * density
                canvas.drawText(pending, pStart, baseY, textPaint)
                val pw = textPaint.measureText(pending)
                canvas.drawLine(pStart, baseY - 3.5f * density, pStart + pw, baseY - 3.5f * density, strikePaint)
                textPaint.textSize = 11f * density
            }

            // Fade sibling mini keys out while track expands
            val keyAlpha = ((1f - expand) * 255f).roundToInt().coerceIn(0, 255)
            if (keyAlpha > 5) {
                val keyGap = 4f * density
                val keysRight = delRect.left - keyGap
                val keyCount = 4
                val keyW = (keysRight - trackLeft - keyGap * (keyCount - 1)) / keyCount
                for (i in 0 until keyCount) {
                    val kl = trackLeft + i * (keyW + keyGap)
                    rect.set(kl, rowTop, kl + keyW, rowBottom)
                    paint.color = ColorUtils.setAlphaComponent(palette.surface, keyAlpha)
                    canvas.drawRoundRect(rect, 6f * density, 6f * density, paint)
                    paint.style = Paint.Style.STROKE
                    paint.color = ColorUtils.setAlphaComponent(palette.outline, keyAlpha)
                    canvas.drawRoundRect(rect, 6f * density, 6f * density, paint)
                    paint.style = Paint.Style.FILL
                }
            }

            if (expand <= 0.01f) {
                paint.color = palette.trackBase
                canvas.drawRoundRect(delRect, 7f * density, 7f * density, paint)
                drawBackspaceIcon(canvas, delRect, palette.text)
            } else {
                val travel = max(0f, fullTrackRect.width() - delW)
                val thumbLeft = (fullTrackRect.right - delW) - travel * scrubFrac
                drawer?.draw(
                    canvas = canvas,
                    state = DeleteScrubberDrawState(
                        fullTrackRect = fullTrackRect,
                        deleteKeyRect = delRect,
                        expandProgress = expand,
                        thumbLeftPx = thumbLeft,
                        thumbWidthPx = delW,
                        anchorSide = DeleteScrubberAnchorSide.RIGHT,
                        tickScrollOffsetPx = 0f,
                        detentScale = 1f,
                        autoScrollActive = false,
                    ),
                    colors = scrubberColors,
                )
            }
        }

        private fun drawTextAndCaret(
            canvas: Canvas,
            startX: Float,
            centerY: Float,
            kept: String,
            pending: String,
        ) {
            val fm = textPaint.fontMetrics
            val baseline = centerY - (fm.ascent + fm.descent) * 0.5f
            textPaint.color = palette.text
            canvas.drawText(kept, startX, baseline, textPaint)
            val keptW = textPaint.measureText(kept)
            if (pending.isNotEmpty()) {
                val selW = textPaint.measureText(pending)
                paint.color = ColorUtils.setAlphaComponent(palette.primary, 65)
                rect.set(
                    startX + keptW,
                    centerY - 8f * density,
                    startX + keptW + selW,
                    centerY + 8f * density,
                )
                canvas.drawRoundRect(rect, 3f * density, 3f * density, paint)
                textPaint.color = palette.text
                canvas.drawText(pending, startX + keptW, baseline, textPaint)
            } else {
                paint.color = palette.primary
                canvas.drawRect(
                    startX + keptW,
                    centerY - 7.5f * density,
                    startX + keptW + 1.6f * density,
                    centerY + 7.5f * density,
                    paint,
                )
            }
        }

        private fun drawBackspaceIcon(canvas: Canvas, bounds: RectF, @ColorInt tint: Int) {
            backspaceIcon?.let { icon ->
                val half = (min(bounds.width(), bounds.height()) * 0.28f).roundToInt()
                val cx = bounds.centerX().roundToInt()
                val cy = bounds.centerY().roundToInt()
                icon.setBounds(cx - half, cy - half, cx + half, cy + half)
                icon.setTint(tint)
                icon.draw(canvas)
            }
        }
    }
}
