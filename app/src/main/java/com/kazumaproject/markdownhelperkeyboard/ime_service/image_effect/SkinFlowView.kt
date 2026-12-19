package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** A shared, low-resolution pigment field. Every touch displaces the previous colours. */
internal class SkinFlowView(context: Context, val settings: SkinFlowSettings) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val board = Rect()
    private val screen = Rect()
    private val location = IntArray(2)
    private val scale = when (settings.strength) { 0 -> .72f; 2 -> 1.24f; else -> 1f }
    private val palette = when (settings.id) {
        KeyboardSkinId.NIGHT_SAKURA -> intArrayOf(0xf17796, 0xbb88d8, 0xffa071)
        KeyboardSkinId.JADE_INK -> intArrayOf(0x068273, 0x1964a7, 0x8eae3e)
        KeyboardSkinId.SUMIRE_BLOOM -> intArrayOf(0x8051da, 0xe861b2, 0x6a78fb)
        KeyboardSkinId.FIREFLY_NIGHT -> intArrayOf(0xf4f87b, 0x36ffc6, 0x60dbff)
        KeyboardSkinId.RAMUNE_GUMMY -> intArrayOf(0x0caedf, 0xff5dac, 0x996aff)
        else -> intArrayOf(0x103a72, 0x009d9e, 0x5746a4)
    }
    private val motifs = settings.id in setOf(KeyboardSkinId.SUMIRE_BLOOM,
        KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)

    private class Drop(val x: Float, val y: Float, val time: Long, val color: Int, val size: Float)
    private val drops = ArrayDeque<Drop>()
    private var turn = -1
    private var travel = 0f
    private var previous = 0L
    private var last = 0L
    private var cell = 1f
    private var cols = 0
    private var rows = 0
    private lateinit var image: Bitmap
    private lateinit var pixels: IntArray
    private lateinit var field: FloatArray
    private lateinit var next: FloatArray
    private lateinit var grain: FloatArray
    private lateinit var drift: FloatArray
    private lateinit var lift: FloatArray

    fun add(x: Float, y: Float, bounds: Rect, start: Boolean) {
        board.set(bounds)
        if (start) turn = (turn + 1) % palette.size
        last = android.os.SystemClock.uptimeMillis()
        if (drops.size == 24) drops.removeFirst()
        drops.addLast(Drop(x, y, last, palette[turn], scale * if (start) 1f else .55f))
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        screen.set(0, 0, w, h)
        cell = maxOf(2.6f * dp, w / 164f, h / 348f)
        cols = (w / cell).toInt().coerceAtLeast(3)
        rows = (h / cell).toInt().coerceAtLeast(3)
        image = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
        pixels = IntArray(cols * rows)
        field = FloatArray(pixels.size * 4)
        next = FloatArray(field.size)
        val random = Random(173)
        grain = FloatArray(pixels.size) { random.nextFloat() - .5f }
        drift = FloatArray(pixels.size)
        lift = FloatArray(pixels.size)
        // A curl field gives neighbouring fibres correlated but non-repeating motion.
        val potential = FloatArray(pixels.size)
        repeat(16) { n ->
            val frequency = .085f + n * .017f
            val angle = random.nextFloat() * 6.28f
            val ax = cos(angle) * frequency
            val ay = sin(angle) * frequency
            val offset = random.nextFloat() * 6.28f
            for (k in potential.indices) {
                potential[k] += sin(ax * (k % cols) + ay * (k / cols) + offset) / frequency
            }
        }
        for (k in cols + 1 until pixels.size - cols - 1) {
            drift[k] = (potential[k + cols] - potential[k - cols]) * .16f
            lift[k] = (potential[k - 1] - potential[k + 1]) * .16f
        }
    }

    // Backtrace the current, interpolating premultiplied channels together at wet boundaries.
    private fun transport(dt: Float, age: Float, top: Float) {
        val flush = ((age - 350f) / 1200f).coerceIn(0f, 1f)
        val decay = exp(-dt * if (settings.outside) .00062f else .002f)
        val pace = dt * dp / cell
        travel = (travel + pace * (.18f + .13f * flush)) % rows
        for (y in 1 until rows - 1) {
            val above = ((top - y * cell) / (180 * dp) + .5f).coerceIn(0f, 1f)
            val rise = if (settings.outside) .045f + .19f * above + .27f * flush else 0f
            val moving = (y + travel) % rows
            val weight = moving - moving.toInt()
            val row = moving.toInt() * cols
            val below = (row + cols) % pixels.size
            for (x in 1 until cols - 1) {
                val k = y * cols + x
                val dx = drift[row + x] * (1 - weight) + drift[below + x] * weight
                val dy = lift[row + x] * (1 - weight) + lift[below + x] * weight
                val a = (x - pace * (.133f * dx + .033f * drift[k])).coerceIn(0f, cols - 1.01f)
                val b = (y + pace * (rise + .115f * dy + .035f * lift[k] + .022f * grain[k]))
                    .coerceIn(0f, rows - 1.01f)
                val u = a - a.toInt()
                val v = b - b.toInt()
                val i = (b.toInt() * cols + a.toInt()) * 4
                val j = i + cols * 4
                for (c in 0..3) {
                    next[k * 4 + c] = decay * (
                        (field[i + c] * (1 - u) + field[i + 4 + c] * u) * (1 - v) +
                            (field[j + c] * (1 - u) + field[j + 4 + c] * u) * v)
                }
            }
        }
        val swap = field
        field = next
        next = swap
    }

    private fun bleed(drop: Drop, age: Float, dt: Float) {
        val r = (14 + 91 * (1 - exp(-age / 245f))) * dp * drop.size / cell
        val cx = (drop.x - location[0]) / cell
        val cy = (drop.y - location[1]) / cell
        val dose = (dt / 70f).coerceAtMost(.7f) * (1f - age / 550f)
        val swirl = settings.motion == 1
        val ripple = settings.motion == 2
        for (y in maxOf(1, (cy - r * 1.4f).toInt())..minOf(rows - 2, (cy + r * 1.4f).toInt())) {
            for (x in maxOf(1, (cx - r * 1.6f).toInt())..minOf(cols - 2, (cx + r * 1.6f).toInt())) {
                val k = y * cols + x
                val dx = (x - cx) / r
                val dy = (y - cy) / r
                val distance = sqrt(.72f * dx * dx + dy * dy) + .1f * drift[k] + .07f * grain[k]
                if (distance > 1.14f) continue
                val wave = when {
                    swirl -> .55f + .45f * sin(distance * 11 + age * .008f + dx * 4 + dy)
                    ripple -> .56f + .44f * cos(distance * 18 - age * .009f)
                    else -> .72f + .24f * lift[k]
                }
                val amount = (dose * wave * (1.14f - distance) * 2).coerceIn(0f, .86f)
                val i = k * 4
                val keep = 1 - amount
                field[i] = field[i] * keep + amount * Color.red(drop.color)
                field[i + 1] = field[i + 1] * keep + amount * Color.green(drop.color)
                field[i + 2] = field[i + 2] * keep + amount * Color.blue(drop.color)
                field[i + 3] = field[i + 3] * keep + amount
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (drops.isEmpty() || width <= 0 || height <= 0) return
        val now = android.os.SystemClock.uptimeMillis()
        val age = (now - last).toFloat()
        val dt = (now - previous).coerceIn(8, 42).toFloat()
        previous = now
        getLocationOnScreen(location)
        val top = (board.top - location[1]).toFloat()
        val bottom = (board.bottom - location[1]).toFloat()
        val duration = if (settings.outside) 1900f + height / dp * 3f else 1250f
        if (age >= duration) {
            drops.clear()
            field.fill(0f)
            return
        }
        val fade = ((duration - age) / 450f).coerceIn(0f, 1f)
        transport(dt, age, top)
        for (drop in drops) {
            val elapsed = (now - drop.time).toFloat()
            if (elapsed < 550) bleed(drop, elapsed, dt)
        }
        for (k in pixels.indices) {
            val i = k * 4
            val m = field[i + 3]
            if (m < .015f) {
                pixels[k] = 0
                continue
            }
            val edge = (m - .12f) * 30
            val density = (1.36f * m + .5f / (1 + edge * edge) + grain[k] * .08f).coerceIn(0f, 1f)
            val opacity = if (motifs) 52 else if (k / cols * cell < top) 176 else 96
            pixels[k] = Color.argb((opacity * density * fade).toInt(),
                (field[i] / m).toInt(), (field[i + 1] / m).toInt(), (field[i + 2] / m).toInt())
        }
        image.setPixels(pixels, 0, cols, 0, 0, cols, rows)
        canvas.withSave {
            clipRect((board.left - location[0]).toFloat(), if (settings.outside) 0f else top,
                (board.right - location[0]).toFloat(), if (settings.inside) bottom else top)
            drawBitmap(image, null, screen, null)
            if (motifs) for (drop in drops) drawMotifs(this, drop, (now - drop.time).toFloat(), fade)
        }
        postInvalidateOnAnimation()
    }

    private fun drawMotifs(canvas: Canvas, drop: Drop, age: Float, fade: Float) {
        val rise = age * (.045f + .00016f * age)
        if (rise > height / dp + 80) return
        repeat(6) { n ->
            val phase = n * 2.4f + age * if (settings.motion == 1) .008f else .002f
            val spread = minOf(1f, age / 360f) * (28 + n * 8) * drop.size
            val x = drop.x - location[0] + cos(phase) * dp * spread
            val y = drop.y - location[1] + (sin(phase) * spread - rise) * dp
            val radius = dp * drop.size * (5 + n % 3)
            paint.color = drop.color
            paint.alpha = (225 * fade).toInt()
            paint.style = Paint.Style.FILL
            when (settings.id) {
                KeyboardSkinId.SUMIRE_BLOOM -> canvas.withSave {
                    translate(x, y)
                    rotate(phase * 57f)
                    drawOval(-radius, -radius * .5f, radius, radius * .5f, paint)
                }
                KeyboardSkinId.FIREFLY_NIGHT -> {
                    for (ring in 4 downTo 1) {
                        paint.alpha = (200 * fade / (ring * ring)).toInt()
                        canvas.drawCircle(x, y, radius * ring * .6f, paint)
                    }
                }
                else -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp * 1.4f
                    canvas.drawCircle(x, y, radius, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = Color.WHITE
                    paint.alpha = (225 * fade).toInt()
                    canvas.drawCircle(x - radius * .35f, y - radius * .35f, dp, paint)
                }
            }
        }
    }
}
