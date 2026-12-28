package com.kazumaproject.core.ui.delete_scrubber

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ReplacementSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Overlay bar shown above the keyboard during delete-key scrubbing.
 *
 * Displays a compact count pill (`−N文字` / `キャンセル`) alongside the text immediately before
 * the cursor with the pending deletion range rendered in muted gray plus a red strikethrough line.
 */
class DeleteScrubberPreviewBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val countBadgeView: TextView
    private val previewTextView: TextView
    private val badgeBackground: GradientDrawable
    private val containerBackground: GradientDrawable

    @ColorInt private var primaryTextColor: Int = Color.BLACK
    @ColorInt private var secondaryTextColor: Int = 0xFF6B7280.toInt()
    @ColorInt private var deleteAccentColor: Int = 0xFFDC2626.toInt()
    @ColorInt private var cancelBadgeBgColor: Int = 0xFFE5E7EB.toInt()
    @ColorInt private var activeBadgeTextColor: Int = Color.WHITE

    private var lastDeleteCount: Int = 0
    private var lastPrefix: String = ""
    private var lastPending: String = ""
    private var lastHint: String = ""

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = (10f * density).roundToInt()
        val padV = (4f * density).roundToInt()
        setPadding(padH, padV, padH, padV)
        isClickable = false
        isFocusable = false

        containerBackground = GradientDrawable().apply {
            setColor(0xFFF3F4F6.toInt())
        }
        background = containerBackground

        badgeBackground = GradientDrawable().apply {
            cornerRadius = 8f * density
            setColor(deleteAccentColor)
        }

        countBadgeView = TextView(context).apply {
            background = badgeBackground
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(activeBadgeTextColor)
            val bpH = (8f * density).roundToInt()
            val bpV = (3f * density).roundToInt()
            setPadding(bpH, bpV, bpH, bpV)
            includeFontPadding = false
            maxLines = 1
            isSingleLine = true
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8f * density).roundToInt()
            }
        }

        previewTextView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(primaryTextColor)
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.START
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }

        addView(countBadgeView)
        addView(previewTextView)
    }

    fun applyColors(
        @ColorInt backgroundColor: Int,
        @ColorInt primaryTextColor: Int,
        @ColorInt secondaryTextColor: Int,
        @ColorInt deleteAccentColor: Int,
        @ColorInt cancelBadgeBgColor: Int,
    ) {
        this.primaryTextColor = primaryTextColor
        this.secondaryTextColor = secondaryTextColor
        this.deleteAccentColor = deleteAccentColor
        this.cancelBadgeBgColor = cancelBadgeBgColor
        this.activeBadgeTextColor = if (ColorUtils.calculateLuminance(deleteAccentColor) > 0.55) {
            0xFF111318.toInt()
        } else {
            Color.WHITE
        }
        containerBackground.setColor(backgroundColor)
        previewTextView.setTextColor(primaryTextColor)
        refreshBadgeAndText()
    }

    fun bindState(
        deleteCount: Int,
        remainingPrefix: String,
        pendingDeletedText: String,
        cancelLabel: String,
        cancelHint: String,
        countFormatter: (Int) -> String,
    ) {
        lastDeleteCount = deleteCount.coerceAtLeast(0)
        lastPrefix = remainingPrefix.replace('\n', '↵')
        lastPending = pendingDeletedText.replace('\n', '↵')
        lastHint = cancelHint

        countBadgeView.text = if (lastDeleteCount == 0) {
            cancelLabel
        } else {
            countFormatter(lastDeleteCount)
        }
        refreshBadgeAndText()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) {
            refreshBadgeAndText()
        }
    }

    private fun refreshBadgeAndText() {
        if (lastDeleteCount == 0) {
            badgeBackground.setColor(cancelBadgeBgColor)
            countBadgeView.setTextColor(primaryTextColor)
            previewTextView.setTextColor(secondaryTextColor)
            previewTextView.text = lastHint
            return
        }

        badgeBackground.setColor(deleteAccentColor)
        countBadgeView.setTextColor(activeBadgeTextColor)
        previewTextView.setTextColor(primaryTextColor)

        val paint = previewTextView.paint
        val availableWidth = (previewTextView.width - previewTextView.paddingLeft - previewTextView.paddingRight)
            .takeIf { it > 0 }
            ?: Int.MAX_VALUE

        val visiblePending = lastPending
        val pendingWidth = paint.measureText(visiblePending)
        val remainingBudget = (availableWidth - pendingWidth).coerceAtLeast(0f)
        val visiblePrefix = trimLeadingToWidth(lastPrefix, remainingBudget, paint)

        val builder = SpannableStringBuilder()
        builder.append(visiblePrefix)
        val start = builder.length
        builder.append(visiblePending)
        val end = builder.length
        if (end > start) {
            builder.setSpan(
                ColoredStrikethroughSpan(
                    textColor = secondaryTextColor,
                    lineColor = deleteAccentColor,
                    lineWidthPx = max(1.4f, 1.8f * density),
                ),
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        previewTextView.text = builder
    }

    private fun trimLeadingToWidth(text: String, maxWidth: Float, paint: Paint): String {
        if (text.isEmpty() || maxWidth == Float.MAX_VALUE) return text
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisWidth = paint.measureText(ellipsis)
        if (ellipsisWidth >= maxWidth) return ""
        var start = text.length
        var acc = ellipsisWidth
        while (start > 0) {
            val prev = text.offsetByCodePoints(start, -1)
            val w = paint.measureText(text, prev, start)
            if (acc + w > maxWidth) break
            acc += w
            start = prev
        }
        return if (start >= text.length) ellipsis else ellipsis + text.substring(start)
    }

    /**
     * Draws text in muted gray with a crisp contrasting red strikethrough line across all API levels.
     */
    private class ColoredStrikethroughSpan(
        @ColorInt private val textColor: Int,
        @ColorInt private val lineColor: Int,
        private val lineWidthPx: Float,
    ) : ReplacementSpan() {

        private val strikePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            strokeWidth = lineWidthPx
            strokeCap = Paint.Cap.ROUND
        }

        override fun getSize(
            paint: Paint,
            text: CharSequence,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?,
        ): Int {
            fm?.let {
                val pfm = paint.fontMetricsInt
                it.ascent = pfm.ascent
                it.descent = pfm.descent
                it.top = pfm.top
                it.bottom = pfm.bottom
                it.leading = pfm.leading
            }
            return paint.measureText(text, start, end).roundToInt()
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint,
        ) {
            val previousColor = paint.color
            paint.color = textColor
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
            val width = paint.measureText(text, start, end)
            val fm = paint.fontMetrics
            val strikeY = y + (fm.ascent + fm.descent) * 0.42f
            canvas.drawLine(x, strikeY, x + width, strikeY, strikePaint)
            paint.color = previousColor
        }
    }
}
