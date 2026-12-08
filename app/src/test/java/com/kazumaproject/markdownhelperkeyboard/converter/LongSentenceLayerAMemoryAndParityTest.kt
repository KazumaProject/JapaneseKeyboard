package com.kazumaproject.markdownhelperkeyboard.converter

import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LongSentenceLayerAMemoryAndParityTest {

    private fun usedHeapBytes(): Long {
        repeat(3) {
            System.gc()
            Thread.sleep(40)
        }
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun List<Candidate>.signature(): List<String> =
        map { "${it.string}|${it.score}|${it.type}|${it.yomi.orEmpty()}" }

    @Test
    fun incrementalTypingMatchesFreshConversionExactlyAcrossLongSentencesAndCompactsDeadFrontiers() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDict = Mockito.mock(UserDictionaryRepository::class.java, Mockito.withSettings().stubOnly())
        whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDict.exactMatchesForConversion(any())).thenReturn(emptyList())
        val predCfg = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val base300 =
            "きのうともだちとえきまえのあたらしいかふぇであっておひるごはんをたべながららいげつのりょこうのけいかくをはなしました" +
                "そのあとしょうてんがいをあるいておみやげをえらんでからでんしゃにのっていえにかえりました" +
                "よるはあしたのしごとのじゅんびをしてからゆっくりおふろにはいってねました" +
                "きょうはあさからはれていてとてもきもちがよかったのでこうえんをさんぽしてあたらしいほんをよみました" +
                "らいしゅうはかぞくみんなでうみのちかくのりょかんにとまっておいしいりょうりをたべるよていなのでいまからたのしみです" +
                "てんきよほうではしゅうまつもはれるそうなのでしゃしんをたくさんとっておもいでをつくりたいとおもいます" +
                "そのあとかえりにえきまえでみんなでおみやげをかいたいとおもいます"

        val parityCases = listOf(
            "きょうはいいてんきですね",
            base300.substring(0, 50),
            base300.substring(0, 100),
            base300.substring(0, 200),
        )

        for (sentence in parityCases) {
            val fresh = engine.getCandidates(
                input = sentence,
                n = 8,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                incrementalSessionState = null,
                predictionConfig = predCfg,
            )

            val session = engine.createIncrementalSessionState()
            var incremental: List<Candidate> = emptyList()
            for (i in 1..sentence.length) {
                incremental = engine.getCandidates(
                    input = sentence.substring(0, i),
                    n = 8,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = session,
                    predictionConfig = predCfg,
                )
            }

            assertEquals(
                "Incremental vs fresh candidates diverged for len=${sentence.length}",
                fresh.signature(),
                incremental.signature(),
            )

            // Verify exhausted typo frontiers do not retain dead acceptedPenalties / results maps
            val cachedGraph = session.graphState.cachedGraph
            if (cachedGraph != null && sentence.length >= 50) {
                var exhaustedCount = 0
                for ((_, progress) in cachedGraph.systemTypoProgress) {
                    assertTrue("Cached TypoSearchProgress must not retain consumed results", progress.results.isEmpty())
                    if (progress.terminalStates.isEmpty()) {
                        exhaustedCount++
                        assertTrue(
                            "Exhausted TypoSearchProgress must not retain acceptedPenalties",
                            progress.acceptedPenalties.isEmpty(),
                        )
                        assertTrue(
                            "Exhausted TypoSearchProgress should reuse EMPTY singleton",
                            progress === LOUDSWithTermId.TypoSearchProgress.EMPTY,
                        )
                    }
                }
                assertTrue("Expected exhausted typo frontiers for len=${sentence.length}", exhaustedCount > 0)
            }

            session.reset()
        }

        // Measure incremental typing latency & retained session heap at 100 / 200 / 300 chars
        for (len in intArrayOf(100, 200, 300)) {
            val text = base300.substring(0, len)
            val heapBefore = usedHeapBytes()
            val session = engine.createIncrementalSessionState()
            val times = DoubleArray(len)
            for (i in 1..len) {
                val t0 = System.nanoTime()
                engine.getCandidates(
                    input = text.substring(0, i),
                    n = 8,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = session,
                    predictionConfig = predCfg,
                )
                times[i - 1] = (System.nanoTime() - t0) / 1e6
            }
            val heapHeld = usedHeapBytes()
            session.reset()
            val heapAfterReset = usedHeapBytes()
            val sorted = times.sorted()
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
            println(
                String.format(
                    Locale.US,
                    "PR1_BENCH len=%d lastKeyMs=%.2f avgKeyMs=%.2f p95KeyMs=%.2f totalMs=%.1f heldHeapDeltaMB=%+.2f afterResetDeltaMB=%+.2f",
                    len,
                    times.last(),
                    times.average(),
                    p95,
                    times.sum(),
                    (heapHeld - heapBefore) / (1024.0 * 1024.0),
                    (heapAfterReset - heapBefore) / (1024.0 * 1024.0),
                ),
            )
        }
    }
}
