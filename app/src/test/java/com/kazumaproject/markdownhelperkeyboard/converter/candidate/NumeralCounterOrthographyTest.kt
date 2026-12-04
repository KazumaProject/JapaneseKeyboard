package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.engine.NumeralNotationPreference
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
        assertNull(NumeralCounterOrthography.extractNumeralForms("12週間", "じゅうにしゅうかん"))
        assertNull(NumeralCounterOrthography.extractNumeralForms("二十一週間", "にじゅういっしゅうかん"))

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
    fun applyPreferenceOrderEnforcesUserChoiceWithoutBreakingProtectedOrHomophones() {
        // User selected ARABIC even though Nazuna [表記:硬め] put 一週間 first.
        val nazunaFormalWeek = listOf(
            cand("一週間", score = 6000, yomi = "いっしゅうかん"),
            cand("1週間", score = 6001, yomi = "いっしゅうかん"),
        )
        val arabicForced = NumeralCounterOrthography.applyPreferenceOrder(
            candidates = nazunaFormalWeek,
            reading = "いっしゅうかん",
            preferKanji = false,
        )
        assertEquals("1週間", arabicForced[0].string)
        assertEquals("一週間", arabicForced[1].string)

        // User selected KANJI even though Nazuna put 2-digit 12時 / 9時20分 first.
        val nazunaTwoDigit = listOf(
            cand("9時20分", score = 5800, yomi = "くじにじゅっぷん"),
            cand("九時二十分", score = 5801, yomi = "くじにじゅっぷん"),
        )
        val kanjiForced = NumeralCounterOrthography.applyPreferenceOrder(
            candidates = nazunaTwoDigit,
            reading = "くじにじゅっぷん",
            preferKanji = true,
        )
        assertEquals("九時二十分", kanjiForced[0].string)
        assertEquals("9時20分", kanjiForced[1].string)

        // Learned dictionary choice (`一週間`) is NEVER displaced even when preferKanji = false.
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
    fun productionDictionaryLayerAConsistencyAndSafetyHomophones() = runBlocking {
        val engine = TestEngineFactory.create()
        val userRepo = Mockito.mock(UserDictionaryRepository::class.java)
        val arabicConfig = PredictionConfig(numeralNotation = NumeralNotationPreference.ARABIC)
        val kanjiConfig = PredictionConfig(numeralNotation = NumeralNotationPreference.KANJI)

        suspend fun topSurfaces(
            reading: String,
            config: PredictionConfig = arabicConfig,
            limit: Int = 5,
        ): List<String> =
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
        )
        val report = StringBuilder("PRODUCTION_LAYER_A_REPORT:\n")
        for ((reading, pair) in expectedPairs) {
            val topArabic = topSurfaces(reading, arabicConfig)
            val topKanji = topSurfaces(reading, kanjiConfig)
            report.append("  ").append(reading)
                .append(" | arabic=").append(topArabic.take(2))
                .append(" | kanji=").append(topKanji.take(2)).append('\n')
            assertEquals("ARABIC Rank #1 for $reading was $topArabic", pair.first, topArabic[0])
            assertTrue("ARABIC missing Kanji sibling ${pair.second} for $reading: $topArabic", pair.second in topArabic.take(4))
            assertEquals("KANJI Rank #1 for $reading was $topKanji", pair.second, topKanji[0])
            assertTrue("KANJI missing Arabic sibling ${pair.first} for $reading: $topKanji", pair.first in topKanji.take(4))
        }

        // 2. Safety homophones & idiomatic Kanji MUST NOT regress!
        val safetyTop1 = listOf(
            "にほん" to "日本",
            "ごかい" to "誤解",
            "ひとり" to "一人",
            "ふたり" to "二人",
            "いちにち" to "一日",
            "いちど" to "一度",
            "じゅうぶん" to "十分",
            "いっけんや" to "一軒家",
            "いっぽんみち" to "一本道",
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
            "ごじだつじ" to "誤字脱字",
            "いちじしけん" to "一次試験",
        )
        for ((reading, expected) in safetyTop1) {
            val top = topSurfaces(reading)
            report.append("  [SAFE] ").append(reading).append(" => ").append(top).append('\n')
            assertEquals("Safety homophone regressed for $reading: $top", expected, top[0])
        }
        println(report.toString())
    }
}
