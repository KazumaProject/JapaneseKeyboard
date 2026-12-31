package com.kazumaproject.markdownhelperkeyboard.kana_typo

import kotlin.math.exp

/**
 * Pure-Kotlin 1-to-1 port of Sumire's QWERTY English & Romaji production runtime decoders
 * (`qwerty_typo/runtime_decoder.py` and `cpp/qwerty_typo_decoder.cpp`).
 *
 * Uses the exact `KTV4` character vocabulary (48 tokens), tag vocabulary (59 tags),
 * 277-entry Sumire romaji table, and 2-tier production gating rules — reusing the existing
 * zero-dependency ARM NEON runtime (`libkana_typo_neon.so` / [KanaTypoNativeEngine]).
 */
enum class QwertyTypoTask(
    val taskId: String,
    val assetDir: String,
    val modelBinFilename: String,
    val bosId: Int,
    val defaultMaxLen: Int,
) {
    ENGLISH(
        taskId = "en",
        assetDir = "qwerty_typo_en_v4",
        modelBinFilename = "model_qwerty_en_v4_int8.bin",
        bosId = QwertyTypoDecoder.BOS_EN_ID,
        defaultMaxLen = 56,
    ),
    ROMAJI(
        taskId = "ro",
        assetDir = "qwerty_typo_ro_v4",
        modelBinFilename = "model_qwerty_ro_v4_int8.bin",
        bosId = QwertyTypoDecoder.BOS_RO_ID,
        defaultMaxLen = 84,
    ),
}

data class QwertyTypoDecodeParams(
    val tau: Float,
    val maxKeepProb: Float,
    val delTau: Float,
    val twoAxisMaxKeep: Float,
    val twoAxisMinTop1: Float,
) {
    companion object {
        /** Calibrated Val-only parameters from `en_v2_15m/config.json`. */
        fun enV2Default(): QwertyTypoDecodeParams = QwertyTypoDecodeParams(
            tau = 0.85f,
            maxKeepProb = 0.12f,
            delTau = 0.84f,
            twoAxisMaxKeep = 0.04f,
            twoAxisMinTop1 = 0.42f,
        )

        /** Calibrated Val-only parameters from `ro_v2_15m/config.json`. */
        fun roV2Default(): QwertyTypoDecodeParams = QwertyTypoDecodeParams(
            tau = 0.90f,
            maxKeepProb = 0.16f,
            delTau = 0.86f,
            twoAxisMaxKeep = 0.04f,
            twoAxisMinTop1 = 0.42f,
        )
    }
}

data class EncodedQwertyInput(
    val ids: IntArray,
    val editOffset: Int,
    val clippedSrc: String,
)

data class QwertyRuntimeDecodeResult(
    val autoCorrect: String,
    val candidates: List<String>,
    val changed: Boolean,
    val tier: String,
    val confidence: Float,
)

object QwertyTypoDecoder {
    const val PAD_ID: Int = 0
    const val UNK_ID: Int = 1
    const val BOS_RO_ID: Int = 2
    const val BOS_EN_ID: Int = 3
    const val SEP_ID: Int = 4
    const val SPACE_ID: Int = 5

    const val KEEP_TAG_ID: Int = 0
    const val DELETE_TAG_ID: Int = 1
    const val SWAP_NEXT_TAG_ID: Int = 2
    const val REPLACE_BASE_ID: Int = 3
    const val APPEND_BASE_ID: Int = 31
    const val RO_DISALLOWED_REPLACE_APOS_ID: Int = 29
    const val RO_DISALLOWED_APPEND_APOS_ID: Int = 57
    const val NUM_TAGS: Int = 59

    const val MAX_EN_LEFT_CTX_CHARS: Int = 16
    const val MAX_EN_WORD_LEN: Int = 32
    const val MAX_RO_INPUT_LEN: Int = 80
    const val MIN_INPUT_CHARS: Int = 3

    private val EDIT_TARGET_CHARS: CharArray = charArrayOf(
        'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i', 'j', 'k', 'l', 'm',
        'n', 'o', 'p', 'q', 'r', 's', 't', 'u', 'v', 'w', 'x', 'y', 'z',
        '\'', '-',
    )

    val UNAMBIGUOUS_CONTRACTION_DROPS: Set<String> = hashSetOf(
        "dont", "didnt", "doesnt", "isnt", "arent", "wasnt", "werent",
        "hasnt", "havent", "hadnt", "wouldnt", "couldnt", "shouldnt",
        "youre", "theyre", "youve", "weve", "theyve", "youll", "theyll",
        "youd", "theyd", "whats", "thats", "heres", "theres", "whos",
        "im", "ive", "cant", "wont",
    )

