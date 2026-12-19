package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.util.SparseArray
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Petals, fireflies and bubbles move in screen dp. No pigment grid is needed for these skins. */
internal class SkinMotifs(
    private val settings: SkinFlowSettings,
    private val dp: Float
) {
    private val flower = settings.id == KeyboardSkinId.SUMIRE_BLOOM
    private val fire = settings.id == KeyboardSkinId.FIREFLY_NIGHT
    private val gummy = settings.id == KeyboardSkinId.RAMUNE_GUMMY
    private val strength = when (settings.strength) { 0 -> .7f; 2 -> 1.26f; else -> 1f }
    private val palette = when {
        flower -> intArrayOf(0x8051da, 0xe861b2, 0x6a78fb, 0xad54cf, 0xff8eb1)
        fire -> intArrayOf(0xf4f87b, 0x36ffc6, 0x60dbff, 0xffd35f, 0xa1fc63)
        else -> intArrayOf(0x0caedf, 0xff5dac, 0x0febfa, 0x996aff, 0x2699ff)
    }
    private val sprites = arrayOfNulls<Bitmap>(palette.size)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val lifetimeMs = if (settings.outside) 4000L else 1500L

    // Keep the gesture itself with its particles. A subsequent touch can reuse a pointer ID
    // without redirecting the previous tap's petals, fireflies or bubbles.
    private class Touch(var x: Float, val originY: Float, val color: Int, var sample: Long) {
        var y = originY
        var travel = 0f
        var trail = 0f
        var vx = 0f
        var vy = 0f
        var releasedAt = 0L
        var swarmX = x
    }

    private class Particle(
        val touch: Touch, var x: Float, var y: Float, var vx: Float, var vy: Float,
        val born: Long, val delay: Int, val phase: Float, val size: Float, val sprite: Bitmap,
        val primary: Boolean, val wander: Boolean
    )

    private val fingers = SparseArray<Touch>()
    private val particles = ArrayList<Particle>(MAX_PARTICLES)
    private var turn = 0
    private var previous = 0L

    private fun steer(touch: Touch, x: Float, y: Float, now: Long) {
        val dx = x - touch.x
        val dy = y - touch.y
        val distance = hypot(dx, dy)
        if (distance < .1f) return // An UP at the last MOVE position retains its momentum.
        touch.travel += distance
        touch.trail += distance
        val elapsed = (now - touch.sample).coerceAtLeast(8L)
        val speed = (.06f + .55f * distance / elapsed).coerceAtMost(.39f)
        val gain = speed * minOf(1f, touch.travel / 12f) / distance
        // Blend short terminal samples so slight release jitter cannot reverse a fast flick.
        val blend = if (elapsed > 100L || touch.travel == distance) 1f else minOf(1f, distance / 6f)
        touch.vx += (dx * gain - touch.vx) * blend
        touch.vy += (dy * gain - touch.vy) * blend
        touch.x = x
        touch.y = y
        touch.sample = now
        for (i in particles.indices) {
            val p = particles[i]
            if (p.touch === touch) {
                val drag = if (p.primary) .74f else .42f
                p.x += dx * drag
                p.y += dy * drag
            }
        }
    }

    fun add(x: Float, y: Float, start: Boolean, pointerId: Int, end: Boolean, now: Long) {
        val px = x / dp
        val py = y / dp
        if (start) {
            fingers.put(pointerId, Touch(px, py, turn, now))
            turn = (turn + 1) % palette.size
        }
        val touch = fingers[pointerId] ?: return
        if (!start) steer(touch, px, py, now)
        if (end) {
            fingers.remove(pointerId)
            touch.releasedAt = now
        }
        // Gummy keys absorb the press and emit their bubbles only on rebound.
        if (gummy && !end) return
        if (!gummy && end && touch.travel < 6f) return
        val trail = !start && !end
        if (trail && touch.trail < 30f) return
        touch.trail = 0f
        val color = if (start || gummy) touch.color else (touch.color + 1) % palette.size
        val sprite = sprites[color] ?: makeSprite(palette[color]).also { sprites[color] = it }
        val count = when {
            trail -> 1
            particles.size > MAX_PARTICLES / 2 -> if (gummy) 2 else 3
            fire -> 9
            flower -> 8
            else -> 3
        }
        val size = sqrt(strength) * when { fire -> 43f; flower -> 23f; else -> 11f }
        val phase = Random.nextFloat() * 6.283f
        repeat(count) { i ->
            val angle = phase + i * 2.399f
            val speed = (.07f + .15f * Random.nextFloat()) * strength
            val primary = !trail && i == 0
            if (particles.size == MAX_PARTICLES) particles.removeAt(0)
            particles.add(Particle(
                touch, px, py, cos(angle) * speed, sin(angle) * speed,
                now, i * 18, angle, size * if (primary) 1.16f else .42f + .57f * Random.nextFloat(),
                sprite, primary, i == 1 || (!gummy && i == 3)
            ))
        }
    }

    fun draw(canvas: Canvas, bounds: Rect, now: Long): Boolean {
        val dt = (now - previous).coerceIn(0L, 66L).toFloat()
        previous = now
        val top = bounds.top / dp
        val left = bounds.left / dp + 6f
        val right = bounds.right / dp - 6f
        val bottom = if (settings.inside) bounds.bottom / dp else top
        canvas.withSave {
            scale(dp, dp)
            for (i in particles.lastIndex downTo 0) {
                val p = particles[i]
                val age = (now - p.born - p.delay).toFloat()
                if (age <= 0f) continue
                if (now - p.born >= lifetimeMs) {
                    particles.removeAt(i)
                    continue
                }
                val step = minOf(age, dt)
                val phase = p.phase + age * when { settings.motion == 1 -> .009f; fire -> .005f; else -> .003f }
                val touch = p.touch
                val impulse = exp(-(now - touch.sample) / 350f)
                val loose = 1f - .8f * minOf(1f, touch.travel / 10f) * impulse
                val drift = loose * when { fire -> .092f; flower -> .068f; else -> .028f }
                val timeConstant = if (fire) 245f else 310f
                val damping = exp(-step / timeConstant)
                p.x += step * (p.vx * loose + touch.vx * impulse + drift * sin(phase))
                p.y += step * (p.vy * loose + touch.vy * impulse + drift * .7f * cos(phase * 1.3f))
                if (fire) {
                    if (p.primary) touch.swarmX = p.x
                    else p.x += (touch.swarmX - p.x) * step * .00045f
                }
                p.vx *= damping
                p.vy *= damping
                if (p.x < left) p.vx += .00044f * step
                if (p.x > right) p.vx -= .00044f * step

                // With the keyboard masked, project the contact onto its top edge. Leave
                // space to follow a downward flick before it slips behind the keys.
                var y = p.y
                if (!settings.inside) {
                    val offset = p.y - touch.originY
                    y = top - 30f + if (offset > 0f) offset * .24f else offset
                }
                // Only a few companions of a stationary tap venture beyond the keys.
                // Flicks retain their own direction, including horizontal and downward.
                if (settings.outside && touch.releasedAt != 0L && touch.travel < 2f && p.wander) {
                    val distance = maxOf(0f, y - top) + 84f + 42f * cos(p.phase)
                    val driftTime = minOf(age - 180f, (now - touch.releasedAt).toFloat())
                    y -= distance * ease(driftTime / (2300f + 420f * sin(p.phase)))
                }
                if (y > bottom) p.vy = -.08f
                drawParticle(this, p, y, age, phase)
            }
        }
        return particles.isNotEmpty()
    }

    private fun drawParticle(canvas: Canvas, p: Particle, y: Float, age: Float, phase: Float) {
        val fade = ease((lifetimeMs - p.delay - age) / (lifetimeMs * .42f))
        val pulse = if (fire) .74f + .26f * sin(phase + age * if (settings.motion == 2) .019f else .008f) else 1f
        val size = p.size * ease(age / 197f) * (1f + .18f * sin(age * .003f + p.phase))
        paint.color = 0xffffcf51.toInt()
        paint.alpha = (255 * fade * pulse).toInt()
        canvas.withSave {
            translate(p.x, y)
            if (settings.motion == 1) {
                // Spiral out from the fingertip, then orbit the drifting centre of each path.
                val radius = ease(age / 540f) * when { fire -> 30f; gummy -> 26f; else -> 20f }
                translate(cos(phase) * radius, sin(phase) * radius)
            }
            rotate(phase * 57.296f)
            scale(size, size)
            if (flower && p.primary) {
                val bloom = ease((age - 30f) / if (settings.motion == 2) 200f else 380f)
                repeat(5) {
                    rotate(72f)
                    stamp(this, p.sprite, -.33f * bloom, .82f)
                }
                drawCircle(0f, 0f, .105f, paint)
            } else if (gummy && p.primary && settings.motion == 2 && age > 480f) {
                val split = ease((age - 480f) / 370f)
                repeat(5) {
                    rotate(72f)
                    stamp(this, p.sprite, 1.2f * split, 1f - .58f * split)
                }
            } else {
                stamp(this, p.sprite, 0f, 1f)
            }
        }
    }

    private fun stamp(canvas: Canvas, bitmap: Bitmap, offset: Float, size: Float) {
        canvas.withSave {
            translate(0f, offset)
            val factor = size / bitmap.width
            scale(factor, factor)
            drawBitmap(bitmap, -.5f * bitmap.width, -.5f * bitmap.height, paint)
        }
    }

    private fun ease(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // Rasterize each palette entry once so animation only transforms small, reusable bitmaps.
    private fun makeSprite(rgb: Int): Bitmap {
        val side = ((if (fire) 52 else if (flower) 32 else 16) * dp).toInt().coerceIn(32, 128)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(side / 2f, side / 2f)
        canvas.scale(side / 20f, side / 20f)
        val dye = rgb or Color.BLACK
        val light = ColorUtils.blendARGB(dye, Color.WHITE, .65f)
        val shade = ColorUtils.blendARGB(dye, Color.BLACK, .4f)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        if (flower) {
            val petal = Path().apply {
                moveTo(.6f, 9.6f)
                cubicTo(-2f, 6f, -9f, 1f, -7.7f, -5f)
                cubicTo(-7f, -9.4f, -2.7f, -10.7f, -.7f, -7.7f)
                cubicTo(2.5f, -10.8f, 7.4f, -9.1f, 7.7f, -4.4f)
                cubicTo(8f, .5f, 4.2f, 4.6f, .6f, 9.6f)
                close()
            }
            brush.shader = LinearGradient(-5f, -9f, 3f, 9f, intArrayOf(light, dye, shade, dye, 0xffffe5a5.toInt()),
                floatArrayOf(0f, .26f, .62f, .86f, 1f), Shader.TileMode.CLAMP)
            canvas.drawPath(petal, brush)
            brush.shader = null
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = .62f
            brush.color = light
            brush.alpha = 175
            canvas.drawPath(petal, brush)
            petal.rewind()
            petal.moveTo(.6f, 9f)
            petal.quadTo(.8f, 1f, -1.1f, -5.7f)
            petal.moveTo(.2f, 6.5f)
            petal.quadTo(-3.5f, 1f, -4.4f, -3.9f)
            petal.moveTo(.4f, 7.4f)
            petal.quadTo(4.1f, .7f, 4.6f, -5f)
            brush.alpha = 110
            canvas.drawPath(petal, brush)
        } else if (fire) {
            brush.shader = RadialGradient(0f, 0f, 10f,
                intArrayOf(Color.WHITE, light, dye, ColorUtils.setAlphaComponent(dye, 130),
                    ColorUtils.setAlphaComponent(dye, 36), rgb),
                floatArrayOf(0f, .09f, .18f, .36f, .69f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, 10f, brush)
            brush.shader = null
            brush.color = 0xfffffde9.toInt()
            canvas.drawOval(-1.1f, -1.56f, 1.1f, 1.56f, brush)
        } else {
            brush.shader = RadialGradient(0f, 0f, 9.6f,
                intArrayOf(light, ColorUtils.setAlphaComponent(dye, 165), dye, shade, light),
                floatArrayOf(0f, .46f, .77f, .89f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, 9.6f, brush)
            brush.shader = null
            brush.style = Paint.Style.STROKE
            brush.strokeCap = Paint.Cap.ROUND
            brush.strokeWidth = 1.75f
            brush.color = Color.WHITE
            canvas.drawArc(-7.1f, -7.1f, 7.1f, 7.1f, 210f, 42f, false, brush)
            brush.strokeWidth = .96f
            brush.color = light
            canvas.drawArc(-7.7f, -7.7f, 7.7f, 7.7f, 18f, 59f, false, brush)
            brush.style = Paint.Style.FILL
            brush.color = Color.WHITE
            canvas.drawCircle(.9f, -7.1f, .86f, brush)
        }
        return bitmap
    }

    private companion object {
        const val MAX_PARTICLES = 85
    }
}
