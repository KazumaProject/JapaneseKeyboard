package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Both renderers work in screen coordinates, including when the keyboard is floating. */
internal class SkinFlowView(
    context: Context,
    val settings: SkinFlowSettings,
    private val onEmpty: () -> Unit = {}
) : View(context) {
    private val board = Rect()
    private val screen = Rect()
    private val location = IntArray(2)
    private val motifs: SkinMotifs?
    private val ink: SkinInkField?
    private val nextFrame = Runnable { postInvalidateOnAnimation() }
    private var lastTouch = 0L
    val lifetimeMs: Long

    init {
        val metrics = resources.displayMetrics
        when (settings.id) {
            KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY -> {
                motifs = SkinMotifs(settings, metrics.density)
                ink = null
                lifetimeMs = motifs.lifetimeMs
            }
            else -> {
                motifs = null
                ink = SkinInkField(settings, metrics.density)
                lifetimeMs = if (settings.outside) 4200L else 1600L
            }
        }
    }

    fun add(x: Float, y: Float, bounds: Rect, start: Boolean, pointerId: Int, end: Boolean) {
        board.set(bounds)
        val now = SystemClock.uptimeMillis()
        lastTouch = now
        removeCallbacks(nextFrame)
        motifs?.add(x, y, start, pointerId, end, now)
        ink?.add(x, y, start, pointerId, end, now)
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val now = SystemClock.uptimeMillis()
        getLocationOnScreen(location)
        screen.set(location[0], location[1], location[0] + width, location[1] + height)
        var active = false
        canvas.withSave {
            translate(-screen.left.toFloat(), -screen.top.toFloat())
            active = if (motifs != null) {
                clipRect(board.left, screen.top, board.right, board.bottom)
                motifs.draw(this, board, now)
            } else {
                clipRect(
                    board.left, if (settings.outside) screen.top else board.top,
                    board.right, if (settings.inside) board.bottom else board.top
                )
                ink!!.draw(this, screen, board, now, lifetimeMs)
            }
        }
        // Touch samples always request the next frame. Between samples, leave alternate
        // vsyncs for the IME on fast displays and during the slow drift after typing.
        when {
            !active -> onEmpty()
            (display?.refreshRate ?: 60f) >= 80f || now - lastTouch > 700L -> postOnAnimation(nextFrame)
            else -> postInvalidateOnAnimation()
        }
    }
}
