package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import kotlin.math.abs

data class PendingAdaptiveStroke(
    val keyId: String,
    val committedChar: Char,
    val normX: Float,
    val normY: Float,
    val flickDirection: AdaptiveFlickDirection?,
    val flickNormDx: Float,
    val flickNormDy: Float,
    val guardPrevented: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class CommitLearningOutcome(
    val updatedProfile: AdaptiveProfile,
    val appliedOnlineCount: Int,
    val appliedCorrectionCount: Int,
)

/**
 * Privacy-safe, RAM-only session buffer that bridges touch strokes with conversion commit outcomes:
 * - Drops immediately deleted strokes when Backspace guard is enabled (preventing error feedback loops).
 * - Uses typo-corrected commits (`rawReading != committedReading`) as high-value supervised labels,
 *   pulling the intended key's hitbox and flick vector toward the user's actual touch coordinates.
 * - Clears all raw stroke data on commit or reset so typed text is never persisted.
 */
class CorrectionSupervisedUpdater(
    private val maxPendingStrokes: Int = 64,
    private val maxAgeMs: Long = 45_000L,
) {
    private val pending = ArrayDeque<PendingAdaptiveStroke>(maxPendingStrokes)

    @Synchronized
    fun recordStroke(stroke: PendingAdaptiveStroke) {
        pruneLocked(stroke.timestampMs)
        while (pending.size >= maxPendingStrokes) {
            pending.removeFirst()
        }
        pending.addLast(stroke)
    }

    /**
     * Discards the most recent un-committed stroke when the user taps Backspace, preventing
     * accidental mistaps from poisoning the adapted layout.
     */
    @Synchronized
    fun onBackspace(
        profile: AdaptiveProfile,
        settings: AdaptiveSettings,
    ): AdaptiveProfile {
        if (!settings.backspaceGuardEnabled || pending.isEmpty()) return profile
        pending.removeLast()
        return profile.copy(
            habitSummary = profile.habitSummary.copy(
                backspaceRollbacks = profile.habitSummary.backspaceRollbacks + 1,
            ),
        )
    }

    @Synchronized
    fun clear() {
        pending.clear()
    }

    @Synchronized
    fun pendingSize(): Int = pending.size

    /**
     * Reconciles buffered strokes against the committed reading when a candidate is accepted.
     *
     * For matching characters (same length alignment), applies gentle online EMA adaptation.
     * When typo correction replaced a character (`rawChar != intendedChar`), applies a stronger
     * supervised update toward the intended key/direction using the user's actual touch point.
     */
    @Synchronized
    fun onReadingCommitted(
        profile: AdaptiveProfile,
        settings: AdaptiveSettings,
        rawReading: String,
        intendedReading: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CommitLearningOutcome {
        pruneLocked(nowMs)
        if (pending.isEmpty() || profile.locked) {
            pending.clear()
            return CommitLearningOutcome(profile, 0, 0)
        }

        val strokes = pending.toList()
        pending.clear()

        if (!settings.autoAdaptEnabled && !settings.correctionSupervisedEnabled) {
            return CommitLearningOutcome(profile, 0, 0)
        }

        var currentProfile = profile
        var onlineCount = 0
        var correctionCount = 0

        val canAlignCorrection = settings.correctionSupervisedEnabled &&
            rawReading.isNotEmpty() &&
            intendedReading.isNotEmpty() &&
            rawReading.length == intendedReading.length &&
            rawReading != intendedReading

        // In QWERTY Romaji mode, rawReading is kana (e.g. "ありがとう") while buffered strokes are
        // ASCII Latin keys ('a','r','i','g','a','t','o','u'). Learn directly from committed strokes
        // instead of failing 1:1 kana character alignment.
        val isQwertyRomajiCommit = profile.layoutKind == AdaptiveLayoutKind.QWERTY &&
            strokes.all { it.committedChar.lowercaseChar() in 'a'..'z' } &&
            rawReading.any { it !in '\u0000'..'\u007F' }

        if (isQwertyRomajiCommit) {
            if (settings.autoAdaptEnabled) {
                for (stroke in strokes) {
                    currentProfile = OnlineHabitAdapter.applyObservation(
                        profile = currentProfile,
                        settings = settings,
                        observation = HabitObservation(
                            keyId = stroke.keyId,
                            normX = stroke.normX,
                            normY = stroke.normY,
                            flickDirection = null,
                            flickNormDx = 0f,
                            flickNormDy = 0f,
                            guardPrevented = stroke.guardPrevented,
                        ),
                        learningMultiplier = 1.0f,
                        isCorrectionSupervised = false,
                        nowEpochMs = nowMs,
                    )
                    onlineCount++
                }
            }
            return CommitLearningOutcome(currentProfile, onlineCount, correctionCount)
        }

        // Align pending strokes right-to-left against rawReading (tolerating dakuten toggles).
        val alignedStrokes = alignStrokesToReading(strokes, rawReading)

        for (i in rawReading.indices) {
            val stroke = alignedStrokes[i] ?: continue
            val rawCh = rawReading[i]
            val intendedCh = if (canAlignCorrection) intendedReading[i] else rawCh
            val isSubstituted = canAlignCorrection &&
                AdaptivePresets.stripJapaneseModifier(rawCh) != AdaptivePresets.stripJapaneseModifier(intendedCh)

            if (isSubstituted) {
                val target = resolveIntendedTarget(profile.layoutKind, intendedCh)
                if (target != null) {
                    val (targetKeyId, targetDir) = target
                    val targetKey = currentProfile.keyById(targetKeyId)
                    // Only apply supervised shift if the user's touch was reasonably near the intended key
                    // (guards against non-spatial cognitive edits or unrelated substitutions).
                    if (targetKey != null && isSpatiallyPlausible(targetKey.x, targetKey.y, stroke.normX, stroke.normY, profile.layoutKind)) {
                        currentProfile = OnlineHabitAdapter.applyObservation(
                            profile = currentProfile,
                            settings = settings,
                            observation = HabitObservation(
                                keyId = targetKeyId,
                                normX = stroke.normX,
                                normY = stroke.normY,
                                flickDirection = targetDir ?: stroke.flickDirection,
                                flickNormDx = stroke.flickNormDx,
                                flickNormDy = stroke.flickNormDy,
                                guardPrevented = stroke.guardPrevented,
                            ),
                            learningMultiplier = 2.0f,
                            isCorrectionSupervised = true,
                            nowEpochMs = nowMs,
                        )
                        correctionCount++
                    }
                }
            } else if (settings.autoAdaptEnabled) {
                currentProfile = OnlineHabitAdapter.applyObservation(
                    profile = currentProfile,
                    settings = settings,
                    observation = HabitObservation(
                        keyId = stroke.keyId,
                        normX = stroke.normX,
                        normY = stroke.normY,
                        flickDirection = stroke.flickDirection,
                        flickNormDx = stroke.flickNormDx,
                        flickNormDy = stroke.flickNormDy,
                        guardPrevented = stroke.guardPrevented,
                    ),
                    learningMultiplier = 1.0f,
                    isCorrectionSupervised = false,
                    nowEpochMs = nowMs,
                )
                onlineCount++
            }
        }

        return CommitLearningOutcome(currentProfile, onlineCount, correctionCount)
    }

    /**
     * Direct-commit helper (e.g. QWERTY English direct input without candidate selection).
     */
    @Synchronized
    fun flushDirectStroke(
        profile: AdaptiveProfile,
        settings: AdaptiveSettings,
        stroke: PendingAdaptiveStroke,
    ): AdaptiveProfile {
        recordStroke(stroke)
        if (!settings.autoAdaptEnabled || profile.locked) return profile
        return OnlineHabitAdapter.applyObservation(
            profile = profile,
            settings = settings,
            observation = HabitObservation(
                keyId = stroke.keyId,
                normX = stroke.normX,
                normY = stroke.normY,
                flickDirection = stroke.flickDirection,
                flickNormDx = stroke.flickNormDx,
                flickNormDy = stroke.flickNormDy,
                guardPrevented = stroke.guardPrevented,
            ),
            nowEpochMs = stroke.timestampMs,
        )
    }

    private fun resolveIntendedTarget(
        layoutKind: AdaptiveLayoutKind,
        intendedChar: Char,
    ): Pair<String, AdaptiveFlickDirection?>? = when (layoutKind) {
        AdaptiveLayoutKind.TENKEY -> AdaptivePresets.findTenkeySourceForChar(intendedChar)
        AdaptiveLayoutKind.QWERTY -> {
            val lower = intendedChar.lowercaseChar()
            if (lower in 'a'..'z') lower.toString() to null else null
        }
    }

    private fun isSpatiallyPlausible(
        keyX: Float,
        keyY: Float,
        touchX: Float,
        touchY: Float,
        kind: AdaptiveLayoutKind,
    ): Boolean {
        val maxSpan = if (kind == AdaptiveLayoutKind.TENKEY) 0.36f else 0.24f
        return abs(keyX - touchX) <= maxSpan && abs(keyY - touchY) <= maxSpan
    }

    private fun alignStrokesToReading(
        strokes: List<PendingAdaptiveStroke>,
        reading: String,
    ): Array<PendingAdaptiveStroke?> {
        val out = arrayOfNulls<PendingAdaptiveStroke>(reading.length)
        if (strokes.isEmpty() || reading.isEmpty()) return out
        var scanIdx = strokes.lastIndex
        for (i in reading.lastIndex downTo 0) {
            val targetBase = AdaptivePresets.stripJapaneseModifier(reading[i].lowercaseChar())
            var j = scanIdx
            var steps = 0
            while (j >= 0 && steps < 5) {
                val strokeBase = AdaptivePresets.stripJapaneseModifier(strokes[j].committedChar.lowercaseChar())
                if (strokeBase == targetBase) {
                    out[i] = strokes[j]
                    scanIdx = j - 1
                    break
                }
                j--
                steps++
            }
        }
        return out
    }

    private fun pruneLocked(nowMs: Long) {
        while (pending.isNotEmpty() && (nowMs - pending.first().timestampMs) > maxAgeMs) {
            pending.removeFirst()
        }
    }
}
