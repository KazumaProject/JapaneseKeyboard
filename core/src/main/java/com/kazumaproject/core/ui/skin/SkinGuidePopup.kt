package com.kazumaproject.core.ui.skin

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.widget.PopupWindow
import com.kazumaproject.core.domain.extensions.disableAnimations
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.util.TypedValue
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import kotlin.math.roundToInt

/**
 * Draw the guide in the anchor window's overlay when it fits. Guide and keyboard labels
 * then share a render transaction, without creating or retiring another surface.
 * The overlay never participates in input hit testing or keyboard layout measurement.
 */
class SkinGuidePopup(context: Context) : KeyboardFontAware {
    private val content = FrameLayout(context)
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    private val cells = listOf(PopupDirection.CENTER, PopupDirection.LEFT, PopupDirection.TOP,
        PopupDirection.RIGHT, PopupDirection.BOTTOM).associateWith { direction ->
        KeyWindowLayout(context).apply {
            skinGuide = true
            skinDirection = direction
            setPadding(0, 0, 0, 0)
            addView(TextView(context).apply { gravity = Gravity.CENTER; includeFontPadding = false },
                FrameLayout.LayoutParams(-1, -1))
            content.addView(this)
        }
    }
    private var owner: ViewGroup? = null
    private var overflowWindow: PopupWindow? = null
    private var skin: KeyboardSkin? = null
    private var animationGeneration = 0L
    val isShowing: Boolean get() = (owner != null && content.isAttachedToWindow) || overflowWindow?.isShowing == true

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        keyboardFontSnapshot = snapshot
        KeyboardFontApplicator.applyToTextViews(content, snapshot) { true }
    }

    fun show(
        anchor: View,
        skin: KeyboardSkin,
        labels: Map<PopupDirection, CharSequence>,
        textSizeSp: Float? = null,
        includeEmptyCenterConnector: Boolean = false,
        sizeScalePercent: Int = 100,
    ): View {
        val root = anchor.rootView as? ViewGroup ?: error("Keyboard must have a window root")
        cancelAnimation()
        removeImmediately()
        val viewport = SkinPopupViewport.bounds(anchor)
        var scale = sizeScalePercent.coerceIn(50, 200) / 100f
        if (scale > 1f && anchor.width > 0 && anchor.height > 0) {
            // Translation cannot fit an oversized cross. Limit enlargement using just
            // the occupied rows and columns, including a connector for sparse guides.
            val span = android.graphics.Rect()
            for (direction in PopupDirection.entries) {
                if (!labels[direction].isNullOrEmpty() ||
                    (direction == PopupDirection.CENTER && includeEmptyCenterConnector)
                ) {
                    span.union(SkinPopupGeometry.resolve(1, 1, direction, false).bounds)
                }
            }
            if (!span.isEmpty) {
                scale = minOf(
                    scale,
                    (viewport.width() / span.width()).toFloat() / anchor.width,
                    (viewport.height() / span.height()).toFloat() / anchor.height,
                )
            }
        }
        val width = (anchor.width * scale).roundToInt().coerceAtLeast(1)
        val height = (anchor.height * scale).roundToInt().coerceAtLeast(1)
        configure(width, height, skin, labels, textSizeSp, includeEmptyCenterConnector)
        skin.showPopup(content)
        val anchorPosition = IntArray(2)
        val rootPosition = IntArray(2)
        anchor.getLocationOnScreen(anchorPosition)
        root.getLocationOnScreen(rootPosition)
        val originLeft = anchorPosition[0] + (anchor.width - 3 * width) / 2
        val originTop = anchorPosition[1] + (anchor.height - 3 * height) / 2
        val visible = android.graphics.Rect()
        cells.values.filter { it.visibility == View.VISIBLE }.forEach { cell ->
            val params = cell.layoutParams as FrameLayout.LayoutParams
            visible.union(params.leftMargin, params.topMargin,
                params.leftMargin + width, params.topMargin + height)
        }
        visible.offset(originLeft, originTop)
        val fitted = SkinPopupViewport.fit(visible, viewport)
        val screenLeft = originLeft + fitted.left - visible.left
        val screenTop = originTop + fitted.top - visible.top
        val left = screenLeft - rootPosition[0]
        val top = screenTop - rootPosition[1]
        content.measure(
            View.MeasureSpec.makeMeasureSpec(3 * width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(3 * height, View.MeasureSpec.EXACTLY),
        )
        content.layout(left, top, left + 3 * width, top + 3 * height)
        val fitsRoot = cells.values.filter { it.visibility == View.VISIBLE }.all { cell ->
            left + cell.left >= 0 && top + cell.top >= 0 &&
                left + cell.right <= root.width && top + cell.bottom <= root.height
        }
        if (fitsRoot) {
            root.overlay.add(content)
            owner = root
        } else {
            // Floating/embedded keyboards can have a smaller window than their guide.
            // Preserve those overflow visuals instead of clipping them to that window.
            val popup = overflowWindow ?: PopupWindow(content, 0, 0, false).apply {
                isTouchable = false
                isClippingEnabled = false
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                elevation = 0f
                disableAnimations()
                inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            }.also { overflowWindow = it }
            popup.width = 3 * width
            popup.height = 3 * height
            if (SkinPopupPlacement.usesAnchoredWindow(anchor)) {
                SkinPopupWindowCompat.showInApplicationWindow(
                    popup,
                    anchor,
                    SkinPopupPlacement.applicationWindowView(anchor),
                    screenLeft,
                    screenTop,
                )
            } else {
                val position = SkinPopupWindowCompat.position(popup, anchor, screenLeft, screenTop)
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, position.x, position.y)
            }
        }
        animateIn()
        return content
    }

    internal fun configure(
        width: Int,
        height: Int,
        skin: KeyboardSkin,
        labels: Map<PopupDirection, CharSequence>,
        textSizeSp: Float? = null,
        includeEmptyCenterConnector: Boolean = false,
    ): View {
        check(width > 0 && height > 0)
        this.skin = skin
        val hasDirectionalCandidate = labels.any { (direction, text) ->
            direction != PopupDirection.CENTER && text.isNotEmpty()
        }
        cells.forEach { (direction, cell) ->
            cell.skinId = skin.id
            val label = cell.getChildAt(0) as TextView
            label.text = labels[direction] ?: ""
            skin.configurePopupText(label, false)
            KeyboardFontApplicator.apply(label, keyboardFontSnapshot)
            textSizeSp?.let { label.setTextSize(TypedValue.COMPLEX_UNIT_SP, it.coerceIn(8f, 48f)) }
            val emptyCenterConnector = includeEmptyCenterConnector &&
                hasDirectionalCandidate && direction == PopupDirection.CENTER && label.text.isEmpty()
            cell.visibility = if (label.text.isEmpty() && !emptyCenterConnector) {
                View.INVISIBLE
            } else {
                View.VISIBLE
            }
            val bounds = SkinPopupGeometry.resolve(width, height, direction, false).bounds
            cell.layoutParams = FrameLayout.LayoutParams(width, height).apply {
                leftMargin = bounds.left + width
                topMargin = bounds.top + height
            }
        }
        select(PopupDirection.CENTER)
        return content
    }

    fun select(direction: PopupDirection) {
        val palette = skin?.palette ?: return
        // Empty alternatives never gain a visible selection; the keyboard owns commit semantics.
        cells.forEach { (position, cell) ->
            val label = cell.getChildAt(0) as TextView
            val isEmptyCenterConnector = position == PopupDirection.CENTER && label.text.isEmpty() &&
                cell.visibility == View.VISIBLE
            cell.skinSelected = position == direction && !isEmptyCenterConnector
            (cell.getChildAt(0) as TextView).setTextColor(
                if (cell.skinSelected) palette.selectionText else palette.text)
        }
    }

    fun dismiss(
        animated: Boolean = false,
        animationDurationMillis: Long = EXIT_DURATION_MILLIS,
        onDismissComplete: (() -> Unit)? = null,
    ) {
        if (!animated || animationDurationMillis <= 0L || !isShowing) {
            cancelAnimation()
            removeImmediately()
            onDismissComplete?.invoke()
            return
        }

        cancelAnimation(restoreProperties = false)
        val generation = animationGeneration
        content.animate()
            .alpha(0f)
            .scaleX(.96f)
            .scaleY(.96f)
            .setDuration(animationDurationMillis)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                if (animationGeneration == generation) {
                    removeImmediately()
                    onDismissComplete?.invoke()
                }
            }
            .start()
    }

    private fun animateIn() {
        content.alpha = 0f
        content.scaleX = .94f
        content.scaleY = .94f
        val generation = ++animationGeneration
        content.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(ENTER_DURATION_MILLIS)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                if (animationGeneration == generation) {
                    content.alpha = 1f
                    content.scaleX = 1f
                    content.scaleY = 1f
                }
            }
            .start()
    }

    private fun cancelAnimation(restoreProperties: Boolean = true) {
        animationGeneration += 1
        content.animate().cancel()
        if (restoreProperties) {
            content.alpha = 1f
            content.scaleX = 1f
            content.scaleY = 1f
        }
    }

    private fun removeImmediately() {
        owner?.overlay?.remove(content)
        owner = null
        overflowWindow?.dismiss()
        skin?.clearPopup(content)
        skin = null
        content.alpha = 1f
        content.scaleX = 1f
        content.scaleY = 1f
    }

    private companion object {
        const val ENTER_DURATION_MILLIS = 95L
        const val EXIT_DURATION_MILLIS = 75L
    }
}
