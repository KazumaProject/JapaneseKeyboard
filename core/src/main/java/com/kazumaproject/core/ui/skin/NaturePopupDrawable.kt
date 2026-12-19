package com.kazumaproject.core.ui.skin

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Cell art is in a 100 × 100 box. Only the petal rotates, never the character. */
internal class NaturePopupDrawable(
    private val id: KeyboardSkinId,
    private val palette: SkinPalette,
    private val density: Float,
    private val direction: PopupDirection,
    private val selected: Boolean,
    private val guide: Boolean,
) : Drawable() {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val directional = direction != PopupDirection.CENTER && direction != PopupDirection.PREVIEW
    private val face = when (id) {
        KeyboardSkinId.SUMIRE_BLOOM -> when {
            selected -> vertical(0xff916be5.toInt(), palette.selection, 0xff542595.toInt())
            guide && !directional -> vertical(0xfffff9e3.toInt(), 0xfffff1c5.toInt(), 0xffffe6ae.toInt())
            else -> vertical(0xfffffcff.toInt(), 0xfff3eaff.toInt(), 0xffcfb8f2.toInt())
        }
        KeyboardSkinId.FIREFLY_NIGHT -> RadialGradient(
            33f, 23f, 75f,
            if (selected) 0xffecffcf.toInt() else 0xff193d51.toInt(),
            if (selected) palette.selection else 0xff092135.toInt(), Shader.TileMode.CLAMP,
        )
        else -> if (selected) vertical(0xffff8d80.toInt(), palette.selection, 0xffee4372.toInt())
            else RadialGradient(32f, 19f, 87f, intArrayOf(
                Color.WHITE, 0xff97eefb.toInt(), 0xff54c1ea.toInt()), null, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || alpha == 0) return
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        canvas.scale(w / 100f, h / 100f)
        brush.style = Paint.Style.FILL
        brush.shader = face
        if (!guide && !directional) {
            // Variation rows and other multi-character previews need a continuous surface.
            val radius = minOf(12f * density, minOf(w, h) / 3)
            canvas.drawRoundRect(0f, 0f, 100f, 100f, radius * 100f / w, radius * 100f / h, brush)
        } else if (id == KeyboardSkinId.SUMIRE_BLOOM && directional) {
            canvas.rotate(direction.angle, 50f, 50f)
            canvas.drawPath(petal, brush)
            outline(Color.WHITE)
            canvas.drawPath(petal, brush)
            brush.tint(0xffba93dc.toInt())
            brush.strokeWidth = 1.5f
            canvas.drawPath(veins, brush)
        } else {
            canvas.drawCircle(50f, 50f, 47f, brush)
            outline(when (id) {
                KeyboardSkinId.SUMIRE_BLOOM -> if (selected) 0xfffada86.toInt() else Color.WHITE
                KeyboardSkinId.FIREFLY_NIGHT -> if (selected) 0xffebffd8.toInt() else 0xff376173.toInt()
                else -> if (selected) 0xffffc6bf.toInt() else 0xffe1ffff.toInt()
            })
            canvas.drawCircle(50f, 50f, 47f, brush)
            if (id == KeyboardSkinId.RAMUNE_GUMMY) {
                brush.tint(Color.WHITE)
                brush.strokeWidth = 5f
                brush.strokeCap = Paint.Cap.ROUND
                canvas.drawArc(12f, 12f, 88f, 88f, 212f, 33f, false, brush)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun outline(color: Int) {
        brush.shader = null
        brush.tint(color)
        brush.strokeWidth = 2.5f
        brush.style = Paint.Style.STROKE
    }

    override fun getAlpha() = brush.alpha
    override fun setAlpha(alpha: Int) { brush.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { brush.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun getConstantState(): ConstantState = object : ConstantState() {
        override fun newDrawable() = NaturePopupDrawable(id, palette, density, direction, selected, guide)
        override fun getChangingConfigurations() = 0
    }

    private companion object {
        fun vertical(top: Int, middle: Int, bottom: Int) = LinearGradient(
            0f, 0f, 0f, 100f, intArrayOf(top, middle, bottom), null, Shader.TileMode.CLAMP,
        )
        val petal = Path().apply {
            moveTo(50f, 98f)
            cubicTo(43f, 84f, -4f, 76f, 6f, 31f)
            quadTo(14f, -7f, 50f, 9f)
            quadTo(86f, -7f, 94f, 31f)
            cubicTo(104f, 76f, 57f, 84f, 50f, 98f)
            close()
        }
        val veins = Path().apply {
            moveTo(50f, 92f)
            quadTo(44f, 76f, 29f, 68f)
            moveTo(50f, 92f)
            quadTo(56f, 76f, 71f, 68f)
            moveTo(50f, 92f)
            lineTo(50f, 76f)
        }
    }
}

/** The firefly's orbit sits underneath the five labels, so its ray cannot cross a glyph. */
internal class FireflyGuideBackground : Drawable() {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbit = DashPathEffect(floatArrayOf(4f, 5f), 0f)
    private val sky = RadialGradient(150f, 150f, 150f,
        0xff13364e.toInt(), 0xff071a2d.toInt(), Shader.TileMode.CLAMP)
    private val glow = RadialGradient(150f, 50f, 70f,
        0xffabffcc.toInt(), 0x008bffca, Shader.TileMode.CLAMP)
    var direction: PopupDirection? = null
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 300f, bounds.height() / 300f)
        brush.style = Paint.Style.FILL
        brush.shader = sky
        canvas.drawCircle(150f, 150f, 149f, brush)
        brush.shader = null
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 1.5f
        brush.tint(0xff79bdbe.toInt())
        canvas.drawCircle(150f, 150f, 149f, brush)
        brush.pathEffect = orbit
        canvas.drawCircle(150f, 150f, 100f, brush)
        brush.pathEffect = null
        direction?.let {
            if (it == PopupDirection.CENTER) canvas.translate(0f, 100f)
            else {
                canvas.rotate(it.angle, 150f, 150f)
                brush.strokeWidth = 4f
                brush.tint(0xffafffdc.toInt())
                canvas.drawLine(150f, 150f, 150f, 50f, brush)
            }
            brush.style = Paint.Style.FILL
            brush.shader = glow
            canvas.drawCircle(150f, 50f, 70f, brush)
        }
        canvas.restoreToCount(save)
    }

    override fun getAlpha() = brush.alpha
    override fun setAlpha(alpha: Int) { brush.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { brush.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Paint.color replaces alpha as well as RGB. Retain the Drawable's opacity across strokes. */
private fun Paint.tint(rgb: Int) {
    color = (alpha shl 24) or (rgb and 0x00ffffff)
}

private val PopupDirection.angle: Float
    get() = when (this) {
        PopupDirection.LEFT -> -90f
        PopupDirection.RIGHT -> 90f
        PopupDirection.BOTTOM -> 180f
        else -> 0f
    }
