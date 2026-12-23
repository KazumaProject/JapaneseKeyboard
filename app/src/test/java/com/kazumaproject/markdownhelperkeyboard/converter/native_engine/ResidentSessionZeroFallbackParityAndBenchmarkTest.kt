package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactClassifiedDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.engine.TripleDictionaryData
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NgramRule
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NgramRuleScorer
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NodeFeature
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
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import com.sun.management.ThreadMXBean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.lang.management.ManagementFactory
import java.nio.channels.FileChannel
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResidentSessionZeroFallbackParityAndBenchmarkTest {

    @After
    fun restoreFlags() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.disableNativeSystemNgramForTest = false
    }

    private fun productionDictionaryReader(): DictionaryBinaryReader {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        return DictionaryBinaryReader(
            resolver = DictionarySourceResolver(context, store),
            store = store,
        )
    }

    private fun repoFile(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fromApp = File("..", relative)
        if (fromApp.isFile) return fromApp
        error("Missing generated dictionary asset: $relative")
    }

    private fun mapReadOnly(file: File) =
        FileInputStream(file).use { fis ->
            fis.channel.use { ch -> ch.map(FileChannel.MapMode.READ_ONLY, 0L, file.length()) }
        }

    private fun installBundledClassifiedDictionaries(
        engine: KanaKanjiEngine,
        categories: Set<DictionaryCategory>,
    ): Set<DictionaryCategory> {
        val sysFile = repoFile("app/build/generated/bundledDictionary/assets/system/system.compact.kdict")
        val clsFile = repoFile("app/build/generated/bundledDictionary/assets/categories/classified.compact.kdict")
        val sys = CompactSystemDictionaryReader.read(mapReadOnly(sysFile))
        val cls = CompactClassifiedDictionaryReader.read(
            mapReadOnly(clsFile),
            sys.sharedLeftIds,
            sys.sharedRightIds,
        )
        val loaded = buildMap<DictionaryCategory, TripleDictionaryData> {
            for (spec in ClassifiedDictionaries.all) {
                if (spec.category !in categories) continue
                val tr = cls.get(spec.id) ?: continue
                put(
                    spec.category,
                    TripleDictionaryData(
                        tangoTrie = tr.tangoTrie,
                        yomiTrie = tr.yomiTrie,
                        tokenArray = tr.tokenArray,
                        succinctBitVectorLBSYomi = tr.yomiLbsIndex,
                        succinctBitVectorIsLeafYomi = tr.yomiLeafIndex,
                        succinctBitVectorTokenArray = tr.tokenIndex,
                        succinctBitVectorTangoLBS = tr.tangoLbsIndex,
                    ),
                )
            }
        }
        engine.installClassifiedDictionariesForTesting(loaded)
        return loaded.keys
    }

    private class InMemoryUserWordDao(
        initialWords: List<UserWord> = emptyList(),
    ) : UserWordDao {
        private val entries = ArrayList(initialWords)
        private val liveData = MutableLiveData<List<UserWord>>(entries.sortedBy { it.reading })

        override suspend fun editEntry(entry: UserWord): Int {
            val idx = entries.indexOfFirst { it.id == entry.id }
            if (idx < 0) return 0
            entries[idx] = entry
            return 1
        }

        override suspend fun insertStrict(entry: UserWord) {
            entries.add(entry)
        }

        override fun getAll(): LiveData<List<UserWord>> = liveData

        override suspend fun getAllSuspend(): List<UserWord> =
            entries.sortedBy { it.reading }

        override fun searchByReadingPrefix(prefix: String): LiveData<List<UserWord>> =
            MutableLiveData(entries.filter { it.reading.startsWith(prefix, ignoreCase = true) }.sortedBy { it.reading })

        override suspend fun searchByReadingPrefixSuspend(prefix: String, limit: Int): List<UserWord> =
            entries
                .filter { it.reading.startsWith(prefix, ignoreCase = true) }
                .sortedWith(compareBy<UserWord> { it.posScore }.thenBy { it.reading.length }.thenByDescending { it.id })
                .take(limit)

        override suspend fun searchByReadingExactSuspend(reading: String): List<UserWord> =
            entries.filter { it.reading == reading }

        override suspend fun existsDuplicateForUpdate(word: String, reading: String, excludeId: Int): Boolean =
            entries.any { it.word == word && it.reading == reading && it.id != excludeId }

        override suspend fun commonPrefixSearchInUserDict(inputStr: String): List<UserWord> =
            entries.filter { inputStr.startsWith(it.reading) }.sortedByDescending { it.reading.length }

        override suspend fun insert(userWord: UserWord) {
            entries.add(userWord)
        }

        override suspend fun insertAll(words: List<UserWord>) {
            entries.addAll(words)
        }

        override suspend fun update(userWord: UserWord) {
            editEntry(userWord)
        }

        override suspend fun delete(id: Int) {
            entries.removeAll { it.id == id }
        }

        override suspend fun deleteAll() {
            entries.clear()
        }
    }

    private fun createEmptyUserDict(): UserDictionaryRepository {
        val repo = UserDictionaryRepository(InMemoryUserWordDao())
        runBlocking { repo.warmConversionSnapshot() }
        return repo
    }

    private fun createPopulatedUserDict(words: List<UserWord>): UserDictionaryRepository {
        val repo = UserDictionaryRepository(InMemoryUserWordDao(words))
        runBlocking { repo.warmConversionSnapshot() }
        return repo
    }

    private fun List<Candidate>.fingerprintWithCategories(): List<String> = map {
        val cats = it.dictionaryCategories.sorted().joinToString(",")
        "${it.string}|${it.type}|${it.length}|${it.score}|${it.yomi}|${it.leftId}|${it.rightId}|${it.correctionMask}|${it.tailIncompleteSignal}|cats=[$cats]"
    }

    private fun ChunkLattice?.fingerprint(): String {
        if (this == null) return "NULL"
        val sb = StringBuilder()
        sb.append("L=").append(length).append("|tp=").append(tailPredActive).append("|chunks=").append(chunks.size)
        for ((idx, chunkCands) in chunks.withIndex()) {
            sb.append("\n  [").append(idx).append("] n=").append(chunkCands.size)
            for (cand in chunkCands) {
                sb.append(" (").append(cand.surface).append("|y=").append(cand.yomi)
                    .append("|c=").append(cand.internalCost)
                    .append("|l=").append(cand.leftId).append("|r=").append(cand.rightId)
                    .append("|cm=").append(cand.correctionMask)
                    .append("|src=").append(cand.sourceMask).append("|ti=").append(cand.tailIncompleteSignal)
                    .append("|tp=").append(cand.isTailPred)
                    .append("|cats=").append(cand.categories.sorted().joinToString(",")).append(")")
            }
        }
        sb.append("\n  bos=").append(bosCosts.contentToString())
        sb.append("\n  eos=").append(eosCosts.contentToString())
        sb.append("\n  bnd=").append(boundaryCosts.joinToString(";") { it.contentToString() })
        return sb.toString()
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    @Test
    fun classifiedDictionariesAndEnglishReadingMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        engine.setDictionaryBinaryReader(reader)
        engine.initializeEnglishReadingStateFromCurrentSources()
        val enabledCategories = installBundledClassifiedDictionaries(
            engine,
            setOf(
                DictionaryCategory.CLASSIFIED_STATION,
                DictionaryCategory.CLASSIFIED_PLACE,
                DictionaryCategory.CLASSIFIED_ADDRESS,
                DictionaryCategory.CLASSIFIED_CHARACTER,
                DictionaryCategory.CLASSIFIED_FACILITY_EDUCATION_UNIVERSITY,
                DictionaryCategory.CLASSIFIED_FACILITY_CULTURAL_MUSEUM,
            ),
        )
        assertTrue("Expected production classified dictionaries to load", enabledCategories.size >= 4)
        assertTrue("Expected English reading dictionary to load", engine.isEnglishReadingDictionaryLoaded())
        val userDict = createPopulatedUserDict(
            listOf(
                UserWord(word = "新宿", reading = "しんじゅく", posIndex = 0, posScore = 1500),
                UserWord(word = "東京駅", reading = "とうきょうえき", posIndex = 0, posScore = 1500),
            )
        )
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val cases = listOf(
            "しんじゅくえきにいきました",
            "とうきょうえきであぷりをひらく",
            "ぐーぐるでけんさくする",
            "きょうはいい天気です",
        )

        for (bunsetsu in listOf(false, true)) {
            for (sentence in cases) {
                val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                try {
                    val steps = (1..sentence.length).map { sentence.substring(0, it) } +
                        ((sentence.length - 1) downTo 1).map { sentence.substring(0, it) }
                    for (prefix in steps) {
                        val req = KanaKanjiQueryRequest(
                            input = prefix,
                            mode = CandidateQueryMode.NO_TAB_DEFAULT,
                            bunsetsuSeparation = bunsetsu,
                            n = 12,
                            enabledDictionaryCategories = enabledCategories,
                            userDictionaryRepository = userDict,
                            learnRepository = null,
                            omissionSearchEnabled = true,
                            typoCorrectionJapaneseFlickEnabled = true,
                            typoCorrectionQwertyEnglishEnabled = false,
                            typoCorrectionOffsetScore = 3000,
                            omissionSearchOffsetScore = 1900,
                            beamWidth = 20,
                            predictionConfig = predOn,
                            collectCandidateSegments = true,
                        )
                        ConverterNativeBridge.disableResidentSessionForTest = true
                        val expected = kotlinSession.query(req)

                        ConverterNativeBridge.disableResidentSessionForTest = false
                        val actual = nativeSession.query(req)

                        assertTrue(
                            "Resident session MUST hit with classified dicts + englishReading (bunsetsu=$bunsetsu) on '$prefix'",
                            nativeSession.lastResidentExactHit(),
                        )
                        assertEquals(
                            "Classified+EnglishReading parity mismatch (bunsetsu=$bunsetsu) on '$prefix'",
                            expected.candidates.fingerprintWithCategories(),
                            actual.candidates.fingerprintWithCategories(),
                        )
                    }
                } finally {
                    kotlinSession.close()
                    nativeSession.close()
                }
            }
        }
    }

    @Test
    fun mixedAsciiDigitsSymbolsSpacesAndLongInputsMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        val userDict = createEmptyUserDict()
        val predOff = PredictionConfig(japanesePredictionEnabled = false)

        // Include all-ASCII, ASCII runs inside kana, digits, fullwidth ASCII, whitespace, symbols
        val incrementalCases = listOf(
            "hello",
            "10がつ3じにいきます",
            "2026ねんのよてい",
            "iPhoneでAPIのせつめい",
            "gitのPRをマージする",
            "ＡＢＣのテスト",
            "きょう は てすと",
            "こんにちは！せかい",
        )

        for (sentence in incrementalCases) {
            val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                // Forward typing 1..L + backspace L-1..1 to stress ASCII run rollback across boundaries
                val steps = (1..sentence.length).map { sentence.substring(0, it) } +
                    ((sentence.length - 1) downTo 1).map { sentence.substring(0, it) }
                for ((stepIdx, prefix) in steps.withIndex()) {
                    val req = KanaKanjiQueryRequest(
                        input = prefix,
                        mode = CandidateQueryMode.CONVERSION,
                        bunsetsuSeparation = true,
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
                        collectCandidateSegments = true,
                    )
                    ConverterNativeBridge.disableResidentSessionForTest = true
                    val expected = kotlinSession.query(req)

                    ConverterNativeBridge.disableResidentSessionForTest = false
                    val actual = nativeSession.query(req)

                    assertTrue(
                        "Resident session MUST hit for mixed/ASCII input '$prefix' (step=$stepIdx)",
                        nativeSession.lastResidentExactHit(),
                    )
                    assertEquals(
                        "Mixed/ASCII parity mismatch on '$prefix' (step=$stepIdx)",
                        expected.candidates.fingerprintWithCategories(),
                        actual.candidates.fingerprintWithCategories(),
                    )
                }
            } finally {
                kotlinSession.close()
                nativeSession.close()
            }
        }

        // Multi-char UserDict completion over non-dictionary prefix chars (emoji surrogate pair + symbol):
        // verifies 1-char UNKNOWN fallback removal on append and restoration on backspace.
        val specialUserDict = createPopulatedUserDict(
            listOf(
                UserWord(word = "笑顔", reading = "\uD83D\uDE00", posIndex = 0, posScore = 1500),
                UserWord(word = "スター", reading = "★てすと", posIndex = 0, posScore = 1500),
            )
        )
        for (specialSentence in listOf("\uD83D\uDE00です", "★てすとです")) {
            val spKotlin = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
            val spNative = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                val steps = (1..specialSentence.length).map { specialSentence.substring(0, it) } +
                    ((specialSentence.length - 1) downTo 1).map { specialSentence.substring(0, it) }
                for (prefix in steps) {
                    val req = KanaKanjiQueryRequest(
                        input = prefix,
                        mode = CandidateQueryMode.CONVERSION,
                        bunsetsuSeparation = true,
                        n = 8,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = specialUserDict,
                        learnRepository = null,
                        omissionSearchEnabled = false,
                        typoCorrectionJapaneseFlickEnabled = false,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = predOff,
                    )
                    ConverterNativeBridge.disableResidentSessionForTest = true
                    val expected = spKotlin.query(req)

                    ConverterNativeBridge.disableResidentSessionForTest = false
                    val actual = spNative.query(req)

                    assertTrue("Resident session MUST hit for special UserDict input '$prefix'", spNative.lastResidentExactHit())
                    assertEquals(
                        "Special UserDict UNKNOWN-removal parity mismatch on '$prefix'",
                        expected.candidates.fingerprintWithCategories(),
                        actual.candidates.fingerprintWithCategories(),
                    )
                }
            } finally {
                spKotlin.close()
                spNative.close()
            }
        }

        // Long input (> 255 chars; previously fell back to Kotlin at length > 255)
        val longInput = "きょうはいいてんきですね。".repeat(22) // 286 chars
        assertTrue(longInput.length > 255)
        val longKotlin = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val longNative = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            val req = KanaKanjiQueryRequest(
                input = longInput,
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
                beamWidth = 20,
                predictionConfig = predOff,
            )
            ConverterNativeBridge.disableResidentSessionForTest = true
            val expected = longKotlin.query(req)

            ConverterNativeBridge.disableResidentSessionForTest = false
            val actual = longNative.query(req)

            assertTrue("Resident session MUST hit for >255 char input (len=${longInput.length})", longNative.lastResidentExactHit())
            assertEquals(
                "Long input (>255) parity mismatch",
                expected.candidates.fingerprintWithCategories(),
                actual.candidates.fingerprintWithCategories(),
            )
        } finally {
            longKotlin.close()
            longNative.close()
        }
    }

    @Test
    fun chunkLatticeExtractionMatchesKotlinBitExactlyInBothModes() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        engine.setDictionaryBinaryReader(reader)
        engine.initializeEnglishReadingStateFromCurrentSources()
        val enabledCategories = installBundledClassifiedDictionaries(
            engine,
            setOf(
                DictionaryCategory.CLASSIFIED_STATION,
                DictionaryCategory.CLASSIFIED_PLACE,
                DictionaryCategory.CLASSIFIED_ADDRESS,
                DictionaryCategory.CLASSIFIED_CHARACTER,
            ),
        )
        assertTrue("Expected classified dictionaries loaded for ChunkLattice test", enabledCategories.isNotEmpty())
        val userDict = createEmptyUserDict()
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val sentences = listOf(
            "きょうはいいてんきですね",
            "わたしはがっこうにいきました",
            "かんじへんかんのせいどをかくにんしています",
            "あしたはあめがふるかもしれません",
            "しんじゅくえきでともだちとあった",
        )

        for (mode in listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.CONVERSION)) {
            for (bunsetsu in listOf(false, true)) {
                for (sentence in sentences) {
                    val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    try {
                        val lengthsToCheck = buildList {
                            if (sentence.length >= 10) add(9)
                            if (sentence.length >= 13) add(12)
                            add(sentence.length)
                        }.distinct()
                        for (len in lengthsToCheck) {
                            val sub = sentence.substring(0, len)
                            val req = KanaKanjiQueryRequest(
                                input = sub,
                                mode = mode,
                                bunsetsuSeparation = bunsetsu,
                                n = 12,
                                enabledDictionaryCategories = enabledCategories,
                                userDictionaryRepository = userDict,
                                learnRepository = null,
                                omissionSearchEnabled = true,
                                typoCorrectionJapaneseFlickEnabled = true,
                                typoCorrectionQwertyEnglishEnabled = false,
                                typoCorrectionOffsetScore = 3000,
                                omissionSearchOffsetScore = 1900,
                                beamWidth = 20,
                                predictionConfig = predOn,
                                collectCandidateSegments = true,
                                collectChunkLattice = true,
                            )
                            ConverterNativeBridge.disableResidentSessionForTest = true
                            val expected = kotlinSession.query(req)

                            ConverterNativeBridge.disableResidentSessionForTest = false
                            val actual = nativeSession.query(req)

                            assertTrue(
                                "Resident session MUST hit with collectChunkLattice=true (mode=$mode, bunsetsu=$bunsetsu, input='$sub')",
                                nativeSession.lastResidentExactHit(),
                            )
                            if (len == sentence.length) {
                                assertNotNull(
                                    "ChunkLattice MUST be populated for '$sub' in mode=$mode",
                                    actual.chunkLattice,
                                )
                            }
                            assertEquals(
                                "Candidate parity mismatch with collectChunkLattice=true (mode=$mode, bunsetsu=$bunsetsu, input='$sub')",
                                expected.candidates.fingerprintWithCategories(),
                                actual.candidates.fingerprintWithCategories(),
                            )
                            assertEquals(
                                "ChunkLattice parity mismatch (mode=$mode, bunsetsu=$bunsetsu, input='$sub')",
                                expected.chunkLattice.fingerprint(),
                                actual.chunkLattice.fingerprint(),
                            )
                        }
                    } finally {
                        kotlinSession.close()
                        nativeSession.close()
                    }
                }
            }
        }
    }

    @Test
    fun customNgramRuleScorerAndEmptyNgramRuleScorerMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val customScorer = NgramRuleScorer(
            rules = listOf(
                NgramRule(
                    nodes = listOf(NodeFeature(word = "今日"), NodeFeature(word = "は")),
                    adjustment = -2500,
                ),
                NgramRule(
                    nodes = listOf(
                        NodeFeature(word = "天気"),
                        NodeFeature(word = "です"),
                        NodeFeature(word = "ね"),
                    ),
                    adjustment = -1800,
                ),
            )
        )
        val emptyScorer = NgramRuleScorer(emptyList())
        val defaultScorer = NgramRuleScorer.createDefault()

        var activeScorer: NgramRuleScorer = customScorer
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
            ngramRuleScorerProvider = { activeScorer },
        )
        val userDict = createEmptyUserDict()
        val predOff = PredictionConfig(japanesePredictionEnabled = false)

        val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            // Test switching custom -> empty -> default dynamically on the SAME session!
            for ((label, scorer) in listOf(
                "custom" to customScorer,
                "empty" to emptyScorer,
                "default" to defaultScorer,
            )) {
                activeScorer = scorer
                for (input in listOf("きょうはいいてんきですね", "いいてんきですね", "きょうはあめです")) {
                    val req = KanaKanjiQueryRequest(
                        input = input,
                        mode = CandidateQueryMode.CONVERSION,
                        bunsetsuSeparation = true,
                        n = 10,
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
                    )
                    ConverterNativeBridge.disableResidentSessionForTest = true
                    val expected = kotlinSession.query(req)

                    ConverterNativeBridge.disableResidentSessionForTest = false
                    val actual = nativeSession.query(req)

                    assertTrue("Resident session MUST hit for scorer=$label input='$input'", nativeSession.lastResidentExactHit())
                    assertEquals(
                        "NgramRuleScorer parity mismatch (scorer=$label, input='$input')",
                        expected.candidates.fingerprintWithCategories(),
                        actual.candidates.fingerprintWithCategories(),
                    )
                }
            }
        } finally {
            kotlinSession.close()
            nativeSession.close()
        }
    }

    @Test
    fun systemUserPredictionDictionaryAndViterbiNBestOnlyMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )

        // Materialize a real system_user_dictionary in context.filesDir using bundled emoji/reading_correction dat files
        // or reading_correction triple if available, to exercise loadSystemUserDictionaryFromFiles() end-to-end.
        val assetsRoot = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
        val sysUserDir = File(context.filesDir, "system_user_dictionary").apply { mkdirs() }
        File(assetsRoot, "kotowaza/yomi_kotowaza.dat").copyTo(File(sysUserDir, "yomi_system_user_dictionary.dat"), overwrite = true)
        File(assetsRoot, "kotowaza/tango_kotowaza.dat").copyTo(File(sysUserDir, "tango_system_user_dictionary.dat"), overwrite = true)
        File(assetsRoot, "kotowaza/token_kotowaza.dat").copyTo(File(sysUserDir, "token_system_user_dictionary.dat"), overwrite = true)
        File(assetsRoot, "pos_table.dat").copyTo(File(sysUserDir, "pos_table_system_user_dictionary.dat"), overwrite = true)
        engine.loadSystemUserDictionaryFromFiles(context)
        assertTrue("Expected systemUserPredictionDictionary to be initialized", engine.isSystemUserDictionaryInitialized())

        val userDict = createEmptyUserDict()
        val predOff = PredictionConfig(japanesePredictionEnabled = false)

        val cases = listOf(
            "さるもきからおちる",
            "いぬもあるけばぼうにあたる",
            "きょうはいいてんきですね",
            "かつこえにいきます",
        )

        val kotlinSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        val nativeSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
        try {
            for (sentence in cases) {
                val req = KanaKanjiQueryRequest(
                    input = sentence,
                    mode = CandidateQueryMode.CONVERSION,
                    bunsetsuSeparation = true,
                    n = 10,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    omissionSearchEnabled = true,
                    typoCorrectionJapaneseFlickEnabled = true,
                    typoCorrectionQwertyEnglishEnabled = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    predictionConfig = predOff,
                )
                ConverterNativeBridge.disableResidentSessionForTest = true
                val expected = kotlinSession.query(req)

                ConverterNativeBridge.disableResidentSessionForTest = false
                val actual = nativeSession.query(req)

                assertTrue(
                    "Resident session MUST hit with systemUserPredictionDictionary on '$sentence'",
                    nativeSession.lastResidentExactHit(),
                )
                assertEquals(
                    "systemUserPredictionDictionary parity mismatch on '$sentence'",
                    expected.candidates.fingerprintWithCategories(),
                    actual.candidates.fingerprintWithCategories(),
                )
            }

            // Also verify queryViterbiNBestOnly (Layer B verifier path) bit-exact parity across reading variants
            val variants = listOf(
                "きょうはいいてんき",
                "きょうはいいてんぎ",
                "きょうはいいでんき",
                "がっこうにいきます",
                "かつこえにいきます",
            )
            for (v in variants) {
                ConverterNativeBridge.disableResidentSessionForTest = true
                val expected = engine.getViterbiNBestOnly(
                    input = v,
                    n = 3,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = false,
                    enableTypoCorrectionJapaneseFlick = false,
                    beamWidth = 6,
                )
                ConverterNativeBridge.disableResidentSessionForTest = false
                val actual = nativeSession.queryViterbiNBestOnly(
                    input = v,
                    n = 3,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = false,
                    enableTypoCorrectionJapaneseFlick = false,
                    beamWidth = 6,
                )
                assertTrue("Resident session MUST hit in queryViterbiNBestOnly on '$v'", engine.lastResidentExactHit)
                assertEquals(
                    "queryViterbiNBestOnly parity mismatch on '$v'",
                    expected.fingerprintWithCategories(),
                    actual.fingerprintWithCategories(),
                )
            }
            // Verify cold-start expectedRevision >= 1 never causes spurious CancellationException
            val coldSession = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
            try {
                ConverterNativeBridge.disableResidentSessionForTest = false
                val r1 = coldSession.query(
                    KanaKanjiQueryRequest(
                        input = "きょうはいいてんきですね",
                        mode = CandidateQueryMode.NO_TAB_DEFAULT,
                        bunsetsuSeparation = true,
                        n = 12,
                        enabledDictionaryCategories = emptySet(),
                        userDictionaryRepository = userDict,
                        learnRepository = null,
                        omissionSearchEnabled = true,
                        typoCorrectionJapaneseFlickEnabled = true,
                        typoCorrectionQwertyEnglishEnabled = false,
                        typoCorrectionOffsetScore = 3000,
                        omissionSearchOffsetScore = 1900,
                        beamWidth = 20,
                        predictionConfig = predOff,
                        expectedRevision = 1L,
                    )
                )
                assertTrue("Cold-start query with expectedRevision=1L must succeed", r1.candidates.isNotEmpty())
                assertTrue("Cold-start query with expectedRevision=1L must hit resident", coldSession.lastResidentExactHit())
            } finally {
                coldSession.close()
            }

            // Also verify queryViterbiNBestOnly after session.close() returns emptyList safely (zero handle leak)
            nativeSession.close()
            val afterClose = nativeSession.queryViterbiNBestOnly(
                input = "きょうはいいてんき",
                n = 3,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userDict,
                learnRepository = null,
                beamWidth = 6,
            )
            assertTrue("Closed session queryViterbiNBestOnly must return emptyList", afterClose.isEmpty())
        } finally {
            kotlinSession.close()
            nativeSession.close()
            engine.releaseSystemUserDictionary()
            sysUserDir.deleteRecursively()
        }
    }

    @Test
    fun benchmarkAllEliminatedFallbackWorkloadsBeforeVsAfter() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = productionDictionaryReader()
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))

        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        engine.setDictionaryBinaryReader(reader)
        engine.initializeEnglishReadingStateFromCurrentSources()
        val enabledCategories = installBundledClassifiedDictionaries(
            engine,
            setOf(
                DictionaryCategory.CLASSIFIED_STATION,
                DictionaryCategory.CLASSIFIED_PLACE,
                DictionaryCategory.CLASSIFIED_ADDRESS,
                DictionaryCategory.CLASSIFIED_CHARACTER,
                DictionaryCategory.CLASSIFIED_FACILITY_EDUCATION_UNIVERSITY,
                DictionaryCategory.CLASSIFIED_FACILITY_CULTURAL_MUSEUM,
            ),
        )
        assertTrue("Expected classified dictionaries loaded for benchmark", enabledCategories.size >= 4)
        val userDict = createEmptyUserDict()
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        val sentences = listOf(
            "しんじゅくえきでiPhoneのAPIをせつめいしてあたらしいほんをよみました",
            "きょうは2026ねんのよていをかくにんしながらかふぇでおひるごはんをたべた",
            "かんじへんかんのせいどをちょうぶんでもかくにんしています",
        )

        val threadMx = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        val tid = Thread.currentThread().id

        suspend fun measureScenario(
            label: String,
            disableResident: Boolean,
            categories: Set<DictionaryCategory>,
            collectChunkLattice: Boolean,
        ) {
            ConverterNativeBridge.disableResidentSessionForTest = disableResident
            val latenciesMs = ArrayList<Double>(256)
            var peakNativeBytes = 0L
            var totalJvmAllocBytes = 0L
            var totalQueries = 0
            var residentHits = 0

            // Warmup all representative sentence structures (ASCII, digits, pure kana) before timing
            for (sentence in sentences) {
                val warm = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                try {
                    for (i in 1..sentence.length) {
                        warm.query(
                            KanaKanjiQueryRequest(
                                input = sentence.substring(0, i),
                                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                bunsetsuSeparation = true,
                                n = 12,
                                enabledDictionaryCategories = categories,
                                userDictionaryRepository = userDict,
                                learnRepository = null,
                                omissionSearchEnabled = true,
                                typoCorrectionJapaneseFlickEnabled = true,
                                typoCorrectionQwertyEnglishEnabled = false,
                                typoCorrectionOffsetScore = 3000,
                                omissionSearchOffsetScore = 1900,
                                beamWidth = 20,
                                predictionConfig = predOn,
                                collectCandidateSegments = true,
                                collectChunkLattice = collectChunkLattice,
                            )
                        )
                    }
                } finally {
                    warm.close()
                }
            }
            System.gc()

            repeat(2) {
                for (sentence in sentences) {
                    val session = KanaKanjiConversionSession(engine, ConversionBackend.INCREMENTAL_SESSION)
                    try {
                        for (i in 1..sentence.length) {
                            val prefix = sentence.substring(0, i)
                            val allocBefore = threadMx?.getThreadAllocatedBytes(tid) ?: 0L
                            val t0 = System.nanoTime()
                            session.query(
                                KanaKanjiQueryRequest(
                                    input = prefix,
                                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                    bunsetsuSeparation = true,
                                    n = 12,
                                    enabledDictionaryCategories = categories,
                                    userDictionaryRepository = userDict,
                                    learnRepository = null,
                                    omissionSearchEnabled = true,
                                    typoCorrectionJapaneseFlickEnabled = true,
                                    typoCorrectionQwertyEnglishEnabled = false,
                                    typoCorrectionOffsetScore = 3000,
                                    omissionSearchOffsetScore = 1900,
                                    beamWidth = 20,
                                    predictionConfig = predOn,
                                    collectCandidateSegments = true,
                                    collectChunkLattice = collectChunkLattice,
                                )
                            )
                            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                            val allocAfter = threadMx?.getThreadAllocatedBytes(tid) ?: 0L
                            latenciesMs.add(elapsedMs)
                            totalJvmAllocBytes += (allocAfter - allocBefore).coerceAtLeast(0L)
                            totalQueries++
                            if (session.lastResidentExactHit()) residentHits++
                            val resMem = session.lastResidentMemoryBytes()
                            if (resMem > peakNativeBytes) peakNativeBytes = resMem
                        }
                    } finally {
                        session.close()
                    }
                }
            }

            latenciesMs.sort()
            println(
                String.format(
                    Locale.US,
                    "ZERO_FALLBACK_BENCH[%s] queries=%d residentHits=%d | avg=%.3fms p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms | jvmAlloc=%.1fKiB/query nativePeak=%.1fKiB",
                    label,
                    totalQueries,
                    residentHits,
                    latenciesMs.average(),
                    percentile(latenciesMs, 0.50),
                    percentile(latenciesMs, 0.95),
                    percentile(latenciesMs, 0.99),
                    latenciesMs.lastOrNull() ?: 0.0,
                    totalJvmAllocBytes / 1024.0 / totalQueries.coerceAtLeast(1),
                    peakNativeBytes / 1024.0,
                )
            )
            if (!disableResident) {
                assertEquals("Expected 100% resident hits for $label", totalQueries, residentHits)
            }
        }

        // Scenario A: Classified dicts + Mixed ASCII/Digits + ChunkLattice (Nazuna beam) + FlickTypo + SystemNgram
        measureScenario(
            label = "BEFORE_KotlinFallback_Classified_Mixed_ChunkLattice",
            disableResident = true,
            categories = enabledCategories,
            collectChunkLattice = true,
        )
        measureScenario(
            label = "AFTER_ResidentCpp_Classified_Mixed_ChunkLattice",
            disableResident = false,
            categories = enabledCategories,
            collectChunkLattice = true,
        )

        // Scenario B: Pure ChunkLattice (Nazuna beam) + Mixed ASCII/Digits without classified dicts
        measureScenario(
            label = "BEFORE_KotlinFallback_Mixed_ChunkLattice",
            disableResident = true,
            categories = emptySet(),
            collectChunkLattice = true,
        )
        measureScenario(
            label = "AFTER_ResidentCpp_Mixed_ChunkLattice",
            disableResident = false,
            categories = emptySet(),
            collectChunkLattice = true,
        )
    }
}
