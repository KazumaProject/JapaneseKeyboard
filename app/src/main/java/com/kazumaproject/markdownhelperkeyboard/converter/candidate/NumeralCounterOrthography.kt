package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumber
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection

/**
 * Normalizes Arabic vs Kanji numeral+counter notation in Layer A candidates and identifies
 * semantically equivalent orthography pairs for Layer C (Nazuna) style-guided reranking.
 *
 * Why this is needed:
 * 1. `FindPath` adds a flat `+2000` digit penalty to keep stray digits out of non-numeric prose,
 *    while Mozc stores some compounds (`一週間`, `一年`, `一時間`, `一回`, `一個`) as single Kanji
 *    unigrams (`standaloneUnigramMatched = true`) and others (`2週間`..`5週間`, `2年`..`3年`) as
 *    2-word compositions. Without normalization, Layer A flickers unpredictably between Kanji and
 *    Arabic across numbers (`一週間 / 二週間 / 三週間 / 4週間 / 5週間`).
 * 2. Assimilated readings (`いっしゅうかん`, `いっかげつ`, `よじかん`, `いっかい`, `いっこ`,
 *    `ごしゅうかん`) often emit only one notation, starving Nazuna of the style-matched sibling.
 * 3. Aligning the counter set and idiomatic exclusions with Nazuna Tier 3 style training ensures
 *    both notations reach Layer C with equalized Viterbi costs so `[表記:標準]` / `[表記:かな]` /
 *    `[表記:硬め]` work consistently while keeping Lite Edition / Nazuna-OFF consistent too.
 */
object NumeralCounterOrthography {

    /**
     * Partial rebate against `FindPath`'s flat `+2000` digit penalty when every digit in a clean
     * candidate belongs to a matched numeral+counter span. Keeps a conservative `+800` residual
     * margin so genuine single-word homophones (`日本`, `誤解`) are never displaced while stopping
     * 2-word garbage splits (`に習慣`, `ご習慣`) from beating `2週間` / `5週間`.
     */
    internal const val DIGIT_COUNTER_REBATE: Int = 1200

    private const val MAX_PAIR_SCAN_INDEX: Int = 12
    private const val MAX_SYNTHESIZED_CANDIDATES: Int = 8

    // Longest-first counter alternation covering common Japanese ordinals (`〜目`), measurement
    // counters, technical units, and numeric units. Multi-char ordinals (`番目`, `つ目`, `日目`,
    // `人目`, `度目`, `杯目`, etc.) precede their shorter stems so e.g. `1番目`/`1度目`/`1杯目`/
    // `1日目` normalize to Arabic while idiomatic bare forms (`一番`, `一度`, `一杯`, `一日`,
    // `一人`, `二人`) stay protected via [isIdiomaticException].
    private const val COUNTER_ALTERNATION =
        "パーセント|メートル|リットル|ポイント|ピクセル|週間目|時間目|文字目|か月目|ヶ月目|カ月目|箇月目|ページ目|" +
            "ヶ月間|か月間|カ月間|ビット|バイト|センチ|グラム|ワット|ボルト|ヘルツ|番地|丁目|秒間|日間|億円|千円|ユーロ|ポンド|周年|世紀|画素|キロ|ミリ|" +
            "週間|か月|ヶ月|カ月|箇月|年間|時間|分間|万円|ページ|文字|種類|箇所|ヶ所|か所|通り|" +
            "番目|つ目|日目|人目|行目|列目|週目|年目|回目|度目|本目|枚目|冊目|個目|件目|軒目|杯目|台目|話目|章目|曲目|階目|段目|問目|着目|" +
            "Mbps|kbps|GHz|MHz|kHz|bps|Hz|GB|MB|KB|TB|km|cm|mm|kg|mg|ml|kW|℃|％|%|" +
            "m|g|t|L|W|V|A|" +
            "台|年|月|日|週|分|秒|回|個|本|枚|冊|件|社|名|円|ドル|万|億|度|階|歳|才|割|軒|匹|頭|羽|杯|袋|箱|足|着|曲|話|章|" +
            "位|号|問|組|行|列|点|番|人|つ|" +
            "基|大|戦|勝|敗|倍|世|代|期|条|項|節|編|巻|集|弾|版|型|種|品|口|票|席|室|棟|区|班|隊|艦|機|両|隻|艘|艇|門|発|丁|畳|坪|寸|尺|丈|合|束|株|粒|滴|玉|房|尾|脚|座|柱|体|面|幅|軸|通|筆|首|句|字|音|拍|系|便"

    private const val NUM_LOOKBEHIND = """(?<![0-9０-９〇一二三四五六七八九十百千万億])"""
    private const val ARABIC_NUM_1_9999_PAT = """[1-9][0-9]{0,3}"""
    private const val KANJI_THOU_PAT = """(?:[二三四五六七八九]千|千)"""
    private const val KANJI_HUND_PAT = """(?:[二三四五六七八九]百|百)"""
    private const val KANJI_TEN_PAT = """(?:[二三四五六七八九]十|十)"""
    private const val KANJI_ONE_PAT = """[一二三四五六七八九]"""
    private const val KANJI_PLACE_1_9999_PAT =
        """$KANJI_THOU_PAT$KANJI_HUND_PAT?$KANJI_TEN_PAT?$KANJI_ONE_PAT?""" +
            """|$KANJI_HUND_PAT$KANJI_TEN_PAT?$KANJI_ONE_PAT?""" +
            """|$KANJI_TEN_PAT$KANJI_ONE_PAT?""" +
            """|$KANJI_ONE_PAT"""
    private const val KANJI_POSITIONAL_2_4_PAT = """[一二三四五六七八九][〇一二三四五六七八九]{1,3}"""
    private const val KANJI_NUM_1_9999_PAT = """(?:$KANJI_PLACE_1_9999_PAT|$KANJI_POSITIONAL_2_4_PAT)"""
    private const val KANJI_COMPOUND_MULTI_PAT =
        """$KANJI_THOU_PAT$KANJI_HUND_PAT?$KANJI_TEN_PAT?$KANJI_ONE_PAT?""" +
            """|$KANJI_HUND_PAT$KANJI_TEN_PAT?$KANJI_ONE_PAT?""" +
            """|$KANJI_TEN_PAT$KANJI_ONE_PAT?"""

    private val ARABIC_COUNTER_REGEX = Regex(
        """$NUM_LOOKBEHIND($ARABIC_NUM_1_9999_PAT)($COUNTER_ALTERNATION)""",
    )
    private val KANJI_COUNTER_REGEX = Regex(
        """$NUM_LOOKBEHIND($KANJI_NUM_1_9999_PAT)($COUNTER_ALTERNATION)""",
    )
    private val KANJI_BARE_COMPOUND_REGEX = Regex(
        """$NUM_LOOKBEHIND($KANJI_COMPOUND_MULTI_PAT)""",
    )

