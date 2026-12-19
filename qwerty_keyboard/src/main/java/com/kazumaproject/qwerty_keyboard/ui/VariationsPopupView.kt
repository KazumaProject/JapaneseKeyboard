package com.kazumaproject.qwerty_keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import kotlin.math.ceil
import kotlin.math.min

class VariationsPopupView(context: Context) : View(context), KeyboardFontAware {

    // ★ デザインモードの定義
    enum class PopupStyle {
        FLAT,           // 元のフラットデザイン
        NEUMORPHISM     // ニューモーフィズム
    }

    var currentStyle: PopupStyle = PopupStyle.FLAT
    var maxColumns = 3 // デフォルトは3 (元のコードに合わせる)

    // ■■■ 共通設定 ■■■
    private val cornerRadius = 30f
    private val clipPath = Path()
    private var chars: List<Char> = emptyList()
    private var selectedIndex = -1
    private var itemWidth = 0f
    private var itemHeight = 0f
    private var numColumns = 1
    private var numRows = 1
    private var popupStyle = PopupViewStyle(100, 28f)

    // ■■■ FLATモード用 (元のコードの変数) ■■■
    private val flatTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, com.kazumaproject.core.R.color.keyboard_icon_color)
        textSize = 60f
        textAlign = Paint.Align.CENTER
    }
    private val flatSelectionPaint = Paint().apply {
        color = ContextCompat.getColor(context, com.kazumaproject.core.R.color.enter_key_bg)
    }
    private val flatBackgroundPaint = Paint().apply {
        color = ContextCompat.getColor(context, com.kazumaproject.core.R.color.candidate_background)
    }

    // ■■■ NEUMORPHISMモード用 ■■■
    private val neuTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 60f
        color = Color.BLACK
    }
    private var keyboardFontSnapshot = KeyboardFontSnapshot()

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        KeyboardFontApplicator.apply(flatTextPaint, snapshot)
        KeyboardFontApplicator.apply(neuTextPaint, snapshot)
        invalidate()
    }
    private val neuBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val neuSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val neuPressedShadowDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val neuPressedShadowLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val itemCornerRadius = 15f

    private var skinId = KeyboardSkinId.DEFAULT
    private var skinBackground: android.graphics.drawable.Drawable? = null

    fun applyPopupViewStyle(style: PopupViewStyle) {
        skinBackground = null
        skinId = style.skinId
        popupStyle = style
        val textSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            style.textSizeSp.coerceIn(8f, 48f),
            resources.displayMetrics
        )
        flatTextPaint.textSize = textSizePx
        neuTextPaint.textSize = textSizePx
        style.backgroundColor?.let { backgroundColor ->
            flatBackgroundPaint.color = backgroundColor
            neuBackgroundPaint.color = backgroundColor
        }
        style.selectionColor?.let {
            flatSelectionPaint.color = it
            neuSelectedFillPaint.color = it
        }
        style.textColor?.let { textColor ->
            flatTextPaint.color = textColor
            neuTextPaint.color = textColor
        }
        invalidate()
    }

    // ニューモーフィズム用メソッド
    fun setNeumorphicColors(
        @ColorInt bgColor: Int,
        @ColorInt selectedColor: Int,
        @ColorInt textColor: Int
    ) {
        // モードを自動的にニューモーフィズムに切り替え
        currentStyle = PopupStyle.NEUMORPHISM

        neuBackgroundPaint.color = popupStyle.backgroundColor ?: bgColor
        neuTextPaint.color = popupStyle.textColor ?: textColor
        neuSelectedFillPaint.color = popupStyle.selectionColor ?: selectedColor

        // 影の色を計算
        val shadowLight = manipulateColor(selectedColor, 1.15f)
        val shadowDark = manipulateColor(selectedColor, 0.85f)

        neuPressedShadowLightPaint.color = shadowLight
        neuPressedShadowDarkPaint.color = shadowDark

        invalidate()
    }

    // 元のメソッド（Flatモード用）
    fun setChars(charList: List<Char>) {
        this.chars = charList
        if (chars.isNotEmpty()) {
            numColumns = if (chars.size < maxColumns) chars.size else maxColumns
            numRows = ceil(chars.size.toFloat() / maxColumns).toInt()
        }
        selectedIndex = if (charList.isNotEmpty()) 0 else -1
        requestLayout()
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (numColumns > 0 && numRows > 0) {
            itemWidth = width / numColumns.toFloat()
            itemHeight = height / numRows.toFloat()
        }
    }

    private val skinDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (chars.isEmpty()) return
        KeyboardSkinRegistry.find(skinId)?.let { skin ->
            val background = skinBackground ?: skin.variationDrawable(resources).also { skinBackground = it }
            background.setBounds(0, 0, width, height)
            background.draw(canvas)
            skinDrawPaint.set(flatTextPaint)
            skinDrawPaint.textAlign = Paint.Align.CENTER
            chars.forEachIndexed { index, char ->
                val left = (index % maxColumns) * itemWidth
                val top = (index / maxColumns) * itemHeight
                if (index == selectedIndex) {
                    skinDrawPaint.color = skin.palette.selection
                    val inset = 3 * resources.displayMetrics.density
                    val radius = 8 * resources.displayMetrics.density
                    canvas.drawRoundRect(left + inset, top + inset, left + itemWidth - inset,
                        top + itemHeight - inset, radius, radius, skinDrawPaint)
                }
                skinDrawPaint.color = if (index == selectedIndex) skin.palette.selectionText else skin.palette.text
                canvas.drawText(char.toString(), left + itemWidth / 2,
                    top + itemHeight / 2 - (skinDrawPaint.ascent() + skinDrawPaint.descent()) / 2, skinDrawPaint)
            }
            return
        }

        // 共通：描画領域のクリップ
        clipPath.reset()
        clipPath.addRoundRect(
            0f, 0f, width.toFloat(), height.toFloat(),
            cornerRadius, cornerRadius, Path.Direction.CW
        )
        canvas.clipPath(clipPath)

        // 背景描画
        if (currentStyle == PopupStyle.NEUMORPHISM) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), neuBackgroundPaint)
        } else {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), flatBackgroundPaint)
        }

        // 各文字の描画
        chars.forEachIndexed { index, char ->
            val col = index % maxColumns
            val row = index / maxColumns
            val left = col * itemWidth
            val top = row * itemHeight
            val right = left + itemWidth
            val bottom = top + itemHeight

            // ■ 選択時のハイライト描画
            if (index == selectedIndex) {
                if (currentStyle == PopupStyle.NEUMORPHISM) {
                    drawNeumorphicSelection(canvas, left, top, right, bottom)
                } else {
                    // 元のロジック（単純な矩形塗りつぶし）
                    canvas.drawRect(left, top, right, bottom, flatSelectionPaint)
                }
            }

            // ■ 文字描画
            val targetPaint =
                if (currentStyle == PopupStyle.NEUMORPHISM) neuTextPaint else flatTextPaint
            val cx = left + itemWidth / 2f
            val cy = top + (itemHeight / 2f) - ((targetPaint.descent() + targetPaint.ascent()) / 2f)
            val normalColor = targetPaint.color
            if (index == selectedIndex) popupStyle.selectionTextColor?.let { targetPaint.color = it }
            canvas.drawText(char.toString(), cx, cy, targetPaint)
            targetPaint.color = normalColor
        }
    }

    // ニューモーフィズムの凹み描画ロジックを分離
    private fun drawNeumorphicSelection(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val padding = 12f
        val rect = RectF(left + padding, top + padding, right - padding, bottom - padding)

        // 1. ベース塗りつぶし
        canvas.drawRoundRect(rect, itemCornerRadius, itemCornerRadius, neuSelectedFillPaint)

        // 2. 左上の暗い影
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawRoundRect(
            rect.left, rect.top, rect.right + 10f, rect.bottom + 10f,
            itemCornerRadius, itemCornerRadius, neuPressedShadowDarkPaint
        )
        canvas.restore()

        // 3. 右下の明るいハイライト
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawRoundRect(
            rect.left - 10f, rect.top - 10f, rect.right, rect.bottom,
            itemCornerRadius, itemCornerRadius, neuPressedShadowLightPaint
        )
        canvas.restore()
    }

    private fun manipulateColor(@ColorInt color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = min(255, (Color.red(color) * factor).toInt())
        val g = min(255, (Color.green(color) * factor).toInt())
        val b = min(255, (Color.blue(color) * factor).toInt())
        return Color.argb(a, r, g, b)
    }

    // 元のロジックを維持
    fun updateSelection(x: Float, y: Float): Boolean {
        if (chars.isEmpty()) return false
        if (x < 0 || x > width || y < 0 || y > height) return false

        val col = (x / itemWidth).toInt()
        val row = (y / itemHeight).toInt()

        if (col in 0 until numColumns && row in 0 until numRows) {
            val newIndex = row * maxColumns + col
            if (newIndex in chars.indices && newIndex != selectedIndex) {
                selectedIndex = newIndex
                invalidate()
                return true
            }
        }
        return false
    }

    fun getSelectedChar(): Char? {
        return if (selectedIndex != -1 && selectedIndex < chars.size) chars[selectedIndex] else null
    }
}
