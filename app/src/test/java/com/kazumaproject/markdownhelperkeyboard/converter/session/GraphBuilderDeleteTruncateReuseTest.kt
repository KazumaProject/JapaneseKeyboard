package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.CancellationException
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
class GraphBuilderDeleteTruncateReuseTest {

    private fun emptyUserDict(): UserDictionaryRepository {
        val repo = mock<UserDictionaryRepository>()
        runBlocking {
            whenever(repo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            whenever(repo.exactMatchesForConversion(any())).thenReturn(emptyList())
            whenever(repo.isEmptyForConversionOrNull()).thenReturn(true)
        }
        return repo
    }

    private fun makeRequest(
        input: String,
        userDict: UserDictionaryRepository,
        omission: Boolean,
        flickTypo: Boolean,
    ) = KanaKanjiQueryRequest(
        input = input,
        mode = CandidateQueryMode.NO_TAB_DEFAULT,
        bunsetsuSeparation = true,
        n = 8,
        enabledDictionaryCategories = emptySet(),
        userDictionaryRepository = userDict,
        learnRepository = null,
        omissionSearchEnabled = omission,
        typoCorrectionJapaneseFlickEnabled = flickTypo,
        typoCorrectionQwertyEnglishEnabled = false,
        typoCorrectionOffsetScore = 3000,
        omissionSearchOffsetScore = 1900,
        beamWidth = 20,
        predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
    )

    @Test
    fun deleteTruncateReuseMatchesFreshRebuildAcrossRegimesAndReAppends() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDict = emptyUserDict()
        val legacy = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)

        val phrases = listOf(
            "にほんごへんかんのそくど",
            "きょうはいいてんきですね",
            "ごぜんくじさんじゅっぷん",
            "あああああいうえお",
            "てすとabcdeかな",
        )

        for (flickTypo in listOf(false, true)) {
            for (omission in listOf(false, true)) {
                for (phrase in phrases) {
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    session.enablePerformanceProbe()

                    // Type full phrase
                    for (len in 1..phrase.length) {
                        session.query(makeRequest(phrase.substring(0, len), userDict, omission, flickTypo))
                    }

                    // Backspace all the way down to 1 char and check bit-exact parity at every step
                    var truncateReusedCount = 0
                    var forwardDpReusedCount = 0
                    for (len in phrase.length - 1 downTo 1) {
                        val sub = phrase.substring(0, len)
                        val actual = session.query(makeRequest(sub, userDict, omission, flickTypo))
                        val snap = session.performanceSnapshot()
                        if (snap?.graphAppendReused == true) truncateReusedCount++
                        if (snap?.forwardDpReused == true) forwardDpReusedCount++

                        val expected = legacy.query(makeRequest(sub, userDict, omission, flickTypo))
                        assertEquals(
                            "Delete parity mismatch (flick=$flickTypo, omission=$omission) for [$sub]",
                            expected.candidates.map { it.string to it.score },
                            actual.candidates.map { it.string to it.score },
                        )
                    }

                    // Non-consecutive-4 Japanese phrases must actually hit truncate & forward-DP reuse!
                    if (phrase == "にほんごへんかんのそくど") {
                        assertTrue(
                            "Expected graph truncate reuse on backspace (flick=$flickTypo, omission=$omission), got $truncateReusedCount",
                            truncateReusedCount >= 5,
                        )
                        assertTrue(
                            "Expected Forward DP reuse on backspace (flick=$flickTypo, omission=$omission), got $forwardDpReusedCount",
                            forwardDpReusedCount >= 5,
                        )
                    }

                    // Re-append after delete must also preserve exact parity (omission/typo states rebuilt cleanly)
                    val retyped = phrase.substring(0, 6) + "をためす"
                    for (len in 2..retyped.length) {
                        val sub = retyped.substring(0, len)
                        val actual = session.query(makeRequest(sub, userDict, omission, flickTypo))
                        val expected = legacy.query(makeRequest(sub, userDict, omission, flickTypo))
                        assertEquals(
                            "Re-append after delete parity mismatch (flick=$flickTypo, omission=$omission) for [$sub]",
                            expected.candidates.map { it.string to it.score },
                            actual.candidates.map { it.string to it.score },
                        )
                    }

                    session.close()
                }
            }
        }
    }

    @Test
    fun cancelledTruncateDeletePreservesSessionIntegrityForNextQuery() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDict = emptyUserDict()
        val legacy = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)

        val phrase = "にほんごへんかんのそくど"
        for (len in 1..phrase.length) {
            session.query(makeRequest(phrase.substring(0, len), userDict, omission = true, flickTypo = true))
        }

        // Cancel a truncated delete right after Forward DP
        session.setAfterForwardDpForTest { throw CancellationException("simulated rapid next delete") }
        var caughtCancel = false
        try {
            session.query(makeRequest(phrase.dropLast(1), userDict, omission = true, flickTypo = true))
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        session.setAfterForwardDpForTest(null)

        // Subsequent shorter delete must still match fresh LEGACY rebuild bit-for-bit
        val target = phrase.dropLast(2)
        val actual = session.query(makeRequest(target, userDict, omission = true, flickTypo = true))
        val expected = legacy.query(makeRequest(target, userDict, omission = true, flickTypo = true))
        assertEquals(
            expected.candidates.map { it.string to it.score },
            actual.candidates.map { it.string to it.score },
        )

        // Fresh unrelated shorter graph cancelled before FindPath commits, followed by a delete:
        // stale ForwardDpCache / PenaltyCache from the earlier longer graph must NOT be reused.
        session.query(makeRequest("にほんごへんかんのそくど", userDict, omission = true, flickTypo = true))
        session.setAfterForwardDpForTest { throw CancellationException("simulated cancel on fresh graph") }
        var caughtFreshCancel = false
        try {
            session.query(makeRequest("きょうはいいてんき", userDict, omission = true, flickTypo = true))
        } catch (_: CancellationException) {
            caughtFreshCancel = true
        }
        assertTrue(caughtFreshCancel)
        session.setAfterForwardDpForTest(null)

        val truncatedFresh = "きょうはいいてん"
        val actualFresh = session.query(makeRequest(truncatedFresh, userDict, omission = true, flickTypo = true))
        val expectedFresh = legacy.query(makeRequest(truncatedFresh, userDict, omission = true, flickTypo = true))
        assertEquals(
            expectedFresh.candidates.map { it.string to it.score },
            actualFresh.candidates.map { it.string to it.score },
        )
        session.close()
    }
}
