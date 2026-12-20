package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Single-pass container for the empty-state clipboard preview chip.
 *
 * When centered inside a horizontal candidate strip alongside leading items (such as the
 * integrated shortcut entry button or inline autofill toggle), it sizes itself to the exact
 * remaining strip width in [onMeasure] and centers its child against the full strip center in
 * [onLayout] without negative translationX hacks or extra layout passes.
 */
class ClipboardPreviewContainerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private var centerInStrip: Boolean = false
    private var leadingOccupiedWidthPx: Int = 0
    private var minCenteredContentWidthPx: Int = 0
    private var activeCenteringLeadingWidthPx: Int = 0

    fun configureCenteredStripLayout(
        centerInStrip: Boolean,
        leadingOccupiedWidthPx: Int,
        minCenteredContentWidthPx: Int,
    ) {
        if (
            this.centerInStrip == centerInStrip &&
            this.leadingOccupiedWidthPx == leadingOccupiedWidthPx &&
            this.minCenteredContentWidthPx == minCenteredContentWidthPx
        ) {
            return
        }
        this.centerInStrip = centerInStrip
        this.leadingOccupiedWidthPx = leadingOccupiedWidthPx
        this.minCenteredContentWidthPx = minCenteredContentWidthPx
        if (!centerInStrip) {
            activeCenteringLeadingWidthPx = 0
        }
        requestLayout()
    }

    private fun isHorizontalStripParent(): Boolean {
        return when (val layoutManager = (parent as? RecyclerView)?.layoutManager) {
            null -> true
            is LinearLayoutManager -> layoutManager.orientation == LinearLayoutManager.HORIZONTAL
            else -> layoutManager.canScrollHorizontally() && !layoutManager.canScrollVertically()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!centerInStrip || !isHorizontalStripParent()) {
            activeCenteringLeadingWidthPx = 0
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }

        val specWidthPx = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            MeasureSpec.getSize(widthMeasureSpec)
        } else {
            0
        }
        val parentWidthPx = (parent as? View)?.let { parentView ->
            val measuredContent = parentView.measuredWidth - parentView.paddingLeft - parentView.paddingRight
            val laidOutContent = parentView.width - parentView.paddingLeft - parentView.paddingRight
            when {
                measuredContent > 0 -> measuredContent
                laidOutContent > 0 -> laidOutContent
                else -> 0
            }
        } ?: 0
        val stripContentWidthPx = if (specWidthPx > 0) specWidthPx else parentWidthPx

        val resolved = resolveCenteredClipboardPreviewLayout(
            stripContentWidthPx = stripContentWidthPx,
            leadingWidthPx = leadingOccupiedWidthPx,
            minContentWidthPx = minCenteredContentWidthPx,
        )
        activeCenteringLeadingWidthPx = resolved.centerAgainstLeadingWidthPx

        val targetWidthSpec = when {
            resolved.itemWidthPx > 0 ->
                MeasureSpec.makeMeasureSpec(resolved.itemWidthPx, MeasureSpec.EXACTLY)
            resolved.itemWidthPx == ViewGroup.LayoutParams.WRAP_CONTENT ->
                MeasureSpec.makeMeasureSpec(stripContentWidthPx.coerceAtLeast(0), MeasureSpec.AT_MOST)
            else -> widthMeasureSpec
        }
        super.onMeasure(targetWidthSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val leadingWidthPx = activeCenteringLeadingWidthPx
        if (!centerInStrip || leadingWidthPx <= 0) return

        val totalWidth = right - left
        val contentLeft = paddingLeft
        val contentRight = (totalWidth - paddingRight).coerceAtLeast(contentLeft)
        val contentWidth = (contentRight - contentLeft).coerceAtLeast(0)
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val childWidth = child.measuredWidth
            val childLeft = resolveCenteredClipboardPreviewChildLeft(
                contentLeft = contentLeft,
                contentWidth = contentWidth,
                leadingWidthPx = leadingWidthPx,
                childWidth = childWidth,
                isRtl = isRtl,
            )
            child.layout(childLeft, child.top, childLeft + childWidth, child.bottom)
        }
    }
}
