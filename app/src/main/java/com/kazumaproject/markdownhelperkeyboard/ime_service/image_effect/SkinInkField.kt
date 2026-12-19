package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.SparseArray
import androidx.core.graphics.ColorUtils
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** A single wet sheet per input burst. Pigment and concentration travel together. */
internal class SkinInkField(private val settings: SkinFlowSettings, private val dp: Float) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val strength = when (settings.strength) { 0 -> .7f; 2 -> 1.26f; else -> 1f }
    private val palette = when (settings.id) {
        KeyboardSkinId.NIGHT_SAKURA -> intArrayOf(0xf17796, 0xbb88d8, 0xffa071, 0xf54d86, 0x8891ff)
        KeyboardSkinId.JADE_INK -> intArrayOf(0x068273, 0x1964a7, 0x8eae3e, 0x0ea794, 0x166271)
        else -> intArrayOf(0x0a3062, 0x009eac, 0x464596, 0x1966b1, 0x7350a3)
    }
    private val deep = when (settings.id) {
        KeyboardSkinId.NIGHT_SAKURA -> 0xffdecf
        KeyboardSkinId.JADE_INK -> 0x01392f
        else -> 0x061d38
    }

    private class Drop(
        val x: Float, val y: Float, val start: Long, val color: Int, val accent: Int,
        val phase: Float, val trail: Boolean = false
    ) {
        var radius = if (trail) 8f else 17f
        var seed = true
        var released = 0L
        var dx = 0f
        var dy = 0f
        var lastX = x
        var lastY = y
    }

    private val pointers = SparseArray<Drop>()
    private val drops = ArrayDeque<Drop>()
    private var turn = 0
    private var last = 0L
    private var previous = 0L
    private var paper: Paper? = null

    private fun emit(drop: Drop) {
        if (drops.size >= 24) drops.removeFirst()
        drops.addLast(drop)
        last = drop.start
    }

    fun add(x: Float, y: Float, start: Boolean, pointerId: Int, end: Boolean, now: Long) {
        if (start) {
            val base = turn++ % palette.size
            val accent = if (base == 2 || base == 4) 1 else base + 1
            val drop = Drop(x, y, now, palette[base], palette[accent], turn * 2.399f)
            pointers.put(pointerId, drop)
            emit(drop)
            return
        }
        val primary = pointers[pointerId] ?: return
        val dx = x - primary.lastX
        val dy = y - primary.lastY
        val distance = hypot(dx, dy) / dp
        primary.dx = (x - primary.x).coerceIn(-96f * dp, 96f * dp)
        primary.dy = (y - primary.y).coerceIn(-96f * dp, 96f * dp)
        if (distance >= 7f) {
            val hue = if (abs(dx) > abs(dy)) {
                if (dx < 0) 1 else 3
            } else if (dy < 0) 2 else 4
            val color = ColorUtils.blendARGB(primary.color, palette[hue], .63f)
            // Interpolate coalesced move events without tying the dose to the touch sample rate.
            val steps = (distance / 14f + .5f).toInt().coerceIn(1, 6)
            for (step in 1..steps) {
                val t = step.toFloat() / steps
                emit(Drop(primary.lastX + dx * t, primary.lastY + dy * t, now, color,
                    primary.color, primary.phase, trail = true))
            }
            primary.lastX = x
            primary.lastY = y
        }
        if (end) {
            pointers.remove(pointerId)
            primary.released = now
            if (now - primary.start < 1250) last = now
        }
    }

    fun draw(canvas: Canvas, screen: Rect, board: Rect, now: Long, lifetimeMs: Long): Boolean {
        val age = now - last
        if (age >= lifetimeMs) {
            drops.clear()
            paper = null
            previous = 0L
            return false
        }
        val dt = if (previous == 0L) 0f else (now - previous).coerceIn(0, 48).toFloat()
        previous = now
        val sheet = paper?.takeIf { it.width == screen.width() && it.height == screen.height() }
            ?: Paper(screen.width(), screen.height()).also { paper = it }
        val top = (board.top - screen.top) / dp
        sheet.step(screen, top, now, dt, age.toFloat())
        if (sheet.empty && drops.isEmpty()) {
            previous = 0L
            return false
        }
        paint.alpha = (255 * ((lifetimeMs - age) / 450f).coerceAtMost(1f)).toInt()
        if (!sheet.empty) canvas.drawBitmap(sheet.bitmap, null, screen, paint)
        return true
    }

    private fun ease(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private inner class Paper(val width: Int, val height: Int) {
        // Bound memory on tablets. All planes and the upload bitmap are reused between frames.
        private val cell = maxOf(2.8f * dp, width / 144f, height / 308f)
        private val cols = (width / cell).toInt().coerceAtLeast(3)
        private val rows = (height / cell).toInt().coerceAtLeast(3)
        private val size = cols * rows
        private val scale = dp / cell
        val bitmap = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
        private val pixels = IntArray(size)
        private var front = FloatArray(size * 4)
        private var back = FloatArray(size * 4)
        private val vx = FloatArray(size)
        private val vy = FloatArray(size)
        private val drift = FloatArray(size)
        private val lift = FloatArray(size)
        private val wick = FloatArray(size)
        private val grain = FloatArray(size)
        private var first = rows
        private var lastRow = 0
        private var travel = 0f
        val empty get() = first > lastRow

        init {
            // Interpolate fibres on several scales, then use the curl for correlated eddies.
            val random = Random(173)
            val table = FloatArray(4096) { random.nextFloat() * 2 - 1 }
            fun noise(x: Float, y: Float): Float {
                val i = x.toInt()
                val j = y.toInt()
                val a = i and 63
                val b = (i + 1) and 63
                val c = (j and 63) * 64
                val d = ((j + 1) and 63) * 64
                val u = ease(x - i)
                val v = ease(y - j)
                return (table[c + a] * (1 - u) + table[c + b] * u) * (1 - v) +
                    (table[d + a] * (1 - u) + table[d + b] * u) * v
            }
            // Reuse the pressure plane as a temporary stream function.
            for (y in 0 until rows) for (x in 0 until cols) {
                val k = y * cols + x
                val coarse = noise(x * .058f + 10, y * .064f + 33)
                val mid = noise(x * .18f, y * .19f + 15)
                val grit = table[k and 4095]
                wick[k] = 1 + .37f * coarse + .31f * mid + .14f * grit
                grain[k] = .57f * grit + .3f * mid
                vx[k] = noise(x * .035f + 27, y * .038f + 39) * 17 + coarse * 7 + mid
            }
            for (k in cols + 1 until size - cols - 1) {
                drift[k] = (vx[k + cols] - vx[k - cols]) * .5f
                lift[k] = (vx[k - 1] - vx[k + 1]) * .5f
            }
        }

        fun step(screen: Rect, top: Float, now: Long, dt: Float, age: Float) {
            vx.fill(0f)
            vy.fill(0f)
            for (i in drops.lastIndex downTo 0) {
                val drop = drops[i]
                val elapsed = (now - drop.start).toFloat()
                if (!drop.seed && elapsed > (if (drop.trail) 365f else 1250f)) {
                    drops.removeAt(i)
                } else if (!drop.seed) {
                    pressure(drop, screen, elapsed, dt)
                }
            }
            if (!empty) transport(top, dt, age)
            for (i in drops.indices) {
                val drop = drops[i]
                val elapsed = (now - drop.start).toFloat()
                if (drop.seed || elapsed < (if (drop.trail) 70f else 385f)) {
                    stain(drop, screen, elapsed, dt)
                    drop.seed = false
                }
            }
            if (!empty) render(top)
        }

        // The expanding drop pushes older colours away. A flick bends the current and
        // lifting the finger produces a smaller, damped return wave.
        private fun pressure(d: Drop, screen: Rect, age: Float, dt: Float) {
            val limit = if (d.trail) 55f else 115f
            val grow = (limit - d.radius) * (1 - exp(-dt / if (d.trail) 140f else 221f))
            val push = (grow / d.radius).coerceAtMost(.62f)
            d.radius += grow
            val r = d.radius * scale * strength
            val cx = (d.x - screen.left) / cell
            val cy = (d.y - screen.top) / cell
            val swirl = settings.motion == 1
            val spin = (if (swirl) 1f else .46f * cos(d.phase)) * dt * .006f * exp(-age / 625)
            val pull = dt * .0039f * exp(-age / 205) / cell
            val rebound = if (d.released == 0L) 0f else (age - (d.released - d.start) - 165).coerceAtLeast(0f)
            val pulse = -dt * .0038f * sin(rebound * .015f) * exp(-rebound / 315)
            val inv = 1 / (r * r)
            val left = maxOf(1, (cx - 2.4f * r).toInt())
            val right = minOf(cols - 2, (cx + 2.4f * r).toInt())
            val bottom = minOf(rows - 2, (cy + 2f * r).toInt())
            for (y in maxOf(1, (cy - 2f * r).toInt())..bottom) {
                val dy = y - cy
                val yy = dy * dy * 1.14f
                for (x in left..right) {
                    val dx = x - cx
                    val q = (dx * dx * .76f + yy) * inv
                    if (q > 4.4f) continue
                    val k = y * cols + x
                    val edge = 1 - q * .226f
                    val ripple = if (settings.motion == 2) .48f * sin(14 * sqrt(q) - age * .018f) else 0f
                    val radial = push * (1.17f + ripple) * wick[k] + pulse
                    val rot = spin * (if (swirl) 1.23f - .47f * q else 1f) + pulse * dx / r * 2.6f
                    vx[k] += edge * edge * (dx * radial * 1.19f - dy * rot + d.dx * pull)
                    vy[k] += edge * edge * (dy * radial + dx * rot + d.dy * pull)
                }
            }
        }

        private fun stain(d: Drop, screen: Rect, age: Float, dt: Float) {
            val r = d.radius * scale * strength * if (d.seed) 1.17f else .68f
            val cx = (d.x - screen.left) / cell
            val cy = (d.y - screen.top) / cell
            val dose = (if (d.trail) .59f else 1f) * if (d.seed) 1.11f else dt * .0043f * exp(-age / 200)
            val late = if (d.seed || d.trail) 0f else ease((age - 55) / 135)
            val ax = cos(d.phase + age * .008f)
            val ay = sin(d.phase + age * .008f)
            val left = maxOf(1, (cx - r * 1.6f).toInt())
            val right = minOf(cols - 2, (cx + r * 1.6f).toInt())
            val a = maxOf(1, (cy - r * 1.6f).toInt())
            val b = minOf(rows - 2, (cy + r * 1.6f).toInt())
            if (a > b || left > right) return
            first = minOf(first, a)
            lastRow = maxOf(lastRow, b)
            for (y in a..b) {
                val dy = (y - cy) / r
                for (x in left..right) {
                    val k = y * cols + x
                    val dx = (x - cx) / r
                    val dist = sqrt(dx * dx + dy * dy) - .39f * (wick[k] - 1) - .045f * grain[k]
                    if (dist >= 1.13f) continue
                    val band = 1 - ease((dist - .57f) / .56f)
                    val plume = dx * ax + dy * ay + .48f * (wick[k] - 1) + .13f * grain[k]
                    val core = ease((dist - .12f + plume * .21f) / .54f)
                    val wave = if (settings.motion == 2) .36f * cos(dist * 19 - age * .016f) else 0f
                    val amount = dose * band * (.94f + wave + .24f * grain[k]) * (.105f + core * 1.06f)
                    val tint = (.15f + 1.42f * plume + .53f * late + .26f * (1 - core)).coerceIn(0f, 1f)
                    val keep = 1 - .42f * amount - late * band * dt * .005f * (1 - core * .68f)
                    val p = k * 4
                    val base = amount * (1 - tint)
                    val accent = amount * tint
                    front[p] = front[p] * keep + base * Color.red(d.color) + accent * Color.red(d.accent)
                    front[p + 1] = front[p + 1] * keep + base * Color.green(d.color) + accent * Color.green(d.accent)
                    front[p + 2] = front[p + 2] * keep + base * Color.blue(d.color) + accent * Color.blue(d.accent)
                    front[p + 3] = front[p + 3] * keep + amount
                }
            }
        }

        private fun transport(top: Float, dt: Float, age: Float) {
            // Give the dyes time to meet on the keys before accelerating off the top.
            val flush = if (settings.outside) ease((age - 1190) / 2250) else 0f
            val pace = dt * scale
            val speed = if (settings.outside) .155f * (height / dp / 605).coerceIn(.8f, 1.43f) else 0f
            val decay = exp(-dt * if (settings.outside) .00039f else .0016f)
            travel = (travel + speed * pace * (.65f + flush * .28f)) % rows
            val start = maxOf(1, first - 20)
            val end = minOf(rows - 2, lastRow + 14)
            first = rows
            lastRow = 0
            back.fill(0f)
            for (y in start..end) {
                val heightDp = y / scale
                val upper = ease((top + 117 - heightDp) / 230)
                val rise = speed * (.025f + .38f * upper + (.95f - .19f * upper) * flush)
                val chaos = (.093f - .033f * ease(age / 1500)) *
                    (.76f + .57f * upper - .58f * ease((age - 2400) / 1350))
                val bend = (.052f * sin(.019f * heightDp + travel * .025f) +
                    .045f * cos(.033f * heightDp - travel * .017f)) * (.22f + upper * .82f + flush * .32f)
                val moving = (y + travel) % rows
                val row = moving.toInt() * cols
                val below = (row + cols) % size
                val t = moving - moving.toInt()
                var visible = false
                for (x in 1 until cols - 1) {
                    val k = y * cols + x
                    val dx = drift[row + x] * (1 - t) + drift[below + x] * t + .32f * drift[k]
                    val dy = lift[row + x] * (1 - t) + lift[below + x] * t + .32f * lift[k]
                    val a = x - vx[k] - pace * (chaos * dx + bend)
                    val b = y - vy[k] + pace * (rise * (.65f + .35f * wick[k]) - chaos * dy)
                    if (a < 0 || b < 0 || a >= cols - 1 || b >= rows - 1) continue
                    val u = a - a.toInt()
                    val v = b - b.toInt()
                    val i = (b.toInt() * cols + a.toInt()) * 4
                    val j = i + cols * 4
                    val tl = (1 - u) * (1 - v) * decay
                    val tr = u * (1 - v) * decay
                    val bl = (1 - u) * v * decay
                    val br = u * v * decay
                    val m = front[i + 3] * tl + front[i + 7] * tr + front[j + 3] * bl + front[j + 7] * br
                    if (m < .005f) continue
                    visible = true
                    val p = k * 4
                    for (c in 0..2) {
                        back[p + c] = front[i + c] * tl + front[i + 4 + c] * tr +
                            front[j + c] * bl + front[j + 4 + c] * br
                    }
                    back[p + 3] = m
                }
                if (visible) {
                    first = minOf(first, y)
                    lastRow = y
                }
            }
            val swap = front
            front = back
            back = swap
        }

        // Collect darker pigment along the wet edge and the denser interior veins.
        private fun render(top: Float) {
            pixels.fill(0)
            for (y in first..lastRow) {
                val opacity = 255 * (.58f + .34f * ease((top - y / scale + 49) / 165))
                for (k in y * cols until (y + 1) * cols) {
                    val i = k * 4
                    val density = front[i + 3]
                    if (density < .008f) continue
                    val m = density * (1 + .065f * grain[k] + .083f * (wick[k] - 1))
                    val outer = (m - .088f) * 58
                    val inner = (m - .332f) * 24
                    val edge = 1 / (1 + outer * outer)
                    val vein = .73f / (1 + inner * inner)
                    val pool = ease((m - .41f) * 1.6f)
                    val water = (.046f + m * 1.34f + edge * .55f + vein * .79f).coerceAtMost(.98f) * ease(m * 21)
                    val shade = (.37f * edge + .41f * vein + .45f * pool).coerceAtMost(.63f)
                    val pigment = (1 - shade) / density
                    pixels[k] = Color.argb(
                        (opacity * water * (.96f + .052f * grain[k])).toInt(),
                        (front[i] * pigment + Color.red(deep) * shade).toInt(),
                        (front[i + 1] * pigment + Color.green(deep) * shade).toInt(),
                        (front[i + 2] * pigment + Color.blue(deep) * shade).toInt()
                    )
                }
            }
            bitmap.setPixels(pixels, 0, cols, 0, 0, cols, rows)
        }
    }
}
