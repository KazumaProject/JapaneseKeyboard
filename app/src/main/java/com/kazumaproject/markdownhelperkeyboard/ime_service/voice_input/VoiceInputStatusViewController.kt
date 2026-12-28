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
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors

/**
 * Resolved color palette for voice input status surfaces (bar, overlay, physical toolbar).
 * Adapts dynamically to Light/Dark mode, Dynamic Colors, Custom Themes, and Keyboard Skins
 * while preserving readable foreground/background contrast.
 */
data class VoiceInputPalette(
    @ColorInt val barBackground: Int,
    @ColorInt val overlayBackground: Int,
    @ColorInt val primaryText: Int,
    @ColorInt val secondaryText: Int,
    @ColorInt val primaryButtonBg: Int,
    @ColorInt val primaryButtonText: Int,
    @ColorInt val secondaryButtonBg: Int,
    @ColorInt val secondaryButtonIcon: Int,
    @ColorInt val badgeBg: Int,
    @ColorInt val badgeText: Int,
    @ColorInt val activeAccent: Int,
    @ColorInt val pausedAccent: Int,
    @ColorInt val rippleColor: Int,
) {
    companion object {
        private const val DARK_ACTIVE_RED = 0xFFFF7961.toInt()
        private const val LIGHT_ACTIVE_RED = 0xFFD32F2F.toInt()
        private const val DARK_PAUSED_BLUE = 0xFF8CCAFF.toInt()
        private const val LIGHT_PAUSED_BLUE = 0xFF0061A4.toInt()
        private const val MIN_TEXT_CONTRAST = 4.5
        private const val MIN_ACCENT_CONTRAST = 3.0

        fun fromContext(context: Context): VoiceInputPalette {
            val baseColors = CandidatePanelColors.resolve(context)
            return fromPanelColors(baseColors)
        }

        internal fun fromPanelColors(panel: CandidatePanelColors): VoiceInputPalette {
            val opaqueBg = ensureOpaque(panel.background, fallback = 0xFFE0E5EC.toInt())
            val isDarkBg = ColorUtils.calculateLuminance(opaqueBg) < 0.35

            // Bar background: use opaque candidate surface when available, otherwise slightly elevated bg.
            val rawBarBg = if (Color.alpha(panel.candidate) >= 200) {
                ensureOpaque(panel.candidate, opaqueBg)
            } else {
                ColorUtils.blendARGB(opaqueBg, if (isDarkBg) Color.WHITE else Color.BLACK, 0.06f)
            }
            val isDarkBar = ColorUtils.calculateLuminance(rawBarBg) < 0.35

            val primaryText = ensureContrast(panel.text, rawBarBg, MIN_TEXT_CONTRAST)
            val secondaryText = ColorUtils.setAlphaComponent(primaryText, 185)

            // Primary Stop button
            val rawPrimaryBtnBg = ensureOpaque(panel.selection, if (isDarkBar) DARK_PAUSED_BLUE else LIGHT_PAUSED_BLUE)
            val primaryBtnBg = if (ColorUtils.calculateContrast(rawPrimaryBtnBg, rawBarBg) < 1.25) {
                ColorUtils.blendARGB(rawBarBg, if (isDarkBar) Color.WHITE else Color.BLACK, 0.18f)
            } else {
                rawPrimaryBtnBg
            }
            val primaryBtnText = ensureContrast(panel.selectionText, primaryBtnBg, MIN_TEXT_CONTRAST)

            // Secondary Cancel button
            val rawSecondaryBtnBg = if (Color.alpha(panel.pressed) >= 160) {
                ensureOpaque(panel.pressed, rawBarBg)
            } else {
                ColorUtils.blendARGB(rawBarBg, if (isDarkBar) Color.WHITE else Color.BLACK, 0.12f)
            }
            val secondaryBtnBg = if (ColorUtils.calculateContrast(rawSecondaryBtnBg, rawBarBg) < 1.15) {
                ColorUtils.blendARGB(rawBarBg, if (isDarkBar) Color.WHITE else Color.BLACK, 0.12f)
            } else {
                rawSecondaryBtnBg
            }
            val secondaryBtnIcon = ensureContrast(panel.icon, secondaryBtnBg, MIN_TEXT_CONTRAST)

            // Active (recording) & Paused accents
            val activeAccent = if (isDarkBar) DARK_ACTIVE_RED else LIGHT_ACTIVE_RED
            val candidatePaused = ensureOpaque(panel.selection, if (isDarkBar) DARK_PAUSED_BLUE else LIGHT_PAUSED_BLUE)
            val pausedAccent = if (ColorUtils.calculateContrast(candidatePaused, rawBarBg) >= MIN_ACCENT_CONTRAST) {
                candidatePaused
            } else if (isDarkBar) {
                DARK_PAUSED_BLUE
            } else {
                LIGHT_PAUSED_BLUE
            }

            // Continuous badge pill
            val badgeBg = ColorUtils.blendARGB(rawBarBg, pausedAccent, if (isDarkBar) 0.28f else 0.18f)
            val badgeText = ensureContrast(pausedAccent, badgeBg, MIN_TEXT_CONTRAST)

            val overlayBg = ColorUtils.setAlphaComponent(opaqueBg, 248)
            val rippleColor = ColorUtils.setAlphaComponent(activeAccent, if (isDarkBg) 64 else 52)

            return VoiceInputPalette(
                barBackground = rawBarBg,
                overlayBackground = overlayBg,
                primaryText = primaryText,
                secondaryText = secondaryText,
                primaryButtonBg = primaryBtnBg,
                primaryButtonText = primaryBtnText,
                secondaryButtonBg = secondaryBtnBg,
                secondaryButtonIcon = secondaryBtnIcon,
                badgeBg = badgeBg,
                badgeText = badgeText,
                activeAccent = activeAccent,
                pausedAccent = pausedAccent,
                rippleColor = rippleColor,
            )
        }

        internal fun iconColorOn(@ColorInt background: Int): Int =
            if (ColorUtils.calculateLuminance(ensureOpaque(background, Color.BLACK)) < 0.45) {
                Color.WHITE
            } else {
                0xFF1C1C1C.toInt()
            }

        private fun ensureOpaque(@ColorInt color: Int, @ColorInt fallback: Int): Int {
            val alpha = Color.alpha(color)
            if (alpha == 0) return ColorUtils.setAlphaComponent(fallback, 255)
            return if (alpha == 255) color else ColorUtils.compositeColors(color, ColorUtils.setAlphaComponent(fallback, 255))
        }

        private fun ensureContrast(
            @ColorInt foreground: Int,
            @ColorInt background: Int,
            minRatio: Double,
        ): Int {
            val opaqueFg = ColorUtils.setAlphaComponent(foreground, 255)
            val opaqueBg = ColorUtils.setAlphaComponent(background, 255)
            if (ColorUtils.calculateContrast(opaqueFg, opaqueBg) >= minRatio) {
                return opaqueFg
            }
            val whiteContrast = ColorUtils.calculateContrast(Color.WHITE, opaqueBg)
            val darkContrast = ColorUtils.calculateContrast(0xFF1C1C1C.toInt(), opaqueBg)
            return if (whiteContrast >= darkContrast) Color.WHITE else 0xFF1C1C1C.toInt()
        }
    }
}