    private val VALID_PENDING_TAILS: Set<String> = hashSetOf(
        "b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "r", "s", "t", "v", "w", "x", "y", "z",
        "by", "ch", "cy", "dh", "dw", "dy", "fy", "gw", "gy", "hw", "hy", "jy", "kw", "ky", "lt", "ly", "my",
        "nn", "ny", "py", "ry", "sh", "sw", "sy", "th", "ts", "tw", "ty", "vy", "wh", "wy", "xt", "xy", "zw", "zy",
    )

    private val ROMAJI_TABLE: Map<String, String> = hashMapOf(
        "d'yu" to "でゅ",
        "hwyu" to "ふゅ",
        "ltsu" to "っ",
        "t'yu" to "てゅ",
        "xtsu" to "っ",
        "bya" to "びゃ",
        "bye" to "びぇ",
        "byi" to "びぃ",
        "byo" to "びょ",
        "byu" to "びゅ",
        "cha" to "ちゃ",
        "che" to "ちぇ",
        "chi" to "ち",
        "cho" to "ちょ",
        "chu" to "ちゅ",
        "cya" to "ちゃ",
        "cye" to "ちぇ",
        "cyi" to "ちぃ",
        "cyo" to "ちょ",
        "cyu" to "ちゅ",
        "d'i" to "でぃ",
        "d'u" to "どぅ",
        "dha" to "でゃ",
        "dhe" to "でぇ",
        "dhi" to "でぃ",
        "dho" to "でょ",
        "dhu" to "でゅ",
        "dwa" to "どぁ",
        "dwe" to "どぇ",
        "dwi" to "どぃ",
        "dwo" to "どぉ",
        "dwu" to "どぅ",
        "dya" to "ぢゃ",
        "dye" to "ぢぇ",
        "dyi" to "ぢぃ",
        "dyo" to "ぢょ",
        "dyu" to "ぢゅ",
        "fya" to "ふゃ",
        "fyo" to "ふょ",
        "fyu" to "ふゅ",
        "gwa" to "ぐぁ",
        "gwe" to "ぐぇ",
        "gwi" to "ぐぃ",
        "gwo" to "ぐぉ",
        "gwu" to "ぐぅ",
        "gya" to "ぎゃ",
        "gye" to "ぎぇ",
        "gyi" to "ぎぃ",
        "gyo" to "ぎょ",
        "gyu" to "ぎゅ",
        "hwa" to "ふぁ",
        "hwe" to "ふぇ",
        "hwi" to "ふぃ",
        "hwo" to "ふぉ",
        "hya" to "ひゃ",
        "hye" to "ひぇ",
        "hyi" to "ひぃ",
        "hyo" to "ひょ",
        "hyu" to "ひゅ",
        "jya" to "じゃ",
        "jye" to "じぇ",
        "jyi" to "じぃ",
        "jyo" to "じょ",
        "jyu" to "じゅ",
        "kwa" to "くぁ",
        "kwe" to "くぇ",
        "kwi" to "くぃ",
        "kwo" to "くぉ",
        "kwu" to "くぅ",
        "kya" to "きゃ",
        "kye" to "きぇ",
        "kyi" to "きぃ",
        "kyo" to "きょ",
        "kyu" to "きゅ",
        "ltu" to "っ",
        "lwa" to "ゎ",
        "lya" to "ゃ",
        "lye" to "ぇ",
        "lyi" to "ぃ",
        "lyo" to "ょ",
        "lyu" to "ゅ",
        "mya" to "みゃ",
        "mye" to "みぇ",
        "myi" to "みぃ",
        "myo" to "みょ",
        "myu" to "みゅ",
        "nya" to "にゃ",
        "nye" to "にぇ",
        "nyi" to "にぃ",
        "nyo" to "にょ",
        "nyu" to "にゅ",
        "pya" to "ぴゃ",
        "pye" to "ぴぇ",
        "pyi" to "ぴぃ",
        "pyo" to "ぴょ",
        "pyu" to "ぴゅ",
        "rya" to "りゃ",
        "rye" to "りぇ",
        "ryi" to "りぃ",
        "ryo" to "りょ",
        "ryu" to "りゅ",
        "sha" to "しゃ",
        "she" to "しぇ",
        "shi" to "し",
        "sho" to "しょ",
        "shu" to "しゅ",
        "swa" to "すぁ",
        "swe" to "すぇ",
        "swi" to "すぃ",
        "swo" to "すぉ",
        "swu" to "すぅ",
        "sya" to "しゃ",
        "sye" to "しぇ",
        "syi" to "しぃ",
        "syo" to "しょ",
        "syu" to "しゅ",
        "t'i" to "てぃ",
        "t'u" to "とぅ",
        "tha" to "てゃ",
        "the" to "てぇ",
        "thi" to "てぃ",
        "tho" to "てょ",
        "thu" to "てゅ",
        "tsu" to "つ",
        "twa" to "とぁ",
        "twe" to "とぇ",
        "twi" to "とぃ",
        "two" to "とぉ",
        "twu" to "とぅ",
        "tya" to "ちゃ",
        "tye" to "ちぇ",
        "tyi" to "ちぃ",
        "tyo" to "ちょ",
        "tyu" to "ちゅ",
        "vya" to "ゔゃ",
        "vye" to "ゔぇ",
        "vyi" to "ゔぃ",
        "vyo" to "ゔょ",
        "vyu" to "ゔゅ",
        "wha" to "うぁ",
        "whe" to "うぇ",
        "whi" to "うぃ",
        "who" to "うぉ",
        "whu" to "う",
        "wye" to "ゑ",
        "wyi" to "ゐ",
        "xtu" to "っ",
        "xwa" to "ゎ",
        "xya" to "ゃ",
        "xye" to "ぇ",
        "xyi" to "ぃ",
        "xyo" to "ょ",
        "xyu" to "ゅ",
        "zwa" to "ずぁ",
        "zwe" to "ずぇ",
        "zwi" to "ずぃ",
        "zwo" to "ずぉ",
        "zwu" to "ずぅ",
        "zya" to "じゃ",
        "zye" to "じぇ",
        "zyi" to "じぃ",
        "zyo" to "じょ",
        "zyu" to "じゅ",
        "ba" to "ば",
        "be" to "べ",
        "bi" to "び",
        "bo" to "ぼ",
        "bu" to "ぶ",
        "ca" to "か",
        "da" to "だ",
        "de" to "で",
        "di" to "ぢ",
        "do" to "ど",
        "du" to "づ",
        "fa" to "ふぁ",
        "fe" to "ふぇ",
        "fi" to "ふぃ",
        "fo" to "ふぉ",
        "fu" to "ふ",
        "ga" to "が",
        "ge" to "げ",
        "gi" to "ぎ",
        "go" to "ご",
        "gu" to "ぐ",
        "ha" to "は",
        "he" to "へ",
        "hi" to "ひ",
        "ho" to "ほ",
        "hu" to "ふ",
        "ja" to "じゃ",
        "je" to "じぇ",
        "ji" to "じ",
        "jo" to "じょ",
        "ju" to "じゅ",
        "ka" to "か",
        "ke" to "け",
        "ki" to "き",
        "ko" to "こ",
        "ku" to "く",
        "la" to "ぁ",
        "le" to "ぇ",
        "li" to "ぃ",
        "lo" to "ぉ",
        "lu" to "ぅ",
        "ma" to "ま",
        "me" to "め",
        "mi" to "み",
        "mo" to "も",
        "mu" to "む",
        "n'" to "ん",
        "na" to "な",
        "ne" to "ね",
        "ni" to "に",
        "nn" to "ん",
        "no" to "の",
        "nu" to "ぬ",
        "pa" to "ぱ",
        "pe" to "ぺ",
        "pi" to "ぴ",
        "po" to "ぽ",
        "pu" to "ぷ",
        "qa" to "くぁ",
        "qe" to "くぇ",
        "qi" to "くぃ",
        "qo" to "くぉ",
        "qu" to "く",
        "ra" to "ら",
        "re" to "れ",
        "ri" to "り",
        "ro" to "ろ",
        "ru" to "る",
        "sa" to "さ",
        "se" to "せ",
        "si" to "し",
        "so" to "そ",
        "su" to "す",
        "ta" to "た",
        "te" to "て",
        "ti" to "ち",
        "to" to "と",
        "tu" to "つ",
        "va" to "ゔぁ",
        "ve" to "ゔぇ",
        "vi" to "ゔぃ",
        "vo" to "ゔぉ",
        "vu" to "ゔ",
        "wa" to "わ",
        "we" to "うぇ",
        "wi" to "うぃ",
        "wo" to "を",
        "wu" to "う",
        "xa" to "ぁ",
        "xe" to "ぇ",
        "xi" to "ぃ",
        "xn" to "ん",
        "xo" to "ぉ",
        "xu" to "ぅ",
        "ya" to "や",
        "ye" to "いぇ",
        "yo" to "よ",
        "yu" to "ゆ",
        "za" to "ざ",
        "ze" to "ぜ",
        "zi" to "じ",
        "zo" to "ぞ",
        "zu" to "ず",
        "," to "、",
        "-" to "ー",
        "." to "。",
        "[" to "「",
        "]" to "」",
        "a" to "あ",
        "e" to "え",
        "i" to "い",
        "o" to "お",
        "u" to "う",
        "~" to "〜",
    )

