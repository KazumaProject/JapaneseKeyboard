package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickGestureTracker
import com.kazumaproject.core.domain.flick.FlickMotionEvaluation
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

enum class FlickPreviewSurface(
    val sensitiveMultiplier: Float,
    val normalMultiplier: Float,
    val stableMultiplier: Float,
    val isQwertyTarget: Boolean = false,
) {
    TENKEY(1.5f, 2.5f, 4.25f),
    SUMIRE_CUSTOM(1.5f, 3.5f, 4.25f),
    GOJUON(1.5f, 3.5f, 4.25f),
    QWERTY(1.5f, 2.0f, 2.5f, isQwertyTarget = true);

    fun thresholdPx(sensitivity: Int, scaledTouchSlopPx: Int): Float =
        FlickGestureMath.thresholdPxForSensitivity(
            sensitivity = sensitivity,
            scaledTouchSlopPx = scaledTouchSlopPx.coerceAtLeast(1),
            sensitiveMultiplier = sensitiveMultiplier,
            normalMultiplier = normalMultiplier,
            stableMultiplier = stableMultiplier,
        )
}

/**
 * Interactive radar showing the live flick threshold geometry, optional classic-default reference
 * ring, optional return-hysteresis inner ring, live finger trail, and optional direct-manipulation
 * handles for per-direction thresholds and thumb tilt angle.
 */
class FlickSensitivityRadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var surface: FlickPreviewSurface = FlickPreviewSurface.TENKEY
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var sensitivity: Int = 100
        set(value) {
            val coerced = value.coerceIn(1, 200)
            if (field == coerced) return
            field = coerced
            invalidate()
        }

    var thresholdShape: FlickThresholdShape = FlickThresholdShape.Radial
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var gestureProfile: FlickGestureProfile = FlickGestureProfile.DEFAULT
        set(value) {
            val normalized = value.normalized()
            if (field == normalized) return
            field = normalized
            invalidate()
        }

    var showClassicComparison: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var directEditEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var linkDirectionHandles: Boolean = false

    var onGestureSample: ((FlickMotionEvaluation, Boolean) -> Unit)? = null
    var onGestureCommitted: ((FlickDirection, FlickMotionEvaluation) -> Unit)? = null
    var onProfileDragged: ((FlickGestureProfile) -> Unit)? = null

    private val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.coerceAtLeast(1)
    private val tracker = FlickGestureTracker()

    private val colorSurface = MaterialColors.getColor(this, MaterialR.attr.colorSurface, 0xFFF7F7F7.toInt())
    private val colorCard = MaterialColors.getColor(this, MaterialR.attr.colorSurfaceContainerHigh, 0xFFEAEAEA.toInt())
    private val colorOutline = MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant, 0xFFBDBDBD.toInt())
    private val colorOnSurface = MaterialColors.getColor(this, MaterialR.attr.colorOnSurface, 0xFF1A1A1A.toInt())
    private val colorOnSurfaceVariant = MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant, 0xFF666666.toInt())
    private val colorPrimary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5.toInt())
    private val colorOnPrimary = MaterialColors.getColor(this, MaterialR.attr.colorOnPrimary, 0xFFFFFFFF.toInt())
    private val isNightMode =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val colorAmber = if (isNightMode) 0xFFFFB74D.toInt() else 0xFFE65100.toInt()
    private val colorOnAmber = if (isNightMode) 0xFF1F1600.toInt() else 0xFFFFFFFF.toInt()
    private val colorSuccess = if (isNightMode) 0xFF66BB6A.toInt() else 0xFF2E7D32.toInt()

    private val keyRect = RectF()
    private val clipRect = RectF()
    private val clipPath = Path()
    private val shapePath = Path()
    private val hysteresisPath = Path()
    private val trailPath = Path()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorSurface }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = withAlpha(colorOutline, 0.55f)
    }
    private val sectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = withAlpha(colorOutline, 0.9f)
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val keyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorCard }
    private val keyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = colorOutline
    }
    private val zoneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val zoneStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }
    private val classicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = withAlpha(colorOnSurfaceVariant, 0.85f)
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val hysteresisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = withAlpha(colorAmber, 0.9f)
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = colorSurface
    }
    private val charPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 18f * density
        isFakeBoldText = true
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        color = colorOnSurfaceVariant
    }

    private val trailPoints = ArrayList<Pair<Float, Float>>(MAX_TRAIL_POINTS)
    private var activeEvaluation: FlickMotionEvaluation? = null
    private var dragMode: DragMode = DragMode.NONE
    private var downX = 0f
    private var downY = 0f

    private enum class DragMode {
        NONE, TEST, UP, DOWN, LEFT, RIGHT, TILT
    }

    fun clearCallbacks() {
        onGestureSample = null
        onGestureCommitted = null
        onProfileDragged = null
    }

    fun currentBaseThresholdPx(): Float = surface.thresholdPx(sensitivity, touchSlopPx)

    fun currentBaseThresholdDp(): Float = currentBaseThresholdPx() / density

    private fun classicThresholdPx(): Float = surface.thresholdPx(100, touchSlopPx)

    private fun pxPerLogicalPx(): Float {
        // Draw at a clear magnified scale (~1.35x–1.75x) so 12dp–34dp fits comfortably inside the radar.
        val minDim = minOf(width, height).coerceAtLeast(1)
        val referenceDp = 42f
        val targetHalf = minDim * 0.41f
        return (targetHalf / (referenceDp * density)).coerceIn(0.85f, 2.1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val scale = pxPerLogicalPx()
        val basePx = currentBaseThresholdPx()
        val eval = activeEvaluation
        val crossed = dragMode == DragMode.TEST && (eval?.direction ?: FlickDirection.Tap) != FlickDirection.Tap

        // Background + rounded clip so finger trails never escape the radar frame
        val cornerRadius = 14f * density
        clipRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(clipRect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRoundRect(clipRect, cornerRadius, cornerRadius, bgPaint)

        // Concentric 10dp reference rings
        for (dp in REFERENCE_RINGS_DP) {
            val r = dp * density * scale
            if (r < minOf(w, h) * 0.48f) {
                canvas.drawCircle(cx, cy, r, gridPaint)
            }
        }

        // Rotated sector dividers
        val halfH = gestureProfile.horizontalSectorDegrees / 2.0
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(gestureProfile.tiltAngleDegrees.toFloat())
        val dividerLen = minOf(w, h) * 0.46f
        for (deg in doubleArrayOf(halfH, -halfH, 180.0 - halfH, -(180.0 - halfH))) {
            val rad = Math.toRadians(deg)
            canvas.drawLine(0f, 0f, (cos(rad) * dividerLen).toFloat(), (sin(rad) * dividerLen).toFloat(), sectorPaint)
        }
        canvas.restore()

        // Center key visual
        val kw = 72f * density
        val kh = 54f * density
        keyRect.set(cx - kw / 2f, cy - kh / 2f, cx + kw / 2f, cy + kh / 2f)
        keyFillPaint.color = if (dragMode == DragMode.TEST && !crossed) withAlpha(colorPrimary, 0.14f) else colorCard
        canvas.drawRoundRect(keyRect, 12f * density, 12f * density, keyFillPaint)
        canvas.drawRoundRect(keyRect, 12f * density, 12f * density, keyStrokePaint)

        // Classic comparison ring
        if (showClassicComparison) {
            canvas.drawCircle(cx, cy, classicThresholdPx() * scale, classicPaint)
        }

        // Hysteresis inner ring
        if (gestureProfile.returnHysteresisPercent < 100) {
            buildThresholdPath(
                target = hysteresisPath,
                cx = cx,
                cy = cy,
                thresholdPx = basePx * (gestureProfile.returnHysteresisPercent / 100f),
                scale = scale,
            )
            canvas.drawPath(hysteresisPath, hysteresisPaint)
        }

        // Active threshold contour
        buildThresholdPath(shapePath, cx, cy, basePx, scale)
        val activeColor = if (crossed) colorSuccess else colorPrimary
        zoneFillPaint.color = withAlpha(activeColor, 0.14f)
        zoneStrokePaint.color = activeColor
        canvas.drawPath(shapePath, zoneFillPaint)
        canvas.drawPath(shapePath, zoneStrokePaint)

        // Center + directional guide characters (omit duplicate outer guides while direct-edit handles show)
        val avgR = basePx * gestureProfile.averageScaleMultiplier() * scale
        val guideDist = (avgR + 28f * density).coerceIn(58f * density, minOf(cx, cy) - 18f * density)
        val currentDir = if (dragMode == DragMode.TEST) eval?.direction ?: FlickDirection.Tap else FlickDirection.Tap
        val isQwerty = surface.isQwertyTarget
        drawGuideChar(
            canvas,
            if (isQwerty) "a" else "あ",
            cx,
            cy,
            currentDir == FlickDirection.Tap && dragMode == DragMode.TEST,
            isCenter = true,
        )
        if (!directEditEnabled) {
            drawGuideChar(
                canvas,
                if (isQwerty) "⌫" else "い",
                cx - guideDist,
                cy,
                currentDir == FlickDirection.Left,
                isCenter = false,
            )
            drawGuideChar(
                canvas,
                if (isQwerty) "1" else "う",
                cx,
                (cy - guideDist).coerceAtLeast(22f * density),
                currentDir == FlickDirection.Top,
                isCenter = false,
            )
            drawGuideChar(
                canvas,
                if (isQwerty) "—" else "え",
                cx + guideDist,
                cy,
                currentDir == FlickDirection.Right,
                isCenter = false,
                dimmed = isQwerty && currentDir != FlickDirection.Right,
            )
            drawGuideChar(
                canvas,
                if (isQwerty) "A" else "お",
                cx,
                (cy + guideDist).coerceAtMost(h - 22f * density),
                currentDir == FlickDirection.Bottom,
                isCenter = false,
            )
        }

        // Direct edit handles for Plan C
        if (directEditEnabled) {
            drawHandles(canvas, cx, cy, basePx, scale)
        }

        // Finger trail during test drag
        if (trailPoints.size > 1) {
            trailPath.reset()
            trailPoints.forEachIndexed { index, (dx, dy) ->
                val x = cx + dx * scale
                val y = cy + dy * scale
                if (index == 0) trailPath.moveTo(x, y) else trailPath.lineTo(x, y)
            }
            trailPaint.color = activeColor
            canvas.drawPath(trailPath, trailPaint)
            val (lx, ly) = trailPoints.last()
            dotPaint.color = activeColor
            canvas.drawCircle(cx + lx * scale, cy + ly * scale, 6f * density, dotPaint)
        }

        // Compact legends inside corners
        labelPaint.textAlign = Paint.Align.LEFT
        if (showClassicComparison) {
            canvas.drawText(context.getString(R.string.flick_studio_legend_classic), 10f * density, 16f * density, labelPaint)
        }
        if (gestureProfile.returnHysteresisPercent < 100) {
            val prevColor = labelPaint.color
            labelPaint.color = colorAmber
            canvas.drawText(context.getString(R.string.flick_studio_legend_hysteresis), 10f * density, h - 8f * density, labelPaint)
            labelPaint.color = prevColor
        }
        canvas.restore()
    }

    private fun drawGuideChar(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        highlighted: Boolean,
        isCenter: Boolean,
        dimmed: Boolean = false,
    ) {
        if (highlighted && !isCenter) {
            dotPaint.color = colorSuccess
            canvas.drawCircle(x, y, 14f * density, dotPaint)
            charPaint.color = colorOnPrimary
        } else {
            if (!isCenter) {
                dotPaint.color = withAlpha(colorSurface, if (dimmed) 0.55f else 0.9f)
                canvas.drawCircle(x, y, 11f * density, dotPaint)
            }
            val baseColor = if (highlighted) colorPrimary else colorOnSurface
            charPaint.color = if (dimmed) withAlpha(baseColor, 0.35f) else baseColor
        }
        charPaint.textSize = if (isCenter) 20f * density else 14f * density
        val baseline = y - (charPaint.descent() + charPaint.ascent()) / 2f
        canvas.drawText(text, x, baseline, charPaint)
    }

    private fun drawHandles(canvas: Canvas, cx: Float, cy: Float, basePx: Float, scale: Float) {
        val (ux, uy) = handlePosition(DragMode.UP, cx, cy, basePx, scale)
        val (dx, dy) = handlePosition(DragMode.DOWN, cx, cy, basePx, scale)
        val (lx, ly) = handlePosition(DragMode.LEFT, cx, cy, basePx, scale)
        val (rx, ry) = handlePosition(DragMode.RIGHT, cx, cy, basePx, scale)
        val (tx, ty) = handlePosition(DragMode.TILT, cx, cy, basePx, scale)

        // Tilt connector
        val prevColor = hysteresisPaint.color
        hysteresisPaint.color = withAlpha(colorAmber, 0.9f)
        canvas.drawLine(ux, uy, tx, ty, hysteresisPaint)
        hysteresisPaint.color = prevColor

        val isQwerty = surface.isQwertyTarget
        drawSingleHandle(canvas, ux, uy, if (isQwerty) "1" else "う", colorPrimary, colorOnPrimary, dragMode == DragMode.UP)
        drawSingleHandle(canvas, dx, dy, if (isQwerty) "A" else "お", colorPrimary, colorOnPrimary, dragMode == DragMode.DOWN)
        drawSingleHandle(canvas, lx, ly, if (isQwerty) "⌫" else "い", colorPrimary, colorOnPrimary, dragMode == DragMode.LEFT)
        drawSingleHandle(canvas, rx, ry, if (isQwerty) "—" else "え", if (isQwerty) withAlpha(colorPrimary, 0.5f) else colorPrimary, colorOnPrimary, dragMode == DragMode.RIGHT)
        drawSingleHandle(canvas, tx, ty, "↻", colorAmber, colorOnAmber, dragMode == DragMode.TILT)
    }

    private fun drawSingleHandle(
        canvas: Canvas,
        x: Float,
        y: Float,
        label: String,
        fillColor: Int,
        textColor: Int,
        active: Boolean,
    ) {
        val r = (if (active) 11f else 9.5f) * density
        dotPaint.color = fillColor
        canvas.drawCircle(x, y, r, dotPaint)
        canvas.drawCircle(x, y, r, handleStrokePaint)
        charPaint.color = textColor
        charPaint.textSize = 11f * density
        val baseline = y - (charPaint.descent() + charPaint.ascent()) / 2f
        canvas.drawText(label, x, baseline, charPaint)
    }

    private fun handlePosition(
        mode: DragMode,
        cx: Float,
        cy: Float,
        basePx: Float,
        scale: Float,
    ): Pair<Float, Float> {
        val (localX, localY) = when (mode) {
            DragMode.UP -> 0f to -(basePx * gestureProfile.upScalePercent / 100f * scale)
            DragMode.DOWN -> 0f to (basePx * gestureProfile.downScalePercent / 100f * scale)
            DragMode.LEFT -> -(basePx * gestureProfile.leftScalePercent / 100f * scale) to 0f
            DragMode.RIGHT -> (basePx * gestureProfile.rightScalePercent / 100f * scale) to 0f
            DragMode.TILT -> {
                val upLen = basePx * gestureProfile.upScalePercent / 100f * scale
                val target = (upLen + 28f * density).coerceAtMost(minOf(cx, cy) - 18f * density)
                0f to -target
            }
            else -> 0f to 0f
        }
        val rad = Math.toRadians(gestureProfile.tiltAngleDegrees.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        return (cx + localX * cosA - localY * sinA) to (cy + localX * sinA + localY * cosA)
    }

    private fun buildThresholdPath(
        target: Path,
        cx: Float,
        cy: Float,
        thresholdPx: Float,
        scale: Float,
    ) {
        target.reset()
        val safeBase = thresholdPx.coerceAtLeast(1f)
        val tR = safeBase * (gestureProfile.rightScalePercent / 100f) * scale
        val tL = safeBase * (gestureProfile.leftScalePercent / 100f) * scale
        val tT = safeBase * (gestureProfile.upScalePercent / 100f) * scale
        val tB = safeBase * (gestureProfile.downScalePercent / 100f) * scale
        val rad = Math.toRadians(gestureProfile.tiltAngleDegrees.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()

        fun addVertex(lx: Float, ly: Float, moveTo: Boolean) {
            val sx = cx + lx * cosA - ly * sinA
            val sy = cy + lx * sinA + ly * cosA
            if (moveTo) target.moveTo(sx, sy) else target.lineTo(sx, sy)
        }

        when (thresholdShape) {
            FlickThresholdShape.Radial -> {
                val avgR = safeBase * gestureProfile.averageScaleMultiplier() * scale
                target.addCircle(cx, cy, avgR, Path.Direction.CW)
            }
            FlickThresholdShape.Rectangular -> {
                addVertex(-tL, -tT, true)
                addVertex(tR, -tT, false)
                addVertex(tR, tB, false)
                addVertex(-tL, tB, false)
                target.close()
            }
            FlickThresholdShape.Diamond -> {
                addVertex(0f, -tT, true)
                addVertex(tR, 0f, false)
                addVertex(0f, tB, false)
                addVertex(-tL, 0f, false)
                target.close()
            }
            FlickThresholdShape.Elliptical -> {
                val steps = 72
                for (i in 0..steps) {
                    val a = (i.toFloat() / steps) * Math.PI * 2.0
                    val c = cos(a).toFloat()
                    val s = sin(a).toFloat()
                    val lx = c * if (c >= 0f) tR else tL
                    val ly = s * if (s >= 0f) tB else tT
                    addVertex(lx, ly, i == 0)
                }
                target.close()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        val scale = pxPerLogicalPx()
        val basePx = currentBaseThresholdPx()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                dragMode = if (directEditEnabled) hitTestHandle(event.x, event.y, cx, cy, basePx, scale) else DragMode.TEST
                if (dragMode == DragMode.TEST) {
                    trailPoints.clear()
                    trailPoints.add(0f to 0f)
                    tracker.reset(0f, 0f, event.eventTime)
                    val eval = tracker.update(
                        deltaX = 0f,
                        deltaY = 0f,
                        eventTimeMillis = event.eventTime,
                        baseThresholdPx = basePx,
                        thresholdShape = thresholdShape,
                        profile = gestureProfile,
                        densityPxPerDp = density,
                    )
                    activeEvaluation = eval
                    onGestureSample?.invoke(eval, false)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (dragMode) {
                    DragMode.TILT -> {
                        val deg = Math.toDegrees(atan2((event.x - cx).toDouble(), -(event.y - cy).toDouble()))
                            .roundToInt()
                            .coerceIn(FlickGestureProfile.MIN_TILT_DEGREES, FlickGestureProfile.MAX_TILT_DEGREES)
                        if (deg != gestureProfile.tiltAngleDegrees) {
                            val updated = gestureProfile.copy(tiltAngleDegrees = deg).normalized()
                            gestureProfile = updated
                            onProfileDragged?.invoke(updated)
                        }
                    }

                    DragMode.UP, DragMode.DOWN, DragMode.LEFT, DragMode.RIGHT -> {
                        val (rx, ry) = FlickGestureTracker.rotateByNegativeTilt(
                            event.x - cx,
                            event.y - cy,
                            gestureProfile.tiltAngleDegrees,
                        )
                        val rawLen = when (dragMode) {
                            DragMode.UP -> -ry / scale
                            DragMode.DOWN -> ry / scale
                            DragMode.LEFT -> -rx / scale
                            DragMode.RIGHT -> rx / scale
                            else -> basePx
                        }
                        val pct = ((rawLen / basePx.coerceAtLeast(1f)) * 100f)
                            .roundToInt()
                            .coerceIn(FlickGestureProfile.MIN_SCALE_PERCENT, FlickGestureProfile.MAX_SCALE_PERCENT)
                        val updated = when {
                            linkDirectionHandles -> gestureProfile.copy(
                                upScalePercent = pct,
                                downScalePercent = pct,
                                leftScalePercent = pct,
                                rightScalePercent = pct,
                            )
                            dragMode == DragMode.UP -> gestureProfile.copy(upScalePercent = pct)
                            dragMode == DragMode.DOWN -> gestureProfile.copy(downScalePercent = pct)
                            dragMode == DragMode.LEFT -> gestureProfile.copy(leftScalePercent = pct)
                            else -> gestureProfile.copy(rightScalePercent = pct)
                        }.normalized()
                        if (updated != gestureProfile) {
                            gestureProfile = updated
                            onProfileDragged?.invoke(updated)
                        }
                    }

                    DragMode.TEST -> {
                        val dx = (event.x - downX) / scale
                        val dy = (event.y - downY) / scale
                        if (trailPoints.size >= MAX_TRAIL_POINTS) {
                            trailPoints.removeAt(0)
                        }
                        trailPoints.add(dx to dy)
                        val eval = tracker.update(
                            deltaX = dx,
                            deltaY = dy,
                            eventTimeMillis = event.eventTime,
                            baseThresholdPx = basePx,
                            thresholdShape = thresholdShape,
                            profile = gestureProfile,
                            densityPxPerDp = density,
                        )
                        activeEvaluation = eval
                        onGestureSample?.invoke(eval, false)
                        invalidate()
                    }

                    DragMode.NONE -> return false
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragMode == DragMode.TEST && event.actionMasked == MotionEvent.ACTION_UP) {
                    val dx = (event.x - downX) / scale
                    val dy = (event.y - downY) / scale
                    val eval = tracker.resolveRelease(
                        deltaX = dx,
                        deltaY = dy,
                        eventTimeMillis = event.eventTime,
                        baseThresholdPx = basePx,
                        thresholdShape = thresholdShape,
                        profile = gestureProfile,
                        densityPxPerDp = density,
                    )
                    activeEvaluation = eval
                    onGestureSample?.invoke(eval, true)
                    onGestureCommitted?.invoke(eval.direction, eval)
                }
                dragMode = DragMode.NONE
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitTestHandle(
        x: Float,
        y: Float,
        cx: Float,
        cy: Float,
        basePx: Float,
        scale: Float,
    ): DragMode {
        val hitRadius = 20f * density
        for (mode in listOf(DragMode.TILT, DragMode.UP, DragMode.DOWN, DragMode.LEFT, DragMode.RIGHT)) {
            val (hx, hy) = handlePosition(mode, cx, cy, basePx, scale)
            if (hypot(x - hx, y - hy) <= hitRadius) return mode
        }
        return DragMode.TEST
    }

    private fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    companion object {
        private const val MAX_TRAIL_POINTS = 48
        private val REFERENCE_RINGS_DP = floatArrayOf(10f, 20f, 30f)
    }
}