/**
 * Renders both the default compact Candidate Bar indicator ([VoiceInputUiStyle.BAR])
 * and the optional full-keyboard Overlay Panel ([VoiceInputUiStyle.OVERLAY]) for system voice input.
 *
 * Views are lazily inflated on first active voice session to keep IME cold startup cost at zero,
 * and re-themed dynamically via [applyPalette] whenever the user changes themes, skins, or night mode.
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
        val languageBadge: TextView,
        val continuousBadge: TextView,
        val meter: VoiceVolumeMeterView,
        val stopButton: TextView,
        val cancelButton: ImageView,
    )

    private class OverlayViews(
        val root: LinearLayout,
        val titleText: TextView,
        val languageBadge: TextView,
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
    private var currentPalette: VoiceInputPalette = VoiceInputPalette.fromContext(context)

    fun applyPalette(palette: VoiceInputPalette) {
        currentPalette = palette
        barViews?.let { applyPaletteToBar(it, palette) }
        overlayViews?.let { applyPaletteToOverlay(it, palette) }
        if (lastState.isActive) {
            render(lastState)
        }
    }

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
            bindBar(views, state, currentPalette)
            views.root.isVisible = true
            barHost.isVisible = true
            overlayViews?.root?.isVisible = false
        } else if (showOverlay) {
            val views = ensureOverlayViews(overlayHost!!)
            bindOverlay(views, state, currentPalette)
            views.root.isVisible = true
            ViewCompat.requestApplyInsets(views.root)
            barViews?.root?.isVisible = false
            barHost?.isVisible = false
        }
    }

    fun destroy() {
        barViews?.let { views ->
            views.stopButton.setOnClickListener(null)
            views.cancelButton.setOnClickListener(null)
            (views.root.parent as? ViewGroup)?.removeView(views.root)
        }
        overlayViews?.let { views ->
            views.micButton.setOnClickListener(null)
            views.stopButton.setOnClickListener(null)
            views.cancelButton.setOnClickListener(null)
            ViewCompat.setOnApplyWindowInsetsListener(views.root, null)
            (views.root.parent as? ViewGroup)?.removeView(views.root)
        }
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

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            minimumHeight = dp(42)
            isClickable = true
        }

        val micIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
        }
        val micBadge = FrameLayout(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            addView(micIcon, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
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
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val languageBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            maxLines = 1
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
            }
            isVisible = false
        }
        val continuousBadge = TextView(context).apply {
            setText(R.string.voice_input_continuous_badge)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
            }
        }
        labelColumn.addView(
            titleText,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ),
        )
        labelColumn.addView(
            languageBadge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(4) },
        )
        labelColumn.addView(
            continuousBadge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(4) },
        )
        root.addView(
            labelColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val meter = VoiceVolumeMeterView(context).apply {
            barCount = 7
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
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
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
            setPadding(dp(6), dp(6), dp(6), dp(6))
            contentDescription = context.getString(R.string.voice_input_cancel_content_description)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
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
            languageBadge = languageBadge,
            continuousBadge = continuousBadge,
            meter = meter,
            stopButton = stopButton,
            cancelButton = cancelButton,
        ).also {
            applyPaletteToBar(it, currentPalette)
            barViews = it
        }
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

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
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
        }
        root.addView(
            titleText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val languageBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.DEFAULT_BOLD)
            maxLines = 1
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
            }
            isVisible = false
        }
        root.addView(
            languageBadge,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) },
        )

        val micHolder = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val rippleView = View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        }
        val micIcon = ImageView(context).apply {
            setImageResource(CoreR.drawable.settings_voice_24px)
        }
        val micButton = FrameLayout(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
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
            contentDescription = context.getString(R.string.voice_input_volume_meter_content_description)
        }
        root.addView(meter, LinearLayout.LayoutParams(dp(140), dp(28)))

        val subText = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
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
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { onCancelClick() }
        }
        val stopButton = TextView(context).apply {
            setText(R.string.voice_input_stop_done)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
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
            languageBadge = languageBadge,
            subText = subText,
            rippleView = rippleView,
            micButton = micButton,
            micIcon = micIcon,
            meter = meter,
            stopButton = stopButton,
            cancelButton = cancelButton,
        ).also {
            applyPaletteToOverlay(it, currentPalette)
            overlayViews = it
        }
    }

    private fun applyPaletteToBar(views: BarViews, p: VoiceInputPalette) {
        views.root.setBackgroundColor(p.barBackground)
        views.titleText.setTextColor(p.primaryText)
        views.languageBadge.setTextColor(p.badgeText)
        (views.languageBadge.background as? GradientDrawable)?.setColor(p.badgeBg)
        views.continuousBadge.setTextColor(p.badgeText)
        (views.continuousBadge.background as? GradientDrawable)?.setColor(p.badgeBg)
        views.meter.setColors(active = p.activeAccent, paused = p.pausedAccent, idle = p.secondaryText)
        views.stopButton.setTextColor(p.primaryButtonText)
        (views.stopButton.background as? GradientDrawable)?.setColor(p.primaryButtonBg)
        views.cancelButton.setColorFilter(p.secondaryButtonIcon)
        (views.cancelButton.background as? GradientDrawable)?.setColor(p.secondaryButtonBg)
    }

    private fun applyPaletteToOverlay(views: OverlayViews, p: VoiceInputPalette) {
        views.root.setBackgroundColor(p.overlayBackground)
        views.titleText.setTextColor(p.primaryText)
        views.languageBadge.setTextColor(p.badgeText)
        (views.languageBadge.background as? GradientDrawable)?.setColor(p.badgeBg)
        views.subText.setTextColor(p.secondaryText)
        (views.rippleView.background as? GradientDrawable)?.setColor(p.rippleColor)
        views.meter.setColors(active = p.activeAccent, paused = p.pausedAccent, idle = p.secondaryText)
        views.stopButton.setTextColor(p.primaryButtonText)
        (views.stopButton.background as? GradientDrawable)?.setColor(p.primaryButtonBg)
        views.cancelButton.setTextColor(p.secondaryButtonIcon)
        (views.cancelButton.background as? GradientDrawable)?.setColor(p.secondaryButtonBg)
    }

    private fun bindBar(views: BarViews, state: SystemVoiceUiState, p: VoiceInputPalette) {
        val micCircleColor = when (state.phase) {
            SystemVoiceInputPhase.LISTENING -> p.activeAccent
            SystemVoiceInputPhase.SEGMENT_PAUSED -> p.pausedAccent
            else -> p.secondaryButtonBg
        }
        (views.micBadge.background as? GradientDrawable)?.setColor(micCircleColor)
        views.micIcon.setColorFilter(VoiceInputPalette.iconColorOn(micCircleColor))
        views.titleText.setText(titleResFor(state.phase))
        bindLanguageBadge(views.languageBadge, state.language)
        views.continuousBadge.isVisible = state.continuous
        views.stopButton.isEnabled = state.phase != SystemVoiceInputPhase.STOPPING
        views.meter.update(state.phase, state.rmsNormalized)
    }

    private fun bindOverlay(views: OverlayViews, state: SystemVoiceUiState, p: VoiceInputPalette) {
        val micCircleColor = when (state.phase) {
            SystemVoiceInputPhase.LISTENING -> p.activeAccent
            SystemVoiceInputPhase.SEGMENT_PAUSED -> p.pausedAccent
            else -> p.secondaryButtonBg
        }
        (views.micButton.background as? GradientDrawable)?.setColor(micCircleColor)
        views.micIcon.setColorFilter(VoiceInputPalette.iconColorOn(micCircleColor))
        val rippleScale = if (state.phase == SystemVoiceInputPhase.LISTENING) {
            1.02f + state.rmsNormalized * 0.35f
        } else {
            1.0f
        }
        views.rippleView.scaleX = rippleScale
        views.rippleView.scaleY = rippleScale
        views.titleText.setText(titleResFor(state.phase))
        bindLanguageBadge(views.languageBadge, state.language)
        views.subText.setText(subtitleResFor(state.phase))
        views.stopButton.isEnabled = state.phase != SystemVoiceInputPhase.STOPPING
        views.meter.update(state.phase, state.rmsNormalized)
    }

    private fun bindLanguageBadge(badge: TextView, language: String) {
        badge.isVisible = language.isNotBlank()
        if (language.isNotBlank()) {
            val isJapanese = language.substringBefore('-').equals("ja", ignoreCase = true)
            badge.setText(
                if (isJapanese) R.string.voice_keyboard_lang_ja else R.string.voice_keyboard_lang_en,
            )
        }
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
