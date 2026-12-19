package com.kazumaproject.core.ui.skin

import android.animation.ValueAnimator
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId.FIREFLY_NIGHT
import com.kazumaproject.core.domain.skin.KeyboardSkinId.NIGHT_SAKURA
import com.kazumaproject.core.domain.skin.KeyboardSkinId.RAMUNE_GUMMY
import com.kazumaproject.core.domain.skin.KeyboardSkinId.SUMIRE_BLOOM

/** Only transform the painted surface. Neither the key bounds nor the hit target move. */
internal class NatureKeyDrawable(
    private val skin: NatureSkin,
    private val dp: Float,
    private val qwerty: Boolean,
    private val role: SkinKeyRole,
) : Drawable(), SkinFlickFeedback {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val face = RectF()
    private val outline = Path()
    private val action = role == SkinKeyRole.ACTION
    private val night = skin.id == FIREFLY_NIGHT || skin.id == NIGHT_SAKURA
    private val gummy = skin.id == RAMUNE_GUMMY
    private val baseColor = with(skin.palette) {
        when (role) {
            SkinKeyRole.CHARACTER -> key
            SkinKeyRole.MODIFIER -> specialKey
            SkinKeyRole.SPACE -> spaceKey
            SkinKeyRole.ACTION -> actionKey
        }
    }
    private val depth = when {
        night -> 0f
        qwerty -> dp
        gummy -> 2.4f * dp
        else -> 1.5f * dp
    }
    private val edge = ColorUtils.blendARGB(baseColor, skin.palette.text, if (gummy) .32f else .19f)
    private var radius = 0f
    private var surface: Shader? = null
    private var activeSurface: Shader? = null
    private var viewPressed = false
    private var selected = false
    private var flick: PopupDirection? = null
    private var spring: ValueAnimator? = null
    private var squash = 0f
    private var opacity = 255
    private val down get() = flick != null || viewPressed

    override fun onBoundsChange(bounds: Rect) {
        val gap = (if (qwerty) 1.2f else 2.2f) * dp
        face.set(bounds)
        face.inset(gap, gap)
        face.bottom -= depth
        if (face.isEmpty) return
        radius = minOf(face.width(), face.height()) * when {
            gummy -> .46f
            night -> .19f
            else -> .245f
        }
        outline.rewind()
        outline.addRoundRect(face, radius, radius, Path.Direction.CW)
        surface = gradient(baseColor)
        activeSurface = gradient(if (action) ColorUtils.blendARGB(baseColor, Color.BLACK, .13f)
            else skin.palette.pressed)
    }

    private fun gradient(color: Int): Shader {
        val top = when {
            gummy && action -> 0xffff796f.toInt()
            gummy -> ColorUtils.blendARGB(color, Color.WHITE, .62f)
            night && !action -> color
            else -> ColorUtils.blendARGB(color, Color.WHITE, .27f)
        }
        val bottom = when {
            gummy && !action -> ColorUtils.blendARGB(color, 0xff239bd8.toInt(), .28f)
            skin.id == FIREFLY_NIGHT && action -> 0xff70e4d6.toInt()
            else -> ColorUtils.blendARGB(color, if (night) Color.BLACK else 0xff7b4bbd.toInt(), .075f)
        }
        return LinearGradient(0f, face.top, 0f, face.bottom, intArrayOf(top, color, bottom),
            null, Shader.TileMode.CLAMP)
    }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val wasDown = down
        val oldSelection = selected
        viewPressed = android.R.attr.state_pressed in state
        selected = android.R.attr.state_selected in state
        if (wasDown == down && oldSelection == selected) return false
        if (wasDown != down) updatePress()
        invalidateSelf()
        return true
    }

    override fun setFlickDirection(direction: PopupDirection?) {
        val wasDown = down
        flick = direction
        if (wasDown != down) updatePress()
        invalidateSelf()
    }

    private fun updatePress() {
        jumpToCurrentState()
        if (down || !isVisible) return
        // Custom keys place a separate label drawable above this one in a LayerDrawable.
        var owner = callback
        while (owner is Drawable) owner = owner.callback
        val key = owner as? View ?: return
        if (!key.isAttachedToWindow || !key.isShown) return
        if (gummy) {
            spring = ValueAnimator.ofFloat(.11f, -.085f, .035f, -.014f, 0f).apply {
                duration = 260
                interpolator = LinearInterpolator()
                addUpdateListener {
                    squash = it.animatedValue as Float
                    invalidateSelf()
                }
                start()
            }
        }
    }

    override fun jumpToCurrentState() {
        spring?.cancel()
        spring = null
        squash = 0f
    }

    override fun draw(canvas: Canvas) {
        if (face.isEmpty || opacity == 0) return
        val active = down || selected
        val cx = face.centerX()
        val cy = face.centerY()
        canvas.withSave {
            if (gummy && down) {
                when (flick) {
                    PopupDirection.LEFT, PopupDirection.RIGHT -> {
                        translate(face.width() * if (flick == PopupDirection.LEFT) -.04f else .04f, 0f)
                        scale(1.04f, .84f, cx, cy)
                    }
                    PopupDirection.TOP, PopupDirection.BOTTOM -> {
                        translate(0f, face.height() * if (flick == PopupDirection.TOP) -.04f else .04f)
                        scale(.85f, 1.05f, cx, cy)
                    }
                    else -> scale(1.03f, .87f, cx, cy)
                }
            } else if (gummy && squash != 0f) {
                scale(1f + squash, 1f - squash, cx, cy)
            } else if (down) {
                translate(0f, depth)
                scale(.94f, .94f, cx, cy)
            }

            paint.style = Paint.Style.FILL
            paint.shader = null
            if (depth > 0 && !down) {
                paint.color = edge
                paint.alpha = opacity
                drawRoundRect(face.left, face.top + depth, face.right, face.bottom + depth,
                    radius, radius, paint)
            }
            if (night && role == SkinKeyRole.CHARACTER && !active) {
                // Keep the moonlit background visible through the letter grid.
                paint.color = 0xff9de7eb.toInt()
                paint.alpha = opacity / 3
                drawCircle(face.right, face.bottom, dp, paint)
                return@withSave
            }
            paint.shader = if (active) activeSurface else surface
            paint.alpha = opacity
            drawRoundRect(face, radius, radius, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp * if (active) 1.4f else .8f
            paint.color = if (active && !action) skin.palette.selection else Color.WHITE
            paint.alpha = when {
                active -> opacity
                night -> opacity / 7
                else -> opacity * 2 / 3
            }
            drawRoundRect(face, radius, radius, paint)
            paint.style = Paint.Style.FILL
            if (gummy) {
                paint.color = Color.WHITE
                paint.alpha = opacity * 2 / 3
                drawCircle(face.right - radius * .48f, face.bottom - radius * .5f, radius * .105f, paint)
                rotate(-20f, face.left + radius, face.top + radius * .32f)
                drawOval(face.left + radius * .58f, face.top + radius * .20f,
                    face.left + radius * 1.42f, face.top + radius * .44f, paint)
            } else if (action && skin.id == SUMIRE_BLOOM) {
                clipPath(outline)
                paint.alpha = opacity
                drawBloomEnter(this, face, paint)
            }
        }
    }

    override fun getConstantState(): ConstantState = Factory(skin, dp, qwerty, role)

    private class Factory(
        val skin: NatureSkin, val dp: Float, val qwerty: Boolean, val role: SkinKeyRole,
    ) : ConstantState() {
        override fun newDrawable() = NatureKeyDrawable(skin, dp, qwerty, role)
        override fun newDrawable(res: Resources?) =
            NatureKeyDrawable(skin, res?.displayMetrics?.density ?: dp, qwerty, role)
        override fun getChangingConfigurations() = 0
    }

    override fun getAlpha() = opacity
    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
