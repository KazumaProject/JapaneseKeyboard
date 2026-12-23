package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

internal data class ImeWindowSafeInsets(
    val left: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    val horizontalTotal: Int
        get() = left + right
}

internal data class ImeHorizontalLayoutBounds(
    val containerOuterWidthPx: Int,
    val safeHorizontalWidthPx: Int,
    val effectiveLeftMarginPx: Int,
    val effectiveRightMarginPx: Int,
    val availableWidthPx: Int,
    val desiredWidthPx: Int,
    val finalKeyboardWidth: Int,
)

internal object ImeWindowSafeInsetsPolicy {

    private const val ROUNDED_OUTLINE_CANDIDATE_HORIZONTAL_PADDING_DP = 6f

    fun normalizeInsets(
        supportsNavbarExtension: Boolean,
        rawLeft: Int,
        rawRight: Int,
        rawBottom: Int,
    ): ImeWindowSafeInsets {
        if (!supportsNavbarExtension) return ImeWindowSafeInsets()
        return ImeWindowSafeInsets(
            left = rawLeft.coerceAtLeast(0),
            right = rawRight.coerceAtLeast(0),
            bottom = rawBottom.coerceAtLeast(0),
        )
    }

    fun resolveContainerOuterWidthPx(
        containerWidthPx: Int?,
        decorWidthPx: Int?,
        displayMetricsWidthPx: Int,
    ): Int {
        return containerWidthPx?.takeIf { it > 0 }
            ?: decorWidthPx?.takeIf { it > 0 }
            ?: displayMetricsWidthPx.coerceAtLeast(1)
    }

    fun resolveSafeHorizontalWidthPx(
        containerOuterWidthPx: Int,
        insets: ImeWindowSafeInsets,
    ): Int {
        val left = insets.left.coerceAtLeast(0)
        val right = insets.right.coerceAtLeast(0)
        return (containerOuterWidthPx.coerceAtLeast(1) - left - right).coerceAtLeast(1)
    }

    fun resolveHorizontalBounds(
        containerOuterWidthPx: Int,
        insets: ImeWindowSafeInsets,
        widthPercent: Int,
        userStartMarginPx: Int,
        userEndMarginPx: Int,
        layoutDirection: Int = View.LAYOUT_DIRECTION_LTR,
        forceExplicitWidth: Boolean = false,
    ): ImeHorizontalLayoutBounds {
        val outerWidth = containerOuterWidthPx.coerceAtLeast(1)
        val safeLeft = insets.left.coerceAtLeast(0)
        val safeRight = insets.right.coerceAtLeast(0)
        val safeHorizontalWidth = resolveSafeHorizontalWidthPx(
            containerOuterWidthPx = outerWidth,
            insets = ImeWindowSafeInsets(left = safeLeft, right = safeRight, bottom = insets.bottom),
        )
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val requestedUserLeft = (if (isRtl) userEndMarginPx else userStartMarginPx).coerceAtLeast(0)
        val requestedUserRight = (if (isRtl) userStartMarginPx else userEndMarginPx).coerceAtLeast(0)

        // Ensure user margins never consume the entire safe width or push content to negative X.
        val maxTotalUserMargin = (safeHorizontalWidth - 1).coerceAtLeast(0)
        val clampedUserLeft = requestedUserLeft.coerceAtMost(maxTotalUserMargin)
        val clampedUserRight = requestedUserRight.coerceAtMost(
            (maxTotalUserMargin - clampedUserLeft).coerceAtLeast(0)
        )

        val effectiveLeftMargin = safeLeft + clampedUserLeft
        val effectiveRightMargin = safeRight + clampedUserRight
        val availableWidth = (outerWidth - effectiveLeftMargin - effectiveRightMargin).coerceAtLeast(1)

        val normalizedPercent = widthPercent.coerceIn(1, 100)
        val rawConfiguredWidth = if (normalizedPercent >= 100) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ((safeHorizontalWidth * (normalizedPercent / 100f)).toInt())
                .coerceIn(1, availableWidth)
        }

        val desiredWidth = if (rawConfiguredWidth == ViewGroup.LayoutParams.MATCH_PARENT) {
            availableWidth
        } else {
            rawConfiguredWidth.coerceIn(1, availableWidth)
        }

        val finalKeyboardWidth = if (forceExplicitWidth) {
            desiredWidth
        } else {
            rawConfiguredWidth
        }

        return ImeHorizontalLayoutBounds(
            containerOuterWidthPx = outerWidth,
            safeHorizontalWidthPx = safeHorizontalWidth,
            effectiveLeftMarginPx = effectiveLeftMargin,
            effectiveRightMarginPx = effectiveRightMargin,
            availableWidthPx = availableWidth,
            desiredWidthPx = desiredWidth,
            finalKeyboardWidth = finalKeyboardWidth,
        )
    }

    fun resolveRoundedOutlineCandidateHorizontalPaddingPx(
        clipToOutline: Boolean,
        floatingCandidateSurfaceActive: Boolean,
        geometrySideAttached: Boolean,
        density: Float,
    ): Int {
        if (!clipToOutline || floatingCandidateSurfaceActive || geometrySideAttached) {
            return 0
        }
        return (ROUNDED_OUTLINE_CANDIDATE_HORIZONTAL_PADDING_DP * density.coerceAtLeast(0f))
            .roundToInt()
            .coerceAtLeast(0)
    }
}

internal object RequestApplyInsetsOnAttachListener : View.OnAttachStateChangeListener {
    override fun onViewAttachedToWindow(v: View) {
        v.removeOnAttachStateChangeListener(this)
        androidx.core.view.ViewCompat.requestApplyInsets(v)
    }

    override fun onViewDetachedFromWindow(v: View) = Unit
}

