package com.kazumaproject.adaptive_keyboard.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.kazumaproject.adaptive_keyboard.adaptation.CorrectionSupervisedUpdater
import com.kazumaproject.adaptive_keyboard.adaptation.GripAutoDetector
import com.kazumaproject.adaptive_keyboard.adaptation.PendingAdaptiveStroke
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.core.domain.flick.DelegatingRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettingsSource
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import kotlin.math.atan2

/**
 * Shared base Canvas View for adaptive 12-key and QWERTY keyboards.
 *
 * Manages:
 * - Cached Voronoi rendering and morph/inflate animations
 * - Skin / custom color / custom font integration
 * - Optional posture auto-detection sensor
 * - Strict resource cleanup on hide/detach to prevent Bitmap, Animator, or Sensor leaks
 */
abstract class BaseAdaptiveKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    protected val layoutKind: AdaptiveLayoutKind,
) : View(context, attrs), KeyboardFontAware {

    protected val renderer = AdaptiveKeyboardRenderer(context)
    protected val gestureSettings = DelegatingRuntimeGestureSettingsSource(MutableRuntimeGestureSettingsSource())

    fun bindRuntimeGestureSettings(source: RuntimeGestureSettingsSource?) {
        gestureSettings.bind(source)
    }

    var keyAppearance = AdaptiveKeyAppearance()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var showKeyPreview = true
    val fitFlickGuide: Boolean get() = settings.showFlickGuide
    protected val showFlickGuide: Boolean get() = fitFlickGuide || keyAppearance.showFlickGuide

    protected val supervisedUpdater = CorrectionSupervisedUpdater()
    protected val gripDetector = GripAutoDetector()
    protected val mainHandler = Handler(Looper.getMainLooper())

    protected var profile: AdaptiveProfile = AdaptivePresets.builtInProfiles(layoutKind).first()
    protected var availableProfiles: List<AdaptiveProfile> = AdaptivePresets.builtInProfiles(layoutKind)
    protected var settings: AdaptiveSettings = AdaptiveSettings.defaultFor(layoutKind)
    protected var renderTheme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)

    protected var skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT
    protected var customColorsEnabled: Boolean = false
    protected var customBgColor: Int? = null
    protected var customKeyColor: Int? = null
    protected var customSpecialColor: Int? = null
    protected var customTextColor: Int? = null
    protected var fontSnapshot: KeyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    protected var pressedKeyId: String? = null
    protected var activePopupChar: Char? = null
    protected var activePopupX: Float = 0f
    protected var activePopupY: Float = 0f

    var hasComposingText: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /**
     * Suspends all online/correction learning and clears buffered strokes (used for password,
     * incognito/private, and trial fields so sensitive input is never adapted or persisted).
     */
    var learningSuspended: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) {
                    mainHandler.removeCallbacks(pendingProfileFlushRunnable)
                    profileDirtyForPersist = false
                    supervisedUpdater.clear()
                    lastTypedCharForBoost = null
                }
            }
        }

    private var profileDirtyForPersist: Boolean = false
    private val pendingProfileFlushRunnable = Runnable { flushPendingProfileUpdate() }

    var lastTypedCharForBoost: Char? = null
    var onVibrate: (() -> Boolean)? = null
    var onProfileUpdated: ((AdaptiveProfile) -> Unit)? = null
    var onProfileSwitched: ((AdaptiveProfile) -> Unit)? = null
    protected var spatialTouchListener: ((SpatialKeyTouch) -> Unit)? = null

    private var morphFromKeys: List<AdaptiveKeySpec>? = null
    private var morphToKeys: List<AdaptiveKeySpec>? = null
    private var morphFraction: Float = 1f
    private var morphAnimator: ValueAnimator? = null
    private var inflateProgress: Float = 1f
    private var inflateAnimator: ValueAnimator? = null

    private var sensorManager: SensorManager? = null
    private var sensorRegistered: Boolean = false
    @Volatile
    protected var latestRollDeg: Float? = null

    private val rollSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.values.size < 2) return
            val gx = event.values[0]
            val gy = event.values[1]
            val roll = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble().coerceAtLeast(0.5))).toFloat()
            latestRollDeg = roll.coerceIn(-45f, 45f)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    init {
        isClickable = true
        isFocusable = true
        KeyboardFontApplicator.track(this)
    }

    fun setOnSpatialTouchListener(listener: ((SpatialKeyTouch) -> Unit)?) {
        spatialTouchListener = listener
    }

    fun applyState(
        activeProfile: AdaptiveProfile,
        allProfiles: List<AdaptiveProfile>,
        newSettings: AdaptiveSettings,
        animateMorph: Boolean = false,
    ) {
        mainHandler.removeCallbacks(pendingProfileFlushRunnable)
        profileDirtyForPersist = false
        val oldKeys = activeDisplayKeys()
        this.availableProfiles = allProfiles.ifEmpty { listOf(activeProfile) }
        this.settings = newSettings.sanitized()
        val sanitized = activeProfile.sanitized()
        val sameId = this.profile.id == sanitized.id
        this.profile = sanitized

        if (animateMorph && !sameId && oldKeys.size == sanitized.keys.size && isAttachedToWindow) {
            startMorphAnimation(oldKeys, sanitized.keys)
        } else {
            cancelMorphAnimation()
            renderer.invalidateCache()
            invalidate()
        }
        syncRollSensorRegistration()
    }

    fun playInflateAnimation() {
        inflateAnimator?.cancel()
        inflateProgress = 0f
        inflateAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                inflateProgress = anim.animatedValue as Float
                renderer.invalidateCache()
                invalidate()
            }
            start()
        }
    }

    fun applySkin(
        skinId: KeyboardSkinId,
        customColorsEnabled: Boolean = false,
        backgroundColor: Int? = null,
        keyColor: Int? = null,
        specialKeyColor: Int? = null,
        textColor: Int? = null,
    ) {
        this.skinId = skinId
        this.customColorsEnabled = customColorsEnabled
        this.customBgColor = backgroundColor
        this.customKeyColor = keyColor
        this.customSpecialColor = specialKeyColor
        this.customTextColor = textColor
        refreshTheme()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        this.fontSnapshot = snapshot
        refreshTheme()
    }

    protected fun refreshTheme() {
        renderTheme = AdaptiveSkinBridge.resolve(
            context = context,
            skinId = skinId,
            customColorsEnabled = customColorsEnabled,
            customBackgroundColor = customBgColor,
            customKeyColor = customKeyColor,
            customSpecialKeyColor = customSpecialColor,
            customTextColor = customTextColor,
            fontSnapshot = fontSnapshot,
        )
        renderer.invalidateCache()
        invalidate()
    }

    /**
     * Called by IMEService when a conversion candidate is committed so typo-corrected characters
     * supervise boundary/flick updates and buffered raw strokes are immediately discarded.
     */
    fun onReadingCommitted(rawReading: String, intendedReading: String) {
        if (learningSuspended) {
            supervisedUpdater.clear()
            return
        }
        val outcome = supervisedUpdater.onReadingCommitted(
            profile = profile,
            settings = settings,
            rawReading = rawReading,
            intendedReading = intendedReading,
        )
        if (outcome.appliedOnlineCount > 0 || outcome.appliedCorrectionCount > 0) {
            profile = outcome.updatedProfile
            renderer.invalidateCache()
            invalidate()
            profileDirtyForPersist = true
            flushPendingProfileUpdate()
        }
    }

    /**
     * Called when Backspace deletes an uncommitted character; drops the last buffered stroke.
     */
    fun onExternalBackspace() {
        if (learningSuspended) {
            supervisedUpdater.clear()
            return
        }
        val next = supervisedUpdater.onBackspace(profile, settings)
        if (next !== profile) {
            profile = next
            scheduleProfilePersist()
        }
    }

    fun clearPendingSessionStrokes() {
        flushPendingProfileUpdate()
        supervisedUpdater.clear()
        lastTypedCharForBoost = null
    }

    fun flushPendingProfileUpdate() {
        mainHandler.removeCallbacks(pendingProfileFlushRunnable)
        if (!profileDirtyForPersist) return
        profileDirtyForPersist = false
        if (!learningSuspended) {
            onProfileUpdated?.invoke(profile)
        }
    }

    private fun scheduleProfilePersist() {
        profileDirtyForPersist = true
        mainHandler.removeCallbacks(pendingProfileFlushRunnable)
        mainHandler.postDelayed(pendingProfileFlushRunnable, PROFILE_PERSIST_DEBOUNCE_MS)
    }

    protected fun recordPendingStroke(stroke: PendingAdaptiveStroke, directFlush: Boolean = false) {
        if (learningSuspended) return
        if (directFlush) {
            val next = supervisedUpdater.flushDirectStroke(profile, settings, stroke)
            if (next !== profile) {
                profile = next
                renderer.invalidateCache()
                invalidate()
                scheduleProfilePersist()
            }
        } else {
            supervisedUpdater.recordStroke(stroke)
        }

        // Optional posture auto-detection when enabled and idle between words
        if (settings.gripAutoDetectEnabled && !hasComposingText) {
            val tiltDeg = stroke.flickDirection?.takeIf { it != AdaptiveFlickDirection.TAP }?.let { dir ->
                val ref = when (dir) {
                    AdaptiveFlickDirection.LEFT -> Math.PI
                    AdaptiveFlickDirection.TOP -> -Math.PI / 2.0
                    AdaptiveFlickDirection.RIGHT -> 0.0
                    AdaptiveFlickDirection.BOTTOM -> Math.PI / 2.0
                    AdaptiveFlickDirection.TAP -> 0.0
                }
                var diff = atan2(stroke.flickNormDy.toDouble(), stroke.flickNormDx.toDouble()) - ref
                while (diff > Math.PI) diff -= Math.PI * 2.0
                while (diff < -Math.PI) diff += Math.PI * 2.0
                Math.toDegrees(diff).toFloat()
            }
            val suggested = gripDetector.recordAndDetect(
                currentGrip = profile.gripTag,
                normX = stroke.normX,
                flickTiltDeg = tiltDeg,
                rollDeg = latestRollDeg,
            )
            if (suggested != null) {
                val matched = availableProfiles.firstOrNull { it.gripTag == suggested }
                if (matched != null && matched.id != profile.id) {
                    applyState(matched, availableProfiles, settings, animateMorph = true)
                    onProfileSwitched?.invoke(matched)
                }
            }
        }
    }

    protected fun triggerHaptic() {
        if (onVibrate?.invoke() != true) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    protected open fun activeProfileKeys(): List<AdaptiveKeySpec> = profile.keys

    protected fun activeDisplayKeys(): List<AdaptiveKeySpec> {
        val baseList = activeProfileKeys()
        val from = morphFromKeys
        val to = morphToKeys
        if (from == null || to == null || morphFraction >= 0.999f) return baseList
        val fromMap = from.associateBy { it.id }
        val t = morphFraction
        return baseList.map { tk ->
            val fk = fromMap[tk.id] ?: return@map tk
            tk.copy(
                x = fk.x + (tk.x - fk.x) * t,
                y = fk.y + (tk.y - fk.y) * t,
                sizeWeight = fk.sizeWeight + (tk.sizeWeight - fk.sizeWeight) * t,
                angleDeg = fk.angleDeg + (tk.angleDeg - fk.angleDeg) * t,
            )
        }
    }

    protected abstract fun resolveKeyLabel(key: AdaptiveKeySpec): String

    protected open fun resolveKeySubLabels(key: AdaptiveKeySpec): Map<AdaptiveFlickDirection, Char>? = null

    abstract fun cancelActiveTouch(reason: KeyTouchCancelReason)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val keys = activeDisplayKeys()
        val isAnimating = morphAnimator?.isRunning == true || inflateAnimator?.isRunning == true
        renderer.drawKeyboard(
            canvas = canvas,
            widthPx = width,
            heightPx = height,
            density = resources.displayMetrics.density,
            keys = keys,
            layoutKind = layoutKind,
            settings = if (showFlickGuide == settings.showFlickGuide) settings else settings.copy(showFlickGuide = true),
            theme = renderTheme,
            appearance = keyAppearance,
            labelResolver = ::resolveKeyLabel,
            subLabelsResolver = ::resolveKeySubLabels,
            pressedKeyId = pressedKeyId,
            inflateProgress = inflateProgress,
            isInteractingFast = isAnimating,
            popupChar = if (showKeyPreview) activePopupChar else null,
            popupAnchorX = activePopupX,
            popupAnchorY = activePopupY,
        )
    }

    private fun startMorphAnimation(from: List<AdaptiveKeySpec>, to: List<AdaptiveKeySpec>) {
        morphAnimator?.cancel()
        morphFromKeys = from
        morphToKeys = to
        morphFraction = 0f
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                morphFraction = anim.animatedValue as Float
                if (morphFraction >= 1f) {
                    morphFromKeys = null
                    morphToKeys = null
                }
                renderer.invalidateCache()
                invalidate()
            }
            start()
        }
    }

    private fun cancelMorphAnimation() {
        morphAnimator?.cancel()
        morphAnimator = null
        morphFromKeys = null
        morphToKeys = null
        morphFraction = 1f
    }

    private fun syncRollSensorRegistration() {
        val shouldListen = settings.gripAutoDetectEnabled && isAttachedToWindow && visibility == VISIBLE
        if (shouldListen && !sensorRegistered) {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sm != null && accel != null) {
                sensorManager = sm
                sensorRegistered = sm.registerListener(rollSensorListener, accel, SensorManager.SENSOR_DELAY_UI)
            }
        } else if (!shouldListen && sensorRegistered) {
            unregisterRollSensor()
        }
    }

    private fun unregisterRollSensor() {
        if (sensorRegistered) {
            runCatching { sensorManager?.unregisterListener(rollSensorListener) }
            sensorRegistered = false
        }
        sensorManager = null
        latestRollDeg = null
    }

    fun isSensorRegisteredForTesting(): Boolean = sensorRegistered
    fun isBitmapAllocatedForTesting(): Boolean = renderer.isBitmapAllocatedForTesting()
    fun hasPendingStrokesForTesting(): Boolean = supervisedUpdater.pendingSize() > 0
    fun hasActiveCallbacksForTesting(): Boolean =
        onVibrate != null || onProfileUpdated != null || onProfileSwitched != null || spatialTouchListener != null

    open fun releaseResources() {
        flushPendingProfileUpdate()
        cancelActiveTouch(KeyTouchCancelReason.DetachedFromWindow)
        cancelMorphAnimation()
        inflateAnimator?.cancel()
        inflateAnimator = null
        inflateProgress = 1f
        mainHandler.removeCallbacksAndMessages(null)
        supervisedUpdater.clear()
        lastTypedCharForBoost = null
        unregisterRollSensor()
        renderer.release()
        gestureSettings.bind(null)
        onVibrate = null
        onProfileUpdated = null
        onProfileSwitched = null
        spatialTouchListener = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncRollSensorRegistration()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            flushPendingProfileUpdate()
            cancelActiveTouch(KeyTouchCancelReason.ViewHidden)
            unregisterRollSensor()
        } else {
            syncRollSensorRegistration()
        }
    }

    override fun onDetachedFromWindow() {
        releaseResources()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val PROFILE_PERSIST_DEBOUNCE_MS = 450L
    }
}
