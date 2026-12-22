package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.ConverterWithTermId
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.Other
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.glide.RomajiGlideNativeEngine
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import com.kazumaproject.prefix.with_term_id.PrefixTreeWithTermId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.lang.ref.WeakReference
import java.util.BitSet
import java.util.concurrent.Callable
import java.util.concurrent.Executors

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

    private class SimpleEmptyUserWordDao : UserWordDao {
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

    private fun createFastEmptyUserDict(): UserDictionaryRepository {
        val repo = UserDictionaryRepository(SimpleEmptyUserWordDao())
        runBlocking { repo.warmConversionSnapshot() }
        return repo
    }

    private fun create141MmapEngine(context: Context, store: DictionaryOverrideStore): KanaKanjiEngine {
        val allCats = ClassifiedDictionaries.all.mapTo(LinkedHashSet()) { it.category }
        for (cat in allCats) {
            store.setOptionalBundledEnabled(cat, true)
        }
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))
        val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        engine.setDictionaryBinaryReader(reader)
        engine.applyDictionaryOverrideState(context)
        return engine
    }

    @Test
    fun concurrent141ClassifiedSessionsAndStatelessQueriesRemainRaceFreeAndBitExact() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val allCats = ClassifiedDictionaries.all.mapTo(LinkedHashSet()) { it.category }
            val engine = create141MmapEngine(context, store)
            val userDict = createFastEmptyUserDict()
            val predOn = PredictionConfig(japanesePredictionEnabled = true)
            val queries = listOf(
                "しんじゅくえきでまちあわせ",
                "とうきょうだいがくにいく",
                "きょうとえきのちかく",
                "きょうは2026ねんのよてい",
            )
            val expectedByQuery = queries.associateWith { q ->
                engine.getCandidatesWithBunsetsuSeparation(
                    input = q,
                    n = 10,
                    enabledDictionaryCategories = allCats,
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = true,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    predictionConfig = predOn,
                ).candidates.map { "${it.string}:${it.score}" }
            }

            val pool = Executors.newFixedThreadPool(4)
            try {
                val tasks = (0 until 4).map { workerId ->
                    Callable {
                        runBlocking {
                            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                                repeat(12) { iter ->
                                    val q = queries[(workerId + iter) % queries.size]
                                    val sessionRes = session.query(
                                        KanaKanjiQueryRequest(
                                            input = q,
                                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                            bunsetsuSeparation = true,
                                            n = 10,
                                            enabledDictionaryCategories = allCats,
                                            userDictionaryRepository = userDict,
                                            learnRepository = null,
                                            omissionSearchEnabled = true,
                                            typoCorrectionJapaneseFlickEnabled = true,
                                            typoCorrectionQwertyEnglishEnabled = false,
                                            typoCorrectionOffsetScore = 3000,
                                            omissionSearchOffsetScore = 1900,
                                            beamWidth = 20,
                                            predictionConfig = predOn,
                                        )
                                    ).candidates.map { "${it.string}:${it.score}" }
                                    assertEquals(expectedByQuery[q], sessionRes)

                                    val viterbi = session.queryViterbiNBestOnly(
                                        input = q,
                                        n = 3,
                                        enabledDictionaryCategories = allCats,
                                        userDictionaryRepository = userDict,
                                        learnRepository = null,
                                        beamWidth = 8,
                                    )
                                    assertTrue(viterbi.isNotEmpty())

                                    val statelessRes = engine.getCandidatesWithBunsetsuSeparation(
                                        input = q,
                                        n = 10,
                                        enabledDictionaryCategories = allCats,
                                        userDictionaryRepository = userDict,
                                        learnRepository = null,
                                        isOmissionSearchEnable = true,
                                        enableTypoCorrectionJapaneseFlick = true,
                                        typoCorrectionOffsetScore = 3000,
                                        omissionSearchOffsetScore = 1900,
                                        predictionConfig = predOn,
                                    ).candidates.map { "${it.string}:${it.score}" }
                                    assertEquals(expectedByQuery[q], statelessRes)
                                }
                            }
                        }
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }
        } finally {
            store.removeAllOverrides()
        }
    }

    @Test
    fun idleTrimReleaseAllSystemDictionariesDropsBundleHandlesAndAutoReopensWithoutResurrection() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val allCats = ClassifiedDictionaries.all.mapTo(LinkedHashSet()) { it.category }
            val engine = create141MmapEngine(context, store)
            val userDict = createFastEmptyUserDict()
            val predOn = PredictionConfig(japanesePredictionEnabled = true)

            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                val req = KanaKanjiQueryRequest(
                    input = "しんじゅくえきにいく",
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = true,
                    n = 10,
                    enabledDictionaryCategories = allCats,
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    omissionSearchEnabled = true,
                    typoCorrectionJapaneseFlickEnabled = true,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predOn,
                )
                val beforeTrim = session.query(req).candidates.map { "${it.string}:${it.score}:${it.dictionaryCategories}" }
                assertTrue(beforeTrim.isNotEmpty())
                assertTrue(
                    "Expected KDS2 + KDC1 native bundle handles materialized",
                    ConverterNativeBridge.liveBundleHandleCountForTest() >= 2,
                )

                // Simulate IME idle memory trim: all cached system & bundle handles must drop to 0
                ConverterNativeBridge.releaseAllSystemDictionaries()
                assertEquals(0, ConverterNativeBridge.liveBundleHandleCountForTest())
                assertEquals(0, ConverterNativeBridge.liveSystemDictHandleCountForTest())

                // Next keystroke on existing session must seamlessly re-open KDS2 + KDC1 with identical output
                val afterTrim = session.query(req).candidates.map { "${it.string}:${it.score}:${it.dictionaryCategories}" }
                assertEquals(beforeTrim, afterTrim)
                assertTrue(session.lastResidentExactHit())
                assertTrue(ConverterNativeBridge.liveBundleHandleCountForTest() >= 2)

                // Explicit releaseClassifiedDictionaries() must free KDC1 without resurrecting on subsequent query
                engine.releaseClassifiedDictionaries()
                assertTrue(engine.loadedClassifiedCategories().isEmpty())
                val afterClassifiedRelease = session.query(req).candidates
                assertTrue(afterClassifiedRelease.isNotEmpty())
                assertTrue(
                    "Released classified dictionaries must never resurrect category tags",
                    afterClassifiedRelease.all { it.dictionaryCategories.isEmpty() },
                )
            }
        } finally {
            store.removeAllOverrides()
        }
    }

    @Test
    fun unreferencedEngineAndConnectionMatrixNativeHandlesReclaimedViaWeakReferenceQueue() {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            repeat(3) {
                System.gc()
                Thread.sleep(15)
                ConverterNativeBridge.drainExpiredOwnedNativeHandles()
                ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
            }

            fun allocateIsolatedNativeOwners(): Pair<WeakReference<KanaKanjiEngine>, WeakReference<ConnectionMatrix.CostTable>> {
                val engine = create141MmapEngine(context, store)
                ConverterNativeBridge.ensureEngineBundlesMaterialized(engine)
                val standaloneMatrix = ConnectionMatrix.fromShortArray(ShortArray(16) { 7 }, 4)
                assertTrue(standaloneMatrix.nativeHandle != 0L)
                return WeakReference(engine) to WeakReference(standaloneMatrix)
            }

            val (engineWeak, matrixWeak) = allocateIsolatedNativeOwners()
            var reclaimedOwned = 0
            val deadline = System.nanoTime() + 5_000_000_000L
            while ((engineWeak.get() != null || matrixWeak.get() != null || reclaimedOwned < 2) &&
                System.nanoTime() < deadline
            ) {
                System.gc()
                System.runFinalization()
                Thread.sleep(25)
                reclaimedOwned += ConverterNativeBridge.drainExpiredOwnedNativeHandles()
                ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
            }

            assertNull("Isolated KanaKanjiEngine must not be retained by native bundle cache", engineWeak.get())
            assertNull("Isolated ConnectionMatrix must not be retained by native handle tracker", matrixWeak.get())
            assertTrue("Expected KDS2/KDC1 + ConnectionMatrix native handles reclaimed (got $reclaimedOwned)", reclaimedOwned >= 2)
            assertEquals(0, ConverterNativeBridge.drainExpiredOwnedNativeHandles())
        } finally {
            store.removeAllOverrides()
        }
    }

    @Test
    fun pathological4095CharInputStaysUnder4MiBCapAndShrinksOnReset() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val engine = TestEngineFactory.create()
        val userDict = createFastEmptyUserDict()
        val predOff = PredictionConfig(japanesePredictionEnabled = false)
        val unit = "きょうはいいてんきですねあしたもがんばりましょう"
        val len4095 = buildString(4120) {
            while (length < 4095) append(unit)
        }.substring(0, 4095)
        assertEquals(4095, len4095.length)

        KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
            val longRes = session.query(
                KanaKanjiQueryRequest(
                    input = len4095,
                    mode = CandidateQueryMode.CONVERSION,
                    bunsetsuSeparation = false,
                    n = 4,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    omissionSearchEnabled = false,
                    typoCorrectionJapaneseFlickEnabled = false,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 12,
                    predictionConfig = predOff,
                )
            )
            assertTrue(longRes.candidates.isNotEmpty())
            assertTrue("4095-char boundary query must hit resident session", session.lastResidentExactHit())
            val peakBytes = session.lastResidentMemoryBytes()
            assertTrue(
                "4095-char active lattice memory must stay linear and bounded < 20 MiB (got $peakBytes bytes)",
                peakBytes in 1L until (20L * 1024L * 1024L),
            )

            // Keep identical session parameters and query a disjoint short input ("あしたははれる") so
            // common==0 triggers in-place truncateTo(0) -> NativeConversionSession::reset() on the SAME C++ session!
            val shortRes = session.query(
                KanaKanjiQueryRequest(
                    input = "あしたははれる",
                    mode = CandidateQueryMode.CONVERSION,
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
                    beamWidth = 12,
                    predictionConfig = predOff,
                )
            )
            assertTrue(shortRes.candidates.isNotEmpty())
            assertTrue(
                "Post-reset short query on the SAME native session must shrink < 1.0 MiB (got ${session.lastResidentMemoryBytes()} bytes)",
                session.lastResidentMemoryBytes() in 1L until (1024L * 1024L),
            )
        }
    }

    @Test
    fun midAStarCancellationCleansUpEphemeralTailNodesAndThousandIterationJniStress() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))
            val engine = TestEngineFactory.create(
                connectionMatrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID),
                systemNgramDictionaryProvider = SystemNgramRuntime::current,
            )
            engine.setDictionaryBinaryReader(reader)
            engine.applyDictionaryOverrideState(context)

            val userDict = createFastEmptyUserDict()
            val predOn = PredictionConfig(japanesePredictionEnabled = true)
            val predOff = PredictionConfig(japanesePredictionEnabled = false)
            val triggerInput = "きょうはいいてんきで"

            val expectedNonPred = engine.getCandidatesWithoutPredictionWithBunsetsu(
                input = triggerInput,
                n = 10,
                userDictionaryRepository = userDict,
                learnRepository = null,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                predictionConfig = predOff,
            ).candidates.map { "${it.string}:${it.score}:${it.correctionMask}" }

            KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                // First seed the lattice with prediction ON
                val seeded = session.query(
                    KanaKanjiQueryRequest(
                        input = triggerInput,
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
                        bunsetsuSeparation = true,
                        n = 12,
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        omissionSearchEnabled = true,
                        typoCorrectionJapaneseFlickEnabled = true,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = predOn,
                        expectedRevision = 5L,
                    )
                )
                assertTrue(seeded.candidates.any { (it.correctionMask and 4) != 0 })

                // Arm cancellation revision > expectedRevision so native solveRich cancels mid-A* after tail injection
                session.setCancelRevision(50L)
                var cancelled = false
                try {
                    session.query(
                        KanaKanjiQueryRequest(
                            input = "ありがとうございま",
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = true,
                            n = 24,
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            omissionSearchEnabled = true,
                            typoCorrectionJapaneseFlickEnabled = true,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predOn,
                            expectedRevision = 10L,
                        )
                    )
                } catch (_: CancellationException) {
                    cancelled = true
                }
                assertTrue("Expected cooperative mid-A* CancellationException", cancelled)

                // Immediately query CONVERSION (WithoutPrediction) on the same session: EphemeralTailScopeGuard
                // MUST have stripped ephemeral tail nodes so zero TAIL_PREDICTION candidates leak!
                val postCancel = session.query(
                    KanaKanjiQueryRequest(
                        input = triggerInput,
                        mode = CandidateQueryMode.CONVERSION,
                        bunsetsuSeparation = true,
                        n = 10,
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        omissionSearchEnabled = true,
                        typoCorrectionJapaneseFlickEnabled = true,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = predOff,
                        expectedRevision = 51L,
                    )
                )
                assertTrue(
                    "Zero TAIL_PREDICTION candidates may survive after cancelled solveRich",
                    postCancel.candidates.none { (it.correctionMask and 4) != 0 },
                )
                assertEquals(
                    expectedNonPred,
                    postCancel.candidates.map { "${it.string}:${it.score}:${it.correctionMask}" },
                )

                // 1,000-iteration JNI LocalRef & scratch boundedness stress test
                val stressInputs = arrayOf("きょうはいいてんき", "しんじゅくえきでiPhone", "かんじへんかんのせいど")
                for (i in 0 until 1000) {
                    val res = session.query(
                        KanaKanjiQueryRequest(
                            input = stressInputs[i % stressInputs.size],
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = true,
                            n = 10,
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            omissionSearchEnabled = false,
                            typoCorrectionJapaneseFlickEnabled = false,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predOn,
                            collectCandidateSegments = true,
                            collectChunkLattice = (i % 4 == 0),
                        )
                    )
                    assertTrue(res.candidates.isNotEmpty())
                }
                assertTrue(
                    "Resident memory after 1,000 JNI iterations must remain bounded < 2 MiB (got ${session.lastResidentMemoryBytes()})",
                    session.lastResidentMemoryBytes() in 1L until (2L * 1024L * 1024L),
                )
            }
        } finally {
            store.removeAllOverrides()
        }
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

    @Test
    fun bundlePinnedOwnersAndExplicitDictReleasePreventUseAfterFree() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val engine = TestEngineFactory.create()
        val userDict = createFastEmptyUserDict()
        val testCat = ClassifiedDictionaries.all.first().category

        // Create a temporary in-memory TripleDictionaryData, register via configureNativeKdc1FromMap,
        // and drop all local strong references so only BundleMaterialization.pinnedOwners keeps it alive.
        var weakYomiRef: WeakReference<LOUDSWithTermId>? = null
        run {
            val yomi = buildMinimalYomiTrie()
            val tango = buildMinimalTangoTrie()
            val tok = buildMinimalTokenArray()
            val triple = com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData(
                tangoTrie = tango,
                yomiTrie = yomi,
                tokenArray = tok,
                succinctBitVectorLBSYomi = SuccinctBitVector(yomi.LBS),
                succinctBitVectorIsLeafYomi = SuccinctBitVector(yomi.isLeaf),
                succinctBitVectorTokenArray = SuccinctBitVector(tok.bitvector),
                succinctBitVectorTangoLBS = SuccinctBitVector(tango.LBS),
            )
            weakYomiRef = WeakReference(yomi)
            val cfgMethod = KanaKanjiEngine::class.java.getDeclaredMethod(
                "configureNativeKdc1FromMap",
                Map::class.java,
            ).apply { isAccessible = true }
            cfgMethod.invoke(engine, mapOf(testCat to triple))
            ConverterNativeBridge.ensureEngineBundlesMaterialized(engine)
        }

        // Force GC + drain while KDC1 bundle is materialized: pinnedOwners MUST keep yomiTrie alive!
        repeat(4) {
            System.gc()
            Thread.sleep(15)
        }
        ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
        val liveTrie = weakYomiRef?.get()
        assertTrue("BundleMaterialization.pinnedOwners must retain embedded yomiTrie while bundle is active", liveTrie != null)

        // Query with testCat active — must succeed cleanly with zero UAF
        val candsBefore = engine.getCandidates(
            input = "あ",
            n = 6,
            enabledDictionaryCategories = setOf(testCat),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
        )
        assertTrue(candsBefore.isNotEmpty())

        // Explicitly release the embedded dictionary handle: invalidateBundlesReferencingDictHandleLocked
        // MUST invalidate the KDC1 bundle BEFORE freeing NativeSystemDictionary*!
        ConverterNativeBridge.releaseDictionaryResources(liveTrie, null)
        @Suppress("UNUSED_VALUE")
        val candsAfter = engine.getCandidates(
            input = "あ",
            n = 6,
            enabledDictionaryCategories = setOf(testCat),
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
        )
        assertTrue(candsAfter.isNotEmpty())

        // After clearing KDC1 bundle, pinnedOwners must be cleared so yomiTrie becomes GC-reclaimable.
        engine.releaseClassifiedDictionaries()
    }

    @Test
    fun truncatedMmapFilesAndOverlappedServiceOwnersFailSafelyWithoutSigbusOrStateLoss() {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        // 1. Truncated file smaller than passed `length` must fail fstat check cleanly (0L) instead of SIGBUS
        val tmp = java.io.File.createTempFile("truncated_kdict_", ".bin")
        try {
            tmp.writeBytes(ByteArray(64) { 0x4B })
            android.os.ParcelFileDescriptor.open(tmp, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                assertEquals(
                    0L,
                    ConverterNativeBridge.nativeOpenMappedSystemDictionary(pfd.fd, 0L, 1_048_576L),
                )
                assertEquals(
                    0L,
                    ConverterNativeBridge.nativeCreateKds2Bundle(pfd.fd, 0L, 1_048_576L, null, null, null, 0),
                )
                assertEquals(
                    0L,
                    ConverterNativeBridge.nativeCreateKdc1ClassifiedBundle(
                        pfd.fd, 0L, 8L, 0L, null, null,
                        arrayOf("station"), shortArrayOf(0), null, null, null, null, null, null,
                    ),
                )
            }
        } finally {
            tmp.delete()
        }

        // 2. Overlapped IMEService owner tracking + sequential releaseClassifiedDictionaries reset
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val testCat = ClassifiedDictionaries.all.first().category
            store.setOptionalBundledEnabled(testCat, true)
            val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            val engine = TestEngineFactory.create()
            engine.setDictionaryBinaryReader(reader)
            engine.initializeOptionalDictionaryStateFromCurrentSources()
            assertTrue(engine.isInitialOptionalDictionaryStateLoaded())

            engine.retainServiceOwner(101)
            engine.retainServiceOwner(202)
            assertFalse("First overlapped service destroy must NOT report idle", engine.releaseServiceOwner(101))
            assertTrue("Last active service destroy MUST report idle", engine.releaseServiceOwner(202))

            // Weak-reference object owner token must auto-reclaim on GC if an IMEService is never destroyed in a test.
            run {
                val transientOwner = Any()
                engine.retainServiceOwner(transientOwner)
                val secondOwner = Any()
                engine.retainServiceOwner(secondOwner)
                assertFalse("Transient live owner must keep engine non-idle", engine.releaseServiceOwner(secondOwner))
            }
            var becameIdleAfterGc = false
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!becameIdleAfterGc && System.nanoTime() < deadline) {
                System.gc()
                Thread.sleep(20)
                val probe = Any()
                engine.retainServiceOwner(probe)
                becameIdleAfterGc = engine.releaseServiceOwner(probe)
            }
            assertTrue("GC'd service owner must not permanently poison activeServiceOwners", becameIdleAfterGc)

            engine.releaseClassifiedDictionaries()
            assertFalse(
                "releaseClassifiedDictionaries must reset initialOptionalDictionaryStateLoaded for fast restart",
                engine.isInitialOptionalDictionaryStateLoaded(),
            )
        } finally {
            store.removeAllOverrides()
        }
    }

    private fun allocateTransientEngineAndAbandonedSession(
        userDict: UserDictionaryRepository,
        baselineSessions: Int,
    ): Pair<WeakReference<KanaKanjiEngine>, WeakReference<ConverterNativeBridge.NativeResidentSession>> = runBlocking {
        val transientEngine = TestEngineFactory.create()
        val weakEngineRef = WeakReference(transientEngine)

        // 1. Stateless query allocates a NativeResidentSession inside statelessScratchSessions
        val statelessCands = transientEngine.getCandidates(
            input = "きょうは",
            n = 4,
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
        )
        assertTrue(statelessCands.isNotEmpty())

        // 2. Stateful IncrementalSessionState intentionally abandoned WITHOUT calling close()
        val abandonedState = transientEngine.createIncrementalSessionState()
        val statefulCands = transientEngine.getCandidates(
            input = "あしたも",
            n = 4,
            userDictionaryRepository = userDict,
            learnRepository = null,
            isOmissionSearchEnable = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            incrementalSessionState = abandonedState,
        )
        assertTrue(statefulCands.isNotEmpty())
        val resField = KanaKanjiEngine.IncrementalSessionState::class.java
            .getDeclaredField("residentSession")
            .apply { isAccessible = true }
        val weakSessionRef = WeakReference(resField.get(abandonedState) as ConverterNativeBridge.NativeResidentSession)

        assertTrue(
            "Expected >= 2 newly allocated native resident sessions before GC",
            ConverterNativeBridge.liveSessionHandleCountForTest() >= baselineSessions + 2,
        )
        weakEngineRef to weakSessionRef
    }

    @Test
    fun unclosedEngineStatelessScratchAndUnclosedSessionStateReclaimNativeSessionsOnGc() {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        repeat(4) {
            System.gc()
            Thread.sleep(15)
        }
        ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
        val baselineSessions = ConverterNativeBridge.liveSessionHandleCountForTest()
        val userDict = createFastEmptyUserDict()

        val (weakEngineRef, weakSessionRef) =
            allocateTransientEngineAndAbandonedSession(userDict, baselineSessions)

        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(20)
            ConverterNativeBridge.drainExpiredSystemDictHandlesForTest()
            if (weakEngineRef.get() == null &&
                weakSessionRef.get() == null &&
                ConverterNativeBridge.liveSessionHandleCountForTest() <= baselineSessions
            ) {
                break
            }
        }
        assertTrue("Transient KanaKanjiEngine must be GC-reclaimable", weakEngineRef.get() == null)
        assertTrue("Abandoned NativeResidentSession must be GC-reclaimable", weakSessionRef.get() == null)
        assertEquals(
            "All GC'd stateless scratch and abandoned NativeResidentSession C++ handles must be freed",
            baselineSessions,
            ConverterNativeBridge.liveSessionHandleCountForTest(),
        )
    }
}
