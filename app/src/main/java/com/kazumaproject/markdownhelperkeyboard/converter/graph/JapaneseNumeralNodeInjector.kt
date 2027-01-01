package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node

/**
 * Dynamically injects Japanese compound numeral lattice nodes (`11..99`, `20..90`, `101..999`,
 * `200..900`, `1001..9999`, `2000..9000`, and `万`/`億` compounds such as `二万五千`, `三十万`,
 * `百万`, `十億`) into the Viterbi graph during [GraphBuilder.constructGraph] and
 * [com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine].
 *
 * Why this is needed:
 * Static Mozc LOUDS tries omit most multi-digit numeral readings because desktop Mozc generates
 * numeral expressions dynamically. Without compound numeral nodes, readings like
 * `さんじゅうはちど`, `ろくじゅうよんびっと`, `じゅうごにち`, `せんきゅうひゃくきゅうじゅういちねん`,
 * `にせんごねんくがつにじゅうろくにち`, and `さんびゃくてん` shatter into unrelated sub-words
 * (`3重8度`, `6重4ビット`, `中5日`, `船級百級中1年`, `2戦5年9月に十六日`, `三百店`) before
 * Layer C (Nazuna) ever sees the intended numeral.
 *
 * Design:
 * - Injects authentic Mozc Kanji-numeral POS (`l=2046, r=2046`: `名詞,数,漢数字`) with
 *   [CandidateSource.SYSTEM] so:
 *   1. `connectionId` naturally favors counter suffixes (`2046 -> 2011 = 221` vs `1851 -> 2011 = 4172`)
 *      and general nouns (`2046 -> 1851 = 1069`), while discouraging stray bare numerals
 *      (`BOS -> 2046 = 3376`, `2046 -> は/が = 3474/3624`) so ordinary homophones (`二重`, `三重`,
 *      `重視`) remain protected.
 *   2. A* search pays zero `+2000` stray-digit penalty (injected surface is Kanji);
 *      `NumeralCounterOrthography` then pairs Kanji and Arabic siblings cleanly for both Layer A
 *      and Nazuna style-guided ranking.
 *   3. `NBestCandidateFilter` never rejects injected nodes as `SRC_UNKNOWN` or `NUMBER_ARABIC`.
 * - Reuses the existing `kFlagTimeInject` native resident-session channel (zero JNI ABI change).
 */
internal object JapaneseNumeralNodeInjector {

    // Verified from app/build/intermediates/assets/.../id.def: 2046 名詞,数,漢数字,*,*,*,*
    // Connection costs (connectionId.dat): BOS->2046=3376, 2046->2011(助数詞)=221, 2046->1851=1069.
    private const val POS_NUMERAL_KANJI_LEFT: Short = 2046
    private const val POS_NUMERAL_KANJI_RIGHT: Short = 2046

    // Word costs calibrated with POS 2046:
    // - 3-4+ digit unambiguous compounds win decisively over fragmented multi-word homophones.
    // - 2-digit compounds win before counters (edge 221) while staying conservative when bare.
    // - Ambiguous 2-digit/4-digit readings with common lexical homophones receive a conservative bump.
    private const val COST_3_4DIGIT: Int = 3000
    private const val COST_2DIGIT: Int = 3600
    private const val COST_AMBIGUOUS: Int = 4200
    private const val COST_MAN_OKU_SIMPLE: Int = 3800

    private val AMBIGUOUS_READINGS: Set<String> = setOf(
        "じゅうし",
        "じゅうく",
        "じゅうに",
        "にじゅう",
        "さんじゅう",
        "しじゅう",
        "ごじゅう",
        "せんきゅう",
        "せんし",
        "せんく",
        "せんご",
        "はちまん",
    )

    private data class ReadingTerm(
        val reading: String,
        val value: Int,
        val sokuonOnly: Boolean = false,
        val yoOnly: Boolean = false,
        val blockBeforeGatsu: Boolean = false,
    )

    private val THOUSAND_TERMS: List<ReadingTerm> = listOf(
        ReadingTerm("きゅうせん", 9000),
        ReadingTerm("はっせん", 8000),
        ReadingTerm("ななせん", 7000),
        ReadingTerm("ろくせん", 6000),
        ReadingTerm("ごせん", 5000),
        ReadingTerm("よんせん", 4000),
        ReadingTerm("さんぜん", 3000),
        ReadingTerm("いっせん", 1000),
        ReadingTerm("にせん", 2000),
        ReadingTerm("せん", 1000),
    )

