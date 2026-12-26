package com.kazumaproject.markdownhelperkeyboard.zeroquery

import android.content.res.AssetManager
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import java.io.IOException

private const val TOKEN_ENTRY_SIZE = 16
private const val NORMAL_TOKEN_PATH = "mozc/zero_query/zero_query_token.data"
private const val NORMAL_STRING_PATH = "mozc/zero_query/zero_query_string.data"
private const val NUMBER_TOKEN_PATH = "mozc/zero_query/zero_query_number_token.data"
private const val NUMBER_STRING_PATH = "mozc/zero_query/zero_query_number_string.data"
private const val DEFAULT_NUMBER_SUFFIX_KEY = "default"

private const val OFFICIAL_WORD_DEFAULT_SCORE = 3880
private const val LEFT_CONTEXT_SUFFIX_PENALTY = 40
private const val INTERNAL_SUFFIX_BASE_PENALTY = 140
private const val INTERNAL_SUFFIX_STEP_PENALTY = 25
private const val TAIL_NUMBER_MAX_SUFFIXES = 10
private const val MAX_EMOJI_OR_SYMBOL_SUGGESTIONS = 8
private const val MAX_CONTEXT_TRIGRAM_KEY_LENGTH = 16
private const val MAX_INTERNAL_SUFFIX_LENGTH = 12

const val ZERO_QUERY_CANDIDATE_TYPE: Byte = 9

enum class ZeroQueryType(val code: Int) {
    None(0),
    NumberSuffix(1),
    Emoticon(2),
    Emoji(3),
    ;

    companion object {
        fun fromCode(code: Int): ZeroQueryType =
            values().firstOrNull { it.code == code }
                ?: error("Invalid zero query type: type=$code")
    }
}

enum class ZeroQuerySource { Dictionary, GenericParticle, Decoration }

data class ZeroQuerySuggestion(
    val value: String,
    val type: ZeroQueryType,
    val score: Int = 0,
    val source: ZeroQuerySource = ZeroQuerySource.Dictionary,
    val blocksCategory: Boolean = type == ZeroQueryType.NumberSuffix,
) {
    val isWordOrNumberContinuation: Boolean
        get() = when (type) {
            ZeroQueryType.NumberSuffix -> true
            ZeroQueryType.Emoji, ZeroQueryType.Emoticon -> false
            ZeroQueryType.None -> isWordLikeZeroQueryValue(value)
        }
}

interface ZeroQueryAssetReader {
    fun readBytes(path: String): ByteArray

    fun readBytesOrNull(path: String): ByteArray? =
        runCatching { readBytes(path) }.getOrNull()
}

class AndroidZeroQueryAssetReader(
    private val assetManager: AssetManager,
) : ZeroQueryAssetReader {
    override fun readBytes(path: String): ByteArray =
        assetManager.open(path).use { it.readBytes() }

    override fun readBytesOrNull(path: String): ByteArray? =
        try {
            assetManager.open(path).use { it.readBytes() }
        } catch (_: IOException) {
            null
        }
}

class LazyZeroQueryProvider(
    private val factory: () -> ZeroQueryProvider,
) {
    private var provider: ZeroQueryProvider? = null

    val isInitialized: Boolean
        @Synchronized get() = provider != null

    @Synchronized
    fun getIfEnabled(enabled: Boolean): ZeroQueryProvider? {
        if (!enabled) {
            return null
        }
        return provider ?: factory().also { provider = it }
    }

    @Synchronized
    fun release() {
        provider = null
    }
}