    private val EN_WORD_SPLIT_REGEX = Regex("[A-Za-z0-9]+(?:['-][A-Za-z0-9]+)*")

    fun charToId(ch: Char): Int = when (ch) {
        '_' -> SPACE_ID
        in 'a'..'z' -> 6 + (ch - 'a')
        in '0'..'9' -> 32 + (ch - '0')
        '\'' -> 42
        '-' -> 43
        '.' -> 44
        ',' -> 45
        '?' -> 46
        '!' -> 47
        else -> UNK_ID
    }

    /**
     * Normalizes raw editor text before the active English word into the model's left-context
     * format: last up to 3 whitespace-separated tokens, lowercased, joined with `_`, clipped
     * from the right to [MAX_EN_LEFT_CTX_CHARS].
     */
    fun normalizeEnLeftContext(rawTextBeforeCursor: String): String {
        if (rawTextBeforeCursor.isBlank()) return ""
        val tokens = EN_WORD_SPLIT_REGEX.findAll(rawTextBeforeCursor.lowercase())
            .map { it.value }
            .toList()
        if (tokens.isEmpty()) return ""
        val joined = tokens.takeLast(3).joinToString("_")
        return if (joined.length > MAX_EN_LEFT_CTX_CHARS) {
            joined.substring(joined.length - MAX_EN_LEFT_CTX_CHARS)
        } else {
            joined
        }
    }

