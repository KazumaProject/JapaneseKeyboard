package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Color
import android.graphics.Rect
import android.opengl.GLES30 as GL
import android.util.SparseArray
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/** The IME supplies screen pixels. The water, including velocities, lives in dp with Y pointing up. */
internal class SkinInkWater(
    private val settings: SkinFlowSettings,
    private val dp: Float,
) : FluidSimulation.PigmentLayers {
    private val fluid = FluidSimulation(layers = this)
    private val colors = SkinInkPalette(settings)
    private val screen = Rect()
    private val board = Rect()
    private var last = 0L
    private var previous = 0L
    private var fade = 1f
    private var phase = 0f
    private var turn = 0
    private val wakes = ArrayDeque<Stroke>()
    private val jets = FloatArray(MAX_WAKES * 4)

    // The pressure solve stays small. Only the pigment needs enough detail for hairline streaks.
    override val dyeScale = 3

    private class Stroke(var x: Float, var y: Float, var time: Long, val index: Int) {
        val originY = y
        var heading = 0f
        var speed = 0f
    }

    private class Segment(
        val stroke: Stroke, val x: Float, val y: Float, val time: Long,
        var toX: Float, var toY: Float, var endTime: Long, val tap: Boolean,
    )

    private val fingers = SparseArray<Stroke>()
    private val segments = ArrayDeque<Segment>()
    private val paths = FloatArray(MAX_SEGMENTS * 4)
    private val inks = FloatArray(MAX_SEGMENTS * 4)
    private val highlights = FloatArray(MAX_SEGMENTS * 4)

    fun resize(width: Int, height: Int) {
        // Limit the long edge to 336 velocity cells / 1008 pigment cells, even on tablets.
        fluid.resizeSurface(width, height, qualityLevel = -1, userQuality = KeyboardTouchEffectQuality.BALANCED)
    }

    private fun Segment.canExtendTo(nextX: Float, nextY: Float): Boolean {
        val dx = toX - x
        val dy = toY - y
        val stepX = nextX - toX
        val stepY = nextY - toY
        if (dx * stepX + dy * stepY <= 0f || hypot(dx, dy) >= 24f * dp) return false
        // Only drop the middle sample if it lies within 1 dp of the combined segment.
        return abs(dx * stepY - dy * stepX) <= dp * hypot(nextX - x, nextY - y)
    }

    fun add(x: Float, y: Float, start: Boolean, pointerId: Int, end: Boolean, now: Long) {
        val stroke = if (start) {
            Stroke(x, y, now, turn++).also { fingers.put(pointerId, it) }
        } else fingers[pointerId] ?: return

        if (start || hypot(x - stroke.x, y - stroke.y) > dp) {
            // Join collinear samples within one frame, keeping bends and reversals intact.
            val prev = segments.lastOrNull()
            if (!start && prev != null && !prev.tap && prev.stroke === stroke && prev.canExtendTo(x, y)) {
                prev.toX = x
                prev.toY = y
                prev.endTime = now
            } else {
                if (segments.size == MAX_SEGMENTS) segments.removeFirst()
                segments.addLast(Segment(stroke, stroke.x, stroke.y, stroke.time, x, y, now, start))
            }
            if (start) {
                stroke.heading = sin((now % 12000) * .003f) * .52f
            } else {
                val dx = x - stroke.x
                val dy = stroke.y - y
                stroke.heading = atan2(-dx, dy)
                stroke.speed = (hypot(dx, dy) / (dp * (now - stroke.time).coerceAtLeast(4))).coerceAtMost(1f)
            }
            if (stroke !in wakes) {
                if (wakes.size == MAX_WAKES) wakes.removeFirst()
                wakes.addLast(stroke)
            }
            stroke.x = x
            stroke.y = y
            stroke.time = now
            last = now
        }
        if (end) fingers.remove(pointerId)
    }

    private fun verticalOffset(stroke: Stroke) =
        if (settings.inside) 0f else maxOf(0f, stroke.originY - board.top - 6f * dp)

    // Feed momentum briefly into the wake left behind by the fingertip. Advancing
    // the pair of eddies with the stroke lets a narrow core fold back on itself.
    private fun prepareWakes(now: Long) {
        // Clear expired pointers first, so the uniform array stays contiguous on multi-touch.
        for (i in wakes.lastIndex downTo 0) {
            if (now - wakes[i].time > 1200L) wakes.removeAt(i)
        }
        for (i in wakes.indices) {
            val s = wakes[i]
            val elapsed = (now - s.time).coerceAtLeast(0) * .001f
            val distance = 16f + (70f + s.speed * 24f) * (1f - exp(-elapsed * 2.2f))
            val offset = 4 * i
            jets[offset] = (s.x - screen.left) / dp - sin(s.heading) * distance
            jets[offset + 1] = (screen.bottom - s.y + verticalOffset(s)) / dp +
                cos(s.heading) * distance
            jets[offset + 2] = s.heading
            jets[offset + 3] = exp(-elapsed * 3.2f)
        }
    }

    private fun prepareSegments() {
        for (i in segments.indices) {
            val s = segments[i]
            val offset = 4 * i
            val shift = verticalOffset(s.stroke)
            paths[offset] = (s.x - screen.left) / dp
            paths[offset + 1] = (screen.bottom - s.y + shift) / dp
            paths[offset + 2] = (s.toX - screen.left) / dp
            paths[offset + 3] = (screen.bottom - s.toY + shift) / dp
            val index = s.stroke.index % colors.palette.size
            val accent = if (index == 2 || index == 4) 1 else index + 1
            color(inks, offset, colors.palette[index])
            color(highlights, offset, colors.palette[accent])
            inks[offset + 3] = if (s.tap) 0f else (hypot(s.toX - s.x, s.toY - s.y) /
                (dp * (s.endTime - s.time).coerceAtLeast(4))).coerceIn(.05f, 1.6f)
            highlights[offset + 3] = (s.stroke.index + 1) * 2.39996f
        }
    }

    private fun color(buffer: FloatArray, offset: Int, color: Int) {
        buffer[offset] = Color.red(color) / 255f
        buffer[offset + 1] = Color.green(color) / 255f
        buffer[offset + 2] = Color.blue(color) / 255f
    }

    fun draw(screen: Rect, board: Rect, now: Long, lifetimeMs: Long): Boolean {
        val age = (now - last).coerceAtLeast(0)
        if (age >= lifetimeMs) {
            segments.clear()
            wakes.clear()
            previous = 0L
            fade = 1f
            fluid.clear()
            GL.glClearColor(0f, 0f, 0f, 0f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT)
            return false
        }
        this.screen.set(screen)
        this.board.set(board)
        if (previous == 0L) phase = (now % 60000) * .001f
        val dt = if (previous == 0L) .016f else ((now - previous) * .001f).coerceIn(1f / 120, 1f / 24)
        previous = now
        phase += dt
        val t = ((lifetimeMs - age) / (lifetimeMs * .55f)).coerceIn(0f, 1f)
        val oldFade = fade
        fade = t * t * (3 - 2 * t)
        // A new drop during the last wash's fade must not revive old ink.
        val retain = if (fade < oldFade) fade / oldFade else 1f
        prepareWakes(now)
        prepareSegments()
        fluid.render(
            emptyList(), dt, FluidStepParams(
                pressureIterations = 9, velocityDiffusionIterations = 0, velocityViscosity = 0f,
                velocityDissipation = exp(-dt * 1.16f),
                dyeDissipation = retain * exp(-dt * if (settings.outside) .57f else 1.18f),
                vorticity = if (settings.motion == 1) 16f else 11f, waterDrift = 0f
            )
        )
        segments.clear()
        return true
    }

    override fun bindTransport(program: Int, dye: Boolean) {
        GL.glUniform2f(GL.glGetUniformLocation(program, "uSize"), screen.width() / dp, screen.height() / dp)
        GL.glUniform1i(GL.glGetUniformLocation(program, "uPigment"), if (dye) 1 else 0)
        GL.glUniform1i(GL.glGetUniformLocation(program, "uMotion"), settings.motion)
        GL.glUniform1f(GL.glGetUniformLocation(program, "uPhase"), phase)
        GL.glUniform1f(GL.glGetUniformLocation(program, "uStrength"), colors.strength)
        GL.glUniform1i(GL.glGetUniformLocation(program, "uCount"), segments.size)
        GL.glUniform1i(GL.glGetUniformLocation(program, "uWakes"), if (dye) 0 else wakes.size)
        if (!dye && wakes.isNotEmpty()) {
            GL.glUniform4fv(GL.glGetUniformLocation(program, "uJet[0]"), wakes.size, jets, 0)
        }
        if (segments.isNotEmpty()) {
            GL.glUniform4fv(GL.glGetUniformLocation(program, "uPath[0]"), segments.size, paths, 0)
            GL.glUniform4fv(GL.glGetUniformLocation(program, "uInk[0]"), segments.size, inks, 0)
            GL.glUniform4fv(GL.glGetUniformLocation(program, "uLight[0]"), segments.size, highlights, 0)
        }
    }

    override fun bindComposite(program: Int) {
        val top = if (settings.outside) screen.top else board.top
        val bottom = if (settings.inside) board.bottom else board.top
        GL.glEnable(GL.GL_SCISSOR_TEST)
        GL.glScissor(board.left - screen.left, screen.bottom - bottom, board.width(), (bottom - top).coerceAtLeast(0))
        GL.glUniform2f(GL.glGetUniformLocation(program, "uEdge"), (screen.bottom - board.top).toFloat(), dp)
        GL.glUniform3f(GL.glGetUniformLocation(program, "uDeep"), Color.red(colors.deep) / 255f,
            Color.green(colors.deep) / 255f, Color.blue(colors.deep) / 255f)
    }

    fun release() = fluid.release()

    private companion object {
        const val MAX_SEGMENTS = 12
        const val MAX_WAKES = 4

        // Source and velocity have different texel sizes. Interpolate the premultiplied
        // concentrations before shading, including on GPUs without half-float filtering.
        const val SAMPLING = """
            vec4 sampleField(highp sampler2D field, vec2 uv) {
                ivec2 hi = textureSize(field, 0) - 1;
                vec2 pos = clamp(uv * vec2(hi + 1) - 0.5, vec2(0), vec2(hi));
                ivec2 a = ivec2(pos), b = min(a + 1, hi);
                vec2 f = fract(pos);
                return mix(mix(texelFetch(field,a,0), texelFetch(field,ivec2(b.x,a.y),0), f.x),
                           mix(texelFetch(field,ivec2(a.x,b.y),0), texelFetch(field,b,0), f.x), f.y);
            }
        """
    }

    override val transportShader = """
        #version 300 es
        precision highp float;
        in vec2 vUv;
        uniform highp sampler2D uVelocity, uSource;
        uniform vec2 uSize;
        uniform float uDt, uDissipation, uPhase, uStrength, uVelocityEncoded, uSignedRange;
        uniform int uCount, uMotion, uWakes;
        uniform vec4 uJet[$MAX_WAKES];
        uniform bool uPigment;
        uniform vec4 uPath[$MAX_SEGMENTS], uInk[$MAX_SEGMENTS], uLight[$MAX_SEGMENTS];
        out vec4 fragColor;
        $SAMPLING
        // Velocity is stored in units of 320 dp/s. The gentle cross-currents are
        // perpendicular to their wave vectors, so they shear the dye without inflating it.
        vec2 flow(vec2 uv) {
            vec2 p = uv * uSize;
            vec2 v = sampleField(uVelocity, uv).xy;
            if (uVelocityEncoded > 0.5) v = (v * 2.0 - 1.0) * uSignedRange;
            vec2 drift = vec2(32.0 * sin(p.y * 0.032 + uPhase), 26.0 + 21.0 * cos(p.x * 0.039 - uPhase));
            drift += vec2(17.0,-17.0) * cos(dot(p,vec2(0.051)) + uPhase * 1.3);
            drift += vec2(9.0,13.0) * sin(dot(p,vec2(0.117,-0.081)) - uPhase * 1.9);
            return v * 320.0 + drift;
        }
        void main() {
            vec2 p = vUv * uSize;
            vec2 halfStep = vUv - 0.5 * uDt * flow(vUv) / uSize;
            vec2 origin = vUv - uDt * flow(halfStep) / uSize;
            vec4 value = sampleField(uSource, origin);
            if (!uPigment && uVelocityEncoded > 0.5) value.xy = (value.xy * 2.0 - 1.0) * uSignedRange;
            value *= uDissipation;
            for (int i=0; i<uCount; i++) {
                vec2 line = uPath[i].zw - uPath[i].xy;
                float len = length(line);
                float speed = uInk[i].w, angle = uLight[i].w;
                bool tap = speed == 0.0;
                vec2 axis = tap ? vec2(sin(angle)*0.55,1.0) : line / max(len,0.001);
                vec2 r = p - uPath[i].xy;
                r -= line * clamp(dot(r,line) / max(0.01,dot(line,line)),0.0,1.0);
                float radius = uStrength * (tap ? 26.0 : 14.0 - 3.2 * speed);
                vec2 q = r / (uPigment ? radius : radius * 1.50);
                float d = dot(q,q);
                if (d > 8.0) continue;
                vec2 turn = vec2(-q.y,q.x);
                float side = dot(turn,axis);
                if (!uPigment) {
                    // A submerged jet rolls back on both sides. The tap also displaces
                    // surrounding liquid, while a flick drags it along the swept segment.
                    float swirl = uMotion == 1 ? 2.10 : 0.95 * sin(angle+0.5);
                    float push = uMotion == 2 ? 1.65 + 0.92*cos(10.0*sqrt(d)) : 0.69;
                    vec2 jet = axis * (1.0 - 1.95*d) + q * dot(q,axis) * 1.95;
                    vec2 impulse = tap ? jet * 0.94 + push*q + swirl*turn :
                        (jet * (0.60 + 0.55*speed) + 0.46*swirl*turn) * min(1.0, len / 28.0);
                    value.xy += impulse * exp(-d) * uStrength;
                } else {
                    // Curved filaments of concentrated pigment, suspended in a translucent wash.
                    float s = side + 0.26*sin(dot(q,axis)*3.0 + angle) + 0.11*cos(q.x*5.0-q.y*2.0);
                    float streak = 1.38*exp(-28.0*s*s) + 0.88*exp(-108.0*(s-0.64)*(s-0.64));
                    float fold = sqrt(d) + 0.11*sin(5.0*s+angle) + 0.08*cos(4.0*q.y);
                    float rim = exp(-185.0*(fold-0.92)*(fold-0.92));
                    float tint = smoothstep(-0.75,0.80,s+0.27*sin(6.0*q.y+angle));
                    float ink = exp(-d*1.34) * (0.13 + streak) + 0.42*rim;
                    if (uMotion == 2 && tap) ink *= 0.8 + 0.32*cos(12.0*sqrt(d));
                    ink *= tap ? 1.0 : min(0.82,len/(radius*1.6));
                    vec3 hue = mix(uInk[i].rgb, uLight[i].rgb, tint);
                    value = value * (1.0 - 0.48*ink) + vec4(hue,1.0) * ink;
                }
            }
            if (!uPigment) {
                for (int i=0; i<uWakes; i++) {
                    vec2 axis = vec2(-sin(uJet[i].z),cos(uJet[i].z));
                    vec2 side = vec2(-axis.y,axis.x);
                    vec2 q = (p-uJet[i].xy) / (uStrength*21.0);
                    vec2 a = q - side, b = q + side;
                    vec2 spin = a*exp(-dot(a,a)) - b*exp(-dot(b,b));
                    value.xy += vec2(-spin.y,spin.x) * (uDt * 9.0 * uJet[i].w);
                }
                value.xy = clamp(value.xy,vec2(-2.5),vec2(2.5));
                if (uVelocityEncoded > 0.5) value.xy = value.xy / uSignedRange * 0.5 + 0.5;
            }
            fragColor = value;
        }
    """

    override val compositeShader = """
        #version 300 es
        precision highp float;
        in vec2 vUv;
        uniform highp sampler2D uDye;
        uniform vec3 uDeep;
        uniform vec2 uEdge;
        out vec4 fragColor;
        $SAMPLING
        void main() {
            vec4 ink = sampleField(uDye,vUv);
            vec3 hue = ink.rgb / max(ink.a,0.0001);
            float body = 1.0 - exp(-2.55 * ink.a);
            float strand = smoothstep(0.14,0.47,ink.a);
            float outside = smoothstep(-35.0,76.0,(gl_FragCoord.y-uEdge.x)/uEdge.y);
            float alpha = body * mix(0.62,0.88,outside);
            vec3 color = mix(hue,uDeep,0.50*strand);
            fragColor = vec4(color * alpha, alpha);
        }
    """
}
