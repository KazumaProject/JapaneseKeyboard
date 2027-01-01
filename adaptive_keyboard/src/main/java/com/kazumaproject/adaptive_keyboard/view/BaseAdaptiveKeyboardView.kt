package com.kazumaproject.adaptive_keyboard.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitResult
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.core.domain.flick.DelegatingRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettingsSource
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.ui.skin.GestureKeyHit
import com.kazumaproject.core.ui.skin.GestureKeySurface
import com.kazumaproject.core.ui.skin.SkinKeyRole
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Shared base Canvas View for adaptive 12-key and QWERTY keyboards.
 *
 * Manages:
 * - Cached Voronoi rendering and morph/inflate animations
 * - Skin / custom color / custom font integration
 * - Read-only geometry from Settings, shared by drawing and hit testing
 */
abstract class BaseAdaptiveKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    val layoutKind: AdaptiveLayoutKind,
) : View(context, attrs), KeyboardFontAware, GestureKeySurface {

    protected val renderer = AdaptiveKeyboardRenderer(context)
    protected val gestureSettings = DelegatingRuntimeGestureSettingsSource(MutableRuntimeGestureSettingsSource())

    fun bindRuntimeGestureSettings(source: RuntimeGestureSettingsSource?) {
        gestureSettings.bind(source)
    }

    var keyAppearance = AdaptiveKeyAppearance()
        set(value) {
            if (field == value) return
            field = value
            displayedKeys = value.previewKeys(profile)
            invalidate()
        }

    var showKeyPreview = true
    val fitFlickGuide: Boolean get() = settings.showFlickGuide
    protected val showFlickGuide: Boolean get() = fitFlickGuide || keyAppearance.showFlickGuide

    protected val mainHandler = Handler(Looper.getMainLooper())

    private var profile = AdaptivePresets.builtInProfiles(layoutKind).first()
    private var displayedKeys = keyAppearance.previewKeys(profile)
    private var hitKeys: List<AdaptiveKeySpec>? = null
    private var hitGeometry: List<PreparedKeyGeometry> = emptyList()
    protected var settings: AdaptiveSettings = AdaptiveSettings.defaultFor(layoutKind)
    protected var renderTheme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)

    private var fontSnapshot: KeyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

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

    var useEditorEnterWhileComposing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    protected var lastTypedCharForBoost: Char? = null
        set(value) {
            field = value.takeIf { settings.nextCharBoostEnabled }
        }

    fun clearNextCharContext() {
        lastTypedCharForBoost = null
    }

    internal fun currentProfileForTesting(): AdaptiveProfile = profile

    var onVibrate: (() -> Boolean)? = null
    protected var spatialTouchListener: ((SpatialKeyTouch) -> Unit)? = null

    private var morphFromKeys: List<AdaptiveKeySpec>? = null
    private var morphToKeys: List<AdaptiveKeySpec>? = null
    private var morphFraction: Float = 1f
    private var morphAnimator: ValueAnimator? = null
    private var inflateProgress: Float = 1f
    private var inflateAnimator: ValueAnimator? = null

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
        newSettings: AdaptiveSettings,
        animateMorph: Boolean = false,
    ) {
        val oldKeys = activeDisplayKeys()
        val sanitized = activeProfile.sanitized()
        val sameId = profile.id == sanitized.id
        profile = sanitized
        displayedKeys = keyAppearance.previewKeys(sanitized)
        settings = newSettings.sanitized()

        if (animateMorph && !sameId && oldKeys.size == sanitized.keys.size && isAttachedToWindow) {
            startMorphAnimation(oldKeys, sanitized.keys)
        } else {
            cancelMorphAnimation()
            invalidate()
        }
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

    fun applyTheme(theme: AdaptiveRenderTheme) {
        val updated = theme.copy(
            typeface = fontSnapshot.typeface ?: Typeface.DEFAULT_BOLD,
            iconFont = fontSnapshot,
        )
        if (renderTheme == updated) return
        renderTheme = updated
        invalidate()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        fontSnapshot = snapshot
        applyTheme(renderTheme)
    }

    protected fun triggerHaptic() {
        if (onVibrate?.invoke() != true) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    protected fun activeProfileKeys(): List<AdaptiveKeySpec> = displayedKeys

    protected fun resolveHit(x: Float, y: Float, boost: Map<String, Float>): AdaptiveHitResult? {
        if (hitKeys !== displayedKeys) {
            // Preserve the full fitted geometry for adaptive boundary taps.
            hitGeometry = CapsuleVoronoiField.prepare(displayedKeys, width, height, layoutKind)
            hitKeys = displayedKeys
        }
        val hit = AdaptiveHitTest.resolvePrepared(
            x, y, hitGeometry, width, layoutKind, settings.functionKeyGuardEnabled, boost,
        ) ?: return null
        if (settings.visualStyle == AdaptiveVisualStyle.STEALTH) {
            // The first touch can arrive before the first draw.
            val label = renderer.stealthLayoutFor(
                displayedKeys, layoutKind, width, height, resources.displayMetrics.density, keyAppearance,
            ).keyAtLabel(x, y)
            if (label != null && label.id != hit.key.id) {
                return AdaptiveHitResult(label, Float.MAX_VALUE, runnerUpKey = null, guardPrevented = false)
            }
        }
        return hit
    }

    override fun findGestureKey(x: Float, y: Float): GestureKeyHit? {
        if (!isEnabled || width <= 0 || height <= 0 || displayedKeys.isEmpty()) return null
        val hit = resolveHit(x, y, emptyMap()) ?: return null
        val index = displayedKeys.indexOfFirst { it.id == hit.key.id }.takeIf { it >= 0 } ?: return null
        val bounds = renderer.keyBoundsInView(hit.key.id, index, width, height)
            ?: hitGeometry.getOrNull(index)?.let { g ->
                val halfW = (g.effectiveRadiusPx + hypot(g.abx, g.aby) * 0.5f).coerceAtLeast(1f)
                val halfH = g.effectiveRadiusPx.coerceAtLeast(1f)
                RectF(
                    (g.cx - halfW).coerceIn(0f, width.toFloat()),
                    (g.cy - halfH).coerceIn(0f, height.toFloat()),
                    (g.cx + halfW).coerceIn(0f, width.toFloat()),
                    (g.cy + halfH).coerceIn(0f, height.toFloat()),
                )
            }
            ?: return null
        val role = when {
            hit.key.id == AdaptivePresets.KEY_ID_SPACE -> SkinKeyRole.SPACE
            hit.key.role == AdaptiveKeyRole.ACTION -> SkinKeyRole.ACTION
            hit.key.role == AdaptiveKeyRole.CHAR -> SkinKeyRole.CHARACTER
            else -> SkinKeyRole.MODIFIER
        }
        val keyW = bounds.width().coerceAtLeast(1f)
        val keyH = bounds.height().coerceAtLeast(1f)
        val column = (bounds.left / keyW).roundToInt()
        val row = (bounds.top / keyH).roundToInt()
        return GestureKeyHit(
            bounds = bounds,
            role = role,
            isDelete = hit.key.id == AdaptivePresets.KEY_ID_DELETE,
            flavor = (column + row * 3) and 3,
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        hitKeys = null
    }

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
        val isAnimating = morphAnimator?.isRunning == true || inflateAnimator?.isRunning == true
        val keys = activeDisplayKeys()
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

    fun isBitmapAllocatedForTesting(): Boolean = renderer.isBitmapAllocatedForTesting()
    fun hasActiveCallbacksForTesting(): Boolean =
        onVibrate != null || spatialTouchListener != null

    open fun releaseResources() {
        cancelActiveTouch(KeyTouchCancelReason.DetachedFromWindow)
        cancelMorphAnimation()
        inflateAnimator?.cancel()
        inflateAnimator = null
        inflateProgress = 1f
        mainHandler.removeCallbacksAndMessages(null)
        lastTypedCharForBoost = null
        hitKeys = null
        hitGeometry = emptyList()
        renderer.release()
        gestureSettings.bind(null)
        onVibrate = null
        spatialTouchListener = null
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelActiveTouch(KeyTouchCancelReason.ViewHidden)
    }

    override fun onDetachedFromWindow() {
        releaseResources()
        super.onDetachedFromWindow()
    }
}
