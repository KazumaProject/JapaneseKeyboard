package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.ConverterWithTermId
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.Other
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.glide.RomajiGlideNativeEngine
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.prefix.with_term_id.PrefixTreeWithTermId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.BitSet

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NativeConversionMemoryLeakRegressionTest {

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.keepJavaCopiesForTest = false
    }

    @Test
    fun romajiGlideEngineClosePermanentlyBlocksSubsequentLoads() {
        val context = Mockito.mock(Context::class.java)
        val engine = RomajiGlideNativeEngine(appContext = context)

        engine.close()

        assertTrue(engine.isClosed)
        assertFalse(engine.ensureLoaded())
        assertFalse(engine.ensureEnglishLoaded())
        // Must never access assets after close().
        Mockito.verifyNoInteractions(context)
    }

    @Test
    fun systemDictCacheReclaimsNativeHandleViaReferenceQueueWhenKeyGcWithoutExplicitRelease() {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        // Force-reclaim any stale refs from earlier tests before capturing baseline.
        repeat(3) {
            System.gc()
            Thread.sleep(15)
            ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
        }
        val baselineLive = ConverterNativeBridge.liveSystemDictHandleCountForTest()

        val tangoTrie = buildMinimalTangoTrie()
        val tangoLbs = SuccinctBitVector(tangoTrie.LBS)
        val tokenArray = buildMinimalTokenArray()
        val tokenBv = SuccinctBitVector(tokenArray.bitvector)

        fun allocateEphemeralDict(): Long {
            val yomiTrie = buildMinimalYomiTrie()
            val yomiLbs = SuccinctBitVector(yomiTrie.LBS)
            val yomiLeaf = SuccinctBitVector(yomiTrie.isLeaf)
            return ConverterNativeBridge.getOrCreateSystemDictionaryHandle(
                yomiTrie = yomiTrie,
                tangoTrie = tangoTrie,
                tokenArray = tokenArray,
                yomiLbs = yomiLbs,
                yomiLeaf = yomiLeaf,
                tokenBv = tokenBv,
                tangoLbs = tangoLbs,
            )
        }

        val handle = allocateEphemeralDict()
        assertTrue("Expected non-zero native dictionary handle", handle != 0L)
        assertEquals(baselineLive + 1, ConverterNativeBridge.liveSystemDictHandleCountForTest())

        var reclaimed = 0
        val deadline = System.nanoTime() + 5_000_000_000L
        while (reclaimed == 0 && System.nanoTime() < deadline) {
            System.gc()
            System.runFinalization()
            Thread.sleep(25)
            reclaimed += ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
        }

        assertTrue("GC'd LOUDSWithTermId native handle must be reclaimed via ReferenceQueue", reclaimed >= 1)
        assertTrue(
            "Live handle count must not exceed baseline after GC reclamation",
            ConverterNativeBridge.liveSystemDictHandleCountForTest() <= baselineLive,
        )
        // Second drain is an idempotent no-op (no double-free).
        assertEquals(0, ConverterNativeBridge.drainExpiredSystemDictHandlesForTest())
    }

    @Test
    fun explicitReleaseRemovesTrackedRefWithoutDoubleFreeAfterGc() {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        repeat(3) {
            System.gc()
            Thread.sleep(15)
            ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
        }
        val baselineLive = ConverterNativeBridge.liveSystemDictHandleCountForTest()

        val tangoTrie = buildMinimalTangoTrie()
        val tangoLbs = SuccinctBitVector(tangoTrie.LBS)
        val tokenArray = buildMinimalTokenArray()
        val tokenBv = SuccinctBitVector(tokenArray.bitvector)

        var yomiTrie: LOUDSWithTermId? = buildMinimalYomiTrie()
        val yomiLbs = SuccinctBitVector(yomiTrie!!.LBS)
        val yomiLeaf = SuccinctBitVector(yomiTrie.isLeaf)
        val handle = ConverterNativeBridge.getOrCreateSystemDictionaryHandle(
            yomiTrie = yomiTrie,
            tangoTrie = tangoTrie,
            tokenArray = tokenArray,
            yomiLbs = yomiLbs,
            yomiLeaf = yomiLeaf,
            tokenBv = tokenBv,
            tangoLbs = tangoLbs,
        )
        assertTrue(handle != 0L)
        assertEquals(baselineLive + 1, ConverterNativeBridge.liveSystemDictHandleCountForTest())

        // Even if forceKotlinFallbackForTest is flipped on before release, handle must still be freed.
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        ConverterNativeBridge.releaseDictionaryResources(yomiTrie = yomiTrie, connectionMatrix = null)
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assertTrue(
            "Live handle count must return to or below baseline after explicit release",
            ConverterNativeBridge.liveSystemDictHandleCountForTest() <= baselineLive,
        )

        // Drop reference and force GC: drain must report 0 (already released, zero double-free).
        yomiTrie = null
        repeat(4) {
            System.gc()
            Thread.sleep(20)
        }
        assertEquals(0, ConverterNativeBridge.drainExpiredSystemDictHandlesForTest())
    }

    @Test
    fun findPathShortArrayOverloadsAndConnectionMatrixReleaseHandlesEvenWhenCancelledOrFallbackToggled() {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val matrixSize = 4
        val denseCosts = ShortArray(matrixSize * matrixSize) { 10 }

        // Direct CostTable release must still free native handle when forceKotlinFallbackForTest is true.
        val table = ConnectionMatrix.fromShortArray(denseCosts, matrixSize)
        assertTrue(table.nativeHandle != 0L)
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        table.releaseNativeHandle()
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assertTrue(table.isNativeHandleReleased)
        assertEquals(0L, table.nativeHandle)

        // Repeated calls to both ShortArray overloads (normal + cancelled) must succeed cleanly
        // without leaking temporary ShortArrayCostTable native handles.
        val findPath = FindPath()
        repeat(8) {
            val cands = findPath.backwardAStar(
                graph = buildTinyGraph(),
                length = 2,
                connectionIds = denseCosts,
                connectionMatrixSize = matrixSize,
                n = 4,
            )
            assertTrue(cands.isNotEmpty())
            assertEquals("今日", cands.first().string)

            val bunsetsu = findPath.backwardAStarWithBunsetsu(
                graph = buildTinyGraph(),
                length = 2,
                connectionIds = denseCosts,
                connectionMatrixSize = matrixSize,
                n = 4,
            )
            assertTrue(bunsetsu.candidates.isNotEmpty())
            assertEquals("今日", bunsetsu.candidates.first().string)

            var caughtBackward = false
            try {
                findPath.backwardAStar(
                    graph = buildTinyGraph(),
                    length = 2,
                    connectionIds = denseCosts,
                    connectionMatrixSize = matrixSize,
                    n = 4,
                    cancellationCheck = { throw CancellationException("test cancel") },
                )
            } catch (_: CancellationException) {
                caughtBackward = true
            }
            assertTrue(caughtBackward)

            var caughtBunsetsu = false
            try {
                findPath.backwardAStarWithBunsetsu(
                    graph = buildTinyGraph(),
                    length = 2,
                    connectionIds = denseCosts,
                    connectionMatrixSize = matrixSize,
                    n = 4,
                    cancellationCheck = { throw CancellationException("test cancel") },
                )
            } catch (_: CancellationException) {
                caughtBunsetsu = true
            }
            assertTrue(caughtBunsetsu)
        }
    }

    @Test
    fun nativeSessionScratchShrinksAfterLongQueryAndPreservesExactOutput() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val engine = TestEngineFactory.create()
        val userDict = Mockito.mock(UserDictionaryRepository::class.java, Mockito.withSettings().stubOnly())
        whenever(userDict.isEmptyForConversionOrNull()).thenReturn(true)
        whenever(userDict.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDict.exactMatchesForConversion(any())).thenReturn(emptyList())
        whenever(userDict.exactSuffixMatchesForConversion(any(), any())).thenReturn(emptyList())

        val longInput =
            "きょうはいいてんきですねあしたもはれるといいですねえきまえのかふぇでともだちとおひるごはんをたべながららいげつのりょこうのけいかくをはなしました"
        val residentInput = "きょうはいいてんきですねあしたもはれるといいです"
        val shortInput = "きょうはいいてんき"

        val predOff = PredictionConfig(japanesePredictionEnabled = false)
        val baseline = engine.getCandidates(
            input = shortInput,
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            enableTypoCorrectionJapaneseFlick = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            predictionConfig = predOff,
        ).map { it.string }

        // Exercise thread_local SolverScratch / SearchScratch with a long spike query.
        val longRes = engine.getCandidates(
            input = longInput,
            n = 24,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = true,
            enableTypoCorrectionJapaneseFlick = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
        )
        assertTrue(longRes.isNotEmpty())

        val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        session.use { s ->
            // Run a high-K wide-beam resident query to grow A* scratch, then verify bounded post-shrink memory.
            val sessionResident = s.query(
                KanaKanjiQueryRequest(
                    input = residentInput,
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = false,
                    n = 48,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    omissionSearchEnabled = false,
                    typoCorrectionJapaneseFlickEnabled = false,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predOff,
                ),
            )
            assertTrue(sessionResident.candidates.isNotEmpty())
            assertTrue("Expected resident session hit on Japanese query", s.lastResidentExactHit())
            val postSolveBytes = s.lastResidentMemoryBytes()
            assertTrue(
                "Expected positive native resident memory after resident solve",
                postSolveBytes > 0L,
            )
            assertTrue(
                "Post-shrink resident memory must stay bounded (got $postSolveBytes bytes)",
                postSolveBytes < 4L * 1024L * 1024L,
            )

            // Post-spike short query via session must still produce bit-exact results.
            val sessionShort = s.query(
                KanaKanjiQueryRequest(
                    input = shortInput,
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = false,
                    n = 8,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    omissionSearchEnabled = false,
                    typoCorrectionJapaneseFlickEnabled = false,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predOff,
                ),
            ).candidates.map { it.string }
            assertEquals(baseline, sessionShort)

            // Closing the session even while forceKotlinFallbackForTest=true must still release native session.
            ConverterNativeBridge.forceKotlinFallbackForTest = true
        }
        ConverterNativeBridge.forceKotlinFallbackForTest = false

        // Querying an already-closed session must return empty without recreating a native session.
        val afterClose = session.query(
            KanaKanjiQueryRequest(
                input = shortInput,
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 8,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                predictionConfig = predOff,
            ),
        )
        assertTrue(afterClose.candidates.isEmpty())
        assertEquals(0L, session.lastResidentMemoryBytes())

        val after = engine.getCandidates(
            input = shortInput,
            n = 8,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            enableTypoCorrectionJapaneseFlick = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            predictionConfig = predOff,
        ).map { it.string }
        assertEquals(baseline, after)
    }

    private fun buildMinimalYomiTrie(): LOUDSWithTermId {
        val tree = PrefixTreeWithTermId().apply {
            insert("あ")
            insert("あい")
        }
        val converted = ConverterWithTermId().convert(tree.root).apply {
            convertListToBitSet()
        }
        return LOUDSWithTermId(
            converted.LBS,
            converted.getAllLabels(),
            converted.isLeaf,
            converted.termIds.toIntArray(),
        )
    }

    private fun buildMinimalTangoTrie(): LOUDS {
        val tree = PrefixTreeWithTermId().apply {
            insert("亜")
            insert("愛")
        }
        val converted = ConverterWithTermId().convert(tree.root).apply {
            convertListToBitSet()
        }
        return LOUDS(converted.LBS, converted.getAllLabels(), converted.isLeaf)
    }

    private fun buildMinimalTokenArray(): TokenArray {
        val bits = BitSet().apply {
            set(1)
            set(3)
        }
        val bytes = ByteArrayOutputStream().also { out ->
            ObjectOutputStream(out).use {
                it.writeObject(shortArrayOf(0, 0))
                it.writeObject(shortArrayOf(100, 100))
                it.writeObject(intArrayOf(-2, -2))
                it.writeObject(bits)
            }
        }.toByteArray()
        return TokenArray().also {
            it.readExternal(ObjectInputStream(ByteArrayInputStream(bytes)))
            it.setPOSTable(shortArrayOf(1), shortArrayOf(1))
        }
    }

    private fun buildTinyGraph(): MutableMap<Int, MutableList<Node>> {
        val bos = Other.BOS.copy()
        val word = Node(
            l = 1,
            r = 1,
            score = 100,
            f = 100,
            g = 0,
            tango = "今日",
            len = 2,
            sPos = 0,
            yomiUsed = "きょう",
        )
        val eos = Node(
            l = 0,
            r = 0,
            score = 0,
            f = 0,
            g = 0,
            tango = "EOS",
            len = 0,
            sPos = 3,
            yomiUsed = "EOS",
            mozcNodeType = MozcNodeType.EOS,
        )
        return mutableMapOf(
            0 to mutableListOf(bos),
            2 to mutableListOf(word),
            3 to mutableListOf(eos),
        )
    }
}
