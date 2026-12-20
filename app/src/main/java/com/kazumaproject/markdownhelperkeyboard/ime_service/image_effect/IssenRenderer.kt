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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Key-local cuts and sparks, with a two-stroke finish across the keyboard. */
internal class IssenRenderer(
    private val dp: Float,
    private val strength: Int
) : KeyGestureRenderer {
    private companion object {
        const val STEEL = 0xc5e7ff
        const val HOT = 0xff2f37
        const val WHITE = 0xfffcf1
        const val GOLD = 0xffd37b
        const val DEGREES = 180f / PI.toFloat()
    }

    private val gain = when (strength) {
        0 -> .64f
        2 -> 1.2f
        else -> 1f
    }
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val silver = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            -70f, 0f, 150f, 0f,
            intArrayOf(0xff679fe5.toInt(), 0xffedfaff.toInt(), -1, 0xffffe7b3.toInt(), 0xfffffdfa.toInt()),
            floatArrayOf(0f, .24f, .62f, .88f, 1f), Shader.TileMode.CLAMP
        )
    }
    private val flare = glow(0xaadfff)
    private val red = glow(0xff212e)
    private val visible = IntArray(4)
    private val replay = IntArray(5)
    private var unit = dp
    private var opacity = 1f

    private fun glow(rgb: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(rgb or (255 shl 24), rgb or (145 shl 24), rgb or (54 shl 24), rgb),
            floatArrayOf(0f, .22f, .49f, 1f), Shader.TileMode.CLAMP
        )
    }

    private fun clamp(t: Float) = t.coerceIn(0f, 1f)
    private fun out(t: Float): Float {
        val p = 1f - clamp(t)
        return 1f - p * p * p
    }

    private fun smooth(t: Float): Float {
        val p = clamp(t)
        return p * p * (3f - 2f * p)
    }

    // Stable distribution across frames, without keeping particle objects per hit.
    private fun noise(index: Int): Float {
        val n = index * 0x45d9f3b
        return (((n xor (n ushr 16)) * 0x45d9f3b) ushr 8) / 16777216f
    }

    private fun color(rgb: Int, alpha: Float): Paint {
        paint.color = rgb or ((255f * clamp(alpha * opacity)).toInt() shl 24)
        return paint
    }

    private fun Canvas.halo(x: Float, radius: Float, glow: Paint, alpha: Float) {
        if (radius < .1f || alpha * opacity < .015f) return
        withSave {
            translate(x, 0f)
            scale(radius, radius)
            glow.alpha = (255f * clamp(alpha * opacity)).toInt()
            drawCircle(0f, 0f, 1f, glow)
        }
    }

    private fun Canvas.shard(
        x: Float, y: Float, dx: Float, dy: Float, radius: Float, rgb: Int, alpha: Float
    ) {
        if (alpha * opacity < .02f || radius < .07f) return
        val k = radius / max(.01f, hypot(dx, dy))
        val wx = dy * k
        val wy = -dx * k
        path.rewind()
        path.moveTo(x + dx, y + dy)
        path.lineTo(x + wx, y + wy)
        path.lineTo(x - dx * .22f, y - dy * .22f)
        path.lineTo(x - wx, y - wy)
        path.close()
        drawPath(path, color(rgb, alpha))
    }

    private fun Canvas.glint(x: Float, y: Float, size: Float, alpha: Float) {
        if (alpha * opacity < .02f || size < .25f) return
        withSave {
            translate(x, y)
            rotate(-11f)
            halo(0f, size * 1.25f, flare, .57f * alpha)
            for (i in 0..3) {
                val length = if (i % 2 == 0) 1.25f else .72f
                shard(0f, 0f, size * length, 0f, size * .085f, WHITE, alpha)
                rotate(90f)
            }
        }
    }

    // A tapered ribbon with an asymmetric bevel. All distances here are in design units.
    private fun Canvas.edge(
        from: Float, to: Float, top: Float, bottom: Float, rgb: Int, alpha: Float,
        shift: Float = 0f, lean: Float = 0f, curve: Float = 0f, polished: Boolean = false
    ) {
        if (to - from < .15f || alpha * opacity < .01f) return
        val mid = (from + to) * .5f
        val y = shift + lean + curve * from * from
        val endY = shift + curve * to * to
        val midY = shift + lean * .5f + curve * from * to
        path.rewind()
        path.moveTo(from, y)
        path.quadTo(mid, midY - top, to, endY)
        path.quadTo(mid, midY + bottom, from, y)
        path.close()
        if (polished) {
            silver.alpha = (255f * clamp(alpha * opacity)).toInt()
            drawPath(path, silver)
        } else {
            drawPath(path, color(rgb, alpha))
        }
    }

    private fun angle(e: KeyGesture): Float {
        if (hypot(e.dx, e.dy) < 14f * unit) return -.61f
        val a = atan2(e.dy, e.dx)
        return a + .13f * cos(2f * a)
    }

    private fun velocity(e: KeyGesture) = clamp((e.speed - .06f) / 1.02f).pow(.72f)
    private fun reach(e: KeyGesture) = clamp((hypot(e.dx, e.dy) / unit - 14f) / 90f)
    private fun extent(e: KeyGesture, charge: Float) =
        if (hypot(e.dx, e.dy) < 16f * unit) 111f + charge * 18f
        else 131f + reach(e) * 70f + velocity(e) * 102f + charge * 12f

    private fun offset(a: Float) = if (cos(a + .3f) < 0f) -13f else 13f

    // Draw the two hot lips of the cut on the original cap. The legend shares this canvas.
    private fun Canvas.fracture(key: RectF, a: Float, opening: Float) {
        if (opening < .015f) return
        val w = key.width() / unit * .46f
        val h = key.height() / unit * .46f
        val gap = 3.7f * opening
        withSave {
            clipRect(-w, -h, w, h)
            rotate(a * DEGREES)
            translate(0f, offset(a))
            val length = hypot(w, h) * 1.17f
            edge(-length, length, gap, gap, 0x180a16, .86f * opening)
            for (i in 0..1) {
                val y = if (i == 0) -gap else gap
                edge(-length, length, 10f, 10f, HOT, .48f * opening, y)
                edge(-length, length, 4f, 4f, HOT, .92f * opening, y)
                edge(-length, length, 1.2f, 1.2f, if (i == 0) 0xffce9c else 0xff5160, opening, y)
            }
        }
    }

    private fun Canvas.sparks(age: Float, seed: Int, size: Float, length: Float, count: Int) {
        for (i in 0 until count) {
            val z = noise(i + 3 * seed)
            val b = noise(i * 7 - seed)
            val u = age / (217f + 430f * b)
            if (u >= 1f) continue
            val drag = (1f - u) * (1f - u)
            val distance = (1f - drag) * (26f + z * 69f) * size
            val phase = noise(seed * 5 + i * 13) * PI.toFloat()
            val dx = (if (i % 5 == 0) 1f else -1f) * (.36f + .95f * cos(phase * .67f))
            val dy = (if (i % 2 == 0) -1f else 1f) * (.14f + .73f * sin(phase))
            val x = (b - .47f) * .38f * length + dx * distance
            val y = dy * distance + 36f * u * u * size
            val tail = drag * (12f + z * 10f) * size
            val rgb = when {
                i % 5 == 0 -> STEEL
                i % 3 == 0 -> 0xff4932
                z > .83f -> WHITE
                else -> GOLD
            }
            shard(x, y, -dx * tail, -(dy + u * .44f) * tail, (1f - u) * (.58f + .95f * b), rgb, 1f - u * u)
        }
    }

    private fun Canvas.attack(
        board: RectF, key: RectF?, a: Float, length: Float, elapsed: Float,
        power: Float, surge: Float, seed: Int, control: Boolean = false
    ) {
        if (elapsed < 0f || elapsed > 745f) return
        val finish = key == null
        val wind = if (finish) 37f else 63f - 37f * surge
        val hold = if (finish) 62f else 27f + 41f * surge
        // Freeze the cut at contact while real time advances, then release the wake.
        val age = if (elapsed < wind) 42f * elapsed / wind else 42f + max(0f, elapsed - wind - hold)
        val x = key?.centerX() ?: board.centerX()
        val y = key?.centerY() ?: board.centerY()
        val size = power * gain
        withSave {
            translate(x, y)
            scale(unit, unit)
            if (key != null && !control) {
                fracture(key, a, out(age / 62f) * (1f - out((age - 117f) / 244f)) * size)
            }
            rotate(a * DEGREES)
            if (!finish) translate(0f, offset(a))
            val fade = clamp(1f - (age - 41f) / (203f + 74f * surge))
            if (fade > 0f) {
                val freeX = if (cos(a) > 0f) board.right - x else x - board.left
                val freeY = if (sin(a) > 0f) board.bottom - y else y - board.top
                val loss = if (finish) 0f else clamp(.64f - freeX / (length * unit)) * abs(cos(a)) +
                    clamp(.64f - freeY / (length * unit)) * abs(sin(a))
                val tail = -length * (.42f + .30f * loss) * (1f - .89f * out((age - 47f) / 201f))
                val tip = length * (.15f + .51f * out(age / 42f) +
                    (.12f + surge * .07f) * out((age - 42f) / 225f))
                val bow = min(43f, length * if (finish) .07f else .084f + surge * .056f)
                val curve = (if (seed % 2 == 0) -bow else bow) / (length * length)
                val ghost = (1f - fade) * 29f
                edge(tail, tip, 4f * size, 27f * size, HOT, .16f * fade, 2f + ghost, 2f, curve)
                edge(tail, tip, 9f * size, 15f * size, 0xff1e46, .32f * fade, 3f, 1f, curve)
                edge(tail * .95f, tip, 2f * size, 9f * size, HOT, .91f * fade, 1.2f + ghost * .17f, .6f, curve)
                edge(tail * .88f, tip * .96f, 0f, 2.4f * size, 0xff6251, .87f * fade, 3f + ghost * .35f, 7f, curve)
                for (i in 0 until (4 + (5f * surge).toInt())) {
                    val z = noise(i + seed * 3)
                    val d = (5f + z * 15f + ghost * .62f) * if (i % 3 == 0) -1f else 1f
                    edge(tail * (.44f + z * .65f), tip * (.44f + .58f * noise(seed - i * 7)),
                        0f, if (i % 2 == 0) 2.6f else 1.4f, if (d < 0f) STEEL else HOT,
                        (.36f + .57f * z) * fade, d * .29f, d, curve)
                }
                val blade = clamp(1f - (age - 42f) / (116f + 60f * surge))
                val locus = if (finish) 0f else -min(length * .13f, 24f)
                halo(locus, 41f * size, red, .48f * fade)
                if (blade > 0f) {
                    edge(tail * 1.13f, tip, 18f * size, 3f * size, 0x5aa9f9, .28f * blade, -1.1f, -6f, curve)
                    edge(tail * 1.11f, tip, 9f * size, 4f * size, STEEL, .75f * blade, -.6f, -2f, curve)
                    edge(tail, tip, 5.5f * size, 3.7f * size, STEEL, blade, curve = curve, polished = true)
                    edge(tail * .97f, tip, 1.9f * size, .6f * size, WHITE, blade, -.7f, -.2f, curve)
                    edge(tail * .94f, tip * .84f, 2f, .46f, STEEL, .68f * blade, -4f, -13f, curve)
                    glint(tip * .91f, curve * tip * tip * .8281f, 12f * size, blade)
                    glint(locus, 0f, 17f * size * blade, blade)
                }
            }
            if (!control && !finish && age in 175f..525f) {
                val rem = (age - 175f) / 350f
                val lengthLeft = (1f - rem * rem) * 36f
                edge(-lengthLeft, lengthLeft, .75f, 1.1f, HOT, .86f * (1f - rem))
                glint(lengthLeft * (rem * 2f - 1f), 0f, 4f, .74f * (1f - rem))
            }
            val count = when {
                control -> 4
                finish -> 32
                else -> (10f + 16f * surge).toInt()
            }
            sparks(age, seed, size, length, (count * gain).toInt())
        }
    }

    private fun Canvas.closeCut(e: KeyGesture, age: Float) {
        if (age > 414f) return
        val a = angle(e)
        val t = smooth((age - 16f) / 223f)
        val recoil = 1f - t
        val length = extent(e, 0f)
        withSave {
            translate(e.key.centerX(), e.key.centerY())
            scale(unit, unit)
            fracture(e.key, a, .86f * recoil * gain)
            rotate(a * DEGREES)
            translate(0f, offset(a))
            if (recoil > 0f) {
                val lo = -length * .31f * recoil
                val tip = length * .55f * recoil
                edge(lo, tip, 9f, 12f, HOT, .34f * recoil)
                edge(lo, tip, 3f, 3f, HOT, .75f * recoil)
                edge(-26f, tip, 1.2f, 1.2f, WHITE, .88f * recoil)
                edge(tip, tip + length * .34f * t, 3f, 1f, STEEL, .82f * recoil)
                val pulse = sin(PI.toFloat() * t).coerceAtLeast(0f)
                glint(tip, 0f, 7f + 5f * pulse, 1f)
                for (i in 0 until 15) {
                    val x = (noise(i + 2) - .46f) * 104f * recoil
                    val y = (6f + noise(i + 11) * 32f) * recoil * if (i % 2 == 0) 1f else -1f
                    shard(tip + x, y, -x * .29f, -y * .29f, .91f, if (i % 3 == 0) STEEL else GOLD, sqrt(pulse))
                }
            }
            val u = clamp((age - 175f) / 239f)
            if (u > 0f) {
                glint(0f, 0f, 14f, 1f - u)
                edge(-24f * out(u), 24f * out(u), 2.3f, 2.3f, WHITE, 1f - u)
            }
        }
    }

    // Resolve deletes backwards through the short gesture history, stopping at the previous commit.
    private fun history(hits: List<KeyGesture>, before: Int, limit: Int): Int {
        var count = 0
        var deleted = 0
        for (i in before - 1 downTo 0) {
            when (hits[i].kind) {
                KeyGestureKind.COMMIT -> break
                KeyGestureKind.DELETE -> deleted++
                KeyGestureKind.CONTROL -> continue
                KeyGestureKind.INPUT -> if (deleted > 0) {
                    deleted--
                } else {
                    replay[count++] = i
                    if (count == limit) break
                }
            }
        }
        return count
    }

    private fun Canvas.commit(board: RectF, hits: List<KeyGesture>, index: Int, age: Float) {
        if (age > 1050f) return
        val width = board.width() / unit
        val original = opacity
        if (age < 218f) {
            val u = age / 218f
            val len = width * (.34f - .3f * out(u))
            withSave {
                translate(board.centerX(), board.centerY())
                scale(unit, unit)
                rotate(157f)
                edge(-len, len, .92f, .92f, STEEL, .57f * u)
                glint(-len, 0f, 6f, 1f - u)
                glint(0f, 0f, 4f + 8f * u, u)
            }
        }
        if (age < 327f) {
            val count = history(hits, index, replay.size)
            opacity = original * .76f * (1f - smooth((age - 186f) / 141f))
            for (i in 0 until count) {
                val e = hits[replay[count - 1 - i]]
                attack(board, e.key, angle(e), 114f, age - i * 153f / count, .64f, .24f, i * 2 + 1)
            }
            opacity = original
        }
        val focus = smooth((age - 105f) / 104f) * (1f - smooth((age - 256f) / 192f))
        if (focus > 0f) {
            drawRect(board, color(0x020419, .2f * focus))
            for (i in 0 until 15) {
                val a = i * 2.4f
                val d = (.09f + .27f * noise(i) + .26f * (1f - focus)) * board.height()
                shard(board.centerX() + cos(a) * d, board.centerY() + sin(a) * d,
                    -cos(a) * 9f * unit, -sin(a) * 9f * unit, .63f * unit, GOLD, focus * .88f)
            }
        }
        attack(board, null, PI.toFloat() - .40f, width * 1.16f, age - 218f, 1.32f, .88f, 9)
        attack(board, null, .45f, width * 1.16f, age - 304f, 1.24f, .88f, 14)
        if (age > 304f && age < 621f) {
            val u = (age - 304f) / 317f
            glint(board.centerX(), board.centerY(), unit * (8f + 14f * out(u * 6f)), 1f - u)
        }
    }

    private fun Canvas.charge(e: KeyGesture, ms: Float) {
        val charge = out(ms / 440f)
        val a = angle(e)
        val force = .76f * velocity(e) + .24f * reach(e)
        val length = min(hypot(e.dx, e.dy) / unit, 114f) * .87f
        val tip = 15f + charge * 14f + length + 4f * force
        val w = e.key.width() * .46f / unit
        val h = e.key.height() * .45f / unit
        withSave {
            translate(e.key.centerX(), e.key.centerY())
            scale(unit, unit)
            drawRoundRect(-w, -h, w, h, 9f, 9f, color(0xdc183c, .13f + .15f * charge))
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.35f
            drawRoundRect(-w, -h, w, h, 9f, 9f, color(0xff6865, .78f))
            if (ms > 75f && e.kind == KeyGestureKind.INPUT) {
                paint.strokeWidth = .8f
                val r = 36f - 13f * charge
                for (i in 0..2) {
                    drawArc(-r, -r, r, r, ms * .23f + 120f * i, 77f, false, color(0xff9273, .44f * charge))
                }
            }
            paint.style = Paint.Style.FILL
            rotate(a * DEGREES)
            translate(0f, offset(a))
            halo(0f, 35f, red, .56f * charge)
            edge(-41f, tip + 10f, 5f, 10f, HOT, .37f + .26f * charge)
            edge(-48f, tip + 19f, 1.25f, 1.3f, 0xfff2ce, .99f)
            edge(-27f, tip, 1.7f, 1.1f, HOT, .92f, 2f, 9f)
            glint(tip, 0f, (7f + 7f * charge + 6f * force) * gain, .95f)
            glint(-17f, 0f, 8f, .83f)
            for (i in 0 until 12) {
                val u = (ms * .0027f + i / 12f) % 1f
                val phase = i * 2.4f
                val d = (1f - u).pow(1.8f) * 65f + 7f
                shard(-16f + cos(phase) * d, sin(phase) * d, -cos(phase) * 12f, -sin(phase) * 12f,
                    .4f + u * .55f, if (i % 3 == 0) GOLD else HOT, sin(PI.toFloat() * u))
            }
        }
    }

    override fun draw(
        canvas: Canvas, board: RectF, now: Long, fingers: List<KeyGesture>, hits: List<KeyGesture>
    ) {
        if (board.isEmpty) return
        unit = min(board.width() / 412f, board.height() / 220f).coerceIn(.72f * dp, 1.23f * dp)
        var count = 0
        scan@ for (i in hits.lastIndex downTo 0) {
            val e = hits[i]
            if (e.time > now) continue
            if (count > 0) {
                if (e.kind == KeyGestureKind.COMMIT || now - hits[visible[count - 1]].time > 182L) break
                for (j in 0 until count) {
                    if (hits[visible[j]].key == e.key) continue@scan
                }
            }
            visible[count++] = i
            if (count == visible.size || e.kind == KeyGestureKind.COMMIT || e.kind == KeyGestureKind.DELETE) break
        }
        val intensity = min(1f, gain) * .91f
        for (n in count - 1 downTo 0) {
            val i = visible[n]
            val e = hits[i]
            val age = (now - e.time).toFloat()
            opacity = if (n == 0) intensity else {
                val sinceNext = now - hits[visible[n - 1]].time
                intensity * (1f - smooth(sinceNext / 182f)) * .54f.pow(n)
            }
            if (opacity < .02f) continue
            when (e.kind) {
                KeyGestureKind.COMMIT -> canvas.commit(board, hits, i, age)
                KeyGestureKind.DELETE -> {
                    val previous = if (history(hits, i, 1) > 0) hits[replay[0]] else e
                    canvas.closeCut(previous, age)
                }
                KeyGestureKind.INPUT, KeyGestureKind.CONTROL -> {
                    val control = e.kind == KeyGestureKind.CONTROL
                    val tap = hypot(e.dx, e.dy) < 16f * unit
                    val charge = out((e.duration - 165L) / 450f)
                    val surge = if (tap) .29f else .76f * velocity(e) + .24f * reach(e)
                    val power = when {
                        control -> .39f
                        tap -> .77f + charge * .18f
                        else -> .68f + surge * .59f + charge * .05f
                    }
                    val length = if (control) 61f else extent(e, charge) * sqrt(gain)
                    canvas.attack(board, e.key, angle(e), length, age, power, surge, (e.time % 53).toInt(), control)
                }
            }
        }
        opacity = intensity
        for (i in fingers.indices) {
            val e = fingers[i]
            canvas.charge(e, (now - e.time).coerceAtLeast(0L).toFloat())
        }
    }
}
