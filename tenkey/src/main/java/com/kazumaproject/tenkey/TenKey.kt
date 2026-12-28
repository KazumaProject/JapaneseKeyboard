package com.kazumaproject.tenkey

import com.kazumaproject.core.ui.extensions.enableUnbufferedDispatchForDown
import com.kazumaproject.core.ui.extensions.enableUnbufferedPointerDispatch

import com.kazumaproject.core.domain.extensions.touchScreenCoordinates
import android.annotation.SuppressLint
import com.kazumaproject.core.domain.extensions.screenWidth
import com.kazumaproject.core.domain.extensions.screenHeight
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import com.kazumaproject.core.domain.flick.IndependentKeyTouchDispatcher
import com.kazumaproject.core.domain.flick.IndependentKeyTouchSession
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.setPadding
import androidx.core.widget.ImageViewCompat
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyFaceDrawable
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberListener
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberOverlayController
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberThemeColors
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.geometry.KeyboardGeometry
import com.kazumaproject.core.ui.geometry.KeyboardGeometryGroup
import com.kazumaproject.core.ui.geometry.KeyboardGeometryItem
import com.kazumaproject.core.ui.geometry.KeyboardGeometryMath
import com.kazumaproject.core.ui.geometry.KeyboardViewGeometry
import com.kazumaproject.core.ui.skin.spaceConvertKeyStyle
import com.kazumaproject.core.domain.extensions.disableAnimations
import com.kazumaproject.core.domain.extensions.hide
import com.kazumaproject.core.domain.extensions.layoutXPosition
import com.kazumaproject.core.domain.extensions.layoutYPosition
import com.kazumaproject.core.domain.extensions.setBorder
import com.kazumaproject.core.domain.extensions.setDrawableAlpha
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.key.KeyInfo
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch
import com.kazumaproject.core.domain.spatial.SpatialTouchEstimator
import com.kazumaproject.core.domain.key.KeyMap
import com.kazumaproject.core.domain.key.KeyRect
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.listener.LongPressListener
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.InputMode.ModeEnglish.next
import com.kazumaproject.core.domain.state.PressedKey
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.domain.state.toTwoStateNumberReturnTargetOrNull
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.flick.FlickDirection as CoreFlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickGestureTracker
import com.kazumaproject.core.domain.flick.FlickTextPreviewEmitter
import com.kazumaproject.core.domain.flick.FlickTextPreviewListener
import com.kazumaproject.core.domain.flick.FlickTextSelection
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.ui.effect.Blur
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.ui.skin.AboveKeyFlickPopup
import com.kazumaproject.core.ui.input_mode_witch.InputModeSwitch
import com.kazumaproject.core.ui.input_mode_witch.TenKeySpecialKeyLabelScales
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.tenkey.databinding.KeyboardLayoutBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutActiveBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutActiveMaterialBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutActiveMaterialLightBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutMaterialBinding
import com.kazumaproject.tenkey.databinding.PopupLayoutMaterialLightBinding
import com.kazumaproject.tenkey.extensions.setPopUpWindowBottom
import com.kazumaproject.tenkey.extensions.setPopUpWindowCenter
import com.kazumaproject.tenkey.extensions.setPopUpWindowFlickBottom
import com.kazumaproject.tenkey.extensions.setPopUpWindowFlickLeft
import com.kazumaproject.tenkey.extensions.setPopUpWindowFlickRight
import com.kazumaproject.tenkey.extensions.setPopUpWindowFlickTop
import com.kazumaproject.tenkey.extensions.setPopUpWindowLeft
import com.kazumaproject.tenkey.extensions.setPopUpWindowRight
import com.kazumaproject.tenkey.extensions.setPopUpWindowTop
import com.kazumaproject.tenkey.extensions.setTenKeyTextEnglish
import com.kazumaproject.tenkey.extensions.setTenKeyTextJapanese
import com.kazumaproject.tenkey.extensions.setTenKeyTextJapaneseWithFlickGuide
import com.kazumaproject.tenkey.extensions.setTenKeyTextNumber
import com.kazumaproject.tenkey.extensions.setTenKeyTextWithFlickGuide
import com.kazumaproject.tenkey.extensions.setTenKeyTextWhenTapEnglish
import com.kazumaproject.tenkey.extensions.setTenKeyTextWhenTapJapanese
import com.kazumaproject.tenkey.extensions.setTenKeyTextWhenTapNumber
import com.kazumaproject.tenkey.extensions.setTextFlickBottomEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickBottomJapanese
import com.kazumaproject.tenkey.extensions.setTextFlickBottomNumber
import com.kazumaproject.tenkey.extensions.setTextFlickLeftEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickLeftJapanese
import com.kazumaproject.tenkey.extensions.setTextFlickLeftNumber
import com.kazumaproject.tenkey.extensions.setTextFlickRightEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickRightJapanese
import com.kazumaproject.tenkey.extensions.setTextFlickRightNumber
import com.kazumaproject.tenkey.extensions.setTextFlickTopEnglish
import com.kazumaproject.tenkey.extensions.setTextFlickTopJapanese
import com.kazumaproject.tenkey.extensions.setTextFlickTopNumber
import com.kazumaproject.tenkey.extensions.setTextTapEnglish
import com.kazumaproject.tenkey.extensions.setTextTapJapanese
import com.kazumaproject.tenkey.extensions.setTextTapNumber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@SuppressLint("ClickableViewAccessibility")
class TenKey(context: Context, attributeSet: AttributeSet) :
    ConstraintLayout(context, attributeSet), View.OnTouchListener, KeyboardFontAware {

    private data class BaseMargins(
        val start: Int,
        val top: Int,
        val end: Int,
        val bottom: Int
    )

    // ViewBinding for the main keyboard layout
    private val binding: KeyboardLayoutBinding

    private var geometry = KeyboardGeometry()
    private var geometryBaseHeight = 0
    private var geometryHeightListener: ((Int) -> Unit)? = null
    private var lastRequiredGeometryHeight = 0

    fun setKeyboardGeometry(value: KeyboardGeometry, baseHeightPx: Int = 0, onRequiredHeight: ((Int) -> Unit)? = null) {
        val next = value.copy(splitPercent = 0).normalized()
        if ((geometry.isDefault && next.isDefault) || (geometry == next && geometryBaseHeight == baseHeightPx)) {
            geometry = next
            geometryBaseHeight = baseHeightPx
            geometryHeightListener = onRequiredHeight
            return
        }
        cancelActiveTouch(KeyTouchCancelReason.PointerInterrupted)
        if (next.isDefault && !geometry.isDefault) {
            KeyboardViewGeometry.reset(geometryViews().map { KeyboardGeometryItem(it, KeyboardGeometryGroup.SINGLE) })
        }
        geometry = next
        geometryBaseHeight = baseHeightPx
        geometryHeightListener = onRequiredHeight
        lastRequiredGeometryHeight = 0
        requestLayout()
    }

    private fun geometryViews(): List<View> = listKeys.values.filterIsInstance<View>() + binding.sideKeySymbolModeContainer

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val requested = MeasureSpec.getSize(heightMeasureSpec)
        if (!geometry.isDefault && geometryBaseHeight > 0 && requested > geometryBaseHeight) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(geometryBaseHeight, MeasureSpec.EXACTLY))
            setMeasuredDimension(measuredWidth, requested)
        } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        spatialKeyRectsDirty = true
        val base = if (!geometry.isDefault && geometryBaseHeight > 0 && height > geometryBaseHeight) geometryBaseHeight else height
        super.onLayout(changed, left, top, right, top + base)
        if (geometry.isDefault) return
        val items = geometryViews().map { KeyboardGeometryItem(it, KeyboardGeometryGroup.SINGLE) }
        val result = KeyboardViewGeometry.apply(this, items, geometry, qwerty = false, baselineHeight = base.toFloat())
        val required = kotlin.math.ceil(result.requiredHeightPx.toDouble()).toInt().coerceAtLeast(base)
        if (required != lastRequiredGeometryHeight) {
            lastRequiredGeometryHeight = required
            post { geometryHeightListener?.invoke(required) }
        }
    }

    // KeyMap to decide which character to send on tap/flick
    private var keyMap: KeyMap

    // For handling long-press detection
    private var longPressJob: Job? = null
    private var isLongPressed = false

    // Track which key is currently pressed
    private lateinit var pressedKey: PressedKey
    private var independentMultiTouchEnabled = false
    private var independentMultiTouchForCurrentGesture = false
    private val deleteScrubberController = DeleteScrubberOverlayController(context)
    private var deleteScrubberPointerId: Int? = null
    private var activeLongPressPointerId: Int? = null
    private var legacyDownPointerId: Int? = null
    private var suppressPointersAfterScrubberUp = false
    private val lastPointerLocalX = mutableMapOf<Int, Float>()
    private val pointerPopups = mutableMapOf<Int, PointerPopups>()
    private var popupPointerId: Int? = null
    private var longPressPresentationShown = false
    private val independentTouches: IndependentKeyTouchDispatcher by lazy {
        IndependentKeyTouchDispatcher(
            view = this,
            scope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
            hitTest = ::pressedKeyByMotionEvent,
            threshold = { flickThresholdPx },
            thresholdShape = { flickThresholdShape },
            gestureProfile = { flickGestureProfile },
            longPressTimeout = { longPressTimeout },
            isExclusiveKey = ::isIndependentExclusiveKey,
            isExclusiveMode = { isCursorMode || isDeleteScrubberMode() },
            dispatch = { session, event ->
                withIndependentSession(session) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && !isCursorMode) {
                        flickTextPreviewEmitter.begin(resolveTextSelection(session.key, getGestureType(event, isRelease = true)))
                    }
                    onTouchLegacy(this, event)
                    if (event.actionMasked == MotionEvent.ACTION_UP) releasePointerPopups(session.pointerId)
                }
            },
            onLongPress = { session ->
                withIndependentSession(session) {
                    activeLongPressPointerId = session.pointerId
                    try {
                        longPressListener?.onLongPress(pressedKey.key)
                    } finally {
                        activeLongPressPointerId = null
                    }
                    if (!isDeleteScrubberMode() && independentTouches.contains(session)) onLongPressed()
                }
            },
            onCancel = { session, reason ->
                withIndependentSession(session) {
                    dismissAboveKeyFlickPopup()
                    resetLongPressAction()
                    releasePointerPopups(session.pointerId)
                }
                (getButtonFromKey(session.key) as? View)?.isPressed = false
                keyTouchCancelListener?.onKeyTouchCanceled(session.key, reason)
            },
            restore = ::restoreIndependentTouches
        )
    }


    // External listeners
    private var flickListener: FlickListener? = null
    private var spatialTouchListener: ((SpatialKeyTouch) -> Unit)? = null
    @Volatile
    var spatialTouchCollectionEnabled: Boolean = true
    private var spatialKeyRectsDirty: Boolean = true
    private val spatialKeyRectsCache = FloatArray(11 * 4)
    private var lastGestureDeltaX: Float = 0f
    private var lastGestureDeltaY: Float = 0f
    private var longPressListener: LongPressListener? = null
    private var keyTouchCancelListener: KeyTouchCancelListener? = null
    private var inputModeChangedListener: ((InputMode) -> Unit)? = null
    private var qwertyNumberModeRequestedListener: (() -> Unit)? = null
    private var attachedToWindowListener: (() -> Unit)? = null
    private val flickTextPreviewEmitter = FlickTextPreviewEmitter()

    private var flickSensitivity: Int = 100
    private var flickThresholdPx: Float = resolveFlickThresholdPx(flickSensitivity)
    private var flickThresholdShape: FlickThresholdShape = FlickThresholdShape.Radial
    private var flickGestureProfile: FlickGestureProfile = FlickGestureProfile.DEFAULT
    private val primaryGestureTracker = FlickGestureTracker()
    private var activeGestureTracker: FlickGestureTracker = primaryGestureTracker
    private var longPressTimeout: Long = ViewConfiguration.getLongPressTimeout().toLong()

    private var keySizeDelta = 0
    private var modeLetterSizes: Map<InputMode, Float> = emptyMap()
    private var modeGuideSizes: Map<InputMode, Float> = emptyMap()
    private var modeSmallKeySizes: Map<InputMode, Float> = emptyMap()

    private var isLanguageIconEnabled = true
    private var useThreeStateKeyboard = true
    private var useQwertyNumberWhenThreeStateOff = false
    private var twoStateNumberReturnTarget: TwoStateNumberReturnTarget =
        TwoStateNumberReturnTarget.Japanese

    /** ← REPLACED AtomicReference with StateFlow **/
    private val _currentInputMode = MutableStateFlow<InputMode>(InputMode.ModeJapanese)
    val currentInputMode: StateFlow<InputMode> = _currentInputMode
    private var lastAppliedInputMode: InputMode? = null

    // Popups: active (center) and directional
    private lateinit var popupWindowActive: PopupWindow
    private lateinit var bubbleViewActive: KeyWindowLayout
    private lateinit var popTextActive: MaterialTextView

    private lateinit var popupWindowLeft: PopupWindow
    private lateinit var bubbleViewLeft: KeyWindowLayout
    private lateinit var popTextLeft: MaterialTextView

    private lateinit var popupWindowTop: PopupWindow
    private lateinit var bubbleViewTop: KeyWindowLayout
    private lateinit var popTextTop: MaterialTextView

    private lateinit var popupWindowRight: PopupWindow
    private lateinit var bubbleViewRight: KeyWindowLayout
    private lateinit var popTextRight: MaterialTextView

    private lateinit var popupWindowBottom: PopupWindow
    private lateinit var bubbleViewBottom: KeyWindowLayout
    private lateinit var popTextBottom: MaterialTextView

    private lateinit var popupWindowCenter: PopupWindow
    private lateinit var bubbleViewCenter: KeyWindowLayout
    private lateinit var popTextCenter: MaterialTextView

    private var isJapaneseFlickGuideEnabled: Boolean = false
    private var isEnglishFlickGuideEnabled: Boolean = false
    private var isNumberFlickGuideEnabled: Boolean = false
    private var englishShiftState: TenKeyEnglishShiftState = TenKeyEnglishShiftState.DISABLED
    private var popupViewStyle = PopupViewStyle(100, 28f)
    private var showFlickPopup = true
    private var showLongPressPopup = true
    private var keyboardFontSnapshot = KeyboardFontSnapshot()
    private val aboveKeyFlickPopup = AboveKeyFlickPopup(font = { keyboardFontSnapshot })
    private val flickPopupOverlayHost = TenKeyPopupOverlayHost()

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        KeyboardFontApplicator.applyToTextViews(this, snapshot) { true }
        binding.keySwitchKeyMode.setKeyboardFont(snapshot)
        binding.sideKeySymbolModeContainer.setKeyboardFont(snapshot)
        applyPopupKeyboardFont()
        skinGuide?.setKeyboardFont(snapshot)
    }

    private fun applyPopupKeyboardFont() {
        if (!::popTextActive.isInitialized) return
        val popups = listOf(
            popTextActive, popTextLeft, popTextTop, popTextRight, popTextBottom, popTextCenter
        )
        popups.forEach { KeyboardFontApplicator.apply(it, keyboardFontSnapshot) }
    }

    private val cachedArrowRightDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_arrow_right_24
        )
    }

    private val cachedArrowLeftDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_arrow_left_24
        )
    }

    private val cachedSymbolDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            context, com.kazumaproject.core.R.drawable.symbol, keyboardFontSnapshot
        )

    private val cachedUndoDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.undo_24px
        )
    }

    private val cachedBackSpaceDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_backspace_24
        )
    }

    private val cachedSpaceDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_space_bar_24
        )
    }

    private val cachedNumberSmallDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            context, com.kazumaproject.core.R.drawable.number_small, keyboardFontSnapshot
        )

    private val cachedKanaDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            context, com.kazumaproject.core.R.drawable.kana_small, keyboardFontSnapshot
        )

    private val cachedOpenBracketDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            context, com.kazumaproject.core.R.drawable.open_bracket, keyboardFontSnapshot
        )

    private val cachedLanguageDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.language_24dp
        )
    }

    private val cachedContentCopyDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.content_copy_24dp
        )
    }

    private val cachedContentCutDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.content_cut_24dp
        )
    }

    private val cachedContentShareDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_share_24
        )
    }

    private val cachedContentSelectDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.text_select_start_24dp
        )
    }

    private val cachedEnglishDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            context, com.kazumaproject.core.R.drawable.english_small, keyboardFontSnapshot
        )

    private val cachedShiftDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.shift_24px
        )
    }

    private val cachedShiftFillDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.shift_fill_24px
        )
    }

    private val cachedCapsLockDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.caps_lock
        )
    }


    // Map each Key enum to its corresponding View (Button/ImageButton/Switch)
    private var listKeys: Map<Key, Any>

    private var isCursorMode = false
    private val baseKeyMargins: MutableMap<Int, BaseMargins> = mutableMapOf()

    // Theme Variables (Initialized with defaults)
    private var themeMode: String = "default"
    private var isNightMode: Boolean = false
    private var isDynamicColorEnabled: Boolean = false
    private var customBgColor: Int = Color.WHITE
    private var customKeyColor: Int = Color.LTGRAY
    private var customSpecialKeyColor: Int = Color.GRAY
    private var customKeyTextColor: Int = Color.BLACK
    private var customSpecialKeyTextColor: Int = Color.BLACK
    private var liquidGlassEnable: Boolean = false
    private var liquidGlassKeyAlphaEnable: Int = 255
    private var customBorderEnable: Boolean = false
    private var customBorderColor: Int = Color.BLACK

    /** ← NEW: scope tied to this view; cancel it on detach **/
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val skinLongPress = com.kazumaproject.core.ui.skin.SkinLongPressPresentation()
    private var skinGuide: com.kazumaproject.core.ui.skin.SkinGuidePopup? = null
    private var keyboardSkinId = KeyboardSkinId.DEFAULT
    private val popupSkinId get() = keyboardSkinId.popupSkinId

    init {
        // Inflate the keyboard layout with ViewBinding (root is <merge>, so attachToParent = true)
        val inflater = LayoutInflater.from(context)
        binding = KeyboardLayoutBinding.inflate(inflater, this)
        // Initialize keyMap
        keyMap = KeyMap()

        // Build the map from Key enum to actual View references
        listKeys = mapOf(
            Key.KeyA to binding.key1,
            Key.KeyKA to binding.key2,
            Key.KeySA to binding.key3,
            Key.KeyTA to binding.key4,
            Key.KeyNA to binding.key5,
            Key.KeyHA to binding.key6,
            Key.KeyMA to binding.key7,
            Key.KeyYA to binding.key8,
            Key.KeyRA to binding.key9,
            Key.KeyWA to binding.key11,
            Key.KeyKutouten to binding.key12,
            Key.KeyDakutenSmall to binding.keySmallLetter,
            Key.SideKeyPreviousChar to binding.keyReturn,
            Key.SideKeyCursorLeft to binding.keySoftLeft,
            Key.SideKeyCursorRight to binding.keyMoveCursorRight,
            Key.SideKeyInputMode to binding.keySwitchKeyMode,
            Key.SideKeyDelete to binding.keyDelete,
            Key.SideKeySpace to binding.keySpace,
            Key.SideKeyEnter to binding.keyEnter
        )
        captureBaseKeyMargins()

        // Make all key views non-focusable so touches go directly to onTouch
        setViewsNotFocusable()

        // Initially display Japanese text on main keys
        setJapaneseTextFor(binding.key12)

        // Set default drawable for small/dakuten key
        setBackgroundSmallLetterKey()

        // Attach this view as its own touch listener
        this.setOnTouchListener(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            this.focusable = View.NOT_FOCUSABLE
        } else {
            this.isFocusable = false
        }

        scope.launch {
            currentInputMode.collect { inputMode ->
                Log.d("TenKey", "currentInputMode: $inputMode")
                if (lastAppliedInputMode == inputMode) return@collect
                // Whenever inputMode changes, update all keys and switch UI
                applyInputModePresentation(inputMode)
            }
        }
    }

    private fun setPopupViewTheme(
        isDynamicColorsEnable: Boolean,
        isDarkMode: Boolean,
        inflater: LayoutInflater
    ) {
        if (isDynamicColorsEnable) {
            if (isDarkMode) {
                val activeBinding =
                    PopupLayoutActiveMaterialBinding.inflate(inflater, null, false)
                popupWindowActive = PopupWindow(
                    activeBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewActive = activeBinding.bubbleLayoutActive
                bubbleViewActive.skinId = keyboardSkinId
                popTextActive = activeBinding.popupTextActive
                val leftBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
                popupWindowLeft = PopupWindow(
                    leftBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewLeft = leftBinding.bubbleLayout
                bubbleViewLeft.skinId = keyboardSkinId
                popTextLeft = leftBinding.popupText
            } else {
                val activeBinding =
                    PopupLayoutActiveMaterialLightBinding.inflate(inflater, null, false)
                popupWindowActive = PopupWindow(
                    activeBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewActive = activeBinding.bubbleLayoutActive
                bubbleViewActive.skinId = keyboardSkinId
                popTextActive = activeBinding.popupTextActive
                val leftBinding =
                    PopupLayoutMaterialLightBinding.inflate(inflater, null, false)
                popupWindowLeft = PopupWindow(
                    leftBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewLeft = leftBinding.bubbleLayout
                bubbleViewLeft.skinId = keyboardSkinId
                popTextLeft = leftBinding.popupText
            }
        } else {
            val activeBinding = PopupLayoutActiveBinding.inflate(inflater, null, false)
            popupWindowActive = PopupWindow(
                activeBinding.root,
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                false
            )
            bubbleViewActive = activeBinding.bubbleLayoutActive
            bubbleViewActive.skinId = keyboardSkinId
            popTextActive = activeBinding.popupTextActive

            val leftBinding = PopupLayoutBinding.inflate(inflater, null, false)
            popupWindowLeft = PopupWindow(
                leftBinding.root,
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                false
            )
            bubbleViewLeft = leftBinding.bubbleLayout
            bubbleViewLeft.skinId = keyboardSkinId
            popTextLeft = leftBinding.popupText
        }

        // --- Top popup ---
        if (isDynamicColorsEnable) {
            if (isDarkMode) {
                val topBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
                popupWindowTop = PopupWindow(
                    topBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewTop = topBinding.bubbleLayout
                bubbleViewTop.skinId = keyboardSkinId
                popTextTop = topBinding.popupText
            } else {
                val topBinding =
                    PopupLayoutMaterialLightBinding.inflate(inflater, null, false)
                popupWindowTop = PopupWindow(
                    topBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewTop = topBinding.bubbleLayout
                bubbleViewTop.skinId = keyboardSkinId
                popTextTop = topBinding.popupText
            }
        } else {
            val topBinding = PopupLayoutBinding.inflate(inflater, null, false)
            popupWindowTop = PopupWindow(
                topBinding.root, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, false
            )
            bubbleViewTop = topBinding.bubbleLayout
            bubbleViewTop.skinId = keyboardSkinId
            popTextTop = topBinding.popupText
        }

        // --- Right popup ---
        if (isDynamicColorsEnable) {
            if (isDarkMode) {
                val rightBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
                popupWindowRight = PopupWindow(
                    rightBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewRight = rightBinding.bubbleLayout
                bubbleViewRight.skinId = keyboardSkinId
                popTextRight = rightBinding.popupText
            } else {
                val rightBinding =
                    PopupLayoutMaterialLightBinding.inflate(inflater, null, false)
                popupWindowRight = PopupWindow(
                    rightBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewRight = rightBinding.bubbleLayout
                bubbleViewRight.skinId = keyboardSkinId
                popTextRight = rightBinding.popupText
            }
        } else {
            val rightBinding = PopupLayoutBinding.inflate(inflater, null, false)
            popupWindowRight = PopupWindow(
                rightBinding.root,
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                false
            )
            bubbleViewRight = rightBinding.bubbleLayout
            bubbleViewRight.skinId = keyboardSkinId
            popTextRight = rightBinding.popupText
        }

        // --- Bottom popup ---
        if (isDynamicColorsEnable) {
            if (isDarkMode) {
                val bottomBinding =
                    PopupLayoutMaterialBinding.inflate(inflater, null, false)
                popupWindowBottom = PopupWindow(
                    bottomBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewBottom = bottomBinding.bubbleLayout
                bubbleViewBottom.skinId = keyboardSkinId
                popTextBottom = bottomBinding.popupText
            } else {
                val bottomBinding =
                    PopupLayoutMaterialLightBinding.inflate(inflater, null, false)
                popupWindowBottom = PopupWindow(
                    bottomBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewBottom = bottomBinding.bubbleLayout
                bubbleViewBottom.skinId = keyboardSkinId
                popTextBottom = bottomBinding.popupText
            }
        } else {
            val bottomBinding = PopupLayoutBinding.inflate(inflater, null, false)
            popupWindowBottom = PopupWindow(
                bottomBinding.root,
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                false
            )
            bubbleViewBottom = bottomBinding.bubbleLayout
            bubbleViewBottom.skinId = keyboardSkinId
            popTextBottom = bottomBinding.popupText
        }

        // --- Center popup (for long‐press + flick previews) ---
        if (isDynamicColorsEnable) {
            if (isDarkMode) {
                val centerBinding =
                    PopupLayoutMaterialBinding.inflate(inflater, null, false)
                popupWindowCenter = PopupWindow(
                    centerBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewCenter = centerBinding.bubbleLayout
                bubbleViewCenter.skinId = keyboardSkinId
                popTextCenter = centerBinding.popupText
            } else {
                val centerBinding =
                    PopupLayoutMaterialLightBinding.inflate(inflater, null, false)
                popupWindowCenter = PopupWindow(
                    centerBinding.root,
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    false
                )
                bubbleViewCenter = centerBinding.bubbleLayout
                bubbleViewCenter.skinId = keyboardSkinId
                popTextCenter = centerBinding.popupText
            }
        } else {
            val centerBinding = PopupLayoutBinding.inflate(inflater, null, false)
            popupWindowCenter = PopupWindow(
                centerBinding.root,
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT,
                false
            )
            bubbleViewCenter = centerBinding.bubbleLayout
            bubbleViewCenter.skinId = keyboardSkinId
            popTextCenter = centerBinding.popupText
        }
        configureGuideWindows()
        applyPopupTextSize()
        applyPopupColors()
        applyPopupKeyboardFont()
    }

    private fun configureGuideWindows() {
        // A guide can still cover the next key while Android removes its window.
        // All touches belong to the keyboard, including the next finger down.
        for (popup in arrayOf(
            popupWindowActive, popupWindowLeft, popupWindowTop,
            popupWindowRight, popupWindowBottom, popupWindowCenter,
        )) {
            popup.isTouchable = false
            popup.disableAnimations()
        }
    }

    private fun setCustomPopupViewTheme(inflater: LayoutInflater) {
        val activeBinding = PopupLayoutActiveBinding.inflate(inflater, null, false)
        popupWindowActive = PopupWindow(
            activeBinding.root,
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            false
        )
        bubbleViewActive = activeBinding.bubbleLayoutActive
        bubbleViewActive.skinId = keyboardSkinId
        popTextActive = activeBinding.popupTextActive
        val activeColor = manipulateColor(customSpecialKeyColor, 1.2f)
        bubbleViewActive.setBubbleColor(activeColor)
        popTextActive.setTextColor(customSpecialKeyTextColor)

        val leftBinding = PopupLayoutBinding.inflate(inflater, null, false)
        popupWindowLeft = PopupWindow(
            leftBinding.root,
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            false
        )
        bubbleViewLeft = leftBinding.bubbleLayout
        bubbleViewLeft.skinId = keyboardSkinId
        popTextLeft = leftBinding.popupText
        bubbleViewLeft.setBubbleColor(customSpecialKeyColor)
        popTextLeft.setTextColor(customSpecialKeyTextColor)

        // --- Top popup ---
        val topBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
        popupWindowTop = PopupWindow(
            topBinding.root,
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            false
        )
        bubbleViewTop = topBinding.bubbleLayout
        bubbleViewTop.skinId = keyboardSkinId
        popTextTop = topBinding.popupText
        bubbleViewTop.setBubbleColor(customSpecialKeyColor)
        popTextTop.setTextColor(customSpecialKeyTextColor)

        // --- Right popup ---
        val rightBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
        popupWindowRight = PopupWindow(
            rightBinding.root,
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            false
        )
        bubbleViewRight = rightBinding.bubbleLayout
        bubbleViewRight.skinId = keyboardSkinId
        popTextRight = rightBinding.popupText
        bubbleViewRight.setBubbleColor(customSpecialKeyColor)
        popTextRight.setTextColor(customSpecialKeyTextColor)

        // --- Bottom popup ---
        val bottomBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
        popupWindowBottom = PopupWindow(
            bottomBinding.root, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, false
        )
        bubbleViewBottom = bottomBinding.bubbleLayout
        bubbleViewBottom.skinId = keyboardSkinId
        popTextBottom = bottomBinding.popupText
        bubbleViewBottom.setBubbleColor(customSpecialKeyColor)
        popTextBottom.setTextColor(customSpecialKeyTextColor)

        // --- Center popup (for long‐press + flick previews) ---
        val centerBinding = PopupLayoutMaterialBinding.inflate(inflater, null, false)
        popupWindowCenter = PopupWindow(
            centerBinding.root, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, false
        )
        bubbleViewCenter = centerBinding.bubbleLayout
        bubbleViewCenter.skinId = keyboardSkinId
        popTextCenter = centerBinding.popupText
        bubbleViewCenter.setBubbleColor(customSpecialKeyColor)
        popTextCenter.setTextColor(customSpecialKeyTextColor)
        configureGuideWindows()
        applyPopupTextSize()
        applyPopupColors()
        applyPopupKeyboardFont()
    }

    fun setKeyPopupVisibility(
        showFlickPopup: Boolean,
        showLongPressPopup: Boolean,
        showFlickPopupAboveKey: Boolean = false,
    ) {
        val aboveKeyEnabled = showFlickPopup && showFlickPopupAboveKey
        if (this.showFlickPopup == showFlickPopup && this.showLongPressPopup == showLongPressPopup &&
            aboveKeyFlickPopup.isEnabled == aboveKeyEnabled
        ) return
        this.showFlickPopup = showFlickPopup
        this.showLongPressPopup = showLongPressPopup
        aboveKeyFlickPopup.isEnabled = aboveKeyEnabled
        cancelActiveTouch(KeyTouchCancelReason.PointerInterrupted)
    }

    fun applyPopupViewStyle(style: PopupViewStyle) {
        popupViewStyle = style.clamped()
        applyPopupTextSize()
        applyPopupColors()
    }

    private fun applyPopupTextSize() {
        if (!::popTextActive.isInitialized) return
        listOf(
            popTextActive,
            popTextLeft,
            popTextTop,
            popTextRight,
            popTextBottom,
            popTextCenter
        ).forEach { textView ->
            textView.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                popupViewStyle.textSizeSp.coerceIn(8f, 48f)
            )
        }
    }

    private fun applyPopupColors() {
        if (!::bubbleViewActive.isInitialized || !::popTextActive.isInitialized) return
        popupViewStyle.backgroundColor?.let { backgroundColor ->
            listOf(
                bubbleViewActive,
                bubbleViewLeft,
                bubbleViewTop,
                bubbleViewRight,
                bubbleViewBottom,
                bubbleViewCenter
            ).forEach { bubbleView ->
                bubbleView.setBubbleColor(backgroundColor)
            }
        }
        popupViewStyle.textColor?.let { textColor ->
            listOf(
                popTextActive,
                popTextLeft,
                popTextTop,
                popTextRight,
                popTextBottom,
                popTextCenter
            ).forEach { textView ->
                textView.setTextColor(textColor)
            }
        }
        popupViewStyle.selectionColor?.let { bubbleViewActive.setBubbleColor(it) }
        popupViewStyle.selectionTextColor?.let { popTextActive.setTextColor(it) }
    }

    fun setLanguageEnableKeyState(state: Boolean) {
        this.isLanguageIconEnabled = state
    }

    fun getEnglishShiftState(): TenKeyEnglishShiftState = englishShiftState

    /**
     * Updates TenKey English pre-input Shift / CapsLock presentation and character output case.
     */
    fun setEnglishShiftState(state: TenKeyEnglishShiftState) {
        val stateChanged = englishShiftState != state
        englishShiftState = state
        if (currentInputMode.value == InputMode.ModeEnglish &&
            !isCursorMode &&
            binding.key11.visibility == View.VISIBLE
        ) {
            if (stateChanged) {
                refreshCharacterButtonLabelsForCurrentMode()
            }
            applyEnglishSmallLetterKeyPresentation()
        }
    }

    private fun englishShiftSmallLetterDrawable(): Drawable? = when (englishShiftState) {
        TenKeyEnglishShiftState.DISABLED -> null
        TenKeyEnglishShiftState.OFF -> cachedShiftDrawable
        TenKeyEnglishShiftState.ONE_SHOT -> cachedShiftFillDrawable
        TenKeyEnglishShiftState.LOCKED -> cachedCapsLockDrawable
    }

    private fun applyEnglishShiftSmallLetterKeyIfActive(): Boolean {
        if (currentInputMode.value != InputMode.ModeEnglish || !englishShiftState.isShiftModeEnabled) {
            return false
        }
        binding.keySmallLetter.setImageDrawable(englishShiftSmallLetterDrawable())
        return true
    }

    private fun applyEnglishSmallLetterKeyPresentation() {
        if (englishShiftState.isShiftModeEnabled) {
            binding.keySmallLetter.setImageDrawable(englishShiftSmallLetterDrawable())
            return
        }
        if (isLanguageIconEnabled) {
            binding.keySmallLetter.setImageDrawable(cachedLanguageDrawable)
        } else {
            KeyboardFontGlyphDrawable.setImageDrawable(
                binding.keySmallLetter,
                cachedEnglishDrawable,
                keyboardFontSnapshot
            )
            applySmallLetterKeySize()
        }
    }

    /** Applies independent center/guide overrides, retaining legacy sizes for missing modes. */
    fun setModeLetterSizes(letterSizes: Map<InputMode, Float>, guideSizes: Map<InputMode, Float>) {
        modeLetterSizes = letterSizes.toMap()
        modeGuideSizes = guideSizes.toMap()
        refreshCharacterButtonLabelsForCurrentMode()
        applySmallLetterKeySize()
    }

    private fun refreshCharacterButtonLabelsForCurrentMode() {
        if (isCursorMode || binding.key11.visibility != View.VISIBLE) return
        val mode = currentInputMode.value
        characterButtons().forEach { button ->
            when (mode) {
                InputMode.ModeJapanese -> setJapaneseTextFor(button)
                InputMode.ModeEnglish -> setEnglishTextFor(button)
                InputMode.ModeNumber -> setNumberTextFor(button)
            }
            button.setCompoundDrawables(null, null, null, null)
        }
    }

    /** Applies independent sp text sizes for the small/modifier key (`゛゜小大`, `a/A`, `()[]`). */
    fun setModeSmallKeySizes(smallKeySizes: Map<InputMode, Float>) {
        modeSmallKeySizes = smallKeySizes.toMap()
        applySmallLetterKeySize()
    }

    /** Sets the shared size for the main keys (key1 to key12), in sp. */
    fun setKeyLetterSize(size: Float) {
        binding.apply {
            val keyButtons = listOf(
                key1, key2, key3, key4, key5, key6,
                key7, key8, key9, key11, key12
            )
            keyButtons.forEach { button ->
                button.textSize = size
            }
        }
    }

    /**
     * Sets key width/height scaling by adjusting the margins of each key view.
     * 100 keeps the current layout, a smaller value shrinks keys, and a larger value expands
     * them until the gaps between keys are minimized.
     */
    fun setKeySizeScale(widthScalePercent: Int, heightScalePercent: Int) {
        scalableKeyViews().forEach { keyView ->
            val params = keyView.layoutParams as? LayoutParams ?: return@forEach
            val baseMargins = baseKeyMargins[keyView.id] ?: return@forEach

            params.marginStart = scaleMargin(baseMargins.start, widthScalePercent)
            params.topMargin = scaleMargin(baseMargins.top, heightScalePercent)
            params.marginEnd = scaleMargin(baseMargins.end, widthScalePercent)
            params.bottomMargin = scaleMargin(baseMargins.bottom, heightScalePercent)
            keyView.layoutParams = params
        }
        requestLayout()
    }

    /**
     * Sets the padding delta to keySize Delta.
     * @param delta The delta value from preference.
     */
    fun setKeyLetterSizeDelta(delta: Int) {
        this.keySizeDelta = delta
    }

    private fun captureBaseKeyMargins() {
        scalableKeyViews().forEach { keyView ->
            val params = keyView.layoutParams as? LayoutParams ?: return@forEach
            baseKeyMargins[keyView.id] = BaseMargins(
                start = params.marginStart,
                top = params.topMargin,
                end = params.marginEnd,
                bottom = params.bottomMargin
            )
        }
    }

    private fun scalableKeyViews(): List<View> {
        return binding.run {
            listOf(
                key1,
                key2,
                key3,
                key4,
                key5,
                key6,
                key7,
                key8,
                key9,
                key11,
                key12,
                keySmallLetter,
                keyReturn,
                keySoftLeft,
                keyMoveCursorRight,
                sideKeySymbolModeContainer,
                keySwitchKeyMode,
                keyDelete,
                keySpace,
                keyEnter
            )
        }
    }

    private fun scaleMargin(baseMargin: Int, scalePercent: Int): Int {
        val clampedScale = scalePercent.coerceIn(60, 140)
        val scaledMargin = when {
            clampedScale >= 100 -> {
                val reduceRatio = (clampedScale - 100) / 40f
                baseMargin * (1f - reduceRatio)
            }

            else -> {
                val expandRatio = (100 - clampedScale) / 40f
                baseMargin * (1f + (expandRatio * 1.5f))
            }
        }

        return scaledMargin.roundToInt().coerceAtLeast(0)
    }

    private fun setMaterialYouTheme(
        isDarkMode: Boolean,
        isDynamicColorEnable: Boolean
    ) {
        if (!isDynamicColorEnable) {
            val tint = ColorStateList.valueOf(
                ContextCompat.getColor(context, com.kazumaproject.core.R.color.black)
            )
            ImageViewCompat.setImageTintList(binding.keyEnter, tint)
            return
        }
        binding.apply {
            val centerRes = if (isDarkMode)
                com.kazumaproject.core.R.drawable.ten_keys_center_bg_material
            else
                com.kazumaproject.core.R.drawable.ten_keys_center_bg_material_light

            val sideRes = if (isDarkMode)
                com.kazumaproject.core.R.drawable.ten_keys_side_bg_material
            else
                com.kazumaproject.core.R.drawable.ten_keys_side_bg_material_light

            val roundRes = if (isDarkMode)
                com.kazumaproject.core.R.drawable.round_key_bg_material
            else
                com.kazumaproject.core.R.drawable.round_key_bg_material_light
            // 中央キー
            listOf(
                key1, key2, key3, key4, key5, key6,
                key7, key8, key9, keySmallLetter, key11, key12
            ).forEach { btn ->
                // getDrawable→mutate でインスタンスを複製
                btn.background = ContextCompat
                    .getDrawable(context, centerRes)
                    ?.mutate()
                if (liquidGlassEnable) {
                    btn.setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }

            // サイドキー
            listOf(
                keyReturn, keySoftLeft,
                keyDelete, keyMoveCursorRight, keySpace,

                ).forEach { btn ->
                btn.background = ContextCompat
                    .getDrawable(context, sideRes)
                    ?.mutate()
                if (liquidGlassEnable) {
                    btn.setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
            sideKeySymbolModeContainer.setKeyBackground(
                ContextCompat.getDrawable(context, sideRes)?.mutate()
            )
            if (liquidGlassEnable) {
                sideKeySymbolModeContainer.setKeyDrawableAlpha(liquidGlassKeyAlphaEnable)
            }

            keyEnter.background = ContextCompat
                .getDrawable(context, roundRes)

            keyEnter.setDrawableAlpha(liquidGlassKeyAlphaEnable)

            keySwitchKeyMode.background = ContextCompat
                .getDrawable(context, roundRes)

            keySwitchKeyMode.setDrawableAlpha(liquidGlassKeyAlphaEnable)
        }
    }

    /**
     * 動的な色指定によるニューモーフィズムテーマの適用
     * @param targetColor 適用したいメインカラー (例: Color.parseColor("#E0E5EC"))
     */
    fun setDynamicNeumorphismTheme(targetColor: Int) {
        val density = context.resources.displayMetrics.density
        val radius = 8f * density // 角丸の半径 (8dp)

        // 文字色を背景の明るさに応じて自動決定（白 または 黒）
        val textColor =
            if (androidx.core.graphics.ColorUtils.calculateLuminance(targetColor) > 0.5) {
                ContextCompat.getColor(context, com.kazumaproject.core.R.color.black)
            } else {
                ContextCompat.getColor(context, com.kazumaproject.core.R.color.white)
            }
        val textTint = ColorStateList.valueOf(textColor)

        // 背景色をセット（キーと同化させるため）
        this.setBackgroundColor(targetColor)

        binding.apply {
            // 中央キー、サイドキー、Enterキーなど全てに適用
            // （サイドキーだけ色を変えたい場合は別の引数を渡して getDynamicNeumorphDrawable を呼ぶ）
            val commonDrawable = getDynamicNeumorphDrawable(targetColor, radius)

            // 各ボタンに適用 (Drawableはmutateしないと状態が共有されてバグる可能性があるが、
            // 今回は都度生成関数を呼ぶか、定数ならmutateする。
            // ここではループ内で「同じ設定」でいいなら共通インスタンスの `constantState.newDrawable()` を使うとメモリ効率が良い)

            val keys = listOf(
                key1, key2, key3, key4, key5, key6,
                key7, key8, key9, keySmallLetter, key11, key12,
                keyReturn, keySoftLeft,
                keyDelete, keyMoveCursorRight, keySpace, keyEnter, keySwitchKeyMode
            )

            keys.forEach { view ->
                // 新しいDrawableインスタンスを生成してセット
                // (全て同じ色なら同じDrawableインスタンスを使い回しても良いが、サイズが違うとstretchされるため注意)
                view.background = getDynamicNeumorphDrawable(targetColor, radius)

                if (view is MaterialTextView || view is AppCompatButton) {
                    (view as? MaterialTextView)?.setTextColor(textColor)
                    (view as? AppCompatButton)?.setTextColor(textColor)
                }
                if (view is AppCompatImageButton) {
                    ImageViewCompat.setImageTintList(view, textTint)
                }
            }
            sideKeySymbolModeContainer.setKeyBackground(getDynamicNeumorphDrawable(targetColor, radius))
            sideKeySymbolModeContainer.setKeyTint(textTint)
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
        // Always dismiss active popups before recreating popup instances or restoring colors.
        flickPopupOverlayHost.dismissAll()
        if (::popupWindowActive.isInitialized) { hideAllPopWindow() }
        if (pointerPopups.isNotEmpty()) cancelActiveTouch(KeyTouchCancelReason.PointerInterrupted)
        skinColorRestorer.beforeSkinChange(this.keyboardSkinId, skinId)
        this.keyboardSkinId = skinId
        this.themeMode = themeMode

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
        this.liquidGlassKeyAlphaEnable = if (liquidGlassEnable) liquidGlassKeyAlphaEnable.coerceIn(0, 255) else 255

        val inflater = LayoutInflater.from(context)

        when (this.themeMode) {
            "default" -> {
                setPopupViewTheme(
                    isDynamicColorsEnable = isDynamicColorEnabled,
                    isDarkMode = isNightMode,
                    inflater = inflater
                )
                setBackgroundColor(Color.TRANSPARENT)
                setMaterialYouTheme(this.isNightMode, true)
            }


            "custom" -> {
                setCustomPopupViewTheme(inflater)

                setFullCustomNeumorphismTheme(
                    backgroundColor = customBgColor,
                    normalKeyColor = customKeyColor,
                    specialKeyColor = customSpecialKeyColor,
                    normalKeyTextColor = customKeyTextColor,
                    specialKeyTextColor = customSpecialKeyTextColor,
                    borderWidth = borderWidth
                )
                applyPopupTextSize()
                applyPopupColors()
            }

            else -> {
                setPopupViewTheme(
                    isDynamicColorsEnable = isDynamicColorEnabled,
                    isDarkMode = isNightMode,
                    inflater = inflater
                )
                setBackgroundColor(Color.TRANSPARENT)
                setMaterialYouTheme(this.isNightMode, true)
            }
        }
        applyPopupKeyboardFont()
        val modeLabelColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.specialText
        binding.keySwitchKeyMode.setSkinModeLabelColors(
            selectedColor = modeLabelColor,
            idleColor = modeLabelColor?.let { ColorUtils.setAlphaComponent(it, 150) },
        )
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
                key1, key2, key3, key4, key5, key6,
                key7, key8, key9, key11, key12, keySmallLetter
            )

            val specialKeys = listOf(
                keyReturn, keySoftLeft,
                keyDelete, keyMoveCursorRight, keySpace, keyEnter,
                keySwitchKeyMode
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

                if (view is MaterialTextView) view.setTextColor(normalColorStateList)
                if (view is AppCompatButton) view.setTextColor(normalColorStateList)

                if (view is AppCompatImageButton) {
                    ImageViewCompat.setImageTintList(view, normalColorStateList)
                }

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
                ImageViewCompat.setImageTintList(view, specialColorStateList)
                view.setDrawableAlpha(liquidGlassKeyAlphaEnable)
            }
            sideKeySymbolModeContainer.apply {
                if (customBorderEnable) {
                    setKeySolidColor(customSpecialKeyColor)
                    setKeyBorder(customBorderColor, borderWidth)
                } else {
                    setKeyBackground(specialDrawableState?.newDrawable()?.mutate())
                }
                setKeyTint(specialColorStateList)
                setKeyDrawableAlpha(liquidGlassKeyAlphaEnable)
            }
            KeyboardSkinRegistry.find(keyboardSkinId)?.let { skin ->
                val spaceConvertStyle = skin.spaceConvertKeyStyle()
                keySpace.background = skin.keyDrawable(resources,
                    role = spaceConvertStyle.role)
                ImageViewCompat.setImageTintList(keySpace,
                    ColorStateList.valueOf(spaceConvertStyle.textColor))
                if (skin.hasActionKey) {
                    keyEnter.background = skin.keyDrawable(resources,
                        role = com.kazumaproject.core.ui.skin.SkinKeyRole.ACTION)
                    ImageViewCompat.setImageTintList(keyEnter, ColorStateList.valueOf(skin.palette.actionText))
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
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { return it.keyDrawable(resources, role = role) }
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
     * 詳細な色指定によるニューモーフィズムテーマの適用
     *
     * @param backgroundColor 全体の背景色および「通常キー」の背景色
     * @param specialKeyColor 「特殊キー（Enter, Deleteなど）」の背景色
     * @param normalKeyTextColor 通常キーの文字・アイコン色
     * @param specialKeyTextColor 特殊キーの文字・アイコン色
     */
    fun setCustomNeumorphismTheme(
        backgroundColor: Int,
        specialKeyColor: Int,
        normalKeyTextColor: Int,
        specialKeyTextColor: Int
    ) {
        val density = context.resources.displayMetrics.density
        val radius = 8f * density // 角丸の半径 (8dp)

        // 1. 全体の背景色を設定
        this.setBackgroundColor(backgroundColor)

        binding.apply {
            // --- キーの分類リスト定義 ---
            val normalKeys = listOf(
                key1, key2, key3, key4, key5, key6,
                key7, key8, key9, key11, key12, keySmallLetter
            )

            val specialKeys = listOf(
                keyReturn, keySoftLeft,
                keyDelete, keyMoveCursorRight, keySpace, keyEnter,
                keySwitchKeyMode
            )

            // --- 色の適用処理 ---

            // 2. 通常キーへの適用
            val normalDrawableState =
                getDynamicNeumorphDrawable(backgroundColor, radius).constantState

            // ★修正: 単色のColorStateListを作成して強制適用する
            val normalColorStateList = ColorStateList.valueOf(normalKeyTextColor)

            normalKeys.forEach { view ->
                view.background = normalDrawableState?.newDrawable()?.mutate()

                // テキストカラーの適用 (ColorStateListを使う)
                if (view is MaterialTextView) view.setTextColor(normalColorStateList)
                if (view is AppCompatButton) view.setTextColor(normalColorStateList)

                // アイコンTintの適用
                if (view is AppCompatImageButton) {
                    ImageViewCompat.setImageTintList(view, normalColorStateList)
                }
            }

            // 3. 特殊キーへの適用
            val specialDrawableState =
                getDynamicNeumorphDrawable(specialKeyColor, radius).constantState

            // ★修正: 単色のColorStateListを作成して強制適用する
            val specialColorStateList = ColorStateList.valueOf(specialKeyTextColor)

            specialKeys.forEach { view ->
                view.background = specialDrawableState?.newDrawable()?.mutate()

                // テキストカラーの適用 (ColorStateListを使う)
                if (view is MaterialTextView) view.setTextColor(specialColorStateList)
                if (view is AppCompatButton) view.setTextColor(specialColorStateList)

                // アイコンTintの適用
                if (view is AppCompatImageButton) {
                    ImageViewCompat.setImageTintList(view, specialColorStateList)
                }
            }
            sideKeySymbolModeContainer.apply {
                setKeyBackground(specialDrawableState?.newDrawable()?.mutate())
                setKeyTint(specialColorStateList)
            }
        }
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

    fun setCurrentMode(inputMode: InputMode) {
        if (independentMultiTouchForCurrentGesture && currentInputMode.value != inputMode) {
            cancelActiveTouch(KeyTouchCancelReason.PointerInterrupted)
        }
        Log.d("setCurrentMode", "$inputMode")
        lastAppliedInputMode = null
        _currentInputMode.update { inputMode }
    }

    /** Allow setting an external FlickListener **/
    fun setOnFlickListener(flickListener: FlickListener) {
        this.flickListener = flickListener
    }

    fun setOnSpatialTouchListener(listener: ((SpatialKeyTouch) -> Unit)?) {
        this.spatialTouchListener = listener
    }

    fun setOnFlickTextPreviewListener(listener: FlickTextPreviewListener?) {
        flickTextPreviewEmitter.listener = listener
    }

    /** Allow setting an external LongPressListener **/
    fun setOnLongPressListener(longPressListener: LongPressListener) {
        this.longPressListener = longPressListener
    }

    fun setOnKeyTouchCancelListener(listener: KeyTouchCancelListener?) {
        keyTouchCancelListener = listener
    }

    fun setOnInputModeChangedListener(listener: (InputMode) -> Unit) {
        this.inputModeChangedListener = listener
    }

    fun setOnQwertyNumberModeRequestedListener(listener: (() -> Unit)?) {
        qwertyNumberModeRequestedListener = listener
    }

    fun setOnAttachedToWindowListener(listener: (() -> Unit)?) {
        attachedToWindowListener = listener
    }

    /** Padding setters for side keys (symbol, cursors, delete, enter, previous char) **/
    fun setPaddingToSideKeySymbol(paddingSize: Int) {
        binding.sideKeySymbolModeContainer.setIconPadding(paddingSize)
    }

    fun setSpecialKeyLabelScalePercent(percent: Int) {
        setSpecialKeyLabelScales(TenKeySpecialKeyLabelScales.uniform(percent))
    }

    fun setSpecialKeyLabelScales(scales: TenKeySpecialKeyLabelScales) {
        val min = TenKeySpecialKeyLabelScales.MIN_PERCENT
        val max = TenKeySpecialKeyLabelScales.MAX_PERCENT
        binding.keySwitchKeyMode.setTenKeyLabelScales(
            threeStateScale = scales.threeStateModePercent.coerceIn(min, max) / 100f,
            twoStateScale = scales.twoStateModePercent.coerceIn(min, max) / 100f,
            twoStateKanaReturnScale = scales.twoStateKanaReturnPercent.coerceIn(min, max) / 100f,
            twoStateEnglishReturnScale = scales.twoStateEnglishReturnPercent.coerceIn(min, max) / 100f,
        )
        binding.sideKeySymbolModeContainer.setLabelScales(
            numberScale = scales.numberKeyPercent.coerceIn(min, max) / 100f,
            symbolScale = scales.symbolKeyPercent.coerceIn(min, max) / 100f,
        )
    }

    fun setTwoStateNumberReturnTarget(target: TwoStateNumberReturnTarget) {
        twoStateNumberReturnTarget = target
        binding.keySwitchKeyMode.setInputMode(
            inputMode = currentInputMode.value,
            isGojuon = false,
            useThreeStateKeyboard = useThreeStateKeyboard,
            twoStateNumberReturnTarget = target,
        )
    }

    fun setUseThreeStateKeyboard(enabled: Boolean, numberSymbolKeyGapDp: Int = 4) {
        useThreeStateKeyboard = enabled
        binding.sideKeySymbolModeContainer.setUseThreeStateKeyboard(enabled, numberSymbolKeyGapDp)
        binding.keySwitchKeyMode.setInputMode(
            inputMode = currentInputMode.value,
            isGojuon = false,
            useThreeStateKeyboard = enabled,
            twoStateNumberReturnTarget = twoStateNumberReturnTarget
        )
        requestLayout()
    }

    fun setUseQwertyNumberWhenThreeStateOff(enabled: Boolean) {
        useQwertyNumberWhenThreeStateOff = enabled
    }

    fun setTextToMoveCursorMode(cursorMode: Boolean) {
        if (cursorMode) {
            setKeysCursorMoveMode()
        } else {
            handleCurrentInputModeSwitch(currentInputMode.value)
        }
        if (cursorMode) aboveKeyFlickPopup.dismissAll()
        this.isCursorMode = cursorMode
    }

    fun setTextToAllButtonsFromSelectMode(isSelecMode: Boolean) {
        if (isSelecMode) {
            setKeysTextsInSelectMode()
        } else {
            handleCurrentInputModeSwitch(currentInputMode.value)
        }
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
        val pointerId = activeLongPressPointerId
            ?: legacyDownPointerId
            ?: if (::pressedKey.isInitialized && pressedKey.key == Key.SideKeyDelete) pressedKey.pointer else return false
        val initialX = lastPointerLocalX[pointerId]
            ?: (binding.keyDelete.left + binding.keyDelete.width * 0.5f)
        aboveKeyFlickPopup.dismissAll()
        hideAllPopWindow()
        skinGuide?.dismiss()
        flickTextPreviewEmitter.cancel()
        longPressJob?.cancel()
        longPressJob = null
        val siblings = listKeys.values.filterIsInstance<View>()
        val colors = resolveDeleteScrubberColors()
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
        suppressPointersAfterScrubberUp = false
        deleteScrubberController.cancel(notifyListener = true)
    }

    private fun resolveDeleteScrubberColors(): DeleteScrubberThemeColors {
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val trackBase = if (themeMode == "custom") {
            customSpecialKeyColor
        } else {
            null
        }
        return DeleteScrubberThemeColors.resolveDefault(
            context = context,
            isDark = isDark,
            trackBaseColor = trackBase,
        )
    }

    private fun handleDeleteScrubberTouchEvent(event: MotionEvent): Boolean {
        val trackedId = deleteScrubberPointerId
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val index = trackedId?.let(event::findPointerIndex)?.takeIf { it >= 0 } ?: 0
                deleteScrubberController.onPointerMove(event.getX(index))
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
                deleteScrubberController.onPointerUp(event)
                if (independentMultiTouchForCurrentGesture) {
                    independentTouches.cancelAll(KeyTouchCancelReason.PointerInterrupted)
                }
                longPressJob?.cancel()
                longPressJob = null
                isLongPressed = false
                resetAllKeys()
                lastPointerLocalX.clear()
                if (::pressedKey.isInitialized) {
                    pressedKey = pressedKey.copy(key = Key.NotSelected)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveTouch(KeyTouchCancelReason.ActionCancel)
            }
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (deleteScrubberController.isRendering) {
            deleteScrubberController.draw(canvas)
        }
    }

    /** Clean up references when view is detached **/
    private fun release() {
        cancelDeleteScrubberMode()
        lastPointerLocalX.clear()
        cancelActiveTouch(KeyTouchCancelReason.DetachedFromWindow)
        flickTextPreviewEmitter.cancel()
        flickTextPreviewEmitter.listener = null
        longPressJob?.cancel()
        longPressJob = null
        isCursorMode = false
        // The IME service reuses this view across input-view detach/attach cycles, including
        // rotation. Keep service-owned listeners until the service replaces the view; only
        // transient touch state is cancelled here.
    }

    fun cancelTenKeyScope() {
        if (independentMultiTouchForCurrentGesture) cancelActiveTouch(KeyTouchCancelReason.DetachedFromWindow)
        scope.coroutineContext.cancelChildren()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        enableUnbufferedPointerDispatch()
        attachedToWindowListener?.invoke()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE || !isShown) {
            cancelActiveTouch(KeyTouchCancelReason.ViewHidden)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            cancelActiveTouch(KeyTouchCancelReason.ViewHidden)
        }
    }

    /** Intercept all touch events so we can handle them manually in onTouch **/
    override fun onInterceptTouchEvent(event: MotionEvent?): Boolean {
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setIndependentMultiTouchEnabled(enabled: Boolean) {
        independentMultiTouchEnabled = enabled
    }

    override fun onTouch(view: View?, event: MotionEvent?): Boolean {
        if (view == null || event == null || visibility != View.VISIBLE) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                legacyDownPointerId = event.getPointerId(event.actionIndex)
                suppressPointersAfterScrubberUp = false
                lastPointerLocalX.clear()
                lastPointerLocalX[event.getPointerId(event.actionIndex)] = event.getX(event.actionIndex)
                enableUnbufferedDispatchForDown(event)
                independentMultiTouchForCurrentGesture = independentMultiTouchEnabled
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                lastPointerLocalX[event.getPointerId(event.actionIndex)] = event.getX(event.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    lastPointerLocalX[event.getPointerId(i)] = event.getX(i)
                }
            }
        }
        if (isDeleteScrubberMode()) {
            return handleDeleteScrubberTouchEvent(event)
        }
        if (suppressPointersAfterScrubberUp) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                suppressPointersAfterScrubberUp = false
                lastPointerLocalX.clear()
            }
            return true
        }
        if (independentMultiTouchForCurrentGesture && event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelActiveTouch(KeyTouchCancelReason.ActionCancel)
            return true
        }
        val handled = if (independentMultiTouchForCurrentGesture) {
            independentTouches.onTouch(event)
        } else {
            onTouchLegacy(view, event)
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            lastPointerLocalX.remove(event.getPointerId(event.actionIndex))
        } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            legacyDownPointerId = null
            lastPointerLocalX.clear()
        }
        return handled
    }

    private fun onTouchLegacy(view: View?, event: MotionEvent?): Boolean {
        if (view != null && event != null) {
            if (view.visibility != View.VISIBLE) {
                return false
            }
            when (event.action and MotionEvent.ACTION_MASK) {
                MotionEvent.ACTION_DOWN -> {
                    if (popupSkinId != KeyboardSkinId.DEFAULT) hideAllPopWindow()
                    skinGuide?.dismiss()
                    clearLongPressPresentation()
                    val key = pressedKeyByMotionEvent(event, 0)
                    flickListener?.onFlick(GestureType.Down, key, null)

                    val (initialX, initialY) = getRawCoordinates(event, event.actionIndex)
                    pressedKey = PressedKey(key = key, pointer = 0, initialX = initialX, initialY = initialY)
                    activeGestureTracker.reset(0f, 0f, event.eventTime)

                    if (isCursorMode) {
                        flickTextPreviewEmitter.cancel()
                        return true
                    }

                    flickTextPreviewEmitter.begin(
                        resolveTextSelection(key, GestureType.Tap)
                    )

                    setKeyPressed()
                    showAboveKeyFlickPopup(GestureType.Tap)
                    longPressJob = scope.launch {
                        delay(longPressTimeout)
                        if (pressedKey.key != Key.NotSelected) {
                            longPressListener?.onLongPress(pressedKey.key)
                            if (!isDeleteScrubberMode()) {
                                isLongPressed = true
                                onLongPressed()
                            }
                        }
                    }
                    return false
                }

                MotionEvent.ACTION_UP -> {
                    if (isCursorMode) {
                        dismissAboveKeyFlickPopup()
                        resetLongPressAction(animateLabels = true)
                        val viewToRelease: View? = when (pressedKey.key) {
                            Key.SideKeySpace -> binding.keySpace
                            else -> null
                        }
                        viewToRelease?.let { key ->
                            key.isPressed = false
                            flickListener?.onFlick(
                                gestureType = GestureType.Tap,
                                key = pressedKey.key,
                                char = null
                            )
                        }
                        handleCurrentInputModeSwitch(currentInputMode.value)
                        isCursorMode = false
                        return false
                    }

                    // Priority #1: resolve gesture and dispatch character to IME before UI cleanup.
                    if (pressedKey.pointer == event.getPointerId(event.actionIndex)) {
                        val gestureType = getGestureType(event, isRelease = true)
                        dispatchResolvedGesture(pressedKey.key, gestureType)
                    }
                    dismissAboveKeyFlickPopup()
                    resetLongPressAction(animateLabels = true)
                    resetAllKeys()
                    hideActiveFlickPopup()
                    val button = getButtonFromKey(pressedKey.key)
                    button?.let {
                        if (it is AppCompatButton) {
                            // ← UPDATE: use state flow's value to set text after finger-up
                            setTextForMode(it, currentInputMode.value)
                        }
                        if (it is AppCompatImageButton && currentInputMode.value == InputMode.ModeNumber && it == binding.keySmallLetter) {
                            setNumberSmallKeyPresentation()
                        }
                    }
                    return false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isCursorMode) {
                        // sensitivity threshold in pixels
                        val threshold = 16f

                        // 1) get the tracked pointer index
                        val pointer = pressedKey.pointer

                        // 2) read its current raw X–Y
                        val (currentX, currentY) = getRawCoordinates(event, pointer)

                        // 3) compute delta since last origin
                        val dx = currentX - pressedKey.initialX
                        val dy = currentY - pressedKey.initialY

                        // 4) only handle if movement exceeds threshold and one axis dominates
                        if (abs(dx) > abs(dy) && abs(dx) > threshold) {
                            // horizontal move
                            if (dx < 0f) {
                                flickListener?.onFlick(GestureType.Tap, Key.SideKeyCursorLeft, null)
                            } else {
                                flickListener?.onFlick(
                                    GestureType.Tap,
                                    Key.SideKeyCursorRight,
                                    null
                                )
                            }
                            // reset origin to avoid repeated triggers
                            pressedKey = pressedKey.copy(initialX = currentX, initialY = currentY)
                        } else if (abs(dy) > abs(dx) && abs(dy) > threshold) {
                            // vertical move
                            if (dy < 0f) {
                                flickListener?.onFlick(
                                    GestureType.FlickTop,
                                    Key.SideKeyCursorLeft,
                                    null
                                )
                            } else {
                                flickListener?.onFlick(
                                    GestureType.FlickBottom,
                                    Key.SideKeyCursorRight,
                                    null
                                )
                            }
                            // reset origin
                            pressedKey = pressedKey.copy(initialX = currentX, initialY = currentY)
                        }

                        return true
                    }

                    val gestureType = if (event.pointerCount == 1) {
                        getGestureType(event, 0)
                    } else {
                        getGestureType(event, pressedKey.pointer)
                    }
                    flickTextPreviewEmitter.update(
                        resolveTextSelection(pressedKey.key, gestureType)
                    )
                    when (gestureType) {
                        GestureType.Null -> {}
                        GestureType.Down -> {}
                        GestureType.Tap -> {
                            if (!isLongPressed) showAboveKeyFlickPopup(GestureType.Tap)
                            setTapInActionMove()
                        }
                        GestureType.FlickLeft, GestureType.FlickTop, GestureType.FlickRight, GestureType.FlickBottom -> setFlickInActionMove(
                            gestureType
                        )
                    }
                    return false
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    dismissAboveKeyFlickPopup()
                    if (isLongPressed) {
                        hideAllPopWindow()
                        if (!hasOtherLongPress()) Blur.removeBlurEffect(this)
                    }
                    hideActiveFlickPopup()
                    longPressJob?.cancel()
                    if (isCursorMode) {
                        return true
                    }
                    Log.d(
                        "TenKey: ACTION_POINTER_DOWN",
                        "called $pressedKey ${binding.keySmallLetter.drawable == cachedLanguageDrawable}"
                    )
                    if (pressedKey.key == Key.SideKeySymbol ||
                        pressedKey.key == Key.SideKeyNumberMode ||
                        pressedKey.key == Key.SideKeyInputMode ||
                        (pressedKey.key == Key.KeyDakutenSmall && binding.keySmallLetter.drawable == cachedLanguageDrawable)
                    ) {
                        return true
                    }
                    if (event.pointerCount == 2) {
                        isLongPressed = false
                        val pointer = event.getPointerId(event.actionIndex)
                        val key = pressedKeyByMotionEvent(event, pointer)
                        val gestureType2 = getGestureType(
                            event, if (pointer == 0) 1 else 0, isRelease = true
                        )
                        if (pressedKey.key == Key.KeyDakutenSmall && currentInputMode.value == InputMode.ModeNumber) {
                            setNumberSmallKeyPresentation()
                        }
                        dispatchResolvedGesture(pressedKey.key, gestureType2)
                        (getButtonFromKey(pressedKey.key) as? AppCompatButton)?.let { button ->
                            setTextForMode(button, currentInputMode.value)
                        }
                        val (initialX, initialY) = getRawCoordinates(event, event.actionIndex)
                        pressedKey = pressedKey.copy(
                            key = key, pointer = pointer, initialX = initialX, initialY = initialY
                        )
                        activeGestureTracker.reset(0f, 0f, event.eventTime)
                        setKeyPressed()
                        showAboveKeyFlickPopup(GestureType.Tap)
                        flickTextPreviewEmitter.begin(
                            resolveTextSelection(key, GestureType.Tap)
                        )
                        longPressJob = scope.launch {
                            delay(longPressTimeout)
                            if (pressedKey.key != Key.NotSelected) {
                                longPressListener?.onLongPress(pressedKey.key)
                                if (!isDeleteScrubberMode()) {
                                    isLongPressed = true
                                    onLongPressed()
                                }
                            }
                        }
                    }
                    return false
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.pointerCount == 2) {
                        if (pressedKey.pointer == event.getPointerId(event.actionIndex)) {
                            dismissAboveKeyFlickPopup()
                            resetLongPressAction()
                            if (isCursorMode) return true
                            val gestureType = getGestureType(
                                event, event.getPointerId(event.actionIndex), isRelease = true
                            )
                            Log.d("TenKey: ACTION_POINTER_UP", "called [${pressedKey.key}]")
                            dispatchResolvedGesture(pressedKey.key, gestureType)
                            val button = getButtonFromKey(pressedKey.key)
                            button?.let {
                                if (it is AppCompatButton) {
                                    it.isPressed = false
                                    setTextForMode(it, currentInputMode.value)
                                }
                            }
                            pressedKey = pressedKey.copy(key = Key.NotSelected)
                            hideActiveFlickPopup()
                        }
                        return false
                    }
                    return false
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelActiveTouch(KeyTouchCancelReason.ActionCancel)
                    return true
                }

                else -> return false
            }
        }
        return false
    }

    /** Display state has the same lifetime and owner as its pointer's recognizer. */
    private class PointerPopups(
        val popupWindowActive: PopupWindow,
        val bubbleViewActive: KeyWindowLayout,
        val popTextActive: MaterialTextView,
        val popupWindowLeft: PopupWindow,
        val bubbleViewLeft: KeyWindowLayout,
        val popTextLeft: MaterialTextView,
        val popupWindowTop: PopupWindow,
        val bubbleViewTop: KeyWindowLayout,
        val popTextTop: MaterialTextView,
        val popupWindowRight: PopupWindow,
        val bubbleViewRight: KeyWindowLayout,
        val popTextRight: MaterialTextView,
        val popupWindowBottom: PopupWindow,
        val bubbleViewBottom: KeyWindowLayout,
        val popTextBottom: MaterialTextView,
        val popupWindowCenter: PopupWindow,
        val bubbleViewCenter: KeyWindowLayout,
        val popTextCenter: MaterialTextView,
        var guide: com.kazumaproject.core.ui.skin.SkinGuidePopup? = null,
    )


    private fun capturePopups() = PointerPopups(
        popupWindowActive,
        bubbleViewActive,
        popTextActive,
        popupWindowLeft,
        bubbleViewLeft,
        popTextLeft,
        popupWindowTop,
        bubbleViewTop,
        popTextTop,
        popupWindowRight,
        bubbleViewRight,
        popTextRight,
        popupWindowBottom,
        bubbleViewBottom,
        popTextBottom,
        popupWindowCenter,
        bubbleViewCenter,
        popTextCenter,
        skinGuide,
    )

    private fun usePopups(popups: PointerPopups) {
        popupWindowActive = popups.popupWindowActive
        bubbleViewActive = popups.bubbleViewActive
        popTextActive = popups.popTextActive
        popupWindowLeft = popups.popupWindowLeft
        bubbleViewLeft = popups.bubbleViewLeft
        popTextLeft = popups.popTextLeft
        popupWindowTop = popups.popupWindowTop
        bubbleViewTop = popups.bubbleViewTop
        popTextTop = popups.popTextTop
        popupWindowRight = popups.popupWindowRight
        bubbleViewRight = popups.bubbleViewRight
        popTextRight = popups.popTextRight
        popupWindowBottom = popups.popupWindowBottom
        bubbleViewBottom = popups.bubbleViewBottom
        popTextBottom = popups.popTextBottom
        popupWindowCenter = popups.popupWindowCenter
        bubbleViewCenter = popups.bubbleViewCenter
        popTextCenter = popups.popTextCenter
        skinGuide = popups.guide
    }

    private fun createPointerPopups(): PointerPopups {
        val previous = capturePopups()
        try {
            skinGuide = null
            if (themeMode == "custom") {
                setCustomPopupViewTheme(LayoutInflater.from(context))
            } else {
                setPopupViewTheme(isDynamicColorEnabled, isNightMode, LayoutInflater.from(context))
            }
            return capturePopups()
        } finally {
            usePopups(previous)
        }
    }

    private fun releasePointerPopups(pointerId: Int) {
        pointerPopups.remove(pointerId)?.let { popups ->
            popups.guide?.dismiss()
            flickPopupOverlayHost.dismiss(popups.bubbleViewActive)
            popups.popupWindowActive.hide()
            popups.popupWindowLeft.hide()
            popups.popupWindowTop.hide()
            popups.popupWindowRight.hide()
            popups.popupWindowBottom.hide()
            popups.popupWindowCenter.hide()
        }
    }

    private fun hasOtherLongPress(): Boolean = independentMultiTouchForCurrentGesture &&
        independentTouches.activeSessions.any { it.pointerId != popupPointerId && it.isLongPressed }

    private fun showLongPressPresentation(guide: View?) {
        if (!independentMultiTouchForCurrentGesture || !longPressPresentationShown) {
            skinLongPress.show(this, popupSkinId, guide)
            longPressPresentationShown = true
        }
    }

    private fun clearLongPressPresentation(animated: Boolean = false) {
        if (hasOtherLongPress()) return
        skinLongPress.clear(animated)
        longPressPresentationShown = false
    }

    private inline fun withIndependentSession(session: IndependentKeyTouchSession, action: () -> Unit) {
        val previousPopups = capturePopups()
        val previousPopupPointerId = popupPointerId
        val popups = pointerPopups.getOrPut(session.pointerId) { createPointerPopups() }
        popupPointerId = session.pointerId
        usePopups(popups)
        val previousThreshold = flickThresholdPx
        val previousShape = flickThresholdShape
        val previousProfile = flickGestureProfile
        val previousTracker = activeGestureTracker
        val previousTimeout = longPressTimeout
        pressedKey = session.pressedKey
        longPressJob = session.longPressJob
        isLongPressed = session.isLongPressed
        flickThresholdPx = session.thresholdPx
        flickThresholdShape = session.thresholdShape
        flickGestureProfile = session.gestureProfile
        activeGestureTracker = session.gestureTracker
        longPressTimeout = session.longPressTimeoutMillis
        try {
            action()
        } finally {
            session.pressedKey = pressedKey
            session.longPressJob = longPressJob
            session.isLongPressed = isLongPressed
            flickThresholdPx = previousThreshold
            flickThresholdShape = previousShape
            flickGestureProfile = previousProfile
            activeGestureTracker = previousTracker
            longPressTimeout = previousTimeout
            popups.guide = skinGuide
            usePopups(previousPopups)
            popupPointerId = previousPopupPointerId
            if (independentMultiTouchForCurrentGesture) {
                restoreIndependentTouches(independentTouches.activeSessions, null)
            }
        }
    }

    private fun isIndependentExclusiveKey(key: Key): Boolean =
        key == Key.SideKeySymbol || key == Key.SideKeyInputMode || key == Key.SideKeyNumberMode ||
            (key == Key.KeyDakutenSmall && binding.keySmallLetter.drawable == cachedLanguageDrawable)

    private fun restoreIndependentTouches(
        sessions: List<IndependentKeyTouchSession>,
        focused: IndependentKeyTouchSession?
    ) {
        resetAllKeys()
        sessions.forEach { session -> (getButtonFromKey(session.key) as? View)?.isPressed = true }
    }

    private fun cancelActiveTouch(reason: KeyTouchCancelReason) {
        if (deleteScrubberController.isActive || deleteScrubberPointerId != null) {
            deleteScrubberPointerId = null
            suppressPointersAfterScrubberUp = false
            deleteScrubberController.cancel(notifyListener = true)
        }
        legacyDownPointerId = null
        lastPointerLocalX.clear()
        if (independentMultiTouchForCurrentGesture) {
            independentTouches.cancelAll(reason)
            if (::pressedKey.isInitialized) pressedKey = pressedKey.copy(key = Key.NotSelected)
        }

        skinGuide?.dismiss()
        clearLongPressPresentation()
        flickTextPreviewEmitter.cancel()
        aboveKeyFlickPopup.dismissAll()
        pointerPopups.keys.toList().forEach(::releasePointerPopups)
        flickPopupOverlayHost.dismissAll()
        resetLongPressAction()
        resetAllKeys()

        hideActiveFlickPopup()

        if (::pressedKey.isInitialized && pressedKey.key != Key.NotSelected) {
            keyTouchCancelListener?.onKeyTouchCanceled(pressedKey.key, reason)
            pressedKey = pressedKey.copy(key = Key.NotSelected)
        }

        if (isCursorMode) {
            handleCurrentInputModeSwitch(currentInputMode.value)
        }
        isCursorMode = false
    }

    /** Handle orientation changes by re‐applying text on all keys **/
    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        newConfig?.apply {
            if (orientation == Configuration.ORIENTATION_PORTRAIT || orientation == Configuration.ORIENTATION_LANDSCAPE) {
                setTextToAllButtons()
            }
        }
    }

    fun setFlickSensitivityValue(sensitivity: Int) {
        flickSensitivity = sensitivity.coerceIn(1, 200)
        flickThresholdPx = resolveFlickThresholdPx(flickSensitivity)
    }

    fun setFlickThresholdShape(shape: FlickThresholdShape) {
        flickThresholdShape = shape
    }

    fun setFlickGestureProfile(profile: FlickGestureProfile) {
        flickGestureProfile = profile.normalized()
    }

    fun setLongPressTimeout(timeoutMillis: Long) {
        longPressTimeout = timeoutMillis.coerceIn(100L, 2000L)
    }

    private fun setTextToAllButtons() {
        characterButtons().forEach { setTextForMode(it, currentInputMode.value) }
    }

    /** Determine which Key enum corresponds to the touch coordinates **/
    private fun pressedKeyByMotionEvent(event: MotionEvent, pointer: Int): Key {
        val (x, y) = getRawCoordinates(event, pointer)

        if (!geometry.isDefault) {
            val location = IntArray(2).also(::getLocationOnScreen)
            val sx = (screenWidth().toFloat() / width.coerceAtLeast(1)).takeIf { it > 0f } ?: 1f
            val sy = (screenHeight().toFloat() / height.coerceAtLeast(1)).takeIf { it > 0f } ?: 1f
            val localX = (x - location[0]) / sx
            val localY = (y - location[1]) / sy
            val candidates = listKeys.entries.mapNotNull { (key, value) -> (value as? View)?.let { key to it } }
                .filter { it.second.visibility == View.VISIBLE }
            val symbol = binding.sideKeySymbolModeContainer
            if (symbol.visibility == View.VISIBLE && KeyboardViewGeometry.containsParentPoint(symbol, localX, localY)) {
                val local = KeyboardViewGeometry.parentToLocal(symbol, localX, localY)
                return if (useThreeStateKeyboard || (local?.first ?: 0f) >= symbol.width / 2f) Key.SideKeySymbol else Key.SideKeyNumberMode
            }
            candidates.firstOrNull { KeyboardViewGeometry.containsParentPoint(it.second, localX, localY) }?.let { return it.first }
            return candidates.minByOrNull { (_, view) ->
                val (cx, cy) = KeyboardViewGeometry.centerInParent(view)
                (localX - cx) * (localX - cx) + (localY - cy) * (localY - cy)
            }?.first ?: Key.NotSelected
        }

        val keyRects = listOf(
            KeyRect(
                Key.SideKeyPreviousChar,
                binding.keyReturn.layoutXPosition(),
                binding.keyReturn.layoutYPosition(),
                binding.keyReturn.layoutXPosition() + binding.keyReturn.screenWidth(),
                binding.keyReturn.layoutYPosition() + binding.keyReturn.screenHeight()
            ), KeyRect(
                Key.KeyA,
                binding.key1.layoutXPosition(),
                binding.key1.layoutYPosition(),
                binding.key1.layoutXPosition() + binding.key1.screenWidth(),
                binding.key1.layoutYPosition() + binding.key1.screenHeight()
            ), KeyRect(
                Key.KeyKA,
                binding.key2.layoutXPosition(),
                binding.key2.layoutYPosition(),
                binding.key2.layoutXPosition() + binding.key2.screenWidth(),
                binding.key2.layoutYPosition() + binding.key2.screenHeight()
            ), KeyRect(
                Key.KeySA,
                binding.key3.layoutXPosition(),
                binding.key3.layoutYPosition(),
                binding.key3.layoutXPosition() + binding.key3.screenWidth(),
                binding.key3.layoutYPosition() + binding.key3.screenHeight()
            ), KeyRect(
                Key.SideKeyDelete,
                binding.keyDelete.layoutXPosition(),
                binding.keyDelete.layoutYPosition(),
                binding.keyDelete.layoutXPosition() + binding.keyDelete.screenWidth(),
                binding.keyDelete.layoutYPosition() + binding.keyDelete.screenHeight()
            ), KeyRect(
                Key.SideKeyCursorLeft,
                binding.keySoftLeft.layoutXPosition(),
                binding.keySoftLeft.layoutYPosition(),
                binding.keySoftLeft.layoutXPosition() + binding.keySoftLeft.screenWidth(),
                binding.keySoftLeft.layoutYPosition() + binding.keySoftLeft.screenHeight()
            ), KeyRect(
                Key.KeyTA,
                binding.key4.layoutXPosition(),
                binding.key4.layoutYPosition(),
                binding.key4.layoutXPosition() + binding.key4.screenWidth(),
                binding.key4.layoutYPosition() + binding.key4.screenHeight()
            ), KeyRect(
                Key.KeyNA,
                binding.key5.layoutXPosition(),
                binding.key5.layoutYPosition(),
                binding.key5.layoutXPosition() + binding.key5.screenWidth(),
                binding.key5.layoutYPosition() + binding.key5.screenHeight()
            ), KeyRect(
                Key.KeyHA,
                binding.key6.layoutXPosition(),
                binding.key6.layoutYPosition(),
                binding.key6.layoutXPosition() + binding.key6.screenWidth(),
                binding.key6.layoutYPosition() + binding.key6.screenHeight()
            ), KeyRect(
                Key.SideKeyCursorRight,
                binding.keyMoveCursorRight.layoutXPosition(),
                binding.keyMoveCursorRight.layoutYPosition(),
                binding.keyMoveCursorRight.layoutXPosition() + binding.keyMoveCursorRight.screenWidth(),
                binding.keyMoveCursorRight.layoutYPosition() + binding.keyMoveCursorRight.screenHeight()
            ), KeyRect(
                Key.KeyMA,
                binding.key7.layoutXPosition(),
                binding.key7.layoutYPosition(),
                binding.key7.layoutXPosition() + binding.key7.screenWidth(),
                binding.key7.layoutYPosition() + binding.key7.screenHeight()
            ), KeyRect(
                Key.KeyYA,
                binding.key8.layoutXPosition(),
                binding.key8.layoutYPosition(),
                binding.key8.layoutXPosition() + binding.key8.screenWidth(),
                binding.key8.layoutYPosition() + binding.key8.screenHeight()
            ), KeyRect(
                Key.KeyRA,
                binding.key9.layoutXPosition(),
                binding.key9.layoutYPosition(),
                binding.key9.layoutXPosition() + binding.key9.screenWidth(),
                binding.key9.layoutYPosition() + binding.key9.screenHeight()
            ), KeyRect(
                Key.SideKeySpace,
                binding.keySpace.layoutXPosition(),
                binding.keySpace.layoutYPosition(),
                binding.keySpace.layoutXPosition() + binding.keySpace.screenWidth(),
                binding.keySpace.layoutYPosition() + binding.keySpace.screenHeight()
            ), KeyRect(
                Key.SideKeyInputMode,
                binding.keySwitchKeyMode.layoutXPosition(),
                binding.keySwitchKeyMode.layoutYPosition(),
                binding.keySwitchKeyMode.layoutXPosition() + binding.keySwitchKeyMode.screenWidth(),
                binding.keySwitchKeyMode.layoutYPosition() + binding.keySwitchKeyMode.screenHeight()
            ), KeyRect(
                Key.KeyDakutenSmall,
                binding.keySmallLetter.layoutXPosition(),
                binding.keySmallLetter.layoutYPosition(),
                binding.keySmallLetter.layoutXPosition() + binding.keySmallLetter.screenWidth(),
                binding.keySmallLetter.layoutYPosition() + binding.keySmallLetter.screenHeight()
            ), KeyRect(
                Key.KeyWA,
                binding.key11.layoutXPosition(),
                binding.key11.layoutYPosition(),
                binding.key11.layoutXPosition() + binding.key11.screenWidth(),
                binding.key11.layoutYPosition() + binding.key11.screenHeight()
            ), KeyRect(
                Key.KeyKutouten,
                binding.key12.layoutXPosition(),
                binding.key12.layoutYPosition(),
                binding.key12.layoutXPosition() + binding.key12.screenWidth(),
                binding.key12.layoutYPosition() + binding.key12.screenHeight()
            ), KeyRect(
                Key.SideKeyEnter,
                binding.keyEnter.layoutXPosition(),
                binding.keyEnter.layoutYPosition(),
                binding.keyEnter.layoutXPosition() + binding.keyEnter.screenWidth(),
                binding.keyEnter.layoutYPosition() + binding.keyEnter.screenHeight()
            )
        ) + sideKeySymbolModeKeyRects()

        return TenKeyHitTest.resolveKey(x, y, keyRects)
    }

    private fun sideKeySymbolModeKeyRects(): List<KeyRect> {
        val container = binding.sideKeySymbolModeContainer
        val left = container.layoutXPosition()
        val top = container.layoutYPosition()
        val right = left + container.screenWidth()
        val bottom = top + container.screenHeight()
        if (useThreeStateKeyboard) {
            return listOf(KeyRect(Key.SideKeySymbol, left, top, right, bottom))
        }
        val centerX = left + (container.screenWidth() / 2)
        return listOf(
            KeyRect(Key.SideKeyNumberMode, left, top, centerX, bottom),
            KeyRect(Key.SideKeySymbol, centerX, top, right, bottom)
        )
    }

    /**
     * フリックガイド表示のオン/オフを切り替える
     */
    fun setFlickGuideEnabled(enabled: Boolean) {
        setFlickGuideEnabled(
            japaneseEnabled = enabled,
            englishEnabled = false,
            numberEnabled = false
        )
    }

    fun setFlickGuideEnabled(
        japaneseEnabled: Boolean,
        englishEnabled: Boolean,
        numberEnabled: Boolean
    ) {
        isJapaneseFlickGuideEnabled = japaneseEnabled
        isEnglishFlickGuideEnabled = englishEnabled
        isNumberFlickGuideEnabled = numberEnabled
        // 現在のモードに合わせてキー表示を再描画
        handleCurrentInputModeSwitch(currentInputMode.value)
    }

    private fun setJapaneseTextFor(button: AppCompatButton) {
        if (isJapaneseFlickGuideEnabled) {
            button.setTenKeyTextJapaneseWithFlickGuide(
                button.id,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor
            )
        } else {
            button.setTenKeyTextJapanese(
                button.id,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor
            )
        }
        applyModeLetterSize(button, InputMode.ModeJapanese)
    }

    private fun setEnglishTextFor(button: AppCompatButton) {
        val keyInfo = keyForCharacterButton(button)
            ?.let { keyMap.getKeyInfoEnglish(it, false) as? KeyInfo.KeyTapFlickInfo }
        if (isEnglishFlickGuideEnabled && keyInfo != null) {
            button.setTenKeyTextWithFlickGuide(
                keyInfo = keyInfo,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor,
                uppercase = englishShiftState.isUppercase
            )
        } else {
            button.setTenKeyTextEnglish(
                button.id,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor,
                lowercase = englishShiftState.isLowercaseLabels
            )
        }
        applyModeLetterSize(button, InputMode.ModeEnglish)
    }

    private fun setNumberTextFor(button: AppCompatButton) {
        val keyInfo = keyForCharacterButton(button)
            ?.let { keyMap.getKeyInfoNumber(it, false) as? KeyInfo.KeyTapFlickInfo }
        if (isNumberFlickGuideEnabled && keyInfo != null) {
            button.setTenKeyTextWithFlickGuide(
                keyInfo = keyInfo,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor
            )
        } else {
            button.setTenKeyTextNumber(
                button.id,
                delta = keySizeDelta,
                modeTheme = themeMode,
                colorTextInt = customKeyTextColor
            )
        }
        applyModeLetterSize(button, InputMode.ModeNumber)
    }

    private fun setTextForMode(button: AppCompatButton, inputMode: InputMode) {
        when (inputMode) {
            InputMode.ModeJapanese -> setJapaneseTextFor(button)
            InputMode.ModeEnglish -> setEnglishTextFor(button)
            InputMode.ModeNumber -> setNumberTextFor(button)
        }
    }

    private fun applyModeLetterSize(button: AppCompatButton, mode: InputMode) {
        val legacyCenterPx = button.textSize
        modeLetterSizes[mode]?.let { button.textSize = it }
        val guideEnabled = when (mode) {
            InputMode.ModeJapanese -> isJapaneseFlickGuideEnabled
            InputMode.ModeEnglish -> isEnglishFlickGuideEnabled
            InputMode.ModeNumber -> isNumberFlickGuideEnabled
        }
        // Japanese punctuation and compact numeric labels show alternatives even without full guides.
        val hasVisibleGuide = guideEnabled || mode == InputMode.ModeNumber ||
            (mode == InputMode.ModeJapanese && button.id == R.id.key_12)
        if (!hasVisibleGuide || (mode !in modeLetterSizes && mode !in modeGuideSizes)) return
        val label = button.text as? android.text.Spanned ?: return
        val center = label.getSpans(0, label.length, android.text.Annotation::class.java)
            .firstOrNull { it.key == "tenkey" && it.value == "center" } ?: return
        val updated = android.text.SpannableString(label)
        val relativeSpans = label.getSpans(0, label.length, android.text.style.RelativeSizeSpan::class.java)
        val explicitGuidePx = modeGuideSizes[mode]?.let {
            android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                it, resources.displayMetrics)
        }
        val centerStart = label.getSpanStart(center)
        val centerEnd = label.getSpanEnd(center)
        relativeSpans.forEach {
            // A guide-only override must preserve the punctuation key's inherited center size.
            if (mode in modeLetterSizes || label.getSpanStart(it) < centerStart || label.getSpanEnd(it) > centerEnd) {
                updated.removeSpan(it)
            }
        }
        label.getSpans(0, label.length, com.kazumaproject.core.ui.appcompatbutton.CustomLineHeightSpan::class.java)
            .forEach { updated.removeSpan(it) }
        // Preserve each inherited glyph's multiplier, including the punctuation ellipsis (.8).
        // Relative spans retain subpixel legacy sizes while isolating them from a center override.
        fun sizeGuideRegion(start: Int, end: Int) {
            var runStart = start
            var runPx = -1f
            fun applyRun(runEnd: Int) {
                if (runEnd <= runStart) return
                val span = if (explicitGuidePx != null) android.text.style.AbsoluteSizeSpan(runPx.toInt())
                    else android.text.style.RelativeSizeSpan(runPx / button.textSize)
                updated.setSpan(span, runStart, runEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (index in start until end) {
                val inherited = label.getSpans(index, index + 1, android.text.style.RelativeSizeSpan::class.java)
                val px = explicitGuidePx ?: legacyCenterPx *
                    if (inherited.isEmpty()) 0.6f else inherited.fold(1f) { scale, span -> scale * span.sizeChange }
                if (px != runPx) {
                    applyRun(index)
                    runStart = index
                    runPx = px
                }
            }
            applyRun(end)
        }
        sizeGuideRegion(0, centerStart)
        sizeGuideRegion(centerEnd, label.length)
        button.text = updated
    }

    /**
     * 数字モードの括弧キーを常にコンパクトな `()[]` 表示へ戻し、現在の文字サイズ設定を適用する。
     *
     * IME 側で候補表示などを更新した後も、旧アイコンを直接設定せずこのメソッドを使う。
     */
    fun setNumberSmallKeyPresentation() {
        KeyboardFontGlyphDrawable.setImageDrawable(
            binding.keySmallLetter,
            cachedNumberSmallDrawable,
            keyboardFontSnapshot,
        )
        applySmallLetterKeySize()
    }

    private fun applySmallLetterKeySize() {
        val glyphDrawable = binding.keySmallLetter.drawable as? KeyboardFontGlyphDrawable ?: return
        val sizeSp = when (glyphDrawable.resourceId) {
            com.kazumaproject.core.R.drawable.kana_small,
            com.kazumaproject.core.R.drawable.kana_small_custom -> modeSmallKeySizes[InputMode.ModeJapanese]
            com.kazumaproject.core.R.drawable.english_small -> modeSmallKeySizes[InputMode.ModeEnglish]
            com.kazumaproject.core.R.drawable.number_small,
            com.kazumaproject.core.R.drawable.open_bracket ->
                modeSmallKeySizes[InputMode.ModeNumber] ?: modeLetterSizes[InputMode.ModeNumber]
            else -> return
        }
        glyphDrawable.setSmallKeyTextSize(binding.keySmallLetter, sizeSp)
    }

    private fun keyForCharacterButton(button: AppCompatButton): Key? {
        return when (button.id) {
            R.id.key_1 -> Key.KeyA
            R.id.key_2 -> Key.KeyKA
            R.id.key_3 -> Key.KeySA
            R.id.key_4 -> Key.KeyTA
            R.id.key_5 -> Key.KeyNA
            R.id.key_6 -> Key.KeyHA
            R.id.key_7 -> Key.KeyMA
            R.id.key_8 -> Key.KeyYA
            R.id.key_9 -> Key.KeyRA
            R.id.key_11 -> Key.KeyWA
            R.id.key_12 -> Key.KeyKutouten
            else -> null
        }
    }

    private fun characterButtons(): List<AppCompatButton> {
        return binding.run {
            listOf(key1, key2, key3, key4, key5, key6, key7, key8, key9, key11, key12)
        }
    }

    /** Get absolute coordinates for the given pointer **/
    private fun getRawCoordinates(event: MotionEvent, pointer: Int): Pair<Float, Float> =
        touchScreenCoordinates(event, pointer)

    /** Determine whether the movement is a tap or a flick in a direction **/
    private fun getGestureType(event: MotionEvent, pointer: Int = 0, isRelease: Boolean = false): GestureType {
        val (finalX, finalY) = getRawCoordinates(event, pointer)
        val anchor = (getButtonFromKey(pressedKey.key) as? View) ?: binding.sideKeySymbolModeContainer
        val (distanceX, distanceY) = KeyboardGeometryMath.localDelta(
            finalX - pressedKey.initialX, finalY - pressedKey.initialY, anchor.rotation
        )
        lastGestureDeltaX = distanceX
        lastGestureDeltaY = distanceY
        val direction = if (
            flickGestureProfile.isDefault &&
            (flickThresholdShape == FlickThresholdShape.Radial || flickThresholdShape == FlickThresholdShape.Rectangular)
        ) {
            FlickGestureMath.cardinalDirection(
                deltaX = distanceX,
                deltaY = distanceY,
                thresholdPx = flickThresholdPx,
                thresholdShape = flickThresholdShape
            )
        } else if (isRelease) {
            activeGestureTracker.resolveRelease(
                deltaX = distanceX,
                deltaY = distanceY,
                eventTimeMillis = event.eventTime,
                baseThresholdPx = flickThresholdPx,
                thresholdShape = flickThresholdShape,
                profile = flickGestureProfile,
                densityPxPerDp = resources.displayMetrics.density,
            ).direction
        } else {
            activeGestureTracker.update(
                deltaX = distanceX,
                deltaY = distanceY,
                eventTimeMillis = event.eventTime,
                baseThresholdPx = flickThresholdPx,
                thresholdShape = flickThresholdShape,
                profile = flickGestureProfile,
                densityPxPerDp = resources.displayMetrics.density,
            ).direction
        }
        return when (direction) {
            CoreFlickDirection.Tap -> GestureType.Tap
            CoreFlickDirection.Left -> GestureType.FlickLeft
            CoreFlickDirection.Top -> GestureType.FlickTop
            CoreFlickDirection.Right -> GestureType.FlickRight
            CoreFlickDirection.Bottom -> GestureType.FlickBottom
        }
    }

    private fun resolveTextSelection(
        key: Key,
        gestureType: GestureType,
    ): FlickTextSelection {
        val keyInfo = currentInputMode.value.next(
            keyMap = keyMap,
            key = key,
            isGojuon = false
        )
        return resolveTextSelection(keyInfo, gestureType)
    }

    private fun transformCharForCurrentMode(char: Char): Char {
        return if (currentInputMode.value == InputMode.ModeEnglish) {
            englishShiftState.transformAsciiLetter(char)
        } else {
            char
        }
    }

    private fun resolveTextSelection(
        keyInfo: KeyInfo,
        gestureType: GestureType,
    ): FlickTextSelection {
        val character = (keyInfo as? KeyInfo.KeyTapFlickInfo)?.let { info ->
            when (gestureType) {
                GestureType.Tap -> info.tap
                GestureType.FlickLeft -> info.flickLeft
                GestureType.FlickTop -> info.flickTop
                GestureType.FlickRight -> info.flickRight
                GestureType.FlickBottom -> info.flickBottom
                GestureType.Null,
                GestureType.Down -> null
            }
        }?.let(::transformCharForCurrentMode)
        return FlickTextSelection(
            text = character?.toString(),
            isFlick = gestureType != GestureType.Tap
        )
    }

    private fun dispatchResolvedGesture(key: Key, gestureType: GestureType) {
        val keyInfo = currentInputMode.value.next(
            keyMap = keyMap,
            key = key,
            isGojuon = false
        )
        val selection = resolveTextSelection(keyInfo, gestureType)
        flickTextPreviewEmitter.commit(selection) {
            when (keyInfo) {
                KeyInfo.Null -> {
                    flickListener?.onFlick(
                        gestureType = gestureType,
                        key = key,
                        char = null
                    )
                    if (key == Key.SideKeyInputMode) {
                        handleClickInputModeSwitch()
                    } else if (key == Key.SideKeyNumberMode) {
                        switchToNumberMode()
                    }
                }

                is KeyInfo.KeyTapFlickInfo -> {
                    if (gestureType != GestureType.Null && gestureType != GestureType.Down) {
                        val committed = selection.text?.firstOrNull()
                        if (committed != null && spatialTouchCollectionEnabled && spatialTouchListener != null) {
                            val adjacentCandidates = resolveAdjacentSpatialCandidates(key, gestureType, committed)
                            val firstAdj = adjacentCandidates.firstOrNull()
                            val extraAdj = if (adjacentCandidates.size > 1) adjacentCandidates.drop(1) else emptyList()
                            spatialTouchListener?.invoke(
                                SpatialTouchEstimator.estimateFlick12Key(
                                    deltaX = lastGestureDeltaX,
                                    deltaY = lastGestureDeltaY,
                                    thresholdPx = flickThresholdPx,
                                    tapChar = keyInfo.tap?.let(::transformCharForCurrentMode),
                                    leftChar = keyInfo.flickLeft?.let(::transformCharForCurrentMode),
                                    topChar = keyInfo.flickTop?.let(::transformCharForCurrentMode),
                                    rightChar = keyInfo.flickRight?.let(::transformCharForCurrentMode),
                                    bottomChar = keyInfo.flickBottom?.let(::transformCharForCurrentMode),
                                    committedChar = committed,
                                    adjacentKeyChar = firstAdj?.first,
                                    adjacentBoundaryWeight = firstAdj?.second ?: 0f,
                                    extraAdjacentCandidates = extraAdj,
                                )
                            )
                        }
                        flickListener?.onFlick(
                            gestureType = gestureType,
                            key = key,
                            char = committed
                        )
                    }
                }
            }
        }
    }

    /**
     * Computes up to 2 physically adjacent 12-key character candidates when the initial touchdown
     * landed near a key border (within 42% of key span from a neighbor key's bounds).
     * Dead-center taps yield an empty list so clean input is never disturbed.
     */
    private fun resolveAdjacentSpatialCandidates(
        pressed: Key,
        gestureType: GestureType,
        committedChar: Char,
    ): List<Pair<Char, Float>> {
        if (!::pressedKey.isInitialized || currentInputMode.value != InputMode.ModeJapanese) {
            return emptyList()
        }
        val pressedView = getButtonFromKey(pressed) as? View ?: return emptyList()
        val pWidth = pressedView.screenWidth().toFloat()
        val pHeight = pressedView.screenHeight().toFloat()
        val normSpan = minOf(pWidth, pHeight).coerceAtLeast(1f)
        val downX = pressedKey.initialX
        val downY = pressedKey.initialY

        if (spatialKeyRectsDirty) {
            for (idx in SPATIAL_JAPANESE_CHARACTER_KEYS.indices) {
                val nView = getButtonFromKey(SPATIAL_JAPANESE_CHARACTER_KEYS[idx]) as? View
                val baseOff = idx * 4
                if (nView != null && nView.visibility == View.VISIBLE) {
                    val nl = nView.layoutXPosition().toFloat()
                    val nt = nView.layoutYPosition().toFloat()
                    spatialKeyRectsCache[baseOff] = nl
                    spatialKeyRectsCache[baseOff + 1] = nt
                    spatialKeyRectsCache[baseOff + 2] = nl + nView.screenWidth().toFloat()
                    spatialKeyRectsCache[baseOff + 3] = nt + nView.screenHeight().toFloat()
                } else {
                    spatialKeyRectsCache[baseOff] = Float.NaN
                }
            }
            spatialKeyRectsDirty = false
        }

        val borderBandRatio = 0.48f
        val candidates = ArrayList<Pair<Char, Float>>(3)
        for (idx in SPATIAL_JAPANESE_CHARACTER_KEYS.indices) {
            val neighborKey = SPATIAL_JAPANESE_CHARACTER_KEYS[idx]
            if (neighborKey == pressed) continue
            val baseOff = idx * 4
            val nLeft = spatialKeyRectsCache[baseOff]
            if (nLeft.isNaN()) continue
            val nTop = spatialKeyRectsCache[baseOff + 1]
            val nRight = spatialKeyRectsCache[baseOff + 2]
            val nBottom = spatialKeyRectsCache[baseOff + 3]
            val dxRect = maxOf(0f, maxOf(nLeft - downX, downX - nRight))
            val dyRect = maxOf(0f, maxOf(nTop - downY, downY - nBottom))
            val borderDist = kotlin.math.hypot(dxRect.toDouble(), dyRect.toDouble()).toFloat()
            val relDist = borderDist / normSpan
            if (relDist > borderBandRatio) continue

            val neighborInfo = currentInputMode.value.next(
                keyMap = keyMap,
                key = neighborKey,
                isGojuon = false,
            )
            val neighborChar = resolveTextSelection(neighborInfo, gestureType).text?.firstOrNull() ?: continue
            if (neighborChar == committedChar) continue
            val proximity = (1f - relDist / borderBandRatio).coerceIn(0f, 1f)
            val weight = (0.18f + 0.67f * proximity).coerceIn(0.18f, 0.85f)
            candidates.add(neighborChar to weight)
        }
        if (candidates.size <= 1) return candidates
        return candidates.sortedByDescending { it.second }.take(2)
    }

    private val SPATIAL_JAPANESE_CHARACTER_KEYS = listOf(
        Key.KeyA,
        Key.KeyKA,
        Key.KeySA,
        Key.KeyTA,
        Key.KeyNA,
        Key.KeyHA,
        Key.KeyMA,
        Key.KeyYA,
        Key.KeyRA,
        Key.KeyWA,
        Key.KeyKutouten,
    )

    private fun resolveFlickThresholdPx(sensitivity: Int): Float {
        return FlickGestureMath.tenKeyThresholdPx(sensitivity, ViewConfiguration.get(context).scaledTouchSlop)
    }

    /** Visually indicate which key is pressed **/
    private fun setKeyPressed() {
        binding.sideKeySymbolModeContainer.setPressedKey(pressedKey.key)
        listKeys.forEach { (keyEnum, viewObj) ->
            when (viewObj) {
                is InputModeSwitch -> viewObj.isPressed = (keyEnum == pressedKey.key)
                is AppCompatButton -> viewObj.isPressed = (keyEnum == pressedKey.key)
                is AppCompatImageButton -> viewObj.isPressed = (keyEnum == pressedKey.key)
            }
        }
    }

    /** Cancel ongoing long‐press visuals and job **/
    private fun resetLongPressAction(animateLabels: Boolean = false) {
        if (isLongPressed) {
            // iOS removes the guide immediately; only surrounding labels keep fading.
            if (animateLabels) clearLongPressPresentation(animated = true)
            hideAllPopWindow(restoreLabels = !animateLabels)
            if (!hasOtherLongPress()) Blur.removeBlurEffect(this)
        }
        longPressJob?.cancel()
        isLongPressed = false
    }

    /** Un–highlight all keys **/
    private fun resetAllKeys() {
        binding.sideKeySymbolModeContainer.clearPressedKey()
        listKeys.values.forEach { viewObj ->
            when (viewObj) {
                is InputModeSwitch -> viewObj.isPressed = false
                is AppCompatButton -> viewObj.isPressed = false
                is AppCompatImageButton -> viewObj.isPressed = false
            }
        }
    }

    /** Return the underlying view object (Button/ImageButton/Switch) for a given Key **/
    private fun getButtonFromKey(key: Key): Any? {
        return listKeys[key]
    }

    /** Called when a long‐press is detected; show all related popups **/
    private fun onLongPressed() {
        dismissAboveKeyFlickPopup()
        if (::bubbleViewActive.isInitialized) {
            flickPopupOverlayHost.dismiss(bubbleViewActive)
        }
        if (!showLongPressPopup) return
        val button = getButtonFromKey(pressedKey.key)
        button?.let {
            if (it is AppCompatButton) {
                when (currentInputMode.value) {
                    InputMode.ModeJapanese -> {
                        popTextTop.setTextFlickTopJapanese(it.id)
                        popTextLeft.setTextFlickLeftJapanese(it.id)
                        popTextBottom.setTextFlickBottomJapanese(it.id)
                        popTextRight.setTextFlickRightJapanese(it.id)
                        popTextActive.setTextTapJapanese(it.id)
                    }

                    InputMode.ModeEnglish -> {
                        val uppercase = englishShiftState.isUppercase
                        popTextTop.setTextFlickTopEnglish(it.id, uppercase)
                        popTextLeft.setTextFlickLeftEnglish(it.id, uppercase)
                        popTextBottom.setTextFlickBottomEnglish(it.id)
                        popTextRight.setTextFlickRightEnglish(it.id, uppercase)
                        popTextActive.setTextTapEnglish(it.id, uppercase)
                    }

                    InputMode.ModeNumber -> {
                        popTextTop.setTextFlickTopNumber(it.id)
                        popTextLeft.setTextFlickLeftNumber(it.id)
                        popTextBottom.setTextFlickBottomNumber(it.id)
                        popTextRight.setTextFlickRightNumber(it.id)
                        popTextActive.setTextTapNumber(it.id)
                    }
                }
                if (showSkinGuide(it)) return@let
                showLongPressPresentation(bubbleViewActive)
                popupWindowTop.setPopUpWindowTop(context, bubbleViewTop, it, popupViewStyle.sizeScalePercent)
                popupWindowLeft.setPopUpWindowLeft(context, bubbleViewLeft, it, popupViewStyle.sizeScalePercent)
                if (popTextBottom.text.isNotEmpty()) {
                    popupWindowBottom.setPopUpWindowBottom(context, bubbleViewBottom, it, popupViewStyle.sizeScalePercent)
                }
                if (popTextRight.text.isNotEmpty()) {
                    popupWindowRight.setPopUpWindowRight(context, bubbleViewRight, it, popupViewStyle.sizeScalePercent)
                }
                popupWindowActive.setPopUpWindowCenter(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                if (popupSkinId == KeyboardSkinId.DEFAULT) Blur.applyBlurEffect(this, 8f)
            }

            if (it is AppCompatImageButton) {
                if (currentInputMode.value == InputMode.ModeNumber && it == binding.keySmallLetter) {
                    popTextTop.setTextFlickTopNumber(it.id)
                    popTextLeft.setTextFlickLeftNumber(it.id)
                    popTextBottom.setTextFlickBottomNumber(it.id)
                    popTextRight.setTextFlickRightNumber(it.id)
                    if (popupSkinId != KeyboardSkinId.DEFAULT) popTextActive.setTextTapNumber(it.id)
                    if (showSkinGuide(it)) return@let
                    showLongPressPresentation(bubbleViewActive)
                    popupWindowTop.setPopUpWindowTop(context, bubbleViewTop, it, popupViewStyle.sizeScalePercent)
                    popupWindowLeft.setPopUpWindowLeft(context, bubbleViewLeft, it, popupViewStyle.sizeScalePercent)
                    popupWindowBottom.setPopUpWindowBottom(context, bubbleViewBottom, it, popupViewStyle.sizeScalePercent)
                    popupWindowRight.setPopUpWindowRight(context, bubbleViewRight, it, popupViewStyle.sizeScalePercent)
                    popupWindowActive.setPopUpWindowCenter(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                    if (popupSkinId == KeyboardSkinId.DEFAULT) Blur.applyBlurEffect(this, 8f)
                }
            }
        }
    }

    private fun showSkinGuide(anchor: View): Boolean {
        val skin = com.kazumaproject.core.ui.skin.KeyboardSkinRegistry.find(popupSkinId) ?: return false
        hideAllPopWindow()
        val presenter = skinGuide ?: com.kazumaproject.core.ui.skin.SkinGuidePopup(context).also {
            skinGuide = it
            it.setKeyboardFont(keyboardFontSnapshot)
        }
        val guide = presenter.show(
            anchor = anchor,
            skin = skin,
            labels = mapOf(
                com.kazumaproject.core.ui.skin.PopupDirection.CENTER to popTextActive.text,
                com.kazumaproject.core.ui.skin.PopupDirection.LEFT to popTextLeft.text,
                com.kazumaproject.core.ui.skin.PopupDirection.TOP to popTextTop.text,
                com.kazumaproject.core.ui.skin.PopupDirection.RIGHT to popTextRight.text,
                com.kazumaproject.core.ui.skin.PopupDirection.BOTTOM to popTextBottom.text
            ),
            textSizeSp = popupViewStyle.textSizeSp.takeIf { skin.id == KeyboardSkinId.FEVER },
            sizeScalePercent = popupViewStyle.sizeScalePercent,
        )
        showLongPressPresentation(guide)
        return true
    }

    /** Hide every popup bubble **/
    private fun hideAllPopWindow(restoreLabels: Boolean = true) {
        skinGuide?.dismiss()
        if (restoreLabels) clearLongPressPresentation()
        hideActiveFlickPopup()
        popupWindowLeft.hide()
        popupWindowTop.hide()
        popupWindowRight.hide()
        popupWindowBottom.hide()
        popupWindowCenter.hide()
    }

    private fun hideActiveFlickPopup() {
        if (::bubbleViewActive.isInitialized) {
            flickPopupOverlayHost.dismiss(bubbleViewActive)
        }
        if (::popupWindowActive.isInitialized) {
            popupWindowActive.hide()
        }
    }

    private fun tryShowActiveFlickPopupInOverlay(
        anchor: View,
        width: Int,
        height: Int,
        xOffset: Int,
        yOffset: Int,
    ): Boolean = flickPopupOverlayHost.tryShow(
        anchor = anchor,
        popupWindow = popupWindowActive,
        bubble = bubbleViewActive,
        width = width,
        height = height,
        xOffset = xOffset,
        yOffset = yOffset,
        allowOverlay = !isLongPressed && geometry.isDefault && popupSkinId == KeyboardSkinId.DEFAULT,
    )

    private fun showAboveKeyFlickPopup(gestureType: GestureType) {
        if (!aboveKeyFlickPopup.isEnabled) return
        val anchor = getButtonFromKey(pressedKey.key) as? View ?: return
        val text = resolveTextSelection(pressedKey.key, gestureType).text
        aboveKeyFlickPopup.show(anchor, text, popupViewStyle.copy(
            backgroundColor = popupViewStyle.backgroundColor
                ?: customSpecialKeyColor.takeIf { themeMode == "custom" },
            textColor = popupViewStyle.textColor ?: popTextActive.currentTextColor
        ))
    }

    private fun dismissAboveKeyFlickPopup() {
        if (!aboveKeyFlickPopup.isEnabled) return
        aboveKeyFlickPopup.dismiss(getButtonFromKey(pressedKey.key) as? View)
    }

    /** Called during a “tap” gesture in an ongoing move event **/
    private fun setTapInActionMove() {
        if (skinGuide?.isShowing == true) {
            skinGuide?.select(com.kazumaproject.core.ui.skin.PopupDirection.CENTER)
            return
        }
        val showLongPressGuide = isLongPressed && showLongPressPopup
        if (!showLongPressGuide) hideActiveFlickPopup()
        val button = getButtonFromKey(pressedKey.key)
        button?.let {
            if (it is AppCompatButton) {
                it.isPressed = true
                when (currentInputMode.value) {
                    InputMode.ModeJapanese -> {
                        it.setTenKeyTextWhenTapJapanese(it.id)
                        if (showLongPressGuide) popTextActive.setTextTapJapanese(it.id)
                    }

                    InputMode.ModeEnglish -> {
                        val uppercase = englishShiftState.isUppercase
                        it.setTenKeyTextWhenTapEnglish(it.id, uppercase)
                        if (showLongPressGuide) popTextActive.setTextTapEnglish(it.id, uppercase)
                    }

                    InputMode.ModeNumber -> {
                        it.setTenKeyTextWhenTapNumber(it.id)
                        if (showLongPressGuide) popTextActive.setTextTapNumber(it.id)
                    }
                }

                if (showLongPressGuide) {
                    popupWindowActive.setPopUpWindowCenter(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                }
            }
            if (it is AppCompatImageButton && currentInputMode.value == InputMode.ModeNumber && it == binding.keySmallLetter) {
                it.isPressed = true
                KeyboardFontGlyphDrawable.setImageDrawable(it, cachedOpenBracketDrawable, keyboardFontSnapshot)
                applySmallLetterKeySize()
                if (showLongPressGuide) popTextActive.setTextTapNumber(it.id)
                if (showLongPressGuide) {
                    popupWindowActive.setPopUpWindowCenter(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                }
            }
        }
    }

    /** Called during a “flick” gesture in an ongoing move event **/
    private fun setFlickInActionMove(gestureType: GestureType) {
        longPressJob?.cancel()
        if (!isLongPressed && aboveKeyFlickPopup.isEnabled) {
            showAboveKeyFlickPopup(gestureType)
            return
        }
        val popupEnabled = if (isLongPressed) showLongPressPopup else showFlickPopup
        if (!popupEnabled) return
        if (skinGuide?.isShowing == true) {
            val direction = when (gestureType) {
                GestureType.FlickLeft -> com.kazumaproject.core.ui.skin.PopupDirection.LEFT
                GestureType.FlickTop -> com.kazumaproject.core.ui.skin.PopupDirection.TOP
                GestureType.FlickRight -> com.kazumaproject.core.ui.skin.PopupDirection.RIGHT
                GestureType.FlickBottom -> com.kazumaproject.core.ui.skin.PopupDirection.BOTTOM
                else -> com.kazumaproject.core.ui.skin.PopupDirection.CENTER
            }
            skinGuide?.select(direction)
            return
        }
        val button = getButtonFromKey(pressedKey.key)
        button?.let {
            if (it is AppCompatButton) {
                it.isPressed = true
                if (!isLongPressed && popupSkinId == KeyboardSkinId.DEFAULT) it.text = ""
                when (gestureType) {
                    GestureType.FlickLeft -> {
                        when (currentInputMode.value) {
                            InputMode.ModeJapanese -> {
                                popTextActive.setTextFlickLeftJapanese(it.id)
                                if (isLongPressed) popTextCenter.setTextTapJapanese(it.id)
                            }

                            InputMode.ModeEnglish -> {
                                val uppercase = englishShiftState.isUppercase
                                popTextActive.setTextFlickLeftEnglish(it.id, uppercase)
                                if (isLongPressed) popTextCenter.setTextTapEnglish(it.id, uppercase)
                            }

                            InputMode.ModeNumber -> {
                                popTextActive.setTextFlickLeftNumber(it.id)
                                if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                            }
                        }
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowLeft(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickLeft(
                                context,
                                bubbleViewActive,
                                it,
                                popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    GestureType.FlickTop -> {
                        when (currentInputMode.value) {
                            InputMode.ModeJapanese -> {
                                popTextActive.setTextFlickTopJapanese(it.id)
                                if (isLongPressed) popTextCenter.setTextTapJapanese(it.id)
                            }

                            InputMode.ModeEnglish -> {
                                val uppercase = englishShiftState.isUppercase
                                popTextActive.setTextFlickTopEnglish(it.id, uppercase)
                                if (isLongPressed) popTextCenter.setTextTapEnglish(it.id, uppercase)
                            }

                            InputMode.ModeNumber -> {
                                popTextActive.setTextFlickTopNumber(it.id)
                                if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                            }
                        }
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowTop(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickTop(
                                context,
                                bubbleViewActive,
                                it,
                                popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    GestureType.FlickRight -> {
                        when (currentInputMode.value) {
                            InputMode.ModeJapanese -> {
                                popTextActive.setTextFlickRightJapanese(it.id)
                                if (isLongPressed) popTextCenter.setTextTapJapanese(it.id)
                            }

                            InputMode.ModeEnglish -> {
                                val uppercase = englishShiftState.isUppercase
                                popTextActive.setTextFlickRightEnglish(it.id, uppercase)
                                if (isLongPressed) popTextCenter.setTextTapEnglish(it.id, uppercase)
                            }

                            InputMode.ModeNumber -> {
                                popTextActive.setTextFlickRightNumber(it.id)
                                if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                            }
                        }
                        if (isLongPressed) {
                            if (popTextActive.text.isNotEmpty()) {
                                popupWindowActive.setPopUpWindowRight(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                                popupWindowCenter.setPopUpWindowCenter(
                                    context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent
                                )
                            }
                        } else {
                            if (popTextActive.text.isNotEmpty()) {
                                popupWindowActive.setPopUpWindowFlickRight(
                                    context, bubbleViewActive, it, popupViewStyle.sizeScalePercent
                                ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                            } else {
                                hideActiveFlickPopup()
                            }
                        }
                    }

                    GestureType.FlickBottom -> {
                        when (currentInputMode.value) {
                            InputMode.ModeJapanese -> {
                                popTextActive.setTextFlickBottomJapanese(it.id)
                                if (isLongPressed) popTextCenter.setTextTapJapanese(it.id)
                            }

                            InputMode.ModeEnglish -> {
                                val uppercase = englishShiftState.isUppercase
                                popTextActive.setTextFlickBottomEnglish(it.id)
                                if (isLongPressed) popTextCenter.setTextTapEnglish(it.id, uppercase)
                            }

                            InputMode.ModeNumber -> {
                                popTextActive.setTextFlickBottomNumber(it.id)
                                if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                            }
                        }
                        if (isLongPressed) {
                            if (popTextActive.text.isNotEmpty()) {
                                popupWindowActive.setPopUpWindowBottom(
                                    context, bubbleViewActive, it, popupViewStyle.sizeScalePercent
                                )
                                popupWindowCenter.setPopUpWindowCenter(
                                    context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent
                                )
                            }
                        } else {
                            if (popTextActive.text.isNotEmpty()) {
                                popupWindowActive.setPopUpWindowFlickBottom(
                                    context, bubbleViewActive, it, popupViewStyle.sizeScalePercent
                                ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                            } else {
                                hideActiveFlickPopup()
                            }
                        }
                    }

                    else -> {}
                }
            }
            if (it is AppCompatImageButton && currentInputMode.value == InputMode.ModeNumber && it == binding.keySmallLetter) {
                it.isPressed = true
                if (!isLongPressed) it.setImageDrawable(null)
                when (gestureType) {
                    GestureType.FlickLeft -> {
                        popTextActive.setTextFlickLeftNumber(it.id)
                        if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowLeft(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickLeft(
                                context,
                                bubbleViewActive,
                                it,
                                popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    GestureType.FlickTop -> {
                        popTextActive.setTextFlickTopNumber(it.id)
                        if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowTop(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickTop(
                                context,
                                bubbleViewActive,
                                it,
                                popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    GestureType.FlickRight -> {
                        popTextActive.setTextFlickRightNumber(it.id)
                        if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowRight(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickRight(
                                context, bubbleViewActive, it, popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    GestureType.FlickBottom -> {
                        popTextActive.setTextFlickBottomNumber(it.id)
                        if (isLongPressed) popTextCenter.setTextTapNumber(it.id)
                        if (isLongPressed) {
                            popupWindowCenter.setPopUpWindowCenter(context, bubbleViewCenter, it, popupViewStyle.sizeScalePercent)
                            popupWindowActive.setPopUpWindowBottom(context, bubbleViewActive, it, popupViewStyle.sizeScalePercent)
                        } else {
                            popupWindowActive.setPopUpWindowFlickBottom(
                                context, bubbleViewActive, it, popupViewStyle.sizeScalePercent
                            ) { w, h, x, y -> tryShowActiveFlickPopupInOverlay(it, w, h, x, y) }
                        }
                    }

                    else -> {}
                }
            }
        }
    }

    /** Handle flick action when second finger goes down **/
    private fun setFlickActionPointerDown(keyInfo: KeyInfo, gestureType: GestureType) {
        if (keyInfo is KeyInfo.KeyTapFlickInfo) {
            val charToSend = when (gestureType) {
                GestureType.Tap -> keyInfo.tap
                GestureType.FlickLeft -> keyInfo.flickLeft
                GestureType.FlickTop -> keyInfo.flickTop
                GestureType.FlickRight -> keyInfo.flickRight
                GestureType.FlickBottom -> keyInfo.flickBottom
                else -> null
            }
            flickListener?.onFlick(
                gestureType = gestureType, key = pressedKey.key, char = charToSend
            )
            val button = getButtonFromKey(pressedKey.key)
            button?.let {
                if (it is AppCompatButton) {
                    setTextForMode(it, currentInputMode.value)
                }
            }
        }
    }

    /** Set default drawable for the small/dakuten key **/
    fun setBackgroundSmallLetterKey(
        drawable: Drawable? = cachedLanguageDrawable
    ) {
        if (applyEnglishShiftSmallLetterKeyIfActive()) return
        KeyboardFontGlyphDrawable.setImageDrawable(binding.keySmallLetter, drawable, keyboardFontSnapshot)
        applySmallLetterKeySize()
    }

    /** Set default drawable for the small/dakuten key **/
    fun setBackgroundSmallLetterKey(
        isLanguageEnable: Boolean,
        isEnglish: Boolean
    ) {
        if (applyEnglishShiftSmallLetterKeyIfActive()) return
        if (isLanguageEnable) {
            KeyboardFontGlyphDrawable.setImageDrawable(binding.keySmallLetter, cachedLanguageDrawable, keyboardFontSnapshot)
        } else {
            if (isEnglish) {
                KeyboardFontGlyphDrawable.setImageDrawable(binding.keySmallLetter, cachedEnglishDrawable, keyboardFontSnapshot)
            } else {
                KeyboardFontGlyphDrawable.setImageDrawable(binding.keySmallLetter, cachedKanaDrawable, keyboardFontSnapshot)
            }
        }
        applySmallLetterKeySize()
    }

    /** Set custom drawable on the Enter key **/
    fun setSideKeyEnterDrawable(drawable: Drawable?) {
        KeyboardFontGlyphDrawable.setImageDrawable(binding.keyEnter, drawable, keyboardFontSnapshot)
    }

    /** Retrieve current Enter key drawable **/
    fun getCurrentEnterKeyDrawable(): Drawable? {
        return binding.keyEnter.drawable
    }

    /** Set custom drawable on the Space key **/
    fun setSideKeySpaceDrawable(drawable: Drawable?) {
        KeyboardFontGlyphDrawable.setImageDrawable(binding.keySpace, drawable, keyboardFontSnapshot)
    }

    /** Enable/disable the “previous character” key **/
    fun setSideKeyPreviousState(state: Boolean) {
        binding.keyReturn.isEnabled = state
    }

    /** Enable/disable the “previous character” key **/
    fun setSideKeyPreviousDrawable(drawable: Drawable?) {
        KeyboardFontGlyphDrawable.setImageDrawable(binding.keyReturn, drawable, keyboardFontSnapshot)
    }

    /** Cycle through input modes when the switch key is clicked **/
    private fun handleClickInputModeSwitch() {
        val newInputMode = currentInputMode.value.nextTenKeyMode(
            useThreeStateKeyboard, twoStateNumberReturnTarget
        )
        // Apply base mode UI synchronously before notifying IME listeners so that
        // subsequent IME-specific icon overrides (e.g., 変換 / ゛゜小 / a/A) are not
        // overwritten on the next main-looper frame by the StateFlow collector.
        applyInputModePresentation(newInputMode)
        _currentInputMode.update { newInputMode }
        inputModeChangedListener?.invoke(newInputMode)
    }

    private fun switchToNumberMode() {
        if (useThreeStateKeyboard) return
        rememberTwoStateNumberReturnTargetFromCurrentMode()
        if (useQwertyNumberWhenThreeStateOff) {
            qwertyNumberModeRequestedListener?.invoke()
            return
        }
        if (currentInputMode.value == InputMode.ModeNumber) {
            setNumberSmallKeyPresentation()
            return
        }
        applyInputModePresentation(InputMode.ModeNumber)
        _currentInputMode.update { InputMode.ModeNumber }
        inputModeChangedListener?.invoke(InputMode.ModeNumber)
    }

    private fun applyInputModePresentation(inputMode: InputMode) {
        lastAppliedInputMode = inputMode
        handleCurrentInputModeSwitch(inputMode)
        binding.keySwitchKeyMode.setInputMode(
            inputMode = inputMode,
            isGojuon = false,
            useThreeStateKeyboard = useThreeStateKeyboard,
            twoStateNumberReturnTarget = twoStateNumberReturnTarget
        )
    }

    private fun rememberTwoStateNumberReturnTargetFromCurrentMode() {
        currentInputMode.value.toTwoStateNumberReturnTargetOrNull()?.let { target ->
            twoStateNumberReturnTarget = target
        }
    }

    /** Sync UI to a specified input mode (called from collector) **/
    private fun handleCurrentInputModeSwitch(inputMode: InputMode) {
        if (independentMultiTouchForCurrentGesture && independentTouches.activeSessions.any {
                !isCursorMode && isIndependentExclusiveKey(it.key)
            }) independentTouches.cancelAll(KeyTouchCancelReason.PointerInterrupted)

        when (inputMode) {
            InputMode.ModeJapanese -> setKeysInJapaneseText()
            InputMode.ModeEnglish -> setKeysInEnglishText()
            InputMode.ModeNumber -> setKeysInNumberText()
        }
    }

    private fun setKeysCursorMoveMode() {
        binding.apply {
            key1.text = ""
            key2.text = ""
            key3.text = ""
            key4.text = ""
            key5.text = ""
            key6.text = ""
            key7.text = ""
            key8.text = ""
            key9.text = ""
            key11.text = ""
            key12.text = ""
            keySmallLetter.setImageDrawable(null)
            keyReturn.setImageDrawable(null)
            sideKeySymbolModeContainer.setImages(null, null)
            keySpace.setImageDrawable(null)
            keyMoveCursorRight.setImageDrawable(null)
            keySoftLeft.setImageDrawable(null)
            keyDelete.setImageDrawable(null)
        }
    }

    /** Populate all main keys with Japanese labels **/
    private fun setKeysTextsInSelectMode() {
        val copyIcon = cachedContentCopyDrawable
        copyIcon?.apply {
            setBounds(
                0,
                0,
                intrinsicWidth,
                intrinsicHeight
            )
        }

        val cutIcon = cachedContentCutDrawable

        cutIcon?.apply {
            setBounds(
                0,
                0,
                intrinsicWidth,
                intrinsicHeight
            )
        }

        val shareIcon = cachedContentShareDrawable
        shareIcon?.apply {
            setBounds(
                0,
                0,
                intrinsicWidth,
                intrinsicHeight
            )
        }

        val selectAllIcon = cachedContentSelectDrawable
        selectAllIcon?.apply {
            setBounds(
                0,
                0,
                intrinsicWidth,
                intrinsicHeight
            )
        }

        binding.apply {
            key1.apply {
                text = "コピー"
                textSize = 12f
                setCompoundDrawables(copyIcon, null, null, null)
            }
            key2.text = ""
            key3.apply {
                text = "切り取り"
                textSize = 12f
                setCompoundDrawables(cutIcon, null, null, null)
            }
            key4.text = ""
            key5.text = ""
            key6.text = ""
            key7.apply {
                text = "全て選択"
                textSize = 12f
                setCompoundDrawables(selectAllIcon, null, null, null)
            }
            key8.text = ""
            key9.apply {
                text = "共有"
                textSize = 12f
                setCompoundDrawables(shareIcon, null, null, null)
            }

            keyEnter.visibility = View.INVISIBLE
            keySwitchKeyMode.visibility = View.INVISIBLE
            key11.visibility = View.INVISIBLE
            key12.visibility = View.INVISIBLE
            keySmallLetter.visibility = View.INVISIBLE

            keyReturn.setImageDrawable(null)
            sideKeySymbolModeContainer.setImages(null, null)
            keySpace.setImageDrawable(
                cachedUndoDrawable
            )
            keyMoveCursorRight.setImageDrawable(
                cachedArrowRightDrawable
            )
            keySoftLeft.setImageDrawable(
                cachedArrowLeftDrawable
            )
            keyDelete.setImageDrawable(
                cachedBackSpaceDrawable
            )
        }
    }

    /** Populate all main keys with Japanese labels **/
    private fun setKeysInJapaneseText() {
        binding.apply {
            characterButtons().forEach { button ->
                setJapaneseTextFor(button)
                button.setCompoundDrawables(null, null, null, null)
            }
            if (isLanguageIconEnabled) {
                keySmallLetter.setImageDrawable(cachedLanguageDrawable)
            } else {
                KeyboardFontGlyphDrawable.setImageDrawable(keySmallLetter, cachedKanaDrawable, keyboardFontSnapshot)
                applySmallLetterKeySize()
            }
            resetFromSelectMode(binding)
            keyMoveCursorRight.setImageDrawable(
                cachedArrowRightDrawable
            )
            keySoftLeft.setImageDrawable(
                cachedArrowLeftDrawable
            )
            keyDelete.setImageDrawable(cachedBackSpaceDrawable)
        }
    }

    /** Populate all main keys with English labels **/
    private fun setKeysInEnglishText() {
        binding.apply {
            characterButtons().forEach { button ->
                setEnglishTextFor(button)
                button.setCompoundDrawables(null, null, null, null)
            }
            resetFromSelectMode(binding)
            keyMoveCursorRight.setImageDrawable(
                cachedArrowRightDrawable
            )
            keySoftLeft.setImageDrawable(
                cachedArrowLeftDrawable
            )
            applyEnglishSmallLetterKeyPresentation()
            keyDelete.setImageDrawable(cachedBackSpaceDrawable)
        }
    }

    /** Populate all main keys with Number labels **/
    private fun setKeysInNumberText() {
        binding.apply {
            characterButtons().forEach { button ->
                setNumberTextFor(button)
                button.setCompoundDrawables(null, null, null, null)
            }
            resetFromSelectMode(binding)
            keyMoveCursorRight.setImageDrawable(
                cachedArrowRightDrawable
            )
            keySoftLeft.setImageDrawable(
                cachedArrowLeftDrawable
            )
            setNumberSmallKeyPresentation()
            keyDelete.setImageDrawable(cachedBackSpaceDrawable)
        }
    }

    private fun resetFromSelectMode(binding: KeyboardLayoutBinding) {
        binding.apply {
            keyReturn.apply {
                visibility = View.VISIBLE
                setImageDrawable(
                    cachedUndoDrawable
                )
            }
            sideKeySymbolModeContainer.apply {
                visibility = View.VISIBLE
                setImages(
                    KeyboardFontGlyphDrawable.create(
                        context,
                        com.kazumaproject.core.R.drawable.input_mode_number_select_custom,
                        keyboardFontSnapshot,
                    ),
                    cachedSymbolDrawable,
                )
            }
            keySpace.apply {
                visibility = View.VISIBLE
                setImageDrawable(
                    cachedSpaceDrawable
                )
            }
            keyEnter.visibility = View.VISIBLE
            keySwitchKeyMode.visibility = View.VISIBLE
            key11.visibility = View.VISIBLE
            key12.visibility = View.VISIBLE
            keySmallLetter.visibility = View.VISIBLE
        }
    }

    /** Mark all key Views as non‐focusable so touches go directly to onTouch **/
    private fun setViewsNotFocusable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.key1.focusable = View.NOT_FOCUSABLE
            binding.key2.focusable = View.NOT_FOCUSABLE
            binding.key3.focusable = View.NOT_FOCUSABLE
            binding.key4.focusable = View.NOT_FOCUSABLE
            binding.key5.focusable = View.NOT_FOCUSABLE
            binding.key6.focusable = View.NOT_FOCUSABLE
            binding.key7.focusable = View.NOT_FOCUSABLE
            binding.key8.focusable = View.NOT_FOCUSABLE
            binding.key9.focusable = View.NOT_FOCUSABLE
            binding.key11.focusable = View.NOT_FOCUSABLE
            binding.key12.focusable = View.NOT_FOCUSABLE
            binding.keySmallLetter.focusable = View.NOT_FOCUSABLE

            binding.keyReturn.focusable = View.NOT_FOCUSABLE
            binding.keySoftLeft.focusable = View.NOT_FOCUSABLE
            binding.sideKeySymbolModeContainer.focusable = View.NOT_FOCUSABLE
            binding.keySwitchKeyMode.focusable = View.NOT_FOCUSABLE
            binding.keyDelete.focusable = View.NOT_FOCUSABLE
            binding.keyMoveCursorRight.focusable = View.NOT_FOCUSABLE
            binding.keySpace.focusable = View.NOT_FOCUSABLE
            binding.keyEnter.focusable = View.NOT_FOCUSABLE
        } else {
            binding.key1.isFocusable = false
            binding.key2.isFocusable = false
            binding.key3.isFocusable = false
            binding.key4.isFocusable = false
            binding.key5.isFocusable = false
            binding.key6.isFocusable = false
            binding.key7.isFocusable = false
            binding.key8.isFocusable = false
            binding.key9.isFocusable = false
            binding.key11.isFocusable = false
            binding.key12.isFocusable = false
            binding.keySmallLetter.isFocusable = false

            binding.keyReturn.isFocusable = false
            binding.keySoftLeft.isFocusable = false
            binding.sideKeySymbolModeContainer.isFocusable = false
            binding.keySwitchKeyMode.isFocusable = false
            binding.keyDelete.isFocusable = false
            binding.keyMoveCursorRight.isFocusable = false
            binding.keySpace.isFocusable = false
            binding.keyEnter.isFocusable = false
        }
    }
}
