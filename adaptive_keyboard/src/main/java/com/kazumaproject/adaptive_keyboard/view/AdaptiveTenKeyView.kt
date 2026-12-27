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
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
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
import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown

/**
 * Adaptive 12-key (19-key) Japanese flick keyboard View.
 * Implements the same listener contract as `TenKey` so all IME conversion, live conversion,
 * spatial typo correction, cursor control, and candidate bar logic work seamlessly.
 */
@SuppressLint("ClickableViewAccessibility")
class AdaptiveTenKeyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : BaseAdaptiveKeyboardView(context, attrs, AdaptiveLayoutKind.TENKEY) {

    var inputMode: InputMode = InputMode.ModeJapanese
        set(value) {
            if (field != value) {
                field = value
                renderer.invalidateCache()
                invalidate()
            }
        }

    var showImeSwitchIcon: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                renderer.invalidateCache()
                invalidate()
            }
        }

    var currentInputModeListener: ((InputMode) -> Unit)? = null
    private var flickListener: FlickListener? = null
    private var longPressListener: LongPressListener? = null
    private var keyTouchCancelListener: KeyTouchCancelListener? = null
    private val previewEmitter = FlickTextPreviewEmitter()

    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(10f)
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(280L, 600L)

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
            return if (hasComposingText && inputMode == InputMode.ModeJapanese) "確定" else "↵"
        }
        if (key.id == AdaptivePresets.KEY_ID_DAKUTEN) {
            return when (inputMode) {
                InputMode.ModeNumber -> "()[]"
                InputMode.ModeEnglish -> if (!hasComposingText && showImeSwitchIcon) "🌐" else "a/A"
                InputMode.ModeJapanese -> if (!hasComposingText && showImeSwitchIcon) "🌐" else "小ﾞﾟ"
            }
        }
        if (key.id == AdaptivePresets.KEY_ID_MODE) {
            return when (inputMode) {
                InputMode.ModeJapanese -> "あa1"
                InputMode.ModeEnglish -> "a1あ"
                InputMode.ModeNumber -> "1あa"
            }
        }
        val map = AdaptivePresets.tenkeyFlickMap(inputMode)
        val entry = map[key.id]
        if (entry != null) {
            return when (inputMode) {
                InputMode.ModeJapanese -> key.label
                InputMode.ModeEnglish -> buildString {
                    append(entry.tap)
                    entry.left?.let(::append)
                    entry.top?.let(::append)
                }
                InputMode.ModeNumber -> entry.tap.toString()
            }
        }
        return key.label
    }

    override fun resolveKeySubLabels(key: AdaptiveKeySpec): Map<AdaptiveFlickDirection, Char>? {
        val entry = AdaptivePresets.tenkeyFlickMap(inputMode)[key.id] ?: return null
        val out = LinkedHashMap<AdaptiveFlickDirection, Char>(4)
        entry.left?.let { out[AdaptiveFlickDirection.LEFT] = it }
        entry.top?.let { out[AdaptiveFlickDirection.TOP] = it }
        entry.right?.let { out[AdaptiveFlickDirection.RIGHT] = it }
        entry.bottom?.let { out[AdaptiveFlickDirection.BOTTOM] = it }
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
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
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

        // Cycle Japanese -> English -> Number on the mode key
        if (key.id == AdaptivePresets.KEY_ID_MODE) {
            previewEmitter.cancel()
            val nextMode = when (inputMode) {
                InputMode.ModeJapanese -> InputMode.ModeEnglish
                InputMode.ModeEnglish -> InputMode.ModeNumber
                InputMode.ModeNumber -> InputMode.ModeJapanese
            }
            inputMode = nextMode
            currentInputModeListener?.invoke(nextMode)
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
            if (key.id == AdaptivePresets.KEY_ID_DELETE) {
                onExternalBackspace()
            }
            if (coreKey != Key.NotSelected) {
                flickListener?.onFlick(GestureType.Tap, coreKey, null)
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
        val ch = entry.charFor(dir) ?: entry.tap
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
