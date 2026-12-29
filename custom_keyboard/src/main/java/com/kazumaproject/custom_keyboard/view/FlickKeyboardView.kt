package com.kazumaproject.custom_keyboard.view

import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown
import com.kazumaproject.core.ui.extensions.enableUnbufferedPointerDispatch

import com.kazumaproject.custom_keyboard.data.KeyboardLayoutOrigin
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.Space
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.os.HandlerCompat
import com.google.android.material.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyFaceDrawable
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberListener
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberOverlayController
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberThemeColors
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.core.ui.geometry.KeyboardGeometry
import com.kazumaproject.core.ui.geometry.KeyboardGeometryGroup
import com.kazumaproject.core.ui.geometry.KeyboardGeometryItem
import com.kazumaproject.core.ui.geometry.KeyboardViewGeometry
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.data.popup.TfbiFlickStartPositionMode
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.ui.skin.AboveKeyFlickPopup
import com.kazumaproject.core.data.popup.TfbiPopupPresentationMode
import com.kazumaproject.core.domain.extensions.isDarkThemeOn
import com.kazumaproject.core.domain.extensions.setBorder
import com.kazumaproject.core.domain.extensions.setDrawableAlpha
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.flick.DelegatingRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.flick.RuntimeGestureSettingsSource
import com.kazumaproject.custom_keyboard.controller.CenterGuideFlickInputController
import com.kazumaproject.custom_keyboard.controller.CrossFlickInputController
import com.kazumaproject.custom_keyboard.controller.CustomAngleFlickController
import com.kazumaproject.custom_keyboard.controller.CancellableTask
import com.kazumaproject.custom_keyboard.controller.DoubleTapActionDispatcher
import com.kazumaproject.custom_keyboard.controller.FlickLongPressInputController
import com.kazumaproject.custom_keyboard.controller.StandardFlickInputController
import com.kazumaproject.custom_keyboard.controller.TapTaskScheduler
import com.kazumaproject.custom_keyboard.controller.QwertyKeyInputController
import com.kazumaproject.custom_keyboard.data.QwertyKeyConfig
import com.kazumaproject.custom_keyboard.data.QwertyKeyLayer
import com.kazumaproject.core.data.popup.QwertyPopupViewStyleSet
import com.kazumaproject.custom_keyboard.controller.TapLongPressInputController
import com.kazumaproject.custom_keyboard.controller.TfbiStickyFlickController
import com.kazumaproject.custom_keyboard.data.CircularFlickDirection
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.FlickPopupColorTheme
import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyCharacterCase
import com.kazumaproject.custom_keyboard.data.KeyIconResolver
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyTextInputBehavior
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyVisualStyleResolver
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.PETAL_TOGGLE_DIRECTIONS
import com.kazumaproject.custom_keyboard.data.ResolvedSumireSpecialKeyAction
import com.kazumaproject.custom_keyboard.data.SpacerItem
import com.kazumaproject.custom_keyboard.data.SumireSpecialKeyDirection
import com.kazumaproject.custom_keyboard.data.applyTapOverrideDisplayForDynamicSumireSpecialKey
import com.kazumaproject.custom_keyboard.data.buildSumireSpecialKeyDisplayActionMap
import com.kazumaproject.custom_keyboard.data.buildEvenCircularRanges
import com.kazumaproject.custom_keyboard.data.dispatchResolvedSumireSpecialKeyAction
import com.kazumaproject.custom_keyboard.data.dispatchSumireSpecialKeyRuntimeAction
import com.kazumaproject.custom_keyboard.data.effectiveDoubleTapBinding
import com.kazumaproject.custom_keyboard.data.effectiveLongPressAction
import com.kazumaproject.custom_keyboard.data.refreshSumireSpecialKeyTap
import com.kazumaproject.custom_keyboard.data.toCircularFlickKeyMaps
import com.kazumaproject.custom_keyboard.data.toLegacyFlickDirection
import com.kazumaproject.custom_keyboard.data.toSumireSpecialKeyDirectionOrNull
import com.kazumaproject.custom_keyboard.layout.SegmentedBackgroundDrawable
import com.kazumaproject.core.domain.flick.FlickTextPreviewEmitter
import com.kazumaproject.core.domain.flick.FlickTextPreviewListener
import com.kazumaproject.core.domain.flick.FlickTextSelection
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

class FlickKeyboardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : GridLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        for (index in 0 until childCount) {
            KeyboardFontApplicator.applyToKeyboardViews(getChildAt(index), snapshot)
        }
        keyInfos.forEach { info ->
            val button = info.view as? AppCompatImageButton ?: return@forEach
            updateImageButtonMatrix(button, info.keyData)
        }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        KeyboardFontApplicator.applyToKeyboardViews(child, keyboardFontSnapshot)
    }

    interface OnKeyboardActionListener {
        fun onPress(action: KeyAction)
        fun onResolvedText(text: String) { onAction(KeyAction.Text(text), false) }
        fun onAction(action: KeyAction, isFlick: Boolean)
        fun onActionLongPress(action: KeyAction)
        fun onActionUpAfterLongPress(action: KeyAction)
        fun onFlickDirectionChanged(direction: FlickDirection)
        fun onFlickActionLongPress(action: KeyAction)
        fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean)
        fun onLongPressActionCanceled(action: KeyAction) {}

        /** Whether a custom key should commit its default action on release after a hold. */
        fun usesDefaultActionAfterLongPress(action: KeyAction): Boolean = false
        fun onToggleText(keyIdentity: String, values: List<String>) {
            values.firstOrNull()?.let { onAction(KeyAction.Text(it), false) }
        }
    }

    private companion object {
        private const val SPECIAL_KEY_BASE_TEXT_SIZE_SP = 16f
        private const val SPECIAL_ICON_TO_TEXT_RATIO = 1.6f
        private const val INPUT_MODE_SWITCH_ICON_SIZE_MULTIPLIER = 1.65f
        private const val DOUBLE_TAP_MIN_INTERVAL_MILLIS = 40L
    }

    private var listener: OnKeyboardActionListener? = null
    private val flickTextPreviewEmitter = FlickTextPreviewEmitter()
    private var previewKeyData: KeyData? = null
    private var independentMultiTouchForCurrentGesture = false
    private val independentTextPreviews = linkedMapOf<KeyData, FlickTextSelection>()
    private val independentLastCoordinates = mutableMapOf<Int, Pair<Float, Float>>()
    private var lastNonIndependentPointerId: Int? = null
    private var lastNonIndependentTouchX = 0f
    private var lastNonIndependentTouchY = 0f
    private var hasLastNonIndependentTouch = false
    private var hasCursorInitialPoint = false

    private var builtInPopupMapOptions = com.kazumaproject.custom_keyboard.data.PopupMapInputOptions()
    private var customPopupMapOptions = com.kazumaproject.custom_keyboard.data.PopupMapInputOptions()
    private val popupMapOptions get() = if (layoutOrigin == KeyboardLayoutOrigin.BUILT_IN)
        builtInPopupMapOptions else customPopupMapOptions

    @JvmOverloads
    fun setPopupMapOptions(
        value: com.kazumaproject.custom_keyboard.data.PopupMapInputOptions,
        origin: KeyboardLayoutOrigin? = null,
    ) {
        if (origin == null || origin == KeyboardLayoutOrigin.BUILT_IN) builtInPopupMapOptions = value
        if (origin == null || origin == KeyboardLayoutOrigin.CUSTOM) customPopupMapOptions = value
        if (origin == null || origin == layoutOrigin) popupMapControllers.forEach { it.setOptions(popupMapOptions) }
    }
    private val popupMapControllers = mutableListOf<com.kazumaproject.custom_keyboard.controller.PopupMapInputController>()
    private val flickControllers = mutableListOf<CustomAngleFlickController>()
    private val crossFlickControllers = mutableListOf<CrossFlickInputController>()
    private val centerGuideFlickControllers = mutableListOf<CenterGuideFlickInputController>()
    private val standardFlickControllers = mutableListOf<StandardFlickInputController>()
    private val tfbiControllers = mutableListOf<TfbiInputController>()
    private val flickLongPressControllers = mutableListOf<FlickLongPressInputController>()
    private val qwertyControllers = mutableListOf<QwertyKeyInputController>()
    private var showQwertyPreview = true
    private var qwertyPopupStyle = QwertyPopupViewStyleSet(PopupViewStyle(100, 28f), PopupViewStyle(100, 28f))

    fun setQwertyPopupSettings(showPreview: Boolean, style: QwertyPopupViewStyleSet) {
        val normalized = QwertyPopupViewStyleSet(style.keyPreview.clamped(), style.variation.clamped())
        if (showQwertyPreview == showPreview && qwertyPopupStyle == normalized) return
        cancelTrackedTouchState()
        cancelInputControllers()
        showQwertyPreview = showPreview
        qwertyPopupStyle = normalized
        restoreInputControllersIfNeeded()
    }

    private val stickyTfbiControllers = mutableListOf<TfbiStickyFlickController>()
    private val tapLongPressControllers = mutableListOf<TapLongPressInputController>()
    private val doubleTapActionDispatcher = DoubleTapActionDispatcher(
        timeoutMillis = ViewConfiguration.getDoubleTapTimeout().toLong(),
        minimumIntervalMillis = DOUBLE_TAP_MIN_INTERVAL_MILLIS,
        clockMillis = SystemClock::uptimeMillis,
        scheduler = TapTaskScheduler { delayMillis, task ->
            val runnable = Runnable(task)
            postDelayed(runnable, delayMillis)
            CancellableTask { removeCallbacks(runnable) }
        },
        dispatch = { action -> listener?.onAction(action, false) }
    )

    private val aboveKeyFlickPopup = AboveKeyFlickPopup { keyboardFontSnapshot }
    private var showFlickPopup = true
    private var showLongPressPopup = true
    private var popupWindowAnchorProvider: (() -> View?)? = null
    private var tfbiPopupPresentationMode = TfbiPopupPresentationMode.LEGACY_GRID
    private var tfbiFlickStartPositionMode = TfbiFlickStartPositionMode.TOUCH_POINT

    private val hitRect = Rect()
    private var spatialTouchListener: ((SpatialKeyTouch) -> Unit)? = null
    private val spatialPointerDownPos = mutableMapOf<Int, Pair<Float, Float>>()
    private var lastSpatialDeltaX: Float = 0f
    private var lastSpatialDeltaY: Float = 0f

    fun setOnSpatialTouchListener(listener: ((SpatialKeyTouch) -> Unit)?) {
        this.spatialTouchListener = listener
    }

    private fun emitSpatialTouchIfApplicable(keyData: KeyData, action: KeyAction, isLongPress: Boolean) {
        val listener = spatialTouchListener ?: return
        if (isLongPress) return
        val committed = (action as? KeyAction.Text)?.text?.takeIf { it.length == 1 }?.firstOrNull()
            ?: return
        val layout = currentLayout ?: return
        val thresholdPx = resolvedFlickThresholdPx(runtimeGestureSettings.snapshot().flickSensitivity)
        when (keyData.keyType) {
            KeyType.PETAL_FLICK,
            KeyType.STANDARD_FLICK,
            KeyType.CROSS_FLICK,
            KeyType.MIXED_FLICK,
            KeyType.CENTER_GUIDE_FLICK -> {
                val actionMap = keyData.keyId?.let { layout.flickKeyMaps[it] }?.firstOrNull()
                    ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                    ?: return
                fun charFor(vararg dirs: FlickDirection): Char? = dirs.firstNotNullOfOrNull { dir ->
                    (actionMap[dir] as? FlickAction.Input)?.char?.takeIf { it.length == 1 }?.firstOrNull()
                }
                listener(
                    SpatialTouchEstimator.estimateFlick12Key(
                        deltaX = lastSpatialDeltaX,
                        deltaY = lastSpatialDeltaY,
                        thresholdPx = thresholdPx,
                        tapChar = charFor(FlickDirection.TAP),
                        leftChar = charFor(FlickDirection.UP_LEFT_FAR, FlickDirection.UP_LEFT),
                        topChar = charFor(FlickDirection.UP),
                        rightChar = charFor(FlickDirection.UP_RIGHT_FAR, FlickDirection.UP_RIGHT),
                        bottomChar = charFor(FlickDirection.DOWN),
                        committedChar = committed,
                    )
                )
            }
            KeyType.CIRCULAR_FLICK -> {
                val actionMap = keyData.keyId?.let { layout.circularFlickKeyMaps[it] }?.firstOrNull()
                    ?: layout.circularFlickKeyMaps[keyData.label]?.firstOrNull()
                    ?: return
                fun charFor(dir: CircularFlickDirection): Char? =
                    (actionMap[dir] as? FlickAction.Input)?.char?.takeIf { it.length == 1 }?.firstOrNull()
                listener(
                    SpatialTouchEstimator.estimateFlick12Key(
                        deltaX = lastSpatialDeltaX,
                        deltaY = lastSpatialDeltaY,
                        thresholdPx = thresholdPx,
                        tapChar = charFor(CircularFlickDirection.TAP),
                        leftChar = charFor(CircularFlickDirection.SLOT_3),
                        topChar = charFor(CircularFlickDirection.SLOT_0),
                        rightChar = charFor(CircularFlickDirection.SLOT_1),
                        bottomChar = charFor(CircularFlickDirection.SLOT_2),
                        committedChar = committed,
                    )
                )
            }
            else -> Unit
        }
    }
    private var flickSensitivity: Int = 100
    private var longPressTimeout: Long = ViewConfiguration.getLongPressTimeout().toLong()
    private val localRuntimeGestureSettings = MutableRuntimeGestureSettingsSource(
        RuntimeGestureSettings(
            flickSensitivity = flickSensitivity,
            longPressTimeoutMillis = longPressTimeout
        )
    )
    private val runtimeGestureSettings =
        DelegatingRuntimeGestureSettingsSource(localRuntimeGestureSettings)
    private val gestureSessionConfigSource = GestureSessionConfigSource {
        val settings = runtimeGestureSettings.snapshot()
        GestureSessionConfig(
            settingsRevision = settings.revision,
            flickSensitivity = settings.flickSensitivity,
            flickThresholdPx = resolvedFlickThresholdPx(settings.flickSensitivity),
            longPressTimeoutMillis = settings.longPressTimeoutMillis,
            flickThresholdShape = settings.flickThresholdShape,
            flickGestureProfile = settings.flickGestureProfile,
            tfbiDiagonalRecognitionMode = settings.tfbiDiagonalRecognitionMode,
            showFlickPopup = showFlickPopup,
            showLongPressPopup = showLongPressPopup
        )
    }
    private val qwertyGestureSessionConfigSource = GestureSessionConfigSource {
        val settings = runtimeGestureSettings.snapshot()
        val qwerty = settings.qwertyFlickSettings.normalized()
        GestureSessionConfig(
            settingsRevision = settings.revision,
            flickSensitivity = qwerty.sensitivity,
            flickThresholdPx = FlickGestureMath.qwertyThresholdPx(
                sensitivity = qwerty.sensitivity,
                scaledTouchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.coerceAtLeast(1)
            ),
            longPressTimeoutMillis = settings.longPressTimeoutMillis,
            flickThresholdShape = qwerty.thresholdShape,
            flickGestureProfile = qwerty.profile,
            tfbiDiagonalRecognitionMode = settings.tfbiDiagonalRecognitionMode,
            showFlickPopup = showFlickPopup,
            showLongPressPopup = showLongPressPopup
        )
    }
    private var defaultTextSize = 14f
    private var specialKeyTextSizeSp = SPECIAL_KEY_BASE_TEXT_SIZE_SP

    /**
     * 100 = デフォルト
     * 200 = margin 0 に近い最大サイズ
     * 0 に近づくほど margin が増えて小さく見える
     */
    private var keyWidthScalePercent: Int = 100
    private var keyHeightScalePercent: Int = 100

    private var iconScalePercent: Int = 100
    private var isCursorMode: Boolean = false
    private var cursorPointerId: Int? = null
    private var longPressOwnerKeyData: KeyData? = null
    private var cursorInitialX = 0f
    private var cursorInitialY = 0f

    private var liquidGlassEnable: Boolean = false

    private val keyInfos = mutableListOf<KeyInfo>()

    // A key's selected colour is independent of its current action.
    private fun actionForKey(view: View): KeyAction? =
        (viewToDynamicKeyInfo[view] ?: keyInfos.firstOrNull { it.view === view })?.keyData?.action

    fun isEnterKey(view: View): Boolean = KeyVisualStyleResolver.isEnterAction(actionForKey(view))

    fun isDeleteKey(view: View): Boolean = when (actionForKey(view)) {
        KeyAction.Delete, KeyAction.Backspace -> true
        else -> false
    }

    private val dynamicKeyMap = mutableMapOf<String, KeyInfo>()
    private val viewToDynamicKeyInfo = java.util.IdentityHashMap<View, KeyInfo>()
    private val canonicalGuideLabels =
        IdentityHashMap<AutoSizeButton, AutoSizeButton.FlickGuideLabels>()
    private var currentLayout: KeyboardLayout? = null
    private var layoutOrigin = KeyboardLayoutOrigin.CUSTOM

    private fun isUnsupported(key: KeyData): Boolean =
        key.keyType == null

    /** Set before setKeyboard so the same Sumire layout can switch between regular and Fit. */
    var keySurface: FlickKeySurface? = null
        set(value) {
            if (field === value) return
            cancelTrackedTouchState()
            if (field == null || value == null || field?.showFlickGuide != value.showFlickGuide) {
                keyboardRenderRevision++
            }
            field?.release()
            field = value
            requestLayout()
            invalidate()
        }

    // Used only for the built-in Sumire layout. User-defined layouts keep the legacy path.
    private var geometry = KeyboardGeometry()
    private var geometryBaseHeight = 0
    private var geometryHeightListener: ((Int) -> Unit)? = null
    private var lastRequiredGeometryHeight = 0

    fun setSumireGeometry(value: KeyboardGeometry, baseHeightPx: Int = 0, onRequiredHeight: ((Int) -> Unit)? = null) {
        val next = value.copy(splitPercent = 0).normalized()
        if ((geometry.isDefault && next.isDefault) || (geometry == next && geometryBaseHeight == baseHeightPx)) {
            geometry = next
            geometryBaseHeight = baseHeightPx
            geometryHeightListener = onRequiredHeight
            return
        }
        cancelTrackedTouchState()
        if (next.isDefault && !geometry.isDefault) {
            KeyboardViewGeometry.reset(keyInfos.map { KeyboardGeometryItem(it.view, KeyboardGeometryGroup.SINGLE) })
        }
        geometry = next
        geometryBaseHeight = baseHeightPx
        geometryHeightListener = onRequiredHeight
        lastRequiredGeometryHeight = 0
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val requested = MeasureSpec.getSize(heightMeasureSpec)
        if (!geometry.isDefault && geometryBaseHeight > 0 && requested > geometryBaseHeight) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(geometryBaseHeight, MeasureSpec.EXACTLY))
            setMeasuredDimension(measuredWidth, requested)
        } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val base = if (!geometry.isDefault && geometryBaseHeight > 0 && height > geometryBaseHeight) geometryBaseHeight else height
        super.onLayout(changed, left, top, right, top + base)
        keySurface?.let { surface ->
            currentLayout?.let { surface.layout(this, it) }
            return
        }
        if (geometry.isDefault) return
        val items = keyInfos.map { KeyboardGeometryItem(it.view, KeyboardGeometryGroup.SINGLE) }
        val result = KeyboardViewGeometry.apply(this, items, geometry, qwerty = false, baselineHeight = base.toFloat())
        val required = kotlin.math.ceil(result.requiredHeightPx.toDouble()).toInt().coerceAtLeast(base)
        if (required != lastRequiredGeometryHeight) {
            lastRequiredGeometryHeight = required
            post { geometryHeightListener?.invoke(required) }
        }
    }
    private var keyHitTestMode = KeyHitTestMode.KEY_BOUNDS
    val activeKeyHitTestMode: KeyHitTestMode
        get() = keyHitTestMode
    private var controllerRebindPending = false
    private var keyboardRenderRevision: Int = 0
    private var renderedKeyboardRenderRevision: Int = -1
    private var keyCharacterCase: KeyCharacterCase = KeyCharacterCase.AS_DEFINED
    private var ctrlLocked = false
    private var altLocked = false
    private var sumireSpecialKeyActionResolver:
            ((String, String, KeyData, SumireSpecialKeyDirection) -> ResolvedSumireSpecialKeyAction)? =
        null
    private var sumireSpecialKeyLayoutType: String? = null
    private var sumireSpecialKeyInputMode: String? = null

    private data class KeyInfo(
        var view: View,
        var keyData: KeyData,
        var controller: Any? = null,
        val index: Int
    )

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
    private var customAngleAndRange: Map<CircularFlickDirection, Pair<Float, Float>> = emptyMap()
    private var circularViewScale: Float = 1.0f
    private var circularFlickDirectionCount: Int = 4
    private var visibleKeyLabels: Set<String>? = null
    private val deleteScrubberController = DeleteScrubberOverlayController(context)
    private var deleteScrubberPointerId: Int? = null
    private var suppressPointersAfterScrubberUp = false
    private val lastLocalXByPointer = mutableMapOf<Int, Float>()
    private var borderWidth: Int = 1
    private var flickGuideEnabled: Boolean = false
    private val showFlickGuide get() = flickGuideEnabled || keySurface?.showFlickGuide == true
    private var flickGuideAllowsMultiCharacterLabels: Boolean = false
    private var flickGuideTextSizeSp: Float = 9f
    private var flickGuideMaxCodePoints: Int = 1
    private var popupViewStyleSet = FlickPopupViewStyleSet(
        directional = PopupViewStyle(100, 28f),
        cross = PopupViewStyle(100, 18f),
        standard = PopupViewStyle(100, 19f),
        tfbi = PopupViewStyle(100, 20f)
    )

    private data class KeyVisualPalette(
        val usesSpecialSurface: Boolean,
        val baseColor: Int,
        val textColor: Int,
        val highlightColor: Int
    )

    private var keyboardSkinId = KeyboardSkinId.DEFAULT

    init {
        setPadding(0, 0, 0, 0)
        clipToPadding = false
        clipChildren = false
    }

    fun setOnKeyboardActionListener(listener: OnKeyboardActionListener) {
        this.listener = listener
    }

    fun setOnFlickTextPreviewListener(listener: FlickTextPreviewListener?) {
        flickTextPreviewEmitter.listener = listener
    }

    /**
     * Updates text-producing key labels without rebuilding the keyboard or changing canonical
     * [KeyData]. This preserves active gesture recognizers, including the second Shift tap.
     */
    fun setKeyCharacterCase(characterCase: KeyCharacterCase) {
        if (keyCharacterCase == characterCase) return
        keyCharacterCase = characterCase
        keyInfos.forEach(::refreshKeyTextPresentation)
        refreshPopupTextTransformers()
    }

    fun setSumireSpecialKeyActionResolver(
        resolver: ((String, String, KeyData, SumireSpecialKeyDirection) -> ResolvedSumireSpecialKeyAction)?,
        layoutType: String?,
        inputMode: String?
    ) {
        sumireSpecialKeyActionResolver = resolver
        sumireSpecialKeyLayoutType = layoutType
        sumireSpecialKeyInputMode = inputMode
    }

    fun clearSumireSpecialKeyActionResolver() {
        sumireSpecialKeyActionResolver = null
        sumireSpecialKeyLayoutType = null
        sumireSpecialKeyInputMode = null
    }

    fun setKeyPopupVisibility(
        showFlickPopup: Boolean,
        showLongPressPopup: Boolean,
        showFlickPopupAboveKey: Boolean = false,
    ) {
        val aboveKeyEnabled = showFlickPopup && showFlickPopupAboveKey
        if (aboveKeyFlickPopup.isEnabled != aboveKeyEnabled) cancelTrackedTouchState()
        this.showFlickPopup = showFlickPopup
        this.showLongPressPopup = showLongPressPopup
        aboveKeyFlickPopup.isEnabled = aboveKeyEnabled
    }

    fun setPopupWindowAnchorProvider(provider: (() -> View?)?) {
        popupWindowAnchorProvider = provider
        flickControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
        crossFlickControllers.forEach { it.setPopupOverlayHostProvider(provider) }
        centerGuideFlickControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
        standardFlickControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
        tfbiControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
        flickLongPressControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
        stickyTfbiControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
    }

    fun setTfbiPopupPresentationMode(mode: TfbiPopupPresentationMode) {
        tfbiPopupPresentationMode = mode
        tfbiControllers.forEach { it.setPopupPresentationMode(mode) }
        stickyTfbiControllers.forEach { it.setPopupPresentationMode(mode) }
    }

    fun setTfbiFlickStartPositionMode(mode: TfbiFlickStartPositionMode) {
        tfbiFlickStartPositionMode = mode
        tfbiControllers.forEach { it.setTfbiFlickStartPositionMode(mode) }
        stickyTfbiControllers.forEach { it.setTfbiFlickStartPositionMode(mode) }
    }

    fun applyPopupViewStyleSet(styleSet: FlickPopupViewStyleSet) {
        if (popupViewStyleSet.directional.skinId != styleSet.directional.skinId ||
            popupViewStyleSet.cross.skinId != styleSet.cross.skinId ||
            popupViewStyleSet.standard.skinId != styleSet.standard.skinId ||
            popupViewStyleSet.tfbi.skinId != styleSet.tfbi.skinId
        ) {
            cancelTrackedTouchState()
            cancelInputControllers()
        }
        popupViewStyleSet = FlickPopupViewStyleSet(
            directional = styleSet.directional.clamped(),
            cross = styleSet.cross.clamped(),
            standard = styleSet.standard.clamped(),
            tfbi = styleSet.tfbi.clamped()
        )
        crossFlickControllers.forEach {
            it.applyPopupViewStyleSet(popupViewStyleSet.directional, popupViewStyleSet.cross)
        }
        flickControllers.forEach { it.applyCircularPopupStyle() }
        centerGuideFlickControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.tfbi) }
        standardFlickControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.standard) }
        tfbiControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.tfbi) }
        flickLongPressControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.tfbi) }
        stickyTfbiControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.tfbi) }
        popupMapControllers.forEach(::applyFreeFlickPopupStyle)
        restoreInputControllersIfNeeded()
    }

    private fun CustomAngleFlickController.applyCircularPopupStyle() {
        val style = popupViewStyleSet.directional
        applyPopupViewStyle(style)
        if (keyboardSkinId == keyboardSkinId.popupSkinId) return
        val background = style.backgroundColor ?: return
        val text = style.textColor ?: return
        val selected = style.selectionColor ?: background
        setPopupColors(FlickPopupColorTheme(
            segmentColor = background,
            segmentHighlightGradientStartColor = selected,
            segmentHighlightGradientEndColor = selected,
            centerGradientStartColor = background,
            centerGradientEndColor = background,
            centerHighlightGradientStartColor = selected,
            centerHighlightGradientEndColor = selected,
            separatorColor = text,
            textColor = text
        ))
    }

    fun setIndependentMultiTouchEnabled(enabled: Boolean) {
        localRuntimeGestureSettings.update(independentMultiTouchEnabled = enabled)
    }

    fun setFlickSensitivityValue(sensitivity: Int) {
        val normalized = sensitivity.coerceIn(1, 200)
        if (flickSensitivity == normalized) return
        flickSensitivity = normalized
        localRuntimeGestureSettings.update(flickSensitivity = normalized)
    }

    fun setFlickThresholdShape(shape: FlickThresholdShape) {
        localRuntimeGestureSettings.update(flickThresholdShape = shape)
    }

    fun setFlickGestureProfile(profile: FlickGestureProfile) {
        localRuntimeGestureSettings.update(flickGestureProfile = profile)
    }

    /**
     * Binds this surface to the IME-wide runtime source. Existing controllers retain this View's
     * stable [gestureSessionConfigSource], so binding never recreates keys or controllers.
     */
    fun bindRuntimeGestureSettings(source: RuntimeGestureSettingsSource?) {
        runtimeGestureSettings.bind(source)
    }

    private fun resolvedFlickThresholdPx(sensitivity: Int): Float {
        return FlickGestureMath.thresholdPxForSensitivity(
            sensitivity = sensitivity,
            scaledTouchSlopPx = ViewConfiguration.get(context).scaledTouchSlop,
            sensitiveMultiplier = 1.5f,
            normalMultiplier = 3.5f,
            stableMultiplier = 4.25f
        )
    }

    fun setLongPressTimeout(timeoutMillis: Long) {
        val normalized = timeoutMillis.coerceIn(100L, 2000L)
        if (longPressTimeout == normalized) return
        longPressTimeout = normalized
        localRuntimeGestureSettings.update(longPressTimeoutMillis = normalized)
    }

    fun setDefaultTextSize(textSize: Float) {
        this.defaultTextSize = textSize
    }

    fun setFlickGuideEnabled(enabled: Boolean) {
        setFlickGuideEnabled(enabled, allowMultiCharacterLabels = false)
    }

    fun setFlickGuideEnabled(
        enabled: Boolean,
        allowMultiCharacterLabels: Boolean
    ) {
        if (
            flickGuideEnabled == enabled &&
            flickGuideAllowsMultiCharacterLabels == allowMultiCharacterLabels
        ) {
            return
        }
        flickGuideEnabled = enabled
        flickGuideAllowsMultiCharacterLabels = allowMultiCharacterLabels
        rebuildCurrentKeyboard()
    }

    fun setFlickGuideTextSizeSp(sizeSp: Float) {
        val coerced = sizeSp.coerceIn(6f, 16f)
        if (flickGuideTextSizeSp == coerced) return
        flickGuideTextSizeSp = coerced
        if (keyInfos.isNotEmpty()) {
            keyInfos.forEach { info ->
                (info.view as? AutoSizeButton)?.setFlickGuideTextSizeSp(coerced)
            }
        } else {
            rebuildCurrentKeyboard()
        }
    }

    fun setFlickGuideMaxCodePoints(maxCodePoints: Int) {
        val coerced = maxCodePoints.coerceIn(1, 4)
        if (flickGuideMaxCodePoints == coerced) return
        flickGuideMaxCodePoints = coerced
        rebuildCurrentKeyboard()
    }

    fun applyKeySizing(
        keyWidthScalePercent: Int,
        keyHeightScalePercent: Int,
        iconScalePercent: Int,
        textSizeSp: Float,
        specialKeyTextSizeSp: Float
    ) {
        val normalizedWidthScale = keyWidthScalePercent.coerceIn(0, 200)
        val normalizedHeightScale = keyHeightScalePercent.coerceIn(0, 200)
        val normalizedIconScale = iconScalePercent.coerceIn(40, 200)
        val normalizedTextSize = textSizeSp.coerceIn(8f, 32f)
        val normalizedSpecialTextSize = specialKeyTextSizeSp.coerceIn(8f, 32f)
        if (
            this.keyWidthScalePercent == normalizedWidthScale &&
            this.keyHeightScalePercent == normalizedHeightScale &&
            this.iconScalePercent == normalizedIconScale &&
            this.defaultTextSize == normalizedTextSize &&
            this.specialKeyTextSizeSp == normalizedSpecialTextSize
        ) {
            return
        }
        this.keyWidthScalePercent = normalizedWidthScale
        this.keyHeightScalePercent = normalizedHeightScale
        this.iconScalePercent = normalizedIconScale
        this.defaultTextSize = normalizedTextSize
        this.specialKeyTextSizeSp = normalizedSpecialTextSize

        rebuildCurrentKeyboard()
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
        val ownerEntry = motionTargets.entries.firstOrNull { isDeleteKey(it.value.view) }
            ?: return false
        val ownerPointerId = ownerEntry.key
        val deleteView = ownerEntry.value.view
        val initialX = lastLocalXByPointer[ownerPointerId]
            ?: (deleteView.left + deleteView.width * 0.5f)
        motionTargets.values.forEach(::cancelAssignedLongPress)
        crossFlickControllers.forEach { it.dismissAllPopups() }
        cancelTextPreview()
        if (independentMultiTouchForCurrentGesture) {
            motionTargets.toList().filter { it.first != ownerPointerId }.forEach { (id, target) ->
                motionTargets.remove(id)
                val time = pointerDownTime.remove(id) ?: SystemClock.uptimeMillis()
                cancelPointerTarget(target, time)
                target.view.isPressed = false
                independentLastCoordinates.remove(id)
                lastLocalXByPointer.remove(id)
            }
            independentTextPreviews.clear()
        }
        val siblings = dynamicKeyMap.values.map { it.view }
        val colors = DeleteScrubberThemeColors.resolveDefault(
            context = context,
            isDark = isNightMode,
            trackBaseColor = if (themeMode == "custom") customSpecialKeyColor else null,
        )
        val started = deleteScrubberController.start(
            host = this,
            deleteKeyView = deleteView,
            siblingCandidates = siblings,
            initialPointerX = initialX,
            colors = colors,
        )
        if (started) {
            deleteScrubberPointerId = ownerPointerId
            deleteView.isPressed = false
            invalidate()
        }
        return started
    }

    fun cancelDeleteScrubberMode() {
        deleteScrubberPointerId = null
        suppressPointersAfterScrubberUp = false
        deleteScrubberController.cancel(notifyListener = true)
    }

    private fun handleDeleteScrubberTouchEvent(event: MotionEvent): Boolean {
        val trackedId = deleteScrubberPointerId
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val idx = trackedId?.let(event::findPointerIndex)?.takeIf { it >= 0 } ?: 0
                deleteScrubberController.onPointerMove(event.getX(idx))
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    trackedId != null &&
                    liftedId != trackedId
                ) {
                    return true
                }
                deleteScrubberPointerId = null
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    suppressPointersAfterScrubberUp = true
                }
                // Cancel underlying child targets so releasing never triggers a stray delete tap.
                dispatchEndEventToTrackedTargets(event, MotionEvent.ACTION_CANCEL)
                deleteScrubberController.onPointerUp(event)
                crossFlickControllers.forEach { it.dismissAllPopups() }
                clearSpaceKeyPressedState()
                clearMotionTargets()
                independentLastCoordinates.clear()
                independentTextPreviews.clear()
                lastLocalXByPointer.clear()
            }

            MotionEvent.ACTION_CANCEL -> {
                dispatchEndEventToTrackedTargets(event, MotionEvent.ACTION_CANCEL)
                cancelDeleteScrubberMode()
                listener?.onLongPressActionCanceled(KeyAction.Cancel)
                crossFlickControllers.forEach { it.dismissAllPopups() }
                clearSpaceKeyPressedState()
                clearMotionTargets()
                independentLastCoordinates.clear()
                independentTextPreviews.clear()
                lastLocalXByPointer.clear()
            }
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        keySurface?.draw(this, canvas)
        super.dispatchDraw(canvas)
        if (deleteScrubberController.isRendering) {
            deleteScrubberController.draw(canvas)
        }
    }

    fun setCursorMode(enabled: Boolean) {
        isCursorMode = enabled
        if (enabled) {
            motionTargets.values.forEach { target ->
                cancelAssignedLongPress(target)
                if (target.activeAssignedLongPress != null) {
                    finishActiveAssignedLongPress(target, canceled = true)
                }
            }
        }
        if (enabled && independentMultiTouchForCurrentGesture) {
            val ownerView = dynamicKeyMap.values.firstOrNull { it.keyData == longPressOwnerKeyData }?.view
            val owner = motionTargets.entries.firstOrNull { it.value.view === ownerView } ?: motionTargets.entries.firstOrNull()
            cursorPointerId = owner?.key
            hasCursorInitialPoint = false
            owner?.let {
                independentLastCoordinates[it.key]?.let { position -> cursorInitialX = position.first; cursorInitialY = position.second; hasCursorInitialPoint = true }
                motionTargets.toList().filter { target -> target.first != it.key }.forEach { (id, target) ->
                    motionTargets.remove(id)
                    val time = pointerDownTime.remove(id) ?: SystemClock.uptimeMillis()
                    cancelAssignedLongPress(target)
                    if (target.activeAssignedLongPress != null) {
                        finishActiveAssignedLongPress(target, canceled = true)
                    } else {
                        cancelPointerTarget(target, time)
                    }
                    target.view.isPressed = false
                    independentLastCoordinates.remove(id)
                }
                independentTextPreviews.clear()
                cancelTextPreview()
            }
        } else if (enabled) {
            cursorPointerId = lastNonIndependentPointerId
            if (hasLastNonIndependentTouch) {
                cursorInitialX = lastNonIndependentTouchX
                cursorInitialY = lastNonIndependentTouchY
                hasCursorInitialPoint = true
            } else {
                hasCursorInitialPoint = false
            }
        } else {
            cursorPointerId = null
            hasCursorInitialPoint = false
        }
    }

    fun setAngleAndRange(
        range: Map<CircularFlickDirection, Pair<Float, Float>>,
        circularPopViewScale: Float
    ) {
        this.customAngleAndRange = range
        this.circularViewScale = circularPopViewScale
    }

    fun setCircularFlickOptions(directionCount: Int) {
        circularFlickDirectionCount = directionCount.coerceIn(4, 7)
    }


    fun setVisibleKeyLabels(labels: Set<String>?) {
        visibleKeyLabels = labels
        dynamicKeyMap.values.forEach { info ->
            applyVisibleKeyFilter(info.view, info.keyData)
        }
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
        val renderConfigurationChanged =
            this.keyboardSkinId != skinId ||
            this.themeMode != themeMode ||
                this.isNightMode !=
                (currentNightMode == Configuration.UI_MODE_NIGHT_YES) ||
                this.isDynamicColorEnabled != isDynamicColorEnabled ||
                this.customBgColor != customBgColor ||
                this.customKeyColor != customKeyColor ||
                this.customSpecialKeyColor != customSpecialKeyColor ||
                this.customKeyTextColor != customKeyTextColor ||
                this.customSpecialKeyTextColor != customSpecialKeyTextColor ||
                this.liquidGlassEnable != liquidGlassEnable ||
                this.customBorderEnable != customBorderEnable ||
                this.customBorderColor != customBorderColor ||
                this.liquidGlassKeyAlphaEnable != liquidGlassKeyAlphaEnable ||
                this.borderWidth != borderWidth
        this.keyboardSkinId = skinId
        this.themeMode = themeMode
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
        if (renderConfigurationChanged) {
            keyboardRenderRevision += 1
        }

        popupMapControllers.forEach(::applyFreeFlickPopupStyle)
        if (liquidGlassEnable) {
            this.setBackgroundColor(ColorUtils.setAlphaComponent(customBgColor, 0))
        }
    }

    private fun applyFreeFlickPopupStyle(controller: com.kazumaproject.custom_keyboard.controller.PopupMapInputController) {
        val style = popupViewStyleSet.tfbi
        controller.applyPopupViewStyle(
            style.copy(skinId = keyboardSkinId.popupSkinId,
                backgroundColor = style.backgroundColor ?: customKeyColor.takeIf { themeMode == "custom" },
                textColor = style.textColor ?: customKeyTextColor.takeIf { themeMode == "custom" }),
            customSpecialKeyColor.takeIf { themeMode == "custom" },
            customBorderColor.takeIf { themeMode == "custom" && customBorderEnable })
    }

    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    private fun resolveKeyVisualPalette(keyData: KeyData): KeyVisualPalette {
        val skin = KeyboardSkinRegistry.find(keyboardSkinId)
        if (skin != null) {
            val palette = skin.palette
            when (skinKeyRole(keyData)) {
                SkinKeyRole.SPACE -> return KeyVisualPalette(false, palette.spaceKey, palette.spaceText, palette.pressed)
                SkinKeyRole.ACTION -> return KeyVisualPalette(true, palette.actionKey, palette.actionText, palette.pressed)
                else -> Unit
            }
        }
        val usesSpecialSurface = KeyVisualStyleResolver.usesSpecialSurface(keyData)
        return if (usesSpecialSurface) {
            KeyVisualPalette(
                usesSpecialSurface = true,
                baseColor = customSpecialKeyColor,
                textColor = customSpecialKeyTextColor,
                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: manipulateColor(customSpecialKeyColor, 1.2f)
            )
        } else {
            KeyVisualPalette(
                usesSpecialSurface = false,
                baseColor = customKeyColor,
                textColor = customKeyTextColor,
                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: customSpecialKeyColor
            )
        }
    }

    private fun skinKeyRole(keyData: KeyData): SkinKeyRole =
        KeyVisualStyleResolver.resolveSkinKeyRole(
            keyData,
            useModifierSurfaceForSpecialSpaceKeys = keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC,
            useActionSurface = KeyboardSkinRegistry.find(keyboardSkinId)?.hasActionKey == true
        )

    private fun defaultKeyBackgroundDrawable(keyData: KeyData, isDarkTheme: Boolean): Drawable? {
        val drawableResId = when {
            resolveKeyVisualPalette(keyData).usesSpecialSurface -> {
                if (isDarkTheme) {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material
                } else {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material_light
                }
            }

            keyData.keyType != KeyType.STANDARD_FLICK -> {
                if (isDarkTheme) {
                    com.kazumaproject.core.R.drawable.ten_keys_center_bg_material
                } else {
                    com.kazumaproject.core.R.drawable.ten_keys_center_bg_material_light
                }
            }

            else -> return null
        }
        return ContextCompat.getDrawable(context, drawableResId)
    }

    /** Nearest-key input is opt-in; omitting the mode restores legacy bounds-only behavior. */
    @JvmOverloads
    @SuppressLint("ClickableViewAccessibility")
    fun setKeyboard(
        layout: KeyboardLayout,
        hitTestMode: KeyHitTestMode = KeyHitTestMode.KEY_BOUNDS,
        origin: KeyboardLayoutOrigin = KeyboardLayoutOrigin.CUSTOM
    ) {
        if (layoutOrigin != origin) {
            cancelTrackedTouchState()
            doubleTapActionDispatcher.cancel()
            layoutOrigin = origin
            popupMapControllers.forEach { it.setOptions(popupMapOptions) }
            keyboardRenderRevision += 1
        }
        setKeyHitTestMode(hitTestMode)
        setKeyboard(layout, forceRebuild = false)
    }

    /** Changes hit testing without rebuilding the current keyboard layout. */
    fun setKeyHitTestMode(hitTestMode: KeyHitTestMode) {
        if (keyHitTestMode != hitTestMode) {
            cancelTrackedTouchState()
            doubleTapActionDispatcher.cancel()
        }
        keyHitTestMode = hitTestMode
    }

    private fun rebuildCurrentKeyboard() {
        currentLayout?.let { setKeyboard(it, forceRebuild = true) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setKeyboard(layout: KeyboardLayout, forceRebuild: Boolean) {
        val expectedChildCount = if (layout.items.isNotEmpty()) {
            layout.items.size
        } else {
            layout.keys.size
        }
        if (
            !forceRebuild &&
            currentLayout == layout &&
            renderedKeyboardRenderRevision == keyboardRenderRevision &&
            childCount == expectedChildCount
        ) {
            Log.d("FlickKeyboardView", "setKeyboard (Reuse Existing Views)")
            cancelTrackedTouchState()
            restoreInputControllersIfNeeded()
            return
        }
        Log.d("FlickKeyboardView", "setKeyboard (Full Rebuild)")

        doubleTapActionDispatcher.cancel()
        cancelDeleteScrubberMode()
        cancelTrackedTouchState()
        listener?.onLongPressActionCanceled(KeyAction.Cancel)

        cancelInputControllers()
        removeAllViews()

        keyInfos.clear()
        dynamicKeyMap.clear()
        viewToDynamicKeyInfo.clear()
        canonicalGuideLabels.clear()
        currentLayout = layout

        columnCount = if (layout.items.isNotEmpty()) layout.columnUnitCount else layout.columnCount
        rowCount = if (layout.items.isNotEmpty()) layout.rowUnitCount else layout.rowCount
        isFocusable = false

        if (layout.items.isNotEmpty()) {
            layout.items.forEach { item ->
                when (item) {
                    is KeyItem -> addKeyItem(item)
                    is SpacerItem -> addSpacerItem(item)
                }
            }
        } else {
            layout.keys.forEach { keyData ->
                addKeyItem(
                    KeyItem(
                        id = keyData.keyId
                            ?: "legacy_${keyData.row}_${keyData.column}_${keyData.label}",
                        keyData = keyData,
                        placement = GridPlacement(
                            rowUnits = keyData.row,
                            columnUnits = keyData.column,
                            rowSpanUnits = keyData.rowSpan,
                            columnSpanUnits = keyData.colSpan
                        )
                    )
                )
            }
        }
        keyInfos.forEach(::refreshModifierKeyPresentation)
        renderedKeyboardRenderRevision = keyboardRenderRevision
        controllerRebindPending = false
    }

    private fun addKeyItem(item: KeyItem) {
        val keyData = KeyIconResolver.withMixedFlickTapIcon(item.keyData, currentLayout)
        val index = childCount
        val keyView = createKeyView(keyData)
        keyView.layoutParams = createLayoutParams(item.placement, keyData)
        val controller = attachKeyBehavior(keyView, keyData)
        applyVisibleKeyFilter(keyView, keyData)

        val info = KeyInfo(keyView, keyData, controller, index)
        keyInfos += info
        keyData.keyId?.let { id ->
            dynamicKeyMap[id] = info
            viewToDynamicKeyInfo[keyView] = info
        }

        addView(keyView)
    }

    private fun applyVisibleKeyFilter(keyView: View, keyData: KeyData) {
        if(keySelection!=null) {
            keyView.visibility=View.VISIBLE
            keyView.isEnabled=keyData.label in selectableLabels
            keyView.alpha=if(keyView.isEnabled) 1f else .4f
            return
        }
        if (isUnsupported(keyData)) {
            keyView.visibility = if (visibleKeyLabels?.contains(keyData.label) != false) View.VISIBLE else View.INVISIBLE
            keyView.isEnabled = false
            keyView.alpha = 0.4f
            keyView.contentDescription = "${keyData.label}: ${context.getString(com.kazumaproject.core.R.string.custom_key_unsupported)}"
            return
        }
        keyView.alpha = 1f
        val labels = visibleKeyLabels ?: run {
            keyView.visibility = View.VISIBLE
            keyView.isEnabled = true
            return
        }
        val isVisible = keyData.label in labels
        keyView.visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
        keyView.isEnabled = isVisible
    }

    private fun addSpacerItem(item: SpacerItem) {
        val spacer = Space(context).apply {
            isClickable = false
            isFocusable = false
            isEnabled = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        spacer.layoutParams = createLayoutParams(item.placement)
        addView(spacer)
    }

    fun updateDynamicKey(keyId: String, stateIndex: Int) {
        val info = dynamicKeyMap[keyId] ?: return
        val states = info.keyData.dynamicStates ?: return
        val newState = states.getOrNull(stateIndex) ?: states.firstOrNull() ?: return

        val dynamicStateKeyData = info.keyData.copy(
            label = newState.label ?: "",
            action = newState.action,
            drawableResId = newState.drawableResId
        )
        val newKeyData = dynamicStateKeyData.applyTapOverrideDisplayForDynamicSumireSpecialKey(
            displayActions = KeyActionMapper.getDisplayActions(context),
            resolve = ::resolveSumireSpecialKeyOverride
        )
        if (info.keyData == newKeyData) return

        val oldView = info.view
        val newViewIsIcon = shouldRenderKeyAsImage(newKeyData)
        val newViewIsText = !newViewIsIcon

        val oldViewIsIcon = oldView is AppCompatImageButton
        val oldViewIsText = !oldViewIsIcon

        val needsNewView = (oldViewIsIcon && newViewIsText) || (oldViewIsText && newViewIsIcon)

        detachKeyBehavior(info.controller)
        (oldView as? AutoSizeButton)?.let(canonicalGuideLabels::remove)

        val newView: View
        if (needsNewView) {
            newView = createKeyView(newKeyData)
            newView.layoutParams = oldView.layoutParams
            removeViewAt(info.index)
            addView(newView, info.index)
        } else {
            Log.d("FlickKeyboardView", "updateDynamicKey: Updating View for $keyId")
            newView = oldView
            updateKeyVisuals(newView, newKeyData)
        }

        val newController = attachKeyBehavior(newView, newKeyData)

        info.view = newView
        info.keyData = newKeyData
        info.controller = newController
        refreshModifierKeyPresentation(info)
    }

    /** Keep modifier state in the IME; the view only renders it and suppresses text previews. */
    fun setSoftwareModifierState(ctrl: Boolean, alt: Boolean) {
        if (ctrlLocked != ctrl || altLocked != alt) cancelTextPreview()
        ctrlLocked = ctrl
        altLocked = alt
        keyInfos.forEach(::refreshModifierKeyPresentation)
    }

    private fun modifierFlickPresentation(flick: FlickAction): FlickAction {
        if (flick !is FlickAction.Action) return flick
        val resource = when (flick.action) {
            KeyAction.CtrlLock -> if (ctrlLocked) com.kazumaproject.core.R.drawable.custom_key_ctrl_locked
                else com.kazumaproject.core.R.drawable.custom_key_ctrl
            KeyAction.AltLock -> if (altLocked) com.kazumaproject.core.R.drawable.custom_key_alt_locked
                else com.kazumaproject.core.R.drawable.custom_key_alt
            else -> return flick
        }
        return flick.copy(drawableResId = resource)
    }

    private fun refreshModifierKeyPresentation(info: KeyInfo) {
        val locked = when (info.keyData.action) {
            KeyAction.CtrlLock -> ctrlLocked
            KeyAction.AltLock -> altLocked
            else -> return
        }
        val button = info.view as? AppCompatImageButton ?: return
        if (KeyIconResolver.hasIconOverride(info.keyData)) {
            KeyIconResolver.setImage(button, info.keyData)
            if (locked) {
                val base = button.drawable
                val badge = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                    context, com.kazumaproject.core.R.drawable.custom_key_modifier_badge
                )?.mutate()
                if (base != null && badge != null) {
                    badge.setTint(resolveKeyVisualPalette(info.keyData).textColor)
                    button.setImageDrawable(android.graphics.drawable.LayerDrawable(arrayOf(base, badge)))
                }
            }
        } else {
            val icon = when (info.keyData.action) {
                KeyAction.CtrlLock -> if (locked) com.kazumaproject.core.R.drawable.custom_key_ctrl_locked
                    else com.kazumaproject.core.R.drawable.custom_key_ctrl
                else -> if (locked) com.kazumaproject.core.R.drawable.custom_key_alt_locked
                    else com.kazumaproject.core.R.drawable.custom_key_alt
            }
            KeyboardFontGlyphDrawable.setImageResource(button, icon, keyboardFontSnapshot)
        }
        applyImageButtonTint(button, info.keyData)
        val label = KeyIconResolver.resolvedLabelForRendering(info.keyData, context)
        button.contentDescription = if (locked) context.getString(
            com.kazumaproject.custom_keyboard.R.string.modifier_locked, label
        ) else label
        updateImageButtonMatrix(button, info.keyData)
    }

    /** Includes tap, flick, circular, double-tap, and active Sumire overrides. */
    fun hasConfiguredAction(action: KeyAction): Boolean {
        val layout = currentLayout ?: return false
        if (layout.keys.any { key ->
                key.action == action || key.doubleTapBinding?.action == action ||
                    key.dynamicStates.orEmpty().any { it.action == action } ||
                    (key.isSpecialKey && SumireSpecialKeyDirection.entries.any { direction ->
                        (resolveSumireSpecialKeyOverride(key, direction) as? ResolvedSumireSpecialKeyAction.Action)?.action == action
                    })
            }) return true
        return layout.flickKeyMaps.values.flatten().any { map ->
            map.values.any { (it as? FlickAction.Action)?.action == action }
        } || layout.circularFlickKeyMaps.values.flatten().any { map ->
            map.values.any { (it as? FlickAction.Action)?.action == action }
        }
    }

    fun hasSumireEnglishShiftKey(): Boolean =
        currentLayout?.keys?.any {
            it.keyId == com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts.SUMIRE_ENGLISH_SHIFT_KEY_ID
        } == true

    fun updateKeyIconByAction(action: KeyAction, @DrawableRes drawableResId: Int) {
        dynamicKeyMap.values
            .filter { it.keyData.action == action }
            .filter { !KeyIconResolver.hasIconOverride(it.keyData) }
            .forEach { info ->
                if (info.view is AppCompatImageButton) {
                    (info.view as AppCompatImageButton).apply {
                        val updatedKeyData = info.keyData.copy(drawableResId = drawableResId)
                        KeyboardFontGlyphDrawable.setImageResource(this, drawableResId, keyboardFontSnapshot)
                        applyImageButtonTint(this, updatedKeyData)
                        updateImageButtonMatrix(this, updatedKeyData)
                    }
                }
            }
    }

    private fun refreshKeyTextPresentation(info: KeyInfo) {
        val button = info.view as? AutoSizeButton ?: return
        val guideLabels = canonicalGuideLabels[button]
        updateKeyVisuals(button, info.keyData)
        applyVisibleKeyFilter(button, info.keyData)
        if (guideLabels != null) {
            applyDisplayedGuideLabels(button, info.keyData, guideLabels)
        }
    }

    private fun refreshPopupTextTransformers() {
        val transform = ::transformInputTextForDisplay
        flickControllers.forEach { it.setInputTextTransform(transform) }
        crossFlickControllers.forEach { it.setInputTextTransform(transform) }
        centerGuideFlickControllers.forEach { it.setInputTextTransform(transform) }
        standardFlickControllers.forEach { it.setInputTextTransform(transform) }
        tfbiControllers.forEach { it.setInputTextTransform(transform) }
        flickLongPressControllers.forEach { it.setInputTextTransform(transform) }
        stickyTfbiControllers.forEach { it.setInputTextTransform(transform) }
    }

    private fun transformInputTextForDisplay(text: String): String =
        keyCharacterCase.transformAsciiLetters(text)

    private fun shouldTransformMainLabel(keyData: KeyData): Boolean {
        if (keyData.action is KeyAction.Text) return true
        return !keyData.isSpecialKey &&
            keyData.keyType != KeyType.NORMAL &&
            keyData.keyType != KeyType.MIXED_FLICK
    }

    /** Standard mode labels use the same text sizing as other special keys. */
    private fun modeSwitchLabelForDisplay(keyData: KeyData): String? {
        if (keyData.keyType == KeyType.MIXED_FLICK ||
            !KeyIconResolver.hasIcon(keyData) || KeyIconResolver.hasIconOverride(keyData)
        ) {
            return null
        }
        return when (keyData.drawableResId) {
            com.kazumaproject.core.R.drawable.input_mode_english_custom -> "ABC"
            com.kazumaproject.core.R.drawable.input_mode_number_select_custom -> "123"
            com.kazumaproject.core.R.drawable.input_mode_japanese_select_custom -> "あいう"
            else -> null
        }
    }

    private fun shouldRenderKeyAsImage(keyData: KeyData): Boolean =
        KeyIconResolver.hasIcon(keyData) && modeSwitchLabelForDisplay(keyData) == null

    private fun keyLabelForDisplay(keyData: KeyData): String {
        if (keyData.keyType == KeyType.QWERTY) {
            return keyData.qwertyConfig?.layer(keyCharacterCase)?.displayLabel ?: keyData.label
        }
        modeSwitchLabelForDisplay(keyData)?.let { return it }
        val canonicalLabel = KeyIconResolver.resolvedLabelForRendering(keyData, context)
        return if (shouldTransformMainLabel(keyData)) {
            transformInputTextForDisplay(canonicalLabel)
        } else {
            canonicalLabel
        }
    }

    private fun transformGuideLabels(
        labels: AutoSizeButton.FlickGuideLabels
    ): AutoSizeButton.FlickGuideLabels = labels.copy(
        tap = transformInputTextForDisplay(labels.tap),
        up = transformInputTextForDisplay(labels.up),
        upRight = transformInputTextForDisplay(labels.upRight),
        right = transformInputTextForDisplay(labels.right),
        downRight = transformInputTextForDisplay(labels.downRight),
        down = transformInputTextForDisplay(labels.down),
        downLeft = transformInputTextForDisplay(labels.downLeft),
        left = transformInputTextForDisplay(labels.left),
        upLeft = transformInputTextForDisplay(labels.upLeft)
    )

    /**
     * 100 = デフォルト margin
     * 200 = margin 0
     * 0   = margin 2倍
     */
    private fun getScaledHorizontalMarginPx(baseMarginDp: Int): Int {
        val percent = keyWidthScalePercent.coerceIn(0, 200)
        val marginFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        val marginDp = baseMarginDp * marginFactor
        return dpToPx(marginDp.roundToInt())
    }

    /**
     * 100 = デフォルト margin
     * 200 = margin 0
     * 0   = margin 2倍
     */
    private fun getScaledVerticalMarginPx(baseMarginDp: Int): Int {
        val percent = keyHeightScalePercent.coerceIn(0, 200)
        val marginFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        val marginDp = baseMarginDp * marginFactor
        return dpToPx(marginDp.roundToInt())
    }

    private fun createLayoutParams(
        placement: GridPlacement,
        keyData: KeyData? = null
    ): LayoutParams {
        return LayoutParams().apply {
            rowSpec = spec(
                placement.rowUnits,
                placement.rowSpanUnits,
                FILL,
                placement.rowSpanUnits.toFloat()
            )
            columnSpec = spec(
                placement.columnUnits,
                placement.columnSpanUnits,
                FILL,
                placement.columnSpanUnits.toFloat()
            )
            width = 0
            height = 0

            if (keyData != null) {
                val baseHorizontalMarginDp: Int
                val baseVerticalMarginDp: Int

                if (keyData.keyType == KeyType.STANDARD_FLICK) {
                    baseHorizontalMarginDp = 6
                    baseVerticalMarginDp = 9
                } else if (keyData.isSpecialKey) {
                    baseHorizontalMarginDp = 3
                    baseVerticalMarginDp = 6
                } else {
                    baseHorizontalMarginDp = 4
                    baseVerticalMarginDp = 6
                }

                setMargins(
                    getScaledHorizontalMarginPx(baseHorizontalMarginDp),
                    getScaledVerticalMarginPx(baseVerticalMarginDp),
                    getScaledHorizontalMarginPx(baseHorizontalMarginDp),
                    getScaledVerticalMarginPx(baseVerticalMarginDp)
                )
            }
        }
    }

    private fun getSpecialKeyTextSizeSp(): Float {
        return specialKeyTextSizeSp.coerceIn(8f, 32f)
    }

    private fun getKeyTextSizeSp(keyData: KeyData): Float {
        return if (keyData.isSpecialKey) {
            getSpecialKeyTextSizeSp()
        } else {
            defaultTextSize
        }
    }

    private fun getSpecialIconTargetSizePx(keyData: KeyData): Float {
        val baseTextSizePx = spToPx(SPECIAL_KEY_BASE_TEXT_SIZE_SP).toFloat()
        val iconScale = iconScalePercent / 100f
        val extraScale = if (shouldUseLargeImageButtonIcon(keyData)) {
            INPUT_MODE_SWITCH_ICON_SIZE_MULTIPLIER
        } else {
            1f
        }
        return baseTextSizePx * SPECIAL_ICON_TO_TEXT_RATIO * iconScale * extraScale
    }

    private fun shouldUseLargeImageButtonIcon(keyData: KeyData): Boolean {
        return when (keyData.action) {
            KeyAction.SwitchToNumberLayout,
            KeyAction.SwitchToEnglishLayout,
            KeyAction.SwitchToKanaLayout -> true

            else -> keyData.label in setOf("SwitchToNumber", "SwitchToEnglish", "SwitchToKana")
        }
    }

    private fun applyImageButtonSizing(button: AppCompatImageButton, keyData: KeyData) {
        button.scaleType = android.widget.ImageView.ScaleType.MATRIX
        button.imageMatrix = Matrix()
        button.setPadding(0, 0, 0, 0)

        button.post {
            updateImageButtonMatrix(button, keyData)
        }
    }

    private fun applyImageButtonTint(button: AppCompatImageButton, keyData: KeyData) {
        val usesThemeTextColor = keyData.keyType == KeyType.MIXED_FLICK ||
            (themeMode == "custom" && keyData.isSpecialKey)
        if (usesThemeTextColor && KeyIconResolver.shouldTintIcon(keyData)) {
            button.setColorFilter(getGuideTextColor(keyData))
        } else {
            button.clearColorFilter()
        }
    }

    private fun updateImageButtonMatrix(button: AppCompatImageButton, keyData: KeyData) {
        val drawable = button.drawable ?: return

        val drawableWidth = drawable.intrinsicWidth.toFloat()
        val drawableHeight = drawable.intrinsicHeight.toFloat()

        if (drawableWidth <= 0f || drawableHeight <= 0f) return

        val availableWidth = (button.width - button.paddingLeft - button.paddingRight).toFloat()
        val availableHeight = (button.height - button.paddingTop - button.paddingBottom).toFloat()

        if (availableWidth <= 0f || availableHeight <= 0f) return

        val customFontTextScale = if (
            keyData.isSpecialKey && drawable is KeyboardFontGlyphDrawable && drawable.usesCustomFont
        ) {
            getSpecialKeyTextSizeSp() / SPECIAL_KEY_BASE_TEXT_SIZE_SP
        } else {
            1f
        }
        val targetContentSizePx = getSpecialIconTargetSizePx(keyData) * customFontTextScale

        val baseScale = minOf(
            targetContentSizePx / drawableWidth,
            targetContentSizePx / drawableHeight
        )

        val maxFitScale = minOf(
            availableWidth / drawableWidth,
            availableHeight / drawableHeight
        )

        val finalScale = minOf(baseScale, maxFitScale)

        val dx = (availableWidth - drawableWidth * finalScale) / 2f + button.paddingLeft
        val dy = (availableHeight - drawableHeight * finalScale) / 2f + button.paddingTop

        val matrix = Matrix().apply {
            postScale(finalScale, finalScale)
            postTranslate(dx, dy)
        }

        button.imageMatrix = matrix
        button.invalidate()
    }

    private fun buildKeyLabelSpannable(label: String, textSizeSp: Float): SpannableString {
        val parts = label.split("\n", limit = 2)
        val primaryText = parts[0]
        val secondaryText = parts.getOrNull(1) ?: ""
        val spannable = SpannableString(label)
        val primarySizePx = spToPx(textSizeSp)
        val secondarySizePx = spToPx((textSizeSp * 0.625f).coerceAtLeast(8f))

        spannable.setSpan(
            AbsoluteSizeSpan(primarySizePx),
            0,
            primaryText.length,
            Spannable.SPAN_INCLUSIVE_INCLUSIVE
        )

        if (secondaryText.isNotEmpty()) {
            spannable.setSpan(
                AbsoluteSizeSpan(secondarySizePx),
                primaryText.length + 1,
                label.length,
                Spannable.SPAN_INCLUSIVE_INCLUSIVE
            )
        }

        return spannable
    }

    private fun applyButtonText(button: AutoSizeButton, keyData: KeyData) {
        val targetTextSizeSp = getKeyTextSizeSp(keyData)
        val label = keyLabelForDisplay(keyData)

        button.maxLines = if (modeSwitchLabelForDisplay(keyData) != null) 1 else Int.MAX_VALUE
        button.setDefaultTextSize(targetTextSizeSp)
        button.setFlickGuideTextSizeSp(flickGuideTextSizeSp)
        button.setFlickGuideLabels(null)
        button.contentDescription = label

        if (label.contains("\n")) {
            button.maxLines = 2
            button.setLineSpacing(0f, 0.9f)
            button.setPadding(0, dpToPx(4), 0, dpToPx(4))
            button.gravity = Gravity.CENTER
            button.text = buildKeyLabelSpannable(label, targetTextSizeSp)
        } else {
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetTextSizeSp)
            button.text = label
            button.gravity = Gravity.CENTER
        }

        button.refreshTextSize()
    }

    private fun extractInputMap(actionMap: Map<FlickDirection, FlickAction>): Map<FlickDirection, String> {
        return actionMap.mapValues { (_, flickAction) ->
            (flickAction as? FlickAction.Input)?.char ?: ""
        }
    }

    private fun extractFlickLongPressMap(
        actionMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>?
    ): Map<TfbiFlickDirection, String> {
        return actionMap.orEmpty().mapNotNull { (direction, innerMap) ->
            innerMap[direction]
                ?.takeIf { it.isNotEmpty() }
                ?.let { output -> direction to output }
        }.toMap()
    }

    private fun textOutputFromAction(action: KeyAction?): String {
        return when (action) {
            is KeyAction.Text -> action.text
            is KeyAction.InputText -> action.text
            else -> ""
        }
    }

    private fun circularActionLabel(action: FlickAction?): String {
        return when (action) {
            is FlickAction.Input -> action.label ?: action.char
            is FlickAction.Action -> action.label ?: when (action.action) {
                KeyAction.ShowEmojiKeyboard -> "絵"
                KeyAction.SwitchToNextIme -> "IME"
                KeyAction.SwitchToKanaLayout -> "かな"
                KeyAction.SwitchToEnglishLayout -> "英"
                KeyAction.SwitchToNumberLayout -> "数"
                else -> ""
            }

            null -> ""
        }
    }

    private fun extractCircularLabelMap(
        actionMap: Map<CircularFlickDirection, FlickAction>
    ): Map<CircularFlickDirection, String> {
        return actionMap.mapValues { (_, flickAction) -> circularActionLabel(flickAction) }
    }

    private fun isCircularMapSwitchAction(action: FlickAction?): Boolean {
        return action is FlickAction.Action &&
                action.action == KeyAction.MoveCustomKeyboardTab &&
                action.label == "⇄"
    }

    private fun getGuideLabels(stringMap: Map<FlickDirection, String>): AutoSizeButton.FlickGuideLabels {
        val tap = sanitizeGuideText(stringMap[FlickDirection.TAP] ?: "") ?: ""
        val left = sanitizeGuideText(
            stringMap[FlickDirection.UP_LEFT_FAR]
                ?: stringMap[FlickDirection.UP_LEFT]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("LEFT") }?.value
                ?: ""
        ) ?: ""
        val right = sanitizeGuideText(
            stringMap[FlickDirection.UP_RIGHT_FAR]
                ?: stringMap[FlickDirection.UP_RIGHT]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("RIGHT") }?.value
                ?: ""
        ) ?: ""
        val down = sanitizeGuideText(
            stringMap[FlickDirection.DOWN]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("DOWN") }?.value
                ?: ""
        ) ?: ""
        val up = sanitizeGuideText(stringMap[FlickDirection.UP] ?: "") ?: ""

        return AutoSizeButton.FlickGuideLabels(
            tap = tap,
            up = up,
            right = right,
            down = down,
            left = left
        )
    }

    private fun getCircularGuideLabels(
        stringMap: Map<CircularFlickDirection, String>
    ): AutoSizeButton.FlickGuideLabels {
        val tap = sanitizeGuideText(stringMap[CircularFlickDirection.TAP] ?: "") ?: ""
        val up = sanitizeGuideText(stringMap[CircularFlickDirection.SLOT_0] ?: "") ?: ""
        val right = sanitizeGuideText(stringMap[CircularFlickDirection.SLOT_1] ?: "") ?: ""
        val down = sanitizeGuideText(stringMap[CircularFlickDirection.SLOT_2] ?: "") ?: ""
        val left = sanitizeGuideText(stringMap[CircularFlickDirection.SLOT_3] ?: "") ?: ""
        return AutoSizeButton.FlickGuideLabels(
            tap = tap,
            up = up,
            right = right,
            down = down,
            left = left
        )
    }

    private fun sanitizeGuideText(value: String): String? {
        return FlickGuideLabelMapper.sanitizeGuideText(value, flickGuideMaxCodePoints)
    }

    private fun getGuideTextColor(keyData: KeyData): Int {
        return when (themeMode) {
            "custom" -> resolveKeyVisualPalette(keyData).textColor

            else -> context.getColorFromAttr(R.attr.colorOnSurface)
        }
    }

    private fun applyGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        stringMap: Map<FlickDirection, String>
    ) {
        applyResolvedGuideLabels(button, keyData, getGuideLabels(stringMap))
    }

    private fun applyCircularGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        stringMap: Map<CircularFlickDirection, String>
    ) {
        applyResolvedGuideLabels(button, keyData, getCircularGuideLabels(stringMap))
    }

    private fun applyTwoStepGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        twoStepMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>
    ) {
        applyResolvedGuideLabels(
            button,
            keyData,
            FlickGuideLabelMapper.buildTwoStepRootGuideLabels(
                twoStepMap,
                flickGuideMaxCodePoints
            )
        )
    }



    private fun applyResolvedGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        labels: AutoSizeButton.FlickGuideLabels
    ) {
        val singleCharacterLabel = isSingleGuideCharacter(keyData.label)
        val eligibleMultiCharacterLabel =
            (flickGuideAllowsMultiCharacterLabels || keyData.popupMapConfig != null) && !keyData.isSpecialKey
        if (
            !showFlickGuide ||
            (!singleCharacterLabel && !eligibleMultiCharacterLabel) ||
            !labels.hasVisibleGuides()
        ) {
            canonicalGuideLabels.remove(button)
            button.setFlickGuideLabels(null)
            return
        }

        canonicalGuideLabels[button] = labels
        applyDisplayedGuideLabels(button, keyData, labels)
    }

    private fun applyDisplayedGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        canonicalLabels: AutoSizeButton.FlickGuideLabels
    ) {
        val labels = transformGuideLabels(canonicalLabels)
        val singleCharacterLabel = isSingleGuideCharacter(keyData.label)
        val eligibleMultiCharacterLabel =
            flickGuideAllowsMultiCharacterLabels && !keyData.isSpecialKey
        if (!singleCharacterLabel && eligibleMultiCharacterLabel && labels.tap.isNotEmpty()) {
            button.maxLines = 1
            button.setLineSpacing(0f, 1f)
            button.text = labels.tap
            button.refreshTextSize()
        }
        button.setFlickGuideLabels(labels, getGuideTextColor(keyData))
    }

    private fun isSingleGuideCharacter(value: String): Boolean {
        return value.isNotEmpty() && value.codePointCount(0, value.length) == 1
    }

    private fun getScaledHorizontalInsetDp(baseInsetDp: Int): Int {
        val percent = keyWidthScalePercent.coerceIn(0, 200)
        val insetFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        return (baseInsetDp * insetFactor).roundToInt()
    }

    private fun getScaledVerticalInsetDp(baseInsetDp: Int): Int {
        val percent = keyHeightScalePercent.coerceIn(0, 200)
        val insetFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        return (baseInsetDp * insetFactor).roundToInt()
    }

    private fun createKeyView(keyData: KeyData): View {
        val baseInsets = if (keyData.isSpecialKey) {
            listOf(6, 12, 6, 6)
        } else {
            listOf(6, 9, 6, 9)
        }

        val leftInset = getScaledHorizontalInsetDp(baseInsets[0])
        val topInset = getScaledVerticalInsetDp(baseInsets[1])
        val rightInset = getScaledHorizontalInsetDp(baseInsets[2])
        val bottomInset = getScaledVerticalInsetDp(baseInsets[3])

        val isDarkTheme = context.isDarkThemeOn()
        val commonCornerRadius = dpToPx(8).toFloat()
        val visualPalette = resolveKeyVisualPalette(keyData)

        val keyView: View = if (shouldRenderKeyAsImage(keyData) && !isUnsupported(keyData)) {
            AppCompatImageButton(context).apply {
                isFocusable = false
                elevation = 0f
                KeyIconResolver.setImage(this, keyData)
                contentDescription = KeyIconResolver.contentDescriptionForKey(keyData, context)
                scaleType = android.widget.ImageView.ScaleType.MATRIX

                applyImageButtonSizing(this, keyData)

                val originalBg = defaultKeyBackgroundDrawable(keyData, isDarkTheme)

                val insetBg = android.graphics.drawable.InsetDrawable(
                    originalBg,
                    leftInset,
                    topInset,
                    rightInset,
                    bottomInset
                )
                background = insetBg

                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    updateImageButtonMatrix(this, keyData)
                }

                if (keyData.isHiLighted) {
                    isPressed = true
                }

                when (themeMode) {
                    "custom" -> {
                        if (customBorderEnable) {
                            setDrawableSolidColor(visualPalette.baseColor)
                            setBorder(customBorderColor, borderWidth)
                        } else {
                            val neumorphDrawable = getDynamicNeumorphDrawable(
                                baseColor = visualPalette.baseColor,
                                radius = commonCornerRadius,
                                role = skinKeyRole(keyData)
                            )

                            val segmentedDrawable = SegmentedBackgroundDrawable(
                                label = "",
                                baseColor = Color.TRANSPARENT,
                                highlightColor = visualPalette.highlightColor,
                                textColor = visualPalette.textColor,
                                cornerRadius = commonCornerRadius
                            )

                            val layerDrawable =
                                LayerDrawable(arrayOf(neumorphDrawable, segmentedDrawable))
                            val innerInsetHorizontal = dpToPx(getScaledHorizontalInsetDp(2))
                            val innerInsetVertical = dpToPx(getScaledVerticalInsetDp(2))
                            layerDrawable.setLayerInset(
                                1,
                                innerInsetHorizontal,
                                innerInsetVertical,
                                innerInsetHorizontal,
                                innerInsetVertical
                            )
                            background = layerDrawable
                        }
                    }
                }
                applyImageButtonTint(this, keyData)

                if (liquidGlassEnable) {
                    setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
        } else {
            AutoSizeButton(context).apply {
                isFocusable = false
                isAllCaps = false
                elevation = 0f
                minWidth = 0
                minHeight = 0
                minimumWidth = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)

                applyButtonText(this, keyData)
                isPressed = keyData.isHiLighted

                val originalBg: Drawable? = defaultKeyBackgroundDrawable(keyData, isDarkTheme)

                originalBg?.let {
                    val insetBg = android.graphics.drawable.InsetDrawable(
                        it,
                        leftInset,
                        topInset,
                        rightInset,
                        bottomInset
                    )
                    background = insetBg
                }

                when (themeMode) {
                    "custom" -> {
                        if (customBorderEnable) {
                            setDrawableSolidColor(visualPalette.baseColor)
                            setTextColor(visualPalette.textColor)
                            setBorder(customBorderColor, borderWidth)
                        } else {
                            val neumorphDrawable = getDynamicNeumorphDrawable(
                                baseColor = visualPalette.baseColor,
                                radius = commonCornerRadius,
                                role = skinKeyRole(keyData)
                            )

                            val segmentedDrawable = SegmentedBackgroundDrawable(
                                label = "",
                                baseColor = Color.TRANSPARENT,
                                highlightColor = visualPalette.highlightColor,
                                textColor = visualPalette.textColor,
                                cornerRadius = commonCornerRadius
                            )

                            val layerDrawable =
                                LayerDrawable(arrayOf(neumorphDrawable, segmentedDrawable))
                            val inset = dpToPx(2)
                            layerDrawable.setLayerInset(1, inset, inset, inset, inset)

                            background = layerDrawable
                            setTextColor(visualPalette.textColor)
                        }
                    }
                }

                if (liquidGlassEnable) {
                    setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
        }

        if (keySurface != null) {
            keyView.background = null
            keyView.stateListAnimator = null
        }
        return keyView
    }

    private fun getDynamicNeumorphDrawable(baseColor: Int, radius: Float,
            role: com.kazumaproject.core.ui.skin.SkinKeyRole =
                com.kazumaproject.core.ui.skin.SkinKeyRole.CHARACTER): Drawable {
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { return it.keyDrawable(resources, role = role) }
        val highlightColor = manipulateColor(baseColor, 1.2f)
        val shadowColor = manipulateColor(baseColor, 0.8f)

        val offset = dpToPx(4)
        val padding = dpToPx(2)

        val shadowDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(shadowColor)
        }

        val highlightDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(highlightColor)
        }

        val surfaceDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(baseColor)
        }

        val idleLayer = LayerDrawable(arrayOf(shadowDrawable, highlightDrawable, surfaceDrawable))
        idleLayer.setLayerInset(0, offset, offset, 0, 0)
        idleLayer.setLayerInset(1, 0, 0, offset, offset)
        idleLayer.setLayerInset(2, padding, padding, padding, padding)

        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(manipulateColor(baseColor, 0.95f))
        }

        val pressedLayer = LayerDrawable(arrayOf(pressedDrawable))
        pressedLayer.setLayerInset(0, padding, padding, padding, padding)

        val stateList = android.graphics.drawable.StateListDrawable()
        stateList.addState(intArrayOf(android.R.attr.state_pressed), pressedLayer)
        stateList.addState(intArrayOf(), KeyFaceDrawable(idleLayer))

        return stateList
    }

    @SuppressLint("ClickableViewAccessibility")
    private var keySelection: ((String) -> Unit)? = null
    private var selectableLabels: Set<String> = emptySet()
    private var selectedLabel: String? = null
    private var selectionTarget: View? = null

    /** An editor surface: keys can be selected but no input controller is attached. */
    fun setKeySelectionMode(labels: Set<String>, onSelect: (String) -> Unit) {
        cancelTrackedTouchState()
        cancelInputControllers()
        selectableLabels = labels; keySelection = onSelect
        keyInfos.forEach { attachKeyBehavior(it.view,it.keyData); applyVisibleKeyFilter(it.view,it.keyData) }
    }
    fun selectPreviewKey(label: String) {
        selectedLabel = label
        keyInfos.forEach { info ->
            info.view.isSelected = info.keyData.label == label
            info.view.isPressed = info.view.isSelected
        }
    }
    private fun handleSelectionTouch(event: MotionEvent): Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> selectionTarget=findTargetView(event.rawX,event.rawY)?.view
            MotionEvent.ACTION_UP -> {
                val target=selectionTarget
                selectionTarget=null
                if(target!=null && findTargetView(event.rawX,event.rawY)?.view===target) target.performClick()
                selectedLabel?.let(::selectPreviewKey)
            }
            MotionEvent.ACTION_CANCEL -> {selectionTarget=null;selectedLabel?.let(::selectPreviewKey)}
        }
        return true
    }

    private fun attachKeyBehavior(keyView: View, keyData: KeyData): Any? {
        val popupConfig = keyData.popupMapConfig
        if (showFlickGuide && keyView is AutoSizeButton && popupConfig != null && !isUnsupported(keyData)) {
            popupConfig.map(popupConfig.startMapId)?.let { startMap ->
                applyResolvedGuideLabels(
                    keyView,
                    keyData,
                    FlickGuideLabelMapper.buildFreeFlickRootGuideLabels(startMap, flickGuideMaxCodePoints)
                )
            }
        }
        keySelection?.let { select ->
            keyView.setOnTouchListener(null)
            keyView.setOnClickListener { if(keyData.label in selectableLabels) select(keyData.label) }
            keyView.isSelected=keyData.label==selectedLabel
            keyView.isPressed=keyView.isSelected
            return null
        }
        if (isUnsupported(keyData)) return null
        val layout = currentLayout ?: return null
        val aboveKeyPreview = aboveKeyFlickPopup.takeIf {
            layoutOrigin == KeyboardLayoutOrigin.BUILT_IN && !keyData.isSpecialKey
        }

        popupConfig?.let { config ->
            return com.kazumaproject.custom_keyboard.controller.PopupMapInputController(
                config = config,
                windowAnchor = { popupWindowAnchorProvider?.invoke() },
                transform = ::transformInputTextForDisplay,
                onPress = { notifyTextPress(keyData, it) },
                onSelection = { text, flick -> updateTextPreview(keyData, text, flick) },
                onCommit = { text, flick -> dispatchCommittedKeyAction(keyData, KeyAction.Text(text), flick) },
                onCancel = { cancelTextPreview(keyData) },
                options = popupMapOptions,
                gestureConfigSource = gestureSessionConfigSource
            ).also { applyFreeFlickPopupStyle(it); it.attach(keyView); popupMapControllers.add(it) }
        }
        when (keyData.keyType) {
            KeyType.QWERTY -> {
                val config = keyData.qwertyConfig ?: QwertyKeyConfig(QwertyKeyLayer(
                    output = (keyData.action as? KeyAction.Text)?.text ?: keyData.label,
                    label = keyData.label
                ))
                return QwertyKeyInputController(
                    qwertyGestureSessionConfigSource,
                    layerProvider = { config.layer(keyCharacterCase) },
                    styleProvider = { qwertyPopupStyle },
                    fontProvider = { keyboardFontSnapshot },
                    showPreview = { showQwertyPreview },
                    windowAnchorProvider = { popupWindowAnchorProvider?.invoke() },
                    onPress = {
                        cancelTextPreview()
                        listener?.onPress(KeyAction.Text(it))
                    },
                    onCommit = {
                        cancelTextPreview()
                        doubleTapActionDispatcher.interrupt()
                        listener?.onResolvedText(it)
                    }
                ).also { it.attach(keyView); qwertyControllers.add(it) }
            }
            KeyType.CIRCULAR_FLICK -> {
                val circularKeyMapsList =
                    keyData.keyId?.let { layout.circularFlickKeyMaps[it] }
                        ?: layout.circularFlickKeyMaps[keyData.label]
                        ?: (
                                keyData.keyId?.let { layout.flickKeyMaps[it] }
                                    ?: layout.flickKeyMaps[keyData.label]
                                )?.let { mapOf(keyData.label to it).toCircularFlickKeyMaps()[keyData.label] }
                Log.d("FlickKeyboardView KeyType.CIRCULAR_FLICK", "$circularKeyMapsList")
                if (!circularKeyMapsList.isNullOrEmpty()) {
                    val controller = CustomAngleFlickController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        aboveKeyPopup = aboveKeyPreview
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        val secondaryColor =
                            context.getColorFromAttr(R.attr.colorSecondaryContainer)
                        val surfaceContainerLow =
                            context.getColorFromAttr(R.attr.colorSurfaceContainerLow)
                        val surfaceContainerHighest =
                            context.getColorFromAttr(R.attr.colorSurfaceContainerHighest)
                        val textColor =
                            context.getColor(com.kazumaproject.core.R.color.keyboard_icon_color)

                        val dynamicColorTheme = when (themeMode) {
                            "default" -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerLow,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )

                            "custom" -> FlickPopupColorTheme(
                                segmentColor = customSpecialKeyColor,
                                segmentHighlightGradientStartColor = customSpecialKeyColor,
                                segmentHighlightGradientEndColor = customSpecialKeyColor,
                                centerGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                centerHighlightGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerHighlightGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                separatorColor = customSpecialKeyTextColor,
                                textColor = customSpecialKeyTextColor
                            )

                            else -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerLow,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )
                        }

                        setPopupColors(dynamicColorTheme)
                        applyCircularPopupStyle()

                        this.listener = object : CustomAngleFlickController.FlickListener {
                            override fun onPress(action: FlickAction?) {
                                when (action) {
                                    is FlickAction.Input -> notifyTextPress(keyData, action.char)
                                    is FlickAction.Action -> this@FlickKeyboardView.listener?.onPress(
                                        action.action
                                    )

                                    null -> Unit
                                }
                            }

                            override fun onFlick(
                                direction: CircularFlickDirection,
                                action: FlickAction
                            ) {
                                when (action) {
                                    is FlickAction.Input -> {
                                        if (action.char.isNotEmpty()) {
                                            dispatchCommittedKeyAction(
                                                keyData,
                                                KeyAction.Text(action.char),
                                                isFlick = direction != CircularFlickDirection.TAP
                                            )
                                        }
                                    }

                                    is FlickAction.Action -> {
                                        dispatchCommittedKeyAction(
                                            keyData,
                                            action.action,
                                            isFlick = direction != CircularFlickDirection.TAP
                                        )
                                    }
                                }
                            }

                            override fun onStateChanged(
                                view: View,
                                newMap: Map<CircularFlickDirection, FlickAction>
                            ) {
                                if (view is AutoSizeButton) {
                                    applyCircularGuideLabels(
                                        view,
                                        keyData,
                                        extractCircularLabelMap(newMap)
                                    )
                                }
                            }

                            override fun onFlickDirectionChanged(
                                newDirection: CircularFlickDirection
                            ) {
                                this@FlickKeyboardView.listener?.onFlickDirectionChanged(
                                    newDirection.toLegacyFlickDirection()
                                )
                            }

                            override fun onSelectionChanged(
                                action: FlickAction?,
                                isFlick: Boolean
                            ) {
                                updateTextPreview(keyData, textOutputFromFlickAction(action), isFlick)
                            }

                            override fun onCanceled() = cancelTextPreview(keyData)
                        }

                        val mapSwitchLabels = List(circularKeyMapsList.size) { null }
                        val stringMaps = circularKeyMapsList
                        val guideMaps = stringMaps.map { map ->
                            extractCircularLabelMap(map)
                        }

                        if (keyView is AutoSizeButton) {
                            guideMaps.firstOrNull()?.let { firstMap ->
                                applyCircularGuideLabels(keyView, keyData, firstMap)
                            } ?: keyView.setFlickGuideLabels(null)
                        }

                        attach(keyView, stringMaps, mapSwitchLabels)

                        val newCenter = 64f * circularViewScale
                        val newOrbit = 170f * circularViewScale
                        val newTextSize = 55f * circularViewScale
                        setPopupViewSize(
                            orbit = newOrbit,
                            centerRadius = newCenter,
                            textSize = newTextSize
                        )
                    }

                    val ranges = customAngleAndRange.ifEmpty {
                        buildEvenCircularRanges(circularFlickDirectionCount)
                    }.filterKeys {
                        CircularFlickDirection.slots(circularFlickDirectionCount).contains(it)
                    }

                    controller.setFlickRanges(ranges)
                    flickControllers.add(controller)
                    return controller
                }
            }

            KeyType.CROSS_FLICK, KeyType.MIXED_FLICK -> {
                val isMixedFlick = keyData.keyType == KeyType.MIXED_FLICK
                val rawFlickActionMap = if (isMixedFlick) {
                    layout.flickKeyMaps[keyData.keyId ?: keyData.label]?.firstOrNull()
                } else {
                    keyData.keyId?.let { layout.flickKeyMaps[it] }?.firstOrNull()
                        ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                }
                // Sumire 特殊キーで keyId alias を引いた場合、layout 構築時の static な
                // TAP entry が残っている可能性がある。dynamicStates の影響で
                // keyData.action / label / drawableResId は updateDynamicKey で更新されるので、
                // attach 時に必ず現在の keyData.action を TAP に反映させる。
                val flickActionMap = rawFlickActionMap?.refreshSumireSpecialKeyTap(keyData)
                Log.d("FlickKeyboardView KeyType.CROSS_FLICK", "$flickActionMap")
                if (flickActionMap != null) {
                    val displayFlickActionMap =
                        buildSumireSpecialKeyDisplayActionMap(keyData, flickActionMap) { data, direction ->
                            resolveSumireSpecialKeyOverride(data, direction)
                        }
                    val controller = CrossFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupOverlayHostProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        setActionDisplayTransform(::modifierFlickPresentation)
                        applyPopupViewStyleSet(
                            popupViewStyleSet.directional,
                            popupViewStyleSet.cross
                        )
                        this.listener = object : CrossFlickInputController.CrossFlickListener {
                            override fun onPress(action: KeyAction) {
                                onPress(action, FlickDirection.TAP)
                            }

                            override fun onPress(action: KeyAction, direction: FlickDirection) {
                                if (isMixedFlick) {
                                    if (action is KeyAction.Text) notifyTextPress(keyData, action.text)
                                    else this@FlickKeyboardView.listener?.onPress(action)
                                    return
                                }
                                when (
                                    val resolved = resolveSumireSpecialKeyOverride(
                                        keyData,
                                        direction.toSumireSpecialKeyDirectionOrNull()
                                            ?: SumireSpecialKeyDirection.TAP
                                    )
                                ) {
                                    ResolvedSumireSpecialKeyAction.Default ->
                                        this@FlickKeyboardView.listener?.onPress(action)

                                    ResolvedSumireSpecialKeyAction.None -> Unit
                                    is ResolvedSumireSpecialKeyAction.Action ->
                                        this@FlickKeyboardView.listener?.onPress(resolved.action)

                                    is ResolvedSumireSpecialKeyAction.InputText ->
                                        this@FlickKeyboardView.listener?.onPress(
                                            KeyAction.Text(resolved.text)
                                        )
                                }
                            }

                            override fun onFlick(action: KeyAction, isFlick: Boolean) {
                                onFlickCommitted(
                                    fallbackAction = action,
                                    isFlick = isFlick,
                                    direction = if (isFlick) FlickDirection.UP else FlickDirection.TAP
                                )
                            }

                            override fun onFlick(
                                action: KeyAction,
                                isFlick: Boolean,
                                direction: FlickDirection
                            ) {
                                onFlickCommitted(action, isFlick, direction)
                            }

                            override fun onFlickCommitted(
                                fallbackAction: KeyAction?,
                                isFlick: Boolean,
                                direction: FlickDirection
                            ) {
                                if (isMixedFlick) {
                                    if (fallbackAction != null) dispatchCommittedKeyAction(keyData, fallbackAction, isFlick)
                                    else cancelTextPreview(keyData)
                                    return
                                }
                                dispatchSumireSpecialKeyRuntimeAction(
                                    keyData = keyData,
                                    flickDirection = direction,
                                    fallbackAction = fallbackAction,
                                    isFlick = isFlick,
                                    resolve = ::resolveSumireSpecialKeyOverride
                                ) { dispatchedAction, actionIsFlick ->
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        dispatchedAction,
                                        actionIsFlick
                                    )
                                }
                            }

                            override fun onTextSelectionChanged(text: String?, isFlick: Boolean) {
                                if (!isMixedFlick) return
                                val action = text?.takeIf(String::isNotEmpty)?.let { KeyAction.Text(it) }
                                if (action != null && canPreviewText(keyData, action) &&
                                    previewKeyData != keyData && !independentTextPreviews.containsKey(keyData)
                                ) {
                                    beginTextPreview(keyData, FlickTextSelection(action.text, isFlick))
                                } else {
                                    updateTextPreview(keyData, text, isFlick)
                                }
                            }

                            override fun onCanceled() {
                                if (isMixedFlick) cancelTextPreview(keyData)
                            }

                            override fun onFlickLongPress(action: KeyAction) {
                                if (action is KeyAction.Text) return
                                if (isMixedFlick) {
                                    if (action == KeyAction.DoNothing) return
                                    cancelTextPreview(keyData)
                                }
                                doubleTapActionDispatcher.interrupt()
                                if (usesDefaultActionAfterLongPress(action)) return
                                longPressOwnerKeyData = keyData
                                this@FlickKeyboardView.listener?.onFlickActionLongPress(action)
                            }

                            override fun onFlickUpAfterLongPress(
                                action: KeyAction,
                                isFlick: Boolean
                            ) {
                                if (isMixedFlick) {
                                    when (action) {
                                        is KeyAction.Text -> {
                                            dispatchCommittedKeyAction(keyData, action, isFlick, isLongPress = true)
                                            return
                                        }
                                        KeyAction.Cancel, KeyAction.DoNothing -> {
                                            cancelTextPreview(keyData)
                                            return
                                        }
                                        else -> Unit
                                    }
                                }
                                if (action is KeyAction.Text) return
                                if (usesDefaultActionAfterLongPress(action)) {
                                    dispatchNonTapAction(action, isFlick)
                                    return
                                }
                                doubleTapActionDispatcher.interrupt()
                                this@FlickKeyboardView.listener?.onFlickActionUpAfterLongPress(
                                    action, isFlick
                                )
                            }

                            override fun onFlickLongPressCanceled(
                                action: KeyAction,
                                direction: FlickDirection
                            ) {
                                if (action !is KeyAction.Text &&
                                    (!isMixedFlick || action != KeyAction.DoNothing) &&
                                    !usesDefaultActionAfterLongPress(action)
                                ) {
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(
                                        action
                                    )
                                }
                            }
                        }

                        attach(keyView, displayFlickActionMap, previewText = isMixedFlick)
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                FlickPopupColorTheme(
                                    segmentColor = customSpecialKeyColor,
                                    segmentHighlightGradientStartColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    segmentHighlightGradientEndColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    centerGradientStartColor = customSpecialKeyColor,
                                    centerGradientEndColor = customSpecialKeyColor,
                                    centerHighlightGradientStartColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    centerHighlightGradientEndColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    separatorColor = customSpecialKeyTextColor,
                                    textColor = customSpecialKeyTextColor
                                )
                            )
                        }
                    }

                    crossFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.STANDARD_FLICK -> {
                val flickActionMap = layout.flickKeyMaps[keyData.label]?.firstOrNull()
                if (flickActionMap != null && keyView is Button) {
                    val label = keyData.label
                    val isDarkTheme = context.isDarkThemeOn()
                    val targetTextSizeSp = getKeyTextSizeSp(keyData)
                    val primaryTextSizePx = spToPx(targetTextSizeSp).toFloat()
                    val secondaryTextSizePx =
                        spToPx((targetTextSizeSp * 0.625f).coerceAtLeast(8f)).toFloat()

                    val segmentedDrawable: SegmentedBackgroundDrawable

                    if (keySurface != null) {
                        // Standard flick draws its two-line lettering inside the background.
                        segmentedDrawable = SegmentedBackgroundDrawable(
                            label, Color.TRANSPARENT, Color.TRANSPARENT, getGuideTextColor(keyData),
                            cornerRadius = 0f, primaryTextSizePx = primaryTextSizePx,
                            secondaryTextSizePx = secondaryTextSizePx
                        )
                        keyView.background = segmentedDrawable
                        keyView.setTextColor(Color.TRANSPARENT)
                    } else if (themeMode == "custom") {
                        if (customBorderEnable) {
                            keyView.backgroundTintList = null

                            val baseCorner = dpToPx(8).toFloat()
                            val baseWithBorder = GradientDrawable().apply {
                                shape = GradientDrawable.RECTANGLE
                                cornerRadius = baseCorner
                                setColor(customKeyColor)
                                setStroke(borderWidth, customBorderColor)
                            }

                            segmentedDrawable = SegmentedBackgroundDrawable(
                                label = label,
                                baseColor = Color.TRANSPARENT,
                                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: manipulateColor(customKeyColor, 1.2f),
                                textColor = customKeyTextColor,
                                cornerRadius = baseCorner,
                                primaryTextSizePx = primaryTextSizePx,
                                secondaryTextSizePx = secondaryTextSizePx
                            )

                            val layer = LayerDrawable(arrayOf(baseWithBorder, segmentedDrawable))
                            val inset = dpToPx(2)
                            layer.setLayerInset(1, inset, inset, inset, inset)

                            keyView.background = layer
                            keyView.setTextColor(Color.TRANSPARENT)
                        } else {
                            val neumorphDrawable = getDynamicNeumorphDrawable(
                                baseColor = customKeyColor,
                                radius = dpToPx(8).toFloat()
                            )

                            segmentedDrawable = SegmentedBackgroundDrawable(
                                skinFeedback = neumorphDrawable as? com.kazumaproject.core.ui.skin.SkinFlickFeedback,
                                label = label,
                                baseColor = Color.TRANSPARENT,
                                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: manipulateColor(customKeyColor, 1.2f),
                                textColor = customKeyTextColor,
                                cornerRadius = dpToPx(8).toFloat(),
                                primaryTextSizePx = primaryTextSizePx,
                                secondaryTextSizePx = secondaryTextSizePx
                            )

                            val layerDrawable =
                                LayerDrawable(arrayOf(neumorphDrawable, segmentedDrawable))
                            val inset = dpToPx(2)
                            layerDrawable.setLayerInset(1, inset, inset, inset, inset)
                            keyView.background = layerDrawable
                            keyView.setTextColor(Color.TRANSPARENT)
                        }
                    } else {
                        val keyBaseColor =
                            if (isDarkTheme) {
                                context.getColorFromAttr(R.attr.colorSurfaceContainerHighest)
                            } else {
                                context.getColorFromAttr(R.attr.colorSurface)
                            }

                        val keyHighlightColor =
                            context.getColorFromAttr(R.attr.colorSecondaryContainer)
                        val keyTextColor =
                            context.getColorFromAttr(R.attr.colorOnSurface)

                        segmentedDrawable = SegmentedBackgroundDrawable(
                            label = label,
                            baseColor = keyBaseColor,
                            highlightColor = keyHighlightColor,
                            textColor = keyTextColor,
                            cornerRadius = 20f,
                            primaryTextSizePx = primaryTextSizePx,
                            secondaryTextSizePx = secondaryTextSizePx
                        )

                        keyView.background = segmentedDrawable
                        keyView.setTextColor(Color.TRANSPARENT)
                    }

                    if (liquidGlassEnable) {
                        keyView.setDrawableAlpha(liquidGlassKeyAlphaEnable)
                    }

                    val controller = StandardFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        aboveKeyPopup = aboveKeyPreview
                        setConcurrentSkinGuidesProvider { independentMultiTouchForCurrentGesture }
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.standard)
                        this.listener =
                            object : StandardFlickInputController.StandardFlickListener {
                                override fun onPress(character: String) {
                                    notifyTextPress(keyData, character)
                                }

                                override fun onFlick(character: String) {
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        KeyAction.Text(character),
                                        isFlick = true
                                    )
                                }

                                override fun onSelectionChanged(
                                    character: String?,
                                    isFlick: Boolean
                                ) = updateTextPreview(keyData, character, isFlick)

                                override fun onCanceled() = cancelTextPreview(keyData)
                            }

                        val stringMap = extractInputMap(flickActionMap)

                        if (keyView is AutoSizeButton) {
                            applyGuideLabels(keyView, keyData, stringMap)
                        }

                        val secondaryColor =
                            context.getColorFromAttr(R.attr.colorSecondaryContainer)
                        val surfaceContainerLow =
                            context.getColorFromAttr(R.attr.colorSurfaceContainerLow)
                        val surfaceContainerHighest =
                            if (isDarkTheme) {
                                context.getColorFromAttr(R.attr.colorSurfaceContainerHighest)
                            } else {
                                context.getColorFromAttr(R.attr.colorSurface)
                            }
                        val textColor =
                            context.getColor(com.kazumaproject.core.R.color.keyboard_icon_color)

                        val dynamicColorTheme = when (themeMode) {
                            "default" -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )

                            "custom" -> FlickPopupColorTheme(
                                segmentColor = customSpecialKeyColor,
                                segmentHighlightGradientStartColor = customSpecialKeyColor,
                                segmentHighlightGradientEndColor = customSpecialKeyColor,
                                centerGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                centerHighlightGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerHighlightGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                separatorColor = customSpecialKeyTextColor,
                                textColor = customSpecialKeyTextColor
                            )

                            else -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )
                        }

                        setPopupColors(dynamicColorTheme)
                        attach(keyView, stringMap, segmentedDrawable)
                    }

                    standardFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.PETAL_FLICK -> {
                val flickActionMap = layout.flickKeyMaps[keyData.keyId]?.firstOrNull()
                    ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                Log.d("FlickKeyboardView KeyType.PETAL_FLICK", "$flickActionMap")
                if (flickActionMap != null) {
                    val controller = CrossFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        aboveKeyPopup = aboveKeyPreview
                        setPopupOverlayHostProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyleSet(
                            popupViewStyleSet.directional,
                            popupViewStyleSet.cross
                        )
                        val isDarkTheme = context.isDarkThemeOn()
                        val secondaryColor =
                            context.getColorFromAttr(R.attr.colorSecondaryContainer)
                        val surfaceContainerLow =
                            context.getColorFromAttr(R.attr.colorSurfaceContainerLow)
                        val surfaceContainerHighest =
                            if (isDarkTheme) {
                                context.getColorFromAttr(R.attr.colorSurfaceContainerHighest)
                            } else {
                                context.getColorFromAttr(R.attr.colorSurface)
                            }
                        val textColor =
                            context.getColor(com.kazumaproject.core.R.color.keyboard_icon_color)

                        val dynamicColorTheme = when (themeMode) {
                            "default" -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )

                            "custom" -> FlickPopupColorTheme(
                                segmentColor = customSpecialKeyColor,
                                segmentHighlightGradientStartColor = customSpecialKeyColor,
                                segmentHighlightGradientEndColor = customSpecialKeyColor,
                                centerGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                centerHighlightGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerHighlightGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                separatorColor = customSpecialKeyTextColor,
                                textColor = customSpecialKeyTextColor
                            )

                            else -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )
                        }

                        setPopupColors(dynamicColorTheme)
                        this.listener = object : CrossFlickInputController.CrossFlickListener {
                            override fun onPress(action: KeyAction) {
                                when (action) {
                                    is KeyAction.Text -> notifyTextPress(keyData, action.text)
                                    else -> this@FlickKeyboardView.listener?.onPress(action)
                                }
                            }

                            override fun onFlick(action: KeyAction, isFlick: Boolean) {
                                dispatchCommittedKeyAction(keyData, action, isFlick)
                            }

                            override fun onFlick(
                                action: KeyAction,
                                isFlick: Boolean,
                                direction: FlickDirection,
                                isLongPress: Boolean
                            ) {
                                dispatchCommittedKeyAction(
                                    keyData = keyData,
                                    action = action,
                                    isFlick = isFlick,
                                    isLongPress = isLongPress,
                                )
                            }

                            override fun onTextSelectionChanged(
                                text: String?,
                                isFlick: Boolean
                            ) = updateTextPreview(keyData, text, isFlick)

                            override fun onCanceled() = cancelTextPreview(keyData)

                            override fun onFlickLongPress(action: KeyAction) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    longPressOwnerKeyData = keyData
                                    this@FlickKeyboardView.listener?.onFlickActionLongPress(action)
                                }
                            }

                            override fun onFlickUpAfterLongPress(
                                action: KeyAction,
                                isFlick: Boolean
                            ) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    this@FlickKeyboardView.listener?.onFlickActionUpAfterLongPress(
                                        action,
                                        isFlick
                                    )
                                }
                            }

                            override fun onFlickLongPressCanceled(
                                action: KeyAction,
                                direction: FlickDirection
                            ) {
                                if (action !is KeyAction.Text) {
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(
                                        action
                                    )
                                }
                            }
                        }

                        val stringMap = extractInputMap(flickActionMap)
                        val longPressStringMap = layout.longPressFlickKeyMaps[keyData.keyId]
                            ?: layout.longPressFlickKeyMaps[keyData.label]
                            ?: emptyMap()

                        if (keyView is AutoSizeButton) {
                            applyGuideLabels(keyView, keyData, stringMap)
                        }

                        attachText(keyView, stringMap, longPressStringMap)
                    }

                    crossFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.CENTER_GUIDE_FLICK -> {
                val flickActionMap = layout.flickKeyMaps[keyData.keyId]?.firstOrNull()
                    ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                if (flickActionMap != null) {
                    val stringMap = extractInputMap(flickActionMap)
                    if (keyView is AutoSizeButton) {
                        applyGuideLabels(keyView, keyData, stringMap)
                    }

                    val controller = CenterGuideFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        aboveKeyPopup = aboveKeyPreview
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.tfbi)
                        listener = object : CenterGuideFlickInputController.Listener {
                            override fun onPress(character: String) {
                                notifyTextPress(keyData, character)
                            }

                            override fun onCommit(character: String, isFlick: Boolean) {
                                dispatchCommittedKeyAction(
                                    keyData,
                                    KeyAction.Text(character),
                                    isFlick = isFlick
                                )
                            }

                            override fun onSelectionChanged(
                                character: String?,
                                isFlick: Boolean
                            ) = updateTextPreview(keyData, character, isFlick)

                            override fun onCanceled() = cancelTextPreview(keyData)
                        }

                        attach(keyView, stringMap)
                    }

                    if (themeMode == "custom") {
                        controller.setPopupColors(
                            backgroundColor = customSpecialKeyColor,
                            highlightedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                            textColor = customSpecialKeyTextColor
                        )
                    }

                    centerGuideFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.NORMAL -> {
                keyData.action?.let { action ->
                    Log.d("FlickKeyboardView KeyType.NORMAL", "key data: $keyData")
                    fun currentAction(): KeyAction {
                        return keyData.keyId
                            ?.let { dynamicKeyMap[it]?.keyData?.action }
                            ?: action
                    }

                    val controller = TapLongPressInputController(
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        attach(
                            keyView,
                            object : TapLongPressInputController.Listener {
                                override fun onPress() {
                                    when (
                                        val resolved = resolveSumireSpecialKeyOverride(
                                            keyData,
                                            SumireSpecialKeyDirection.TAP
                                        )
                                    ) {
                                        ResolvedSumireSpecialKeyAction.Default ->
                                            this@FlickKeyboardView.listener?.onPress(
                                                currentAction()
                                            )

                                        ResolvedSumireSpecialKeyAction.None -> Unit
                                        is ResolvedSumireSpecialKeyAction.Action ->
                                            this@FlickKeyboardView.listener?.onPress(
                                                resolved.action
                                            )

                                        is ResolvedSumireSpecialKeyAction.InputText ->
                                            this@FlickKeyboardView.listener?.onPress(
                                                KeyAction.Text(resolved.text)
                                            )
                                    }
                                }

                                override fun onTap() {
                                    if (
                                        dispatchResolvedSumireSpecialKeyAction(
                                            keyData,
                                            resolveSumireSpecialKeyOverride(
                                                keyData,
                                                SumireSpecialKeyDirection.TAP
                                            ),
                                            isFlick = false
                                        )
                                    ) {
                                        return
                                    }
                                    val currentAction = currentAction()
                                    Log.d(
                                        "FlickKeyboardView KeyType.NORMAL",
                                        "currentAction: $currentAction"
                                    )
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        currentAction,
                                        isFlick = false
                                    )
                                }

                                override fun onLongPress() {
                                    doubleTapActionDispatcher.interrupt()
                                    val action = currentAction()
                                    if (usesDefaultActionAfterLongPress(action)) return
                                    longPressOwnerKeyData = keyData
                                    this@FlickKeyboardView.listener?.onActionLongPress(action)
                                }

                                override fun onUpAfterLongPress(tapCanceled: Boolean) {
                                    val action = currentAction()
                                    if (usesDefaultActionAfterLongPress(action)) {
                                        if (!tapCanceled) dispatchNonTapAction(action, isFlick = false)
                                        return
                                    }
                                    doubleTapActionDispatcher.interrupt()
                                    this@FlickKeyboardView.listener?.onActionUpAfterLongPress(action)
                                }

                                override fun onLongPressCanceled() {
                                    val action = currentAction()
                                    if (usesDefaultActionAfterLongPress(action)) return
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(action)
                                }
                            }
                        )
                    }
                    tapLongPressControllers.add(controller)
                    return controller
                }
                return null
            }

            KeyType.TWO_STEP_FLICK -> {
                val twoStepMap = layout.twoStepFlickKeyMaps[keyData.keyId]
                    ?: layout.twoStepFlickKeyMaps[keyData.label]
                val twoStepLongPressMap = layout.twoStepLongPressKeyMaps[keyData.keyId]
                    ?: layout.twoStepLongPressKeyMaps[keyData.label]

                if (twoStepMap != null) {
                    if (keyView is AutoSizeButton) {
                        applyTwoStepGuideLabels(keyView, keyData, twoStepMap)
                    }

                    val controller = TfbiInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        aboveKeyPopup = aboveKeyPreview
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setPopupPresentationMode(tfbiPopupPresentationMode)
                        setTfbiFlickStartPositionMode(tfbiFlickStartPositionMode)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.tfbi)
                        this.listener = object : TfbiInputController.TfbiListener {
                            override fun onPress(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                notifyTextPress(keyData, twoStepMap[first]?.get(second) ?: "")
                            }

                            override fun onFlick(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                val character = twoStepMap[first]?.get(second) ?: ""
                                if (character.isNotEmpty()) {
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        KeyAction.Text(character),
                                        isFlick = !(first == TfbiFlickDirection.TAP && second == TfbiFlickDirection.TAP)
                                    )
                                }
                            }

                            override fun onLongPressFlick(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ): Boolean {
                                val output = twoStepLongPressMap?.get(first)?.get(second).orEmpty()
                                if (output.isEmpty()) return false

                                dispatchCommittedKeyAction(
                                    keyData = keyData,
                                    action = KeyAction.Text(output),
                                    isFlick = !(first == TfbiFlickDirection.TAP &&
                                        second == TfbiFlickDirection.TAP)
                                )
                                return true
                            }

                            override fun onSelectionChanged(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection,
                                isLongPress: Boolean
                            ) {
                                val longPressText = if (isLongPress) {
                                    twoStepLongPressMap?.get(first)?.get(second)
                                } else {
                                    null
                                }
                                updateTextPreview(keyData,
                                    longPressText?.takeIf(String::isNotEmpty)
                                        ?: twoStepMap[first]?.get(second),
                                    first != TfbiFlickDirection.TAP ||
                                        second != TfbiFlickDirection.TAP
                                )
                            }

                            override fun onCanceled() = cancelTextPreview(keyData)
                        }

                        attach(
                            view = keyView,
                            provider = { first, second ->
                                twoStepMap[first]?.get(second) ?: ""
                            },
                            longPressProvider = { first, second ->
                                twoStepLongPressMap?.get(first)?.get(second).orEmpty()
                            }
                        )
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                backgroundColor = customSpecialKeyColor,
                                highlightedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                                textColor = customSpecialKeyTextColor
                            )
                        }
                    }

                    tfbiControllers.add(controller)
                    return controller
                }
            }

            KeyType.FLICK_LONG_PRESS -> {
                val flickLongPressMap = layout.twoStepFlickKeyMaps[keyData.keyId]
                    ?: layout.twoStepFlickKeyMaps[keyData.label]
                    ?: emptyMap()
                val flickLongPressHoldMap = layout.twoStepLongPressKeyMaps[keyData.keyId]
                    ?: layout.twoStepLongPressKeyMaps[keyData.label]
                    ?: emptyMap()

                val normalMap = extractFlickLongPressMap(flickLongPressMap).toMutableMap()
                if (normalMap[TfbiFlickDirection.TAP].orEmpty().isEmpty()) {
                    textOutputFromAction(keyData.action)
                        .takeIf { it.isNotEmpty() }
                        ?.let { normalMap[TfbiFlickDirection.TAP] = it }
                }
                val holdMap = extractFlickLongPressMap(flickLongPressHoldMap)

                if (normalMap.isNotEmpty() || holdMap.isNotEmpty()) {
                    if (keyView is AutoSizeButton) {
                        applyTwoStepGuideLabels(keyView, keyData, flickLongPressMap)
                    }

                    val controller = FlickLongPressInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.tfbi)
                        this.listener = object : FlickLongPressInputController.Listener {
                            override fun onPress(character: String) {
                                notifyTextPress(keyData, character)
                            }

                            override fun onCommit(character: String, isFlick: Boolean) {
                                dispatchCommittedKeyAction(
                                    keyData,
                                    KeyAction.Text(character),
                                    isFlick = isFlick
                                )
                            }
                        }

                        attach(
                            view = keyView,
                            normalMap = normalMap,
                            longPressMap = holdMap
                        )
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                backgroundColor = customSpecialKeyColor,
                                highlightedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                                textColor = customSpecialKeyTextColor
                            )
                        }
                    }

                    flickLongPressControllers.add(controller)
                    return controller
                }
            }

            KeyType.STICKY_TWO_STEP_FLICK -> {
                val twoStepMap = layout.twoStepFlickKeyMaps[keyData.keyId]
                    ?: layout.twoStepFlickKeyMaps[keyData.label]
                if (twoStepMap != null) {
                    if (keyView is AutoSizeButton) {
                        applyTwoStepGuideLabels(keyView, keyData, twoStepMap)
                    }

                    val controller = TfbiStickyFlickController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setPopupPresentationMode(tfbiPopupPresentationMode)
                        setTfbiFlickStartPositionMode(tfbiFlickStartPositionMode)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.tfbi)
                        this.listener = object : TfbiStickyFlickController.TfbiListener {
                            override fun onPress(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                notifyTextPress(keyData, twoStepMap[first]?.get(second) ?: "")
                            }

                            override fun onFlick(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                val character = twoStepMap[first]?.get(second) ?: ""
                                if (character.isNotEmpty()) {
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        KeyAction.Text(character),
                                        isFlick = !(first == TfbiFlickDirection.TAP && second == TfbiFlickDirection.TAP)
                                    )
                                }
                            }
                        }

                        attach(
                            view = keyView,
                            provider = { first, second ->
                                twoStepMap[first]?.get(second) ?: ""
                            }
                        )
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                backgroundColor = customSpecialKeyColor,
                                highlightedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                                textColor = customSpecialKeyTextColor
                            )
                        }
                    }

                    stickyTfbiControllers.add(controller)
                    return controller
                }
            }

            KeyType.FREE_FLICK -> return null
        }

        return null
    }

    private fun resolveSumireSpecialKeyOverride(
        keyData: KeyData,
        direction: SumireSpecialKeyDirection
    ): ResolvedSumireSpecialKeyAction {
        if (!keyData.isSpecialKey) return ResolvedSumireSpecialKeyAction.Default
        if (keyData.keyId.isNullOrBlank()) return ResolvedSumireSpecialKeyAction.Default

        val resolver = sumireSpecialKeyActionResolver
            ?: return ResolvedSumireSpecialKeyAction.Default
        val layoutType = sumireSpecialKeyLayoutType
            ?: return ResolvedSumireSpecialKeyAction.Default
        val inputMode = sumireSpecialKeyInputMode
            ?: return ResolvedSumireSpecialKeyAction.Default

        return resolver(layoutType, inputMode, keyData, direction)
    }

    private fun dispatchCommittedKeyAction(
        keyData: KeyData,
        action: KeyAction,
        isFlick: Boolean,
        isLongPress: Boolean = false,
    ) {
        if (isUnsupported(keyData)) return
        emitSpatialTouchIfApplicable(keyData, action, isLongPress)
        val dispatch = dispatch@{
            val toggleValues = if (
                !isFlick &&
                !isLongPress &&
                keyData.keyType == KeyType.PETAL_FLICK &&
                keyData.textInputBehavior == KeyTextInputBehavior.TOGGLE
            ) {
                val actionMap = currentLayout?.let { layout ->
                    keyData.keyId?.let { layout.flickKeyMaps[it] }?.firstOrNull()
                        ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                }.orEmpty()
                PETAL_TOGGLE_DIRECTIONS.mapNotNull { direction ->
                    (actionMap[direction] as? FlickAction.Input)?.char?.takeIf(String::isNotEmpty)
                }
            } else {
                emptyList()
            }
            if (toggleValues.isNotEmpty()) {
                listener?.onToggleText(
                    keyData.keyId ?: "legacy:${keyData.row}:${keyData.column}",
                    toggleValues
                )
                return@dispatch
            }
            if (isFlick) {
                dispatchNonTapActionWithoutPreviewCancel(action, isFlick = true)
            } else {
                doubleTapActionDispatcher.onCommittedTap(
                    keyIdentity = keyData.keyId
                        ?: "legacy:${keyData.row}:${keyData.column}:${keyData.keyType}",
                    normalAction = action,
                    binding = keyData.effectiveDoubleTapBinding(action)
                )
            }
        }
        val textAction = action as? KeyAction.Text
        if (textAction != null && canPreviewText(keyData, textAction)) {
            val previewText = transformInputTextForDisplay(textAction.text)
            if (independentMultiTouchForCurrentGesture && previewKeyData != keyData) {
                previewKeyData = keyData
                flickTextPreviewEmitter.begin(FlickTextSelection(previewText, isFlick))
            }
            independentTextPreviews.remove(keyData)
            flickTextPreviewEmitter.commit(
                FlickTextSelection(previewText, isFlick),
                dispatch
            )
            previewKeyData = null
        } else {
            cancelTextPreview()
            dispatch()
        }
    }

    private fun dispatchNonTapAction(action: KeyAction, isFlick: Boolean) {
        cancelTextPreview()
        dispatchNonTapActionWithoutPreviewCancel(action, isFlick)
    }

    private fun usesDefaultActionAfterLongPress(action: KeyAction): Boolean =
        layoutOrigin == KeyboardLayoutOrigin.CUSTOM &&
            listener?.usesDefaultActionAfterLongPress(action) == true

    private fun dispatchNonTapActionWithoutPreviewCancel(action: KeyAction, isFlick: Boolean) {
        doubleTapActionDispatcher.interrupt()
        listener?.onAction(action, isFlick)
    }

    private fun dispatchResolvedSumireSpecialKeyAction(
        keyData: KeyData,
        resolved: ResolvedSumireSpecialKeyAction,
        isFlick: Boolean
    ): Boolean {
        return dispatchResolvedSumireSpecialKeyAction(resolved, isFlick) { action, actionIsFlick ->
            dispatchCommittedKeyAction(keyData, action, actionIsFlick)
        }
    }

    private fun notifyTextPress(keyData: KeyData, character: String) {
        val action = KeyAction.Text(character)
        if (character.isNotEmpty()) listener?.onPress(action)
        if (character.isNotEmpty() && canPreviewText(keyData, action)) {
            beginTextPreview(keyData, FlickTextSelection(character, false))
        } else {
            cancelTextPreview()
        }
    }

    private fun beginTextPreview(keyData: KeyData, selection: FlickTextSelection) {
        val displayed = selection.copy(text = selection.text?.let(::transformInputTextForDisplay))
        previewKeyData = keyData
        if (independentMultiTouchForCurrentGesture) independentTextPreviews[keyData] = displayed
        flickTextPreviewEmitter.begin(displayed)
    }

    private fun updateTextPreview(keyData: KeyData, character: String?, isFlick: Boolean) {
        val selection = FlickTextSelection(character?.let(::transformInputTextForDisplay), isFlick)
        if (independentMultiTouchForCurrentGesture) {
            if (!independentTextPreviews.containsKey(keyData)) return
            independentTextPreviews.remove(keyData)
            independentTextPreviews[keyData] = selection
            if (previewKeyData != keyData) {
                previewKeyData = keyData
                flickTextPreviewEmitter.begin(selection)
                return
            }
        }
        if (previewKeyData == null) return
        flickTextPreviewEmitter.update(selection)
    }

    private fun cancelTextPreview(keyData: KeyData? = null) {
        if (independentMultiTouchForCurrentGesture && keyData != null) {
            independentTextPreviews.remove(keyData)
            if (previewKeyData != keyData) return
        }
        flickTextPreviewEmitter.cancel()
        previewKeyData = null
    }

    private fun canPreviewText(keyData: KeyData, action: KeyAction.Text): Boolean {
        return !ctrlLocked && !altLocked && !keyData.isSpecialKey && keyData.effectiveDoubleTapBinding(action) == null
    }

    private fun textOutputFromFlickAction(action: FlickAction?): String? {
        return when (action) {
            is FlickAction.Input -> action.char
            is FlickAction.Action -> (action.action as? KeyAction.Text)?.text
            null -> null
        }?.takeIf(String::isNotEmpty)
    }

    private fun detachKeyBehavior(controller: Any?) {
        when (controller) {
            is com.kazumaproject.custom_keyboard.controller.PopupMapInputController -> {
                controller.cancel()
                popupMapControllers.remove(controller)
            }
            is CustomAngleFlickController -> {
                controller.cancel()
                flickControllers.remove(controller)
            }

            is CrossFlickInputController -> {
                controller.cancel()
                crossFlickControllers.remove(controller)
            }

            is CenterGuideFlickInputController -> {
                controller.cancel()
                centerGuideFlickControllers.remove(controller)
            }

            is StandardFlickInputController -> {
                controller.cancel()
                standardFlickControllers.remove(controller)
            }

            is TfbiInputController -> {
                controller.cancel()
                tfbiControllers.remove(controller)
            }

            is FlickLongPressInputController -> {
                controller.cancel()
                flickLongPressControllers.remove(controller)
            }

            is TfbiStickyFlickController -> {
                controller.cancel()
                stickyTfbiControllers.remove(controller)
            }



            is QwertyKeyInputController -> {
                controller.cancel()
                qwertyControllers.remove(controller)
            }
            is TapLongPressInputController -> {
                controller.cancel()
                tapLongPressControllers.remove(controller)
            }
        }
    }

    private fun updateKeyVisuals(view: View, keyData: KeyData) {
        when (view) {
            is AppCompatImageButton -> {
                KeyIconResolver.setImage(view, keyData)
                applyImageButtonTint(view, keyData)
                applyImageButtonSizing(view, keyData)
                view.contentDescription = keyData.label
                view.isPressed = keyData.isHiLighted
            }

            is AutoSizeButton -> {
                applyButtonText(view, keyData)
                view.isPressed = keyData.isHiLighted
            }
        }
    }

    /**
     * A gesture must not depend on the IME window-local origin after ACTION_DOWN.
     *
     * Candidate-surface relayout can move the IME window origin between two input events even
     * though the keyboard remains at the same physical position. Keeping both the target and its
     * display-space origin makes the complete gesture independent from that transient relayout.
     */
    private data class MotionTarget(
        val view: View,
        val displayOriginX: Float,
        val displayOriginY: Float,
        val localOffsetX: Float = 0f,
        val localOffsetY: Float = 0f,
        val displayScaleX: Float = 1f,
        val displayScaleY: Float = 1f,
        val inverseKeyMatrix: Matrix? = null,
        val gestureTransform: Matrix? = null,
        val ownerOriginX: Float = 0f,
        val ownerOriginY: Float = 0f,
        val ownerScaleX: Float = 1f,
        val ownerScaleY: Float = 1f,
        val keyLeft: Int = 0,
        val keyTop: Int = 0,
    ) {
        var pendingLongPress: PendingLongPress? = null
        var activeAssignedLongPress: ActiveAssignedLongPress? = null
    }

    private data class ActiveAssignedLongPress(
        val keyData: KeyData,
        val action: KeyAction,
    )

    private class PendingLongPress(
        val displayX: Float,
        val displayY: Float,
        val config: GestureSessionConfig,
        val task: Runnable,
    ) {
        fun movedTo(x: Float, y: Float): Boolean = FlickGestureMath.isThresholdCrossed(
            deltaX = x - displayX,
            deltaY = y - displayY,
            thresholdPx = config.flickThresholdPx,
            thresholdShape = config.flickThresholdShape,
            profile = config.flickGestureProfile
        )
    }

    private val longPressHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private val motionTargets = mutableMapOf<Int, MotionTarget>()
    private val pointerDownTime = mutableMapOf<Int, Long>()
    private val TAG = "FlickKeyboardViewTouch"

    private fun cancelInputControllers() {
        controllerRebindPending = true
        popupMapControllers.forEach { it.cancel() }
        popupMapControllers.clear()
        flickControllers.forEach { it.cancel() }
        flickControllers.clear()
        crossFlickControllers.forEach { it.cancel() }
        crossFlickControllers.clear()
        centerGuideFlickControllers.forEach { it.cancel() }
        centerGuideFlickControllers.clear()
        standardFlickControllers.forEach { it.cancel() }
        standardFlickControllers.clear()
        tfbiControllers.forEach { it.cancel() }
        tfbiControllers.clear()
        flickLongPressControllers.forEach { it.cancel() }
        flickLongPressControllers.clear()
        qwertyControllers.forEach { it.cancel() }
        qwertyControllers.clear()
        stickyTfbiControllers.forEach { it.cancel() }
        stickyTfbiControllers.clear()
        tapLongPressControllers.forEach { it.cancel() }
        tapLongPressControllers.clear()
        keyInfos.forEach { it.controller = null }
    }

    private fun restorePersistentKeyHighlights() {
        // Controllers clear the transient pressed state on UP/CANCEL. Keep the layout
        // selection visible, including when tapping the already selected mode.
        keyInfos.forEach { if (it.keyData.isHiLighted) it.view.isPressed = true }
    }

    /** Reconnect disposed handlers without replacing keys or resetting their dynamic state. */
    private fun restoreInputControllersIfNeeded() {
        if (!controllerRebindPending || currentLayout == null) return
        // A dynamic key may have been updated while hidden; dispose that partial binding too.
        cancelInputControllers()
        controllerRebindPending = false
        keyInfos.forEach { info ->
            info.controller = attachKeyBehavior(info.view, info.keyData)
        }
        restorePersistentKeyHighlights()
    }

    private fun cancelTrackedTouchState() {
        aboveKeyFlickPopup.dismissAll()
        independentLastCoordinates.clear()
        independentTextPreviews.clear()
        isCursorMode = false
        cursorPointerId = null
        lastNonIndependentPointerId = null
        hasLastNonIndependentTouch = false
        hasCursorInitialPoint = false
        cancelTextPreview()
        if (motionTargets.isEmpty() && pointerDownTime.isEmpty()) {
            longPressOwnerKeyData = null
            return
        }

        val eventTime = SystemClock.uptimeMillis()
        motionTargets.toList().forEach { (trackedPointerId, target) ->
            cancelAssignedLongPress(target)
            if (target.activeAssignedLongPress != null) {
                finishActiveAssignedLongPress(target, canceled = true)
            } else {
                try {
                    cancelPointerTarget(target, pointerDownTime[trackedPointerId] ?: eventTime, eventTime)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch ACTION_CANCEL while clearing touch state", e)
                }
            }

            try {
                target.view.cancelPendingInputEvents()
                target.view.isPressed = false
                target.view.isSelected = false
                target.view.refreshDrawableState()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to reset tracked touch target state", e)
            }
        }

        clearMotionTargets()
        longPressOwnerKeyData = null
        restorePersistentKeyHighlights()
    }

    private fun clearMotionTargets() {
        motionTargets.values.forEach { target ->
            cancelAssignedLongPress(target)
            finishActiveAssignedLongPress(target, canceled = true)
        }
        motionTargets.clear()
        pointerDownTime.clear()
    }

    private fun cancelPointerTarget(
        target: MotionTarget,
        downTime: Long,
        eventTime: Long = SystemClock.uptimeMillis(),
    ) {
        val event = MotionEvent.obtain(
            downTime, eventTime, MotionEvent.ACTION_CANCEL,
            target.view.width / 2f, target.view.height / 2f, 0
        )
        try {
            target.view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun scheduleAssignedLongPress(
        pointerId: Int,
        target: MotionTarget,
        displayX: Float,
        displayY: Float,
        downTime: Long,
    ) {
        if (layoutOrigin != KeyboardLayoutOrigin.CUSTOM) return
        val keyData = keyInfos.firstOrNull { it.view === target.view }?.keyData ?: return
        val action = keyData.effectiveLongPressAction ?: return
        val config = gestureSessionConfigSource.snapshot()
        val task = Runnable {
            target.pendingLongPress = null
            if (motionTargets[pointerId] !== target || target.view.parent !== this ||
                !target.view.isShown || !target.view.isEnabled
            ) {
                return@Runnable
            }

            cancelPointerTarget(target, downTime)
            independentTextPreviews.remove(keyData)
            if (isRepeatableAssignedLongPressAction(action)) {
                target.view.isPressed = true
                cancelTextPreview()
                doubleTapActionDispatcher.interrupt()
                target.activeAssignedLongPress = ActiveAssignedLongPress(keyData, action)
                longPressOwnerKeyData = keyData
                listener?.onActionLongPress(action)
                restoreIndependentTextPreview()
                return@Runnable
            }
            target.view.isPressed = false
            restorePersistentKeyHighlights()
            val previousLongPressOwner = longPressOwnerKeyData
            longPressOwnerKeyData = keyData
            try {
                dispatchNonTapAction(action, isFlick = false)
            } finally {
                if (longPressOwnerKeyData === keyData) {
                    longPressOwnerKeyData = previousLongPressOwner
                }
                motionTargets.remove(pointerId)
                pointerDownTime.remove(pointerId)
                independentLastCoordinates.remove(pointerId)
            }
            restoreIndependentTextPreview()
        }
        target.pendingLongPress = PendingLongPress(displayX, displayY, config, task)
        // Schedule before forwarding DOWN so this hold wins over the key controller's hold.
        longPressHandler.postDelayed(task, config.longPressTimeoutMillis)
    }

    private fun isRepeatableAssignedLongPressAction(action: KeyAction): Boolean =
        action == KeyAction.MoveCursorLeft ||
            action == KeyAction.MoveCursorRight ||
            action == KeyAction.Delete

    private fun finishActiveAssignedLongPress(target: MotionTarget, canceled: Boolean) {
        val active = target.activeAssignedLongPress ?: return
        target.activeAssignedLongPress = null
        target.view.isPressed = false
        restorePersistentKeyHighlights()
        if (longPressOwnerKeyData === active.keyData) {
            longPressOwnerKeyData = null
        }
        doubleTapActionDispatcher.interrupt()
        if (canceled) {
            listener?.onLongPressActionCanceled(active.action)
        } else {
            listener?.onActionUpAfterLongPress(active.action)
        }
    }

    private fun cancelAssignedLongPress(target: MotionTarget) {
        target.pendingLongPress?.let { longPressHandler.removeCallbacks(it.task) }
        target.pendingLongPress = null
    }

    private fun View.displayScale(): Pair<Float, Float> {
        var sx = scaleX; var sy = scaleY
        var ancestor = parent
        while (ancestor is View) {
            sx *= ancestor.scaleX; sy *= ancestor.scaleY
            ancestor = (ancestor as View).parent
        }
        return sx to sy
    }

    private fun findTargetView(displayX: Float, displayY: Float): MotionTarget? {
        if (keySurface != null || !geometry.isDefault) return findGeometryTarget(displayX, displayY)
        when (keyHitTestMode) {
            KeyHitTestMode.NEAREST_KEY -> return findNearestKeyTarget(displayX, displayY)
            KeyHitTestMode.NEAREST_KEY_IN_KEY_CELLS ->
                return findNearestKeyTarget(displayX, displayY, requireKeyCell = true)
            KeyHitTestMode.KEY_BOUNDS -> Unit
        }
        val location = IntArray(2)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE || !child.isEnabled) continue
            child.getLocationOnScreen(location)
            val (sx, sy) = child.displayScale()
            hitRect.set(
                location[0],
                location[1],
                location[0] + (child.width * sx).toInt(),
                location[1] + (child.height * sy).toInt()
            )
            if (hitRect.contains(displayX.toInt(), displayY.toInt())) {
                return MotionTarget(
                    view = child,
                    displayOriginX = location[0].toFloat(),
                    displayOriginY = location[1].toFloat(),
                    displayScaleX = sx, displayScaleY = sy
                )
            }
        }

        return null
    }

    private fun findGeometryTarget(displayX: Float, displayY: Float): MotionTarget? {
        if (!displayX.isFinite() || !displayY.isFinite() || visibility != View.VISIBLE || !isEnabled) return null
        val location = IntArray(2).also(::getLocationOnScreen)
        val (sx, sy) = displayScale()
        if (sx <= 0f || sy <= 0f) return null
        val x = (displayX - location[0]) / sx
        val y = (displayY - location[1]) / sy
        if (x < 0f || x >= width || y < 0f || y >= height) return null
        val surface = keySurface
        val selected = if (surface != null) {
            surface.hitTest(this, x, y)
        } else findTransformedKey(x, y)
        if (selected == null || !selected.isEnabled || selected.visibility != View.VISIBLE) return null
        val inverse = Matrix()
        if (!selected.matrix.invert(inverse)) return null
        val local = KeyboardViewGeometry.parentToLocal(selected, x, y) ?: return null
        val inside = KeyboardViewGeometry.containsParentPoint(selected, x, y)
        return MotionTarget(
            view = selected, displayOriginX = 0f, displayOriginY = 0f,
            localOffsetX = if (inside) 0f else local.first.coerceIn(0f, selected.width - 1f) - local.first,
            localOffsetY = if (inside) 0f else local.second.coerceIn(0f, selected.height - 1f) - local.second,
            gestureTransform = surface?.gestureTransform(indexOfChild(selected), displayX, displayY),
            inverseKeyMatrix = inverse, ownerOriginX = location[0].toFloat(), ownerOriginY = location[1].toFloat(),
            ownerScaleX = sx, ownerScaleY = sy, keyLeft = selected.left, keyTop = selected.top,
        )
    }

    private fun findTransformedKey(x: Float, y: Float): View? {
        val views = keyInfos.filter {
            it.view.visibility == View.VISIBLE && it.view.width > 0 && it.view.height > 0 &&
                (it.view.isEnabled || isUnsupported(it.keyData))
        }.map { it.view }
        val hit = views.firstOrNull { KeyboardViewGeometry.containsParentPoint(it, x, y) }
        return hit ?: if (keyHitTestMode == KeyHitTestMode.NEAREST_KEY) views.minByOrNull { key ->
            val (cx, cy) = KeyboardViewGeometry.centerInParent(key)
            (x - cx) * (x - cx) + (y - cy) * (y - cy)
        } else null
    }

    /**
     * Read current screen bounds at DOWN (also POINTER_DOWN), never cached layout geometry.
     * [requireKeyCell] keeps explicit blank grid cells and spacers untouchable while allowing
     * taps in the margins around a visible key.
     */
    private fun findNearestKeyTarget(
        displayX: Float,
        displayY: Float,
        requireKeyCell: Boolean = false
    ): MotionTarget? {
        if (!displayX.isFinite() || !displayY.isFinite() || visibility != View.VISIBLE || !isEnabled) {
            return null
        }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val (surfaceScaleX, surfaceScaleY) = displayScale()
        if (displayX < location[0] || displayX >= location[0] + width * surfaceScaleX ||
            displayY < location[1] || displayY >= location[1] + height * surfaceScaleY
        ) return null

        var nearest: MotionTarget? = null
        var nearestDistance = Float.POSITIVE_INFINITY
        var isWithinKeyCell = false
        for (info in keyInfos) {
            val key = info.view
            if (key.visibility != View.VISIBLE || key.width <= 0 || key.height <= 0 ||
                (!key.isEnabled && !isUnsupported(info.keyData))
            ) {
                continue
            }
            key.getLocationOnScreen(location)
            val left = location[0].toFloat()
            val top = location[1].toFloat()
            val (sx, sy) = key.displayScale()
            val margins = key.layoutParams as? ViewGroup.MarginLayoutParams
            val cellLeft = left - (margins?.leftMargin ?: 0) * sx
            val cellTop = top - (margins?.topMargin ?: 0) * sy
            val cellRight = left + (key.width + (margins?.rightMargin ?: 0)) * sx
            val cellBottom = top + (key.height + (margins?.bottomMargin ?: 0)) * sy
            if (displayX >= cellLeft && displayX < cellRight &&
                displayY >= cellTop && displayY < cellBottom
            ) {
                isWithinKeyCell = true
            }
            val screenWidth = key.width * sx
            val screenHeight = key.height * sy
            if (displayX >= left && displayX < left + screenWidth &&
                displayY >= top && displayY < top + screenHeight
            ) return if (key.isEnabled) MotionTarget(key, left, top, displayScaleX = sx, displayScaleY = sy) else null

            val dx = displayX - (left + screenWidth / 2f)
            val dy = displayY - (top + screenHeight / 2f)
            val distance = dx * dx + dy * dy
            // Strict comparison deliberately preserves layout order for equal distances.
            if (distance < nearestDistance) {
                nearestDistance = distance
                val localX = (displayX - left) / sx
                val localY = (displayY - top) / sy
                nearest = MotionTarget(
                    view = key,
                    displayOriginX = left,
                    displayOriginY = top,
                    localOffsetX = localX.coerceIn(0f, key.width - 1f) - localX,
                    localOffsetY = localY.coerceIn(0f, key.height - 1f) - localY,
                    displayScaleX = sx, displayScaleY = sy
                )
            }
        }
        if (requireKeyCell && !isWithinKeyCell) return null
        return nearest?.takeIf { it.view.isEnabled }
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

    private fun dispatchPointerEvent(
        source: MotionEvent,
        pointerIndex: Int,
        target: MotionTarget,
        action: Int,
        downTime: Long,
        eventTime: Long = source.eventTime
    ) {
        if (target.activeAssignedLongPress != null) {
            when (action) {
                MotionEvent.ACTION_MOVE -> return
                MotionEvent.ACTION_UP -> {
                    finishActiveAssignedLongPress(target, canceled = false)
                    return
                }
                MotionEvent.ACTION_CANCEL -> {
                    finishActiveAssignedLongPress(target, canceled = true)
                    return
                }
            }
        }
        var displayX = source.displayX(pointerIndex)
        var displayY = source.displayY(pointerIndex)
        target.gestureTransform?.let { transform ->
            val point = floatArrayOf(displayX, displayY)
            transform.mapPoints(point)
            displayX = point[0]
            displayY = point[1]
        }
        when (action) {
            MotionEvent.ACTION_DOWN ->
                scheduleAssignedLongPress(source.getPointerId(pointerIndex), target, displayX, displayY, downTime)
            MotionEvent.ACTION_MOVE -> target.pendingLongPress?.let { press ->
                val offsetX = displayX - source.getX(pointerIndex)
                val offsetY = displayY - source.getY(pointerIndex)
                if (press.movedTo(displayX, displayY) || (0 until source.historySize).any { sample ->
                        press.movedTo(
                            source.getHistoricalX(pointerIndex, sample) + offsetX,
                            source.getHistoricalY(pointerIndex, sample) + offsetY
                        )
                    }
                ) {
                    cancelAssignedLongPress(target)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelAssignedLongPress(target)
        }
        val childEvent = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            displayX,
            displayY,
            source.metaState
        )
        // A fixed local translation admits a margin-origin touch without changing raw screen
        // coordinates or movement deltas. Re-clamping MOVE would distort/cancel flick gestures.
        val inverse = target.inverseKeyMatrix
        if (inverse != null) {
            val point = floatArrayOf(
                (displayX - target.ownerOriginX) / target.ownerScaleX - target.keyLeft,
                (displayY - target.ownerOriginY) / target.ownerScaleY - target.keyTop,
            )
            inverse.mapPoints(point)
            childEvent.offsetLocation(point[0] + target.localOffsetX - displayX, point[1] + target.localOffsetY - displayY)
        } else {
            childEvent.offsetLocation(
                (displayX - target.displayOriginX) / target.displayScaleX + target.localOffsetX - displayX,
                (displayY - target.displayOriginY) / target.displayScaleY + target.localOffsetY - displayY
            )
        }
        target.view.dispatchTouchEvent(childEvent)
        if (keySurface != null) invalidate()
        childEvent.recycle()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            return true
        }

        if (motionTargets.isNotEmpty()) {
            return true
        }

        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            enableUnbufferedDispatchForDown(event)
        }
        if(keySelection!=null) return handleSelectionTouch(event)
        return try {
            handleKeyboardTouchEvent(event)
        } finally {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_POINTER_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                restorePersistentKeyHighlights()
            }
        }
    }

    private fun handleKeyboardTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                spatialPointerDownPos[event.getPointerId(idx)] = event.getX(idx) to event.getY(idx)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val down = spatialPointerDownPos.remove(event.getPointerId(idx))
                if (down != null) {
                    lastSpatialDeltaX = event.getX(idx) - down.first
                    lastSpatialDeltaY = event.getY(idx) - down.second
                } else {
                    lastSpatialDeltaX = 0f
                    lastSpatialDeltaY = 0f
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                spatialPointerDownPos.clear()
                lastSpatialDeltaX = 0f
                lastSpatialDeltaY = 0f
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                suppressPointersAfterScrubberUp = false
                lastLocalXByPointer.clear()
                lastLocalXByPointer[event.getPointerId(event.actionIndex)] = event.getX(event.actionIndex)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                lastLocalXByPointer[event.getPointerId(event.actionIndex)] = event.getX(event.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    lastLocalXByPointer[event.getPointerId(i)] = event.getX(i)
                }
            }
        }
        if (isDeleteScrubberMode()) {
            return handleDeleteScrubberTouchEvent(event)
        }
        if (suppressPointersAfterScrubberUp) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                suppressPointersAfterScrubberUp = false
                lastLocalXByPointer.clear()
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            independentMultiTouchForCurrentGesture = runtimeGestureSettings.snapshot().independentMultiTouchEnabled
        }
        if (independentMultiTouchForCurrentGesture) {
            return if (isCursorMode) onIndependentCursorTouchEvent(event) else onIndependentTouchEvent(event)
        }
        val action = event.actionMasked
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)

        if (!isCursorMode) {
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    lastNonIndependentPointerId = pointerId
                    lastNonIndependentTouchX = event.getX(pointerIndex)
                    lastNonIndependentTouchY = event.getY(pointerIndex)
                    hasLastNonIndependentTouch = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val trackedIdx = lastNonIndependentPointerId?.let(event::findPointerIndex)?.takeIf { it >= 0 } ?: 0
                    lastNonIndependentPointerId = event.getPointerId(trackedIdx)
                    lastNonIndependentTouchX = event.getX(trackedIdx)
                    lastNonIndependentTouchY = event.getY(trackedIdx)
                    hasLastNonIndependentTouch = true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerId == lastNonIndependentPointerId) {
                        lastNonIndependentPointerId = null
                        hasLastNonIndependentTouch = false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lastNonIndependentPointerId = null
                    hasLastNonIndependentTouch = false
                }
            }
        }
        if (isCursorMode) {
            val activeCursorIdx = cursorPointerId?.let(event::findPointerIndex)?.takeIf { it >= 0 } ?: 0
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cursorPointerId = pointerId
                    cursorInitialX = event.getX(pointerIndex)
                    cursorInitialY = event.getY(pointerIndex)
                    hasCursorInitialPoint = true
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val threshold = 30f
                    val currentX = event.getX(activeCursorIdx)
                    val currentY = event.getY(activeCursorIdx)
                    if (!hasCursorInitialPoint) {
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                        hasCursorInitialPoint = true
                        return true
                    }

                    val dx = currentX - cursorInitialX
                    val dy = currentY - cursorInitialY

                    if (abs(dx) > abs(dy) && abs(dx) > threshold) {
                        val action2 =
                            if (dx < 0f) KeyAction.MoveCursorLeft else KeyAction.MoveCursorRight
                        dispatchNonTapAction(action2, false)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    } else if (abs(dy) > abs(dx) && abs(dy) > threshold) {
                        val action2 =
                            if (dy < 0f) KeyAction.MoveCursorUp else KeyAction.MoveCursorDown
                        dispatchNonTapAction(action2, false)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                        cursorPointerId != null &&
                        pointerId != cursorPointerId
                    ) {
                        return true
                    }
                    val actionToDispatch =
                        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            MotionEvent.ACTION_CANCEL
                        } else {
                            MotionEvent.ACTION_UP
                        }

                    dispatchEndEventToTrackedTargets(event, actionToDispatch)

                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        listener?.onLongPressActionCanceled(KeyAction.Cancel)
                    }

                    setCursorMode(false)
                    lastNonIndependentPointerId = null
                    hasLastNonIndependentTouch = false
                    crossFlickControllers.forEach { it.dismissAllPopups() }
                    clearSpaceKeyPressedState()

                    clearMotionTargets()

                    return true
                }

                else -> return true
            }
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                clearMotionTargets()

                pointerDownTime[pointerId] = event.downTime
                val targetView = findTargetView(
                    displayX = event.displayX(pointerIndex),
                    displayY = event.displayY(pointerIndex)
                )

                targetView?.let { target ->
                    motionTargets[pointerId] = target
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_DOWN,
                        downTime = event.downTime
                    )
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (visibility != View.VISIBLE) {
                    return false
                }

                motionTargets.keys.toList().forEach { existingPointerId ->
                    val target = motionTargets[existingPointerId]
                    val downTime = pointerDownTime[existingPointerId]

                    if (target != null && downTime != null) {
                        val existingPointerIndex = event.findPointerIndex(existingPointerId)
                        if (existingPointerIndex != -1) {
                            // A second finger starts a new key gesture; the first finger should be
                            // committed at its current position, not canceled.
                            dispatchPointerEvent(
                                source = event,
                                pointerIndex = existingPointerIndex,
                                target = target,
                                action = MotionEvent.ACTION_UP,
                                downTime = downTime
                            )
                        }
                    }

                    val keyInfo = target?.view?.let(viewToDynamicKeyInfo::get)
                    if (keyInfo != null) {
                        if (keyInfo.keyData.action == KeyAction.InputText(text = "^_^") ||
                            keyInfo.keyData.keyId == "switch_next_ime"
                        ) {
                            clearMotionTargets()
                            return true
                        }
                    }
                }

                clearMotionTargets()

                val newPointerId = event.getPointerId(pointerIndex)

                pointerDownTime[newPointerId] = event.eventTime
                val targetView = findTargetView(
                    displayX = event.displayX(pointerIndex),
                    displayY = event.displayY(pointerIndex)
                )

                targetView?.let { target ->
                    motionTargets[newPointerId] = target
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_DOWN,
                        downTime = event.eventTime
                    )
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pId = event.getPointerId(i)
                    val target = motionTargets[pId]
                    val downTime = pointerDownTime[pId]

                    if (target != null && downTime != null) {
                        dispatchPointerEvent(
                            source = event,
                            pointerIndex = i,
                            target = target,
                            action = MotionEvent.ACTION_MOVE,
                            downTime = downTime
                        )
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (visibility != View.VISIBLE) {
                    return false
                }

                motionTargets[pointerId]?.let { target ->
                    val downTime = pointerDownTime[pointerId]!!
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_UP,
                        downTime = downTime
                    )
                }

                motionTargets.remove(pointerId)
                pointerDownTime.remove(pointerId)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val actionToDispatch =
                    if (action == MotionEvent.ACTION_UP) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL

                motionTargets[pointerId]?.let { target ->
                    val downTime = pointerDownTime[pointerId]!!
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = actionToDispatch,
                        downTime = downTime
                    )
                }

                if (action == MotionEvent.ACTION_CANCEL) {
                    listener?.onLongPressActionCanceled(KeyAction.Cancel)
                }

                clearMotionTargets()
                return true
            }
        }

        return super.onTouchEvent(event)
    }

    private fun onIndependentCursorTouchEvent(event: MotionEvent): Boolean {
        val index = cursorPointerId?.let(event::findPointerIndex) ?: 0
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (index < 0) return true
                cursorPointerId = event.getPointerId(index)
                cursorInitialX = event.displayX(index)
                cursorInitialY = event.displayY(index)
                hasCursorInitialPoint = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (index < 0) return true
                val x = event.displayX(index); val y = event.displayY(index)
                if (!hasCursorInitialPoint) {
                    cursorInitialX = x; cursorInitialY = y; hasCursorInitialPoint = true
                    return true
                }
                val dx = x - cursorInitialX; val dy = y - cursorInitialY
                if (abs(dx) > abs(dy) && abs(dx) > 30f) {
                    dispatchNonTapAction(if (dx < 0f) KeyAction.MoveCursorLeft else KeyAction.MoveCursorRight, false)
                    cursorInitialX = x; cursorInitialY = y
                } else if (abs(dy) > abs(dx) && abs(dy) > 30f) {
                    dispatchNonTapAction(if (dy < 0f) KeyAction.MoveCursorUp else KeyAction.MoveCursorDown, false)
                    cursorInitialX = x; cursorInitialY = y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.actionIndex) != cursorPointerId) return true
                dispatchEndEventToTrackedTargets(event, if (event.actionMasked == MotionEvent.ACTION_CANCEL) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) listener?.onLongPressActionCanceled(KeyAction.Cancel)
                setCursorMode(false)
                crossFlickControllers.forEach { it.dismissAllPopups() }
                clearSpaceKeyPressedState()
                clearMotionTargets()
                independentLastCoordinates.clear(); independentTextPreviews.clear()
            }
        }
        return true
    }

    private fun isIndependentExclusiveTarget(target: MotionTarget): Boolean {
        val key = viewToDynamicKeyInfo[target.view]?.keyData ?: return false
        return key.keyId == "switch_next_ime" || key.action == KeyAction.InputText("^_^") ||
            key.action in setOf(
                KeyAction.ChangeInputMode, KeyAction.SwitchToNextIme, KeyAction.SwitchDirectMode,
                KeyAction.SwitchRomajiEnglish, KeyAction.SwitchToKanaLayout, KeyAction.SwitchToEnglishLayout, KeyAction.SwitchToNumberLayout,
                KeyAction.ShowEmojiKeyboard, KeyAction.MoveCustomKeyboardTab
            ) || key.action is KeyAction.MoveToCustomKeyboard
    }

    private fun onIndependentTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        val pointerId = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelTrackedTouchState()
                if (motionTargets.values.any(::isIndependentExclusiveTarget)) return true
                val target = findTargetView(event.displayX(index), event.displayY(index)) ?: return true
                // A controller has one gesture state; don't deliver a second DOWN to a held key.
                if (motionTargets.values.any { it.view === target.view }) return true
                if (isIndependentExclusiveTarget(target)) cancelTrackedTouchState()
                motionTargets[pointerId] = target
                pointerDownTime[pointerId] = event.eventTime
                independentLastCoordinates[pointerId] = event.displayX(index) to event.displayY(index)
                dispatchPointerEvent(event, index, target, MotionEvent.ACTION_DOWN, event.eventTime)
                if (motionTargets[pointerId] === target) target.view.isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                motionTargets.toList().forEach { (id, target) ->
                    val pointerIndex = event.findPointerIndex(id)
                    if (pointerIndex >= 0 && motionTargets[id] === target) {
                        val coordinates = event.displayX(pointerIndex) to event.displayY(pointerIndex)
                        if (independentLastCoordinates.put(id, coordinates) != coordinates ||
                            (event.historySize > 0 && target.pendingLongPress != null)
                        ) {
                            dispatchPointerEvent(event, pointerIndex, target, MotionEvent.ACTION_MOVE,
                                pointerDownTime[id] ?: event.downTime)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val target = motionTargets.remove(pointerId)
                val downTime = pointerDownTime.remove(pointerId)
                independentLastCoordinates.remove(pointerId)
                if (target != null && downTime != null) {
                    dispatchPointerEvent(event, index, target, MotionEvent.ACTION_UP, downTime)
                    target.view.isPressed = false
                    val key = viewToDynamicKeyInfo[target.view]?.keyData
                    independentTextPreviews.remove(key)
                    restoreIndependentTextPreview()
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) cancelTrackedTouchState()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTrackedTouchState()
                listener?.onLongPressActionCanceled(KeyAction.Cancel)
            }
        }
        return true
    }

    private fun restoreIndependentTextPreview() {
        val preview = independentTextPreviews.entries.lastOrNull() ?: return
        if (previewKeyData != preview.key) {
            previewKeyData = preview.key
            flickTextPreviewEmitter.begin(preview.value)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        enableUnbufferedPointerDispatch()
        restoreInputControllersIfNeeded()
    }

    override fun onDetachedFromWindow() {
        keySurface?.release()
        doubleTapActionDispatcher.cancel()
        cancelDeleteScrubberMode()
        lastLocalXByPointer.clear()
        cancelTextPreview()
        cancelTrackedTouchState()
        super.onDetachedFromWindow()
        listener?.onLongPressActionCanceled(KeyAction.Cancel)
        cancelInputControllers()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView == this && visibility != View.VISIBLE) {
            doubleTapActionDispatcher.cancel()
            cancelDeleteScrubberMode()
            lastLocalXByPointer.clear()
            cancelTextPreview()
            cancelTrackedTouchState()
            cancelInputControllers()
            listener?.onLongPressActionCanceled(KeyAction.Cancel)
        } else if (changedView == this && visibility == View.VISIBLE) {
            restoreInputControllersIfNeeded()
        } else if (
            visibility != View.VISIBLE &&
            motionTargets.values.any { it.pendingLongPress != null || it.activeAssignedLongPress != null }
        ) {
            // Hiding an ancestor can leave the keyboard attached without a final UP or CANCEL.
            cancelTrackedTouchState()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            cancelDeleteScrubberMode()
            lastLocalXByPointer.clear()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
    }

    private fun Context.getColorFromAttr(@AttrRes attrRes: Int): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(attrRes, typedValue, true)
        return ContextCompat.getColor(this, typedValue.resourceId)
    }

    private fun spToPx(sp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            sp,
            resources.displayMetrics
        ).toInt()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun dispatchEndEventToTrackedTargets(
        sourceEvent: MotionEvent,
        actionToDispatch: Int
    ) {
        motionTargets.toList().forEach { (trackedPointerId, target) ->
            val trackedPointerIndex = sourceEvent.findPointerIndex(trackedPointerId)
            if (trackedPointerIndex == -1) {
                target.view.isPressed = false
                target.view.isSelected = false
                target.view.refreshDrawableState()
                return@forEach
            }

            val downTime = pointerDownTime[trackedPointerId] ?: sourceEvent.downTime
            dispatchPointerEvent(
                source = sourceEvent,
                pointerIndex = trackedPointerIndex,
                target = target,
                action = actionToDispatch,
                downTime = downTime
            )
        }
    }

    private fun clearSpaceKeyPressedState() {
        dynamicKeyMap.values
            .filter { keyInfo ->
                keyInfo.keyData.action == KeyAction.Space ||
                    keyInfo.keyData.action == KeyAction.CommitAndInsertSpace
            }
            .forEach { keyInfo ->
                keyInfo.view.isPressed = false
                keyInfo.view.isSelected = false
                keyInfo.view.refreshDrawableState()
            }
    }

}
