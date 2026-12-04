package com.kazumaproject.markdownhelperkeyboard.kana_typo

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANA_TYPO_CORRECTION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate

/**
 * Dictionary-backed fallback for short isolated words (3..8 chars, e.g. katakana/IT loanwords like
 * `ろくいん` -> `ログイン`, `はすわーと` -> `パスワード`, `あふり` -> `アプリ`) where a neural reading
 * model trained on prose corpora may lack isolated word frequency, yet `KanaKanjiEngine`'s system
 * dictionary knows the exact word with a dramatically lower Viterbi cost.
 *
 * Safety invariants:
 * - Only runs when `originalScore >= MIN_POOR_ORIGINAL_SCORE` (clean short words like `ろくおん`,
 *   `かめら`, `なかの`, `てすと` score ~5000..6500 and exit immediately in O(1)).
 * - Only adds dakuten/handakuten (never arbitrary replacements) and checks at most [MAX_CANDIDATE_READINGS].
 * - Requires a massive Viterbi cost drop (`>= MIN_VITERBI_IMPROVEMENT = 2500`).
 */
object ShortWordDakutenRescue {

    const val MIN_LENGTH: Int = 3
    const val MAX_LENGTH: Int = 8
    const val MIN_POOR_ORIGINAL_SCORE: Int = 8000
    const val MIN_VITERBI_IMPROVEMENT: Int = 2500
    const val MAX_CANDIDATE_READINGS: Int = 8

    private val VOICE_ADDITIONS: Map<Char, List<Char>> = mapOf(
        'か' to listOf('が'), 'き' to listOf('ぎ'), 'く' to listOf('ぐ'), 'け' to listOf('げ'), 'こ' to listOf('ご'),
        'さ' to listOf('ざ'), 'し' to listOf('じ'), 'す' to listOf('ず'), 'せ' to listOf('ぜ'), 'そ' to listOf('ぞ'),
        'た' to listOf('だ'), 'ち' to listOf('ぢ'), 'つ' to listOf('づ'), 'て' to listOf('で'), 'と' to listOf('ど'),
        // Put handakuten first for は行 because loanword drops (`ぱすわーど`, `あぷり`, `ぱそこん`) are very common
        'は' to listOf('ぱ', 'ば'), 'ひ' to listOf('ぴ', 'び'), 'ふ' to listOf('ぷ', 'ぶ'),
        'へ' to listOf('ぺ', 'べ'), 'ほ' to listOf('ぽ', 'ぼ'),
    )

    fun isEligible(normalizedReading: String, originalConverted: List<Candidate>): Boolean {
        if (normalizedReading.length !in MIN_LENGTH..MAX_LENGTH) return false
        val best = originalConverted.firstOrNull { it.type != CANDIDATE_TYPE_PARTIAL && it.string.isNotBlank() }
        val origScore = best?.score ?: Int.MAX_VALUE
        return origScore >= MIN_POOR_ORIGINAL_SCORE
    }

    /**
     * Generates up to [MAX_CANDIDATE_READINGS] 1-edit and 2-edit dakuten/handakuten addition readings.
     */
    fun generateCandidateReadings(normalizedReading: String): List<String> {
        if (normalizedReading.length !in MIN_LENGTH..MAX_LENGTH) return emptyList()
        val voiceablePositions = ArrayList<Pair<Int, List<Char>>>()
        for (i in normalizedReading.indices) {
            val alts = VOICE_ADDITIONS[normalizedReading[i]]
            if (alts != null) {
                voiceablePositions.add(i to alts)
            }
        }
        if (voiceablePositions.isEmpty()) return emptyList()

        val out = LinkedHashSet<String>(MAX_CANDIDATE_READINGS)
        val chars = normalizedReading.toCharArray()

        // 1-char dakuten/handakuten additions
        for ((pos, alts) in voiceablePositions) {
            val orig = chars[pos]
            for (alt in alts) {
                chars[pos] = alt
                out.add(String(chars))
                if (out.size >= MAX_CANDIDATE_READINGS) {
                    chars[pos] = orig
                    return out.toList()
                }
            }
            chars[pos] = orig
        }

        // 2-char dakuten/handakuten additions (e.g. `はすわーと` -> `ぱすわーど`)
        if (voiceablePositions.size >= 2) {
            for (a in 0 until voiceablePositions.size) {
                val (posA, altsA) = voiceablePositions[a]
                val origA = chars[posA]
                for (b in a + 1 until voiceablePositions.size) {
                    val (posB, altsB) = voiceablePositions[b]
                    val origB = chars[posB]
                    // Use primary addition (handakuten for は行, dakuten for others) first
                    chars[posA] = altsA[0]
                    chars[posB] = altsB[0]
                    out.add(String(chars))
                    if (out.size >= MAX_CANDIDATE_READINGS) {
                        chars[posA] = origA
                        chars[posB] = origB
                        return out.toList()
                    }
                    // Also try secondary voiced form for は行 if slot allows
                    if (altsA.size > 1) {
                        chars[posA] = altsA[1]
                        out.add(String(chars))
                        if (out.size >= MAX_CANDIDATE_READINGS) {
                            chars[posA] = origA
                            chars[posB] = origB
                            return out.toList()
                        }
                    }
                    chars[posB] = origB
                }
                chars[posA] = origA
            }
        }

        return out.toList()
    }

    /**
     * Evaluates dictionary-backed dakuten candidates and returns up to [maxResults] `[校正]` candidates
     * whose Viterbi score improves by at least [MIN_VITERBI_IMPROVEMENT].
     */
    fun selectVerified(
        originalInput: String,
        originalConverted: List<Candidate>,
        evaluatedReadings: List<Pair<String, List<Candidate>>>,
        maxResults: Int = KanaTypoCandidateMerger.MAX_CORRECTION_CANDIDATES,
    ): List<Candidate> {
        val origBest = originalConverted.firstOrNull { it.type != CANDIDATE_TYPE_PARTIAL && it.string.isNotBlank() }
        val origScore = origBest?.score ?: return emptyList()
        if (origScore < MIN_POOR_ORIGINAL_SCORE) return emptyList()

        val candidateLength = originalInput.length.coerceIn(0, UByte.MAX_VALUE.toInt()).toUByte()
        val scored = ArrayList<Pair<Int, Candidate>>()

        for ((reading, converted) in evaluatedReadings) {
            val full = converted.filter { it.type != CANDIDATE_TYPE_PARTIAL && it.string.isNotBlank() }
            val top = full.firstOrNull() ?: continue
            val improvement = origScore - top.score
            if (improvement < MIN_VITERBI_IMPROVEMENT) continue

            for (surface in full.take(2)) {
                if (surface.string == originalInput) continue
                if (origScore - surface.score < MIN_VITERBI_IMPROVEMENT) continue
                scored.add(
                    surface.score to Candidate(
                        string = surface.string,
                        type = CANDIDATE_TYPE_KANA_TYPO_CORRECTION,
                        length = candidateLength,
                        score = Int.MIN_VALUE,
                        yomi = reading,
                    )
                )
            }
        }

        if (scored.isEmpty()) return emptyList()
        scored.sortBy { it.first }

        val seen = LinkedHashSet<String>()
        val selected = ArrayList<Candidate>(maxResults)
        for ((_, cand) in scored) {
            if (seen.add(cand.string)) {
                selected.add(cand.copy(score = Int.MIN_VALUE + selected.size))
                if (selected.size >= maxResults) break
            }
        }
        return selected
    }
}