    fun isValidEnglishWordInput(word: String): Boolean {
        if (word.length !in MIN_INPUT_CHARS..MAX_EN_WORD_LEN) return false
        var hasLetter = false
        for (ch in word) {
            val low = ch.lowercaseChar()
            if (low in 'a'..'z') {
                hasLetter = true
            } else if (low != '\'' && low != '-') {
                return false
            }
        }
        return hasLetter
    }

    fun isValidRomajiInput(rawRomaji: String): Boolean {
        if (rawRomaji.length !in MIN_INPUT_CHARS..MAX_RO_INPUT_LEN) return false
        var hasLetter = false
        for (ch in rawRomaji) {
            val low = ch.lowercaseChar()
            if (low in 'a'..'z') {
                hasLetter = true
            } else if (low != '\'' && low != '-' && low != ',' && low != '.') {
                return false
            }
        }
        return hasLetter
    }

    fun safeEncodeInput(
        task: QwertyTypoTask,
        leftCtx: String,
        src: String,
        maxLen: Int = task.defaultMaxLen,
    ): EncodedQwertyInput {
        val lowerSrc = src.lowercase()
        if (task == QwertyTypoTask.ENGLISH) {
            val ctxBudget = minOf(MAX_EN_LEFT_CTX_CHARS, maxOf(0, maxLen - 3))
            val normCtx = leftCtx.lowercase()
            val clippedCtx = when {
                ctxBudget == 0 -> ""
                normCtx.length > ctxBudget -> normCtx.substring(normCtx.length - ctxBudget)
                else -> normCtx
            }
            val maxSrc = maxOf(1, maxLen - clippedCtx.length - 2)
            val clippedSrc = if (lowerSrc.length > maxSrc) lowerSrc.substring(0, maxSrc) else lowerSrc
            val ids = IntArray(clippedCtx.length + clippedSrc.length + 2)
            var p = 0
            ids[p++] = BOS_EN_ID
            for (ch in clippedCtx) ids[p++] = charToId(ch)
            val editOffset = p
            ids[p++] = SEP_ID
            for (ch in clippedSrc) ids[p++] = charToId(ch)
            return EncodedQwertyInput(ids = ids, editOffset = editOffset, clippedSrc = clippedSrc)
        }
        val maxSrc = minOf(MAX_RO_INPUT_LEN, maxOf(1, maxLen - 1))
        val clippedSrc = if (lowerSrc.length > maxSrc) lowerSrc.substring(0, maxSrc) else lowerSrc
        val ids = IntArray(clippedSrc.length + 1)
        ids[0] = BOS_RO_ID
        for (i in clippedSrc.indices) ids[i + 1] = charToId(clippedSrc[i])
        return EncodedQwertyInput(ids = ids, editOffset = 0, clippedSrc = clippedSrc)
    }

    private fun isAppendTag(tid: Int): Boolean = tid in APPEND_BASE_ID until (APPEND_BASE_ID + 28)
    private fun isReplaceTag(tid: Int): Boolean = tid in REPLACE_BASE_ID until (REPLACE_BASE_ID + 28)

    private fun isValidTagAtPos(pos: Int, tid: Int, srcLen: Int): Boolean {
        if (tid == KEEP_TAG_ID) return true
        if (pos == 0 && !isAppendTag(tid)) return false
        if (tid == SWAP_NEXT_TAG_ID && (pos == 0 || pos >= srcLen)) return false
        if ((tid == DELETE_TAG_ID || isReplaceTag(tid)) && pos == 0) return false
        return true
    }

