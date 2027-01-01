package com.kazumaproject.markdownhelperkeyboard.converter.graph

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JapaneseNumeralNodeInjectorTest {

    @Test
    fun prefilterAndLookaheadHelpersBehaveCorrectly() {
        assertFalse(JapaneseNumeralNodeInjector.mayHaveNumeralHint("あ"))
        assertFalse(JapaneseNumeralNodeInjector.mayHaveNumeralHint("いちじ"))
        assertFalse(JapaneseNumeralNodeInjector.mayHaveNumeralHint("きょうはいいてんき"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("さんじゅうはちど"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("にじゅっかい"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("さんびゃくてん"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("にせんごねん"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("にまんごせん"))
        assertTrue(JapaneseNumeralNodeInjector.mayHaveNumeralHint("いちおく"))

        assertTrue(JapaneseNumeralNodeInjector.affectsReusablePrefix("にじゅっ", "にじゅっかい", 4))
        assertTrue(JapaneseNumeralNodeInjector.affectsReusablePrefix("にじゅうよね", "にじゅうよねん", 6))
        assertTrue(JapaneseNumeralNodeInjector.affectsReusablePrefix("せんきゅうひゃくきゅう", "せんきゅうひゃくきゅうじゅうよねん", 11))
        assertTrue(JapaneseNumeralNodeInjector.affectsReusablePrefix("せんきゅうひゃくきゅうじゅうよねん", "せんきゅうひゃくきゅうじゅうよね", 16))
        assertFalse(JapaneseNumeralNodeInjector.affectsReusablePrefix("さんじゅうはちどです", "さんじゅうはちどでした", 10))
        assertFalse(JapaneseNumeralNodeInjector.affectsReusablePrefix("きょうはいいてんき", "きょうはいいてんきです", 9))
    }

    @Test
    fun injectsCompoundNumeralsWithoutPollutingHomophones() {
        fun injected(input: String): List<Pair<String, String>> {
            val graph = LinkedHashMap<Int, MutableList<com.kazumaproject.graph.Node>>()
            JapaneseNumeralNodeInjector.inject(input, reusablePrefixLength = 0, graph = graph) { 0 }
            return graph.values.flatten().map { it.yomiUsed to it.tango }
        }

        assertTrue(injected("さんじゅうはちど").contains("さんじゅうはち" to "三十八"))
        assertTrue(injected("ろくじゅうよんびっと").contains("ろくじゅうよん" to "六十四"))
        assertTrue(injected("じゅうごにち").contains("じゅうご" to "十五"))
        assertTrue(injected("じゅうきゅうけん").contains("じゅうきゅう" to "十九"))
        assertTrue(injected("じゅうはちき").contains("じゅうはち" to "十八"))
        assertTrue(injected("さんびゃくてん").contains("さんびゃく" to "三百"))
        assertTrue(injected("せんきゅうひゃくきゅうじゅういちねん").contains("せんきゅうひゃくきゅうじゅういち" to "千九百九十一"))
        assertTrue(injected("せんきゅうひゃくななじゅうにねん").contains("せんきゅうひゃくななじゅうに" to "千九百七十二"))
        assertTrue(injected("にせんごねんくがつにじゅうろくにち").contains("にせんご" to "二千五"))
        assertTrue(injected("にせんごねんくがつにじゅうろくにち").contains("にじゅうろく" to "二十六"))
        assertTrue(injected("にじゅっかい").contains("にじゅっ" to "二十"))
        assertTrue(injected("じゅうはっさい").contains("じゅうはっ" to "十八"))
        assertTrue(injected("ひゃくいってん").contains("ひゃくいっ" to "百一"))
        assertTrue(injected("せんきゅうひゃくきゅうじゅうよねん").contains("せんきゅうひゃくきゅうじゅうよ" to "千九百九十四"))
        assertTrue(injected("にまんごせんえん").contains("にまんごせん" to "二万五千"))
        assertTrue(injected("さんじゅうまん").contains("さんじゅうまん" to "三十万"))
        assertTrue(injected("いちおくごせんまん").contains("いちおくごせんまん" to "一億五千万"))

        // Guard `く`/`し`/`しち` immediately before `がつ` (must not fuse `2000` + `9月` into `2009`).
        assertFalse(injected("にせんくがつ").any { it.second == "二千九" })
        assertFalse(injected("にせんしがつ").any { it.second == "二千四" })

        // Do not emit bare `十`/`百`/`千` or invalid `じゅうぶん`.
        assertTrue(injected("じゅうぶん").isEmpty())
        assertTrue(injected("せんたくする").isEmpty())
        assertTrue(injected("ぜんぶ").isEmpty())
    }

    @Test
    fun realKds2EndToEndGeneratesCompoundNumeralsAndProtectsHomophones() = runBlocking {
        val engine = TestEngineFactory.create()
        val userRepo = Mockito.mock(UserDictionaryRepository::class.java)
        val config = PredictionConfig()

        suspend fun topSurfaces(reading: String, n: Int = 12): List<String> =
            engine.getCandidates(
                input = reading,
                n = n,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = config,
            ).map { it.string }

        val expectedInTop = listOf(
            "さんじゅうはちど" to listOf("38度", "三十八度"),
            "ろくじゅうよんびっと" to listOf("64ビット", "六十四ビット"),
            "じゅうごにち" to listOf("15日", "十五日"),
            "じゅうさんさい" to listOf("13歳", "十三歳"),
            "じゅうきゅうけん" to listOf("19件", "十九件"),
            "じゅうはちき" to listOf("18基", "十八基"),
            "さんびゃくてん" to listOf("300点", "三百点"),
            "せんきゅうひゃくきゅうじゅういちねん" to listOf("1991年", "千九百九十一年"),
            "せんきゅうひゃくななじゅうにねん" to listOf("1972年", "千九百七十二年"),
            "にせんごねんくがつにじゅうろくにち" to listOf("2005年9月26日", "二千五年九月二十六日"),
            "にじゅっかい" to listOf("20回", "二十回"),
            "じゅうはっさい" to listOf("18歳", "十八歳"),
            "ひゃくいってん" to listOf("101点", "百一点"),
            "せんきゅうひゃくきゅうじゅうよねん" to listOf("1994年", "千九百九十四年"),
            "にじゅうさんしゅうかんまえ" to listOf("23週間前", "二十三週間前"),
        )
        val failures = mutableListOf<String>()
        for ((reading, acceptable) in expectedInTop) {
            val cands = topSurfaces(reading)
            println("[NUMERAL] $reading => ${cands.take(5)}")
            if (cands.none { it in acceptable }) {
                failures.add("$reading missing any of $acceptable in top-12: $cands")
            }
        }

        val safetyTop1 = listOf(
            "じゅうぶん" to "十分",
            "じゅうし" to "重視",
            "にじゅう" to "二重",
            "さんじゅうの" to "三重の",
            "ひとり" to "一人",
            "ふたり" to "二人",
            "いちにち" to "一日",
            "いちじ" to "一時",
            "はたち" to "二十歳",
            "せんたく" to "選択",
            "ちば" to "千葉",
        )
        for ((reading, expected) in safetyTop1) {
            val cands = topSurfaces(reading)
            println("[SAFETY] $reading => ${cands.take(5)}")
            if (cands.firstOrNull() != expected) {
                failures.add("Safety regression for $reading: got ${cands.take(5)}, expected $expected at #1")
            }
        }
        val ohako = topSurfaces("おはこ")
        println("[SAFETY] おはこ => ${ohako.take(5)}")
        if (ohako.any { it.contains("18番") }) {
            failures.add("Safety regression for おはこ: must not rewrite 十八番 to 18番: $ohako")
        }

        assertTrue("Numeral injector check failed:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun exactMinutesSurviveAnOmissionMatchWithTheSameKanji() = runBlocking {
        val engine = TestEngineFactory.create()
        val repo = UserDictionaryRepository(EmptyUserWordDao()).also { it.warmConversionSnapshot() }
        val request = KanaKanjiQueryRequest(
            input = "じゅうにふんご",
            mode = CandidateQueryMode.NO_TAB_DEFAULT,
            bunsetsuSeparation = false,
            n = 20,
            userDictionaryRepository = repo,
            learnRepository = null,
            learningStrength = LearningStrength.OFF,
            omissionSearchEnabled = true,
            typoCorrectionJapaneseFlickEnabled = false,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 20,
            collectCandidateSegments = true,
        )
        val previous = ConverterNativeBridge.forceKotlinFallbackForTest
        try {
            for (forceKotlin in listOf(false, true)) {
                ConverterNativeBridge.forceKotlinFallbackForTest = forceKotlin
                if (!forceKotlin && !ConverterNativeBridge.isAvailable) continue
                KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                    for (step in listOf("じゅうにふ", "じゅうにふｎ", "じゅうにふんｇ")) {
                        session.query(request.copy(input = step))
                    }
                    val result = session.query(request)
                    if (!forceKotlin) assertTrue(session.lastResidentExactHit())
                    val first = result.candidates.first()
                    assertEquals("12分後", first.string)
                    assertEquals("12分後", first.commitText)
                    assertEquals(request.input, first.yomi)
                    assertEquals(0, first.correctionMask)
                    val segments = result.candidateSegmentsByString.getValue(first.string)
                    assertEquals("12分後", segments.joinToString("") { it.output })
                    assertEquals("12分", session.query(request.copy(input = "じゅうにふん")).candidates.first().string)
                    assertEquals("十二分", session.query(request.copy(input = "じゅうにぶん")).candidates.first().string)
                }
            }
        } finally {
            ConverterNativeBridge.forceKotlinFallbackForTest = previous
        }
    }

    @Test
    fun incrementalTypingMatchesFreshConversionAcrossAssimilatedNumerals() = runBlocking {
        val engine = TestEngineFactory.create()
        val config = PredictionConfig()
        val testWords = listOf(
            "にじゅっかい",
            "じゅうはっさい",
            "せんきゅうひゃくきゅうじゅうよねん",
            "さんじゅうはちど",
            "にせんごねんくがつにじゅうろくにち",
        )

        suspend fun verifyBackend(label: String, userRepo: UserDictionaryRepository, forceKotlin: Boolean) {
            val prevForce = ConverterNativeBridge.forceKotlinFallbackForTest
            ConverterNativeBridge.forceKotlinFallbackForTest = forceKotlin
            try {
                suspend fun queryWith(targetSession: KanaKanjiConversionSession, input: String): List<String> =
                    targetSession.query(
                        KanaKanjiQueryRequest(
                            input = input,
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = false,
                            n = 12,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userRepo,
                            learnRepository = null,
                            omissionSearchEnabled = true,
                            typoCorrectionJapaneseFlickEnabled = false,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 2500,
                            omissionSearchOffsetScore = 2000,
                            beamWidth = 20,
                            predictionConfig = config,
                        )
                    ).candidates.map { it.string }

                for (word in testWords) {
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    try {
                        var lastIncremental: List<String> = emptyList()
                        for (len in 1..word.length) {
                            lastIncremental = queryWith(session, word.substring(0, len))
                        }
                        val freshSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                        val fresh = try {
                            queryWith(freshSession, word)
                        } finally {
                            freshSession.close()
                        }
                        assertEquals("[$label] Incremental vs fresh mismatch for '$word'", fresh, lastIncremental)

                        if (word.length > 3) {
                            for (len in (word.length - 1) downTo 3) {
                                val prefix = word.substring(0, len)
                                val incBack = queryWith(session, prefix)
                                val fs = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                                val freshBack = try {
                                    queryWith(fs, prefix)
                                } finally {
                                    fs.close()
                                }
                                assertEquals("[$label] Backspace incremental vs fresh mismatch for '$prefix' (from '$word')", freshBack, incBack)
                            }
                        }
                    } finally {
                        session.close()
                    }
                }
            } finally {
                ConverterNativeBridge.forceKotlinFallbackForTest = prevForce
            }
        }

        // 1. Kotlin GraphBuilder fallback path
        verifyBackend("Kotlin", Mockito.mock(UserDictionaryRepository::class.java), forceKotlin = true)
        // 2. Native resident session path (when host libconverter_native is available)
        if (ConverterNativeBridge.isAvailable) {
            val warmedEmptyRepo = UserDictionaryRepository(EmptyUserWordDao()).also { it.warmConversionSnapshot() }
            verifyBackend("NativeResident", warmedEmptyRepo, forceKotlin = false)
        }
    }

    private class EmptyUserWordDao : UserWordDao {
        private val liveData = MutableLiveData<List<UserWord>>(emptyList())
        override suspend fun editEntry(entry: UserWord): Int = 0
        override suspend fun insertStrict(entry: UserWord) = Unit
        override fun getAll(): LiveData<List<UserWord>> = liveData
        override suspend fun getAllSuspend(): List<UserWord> = emptyList()
        override fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> = liveData
        override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> = emptyList()
        override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> = emptyList()
        override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean = false
        override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> = emptyList()
        override suspend fun insert(userWord: UserWord) = Unit
        override suspend fun insertAll(words: List<UserWord>) = Unit
        override suspend fun update(userWord: UserWord) = Unit
        override suspend fun delete(id: Int) = Unit
        override suspend fun deleteAll() = Unit
    }
}