class ZeroQueryProvider(
    private val reader: ZeroQueryAssetReader,
) {
    private val normalDict: ZeroQueryDict by lazy {
        ZeroQueryDict(
            tokenBytes = reader.readBytes(NORMAL_TOKEN_PATH),
            stringBytes = reader.readBytes(NORMAL_STRING_PATH),
        )
    }

    private val numberDict: ZeroQueryDict by lazy {
        ZeroQueryDict(
            tokenBytes = reader.readBytes(NUMBER_TOKEN_PATH),
            stringBytes = reader.readBytes(NUMBER_STRING_PATH),
        )
    }

    private val ngramDict: PackedZeroQueryNgramDictionary by lazy {
        val bytes = reader.readBytesOrNull(ZERO_QUERY_NGRAM_ASSET_PATH)
        if (bytes == null || bytes.isEmpty()) {
            PackedZeroQueryNgramDictionary.EMPTY
        } else {
            runCatching { PackedZeroQueryNgramDictionary.read(bytes) }
                .getOrDefault(PackedZeroQueryNgramDictionary.EMPTY)
        }
    }

    fun lookup(key: String): List<ZeroQuerySuggestion> =
        lookupContextual(currentKey = key, previousKey = null, wordOnly = false)

    /**
     * Boundary-aware contextual lookup combining:
     * 1. Exact & boundary-clipped Trigrams (`previousKey + currentKey`)
     * 2. Exact Bigrams (`currentKey`) across bundled `ZQNG` n-gram and official Mozc rules
     * 3. Boundary-aware internal suffix backoff (`資料をご確認` -> `ご確認`, forbidding mid-Kanji/mid-Katakana splits)
     * 4. Pure-number and trailing-number counter suffixes (`30` -> `分...`, `3月15` -> `日...`)
     * 5. Emoji, emoticons, and decorative symbols placed after word continuations (omitted when [wordOnly] is true)
     */
    fun lookupContextual(
        currentKey: String,
        previousKey: String? = null,
        wordOnly: Boolean = false,
        includeParticlesAndPunctuation: Boolean = true,
        punctuationOnly: Boolean = false,
    ): List<ZeroQuerySuggestion> {
        if (currentKey.isBlank()) {
            return emptyList()
        }

        if (punctuationOnly) {
            if (!includeParticlesAndPunctuation) return emptyList()
            return buildTerminalPunctuationSuggestions(currentKey)
        }

        val pureNumberKey = normalizeNumberKeyOrNull(currentKey)
        if (pureNumberKey != null) {
            return lookupPureNumberKey(
                rawKey = currentKey,
                normalizedNumberKey = pureNumberKey,
                previousKey = previousKey,
                wordOnly = wordOnly,
                includeParticlesAndPunctuation = includeParticlesAndPunctuation,
            )
        }

        val scoredWords = ArrayList<ZeroQuerySuggestion>(28)
        val decorativeOrEmoji = ArrayList<ZeroQuerySuggestion>(8)
        var hasCorpusParticleOrPunct = false

        // 1. Trigram context lookup (`previousKey + currentKey` and boundary suffixes of `previousKey`)
        val cleanPrev = previousKey?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPrev != null) {
            val fullTrigramKey = cleanPrev + currentKey
            if (fullTrigramKey.length <= MAX_CONTEXT_TRIGRAM_KEY_LENGTH) {
                if (
                    collectHitsForKey(
                        lookupKey = fullTrigramKey,
                        penalty = 0,
                        wordOnly = wordOnly,
                        includeParticlesAndPunctuation = includeParticlesAndPunctuation,
                        out = scoredWords,
                    )
                ) {
                    hasCorpusParticleOrPunct = true
                }
            }
            for (prevSuffix in extractLeftContextSuffixes(cleanPrev)) {
                val clippedKey = prevSuffix + currentKey
                if (clippedKey.length <= MAX_CONTEXT_TRIGRAM_KEY_LENGTH) {
                    if (
                        collectHitsForKey(
                            lookupKey = clippedKey,
                            penalty = LEFT_CONTEXT_SUFFIX_PENALTY,
                            wordOnly = wordOnly,
                            includeParticlesAndPunctuation = includeParticlesAndPunctuation,
                            out = scoredWords,
                        )
                    ) {
                        hasCorpusParticleOrPunct = true
                    }
                }
            }
        }

        // 2. Exact Bigram lookup (`currentKey`)
        val exactMozcHits = normalDict.lookup(currentKey, includeParticlesAndPunctuation)
        for (entry in ngramDict.lookup(currentKey)) {
            if (!shouldIncludeNgramEntry(entry, wordOnly, includeParticlesAndPunctuation)) continue
            if (entry.kind == ZeroQueryNgramKind.ParticleOrPunct) {
                hasCorpusParticleOrPunct = true
            }
            scoredWords += ZeroQuerySuggestion(
                value = entry.value,
                type = ZeroQueryType.None,
                score = entry.score,
            )
        }
        for (mozcHit in exactMozcHits) {
            if (mozcHit.isWordOrNumberContinuation) {
                scoredWords += mozcHit.copy(score = OFFICIAL_WORD_DEFAULT_SCORE)
            } else if (
                !wordOnly &&
                decorativeOrEmoji.size < MAX_EMOJI_OR_SYMBOL_SUGGESTIONS &&
                (includeParticlesAndPunctuation || mozcHit.type != ZeroQueryType.None)
            ) {
                decorativeOrEmoji += mozcHit.copy(source = ZeroQuerySource.Decoration)
            }
        }

        // 3. Boundary-aware internal suffix backoff on compound committed strings (e.g., `資料をご確認` -> `ご確認`)
        val internalSuffixes = extractBoundaryAwareSuffixes(currentKey)
        internalSuffixes.forEachIndexed { idx, suffix ->
            val penalty = INTERNAL_SUFFIX_BASE_PENALTY + idx * INTERNAL_SUFFIX_STEP_PENALTY
            if (
                collectHitsForKey(
                    lookupKey = suffix,
                    penalty = penalty,
                    wordOnly = wordOnly,
                    includeParticlesAndPunctuation = includeParticlesAndPunctuation,
                    out = scoredWords,
                )
            ) {
                hasCorpusParticleOrPunct = true
            }
        }

        // 4. Context-aware OOV grammatical particle & punctuation fallback (Gboard-style)
        if (includeParticlesAndPunctuation) {
            appendGrammaticalParticleAndPunctFallback(
                currentKey = currentKey,
                wordOnly = wordOnly,
                hasCorpusParticleOrPunct = hasCorpusParticleOrPunct,
                hasHighConfidenceIdiom = scoredWords.any { it.score >= 3500 },
                out = scoredWords,
            )
        }

        // Sort word/particle/punctuation continuations by unified descending score
        scoredWords.sortByDescending { it.score }

        // 5. Trailing-number counter suffix backoff (e.g., `3月15` -> `日...`, `約30` -> `分...`)
        val trailingNumberHits = lookupTrailingNumberSuffixes(currentKey, includeParticlesAndPunctuation)

        val combined = ArrayList<ZeroQuerySuggestion>(
            scoredWords.size + trailingNumberHits.size + decorativeOrEmoji.size
        )
        combined.addAll(scoredWords)
        combined.addAll(trailingNumberHits)
        if (!wordOnly) {
            combined.addAll(decorativeOrEmoji)
        }

        return deduplicateNonBlank(combined)
    }

    private fun lookupPureNumberKey(
        rawKey: String,
        normalizedNumberKey: String,
        previousKey: String?,
        wordOnly: Boolean,
        includeParticlesAndPunctuation: Boolean,
    ): List<ZeroQuerySuggestion> {
        val result = ArrayList<ZeroQuerySuggestion>(32)
        val cleanPrev = previousKey?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPrev != null) {
            val trigramKey = cleanPrev + normalizedNumberKey
            if (trigramKey.length <= MAX_CONTEXT_TRIGRAM_KEY_LENGTH) {
                collectHitsForKey(
                    lookupKey = trigramKey,
                    penalty = 0,
                    wordOnly = wordOnly,
                    includeParticlesAndPunctuation = includeParticlesAndPunctuation,
                    out = result,
                )
                result.sortByDescending { it.score }
            }
        }
        val rawNormal = normalDict.lookup(rawKey, includeParticlesAndPunctuation)
        result += if (wordOnly) {
            rawNormal.filter { it.isWordOrNumberContinuation }
        } else if (!includeParticlesAndPunctuation) {
            rawNormal.filter { it.isWordOrNumberContinuation || it.type != ZeroQueryType.None }
        } else {
            rawNormal
        }
        result += numberDict.lookup(normalizedNumberKey, includeParticlesAndPunctuation)
        result += numberDict.lookup(DEFAULT_NUMBER_SUFFIX_KEY, includeParticlesAndPunctuation)
        return deduplicateNonBlank(result)
    }

    private fun shouldIncludeNgramEntry(
        entry: ZeroQueryNgramEntry,
        wordOnly: Boolean,
        includeParticlesAndPunctuation: Boolean,
    ): Boolean {
        // Some curated phrases also end with a standalone punctuation entry.
        if (!includeParticlesAndPunctuation &&
            (entry.kind == ZeroQueryNgramKind.ParticleOrPunct || isStandaloneParticleOrPunctuation(entry.value))
        ) return false
        return !wordOnly || isWordLikeZeroQueryValue(entry.value)
    }

    /**
     * Collects matching n-gram & official Mozc word entries into [out].
     * @return true if at least one [ZeroQueryNgramKind.ParticleOrPunct] entry matched.
     */
    private fun collectHitsForKey(
        lookupKey: String,
        penalty: Int,
        wordOnly: Boolean,
        includeParticlesAndPunctuation: Boolean,
        out: MutableList<ZeroQuerySuggestion>,
    ): Boolean {
        var sawParticleOrPunct = false
        for (entry in ngramDict.lookup(lookupKey)) {
            if (!shouldIncludeNgramEntry(entry, wordOnly, includeParticlesAndPunctuation)) continue
            if (entry.kind == ZeroQueryNgramKind.ParticleOrPunct) {
                sawParticleOrPunct = true
            }
            out += ZeroQuerySuggestion(
                value = entry.value,
                type = ZeroQueryType.None,
                score = (entry.score - penalty).coerceAtLeast(1),
            )
        }
        for (mozcHit in normalDict.lookup(lookupKey, includeParticlesAndPunctuation)) {
            if (mozcHit.isWordOrNumberContinuation) {
                out += mozcHit.copy(score = (OFFICIAL_WORD_DEFAULT_SCORE - penalty).coerceAtLeast(1))
            }
        }
        return sawParticleOrPunct
    }

    private fun lookupTrailingNumberSuffixes(
        key: String,
        includeParticlesAndPunctuation: Boolean,
    ): List<ZeroQuerySuggestion> {
        val tail = extractSafeTrailingNumberOrNull(key) ?: return emptyList()
        val (numberKey, precedingChar) = tail
        val forbiddenUnit = precedingChar?.toString()
        val preferredSubUnit = when (precedingChar) {
            '年' -> "月"
            '月' -> "日"
            '時' -> "分"
            '分' -> "秒"
            else -> null
        }
        val specific = numberDict.lookup(numberKey, includeParticlesAndPunctuation)
        val defaults = numberDict.lookup(DEFAULT_NUMBER_SUFFIX_KEY, includeParticlesAndPunctuation)
        val out = ArrayList<ZeroQuerySuggestion>(TAIL_NUMBER_MAX_SUFFIXES)
        val seen = HashSet<String>(TAIL_NUMBER_MAX_SUFFIXES * 2)
        if (preferredSubUnit != null && seen.add(preferredSubUnit)) {
            out += ZeroQuerySuggestion(
                value = preferredSubUnit,
                type = ZeroQueryType.NumberSuffix,
                score = 1280,
            )
        }
        for (item in specific.asSequence() + defaults.asSequence()) {
            val v = item.value
            if (v.isBlank() || v == forbiddenUnit) continue
            if (seen.add(v)) {
                out += item.copy(score = 1200 - out.size * 20)
                if (out.size >= TAIL_NUMBER_MAX_SUFFIXES) break
            }
        }
        return out
    }

    private fun deduplicateNonBlank(items: List<ZeroQuerySuggestion>): List<ZeroQuerySuggestion> {
        val seen = HashSet<String>(items.size)
        val result = ArrayList<ZeroQuerySuggestion>(items.size)
        for (suggestion in items) {
            val value = suggestion.value
            if (value.isBlank()) continue
            if (seen.add(value)) {
                result.add(suggestion)
            } else if (suggestion.blocksCategory) {
                // A higher-scoring dictionary hit can mask the same comma or counter.
                // Keep its rank and origin while preserving the rule that blocked completion.
                val index = result.indexOfFirst { it.value == value }
                if (!result[index].blocksCategory) result[index] = result[index].copy(blocksCategory = true)
            }
        }
        return result
    }
}