    private val HUNDRED_TERMS: List<ReadingTerm> = listOf(
        ReadingTerm("きゅうひゃく", 900),
        ReadingTerm("きゅうひゃっ", 900, sokuonOnly = true),
        ReadingTerm("はっぴゃく", 800),
        ReadingTerm("はっぴゃっ", 800, sokuonOnly = true),
        ReadingTerm("ななひゃく", 700),
        ReadingTerm("ななひゃっ", 700, sokuonOnly = true),
        ReadingTerm("ろっぴゃく", 600),
        ReadingTerm("ろっぴゃっ", 600, sokuonOnly = true),
        ReadingTerm("さんびゃく", 300),
        ReadingTerm("さんびゃっ", 300, sokuonOnly = true),
        ReadingTerm("よんひゃく", 400),
        ReadingTerm("よんひゃっ", 400, sokuonOnly = true),
        ReadingTerm("ごひゃく", 500),
        ReadingTerm("ごひゃっ", 500, sokuonOnly = true),
        ReadingTerm("にひゃく", 200),
        ReadingTerm("にひゃっ", 200, sokuonOnly = true),
        ReadingTerm("ひゃく", 100),
        ReadingTerm("ひゃっ", 100, sokuonOnly = true),
    )

    private val TEN_TERMS: List<ReadingTerm> = listOf(
        ReadingTerm("きゅうじゅう", 90),
        ReadingTerm("きゅうじゅっ", 90, sokuonOnly = true),
        ReadingTerm("きゅうじっ", 90, sokuonOnly = true),
        ReadingTerm("はちじゅう", 80),
        ReadingTerm("はちじゅっ", 80, sokuonOnly = true),
        ReadingTerm("はちじっ", 80, sokuonOnly = true),
        ReadingTerm("ななじゅう", 70),
        ReadingTerm("ななじゅっ", 70, sokuonOnly = true),
        ReadingTerm("ななじっ", 70, sokuonOnly = true),
        ReadingTerm("しちじゅう", 70),
        ReadingTerm("しちじゅっ", 70, sokuonOnly = true),
        ReadingTerm("しちじっ", 70, sokuonOnly = true),
        ReadingTerm("ろくじゅう", 60),
        ReadingTerm("ろくじゅっ", 60, sokuonOnly = true),
        ReadingTerm("ろくじっ", 60, sokuonOnly = true),
        ReadingTerm("さんじゅう", 30),
        ReadingTerm("さんじゅっ", 30, sokuonOnly = true),
        ReadingTerm("さんじっ", 30, sokuonOnly = true),
        ReadingTerm("よんじゅう", 40),
        ReadingTerm("よんじゅっ", 40, sokuonOnly = true),
        ReadingTerm("よんじっ", 40, sokuonOnly = true),
        ReadingTerm("ごじゅう", 50),
        ReadingTerm("ごじゅっ", 50, sokuonOnly = true),
        ReadingTerm("ごじっ", 50, sokuonOnly = true),
        ReadingTerm("にじゅう", 20),
        ReadingTerm("にじゅっ", 20, sokuonOnly = true),
        ReadingTerm("にじっ", 20, sokuonOnly = true),
        ReadingTerm("しじゅう", 40),
        ReadingTerm("しじゅっ", 40, sokuonOnly = true),
        ReadingTerm("しじっ", 40, sokuonOnly = true),
        ReadingTerm("じゅう", 10),
        ReadingTerm("じゅっ", 10, sokuonOnly = true),
        ReadingTerm("じっ", 10, sokuonOnly = true),
    )

    private val ONE_TERMS: List<ReadingTerm> = listOf(
        ReadingTerm("きゅう", 9),
        ReadingTerm("はち", 8),
        ReadingTerm("はっ", 8, sokuonOnly = true),
        ReadingTerm("なな", 7),
        ReadingTerm("しち", 7, blockBeforeGatsu = true),
        ReadingTerm("ろく", 6),
        ReadingTerm("ろっ", 6, sokuonOnly = true),
        ReadingTerm("よん", 4),
        ReadingTerm("いち", 1),
        ReadingTerm("いっ", 1, sokuonOnly = true),
        ReadingTerm("に", 2),
        ReadingTerm("さん", 3),
        ReadingTerm("ご", 5),
        ReadingTerm("し", 4, blockBeforeGatsu = true),
        ReadingTerm("く", 9, blockBeforeGatsu = true),
        ReadingTerm("よ", 4, yoOnly = true),
    )

