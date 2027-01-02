package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTableReader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.CompositeSystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.PackedSystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.SystemUserDictionaryBuilder
import com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.SystemUserDictionaryFileManager
import com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.database.SystemUserDictionaryEntry
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.PosMapper
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import com.sun.management.ThreadMXBean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.lang.management.ManagementFactory
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Verifies bit-exact parity of the in-search N-best candidate filter (Layer 1 + Layer 2) across:
 * 1. Pure Kotlin fallback (`forceKotlinFallbackForTest = true`)
 * 2. C++ `converter_native` (`nativeSolveViterbiAStar`)
 * 3. C++ `session_native` (`ConversionBackend.INCREMENTAL_SESSION` with verified resident hit)
 *
 * Also measures speed & memory (zero Mockito invocation-history retention!) and verifies zero
 * native handle leaks across repeated create/query/close cycles and `PosClassTable.releaseNativeHandle()`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NBestCandidateFilterParityTest {

    @Before
    fun keepJavaCopies() {
        ConverterNativeBridge.keepJavaCopiesForTest = true
    }

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableNativeBunsetsuForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.keepJavaCopiesForTest = false
    }

    @Test
    fun kotlin_converterNative_andSessionNative_matchBitForBitWithPosClassTable() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val inputs = listOf(
            "はまて",
            "がいたい",
            "がよい",
            "もうける",
            "もうなれと",
            "はいいち",
            "からかう",
            "からかうのはいい",
            "みせからかう",
            "にぎれって",
            "でそろいます",
            "でむかえの",
            "でなおせ",
            "でやすいです",
            "かみにくいのです",
            "とかくふしぜんな",
            "かいたいんだ",
            "びじねすかのそうせつしゃ",
            "ぼくのいろけがすきなんだ",
            "ようしょくやのえいきょう",
            "かれはとてもつらいたいけんやをした",
            "じゃばるぷーろ",
            "をためす",
            "はいる",
            "りょういきです",
            "はながさく",
            "わすれてしまいました",
            "かみをきる",
            "くるはずがない",
            "みっかかんやすみます",
            "おてすうをおかけします",
            "よていです",
            "わすれるな",
            "かんがえてからへんじ",
            "そのままにしておく",
            "いんすとーるがかんりょう",
            "あぷりをあっぷでーとする",
            "おおさかしにすんでいます",
            "できるだけのことはした",
            "しん・にほんし",
            "いちえきいく",
            "ゆくゆくはせいかいしんしゅつをもくろん",
        )

        for (bunsetsu in listOf(false, true)) {
            for (hasLeftContext in listOf(false, true)) {
                for (input in inputs) {
                    val req = KanaKanjiQueryRequest(
                        input = input,
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
                        bunsetsuSeparation = bunsetsu,
                        n = 20,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = emptyUserDict,
                        learnRepository = null,
                        omissionSearchEnabled = false,
                        typoCorrectionJapaneseFlickEnabled = false,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        collectCandidateSegments = false,
                        hasLeftContext = hasLeftContext,
                    )

                    // 1. Pure Kotlin fallback
                    ConverterNativeBridge.forceKotlinFallbackForTest = true
                    ConverterNativeBridge.disableNativeBunsetsuForTest = true
                    val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                    val kotlinRes = try {
                        kotlinSession.query(req).candidates.map { c -> Triple(c.string, c.score, c.initialParticleDiscount to c.lexicalKanaDeletionMask) }
                    } finally {
                        kotlinSession.close()
                    }

                    // 2. converter_native (`nativeSolveViterbiAStar`)
                    ConverterNativeBridge.forceKotlinFallbackForTest = false
                    ConverterNativeBridge.disableNativeBunsetsuForTest = false
                    val convNativeSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                    val convNativeRes = try {
                        convNativeSession.query(req).candidates.map { c -> Triple(c.string, c.score, c.initialParticleDiscount to c.lexicalKanaDeletionMask) }
                    } finally {
                        convNativeSession.close()
                    }

                    // 3. session_native (`INCREMENTAL_SESSION` — verify true resident hit)
                    val sessionNative = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val sessionNativeRes = try {
                        val qRes = sessionNative.query(req)
                        assertTrue(
                            "Expected resident session hit for bunsetsu=$bunsetsu hasLeft=$hasLeftContext input=$input",
                            sessionNative.lastResidentExactHit(),
                        )
                        qRes.candidates.map { c -> Triple(c.string, c.score, c.initialParticleDiscount to c.lexicalKanaDeletionMask) }
                    } finally {
                        sessionNative.close()
                    }

                    if (!bunsetsu && !hasLeftContext) {
                        val item = kotlinRes.first()
                        val offset = when (input) {
                            "びじねすかのそうせつしゃ" -> item.first.indexOf('化')
                            "ぼくのいろけがすきなんだ" -> item.first.indexOf('気')
                            "ようしょくやのえいきょう", "かれはとてもつらいたいけんやをした" ->
                                item.first.indexOf('屋')
                            else -> null
                        }
                        if (offset != null) {
                            assertTrue(item.first, offset >= 0)
                            assertEquals(item.first, input != "かれはとてもつらいたいけんやをした",
                                item.third.second and (1L shl offset) != 0L)
                        }
                    }
                    if (input == "はまて") {
                        assertTrue("The particle-predicate path must carry the discount", kotlinRes.first().third.first > 0)
                        assertEquals(0, kotlinRes.first { it.first == "浜手" }.third.first)
                    }
                    assertEquals(
                        "converter_native parity mismatch for bunsetsu=$bunsetsu hasLeft=$hasLeftContext input=$input",
                        kotlinRes,
                        convNativeRes,
                    )
                    assertEquals(
                        "session_native parity mismatch for bunsetsu=$bunsetsu hasLeft=$hasLeftContext input=$input",
                        kotlinRes,
                        sessionNativeRes,
                    )
                }
            }
        }
    }

    @Test
    fun rejectedSystemSurfaceDoesNotHidePersonalVerbInLongerPath() = runBlocking {
        val nativeAvailable = ConverterNativeBridge.isAvailable
        val localEngine = TestEngineFactory.create(posClassTable = posClassTable)
        localEngine.configureLexicalEdgeScorer(
            Int8BilinearLexicalEdgeScorer.fromFile(
                assetsDir.resolve("../../full/assets/lattice/lex_bigram_int8.bin"),
            ),
        )
        val verb = UserWord(word = "觀る", reading = "みる", posIndex = 1, posScore = 4000)
        val verbId = PosMapper.getContextIdForPos(verb.posIndex)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val user = UserDictionaryRepository(db.userWordDao())
            user.insertStrict(verb)
            user.warmConversionSnapshot()
            val learned = LearnRepository(db.learnDao())
            learned.insertStrict(
                LearnEntity(verb.reading, verb.word, verb.posScore, verbId, verbId, isManualScore = true),
            )
            learned.warmAllBucketsSnapshot()
            val systemFiles = SystemUserDictionaryFileManager(context)
            SystemUserDictionaryBuilder(systemFiles).build(
                listOf(
                    SystemUserDictionaryEntry(
                        yomi = verb.reading, tango = verb.word, score = verb.posScore,
                        leftId = verbId.toInt(), rightId = verbId.toInt(),
                    ),
                ),
            )
            val baseRequest = KanaKanjiQueryRequest(
                input = "えいがをみる",
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 20,
                userDictionaryRepository = emptyUserDict,
                learnRepository = null,
                omissionSearchEnabled = true,
                typoCorrectionJapaneseFlickEnabled = true,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
            )
            // The cheaper system path is rejected first. Only the final verb is personal.
            suspend fun checkPaths(label: String, resident: Boolean, kotlin: Boolean) {
                ConverterNativeBridge.disableResidentSessionForTest = !resident
                ConverterNativeBridge.forceKotlinFallbackForTest = kotlin
                ConverterNativeBridge.disableNativeBunsetsuForTest = kotlin
                suspend fun origins(req: KanaKanjiQueryRequest) =
                    KanaKanjiConversionSession(localEngine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                        val result = session.query(req)
                        assertEquals(label, resident, session.lastResidentExactHit())
                        result.candidates.filter { it.string == "映画を觀る" }.map { it.dictionaryOrigins }
                    }
                for (bunsetsu in listOf(false, true)) {
                    val request = baseRequest.copy(bunsetsuSeparation = bunsetsu)
                    val case = "$label bunsetsu=$bunsetsu"
                    assertTrue(case, origins(request).isEmpty())
                    assertEquals(
                        case,
                        listOf(setOf(CandidateDictionaryOrigin.USER_DICTIONARY)),
                        origins(request.copy(userDictionaryRepository = user)),
                    )
                    assertEquals(
                        case,
                        listOf(setOf(CandidateDictionaryOrigin.LEARNED_DICTIONARY)),
                        origins(request.copy(learnRepository = learned)),
                    )
                    localEngine.loadSystemUserDictionaryFromFiles(context)
                    try {
                        assertEquals(
                            "$case system user",
                            listOf(setOf(CandidateDictionaryOrigin.USER_DICTIONARY)),
                            origins(request),
                        )
                    } finally {
                        localEngine.releaseSystemUserDictionary()
                    }
                }
            }
            checkPaths("Kotlin", resident = false, kotlin = true)
            if (nativeAvailable) {
                checkPaths("converter_native", resident = false, kotlin = false)
                checkPaths("session_native", resident = true, kotlin = false)
            }
        } finally {
            SystemUserDictionaryFileManager(context).clearAll()
            db.close()
        }
    }

    @Test
    fun splitPatternSearchKeepsTopPathForHomophoneFiltering() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)
        val ngrams = CompositeSystemNgramDictionary(
            listOf(
                PackedSystemNgramDictionary.read(assetsDir.resolve("ngram/system_ngram.dat").readBytes()),
                PackedSystemNgramDictionary.readStandalone(
                    assetsDir.resolve("ngram/system_ngram_standalone_unigram.dat").readBytes(),
                ),
                PackedSystemNgramDictionary.read(assetsDir.resolve("ngram/system_ngram_unigram.dat").readBytes()),
            )
        )
        val localEngine = TestEngineFactory.create(
            posClassTable = posClassTable,
            systemNgramDictionaryProvider = { ngrams },
        )
        // With no applicable n-gram, the split-pattern search runs between A* and injection.
        val request = KanaKanjiQueryRequest(
            input = "くるはずがない",
            mode = CandidateQueryMode.CONVERSION,
            bunsetsuSeparation = true,
            n = 8,
            beamWidth = 20,
            userDictionaryRepository = emptyUserDict,
            learnRepository = null,
            omissionSearchEnabled = false,
            typoCorrectionJapaneseFlickEnabled = false,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
        )
        suspend fun query() =
            KanaKanjiConversionSession(localEngine, ConversionBackend.INCREMENTAL_SESSION).use {
                val result = it.query(request)
                if (!ConverterNativeBridge.disableResidentSessionForTest) {
                    assertTrue("Expected resident session", it.lastResidentExactHit())
                }
                result.candidates.take(request.n).map { c -> c.string to c.score }
            }
        val resident = query()
        assertEquals(request.n, resident.size)
        ConverterNativeBridge.disableResidentSessionForTest = true
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        assertEquals("Kotlin fallback", resident, query())
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assertEquals("Native A* with Kotlin postprocessing", resident, query())
    }

    @Test
    fun hasProperNounPerson_matchesAcrossKotlinConverterNativeAndSessionNativeForInteriorSurnames() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)
        val inputs = listOf(
            "わたしのなまえはさいとうです",
            "ともだちがわたなべをよんだ",
            "りょういきです",
        )
        for (input in inputs) {
            val req = KanaKanjiQueryRequest(
                input = input,
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = true,
                n = 20,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = emptyUserDict,
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 20,
                collectCandidateSegments = false,
            )
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            ConverterNativeBridge.disableNativeBunsetsuForTest = true
            val kt = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY).use {
                it.query(req).candidates.map { c -> c.string to c.hasProperNounPerson }
            }
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            ConverterNativeBridge.disableNativeBunsetsuForTest = false
            val cn = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY).use {
                it.query(req).candidates.map { c -> c.string to c.hasProperNounPerson }
            }
            val sn = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).use {
                val r = it.query(req)
                assertTrue("Expected resident hit for $input", it.lastResidentExactHit())
                r.candidates.map { c -> c.string to c.hasProperNounPerson }
            }
            assertEquals("converter_native hasProperNounPerson parity for $input", kt, cn)
            assertEquals("session_native hasProperNounPerson parity for $input", kt, sn)
            if (input == "わたしのなまえはさいとうです") {
                assertTrue(
                    "Expected interior surname 斉藤/斎藤/齋藤 flagged hasProperNounPerson=true: $kt",
                    kt.any { (s, p) -> p && (s.contains("斉藤") || s.contains("斎藤") || s.contains("齋藤")) },
                )
            }
        }
    }

    @Test
    fun repeatedResidentSessionCreateQueryCloseAndPosTableRelease_doNotLeakHandles() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)

        val localTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }
        val localEngine = TestEngineFactory.create(posClassTable = localTable)
        val tableRef = WeakReference(localTable)
        assertTrue("Expected native handle for PosClassTable", localTable.nativeHandle != 0L)

        val baselineSessions = ConverterNativeBridge.liveSessionHandleCountForTest()
        repeat(20) { idx ->
            val session = KanaKanjiConversionSession(localEngine, ConversionBackend.INCREMENTAL_SESSION)
            val res = session.query(
                KanaKanjiQueryRequest(
                    input = if (idx % 2 == 0) "りょういきです" else "わすれてしまいました",
                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                    bunsetsuSeparation = true,
                    n = 20,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = emptyUserDict,
                    learnRepository = null,
                    omissionSearchEnabled = false,
                    typoCorrectionJapaneseFlickEnabled = false,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    collectCandidateSegments = false,
                )
            )
            assertTrue(res.candidates.isNotEmpty())
            assertTrue(session.lastResidentExactHit())
            session.close()
        }
        assertEquals(
            "Resident sessions leaked across 20 create/query/close cycles",
            baselineSessions,
            ConverterNativeBridge.liveSessionHandleCountForTest(),
        )
        localTable.releaseNativeHandle()
        assertEquals(0L, localTable.nativeHandle)
        assertTrue(tableRef.get() != null)
    }

    @Test
    fun benchmarkFilterLatencyAndMemoryAcrossEngines() = runBlocking {
        assumeTrue("Host libconverter_native must be available", ConverterNativeBridge.isAvailable)
        val threadBean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        val rt = Runtime.getRuntime()

        fun usedHeapBytes(): Long {
            repeat(3) {
                System.gc()
                Thread.sleep(20)
            }
            return rt.totalMemory() - rt.freeMemory()
        }

        // 1. PosClassTable load time & memory footprint
        val tableFile = File(assetsDir, "mozc/pos_class_table.dat")
        val tableBytes = tableFile.length()
        val heapBeforeTable = usedHeapBytes()
        val tLoadStart = System.nanoTime()
        val benchTable = FileInputStream(tableFile).use { PosClassTableReader().read(it) }
        val loadMs = (System.nanoTime() - tLoadStart) / 1_000_000.0
        val tableNativeHandle = benchTable.nativeHandle
        val heapAfterTable = usedHeapBytes()
        println(
            String.format(
                Locale.US,
                "BENCH_PR2_TABLE fileBytes=%d loadMs=%.3f nativeHandleValid=%b heapDeltaBytes=%d estimatedArrayBytes=%d",
                tableBytes,
                loadMs,
                tableNativeHandle != 0L,
                heapAfterTable - heapBeforeTable,
                2672 * (8 + 2),
            )
        )
        benchTable.releaseNativeHandle()

        // 2. End-to-end latency & memory across 20 diverse Japanese inputs x bunsetsu {false, true}
        //    Reusing one KanaKanjiConversionSession per mode (matching real IMEService lifecycle).
        val inputs = listOf(
            "きょう",
            "たべる",
            "さーばー",
            "りょういきです",
            "はながさく",
            "かみをきる",
            "くるはずがない",
            "みっかかんやすみます",
            "わすれてしまいました",
            "おてすうをおかけします",
            "よていです",
            "わすれるな",
            "かんがえてからへんじ",
            "そのままにしておく",
            "いんすとーるがかんりょう",
            "あぷりをあっぷでーとする",
            "おおさかしにすんでいます",
            "できるだけのことはした",
            "きょうはいいてんきですね",
            "あしたのかいぎのしりょうをじゅんびします",
        )

        fun percentile(sorted: List<Double>, p: Double): Double =
            sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)]

        val modes = listOf(
            Triple("session_native", false, false),
            Triple("converter_native", false, false),
            Triple("kotlin_fallback", true, true),
        )
        val baselineSessions = ConverterNativeBridge.liveSessionHandleCountForTest()
        for ((modeName, forceKotlin, disableBunsetsu) in modes) {
            val backend = if (modeName == "session_native") {
                ConversionBackend.INCREMENTAL_SESSION
            } else {
                ConversionBackend.LEGACY
            }
            ConverterNativeBridge.forceKotlinFallbackForTest = forceKotlin
            ConverterNativeBridge.disableNativeBunsetsuForTest = disableBunsetsu
            ConverterNativeBridge.disableResidentSessionForTest = (modeName != "session_native")

            val session = KanaKanjiConversionSession(engine, backend)
            try {
                // Warm-up (3 passes)
                repeat(3) {
                    for (bunsetsu in listOf(false, true)) {
                        for (input in inputs) {
                            val res = session.query(
                                KanaKanjiQueryRequest(
                                    input = input,
                                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                    bunsetsuSeparation = bunsetsu,
                                    n = 20,
                                    enabledDictionaryCategories = emptySet(),
                                    userDictionaryRepository = emptyUserDict,
                                    learnRepository = null,
                                    omissionSearchEnabled = true,
                                    typoCorrectionJapaneseFlickEnabled = true,
                                    typoCorrectionQwertyEnglishEnabled = false,
                                    typoCorrectionOffsetScore = 3000,
                                    omissionSearchOffsetScore = 1900,
                                    beamWidth = 20,
                                    collectCandidateSegments = false,
                                )
                            )
                            assertTrue(res.candidates.isNotEmpty())
                            if (modeName == "session_native") {
                                assertTrue("Expected resident hit on '$input' bunsetsu=$bunsetsu", session.lastResidentExactHit())
                            }
                        }
                    }
                }

                val heapBefore = usedHeapBytes()
                val timingsMs = ArrayList<Double>(10 * 2 * inputs.size)
                val allocBytesList = ArrayList<Long>(10 * 2 * inputs.size)
                var residentHits = 0
                repeat(10) {
                    for (bunsetsu in listOf(false, true)) {
                        for (input in inputs) {
                            val req = KanaKanjiQueryRequest(
                                input = input,
                                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                bunsetsuSeparation = bunsetsu,
                                n = 20,
                                enabledDictionaryCategories = emptySet(),
                                userDictionaryRepository = emptyUserDict,
                                learnRepository = null,
                                omissionSearchEnabled = true,
                                typoCorrectionJapaneseFlickEnabled = true,
                                typoCorrectionQwertyEnglishEnabled = false,
                                typoCorrectionOffsetScore = 3000,
                                omissionSearchOffsetScore = 1900,
                                beamWidth = 20,
                                collectCandidateSegments = false,
                            )
                            val a0 = threadBean?.currentThreadAllocatedBytes ?: -1L
                            val t0 = System.nanoTime()
                            val res = session.query(req)
                            val dtMs = (System.nanoTime() - t0) / 1_000_000.0
                            val dAlloc = if (a0 >= 0L && threadBean != null) {
                                threadBean.currentThreadAllocatedBytes - a0
                            } else -1L
                            assertTrue(res.candidates.isNotEmpty())
                            if (modeName == "session_native" && session.lastResidentExactHit()) {
                                residentHits++
                            }
                            timingsMs.add(dtMs)
                            if (dAlloc >= 0L) allocBytesList.add(dAlloc)
                        }
                    }
                }
                val heapAfter = usedHeapBytes()
                val sortedMs = timingsMs.sorted()
                val avgMs = sortedMs.average()
                val avgAllocKb = if (allocBytesList.isNotEmpty()) allocBytesList.average() / 1024.0 else -1.0
                val p95AllocKb = if (allocBytesList.isNotEmpty()) {
                    allocBytesList.sorted()[((allocBytesList.size - 1) * 0.95).toInt()] / 1024.0
                } else -1.0
                println(
                    String.format(
                        Locale.US,
                        "BENCH_PR2_E2E mode=%s queries=%d residentHits=%d avgMs=%.3f p50Ms=%.3f p95Ms=%.3f maxMs=%.3f avgAllocKB=%.1f p95AllocKB=%.1f postGcHeapDeltaMB=%.2f",
                        modeName,
                        sortedMs.size,
                        residentHits,
                        avgMs,
                        percentile(sortedMs, 0.50),
                        percentile(sortedMs, 0.95),
                        sortedMs.last(),
                        avgAllocKb,
                        p95AllocKb,
                        (heapAfter - heapBefore) / (1024.0 * 1024.0),
                    )
                )
            } finally {
                session.close()
            }
        }
        val afterSessions = ConverterNativeBridge.liveSessionHandleCountForTest()
        assertTrue(
            "Native session handles leaked during benchmark: before=$baselineSessions after=$afterSessions",
            afterSessions <= baselineSessions,
        )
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

    companion object {
        private lateinit var assetsDir: File
        private lateinit var posClassTable: PosClassTable
        private lateinit var engine: KanaKanjiEngine
        private lateinit var emptyUserDict: UserDictionaryRepository

        @JvmStatic
        @BeforeClass
        fun setUp() {
            assetsDir = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
            posClassTable = FileInputStream(File(assetsDir, "mozc/pos_class_table.dat")).use {
                PosClassTableReader().read(it)
            }
            engine = TestEngineFactory.create(posClassTable = posClassTable)
            emptyUserDict = UserDictionaryRepository(EmptyUserWordDao()).also {
                runBlocking { it.warmConversionSnapshot() }
            }
        }
    }
}
