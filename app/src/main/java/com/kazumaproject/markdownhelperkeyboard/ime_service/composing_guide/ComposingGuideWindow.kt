package com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import timber.log.Timber
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import kotlin.math.roundToInt

/** Non-focusable candidate window; the service owns candidate placement and keyboard sizing. */
internal class ComposingGuideWindow(
    private val context: Context,
    private val eligible: () -> Boolean,
    private val onSurfaceChanged: (LinearLayout?) -> Unit,
    private val colors: () -> CandidatePanelColors,
    private val minimumCandidateHeight: () -> Int,
    private val profile: GuideProfile = GuideProfile.INTEGRATED,
    private val candidateBounds: () -> GuideBounds? = { null },
    private val profileAllowed: ((GuideProfile) -> Boolean)? = null,
    private val editBarBounds: () -> Rect? = { null },
) {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val settings = ComposingGuideSettings(preferences)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val coordinates = FloatingWindowCoordinates(windowManager)
    private var anchor: View? = null
    private var active = false
    private var content = ComposingGuideContent()
    private var guideView: ComposingGuideView? = null
    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot
    private var windowParams: WindowManager.LayoutParams? = null
    private var bounds: GuideBounds? = null
    private var area = Rect()
    private var landscape = false
    private var editing = false
    private var gesture: ComposingGuideGesture? = null
    private var previewTextSize: Float? = null
    private var routingInputWindowTouch = false
    private var lastMinimumHeight = 0
    private var mountedSurface: LinearLayout? = null
    private val minimumContentHeight get(): Int {
        val size = previewTextSize ?: settings.textSize
        val textHeight = if (profile.hasText) ComposingGuideView.composingLineHeight(context, if (content.text.isEmpty()) 14f else size) + dp(4) else 0
        val readingHeight = if (content.visibleReading(profile.hasText, settings.showReading).isNotEmpty())
            ComposingGuideView.readingLineHeight(context, size) + dp(4) else 0
        return kotlin.math.ceil((dp(60) + textHeight + readingHeight + (if (profile.hasCandidates) minimumCandidateHeight() else 0)) / density).toInt()
    }
    private val density get() = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()

    fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        keyboardFontSnapshot = snapshot
        guideView?.setKeyboardFont(snapshot)
    }
    private val editExtraDp get() = if (profile.hasText) ComposingGuideView.EDIT_EXTRA_DP else 44
    private val extra get() = dp(ComposingGuideView.MOVE_BAND_DP) +
        if (editing) dp(editExtraDp) else 0
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { refresh() }
    private var observedTree: ViewTreeObserver? = null
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { observeAnchor(view); refresh() }
        override fun onViewDetachedFromWindow(view: View) { observeAnchor(null); dismiss() }
    }

    private fun observeAnchor(view: View?) {
        val next = view?.takeIf { it.isAttachedToWindow }?.viewTreeObserver
        if (observedTree === next) return
        observedTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutListener)
        observedTree = next
        next?.addOnGlobalLayoutListener(layoutListener)
    }

    fun start(view: View, initialContent: ComposingGuideContent = ComposingGuideContent()) {
        stop()
        content = initialContent
        anchor = view
        active = true
        view.addOnAttachStateChangeListener(attachListener)
        observeAnchor(view)
        refresh()
    }

    fun update(value: CharSequence?, reading: String = "", liveConversion: Boolean = false) {
        content = if (value.isNullOrEmpty()) ComposingGuideContent() else ComposingGuideContent(value.toString(), reading, liveConversion)
        refresh()
    }

    fun stop() {
        // Interrupted gestures are cancelled, not persisted during an editor/mode transition.
        gesture = null
        leaveEditing()
        active = false
        content = ComposingGuideContent()
        dismiss()
        anchor?.removeOnAttachStateChangeListener(attachListener)
        observeAnchor(null)
        anchor?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutListener)
        anchor = null
    }

    fun destroy() { stop(); guideView = null }

    fun refresh() {
        val allowed = (profileAllowed?.invoke(profile) ?: (profile in settings.profiles)) && eligible()
        val host = anchor
        if (!active || !allowed || host?.isAttachedToWindow != true) {
            gesture = null
            leaveEditing()
            dismiss()
            return
        }
        val nextLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val nextArea = availableArea(host)
        if (nextLandscape != landscape || nextArea != area) {
            gesture = null
            if (nextLandscape != landscape) leaveEditing()
            bounds = null
        }
        landscape = nextLandscape
        area = nextArea
        if (profile == GuideProfile.CANDIDATES || profile == GuideProfile.TEXT) settings.prepareCandidatePlacement(landscape)
        if (area.width() < dp(ComposingGuidePlacement.MIN_WIDTH_DP) || area.height() < dp(minimumContentHeight + ComposingGuideView.MOVE_BAND_DP)) { dismiss(); return }
        if (editing && area.height() < dp(minimumContentHeight + ComposingGuideView.MOVE_BAND_DP + editExtraDp)) leaveEditing()
        val view = guideView ?: ComposingGuideView(context,
            onEdit = ::toggleEditing,
            onTextSize = { size, commit ->
                previewTextSize = size
                if (commit) { settings.textSize = size; previewTextSize = null }
                refresh()
            },
            onHandleEvent = ::handleEvent,
        ).also { view ->
            view.setKeyboardFont(keyboardFontSnapshot)
            guideView = view
            coordinates.observeLegacyOrigin(view, { windowParams }, ::refresh)
            val minimumLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
                val minimum = minimumContentHeight
                if (minimum != lastMinimumHeight) {
                    lastMinimumHeight = minimum
                    view.post { refresh() }
                }
            }
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                private var minTree: ViewTreeObserver? = null
                override fun onViewAttachedToWindow(v: View) {
                    lastMinimumHeight = 0
                    minTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(minimumLayoutListener)
                    minTree = v.viewTreeObserver.also { it.addOnGlobalLayoutListener(minimumLayoutListener) }
                }
                override fun onViewDetachedFromWindow(v: View) {
                    minTree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(minimumLayoutListener)
                    minTree = null
                    v.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(minimumLayoutListener)
                }
            })
        }
        view.setKeyboardFont(keyboardFontSnapshot)
        view.setColors(colors())
        if (view.editing != editing) view.setEditing(editing)
        view.setEditAvailable(editing || area.height() >= dp(minimumContentHeight + ComposingGuideView.MOVE_BAND_DP + editExtraDp))
        view.setShowComposing(profile.hasText)
        view.candidateContainer.visibility = if (profile.hasCandidates) View.VISIBLE else View.GONE
        view.setContent(content.text, previewTextSize ?: settings.textSize, content.visibleReading(profile.hasText, settings.showReading))
        if ((!editing && gesture == null) || bounds == null) {
            var placement = settings.load(landscape, profile)
            if (profile == GuideProfile.ZENZ && !settings.hasPlacement(landscape, profile)) {
                val reference = candidateBounds()
                val keyboardLocation = IntArray(2).also(host::getLocationOnScreen)
                val gap = dp(8)
                val moveBand = dp(ComposingGuideView.MOVE_BAND_DP)
                val minimum = dp(minimumContentHeight) + moveBand
                val initialSize = placement.resolve(area.left, area.top, area.width(),
                    (area.height() - moveBand).coerceAtLeast(1), density, minimumContentHeight.toFloat())
                val spaceAbove = ((reference?.y ?: keyboardLocation[1]) - gap - area.top).coerceAtLeast(0)
                val height = (initialSize.height + moveBand)
                    .coerceAtMost(spaceAbove.coerceAtLeast(minimum)).coerceAtMost(area.height())
                val initial = if (reference != null) {
                    placeTextGuide(reference, GuideBounds(area.left, area.top, area.width(), area.height()),
                        height, gap, requestedWidth = initialSize.width)
                } else {
                    GuideBounds(area.left + (area.width() - initialSize.width) / 2,
                        (keyboardLocation[1] - gap - height).coerceIn(area.top, area.bottom - height),
                        initialSize.width, height)
                }
                placement = ComposingGuidePlacement(
                    (initial.x - area.left).toFloat() / (area.width() - initial.width).coerceAtLeast(1),
                    (initial.y - area.top).toFloat() / (area.height() - initial.height).coerceAtLeast(1),
                    initial.width / density, (initial.height - moveBand) / density,
                )
                settings.save(landscape, placement, profile)
            }
            if (profile == GuideProfile.TEXT && !settings.usesScreenCoordinates(landscape, profile)) {
                val reference = candidateBounds() ?: run {
                    val referenceArea = if (settings.usesScreenCoordinates(landscape, GuideProfile.CANDIDATES)) area else legacyAvailableArea(host)
                    // The keyboard can still be unmeasured on first attach. Let the next
                    // global layout supply its width instead of saving a one-pixel guide.
                    if (referenceArea.width() <= 0) return
                    settings.load(landscape, GuideProfile.CANDIDATES).resolve(
                        referenceArea.left, referenceArea.top, referenceArea.width(),
                        (referenceArea.height() - dp(ComposingGuideView.MOVE_BAND_DP)).coerceAtLeast(1), density)
                        .let { it.copy(height = it.height + dp(ComposingGuideView.MOVE_BAND_DP)) }
                }
                val totalHeight = dp(minimumContentHeight + ComposingGuideView.MOVE_BAND_DP)
                val initial = placeTextGuide(reference, GuideBounds(area.left, area.top, area.width(), area.height()), totalHeight, dp(8))
                placement = ComposingGuidePlacement(
                    (initial.x - area.left).toFloat() / (area.width() - initial.width).coerceAtLeast(1),
                    (initial.y - area.top).toFloat() / (area.height() - initial.height).coerceAtLeast(1),
                    initial.width / density, minimumContentHeight.toFloat())
                settings.save(landscape, placement, profile)
            }
            if (!settings.usesScreenCoordinates(landscape, profile)) {
                val legacy = legacyAvailableArea(host)
                val oldArea = GuideBounds(legacy.left, legacy.top, legacy.width().coerceAtLeast(1), (legacy.height() - dp(ComposingGuideView.MOVE_BAND_DP)).coerceAtLeast(1))
                val newArea = GuideBounds(area.left, area.top, area.width(), (area.height() - dp(ComposingGuideView.MOVE_BAND_DP)).coerceAtLeast(1))
                val previousMinimum = if (profile.hasText) 232f else 168f
                placement = placement.copy(heightDp = placement.heightDp.coerceAtLeast(previousMinimum))
                    .rebase(oldArea, newArea, density, minimumContentHeight.toFloat())
                settings.save(landscape, placement, profile)
            }
            val normal = placement.copy(heightDp = placement.heightDp.coerceAtLeast(minimumContentHeight.toFloat())).resolve(area.left, area.top, area.width(), (area.height() - dp(ComposingGuideView.MOVE_BAND_DP)).coerceAtLeast(1), density, minimumContentHeight.toFloat())
            val height = (normal.height + extra).coerceAtMost(area.height())
            bounds = normal.copy(y = normal.y.coerceAtMost(area.bottom - height), height = height)
        }
        bounds = bounds?.let { current ->
            val height = current.height.coerceAtLeast(dp(minimumContentHeight) + extra).coerceAtMost(area.height())
            // Temporarily keep the editable row reachable without overwriting the saved guide position.
            val y = current.y.coerceIn(area.top, area.bottom - height)
            val bar = editBarBounds()
            if (gesture == null && !editing && bar != null &&
                bar.intersects(current.x, y, current.right, y + height)
            ) {
                current.copy(height = height, y = (bar.top - dp(6) - height).coerceAtLeast(area.top))
            } else {
                current.copy(height = height, y = y)
            }
        }
        bounds?.let { updateWindow(it, host) }
    }

    /** InlineContentView transfers swipe focus to the IME window, not its hosting panel. */
    fun dispatchInputWindowTouch(event: MotionEvent): Boolean {
        val view = guideView?.takeIf { it.isAttachedToWindow && it.isShown }
        if (view == null && !routingInputWindowTouch) return false
        val location = IntArray(2)
        view?.getLocationOnScreen(location)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            routingInputWindowTouch = view != null && event.rawX >= location[0] &&
                event.rawX < location[0] + view.width && event.rawY >= location[1] &&
                event.rawY < location[1] + view.height
        }
        if (!routingInputWindowTouch) return false
        if (view != null) {
            val translated = MotionEvent.obtain(event)
            translated.offsetLocation(event.rawX - event.x - location[0], event.rawY - event.y - location[1])
            try { view.dispatchTouchEvent(translated) } finally { translated.recycle() }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            routingInputWindowTouch = false
        }
        return true
    }

    fun currentBounds(): GuideBounds? = bounds?.takeIf { guideView?.isAttachedToWindow == true }

    private fun availableArea(host: View): Rect = coordinates.safeArea(host)

    private fun legacyAvailableArea(host: View): Rect {
        val keyboardLocation = IntArray(2).also(host::getLocationOnScreen)
        val root = host.rootView
        val frame = Rect().also(root::getWindowVisibleDisplayFrame)
        val rootLocation = IntArray(2).also(root::getLocationOnScreen)
        val safe = if (Build.VERSION.SDK_INT >= 30) {
            root.rootWindowInsets?.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())?.let {
                Rect(it.left, it.top, it.right, it.bottom)
            }
        } else null
        return Rect(maxOf(rootLocation[0], frame.left, safe?.left ?: 0),
            maxOf(frame.top, safe?.top ?: 0),
            minOf(rootLocation[0] + root.width - (safe?.right ?: 0), frame.right),
            keyboardLocation[1] - dp(8))
    }

    private fun toggleEditing() {
        if (editing) { finishGesture(commit = true); leaveEditing() }
        else if (area.height() >= dp(minimumContentHeight + ComposingGuideView.MOVE_BAND_DP + editExtraDp)) { editing = true; bounds = null }
        refresh()
    }

    private fun leaveEditing() {
        editing = false
        previewTextSize = null
        bounds = null
        guideView?.takeIf { it.editing }?.setEditing(false)
    }

    private fun handleEvent(event: MotionEvent) {
        // rawX/Y for pointer zero provide the window offset on API 24 as well as newer releases.
        val offsetX = event.rawX - event.x
        val offsetY = event.rawY - event.y
        val points = (0 until event.pointerCount).associate { index ->
            event.getPointerId(index) to GuidePoint(event.getX(index) + offsetX, event.getY(index) + offsetY)
        }
        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                gesture?.move(points)?.let { bounds = it }
                val handle = guideView?.handleAt(event.getX(index), event.getY(index)) ?: return
                if ((handle == GuideHandle.MOVE) == editing) return
                val current = bounds ?: return
                val reducer = gesture ?: ComposingGuideGesture(current,
                    GuideBounds(area.left, area.top, area.width(), area.height()), dp(ComposingGuidePlacement.MIN_WIDTH_DP), dp(minimumContentHeight) + extra)
                    .also { gesture = it }
                reducer.add(id, handle, points.getValue(id))
            }
            MotionEvent.ACTION_MOVE -> gesture?.move(points)?.let { bounds = it }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                gesture?.move(points)?.let { bounds = it }
                gesture?.remove(id)
                if (gesture?.pointerCount == 0) finishGesture(commit = true)
            }
            MotionEvent.ACTION_CANCEL -> finishGesture(commit = false)
        }
        val host = anchor ?: return
        bounds?.let { updateWindow(it, host) }
    }

    private fun finishGesture(commit: Boolean) {
        val current = gesture ?: return
        bounds = if (commit) current.bounds else current.cancel()
        gesture = null
        if (commit) bounds?.let(::saveBounds)
    }

    private fun saveBounds(edited: GuideBounds) {
        val normal = edited.copy(height = edited.height - extra)
        settings.save(landscape, ComposingGuidePlacement(
            (normal.x - area.left).toFloat() / (area.width() - normal.width).coerceAtLeast(1),
            (normal.y - area.top).toFloat() / (area.height() - dp(ComposingGuideView.MOVE_BAND_DP) - normal.height).coerceAtLeast(1),
            normal.width / density, normal.height / density,
        ), profile)
    }

    private fun mountSurface(surface: LinearLayout?) {
        if (mountedSurface === surface) return
        mountedSurface = surface
        onSurfaceChanged(surface)
    }

    private fun dismiss() {
        mountSurface(null)
        guideView?.takeIf { it.parent != null }?.let { windowManager.removeViewImmediate(it) }
        windowParams = null
    }

    private fun updateWindow(target: GuideBounds, host: View) {
        val view = guideView ?: return
        if (!host.isAttachedToWindow) return
        val params = windowParams ?: WindowManager.LayoutParams(target.width, target.height,
            if (profile == GuideProfile.TEXT || profile == GuideProfile.ZENZ) WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL else WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { token = host.windowToken; gravity = Gravity.TOP or Gravity.LEFT; setTitle("Floating guide: ${profile.key}"); coordinates.configure(this) }
        coordinates.position(params, target.x, target.y)
        params.width = target.width; params.height = target.height
        try {
            if (view.parent == null) windowManager.addView(view, params) else windowManager.updateViewLayout(view, params)
            windowParams = params
            if (profile.hasCandidates) mountSurface(view.candidateContainer)
        } catch (exception: WindowManager.BadTokenException) {
            mountSurface(null)
            Timber.w(exception, "Composing guide lost its IME window")
        } catch (exception: IllegalArgumentException) {
            mountSurface(null)
            Timber.w(exception, "Composing guide host was detached")
        }
    }
}
