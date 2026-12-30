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
 * Draws Susu and Mugi about the point between their paws, on the keyboard rim.
 * All coordinates (including paw targets) are in local units, rotations in radians.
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
        val cream = if (dog) 0xFFFFF0CE.toInt() else 0xFFF6E9CB.toInt()
        val creamShade = if (dog) 0xFFDFB67F.toInt() else 0xFFD6B99A.toInt()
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
            // Preserve the two original palettes, including Mugi's russet ears.
            if (dog && fur == style.kind.defaultColor) {
                ink = 0xFF4C2F24.toInt()
                shade = 0xFFBC5D2C.toInt()
                light = 0xFFFFC666.toInt()
                ear = 0xFFB95927.toInt()
                earLining = 0xFF813522.toInt()
                earLight = 0xFFDC732F.toInt()
                crown = 0xFFFFB446.toInt()
            } else if (!dog && fur == style.kind.defaultColor) {
                ink = 0xFF252331.toInt()
                shade = 0xFF363549.toInt()
                light = 0xFF64647B.toInt()
                ear = fur
                earLining = 0xFFDA8580.toInt()
                earLight = light
                crown = 0xFF625D81.toInt()
            } else {
                ink = blendARGB(fur, 0xFF1B1520.toInt(), .83f)
                shade = blendARGB(fur, ink, .32f)
                light = blendARGB(fur, cream, .35f)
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
            withSave {
                clipRect(-38f, -61f, 62f, -2f)
                tail(pose)
            }
            torso()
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
        local(14f, if (dog) -3.7f else -4f, if (dog) .04f + swing * .106f else .05f + swing * .071f) {
            val edge = if (dog) {
                val tail = shape(
                    "M-3 -2C22 3 24 -20 12 -18Q8 -17 8 -12Q2 -14 3 -22L.2 -21C2 -29 10 -33 18 -30" +
                        "L16 -33C26 -30 29 -21 26 -15L29 -17C27 -2 15 3 1 5Z",
                    coat.fur, 1.23f
                )
                shape(
                    "M11 -19Q16 -24 20 -17Q18 -24 14 -24C21 -26 30 -17 21 -8Q27 -11 26 -15.6" +
                        "C29 -22 24 -29 18 -31.4L19.4 -29Q7 -32 1.4 -22.5L4 -24Q2.6 -16 7.5 -13.5" +
                        "Q7 -18 11 -19",
                    coat.cream
                )
                shape("M14 -1C19 -4 25 -10 21 -17C24 -13 26 -9 23 -6Q26 -8 26 -10Q21 -2 14 -1", coat.shade)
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
        val shoulderX = (if (near) 8f else -7.2f) - pose.nod * .64f
        val shoulderY = (if (near) -12.9f else -10.7f) + pose.nod * .66f
        val dx = x - shoulderX
        val dy = y - shoulderY
        val length = hypot(dx, dy)
        val angle = -atan2(dx, dy)
        val stretch = ((length - 15f) / 79f).coerceIn(0f, 1f)
        val bend = (if (near) 1f else -1f) *
            (1.6f + minOf(12f, length * .121f) * sin(phase * 2.6f))
        val toe = when {
            near -> coat.cream
            coat.dog -> coat.creamShade
            else -> coat.shade
        }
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
                val shadow = when {
                    near -> coat.creamShade
                    coat.dog -> 0xFFBEA580.toInt()
                    else -> coat.fur
                }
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
            -17.1f - 8.6f * pose.rise + swell * .29f + pose.sniff * .49f + pose.nod * 3.46f
        } else {
            -23.1f + pose.nod * 2.06f + pose.gy * pose.lean * .81f - .57f * look + swell * .67f
        }
        val y = height - pose.cuddle * 1.61f - pose.rush * .54f + (if (pose.deleting) 1.2f else 0f)
        val roll = (if (dog) .034f else -.05f) + .185f * pose.tilt + .067f * pose.glance +
            (if (dog) .096f else .21f) * pose.gx * pose.lean + jiggle * .051f
        val spring = pose.nod * (if (dog) .145f else .07f) + .062f * pose.cuddle +
            .019f * jiggle + (if (dog) .09f * (1f - pose.rise) else 0f)
        val sx = (if (dog) .97f else .94f) + spring * .65f
        val sy = (if (dog) .98f else 1.026f) - spring
        local(x, y, roll, sx, sy) {
            if (dog) dogFace(pose, swell, jiggle) else catFace(pose)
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

    private fun Canvas.dogFace(pose: PetPose, swell: Float, jiggle: Float) {
        val lift = -.14f - pose.twitch * .78f - .1f * pose.tilt + .18f * pose.cuddle -
            (if (pose.deleting) .74f else 0f) + pose.sniff * .14f
        local(-12f, -10f, lift) {
            val ear = if (coat.pattern == PetPattern.PATCHES) coat.blaze else coat.ear
            shape("M5 -3Q-2 -17 -9 -16C-13 -15 -12 -4 -8 3Z", ear, 1.29f)
            shape("M1 -5Q-4 -13 -8 -13Q-9 -9 -7 .2Z", coat.earLining)
            shape("M-10 -11Q-9 -16 -5 -13Q-9 -14 -10 -11", coat.light)
        }
        val face = shape(
            "M-21 -3Q-20 -16 -5 -18C7 -20 20 -16 21 -4L24 1L22 1Q23 4 26 5Q25 6 22 6L23 8" +
                "Q20 10 18 10Q15 14 8 15L10 16Q4 17 0 16Q-8 18 -16 13L-14 13Q-20 12 -23 8L-22 7" +
                "L-25 6Q-22 4 -22 2L-24 2Z",
            coat.fur, 1.26f
        )
        shape("M-20 -5C-15 -13 -7 -13 1 -15Q11 -15 17 -10C11 -21 -13 -20 -20 -5", coat.crown)
        shape(
            "M18 -11Q23 -1 19 5L21 5C15 11 -7 16 -21 7L-18 10L-12 12L-14 12Q-8 17 3 15L8 15" +
                "L7 14Q17 13 18 9L22 8L21 5L24 5Q21 3 20 1L22 1Z",
            coat.shade
        )
        faceMarkings(face)

        // One ear flops behind the motion, the forelock just catches up with it.
        val flop = -.05f + pose.nod * .11f + pose.twitch * .67f +
            pose.tilt * .09f + jiggle * .24f - pose.kick * .69f
        local(14f, -12f, flop) {
            shape("M-4 -3Q5 -6 9 -1Q15 5 14 11Q14.6 18 9 15C5 12 4 3 -3 2", coat.ear, 1.38f)
            shape("M-.6 -2.8C9 -5 13.7 6 13 10.1Q8 3 6.8 3.5L9 8Q5 2 -.6 -2.8", coat.earLight)
            line("M2 -1Q6 -1 8 2", coat.crown, .88f)
        }
        local(-3f, -15f, .022f * swell - .038f * jiggle - .117f * pose.kick + .06f * pose.twitch) {
            shape("M-10 1Q-9 -5 -1 -8L-3 -10Q5 -10 7 -6Q10 -5 16 -9Q14 -3 7 -2L10 -1Q8 1 2 1", coat.fur, 1.14f)
            shape("M-9 0Q-6 -6 1 -7L0 -9Q6 -7 6 -5Q9 -4 13 -6Q8 -1 3 -4L4 -3Q0 -5 -5 -2Z", coat.light)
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
        val x = side * (if (dog) 9.8f else 8.25f) + pose.gx * pose.follow * 1.36f + look * 1.2f
        val y = (if (side < 0f) -.85f else -1.42f) + (if (dog) -.33f else 0f) +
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
            val rx = (if (side < 0f) 5.85f else 6.26f) * (if (dog) .88f else 1f) * wide
            val ry = (if (side < 0f) 6.1f else 6.58f) * (if (dog) .86f else 1f) * wide
            val width = rx * (1f - closure * .21f)
            val height = ry * (1f - closure)
            val offset = closure * 1.12f
            detail.rewind()
            detail.addOval(-width, offset - height, width, offset + height, Path.Direction.CW)
            drawPath(detail, brush(0xFFFFF8DF.toInt()))
            drawPath(detail, brush(ink, .72f))
            clipPath(detail)
            val rest = (if (dog) .22f else .03f) * (1f - pose.follow)
            val gx = (pose.follow * pose.gx + look * .98f - rest).coerceIn(-1f, 1f)
            val gy = (pose.follow * pose.gy - .62f * look + (if (dog) .14f else .055f)).coerceIn(-.9f, 1f)
            val distance = maxOf(1f, hypot(gx, gy))
            val cx = (gx * cos(roll) + gy * sin(roll)) * rx * .601f / distance - side * .41f
            val cy = (gy * cos(roll) - gx * sin(roll)) * ry * .635f / distance - .12f
            val r = (if (dog) 1.74f else 2.02f) - .49f * pose.rush - .2f * pose.follow
            oval(cx, cy, r, r * 1.08f, 0xFF211C20.toInt())
        }
    }

    private fun Canvas.mouth(pose: PetPose, look: Float) {
        val dog = coat.dog
        val awe = minOf(1f, pose.follow * .68f + look * .59f + pose.rush * .8f + pose.yawn * 1.35f)
        val x = 1.74f * pose.gx * pose.follow + 1.87f * look
        val y = (if (dog) 5.53f + pose.gy * pose.follow * .41f else 6.26f + pose.gy * pose.follow * 1.5f) -
            look * .55f + pose.sniff * .48f + .21f * pose.nod
        local(x, y) {
            if (dog) {
                shape(
                    "M-12 2Q-10 -1 -6 -1L-7 -3Q-5 -3 -3 -2C-1 -6 2 -5 4 -2L7 -3L6 -1Q10 -1 12 2L10 2" +
                        "Q13 4 15 4Q11 7 3 8L4 8.9L.5 8L-2 9L-3 8Q-10 8 -14 5L-10 5L-13 3Z",
                    coat.cream
                )
                shape("M-3 -1Q-4.1 -3 0 -3Q4 -3 3 -1Q.5 3.2 -3 -1", 0xFF412025.toInt(), .72f)
                oval(-.98f, -2.1f, .92f, .36f, 0xFF946159.toInt())
            } else {
                shape("M-1.32 -1.45Q0 -2.14 1.27 -1.45L0 -.23Z", 0xFFBF8376.toInt(), .45f)
            }
            translate(0f, if (dog) 2.06f else 1.72f)
            when {
                pose.deleting -> line("M-3 1Q-1 -1 .2 .2Q1.6 1 3 -.3", if (dog) coat.ink else 0xFF171320.toInt(), 1.44f)
                pose.cuddle > .03f -> smile(pose)
                awe > .14f && (dog || pose.rush > 0f || pose.yawn > 0f || look > .15f) -> {
                    val r = 1.2f + awe * 1.39f
                    val h = 1.08f + awe * 1.95f
                    oval(0f, 1.14f, r, h, 0xFF5F2639.toInt())
                    drawOval(-r, 1.14f - h, r, 1.14f + h, brush(0xFF241521.toInt(), .88f))
                    oval(.04f, 1.78f + awe * .66f, r * .65f, r * .39f, 0xFFEF9372.toInt())
                }
                dog -> line("M-4.3 .86Q-2.4 1.54 0 .45Q1.7 1.76 4.6 .43", coat.ink, .84f)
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
}