private enum class CharScript {
    HIRAGANA,
    KATAKANA,
    KANJI,
    ASCII_ALNUM,
    DIGIT,
    OTHER,
}

private fun classifyScript(ch: Char): CharScript {
    val code = ch.code
    return when {
        ch in '0'..'9' || code in 0xFF10..0xFF19 -> CharScript.DIGIT
        ch in 'A'..'Z' || ch in 'a'..'z' || code in 0xFF21..0xFF3A || code in 0xFF41..0xFF5A -> CharScript.ASCII_ALNUM
        code in 0x3041..0x3096 -> CharScript.HIRAGANA
        // Treat prolonged sound mark 'ー' as Katakana so Katakana words (`インターネット`) are never split mid-word
        code in 0x30A1..0x30FA || ch == 'ー' -> CharScript.KATAKANA
        code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || ch == '々' || ch == '〆' -> CharScript.KANJI
        else -> CharScript.OTHER
    }
}

private val BOUNDARY_PARTICLES: Set<Char> = setOf(
    'は', 'が', 'を', 'に', 'で', 'と', 'も', 'の', 'へ', 'や',
    '、', '。', '！', '？', '!', '?', ' ', '　', '」', '』', '）', ')'
)

private val QUESTION_PREDICATE_SUFFIXES: List<String> = listOf(
    "でしょうか",
    "ませんか",
    "ですか",
    "ますか",
    "かな",
    "かしら",
)

