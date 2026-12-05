package com.kazumaproject.markdownhelperkeyboard.converter.candidate

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateDisplayMerger
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
