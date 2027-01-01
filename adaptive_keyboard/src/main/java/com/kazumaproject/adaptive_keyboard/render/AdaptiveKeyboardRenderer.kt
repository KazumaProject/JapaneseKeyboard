package com.kazumaproject.adaptive_keyboard.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.TypedValue
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
import com.kazumaproject.adaptive_keyboard.geometry.isSelectedForEditing
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.ManualKeyFrame
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.core.domain.extensions.KEY_ENGLISH_SIZE
import com.kazumaproject.core.domain.extensions.KEY_JAPANESE_SIZE
import com.kazumaproject.core.domain.extensions.KEY_NUMBER_SIZE
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.ui.skin.KeyboardSkin
import com.kazumaproject.core.ui.skin.SkinKeyRole
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Draws standard key faces in Stealth mode and a cached Voronoi field for fitted layouts.
 *
 * Uses half-resolution tile-accelerated SDF while animating or dragging for 60fps responsiveness
 * and crisp near-native resolution when settled. Always call [release] on detach/destroy.
 */
class AdaptiveKeyboardRenderer(context: Context) {
    private val icons = AdaptiveKeyIcons(context)
    private val resources = context.resources
    private val metrics = resources.displayMetrics

    private var stealthLayout: StealthKeyLayout? = null
    private var cachedBitmap: Bitmap? = null
    private var pixelBuffer: IntArray = IntArray(0)
    private var pixelOwners = ByteArray(0)
    private var pressedPixels = IntArray(0)
    private var bounds = emptyArray<Rect>()
    private var cachedKeyIds: List<String> = emptyList()
    private var pressed = BooleanArray(0)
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
    private val popupRect = RectF()
    private val dstRect = Rect()

    /** Capture the rendered extent once, including any custom sizing or split side key. */
    internal fun keyFrame(anchor: AdaptiveKeySpec, indices: List<Int>, gutterPx: Float): ManualKeyFrame? {
        val box = Rect()
        for (i in indices) bounds.getOrNull(i)?.let { box.union(it) }
        if (box.isEmpty || cachedWidth == 0 || cachedHeight == 0) return null
        // The owner map includes the antialiased fringe on either side of the gutter.
        val inset = gutterPx * cachedWidth / dstRect.width() * 0.5f - CapsuleVoronoiField.AA_PX
        return ManualKeyFrame(
            anchor.x - (box.left - inset - 0.5f) / cachedWidth,
            anchor.y - (box.top - inset - 0.5f) / cachedHeight,
            (box.right + inset - 0.5f) / cachedWidth - anchor.x,
            (box.bottom + inset - 0.5f) / cachedHeight - anchor.y,
        ).takeIf { it.isValid() }
    }

    fun invalidateCache() {
        cachedKeySignature = 0L
    }

    fun isBitmapAllocatedForTesting(): Boolean = cachedBitmap != null && cachedBitmap?.isRecycled == false

