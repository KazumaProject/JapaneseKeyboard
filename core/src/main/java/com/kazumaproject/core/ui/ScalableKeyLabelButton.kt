package com.kazumaproject.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageButton

/** Fraction of each TenKey drawable occupied by its centered glyphs, including strokes. */
enum class KeyLabelInk(private val width: Float, private val height: Float) {
    FULL(1f, 1f),
    THREE_STATE(.85f, .4f),
    TWO_STATE(.96f, .6f),
    NUMBER_RETURN(.74f, .76f),
    NUMBER(.74f, .48f),
    SYMBOL(.44f, .78f);

    fun fitScale(
        requested: Float, availableWidth: Float, availableHeight: Float, imageWidth: Float, imageHeight: Float,
    ): Float = minOf(requested, availableWidth / (imageWidth * width), availableHeight / (imageHeight * height))
}

/** Scales a label around its displayed center without changing the key's layout. */
open class ScalableKeyLabelButton(context: Context, attrs: AttributeSet? = null) :
    AppCompatImageButton(context, attrs) {

    var labelScale: Float = 1f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val imageBounds = RectF()
    var labelInk = KeyLabelInk.FULL
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val icon = drawable
        if (labelScale == 1f || icon == null || icon.bounds.isEmpty) {
            super.onDraw(canvas)
            return
        }

        // Start with the same fitted image as ImageView. Only the ink needs room to grow.
        imageBounds.set(icon.bounds)
        imageMatrix.mapRect(imageBounds)
        if (imageBounds.isEmpty) return
        imageBounds.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        val centerX = imageBounds.centerX()
        val centerY = imageBounds.centerY()
        val right = width - paddingRight
        val bottom = height - paddingBottom
        val availableWidth = 2f * minOf(centerX - paddingLeft, right - centerX)
        val availableHeight = 2f * minOf(centerY - paddingTop, bottom - centerY)
        val scale = labelInk.fitScale(
            labelScale, availableWidth, availableHeight, imageBounds.width(), imageBounds.height()
        )
        if (scale <= 0f) return

        val saved = canvas.save()
        canvas.clipRect(paddingLeft, paddingTop, right, bottom)
        canvas.scale(scale, scale, centerX, centerY)
        super.onDraw(canvas)
        canvas.restoreToCount(saved)
    }
}
