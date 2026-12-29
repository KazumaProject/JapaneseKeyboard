package com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.DisposablePreferenceListener
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.*
import kotlin.math.roundToInt

/** Owns two IME-attached windows; input and keyboard content belong to the service. */
internal class SplitKeyboardController(
    private val context: Context,
    private val anchor: View,
    private val onActivate: (SplitSlot) -> Unit,
    private val onInputFinished: (SplitSlot) -> Unit,
    private val onEditing: () -> Unit,
    private val colors: () -> CandidatePanelColors = { CandidatePanelColors.resolve(context) },
    private val onWindowFailure: () -> Unit = {},
    private val persistChanges: () -> Boolean = { true },
    private val onGestureChanged: (SplitSlot, Boolean) -> Unit = { _, _ -> },
) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val settings = SplitKeyboardSettings(preferences)
    private val preferenceListener = DisposablePreferenceListener { _, key ->
        if (key == SplitKeyboardSettings.CANDIDATES || key == SplitKeyboardSettings.EDIT_PLACEMENT) anchor.post { refresh() }
    }
    private val density get() = context.resources.displayMetrics.density
    private val panes = linkedMapOf<SplitSlot, Pane>()
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    var editing = false
        private set
    private var landscape = isLandscape()
    private var area = Rect()
    private val coordinates = FloatingWindowCoordinates(manager)
    private var candidatesDetached = false
    private fun showsCandidates(slot: SplitSlot) = !candidatesDetached && settings.candidates.shows(slot)

    fun setCandidatesDetached(detached: Boolean) {
        if (candidatesDetached == detached) return
        candidatesDetached = detached
        refresh()
    }

    fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        keyboardFontSnapshot = snapshot
        panes.values.forEach { pane ->
            pane.root.setKeyboardFont(snapshot)
            (pane.candidates.adapter as? SuggestionAdapter)?.setKeyboardFont(snapshot)
            // Pane contents are candidate RecyclerView followed by keyboard content. Candidate
            // adapters own their normal labels and keep icon-only glyphs out of this pass.
            pane.contents.getChildAt(1)?.let {
                KeyboardFontApplicator.applyToKeyboardViews(it, snapshot)
            }
        }
    }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { refresh() }
    private var disposed = false

    private inner class InputFrame(val slot: SplitSlot) : FrameLayout(context) {
        private var keyboardGesture = false
        fun cancelKeyboardGesture() {
            if (!keyboardGesture) return
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { super.dispatchTouchEvent(cancel) } finally {
                cancel.recycle()
                keyboardGesture = false
                onInputFinished(slot)
                onGestureChanged(slot, false)
            }
        }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (editing) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val candidates = panes[slot]?.candidates
                keyboardGesture = candidates?.isVisible != true || event.y >= candidates.height
            }
            // Candidate selection uses the shared composing session, not this pane's mode.
            if (!keyboardGesture) return super.dispatchTouchEvent(event)
            onActivate(slot)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) onGestureChanged(slot, true)
            return try { super.dispatchTouchEvent(event) } finally {
                onInputFinished(slot)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    keyboardGesture = false
                    onGestureChanged(slot, false)
                }
            }
        }
    }

    private inner class Pane(val slot: SplitSlot, val layoutMinWidth: Int, val layoutMinHeight: Int) {
        val minWidth = 120
        val minHeight = 80
        val root = FloatingPanelFrame(context, { setEditing(!editing) }, { gesture(this, it) }).apply {
            applicationWindowView = anchor
            contentDescription = context.getString(if (slot == SplitSlot.MAIN) R.string.split_keyboard_main else R.string.split_keyboard_sub)
        }
        val input = InputFrame(slot)
        val contents = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        lateinit var candidates: RecyclerView
        var placement = settings.placement(slot, landscape)
        var params: WindowManager.LayoutParams? = null
        var gesture: ComposingGuideGesture? = null
        var gestureStart: SplitPlacement? = null
        var bounds = GuideBounds(0, 0, 1, 1)
        val horizontalChrome get() = root.contentInsets.let { it.left + it.right }
        val verticalChrome get() = root.contentInsets.let { it.top + it.bottom } + if (showsCandidates(slot)) dp(58) else 0
        init {
            input.addView(contents, FrameLayout.LayoutParams(-1, -1))
            root.contentContainer.addView(input, FrameLayout.LayoutParams(-1, -1))
            coordinates.observeLegacyOrigin(root, { params }) { if (!disposed) refresh() }

        }
    }

    fun add(slot: SplitSlot, body: View, candidates: RecyclerView, minimumWidthDp: Int, minimumHeightDp: Int = 180) {
        check(!disposed)
        val pane = Pane(slot, minimumWidthDp, minimumHeightDp)
        (body.parent as? ViewGroup)?.removeView(body)
        (candidates.parent as? ViewGroup)?.removeView(candidates)
        pane.candidates = candidates
        pane.contents.addView(candidates, LinearLayout.LayoutParams(-1, dp(58)))
        val scaledBody = SplitKeyboardBody(context, dp(minimumWidthDp), dp(minimumHeightDp))
        scaledBody.addView(body)
        KeyboardFontApplicator.applyToKeyboardViews(scaledBody, keyboardFontSnapshot)
        pane.contents.addView(scaledBody, LinearLayout.LayoutParams(-1, 0, 1f))
        panes[slot] = pane
    }

    private var observedTree: android.view.ViewTreeObserver? = null
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { observeAnchor(v); refresh() }
        override fun onViewDetachedFromWindow(v: View) { observeAnchor(null) }
    }

    private fun observeAnchor(view: View?) {
        val next = view?.takeIf { it.isAttachedToWindow }?.viewTreeObserver
        if (observedTree === next) return
        observedTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutListener)
        observedTree = next
        next?.addOnGlobalLayoutListener(layoutListener)
    }

    fun start() {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        anchor.addOnAttachStateChangeListener(attachListener)
        observeAnchor(anchor)
        refresh()
    }

    fun setEditing(value: Boolean) {
        if (disposed) return
        panes.values.forEach { pane ->
            if (value) pane.input.cancelKeyboardGesture()
            pane.gestureStart?.let { pane.placement = it }
            pane.gestureStart = null
            pane.gesture = null
        }
        editing = value
        onEditing()
        refresh()
    }

    fun refresh() {
        if (disposed || !anchor.isAttachedToWindow) return
        val nextArea = availableArea()
        val nextLandscape = isLandscape()
        if (area != nextArea || nextLandscape != landscape) {
            editing = false
            landscape = nextLandscape
            area = nextArea
            panes.values.forEach {
                it.input.cancelKeyboardGesture()
                it.gesture = null
                it.gestureStart = null
                it.root.setHeaderVisible(settings.editPlacement.shows(it.slot))
                it.root.setEditing(false)
                it.placement = settings.placement(it.slot, landscape)
                if (!settings.hasPlacement(it.slot, landscape)) {
                    val halfWidth = ((area.width() - dp(8)) / 2f - it.horizontalChrome) / density
                    it.placement = it.placement.copy(widthDp = halfWidth.coerceAtMost(280f).coerceAtLeast(it.layoutMinWidth.toFloat()))
                }
            }
            val totalWidth = panes.values.sumOf { dp(it.placement.widthDp).coerceAtLeast(dp(it.minWidth)) + it.horizontalChrome }
            if (totalWidth > area.width() && !settings.hasPlacement(SplitSlot.MAIN, landscape)) {
                panes[SplitSlot.MAIN]?.let { it.placement = it.placement.copy(y = 0f) }
            }
        }
        if (area.width() <= 0 || area.height() <= 0) return
        // Same-type attached windows stack in insertion order. Never re-add a pane
        // when it is touched or edited: MAIN must stay above SUB throughout its lifetime.
        listOf(SplitSlot.SUB, SplitSlot.MAIN).forEach { panes[it]?.let(::render) }
    }

    private fun render(pane: Pane) {
        if (disposed) return
        pane.root.setHeaderVisible(settings.editPlacement.shows(pane.slot))
        pane.root.setColors(colors())
        pane.root.setEditing(editing)
        pane.candidates.isVisible = showsCandidates(pane.slot)
        pane.input.importantForAccessibility = if (editing) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val bounds = splitPaneBounds(area, pane.placement, density, pane.horizontalChrome, pane.verticalChrome)
        val width = bounds.width(); val height = bounds.height()
        val x = bounds.left; val y = bounds.top
        pane.bounds = GuideBounds(x, y, width, height)
        val params = pane.params ?: WindowManager.LayoutParams(width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            token = anchor.windowToken
            gravity = Gravity.TOP or Gravity.LEFT
            setTitle("Split keyboard ${pane.slot}")
            coordinates.configure(this)
        }
        coordinates.position(params, x, y)
        params.width = width; params.height = height
        try {
            if (pane.root.parent == null) {
                manager.addView(pane.root, params)
            } else {
                manager.updateViewLayout(pane.root, params)
                pane.root.notifyWindowPositionChanged()
            }
            pane.params = params
        } catch (_: WindowManager.BadTokenException) {
            stop(); onWindowFailure()
        } catch (_: IllegalArgumentException) {
            stop(); onWindowFailure()
        }
    }

    private fun gesture(pane: Pane, event: MotionEvent) {
        val index = event.actionIndex
        fun point(i: Int) = GuidePoint(event.getX(i) + event.rawX - event.x, event.getY(i) + event.rawY - event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val handle = pane.root.handleAt(event.x, event.y) ?: return
                pane.gestureStart = pane.placement
                pane.gesture = ComposingGuideGesture(pane.bounds, GuideBounds(area.left, area.top, area.width(), area.height()),
                    (dp(pane.minWidth) + pane.horizontalChrome).coerceAtMost(area.width()),
                    (dp(pane.minHeight) + pane.verticalChrome).coerceAtMost(area.height())).also {
                    it.add(event.getPointerId(index), handle, point(index))
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val handle = pane.root.handleAt(event.getX(index), event.getY(index)) ?: return
                pane.gesture?.add(event.getPointerId(index), handle, point(index))
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val gesture = pane.gesture ?: return
                val bounds = gesture.move((0 until event.pointerCount).associate { event.getPointerId(it) to point(it) })
                pane.placement = SplitPlacement(
                    ((bounds.x - area.left).toFloat() / (area.width() - bounds.width).coerceAtLeast(1)).coerceIn(0f, 1f),
                    ((bounds.y - area.top).toFloat() / (area.height() - bounds.height).coerceAtLeast(1)).coerceIn(0f, 1f),
                    (bounds.width - pane.horizontalChrome) / density, (bounds.height - pane.verticalChrome) / density)
                render(pane)
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) gesture.remove(event.getPointerId(index))
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (persistChanges()) settings.savePlacement(pane.slot, landscape, pane.placement)
                    pane.gesture = null
                    pane.gestureStart = null
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pane.gestureStart?.let { pane.placement = it }
                pane.gesture = null
                pane.gestureStart = null
                render(pane)
            }
        }
    }

    fun stop() {
        if (disposed) return
        disposed = true
        preferenceListener.dispose(preferences)
        anchor.removeOnAttachStateChangeListener(attachListener)
        observeAnchor(null)
        anchor.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutListener)
        panes.values.forEach { pane ->
            pane.gesture = null
            pane.gestureStart = null
            pane.root.applicationWindowView = null
            if (pane.root.parent != null) manager.removeViewImmediate(pane.root)
            pane.candidates.adapter = null
        }
    }
    private fun dp(value: Int) = dp(value.toFloat())
    private fun dp(value: Float) = (value * density).roundToInt()
    private fun isLandscape() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun availableArea(): Rect = coordinates.safeArea(anchor)
}