    // Clock-time hour (`0..24` / `零..二十四`) and minute (`1..59` / `一..五十九`) patterns.
    private const val ARABIC_HOUR_PAT = """2[0-4]|1[0-9]|[0-9]"""
    private const val KANJI_HOUR_PAT = """二十[一二三四]|二十|十[一二三四五六七八九]|十|[零一二三四五六七八九]"""
    private const val ARABIC_MIN_PAT = """[1-5][0-9]|[1-9]"""
    private const val KANJI_MIN_PAT = """[二三四五]十[一二三四五六七八九]|[二三四五]十|十[一二三四五六七八九]|十|[一二三四五六七八九]"""

    // Compound dates: `1月1日` / `一月一日`, `12月25日` / `十二月二十五日`.
    private const val ARABIC_MONTH_PAT = """1[0-2]|[1-9]"""
    private const val KANJI_MONTH_PAT = """十[一二]|十|[一二三四五六七八九]"""
    private const val ARABIC_DAY_PAT = """3[01]|[12][0-9]|[1-9]"""
    private const val KANJI_DAY_PAT = """三十一|三十|二十[一二三四五六七八九]|二十|十[一二三四五六七八九]|十|[一二三四五六七八九]"""
    private val DATE_COMPOUND_REGEX = Regex(
        """$NUM_LOOKBEHIND($ARABIC_MONTH_PAT|$KANJI_MONTH_PAT)月($ARABIC_DAY_PAT|$KANJI_DAY_PAT)日""",
    )

    // Compound clock times: `4時5分` / `四時五分`, `9時20分` / `九時二十分`, `1時半` / `一時半`.
    private val TIME_COMPOUND_REGEX = Regex(
        """$NUM_LOOKBEHIND($ARABIC_HOUR_PAT|$KANJI_HOUR_PAT)時(?:($ARABIC_MIN_PAT|$KANJI_MIN_PAT)分|(半))""",
    )
    // Prefixed hours: `午前9時` / `午前九時`, `午後1時` / `午後一時`.
    private val TIME_AMPM_HOUR_REGEX = Regex(
        """(午前|午後)($ARABIC_HOUR_PAT|$KANJI_HOUR_PAT)時""",
    )
    // Standalone hours `0時` or `2..24時` (excludes bare `1時`/`一時` to protect `一時`/`一時的`/`一時期`).
    private val TIME_HOUR_REGEX = Regex(
        """$NUM_LOOKBEHIND($ARABIC_HOUR_PAT|$KANJI_HOUR_PAT)時""",
    )

    private val ALLOWED_HOUR_FOLLOWING_KANJI: Set<Char> = setOf(
        '前', '後', '頃', '過', '台', '代', '半', '分', '間',
    )

    private data class LexicalEquivRule(
        val from: String,
        val to: String,
        val noAdjacentKanji: Boolean = false,
    )

    // Safe lexical orthography pairs aligned with Nazuna `[表記:標準]` / `[表記:かな]` / `[表記:硬め]`.
    private val LEXICAL_EQUIVALENCES: Array<LexicalEquivRule> = arrayOf(
        LexicalEquivRule("分かりやすい", "わかりやすい"),
        LexicalEquivRule("分かりやすく", "わかりやすく"),
        LexicalEquivRule("分かりにくい", "わかりにくい"),
        LexicalEquivRule("折り畳んで", "折りたたんで"),
        LexicalEquivRule("折り畳む", "折りたたむ"),
        LexicalEquivRule("打ち合わせ", "打合せ"),
        LexicalEquivRule("組み合わせ", "組合せ"),
        LexicalEquivRule("問い合わせ", "問合せ"),
        LexicalEquivRule("取り扱い", "取扱"),
        LexicalEquivRule("申し込み", "申込"),
        LexicalEquivRule("取り組み", "取組"),
        LexicalEquivRule("手続き", "手続"),
        LexicalEquivRule("片付ける", "片づける"),
        LexicalEquivRule("片付け", "片づけ"),
        LexicalEquivRule("出来ません", "できません"),
        LexicalEquivRule("出来ました", "できました"),
        LexicalEquivRule("出来ます", "できます"),
        LexicalEquivRule("出来ない", "できない"),
        LexicalEquivRule("出来れば", "できれば"),
        LexicalEquivRule("出来た", "できた"),
        LexicalEquivRule("出来て", "できて"),
        LexicalEquivRule("出来る", "できる"),
        LexicalEquivRule("頂いた", "いただいた"),
        LexicalEquivRule("頂いて", "いただいて"),
        LexicalEquivRule("頂く", "いただく"),
        LexicalEquivRule("頂き", "いただき"),
        LexicalEquivRule("貰った", "もらった"),
        LexicalEquivRule("貰って", "もらって"),
        LexicalEquivRule("貰える", "もらえる"),
        LexicalEquivRule("貰う", "もらう"),
        LexicalEquivRule("下さい", "ください"),
        LexicalEquivRule("欲しい", "ほしい"),
        LexicalEquivRule("欲しく", "ほしく"),
        LexicalEquivRule("有難う", "ありがとう"),
        LexicalEquivRule("宜しく", "よろしく"),
        LexicalEquivRule("分かった", "わかった"),
        LexicalEquivRule("分かる", "わかる"),
        LexicalEquivRule("分かり", "わかり"),
        LexicalEquivRule("美味しい", "おいしい"),
        LexicalEquivRule("面白い", "おもしろい"),
        LexicalEquivRule("難しい", "むずかしい"),
        LexicalEquivRule("大丈夫", "だいじょうぶ"),
        LexicalEquivRule("可愛い", "かわいい"),
        LexicalEquivRule("嬉しい", "うれしい"),
        LexicalEquivRule("楽しい", "たのしい"),
        LexicalEquivRule("優しい", "やさしい"),
        LexicalEquivRule("お願い", "おねがい"),
        LexicalEquivRule("お勧め", "おすすめ"),
        LexicalEquivRule("綺麗", "きれい"),
        LexicalEquivRule("凄い", "すごい"),
        LexicalEquivRule("大変", "たいへん"),
        LexicalEquivRule("挨拶", "あいさつ"),
        LexicalEquivRule("全て", "すべて"),
        LexicalEquivRule("既に", "すでに"),
        LexicalEquivRule("是非", "ぜひ"),
        LexicalEquivRule("更に", "さらに"),
        LexicalEquivRule("殆ど", "ほとんど"),
        LexicalEquivRule("全く", "まったく"),
        LexicalEquivRule("多分", "たぶん"),
        LexicalEquivRule("上手く", "うまく"),
        LexicalEquivRule("及び", "および"),
        LexicalEquivRule("但し", "ただし"),
        LexicalEquivRule("漸く", "ようやく"),
        LexicalEquivRule("珈琲", "コーヒー"),
        LexicalEquivRule("煙草", "タバコ"),
        LexicalEquivRule("眼鏡", "メガネ"),
        LexicalEquivRule("駄目", "ダメ"),
        LexicalEquivRule("隙間", "すき間"),
        LexicalEquivRule("友だち", "友達"),
        LexicalEquivRule("良い", "いい"),
        LexicalEquivRule("良く", "よく"),
        LexicalEquivRule("鞄", "カバン"),
        LexicalEquivRule("髭", "ヒゲ"),
        LexicalEquivRule("嘘", "ウソ"),
        LexicalEquivRule("噂", "ウワサ"),
        LexicalEquivRule("無い", "ない", noAdjacentKanji = true),
        LexicalEquivRule("無く", "なく", noAdjacentKanji = true),
        LexicalEquivRule("無し", "なし", noAdjacentKanji = true),
        LexicalEquivRule("事", "こと", noAdjacentKanji = true),
        LexicalEquivRule("物", "もの", noAdjacentKanji = true),
        LexicalEquivRule("為", "ため", noAdjacentKanji = true),
        LexicalEquivRule("所", "ところ", noAdjacentKanji = true),
        LexicalEquivRule("訳", "わけ", noAdjacentKanji = true),
        LexicalEquivRule("程", "ほど", noAdjacentKanji = true),
    )

