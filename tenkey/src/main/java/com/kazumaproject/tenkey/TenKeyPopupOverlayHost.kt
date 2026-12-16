package com.kazumaproject.tenkey

import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import com.kazumaproject.core.domain.extensions.hide
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import java.util.IdentityHashMap

/**
 * Draws TenKey flick popups directly in the IME window's ViewGroupOverlay when the popup bounds
 * fit inside the window. Falls back to PopupWindow whenever the popup would clip or when
 * non-default geometry/skins require separate window positioning.
 */
internal class TenKeyPopupOverlayHost {
    private val activeHosts = IdentityHashMap<View, ViewGroup>()
    private val anchorLocation = IntArray(2)
    private val hostLocation = IntArray(2)

    fun tryShow(
        anchor: View,
        popupWindow: PopupWindow,
        bubble: KeyWindowLayout,
        width: Int,
        height: Int,
        xOffset: Int,
        yOffset: Int,
        allowOverlay: Boolean,
    ): Boolean {
        if (!allowOverlay || !anchor.isAttachedToWindow || width <= 0 || height <= 0) {
            dismiss(bubble)
            return false
        }
        val host = anchor.rootView as? ViewGroup ?: run {
            dismiss(bubble)
            return false
        }
        if (!host.isAttachedToWindow || host.width <= 0 || host.height <= 0) {
            dismiss(bubble)
            return false
        }

        anchor.getLocationInWindow(anchorLocation)
        host.getLocationInWindow(hostLocation)
        val left = (anchorLocation[0] - hostLocation[0]) + xOffset
        val top = (anchorLocation[1] - hostLocation[1]) + anchor.height + yOffset
        if (left < 0 || left + width > host.width || top < 0 || top + height > host.height) {
            dismiss(bubble)
            return false
        }

        popupWindow.hide()

        val previousHost = activeHosts[bubble]
        if (previousHost != null && previousHost !== host) {
            previousHost.overlay.remove(bubble)
            activeHosts.remove(bubble)
        }
        if (previousHost !== host) {
            (bubble.parent as? ViewGroup)?.removeView(bubble)
        }

        bubble.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        bubble.layout(left, top, left + width, top + height)

        if (activeHosts[bubble] !== host) {
            host.overlay.add(bubble)
            activeHosts[bubble] = host
        }
        bubble.invalidate()
        host.invalidate()
        return true
    }

    fun dismiss(bubble: View) {
        activeHosts.remove(bubble)?.overlay?.remove(bubble)
    }

    fun dismissAll() {
        val entries = ArrayList<Pair<View, ViewGroup>>(activeHosts.size)
        activeHosts.forEach { (bubble, host) ->
            entries.add(bubble to host)
        }
        activeHosts.clear()
        entries.forEach { (bubble, host) ->
            host.overlay.remove(bubble)
        }
    }

    fun isShowing(bubble: View): Boolean = activeHosts.containsKey(bubble)

    val activeCount: Int
        get() = activeHosts.size
}
