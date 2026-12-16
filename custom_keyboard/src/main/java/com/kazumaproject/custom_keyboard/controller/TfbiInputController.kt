package com.kazumaproject.custom_keyboard.view

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import com.kazumaproject.core.domain.extensions.disableAnimations
import androidx.core.graphics.drawable.toDrawable
import com.kazumaproject.core.data.popup.TfbiFlickStartPositionMode
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.ui.skin.AboveKeyFlickPopup
import com.kazumaproject.core.data.popup.TfbiPopupPresentationMode
import com.kazumaproject.core.domain.flick.FixedGestureSessionConfigSource
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.custom_keyboard.controller.TfbiGuidePopupHost
import com.kazumaproject.custom_keyboard.controller.guardTfbiSecondStageDiagonal
import com.kazumaproject.custom_keyboard.controller.getLocationRelativeToWindowAnchor
import com.kazumaproject.custom_keyboard.controller.isTfbiGuideTapCell
import com.kazumaproject.custom_keyboard.controller.resolveTfbiGuideFingerPosition
import com.kazumaproject.custom_keyboard.controller.resolveTfbiGuideGridDirection
import com.kazumaproject.custom_keyboard.data.TfbiGuideFingerPosition
import com.kazumaproject.custom_keyboard.data.TfbiGuidePopupState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