    private val KANJI_DIGITS = arrayOf("", "一", "二", "三", "四", "五", "六", "七", "八", "九")

    private fun isStartCharPossible(ch: Char): Boolean = when (ch) {
        'い', 'に', 'さ', 'よ', 'し', 'ご', 'ろ', 'な', 'は', 'き', 'く', 'じ', 'ひ', 'せ' -> true
        else -> false
    }

    /**
     * Fast zero-allocation pre-filter: returns `true` only if [str] contains a 2-char place-value
     * trigger (`じゅ`, `じっ`, `ひゃ`, `びゃ`, `ぴゃ`, `せん`, `ぜん`, `まん`, `おく`).
     */
    fun mayHaveNumeralHint(str: CharSequence): Boolean {
        val len = str.length
        if (len < 3) return false
        var prev = str[0]
        for (i in 1 until len) {
            val ch = str[i]
            when (prev) {
                'じ' -> if (ch == 'ゅ' || ch == 'っ') return true
                'ひ', 'び', 'ぴ' -> if (ch == 'ゃ') return true
                'せ', 'ぜ' -> if (ch == 'ん') return true
                'ま' -> if (ch == 'ん') return true
                'お' -> if (ch == 'く') return true
            }
            prev = ch
        }
        return false
    }

    /**
     * Returns `true` when any emittable numeral span in [prev] or [current] ends at or beyond
     * `commonPrefixLen - 2`. This invalidates both:
     * 1. Prefix-extension collisions (e.g. `千九百九` `[0,11)` retained when extending to `千九百九十` `[0,14)`), and
     * 2. Phonetic lookahead tails (`っ` before k/s/t/p, or `よ` before `ねん`/`にん`/`えん`/`じ`).
     *
     * Once typing continues 3+ characters past the last numeral span, incremental reuse runs cleanly.
     */
    fun affectsReusablePrefix(prev: String, current: String, commonPrefixLen: Int): Boolean {
        if (commonPrefixLen <= 0) return false
        val prevHint = mayHaveNumeralHint(prev)
        val currHint = mayHaveNumeralHint(current)
        if (!prevHint && !currHint) return false
        val minAffectedEnd = commonPrefixLen - 2
        if (prevHint && hasAnyEmittableSpanEndingAtOrAfter(prev, minAffectedEnd)) return true
        if (currHint && hasAnyEmittableSpanEndingAtOrAfter(current, minAffectedEnd)) return true
        return false
    }

    private fun hasAnyEmittableSpanEndingAtOrAfter(str: String, minEnd: Int): Boolean {
        var found = false
        forEachEmittableNumeral(str) { _, end, _, _ ->
            if (end >= minEnd) found = true
        }
        return found
    }

    private fun isSokuonFollower(ch: Char): Boolean = when (ch) {
        'か', 'き', 'く', 'け', 'こ',
        'さ', 'し', 'す', 'せ', 'そ',
        'た', 'ち', 'つ', 'て', 'と',
        'ぱ', 'ぴ', 'ぷ', 'ぺ', 'ぽ' -> true
        else -> false
    }

    private fun isYoFollower(str: String, end: Int): Boolean {
        if (end >= str.length) return false
        return str[end] == 'じ' ||
            str.startsWith("ねん", end) ||
            str.startsWith("にん", end) ||
            str.startsWith("えん", end)
    }

    private fun matchTerms(
        str: String,
        pos: Int,
        len: Int,
        terms: List<ReadingTerm>,
        allowYo: Boolean,
    ): Pair<Int, Int>? {
        for (term in terms) {
            val r = term.reading
            val end = pos + r.length
            if (end > len) continue
            if (!str.startsWith(r, pos)) continue
            if (term.sokuonOnly && (end >= len || !isSokuonFollower(str[end]))) continue
            if (term.yoOnly && (!allowYo || !isYoFollower(str, end))) continue
            if (term.blockBeforeGatsu && str.startsWith("がつ", end)) continue
            return term.value to end
        }
        return null
    }

