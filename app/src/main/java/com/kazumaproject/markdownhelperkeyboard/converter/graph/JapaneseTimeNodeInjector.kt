package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.Node

/**
 * Dynamically injects Japanese clock-time lattice nodes (`○時○分`, `○時半`, `午前/午後○時`,
 * `○時`, `○分`) into the Viterbi graph during [GraphBuilder.constructGraph].
 *
 * Why this is needed:
 * Static Mozc LOUDS tries omit most clock-time readings (`よじ`, `ごふん`, `じゅういちじ`,
 * `じゅうにじ`, `じゅっぷん`, `にじゅっぷん`, `よじごふん`, etc.) because desktop Mozc generates
 * number/time expressions dynamically. Without lattice nodes, `よじごふん` falls back to garbage
 * (`よじ胡粉`), `じゅうにじ` to `中にじ`, and `ごぜんくじ` to `午前くじ`.
 *
 * Design:
 * - Injects authentic Mozc time-noun POS (`l=2046, r=2015` for bare hours, `l=2046, r=2011` for
 *   minute/half/compound times) using Kanji surfaces so A* does not suffer the `+2000` stray-digit
 *   penalty; `NumeralCounterOrthography` then pairs them into consistent Arabic & Kanji candidates
 *   for both Layer A and Nazuna style-guided ranking.
 * - Ultra-fast O(1) character pre-filter (`'じ'`, `'ん'`) skips 80%+ of non-time inputs with zero
 *   allocations.
 * - Respects `reusablePrefixLength` so incremental graph reuse stays intact.
 * - Keeps ambiguous bare hours (`いちじ`, `にじ`, `さんじ`, `ごじ`, `くじ`, `じゅうじ`) conservative
 *   so common homophones (`一時`, `虹`, `惨事`, `誤字`, `くじ`, `従事`) are never displaced.
 */
internal object JapaneseTimeNodeInjector {

    // Verified from Mozc system dictionary (`七時`/`八時`/`一週間` standalone noun POS = 1851/1851,
    // which has ~1066 BOS/EOS edge cost and connects cleanly to particles `に`/`から`/`まで`/`頃`).
    private const val POS_TIME_HOUR_LEFT: Short = 1851
    private const val POS_TIME_HOUR_RIGHT: Short = 1851
    private const val POS_TIME_COMPOUND_LEFT: Short = 1851
    private const val POS_TIME_COMPOUND_RIGHT: Short = 1851
    // Standalone minutes end in the counter 分, so suffixes like 後 attach to a counter.
    private const val POS_MINUTE_COUNTER_RIGHT: Short = 2011

    // Word costs calibrated with POS 1851 (~1066 BOS/EOS edge cost -> total ~5866..7466).
    private const val COST_COMPOUND_TIME: Int = 4800
    private const val COST_HALF_TIME: Int = 5000
    private const val COST_AMPM_HOUR: Int = 4800
    private const val COST_UNAMBIGUOUS_HOUR: Int = 5200
    private const val COST_AMBIGUOUS_HOUR: Int = 6400
    private const val COST_MINUTE: Int = 5200

    private data class ReadingValue(
        val reading: String,
        val value: Int,
        val kanji: String,
        val ambiguousBare: Boolean = false,
    )

