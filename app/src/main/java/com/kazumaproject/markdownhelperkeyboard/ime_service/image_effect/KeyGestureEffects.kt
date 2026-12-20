package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.GestureKeyFace
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.tenkey.R as TenKeyR

/** Draw directly on the keyboard. No effect window, hit target, or editor access. */
internal class KeyGestureEffects(
    private val host: InkTouchDispatchFrameLayout,
    val settings: SkinFlowSettings,
) {
    private companion object {
        const val HISTORY_MS = 1250L
        const val MAX_HITS = 14
    }

    private val dp = host.resources.displayMetrics.density
    private val renderer = when (settings.id) {
        KeyboardSkinId.ISSEN -> IssenRenderer(dp, settings.strength)
        KeyboardSkinId.HIKIAME -> HikiameRenderer(dp, settings.strength)
        else -> error("Not a key gesture theme")
    }
    // The backdrop can include suggestions. These two containers follow the keys only.
    private val surface = host.findViewById<View>(R.id.keyboard_touch_effect_container)
        ?: host.findViewById<View>(R.id.floating_keyboard_touch_effect_container)
        ?: host
    private val board = RectF()
    private val rect = Rect()
    private val fingers = ArrayList<KeyGesture>()
    private val hits = ArrayList<KeyGesture>()
    private val wave = ArrayList<Pair<GestureKeyFace, Long>>()
    private val expireHistory = Runnable {
        hits.clear()
        wave.clear()
    }

    fun dispose() {
        host.removeCallbacks(expireHistory)
    }

    // Key positions are relative to the keyboard, not the IME window. A candidate row
    // appearing above the keyboard can change the window origin between two frames.
    private fun updateBoard(): Boolean {
        if (surface.width <= 0 || surface.height <= 0) return false
        if (board.width() != surface.width.toFloat() || board.height() != surface.height.toFloat()) {
            board.set(0f, 0f, surface.width.toFloat(), surface.height.toFloat())
            hits.clear()
            wave.clear()
            fingers.clear()
        }
        return true
    }

    private fun keyKind(view: View, face: GestureKeyFace): KeyGestureKind {
        val custom = view.parent as? FlickKeyboardView
        return when {
            view.id == TenKeyR.id.key_delete || MorseKeyboardView.isDeleteKey(view) ||
                custom?.isDeleteKey(view) == true -> KeyGestureKind.DELETE
            face.role == SkinKeyRole.ACTION || custom?.isEnterKey(view) == true -> KeyGestureKind.COMMIT
            face.role == SkinKeyRole.CHARACTER -> KeyGestureKind.INPUT
            else -> KeyGestureKind.CONTROL
        }
    }

    // Back to front, in the same coordinate space as dispatchDraw. A split pane's
    // scale is already accounted for by Android's local MotionEvent coordinates.
    private fun findKey(group: ViewGroup, x: Float, y: Float): View? {
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.alpha == 0f) continue
            child.getHitRect(rect)
            if (!rect.contains(x.toInt() + group.scrollX, y.toInt() + group.scrollY)) continue
            val face = GestureKeyFace.find(child.background)
            if (face != null) {
                if (!child.isEnabled) return null
                if (group !== host) host.offsetDescendantRectToMyCoords(group, rect)
                return child
            }
            if (child is ViewGroup) {
                findKey(child, x + group.scrollX - rect.left, y + group.scrollY - rect.top)
                    ?.let { return it }
            }
        }
        return null
    }

    private fun queueWave(group: ViewGroup, time: Long) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.alpha == 0f) continue
            val face = GestureKeyFace.find(child.background)
            if (face != null && keyKind(child, face) == KeyGestureKind.INPUT) {
                child.getHitRect(rect)
                if (group !== host) host.offsetDescendantRectToMyCoords(group, rect)
                val delay = 480 * (1f - (rect.exactCenterX() - surface.x) / board.width()) +
                    110 * (1f - (rect.exactCenterY() - surface.y) / board.height())
                wave.add(face to time + delay.toLong())
            } else if (child is ViewGroup) queueWave(child, time)
        }
    }

    fun observe(event: MotionEvent, target: View?) {
        if (!updateBoard()) return
        if (target != null) {
            target.getDrawingRect(rect)
            host.offsetDescendantRectToMyCoords(target, rect)
        }
        val originX = if (target == null) 0f else rect.left.toFloat()
        val originY = if (target == null) 0f else rect.top.toFloat()
        val action = event.actionMasked
        val index = event.actionIndex
        if (action == MotionEvent.ACTION_DOWN) fingers.clear()
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val x = event.getX(index) + originX
            val y = event.getY(index) + originY
            if (!board.contains(x - surface.x, y - surface.y)) return
            val view = findKey(host, x, y) ?: return
            val face = GestureKeyFace.find(view.background) ?: return
            val bounds = RectF(rect).also { it.offset(-surface.x, -surface.y) }
            val key = KeyGesture(bounds, keyKind(view, face), face.flavor,
                x - surface.x, y - surface.y, event.eventTime)
            key.pointerId = event.getPointerId(index)
            fingers.add(key)
        }
        val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        for (i in fingers.indices.reversed()) {
            val trace = fingers[i]
            val pointer = event.findPointerIndex(trace.pointerId)
            if (pointer < 0) {
                fingers.removeAt(i)
                continue
            }
            val end = up && pointer == index
            trace.move(event.getX(pointer) + originX - surface.x, event.getY(pointer) + originY - surface.y,
                event.eventTime, dp, end)
            if (!end) continue
            fingers.removeAt(i)
            if (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) continue
            // Freeze the source of a delete or replay until the next release. Pruning on
            // every frame would move an ongoing effect when an older key expires.
            while (hits.isNotEmpty() && trace.time - hits.first().time > HISTORY_MS) hits.removeAt(0)
            if (hits.size == MAX_HITS) hits.removeAt(0)
            hits.add(trace)
            host.removeCallbacks(expireHistory)
            host.postDelayed(expireHistory, HISTORY_MS)
            if (settings.id == KeyboardSkinId.HIKIAME) {
                wave.clear()
                if (trace.kind == KeyGestureKind.COMMIT) queueWave(host, trace.time)
            }
        }
        host.postInvalidateOnAnimation()
    }

    fun draw(canvas: Canvas) {
        if (fingers.isEmpty() && hits.isEmpty()) return
        if (!updateBoard()) return
        val now = SystemClock.uptimeMillis()
        // Keep recent keys for a subsequent delete without animating an empty layer.
        if (fingers.isEmpty()) {
            val last = hits.lastOrNull() ?: return
            val lifetime = when (last.kind) {
                KeyGestureKind.COMMIT -> 1050L
                KeyGestureKind.DELETE -> 500L
                else -> if (settings.id == KeyboardSkinId.HIKIAME) 650L else 745L
            }
            if (now - last.time > lifetime) return
        }
        for (i in wave.indices.reversed()) {
            if (now >= wave[i].second) wave.removeAt(i).first.bounce()
        }
        canvas.withSave {
            translate(surface.x, surface.y)
            clipRect(board)
            renderer.draw(this, board, now, fingers, hits)
        }
        host.postInvalidateOnAnimation()
    }
}
