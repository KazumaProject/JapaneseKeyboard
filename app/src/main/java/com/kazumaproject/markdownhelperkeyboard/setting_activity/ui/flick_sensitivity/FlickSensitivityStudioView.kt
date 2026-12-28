package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickMotionEvaluation
import com.kazumaproject.core.domain.flick.FlickSensitivityPreset
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.roundToInt

data class FlickStudioState(
    val sensitivity: Int = RuntimeGestureSettings.DEFAULT_FLICK_SENSITIVITY,
    val shape: FlickThresholdShape = FlickThresholdShape.Radial,
    val profile: FlickGestureProfile = FlickGestureProfile.DEFAULT,
)

/**
 * Reusable visual flick sensitivity editor combining:
 * - Plan A: Live radar preview, surface selector, classic-default comparison, brand-free presets,
 *   and intuitive sensitivity slider (right = more sensitive / shorter distance).
 * - Plan C (collapsible): Direct 2D handle manipulation, shape picker, per-direction threshold
 *   scales, thumb tilt angle, horizontal sector width, return hysteresis, direction lock, and
 *   fast-flick assist.
 */
class FlickSensitivityStudioView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    compactForOnboarding: Boolean = false,
    private val availableSurfaces: List<FlickPreviewSurface> = FlickPreviewSurface.entries,
    initialSurface: FlickPreviewSurface = availableSurfaces.firstOrNull() ?: FlickPreviewSurface.TENKEY,
) : LinearLayout(context, attrs, defStyleAttr) {

    var onStateChanged: ((FlickStudioState) -> Unit)? = null
    var onSurfaceChanged: ((FlickPreviewSurface) -> Unit)? = null

    val currentSurface: FlickPreviewSurface
        get() = radarView.surface

    private var state = FlickStudioState()
    private var updatingUi = false
    private var linkDirections = false
    private var outputBuffer = StringBuilder(if (initialSurface.isQwertyTarget) "a" else "あ")
    private val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f

    val radarView: FlickSensitivityRadarView
    private val surfaceGroup: ChipGroup
    private val scopeHintText: TextView
    private val distReadout: TextView
    private val dirReadout: TextView
    private val outputText: TextView
    private val sliderValueText: TextView
    private val sliderNoteText: TextView
    private val mainSlider: Slider
    private val presetChips = mutableMapOf<FlickSensitivityPreset, Chip>()
    private val shapeChips = mutableMapOf<FlickThresholdShape, Chip>()
    private val surfaceChips = mutableMapOf<FlickPreviewSurface, Chip>()
    private val compareSwitch: MaterialSwitch

    private val advancedToggleButton: MaterialButton
    private val advancedContainer: LinearLayout
    private val telemetryText: TextView
    private val linkSwitch: MaterialSwitch
    private val upSlider: Slider
    private val downSlider: Slider
    private val leftSlider: Slider
    private val rightSlider: Slider
    private val upLabelText: TextView
    private val downLabelText: TextView
    private val leftLabelText: TextView
    private val rightLabelText: TextView
    private val upValText: TextView
    private val downValText: TextView
    private val leftValText: TextView
    private val rightValText: TextView
    private val tiltSlider: Slider
    private val tiltValText: TextView
    private val sectorSlider: Slider
    private val sectorValText: TextView
    private val hysteresisSlider: Slider
    private val hysteresisValText: TextView
    private val lockSlider: Slider
    private val lockValText: TextView
    private val fastAssistSwitch: MaterialSwitch

    init {
        orientation = VERTICAL
        val sectionGap = dp(if (compactForOnboarding) 10 else 12)

        val resolvedSurfaces = availableSurfaces.ifEmpty { listOf(FlickPreviewSurface.TENKEY) }
        val resolvedInitial = initialSurface.takeIf { it in resolvedSurfaces } ?: resolvedSurfaces.first()

        // Surface selector row
        surfaceGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            isSingleLine = false
            isVisible = resolvedSurfaces.size > 1
        }
        for (surface in resolvedSurfaces) {
            val labelRes = when (surface) {
                FlickPreviewSurface.TENKEY -> R.string.flick_studio_surface_tenkey
                FlickPreviewSurface.SUMIRE_CUSTOM -> R.string.flick_studio_surface_sumire
                FlickPreviewSurface.GOJUON -> R.string.flick_studio_surface_gojuon
                FlickPreviewSurface.QWERTY -> R.string.flick_studio_surface_qwerty
            }
            val chip = createChoiceChip(context.getString(labelRes)).apply {
                id = View.generateViewId()
                isChecked = surface == resolvedInitial
                setOnClickListener {
                    setSurface(surface, notify = true)
                }
            }
            surfaceChips[surface] = chip
            surfaceGroup.addView(chip)
        }
        addView(surfaceGroup, fullWidthParams())

        scopeHintText = TextView(context).apply {
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }
        addView(scopeHintText, fullWidthParams())

        // Live radar card
        val radarCard = createCard()
        val radarBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val radarHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        radarHeader.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_live_radar)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
                setTextColor(color(MaterialR.attr.colorOnSurface))
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        compareSwitch = MaterialSwitch(context).apply {
            setText(R.string.flick_studio_compare_classic)
            textSize = 12f
            isChecked = true
            setOnCheckedChangeListener { _, checked ->
                radarView.showClassicComparison = checked
            }
        }
        radarHeader.addView(compareSwitch)
        radarBox.addView(radarHeader, fullWidthParams())

        radarView = FlickSensitivityRadarView(context).apply {
            onGestureSample = { eval, _ -> updateLiveReadout(eval) }
            onGestureCommitted = { dir, eval ->
                outputBuffer.append(directionChar(dir))
                if (outputBuffer.length > MAX_OUTPUT_CHARS) {
                    outputBuffer.delete(0, outputBuffer.length - MAX_OUTPUT_CHARS)
                }
                outputText.text = outputBuffer.toString()
                updateLiveReadout(eval)
            }
            onProfileDragged = { updatedProfile ->
                if (!updatingUi) {
                    val nextShape = if (
                        thresholdShape == FlickThresholdShape.Radial &&
                        !updatedProfile.hasUniformDirectionScales
                    ) {
                        FlickThresholdShape.Elliptical
                    } else {
                        state.shape
                    }
                    emitState(state.copy(shape = nextShape, profile = updatedProfile))
                }
            }
        }
        val radarHeightDp = if (compactForOnboarding) 196 else 212
        radarBox.addView(radarView, fullWidthParams(heightPx = dp(radarHeightDp), topMarginPx = dp(6)))

        val readoutRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        distReadout = TextView(context).apply {
            text = context.getString(R.string.flick_studio_distance_readout, 0f, 0f)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
        }
        dirReadout = TextView(context).apply {
            setText(R.string.flick_studio_direction_prompt)
            gravity = Gravity.END
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(MaterialR.attr.colorOnSurface))
        }
        readoutRow.addView(distReadout, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        readoutRow.addView(dirReadout, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        radarBox.addView(readoutRow, fullWidthParams(topMarginPx = dp(6)))

        // Output strip
        val outputRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(6), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(color(MaterialR.attr.colorSurfaceContainer))
            }
        }
        outputRow.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_output_prefix)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
        )
        outputText = TextView(context).apply {
            text = outputBuffer.toString()
            setPadding(dp(8), 0, dp(8), 0)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
            setTextColor(color(MaterialR.attr.colorOnSurface))
        }
        outputRow.addView(outputText, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        outputRow.addView(
            MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                setText(R.string.flick_studio_clear)
                minHeight = dp(32)
                insetTop = 0
                insetBottom = 0
                setOnClickListener {
                    outputBuffer.clear()
                    outputText.text = ""
                }
            },
        )
        radarBox.addView(outputRow, fullWidthParams(topMarginPx = dp(8)))
        radarCard.addView(radarBox)
        addView(radarCard, fullWidthParams(topMarginPx = dp(8)))

        // Brand-free presets
        addView(
            TextView(context).apply {
                setText(R.string.flick_studio_presets_title)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelLarge)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
            fullWidthParams(topMarginPx = sectionGap),
        )
        val presetGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSingleLine = false
            chipSpacingVertical = dp(2)
            chipSpacingHorizontal = dp(6)
        }
        for (preset in FlickSensitivityPreset.entries) {
            val chip = createChoiceChip(context.getString(presetLabelRes(preset))).apply {
                id = View.generateViewId()
                setOnClickListener {
                    if (!updatingUi) {
                        emitState(
                            FlickStudioState(
                                sensitivity = preset.sensitivity,
                                shape = preset.shape,
                                profile = preset.profile.normalized(),
                            ),
                        )
                    }
                }
            }
            presetChips[preset] = chip
            presetGroup.addView(chip)
        }
        addView(presetGroup, fullWidthParams(topMarginPx = dp(4)))

        // Intuitive main slider (left = stable / longer, right = sensitive / shorter)
        val sliderCard = createCard()
        val sliderBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val sliderHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sliderHeader.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_slider_title)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
                setTextColor(color(MaterialR.attr.colorOnSurface))
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        sliderValueText = TextView(context).apply {
            setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelLarge)
            setTextColor(color(androidx.appcompat.R.attr.colorPrimary))
        }
        sliderHeader.addView(sliderValueText)
        sliderBox.addView(sliderHeader, fullWidthParams())

        mainSlider = Slider(context).apply {
            valueFrom = RuntimeGestureSettings.MIN_FLICK_SENSITIVITY.toFloat()
            valueTo = RuntimeGestureSettings.MAX_FLICK_SENSITIVITY.toFloat()
            stepSize = 1f
            isTickVisible = false
            value = FlickGestureMath.displaySensitivityFromStored(state.sensitivity).toFloat()
            addOnChangeListener { _, value, fromUser ->
                if (fromUser && !updatingUi) {
                    val stored = FlickGestureMath.storedSensitivityFromDisplay(value.roundToInt())
                    emitState(state.copy(sensitivity = stored))
                }
            }
        }
        sliderBox.addView(mainSlider, fullWidthParams(topMarginPx = dp(2)))

        val polarityRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        polarityRow.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_slider_left)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        polarityRow.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_slider_right)
                gravity = Gravity.END
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        sliderBox.addView(polarityRow, fullWidthParams())

        sliderNoteText = TextView(context).apply {
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
        }
        sliderBox.addView(sliderNoteText, fullWidthParams(topMarginPx = dp(6)))
        sliderCard.addView(sliderBox)
        addView(sliderCard, fullWidthParams(topMarginPx = sectionGap))

        // Plan C collapsible advanced section
        advancedToggleButton = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.flick_studio_advanced_toggle)
            isAllCaps = false
            setOnClickListener {
                setAdvancedExpanded(!advancedContainer.isVisible)
            }
        }
        addView(advancedToggleButton, fullWidthParams(topMarginPx = sectionGap))

        advancedContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val advancedCard = createCard()
        advancedCard.addView(advancedContainer)
        addView(advancedCard, fullWidthParams(topMarginPx = dp(6)))

        advancedContainer.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_advanced_hint)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
            fullWidthParams(),
        )

        telemetryText = TextView(context).apply {
            text = formatTelemetry(null)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(androidx.appcompat.R.attr.colorPrimary))
        }
        advancedContainer.addView(telemetryText, fullWidthParams(topMarginPx = dp(6)))

        // Shape picker
        advancedContainer.addView(createSubHeader(R.string.flick_studio_shape_section), fullWidthParams(topMarginPx = dp(10)))
        val shapeGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            isSingleLine = false
        }
        for ((shape, labelRes) in listOf(
            FlickThresholdShape.Radial to R.string.flick_studio_shape_radial_short,
            FlickThresholdShape.Elliptical to R.string.flick_studio_shape_elliptical_short,
            FlickThresholdShape.Rectangular to R.string.flick_studio_shape_rectangular_short,
            FlickThresholdShape.Diamond to R.string.flick_studio_shape_diamond_short,
        )) {
            val chip = createChoiceChip(context.getString(labelRes)).apply {
                id = View.generateViewId()
                setOnClickListener {
                    if (!updatingUi) {
                        emitState(state.copy(shape = shape))
                    }
                }
            }
            shapeChips[shape] = chip
            shapeGroup.addView(chip)
        }
        advancedContainer.addView(shapeGroup, fullWidthParams(topMarginPx = dp(4)))

        // Per-direction scales
        val dirHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dirHeader.addView(
            createSubHeader(R.string.flick_studio_per_direction_title),
            LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        linkSwitch = MaterialSwitch(context).apply {
            setText(R.string.flick_studio_link_directions)
            textSize = 12f
            setOnCheckedChangeListener { _, checked ->
                linkDirections = checked
                radarView.linkDirectionHandles = checked
                if (checked && !updatingUi) {
                    val avg = ((state.profile.upScalePercent + state.profile.downScalePercent +
                        state.profile.leftScalePercent + state.profile.rightScalePercent) / 4f).roundToInt()
                    emitState(
                        state.copy(
                            profile = state.profile.copy(
                                upScalePercent = avg,
                                downScalePercent = avg,
                                leftScalePercent = avg,
                                rightScalePercent = avg,
                            ),
                        ),
                    )
                }
            }
        }
        dirHeader.addView(linkSwitch)
        advancedContainer.addView(dirHeader, fullWidthParams(topMarginPx = dp(10)))

        val quickRow = ChipGroup(context).apply { isSingleLine = false }
        for ((labelRes, action) in listOf(
            R.string.flick_studio_quick_even to {
                emitState(
                    state.copy(
                        shape = FlickThresholdShape.Radial,
                        profile = state.profile.copy(
                            upScalePercent = 100,
                            downScalePercent = 100,
                            leftScalePercent = 100,
                            rightScalePercent = 100,
                            tiltAngleDegrees = 0,
                            horizontalSectorDegrees = 90,
                        ),
                    ),
                )
            },
            R.string.flick_studio_quick_short_down to {
                emitState(
                    state.copy(
                        shape = FlickThresholdShape.Elliptical,
                        profile = state.profile.copy(
                            upScalePercent = 100,
                            downScalePercent = 75,
                            leftScalePercent = 100,
                            rightScalePercent = 100,
                        ),
                    ),
                )
            },
            R.string.flick_studio_quick_right_thumb to {
                val p = FlickSensitivityPreset.RIGHT_THUMB
                emitState(FlickStudioState(state.sensitivity, p.shape, p.profile))
            },
            R.string.flick_studio_quick_left_thumb to {
                val p = FlickSensitivityPreset.LEFT_THUMB
                emitState(FlickStudioState(state.sensitivity, p.shape, p.profile))
            },
        )) {
            quickRow.addView(
                Chip(context).apply {
                    text = context.getString(labelRes)
                    isCheckable = false
                    setOnClickListener { if (!updatingUi) action() }
                },
            )
        }
        advancedContainer.addView(quickRow, fullWidthParams(topMarginPx = dp(4)))

        val upControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_dir_up,
            valueFrom = FlickGestureProfile.MIN_SCALE_PERCENT.toFloat(),
            valueTo = FlickGestureProfile.MAX_SCALE_PERCENT.toFloat(),
            stepSize = 1f,
        ) { value -> applyDirectionScale(DirectionAxis.UP, value.roundToInt()) }
        upSlider = upControl.first; upValText = upControl.second; upLabelText = upControl.third

        val downControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_dir_down,
            valueFrom = FlickGestureProfile.MIN_SCALE_PERCENT.toFloat(),
            valueTo = FlickGestureProfile.MAX_SCALE_PERCENT.toFloat(),
            stepSize = 1f,
        ) { value -> applyDirectionScale(DirectionAxis.DOWN, value.roundToInt()) }
        downSlider = downControl.first; downValText = downControl.second; downLabelText = downControl.third

        val leftControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_dir_left,
            valueFrom = FlickGestureProfile.MIN_SCALE_PERCENT.toFloat(),
            valueTo = FlickGestureProfile.MAX_SCALE_PERCENT.toFloat(),
            stepSize = 1f,
        ) { value -> applyDirectionScale(DirectionAxis.LEFT, value.roundToInt()) }
        leftSlider = leftControl.first; leftValText = leftControl.second; leftLabelText = leftControl.third

        val rightControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_dir_right,
            valueFrom = FlickGestureProfile.MIN_SCALE_PERCENT.toFloat(),
            valueTo = FlickGestureProfile.MAX_SCALE_PERCENT.toFloat(),
            stepSize = 1f,
        ) { value -> applyDirectionScale(DirectionAxis.RIGHT, value.roundToInt()) }
        rightSlider = rightControl.first; rightValText = rightControl.second; rightLabelText = rightControl.third

        // Tilt & sector
        val tiltControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_tilt_title,
            descriptionRes = R.string.flick_studio_tilt_desc,
            valueFrom = FlickGestureProfile.MIN_TILT_DEGREES.toFloat(),
            valueTo = FlickGestureProfile.MAX_TILT_DEGREES.toFloat(),
            stepSize = 1f,
        ) { value -> emitState(state.copy(profile = state.profile.copy(tiltAngleDegrees = value.roundToInt()))) }
        tiltSlider = tiltControl.first; tiltValText = tiltControl.second

        val sectorControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_sector_title,
            descriptionRes = R.string.flick_studio_sector_desc,
            valueFrom = FlickGestureProfile.MIN_HORIZONTAL_SECTOR_DEGREES.toFloat(),
            valueTo = FlickGestureProfile.MAX_HORIZONTAL_SECTOR_DEGREES.toFloat(),
            stepSize = 1f,
        ) { value -> emitState(state.copy(profile = state.profile.copy(horizontalSectorDegrees = value.roundToInt()))) }
        sectorSlider = sectorControl.first; sectorValText = sectorControl.second

        // Release stabilization
        val hystControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_hysteresis_title,
            descriptionRes = R.string.flick_studio_hysteresis_desc,
            valueFrom = FlickGestureProfile.MIN_HYSTERESIS_PERCENT.toFloat(),
            valueTo = FlickGestureProfile.MAX_HYSTERESIS_PERCENT.toFloat(),
            stepSize = 1f,
        ) { value -> emitState(state.copy(profile = state.profile.copy(returnHysteresisPercent = value.roundToInt()))) }
        hysteresisSlider = hystControl.first; hysteresisValText = hystControl.second

        val lockControl = addLabeledSlider(
            container = advancedContainer,
            labelRes = R.string.flick_studio_lock_title,
            descriptionRes = R.string.flick_studio_lock_desc,
            valueFrom = FlickGestureProfile.MIN_DIRECTION_LOCK_DEGREES.toFloat(),
            valueTo = FlickGestureProfile.MAX_DIRECTION_LOCK_DEGREES.toFloat(),
            stepSize = 1f,
        ) { value -> emitState(state.copy(profile = state.profile.copy(directionLockDegrees = value.roundToInt()))) }
        lockSlider = lockControl.first; lockValText = lockControl.second

        val fastBox = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val fastLabels = LinearLayout(context).apply { orientation = VERTICAL }
        fastLabels.addView(createSubHeader(R.string.flick_studio_fast_assist_title))
        fastLabels.addView(
            TextView(context).apply {
                setText(R.string.flick_studio_fast_assist_desc)
                setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
            },
        )
        fastBox.addView(fastLabels, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fastAssistSwitch = MaterialSwitch(context).apply {
            setOnCheckedChangeListener { _, checked ->
                if (!updatingUi) {
                    emitState(state.copy(profile = state.profile.copy(fastFlickAssistEnabled = checked)))
                }
            }
        }
        fastBox.addView(fastAssistSwitch)
        advancedContainer.addView(fastBox, fullWidthParams(topMarginPx = dp(8)))

        advancedContainer.addView(
            MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.flick_studio_reset_button)
                setOnClickListener {
                    if (!updatingUi) {
                        emitState(FlickStudioState())
                    }
                }
            },
            fullWidthParams(topMarginPx = dp(10)),
        )

        radarView.surface = resolvedInitial
        applySurfaceLabels(resolvedInitial, resetOutput = true)
        bindState(state.sensitivity, state.shape, state.profile)
    }

    fun setSurface(surface: FlickPreviewSurface, notify: Boolean = false) {
        val previous = radarView.surface
        radarView.surface = surface
        surfaceChips.forEach { (item, chip) ->
            if (chip.isChecked != (item == surface)) {
                chip.isChecked = item == surface
            }
        }
        applySurfaceLabels(surface, resetOutput = previous.isQwertyTarget != surface.isQwertyTarget)
        refreshReadouts()
        if (notify && previous != surface) {
            onSurfaceChanged?.invoke(surface)
        }
    }

    private fun applySurfaceLabels(surface: FlickPreviewSurface, resetOutput: Boolean) {
        val isQwerty = surface.isQwertyTarget
        scopeHintText.setText(
            if (isQwerty) R.string.flick_studio_scope_qwerty else R.string.flick_studio_scope_shared,
        )
        upLabelText.setText(if (isQwerty) R.string.flick_studio_qwerty_dir_up else R.string.flick_studio_dir_up)
        downLabelText.setText(if (isQwerty) R.string.flick_studio_qwerty_dir_down else R.string.flick_studio_dir_down)
        leftLabelText.setText(if (isQwerty) R.string.flick_studio_qwerty_dir_left else R.string.flick_studio_dir_left)
        rightLabelText.setText(if (isQwerty) R.string.flick_studio_qwerty_dir_right else R.string.flick_studio_dir_right)
        if (resetOutput) {
            outputBuffer.setLength(0)
            outputBuffer.append(if (isQwerty) "a" else "あ")
            outputText.text = outputBuffer.toString()
        }
    }

    fun setAdvancedExpanded(expanded: Boolean) {
        advancedContainer.isVisible = expanded
        radarView.directEditEnabled = expanded
        advancedToggleButton.text = if (expanded) {
            "${context.getString(R.string.flick_studio_advanced_toggle)} ▲"
        } else {
            "${context.getString(R.string.flick_studio_advanced_toggle)} ▼"
        }
    }

    fun bindState(
        sensitivity: Int,
        shape: FlickThresholdShape,
        profile: FlickGestureProfile,
    ) {
        val normalized = FlickStudioState(
            sensitivity = sensitivity.coerceIn(
                RuntimeGestureSettings.MIN_FLICK_SENSITIVITY,
                RuntimeGestureSettings.MAX_FLICK_SENSITIVITY,
            ),
            shape = shape,
            profile = profile.normalized(),
        )
        state = normalized
        updatingUi = true
        try {
            radarView.sensitivity = normalized.sensitivity
            radarView.thresholdShape = normalized.shape
            radarView.gestureProfile = normalized.profile

            mainSlider.value = FlickGestureMath.displaySensitivityFromStored(normalized.sensitivity).toFloat()
            val matchedPreset = FlickSensitivityPreset.matching(
                normalized.sensitivity,
                normalized.shape,
                normalized.profile,
            )
            presetChips.forEach { (preset, chip) ->
                chip.isChecked = preset == matchedPreset
            }
            shapeChips.forEach { (itemShape, chip) ->
                chip.isChecked = itemShape == normalized.shape
            }

            upSlider.value = normalized.profile.upScalePercent.toFloat()
            downSlider.value = normalized.profile.downScalePercent.toFloat()
            leftSlider.value = normalized.profile.leftScalePercent.toFloat()
            rightSlider.value = normalized.profile.rightScalePercent.toFloat()
            upValText.text = "${normalized.profile.upScalePercent}%"
            downValText.text = "${normalized.profile.downScalePercent}%"
            leftValText.text = "${normalized.profile.leftScalePercent}%"
            rightValText.text = "${normalized.profile.rightScalePercent}%"

            tiltSlider.value = normalized.profile.tiltAngleDegrees.toFloat()
            tiltValText.text = formatSignedDegrees(normalized.profile.tiltAngleDegrees)
            sectorSlider.value = normalized.profile.horizontalSectorDegrees.toFloat()
            sectorValText.text = if (normalized.profile.horizontalSectorDegrees == 90) {
                context.getString(R.string.flick_studio_sector_even)
            } else {
                "${normalized.profile.horizontalSectorDegrees}°"
            }
            hysteresisSlider.value = normalized.profile.returnHysteresisPercent.toFloat()
            hysteresisValText.text = "${normalized.profile.returnHysteresisPercent}%"
            lockSlider.value = normalized.profile.directionLockDegrees.toFloat()
            lockValText.text = "${normalized.profile.directionLockDegrees}°"
            fastAssistSwitch.isChecked = normalized.profile.fastFlickAssistEnabled
            refreshReadouts()
        } finally {
            updatingUi = false
        }
    }

    fun clearCallbacks() {
        onStateChanged = null
        onSurfaceChanged = null
        radarView.clearCallbacks()
    }

    private fun emitState(next: FlickStudioState) {
        bindState(next.sensitivity, next.shape, next.profile)
        onStateChanged?.invoke(state)
    }

    private enum class DirectionAxis { UP, DOWN, LEFT, RIGHT }

    private fun applyDirectionScale(axis: DirectionAxis, pct: Int) {
        val nextProfile = if (linkDirections) {
            state.profile.copy(
                upScalePercent = pct,
                downScalePercent = pct,
                leftScalePercent = pct,
                rightScalePercent = pct,
            )
        } else {
            when (axis) {
                DirectionAxis.UP -> state.profile.copy(upScalePercent = pct)
                DirectionAxis.DOWN -> state.profile.copy(downScalePercent = pct)
                DirectionAxis.LEFT -> state.profile.copy(leftScalePercent = pct)
                DirectionAxis.RIGHT -> state.profile.copy(rightScalePercent = pct)
            }
        }
        val nextShape = if (
            state.shape == FlickThresholdShape.Radial &&
            !nextProfile.hasUniformDirectionScales
        ) {
            FlickThresholdShape.Elliptical
        } else {
            state.shape
        }
        emitState(state.copy(shape = nextShape, profile = nextProfile))
    }

    private fun refreshReadouts() {
        val dpVal = radarView.currentBaseThresholdDp()
        val mmVal = dpVal * DP_TO_MM
        sliderValueText.text = context.getString(R.string.flick_studio_slider_value, dpVal, mmVal)
        sliderNoteText.text = context.getString(R.string.flick_studio_slider_note, state.sensitivity)
    }

    private fun updateLiveReadout(eval: FlickMotionEvaluation) {
        val distDp = eval.distancePx / density
        distReadout.text = context.getString(R.string.flick_studio_distance_readout, distDp, distDp * DP_TO_MM)
        val isQwerty = radarView.surface.isQwertyTarget
        dirReadout.text = context.getString(
            when (eval.direction) {
                FlickDirection.Tap -> if (isQwerty) R.string.flick_studio_qwerty_direction_tap else R.string.flick_studio_direction_tap
                FlickDirection.Left -> if (isQwerty) R.string.flick_studio_qwerty_direction_left else R.string.flick_studio_direction_left
                FlickDirection.Top -> if (isQwerty) R.string.flick_studio_qwerty_direction_up else R.string.flick_studio_direction_up
                FlickDirection.Right -> if (isQwerty) R.string.flick_studio_qwerty_direction_right else R.string.flick_studio_direction_right
                FlickDirection.Bottom -> if (isQwerty) R.string.flick_studio_qwerty_direction_down else R.string.flick_studio_direction_down
            },
        )
        telemetryText.text = formatTelemetry(eval)
    }

    private fun formatTelemetry(eval: FlickMotionEvaluation?): String {
        val peakDp = (eval?.peakDistancePx ?: 0f) / density
        val angle = eval?.angleDegrees?.roundToInt() ?: 0
        val speed = eval?.peakSpeedDpPerSec?.roundToInt() ?: 0
        return listOf(
            context.getString(R.string.flick_studio_telemetry_peak, peakDp),
            context.getString(R.string.flick_studio_telemetry_angle, angle),
            context.getString(R.string.flick_studio_telemetry_speed, speed),
        ).joinToString("  •  ")
    }

    private fun addLabeledSlider(
        container: LinearLayout,
        labelRes: Int,
        descriptionRes: Int? = null,
        valueFrom: Float,
        valueTo: Float,
        stepSize: Float,
        onChanged: (Float) -> Unit,
    ): Triple<Slider, TextView, TextView> {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = TextView(context).apply {
            setText(labelRes)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyMedium)
            setTextColor(color(MaterialR.attr.colorOnSurface))
        }
        val valueText = TextView(context).apply {
            setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelLarge)
            setTextColor(color(androidx.appcompat.R.attr.colorPrimary))
        }
        header.addView(titleText, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(valueText)
        container.addView(header, fullWidthParams(topMarginPx = dp(8)))
        if (descriptionRes != null) {
            container.addView(
                TextView(context).apply {
                    setText(descriptionRes)
                    setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
                    setTextColor(color(MaterialR.attr.colorOnSurfaceVariant))
                },
                fullWidthParams(),
            )
        }
        val slider = Slider(context).apply {
            this.valueFrom = valueFrom
            this.valueTo = valueTo
            this.stepSize = stepSize
            this.isTickVisible = false
            this.value = valueFrom
            addOnChangeListener { _, value, fromUser ->
                if (fromUser && !updatingUi) onChanged(value)
            }
        }
        container.addView(slider, fullWidthParams())
        return Triple(slider, valueText, titleText)
    }

    private fun createCard(): MaterialCardView = MaterialCardView(context).apply {
        radius = dp(16).toFloat()
        cardElevation = 0f
        strokeWidth = dp(1).coerceAtLeast(1)
        strokeColor = color(MaterialR.attr.colorOutlineVariant)
        setCardBackgroundColor(color(MaterialR.attr.colorSurfaceContainerLow))
    }

    private fun createSubHeader(labelRes: Int): TextView = TextView(context).apply {
        setText(labelRes)
        setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelLarge)
        setTextColor(color(MaterialR.attr.colorOnSurface))
    }

    private fun createChoiceChip(label: String): Chip = Chip(context).apply {
        text = label
        isCheckable = true
        isCheckedIconVisible = false
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(),
        )
        chipBackgroundColor = android.content.res.ColorStateList(
            states,
            intArrayOf(
                color(androidx.appcompat.R.attr.colorPrimary),
                color(MaterialR.attr.colorSurface),
            ),
        )
        setTextColor(
            android.content.res.ColorStateList(
                states,
                intArrayOf(
                    color(MaterialR.attr.colorOnPrimary),
                    color(MaterialR.attr.colorOnSurface),
                ),
            ),
        )
        chipStrokeColor = android.content.res.ColorStateList(
            states,
            intArrayOf(
                color(androidx.appcompat.R.attr.colorPrimary),
                color(MaterialR.attr.colorOutlineVariant),
            ),
        )
        chipStrokeWidth = dp(1).toFloat()
    }

    private fun fullWidthParams(
        heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        topMarginPx: Int = 0,
    ): LayoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx).apply {
        topMargin = topMarginPx
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun color(attrRes: Int): Int = MaterialColors.getColor(this, attrRes, 0xFF444444.toInt())

    private fun directionChar(direction: FlickDirection): String = if (radarView.surface.isQwertyTarget) {
        when (direction) {
            FlickDirection.Tap -> "a"
            FlickDirection.Left -> "⌫"
            FlickDirection.Top -> "1"
            FlickDirection.Right -> "→"
            FlickDirection.Bottom -> "A"
        }
    } else {
        when (direction) {
            FlickDirection.Tap -> "あ"
            FlickDirection.Left -> "い"
            FlickDirection.Top -> "う"
            FlickDirection.Right -> "え"
            FlickDirection.Bottom -> "お"
        }
    }

    private fun formatSignedDegrees(value: Int): String = if (value > 0) "+$value°" else "$value°"

    companion object {
        const val DP_TO_MM = 25.4f / 160f
        private const val MAX_OUTPUT_CHARS = 18

        fun presetLabelRes(preset: FlickSensitivityPreset): Int = when (preset) {
            FlickSensitivityPreset.BALANCED_LIGHT -> R.string.flick_studio_preset_balanced_light
            FlickSensitivityPreset.SMOOTH_STANDARD -> R.string.flick_studio_preset_smooth_standard
            FlickSensitivityPreset.CLASSIC_DEFAULT -> R.string.flick_studio_preset_classic_default
            FlickSensitivityPreset.ULTRA_LIGHT_FAST -> R.string.flick_studio_preset_ultra_light_fast
            FlickSensitivityPreset.STABLE_ANTI_MISCLICK -> R.string.flick_studio_preset_stable_anti_misclick
            FlickSensitivityPreset.RIGHT_THUMB -> R.string.flick_studio_preset_right_thumb
            FlickSensitivityPreset.LEFT_THUMB -> R.string.flick_studio_preset_left_thumb
        }
    }
}