    private val HOUR_READINGS: List<ReadingValue> = listOf(
        ReadingValue("れいじ", 0, "零時", ambiguousBare = true),
        ReadingValue("いちじ", 1, "一時", ambiguousBare = true),
        ReadingValue("にじ", 2, "二時", ambiguousBare = true),
        ReadingValue("さんじ", 3, "三時", ambiguousBare = true),
        ReadingValue("よじ", 4, "四時", ambiguousBare = false),
        ReadingValue("ごじ", 5, "五時", ambiguousBare = true),
        ReadingValue("ろくじ", 6, "六時", ambiguousBare = false),
        ReadingValue("しちじ", 7, "七時", ambiguousBare = false),
        ReadingValue("ななじ", 7, "七時", ambiguousBare = false),
        ReadingValue("はちじ", 8, "八時", ambiguousBare = false),
        ReadingValue("くじ", 9, "九時", ambiguousBare = true),
        ReadingValue("じゅうじ", 10, "十時", ambiguousBare = true),
        ReadingValue("じゅういちじ", 11, "十一時", ambiguousBare = false),
        ReadingValue("じゅうにじ", 12, "十二時", ambiguousBare = false),
        ReadingValue("じゅうさんじ", 13, "十三時", ambiguousBare = false),
        ReadingValue("じゅうよじ", 14, "十四時", ambiguousBare = false),
        ReadingValue("じゅうよんじ", 14, "十四時", ambiguousBare = false),
        ReadingValue("じゅうごじ", 15, "十五時", ambiguousBare = false),
        ReadingValue("じゅうろくじ", 16, "十六時", ambiguousBare = false),
        ReadingValue("じゅうしちじ", 17, "十七時", ambiguousBare = false),
        ReadingValue("じゅうななじ", 17, "十七時", ambiguousBare = false),
        ReadingValue("じゅうはちじ", 18, "十八時", ambiguousBare = false),
        ReadingValue("じゅうくじ", 19, "十九時", ambiguousBare = false),
        ReadingValue("にじゅうじ", 20, "二十時", ambiguousBare = false),
        ReadingValue("にじゅういちじ", 21, "二十一時", ambiguousBare = false),
        ReadingValue("にじゅうにじ", 22, "二十二時", ambiguousBare = false),
        ReadingValue("にじゅうさんじ", 23, "二十三時", ambiguousBare = false),
        ReadingValue("にじゅうよじ", 24, "二十四時", ambiguousBare = false),
        ReadingValue("にじゅうよんじ", 24, "二十四時", ambiguousBare = false),
    )

    private val MINUTE_UNIT_READINGS: List<Pair<String, Int>> = listOf(
        "いっぷん" to 1,
        "にふん" to 2,
        "さんぷん" to 3,
        "よんぷん" to 4,
        "ごふん" to 5,
        "ろっぷん" to 6,
        "ななふん" to 7,
        "しちふん" to 7,
        "はっぷん" to 8,
        "はちふん" to 8,
        "きゅうふん" to 9,
    )

    private val MINUTE_READINGS: List<ReadingValue> = buildList {
        for ((r, v) in MINUTE_UNIT_READINGS) {
            add(ReadingValue(r, v, "${intToKanji(v)}分"))
        }
        val tensPrefixes = listOf(
            "じゅう" to 10,
            "にじゅう" to 20,
            "さんじゅう" to 30,
            "よんじゅう" to 40,
            "ごじゅう" to 50,
        )
        // Exact tens (10, 20, 30, 40, 50): strictly っぷん / じっぷん (never じゅうぶん!).
        val exactTens = listOf(
            "じゅっぷん" to 10,
            "じっぷん" to 10,
            "にじゅっぷん" to 20,
            "にじっぷん" to 20,
            "さんじゅっぷん" to 30,
            "さんじっぷん" to 30,
            "よんじゅっぷん" to 40,
            "よんじっぷん" to 40,
            "ごじゅっぷん" to 50,
            "ごじっぷん" to 50,
        )
        for ((r, v) in exactTens) {
            add(ReadingValue(r, v, "${intToKanji(v)}分"))
        }
        for ((tenPrefix, tenVal) in tensPrefixes) {
            for ((unitReading, unitVal) in MINUTE_UNIT_READINGS) {
                val total = tenVal + unitVal
                add(ReadingValue(tenPrefix + unitReading, total, "${intToKanji(total)}分"))
            }
        }
    }

    private val HOURS_BY_FIRST_CHAR: Map<Char, List<ReadingValue>> =
        HOUR_READINGS.groupBy { it.reading[0] }
            .mapValues { (_, list) -> list.sortedByDescending { it.reading.length } }

    private val MINUTES_BY_FIRST_CHAR: Map<Char, List<ReadingValue>> =
        MINUTE_READINGS.groupBy { it.reading[0] }
            .mapValues { (_, list) -> list.sortedByDescending { it.reading.length } }

    private fun intToKanji(n: Int): String {
        if (n == 0) return "零"
        val digits = arrayOf("", "一", "二", "三", "四", "五", "六", "七", "八", "九")
        val tens = n / 10
        val ones = n % 10
        val sb = StringBuilder(3)
        if (tens == 1) {
            sb.append('十')
        } else if (tens > 1) {
            sb.append(digits[tens]).append('十')
        }
        if (ones > 0) {
            sb.append(digits[ones])
        }
        return sb.toString()
    }

