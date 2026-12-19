package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.content.Context
import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import kotlin.coroutines.CoroutineContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class NazunaLifecycleLeakRegressionTest {

    private class FakeNativeBridge(
        private val onLoadStart: ((Long) -> Unit)? = null,
    ) : AiRuntimeProseLmScorer.NativeEngineBridge {
        val nextHandle = AtomicLong(100L)
        val liveHandles: MutableSet<Long> = Collections.newSetFromMap(ConcurrentHashMap())
        val unloadedHandles: MutableList<Long> = Collections.synchronizedList(ArrayList())
        val cancelRevisionsByHandle: ConcurrentHashMap<Long, MutableList<Long>> = ConcurrentHashMap()
        val duplicateUnloads = AtomicInteger(0)
        val loadCalls = AtomicInteger(0)
        val effectiveModeCalls = AtomicInteger(0)
        val scoreCalls = AtomicInteger(0)
        @Volatile var failNextScoreWithNull: Boolean = false
        val observedExpectedRevisions: MutableList<Long> = Collections.synchronizedList(ArrayList())

        override fun load(ggufPath: String, threads: Int, mode: Int, defaultStyle: String): Long {
            loadCalls.incrementAndGet()
            val h = nextHandle.getAndIncrement()
            onLoadStart?.invoke(h)
            liveHandles.add(h)
            return h
        }

        override fun effectiveMode(handle: Long): Int {
            effectiveModeCalls.incrementAndGet()
            return if (handle != 0L && liveHandles.contains(handle)) ImeRerankerEngine.MODE_PROSE else -1
        }

        override fun setThreads(handle: Long, threads: Int) = Unit

        override fun setCancelRevision(handle: Long, revision: Long) {
            cancelRevisionsByHandle.computeIfAbsent(handle) { Collections.synchronizedList(ArrayList()) }.add(revision)
        }

        override fun score(
            handle: Long,
            leftContext: String,
            rightContext: String,
            reading: String,
            candidates: Array<String>,
            lengthPenalty: Float,
            timeoutMs: Double,
            style: String,
            expectedRevision: Long,
        ): ImeRerankerEngine.NativeScoreOutput? {
            scoreCalls.incrementAndGet()
            observedExpectedRevisions.add(expectedRevision)
            if (failNextScoreWithNull) {
                failNextScoreWithNull = false
                return null
            }
            return ImeRerankerEngine.NativeScoreOutput(
                scores = FloatArray(candidates.size) { -2.0f - it * 0.5f },
                elapsedMs = 1.0,
                timedOut = false,
            )
        }

        override fun unload(handle: Long) {
            unloadedHandles.add(handle)
            if (!liveHandles.remove(handle)) {
                duplicateUnloads.incrementAndGet()
            }
        }
    }

    @Test
    fun unloadDuringInFlightLoadDiscardsNativeHandleAndAllowsSubsequentReload() {
        val enteredLoad = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val firstCall = AtomicInteger(0)
        val bridge = FakeNativeBridge(
            onLoadStart = {
                if (firstCall.incrementAndGet() == 1) {
                    enteredLoad.countDown()
                    assertTrue(allowLoadFinish.await(5, TimeUnit.SECONDS))
                }
            },
        )
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val loadFuture = executor.submit<Boolean> {
                scorer.load("/virtual/nazuna.gguf", threads = 2)
            }
            assertTrue(enteredLoad.await(5, TimeUnit.SECONDS))
            assertFalse("Scorer must not report loaded before nativeLoad returns", scorer.isLoaded)

            // Main-thread unload while nativeLoad is blocked must return immediately without blocking.
            val unloadStartNs = System.nanoTime()
            scorer.unload()
            val unloadElapsedMs = (System.nanoTime() - unloadStartNs) / 1_000_000.0
            assertTrue("unload() must not block on in-flight nativeLoad (took ${unloadElapsedMs}ms)", unloadElapsedMs < 500.0)

            allowLoadFinish.countDown()
            assertFalse("In-flight load invalidated by unload() must return false", loadFuture.get(5, TimeUnit.SECONDS))
            assertFalse(scorer.isLoaded)
            assertNull(scorer.loadedModelPath)
            assertTrue("In-flight native handle must be unloaded immediately", bridge.liveHandles.isEmpty())
            assertEquals(1, bridge.unloadedHandles.size)
            assertEquals(0, bridge.duplicateUnloads.get())

            // Idle unload must allow a subsequent load to succeed cleanly.
            assertTrue(scorer.load("/virtual/nazuna.gguf", threads = 2))
            assertTrue(scorer.isLoaded)
            assertEquals("/virtual/nazuna.gguf", scorer.loadedModelPath)
            assertEquals(1, bridge.liveHandles.size)

            scorer.unload()
            assertFalse(scorer.isLoaded)
            assertTrue(bridge.liveHandles.isEmpty())
            assertEquals(0, bridge.duplicateUnloads.get())
            assertTrue(
                "unload() must send Long.MAX_VALUE force-cancel sentinel before nativeUnload",
                bridge.unloadedHandles.all { h ->
                    bridge.cancelRevisionsByHandle[h]?.contains(Long.MAX_VALUE) == true
                },
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun closeDuringInFlightLoadDiscardsNativeHandleAndBlocksFutureLoads() {
        val enteredLoad = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val bridge = FakeNativeBridge(
            onLoadStart = {
                enteredLoad.countDown()
                assertTrue(allowLoadFinish.await(5, TimeUnit.SECONDS))
            },
        )
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val loadFuture = executor.submit<Boolean> {
                scorer.load("/virtual/nazuna.gguf", threads = 2)
            }
            assertTrue(enteredLoad.await(5, TimeUnit.SECONDS))

            scorer.close()
            allowLoadFinish.countDown()

            assertFalse(loadFuture.get(5, TimeUnit.SECONDS))
            assertFalse(scorer.isLoaded)
            assertTrue("Closed scorer must never leak an in-flight handle", bridge.liveHandles.isEmpty())
            assertEquals(1, bridge.loadCalls.get())

            // Any subsequent load after close() must fail fast without calling nativeLoad.
            assertFalse(scorer.load("/virtual/nazuna.gguf", threads = 2))
            assertEquals(1, bridge.loadCalls.get())
            assertTrue(bridge.liveHandles.isEmpty())
            assertEquals(0, bridge.duplicateUnloads.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentLoadUnloadStressNeverLeaksOrDoubleUnloadsHandles() {
        val bridge = FakeNativeBridge(
            onLoadStart = { Thread.sleep(1) },
        )
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )

        val pool = Executors.newFixedThreadPool(3)
        try {
            val start = CountDownLatch(1)
            val loader = pool.submit {
                start.await()
                repeat(40) { idx ->
                    scorer.load("/virtual/nazuna_$idx.gguf", threads = 2)
                }
            }
            val unloader = pool.submit {
                start.await()
                repeat(60) {
                    scorer.unload()
                    Thread.sleep(1)
                }
            }
            val revUpdater = pool.submit {
                start.await()
                repeat(60) { idx ->
                    scorer.setCancelRevision(idx.toLong() + 1L)
                }
            }
            start.countDown()
            loader.get(15, TimeUnit.SECONDS)
            unloader.get(15, TimeUnit.SECONDS)
            revUpdater.get(15, TimeUnit.SECONDS)

            scorer.close()
            assertFalse(scorer.isLoaded)
            assertTrue("All allocated handles must be released: remaining=${bridge.liveHandles}", bridge.liveHandles.isEmpty())
            assertEquals("No handle may be unloaded more than once", 0, bridge.duplicateUnloads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun lazyRerankerSyncDisableDuringFindModelPreventsStaleEnableLeak() = runBlocking {
        val enteredFind = CountDownLatch(1)
        val allowFindFinish = CountDownLatch(1)
        val bridge = FakeNativeBridge()
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )
        val virtualFile = File("/virtual/nazuna_stale_enable.gguf")
        val reranker = CandidateRerankerProvider.createForTest(
            context = Mockito.mock(Context::class.java),
            scorer = scorer,
            findModel = {
                enteredFind.countDown()
                assertTrue(allowFindFinish.await(5, TimeUnit.SECONDS))
                virtualFile
            },
            ensureModel = { virtualFile },
        )

        var enableResult: Boolean? = null
        val enableJob = launch(Dispatchers.Default) {
            enableResult = reranker.syncEnabled(true)
        }
        assertTrue(enteredFind.await(5, TimeUnit.SECONDS))

        // Disable completes while syncEnabled(true) is paused in findInstalledModel().
        assertFalse(reranker.syncEnabled(false))
        allowFindFinish.countDown()
        enableJob.join()

        assertEquals(false, enableResult)
        assertFalse(scorer.isLoaded)
        assertEquals("Stale syncEnabled(true) must not call nativeLoad after disable", 0, bridge.loadCalls.get())
        assertTrue(bridge.liveHandles.isEmpty())
        reranker.close()
    }

    @Test
    fun lazyRerankerUnloadAndCancelDuringNativeLoadNeverLeaksHandle() = runBlocking {
        val enteredLoad = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val bridge = FakeNativeBridge(
            onLoadStart = {
                enteredLoad.countDown()
                assertTrue(allowLoadFinish.await(5, TimeUnit.SECONDS))
            },
        )
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )
        val virtualFile = File("/virtual/nazuna_cancel_load.gguf")
        val reranker = CandidateRerankerProvider.createForTest(
            context = Mockito.mock(Context::class.java),
            scorer = scorer,
            findModel = { virtualFile },
            ensureModel = { virtualFile },
        )

        val enableJob = launch(Dispatchers.Default) {
            reranker.syncEnabled(true)
        }
        assertTrue(enteredLoad.await(5, TimeUnit.SECONDS))

        // Unload AND cancel the caller coroutine while nativeLoad is in flight.
        reranker.unload()
        enableJob.cancel()
        allowLoadFinish.countDown()
        enableJob.join()

        assertFalse(scorer.isLoaded)
        assertTrue("Cancelled + unloaded in-flight load must not leak handle", bridge.liveHandles.isEmpty())
        assertEquals(0, bridge.duplicateUnloads.get())
        reranker.close()
    }

    @Test
    fun lazyRerankerSyncEnabledReturnsFalseWhenUnloadDetachesImmediatelyAfterLoad() = runBlocking {
        val callerSuspendedInEnsure = CountDownLatch(1)
        val callerSuspendedInLoad = CountDownLatch(1)
        val bridge = FakeNativeBridge(
            onLoadStart = {
                // Wait until the caller coroutine has suspended at withContext(Dispatchers.IO)
                // so completion is guaranteed to dispatch back through interceptingDispatcher
                // (never taking the undispatched fast-path return on fast/contended runners).
                assertTrue(callerSuspendedInLoad.await(5, TimeUnit.SECONDS))
            },
        )
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )
        val virtualFile = File("/virtual/nazuna_post_load_unload.gguf")
        val reranker = CandidateRerankerProvider.createForTest(
            context = Mockito.mock(Context::class.java),
            scorer = scorer,
            findModel = { virtualFile },
            ensureModel = {
                assertTrue(callerSuspendedInEnsure.await(5, TimeUnit.SECONDS))
                virtualFile
            },
        )

        // Intercept the exact resume dispatch from withContext(Dispatchers.IO) after scorer.load()
        // succeeds (ok == true) and trigger reranker.unload() so staleHandle == 0L while
        // invalidated == true on the post-load check.
        val unloadTriggered = AtomicInteger(0)
        val dispatchCount = AtomicInteger(0)
        val singleThread = Executors.newSingleThreadExecutor()
        try {
            val interceptingDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    val callIndex = dispatchCount.incrementAndGet()
                    if (bridge.loadCalls.get() == 1 &&
                        scorer.isLoaded &&
                        unloadTriggered.compareAndSet(0, 1)
                    ) {
                        reranker.unload()
                    }
                    singleThread.execute {
                        try {
                            block.run()
                        } finally {
                            // Dispatch #1 enters syncEnabled() and suspends at ensureModelReadyFile;
                            // Dispatch #2 resumes after ensureModelReadyFile and suspends at scorer.load().
                            if (callIndex == 1) {
                                callerSuspendedInEnsure.countDown()
                            } else if (callIndex == 2) {
                                callerSuspendedInLoad.countDown()
                            }
                        }
                    }
                }
            }

            val result = withContext(interceptingDispatcher) {
                reranker.syncEnabled(true)
            }
            assertFalse("syncEnabled(true) must return false when invalidated by unload()", result)
            assertEquals("scorer.load() must have executed", 1, bridge.loadCalls.get())
            assertEquals("unload() must have been triggered on resume after load", 1, unloadTriggered.get())
            assertEquals("handle must have been unloaded exactly once", 1, bridge.unloadedHandles.size)
            assertEquals(
                "must not log effectiveMode() after post-load invalidation",
                0,
                bridge.effectiveModeCalls.get(),
            )
            assertFalse(scorer.isLoaded)
            assertTrue(bridge.liveHandles.isEmpty())
            assertEquals(0, bridge.duplicateUnloads.get())
        } finally {
            callerSuspendedInEnsure.countDown()
            callerSuspendedInLoad.countDown()
            singleThread.shutdownNow()
            reranker.close()
        }
    }

    @Test
    fun beamDecodeCacheHitsOnRepeatAndClearsOnUnloadAndSyncDisable() = runBlocking {
        val bridge = FakeNativeBridge()
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            nativeBridge = bridge,
            skipFileCheckForTest = true,
        )
        val virtualFile = File("/virtual/nazuna_beam_cache.gguf")
        val mockPrefs = Mockito.mock(android.content.SharedPreferences::class.java)
        Mockito.`when`(mockPrefs.getString(Mockito.anyString(), Mockito.any())).thenReturn("")
        val mockContext = Mockito.mock(Context::class.java)
        Mockito.`when`(mockContext.packageName).thenReturn("com.kazumaproject.markdownhelperkeyboard")
        Mockito.`when`(mockContext.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(mockPrefs)
        val mockAssets = Mockito.mock(android.content.res.AssetManager::class.java)
        Mockito.`when`(mockAssets.list(Mockito.anyString())).thenReturn(emptyArray())
        Mockito.`when`(mockContext.assets).thenReturn(mockAssets)

        val reranker = CandidateRerankerProvider.createForTest(
            context = mockContext,
            scorer = scorer,
            findModel = { virtualFile },
            ensureModel = { virtualFile },
        )
        try {
            assertTrue(reranker.syncEnabled(true))
            val c0 = listOf(
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機会を", "きかいを", 2000, 1, 1, 0, 0, emptySet(), false, false),
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("機械を", "きかいを", 2100, 1, 1, 0, 0, emptySet(), false, false),
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("奇怪を", "きかいを", 2200, 1, 1, 0, 0, emptySet(), false, false),
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("棋界を", "きかいを", 2300, 1, 1, 0, 0, emptySet(), false, false),
            )
            val c1 = listOf(
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入します", "こうにゅうします", 2000, 1, 1, 0, 0, emptySet(), false, false),
                com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate("購入し増す", "こうにゅうします", 2500, 1, 1, 0, 0, emptySet(), false, false),
            )
            val lattice = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice(
                length = 12,
                tailPredActive = false,
                chunks = listOf(c0, c1),
                bosCosts = intArrayOf(100, 100, 100, 100),
                eosCosts = intArrayOf(100, 100),
                boundaryCosts = arrayOf(IntArray(8) { 50 }),
            )

            // 1. First decode invokes native score and forwards expectedRevision.
            val first = reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 77L,
            )
            assertTrue(first.candidates.isNotEmpty())
            val callsAfterFirst = bridge.scoreCalls.get()
            assertTrue(callsAfterFirst >= 2)
            assertTrue(bridge.observedExpectedRevisions.all { it == 77L })

            // 2. Identical repeat hits LRU beam cache with 0 native score calls and 0.0ms elapsedMs
            //    so callers never subtract stale first-run latency from remaining inline timeout.
            val second = reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 78L,
            )
            assertEquals(first.candidates, second.candidates)
            assertEquals("Cache hit must report 0.0ms elapsedMs", 0.0, second.elapsedMs, 0.0)
            assertEquals("Repeat beam decode must hit cache", callsAfterFirst, bridge.scoreCalls.get())

            // 2b. Transient native null/error result must NOT poison beamDecodeCache.
            reranker.unload()
            assertTrue(reranker.syncEnabled(true))
            val callsBeforeTransientFail = bridge.scoreCalls.get()
            bridge.failNextScoreWithNull = true
            val failed = reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 781L,
            )
            assertTrue("Transient native error should return empty candidates", failed.candidates.isEmpty())
            assertFalse("Transient null is not a timeout", failed.timedOut)
            val callsAfterTransientFail = bridge.scoreCalls.get()
            assertTrue(callsAfterTransientFail > callsBeforeTransientFail)
            val retried = reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 782L,
            )
            assertTrue("Retry after transient error must not hit poisoned empty cache", retried.candidates.isNotEmpty())
            assertTrue(bridge.scoreCalls.get() > callsAfterTransientFail)

            // 3. unload() clears beam cache so subsequent reload + decode re-scores cleanly (no retained entries).
            val callsBeforeUnload = bridge.scoreCalls.get()
            reranker.unload()
            assertTrue(reranker.syncEnabled(true))
            val third = reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 79L,
            )
            assertTrue(third.candidates.isNotEmpty())
            assertTrue("Cache must be cleared on unload()", bridge.scoreCalls.get() > callsBeforeUnload)

            // 4. syncEnabled(false) also clears beam cache and releases native handles.
            val callsBeforeDisable = bridge.scoreCalls.get()
            assertFalse(reranker.syncEnabled(false))
            assertTrue(bridge.liveHandles.isEmpty())
            assertTrue(reranker.syncEnabled(true))
            reranker.decodeChunkLatticeWithScores(
                leftContext = "工場で",
                rightContext = "",
                rawInput = "きかいをこうにゅうします",
                style = "standard",
                chunkLattice = lattice,
                expectedRevision = 80L,
            )
            assertTrue("Cache must be cleared on syncEnabled(false)", bridge.scoreCalls.get() > callsBeforeDisable)
        } finally {
            reranker.close()
        }
        assertTrue(bridge.liveHandles.isEmpty())
        assertEquals(0, bridge.duplicateUnloads.get())
    }
}