private val TERMINAL_PREDICATE_SUFFIXES_FOR_PUNCT: List<String> = listOf(
    "ませんでした",
    "ございました",
    "いたしました",
    "くださいませ",
    "申し上げます",
    "ございます",
    "いたします",
    "致します",
    "致しました",
    "ください",
    "下さい",
    "でした",
    "ました",
    "ません",
    "ですね",
    "ますね",
    "ですよ",
    "ますよ",
    "である",
    "だった",
    "です",
    "ます",
)

private val CLAUSE_COMMA_SUFFIXES: List<String> = listOf(
    "つきましては",
    "恐れ入りますが",
    "恐縮ですが",
    "けれども",
    "けれど",
    "ですが",
    "ますが",
    "ものの",
    "なので",
    "ので",
    "から",
    "たら",
    "なら",
    "けど",
)

private val PERSON_HONORIFIC_SUFFIXES: List<String> = listOf(
    "さん", "ちゃん", "くん", "氏",
)

private val DATE_TIME_COUNTER_CHARS: Set<Char> = setOf(
    '年', '月', '日', '時', '分', '秒', '週', '曜',
)

internal fun buildTerminalPunctuationSuggestions(currentKey: String): List<ZeroQuerySuggestion> {
    val trimmed = currentKey.trim()
    val items = if (QUESTION_PREDICATE_SUFFIXES.any { trimmed.endsWith(it) }) {
        listOf("？" to 1320, "。" to 1240, "、" to 1180)
    } else {
        listOf("。" to 1320, "、" to 1260, "！" to 1200, "？" to 1150)
    }
    return items.map { (p, sc) ->
        ZeroQuerySuggestion(value = p, type = ZeroQueryType.None, score = sc)
    }
}

