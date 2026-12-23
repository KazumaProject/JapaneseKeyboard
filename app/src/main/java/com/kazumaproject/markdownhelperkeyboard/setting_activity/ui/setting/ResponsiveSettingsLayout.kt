package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.markdownhelperkeyboard.R
import kotlin.math.roundToInt

/**
 * Applies a centered adaptive maximum content width (default 680dp) on wide/landscape viewports
 * via symmetric horizontal padding while keeping scroll/touch areas edge-to-edge.
 *
 * Uses a stateless singleton listener with zero Fragment/Activity references so detached views never leak.
 */
internal object ResponsiveSettingsLayout {

    const val DEFAULT_MAX_WIDTH_DP = 680

    private data class BaseHorizontalPadding(
        val left: Int,
        val right: Int,
        val maxWidthDp: Int,
    )

    private object MaxWidthLayoutChangeListener : View.OnLayoutChangeListener {
        override fun onLayoutChange(
            view: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
        ) {
            val width = right - left
            if (width <= 0) return
            if (width == oldRight - oldLeft && hasExpectedPadding(view, width)) {
                return
            }
            if (!hasExpectedPadding(view, width)) {
                syncHorizontalPadding(view, width)
                if (view.isAttachedToWindow && view.isInLayout) {
                    view.post { view.requestLayout() }
                }
            }
        }
    }

    fun computeHorizontalSideInsetPx(
        availableWidthPx: Int,
        maxWidthPx: Int,
    ): Int {
        if (availableWidthPx <= 0 || maxWidthPx <= 0 || availableWidthPx <= maxWidthPx) {
            return 0
        }
        return ((availableWidthPx - maxWidthPx) / 2).coerceAtLeast(0)
    }

    fun applyCenteredMaxWidth(
        target: View,
        maxWidthDp: Int = DEFAULT_MAX_WIDTH_DP,
    ) {
        val existingBase = target.getTag(R.id.responsive_settings_base_padding_tag) as? BaseHorizontalPadding
        val base = existingBase?.copy(maxWidthDp = maxWidthDp)
            ?: BaseHorizontalPadding(
                left = target.paddingLeft,
                right = target.paddingRight,
                maxWidthDp = maxWidthDp,
            )
        target.setTag(R.id.responsive_settings_base_padding_tag, base)

        if (target is RecyclerView || target is ScrollView || target is NestedScrollView) {
            (target as ViewGroup).clipToPadding = false
        }

        val registered = target.getTag(R.id.responsive_settings_layout_listener_tag) == true
        if (!registered) {
            target.addOnLayoutChangeListener(MaxWidthLayoutChangeListener)
            target.setTag(R.id.responsive_settings_layout_listener_tag, true)
        }

        if (target.width > 0) {
            syncHorizontalPadding(target, target.width)
        }
    }

    fun detach(target: View?) {
        if (target == null) return
        target.removeOnLayoutChangeListener(MaxWidthLayoutChangeListener)
        target.setTag(R.id.responsive_settings_layout_listener_tag, null)
    }

    private fun hasExpectedPadding(view: View, availableWidthPx: Int): Boolean {
        val base = view.getTag(R.id.responsive_settings_base_padding_tag) as? BaseHorizontalPadding
            ?: return true
        val maxWidthPx = (base.maxWidthDp * view.resources.displayMetrics.density).roundToInt()
        val inset = computeHorizontalSideInsetPx(availableWidthPx, maxWidthPx)
        return view.paddingLeft == base.left + inset && view.paddingRight == base.right + inset
    }

    private fun syncHorizontalPadding(view: View, availableWidthPx: Int) {
        val base = view.getTag(R.id.responsive_settings_base_padding_tag) as? BaseHorizontalPadding
            ?: return
        val maxWidthPx = (base.maxWidthDp * view.resources.displayMetrics.density).roundToInt()
        val inset = computeHorizontalSideInsetPx(availableWidthPx, maxWidthPx)
        val expectedLeft = base.left + inset
        val expectedRight = base.right + inset
        if (view.paddingLeft != expectedLeft || view.paddingRight != expectedRight) {
            view.setPadding(expectedLeft, view.paddingTop, expectedRight, view.paddingBottom)
        }
    }
}
