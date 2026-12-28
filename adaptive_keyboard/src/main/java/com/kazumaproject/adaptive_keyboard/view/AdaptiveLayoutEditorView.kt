package com.kazumaproject.adaptive_keyboard.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.core.domain.state.InputMode
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Interactive manual layout editor View:
 * - Tap a key to select it (highlights key & shows rotated 4-way flick sub-labels on 12-key)
 * - Drag a key freely to reshape surrounding organic Voronoi cells in real time
 * - Optionally swap positions when dropping a key onto another key
 */
@SuppressLint("ClickableViewAccessibility")
class AdaptiveLayoutEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val renderer = AdaptiveKeyboardRenderer(context)
    var keyAppearance = AdaptiveKeyAppearance()
        set(value) {
            field = value
            invalidate()
        }
    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val badgeRect = RectF()

    private var profile: AdaptiveProfile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
    private var settings: AdaptiveSettings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY)
    private var theme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context)

    var selectedKeyId: String = "na"
        private set

    var swapOnDropEnabled: Boolean = true
    var swapHintText: String = "Drop to swap"

    var onKeySelected: ((AdaptiveKeySpec) -> Unit)? = null
    var onProfileChanged: ((AdaptiveProfile) -> Unit)? = null

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var startX: Float = 0f
    private var startY: Float = 0f
    private var origNormX: Float = 0f
    private var origNormY: Float = 0f
    private var splitKeyOffsetX = 0f
    private var dragging: Boolean = false
    private var swapTargetId: String? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun bind(
        profile: AdaptiveProfile,
        settings: AdaptiveSettings,
        theme: AdaptiveRenderTheme = AdaptiveSkinBridge.resolve(context),
    ) {
        this.profile = profile.sanitized()
        this.settings = settings.sanitized()
        this.theme = theme
        if (this.profile.keyById(selectedKeyId) == null) {
            selectedKeyId = if (profile.layoutKind == AdaptiveLayoutKind.TENKEY) "na" else "f"
        }
        renderer.invalidateCache()
        invalidate()
        this.profile.keyById(selectedKeyId)?.let { onKeySelected?.invoke(it) }
    }

    fun currentProfile(): AdaptiveProfile = profile

    fun updateSelectedKey(transform: (AdaptiveKeySpec) -> AdaptiveKeySpec) {
        val nextKeys = profile.keys.map { k ->
            if (k.id == selectedKeyId) transform(k).sanitized() else k
        }
        profile = profile.copy(keys = nextKeys, updatedAtEpochMs = System.currentTimeMillis()).sanitized()
        renderer.invalidateCache()
        invalidate()
        onProfileChanged?.invoke(profile)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val hit = AdaptiveHitTest.resolve(
                    px = event.x,
                    py = event.y,
                    keys = keyAppearance.previewKeys(profile),
                    widthPx = width,
                    heightPx = height,
                    layoutKind = profile.layoutKind,
                    functionKeyGuardEnabled = false,
                ) ?: return false

                // Either half of the two-state side key moves its shared, persisted anchor.
                val anchor = if (hit.key.id == AdaptivePresets.KEY_ID_NUMBER) {
                    profile.keyById(AdaptivePresets.KEY_ID_SYM)
                } else profile.keyById(hit.key.id)
                if (anchor == null) return false
                activePointerId = event.getPointerId(0)
                selectedKeyId = anchor.id
                startX = event.x
                startY = event.y
                origNormX = anchor.x
                origNormY = anchor.y
                splitKeyOffsetX = hit.key.x - anchor.x
                dragging = false
                swapTargetId = null

                onKeySelected?.invoke(anchor)
                renderer.invalidateCache()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!dragging && hypot(x - startX, y - startY) > 6f * resources.displayMetrics.density) {
                    dragging = true
                }
                if (dragging) {
                    val nx = dragX(x)
                    val ny = dragY(y)
                    swapTargetId = if (swapOnDropEnabled) findSwapTarget(nx, ny) else null

                    val nextKeys = profile.keys.map { k ->
                        if (k.id == selectedKeyId) k.copy(x = nx, y = ny).sanitized() else k
                    }
                    profile = profile.copy(keys = nextKeys)
                    renderer.invalidateCache()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                val targetSwap = swapTargetId.takeIf { swapOnDropEnabled }
                swapTargetId = null
                val wasDragging = dragging
                dragging = false

                if (wasDragging) {
                    // Manual edits redefine the reference position for both rendering and
                    // bounded adaptation. Keep the original anchors untouched until release.
                    val target = targetSwap?.let(profile::keyById)
                    val moved = profile.keys.map { key ->
                        when (key.id) {
                            selectedKeyId -> if (swapOnDropEnabled) {
                                key.placedAt(target?.x ?: key.x, target?.y ?: key.y)
                            } else {
                                // The release can land beyond the last MOVE event.
                                key.placedAt(dragX(event.x), dragY(event.y))
                            }
                            targetSwap -> key.placedAt(origNormX, origNormY)
                            else -> key
                        }
                    }
                    profile = profile.copy(keys = moved, updatedAtEpochMs = System.currentTimeMillis())
                    onProfileChanged?.invoke(profile)
                    profile.keyById(selectedKeyId)?.let { onKeySelected?.invoke(it) }
                }
                renderer.invalidateCache()
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                swapTargetId = null
                if (dragging) {
                    dragging = false
                    val reverted = profile.keys.map { k ->
                        if (k.id == selectedKeyId) k.copy(x = origNormX, y = origNormY).sanitized() else k
                    }
                    profile = profile.copy(keys = reverted)
                }
                renderer.invalidateCache()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dragX(x: Float) = (x / width - splitKeyOffsetX).coerceIn(0.05f, 0.95f)
    private fun dragY(y: Float) = (y / height).coerceIn(0.07f, 0.93f)

    private fun findSwapTarget(nx: Float, ny: Float): String? {
        val tenKey = profile.layoutKind == AdaptiveLayoutKind.TENKEY
        val split = tenKey && !keyAppearance.useThreeStateKeyboard
        var bestDist = (if (tenKey) 28f else 20f) * resources.displayMetrics.density
        var bestSwap: String? = null
        for (other in profile.keys) {
            if (other.id == selectedKeyId) continue
            // Either side of a swap can be the number/symbol pair. Measure
            // from the span between its visible centers, then swap the anchor.
            val dx = abs(other.x - nx)
            val gap = if (split && (selectedKeyId == AdaptivePresets.KEY_ID_SYM || other.id == AdaptivePresets.KEY_ID_SYM)) {
                (dx - AdaptivePresets.TWO_STATE_KEY_OFFSET_X).coerceAtLeast(0f)
            } else dx
            val d = hypot(gap * width, (other.y - ny) * height)
            if (d < bestDist) {
                bestDist = d
                bestSwap = other.id
            }
        }
        return bestSwap
    }

    private fun AdaptiveKeySpec.placedAt(x: Float, y: Float) =
        copy(baseX = x, baseY = y, x = x, y = y).sanitized()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density

        renderer.drawKeyboard(
            canvas = canvas,
            widthPx = width,
            heightPx = height,
            density = density,
            keys = keyAppearance.previewKeys(profile),
            layoutKind = profile.layoutKind,
            settings = settings,
            theme = theme,
            appearance = keyAppearance,
            labelResolver = { keyAppearance.previewLabel(context, profile.layoutKind, it) },
            subLabelsResolver = { key ->
                val entry = AdaptivePresets.tenkeyFlickMap(InputMode.ModeJapanese)[key.id] ?: return@drawKeyboard null
                buildMap {
                    entry.left?.let { put(AdaptiveFlickDirection.LEFT, it) }
                    entry.top?.let { put(AdaptiveFlickDirection.TOP, it) }
                    entry.right?.let { put(AdaptiveFlickDirection.RIGHT, it) }
                    entry.bottom?.let { put(AdaptiveFlickDirection.BOTTOM, it) }
                }
            },
            selectedKeyId = selectedKeyId,
            swapTargetKeyId = swapTargetId,
            isInteractingFast = dragging,
            forceFullVisual = true,
            showFlickAxesOverlay = true,
        )

        // Draw "Drop to swap" hint badge over swap target
        val swapKey = swapTargetId?.let { profile.keyById(it) }
        if (swapKey != null) {
            badgeText.color = theme.selectedTextColor
            badgeText.textSize = 11f * density
            badgeText.typeface = theme.typeface
            val bw = (badgeText.measureText(swapHintText) + 22f * density).coerceAtLeast(88f * density)
            val bh = 24f * density
            val cx = (swapKey.x * width).coerceIn(bw / 2f + 6f * density, width - bw / 2f - 6f * density)
            val cy = (swapKey.y * height - 32f * density).coerceAtLeast(bh / 2f + 4f * density)
            badgeRect.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
            badgeFill.color = theme.accentColor
            canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, badgeFill)

            val fm = badgeText.fontMetrics
            canvas.drawText(swapHintText, cx, cy - (fm.ascent + fm.descent) * 0.5f, badgeText)
        }
    }

    override fun onDetachedFromWindow() {
        renderer.release()
        super.onDetachedFromWindow()
    }
}
