package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.kazumaproject.core.domain.flick.FlickDirection
import com.kazumaproject.core.domain.flick.FlickSensitivityPreset
import com.kazumaproject.core.domain.flick.FlickSurfaceSettings
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference

/**
 * Inline Plan A live radar preview placed directly inside both new (`pref_input_flick.xml`) and
 * legacy (`pref_common_legacy.xml`) settings screens, with a button to open the full Plan A + C
 * [FlickSensitivityStudioFragment].
 */
class FlickSensitivityPreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : Preference(context, attrs, defStyleAttr) {

    var onOpenStudio: (() -> Unit)? = null
    var targetSurface: FlickPreviewSurface = FlickPreviewSurface.TENKEY

    private fun resolvedSurface(): FlickPreviewSurface =
        if (key == FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE) {
            FlickPreviewSurface.QWERTY
        } else {
            targetSurface
        }

    private var radar: FlickSensitivityRadarView? = null
    private var badgeView: TextView? = null
    private var readoutView: TextView? = null
    private var feedbackView: TextView? = null
    private var openButton: MaterialButton? = null
    private var presetGroup: ChipGroup? = null
    private val presetChips = mutableMapOf<FlickSensitivityPreset, Chip>()

    init {
        layoutResource = R.layout.flick_sensitivity_preview_preference
        isPersistent = false
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f

        val boundRadar = holder.findViewById(R.id.flick_preview_radar) as? FlickSensitivityRadarView
        val boundBadge = holder.findViewById(R.id.flick_preview_badge) as? TextView
        val boundReadout = holder.findViewById(R.id.flick_preview_readout) as? TextView
        val boundFeedback = holder.findViewById(R.id.flick_preview_feedback) as? TextView
        val boundGroup = holder.findViewById(R.id.flick_preview_presets) as? ChipGroup
        val boundButton = holder.findViewById(R.id.flick_preview_open_studio) as? MaterialButton

        radar?.clearCallbacks()
        openButton?.setOnClickListener(null)
        presetChips.values.forEach { it.setOnClickListener(null) }
        presetChips.clear()

        radar = boundRadar
        badgeView = boundBadge
        readoutView = boundReadout
        feedbackView = boundFeedback
        presetGroup = boundGroup
        openButton = boundButton

        boundRadar?.apply {
            surface = resolvedSurface()
            directEditEnabled = false
            showClassicComparison = true
            val isQwerty = surface.isQwertyTarget
            onGestureSample = { eval, _ ->
                val distDp = eval.distancePx / density
                val dirLabel = context.getString(
                    when (eval.direction) {
                        FlickDirection.Tap -> if (isQwerty) R.string.flick_studio_qwerty_direction_tap else R.string.flick_studio_direction_tap
                        FlickDirection.Left -> if (isQwerty) R.string.flick_studio_qwerty_direction_left else R.string.flick_studio_direction_left
                        FlickDirection.Top -> if (isQwerty) R.string.flick_studio_qwerty_direction_up else R.string.flick_studio_direction_up
                        FlickDirection.Right -> if (isQwerty) R.string.flick_studio_qwerty_direction_right else R.string.flick_studio_direction_right
                        FlickDirection.Bottom -> if (isQwerty) R.string.flick_studio_qwerty_direction_down else R.string.flick_studio_direction_down
                    },
                )
                boundFeedback?.text = "${context.getString(R.string.flick_studio_distance_readout, distDp, distDp * FlickSensitivityStudioView.DP_TO_MM)}  •  $dirLabel"
            }
        }

        presetChips.clear()
        boundGroup?.removeAllViews()
        for (preset in QUICK_PRESETS) {
            val chip = Chip(context).apply {
                id = View.generateViewId()
                text = context.getString(FlickSensitivityStudioView.presetLabelRes(preset))
                isCheckable = true
                isCheckedIconVisible = false
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                val primary = com.google.android.material.color.MaterialColors.getColor(
                    this,
                    androidx.appcompat.R.attr.colorPrimary,
                    0xFF3F51B5.toInt(),
                )
                val onPrimary = com.google.android.material.color.MaterialColors.getColor(
                    this,
                    com.google.android.material.R.attr.colorOnPrimary,
                    0xFFFFFFFF.toInt(),
                )
                val surface = com.google.android.material.color.MaterialColors.getColor(
                    this,
                    com.google.android.material.R.attr.colorSurface,
                    0xFFFFFFFF.toInt(),
                )
                val onSurface = com.google.android.material.color.MaterialColors.getColor(
                    this,
                    com.google.android.material.R.attr.colorOnSurface,
                    0xFF1A1A1A.toInt(),
                )
                val outline = com.google.android.material.color.MaterialColors.getColor(
                    this,
                    com.google.android.material.R.attr.colorOutlineVariant,
                    0xFFBDBDBD.toInt(),
                )
                chipBackgroundColor = android.content.res.ColorStateList(states, intArrayOf(primary, surface))
                setTextColor(android.content.res.ColorStateList(states, intArrayOf(onPrimary, onSurface)))
                chipStrokeColor = android.content.res.ColorStateList(states, intArrayOf(primary, outline))
                chipStrokeWidth = density
                setOnClickListener {
                    if (resolvedSurface().isQwertyTarget) {
                        AppPreference.qwertyFlickSettings = FlickSurfaceSettings(
                            sensitivity = preset.sensitivity,
                            thresholdShape = preset.shape,
                            profile = preset.profile,
                        )
                    } else {
                        AppPreference.flick_sensitivity_preference = preset.sensitivity
                        AppPreference.flick_threshold_shape_preference = preset.shape.preferenceValue
                        AppPreference.flickGestureProfile = preset.profile
                    }
                    refreshFromPreferences()
                }
            }
            presetChips[preset] = chip
            boundGroup?.addView(chip)
        }

        boundButton?.setOnClickListener {
            onOpenStudio?.invoke()
        }

        refreshFromPreferences()
    }