private fun appendGrammaticalParticleAndPunctFallback(
    currentKey: String,
    wordOnly: Boolean,
    hasCorpusParticleOrPunct: Boolean,
    hasHighConfidenceIdiom: Boolean,
    out: MutableList<ZeroQuerySuggestion>,
) {
    val trimmed = currentKey.trim()
    if (trimmed.isEmpty()) return
    val lastChar = trimmed.last()
    if (lastChar in BOUNDARY_PARTICLES && lastChar in setOf('。', '、', '！', '？', '!', '?')) {
        return
    }

    // 1. Punctuation fallback for inflected predicates & clause connectors (only when !wordOnly)
    if (!wordOnly) {
        fun addPunctuation(value: String, score: Int) {
            out += ZeroQuerySuggestion(value, ZeroQueryType.None, score, blocksCategory = true)
        }

        val hasKanjiOrKatakana = trimmed.any {
            val sc = classifyScript(it)
            sc == CharScript.KANJI || sc == CharScript.KATAKANA
        }
        when {
            QUESTION_PREDICATE_SUFFIXES.any { trimmed.endsWith(it) } -> {
                addPunctuation("？", 1320)
                addPunctuation("。", 1240)
                addPunctuation("、", 1180)
                return
            }
            TERMINAL_PREDICATE_SUFFIXES_FOR_PUNCT.any { trimmed.endsWith(it) } -> {
                addPunctuation("。", 1320)
                addPunctuation("、", 1260)
                addPunctuation("！", 1200)
                addPunctuation("？", 1150)
                return
            }
            // Require Kanji/Katakana or >=4 chars so 3-char pure-hiragana nouns ("たから", "ちから", "からて") never misfire
            (
                (hasKanjiOrKatakana || trimmed.length >= 4) &&
                    (
                        CLAUSE_COMMA_SUFFIXES.any { trimmed.endsWith(it) } ||
                            (trimmed.length > 2 && (lastChar == 'て' || lastChar == 'で') && hasKanjiOrKatakana)
                        )
                ) -> {
                addPunctuation("、", 1240)
                return
            }
        }
    }

    // 2. OOV bare nominal -> case/topic particle fallback when unseen in ZQNG
    if (hasCorpusParticleOrPunct || hasHighConfidenceIdiom) return
    val fallbackParticles = inferOovNominalFallbackParticles(trimmed) ?: return
    fallbackParticles.forEachIndexed { idx, particle ->
        out += ZeroQuerySuggestion(
            value = particle,
            type = ZeroQueryType.None,
            score = 960 - idx * 20,
            source = ZeroQuerySource.GenericParticle,
        )
    }
}

