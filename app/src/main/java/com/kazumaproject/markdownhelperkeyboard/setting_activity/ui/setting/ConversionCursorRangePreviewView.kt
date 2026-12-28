package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.appcompat.R as AppCompatR
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.kazumaproject.markdownhelperkeyboard.R

/**
 * Reusable interactive preview widget demonstrating the difference between:
 * - Default Sumire mode (OFF): `◀` / `▶` cycle conversion candidates.
 * - Gboard-style range resize mode (ON): `◀` / `▶` shrink/extend the active composing range
 *   while keeping `composingText` alive.
 *
 * Holds no Activity/Fragment/Coroutine/Animator references; callers should invoke [clearCallbacks]
 * on view teardown when attaching external listeners.
 */
class ConversionCursorRangePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    internal var state: ConversionCursorRangePreviewState = ConversionCursorRangePreviewState.initial()
        private set

    var onTryRealKeyboard: (() -> Unit)? = null
        set(value) {
            field = value
            updateTryButtonVisibility()
        }

    var showTryRealKeyboardButton: Boolean = false
        set(value) {
            field = value
            updateTryButtonVisibility()
        }

    var showOuterCardChrome: Boolean = true
        set(value) {
            field = value
            applyOuterCardChrome()
        }

    private val cardView: MaterialCardView
    private val headerRow: LinearLayout
    private val modeBadgeView: TextView
    private val resetButton: MaterialButton
    private val priorityNoteView: TextView
    private val editorDisplayView: TextView
    private val rangeStatusView: TextView
    private val composingBadgeView: TextView
    private val candidateChipRow: LinearLayout
    private val leftKeyButton: MaterialButton
    private val convertKeyButton: MaterialButton
    private val rightKeyButton: MaterialButton
    private val confirmKeyButton: MaterialButton
    private val feedbackTextView: TextView
    private val tryRealKeyboardButton: MaterialButton

    init {
        val outerCard = MaterialCardView(context).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurfaceContainerLow))
        }
        cardView = outerCard

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        // Row 1: Mode badge + Reset button
        headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modeBadgeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val badgeCard = MaterialCardView(context).apply {
            radius = dp(999).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            addView(modeBadgeView)
        }
        val badgeHost = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            addView(
                badgeCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        headerRow.addView(
            badgeHost,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        resetButton = MaterialButton(context, null, AppCompatR.attr.borderlessButtonStyle).apply {
            id = R.id.conversion_cursor_preview_reset
            setText(R.string.conversion_cursor_preview_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            minWidth = dp(48)
            minHeight = dp(34)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                state = state.reset()
                render()
            }
        }
        headerRow.addView(resetButton)
        content.addView(headerRow)

        // Optional priority notice when bunsetsu cursor move is also enabled
        priorityNoteView = TextView(context).apply {
            setText(R.string.conversion_cursor_preview_bunsetsu_priority_note)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
            setPadding(0, dp(4), 0, dp(2))
            visibility = View.GONE
        }
        content.addView(priorityNoteView)

        // Row 2: Simulated input editor with styled composingText + range readout
        val editorCard = MaterialCardView(context).apply {
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1).coerceAtLeast(1)
            strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurface))
        }
        val editorInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        editorDisplayView = TextView(context).apply {
            id = R.id.conversion_cursor_preview_editor_text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
            minHeight = dp(30)
            gravity = Gravity.CENTER_VERTICAL
        }
        editorInner.addView(editorDisplayView)

        val editorMetaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        rangeStatusView = TextView(context).apply {
            id = R.id.conversion_cursor_preview_range_status
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        editorMetaRow.addView(
            rangeStatusView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        composingBadgeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(resolveColor(AppCompatR.attr.colorPrimary))
            maxLines = 1
        }
        editorMetaRow.addView(composingBadgeView)
        editorInner.addView(editorMetaRow)
        editorCard.addView(editorInner)
        content.addView(
            editorCard,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        // Row 3: Interactive candidate strip
        candidateChipRow = LinearLayout(context).apply {
            id = R.id.conversion_cursor_preview_candidates
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val candidateScroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(candidateChipRow)
        }
        content.addView(
            candidateScroller,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        // Row 4: Interactive 4-key mini bar [◀] [変換] [▶] [確定]
        val keysRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        leftKeyButton = createKeyButton(R.id.conversion_cursor_preview_left).apply {
            setOnClickListener {
                state = state.pressLeft()
                render()
            }
        }
        convertKeyButton = createKeyButton(R.id.conversion_cursor_preview_convert).apply {
            setText(R.string.conversion_cursor_preview_key_convert)
            setOnClickListener {
                state = state.pressConvert()
                render()
            }
        }
        rightKeyButton = createKeyButton(R.id.conversion_cursor_preview_right).apply {
            setOnClickListener {
                state = state.pressRight()
                render()
            }
        }
        confirmKeyButton = createKeyButton(R.id.conversion_cursor_preview_confirm).apply {
            setText(R.string.conversion_cursor_preview_key_confirm)
            setOnClickListener {
                state = state.pressConfirm()
                render()
            }
        }
        listOf(leftKeyButton, convertKeyButton, rightKeyButton, confirmKeyButton).forEachIndexed { idx, btn ->
            keysRow.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(5)
                },
            )
        }
        content.addView(
            keysRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        // Row 5: Live explanation text
        feedbackTextView = TextView(context).apply {
            id = R.id.conversion_cursor_preview_feedback
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
            setPadding(dp(2), dp(8), dp(2), 0)
        }
        content.addView(feedbackTextView)

        // Row 6: Optional "Try on real keyboard" button (Settings only)
        tryRealKeyboardButton = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            id = R.id.conversion_cursor_preview_try_real
            setText(R.string.conversion_cursor_preview_try_real)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            minHeight = dp(40)
            insetTop = 0
            insetBottom = 0
            visibility = View.GONE
            setOnClickListener { onTryRealKeyboard?.invoke() }
        }
        content.addView(
            tryRealKeyboardButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        outerCard.addView(content)
        addView(
            outerCard,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        render()
    }

    fun updateOptions(
        cursorResizeRangeEnabled: Boolean,
        keepComposingTextOnConversion: Boolean = state.keepComposingTextOnConversion,
        bunsetsuCursorMoveTakesPriority: Boolean = state.bunsetsuCursorMoveTakesPriority,
    ) {
        state = state.withOptions(
            cursorResizeRangeEnabled = cursorResizeRangeEnabled,
            keepComposingTextOnConversion = keepComposingTextOnConversion,
            bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
        )
        render()
    }

    fun clearCallbacks() {
        onTryRealKeyboard = null
        for (i in 0 until candidateChipRow.childCount) {
            candidateChipRow.getChildAt(i)?.setOnClickListener(null)
        }
    }

    private fun updateTryButtonVisibility() {
        tryRealKeyboardButton.visibility =
            if (showTryRealKeyboardButton && onTryRealKeyboard != null) View.VISIBLE else View.GONE
    }

    private fun applyOuterCardChrome() {
        if (showOuterCardChrome) {
            cardView.strokeWidth = dp(1).coerceAtLeast(1)
            cardView.setCardBackgroundColor(resolveColor(MaterialR.attr.colorSurfaceContainerLow))
            cardView.strokeColor = if (state.cursorResizeRangeEnabled) {
                ColorUtils.setAlphaComponent(resolveColor(AppCompatR.attr.colorPrimary), 130)
            } else {
                resolveColor(MaterialR.attr.colorOutlineVariant)
            }
        } else {
            cardView.strokeWidth = 0
            cardView.setCardBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
    }

    private fun createKeyButton(viewId: Int): MaterialButton =
        MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            id = viewId
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(40)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }

    private fun render() {
        val current = state
        val primary = resolveColor(AppCompatR.attr.colorPrimary)
        val onPrimary = resolveColor(MaterialR.attr.colorOnPrimary)
        val primaryContainer = resolveColor(MaterialR.attr.colorPrimaryContainer)
        val onPrimaryContainer = resolveColor(MaterialR.attr.colorOnPrimaryContainer)
        val surfaceHigh = resolveColor(MaterialR.attr.colorSurfaceContainerHigh)
        val onSurface = resolveColor(MaterialR.attr.colorOnSurface)
        val onSurfaceVariant = resolveColor(MaterialR.attr.colorOnSurfaceVariant)
        val outlineVariant = resolveColor(MaterialR.attr.colorOutlineVariant)

        // Header badge & card accent
        val badgeContainer = modeBadgeView.parent as? MaterialCardView
        applyOuterCardChrome()
        if (current.cursorResizeRangeEnabled) {
            modeBadgeView.setText(R.string.conversion_cursor_preview_mode_resize)
            modeBadgeView.setTextColor(onPrimaryContainer)
            badgeContainer?.setCardBackgroundColor(primaryContainer)
        } else {
            modeBadgeView.setText(R.string.conversion_cursor_preview_mode_default)
            modeBadgeView.setTextColor(onSurfaceVariant)
            badgeContainer?.setCardBackgroundColor(surfaceHigh)
        }
        modeBadgeView.requestLayout()
        badgeContainer?.requestLayout()
        headerRow.requestLayout()

        priorityNoteView.visibility =
            if (current.cursorResizeRangeEnabled && current.bunsetsuCursorMoveTakesPriority) {
                View.VISIBLE
            } else {
                View.GONE
            }

        // Editor composing text rendering
        editorDisplayView.text = buildEditorSpannable(
            current = current,
            primary = primary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            onSurfaceVariant = onSurfaceVariant,
        )

        if (current.isHenkan && current.input.isNotEmpty()) {
            val splitReading = if (current.tail.isNotEmpty()) {
                "${current.input}｜${current.tail}"
            } else {
                current.input
            }
            rangeStatusView.text = context.getString(
                R.string.conversion_cursor_preview_range_format,
                splitReading,
                current.input.length,
                current.totalComposingReadingLength,
            )
            composingBadgeView.setText(R.string.conversion_cursor_preview_composing_active)
            composingBadgeView.visibility = View.VISIBLE
        } else {
            rangeStatusView.setText(R.string.conversion_cursor_preview_committed_status)
            composingBadgeView.visibility = View.GONE
        }

        // Candidate strip
        renderCandidateChips(current, primary, onPrimary, surfaceHigh, onSurface)

        // Mini key labels & styling
        if (current.cursorResizeRangeEnabled) {
            leftKeyButton.setText(R.string.conversion_cursor_preview_key_shrink)
            rightKeyButton.setText(R.string.conversion_cursor_preview_key_extend)
            styleCursorKeyButton(
                button = leftKeyButton,
                accented = true,
                atLimit = !current.canShrinkLeft && current.isHenkan,
                primary = primary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                surfaceHigh = surfaceHigh,
                onSurface = onSurface,
            )
            styleCursorKeyButton(
                button = rightKeyButton,
                accented = true,
                atLimit = !current.canExtendRight && current.isHenkan,
                primary = primary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                surfaceHigh = surfaceHigh,
                onSurface = onSurface,
            )
        } else {
            leftKeyButton.setText(R.string.conversion_cursor_preview_key_prev)
            rightKeyButton.setText(R.string.conversion_cursor_preview_key_next)
            styleCursorKeyButton(
                button = leftKeyButton,
                accented = false,
                atLimit = false,
                primary = primary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                surfaceHigh = surfaceHigh,
                onSurface = onSurface,
            )
            styleCursorKeyButton(
                button = rightKeyButton,
                accented = false,
                atLimit = false,
                primary = primary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                surfaceHigh = surfaceHigh,
                onSurface = onSurface,
            )
        }

        convertKeyButton.backgroundTintList = ColorStateList.valueOf(surfaceHigh)
        convertKeyButton.setTextColor(onSurface)
        confirmKeyButton.backgroundTintList = ColorStateList.valueOf(primary)
        confirmKeyButton.setTextColor(onPrimary)
        confirmKeyButton.strokeWidth = 0

        // Live feedback caption
        feedbackTextView.text = resolveFeedbackText(current)
    }

    private fun styleCursorKeyButton(
        button: MaterialButton,
        accented: Boolean,
        atLimit: Boolean,
        primary: Int,
        primaryContainer: Int,
        onPrimaryContainer: Int,
        surfaceHigh: Int,
        onSurface: Int,
    ) {
        if (accented) {
            button.backgroundTintList = ColorStateList.valueOf(primaryContainer)
            button.setTextColor(onPrimaryContainer)
            button.strokeColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 140))
            button.alpha = if (atLimit) 0.55f else 1f
        } else {
            button.backgroundTintList = ColorStateList.valueOf(surfaceHigh)
            button.setTextColor(onSurface)
            button.strokeColor = ColorStateList.valueOf(resolveColor(MaterialR.attr.colorOutlineVariant))
            button.alpha = 1f
        }
    }

    private fun buildEditorSpannable(
        current: ConversionCursorRangePreviewState,
        primary: Int,
        primaryContainer: Int,
        onPrimaryContainer: Int,
        onSurfaceVariant: Int,
    ): CharSequence {
        val sb = SpannableStringBuilder()
        if (current.committed.isNotEmpty()) {
            sb.append(current.committed)
        }
        if (current.isHenkan && current.activeDisplaySegment.isNotEmpty()) {
            val activeStart = sb.length
            sb.append(current.activeDisplaySegment)
            val activeEnd = sb.length
            val highlightBg = if (current.keepComposingTextOnConversion) {
                ColorUtils.setAlphaComponent(primary, 52)
            } else {
                primaryContainer
            }
            sb.setSpan(BackgroundColorSpan(highlightBg), activeStart, activeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (!current.keepComposingTextOnConversion) {
                sb.setSpan(ForegroundColorSpan(onPrimaryContainer), activeStart, activeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.setSpan(StyleSpan(Typeface.BOLD), activeStart, activeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(UnderlineSpan(), activeStart, activeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            if (current.tail.isNotEmpty()) {
                val sepStart = sb.length
                sb.append("｜")
                sb.setSpan(ForegroundColorSpan(primary), sepStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val tailStart = sb.length
                sb.append(current.tail)
                val tailEnd = sb.length
                sb.setSpan(ForegroundColorSpan(onSurfaceVariant), tailStart, tailEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(UnderlineSpan(), tailStart, tailEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else if (sb.isEmpty()) {
            sb.append(ConversionCursorRangePreviewState.SAMPLE_READING)
        }
        return sb
    }

    private fun renderCandidateChips(
        current: ConversionCursorRangePreviewState,
        primary: Int,
        onPrimary: Int,
        surfaceHigh: Int,
        onSurface: Int,
    ) {
        for (i in 0 until candidateChipRow.childCount) {
            candidateChipRow.getChildAt(i)?.setOnClickListener(null)
        }
        candidateChipRow.removeAllViews()
        val list = current.candidates
        if (!current.isHenkan || list.isEmpty()) {
            candidateChipRow.addView(
                TextView(context).apply {
                    setText(R.string.conversion_cursor_preview_tap_to_restart)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                },
            )
            return
        }
        list.forEachIndexed { idx, candidate ->
            val selected = idx == current.selectedCandidateIndex
            val chip = MaterialCardView(context).apply {
                radius = dp(10).toFloat()
                cardElevation = 0f
                strokeWidth = if (selected) 0 else dp(1).coerceAtLeast(1)
                strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
                setCardBackgroundColor(if (selected) primary else surfaceHigh)
                addView(
                    TextView(context).apply {
                        text = candidate
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setTextColor(if (selected) onPrimary else onSurface)
                        setPadding(dp(10), dp(5), dp(10), dp(5))
                    },
                )
                setOnClickListener {
                    state = state.selectCandidate(idx)
                    render()
                }
            }
            candidateChipRow.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) marginStart = dp(6)
                },
            )
        }
    }

    private fun resolveFeedbackText(current: ConversionCursorRangePreviewState): String =
        when (current.lastAction) {
            ConversionCursorRangePreviewAction.INITIAL -> context.getString(
                if (current.cursorResizeRangeEnabled) {
                    R.string.conversion_cursor_preview_feedback_initial_on
                } else {
                    R.string.conversion_cursor_preview_feedback_initial_off
                },
            )
            ConversionCursorRangePreviewAction.SHRUNK -> context.getString(
                R.string.conversion_cursor_preview_feedback_shrunk,
                current.input,
                current.tail,
            )
            ConversionCursorRangePreviewAction.EXTENDED -> context.getString(
                R.string.conversion_cursor_preview_feedback_extended,
                current.input,
                current.tail.ifEmpty { context.getString(R.string.conversion_cursor_preview_tail_none) },
            )
            ConversionCursorRangePreviewAction.CLAMPED_MIN -> context.getString(
                R.string.conversion_cursor_preview_feedback_clamped_min,
            )
            ConversionCursorRangePreviewAction.CLAMPED_MAX -> context.getString(
                R.string.conversion_cursor_preview_feedback_clamped_max,
            )
            ConversionCursorRangePreviewAction.PREV_CANDIDATE,
            ConversionCursorRangePreviewAction.NEXT_CANDIDATE -> context.getString(
                R.string.conversion_cursor_preview_feedback_candidate_moved,
                current.activeCandidate,
            )
            ConversionCursorRangePreviewAction.CONVERT_CYCLED -> context.getString(
                R.string.conversion_cursor_preview_feedback_convert_cycled,
                current.activeCandidate,
            )
            ConversionCursorRangePreviewAction.CANDIDATE_TAPPED -> context.getString(
                R.string.conversion_cursor_preview_feedback_candidate_tapped,
                current.activeCandidate,
            )
            ConversionCursorRangePreviewAction.CONFIRMED_SEGMENT -> context.getString(
                R.string.conversion_cursor_preview_feedback_confirmed_segment,
                current.committed,
                current.input,
            )
            ConversionCursorRangePreviewAction.CONFIRMED_ALL -> context.getString(
                R.string.conversion_cursor_preview_feedback_confirmed_all,
                current.committed,
            )
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun resolveColor(@AttrRes attr: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF6750A4.toInt()
    }
}