    fun refreshFromPreferences() {
        val surface = resolvedSurface()
        val sensitivity: Int
        val shape: FlickThresholdShape
        val profile: com.kazumaproject.core.domain.flick.FlickGestureProfile
        if (surface.isQwertyTarget) {
            val qwerty = AppPreference.qwertyFlickSettings
            sensitivity = qwerty.sensitivity
            shape = qwerty.thresholdShape
            profile = qwerty.profile
        } else {
            sensitivity = AppPreference.flick_sensitivity_preference ?: 100
            shape = FlickThresholdShape.fromPreferenceValue(
                AppPreference.flick_threshold_shape_preference,
            )
            profile = AppPreference.flickGestureProfile
        }
        val matched = FlickSensitivityPreset.matching(sensitivity, shape, profile)

        badgeView?.text = context.getString(
            matched?.let(FlickSensitivityStudioView::presetLabelRes)
                ?: R.string.flick_studio_preset_custom,
        )
        radar?.let { view ->
            view.surface = surface
            view.sensitivity = sensitivity
            view.thresholdShape = shape
            view.gestureProfile = profile
            val dpVal = view.currentBaseThresholdDp()
            readoutView?.text = context.getString(
                R.string.flick_studio_slider_value,
                dpVal,
                dpVal * FlickSensitivityStudioView.DP_TO_MM,
            )
        }
        presetChips.forEach { (preset, chip) ->
            chip.isChecked = preset == matched
        }
    }

    fun clearPreview() {
        radar?.clearCallbacks()
        openButton?.setOnClickListener(null)
        presetChips.values.forEach { it.setOnClickListener(null) }
        presetChips.clear()
        radar = null
        badgeView = null
        readoutView = null
        feedbackView = null
        presetGroup = null
        openButton = null
    }

    override fun onDetached() {
        onOpenStudio = null
        clearPreview()
        super.onDetached()
    }

    companion object {
        val QUICK_PRESETS = listOf(
            FlickSensitivityPreset.BALANCED_LIGHT,
            FlickSensitivityPreset.CLASSIC_DEFAULT,
            FlickSensitivityPreset.ULTRA_LIGHT_FAST,
            FlickSensitivityPreset.STABLE_ANTI_MISCLICK,
        )
    }
}