internal fun inferOovNominalFallbackParticles(trimmed: String): List<String>? {
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() || it in setOf('。', '、', '！', '？', '!', '?', '「', '」', '（', '）') }) {
        return null
    }
    if (normalizeNumberKeyOrNull(trimmed) != null) return null

    // Person honorifics (e.g., "山田さん", "スミレちゃん")
    if (
        trimmed.length >= 3 &&
        PERSON_HONORIFIC_SUFFIXES.any { trimmed.endsWith(it) } &&
        trimmed.any {
            val sc = classifyScript(it)
            sc == CharScript.KANJI || sc == CharScript.KATAKANA || sc == CharScript.ASCII_ALNUM
        }
    ) {
        return listOf("は", "が", "の", "に", "と", "も")
    }

    val lastChar = trimmed.last()
    val lastScript = classifyScript(lastChar)

    // Date / time counter expressions (e.g., "3月15日", "30分", "2026年")
    if (
        lastChar in DATE_TIME_COUNTER_CHARS &&
        trimmed.any { classifyScript(it) == CharScript.DIGIT }
    ) {
        return listOf("は", "に", "から", "の", "で", "まで")
    }

    // Bare Kanji, Katakana, or >=2-char ASCII proper/technical nouns (no trailing Hiragana particle or okurigana)
    if (
        lastScript == CharScript.KANJI ||
        lastScript == CharScript.KATAKANA ||
        (lastScript == CharScript.ASCII_ALNUM && trimmed.length >= 2)
    ) {
        return listOf("は", "が", "を", "の", "に", "で", "も", "と")
    }
    return null
}

/**
 * Extracts valid suffix lookup keys inside a multi-word committed string `text` (longest first),
 * strictly forbidding mid-Kanji (`東|京都`, `無|関心`), mid-Katakana (`インタ|ーネット`), mid-ASCII,
 * and 1-2 character pure-Hiragana (`た|から`) false-positive splits.
 */
internal fun extractBoundaryAwareSuffixes(text: String): List<String> {
    if (text.length < 3) return emptyList()
    val results = ArrayList<String>(6)
    var startIdx = (text.length - MAX_INTERNAL_SUFFIX_LENGTH).coerceAtLeast(1)
    if (startIdx < text.length && text[startIdx].isLowSurrogate()) {
        startIdx += 1
    }
    for (idx in startIdx until text.length) {
        val suffixLen = text.length - idx
        if (suffixLen < 2) break

        val prevChar = text[idx - 1]
        val currChar = text[idx]
        if (prevChar.isHighSurrogate() && currChar.isLowSurrogate()) continue
        val prevScript = classifyScript(prevChar)
        val currScript = classifyScript(currChar)

        // Never split inside contiguous Kanji, Katakana, ASCII, or Digit runs
        val sameContentRun =
            (prevScript == CharScript.KANJI && currScript == CharScript.KANJI) ||
                (prevScript == CharScript.KATAKANA && currScript == CharScript.KATAKANA) ||
                (prevScript == CharScript.ASCII_ALNUM && currScript == CharScript.ASCII_ALNUM) ||
                (prevScript == CharScript.DIGIT && currScript == CharScript.DIGIT)
        if (sameContentRun) continue

        val isBoundary = (prevChar in BOUNDARY_PARTICLES) || (prevScript != currScript)
        if (!isBoundary) continue

        val suffix = text.substring(idx)
        val hasKanjiOrKatakana = suffix.any {
            val sc = classifyScript(it)
            sc == CharScript.KANJI || sc == CharScript.KATAKANA
        }
        // Pure-hiragana suffixes must be at least 3 chars (`ご確認`, `よろしく`, `ありがとう`)
        // to avoid matching 2-char endings like `たから` -> `から`.
        if (suffix.length >= 3 || (suffix.length >= 2 && hasKanjiOrKatakana)) {
            results += suffix
        }
    }
    return results
}

