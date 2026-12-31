package com.kazumaproject.markdownhelperkeyboard.converter.glide

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import java.util.Locale

/**
 * Tracks continuously glided Hiragana/English segments inside the current composing text
 * so that:
 * 1. Multiple swipes append seamlessly without spaces for Renbunsetsu conversion.
 * 2. Tapping Backspace right after a glide deletes the entire trailing glided segment
 *    in a single tap ("Delete Slide-to-Type by Word"), while preserving normal 1-char
 *    deletion for tapped characters.
 * 3. High-frequency dual-hit English alternatives (e.g. "make" when "まけ" stays #1)
 *    are surfaced near the top of the candidate bar for 1-tap selection.
 */
class RomajiGlideSegmentTracker {
    data class Segment(
        val startOffset: Int,
        val text: String,
        val alternatives: List<String> = emptyList(),
        val englishAlternatives: List<String> = emptyList(),
    ) {
        val endOffset: Int get() = startOffset + text.length
    }

    private val segments = ArrayDeque<Segment>()

    @Synchronized
    fun recordAppendedSegment(
        prefixLength: Int,
        text: String,
        alternatives: List<String> = emptyList(),
        englishAlternatives: List<String> = emptyList(),
    ) {
        if (text.isEmpty()) return
        pruneBeyond(prefixLength)
        segments.addLast(
            Segment(
                startOffset = prefixLength,
                text = text,
                alternatives = alternatives.filter { it.isNotEmpty() && it != text }.distinct(),
                englishAlternatives = englishAlternatives
                    .filter { it.isNotEmpty() && it != text && it.all { ch -> ch in 'a'..'z' } }
                    .distinct(),
            )
        )
    }

    /**
     * If [currentInput] ends with the most recently recorded glided segment (length >= 2),
     * pops and returns that segment so the caller can delete it in a single Backspace tap.
     */
    @Synchronized
    fun popTrailingSegmentIfMatches(currentInput: String): Segment? {
        syncWithInput(currentInput)
        val last = segments.lastOrNull() ?: return null
        if (last.endOffset == currentInput.length &&
            last.text.length >= 2 &&
            currentInput.endsWith(last.text)
        ) {
            return segments.removeLast()
        }
        return null
    }

    @Synchronized
    fun trailingAlternativesFor(currentInput: String): List<String> {
        syncWithInput(currentInput)
        val last = segments.lastOrNull() ?: return emptyList()
        return if (last.endOffset == currentInput.length && currentInput.endsWith(last.text)) {
            last.alternatives
        } else {
            emptyList()
        }
    }

    /**
     * Returns dual-hit English words (e.g. ["make"]) when [currentInput] is a standalone
     * glided Hiragana word (e.g. "まけ") that also strongly matched a high-frequency English word.
     */
    @Synchronized
    fun englishAlternativesFor(currentInput: String): List<String> {
        syncWithInput(currentInput)
        val last = segments.lastOrNull() ?: return emptyList()
        return if (last.startOffset == 0 &&
            last.endOffset == currentInput.length &&
            currentInput == last.text
        ) {
            last.englishAlternatives
        } else {
            emptyList()
        }
    }

    /**
     * Injects dual-hit English candidates (lowercase + TitleCase, e.g. "make", "Make")
     * near the top of [candidates] (default index 2, right behind the top 2 Japanese candidates)
     * while deduplicating any lower-ranked duplicate entries.
     */
    fun injectDualHitEnglishCandidates(
        input: String,
        candidates: List<Candidate>,
        insertAtIndex: Int = 2,
    ): List<Candidate> {
        if (input.isEmpty() || candidates.isEmpty()) return candidates
        val englishWords = englishAlternativesFor(input)
        if (englishWords.isEmpty()) return candidates

        val readingLength = input.length.coerceIn(1, UByte.MAX_VALUE.toInt()).toUByte()
        val injected = ArrayList<Candidate>(englishWords.size * 2)
        val injectedKeys = HashSet<String>(englishWords.size * 2)
        for ((idx, word) in englishWords.take(2).withIndex()) {
            val lower = word.lowercase(Locale.ROOT)
            val title = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
            if (injectedKeys.add(lower)) {
                injected.add(
                    Candidate(
                        string = lower,
                        type = ROMAJI_HALF_WIDTH_CANDIDATE_TYPE,
                        length = readingLength,
                        score = 18000 + idx * 10,
                    )
                )
            }
            if (injectedKeys.add(title)) {
                injected.add(
                    Candidate(
                        string = title,
                        type = ROMAJI_HALF_WIDTH_CANDIDATE_TYPE,
                        length = readingLength,
                        score = 18001 + idx * 10,
                    )
                )
            }
        }
        if (injected.isEmpty()) return candidates

        val deduped = candidates.filterNot { it.string in injectedKeys }
        val targetIndex = insertAtIndex.coerceIn(0, deduped.size)
        val merged = ArrayList<Candidate>(deduped.size + injected.size)
        merged.addAll(deduped.subList(0, targetIndex))
        merged.addAll(injected)
        merged.addAll(deduped.subList(targetIndex, deduped.size))
        return merged
    }

    /**
     * Non-mutating check indicating whether [currentInput] still contains any recorded
     * Glide-produced segment verbatim (including ASCII words emitted by Romaji Glide).
     */
    @Synchronized
    fun hasActiveSegmentFor(currentInput: String): Boolean {
        if (currentInput.isEmpty() || segments.isEmpty()) return false
        return segments.any { seg ->
            seg.endOffset <= currentInput.length &&
                currentInput.regionMatches(seg.startOffset, seg.text, 0, seg.text.length)
        }
    }

    @Synchronized
    fun syncWithInput(currentInput: String) {
        if (currentInput.isEmpty()) {
            segments.clear()
            return
        }
        while (segments.isNotEmpty()) {
            val top = segments.last()
            val stillValid = top.endOffset <= currentInput.length &&
                currentInput.regionMatches(top.startOffset, top.text, 0, top.text.length)
            if (stillValid) break
            segments.removeLast()
        }
    }

    @Synchronized
    fun clear() {
        segments.clear()
    }

    private fun pruneBeyond(length: Int) {
        while (segments.isNotEmpty() && segments.last().endOffset > length) {
            segments.removeLast()
        }
    }

    companion object {
        private const val ROMAJI_HALF_WIDTH_CANDIDATE_TYPE: Byte = 31
    }
}
