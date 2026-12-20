package com.kazumaproject.core.ui.skin

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.core.graphics.withSave
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Pixel height shared by the empty and populated candidate layouts, anchored at the bottom. */
interface KeyboardSceneHost {
    val stableSceneHeight: Int
}

/** One backdrop spans the keyboard and its candidate strip. */
internal class NatureBackdrop(
    private val skin: NatureSkin,
    private val density: Float,
    private val floating: Boolean,
) : Drawable() {
    private val id = skin.id
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layer = Paint()
    private val outline = Path()
    private var radius = 0f
    private var unit = 1f
    private var base: Shader? = null
    private var sceneTop = 0f

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        // Only the clip follows the expanding strip. Keep the gradient and the artwork
        // in the same coordinate system as the keys, even on the first draw mid-input.
        val sceneHeight = when (id) {
            KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY -> {
                // A detached candidate strip leaves only the keys and bottom inset in these bounds.
                val stable = (callback as? KeyboardSceneHost)?.stableSceneHeight ?: 0
                if (stable > 0) minOf(h, stable.toFloat()) else h
            }
            else -> h
        }
        sceneTop = h - sceneHeight
        unit = minOf(density, w / 360f, sceneHeight / 44f)
        radius = minOf(16f * density, w / 2, h / 2)
        val bottom = if (floating) radius else 0f
        outline.rewind()
        outline.addRoundRect(0f, 0f, w, h, floatArrayOf(
            radius, radius, radius, radius, bottom, bottom, bottom, bottom,
        ), Path.Direction.CW)
        val colors = when (id) {
            KeyboardSkinId.SUMIRE_BLOOM -> colors(0xfff8f2ff, 0xffe8defa, 0xffd2bced)
            KeyboardSkinId.FIREFLY_NIGHT -> colors(0xff162d4a, 0xff0d263c, 0xff09323a)
            KeyboardSkinId.RAMUNE_GUMMY -> colors(0xffd5fbff, 0xffb4f2fc, 0xff87dce8)
            KeyboardSkinId.INDIGO_INK -> colors(0xfff6f3eb, 0xffb3d4d7, 0xff124668)
            KeyboardSkinId.NIGHT_SAKURA -> colors(0xff121829, 0xff42243f, 0xff913a66)
            KeyboardSkinId.JADE_INK -> colors(0xffeff6eb, 0xffb8e0cc, 0xff087464)
            KeyboardSkinId.INK_CUSTOM -> with(skin.palette) {
                intArrayOf(background, ColorUtils.blendARGB(background, specialKey, .2f))
            }
            else -> error("Unsupported nature skin $id")
        }
        // Keep the gradient stable on shorter previews.
        val extent = maxOf(sceneHeight, 240f * unit)
        base = LinearGradient(0f, 0f, extent * .35f, extent, colors, null, Shader.TileMode.CLAMP)
    }

    override fun getOutline(outline: Outline) {
        // Docked keyboards meet the navigation area with square bottom corners.
        val extra = if (floating) 0 else radius.toInt()
        outline.setRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom + extra, radius)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || layer.alpha == 0) return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        canvas.withSave {
            translate(bounds.left.toFloat(), bounds.top.toFloat())
            clipPath(outline)
            if (layer.alpha < 255 || layer.colorFilter != null) saveLayer(0f, 0f, w, h, layer)
            translate(0f, sceneTop)
            paint.alpha = 255
            paint.shader = base
            drawRect(0f, -sceneTop, w, h - sceneTop, paint)
            paint.shader = null

            scale(unit, unit)
            val width = w / unit
            val height = (h - sceneTop) / unit
            when (id) {
                KeyboardSkinId.SUMIRE_BLOOM -> {
                    drawLeaf(width - 38, 0f, -115f, .6f, paint)
                    drawLeaf(width - 34, 0f, 125f, .55f, paint)
                    drawViolet(width - 65, 2f, 9f, -20f, 155, paint)
                    drawViolet(width - 39, -3f, 19f, 14f, 170, paint)
                    drawViolet(width - 12, 4f, 13f, 27f, 145, paint)
                    if (height > 88) {
                        drawLeaf(39f, height + 4, 43f, .68f, paint)
                        drawViolet(12f, height, 29f, 17f, 140, paint)
                        drawViolet(width - 13, height + 2, 22f, -18f, 130, paint)
                    }
                }
                KeyboardSkinId.FIREFLY_NIGHT -> drawNight(width, height, paint)
                KeyboardSkinId.RAMUNE_GUMMY -> drawSoda(width, height, paint)
                else -> Unit
            }
        }
    }

    override fun getAlpha() = layer.alpha
    override fun setAlpha(alpha: Int) { layer.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        layer.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private fun colors(vararg values: Long) = IntArray(values.size) { values[it].toInt() }

private fun vector(data: String): Path = requireNotNull(PathParser.createPathFromPathData(data))

// Only read from these paths and shaders. Placement uses the canvas transform.
private object Violet {
    val petal = vector("M0 1C-13 -4 -39 -26 -28 -46Q-20 -61 -3 -56Q6 -53 10 -56Q29 -58 31 -38C36 -16 8 -2 0 1Z")
    val veins = vector("M-2 -2Q-23 -23 -20 -39M0 -2Q-3 -17 -1 -48M2 -4Q21 -21 18 -41")
    val throat = vector("M0 0Q-4 -14 -15 -21L-2 -10L-1 -28L2 -11L14 -22Q6 -12 0 0Z")
    val leaf = vector("M0 0Q-14 6 -19 -7C-25 -22 -10 -44 0 -53C7 -37 25 -26 20 -10Q16 3 0 0Z")
    val angles = floatArrayOf(-32f, 37f, -97f, 95f, 177f)
    val sizes = floatArrayOf(1f, .94f, .87f, .9f, .97f)
    val shades = arrayOf(
        colors(0xffb19bfe, 0xff8460d2, 0xff4b2397, 0xfff9e6ff),
        colors(0xffc7a0fc, 0xffa16aea, 0xff7340b0, 0xfffcf0ff),
        colors(0xffd9b9ff, 0xffb783f4, 0xff8c4fcd, 0xfffff1d0),
    ).map { LinearGradient(0f, -57f, 0f, 0f, it, null, Shader.TileMode.CLAMP) }
}

private fun Canvas.drawLeaf(x: Float, y: Float, rotation: Float, size: Float, paint: Paint) = withSave {
    translate(x, y)
    rotate(rotation)
    scale(size, size)
    paint.color = 0x80558e82.toInt()
    drawPath(Violet.leaf, paint)
    paint.color = 0x90ebfadb.toInt()
    paint.strokeWidth = 1.8f
    drawLine(0f, 5f, 0f, -44f, paint)
}

private fun Canvas.drawViolet(x: Float, y: Float, radius: Float, rotation: Float, opacity: Int, paint: Paint) = withSave {
    translate(x, y)
    rotate(rotation)
    scale(radius / 57, radius / 57)
    for (i in Violet.angles.indices) withSave {
        rotate(Violet.angles[i])
        scale(Violet.sizes[i], Violet.sizes[i])
        paint.alpha = opacity
        paint.shader = Violet.shades[i / 2]
        drawPath(Violet.petal, paint)
        paint.shader = null
        paint.color = 0x80592787.toInt()
        drawPath(Violet.throat, paint)
        paint.color = 0x98f4d6ff.toInt()
        paint.strokeWidth = 1.5f
        paint.style = Paint.Style.STROKE
        drawPath(Violet.veins, paint)
        drawPath(Violet.petal, paint)
        paint.style = Paint.Style.FILL
    }
    paint.color = 0xfffffbe0.toInt()
    drawCircle(0f, 0f, 9f, paint)
    paint.color = 0xfff2a62d.toInt()
    drawCircle(0f, 0f, 5.7f, paint)
}

/** The key supplies the rounded clip. Keep the motif clear of its centered label. */
internal fun drawBloomEnter(canvas: Canvas, bounds: RectF, paint: Paint) {
    val size = minOf(bounds.width(), bounds.height() * .72f)
    if (size <= 0f || paint.alpha == 0) return
    val shader = paint.shader
    val color = paint.color
    val style = paint.style
    val stroke = paint.strokeWidth
    paint.shader = null
    paint.style = Paint.Style.FILL
    canvas.withSave {
        if (paint.alpha < 255) saveLayerAlpha(bounds, paint.alpha)
        translate(bounds.right, bounds.bottom)
        scale(size / 82, size / 82)
        drawLeaf(-6f, 7f, -38f, .94f, paint)
        drawLeaf(-50f, 4f, -66f, .74f, paint)
        drawViolet(-22f, -6f, 28f, 14f, 230, paint)
        drawViolet(-64f, 2f, 19f, -16f, 195, paint)
    }
    paint.style = style
    paint.strokeWidth = stroke
    paint.color = color
    paint.shader = shader
}

private object Night {
    val haze = RadialGradient(0f, 0f, 1f, colors(0x9affffc9, 0x50adff93, 0x0098ff64), null, Shader.TileMode.CLAMP)
    val hills = vector("M0 17L55 10 92 14 130 11 199 18 244 7 266 9 302 0 333 8 352 6 422 18 460 8V40H0Z")
    val shore = vector("M0 12Q145 48 218 38T460 24V65H0Z")
}

private fun Canvas.drawNight(w: Float, h: Float, paint: Paint) {
    fun light(x: Float, y: Float, r: Float) = withSave {
        translate(x, y)
        scale(r, r)
        paint.alpha = 255
        paint.shader = Night.haze
        drawCircle(0f, 0f, 1f, paint)
        paint.shader = null
    }
    light(w * .76f, 8f, 26f)
    paint.color = 0xe6fffcdb.toInt()
    drawCircle(w * .76f, 8f, 6.4f, paint)
    withSave {
        translate(0f, if (h > 88) 18f else h * .46f)
        scale(w / 460, .55f)
        paint.color = 0x652c5872
        drawPath(Night.hills, paint)
    }
    for (i in 0..21) {
        paint.color = 0x8ee6fffd.toInt()
        drawCircle(w * ((i * 29) % 101) / 101, 2f + (i * 11) % 14, .65f, paint)
    }
    if (h > 88) {
        withSave {
            translate(0f, h - 39f)
            scale(w / 460, 1f)
            paint.color = 0x9215464c.toInt()
            drawPath(Night.shore, paint)
        }
        for (i in 0..8) {
            val x = w * ((i * 19 + 3) % 100) / 100
            val y = h * (.42f + (i * 31 % 58) / 100f)
            light(x, y, 9f)
            paint.color = 0xddeaffb0.toInt()
            drawCircle(x, y, 1.35f, paint)
        }
    }
}

private object Soda {
    val blue = bubble(colors(0xffd0ffff, 0xff6aeafd, 0xff28bded, 0xff1c9add, 0xff9ef9ff))
    val pink = bubble(colors(0xffffb6a7, 0xffff978a, 0xffff6784, 0xffff4779, 0xffffb4bd))
    val lemon = bubble(colors(0xffffffe5, 0xffffef96, 0xffffda57, 0xffffaf24, 0xfffff2a6))
    val clear = bubble(colors(0x00ffffff, 0x3dffffff, 0xa379d6f0, 0xb3fcffff))
    val shine = vector("M-38 -13Q-31 -35 -9 -38M5 42Q33 40 41 13")
    private fun bubble(stops: IntArray) = RadialGradient(0f, 0f, 50f, stops, null, Shader.TileMode.CLAMP)
}

private fun Canvas.drawSoda(w: Float, h: Float, paint: Paint) {
    fun bubble(x: Float, y: Float, radius: Float, shade: Shader) = withSave {
        translate(x, y)
        scale(radius / 50, radius / 50)
        paint.alpha = 185
        paint.shader = shade
        drawCircle(0f, 0f, 50f, paint)
        paint.shader = null
        paint.color = 0xbeffffff.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        drawCircle(0f, 0f, 49f, paint)
        paint.strokeWidth = 5f
        drawPath(Soda.shine, paint)
        paint.style = Paint.Style.FILL
    }
    bubble(w - 75, 5f, 10f, Soda.pink)
    bubble(w - 45, -2f, 21f, Soda.blue)
    bubble(w - 22, 8f, 8f, Soda.lemon)
    bubble(w - 100, 4f, 6f, Soda.clear)
    if (h > 88) {
        for (i in 0..11) {
            bubble(w * ((i * 19 + 3) % 100) / 100, h * (.36f + (i * 43 % 64) / 100f),
                5f + (i % 4) * 4, Soda.clear)
        }
    }
}