    internal fun keyBoundsInView(keyId: String, index: Int, viewWidth: Int, viewHeight: Int): RectF? {
        if (cachedWidth <= 0 || cachedHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        if (cachedKeyIds.getOrNull(index) != keyId) return null
        val box = bounds.getOrNull(index) ?: return null
        if (box.isEmpty) return null
        val sx = viewWidth.toFloat() / cachedWidth.toFloat()
        val sy = viewHeight.toFloat() / cachedHeight.toFloat()
        return RectF(box.left * sx, box.top * sy, box.right * sx, box.bottom * sy)
    }

    fun release() {
        icons.clear()
        stealthLayout = null
        val bmp = cachedBitmap
        cachedBitmap = null
        if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
        pixelBuffer = IntArray(0)
        bounds = emptyArray()
        cachedKeyIds = emptyList()
        pixelOwners = ByteArray(0)
        pressedPixels = IntArray(0)
        pressed = BooleanArray(0)
        cachedWidth = 0
        cachedHeight = 0
        cachedKeySignature = 0L
    }

    internal fun stealthLayoutFor(
        keys: List<AdaptiveKeySpec>,
        kind: AdaptiveLayoutKind,
        width: Int,
        height: Int,
        density: Float,
        appearance: AdaptiveKeyAppearance,
    ): StealthKeyLayout = stealthLayout?.takeIf {
        it.keys === keys && it.width == width && it.height == height &&
            it.kind == kind && it.density == density && it.appearance == appearance
    } ?: StealthKeyLayout(resources, kind, keys, width, height, density, appearance).also { stealthLayout = it }

    fun drawKeyboard(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        keys: List<AdaptiveKeySpec>,
        layoutKind: AdaptiveLayoutKind,
        settings: AdaptiveSettings,
        theme: AdaptiveRenderTheme,
        labelResolver: ((AdaptiveKeySpec) -> String)? = null,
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
        appearance: AdaptiveKeyAppearance = AdaptiveKeyAppearance(),
        iconResolver: ((AdaptiveKeySpec) -> Int?)? = null,
        isKeyPressed: ((Int) -> Boolean)? = null,
    ) {
        if (widthPx <= 0 || heightPx <= 0 || keys.isEmpty()) return
        dstRect.set(0, 0, widthPx, heightPx)
        // The standard grid cannot represent Sumire's multi-row keys. Its child views
        // provide the labels, and the field uses the unwarped anchors in Stealth.
        if (labelResolver != null && !forceFullVisual && settings.visualStyle == AdaptiveVisualStyle.STEALTH) {
            // The editor and report always show the actual touch targets. Only the input
            // keyboard and its preview switch to standard, unwarped key faces.
            if (cachedBitmap != null) release()
            val layout = stealthLayoutFor(keys, layoutKind, widthPx, heightPx, density, appearance)
            layout.draw(canvas, theme, pressedKeyId)
            drawLabels(
                canvas = canvas,
                keys = keys,
                prepared = null,
                stealth = layout,
                density = density,
                layoutKind = layoutKind,
                visualMorph = 0f,
                rotateLabels = false,
                theme = theme,
                labelResolver = labelResolver,
                iconResolver = iconResolver,
                subLabelsResolver = subLabelsResolver,
                selectedKeyId = null,
                swapTargetKeyId = null,
                showFlickGuide = settings.showFlickGuide || appearance.showFlickGuide,
                appearance = appearance,
                gutterPx = 0f,
            )
            if (popupChar != null) {
                val index = keys.indexOfFirst { it.id == pressedKeyId }
                if (index >= 0) {
                    // Retain the tap/flick offset relative to the visible key.
                    val key = keys[index]
                    val box = layout.bounds[index]
                    drawPopupBubble(
                        canvas, widthPx.toFloat(), heightPx.toFloat(), density, popupChar,
                        box.exactCenterX() + (popupAnchorX - key.x * widthPx),
                        box.exactCenterY() + (popupAnchorY - key.y * heightPx), theme,
                    )
                }
            }
            return
        }
        stealthLayout = null
        val visualMorph = if (forceFullVisual) 1f else settings.effectiveVisualMorphStrength()
        val scale = when {
            // Only the editor rebuilds the field on every drag. Limit its bitmap
            // while moving, keeping text at display resolution and refining on release.
            isInteractingFast && selectedKeyId != null -> minOf(0.42f, 200f / widthPx)
            isInteractingFast || inflateProgress < 0.999f -> 0.42f
            else -> 0.72f
        }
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
            numberSymbolKeyGapDp = appearance.numberSymbolKeyGapDp,
            cornerDp = settings.cornerRadiusDp,
            theme = theme,
            pxFactor = density * effectiveScale,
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
                numberSymbolKeyGapDp = appearance.numberSymbolKeyGapDp,
                theme = theme,
                selectedKeyId = selectedKeyId,
                swapTargetKeyId = swapTargetKeyId,
                inflateProgress = inflateProgress,
                sig = sig,
                lowRes = isInteractingFast,
            )
        }

