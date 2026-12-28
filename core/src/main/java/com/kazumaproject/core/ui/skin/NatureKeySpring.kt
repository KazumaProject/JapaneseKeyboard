package com.kazumaproject.core.ui.skin

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import com.kazumaproject.core.R
import kotlin.math.abs
import kotlin.math.hypot

/** Per-key feedback. The label and touch target stay fixed while only the cap moves. */
internal class NatureKeySpring(
    private val key: Drawable,
    private val dp: Float,
    private val gummy: Boolean,
) {
    private var animating = false
    private var startedAt = 0L
    private var duration = 0L
    private var pressing = false
    private var compression = 0f
    var releaseOpacity = 0f
        private set
    private var strength = 1f
    private var startX = Float.NaN
    private var startY = 0f
    private var dragX = 0f
    private var dragY = 0f
    private val frame = Runnable { key.invalidateSelf() }

    private fun hostView(): View? {
        // Custom layouts can wrap the cap and a separate label in a LayerDrawable.
        var owner = key.callback
        while (owner is Drawable) owner = owner.callback
        return owner as? View
    }

    fun press(down: Boolean) {
        finish(down)
        if (down) {
            startX = Float.NaN
            dragX = 0f
            dragY = 0f
        }
        val view = hostView() ?: return
        if (!key.isVisible || !view.isAttachedToWindow || !view.isShown) return
        val feedback = view.rootView.getTag(R.id.skin_key_feedback) as? SkinKeyFeedback
        strength = when (feedback?.strength) {
            0 -> .68f
            2 -> 1.18f
            else -> 1f
        }
        // Gummy keys rebound independently of bubble visibility and legacy clipping settings.
        if (!gummy && (down || feedback?.inside == false)) return
        val now = SystemClock.uptimeMillis()
        startedAt = now
        duration = when {
            down -> 65L
            gummy -> 520L
            else -> 208L
        }
        animating = true
        applyFraction(0f)
        key.invalidateSelf()
        key.scheduleSelf(frame, now + FRAME_INTERVAL_MS)
    }

    fun advance(now: Long = SystemClock.uptimeMillis()) {
        if (!animating) return
        val view = hostView()
        if (view == null || !key.isVisible || !view.isAttachedToWindow || !view.isShown) {
            finish(pressing)
            return
        }
        val elapsed = (now - startedAt).coerceAtLeast(0L)
        if (elapsed >= duration) {
            finish(pressing)
            return
        }
        applyFraction(elapsed.toFloat() / duration)
        // The host can redraw a cap more than once between two scheduled frames.
        key.unscheduleSelf(frame)
        key.scheduleSelf(frame, now + FRAME_INTERVAL_MS)
    }

    private fun applyFraction(t: Float) {
        compression = when {
            pressing -> .5f + squeeze.getInterpolation(t) * .5f
            gummy -> 1f - rebound.getInterpolation(t)
            else -> {
                releaseOpacity = 1f - t
                1f - ink.getInterpolation(t)
            }
        }
    }

    fun finish(down: Boolean) {
        animating = false
        startedAt = 0L
        duration = 0L
        key.unscheduleSelf(frame)
        pressing = down
        releaseOpacity = 0f
        compression = if (down) 1f else 0f
    }

    // Cross-flick keys forward finger coordinates, relative to the initial contact.
    fun move(x: Float, y: Float) {
        if (startX.isNaN()) {
            startX = x
            startY = y
        }
        val dx = x - startX
        val dy = y - startY
        val distance = maxOf(60f * dp, hypot(dx, dy))
        dragX = dx / distance
        dragY = dy / distance
        key.invalidateSelf()
    }

    // Standard segmented keys only forward the discrete direction.
    fun flick(direction: PopupDirection) {
        if (!gummy || !startX.isNaN()) return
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

    fun transform(canvas: Canvas, face: RectF, depth: Float) {
        if (compression == 0f) return
        if (!gummy) {
            val scale = 1f - .062f * compression
            canvas.translate(0f, depth * compression)
            canvas.scale(scale, scale, face.centerX(), face.centerY())
            return
        }
        val pressure = compression * strength
        val sx = 1f + pressure * (.135f + .14f * abs(dragX) - .36f * abs(dragY))
        val sy = 1f + pressure * (-.29f + .55f * abs(dragY))
        canvas.translate(8f * dp * dragX * pressure, (7f * dragY + 2f) * dp * pressure)
        canvas.scale(sx, sy, face.centerX(), face.top + face.height() * .61f)
    }

    private companion object {
        const val FRAME_INTERVAL_MS = 16L
        val squeeze = DecelerateInterpolator()
        // 0 is fully pressed, 1 is at rest. Smooth peaks preserve the direction of a flick.
        val rebound = PathInterpolator(Path().apply {
            moveTo(0f, 0f)
            cubicTo(.07f, 0f, .14f, 1.79f, .23f, 1.79f)
            cubicTo(.31f, 1.79f, .38f, .57f, .46f, .57f)
            cubicTo(.53f, .57f, .60f, 1.22f, .67f, 1.22f)
            cubicTo(.73f, 1.22f, .79f, .93f, .85f, .93f)
            cubicTo(.90f, .93f, .95f, 1f, 1f, 1f)
        })
        val ink = PathInterpolator(Path().apply {
            moveTo(0f, 0f)
            cubicTo(.12f, 1.14f, .19f, 1.39f, .49f, 1.39f)
            cubicTo(.61f, 1.07f, .69f, 1f, 1f, 1f)
        })
    }
}
