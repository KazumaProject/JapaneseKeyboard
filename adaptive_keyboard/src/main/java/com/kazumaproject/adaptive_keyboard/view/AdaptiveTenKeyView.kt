package com.kazumaproject.adaptive_keyboard.view

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.kazumaproject.adaptive_keyboard.adaptation.NextCharWeightBooster
import com.kazumaproject.adaptive_keyboard.adaptation.PendingAdaptiveStroke
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitResult
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.flick.FlickTextPreviewEmitter
import com.kazumaproject.core.domain.flick.FlickTextPreviewListener
import com.kazumaproject.core.domain.flick.FlickTextSelection
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.listener.LongPressListener
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.toTwoStateNumberReturnTargetOrNull
import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown
import com.kazumaproject.core.ui.geometry.KeyboardGeometryMath

/**
 * Adaptive 12-key Japanese flick keyboard View.
 * Implements the same listener contract as `TenKey` so all IME conversion, live conversion,
 * spatial typo correction, cursor control, and candidate bar logic work seamlessly.
 */
@SuppressLint("ClickableViewAccessibility")
class AdaptiveTenKeyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : BaseAdaptiveKeyboardView(context, attrs, AdaptiveLayoutKind.TENKEY) {

    private var modeAppearances: Map<InputMode, AdaptiveKeyAppearance> = emptyMap()

    fun setModeAppearances(appearances: Map<InputMode, AdaptiveKeyAppearance>) {
        modeAppearances = appearances
        keyAppearance = appearances.getValue(inputMode).copy(numberReturnTarget = keyAppearance.numberReturnTarget)
    }

    var inputMode: InputMode
        get() = keyAppearance.inputMode
        set(value) {
            if (value == inputMode) return
            keyAppearance = (modeAppearances[value] ?: keyAppearance).copy(
                inputMode = value,
                numberReturnTarget = inputMode.toTwoStateNumberReturnTargetOrNull()
                    ?: keyAppearance.numberReturnTarget,
            )
        }

    override fun activeProfileKeys(): List<AdaptiveKeySpec> =
        AdaptivePresets.tenkeyLayout(profile.keys, keyAppearance.useThreeStateKeyboard)

    var onQwertyNumberRequested: (() -> Unit)? = null
    var englishShiftLabel: String? = null
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    var showImeSwitchIcon: Boolean
        get() = keyAppearance.showImeSwitchIcon
        set(value) { keyAppearance = keyAppearance.copy(showImeSwitchIcon = value) }

    var currentInputModeListener: ((InputMode) -> Unit)? = null
    private var flickListener: FlickListener? = null
    private var longPressListener: LongPressListener? = null
    private var keyTouchCancelListener: KeyTouchCancelListener? = null
    private val previewEmitter = FlickTextPreviewEmitter()

    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(10f)
    private var activeGesture = RuntimeGestureSettings()
    private var specialThresholdPx = 0f

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var activeHit: AdaptiveHitResult? = null
    private var currentDirection: AdaptiveFlickDirection = AdaptiveFlickDirection.TAP
    private var longPressTriggered: Boolean = false

    private val longPressRunnable = Runnable {
        val hit = activeHit ?: return@Runnable
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@Runnable
        longPressTriggered = true
        val coreKey = AdaptivePresets.tenkeyCoreKeyForId(hit.key.id)
        if (coreKey != Key.NotSelected) {
            longPressListener?.onLongPress(coreKey)
        }
    }

    fun setOnFlickListener(listener: FlickListener?) {
        flickListener = listener
    }

    fun setOnLongPressListener(listener: LongPressListener?) {
        longPressListener = listener
    }

    fun setOnKeyTouchCancelListener(listener: KeyTouchCancelListener?) {
        keyTouchCancelListener = listener
    }

    fun setOnFlickTextPreviewListener(listener: FlickTextPreviewListener?) {
        previewEmitter.listener = listener
    }

    fun resolveKeyLabelForTesting(keyId: String): String? =
        activeProfileKeys().firstOrNull { it.id == keyId }?.let(::resolveKeyLabel)

