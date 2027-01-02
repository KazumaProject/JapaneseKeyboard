package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.core.domain.spatial.SpatialInputSource
import com.kazumaproject.core.domain.spatial.SpatialKeyTouch

/**
 * Per-character spatial prior aligned to the normalized reading passed into [KanaTypoDecoder].
 */
data class SpatialCharPrior(
    val committedProb: Float,
    /** Candidate alternative hiragana/ASCII strings (typically 1-char) mapped to spatial prob (0..1). */
    val alternatives: Map<String, Float>,
    val isCleanCenter: Boolean,
) {
    fun bestAlternativeRatio(): Float {
        val maxAlt = alternatives.values.maxOrNull() ?: return 0f
        return if (committedProb > 1e-4f) maxAlt / committedProb else 0f
    }
}

/**
 * Privacy-safe in-memory buffer of recent [SpatialKeyTouch] observations for the active composing text.
 *
 * Aligns physical touch observations back onto `normalizedReading` without ever drifting out of sync
 * across backspaces, dakuten/small-kana toggles, cursor moves, or pastes.
 */
class SpatialTouchBuffer(
    private val maxEvents: Int = 96,
    private val maxAgeMs: Long = 30_000L,
) {
    private val events = ArrayDeque<SpatialKeyTouch>(maxEvents)

    @Synchronized
    fun record(touch: SpatialKeyTouch) {
        pruneLocked(touch.timestampMs)
        while (events.size >= maxEvents) {
            events.removeFirst()
        }
        events.addLast(touch)
    }

    @Synchronized
    fun clear() {
        events.clear()
    }

    /**
     * Returns a list of size `normalizedReading.length` (or `null` if no spatial observations align).
     */
    @Synchronized
    fun buildPriorsForReading(
        normalizedReading: String,
        mode: KanaTypoMode,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SpatialCharPrior?>? {
        pruneLocked(nowMs)
        if (events.isEmpty() || normalizedReading.isEmpty()) return null

        return when (mode) {
            KanaTypoMode.FLICK -> alignFlickPriors(normalizedReading)
            KanaTypoMode.QWERTY -> alignQwertyPriors(normalizedReading)
        }
    }

    // The decoder thresholds both alternative probabilities and their ratios to the
    // committed key. Preserve iteration order too, since ties can fill the branch cap.
    fun spatialCacheSignature(priors: List<SpatialCharPrior?>?): String {
        if (priors.isNullOrEmpty()) return ""
        return buildString {
            priors.forEachIndexed { i, prior ->
                if (prior == null) return@forEachIndexed
                if (prior.alternatives.isEmpty()) {
                    // Without alternatives only the clean-center guard affects decoding.
                    if (prior.isCleanCenter) append(i).append('C')
                    return@forEachIndexed
                }
                append(i).append(if (prior.isCleanCenter) '#' else ':')
                append(prior.committedProb.toBits())
                for ((key, probability) in prior.alternatives) {
                    append(',').append(key.length).append('=').append(key)
                    append('@').append(probability.toBits())
                }
                append(';')
            }
        }
    }

    private fun pruneLocked(nowMs: Long) {
        while (events.isNotEmpty() && (nowMs - events.first().timestampMs) > maxAgeMs) {
            events.removeFirst()
        }
    }

    /**
     * Right-to-left greedy alignment for 12-key Flick touches.
     * Tolerates in-place dakuten/handakuten/small-kana transforms applied after the base character tap.
     */
    private fun alignFlickPriors(reading: String): List<SpatialCharPrior?>? {
        val flickEvents = events.filter { it.source == SpatialInputSource.FLICK_12KEY }
        if (flickEvents.isEmpty()) return null

        val priors = arrayOfNulls<SpatialCharPrior>(reading.length)
        var eventIdx = flickEvents.lastIndex
        var matchedAny = false

        for (charIdx in reading.lastIndex downTo 0) {
            val targetCh = reading[charIdx]
            var foundIdx = -1
            var scan = eventIdx
            var steps = 0
            // Search back a few events to skip deleted/corrected strokes or dakuten key presses
            while (scan >= 0 && steps < 6) {
                val evCh = flickEvents[scan].committedChar
                if (
                    evCh == targetCh ||
                    isSameBaseFlickChar(evCh, targetCh) ||
                    isSameNormalizedBracket(evCh, targetCh)
                ) {
                    foundIdx = scan
                    break
                }
                scan--
                steps++
            }
            if (foundIdx >= 0) {
                val ev = flickEvents[foundIdx]
                val alts = LinkedHashMap<String, Float>(ev.alternatives.size)
                for (a in ev.alternatives) {
                    val altStr = a.char.toString()
                    if (altStr != targetCh.toString()) {
                        alts[altStr] = a.prob
                    }
                }
                priors[charIdx] = SpatialCharPrior(
                    committedProb = ev.committedProb,
                    alternatives = alts,
                    isCleanCenter = ev.isCleanCenter,
                )
                matchedAny = true
                eventIdx = foundIdx - 1
            }
        }
        return if (matchedAny) priors.toList() else null
    }

    /**
     * Replays recent QWERTY ASCII keystrokes through a romaji-to-kana stream to align ambiguous
     * ASCII key borders (e.g. `i/u` -> `ひ` vs `ふ`, `d/s` -> `でぃ` vs `し`, stray `g`) onto the reading.
     */
    private fun alignQwertyPriors(reading: String): List<SpatialCharPrior?>? {
        val qEvents = events.filter { it.source == SpatialInputSource.QWERTY }
        if (qEvents.isEmpty()) return null

        val asciiSeq = CharArray(qEvents.size) { qEvents[it].committedChar.lowercaseChar() }
        val chunks = convertRomajiWithTouchSpans(asciiSeq)
        val reconstructed = buildString {
            for (c in chunks) append(c.kana)
        }
        if (reconstructed.isEmpty()) return null

        // Align the tail of reconstructed kana against `reading`
        val offsetInReconstructed = reconstructed.lastIndexOf(reading)
        val baseOffset = if (offsetInReconstructed >= 0) offsetInReconstructed else {
            // Fall back to longest matching suffix if earlier text was edited
            val minLen = minOf(reconstructed.length, reading.length)
            var suffixMatch = 0
            while (suffixMatch < minLen &&
                reconstructed[reconstructed.length - 1 - suffixMatch] == reading[reading.length - 1 - suffixMatch]
            ) {
                suffixMatch++
            }
            if (suffixMatch < 2) return null
            reconstructed.length - reading.length
        }

        val priors = arrayOfNulls<SpatialCharPrior>(reading.length)
        var cursor = 0
        var matchedAny = false

        for (chunk in chunks) {
            val chunkStart = cursor
            val chunkEnd = cursor + chunk.kana.length
            cursor = chunkEnd

            val readingStart = chunkStart - baseOffset
            if (readingStart < 0 || readingStart >= reading.length) continue
            if (chunk.kana.length == 1 && reading[readingStart] != chunk.kana[0]) continue

            val spanEvents = (chunk.startTouch until chunk.endTouch).map { qEvents[it] }
            if (spanEvents.isEmpty()) continue

            val minCommitted = spanEvents.minOf { it.committedProb }
            val allClean = spanEvents.all { it.isCleanCenter }
            val altKanaMap = LinkedHashMap<String, Float>()

            for ((localIdx, ev) in spanEvents.withIndex()) {
                for (alt in ev.alternatives) {
                    val altAscii = chunk.romaji.toCharArray()
                    if (localIdx < altAscii.size) {
                        altAscii[localIdx] = alt.char.lowercaseChar()
                        val altKana = romajiToKanaSimple(String(altAscii))
                        if (altKana.length == 1 && altKana != chunk.kana) {
                            val prev = altKanaMap[altKana]
                            if (prev == null || alt.prob > prev) {
                                altKanaMap[altKana] = alt.prob
                            }
                        }
                    }
                }
            }

            if (chunk.kana.length == 1) {
                priors[readingStart] = SpatialCharPrior(
                    committedProb = minCommitted,
                    alternatives = altKanaMap,
                    isCleanCenter = allClean,
                )
                matchedAny = true
            } else {
                // Multi-char kana (e.g. `でぃ` from `di` with `d->s` yielding `し`):
                // attach spatial alternative to the head char so decoder sees the ambiguity.
                for (k in 0 until chunk.kana.length) {
                    val rPos = readingStart + k
                    if (rPos in reading.indices && reading[rPos] == chunk.kana[k]) {
                        priors[rPos] = SpatialCharPrior(
                            committedProb = minCommitted,
                            alternatives = if (k == 0) altKanaMap else emptyMap(),
                            isCleanCenter = allClean,
                        )
                        matchedAny = true
                    }
                }
            }
        }

        return if (matchedAny) priors.toList() else null
    }

    private data class RomajiChunk(
        val romaji: String,
        val kana: String,
        val startTouch: Int,
        val endTouch: Int,
    )

    private fun convertRomajiWithTouchSpans(ascii: CharArray): List<RomajiChunk> {
        val out = ArrayList<RomajiChunk>()
        var i = 0
        val n = ascii.size
        while (i < n) {
            // Double consonant -> っ (except 'n')
            if (i + 1 < n && ascii[i] == ascii[i + 1] && ascii[i] in DOUBLE_CONSONANTS) {
                out.add(RomajiChunk(ascii[i].toString(), "っ", i, i + 1))
                i++
                continue
            }
            var matched = false
            for (len in minOf(3, n - i) downTo 1) {
                val sub = String(ascii, i, len)
                val kana = ROMAJI_TABLE[sub]
                if (kana != null) {
                    out.add(RomajiChunk(sub, kana, i, i + len))
                    i += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                if (ascii[i] == 'n' && i + 1 < n && ascii[i + 1] !in "aiueoyn") {
                    out.add(RomajiChunk("n", "ん", i, i + 1))
                } else {
                    out.add(RomajiChunk(ascii[i].toString(), ascii[i].toString(), i, i + 1))
                }
                i++
            }
        }
        return out
    }

    private fun romajiToKanaSimple(romaji: String): String {
        val chunks = convertRomajiWithTouchSpans(romaji.toCharArray())
        return buildString { for (c in chunks) append(c.kana) }
    }

    private fun isSameBaseFlickChar(base: Char, transformed: Char): Boolean {
        val b = BASE_FLICK_CANONICAL[base] ?: base
        val t = BASE_FLICK_CANONICAL[transformed] ?: transformed
        return b == t
    }

    private fun isSameNormalizedBracket(a: Char, b: Char): Boolean =
        (a == '（' && b == '(') || (a == '(' && b == '（') ||
            (a == '）' && b == ')') || (a == ')' && b == '）')

    companion object {
        private val DOUBLE_CONSONANTS = setOf(
            'b', 'c', 'd', 'f', 'g', 'h', 'j', 'k', 'l', 'm', 'p', 'q', 'r', 's', 't', 'v', 'w', 'x', 'y', 'z'
        )

        private val BASE_FLICK_CANONICAL: Map<Char, Char> = mapOf(
            'が' to 'か', 'ぎ' to 'き', 'ぐ' to 'く', 'げ' to 'け', 'ご' to 'こ',
            'ざ' to 'さ', 'じ' to 'し', 'ず' to 'す', 'ぜ' to 'せ', 'ぞ' to 'そ',
            'だ' to 'た', 'ぢ' to 'ち', 'づ' to 'つ', 'で' to 'て', 'ど' to 'と',
            'ば' to 'は', 'び' to 'ひ', 'ぶ' to 'ふ', 'べ' to 'へ', 'ぼ' to 'ほ',
            'ぱ' to 'は', 'ぴ' to 'ひ', 'ぷ' to 'ふ', 'ぺ' to 'へ', 'ぽ' to 'ほ',
            'ゔ' to 'う', 'ぁ' to 'あ', 'ぃ' to 'い', 'ぅ' to 'う', 'ぇ' to 'え', 'ぉ' to 'お',
            'っ' to 'つ', 'ゃ' to 'や', 'ゅ' to 'ゆ', 'ょ' to 'よ', 'ゎ' to 'わ',
        )

        private val ROMAJI_TABLE: Map<String, String> = mapOf(
            "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
            "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
            "sa" to "さ", "si" to "し", "shi" to "し", "su" to "す", "se" to "せ", "so" to "そ",
            "ta" to "た", "ti" to "ち", "chi" to "ち", "tu" to "つ", "tsu" to "つ", "te" to "て", "to" to "と",
            "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の", "nn" to "ん",
            "ha" to "は", "hi" to "ひ", "hu" to "ふ", "fu" to "ふ", "he" to "へ", "ho" to "ほ",
            "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
            "ya" to "や", "yu" to "ゆ", "yo" to "よ",
            "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
            "wa" to "わ", "wo" to "を",
            "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
            "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
            "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
            "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
            "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
            "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ",
            "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ", "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
            "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ", "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ",
            "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
            "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
            "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
            "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
            "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
            "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ", "zya" to "じゃ", "zyu" to "じゅ", "zyo" to "じょ",
            "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
            "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
            "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ",
            "dha" to "でゃ", "dhi" to "でぃ", "dhu" to "でゅ", "dhe" to "でぇ", "dho" to "でょ",
            "thi" to "てぃ", "xtu" to "っ", "ltu" to "っ",
            "xa" to "ぁ", "xi" to "ぃ", "xu" to "ぅ", "xe" to "ぇ", "xo" to "ぉ",
            "xya" to "ゃ", "xyu" to "ゅ", "xyo" to "ょ",
            "la" to "ぁ", "li" to "ぃ", "lu" to "ぅ", "le" to "ぇ", "lo" to "ぉ",
            "lya" to "ゃ", "lyu" to "ゅ", "lyo" to "ょ",
            "-" to "ー",
        )
    }
}
