package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryKind
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.Int8BilinearLexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.Random

/**
 * Strict bit-exact parity test proving that the C++ Layer A engine (`libconverter_native`)
 * produces 100% identical outputs (ConnectionMatrix, Int8BilinearLexicalEdgeScorer, and full
 * Viterbi Forward DP + Backward K-Best A* candidates & scores) as the pure-Kotlin implementation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NativeConverterParityTest {

    @Before
    fun keepJavaCopiesForParity() {
        ConverterNativeBridge.keepJavaCopiesForTest = true
    }

    @After
    fun resetToggle() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.keepJavaCopiesForTest = false
        ConverterNativeBridge.disableNativeSystemNgramForTest = false
        com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.resetForTesting()
    }

    @Test
    fun releasingDuplicateJavaCopiesAndIdleSystemDictPreservesExactResults() = runBlocking {
        ConverterNativeBridge.keepJavaCopiesForTest = false
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        // First query triggers native handle creation and releases duplicate Java arrays
        assertTrue(matrix.nativeHandle != 0L)
        assertEquals(ConverterNativeBridge.nativeConnectionCost(matrix.nativeHandle, 0, 0), matrix.cost(0, 0))
        assertEquals(ConverterNativeBridge.nativeConnectionCost(matrix.nativeHandle, 826, 1331), matrix.cost(826, 1331))

        val lexFile = resolveLexBigramFile()
        val lexScorer = lexFile?.let { Int8BilinearLexicalEdgeScorer.fromFile(it) }
        if (lexScorer != null) {
            assertTrue(lexScorer.nativeHandle != 0L)
            val idA = lexScorer.lookupId("雨")
            val idB = lexScorer.lookupId("降っ")
            if (idA >= 0 && idB >= 0) {
                assertEquals(
                    ConverterNativeBridge.nativeLexicalEdgeCost(lexScorer.nativeHandle, idA, idB),
                    lexScorer.edgeCost(idA, idB),
                )
            }
        }

        val engine = TestEngineFactory.create(connectionMatrix = matrix)
        if (lexScorer != null) engine.configureLexicalEdgeScorer(lexScorer)
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenReturn(emptyList())

        val req = KanaKanjiQueryRequest(
            input = "わたしのなまえはなかのです",
            mode = CandidateQueryMode.NO_TAB_DEFAULT,
            bunsetsuSeparation = false,
            n = 16,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = null,
            omissionSearchEnabled = true,
            typoCorrectionJapaneseFlickEnabled = true,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 32,
            collectCandidateSegments = false,
        )
        val beforeRelease = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            .query(req).candidates.fingerprint()
        val releasedCount = ConverterNativeBridge.releaseAllSystemDictionaries()
        assertTrue("Expected cached native system dictionary to be released", releasedCount >= 1)
        val afterReload = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            .query(req).candidates.fingerprint()
        assertEquals("Conversion after idle dictionary release & reload must stay identical", beforeRelease, afterReload)
    }

    @Test
    fun compactConnectionMatrixMatchesKotlinBitForBit() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val nativeHandle = matrix.nativeHandle
        assertTrue("Expected non-zero native ConnectionMatrix handle", nativeHandle != 0L)

        val rng = Random(20261204L)
        val size = matrix.matrixSize
        for (i in 0 until minOf(100, size)) {
            for (j in 0 until minOf(100, size)) {
                val expected = matrix.cost(i, j)
                val actual = ConverterNativeBridge.nativeConnectionCost(nativeHandle, i, j)
                assertEquals("Mismatch at ($i, $j)", expected, actual)
            }
        }
        for (trial in 0 until 50_000) {
            val rid = rng.nextInt(size)
            val lid = rng.nextInt(size)
            val expected = matrix.cost(rid, lid)
            val actual = ConverterNativeBridge.nativeConnectionCost(nativeHandle, rid, lid)
            assertEquals("Mismatch at random ($rid, $lid)", expected, actual)
        }
    }

    @Test
    fun lexicalEdgeScorerMatchesKotlinBitForBit() {
        val assetFile = resolveLexBigramFile() ?: return
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val scorer = Int8BilinearLexicalEdgeScorer.fromFile(assetFile)
        val nativeHandle = scorer.nativeHandle
        assertTrue("Expected non-zero native LexicalEdgeScorer handle", nativeHandle != 0L)

        val rng = Random(20261205L)
        val vocab = scorer.vocabSize
        var nonZeroMatches = 0
        for (trial in 0 until 40_000) {
            val prev = rng.nextInt(vocab)
            val curr = rng.nextInt(vocab)
            val expected = scorer.edgeCost(prev, curr)
            val actual = ConverterNativeBridge.nativeLexicalEdgeCost(nativeHandle, prev, curr)
            assertEquals("Lexical mismatch at ($prev, $curr)", expected, actual)
            if (expected != 0) nonZeroMatches++
        }
        val collocations = listOf(
            "雨" to "降っ",
            "風邪" to "治し",
            "薬" to "効き",
            "地震" to "起き",
            "名前" to "中野",
        )
        for ((a, b) in collocations) {
            val idA = scorer.lookupId(a)
            val idB = scorer.lookupId(b)
            if (idA >= 0 && idB >= 0) {
                val expected = scorer.edgeCost(idA, idB)
                val actual = ConverterNativeBridge.nativeLexicalEdgeCost(nativeHandle, idA, idB)
                assertEquals("Collocation mismatch ($a -> $b)", expected, actual)
            }
        }
        assertTrue("Expected non-zero lexical scores to be exercised", nonZeroMatches > 0)
    }

    @Test
    fun fullConversionMatchesKotlinBitForBitWithAndWithoutLexicalScorer() = runBlocking {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val productionMatrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine: KanaKanjiEngine = TestEngineFactory.create(connectionMatrix = productionMatrix)
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenReturn(emptyList())

        val lexScorer = resolveLexBigramFile()?.let { Int8BilinearLexicalEdgeScorer.fromFile(it) }
        val scorers: List<Pair<String, LexicalEdgeScorer>> = buildList {
            add("NO_OP" to LexicalEdgeScorer.NO_OP)
            if (lexScorer != null) add("SLXB_V2" to lexScorer)
        }

        val sentences = listOf(
            "わたしのなまえはなかのです",
            "わたしのなまえはなかなです",
            "きょうはいいてんきですね",
            "あめがふってきたのでかさをさす",
            "かぜをはやくなおしたい",
            "じしんがおきたらにげる",
            "せんせあ",
            "かつこう",
            "とえけい",
            "にほんごのにゅうりょくをこうそくかする",
            "ぺんをかう",
            "ありがとう",
            "な",
        )

        fun buildRequest(input: String, mode: CandidateQueryMode, n: Int) = KanaKanjiQueryRequest(
            input = input,
            mode = mode,
            bunsetsuSeparation = false,
            n = n,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = null,
            omissionSearchEnabled = true,
            typoCorrectionJapaneseFlickEnabled = true,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 32,
            collectCandidateSegments = false,
        )

        for ((scorerName, scorer) in scorers) {
            engine.configureLexicalEdgeScorer(scorer)
            for (backend in ConversionBackend.entries) {
                val dakutenSteps = listOf(
                    "わ", "わた", "わたし", "わたしの", "わたしのな", "わたしのなま",
                    "わたしのなまえ", "わたしのなまえは", "わたしのなまえはな", "わたしのなまえはなか",
                    "わたしのなまえはなかの", "わたしのなまえはなかのて", "わたしのなまえはなかので",
                    "わたしのなまえはなかのです", "わたしのなまえはなかので", "わたしのなまえはなかの",
                    "わたしのなまえは", "わたしのなまえば", "わたしのなまえぱ",
                )
                val kotlinSession = KanaKanjiConversionSession(engine, backend)
                val cppSession = KanaKanjiConversionSession(engine, backend)

                for ((stepIdx, input) in dakutenSteps.withIndex()) {
                    val req = buildRequest(input, CandidateQueryMode.NO_TAB_DEFAULT, n = 16)
                    ConverterNativeBridge.forceKotlinFallbackForTest = true
                    val kotlinResult = kotlinSession.query(req).candidates.fingerprint()

                    ConverterNativeBridge.forceKotlinFallbackForTest = false
                    val cppResult = cppSession.query(req).candidates.fingerprint()

                    assertEquals(
                        "Mismatch on step=$stepIdx input='$input' scorer=$scorerName backend=$backend",
                        kotlinResult,
                        cppResult,
                    )
                }

                for (sentence in sentences) {
                    for (mode in listOf(
                        CandidateQueryMode.NO_TAB_DEFAULT,
                        CandidateQueryMode.CONVERSION,
                        CandidateQueryMode.PREDICTION,
                    )) {
                        val req = buildRequest(sentence, mode, n = 24)
                        ConverterNativeBridge.forceKotlinFallbackForTest = true
                        val kotlinRes = KanaKanjiConversionSession(engine, backend).query(req).candidates.fingerprint()

                        ConverterNativeBridge.forceKotlinFallbackForTest = false
                        val cppRes = KanaKanjiConversionSession(engine, backend).query(req).candidates.fingerprint()

                        assertEquals(
                            "Mismatch on sentence='$sentence' mode=$mode scorer=$scorerName backend=$backend",
                            kotlinRes,
                            cppRes,
                        )
                    }
                }
            }
        }
        engine.configureLexicalEdgeScorer(LexicalEdgeScorer.NO_OP)
    }

    @Test
    fun kds2MmapSystemDictionaryMatchesKotlinBitForBit() = runBlocking {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val kds2File = listOf(
            File("build/generated/bundledDictionary/assets/system/system.compact.kdict"),
            File("app/build/generated/bundledDictionary/assets/system/system.compact.kdict"),
        ).firstOrNull { it.isFile }
        assumeTrue("KDS2 system.compact.kdict not generated", kds2File != null)

        val compact = FileInputStream(kds2File!!).channel.use { ch ->
            CompactSystemDictionaryReader.read(ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size()))
        }
        val sys = compact.get(CompactDictionaryKind.SYSTEM)
        assertTrue(compact.sharedLeftIds.isNotEmpty())
        assertEquals(compact.sharedLeftIds.size, compact.sharedRightIds.size)
        assertTrue("Expected KDS2 identity termIds on v1.7.289+", sys.yomiTrie.identityTermIdCount > 0)
        assertTrue("Expected KDS2 sorted yomi siblings on v1.7.289+", sys.yomiTrie.hasSortedSiblings)

        // Verify direct zero-copy mmap open succeeds
        val directHandle = ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(kds2File.absolutePath)
        assertTrue("Expected non-zero zero-copy mmap handle", directHandle != 0L)
        ConverterNativeBridge.nativeReleaseSystemDictionary(directHandle)

        // Register zero-copy mmap opener on yomiTrie and verify bit-exact parity via GraphBuilder
        var mmapOpenCount = 0
        ConverterNativeBridge.registerBundledSystemMmapOpener(sys.yomiTrie) {
            mmapOpenCount++
            ConverterNativeBridge.nativeOpenMappedSystemDictionaryPath(kds2File.absolutePath)
        }

        val productionMatrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = productionMatrix,
            systemOverride = sys,
        )
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenReturn(emptyList())

        val probes = listOf(
            "わたしのなまえはなかのです",
            "きょうはいいてんきですね",
            "ばいおりん",
            "さーばー",
            "ずつ",
            "ごふん",
            "じゅうにじ",
            "さんじかん",
            "じぇみに",
            "えすえぬえす",
            "てをふった",
            "あかずのふみきり",
            "かつこう",
            "せんせあ",
        )
        val probeCandidates = LinkedHashMap<String, List<String>>()
        for (probe in probes) {
            val req = KanaKanjiQueryRequest(
                input = probe,
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 24,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDictionaryRepository,
                learnRepository = null,
                omissionSearchEnabled = true,
                typoCorrectionJapaneseFlickEnabled = true,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                beamWidth = 32,
                collectCandidateSegments = false,
            )
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            val kotlinRes = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                .query(req).candidates.fingerprint()

            ConverterNativeBridge.forceKotlinFallbackForTest = false
            val cppQuery = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION).query(req)
            val cppRes = cppQuery.candidates.fingerprint()

            assertEquals("KDS2 mmap mismatch on '$probe'", kotlinRes, cppRes)
            probeCandidates[probe] = cppQuery.candidates.map { it.string }
        }
        assertTrue("Expected both バイオリン and ヴァイオリン",
            probeCandidates["ばいおりん"].orEmpty().containsAll(listOf("バイオリン", "ヴァイオリン")))
        assertTrue("Expected both サーバー and サーヴァー",
            probeCandidates["さーばー"].orEmpty().containsAll(listOf("サーバー", "サーヴァー")))
        assertTrue("Expected both ずつ and づつ",
            probeCandidates["ずつ"].orEmpty().containsAll(listOf("ずつ", "づつ")))
        assertTrue("Expected 五分/5分 for ごふん",
            probeCandidates["ごふん"].orEmpty().any { it == "5分" || it == "五分" })
        assertTrue("Expected 十二時/12時 for じゅうにじ",
            probeCandidates["じゅうにじ"].orEmpty().any { it == "12時" || it == "十二時" })
        assertTrue("Expected 三時間/3時間 for さんじかん",
            probeCandidates["さんじかん"].orEmpty().any { it == "3時間" || it == "三時間" })
        assertTrue("Expected Gemini for じぇみに",
            probeCandidates["じぇみに"].orEmpty().contains("Gemini"))
        assertTrue("Expected SNS for えすえぬえす",
            probeCandidates["えすえぬえす"].orEmpty().contains("SNS"))
        assertTrue("Expected 手を振った for てをふった",
            probeCandidates["てをふった"].orEmpty().contains("手を振った"))
        assertTrue("Expected 開かずの踏切 for あかずのふみきり",
            probeCandidates["あかずのふみきり"].orEmpty().contains("開かずの踏切"))
        assertTrue("Expected zero-copy mmap opener to be invoked", mmapOpenCount >= 1)

        // Verify idle release + zero-copy mmap reload
        val released = ConverterNativeBridge.releaseAllSystemDictionaries()
        assertTrue(released >= 1)
        val reloadReq = KanaKanjiQueryRequest(
            input = "わたしのなまえはなかのです",
            mode = CandidateQueryMode.NO_TAB_DEFAULT,
            bunsetsuSeparation = false,
            n = 16,
            enabledDictionaryCategories = emptySet(),
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = null,
            omissionSearchEnabled = true,
            typoCorrectionJapaneseFlickEnabled = true,
            typoCorrectionQwertyEnglishEnabled = false,
            typoCorrectionOffsetScore = 3000,
            omissionSearchOffsetScore = 1900,
            beamWidth = 32,
            collectCandidateSegments = false,
        )
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val expectedAfterReload = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            .query(reloadReq).candidates.fingerprint()
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val actualAfterReload = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            .query(reloadReq).candidates.fingerprint()
        assertEquals(expectedAfterReload, actualAfterReload)
        assertTrue("Expected zero-copy mmap opener to be re-invoked after idle release", mmapOpenCount >= 2)
    }

    @Test
    fun residentNativeSessionMatchesKotlinOnLongSentences() = runBlocking {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val productionMatrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine: KanaKanjiEngine = TestEngineFactory.create(connectionMatrix = productionMatrix)
        val lexScorer = resolveLexBigramFile()?.let { Int8BilinearLexicalEdgeScorer.fromFile(it) }
        if (lexScorer != null) engine.configureLexicalEdgeScorer(lexScorer)

        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenReturn(emptyList())

        val sentences = listOf(
            "わたしのなまえはなかのです",
            "きょうはあさからあめがふっていたのでいえをでるのがすこしおっくうでした",
            "にほんごにゅうりょくのへんかんそくどをちょうぶんでもみりびょうではなくなのびょうれべるまでひきあげるためのあーきてくちゃをけんしょうしています",
            "きのうのよるおそくまでかいはつしていたぷろじぇくとのばぐがようやくかいけつしたのできょうはすこしはやめにかえってゆっくりやすみたいとおもっていますらいしゅうからはあたらしいきのうのじっそうにもとりかかるよていです",
        )

        val residentExact = engine.createNativeResidentSession(beamWidth = 20, enableOmission = false, useMozcSegmenter = false)
            ?: error("Failed to create NativeResidentSession")
        val residentWin12 = engine.createNativeResidentSession(beamWidth = 20, enableOmission = false, useMozcSegmenter = false)
            ?: error("Failed to create NativeResidentSession")
        val residentBest1 = engine.createNativeResidentSession(beamWidth = 20, enableOmission = false, useMozcSegmenter = false)
            ?: error("Failed to create NativeResidentSession")

        residentExact.use { exact ->
            residentWin12.use { win12 ->
                residentBest1.use { best1 ->
                    for (sentence in sentences) {
                        val req = KanaKanjiQueryRequest(
                            input = sentence,
                            mode = CandidateQueryMode.CONVERSION,
                            bunsetsuSeparation = false,
                            n = 8,
                            enabledDictionaryCategories = emptySet(),
                            userDictionaryRepository = userDictionaryRepository,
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
                        val expectedTop = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
                            .query(req).candidates.first { it.type == 1.toByte() }
                        ConverterNativeBridge.forceKotlinFallbackForTest = false

                        // Incremental char-by-char append through JNI
                        exact.reset()
                        win12.reset()
                        best1.reset()
                        var lastExact: ConverterNativeBridge.NativeSessionResult? = null
                        var lastWin12: ConverterNativeBridge.NativeSessionResult? = null
                        var lastBest1: ConverterNativeBridge.NativeSessionResult? = null
                        for (i in 1..sentence.length) {
                            val prefix = sentence.substring(0, i)
                            lastExact = exact.solve(prefix, nBest = 8, confluenceWindow = 0, best1Only = false)
                            lastWin12 = win12.solve(prefix, nBest = 8, confluenceWindow = 12, best1Only = false)
                            lastBest1 = best1.solve(prefix, nBest = 1, confluenceWindow = 0, best1Only = true)
                        }
                        assertEquals("Exact Top-1 mismatch on '$sentence'", expectedTop.string, lastExact!!.surfaces[0])
                        assertEquals("Exact Top-1 cost mismatch on '$sentence'", expectedTop.score, lastExact.costs[0])
                        assertEquals("Win12 Top-1 mismatch on '$sentence'", expectedTop.string, lastWin12!!.surfaces[0])
                        assertEquals("Best1 Top-1 mismatch on '$sentence'", expectedTop.string, lastBest1!!.surfaces[0])
                    }
                }
            }
        }
    }

    @Test
    fun nativeSystemNgramParityMatchesKotlinPackedSystemNgramExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val loaded = com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader.load(context)
        assertTrue("Expected non-empty SystemNgram asset", loaded.ruleCount > 0)
        assertTrue("Expected raw packed tables for native port", loaded.rawPackedTables().isNotEmpty())
        com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.install(loaded)

        val matrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(connectionMatrix = matrix)
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenReturn(emptyList())
        whenever(userDictionaryRepository.isEmptyForConversionOrNull()).thenReturn(true)

        val sentences = listOf(
            "きょうはいいてんきですね",
            "にほんごにゅうりょくのへんかんそくどをちょうぶんでもけんしょうしています",
            "あしたはあめがふるかもしれません",
            "おせわになっております",
            "よろしくおねがいします",
            "かんじへんかんのせいどをかくにんします",
            "せいどがたかい",
            "いきでいなせ",
            "えいせいはぶんり",
            "ほんじつはせいてんなり",
            "ありがとう",
            "わたし",
        )

        for (bunsetsu in listOf(false, true)) {
            val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                for (sentence in sentences) {
                    val req = KanaKanjiQueryRequest(
                        input = sentence,
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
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
                        collectCandidateSegments = true,
                    )
                    ConverterNativeBridge.disableNativeSystemNgramForTest = true
                    val expected = kotlinSession.query(req)

                    ConverterNativeBridge.disableNativeSystemNgramForTest = false
                    val actual = nativeSession.query(req)

                    assertEquals(
                        "Native SystemNgram candidate parity mismatch (bunsetsu=$bunsetsu, input=$sentence)",
                        expected.candidates.fingerprint(),
                        actual.candidates.fingerprint(),
                    )
                    assertEquals(
                        "standaloneUnigramMatched parity mismatch (bunsetsu=$bunsetsu, input=$sentence)",
                        expected.candidates.map { it.standaloneUnigramMatched },
                        actual.candidates.map { it.standaloneUnigramMatched },
                    )
                    if (bunsetsu) {
                        assertEquals(
                            "splitPatterns parity mismatch (input=$sentence)",
                            expected.bunsetsuResult?.splitPatterns,
                            actual.bunsetsuResult?.splitPatterns,
                        )
                    }
                }
            } finally {
                kotlinSession.close()
                nativeSession.close()
            }
        }
    }

    private fun List<Candidate>.fingerprint(): List<String> = map {
        "${it.string}|${it.type}|${it.length}|${it.score}|${it.yomi}|${it.leftId}|${it.rightId}|${it.correctionMask}|${it.tailIncompleteSignal}"
    }

    private fun productionDictionaryReader(): DictionaryBinaryReader {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        return DictionaryBinaryReader(
            resolver = DictionarySourceResolver(context, store),
            store = store,
        )
    }

    private fun resolveLexBigramFile(): File? {
        val candidates = listOf(
            File("src/full/assets/lattice/lex_bigram_int8.bin"),
            File("app/src/full/assets/lattice/lex_bigram_int8.bin"),
        )
        return candidates.firstOrNull { it.isFile }
    }
}
