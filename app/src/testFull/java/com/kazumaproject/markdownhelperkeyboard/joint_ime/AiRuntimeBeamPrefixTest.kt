package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.ai.ImeRerankerEngine.NativeScoreOutput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class AiRuntimeBeamPrefixTest {
    private val batch = listOf("機会を", "機械を", "奇怪を", "棋界を")
    private val expanded = batch.flatMap { listOf(it + "購入します", it + "購入し増す") }
    private val bridge = Bridge()

    private class Bridge : AiRuntimeProseLmScorer.NativeEngineBridge {
        var mode = ImeRerankerEngine.MODE_PROSE
        val batches = mutableListOf<List<String>>()
        val budgets = mutableListOf<Double>()
        val calls get() = batches.size
        var scoreBatch: ((List<String>) -> NativeScoreOutput)? = null
        var revision = 0L
        val valid = NativeScoreOutput(floatArrayOf(-2f, -2.5f, -3f, -3.5f), 1.0, false)
        var result: NativeScoreOutput? = valid

        // Deliberately reuse the same handle across model changes.
        override fun load(ggufPath: String, threads: Int, mode: Int, defaultStyle: String) = 1L
        override fun effectiveMode(handle: Long) = mode
        override fun unload(handle: Long) = Unit
        override fun setThreads(handle: Long, threads: Int) = Unit
        override fun setCancelRevision(handle: Long, revision: Long) { this.revision = revision }
        override fun score(
            handle: Long, leftContext: String, rightContext: String, reading: String,
            candidates: Array<String>, lengthPenalty: Float, timeoutMs: Double, style: String,
            expectedRevision: Long,
        ): NativeScoreOutput? {
            batches.add(candidates.toList())
            budgets.add(timeoutMs)
            if (revision > 0 && revision != expectedRevision) return null
            scoreBatch?.let { return it(batches.last()) }
            return result?.let { it.copy(scores = it.scores.copyOf()) }
        }
    }

    private fun withScorer(
        mode: Int = ImeRerankerEngine.MODE_PROSE,
        lengthPenalty: Float = 0f,
        test: suspend AiRuntimeProseLmScorer.() -> Unit,
    ) = runBlocking {
        bridge.mode = mode
        AiRuntimeProseLmScorer(
            nativeBridge = bridge, skipFileCheckForTest = true, lengthPenalty = lengthPenalty,
        ).use {
            assertTrue(it.load("first.gguf"))
            it.setCancelRevision(1)
            it.test()
        }
    }

    private suspend fun AiRuntimeProseLmScorer.prefix(
        reading: String = "きかいをこうにゅうしま", surfaces: List<String> = batch,
        left: String = "工場で", style: String = "standard", revision: Long = 1,
        timeoutMs: Long = 70L,
    ) = scoreBeamPrefix(left, reading, surfaces, style, timeoutMs, revision)

    private fun scoreWithBatchOffsets(timeoutCall: Int = -1) {
        bridge.scoreBatch = { surfaces ->
            // Simulate the common prefix hoisted out of each batch by native PROSE.
            val offset = (bridge.calls - 1) * 10f
            val scores = FloatArray(surfaces.size) { offset - expanded.indexOf(surfaces[it]) }
            NativeScoreOutput(scores, 1.0, bridge.calls == timeoutCall)
        }
    }

    @Test fun bundledModelPreservesRelativeScoresAndOrderingAcrossGroups() = runBlocking {
        val model = File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf")
        assumeTrue("Bundled Nazuna model unavailable", model.isFile)
        AiRuntimeProseLmScorer().use { scorer ->
            assumeTrue("Host JNI unavailable", runCatching { scorer.load(model.path) }.getOrDefault(false))
            assertTrue(scorer.isProseMode)
            val full = scorer.scoreCandidates(
                "工場で", "", "きかいをこうにゅうします", expanded, "standard", 5000L,
            )!!
            val split = scorer.scoreBeamPrefix(
                "工場で", "きかいをこうにゅうします", expanded, "standard", 5000L, 0L,
            )!!
            assertTrue(!full.timedOut && !split.timedOut)
            val a = full.scores
            val b = split.scores
            for (i in expanded.indices) {
                assertEquals(a[i] - a[0], b[i] - b[0], 0.02f)
            }
            assertEquals(expanded.indices.sortedBy { a[it] }, expanded.indices.sortedBy { b[it] })
        }
    }

    @Test fun oversizedNativeBatchKeepsScoresAttachedToTheirOriginalIndices() = runBlocking {
        val model = File("build/generated/assets/nazunaModel/full/nazuna/nazuna-xsmall-q4_k_m.gguf")
        assumeTrue("Bundled Nazuna model unavailable", model.isFile)
        // Repeat the same fixture to exceed the 60-token decode limit, with sibling
        // paths interleaved rather than adjacent in the caller's list.
        val paths = (expanded.filterIndexed { i, _ -> i % 2 == 0 } +
            expanded.filterIndexed { i, _ -> i % 2 == 1 }).map { it.repeat(6) }
        suspend fun score(input: List<String>): FloatArray = AiRuntimeProseLmScorer().use { scorer ->
            assumeTrue("Host JNI unavailable", runCatching { scorer.load(model.path) }.getOrDefault(false))
            val result = scorer.scoreCandidates("", "", "", input, "standard", 5000L)!!
            assertTrue(!result.timedOut)
            assertEquals(input.size, result.scores.size)
            result.scores
        }
        val forward = score(paths)
        assertTrue(forward.all { it.isFinite() } && forward.distinct().size > 1)
        assertArrayEquals(forward, score(paths.reversed()).reversedArray(), 0.001f)
    }

    @Test fun splitScoresShareOneBaselineAndFollowTheCallersOrder() = withScorer {
        scoreWithBatchOffsets()
        val expected = FloatArray(expanded.size) { -it.toFloat() }
        assertArrayEquals(expected, prefix(surfaces = expanded)!!.scores, 0f)
        val sorted = expanded.sorted()
        assertEquals(listOf(sorted.take(4), listOf(sorted.first()) + sorted.drop(4)), bridge.batches)
        assertTrue(bridge.budgets[0] in 1.0..70.0)
        assertTrue(bridge.budgets[1] in 1.0..bridge.budgets[0])
        val reordered = prefix(surfaces = expanded.reversed())!!
        assertArrayEquals(expected.reversedArray(), reordered.scores, 0f)
        assertEquals(2, bridge.calls)
    }

    @Test fun unlimitedGroupsStillCancelAndRetryOnlyTheInterruptedGroup() = withScorer {
        scoreWithBatchOffsets()
        val evaluate = bridge.scoreBatch!!
        bridge.scoreBatch = { surfaces ->
            // A new keystroke arrives while the second native score is in flight.
            if (bridge.calls == 2) setCancelRevision(2)
            evaluate(surfaces)
        }
        val stale = prefix(surfaces = expanded, timeoutMs = 0L)
        assertTrue(stale == null || stale.timedOut)
        assertEquals(listOf(4, 5), bridge.batches.map { it.size })
        val retried = prefix(surfaces = expanded, revision = 2, timeoutMs = 0L)!!
        assertArrayEquals(FloatArray(expanded.size) { -it.toFloat() }, retried.scores, 0f)
        assertEquals(listOf(0.0, 0.0, 0.0), bridge.budgets)
        assertEquals(bridge.batches[1], bridge.batches[2])
    }

    @Test fun interruptedSplitRetriesOnlyTheIncompleteGroup() = withScorer {
        scoreWithBatchOffsets(timeoutCall = 2)
        val interrupted = prefix(surfaces = expanded)
        assertTrue(interrupted == null || interrupted.timedOut)
        setCancelRevision(2)
        val retried = prefix(surfaces = expanded, revision = 2)!!
        assertArrayEquals(FloatArray(expanded.size) { -it.toFloat() }, retried.scores, 0f)
        assertEquals(3, bridge.calls)
        assertEquals(bridge.batches[1], bridge.batches[2])
    }

    @Test fun possibleNativeTruncationUsesOneBatch() = withScorer {
        scoreWithBatchOffsets()
        val longLeft = "これは非常に長い左文脈でありトークン上限に近づくためネイティブ側で切り詰めが発生する可能性がある文章です。"
        prefix(surfaces = expanded, left = longLeft)
        assertEquals(listOf(expanded), bridge.batches)
    }

    @Test fun nonzeroLengthPenaltyUsesOneBatch() = withScorer(lengthPenalty = 0.5f) {
        scoreWithBatchOffsets()
        prefix(surfaces = expanded)
        assertEquals(listOf(expanded), bridge.batches)
    }

    @Test fun proseReusesOnlyTheSameOrderedPrefixAndContextAcrossReadings() = withScorer {
        val mutable = batch.toMutableList()
        prefix(surfaces = mutable)!!.scores.fill(0f)
        mutable.reverse()
        setCancelRevision(2)
        val hit = prefix("きかいをこうにゅうします", revision = 2)!!
        assertEquals(0.0, hit.elapsedMs, 0.0)
        assertArrayEquals(bridge.valid.scores, hit.scores, 0f)
        hit.scores.fill(0f)
        assertArrayEquals(bridge.valid.scores, prefix(revision = 2)!!.scores, 0f)
        assertEquals(1, bridge.calls)
        prefix(surfaces = mutable, revision = 2)
        prefix(left = "", revision = 2)
        prefix(style = "none", revision = 2)
        assertEquals(4, bridge.calls)
    }

    @Test fun fimScoresTheNewReading() = withScorer(ImeRerankerEngine.MODE_FIM) {
        prefix()
        prefix("きかいをこうにゅうします")
        assertEquals(2, bridge.calls)
    }

    @Test fun failedIncompleteAndNonFiniteScoresAreRetried() = withScorer {
        val valid = bridge.valid
        val invalid = listOf(
            null, valid.copy(timedOut = true), valid.copy(scores = floatArrayOf()),
            valid.copy(scores = floatArrayOf(-2f, -2.5f, Float.NaN, -3.5f)),
        )
        for (result in invalid) {
            bridge.result = result
            prefix()
        }
        bridge.result = valid
        assertArrayEquals(valid.scores, prefix()!!.scores, 0f)
        assertEquals(invalid.size + 1, bridge.calls)
    }

    @Test fun staleRevisionCannotReadCachedScores() = withScorer {
        prefix()
        setCancelRevision(2)
        val stale = prefix(revision = 1)
        assertTrue(stale == null || stale.timedOut)
    }

    @Test fun reloadingClearsPrefixScoresEvenWhenNativeReusesTheHandle() = withScorer {
        prefix()
        unload()
        assertTrue(load("second.gguf"))
        prefix()
        assertTrue(load("third.gguf"))
        prefix()
        assertEquals(3, bridge.calls)
    }
}