/**
 * Extracts valid trailing context chunks from `previousContext` (e.g. editor text before cursor)
 * so `"今日はいつも"` + `"ありがとう"` can form trigram `"いつもありがとう"`.
 */
internal fun extractLeftContextSuffixes(previousContext: String): List<String> {
    if (previousContext.length < 2) return emptyList()
    val results = ArrayList<String>(3)
    var startIdx = (previousContext.length - 12).coerceAtLeast(1)
    if (startIdx < previousContext.length && previousContext[startIdx].isLowSurrogate()) {
        startIdx += 1
    }
    for (idx in startIdx until previousContext.length) {
        val prevChar = previousContext[idx - 1]
        val currChar = previousContext[idx]
        if (prevChar.isHighSurrogate() && currChar.isLowSurrogate()) continue
        val prevScript = classifyScript(prevChar)
        val currScript = classifyScript(currChar)
        val sameContentRun =
            (prevScript == CharScript.KANJI && currScript == CharScript.KANJI) ||
                (prevScript == CharScript.KATAKANA && currScript == CharScript.KATAKANA) ||
                (prevScript == CharScript.ASCII_ALNUM && currScript == CharScript.ASCII_ALNUM) ||
                (prevScript == CharScript.DIGIT && currScript == CharScript.DIGIT)
        if (sameContentRun) continue
        if (prevChar in BOUNDARY_PARTICLES || prevScript != currScript) {
            val sub = previousContext.substring(idx)
            if (sub.length >= 2) {
                results += sub
            }
        }
    }
    return results
}

internal fun isWordLikeZeroQueryValue(value: String): Boolean {
    var index = 0
    while (index < value.length) {
        val cp = value.codePointAt(index)
        val type = Character.getType(cp)
        if (
            type == Character.UPPERCASE_LETTER.toInt() ||
            type == Character.LOWERCASE_LETTER.toInt() ||
            type == Character.TITLECASE_LETTER.toInt() ||
            type == Character.MODIFIER_LETTER.toInt() ||
            type == Character.OTHER_LETTER.toInt() ||
            type == Character.DECIMAL_DIGIT_NUMBER.toInt()
        ) {
            return true
        }
        index += Character.charCount(cp)
    }
    return false
}

internal fun normalizeNumberKeyOrNull(key: String): String? {
    if (key.isEmpty()) {
        return null
    }

    val normalized = StringBuilder()
    var index = 0
    while (index < key.length) {
        val codePoint = key.codePointAt(index)
        val digit = Character.digit(codePoint, 10)
        if (digit < 0) {
            return null
        }
        normalized.append(digit)
        index += Character.charCount(codePoint)
    }
    return normalized.toString()
}

/**
 * Extracts trailing digits from mixed strings such as `3月15` -> `("15", '月')` or `約30` -> `("30", '約')`,
 * while rejecting ASCII model/version identifiers such as `MP3`, `iPhone15`, or `v1.2`.
 */
private fun extractSafeTrailingNumberOrNull(key: String): Pair<String, Char?>? {
    if (key.length < 2) return null
    var digitStart = key.length
    while (digitStart > 0) {
        val ch = key[digitStart - 1]
        if (Character.digit(ch.code, 10) >= 0) {
            digitStart -= 1
        } else {
            break
        }
    }
    if (digitStart <= 0 || digitStart == key.length) return null

    val preceding = key[digitStart - 1]
    // Do not suggest Japanese counter suffixes after ASCII letters, decimals, hyphens, or @/#
    if (
        preceding in 'A'..'Z' ||
        preceding in 'a'..'z' ||
        preceding.code in 0xFF21..0xFF3A ||
        preceding.code in 0xFF41..0xFF5A ||
        preceding == '.' ||
        preceding == '-' ||
        preceding == '_' ||
        preceding == '/' ||
        preceding == ':'
    ) {
        return null
    }
    val normalizedDigits = normalizeNumberKeyOrNull(key.substring(digitStart)) ?: return null
    return normalizedDigits to preceding
}

fun ZeroQuerySuggestion.toCandidate(): Candidate =
    Candidate(
        string = value,
        type = ZERO_QUERY_CANDIDATE_TYPE,
        length = value.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = score,
        yomi = value,
    )

private data class DecodedZeroQueryToken(
    val keyIndex: Int,
    val valueIndex: Int,
    val type: ZeroQueryType,
)

