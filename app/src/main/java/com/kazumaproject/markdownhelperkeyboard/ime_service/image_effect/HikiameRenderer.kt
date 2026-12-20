package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.withSave
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Pulls a translucent strand from the pressed key. All springs are sampled in elapsed time. */
internal class HikiameRenderer(private val dp: Float, private val strength: Int) : KeyGestureRenderer {
    private companion object {
        const val HALF_TURN = PI.toFloat()
        const val TURN = 2f * HALF_TURN
        const val DEGREES = 180f / HALF_TURN
    }

    private val level = strength.coerceIn(0, 2) - 1
    private val size = 1f + .17f * level
    private val elasticity = 1f + .36f * level
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val body = Path()
    private val ribbon = Path()
    private val edge = Path()
    private val lower = FloatArray(49)
    private val milkGlaze = LinearGradient(
        0f, -1f, 0f, 1f,
        intArrayOf(0xdffffee9.toInt(), 0x32fffee9, 0xdffffee9.toInt()),
        null, Shader.TileMode.CLAMP
    )

    // Coordinates are in radii, so these shaders also work on a resized or floating keyboard.
    // The nearly clear centre leaves the key legend visible through both the sugar and milk.
    private class Flavor(val cream: Int, light: Int, mid: Int, dark: Int, val rim: Int, val glint: Int) {
        val sugar = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(
                dark or 0xb0000000.toInt(), light or 0xc0000000.toInt(),
                cream or 0x68000000, light or 0x28000000, mid or 0x65000000,
                dark or 0xbb000000.toInt(), glint or 0xa0000000.toInt()
            ), floatArrayOf(0f, .13f, .26f, .5f, .72f, .89f, 1f), Shader.TileMode.CLAMP
        )
        val lens = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(light, mid, dark or 0x63000000, rim or 0x58000000, glint or 0x48000000),
            floatArrayOf(0f, .52f, .81f, .91f, 1f), Shader.TileMode.CLAMP
        )
        val bead = RadialGradient(
            -.22f, -.23f, 1.2f, intArrayOf(
                cream or 0xff000000.toInt(), light or 0xff000000.toInt(),
                dark or 0xff000000.toInt(), rim or 0xff000000.toInt()
            ), floatArrayOf(0f, .37f, .82f, 1f), Shader.TileMode.CLAMP
        )
    }

    private val flavors = arrayOf(
        Flavor(0xfff3cd, 0xffb8ae, 0xff7294, 0xf14273, 0xcb2350, 0xffe990),
        Flavor(0xfff9c9, 0xffdb84, 0xffae49, 0xff7d3e, 0xd74b36, 0xffefae),
        Flavor(0xecffdd, 0xafffe6, 0x46e3c2, 0x15bfb4, 0x0e7398, 0xeaff93),
        Flavor(0xffecf1, 0xffb3d6, 0xff85ab, 0xff5889, 0xcd2d64, 0xffd287)
    )

    override fun draw(
        canvas: Canvas, board: RectF, now: Long, fingers: List<KeyGesture>, hits: List<KeyGesture>
    ) {
        canvas.withSave {
            scale(dp, dp)
            for (i in (hits.size - 6).coerceAtLeast(0) until hits.size) {
                val e = hits[i]
                val age = now - e.time
                if (age !in 0L..1000L || e.kind == KeyGestureKind.CONTROL) continue
                // Keep each release's particle budget fixed. Fade the previous splash on a re-tap.
                var busy = 0
                for (j in i - 1 downTo 0) {
                    if (e.time - hits[j].time > 310L || busy == 2) break
                    busy++
                }
                val commit = e.kind == KeyGestureKind.COMMIT
                var alpha = 1f
                for (j in i + 1 until hits.size) {
                    val next = hits[j]
                    if (commit || next.kind == KeyGestureKind.COMMIT || next.key == e.key) {
                        alpha = decay((now - next.time) / if (commit) 140f else 95f)
                        break
                    }
                }
                for (j in fingers.indices) {
                    val finger = fingers[j]
                    if (finger.key == e.key || commit) alpha *= decay((now - finger.time) / 110f)
                }
                if (alpha < .01f) continue
                if (i < hits.lastIndex) alpha *= .57f + .43f * decay((now - hits[i + 1].time) / 128f)
                when (e.kind) {
                    KeyGestureKind.COMMIT -> finish(this, board, age.toFloat(), alpha)
                    KeyGestureKind.DELETE -> retract(this, hits, i, age.toFloat(), busy, alpha)
                    KeyGestureKind.INPUT -> trail(this, e, age * .001f, false, busy, alpha)
                    KeyGestureKind.CONTROL -> Unit
                }
            }
            for (i in fingers.indices) {
                val finger = fingers[i]
                if (finger.kind == KeyGestureKind.INPUT) {
                    trail(this, finger, (now - finger.time).coerceAtLeast(0L) * .001f, true, 0, 1f)
                }
            }
        }
    }

    private fun decay(t: Float): Float {
        val w = 1f - t.coerceIn(0f, 1f)
        return w * w * w
    }

    private fun trail(canvas: Canvas, e: KeyGesture, t: Float, held: Boolean, busy: Int, alpha: Float) {
        if (!held && t > .65f) return
        val p = flavors[e.flavor.coerceIn(0, 3)]
        val x = e.key.centerX() / dp
        val y = e.key.centerY() / dp
        val radius = (min(e.key.width() * .315f, e.key.height() * .46f) / dp).coerceIn(10f, 23f) * size
        var dx = e.x / dp - x
        var dy = e.y / dp - y
        val length = hypot(dx, dy)
        val extension = ((length - 5f) / 30f).coerceIn(0f, 1f)
        val duration = if (held) t else e.duration * .001f
        // The last movement sample may be old while the finger rests on the screen.
        val lagWeight = if (held) exp(-(t - e.duration * .001f - .03f).coerceAtLeast(0f) / .07f) else 1f
        val speed = (e.speed / 1.18f).coerceIn(0f, 1f) * lagWeight
        val bend = (e.bend * 1.27f / dp).coerceIn(-33f, 33f) * lagWeight +
            min(length * .095f, 10f) * (1f - speed) * dx / length.coerceAtLeast(1f)
        val tension = .43f * speed + .28f * min(1f, length / 130f) + .34f * min(1f, duration / .7f)
        if (length > 230f) {
            dx *= 230f / length
            dy *= 230f / length
        }
        if (held) {
            val pulse = 1f + elasticity * (.19f * sin(t * 23f) * exp(-11f * t) + .024f * sin(t * 7f))
            strand(canvas, p, x, y, dx * .98f, dy * .98f, radius * (1f - .32f * decay(t / .12f)),
                pulse, t, bend, tension, alpha)
            if (length > 46f && level >= 0) {
                val u = .58f + .09f * sin(t * 6f)
                val offset = bend + 13f + sin(t * 5f) * 2f
                pearl(canvas, p, x + dx * u - dy * offset / length,
                    y + dy * u + dx * offset / length, 2.9f, alpha)
                pearl(canvas, p, x + dx * .42f + dy * 14f / length,
                    y + dy * .42f - dx * 14f / length, 1.95f, alpha)
            }
            return
        }

        // A long, slow drag relaxes gently. A fast flick overshoots with less damping.
        val linger = ((duration - .18f) / .44f).coerceIn(0f, 1f) * (1f - speed) * extension
        val hurry = busy * .5f
        val spring = 16f + 9f * speed + 3f * extension + 4f * hurry - 5.2f * linger
        val damping = 7.7f - 1.8f * speed + 3f * hurry - 1.6f * level
        val rebound = exp(-t * damping) * (cos(t * spring) + damping / spring * sin(t * spring))
        val tap = sin(t * 25f) * exp(-t * 5.7f) * (1f - extension) * elasticity
        val limit = 1f - min(1f, t * 16f) * (1f - 72f / length.coerceAtLeast(72f))
        val wobble = 1f + sin(t * spring * 1.55f - .36f) * exp(-t * 8.2f) * (.25f + .19f * speed) * elasticity
        val lag = exp(-t * 8.4f) * (bend * cos(t * 16f) + extension * 12f * speed * sin(t * 30f))
        val collapse = decay((t - .24f + hurry * .055f - linger * .08f) / .39f)
        val fade = ((.55f - t - .12f * hurry + linger * .08f) / .21f).coerceIn(0f, 1f)
        strand(canvas, p, x, y, dx * rebound * limit + tap * (if (e.flavor % 2 == 0) 9f else -9f),
            dy * rebound * limit - tap * 26f, radius * collapse * (1f - .16f * hurry), wobble,
            duration + t * (1f + 2f * speed), lag, tension * exp(-t * 8f), alpha * fade)

        val u = (t - .043f) / (.52f - .13f * hurry)
        if (u <= 0f || u >= 1f) return
        val count = when (busy) { 0 -> 5 + 2 * level; 1 -> 3 + level; else -> 2 + level }
        val progress = u * (2f - u)
        val opacity = alpha * min(1f, (1f - u) * 3.7f) * (1f - .28f * hurry)
        repeat(count) { i ->
            val angle = 2.4f * i + e.flavor * 2.23f + .33f
            val offset = sin(i * 14f + .3f)
            val distance = 14f + (28f + offset * 11f + speed * 13f) * progress * (1f - .45f * hurry) * size
            val px = x + cos(angle) * distance + dx * .075f * progress
            val py = y + sin(angle) * distance * .86f + 26f * u * u - 13f * progress + dy * .075f * progress
            val r = (if (i % 2 == 0) 4.2f + offset else 2.2f) * (1f - u * u * u) * size
            pearl(canvas, p, px, py, r, opacity)
        }
    }

    // Follow only the recent gesture geometry, accounting for earlier deletes in this burst.
    private fun retract(canvas: Canvas, hits: List<KeyGesture>, i: Int, age: Float, busy: Int, alpha: Float) {
        if (age > 495f) return
        val target = hits[i].key
        var source: KeyGesture? = null
        var skip = 0
        for (j in i - 1 downTo 0) {
            when (hits[j].kind) {
                KeyGestureKind.COMMIT -> break
                KeyGestureKind.DELETE -> skip++
                KeyGestureKind.INPUT -> {
                    if (skip == 0) {
                        source = hits[j]
                        break
                    }
                    skip--
                }
                KeyGestureKind.CONTROL -> Unit
            }
        }
        val tx = target.centerX() / dp
        val ty = target.centerY() / dp
        val x = if (source != null) source.key.centerX() / dp else tx - 32f
        val y = if (source != null) source.key.centerY() / dp else ty + 8f
        val p = flavors[(source?.flavor ?: hits[i].flavor).coerceIn(0, 3)]
        val length = hypot(tx - x, ty - y)
        val flight = 200f + min(110f, length * .32f) - busy * 24f
        val u = age / flight
        if (u < 1.17f) {
            val head = min(1f, u)
            val tail = (u - min(.32f, 44f / length.coerceAtLeast(1f))).coerceIn(0f, 1f)
            val f = head * head
            val b = tail * tail
            val h = min(17f, length * .09f)
            val sx = x + (tx - x) * b
            val sy = y + (ty - y) * b - h * sin(b * HALF_TURN)
            val radius = size * (14f - 2f * busy) * (1f - .47f * head) * min(1f, (1.17f - u) / .17f)
            strand(canvas, p, sx, sy, (tx - x) * (f - b), y + (ty - y) * f - h * sin(f * HALF_TURN) - sy,
                radius, 1f + .22f * sin(u * 8f), u, -2f, .62f, alpha)
        }
        val pulse = (age - .83f * flight) / 176f
        if (pulse > 0f && pulse < 1f) {
            val a = sin(pulse * HALF_TURN)
            pearl(canvas, p, tx, ty, 11f * a * size, a * alpha * .52f)
        }
    }

    // A sparse sweep of sugar beads follows the keycap wave from the lower right.
    private fun finish(canvas: Canvas, board: RectF, age: Float, alpha: Float) {
        val cols = (board.width() / (dp * 68f)).toInt().coerceIn(4, 10)
        repeat(cols * 3) { i ->
            val x = (i % cols + .24f + .16f * sin(i * 1.3f)) / cols
            val y = (i / cols + .52f + .26f * cos(i * 1.7f)) / 3f
            val u = (age - (1f - x) * 480f - (1f - y) * 110f) / 365f
            if (u <= 0f || u >= 1f) return@repeat
            val a = sin(HALF_TURN * u)
            val px = (board.left + x * board.width()) / dp - 13f * sin(u * TURN)
            val py = (board.top + y * board.height()) / dp - 14f * a * elasticity
            val p = flavors[i % flavors.size]
            pearl(canvas, p, px, py, (4.6f + 1.4f * sin(i * 4f)) * size * a, alpha * a)
            if (level >= 0) {
                val r = 4.5f * a
                paint.color = p.cream
                paint.alpha = (235f * a * alpha).toInt()
                canvas.drawOval(px + 8f - r, py - 8f, px + 8f + r, py - 6f, paint)
                canvas.drawOval(px + 7f, py - 7f - r, px + 9f, py - 7f + r, paint)
            }
        }
    }

    private fun pearl(canvas: Canvas, p: Flavor, x: Float, y: Float, r: Float, alpha: Float) {
        if (r < .35f) return
        canvas.withSave {
            translate(x, y)
            scale(r, r)
            paint.shader = p.bead
            paint.alpha = (226f * alpha).toInt()
            drawCircle(0f, 0f, 1f, paint)
            paint.shader = null
            paint.color = 0xfffef7
            paint.alpha = (239f * alpha).toInt()
            drawOval(-.68f, -.72f, -.12f, -.41f, paint)
        }
    }

    // The local X axis follows the finger. Two rounded ends share a thinning, bent waist.
    private fun strand(
        canvas: Canvas, p: Flavor, x: Float, y: Float, dx: Float, dy: Float, radius: Float,
        pulse: Float, phase: Float, bend: Float, tension: Float, alpha: Float
    ) {
        if (radius < .85f || alpha < .01f) return
        val length = hypot(dx, dy) / radius
        val extension = min(1f, length * .48f)
        val a = pulse
        val b = a + (.8f - .14f * tension - a) * extension
        val neck = min(a, b) * (.125f + .875f / (1f + (.187f + .2f * tension) * length * length))
        val bow = (bend * elasticity / radius).coerceIn(-length * .32f, length * .32f) * extension
        val angle = atan2(dy, dx) * DEGREES
        canvas.withSave {
            translate(x, y)
            rotate(angle)
            scale(radius, radius)
            body.rewind()
            side(body, length, a, b, neck, bow, -1f)
            body.arcTo(length - b, -b, length + b, b, -90f, 180f, false)
            side(body, length, a, b, neck, bow, 1f, reverse = true)
            body.arcTo(-a, -a, a, a, 90f, 180f, false)
            body.close()
            paint.shader = p.sugar
            paint.alpha = (251f * alpha).toInt()
            drawPath(body, paint)
            paint.shader = null
            lens(this, p, 0f, a, angle, alpha)
            if (length > .45f) lens(this, p, length, b, angle, alpha * min(1f, length))
            milk(this, length, a, b, neck, bow, phase, tension, alpha)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.05f / radius
            paint.color = p.rim
            paint.alpha = (134f * alpha).toInt()
            drawPath(body, paint)
            edge.rewind()
            side(edge, length, a, b, neck, bow, -.74f)
            paint.color = 0xfffef4
            paint.alpha = (210f * alpha).toInt()
            drawPath(edge, paint)
            edge.rewind()
            side(edge, length, a, b, neck, bow, .8f)
            paint.color = p.glint
            paint.alpha = (205f * alpha).toInt()
            drawPath(edge, paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun side(
        path: Path, length: Float, a: Float, b: Float, neck: Float, bow: Float,
        f: Float, reverse: Boolean = false
    ) {
        val u = if (reverse) length else 0f
        val v = length - u
        val d = v - u
        val y1 = f * if (reverse) b else a
        val y2 = f * if (reverse) a else b
        val mid = f * neck + bow
        if (!reverse) path.moveTo(u, y1)
        path.cubicTo(u + d * .21f, y1, u + d * .235f, mid, length * .5f, mid)
        path.cubicTo(v - d * .235f, mid, v - d * .21f, y2, v, y2)
    }

    private fun lens(canvas: Canvas, p: Flavor, x: Float, r: Float, angle: Float, alpha: Float) {
        canvas.withSave {
            translate(x, 0f)
            scale(r, r)
            rotate(-angle)
            paint.shader = p.lens
            paint.alpha = (214f * alpha).toInt()
            drawCircle(0f, 0f, 1f, paint)
            paint.shader = null
            paint.color = 0xfffefa
            paint.alpha = (240f * alpha).toInt()
            drawCircle(.07f, -.73f, .088f, paint)
            rotate(-29f)
            drawOval(-.35f, -.83f, .29f, -.62f, paint)
            paint.color = p.cream
            paint.alpha = (199f * alpha).toInt()
            drawOval(-.25f, .65f, .29f, .78f, paint)
        }
    }

    // Sample the changing cross-section once, tracing the far edge in reverse from scratch space.
    private fun milk(
        canvas: Canvas, length: Float, a: Float, b: Float, neck: Float, bow: Float,
        phase: Float, tension: Float, alpha: Float
    ) {
        val steps = lower.lastIndex
        val stride = (length + a + b) / steps
        val twist = 1.37f + .52f * min(1f, length * .58f) + .26f * tension
        val shift = .6f * sin(phase * 5f) + .26f * length
        ribbon.rewind()
        for (i in 0..steps) {
            val u = i * stride - a
            val v = (u / length.coerceAtLeast(.001f)).coerceIn(0f, 1f)
            val z = abs(v * 2f - 1f)
            val f = z * z * (3f - 2f * z)
            val width = when {
                u < 0f -> sqrt((a * a - u * u).coerceAtLeast(0f))
                u > length -> sqrt((b * b - (u - length) * (u - length)).coerceAtLeast(0f))
                else -> neck + ((if (v < .5f) a else b) - neck) * f
            }
            val h = bow * (1f - f) + width * .75f * sin(i * TURN * twist / steps + shift)
            if (i == 0) ribbon.moveTo(u, h) else ribbon.lineTo(u, h - .163f * width)
            lower[i] = h + .163f * width
        }
        for (i in steps downTo 0) ribbon.lineTo(i * stride - a, lower[i])
        ribbon.close()
        paint.shader = milkGlaze
        paint.alpha = (243f * alpha).toInt()
        canvas.drawPath(ribbon, paint)
        paint.shader = null
    }
}
