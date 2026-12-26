package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.candidate_order.database.CandidateOrderOverrideEntity
import com.kazumaproject.markdownhelperkeyboard.candidate_order.model.CandidateOrderScope
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger
import com.kazumaproject.markdownhelperkeyboard.joint_ime.JointCandidatePoolBuilder
import com.kazumaproject.markdownhelperkeyboard.joint_ime.ProseBayesianCandidateReranker
import com.kazumaproject.markdownhelperkeyboard.joint_ime.ProseLmScorer
import com.kazumaproject.markdownhelperkeyboard.joint_ime.ProseScoreResult
import com.kazumaproject.markdownhelperkeyboard.repository.CandidateOrderOverrideSorter
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExactInputCandidatePromotionProductionTest {

    @Test
    fun preservesStandaloneKanaBeforeSentencePunctuation() = runBlocking {
        val repository = mock<UserDictionaryRepository>()
        whenever(repository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        val request = KanaKanjiQueryRequest(
            input = "しろ", mode = CandidateQueryMode.NO_TAB_DEFAULT, bunsetsuSeparation = false, n = 4,
            userDictionaryRepository = repository, learnRepository = null,
            omissionSearchEnabled = true, typoCorrectionJapaneseFlickEnabled = true,
            typoCorrectionQwertyEnglishEnabled = false, typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900, beamWidth = 20,
        )
        val modes = listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.PREDICTION, CandidateQueryMode.CONVERSION)
        SystemNgramRuntime.initialize(ApplicationProvider.getApplicationContext(), true)
        try {
            val engine = TestEngineFactory.create(systemNgramDictionaryProvider = SystemNgramRuntime::current)
            for (backend in ConversionBackend.entries) {
                KanaKanjiConversionSession(engine, backend).use { session ->
                    for (mode in modes) for (bunsetsu in listOf(false, true)) {
                        for (suffix in listOf("", "！", "？", "！？", "!", "?", "。")) {
                            val input = "しろ$suffix"
                            val result = session.query(request.copy(input = input, mode = mode, bunsetsuSeparation = bunsetsu))
                            val merged = CandidateDisplayMerger.merge(result.candidates)
                            val display = ExactInputCandidatePromotionPolicy.promote(input, merged)
                            assertEquals("$backend $mode bunsetsu=$bunsetsu $input", input, display.first().commitText)
                            assertEquals(merged.filter { it.string != input }, display.drop(1))
                            assertTrue(display.any { it.string == "白$suffix" })
                        }
                    }
                    val compound = CandidateDisplayMerger.merge(session.query(request.copy(input = "しろい！")).candidates)
                    assertSame(compound, ExactInputCandidatePromotionPolicy.promote("しろい！", compound))
                }
            }
        } finally {
            SystemNgramRuntime.resetForTesting()
        }
    }

    @Test
    fun punctuatedStandalonePriorityRespectsPersonalCandidatesAndDictionarySetting() {
        val learned = Candidate("城？", CANDIDATE_TYPE_LEARNED_DICTIONARY, 3u, score = 100)
        val kanji = Candidate("白？", CANDIDATE_TYPE_CONVERSION, 3u, score = 200)
        val literal = Candidate("しろ？", CANDIDATE_TYPE_KANA_LITERAL, 3u, score = 300)
        val candidates = listOf(learned, kanji, literal)
        SystemNgramRuntime.initialize(ApplicationProvider.getApplicationContext(), true)
        try {
            val display = ExactInputCandidatePromotionPolicy.promote("しろ？", candidates)
            assertEquals(listOf(learned, literal, kanji), display)
            SystemNgramRuntime.disable()
            assertSame(candidates, ExactInputCandidatePromotionPolicy.promote("しろ？", candidates))
        } finally {
            SystemNgramRuntime.resetForTesting()
        }
    }

    @Test
    fun promotesHiraganaHaiAheadOfKanjiForProductionDictionaryAcrossModes() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

        for (mode in listOf(
            CandidateQueryMode.CONVERSION,
            CandidateQueryMode.NO_TAB_DEFAULT,
            CandidateQueryMode.PREDICTION,
        )) {
            for (bunsetsu in listOf(false, true)) {
                val result = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).query(
                    KanaKanjiQueryRequest(
                        input = "はい",
                        mode = mode,
                        bunsetsuSeparation = bunsetsu,
                        n = 4,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = userDictionaryRepository,
                        learnRepository = null,
                        omissionSearchEnabled = false,
                        typoCorrectionJapaneseFlickEnabled = false,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                    ),
                )
                val merged = CandidateDisplayMerger.merge(result.candidates)
                val display = ExactInputCandidatePromotionPolicy.promote("はい", merged)

                assertTrue(
                    "mode=$mode bunsetsu=$bunsetsu missing はい in ${merged.map { it.string }}",
                    display.any { it.string == "はい" },
                )
                assertEquals(
                    "mode=$mode bunsetsu=$bunsetsu top candidate from ${merged.map { it.string }}",
                    "はい",
                    display.first().string,
                )
                assertTrue(
                    "mode=$mode bunsetsu=$bunsetsu should still retain 肺 in ${display.map { it.string }}",
                    display.any { it.string == "肺" },
                )
            }
        }
    }

    @Test
    fun finalRerankedDisplayPreservesUserDictionarySavedOrderAndRightContextForHai() = runBlocking {
        val engine = TestEngineFactory.create()

        // 1. User dictionary word "拝" for reading "はい" must remain #1 through finalization.
        val userDictRepoWithHai = mock<UserDictionaryRepository>()
        whenever(userDictRepoWithHai.commonPrefixSearchInUserDict(any())).thenReturn(
            listOf(UserWord(id = 1, word = "拝", reading = "はい", posIndex = 0, posScore = 0)),
        )
        val userDictQuery = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).query(
            KanaKanjiQueryRequest(
                input = "はい",
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 12,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDictRepoWithHai,
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
            ),
        )
        val userDictBase = ExactInputCandidatePromotionPolicy.promote(
            "はい",
            CandidateDisplayMerger.merge(userDictQuery.candidates),
        )
        assertEquals("拝", userDictBase.first().string)

        val lungPreferringScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ) = ProseScoreResult(
                scores = FloatArray(candidates.size) { index ->
                    when (candidates[index]) {
                        "肺" -> -6.50f
                        "ハイ" -> -9.80f
                        "はい" -> -10.50f
                        else -> -11.00f
                    }
                },
                elapsedMs = 4.0,
                timedOut = false,
            )
        }
        val reranker = ProseBayesianCandidateReranker(lungPreferringScorer)

        val userDictPool = JointCandidatePoolBuilder.buildPool("はい", userDictBase)
        val userDictReranked = reranker.rerank("あと、", "", "はい", candidates = userDictPool)!!
        assertEquals("拝", userDictReranked.first().string)
        val userDictFinal = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = userDictReranked,
            originalCandidates = userDictBase,
            hasRightContext = false,
        )
        assertEquals("拝", userDictFinal.first().string)

        // 2. Saved candidate order override pinning "肺" at #1 must remain #1 through finalization.
        val emptyUserDictRepo = mock<UserDictionaryRepository>()
        whenever(emptyUserDictRepo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        val baseQuery = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).query(
            KanaKanjiQueryRequest(
                input = "はい",
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 12,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = emptyUserDictRepo,
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
            ),
        )
        val promotedBase = ExactInputCandidatePromotionPolicy.promote(
            "はい",
            CandidateDisplayMerger.merge(baseQuery.candidates),
        )
        val savedOverrideBase = CandidateOrderOverrideSorter.apply(
            promotedBase,
            listOf(
                CandidateOrderOverrideEntity(
                    input = "はい",
                    scope = CandidateOrderScope.EXACT_INPUT.name,
                    candidate = "肺",
                    rank = 1,
                    createdAt = 0L,
                    updatedAt = 0L,
                ),
            ),
        )
        assertEquals("肺", savedOverrideBase.first().string)

        val savedOrderPool = JointCandidatePoolBuilder.buildPool("はい", savedOverrideBase)
        val savedOrderReranked = reranker.rerank("あと、", "", "はい", candidates = savedOrderPool)!!
        assertEquals("肺", savedOrderReranked.first().string)
        val savedOrderFinal = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = savedOrderReranked,
            originalCandidates = savedOverrideBase,
            hasRightContext = false,
        )
        assertEquals("肺", savedOrderFinal.first().string)

        // 3. Right context ("右の［はい］が痛い") strongly supporting "肺" keeps "肺" #1 through finalization.
        val rightCtxPool = JointCandidatePoolBuilder.buildPool("はい", promotedBase)
        assertTrue("Expected 肺 in rerank pool: ${rightCtxPool.map { it.surface }}", rightCtxPool.any { it.surface == "肺" })
        val rightCtxReranked = reranker.rerank("右の", "が痛い", "はい", candidates = rightCtxPool)!!
        assertEquals("肺", rightCtxReranked.first().string)
        val rightCtxFinal = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = rightCtxReranked,
            originalCandidates = promotedBase,
            hasRightContext = true,
        )
        assertEquals("肺", rightCtxFinal.first().string)

        // 4. Bigram-learned context ("床を" -> "這い") with n=8 keeps "這い" #1 even when Nazuna prefers "はい".
        val n8Query = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).query(
            KanaKanjiQueryRequest(
                input = "はい",
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 8,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = emptyUserDictRepo,
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
            ),
        )
        val n8Promoted = ExactInputCandidatePromotionPolicy.promote(
            "はい",
            CandidateDisplayMerger.merge(n8Query.candidates),
        )
        val crawlCandidate = n8Promoted.first { it.string == "這い" }
        val topScore = n8Promoted.first().score
        val bigramBonuses = mapOf("這い" to (crawlCandidate.score - topScore + 1500).coerceAtLeast(1500))
        val bigramOrdered = BigramContextReranker.rerank("はい", n8Promoted, bigramBonuses)
        assertEquals("這い", bigramOrdered.first().string)

        val haiPreferringScorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ) = ProseScoreResult(
                scores = FloatArray(candidates.size) { index ->
                    when (candidates[index]) {
                        "はい" -> -5.00f
                        "這い" -> -11.00f
                        else -> -10.00f
                    }
                },
                elapsedMs = 4.0,
                timedOut = false,
            )
        }
        val haiReranker = ProseBayesianCandidateReranker(haiPreferringScorer)
        val bigramPool = JointCandidatePoolBuilder.buildPool("はい", bigramOrdered)
        val bigramReranked = haiReranker.rerank("床を", "", "はい", candidates = bigramPool)!!
        assertEquals("はい", bigramReranked.first().string)

        val bigramFinal = JointCandidatePoolBuilder.finalizeRerankedCandidates(
            reading = "はい",
            rerankedPool = bigramReranked,
            originalCandidates = bigramOrdered,
            hasRightContext = false,
            bigramContextBonuses = bigramBonuses,
        )
        assertEquals("這い", bigramFinal.first().string)
    }
}
