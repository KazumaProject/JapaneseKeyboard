package com.kazumaproject.adaptive_keyboard.geometry

import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prepared pixel-space geometry for a single key capsule in the additive-weighted Voronoi field.
 */
data class PreparedKeyGeometry(
    val index: Int,
    val spec: AdaptiveKeySpec,
    val cx: Float,
    val cy: Float,
    val ax: Float,
    val ay: Float,
    val abx: Float,
    val aby: Float,
    val abLenSq: Float,
    val hasSegment: Boolean,
    val effectiveRadiusPx: Float,
    val cosNegAngle: Float,
    val sinNegAngle: Float,
    val frame: KeyFramePx? = null,
)

/** Positive inside. Both the renderer and hit tester reserve the same cell. */
data class KeyFramePx(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun distance(x: Float, y: Float, corner: Float): Float = CapsuleVoronoiField.smin(
        min(x - left, right - x), min(y - top, bottom - y), corner,
    )
}

/**
 * Color palette (ARGB integers) used by [CapsuleVoronoiField.renderToPixels].
 */
data class FieldRenderPalette(
    val backgroundArgb: Int,
    val keyArgb: Int,
    val specialKeyArgb: Int,
    val actionKeyArgb: Int,
    val pressedKeyArgb: Int,
    val selectedKeyArgb: Int,
    val borderArgb: Int,
    val spaceKeyArgb: Int = specialKeyArgb,
    val pressedSpecialKeyArgb: Int = pressedKeyArgb,
    val borderWidthPx: Float? = null,
) {
    fun keyColor(spec: AdaptiveKeySpec): Int = when {
        spec.id == AdaptivePresets.KEY_ID_SPACE -> spaceKeyArgb
        spec.role == AdaptiveKeyRole.ACTION -> actionKeyArgb
        spec.role == AdaptiveKeyRole.SPECIAL -> specialKeyArgb
        else -> keyArgb
    }
}

/**
 * Tile-accelerated additive-weighted capsule Voronoi SDF engine.
 *
 * Pure Kotlin (no Android Canvas dependency) so every invariant—single connectivity,
 * non-vanishing cells, uniform gutter width, and rounded corners—can be unit-tested on JVM.
 */
object CapsuleVoronoiField {

    internal const val AA_PX = 1.15f
    const val SAFE_RADIUS_NEIGHBOR_RATIO = 0.28f

