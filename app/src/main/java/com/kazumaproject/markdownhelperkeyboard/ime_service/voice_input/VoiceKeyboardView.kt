package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.abs

/**
 * Snapshot passed to [VoiceKeyboardView.render] combining readiness, system/AI listening states,
 * and quick-toggle pill labels.
 */
data class VoiceKeyboardRenderState(
    val readiness: VoiceKeyboardReadiness = VoiceKeyboardReadiness.Ready,
    val systemState: SystemVoiceUiState = SystemVoiceUiState(),
    val aiRecording: Boolean = false,
    val aiTranscribing: Boolean = false,
    val recognitionLanguage: String = "ja-JP",
    val engine: String = "system",
    val canSwitchEngine: Boolean = false,
    val continuousListeningEnabled: Boolean = true,
    val showLanguageSelector: Boolean = true,
    val quickLanguages: List<String> = VoiceInputLanguage.DEFAULT_QUICK_TAGS,
    val isSwitchingLanguage: Boolean = false,
) {
    val isListeningOrRecording: Boolean
        get() = aiRecording || systemState.phase == SystemVoiceInputPhase.LISTENING

    val isPausedOrWaiting: Boolean
        get() = aiTranscribing ||
            systemState.phase == SystemVoiceInputPhase.SEGMENT_PAUSED ||
            systemState.phase == SystemVoiceInputPhase.PREPARING ||
            systemState.phase == SystemVoiceInputPhase.STOPPING

    val isActiveSession: Boolean
        get() = aiRecording || aiTranscribing || systemState.isActive
}

/**
 * Original 5-column dedicated Voice Keyboard view:
 * - Col 1: Undo, Cursor Left (long-press repeat), Comma `、` (long-press `？`), Switch keyboard (long-press picker)
 * - Col 2-4 Rows 1-3: Voice Studio Deck (language pill, engine pill, continuous badge, settings, circular mic orb + ripple, 11-bar volume meter)
 * - Col 2-4 Row 4: Wide Space / Horizontal Cursor Glide bar + Cancel button
 * - Col 5: Delete (long-press repeat), Cursor Right (long-press repeat), Period `。` (long-press `！`), Enter
 *
 * When microphone permission is missing or speech recognition is unavailable, switches cleanly
 * to an inline recovery surface with a one-tap fallback back to a text keyboard.
 */
class VoiceKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    interface Listener {
        fun onMicToggleClick()
        fun onLanguageToggleClick()
        fun onLanguageSelected(languageTag: String) {}
        fun onEngineToggleClick()
        fun onSettingsClick()
        fun onUndoClick()
        fun onDeleteStep()
        /** Return true to consume this hold without starting repeated deletion. */
        fun onDeleteLongPress(): Boolean = false
        fun onDeleteLeftFlick() {}
        fun onDeleteUpFlick() {}
        fun onDeleteDownFlick() {}
        fun onCursorLeftStep()
        fun onCursorRightStep()
        fun onPunctuationClick(text: String)
        fun onSpaceClick()
        fun onCancelClick()
        fun onEnterClick()
        fun onSwitchKeyboardClick()
        fun onSwitchKeyboardLongClick()
        fun onRequestPermissionClick(openSettingsIfDenied: Boolean)
        fun onSwitchToSystemEngineClick()
        fun onSwitchToTextKeyboardClick()
        fun onPerformHapticFeedback(feedbackConstant: Int): Boolean = false
    }

    var listener: Listener? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(dpF(8f))
    private val slideStepPx = dpF(14f)
    private var deleteFlickThresholdPx = dpF(28f)
    private var deleteLeftFlickEnabled = true
    private var deleteUpFlickEnabled = true
    private var deleteDownFlickEnabled = true
    private var keyVibrationEnabled = true

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    private var currentPalette: VoiceInputPalette = VoiceInputPalette.fromContext(context)
    private var currentState: VoiceKeyboardRenderState = VoiceKeyboardRenderState()
    private var fontSnapshot: KeyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    private var compactWidth: Boolean = false
    private var spaceConversionMode: Boolean = false

    // Active repeat runnable for Delete / Cursor Left / Cursor Right
    private var activeRepeatRunnable: Runnable? = null

    // Surfaces
    internal val readyGridContainer: LinearLayout
    internal val unavailableContainer: LinearLayout

    // Left rail keys
    internal val undoKey: FrameLayout
    internal val cursorLeftKey: FrameLayout
    internal val commaKey: FrameLayout
    internal val switchKey: FrameLayout
    private val undoIcon: ImageView
    private val cursorLeftIcon: ImageView
    private val commaMainText: TextView
    private val commaSubText: TextView
    private val switchIcon: ImageView

    // Right rail keys
    internal val deleteKey: FrameLayout
    internal val cursorRightKey: FrameLayout
    internal val periodKey: FrameLayout
    internal val enterKey: FrameLayout
    private val deleteIcon: ImageView
    private val cursorRightIcon: ImageView
    private val periodMainText: TextView
    private val periodSubText: TextView
    private val enterIcon: ImageView

    // Center studio deck
    private val voiceDeck: LinearLayout
    internal val deckContentContainer: LinearLayout
    internal val languagePillContainer: LinearLayout
    internal val languageChip: TextView
    private val languagePillDivider: View
    internal val languageDropdownButton: TextView
    internal val engineChip: TextView
    internal val continuousBadge: TextView
    internal val settingsButton: ImageView
    private val micHolder: FrameLayout
    private val micRippleView: View
    internal val micButton: FrameLayout
    private val micIcon: ImageView
    internal val statusText: TextView
    internal val volumeMeter: VoiceVolumeMeterView

    // Inline language picker inside voiceDeck (Option A - zero PopupWindow)
    internal val inlineLanguagePickerContainer: LinearLayout
    private val languagePickerTitleText: TextView
    internal val languagePickerBackButton: TextView
    private val languagePickerScrollView: ScrollView
    internal val languagePickerGrid: LinearLayout
    private val languagePickerHintText: TextView
    internal val languagePickerSettingsButton: TextView
    internal var languagePickerExpanded: Boolean = false
        private set
    private var lastPickerSignature: PickerSignature? = null
    private val pickerTextViews = mutableListOf<TextView>()

    private data class PickerSignature(
        val activeTag: String,
        val quickTags: List<String>,
        val compact: Boolean,
        val pausedAccent: Int,
        val secondaryButtonBg: Int,
        val primaryText: Int,
        val badgeBg: Int,
        val badgeText: Int,
    )

    // Center row 4
    internal val spaceSlideKey: LinearLayout
    private val spaceLeftArrow: ImageView
    private val spaceBarIcon: ImageView
    private val spaceRightArrow: ImageView
    internal val cancelKey: LinearLayout
    private val cancelIcon: ImageView
    private val cancelLabel: TextView

    // Unavailable / permission surface
    private val unavailableIconHolder: FrameLayout
    private val unavailableIcon: ImageView
    internal val unavailableTitleText: TextView
    internal val unavailableBodyText: TextView
    internal val unavailablePrimaryButton: TextView
    internal val unavailableSecondaryButton: TextView
    internal val unavailableFallbackButton: TextView

    private val allTextViews = mutableListOf<TextView>()

    init {
        clipChildren = false
        clipToPadding = false
        val padH = dp(4)
        val padV = dp(4)
        setPadding(padH, padV, padH, padV)

        val keyGap = dp(4)

        // --- 1. Ready 5-column grid (1 : 3 : 1 weights) ---
        readyGridContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        // Left rail (Col 1)
        val leftRail = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = keyGap
            }
        }

        val undoPair = createIconKey(
            iconRes = CoreR.drawable.undo_24px,
            contentDescription = context.getString(R.string.voice_keyboard_undo_cd),
            bottomMargin = keyGap,
        )
        undoKey = undoPair.first
        undoIcon = undoPair.second
        undoKey.setOnClickListener {
            performKeyHaptic()
            listener?.onUndoClick()
        }

        val leftPair = createIconKey(
            iconRes = CoreR.drawable.baseline_arrow_left_24,
            contentDescription = context.getString(R.string.voice_keyboard_cursor_left_cd),
            bottomMargin = keyGap,
        )
        cursorLeftKey = leftPair.first
        cursorLeftIcon = leftPair.second
        attachRepeatableTouch(cursorLeftKey) { listener?.onCursorLeftStep() }

        val commaTriple = createDualLabelKey(
            primary = "、",
            secondary = "？",
            bottomMargin = keyGap,
        )
        commaKey = commaTriple.first
        commaMainText = commaTriple.second
        commaSubText = commaTriple.third
        commaKey.setOnClickListener {
            performKeyHaptic()
            listener?.onPunctuationClick("、")
        }
        commaKey.setOnLongClickListener {
            performLongPressHaptic()
            listener?.onPunctuationClick("？")
            true
        }

        val switchPair = createIconKey(
            iconRes = CoreR.drawable.language_24dp,
            contentDescription = context.getString(R.string.voice_keyboard_switch_cd),
            bottomMargin = 0,
        )
        switchKey = switchPair.first
        switchIcon = switchPair.second
        switchKey.setOnClickListener {
            performKeyHaptic()
            listener?.onSwitchKeyboardClick()
        }
        switchKey.setOnLongClickListener {
            performLongPressHaptic()
            listener?.onSwitchKeyboardLongClick()
            true
        }

        leftRail.addView(undoKey)
        leftRail.addView(cursorLeftKey)
        leftRail.addView(commaKey)
        leftRail.addView(switchKey)

        // Center column (Cols 2-4, weight 3)
        val centerColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 3f).apply {
                marginEnd = keyGap
            }
        }

        // Center rows 1-3: Voice Studio Deck (weight 3)
        voiceDeck = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 3f).apply {
                bottomMargin = keyGap
            }
        }

        deckContentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        val deckTopBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        languagePillContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            }
        }

        languageChip = TextView(context).apply {
            text = VoiceInputLanguage.shortLabelFor(VoiceInputLanguage.DEFAULT_TAG)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(3), dp(5), dp(3))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                performKeyHaptic()
                listener?.onLanguageToggleClick()
            }
            setOnLongClickListener {
                performLongPressHaptic()
                setLanguagePickerExpanded(true)
                true
            }
        }.also(allTextViews::add)

        languagePillDivider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(14))
        }

        languageDropdownButton = TextView(context).apply {
            text = "▾"
            contentDescription = context.getString(R.string.voice_keyboard_open_language_picker_cd)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(3), dp(7), dp(3))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                performKeyHaptic()
                setLanguagePickerExpanded(!languagePickerExpanded)
            }
        }.also(allTextViews::add)

        languagePillContainer.addView(languageChip)
        languagePillContainer.addView(languagePillDivider)
        languagePillContainer.addView(languageDropdownButton)

        engineChip = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_engine_system)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(3), dp(7), dp(3))
            isClickable = true
            isFocusable = true
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            }
            setOnClickListener {
                performKeyHaptic()
                listener?.onEngineToggleClick()
            }
        }.also(allTextViews::add)

        val topSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        continuousBadge = TextView(context).apply {
            text = context.getString(R.string.voice_input_continuous_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            }
        }.also(allTextViews::add)

        settingsButton = ImageView(context).apply {
            setImageResource(CoreR.drawable.baseline_settings_24)
            contentDescription = context.getString(R.string.voice_keyboard_settings_cd)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            setOnClickListener {
                performKeyHaptic()
                listener?.onSettingsClick()
            }
        }

        deckTopBar.addView(languagePillContainer)
        deckTopBar.addView(engineChip)
        deckTopBar.addView(topSpacer)
        deckTopBar.addView(continuousBadge)
        deckTopBar.addView(settingsButton)

        // Center mic orb holder (generous box + clipChildren=false so ripple circle never clips)
        val micContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }

        micHolder = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(dp(82), dp(82), Gravity.CENTER)
        }

        micRippleView = View(context).apply {
            layoutParams = LayoutParams(dp(66), dp(66), Gravity.CENTER)
            alpha = 0f
        }

        micButton = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(58), dp(58), Gravity.CENTER)
            contentDescription = context.getString(R.string.voice_keyboard_mic_cd)
            isClickable = true
            isFocusable = true
            elevation = dpF(2f)
            setOnClickListener {
                performKeyHaptic()
                listener?.onMicToggleClick()
            }
        }

        micIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
            layoutParams = LayoutParams(dp(28), dp(28), Gravity.CENTER)
        }
        micButton.addView(micIcon)
        micHolder.addView(micRippleView)
        micHolder.addView(micButton)
        micContainer.addView(micHolder)

        statusText = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_tap_to_start)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3)
            }
        }.also(allTextViews::add)

        volumeMeter = VoiceVolumeMeterView(context).apply {
            barCount = 11
            contentDescription = context.getString(R.string.voice_input_volume_meter_content_description)
            layoutParams = LinearLayout.LayoutParams(dp(136), dp(16)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        deckContentContainer.addView(deckTopBar)
        deckContentContainer.addView(micContainer)
        deckContentContainer.addView(statusText)
        deckContentContainer.addView(volumeMeter)

        inlineLanguagePickerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        val pickerHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        }
        languagePickerTitleText = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_language_picker_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }.also(allTextViews::add)

        languagePickerBackButton = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_language_picker_back)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                performKeyHaptic()
                setLanguagePickerExpanded(false)
            }
        }.also(allTextViews::add)

        pickerHeader.addView(languagePickerTitleText)
        pickerHeader.addView(languagePickerBackButton)

        languagePickerGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(6), 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        languagePickerScrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            addView(languagePickerGrid)
        }

        val pickerFooter = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        }

        languagePickerHintText = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_language_picker_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }.also(allTextViews::add)

        languagePickerSettingsButton = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_language_picker_edit)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                performKeyHaptic()
                setLanguagePickerExpanded(false)
                listener?.onSettingsClick()
            }
        }.also(allTextViews::add)

        pickerFooter.addView(languagePickerHintText)
        pickerFooter.addView(languagePickerSettingsButton)

        inlineLanguagePickerContainer.addView(pickerHeader)
        inlineLanguagePickerContainer.addView(languagePickerScrollView)
        inlineLanguagePickerContainer.addView(pickerFooter)

        voiceDeck.addView(deckContentContainer)
        voiceDeck.addView(inlineLanguagePickerContainer)

        // Center Row 4: Wide Space/Glide bar + Cancel button
        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }

        spaceSlideKey = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.voice_keyboard_space_slide_label)
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 2.15f).apply {
                marginEnd = keyGap
            }
        }

        spaceLeftArrow = ImageView(context).apply {
            setImageResource(CoreR.drawable.baseline_arrow_left_24)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            alpha = 0.48f
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        }

        spaceBarIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.baseline_space_bar_24)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
        }

        spaceRightArrow = ImageView(context).apply {
            setImageResource(CoreR.drawable.baseline_arrow_right_24)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            alpha = 0.48f
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        }

        spaceSlideKey.addView(spaceLeftArrow)
        spaceSlideKey.addView(spaceBarIcon)
        spaceSlideKey.addView(spaceRightArrow)
        attachSpaceGlideTouch(spaceSlideKey)

        cancelKey = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), 0)
            contentDescription = context.getString(R.string.voice_input_cancel_content_description)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f)
            setOnClickListener {
                performKeyHaptic()
                listener?.onCancelClick()
            }
        }

        cancelIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.ic_close)
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                marginEnd = dp(2)
            }
        }

        cancelLabel = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_cancel_short)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }.also(allTextViews::add)

        cancelKey.addView(cancelIcon)
        cancelKey.addView(cancelLabel)

        bottomRow.addView(spaceSlideKey)
        bottomRow.addView(cancelKey)

        centerColumn.addView(voiceDeck)
        centerColumn.addView(bottomRow)

        // Right rail (Col 5)
        val rightRail = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }

        val deletePair = createIconKey(
            iconRes = CoreR.drawable.baseline_backspace_24,
            contentDescription = context.getString(R.string.voice_keyboard_delete_cd),
            bottomMargin = keyGap,
        )
        deleteKey = deletePair.first
        deleteIcon = deletePair.second
        attachDeleteTouch(deleteKey)

        val rightPair = createIconKey(
            iconRes = CoreR.drawable.baseline_arrow_right_24,
            contentDescription = context.getString(R.string.voice_keyboard_cursor_right_cd),
            bottomMargin = keyGap,
        )
        cursorRightKey = rightPair.first
        cursorRightIcon = rightPair.second
        attachRepeatableTouch(cursorRightKey) { listener?.onCursorRightStep() }

        val periodTriple = createDualLabelKey(
            primary = "。",
            secondary = "！",
            bottomMargin = keyGap,
        )
        periodKey = periodTriple.first
        periodMainText = periodTriple.second
        periodSubText = periodTriple.third
        periodKey.setOnClickListener {
            performKeyHaptic()
            listener?.onPunctuationClick("。")
        }
        periodKey.setOnLongClickListener {
            performLongPressHaptic()
            listener?.onPunctuationClick("！")
            true
        }

        val enterPair = createIconKey(
            iconRes = CoreR.drawable.baseline_arrow_right_alt_24,
            contentDescription = context.getString(R.string.voice_keyboard_enter_cd),
            bottomMargin = 0,
        )
        enterKey = enterPair.first
        enterIcon = enterPair.second
        enterKey.setOnClickListener {
            performKeyHaptic()
            listener?.onEnterClick()
        }

        rightRail.addView(deleteKey)
        rightRail.addView(cursorRightKey)
        rightRail.addView(periodKey)
        rightRail.addView(enterKey)

        readyGridContainer.addView(leftRail)
        readyGridContainer.addView(centerColumn)
        readyGridContainer.addView(rightRail)

        // --- 2. Inline permission / unavailable recovery surface ---
        unavailableContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isVisible = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        unavailableIconHolder = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                bottomMargin = dp(8)
            }
        }
        unavailableIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
            layoutParams = LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        unavailableIconHolder.addView(unavailableIcon)

        unavailableTitleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        }.also(allTextViews::add)

        unavailableBodyText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }.also(allTextViews::add)

        unavailablePrimaryButton = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(18), dp(8), dp(18), dp(8))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }.also(allTextViews::add)

        val secondaryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        unavailableSecondaryButton = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = true
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        }.also(allTextViews::add)

        unavailableFallbackButton = TextView(context).apply {
            text = context.getString(R.string.voice_keyboard_switch_to_text_keyboard)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                performKeyHaptic()
                listener?.onSwitchToTextKeyboardClick()
            }
        }.also(allTextViews::add)

        secondaryRow.addView(unavailableSecondaryButton)
        secondaryRow.addView(unavailableFallbackButton)

        unavailableContainer.addView(unavailableIconHolder)
        unavailableContainer.addView(unavailableTitleText)
        unavailableContainer.addView(unavailableBodyText)
        unavailableContainer.addView(unavailablePrimaryButton)
        unavailableContainer.addView(secondaryRow)

        addView(readyGridContainer)
        addView(unavailableContainer)

        applyPalette(currentPalette)
        render(currentState)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val nowCompact = measuredWidth in 1 until dp(300)
        if (nowCompact != compactWidth) {
            compactWidth = nowCompact
            updateCompactLayoutMetrics(requestRelayout = false)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDetachedFromWindow() {
        stopRepeatLoop()
        if (languagePickerExpanded) {
            setLanguagePickerExpanded(false)
        }
        clearLanguagePickerViews()
        super.onDetachedFromWindow()
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        fontSnapshot = snapshot
        allTextViews.forEach { tv ->
            KeyboardFontApplicator.apply(tv, snapshot)
        }
        pickerTextViews.forEach { tv ->
            KeyboardFontApplicator.apply(tv, snapshot)
        }
    }

    fun setLanguagePickerExpanded(expanded: Boolean) {
        val allowed = expanded &&
            currentState.showLanguageSelector &&
            currentState.readiness is VoiceKeyboardReadiness.Ready
        languagePickerExpanded = allowed
        deckContentContainer.isVisible = !allowed
        inlineLanguagePickerContainer.isVisible = allowed
        languageDropdownButton.text = if (allowed) "▴" else "▾"
        if (allowed) {
            rebuildLanguagePickerIfNeeded()
        }
    }

    fun setDeleteLeftFlickEnabled(enabled: Boolean) {
        deleteLeftFlickEnabled = enabled
    }

    fun setKeyVibrationEnabled(enabled: Boolean) {
        keyVibrationEnabled = enabled
    }

    fun setDeleteUpFlickEnabled(enabled: Boolean) {
        deleteUpFlickEnabled = enabled
    }

    fun setDeleteDownFlickEnabled(enabled: Boolean) {
        deleteDownFlickEnabled = enabled
    }

    fun setFlickSensitivityValue(sensitivity: Int) {
        // Matches the app's sensitivity scale (higher value = larger distance threshold).
        val clamped = sensitivity.coerceIn(40, 200)
        deleteFlickThresholdPx = dpF(clamped * 0.28f).coerceAtLeast(touchSlopPx)
    }

    fun setEnterDrawable(drawable: Drawable?) {
        if (drawable != null) {
            enterIcon.setImageDrawable(drawable)
        } else {
            enterIcon.setImageResource(CoreR.drawable.baseline_arrow_right_alt_24)
        }
        enterIcon.setColorFilter(currentPalette.primaryButtonText)
    }

    fun setSpaceConversionMode(enabled: Boolean) {
        val changed = spaceConversionMode != enabled
        spaceConversionMode = enabled
        spaceBarIcon.setImageResource(
            if (enabled) CoreR.drawable.henkan else CoreR.drawable.baseline_space_bar_24,
        )
        spaceBarIcon.setColorFilter(currentPalette.secondaryButtonIcon)
        spaceSlideKey.contentDescription = context.getString(
            if (enabled) R.string.voice_keyboard_convert_cd else R.string.voice_keyboard_space_slide_label,
        )
        if (changed) {
            updateSpaceIconMetrics()
        }
    }

    private fun updateSpaceIconMetrics() {
        (spaceBarIcon.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (spaceConversionMode) {
                lp.width = if (compactWidth) dp(24) else dp(30)
                lp.height = if (compactWidth) dp(17) else dp(20)
            } else {
                val iconSize = if (compactWidth) dp(20) else dp(24)
                lp.width = iconSize
                lp.height = iconSize
            }
            lp.marginStart = if (compactWidth) dp(2) else dp(6)
            lp.marginEnd = if (compactWidth) dp(2) else dp(6)
            spaceBarIcon.layoutParams = lp
        }
    }

    fun applyPalette(palette: VoiceInputPalette) {
        currentPalette = palette

        val surfaceBg = ColorUtils.setAlphaComponent(palette.overlayBackground, 255)
        setBackgroundColor(surfaceBg)

        val deckBg = palette.barBackground
        val keyBg = palette.secondaryButtonBg
        val keyFg = palette.secondaryButtonIcon

        voiceDeck.background = roundedRect(deckBg, dpF(14f))
        listOf(
            undoKey,
            cursorLeftKey,
            commaKey,
            switchKey,
            deleteKey,
            cursorRightKey,
            periodKey,
            spaceSlideKey,
            cancelKey,
        ).forEach { key ->
            key.background = roundedRect(keyBg, dpF(10f))
        }
        enterKey.background = roundedRect(palette.primaryButtonBg, dpF(10f))

        listOf(
            undoIcon,
            cursorLeftIcon,
            switchIcon,
            deleteIcon,
            cursorRightIcon,
            spaceLeftArrow,
            spaceBarIcon,
            spaceRightArrow,
            cancelIcon,
        ).forEach {
            it.setColorFilter(keyFg)
        }
        enterIcon.setColorFilter(palette.primaryButtonText)

        listOf(commaMainText, periodMainText, cancelLabel).forEach {
            it.setTextColor(keyFg)
        }
        listOf(commaSubText, periodSubText).forEach {
            it.setTextColor(ColorUtils.setAlphaComponent(keyFg, 165))
        }

        val pillBg = ColorUtils.blendARGB(deckBg, keyBg, 0.72f)
        val pillFg = palette.primaryText
        languagePillContainer.background = pillDrawable(pillBg)
        languageChip.setTextColor(pillFg)
        languagePillDivider.setBackgroundColor(ColorUtils.setAlphaComponent(pillFg, 64))
        languageDropdownButton.setTextColor(ColorUtils.setAlphaComponent(pillFg, 210))
        engineChip.background = pillDrawable(pillBg)
        engineChip.setTextColor(pillFg)
        continuousBadge.background = pillDrawable(palette.badgeBg)
        continuousBadge.setTextColor(palette.badgeText)
        settingsButton.setColorFilter(palette.secondaryText)
        languagePickerTitleText.setTextColor(palette.primaryText)
        languagePickerBackButton.background = pillDrawable(keyBg)
        languagePickerBackButton.setTextColor(keyFg)
        languagePickerHintText.setTextColor(palette.secondaryText)
        languagePickerSettingsButton.setTextColor(palette.pausedAccent)
        if (languagePickerExpanded) {
            rebuildLanguagePickerIfNeeded()
        }

        statusText.setTextColor(palette.primaryText)
        volumeMeter.setColors(
            active = palette.activeAccent,
            paused = palette.pausedAccent,
            idle = palette.secondaryText,
        )

        // Unavailable card colors
        unavailableContainer.background = roundedRect(deckBg, dpF(14f))
        unavailableIconHolder.background = circleDrawable(palette.badgeBg)
        unavailableIcon.setColorFilter(palette.badgeText)
        unavailableTitleText.setTextColor(palette.primaryText)
        unavailableBodyText.setTextColor(palette.secondaryText)
        unavailablePrimaryButton.background = pillDrawable(palette.primaryButtonBg)
        unavailablePrimaryButton.setTextColor(palette.primaryButtonText)
        unavailableSecondaryButton.background = pillDrawable(keyBg)
        unavailableSecondaryButton.setTextColor(keyFg)
        unavailableFallbackButton.background = pillDrawable(keyBg)
        unavailableFallbackButton.setTextColor(keyFg)

        applyDynamicMicStyle(currentState)
    }

    fun render(state: VoiceKeyboardRenderState) {
        currentState = state
        when (val readiness = state.readiness) {
            is VoiceKeyboardReadiness.Ready -> {
                readyGridContainer.isVisible = true
                unavailableContainer.isVisible = false
                renderReadyState(state)
            }

            is VoiceKeyboardReadiness.PermissionRequired -> {
                stopRepeatLoop()
                setLanguagePickerExpanded(false)
                readyGridContainer.isVisible = false
                unavailableContainer.isVisible = true
                unavailableTitleText.text = context.getString(R.string.voice_keyboard_perm_title)
                unavailableBodyText.text = context.getString(
                    if (readiness.permanentlyDenied) {
                        R.string.voice_keyboard_perm_body_denied
                    } else {
                        R.string.voice_keyboard_perm_body
                    },
                )
                unavailablePrimaryButton.text = context.getString(
                    if (readiness.permanentlyDenied) {
                        R.string.voice_keyboard_perm_action_settings
                    } else {
                        R.string.voice_keyboard_perm_action_allow
                    },
                )
                unavailablePrimaryButton.setOnClickListener {
                    performKeyHaptic()
                    listener?.onRequestPermissionClick(openSettingsIfDenied = readiness.permanentlyDenied)
                }
                unavailableSecondaryButton.isVisible = false
            }

            is VoiceKeyboardReadiness.SystemRecognizerUnavailable -> {
                stopRepeatLoop()
                setLanguagePickerExpanded(false)
                readyGridContainer.isVisible = false
                unavailableContainer.isVisible = true
                unavailableTitleText.text = context.getString(R.string.voice_keyboard_unavail_title)
                unavailableBodyText.text = context.getString(R.string.voice_keyboard_unavail_body)
                unavailablePrimaryButton.text = context.getString(R.string.voice_keyboard_open_voice_settings)
                unavailablePrimaryButton.setOnClickListener {
                    performKeyHaptic()
                    listener?.onSettingsClick()
                }
                unavailableSecondaryButton.isVisible = false
            }

            is VoiceKeyboardReadiness.AiModelNotConfigured -> {
                stopRepeatLoop()
                setLanguagePickerExpanded(false)
                readyGridContainer.isVisible = false
                unavailableContainer.isVisible = true
                unavailableTitleText.text = context.getString(R.string.voice_keyboard_ai_missing_title)
                unavailableBodyText.text = context.getString(R.string.voice_keyboard_ai_missing_body)
                unavailablePrimaryButton.text = context.getString(R.string.voice_keyboard_switch_to_system_engine)
                unavailablePrimaryButton.setOnClickListener {
                    performKeyHaptic()
                    listener?.onSwitchToSystemEngineClick()
                }
                unavailableSecondaryButton.isVisible = true
                unavailableSecondaryButton.text = context.getString(R.string.voice_keyboard_open_voice_settings)
                unavailableSecondaryButton.setOnClickListener {
                    performKeyHaptic()
                    listener?.onSettingsClick()
                }
            }
        }
    }

    /**
     * Static preview mode for Settings keyboard preview cards.
     */
    fun renderPreview() {
        render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                systemState = SystemVoiceUiState(
                    phase = SystemVoiceInputPhase.LISTENING,
                    rmsNormalized = 0.62f,
                    continuous = true,
                ),
                recognitionLanguage = "ja-JP",
                engine = "system",
                canSwitchEngine = false,
                continuousListeningEnabled = true,
            ),
        )
    }

    private fun renderReadyState(state: VoiceKeyboardRenderState) {
        languagePillContainer.isVisible = state.showLanguageSelector
        if (!state.showLanguageSelector && languagePickerExpanded) {
            setLanguagePickerExpanded(false)
        }
        languageChip.text = VoiceInputLanguage.shortLabelFor(state.recognitionLanguage)
        if (languagePickerExpanded) {
            rebuildLanguagePickerIfNeeded()
        }
        engineChip.text = context.getString(
            if (state.engine == "ai") R.string.voice_keyboard_engine_ai else R.string.voice_keyboard_engine_system,
        )
        engineChip.isVisible = state.canSwitchEngine && !compactWidth
        continuousBadge.isVisible = state.continuousListeningEnabled && state.engine != "ai" && !compactWidth

        statusText.text = when {
            state.aiTranscribing -> context.getString(R.string.voice_input_transcribing)
            state.aiRecording -> context.getString(R.string.voice_input_status_listening)
            state.systemState.phase == SystemVoiceInputPhase.PREPARING && state.isSwitchingLanguage ->
                context.getString(R.string.voice_input_status_switching_language)
            state.systemState.phase == SystemVoiceInputPhase.PREPARING ->
                context.getString(R.string.voice_input_status_preparing)
            state.systemState.phase == SystemVoiceInputPhase.LISTENING ->
                context.getString(R.string.voice_input_status_listening)
            state.systemState.phase == SystemVoiceInputPhase.SEGMENT_PAUSED ->
                context.getString(R.string.voice_input_status_paused)
            state.systemState.phase == SystemVoiceInputPhase.STOPPING ->
                context.getString(R.string.voice_input_status_stopping)
            else -> context.getString(R.string.voice_keyboard_tap_to_start)
        }

        val meterPhase = when {
            state.aiRecording -> SystemVoiceInputPhase.LISTENING
            state.aiTranscribing -> SystemVoiceInputPhase.SEGMENT_PAUSED
            else -> state.systemState.phase
        }
        val meterLevel = when {
            state.aiRecording -> 0.55f
            state.aiTranscribing -> 0.12f
            else -> state.systemState.rmsNormalized
        }
        volumeMeter.update(meterPhase, meterLevel)

        cancelKey.alpha = if (state.isActiveSession) 1.0f else 0.72f
        applyDynamicMicStyle(state)
    }

    private fun applyDynamicMicStyle(state: VoiceKeyboardRenderState) {
        val micBgColor = when {
            state.isListeningOrRecording -> currentPalette.activeAccent
            state.isPausedOrWaiting -> currentPalette.pausedAccent
            else -> currentPalette.primaryButtonBg
        }
        micButton.background = circleDrawable(micBgColor)
        micIcon.setColorFilter(VoiceInputPalette.iconColorOn(micBgColor))

        if (state.isListeningOrRecording) {
            micRippleView.background = circleDrawable(currentPalette.rippleColor)
            val rms = if (state.aiRecording) 0.55f else state.systemState.rmsNormalized
            val scale = 1.02f + rms.coerceIn(0f, 1f) * 0.28f
            micRippleView.scaleX = scale
            micRippleView.scaleY = scale
            micRippleView.alpha = 1f
        } else if (state.isPausedOrWaiting) {
            micRippleView.background = circleDrawable(
                ColorUtils.setAlphaComponent(currentPalette.pausedAccent, 48),
            )
            micRippleView.scaleX = 1.06f
            micRippleView.scaleY = 1.06f
            micRippleView.alpha = 1f
        } else {
            micRippleView.alpha = 0f
            micRippleView.scaleX = 1f
            micRippleView.scaleY = 1f
        }
    }

    private fun updateCompactLayoutMetrics(requestRelayout: Boolean = true) {
        engineChip.isVisible = currentState.canSwitchEngine && !compactWidth
        continuousBadge.isVisible =
            currentState.continuousListeningEnabled && currentState.engine != "ai" && !compactWidth
        languagePickerHintText.isVisible = !compactWidth
        if (languagePickerExpanded) {
            rebuildLanguagePickerIfNeeded()
        }
        cancelLabel.isVisible = !compactWidth
        (cancelIcon.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.marginEnd = if (compactWidth) 0 else dp(2)
            cancelIcon.layoutParams = lp
        }
        val keyIconSize = if (compactWidth) dp(20) else dp(24)
        listOf(undoIcon, cursorLeftIcon, switchIcon, deleteIcon, cursorRightIcon, enterIcon).forEach { icon ->
            (icon.layoutParams as? LayoutParams)?.let { lp ->
                lp.width = keyIconSize
                lp.height = keyIconSize
                icon.layoutParams = lp
            }
        }
        updateSpaceIconMetrics()
        val micSize = if (compactWidth) dp(42) else dp(56)
        val rippleSize = if (compactWidth) dp(48) else dp(64)
        val holderSize = if (compactWidth) dp(56) else dp(78)
        micHolder.layoutParams = (micHolder.layoutParams as LayoutParams).apply {
            width = holderSize
            height = holderSize
        }
        micRippleView.layoutParams = (micRippleView.layoutParams as LayoutParams).apply {
            width = rippleSize
            height = rippleSize
        }
        micButton.layoutParams = (micButton.layoutParams as LayoutParams).apply {
            width = micSize
            height = micSize
        }
        micIcon.layoutParams = (micIcon.layoutParams as LayoutParams).apply {
            val iconSize = if (compactWidth) dp(22) else dp(28)
            width = iconSize
            height = iconSize
        }
        volumeMeter.layoutParams = (volumeMeter.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (compactWidth) dp(92) else dp(136)
        }
        if (requestRelayout) {
            requestLayout()
        }
    }

    private fun createIconKey(
        @DrawableRes iconRes: Int,
        contentDescription: String,
        bottomMargin: Int,
    ): Pair<FrameLayout, ImageView> {
        val container = FrameLayout(context).apply {
            this.contentDescription = contentDescription
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                this.bottomMargin = bottomMargin
            }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        container.addView(icon)
        return container to icon
    }

    private fun createDualLabelKey(
        primary: String,
        secondary: String,
        bottomMargin: Int,
    ): Triple<FrameLayout, TextView, TextView> {
        val container = FrameLayout(context).apply {
            contentDescription = "$primary / $secondary"
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                this.bottomMargin = bottomMargin
            }
        }
        val main = TextView(context).apply {
            text = primary
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            // Fullwidth Japanese punctuation glyphs sit in the bottom-left of their em-box;
            // nudge visually toward the center of the keycap.
            if (primary == "、" || primary == "。") {
                translationX = dpF(4f)
                translationY = -dpF(4f)
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }.also(allTextViews::add)

        val sub = TextView(context).apply {
            text = secondary
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            gravity = Gravity.END or Gravity.TOP
            setPadding(0, dp(2), dp(4), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP)
        }.also(allTextViews::add)

        container.addView(main)
        container.addView(sub)
        return Triple(container, main, sub)
    }

    private enum class DeleteFlickDirection {
        NONE,
        LEFT,
        UP,
        DOWN,
    }

    private fun resolveDeleteFlickDirection(dx: Float, dy: Float): DeleteFlickDirection {
        val threshold = deleteFlickThresholdPx
        if (abs(dx) < threshold && abs(dy) < threshold) return DeleteFlickDirection.NONE
        return when {
            abs(dx) >= abs(dy) && dx < 0f && deleteLeftFlickEnabled -> DeleteFlickDirection.LEFT
            abs(dy) > abs(dx) && dy < 0f && deleteUpFlickEnabled -> DeleteFlickDirection.UP
            abs(dy) > abs(dx) && dy > 0f && deleteDownFlickEnabled -> DeleteFlickDirection.DOWN
            else -> DeleteFlickDirection.NONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDeleteTouch(view: View) {
        var downX = 0f
        var downY = 0f
        var pendingFlick = DeleteFlickDirection.NONE
        var repeatStarted = false

        fun resetDeleteIcon() {
            deleteIcon.setImageResource(CoreR.drawable.baseline_backspace_24)
            deleteIcon.setColorFilter(currentPalette.secondaryButtonIcon)
        }

        fun applyFlickPreviewIcon(direction: DeleteFlickDirection) {
            val resId = when (direction) {
                DeleteFlickDirection.LEFT -> CoreR.drawable.backspace_24px_until_symbol
                DeleteFlickDirection.UP -> CoreR.drawable.backspace_24px_after_cursor
                DeleteFlickDirection.DOWN -> CoreR.drawable.undo_24px
                DeleteFlickDirection.NONE -> CoreR.drawable.baseline_backspace_24
            }
            deleteIcon.setImageResource(resId)
            deleteIcon.setColorFilter(currentPalette.secondaryButtonIcon)
        }

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    downX = event.x
                    downY = event.y
                    pendingFlick = DeleteFlickDirection.NONE
                    repeatStarted = false
                    stopRepeatLoop()
                    val runnable = object : Runnable {
                        override fun run() {
                            if (!v.isPressed || pendingFlick != DeleteFlickDirection.NONE) return
                            if (!repeatStarted) {
                                repeatStarted = true
                                performKeyHaptic()
                                if (listener?.onDeleteLongPress() == true) return
                            }
                            listener?.onDeleteStep()
                            mainHandler.postDelayed(this, REPEAT_INTERVAL_MS)
                        }
                    }
                    activeRepeatRunnable = runnable
                    mainHandler.postDelayed(runnable, REPEAT_INITIAL_DELAY_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!repeatStarted) {
                        val nextFlick = resolveDeleteFlickDirection(event.x - downX, event.y - downY)
                        if (nextFlick != pendingFlick) {
                            pendingFlick = nextFlick
                            if (nextFlick != DeleteFlickDirection.NONE) {
                                stopRepeatLoop()
                            }
                            applyFlickPreviewIcon(nextFlick)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    stopRepeatLoop()
                    resetDeleteIcon()
                    if (!repeatStarted) {
                        val finalFlick = resolveDeleteFlickDirection(event.x - downX, event.y - downY)
                        performKeyHaptic()
                        when (finalFlick) {
                            DeleteFlickDirection.LEFT -> listener?.onDeleteLeftFlick()
                            DeleteFlickDirection.UP -> listener?.onDeleteUpFlick()
                            DeleteFlickDirection.DOWN -> listener?.onDeleteDownFlick()
                            DeleteFlickDirection.NONE -> listener?.onDeleteStep()
                        }
                    }
                    pendingFlick = DeleteFlickDirection.NONE
                    repeatStarted = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    stopRepeatLoop()
                    resetDeleteIcon()
                    pendingFlick = DeleteFlickDirection.NONE
                    repeatStarted = false
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachRepeatableTouch(view: View, onStep: () -> Unit) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    performKeyHaptic()
                    onStep()
                    stopRepeatLoop()
                    val runnable = object : Runnable {
                        override fun run() {
                            if (!v.isPressed) return
                            onStep()
                            mainHandler.postDelayed(this, REPEAT_INTERVAL_MS)
                        }
                    }
                    activeRepeatRunnable = runnable
                    mainHandler.postDelayed(runnable, REPEAT_INITIAL_DELAY_MS)
                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    v.isPressed = false
                    stopRepeatLoop()
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSpaceGlideTouch(view: View) {
        var downX = 0f
        var lastStepX = 0f
        var gliding = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    downX = event.x
                    lastStepX = event.x
                    gliding = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDx = event.x - downX
                    if (!gliding && abs(totalDx) >= touchSlopPx) {
                        gliding = true
                        lastStepX = event.x
                    }
                    if (gliding) {
                        var delta = event.x - lastStepX
                        while (delta >= slideStepPx) {
                            listener?.onCursorRightStep()
                            lastStepX += slideStepPx
                            delta -= slideStepPx
                        }
                        while (delta <= -slideStepPx) {
                            listener?.onCursorLeftStep()
                            lastStepX -= slideStepPx
                            delta += slideStepPx
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (!gliding) {
                        performKeyHaptic()
                        listener?.onSpaceClick()
                    }
                    gliding = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    gliding = false
                    true
                }

                else -> false
            }
        }
    }

    private fun clearLanguagePickerViews() {
        pickerTextViews.forEach { it.setOnClickListener(null) }
        pickerTextViews.clear()
        languagePickerGrid.removeAllViews()
        lastPickerSignature = null
    }

    private fun rebuildLanguagePickerIfNeeded() {
        val activeTag = VoiceInputLanguage.normalizeTag(currentState.recognitionLanguage)
        val quickTags = VoiceInputLanguage.parseQuickLanguages(
            VoiceInputLanguage.serializeQuickLanguages(currentState.quickLanguages),
        )
        val signature = PickerSignature(
            activeTag = activeTag,
            quickTags = quickTags,
            compact = compactWidth,
            pausedAccent = currentPalette.pausedAccent,
            secondaryButtonBg = currentPalette.secondaryButtonBg,
            primaryText = currentPalette.primaryText,
            badgeBg = currentPalette.badgeBg,
            badgeText = currentPalette.badgeText,
        )
        if (signature == lastPickerSignature && languagePickerGrid.childCount > 0) return

        clearLanguagePickerViews()
        lastPickerSignature = signature

        val quickSet = quickTags.map { it.lowercase() }.toSet()
        val orderedFavorites = quickTags.mapNotNull { VoiceInputLanguage.fromExactTag(it) }
        val favoriteEntriesSet = orderedFavorites.toSet()
        val orderedLanguages = orderedFavorites + VoiceInputLanguage.entries.filter { it !in favoriteEntriesSet }

        val columns = if (compactWidth) 1 else 2
        val gap = dp(4)
        var row: LinearLayout? = null
        orderedLanguages.forEachIndexed { index, lang ->
            if (index % columns == 0) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (index > 0) topMargin = gap
                    }
                }.also(languagePickerGrid::addView)
            }
            val isSelected = lang.bcp47Tag.equals(activeTag, ignoreCase = true)
            val isFavorite = lang.bcp47Tag.lowercase() in quickSet
            val labelText = buildString {
                if (isFavorite) append("★ ")
                append(lang.nativeName)
                if (isSelected) append(" ✓")
            }
            val itemView = TextView(context).apply {
                text = labelText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = roundedRect(
                    color = if (isSelected) currentPalette.pausedAccent else currentPalette.secondaryButtonBg,
                    radiusPx = dpF(8f),
                )
                setTextColor(
                    if (isSelected) {
                        VoiceInputPalette.iconColorOn(currentPalette.pausedAccent)
                    } else {
                        currentPalette.primaryText
                    },
                )
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (columns > 1 && index % columns == 0) marginEnd = gap
                }
                setOnClickListener {
                    performKeyHaptic()
                    setLanguagePickerExpanded(false)
                    listener?.onLanguageSelected(lang.bcp47Tag)
                }
            }
            KeyboardFontApplicator.apply(itemView, fontSnapshot)
            pickerTextViews.add(itemView)
            row?.addView(itemView)
        }
        // Keep the last 2-column row balanced if odd number of languages.
        if (columns == 2 && orderedLanguages.size % 2 == 1) {
            row?.addView(
                View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                },
            )
        }
    }

    private fun stopRepeatLoop() {
        activeRepeatRunnable?.let(mainHandler::removeCallbacks)
        activeRepeatRunnable = null
    }

    private fun performKeyHaptic() {
        if (!keyVibrationEnabled) return
        if (listener?.onPerformHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) != true) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun performLongPressHaptic() {
        if (!keyVibrationEnabled) return
        if (listener?.onPerformHapticFeedback(HapticFeedbackConstants.LONG_PRESS) != true) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun roundedRect(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(color)
        }

    private fun pillDrawable(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(999f)
            setColor(color)
        }

    private fun circleDrawable(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    companion object {
        private const val REPEAT_INITIAL_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS = 65L
    }
}
