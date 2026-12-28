package com.kazumaproject.core.ui.delete_scrubber

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.annotation.VisibleForTesting
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Coordinates lifecycle, animation, row-geometry discovery, sibling fade, and edge auto-scroll
 * for the delete-key long-press scrubber overlay drawn inside a keyboard ViewGroup's `dispatchDraw`.
 *
 * Uses [WeakReference] for the host ViewGroup and faded sibling views so detached views can never
 * be retained past their lifecycle.
 */
class DeleteScrubberOverlayController(
    context: Context,
    private val drawer: DeleteScrubberTrackDrawer = DeleteScrubberTrackDrawer(context),
) {
    private val density = context.resources.displayMetrics.density
    private val defaultStepPx = DeleteScrubberMath.DEFAULT_STEP_DP * density
    private val minEdgeThresholdPx = DeleteScrubberMath.MIN_EDGE_THRESHOLD_DP * density
    private val tempRect = Rect()

    var listener: DeleteScrubberListener? = null

    private var hostRef: WeakReference<ViewGroup>? = null
    private var fadedSiblings: List<Pair<WeakReference<View>, Float>> = emptyList()

    private val fullTrackRect = RectF()
    private val deleteKeyRect = RectF()
    private var themeColors: DeleteScrubberThemeColors =
        DeleteScrubberThemeColors.resolveDefault(context, isDark = false)

    private var anchorSide: DeleteScrubberAnchorSide = DeleteScrubberAnchorSide.RIGHT
    private var anchorPointerX: Float = 0f
    private var lastPointerX: Float = 0f
    private var thumbWidthPx: Float = 56f * density
    private var thumbLeftPx: Float = 0f
    private var stepPx: Float = defaultStepPx
    private var maxDeletableCount: Int = 0
    private var currentDeleteCount: Int = 0
    private var expandProgress: Float = 0f
    private var tickScrollOffsetPx: Float = 0f
    private var detentScale: Float = 1f
    private var autoScrollActive: Boolean = false
    private var autoScrollAccumulatedSteps: Int = 0
    private var pullbackPeakCount: Int = 0
    private var pullbackPeakDragPx: Float = 0f

    private var active: Boolean = false
    private var collapsing: Boolean = false

    private var expandAnimator: ValueAnimator? = null
    private var detentAnimator: ValueAnimator? = null
    private var autoScrollScheduled: Boolean = false

    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            autoScrollScheduled = false
            if (!active) {
                autoScrollActive = false
                return
            }
            val host = hostRef?.get() ?: run {
                cancel(notifyListener = true)
                return
            }
            val edgePx = max(minEdgeThresholdPx, fullTrackRect.width() * DeleteScrubberMath.EDGE_AUTO_SCROLL_FRACTION)
            val stillInEdge = DeleteScrubberMath.isInAutoScrollEdge(
                pointerX = lastPointerX,
                trackLeft = fullTrackRect.left,
                trackRight = fullTrackRect.right,
                anchorSide = anchorSide,
                edgeThresholdPx = edgePx,
            )
            if (!stillInEdge || currentDeleteCount >= maxDeletableCount) {
                autoScrollActive = false
                host.invalidate()
                return
            }
            autoScrollAccumulatedSteps += 1
            val nextCount = (currentDeleteCount + 1).coerceAtMost(maxDeletableCount)
            if (nextCount != currentDeleteCount) {
                currentDeleteCount = nextCount
                tickScrollOffsetPx += stepPx * 0.85f
                triggerDetentPulse()
                listener?.onDeleteScrubberUpdate(currentDeleteCount)
                listener?.onDeleteScrubberTick()
            }
            host.invalidate()
            if (currentDeleteCount < maxDeletableCount) {
                autoScrollScheduled = true
                host.postDelayed(this, DeleteScrubberMath.AUTO_SCROLL_INTERVAL_MS)
            } else {
                autoScrollActive = false
            }
        }
    }

    /** True while the user is actively holding/dragging in scrubber mode. */
    val isActive: Boolean
        get() = active

    /** True while the scrubber overlay needs to be drawn (active or collapsing). */
    val isRendering: Boolean
        get() = active || collapsing

    val deleteCount: Int
        get() = currentDeleteCount

    /**
     * Starts a scrubber session anchored on [deleteKeyView] inside [host].
     *
     * Returns `false` if geometry cannot be resolved or the session could not start.
     */
    fun start(
        host: ViewGroup,
        deleteKeyView: View,
        siblingCandidates: List<View>,
        initialPointerX: Float,
        colors: DeleteScrubberThemeColors,
    ): Boolean {
        if (host.width <= 0 || host.height <= 0) return false
        if (!readRectInHost(host, deleteKeyView, deleteKeyRect)) return false
        if (deleteKeyRect.width() <= 0f || deleteKeyRect.height() <= 0f) return false

        // Clean up any leftover collapse animation before starting a new session.
        cancelAnimators()
        stopAutoScroll()
        restoreSiblingAlphas()

        val startInfo = listener?.onDeleteScrubberStart() ?: return false
        hostRef = WeakReference(host)
        themeColors = colors
        anchorSide = DeleteScrubberMath.resolveAnchorSide(deleteKeyRect.centerX(), host.width.toFloat())

        // Discover row bounds and sibling views sharing the same horizontal row as deleteKeyView.
        val hostLeft = host.paddingLeft.toFloat()
        val hostRight = (host.width - host.paddingRight).toFloat().coerceAtLeast(hostLeft)
        val hostTop = host.paddingTop.toFloat()
        val hostBottom = (host.height - host.paddingBottom).toFloat().coerceAtLeast(hostTop)
        val rowCenterY = deleteKeyRect.centerY()
        val rowTolerance = deleteKeyRect.height() * 0.55f
        var rowLeft = deleteKeyRect.left
        var rowRight = deleteKeyRect.right
        var rowTop = deleteKeyRect.top
        var rowBottom = deleteKeyRect.bottom
        val siblings = ArrayList<Pair<WeakReference<View>, Float>>()

        for (candidate in siblingCandidates) {
            if (candidate === deleteKeyView) continue
            if (!isVisibleWithinHost(candidate, host)) continue
            if (!readRectInHost(host, candidate, tempRect)) continue
            if (tempRect.width() <= 0 || tempRect.height() <= 0) continue
            // Ignore sentinel/off-screen views laid out outside the keyboard host bounds.
            if (tempRect.right <= hostLeft || tempRect.left >= hostRight) continue
            if (tempRect.left < hostLeft - deleteKeyRect.width() ||
                tempRect.right > hostRight + deleteKeyRect.width()
            ) continue
            val candidateCenterY = tempRect.exactCenterY()
            if (abs(candidateCenterY - rowCenterY) <= rowTolerance) {
                rowLeft = min(rowLeft, tempRect.left.toFloat())
                rowRight = max(rowRight, tempRect.right.toFloat())
                rowTop = min(rowTop, tempRect.top.toFloat())
                rowBottom = max(rowBottom, tempRect.bottom.toFloat())
                siblings.add(WeakReference(candidate) to candidate.alpha)
            }
        }

        // Fall back to full host horizontal padding if row has few visible siblings.
        if (rowRight - rowLeft <= deleteKeyRect.width() * 1.5f) {
            rowLeft = hostLeft
            rowRight = hostRight
        }

        rowLeft = rowLeft.coerceIn(hostLeft, hostRight)
        rowRight = rowRight.coerceIn(rowLeft, hostRight)
        rowTop = rowTop.coerceIn(hostTop, hostBottom)
        rowBottom = rowBottom.coerceIn(rowTop, hostBottom)
        fullTrackRect.set(rowLeft, rowTop, rowRight, rowBottom)
        fadedSiblings = siblings

        thumbWidthPx = deleteKeyRect.width().coerceIn(44f * density, 76f * density)
        anchorPointerX = when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT ->
                min(initialPointerX, fullTrackRect.right - thumbWidthPx * 0.5f)
                    .coerceIn(fullTrackRect.left, fullTrackRect.right)
            DeleteScrubberAnchorSide.LEFT ->
                max(initialPointerX, fullTrackRect.left + thumbWidthPx * 0.5f)
                    .coerceIn(fullTrackRect.left, fullTrackRect.right)
        }
        lastPointerX = initialPointerX
        thumbLeftPx = DeleteScrubberMath.computeThumbLeft(
            pointerX = anchorPointerX,
            trackLeft = fullTrackRect.left,
            trackRight = fullTrackRect.right,
            thumbWidth = thumbWidthPx,
        )

        val travelPx = max(0f, fullTrackRect.width() - thumbWidthPx)
        stepPx = DeleteScrubberMath.resolveStepPx(
            availableTravelPx = travelPx,
            requestedStepPx = startInfo.unitStepPx,
            defaultStepPx = defaultStepPx,
        )
        maxDeletableCount = startInfo.maxDeletableCount.coerceAtLeast(0)
        currentDeleteCount = 0
        autoScrollAccumulatedSteps = 0
        pullbackPeakCount = 0
        pullbackPeakDragPx = 0f
        tickScrollOffsetPx = 0f
        detentScale = 1f
        autoScrollActive = false
        active = true
        collapsing = false

        animateExpand(from = 0f, to = 1f, durationMs = 175L, isCollapsing = false)
        host.invalidate()
        return true
    }

    /**
     * Updates the maximum deletable count once an async text snapshot completes,
     * immediately applying any drag delta the user already made.
     */
    fun updateMaxDeletableCount(maxCount: Int) {
        if (!active) return
        maxDeletableCount = maxCount.coerceAtLeast(0)
        recomputeCountAndNotify(lastPointerX)
    }

    /** Updates thumb position and pending deletion count for a drag event in host coordinates. */
    fun onPointerMove(pointerX: Float) {
        if (!active) return
        lastPointerX = pointerX
        thumbLeftPx = DeleteScrubberMath.computeThumbLeft(
            pointerX = pointerX,
            trackLeft = fullTrackRect.left,
            trackRight = fullTrackRect.right,
            thumbWidth = thumbWidthPx,
        )

        val edgePx = max(minEdgeThresholdPx, fullTrackRect.width() * DeleteScrubberMath.EDGE_AUTO_SCROLL_FRACTION)
        val inEdge = DeleteScrubberMath.isInAutoScrollEdge(
            pointerX = pointerX,
            trackLeft = fullTrackRect.left,
            trackRight = fullTrackRect.right,
            anchorSide = anchorSide,
            edgeThresholdPx = edgePx,
        )

        if (!inEdge) {
            if (autoScrollActive) {
                stopAutoScroll()
            }
            if (autoScrollAccumulatedSteps > 0 && pullbackPeakCount == 0 && currentDeleteCount > 0) {
                val dragPx = currentDragPx(pointerX)
                if (dragPx > 0f) {
                    pullbackPeakCount = currentDeleteCount
                    pullbackPeakDragPx = dragPx
                } else {
                    autoScrollAccumulatedSteps = 0
                }
            }
        } else {
            pullbackPeakCount = 0
            pullbackPeakDragPx = 0f
        }

        recomputeCountAndNotify(pointerX)

        if (inEdge && currentDeleteCount < maxDeletableCount && !autoScrollScheduled) {
            val host = hostRef?.get()
            if (host != null) {
                autoScrollActive = true
                autoScrollScheduled = true
                host.postDelayed(autoScrollRunnable, DeleteScrubberMath.AUTO_SCROLL_INTERVAL_MS)
            }
        } else if (!inEdge) {
            autoScrollActive = false
        }

        hostRef?.get()?.invalidate()
    }

    /** Called only for the pointer that owns this scrubber. */
    fun onPointerUp(event: MotionEvent) {
        if (!active) return
        // Palm rejection can cancel just one pointer while another finger stays down.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            event.flags and MotionEvent.FLAG_CANCELED != 0
        ) {
            cancel()
            return
        }
        stopAutoScroll()
        val finalCount = currentDeleteCount
        active = false
        currentDeleteCount = 0
        autoScrollAccumulatedSteps = 0
        pullbackPeakCount = 0
        pullbackPeakDragPx = 0f
        listener?.onDeleteScrubberCommit(finalCount)
        if (expandProgress > 0.01f && hostRef?.get() != null) {
            collapsing = true
            animateExpand(from = expandProgress, to = 0f, durationMs = 175L, isCollapsing = true)
        } else {
            finishCollapseAndReset()
        }
    }

    /** Immediately cancels the session, restores sibling view alphas, and stops all animators/callbacks. */
    fun cancel(notifyListener: Boolean = true) {
        val wasActive = active
        stopAutoScroll()
        cancelAnimators()
        active = false
        collapsing = false
        currentDeleteCount = 0
        autoScrollAccumulatedSteps = 0
        pullbackPeakCount = 0
        pullbackPeakDragPx = 0f
        expandProgress = 0f
        detentScale = 1f
        restoreSiblingAlphas()
        val host = hostRef?.get()
        hostRef = null
        host?.invalidate()
        if (wasActive && notifyListener) {
            listener?.onDeleteScrubberCancel()
        }
    }

    /** Clears transient state and view references on detach/hide while keeping the service-owned listener. */
    fun release() {
        cancel(notifyListener = true)
    }

    /** Clears both transient state and the registered listener. */
    fun clearListener() {
        listener = null
        cancel(notifyListener = false)
    }

    /** Draws the active or collapsing scrubber track onto the host ViewGroup's canvas. */
    fun draw(canvas: Canvas) {
        if (!active && !collapsing) return
        drawer.draw(
            canvas = canvas,
            state = DeleteScrubberDrawState(
                fullTrackRect = fullTrackRect,
                deleteKeyRect = deleteKeyRect,
                expandProgress = expandProgress,
                thumbLeftPx = thumbLeftPx,
                thumbWidthPx = thumbWidthPx,
                anchorSide = anchorSide,
                tickScrollOffsetPx = tickScrollOffsetPx,
                detentScale = detentScale,
                autoScrollActive = autoScrollActive,
            ),
            colors = themeColors,
        )
    }

    private fun currentDragPx(pointerX: Float): Float {
        return when (anchorSide) {
            DeleteScrubberAnchorSide.RIGHT -> anchorPointerX - pointerX
            DeleteScrubberAnchorSide.LEFT -> pointerX - anchorPointerX
        }.coerceAtLeast(0f)
    }

    private fun recomputeCountAndNotify(pointerX: Float) {
        val nextCount = if (pullbackPeakCount > 0 && pullbackPeakDragPx > 0f) {
            val dragPx = currentDragPx(pointerX)
            val scaled = ((dragPx / pullbackPeakDragPx) * pullbackPeakCount).roundToInt()
                .coerceIn(0, maxDeletableCount)
            if (scaled == 0) {
                autoScrollAccumulatedSteps = 0
                pullbackPeakCount = 0
                pullbackPeakDragPx = 0f
            }
            scaled
        } else {
            val baseCount = DeleteScrubberMath.computeTargetCount(
                pointerX = pointerX,
                anchorX = anchorPointerX,
                anchorSide = anchorSide,
                stepPx = stepPx,
                maxCount = maxDeletableCount,
            )
            (baseCount + autoScrollAccumulatedSteps).coerceIn(0, maxDeletableCount)
        }
        if (nextCount != currentDeleteCount) {
            currentDeleteCount = nextCount
            triggerDetentPulse()
            listener?.onDeleteScrubberUpdate(currentDeleteCount)
            listener?.onDeleteScrubberTick()
        }
    }

    private fun animateExpand(from: Float, to: Float, durationMs: Long, isCollapsing: Boolean) {
        expandAnimator?.cancel()
        expandAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            interpolator = if (isCollapsing) AccelerateInterpolator() else DecelerateInterpolator()
            addUpdateListener { anim ->
                expandProgress = anim.animatedValue as Float
                applySiblingAlpha(1f - expandProgress)
                hostRef?.get()?.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (isCollapsing && !cancelled) {
                        finishCollapseAndReset()
                    }
                    if (expandAnimator === animation) {
                        expandAnimator = null
                    }
                }
            })
            start()
        }
    }

    private fun triggerDetentPulse() {
        detentAnimator?.cancel()
        detentAnimator = ValueAnimator.ofFloat(1.07f, 1.0f).apply {
            duration = 95L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                detentScale = anim.animatedValue as Float
                hostRef?.get()?.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    detentScale = 1f
                    if (detentAnimator === animation) {
                        detentAnimator = null
                    }
                }
            })
            start()
        }
    }

    private fun finishCollapseAndReset() {
        collapsing = false
        expandProgress = 0f
        detentScale = 1f
        restoreSiblingAlphas()
        val host = hostRef?.get()
        hostRef = null
        host?.invalidate()
    }

    private fun stopAutoScroll() {
        autoScrollActive = false
        if (autoScrollScheduled) {
            hostRef?.get()?.removeCallbacks(autoScrollRunnable)
            autoScrollScheduled = false
        }
    }

    private fun cancelAnimators() {
        expandAnimator?.cancel()
        expandAnimator = null
        detentAnimator?.cancel()
        detentAnimator = null
    }

    private fun applySiblingAlpha(alphaFactor: Float) {
        val factor = alphaFactor.coerceIn(0f, 1f)
        for ((ref, originalAlpha) in fadedSiblings) {
            ref.get()?.alpha = originalAlpha * factor
        }
    }

    private fun restoreSiblingAlphas() {
        val siblings = fadedSiblings
        fadedSiblings = emptyList()
        for ((ref, originalAlpha) in siblings) {
            ref.get()?.alpha = originalAlpha
        }
    }

    private fun isVisibleWithinHost(view: View, host: ViewGroup): Boolean {
        var current: View? = view
        while (current != null && current !== host) {
            if (current.visibility != View.VISIBLE) return false
            current = current.parent as? View
        }
        return current === host
    }

    private fun readRectInHost(host: ViewGroup, view: View, outRect: RectF): Boolean {
        return runCatching {
            tempRect.set(0, 0, view.width, view.height)
            host.offsetDescendantRectToMyCoords(view, tempRect)
            outRect.set(tempRect)
            true
        }.getOrDefault(false)
    }

    private fun readRectInHost(host: ViewGroup, view: View, outRect: Rect): Boolean {
        return runCatching {
            outRect.set(0, 0, view.width, view.height)
            host.offsetDescendantRectToMyCoords(view, outRect)
            true
        }.getOrDefault(false)
    }

    @VisibleForTesting
    internal fun hasPendingAutoScrollForTest(): Boolean = autoScrollScheduled

    @VisibleForTesting
    internal fun hasActiveAnimatorForTest(): Boolean =
        expandAnimator?.isRunning == true || detentAnimator?.isRunning == true

    @VisibleForTesting
    internal fun trackedSiblingCountForTest(): Int = fadedSiblings.size

    @VisibleForTesting
    internal fun hasHostRefForTest(): Boolean = hostRef?.get() != null
}
