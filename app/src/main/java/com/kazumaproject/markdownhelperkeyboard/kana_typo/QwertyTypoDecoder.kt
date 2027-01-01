package com.kazumaproject.markdownhelperkeyboard.kana_typo

import kotlin.math.exp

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

/** English KTV4 decoder. The token and edit IDs match the bundled model vocabulary. */
object QwertyTypoDecoder {
    const val PAD_ID: Int = 0
    const val UNK_ID: Int = 1
    const val BOS_EN_ID: Int = 3
    const val SEP_ID: Int = 4
    const val SPACE_ID: Int = 5

    const val KEEP_TAG_ID: Int = 0
    const val DELETE_TAG_ID: Int = 1
    const val SWAP_NEXT_TAG_ID: Int = 2
    const val REPLACE_BASE_ID: Int = 3
    const val APPEND_BASE_ID: Int = 31
    const val NUM_TAGS: Int = 59

    const val DEFAULT_MAX_LEN: Int = 56
    const val MAX_EN_LEFT_CTX_CHARS: Int = 16
    const val MAX_EN_WORD_LEN: Int = 32
    const val MIN_INPUT_CHARS: Int = 3

    private val EDIT_TARGET_CHARS: CharArray = charArrayOf(
        'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i', 'j', 'k', 'l', 'm',
        'n', 'o', 'p', 'q', 'r', 's', 't', 'u', 'v', 'w', 'x', 'y', 'z',
        '\'', '-',
    )

    private val UNAMBIGUOUS_CONTRACTION_DROPS: Set<String> = hashSetOf(
        "dont", "didnt", "doesnt", "isnt", "arent", "wasnt", "werent",
        "hasnt", "havent", "hadnt", "wouldnt", "couldnt", "shouldnt",
        "youre", "theyre", "youve", "weve", "theyve", "youll", "theyll",
        "youd", "theyd", "whats", "thats", "heres", "theres", "whos",
        "im", "ive", "cant", "wont",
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

    fun safeEncodeInput(
        leftCtx: String,
        src: String,
        maxLen: Int = DEFAULT_MAX_LEN,
    ): EncodedQwertyInput {
        val lowerSrc = src.lowercase()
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
    ): Array<FloatArray> = Array(seqLen) { pos ->
        val row = editLogits[pos]
        var maxV = -1e30f
        for (t in 0 until numTags) {
            val v = row[t]
            if (v > maxV) maxV = v
        }
        val out = FloatArray(numTags)
        var sum = 0f
        for (t in 0 until numTags) {
            val v = row[t]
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
            val effTau = if (topId == DELETE_TAG_ID) delTau else tau
            val axis1 = topProb >= effTau && keepProb <= maxKeepProb
            val axis2 = keepProb <= twoAxisMaxKeep && topProb >= twoAxisMinTop1
            if (axis1 || axis2) {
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
    ): List<Pair<String, Float>> {
        val prim = decodeWithProbs(
            src, probs, numTags, tau, maxKeepProb, delTau,
            twoAxisMaxKeep, twoAxisMinTop1,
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

        val probs = computeSoftmaxProbs(editLogits, seqLen, numTags)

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
