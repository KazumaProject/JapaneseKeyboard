package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.withSave
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.ui.skin.GestureKeySurface
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getCurrentInputTypeForIME2
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isPassword
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.InkTouchDispatchFrameLayout
import com.kazumaproject.markdownhelperkeyboard.setting_activity.DisposablePreferenceListener
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.tenkey.R as TenKeyR

/**
 * Only the small perch in the suggestion strip is a touch target. The keyboard root
 * draws the pet above its children. A non-touchable IME panel continues a reach outside it.
 * In settings the same view draws itself, including the trial key row.
 */
internal class KeyboardPetView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var host: InkTouchDispatchFrameLayout? = null
    private var keyArea: View? = null
    private var listener: DisposablePreferenceListener? = null
    private var pet: PetAppearance? = null
    private var motion: PetMotion? = null
    private var reachLayer: PetReachLayer? = null
    private var windowTouch: MotionEvent? = null
    private val hostPosition = IntArray(2)
    internal var toggleCandidates: (() -> Boolean)? = null
    private val painter by lazy { KeyboardPetPainter() }
    private val normalWidth by lazy { layoutParams.width }
    private var previewKeys = 0
    private val board = Rect()
    private val bounds = Rect()
    private val touchBounds = Rect()
    private var originX = 0f
    private val finishReach = Runnable { dismissReach() }
    private val frame = Runnable {
        (host ?: this).invalidate()
        reachLayer?.invalidate()
    }
    private val paint by lazy { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val editor by lazy {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<InputMethodService>().firstOrNull()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (id != R.id.keyboard_pet) return
        val root = generateSequence(parent) { it.parent }
            .filterIsInstance<InkTouchDispatchFrameLayout>().firstOrNull() ?: return
        // Theme gallery cards also inflate the IME layout but remove its input layers.
        keyArea = root.findViewById<View>(R.id.keyboard_touch_effect_container)
            ?: root.findViewById<View>(R.id.floating_keyboard_touch_effect_container)
            ?: return
        host = root
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        listener = DisposablePreferenceListener { _, key ->
            if (key == null || key.startsWith(PetSettings.PREFIX)) applySettings()
        }.also { prefs.registerOnSharedPreferenceChangeListener(it) }
        setOnClickListener {
            if (toggleCandidates?.invoke() != true) pat()
        }
        applySettings()
    }

    private fun applySettings() {
        val settings = PetSettings.read(context)
        val appearance = settings.appearance.takeIf { settings.enabled }
        if (appearance == pet && visibility == if (settings.enabled) VISIBLE else GONE) return
        pet = appearance
        host?.keyboardPet = if (appearance == null) null else this
        visibility = if (appearance == null) GONE else VISIBLE
        if (appearance == null) restoreButton()
        contentDescription = context.getString(settings.selected.titleRes)
        resetMotion()
        host?.invalidate()
    }

    override fun onDetachedFromWindow() {
        listener?.dispose(PreferenceManager.getDefaultSharedPreferences(context))
        listener = null
        host?.let {
            restoreButton()
            if (it.keyboardPet === this) it.keyboardPet = null
            pet = null
            // The candidate strip can be attached to its own panel without a keyboard.
            visibility = GONE
        }
        host = null
        keyArea = null
        resetMotion()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) resetMotion() else if (pet != null) frame.run()
    }

    private fun resetMotion() {
        removeCallbacks(frame)
        motion = null
        dismissReach()
    }

    private fun dismissReach() {
        removeCallbacks(finishReach)
        reachLayer?.dismiss()
        reachLayer = null
    }

    fun showPreview(appearance: PetAppearance, keyRowHeight: Int = 0) {
        if (pet?.kind != appearance.kind) resetMotion()
        pet = appearance
        previewKeys = keyRowHeight
        invalidate()
    }

    private fun animationsEnabled() =
        Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    fun pat() {
        if (!animationsEnabled()) return
        val active = motion ?: PetMotion().also { motion = it }
        active.pat(SystemClock.uptimeMillis())
        frame.run()
    }

    fun reach(x: Float, y: Float, deleting: Boolean = false) {
        if (!animationsEnabled()) return
        motion?.reach(SystemClock.uptimeMillis(), x - board.left, y - board.top, originX - board.left, deleting)
        frame.run()
    }

    override fun onDraw(canvas: Canvas) {
        if (host != null) return
        val rim = if (previewKeys > 0) height - previewKeys else height * 8 / 9
        board.set(0, rim, width, height)
        originX = width * .46f
        drawPet(canvas, minOf(width / 86f, rim / 63f))
    }

    private fun restoreButton() {
        (parent as? ViewGroup)?.findViewById<View>(R.id.suggestion_visibility_slot)?.visibility = VISIBLE
    }

    /** The pet replaces the expand button while leaving room for three candidates. */
    internal fun fitToStrip(availableWidth: Int) {
        val strip = parent as? ViewGroup ?: return
        val root = host ?: return
        val slot = strip.findViewById<View>(R.id.suggestion_visibility_slot) ?: return
        val row = strip.findViewById<View>(R.id.suggestion_recycler_view) ?: return
        val target = context.dpToPx(48)
        val remaining = availableWidth - strip.paddingLeft - strip.paddingRight - 3 * target
        val show = remaining >= target && row.visibility == VISIBLE
        slot.visibility = if (show) GONE else VISIBLE
        visibility = if (show) VISIBLE else GONE
        if (show) {
            val slotWidth = minOf(normalWidth, remaining)
            // At the start of a preedit the entire reading can be in the tail, with
            // a zero-height candidate list. Keep a separate, tappable perch.
            val slotHeight = if (keyArea?.id == R.id.floating_keyboard_touch_effect_container) {
                row.layoutParams.height
            } else root.stableStripHeight
            if (layoutParams.width != slotWidth || layoutParams.height != slotHeight) {
                layoutParams = layoutParams.apply {
                    width = slotWidth
                    height = slotHeight
                }
            }
        }
    }

    internal fun drawOnKeyboard(canvas: Canvas) {
        val root = host ?: return
        val strip = parent as? ViewGroup ?: return
        val row = strip.findViewById<View>(R.id.suggestion_recycler_view)
        val keys = keyArea ?: return
        if (!isShown || width == 0 || height == 0 || row?.isShown != true || keys.parent == null ||
            strip.findViewById<View>(R.id.delete_scrubber_preview_bar)?.isShown == true
        ) {
            if (motion != null) resetMotion()
            return
        }
        keys.getDrawingRect(board)
        root.offsetDescendantRectToMyCoords(keys, board)
        getDrawingRect(bounds)
        root.offsetDescendantRectToMyCoords(this, bounds)
        val scale = minOf(width / 88f, height / 62f)
        originX = bounds.exactCenterX() - scale * 4f
        drawPet(canvas, scale)
    }

    private fun drawPet(canvas: Canvas, scale: Float) {
        val appearance = pet ?: return
        if (scale <= 0f) return
        val active = motion ?: PetMotion().also { motion = it }
        val now = SystemClock.uptimeMillis()
        val animate = animationsEnabled()
        val delay = active.update(if (animate) now else 0L, appearance.kind, originX - board.left, scale)
        val root = host
        val usePanel = animate && root != null && root.isAttachedToWindow &&
            active.needsReachLayer(root.width, root.height, originX, board.top, scale)
        if (usePanel) {
            if (reachLayer != null) removeCallbacks(finishReach)
            val layer = reachLayer ?: PetReachLayer(root, painter, appearance, active.pose).also {
                reachLayer = it
                it.show()
            }
            layer.update(originX, board.top.toFloat(), scale)
        } else if (reachLayer != null) {
            // Present the local pose before removing the panel to avoid an empty frame.
            postOnAnimation(finishReach)
        }
        canvas.withSave {
            translate(originX, board.top.toFloat())
            scale(scale, scale)
            if (animate && appearance.kind != PetKind.CHAMELEON) {
                drawPrint(this, active.left, now, scale, appearance.color)
                drawPrint(this, active.right, now, scale, appearance.color)
            }
            // Keep drawing locally until the panel has produced its first frame.
            if (!usePanel || reachLayer?.hasDrawn != true) painter.draw(this, appearance, active.pose)
            if (animate) {
                val age = active.patAge(now)
                if (age in 100L..985L) {
                    val t = (age - 100) / 885f
                    paint.color = 0xffed7460.toInt()
                    paint.alpha = ((1f - t * t) * 255).toInt()
                    translate(27f, -37f - t * 13f)
                    rotate(12f)
                    drawCircle(-1.7f, 0f, 2.3f, paint)
                    drawCircle(1.7f, 0f, 2.3f, paint)
                    translate(0f, 1.7f)
                    rotate(45f)
                    drawRect(-2.7f, -2.7f, 2.7f, 2.7f, paint)
                }
            }
        }
        removeCallbacks(frame)
        if (animate && isAttachedToWindow && windowVisibility == VISIBLE && isShown) {
            if (delay <= 16L) postOnAnimation(frame) else postDelayed(frame, delay)
        }
    }

    private fun drawPrint(canvas: Canvas, paw: PetMotion.Paw, now: Long, scale: Float, color: Int) {
        val age = now - maxOf(paw.start + 130L, paw.released)
        if (paw.held || paw.deleting || age !in 0L..405L) return
        val t = age / 405f
        paint.color = color
        paint.alpha = (185 * (1 - t)).toInt()
        canvas.withSave {
            translate((paw.x + board.left - originX) / scale, paw.y / scale - 12 * t)
            rotate(if (paw.homeX > 0) 18f else -18f)
            drawOval(-4f, -1.5f, 4f, 4f, paint)
            drawCircle(-5.2f, -2f, 1.45f, paint)
            drawCircle(-1.9f, -4.6f, 1.65f, paint)
            drawCircle(1.9f, -4.6f, 1.65f, paint)
            drawCircle(5.2f, -2f, 1.45f, paint)
        }
    }

    // The settings preview sits over its sample keys. Keep their click listeners for
    // keyboard and accessibility activation; use actual touch positions for gestures.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (previewKeys == 0 || motion == null) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < board.top) return false
        observeKeys(event)
        return true
    }

    internal fun releaseTouches() {
        motion?.release(SystemClock.uptimeMillis())
    }

    // Older SoftInputWindow versions clamp coordinates to the decor before child dispatch.
    // Only borrow the original for the duration of dispatch. The keys get the normal event.
    internal inline fun withWindowTouch(event: MotionEvent, dispatch: () -> Boolean): Boolean {
        windowTouch = event
        return try {
            dispatch()
        } finally {
            windowTouch = null
        }
    }

    /** Called after normal or fallback dispatch. Never retains an event or reads text. */
    internal fun observeKeys(event: MotionEvent, target: View? = null) {
        val active = motion ?: return
        val root = host
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL || root?.suppressTouchEffectMotionEvents == true ||
            root?.findViewById<View>(R.id.candidates_row_view)?.isShown == true ||
            !animationsEnabled() || getCurrentInputTypeForIME2(editor?.currentInputEditorInfo).isPassword()
        ) {
            releaseTouches()
            return
        }
        val now = SystemClock.uptimeMillis()
        var dx = 0f
        var dy = 0f
        if (target != null && root != null) {
            target.getDrawingRect(touchBounds)
            root.offsetDescendantRectToMyCoords(target, touchBounds)
            dx = touchBounds.left.toFloat()
            dy = touchBounds.top.toFloat()
        }
        if (action == MotionEvent.ACTION_DOWN) {
            active.release(now)
        } else {
            // A pointer going down or up can also carry new coordinates for the other finger.
            val original = windowTouch?.takeUnless { it === event }
            if (original != null) root?.getLocationOnScreen(hostPosition)
            for (i in 0 until event.pointerCount) {
                val id = event.getPointerId(i)
                val j = original?.findPointerIndex(id) ?: -1
                if (original != null && j >= 0) {
                    // Raw coordinates for the matching ID, including API 24–28 without indexed rawX/Y.
                    val x = original.rawX - original.x + original.getX(j) - hostPosition[0]
                    val y = original.rawY - original.y + original.getY(j) - hostPosition[1]
                    active.move(id, x - board.left, y - board.top)
                } else {
                    active.move(id, event.getX(i) + dx - board.left, event.getY(i) + dy - board.top)
                }
            }
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val x = event.getX(i) + dx
                val y = event.getY(i) + dy
                if (board.contains(x.toInt(), y.toInt())) {
                    active.reach(now, x - board.left, y - board.top, originX - board.left,
                        root != null && isDeleteAt(root, x, y), event.getPointerId(i))
                }
            }
            MotionEvent.ACTION_UP -> active.release(now)
            MotionEvent.ACTION_POINTER_UP -> active.release(now, event.getPointerId(event.actionIndex))
        }
        frame.run()
    }

    private fun isDeleteAt(group: ViewGroup, x: Float, y: Float): Boolean {
        for (i in group.childCount - 1 downTo 0) {
            val v = group.getChildAt(i)
            if (v.visibility != VISIBLE || v.alpha == 0f) continue
            v.getHitRect(touchBounds)
            if (!touchBounds.contains(x.toInt() + group.scrollX, y.toInt() + group.scrollY)) continue
            if (v.id == TenKeyR.id.key_delete || MorseKeyboardView.isDeleteKey(v) ||
                (group as? FlickKeyboardView)?.isDeleteKey(v) == true) return true
            val localX = x + group.scrollX - v.x
            val localY = y + group.scrollY - v.y
            if (v is GestureKeySurface) return v.findGestureKey(localX, localY)?.isDelete == true
            if (v is ViewGroup && isDeleteAt(v, localX, localY)) return true
        }
        return false
    }
}
