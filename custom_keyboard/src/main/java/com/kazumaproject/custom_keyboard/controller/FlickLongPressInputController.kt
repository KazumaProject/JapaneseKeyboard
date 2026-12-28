package com.kazumaproject.custom_keyboard.controller

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import com.kazumaproject.core.domain.extensions.disableAnimations
import androidx.core.graphics.drawable.toDrawable
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.flick.FixedGestureSessionConfigSource
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.custom_keyboard.view.TfbiFlickPopupView
import kotlin.math.abs
import kotlin.math.atan2

@SuppressLint("ClickableViewAccessibility")
class FlickLongPressInputController(
    private val context: Context,
    private val gestureConfigSource: GestureSessionConfigSource
) {

    constructor(
        context: Context,
        flickSensitivity: Float
    ) : this(
        context = context,
        gestureConfigSource = FixedGestureSessionConfigSource(
            GestureSessionConfig(
                settingsRevision = 0L,
                flickSensitivity = 100,
                flickThresholdPx = flickSensitivity.coerceAtLeast(1f),
                longPressTimeoutMillis =
                    ViewConfiguration.getLongPressTimeout().toLong().coerceIn(100L, 2_000L)
            )
        )
    )

    interface Listener {
        fun onPress(character: String)
        fun onCommit(character: String, isFlick: Boolean)
    }

    companion object {
        private const val MAX_ANGLE_DIFFERENCE = 70.0
    }

    var listener: Listener? = null

    private var attachedView: View? = null
    private var normalMap: Map<TfbiFlickDirection, String> = emptyMap()
    private var longPressMap: Map<TfbiFlickDirection, String> = emptyMap()
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var currentDirection: TfbiFlickDirection? = null
    private var longPressDirection: TfbiFlickDirection? = null
    private var isTouchActive = false
    private var isLongPressActive = false
    private var activeGestureConfig: GestureSessionConfig? = null

    private var popupView: TfbiFlickPopupView? = null
    private var popupWindow: PopupWindow? = null
    private var popupWindowAnchorProvider: (() -> View?)? = null
    private var inputTextTransform: (String) -> String = { it }

    private var popupBackgroundColor: Int? = null
    private var popupHighlightedColor: Int? = null
    private var popupTextColor: Int? = null
    private var popupStyle = PopupViewStyle(100, 20f)

    private val longPressRunnable = Runnable {
        val direction = longPressDirection ?: return@Runnable
        if (!isTouchActive || currentDirection != direction || isLongPressActive) return@Runnable
        if (longPressMap[direction].orEmpty().isEmpty()) return@Runnable

        isLongPressActive = true
        updatePopupCharacters()
        popupView?.setPresentationMode(TfbiFlickPopupView.PresentationMode.LONG_PRESS)
        popupView?.highlightDirection(direction)
    }

    fun setPopupColors(backgroundColor: Int, highlightedColor: Int, textColor: Int) {
        popupBackgroundColor = backgroundColor
        popupHighlightedColor = highlightedColor
        popupTextColor = textColor
    }

    fun applyPopupViewStyle(style: PopupViewStyle) {
        popupStyle = style.clamped()
        popupView?.applyPopupViewStyle(popupStyle)
    }

    fun setPopupWindowAnchorProvider(provider: (() -> View?)?) {
        popupWindowAnchorProvider = provider
    }

    fun setInputTextTransform(transform: (String) -> String) {
        inputTextTransform = transform
        popupView?.setInputTextTransform(transform)
    }

    fun attach(
        view: View,
        normalMap: Map<TfbiFlickDirection, String>,
        longPressMap: Map<TfbiFlickDirection, String>
    ) {
        clearLongPressCallback()
        resetState()
        attachedView?.setOnTouchListener(null)
        attachedView = view
        this.normalMap = normalMap
        this.longPressMap = longPressMap
        view.setOnTouchListener { _, event -> handleTouchEvent(event) }
    }

    fun cancel() {
        clearLongPressCallback()
        resetState()
        attachedView?.setOnTouchListener(null)
        attachedView = null
        listener = null
        popupWindowAnchorProvider = null
        inputTextTransform = { it }
        normalMap = emptyMap()
        longPressMap = emptyMap()
    }

    private fun handleTouchEvent(event: MotionEvent): Boolean {
        val view = attachedView ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleTouchDown(event, view)
            MotionEvent.ACTION_MOVE -> handleTouchMove(event)
            MotionEvent.ACTION_UP -> handleTouchUp()
            MotionEvent.ACTION_CANCEL -> resetState()
        }
        return true
    }

    private fun handleTouchDown(event: MotionEvent, view: View) {
        resetState()
        activeGestureConfig = gestureConfigSource.snapshot()
        isTouchActive = true
        initialTouchX = event.x
        initialTouchY = event.y
        currentDirection = TfbiFlickDirection.TAP.takeIf { isConfigured(it) }
        listener?.onPress(normalMap[TfbiFlickDirection.TAP].orEmpty())

        if (hasAnyConfiguredOutput()) {
            showPopup(view)
            popupView?.highlightDirection(TfbiFlickDirection.TAP)
        }
        scheduleLongPressIfNeeded(currentDirection)
    }

    private fun handleTouchMove(event: MotionEvent) {
        if (!isTouchActive) return
        val dx = event.x - initialTouchX
        val dy = event.y - initialTouchY
        val nextDirection = resolveDirection(dx, dy)

        if (nextDirection == currentDirection) return

        currentDirection = nextDirection
        isLongPressActive = false
        popupView?.setPresentationMode(TfbiFlickPopupView.PresentationMode.FLICK)
        scheduleLongPressIfNeeded(nextDirection)
        updatePopupCharacters()
        popupView?.highlightDirection(nextDirection ?: TfbiFlickDirection.TAP)
    }

    private fun handleTouchUp() {
        if (!isTouchActive) return
        val direction = currentDirection
        val output = if (direction == null) {
            ""
        } else if (isLongPressActive) {
            longPressMap[direction].orEmpty().ifEmpty { normalMap[direction].orEmpty() }
        } else {
            normalMap[direction].orEmpty()
        }

        if (direction != null && output.isNotEmpty()) {
            listener?.onCommit(output, direction != TfbiFlickDirection.TAP)
        }
        resetState()
    }

    private fun scheduleLongPressIfNeeded(direction: TfbiFlickDirection?) {
        clearLongPressCallback()
        longPressDirection = direction
        if (direction == null || longPressMap[direction].orEmpty().isEmpty()) return
        attachedView?.postDelayed(
            longPressRunnable,
            currentGestureConfig().longPressTimeoutMillis
        )
    }

    private fun resolveDirection(dx: Float, dy: Float): TfbiFlickDirection? {
        val config = currentGestureConfig()
        if (
            !FlickGestureMath.isThresholdCrossed(
                deltaX = dx,
                deltaY = dy,
                thresholdPx = config.flickThresholdPx,
                thresholdShape = config.flickThresholdShape,
                profile = config.flickGestureProfile
            )
        ) {
            return TfbiFlickDirection.TAP.takeIf { isConfigured(it) }
        }

        val direction = calculateRawDirection(dx, dy) ?: return null
        return direction.takeIf { isConfigured(it) }
    }

    private fun calculateRawDirection(dx: Float, dy: Float): TfbiFlickDirection? {
        val centerAngles = mapOf(
            TfbiFlickDirection.RIGHT to 0.0,
            TfbiFlickDirection.DOWN_RIGHT to 35.0,
            TfbiFlickDirection.DOWN to 90.0,
            TfbiFlickDirection.DOWN_LEFT to 125.0,
            TfbiFlickDirection.LEFT to 180.0,
            TfbiFlickDirection.UP_LEFT to -125.0,
            TfbiFlickDirection.UP to -90.0,
            TfbiFlickDirection.UP_RIGHT to -35.0
        )

        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        val closest = centerAngles.map { (direction, centerAngle) ->
            val targetAngle = if (direction == TfbiFlickDirection.LEFT && angle < 0) {
                -180.0
            } else {
                centerAngle
            }

            var diff = abs(angle - targetAngle)
            if (diff > 180) diff = 360 - diff
            direction to diff
        }.minByOrNull { it.second }

        if (closest == null || closest.second > MAX_ANGLE_DIFFERENCE) return null
        return closest.first
    }

    private fun isConfigured(direction: TfbiFlickDirection): Boolean =
        normalMap[direction].orEmpty().isNotEmpty() ||
                longPressMap[direction].orEmpty().isNotEmpty()

    private fun hasAnyConfiguredOutput(): Boolean =
        TfbiFlickDirection.entries.any { isConfigured(it) }

    private fun displayCharacter(direction: TfbiFlickDirection): String {
        val longPress = longPressMap[direction].orEmpty()
        if (isLongPressActive && currentDirection == direction && longPress.isNotEmpty()) {
            return longPress
        }
        return normalMap[direction].orEmpty()
    }

    private fun updatePopupCharacters() {
        popupView?.setCharacters(
            displayCharacter(TfbiFlickDirection.TAP),
            TfbiFlickDirection.entries
                .filter { it != TfbiFlickDirection.TAP && isConfigured(it) }
                .associateWith { displayCharacter(it) }
        )
    }

    private fun showPopup(anchorView: View) {
        popupWindow?.dismiss()
        popupView = TfbiFlickPopupView(context).apply {
            setInputTextTransform(inputTextTransform)
            if (popupBackgroundColor != null && popupHighlightedColor != null && popupTextColor != null) {
                setColors(popupBackgroundColor!!, popupHighlightedColor!!, popupTextColor!!)
            }
            applyPopupViewStyle(popupStyle)
        }
        updatePopupCharacters()

        val scale = popupStyle.sizeScalePercent.coerceIn(50, 200) / 100f
        val popupWidth = (anchorView.width * 3 * scale).toInt().coerceAtLeast(1)
        val popupHeight = (anchorView.height * 3 * scale).toInt().coerceAtLeast(1)
        popupWindow = PopupWindow(popupView, popupWidth, popupHeight, false).apply {
            isTouchable = false
            isFocusable = false
            setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
            isClippingEnabled = false
            disableAnimations()
        }

        val windowAnchor = popupWindowAnchorProvider?.invoke() ?: anchorView
        if (!isAnchorReady(anchorView, windowAnchor)) return
        val location = getLocationRelativeToWindowAnchor(anchorView, windowAnchor)
        val offsetX = location[0] + anchorView.width / 2 - popupWidth / 2
        val offsetY = location[1] + anchorView.height / 2 - popupHeight / 2
        runCatching {
            popupWindow?.showAtLocation(windowAnchor, Gravity.NO_GRAVITY, offsetX, offsetY)
        }
    }

    private fun resetState() {
        clearLongPressCallback()
        popupWindow?.dismiss()
        popupWindow = null
        popupView = null
        isTouchActive = false
        isLongPressActive = false
        currentDirection = null
        longPressDirection = null
        activeGestureConfig = null
    }

    private fun currentGestureConfig(): GestureSessionConfig {
        return activeGestureConfig ?: gestureConfigSource.snapshot()
    }

    private fun clearLongPressCallback() {
        attachedView?.removeCallbacks(longPressRunnable)
    }

    private fun isAnchorReady(keyAnchor: View, windowAnchor: View?): Boolean {
        if (!keyAnchor.isAttachedToWindow) return false
        if (windowAnchor == null) return false
        if (!windowAnchor.isAttachedToWindow) return false
        return windowAnchor.windowToken != null
    }
}