    private fun isSokuonEnding(str: String, pos: Int, end: Int): Boolean =
        end > pos && str[end - 1] == 'っ'

    /**
     * Parses a Japanese reading in `1..9999` starting at [start].
     * Returns `(value, endExclusive, hasPlaceValueOrMulti)` or `null`.
     */
    private fun parseUnder10000(
        str: String,
        start: Int,
        len: Int,
        allowBareSingleDigit: Boolean,
    ): Triple<Int, Int, Boolean>? {
        var pos = start
        var total = 0
        var chunkCount = 0
        var terminatedBySokuon = false

        matchTerms(str, pos, len, THOUSAND_TERMS, allowYo = false)?.let { (v, end) ->
            total += v
            pos = end
            chunkCount++
        }

        if (!terminatedBySokuon) {
            matchTerms(str, pos, len, HUNDRED_TERMS, allowYo = false)?.let { (v, end) ->
                total += v
                terminatedBySokuon = isSokuonEnding(str, pos, end)
                pos = end
                chunkCount++
            }
        }

        if (!terminatedBySokuon) {
            matchTerms(str, pos, len, TEN_TERMS, allowYo = false)?.let { (v, end) ->
                total += v
                terminatedBySokuon = isSokuonEnding(str, pos, end)
                pos = end
                chunkCount++
            }
        }

        if (!terminatedBySokuon && (total > 0 || allowBareSingleDigit)) {
            matchTerms(str, pos, len, ONE_TERMS, allowYo = total >= 10)?.let { (v, end) ->
                total += v
                pos = end
                chunkCount++
            }
        }

        if (total == 0 || pos == start) return null
        return Triple(total, pos, chunkCount >= 2)
    }

    private fun formatUnder10000(n: Int): String {
        val sb = StringBuilder(8)
        val th = n / 1000
        val hu = (n % 1000) / 100
        val te = (n % 100) / 10
        val on = n % 10
        if (th == 1) {
            sb.append('千')
        } else if (th > 1) {
            sb.append(KANJI_DIGITS[th]).append('千')
        }
        if (hu == 1) {
            sb.append('百')
        } else if (hu > 1) {
            sb.append(KANJI_DIGITS[hu]).append('百')
        }
        if (te == 1) {
            sb.append('十')
        } else if (te > 1) {
            sb.append(KANJI_DIGITS[te]).append('十')
        }
        if (on > 0) {
            sb.append(KANJI_DIGITS[on])
        }
        return sb.toString()
    }

    private fun isEmittableUnder10000(value: Int): Boolean {
        if (value <= 10) return false
        // Bare single-morpheme `百` (100) and `千` (1000) already exist in Mozc static dictionary.
        if (value == 100 || value == 1000) return false
        return value in 11..9999
    }

    private fun wordCostFor(value: Long, reading: String, isCompound: Boolean): Int {
        if (reading in AMBIGUOUS_READINGS) return COST_AMBIGUOUS
        return when {
            value >= 10000L -> if (isCompound) COST_3_4DIGIT else COST_MAN_OKU_SIMPLE
            value >= 100L -> COST_3_4DIGIT
            else -> COST_2DIGIT
        }
    }

    /** Collects `(endPos, Node)` pairs for NativeConversionSession single-JNI injection. */
    fun collectNodesForResident(
        str: String,
        reusablePrefixLength: Int,
        mozcAttributesFor: (Short) -> Int,
    ): List<Pair<Int, Node>>? {
        if (!mayHaveNumeralHint(str)) return null
        val tmp = LinkedHashMap<Int, MutableList<Node>>(4)
        inject(
            str = str,
            reusablePrefixLength = reusablePrefixLength,
            graph = tmp,
            mozcAttributesFor = mozcAttributesFor,
        )
        if (tmp.isEmpty()) return null
        val out = ArrayList<Pair<Int, Node>>(tmp.size * 2)
        for ((endPos, list) in tmp) {
            for (node in list) {
                out.add(endPos to node)
            }
        }
        return out
    }

