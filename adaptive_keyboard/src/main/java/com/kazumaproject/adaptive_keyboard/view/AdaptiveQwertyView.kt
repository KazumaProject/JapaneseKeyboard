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
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.core.R
import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.listener.QwertyKeyTouchCancelListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown
import com.kazumaproject.core.ui.geometry.KeyboardGeometryMath

/**
 * Adaptive QWERTY (35-key) Romaji & English keyboard View.
 * Implements the same listener contract as `QWERTYKeyboardView` so Romaji conversion, English
 * direct input, Shift/CapsLock, spatial typo correction, and candidate logic stay 100% consistent.
 */
@SuppressLint("ClickableViewAccessibility")
class AdaptiveQwertyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : BaseAdaptiveKeyboardView(context, attrs, AdaptiveLayoutKind.QWERTY) {

    var romajiMode: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                keyAppearance = keyAppearance.copy(
                    inputMode = if (value) InputMode.ModeJapanese else InputMode.ModeEnglish,
                )
                renderer.invalidateCache()
                invalidate()
            }
        }

    var useJapaneseLabelsInEnglish = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var editorEnterLabel: String? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var shiftOn: Boolean = false
        private set
    var capsLockOn: Boolean = false
        private set

    private var qwertyKeyListener: QWERTYKeyListener? = null
    private var touchCancelListener: QwertyKeyTouchCancelListener? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var activeGesture = RuntimeGestureSettings()
    private var flickThresholdPx = 0f
    private var enableDeleteLeftFlick = false
    private var enableDeleteUpFlick = false
    private var enableDeleteDownFlick = false
    private var spaceUpFlickEnabled = false
    private var englishSpaceUpFlickEnabled = false
    private var onDeleteLeftFlickListener: (() -> Unit)? = null
    private var onDeleteUpFlickListener: (() -> Unit)? = null
    private var onDeleteDownFlickListener: (() -> Unit)? = null
    private var onSpaceUpFlickListener: (() -> Unit)? = null

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var activeHit: AdaptiveHitResult? = null
    private var longPressTriggered: Boolean = false
    private var lastShiftTapMs: Long = 0L

    private val longPressRunnable = Runnable {
        val hit = activeHit ?: return@Runnable
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@Runnable
        longPressTriggered = true
        val coreKey = AdaptivePresets.qwertyCoreKeyForId(hit.key.id)
        if (coreKey != QWERTYKey.QWERTYKeyNotSelect) {
            qwertyKeyListener?.onLongPressQWERTYKey(coreKey)
        }
    }

    fun setOnQWERTYKeyListener(listener: QWERTYKeyListener?) {
        qwertyKeyListener = listener
    }

    fun setOnQwertyKeyTouchCancelListener(listener: QwertyKeyTouchCancelListener?) {
        touchCancelListener = listener
    }

    fun setDeleteLeftFlickEnabled(enabled: Boolean) { enableDeleteLeftFlick = enabled }
    fun setDeleteUpFlickEnabled(enabled: Boolean) { enableDeleteUpFlick = enabled }
    fun setDeleteDownFlickEnabled(enabled: Boolean) { enableDeleteDownFlick = enabled }
    fun setSpaceUpFlickEnabled(enabled: Boolean) { spaceUpFlickEnabled = enabled }
    fun setEnglishSpaceUpFlickEnabled(enabled: Boolean) { englishSpaceUpFlickEnabled = enabled }

    fun setOnDeleteLeftFlickListener(listener: () -> Unit) { onDeleteLeftFlickListener = listener }
    fun setOnDeleteUpFlickListener(listener: () -> Unit) { onDeleteUpFlickListener = listener }
    fun setOnDeleteDownFlickListener(listener: () -> Unit) { onDeleteDownFlickListener = listener }
    fun setOnSpaceUpFlickListener(listener: () -> Unit) { onSpaceUpFlickListener = listener }

    fun resetShiftState(notifyListener: Boolean = false) {
        val changed = shiftOn || capsLockOn
        shiftOn = false
        capsLockOn = false
        if (changed) {
            if (notifyListener) qwertyKeyListener?.onQWERTYShiftStateChanged(false, false)
            invalidate()
        }
    }

    fun resolveKeyLabelForTesting(keyId: String): String? =
        activeProfileKeys().firstOrNull { it.id == keyId }?.let(::resolveKeyLabel)

    override fun resolveKeyLabel(key: AdaptiveKeySpec): String = when (key.id) {
        AdaptivePresets.KEY_ID_MODE -> "あa"
        AdaptivePresets.KEY_ID_SYM -> resources.getString(R.string.string_123)
        AdaptivePresets.KEY_ID_SPACE -> when {
            hasComposingText && romajiMode -> "変換"
            romajiMode || useJapaneseLabelsInEnglish -> "空白"
            else -> "space"
        }
        AdaptivePresets.KEY_ID_ENTER -> when {
            hasComposingText -> if (romajiMode || useJapaneseLabelsInEnglish) "確定" else "done"
            else -> editorEnterLabel ?: resources.getString(
                if (romajiMode || useJapaneseLabelsInEnglish) R.string.return_japanese else R.string.return_english
            )
        }
        AdaptivePresets.KEY_ID_SHIFT -> when {
            capsLockOn -> "⇪"
            shiftOn -> "⬆"
            else -> "⇧"
        }
        AdaptivePresets.KEY_ID_TOUTEN -> if (romajiMode) "、" else ","
        AdaptivePresets.KEY_ID_KUTEN -> if (romajiMode) "。" else "."
        AdaptivePresets.KEY_ID_PUNC -> if (romajiMode) "、。" else ".,?"
        else -> if (key.role == AdaptiveKeyRole.CHAR && key.id.length == 1 && (shiftOn || capsLockOn)) {
            key.label.uppercase()
        } else {
            key.label
        }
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
                    // Roll over printable keys and Shift in press order. A held layout switch
                    // or other function key retains control until its own finger lifts.
                    val key = activeHit?.key ?: return true
                    if (key.role != AdaptiveKeyRole.CHAR && key.id != AdaptivePresets.KEY_ID_SHIFT) return true
                    commitActiveKey()
                }
                val index = event.actionIndex
                val ptrId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                val boost = NextCharWeightBooster.computeBoostPx(
                    layoutKind = AdaptiveLayoutKind.QWERTY,
                    enabled = settings.nextCharBoostEnabled,
                    romajiMode = romajiMode,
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
                    layoutKind = AdaptiveLayoutKind.QWERTY,
                    functionKeyGuardEnabled = settings.functionKeyGuardEnabled,
                    dynamicBoostPx = boost,
                ) ?: return false

                activePointerId = ptrId
                downX = x
                downY = y
                activeHit = hit
                longPressTriggered = false
                pressedKeyId = hit.key.id

                triggerHaptic()
                val coreKey = AdaptivePresets.qwertyCoreKeyForId(hit.key.id)
                if (coreKey != QWERTYKey.QWERTYKeyNotSelect) {
                    qwertyKeyListener?.onPressedQWERTYKey(coreKey)
                }

                if (hit.key.role == AdaptiveKeyRole.CHAR) {
                    activePopupChar = resolveKeyLabel(hit.key).firstOrNull()
                    activePopupX = hit.key.x * width
                    activePopupY = hit.key.y * height - 38f * resources.displayMetrics.density
                } else {
                    activePopupChar = null
                    mainHandler.removeCallbacks(longPressRunnable)
                    activeGesture = gestureSettings.snapshot()
                    flickThresholdPx = FlickGestureMath.qwertyThresholdPx(activeGesture.flickSensitivity, touchSlop)
                    mainHandler.postDelayed(longPressRunnable, activeGesture.longPressTimeoutMillis)
                }
                renderer.invalidateCache()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                val flick = specialFlick(event.getX(index), event.getY(index)) ?: return true
                // As in QWERTYKeyboardView, independent gestures settle on release.
                if (activeGesture.independentMultiTouchEnabled) {
                    mainHandler.removeCallbacks(longPressRunnable)
                } else {
                    commitActiveKey(flick)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val actionIndex = event.actionIndex
                if (event.getPointerId(actionIndex) != activePointerId) return true
                commitActiveKey(specialFlick(event.getX(actionIndex), event.getY(actionIndex)))
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveTouch(KeyTouchCancelReason.ActionCancel)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun specialFlick(x: Float, y: Float): (() -> Unit)? {
        val key = activeHit?.key ?: return null
        if (longPressTriggered ||
            (key.id != AdaptivePresets.KEY_ID_DELETE && key.id != AdaptivePresets.KEY_ID_SPACE)
        ) return null

        val (dx, dy) = KeyboardGeometryMath.localDelta(x - downX, y - downY, key.angleDeg)
        val direction = FlickGestureMath.cardinalDirection(
            dx, dy, flickThresholdPx, activeGesture.flickThresholdShape,
        )
        if (key.id == AdaptivePresets.KEY_ID_SPACE) {
            if (direction != FlickDirection.Top) return null
            if (!romajiMode) return onSpaceUpFlickListener.takeIf { englishSpaceUpFlickEnabled }
            // Standard QWERTY consumes a Romaji up flick as a tap when width reversal is off.
            if (spaceUpFlickEnabled) return onSpaceUpFlickListener
            return { qwertyKeyListener?.onReleasedQWERTYKey(QWERTYKey.QWERTYKeySpace, null, null) }
        }
        return when (direction) {
            FlickDirection.Left -> onDeleteLeftFlickListener.takeIf { enableDeleteLeftFlick }
            FlickDirection.Top -> onDeleteUpFlickListener.takeIf { enableDeleteUpFlick }
            FlickDirection.Bottom -> onDeleteDownFlickListener.takeIf { enableDeleteDownFlick }
            else -> null
        }
    }

    private fun commitActiveKey(flick: (() -> Unit)? = null) {
        val hit = activeHit
        mainHandler.removeCallbacks(longPressRunnable)
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeHit = null
        pressedKeyId = null
        activePopupChar = null
        val wasLongPressed = longPressTriggered
        longPressTriggered = false

        if (flick != null) {
            lastTypedCharForBoost = null
            flick()
        }
        if (hit == null || flick != null) {
            renderer.invalidateCache()
            invalidate()
            return
        }

        val key = hit.key
        if (key.id == AdaptivePresets.KEY_ID_SHIFT) {
            val now = System.currentTimeMillis()
            if (capsLockOn) {
                capsLockOn = false
                shiftOn = false
            } else if (shiftOn && (now - lastShiftTapMs) < 380L) {
                capsLockOn = true
                shiftOn = true
            } else {
                shiftOn = !shiftOn
            }
            lastShiftTapMs = now
            qwertyKeyListener?.onReleasedQWERTYKey(QWERTYKey.QWERTYKeyShift, null, null)
            qwertyKeyListener?.onQWERTYShiftStateChanged(capsLockOn, shiftOn)
            renderer.invalidateCache()
            invalidate()
            return
        }

        if (key.id == AdaptivePresets.KEY_ID_MODE) {
            romajiMode = !romajiMode
            lastTypedCharForBoost = null
            qwertyKeyListener?.onReleasedQWERTYKey(QWERTYKey.QWERTYKeySwitchRomajiEnglish, null, null)
            renderer.invalidateCache()
            invalidate()
            return
        }

        val coreKey = AdaptivePresets.qwertyCoreKeyForId(key.id)
        if (wasLongPressed) {
            if (coreKey != QWERTYKey.QWERTYKeyNotSelect) {
                touchCancelListener?.onQwertyKeyTouchCanceled(coreKey, KeyTouchCancelReason.ActionCancel)
            }
            renderer.invalidateCache()
            invalidate()
            return
        }

        if (key.role == AdaptiveKeyRole.CHAR) {
            val emittedChar: Char = when (key.id) {
                AdaptivePresets.KEY_ID_TOUTEN -> if (romajiMode) '、' else ','
                AdaptivePresets.KEY_ID_KUTEN -> if (romajiMode) '。' else '.'
                AdaptivePresets.KEY_ID_PUNC -> if (romajiMode) '、' else '.'
                else -> {
                    val baseCh = key.id.firstOrNull() ?: 'a'
                    if (shiftOn || capsLockOn) baseCh.uppercaseChar() else baseCh
                }
            }

            // Emit 2D spatial probability centered on adapted key centers
            val charCenters = activeProfileKeys()
                .filter { it.role == AdaptiveKeyRole.CHAR && it.id.length == 1 }
                .map { Triple(it.id.first(), it.x * width, it.y * height) }
            if (charCenters.isNotEmpty() && key.id.length == 1) {
                val spatial = SpatialTouchEstimator.estimateQwerty2D(
                    touchX = downX,
                    touchY = downY,
                    keyCenters = charCenters,
                    avgKeyWidth = width / 10f,
                    committedChar = emittedChar,
                )
                spatialTouchListener?.invoke(spatial)
            }

            val stroke = PendingAdaptiveStroke(
                keyId = key.id,
                committedChar = emittedChar.lowercaseChar(),
                normX = (downX / width.toFloat()).coerceIn(0f, 1f),
                normY = (downY / height.toFloat()).coerceIn(0f, 1f),
                flickDirection = null,
                flickNormDx = 0f,
                flickNormDy = 0f,
                guardPrevented = hit.guardPrevented,
            )
            recordPendingStroke(stroke, directFlush = !romajiMode)
            lastTypedCharForBoost = emittedChar.lowercaseChar()

            qwertyKeyListener?.onReleasedQWERTYKey(coreKey, emittedChar, null)
            if (shiftOn && !capsLockOn) {
                shiftOn = false
                qwertyKeyListener?.onQWERTYShiftStateChanged(false, false)
            }
        } else {
            if (key.id == AdaptivePresets.KEY_ID_DELETE) {
                onExternalBackspace()
                lastTypedCharForBoost = null
            } else if (key.id == AdaptivePresets.KEY_ID_SPACE || key.id == AdaptivePresets.KEY_ID_ENTER) {
                lastTypedCharForBoost = null
            }
            if (coreKey != QWERTYKey.QWERTYKeyNotSelect) {
                qwertyKeyListener?.onReleasedQWERTYKey(coreKey, null, null)
            }
        }

        renderer.invalidateCache()
        invalidate()
    }

    override fun releaseResources() {
        qwertyKeyListener = null
        touchCancelListener = null
        onDeleteLeftFlickListener = null
        onDeleteUpFlickListener = null
        onDeleteDownFlickListener = null
        onSpaceUpFlickListener = null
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
        longPressTriggered = false
        if (wasActive && prevHit != null) {
            val coreKey = AdaptivePresets.qwertyCoreKeyForId(prevHit.key.id)
            if (coreKey != QWERTYKey.QWERTYKeyNotSelect) {
                touchCancelListener?.onQwertyKeyTouchCanceled(coreKey, reason)
            }
            renderer.invalidateCache()
            invalidate()
        }
    }
}
