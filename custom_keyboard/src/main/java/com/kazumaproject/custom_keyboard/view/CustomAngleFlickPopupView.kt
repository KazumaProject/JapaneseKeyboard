package com.kazumaproject.custom_keyboard.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.toColorInt
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.custom_keyboard.data.CircularFlickDirection
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickPopupColorTheme
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.ShapeType
import com.kazumaproject.custom_keyboard.data.getDirectionForAngle
import kotlin.math.cos
import kotlin.math.sin

class CustomAngleFlickPopupView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), KeyboardFontAware {

    // ... (PaintやThemeの定義は変更なし) ...
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val targetHighlightPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val centerCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val centerHighlightPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private var colorTheme: FlickPopupColorTheme = FlickPopupColorTheme(
        segmentColor = "#E0E0E0".toColorInt(),
        segmentHighlightGradientStartColor = "#00BCD4".toColorInt(),
        segmentHighlightGradientEndColor = "#4DD0E1".toColorInt(),
        centerGradientStartColor = "#FAFAFA".toColorInt(),
        centerGradientEndColor = "#F5F5F5".toColorInt(),
        centerHighlightGradientStartColor = "#00E676".toColorInt(),
        centerHighlightGradientEndColor = "#69F0AE".toColorInt(),
        separatorColor = "#BDBDBD".toColorInt(),
        textColor = Color.BLACK
    )

    init {
        setKeyboardFont(KeyboardFontApplicator.processSnapshot)
        applyThemeToPaints()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        KeyboardFontApplicator.apply(textPaint, snapshot)
        invalidate()
    }

    private var currentFlickDirection = CircularFlickDirection.TAP
    private val characterMap = mutableMapOf<CircularFlickDirection, FlickAction>()
    private val directionRanges = mutableMapOf<CircularFlickDirection, Pair<Float, Float>>()
    private val targetPositions = mutableMapOf<CircularFlickDirection, PointF>()
    private val segmentPaths = mutableMapOf<CircularFlickDirection, Path>()
    private var isFullUIModeActive = false
    private var shapeType: ShapeType = ShapeType.CIRCLE
    private var mapSwitchDirection: CircularFlickDirection? = null
    private var showMapSwitchLabel = false
    private var mapSwitchLabel: String? = null
    private var inputTextTransform: (String) -> String = { it }

    // --- Size Properties ---
    // デフォルト値を設定（後で setUiSize で上書き可能）
    private var centerCircleRadius = 60f
    private var orbitRadius = 160f

    var preferredWidth = (orbitRadius * 2).toInt()
        private set
    var preferredHeight = (orbitRadius * 2).toInt()
        private set

    // --- Configuration Methods ---

    // ★削除または空にする: Viewは感度(Sensitivity)を知る必要がなくなりました
    // 感度はController側で判定に使用します
    // fun setFlickSensitivity(sensitivity: Float) { ... }

    fun setUiSize(orbit: Float, centerRadius: Float, newTextSize: Float) {
        this.orbitRadius = orbit
        this.centerCircleRadius = centerRadius // ここで見た目のサイズを固定
        this.textPaint.textSize = newTextSize
        updateSizesAndRequestLayout()
    }

    // ... (setCustomRanges, setShapeType, setColors などは変更なし) ...

    fun setCustomRanges(ranges: Map<CircularFlickDirection, Pair<Float, Float>>) {
        directionRanges.clear()
        directionRanges.putAll(ranges)
        if (width > 0 && height > 0) {
            recalculateUiComponents()
        }
        invalidate()
    }

    fun setShapeType(type: ShapeType) {
        if (this.shapeType != type) {
            this.shapeType = type
            recalculateUiComponents()
            invalidate()
        }
    }

    fun setColors(theme: FlickPopupColorTheme) {
        this.colorTheme = theme
        applyThemeToPaints()
        if (width > 0) updateShaders()
        invalidate()
    }

    fun setCharacterMap(map: Map<CircularFlickDirection, FlickAction>) {
        characterMap.clear()
        characterMap.putAll(map)
        invalidate()
    }

    fun updateFlickDirection(direction: CircularFlickDirection) {
        if (currentFlickDirection != direction) {
            currentFlickDirection = direction
            invalidate()
        }
    }

    fun setFullUIMode(isActive: Boolean) {
        isFullUIModeActive = isActive
        invalidate()
    }

    fun setMapSwitchDirection(direction: CircularFlickDirection?) {
        mapSwitchDirection = direction?.takeIf { it != CircularFlickDirection.TAP }
        invalidate()
    }

    fun setMapSwitchLabelEnabled(enabled: Boolean) {
        if (showMapSwitchLabel == enabled) return
        showMapSwitchLabel = enabled
        invalidate()
    }

    fun setMapSwitchLabel(label: String?) {
        mapSwitchLabel = label
        invalidate()
    }

    fun setInputTextTransform(transform: (String) -> String) {
        inputTextTransform = transform
        invalidate()
    }