    override fun resolveKeyLabel(key: AdaptiveKeySpec): String {
        if (key.id == AdaptivePresets.KEY_ID_SPACE) {
            return when {
                hasComposingText && inputMode == InputMode.ModeJapanese -> "変換"
                inputMode == InputMode.ModeEnglish -> "space"
                else -> "空白"
            }
        }
        if (key.id == AdaptivePresets.KEY_ID_ENTER) {
            return if (hasComposingText) "確定" else "↵"
        }
        if (key.id == AdaptivePresets.KEY_ID_DAKUTEN) {
            return when (inputMode) {
                InputMode.ModeNumber -> if (showFlickGuide) "(" else "()[]"
                InputMode.ModeEnglish -> englishShiftLabel ?: if (!hasComposingText && showImeSwitchIcon) "🌐" else "a/A"
                InputMode.ModeJapanese -> if (!hasComposingText && showImeSwitchIcon) "🌐" else "小ﾞﾟ"
            }
        }
        val entry = AdaptivePresets.tenkeyFlickMap(inputMode)[key.id] ?: return key.label
        if (showFlickGuide || inputMode == InputMode.ModeNumber) return displayChar(entry.tap).toString()
        if (inputMode == InputMode.ModeJapanese) return key.label
        return listOfNotNull(entry.tap, entry.left, entry.top, entry.right, entry.bottom)
            .joinToString("").let { if (englishShiftLabel == "⇧") it else it.uppercase() }
    }

    private fun displayChar(char: Char): Char =
        if (inputMode == InputMode.ModeEnglish && (englishShiftLabel == "⬆" || englishShiftLabel == "⇪")) char.uppercaseChar()
        else char