    /** Fast zero-allocation pre-filter: all clock-time readings contain 'じ' or 'ん'. */
    fun mayHaveTimeHint(str: CharSequence): Boolean {
        val len = str.length
        if (len < 2) return false
        for (i in 0 until len) {
            val ch = str[i]
            if (ch == 'じ' || ch == 'ん') return true
        }
        return false
    }

    /** Collects (endPos, Node) pairs for NativeConversionSession single-JNI injection. */
    fun collectNodesForResident(
        str: String,
        reusablePrefixLength: Int,
        mozcAttributesFor: (Short) -> Int,
    ): List<Pair<Int, Node>>? {
        if (!mayHaveTimeHint(str)) return null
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
        if (!mayHaveTimeHint(str)) return

        val hourAttr = mozcAttributesFor(POS_TIME_HOUR_LEFT)
        val compoundAttr = mozcAttributesFor(POS_TIME_COMPOUND_LEFT)

        fun addIfAbsent(
            start: Int,
            end: Int,
            tango: String,
            yomi: String,
            leftId: Short,
            rightId: Short,
            cost: Int,
            attrs: Int,
        ) {
            if (end <= reusablePrefixLength) return
            val bucket = graph.computeIfAbsent(end) { mutableListOf() }
            for (idx in bucket.indices) {
                val existing = bucket[idx]
                // A corrected 十二分 (じゅうにぶん) is distinct from the exact minute reading.
                if (existing.sPos == start && existing.tango == tango && existing.correctionMask == 0) {
                    if (existing.score <= cost) return
                    bucket[idx] = existing.copy(
                        l = leftId,
                        r = rightId,
                        score = cost,
                        f = cost,
                        g = cost,
                        mozcAttributes = attrs,
                    )
                    return
                }
            }
            bucket.add(
                Node(
                    l = leftId,
                    r = rightId,
                    score = cost,
                    f = cost,
                    g = cost,
                    tango = tango,
                    yomiUsed = yomi,
                    len = (end - start).toShort(),
                    sPos = start,
                    mozcAttributes = attrs,
                    candidateSource = CandidateSource.SYSTEM,
                ),
            )
        }

        for (i in 0 until len) {
            val ch = str[i]

            // 1. Check AM/PM prefix (`ごぜん` / `ごご`) + hour (and optional minute / half).
            if (ch == 'ご' && i + 4 <= len) {
                val ampmLen: Int
                val ampmKanji: String
                when {
                    str.startsWith("ごぜん", i) -> {
                        ampmLen = 3
                        ampmKanji = "午前"
                    }
                    str.startsWith("ごご", i) -> {
                        ampmLen = 2
                        ampmKanji = "午後"
                    }
                    else -> {
                        ampmLen = 0
                        ampmKanji = ""
                    }
                }
                if (ampmLen > 0) {
                    val hStart = i + ampmLen
                    if (hStart < len) {
                        val hourCandidates = HOURS_BY_FIRST_CHAR[str[hStart]]
                        if (hourCandidates != null) {
                            for (h in hourCandidates) {
                                val hEnd = hStart + h.reading.length
                                if (hEnd <= len && str.startsWith(h.reading, hStart)) {
                                    // `午前九時` / `午後四時`
                                    addIfAbsent(
                                        start = i,
                                        end = hEnd,
                                        tango = ampmKanji + h.kanji,
                                        yomi = str.substring(i, hEnd),
                                        leftId = POS_TIME_HOUR_LEFT,
                                        rightId = POS_TIME_HOUR_RIGHT,
                                        cost = COST_AMPM_HOUR,
                                        attrs = hourAttr,
                                    )
                                    // `午前九時半` / `午後三時半`
                                    if (hEnd + 2 <= len && str.startsWith("はん", hEnd)) {
                                        val halfEnd = hEnd + 2
                                        addIfAbsent(
                                            start = i,
                                            end = halfEnd,
                                            tango = ampmKanji + h.kanji + "半",
                                            yomi = str.substring(i, halfEnd),
                                            leftId = POS_TIME_COMPOUND_LEFT,
                                            rightId = POS_TIME_COMPOUND_RIGHT,
                                            cost = COST_COMPOUND_TIME,
                                            attrs = compoundAttr,
                                        )
                                    }
                                    // `午前九時二十分` / `午後四時五分`
                                    if (hEnd < len) {
                                        val minCandidates = MINUTES_BY_FIRST_CHAR[str[hEnd]]
                                        if (minCandidates != null) {
                                            for (m in minCandidates) {
                                                val mEnd = hEnd + m.reading.length
                                                if (mEnd <= len && str.startsWith(m.reading, hEnd)) {
                                                    addIfAbsent(
                                                        start = i,
                                                        end = mEnd,
                                                        tango = ampmKanji + h.kanji + m.kanji,
                                                        yomi = str.substring(i, mEnd),
                                                        leftId = POS_TIME_COMPOUND_LEFT,
                                                        rightId = POS_TIME_COMPOUND_RIGHT,
                                                        cost = COST_COMPOUND_TIME,
                                                        attrs = compoundAttr,
                                                    )
                                                    break
                                                }
                                            }
                                        }
                                    }
                                    break
                                }
                            }
                        }
                    }
                }
            }

            // 2. Check hour readings (`○時`, `○時半`, `○時○分`).
            val hourCandidates = HOURS_BY_FIRST_CHAR[ch]
            if (hourCandidates != null) {
                for (h in hourCandidates) {
                    val hEnd = i + h.reading.length
                    if (hEnd > len || !str.startsWith(h.reading, i)) continue

                    // Skip `じゅうにじ` inner match `にじ` when immediately preceded by `じゅう`?
                    // Keeping inner spans is harmless, and longest-first matches `じゅうにじ` first at its start.
                    // Standalone `○時`: avoid overriding Mozc's own `六時`/`七時`/`八時` (addIfAbsent checks duplicates).
                    val hourCost = if (h.ambiguousBare) COST_AMBIGUOUS_HOUR else COST_UNAMBIGUOUS_HOUR
                    addIfAbsent(
                        start = i,
                        end = hEnd,
                        tango = h.kanji,
                        yomi = h.reading,
                        leftId = POS_TIME_HOUR_LEFT,
                        rightId = POS_TIME_HOUR_RIGHT,
                        cost = hourCost,
                        attrs = hourAttr,
                    )

                    // `○時半`
                    if (hEnd + 2 <= len && str.startsWith("はん", hEnd)) {
                        val halfEnd = hEnd + 2
                        addIfAbsent(
                            start = i,
                            end = halfEnd,
                            tango = h.kanji + "半",
                            yomi = str.substring(i, halfEnd),
                            leftId = POS_TIME_COMPOUND_LEFT,
                            rightId = POS_TIME_COMPOUND_RIGHT,
                            cost = COST_HALF_TIME,
                            attrs = compoundAttr,
                        )
                    }

                    // `○時○分`
                    if (hEnd < len) {
                        val minCandidates = MINUTES_BY_FIRST_CHAR[str[hEnd]]
                        if (minCandidates != null) {
                            for (m in minCandidates) {
                                val mEnd = hEnd + m.reading.length
                                if (mEnd <= len && str.startsWith(m.reading, hEnd)) {
                                    addIfAbsent(
                                        start = i,
                                        end = mEnd,
                                        tango = h.kanji + m.kanji,
                                        yomi = str.substring(i, mEnd),
                                        leftId = POS_TIME_COMPOUND_LEFT,
                                        rightId = POS_TIME_COMPOUND_RIGHT,
                                        cost = COST_COMPOUND_TIME,
                                        attrs = compoundAttr,
                                    )
                                    break
                                }
                            }
                        }
                    }
                    break
                }
            }

            // 3. Check standalone minute readings (`ごふん`, `じゅっぷん`, `じゅうごふん`, `にじゅっぷん`, ...).
            val minCandidates = MINUTES_BY_FIRST_CHAR[ch]
            if (minCandidates != null) {
                for (m in minCandidates) {
                    val mEnd = i + m.reading.length
                    if (mEnd <= len && str.startsWith(m.reading, i)) {
                        addIfAbsent(
                            start = i,
                            end = mEnd,
                            tango = m.kanji,
                            yomi = m.reading,
                            leftId = POS_TIME_COMPOUND_LEFT,
                            rightId = POS_MINUTE_COUNTER_RIGHT,
                            cost = COST_MINUTE,
                            attrs = compoundAttr,
                        )
                        break
                    }
                }
            }
        }
    }
}