    // --- Drawing Logic ---
    // (onMeasure, onSizeChanged, onDraw, updateShaders などは既存のままでOK)
    // ※ createPathForDirection 内で centerCircleRadius が使われますが、
    //    setUiSizeで固定値が入るようになるため、判定感度が変わっても見た目は変わりません。

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(preferredWidth, preferredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShaders()
        recalculateUiComponents()
    }

    private var skinId = KeyboardSkinId.DEFAULT
    private var selectedTextColor: Int? = null
    private var cachedSkinId: KeyboardSkinId? = null
    private var cachedNormalCellDrawable: android.graphics.drawable.Drawable? = null
    private var cachedSelectedCellDrawable: android.graphics.drawable.Drawable? = null
    private val skinLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun applyPopupViewStyle(style: com.kazumaproject.core.data.popup.PopupViewStyle) {
        if (skinId != style.skinId) {
            cachedSkinId = null
            cachedNormalCellDrawable = null
            cachedSelectedCellDrawable = null
        }
        skinId = style.skinId
        selectedTextColor = style.selectionTextColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // These cells draw cached drawables directly, so no Drawable.Callback owns their frames.
        if (skinId == KeyboardSkinId.FEVER && com.kazumaproject.core.ui.skin.FeverKeyPulse.hasMotionSession && isShown) postInvalidateOnAnimation()
        super.onDraw(canvas)
        KeyboardSkinRegistry.find(skinId)?.let { skin ->
            if (cachedSkinId != skinId) {
                cachedSkinId = skinId
                cachedNormalCellDrawable = skin.popupDrawable(resources, com.kazumaproject.core.ui.skin.PopupDirection.CENTER, false)
                cachedSelectedCellDrawable = skin.popupDrawable(resources, com.kazumaproject.core.ui.skin.PopupDirection.CENTER, true)
            }
            fun cell(label: String, x: Float, y: Float, selected: Boolean) {
                if (label.isEmpty()) return
                val half = centerCircleRadius
                val drawable = if (selected) cachedSelectedCellDrawable else cachedNormalCellDrawable
                drawable?.apply {
                    setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
                    draw(canvas)
                }
                skinLabelPaint.set(textPaint)
                skinLabelPaint.color = if (selected) skin.palette.selectionText else skin.palette.text
                skinLabelPaint.typeface = Typeface.DEFAULT
                canvas.drawText(label, x, y - (skinLabelPaint.ascent() + skinLabelPaint.descent()) / 2, skinLabelPaint)
            }
            targetPositions.forEach { (direction, position) ->
                if (isFullUIModeActive || currentFlickDirection == direction) {
                    val label = if (direction == mapSwitchDirection && showMapSwitchLabel)
                        mapSwitchLabel.orEmpty().ifEmpty { characterMap[direction].toDisplayLabel() }
                        else characterMap[direction].toDisplayLabel()
                    cell(label, position.x, position.y, currentFlickDirection == direction)
                }
            }
            cell(characterMap[currentFlickDirection].toDisplayLabel().ifEmpty {
                characterMap[CircularFlickDirection.TAP].toDisplayLabel()
            }, width / 2f, height / 2f, currentFlickDirection == CircularFlickDirection.TAP)
            return
        }

        val cx = width / 2f
        val cy = height / 2f
        val centerPoint = PointF(cx, cy)

        if (isFullUIModeActive || currentFlickDirection != CircularFlickDirection.TAP) {
            directionRanges.forEach { (direction, _) ->
                if (isFullUIModeActive || direction == currentFlickDirection) {
                    val path = segmentPaths[direction] ?: return@forEach
                    val isSelected = (direction == currentFlickDirection)
                    val paint = if (isSelected) targetHighlightPaint else targetPaint

                    canvas.drawPath(path, paint)
                    canvas.drawPath(path, separatorPaint)

                    textPaint.color = selectedTextColor.takeIf { isSelected } ?: colorTheme.textColor
                    val text = characterMap[direction].toDisplayLabel()
                    val pos = targetPositions[direction] ?: centerPoint
                    if (direction == mapSwitchDirection && showMapSwitchLabel) {
                        val label = mapSwitchLabel.orEmpty()
                        if (label.isNotEmpty()) {
                            drawCenteredText(canvas, label, pos.x, pos.y)
                        } else if (text.isNotEmpty()) {
                            drawCenteredText(canvas, text, pos.x, pos.y)
                        }
                    } else if (text.isNotEmpty()) {
                        drawCenteredText(canvas, text, pos.x, pos.y)
                    }
                }
            }
        }

        val isCenterSelected = (currentFlickDirection == CircularFlickDirection.TAP)
        val centerPaint = if (isCenterSelected) centerHighlightPaint else centerCirclePaint
        canvas.drawCircle(centerPoint.x, centerPoint.y, centerCircleRadius, centerPaint)

        textPaint.color = selectedTextColor.takeIf { isCenterSelected } ?: colorTheme.textColor
        val centerText = characterMap[currentFlickDirection].toDisplayLabel()
            .ifEmpty { characterMap[CircularFlickDirection.TAP].toDisplayLabel() }
        drawCenteredText(canvas, centerText, centerPoint.x, centerPoint.y)
    }

