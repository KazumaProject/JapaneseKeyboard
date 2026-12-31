package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.graphics.Canvas
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.core.graphics.withSave
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.FloatingWindowCoordinates
import timber.log.Timber

/**
 * Keep the pet anchored to the keyboard while a paw or tongue extends outside it.
 * Draw the whole pose together so two independently presented windows can't split the arm.
 */
internal class PetReachLayer(
    private val host: View,
    private val painter: KeyboardPetPainter,
    private val appearance: PetAppearance,
    private val pose: PetPose,
) : View(host.context) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val hostPosition = IntArray(2)
    private val layerPosition = IntArray(2)
    private var originX = 0f
    private var originY = 0f
    private var petScale = 0f
    var hasDrawn = false
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show() {
        // Floating and split keyboards are already panels. Attach to their IME parent.
        val parentToken = host.applicationWindowToken ?: return
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_APPLICATION_SUB_PANEL,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT
        ).apply {
            token = parentToken
            gravity = Gravity.TOP or Gravity.LEFT
            setTitle("Keyboard pet reach")
            FloatingWindowCoordinates(manager).configure(this)
        }
        try {
            manager.addView(this, params)
        } catch (error: WindowManager.BadTokenException) {
            // The IME may have closed while the gesture was being dispatched.
            Timber.w(error, "Could not attach pet reach to the keyboard window")
        }
    }

    fun update(x: Float, y: Float, scale: Float) {
        originX = x
        originY = y
        petScale = scale
    }

    fun dismiss() {
        if (parent != null) manager.removeViewImmediate(this)
    }

    override fun onDraw(canvas: Canvas) {
        if (!host.isShown || petScale <= 0f) return
        host.getLocationOnScreen(hostPosition)
        getLocationOnScreen(layerPosition)
        canvas.withSave {
            translate((hostPosition[0] - layerPosition[0]).toFloat(), (hostPosition[1] - layerPosition[1]).toFloat())
            scale(host.scaleX, host.scaleY)
            translate(originX, originY)
            scale(petScale, petScale)
            painter.draw(this, appearance, pose)
            hasDrawn = true
        }
    }
}
