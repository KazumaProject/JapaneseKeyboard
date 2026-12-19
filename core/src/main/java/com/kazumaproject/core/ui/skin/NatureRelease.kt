package com.kazumaproject.core.ui.skin

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.skin.KeyboardSkinId.FIREFLY_NIGHT
import com.kazumaproject.core.domain.skin.KeyboardSkinId.RAMUNE_GUMMY
import com.kazumaproject.core.domain.skin.KeyboardSkinId.SUMIRE_BLOOM
import kotlin.math.sin

/** Short, non-interactive accents confined to the current keyboard, including floating mode. */
internal class NatureRelease private constructor(
    private val id: KeyboardSkinId,
    private val x: Float,
    private val y: Float,
    private val dp: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = if (id == FIREFLY_NIGHT) RadialGradient(
        0f, 0f, 10f * dp, 0xffdfff98.toInt(), 0x00adff93, Shader.TileMode.CLAMP
    ) else null
    private var t = 0f

    override fun draw(canvas: Canvas) {
        val fade = (1f - t * t).coerceAtLeast(0f)
        canvas.withSave {
            translate(x, y)
            when (id) {
                SUMIRE_BLOOM -> repeat(4) { i ->
                    val sign = if (i % 2 == 0) -1 else 1
                    withSave {
                        translate(sign * (6 + t * (18 + 4 * i)) * dp,
                            (t * t * 50 - t * (67 + 5 * i)) * dp)
                        rotate(sign * (40f + 160f * t))
                        scale(dp * fade, dp * fade)
                        paint.color = if (i < 2) 0xff965ad9.toInt() else 0xffc588ea.toInt()
                        paint.alpha = (225 * fade).toInt()
                        drawOval(-3f, -5f, 3f, 5f, paint)
                    }
                }
                FIREFLY_NIGHT -> {
                    // Fly toward the candidate strip, never outside the IME window.
                    translate(sin(t * 4f) * 16f * dp, (16f * dp - y) * t)
                    paint.shader = glow
                    paint.alpha = (220 * fade).toInt()
                    drawCircle(0f, 0f, 10f * dp, paint)
                    paint.shader = null
                    paint.color = 0xfff4ffc2.toInt()
                    paint.alpha = (255 * fade).toInt()
                    drawCircle(0f, 0f, 2.5f * dp, paint)
                }
                RAMUNE_GUMMY -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp
                    paint.color = 0xfffaffff.toInt()
                    paint.alpha = (240 * fade).toInt()
                    repeat(3) { i ->
                        drawCircle((i - 1) * t * 24 * dp, -t * (24 + i * 9) * dp,
                            (2 + t * 3) * dp, paint)
                    }
                }
                else -> Unit
            }
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        fun show(key: View, id: KeyboardSkinId, dp: Float) {
            var parent = key.parent as? ViewGroup ?: return
            while (parent.background !is NatureBackdrop) {
                parent = parent.parent as? ViewGroup ?: return
            }
            val backdrop = parent.background
            val bounds = Rect(0, 0, key.width, key.height)
            parent.offsetDescendantRectToMyCoords(key, bounds)
            val effect = NatureRelease(id, bounds.exactCenterX(), bounds.exactCenterY(), dp)
            effect.setBounds(0, 0, parent.width, parent.height)
            parent.overlay.add(effect)
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (id == FIREFLY_NIGHT) 400L else 315L
                addUpdateListener {
                    if (parent.background !== backdrop || !parent.isShown) {
                        cancel()
                    } else {
                        effect.t = it.animatedValue as Float
                        effect.invalidateSelf()
                    }
                }
                doOnEnd { parent.overlay.remove(effect) }
                start()
            }
        }
    }
}
