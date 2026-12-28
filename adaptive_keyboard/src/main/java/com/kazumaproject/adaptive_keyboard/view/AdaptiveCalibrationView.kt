package com.kazumaproject.adaptive_keyboard.view

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationSample
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationStep
import com.kazumaproject.adaptive_keyboard.adaptation.NaturalTextCalibrator
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyIcons
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Interactive dotted-grid calibration pad with rich, unmistakable visual guidance:
 * - Target key position guide ring ("目安") with target character label
 * - Animated dashed directional arrow showing exactly which way to flick (for 12-key flick steps)
 * - Concentric touch ripple and real-time drag vector feedback
 * - Recorded keycaps with per-key origin dots and measured 4-way vectors
 */
@SuppressLint("ClickableViewAccessibility")
class AdaptiveCalibrationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var showPositionGuide: Boolean = true
        set(value) { field = value; invalidate() }
    var showOriginAndVectors: Boolean = true
        set(value) { field = value; invalidate() }

    var onStepChanged: ((CalibrationStep, Int, Int) -> Unit)? = null
    var onStepRejected: (() -> Unit)? = null
    var onCalibrationCompleted: ((List<CalibrationSample>) -> Unit)? = null

    private var layoutKind: AdaptiveLayoutKind = AdaptiveLayoutKind.TENKEY
    private var steps: List<CalibrationStep> = emptyList()
    private var stepIndex: Int = 0
    private val samples = mutableListOf<CalibrationSample>()
    private val baseKeysById = mutableMapOf<String, AdaptiveKeySpec>()
    val guideKeys: Collection<AdaptiveKeySpec> get() = baseKeysById.values

    private val keyIcons = AdaptiveKeyIcons(context)
    private var iconResolver: ((AdaptiveKeySpec) -> Int?)? = null
    private var appearance = AdaptiveKeyAppearance()
    private var theme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var curX: Float = 0f
    private var curY: Float = 0f

    private var rippleX: Float = 0f
    private var rippleY: Float = 0f
    private var rippleStartMs: Long = 0L

    private var pulsePhase: Float = 0f
    private var pulseAnimator: ValueAnimator? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val guideStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dashedGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val vectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tileRect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    fun startSession(
        kind: AdaptiveLayoutKind,
        calibrationMode: CalibrationMode,
        renderTheme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context),
        keyAppearance: AdaptiveKeyAppearance = AdaptiveKeyAppearance(),
        guideSlots: List<AdaptiveKeySpec>? = null,
        guideIcon: ((AdaptiveKeySpec) -> Int?)? = null,
    ) {
        layoutKind = kind
        theme = renderTheme
        appearance = keyAppearance
        iconResolver = guideIcon
        val keys = guideSlots ?: when (kind) {
            AdaptiveLayoutKind.TENKEY -> AdaptivePresets.tenkeyLayout(
                AdaptivePresets.createTenkeyBase(), appearance.useThreeStateKeyboard,
            )
            AdaptiveLayoutKind.QWERTY -> AdaptivePresets.createQwertyBase()
        }.map { it.copy(label = appearance.previewLabel(context, kind, it)) }
        baseKeysById.clear()
        keys.associateByTo(baseKeysById) { it.id }
        steps = NaturalTextCalibrator.buildSteps(kind, calibrationMode, keys)
        stepIndex = 0
        samples.clear()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        rippleStartMs = 0L
        notifyCurrentStep()
        startPulseIfNeeded()
        invalidate()
    }

    val promptStepCount: Int get() = steps.count { it.promptSentence != null }

    fun currentStep(): CalibrationStep? = steps.getOrNull(stepIndex)

    fun recordedKeyIds(): Set<String> = samples.map { it.keyId }.toSet()

    fun undoStep(): Boolean {
        if (samples.isEmpty() || stepIndex <= 0) return false
        samples.removeAt(samples.lastIndex)
        stepIndex = (stepIndex - 1).coerceAtLeast(0)
        notifyCurrentStep()
        invalidate()
        return true
    }

    private fun notifyCurrentStep() {
        val step = steps.getOrNull(stepIndex) ?: return
        onStepChanged?.invoke(step, stepIndex, steps.size)
    }

    private fun matchesStep(step: CalibrationStep, dx: Float, dy: Float): Boolean {
        val hit = AdaptiveHitTest.resolve(
            downX, downY, baseKeysById.values.toList(), width, height, layoutKind,
            functionKeyGuardEnabled = false,
        ) ?: return false
        if (hit.key.id != step.keyId) return false

        // Compare with all four axes, including for tap-only keys. Otherwise a swipe
        // on a control or an unavailable direction could be recorded as a tap.
        val gesture = SkewedFlickClassifier.classify(
            hit.key, dx, dy, width.toFloat(),
            availableDirections = AdaptiveFlickDirection.entries,
            skewEnabled = false,
            minTouchSlopPx = 14f * resources.displayMetrics.density,
        )
        return gesture.direction == step.direction
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0 || stepIndex >= steps.size) return false
        val step = steps[stepIndex]

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                downX = event.x.coerceIn(0f, width.toFloat())
                downY = event.y.coerceIn(0f, height.toFloat())
                curX = downX
                curY = downY
                rippleX = downX
                rippleY = downY
                rippleStartMs = System.currentTimeMillis()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return false
                curX = event.getX(idx).coerceIn(0f, width.toFloat())
                curY = event.getY(idx).coerceIn(0f, height.toFloat())
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.getPointerId(event.actionIndex) != activePointerId) return true
                activePointerId = MotionEvent.INVALID_POINTER_ID

                // Edge keys can end a flick outside the pad. Preserve its full direction.
                val dx = event.getX(event.actionIndex) - downX
                val dy = event.getY(event.actionIndex) - downY
                if (!matchesStep(step, dx, dy)) {
                    onStepRejected?.invoke()
                    invalidate()
                    return true
                }

                val sample = CalibrationSample(
                    keyId = step.keyId,
                    direction = step.direction,
                    normX = downX / width.toFloat(),
                    normY = downY / height.toFloat(),
                    flickNormDx = dx / width.toFloat(),
                    flickNormDy = dy / width.toFloat(),
                )
                samples += sample
                stepIndex++
                if (stepIndex >= steps.size) {
                    stopPulse()
                    invalidate()
                    onCalibrationCompleted?.invoke(samples.toList())
                } else {
                    notifyCurrentStep()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()

        // 1. Clean dotted background grid
        bgPaint.color = theme.fieldPalette.backgroundArgb
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        dotPaint.color = theme.dotGridColor
        val gridStep = 16f * density
        val dotRadius = 1.3f * density
        var y = gridStep
        while (y < h) {
            var x = gridStep
            while (x < w) {
                canvas.drawCircle(x, y, dotRadius, dotPaint)
                x += gridStep
            }
            y += gridStep
        }

        // 2. Faint reference grid outlines of all base keys when position guide is enabled
        if (showPositionGuide) {
            drawFaintBaseKeyGuides(canvas, w, h, density)
        }

        // 3. Previously recorded keycaps and skewed blue arrows
        drawRecordedSamples(canvas, w, h, density)

        // 4. Prominent visual guide for the CURRENT step (target ring + animated flick arrow)
        val step = steps.getOrNull(stepIndex)
        if (step != null && showPositionGuide) {
            drawCurrentStepGuide(canvas, step, w, h, density)
        }

        // 5. Live finger drag arrow
        if (activePointerId != MotionEvent.INVALID_POINTER_ID && step != null && step.direction != AdaptiveFlickDirection.TAP) {
            drawArrow(canvas, downX, downY, curX, curY, theme.accentColor, 2.8f * density, 9f * density)
        }

        // 6. Concentric tap ripple
        if (rippleStartMs > 0L) {
            val dt = (System.currentTimeMillis() - rippleStartMs) / 380f
            if (dt in 0f..1f) {
                val alpha = ((1f - dt) * 200f).toInt().coerceIn(0, 200)
                guideStrokePaint.color = ColorUtils.setAlphaComponent(theme.accentColor, alpha)
                guideStrokePaint.strokeWidth = 2f * density
                canvas.drawCircle(rippleX, rippleY, (8f + dt * 26f) * density, guideStrokePaint)
                canvas.drawCircle(rippleX, rippleY, (3f + dt * 15f) * density, guideStrokePaint)
                postInvalidateOnAnimation()
            } else {
                rippleStartMs = 0L
            }
        }
    }

    private fun isSplitKey(id: String): Boolean =
        layoutKind == AdaptiveLayoutKind.TENKEY && !appearance.useThreeStateKeyboard &&
            (id == AdaptivePresets.KEY_ID_NUMBER || id == AdaptivePresets.KEY_ID_SYM)

    private fun drawKeyLabel(
        canvas: Canvas, id: String, label: String, cx: Float, cy: Float, keyWidth: Float, keyHeight: Float,
    ) {
        val saved = canvas.save()
        canvas.translate(cx, cy)
        // The modifier prompt can differ from its idle icon when entering a small kana.
        val slot = baseKeysById[id]?.takeIf { it.label == label }
        val drewIcon = keyIcons.draw(
            canvas, layoutKind, if (iconResolver == null) id else "", label,
            keyWidth.toInt(), keyHeight.toInt(), textPaint.color, theme, appearance,
            overrideResId = slot?.let { iconResolver?.invoke(it) },
        )
        if (!drewIcon) {
            val fm = textPaint.fontMetrics
            canvas.drawText(label, 0f, -(fm.ascent + fm.descent) * 0.5f, textPaint)
        }
        canvas.restoreToCount(saved)
    }

    private fun drawFaintBaseKeyGuides(canvas: Canvas, w: Float, h: Float, density: Float) {
        guideStrokePaint.color = ColorUtils.setAlphaComponent(theme.textColor, 28)
        guideStrokePaint.strokeWidth = 1f * density
        textPaint.color = ColorUtils.setAlphaComponent(theme.textColor, 55)
        textPaint.typeface = theme.typeface
        textPaint.textSize = (if (layoutKind == AdaptiveLayoutKind.TENKEY) 12f else 10f) * density
        val halfW = if (layoutKind == AdaptiveLayoutKind.TENKEY) w * 0.075f else w * 0.038f
        val halfH = if (layoutKind == AdaptiveLayoutKind.TENKEY) h * 0.088f else h * 0.082f
        val r = 7f * density

        for (k in baseKeysById.values) {
            val cx = k.baseX * w
            val cy = k.baseY * h
            val kw = when {
                k.id == AdaptivePresets.KEY_ID_SPACE && layoutKind == AdaptiveLayoutKind.QWERTY -> w * 0.16f
                isSplitKey(k.id) -> halfW / 2
                else -> halfW
            }
            tileRect.set(cx - kw, cy - halfH, cx + kw, cy + halfH)
            canvas.drawRoundRect(tileRect, r, r, guideStrokePaint)
            drawKeyLabel(canvas, k.id, k.label, cx, cy, kw * 2, halfH * 2)
        }
    }

    private fun drawRecordedSamples(canvas: Canvas, w: Float, h: Float, density: Float) {
        val grouped = samples.groupBy { it.keyId }
        val tw = if (layoutKind == AdaptiveLayoutKind.TENKEY) 42f * density else 26f * density
        val th = if (layoutKind == AdaptiveLayoutKind.TENKEY) 36f * density else 30f * density

        for ((kid, list) in grouped) {
            val cx = list.map { it.normX }.average().toFloat() * w
            val cy = list.map { it.normY }.average().toFloat() * h
            val keyW = when {
                kid == AdaptivePresets.KEY_ID_SPACE && layoutKind == AdaptiveLayoutKind.QWERTY -> 78f * density
                isSplitKey(kid) -> tw.coerceAtMost(w * 0.09f)
                else -> tw
            }

            tileRect.set(cx - keyW / 2f, cy - th / 2f, cx + keyW / 2f, cy + th / 2f)
            val key = baseKeysById.getValue(kid)
            fillPaint.color = theme.fieldPalette.keyColor(key)
            canvas.drawRoundRect(tileRect, 9f * density, 9f * density, fillPaint)
            guideStrokePaint.color = theme.fieldPalette.borderArgb
            guideStrokePaint.strokeWidth = 1.2f * density
            canvas.drawRoundRect(tileRect, 9f * density, 9f * density, guideStrokePaint)

            textPaint.color = theme.labelColor(key)
            textPaint.textSize = 13f * density
            drawKeyLabel(canvas, kid, key.label, cx, cy, keyW, th)

            if (showOriginAndVectors) {
                fillPaint.color = theme.accentColor
                canvas.drawCircle(cx, cy, 3.6f * density, fillPaint)
                for (s in list) {
                    if (s.direction == AdaptiveFlickDirection.TAP) continue
                    val ex = cx + s.flickNormDx * w
                    val ey = cy + s.flickNormDy * w
                    drawArrow(canvas, cx, cy, ex, ey, theme.accentColor, 2.1f * density, 7f * density)
                }
            }
        }
    }

    private fun drawCurrentStepGuide(canvas: Canvas, step: CalibrationStep, w: Float, h: Float, density: Float) {
        val base = baseKeysById[step.keyId] ?: return
        // If we already recorded a tap origin for this key, anchor the flick guide at that real spot!
        val prevTap = samples.lastOrNull { it.keyId == step.keyId && it.direction == AdaptiveFlickDirection.TAP }
        val anchorX = (prevTap?.normX ?: base.baseX) * w
        val anchorY = (prevTap?.normY ?: base.baseY) * h

        val pulseRadius = (22f + sin(pulsePhase * Math.PI * 2.0).toFloat() * 4f) * density
        fillPaint.color = ColorUtils.setAlphaComponent(theme.accentColor, 36)
        canvas.drawCircle(anchorX, anchorY, pulseRadius, fillPaint)

        dashedGuidePaint.color = theme.accentColor
        dashedGuidePaint.strokeWidth = 2f * density
        dashedGuidePaint.pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
        canvas.drawCircle(anchorX, anchorY, pulseRadius, dashedGuidePaint)
        dashedGuidePaint.pathEffect = null

        // Target character badge inside the guide circle
        textPaint.color = theme.accentColor
        textPaint.textSize = 15f * density
        textPaint.typeface = theme.typeface
        val badgeText = if (step.direction == AdaptiveFlickDirection.TAP) step.keyLabel else step.targetLabel
        drawKeyLabel(canvas, step.keyId, badgeText, anchorX, anchorY, 36f * density, 36f * density)

        // Animated directional flick guide arrow ("slide this way")
        if (step.direction != AdaptiveFlickDirection.TAP) {
            val guideLen = (34f + pulsePhase * 16f) * density
            val (ux, uy) = when (step.direction) {
                AdaptiveFlickDirection.LEFT -> -1f to 0f
                AdaptiveFlickDirection.TOP -> 0f to -1f
                AdaptiveFlickDirection.RIGHT -> 1f to 0f
                AdaptiveFlickDirection.BOTTOM -> 0f to 1f
                AdaptiveFlickDirection.TAP -> 0f to 0f
            }
            val ex = (anchorX + ux * guideLen).coerceIn(10f * density, w - 10f * density)
            val ey = (anchorY + uy * guideLen).coerceIn(10f * density, h - 10f * density)
            drawArrow(
                canvas = canvas,
                sx = anchorX + ux * 12f * density,
                sy = anchorY + uy * 12f * density,
                ex = ex,
                ey = ey,
                color = ColorUtils.setAlphaComponent(theme.accentColor, 220),
                strokeW = 3.2f * density,
                headLen = 10f * density,
            )
        }
    }

    private fun drawArrow(
        canvas: Canvas,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        color: Int,
        strokeW: Float,
        headLen: Float,
    ) {
        vectorPaint.color = color
        vectorPaint.strokeWidth = strokeW
        canvas.drawLine(sx, sy, ex, ey, vectorPaint)
        val ang = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        canvas.drawLine(
            ex,
            ey,
            (ex - headLen * cos(ang - 0.5)).toFloat(),
            (ey - headLen * sin(ang - 0.5)).toFloat(),
            vectorPaint,
        )
        canvas.drawLine(
            ex,
            ey,
            (ex - headLen * cos(ang + 0.5)).toFloat(),
            (ey - headLen * sin(ang + 0.5)).toFloat(),
            vectorPaint,
        )
    }

    private fun startPulseIfNeeded() {
        if (pulseAnimator?.isRunning == true || !isAttachedToWindow) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                pulsePhase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (stepIndex < steps.size) startPulseIfNeeded()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stopPulse()
            rippleStartMs = 0L
            activePointerId = MotionEvent.INVALID_POINTER_ID
        } else if (stepIndex < steps.size) {
            startPulseIfNeeded()
        }
    }

    override fun onDetachedFromWindow() {
        keyIcons.clear()
        stopPulse()
        rippleStartMs = 0L
        activePointerId = MotionEvent.INVALID_POINTER_ID
        super.onDetachedFromWindow()
    }
}
