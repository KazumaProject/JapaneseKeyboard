package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.ViewAnimator
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationSample
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationStep
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationValidation
import com.kazumaproject.adaptive_keyboard.adaptation.NaturalTextCalibrator
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPresentationContext
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle
import com.kazumaproject.adaptive_keyboard.view.AdaptiveCalibrationView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardKeyPresentation
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.navigateSafely
import com.kazumaproject.markdownhelperkeyboard.sumire_special_key.SumireSpecialKeyRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Guided calibration screen with multi-layer visual guides:
 * 1. Mini overview keyboard map highlighting the current target key & completed keys
 * 2. 5-way flick cross card (for 12-key) highlighting the exact tap/flick direction
 * 3. Live sentence highlight bar (for Precise mode)
 * 4. Dotted-grid touch canvas with target position ring and animated directional flick guide arrow
 */
@AndroidEntryPoint
class FitCalibrationFragment : Fragment() {

    @Inject lateinit var sumireKeys: SumireSpecialKeyRepository
    private var sumireGuide: FitSumireGuide? = null
    private lateinit var layoutKind: AdaptiveLayoutKind
    private lateinit var prefs: AdaptivePreferences
    private lateinit var theme: AdaptiveRenderTheme
    private var calibrationMode: CalibrationMode = CalibrationMode.QUICK