private class ZeroQueryDict(
    tokenBytes: ByteArray,
    stringBytes: ByteArray,
) {
    private val strings: List<String> = SerializedStringArrayReader.read(stringBytes)
    private val tokens: List<DecodedZeroQueryToken> = decodeTokens(tokenBytes)

    fun lookup(key: String, includeParticlesAndPunctuation: Boolean): List<ZeroQuerySuggestion> {
        val lower = lowerBound(key)
        val upper = upperBound(key)
        if (lower == upper) {
            return emptyList()
        }
        return tokens.subList(lower, upper).mapNotNull { token ->
            val value = strings[token.valueIndex]
            if (!includeParticlesAndPunctuation && token.type.isParticleOrPunctuation(value)) {
                return@mapNotNull null
            }
            ZeroQuerySuggestion(value = value, type = token.type)
        }
    }

    private fun ZeroQueryType.isParticleOrPunctuation(value: String): Boolean = when (this) {
        ZeroQueryType.None -> isStandaloneParticleOrPunctuation(value)
        // Mozc labels both particles and counters as NumberSuffix. 「つ」 is a counter here.
        ZeroQueryType.NumberSuffix -> value != "つ" && isStandaloneParticleOrPunctuation(value)
        ZeroQueryType.Emoji, ZeroQueryType.Emoticon -> false
    }

    private fun lowerBound(key: String): Int {
        var low = 0
        var high = tokens.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (UnicodeCodePointStringComparator.compare(keyAt(mid), key) < 0) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    private fun upperBound(key: String): Int {
        var low = 0
        var high = tokens.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (UnicodeCodePointStringComparator.compare(key, keyAt(mid)) < 0) {
                high = mid
            } else {
                low = mid + 1
            }
        }
        return low
    }

    private fun keyAt(tokenIndex: Int): String = strings[tokens[tokenIndex].keyIndex]

    private fun decodeTokens(tokenBytes: ByteArray): List<DecodedZeroQueryToken> {
        if (tokenBytes.size % TOKEN_ENTRY_SIZE != 0) {
            error(
                "Invalid zero query token array: byte size=${tokenBytes.size}, " +
                    "reason=token file size is not a multiple of $TOKEN_ENTRY_SIZE"
            )
        }

        val result = ArrayList<DecodedZeroQueryToken>(tokenBytes.size / TOKEN_ENTRY_SIZE)
        var previousKey: String? = null
        for (offset in tokenBytes.indices step TOKEN_ENTRY_SIZE) {
            val tokenIndex = offset / TOKEN_ENTRY_SIZE
            val keyIndex = tokenBytes.readUInt32LE(offset).toIntInRange("key_index", tokenIndex)
            val valueIndex = tokenBytes.readUInt32LE(offset + 4).toIntInRange("value_index", tokenIndex)
            val typeCode = tokenBytes.readUInt16LE(offset + 8)
            val unused16 = tokenBytes.readUInt16LE(offset + 10)
            val unused32 = tokenBytes.readUInt32LE(offset + 12)

            if (keyIndex !in strings.indices) {
                failToken(tokenIndex, "key_index out of range: key_index=$keyIndex, string array size=${strings.size}")
            }
            if (valueIndex !in strings.indices) {
                failToken(tokenIndex, "value_index out of range: value_index=$valueIndex, string array size=${strings.size}")
            }
            if (unused16 != 0 || unused32 != 0L) {
                failToken(tokenIndex, "unused fields must be zero: unused16=$unused16, unused32=$unused32")
            }

            val key = strings[keyIndex]
            val previous = previousKey
            if (previous != null && UnicodeCodePointStringComparator.compare(previous, key) > 0) {
                failToken(tokenIndex, "token array is not sorted by key string: previous='$previous', current='$key'")
            }
            previousKey = key

            result += DecodedZeroQueryToken(
                keyIndex = keyIndex,
                valueIndex = valueIndex,
                type = ZeroQueryType.fromCode(typeCode),
            )
        }
        return result
    }

    private fun Long.toIntInRange(fieldName: String, tokenIndex: Int): Int {
        if (this > Int.MAX_VALUE) {
            failToken(tokenIndex, "$fieldName is too large: $fieldName=$this")
        }
        return toInt()
    }

    private fun failToken(tokenIndex: Int, reason: String): Nothing =
        error("Invalid zero query token array: token index=$tokenIndex, reason=$reason")
}
