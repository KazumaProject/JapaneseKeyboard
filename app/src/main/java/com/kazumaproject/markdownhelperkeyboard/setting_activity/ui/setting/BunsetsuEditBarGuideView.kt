package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuEditBarGuideBinding
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * Interactive animated guide illustrating how sliding a segment boundary shifts
 * a kana character into the neighboring segment and triggers re-conversion.
 * Never reads or writes IME preferences.
 */
class BunsetsuEditBarGuideView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {

    private lateinit var binding: ViewBunsetsuEditBarGuideBinding
    private lateinit var stageView: SlideDemoStageView

    private var progress: Float = 0f
    private var manualTarget: Float? = null
    private var animation: Animator? = null
    private var demoPending: Boolean = true
    private val visibleArea = Rect()

    private val startDemo = object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (getLocalVisibleRect(visibleArea) &&
                visibleArea.top <= binding.demoStage.top &&
                visibleArea.bottom >= height - paddingBottom
            ) {
                removeStartDemoListener()
                demoPending = false
                playAutoDemo()
            }
            return true
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = ViewBunsetsuEditBarGuideBinding.bind(this)
        stageView = SlideDemoStageView(context)
        binding.demoStage.addView(
            stageView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(112)),
        )
        binding.btnBefore.setOnClickListener { animateTo(0f) }
        binding.btnSlideLeft.setOnClickListener { animateTo(1f) }
        render(0f)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeStartDemoListener()
        if (!isVisible) {
            cancelActiveAnimation()
            render(manualTarget ?: if (progress >= 0.5f) 1f else 0f)
        } else {
            updateButtons()
            if (demoPending && animationsEnabled() &&
                context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true
            ) {
                viewTreeObserver.addOnPreDrawListener(startDemo)
            }
        }
    }

    override fun onDetachedFromWindow() {
        removeStartDemoListener()
        cancelActiveAnimation()
        super.onDetachedFromWindow()
    }

    private fun removeStartDemoListener() {
        val observer = viewTreeObserver
        if (observer.isAlive) {
            observer.removeOnPreDrawListener(startDemo)
        }
    }

    private fun cancelActiveAnimation() {
        animation?.let { running ->
            if (running is AnimatorSet) {
                running.childAnimations.forEach { child ->
                    child.removeAllListeners()
                    if (child is ValueAnimator) {
                        child.removeAllUpdateListeners()
                    }
                }
            }
            running.cancel()
            running.removeAllListeners()
            if (running is ValueAnimator) {
                running.removeAllUpdateListeners()
            }
        }
        animation = null
        binding.btnBefore.scaleX = 1f
        binding.btnBefore.scaleY = 1f
        binding.btnSlideLeft.scaleX = 1f
        binding.btnSlideLeft.scaleY = 1f
    }

    private fun playAutoDemo() {
        cancelActiveAnimation()
        val slideLeft = buildSlideAnimator(from = 0f, to = 1f, durationMs = 900L).apply {
            startDelay = 900L
        }
        val slideBack = buildSlideAnimator(from = 1f, to = 0f, durationMs = 700L).apply {
            startDelay = 1600L
        }
        animation = AnimatorSet().apply {
            playSequentially(slideLeft, slideBack)
            start()
        }
    }

    private fun animateTo(target: Float) {
        demoPending = false
        removeStartDemoListener()
        cancelActiveAnimation()
        manualTarget = target
        if (animationsEnabled()) {
            animation = buildSlideAnimator(from = progress, to = target, durationMs = 460L).apply {
                start()
            }
        } else {
            render(target)
        }
    }

    private fun buildSlideAnimator(from: Float, to: Float, durationMs: Long): ValueAnimator {
        val button = if (to >= 0.5f) binding.btnSlideLeft else binding.btnBefore
        return ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val scale = 0.94f + 0.06f * abs(2f * anim.animatedFraction - 1f)
                button.scaleX = scale
                button.scaleY = scale
                render(anim.animatedValue as Float)
            }
            doOnEnd {
                button.scaleX = 1f
                button.scaleY = 1f
            }
        }
    }

    private fun render(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        progress = clamped
        val shifted = clamped >= 0.5f
        updateButtons()
        val captionRes = if (shifted) {
            R.string.bunsetsu_edit_bar_guide_caption_after
        } else {
            R.string.bunsetsu_edit_bar_guide_caption_before
        }
        val captionText = context.getString(captionRes)
        binding.demoCaption.text = captionText
        contentDescription = context.getString(R.string.bunsetsu_edit_bar_guide_a11y, captionText)
        stageView.progress = clamped
        stageView.invalidate()
    }

    private fun updateButtons() {
        binding.btnBefore.isEnabled = progress >= 0.5f
        binding.btnSlideLeft.isEnabled = progress < 0.5f
    }

    private fun animationsEnabled(): Boolean = if (Build.VERSION.SDK_INT >= 26) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density

    private inner class SlideDemoStageView(context: Context) : View(context) {
        var progress: Float = 0f

        private val surfaceColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorSurfaceContainerHighest,
        )
        private val outlineColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorOutlineVariant,
        )
        private val primaryColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, androidx.appcompat.R.attr.colorPrimary,
        )
        private val primaryContainerColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorPrimaryContainer,
        )
        private val onPrimaryContainerColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorOnPrimaryContainer,
        )
        private val onSurfaceColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorOnSurface,
        )
        private val onSurfaceVariantColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorOnSurfaceVariant,
        )
        private val tertiaryContainerColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorTertiaryContainer,
        )
        private val onTertiaryContainerColor = MaterialColors.getColor(
            this@BunsetsuEditBarGuideView, MaterialR.attr.colorOnTertiaryContainer,
        )

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 15f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }
        private val rubyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 9.5f * resources.displayMetrics.scaledDensity
        }
        private val kanaCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 11.5f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }

        private val bandRect = RectF()
        private val cellRect = RectF()
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var dragStartX = 0f
        private var dragStartY = 0f
        private var dragStartProgress = 0f
        private var dragging = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val sidePad = dpF(4f)
            val bandTop = h - dpF(62f)
            val bandBottom = h - dpF(12f)
            val bandLeft = sidePad
            val bandRight = w - sidePad
            val bandW = (bandRight - bandLeft).coerceAtLeast(1f)
            val radius = dpF(16f)

            // Draw floating kana preview strip above the segment bar while sliding.
            val bubbleAlpha = ((1f - abs(progress * 2f - 1f)) * 1.4f).coerceIn(0.38f, 1f)
            drawPreviewStrip(canvas, bandLeft, bandW, bandTop - dpF(10f), bubbleAlpha)

            // Outer connected pill band.
            bandRect.set(bandLeft, bandTop, bandRight, bandBottom)
            fillPaint.color = surfaceColor
            canvas.drawRoundRect(bandRect, radius, radius, fillPaint)
            strokePaint.color = outlineColor
            strokePaint.strokeWidth = dpF(1f)
            canvas.drawRoundRect(bandRect, radius, radius, strokePaint)

            val shifted = progress >= 0.5f
            val weight0 = 0.38f + (0.31f - 0.38f) * progress
            val weight1 = 0.38f + (0.45f - 0.38f) * progress
            val boundaryX = bandLeft + bandW * weight0
            val boundary2X = bandLeft + bandW * (weight0 + weight1)

            // Highlight middle segment once the moved character transforms it.
            val midHighlightAlpha = if (shifted) 1f else 0.25f
            cellRect.set(boundaryX + dpF(2f), bandTop + dpF(2f), boundary2X - dpF(2f), bandBottom - dpF(2f))
            fillPaint.color = ColorUtils.setAlphaComponent(
                primaryContainerColor,
                (255 * midHighlightAlpha).roundToInt(),
            )
            canvas.drawRoundRect(cellRect, dpF(12f), dpF(12f), fillPaint)

            val seg0Surface = if (shifted) "ここで" else "ここでは"
            val seg0Ruby = ""
            val seg1Surface = if (shifted) "履物を" else "着物を"
            val seg1Ruby = if (shifted) "はきものを" else "きものを"
            val seg2Surface = "脱ぐ"
            val seg2Ruby = "ぬぐ"

            val centerY = (bandTop + bandBottom) * 0.5f
            drawSegmentText(
                canvas, seg0Surface, seg0Ruby,
                (bandLeft + boundaryX) * 0.5f, centerY,
                onSurfaceColor, onSurfaceVariantColor,
            )
            drawSegmentText(
                canvas, seg1Surface, seg1Ruby,
                (boundaryX + boundary2X) * 0.5f, centerY,
                if (shifted) onPrimaryContainerColor else onSurfaceColor,
                if (shifted) onPrimaryContainerColor else onSurfaceVariantColor,
            )
            drawSegmentText(
                canvas, seg2Surface, seg2Ruby,
                (boundary2X + bandRight) * 0.5f, centerY,
                onSurfaceColor, onSurfaceVariantColor,
            )

            // Static hairline divider between segment 1 and segment 2.
            strokePaint.color = outlineColor
            strokePaint.strokeWidth = dpF(1f)
            canvas.drawLine(boundary2X, bandTop + dpF(10f), boundary2X, bandBottom - dpF(10f), strokePaint)

            // Draggable primary handle between segment 0 and segment 1.
            fillPaint.color = primaryColor
            val handleW = dpF(4f)
            val handleH = dpF(34f)
            cellRect.set(boundaryX - handleW * 0.5f, centerY - handleH * 0.5f, boundaryX + handleW * 0.5f, centerY + handleH * 0.5f)
            canvas.drawRoundRect(cellRect, dpF(2f), dpF(2f), fillPaint)

            // Subtle thumb circle indicator anchored on the boundary handle.
            val knobRadius = dpF(8f)
            val knobY = bandBottom - dpF(4f)
            fillPaint.color = ColorUtils.setAlphaComponent(primaryColor, 55)
            canvas.drawCircle(boundaryX, knobY, knobRadius * 1.45f, fillPaint)
            fillPaint.color = primaryColor
            canvas.drawCircle(boundaryX, knobY, knobRadius * 0.72f, fillPaint)
        }

        private fun drawPreviewStrip(
            canvas: Canvas,
            left: Float,
            width: Float,
            bottom: Float,
            alpha: Float,
        ) {
            val kana = arrayOf("こ", "こ", "で", "は", "き", "も", "の", "を")
            val cellCount = kana.size
            val cellW = min(dpF(26f), (width - dpF(16f)) / cellCount)
            val cellH = dpF(26f)
            val stripW = cellW * cellCount + dpF(12f)
            val stripLeft = left + (width - stripW) * 0.5f
            val stripTop = bottom - cellH - dpF(6f)
            val alphaInt = (alpha * 255).roundToInt().coerceIn(0, 255)

            cellRect.set(stripLeft, stripTop, stripLeft + stripW, bottom)
            fillPaint.color = ColorUtils.setAlphaComponent(surfaceColor, alphaInt)
            canvas.drawRoundRect(cellRect, dpF(10f), dpF(10f), fillPaint)
            strokePaint.color = ColorUtils.setAlphaComponent(outlineColor, alphaInt)
            strokePaint.strokeWidth = dpF(1f)
            canvas.drawRoundRect(cellRect, dpF(10f), dpF(10f), strokePaint)

            val textCenterY = stripTop + (cellH + dpF(6f)) * 0.5f -
                (kanaCellPaint.descent() + kanaCellPaint.ascent()) * 0.5f
            val startX = stripLeft + dpF(6f)

            // Highlight index 3 ("は") as the character moving between segments.
            val haLeft = startX + cellW * 3f + dpF(1f)
            cellRect.set(haLeft, stripTop + dpF(3f), haLeft + cellW - dpF(2f), bottom - dpF(3f))
            fillPaint.color = ColorUtils.setAlphaComponent(tertiaryContainerColor, alphaInt)
            canvas.drawRoundRect(cellRect, dpF(6f), dpF(6f), fillPaint)

            for (i in kana.indices) {
                val cx = startX + cellW * (i + 0.5f)
                kanaCellPaint.color = ColorUtils.setAlphaComponent(
                    if (i == 3) onTertiaryContainerColor else onSurfaceColor,
                    alphaInt,
                )
                canvas.drawText(kana[i], cx, textCenterY, kanaCellPaint)
            }

            // Moving vertical cursor between index 4 (before slide) and index 3 (after slide).
            val cursorIndex = 4f - progress
            val cursorX = startX + cellW * cursorIndex
            strokePaint.color = ColorUtils.setAlphaComponent(primaryColor, alphaInt)
            strokePaint.strokeWidth = dpF(2.5f)
            canvas.drawLine(cursorX, stripTop + dpF(2f), cursorX, bottom - dpF(2f), strokePaint)
        }

        private fun drawSegmentText(
            canvas: Canvas,
            surface: String,
            ruby: String,
            centerX: Float,
            centerY: Float,
            textColor: Int,
            rubyColor: Int,
        ) {
            basePaint.color = textColor
            if (ruby.isEmpty()) {
                val baseline = centerY - (basePaint.descent() + basePaint.ascent()) * 0.5f
                canvas.drawText(surface, centerX, baseline, basePaint)
            } else {
                rubyPaint.color = rubyColor
                val rubyBaseline = centerY - dpF(9f)
                val baseBaseline = centerY + dpF(11f)
                canvas.drawText(ruby, centerX, rubyBaseline, rubyPaint)
                canvas.drawText(surface, centerX, baseBaseline, basePaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.x
                    dragStartY = event.y
                    dragStartProgress = progress
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - dragStartX
                    val dy = event.y - dragStartY
                    if (!dragging) {
                        if (abs(dy) >= touchSlop && abs(dy) > abs(dx)) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return false
                        }
                        if (abs(dx) >= touchSlop && abs(dx) >= abs(dy)) {
                            dragging = true
                            demoPending = false
                            removeStartDemoListener()
                            cancelActiveAnimation()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    if (dragging) {
                        // Dragging left increases progress (0 -> 1); right decreases (1 -> 0).
                        val dragDistance = dpF(48f).coerceAtLeast(1f)
                        val next = (dragStartProgress - dx / dragDistance).coerceIn(0f, 1f)
                        render(next)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (dragging) {
                        val target = if (progress >= 0.5f) 1f else 0f
                        animateTo(target)
                    } else {
                        animateTo(if (progress >= 0.5f) 0f else 1f)
                    }
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val wasDragging = dragging
                    dragging = false
                    if (wasDragging) {
                        animateTo(if (progress >= 0.5f) 1f else 0f)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
