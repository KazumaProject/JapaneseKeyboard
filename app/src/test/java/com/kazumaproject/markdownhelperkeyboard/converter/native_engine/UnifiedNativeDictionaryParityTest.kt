package com.kazumaproject.markdownhelperkeyboard.converter.native_engine

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionAggressiveness
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnifiedNativeDictionaryParityTest {

    @Before
    fun setUp() {
        ConverterNativeBridge.keepJavaCopiesForTest = true
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.disableNativeSystemNgramForTest = false
    }

    @After
    fun tearDown() {
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        ConverterNativeBridge.disableResidentSessionForTest = false
        ConverterNativeBridge.disableNativeSystemNgramForTest = false
        ConverterNativeBridge.keepJavaCopiesForTest = false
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

    private fun createUserDict(words: List<UserWord> = emptyList()): UserDictionaryRepository {
        val repo = UserDictionaryRepository(InMemoryUserWordDao(words))
        runBlocking { repo.warmConversionSnapshot() }
        return repo
    }

    private fun createProductionBackedEngine(
        context: Context,
        reader: DictionaryBinaryReader,
    ): KanaKanjiEngine {
        SystemNgramRuntime.install(SystemNgramAssetLoader.load(context))
        val matrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(
            connectionMatrix = matrix,
            systemNgramDictionaryProvider = SystemNgramRuntime::current,
        )
        engine.setDictionaryBinaryReader(reader)
        engine.applyDictionaryOverrideState(context)
        return engine
    }

    private fun List<Candidate>.fingerprint(): List<String> = map { c ->
        val cats = c.dictionaryCategories.map { it.name }.joinToString(",")
        val origins = c.dictionaryOrigins.map { it.name }.sorted().joinToString(",")
        val segs = c.conversionSegments.joinToString(";") { it.toString() }
        "${c.string}|t=${c.type}|len=${c.length}|full=${c.fullLength}|eff=${c.effectiveLength}|sc=${c.score}|y=${c.yomi}|l=${c.leftId}|r=${c.rightId}|cm=${c.correctionMask}|ti=${c.tailIncompleteSignal}|su=${c.standaloneUnigramMatched}|ms=${c.isManualLearnedScore}|orig=[$origins]|cats=[$cats]|segs=[$segs]"
    }

    private fun BunsetsuCandidateResult.fingerprint(): String = buildString {
        append("cands=").append(candidates.fingerprint().joinToString("\n  "))
        append("\nsplits=").append(splitPatterns.joinToString(";") { it.joinToString(",") })
        append("\nprimary=").append(primarySplitPositions.joinToString(","))
        val returnedLatticeStrings = candidates
            .asSequence()
            .filter {
                it.fullLength >= 0 &&
                    (it.type == 1.toByte() || it.type == 5.toByte() || it.type == 29.toByte() ||
                        it.type == 30.toByte() || it.type == 31.toByte())
            }
            .map { it.string }
            .toSet()
        append("\nbyReturnedLatticeStr=").append(
            returnedLatticeStrings
                .sorted()
                .mapNotNull { s -> splitPatternByCandidateString[s]?.let { "$s->[${it.joinToString(",")}]" } }
                .joinToString(";")
        )
    }

    private fun Map<String, List<CandidateConversionSegment>>.fingerprintForCandidates(
        returnedCandidates: List<Candidate>,
    ): String {
        val returnedLatticeStrings = returnedCandidates
            .asSequence()
            .filter {
                it.fullLength >= 0 &&
                    (it.type == 1.toByte() || it.type == 5.toByte() || it.type == 29.toByte() ||
                        it.type == 30.toByte() || it.type == 31.toByte())
            }
            .map { it.string }
            .toSet()
        return entries
            .filter { it.key in returnedLatticeStrings }
            .sortedBy { it.key }
            .joinToString("\n") { (k, v) ->
                "$k => " + v.joinToString(";") { it.toString() }
            }
    }

    private fun ChunkLattice?.fingerprint(): String {
        if (this == null) return "NULL"
        return buildString {
            append("L=").append(length).append("|tp=").append(tailPredActive).append("|chunks=").append(chunks.size)
            for ((idx, chunkCands) in chunks.withIndex()) {
                append("\n  [").append(idx).append("] n=").append(chunkCands.size)
                for (cand in chunkCands) {
                    append(" (").append(cand.surface).append("|y=").append(cand.yomi)
                        .append("|c=").append(cand.internalCost)
                        .append("|l=").append(cand.leftId).append("|r=").append(cand.rightId)
                        .append("|cm=").append(cand.correctionMask)
                        .append("|src=").append(cand.sourceMask).append("|ti=").append(cand.tailIncompleteSignal)
                        .append("|tp=").append(cand.isTailPred)
                        .append("|cats=").append(cand.categories.map { it.name }.joinToString(",")).append(")")
                }
            }
            append("\n  bos=").append(bosCosts.contentToString())
            append("\n  eos=").append(eosCosts.contentToString())
            append("\n  bnd=").append(boundaryCosts.joinToString(";") { it.contentToString() })
        }
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private suspend fun assertAllSixEntrypointsMatch(
        label: String,
        kotlinEngine: KanaKanjiEngine,
        nativeEngine: KanaKanjiEngine,
        input: String,
        n: Int = 12,
        categories: Set<DictionaryCategory> = emptySet(),
        userDict: UserDictionaryRepository,
        learnRepo: LearnRepository? = null,
        learningStrength: LearningStrength = LearningStrength.HIGH,
        omission: Boolean = true,
        flickTypo: Boolean = true,
        predictionConfig: PredictionConfig = PredictionConfig(),
        spatialPriors: List<SpatialCharPrior?>? = null,
        kotlinState: KanaKanjiEngine.IncrementalSessionState? = null,
        nativeState: KanaKanjiEngine.IncrementalSessionState? = null,
    ) {
        suspend fun <T> compareSingle(
            entryName: String,
            collectCheck: Boolean = true,
            block: suspend (
                KanaKanjiEngine,
                KanaKanjiEngine.IncrementalSessionState?,
                MutableMap<String, List<CandidateConversionSegment>>,
                ((ChunkLattice) -> Unit),
            ) -> T,
            extractCandidates: (T) -> List<Candidate>,
            format: (T) -> Any,
        ) {
            val kSegs = LinkedHashMap<String, List<CandidateConversionSegment>>()
            var kChunk: ChunkLattice? = null
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            val expected = block(kotlinEngine, kotlinState, kSegs) { kChunk = it }

            val nSegs = LinkedHashMap<String, List<CandidateConversionSegment>>()
            var nChunk: ChunkLattice? = null
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            val actual = block(nativeEngine, nativeState, nSegs) { nChunk = it }

            assertEquals(
                "[$label][$entryName] candidate mismatch on '$input'",
                format(expected),
                format(actual),
            )
            if (collectCheck) {
                val returnedCands = extractCandidates(expected)
                assertEquals(
                    "[$label][$entryName] segment collector mismatch on '$input'",
                    kSegs.fingerprintForCandidates(returnedCands),
                    nSegs.fingerprintForCandidates(returnedCands),
                )
                assertEquals(
                    "[$label][$entryName] chunkLattice mismatch on '$input'",
                    kChunk.fingerprint(),
                    nChunk.fingerprint(),
                )
            }
        }

        compareSingle(
            entryName = "getCandidatesOriginal",
            block = { eng, st, segs, cl ->
                eng.getCandidatesOriginal(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it },
            format = { it.fingerprint() },
        )

        compareSingle(
            entryName = "getCandidatesOriginalWithBunsetsu",
            block = { eng, st, segs, cl ->
                eng.getCandidatesOriginalWithBunsetsu(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it.candidates },
            format = { it.fingerprint() },
        )

        compareSingle(
            entryName = "getCandidates",
            block = { eng, st, segs, cl ->
                eng.getCandidates(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it },
            format = { it.fingerprint() },
        )

        compareSingle(
            entryName = "getCandidatesWithBunsetsuSeparation",
            block = { eng, st, segs, cl ->
                eng.getCandidatesWithBunsetsuSeparation(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it.candidates },
            format = { it.fingerprint() },
        )

        compareSingle(
            entryName = "getCandidatesWithoutPrediction",
            block = { eng, st, segs, cl ->
                eng.getCandidatesWithoutPrediction(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it },
            format = { it.fingerprint() },
        )

        compareSingle(
            entryName = "getCandidatesWithoutPredictionWithBunsetsu",
            block = { eng, st, segs, cl ->
                eng.getCandidatesWithoutPredictionWithBunsetsu(
                    input = input,
                    n = n,
                    enabledDictionaryCategories = categories,
                    userDictionaryRepository = userDict,
                    learnRepository = learnRepo,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    beamWidth = 20,
                    incrementalSessionState = st,
                    predictionConfig = predictionConfig,
                    candidateSegmentCollector = segs,
                    isOmissionSearchEnable = omission,
                    enableTypoCorrectionJapaneseFlick = flickTypo,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = cl,
                    learningStrength = learningStrength,
                )
            },
            extractCandidates = { it.candidates },
            format = { it.fingerprint() },
        )
    }

    @Test
    fun allSixEntrypointsStatefulAndStatelessMatchPureKotlinBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)

        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val kotlinEngine = createProductionBackedEngine(context, readerK)
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val nativeEngine = createProductionBackedEngine(context, readerN)

        val userDict = createUserDict()
        val predOn = PredictionConfig(
            japanesePredictionEnabled = true,
            aggressiveness = PredictionAggressiveness.STANDARD,
        )

        // 1. Stateless queries across L==1, L>=2, ASCII, full-width ASCII, digits, full-width digits, mixed
        val statelessCases = listOf(
            "あ",
            "き",
            "1",
            "a",
            "…",
            "きょう",
            "apple",
            "iPhone",
            "ＡＰＩ",
            "1234",
            "２０２６ねん",
            "しんじゅくえきでiPhoneのAPIを2026ねんにかくにん",
        )
        for (input in statelessCases) {
            assertAllSixEntrypointsMatch(
                label = "stateless",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = input,
                userDict = userDict,
                predictionConfig = predOn,
            )
        }

        // 2. Stateful incremental forward typing + backspace + re-type + cold mid-string paste + backspace
        // Exercises yomiPartPrefixCache hit/miss/backspace reuse AND incremental 1-step flick-typo frontiers!
        val kState = kotlinEngine.createIncrementalSessionState()
        val nState = nativeEngine.createIncrementalSessionState()
        try {
            val s1 = "きょうはいいてんきですね"
            for (i in 1..s1.length) {
                assertAllSixEntrypointsMatch(
                    label = "fwd-$i",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = s1.substring(0, i),
                    userDict = userDict,
                    predictionConfig = predOn,
                    kotlinState = kState,
                    nativeState = nState,
                )
            }
            // Backspace from 12 -> 8 -> 5, then type an alternate suffix with flick typo ("かつこえにいきます")
            for (backLen in listOf(9, 7, 5)) {
                assertAllSixEntrypointsMatch(
                    label = "bs-$backLen",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = s1.substring(0, backLen),
                    userDict = userDict,
                    predictionConfig = predOn,
                    kotlinState = kState,
                    nativeState = nState,
                )
            }
            val s2 = "きょうはかつこえにいきます"
            for (i in 5..s2.length) {
                assertAllSixEntrypointsMatch(
                    label = "retype-$i",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = s2.substring(0, i),
                    userDict = userDict,
                    predictionConfig = predOn,
                    kotlinState = kState,
                    nativeState = nState,
                )
            }
            // Cold paste L=11 -> backspace to L=7 -> append L=8..10 (lazy typo_frontier_ready_ rebuild)
            kState.reset()
            nState.reset()
            val coldSeq = listOf(
                "しんしゅくえきでまった",
                "しんしゅくえき",
                "しんしゅくえきで",
                "しんしゅくえきでま",
            )
            for ((idx, step) in coldSeq.withIndex()) {
                assertAllSixEntrypointsMatch(
                    label = "cold-paste-$idx",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = step,
                    userDict = userDict,
                    predictionConfig = predOn,
                    kotlinState = kState,
                    nativeState = nState,
                )
            }
        } finally {
            kState.close()
            nState.close()
        }

        // 3. Exercise yomiPartPrefixCache >128-entry LRU eviction deterministically
        val kanaSyllables = listOf("あ", "い", "う", "え", "お", "か", "き", "く", "け", "こ", "さ", "し", "す", "せ")
        var generated = 0
        outer@ for (a in kanaSyllables) {
            for (b in kanaSyllables) {
                val q = "$a${b}てすと"
                ConverterNativeBridge.forceKotlinFallbackForTest = true
                val exp = kotlinEngine.getCandidates(
                    input = q,
                    n = 6,
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    predictionConfig = predOn,
                ).fingerprint()
                ConverterNativeBridge.forceKotlinFallbackForTest = false
                val act = nativeEngine.getCandidates(
                    input = q,
                    n = 6,
                    userDictionaryRepository = userDict,
                    learnRepository = null,
                    isOmissionSearchEnable = false,
                    typoCorrectionOffsetScore = 3000,
                    omissionSearchOffsetScore = 1900,
                    predictionConfig = predOn,
                ).fingerprint()
                assertEquals("LRU cache eviction parity mismatch on '$q'", exp, act)
                if (++generated >= 145) break@outer
            }
        }
    }

    @Test
    fun allEightKds2SectionsTogglesAndNfkcSymbolEffectiveLengthMatchPureKotlinBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val userDict = createUserDict()
            val predAll = PredictionConfig(
                japanesePredictionEnabled = true,
                symbolEmojiEnabled = true,
                showSymbolCandidates = true,
                showEmojiCandidates = true,
                showEmoticonCandidates = true,
                aggressiveness = PredictionAggressiveness.AGGRESSIVE,
            )

            suspend fun verifyToggledState(
                stateLabel: String,
                rcOn: Boolean,
                kotowazaOn: Boolean,
                engReadingOn: Boolean,
            ) {
                store.setOptionalBundledEnabled(DictionaryCategory.READING_CORRECTION, rcOn)
                store.setOptionalBundledEnabled(DictionaryCategory.KOTOWAZA, kotowazaOn)
                store.setOptionalBundledEnabled(DictionaryCategory.ENGLISH_READING, engReadingOn)

                val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
                val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
                ConverterNativeBridge.forceKotlinFallbackForTest = true
                val kEngine = createProductionBackedEngine(context, readerK)
                ConverterNativeBridge.forceKotlinFallbackForTest = false
                val nEngine = createProductionBackedEngine(context, readerN)

                val inputs = listOf(
                    "き",             // SINGLE_KANJI + SYSTEM
                    "えがお",          // EMOJI + EMOTICON
                    "はーと",          // EMOJI + SYMBOL
                    "わらい",          // EMOTICON
                    "やじるし",        // SYMBOL
                    "…",              // NFKC half-width "..." symbol effectiveLength
                    "・・・",          // SYMBOL
                    "ふいんき",        // READING_CORRECTION ("雰囲気")
                    "いぬもあるけば",  // KOTOWAZA ("犬も歩けば棒に当たる")
                    "あいふぉん",      // ENGLISH_READING ("iPhone" case expansion & dedup)
                    "あっぷる",        // ENGLISH_READING ("Apple" / "apple" / "APPLE")
                )
                for (q in inputs) {
                    assertAllSixEntrypointsMatch(
                        label = stateLabel,
                        kotlinEngine = kEngine,
                        nativeEngine = nEngine,
                        input = q,
                        userDict = userDict,
                        omission = false,
                        flickTypo = false,
                        predictionConfig = predAll,
                    )
                }
            }

            verifyToggledState("all-on", rcOn = true, kotowazaOn = true, engReadingOn = true)
            verifyToggledState("rc-off", rcOn = false, kotowazaOn = true, engReadingOn = true)
            verifyToggledState("kotowaza-off", rcOn = true, kotowazaOn = false, engReadingOn = true)
            verifyToggledState("eng-reading-off", rcOn = false, kotowazaOn = false, engReadingOn = false)
        } finally {
            store.removeAllOverrides()
        }
    }

    @Test
    fun all141ClassifiedKdc1CategoriesProductionMmapZeroJvmHeapAndLatencyBenchmark() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val all141Categories = ClassifiedDictionaries.all.mapTo(LinkedHashSet()) { it.category }
            assertEquals("Expected 141 classified dictionary categories", 141, all141Categories.size)

            // Baseline 0-classified production native engine heap (reusing the same singleton-like reader)
            ConverterNativeBridge.keepJavaCopiesForTest = false
            val baseReader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            val baseEngine = createProductionBackedEngine(context, baseReader)
            ConverterNativeBridge.ensureEngineBundlesMaterialized(baseEngine)
            assertTrue(baseEngine.loadedClassifiedCategories().isEmpty())

            val rt = Runtime.getRuntime()
            repeat(4) {
                System.gc()
                Thread.sleep(20)
            }
            val heapBeforeBytes = rt.totalMemory() - rt.freeMemory()

            // Enable all 141 classified categories in DictionaryOverrideStore and apply on the same reader
            for (cat in all141Categories) {
                store.setOptionalBundledEnabled(cat, true)
            }
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            baseEngine.applyDictionaryOverrideState(context)
            ConverterNativeBridge.ensureEngineBundlesMaterialized(baseEngine)

            repeat(4) {
                System.gc()
                Thread.sleep(20)
            }
            val heapAfterBytes = rt.totalMemory() - rt.freeMemory()
            val heapDeltaMb = (heapAfterBytes - heapBeforeBytes).coerceAtLeast(0L) / (1024.0 * 1024.0)
            ConverterNativeBridge.keepJavaCopiesForTest = true

            // Verify all 141 categories are active WITHOUT materializing JVM TripleDictionaryData map!
            assertEquals(141, baseEngine.loadedClassifiedCategories().size)
            assertNull(
                "Native KDC1 mmap path must NOT build JVM ClassifiedDictionarySearchIndex",
                baseEngine.loadedClassifiedIndexForTesting(),
            )
            val classifiedMapField = KanaKanjiEngine::class.java.getDeclaredField("classifiedDictionaries").apply {
                isAccessible = true
            }
            assertTrue(
                "Native KDC1 mmap path must keep JVM classifiedDictionaries empty before queries",
                (classifiedMapField.get(baseEngine) as Map<*, *>).isEmpty(),
            )

            // Discover a real surface-overrides.json literalSurfaces reading if present in bundled assets
            var literalOverrideReading: String? = null
            for (spec in ClassifiedDictionaries.all) {
                val lits = baseReader.loadLiteralSurfaces(spec.category)
                if (lits.isNotEmpty()) {
                    val key = lits.keys.first()
                    val tab = key.indexOf('\t')
                    if (tab > 0) {
                        literalOverrideReading = key.substring(tab + 1)
                        break
                    }
                }
            }

            val userDict = createUserDict()
            val predOn = PredictionConfig(
                japanesePredictionEnabled = true,
                externalMozcEnabled = true,
                aggressiveness = PredictionAggressiveness.STANDARD,
            )

            val parityQueries = buildList {
                add("き")                 // 1-char classified + single kanji
                add("にて")               // 2-char zero-prefix-penalty policy word
                add("しか")               // 2-char zero-prefix-penalty + classified noun
                add("とうきょう")         // multi-category union in ClassifiedDictionaries.all order
                add("しんじゅくえき")     // station + place + facility multi-category
                add("とうきょうだいがく") // university + place
                add("しんじゅくえきからとうきょうだいがくにいく")
                if (!literalOverrideReading.isNullOrEmpty()) {
                    add(literalOverrideReading!!)
                }
            }

            val benchSentences = listOf(
                "しんじゅくえきからとうきょうだいがくまででんしゃでいきました",
                "きょうとえきのちかくのはくぶつかんでれきしをべんきょうした",
                "おおさかえきまえのかふぇであたらしいえいがのよていをかくにんする",
            )

            var kotlinAvgMs = 0.0
            var kotlinP50Ms = 0.0
            run {
                // Scope pure-Kotlin 141-category engine so its ~42.5 MB heap can be reclaimed before native timing
                val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
                ConverterNativeBridge.forceKotlinFallbackForTest = true
                val kotlinEngine141 = createProductionBackedEngine(context, readerK)
                ConverterNativeBridge.forceKotlinFallbackForTest = false

                for (q in parityQueries) {
                    assertAllSixEntrypointsMatch(
                        label = "141-kdc1-mmap",
                        kotlinEngine = kotlinEngine141,
                        nativeEngine = baseEngine,
                        input = q,
                        categories = all141Categories,
                        userDict = userDict,
                        omission = false,
                        flickTypo = false,
                        predictionConfig = predOn,
                    )
                }

                // Measure pure-Kotlin BEFORE baseline on the same runner
                ConverterNativeBridge.forceKotlinFallbackForTest = true
                val kLatencies = ArrayList<Double>(128)
                KanaKanjiConversionSession(kotlinEngine141, ConversionBackend.INCREMENTAL_SESSION).use { warm ->
                    for (i in 1..benchSentences[0].length) {
                        warm.query(
                            KanaKanjiQueryRequest(
                                input = benchSentences[0].substring(0, i),
                                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                bunsetsuSeparation = true,
                                n = 12,
                                enabledDictionaryCategories = all141Categories,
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
                        )
                    }
                }
                for (s in benchSentences) {
                    KanaKanjiConversionSession(kotlinEngine141, ConversionBackend.INCREMENTAL_SESSION).use { ks ->
                        for (i in 1..s.length) {
                            val t0 = System.nanoTime()
                            ks.query(
                                KanaKanjiQueryRequest(
                                    input = s.substring(0, i),
                                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                    bunsetsuSeparation = true,
                                    n = 12,
                                    enabledDictionaryCategories = all141Categories,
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
                            )
                            kLatencies.add((System.nanoTime() - t0) / 1_000_000.0)
                        }
                    }
                }
                ConverterNativeBridge.forceKotlinFallbackForTest = false
                kLatencies.sort()
                kotlinAvgMs = kLatencies.average()
                kotlinP50Ms = percentile(kLatencies, 0.50)
                println(
                    String.format(
                        Locale.US,
                        "CLASSIFIED_141_KOTLIN_BEFORE queries=%d | avg=%.3fms p50=%.3fms p95=%.3fms max=%.3fms",
                        kLatencies.size,
                        kotlinAvgMs,
                        kotlinP50Ms,
                        percentile(kLatencies, 0.95),
                        kLatencies.lastOrNull() ?: 0.0,
                    )
                )
            }

            // Re-assert JVM classifiedDictionaries STILL stayed empty after running all 6 entrypoints!
            assertTrue(
                "Native KDC1 mmap path must keep JVM classifiedDictionaries empty AFTER all queries",
                (classifiedMapField.get(baseEngine) as Map<*, *>).isEmpty(),
            )
            assertNull(baseEngine.loadedClassifiedIndexForTesting())

            System.gc()

            // Warmup native 141-category mmap path
            for (s in benchSentences) {
                KanaKanjiConversionSession(baseEngine, ConversionBackend.INCREMENTAL_SESSION).use { warm ->
                    for (i in 1..s.length) {
                        warm.query(
                            KanaKanjiQueryRequest(
                                input = s.substring(0, i),
                                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                bunsetsuSeparation = true,
                                n = 12,
                                enabledDictionaryCategories = all141Categories,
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
                        )
                    }
                }
            }
            System.gc()

            val latenciesMs = ArrayList<Double>(256)
            var hits = 0
            repeat(2) {
                for (s in benchSentences) {
                    KanaKanjiConversionSession(baseEngine, ConversionBackend.INCREMENTAL_SESSION).use { session ->
                        for (i in 1..s.length) {
                            val t0 = System.nanoTime()
                            session.query(
                                KanaKanjiQueryRequest(
                                    input = s.substring(0, i),
                                    mode = CandidateQueryMode.NO_TAB_DEFAULT,
                                    bunsetsuSeparation = true,
                                    n = 12,
                                    enabledDictionaryCategories = all141Categories,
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
                            )
                            latenciesMs.add((System.nanoTime() - t0) / 1_000_000.0)
                            if (session.lastResidentExactHit()) hits++
                        }
                    }
                }
            }
            latenciesMs.sort()
            val avgMs = latenciesMs.average()
            val p50Ms = percentile(latenciesMs, 0.50)
            val p95Ms = percentile(latenciesMs, 0.95)
            println(
                String.format(
                    Locale.US,
                    "CLASSIFIED_141_MMAP_BENCH queries=%d residentHits=%d | avg=%.3fms p50=%.3fms p95=%.3fms max=%.3fms | jvmHeapDelta=+%.2fMB",
                    latenciesMs.size,
                    hits,
                    avgMs,
                    p50Ms,
                    p95Ms,
                    latenciesMs.lastOrNull() ?: 0.0,
                    heapDeltaMb,
                )
            )
            assertEquals("Expected 100% resident hits across 141 classified categories", latenciesMs.size, hits)
            assertTrue("Expected 141-classified JVM heap delta < +3.0 MB, got +${heapDeltaMb} MB", heapDeltaMb < 3.0)
            assertTrue(
                "Expected native 141-classified p50 (${p50Ms} ms) < pure-Kotlin p50 (${kotlinP50Ms} ms)",
                p50Ms < kotlinP50Ms,
            )
            assertTrue(
                "Expected native 141-classified avg (${avgMs} ms) < pure-Kotlin avg (${kotlinAvgMs} ms)",
                avgMs < kotlinAvgMs,
            )
        } finally {
            store.removeAllOverrides()
        }
    }

    @Test
    fun tailLatticePredictorSystem1AndSystem2TriggersMatchPureKotlinBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val kotlinEngine = createProductionBackedEngine(context, readerK)
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val nativeEngine = createProductionBackedEngine(context, readerN)

        val userDict = createUserDict()
        val triggerInputs = listOf(
            // System 2: 1..4-morpheme ending chains (exact + omission + flick slip)
            "きょうはいいてんきで",
            "がっこうにいきま",
            "あしたはあめがふりましょ",
            "いまかくにんしてい",
            "いまかくにんしていま",
            "いまかくにんしていめ",
            "いきでい",
            "ほんをよんでいま",
            "ほんをよんでいめ",
            "おねがいいたしま",
            "おねがいしくた",
            "ありがとうございま",
            "ありがとうごさいめ",
            "ありがとうこさいめ",
            "せつめいでき",
            "せつめいてき",
            "もんだいあり",
            // System 1: LOUDS tail morpheme prefix prediction (exact + 1-typo)
            "しんじゅくえきでまちあわ",
            "きょうはぷろぐらみん",
            "あたらしいすまーとふぉ",
        )

        for (agg in listOf(
            PredictionAggressiveness.CONSERVATIVE,
            PredictionAggressiveness.STANDARD,
            PredictionAggressiveness.AGGRESSIVE,
        )) {
            val cfg = PredictionConfig(japanesePredictionEnabled = true, aggressiveness = agg)
            for (input in triggerInputs) {
                assertAllSixEntrypointsMatch(
                    label = "tail-$agg",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = input,
                    userDict = userDict,
                    omission = true,
                    flickTypo = true,
                    predictionConfig = cfg,
                )
            }
        }
    }

    @Test
    fun nativeFlickTypoResolverSpecialCharsAndSpatialPriorsMatchPureKotlinBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val kotlinEngine = createProductionBackedEngine(context, readerK)
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val nativeEngine = createProductionBackedEngine(context, readerN)

        val userDict = createUserDict()
        val predOn = PredictionConfig(japanesePredictionEnabled = true)

        // 1. Static LUT flick-typo coverage including ゔ, ゎ, を, dakuten/handakuten/small kana
        val staticTypoInputs = listOf(
            "ゔぁいおりんをひく",
            "おきなゎにいく",
            "ほんをよむ",
            "かつこえにいきます",
            "きょうはいいでんき",
            "しんしゅくえき",
        )
        for (input in staticTypoInputs) {
            assertAllSixEntrypointsMatch(
                label = "static-flick",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = input,
                userDict = userDict,
                omission = true,
                flickTypo = true,
                predictionConfig = predOn,
            )
        }

        // 2. SpatialCharPrior IEEE-754 float discount boundaries, clean-center suppression, NaN & 0-prob guards
        val target = "かつこえにいく" // length = 7 ("がっこうにいく")
        val spatialCases = listOf<Pair<String, List<SpatialCharPrior?>>>(
            "clean-center" to listOf(
                SpatialCharPrior(0.95f, emptyMap(), isCleanCenter = true),
                SpatialCharPrior(0.55f, mapOf("っ" to 0.42f, "ち" to 0.10f), isCleanCenter = false),
                SpatialCharPrior(0.92f, emptyMap(), isCleanCenter = true),
                SpatialCharPrior(0.48f, mapOf("う" to 0.46f), isCleanCenter = false),
                null,
                null,
                null,
            ),
            "discount-tiers-and-nan" to listOf(
                SpatialCharPrior(0.50f, mapOf("が" to 0.48f, "き" to Float.NaN, "ぎょ" to 0.90f), isCleanCenter = false),
                SpatialCharPrior(0.60f, mapOf("っ" to 0.22f), isCleanCenter = false),
                SpatialCharPrior(0.0f, mapOf("ご" to 0.30f), isCleanCenter = false),
                SpatialCharPrior(0.70f, mapOf("う" to 0.12f, "お" to 0.46f), isCleanCenter = false),
                SpatialCharPrior(0.80f, mapOf("へ" to 0.10f), isCleanCenter = true),
                null,
                SpatialCharPrior(Float.NaN, mapOf("け" to 0.5f), isCleanCenter = false),
            ),
        )
        for ((caseName, priors) in spatialCases) {
            assertAllSixEntrypointsMatch(
                label = "spatial-$caseName",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = target,
                userDict = userDict,
                omission = true,
                flickTypo = true,
                predictionConfig = predOn,
                spatialPriors = priors,
            )
        }
    }

    @Test
    fun personalUserLearnedManualScoreAndSystemUserDictionariesMatchPureKotlinBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val kotlinEngine = createProductionBackedEngine(context, readerK)
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val nativeEngine = createProductionBackedEngine(context, readerN)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val assetsRoot = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
        val sysUserDir = File(context.filesDir, "system_user_dictionary").apply { mkdirs() }
        try {
            val learnRepo = LearnRepository(db.learnDao())
            val nowMs = System.currentTimeMillis()
            learnRepo.insertLearnedData(
                LearnEntity(
                    input = "すみれ",
                    out = "菫AIキーボード",
                    score = 1200,
                    baseScore = 1200,
                    usageCount = 5,
                    explicitCount = 3,
                    lastUsedAt = nowMs,
                    isManualScore = true,
                )
            )
            learnRepo.insertLearnedData(
                LearnEntity(
                    input = "へんかん",
                    out = "超高速変換",
                    score = 2600,
                    baseScore = 2600,
                    usageCount = 4,
                    explicitCount = 2,
                    lastUsedAt = nowMs,
                    isManualScore = false,
                )
            )

            val userDict = createUserDict(
                listOf(
                    UserWord(id = 1, word = "スミレ辞書語", reading = "すみれ", posIndex = 0, posScore = 2400),
                    UserWord(id = 2, word = "ネイティブC++", reading = "ねいてぃぶ", posIndex = 0, posScore = 2100),
                )
            )

            // Install system_user_dictionary on both engines
            File(assetsRoot, "kotowaza/yomi_kotowaza.dat").copyTo(File(sysUserDir, "yomi_system_user_dictionary.dat"), overwrite = true)
            File(assetsRoot, "kotowaza/tango_kotowaza.dat").copyTo(File(sysUserDir, "tango_system_user_dictionary.dat"), overwrite = true)
            File(assetsRoot, "kotowaza/token_kotowaza.dat").copyTo(File(sysUserDir, "token_system_user_dictionary.dat"), overwrite = true)
            File(assetsRoot, "pos_table.dat").copyTo(File(sysUserDir, "pos_table_system_user_dictionary.dat"), overwrite = true)
            kotlinEngine.loadSystemUserDictionaryFromFiles(context)
            nativeEngine.loadSystemUserDictionaryFromFiles(context)

            val queries = listOf(
                "すみれ",
                "すみれでへんかんする",
                "ねいてぃぶのへんかん",
                "さるもきからおちる",
            )
            for (strength in listOf(LearningStrength.HIGH, LearningStrength.MEDIUM, LearningStrength.OFF)) {
                for (q in queries) {
                    assertAllSixEntrypointsMatch(
                        label = "personal-$strength",
                        kotlinEngine = kotlinEngine,
                        nativeEngine = nativeEngine,
                        input = q,
                        userDict = userDict,
                        learnRepo = learnRepo,
                        learningStrength = strength,
                        omission = true,
                        flickTypo = true,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                    )
                }
            }

            // Release system_user_dictionary and verify stateful sessions invalidate cleanly and stay bit-exact
            kotlinEngine.releaseSystemUserDictionary()
            nativeEngine.releaseSystemUserDictionary()
            assertAllSixEntrypointsMatch(
                label = "post-sysuser-release",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = "すみれでへんかんする",
                userDict = userDict,
                learnRepo = learnRepo,
                omission = true,
                flickTypo = true,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
            )
        } finally {
            kotlinEngine.releaseSystemUserDictionary()
            nativeEngine.releaseSystemUserDictionary()
            sysUserDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun adversarialEdgeCasesOver4095CharsUnicodeDigitsSurrogateRunsAndRepoSwapMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        ConverterNativeBridge.forceKotlinFallbackForTest = true
        val kotlinEngine = TestEngineFactory.create()
        ConverterNativeBridge.forceKotlinFallbackForTest = false
        val nativeEngine = TestEngineFactory.create()

        // 1. >= 4,096-char boundary: verifies 12-bit packed metadata in nativeSearchSystemGraph
        // cleanly punts to Kotlin LOUDS without polluting graph[0] (BOS) or severing EOS.
        val emptyUserDict = createUserDict()
        for (longLen in listOf(4096, 4097)) {
            val longInput = "あ".repeat(longLen)
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            val expLong = kotlinEngine.getCandidatesOriginal(
                input = longInput,
                n = 4,
                userDictionaryRepository = emptyUserDict,
                learnRepository = null,
                isOmissionSearchEnable = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
            ).fingerprint()
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            val actLong = nativeEngine.getCandidatesOriginal(
                input = longInput,
                n = 4,
                userDictionaryRepository = emptyUserDict,
                learnRepository = null,
                isOmissionSearchEnable = false,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffsetScore = 1900,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
            ).fingerprint()
            assertEquals("Long input len=$longLen parity mismatch", expLong, actLong)
        }

        // 2. BMP non-ASCII Unicode digits (Arabic-Indic U+0660, Devanagari U+0966) +
        //    5+ consecutive supplementary emojis / newlines in omission-skip detection.
        val trickyInputs = listOf(
            "٠あ",
            "٠٠٠",
            "०१२きょう",
            "はな😀😀😀😀😀",
            "はな\n\n\n\n\n",
        )
        for (q in trickyInputs) {
            assertAllSixEntrypointsMatch(
                label = "unicode-edge",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = q,
                userDict = emptyUserDict,
                omission = true,
                flickTypo = false,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
            )
        }

        // 3. Tail-prediction duplicate-surface deduplication & UserDictionaryRepository swap
        //    with identical numeric revision (0L) on the same stateful IncrementalSessionState.
        val repoA = createUserDict(
            listOf(UserWord(id = 1, word = "明日ですね", reading = "あしたで", posIndex = 0, posScore = 9500))
        )
        val repoB = createUserDict(
            listOf(UserWord(id = 1, word = "別辞書候補", reading = "あしたで", posIndex = 0, posScore = 1800))
        )
        val kState = kotlinEngine.createIncrementalSessionState()
        val nState = nativeEngine.createIncrementalSessionState()
        try {
            assertAllSixEntrypointsMatch(
                label = "tail-dup-repoA",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = "あしたで",
                userDict = repoA,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                kotlinState = kState,
                nativeState = nState,
            )
            // Swap repository instance on the SAME stateful session!
            assertAllSixEntrypointsMatch(
                label = "repo-swap-repoB",
                kotlinEngine = kotlinEngine,
                nativeEngine = nativeEngine,
                input = "あしたで",
                userDict = repoB,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                kotlinState = kState,
                nativeState = nState,
            )
        } finally {
            kState.close()
            nState.close()
        }
    }

    @Test
    fun round2StandaloneSystemNgramNonPredFallbackAndOverriddenSystemKdc1MmapMatchBitExactly() = runBlocking {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.removeAllOverrides()
        try {
            val readerK = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            val readerN = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            val kotlinEngine = createProductionBackedEngine(context, readerK)
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            val nativeEngine = createProductionBackedEngine(context, readerN)

            // 1. Production SystemNgram standalone-only, flick/omission 1-node yomi != input,
            //    and tail-prediction saturation forcing reconstructBestNonPredictionCandidate fallback.
            val tailSaturatedUserDict = createUserDict(
                listOf(
                    UserWord(id = 1, word = "明日ですね", reading = "あしたで", posIndex = 0, posScore = 9500),
                )
            )
            val systemNgramCases = listOf(
                "きょう",
                "きよう",
                "わたし",
                "わだし",
                "あしたで",
                "いきま",
                "ありがとうございま",
            )
            for (q in systemNgramCases) {
                assertAllSixEntrypointsMatch(
                    label = "round2-sysngram",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = q,
                    n = 4,
                    userDict = tailSaturatedUserDict,
                    omission = true,
                    flickTypo = true,
                    predictionConfig = PredictionConfig(
                        japanesePredictionEnabled = true,
                        aggressiveness = PredictionAggressiveness.AGGRESSIVE,
                    ),
                )
            }

            // 1b. Exercise Kotlin SystemNgram post-filter fallback on resident results
            //     (disableNativeSystemNgramForTest = true with n = 4 < 8): verifies 1-node
            //     typo/omission yomi != input and standaloneOnly = !bunsetsuSeparation parity.
            ConverterNativeBridge.disableNativeSystemNgramForTest = true
            try {
                for (q in listOf("きょう", "きよう", "わたし", "わだし", "きょうは")) {
                    assertAllSixEntrypointsMatch(
                        label = "round2-kotlin-sysngram-fallback",
                        kotlinEngine = kotlinEngine,
                        nativeEngine = nativeEngine,
                        input = q,
                        n = 4,
                        userDict = tailSaturatedUserDict,
                        omission = true,
                        flickTypo = true,
                        predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                    )
                }
            } finally {
                ConverterNativeBridge.disableNativeSystemNgramForTest = false
            }

            // 2. Overridden SYSTEM dictionary (fd = -1, kds2Handle != 0L, hasMappedPos = false)
            //    + KDC1 classified dictionary enabled: KDC1 MUST still use zero-copy mmap via
            //    reader.loadBundledPosTable() and match pure Kotlin bit-exactly.
            val assetsRoot = listOf(File("app/src/main/assets"), File("src/main/assets")).first { it.exists() }
            File(assetsRoot, "kotowaza/yomi_kotowaza.dat").inputStream().use {
                assertTrue(store.saveOverrideFromInputStream(DictionaryFileKey.SYSTEM_YOMI, it).isValid)
            }
            File(assetsRoot, "kotowaza/tango_kotowaza.dat").inputStream().use {
                assertTrue(store.saveOverrideFromInputStream(DictionaryFileKey.SYSTEM_TANGO, it).isValid)
            }
            File(assetsRoot, "kotowaza/token_kotowaza.dat").inputStream().use {
                assertTrue(store.saveOverrideFromInputStream(DictionaryFileKey.SYSTEM_TOKEN, it).isValid)
            }
            val firstClassified = ClassifiedDictionaries.all.first().category
            store.setOptionalBundledEnabled(firstClassified, true)

            ConverterNativeBridge.forceKotlinFallbackForTest = true
            kotlinEngine.applyDictionaryOverrideState(context)
            ConverterNativeBridge.forceKotlinFallbackForTest = false
            nativeEngine.applyDictionaryOverrideState(context)
            ConverterNativeBridge.ensureEngineBundlesMaterialized(nativeEngine)

            assertNull(
                "KDC1 classified bundle must keep zero-copy mmap even when SYSTEM has fd=-1 override",
                nativeEngine.loadedClassifiedIndexForTesting(),
            )
            val emptyUserDict = createUserDict()
            for (q in listOf("さるもきからおちる", "しんじゅくえき", "とうきょう")) {
                assertAllSixEntrypointsMatch(
                    label = "round2-sys-override-kdc1",
                    kotlinEngine = kotlinEngine,
                    nativeEngine = nativeEngine,
                    input = q,
                    categories = setOf(firstClassified),
                    userDict = emptyUserDict,
                    omission = false,
                    flickTypo = false,
                    predictionConfig = PredictionConfig(japanesePredictionEnabled = true),
                )
            }
        } finally {
            store.removeAllOverrides()
        }
    }
}
