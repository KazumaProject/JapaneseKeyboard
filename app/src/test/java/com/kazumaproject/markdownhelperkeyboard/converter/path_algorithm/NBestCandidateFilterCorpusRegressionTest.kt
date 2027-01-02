package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel

/**
 * Rigorous 6-dimension production-KDS2 conversion regression suite verifying Layer 1 + Layer 2
 * N-best filtering across real `system.compact.kdict` mmap + `PosClassTable` + `InMemoryUserWordDao`
 * with verified `session_native` resident hits (zero Mockito).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NBestCandidateFilterCorpusRegressionTest {

    @Before
    fun ensureInitialized() {
        initSharedEngine()
    }

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableNativeBunsetsuForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.keepJavaCopiesForTest = false
    }

    private data class RecallCase(
        val category: String,
        val reading: String,
        val mustBeTopK: Set<String> = emptySet(),
        val topK: Int = 5,
        val mustRetainAll: List<String> = emptyList(),
        val mustRetainAtLeast: Pair<Int, List<String>>? = null,
    )

    private fun queryCandidates(
        input: String,
        n: Int = 20,
        bunsetsu: Boolean = true,
        omission: Boolean = false,
        flick: Boolean = false,
        userDict: UserDictionaryRepository = emptyUserDict,
        predictionConfig: PredictionConfig = PredictionConfig(),
        session: KanaKanjiConversionSession? = null,
        hasLeftContext: Boolean = false,
    ): List<com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate> = runBlocking {
        val req = KanaKanjiQueryRequest(
            input = input,
            mode = CandidateQueryMode.NO_TAB_DEFAULT,
            bunsetsuSeparation = bunsetsu,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            omissionSearchEnabled = omission,
            typoCorrectionJapaneseFlickEnabled = flick,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 24,
            predictionConfig = predictionConfig,
            collectCandidateSegments = false,
            hasLeftContext = hasLeftContext,
        )
        if (session != null) {
            val res = session.query(req)
            if (ConverterNativeBridge.isAvailable && !ConverterNativeBridge.forceKotlinFallbackForTest &&
                !ConverterNativeBridge.disableResidentSessionForTest && input.any { it.code > 0x7F }
            ) {
                assertTrue("Expected resident hit on '$input' bunsetsu=$bunsetsu", session.lastResidentExactHit())
            }
            res.candidates
        } else {
            val s = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                val res = s.query(req)
                if (ConverterNativeBridge.isAvailable && !ConverterNativeBridge.forceKotlinFallbackForTest &&
                    !ConverterNativeBridge.disableResidentSessionForTest && input.any { it.code > 0x7F }
                ) {
                    assertTrue("Expected resident hit on '$input' bunsetsu=$bunsetsu", s.lastResidentExactHit())
                }
                res.candidates
            } finally {
                s.close()
            }
        }
    }

    @Test
    fun highCostSuffixSplitsOfSingleKanaWordsDoNotReplaceDictionaryHomophones() {
        for (kotlinOnly in listOf(false, true)) {
            ConverterNativeBridge.forceKotlinFallbackForTest = kotlinOnly
            ConverterNativeBridge.disableNativeBunsetsuForTest = kotlinOnly
            ConverterNativeBridge.disableResidentSessionForTest = kotlinOnly
            for (split in listOf(false, true)) {
                fun surfaces(reading: String) = queryCandidates(
                    input = reading, bunsetsu = split, flick = true, hasLeftContext = true,
                ).map { it.string }
                val adverb = surfaces("さっき")
                assertTrue(adverb.toString(), adverb.containsAll(listOf("さっき", "殺気", "数奇", "サッキ")))
                assertFalse(adverb.toString(), adverb.any { it in setOf("察機", "察器", "察期") })
                val noun = surfaces("ばら")
                assertTrue(noun.toString(), noun.containsAll(listOf("バラ", "薔薇", "ばら")))
                assertFalse(noun.toString(), "場ら" in noun)
            }
        }
    }

    @Test
    fun highCostKatakanaContentSplitsDoNotBackfillRejectedSuffixSplits() {
        for (kotlinOnly in listOf(false, true)) {
            ConverterNativeBridge.forceKotlinFallbackForTest = kotlinOnly
            ConverterNativeBridge.disableNativeBunsetsuForTest = kotlinOnly
            ConverterNativeBridge.disableResidentSessionForTest = kotlinOnly
            for (n in listOf(4, 16)) {
                val surfaces = queryCandidates("あせんやく", n = n, bunsetsu = true).map { it.string }
                assertEquals("アセンヤク", surfaces.first())
                assertFalse(surfaces.toString(), surfaces.any { it in setOf("亜先約", "亜仙薬", "アセン焼く") })
            }
        }
    }

    private fun isPureHiragana(s: String): Boolean =
        s.isNotEmpty() && s.all { it in '\u3041'..'\u3096' }

    private val spuriousPunctChars = setOf('。', '、', '・', '？', '！', '「', '」')
    private val smallKanaChars = setOf(
        'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ', 'ゃ', 'ゅ', 'ょ', 'っ', 'ゎ',
        'ァ', 'ィ', 'ゥ', 'ェ', 'ォ', 'ャ', 'ュ', 'ョ', 'ッ', 'ヮ',
    )

    @Test
    fun corpusDim1_multiCandidateHomophoneAndVariantRecallAcrossModes() {
        val cases = listOf(
            // A. Short single-word homophones
            RecallCase("short-homophone", "はし", mustRetainAll = listOf("橋", "箸", "端")),
            RecallCase("short-homophone", "あつい", mustRetainAll = listOf("暑い", "熱い", "厚い")),
            RecallCase("short-homophone", "きしゃ", mustRetainAll = listOf("記者", "汽車", "貴社", "帰社")),
            RecallCase("short-homophone", "こうしょう", mustRetainAtLeast = 3 to listOf("交渉", "高尚", "考証", "公証", "口承")),
            RecallCase("short-homophone", "なおす", mustRetainAll = listOf("直す", "治す")),
            RecallCase("short-homophone", "きく", mustRetainAll = listOf("聞く", "聴く", "効く", "利く")),
            RecallCase("short-homophone", "はかる", mustRetainAll = listOf("測る", "量る", "計る", "図る")),
            RecallCase("short-homophone", "みる", mustRetainAll = listOf("見る", "観る", "診る")),

            // B. Multi-clause (連文節) homophone pairs
            RecallCase("clause-homophone", "かみをきる", mustBeTopK = setOf("髪を切る", "紙を切る"), mustRetainAll = listOf("髪を切る", "紙を切る")),
            RecallCase("clause-homophone", "かぜをなおす", mustRetainAll = listOf("風邪を治す", "風邪を直す")),
            RecallCase("clause-homophone", "えいがをみる", mustRetainAll = listOf("映画を見る", "映画を観る")),
            RecallCase("clause-homophone", "おんがくをきく", mustRetainAll = listOf("音楽を聴く", "音楽を聞く")),
            RecallCase("clause-homophone", "きかいをつくる", mustRetainAll = listOf("機会を作る", "機械を作る")),
            RecallCase("clause-homophone", "じしんがある", mustRetainAll = listOf("自信がある", "地震がある")),
            RecallCase("clause-homophone", "はなをみる", mustRetainAll = listOf("花を見る", "鼻を見る")),
            RecallCase("clause-homophone", "せいかくをしらべる", mustRetainAll = listOf("性格を調べる", "正確を調べる")),
            RecallCase("clause-homophone", "かていをたいせつにする", mustRetainAll = listOf("家庭を大切にする", "過程を大切にする")),

            // C. Orthography, katakana, numeral twins, & surnames
            RecallCase("ortho-katakana", "さーばー", mustBeTopK = setOf("サーバー"), mustRetainAll = listOf("サーバー", "サーヴァー")),
            RecallCase("ortho-katakana", "ばいおりん", mustBeTopK = setOf("バイオリン"), mustRetainAll = listOf("バイオリン", "ヴァイオリン")),
            RecallCase("ortho-kana", "ずつ", mustRetainAll = listOf("ずつ", "づつ")),
            RecallCase("numeral-twin", "みっかかんやすみます", mustRetainAll = listOf("3日間休みます", "三日間休みます")),
            RecallCase("numeral-twin", "ごふん", mustRetainAll = listOf("5分", "五分")),
            RecallCase("numeral-twin", "じゅうにじ", mustRetainAll = listOf("12時", "十二時")),
            RecallCase("numeral-twin", "さんじかん", mustRetainAll = listOf("3時間", "三時間")),
            RecallCase("ortho-kana", "くるはずがない", mustRetainAll = listOf("来るはずがない", "来る筈がない")),
            RecallCase("surname", "わたしのなまえはさいとうです", mustRetainAtLeast = 2 to listOf("私の名前は斎藤です", "私の名前は斉藤です", "私の名前は齋藤です")),
            RecallCase("surname", "わたしのなまえはわたなべです", mustRetainAtLeast = 2 to listOf("私の名前は渡辺です", "私の名前は渡邊です", "私の名前は渡部です")),
            RecallCase("ortho-verb", "うけつける", mustRetainAll = listOf("受け付ける", "受付ける")),
            RecallCase("ortho-verb", "おこなう", mustRetainAll = listOf("行う", "行なう")),

            // D. Colloquial / ra-nuki / contractions
            RecallCase("colloquial", "たべれる", mustRetainAll = listOf("食べれる")),
            RecallCase("colloquial", "みれる", mustRetainAll = listOf("見れる")),
            RecallCase("colloquial", "いっちゃう", mustRetainAll = listOf("行っちゃう")),
            RecallCase("colloquial", "たべちゃった", mustRetainAll = listOf("食べちゃった")),
            RecallCase("colloquial", "やってみる", mustRetainAll = listOf("やってみる", "やって見る")),
            RecallCase("colloquial", "わからないんです", mustRetainAll = listOf("分からないんです", "わからないんです")),

            // E. Long multi-clause 連文節 (12-25 chars, 3-6 clauses)
            RecallCase("long-clause", "きのうのよるからあめがふりつづいています", mustBeTopK = setOf("昨日の夜から雨が降り続いています")),
            RecallCase("long-clause", "あしたのかいぎのしりょうをじゅんびしています", mustBeTopK = setOf("明日の会議の資料を準備しています")),
            RecallCase("long-clause", "でんしゃがおくれているのでちこくしそうです", mustBeTopK = setOf("電車が遅れているので遅刻しそうです")),
            RecallCase("long-clause", "らいしゅうのげつようびにとうきょうへしゅっちょうします", mustBeTopK = setOf("来週の月曜日に東京へ出張します")),
            RecallCase("long-clause", "あたらしいすまーとふぉんをかいかえました", mustBeTopK = setOf("新しいスマートフォンを買い替えました", "新しいスマートフォンを買い換えました")),
            RecallCase("long-clause", "おそくなってしまってほんとうにもうしわけありません", mustBeTopK = setOf("遅くなってしまって本当に申し訳ありません")),
            RecallCase("long-clause", "このぷろぐらむのばぐをしゅうせいしてください", mustBeTopK = setOf("このプログラムのバグを修正してください")),
            RecallCase("long-clause", "なつやすみにほっかいどうへりょこうにいきたいです", mustBeTopK = setOf("夏休みに北海道へ旅行に行きたいです")),

            // F. Idioms, compounds, technical & proper nouns
            RecallCase("idiom", "あかずのふみきり", mustBeTopK = setOf("開かずの踏切")),
            RecallCase("proper-tech", "じぇみに", mustRetainAll = listOf("Gemini")),
            RecallCase("proper-tech", "えすえぬえす", mustRetainAll = listOf("SNS")),
            RecallCase("compound", "ぜんじどうせんたくき", mustBeTopK = setOf("全自動洗濯機")),
            RecallCase("place", "おおさかしにすんでいます", mustBeTopK = setOf("大阪市に住んでいます")),
            RecallCase("tech-compound", "じんこうちのうのけんきゅう", mustBeTopK = setOf("人工知能の研究")),
            RecallCase("tech-compound", "しぜんげんごしょり", mustBeTopK = setOf("自然言語処理")),
        )
        assertTrue("Expected >= 45 diverse recall cases, got ${cases.size}", cases.size >= 45)

        val modes = listOf(
            Triple("bunsetsu=true,clean", true, false),
            Triple("bunsetsu=true,typo", true, true),
            Triple("bunsetsu=false,typo", false, true),
        )
        val failures = mutableListOf<String>()
        for ((modeLabel, bunsetsu, enableTypo) in modes) {
            val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for (tc in cases) {
                    val surfaces = queryCandidates(
                        input = tc.reading,
                        n = 24,
                        bunsetsu = bunsetsu,
                        omission = enableTypo,
                        flick = enableTypo,
                        session = session,
                    ).map { it.string }
                    if (surfaces.isEmpty()) {
                        failures.add("[$modeLabel][${tc.category}] ${tc.reading}: EMPTY")
                        continue
                    }
                    if (tc.mustBeTopK.isNotEmpty() && surfaces.take(tc.topK).none { it in tc.mustBeTopK }) {
                        failures.add("[$modeLabel][${tc.category}] ${tc.reading}: expected one of ${tc.mustBeTopK} in top ${tc.topK}, got ${surfaces.take(8)}")
                    }
                    val missing = tc.mustRetainAll.filter { it !in surfaces }
                    if (missing.isNotEmpty()) {
                        failures.add("[$modeLabel][${tc.category}] ${tc.reading}: missing $missing in ${surfaces.take(12)}")
                    }
                    tc.mustRetainAtLeast?.let { (minCnt, pool) ->
                        val hits = pool.count { it in surfaces }
                        if (hits < minCnt) {
                            failures.add("[$modeLabel][${tc.category}] ${tc.reading}: expected >=$minCnt of $pool, got $hits in ${surfaces.take(12)}")
                        }
                    }
                }
            } finally {
                session.close()
            }
        }
        assertTrue(
            "Valid homophone/variant recall regressions (${failures.size}):\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun corpusDim2_eightTaxonomyGarbageEliminationAndStructuralInvariants() {
        val forbidden = listOf(
            // 1. Lexicalized noun shattering
            "りょういきです" to "料域です",
            "りょういきです" to "量域です",
            "りょういきです" to "寮域です",
            // 2. Katakana function-word hijack
            "よていです" to "予定デス",
            "りょういきです" to "領域デス",
            "かんがえてからへんじ" to "考えてカラ返事",
            "いんすとーるがかんりょう" to "インストールガ完了",
            "あしたはあめがふる" to "明日ハ雨が降る",
            "しごとがおわらない" to "仕事ガ終わらない",
            // 3. Function-word replaced by content noun / dangling EOS noun
            "りょういきです" to "領域で巣",
            "りょういきです" to "領域で酢",
            "りょういきです" to "領域で州",
            "そのままにしておく" to "そのままにして奥",
            "そのままにしておく" to "そのままにして億",
            "わすれるな" to "忘れる名",
            "わすれるな" to "忘れる菜",
            "わすれるな" to "忘れる那",
            "わすれるな" to "忘れる奈",
            "たべてしまった" to "食べて島田",
            "みているだけです" to "見ている竹です",
            // 4. Leading particle / bound suffix hijack + worse-POS reparse
            "はながさく" to "は永作",
            "はながさく" to "は名作",
            "わすれてしまいました" to "わ擦れてしまいました",
            // 6. Spurious bare Arabic digit injection from pure-hiragana
            "ごごからかいぎ" to "55から会議",
            "しごとがおわらない" to "4ごとが終わらない",
            "くろいねこ" to "9ろい猫",
        )

        val pureHiraganaInvariantInputs = listOf(
            "りょういきです", "よていです", "だいじょうぶです", "かんじへんかん",
            "かいぎがながびいている", "でんしゃがおくれている", "かんがえてからへんじ",
            "あしたはあめがふる", "しごとがおわらない", "そのままにしておく",
            "わすれるな", "たべてしまった", "みているだけです", "はながさく",
            "わすれてしまいました", "もんだいがない", "てをふった", "がっこうにいく",
            "たべてはいけない", "ねむいのにねられない", "おわってしまった",
            "ごごからかいぎ", "くろいねこ", "かみをきる", "きをきる", "きになります",
            "めがいたい", "ひをつける", "くるはずがない", "そういうわけじゃない",
            "できるだけのことはした", "みっかかんやすみます", "さんじゅうごまんえん",
            "おおさかしにすんでいます", "ぜんじどうせんたくき", "りょういきをかくちょうする",
            "おてすうをおかけします", "ごあんないします", "いただけませんか",
            "きょうはいいてんき", "じかんがたりない", "あさからいそがしい",
            "ともだちとごはんをたべる", "えいがをみにいく", "ほんをよんでからねる",
            "すこしつかれました", "はやくかえりたい", "とてもたのしかった",
            "きをつけてください", "よろしくおねがいします", "ありがとうございます",
            "もうしわけありません", "せんせいにほめられた", "こどもにおもちゃをかわせる",
            "にほんごがはなせます",
        )
        assertTrue(pureHiraganaInvariantInputs.size >= 50)

        val failures = mutableListOf<String>()
        for (enableTypo in listOf(false, true)) {
            val mode = if (enableTypo) "typo=ON" else "typo=OFF"
            val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for ((reading, garbage) in forbidden) {
                    val surfaces = queryCandidates(
                        input = reading,
                        n = 20,
                        bunsetsu = true,
                        omission = enableTypo,
                        flick = enableTypo,
                        session = session,
                    ).map { it.string }
                    if (garbage in surfaces) {
                        failures.add("[$mode][garbage-leak] $reading -> contained '$garbage' in $surfaces")
                    }
                }
                for (reading in pureHiraganaInvariantInputs) {
                    assertTrue(isPureHiragana(reading))
                    val surfaces = queryCandidates(
                        input = reading,
                        n = 20,
                        bunsetsu = true,
                        omission = enableTypo,
                        flick = enableTypo,
                        session = session,
                    ).map { it.string }
                    if (surfaces.isEmpty()) {
                        failures.add("[$mode][invariant] $reading -> EMPTY")
                        continue
                    }
                    surfaces.forEachIndexed { idx, s ->
                        if (s.isBlank()) {
                            failures.add("[$mode][blank] $reading rank=${idx + 1}")
                        }
                        if (idx >= 1 && s.any { it in spuriousPunctChars }) {
                            failures.add("[$mode][spurious-punct] $reading rank=${idx + 1} '$s'")
                        }
                        if (idx >= 1 && s.first() in smallKanaChars && reading.first() !in smallKanaChars) {
                            failures.add("[$mode][leading-small-kana] $reading rank=${idx + 1} '$s'")
                        }
                    }
                }
            } finally {
                session.close()
            }
        }

        // 8. True typo & omission rescue verification (omission=true, flick=true)
        val typoRescues = listOf(
            "かつこう" to "学校",
            "せんせあ" to "先生",
            "きょうはいいてんきてすね" to "今日はいい天気ですね",
            "よろしくおねかいします" to "よろしくお願いします",
            "わたしのなまえはなかのてす" to "私の名前は中野です",
            "あしたかいきかあります" to "明日会議があります",
        )
        val rescueSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            for ((reading, expected) in typoRescues) {
                val surfaces = queryCandidates(
                    input = reading,
                    n = 24,
                    bunsetsu = true,
                    omission = true,
                    flick = true,
                    session = rescueSession,
                ).map { it.string }
                if (expected !in surfaces) {
                    failures.add("[typo-rescue] $reading -> missing '$expected' in ${surfaces.take(12)}")
                }
            }
        } finally {
            rescueSession.close()
        }

        assertTrue(
            "Dimension 2 failures (${failures.size}):\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun corpusDim3_userDictionaryProtection() {
        val customWords = listOf(
            UserWord(id = 1, word = "領域★テスト", reading = "りょういきです", posIndex = 0, posScore = 100),
            UserWord(id = 2, word = "SumireKeyboard", reading = "すみれきーぼーど", posIndex = 0, posScore = 100),
            UserWord(id = 3, word = "明日の予定【重要】", reading = "あしたのよてい", posIndex = 0, posScore = 100),
        )
        val customUserDict = UserDictionaryRepository(InMemoryUserWordDao(customWords)).also {
            runBlocking { it.warmConversionSnapshot() }
        }
        for (bunsetsu in listOf(true, false)) {
            val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for (w in customWords) {
                    val surfaces = queryCandidates(
                        input = w.reading,
                        n = 20,
                        bunsetsu = bunsetsu,
                        omission = true,
                        flick = true,
                        userDict = customUserDict,
                        session = session,
                    ).map { it.string }
                    assertTrue(
                        "User word '${w.word}' for '${w.reading}' (bunsetsu=$bunsetsu) was dropped! got=$surfaces",
                        w.word in surfaces,
                    )
                }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun corpusDim4_incrementalTypingBackspaceAndTailPrediction() = runBlocking {
        val predCfg = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )
        val sentences = listOf(
            "りょういきです",
            "あしたはあめがふります",
            "かいぎのしりょうをかくにんします",
        )
        for (sentence in sentences) {
            // Build sequence: type 1..L, backspace 3 chars, retype last 3 chars
            val steps = mutableListOf<String>()
            for (i in 1..sentence.length) steps.add(sentence.substring(0, i))
            for (i in (sentence.length - 1) downTo maxOf(1, sentence.length - 3)) steps.add(sentence.substring(0, i))
            for (i in (maxOf(1, sentence.length - 3) + 1)..sentence.length) steps.add(sentence.substring(0, i))

            ConverterNativeBridge.keepJavaCopiesForTest = true
            val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for (prefix in steps) {
                    ConverterNativeBridge.forceKotlinFallbackForTest = false
                    ConverterNativeBridge.disableNativeBunsetsuForTest = false
                    ConverterNativeBridge.disableResidentSessionForTest = false
                    val nativeCands = queryCandidates(
                        input = prefix,
                        n = 20,
                        bunsetsu = true,
                        omission = true,
                        flick = true,
                        predictionConfig = predCfg,
                        session = nativeSession,
                    )
                    assertTrue("Empty candidates on prefix '$prefix'", nativeCands.isNotEmpty())
                    if (prefix.length >= 3) {
                        assertTrue(
                            "Expected >= 1 exact non-tail-pred candidate on '$prefix', got=${nativeCands.map { it.string to it.correctionMask }}",
                            nativeCands.any { (it.correctionMask and ConversionCorrection.TAIL_PREDICTION) == 0 },
                        )
                    }

                    // Bit-exact Kotlin fallback parity on every incremental step
                    ConverterNativeBridge.forceKotlinFallbackForTest = true
                    ConverterNativeBridge.disableNativeBunsetsuForTest = true
                    val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                    val kotlinCands = try {
                        queryCandidates(
                            input = prefix,
                            n = 20,
                            bunsetsu = true,
                            omission = true,
                            flick = true,
                            predictionConfig = predCfg,
                            session = kotlinSession,
                        )
                    } finally {
                        kotlinSession.close()
                    }
                    assertEquals(
                        "Incremental parity mismatch on sentence='$sentence' prefix='$prefix'",
                        kotlinCands.map { it.string to it.score },
                        nativeCands.map { it.string to it.score },
                    )
                }
            } finally {
                nativeSession.close()
                ConverterNativeBridge.forceKotlinFallbackForTest = false
                ConverterNativeBridge.disableNativeBunsetsuForTest = false
                ConverterNativeBridge.keepJavaCopiesForTest = false
            }
        }
    }

    @Test
    fun corpusDim5_boundaryAndSpecialInputs() {
        val inputs = listOf(
            "あ", "き", "は", "の", "を",
            "2026", "1234",
            "さーばー", "かーど", "すーぱー",
            "android", "github",
            "っ", "ぁ",
        )
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            for (input in inputs) {
                val cands = queryCandidates(
                    input = input,
                    n = 20,
                    bunsetsu = true,
                    omission = true,
                    flick = true,
                    session = session,
                )
                assertTrue("Expected non-empty candidates for boundary input '$input'", cands.isNotEmpty())
                assertFalse("Blank surface for boundary input '$input'", cands.any { it.string.isBlank() })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun corpusDim6_detailedConversionQualityReport() {
        val reportInputs = listOf(
            "りょういきです",
            "よていです",
            "はながさく",
            "わすれてしまいました",
            "わすれるな",
            "そのままにしておく",
            "かんがえてからへんじ",
            "いんすとーるがかんりょう",
            "かみをきる",
            "かぜをなおす",
            "さーばー",
            "ばいおりん",
            "みっかかんやすみます",
            "わたしのなまえはさいとうです",
            "たべれる",
            "あかずのふみきり",
            "きのうのよるからあめがふりつづいています",
            "あしたのかいぎのしりょうをじゅんびしています",
            "きょうはいいてんきてすね",
            "かつこう",
        )
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            var totalCandidates = 0
            for (input in reportInputs) {
                val surfaces = queryCandidates(
                    input = input,
                    n = 20,
                    bunsetsu = true,
                    omission = true,
                    flick = true,
                    session = session,
                ).map { it.string }
                totalCandidates += surfaces.size
                println("REPORT_CONV_PR2 | $input | count=${surfaces.size} | top10=${surfaces.take(10)}")
            }
            println(
                "REPORT_CONV_PR2_SUMMARY | inputs=${reportInputs.size} | totalReturned=$totalCandidates | avgReturned=${"%.1f".format(totalCandidates.toDouble() / reportInputs.size)}"
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun corpusDim7_numeralCounterConsistencyWithPosClassTable() {
        val cases = listOf(
            "さんじ" to ("3時" to "三時"),
            "よじ" to ("4時" to "四時"),
            "ごしゅうかん" to ("5週間" to "五週間"),
            "にしゅうかん" to ("2週間" to "二週間"),
            "さんしゅうかん" to ("3週間" to "三週間"),
            "よじごふん" to ("4時5分" to "四時五分"),
            "よじごふんにおきる" to ("4時5分に起きる" to "四時五分に起きる"),
            "さんがつみっか" to ("3月3日" to "三月三日"),
            "じゅうにじ" to ("12時" to "十二時"),
            "いちじじゅうごふん" to ("1時15分" to "一時十五分"),
        )
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val failures = ArrayList<String>()
        try {
            for (bunsetsu in listOf(false, true)) {
                for ((reading, pair) in cases) {
                    val top = queryCandidates(
                        input = reading,
                        n = 20,
                        bunsetsu = bunsetsu,
                        omission = true,
                        flick = false,
                        session = session,
                    ).take(8).map { it.string }
                    if (top.firstOrNull() != pair.first) {
                        failures.add("bunsetsu=$bunsetsu reading=$reading rank1=$top expected=${pair.first}")
                    } else if (pair.second !in top.take(3)) {
                        failures.add("bunsetsu=$bunsetsu reading=$reading missingKanji=${pair.second} in top3=$top")
                    }
                }
            }
        } finally {
            session.close()
        }
        assertTrue("Numeral+counter regressions:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun initialParticleAndPredicateKeepTheirLeadAcrossSegmentationModesAndRetyping() {
        for (bunsetsu in listOf(false, true)) {
            for (n in listOf(4, 20)) {
                KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                    for (reading in listOf("は", "はま", "はまて", "はま", "はまて")) {
                        val candidates = queryCandidates(reading, n = n, bunsetsu = bunsetsu, session = session)
                        if (reading != "はまて") continue
                        val surfaces = candidates.map { it.string }
                        val detail = "bunsetsu=$bunsetsu n=$n $surfaces"
                        assertEquals(detail, "は待て", surfaces.first())
                        assertEquals(detail, ConversionCorrection.NONE, candidates.first().correctionMask)
                        assertTrue(detail, "浜手" in surfaces)
                    }
                }
            }
        }
    }

    @Test
    fun particleSplitsDoNotDisplaceIntactPredicatesOrAdverbs() {
        val examples = mapOf(
            "からかうのはいい" to "からかうのはいい",
            "にぎれって" to "握れって",
            "でなおせ" to "出直せ",
            "でやすいです" to "出やすいです",
            "かみにくいのです" to "噛みにくいのです",
            "とかくふしぜんな" to "とかく不自然な",
            "かいたいんだ" to "買いたいんだ",
        )
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for ((reading, expected) in examples) {
                    for (input in listOf(reading, reading.dropLast(1), reading)) {
                        val candidates = queryCandidates(input, n = 20, bunsetsu = bunsetsu, session = session)
                        if (input != reading) continue
                        val detail = "bunsetsu=$bunsetsu $reading " + candidates.map { it.commitText }
                        assertEquals(detail, expected, candidates.first().commitText)
                        assertEquals(0, candidates.first().initialParticleDiscount)
                    }
                }
            }
        }
    }

    @Test
    fun aCaseParticleCannotReplaceTheStartOfAnIntactKanjiVerbWithoutContext() {
        val cases = listOf(
            Triple("でそろいます", "出揃います", "で揃います"),
            Triple("でむかえの", "出迎えの", "で迎えの"),
        )
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for ((input, expected, split) in cases) {
                    val shown = queryCandidates(input, n = 20, bunsetsu = bunsetsu, session = session)
                        .filter { it.effectiveLength == input.length }
                    val detail = "bunsetsu=$bunsetsu $input " + shown.map { it.commitText to it.leftId }
                    assertTrue(detail, shown.first().commitText.startsWith(expected))
                    val pos = checkNotNull(engine.posClassTableForCurrentDictionary())
                    for (alternative in shown.filter { it.commitText.startsWith(split) }) {
                        // An initial conjunction can have the same spelling as a particle.
                        val flags = pos.flagsFor(checkNotNull(alternative.leftId).toInt())
                        assertEquals(detail, 0L, flags and PosClassFlags.PARTICLE)
                        assertTrue(detail, bunsetsu && (flags and PosClassFlags.CONJUNCTION) != 0L)
                    }
                }
            }
        }
    }

    @Test
    fun dictionaryVerbAndPostpositionWithPurchaseVerbRemainSelectable() {
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for (q in listOf("からかう", "からかうのはいい", "みせからかう")) {
                    val shown = queryCandidates(q, n = 20, bunsetsu = bunsetsu, session = session)
                        .filter { it.effectiveLength == q.length }.map { it.commitText }
                    val detail = "bunsetsu=$bunsetsu $q $shown"
                    if (q == "みせからかう") {
                        assertTrue(detail, "店から買う" in shown)
                    } else {
                        val suffix = q.removePrefix("からかう")
                        assertTrue(detail, "からかう" + suffix in shown)
                        assertTrue(detail, "から買う" + suffix in shown)
                    }
                }
            }
        }
    }

    @Test
    fun intactVerbSpellingsPrecedeCompetingInitialCaseParticleSplitsAcrossBunsetsu() {
        val cases = listOf(
            Triple("からかっちゃはなしができねえ", "からかっちゃ話が出来ねえ", "から買っちゃ話ができねえ"),
            Triple("からかいはじめた", "からかいはじめた", "から買い始めた"),
        )
        val pos = checkNotNull(engine.posClassTableForCurrentDictionary())
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for ((input, intactAlternative, particleSplit) in cases) {
                    val shown = queryCandidates(input, n = 20, bunsetsu = bunsetsu, session = session)
                        .filter { it.effectiveLength == input.length }
                    val detail = "bunsetsu=$bunsetsu $input " + shown.map { it.commitText to it.leftId }
                    val firstFlags = pos.flagsFor(checkNotNull(shown.first().leftId).toInt())
                    val intactIndex = shown.indexOfFirst { it.commitText == intactAlternative }
                    val splitIndex = shown.indexOfFirst { it.commitText == particleSplit }
                    assertTrue(detail, (firstFlags and PosClassFlags.VERB_INDEPENDENT) != 0L)
                    assertTrue(detail, intactIndex > 0)
                    assertTrue(detail, splitIndex > intactIndex)
                    val intactFlags = pos.flagsFor(checkNotNull(shown[intactIndex].leftId).toInt())
                    val splitFlags = pos.flagsFor(checkNotNull(shown[splitIndex].leftId).toInt())
                    assertTrue(detail, (intactFlags and PosClassFlags.VERB_INDEPENDENT) != 0L)
                    assertTrue(detail, (splitFlags and PosClassFlags.CASE_PARTICLE) != 0L)
                }
            }
        }
    }

    @Test
    fun aNonCaseParticleDoesNotDisplaceAnIntactVerbDuringRetyping() {
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for (reading in listOf("も", "もう", "もうけ", "もうける", "もうけ", "もうける")) {
                    val candidates = queryCandidates(reading, n = 20, bunsetsu = bunsetsu, session = session)
                    if (reading == "もうける") {
                        assertEquals("設ける", candidates.first().commitText)
                        assertEquals(0, candidates.first().initialParticleDiscount)
                    }
                }
            }
        }
    }

    @Test
    fun aBindingParticleAndImperativeDoNotSplitAnIntactInitialWord() {
        val input = "もうなれと"
        for (bunsetsu in listOf(false, true)) {
            for (n in listOf(4, 20)) {
                KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                    for (reading in listOf(input, input.dropLast(1), input)) {
                        val candidates = queryCandidates(
                            reading, n = n, bunsetsu = bunsetsu, session = session, omission = true, flick = true,
                        )
                        if (reading != input) continue
                        val detail = "bunsetsu=$bunsetsu n=$n " + candidates.map { it.commitText }
                        assertTrue(detail, candidates.first().commitText.startsWith("もう"))
                        assertEquals(detail, 0, candidates.first().initialParticleDiscount)
                        assertTrue(detail, candidates.any { it.commitText == "もう慣れと" })
                    }
                }
            }
        }
    }

    @Test
    fun initialAdjectiveDiscountTracksTheEndOfInputDuringRetyping() {
        for (bunsetsu in listOf(false, true)) {
            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                for (reading in listOf("はいい", "はいいち", "はいい", "はいいち")) {
                    val candidates = queryCandidates(reading, n = 20, bunsetsu = bunsetsu, session = session)
                    val detail = "bunsetsu=$bunsetsu $reading " + candidates.map { it.commitText }
                    if (reading == "はいい") {
                        assertEquals(detail, "は良い", candidates.first().commitText)
                        assertTrue(detail, candidates.first().initialParticleDiscount > 0)
                    } else {
                        assertTrue(detail, candidates.none { it.initialParticleDiscount > 0 })
                        assertTrue(detail, candidates.any { it.commitText == "はい位置" })
                    }
                }
            }
        }
    }

    @Test
    fun initialCaseParticleAndAdjectiveKeepTheirLeadAndTheHomophoneRemainsSelectable() {
        for (bunsetsu in listOf(false, true)) {
            for (n in listOf(4, 20)) {
                KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                    for (reading in listOf("が", "がよ", "がよい", "がよ", "がよい")) {
                        val candidates = queryCandidates(reading, n = n, bunsetsu = bunsetsu, session = session)
                        if (reading != "がよい") continue
                        val detail = "bunsetsu=$bunsetsu n=$n " + candidates.map { it.string }
                        assertEquals(detail, "が良い", candidates.first().commitText)
                        assertEquals(detail, ConversionCorrection.NONE, candidates.first().correctionMask)
                        assertTrue(detail, candidates.any {
                            it.string == "通い" && it.commitText == it.string && it.effectiveLength == reading.length
                        })
                    }
                }
            }
        }
    }

    @Test
    fun corpusDim8_generalizedContextMidTypingPrefixAndArabicSuffix() {
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            // 1. Mid-sentence left context allows particle/auxiliary continuation without polluting BOS=false.
            val midConst = queryCandidates("たけんぽうかいせいをただちに", n = 20, bunsetsu = true, session = session, hasLeftContext = true).map { it.string }
            assertTrue("Expected た憲法改正を直ちに with hasLeftContext=true: $midConst", "た憲法改正を直ちに" in midConst)
            val midParticle = queryCandidates("をみました", n = 20, bunsetsu = true, session = session, hasLeftContext = true).map { it.string }
            assertTrue("Expected を見ました with hasLeftContext=true: $midParticle", "を見ました" in midParticle)
            val bosTime = queryCandidates("にじかん", n = 20, bunsetsu = true, session = session, hasLeftContext = false).map { it.string }
            assertEquals("BOS=false にじかん Rank #1", "2時間", bosTime.first())
            assertFalse("BOS=false にじかん must not admit に時間: $bosTime", "に時間" in bosTime.take(5))

            // 2. Mid-typing unfinished predicate stem (`len>=2`, `input>=6`, non-FUNC Top-1).
            val unfinishedStem = queryCandidates("ゆくゆくはせいかいしんしゅつをもくろん", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue(
                "Expected unfinished predicate stem ending with を目論ん: $unfinishedStem",
                unfinishedStem.any { it.endsWith("を目論ん") && ("政界進出" in it || "正解進出" in it) },
            )

            // 3. NOUN_PREFIX + punctuation/bracket (e.g. 新・日本史, 超・入門, ド・ロ神父).
            val shinNihon = queryCandidates("しん・にほんし", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue("Expected 新・日本史: $shinNihon", "新・日本史" in shinNihon)
            val choNyumon = queryCandidates("ちょう・にゅうもん", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue("Expected 超・入門: $choNyumon", "超・入門" in choNyumon)
            val doro = queryCandidates("ど・ろしんぷはおおうらてんしゅどうで「", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue("Expected ド・ロ神父は大浦天主堂で「: $doro", "ド・ロ神父は大浦天主堂で「" in doro)

            // 4. NUMBER_ARABIC + general/region NOUN_SUFFIX (1駅, 3勝).
            val ichiEki = queryCandidates("いちえきいく", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue("Expected 1駅行く or 一駅行く: $ichiEki", "1駅行く" in ichiEki || "一駅行く" in ichiEki)
            val sanSho = queryCandidates("さんしょう", n = 20, bunsetsu = true, session = session).map { it.string }
            assertTrue("Expected 3勝 or 三勝: $sanSho", "3勝" in sanSho || "三勝" in sanSho)

            // 5. Precision guard: existing clean phrases remain clean.
            val ryoiki = queryCandidates("りょういきです", n = 20, bunsetsu = true, session = session).map { it.string }
            assertEquals("りょういきです Rank #1", "領域です", ryoiki.first())
            val yotei = queryCandidates("よていです", n = 20, bunsetsu = true, session = session).map { it.string }
            assertEquals("よていです Rank #1", "予定です", yotei.first())
        } finally {
            session.close()
        }
    }

    private class InMemoryUserWordDao(
        initialWords: List<UserWord> = emptyList(),
    ) : UserWordDao {
        private val entries = ArrayList(initialWords)
        private val liveData = MutableLiveData<List<UserWord>>(entries.toList())
        override suspend fun editEntry(entry: UserWord): Int = 0
        override suspend fun insertStrict(entry: UserWord) { entries.add(entry) }
        override fun getAll(): LiveData<List<UserWord>> = liveData
        override suspend fun getAllSuspend(): List<UserWord> = entries.toList()
        override fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> = liveData
        override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> = emptyList()
        override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> = entries.filter { it.reading == reading }
        override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
        override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> =
            entries.filter { inputStr.startsWith(it.reading) }.sortedByDescending { it.reading.length }
        override suspend fun insert(userWord: UserWord) { entries.add(userWord) }
        override suspend fun insertAll(words: List<UserWord>) { entries.addAll(words) }
        override suspend fun update(userWord: UserWord) = Unit
        override suspend fun delete(id: Int) = Unit
        override suspend fun deleteAll() { entries.clear() }
    }

    companion object {
        private lateinit var engine: KanaKanjiEngine
        private lateinit var posClassTable: PosClassTable
        private lateinit var emptyUserDict: UserDictionaryRepository

        private fun initSharedEngine() {
            if (::engine.isInitialized) return
            val context = ApplicationProvider.getApplicationContext<Context>()
            val assetsDir = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
            posClassTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
                PosClassTableReader().read(it)
            }
            val kds2File = listOf(
                File("build/generated/bundledDictionary/assets/system/system.compact.kdict"),
                File("app/build/generated/bundledDictionary/assets/system/system.compact.kdict"),
            ).firstOrNull { it.isFile }
            val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
            val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            val prodMatrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
            val sysOverride = if (kds2File != null && ConverterNativeBridge.isAvailable) {
                val compact = FileInputStream(kds2File).channel.use { ch ->
                    CompactSystemDictionaryReader.read(ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size()))
                }
                val sys = compact.get(CompactDictionaryKind.SYSTEM)
                ConverterNativeBridge.registerBundledSystemMmapOpener(sys.yomiTrie) {
                    ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(kds2File.absolutePath)
                }
                sys
            } else {
                null
            }
            engine = TestEngineFactory.create(
                connectionMatrix = prodMatrix,
                systemOverride = sysOverride,
                posClassTable = posClassTable,
            )
            emptyUserDict = UserDictionaryRepository(InMemoryUserWordDao()).also {
                runBlocking { it.warmConversionSnapshot() }
            }
        }
    }
}