    fun applyQwertyTags(src: String, tagIds: IntArray): String {
        if (tagIds.size != src.length + 1) return src
        val out = StringBuilder(src.length + 4)
        val bosTag = tagIds[0]
        if (isAppendTag(bosTag)) {
            out.append(EDIT_TARGET_CHARS[bosTag - APPEND_BASE_ID])
        }
        val n = src.length
        var i = 0
        while (i < n) {
            val t = tagIds[i + 1]
            if (t == SWAP_NEXT_TAG_ID && i + 1 < n) {
                out.append(src[i + 1])
                out.append(src[i])
                val nextTag = tagIds[i + 2]
                if (isAppendTag(nextTag)) {
                    out.append(EDIT_TARGET_CHARS[nextTag - APPEND_BASE_ID])
                }
                i += 2
                continue
            }
            when {
                t == KEEP_TAG_ID -> out.append(src[i])
                t == DELETE_TAG_ID -> Unit
                isReplaceTag(t) -> out.append(EDIT_TARGET_CHARS[t - REPLACE_BASE_ID])
                isAppendTag(t) -> {
                    out.append(src[i])
                    out.append(EDIT_TARGET_CHARS[t - APPEND_BASE_ID])
                }
                else -> out.append(src[i])
            }
            i++
        }
        return out.toString()
    }

    private fun isSokuonConsonant(ch: Char): Boolean = ch in 'a'..'z' &&
        ch != 'a' && ch != 'e' && ch != 'i' && ch != 'o' && ch != 'u' && ch != 'n'