    override fun resolveKeySubLabels(key: AdaptiveKeySpec): Map<AdaptiveFlickDirection, Char>? {
        val entry = AdaptivePresets.tenkeyFlickMap(inputMode)[key.id] ?: return null
        val out = LinkedHashMap<AdaptiveFlickDirection, Char>(4)
        entry.left?.let { out[AdaptiveFlickDirection.LEFT] = displayChar(it) }
        entry.top?.let { out[AdaptiveFlickDirection.TOP] = displayChar(it) }
        entry.right?.let { out[AdaptiveFlickDirection.RIGHT] = displayChar(it) }
        entry.bottom?.let { out[AdaptiveFlickDirection.BOTTOM] = displayChar(it) }
        return out
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0 || height <= 0) return false
        enableUnbufferedDispatchForDown(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        cancelActiveTouch(KeyTouchCancelReason.PointerInterrupted)
                    }
                } else if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    // Finish the first flick at its own current coordinates before tracking
                    // the new finger. Keep mode switches and long-press actions exclusive.
                    val key = activeHit?.key ?: return true
                    if (key.id !in AdaptivePresets.tenkeyFlickMap(inputMode)) return true
                    val previousIndex = event.findPointerIndex(activePointerId)
                    if (previousIndex < 0) return true
                    commitActiveGesture(event.getX(previousIndex), event.getY(previousIndex))
                }
                val index = event.actionIndex
                val ptrId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                val boost = NextCharWeightBooster.computeBoostPx(
                    layoutKind = AdaptiveLayoutKind.TENKEY,
                    enabled = settings.nextCharBoostEnabled,
                    romajiMode = false,
                    lastTypedChar = lastTypedCharForBoost,
                    hasComposingText = hasComposingText,
                    keyboardWidthPx = width,
                )
                val hit = AdaptiveHitTest.resolve(
                    px = x,
                    py = y,
                    keys = activeProfileKeys(),
                    widthPx = width,
                    heightPx = height,
                    layoutKind = AdaptiveLayoutKind.TENKEY,
                    functionKeyGuardEnabled = settings.functionKeyGuardEnabled,
                    dynamicBoostPx = boost,
                ) ?: return false

                activePointerId = ptrId
                downX = x
                downY = y
                activeHit = hit
                currentDirection = AdaptiveFlickDirection.TAP
                longPressTriggered = false
                pressedKeyId = hit.key.id

                triggerHaptic()
                val coreKey = AdaptivePresets.tenkeyCoreKeyForId(hit.key.id)
                if (coreKey != Key.NotSelected) {
                    flickListener?.onFlick(GestureType.Down, coreKey, null)
                }

                updatePreviewFor(hit.key, AdaptiveFlickDirection.TAP, started = true)
                val isFlickableChar = AdaptivePresets.tenkeyFlickMap(inputMode)[hit.key.id] != null
                if (!isFlickableChar) {
                    activeGesture = gestureSettings.snapshot()
                    specialThresholdPx = FlickGestureMath.tenKeyThresholdPx(
                        activeGesture.flickSensitivity, ViewConfiguration.get(context).scaledTouchSlop,
                    )
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, activeGesture.longPressTimeoutMillis)
                }
                renderer.invalidateCache()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activePointerId)
                if (ptrIdx < 0) return false
                val hit = activeHit ?: return false
                val dx = event.getX(ptrIdx) - downX
                val dy = event.getY(ptrIdx) - downY

                val mapEntry = AdaptivePresets.tenkeyFlickMap(inputMode)[hit.key.id]
                if (mapEntry != null) {
                    val cls = SkewedFlickClassifier.classify(
                        key = hit.key,
                        deltaX = dx,
                        deltaY = dy,
                        keyboardWidthPx = width.toFloat(),
                        availableDirections = mapEntry.availableDirections(),
                        skewEnabled = settings.skewFlickEnabled,
                        minTouchSlopPx = touchSlopPx,
                    )
                    if (cls.direction != currentDirection) {
                        currentDirection = cls.direction
                        updatePreviewFor(hit.key, currentDirection, started = false)
                        invalidate()
                    }
                } else if (specialGesture(hit.key, dx, dy) != GestureType.Tap) {
                    mainHandler.removeCallbacks(longPressRunnable)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val actionIndex = event.actionIndex
                if (event.getPointerId(actionIndex) != activePointerId) return true
                val x = event.getX(actionIndex)
                val y = event.getY(actionIndex)
                commitActiveGesture(x, y)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveTouch(KeyTouchCancelReason.ActionCancel)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun specialGesture(key: AdaptiveKeySpec, dx: Float, dy: Float): GestureType {
        val angle = if (settings.skewFlickEnabled) key.angleDeg else 0f
        val (localX, localY) = KeyboardGeometryMath.localDelta(dx, dy, angle)
        return when (FlickGestureMath.cardinalDirection(
            localX, localY, specialThresholdPx, activeGesture.flickThresholdShape,
        )) {
            FlickDirection.Tap -> GestureType.Tap
            FlickDirection.Left -> GestureType.FlickLeft
            FlickDirection.Top -> GestureType.FlickTop
            FlickDirection.Right -> GestureType.FlickRight
            FlickDirection.Bottom -> GestureType.FlickBottom
        }
    }

    private fun commitActiveGesture(upX: Float, upY: Float) {
        val hit = activeHit
        mainHandler.removeCallbacks(longPressRunnable)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeHit = null
        pressedKeyId = null
        activePopupChar = null
        val wasLongPressed = longPressTriggered
        longPressTriggered = false

        if (hit == null) {
            previewEmitter.cancel()
            renderer.invalidateCache()
            invalidate()
            return
        }

        val key = hit.key
        val coreKey = AdaptivePresets.tenkeyCoreKeyForId(key.id)

        if (wasLongPressed) {
            previewEmitter.cancel()
            if (coreKey != Key.NotSelected) {
                keyTouchCancelListener?.onKeyTouchCanceled(coreKey, KeyTouchCancelReason.ActionCancel)
            }
            renderer.invalidateCache()
            invalidate()
            return
        }

        val dx = upX - downX
        val dy = upY - downY
        val mapEntry = AdaptivePresets.tenkeyFlickMap(inputMode)[key.id]

        if (mapEntry != null) {
            val cls = SkewedFlickClassifier.classify(
                key = key,
                deltaX = dx,
                deltaY = dy,
                keyboardWidthPx = width.toFloat(),
                availableDirections = mapEntry.availableDirections(),
                skewEnabled = settings.skewFlickEnabled,
                minTouchSlopPx = touchSlopPx,
            )
            val resolvedChar = mapEntry.charFor(cls.direction) ?: mapEntry.tap
            val gestureType = toGestureType(cls.direction)

            // Emit adapted spatial prior for typo correction
            val runnerUpChar = hit.runnerUpKey?.let { AdaptivePresets.tenkeyFlickMap(inputMode)[it.id]?.charFor(cls.direction) }
            val spatial = SkewedFlickClassifier.buildSpatialTouch(
                key = key,
                chars = mapEntry,
                deltaX = dx,
                deltaY = dy,
                classification = cls,
                committedChar = resolvedChar,
                hitResult = hit,
                keyboardWidthPx = width.toFloat(),
                skewEnabled = settings.skewFlickEnabled,
                runnerUpChar = runnerUpChar,
            )
            spatialTouchListener?.invoke(spatial)

            // Record stroke in RAM-only supervised buffer
            val normX = (downX / width.toFloat()).coerceIn(0f, 1f)
            val normY = (downY / height.toFloat()).coerceIn(0f, 1f)
            val stroke = PendingAdaptiveStroke(
                keyId = key.id,
                committedChar = resolvedChar,
                normX = normX,
                normY = normY,
                flickDirection = cls.direction,
                flickNormDx = dx / width.toFloat(),
                flickNormDy = dy / width.toFloat(),
                guardPrevented = hit.guardPrevented,
            )
            recordPendingStroke(stroke, directFlush = (inputMode != InputMode.ModeJapanese))
            lastTypedCharForBoost = resolvedChar

            previewEmitter.commit(
                FlickTextSelection(resolvedChar.toString(), cls.direction != AdaptiveFlickDirection.TAP),
            ) {
                flickListener?.onFlick(gestureType, coreKey, resolvedChar)
            }
        } else {
            previewEmitter.cancel()
            val gesture = specialGesture(key, dx, dy)
            if (coreKey == Key.SideKeyDelete && gesture == GestureType.Tap) onExternalBackspace()
            if (coreKey != Key.NotSelected) flickListener?.onFlick(gesture, coreKey, null)
            when (coreKey) {
                Key.SideKeyInputMode -> {
                    inputMode = inputMode.nextTenKeyMode(
                        keyAppearance.useThreeStateKeyboard, keyAppearance.numberReturnTarget,
                    )
                    currentInputModeListener?.invoke(inputMode)
                }
                Key.SideKeyNumberMode -> {
                    val requestQwerty = onQwertyNumberRequested
                    if (requestQwerty != null) {
                        requestQwerty()
                    } else if (inputMode != InputMode.ModeNumber) {
                        inputMode = InputMode.ModeNumber
                        currentInputModeListener?.invoke(inputMode)
                    }
                }
                else -> Unit
            }
        }

        renderer.invalidateCache()
        invalidate()
    }

    override fun releaseResources() {
        flickListener = null
        longPressListener = null
        keyTouchCancelListener = null
        currentInputModeListener = null
        onQwertyNumberRequested = null
        previewEmitter.listener = null
        super.releaseResources()
    }

    override fun cancelActiveTouch(reason: KeyTouchCancelReason) {
        mainHandler.removeCallbacks(longPressRunnable)
        val prevHit = activeHit
        val wasActive = activePointerId != MotionEvent.INVALID_POINTER_ID
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeHit = null
        pressedKeyId = null
        activePopupChar = null
        currentDirection = AdaptiveFlickDirection.TAP
        longPressTriggered = false
        previewEmitter.cancel()
        if (wasActive && prevHit != null) {
            val coreKey = AdaptivePresets.tenkeyCoreKeyForId(prevHit.key.id)
            if (coreKey != Key.NotSelected) {
                keyTouchCancelListener?.onKeyTouchCanceled(coreKey, reason)
            }
            renderer.invalidateCache()
            invalidate()
        }
    }

    private fun updatePreviewFor(key: AdaptiveKeySpec, dir: AdaptiveFlickDirection, started: Boolean) {
        val entry = AdaptivePresets.tenkeyFlickMap(inputMode)[key.id] ?: run {
            activePopupChar = null
            return
        }
        val ch = displayChar(entry.charFor(dir) ?: entry.tap)
        activePopupChar = ch
        val cx = key.x * width
        val cy = key.y * height
        val vec = if (dir != AdaptiveFlickDirection.TAP) {
            val vecs = if (settings.skewFlickEnabled && key.flickVectors != null) key.flickVectors
            else com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors.defaultForAngle(0f)
            vecs.forDirection(dir)
        } else null
        activePopupX = cx + (vec?.dx ?: 0f) * width * 0.72f
        activePopupY = if (vec != null) cy + vec.dy * width * 0.72f else cy - 38f * resources.displayMetrics.density

        val selection = FlickTextSelection(ch.toString(), dir != AdaptiveFlickDirection.TAP)
        if (started) previewEmitter.begin(selection) else previewEmitter.update(selection)
    }

    private fun toGestureType(dir: AdaptiveFlickDirection): GestureType = when (dir) {
        AdaptiveFlickDirection.TAP -> GestureType.Tap
        AdaptiveFlickDirection.LEFT -> GestureType.FlickLeft
        AdaptiveFlickDirection.TOP -> GestureType.FlickTop
        AdaptiveFlickDirection.RIGHT -> GestureType.FlickRight
        AdaptiveFlickDirection.BOTTOM -> GestureType.FlickBottom
    }
}
