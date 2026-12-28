package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewCommittedPreeditGuideBinding
import kotlin.math.abs
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * Interactive animated preview contrasting standard underlined composing input
 * with underline-free committed-preedit input, in-place candidate replacement,
 * and one-tap confirm + newline. Never reads or writes IME preferences.
 */
class CommittedPreeditGuideView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {

    private lateinit var binding: ViewCommittedPreeditGuideBinding
    private lateinit var stageView: PreviewStageView

    private var progress: Float = 0f
    private var manualTarget: Float? = null
    private var animation: Animator? = null
    private var demoPending: Boolean = true
    private val visibleArea = Rect()

    private val startDemo = object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (getLocalVisibleRect(visibleArea) &&
                visibleArea.top <= binding.committedDemoStage.top &&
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
        binding = ViewCommittedPreeditGuideBinding.bind(this)
        stageView = PreviewStageView(context).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val next = when (activeStep(progress)) {
                    0 -> 1f
                    1 -> 2f
                    else -> 0f
                }
                animateTo(next)
            }
        }
        binding.committedDemoStage.addView(
            stageView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(136)),
        )
        binding.btnStepNormal.setOnClickListener { animateTo(0f) }
        binding.btnStepOpen.setOnClickListener { animateTo(1f) }
        binding.btnStepReplace.setOnClickListener { animateTo(2f) }
        render(0f)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeStartDemoListener()
        if (!isVisible) {
            cancelActiveAnimation()
            render(manualTarget ?: activeStep(progress).toFloat())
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
        resetButtonScales()
    }

    private fun resetButtonScales() {
        binding.btnStepNormal.scaleX = 1f
        binding.btnStepNormal.scaleY = 1f
        binding.btnStepOpen.scaleX = 1f
        binding.btnStepOpen.scaleY = 1f
        binding.btnStepReplace.scaleX = 1f
        binding.btnStepReplace.scaleY = 1f
    }

    private fun playAutoDemo() {
        cancelActiveAnimation()
        val toOpen = buildStepAnimator(from = 0f, to = 1f, durationMs = 700L).apply {
            startDelay = 850L
        }
        val toReplace = buildStepAnimator(from = 1f, to = 2f, durationMs = 900L).apply {
            startDelay = 1400L
        }
        animation = AnimatorSet().apply {
            playSequentially(toOpen, toReplace)
            start()
        }
    }

    private fun animateTo(target: Float) {
        demoPending = false
        removeStartDemoListener()
        cancelActiveAnimation()
        manualTarget = target
        if (animationsEnabled()) {
            animation = buildStepAnimator(from = progress, to = target, durationMs = 460L).apply {
                start()
            }
        } else {
            render(target)
        }
    }

    private fun buildStepAnimator(from: Float, to: Float, durationMs: Long): ValueAnimator {
        val targetButton = when (activeStep(to)) {
            0 -> binding.btnStepNormal
            1 -> binding.btnStepOpen
            else -> binding.btnStepReplace
        }
        return ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val scale = 0.94f + 0.06f * abs(2f * anim.animatedFraction - 1f)
                targetButton.scaleX = scale
                targetButton.scaleY = scale
                render(anim.animatedValue as Float)
            }
            doOnEnd {
                targetButton.scaleX = 1f
                targetButton.scaleY = 1f
            }
        }
    }

    private fun activeStep(value: Float): Int = when {
        value < 0.5f -> 0
        value < 1.5f -> 1
        else -> 2
    }

    private fun render(value: Float) {
        val clamped = value.coerceIn(0f, 2f)
        progress = clamped
        updateButtons()
        val captionRes = when (activeStep(clamped)) {
            0 -> R.string.committed_preedit_guide_caption_normal
            1 -> R.string.committed_preedit_guide_caption_open
            else -> R.string.committed_preedit_guide_caption_replace
        }
        val captionText = context.getString(captionRes)
        binding.committedDemoCaption.text = captionText
        contentDescription = context.getString(R.string.committed_preedit_guide_a11y, captionText)
        stageView.progress = clamped
        stageView.invalidate()
    }

    private fun updateButtons() {
        val step = activeStep(progress)
        binding.btnStepNormal.isEnabled = step != 0
        binding.btnStepOpen.isEnabled = step != 1
        binding.btnStepReplace.isEnabled = step != 2
    }

    private fun animationsEnabled(): Boolean = if (Build.VERSION.SDK_INT >= 26) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density

    private inner class PreviewStageView(context: Context) : View(context) {
        var progress: Float = 0f

        private val surfaceColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorSurfaceContainerHighest,
        )
        private val surfaceLowColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorSurfaceContainerLow,
        )
        private val outlineColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorOutlineVariant,
        )
        private val primaryColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, androidx.appcompat.R.attr.colorPrimary,
        )
        private val onPrimaryColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorOnPrimary,
        )
        private val primaryContainerColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorPrimaryContainer,
        )
        private val onPrimaryContainerColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorOnPrimaryContainer,
        )
        private val onSurfaceColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorOnSurface,
        )
        private val onSurfaceVariantColor = MaterialColors.getColor(
            this@CommittedPreeditGuideView, MaterialR.attr.colorOnSurfaceVariant,
        )

        private val badgeNormalLabel = context.getString(R.string.committed_preedit_guide_badge_normal)
        private val badgeOpenLabel = context.getString(R.string.committed_preedit_guide_badge_open)
        private val enterConfirmLabel = context.getString(R.string.committed_preedit_guide_enter_confirm)
        private val enterNewlineLabel = context.getString(R.string.committed_preedit_guide_enter_newline)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val editorTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 15.5f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }
        private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 11.5f * resources.displayMetrics.scaledDensity
        }
        private val enterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 11.5f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }

        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val pad = dpF(2f)
            val editorTop = dpF(4f)
            val editorBottom = dpF(74f)
            val barTop = dpF(84f)
            val barBottom = dpF(128f)

            val openT = progress.coerceIn(0f, 1f)
            val replaceT = ((progress - 1f) * 2f).coerceIn(0f, 1f)
            val enterT = ((progress - 1.5f) * 2f).coerceIn(0f, 1f)

            // Mock editor card
            rect.set(pad, editorTop, w - pad, editorBottom)
            fillPaint.color = surfaceLowColor
            canvas.drawRoundRect(rect, dpF(14f), dpF(14f), fillPaint)
            strokePaint.color = outlineColor
            strokePaint.strokeWidth = dpF(1f)
            canvas.drawRoundRect(rect, dpF(14f), dpF(14f), strokePaint)

            // Status badge at top-right of editor card
            val badgeText = if (openT < 0.5f) badgeNormalLabel else badgeOpenLabel
            val badgeTextW = badgePaint.measureText(badgeText)
            val badgeW = badgeTextW + dpF(16f)
            val badgeH = dpF(22f)
            val badgeRight = w - pad - dpF(10f)
            val badgeLeft = badgeRight - badgeW
            val badgeTop = editorTop + dpF(9f)
            val badgeBottom = badgeTop + badgeH
            rect.set(badgeLeft, badgeTop, badgeRight, badgeBottom)
            fillPaint.color = ColorUtils.blendARGB(surfaceColor, primaryContainerColor, openT)
            canvas.drawRoundRect(rect, dpF(11f), dpF(11f), fillPaint)
            badgePaint.color = ColorUtils.blendARGB(onSurfaceVariantColor, onPrimaryContainerColor, openT)
            val badgeBaseline = (badgeTop + badgeBottom) / 2f - (badgePaint.descent() + badgePaint.ascent()) / 2f
            canvas.drawText(badgeText, (badgeLeft + badgeRight) / 2f, badgeBaseline, badgePaint)

            // Editor text & optional underline/composing highlight
            val textX = pad + dpF(14f)
            val fm = editorTextPaint.fontMetrics
            val lineHeight = dpF(22f)
            val singleLineBaseY = (editorTop + editorBottom) / 2f - (fm.descent + fm.ascent) / 2f
            val firstLineBaseY = lerp(singleLineBaseY, editorTop + dpF(28f), enterT)
            val secondLineBaseY = firstLineBaseY + lineHeight

            val activeText = when {
                progress < 0.5f -> "きょうはいいてんき"
                progress < 1.35f -> "今日はいい天気"
                else -> "今日は良い天気"
            }
            val textW = editorTextPaint.measureText(activeText)

            // Composing background & solid underline fade out as openT goes 0 -> 1
            val underlineAlpha = (1f - openT).coerceIn(0f, 1f)
            if (underlineAlpha > 0.01f) {
                val hlPadX = dpF(3f)
                rect.set(
                    textX - hlPadX,
                    firstLineBaseY + fm.ascent - dpF(1f),
                    (textX + textW + hlPadX).coerceAtMost(badgeLeft - dpF(6f)),
                    firstLineBaseY + fm.descent + dpF(1f),
                )
                fillPaint.color = ColorUtils.setAlphaComponent(primaryColor, (44 * underlineAlpha).roundToInt())
                canvas.drawRoundRect(rect, dpF(5f), dpF(5f), fillPaint)

                strokePaint.color = ColorUtils.setAlphaComponent(primaryColor, (255 * underlineAlpha).roundToInt())
                strokePaint.strokeWidth = dpF(2f)
                val uy = firstLineBaseY + dpF(3f)
                canvas.drawLine(textX, uy, (textX + textW).coerceAtMost(badgeLeft - dpF(6f)), uy, strokePaint)
            }

            editorTextPaint.color = onSurfaceColor
            canvas.drawText(activeText, textX, firstLineBaseY, editorTextPaint)

            // Caret moves from end of line 1 to start of line 2 on Enter
            val caretX = lerp(textX + textW + dpF(2f), textX, enterT)
            val caretCenterY = lerp(
                firstLineBaseY + (fm.ascent + fm.descent) / 2f,
                secondLineBaseY + (fm.ascent + fm.descent) / 2f,
                enterT,
            )
            fillPaint.color = primaryColor
            canvas.drawRect(caretX, caretCenterY - dpF(10f), caretX + dpF(2.2f), caretCenterY + dpF(10f), fillPaint)

            // Right-side Enter pill
            val enterLabel = if (openT < 0.5f) enterConfirmLabel else enterNewlineLabel
            val enterW = (enterPaint.measureText(enterLabel) + dpF(20f)).coerceAtLeast(dpF(68f))
            val enterLeft = w - pad - enterW
            val enterPulse = if (enterT in 0.05f..0.75f) 0.94f else 1f
            canvas.save()
            canvas.scale(enterPulse, enterPulse, (enterLeft + w - pad) / 2f, (barTop + barBottom) / 2f)
            rect.set(enterLeft, barTop, w - pad, barBottom)
            fillPaint.color = ColorUtils.blendARGB(surfaceColor, primaryColor, openT)
            canvas.drawRoundRect(rect, dpF(12f), dpF(12f), fillPaint)
            if (openT < 0.9f) {
                strokePaint.color = ColorUtils.setAlphaComponent(outlineColor, (255 * (1f - openT)).roundToInt())
                strokePaint.strokeWidth = dpF(1f)
                canvas.drawRoundRect(rect, dpF(12f), dpF(12f), strokePaint)
            }
            enterPaint.color = ColorUtils.blendARGB(onSurfaceColor, onPrimaryColor, openT)
            val enterBaseline = (barTop + barBottom) / 2f - (enterPaint.descent() + enterPaint.ascent()) / 2f
            canvas.drawText(enterLabel, (enterLeft + w - pad) / 2f, enterBaseline, enterPaint)
            canvas.restore()

            // Mini candidate strip fades out cleanly once Enter closes the sentence
            val stripAlpha = (1f - enterT).coerceIn(0f, 1f)
            if (stripAlpha > 0.02f) {
                val maxStripRight = enterLeft - dpF(8f)
                val candidates = listOf("今日はいい天気", "今日は良い天気")
                var cursorX = pad
                val chipGap = dpF(6f)
                candidates.forEachIndexed { idx, label ->
                    val chipW = chipPaint.measureText(label) + dpF(18f)
                    if (cursorX + chipW <= maxStripRight) {
                        val isHighlighted = idx == 1 && openT >= 0.6f
                        val pulse = if (isHighlighted && replaceT in 0.08f..0.72f) 0.95f else 1f
                        canvas.save()
                        canvas.scale(pulse, pulse, cursorX + chipW / 2f, (barTop + barBottom) / 2f)
                        rect.set(cursorX, barTop + dpF(3f), cursorX + chipW, barBottom - dpF(3f))
                        val baseBg = if (isHighlighted) primaryContainerColor else surfaceColor
                        fillPaint.color = ColorUtils.setAlphaComponent(baseBg, (255 * stripAlpha).roundToInt())
                        canvas.drawRoundRect(rect, dpF(18f), dpF(18f), fillPaint)
                        strokePaint.color = ColorUtils.setAlphaComponent(
                            if (isHighlighted) primaryColor else outlineColor,
                            (220 * stripAlpha).roundToInt(),
                        )
                        strokePaint.strokeWidth = dpF(if (isHighlighted) 1.4f else 1f)
                        canvas.drawRoundRect(rect, dpF(18f), dpF(18f), strokePaint)
                        val baseTextColor = if (isHighlighted) onPrimaryContainerColor else onSurfaceColor
                        chipPaint.color = ColorUtils.setAlphaComponent(baseTextColor, (255 * stripAlpha).roundToInt())
                        chipPaint.typeface = if (isHighlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        val chipBaseline = (barTop + barBottom) / 2f - (chipPaint.descent() + chipPaint.ascent()) / 2f
                        canvas.drawText(label, cursorX + chipW / 2f, chipBaseline, chipPaint)
                        canvas.restore()
                        cursorX += chipW + chipGap
                    }
                }
            }
        }

        private fun lerp(start: Float, end: Float, fraction: Float): Float =
            start + (end - start) * fraction
    }
}