    /**
     * Converts normalized [keys] into pixel-space [PreparedKeyGeometry], blending toward each key's
     * base grid position by [visualMorphStrength] (`0f` = standard grid, `1f` = full adaptation),
     * and clamping additive weights so no cell ever vanishes or becomes disconnected.
     */
    fun prepare(
        keys: List<AdaptiveKeySpec>,
        widthPx: Int,
        heightPx: Int,
        layoutKind: AdaptiveLayoutKind,
        visualMorphStrength: Float = 1.0f,
    ): List<PreparedKeyGeometry> {
        if (keys.isEmpty() || widthPx <= 0 || heightPx <= 0) return emptyList()
        val w = widthPx.toFloat()
        val h = heightPx.toFloat()
        val morph = visualMorphStrength.coerceIn(0f, 1f)
        val weightScale = if (layoutKind == AdaptiveLayoutKind.TENKEY) w * 0.074f else w * 0.042f

        val rawCx = FloatArray(keys.size)
        val rawCy = FloatArray(keys.size)
        val rawR = FloatArray(keys.size)
        val effAngle = FloatArray(keys.size)

        for (i in keys.indices) {
            val k = keys[i]
            val nx = lerp(k.baseX, k.x, morph)
            val ny = lerp(k.baseY, k.y, morph)
            val sz = lerp(1.0f, k.sizeWeight, morph)
            rawCx[i] = nx * w
            rawCy[i] = ny * h
            rawR[i] = (sz - 1.0f) * weightScale
            effAngle[i] = lerp(0f, k.angleDeg, morph)
        }

        val result = ArrayList<PreparedKeyGeometry>(keys.size)
        for (i in keys.indices) {
            val k = keys[i]
            var minNeighbor = Float.MAX_VALUE
            for (j in keys.indices) {
                if (i == j) continue
                val d = hypot(rawCx[i] - rawCx[j], rawCy[i] - rawCy[j])
                if (d < minNeighbor) minNeighbor = d
            }
            val maxR = if (minNeighbor < Float.MAX_VALUE) minNeighbor * SAFE_RADIUS_NEIGHBOR_RATIO else 0f
            val clampedR = rawR[i].coerceIn(-maxR, maxR)

            val rad = Math.toRadians(effAngle[i].toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val hx = k.halfSegX * w
            val hy = k.halfSegY * h
            val hasSeg = hx > 0.5f || hy > 0.5f
            val dx = hx * cosA - hy * sinA
            val dy = hx * sinA + hy * cosA
            val ax = rawCx[i] - dx
            val ay = rawCy[i] - dy
            val abx = dx * 2f
            val aby = dy * 2f

            result += PreparedKeyGeometry(
                index = i,
                spec = k,
                cx = rawCx[i],
                cy = rawCy[i],
                ax = ax,
                ay = ay,
                abx = abx,
                aby = aby,
                abLenSq = abx * abx + aby * aby,
                hasSegment = hasSeg,
                effectiveRadiusPx = clampedR,
                cosNegAngle = cosA,
                sinNegAngle = -sinA,
                frame = k.manualFrame?.let {
                    KeyFramePx(
                        rawCx[i] - it.left * w, rawCy[i] - it.top * h,
                        rawCx[i] + it.right * w, rawCy[i] + it.bottom * h,
                    )
                },
            )
        }
        return result
    }

    /**
     * Evaluates capsule signed distance `f_i(p)` and stores unit gradient `(ux, uy)` into [out]
     * at indices `0` (`f`), `1` (`ux`), `2` (`uy`). Zero heap allocation.
     */
    fun evalDistAndGrad(g: PreparedKeyGeometry, px: Float, py: Float, out: FloatArray) {
        var qx = g.cx
        var qy = g.cy
        if (g.hasSegment && g.abLenSq > 1e-4f) {
            var t = ((px - g.ax) * g.abx + (py - g.ay) * g.aby) / g.abLenSq
            if (t < 0f) t = 0f else if (t > 1f) t = 1f
            qx = g.ax + g.abx * t
            qy = g.ay + g.aby * t
        }
        val vx = px - qx
        val vy = py - qy
        val len = sqrt(vx * vx + vy * vy) + 1e-4f
        out[0] = len - g.effectiveRadiusPx
        out[1] = vx / len
        out[2] = vy / len
    }

    fun smin(a: Float, b: Float, k: Float): Float {
        if (k <= 0.05f) return if (a < b) a else b
        val h = max(k - abs(a - b), 0f) / k
        return min(a, b) - h * h * k * 0.25f
    }

    /**
     * Renders the full organic-Voronoi keyboard into ARGB [pixels] (length `width * height`),
     * optionally filling [ownerOut] with each pixel's owning key index (or `-1` in gutter/background).
     */
    fun renderToPixels(
        prepared: List<PreparedKeyGeometry>,
        width: Int,
        height: Int,
        layoutKind: AdaptiveLayoutKind,
        palette: FieldRenderPalette,
        gutterPx: Float,
        cornerRadiusPx: Float,
        padPx: Float = 4f,
        pressedKeyId: String? = null,
        selectedKeyId: String? = null,
        swapTargetKeyId: String? = null,
        inflateProgress: Float = 1f,
        pixels: IntArray,
        ownerOut: ByteArray? = null,
        numberSymbolKeyGapPx: Float = gutterPx,
        pressedPixels: IntArray? = null,
    ) {
        val n = prepared.size
        if (n == 0 || width <= 0 || height <= 0) return

        val halfGap = (gutterPx * 0.5f).coerceAtLeast(0.5f)
        val numberIndex = prepared.indexOfFirst { it.spec.id == AdaptivePresets.KEY_ID_NUMBER }
        val symbolIndex = prepared.indexOfFirst { it.spec.id == AdaptivePresets.KEY_ID_SYM }
        val pairGapAdjustment = (numberSymbolKeyGapPx - gutterPx) * 0.5f
        val cornerK = cornerRadiusPx.coerceAtLeast(0f)
        val aa = AA_PX
        val inflateT = inflateProgress.coerceIn(0f, 1f)
        val isInflating = inflateT < 0.999f
        val inflateEase = inflateT * inflateT * (3f - 2f * inflateT)
        val tileHalfW = if (layoutKind == AdaptiveLayoutKind.TENKEY) width * 0.058f else width * 0.034f
        val tileHalfH = if (layoutKind == AdaptiveLayoutKind.TENKEY) height * 0.072f else height * 0.068f

        val pressedColors = IntArray(n) { i ->
            val spec = prepared[i].spec
            when {
                spec.isSelectedForEditing(selectedKeyId, swapTargetKeyId) -> palette.selectedKeyArgb
                spec.role == AdaptiveKeyRole.ACTION -> palette.pressedSpecialKeyArgb
                spec.role == AdaptiveKeyRole.SPECIAL &&
                    !(spec.id == AdaptivePresets.KEY_ID_SPACE && layoutKind == AdaptiveLayoutKind.QWERTY) ->
                    palette.pressedSpecialKeyArgb
                else -> palette.pressedKeyArgb
            }
        }
        val keyColors = IntArray(n) { i ->
            val spec = prepared[i].spec
            if (spec.id == pressedKeyId || spec.isSelectedForEditing(selectedKeyId, swapTargetKeyId)) {
                pressedColors[i]
            } else palette.keyColor(spec)
        }

        val bgA = (palette.backgroundArgb ushr 24) and 0xFF
        val bgR = (palette.backgroundArgb ushr 16) and 0xFF
        val bgG = (palette.backgroundArgb ushr 8) and 0xFF
        val bgB = palette.backgroundArgb and 0xFF

        val bdR = (palette.borderArgb ushr 16) and 0xFF
        val bdG = (palette.borderArgb ushr 8) and 0xFF
        val bdB = palette.borderArgb and 0xFF

        val tileSize = 16
        val cols = (width + tileSize - 1) / tileSize
        val rows = (height + tileSize - 1) / tileSize
        val tileMargin = tileSize * 1.45f + cornerK * 2.2f + halfGap * 2f + 14f

        val framed = prepared.filter { it.frame != null }
        val tileFrames = IntArray(framed.size)
        val tmp = FloatArray(3)
        val tileF = FloatArray(n)
        val candIdx = IntArray(n)
        val fArr = FloatArray(n)
        val uxArr = FloatArray(n)
        val uyArr = FloatArray(n)
        val borderBandPx = palette.borderWidthPx ?: max(1.2f, width * 0.0035f)

        fun shade(kc: Int, sdf: Float): Int {
            if (sdf >= max(aa, borderBandPx)) return kc
            val ka = (kc ushr 24) and 0xFF
            var kr = ((kc ushr 16) and 0xFF).toFloat()
            var kg = ((kc ushr 8) and 0xFF).toFloat()
            var kb = (kc and 0xFF).toFloat()

            val bm = when {
                palette.borderWidthPx == null -> (1f - sdf / borderBandPx).coerceIn(0f, 0.50f)
                borderBandPx <= 0f -> 0f
                else -> (borderBandPx - sdf).coerceIn(0f, 1f)
            }
            kr = kr * (1f - bm) + bdR * bm
            kg = kg * (1f - bm) + bdG * bm
            kb = kb * (1f - bm) + bdB * bm

            if (sdf >= aa) {
                return (ka shl 24) or (kr.toInt() shl 16) or (kg.toInt() shl 8) or kb.toInt()
            } else {
                val t = (sdf + aa) / (2f * aa)
                val oa = (bgA + (ka - bgA) * t).toInt().coerceIn(0, 255)
                if (bgA == 0) {
                    return (oa shl 24) or (kr.toInt() shl 16) or (kg.toInt() shl 8) or kb.toInt()
                }
                val orr = (bgR + (kr - bgR) * t).toInt().coerceIn(0, 255)
                val og = (bgG + (kg - bgG) * t).toInt().coerceIn(0, 255)
                val ob = (bgB + (kb - bgB) * t).toInt().coerceIn(0, 255)
                return (oa shl 24) or (orr shl 16) or (og shl 8) or ob
            }
        }

        for (tr in 0 until rows) {
            val y0 = tr * tileSize
            val y1 = min(y0 + tileSize, height)
            val cyTile = (y0 + y1) * 0.5f

            for (tc in 0 until cols) {
                val x0 = tc * tileSize
                val x1 = min(x0 + tileSize, width)
                val cxTile = (x0 + x1) * 0.5f

                // Free cells fill the space outside the placed keys. Their original
                // bisectors must not cut through a key as the finger moves past them.
                var frameCount = 0
                for (g in framed) {
                    val frame = requireNotNull(g.frame)
                    if (frame.distance(cxTile, cyTile, 0f) >= -tileMargin) {
                        tileFrames[frameCount++] = g.index
                    }
                }
                var minTileF = Float.MAX_VALUE
                for (i in 0 until n) {
                    if (prepared[i].frame != null) continue
                    evalDistAndGrad(prepared[i], cxTile, cyTile, tmp)
                    tileF[i] = tmp[0]
                    if (tmp[0] < minTileF) minTileF = tmp[0]
                }
                val cutoff = minTileF + tileMargin
                var candCount = 0
                for (i in 0 until n) {
                    if (prepared[i].frame == null && tileF[i] <= cutoff) {
                        candIdx[candCount++] = i
                    }
                }

                for (y in y0 until y1) {
                    val yf = y.toFloat()
                    val dTop = yf - padPx
                    val dBot = height - padPx - yf
                    val rowOffset = y * width

                    for (x in x0 until x1) {
                        val xf = x.toFloat()
                        var bestLocal = 0
                        var bestF = Float.MAX_VALUE

                        for (c in 0 until candCount) {
                            val idx = candIdx[c]
                            evalDistAndGrad(prepared[idx], xf, yf, tmp)
                            fArr[c] = tmp[0]
                            uxArr[c] = tmp[1]
                            uyArr[c] = tmp[2]
                            if (tmp[0] < bestF) {
                                bestF = tmp[0]
                                bestLocal = c
                            }
                        }

                        var owner = candIdx[bestLocal]
                        val u1x = uxArr[bestLocal]
                        val u1y = uyArr[bestLocal]

                        var d = smin(xf - padPx, width - padPx - xf, cornerK)
                        d = smin(d, dTop, cornerK)
                        d = smin(d, dBot, cornerK)

                        for (c in 0 until candCount) {
                            if (c == bestLocal) continue
                            val dux = uxArr[c] - u1x
                            val duy = uyArr[c] - u1y
                            val gMag = sqrt(dux * dux + duy * duy)
                            val hDist = (fArr[c] - bestF) / if (gMag > 0.25f) gMag else 0.25f
                            val other = candIdx[c]
                            val gapAdjustment = if ((owner == numberIndex && other == symbolIndex) ||
                                (owner == symbolIndex && other == numberIndex)
                            ) pairGapAdjustment else 0f
                            d = smin(d, hDist - gapAdjustment, cornerK)
                        }

                        if (candCount == 0) d = -aa
                        for (i in 0 until frameCount) {
                            val idx = tileFrames[i]
                            val frame = requireNotNull(prepared[idx].frame)
                            val edge = frame.distance(xf, yf, cornerK)
                            if (edge >= 0f) {
                                owner = idx
                                d = edge
                                if (numberIndex >= 0 && symbolIndex >= 0) {
                                    if (idx == numberIndex) d = min(d, frame.right - xf - pairGapAdjustment)
                                    if (idx == symbolIndex) d = min(d, xf - frame.left - pairGapAdjustment)
                                }
                                break
                            }
                            d = smin(d, -edge, cornerK)
                        }

                        var sdf = d - halfGap

                        if (isInflating) {
                            val gk = prepared[owner]
                            val dx = xf - gk.cx
                            val dy = yf - gk.cy
                            val lx = abs(dx * gk.cosNegAngle - dy * gk.sinNegAngle) - tileHalfW * gk.spec.sizeWeight
                            val ly = abs(dx * gk.sinNegAngle + dy * gk.cosNegAngle) - tileHalfH * gk.spec.sizeWeight
                            val boxDist = -(hypot(max(lx, 0f), max(ly, 0f)) + min(max(lx, ly), 0f) - 5f)
                            sdf = boxDist * (1f - inflateEase) + sdf * inflateEase
                        }

                        val pIdx = rowOffset + x
                        if (sdf <= -aa) {
                            pixels[pIdx] = palette.backgroundArgb
                            if (ownerOut != null) ownerOut[pIdx] = -1
                            if (pressedPixels != null) pressedPixels[pIdx] = palette.backgroundArgb
                        } else {
                            if (ownerOut != null) ownerOut[pIdx] = owner.toByte()
                            pixels[pIdx] = shade(keyColors[owner], sdf)
                            if (pressedPixels != null) {
                                pressedPixels[pIdx] = shade(pressedColors[owner], sdf)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

internal fun AdaptiveKeySpec.isSelectedForEditing(selectedKeyId: String?, swapTargetKeyId: String?): Boolean {
    val anchorId = if (id == AdaptivePresets.KEY_ID_NUMBER) AdaptivePresets.KEY_ID_SYM else id
    return anchorId == selectedKeyId || anchorId == swapTargetKeyId
}
