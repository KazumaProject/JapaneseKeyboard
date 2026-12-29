package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.SparseArray
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.PopupWindow
import androidx.preference.PreferenceManager
import com.kazumaproject.core.R as CoreR
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.SkinPopupWindowHost
import com.kazumaproject.markdownhelperkeyboard.R
import timber.log.Timber
import kotlin.math.hypot

/** Observes touches for in-keyboard drawing or an IME subwindow without intercepting input. */
internal class SkinFlowController(private val host: InkTouchDispatchFrameLayout) {
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(host.context) }
    private val points = SparseArray<FloatArray>()
    private val board = Rect()
    private val overlay = Rect()
    private val origin = IntArray(2)
    private var popup: PopupWindow? = null
    private var flow: SkinFlowView? = null
    private var gestures: KeyGestureEffects? = null
    private var lastInkTime = 0L

    // The root decides whether this event belongs to the keys or to an overlapping
    // candidate strip. A fallback event is already local to its actual input target.
    fun observeKeys(event: MotionEvent, target: View? = null) {
        val effect = gestures ?: return
        if (host.suppressTouchEffectMotionEvents) return
        runCatching { effect.observe(event, target) }.onFailure {
            dismiss()
            timber.log.Timber.w(it, "Keyboard gesture forwarding failed.")
        }
    }

    fun drawKeyGestures(canvas: Canvas) {
        gestures?.draw(canvas)
    }

    private val clear = Runnable { dismiss() }

    fun dismiss() {
        if (gestures != null) {
            gestures?.dispose()
            gestures = null
            host.invalidate()
        }
        host.removeCallbacks(clear)
        popup?.dismiss()
        popup = null
        flow = null
        overlay.setEmpty()
        lastInkTime = 0L
        points.clear()
    }

    fun observe(event: MotionEvent) {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) {
            dismiss()
            return
        }
        if (action == MotionEvent.ACTION_DOWN) {
            points.clear()
            val id = KeyboardSkinId.fromPreference(prefs.getString(KeyboardSkinId.PREFERENCE_KEY, null))
            if (!id.hasFlow && !id.isKeyGesture) {
                host.rootView.setTag(CoreR.id.skin_key_feedback, null)
                dismiss()
                return
            }
            val settings = SkinFlowSettings.read(prefs, id)
            host.rootView.setTag(CoreR.id.skin_key_feedback, settings)
            if (id.isKeyGesture) {
                if (settings != gestures?.settings) dismiss()
                if (!settings.enabled || !host.isAttachedToWindow) return
                if (gestures == null) gestures = KeyGestureEffects(host, settings)
                return
            }
            if (settings != flow?.settings) dismiss()
            if (!settings.enabled || !host.isAttachedToWindow) return
            val keys = host.findViewById<View>(R.id.keyboard_background_container)
                ?: host.findViewById<View>(R.id.floating_keyboard_background_container) ?: host
            // Split panels scale the body after layout. Use the visible bounds in screen space.
            if (!keys.getGlobalVisibleRect(board)) return
            keys.rootView.getLocationOnScreen(origin)
            board.offset(origin[0], origin[1])
            if (!board.contains(event.rawX.toInt(), event.rawY.toInt())) return
            val overlayBounds = resolveOverlayBounds().apply { union(board) }
            if (flow != null && (popup?.isShowing != true || overlay != overlayBounds)) {
                dismiss()
            }
            if (flow == null) {
                var createdLayer: SkinFlowView? = null
                val bar = host.findViewById<View>(R.id.bunsetsu_edit_bar_container)
                val layer = SkinFlowView(host.context, settings, bar) {
                    if (flow === createdLayer && points.size() == 0) host.post(clear)
                }
                createdLayer = layer
                val subWindowHost = usesSubWindowHost()
                val window = PopupWindow(layer, overlayBounds.width(), overlayBounds.height(), false).apply {
                    isTouchable = false
                    isClippingEnabled = false
                    animationStyle = 0
                    inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                    if (Build.VERSION.SDK_INT >= 29) setIsLaidOutInScreen(true)
                    if (subWindowHost) {
                        windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
                    }
                }
                val anchor = if (subWindowHost) resolveApplicationWindowAnchor() else host
                if (anchor == null) return
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        window.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, overlayBounds.left, overlayBounds.top)
                    } else {
                        window.showAtLocation(anchor, Gravity.BOTTOM or Gravity.LEFT, 0, 0)
                    }
                } catch (error: WindowManager.BadTokenException) {
                    Timber.w(error, "Skin flow overlay could not attach to window.")
                    return // The IME was hidden during dispatch.
                }
                popup = window
                flow = layer
                overlay.set(overlayBounds)
            }
        }
        val layer = flow ?: return
        val now = SystemClock.uptimeMillis()
        if (!layer.settings.id.isInk) return sample(event, layer, now)

        // A single batched MOVE can include a complete turn. Keep the real sample
        // times for velocity, but don't replay a backlog after the UI thread stalls.
        val oldest = maxOf(1L, now - 100L)
        val time = if (event.eventTime in oldest..now) maxOf(event.eventTime, lastInkTime) else now
        val count = event.historySize
        for (h in maxOf(0, count - 8) until count) {
            val t = event.getHistoricalEventTime(h)
            if (t < oldest || t <= lastInkTime || t >= time) continue
            sample(event, layer, t, h)
            lastInkTime = t
        }
        sample(event, layer, time)
        lastInkTime = time
    }

    private fun sample(event: MotionEvent, layer: SkinFlowView, time: Long, history: Int = -1) {
        val action = if (history < 0) event.actionMasked else MotionEvent.ACTION_MOVE
        val index = event.actionIndex
        val spacing = (if (layer.settings.id.isInk) 4f else 6f) * host.resources.displayMetrics.density
        // Pointer deltas are local to the body, including on API 24–28 without indexed raw coordinates.
        val scaleX = host.scaleX
        val scaleY = host.scaleY
        val dx = event.rawX - event.x * scaleX
        val dy = event.rawY - event.y * scaleY
        for (i in 0 until event.pointerCount) {
            val id = event.getPointerId(i)
            val x = (if (history < 0) event.getX(i) else event.getHistoricalX(i, history)) * scaleX + dx
            val y = (if (history < 0) event.getY(i) else event.getHistoricalY(i, history)) * scaleY + dy
            val start = i == index && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN)
            if (start) {
                if (!board.contains(x.toInt(), y.toInt())) continue
                host.removeCallbacks(clear)
                points.put(id, floatArrayOf(x, y))
            }
            val point = points[id] ?: continue
            val distance = hypot(x - point[0], y - point[1])
            val end = i == index && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
            if (start || end || distance >= spacing) {
                layer.add(x, y, board, start, id, end, time)
                point[0] = x
                point[1] = y
            }
            if (end) {
                points.remove(id)
                if (points.size() == 0) host.postDelayed(clear, layer.lifetimeMs + 100L)
            }
        }
    }

    private fun resolveOverlayBounds(): Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = runCatching {
                host.context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
            }.getOrNull()
            if (bounds != null && !bounds.isEmpty) return Rect(bounds)
        } else if (Build.VERSION.SDK_INT == 29) {
            val size = Point()
            val resolved = runCatching {
                @Suppress("DEPRECATION")
                host.context.getSystemService(WindowManager::class.java)?.defaultDisplay?.getRealSize(size)
                size.x > 0 && size.y > 0
            }.getOrDefault(false)
            if (resolved) return Rect(0, 0, size.x, size.y)
        }
        val metrics = host.resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    /** Floating and split keyboards live in TYPE_APPLICATION_PANEL child windows. */
    private fun usesSubWindowHost(): Boolean {
        val windowToken = host.windowToken ?: return false
        val appToken = host.applicationWindowToken ?: return false
        return windowToken != appToken
    }

    /** Sub-windows cannot attach to another sub-window; attach to the parent IME window token. */
    private fun resolveApplicationWindowAnchor(): View? {
        val token = host.applicationWindowToken ?: return null
        var current: View? = host
        while (current != null) {
            val applicationView = (current as? SkinPopupWindowHost)?.applicationWindowView
            if (applicationView != null && applicationView.windowToken == token) {
                return applicationView
            }
            current = current.parent as? View
        }
        return ApplicationWindowTokenView(host, token)
    }

    private class ApplicationWindowTokenView(
        anchor: View,
        private val token: IBinder,
    ) : View(anchor.context) {
        private val root = anchor.rootView

        override fun getWindowToken(): IBinder = token
        override fun getApplicationWindowToken(): IBinder = token
        override fun getRootView(): View = root
    }
}
