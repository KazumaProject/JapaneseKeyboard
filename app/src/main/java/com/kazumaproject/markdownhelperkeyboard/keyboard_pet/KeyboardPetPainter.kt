package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.PathParser
import androidx.core.graphics.withSave
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Mutable per-view state shared by the preview and the keyboard. Times are in milliseconds. */
internal class PetPose {
    var time = 0L
    var deleting = false
    var blink = 0f
    var gx = 0f
    var gy = 0f
    var rush = 0f
    var twitch = 0f
    var nod = 0f
    var cuddle = 0f
    var tilt = 0f
    var sniff = 0f
    var glance = 0f
    var follow = 0f
    var yawn = 0f
    var lick = 0f
    var rise = 0f
    var lean = 0f
    var kick = 0f
    var tongueX = 0f
    var tongueY = 0f
    var tongueAmount = 0f

    var leftX = -10.5f
    var leftY = 2.75f
    var leftAmount = 0f
    var leftPhase = 0f
    var rightX = 8.2f
    var rightY = 3.05f
    var rightAmount = 0f
    var rightPhase = 0f
}

/**
 * Draws the selected pet about a point on the keyboard rim.
 * All coordinates (including touch targets) are in local units, rotations in radians.
 */
internal class KeyboardPetPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val outlines = HashMap<String, Path>()
    private val arm = Path()
    private val detail = Path()
    private var appearance: PetAppearance? = null
    private lateinit var coat: Coat

    private class Coat(style: PetAppearance) {
        val dog = style.kind == PetKind.DOG
        val pattern = style.pattern
        val fur = style.color or Color.BLACK
        val cream = if (dog) 0xFFFFF2D6.toInt() else 0xFFF6E9CB.toInt()
        val creamShade = if (dog) 0xFFF2D09B.toInt() else 0xFFD6B99A.toInt()
        val ink: Int
        val shade: Int
        val light: Int
        val ear: Int
        val earLining: Int
        val earLight: Int
        val crown: Int
        val mark: Int
        val blaze: Int

        init {
            if (dog && fur == style.kind.defaultColor) {
                ink = 0xFF48291D.toInt()
                shade = 0xFFC57535.toInt()
                light = 0xFFFFC46A.toInt()
                ear = 0xFFE68A39.toInt()
                earLining = 0xFF773E2B.toInt()
                earLight = 0xFFD8785B.toInt()
                crown = 0xFFFFDA8F.toInt()
            } else if (style.kind == PetKind.CAT && fur == style.kind.defaultColor) {
                ink = 0xFF252331.toInt()
                shade = 0xFF363549.toInt()
                light = 0xFF64647B.toInt()
                ear = fur
                earLining = 0xFFDA8580.toInt()
                earLight = light
                crown = 0xFF625D81.toInt()
            } else {
                val lime = style.kind == PetKind.CHAMELEON && fur == style.kind.defaultColor
                ink = if (lime) 0xFF25442D.toInt() else blendARGB(fur, 0xFF1B1520.toInt(), .83f)
                shade = if (lime) 0xFF58AA51.toInt() else blendARGB(fur, ink, .32f)
                light = if (lime) 0xFFBBDF58.toInt() else blendARGB(fur, cream, .35f)
                ear = if (dog) shade else fur
                earLining = if (dog) blendARGB(ear, ink, .5f) else 0xFFDA8580.toInt()
                earLight = blendARGB(ear, fur, .55f)
                crown = blendARGB(fur, cream, .22f)
            }
            val luminance = ColorUtils.calculateLuminance(fur)
            val dark = luminance < .23
            mark = blendARGB(fur, if (dark) cream else ink, if (dark) .44f else .68f)
            blaze = if (luminance < .72) cream else mark
        }
    }

    fun draw(canvas: Canvas, appearance: PetAppearance, pose: PetPose) {
        if (this.appearance != appearance) {
            coat = Coat(appearance)
            this.appearance = appearance
        }
        canvas.run {
            oval(6f, -2.2f, 23f, 1.78f, 0x2842261C)
            if (appearance.kind == PetKind.CHAMELEON) {
                chameleon(pose)
                return
            }
            withSave {
                clipRect(-38f, -61f, 62f, -2f)
                tail(pose)
            }
            torso()
            if (coat.dog) bandana(pose)
            paw(pose, false, pose.leftX, pose.leftY, pose.leftAmount, pose.leftPhase)
            paw(pose, true, pose.rightX, pose.rightY, pose.rightAmount, pose.rightPhase)
            head(pose)
        }
    }

    private inline fun Canvas.local(
        x: Float, y: Float, angle: Float = 0f, sx: Float = 1f, sy: Float = sx,
        draw: Canvas.() -> Unit,
    ) = withSave {
        translate(x, y)
        if (angle != 0f) rotate(angle * 57.29578f)
        if (sx != 1f || sy != 1f) scale(sx, sy)
        draw()
    }

    private fun brush(color: Int, width: Float = 0f): Paint {
        paint.color = color
        paint.style = if (width == 0f) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = width
        return paint
    }

    // Only literal contours enter the cache. Poses and arm extension use transforms
    // or the same rewound scratch paths, so typing cannot grow the cache.
    private fun contour(data: String): Path = outlines.getOrPut(data) {
        requireNotNull(PathParser.createPathFromPathData(data))
    }

    private fun Canvas.shape(data: String, color: Int, width: Float = 0f): Path {
        val path = contour(data)
        drawPath(path, brush(color))
        if (width > 0f) drawPath(path, brush(coat.ink, width))
        return path
    }

    private fun Canvas.line(data: String, color: Int, width: Float) {
        drawPath(contour(data), brush(color, width))
    }

    private fun Canvas.oval(x: Float, y: Float, rx: Float, ry: Float, color: Int) {
        drawOval(x - rx, y - ry, x + rx, y + ry, brush(color))
    }

    private fun Canvas.tail(pose: PetPose) {
        val swing = sin(pose.time * .004).toFloat() + sin(pose.time * .024).toFloat() *
            (pose.rush + pose.follow * .24f + pose.cuddle * .76f)
        val dog = coat.dog
        local(if (dog) 16f else 14f, if (dog) -2.4f else -4f, if (dog) .04f + swing * .106f else .05f + swing * .071f) {
            val edge = if (dog) {
                val tail = shape(
                    "M-1 -1Q4 -2 6 -6C1 -7 -3 -13 -2 -18L-3 -17Q-2 -23 4 -26L2 -26Q7 -30 14 -27" +
                        "L13 -28Q25 -24 24 -12L25 -13Q24 -5 17 -1Q11 3 3 4Z",
                    coat.fur, 1.06f
                )
                withSave {
                    clipPath(tail)
                    shape(
                        "M-6 -18L5 -32L18 -30L26 -22L25 -14Q23 -9 20 -8L21 -11C19 -9 17 -8 15 -8" +
                            "Q18 -16 11 -19L12 -20Q5 -21 3 -15Q1 -17 2 -19Q-1 -17 0 -11L-5 -15Z",
                        coat.cream
                    )
                    shape("M-2 -18Q0 -14 3 -13Q2 -19 9 -19C14 -19 16 -13 12 -9L14 -9Q12 -6 6 -4L-1 -8Z", coat.shade)
                    shape("M11 -17Q3 -16 7 -11L6 -13Q6 -9 3 -8L5 -6Q10 -6 11 -11L10 -10Q12 -11 11 -13L9 -14Z", coat.light)
                    line("M9 -16C3 -13 4 -6 11 -7Q14 -8 14 -11", coat.earLining, .85f)
                    shape("M7 2Q20 -1 24 -13L26 -4L22 1L8 6Z", coat.shade)
                }
                tail
            } else {
                val tail = shape(
                    "M-3 -6C17 -1 25 -18 16 -24C10 -27 9 -21 6 -23C2 -26 7 -33 14 -32C32 -30 31 4 4 5Z",
                    coat.fur, 1.02f
                )
                shape("M12 -31C5 -31 4 -24 7 -23Q10 -27 14 -25L12 -28L15 -28Z", coat.cream)
                line("M17 -29.5Q25 -26 25 -17", coat.light, .9f)
                tail
            }
            markings(edge) {
                when (coat.pattern) {
                    PetPattern.STRIPES -> shape(
                        "M12 -20Q20 -20 30 -16V-12Q22 -16 13 -16ZM12 -12Q21 -10 26 -4L22 0Q19 -7 11 -8Z",
                        coat.mark
                    )
                    PetPattern.PATCHES -> shape("M8 -31H31V-8Q21 -12 14 -7Z", coat.blaze)
                    PetPattern.SPOTS -> {
                        oval(22f, -16f, 2.6f, 3.1f, coat.mark)
                        oval(18.5f, -7.2f, 2.2f, 2.4f, coat.mark)
                    }
                    PetPattern.PLAIN -> Unit
                }
            }
        }
    }

    private fun Canvas.torso() {
        shape("M-17 -2Q-19 -15 -10 -19Q7 -25 18 -19Q25 -12 22 -2Z", coat.shade, 1.18f)
        val rump = shape("M-3 -17Q8 -22 16 -17L15 -19Q24 -13 21 -2H6Z", coat.fur)
        markings(rump) {
            when (coat.pattern) {
                PetPattern.STRIPES -> shape("M26 -16L12 -11L25 -12ZM25 -9L13 -6L25 -5Z", coat.mark)
                PetPattern.PATCHES -> oval(12f, -4f, 6.5f, 7f, coat.blaze)
                PetPattern.SPOTS -> {
                    oval(18f, -10f, 2.1f, 2.7f, coat.mark)
                    oval(13.4f, -5.7f, 1.9f, 2.4f, coat.mark)
                }
                PetPattern.PLAIN -> Unit
            }
        }
        shape("M-7 -13L6 -13L5 -6L3 -7L.3 -2L-2 -5L-4 -3L-6 -7Z", coat.creamShade)
    }

    private fun Canvas.bandana(pose: PetPose) {
        local(0f, -11f + pose.rise - pose.nod * .5f, pose.tilt * .1f) {
            shape("M-16 -2Q-5 4 16 -3L15 2Q9 5 -1 8L-14 3Z", 0xFFCB422C.toInt(), .9f)
            shape("M-11 1Q-6 4 6 3L-1 6Z", 0xFFEE6241.toInt())
            local(16f, .3f, -.1f + pose.kick * .26f) {
                shape("M-3 0Q7 -4 9 -1L6 1L9 4Q4 5 1 2Z", 0xFFD44C33.toInt(), .9f)
                shape("M-2 0C-2 -4 3 -3 3 0Q3 4 0 3Q-2 3 -2 0Z", 0xFFF16644.toInt(), .85f)
            }
        }
    }

    private inline fun Canvas.markings(edge: Path, draw: Canvas.() -> Unit) {
        if (coat.pattern == PetPattern.PLAIN) return
        withSave {
            clipPath(edge)
            draw()
        }
    }

    private fun Canvas.paw(
        pose: PetPose, near: Boolean, x: Float, y: Float, amount: Float, phase: Float,
    ) {
        val shoulderX = when {
            coat.dog -> if (near) 12f else -12f
            near -> 8f
            else -> -7.2f
        } - pose.nod * .64f
        val shoulderY = (if (near) -12.9f else -10.7f) + pose.nod * .66f
        val dx = x - shoulderX
        val dy = y - shoulderY
        val length = hypot(dx, dy)
        val angle = -atan2(dx, dy)
        val stretch = ((length - 15f) / 79f).coerceIn(0f, 1f)
        val bend = (if (near) 1f else -1f) *
            (1.6f + minOf(12f, length * .121f) * sin(phase * 2.6f))
        val toe = if (near || coat.dog) coat.cream else coat.shade
        oval(x, y + 2.08f, 5f, 2.42f, 0x28713715)
        local(shoulderX, shoulderY, angle) {
            // Extend from the shoulder, tapering the sleeve while the paw stays full size.
            arm.rewind()
            arm.moveTo(-4.8f, -1f)
            arm.quadTo(bend - 4.4f, length * .42f, -3.06f, length - .1f)
            arm.lineTo(3.1f, length - .1f)
            arm.quadTo(bend + 4.6f, length * .42f, 4.8f, -1.1f)
            arm.quadTo(3f, -4.6f, .8f, -4.6f)
            if (!near) arm.quadTo(-4.2f, -4.6f, -4.8f, -1f)
            withSave {
                scale(1f - .33f * stretch, 1f)
                drawPath(arm, brush(if (near) coat.fur else coat.shade))
                drawPath(arm, brush(coat.ink, 1.06f + .31f * stretch))
                clipPath(arm)
                detail.rewind()
                detail.moveTo(-3.5f, -1f)
                detail.quadTo(bend - 3.4f, length * .42f, -2.37f, length)
                val shadow = if (near) coat.shade else coat.ink
                drawPath(detail, brush(ColorUtils.setAlphaComponent(shadow, 156), 1.35f))
                detail.rewind()
                detail.moveTo(3.65f, 0f)
                detail.quadTo(bend + 3.85f, length * .42f, 2.5f, length)
                drawPath(detail, brush(if (near) coat.light else coat.fur, .91f))
                if (near || coat.dog) {
                    translate(0f, length)
                    shape(if (coat.dog) "M-7 -12L-2 -9L-3 -11L3 -8L7 -10V4H-7Z" else "M-6 -6Q-1 -4 1 -5L.4 -4L5 -5L7 5H-6Z", toe)
                }
            }

            val width = 1.08f + .1f * amount + .1f * pose.lean * (1f - amount)
            local(0f, length, -angle * .24f - .04f, width, 1f - .045f * amount) {
                shape(
                    "M-3 -2.6Q-5.8 -1.5 -5.5 1.3Q-5.6 3.2 -3.1 3.48Q-.5 4.27 2.4 3.44Q5 3.12 4.48 .35" +
                        "Q4.6 -1.37 3 -2.6",
                    toe, 1.12f
                )
                val shadow = if (near || coat.dog) coat.creamShade else coat.fur
                shape("M-5 .1Q-3 3 3 2Q1 3.66 -3.1 2.97Q-5.3 2.5 -5 .1", shadow)
                line("M-2.83 3Q-3.44 1.83 -2.52 .61M.85 3.26Q.42 2 .94 1", coat.ink, .63f)
            }
        }
    }

    private fun Canvas.head(pose: PetPose) {
        val dog = coat.dog
        val swell = sin(pose.time * .0031 + .45).toFloat()
        val jiggle = sin(pose.time * .031).toFloat() * pose.rush
        val look = pose.glance * (if (dog) .91f else 1f)
        val x = -1.65f + pose.gx * pose.lean * (if (dog) 3f else 4.8f) +
            look * 1.68f + .91f * pose.tilt + .68f * jiggle
        val height = if (dog) {
            -25.7f - 2f * pose.rise + swell * .5f + pose.sniff * .4f + pose.nod * 1.6f
        } else {
            -23.1f + pose.nod * 2.06f + pose.gy * pose.lean * .81f - .57f * look + swell * .67f
        }
        val y = height - pose.cuddle * 1.61f - pose.rush * .54f + (if (pose.deleting) 1.2f else 0f)
        val roll = -.05f + .185f * pose.tilt + .067f * pose.glance +
            (if (dog) .096f else .21f) * pose.gx * pose.lean + jiggle * .051f
        val spring = .062f * pose.cuddle
        val sx = (if (dog) 1f else .94f) + spring * .65f
        val sy = (if (dog) 1f else 1.026f) - spring
        local(x, y, roll, sx, sy) {
            if (dog) {
                dogFace(pose)
                translate(0f, 2f)
            } else {
                catFace(pose)
            }
            mouth(pose, look)
            eye(pose, -1f, look, roll)
            eye(pose, 1f, look, roll)
        }
    }

    private fun Canvas.catFace(pose: PetPose) {
        for (index in 0..1) {
            val side = if (index == 0) -1f else 1f
            val bend = .04f + pose.lean * .1f + pose.gx * pose.lean * side * .13f +
                pose.twitch * (if (side > 0f) .93f else -.56f) + pose.rush * .16f -
                pose.cuddle * .18f + (if (pose.deleting) .75f else 0f) + pose.nod * .045f
            local(side * 12f, -11f, side * bend, side, 1f) {
                val patch = side < 0f && coat.pattern == PetPattern.PATCHES
                shape("M-7 -3Q-4 -12 5 -19.7Q8 -21.2 8.6 -16Q10 -8 7 3L1 1Z", if (patch) coat.blaze else coat.ear, 1.36f)
                shape("M-1.4 -6Q1 -12 6.1 -16.2Q7.5 -11.7 5.6 -4L2 -3Z", coat.earLining)
                shape("M-.3 -6L2 -10L2 -8L4 -10L3 -7L6 -7L5 -3Z", coat.shade)
                line("M-.3 -12Q3 -17 5.3 -18", coat.light, .95f)
            }
        }
        val face = shape(
            "M-19 -9Q-15 -17 -5 -18L-7 -20Q-1 -20 2 -18L1 -21Q7 -20 9 -17Q18 -15 21 -6" +
                "C22 -3 22 -1 24 1L22 1Q24 5 25 6L21 6Q19 12 11 14L13 15Q7 17 1 16Q-6 17 -13 14" +
                "L-12 13Q-20 11 -21 7L-25 7Q-23 5 -22 2L-24 2Q-22 0 -22 -2Q-21 -6 -19 -9",
            coat.fur, 1.27f
        )
        shape(
            "M-21 2C-20 -6 -12 -14 -4 -14L-6 -15Q-1 -16 4 -14L2 -16Q14 -15 20 -6Q17 -14 8 -16" +
                "L3 -19L3 -16L-4 -19L-3 -17Q-15 -15 -18 -10Q-21 -5 -21 2",
            coat.crown
        )
        shape("M-20 4Q-15 13 -6 12L-8 10Q-2 13 3 12Q16 11 21 4C20 10 14 13 9 13L11 14.5Q5 16 0 15C-12 16 -20 10 -20 4", coat.shade)
        faceMarkings(face)
        for (index in 0..1) {
            val side = if (index == 0) -1f else 1f
            local(side * 17.1f, 5f, side * .06f, side, 1f) {
                line("M.5 .6Q6 -1 11 -2M0 2Q7 2 9 4", coat.ink, .83f)
                line("M.5 .45L5.2 -.78M.5 1.9L5 2.8", 0xFFF1DABC.toInt(), .61f)
            }
        }
    }

    private fun Canvas.dogFace(pose: PetPose) {
        for (index in 0..1) {
            val side = if (index == 0) -1f else 1f
            val bend = .025f + pose.kick * .26f + pose.cuddle * .68f + (if (pose.deleting) .44f else 0f) +
                .14f * pose.follow * maxOf(0f, side * pose.gx) + pose.twitch * side * .35f
            local(13.2f * side, -10.9f, side * bend, side * .97f, .87f) {
                val patch = side < 0f && coat.pattern == PetPattern.PATCHES
                val ear = shape(
                    "M-7 -2C-6 -7 -1 -13 3.5 -15C5 -16 7 -15 7.7 -12Q10 -4 7 5Z",
                    if (patch) coat.blaze else coat.ear, 1.16f
                )
                clipPath(ear)
                shape("M-6 -5Q2 -16 5 -14Q7 -13 7 -8Q4 -12 -3 -3Z", coat.light)
                shape("M-2 -5Q0 -9 4 -12Q5 -13 6 -12Q8 -4 6 1Z", coat.earLining)
                shape("M-1 -3Q2 -9 5 -10Q6 -6 4 0Z", coat.earLight)
                shape("M-3 -4L-.5 -7L-.5 -5L2 -8L1.5 -5L4 -6.5L3 -4L6 -5L4 0Z", coat.cream)
                shape("M8 -11Q7 -13 6.5 -11Q9 -1 4 2L9 5Z", coat.shade)
            }
        }
        val face = shape(
            "M-21.5 -3C-20 -10 -14 -16 -4 -17.4L-5 -18Q-3 -19 -1 -18Q1 -19 4 -18.5L3 -17.5" +
                "Q8 -18 13.5 -14.4C19 -11 21.5 -6 22 -1.5Q22 1 24 3L23 2Q23 5 24.5 6L23.5 6" +
                "Q23 9 21 10L22 10Q19 15 14 16L15 16Q9 19 1 19Q-7 19 -14 16L-13 16Q-19 15 -22 11" +
                "L-21 11Q-24 9 -24 6L-23 6Q-25 4 -24 2L-23 2Q-23 0 -21.5 -3Z",
            coat.fur, 1.1f
        )
        withSave {
            clipPath(face)
            shape("M-25 -1Q-17 -17 -1 -15L-2 -16Q9 -17 20 -5L19 -18L0 -23L-16 -21Z", coat.light)
            shape("M-26 2Q-16 4 -10 6Q-3 6 0 1Q6 8 13 4Q20 1 21 -5L26 3V23H-27Z", coat.shade)
            shape(
                "M-25 4Q-22 2 -18 4C-13 5 -10 7 -7 6Q-3 3 0 3Q4 3 7 6Q10 7 17 4Q22 2 25 4" +
                    "L26 16L12 22H-26Z", coat.cream
            )
            shape("M-25 6Q-21 11 -16 13L-17 11Q-11 17 -1 17C7 17 15 15 19 10L19 12Q24 9 25 4L26 13L13 23L-23 20Z", coat.creamShade)
        }
        faceMarkings(face)
        for (index in 0..1) {
            val side = if (index == 0) -1f else 1f
            local(9.7f * side + pose.gx * pose.follow * .6f, -8f - pose.follow * .4f, .12f * side, side, 1f) {
                shape("M-2 0Q-1 -1.5 1 -1.2Q3 -1 2.6 .6Q.3 1.3 -2 0", coat.crown)
            }
        }
    }

    private fun Canvas.faceMarkings(face: Path) = markings(face) {
        when (coat.pattern) {
            PetPattern.STRIPES -> {
                shape("M-4 -22Q-2 -8 0 -6Q3 -9 4 -22Z", coat.mark)
                for (index in 0..1) {
                    val side = if (index == 0) -1f else 1f
                    local(0f, 0f, sx = side, sy = 1f) {
                        shape("M7 -21Q6 -14 5.5 -9Q10 -11 13 -19Z", coat.mark)
                        shape("M24 -6L15 -1Q19 .5 24 -1ZM24 1L15 4Q19 6 24 5Z", coat.mark)
                    }
                }
            }
            PetPattern.PATCHES -> {
                shape("M-26 -21H-6C-1 -13 -6 -10 -2 -4Q0 1 -6 6Q-12 11 -23 5Z", coat.blaze)
                shape("M9 -19Q5 -10 14 -8Q20 -6 19 1L24 2V-16Z", coat.mark)
            }
            PetPattern.SPOTS -> {
                oval(-12f, -12.6f, 4.4f, 3.8f, coat.mark)
                oval(-3f, -9.6f, 2.4f, 2.5f, coat.mark)
                oval(17.7f, 4f, 3.3f, 4f, coat.mark)
                oval(12f, 8.1f, 1.65f, 1.8f, coat.mark)
                oval(-18.5f, 1f, 2.2f, 2.7f, coat.mark)
            }
            PetPattern.PLAIN -> Unit
        }
    }

    private fun Canvas.eye(pose: PetPose, side: Float, look: Float, roll: Float) {
        val dog = coat.dog
        val ink = if (dog) 0xFF4C2C24.toInt() else 0xFF221C29.toInt()
        val closure = (pose.blink * 1.21f).coerceIn(0f, 1f)
        val x = side * 8.25f + pose.gx * pose.follow * 1.36f + look * 1.2f
        val y = (if (side < 0f) -.85f else -1.42f) +
            pose.gy * pose.follow * .67f - look * .52f + pose.cuddle * .73f
        local(x, y, -side * .099f) {
            if (closure > .94f) {
                when {
                    pose.deleting -> {
                        scale(side, 1f)
                        line("M3 -3Q1 -.6 -4 .5L3 2.8", ink, 1.86f)
                    }
                    pose.cuddle > .04f -> {
                        line("M-5 1Q-1 -4.3 5 .6", ink, 1.82f)
                        if (!dog) line("M-4 1Q0 -2.6 4 .68", 0xFFFFE6AA.toInt(), .95f)
                    }
                    else -> line("M-5 0Q-.4 2.5 5 .1", ink, 1.68f)
                }
                return@local
            }

            // The lids move across the pupil without scaling it.
            val wide = 1f + pose.follow * .12f + .13f * pose.rush
            val rx = (if (side < 0f) 5.85f else 6.26f) * wide
            val ry = (if (side < 0f) 6.1f else 6.58f) * wide
            val width = rx * (1f - closure * .21f)
            val height = ry * (1f - closure)
            val offset = closure * 1.12f
            detail.rewind()
            detail.addOval(-width, offset - height, width, offset + height, Path.Direction.CW)
            drawPath(detail, brush(0xFFFFF8DF.toInt()))
            drawPath(detail, brush(ink, .72f))
            clipPath(detail)
            val rest = .03f * (1f - pose.follow)
            val gx = (pose.follow * pose.gx + look * .98f - rest).coerceIn(-1f, 1f)
            val gy = (pose.follow * pose.gy - .62f * look + .055f).coerceIn(-.9f, 1f)
            val distance = maxOf(1f, hypot(gx, gy))
            val cx = (gx * cos(roll) + gy * sin(roll)) * rx * .601f / distance - side * .41f
            val cy = (gy * cos(roll) - gx * sin(roll)) * ry * .635f / distance - .12f
            val r = 2.02f - .49f * pose.rush - .2f * pose.follow
            oval(cx, cy, r, r * 1.08f, 0xFF211C20.toInt())
            if (dog) oval(cx - .67f, cy - 1f, .42f, .36f, 0xFFFFFBEF.toInt())
        }
    }

    private fun Canvas.mouth(pose: PetPose, look: Float) {
        val dog = coat.dog
        val awe = minOf(1f, pose.follow * .68f + look * .59f + pose.rush * .8f + pose.yawn * 1.35f)
        val x = 1.74f * pose.gx * pose.follow + 1.87f * look
        val y = 6.26f + pose.gy * pose.follow * 1.5f -
            look * .55f + pose.sniff * .48f + .21f * pose.nod
        local(x, y) {
            if (dog) {
                shape("M-2 -.9Q-2 -1.8 0 -1.8Q2.4 -1.8 2 -.6Q1 .9 0 .9Q-1 .9 -2 -.9Z", 0xFF392320.toInt())
            } else {
                shape("M-1.32 -1.45Q0 -2.14 1.27 -1.45L0 -.23Z", 0xFFBF8376.toInt(), .45f)
            }
            translate(0f, if (dog) 2.06f else 1.72f)
            when {
                pose.deleting -> line("M-3 1Q-1 -1 .2 .2Q1.6 1 3 -.3", if (dog) coat.ink else 0xFF171320.toInt(), 1.44f)
                pose.cuddle > .03f -> smile(pose)
                awe > .14f && (pose.rush > 0f || pose.yawn > 0f || (!dog && look > .15f)) -> {
                    val r = 1.2f + awe * 1.39f
                    val h = 1.08f + awe * 1.95f
                    oval(0f, 1.14f, r, h, 0xFF5F2639.toInt())
                    drawOval(-r, 1.14f - h, r, 1.14f + h, brush(0xFF241521.toInt(), .88f))
                    oval(.04f, 1.78f + awe * .66f, r * .65f, r * .39f, 0xFFEF9372.toInt())
                }
                dog -> line("M-2.25 0Q-.8 .6 0 -.2Q1.2 .6 2.25 0", 0xFF39221A.toInt(), .82f)
                else -> line("M-2 .1Q-.9 .51 0 -.14Q.71 .51 1.97 .05", 0xFF191622.toInt(), .93f)
            }
        }
    }

    private fun Canvas.smile(pose: PetPose) {
        val open = if (coat.dog) .65f + pose.cuddle * .45f else .24f + pose.cuddle * .66f
        local(0f, 0f, sx = 1f + pose.cuddle * .16f, sy = open) {
            shape("M-3 .2Q-.5 1 3.1 .1Q3 5 0 5Q-2.7 5 -3 .2Z", 0xFF562437.toInt(), 1.02f)
            shape("M-2 3Q-.8 1.3 2.2 2.5Q0 6 -2 3", 0xFFF3886F.toInt())
        }
        if (coat.dog && pose.lick > 0f) {
            local(0f, 1f, .14f, 1f, pose.lick) {
                shape("M-1 1Q1 -1 3 -.6C6 2 5.4 6.8 2 6.15Q-1.3 6 -1 1", 0xFFF88B75.toInt(), .76f)
                line("M2 .8L2.6 3.1", 0xFFCB5A4E.toInt(), .57f)
            }
        }
        line("M-4.6 -.5Q-2.1 1.12 0 -.47Q2 1 4.5 -.64", coat.ink, 1.04f)
    }

    /** Keep the feet on the rim. Only the tongue follows the touch, from the moving mouth. */
    private fun Canvas.chameleon(pose: PetPose) {
        // Artwork uses a wider grid than the paw-based rig.
        val scale = .265f
        val originX = -3f
        val headX = -15f + 7f * pose.gx * pose.follow + 5f * pose.glance
        val headY = -85f + 4f * pose.nod - 4f * pose.cuddle + sin(pose.time * .0038).toFloat() * 1.7f
        val roll = .016f + .13f * pose.tilt + .09f * pose.gx * pose.follow
        val mouthX = -22f
        val mouthY = 36f
        local(originX, 0f, sx = scale) {
            withSave {
                clipRect(-60f, -115f, 180f, 0f)
                val body = shape(
                    "M-42 0Q-42 -65 -5 -81L3 -95L13 -87L22 -97L30 -86L43 -90L49 -78L62 -81L64 -70" +
                        "Q104 -48 104 0Z", coat.shade, 3.5f
                )
                clipPath(body)
                shape("M-16 -76Q27 -90 69 -59L82 -95L20 -123L-22 -98Z", 0xFFEDB94E.toInt())
                shape("M26 -89Q43 -51 21 -28Q54 -42 47 -91M55 -79Q70 -41 44 -24Q81 -32 70 -67Z", coat.ink)
                shape("M-60 -38Q-15 9 55 -37L89 7L-63 9Z", coat.light)
            }
            withSave {
                clipRect(-60f, -115f, 180f, 0f)
                val swing = sin(pose.time * .003).toFloat() * .12f + .17f * pose.kick
                local(100f, -42f, swing, .96f) {
                    val spiral = "M-43 29C3 61 52 29 45 -11C39 -51 -18 -50 -22 -11C-25 16 9 20 12 -1Q13 -10 4 -11"
                    line(spiral, coat.ink, 24f)
                    line(spiral, coat.fur, 17f)
                    line("M-13 35Q41 37 43 -11C39 -45 -8 -51 -19 -18", coat.light, 3.4f)
                }
            }
            for (i in 0..1) {
                val side = if (i == 0) -1f else 1f
                local(side * 49f, 0f, side * .06f, side, 1f) {
                    shape("M-16 2Q-22 -18 -8 -28Q5 -37 19 -14L23 -5Q6 15 -16 2", coat.fur, 3f)
                    for (toe in -1..1) {
                        local(toe * 11f, if (toe == 0) 3f else 0f, -toe * .32f) {
                            shape("M-7 -5Q-9 0 -6 8C-3 15 7 12 7 4L7 -5", coat.light, 2.9f)
                        }
                    }
                }
            }
            local(headX, headY, roll) {
                chameleonFace(pose)
                val open = maxOf(minOf(1f, pose.tongueAmount * 5f), pose.cuddle * .65f)
                if (open > 0f) local(mouthX, mouthY, sy = open) {
                    shape("M-29 -1Q-12 -10 16 -5L28 -3Q2 28 -29 -1Z", 0xFF652632.toInt(), 2.4f)
                    shape("M-15 4Q-4 -1 15 5Q0 16 -15 4", 0xFFE27675.toInt())
                }
            }
            if (pose.tongueAmount > 0f) {
                val x = headX + mouthX * cos(roll) - mouthY * sin(roll)
                val y = headY + mouthX * sin(roll) + mouthY * cos(roll)
                val targetX = (pose.tongueX - originX) / scale
                tongue(x, y, targetX - x, pose.tongueY / scale - y, pose.tongueAmount)
            }
        }
    }

    private fun Canvas.chameleonFace(pose: PetPose) {
        val face = shape(
            "M-86 0C-92 -27 -73 -48 -49 -46C-29 -53 -21 -54 -10 -51Q16 -75 47 -76Q58 -75 60 -61" +
                "L67 -30C86 2 83 36 57 52Q27 72 -28 62C-55 59 -78 49 -84 34Q-93 21 -86 0Z",
            coat.fur, 3.7f
        )
        withSave {
            clipPath(face)
            shape("M-56 -45Q-32 -57 -9 -43Q28 -63 57 -54L59 -77H0L-50 -58Z", coat.light)
            shape("M57 -59Q60 -16 46 15L45 7Q40 18 26 24L72 32L91 6Z", coat.shade)
            when (coat.pattern) {
                PetPattern.PLAIN -> Unit
                PetPattern.STRIPES -> shape("M7 -73L4 -40L24 -77ZM36 -80L22 -43L55 -72Z", coat.mark)
                PetPattern.PATCHES -> shape("M9 -78Q6 -44 39 -44T78 -17V-90Z", coat.blaze)
                PetPattern.SPOTS -> {
                    oval(27f, -57f, 6.4f, 5.8f, coat.mark)
                    oval(45f, -47f, 8f, 7.2f, coat.mark)
                    oval(48f, -63f, 4.1f, 4.1f, coat.mark)
                }
            }
            shape("M-92 19C-65 31 -27 36 7 29Q43 24 79 4C83 47 57 75 -4 77Q-91 72 -92 19Z", 0xFFF8E68C.toInt())
            shape("M-85 35Q-40 66 11 54Q57 48 75 19L72 62L12 77L-66 68Z", 0xFFDFBB57.toInt())
        }
        oval(56f, -19f, 4f, 4f, coat.light)
        oval(63f, -7f, 3f, 3f, coat.light)
        oval(51f, -9f, 2f, 2f, coat.light)
        for (i in 0..1) {
            val side = if (i == 0) -1f else 1f
            local(if (i == 0) -54f else 13f, if (i == 0) -13f else -16f, sx = if (i == 0) .88f else 1f) {
                oval(0f, 1f, 36f, 37f, coat.ink)
                oval(0f, 1f, 33f, 34f, coat.shade)
                oval(-.7f, -2f, 32f, 33f, coat.light)
                line("M-22 -22Q-9 -37 15 -25", 0xFFF2F294.toInt(), 3f)
                val blink = minOf(1f, pose.blink * 1.2f)
                if (blink > .94f) {
                    line(if (pose.cuddle > 0f) "M-17 1Q0 -16 17 1" else "M-17 0Q0 9 17 0", coat.ink, 5f)
                } else {
                    val h = 25f * (1f - blink)
                    detail.rewind()
                    detail.addOval(-24f, -1f - h, 24f, -1f + h, Path.Direction.CW)
                    drawPath(detail, brush(0xFFFFFBEE.toInt()))
                    drawPath(detail, brush(coat.ink, 3f))
                    // The eyes wander independently until a key catches their attention.
                    val wander = .16f * side * sin(pose.time * .003 + 2 * side).toFloat()
                    val gx = pose.gx * pose.follow + (pose.glance + wander) * (1f - pose.follow)
                    val gy = pose.gy * pose.follow - .36f * pose.glance
                    val travel = 14f / maxOf(1f, hypot(gx, gy))
                    val x = gx * travel - side * 2f
                    val y = gy * travel - 1f
                    clipPath(detail)
                    oval(x, y, 10.5f, 11f, 0xFF1D342B.toInt())
                    oval(x - 3f, y - 5f, 2f, 1.8f, Color.WHITE)
                }
            }
        }
        line("M38 17L40 13M44 17L46 13M50 17L52 13M-79 18L-77 15M-75 18L-73 15", 0xFFED9359.toInt(), 2f)
        oval(-40f, 14f, 1.9f, 2.7f, coat.ink)
        oval(-28f, 14f, 1.9f, 2.7f, coat.ink)
        line("M-72 26C-57 35 -8 42 35 25M33 23Q37 23 38 27", coat.ink, 3.2f)
    }

    private fun Canvas.tongue(x: Float, y: Float, dx: Float, dy: Float, amount: Float) {
        val length = hypot(dx, dy) * amount
        if (length < 1f) return
        val bend = minOf(23f, length * .088f) * (if (dx > 0) 1f else -1f) *
            (1f + sin(amount * 3.14f) * .8f)
        val width = minOf(1f, length / 18f)
        val edge = 0xFF803140.toInt()
        val pink = 0xFFFC8891.toInt()
        local(x, y, -atan2(dx, dy)) {
            detail.rewind()
            detail.moveTo(0f, 0f)
            detail.quadTo(bend, length * .38f, 0f, length)
            drawPath(detail, brush(edge, 13.5f * width))
            drawPath(detail, brush(pink, 9f * width))
            local(0f, length, sx = width) {
                oval(0f, 0f, 11.5f, 11.5f, edge)
                oval(0f, 0f, 9f, 9f, pink)
                oval(-3f, 0f, 2.5f, 4f, 0xFFFFCFBD.toInt())
            }
        }
    }
}
