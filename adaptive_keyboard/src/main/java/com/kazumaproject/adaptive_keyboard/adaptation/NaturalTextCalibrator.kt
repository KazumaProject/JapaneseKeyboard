package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.SkewedFlickClassifier
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVector2
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

enum class CalibrationMode {
    NATURAL_TEXT,
    QUICK,
    PRECISE,
}

data class CalibrationStep(
    val index: Int,
    val total: Int,
    val keyId: String,
    val keyLabel: String,
    val targetChar: Char,
    val direction: AdaptiveFlickDirection,
    val promptSentence: String? = null,
    val sentenceCharIndex: Int = -1,
)

data class CalibrationSample(
    val keyId: String,
    val direction: AdaptiveFlickDirection,
    val normX: Float,
    val normY: Float,
    val flickNormDx: Float = 0f,
    val flickNormDy: Float = 0f,
)

/**
 * Generates guided calibration step sequences (Natural Text / Quick / Precise) and synthesizes a
 * full [AdaptiveProfile] via inverse-distance-weighted (IDW) interpolation for unsampled keys.
 */
object NaturalTextCalibrator {

    // Short natural Japanese sentence covering all 10 kana rows and all 4 flick directions (~15s).
    private const val NATURAL_TENKEY_SENTENCE = "こんにちはきょうもたのしいゆめをみよう"

    // Short Romaji/English natural phrase spanning left/right hands, vowels, and space (~15s).
    private const val NATURAL_QWERTY_SENTENCE = "konnichiwa tanoshii mainichi"

    private val QUICK_TENKEY_KEYS = listOf("a", "sa", "na", "ma", "ra", "wa")
    private val QUICK_QWERTY_ANCHORS = listOf("q", "p", "f", "j", "z", "m", AdaptivePresets.KEY_ID_SPACE)

    fun buildSteps(kind: AdaptiveLayoutKind, mode: CalibrationMode): List<CalibrationStep> {
        val raw = mutableListOf<CalibrationStep>()
        when (kind) {
            AdaptiveLayoutKind.TENKEY -> when (mode) {
                CalibrationMode.NATURAL_TEXT -> {
                    val chars = NATURAL_TENKEY_SENTENCE
                    for (i in chars.indices) {
                        val ch = chars[i]
                        val src = AdaptivePresets.findTenkeySourceForChar(ch) ?: continue
                        val base = AdaptivePresets.createTenkeyBase().firstOrNull { it.id == src.first } ?: continue
                        raw += CalibrationStep(
                            index = raw.size,
                            total = 0,
                            keyId = src.first,
                            keyLabel = base.label,
                            targetChar = ch,
                            direction = src.second,
                            promptSentence = chars,
                            sentenceCharIndex = i,
                        )
                    }
                }
                CalibrationMode.QUICK -> appendTenkeyKeySteps(raw, QUICK_TENKEY_KEYS)
                CalibrationMode.PRECISE -> {
                    val allKana = listOf("a", "ka", "sa", "ta", "na", "ha", "ma", "ya", "ra", "wa", "punc")
                    appendTenkeyKeySteps(raw, allKana)
                }
            }

            AdaptiveLayoutKind.QWERTY -> when (mode) {
                CalibrationMode.NATURAL_TEXT -> {
                    val text = NATURAL_QWERTY_SENTENCE
                    val baseMap = AdaptivePresets.createQwertyBase().associateBy { it.id }
                    for (i in text.indices) {
                        val ch = text[i]
                        val keyId = if (ch == ' ') AdaptivePresets.KEY_ID_SPACE else ch.lowercaseChar().toString()
                        val key = baseMap[keyId] ?: continue
                        raw += CalibrationStep(
                            index = raw.size,
                            total = 0,
                            keyId = keyId,
                            keyLabel = key.label,
                            targetChar = ch,
                            direction = AdaptiveFlickDirection.TAP,
                            promptSentence = text,
                            sentenceCharIndex = i,
                        )
                    }
                }
                CalibrationMode.QUICK -> {
                    val baseMap = AdaptivePresets.createQwertyBase().associateBy { it.id }
                    for (kid in QUICK_QWERTY_ANCHORS) {
                        val key = baseMap[kid] ?: continue
                        raw += CalibrationStep(
                            index = raw.size,
                            total = 0,
                            keyId = kid,
                            keyLabel = key.label,
                            targetChar = if (kid == AdaptivePresets.KEY_ID_SPACE) ' ' else kid.first(),
                            direction = AdaptiveFlickDirection.TAP,
                        )
                    }
                }
                CalibrationMode.PRECISE -> {
                    val baseKeys = AdaptivePresets.createQwertyBase()
                        .filter { it.role == AdaptiveKeyRole.CHAR || it.id == AdaptivePresets.KEY_ID_SPACE }
                    for (key in baseKeys) {
                        raw += CalibrationStep(
                            index = raw.size,
                            total = 0,
                            keyId = key.id,
                            keyLabel = key.label,
                            targetChar = if (key.id == AdaptivePresets.KEY_ID_SPACE) ' ' else key.label.first(),
                            direction = AdaptiveFlickDirection.TAP,
                        )
                    }
                }
            }
        }
        val total = raw.size
        return raw.mapIndexed { idx, s -> s.copy(index = idx, total = total) }
    }

