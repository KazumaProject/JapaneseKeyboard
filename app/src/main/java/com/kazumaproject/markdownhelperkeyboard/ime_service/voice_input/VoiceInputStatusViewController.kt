package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.markdownhelperkeyboard.R

/**
 * Renders both the default compact Candidate Bar indicator ([VoiceInputUiStyle.BAR])
 * and the optional full-keyboard Overlay Panel ([VoiceInputUiStyle.OVERLAY]) for system voice input.
 *
 * Views are lazily inflated on first active voice session to keep IME cold startup cost at zero.
 */
class VoiceInputStatusViewController(
    private val context: Context,
    private val onStopClick: () -> Unit,
    private val onCancelClick: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    private class BarViews(
        val root: LinearLayout,
        val micBadge: FrameLayout,
        val micIcon: ImageView,
        val titleText: TextView,
        val continuousBadge: TextView,
        val meter: VoiceVolumeMeterView,
        val stopButton: TextView,
        val cancelButton: ImageView,
    )

    private class OverlayViews(
        val root: LinearLayout,
        val titleText: TextView,
        val subText: TextView,
        val rippleView: View,
        val micButton: FrameLayout,
        val micIcon: ImageView,
        val meter: VoiceVolumeMeterView,
        val stopButton: TextView,
        val cancelButton: TextView,
    )

    private var barViews: BarViews? = null
    private var overlayViews: OverlayViews? = null
    private var currentBarHost: ViewGroup? = null
    private var currentOverlayHost: ViewGroup? = null
    private var lastState: SystemVoiceUiState = SystemVoiceUiState()

    fun attachHosts(barHost: ViewGroup?, overlayHost: ViewGroup?) {
        if (currentBarHost !== barHost) {
            barViews?.root?.let { (it.parent as? ViewGroup)?.removeView(it) }
            currentBarHost = barHost
            if (barHost != null && barViews != null) {
                barHost.addView(
                    barViews!!.root,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        }
        if (currentOverlayHost !== overlayHost) {
            overlayViews?.root?.let { (it.parent as? ViewGroup)?.removeView(it) }
            currentOverlayHost = overlayHost
            if (overlayHost != null && overlayViews != null) {
                overlayHost.addView(
                    overlayViews!!.root,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        }
        render(lastState)
    }

    fun render(state: SystemVoiceUiState) {
        lastState = state
        val barHost = currentBarHost
        val overlayHost = currentOverlayHost

        if (!state.isActive) {
            barViews?.root?.isVisible = false
            barHost?.isVisible = false
            overlayViews?.root?.isVisible = false
            return
        }

        val showOverlay = state.uiStyle == VoiceInputUiStyle.OVERLAY && overlayHost != null
        val showBar = !showOverlay && barHost != null

        if (showBar) {
            val views = ensureBarViews(barHost!!)
            bindBar(views, state)
            views.root.isVisible = true
            barHost.isVisible = true
            overlayViews?.root?.isVisible = false
        } else if (showOverlay) {
            val views = ensureOverlayViews(overlayHost!!)
            bindOverlay(views, state)
            views.root.isVisible = true
            ViewCompat.requestApplyInsets(views.root)
            barViews?.root?.isVisible = false
            barHost?.isVisible = false
        }
    }

    fun destroy() {
        barViews?.root?.let { (it.parent as? ViewGroup)?.removeView(it) }
        overlayViews?.root?.let { (it.parent as? ViewGroup)?.removeView(it) }
        currentBarHost?.isVisible = false
        barViews = null
        overlayViews = null
        currentBarHost = null
        currentOverlayHost = null
        lastState = SystemVoiceUiState()
    }

    private fun ensureBarViews(host: ViewGroup): BarViews {
        barViews?.let { existing ->
            if (existing.root.parent !== host) {
                (existing.root.parent as? ViewGroup)?.removeView(existing.root)
                host.addView(
                    existing.root,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            return existing
        }

        val bgColor = ContextCompat.getColor(context, CoreR.color.keyboard_key_bg)
        val textColor = ContextCompat.getColor(context, CoreR.color.main_text_color)
        val enterBg = ContextCompat.getColor(context, CoreR.color.enter_key_bg)
        val enterText = ContextCompat.getColor(context, CoreR.color.keyboard_enter_key_color)
        val iconColor = ContextCompat.getColor(context, CoreR.color.keyboard_icon_color)
        val accentColor = ContextCompat.getColor(context, CoreR.color.sky)
        val accentLight = ContextCompat.getColor(context, CoreR.color.sky_light)
        val accentDark = ContextCompat.getColor(context, CoreR.color.sky_dark)
        val redColor = ContextCompat.getColor(context, CoreR.color.red)
        val mutedColor = ContextCompat.getColor(context, CoreR.color.sub_text_color)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            minimumHeight = dp(42)
            setBackgroundColor(bgColor)
            isClickable = true
        }

        val micIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
            setColorFilter(Color.WHITE)
        }
        val micBadge = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(redColor)
            }
            addView(
                micIcon,
                FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER),
            )
        }
        root.addView(micBadge, LinearLayout.LayoutParams(dp(28), dp(28)))

        val labelColumn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }
        val titleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(textColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val continuousBadge = TextView(context).apply {
            setText(R.string.voice_input_continuous_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(accentDark)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
                setColor(accentLight)
            }
        }
        labelColumn.addView(
            titleText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        labelColumn.addView(
            continuousBadge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) },
        )
        root.addView(
            labelColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val meter = VoiceVolumeMeterView(context).apply {
            barCount = 7
            setColors(active = redColor, paused = accentColor, idle = mutedColor)
            contentDescription = context.getString(R.string.voice_input_volume_meter_content_description)
        }
        root.addView(
            meter,
            LinearLayout.LayoutParams(dp(54), dp(22)).apply { marginEnd = dp(8) },
        )

        val stopButton = TextView(context).apply {
            setText(R.string.voice_input_stop_short)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(enterText)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(enterBg)
            }
            setOnClickListener { onStopClick() }
        }
        root.addView(
            stopButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) },
        )

        val cancelButton = ImageView(context).apply {
            setImageResource(CoreR.drawable.ic_close)
            setColorFilter(iconColor)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            contentDescription = context.getString(R.string.voice_input_cancel_content_description)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(ContextCompat.getColor(context, CoreR.color.qwety_key_bg_color_2))
            }
            setOnClickListener { onCancelClick() }
        }
        root.addView(cancelButton, LinearLayout.LayoutParams(dp(30), dp(30)))

        host.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        return BarViews(
            root = root,
            micBadge = micBadge,
            micIcon = micIcon,
            titleText = titleText,
            continuousBadge = continuousBadge,
            meter = meter,
            stopButton = stopButton,
            cancelButton = cancelButton,
        ).also { barViews = it }
    }

    private fun ensureOverlayViews(host: ViewGroup): OverlayViews {
        overlayViews?.let { existing ->
            if (existing.root.parent !== host) {
                (existing.root.parent as? ViewGroup)?.removeView(existing.root)
                host.addView(
                    existing.root,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            return existing
        }

        val bgColor = ContextCompat.getColor(context, CoreR.color.keyboard_bg)
        val textColor = ContextCompat.getColor(context, CoreR.color.main_text_color)
        val mutedColor = ContextCompat.getColor(context, CoreR.color.sub_text_color)
        val enterBg = ContextCompat.getColor(context, CoreR.color.enter_key_bg)
        val enterText = ContextCompat.getColor(context, CoreR.color.keyboard_enter_key_color)
        val cancelBg = ContextCompat.getColor(context, CoreR.color.qwety_key_bg_color_2)
        val accentColor = ContextCompat.getColor(context, CoreR.color.sky)
        val redColor = ContextCompat.getColor(context, CoreR.color.red)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bgColor)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            isClickable = true
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                view.updatePadding(
                    bottom = dp(12) + insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
                )
                insets
            }
        }

        val titleText = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(textColor)
        }
        root.addView(
            titleText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val micHolder = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val rippleView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((redColor and 0x00FFFFFF) or 0x33000000)
            }
        }
        val micIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
            setColorFilter(Color.WHITE)
        }
        val micButton = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(redColor)
            }
            addView(micIcon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            setOnClickListener { onStopClick() }
        }
        micHolder.addView(rippleView, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        micHolder.addView(micButton, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER))
        root.addView(
            micHolder,
            LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            },
        )

        val meter = VoiceVolumeMeterView(context).apply {
            barCount = 11
            setColors(active = redColor, paused = accentColor, idle = mutedColor)
            contentDescription = context.getString(R.string.voice_input_volume_meter_content_description)
        }
        root.addView(
            meter,
            LinearLayout.LayoutParams(dp(140), dp(28)),
        )

        val subText = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(mutedColor)
        }
        root.addView(
            subText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(12)
            },
        )

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val cancelButton = TextView(context).apply {
            setText(android.R.string.cancel)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(textColor)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(cancelBg)
            }
            setOnClickListener { onCancelClick() }
        }
        val stopButton = TextView(context).apply {
            setText(R.string.voice_input_stop_done)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(enterText)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(enterBg)
            }
            setOnClickListener { onStopClick() }
        }
        actionsRow.addView(
            cancelButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        actionsRow.addView(
            stopButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(
            actionsRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        host.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        return OverlayViews(
            root = root,
            titleText = titleText,
            subText = subText,
            rippleView = rippleView,
            micButton = micButton,
            micIcon = micIcon,
            meter = meter,
            stopButton = stopButton,
            cancelButton = cancelButton,
        ).also { overlayViews = it }
    }

    private fun bindBar(views: BarViews, state: SystemVoiceUiState) {
        val redColor = ContextCompat.getColor(context, CoreR.color.red)
        val accentColor = ContextCompat.getColor(context, CoreR.color.sky)
        val mutedColor = ContextCompat.getColor(context, CoreR.color.sub_text_color)
        val micCircleColor = when (state.phase) {
            SystemVoiceInputPhase.LISTENING -> redColor
            SystemVoiceInputPhase.SEGMENT_PAUSED -> accentColor
            else -> mutedColor
        }
        (views.micBadge.background as? GradientDrawable)?.setColor(micCircleColor)
        views.titleText.setText(titleResFor(state.phase))
        views.continuousBadge.isVisible = state.continuous
        views.stopButton.isEnabled = state.phase != SystemVoiceInputPhase.STOPPING
        views.meter.update(state.phase, state.rmsNormalized)
    }

    private fun bindOverlay(views: OverlayViews, state: SystemVoiceUiState) {
        val redColor = ContextCompat.getColor(context, CoreR.color.red)
        val accentColor = ContextCompat.getColor(context, CoreR.color.sky)
        val mutedColor = ContextCompat.getColor(context, CoreR.color.sub_text_color)
        val micCircleColor = when (state.phase) {
            SystemVoiceInputPhase.LISTENING -> redColor
            SystemVoiceInputPhase.SEGMENT_PAUSED -> accentColor
            else -> mutedColor
        }
        (views.micButton.background as? GradientDrawable)?.setColor(micCircleColor)
        val rippleScale = if (state.phase == SystemVoiceInputPhase.LISTENING) {
            1.02f + state.rmsNormalized * 0.35f
        } else {
            1.0f
        }
        views.rippleView.scaleX = rippleScale
        views.rippleView.scaleY = rippleScale
        views.titleText.setText(titleResFor(state.phase))
        views.subText.setText(subtitleResFor(state.phase))
        views.stopButton.isEnabled = state.phase != SystemVoiceInputPhase.STOPPING
        views.meter.update(state.phase, state.rmsNormalized)
    }

    private fun titleResFor(phase: SystemVoiceInputPhase): Int = when (phase) {
        SystemVoiceInputPhase.PREPARING -> R.string.voice_input_status_preparing
        SystemVoiceInputPhase.LISTENING -> R.string.voice_input_status_listening
        SystemVoiceInputPhase.SEGMENT_PAUSED -> R.string.voice_input_status_paused
        SystemVoiceInputPhase.STOPPING -> R.string.voice_input_status_stopping
        SystemVoiceInputPhase.IDLE -> R.string.voice_input_status_listening
    }

    private fun subtitleResFor(phase: SystemVoiceInputPhase): Int = when (phase) {
        SystemVoiceInputPhase.PREPARING -> R.string.voice_input_status_sub_preparing
        SystemVoiceInputPhase.LISTENING -> R.string.voice_input_status_sub_listening
        SystemVoiceInputPhase.SEGMENT_PAUSED -> R.string.voice_input_status_sub_paused
        SystemVoiceInputPhase.STOPPING -> R.string.voice_input_status_stopping
        SystemVoiceInputPhase.IDLE -> R.string.voice_input_status_sub_listening
    }
}
