package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import java.util.Locale

/**
 * Surfaces exact English / raw-romaji candidates when a user types an English word while
 * still in Japanese Romaji mode (e.g. `google` -> `ごおgぇ`, `apple` -> `あっpぇ`,
 * `hello` -> `へっぉ`, `line` -> `ぃね`), even when the general Romaji-candidate preference
 * is turned off.
 */
internal object RomajiEnglishCandidatePolicy {
    private const val MIN_ENGLISH_RESCUE_LENGTH = 3
    private const val MAX_LITERAL_FALLBACK_LENGTH = 24
    private const val SMALL_KANA_START_CHARS = "ぁぃぅぇぉゃゅょゎっァィゥェォャュョヮッ"
    private const val SMALL_VOWEL_OR_YOUON_CHARS = "ぁぃぅぇぉゃゅょゎァィゥェォャュョヮ"
    private const val ROMAJI_HALF_WIDTH_CANDIDATE_TYPE: Byte = 31

    fun isPureAsciiLetters(text: String): Boolean =
        text.isNotEmpty() && text.all { it in 'a'..'z' || it in 'A'..'Z' }

    fun isAllLatinLetters(text: String): Boolean =
        text.isNotEmpty() && text.all { isLatinLetter(it) }

    fun shouldQueryEnglishDictionary(rawRomaji: String?): Boolean =
        rawRomaji != null &&
            rawRomaji.length >= MIN_ENGLISH_RESCUE_LENGTH &&
            isPureAsciiLetters(rawRomaji)

    /**
     * True when [input] contains a half-width or full-width Latin letter before its last character
     * (e.g. `ごおgぇ`, `あっpぇ`, `sぁck`, `cぁうで`). Trailing pending consonants like `かn` or
     * `たべr` return `false` so normal in-progress Japanese typing is not misclassified.
     */
    fun hasInteriorUnconvertedLatin(input: String): Boolean {
        if (input.length < 2) return false
        for (i in 0 until input.length - 1) {
            if (isLatinLetter(input[i])) return true
        }
        return false
    }

    /**
     * True when [input] looks unlikely to be a valid Japanese reading (interior unconverted Latin,
     * leading small kana such as `ぃね` / `ぉぎn`, or sokuon before small kana such as `へっぉ`).
     */
    fun isUnlikelyJapaneseReading(input: String): Boolean {
        if (input.isEmpty()) return false
        if (hasInteriorUnconvertedLatin(input)) return true
        if (input[0] in SMALL_KANA_START_CHARS) return true
        for (i in 0 until input.length - 1) {
            if ((input[i] == 'っ' || input[i] == 'ッ') && input[i + 1] in SMALL_VOWEL_OR_YOUON_CHARS) {
                return true
            }
        }
        return false
    }

    fun injectEnglishCandidates(
        input: String,
        rawRomaji: String?,
        dictionaryMatches: List<String>,
        candidates: List<Candidate>,
        isBlocked: (String) -> Boolean = { false },
    ): List<Candidate> {
        if (input.isEmpty() ||
            isAllLatinLetters(input) ||
            rawRomaji.isNullOrEmpty() ||
            !isPureAsciiLetters(rawRomaji)
        ) {
            return candidates
        }
        val exactDictWords = dictionaryMatches
            .filter { it.equals(rawRomaji, ignoreCase = true) }
            .distinct()
        val hasInteriorLatin = hasInteriorUnconvertedLatin(input)
        val unlikelyJapanese = isUnlikelyJapaneseReading(input)

        val rawWordsToSurface: List<String> = when {
            exactDictWords.isNotEmpty() && rawRomaji.length >= MIN_ENGLISH_RESCUE_LENGTH -> {
                val lower = rawRomaji.lowercase(Locale.ROOT)
                val title = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
                val hasStyledCase = exactDictWords.any { it.any(Char::isUpperCase) }
                buildList {
                    if (rawRomaji.any(Char::isUpperCase)) add(rawRomaji)
                    addAll(exactDictWords)
                    add(lower)
                    if (!hasStyledCase) add(title)
                }.distinct().take(3)
            }
            hasInteriorLatin && rawRomaji.length in MIN_ENGLISH_RESCUE_LENGTH..MAX_LITERAL_FALLBACK_LENGTH -> {
                val lower = rawRomaji.lowercase(Locale.ROOT)
                val title = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
                buildList {
                    add(rawRomaji)
                    add(lower)
                    add(title)
                }.distinct().take(2)
            }
            else -> return candidates
        }

        val userPrioritizedStrings = HashSet<String>()
        var leadingUserPrioritizedCount = 0
        var stillLeadingUserPrioritized = true
        for (candidate in candidates) {
            val prioritized = ExactInputCandidatePromoter.isUserPrioritized(candidate)
            if (prioritized) {
                userPrioritizedStrings.add(candidate.string)
                if (stillLeadingUserPrioritized) leadingUserPrioritizedCount++
            } else {
                stillLeadingUserPrioritized = false
            }
        }

        val wordsToInject = rawWordsToSurface.filter { word ->
            word !in userPrioritizedStrings && !isBlocked(word)
        }
        if (wordsToInject.isEmpty()) return candidates

        val readingLength = input.length.coerceIn(1, UByte.MAX_VALUE.toInt()).toUByte()
        val injected = wordsToInject.mapIndexed { idx, word ->
            Candidate(
                string = word,
                type = ROMAJI_HALF_WIDTH_CANDIDATE_TYPE,
                length = readingLength,
                score = 18000 + idx,
                fullLength = input.length,
            )
        }
        val injectedKeys = wordsToInject.toHashSet()
        val deduped = candidates.filter { candidate ->
            ExactInputCandidatePromoter.isUserPrioritized(candidate) ||
                candidate.string !in injectedKeys
        }

        val nonUserSlot = if (unlikelyJapanese && (exactDictWords.isNotEmpty() || input.length <= 6)) {
            1
        } else {
            2
        }
        val targetIndex = (leadingUserPrioritizedCount + nonUserSlot).coerceIn(0, deduped.size)
        val merged = ArrayList<Candidate>(deduped.size + injected.size)
        merged.addAll(deduped.subList(0, targetIndex))
        merged.addAll(injected)
        merged.addAll(deduped.subList(targetIndex, deduped.size))
        return merged
    }

    private fun isLatinLetter(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in 'ａ'..'ｚ' || ch in 'Ａ'..'Ｚ'
}