    private fun appendTenkeyKeySteps(out: MutableList<CalibrationStep>, keyIds: List<String>) {
        val baseMap = AdaptivePresets.createTenkeyBase().associateBy { it.id }
        for (kid in keyIds) {
            val base = baseMap[kid] ?: continue
            val chars = AdaptivePresets.TENKEY_KANA_MAP[kid] ?: continue
            val dirs = buildList {
                add(AdaptiveFlickDirection.TAP)
                addAll(chars.availableDirections())
            }
            for (d in dirs) {
                val ch = chars.charFor(d) ?: continue
                out += CalibrationStep(
                    index = out.size,
                    total = 0,
                    keyId = kid,
                    keyLabel = base.label,
                    targetChar = ch,
                    direction = d,
                )
            }
        }
    }

    /**
     * Synthesizes a complete [AdaptiveProfile] from recorded [samples].
     * Unsampled keys receive smooth IDW-interpolated displacements and tilt angles.
     */
    fun buildProfileFromSamples(
        kind: AdaptiveLayoutKind,
        samples: List<CalibrationSample>,
        profileId: String,
        profileName: String,
        gripTag: AdaptiveGripTag = AdaptiveGripTag.CUSTOM,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AdaptiveProfile {
        val baseKeys = AdaptivePresets.createBaseKeys(kind)
        if (samples.isEmpty()) {
            return AdaptiveProfile(
                id = profileId,
                name = profileName,
                layoutKind = kind,
                gripTag = gripTag,
                keys = baseKeys,
                updatedAtEpochMs = nowEpochMs,
            ).sanitized()
        }

        val grouped = samples.groupBy { it.keyId }
        val baseById = baseKeys.associateBy { it.id }

        data class KeyMeasure(
            val id: String,
            val bx: Float,
            val by: Float,
            val meanX: Float,
            val meanY: Float,
            val spread: Float,
            val angleDeg: Float,
            val flickVectors: AdaptiveFlickVectors?,
        )

        val measures = mutableMapOf<String, KeyMeasure>()
        for ((kid, keySamples) in grouped) {
            val base = baseById[kid] ?: continue
            val meanX = keySamples.map { it.normX }.average().toFloat().coerceIn(0.05f, 0.95f)
            val meanY = keySamples.map { it.normY }.average().toFloat().coerceIn(0.07f, 0.93f)
            val varSq = if (keySamples.size >= 2) {
                keySamples.map { (it.normX - meanX) * (it.normX - meanX) + (it.normY - meanY) * (it.normY - meanY) }
                    .average().toFloat()
            } else {
                0.0004f
            }
            val spread = kotlin.math.sqrt(varSq.toDouble()).toFloat()

            var flickVecs: AdaptiveFlickVectors? = base.flickVectors
            var tiltDeg = 0f
            val baseFlick = base.flickVectors
            if (kind == AdaptiveLayoutKind.TENKEY && baseFlick != null) {
                var built: AdaptiveFlickVectors = baseFlick
                var recordedDirs = 0
                for (dir in listOf(
                    AdaptiveFlickDirection.LEFT,
                    AdaptiveFlickDirection.TOP,
                    AdaptiveFlickDirection.RIGHT,
                    AdaptiveFlickDirection.BOTTOM,
                )) {
                    val dirSamples = keySamples.filter { it.direction == dir && hypot(it.flickNormDx, it.flickNormDy) >= 0.03f }
                    if (dirSamples.isNotEmpty()) {
                        val avgDx = dirSamples.map { it.flickNormDx }.average().toFloat()
                        val avgDy = dirSamples.map { it.flickNormDy }.average().toFloat()
                        val len = hypot(avgDx, avgDy).coerceIn(0.065f, 0.20f)
                        val ang = atan2(avgDy.toDouble(), avgDx.toDouble())
                        built = built.withDirection(dir, AdaptiveVector2((cos(ang) * len).toFloat(), (sin(ang) * len).toFloat()))
                        recordedDirs++
                    }
                }
                if (recordedDirs > 0) {
                    tiltDeg = SkewedFlickClassifier.averageTiltDegrees(built)
                    // Rotate any un-sampled direction by the measured average tilt so all 4 axes stay coherent.
                    val fallback = AdaptiveFlickVectors.defaultForAngle(tiltDeg)
                    for (dir in listOf(
                        AdaptiveFlickDirection.LEFT,
                        AdaptiveFlickDirection.TOP,
                        AdaptiveFlickDirection.RIGHT,
                        AdaptiveFlickDirection.BOTTOM,
                    )) {
                        val hasDir = keySamples.any { it.direction == dir && hypot(it.flickNormDx, it.flickNormDy) >= 0.03f }
                        if (!hasDir) {
                            built = built.withDirection(dir, fallback.forDirection(dir)!!)
                        }
                    }
                    flickVecs = built.sanitized()
                }
            }

            measures[kid] = KeyMeasure(
                id = kid,
                bx = base.baseX,
                by = base.baseY,
                meanX = meanX,
                meanY = meanY,
                spread = spread,
                angleDeg = tiltDeg,
                flickVectors = flickVecs,
            )
        }

        // Estimate QWERTY left/right ergonomic thumb tilt from measured anchor displacement slope.
        var qwertyLeftTilt = 0f
        var qwertyRightTilt = 0f
        if (kind == AdaptiveLayoutKind.QWERTY) {
            val leftM = measures.values.filter { it.bx < 0.48f }
            val rightM = measures.values.filter { it.bx > 0.52f }
            if (leftM.isNotEmpty()) {
                val avgDy = leftM.map { it.meanY - it.by }.average().toFloat()
                qwertyLeftTilt = (-6f + avgDy * 140f).coerceIn(-18f, 12f)
            }
            if (rightM.isNotEmpty()) {
                val avgDy = rightM.map { it.meanY - it.by }.average().toFloat()
                qwertyRightTilt = (6f - avgDy * 140f).coerceIn(-12f, 18f)
            }
        }

        val maxShift = if (kind == AdaptiveLayoutKind.TENKEY) 0.095f else 0.060f
        val allMeasures = measures.values.toList()

        val generatedKeys = baseKeys.map { base ->
            val direct = measures[base.id]
            if (direct != null) {
                val angle = if (kind == AdaptiveLayoutKind.TENKEY) {
                    direct.angleDeg.roundToInt().toFloat()
                } else {
                    if (base.id == AdaptivePresets.KEY_ID_SPACE) 0f
                    else if (base.baseX < 0.5f) qwertyLeftTilt.roundToInt().toFloat()
                    else qwertyRightTilt.roundToInt().toFloat()
                }
                val size = (1.03f + direct.spread * 3.8f).coerceIn(0.92f, 1.28f)
                base.copy(
                    x = direct.meanX.coerceIn((base.baseX - maxShift).coerceAtLeast(0.04f), (base.baseX + maxShift).coerceAtMost(0.96f)),
                    y = direct.meanY.coerceIn((base.baseY - maxShift).coerceAtLeast(0.06f), (base.baseY + maxShift).coerceAtMost(0.94f)),
                    sizeWeight = size,
                    angleDeg = angle,
                    flickVectors = direct.flickVectors,
                    sampleCount = grouped[base.id]?.size ?: 1,
                ).sanitized()
            } else {
                // Smooth inverse-distance-weighted interpolation for unsampled keys
                var wSum = 0f
                var dxSum = 0f
                var dySum = 0f
                var angSum = 0f
                for (m in allMeasures) {
                    val distSq = (base.baseX - m.bx) * (base.baseX - m.bx) + (base.baseY - m.by) * (base.baseY - m.by)
                    val w = 1f / (distSq + 0.045f)
                    wSum += w
                    dxSum += (m.meanX - m.bx) * w
                    dySum += (m.meanY - m.by) * w
                    angSum += m.angleDeg * w
                }
                val damp = if (base.role == AdaptiveKeyRole.CHAR) 0.90f else 0.62f
                val interpDx = ((dxSum / wSum) * damp).coerceIn(-maxShift, maxShift)
                val interpDy = ((dySum / wSum) * damp).coerceIn(-maxShift, maxShift)
                val interpAngle = if (kind == AdaptiveLayoutKind.TENKEY) {
                    (angSum / wSum).coerceIn(-24f, 24f).roundToInt().toFloat()
                } else {
                    if (base.id == AdaptivePresets.KEY_ID_SPACE) 0f
                    else {
                        val sideTilt = if (base.baseX < 0.5f) qwertyLeftTilt else qwertyRightTilt
                        (sideTilt * (0.45f + abs(base.baseX - 0.5f) * 1.1f)).roundToInt().toFloat()
                    }
                }
                base.copy(
                    x = (base.baseX + interpDx).coerceIn(0.05f, 0.95f),
                    y = (base.baseY + interpDy).coerceIn(0.07f, 0.93f),
                    angleDeg = interpAngle,
                    flickVectors = if (base.flickVectors != null) AdaptiveFlickVectors.defaultForAngle(interpAngle) else null,
                ).sanitized()
            }
        }

        val avgTilt = if (kind == AdaptiveLayoutKind.TENKEY) {
            generatedKeys.mapNotNull { it.flickVectors }.map { SkewedFlickClassifier.averageTiltDegrees(it) }
                .takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f
        } else {
            (qwertyLeftTilt + qwertyRightTilt) * 0.5f
        }

        var summary = com.kazumaproject.adaptive_keyboard.model.AdaptiveHabitSummary(
            totalSamples = samples.size,
            avgFlickTiltDeg = avgTilt,
        )
        for (s in samples) {
            summary = summary.recordHeatmapHit(s.normX, s.normY)
        }

        return AdaptiveProfile(
            id = profileId,
            name = profileName,
            layoutKind = kind,
            gripTag = gripTag,
            builtIn = false,
            keys = generatedKeys,
            habitSummary = summary,
            updatedAtEpochMs = nowEpochMs,
        ).sanitized()
    }
}