    private var rootScroll: ScrollView? = null
    private var contentContainer: View? = null
    private var progressBar: ProgressBar? = null
    private var counterView: TextView? = null
    private var sentenceBanner: ViewAnimator? = null
    private var actionBadge: TextView? = null
    private var instructionView: TextView? = null
    private var targetGlyphView: TextView? = null
    private var miniMapContainer: LinearLayout? = null
    private var flickCrossContainer: GridLayout? = null
    private var calibrationView: AdaptiveCalibrationView? = null
    private val modeButtons = mutableMapOf<CalibrationMode, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kindName = arguments?.getString(BaseFitPreferenceFragment.ARG_LAYOUT_KIND)
        layoutKind = runCatching { AdaptiveLayoutKind.valueOf(kindName ?: "") }
            .getOrDefault(AdaptiveLayoutKind.TENKEY)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val keyboardContext = KeyboardPresentationContext.create(ctx)
        theme = KeyboardVisualStyle.read(keyboardContext).adaptiveTheme(keyboardContext, layoutKind)
        val accentTint = ColorStateList.valueOf(theme.accentColor)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        prefs = AdaptivePreferences(ctx)
        val surface = AdaptivePreferences.currentOrientationSurface(ctx)
        if (!prefs.canSaveCalibration(layoutKind, prefs.calibrationProfileId(layoutKind, surface))) {
            return TextView(ctx).apply {
                setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
                text = getString(R.string.fit_calibration_capacity, AdaptivePreferences.MAX_CUSTOM_PROFILES)
            }
        }

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(20f))
        }

        // 1. Mode Selector Row (Quick / Precise)
        val modeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10f) }
        }
        val modeLabels = listOf(
            CalibrationMode.QUICK to getString(R.string.fit_calibration_mode_quick),
            CalibrationMode.PRECISE to getString(
                if (layoutKind == AdaptiveLayoutKind.TENKEY) R.string.fit_calibration_mode_precise_tenkey
                else R.string.fit_calibration_mode_precise_qwerty,
            ),
        )
        modeButtons.clear()
        for ((m, label) in modeLabels) {
            val btn = Button(ctx).apply {
                text = label
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4f)
                }
                setOnClickListener {
                    if (calibrationMode == m) return@setOnClickListener
                    calibrationMode = m
                    restartCalibration()
                }
            }
            modeButtons[m] = btn
            modeRow.addView(btn)
        }
        content.addView(modeRow)

        // 2. Progress Row
        val progressHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(4f) }
        }
        val titleHint = TextView(ctx).apply {
            setTextColor(theme.textColor)
            text = getString(
                if (layoutKind == AdaptiveLayoutKind.TENKEY) R.string.fit_calibration_header_tenkey
                else R.string.fit_calibration_header_qwerty,
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val counter = TextView(ctx).apply {
            setTextColor(theme.textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
        }
        counterView = counter
        progressHeader.addView(titleHint)
        progressHeader.addView(counter)
        content.addView(progressHeader)

        val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = accentTint
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6f),
            ).apply { bottomMargin = dp(10f) }
        }
        progressBar = pb
        content.addView(pb)

        // Measure both messages up front. Different scripts and wrapping must not move
        // the touch surface when the prompt ends or the user undoes that step.
        fun promptLabel() = TextView(ctx).apply {
            setTextColor(theme.specialTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        val banner = ViewAnimator(ctx).apply {
            measureAllChildren = true
            addView(promptLabel())
            addView(promptLabel().apply { setText(R.string.fit_calibration_remaining_keys) })
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                setColor(theme.fieldPalette.specialKeyArgb)
                cornerRadius = 12f * density
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10f) }
        }
        sentenceBanner = banner
        content.addView(banner)

        // 4. Visual Guide Card: Mini Overview Map + Flick Cross Guide + Target Action Prompt
        val guideCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                setColor(theme.fieldPalette.keyArgb)
                cornerRadius = 14f * density
                setStroke(dp(1f), theme.fieldPalette.borderArgb)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10f) }
        }

        val topGuideRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Left: Target Glyph + Action Badge + Instruction
        val targetCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f)
        }
        val glyphBox = TextView(ctx).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.selectedTextColor)
            background = GradientDrawable().apply {
                setColor(theme.accentColor)
                cornerRadius = 12f * density
            }
            layoutParams = LinearLayout.LayoutParams(dp(48f), dp(48f)).apply {
                marginEnd = dp(10f)
            }
        }
        targetGlyphView = glyphBox

        val textStack = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val badge = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.accentColor)
        }
        actionBadge = badge
        val inst = TextView(ctx).apply {
            // Keep the pad at the same height for one- and two-line prompts.
            minLines = 2
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.textColor)
        }
        instructionView = inst
        textStack.addView(badge)
        textStack.addView(inst)

        targetCol.addView(glyphBox)
        targetCol.addView(textStack)
        topGuideRow.addView(targetCol)

        // Right: 5-way Flick Cross Guide (visible for TenKey)
        val crossGrid = GridLayout(ctx).apply {
            columnCount = 3
            rowCount = 3
            visibility = if (layoutKind == AdaptiveLayoutKind.TENKEY) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            }
        }
        flickCrossContainer = crossGrid
        topGuideRow.addView(crossGrid)
        guideCard.addView(topGuideRow)

        // Mini Overview Keyboard Map (shows which key in the full layout is being calibrated)
        val miniMapLabel = TextView(ctx).apply {
            text = getString(R.string.fit_calibration_overview_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(theme.subTextColor)
            setPadding(0, dp(8f), 0, dp(4f))
        }
        guideCard.addView(miniMapLabel)

        val miniGrid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        miniMapContainer = miniGrid
        guideCard.addView(miniGrid)
        content.addView(guideCard)

        // 5. Guide Toggles & Undo Toolbar
        val toolRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8f) }
        }
        val chkGuide = CheckBox(ctx).apply {
            setTextColor(theme.textColor)
            buttonTintList = accentTint
            text = getString(R.string.fit_calibration_toggle_guide)
            isChecked = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnCheckedChangeListener { _, checked -> calibrationView?.showPositionGuide = checked }
        }
        val chkOrigin = CheckBox(ctx).apply {
            setTextColor(theme.textColor)
            buttonTintList = accentTint
            text = getString(R.string.fit_calibration_toggle_vectors)
            isChecked = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnCheckedChangeListener { _, checked -> calibrationView?.showOriginAndVectors = checked }
        }
        val undoBtn = Button(ctx).apply {
            text = getString(R.string.fit_calibration_undo)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener { calibrationView?.undoStep() }
        }
        toolRow.addView(chkGuide)
        toolRow.addView(chkOrigin)
        toolRow.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        toolRow.addView(undoBtn)
        content.addView(toolRow)

        // 6. Dotted Touch Calibration Pad
        val pad = AdaptiveCalibrationView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(250f),
            )
            onStepChanged = { step, idx, total ->
                renderGuideForStep(step, idx, total)
            }
            onStepRejected = {
                actionBadge?.setText(R.string.fit_calibration_retry)
            }
            onCalibrationCompleted = { recordedSamples ->
                handleCalibrationFinished(recordedSamples)
            }
        }
        calibrationView = pad
        content.addView(pad)

        val scroll = ScrollView(ctx).apply {
            setBackgroundColor(theme.fieldPalette.backgroundArgb)
            addView(content)
        }
        rootScroll = scroll
        contentContainer = content
        ResponsiveSettingsLayout.applyCenteredMaxWidth(content)
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = contentContainer ?: return
        if (layoutKind == AdaptiveLayoutKind.TENKEY && prefs.isFitSumire) {
            loadFitSumireGuide(sumireKeys, content) {
                sumireGuide = it
                restartCalibration()
            }
        } else restartCalibration()
    }

    private fun restartCalibration() {
        if (context == null) return
        for ((m, btn) in modeButtons) {
            val active = m == calibrationMode
            btn.isSelected = active
            btn.setBackgroundColor(if (active) theme.accentColor else theme.fieldPalette.specialKeyArgb)
            btn.setTextColor(if (active) theme.selectedTextColor else theme.specialTextColor)
        }
        val guide = sumireGuide
        val appearance = when {
            guide != null -> fitSumireAppearance()
            layoutKind == AdaptiveLayoutKind.TENKEY -> KeyboardKeyPresentation.adaptiveTenkeyAppearance()
            else -> KeyboardKeyPresentation.adaptiveQwertyAppearance()
        }
        calibrationView?.startSession(
            layoutKind, calibrationMode, theme, appearance, guide?.calibrationKeys, guide?.let { it::icon },
        )
    }

    private fun TextView.guideLabel(id: String, label: String, size: Int): CharSequence {
        val guide = sumireGuide ?: return label
        val slot = guide.calibrationKeys.firstOrNull { it.id == id && it.label == label } ?: return label
        val resId = guide.icon(slot) ?: return label
        val icon = KeyboardFontGlyphDrawable.create(context, resId, theme.iconFont)?.mutate() ?: return label
        icon.setBounds(0, 0, size, size)
        icon.setTint(currentTextColor)
        return SpannableStringBuilder(label).apply {
            setSpan(ImageSpan(icon), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun renderGuideForStep(step: CalibrationStep, idx: Int, total: Int) {
        val ctx = context ?: return
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        counterView?.text = "${idx + 1} / $total"
        progressBar?.progress = if (total > 0) ((idx * 100) / total) else 0

        val spaceLabel = getString(R.string.fit_calibration_space_label)
        val glyphText = if (sumireGuide == null && step.keyId == AdaptivePresets.KEY_ID_SPACE) spaceLabel else step.targetLabel
        targetGlyphView?.apply {
            text = guideLabel(step.keyId, glyphText, dp(24f))
            val size = when (glyphText.codePointCount(0, glyphText.length)) {
                1 -> 24f
                2, 3 -> 16f
                else -> 12f
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        }

        val (badgeStr, instStr) = when (step.direction) {
            AdaptiveFlickDirection.TAP -> getString(R.string.fit_calibration_badge_tap) to getString(R.string.fit_calibration_inst_tap, step.keyLabel)
            AdaptiveFlickDirection.LEFT -> getString(R.string.fit_calibration_badge_left) to getString(R.string.fit_calibration_inst_left, step.keyLabel)
            AdaptiveFlickDirection.TOP -> getString(R.string.fit_calibration_badge_top) to getString(R.string.fit_calibration_inst_top, step.keyLabel)
            AdaptiveFlickDirection.RIGHT -> getString(R.string.fit_calibration_badge_right) to getString(R.string.fit_calibration_inst_right, step.keyLabel)
            AdaptiveFlickDirection.BOTTOM -> getString(R.string.fit_calibration_badge_bottom) to getString(R.string.fit_calibration_inst_bottom, step.keyLabel)
        }
        actionBadge?.text = badgeStr
        instructionView?.text = instStr

        // Live sentence highlight banner (Precise mode)
        val sentence = step.promptSentence
        val banner = sentenceBanner ?: return
        banner.visibility = if (calibrationMode == CalibrationMode.PRECISE) View.VISIBLE else View.GONE
        if (sentence != null && step.sentenceCharIndex in sentence.indices) {
            val ssb = SpannableStringBuilder(sentence)
            if (step.sentenceCharIndex > 0) {
                ssb.setSpan(
                    ForegroundColorSpan(theme.specialTextColor),
                    0,
                    step.sentenceCharIndex,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            val start = step.sentenceCharIndex
            val end = start + 1
            ssb.setSpan(BackgroundColorSpan(theme.accentColor), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(ForegroundColorSpan(theme.selectedTextColor), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            (banner.getChildAt(0) as TextView).text = ssb
            if (banner.displayedChild != 0) banner.displayedChild = 0
        } else if (banner.displayedChild != 1) {
            banner.displayedChild = 1
        }

        // Update 5-way Flick Cross Card (12-key)
        val cross = flickCrossContainer
        if (cross != null && layoutKind == AdaptiveLayoutKind.TENKEY) {
            cross.removeAllViews()
            val entry = AdaptivePresets.TENKEY_KANA_MAP[step.keyId]
            cross.visibility = if (entry != null) View.VISIBLE else View.INVISIBLE
            val cells = listOf(
                null,
                AdaptiveFlickDirection.TOP to (entry?.top?.toString() ?: ""),
                null,
                AdaptiveFlickDirection.LEFT to (entry?.left?.toString() ?: ""),
                AdaptiveFlickDirection.TAP to (entry?.tap?.toString() ?: step.keyLabel),
                AdaptiveFlickDirection.RIGHT to (entry?.right?.toString() ?: ""),
                null,
                AdaptiveFlickDirection.BOTTOM to (entry?.bottom?.toString() ?: ""),
                null,
            )
            for (cell in cells) {
                val tv = TextView(ctx).apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    layoutParams = GridLayout.LayoutParams().apply {
                        width = dp(26f)
                        height = dp(24f)
                        setMargins(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f))
                    }
                    if (cell != null && cell.second.isNotEmpty()) {
                        val isTargetDir = cell.first == step.direction
                        text = cell.second
                        typeface = if (isTargetDir) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setTextColor(if (isTargetDir) theme.selectedTextColor else theme.specialTextColor)
                        background = GradientDrawable().apply {
                            setColor(if (isTargetDir) theme.accentColor else theme.fieldPalette.specialKeyArgb)
                            cornerRadius = 6f * density
                        }
                    }
                }
                cross.addView(tv)
            }
        }

        // Update Mini Overview Map
        val mini = miniMapContainer ?: return
        mini.removeAllViews()
        val recordedIds = calibrationView?.recordedKeyIds().orEmpty()
        val keys = calibrationView?.guideKeys.orEmpty()
        val split = keys.any { it.id == AdaptivePresets.KEY_ID_NUMBER }
        for (rowKeys in keys.groupBy { it.baseY }.toSortedMap().values) {
            val row = LinearLayout(ctx)
            for (key in rowKeys.sortedBy { it.baseX }) {
                val isCurrent = key.id == step.keyId
                val isDone = key.id in recordedIds && !isCurrent
                val weight = when {
                    key.id == AdaptivePresets.KEY_ID_SPACE && layoutKind == AdaptiveLayoutKind.QWERTY -> 4f
                    split && (key.id == AdaptivePresets.KEY_ID_NUMBER || key.id == AdaptivePresets.KEY_ID_SYM) -> 0.5f
                    else -> 1f
                }
                val chip = TextView(ctx).apply {
                    val label = when {
                        sumireGuide == null && key.id == AdaptivePresets.KEY_ID_SPACE -> spaceLabel
                        isCurrent -> step.keyLabel
                        else -> key.label
                    }
                    gravity = Gravity.CENTER
                    isSingleLine = true
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (layoutKind == AdaptiveLayoutKind.TENKEY) 11f else 9.5f)
                    typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(
                        when {
                            isCurrent -> theme.selectedTextColor
                            isDone -> theme.accentColor
                            else -> theme.specialTextColor
                        },
                    )
                    val glyph = guideLabel(key.id, label, dp(15f))
                    text = if (isDone) SpannableStringBuilder(glyph).append("✓") else glyph
                    background = GradientDrawable().apply {
                        setColor(
                            when {
                                isCurrent -> theme.accentColor
                                isDone -> ColorUtils.setAlphaComponent(theme.accentColor, 34)
                                else -> theme.fieldPalette.specialKeyArgb
                            },
                        )
                        cornerRadius = 5f * density
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(22f), weight).apply {
                        setMargins(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f))
                    }
                }
                row.addView(chip)
            }
            mini.addView(row)
        }
    }

    private fun handleCalibrationFinished(recordedSamples: List<CalibrationSample>) {
        val ctx = context ?: return
        val surface = AdaptivePreferences.currentOrientationSurface(ctx)
        val calibrationProfileId = prefs.calibrationProfileId(layoutKind, surface)
        val baseName = getString(
            if (layoutKind == AdaptiveLayoutKind.TENKEY) R.string.fit_calibration_profile_tenkey
            else R.string.fit_calibration_profile_qwerty,
        )
        if (!prefs.canSaveCalibration(layoutKind, calibrationProfileId)) {
            val message = getString(R.string.fit_calibration_capacity, AdaptivePreferences.MAX_CUSTOM_PROFILES)
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
            return
        }
        val existingCustom = prefs.allProfiles(layoutKind).firstOrNull { it.id == calibrationProfileId }
        val settings = prefs.settings(layoutKind)
        val profileName = existingCustom?.name ?: if (settings.separateBySurface) {
            val orientation = if (surface == AdaptiveSurfaceKey.LANDSCAPE) {
                R.string.keyboard_size_direct_input_orientation_landscape
            } else {
                R.string.keyboard_size_direct_input_orientation_portrait
            }
            "$baseName · ${getString(orientation)}"
        } else baseName
        val generated = NaturalTextCalibrator.buildProfileFromSamples(
            kind = layoutKind,
            samples = recordedSamples,
            profileId = calibrationProfileId,
            profileName = profileName,
            gripTag = AdaptiveGripTag.CUSTOM,
        )
        val pad = calibrationView ?: return
        val accepted = CalibrationValidation.accepts(
            previous = prefs.activeProfile(layoutKind, surface),
            candidate = generated,
            samples = recordedSamples,
            promptCount = pad.promptStepCount,
            settings = settings,
            width = pad.width,
            height = pad.height,
            touchSlopPx = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat().coerceAtLeast(10f),
        )
        if (!accepted) {
            restartCalibration()
            instructionView?.setText(R.string.fit_calibration_conflict)
            Toast.makeText(ctx, R.string.fit_calibration_conflict, Toast.LENGTH_LONG).show()
            return
        }
        prefs.saveProfile(generated)
        prefs.setActiveProfileId(layoutKind, surface, generated.id)
        Toast.makeText(ctx, getString(R.string.fit_calibration_saved_toast), Toast.LENGTH_SHORT).show()
        navigateSafely(
            R.id.action_fitCalibrationFragment_to_fitLayoutEditorFragment,
            bundleOf(BaseFitPreferenceFragment.ARG_LAYOUT_KIND to layoutKind.name),
        )
    }

    override fun onDestroyView() {
        ResponsiveSettingsLayout.detach(contentContainer)
        contentContainer = null
        calibrationView?.onStepChanged = null
        calibrationView?.onStepRejected = null
        calibrationView?.onCalibrationCompleted = null
        calibrationView = null
        sumireGuide = null
        modeButtons.clear()
        rootScroll = null
        progressBar = null
        counterView = null
        sentenceBanner = null
        actionBadge = null
        instructionView = null
        targetGlyphView = null
        miniMapContainer = null
        flickCrossContainer = null
        super.onDestroyView()
    }
}
