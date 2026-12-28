package com.kazumaproject.adaptive_keyboard.geometry

import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.ManualKeyFrame
import kotlin.math.abs
import kotlin.math.hypot

/** Rebuild each preview from the same layout, so moving back undoes any displacement. */
internal class ManualKeyDrag(
    private val start: AdaptiveProfile,
    private val anchor: AdaptiveKeySpec,
    private val frame: ManualKeyFrame,
    private val width: Int,
    private val height: Int,
    split: Boolean,
) {
    private val keys = start.keys
    private val index = keys.indexOf(anchor)
    private val pitch = width / if (start.layoutKind == AdaptiveLayoutKind.TENKEY) 5f else 10f
    private val margin = minOf(pitch, height / 4f) * 0.33f
    private val extra = FloatArray(keys.size) {
        val key = keys[it]
        val half = if (split && key.id == AdaptivePresets.KEY_ID_SYM) {
            AdaptivePresets.TWO_STATE_KEY_OFFSET_X
        } else key.halfSegX
        half * width
    }
    private val xs = FloatArray(keys.size)
    private val ys = FloatArray(keys.size)

    private fun atRest(i: Int) = xs[i] == keys[i].x * width && ys[i] == keys[i].y * height

    fun place(x: Float, y: Float, previous: AdaptiveProfile): AdaptiveProfile {
        val nx = x.coerceIn(frame.left, 1f - frame.right)
        val ny = y.coerceIn(frame.top, 1f - frame.bottom)
        val left = (nx - frame.left) * width
        val top = (ny - frame.top) * height
        val right = (nx + frame.right) * width
        val bottom = (ny + frame.bottom) * height
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val ry = (bottom - top) / 2f + margin
        for (i in keys.indices) {
            val key = keys[i]
            xs[i] = key.x * width
            ys[i] = key.y * height
            if (i == index) continue
            val rx = (right - left) / 2f + margin + extra[i]
            var dx = (xs[i] - cx) / rx
            var dy = (ys[i] - cy) / ry
            if (abs(dx) >= 1f || abs(dy) >= 1f) continue

            // Steer around the crossing instead of switching sides at the center.
            // Keep the side chosen in the last preview for nearly straight drags.
            val last = previous.keys[i]
            val depth = (0.6f - maxOf(abs(dx), abs(dy))).coerceIn(0f, 0.3f)
            if (abs(key.x - anchor.x) * width >= abs(key.y - anchor.y) * height) {
                val up = if (abs(last.y * height - cy) > 1f) last.y * height < cy else cy > height / 2f
                dy += if (up) -depth else depth
            } else {
                val leftward = if (abs(last.x * width - cx) > 1f) last.x * width < cx else cx > width / 2f
                dx += if (leftward) -depth else depth
            }
            val scale = maxOf(abs(dx), abs(dy), 0.001f)
            xs[i] = cx + rx * dx / scale
            ys[i] = cy + ry * dy / scale
        }

        // Relax local collisions, including those caused by pushing into a screen edge.
        repeat(16) {
            for (i in keys.indices) {
                if (i == index) continue
                for (j in 0 until i) {
                    if (j == index) continue
                    var dx = xs[i] - xs[j]
                    var dy = ys[i] - ys[j]
                    val separation = margin * 1.8f + extra[i] + extra[j]
                    if (abs(dx) >= separation || abs(dy) >= separation || (atRest(i) && atRest(j))) continue
                    if (abs(dx) + abs(dy) < 0.01f) {
                        // Keys pinned to the same edge can only separate along it.
                        if (abs(ys[i] - cy) >= ry - 0.01f) {
                            dx = if (keys[i].x < keys[j].x) -1f else 1f
                        } else {
                            dy = if (keys[i].y < keys[j].y) -1f else 1f
                        }
                    }
                    val dist = hypot(dx, dy)
                    if (dist >= separation) continue
                    val push = (separation - dist) * 0.5f / dist
                    xs[i] += dx * push
                    xs[j] -= dx * push
                    ys[i] += dy * push
                    ys[j] -= dy * push
                }
            }
            for (i in keys.indices) {
                if (i == index) continue
                if (atRest(i)) continue
                val edge = margin + extra[i]
                xs[i] = xs[i].coerceIn(edge, width - edge)
                ys[i] = ys[i].coerceIn(margin, height - margin)
                if (xs[i] <= left - edge || xs[i] >= right + edge ||
                    ys[i] <= top - margin || ys[i] >= bottom + margin) continue

                // Only push towards a side if there is room on the screen for that key.
                val toLeft = if (left >= 2 * edge) xs[i] - left + edge else Float.MAX_VALUE
                val toRight = if (right <= width - 2 * edge) right + edge - xs[i] else Float.MAX_VALUE
                val toTop = if (top >= 2 * margin) ys[i] - top + margin else Float.MAX_VALUE
                val toBottom = if (bottom <= height - 2 * margin) bottom + margin - ys[i] else Float.MAX_VALUE
                when (minOf(toLeft, toRight, toTop, toBottom)) {
                    toLeft -> xs[i] = left - edge
                    toRight -> xs[i] = right + edge
                    toTop -> ys[i] = top - margin
                    else -> ys[i] = bottom + margin
                }
            }
        }
        return start.copy(keys = keys.mapIndexed { i, key ->
            if (i == index) return@mapIndexed key.placedAt(nx, ny).copy(manualFrame = frame)
            if (abs(xs[i] - key.x * width) >= 0.01f || abs(ys[i] - key.y * height) >= 0.01f) {
                return@mapIndexed key.placedAt(xs[i] / width, ys[i] / height)
            }
            // A previously placed key rejoins the flexible field if it now needs
            // to make room for this key or for one of its displaced neighbors.
            val other = key.manualFrame ?: return@mapIndexed key
            val l = (key.x - other.left) * width
            val r = (key.x + other.right) * width
            val t = (key.y - other.top) * height
            val b = (key.y + other.bottom) * height
            val overlaps = r > left && l < right && b > top && t < bottom
            val crowded = keys.indices.any { j ->
                j != i && j != index && !atRest(j) && xs[j] + extra[j] + margin > l &&
                    xs[j] - extra[j] - margin < r && ys[j] + margin > t && ys[j] - margin < b
            }
            if (overlaps || crowded) key.copy(manualFrame = null) else key
        })
    }
}

internal fun AdaptiveKeySpec.placedAt(x: Float, y: Float) =
    copy(baseX = x, baseY = y, x = x, y = y, manualFrame = null).sanitized()
