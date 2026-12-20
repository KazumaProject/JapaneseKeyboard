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

internal class SkinInkPalette(settings: SkinFlowSettings) {
    val strength = when (settings.strength) { 0 -> .7f; 2 -> 1.26f; else -> 1f }
    val palette = settings.inkColor?.let { color ->
        // Keep even the rim and flick highlights in the chosen hue family.
        intArrayOf(
            color, ColorUtils.blendARGB(color, Color.WHITE, .22f),
            ColorUtils.blendARGB(color, Color.BLACK, .13f),
            ColorUtils.blendARGB(color, Color.WHITE, .1f),
            ColorUtils.blendARGB(color, Color.BLACK, .24f)
        )
    } ?: when (settings.inkPreset) {
        KeyboardSkinId.NIGHT_SAKURA -> intArrayOf(0xf17796, 0xbb88d8, 0xffa071, 0xf54d86, 0x8891ff)
        KeyboardSkinId.JADE_INK -> intArrayOf(0x068273, 0x1964a7, 0x8eae3e, 0x0ea794, 0x166271)
        else -> intArrayOf(0x0a3062, 0x009eac, 0x464596, 0x1966b1, 0x7350a3)
    }
    val deep = settings.inkColor?.let {
        ColorUtils.blendARGB(it, Color.BLACK, .32f)
    } ?: when (settings.inkPreset) {
        KeyboardSkinId.NIGHT_SAKURA -> 0xffdecf
        KeyboardSkinId.JADE_INK -> 0x01392f
        else -> 0x061d38
    }
}