    fun romajiToKana(
        text: String,
        autoSokuon: Boolean = true,
        autoN: Boolean = true,
    ): String {
        val s = text.lowercase()
        val out = StringBuilder(s.length * 2)
        val n = s.length
        var idx = 0
        while (idx < n) {
            val cur = s[idx]
            val nxt = if (idx + 1 < n) s[idx + 1] else '\u0000'
            if (autoSokuon && idx + 3 <= n && s.startsWith("tch", idx)) {
                out.append('っ')
                idx++
                continue
            }
            if (autoSokuon && isSokuonConsonant(cur) && cur == nxt) {
                if (cur == 'w' && idx + 3 <= n && s.startsWith("www", idx)) {
                    out.append("www")
                    idx += 3
                    continue
                }
                out.append('っ')
                idx++
                continue
            }
            if (autoN && cur == 'n' && nxt in 'a'..'z' &&
                nxt != 'a' && nxt != 'i' && nxt != 'u' && nxt != 'e' && nxt != 'o' && nxt != 'y' && nxt != 'n'
            ) {
                out.append('ん')
                idx++
                continue
            }
            var matched = false
            val maxL = minOf(4, n - idx)
            for (len in maxL downTo 1) {
                val kana = ROMAJI_TABLE[s.substring(idx, idx + len)]
                if (kana != null) {
                    out.append(kana)
                    idx += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                out.append(cur)
                idx++
            }
        }
        return out.toString()
    }

    private fun isHiraganaOk(ch: Char): Boolean = ch in '\u3041'..'\u3096' || ch == 'ー'

    fun countBrokenRomajiChars(s: String): Int {
        if (s.isEmpty()) return 0
        val kana = romajiToKana(s)
        var tailStart = kana.length
        while (tailStart > 0 && !isHiraganaOk(kana[tailStart - 1])) {
            tailStart--
        }
        var badBody = 0
        for (i in 0 until tailStart) {
            if (!isHiraganaOk(kana[i])) badBody++
        }
        if (tailStart == kana.length) return badBody
        val tail = kana.substring(tailStart)
        return if (tail in VALID_PENDING_TAILS) badBody else badBody + tail.length
    }

    fun hasBrokenRomajiCluster(s: String): Boolean = countBrokenRomajiChars(s) > 0

    fun isValidCompleteRomaji(s: String): Boolean {
        if (s.isEmpty()) return false
        val kana = romajiToKana(s)
        if (kana.isEmpty()) return false
        for (ch in kana) {
            if (!isHiraganaOk(ch)) return false
        }
        return true
    }

    fun isUnambiguousContractionDrop(wordLower: String): Boolean =
        wordLower in UNAMBIGUOUS_CONTRACTION_DROPS

    private fun isValidEnTarget(wordLower: String, isWordInVocab: (String) -> Boolean): Boolean {
        if (wordLower.isEmpty()) return false
        if (isWordInVocab(wordLower)) return true
        if ('\'' in wordLower) {
            val stripped = wordLower.replace("'", "")
            return stripped in UNAMBIGUOUS_CONTRACTION_DROPS
        }
        return false
    }

    private fun computeSoftmaxProbs(
        editLogits: Array<FloatArray>,
        seqLen: Int,
        numTags: Int,
        isRomaji: Boolean,
    ): Array<FloatArray> = Array(seqLen) { pos ->
        val row = editLogits[pos]
        var maxV = -1e30f
        for (t in 0 until numTags) {
            val v = if (isRomaji && (t == RO_DISALLOWED_REPLACE_APOS_ID || t == RO_DISALLOWED_APPEND_APOS_ID)) {
                -1e9f
            } else {
                row[t]
            }
            if (v > maxV) maxV = v
        }
        val out = FloatArray(numTags)
        var sum = 0f
        for (t in 0 until numTags) {
            val v = if (isRomaji && (t == RO_DISALLOWED_REPLACE_APOS_ID || t == RO_DISALLOWED_APPEND_APOS_ID)) {
                -1e9f
            } else {
                row[t]
            }
            val e = exp((v - maxV).toDouble()).toFloat()
            out[t] = e
            sum += e
        }
        if (sum > 0f) {
            val inv = 1f / sum
            for (t in 0 until numTags) out[t] *= inv
        }
        out
    }

    private class DecodeOut(
        val text: String,
        val confidence: Float,
        val tags: IntArray,
    )

    private fun decodeWithProbs(
        src: String,
        probs: Array<FloatArray>,
        numTags: Int,
        tau: Float,
        maxKeepProb: Float,
        delTau: Float,
        twoAxisMaxKeep: Float,
        twoAxisMinTop1: Float,
        bosTau: Float = -1f,
        bosMaxKeepProb: Float = -1f,
    ): DecodeOut {
        val srcLen = src.length
        val seqLen = srcLen + 1
        val tags = IntArray(seqLen)
        var minEditProb = 1f
        var anyEdit = false
        for (pos in 0 until seqLen) {
            val p = probs[pos]
            var topId = 0
            var topProb = p[0]
            for (t in 1 until numTags) {
                if (p[t] > topProb) {
                    topProb = p[t]
                    topId = t
                }
            }
            if (topId == KEEP_TAG_ID || !isValidTagAtPos(pos, topId, srcLen)) continue
            val keepProb = p[KEEP_TAG_ID]
            val ok = if (pos == 0 && bosTau >= 0f) {
                val effMkp = if (bosMaxKeepProb >= 0f) bosMaxKeepProb else maxKeepProb
                topProb >= bosTau && keepProb <= effMkp
            } else {
                val effTau = if (topId == DELETE_TAG_ID) delTau else tau
                val axis1 = topProb >= effTau && keepProb <= maxKeepProb
                val axis2 = keepProb <= twoAxisMaxKeep && topProb >= twoAxisMinTop1
                axis1 || axis2
            }
            if (ok) {
                tags[pos] = topId
                anyEdit = true
                if (topProb < minEditProb) minEditProb = topProb
            }
        }
        return DecodeOut(
            text = applyQwertyTags(src, tags),
            confidence = if (anyEdit) minEditProb else 1f,
            tags = tags,
        )
    }

    private class BranchOpt(val prob: Float, val pos: Int, val tid: Int)

    private fun generateTopKWithProbs(
        src: String,
        probs: Array<FloatArray>,
        numTags: Int,
        tau: Float,
        maxKeepProb: Float,
        delTau: Float,
        twoAxisMaxKeep: Float,
        twoAxisMinTop1: Float,
        maxK: Int,
        minBranchProb: Float,
        bosTau: Float = -1f,
        bosMaxKeepProb: Float = -1f,
    ): List<Pair<String, Float>> {
        val prim = decodeWithProbs(
            src, probs, numTags, tau, maxKeepProb, delTau,
            twoAxisMaxKeep, twoAxisMinTop1, bosTau, bosMaxKeepProb,
        )
        val ranked = ArrayList<Pair<String, Float>>(maxOf(1, maxK))
        ranked.add(prim.text to prim.confidence)
        if (maxK <= 1) return ranked

        val seen = HashSet<String>()
        seen.add(prim.text)
        val srcLen = src.length
        val seqLen = srcLen + 1
        val branchKeepCap = maxOf(0.30f, maxKeepProb + 0.10f)
        val options = ArrayList<BranchOpt>()
        for (pos in 0 until seqLen) {
            val p = probs[pos]
            if (p[KEEP_TAG_ID] > branchKeepCap) continue
            val topIndices = IntArray(numTags) { it }
                .sortedByDescending { p[it] }
                .take(minOf(4, numTags))
            for (tid in topIndices) {
                if (tid == KEEP_TAG_ID || !isValidTagAtPos(pos, tid, srcLen)) continue
                if (p[tid] >= minBranchProb) {
                    options.add(BranchOpt(p[tid], pos, tid))
                }
            }
        }
        options.sortWith(
            compareByDescending<BranchOpt> { it.prob }
                .thenBy { it.pos }
                .thenBy { it.tid }
        )
        for (opt in options) {
            if (ranked.size >= maxK) break
            if (prim.tags[opt.pos] == opt.tid) continue
            val mod = prim.tags.copyOf()
            mod[opt.pos] = opt.tid
            val cand = applyQwertyTags(src, mod)
            if (seen.add(cand)) {
                ranked.add(cand to opt.prob)
            }
        }
        return ranked
    }

    fun decodeQwertyFromLogits(
        src: String,
        editLogits: Array<FloatArray>,
        isRomaji: Boolean,
        params: QwertyTypoDecodeParams,
    ): String {
        val seqLen = src.length + 1
        if (src.isEmpty() || editLogits.size < seqLen) return src
        val numTags = editLogits[0].size
        if (numTags <= 0) return src
        val probs = computeSoftmaxProbs(editLogits, seqLen, numTags, isRomaji)
        return decodeWithProbs(
            src, probs, numTags,
            params.tau, params.maxKeepProb, params.delTau,
            params.twoAxisMaxKeep, params.twoAxisMinTop1,
        ).text
    }

    fun decodeEnProduction(
        src: String,
        editLogits: Array<FloatArray>,
        isWordInVocab: (String) -> Boolean,
        isPrefixInVocab: (String) -> Boolean,
        params: QwertyTypoDecodeParams = QwertyTypoDecodeParams.enV2Default(),
        maxK: Int = 3,
        allowOovRescue: Boolean = true,
    ): QwertyRuntimeDecodeResult {
        val lower = src.lowercase()
        val seqLen = lower.length + 1
        if (lower.isEmpty() || editLogits.size < seqLen) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }
        val numTags = editLogits[0].size
        if (numTags <= 0) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }

