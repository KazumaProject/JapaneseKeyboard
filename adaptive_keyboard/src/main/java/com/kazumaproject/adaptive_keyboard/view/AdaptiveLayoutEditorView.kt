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
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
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
    private var movingKeys = emptyList<PreparedKeyGeometry>()
    private var otherKeys = emptyList<PreparedKeyGeometry>()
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
                val geometry = CapsuleVoronoiField.prepare(
                    keyAppearance.previewKeys(profile), width, height, profile.layoutKind,
                )
                val hit = AdaptiveHitTest.resolvePrepared(
                    px = event.x,
                    py = event.y,
                    prepared = geometry,
                    widthPx = width,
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
                val (moving, others) = geometry.partition {
                    it.spec.id == anchor.id ||
                        (anchor.id == AdaptivePresets.KEY_ID_SYM && it.spec.id == AdaptivePresets.KEY_ID_NUMBER)
                }
                movingKeys = moving
                otherKeys = others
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
                    val (nx, ny) = dragPosition(x, y)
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
                                val (nx, ny) = dragPosition(event.x, event.y)
                                key.placedAt(nx, ny)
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

    private fun dragPosition(x: Float, y: Float): Pair<Float, Float> {
        val nx = (x / width - splitKeyOffsetX).coerceIn(0.05f, 0.95f)
        val ny = (y / height).coerceIn(0.07f, 0.93f)
        if (swapOnDropEnabled) return nx to ny

        // Use the same visible centers and capsule segments as hit testing, including
        // both halves of the number/symbol key and the full length of the space bar.
        val tenKey = profile.layoutKind == AdaptiveLayoutKind.TENKEY
        val density = resources.displayMetrics.density
        val clearance = minOf(
            (settings.gutterDp + if (tenKey) 18f else 13f) * density,
            width * (if (tenKey) 0.08f else 0.048f),
            height * 0.1f,
        )
        val scratch = FloatArray(3)
        fun fits(px: Float, py: Float): Boolean {
            if (px !in 0.05f..0.95f || py !in 0.07f..0.93f) return false
            val dx = (px - origNormX) * width
            val dy = (py - origNormY) * height
            for (key in movingKeys) for (other in otherKeys) {
                CapsuleVoronoiField.evalDistAndGrad(other, key.cx + dx, key.cy + dy, scratch)
                if (scratch[0] + other.effectiveRadiusPx < clearance) return false
                if (key.hasSegment) {
                    CapsuleVoronoiField.evalDistAndGrad(key, other.cx - dx, other.cy - dy, scratch)
                    if (scratch[0] + key.effectiveRadiusPx < clearance) return false
                }
            }
            return true
        }
        if (fits(nx, ny)) return nx to ny

        // Slide around the obstruction instead of jumping through its center. Search
        // across the drag path in 1 dp steps and stay on the side used by the preview.
        val previous = requireNotNull(profile.keyById(selectedKeyId))
        val dx = (nx - origNormX) * width
        val dy = (ny - origNormY) * height
        val length = hypot(dx, dy)
        if (length == 0f) return origNormX to origNormY
        val stepX = -dy / length * density / width
        val stepY = dx / length * density / height
        val maxSteps = (clearance * 2 / density).toInt() + 1
        fun firstFree(direction: Int): Pair<Float, Float>? {
            for (i in 1..maxSteps) {
                val px = nx + i * direction * stepX
                val py = ny + i * direction * stepY
                if (fits(px, py)) return px to py
            }
            return null
        }
        return listOfNotNull(firstFree(1), firstFree(-1)).minByOrNull { (px, py) ->
            hypot((px - previous.x) * width, (py - previous.y) * height)
        } ?: (previous.x to previous.y)
    }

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