    fun inject(
        str: String,
        reusablePrefixLength: Int,
        graph: MutableMap<Int, MutableList<Node>>,
        mozcAttributesFor: (Short) -> Int,
    ) {
        val len = str.length
        if (!mayHaveNumeralHint(str)) return

        val attr = mozcAttributesFor(POS_NUMERAL_KANJI_LEFT)

        fun addIfAbsent(start: Int, end: Int, tango: String, cost: Int) {
            if (end <= reusablePrefixLength) return
            val bucket = graph.computeIfAbsent(end) { mutableListOf() }
            for (idx in bucket.indices) {
                val existing = bucket[idx]
                if (existing.sPos == start && existing.tango == tango && existing.correctionMask == 0) {
                    if (existing.score <= cost) return
                    bucket[idx] = existing.copy(
                        l = POS_NUMERAL_KANJI_LEFT,
                        r = POS_NUMERAL_KANJI_RIGHT,
                        score = cost,
                        f = cost,
                        g = cost,
                        mozcAttributes = attr,
                    )
                    return
                }
            }
            bucket.add(
                Node(
                    l = POS_NUMERAL_KANJI_LEFT,
                    r = POS_NUMERAL_KANJI_RIGHT,
                    score = cost,
                    f = cost,
                    g = cost,
                    tango = tango,
                    yomiUsed = str.substring(start, end),
                    len = (end - start).toShort(),
                    sPos = start,
                    mozcAttributes = attr,
                    candidateSource = CandidateSource.SYSTEM,
                ),
            )
        }

        forEachEmittableNumeral(str) { start, end, tango, cost ->
            addIfAbsent(start = start, end = end, tango = tango, cost = cost)
        }
    }

    private inline fun forEachEmittableNumeral(
        str: String,
        onEmit: (start: Int, end: Int, tango: String, cost: Int) -> Unit,
    ) {
        val len = str.length
        for (i in 0 until len) {
            if (!isStartCharPossible(str[i])) continue

            // 1. Parse base value in `1..9999` (allowing bare 1..9 only as a multiplier for `万`/`億`).
            val first = parseUnder10000(str, i, len, allowBareSingleDigit = true) ?: continue
            val (firstVal, firstEnd, firstMulti) = first

            // Emit pure `11..9999` compound if valid and non-sokuon-trivial.
            if (isEmittableUnder10000(firstVal)) {
                val yomi = str.substring(i, firstEnd)
                val kanji = formatUnder10000(firstVal)
                val cost = wordCostFor(firstVal.toLong(), yomi, firstMulti)
                onEmit(i, firstEnd, kanji, cost)
            }

            // 2. Extend with optional `おく` (`億`) and `まん` (`万`) large-scale place values.
            var cursor = firstEnd
            var pendingVal = firstVal
            var pendingConsumed = true
            var hasLargeUnit = false
            var totalVal = 0L
            val sb = StringBuilder(16)

            if (cursor + 2 <= len && str.startsWith("おく", cursor) && pendingVal in 1..9999) {
                sb.append(formatUnder10000(pendingVal)).append('億')
                totalVal += pendingVal.toLong() * 100_000_000L
                cursor += 2
                hasLargeUnit = true
                pendingConsumed = false
                val nextChunk = parseUnder10000(str, cursor, len, allowBareSingleDigit = true)
                if (nextChunk != null) {
                    pendingVal = nextChunk.first
                    cursor = nextChunk.second
                    pendingConsumed = true
                }
            }

            if (cursor + 2 <= len && str.startsWith("まん", cursor) && pendingConsumed && pendingVal in 1..9999) {
                sb.append(formatUnder10000(pendingVal)).append('万')
                totalVal += pendingVal.toLong() * 10_000L
                cursor += 2
                hasLargeUnit = true
                pendingConsumed = false
                val tailChunk = parseUnder10000(str, cursor, len, allowBareSingleDigit = true)
                if (tailChunk != null && tailChunk.first > 0) {
                    sb.append(formatUnder10000(tailChunk.first))
                    totalVal += tailChunk.first.toLong()
                    cursor = tailChunk.second
                    pendingConsumed = true
                }
            } else if (hasLargeUnit && pendingConsumed && pendingVal > 0) {
                sb.append(formatUnder10000(pendingVal))
                totalVal += pendingVal.toLong()
            }

            if (hasLargeUnit) {
                val yomi = str.substring(i, cursor)
                val kanji = sb.toString()
                val isCompound = (totalVal % 10_000L != 0L) || firstVal >= 10
                val cost = wordCostFor(totalVal, yomi, isCompound)
                onEmit(i, cursor, kanji, cost)
            }
        }
    }
}