    private fun FlickAction?.toDisplayLabel(): String {
        return when (this) {
            is FlickAction.Input -> inputTextTransform(label ?: char)
            is FlickAction.Action -> when (val keyAction = action) {
                is KeyAction.Text -> inputTextTransform(label ?: keyAction.text)
                else -> label ?: when (keyAction) {
                    KeyAction.ShowEmojiKeyboard -> "絵"
                    KeyAction.SwitchToNextIme -> "IME"
                    KeyAction.SwitchToKanaLayout -> "かな"
                    KeyAction.SwitchToEnglishLayout -> "英"
                    KeyAction.SwitchToNumberLayout -> "数"
                    else -> ""
                }
            }

            null -> ""
        }
    }

    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, y: Float) {
        val textOffset = (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, x, y - textOffset, textPaint)
    }

    private fun recalculateUiComponents() {
        if (width == 0 || height == 0) return

        segmentPaths.clear()
        targetPositions.clear()

        val centerX = width / 2f
        val centerY = height / 2f

        directionRanges.forEach { (direction, range) ->
            createPathForDirection(direction, range.first, range.second, centerX, centerY)
        }

        targetPositions[CircularFlickDirection.TAP] = PointF(centerX, centerY)
    }

    private fun createPathForDirection(
        direction: CircularFlickDirection,
        startAngle: Float,
        sweepAngle: Float,
        cx: Float,
        cy: Float
    ) {
        val path = Path()

        when (shapeType) {
            ShapeType.CIRCLE -> {
                val outerRect =
                    RectF(cx - orbitRadius, cy - orbitRadius, cx + orbitRadius, cy + orbitRadius)
                val innerRect = RectF(
                    cx - centerCircleRadius,
                    cy - centerCircleRadius,
                    cx + centerCircleRadius,
                    cy + centerCircleRadius
                )

                path.arcTo(outerRect, startAngle, sweepAngle, false)
                path.arcTo(innerRect, startAngle + sweepAngle, -sweepAngle, false)
                path.close()
            }

            ShapeType.ROUNDED_SQUARE -> {
                val r = orbitRadius * 1.5f
                path.moveTo(cx, cy)
                path.lineTo(
                    cx + r * cos(Math.toRadians(startAngle.toDouble())).toFloat(),
                    cy + r * sin(Math.toRadians(startAngle.toDouble())).toFloat()
                )
                path.arcTo(RectF(cx - r, cy - r, cx + r, cy + r), startAngle, sweepAngle, false)
                path.close()

                val centerPath = Path().apply {
                    addCircle(cx, cy, centerCircleRadius, Path.Direction.CCW)
                }
                path.op(centerPath, Path.Op.DIFFERENCE)
            }
        }

        segmentPaths[direction] = path

        val midAngleRad = Math.toRadians((startAngle + sweepAngle / 2).toDouble())
        val textRadius = (centerCircleRadius + orbitRadius) / 2

        val tx = cx + textRadius * cos(midAngleRad).toFloat()
        val ty = cy + textRadius * sin(midAngleRad).toFloat()

        targetPositions[direction] = PointF(tx, ty)
    }

    fun getDirectionForAngle(angle: Double): CircularFlickDirection {
        return getDirectionForAngle(angle.toFloat(), directionRanges)
    }

    private fun applyThemeToPaints() {
        targetPaint.color = colorTheme.segmentColor
        separatorPaint.color = colorTheme.separatorColor
        textPaint.color = colorTheme.textColor
    }

    private fun updateSizesAndRequestLayout() {
        preferredWidth = (orbitRadius * 2).toInt()
        preferredHeight = (orbitRadius * 2).toInt()

        if (width > 0) {
            updateShaders()
            recalculateUiComponents()
        }
        requestLayout()
        invalidate()
    }

    private fun updateShaders() {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f

        targetHighlightPaint.shader = LinearGradient(
            0f, 0f, w, h,
            colorTheme.segmentHighlightGradientStartColor,
            colorTheme.segmentHighlightGradientEndColor,
            Shader.TileMode.CLAMP
        )
        centerCirclePaint.shader = LinearGradient(
            cx - centerCircleRadius, cy - centerCircleRadius,
            cx + centerCircleRadius, cy + centerCircleRadius,
            colorTheme.centerGradientStartColor,
            colorTheme.centerGradientEndColor,
            Shader.TileMode.CLAMP
        )
        centerHighlightPaint.shader = LinearGradient(
            cx - centerCircleRadius, cy - centerCircleRadius,
            cx + centerCircleRadius, cy + centerCircleRadius,
            colorTheme.centerHighlightGradientStartColor,
            colorTheme.centerHighlightGradientEndColor,
            Shader.TileMode.CLAMP
        )
    }
}
