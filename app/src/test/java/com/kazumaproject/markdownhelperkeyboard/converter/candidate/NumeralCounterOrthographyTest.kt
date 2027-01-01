package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidateFusion
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NumeralCounterOrthographyTest {

    private fun cand(
        surface: String,
        score: Int,
        yomi: String? = null,
        length: Int = 6,
        type: Byte = CANDIDATE_TYPE_CONVERSION,
        mask: Int = 0,
        standalone: Boolean = false,
    ) = Candidate(
        string = surface,
        type = type,
        length = length.toUByte(),
        score = score,
        yomi = yomi,
        correctionMask = mask,
        standaloneUnigramMatched = standalone,
    )

    @Test
    fun synthesizesMissingArabicSiblingAndEqualizesStandalone() {
        val raw = listOf(
            cand("一週間", score = 6000, yomi = "いっしゅうかん", standalone = true),
            cand("一週館", score = 9500, yomi = "いっしゅうかん"),
        )
        val out = NumeralCounterOrthography.normalize("いっしゅうかん", raw)
        assertEquals("1週間", out[0].string)
        assertEquals("一週間", out[1].string)
        assertTrue(out[0].standaloneUnigramMatched)
        assertTrue(out[1].standaloneUnigramMatched)
        assertEquals(6000, out[0].score)
        assertEquals(6001, out[1].score)
    }

    @Test
    fun synthesizesMissingKanjiSiblingForFiveWeeks() {
        val raw = listOf(
            cand("ご習慣", score = 8411, yomi = "ごしゅうかん"),
            cand("5週間", score = 8586, yomi = "ごしゅうかん"),
        )
        val out = NumeralCounterOrthography.normalize("ごしゅうかん", raw)
        assertEquals("5週間", out[0].string)
        assertEquals("五週間", out[1].string)
        assertEquals("ご習慣", out[2].string)
        assertEquals(8586 - NumeralCounterOrthography.DIGIT_COUNTER_REBATE, out[0].score)
        assertEquals(out[0].score + 1, out[1].score)
    }

    @Test
    fun equalizesExistingPairAndAppliesPartialDigitRebate() {
        val raw = listOf(
            cand("に習慣", score = 7112, yomi = "にしゅうかん"),
            cand("二週間", score = 7393, yomi = "にしゅうかん"),
            cand("に週刊", score = 7987, yomi = "にしゅうかん"),
            cand("2週間", score = 8157, yomi = "にしゅうかん"),
        )
        val out = NumeralCounterOrthography.normalize("にしゅうかん", raw)
        assertEquals("2週間", out[0].string)
        assertEquals("二週間", out[1].string)
        assertEquals("に習慣", out[2].string)
        assertEquals(8157 - NumeralCounterOrthography.DIGIT_COUNTER_REBATE, out[0].score)
        assertEquals(out[0].score + 1, out[1].score)
    }

    @Test
    fun distinguishesCounterReadingsFromWordsWhenSynthesizingCommitText() {
        fun commits(surface: String, reading: String) = NumeralCounterOrthography.normalize(
            reading,
            listOf(cand(surface, score = 5000, yomi = reading, length = reading.length)),
        ).map { it.commitText }

        assertEquals(listOf("百合"), commits("百合", "ゆり"))
        assertEquals(listOf("100合", "百合"), commits("百合", "ひゃくごう"))
        assertEquals(listOf("赤十字"), commits("赤十字", "せきじゅうじ"))
        assertEquals(listOf("10字", "十字"), commits("十字", "じゅうじ"))
        assertEquals(listOf("四面楚歌"), commits("四面楚歌", "しめんそか"))
        assertEquals(listOf("4面", "四面"), commits("四面", "よんめん"))
        assertEquals(listOf("十二分"), commits("十二分", "じゅうにぶん"))
        assertEquals(listOf("12分", "十二分"), commits("十二分", "じゅうにふん"))
        assertEquals(listOf("12分後", "十二分後"), commits("十二分後", "じゅうにふんご"))
    }

    @Test
    fun protectsIdiomaticKanjiCompoundsAndNonNumericWords() {
        assertNull(NumeralCounterOrthography.extractNumeralForms("一人", "ひとり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二人", "ふたり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一日", "いちにち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一度", "いちど"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二度と", "にどと"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一杯", "いっぱい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十分", "じゅうぶん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十分です", "じゅうぶんです"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一軒家", "いっけんや"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一本道", "いっぽんみち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一本化", "いっぽんか"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一件落着", "いっけんらくちゃく"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一足先に", "ひとあしさきに"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("五分五分", "ごぶごぶ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("日本", "にほん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一番", "いちばん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一番いい", "いちばんいい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二番煎じ", "にばんせんじ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十八番", "おはこ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("三人称", "さんにんしょう"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十人十色", "じゅうにんといろ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("三位一体", "さんみいったい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("正一位", "しょういちい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一行", "いっこう"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一文字", "いちもんじ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("真一文字", "まいちもんじ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一通り", "ひととおり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一問一答", "いちもんいっとう"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一点張り", "いってんばり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一点突破", "いってんとっぱ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二十歳", "はたち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("千歳発羽田行き", "ちとせはつはねだいき"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("千歳空港", "ちとせくうこう"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("百歳", "ももとせ"))
        val thousandYearsOld = NumeralCounterOrthography.extractNumeralForms("千歳", "せんさい")
        assertEquals("1000歳", thousandYearsOld?.arabic)
        assertEquals("千歳", thousandYearsOld?.kanji)
        assertNull(NumeralCounterOrthography.extractNumeralForms("三分の一", "さんぶんのいち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二分の一", "にぶんのいち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("三つ編み", "みつあみ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("四つ葉", "よつば"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("四つん這い", "よつんばい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二つ返事", "ふたつへんじ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("八つ当たり", "やつあたり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一つ目小僧", "ひとつめこぞう"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一月", "ひとつき"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("万一", "まんいち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十二分", "じゅうにぶん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十中八九", "じっちゅうはっく"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("百科事典", "ひゃっかじてん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("千葉", "ちば"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("千里", "せんり"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一体", "いったい"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一面", "いちめん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一種", "いっしゅ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一口", "ひとくち"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("一発", "いっぱつ"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二重の", "にじゅうの"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("100main", "ひゃくめいん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("四字熟語", "よじじゅくご"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十字路を", "じゅうじろを"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二十日", "はつか"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("十五夜", "じゅうごや"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("三日", "みっか"))
        val day15 = NumeralCounterOrthography.extractNumeralForms("十五日", "じゅうごにち")
        assertEquals("15日", day15?.arabic)
        assertEquals("十五日", day15?.kanji)

        // 3-4 digit numerals (100..9999) and technical/general counters ARE normalized.
        val hundredWeeks = NumeralCounterOrthography.extractNumeralForms("100週間", "ひゃくしゅうかん")
        assertEquals("100週間", hundredWeeks?.arabic)
        assertEquals("百週間", hundredWeeks?.kanji)
        val year2026 = NumeralCounterOrthography.extractNumeralForms("2026年", "にせんにじゅうろくねん")
        assertEquals("2026年", year2026?.arabic)
        assertEquals("二千二十六年", year2026?.kanji)
        val year1991Kanji = NumeralCounterOrthography.extractNumeralForms("千九百九十一年", "せんきゅうひゃくきゅうじゅういちねん")
        assertEquals("1991年", year1991Kanji?.arabic)
        assertEquals("千九百九十一年", year1991Kanji?.kanji)
        val year1991Positional = NumeralCounterOrthography.extractNumeralForms("一九九一年", "せんきゅうひゃくきゅうじゅういちねん")
        assertEquals("1991年", year1991Positional?.arabic)
        assertEquals("一九九一年", year1991Positional?.kanji)
        val hundredTwentyYears = NumeralCounterOrthography.extractNumeralForms("百二十年", "ひゃくにじゅうねん")
        assertEquals("120年", hundredTwentyYears?.arabic)
        assertEquals("百二十年", hundredTwentyYears?.kanji)
        val bit64 = NumeralCounterOrthography.extractNumeralForms("六十四ビット", "ろくじゅうよんびっと")
        assertEquals("64ビット", bit64?.arabic)
        assertEquals("六十四ビット", bit64?.kanji)
        val twoUnits = NumeralCounterOrthography.extractNumeralForms("二基", "にき")
        assertEquals("2基", twoUnits?.arabic)
        assertEquals("二基", twoUnits?.kanji)
        val pct = NumeralCounterOrthography.extractNumeralForms("三十五％", "さんじゅうごぱーせんと")
        assertEquals("35％", pct?.arabic)
        assertEquals("三十五％", pct?.kanji)
        val temp = NumeralCounterOrthography.extractNumeralForms("38℃", "さんじゅうはちど")
        assertEquals("38℃", temp?.arabic)
        assertEquals("三十八℃", temp?.kanji)
        val dist = NumeralCounterOrthography.extractNumeralForms("四十五km", "よんじゅうごきろ")
        assertEquals("45km", dist?.arabic)
        assertEquals("四十五km", dist?.kanji)
        val num18 = NumeralCounterOrthography.extractNumeralForms("十八番", "じゅうはちばん")
        assertEquals("18番", num18?.arabic)
        assertEquals("十八番", num18?.kanji)
        val bare300 = NumeralCounterOrthography.extractNumeralForms("三百メガヘルツ", "さんびゃくめがへるつ")
        assertEquals("300メガヘルツ", bare300?.arabic)
        assertEquals("三百メガヘルツ", bare300?.kanji)
        val compoundDate2005 = NumeralCounterOrthography.extractNumeralForms("二千五年九月二十六日", "にせんごねんくがつにじゅうろくにち")
        assertEquals("2005年9月26日", compoundDate2005?.arabic)
        assertEquals("二千五年九月二十六日", compoundDate2005?.kanji)

        // Multi-digit (11..99) counters and ordinals ARE normalized.
        val twelveWeeks = NumeralCounterOrthography.extractNumeralForms("12週間", "じゅうにしゅうかん")
        assertEquals("12週間", twelveWeeks?.arabic)
        assertEquals("十二週間", twelveWeeks?.kanji)
        val twentyOneWeeks = NumeralCounterOrthography.extractNumeralForms("二十一週間", "にじゅういっしゅうかん")
        assertEquals("21週間", twentyOneWeeks?.arabic)
        assertEquals("二十一週間", twentyOneWeeks?.kanji)
        val firstOrdinal = NumeralCounterOrthography.extractNumeralForms("一番目", "いちばんめ")
        assertEquals("1番目", firstOrdinal?.arabic)
        assertEquals("一番目", firstOrdinal?.kanji)
        val eleventhOrdinal = NumeralCounterOrthography.extractNumeralForms("十一番目", "じゅういちばんめ")
        assertEquals("11番目", eleventhOrdinal?.arabic)
        assertEquals("十一番目", eleventhOrdinal?.kanji)
        val firstTimeOrdinal = NumeralCounterOrthography.extractNumeralForms("一度目", "いちどめ")
        assertEquals("1度目", firstTimeOrdinal?.arabic)
        assertEquals("一度目", firstTimeOrdinal?.kanji)
        val firstCupOrdinal = NumeralCounterOrthography.extractNumeralForms("一杯目", "いっぱいめ")
        assertEquals("1杯目", firstCupOrdinal?.arabic)
        assertEquals("一杯目", firstCupOrdinal?.kanji)
        val compoundDate = NumeralCounterOrthography.extractNumeralForms("一月一日", "いちがつついたち")
        assertEquals("1月1日", compoundDate?.arabic)
        assertEquals("一月一日", compoundDate?.kanji)
        val christmasDate = NumeralCounterOrthography.extractNumeralForms("十二月二十五日", "じゅうにがつにじゅうごにち")
        assertEquals("12月25日", christmasDate?.arabic)
        assertEquals("十二月二十五日", christmasDate?.kanji)
        val twentyYearsOld = NumeralCounterOrthography.extractNumeralForms("二十歳", "にじゅっさい")
        assertEquals("20歳", twentyYearsOld?.arabic)
        assertEquals("二十歳", twentyYearsOld?.kanji)
        val oneLine = NumeralCounterOrthography.extractNumeralForms("一行", "いちぎょう")
        assertEquals("1行", oneLine?.arabic)
        assertEquals("一行", oneLine?.kanji)
        val oneChar = NumeralCounterOrthography.extractNumeralForms("一文字", "いちもじ")
        assertEquals("1文字", oneChar?.arabic)
        assertEquals("一文字", oneChar?.kanji)
        val threePeople = NumeralCounterOrthography.extractNumeralForms("三人", "さんにん")
        assertEquals("3人", threePeople?.arabic)
        assertEquals("三人", threePeople?.kanji)
        val secondPlace = NumeralCounterOrthography.extractNumeralForms("二番", "にばん")
        assertEquals("2番", secondPlace?.arabic)
        assertEquals("二番", secondPlace?.kanji)

        // True numeric ten minutes (`じゅっぷん`) IS normalized, while surface-ambiguous
        // `十分` vs `10分` is excluded from PROSE orthography-pair gate relaxation.
        val tenMin = NumeralCounterOrthography.extractNumeralForms("十分", "じゅっぷん")
        assertEquals("10分", tenMin?.arabic)
        assertEquals("十分", tenMin?.kanji)
        assertFalse(NumeralCounterOrthography.isOrthographyEquivalentPair("十分", "10分", "じゅっぷん"))
    }

    @Test
    fun respectsLearnedDictionaryProtectionAtRank1() {
        val raw = listOf(
            cand("一週間", score = 3000, yomi = "いっしゅうかん", type = CANDIDATE_TYPE_LEARNED_DICTIONARY),
        )
        val out = NumeralCounterOrthography.normalize("いっしゅうかん", raw)
        assertEquals("一週間", out[0].string)
        assertEquals(CANDIDATE_TYPE_LEARNED_DICTIONARY, out[0].type)
        assertEquals("1週間", out[1].string)
        assertEquals(CANDIDATE_TYPE_CONVERSION, out[1].type)
    }

    @Test
    fun fusionAllowsStyleGuidedOrthographySwapWhileKeepingProperNounGuard() {
        // Case 1: Zero-context numeral orthography pair under [表記:標準] (+1.40 nats < 1.80 proper-noun floor).
        val weekPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "さんしゅうかん",
            layerACandidates = listOf(
                cand("三週間", score = 8190, yomi = "さんしゅうかん", length = 7),
                cand("3週間", score = 8190, yomi = "さんしゅうかん", length = 7),
            ),
        )
        val stdFused = JointCandidateFusion.fuseAndRank(
            candidates = weekPool,
            lmScores = floatArrayOf(-13.99f, -12.59f), // Nazuna [表記:標準] real scores (+1.40 nats)
            hasExternalContext = false,
            rawInputLength = 7,
        )!!
        assertEquals("3週間", stdFused[0].input.surface)

        // Case 2: Zero-context numeral orthography pair under [表記:硬め] (1週間 incumbent -> 一週間 wins).
        val formalPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "いっしゅうかん",
            layerACandidates = listOf(
                cand("1週間", score = 6000, yomi = "いっしゅうかん", length = 7, standalone = true),
                cand("一週間", score = 6001, yomi = "いっしゅうかん", length = 7, standalone = true),
            ),
        )
        val formalFused = JointCandidateFusion.fuseAndRank(
            candidates = formalPool,
            lmScores = floatArrayOf(-14.47f, -10.64f), // Nazuna [表記:硬め] real scores (+3.83 nats)
            hasExternalContext = false,
            rawInputLength = 7,
        )!!
        assertEquals("一週間", formalFused[0].input.surface)

        // Case 3: Proper noun zero-context guard (`中野です` vs `仲のです` +1.56 nats) MUST remain protected!
        val properNounPool = JointCandidatePoolBuilder.buildPool(
            rawInput = "わたしのなまえはなかのです",
            layerACandidates = listOf(
                cand("私の名前は中野です", score = 15000, yomi = "わたしのなまえはなかのです", length = 13),
                cand("私の名前は仲のです", score = 15200, yomi = "わたしのなまえはなかのです", length = 13),
            ),
        )
        val guardedFused = JointCandidateFusion.fuseAndRank(
            candidates = properNounPool,
            lmScores = floatArrayOf(-20.00f, -18.44f), // +1.56 nats < 1.80 floor
            hasExternalContext = false,
            rawInputLength = 13,
        )!!
        assertEquals("私の名前は中野です", guardedFused[0].input.surface)
        assertFalse(
            NumeralCounterOrthography.isOrthographyEquivalentPair("私の名前は中野です", "私の名前は仲のです"),
        )
    }

    @Test
    fun kanaStyleCanRecoverAnIsolatedCounterFromAParticleSplit() {
        // Bundled model scores for the two competing parses at the start of a line.
        val reading = "にじかん"
        val split = cand("に時間", 5410, reading, reading.length)
        val counter = cand("2時間", 7687, reading, reading.length)
        fun winner(
            first: Candidate = split,
            second: Candidate = counter,
            lm: Float = -13.445f,
        ): String {
            val pool = JointCandidatePoolBuilder.buildPool(reading, listOf(first, second))
            return JointCandidateFusion.fuseAndRank(
                candidates = pool,
                lmScores = floatArrayOf(-15.576f, lm),
                style = "kana",
            )!!.first().input.surface
        }

        assertEquals("2時間", winner())
        assertEquals("二時間", winner(second = cand("二時間", 7688, reading, reading.length)))
        assertEquals("に時間", winner(first = split.copy(standaloneUnigramMatched = true)))
        assertEquals("に時間", winner(first = split.copy(type = CANDIDATE_TYPE_LEARNED_DICTIONARY)))
        assertEquals("に次官", winner(first = cand("に次官", 5410, reading, reading.length)))
        // Even a positive fused lead cannot bypass the raw LM floor or the minimum margin.
        assertEquals("に時間", winner(second = counter.copy(score = 6600), lm = -14.0f))
        assertEquals("に時間", winner(second = counter.copy(score = 8000)))
    }

    @Test
    fun applyPreferenceOrderUnifiesArabicAcrossAllStylesWhileProtectingLearnedDict() {
        val nazunaFormalWeek = listOf(
            cand("一週間", score = 6000, yomi = "いっしゅうかん"),
            cand("1週間", score = 6001, yomi = "いっしゅうかん"),
        )
        val unified = NumeralCounterOrthography.applyPreferenceOrder(
            candidates = nazunaFormalWeek,
            reading = "いっしゅうかん",
            preferKanji = false,
        )
        assertEquals("1週間", unified[0].string)
        assertEquals("一週間", unified[1].string)

        val learnedKanji = listOf(
            cand("一週間", score = 3000, yomi = "いっしゅうかん", type = CANDIDATE_TYPE_LEARNED_DICTIONARY),
            cand("1週間", score = 6000, yomi = "いっしゅうかん"),
        )
        val protectedResult = NumeralCounterOrthography.applyPreferenceOrder(
            candidates = learnedKanji,
            reading = "いっしゅうかん",
            preferKanji = false,
        )
        assertEquals("一週間", protectedResult[0].string)
    }

    @Test
    fun synthesizedCandidatesKeepCommitTextAlignedWithSurface() {
        val fromKanji = NumeralCounterOrthography.normalize(
            input = "じゅうにねん",
            candidates = listOf(cand("十二年", score = 5000, yomi = "じゅうにねん")),
        )
        assertEquals("12年", fromKanji[0].string)
        assertEquals("12年", fromKanji[0].commitText)
        assertEquals("十二年", fromKanji[1].string)
        assertEquals("十二年", fromKanji[1].commitText)

        val fromArabic = NumeralCounterOrthography.normalize(
            input = "じゅうにねん",
            candidates = listOf(cand("12年", score = 5000, yomi = "じゅうにねん")),
        )
        assertEquals("12年", fromArabic[0].string)
        assertEquals("12年", fromArabic[0].commitText)
        assertEquals("十二年", fromArabic[1].string)
        assertEquals("十二年", fromArabic[1].commitText)

        val fromProtectedKanji = NumeralCounterOrthography.normalize(
            input = "じゅうにねん",
            candidates = listOf(
                cand("十二年", score = 3000, yomi = "じゅうにねん", type = CANDIDATE_TYPE_LEARNED_DICTIONARY),
            ),
        )
        assertEquals("十二年", fromProtectedKanji[0].string)
        assertEquals("十二年", fromProtectedKanji[0].commitText)
        assertEquals("12年", fromProtectedKanji[1].string)
        assertEquals("12年", fromProtectedKanji[1].commitText)

        val fromProtectedArabic = NumeralCounterOrthography.normalize(
            input = "じゅうにねん",
            candidates = listOf(
                cand("12年", score = 3000, yomi = "じゅうにねん", type = CANDIDATE_TYPE_LEARNED_DICTIONARY),
            ),
        )
        assertEquals("12年", fromProtectedArabic[0].string)
        assertEquals("12年", fromProtectedArabic[0].commitText)
        assertEquals("十二年", fromProtectedArabic[1].string)
        assertEquals("十二年", fromProtectedArabic[1].commitText)
    }

    @Test
    fun productionDictionaryLayerAConsistencyAndSafetyHomophones() = runBlocking {
        val engine = TestEngineFactory.create()
        val userRepo = Mockito.mock(UserDictionaryRepository::class.java)
        val config = PredictionConfig()

        suspend fun topSurfaces(reading: String, limit: Int = 5): List<String> =
            engine.getCandidates(
                input = reading,
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = config,
            ).take(limit).map { it.string }

        // 1. Consistent Arabic #1 + Kanji #2 across 1..10 weeks, hours, months, years, counters & sentences!
        val expectedPairs = listOf(
            "いっしゅうかん" to ("1週間" to "一週間"),
            "にしゅうかん" to ("2週間" to "二週間"),
            "さんしゅうかん" to ("3週間" to "三週間"),
            "よんしゅうかん" to ("4週間" to "四週間"),
            "ごしゅうかん" to ("5週間" to "五週間"),
            "ろくしゅうかん" to ("6週間" to "六週間"),
            "ななしゅうかん" to ("7週間" to "七週間"),
            "はっしゅうかん" to ("8週間" to "八週間"),
            "きゅうしゅうかん" to ("9週間" to "九週間"),
            "じゅっしゅうかん" to ("10週間" to "十週間"),
            "いちじかん" to ("1時間" to "一時間"),
            "さんじかん" to ("3時間" to "三時間"),
            "よじかん" to ("4時間" to "四時間"),
            "いっかげつ" to ("1ヶ月" to "一ヶ月"),
            "にかげつ" to ("2ヶ月" to "二ヶ月"),
            "さんかげつ" to ("3ヶ月" to "三ヶ月"),
            "いちねん" to ("1年" to "一年"),
            "にねん" to ("2年" to "二年"),
            "さんねん" to ("3年" to "三年"),
            "いっかい" to ("1回" to "一回"),
            "いっこ" to ("1個" to "一個"),
            "じゅっぷん" to ("10分" to "十分"),
            "ごふん" to ("5分" to "五分"),
            "じゅうにふんご" to ("12分後" to "十二分後"),
            "じゅうごふん" to ("15分" to "十五分"),
            "さんじ" to ("3時" to "三時"),
            "よじ" to ("4時" to "四時"),
            "ろくじ" to ("6時" to "六時"),
            "しちじ" to ("7時" to "七時"),
            "はちじ" to ("8時" to "八時"),
            "じゅういちじ" to ("11時" to "十一時"),
            "じゅうにじ" to ("12時" to "十二時"),
            "いちじはん" to ("1時半" to "一時半"),
            "よじはん" to ("4時半" to "四時半"),
            "くじはん" to ("9時半" to "九時半"),
            "じゅうにじはん" to ("12時半" to "十二時半"),
            "よじごふん" to ("4時5分" to "四時五分"),
            "よじじゅっぷん" to ("4時10分" to "四時十分"),
            "さんじごふん" to ("3時5分" to "三時五分"),
            "くじにじゅっぷん" to ("9時20分" to "九時二十分"),
            "いちじじゅうごふん" to ("1時15分" to "一時十五分"),
            "ごぜんくじ" to ("午前9時" to "午前九時"),
            "ごごよじ" to ("午後4時" to "午後四時"),
            "ごごさんじはん" to ("午後3時半" to "午後三時半"),
            "よじごふんにおきる" to ("4時5分に起きる" to "四時五分に起きる"),
            "よじにいきます" to ("4時に行きます" to "四時に行きます"),
            "いっしゅうかんまえ" to ("1週間前" to "一週間前"),
            "にしゅうかんかかります" to ("2週間かかります" to "二週間かかります"),
            // Ordinals (`〜目`), ranks, counters, dates, and multi-digit numerals (`11..99`)
            "いちばんめ" to ("1番目" to "一番目"),
            "にばんめ" to ("2番目" to "二番目"),
            "さんばんめ" to ("3番目" to "三番目"),
            "よんばんめ" to ("4番目" to "四番目"),
            "ごばんめ" to ("5番目" to "五番目"),
            "じゅうばんめ" to ("10番目" to "十番目"),
            "ひとつめ" to ("1つ目" to "一つ目"),
            "ふたつめ" to ("2つ目" to "二つ目"),
            "いちにちめ" to ("1日目" to "一日目"),
            "いちぎょうめ" to ("1行目" to "一行目"),
            "いちい" to ("1位" to "一位"),
            "さんい" to ("3位" to "三位"),
            "だいいっかい" to ("第1回" to "第一回"),
            "にばん" to ("2番" to "二番"),
            "さんにん" to ("3人" to "三人"),
            "じゅうにねん" to ("12年" to "十二年"),
            "にじゅうねん" to ("20年" to "二十年"),
            "いちがつ" to ("1月" to "一月"),
            "じゅうにがつ" to ("12月" to "十二月"),
            "いちがつついたち" to ("1月1日" to "一月一日"),
            "さんがつみっか" to ("3月3日" to "三月三日"),
        )
        val report = StringBuilder("PRODUCTION_LAYER_A_REPORT:\n")
        val failures = ArrayList<String>()
        for ((reading, pair) in expectedPairs) {
            val top = topSurfaces(reading, limit = 8)
            report.append("  ").append(reading).append(" => ").append(top).append('\n')
            if (top.firstOrNull() != pair.first) {
                failures.add("Rank #1 for $reading was $top expected ${pair.first}")
            } else if (pair.second !in top.take(3)) {
                failures.add("Missing Kanji sibling ${pair.second} in top 3 for $reading: $top")
            }
        }

        // Verify conversion-only path (`getCandidatesWithoutPrediction`) also normalizes numerals!
        for ((reading, expectedArabic) in listOf(
            "いちばんめ" to "1番目",
            "いっしゅうかん" to "1週間",
            "じゅうにねん" to "12年",
        )) {
            val convTop = engine.getCandidatesWithoutPrediction(
                input = reading,
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = config.copy(japanesePredictionEnabled = false),
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
            ).take(5).map { it.string }
            report.append("  [CONV] ").append(reading).append(" => ").append(convTop).append('\n')
            if (convTop.firstOrNull() != expectedArabic) {
                failures.add("getCandidatesWithoutPrediction Rank #1 for $reading was $convTop expected $expectedArabic")
            }
        }

        // 2. Safety homophones & idiomatic Kanji MUST NOT regress!
        val safetyTop1 = listOf(
            "にほん" to "日本",
            "ごかい" to "誤解",
            "いちばん" to "一番",
            "ひとり" to "一人",
            "ふたり" to "二人",
            "いちにち" to "一日",
            "いちど" to "一度",
            "じゅうぶん" to "十分",
            "いっけんや" to "一軒家",
            "いっぽんみち" to "一本道",
            "さんみいったい" to "三位一体",
            "いっこう" to "一行",
            "はたち" to "二十歳",
            "みつあみ" to "三つ編み",
            "ふたつへんじ" to "二つ返事",
            "やつあたり" to "八つ当たり",
            "にほんにいきました" to "日本に行きました",
            "ごかいしました" to "誤解しました",
            "いちじ" to "一時",
            "にじ" to "虹",
            "ごじ" to "誤字",
            "くじ" to "くじ",
            "じゅうじ" to "従事",
            "いちじてき" to "一時的",
            "いちじき" to "一時期",
            "いちじほぞん" to "一時保存",
            "にじげん" to "二次元",
            "さんじげん" to "三次元",
            "よじじゅくご" to "四字熟語",
            "せきじゅうじ" to "赤十字",
            "しめんそか" to "四面楚歌",
            "ごじだつじ" to "誤字脱字",
            "いちじしけん" to "一次試験",
        )
        for ((reading, expected) in safetyTop1) {
            val top = topSurfaces(reading)
            report.append("  [SAFE] ").append(reading).append(" => ").append(top).append('\n')
            if (top.firstOrNull() != expected) {
                failures.add("Safety homophone regressed for $reading: $top expected $expected")
            }
        }
        println(report.toString())
        assertTrue("Numeral production mismatches:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun projectSegmentsToSurfacePreservesMultiSegmentNumeralOrthographyAndBoundaries() {
        // 1. Multi-segment clock time sentence: "四時五分に起きる" -> "4時5分に起きる"
        val timeSegments = listOf(
            CandidateConversionSegment(0, 2, "四時"),
            CandidateConversionSegment(2, 5, "五分"),
            CandidateConversionSegment(5, 6, "に"),
            CandidateConversionSegment(6, 9, "起きる"),
        )
        val projectedTime = NumeralCounterOrthography.projectSegmentsToSurface(
            siblingSurface = "四時五分に起きる",
            siblingSegments = timeSegments,
            targetSurface = "4時5分に起きる",
            reading = "よじごふんにおきる",
        )
        assertEquals(
            listOf(
                CandidateConversionSegment(0, 2, "4時"),
                CandidateConversionSegment(2, 5, "5分"),
                CandidateConversionSegment(5, 6, "に"),
                CandidateConversionSegment(6, 9, "起きる"),
            ),
            projectedTime,
        )

        // 2. Multi-segment numeral span straddling segment boundaries: 二 + 十 + 三 + 週間 -> 23 + 週間
        val straddledSegments = listOf(
            CandidateConversionSegment(0, 1, "二"),
            CandidateConversionSegment(1, 4, "十"),
            CandidateConversionSegment(4, 6, "三"),
            CandidateConversionSegment(6, 11, "週間"),
        )
        val projectedStraddled = NumeralCounterOrthography.projectSegmentsToSurface(
            siblingSurface = "二十三週間",
            siblingSegments = straddledSegments,
            targetSurface = "23週間",
            reading = "にじゅうさんしゅうかん",
        )
        assertEquals(
            listOf(
                CandidateConversionSegment(0, 6, "23"),
                CandidateConversionSegment(6, 11, "週間"),
            ),
            projectedStraddled,
        )

        // 3. Reverse projection Arabic -> Kanji
        val reversed = NumeralCounterOrthography.projectSegmentsToSurface(
            siblingSurface = "4時5分に起きる",
            siblingSegments = projectedTime!!,
            targetSurface = "四時五分に起きる",
            reading = "よじごふんにおきる",
        )
        assertEquals(timeSegments, reversed)

        // 4. normalize() projects Candidate.conversionSegments onto synthesized sibling
        val kanjiWithSegs = cand("四時五分に起きる", score = 5000, yomi = "よじごふんにおきる", length = 9)
            .copy(conversionSegments = timeSegments)
        val normalized = NumeralCounterOrthography.normalize("よじごふんにおきる", listOf(kanjiWithSegs))
        assertEquals("4時5分に起きる", normalized[0].string)
        assertEquals(projectedTime, normalized[0].conversionSegments)
        assertEquals("四時五分に起きる", normalized[1].string)
        assertEquals(timeSegments, normalized[1].conversionSegments)
    }

    @Test
    fun productionBunsetsuCollectorPreservesArabicNumeralSegmentsForMultiSegmentSentences() = runBlocking {
        val engine = TestEngineFactory.create()
        val userRepo = Mockito.mock(UserDictionaryRepository::class.java)
        val config = PredictionConfig()

        val cases = listOf(
            "よじごふんにおきる" to "4時5分に起きる",
            "よじにいきます" to "4時に行きます",
            "いっしゅうかんまえ" to "1週間前",
            "にしゅうかんかかります" to "2週間かかります",
            "じゅうにねんまえ" to "12年前",
            "くじにじゅっぷんにおきる" to "9時20分に起きる",
        )
        for ((reading, expectedArabic) in cases) {
            val segmentCollector = LinkedHashMap<String, List<CandidateConversionSegment>>()
            val result = engine.getCandidatesWithBunsetsuSeparation(
                input = reading,
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = config,
                candidateSegmentCollector = segmentCollector,
            )
            assertEquals("Top candidate for $reading", expectedArabic, result.candidates.firstOrNull()?.string)
            val projectedPath = segmentCollector[expectedArabic]
            assertTrue(
                "Missing conversion segment path for $expectedArabic ($reading); keys=${segmentCollector.keys}",
                projectedPath != null && projectedPath.joinToString("") { it.output } == expectedArabic,
            )
            val splitPositions = result.splitPatternByCandidateString[expectedArabic]
                ?: result.splitPatterns.firstOrNull().orEmpty()
            val validEnds = projectedPath!!.mapTo(HashSet()) { it.inputEnd }
            assertTrue(
                "Split positions $splitPositions for $expectedArabic must align with projected segment ends $validEnds",
                splitPositions.all { it in validEnds },
            )
            val snapshot = com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuConversionSnapshot(
                input = reading,
                candidates = result.candidates,
                paths = segmentCollector,
            )
            val bunsetsuSegments = com.kazumaproject.markdownhelperkeyboard.ime_service.buildConvertedBunsetsuSegments(
                input = reading,
                splitPositions = splitPositions,
                snapshot = snapshot,
            )
            assertEquals(
                "Bunsetsu segments for $reading must preserve Arabic numeral surface $expectedArabic (splits=$splitPositions, path=$projectedPath)",
                expectedArabic,
                bunsetsuSegments.joinToString("") { it.displayText },
            )
        }

        // Verify directly that normalizeNumeralBunsetsuCandidates filters stale internal split boundaries
        // (e.g., [1, 4] inside 二+十+三) when multi-node Kanji numerals merge into a single Arabic segment ("23").
        val kanjiSegments = listOf(
            CandidateConversionSegment(0, 1, "二"),
            CandidateConversionSegment(1, 4, "十"),
            CandidateConversionSegment(4, 6, "三"),
            CandidateConversionSegment(6, 11, "週間"),
            CandidateConversionSegment(11, 13, "前"),
        )
        val collector = LinkedHashMap<String, List<CandidateConversionSegment>>().apply {
            put("二十三週間前", kanjiSegments)
        }
        val normalizeMethod = engine.javaClass.getDeclaredMethod(
            "normalizeNumeralBunsetsuCandidates",
            String::class.java,
            List::class.java,
            Map::class.java,
            MutableMap::class.java,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val normalizedPair = normalizeMethod.invoke(
            engine,
            "にじゅうさんしゅうかんまえ",
            listOf(cand("二十三週間前", score = 5000, yomi = "にじゅうさんしゅうかんまえ", length = 13)),
            mapOf("二十三週間前" to listOf(1, 4, 6, 11)),
            collector,
            true,
        ) as Pair<List<Candidate>, Map<String, List<Int>>>
        val normalizedCands = normalizedPair.first
        val normalizedSplits = normalizedPair.second
        assertEquals("23週間前", normalizedCands.first().string)
        assertEquals(listOf(6, 11), normalizedSplits["23週間前"])
        val snapshot23 = com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuConversionSnapshot(
            input = "にじゅうさんしゅうかんまえ",
            candidates = normalizedCands,
            paths = collector,
        )
        val built23 = com.kazumaproject.markdownhelperkeyboard.ime_service.buildConvertedBunsetsuSegments(
            input = "にじゅうさんしゅうかんまえ",
            splitPositions = normalizedSplits["23週間前"]!!,
            snapshot = snapshot23,
        )
        assertEquals(listOf("23", "週間", "前"), built23.map { it.displayText })
    }
}
