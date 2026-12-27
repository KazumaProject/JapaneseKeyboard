package com.kazumaproject.adaptive_keyboard.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Reusable cached bitmap renderer for the organic-Voronoi keyboard field.
 *
 * Uses half-resolution tile-accelerated SDF while animating or dragging for 60fps responsiveness
 * and crisp near-native resolution when settled. Always call [release] on detach/destroy.
 */
class AdaptiveKeyboardRenderer {

    private var cachedBitmap: Bitmap? = null
    private var pixelBuffer: IntArray = IntArray(0)
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedKeySignature = 0L
    private var cachedLowRes = false

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val returnArrowPath = Path()
    private val popupRect = RectF()
    private val dstRect = Rect()

    fun invalidateCache() {
        cachedKeySignature = 0L
    }

    fun isBitmapAllocatedForTesting(): Boolean = cachedBitmap != null && cachedBitmap?.isRecycled == false

    fun release() {
        val bmp = cachedBitmap
        cachedBitmap = null
        if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
        pixelBuffer = IntArray(0)
        cachedWidth = 0
        cachedHeight = 0
        cachedKeySignature = 0L
    }

    fun drawKeyboard(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        keys: List<AdaptiveKeySpec>,
        layoutKind: AdaptiveLayoutKind,
        settings: AdaptiveSettings,
        theme: AdaptiveRenderTheme,
        labelResolver: (AdaptiveKeySpec) -> String,
        subLabelsResolver: ((AdaptiveKeySpec) -> Map<AdaptiveFlickDirection, Char>?)? = null,
        pressedKeyId: String? = null,
        selectedKeyId: String? = null,
        swapTargetKeyId: String? = null,
        inflateProgress: Float = 1f,
        isInteractingFast: Boolean = false,
        forceFullVisual: Boolean = false,
        showFlickAxesOverlay: Boolean = false,
        popupChar: Char? = null,
        popupAnchorX: Float = 0f,
        popupAnchorY: Float = 0f,
    ) {
        if (widthPx <= 0 || heightPx <= 0 || keys.isEmpty()) return
        val visualMorph = if (forceFullVisual) 1f else settings.effectiveVisualMorphStrength()
        val scale = if (isInteractingFast || inflateProgress < 0.999f) 0.42f else 0.72f
        val targetW = (widthPx * scale).toInt().coerceIn(64, MAX_BAKED_WIDTH)
        val targetH = (heightPx * scale).toInt().coerceIn(48, MAX_BAKED_HEIGHT)
        val effectiveScale = targetW.toFloat() / widthPx.toFloat()

        val sig = computeSignature(
            keys = keys,
            layoutKind = layoutKind,
            targetW = targetW,
            targetH = targetH,
            visualMorph = visualMorph,
            gutterDp = settings.gutterDp,
            cornerDp = settings.cornerRadiusDp,
            theme = theme,
            pressedKeyId = pressedKeyId,
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetKeyId,
            inflateProgress = inflateProgress,
        )

        val needRebake = cachedBitmap == null ||
            cachedBitmap?.isRecycled == true ||
            cachedWidth != targetW ||
            cachedHeight != targetH ||
            cachedKeySignature != sig ||
            (cachedLowRes && !isInteractingFast)

        if (needRebake) {
            bakeField(
                targetW = targetW,
                targetH = targetH,
                density = density,
                scale = effectiveScale,
                keys = keys,
                layoutKind = layoutKind,
                visualMorph = visualMorph,
                settings = settings,
                theme = theme,
                pressedKeyId = pressedKeyId,
                selectedKeyId = selectedKeyId,
                swapTargetKeyId = swapTargetKeyId,
                inflateProgress = inflateProgress,
                sig = sig,
                lowRes = isInteractingFast,
            )
        }

        val bmp = cachedBitmap ?: return
        dstRect.set(0, 0, widthPx, heightPx)
        canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)