    private val ELIGIBLE_NORMALIZE_TYPES: Set<Byte> = setOf(
        CANDIDATE_TYPE_CONVERSION,
        CANDIDATE_TYPE_EXACT_DICTIONARY,
        CANDIDATE_TYPE_READING_CORRECTION,
    )

    internal data class NumeralSpan(
        val start: Int,
        val end: Int,
        val arabic: String,
        val kanji: String,
    )

    internal data class NumeralForms(
        val arabic: String,
        val kanji: String,
        val allDigitsInMatchedCounters: Boolean,
    )

    internal data class NumeralFormsWithSpans(
        val forms: NumeralForms,
        val spans: List<NumeralSpan>,
    )

    /**
     * Ultra-fast zero-allocation pre-filter: returns false for 95%+ of non-numeral candidates.
     */
    internal fun mayContainNumeralChar(text: String): Boolean {
        for (i in 0 until text.length) {
            when (text[i]) {
                in '0'..'9', '〇', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千' -> return true
            }
        }
        return false
    }

    private fun kanjiDigitValue(ch: Char): Int = when (ch) {
        '一' -> 1
        '二' -> 2
        '三' -> 3
        '四' -> 4
        '五' -> 5
        '六' -> 6
        '七' -> 7
        '八' -> 8
        '九' -> 9
        else -> -1
    }

    private fun parseSmallNumeral(token: String): Int? {
        if (token.isEmpty()) return null
        val first = token[0]
        if (first in '0'..'9') return token.toIntOrNull()
        if (token.length == 1) {
            return when (first) {
                '零' -> 0
                '十' -> 10
                else -> kanjiDigitValue(first).takeIf { it > 0 }
            }
        }
        var total = 0
        var idx = 0
        val tenPos = token.indexOf('十')
        if (tenPos >= 0) {
            val tensDigit = when (tenPos) {
                0 -> 1
                1 -> kanjiDigitValue(token[0]).takeIf { it > 0 } ?: return null
                else -> return null
            }
            total += tensDigit * 10
            idx = tenPos + 1
        }
        if (idx < token.length) {
            if (idx != token.length - 1) return null
            val onesDigit = kanjiDigitValue(token[idx]).takeIf { it > 0 } ?: return null
            total += onesDigit
        }
        return total
    }

    private fun parseNumeral1To9999(token: String): Int? {
        if (token.isEmpty()) return null
        val first = token[0]
        if (first in '0'..'9') return token.toIntOrNull()?.takeIf { it in 1..9999 }
        if (token.length == 1) {
            return when (first) {
                '十' -> 10
                '百' -> 100
                '千' -> 1000
                else -> kanjiDigitValue(first).takeIf { it > 0 }
            }
        }
        // Check pure positional digit sequence (`一九九一`, `二〇〇五`).
        var allPositional = true
        for (i in 0 until token.length) {
            val ch = token[i]
            if (ch != '〇' && kanjiDigitValue(ch) < 0) {
                allPositional = false
                break
            }
        }
        if (allPositional) {
            if (token.length !in 2..4) return null
            var acc = 0
            for (i in 0 until token.length) {
                val d = if (token[i] == '〇') 0 else kanjiDigitValue(token[i])
                if (i == 0 && d == 0) return null
                acc = acc * 10 + d
            }
            return acc.takeIf { it in 1..9999 }
        }
        // Place-value sequence (`千九百九十一`, `二千五`, `三百`, `四十五`).
        var total = 0
        var pending = 0
        var lastUnit = Int.MAX_VALUE
        for (i in 0 until token.length) {
            val ch = token[i]
            val d = kanjiDigitValue(ch)
            if (d > 0) {
                if (pending != 0) return null
                pending = d
            } else {
                val unit = when (ch) {
                    '千' -> 1000
                    '百' -> 100
                    '十' -> 10
                    else -> return null
                }
                if (unit >= lastUnit) return null
                val mult = if (pending == 0) 1 else pending
                if (mult == 1 && pending == 1 && unit >= 10) return null // reject `一十`/`一百`/`一千`
                total += mult * unit
                pending = 0
                lastUnit = unit
            }
        }
        total += pending
        return total.takeIf { it in 1..9999 }
    }

    private val KANJI_BY_INT: Array<String> = Array(100) { n -> buildKanjiNumeral(n) }