        val bmp = cachedBitmap ?: return
        // Sumire can have a highlighted mode and one or more pressed keys at once.
        for (index in keys.indices) {
            val down = isKeyPressed?.invoke(index) ?: (keys[index].id == pressedKeyId)
            if (down != pressed[index]) {
                swapColors(index)
                pressed[index] = down
            }
        }
        canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)

        // Sumire uses its own key views for labels, guides and icons.
        if (labelResolver == null) return

        // Draw optional flick axes overlay
        val displayPrepared = CapsuleVoronoiField.prepare(
            keys = keys,
            widthPx = widthPx,
            heightPx = heightPx,
            layoutKind = layoutKind,
            visualMorphStrength = visualMorph,
        )
        // Draw the moving face at display resolution. A low-resolution outline
        // would visibly gain or lose a few pixels as it crosses the bitmap grid.
        if (isInteractingFast && selectedKeyId != null) {
            val inset = settings.gutterDp * density / 2f
            val radius = settings.cornerRadiusDp * density * 0.8f
            val palette = theme.fieldPalette
            val border = palette.borderWidthPx ?: (widthPx * 0.002f)
            for (g in displayPrepared) {
                val frame = g.frame ?: continue
                if (!g.spec.isSelectedForEditing(selectedKeyId, null)) continue
                val pairInset = appearance.numberSymbolKeyGapDp * density / 2f
                val split = layoutKind == AdaptiveLayoutKind.TENKEY && !appearance.useThreeStateKeyboard
                val left = if (split && g.spec.id == AdaptivePresets.KEY_ID_SYM) pairInset else inset
                val right = if (split && g.spec.id == AdaptivePresets.KEY_ID_NUMBER) pairInset else inset
                popupRect.set(frame.left + left, frame.top + inset, frame.right - right, frame.bottom - inset)
                fillPaint.color = palette.borderArgb
                canvas.drawRoundRect(popupRect, radius, radius, fillPaint)
                popupRect.inset(border, border)
                fillPaint.color = palette.selectedKeyArgb
                canvas.drawRoundRect(popupRect, radius, radius, fillPaint)
            }
        }

        if (showFlickAxesOverlay && layoutKind == AdaptiveLayoutKind.TENKEY && inflateProgress > 0.7f) {
            drawFlickAxes(canvas, displayPrepared, widthPx.toFloat(), density, settings.skewFlickEnabled, theme, pressedKeyId, selectedKeyId, subLabelsResolver)
        }

        // Draw rotated key labels
        drawLabels(
            canvas = canvas,
            keys = keys,
            prepared = displayPrepared,
            appearance = appearance,
            gutterPx = settings.gutterDp * density,
            density = density,
            layoutKind = layoutKind,
            visualMorph = visualMorph,
            rotateLabels = settings.rotateLabels,
            theme = theme,
            labelResolver = labelResolver,
            iconResolver = iconResolver,
            subLabelsResolver = subLabelsResolver,
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetKeyId,
            showFlickGuide = settings.showFlickGuide || appearance.showFlickGuide,
        )

        // Draw active flick/tap preview bubble inside canvas bounds
        if (popupChar != null) {
            drawPopupBubble(canvas, widthPx.toFloat(), heightPx.toFloat(), density, popupChar, popupAnchorX, popupAnchorY, theme)
        }
    }

    private fun swapColors(index: Int) {
        val box = bounds.getOrNull(index) ?: return
        if (box.isEmpty) return
        val bitmap = cachedBitmap ?: return
        for (y in box.top until box.bottom) {
            val start = y * cachedWidth + box.left
            for (i in start until start + box.width()) {
                if (pixelOwners[i].toInt() != index) continue
                val previous = pixelBuffer[i]
                pixelBuffer[i] = pressedPixels[i]
                pressedPixels[i] = previous
            }
        }
        bitmap.setPixels(
            pixelBuffer, box.top * cachedWidth + box.left, cachedWidth,
            box.left, box.top, box.width(), box.height(),
        )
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
        selectedKeyId: String?,
        swapTargetKeyId: String?,
        inflateProgress: Float,
        sig: Long,
        lowRes: Boolean,
        numberSymbolKeyGapDp: Int,
    ) {
        val neededPixels = targetW * targetH
        if (pixelBuffer.size < neededPixels) {
            pixelBuffer = IntArray(neededPixels)
            pixelOwners = ByteArray(neededPixels)
            pressedPixels = IntArray(neededPixels)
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
            palette = theme.fieldPalette.let { palette ->
                palette.borderWidthPx?.let { palette.copy(borderWidthPx = it * scale) } ?: palette
            },
            gutterPx = settings.gutterDp * pxFactor,
            numberSymbolKeyGapPx = numberSymbolKeyGapDp * pxFactor,
            cornerRadiusPx = settings.cornerRadiusDp * pxFactor,
            padPx = 3f * pxFactor,
            pressedPixels = pressedPixels,
            ownerOut = pixelOwners,
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetKeyId,
            inflateProgress = inflateProgress,
            pixels = pixelBuffer,
        )
        val bitmap = requireNotNull(cachedBitmap)
        bounds = Array(keys.size) { Rect() }
        val width = bitmap.width
        for (y in 0 until bitmap.height) {
            for (x in 0 until width) {
                val owner = pixelOwners[y * width + x].toInt()
                if (owner < 0) continue
                bounds[owner].union(x, y, x + 1, y + 1)
                if (lowRes && selectedKeyId != null && keys[owner].manualFrame != null &&
                    keys[owner].isSelectedForEditing(selectedKeyId, null)
                ) pixelBuffer[y * width + x] = theme.fieldPalette.backgroundArgb
            }
        }
        theme.skin?.let { skin ->
            drawSkinSurfaces(bitmap, skin, keys, layoutKind, scale, selectedKeyId, swapTargetKeyId)
        }
        bitmap.setPixels(pixelBuffer, 0, targetW, 0, 0, targetW, targetH)
        cachedKeyIds = keys.map { it.id }
        pressed = BooleanArray(keys.size)
        cachedKeySignature = sig
        cachedLowRes = lowRes
    }

    // Reuse the skin's actual key drawables, including gradients and artwork, while keeping
    // the fitted outline. The field bitmap doubles as scratch space only during a full bake.
    private fun drawSkinSurfaces(
        bitmap: Bitmap,
        skin: KeyboardSkin,
        keys: List<AdaptiveKeySpec>,
        kind: AdaptiveLayoutKind,
        scale: Float,
        selected: String?,
        swapTarget: String?,
    ) {
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        val pixels = IntArray(bounds.maxOf { it.width() * it.height() })
        val qwerty = kind == AdaptiveLayoutKind.QWERTY
        val drawables = mutableMapOf<SkinKeyRole, Drawable>()
        for ((index, key) in keys.withIndex()) {
            val box = bounds[index]
            if (box.isEmpty || key.isSelectedForEditing(selected, swapTarget)) continue
            val role = skin.roleForKey(key, qwerty)
            val drawable = drawables.getOrPut(role) { skin.keyDrawable(resources, qwerty, role) }
            val w = box.width()
            val h = box.height()
            drawable.setBounds(0, 0, (w / scale).toInt(), (h / scale).toInt())
            val save = canvas.save()
            canvas.clipRect(0f, 0f, w / scale, h / scale)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            drawable.draw(canvas)
            canvas.restoreToCount(save)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            // Night skins leave the character face transparent to reveal the illustrated backdrop.
            val transparentFace = skin.drawsKeyboardBackdrop && pixels[h / 2 * w + w / 2] == Color.TRANSPARENT
            for (y in 0 until h) {
                val start = (box.top + y) * cachedWidth + box.left
                for (x in 0 until w) {
                    val pos = start + x
                    if (pixelOwners[pos].toInt() != index) continue
                    val color = pixels[y * w + x]
                    if (transparentFace ||
                        (color != Color.TRANSPARENT && Color.alpha(pixelBuffer[pos]) >= Color.alpha(color))
                    ) {
                        pixelBuffer[pos] = color
                    }
                }
            }
        }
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
                val dx = v.dx * widthPx * lenFactor
                val dy = v.dy * widthPx * lenFactor
                var scale = 1f
                if (selectedKeyId != null) {
                    // In the editor a dragged key can be narrower than its flick arrow.
                    // Stop at the rendered cell boundary, before the neighboring label.
                    val length = hypot(dx, dy)
                    while (scale * length > arrowHead) {
                        val x = ((g.cx + dx * scale) * cachedWidth / dstRect.width()).toInt()
                        val y = ((g.cy + dy * scale) * cachedHeight / dstRect.height()).toInt()
                        if (x in 0 until cachedWidth && y in 0 until cachedHeight &&
                            pixelOwners[y * cachedWidth + x].toInt() == g.index
                        ) break
                        scale -= density / length
                    }
                    if (scale * length <= arrowHead) continue
                }
                val ex = g.cx + dx * scale
                val ey = g.cy + dy * scale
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
        keys: List<AdaptiveKeySpec>,
        prepared: List<PreparedKeyGeometry>?,
        stealth: StealthKeyLayout? = null,
        density: Float,
        layoutKind: AdaptiveLayoutKind,
        visualMorph: Float,
        rotateLabels: Boolean,
        theme: AdaptiveRenderTheme,
        labelResolver: (AdaptiveKeySpec) -> String,
        iconResolver: ((AdaptiveKeySpec) -> Int?)?,
        subLabelsResolver: ((AdaptiveKeySpec) -> Map<AdaptiveFlickDirection, Char>?)?,
        selectedKeyId: String?,
        swapTargetKeyId: String?,
        showFlickGuide: Boolean,
        appearance: AdaptiveKeyAppearance,
        gutterPx: Float,
    ) {
        labelPaint.typeface = theme.typeface
        subLabelPaint.typeface = theme.typeface
        val tenKey = layoutKind == AdaptiveLayoutKind.TENKEY
        val keyWidth = (dstRect.width() / (if (tenKey) 5f else 10f) - gutterPx).toInt().coerceAtLeast(1)
        val keyHeight = (dstRect.height() / 4f - gutterPx).toInt().coerceAtLeast(1)
        val splitWidth = ((keyWidth - appearance.numberSymbolKeyGapDp * density) / 2).toInt().coerceAtLeast(1)
        val centerSp = appearance.keyTextSizeSp ?: when {
            !tenKey -> 18f
            showFlickGuide -> 11f
            appearance.inputMode == InputMode.ModeEnglish -> KEY_ENGLISH_SIZE
            appearance.inputMode == InputMode.ModeNumber -> KEY_NUMBER_SIZE
            else -> KEY_JAPANESE_SIZE
        }
        val centerPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, centerSp, metrics)
        val specialPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, appearance.specialKeyTextSizeSp, metrics)
        subLabelPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, appearance.guideTextSizeSp ?: (11f * 0.6f), metrics
        )

        val boxes = stealth?.bounds ?: bounds
        val scaleX = if (prepared == null) 1f else dstRect.width().toFloat() / cachedWidth
        val scaleY = if (prepared == null) 1f else dstRect.height().toFloat() / cachedHeight
        for ((index, k) in keys.withIndex()) {
            val box = boxes[index]
            val cx: Float
            val cy: Float
            if (stealth != null) {
                cx = box.exactCenterX()
                cy = box.exactCenterY()
            } else {
                val geometry = requireNotNull(prepared)[index]
                cx = geometry.cx
                cy = geometry.cy
            }
            val label = labelResolver(k)
            val isSelected = k.isSelectedForEditing(selectedKeyId, swapTargetKeyId)
            labelPaint.color = when {
                isSelected -> theme.selectedTextColor
                else -> theme.labelColor(k)
            }

            canvas.save()
            canvas.translate(cx, cy)
            if (rotateLabels) {
                canvas.rotate(k.angleDeg * visualMorph)
            }

            val splitSideKey = tenKey && !appearance.useThreeStateKeyboard &&
                (k.id == AdaptivePresets.KEY_ID_SYM || k.id == AdaptivePresets.KEY_ID_NUMBER)
            val iconDrawn = icons.draw(
                canvas, layoutKind, if (iconResolver == null) k.id else "", label,
                if (prepared == null) box.width() else if (splitSideKey) splitWidth else keyWidth,
                if (prepared == null) box.height() else keyHeight,
                labelPaint.color, theme, appearance, overrideResId = iconResolver?.invoke(k),
            )
            val subs = if (tenKey && (isSelected || showFlickGuide)) subLabelsResolver?.invoke(k) else null
            var offX = 18f * density
            var offY = 16f * density
            if (!iconDrawn) {
                val special = k.role != AdaptiveKeyRole.CHAR ||
                    k.id == AdaptivePresets.KEY_ID_TOUTEN || k.id == AdaptivePresets.KEY_ID_KUTEN
                labelPaint.textSize = if (special) specialPx else centerPx
                val fm = labelPaint.fontMetrics
                // Keep the requested sp size when it fits. Reserve room for the guides and
                // scale the whole group together so a large center cannot cover a direction.
                var width = labelPaint.measureText(label)
                var height = fm.descent - fm.ascent
                if (subs != null) {
                    val guide = subLabelPaint.fontSpacing
                    offX = maxOf(offX, (width + guide) / 2f + density)
                    offY = maxOf(offY, (height + guide) / 2f + density)
                    width = 2f * offX + guide
                    height = 2f * offY + guide
                }
                val roomX = minOf(cx - box.left * scaleX, box.right * scaleX - cx)
                val roomY = minOf(cy - box.top * scaleY, box.bottom * scaleY - cy)
                val fit = minOf(
                    1f,
                    (roomX * 2f - 2f).coerceAtLeast(1f) / width,
                    (roomY * 2f - 2f).coerceAtLeast(1f) / height,
                )
                if (fit < 1f) canvas.scale(fit, fit)
                val baseline = -(fm.ascent + fm.descent) * 0.5f
                canvas.drawText(label, 0f, baseline, labelPaint)
            }

            // Draw rotated 4-way flick sub-labels when selected in editor or flick guide is enabled
            if (subs != null) {
                subLabelPaint.color = if (isSelected) {
                    (theme.selectedTextColor and 0x00FFFFFF) or (220 shl 24)
                } else {
                    theme.subTextColor
                }
                val subFm = subLabelPaint.fontMetrics
                val subBase = -(subFm.ascent + subFm.descent) * 0.5f
                subs[AdaptiveFlickDirection.LEFT]?.let { canvas.drawText(it.toString(), -offX, subBase, subLabelPaint) }
                subs[AdaptiveFlickDirection.TOP]?.let { canvas.drawText(it.toString(), 0f, -offY + subBase, subLabelPaint) }
                subs[AdaptiveFlickDirection.RIGHT]?.let { canvas.drawText(it.toString(), offX, subBase, subLabelPaint) }
                subs[AdaptiveFlickDirection.BOTTOM]?.let { canvas.drawText(it.toString(), 0f, offY + subBase, subLabelPaint) }
            }

            canvas.restore()
        }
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
        labelPaint.color = theme.popupTextColor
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
        numberSymbolKeyGapDp: Int,
        cornerDp: Float,
        theme: AdaptiveRenderTheme,
        pxFactor: Float,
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
        mix(numberSymbolKeyGapDp.toLong())
        mix((cornerDp * 100f).toLong())
        mix(theme.fieldPalette.hashCode().toLong())
        mix(theme.skin.hashCode().toLong())
        mix(pxFactor.toBits().toLong())
        mix((selectedKeyId ?: "").hashCode().toLong())
        mix((swapTargetKeyId ?: "").hashCode().toLong())
        mix((inflateProgress * 500f).toLong())
        for (k in keys) {
            mix(k.id.hashCode().toLong())
            mix(k.role.ordinal.toLong())
            mix(k.manualFrame.hashCode().toLong())
            mix(k.baseX.toBits().toLong())
            mix(k.baseY.toBits().toLong())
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
