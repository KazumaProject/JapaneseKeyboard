package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult

data class VoiceCandidateSession(
    val generationToken: Long,
    val surfaceText: String,
    val nBestTexts: List<String>,
    val language: String,
    val estimatedReading: String? = null,
    val readingConversionCompleted: Boolean = false,
)

/**
 * Merges speech recognition N-best results and reading-estimated kana-kanji conversion candidates
 * into a deduplicated [Candidate] list whose `length` / `fullLength` match the active composing
 * surface text so selecting any candidate replaces the entire active voice segment cleanly.
 */
object VoiceCandidateCoordinator {
    const val MAX_VOICE_CANDIDATES = 20
    private const val MIN_EXACT_CANDIDATES_BEFORE_LONGER_FALLBACK = 4
    private const val VOICE_CANDIDATE_TYPE: Byte = 1

    fun buildCandidates(
        primarySurface: String,
        nBestSurfaces: List<String>,
        estimatedReadingResult: EstimatedReadingResult? = null,
        convertedFromReading: List<Candidate> = emptyList(),
        maxCandidates: Int = MAX_VOICE_CANDIDATES,
    ): List<Candidate> {
        if (primarySurface.isEmpty()) return emptyList()

        val surfaceLen = primarySurface.length
        val surfaceLenByte = surfaceLen.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte()
        val reading = estimatedReadingResult?.reading?.takeIf { it.isNotEmpty() }
        val result = ArrayList<Candidate>(maxCandidates)
        val seen = HashSet<String>(maxCandidates * 2)
        var score = 100

        fun addCandidate(text: String, yomi: String? = reading) {
            if (result.size >= maxCandidates) return
            if (text.isEmpty() || !seen.add(text)) return
            result.add(
                Candidate(
                    string = text,
                    type = VOICE_CANDIDATE_TYPE,
                    length = surfaceLenByte,
                    score = score++,
                    yomi = yomi,
                    fullLength = surfaceLen,
                ),
            )
        }

        // 1. Always protect the top speech-recognition transcript as candidate #1
        addCandidate(primarySurface)

        // 2. Append remaining N-best recognition hypotheses
        for (alt in nBestSurfaces) {
            addCandidate(alt)
        }

        // 3. Append exact-length kana-kanji conversion candidates derived from the estimated reading
        //    first so true homophones are never crowded out by longer prefix prediction completions.
        val longerConversions = if (reading != null) ArrayList<Candidate>() else null
        for (converted in convertedFromReading) {
            if (reading != null) {
                val effLen = converted.effectiveLength
                if (effLen < reading.length) continue
                if (effLen > reading.length) {
                    longerConversions?.add(converted)
                    continue
                }
            }
            addCandidate(converted.commitText.ifEmpty { converted.string })
        }

        // 4. Append the estimated hiragana reading itself so users can inspect or reconvert
        if (reading != null && reading != primarySurface) {
            addCandidate(reading)
        }

        // 5. Only fall back to longer completion candidates when exact-length candidates are sparse.
        if (longerConversions != null && result.size < MIN_EXACT_CANDIDATES_BEFORE_LONGER_FALLBACK) {
            for (converted in longerConversions) {
                addCandidate(converted.commitText.ifEmpty { converted.string })
            }
        }

        return result
    }
}
