package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.FloatingWindowCoordinates
import timber.log.Timber
import kotlin.math.roundToInt

/** Keeps the editor outside the IME's reported height and follows the active keyboard. */
internal class BunsetsuEditBarWindow(
    context: Context,
    private val onBoundsChanged: () -> Unit,
) : View.OnAttachStateChangeListener {
    val bar = BunsetsuEditBarView(context).apply {
        id = R.id.bunsetsu_edit_bar
        clipToOutline = true
        elevation = 6 * resources.displayMetrics.density
    }

    private val manager = context.getSystemService(WindowManager::class.java)
    private val coordinates = FloatingWindowCoordinates(manager)
    private val gap = (6 * context.resources.displayMetrics.density).roundToInt()
    private var anchor: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var colors: CandidatePanelColors? = null
    private val location = IntArray(2)
    private val followKeyboard = ViewTreeObserver.OnPreDrawListener {
        val view = anchor ?: return@OnPreDrawListener true
        view.getLocationOnScreen(location)
        if (!view.isShown || location[0] != lastX || location[1] != lastY ||
            view.width != lastWidth || view.height != lastHeight
        ) position()
        true
    }
    private var lastX = 0
    private var lastY = 0
    private var lastWidth = 0
    private var lastHeight = 0

    var screenBounds: Rect? = null
        private set
    val isShowing: Boolean get() = screenBounds != null

    init {
        coordinates.observeLegacyOrigin(bar, { params }, ::position)
    }

    fun applyThemeColors(value: CandidatePanelColors) {
        if (value == colors) return
        colors = value
        bar.applyThemeColors(value)
        bar.background = background(bar.context, value)
    }

    fun show(keyboard: View, imeRoot: View) {
        // The keyboard can itself be a sub-window. Only the IME can own our panel.
        val token = imeRoot.windowToken ?: return dismiss()
        if (!keyboard.isShown || !keyboard.isAttachedToWindow) return dismiss()
        if (anchor !== keyboard || params?.token != token) {
            dismiss()
            anchor = keyboard
            keyboard.addOnAttachStateChangeListener(this)
            keyboard.viewTreeObserver.addOnPreDrawListener(followKeyboard)
            params = WindowManager.LayoutParams().apply {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                format = PixelFormat.TRANSLUCENT
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                gravity = Gravity.TOP or Gravity.LEFT
                this.token = token
                setTitle("Bunsetsu edit bar")
                coordinates.configure(this)
            }
        }
        position()
    }

    private fun position() {
        val view = anchor ?: return
        val layout = params ?: return
        if (!view.isShown) return dismiss()
        val area = coordinates.safeArea(view)
        if (area.isEmpty || view.width <= 0) return
        view.getLocationOnScreen(location)
        lastX = location[0]
        lastY = location[1]
        lastWidth = view.width
        lastHeight = view.height
        val width = (minOf(view.width, area.width()) - 2 * gap).coerceAtLeast(1)
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(area.height(), View.MeasureSpec.AT_MOST),
        )
        val height = bar.measuredHeight
        val x = (lastX + (view.width - width) / 2).coerceIn(area.left, area.right - width)
        val above = lastY - gap - height
        val below = lastY + view.height + gap
        val y = if (above < area.top && below + height <= area.bottom) below
            else above.coerceIn(area.top, area.bottom - height)
        val oldX = layout.x
        val oldY = layout.y
        coordinates.position(layout, x, y)
        if (bar.parent != null && oldX == layout.x && oldY == layout.y &&
            layout.width == width && layout.height == height
        ) return
        layout.width = width
        layout.height = height
        try {
            if (bar.parent == null) manager.addView(bar, layout)
            else manager.updateViewLayout(bar, layout)
        } catch (error: RuntimeException) {
            Timber.w(error, "Unable to position bunsetsu edit bar")
            return dismiss()
        }
        screenBounds = Rect(x, y, x + width, y + height)
        onBoundsChanged()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = dismiss()

    fun dismiss() {
        anchor?.let {
            it.removeOnAttachStateChangeListener(this)
            it.viewTreeObserver.takeIf { tree -> tree.isAlive }?.removeOnPreDrawListener(followKeyboard)
        }
        anchor = null
        params = null
        if (bar.parent != null) manager.removeViewImmediate(bar)
        if (screenBounds != null) {
            screenBounds = null
            onBoundsChanged()
        }
    }

    companion object {
        fun background(context: Context, colors: CandidatePanelColors) = GradientDrawable().apply {
            val density = context.resources.displayMetrics.density
            cornerRadius = 18 * density
            setColor(ColorUtils.setAlphaComponent(colors.background, 255))
            setStroke(density.roundToInt(), ColorUtils.setAlphaComponent(colors.text, 48))
        }
    }
}