        // Draw optional flick axes overlay
        val displayPrepared = CapsuleVoronoiField.prepare(
            keys = keys,
            widthPx = widthPx,
            heightPx = heightPx,
            layoutKind = layoutKind,
            visualMorphStrength = visualMorph,
        )
        if (showFlickAxesOverlay && layoutKind == AdaptiveLayoutKind.TENKEY && inflateProgress > 0.7f) {
            drawFlickAxes(canvas, displayPrepared, widthPx.toFloat(), density, settings.skewFlickEnabled, theme, pressedKeyId, selectedKeyId, subLabelsResolver)
        }

        // Draw rotated key labels
        drawLabels(
            canvas = canvas,
            prepared = displayPrepared,
            density = density,
            layoutKind = layoutKind,
            visualMorph = visualMorph,
            rotateLabels = settings.rotateLabels && (forceFullVisual || settings.visualStyle != com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle.STEALTH),
            theme = theme,
            labelResolver = labelResolver,
            subLabelsResolver = subLabelsResolver,
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetKeyId,
            showFlickGuide = settings.showFlickGuide,
        )

        // Draw active flick/tap preview bubble inside canvas bounds
        if (popupChar != null) {
            drawPopupBubble(canvas, widthPx.toFloat(), heightPx.toFloat(), density, popupChar, popupAnchorX, popupAnchorY, theme)
        }
    }

    private fun bakeField(
        targetW: Int,
        targetH: Int,
        density: Float,
        scale: Float,
        keys: List<AdaptiveKeySpec>,
        layoutKind: AdaptiveLayoutKind,
        visualMorph: Float,
        settings: AdaptiveSettings,
        theme: AdaptiveRenderTheme,
        pressedKeyId: String?,
        selectedKeyId: String?,
        swapTargetKeyId: String?,
        inflateProgress: Float,
        sig: Long,
        lowRes: Boolean,
    ) {
        val neededPixels = targetW * targetH
        if (pixelBuffer.size < neededPixels) {
            pixelBuffer = IntArray(neededPixels)
        }
        if (cachedBitmap == null || cachedBitmap?.isRecycled == true || cachedWidth != targetW || cachedHeight != targetH) {
            cachedBitmap?.takeIf { !it.isRecycled }?.recycle()
            cachedBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            cachedWidth = targetW
            cachedHeight = targetH
        }

        val prepared = CapsuleVoronoiField.prepare(
            keys = keys,
            widthPx = targetW,
            heightPx = targetH,
            layoutKind = layoutKind,
            visualMorphStrength = visualMorph,
        )
        val pxFactor = density * scale
        CapsuleVoronoiField.renderToPixels(
            prepared = prepared,
            width = targetW,
            height = targetH,
            layoutKind = layoutKind,
            palette = theme.fieldPalette,
            gutterPx = settings.gutterDp * pxFactor,
            cornerRadiusPx = settings.cornerRadiusDp * pxFactor,
            padPx = 3f * pxFactor,
            pressedKeyId = pressedKeyId,
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetKeyId,
            inflateProgress = inflateProgress,
            pixels = pixelBuffer,
        )
        cachedBitmap?.setPixels(pixelBuffer, 0, targetW, 0, 0, targetW, targetH)
        cachedKeySignature = sig
        cachedLowRes = lowRes
    }

    private fun drawFlickAxes(
        canvas: Canvas,
        prepared: List<PreparedKeyGeometry>,
        widthPx: Float,
        density: Float,
        skewEnabled: Boolean,
        theme: AdaptiveRenderTheme,
        pressedKeyId: String?,
        selectedKeyId: String?,
        subLabelsResolver: ((AdaptiveKeySpec) -> Map<AdaptiveFlickDirection, Char>?)?,
    ) {
        for (g in prepared) {
            val vecs = g.spec.flickVectors ?: continue
            val validDirs = subLabelsResolver?.invoke(g.spec)?.keys
            val activeVecs = if (skewEnabled) vecs else AdaptiveFlickVectors.defaultForAngle(0f, g.spec.flickScale)
            val isFocused = g.spec.id == pressedKeyId || g.spec.id == selectedKeyId
            val alpha = if (isFocused) 235 else 85
            val color = (theme.accentColor and 0x00FFFFFF) or (alpha shl 24)
            guidePaint.color = color
            guidePaint.strokeWidth = (if (isFocused) 1.8f else 1.0f) * density
            fillPaint.color = color

            val lenFactor = if (isFocused) 0.56f else 0.30f
            val arrowHead = (if (isFocused) 5f else 3f) * density

            for (dir in listOf(
                AdaptiveFlickDirection.LEFT,
                AdaptiveFlickDirection.TOP,
                AdaptiveFlickDirection.RIGHT,
                AdaptiveFlickDirection.BOTTOM,
            )) {
                if (validDirs != null && dir !in validDirs) continue
                val v = activeVecs.forDirection(dir) ?: continue
                val ex = g.cx + v.dx * widthPx * lenFactor
                val ey = g.cy + v.dy * widthPx * lenFactor
                canvas.drawLine(g.cx, g.cy, ex, ey, guidePaint)
                val ang = atan2((ey - g.cy).toDouble(), (ex - g.cx).toDouble())
                canvas.drawLine(
                    ex,
                    ey,
                    (ex - arrowHead * cos(ang - 0.5)).toFloat(),
                    (ey - arrowHead * sin(ang - 0.5)).toFloat(),
                    guidePaint,
                )
                canvas.drawLine(
                    ex,
                    ey,
                    (ex - arrowHead * cos(ang + 0.5)).toFloat(),
                    (ey - arrowHead * sin(ang + 0.5)).toFloat(),
                    guidePaint,
                )
            }
        }
    }

    private fun drawLabels(
        canvas: Canvas,
        prepared: List<PreparedKeyGeometry>,
        density: Float,
        layoutKind: AdaptiveLayoutKind,
        visualMorph: Float,
        rotateLabels: Boolean,
        theme: AdaptiveRenderTheme,
        labelResolver: (AdaptiveKeySpec) -> String,
        subLabelsResolver: ((AdaptiveKeySpec) -> Map<AdaptiveFlickDirection, Char>?)?,
        selectedKeyId: String?,
        swapTargetKeyId: String?,
        showFlickGuide: Boolean,
    ) {
        labelPaint.typeface = theme.typeface
        subLabelPaint.typeface = theme.typeface

        for (g in prepared) {
            val k = g.spec
            val label = labelResolver(k)
            val isSelected = k.id == selectedKeyId || k.id == swapTargetKeyId
            val textSp = when (layoutKind) {
                AdaptiveLayoutKind.TENKEY -> when {
                    label == "↵" || label == "⌫" -> 21f
                    k.role == AdaptiveKeyRole.CHAR && label.length == 1 -> 18f
                    label.length > 2 -> 12f
                    else -> 15.5f
                }
                AdaptiveLayoutKind.QWERTY -> when {
                    label == "↵" || label == "⌫" || label == "⇧" || label == "⬆" || label == "⇪" -> 19f
                    k.role == AdaptiveKeyRole.CHAR && label.length == 1 -> 16.5f
                    label.length > 2 -> 11.5f
                    else -> 14.5f
                }
            }
            labelPaint.textSize = textSp * density
            labelPaint.color = when {
                isSelected -> theme.selectedTextColor
                k.role == AdaptiveKeyRole.ACTION -> theme.actionTextColor
                k.role == AdaptiveKeyRole.SPECIAL -> theme.specialTextColor
                else -> theme.textColor
            }

            canvas.save()
            canvas.translate(g.cx, g.cy)
            if (rotateLabels) {
                canvas.rotate(k.angleDeg * visualMorph)
            }

            when (label) {
                "↵" -> drawReturnArrowIcon(
                    canvas = canvas,
                    density = density,
                    color = labelPaint.color,
                    scale = if (layoutKind == AdaptiveLayoutKind.TENKEY) 1.05f else 0.92f,
                )
                "🌐" -> drawGlobeIcon(
                    canvas = canvas,
                    density = density,
                    color = labelPaint.color,
                    scale = if (layoutKind == AdaptiveLayoutKind.TENKEY) 1.0f else 0.90f,
                )
                "戻" -> drawUndoIcon(
                    canvas = canvas,
                    density = density,
                    color = labelPaint.color,
                    scale = 1.0f,
                )
                else -> {
                    val fm = labelPaint.fontMetrics
                    val baseline = -(fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(label, 0f, baseline, labelPaint)
                }
            }

            // Draw rotated 4-way flick sub-labels when selected in editor or flick guide is enabled
            if (layoutKind == AdaptiveLayoutKind.TENKEY && subLabelsResolver != null && (isSelected || showFlickGuide)) {
                val subs = subLabelsResolver(k)
                if (subs != null) {
                    subLabelPaint.textSize = 9.5f * density
                    subLabelPaint.color = if (isSelected) {
                        (theme.selectedTextColor and 0x00FFFFFF) or (220 shl 24)
                    } else {
                        theme.subTextColor
                    }
                    val subFm = subLabelPaint.fontMetrics
                    val subBase = -(subFm.ascent + subFm.descent) * 0.5f
                    val offX = 18f * density
                    val offY = 16f * density
                    subs[AdaptiveFlickDirection.LEFT]?.let { canvas.drawText(it.toString(), -offX, subBase, subLabelPaint) }
                    subs[AdaptiveFlickDirection.TOP]?.let { canvas.drawText(it.toString(), 0f, -offY + subBase, subLabelPaint) }
                    subs[AdaptiveFlickDirection.RIGHT]?.let { canvas.drawText(it.toString(), offX, subBase, subLabelPaint) }
                    subs[AdaptiveFlickDirection.BOTTOM]?.let { canvas.drawText(it.toString(), 0f, offY + subBase, subLabelPaint) }
                }
            }

            canvas.restore()
        }
    }

    private fun drawReturnArrowIcon(
        canvas: Canvas,
        density: Float,
        color: Int,
        scale: Float,
    ) {
        val unit = density * scale
        val leftX = -7.5f * unit
        val rightX = 7.5f * unit
        val topY = -4.5f * unit
        val bottomY = 2.5f * unit
        val head = 4.2f * unit

        guidePaint.color = color
        guidePaint.strokeWidth = 2.2f * unit
        returnArrowPath.reset()
        returnArrowPath.moveTo(rightX, topY)
        returnArrowPath.lineTo(rightX, bottomY)
        returnArrowPath.lineTo(leftX, bottomY)
        canvas.drawPath(returnArrowPath, guidePaint)

        returnArrowPath.reset()
        returnArrowPath.moveTo(leftX + head, bottomY - head)
        returnArrowPath.lineTo(leftX, bottomY)
        returnArrowPath.lineTo(leftX + head, bottomY + head)
        canvas.drawPath(returnArrowPath, guidePaint)
    }

    private fun drawGlobeIcon(
        canvas: Canvas,
        density: Float,
        color: Int,
        scale: Float,
    ) {
        val r = 8.5f * density * scale
        guidePaint.color = color
        guidePaint.strokeWidth = 1.5f * density * scale
        canvas.drawCircle(0f, 0f, r, guidePaint)
        canvas.drawLine(-r, 0f, r, 0f, guidePaint)
        canvas.drawLine(-r * 0.85f, -r * 0.45f, r * 0.85f, -r * 0.45f, guidePaint)
        canvas.drawLine(-r * 0.85f, r * 0.45f, r * 0.85f, r * 0.45f, guidePaint)
        popupRect.set(-r * 0.48f, -r, r * 0.48f, r)
        canvas.drawOval(popupRect, guidePaint)
    }

    private fun drawUndoIcon(
        canvas: Canvas,
        density: Float,
        color: Int,
        scale: Float,
    ) {
        val u = density * scale
        guidePaint.color = color
        guidePaint.strokeWidth = 2.0f * u
        returnArrowPath.reset()
        returnArrowPath.moveTo(-6.5f * u, -2.5f * u)
        returnArrowPath.lineTo(2.0f * u, -2.5f * u)
        popupRect.set(-2.5f * u, -2.5f * u, 6.5f * u, 6.5f * u)
        returnArrowPath.arcTo(popupRect, -90f, 180f, false)
        returnArrowPath.lineTo(-1.0f * u, 6.5f * u)
        canvas.drawPath(returnArrowPath, guidePaint)

        returnArrowPath.reset()
        returnArrowPath.moveTo(-2.8f * u, -6.2f * u)
        returnArrowPath.lineTo(-6.5f * u, -2.5f * u)
        returnArrowPath.lineTo(-2.8f * u, 1.2f * u)
        canvas.drawPath(returnArrowPath, guidePaint)
    }

    private fun drawPopupBubble(
        canvas: Canvas,
        widthPx: Float,
        heightPx: Float,
        density: Float,
        ch: Char,
        anchorX: Float,
        anchorY: Float,
        theme: AdaptiveRenderTheme,
    ) {
        val half = 22f * density
        val radius = 12f * density
        val cx = anchorX.coerceIn(half + 4f * density, widthPx - half - 4f * density)
        val cy = anchorY.coerceIn(half + 4f * density, heightPx - half - 4f * density)
        popupRect.set(cx - half, cy - half, cx + half, cy + half)

        fillPaint.color = theme.popupBgColor
        canvas.drawRoundRect(popupRect, radius, radius, fillPaint)

        guidePaint.color = theme.popupBorderColor
        guidePaint.strokeWidth = 1.6f * density
        canvas.drawRoundRect(popupRect, radius, radius, guidePaint)

        labelPaint.textSize = 21f * density
        labelPaint.color = theme.textColor
        val fm = labelPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(ch.toString(), cx, baseline, labelPaint)
    }

    private fun computeSignature(
        keys: List<AdaptiveKeySpec>,
        layoutKind: AdaptiveLayoutKind,
        targetW: Int,
        targetH: Int,
        visualMorph: Float,
        gutterDp: Float,
        cornerDp: Float,
        theme: AdaptiveRenderTheme,
        pressedKeyId: String?,
        selectedKeyId: String?,
        swapTargetKeyId: String?,
        inflateProgress: Float,
    ): Long {
        var h = 1125899906842597L
        fun mix(v: Long) { h = h * 31L + v }
        mix(layoutKind.ordinal.toLong())
        mix(targetW.toLong())
        mix(targetH.toLong())
        mix((visualMorph * 1000f).toLong())
        mix((gutterDp * 100f).toLong())
        mix((cornerDp * 100f).toLong())
        mix(theme.fieldPalette.backgroundArgb.toLong())
        mix(theme.fieldPalette.keyArgb.toLong())
        mix(theme.fieldPalette.specialKeyArgb.toLong())
        mix(theme.fieldPalette.actionKeyArgb.toLong())
        mix(theme.fieldPalette.pressedKeyArgb.toLong())
        mix(theme.fieldPalette.selectedKeyArgb.toLong())
        mix(theme.fieldPalette.borderArgb.toLong())
        mix((pressedKeyId ?: "").hashCode().toLong())
        mix((selectedKeyId ?: "").hashCode().toLong())
        mix((swapTargetKeyId ?: "").hashCode().toLong())
        mix((inflateProgress * 500f).toLong())
        for (k in keys) {
            mix(k.id.hashCode().toLong())
            mix(k.role.ordinal.toLong())
            mix((k.x * 10000f).toLong())
            mix((k.y * 10000f).toLong())
            mix((k.sizeWeight * 1000f).toLong())
            mix((k.angleDeg * 100f).toLong())
            mix((k.halfSegX * 10000f).toLong())
            mix((k.halfSegY * 10000f).toLong())
        }
        return h
    }

    companion object {
        private const val MAX_BAKED_WIDTH = 960
        private const val MAX_BAKED_HEIGHT = 480
    }
}
