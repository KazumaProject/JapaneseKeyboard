package com.kazumaproject.core.ui.skin

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.withSave
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Only the painted face moves. The key's hit area, label and popup anchor stay fixed. */
internal class GestureKeyDrawable(
    private val skin: GestureSkin,
    private val dp: Float,
    private val qwerty: Boolean,
    override val role: SkinKeyRole,
) : Drawable(), SkinFlickFeedback, GestureKeyFace {
    private val candy = skin.id == KeyboardSkinId.HIKIAME
    private val action = role == SkinKeyRole.ACTION
    private val letter = role == SkinKeyRole.CHARACTER
    private val face = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var opacity = 255
    private var radius = 0f
    private var surface: Shader? = null
    private var pressed: Shader? = null
    private var shine: Shader? = null
    private var tint: Shader? = null
    private var tintIndex = -1
    private var viewPressed = false
    private var selected = false
    private var flick: PopupDirection? = null
    private val down get() = viewPressed || flick != null
    private var strength = 1f
    private var dragX = 0f
    private var dragY = 0f
    private var startX = Float.NaN
    private var startY = 0f
    private var released = 0L
    private val frame = Runnable { invalidateSelf() }

    private fun host(): View? {
        var owner = callback
        while (owner is Drawable) owner = owner.callback
        return owner as? View
    }

    // Derive stripes from the laid-out key grid, independent of IDs, language or keyboard order.
    override val flavor: Int
        get() {
            val view = host()
            val width = maxOf(1, view?.width ?: bounds.width())
            val height = maxOf(1, view?.height ?: bounds.height())
            val column = ((view?.left ?: bounds.left).toFloat() / width).roundToInt()
            val row = ((view?.top ?: bounds.top).toFloat() / height).roundToInt()
            return (column + row * 3) and 3
        }

    override fun onBoundsChange(bounds: Rect) {
        face.set(bounds)
        val gap = dp * if (qwerty) 1.15f else 2.1f
        face.inset(gap, gap)
        face.bottom -= dp
        if (face.isEmpty) return
        radius = minOf(minOf(face.width(), face.height()) * .38f, dp * if (candy) 16f else 9f)
        val palette = skin.palette
        fun gradient(slant: Float, vararg colors: Int) = LinearGradient(
            face.left, face.top, face.left + slant * face.width(), face.bottom,
            colors, null, Shader.TileMode.CLAMP
        )
        surface = when {
            candy && action -> gradient(.36f, 0xffff696c.toInt(), palette.actionKey)
            candy && letter -> gradient(0f, 0xfffffefa.toInt(), palette.key, 0xffffe9d0.toInt())
            candy -> gradient(.28f, 0xffffdace.toInt(), palette.specialKey)
            action -> gradient(.32f, 0xffff7951.toInt(), palette.actionKey, 0xffc32238.toInt())
            letter -> gradient(.1f, 0xff2d3a52.toInt(), palette.key, 0xff1e2539.toInt())
            else -> gradient(.3f, palette.specialKey, 0xff141929.toInt())
        }
        if (!candy) pressed = gradient(.5f, palette.pressed, 0xff292638.toInt())
        val white = if (candy) 0xe0ffffff.toInt() else 0x44e4f5ff
        shine = LinearGradient(face.left + .1f * face.width(), 0f, face.left + .47f * face.width(),
            0f, white, white and 0xffffff, Shader.TileMode.CLAMP)
        tintIndex = -1
        tint = if (candy && action) RadialGradient(
            face.left + .12f * face.width(), face.top + .07f * face.height(), .5f * face.width(),
            0xa3ffb092.toInt(), 0x00ffb092, Shader.TileMode.CLAMP
        ) else null
    }

    private fun updateCandyTint() {
        val index = flavor
        if (tintIndex == index) return
        val color = flavors[index]
        val x = face.centerX()
        val y = face.bottom
        val r = .67f * face.width()
        tint = RadialGradient(x, y, r, color, color and 0xffffff, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(1f, .33f * face.height() / r, x, y) })
        }
        tintIndex = index
    }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val wasDown = down
        val wasSelected = selected
        viewPressed = android.R.attr.state_pressed in state
        selected = android.R.attr.state_selected in state
        if (down == wasDown && selected == wasSelected) return false
        if (down != wasDown) pressureChanged()
        invalidateSelf()
        return true
    }

    override fun setFlickDirection(direction: PopupDirection?) {
        val wasDown = down
        flick = direction
        if (wasDown != down) pressureChanged()
        if (candy && direction != null && startX.isNaN()) {
            dragX = when (direction) {
                PopupDirection.LEFT -> -1f
                PopupDirection.RIGHT -> 1f
                else -> 0f
            }
            dragY = when (direction) {
                PopupDirection.TOP -> -1f
                PopupDirection.BOTTOM -> 1f
                else -> 0f
            }
        }
        invalidateSelf()
    }

    override fun setHotspot(x: Float, y: Float) {
        if (!candy || !down) return
        if (startX.isNaN()) { startX = x; startY = y }
        dragX = ((x - startX) / (65f * dp)).coerceIn(-1f, 1f)
        dragY = ((y - startY) / (60f * dp)).coerceIn(-1f, 1f)
        invalidateSelf()
    }

    private fun pressureChanged() {
        if (!candy) return
        if (!down) {
            rebound()
            return
        }
        jumpToCurrentState()
        startX = Float.NaN
        dragX = 0f
        dragY = 0f
        strength = motionStrength()
    }

    private fun motionStrength(): Float {
        val feedback = host()?.rootView?.getTag(R.id.skin_key_feedback) as? SkinKeyFeedback
        return when (feedback?.strength) { 0 -> .58f; 2 -> 1.21f; else -> 1f }
    }

    override fun bounce() {
        if (!candy || down) return
        dragX = 0f
        dragY = 0f
        rebound()
    }

    private fun rebound() {
        val view = host() ?: return
        if (!isVisible || !view.isAttachedToWindow || !view.isShown) return
        strength = motionStrength()
        if (strength == 0f) return
        released = SystemClock.uptimeMillis()
        invalidateSelf()
    }

    override fun jumpToCurrentState() {
        if (released == 0L) return
        released = 0L
        unscheduleSelf(frame)
        invalidateSelf()
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) jumpToCurrentState()
        return changed
    }

    private fun transformCandy(canvas: Canvas) {
        if (down) {
            val x = dragX * strength
            val y = dragY * strength
            canvas.translate(4f * x * dp, 4f * y * dp)
            canvas.rotate(2.6f * x, face.centerX(), face.centerY())
            canvas.scale(1f - .086f * strength + .15f * abs(x), 1f - .13f * strength + .20f * abs(y),
                face.centerX(), face.centerY())
        } else if (released != 0L) {
            val view = host()
            if (view == null || !isVisible || !view.isAttachedToWindow || !view.isShown) {
                jumpToCurrentState()
                return
            }
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - released).toFloat()
            if (elapsed > 650f) {
                jumpToCurrentState()
                return
            }
            val q = exp(-elapsed * .0068f) * sin((elapsed - 26f) * .026f) * strength
            canvas.translate(-dragX * 4.5f * q * dp, -4.5f * q * dp)
            canvas.scale(1f - .067f * q, 1f + .144f * q, face.centerX(), face.centerY())
            // The host can redraw a cap more than once between two scheduled frames.
            unscheduleSelf(frame)
            scheduleSelf(frame, now + 16L)
        }
    }

    override fun draw(canvas: Canvas) {
        if (face.isEmpty || opacity == 0) return
        val active = down || selected
        if (candy && letter) updateCandyTint()
        canvas.withSave {
            if (candy) transformCandy(this)
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = if (candy) 0xff923d43.toInt() else 0xff060919.toInt()
            paint.alpha = if (candy) opacity / 3 else opacity * 3 / 4
            drawRoundRect(face.left, face.top + 2f * dp, face.right, face.bottom + 2f * dp,
                radius, radius, paint)
            paint.shader = if (active && !candy) pressed else surface
            paint.alpha = opacity
            drawRoundRect(face, radius, radius, paint)
            if (tint != null) {
                paint.shader = tint
                paint.alpha = if (action) opacity else opacity * 2 / 3
                drawRoundRect(face, radius, radius, paint)
            }
            paint.shader = null
            if (active && candy) {
                paint.color = 0xffa52d41.toInt()
                paint.alpha = opacity / 6
                drawRoundRect(face, radius, radius, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (active) 1.55f * dp else dp
            paint.color = when {
                active -> if (candy) 0xfff64d70.toInt() else 0xffff7056.toInt()
                candy || action -> Color.WHITE
                else -> 0xffc3deff.toInt()
            }
            paint.alpha = when {
                active -> opacity
                candy || action -> opacity / 2
                else -> opacity / 6
            }
            drawRoundRect(face, radius, radius, paint)
            paint.style = Paint.Style.FILL
            paint.shader = shine
            paint.alpha = opacity
            val left = face.left + face.width() * .1f
            val top = face.top + if (candy) face.height() * .1f else 0f
            if (candy) rotate(-6f, left, top)
            drawOval(left, top, left + face.width() * .37f, top + if (candy) 3f * dp else dp, paint)
        }
    }

    override fun getConstantState(): ConstantState = Factory(skin, dp, qwerty, role)

    private class Factory(
        val skin: GestureSkin, val dp: Float, val qwerty: Boolean, val role: SkinKeyRole,
    ) : ConstantState() {
        override fun newDrawable() = GestureKeyDrawable(skin, dp, qwerty, role)
        override fun newDrawable(res: Resources?) =
            GestureKeyDrawable(skin, res?.displayMetrics?.density ?: dp, qwerty, role)
        override fun getChangingConfigurations() = 0
    }

    override fun getAlpha() = opacity
    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val flavors = intArrayOf(0xffff7294.toInt(), 0xffffae49.toInt(), 0xff46e3c2.toInt(), 0xffff85ab.toInt())
    }
}
