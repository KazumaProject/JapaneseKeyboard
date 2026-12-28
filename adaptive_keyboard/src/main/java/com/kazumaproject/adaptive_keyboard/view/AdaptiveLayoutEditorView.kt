package com.kazumaproject.adaptive_keyboard.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.ManualKeyDrag
import com.kazumaproject.adaptive_keyboard.geometry.placedAt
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
    /** With a projected layout, slot IDs describe geometry only. */
    var iconResolver: ((AdaptiveKeySpec) -> Int?)? = null

    fun previewLabel(key: AdaptiveKeySpec): String =
        if (iconResolver != null) key.label else keyAppearance.previewLabel(context, profile.layoutKind, key)

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var startX: Float = 0f
    private var startY: Float = 0f
    private var splitKeyOffsetX = 0f
    private var dragStart = profile
    private var drag: ManualKeyDrag? = null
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
            if (k.id != selectedKeyId) return@map k
            val edited = transform(k).sanitized()
            if (edited.sizeWeight != k.sizeWeight) edited.copy(manualFrame = null) else edited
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
                splitKeyOffsetX = hit.key.x - anchor.x
                dragStart = profile
                val moving = geometry.filter {
                    it.spec.id == anchor.id ||
                        (anchor.id == AdaptivePresets.KEY_ID_SYM && it.spec.id == AdaptivePresets.KEY_ID_NUMBER)
                }
                val frame = anchor.manualFrame ?: renderer.keyFrame(
                    anchor, moving.map { it.index }, settings.gutterDp * resources.displayMetrics.density,
                )
                drag = frame?.let {
                    ManualKeyDrag(
                        profile, anchor, it, width, height,
                        profile.layoutKind == AdaptiveLayoutKind.TENKEY && !keyAppearance.useThreeStateKeyboard,
                    )
                }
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

                    profile = place(nx, ny)
                    renderer.invalidateCache()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val index = event.actionIndex
                val cancelAll = event.actionMasked == MotionEvent.ACTION_CANCEL
                if (!cancelAll && event.getPointerId(index) != activePointerId) return true
                val cancelled = cancelAll ||
                    (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0)
                parent?.requestDisallowInterceptTouchEvent(false)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                val targetSwap = swapTargetId.takeIf { swapOnDropEnabled }
                swapTargetId = null
                val wasDragging = dragging
                dragging = false

                if (wasDragging && cancelled) {
                    profile = dragStart
                } else if (wasDragging) {
                    val target = targetSwap?.let(dragStart::keyById)
                    profile = if (target != null) {
                        val original = requireNotNull(dragStart.keyById(selectedKeyId))
                        dragStart.copy(keys = dragStart.keys.map { key ->
                            when (key.id) {
                                selectedKeyId -> key.placedAt(target.x, target.y)
                                target.id -> key.placedAt(original.x, original.y)
                                else -> key
                            }
                        })
                    } else {
                        // The release can land beyond the last MOVE event.
                        val (nx, ny) = dragPosition(event.getX(index), event.getY(index))
                        place(nx, ny)
                    }
                    profile = profile.copy(updatedAtEpochMs = System.currentTimeMillis())
                    onProfileChanged?.invoke(profile)
                    profile.keyById(selectedKeyId)?.let { onKeySelected?.invoke(it) }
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
        return nx to ny
    }

    private fun place(nx: Float, ny: Float): AdaptiveProfile =
        drag?.place(nx, ny, profile) ?: dragStart.copy(keys = dragStart.keys.map {
            if (it.id == selectedKeyId) it.placedAt(nx, ny) else it
        })

    private fun findSwapTarget(nx: Float, ny: Float): String? {
        val tenKey = profile.layoutKind == AdaptiveLayoutKind.TENKEY
        val split = tenKey && !keyAppearance.useThreeStateKeyboard
        var bestDist = (if (tenKey) 28f else 20f) * resources.displayMetrics.density
        var bestSwap: String? = null
        for (other in dragStart.keys) {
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
            labelResolver = ::previewLabel,
            iconResolver = iconResolver,
            subLabelsResolver = { key ->
                if (iconResolver != null) return@drawKeyboard null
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
            showFlickAxesOverlay = iconResolver == null,
        )

        // The target can move aside during preview. Keep the badge clear of the labels.
        val swapKey = swapTargetId?.let { dragStart.keyById(it) }
        if (swapKey != null) {
            badgeText.color = theme.selectedTextColor
            badgeText.textSize = 11f * density
            badgeText.typeface = theme.typeface
            val bw = (badgeText.measureText(swapHintText) + 22f * density).coerceAtLeast(88f * density)
            val bh = 24f * density
            val cx = (swapKey.x * width).coerceIn(bw / 2f + 6f * density, width - bw / 2f - 6f * density)
            val nearby = profile.keys.filter { abs(it.x * width - cx) < bw / 2f + 12f * density }
            val cy = (0..4).map { row ->
                (row * height / 4f).coerceIn(bh / 2f, height - bh / 2f)
            }.maxBy { y ->
                val clearance = nearby.minOfOrNull { key ->
                    val room = if (key.id == selectedKeyId) height / 8f else 12f * density
                    abs(key.y * height - y) - room
                } ?: bh
                // Prefer the closest row gap once the text fits.
                minOf(clearance, bh / 2f) - abs(swapKey.y * height - y) * 0.02f
            }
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
