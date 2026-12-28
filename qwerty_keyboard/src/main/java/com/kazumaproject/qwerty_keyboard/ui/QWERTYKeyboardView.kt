package com.kazumaproject.qwerty_keyboard.ui

import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown
import com.kazumaproject.core.ui.extensions.enableUnbufferedPointerDispatch

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.Log
import android.util.SparseArray
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.util.isNotEmpty
import androidx.core.util.size
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyFaceDrawable
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberListener
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberOverlayController
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberThemeColors
import com.kazumaproject.core.ui.geometry.KeyboardGeometry
import com.kazumaproject.core.ui.geometry.KeyboardGeometryGroup
import com.kazumaproject.core.ui.geometry.KeyboardGeometryItem
import com.kazumaproject.core.ui.geometry.KeyboardGeometryMath
import com.kazumaproject.core.ui.geometry.KeyboardViewGeometry
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.QwertyPopupViewStyleSet
import com.kazumaproject.core.data.qwerty.CapsLockState
import com.kazumaproject.core.data.qwerty.QWERTYKeys
import com.kazumaproject.core.data.qwerty.VariationInfo
import com.kazumaproject.core.domain.extensions.disableAnimations
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.extensions.qwertyRomajiEnglishSwitchLabel
import com.kazumaproject.core.domain.extensions.setBorder
import com.kazumaproject.core.domain.extensions.setDrawableAlpha
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.extensions.setMarginEnd
import com.kazumaproject.core.domain.extensions.setMarginStart
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.flick.FlickDirection as CoreFlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickGestureTracker
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.listener.QwertyKeyTouchCancelListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.qwerty.QWERTYKeyInfo
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import com.kazumaproject.core.domain.qwerty.QWERTYKeyMap
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.QWERTYMode
import com.kazumaproject.qwerty_keyboard.R
import com.kazumaproject.qwerty_keyboard.databinding.QwertyLayoutBinding
import com.kazumaproject.qwerty_keyboard.glide.QwertyGlideGesturePolicy
import com.kazumaproject.qwerty_keyboard.glide.QwertyGlideInputListener
import com.kazumaproject.qwerty_keyboard.glide.QwertyGlideKeyClassifier
import com.kazumaproject.qwerty_keyboard.glide.QwertyInputPointerPoint
import com.kazumaproject.qwerty_keyboard.glide.QwertyInputPointers
import com.kazumaproject.qwerty_keyboard.glide.QwertyKeyProximity
import com.kazumaproject.qwerty_keyboard.glide.QwertyKeyboardProximityInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A custom keyboard view with dynamic margins.
 */
class QWERTYKeyboardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    private val binding: QwertyLayoutBinding

    private var geometry = KeyboardGeometry()
    private var geometryBaseHeight = 0
    private var effectiveSplitGap = 0f
    private var splitSpaceView: QWERTYButton? = null
    private var mirroredSpaceBackground: Drawable? = null
    private var requestedGlideMode = false
    private var geometryHeightListener: ((Int) -> Unit)? = null
    private var lastRequiredGeometryHeight = 0

    /** Geometry is opt-in; the original view and input path are retained for the default. */
    fun setKeyboardGeometry(value: KeyboardGeometry, baseHeightPx: Int = 0, onRequiredHeight: ((Int) -> Unit)? = null) {
        val normalized = value.normalized()
        if ((geometry.isDefault && normalized.isDefault) || (geometry == normalized && geometryBaseHeight == baseHeightPx)) {
            geometry = normalized
            geometryBaseHeight = baseHeightPx
            geometryHeightListener = onRequiredHeight
            return
        }
        // A decode may still be running after the finger was lifted. Cancel it when
        // the key geometry changes so it cannot commit against stale coordinates.
        cancelQwertyGlideCandidate(notify = glideStarted || requestedGlideMode)
        if (normalized.isDefault && !geometry.isDefault) {
            KeyboardViewGeometry.reset(mappedViews().map { KeyboardGeometryItem(it, KeyboardGeometryGroup.SINGLE) })
        }
        geometry = normalized
        geometryBaseHeight = baseHeightPx
        geometryHeightListener = onRequiredHeight
        lastRequiredGeometryHeight = 0
        if (geometry.splitPercent > 0) ensureSplitSpace() else removeSplitSpace()
        requestLayout()
    }

    fun effectiveSplitGapPx(): Float = effectiveSplitGap

    private fun isSpaceKey(view: View) = view === binding.keySpace || view === splitSpaceView
    private fun mappedKey(view: View?): QWERTYKey? = when {
        view == null -> null
        view === splitSpaceView -> QWERTYKey.QWERTYKeySpace
        else -> qwertyButtonMap[view]
    }
    private fun mappedViews(): List<View> = qwertyButtonMap.keys.toList() + listOfNotNull(splitSpaceView)

    private fun ensureSplitSpace() {
        if (splitSpaceView != null) return
        val mirror = QWERTYButton(context).apply {
            id = View.generateViewId()
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        addView(mirror, LayoutParams(1, 1))
        splitSpaceView = mirror
    }

    private fun removeSplitSpace() {
        splitSpaceView?.let(::removeView)
        splitSpaceView = null
        mirroredSpaceBackground = null
        effectiveSplitGap = 0f
        refreshEffectiveGlideMode()
    }

    private fun syncSplitSpace(mirror: QWERTYButton) {
        val source = binding.keySpace
        if (!android.text.TextUtils.equals(mirror.text, source.text)) mirror.text = source.text
        if (mirror.textColors != source.textColors) mirror.setTextColor(source.textColors)
        if (mirror.textSize != source.textSize) mirror.setTextSize(TypedValue.COMPLEX_UNIT_PX, source.textSize)
        if (mirror.typeface != source.typeface) mirror.typeface = source.typeface
        if (mirror.gravity != source.gravity) mirror.gravity = source.gravity
        mirror.contentDescription = source.contentDescription ?: source.text
        if (mirroredSpaceBackground !== source.background) {
            mirroredSpaceBackground = source.background
            mirror.background = source.background?.let { background ->
                background.constantState?.newDrawable(resources)?.mutate()?.apply { alpha = background.alpha }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val requested = MeasureSpec.getSize(heightMeasureSpec)
        if (!geometry.isDefault && geometryBaseHeight > 0 && requested > geometryBaseHeight) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(geometryBaseHeight, MeasureSpec.EXACTLY))
            setMeasuredDimension(measuredWidth, requested)
        } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        cachedHitEntriesDirty = true
        val base = if (!geometry.isDefault && geometryBaseHeight > 0 && height > geometryBaseHeight) geometryBaseHeight else height
        super.onLayout(changed, left, top, right, top + base)
        if (geometry.isDefault) return
        val mirror = splitSpaceView
        val gap = KeyboardGeometryMath.effectiveSplitGap(width.toFloat(), geometry.splitPercent, 24f * resources.displayMetrics.density)
        if (mirror != null) {
            mirror.visibility = if (gap > 0f) View.VISIBLE else View.INVISIBLE
            if (gap > 0f) {
                val original = binding.keySpace
                mirror.measure(MeasureSpec.makeMeasureSpec(original.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(original.height, MeasureSpec.EXACTLY))
                mirror.layout(original.left, original.top, original.right, original.bottom)
                syncSplitSpace(mirror)
            }
        }
        val leftLetters = setOf(
            R.id.key_q, R.id.key_w, R.id.key_e, R.id.key_r, R.id.key_t,
            R.id.key_a, R.id.key_s, R.id.key_d, R.id.key_f, R.id.key_g,
            R.id.key_z, R.id.key_x, R.id.key_c, R.id.key_v,
            R.id.key_1, R.id.key_2, R.id.key_3, R.id.key_4, R.id.key_5,
        )
        val rightLetters = setOf(
            R.id.key_y, R.id.key_u, R.id.key_i, R.id.key_o, R.id.key_p,
            R.id.key_h, R.id.key_j, R.id.key_k, R.id.key_l,
            R.id.key_b, R.id.key_n, R.id.key_m,
            R.id.key_6, R.id.key_7, R.id.key_8, R.id.key_9, R.id.key_0,
        )
        val items = mappedViews().filter { it.isVisible && it.width > 0 && it.height > 0 }.map { view ->
            val original = if (view === mirror) binding.keySpace else view
            val bounds = RectF(original.left.toFloat(), original.top.toFloat(), original.right.toFloat(), original.bottom.toFloat())
            val group = when {
                isSpaceKey(view) && gap <= 0f -> KeyboardGeometryGroup.SINGLE
                view === binding.keySpace -> { bounds.right = bounds.centerX(); KeyboardGeometryGroup.LEFT }
                view === mirror -> { bounds.left = bounds.centerX(); KeyboardGeometryGroup.RIGHT }
                view.id in leftLetters -> KeyboardGeometryGroup.LEFT
                view.id in rightLetters -> KeyboardGeometryGroup.RIGHT
                bounds.centerX() < width / 2f -> KeyboardGeometryGroup.LEFT
                else -> KeyboardGeometryGroup.RIGHT
            }
            KeyboardGeometryItem(view, group, bounds)
        }
        val result = KeyboardViewGeometry.apply(this, items, geometry, qwerty = true, baselineHeight = base.toFloat())
        if (effectiveSplitGap != result.splitGapPx) {
            effectiveSplitGap = result.splitGapPx
            refreshEffectiveGlideMode()
        }
        val required = kotlin.math.ceil(result.requiredHeightPx.toDouble()).toInt().coerceAtLeast(base)
        if (required != lastRequiredGeometryHeight) {
            lastRequiredGeometryHeight = required
            post { geometryHeightListener?.invoke(required) }
        }
    }

    // --- Dynamic Margin Variables (in dp) ---
    private var keyVerticalMarginDp: Float = 5f
    private var keyHorizontalGapDp: Float = 2f
    private var keyIndentLargeDp: Float = 23f
    private var keyIndentSmallDp: Float = 9f
    private var keySideMarginDp: Float = 4f
    private var keyTextSizeSp: Float = 20f
    private var symbolKeymapTextSizeSp: Float = 9f
    private var specialKeyTextSizeSp: Float = 12f
    private var specialKeyIconSizeDp: Float = 18f
    private var pendingSpecialIconSizeRefresh = false

    /** Map each active pointer ID → the View (key) it’s currently “pressing” (or null). */
    private val pointerButtonMap = SparseArray<View?>()

    /** For each pointer, store a coroutine Job to detect long‐press. */
    private val longPressJobs = SparseArray<Job>()

    /** StateFlow collectors are tied to the current View attach lifecycle. */
    private var renderScope: CoroutineScope? = null

    /** Touch jobs are also recreated after PopupWindow detach / reattach. */
    private var touchScope: CoroutineScope? = null

    /**
     * Pointers whose gestures have already been finalized by a newer pointer.
     *
     * Android keeps older pointers in subsequent MOVE events until they physically lift. Keep
     * their IDs here so a finalized pointer cannot start pressing another key again.
     */
    private val suppressedPointerIds = mutableSetOf<Int>()

    private class PooledDefaultPreview(
        val popup: PopupWindow,
        val root: View,
        val textView: TextView,
        val bgView: ImageView,
        val generation: Int,
        var lastDrawableResId: Int = 0,
        var lastStyleSignature: Int = Int.MIN_VALUE,
        var lastFontSnapshot: KeyboardFontSnapshot? = null,
        var lastPreviewHeight: Int = -1,
    )

    private class PooledSkinPreview(
        val popup: PopupWindow,
        val textView: TextView,
        val generation: Int,
        var lastSkinId: KeyboardSkinId? = null,
        var lastFontSnapshot: KeyboardFontSnapshot? = null,
    )

    private class CachedKeyHitEntry(
        val view: View,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val cx: Int,
        val cy: Int,
        val isLetter: Boolean,
    )

    private class ActiveOverlayPreview(
        val host: ViewGroup,
        val view: View,
        val holder: Any,
    )

    private val keyPreviewPopups = mutableMapOf<Int, PopupWindow>()
    private val keyPreviewOverlays = mutableMapOf<Int, ActiveOverlayPreview>()
    private val activePreviewHolders = java.util.IdentityHashMap<PopupWindow, Any>()
    private val defaultPreviewPool = ArrayDeque<PooledDefaultPreview>(3)
    private val skinPreviewPool = ArrayDeque<PooledSkinPreview>(3)
    private var previewPoolGeneration = 0
    private val deferredPopupDismissals = mutableMapOf<PopupWindow, Runnable>()
    private val deferredOverlayDismissals = java.util.IdentityHashMap<ActiveOverlayPreview, Runnable>()
    private val previewAnchorLoc = IntArray(2)
    private val previewRootLoc = IntArray(2)
    private val hitRect = Rect()
    private var cachedHitEntries: Array<CachedKeyHitEntry> = emptyArray()
    private var cachedHitEntriesDirty: Boolean = true
    private var cachedHitMode: QWERTYMode? = null

    private fun invalidateKeyPreviewPool() {
        previewPoolGeneration++
        clearDeferredPopups()
        keyPreviewOverlays.values.toList().forEach { dismissOverlayPreview(it, defer = false) }
        keyPreviewOverlays.clear()
        defaultPreviewPool.forEach { runCatching { it.popup.dismiss() } }
        defaultPreviewPool.clear()
        skinPreviewPool.forEach { runCatching { it.popup.dismiss() } }
        skinPreviewPool.clear()
    }

    private fun returnPreviewHolderToPool(holder: Any) {
        when (holder) {
            is PooledDefaultPreview -> {
                if (holder.generation == previewPoolGeneration && defaultPreviewPool.size < 3) {
                    defaultPreviewPool.addLast(holder)
                }
            }
            is PooledSkinPreview -> {
                if (holder.generation == previewPoolGeneration && skinPreviewPool.size < 3) {
                    skinPreviewPool.addLast(holder)
                }
            }
        }
    }

    private fun returnPreviewPopupToPool(popup: PopupWindow) {
        val holder = activePreviewHolders.remove(popup) ?: return
        returnPreviewHolderToPool(holder)
    }

    private fun tryShowKeyPreviewInWindowOverlay(
        anchor: View,
        pointerId: Int,
        content: View,
        holder: Any,
        width: Int,
        height: Int,
        xOffset: Int,
        yOffset: Int,
        clampHorizontal: Boolean = false,
    ): Boolean {
        val host = rootView as? ViewGroup ?: return false
        if (!geometry.isDefault || host.width <= 0 || host.height <= 0 || !isAttachedToWindow) return false
        anchor.getLocationInWindow(previewAnchorLoc)
        host.getLocationInWindow(previewRootLoc)
        val rawLeft = (previewAnchorLoc[0] - previewRootLoc[0]) + xOffset
        val relTop = (previewAnchorLoc[1] - previewRootLoc[1]) + anchor.height + yOffset
        // Do not clamp horizontally for skins; overhanging edge-key previews (e.g. Cupertino stem on
        // floating keyboards) must fall back to PopupWindow so the stem stays aligned with the key.
        if (width > host.width || relTop < 0 || relTop + height > host.height) {
            return false
        }
        val left = if (clampHorizontal) {
            rawLeft.coerceIn(0, (host.width - width).coerceAtLeast(0))
        } else {
            if (rawLeft < 0 || rawLeft + width > host.width) return false
            rawLeft
        }
        (content.parent as? ViewGroup)?.removeView(content)
        content.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
        content.layout(left, relTop, left + width, relTop + height)
        host.overlay.add(content)
        keyPreviewOverlays[pointerId] = ActiveOverlayPreview(host = host, view = content, holder = holder)
        return true
    }

    private fun ensureHitEntriesCache(): Array<CachedKeyHitEntry> {
        val mode = qwertyMode.value
        if (!cachedHitEntriesDirty && cachedHitMode == mode) return cachedHitEntries
        val letterSet: Set<View> = if (mode == QWERTYMode.Default) {
            getVisibleQwertyLetterViews().toSet()
        } else {
            emptySet()
        }
        val list = ArrayList<CachedKeyHitEntry>(childCount)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (!child.isVisible || !qwertyButtonMap.containsKey(child)) continue
            child.getHitRect(hitRect)
            list.add(
                CachedKeyHitEntry(
                    view = child,
                    left = hitRect.left,
                    top = hitRect.top,
                    right = hitRect.right,
                    bottom = hitRect.bottom,
                    cx = child.left + child.width / 2,
                    cy = child.top + child.height / 2,
                    isLetter = child in letterSet,
                )
            )
        }
        cachedHitEntries = list.toTypedArray()
        cachedHitEntriesDirty = false
        cachedHitMode = mode
        return cachedHitEntries
    }

    private var qwertyKeyListener: QWERTYKeyListener? = null
    private var spatialTouchListener: ((SpatialKeyTouch) -> Unit)? = null
    private var qwertyKeyTouchCancelListener: QwertyKeyTouchCancelListener? = null
    private var qwertyKeyMap: QWERTYKeyMap

    // ① Track the last time Shift was tapped (to detect double‐tap)
    private var lastShiftTapTime = 0L
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    // ② After detecting a double‐tap, suppress the next single‐tap for Shift.
    private var shiftDoubleTapped = false

    // Long‐press timeout (system default)
    private var longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private val _capsLockState = MutableStateFlow(CapsLockState())
    private val capsLockState: StateFlow<CapsLockState> = _capsLockState.asStateFlow()

    private val _romajiModeState = MutableStateFlow(false)
    private val romajiModeState = _romajiModeState.asStateFlow()

    private val _qwertyMode = MutableStateFlow<QWERTYMode>(QWERTYMode.Default)
    private val qwertyMode: StateFlow<QWERTYMode> = _qwertyMode.asStateFlow()

    private var isTablet = false
    private var showPopupView = true
    private var useJapaneseKeyLabelsInEnglish = false

    private var isDynamicColorsEnable = false

    private var variationPopup: PopupWindow? = null
    private var variationPopupView: VariationsPopupView? = null
    private var longPressedPointerId: Int? = null
    private var keyPreviewPopupStyle = PopupViewStyle(100, 28f)
    private var variationPopupStyle = PopupViewStyle(100, 28f)
    private var keyboardFontSnapshot = KeyboardFontSnapshot()

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        invalidateKeyPreviewPool()
        KeyboardFontApplicator.applyToTextViews(this, snapshot) { true }
        allQwertyButtons().forEach { it.setKeyboardFont(snapshot) }
        variationPopupView?.setKeyboardFont(snapshot)
        renderShiftKeyDrawable()
    }

    private fun allQwertyButtons(): Set<QWERTYButton> = buildSet {
        addAll(defaultQWERTYButtons)
        addAll(defaultQWERTYButtonsRoman)
        addAll(numberQWERTYButtons)
        addAll(numberRowButtons)
        add(binding.keyTouten)
        add(binding.keyKuten)
    }

    // ★ ポインターをロックするための変数を追加
    private var lockedPointerId: Int? = null
    private val independentlyLockedPointers = mutableSetOf<Int>()
    private fun isPointerLocked(pointerId: Int): Boolean =
        if (independentMultiTouchForCurrentGesture) pointerId in independentlyLockedPointers
        else pointerId == lockedPointerId

    private var isCursorMode: Boolean = false

    // カーソルモード中のタッチの初期位置を記録する変数
    private var cursorInitialX = 0f
    private var cursorInitialY = 0f

    private var isNumberKeysShow: Boolean = false
    private var isSymbolKeymapShow: Boolean = false
    private var numberKeyFlickUpChars: Map<String, String> = emptyMap()
    private var numberKeyFlickDownChars: Map<String, String> = emptyMap()

    private var liquidGlassEnable: Boolean = false

    private var qwertyGlideInputMode: Boolean = false
    private var qwertyGlideInputListener: QwertyGlideInputListener? = null
    private var glideCandidatePointerId: Int? = null
    private var glideStarted = false
    private var glideDownTime = 0L
    private var glideLastSampleX = 0f
    private var glideLastSampleY = 0f
    private var lastNonGlideKeyUpTime = 0L
    private val glideRawPoints = mutableListOf<QwertyInputPointerPoint>()
    private data class GlideTrailPoint(
        val x: Float,
        val y: Float,
        val timeMs: Long,
    )

    private val glideTrailPoints = mutableListOf<GlideTrailPoint>()
    private var glideTrailFadingOut: Boolean = false
    private var glideTrailFadeDurationMs: Long = 280L
    private var glideTrailWidthDp: Float = 7.5f
    private val glideTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 66, 133, 244)
        strokeWidth = context.resources.displayMetrics.density * 7.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    private val glideTrailPath = Path()
    private val glideMinMoveDistance by lazy { ViewConfiguration.get(context).scaledTouchSlop * 2.4f }
    private val glideFastMoveDistance by lazy { ViewConfiguration.get(context).scaledTouchSlop * 3.0f }
    private val glideSamplingMinDistance by lazy { ViewConfiguration.get(context).scaledTouchSlop * 0.45f }
    private val pendingGlideLongPressSlop by lazy { ViewConfiguration.get(context).scaledTouchSlop }
    private val glideMinElapsedMillis = 45L
    private val glideFastTypingSuppressMillis = 55L

    // ★ ポップアップなしで長押しを有効にするキーのリストを追加
    private val longPressEnabledKeys = setOf(
        QWERTYKey.QWERTYKeyDelete,
        QWERTYKey.QWERTYKeySpace,
        QWERTYKey.QWERTYKeySwitchDefaultLayout,
        QWERTYKey.QWERTYKeyCursorLeft,
        QWERTYKey.QWERTYKeyCursorRight
    )

    var onReturnToLetterLayout: (() -> Unit)? = null
    private var onSpaceUpFlickListener: (() -> Unit)? = null
    private var spaceUpFlickEnabled = false
    private var englishSpaceUpFlickEnabled = false

    /**
     * 文字キーの上フリック検知を有効にするかどうかのフラグ
     */
    private var enableFlickUpDetection = false

    /**
     * 下フリック検知を有効にするかどうかのフラグ
     */
    private var enableFlickDownDetection = false

    private var independentMultiTouchEnabled = false
    private var independentFlickThreshold = 0f
    private var independentFlickThresholdShape = FlickThresholdShape.Radial
    private var independentFlickGestureProfile = FlickGestureProfile.DEFAULT
    private var cursorPointerId: Int? = null
    private var independentMultiTouchForCurrentGesture = false

    fun setIndependentMultiTouchEnabled(enabled: Boolean) {
        independentMultiTouchEnabled = enabled
    }

    private fun isIndependentExclusiveKey(view: View): Boolean =
        (view === binding.keyShift && qwertyMode.value != QWERTYMode.Default) || mappedKey(view) in setOf(
            QWERTYKey.QWERTYKeySwitchDefaultLayout,
            QWERTYKey.QWERTYKeySwitchMode,
            QWERTYKey.QWERTYKeyEmoji,
            QWERTYKey.QWERTYKeySwitchRomajiEnglish,
            QWERTYKey.QWERTYKeySwitchNumberKey
        )

    private val deleteScrubberController = DeleteScrubberOverlayController(context)
    private var deleteScrubberPointerId: Int? = null
    private val lastPointerLocalX = SparseArray<Float>()

    /** Each pointer's local coordinates when its key gesture began. */
    private val pointerStartCoords = SparseArray<Pair<Float, Float>>()
    private val pointerGestureTrackers = SparseArray<FlickGestureTracker>()

    /**
     * 上フリックジェスチャー中として「ロック」されたポインターIDのセット
     */
    private val flickLockedPointers = mutableSetOf<Int>()

    /** Persisted 1..200 sensitivity setting and its density-scaled runtime threshold. */
    private var flickSensitivity = 100
    private var flickThreshold = resolveFlickThresholdPx(flickSensitivity)
    private var flickThresholdShape = FlickThresholdShape.Radial
    private var flickGestureProfile = FlickGestureProfile.DEFAULT

    /**
     * Delte キーの左フリックを有効にするフラグ
     */
    private var enableDeleteLeftFlick = false

    /**
     * Delete キーの上フリックを有効にするフラグ
     */
    private var enableDeleteUpFlick = false

    /**
     * Delete キーの下フリックを有効にするフラグ
     */
    private var enableDeleteDownFlick = false

    private var enableReturnDownFlick = false

    /**
     * Delete キーの左フリック検知時のリスナー
     */
    private var onDeleteLeftFlickListener: (() -> Unit)? = null

    /**
     * Delete キーの上フリック検知時のリスナー
     */
    private var onDeleteUpFlickListener: (() -> Unit)? = null

    /**
     * Delete キーの下フリック検知時のリスナー
     */
    private var onDeleteDownFlickListener: (() -> Unit)? = null

    private var onReturnDownFlickListener: (() -> Unit)? = null

    // Theme Variables (Initialized with defaults)
    private var themeMode: String = "default"
    private var isNightMode: Boolean = false
    private var isDynamicColorEnabled: Boolean = false
    private var customBgColor: Int = Color.WHITE
    private var customKeyColor: Int = Color.LTGRAY
    private var customSpecialKeyColor: Int = Color.GRAY
    private var customKeyTextColor: Int = Color.BLACK
    private var customSpecialKeyTextColor: Int = Color.BLACK

    private var liquidGlassKeyAlphaEnable: Int = 255
    private var customBorderEnable: Boolean = false
    private var customBorderColor: Int = Color.BLACK
    private var borderWidth: Int = 1

    private var keyboardSkinId = KeyboardSkinId.DEFAULT

    init {
        isClickable = true
        isFocusable = true
        isDynamicColorsEnable = DynamicColors.isDynamicColorAvailable()

        val inflater = LayoutInflater.from(context)
        binding = QwertyLayoutBinding.inflate(inflater, this)

        qwertyKeyMap = QWERTYKeyMap()

        isTablet = resources.getBoolean(com.kazumaproject.core.R.bool.isTablet)

        touchScope = createViewScope()
    }

    private fun createViewScope(): CoroutineScope {
        return CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        enableUnbufferedPointerDispatch()
        if (touchScope == null) {
            touchScope = createViewScope()
        }
        val enterKeyText = binding.keyReturn.text
        val spaceKeyText = binding.keySpace.text
        startStateCollectors()
        renderCurrentStateImmediately(enterKeyText, spaceKeyText)
    }

    override fun onDetachedFromWindow() {
        cancelDeleteScrubberMode()
        lastPointerLocalX.clear()
        notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.DetachedFromWindow)
        clearAllPressed()
        invalidateKeyPreviewPool()
        stopStateCollectors()
        stopTouchScope()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE || !isShown) {
            dismissKeyPreview(defer = false)
            dismissVariationPopup(defer = false)
            if (changedView == this) {
                cancelDeleteScrubberMode()
                lastPointerLocalX.clear()
                notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.ViewHidden)
                setCursorMode(false)
                clearAllPressed()
                cancelQwertyGlideCandidate(notify = true)
            }
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            cancelDeleteScrubberMode()
            lastPointerLocalX.clear()
            dismissKeyPreview(defer = false)
            dismissVariationPopup(defer = false)
        }
    }

    private fun startStateCollectors() {
        if (renderScope != null) return

        val newScope = createViewScope()
        renderScope = newScope

        newScope.launch {
            capsLockState.collectLatest { state ->
                updateCapsLockUI(state)
                renderShiftKeyDrawable()
            }
        }
        newScope.launch {
            qwertyMode.collectLatest { state ->
                Log.d("qwertyMode", "$state")
                applyLayoutForMode(state)
                applyContentForMode(state)
                renderShiftKeyDrawable()
            }
        }
        newScope.launch {
            romajiModeState.collectLatest { romajiMode ->
                applyLayoutForMode(qwertyMode.value)
                applyContentForMode(qwertyMode.value)
                applyRomajiModeLabels(romajiMode)
                renderShiftKeyDrawable()
            }
        }
    }

    private fun stopStateCollectors() {
        renderScope?.cancel()
        renderScope = null
    }

    private fun stopTouchScope() {
        for (i in 0 until longPressJobs.size()) {
            longPressJobs.valueAt(i)?.cancel()
        }
        longPressJobs.clear()
        touchScope?.cancel()
        touchScope = null
    }

    private fun renderCurrentStateImmediately(
        enterKeyText: CharSequence? = binding.keyReturn.text,
        spaceKeyText: CharSequence? = binding.keySpace.text,
    ) {
        applyLayoutForMode(qwertyMode.value)
        applyContentForMode(qwertyMode.value)
        applyRomajiModeLabels(romajiModeState.value)
        updateCapsLockUI(capsLockState.value)
        renderShiftKeyDrawable()
        binding.keyReturn.text = enterKeyText
        binding.keySpace.text = spaceKeyText
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    fun setUseJapaneseKeyLabelsInEnglish(enabled: Boolean) {
        if (useJapaneseKeyLabelsInEnglish == enabled) return
        useJapaneseKeyLabelsInEnglish = enabled
        if (!isCursorMode && !romajiModeState.value) {
            binding.keySpace.text = spaceKeyLabelForMode(romajiMode = false)
        }
    }

    private fun spaceKeyLabelForMode(romajiMode: Boolean): String {
        val resId = if (romajiMode || useJapaneseKeyLabelsInEnglish) {
            com.kazumaproject.core.R.string.space_japanese
        } else {
            com.kazumaproject.core.R.string.space_english
        }
        return resources.getString(resId)
    }

    private fun defaultEnglishReturnKeyLabel(): String {
        val resId = if (useJapaneseKeyLabelsInEnglish) {
            com.kazumaproject.core.R.string.return_japanese
        } else {
            com.kazumaproject.core.R.string.return_english
        }
        return resources.getString(resId)
    }

    private fun applyRomajiModeLabels(romajiMode: Boolean) {
        binding.apply {
            keySpace.text = spaceKeyLabelForMode(romajiMode)
            if (romajiMode) {
                keyKuten.text = "。"
                keyTouten.text = "、"
            } else {
                keyKuten.text = "."
                keyTouten.text = ","
            }
        }
    }

    /**
     * テーマ設定を一括で適用するメイン関数
     * メンバ変数に値を保存してからテーマを適用します。
     * @param currentNightMode res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK の値
     */
    private val skinColorRestorer by lazy {
        com.kazumaproject.core.ui.skin.KeyboardSkinColorRestorer(binding.root)
    }

    fun applyKeyboardTheme(
        themeMode: String,
        currentNightMode: Int,
        isDynamicColorEnabled: Boolean,
        customBgColor: Int,
        customKeyColor: Int,
        customSpecialKeyColor: Int,
        customKeyTextColor: Int,
        customSpecialKeyTextColor: Int,
        liquidGlassEnable: Boolean,
        customBorderEnable: Boolean,
        customBorderColor: Int,
        liquidGlassKeyAlphaEnable: Int,
        borderWidth: Int,
        skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT
    ) {
        // メンバ変数に代入
        if (this.keyboardSkinId != skinId) { clearAllPressed() }
        skinColorRestorer.beforeSkinChange(this.keyboardSkinId, skinId)
        this.keyboardSkinId = skinId
        invalidateKeyPreviewPool()
        val guideTextColor = when {
            skinId != KeyboardSkinId.DEFAULT -> KeyboardSkinRegistry.find(skinId)?.palette?.text
            themeMode == "custom" -> customKeyTextColor
            else -> null
        }
        guideButtons.forEach { it.setGuideTextColor(guideTextColor) }
        this.themeMode = themeMode
        updateCapsLockUI(capsLockState.value)

        // Int型の currentNightMode から Boolean型の isNightMode を判定
        this.isNightMode = (currentNightMode == Configuration.UI_MODE_NIGHT_YES)

        this.isDynamicColorEnabled = isDynamicColorEnabled
        this.customBgColor = customBgColor
        this.customKeyColor = customKeyColor
        this.customSpecialKeyColor = customSpecialKeyColor
        this.customKeyTextColor = customKeyTextColor
        this.customSpecialKeyTextColor = customSpecialKeyTextColor
        this.liquidGlassEnable = liquidGlassEnable

        this.customBorderEnable = customBorderEnable
        this.customBorderColor = customBorderColor
        this.liquidGlassKeyAlphaEnable = liquidGlassKeyAlphaEnable
        this.borderWidth = borderWidth

        LayoutInflater.from(context)

        when (this.themeMode) {
            "default" -> {
                setBackgroundColor(Color.TRANSPARENT)
                setMaterialYouTheme(this.isNightMode, true)
            }

            "custom" -> {
                setFullCustomNeumorphismTheme(
                    backgroundColor = customBgColor,
                    normalKeyColor = customKeyColor,
                    specialKeyColor = customSpecialKeyColor,
                    normalKeyTextColor = customKeyTextColor,
                    specialKeyTextColor = customSpecialKeyTextColor,
                    borderWidth = borderWidth
                )
            }

            else -> {
                setBackgroundColor(Color.TRANSPARENT)
                setMaterialYouTheme(this.isNightMode, true)
            }
        }
    }

    fun setGuideTextColor(color: Int?) {
        guideButtons.forEach { it.setGuideTextColor(color) }
    }

    /**
     * 詳細な色指定によるニューモーフィズムテーマの適用（拡張版）
     *
     * @param backgroundColor View全体の背景色
     * @param normalKeyColor 「通常キー」の背景色 (追加)
     * @param specialKeyColor 「特殊キー（Enter, Deleteなど）」の背景色
     * @param normalKeyTextColor 通常キーの文字・アイコン色
     * @param specialKeyTextColor 特殊キーの文字・アイコン色
     */
    fun setFullCustomNeumorphismTheme(
        backgroundColor: Int,
        normalKeyColor: Int, // 引数を追加
        specialKeyColor: Int,
        normalKeyTextColor: Int,
        specialKeyTextColor: Int,
        borderWidth: Int
    ) {
        val density = context.resources.displayMetrics.density
        val radius = 8f * density // 角丸の半径 (8dp)

        // 1. 全体の背景色を設定
        if (liquidGlassEnable) {
            this.setBackgroundColor(ColorUtils.setAlphaComponent(backgroundColor, 0))
        } else {
            this.setBackgroundColor(backgroundColor)
        }

        binding.apply {
            // --- キーの分類リスト定義 ---
            val normalKeys = listOf(
                key1, key2, key3, key4, key5, key6, key7, key8, key9, key0,
                keyKuten, keyTouten, keyQ, keyW, keyE, keyR, keyT, keyY, keyU, keyI, keyO, keyP,
                keyA, keyS, keyD, keyF, keyG, keyH, keyJ, keyK, keyAtMark, keyL,
                keyZ, keyX, keyC, keyV, keyB, keyN, keyM, keySpace
            )

            val specialKeys = listOf(
                keyShift, keyDelete, keySwitchDefault, keyEmoji, keyReturn, key123,
                switchNumberLayout, cursorLeft, cursorRight, switchRomajiEnglish
            )

            // --- 色の適用処理 ---

            // 2. 通常キーへの適用 (normalKeyColorを使用)
            val normalDrawableState =
                getDynamicNeumorphDrawable(normalKeyColor, radius).constantState

            val normalColorStateList = ColorStateList.valueOf(normalKeyTextColor)

            normalKeys.forEach { view ->
                if (customBorderEnable) {
                    view.setDrawableSolidColor(customKeyColor)
                    view.setBorder(customBorderColor, borderWidth)
                } else {
                    view.background = normalDrawableState?.newDrawable()?.mutate()
                }
                view.setTextColor(normalColorStateList)
                view.setDrawableAlpha(liquidGlassKeyAlphaEnable)
            }

            // 3. 特殊キーへの適用 (specialKeyColorを使用)
            val specialDrawableState =
                getDynamicNeumorphDrawable(specialKeyColor, radius,
                    com.kazumaproject.core.ui.skin.SkinKeyRole.MODIFIER).constantState

            val specialColorStateList = ColorStateList.valueOf(specialKeyTextColor)

            specialKeys.forEach { view ->
                if (customBorderEnable) {
                    view.setDrawableSolidColor(customSpecialKeyColor)
                    view.setBorder(customBorderColor, borderWidth)
                } else {
                    view.background = specialDrawableState?.newDrawable()?.mutate()
                }

                if (view is MaterialTextView) view.setTextColor(specialColorStateList)
                if (view is AppCompatButton) view.setTextColor(specialColorStateList)

                if (view is AppCompatImageButton) {
                    if (keyboardSkinId == KeyboardSkinId.DEFAULT) {
                        ImageViewCompat.setImageTintList(view, specialColorStateList)
                    } else {
                        // A skin filter preserves intrinsic vector tints (e.g. cursor arrows).
                        view.setColorFilter(specialKeyTextColor)
                    }
                }
                view.setDrawableAlpha(liquidGlassKeyAlphaEnable)
            }
            KeyboardSkinRegistry.find(keyboardSkinId)?.let { skin ->
                keySpace.background = skin.keyDrawable(resources, qwerty = true,
                    role = com.kazumaproject.core.ui.skin.SkinKeyRole.SPACE)
                keySpace.setTextColor(skin.palette.spaceText)
                if (skin.hasActionKey) {
                    keyReturn.background = skin.keyDrawable(resources, qwerty = true,
                        role = com.kazumaproject.core.ui.skin.SkinKeyRole.ACTION)
                    keyReturn.setTextColor(skin.palette.actionText)
                }
            }
        }
    }

    /**
     * 指定された色(baseColor)を元に、ニューモーフィズムのDrawableを動的に生成する
     * @param baseColor キーのメインカラー
     * @param radius キーの角丸の半径 (px)
     */
    private fun getDynamicNeumorphDrawable(baseColor: Int, radius: Float,
            role: com.kazumaproject.core.ui.skin.SkinKeyRole =
                com.kazumaproject.core.ui.skin.SkinKeyRole.CHARACTER): Drawable {
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { return it.keyDrawable(resources, qwerty = true, role = role) }
        // 1. 色の計算
        // ハイライト色: ベース色に白(#FFFFFF)を50%混ぜる（または明るくする）
        val highlightColor = manipulateColor(baseColor, 1.2f) // 輝度を上げる簡易版
        // シャドウ色: ベース色に黒(#000000)を混ぜて暗くする
        val shadowColor = manipulateColor(baseColor, 0.8f)    // 輝度を下げる簡易版

        // 2. ピクセル単位のオフセット量（4dpなどをpxに変換）
        val density = context.resources.displayMetrics.density
        val offset = (4 * density).toInt() // 影のずれ幅
        val padding = (2 * density).toInt() // メイン面の縮小幅

        // --- A. 通常状態 (Idle) の作成 ---

        // レイヤー0: 暗い影 (右下に配置)
        val shadowDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(shadowColor)
        }

        // レイヤー1: 明るいハイライト (左上に配置)
        val highlightDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(highlightColor)
        }

        // レイヤー2: メインの面
        val surfaceDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(baseColor)
        }

        // LayerDrawableで重ねる (下から順に描画される)
        val idleLayer = LayerDrawable(arrayOf(shadowDrawable, highlightDrawable, surfaceDrawable))

        // インセット（余白）を設定して位置をずらす
        // setLayerInset(index, left, top, right, bottom)

        // 影: 左と上を空けて、右下に表示させる
        idleLayer.setLayerInset(0, offset, offset, 0, 0)

        // ハイライト: 右と下を空けて、左上に表示させる
        idleLayer.setLayerInset(1, 0, 0, offset, offset)

        // メイン面: 全体に少し余白を入れて中央に配置（影が見えるようにする）
        idleLayer.setLayerInset(2, padding, padding, padding, padding)


        // --- B. 押下状態 (Pressed) の作成 ---

        // 押したときは凹む表現（影を消して少し暗くする、あるいは内側の影を擬似的に表現）
        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            // ベース色より少し暗くすることで「押し込まれた」感を出す
            setColor(manipulateColor(baseColor, 0.95f))
        }
        // Pressed状態はサイズを変えないため、IdleのSurfaceと同じ位置に合わせるためのInsetが必要ならLayerDrawableにする
        val pressedLayer = LayerDrawable(arrayOf(pressedDrawable))
        pressedLayer.setLayerInset(0, padding, padding, padding, padding)


        // --- C. StateListDrawable (Selector) にまとめる ---
        val stateListDrawable = android.graphics.drawable.StateListDrawable()

        // 押された時
        stateListDrawable.addState(
            intArrayOf(android.R.attr.state_pressed),
            pressedLayer
        )
        // 無効な時 (必要であれば)
        stateListDrawable.addState(
            intArrayOf(-android.R.attr.state_enabled),
            pressedLayer // 簡易的にPressedと同じ、あるいは透明度を下げるなど
        )
        // 通常時
        stateListDrawable.addState(
            intArrayOf(),
            KeyFaceDrawable(idleLayer)
        )

        return stateListDrawable
    }

    /**
     * 色の明るさを調整するヘルパー関数
     * @param color 元の色
     * @param factor 1.0より大＝明るく、1.0より小＝暗く
     */
    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    /**
     * ★ レイアウト（マージン、表示/非表示）を適用するメソッド
     */
    private fun applyLayoutForMode(mode: QWERTYMode) {
        // まず全キーの基本マージンをリセット
        updateGlobalMargins()

        when (mode) {
            QWERTYMode.Default -> {
                binding.apply {
                    if (!romajiModeState.value) {
                        keyAtMark.isVisible = false
                        keyA.setMarginStart(keyIndentLargeDp)
                        keyL.setMarginEnd(keyIndentLargeDp)
                        // Roman mode specific visibility
                        keyV.isVisible = true
                        keyB.isVisible = true
                    } else {
                        // Romaji mode
                        keyV.isVisible = true
                        keyB.isVisible = true
                        keyA.setMarginStart(keyIndentSmallDp)
                        keyL.setMarginEnd(keyIndentSmallDp)
                        keyAtMark.isVisible = true
                    }
                    keyShift.setMarginStart(keySideMarginDp)
                    keyDelete.setMarginEnd(keySideMarginDp)
                }
                displayOrHideNumberKeys(true)
            }

            QWERTYMode.Number -> {
                binding.apply {
                    keyAtMark.isVisible = true
                    keyV.isVisible = false
                    keyB.isVisible = false

                    keyA.setMarginStart(keyIndentSmallDp)
                    keyL.setMarginEnd(keyIndentSmallDp)
                    keyShift.setMarginStart(keySideMarginDp)
                    keyDelete.setMarginEnd(keySideMarginDp)
                }
                displayOrHideNumberKeys(false)
            }

            QWERTYMode.Symbol -> {
                binding.apply {
                    keyAtMark.isVisible = true
                    keyV.isVisible = false
                    keyB.isVisible = false

                    keyA.setMarginStart(keyIndentSmallDp)
                    keyL.setMarginEnd(keyIndentSmallDp)
                    keyShift.setMarginStart(keySideMarginDp)
                    keyDelete.setMarginEnd(keySideMarginDp)
                }
                displayOrHideNumberKeys(false)
            }
        }
        // マージン変更を反映するために再レイアウトを要求
        requestLayout()
    }

    /**
     * ★ すべてのキーの基本マージン（縦、および横の隙間）を適用する
     */
    private fun updateGlobalMargins() {
        val verticalMarginPx = dpToPx(keyVerticalMarginDp.toInt())
        val horizontalGapPx = dpToPx(keyHorizontalGapDp.toInt())

        qwertyButtonMap.keys.forEach { view ->
            // LayoutParamsを取得して更新
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams
            params?.let {
                it.topMargin = verticalMarginPx
                it.bottomMargin = verticalMarginPx

                // 特定のインデントを持つキー以外には基本の横隙間を適用
                // （applyLayoutForModeでsetMarginStart/Endされるキーは後で上書きされる）
                it.marginStart = horizontalGapPx
                it.marginEnd = horizontalGapPx
                view.layoutParams = it
            }
        }
    }

    /**
     * ★ 外部からマージンを設定するメソッド
     */
    fun setKeyMargins(
        verticalDp: Float = keyVerticalMarginDp,
        horizontalGapDp: Float = keyHorizontalGapDp,
        indentLargeDp: Float = keyIndentLargeDp,
        indentSmallDp: Float = keyIndentSmallDp,
        sideMarginDp: Float = keySideMarginDp,
        textSizeSp: Float = keyTextSizeSp,
        symbolKeymapTextSizeSp: Float = this.symbolKeymapTextSizeSp,
        specialTextSizeSp: Float = specialKeyTextSizeSp,
        specialIconSizeDp: Float = specialKeyIconSizeDp
    ) {
        this.keyVerticalMarginDp = verticalDp
        this.keyHorizontalGapDp = horizontalGapDp
        this.keyIndentLargeDp = indentLargeDp
        this.keyIndentSmallDp = indentSmallDp
        this.keySideMarginDp = sideMarginDp
        this.keyTextSizeSp = textSizeSp
        this.symbolKeymapTextSizeSp = symbolKeymapTextSizeSp
        this.specialKeyTextSizeSp = specialTextSizeSp
        this.specialKeyIconSizeDp = specialIconSizeDp

        // 現在のモードでレイアウトを再適用
        applyLayoutForMode(qwertyMode.value)

        updateAllKeyTextSizes()
        updateGuideTextSizes()
        updateSpecialKeyTextSizes()
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    private fun refreshSpecialKeyIconSizesWhenLaidOut() {
        if (isLaidOut) {
            pendingSpecialIconSizeRefresh = false
            updateSpecialKeyIconSizes()
            return
        }
        if (pendingSpecialIconSizeRefresh) return
        pendingSpecialIconSizeRefresh = true
        doOnLayout {
            pendingSpecialIconSizeRefresh = false
            updateSpecialKeyIconSizes()
        }
    }

    private fun updateAllKeyTextSizes() {
        qwertyButtonMap.keys.forEach { view ->
            if (specialTextButtons.contains(view)) return@forEach
            if (view is TextView) { // QWERTYButton, AppCompatButton は TextView を継承している
                view.textSize = keyTextSizeSp
            }
        }
    }

    private fun updateGuideTextSizes() {
        guideButtons.forEach { view ->
            view.guideTextSizeSp = symbolKeymapTextSizeSp
        }
    }

    private fun updateSpecialKeyTextSizes() {
        specialTextButtons.forEach { view ->
            view.textSize = specialKeyTextSizeSp
        }
    }

    private fun updateSpecialKeyIconSizes() {
        val iconSizePx = context.dpToPx(specialKeyIconSizeDp).coerceAtLeast(1)
        specialIconButtons.forEach { button ->
            button.scaleType = ImageView.ScaleType.FIT_CENTER
            applyIconPadding(button, iconSizePx)
            button.post {
                applyIconPadding(button, iconSizePx)
            }
        }
    }

    private fun applyIconPadding(button: AppCompatImageButton, iconSizePx: Int) {
        if (button.width == 0 || button.height == 0) return

        val horizontalPadding = ((button.width - iconSizePx) / 2).coerceAtLeast(0)
        val verticalPadding = ((button.height - iconSizePx) / 2).coerceAtLeast(0)
        button.setPadding(
            horizontalPadding,
            verticalPadding,
            horizontalPadding,
            verticalPadding
        )
    }

    /**
     * キーの文字内容（ラベル、右上の文字など）を適用するメソッド
     *
     * 注意: keyShift の drawable はここでは直接 setImageResource を呼ばず、
     * [renderShiftKeyDrawable] に集約して上書き競合を避ける。
     */
    private fun applyContentForMode(mode: QWERTYMode) {
        when (mode) {
            QWERTYMode.Default -> {
                binding.apply {
                    if (!romajiModeState.value) {
                        defaultQWERTYButtonsRoman.forEach { it.topRightChar = null }
                    }

                    key123.text = resources.getString(com.kazumaproject.core.R.string.string_123)

                    // 右上の文字の更新ロジック
                    updateTopRightCharsForDefaultMode()
                }
                attachDefaultKeyLabels()
            }

            QWERTYMode.Number -> {
                binding.apply {
                    key123.text = if (romajiModeState.value) {
                        resources.getString(com.kazumaproject.core.R.string.string_abc_japanese)
                    } else {
                        resources.getString(com.kazumaproject.core.R.string.string_abc)
                    }
                    // Number mode specific texts for JP
                    if (romajiModeState.value) {
                        keyF.text = "@"
                        keyJ.text = "「"
                        keyK.text = "」"
                        keyAtMark.text = "￥"
                        keyL.text = "&"
                        keyZ.text = "。"
                        keyX.text = "、"
                    } else {
                        keyF.text = ";"
                        keyJ.text = "￥"
                        keyK.text = "&"
                        keyL.text = "\""
                        keyZ.text = "."
                        keyX.text = ","
                    }
                }
                attachNumberKeyLabels(false)
                defaultQWERTYButtonsRoman.forEach { it.topRightChar = null }
            }

            QWERTYMode.Symbol -> {
                binding.apply {
                    key123.text = if (romajiModeState.value) {
                        resources.getString(com.kazumaproject.core.R.string.string_abc_japanese)
                    } else {
                        resources.getString(com.kazumaproject.core.R.string.string_abc)
                    }
                    // Symbol mode specific texts for JP
                    if (romajiModeState.value) {
                        keyA.text = "_"
                        keyS.text = "/"
                        keyD.text = ";"
                        keyF.text = "|"
                        keyH.text = ">"
                        keyJ.text = "\""
                        keyK.text = "\'"
                        keyAtMark.text = "$"
                        keyL.text = "€"
                        keyZ.text = "。"
                        keyX.text = "、"
                    } else {
                        keyD.text = "\\"
                        keyF.text = "~"
                        keyH.text = ">"
                        keyJ.text = "$"
                        keyH.text = ">"
                        keyK.text = "€"
                        keyL.text = "・"
                        keyZ.text = "."
                        keyX.text = ","
                    }
                }
                attachNumberKeyLabels(true)
                defaultQWERTYButtonsRoman.forEach { it.topRightChar = null }
            }
        }
        // キーラベルが切り替わった後に Shift drawable を再評価する。
        renderShiftKeyDrawable()
    }

    /**
     * Shift キーの drawable を一箇所で決定する関数。
     *
     * Number / Symbol mode の場合は Shift キーが Number/Symbol 切替キーとして使われるため、
     * CapsLockState よりも QWERTYMode の drawable を優先する。
     * Default mode の場合のみ CapsLock / Shift の状態に応じた drawable を選択する。
     */
    private fun renderShiftKeyDrawable() {
        val drawableRes = when (qwertyMode.value) {
            QWERTYMode.Number -> com.kazumaproject.core.R.drawable.qwerty_symbol
            QWERTYMode.Symbol -> com.kazumaproject.core.R.drawable.qwerty_number
            QWERTYMode.Default -> {
                val state = capsLockState.value
                when {
                    state.capsLockOn -> com.kazumaproject.core.R.drawable.caps_lock
                    state.shiftOn -> com.kazumaproject.core.R.drawable.shift_fill_24px
                    else -> com.kazumaproject.core.R.drawable.shift_24px
                }
            }
        }
        KeyboardFontGlyphDrawable.setImageResource(binding.keyShift, drawableRes, keyboardFontSnapshot)
    }

    // CapsLock UI update extraction
    private fun updateCapsLockUI(state: CapsLockState) {
        // 大文字表示の切り替え
        val allCaps = state.shiftOn || state.capsLockOn
        val classicLetterKeys: Set<View> = if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) binding.run {
            setOf(keyQ, keyW, keyE, keyR, keyT, keyY, keyU, keyI, keyO, keyP,
                keyA, keyS, keyD, keyF, keyG, keyH, keyJ, keyK, keyL,
                keyZ, keyX, keyC, keyV, keyB, keyN, keyM)
        } else emptySet()
        qwertyButtonMap.keys.forEach { button ->
            if (button is AppCompatButton) button.isAllCaps = allCaps || button in classicLetterKeys
        }
        // Shift キーの drawable は renderShiftKeyDrawable() に集約。
        renderShiftKeyDrawable()
    }

    private fun updateTopRightCharsForDefaultMode() {
        if (!isSymbolKeymapShow || qwertyMode.value != QWERTYMode.Default) {
            defaultQWERTYButtonsRoman.forEach { it.topRightChar = null }
            return
        }

        val buttonsToUpdate =
            if (!romajiModeState.value && !isNumberKeysShow) defaultQWERTYButtonsRoman else if (!romajiModeState.value) defaultQWERTYButtons else defaultQWERTYButtonsRoman
        // Note: simplified logic here, assuming defaultQWERTYButtonsRoman covers most cases or using the original mapping logic.
        // Re-implementing the massive mapping from your original code:

        if (romajiModeState.value) {
            // JP Logic (Simplified for brevity, matches original flow)
            if (isNumberKeysShow) {
                // ... (JP with Number row mapping)
                applyTopRightCharsJP(true)
            } else {
                // ... (JP without Number row mapping)
                applyTopRightCharsJP(false)
            }
        } else {
            // EN Logic
            if (isNumberKeysShow) {
                applyTopRightCharsEN(true)
            } else {
                applyTopRightCharsEN(false)
            }
        }
    }

    // Helper to separate the massive char mapping
    private fun applyTopRightCharsJP(hasNumberRow: Boolean) {
        val buttons = defaultQWERTYButtonsRoman
        buttons.forEach {
            when (it.id) {
                R.id.key_a -> it.topRightChar = '@'
                R.id.key_b -> it.topRightChar = ';'
                R.id.key_c -> it.topRightChar = '\''
                R.id.key_d -> it.topRightChar = '￥'
                R.id.key_e -> it.topRightChar = if (hasNumberRow) '|' else '3'
                R.id.key_f -> it.topRightChar = '_'
                R.id.key_g -> it.topRightChar = '&'
                R.id.key_h -> it.topRightChar = '-'
                R.id.key_i -> it.topRightChar = if (hasNumberRow) '>' else '8'
                R.id.key_j -> it.topRightChar = '+'
                R.id.key_k -> it.topRightChar = '('
                R.id.key_at_mark -> it.topRightChar = ')'
                R.id.key_l -> it.topRightChar = '/'
                R.id.key_m -> it.topRightChar = '?'
                R.id.key_n -> it.topRightChar = '!'
                R.id.key_o -> it.topRightChar = if (hasNumberRow) '{' else '9'
                R.id.key_p -> it.topRightChar = if (hasNumberRow) '}' else '0'
                R.id.key_q -> it.topRightChar = if (hasNumberRow) '%' else '1'
                R.id.key_r -> it.topRightChar = if (hasNumberRow) '=' else '4'
                R.id.key_s -> it.topRightChar = '#'
                R.id.key_t -> it.topRightChar = if (hasNumberRow) '[' else '5'
                R.id.key_u -> it.topRightChar = if (hasNumberRow) '<' else '7'
                R.id.key_v -> it.topRightChar = ':'
                R.id.key_w -> it.topRightChar = if (hasNumberRow) '\\' else '2'
                R.id.key_x -> it.topRightChar = '"'
                R.id.key_y -> it.topRightChar = if (hasNumberRow) ']' else '6'
                R.id.key_z -> it.topRightChar = '*'
            }
        }
    }

    private fun applyTopRightCharsEN(hasNumberRow: Boolean) {
        // EN Logic
        val buttons = if (hasNumberRow) defaultQWERTYButtons else defaultQWERTYButtonsRoman
        buttons.forEach {
            when (it.id) {
                R.id.key_a -> it.topRightChar = '@'
                R.id.key_b -> it.topRightChar = ';'
                R.id.key_c -> it.topRightChar = '\''
                R.id.key_d -> it.topRightChar = '$'
                R.id.key_e -> it.topRightChar = if (hasNumberRow) '|' else '3'
                R.id.key_f -> it.topRightChar = '_'
                R.id.key_g -> it.topRightChar = '&'
                R.id.key_h -> it.topRightChar = '-'
                R.id.key_i -> it.topRightChar = if (hasNumberRow) '>' else '8'
                R.id.key_j -> it.topRightChar = '+'
                R.id.key_k -> it.topRightChar = '('
                R.id.key_l -> it.topRightChar = ')'
                R.id.key_m -> it.topRightChar = '?'
                R.id.key_n -> it.topRightChar = '!'
                R.id.key_o -> it.topRightChar = if (hasNumberRow) '{' else '9'
                R.id.key_p -> it.topRightChar = if (hasNumberRow) '}' else '0'
                R.id.key_q -> it.topRightChar = if (hasNumberRow) '%' else '1'
                R.id.key_r -> it.topRightChar = if (hasNumberRow) '=' else '4'
                R.id.key_s -> it.topRightChar = '#'
                R.id.key_t -> it.topRightChar = if (hasNumberRow) '[' else '5'
                R.id.key_u -> it.topRightChar = if (hasNumberRow) '<' else '7'
                R.id.key_v -> it.topRightChar = ':'
                R.id.key_w -> it.topRightChar = if (hasNumberRow) '\\' else '2'
                R.id.key_x -> it.topRightChar = '"'
                R.id.key_y -> it.topRightChar = if (hasNumberRow) ']' else '6'
                R.id.key_z -> it.topRightChar = '*'
            }
        }
    }

    fun setPopUpViewState(state: Boolean) {
        this.showPopupView = state
    }

    fun setOnSpaceUpFlickListener(listener: (() -> Unit)?) {
        onSpaceUpFlickListener = listener
    }

    fun setSpaceUpFlickEnabled(enabled: Boolean) {
        spaceUpFlickEnabled = enabled
    }

    fun setEnglishSpaceUpFlickEnabled(enabled: Boolean) {
        englishSpaceUpFlickEnabled = enabled
    }

    fun setFlickUpDetectionEnabled(enabled: Boolean) {
        this.enableFlickUpDetection = enabled
        updateNumberKeyFlickGuides()
    }

    fun setFlickDownDetectionEnabled(enabled: Boolean) {
        this.enableFlickDownDetection = enabled
        updateNumberKeyFlickGuides()
    }

    fun setFlickSensitivityValue(sensitivity: Int) {
        flickSensitivity = sensitivity.coerceIn(1, 200)
        flickThreshold = resolveFlickThresholdPx(flickSensitivity)
    }

    fun setFlickThresholdShape(shape: FlickThresholdShape) {
        flickThresholdShape = shape
    }

    fun setFlickGestureProfile(profile: FlickGestureProfile) {
        flickGestureProfile = profile.normalized()
    }

    fun setNumberKeyFlickUpChars(map: Map<String, String>) {
        numberKeyFlickUpChars = map
        updateNumberKeyFlickGuides()
    }

    fun setNumberKeyFlickDownChars(map: Map<String, String>) {
        numberKeyFlickDownChars = map
        updateNumberKeyFlickGuides()
    }

    fun setDeleteLeftFlickEnabled(enabled: Boolean) {
        this.enableDeleteLeftFlick = enabled
    }

    fun setDeleteUpFlickEnabled(enabled: Boolean) {
        this.enableDeleteUpFlick = enabled
    }

    fun setDeleteDownFlickEnabled(enabled: Boolean) {
        this.enableDeleteDownFlick = enabled
    }

    fun setReturnDownFlickEnabled(enabled: Boolean) {
        this.enableReturnDownFlick = enabled
    }

    fun setLongPressTimeout(timeoutMillis: Long) {
        longPressTimeout = timeoutMillis.coerceIn(100L, 2000L)
    }

    fun setOnDeleteLeftFlickListener(listener: () -> Unit) {
        this.onDeleteLeftFlickListener = listener
    }

    fun setOnDeleteUpFlickListener(listener: () -> Unit) {
        this.onDeleteUpFlickListener = listener
    }

    fun setOnDeleteDownFlickListener(listener: () -> Unit) {
        this.onDeleteDownFlickListener = listener
    }

    fun setOnReturnDownFlickListener(listener: (() -> Unit)?) {
        this.onReturnDownFlickListener = listener
    }

    private fun setMaterialYouTheme(
        isDarkMode: Boolean, isDynamicColorEnable: Boolean
    ) {
        if (!isDynamicColorEnable) return
        val bgRes = if (isDarkMode) com.kazumaproject.core.R.drawable.ten_keys_center_bg_material
        else com.kazumaproject.core.R.drawable.ten_keys_center_bg_material_light

        val bgSideRes = if (isDarkMode) com.kazumaproject.core.R.drawable.ten_keys_side_bg_material
        else com.kazumaproject.core.R.drawable.ten_keys_side_bg_material_light

        binding.apply {
            listOf(
                key1, key2, key3, key4, key5, key6, key7, key8, key9, key0,
                keyKuten, keyTouten, keyQ, keyW, keyE, keyR, keyT, keyY, keyU, keyI, keyO, keyP,
                keyA, keyS, keyD, keyF, keyG, keyH, keyJ, keyK, keyAtMark, keyL,
                keyZ, keyX, keyC, keyV, keyB, keyN, keyM, keySpace
            ).forEach {
                it.setBackgroundDrawable(ContextCompat.getDrawable(context, bgRes))
                if (liquidGlassEnable) {
                    it.setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }

            listOf(
                keyShift, keyDelete, keySwitchDefault, keyEmoji, keyReturn, key123,
                switchNumberLayout, cursorLeft, cursorRight, switchRomajiEnglish
            ).forEach {
                it.setBackgroundDrawable(ContextCompat.getDrawable(context, bgSideRes))
                if (liquidGlassEnable) {
                    it.setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
        }
    }

    fun setSpaceKeyText(text: String) {
        binding.keySpace.text = text
    }

    fun setReturnKeyText(text: String) {
        binding.keyReturn.text = text
    }

    private val specialIconButtons: List<AppCompatImageButton> by lazy {
        listOf(
            binding.keyShift,
            binding.keyDelete,
            binding.keyEmoji,
            binding.keySwitchDefault,
            binding.cursorLeft,
            binding.cursorRight
        )
    }

    private val specialTextButtons: List<TextView> by lazy {
        listOf(
            binding.keySpace,
            binding.key123,
            binding.keyKuten,
            binding.keyTouten,
            binding.switchRomajiEnglish,
            binding.switchNumberLayout,
            binding.keyReturn
        )
    }

    /** Map each key View → its corresponding QWERTYKey. */
    private val qwertyButtonMap: Map<View, QWERTYKey> by lazy {
        mapOf(
            binding.keyA to QWERTYKey.QWERTYKeyA,
            binding.keyB to QWERTYKey.QWERTYKeyB,
            binding.keyC to QWERTYKey.QWERTYKeyC,
            binding.keyD to QWERTYKey.QWERTYKeyD,
            binding.keyE to QWERTYKey.QWERTYKeyE,
            binding.keyF to QWERTYKey.QWERTYKeyF,
            binding.keyG to QWERTYKey.QWERTYKeyG,
            binding.keyH to QWERTYKey.QWERTYKeyH,
            binding.keyI to QWERTYKey.QWERTYKeyI,
            binding.keyJ to QWERTYKey.QWERTYKeyJ,
            binding.keyK to QWERTYKey.QWERTYKeyK,
            binding.keyL to QWERTYKey.QWERTYKeyL,
            binding.keyM to QWERTYKey.QWERTYKeyM,
            binding.keyN to QWERTYKey.QWERTYKeyN,
            binding.keyO to QWERTYKey.QWERTYKeyO,
            binding.keyP to QWERTYKey.QWERTYKeyP,
            binding.keyQ to QWERTYKey.QWERTYKeyQ,
            binding.keyR to QWERTYKey.QWERTYKeyR,
            binding.keyS to QWERTYKey.QWERTYKeyS,
            binding.keyT to QWERTYKey.QWERTYKeyT,
            binding.keyU to QWERTYKey.QWERTYKeyU,
            binding.keyV to QWERTYKey.QWERTYKeyV,
            binding.keyW to QWERTYKey.QWERTYKeyW,
            binding.keyX to QWERTYKey.QWERTYKeyX,
            binding.keyY to QWERTYKey.QWERTYKeyY,
            binding.keyZ to QWERTYKey.QWERTYKeyZ,
            binding.keyAtMark to QWERTYKey.QWERTYKeyAtMark,
            // Side and function keys
            binding.keyShift to QWERTYKey.QWERTYKeyShift,
            binding.keyDelete to QWERTYKey.QWERTYKeyDelete,
            binding.keySwitchDefault to QWERTYKey.QWERTYKeySwitchDefaultLayout,
            binding.keyEmoji to QWERTYKey.QWERTYKeyEmoji,
            binding.key123 to QWERTYKey.QWERTYKeySwitchMode,
            binding.keySpace to QWERTYKey.QWERTYKeySpace,
            binding.keyReturn to QWERTYKey.QWERTYKeyReturn,
            binding.cursorLeft to QWERTYKey.QWERTYKeyCursorLeft,
            binding.cursorRight to QWERTYKey.QWERTYKeyCursorRight,
            binding.keyTouten to QWERTYKey.QWERTYKeyTouten,
            binding.keyKuten to QWERTYKey.QWERTYKeyKuten,
            binding.switchRomajiEnglish to QWERTYKey.QWERTYKeySwitchRomajiEnglish,
            binding.switchNumberLayout to QWERTYKey.QWERTYKeySwitchNumberKey,

            binding.key1 to QWERTYKey.QWERTYKey1,
            binding.key2 to QWERTYKey.QWERTYKey2,
            binding.key3 to QWERTYKey.QWERTYKey3,
            binding.key4 to QWERTYKey.QWERTYKey4,
            binding.key5 to QWERTYKey.QWERTYKey5,
            binding.key6 to QWERTYKey.QWERTYKey6,
            binding.key7 to QWERTYKey.QWERTYKey7,
            binding.key8 to QWERTYKey.QWERTYKey8,
            binding.key9 to QWERTYKey.QWERTYKey9,
            binding.key0 to QWERTYKey.QWERTYKey0,
        )
    }

    private val defaultQWERTYButtons: Array<QWERTYButton> by lazy {
        arrayOf(
            // Top row
            binding.keyQ, binding.keyW, binding.keyE, binding.keyR, binding.keyT,
            binding.keyY, binding.keyU, binding.keyI, binding.keyO, binding.keyP,
            // Middle row
            binding.keyA, binding.keyS, binding.keyD, binding.keyF, binding.keyG,
            binding.keyH, binding.keyJ, binding.keyK, binding.keyL,
            // Bottom row
            binding.keyZ, binding.keyX, binding.keyC, binding.keyV, binding.keyB,
            binding.keyN, binding.keyM
        )
    }

    private val qRowLetterViews: List<QWERTYButton> by lazy {
        listOf(
            binding.keyQ, binding.keyW, binding.keyE, binding.keyR, binding.keyT,
            binding.keyY, binding.keyU, binding.keyI, binding.keyO, binding.keyP
        )
    }

    private val aRowLetterViews: List<QWERTYButton> by lazy {
        listOf(
            binding.keyA, binding.keyS, binding.keyD, binding.keyF, binding.keyG,
            binding.keyH, binding.keyJ, binding.keyK, binding.keyAtMark, binding.keyL
        )
    }

    private val zRowLetterViews: List<QWERTYButton> by lazy {
        listOf(
            binding.keyZ, binding.keyX, binding.keyC, binding.keyV, binding.keyB,
            binding.keyN, binding.keyM
        )
    }

    private val defaultQWERTYButtonsRoman: Array<QWERTYButton> by lazy {
        arrayOf(
            // Top row
            binding.keyQ, binding.keyW, binding.keyE, binding.keyR, binding.keyT,
            binding.keyY, binding.keyU, binding.keyI, binding.keyO, binding.keyP,
            // Middle row
            binding.keyA, binding.keyS, binding.keyD, binding.keyF, binding.keyG,
            binding.keyH, binding.keyJ, binding.keyK, binding.keyAtMark, binding.keyL,
            // Bottom row
            binding.keyZ, binding.keyX, binding.keyC, binding.keyV, binding.keyB,
            binding.keyN, binding.keyM
        )
    }

    private val numberQWERTYButtons: Array<QWERTYButton> by lazy {
        arrayOf(
            // Top row
            binding.keyQ, binding.keyW, binding.keyE, binding.keyR, binding.keyT,
            binding.keyY, binding.keyU, binding.keyI, binding.keyO, binding.keyP,
            // Middle row
            binding.keyA, binding.keyS, binding.keyD, binding.keyF, binding.keyG,
            binding.keyH, binding.keyJ, binding.keyK, binding.keyAtMark, binding.keyL,
            // Bottom row
            binding.keyZ, binding.keyX, binding.keyC, binding.keyN, binding.keyM
        )
    }

    private val numberRowButtons: Array<QWERTYButton> by lazy {
        arrayOf(
            binding.key1, binding.key2, binding.key3, binding.key4, binding.key5,
            binding.key6, binding.key7, binding.key8, binding.key9, binding.key0
        )
    }

    private val guideButtons by lazy {
        defaultQWERTYButtonsRoman.asList() + numberRowButtons.asList()
    }

    private fun attachDefaultKeyLabels() {
        val chars =
            if (romajiModeState.value) QWERTYKeys.DEFAULT_KEYS_JP else QWERTYKeys.DEFAULT_KEYS
        val buttons = if (romajiModeState.value) defaultQWERTYButtonsRoman else defaultQWERTYButtons
        for (i in buttons.indices) {
            buttons[i].text = chars[i].toString()
        }
    }

    private fun attachNumberKeyLabels(isSymbol: Boolean) {
        val chars = if (isSymbol) {
            if (romajiModeState.value) QWERTYKeys.SYMBOL_KEYS_JP else QWERTYKeys.SYMBOL_KEYS
        } else {
            if (romajiModeState.value) QWERTYKeys.NUMBER_KEYS_JP else QWERTYKeys.NUMBER_KEYS
        }
        val buttons = numberQWERTYButtons
        for (i in buttons.indices) {
            buttons[i].text = chars[i].toString()
        }
    }

    fun setOnQWERTYKeyListener(listener: QWERTYKeyListener) {
        this.qwertyKeyListener = listener
    }

    fun setOnSpatialTouchListener(listener: ((SpatialKeyTouch) -> Unit)?) {
        this.spatialTouchListener = listener
    }

    fun setOnQwertyKeyTouchCancelListener(listener: QwertyKeyTouchCancelListener?) {
        qwertyKeyTouchCancelListener = listener
    }

    fun setQwertyGlideInputMode(enabled: Boolean) {
        requestedGlideMode = enabled
        refreshEffectiveGlideMode()
    }

    private fun refreshEffectiveGlideMode() {
        val enabled = requestedGlideMode && effectiveSplitGap <= 0f
        if (qwertyGlideInputMode == enabled) return
        qwertyGlideInputMode = enabled
        if (!enabled) cancelQwertyGlideCandidate(notify = requestedGlideMode || glideStarted)
    }

    fun setQwertyGlideInputListener(listener: QwertyGlideInputListener?) {
        qwertyGlideInputListener = listener
    }

    fun setGlideTrailFadeDurationMs(durationMs: Int) {
        glideTrailFadeDurationMs = durationMs.coerceIn(100, 800).toLong()
    }

    fun setGlideTrailWidthDp(widthDp: Float) {
        glideTrailWidthDp = widthDp.coerceIn(3.0f, 14.0f)
        glideTrailPaint.strokeWidth = resources.displayMetrics.density * glideTrailWidthDp
    }

    fun getQwertyKeyboardProximityInfo(): QwertyKeyboardProximityInfo {
        val letterViews = getVisibleQwertyLetterViews()
        val keysWithoutNeighbors = letterViews.mapNotNull { view ->
            val ch = view.glideKeyCharOrNull() ?: return@mapNotNull null
            val row = when (view) {
                in qRowLetterViews -> 0
                in aRowLetterViews -> 1
                else -> 2
            }
            val column = when (row) {
                0 -> qRowLetterViews.indexOf(view)
                1 -> aRowLetterViews.indexOf(view)
                else -> zRowLetterViews.indexOf(view)
            }
            val (centerX, centerY) = if (geometry.isDefault) {
                (view.left + view.width / 2f) to (view.top + view.height / 2f)
            } else KeyboardViewGeometry.centerInParent(view)
            QwertyKeyProximity(
                char = ch,
                centerX = centerX,
                centerY = centerY,
                width = view.width * view.scaleX,
                height = view.height * view.scaleY,
                rowIndex = row,
                columnIndex = column,
                neighborChars = emptyList()
            )
        }

        val averageKeyWidth = keysWithoutNeighbors.map { it.width }.average().toFloatOrDefault()
        val averageKeyHeight = keysWithoutNeighbors.map { it.height }.average().toFloatOrDefault()
        val neighborRadius = hypot(averageKeyWidth, averageKeyHeight) * 1.35f
        val keys = keysWithoutNeighbors.map { key ->
            key.copy(
                neighborChars = keysWithoutNeighbors
                    .asSequence()
                    .filter { it.char != key.char }
                    .map { other ->
                        other.char to hypot(key.centerX - other.centerX, key.centerY - other.centerY)
                    }
                    .filter { (_, distance) -> distance <= neighborRadius }
                    .sortedBy { (_, distance) -> distance }
                    .map { (char, _) -> char }
                    .take(8)
                    .toList()
            )
        }

        return QwertyKeyboardProximityInfo(
            keys = keys,
            keyboardWidth = width,
            keyboardHeight = height,
            averageKeyWidth = averageKeyWidth,
            averageKeyHeight = averageKeyHeight
        )
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        return event.actionMasked == MotionEvent.ACTION_DOWN
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) lastPointerLocalX.clear()
                lastPointerLocalX.put(event.getPointerId(event.actionIndex), event.getX(event.actionIndex))
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    lastPointerLocalX.put(event.getPointerId(i), event.getX(i))
                }
            }
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            enableUnbufferedDispatchForDown(event)
            independentMultiTouchForCurrentGesture = independentMultiTouchEnabled
            independentFlickThreshold = flickThreshold
            independentFlickThresholdShape = flickThresholdShape
            independentFlickGestureProfile = flickGestureProfile
        }

        if (isDeleteScrubberMode()) {
            return handleDeleteScrubberTouchEvent(event)
        }

        if (isCursorMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val threshold = 20f
                    val index = cursorPointerId?.let(event::findPointerIndex) ?: 0
                    if (index < 0) return true
                    val currentX = event.getX(index)
                    val currentY = event.getY(index)

                    val dx = currentX - cursorInitialX
                    val dy = currentY - cursorInitialY

                    if (abs(dx) > abs(dy) && abs(dx) > threshold) {
                        val direction =
                            if (dx < 0f) QWERTYKey.QWERTYKeyCursorLeft else QWERTYKey.QWERTYKeyCursorRight
                        qwertyKeyListener?.onReleasedQWERTYKey(direction, null, null)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    } else if (abs(dy) > abs(dx) && abs(dy) > threshold) {
                        val direction =
                            if (dy < 0f) QWERTYKey.QWERTYKeyCursorUp else QWERTYKey.QWERTYKeyCursorDown
                        qwertyKeyListener?.onReleasedQWERTYKey(direction, null, null)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                        event.getPointerId(event.actionIndex) != cursorPointerId) return true
                    setCursorMode(false)
                    clearAllPressed(clearSuppressedPointers = false)
                    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                        // Other fingers remain physically down after the space owner lifts.
                        // They must not re-enter a key on MOVE or turn their final UP into input.
                        for (index in 0 until event.pointerCount) {
                            if (index != event.actionIndex) suppressedPointerIds.add(event.getPointerId(index))
                        }
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.ActionCancel)
                    setCursorMode(false)
                    clearAllPressed()
                }
            }
            return true
        }

        if (handleQwertyGlideTouchEvent(event)) {
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.pointerCount > 1 || pointerButtonMap.isNotEmpty()) {
                    clearAllPressed()
                }
                suppressedPointerIds.clear()
                handlePointerDown(event, pointerIndex = 0)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val newPointerIndex = event.actionIndex
                val newPointerId = event.getPointerId(newPointerIndex)

                if (!independentMultiTouchForCurrentGesture && variationPopup?.isShowing == true) {
                    val variationPointerId = longPressedPointerId
                    if (variationPointerId != null &&
                        finishVariationGesture(
                            pointerId = variationPointerId,
                            commitSelection = true
                        )
                    ) {
                        suppressedPointerIds.add(variationPointerId)
                    } else {
                        dismissVariationPopup()
                    }
                }

                val existingPointerIds = buildList {
                    for (index in 0 until event.pointerCount) {
                        if (index != newPointerIndex) {
                            add(event.getPointerId(index))
                        }
                    }
                }

                // Keep the existing keyboard-switch gesture in control of the stream. Starting a
                // second key while this gesture can replace the keyboard view is unsafe.
                val hasActiveKeyboardSwitch = existingPointerIds.any { pointerId ->
                    val view = pointerButtonMap[pointerId] ?: return@any false
                    mappedKey(view) == QWERTYKey.QWERTYKeySwitchDefaultLayout
                }
                if (hasActiveKeyboardSwitch) {
                    suppressedPointerIds.add(newPointerId)
                    return true
                }

                if (independentMultiTouchForCurrentGesture) {
                    if (existingPointerIds.any { pid ->
                            pointerButtonMap[pid]?.let(::isIndependentExclusiveKey) == true
                        }) {
                        suppressedPointerIds.add(newPointerId)
                        return true
                    }
                    val newView = findButtonUnder(event.getX(newPointerIndex).toInt(), event.getY(newPointerIndex).toInt())
                    if (newView != null && existingPointerIds.any { pointerButtonMap[it] === newView }) {
                        suppressedPointerIds.add(newPointerId)
                        return true
                    }
                    if (newView != null && isIndependentExclusiveKey(newView)) {
                        existingPointerIds.forEach { pid ->
                            notifyQwertyTouchCanceledForPointer(pid, KeyTouchCancelReason.PointerInterrupted)
                            pointerButtonMap[pid]?.isPressed = false
                            cancelLongPressForPointer(pid)
                            pointerButtonMap.remove(pid)
                            pointerStartCoords.remove(pid)
                            pointerGestureTrackers.remove(pid)
                            independentlyLockedPointers.remove(pid)
                            flickLockedPointers.remove(pid)
                            if (longPressedPointerId == pid) dismissVariationPopup()
                            suppressedPointerIds.add(pid)
                        }
                    }
                    handlePointerDown(event, newPointerIndex)
                    return true
                }

                existingPointerIds.forEach { pointerId ->
                    if (!suppressedPointerIds.contains(pointerId)) {
                        val pointerIndex = event.findPointerIndex(pointerId)
                        if (pointerIndex >= 0) {
                            finishTrackedPointer(
                                pointerId = pointerId,
                                x = event.getX(pointerIndex),
                                y = event.getY(pointerIndex),
                                eventTimeMillis = event.eventTime
                            )
                        }
                    }
                    suppressedPointerIds.add(pointerId)
                }

                handlePointerDown(event, pointerIndex = newPointerIndex)
            }

            MotionEvent.ACTION_MOVE -> {
                if (variationPopup?.isShowing == true && longPressedPointerId != null) {
                    val index = event.findPointerIndex(longPressedPointerId!!)
                    if (index != -1) {
                        val location = IntArray(2)
                        variationPopupView?.getLocationOnScreen(location)
                        val touchX = event.displayX(index)
                        val touchY = event.displayY(index)
                        val popupX = touchX - location[0]
                        val popupY = touchY - location[1]
                        variationPopupView?.updateSelection(popupX, popupY)
                    }
                }
                if (independentMultiTouchForCurrentGesture || variationPopup?.isShowing != true) {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        if (variationPopup?.isShowing == true && pid == longPressedPointerId) continue
                        if (suppressedPointerIds.contains(pid) || isPointerLocked(pid)) continue
                        handlePointerMove(event, pointerIndex = i, pointerId = pid)
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                val pointerId = event.getPointerId(pointerIndex)

                if (variationPopup?.isShowing == true && pointerId == longPressedPointerId) {
                    finishVariationGesture(pointerId = pointerId, commitSelection = true)
                    return true
                }

                finishTrackedPointer(
                    pointerId = pointerId,
                    x = event.getX(pointerIndex),
                    y = event.getY(pointerIndex),
                    eventTimeMillis = event.eventTime
                )
            }

            MotionEvent.ACTION_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                val variationCommitted =
                    variationPopup?.isShowing == true &&
                        liftedId == longPressedPointerId &&
                        finishVariationGesture(
                            pointerId = liftedId,
                            commitSelection = true
                        )
                if (!variationCommitted) {
                    finishTrackedPointer(
                        pointerId = liftedId,
                        x = event.getX(event.actionIndex),
                        y = event.getY(event.actionIndex),
                        eventTimeMillis = event.eventTime
                    )
                }
                clearAllPressed(clearSuppressedPointers = false, preserveReleasedPopups = true)
                lastNonGlideKeyUpTime = SystemClock.uptimeMillis()
            }

            MotionEvent.ACTION_CANCEL -> {
                notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.ActionCancel)
                dismissVariationPopup()
                clearAllPressed()
                cancelQwertyGlideCandidate(notify = true)
            }
        }
        return true
    }

    private fun MotionEvent.displayX(pointerIndex: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getRawX(pointerIndex)
        } else {
            getX(pointerIndex) + rawX - x
        }
    }

    private fun MotionEvent.displayY(pointerIndex: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getRawY(pointerIndex)
        } else {
            getY(pointerIndex) + rawY - y
        }
    }

    private fun handleQwertyGlideTouchEvent(event: MotionEvent): Boolean {
        if (!qwertyGlideInputMode) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginQwertyGlideCandidateIfPossible(event, event.actionIndex)
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val previousGlidePointerId = glideCandidatePointerId
                if (previousGlidePointerId != null) {
                    if (glideStarted) {
                        qwertyGlideInputListener?.onQwertyGlideCancelled()
                        clearQwertyGlideState(clearTrail = true)
                        clearAllPressed(clearSuppressedPointers = false)
                        suppressedPointerIds.add(previousGlidePointerId)
                    } else {
                        // A pending Glide is still an ordinary key gesture. Preserve its pressed
                        // state so ACTION_POINTER_DOWN can finalize it as a tap or flick.
                        clearQwertyGlideState(clearTrail = true)
                    }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerId = glideCandidatePointerId ?: return false
                val pointerIndex = event.findPointerIndex(pointerId)
                if (pointerIndex < 0) {
                    cancelQwertyGlideCandidate(notify = glideStarted)
                    return true
                }
                val x = event.getX(pointerIndex)
                val y = event.getY(pointerIndex)
                val keyHit = classifyQwertyGlideKeyHit(x, y)
                val moveHandling = QwertyGlideKeyClassifier.decideMoveHandling(
                    glidePointerId = glideCandidatePointerId,
                    pointerId = pointerId,
                    keyHit = keyHit
                )

                if (moveHandling == QwertyGlideKeyClassifier.MoveHandling.ROUTE_TO_NORMAL_KEY_HANDLER) {
                    return false
                }

                if (!glideStarted) {
                    // Glide 確定前の微小 MOVE では通常の長押し予約を保持する。
                    if (moveHandling == QwertyGlideKeyClassifier.MoveHandling.APPEND_TO_GLIDE_PATH) {
                        appendHistoricalQwertyGlideLetterPoints(event, pointerIndex, pointerId)
                        appendQwertyGlidePoint(
                            x = x,
                            y = y,
                            eventTime = event.eventTime,
                            pointerId = pointerId
                        )
                        if (shouldStartQwertyGlide(event)) {
                            startQwertyGlide(pointerId)
                            qwertyGlideInputListener?.onQwertyGlideUpdated(
                                inputPointers = QwertyInputPointers(glideRawPoints.toList()),
                                proximityInfo = getQwertyKeyboardProximityInfo()
                            )
                            return true
                        }
                    }

                    return if (isPendingQwertyGlideMoveWithinLongPressBounds(pointerId, x, y)) {
                        false
                    } else {
                        cancelLongPressForPointer(pointerId)
                        false
                    }
                }

                // Glide candidate / active pointer の MOVE はここで所有する。
                // 通常 MOVE に落とすと pointerButtonMap が数字・句読点などへ
                // 書き換わり、UP で通常 tap として commit されてしまう。
                if (moveHandling == QwertyGlideKeyClassifier.MoveHandling.IGNORE_AND_CONSUME) {
                    releasePressedKeyForGlideMove(pointerId)
                    return true
                }

                releasePressedKeyForGlideMove(pointerId)
                appendHistoricalQwertyGlideLetterPoints(event, pointerIndex, pointerId)
                appendQwertyGlidePoint(
                    x = x,
                    y = y,
                    eventTime = event.eventTime,
                    pointerId = pointerId
                )
                if (!glideStarted && shouldStartQwertyGlide(event)) {
                    startQwertyGlide(pointerId)
                }
                if (glideStarted) {
                    qwertyGlideInputListener?.onQwertyGlideUpdated(
                        inputPointers = QwertyInputPointers(glideRawPoints.toList()),
                        proximityInfo = getQwertyKeyboardProximityInfo()
                    )
                    return true
                }
                return false
            }

            MotionEvent.ACTION_POINTER_UP -> {
                return handleQwertyGlidePointerUp(event)
            }

            MotionEvent.ACTION_UP -> {
                return handleQwertyGlidePointerUp(event)
            }

            MotionEvent.ACTION_CANCEL -> {
                val consumed = glideCandidatePointerId != null
                cancelQwertyGlideCandidate(notify = glideStarted)
                return consumed
            }
        }
        return false
    }

    private fun setToggleShiftState(view: View) {
        if (view.id == binding.keyShift.id) {
            if (capsLockState.value.capsLockOn || capsLockState.value.shiftOn) {
                clearShiftCaps()
            } else {
                toggleShift()
            }
        } else if (view.id == binding.keyDelete.id || isSpaceKey(view)) {
            /** empty body **/
        } else {
            disableShift()
        }
    }

    private fun notifyQwertyShiftStateChanged() {
        val state = capsLockState.value
        qwertyKeyListener?.onQWERTYShiftStateChanged(
            capsLockOn = state.capsLockOn,
            shiftOn = state.shiftOn
        )
    }

    private fun beginQwertyGlideCandidateIfPossible(event: MotionEvent, pointerIndex: Int) {
        val pointerId = event.getPointerId(pointerIndex)
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        if (findExactQwertyGlideLetterViewUnder(x, y) == null) return
        if (SystemClock.uptimeMillis() - lastNonGlideKeyUpTime < glideFastTypingSuppressMillis) return

        glideCandidatePointerId = pointerId
        glideStarted = false
        glideDownTime = event.eventTime
        glideRawPoints.clear()
        glideTrailPoints.clear()
        glideTrailFadingOut = false
        glideLastSampleX = x
        glideLastSampleY = y
        appendQwertyGlidePoint(x, y, event.eventTime, pointerId, force = true)
    }

    private fun startQwertyGlide(pointerId: Int) {
        val pressedView = pointerButtonMap[pointerId]
        pressedView?.isPressed = false
        dismissKeyPreview(pointerId = pointerId)
        notifyQwertyTouchCanceledForPointer(pointerId, KeyTouchCancelReason.PointerInterrupted)
        cancelLongPressForPointer(pointerId)
        variationPopup?.dismiss()
        variationPopup = null
        variationPopupView = null
        longPressedPointerId = null
        pointerButtonMap.remove(pointerId)
        pointerStartCoords.remove(pointerId)
        flickLockedPointers.add(pointerId)
        glideStarted = true
        glideTrailFadingOut = false
        qwertyGlideInputListener?.onQwertyGlideStarted()
        postInvalidateOnAnimation()
    }

    private fun isPendingQwertyGlideMoveWithinLongPressBounds(
        pointerId: Int,
        x: Float,
        y: Float
    ): Boolean {
        val pressedView = pointerButtonMap[pointerId] ?: return false
        pressedView.getHitRect(glideHitRect)
        glideHitRect.inset(-pendingGlideLongPressSlop, -pendingGlideLongPressSlop)
        return glideHitRect.contains(x.toInt(), y.toInt())
    }

    private fun handleQwertyGlidePointerUp(event: MotionEvent): Boolean {
        val pointerId = glideCandidatePointerId ?: return false
        val liftedId = event.getPointerId(event.actionIndex)
        if (liftedId != pointerId) return false
        val upX = event.getX(event.actionIndex)
        val upY = event.getY(event.actionIndex)
        if (findExactQwertyGlideLetterViewUnder(upX, upY) != null) {
            appendQwertyGlidePoint(
                x = upX,
                y = upY,
                eventTime = event.eventTime,
                pointerId = pointerId
            )
        }
        return if (glideStarted) {
            qwertyGlideInputListener?.onQwertyGlideEnded(
                inputPointers = QwertyInputPointers(glideRawPoints.toList()),
                proximityInfo = getQwertyKeyboardProximityInfo()
            )
            glideTrailFadingOut = glideTrailPoints.size >= 2
            clearQwertyGlideState(clearTrail = !glideTrailFadingOut)
            if (glideTrailFadingOut) {
                postInvalidateOnAnimation()
            }
            clearAllPressed()
            true
        } else {
            clearQwertyGlideState(clearTrail = true)
            false
        }
    }

    private fun releasePressedKeyForGlideMove(pointerId: Int) {
        pointerButtonMap[pointerId]?.isPressed = false
        dismissKeyPreview(pointerId = pointerId)
        notifyQwertyTouchCanceledForPointer(pointerId, KeyTouchCancelReason.PointerInterrupted)
        cancelLongPressForPointer(pointerId)
    }

    /**
     * Glide 開始後に history を取り込むための関数。
     *
     * history に含まれる各座標が「Glide 用 alphabet key 上にある」ものだけを
     * raw points / trail に採用する。Space / 数字キー / Return など非アルファベットキー上の座標は、
     * 一瞬通過しただけでも history に乗っているケースがあり、それらが
     * `glideRawPoints` や proximity decoder に混入して候補生成を歪める原因に
     * なるため除外する。
     */
    private fun appendHistoricalQwertyGlideLetterPoints(
        event: MotionEvent,
        pointerIndex: Int,
        pointerId: Int
    ) {
        for (historyIndex in 0 until event.historySize) {
            val hx = event.getHistoricalX(pointerIndex, historyIndex)
            val hy = event.getHistoricalY(pointerIndex, historyIndex)
            if (findExactQwertyGlideLetterViewUnder(hx, hy) == null) {
                continue
            }
            appendQwertyGlidePoint(
                x = hx,
                y = hy,
                eventTime = event.getHistoricalEventTime(historyIndex),
                pointerId = pointerId
            )
        }
    }

    private fun appendQwertyGlidePoint(
        x: Float,
        y: Float,
        eventTime: Long,
        pointerId: Int,
        force: Boolean = false
    ) {
        if (!force && hypot(x - glideLastSampleX, y - glideLastSampleY) < glideSamplingMinDistance) {
            return
        }
        glideLastSampleX = x
        glideLastSampleY = y
        val relativeTime = (eventTime - glideDownTime).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        glideRawPoints.add(
            QwertyInputPointerPoint(
                x = x.toInt(),
                y = y.toInt(),
                time = relativeTime,
                pointerId = pointerId
            )
        )
        glideTrailPoints.add(GlideTrailPoint(x = x, y = y, timeMs = SystemClock.uptimeMillis()))
        if (glideStarted) {
            postInvalidateOnAnimation()
        }
    }

    private fun shouldStartQwertyGlide(event: MotionEvent): Boolean {
        if (glideRawPoints.size < 3) return false
        val first = glideRawPoints.first()
        val last = glideRawPoints.last()
        val directDistance = hypot(
            (last.x - first.x).toFloat(),
            (last.y - first.y).toFloat()
        )
        val elapsed = event.eventTime - glideDownTime
        return QwertyGlideGesturePolicy.shouldStart(
            pointCount = glideRawPoints.size,
            directDistance = directDistance,
            elapsedMillis = elapsed,
            distinctLetterKeysNearTrail = countDistinctQwertyLetterKeysNearTrail(),
            minMoveDistance = glideMinMoveDistance,
            fastMoveDistance = glideFastMoveDistance,
            minElapsedMillis = glideMinElapsedMillis
        )
    }

    private fun countDistinctQwertyLetterKeysNearTrail(): Int {
        if (glideRawPoints.isEmpty()) return 0
        val proximityInfo = getQwertyKeyboardProximityInfo()
        val radius = (proximityInfo.averageKeyWidth.coerceAtLeast(1f) * 0.75f)
        return glideRawPoints.mapNotNull { point ->
            proximityInfo.keys
                .minByOrNull { key -> hypot(point.x - key.centerX, point.y - key.centerY) }
                ?.takeIf { key -> hypot(point.x - key.centerX, point.y - key.centerY) <= radius }
                ?.char
        }.distinct().size
    }

    private fun isInsideQwertyGlideGestureArea(x: Float, y: Float): Boolean {
        val keys = getVisibleQwertyLetterViews()
        if (keys.isEmpty()) return false
        if (!geometry.isDefault) {
            val bounds = keys.map { key ->
                val rect = RectF(0f, 0f, key.width.toFloat(), key.height.toFloat())
                key.matrix.mapRect(rect)
                rect.offset(key.left.toFloat(), key.top.toFloat())
                rect
            }
            val horizontalPadding = keySideMarginDp * resources.displayMetrics.density * 3f
            val verticalPadding = keyVerticalMarginDp * resources.displayMetrics.density * 3f
            return x in (bounds.minOf { it.left } - horizontalPadding)..(bounds.maxOf { it.right } + horizontalPadding) &&
                y in (bounds.minOf { it.top } - verticalPadding)..(bounds.maxOf { it.bottom } + verticalPadding)
        }
        val left = keys.minOf { it.left }.toFloat() - keySideMarginDp * resources.displayMetrics.density * 3f
        val right = keys.maxOf { it.right }.toFloat() + keySideMarginDp * resources.displayMetrics.density * 3f
        val top = keys.minOf { it.top }.toFloat() - keyVerticalMarginDp * resources.displayMetrics.density * 3f
        val bottom = keys.maxOf { it.bottom }.toFloat() + keyVerticalMarginDp * resources.displayMetrics.density * 3f
        return x in left..right && y in top..bottom
    }

    private fun cancelQwertyGlideCandidate(notify: Boolean) {
        if (notify) qwertyGlideInputListener?.onQwertyGlideCancelled()
        clearQwertyGlideState(clearTrail = true)
        clearAllPressed()
    }

    private fun clearQwertyGlideState(clearTrail: Boolean) {
        glideCandidatePointerId = null
        glideStarted = false
        glideDownTime = 0L
        glideRawPoints.clear()
        if (clearTrail) {
            glideTrailFadingOut = false
            glideTrailPoints.clear()
            invalidate()
        }
    }

    private fun clearPendingQwertyGlideCandidateForLongPress(pointerId: Int) {
        if (glideCandidatePointerId == pointerId && !glideStarted) {
            clearQwertyGlideState(clearTrail = true)
        }
    }

    private fun cancelIndependentTouchesForLayoutChange() {
        if (!independentMultiTouchForCurrentGesture) return
        notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.PointerInterrupted)
        clearAllPressed()
    }

    fun resetQWERTYKeyboard() {
        cancelIndependentTouchesForLayoutChange()
        cancelQwertyGlideCandidate(notify = glideStarted)
        clearShiftCaps(notifyListener = true)
        _qwertyMode.update { QWERTYMode.Default }
        _romajiModeState.update { false }
        binding.apply {
            keySpace.text = spaceKeyLabelForMode(romajiMode = false)
            keyReturn.text = defaultEnglishReturnKeyLabel()
        }
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    fun resetQWERTYKeyboard(enterKyeText: String) {
        cancelIndependentTouchesForLayoutChange()
        cancelQwertyGlideCandidate(notify = glideStarted)
        clearShiftCaps(notifyListener = true)
        _qwertyMode.update { QWERTYMode.Default }
        _romajiModeState.update { false }
        binding.apply {
            keySpace.text = spaceKeyLabelForMode(romajiMode = false)
            keyReturn.text = enterKyeText
        }
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    fun setNumberView() {
        if (qwertyMode.value != QWERTYMode.Number || romajiModeState.value) cancelIndependentTouchesForLayoutChange()
        cancelQwertyGlideCandidate(notify = glideStarted)
        clearShiftCaps(notifyListener = true)
        _qwertyMode.update { QWERTYMode.Number }
        _romajiModeState.update { false }
        binding.apply {
            keySpace.text = spaceKeyLabelForMode(romajiMode = false)
        }
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    fun setRomajiKeyboard(enterKeyText: String) {
        if (qwertyMode.value != QWERTYMode.Default || !romajiModeState.value) cancelIndependentTouchesForLayoutChange()
        cancelQwertyGlideCandidate(notify = glideStarted)
        clearShiftCaps(notifyListener = true)
        _qwertyMode.update { QWERTYMode.Default }
        _romajiModeState.update { true }
        binding.apply {
            keySpace.text = resources.getString(com.kazumaproject.core.R.string.space_japanese)
            keyReturn.text = enterKeyText
        }
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    /**
     * 現在の QWERTY 表示状態のスナップショットを返す。
     *
     * Floating mode と通常モードのように 2 つの QWERTYKeyboardView インスタンス間で
     * 状態を非破壊的にコピーするために [renderUiState] と組み合わせて利用する。
     */
    fun snapshotUiState(): QwertyKeyboardUiState {
        return QwertyKeyboardUiState(
            qwertyMode = qwertyMode.value,
            capsLockState = capsLockState.value,
            romajiMode = romajiModeState.value,
            enterKeyText = binding.keyReturn.text?.toString().orEmpty(),
            spaceKeyText = binding.keySpace.text?.toString().orEmpty(),
            showRomajiEnglishSwitchKey = binding.switchRomajiEnglish.isVisible
        )
    }

    /**
     * 渡された [state] をそのまま反映する。
     *
     * [resetQWERTYKeyboard] のように内部状態を初期化する関数ではない。
     * - Shift / CapsLock を無条件にクリアしない
     * - qwertyMode を Default に戻さない
     *
     * Floating mode ON / OFF 切り替え時、または surface 再描画時に
     * もう一方の QWERTYKeyboardView へ現在状態を伝搬する用途で利用する。
     */
    fun renderUiState(state: QwertyKeyboardUiState) {
        if (state.qwertyMode != qwertyMode.value || state.romajiMode != romajiModeState.value) cancelIndependentTouchesForLayoutChange()
        cancelQwertyGlideCandidate(notify = glideStarted)
        // romaji を先に反映してから qwertyMode を反映することで、
        // applyContentForMode で参照される romajiMode の値が正しい状態で
        // 各キーラベルが描画されるようにする。
        _romajiModeState.value = state.romajiMode
        _qwertyMode.value = state.qwertyMode
        _capsLockState.value = state.capsLockState

        binding.apply {
            keyReturn.text = state.enterKeyText
            keySpace.text = state.spaceKeyText
            switchRomajiEnglish.isVisible = state.showRomajiEnglishSwitchKey
        }

        // Floating PopupWindow の detach 中は collector が止まっているため、
        // StateFlow の emit だけに依存せず、渡された状態をこの場で描画する。
        applyLayoutForMode(state.qwertyMode)
        applyContentForMode(state.qwertyMode)
        applyRomajiModeLabels(state.romajiMode)
        updateCapsLockUI(state.capsLockState)
        renderShiftKeyDrawable()
        binding.apply {
            keyReturn.text = state.enterKeyText
            keySpace.text = state.spaceKeyText
            switchRomajiEnglish.isVisible = state.showRomajiEnglishSwitchKey
        }
        refreshSpecialKeyIconSizesWhenLaidOut()
    }

    private fun handlePointerDown(event: MotionEvent, pointerIndex: Int) {
        val pid = event.getPointerId(pointerIndex)
        if (suppressedPointerIds.contains(pid)) return

        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)

        pointerStartCoords.put(pid, Pair(x, y))
        val tracker = pointerGestureTrackers[pid] ?: FlickGestureTracker().also {
            pointerGestureTrackers.put(pid, it)
        }
        tracker.reset(0f, 0f, event.eventTime)
        flickLockedPointers.remove(pid)

        val view = findButtonUnder(x.toInt(), y.toInt())
        view?.let {
            val qwertyKey = mappedKey(it)
            qwertyKey?.let { key ->
                qwertyKeyListener?.onPressedQWERTYKey(key)
            }
            it.isPressed = true
            pointerButtonMap.put(pid, it)

            if (it.id == binding.keyShift.id) {
                val now = SystemClock.uptimeMillis()
                if (now - lastShiftTapTime <= doubleTapTimeout) {
                    onShiftDoubleTapped()
                    shiftDoubleTapped = true
                    lastShiftTapTime = 0L
                } else {
                    lastShiftTapTime = now
                }
            }

            if (!isSpaceKey(it) &&
                it.id != binding.keyDelete.id &&
                it.id != binding.keyShift.id &&
                it.id != binding.key123.id &&
                it.id != binding.keyReturn.id &&
                it.id != binding.keySwitchDefault.id &&
                it.id != binding.keyEmoji.id &&
                it.id != binding.cursorLeft.id &&
                it.id != binding.cursorRight.id &&
                it.id != binding.switchRomajiEnglish.id &&
                it.id != binding.switchNumberLayout.id
            ) {
                showKeyPreview(it, pid)
            }
            scheduleLongPressForPointer(pid, it)
        }
    }

    /**
     * Finalizes one pointer through the same path regardless of which MotionEvent ended it.
     *
     * A newer pointer can end the previous key gesture before Android sends that pointer's
     * physical UP. Gesture classification must happen before any coordinates or flick locks are
     * removed, otherwise the previous flick is converted into (or followed by) a base tap.
     */
    private fun finishTrackedPointer(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMillis: Long = 0L
    ) {
        if (suppressedPointerIds.remove(pointerId)) {
            pointerButtonMap.remove(pointerId)
            pointerStartCoords.remove(pointerId)
            pointerGestureTrackers.remove(pointerId)
            flickLockedPointers.remove(pointerId)
            cancelLongPressForPointer(pointerId)
            return
        }

        if (!flickLockedPointers.contains(pointerId)) {
            tryHandleFlickAt(
                pointerId = pointerId,
                x = x,
                y = y,
                eventTimeMillis = eventTimeMillis,
                isRelease = true
            )
        }
        val wasFlick = flickLockedPointers.contains(pointerId)
        pointerStartCoords.remove(pointerId)
        pointerGestureTrackers.remove(pointerId)

        if (!wasFlick) {
            pointerButtonMap[pointerId]?.let { view ->
                releaseTrackedView(pointerId, view)
            }
        }

        pointerButtonMap.remove(pointerId)
        flickLockedPointers.remove(pointerId)
        independentlyLockedPointers.remove(pointerId)
        if (!wasFlick) {
            lastNonGlideKeyUpTime = SystemClock.uptimeMillis()
        }
    }

    /**
     * Commits or cancels the variation popup owned by [pointerId] without resetting other
     * pointers. A second pointer can therefore take over as a new key gesture while the physical
     * UP for this already-finished pointer is suppressed.
     */
    private fun finishVariationGesture(
        pointerId: Int,
        commitSelection: Boolean
    ): Boolean {
        if (longPressedPointerId != pointerId) return false

        val view = pointerButtonMap[pointerId]
        val qwertyKey = view?.let(qwertyButtonMap::get)
            ?: QWERTYKey.QWERTYKeyNotSelect
        val selectedChar =
            if (commitSelection) variationPopupView?.getSelectedChar() else null

        view?.isPressed = false
        cancelLongPressForPointer(pointerId)
        pointerButtonMap.remove(pointerId)
        pointerStartCoords.remove(pointerId)
        pointerGestureTrackers.remove(pointerId)
        flickLockedPointers.remove(pointerId)
        if (lockedPointerId == pointerId) {
            lockedPointerId = null
        }
        dismissKeyPreview(pointerId = pointerId)
        dismissVariationPopup(defer = commitSelection)

        if (commitSelection) {
            selectedChar?.let { char ->
                qwertyKeyListener?.onReleasedQWERTYKey(
                    qwertyKey = qwertyKey,
                    tap = char,
                    variations = null
                )
            }
            disableShift()
            lastNonGlideKeyUpTime = SystemClock.uptimeMillis()
        }
        return true
    }

    private fun releaseTrackedView(pointerId: Int, view: View) {
        view.isPressed = false
        dismissKeyPreview(defer = true, pointerId = pointerId)
        cancelLongPressForPointer(pointerId)

        val wasShift = view.id == binding.keyShift.id
        if (wasShift && shiftDoubleTapped) {
            shiftDoubleTapped = false
            return
        }

        val qwertyMode = qwertyMode.value
        if (qwertyMode != QWERTYMode.Default && wasShift) {
            _qwertyMode.update {
                if (qwertyMode == QWERTYMode.Number) {
                    QWERTYMode.Symbol
                } else {
                    QWERTYMode.Number
                }
            }
            return
        }

        val qwertyKey = mappedKey(view) ?: QWERTYKey.QWERTYKeyNotSelect
        when (qwertyKey) {
            QWERTYKey.QWERTYKeyCursorLeft,
            QWERTYKey.QWERTYKeyCursorRight,
            QWERTYKey.QWERTYKeySwitchRomajiEnglish,
            QWERTYKey.QWERTYKeySwitchNumberKey,
            QWERTYKey.QWERTYKeyEmoji -> {
                qwertyKeyListener?.onReleasedQWERTYKey(qwertyKey, null, null)
            }

            else -> {
                logVariationIfNeeded(qwertyKey, pointerStartCoords[pointerId])
                setToggleShiftState(view)
                if (qwertyKey == QWERTYKey.QWERTYKeyShift) {
                    notifyQwertyShiftStateChanged()
                }
            }
        }
    }

    private enum class FlickDirection { NONE, UP, DOWN, LEFT }

    private fun detectFlickDirection(
        x: Float,
        y: Float,
        startX: Float,
        startY: Float,
        threshold: Float,
        pointerId: Int? = null,
        eventTimeMillis: Long = 0L,
        isRelease: Boolean = false
    ): FlickDirection {
        val dx = x - startX
        val dy = y - startY
        val effectiveThreshold =
            if (independentMultiTouchForCurrentGesture) independentFlickThreshold else threshold
        val effectiveShape =
            if (independentMultiTouchForCurrentGesture) independentFlickThresholdShape else flickThresholdShape
        val effectiveProfile =
            if (independentMultiTouchForCurrentGesture) independentFlickGestureProfile else flickGestureProfile
        val tracker = pointerId?.let(pointerGestureTrackers::get)
        val coreDirection = if (tracker != null && !effectiveProfile.isDefault) {
            val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
            val eval = if (isRelease) {
                tracker.resolveRelease(
                    deltaX = dx,
                    deltaY = dy,
                    eventTimeMillis = eventTimeMillis,
                    baseThresholdPx = effectiveThreshold,
                    thresholdShape = effectiveShape,
                    profile = effectiveProfile,
                    densityPxPerDp = density
                )
            } else {
                tracker.update(
                    deltaX = dx,
                    deltaY = dy,
                    eventTimeMillis = eventTimeMillis,
                    baseThresholdPx = effectiveThreshold,
                    thresholdShape = effectiveShape,
                    profile = effectiveProfile,
                    densityPxPerDp = density
                )
            }
            eval.direction
        } else {
            FlickGestureMath.cardinalDirection(
                deltaX = dx,
                deltaY = dy,
                thresholdPx = effectiveThreshold,
                thresholdShape = effectiveShape,
                profile = effectiveProfile
            )
        }
        return when (coreDirection) {
            CoreFlickDirection.Left -> FlickDirection.LEFT
            CoreFlickDirection.Top -> FlickDirection.UP
            CoreFlickDirection.Bottom -> FlickDirection.DOWN
            CoreFlickDirection.Tap,
            CoreFlickDirection.Right -> FlickDirection.NONE
        }
    }

    private fun resolveFlickThresholdPx(sensitivity: Int): Float {
        return FlickGestureMath.qwertyThresholdPx(
            sensitivity, ViewConfiguration.get(context).scaledTouchSlop,
        )
    }

    private fun applyCommonFlickEffects(pointerId: Int, previousView: View) {
        flickLockedPointers.add(pointerId)
        previousView.isPressed = false
        dismissKeyPreview(pointerId = pointerId)
        cancelLongPressForPointer(pointerId)
    }

    private fun handleUpFlick(previousView: View) {
        val qwertyKey = mappedKey(previousView) ?: QWERTYKey.QWERTYKeyNotSelect
        getNumberKeyFlickUpChar(qwertyKey)?.let { charToInsert ->
            qwertyKeyListener?.onFlickUPQWERTYKey(
                qwertyKey = qwertyKey,
                tap = charToInsert,
                variations = listOf(charToInsert)
            )
            return
        }
        val variations = getVariationInfo(qwertyKey)
        variations?.let { variation ->
            qwertyKeyListener?.onFlickUPQWERTYKey(
                qwertyKey = qwertyKey,
                tap = variation.tap,
                variations = variations.variations
            )
        }
    }

    private fun handleDownFlick(previousView: View) {
        if (previousView !is QWERTYButton) return
        val qwertyKey = mappedKey(previousView) ?: QWERTYKey.QWERTYKeyNotSelect
        getNumberKeyFlickDownChar(qwertyKey)?.let { charToInsert ->
            qwertyKeyListener?.onFlickDownQWERTYKey(qwertyKey = qwertyKey, character = charToInsert)
            return
        }
        if (qwertyKey == QWERTYKey.QWERTYKeySpace) return
        val baseChar = previousView.text.firstOrNull()?.uppercaseChar() ?: return
        val charToInsert = if (romajiModeState.value) baseChar.toZenkaku() else baseChar
        qwertyKeyListener?.onFlickDownQWERTYKey(qwertyKey = qwertyKey, character = charToInsert)
    }

    private fun getNumberKeyFlickUpChar(qwertyKey: QWERTYKey): Char? {
        return QwertyNumberKeyFlickConfig.charForKeyWhenEnabled(
            key = qwertyKey,
            chars = numberKeyFlickUpChars,
            isNumberKeysShown = isNumberKeysShow,
            isFlickEnabled = enableFlickUpDetection
        )
    }

    private fun getNumberKeyFlickDownChar(qwertyKey: QWERTYKey): Char? {
        return QwertyNumberKeyFlickConfig.charForKeyWhenEnabled(
            key = qwertyKey,
            chars = numberKeyFlickDownChars,
            isNumberKeysShown = isNumberKeysShow,
            isFlickEnabled = enableFlickDownDetection
        )
    }

    private fun isQwertyUpFlickEnabledForCurrentGesture(): Boolean {
        return !qwertyGlideInputMode && enableFlickUpDetection
    }

    private fun isQwertyDownFlickEnabledForCurrentGesture(): Boolean {
        return !qwertyGlideInputMode && enableFlickDownDetection
    }

    private fun handlePointerMove(event: MotionEvent, pointerIndex: Int, pointerId: Int) {
        if (suppressedPointerIds.contains(pointerId) || isPointerLocked(pointerId)) return
        if (flickLockedPointers.contains(pointerId)) return

        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val previousView = pointerButtonMap[pointerId]

        val start = pointerStartCoords[pointerId]
        val (dx, dy) = start?.let {
            KeyboardGeometryMath.localDelta(x - it.first, y - it.second, previousView?.rotation ?: 0f)
        } ?: (0f to 0f)
        val isVerticalCursorGesture = isCursorKey(previousView) && start != null && abs(dy) >= abs(dx)
        if (independentMultiTouchForCurrentGesture || isVerticalCursorGesture) {
            if (start == null) return
            // Keep a vertical cursor gesture on its original key even after crossing its bounds.
            // Like independent multi-touch, it is classified once at release.
            if (detectFlickDirection(
                    x = dx,
                    y = dy,
                    startX = 0f,
                    startY = 0f,
                    threshold = flickThreshold,
                    pointerId = pointerId,
                    eventTimeMillis = event.eventTime,
                    isRelease = false
                ) != FlickDirection.NONE
            ) {
                cancelLongPressForPointer(pointerId)
            }
            return
        }

        if (tryHandleFlickAt(pointerId, x, y, eventTimeMillis = event.eventTime, isRelease = false)) {
            return
        }

        if (qwertyGlideInputMode &&
            qwertyMode.value == QWERTYMode.Default &&
            (glideCandidatePointerId == pointerId || isQwertyGlideLetterView(previousView))
        ) {
            val currentView = findButtonUnder(x.toInt(), y.toInt())
            if (currentView != previousView) {
                previousView?.let {
                    it.isPressed = false
                    dismissKeyPreview(pointerId = pointerId)
                    cancelLongPressForPointer(pointerId)
                }
                // While glide input is enabled on the letter layout, never slide-retarget to
                // another key or show neighbor key popups (and never commit the destination key on lift).
                // Long-press variation popup selection is handled separately when variationPopup is showing.
                pointerButtonMap.remove(pointerId)
                pointerStartCoords.remove(pointerId)
                pointerGestureTrackers.remove(pointerId)
                suppressedPointerIds.add(pointerId)
            }
            return
        }

        val currentView = findButtonUnder(x.toInt(), y.toInt())
        if (currentView != previousView) {
            previousView?.let {
                it.isPressed = false
                dismissKeyPreview(pointerId = pointerId)
                cancelLongPressForPointer(pointerId)
            }
            currentView?.let {
                it.isPressed = true
                pointerButtonMap.put(pointerId, it)
                pointerStartCoords.put(pointerId, Pair(x, y))
                val tracker = pointerGestureTrackers[pointerId] ?: FlickGestureTracker().also { t ->
                    pointerGestureTrackers.put(pointerId, t)
                }
                tracker.reset(0f, 0f, event.eventTime)

                if (!isSpaceKey(it) &&
                    it.id != binding.keyDelete.id &&
                    it.id != binding.keyShift.id &&
                    it.id != binding.key123.id &&
                    it.id != binding.keyReturn.id &&
                    it.id != binding.keySwitchDefault.id &&
                    it.id != binding.keyEmoji.id &&
                    it.id != binding.switchNumberLayout.id &&
                    it.id != binding.cursorRight.id &&
                    it.id != binding.cursorLeft.id
                ) {
                    showKeyPreview(it, pointerId)
                }
            } ?: run {
                pointerButtonMap.remove(pointerId)
                pointerStartCoords.remove(pointerId)
                pointerGestureTrackers.remove(pointerId)
                cancelLongPressForPointer(pointerId)
            }
        }
    }

    private fun isCursorKey(view: View?): Boolean =
        view === binding.cursorLeft || view === binding.cursorRight

    private fun tryHandleFlickAt(
        pointerId: Int,
        x: Float,
        y: Float,
        eventTimeMillis: Long = 0L,
        isRelease: Boolean = false
    ): Boolean {
        if (suppressedPointerIds.contains(pointerId) || isPointerLocked(pointerId)) return false
        if (flickLockedPointers.contains(pointerId)) return true

        val (startX, startY) = pointerStartCoords[pointerId] ?: return false
        val previousView = pointerButtonMap[pointerId]
        val (dx, dy) = KeyboardGeometryMath.localDelta(x - startX, y - startY, previousView?.rotation ?: 0f)
        val direction = detectFlickDirection(
            x = dx,
            y = dy,
            startX = 0f,
            startY = 0f,
            threshold = flickThreshold,
            pointerId = pointerId,
            eventTimeMillis = eventTimeMillis,
            isRelease = isRelease
        )
        if (previousView != null && isCursorKey(previousView)) {
            val gesture = when (direction) {
                FlickDirection.UP -> GestureType.FlickTop
                FlickDirection.DOWN -> GestureType.FlickBottom
                else -> null
            }
            if (gesture != null) {
                applyCommonFlickEffects(pointerId, previousView)
                qwertyButtonMap[previousView]?.let { key ->
                    qwertyKeyListener?.onCursorFlickQWERTYKey(key, gesture)
                }
                return true
            }
        }
        return when (direction) {
            FlickDirection.UP -> {
                when {
                    enableDeleteUpFlick &&
                        previousView != null &&
                        previousView.id == binding.keyDelete.id -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        onDeleteUpFlickListener?.invoke()
                        true
                    }

                    previousView?.let(::isSpaceKey) == true &&
                        (romajiModeState.value || englishSpaceUpFlickEnabled) -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        if (if (romajiModeState.value) spaceUpFlickEnabled else englishSpaceUpFlickEnabled) {
                            onSpaceUpFlickListener?.invoke()
                        } else {
                            qwertyKeyListener?.onReleasedQWERTYKey(
                                QWERTYKey.QWERTYKeySpace, null, null
                            )
                        }
                        true
                    }

                    isQwertyUpFlickEnabledForCurrentGesture() &&
                        previousView is QWERTYButton -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        handleUpFlick(previousView)
                        true
                    }

                    else -> false
                }
            }

            FlickDirection.DOWN -> {
                when {
                    enableDeleteDownFlick &&
                        previousView != null &&
                        previousView.id == binding.keyDelete.id -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        onDeleteDownFlickListener?.invoke()
                        true
                    }

                    enableReturnDownFlick &&
                        previousView != null &&
                        previousView.id == binding.keyReturn.id -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        onReturnDownFlickListener?.invoke()
                        true
                    }

                    isQwertyDownFlickEnabledForCurrentGesture() &&
                        previousView is QWERTYButton -> {
                        applyCommonFlickEffects(pointerId, previousView)
                        handleDownFlick(previousView)
                        true
                    }

                    else -> false
                }
            }

            FlickDirection.LEFT -> {
                if (enableDeleteLeftFlick &&
                    previousView != null &&
                    previousView.id == binding.keyDelete.id
                ) {
                    applyCommonFlickEffects(pointerId, previousView)
                    onDeleteLeftFlickListener?.invoke()
                    true
                } else {
                    false
                }
            }

            FlickDirection.NONE -> false
        }
    }

    private fun clearAllPressed(clearSuppressedPointers: Boolean = true, preserveReleasedPopups: Boolean = false) {
        for (i in 0 until pointerButtonMap.size) {
            val pid = pointerButtonMap.keyAt(i)
            pointerButtonMap.valueAt(i)?.isPressed = false
            cancelLongPressForPointer(pid)
        }
        pointerButtonMap.clear()
        pointerStartCoords.clear()
        pointerGestureTrackers.clear()
        flickLockedPointers.clear()
        dismissKeyPreview(defer = preserveReleasedPopups)
        if (clearSuppressedPointers) {
            suppressedPointerIds.clear()
        }
        dismissVariationPopup(defer = preserveReleasedPopups)
        lockedPointerId = null
        independentlyLockedPointers.clear()
    }

    private fun notifyQwertyTouchCanceledForActivePointers(
        reason: KeyTouchCancelReason
    ) {
        for (i in 0 until pointerButtonMap.size()) {
            val view = pointerButtonMap.valueAt(i) ?: continue
            val key = mappedKey(view) ?: continue
            qwertyKeyTouchCancelListener?.onQwertyKeyTouchCanceled(key, reason)
        }
    }

    private fun notifyQwertyTouchCanceledForPointer(
        pointerId: Int,
        reason: KeyTouchCancelReason
    ) {
        val view = pointerButtonMap[pointerId] ?: return
        val key = mappedKey(view) ?: return
        qwertyKeyTouchCancelListener?.onQwertyKeyTouchCanceled(key, reason)
    }

    private fun showKeyPreview(view: View, pointerId: Int) {
        if (isTablet) return
        if (!showPopupView) return
        dismissKeyPreview(pointerId = if (independentMultiTouchForCurrentGesture) pointerId else null)
        KeyboardSkinRegistry.find(keyboardSkinId.popupSkinId)?.let { skin ->
            val label = (view as? android.widget.TextView)?.text?.toString().orEmpty()
            if (label.isEmpty()) return
            val location = IntArray(2).also(view::getLocationOnScreen)
            val geometry = skin.keyPreview(resources, view.width, view.height, location[0],
                resources.displayMetrics.widthPixels, view.top > binding.keyQ.top) ?: return@let
            val scalePercent = keyPreviewPopupStyle.sizeScalePercent.coerceIn(50, 200)
            val scale = scalePercent / 100f
            val w = if (scalePercent == 100) geometry.width else (geometry.width * scale).toInt().coerceAtLeast(1)
            val h = if (scalePercent == 100) geometry.height else (geometry.height * scale).toInt().coerceAtLeast(1)
            val xOffset = if (scalePercent == 100) {
                geometry.xOffset
            } else {
                val screenWidth = resources.displayMetrics.widthPixels
                val unscaledRightEdge = geometry.xOffset == view.width - geometry.width
                val desiredXOffset = when {
                    keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC -> -(w - view.width) / 2
                    geometry.xOffset == 0 && !unscaledRightEdge -> 0
                    unscaledRightEdge && geometry.xOffset != 0 -> view.width - w
                    else -> -(w - view.width) / 2
                }
                desiredXOffset.coerceIn(-location[0], (screenWidth - location[0] - w).coerceAtLeast(-location[0]))
            }
            val yOffset = if (scalePercent == 100) geometry.yOffset else geometry.yOffset + geometry.height - h
            val holder = skinPreviewPool.removeFirstOrNull()?.takeIf { it.generation == previewPoolGeneration }
                ?: run {
                    val tv = android.widget.TextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
                        gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                        includeFontPadding = false
                    }
                    val pop = PopupWindow(tv, w, h, false).apply {
                        isTouchable = false
                        elevation = 0f
                        disableAnimations()
                    }
                    PooledSkinPreview(pop, tv, previewPoolGeneration)
                }
            val content = holder.textView
            skin.clearPopup(content)
            content.text = if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC ||
                capsLockState.value.capsLockOn || capsLockState.value.shiftOn) label.uppercase() else label
            if (holder.lastSkinId != keyboardSkinId) {
                content.setTextColor(skin.palette.text)
                holder.lastSkinId = keyboardSkinId
            }
            content.setPadding(0, 0, 0, 0)
            skin.configurePreviewText(content)
            if (holder.lastFontSnapshot != keyboardFontSnapshot) {
                KeyboardFontApplicator.apply(content, keyboardFontSnapshot)
                holder.lastFontSnapshot = keyboardFontSnapshot
            }
            val shift = ((-xOffset + view.width / 2f) - w / 2f) * .2f
            val capBottomRatio = if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) 0.68f else 0.50f
            if (scalePercent < 100) {
                // Cupertino sets a fixed font size on each bind. Fit the actual label in
                // the reduced cap after applying the keyboard font and edge offset.
                val available = (w - kotlin.math.abs(shift * 2f) - 2f).coerceAtLeast(1f)
                val labelWidth = content.paint.measureText(content.text.toString()).coerceAtLeast(1f)
                val lineHeight = content.paint.fontSpacing.coerceAtLeast(1f)
                val fit = minOf(1f, available / labelWidth, h * capBottomRatio / lineHeight)
                if (fit < 1f) content.setTextSize(TypedValue.COMPLEX_UNIT_PX, content.textSize * fit)
            }
            val topPadding = if (scalePercent == 100) {
                content.paddingTop
            } else {
                val glyphHeight = content.paint.fontMetricsInt.let { it.descent - it.ascent }
                val maxTopPadding = (h * capBottomRatio - glyphHeight).toInt().coerceAtLeast(0)
                (content.paddingTop * scale).toInt().coerceIn(0, maxTopPadding)
            }
            content.setPadding((shift * 2).toInt().coerceAtLeast(0), topPadding, (-shift * 2).toInt().coerceAtLeast(0), 0)
            content.background = geometry.background
            skin.showPopup(content)
            if (tryShowKeyPreviewInWindowOverlay(view, pointerId, content, holder, w, h, xOffset, yOffset)) {
                return
            }
            val popup = holder.popup
            if (popup.width != w) popup.width = w
            if (popup.height != h) popup.height = h
            popup.showAsDropDown(view, xOffset, yOffset)
            activePreviewHolders[popup] = holder
            keyPreviewPopups[pointerId] = popup
            return
        }

        val holder = defaultPreviewPool.removeFirstOrNull()?.takeIf { it.generation == previewPoolGeneration }
            ?: run {
                val pv = LayoutInflater.from(context).inflate(R.layout.key_preview_large, this, false)
                val tv = pv.findViewById<TextView>(R.id.preview_text)
                val iv = pv.findViewById<ImageView>(R.id.preview_bubble_bg)
                val pop = PopupWindow(pv, 1, 1, false).apply {
                    isTouchable = false
                    isFocusable = false
                    elevation = 6f
                    disableAnimations()
                }
                PooledDefaultPreview(pop, pv, tv, iv, previewPoolGeneration)
            }
        val popupView = holder.root
        val tv = holder.textView
        val iv = holder.bgView

        val drawableResIdForImageView = when (view.id) {
            binding.keyQ.id, binding.keyA.id, binding.key1.id ->
                if (isDynamicColorsEnable) com.kazumaproject.core.R.drawable.key_preview_bubble_left_material else com.kazumaproject.core.R.drawable.key_preview_bubble_left
            binding.keyP.id, binding.keyL.id, binding.key0.id ->
                if (isDynamicColorsEnable) com.kazumaproject.core.R.drawable.key_preview_bubble_right_material else com.kazumaproject.core.R.drawable.key_preview_bubble_right
            else ->
                if (isDynamicColorsEnable) com.kazumaproject.core.R.drawable.key_preview_bubble_material else com.kazumaproject.core.R.drawable.key_preview_bubble
        }
        var styleSig = themeMode.hashCode()
        styleSig = 31 * styleSig + isDynamicColorsEnable.hashCode()
        styleSig = 31 * styleSig + customSpecialKeyColor
        styleSig = 31 * styleSig + customSpecialKeyTextColor
        styleSig = 31 * styleSig + keyPreviewPopupStyle.hashCode()

        if (holder.lastDrawableResId != drawableResIdForImageView || holder.lastStyleSignature != styleSig) {
            tv.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                keyPreviewPopupStyle.textSizeSp.coerceIn(8f, 48f)
            )
            iv.setBackgroundResource(drawableResIdForImageView)
            if (themeMode == "custom") {
                iv.setDrawableSolidColor(customSpecialKeyColor)
                tv.setTextColor(customSpecialKeyTextColor)
            }
            keyPreviewPopupStyle.backgroundColor?.let { backgroundColor ->
                iv.setDrawableSolidColor(backgroundColor)
            }
            keyPreviewPopupStyle.textColor?.let { textColor ->
                tv.setTextColor(textColor)
            }
            holder.lastDrawableResId = drawableResIdForImageView
            holder.lastStyleSignature = styleSig
        }

        val previewHeight = dpToPx(view.height)
        if (holder.lastPreviewHeight != previewHeight) {
            popupView.layoutParams?.height = previewHeight
            holder.lastPreviewHeight = previewHeight
        }

        when (view) {
            is QWERTYButton -> {
                if (capsLockState.value.capsLockOn || capsLockState.value.shiftOn) {
                    tv.text = view.text.toString().uppercase()
                } else {
                    tv.text = view.text
                }
            }

            is AppCompatButton -> tv.text = view.text
            is AppCompatImageButton -> tv.text = ""
            else -> tv.text = ""
        }
        if (holder.lastFontSnapshot != keyboardFontSnapshot) {
            KeyboardFontApplicator.apply(tv, keyboardFontSnapshot)
            holder.lastFontSnapshot = keyboardFontSnapshot
        }

        val scale = keyPreviewPopupStyle.sizeScalePercent.coerceIn(50, 200) / 100f
        val popupWidth = (view.width * 2 * scale).toInt().coerceAtLeast(1)
        val popupHeight = ((view.height * 2 + 64) * scale).toInt().coerceAtLeast(1)
        val xOffset = -((popupWidth - view.width) / 2)
        val yOffset = -popupHeight
        if (tryShowKeyPreviewInWindowOverlay(
                view, pointerId, popupView, holder, popupWidth, popupHeight, xOffset, yOffset,
                clampHorizontal = true
            )
        ) {
            return
        }
        val popup = holder.popup
        if (popup.width != popupWidth) popup.width = popupWidth
        if (popup.height != popupHeight) popup.height = popupHeight
        popup.showAsDropDown(view, xOffset, yOffset)
        activePreviewHolders[popup] = holder
        keyPreviewPopups[pointerId] = popup
    }

    private fun clearDeferredPopups() {
        deferredPopupDismissals.forEach { (popup, callback) ->
            removeCallbacks(callback)
            popup.dismiss()
            returnPreviewPopupToPool(popup)
        }
        deferredPopupDismissals.clear()
        val overlayCallbacks = ArrayList<Pair<ActiveOverlayPreview, Runnable>>(deferredOverlayDismissals.size)
        deferredOverlayDismissals.forEach { (overlay, callback) ->
            overlayCallbacks.add(overlay to callback)
        }
        deferredOverlayDismissals.clear()
        overlayCallbacks.forEach { (overlay, callback) ->
            removeCallbacks(callback)
            overlay.host.overlay.remove(overlay.view)
            returnPreviewHolderToPool(overlay.holder)
        }
    }

    private fun dismissOverlayPreview(overlay: ActiveOverlayPreview?, defer: Boolean) {
        if (overlay == null) return
        deferredOverlayDismissals.remove(overlay)?.let(::removeCallbacks)
        val hold = if (defer) KeyboardSkinRegistry.find(keyboardSkinId.popupSkinId)?.popupReleaseDelayMillis ?: 0L else 0L
        if (hold == 0L || !isAttachedToWindow) {
            overlay.host.overlay.remove(overlay.view)
            returnPreviewHolderToPool(overlay.holder)
        } else {
            val callback = Runnable {
                deferredOverlayDismissals.remove(overlay)
                overlay.host.overlay.remove(overlay.view)
                returnPreviewHolderToPool(overlay.holder)
            }
            deferredOverlayDismissals[overlay] = callback
            postDelayed(callback, hold)
        }
    }

    private fun dismissPopup(popup: PopupWindow?, defer: Boolean) {
        if (popup == null) return
        deferredPopupDismissals.remove(popup)?.let(::removeCallbacks)
        val hold = if (defer) KeyboardSkinRegistry.find(keyboardSkinId.popupSkinId)?.popupReleaseDelayMillis ?: 0L else 0L
        if (hold == 0L || !isAttachedToWindow) {
            popup.dismiss()
            returnPreviewPopupToPool(popup)
        } else {
            val callback = Runnable {
                deferredPopupDismissals.remove(popup)
                popup.dismiss()
                returnPreviewPopupToPool(popup)
            }
            deferredPopupDismissals[popup] = callback
            postDelayed(callback, hold)
        }
    }

    private fun dismissKeyPreview(defer: Boolean = false, pointerId: Int? = null) {
        if (pointerId != null) {
            dismissOverlayPreview(keyPreviewOverlays.remove(pointerId), defer)
            dismissPopup(keyPreviewPopups.remove(pointerId), defer)
        } else {
            if (!defer) clearDeferredPopups()
            val overlays = keyPreviewOverlays.values.toList()
            keyPreviewOverlays.clear()
            overlays.forEach { dismissOverlayPreview(it, defer) }
            val popups = keyPreviewPopups.values.toList()
            keyPreviewPopups.clear()
            popups.forEach { dismissPopup(it, defer) }
        }
    }

    private fun findButtonUnder(x: Int, y: Int): View? {
        if (!geometry.isDefault) {
            if (effectiveSplitGap > 0f && x >= (width - effectiveSplitGap) / 2f && x < (width + effectiveSplitGap) / 2f) return null
            val views = mappedViews().filter { it.isVisible && it.width > 0 && it.height > 0 }
            views.firstOrNull { KeyboardViewGeometry.containsParentPoint(it, x.toFloat(), y.toFloat()) }?.let { return it }
            return views.minByOrNull { view ->
                val (cx, cy) = KeyboardViewGeometry.centerInParent(view)
                (x - cx) * (x - cx) + (y - cy) * (y - cy)
            }
        }
        val entries = ensureHitEntriesCache()
        var nearestView: View? = null
        var minDistSquared = Int.MAX_VALUE
        for (i in entries.indices) {
            val e = entries[i]
            if (!e.view.isVisible) continue
            if (x >= e.left && x < e.right && y >= e.top && y < e.bottom) {
                return e.view
            }
            val dx = x - e.cx
            val dy = y - e.cy
            val distSq = dx * dx + dy * dy
            if (distSq < minDistSquared) {
                minDistSquared = distSq
                nearestView = e.view
            }
        }
        return nearestView
    }

    private fun QWERTYButton.glideKeyCharOrNull(): Char? {
        val ch = text?.singleOrNull()?.lowercaseChar() ?: return null
        return when {
            ch in 'a'..'z' -> ch
            romajiModeState.value && (ch == 'ー' || ch == '-') -> '-'
            else -> null
        }
    }

    private fun getVisibleQwertyLetterViews(): List<QWERTYButton> {
        if (qwertyMode.value != QWERTYMode.Default) return emptyList()
        return (qRowLetterViews + aRowLetterViews + zRowLetterViews)
            .filter { it.isVisible && it.glideKeyCharOrNull() != null }
    }

    private fun isQwertyGlideLetterView(view: View?): Boolean {
        if (view !is QWERTYButton) return false
        return view in getVisibleQwertyLetterViews()
    }

    private fun View.toQwertyGlideKeyRect(): QwertyGlideKeyClassifier.KeyRect {
        getHitRect(glideHitRect)
        return QwertyGlideKeyClassifier.KeyRect(
            left = glideHitRect.left,
            top = glideHitRect.top,
            right = glideHitRect.right,
            bottom = glideHitRect.bottom
        )
    }

    private fun classifyQwertyGlideKeyHit(
        x: Float,
        y: Float
    ): QwertyGlideKeyClassifier.KeyHit {
        if (!geometry.isDefault) {
            val letterViews = getVisibleQwertyLetterViews()
            val letterViewSet = letterViews.toSet()
            if (letterViews.any { KeyboardViewGeometry.containsParentPoint(it, x, y) }) return QwertyGlideKeyClassifier.KeyHit.LETTER
            if (mappedViews().any { it.isVisible && it !in letterViewSet && KeyboardViewGeometry.containsParentPoint(it, x, y) }) return QwertyGlideKeyClassifier.KeyHit.NON_GLIDE_KEY
            return QwertyGlideKeyClassifier.KeyHit.NONE
        }
        val xi = x.toInt()
        val yi = y.toInt()
        val entries = ensureHitEntriesCache()
        var nonLetterHit = false
        for (i in entries.indices) {
            val e = entries[i]
            if (xi >= e.left && xi < e.right && yi >= e.top && yi < e.bottom) {
                if (e.isLetter) return QwertyGlideKeyClassifier.KeyHit.LETTER
                nonLetterHit = true
            }
        }
        return if (nonLetterHit) QwertyGlideKeyClassifier.KeyHit.NON_GLIDE_KEY else QwertyGlideKeyClassifier.KeyHit.NONE
    }

    /**
     * 共有 [hitRect] を使い回すと、Glide 中の判定が他のタッチ処理と競合する恐れが
     * あるため、Glide 専用の Rect を別に確保する。
     */
    private val glideHitRect = Rect()

    /**
     * 指定座標が「Glide で実際に使う visible なアルファベットキー」の hitRect 内に
     * 入っているかを厳密に判定する。
     *
     * [findButtonUnder] のような nearest-neighbor フォールバックは行わない。
     * 数字キー / Space / Return などの上にある座標を、近接するアルファベットキーへ
     * 吸わせてしまうのを防ぐ目的で、矩形に *厳密に* 含まれているケースだけ true を
     * 返す。
     */
    private fun findExactQwertyGlideLetterViewUnder(x: Float, y: Float): QWERTYButton? {
        if (!geometry.isDefault) return getVisibleQwertyLetterViews().firstOrNull { KeyboardViewGeometry.containsParentPoint(it, x, y) }
        val xi = x.toInt()
        val yi = y.toInt()
        return getVisibleQwertyLetterViews().firstOrNull { key ->
            if (!key.isVisible) return@firstOrNull false
            key.getHitRect(glideHitRect)
            glideHitRect.contains(xi, yi)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        splitSpaceView?.takeIf { it.isVisible }?.let(::syncSplitSpace)
        super.dispatchDraw(canvas)
        if (deleteScrubberController.isRendering) {
            deleteScrubberController.draw(canvas)
        }
        if (!glideStarted && !glideTrailFadingOut) return
        if (glideTrailPoints.size < 2) {
            if (glideTrailFadingOut) {
                glideTrailFadingOut = false
                glideTrailPoints.clear()
            }
            return
        }
        val now = SystemClock.uptimeMillis()
        val fadeMs = glideTrailFadeDurationMs.coerceIn(100L, 800L)
        while (glideTrailPoints.size > 1 && now - glideTrailPoints.first().timeMs >= fadeMs) {
            glideTrailPoints.removeAt(0)
        }
        if (glideTrailPoints.size < 2 || now - glideTrailPoints.last().timeMs >= fadeMs) {
            if (!glideStarted) {
                glideTrailFadingOut = false
                glideTrailPoints.clear()
            }
            return
        }

        val maxWidthPx = glideTrailWidthDp.coerceIn(3.0f, 14.0f) * resources.displayMetrics.density
        val minWidthPx = maxWidthPx * 0.16f
        val baseRgb = glideTrailPaint.color and 0x00FFFFFF

        for (i in 1 until glideTrailPoints.size) {
            val prev = glideTrailPoints[i - 1]
            val curr = glideTrailPoints[i]
            val ageMs = (now - curr.timeMs).coerceIn(0L, fadeMs)
            val life = (1f - ageMs.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
            if (life <= 0.01f) continue

            val startX = if (i == 1) prev.x else (glideTrailPoints[i - 2].x + prev.x) * 0.5f
            val startY = if (i == 1) prev.y else (glideTrailPoints[i - 2].y + prev.y) * 0.5f
            val endX = if (i == glideTrailPoints.lastIndex) curr.x else (prev.x + curr.x) * 0.5f
            val endY = if (i == glideTrailPoints.lastIndex) curr.y else (prev.y + curr.y) * 0.5f

            glideTrailPath.reset()
            glideTrailPath.moveTo(startX, startY)
            glideTrailPath.quadTo(prev.x, prev.y, endX, endY)

            val alpha = (life * life * 210f).toInt().coerceIn(0, 255)
            glideTrailPaint.color = (alpha shl 24) or baseRgb
            glideTrailPaint.strokeWidth = minWidthPx + (maxWidthPx - minWidthPx) * life
            canvas.drawPath(glideTrailPath, glideTrailPaint)
        }
        postInvalidateOnAnimation()
    }

    private fun logVariationIfNeeded(
        key: QWERTYKey,
        touchCoords: Pair<Float, Float>? = null,
    ) {
        if (key == QWERTYKey.QWERTYKeySwitchMode) {
            when (qwertyMode.value) {
                QWERTYMode.Default -> {
                    clearShiftCaps(notifyListener = true)
                    _qwertyMode.update { QWERTYMode.Number }
                }

                QWERTYMode.Number, QWERTYMode.Symbol -> {
                    _qwertyMode.update { QWERTYMode.Default }
                    onReturnToLetterLayout?.invoke()
                }
            }
            return
        }
        val info = getVariationInfo(key)
        info?.apply {
            val outChar =
                if (capsLockState.value.capsLockOn || capsLockState.value.shiftOn) cap else tap
            if (touchCoords != null && outChar != null && outChar.lowercaseChar() in 'a'..'z') {
                emitQwertySpatialTouch(touchCoords.first, touchCoords.second, outChar)
            }
            qwertyKeyListener?.onReleasedQWERTYKey(
                qwertyKey = key,
                tap = outChar,
                variations = variations
            )
        }
    }

    private fun emitQwertySpatialTouch(touchX: Float, touchY: Float, committedChar: Char) {
        val listener = spatialTouchListener ?: return
        val centers = ArrayList<Triple<Char, Float, Float>>(32)
        var widthSum = 0f
        var widthCount = 0
        val tempRect = Rect()
        for ((btn, qKey) in qwertyButtonMap) {
            if (btn.visibility != View.VISIBLE || btn.width <= 0 || btn.height <= 0) continue
            val ch = getVariationInfo(qKey)?.tap?.lowercaseChar() ?: continue
            if (ch !in 'a'..'z') continue
            tempRect.set(0, 0, btn.width, btn.height)
            runCatching { offsetDescendantRectToMyCoords(btn, tempRect) }.onFailure { continue }
            centers.add(Triple(ch, tempRect.exactCenterX(), tempRect.exactCenterY()))
            widthSum += btn.width.toFloat()
            widthCount++
        }
        if (centers.isEmpty()) return
        val avgWidth = if (widthCount > 0) widthSum / widthCount else 96f
        listener.invoke(
            SpatialTouchEstimator.estimateQwerty2D(
                touchX = touchX,
                touchY = touchY,
                keyCenters = centers,
                avgKeyWidth = avgWidth,
                committedChar = committedChar,
            )
        )
    }

    private fun getVariationInfo(key: QWERTYKey): VariationInfo? {
        val info: QWERTYKeyInfo = when (qwertyMode.value) {
            QWERTYMode.Default -> if (romajiModeState.value) {
                if (isNumberKeysShow) qwertyKeyMap.getKeyInfoDefaultJPWithNumberRow(key)
                else qwertyKeyMap.getKeyInfoDefaultJP(key)
            } else {
                if (isNumberKeysShow) qwertyKeyMap.getKeyInfoDefaultWithNumberRow(key)
                else qwertyKeyMap.getKeyInfoDefault(key)
            }

            QWERTYMode.Number -> {
                if (romajiModeState.value) qwertyKeyMap.getKeyInfoNumberJP(key)
                else qwertyKeyMap.getKeyInfoNumber(key)
            }

            QWERTYMode.Symbol -> {
                if (romajiModeState.value) qwertyKeyMap.getKeyInfoSymbolJP(key)
                else qwertyKeyMap.getKeyInfoSymbol(key)
            }
        }
        return if (info is QWERTYKeyInfo.QWERTYVariation) {
            VariationInfo(
                tap = info.tap,
                cap = info.capChar,
                variations = if (capsLockState.value.shiftOn || capsLockState.value.capsLockOn) info.capVariations else info.variations,
                capVariations = info.capVariations
            )
        } else {
            null
        }
    }

    private fun onShiftDoubleTapped() {
        if (qwertyMode.value == QWERTYMode.Default) {
            enableCapsLock()
            // The second tap enables Caps Lock on ACTION_DOWN and its ACTION_UP is
            // intentionally suppressed. Notify the input side here so it can keep
            // Caps Lock across a committed composition.
            notifyQwertyShiftStateChanged()
        }
    }

    private fun scheduleLongPressForPointer(pointerId: Int, view: View) {
        cancelLongPressForPointer(pointerId)
        val activeTouchScope = touchScope ?: createViewScope().also { touchScope = it }
        val job = activeTouchScope.launch {
            delay(longPressTimeout)
            val currentView = pointerButtonMap[pointerId]
            if (currentView == view) {
                val qwertyKey = mappedKey(view) ?: QWERTYKey.QWERTYKeyNotSelect
                val info = getVariationInfo(qwertyKey)
                val hasVariations = info != null && !info.variations.isNullOrEmpty()
                val isSpecialLongPressKey = qwertyKey in longPressEnabledKeys
                if (hasVariations) {
                    if (independentMultiTouchForCurrentGesture && variationPopup?.isShowing == true) return@launch
                    clearPendingQwertyGlideCandidateForLongPress(pointerId)
                    qwertyKeyListener?.onLongPressQWERTYKey(qwertyKey)
                    if (independentMultiTouchForCurrentGesture && pointerButtonMap[pointerId] !== view) return@launch
                    info?.variations?.let { showVariationPopup(view, it) }
                    longPressedPointerId = pointerId
                    dismissKeyPreview(pointerId = pointerId)
                } else if (isSpecialLongPressKey) {
                    clearPendingQwertyGlideCandidateForLongPress(pointerId)
                    qwertyKeyListener?.onLongPressQWERTYKey(qwertyKey)
                    if (!independentMultiTouchForCurrentGesture || pointerButtonMap[pointerId] === view) {
                        lockedPointerId = pointerId
                        if (independentMultiTouchForCurrentGesture) independentlyLockedPointers.add(pointerId)
                    }
                }
            }
        }
        longPressJobs.put(pointerId, job)
    }

    private fun showVariationPopup(anchorView: View, variations: List<Char>) {
        dismissVariationPopup()
        val context = this.context
        val skin = KeyboardSkinRegistry.find(keyboardSkinId.popupSkinId)
        variationPopupView = VariationsPopupView(context).apply {
            applyPopupViewStyle(if (skin != null) variationPopupStyle.copy(skinId = keyboardSkinId) else variationPopupStyle)
            setChars(variations)
            setKeyboardFont(keyboardFontSnapshot)
        }
        when (themeMode) {
            "custom" -> {
                variationPopupView?.setNeumorphicColors(
                    bgColor = customSpecialKeyColor,
                    selectedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                    textColor = customSpecialKeyTextColor
                )
            }

            else -> {

            }
        }
        val maxColumns = 3
        val scale = variationPopupStyle.sizeScalePercent.coerceIn(50, 200) / 100f
        val itemSize = (100 * scale).toInt().coerceAtLeast(1)
        val cols = if (variations.size < maxColumns) variations.size else maxColumns
        val rows = kotlin.math.ceil(variations.size.toFloat() / maxColumns).toInt()
        val popupWidth = itemSize * cols
        val popupHeight = ((150 * rows) * scale).toInt().coerceAtLeast(1)
        val popup = PopupWindow(variationPopupView, popupWidth, popupHeight, false).apply {
            isTouchable = false
            disableAnimations()
        }
        val xOffset = if (cols == 1) {
            (-(popupWidth / 2) + (anchorView.width / 2))
        } else {
            (anchorView.width / 2) - (popupWidth / 2)
        }
        val yOffset = -anchorView.height - popupHeight
        if (skin != null) {
            popup.elevation = 0f
            popup.animationStyle = 0
            skin.showPopup(requireNotNull(variationPopupView))
        }
        popup.showAsDropDown(anchorView, xOffset, yOffset)
        this.variationPopup = popup
    }

    private fun dismissVariationPopup(defer: Boolean = false) {
        val popup = variationPopup
        variationPopup = null
        dismissPopup(popup, defer)
        variationPopupView = null
        longPressedPointerId = null
    }

    fun applyPopupViewStyleSet(styleSet: QwertyPopupViewStyleSet) {
        keyPreviewPopupStyle = styleSet.keyPreview.clamped()
        invalidateKeyPreviewPool()
        variationPopupStyle = styleSet.variation.clamped()
        variationPopupView?.applyPopupViewStyle(variationPopupStyle)
    }

    private fun cancelLongPressForPointer(pointerId: Int) {
        longPressJobs[pointerId]?.let { job ->
            job.cancel()
            longPressJobs.remove(pointerId)
        }
    }

    private fun toggleShift() {
        _capsLockState.update { it.copy(shiftOn = !it.shiftOn, capsLockOn = it.capsLockOn) }
    }

    private fun disableShift() {
        _capsLockState.update { it.copy(shiftOn = false, capsLockOn = it.capsLockOn) }
    }

    private fun enableCapsLock() {
        _capsLockState.update { it.copy(capsLockOn = true, shiftOn = false) }
    }

    private fun clearShiftCaps(notifyListener: Boolean = false) {
        _capsLockState.value = CapsLockState()
        if (notifyListener) {
            notifyQwertyShiftStateChanged()
        }
    }

    fun getRomajiMode(): Boolean {
        return romajiModeState.value
    }

    fun setRomajiMode(state: Boolean) {
        Log.d("QWERTY Keyboard Debug", "romaji: [$state]")
        if (state) cancelQwertyGlideCandidate(notify = glideStarted)
        _romajiModeState.update { state }
    }

    fun setDeleteScrubberListener(listener: DeleteScrubberListener?) {
        deleteScrubberController.listener = listener
    }

    fun isDeleteScrubberMode(): Boolean = deleteScrubberController.isActive

    fun updateDeleteScrubberMaxCount(maxCount: Int) {
        deleteScrubberController.updateMaxDeletableCount(maxCount)
    }

    fun enterDeleteScrubberMode(): Boolean {
        if (isCursorMode || isDeleteScrubberMode()) return false
        val pointerId = (0 until pointerButtonMap.size()).map { pointerButtonMap.keyAt(it) }
            .firstOrNull { pointerButtonMap[it] === binding.keyDelete }
            ?: return false
        val initialX = lastPointerLocalX.get(pointerId)
            ?: pointerStartCoords[pointerId]?.first
            ?: (binding.keyDelete.left + binding.keyDelete.width * 0.5f)
        dismissKeyPreview(defer = false)
        dismissVariationPopup(defer = false)
        if (independentMultiTouchForCurrentGesture) {
            (0 until pointerButtonMap.size()).map { pointerButtonMap.keyAt(it) }
                .filter { it != pointerId }.forEach { pid ->
                    notifyQwertyTouchCanceledForPointer(pid, KeyTouchCancelReason.PointerInterrupted)
                    pointerButtonMap[pid]?.isPressed = false
                    cancelLongPressForPointer(pid)
                    pointerButtonMap.remove(pid)
                    pointerStartCoords.remove(pid)
                    suppressedPointerIds.add(pid)
                }
        }
        cancelLongPressForPointer(pointerId)
        val siblings = qwertyButtonMap.keys.toList()
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val colors = DeleteScrubberThemeColors.resolveDefault(
            context = context,
            isDark = isDark,
            trackBaseColor = if (themeMode == "custom") customSpecialKeyColor else null,
        )
        val started = deleteScrubberController.start(
            host = this,
            deleteKeyView = binding.keyDelete,
            siblingCandidates = siblings,
            initialPointerX = initialX,
            colors = colors,
        )
        if (started) {
            deleteScrubberPointerId = pointerId
            binding.keyDelete.isPressed = false
            invalidate()
        }
        return started
    }

    fun cancelDeleteScrubberMode() {
        deleteScrubberPointerId = null
        deleteScrubberController.cancel(notifyListener = true)
    }

    private fun handleDeleteScrubberTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = deleteScrubberPointerId?.let(event::findPointerIndex)?.takeIf { it >= 0 } ?: 0
                deleteScrubberController.onPointerMove(event.getX(index))
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    deleteScrubberPointerId != null &&
                    liftedId != deleteScrubberPointerId
                ) {
                    return true
                }
                deleteScrubberPointerId = null
                deleteScrubberController.onPointerUp(event)
                clearAllPressed(clearSuppressedPointers = false)
                lastPointerLocalX.clear()
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    for (index in 0 until event.pointerCount) {
                        if (index != event.actionIndex) suppressedPointerIds.add(event.getPointerId(index))
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                notifyQwertyTouchCanceledForActivePointers(KeyTouchCancelReason.ActionCancel)
                cancelDeleteScrubberMode()
                clearAllPressed()
                lastPointerLocalX.clear()
            }
        }
        return true
    }

    fun setCursorMode(enabled: Boolean) {
        isCursorMode = enabled
        if (enabled) {
            cursorPointerId = (0 until pointerButtonMap.size()).map { pointerButtonMap.keyAt(it) }
                .firstOrNull { pointerButtonMap[it]?.let(::isSpaceKey) == true }
            cursorPointerId?.let { pointerStartCoords[it] }?.let { position ->
                cursorInitialX = position.first
                cursorInitialY = position.second
            }
            if (independentMultiTouchForCurrentGesture) {
                (0 until pointerButtonMap.size()).map { pointerButtonMap.keyAt(it) }
                    .filter { it != cursorPointerId }.forEach { pid ->
                        notifyQwertyTouchCanceledForPointer(pid, KeyTouchCancelReason.PointerInterrupted)
                        pointerButtonMap[pid]?.isPressed = false
                        cancelLongPressForPointer(pid)
                        pointerButtonMap.remove(pid)
                        pointerStartCoords.remove(pid)
                        suppressedPointerIds.add(pid)
                    }
            }
            setKeysForCursorMoveMode()
        } else {
            cursorPointerId = null
            applyContentForMode(qwertyMode.value)
            binding.keySpace.text = spaceKeyLabelForMode(_romajiModeState.value)
        }
    }

    private fun setKeysForCursorMoveMode() {
        binding.apply {
            listOf(
                keyQ, keyW, keyE, keyR, keyT, keyY, keyU, keyI, keyO, keyP,
                keyA, keyS, keyD, keyF, keyG, keyH, keyJ, keyK, keyL,
                keyZ, keyX, keyC, keyV, keyB, keyN, keyM, keyAtMark, keySpace
            ).forEach { it.text = "" }
        }
    }

    fun setSpecialKeyVisibility(
        showCursors: Boolean,
        showSwitchKey: Boolean,
        showKutouten: Boolean,
        showEmojiKey: Boolean = false
    ) {
        binding.cursorLeft.isVisible = showCursors
        binding.cursorRight.isVisible = showCursors
        binding.keySwitchDefault.isVisible = showSwitchKey
        binding.keyEmoji.isVisible = showEmojiKey
        binding.keyKuten.isVisible = showKutouten
        binding.keyTouten.isVisible = showKutouten
    }

    fun setRomajiEnglishSwitchKeyVisibility(showRomajiEnglishKey: Boolean) {
        binding.switchRomajiEnglish.isVisible = showRomajiEnglishKey
    }

    fun setRomajiEnglishSwitchKeyTextWithStyle(showRomajiEnglishKey: Boolean) {
        binding.switchRomajiEnglish.text = qwertyRomajiEnglishSwitchLabel(showRomajiEnglishKey)
    }

    /**
     * @param excludeNumber trueの場合 "あa"、falseの場合 "あa1" を表示
     */
    fun setNumberSwitchKeyTextStyle(excludeNumber: Boolean) {
        // booleanによってテキストを切り替え
        val text = if (excludeNumber) "あa" else "あa1"
        val spannableString = SpannableString(text)

        // 1文字目 "あ" (共通)
        spannableString.setSpan(
            StyleSpan(Typeface.NORMAL),
            0,
            1,
            Spannable.SPAN_INCLUSIVE_EXCLUSIVE
        )

        // 2文字目 "a" (共通)
        spannableString.setSpan(StyleSpan(Typeface.BOLD), 1, 2, Spannable.SPAN_INCLUSIVE_EXCLUSIVE)
        spannableString.setSpan(RelativeSizeSpan(1.5f), 1, 2, Spannable.SPAN_INCLUSIVE_EXCLUSIVE)

        // 3文字目 "1" (falseの場合のみ存在するので、範囲チェックを行う)
        if (!excludeNumber) {
            spannableString.setSpan(
                StyleSpan(Typeface.NORMAL),
                2,
                3,
                Spannable.SPAN_INCLUSIVE_EXCLUSIVE
            )
        }

        binding.switchNumberLayout.text = spannableString
    }

    fun updateNumberKeyState(state: Boolean) {
        this.isNumberKeysShow = state
        displayOrHideNumberKeys(state)
        // Ensure topRightChars update correctly when number row toggles
        updateTopRightCharsForDefaultMode()
        updateNumberKeyFlickGuides()
    }

    private fun updateNumberKeyFlickGuides() {
        qwertyButtonMap.forEach { (view, key) ->
            if (view !is QWERTYButton || !QwertyNumberKeyFlickConfig.isQwertyNumberKey(key)) {
                return@forEach
            }
            view.topRightChar = if (isNumberKeysShow && enableFlickUpDetection) {
                QwertyNumberKeyFlickConfig.charForKeyWhenEnabled(
                    key = key,
                    chars = numberKeyFlickUpChars,
                    isNumberKeysShown = isNumberKeysShow,
                    isFlickEnabled = enableFlickUpDetection
                )
            } else {
                null
            }
            view.bottomRightChar = if (isNumberKeysShow && enableFlickDownDetection) {
                QwertyNumberKeyFlickConfig.charForKeyWhenEnabled(
                    key = key,
                    chars = numberKeyFlickDownChars,
                    isNumberKeysShown = isNumberKeysShow,
                    isFlickEnabled = enableFlickDownDetection
                )
            } else {
                null
            }
        }
    }

    fun updateSwitchRomajiEnglishState(state: Boolean) {
        binding.switchRomajiEnglish.isVisible = state
    }

    fun updateSymbolKeymapState(state: Boolean) {
        this.isSymbolKeymapShow = state
        updateTopRightCharsForDefaultMode()
    }

    private fun displayOrHideNumberKeys(state: Boolean) {
        val constraintSet = ConstraintSet()
        constraintSet.clone(this)
        val qRowKeys = listOf(
            binding.keyQ, binding.keyW, binding.keyE, binding.keyR, binding.keyT,
            binding.keyY, binding.keyU, binding.keyI, binding.keyO, binding.keyP
        )
        val numberKeys = listOf(
            binding.key1, binding.key2, binding.key3, binding.key4, binding.key5,
            binding.key6, binding.key7, binding.key8, binding.key9, binding.key0
        )

        if (state && isNumberKeysShow) {
            numberKeys.forEach { it.isVisible = true }
            constraintSet.setGuidelinePercent(R.id.guideline_number_row, 0.20f)
            constraintSet.setGuidelinePercent(R.id.guideline_q_row, 0.40f)
            constraintSet.setGuidelinePercent(R.id.guideline_a_row, 0.60f)
            constraintSet.setGuidelinePercent(R.id.guideline_z_row, 0.80f)
            qRowKeys.forEach { key ->
                constraintSet.connect(
                    key.id,
                    ConstraintLayout.LayoutParams.TOP,
                    R.id.guideline_number_row,
                    ConstraintLayout.LayoutParams.BOTTOM
                )
            }
        } else {
            numberKeys.forEach { it.isVisible = false }
            constraintSet.setGuidelinePercent(R.id.guideline_number_row, 0.0f)
            constraintSet.setGuidelinePercent(R.id.guideline_q_row, 0.25f)
            constraintSet.setGuidelinePercent(R.id.guideline_a_row, 0.50f)
            constraintSet.setGuidelinePercent(R.id.guideline_z_row, 0.75f)
            qRowKeys.forEach { key ->
                constraintSet.connect(
                    key.id,
                    ConstraintLayout.LayoutParams.TOP,
                    ConstraintLayout.LayoutParams.PARENT_ID,
                    ConstraintLayout.LayoutParams.TOP
                )
            }
        }
        constraintSet.applyTo(this)
    }

    fun setSwitchNumberLayoutKeyVisibility(state: Boolean) {
        binding.switchNumberLayout.isVisible = state
    }

    fun setDefaultView() {
        _qwertyMode.update { QWERTYMode.Default }
    }
}

private fun Double.toFloatOrDefault(defaultValue: Float = 0f): Float {
    return if (isNaN()) defaultValue else toFloat()
}