        val isDrop = isUnambiguousContractionDrop(lower)
        if (isWordInVocab(lower) && !isDrop) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }

        val probs = computeSoftmaxProbs(editLogits, seqLen, numTags, isRomaji = false)

        if (isPrefixInVocab(lower) && !isDrop) {
            val strict = decodeWithProbs(
                lower, probs, numTags,
                tau = maxOf(params.tau, 0.86f),
                maxKeepProb = minOf(params.maxKeepProb, 0.10f),
                delTau = maxOf(params.delTau, 0.86f),
                twoAxisMaxKeep = minOf(params.twoAxisMaxKeep, 0.02f),
                twoAxisMinTop1 = maxOf(params.twoAxisMinTop1, 0.50f),
            )
            if (strict.text != lower && !strict.text.startsWith(lower) && isValidEnTarget(strict.text, isWordInVocab)) {
                val cands = listOf(strict.text, lower).take(maxOf(1, maxK))
                return QwertyRuntimeDecodeResult(strict.text, cands, changed = true, tier = "tier1_auto", confidence = strict.confidence)
            }
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }

        val primary = decodeWithProbs(
            lower, probs, numTags,
            params.tau, params.maxKeepProb, params.delTau,
            params.twoAxisMaxKeep, params.twoAxisMinTop1,
        )
        val validCands = ArrayList<Pair<String, Float>>()
        val seen = HashSet<String>()
        if (primary.text != lower && isValidEnTarget(primary.text, isWordInVocab)) {
            seen.add(primary.text)
            validCands.add(primary.text to primary.confidence)
        }
        if (allowOovRescue) {
            val loose = generateTopKWithProbs(
                lower, probs, numTags,
                tau = minOf(params.tau, 0.48f),
                maxKeepProb = maxOf(params.maxKeepProb, 0.48f),
                delTau = minOf(params.delTau, 0.62f),
                twoAxisMaxKeep = maxOf(params.twoAxisMaxKeep, 0.08f),
                twoAxisMinTop1 = minOf(params.twoAxisMinTop1, 0.34f),
                maxK = 6,
                minBranchProb = 0.10f,
            )
            for ((cand, conf) in loose) {
                if (cand != lower && seen.add(cand) && isValidEnTarget(cand, isWordInVocab)) {
                    validCands.add(cand to conf)
                }
            }
        }
        if (validCands.isEmpty()) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }
        val best = validCands[0]
        val outCands = ArrayList<String>(maxOf(1, maxK))
        for ((cand, _) in validCands) {
            if (outCands.size >= maxK) break
            outCands.add(cand)
        }
        if (outCands.size < maxK && lower !in outCands) {
            outCands.add(lower)
        }
        val tier = if (best.first == primary.text) "tier1_auto" else "tier1_lex_oov"
        return QwertyRuntimeDecodeResult(best.first, outCands, changed = best.first != lower, tier = tier, confidence = best.second)
    }

    fun decodeRoProduction(
        src: String,
        editLogits: Array<FloatArray>,
        params: QwertyTypoDecodeParams = QwertyTypoDecodeParams.roV2Default(),
        maxK: Int = 3,
    ): QwertyRuntimeDecodeResult {
        val lower = src.lowercase()
        val seqLen = lower.length + 1
        if (lower.isEmpty() || editLogits.size < seqLen) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }
        val numTags = editLogits[0].size
        if (numTags <= 0) {
            return QwertyRuntimeDecodeResult(lower, listOf(lower), changed = false, tier = "keep", confidence = 1f)
        }

        val probs = computeSoftmaxProbs(editLogits, seqLen, numTags, isRomaji = true)
        val srcBad = countBrokenRomajiChars(lower)
        val isBroken = srcBad > 0
        val srcKana = romajiToKana(lower)

        var autoCorrect = lower
        var changed = false
        var tier = "keep"
        var conf = 1f

        if (isBroken) {
            val p1 = decodeWithProbs(
                lower, probs, numTags,
                tau = maxOf(0.68f, params.tau - 0.14f),
                maxKeepProb = minOf(0.32f, params.maxKeepProb + 0.12f),
                delTau = maxOf(0.76f, params.delTau - 0.08f),
                twoAxisMaxKeep = params.twoAxisMaxKeep,
                twoAxisMinTop1 = params.twoAxisMinTop1,
            )
            val predBad = countBrokenRomajiChars(p1.text)
            if (p1.text != lower && (predBad == 0 || predBad < srcBad)) {
                autoCorrect = p1.text
                changed = true
                tier = "tier1_broken_ro"
                conf = p1.confidence
            }
        } else {
            val p1 = decodeWithProbs(
                lower, probs, numTags,
                tau = maxOf(0.92f, params.tau + 0.04f),
                maxKeepProb = minOf(0.08f, params.maxKeepProb),
                delTau = maxOf(0.90f, params.delTau),
                twoAxisMaxKeep = minOf(0.02f, params.twoAxisMaxKeep),
                twoAxisMinTop1 = maxOf(0.45f, params.twoAxisMinTop1),
                bosTau = 0.96f,
                bosMaxKeepProb = 0.03f,
            )
            if (p1.text != lower && isValidCompleteRomaji(p1.text) && romajiToKana(p1.text) != srcKana) {
                autoCorrect = p1.text
                changed = true
                tier = "tier1_auto"
                conf = p1.confidence
            }
        }

        val outCands = ArrayList<String>(maxOf(1, maxK))
        val seenKana = HashSet<String>()
        fun addCand(cand: String) {
            if (outCands.size >= maxK) return
            val k = romajiToKana(cand)
            if (seenKana.add(k)) outCands.add(cand)
        }
        if (autoCorrect != lower) addCand(autoCorrect)
        addCand(lower)

        if (outCands.size < maxK) {
            val ranked = generateTopKWithProbs(
                lower, probs, numTags,
                tau = 0.58f,
                maxKeepProb = 0.42f,
                delTau = 0.72f,
                twoAxisMaxKeep = maxOf(0.05f, params.twoAxisMaxKeep),
                twoAxisMinTop1 = minOf(0.32f, params.twoAxisMinTop1),
                maxK = 6,
                minBranchProb = 0.12f,
                bosTau = 0.88f,
                bosMaxKeepProb = 0.10f,
            )
            for ((cand, _) in ranked) {
                if (outCands.size >= maxK) break
                if (cand == lower) continue
                val candBad = countBrokenRomajiChars(cand)
                if (candBad == 0 || (isBroken && candBad < srcBad)) {
                    addCand(cand)
                }
            }
        }

        return QwertyRuntimeDecodeResult(
            autoCorrect = autoCorrect,
            candidates = outCands,
            changed = changed,
            tier = tier,
            confidence = conf,
        )
    }

    /**
     * Preserves ALL-CAPS, Title Case, or canonical dictionary casing (e.g. `I'm`, `Monday`)
     * while returning lowercase by default for ordinary lowercase typing.
     */
    fun applyInputCasing(
        originalWord: String,
        correctedLower: String,
        canonicalMatch: String? = null,
    ): String {
        if (correctedLower.isEmpty()) return correctedLower
        val letters = originalWord.filter { it in 'A'..'Z' || it in 'a'..'z' }
        if (letters.length >= 2 && letters.all { it in 'A'..'Z' }) {
            return correctedLower.uppercase()
        }
        if (!canonicalMatch.isNullOrEmpty() && canonicalMatch.equals(correctedLower, ignoreCase = true)) {
            return if (originalWord.firstOrNull()?.isUpperCase() == true) {
                canonicalMatch.replaceFirstChar(Char::uppercaseChar)
            } else {
                canonicalMatch
            }
        }
        if (originalWord.firstOrNull()?.isUpperCase() == true) {
            return correctedLower.replaceFirstChar(Char::uppercaseChar)
        }
        return correctedLower
    }
}
