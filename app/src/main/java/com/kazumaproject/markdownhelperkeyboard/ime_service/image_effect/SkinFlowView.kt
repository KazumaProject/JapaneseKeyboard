package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Both renderers work in screen coordinates, including when the keyboard is floating. */
internal class SkinFlowView(
    context: Context,
    val settings: SkinFlowSettings,
    private var bunsetsuBar: View? = null,
    private val onEmpty: () -> Unit = {}
) : FrameLayout(context) {
    private val board = Rect()
    private val screen = Rect()
    private val editPanel = Rect()
    private var observedTree: ViewTreeObserver? = null
    private val refreshClip = ViewTreeObserver.OnGlobalLayoutListener { invalidate() }
    private val location = IntArray(2)
    private val motifs: SkinMotifs?
    private val ink: SkinInkField?
    private var water: SkinInkSurface? = null
    private val nextFrame = Runnable { postInvalidateOnAnimation() }
    private var lastTouch = 0L
    val lifetimeMs: Long

    init {
        setWillNotDraw(false)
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
                water = SkinInkSurface(context, settings, lifetimeMs, onEmpty) {
                    removeView(water)
                    water = null
                    postInvalidateOnAnimation()
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isHardwareAccelerated) water = null
        water?.let {
            if (it.parent == null) addView(it)
            // A TextureView can refresh without re-recording this parent's clip.
            observedTree = bunsetsuBar?.viewTreeObserver
            observedTree?.addOnGlobalLayoutListener(refreshClip)
        }
    }

    fun add(
        x: Float, y: Float, bounds: Rect, start: Boolean, pointerId: Int, end: Boolean,
        now: Long = SystemClock.uptimeMillis(),
    ) {
        board.set(bounds)
        lastTouch = now
        removeCallbacks(nextFrame)
        motifs?.add(x, y, start, pointerId, end, now)
        // Keep the bounded touch history for fallback, without allocating a CPU grid.
        ink?.add(x, y, start, pointerId, end, now)
        water?.let {
            it.add(x, y, bounds, start, pointerId, end, now)
            if (isAttachedToWindow) return
        }
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        observedTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(refreshClip)
        observedTree = null
        bunsetsuBar = null
        super.onDetachedFromWindow()
    }

    // The bar and its candidate row share a parent on docked and floating keyboards.
    // Clip the entire layer so the same exclusion covers canvas effects and the ink TextureView.
    override fun draw(canvas: Canvas) {
        getLocationOnScreen(location)
        screen.set(location[0], location[1], location[0] + width, location[1] + height)
        val bar = bunsetsuBar
        val panel = bar?.parent as? View
        if (bar?.isShown != true || panel == null || !panel.getGlobalVisibleRect(editPanel)) {
            super.draw(canvas)
            return
        }
        panel.rootView.getLocationOnScreen(location)
        editPanel.offset(location[0] - screen.left, location[1] - screen.top)
        canvas.withSave {
            if (Build.VERSION.SDK_INT >= 26) clipOutRect(editPanel)
            else @Suppress("DEPRECATION") clipRect(editPanel, Region.Op.DIFFERENCE)
            super.draw(canvas)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (water != null && canvas.isHardwareAccelerated) return
        if (width <= 0 || height <= 0) return
        val now = SystemClock.uptimeMillis()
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