    private fun buildKanjiNumeral(n: Int): String {
        if (n == 0) return "零"
        val digits = arrayOf("", "一", "二", "三", "四", "五", "六", "七", "八", "九")
        val sb = StringBuilder(8)
        val thousands = n / 1000
        val hundreds = (n % 1000) / 100
        val tens = (n % 100) / 10
        val ones = n % 10
        if (thousands == 1) {
            sb.append('千')
        } else if (thousands > 1) {
            sb.append(digits[thousands]).append('千')
        }
        if (hundreds == 1) {
            sb.append('百')
        } else if (hundreds > 1) {
            sb.append(digits[hundreds]).append('百')
        }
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

    private fun intToKanji(n: Int): String =
        if (n in 0 until KANJI_BY_INT.size) KANJI_BY_INT[n] else buildKanjiNumeral(n)

    private fun isCjkIdeograph(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch == '々'

    private val ONE_AMBIGUOUS_COUNTERS: Set<String> = setOf(
        "大", "戦", "体", "面", "種", "品", "口", "席", "発", "丁",
        "通", "首", "句", "字", "音", "期", "条", "節", "巻", "世",
        "代", "機", "両", "区", "室", "棟", "門", "幅", "筆", "拍",
        "束", "粒", "滴", "玉", "尾", "座", "柱", "寸", "尺", "合",
        "系", "便",
    )

    private val IDIOMATIC_COMPOUND_WORDS: Array<String> = arrayOf(
        "万一", "十中八九", "十人十色",
        "百貨", "百科", "百聞", "百姓",
        "千鳥", "千葉", "千代", "千里", "千差万別", "千客万来",
    )

    private fun isInsideIdiomaticCompound(text: String, numStart: Int, numEnd: Int): Boolean {
        for (word in IDIOMATIC_COMPOUND_WORDS) {
            val searchFrom = (numStart - word.length + 1).coerceAtLeast(0)
            val idx = text.indexOf(word, searchFrom)
            if (idx >= 0 && idx <= numStart && idx + word.length >= numEnd) {
                return true
            }
        }
        return false
    }

    /**
     * Returns true when a matched `(numeral, counter)` span is an idiomatic non-numeric Japanese
     * compound whose Kanji notation must not be rewritten to Arabic digits.
     */
    private fun isIdiomaticException(
        text: String,
        numeralVal: Int,
        counter: String,
        numStart: Int,
        counterEnd: Int,
        reading: String,
    ): Boolean {
        val prevChar = if (numStart > 0) text[numStart - 1] else '\u0000'
        val nextChar = if (counterEnd < text.length) text[counterEnd] else '\u0000'
        if (counter.length == 1 && counter[0] in 'A'..'z' && nextChar in 'A'..'z') {
            return true
        }
        if (isInsideIdiomaticCompound(text, numStart, counterEnd)) {
            return true
        }
        if (numeralVal == 1 && counter in ONE_AMBIGUOUS_COUNTERS) {
            return true
        }
        if (counter == "大" && isCjkIdeograph(nextChar)) {
            // Protect `三大都市`? Actually `3大都市` is valid; only protect `五大湖`? Keep `2..99` allowed.
            if (numeralVal == 1) return true
        }
        when (counter) {
            "度" -> {
                if (numeralVal == 1) return true // 一度 (once)
                if (numeralVal == 2 && nextChar == 'と') return true // 二度と
            }
            "杯" -> if (numeralVal == 1) return true // 一杯 (full / a lot)
            "番" -> {
                if (numeralVal == 1) return true // 一番 (adverb: the most)
                if (numeralVal == 2 && nextChar == '煎') return true // 二番煎じ
                if (numeralVal == 18 && reading.contains("おはこ")) return true // 十八番 (おはこ)
            }
            "人" -> {
                if (numeralVal == 1 || numeralVal == 2) return true // 一人 / 二人 / 一人前 / 一人称
                if (nextChar == '称') return true // 三人称
                if (numeralVal == 10 && text.startsWith("十色", counterEnd)) return true // 十人十色
            }
            "月" -> {
                if (numeralVal !in 1..12) return true
                // Protect 一月(ひとつき) / 二月(ふたつき) / 三月(みつき) / いっげつ; require がつ when reading is known.
                if (reading.isNotEmpty() && !reading.contains("がつ")) return true
            }
            "日" -> {
                if (numeralVal !in 1..31) return true
                if (numeralVal == 1) return true // 一日 (いちにち / ついたち)
                if (numeralVal == 20 && reading.contains("はつか")) return true // 二十日 (はつか)
                if (isCjkIdeograph(nextChar)) return true // 三日月 / 十五夜 / 百日紅
                if (numeralVal in 2..10 && reading.isNotEmpty() && !reading.contains("にち")) return true
                if (reading.isNotEmpty() && !reading.contains("にち") && !reading.contains("か")) return true
            }
            "字" -> {
                if (isCjkIdeograph(nextChar)) return true // 十字路 / 四字熟語 / 二字熟語 / 十字軍
                if (text[numStart] == '十' && numeralVal == 10 && isCjkIdeograph(prevChar)) return true // 赤十字
            }
            "面" -> if (isCjkIdeograph(nextChar)) return true // 四面楚歌 / 三面鏡
            "合" -> if (text[numStart] == '百' && numeralVal == 100 && !reading.contains("ひゃくごう")) {
                return true // 百合 (ゆり)
            }
            "つ" -> {
                if (numeralVal !in 1..9) return true
                // Protect compounds like 三つ編み / 三つ子 / 四つ葉 / 四つん這い / 二つ返事 / 八つ当たり.
                if (isCjkIdeograph(nextChar) || nextChar == 'ん') return true
            }
            "つ目" -> {
                if (numeralVal !in 1..9) return true
                if (numeralVal == 1 && nextChar == '小') return true // 一つ目小僧
            }
            "位" -> {
                if (numeralVal == 3 && text.startsWith("一体", counterEnd)) return true // 三位一体
                if (numeralVal == 1 && (prevChar == '正' || prevChar == '従')) return true // 正一位 / 従一位
            }
            "行" -> {
                // Protect 一行(いっこう = party/group); require ぎょう when reading is known.
                if (reading.contains("いっこう") || (reading.isNotEmpty() && !reading.contains("ぎょう"))) {
                    return true
                }
            }
            "文字" -> {
                if (numeralVal == 1 && (reading.contains("いちもんじ") || prevChar == '真')) {
                    return true // 一文字(いちもんじ) / 真一文字
                }
            }
            "通り" -> {
                if (numeralVal == 1 && (reading.isEmpty() || reading.contains("ひととおり"))) {
                    return true // 一通り
                }
            }
            "問" -> {
                if (numeralVal == 1 && text.startsWith("一答", counterEnd)) return true // 一問一答
            }
            "点" -> {
                if (numeralVal == 1 && (
                        nextChar == '張' || nextChar == '突' || nextChar == '集' || nextChar == '物' ||
                            text.startsWith("の曇", counterEnd)
                        )
                ) {
                    return true // 一点張り / 一点突破 / 一点集中 / 一点物 / 一点の曇り
                }
            }
            "歳", "才" -> {
                if (numeralVal == 20 && reading.contains("はたち")) return true // 二十歳(はたち)
                if (numeralVal == 1000 && !reading.contains("せんさい")) return true // 千歳(ちとせ)
                if (numeralVal == 100 && reading.contains("ももとせ")) return true // 百歳(ももとせ)
            }
            "分" -> {
                if (text[numStart] == '十' && numeralVal == 12 && !reading.contains("じゅうにふん")) {
                    return true // 十二分 (じゅうにぶん = more than enough)
                }
                if (numeralVal == 10 &&
                    (reading.isEmpty() || (!reading.contains("ぷん") && !reading.contains("ふん")))
                ) {
                    return true // 十分 (じゅうぶん = enough)
                }
                if (numeralVal == 1 && reading.contains("いちぶ")) return true
                if (numeralVal == 5 &&
                    (reading.contains("ごぶ") || text.startsWith("五分", counterEnd) || text.startsWith("5分", counterEnd))
                ) {
                    return true // 五分五分
                }
                // Protect fractions (二分の一 / 三分の一 / 四分の一).
                if ((reading.contains("ぶん") && !reading.contains("ふん") && !reading.contains("ぷん")) ||
                    text.startsWith("の一", counterEnd) ||
                    text.startsWith("の二", counterEnd) ||
                    text.startsWith("の三", counterEnd)
                ) {
                    return true
                }
            }
            "万" -> {
                if (numeralVal == 10 && nextChar == '億') return true // 十万億土
            }
            "軒" -> if (numeralVal == 1 && nextChar == '家') return true // 一軒家
            "件" -> if (numeralVal == 1 && nextChar == '落') return true // 一件落着
            "足" -> if (numeralVal == 1 && nextChar == '先') return true // 一足先
            "本" -> {
                if (numeralVal == 1 &&
                    (nextChar == '道' || nextChar == '化' || nextChar == '気' || nextChar == '調' || nextChar == '締')
                ) {
                    return true // 一本道 / 一本化 / 一本気 / 一本調子 / 一本締め
                }
            }
        }
        return false
    }

    /**
     * Extracts canonical `(arabic, kanji)` forms for [text] if it contains at least one
     * non-idiomatic numeral+counter/ordinal/time/date span (`1..99` / `一..九十九`).
     * Returns `null` otherwise.
     */
    internal fun extractNumeralForms(text: String, reading: String = ""): NumeralForms? =
        extractNumeralFormsWithSpans(text, reading)?.forms

    /** Only the first kana may differ. Require a whole counter, never a prefix of a phrase. */
    internal fun matchesKanaCounterSplit(split: String, numeral: String, reading: String): Boolean {
        if (split.length < 2 || split.length != numeral.length || split[0] != reading.firstOrNull() ||
            !split.regionMatches(1, numeral, 1, split.length - 1)
        ) return false
        val arabic = extractNumeralForms(numeral, reading)?.arabic ?: return false
        val digit = split.take(1).toNumber()?.second ?: return false
        return arabic == digit + split.substring(1) && ARABIC_COUNTER_REGEX.matches(arabic)
    }

    internal fun extractNumeralFormsWithSpans(text: String, reading: String = ""): NumeralFormsWithSpans? {
        if (text.length < 2) return null
        var hasAsciiDigit = false
        var hasKanjiNumeral = false
        var hasPlaceValueKanji = false
        var hasJi = false
        var hasGetsu = false
        var hasNichi = false
        for (i in 0 until text.length) {
            when (val ch = text[i]) {
                in '0'..'9' -> hasAsciiDigit = true
                '〇', '零', '一', '二', '三', '四', '五', '六', '七', '八', '九' -> hasKanjiNumeral = true
                '十', '百', '千' -> {
                    hasKanjiNumeral = true
                    hasPlaceValueKanji = true
                }
                '時' -> hasJi = true
                '月' -> hasGetsu = true
                '日' -> hasNichi = true
            }
        }
        if (!hasAsciiDigit && !hasKanjiNumeral) return null

        var spans: ArrayList<NumeralSpan>? = null
        var covered: BooleanArray? = null

        fun tryAddSpan(start: Int, end: Int, arabic: String, kanji: String) {
            if (start < 0 || end > text.length || start >= end) return
            val cov = covered ?: BooleanArray(text.length).also { covered = it }
            for (k in start until end) {
                if (cov[k]) return
            }
            for (k in start until end) {
                cov[k] = true
            }
            val sp = spans ?: ArrayList<NumeralSpan>(4).also { spans = it }
            sp.add(NumeralSpan(start, end, arabic, kanji))
        }

        // 1. Compound clock times (`4時5分`/`四時五分`, `9時20分`/`九時二十分`, `1時半`/`一時半`).
        if (hasJi) {
            for (m in TIME_COMPOUND_REGEX.findAll(text)) {
                val hourGroup = m.groups[1] ?: continue
                val hourVal = parseSmallNumeral(hourGroup.value) ?: continue
                if (hourVal !in 0..24) continue
                tryAddSpan(hourGroup.range.first, hourGroup.range.last + 1, hourVal.toString(), intToKanji(hourVal))
                val minGroup = m.groups[2]
                if (minGroup != null) {
                    val minVal = parseSmallNumeral(minGroup.value)
                    if (minVal != null && minVal in 1..59) {
                        tryAddSpan(minGroup.range.first, minGroup.range.last + 1, minVal.toString(), intToKanji(minVal))
                    }
                }
            }
            // 2. Prefixed hours (`午前9時`/`午前九時`, `午後1時`/`午後一時`).
            for (m in TIME_AMPM_HOUR_REGEX.findAll(text)) {
                val hourGroup = m.groups[2] ?: continue
                val hourVal = parseSmallNumeral(hourGroup.value) ?: continue
                if (hourVal !in 0..24) continue
                tryAddSpan(hourGroup.range.first, hourGroup.range.last + 1, hourVal.toString(), intToKanji(hourVal))
            }
        }

        // 3. Compound dates (`1月1日`/`一月一日`, `12月25日`/`十二月二十五日`).
        if (hasGetsu && hasNichi) {
            for (m in DATE_COMPOUND_REGEX.findAll(text)) {
                val monthGroup = m.groups[1] ?: continue
                val dayGroup = m.groups[2] ?: continue
                val monthVal = parseSmallNumeral(monthGroup.value) ?: continue
                val dayVal = parseSmallNumeral(dayGroup.value) ?: continue
                if (monthVal !in 1..12 || dayVal !in 1..31) continue
                tryAddSpan(monthGroup.range.first, monthGroup.range.last + 1, monthVal.toString(), intToKanji(monthVal))
                tryAddSpan(dayGroup.range.first, dayGroup.range.last + 1, dayVal.toString(), intToKanji(dayVal))
            }
        }

        // 4. Ordinals & measurement counters (`1..9999` / `一..九千九百九十九` + `番目`, `週間`, `年`, `ビット`, `基`, ...).
        if (hasAsciiDigit && hasStandalone1To4DigitRun(text)) {
            for (m in ARABIC_COUNTER_REGEX.findAll(text)) {
                val numGroup = m.groups[1] ?: continue
                val numVal = numGroup.value.toIntOrNull() ?: continue
                if (numVal !in 1..9999) continue
                val counter = m.groupValues[2]
                if (isIdiomaticException(text, numVal, counter, numGroup.range.first, m.range.last + 1, reading)) continue
                tryAddSpan(numGroup.range.first, numGroup.range.last + 1, numGroup.value, intToKanji(numVal))
            }
        }
        if (hasKanjiNumeral) {
            for (m in KANJI_COUNTER_REGEX.findAll(text)) {
                val numGroup = m.groups[1] ?: continue
                val numVal = parseNumeral1To9999(numGroup.value) ?: continue
                if (numVal !in 1..9999) continue
                val counter = m.groupValues[2]
                if (isIdiomaticException(text, numVal, counter, numGroup.range.first, m.range.last + 1, reading)) continue
                tryAddSpan(numGroup.range.first, numGroup.range.last + 1, numVal.toString(), numGroup.value)
            }
            // 4b. Compound multi-digit bare Kanji numerals (`>= 11`, containing `十`/`百`/`千`)
            // NOT followed by a CJK ideograph (e.g. `三百メガヘルツ`, `千九百九十一から`, `四十五`).
            if (hasPlaceValueKanji) {
                for (m in KANJI_BARE_COMPOUND_REGEX.findAll(text)) {
                    val numGroup = m.groups[1] ?: continue
                    val start = numGroup.range.first
                    val end = numGroup.range.last + 1
                    if (numGroup.value.length < 2) continue
                    val nextChar = if (end < text.length) text[end] else '\u0000'
                    if (isCjkIdeograph(nextChar)) continue
                    val numVal = parseNumeral1To9999(numGroup.value) ?: continue
                    if (numVal !in 11..9999) continue
                    if (isInsideIdiomaticCompound(text, start, end)) continue
                    tryAddSpan(start, end, numVal.toString(), numGroup.value)
                }
            }
        }

        // 5. Standalone hours (`0時`, `2..24時`; skips bare `1時`/`一時` and non-time compounds like `二時限`).
        if (hasJi) {
            for (m in TIME_HOUR_REGEX.findAll(text)) {
                val hourGroup = m.groups[1] ?: continue
                val hourVal = parseSmallNumeral(hourGroup.value) ?: continue
                if (hourVal !in 0..24 || hourVal == 1) continue
                val afterJi = m.range.last + 1
                if (afterJi < text.length) {
                    val nextChar = text[afterJi]
                    if (isCjkIdeograph(nextChar) && nextChar !in ALLOWED_HOUR_FOLLOWING_KANJI) {
                        continue
                    }
                }
                tryAddSpan(hourGroup.range.first, hourGroup.range.last + 1, hourVal.toString(), intToKanji(hourVal))
            }
        }

        val finalSpans = spans ?: return null
        if (finalSpans.isEmpty()) return null
        if (finalSpans.size > 1) finalSpans.sortBy { it.start }

        val arabicSb = StringBuilder(text.length + 2)
        val kanjiSb = StringBuilder(text.length + 2)
        var cursor = 0
        var matchedDigitCount = 0
        for (span in finalSpans) {
            if (span.start < cursor) continue
            arabicSb.append(text, cursor, span.start).append(span.arabic)
            kanjiSb.append(text, cursor, span.start).append(span.kanji)
            for (i in span.start until span.end) {
                if (text[i].isDigit()) matchedDigitCount++
            }
            cursor = span.end
        }
        arabicSb.append(text, cursor, text.length)
        kanjiSb.append(text, cursor, text.length)

        val arabic = arabicSb.toString()
        val kanji = kanjiSb.toString()
        if (arabic == kanji) return null

        var totalDigits = 0
        for (i in 0 until text.length) {
            if (text[i].isDigit()) totalDigits++
        }
        val forms = NumeralForms(
            arabic = arabic,
            kanji = kanji,
            allDigitsInMatchedCounters = totalDigits > 0 && totalDigits == matchedDigitCount,
        )
        return NumeralFormsWithSpans(forms = forms, spans = finalSpans)
    }

    private fun isLookbehindNumeralChar(ch: Char): Boolean = when (ch) {
        in '0'..'9', in '０'..'９',
        '〇', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千', '万', '億' -> true
        else -> false
    }

    private fun hasStandalone1To4DigitRun(text: String): Boolean {
        val len = text.length
        var i = 0
        while (i < len) {
            val ch = text[i]
            if (ch in '0'..'9') {
                val start = i
                while (i < len && text[i] in '0'..'9') i++
                val runLen = i - start
                if (runLen in 1..4 && text[start] != '0' && i < len &&
                    (start == 0 || !isLookbehindNumeralChar(text[start - 1]))
                ) {
                    return true
                }
            } else {
                i++
            }
        }
        return false
    }

    /**
     * Projects [siblingSegments] (whose concatenated outputs equal [siblingSurface]) onto a
     * synthesized Arabic/Kanji sibling [targetSurface], rewriting only the numeral spans inside
     * their owning segments (merging adjacent segments only when a single numeral span straddles
     * a segment boundary, e.g. `二` + `十` + `三` -> `23`). Preserves all reading boundaries
     * outside numeral spans so bunsetsu segmentation keeps the user's chosen numeral orthography.
     */
    internal fun projectSegmentsToSurface(
        siblingSurface: String,
        siblingSegments: List<CandidateConversionSegment>,
        targetSurface: String,
        reading: String = "",
    ): List<CandidateConversionSegment>? {
        if (siblingSegments.isEmpty() || siblingSurface == targetSurface) return null
        if (siblingSegments.joinToString("") { it.output } != siblingSurface) return null
        val extracted = extractNumeralFormsWithSpans(siblingSurface, reading) ?: return null
        val useArabic = when (targetSurface) {
            extracted.forms.arabic -> true
            extracted.forms.kanji -> false
            else -> return null
        }
        val spans = extracted.spans
        if (spans.isEmpty()) return null

        val segCount = siblingSegments.size
        val segCharStarts = IntArray(segCount)
        val segCharEnds = IntArray(segCount)
        var offset = 0
        for (i in 0 until segCount) {
            segCharStarts[i] = offset
            offset += siblingSegments[i].output.length
            segCharEnds[i] = offset
        }

        val projected = ArrayList<CandidateConversionSegment>(segCount)
        var segIdx = 0
        var spanIdx = 0
        while (segIdx < segCount) {
            while (spanIdx < spans.size && spans[spanIdx].end <= segCharStarts[segIdx]) {
                spanIdx++
            }
            if (spanIdx >= spans.size || spans[spanIdx].start >= segCharEnds[segIdx]) {
                projected.add(siblingSegments[segIdx])
                segIdx++
                continue
            }
            var groupEndSeg = segIdx
            var groupEndSpan = spanIdx
            while (true) {
                var expanded = false
                while (groupEndSpan < spans.size && spans[groupEndSpan].start < segCharEnds[groupEndSeg]) {
                    while (groupEndSeg + 1 < segCount && spans[groupEndSpan].end > segCharEnds[groupEndSeg]) {
                        groupEndSeg++
                        expanded = true
                    }
                    groupEndSpan++
                }
                if (!expanded) break
            }
            val groupCharStart = segCharStarts[segIdx]
            val groupCharEnd = segCharEnds[groupEndSeg]
            val sb = StringBuilder(groupCharEnd - groupCharStart + 2)
            var cursor = groupCharStart
            for (k in spanIdx until groupEndSpan) {
                val sp = spans[k]
                if (sp.start < cursor) continue
                sb.append(siblingSurface, cursor, sp.start)
                sb.append(if (useArabic) sp.arabic else sp.kanji)
                cursor = sp.end
            }
            sb.append(siblingSurface, cursor, groupCharEnd)
            projected.add(
                CandidateConversionSegment(
                    inputStart = siblingSegments[segIdx].inputStart,
                    inputEnd = siblingSegments[groupEndSeg].inputEnd,
                    output = sb.toString(),
                )
            )
            segIdx = groupEndSeg + 1
            spanIdx = groupEndSpan
        }

        if (projected.isEmpty() ||
            projected.first().inputStart != siblingSegments.first().inputStart ||
            projected.last().inputEnd != siblingSegments.last().inputEnd ||
            projected.joinToString("") { it.output } != targetSurface
        ) {
            return null
        }
        return projected
    }

    /**
     * Normalizes Layer A N-best candidates:
     * - Equalizes scores & `standaloneUnigramMatched` between Arabic and Kanji numeral+counter pairs.
     * - Applies a conservative digit-penalty rebate (`DIGIT_COUNTER_REBATE`) to clean Arabic
     *   numeral+counter candidates that paid `FindPath`'s flat `+2000` digit penalty.
     * - Synthesizes the missing Arabic or Kanji sibling for top numeral+counter candidates so both
     *   forms consistently appear and reach Nazuna (Layer C) for style-guided ranking.
     * - Never alters or displaces user/learned/template/macro exact candidates.
     */
    fun normalize(
        input: String,
        candidates: List<Candidate>,
        preferKanji: Boolean = false,
        maxSynthesized: Int = MAX_SYNTHESIZED_CANDIDATES,
    ): List<Candidate> {
        if (candidates.isEmpty() || input.isEmpty()) return candidates
        // Skip pure-digit/ASCII inputs (handled by dedicated numeric/English generators).
        var hasKana = false
        for (i in 0 until input.length) {
            val ch = input[i]
            if (ch in '\u3041'..'\u3096' || ch in '\u30A1'..'\u30F6') {
                hasKana = true
                break
            }
        }
        if (!hasKana) return candidates

        var anyNumeral = false
        for (c in candidates) {
            if (mayContainNumeralChar(c.string)) {
                anyNumeral = true
                break
            }
        }
        if (!anyNumeral) return candidates

        var indexBySurface: HashMap<String, Int>? = null
        var updated: MutableList<Candidate>? = null
        var additions: ArrayList<Candidate>? = null
        var processedPairs: HashSet<String>? = null
        var changed = false

        val scanLimit = minOf(candidates.size, MAX_PAIR_SCAN_INDEX)
        for (i in 0 until scanLimit) {
            val cand = candidates[i]
            if ((cand.correctionMask and ConversionCorrection.TAIL_PREDICTION) != 0) continue
            val isProtected = KanaTypoUserProtection.isProtectedCandidate(cand)
            if (!isProtected && cand.type !in ELIGIBLE_NORMALIZE_TYPES) continue

            val reading = cand.yomi?.takeIf { it.isNotEmpty() } ?: input
            val forms = extractNumeralForms(cand.string, reading) ?: continue
            val seenPairs = processedPairs ?: HashSet<String>(8).also { processedPairs = it }
            if (!seenPairs.add(forms.arabic)) continue

            val idxMap = indexBySurface ?: HashMap<String, Int>(candidates.size * 2).also { map ->
                for (ci in candidates.indices) {
                    map.putIfAbsent(candidates[ci].string, ci)
                }
                indexBySurface = map
            }
            val upd = updated ?: candidates.toMutableList().also { updated = it }
            val adds = additions ?: ArrayList<Candidate>(maxSynthesized).also { additions = it }

            val arabicIdx = idxMap[forms.arabic]
            val kanjiIdx = idxMap[forms.kanji]
            val arabicCand = arabicIdx?.let { upd[it] }
            val kanjiCand = kanjiIdx?.let { upd[it] }

            val arabicProtected = arabicCand != null && KanaTypoUserProtection.isProtectedCandidate(arabicCand)
            val kanjiProtected = kanjiCand != null && KanaTypoUserProtection.isProtectedCandidate(kanjiCand)

            // If either member is user/learned protected, keep the protected candidate untouched
            // and only synthesize its missing sibling below it so the user's learned choice stays #1.
            if (arabicProtected || kanjiProtected) {
                if (adds.size < maxSynthesized) {
                    if (arabicCand == null && kanjiCand != null) {
                        val projectedSegments = if (kanjiCand.conversionSegments.isNotEmpty()) {
                            projectSegmentsToSurface(
                                siblingSurface = kanjiCand.string,
                                siblingSegments = kanjiCand.conversionSegments,
                                targetSurface = forms.arabic,
                                reading = reading,
                            ).orEmpty()
                        } else {
                            emptyList()
                        }
                        adds.add(
                            kanjiCand.copy(
                                string = forms.arabic,
                                commitText = forms.arabic,
                                type = CANDIDATE_TYPE_CONVERSION,
                                score = kanjiCand.score + 1,
                                standaloneUnigramMatched = false,
                                conversionSegments = projectedSegments,
                            ),
                        )
                        changed = true
                    } else if (kanjiCand == null && arabicCand != null) {
                        val projectedSegments = if (arabicCand.conversionSegments.isNotEmpty()) {
                            projectSegmentsToSurface(
                                siblingSurface = arabicCand.string,
                                siblingSegments = arabicCand.conversionSegments,
                                targetSurface = forms.kanji,
                                reading = reading,
                            ).orEmpty()
                        } else {
                            emptyList()
                        }
                        adds.add(
                            arabicCand.copy(
                                string = forms.kanji,
                                commitText = forms.kanji,
                                type = CANDIDATE_TYPE_CONVERSION,
                                score = arabicCand.score + 1,
                                standaloneUnigramMatched = false,
                                conversionSegments = projectedSegments,
                            ),
                        )
                        changed = true
                    }
                }
                continue
            }

            // Compute canonical pair score, refunding part of FindPath's +2000 digit penalty on clean Arabic counters.
            val arabicAdjustedScore = arabicCand?.let { ac ->
                val acForms = extractNumeralForms(ac.string, ac.yomi?.takeIf { it.isNotEmpty() } ?: input)
                if (acForms?.allDigitsInMatchedCounters == true && ac.correctionMask == 0) {
                    (ac.score - DIGIT_COUNTER_REBATE).coerceAtLeast(0)
                } else {
                    ac.score
                }
            }
            val kanjiScore = kanjiCand?.score
            val baseScore = when {
                arabicAdjustedScore != null && kanjiScore != null -> minOf(arabicAdjustedScore, kanjiScore)
                arabicAdjustedScore != null -> arabicAdjustedScore
                kanjiScore != null -> kanjiScore
                else -> continue
            }
            val sharedStandalone =
                (arabicCand?.standaloneUnigramMatched == true) ||
                    (kanjiCand?.standaloneUnigramMatched == true)

            val arabicFinalScore = if (preferKanji) baseScore + 1 else baseScore
            val kanjiFinalScore = if (preferKanji) baseScore else baseScore + 1

            if (arabicIdx != null && arabicCand != null) {
                if (arabicCand.score != arabicFinalScore || arabicCand.standaloneUnigramMatched != sharedStandalone) {
                    upd[arabicIdx] = arabicCand.copy(
                        score = arabicFinalScore,
                        standaloneUnigramMatched = sharedStandalone,
                    )
                    changed = true
                }
            } else if (kanjiCand != null && adds.size < maxSynthesized) {
                val projectedSegments = if (kanjiCand.conversionSegments.isNotEmpty()) {
                    projectSegmentsToSurface(
                        siblingSurface = kanjiCand.string,
                        siblingSegments = kanjiCand.conversionSegments,
                        targetSurface = forms.arabic,
                        reading = reading,
                    ).orEmpty()
                } else {
                    emptyList()
                }
                adds.add(
                    kanjiCand.copy(
                        string = forms.arabic,
                        commitText = forms.arabic,
                        type = CANDIDATE_TYPE_CONVERSION,
                        score = arabicFinalScore,
                        standaloneUnigramMatched = sharedStandalone,
                        conversionSegments = projectedSegments,
                    ),
                )
                changed = true
            }

            if (kanjiIdx != null && kanjiCand != null) {
                if (kanjiCand.score != kanjiFinalScore || kanjiCand.standaloneUnigramMatched != sharedStandalone) {
                    upd[kanjiIdx] = kanjiCand.copy(
                        score = kanjiFinalScore,
                        standaloneUnigramMatched = sharedStandalone,
                    )
                    changed = true
                }
            } else if (arabicCand != null && adds.size < maxSynthesized) {
                val projectedSegments = if (arabicCand.conversionSegments.isNotEmpty()) {
                    projectSegmentsToSurface(
                        siblingSurface = arabicCand.string,
                        siblingSegments = arabicCand.conversionSegments,
                        targetSurface = forms.kanji,
                        reading = reading,
                    ).orEmpty()
                } else {
                    emptyList()
                }
                adds.add(
                    arabicCand.copy(
                        string = forms.kanji,
                        commitText = forms.kanji,
                        type = CANDIDATE_TYPE_CONVERSION,
                        score = kanjiFinalScore,
                        standaloneUnigramMatched = sharedStandalone,
                        conversionSegments = projectedSegments,
                    ),
                )
                changed = true
            }
        }

        if (!changed) return candidates

        val finalUpdated = updated ?: return candidates
        if (!additions.isNullOrEmpty()) {
            finalUpdated.addAll(additions!!)
        }
        // Stable sort preserving protected Rank #1 precedence and standalone unigram priority.
        return finalUpdated.sortedWith(
            compareByDescending<Candidate> { KanaTypoUserProtection.isProtectedCandidate(it) }
                .thenByDescending { it.standaloneUnigramMatched }
                .thenBy { it.score },
        )
    }

    /**
     * Canonicalizes [text] across numeral+counter forms and safe lexical orthography rules so
     * semantically identical style variants (`3週間`/`三週間`, `ください`/`下さい`, `良い`/`いい`)
     * map to the exact same key.
     */
    internal fun canonicalOrthographyKey(text: String, reading: String = ""): String {
        if (text.isEmpty()) return text
        var norm = extractNumeralForms(text, reading)?.arabic ?: text
        for (rule in LEXICAL_EQUIVALENCES) {
            if (!norm.contains(rule.from)) continue
            if (!rule.noAdjacentKanji) {
                norm = norm.replace(rule.from, rule.to)
            } else {
                norm = replaceNoAdjacentKanji(norm, rule.from, rule.to)
            }
        }
        return norm
    }

    private fun replaceNoAdjacentKanji(text: String, from: String, to: String): String {
        var idx = text.indexOf(from)
        if (idx < 0) return text
        val sb = StringBuilder(text.length + 4)
        var cursor = 0
        while (idx >= 0) {
            val end = idx + from.length
            val prevKanji = idx > 0 && isCjkIdeograph(text[idx - 1])
            val nextKanji = end < text.length && isCjkIdeograph(text[end])
            if (!prevKanji && !nextKanji) {
                sb.append(text, cursor, idx).append(to)
                cursor = end
            }
            idx = text.indexOf(from, end)
        }
        if (cursor == 0) return text
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    /**
     * Returns `true` when [surfaceA] and [surfaceB] are distinct spellings of the exact same
     * meaning differing only in numeral+counter notation (`3週間` vs `三週間`, `1週間前` vs
     * `一週間前`) or safe orthography style (`ください` vs `下さい`, `良い` vs `いい`).
     *
     * Excludes ambiguous surface `十分` vs `10分` because a surface-only PROSE LM cannot
     * distinguish `十分` (`じゅうぶん` = enough) from `十分` (`じゅっぷん` = 10 minutes).
     */
    fun isNumeralOrthographyPair(surfaceA: String, surfaceB: String, reading: String = ""): Boolean {
        if (surfaceA == surfaceB || surfaceA.isEmpty() || surfaceB.isEmpty()) return false
        val hasTimeTenMin = surfaceA.contains("時十分") || surfaceB.contains("時十分")
        if (!hasTimeTenMin &&
            ((surfaceA.contains("十分") && surfaceB.contains("10分")) ||
                (surfaceA.contains("10分") && surfaceB.contains("十分")))
        ) {
            return false
        }
        val numA = extractNumeralForms(surfaceA, reading)
        val numB = extractNumeralForms(surfaceB, reading)
        return numA != null && numB != null && numA.arabic == numB.arabic
    }

    fun isOrthographyEquivalentPair(surfaceA: String, surfaceB: String, reading: String = ""): Boolean {
        if (surfaceA == surfaceB || surfaceA.isEmpty() || surfaceB.isEmpty()) return false
        val hasTimeTenMin = surfaceA.contains("時十分") || surfaceB.contains("時十分")
        if (!hasTimeTenMin &&
            ((surfaceA.contains("十分") && surfaceB.contains("10分")) ||
                (surfaceA.contains("10分") && surfaceB.contains("十分")))
        ) {
            return false
        }
        if (isNumeralOrthographyPair(surfaceA, surfaceB, reading)) return true
        return canonicalOrthographyKey(surfaceA, reading) == canonicalOrthographyKey(surfaceB, reading)
    }

    /**
     * Reorders non-protected numeral+counter/time pairs in a post-rerank candidate list so the
     * user's explicit [preferKanji] preference (`numeral_notation_preference`) always governs
     * Arabic vs Kanji numeral ordering without disturbing Nazuna's semantic ranking, lexical
     * orthography style (`ください`/`下さい`, `良い`/`いい`), or protected user/learned entries.
     */
    fun applyPreferenceOrder(
        candidates: List<Candidate>,
        reading: String,
        preferKanji: Boolean,
    ): List<Candidate> {
        if (candidates.size < 2) return candidates
        var anyNumeral = false
        for (c in candidates) {
            if (mayContainNumeralChar(c.string)) {
                anyNumeral = true
                break
            }
        }
        if (!anyNumeral) return candidates

        val indexBySurface = HashMap<String, Int>(candidates.size * 2)
        for (i in candidates.indices) {
            indexBySurface.putIfAbsent(candidates[i].string, i)
        }

        var result: MutableList<Candidate>? = null
        val visited = HashSet<String>(8)
        for (i in candidates.indices) {
            val cand = (result ?: candidates)[i]
            if (KanaTypoUserProtection.isProtectedCandidate(cand)) continue
            val effReading = cand.yomi?.takeIf { it.isNotEmpty() } ?: reading
            val forms = extractNumeralForms(cand.string, effReading) ?: continue
            if (!visited.add(forms.arabic)) continue

            val preferredSurface = if (preferKanji) forms.kanji else forms.arabic
            val alternateSurface = if (preferKanji) forms.arabic else forms.kanji
            val prefIdx = indexBySurface[preferredSurface] ?: continue
            val altIdx = indexBySurface[alternateSurface] ?: continue
            if (prefIdx <= altIdx) continue

            val current = result ?: candidates.toMutableList().also { result = it }
            if (KanaTypoUserProtection.isProtectedCandidate(current[altIdx])) continue
            val prefCand = current[prefIdx]
            val altCand = current[altIdx]
            current[altIdx] = prefCand
            current[prefIdx] = altCand
            indexBySurface[preferredSurface] = altIdx
            indexBySurface[alternateSurface] = prefIdx
        }
        return result ?: candidates
    }

    /**
     * Returns `true` when the top candidate in [candidates] has an orthography-equivalent sibling
     * within the first [limit] candidates (used to avoid bypassing Nazuna on short 2–3 char
     * style-sensitive words like `にねん`, `いっこ`, `いい`, `こと`).
     */
    fun hasTopCandidateOrthographyPair(candidates: List<Candidate>, limit: Int = 5, reading: String = ""): Boolean {
        if (candidates.size < 2) return false
        val top = candidates[0].string
        val end = minOf(candidates.size, limit)
        for (i in 1 until end) {
            if (isOrthographyEquivalentPair(top, candidates[i].string, reading)) {
                return true
            }
        }
        return false
    }
}