/** A single wet sheet per input burst. Pigment and concentration travel together. */
internal class SkinInkField(private val settings: SkinFlowSettings, private val dp: Float) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val colors = SkinInkPalette(settings)
    private val strength = colors.strength
    private val palette = colors.palette
    private val deep = colors.deep

    private class Stroke(
        var x: Float, var y: Float, var sampled: Long,
        val color: Int, val accent: Int, val phase: Float
    ) {
        val originY = y
        var vx = 0f
        var vy = 0f
    }

    private class Drop(
        val stroke: Stroke, val start: Long, val x: Float = stroke.x, val y: Float = stroke.y,
        val color: Int = stroke.color, val trail: Boolean = false
    ) {
        var radius = if (trail) 7f else 17f
        var seed = true
    }

    private val pointers = SparseArray<Stroke>()
    private val currents = ArrayDeque<Stroke>()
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
            val stroke = Stroke(x, y, now, palette[base], palette[accent], turn * 2.399f)
            pointers.put(pointerId, stroke)
            emit(Drop(stroke, now))
            return
        }
        val stroke = pointers[pointerId] ?: return
        val dx = x - stroke.x
        val dy = y - stroke.y
        val distance = hypot(dx, dy)
        if (distance >= 5f * dp) {
            val elapsed = (now - stroke.sampled).coerceAtLeast(8).toFloat()
            val speed = minOf(.48f * dp / distance, .85f / elapsed)
            val mix = if (elapsed > 100f || (stroke.vx == 0f && stroke.vy == 0f)) 1f else .6f
            stroke.vx += (dx * speed - stroke.vx) * mix
            stroke.vy += (dy * speed - stroke.vy) * mix
            stroke.sampled = now
            if (!currents.contains(stroke)) {
                if (currents.size == 10) currents.removeFirst()
                currents.addLast(stroke)
            }
            val hue = if (abs(dx) > abs(dy)) {
                if (dx < 0) 1 else 3
            } else if (dy < 0) 2 else 4
            val color = ColorUtils.blendARGB(stroke.color, palette[hue], .48f)
            val steps = (distance / (12f * dp) + .5f).toInt().coerceIn(1, 8)
            for (step in 1..steps) {
                val t = step.toFloat() / steps
                emit(Drop(stroke, now, stroke.x + dx * t, stroke.y + dy * t, color, trail = true))
            }
            stroke.x = x
            stroke.y = y
        }
        if (end) {
            pointers.remove(pointerId)
            // A pause before release naturally sheds momentum. A stationary tap has none.
            if (now - stroke.sampled < 500) last = now
        }
    }

    fun draw(canvas: Canvas, screen: Rect, board: Rect, now: Long, lifetimeMs: Long): Boolean {
        val age = now - last
        if (age >= lifetimeMs) {
            drops.clear()
            currents.clear()
            paper = null
            previous = 0L
            return false
        }
        val dt = if (previous == 0L) 0f else (now - previous).coerceIn(0, 48).toFloat()
        previous = now
        val sheet = paper?.takeIf { it.width == screen.width() && it.height == screen.height() }
            ?: Paper(screen.width(), screen.height()).also { paper = it }
        val top = (board.top - screen.top) / dp
        val opacity = (255 * ease((lifetimeMs - age) / (lifetimeMs * .56f))).toInt()
        // A fresh touch during fade-out must not bring the previous wash back to full strength.
        val retained = if (opacity > paint.alpha) paint.alpha.toFloat() / opacity else 1f
        sheet.step(screen, top, now, dt, age.toFloat(), retained)
        if (sheet.empty && drops.isEmpty()) {
            previous = 0L
            return false
        }
        paint.alpha = opacity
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
        private var phase = 0f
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

        // In outside-only mode hide the point of contact just behind the keyboard edge.
        // Apply one translation to the entire path so the finger's deltas remain intact.
        private fun originY(stroke: Stroke, screen: Rect, top: Float): Float {
            if (settings.inside) return screen.top.toFloat()
            return maxOf(screen.top.toFloat(), stroke.originY - (top + 10f) * dp)
        }

        fun step(screen: Rect, top: Float, now: Long, dt: Float, age: Float, retained: Float) {
            vx.fill(0f)
            vy.fill(0f)
            for (i in currents.lastIndex downTo 0) {
                val stroke = currents[i]
                val elapsed = (now - stroke.sampled).toFloat()
                if (elapsed > 1250f) currents.removeAt(i)
                else current(stroke, screen, top, elapsed, dt)
            }
            for (i in drops.lastIndex downTo 0) {
                val drop = drops[i]
                val elapsed = (now - drop.start).toFloat()
                if (!drop.seed && elapsed > (if (drop.trail) 230f else 780f)) {
                    drops.removeAt(i)
                } else if (!drop.seed) {
                    pressure(drop, screen, top, elapsed, dt)
                }
            }
            if (!empty) transport(dt, age, retained)
            for (i in drops.indices) {
                val drop = drops[i]
                val elapsed = (now - drop.start).toFloat()
                if (drop.seed || elapsed < (if (drop.trail) 70f else 385f)) {
                    stain(drop, screen, top, elapsed, dt)
                    drop.seed = false
                }
            }
            if (!empty) render(top)
        }

        // A local moving current carries the wash along the most recent finger velocity.
        // Integrating the same exponential for position and speed keeps release continuous.
        private fun current(s: Stroke, screen: Rect, top: Float, age: Float, dt: Float) {
            val decay = exp(-age / 375)
            val distance = 375 * (1 - decay)
            val cx = (s.x - screen.left + s.vx * distance) / cell
            val cy = (s.y - originY(s, screen, top) + s.vy * distance) / cell
            val r = (98 + 54 * (1 - decay)) * scale
            val inv = 1 / (r * r)
            val pullX = s.vx * dt * decay / cell
            val pullY = s.vy * dt * decay / cell
            val left = maxOf(1, (cx - r).toInt())
            val right = minOf(cols - 2, (cx + r).toInt())
            val bottom = minOf(rows - 2, (cy + r).toInt())
            for (y in maxOf(1, (cy - r).toInt())..bottom) {
                val dy = y - cy
                for (x in left..right) {
                    val dx = x - cx
                    val weight = 1 - (dx * dx + dy * dy) * inv
                    if (weight <= 0) continue
                    val k = y * cols + x
                    // Curl of a tapered stream function. Water displaced by the fingertip
                    // rolls back on either side of the stroke instead of compressing at its tip.
                    val drag = weight * weight * (.8f + .2f * wick[k])
                    val curl = (pullX * dy - pullY * dx) * 4f * inv * weight
                    vx[k] += pullX * drag - dy * curl
                    vy[k] += pullY * drag + dx * curl
                }
            }
        }

        private fun pressure(d: Drop, screen: Rect, top: Float, age: Float, dt: Float) {
            val limit = when {
                d.trail -> 24f
                d.stroke.vx != 0f || d.stroke.vy != 0f -> 78f
                else -> 115f
            }
            val grow = (limit - d.radius).coerceAtLeast(0f) * (1 - exp(-dt / if (d.trail) 140f else 270f))
            val push = (grow / d.radius).coerceAtMost(.48f)
            d.radius += grow
            val r = d.radius * scale * strength
            val cx = (d.x - screen.left) / cell
            val cy = (d.y - originY(d.stroke, screen, top)) / cell
            val swirl = settings.motion == 1
            val spin = (if (swirl) 1f else .53f * cos(d.stroke.phase)) * dt * .005f * exp(-age / 530)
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
                    val radial = push * (1.12f + ripple) * wick[k]
                    val rot = spin * (if (swirl) 1.23f - .47f * q else 1f)
                    vx[k] += edge * edge * (dx * radial * 1.19f - dy * rot)
                    vy[k] += edge * edge * (dy * radial + dx * rot)
                }
            }
        }

        private fun stain(d: Drop, screen: Rect, top: Float, age: Float, dt: Float) {
            val r = d.radius * scale * strength * if (d.seed) 1.17f else .68f
            val cx = (d.x - screen.left) / cell
            val cy = (d.y - originY(d.stroke, screen, top)) / cell
            val dose = (if (d.trail) .59f else 1f) * if (d.seed) 1.11f else dt * .0043f * exp(-age / 200)
            val late = if (d.seed || d.trail) 0f else ease((age - 55) / 135)
            val ax = cos(d.stroke.phase + age * .008f)
            val ay = sin(d.stroke.phase + age * .008f)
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
                    // The denser stream folds into a softer translucent wash.
                    val core = ease(.58f + plume * .48f + drift[k] * .31f + lift[k] * .23f)
                    val wave = if (settings.motion == 2) .36f * cos(dist * 19 - age * .016f) else 0f
                    val amount = dose * band * (.94f + wave + .24f * grain[k]) * (.19f + core * .93f)
                    val tint = (.15f + 1.42f * plume + .53f * late + .26f * (1 - core)).coerceIn(0f, 1f)
                    val keep = 1 - .42f * amount - late * band * dt * .005f * (1 - core * .68f)
                    val p = k * 4
                    val base = amount * (1 - tint)
                    val accent = amount * tint
                    front[p] = front[p] * keep + base * Color.red(d.color) + accent * Color.red(d.stroke.accent)
                    front[p + 1] = front[p + 1] * keep + base * Color.green(d.color) + accent * Color.green(d.stroke.accent)
                    front[p + 2] = front[p + 2] * keep + base * Color.blue(d.color) + accent * Color.blue(d.stroke.accent)
                    front[p + 3] = front[p + 3] * keep + amount
                }
            }
        }

        private fun transport(dt: Float, age: Float, retained: Float) {
            // Crossfade two curl fields so the water meanders without a preferred axis.
            // The finger-driven velocity is strongest on contact and settles into this drift.
            phase += dt * .00145f
            val pace = dt * scale * (.098f - .054f * ease(age / 2800))
            val main = cos(phase) * pace
            val reverse = sin(phase) * pace
            val decay = retained * exp(-dt * if (settings.outside) .00058f else .0014f)
            val start = maxOf(1, first - 16)
            val end = minOf(rows - 2, lastRow + 16)
            first = rows
            lastRow = 0
            back.fill(0f)
            for (y in start..end) {
                var visible = false
                for (x in 1 until cols - 1) {
                    val k = y * cols + x
                    val other = size - 1 - k
                    val a = x - vx[k] - main * drift[k] - reverse * drift[other]
                    val b = y - vy[k] - main * lift[k] - reverse * lift[other]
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

        // Optical density builds gradually. Thin tendrils stay transparent and pools
        // darken continuously, without contour lines around individual droplets.
        private fun render(top: Float) {
            pixels.fill(0)
            for (y in first..lastRow) {
                val opacity = 255 * (.58f + .34f * ease((top - y / scale + 49) / 165))
                for (k in y * cols until (y + 1) * cols) {
                    val i = k * 4
                    val density = front[i + 3]
                    if (density < .008f) continue
                    val m = density * (1 + .065f * grain[k] + .083f * (wick[k] - 1))
                    // Preserve fine streaks where the water stretches a concentration gradient.
                    // Scale all color channels together so the mixed hue stays continuous.
                    val gx = front[i + 7] - front[i - 1]
                    val gy = front[i + cols * 4 + 3] - front[i - cols * 4 + 3]
                    val shear = (gx * gx + gy * gy) / (.003f + m * m)
                    val folds = shear / (.46f + shear)
                    val water = minOf(.97f, m / (.24f + m) + .31f * folds)
                    val shade = water * water * .46f + folds * .29f
                    val pigment = (1 - shade) / density
                    pixels[k] = Color.argb(
                        (opacity * water * (.98f + .028f * grain[k])).toInt(),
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