@SuppressLint("ClickableViewAccessibility")
class TfbiInputController(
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

    interface TfbiListener {
        fun onPress(first: TfbiFlickDirection, second: TfbiFlickDirection)
        fun onFlick(first: TfbiFlickDirection, second: TfbiFlickDirection)
        fun onLongPressFlick(first: TfbiFlickDirection, second: TfbiFlickDirection): Boolean = false
        fun onSelectionChanged(
            first: TfbiFlickDirection,
            second: TfbiFlickDirection,
            isLongPress: Boolean,
        ) {}
        fun onCanceled() {}
    }

    private enum class FlickState { NEUTRAL, FIRST_FLICK_DETERMINED }

    companion object {
        private const val MAX_ANGLE_DIFFERENCE = 70.0
        private const val CANCEL_THRESHOLD = 70f
    }

    private var flickState: FlickState = FlickState.NEUTRAL
    private var firstFlickDirection: TfbiFlickDirection = TfbiFlickDirection.TAP
    private var currentSecondFlickDirection: TfbiFlickDirection = TfbiFlickDirection.TAP
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var intermediateTouchX = 0f
    private var intermediateTouchY = 0f
    private var isLongPressModeActive = false
    private var activeGestureConfig: GestureSessionConfig? = null
    private var currentFingerPosition: TfbiGuideFingerPosition? = null
    private var tfbiFlickStartPositionMode = TfbiFlickStartPositionMode.TOUCH_POINT
    private var activeTfbiFlickStartPositionMode = TfbiFlickStartPositionMode.TOUCH_POINT

    var listener: TfbiListener? = null
    internal var aboveKeyPopup: AboveKeyFlickPopup? = null
    private var characterMapProvider: ((TfbiFlickDirection, TfbiFlickDirection) -> String)? = null
    private var longPressCharacterMapProvider: ((TfbiFlickDirection, TfbiFlickDirection) -> String)? = null
    private var attachedView: View? = null

    private var popupView: TfbiFlickPopupView? = null
    private var popupWindow: PopupWindow? = null
    private var popupStyleDirty: Boolean = true
    private var inputTextTransform: (String) -> String = { it }

    private var popupWindowAnchorProvider: (() -> View?)? = null
    private var popupPresentationMode = TfbiPopupPresentationMode.LEGACY_GRID
    private val guidePopupHost by lazy {
        TfbiGuidePopupHost(context) { popupWindowAnchorProvider?.invoke() }
    }

    private var isTouchActive = false
    private val longPressRunnable = Runnable {
        val view = attachedView ?: return@Runnable
        if (!isTouchActive || flickState != FlickState.NEUTRAL || isLongPressModeActive) {
            return@Runnable
        }

        isLongPressModeActive = true
        popupWindow?.dismiss()
        showPopup(view, TfbiFlickDirection.TAP, true)
        listener?.onSelectionChanged(
            TfbiFlickDirection.TAP,
            TfbiFlickDirection.TAP,
            true
        )
    }

    // ▼▼▼ 追加: 色設定保持用の変数 ▼▼▼
    private var popupBackgroundColor: Int? = null
    private var popupHighlightedColor: Int? = null
    private var popupTextColor: Int? = null
    private var popupStyle = PopupViewStyle(100, 20f)

    // ▼▼▼ 追加: 色を設定するメソッド ▼▼▼
    fun setPopupColors(backgroundColor: Int, highlightedColor: Int, textColor: Int) {
        this.popupBackgroundColor = backgroundColor
        this.popupHighlightedColor = highlightedColor
        this.popupTextColor = textColor
        popupStyleDirty = true
        guidePopupHost.setColors(backgroundColor, highlightedColor, textColor)
    }

    fun applyPopupViewStyle(style: PopupViewStyle) {
        popupStyle = PopupViewStyle(
            sizeScalePercent = style.sizeScalePercent.coerceIn(50, 200),
            textSizeSp = style.textSizeSp.coerceIn(8f, 48f),
            backgroundColor = style.backgroundColor,
            textColor = style.textColor,
            skinId = style.skinId
        )
        popupStyleDirty = true
        popupView?.applyPopupViewStyle(popupStyle)
        guidePopupHost.applyPopupViewStyle(popupStyle)
    }

    fun setPopupPresentationMode(mode: TfbiPopupPresentationMode) {
        if (popupPresentationMode == mode) return
        popupWindow?.dismiss()
        guidePopupHost.dismiss()
        popupWindow = null
        popupView = null
        popupStyleDirty = true
        popupPresentationMode = mode
    }

    fun setTfbiFlickStartPositionMode(mode: TfbiFlickStartPositionMode) {
        tfbiFlickStartPositionMode = mode
    }

    fun setPopupWindowAnchorProvider(provider: (() -> View?)?) {
        popupWindowAnchorProvider = provider
    }

    fun setInputTextTransform(transform: (String) -> String) {
        inputTextTransform = transform
        popupStyleDirty = true
        popupView?.setInputTextTransform(transform)
        guidePopupHost.setInputTextTransform(transform)
    }

    fun attach(
        view: View,
        provider: (TfbiFlickDirection, TfbiFlickDirection) -> String,
        longPressProvider: (TfbiFlickDirection, TfbiFlickDirection) -> String = { _, _ -> "" }
    ) {
        this.attachedView = view
        this.characterMapProvider = provider
        this.longPressCharacterMapProvider = longPressProvider

        view.setOnTouchListener { _, event -> handleTouchEvent(event) }
    }

    fun cancel() {
        listener?.onCanceled()
        activeGestureConfig = null
        clearLongPressCallback(attachedView)
        isTouchActive = false
        resetState()
        popupWindow = null
        popupView = null
        popupStyleDirty = true
        attachedView?.setOnTouchListener(null)
        attachedView = null
    }

    private fun handleTouchEvent(event: MotionEvent): Boolean {
        // Log.d("TfbInput", "handleTouchEvent: ${MotionEvent.actionToString(event.action)}")

        val view = attachedView ?: return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                handleTouchDown(event, view)
            }

            MotionEvent.ACTION_MOVE -> {
                handleTouchMove(event, view)
            }

            MotionEvent.ACTION_UP -> {
                handleTouchUp(event)
            }

            MotionEvent.ACTION_CANCEL -> {
                isTouchActive = false
                clearLongPressCallback(attachedView)
                resetState()
                activeGestureConfig = null
                listener?.onCanceled()
            }
        }
        return true
    }

    private fun handleTouchDown(event: MotionEvent, view: View) {
        resetState()
        val gestureConfig = gestureConfigSource.snapshot()
        activeGestureConfig = gestureConfig
        flickState = FlickState.NEUTRAL
        isLongPressModeActive = false
        isTouchActive = true
        initialTouchX = event.x
        initialTouchY = event.y
        activeTfbiFlickStartPositionMode = tfbiFlickStartPositionMode
        currentFingerPosition = resolveTfbiGuideFingerPosition(
            anchor = view,
            event = event,
            startPositionMode = activeTfbiFlickStartPositionMode,
            downX = initialTouchX,
            downY = initialTouchY
        )
        listener?.onPress(TfbiFlickDirection.TAP, TfbiFlickDirection.TAP)

        showPopup(view, TfbiFlickDirection.TAP, false)
        view.removeCallbacks(longPressRunnable)
        view.postDelayed(longPressRunnable, gestureConfig.longPressTimeoutMillis)
    }

    private fun handleTouchMove(event: MotionEvent, view: View) {
        updateGuideFingerPosition(view, event)
        if (flickState == FlickState.NEUTRAL) {
            val dx = event.x - initialTouchX
            val dy = event.y - initialTouchY

            if (isFlickThresholdCrossed(dx, dy)) {
                val enabledFirstDirections = getEnabledFirstFlickDirections()
                val determinedDirection =
                    calculateDirection(dx, dy, currentFlickThreshold(), enabledFirstDirections)
                if (determinedDirection == TfbiFlickDirection.TAP) return

                firstFlickDirection = determinedDirection
                intermediateTouchX = event.x
                intermediateTouchY = event.y
                flickState = FlickState.FIRST_FLICK_DETERMINED
                clearLongPressCallback(view)

                setupSecondStageUI(firstFlickDirection)
                popupView?.highlightDirection(determinedDirection)
                currentSecondFlickDirection = determinedDirection
                updateGuideSecondStage()
            }
        } else {
            val distanceFromInitial = hypot(
                (event.x - initialTouchX).toDouble(),
                (event.y - initialTouchY).toDouble()
            ).toFloat()
            val returnedToGuideCenter = popupPresentationMode == TfbiPopupPresentationMode.GUIDE_ABOVE_KEY &&
                    currentFingerPosition?.let(::isTfbiGuideTapCell) == true
            if (returnedToGuideCenter || (
                        popupPresentationMode != TfbiPopupPresentationMode.GUIDE_ABOVE_KEY &&
                                distanceFromInitial < CANCEL_THRESHOLD
                    )) {
                val fingerPosition = currentFingerPosition
                resetState(preserveLongPressMode = true)
                currentFingerPosition = fingerPosition
                showPopup(view, TfbiFlickDirection.TAP, isLongPressModeActive)
                listener?.onSelectionChanged(
                    TfbiFlickDirection.TAP,
                    TfbiFlickDirection.TAP,
                    isLongPressModeActive
                )
                return
            }
            val dx = event.x - intermediateTouchX
            val dy = event.y - intermediateTouchY
            val enabledSecondDirections = getEnabledSecondFlickDirections(firstFlickDirection)

            var highlightTargetDirection =
                resolveSecondDirection(dx, dy, enabledSecondDirections)

            if (highlightTargetDirection == TfbiFlickDirection.TAP) {
                highlightTargetDirection = firstFlickDirection
            }

            if (highlightTargetDirection != currentSecondFlickDirection) {
                popupView?.highlightDirection(highlightTargetDirection)
                currentSecondFlickDirection = highlightTargetDirection
                updateGuideSecondStage()
            }
        }
        listener?.onSelectionChanged(
            firstFlickDirection,
            currentSecondFlickDirection,
            isLongPressModeActive
        )
    }

    private fun handleTouchUp(event: MotionEvent) {
        isTouchActive = false
        clearLongPressCallback(attachedView)
        if (popupPresentationMode == TfbiPopupPresentationMode.GUIDE_ABOVE_KEY) {
            attachedView?.let { updateGuideFingerPosition(it, event) }
        }

        var finalSecondDirection: TfbiFlickDirection
        if (flickState == FlickState.FIRST_FLICK_DETERMINED) {
            val dx = event.x - intermediateTouchX
            val dy = event.y - intermediateTouchY
            val enabledSecondDirections = getEnabledSecondFlickDirections(firstFlickDirection)
            finalSecondDirection =
                resolveSecondDirection(dx, dy, enabledSecondDirections)

            if (finalSecondDirection == TfbiFlickDirection.TAP && currentSecondFlickDirection != TfbiFlickDirection.TAP) {
                finalSecondDirection = currentSecondFlickDirection
            }
        } else {
            val dx = event.x - initialTouchX
            val dy = event.y - initialTouchY
            val enabledFirstDirections = getEnabledFirstFlickDirections()
            firstFlickDirection =
                calculateDirection(dx, dy, currentFlickThreshold(), enabledFirstDirections)
            finalSecondDirection = if (firstFlickDirection == TfbiFlickDirection.TAP) {
                TfbiFlickDirection.TAP
            } else {
                firstFlickDirection
            }
        }

        if (isLongPressModeActive) {
            val consumed = listener?.onLongPressFlick(firstFlickDirection, finalSecondDirection) == true
            if (!consumed) {
                listener?.onFlick(firstFlickDirection, finalSecondDirection)
            }
        } else {
            listener?.onFlick(firstFlickDirection, finalSecondDirection)
        }
        resetState()
        activeGestureConfig = null
    }

    private fun currentFlickThreshold(): Float {
        return currentGestureConfig().flickThresholdPx
    }

    private fun currentGestureConfig(): GestureSessionConfig {
        return activeGestureConfig ?: gestureConfigSource.snapshot()
    }

    private fun resolveSecondDirection(
        dx: Float,
        dy: Float,
        enabledDirections: Set<TfbiFlickDirection>,
    ): TfbiFlickDirection {
        val config = currentGestureConfig()
        val candidate = calculateDirection(dx, dy, config.flickThresholdPx, enabledDirections)
        return guardTfbiSecondStageDiagonal(
            candidate, firstFlickDirection, dx, dy, config.flickThresholdPx,
            enabledDirections, config.tfbiDiagonalRecognitionMode
        )
    }

    private fun isFlickThresholdCrossed(dx: Float, dy: Float): Boolean {
        val config = currentGestureConfig()
        return FlickGestureMath.isThresholdCrossed(
            deltaX = dx,
            deltaY = dy,
            thresholdPx = config.flickThresholdPx,
            thresholdShape = config.flickThresholdShape
        )
    }

    private fun showPopup(
        anchorView: View,
        baseDirection: TfbiFlickDirection,
        showPetals: Boolean
    ) {
        val config = currentGestureConfig()
        if (showPetals) aboveKeyPopup?.dismiss(anchorView)
        if (showPetals && !config.showLongPressPopup) {
            guidePopupHost.dismiss()
            return
        }
        if (!showPetals && !config.showFlickPopup) return
        if (!showPetals && aboveKeyPopup?.isEnabled == true) {
            showAboveKeyPopup(anchorView, baseDirection, TfbiFlickDirection.TAP)
            return
        }
        if (popupPresentationMode == TfbiPopupPresentationMode.GUIDE_ABOVE_KEY) {
            showGuidePopup(anchorView, baseDirection, showPetals)
        } else {
            showLegacyPopup(anchorView, baseDirection, showPetals)
        }
    }

    private fun showGuidePopup(
        anchorView: View,
        baseDirection: TfbiFlickDirection,
        showPetals: Boolean
    ) {
        val currentText = characterFor(baseDirection, TfbiFlickDirection.TAP)
        val optionLabels = if (showPetals) {
            getEnabledFirstFlickDirections().associateWith { direction ->
                characterFor(direction, direction)
            }.mapValues { (_, output) -> guideOptionLabel(currentText, output) }
        } else {
            emptyMap()
        }
        guidePopupHost.show(
            anchor = anchorView,
            state = TfbiGuidePopupState(
                currentText = currentText,
                currentSlot = TfbiFlickDirection.TAP,
                optionLabels = optionLabels,
                fingerPosition = currentFingerPosition
            ),
            direction = baseDirection.takeUnless { it == TfbiFlickDirection.TAP && !showPetals },
            style = popupStyle,
            inputTextTransform = inputTextTransform
        )
    }

    private fun showLegacyPopup(
        anchorView: View,
        baseDirection: TfbiFlickDirection,
        showPetals: Boolean
    ) {
        if (popupWindow?.isShowing == true && !showPetals) return

        val tapCharacter = characterFor(baseDirection, TfbiFlickDirection.TAP)

        val petalChars = if (showPetals) {
            val enabledDirections = getEnabledFirstFlickDirections()
            enabledDirections.associateWith { direction ->
                characterFor(direction, direction)
            }
        } else {
            emptyMap()
        }

        val view = popupView ?: TfbiFlickPopupView(context).also {
            popupView = it
            popupStyleDirty = true
        }
        if (popupStyleDirty) {
            view.setInputTextTransform(inputTextTransform)
            if (popupBackgroundColor != null && popupHighlightedColor != null && popupTextColor != null) {
                view.setColors(popupBackgroundColor!!, popupHighlightedColor!!, popupTextColor!!)
            }
            view.applyPopupViewStyle(popupStyle)
            popupStyleDirty = false
        }
        view.setCharacters(tapCharacter, petalChars)
        view.highlightDirection(TfbiFlickDirection.TAP)

        val scale = popupStyle.sizeScalePercent.coerceIn(50, 200) / 100f
        val popupWidth = (anchorView.width * 3 * scale).toInt().coerceAtLeast(1)
        val popupHeight = (anchorView.height * 3 * scale).toInt().coerceAtLeast(1)
        val window = popupWindow ?: PopupWindow(view, popupWidth, popupHeight, false).apply {
            isTouchable = false
            isFocusable = false
            setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
            isClippingEnabled = false
            disableAnimations()
        }.also { popupWindow = it }
        if (window.width != popupWidth) window.width = popupWidth
        if (window.height != popupHeight) window.height = popupHeight

        val windowAnchor = popupWindowAnchorProvider?.invoke() ?: anchorView
        if (!isAnchorReady(anchorView, windowAnchor)) return
        val location = getLocationRelativeToWindowAnchor(anchorView, windowAnchor)
        val offsetX = location[0] + anchorView.width / 2 - popupWidth / 2
        val offsetY = location[1] + anchorView.height / 2 - popupHeight / 2
        runCatching {
            if (window.isShowing) {
                window.update(offsetX, offsetY, popupWidth, popupHeight)
            } else {
                window.showAtLocation(windowAnchor, Gravity.NO_GRAVITY, offsetX, offsetY)
            }
        }
    }

    private fun setupSecondStageUI(firstDirection: TfbiFlickDirection) {
        val tapCharacter = characterFor(firstDirection, TfbiFlickDirection.TAP)
        val enabledDirections = getEnabledSecondFlickDirections(firstDirection)
        val petalChars = enabledDirections.associateWith {
            characterFor(firstDirection, it)
        }
        popupView?.setCharacters(tapCharacter, petalChars)
    }

    private fun updateGuideSecondStage() {
        val first = firstFlickDirection
        if (!isLongPressModeActive && aboveKeyPopup?.isEnabled == true) {
            attachedView?.let { showAboveKeyPopup(it, first, currentSecondFlickDirection) }
            return
        }
        if (popupPresentationMode != TfbiPopupPresentationMode.GUIDE_ABOVE_KEY) return
        val currentText = characterFor(first, currentSecondFlickDirection)
            .ifEmpty { characterFor(first, TfbiFlickDirection.TAP) }
        val options = getEnabledSecondFlickDirections(first).associateWith { direction ->
            characterFor(first, direction)
        }.mapValues { (_, output) -> guideOptionLabel(currentText, output) }
        guidePopupHost.update(
            state = TfbiGuidePopupState(
                currentText = currentText,
                currentSlot = first,
                optionLabels = options,
                selectedOption = currentSecondFlickDirection
            ),
            direction = currentSecondFlickDirection
        )
    }

    private fun showAboveKeyPopup(
        view: View,
        first: TfbiFlickDirection,
        second: TfbiFlickDirection,
    ) {
        aboveKeyPopup?.show(view, inputTextTransform(characterFor(first, second)), popupStyle)
    }

    private fun guideOptionLabel(currentText: String, output: String): String {
        if (output.isEmpty()) return ""
        return output.removePrefix(currentText).ifEmpty { output }
    }

    private fun updateGuideFingerPosition(view: View, event: MotionEvent) {
        currentFingerPosition = resolveTfbiGuideFingerPosition(
            anchor = view,
            event = event,
            startPositionMode = activeTfbiFlickStartPositionMode,
            downX = initialTouchX,
            downY = initialTouchY
        )
        if (popupPresentationMode == TfbiPopupPresentationMode.GUIDE_ABOVE_KEY) {
            guidePopupHost.updateFingerPosition(currentFingerPosition)
        }
    }

    private fun characterFor(first: TfbiFlickDirection, second: TfbiFlickDirection): String {
        val normal = characterMapProvider?.invoke(first, second).orEmpty()
        val longPress = longPressCharacterMapProvider?.invoke(first, second).orEmpty()
        return if (isLongPressModeActive && longPress.isNotEmpty()) longPress else normal
    }

    private fun resetState(preserveLongPressMode: Boolean = false) {
        clearLongPressCallback(attachedView)
        aboveKeyPopup?.dismiss(attachedView)
        popupWindow?.dismiss()
        guidePopupHost.dismiss()
        flickState = FlickState.NEUTRAL
        firstFlickDirection = TfbiFlickDirection.TAP
        currentSecondFlickDirection = TfbiFlickDirection.TAP
        if (!preserveLongPressMode) isLongPressModeActive = false
        currentFingerPosition = null
    }

    private fun clearLongPressCallback(view: View?) {
        view?.removeCallbacks(longPressRunnable)
    }

    private fun getEnabledFirstFlickDirections(): Set<TfbiFlickDirection> {
        val provider = characterMapProvider ?: return emptySet()
        return TfbiFlickDirection.entries.filter {
            it != TfbiFlickDirection.TAP && (
                    provider(it, TfbiFlickDirection.TAP).isNotEmpty() ||
                            (isLongPressModeActive && hasLongPressOutputForFirstDirection(it))
                    )
        }.toSet()
    }

    private fun getEnabledSecondFlickDirections(baseDirection: TfbiFlickDirection): Set<TfbiFlickDirection> {
        val provider = characterMapProvider ?: return emptySet()
        return TfbiFlickDirection.entries.filter {
            it != TfbiFlickDirection.TAP && (
                    provider(baseDirection, it).isNotEmpty() ||
                            (isLongPressModeActive && longPressCharacterMapProvider?.invoke(baseDirection, it).orEmpty().isNotEmpty())
                    )
        }.toSet()
    }

    private fun hasLongPressOutputForFirstDirection(firstDirection: TfbiFlickDirection): Boolean {
        val provider = longPressCharacterMapProvider ?: return false
        return TfbiFlickDirection.entries.any { secondDirection ->
            provider(firstDirection, secondDirection).isNotEmpty()
        }
    }

    private fun calculateDirection(
        dx: Float,
        dy: Float,
        threshold: Float,
        enabledDirections: Set<TfbiFlickDirection>
    ): TfbiFlickDirection {
        val config = currentGestureConfig()
        if (
            !FlickGestureMath.isThresholdCrossed(
                deltaX = dx,
                deltaY = dy,
                thresholdPx = threshold,
                thresholdShape = config.flickThresholdShape
            )
        ) {
            return TfbiFlickDirection.TAP
        }
        if (enabledDirections.isEmpty()) {
            return TfbiFlickDirection.TAP
        }

        if (popupPresentationMode == TfbiPopupPresentationMode.GUIDE_ABOVE_KEY) {
            currentFingerPosition?.let { position ->
                return resolveTfbiGuideGridDirection(position, enabledDirections)
            }
        }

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

        val closestDirectionData = enabledDirections.map { direction ->
            val targetAngle =
                if (direction == TfbiFlickDirection.LEFT && angle < 0) -180.0 else centerAngles[direction]!!

            var diff = abs(angle - targetAngle)
            if (diff > 180) {
                diff = 360 - diff
            }
            Pair(direction, diff)
        }.minByOrNull { it.second }

        if (closestDirectionData == null || closestDirectionData.second > MAX_ANGLE_DIFFERENCE) {
            return TfbiFlickDirection.TAP
        }

        return closestDirectionData.first
    }

    private fun isAnchorReady(keyAnchor: View, windowAnchor: View?): Boolean {
        if (!keyAnchor.isAttachedToWindow) return false
        if (windowAnchor == null) return false
        if (!windowAnchor.isAttachedToWindow) return false
        return windowAnchor.windowToken != null
    }
}
