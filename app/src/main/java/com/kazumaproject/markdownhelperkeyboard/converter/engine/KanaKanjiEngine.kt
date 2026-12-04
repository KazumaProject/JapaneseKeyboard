package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NBestCandidateCollector
import android.content.Context
import android.os.Build
import androidx.core.text.isDigitsOnly
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.convertFullWidthToHalfWidth
import com.kazumaproject.core.domain.extensions.toHankakuAlphabet
import com.kazumaproject.core.domain.extensions.toHankakuKatakana
import com.kazumaproject.data.emoji.Emoji
import com.kazumaproject.data.emoticon.Emoticon
import com.kazumaproject.data.symbol.Symbol
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.domain.categorizeEmoji
import com.kazumaproject.domain.sortByEmojiCategory
import com.kazumaproject.domain.toEmoticonCategory
import com.kazumaproject.domain.toSymbolCategory
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_ERA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TIME
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_DIGIT_DATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KANJI_NUMBER
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_HALF_WIDTH_KATAKANA
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.transformLiteralText
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.withLiteralText
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.withSymbolWidthType
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.TailPredictionPromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateProvider
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphNodeDedupMode
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryMode
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ConstrainedDraftSearch
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LexicalEdgeScorer
import com.kazumaproject.markdownhelperkeyboard.converter.trace.BoundaryTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.CandidateTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ConversionTrace
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ForwardDpTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.GraphNodeTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.PenaltyTrace
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCompatibilityValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileRole
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileSpecs
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.addCommasToNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.containsDigit
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.containsFullWidthNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertFullWidthAlnumToHalfWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertFullWidthNumbersToHalfWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertToKanjiNotation
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.createValueBasedSymbolCandidates
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllEnglishLetters
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllFullWidthAscii
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHalfWidthAscii
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.replaceJapaneseCharactersForEnglish
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toFullWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toKanji
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumberExponent
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toSubscriptDigits
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toSuperscriptDigits
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.toFullWidthDigitsEfficient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.ObjectInputStream
import java.util.Calendar
import java.util.Locale

private const val POS_ID_COUNTER_GENERIC: Short = 2011
private const val POS_ID_COUNTER_TIME: Short = 2015
private const val POS_ID_NUMBER_ARABIC: Short = 2044
private const val POS_ID_NUMBER_SEPARATED: Short = 2045
private const val POS_ID_NUMBER_KANJI: Short = 2046
private const val ENGLISH_READING_CAPITALIZED_SCORE_OFFSET = 1_500
private const val ENGLISH_READING_UPPERCASE_SCORE_OFFSET = 3_000

internal fun maxSymbolEmojiReadingLength(inputLength: Int, config: PredictionConfig): Int =
    if (config.symbolEmojiEnabled) {
        config.maxJapanesePredictionReadingLength(inputLength) ?: inputLength
    } else {
        inputLength
    }

internal fun createJapaneseNumberValueBasedCandidates(
    input: String,
    showSymbolCandidates: Boolean = true,
): List<Candidate> {
    if (!showSymbolCandidates) return emptyList()
    val numberValue = input.toNumber()?.second?.toLongOrNull() ?: return emptyList()
    return createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
}

class KanaKanjiEngine {

    data class IncrementalPerformanceSnapshot(
        val graphNs: Long,
        val penaltyNs: Long,
        val forwardDpNs: Long,
        val backwardSearchNs: Long,
        val queueElementCount: Int,
        val stateRejectionCount: Int,
        val expansionCacheHitCount: Int,
        val expansionCacheMissCount: Int,
        val graphAppendReused: Boolean,
        val forwardDpReused: Boolean,
    )

    class IncrementalSessionState internal constructor(
        internal val graphState: GraphBuilder.SessionState,
        internal val pathState: FindPath.SessionState,
    ) {
        internal fun beginQueryTransaction() {
            graphState.beginQueryTransaction()
            pathState.beginQueryTransaction()
        }

        internal fun commitQueryTransaction() {
            graphState.commitQueryTransaction()
            pathState.commitQueryTransaction()
        }

        internal fun rollbackQueryTransaction() {
            graphState.rollbackQueryTransaction()
            pathState.rollbackQueryTransaction()
        }

        internal fun reset() {
            graphState.reset()
            pathState.reset()
        }

        internal fun enablePerformanceProbe() {
            graphState.performanceProbeEnabled = true
            pathState.performanceProbeEnabled = true
        }

        internal fun performanceSnapshot(): IncrementalPerformanceSnapshot =
            IncrementalPerformanceSnapshot(
                graphNs = graphState.lastConstructGraphNs,
                penaltyNs = pathState.lastPenaltyNs,
                forwardDpNs = pathState.lastForwardDpNs,
                backwardSearchNs = pathState.lastBackwardSearchNs,
                queueElementCount = pathState.lastQueueElementCount,
                stateRejectionCount = pathState.lastStateRejectionCount,
                expansionCacheHitCount = pathState.lastExpansionCacheHitCount,
                expansionCacheMissCount = pathState.lastExpansionCacheMissCount,
                graphAppendReused = graphState.lastAppendReused,
                forwardDpReused = pathState.lastForwardDpReused,
            )

        internal fun committedInput(): String? = graphState.committedInput()
    }

    private lateinit var graphBuilder: GraphBuilder
    private lateinit var findPath: FindPath
    private var dictionaryBinaryReader: DictionaryBinaryReader? = null

    @Volatile
    private var initialOptionalDictionaryStateLoaded: Boolean = false

    private lateinit var connectionMatrix: ConnectionMatrix.CostTable

    fun createIncrementalSessionState(): IncrementalSessionState = IncrementalSessionState(
        graphState = graphBuilder.createSessionState(),
        pathState = findPath.createSessionState(),
    )

    @Volatile private lateinit var systemPredictionDictionary: TripleDictionaryData
    private lateinit var systemYomiTrie: LOUDSWithTermId
    private lateinit var systemTangoTrie: LOUDS
    private lateinit var systemTokenArray: TokenArray

    private lateinit var systemSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var singleKanjiYomiTrie: LOUDSWithTermId
    private lateinit var singleKanjiTangoTrie: LOUDS
    private lateinit var singleKanjiTokenArray: TokenArray

    private lateinit var singleKanjiSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var emojiYomiTrie: LOUDSWithTermId
    private lateinit var emojiTangoTrie: LOUDS
    private lateinit var emojiTokenArray: TokenArray

    private lateinit var emojiSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var emoticonYomiTrie: LOUDSWithTermId
    private lateinit var emoticonTangoTrie: LOUDS
    private lateinit var emoticonTokenArray: TokenArray

    private lateinit var emoticonSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var symbolYomiTrie: LOUDSWithTermId
    private lateinit var symbolTangoTrie: LOUDS
    private lateinit var symbolTokenArray: TokenArray

    private lateinit var symbolSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var readingCorrectionYomiTrie: LOUDSWithTermId
    private lateinit var readingCorrectionTangoTrie: LOUDS
    private lateinit var readingCorrectionTokenArray: TokenArray

    private lateinit var readingCorrectionSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorTangoLBS: SuccinctBitVector

    @Volatile
    private var readingCorrectionDictionaryEnabled: Boolean = true

    private lateinit var kotowazaYomiTrie: LOUDSWithTermId
    private lateinit var kotowazaTangoTrie: LOUDS
    private lateinit var kotowazaTokenArray: TokenArray

    private lateinit var kotowazaSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var kotowazaSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var kotowazaSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var kotowazaSuccinctBitVectorTangoLBS: SuccinctBitVector

    @Volatile
    private var kotowazaDictionaryEnabled: Boolean = true

    @Volatile
    private var englishReadingDictionary: TripleDictionaryData? = null

    @Volatile
    private var classifiedDictionaries: Map<DictionaryCategory, TripleDictionaryData> = emptyMap()

    fun loadedClassifiedCategories(): Set<DictionaryCategory> = classifiedDictionaries.keys

    @Volatile private var appliedOverrideRevision: Long? = null

    fun ensureCurrentDictionaryState(context: Context) {
        if (appliedOverrideRevision != dictionaryReader(context).currentRevision) applyDictionaryOverrideState(context)
    }

    fun releaseClassifiedDictionaries() {
        appliedOverrideRevision = null
        classifiedDictionaries = emptyMap()
    }

    private fun loadClassifiedDictionaries(reader: DictionaryBinaryReader): Map<DictionaryCategory, TripleDictionaryData> =
        ClassifiedDictionaries.all.mapNotNull { spec ->
            loadOptionalTripleDictionary(reader, spec.category)?.let { spec.category to it }
        }.toMap()

    private fun activeClassifiedDictionaries(categories: Set<DictionaryCategory>) =
        classifiedDictionaries.filterKeys { it in categories }

    @Volatile private var systemUserPredictionDictionary: TripleDictionaryData? = null

    private lateinit var englishEngine: EnglishEngine
    private var mozcSegmenter: MozcSegmenter? = null
    private var mozcNodeAttributeTable: MozcNodeAttributeTable? = null

    @Volatile
    private var mozcDictionaryActive: Boolean = false

    private fun isMozcParityEnabled(): Boolean =
        mozcDictionaryActive && mozcSegmenter != null && mozcNodeAttributeTable != null

    private fun graphNodeDedupModeForCurrentDictionary(): GraphNodeDedupMode =
        if (isMozcParityEnabled()) {
            GraphNodeDedupMode.MOZC_KEEP_ALL
        } else {
            GraphNodeDedupMode.EXISTING_BY_TANGO_L_R
        }

    private fun mozcNodeAttributeTableForCurrentDictionary(): MozcNodeAttributeTable? =
        if (isMozcParityEnabled()) mozcNodeAttributeTable else null

    fun setDictionaryBinaryReader(reader: DictionaryBinaryReader) {
        dictionaryBinaryReader = reader
    }

    private fun dictionaryReader(context: Context): DictionaryBinaryReader {
        dictionaryBinaryReader?.let { return it }
        val appContext = context.applicationContext
        val store = DictionaryOverrideStore(appContext, DictionaryOverrideValidator())
        return DictionaryBinaryReader(DictionarySourceResolver(appContext, store), store)
    }

    private fun readerCategoryState(
        context: Context,
        category: DictionaryCategory,
    ): DictionaryCategoryLoadState {
        val appContext = context.applicationContext
        val store = DictionaryOverrideStore(appContext, DictionaryOverrideValidator())
        return DictionarySourceResolver(appContext, store).resolveCategoryLoadState(category)
    }

    private val loadableOptionalStates = setOf(
        DictionaryCategoryLoadState.Bundled,
        DictionaryCategoryLoadState.User,
    )



    private data class ConnectionMatrixSnapshot(
        val costTable: ConnectionMatrix.CostTable,
    )

    private fun connectionMatrixSnapshot(): ConnectionMatrixSnapshot = synchronized(this) {
        check(::connectionMatrix.isInitialized) {
            "connectionMatrix must be initialized from connectionId.dat before use"
        }
        ConnectionMatrixSnapshot(
            costTable = connectionMatrix,
        )
    }

    fun convertWithTrace(input: String): ConversionTrace = runBlocking {
        val graphNodeTrace = mutableListOf<GraphNodeTrace>()
        val penaltyTrace = mutableListOf<PenaltyTrace>()
        val forwardDpTrace = mutableListOf<ForwardDpTrace>()
        val boundaryTrace = mutableListOf<BoundaryTrace>()
        val candidateTrace = mutableListOf<CandidateTrace>()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = null,
            learnRepository = null,
            classifiedDictionaries = classifiedDictionaries,
            isOmissionSearchEnable = false,
            enableTypoCorrectionJapaneseFlick = false,
            typoCorrectionOffsetScore = 0,
            omissionSearchOffSetScore = 0,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            graphNodeTrace = graphNodeTrace,
        )

        if (graph.isNotEmpty()) {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = 1000,
                penaltyTrace = penaltyTrace,
                forwardDpTrace = forwardDpTrace,
                boundaryTrace = boundaryTrace,
                candidateTrace = candidateTrace,
            )
        }

        ConversionTrace(
            input = input,
            graphNodes = graphNodeTrace,
            penaltyEvents = penaltyTrace,
            forwardDpEvents = forwardDpTrace,
            boundaryEvents = boundaryTrace,
            finalCandidates = candidateTrace,
        )
    }

    fun applyDictionaryOverrideState(context: Context) {
        val reader = dictionaryReader(context)
        val revisionToApply = reader.currentRevision
        val appContext = context.applicationContext
        val store = DictionaryOverrideStore(appContext, DictionaryOverrideValidator())
        DictionaryCompatibilityValidator(
            DictionarySourceResolver(
                appContext,
                store,
            ),
            reader,
        ).requireActiveStateCompatible()
        val newConnectionMatrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val newSystem = loadTripleDictionary(reader, DictionaryCategory.SYSTEM)
        val newSingleKanji = loadTripleDictionary(reader, DictionaryCategory.SINGLE_KANJI)
        val newEmoji = loadTripleDictionary(reader, DictionaryCategory.EMOJI)
        val newEmoticon = loadTripleDictionary(reader, DictionaryCategory.EMOTICON)
        val newSymbol = loadTripleDictionary(reader, DictionaryCategory.SYMBOL)
        val newEnglishReading = loadEnglishReadingDictionary(reader)

        val readingCorrectionState =
            reader.resolveCategoryLoadState(DictionaryCategory.READING_CORRECTION)
        val newReadingCorrection = if (readingCorrectionState in loadableOptionalStates) {
            loadTripleDictionary(reader, DictionaryCategory.READING_CORRECTION)
        } else {
            null
        }

        val kotowazaState = reader.resolveCategoryLoadState(DictionaryCategory.KOTOWAZA)
        val newKotowaza = if (kotowazaState in loadableOptionalStates) {
            loadTripleDictionary(reader, DictionaryCategory.KOTOWAZA)
        } else {
            null
        }

        val newClassified = loadClassifiedDictionaries(reader)
        val newMozcDictionaryActive =
            reader.resolveCategoryLoadState(DictionaryCategory.SYSTEM) == DictionaryCategoryLoadState.Bundled

        synchronized(this) {
            connectionMatrix = newConnectionMatrix
            assignSystemDictionary(newSystem)
            assignSingleKanjiDictionary(newSingleKanji)
            assignEmojiDictionary(newEmoji)
            assignEmoticonDictionary(newEmoticon)
            assignSymbolDictionary(newSymbol)
            assignEnglishReadingDictionary(newEnglishReading)

            if (newReadingCorrection != null) {
                assignReadingCorrectionDictionary(newReadingCorrection)
                readingCorrectionDictionaryEnabled = true
            } else {
                readingCorrectionDictionaryEnabled = false
            }

            if (newKotowaza != null) {
                assignKotowazaDictionary(newKotowaza)
                kotowazaDictionaryEnabled = true
            } else {
                kotowazaDictionaryEnabled = false
            }

            classifiedDictionaries = newClassified
            appliedOverrideRevision = revisionToApply
            mozcDictionaryActive = newMozcDictionaryActive
            initialOptionalDictionaryStateLoaded = true
        }
    }

    /**
     * Completes the dictionary state that is not supplied by the Hilt graph without rebuilding
     * the already-loaded core dictionaries. The IME starts this once in the background instead
     * of racing the first input against a redundant full dictionary reload.
     */
    fun initializeOptionalDictionaryStateFromCurrentSources() {
        val reader = checkNotNull(dictionaryBinaryReader) {
            "DictionaryBinaryReader must be configured before optional dictionaries"
        }
        val revisionToApply = reader.currentRevision
        val newClassified = loadClassifiedDictionaries(reader)
        val newEnglishReading = loadEnglishReadingDictionary(reader)
        synchronized(this) {
            assignEnglishReadingDictionary(newEnglishReading)
            classifiedDictionaries = newClassified
            appliedOverrideRevision = revisionToApply
            initialOptionalDictionaryStateLoaded = true
        }
    }

    fun isInitialOptionalDictionaryStateLoaded(): Boolean =
        initialOptionalDictionaryStateLoaded

    private fun loadOptionalTripleDictionary(
        reader: DictionaryBinaryReader,
        category: DictionaryCategory,
    ): TripleDictionaryData? =
        if (reader.resolveCategoryLoadState(category) in loadableOptionalStates) {
            loadTripleDictionary(reader, category)
        } else {
            null
        }

    private fun loadEnglishReadingDictionary(
        reader: DictionaryBinaryReader,
    ): TripleDictionaryData? =
        if (reader.resolveCategoryLoadState(DictionaryCategory.ENGLISH_READING) ==
            DictionaryCategoryLoadState.Disabled
        ) {
            null
        } else {
            loadTripleDictionary(reader, DictionaryCategory.ENGLISH_READING)
        }

    private fun loadTripleDictionary(
        reader: DictionaryBinaryReader,
        category: DictionaryCategory,
    ): TripleDictionaryData {
        val specs = DictionaryFileSpecs.forCategory(category)
        val tangoKey = specs.first { it.role == DictionaryFileRole.TANGO }.key
        val yomiKey = specs.first { it.role == DictionaryFileRole.YOMI }.key
        val tokenKey = specs.first { it.role == DictionaryFileRole.TOKEN }.key
        val tangoTrie = reader.loadLouds(tangoKey)
        val yomiTrie = reader.loadLoudsWithTermId(yomiKey)
        val tokenArray = reader.loadTokenArray(tokenKey)
        return TripleDictionaryData(
            tangoTrie = tangoTrie,
            yomiTrie = yomiTrie,
            tokenArray = tokenArray,
            succinctBitVectorLBSYomi = reader.loadYomiLbsIndex(yomiKey, yomiTrie),
            succinctBitVectorIsLeafYomi = reader.loadYomiLeafIndex(yomiKey, yomiTrie),
            succinctBitVectorTokenArray = reader.loadTokenIndex(tokenKey, tokenArray),
            succinctBitVectorTangoLBS = reader.loadTangoLbsIndex(tangoKey, tangoTrie),
            literalSurfaces = reader.loadLiteralSurfaces(category),
        )
    }

    fun buildEngine(
        graphBuilder: GraphBuilder,
        findPath: FindPath,
        connectionMatrix: ConnectionMatrix.CostTable,

        systemTangoTrie: LOUDS,
        systemYomiTrie: LOUDSWithTermId,
        systemTokenArray: TokenArray,
        systemSuccinctBitVectorLBSYomi: SuccinctBitVector,
        systemSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        systemSuccinctBitVectorTokenArray: SuccinctBitVector,
        systemSuccinctBitVectorTangoLBS: SuccinctBitVector,

        singleKanjiTangoTrie: LOUDS,
        singleKanjiYomiTrie: LOUDSWithTermId,
        singleKanjiTokenArray: TokenArray,
        singleKanjiSuccinctBitVectorLBSYomi: SuccinctBitVector,
        singleKanjiSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        singleKanjiSuccinctBitVectorTokenArray: SuccinctBitVector,
        singleKanjiSuccinctBitVectorTangoLBS: SuccinctBitVector,

        emojiTangoTrie: LOUDS,
        emojiYomiTrie: LOUDSWithTermId,
        emojiTokenArray: TokenArray,
        emojiSuccinctBitVectorLBSYomi: SuccinctBitVector,
        emojiSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        emojiSuccinctBitVectorTokenArray: SuccinctBitVector,
        emojiSuccinctBitVectorTangoLBS: SuccinctBitVector,

        emoticonTangoTrie: LOUDS,
        emoticonYomiTrie: LOUDSWithTermId,
        emoticonTokenArray: TokenArray,
        emoticonSuccinctBitVectorLBSYomi: SuccinctBitVector,
        emoticonSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        emoticonSuccinctBitVectorTokenArray: SuccinctBitVector,
        emoticonSuccinctBitVectorTangoLBS: SuccinctBitVector,

        symbolTangoTrie: LOUDS,
        symbolYomiTrie: LOUDSWithTermId,
        symbolTokenArray: TokenArray,
        symbolSuccinctBitVectorLBSYomi: SuccinctBitVector,
        symbolSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        symbolSuccinctBitVectorTokenArray: SuccinctBitVector,
        symbolSuccinctBitVectorTangoLBS: SuccinctBitVector,

        readingCorrectionTangoTrie: LOUDS,
        readingCorrectionYomiTrie: LOUDSWithTermId,
        readingCorrectionTokenArray: TokenArray,
        readingCorrectionSuccinctBitVectorLBSYomi: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorTokenArray: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorTangoLBS: SuccinctBitVector,

        kotowazaTangoTrie: LOUDS,
        kotowazaYomiTrie: LOUDSWithTermId,
        kotowazaTokenArray: TokenArray,
        kotowazaSuccinctBitVectorLBSYomi: SuccinctBitVector,
        kotowazaSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        kotowazaSuccinctBitVectorTokenArray: SuccinctBitVector,
        kotowazaSuccinctBitVectorTangoLBS: SuccinctBitVector,
        engineEngine: EnglishEngine,
        mozcSegmenter: MozcSegmenter? = null,
        mozcNodeAttributeTable: MozcNodeAttributeTable? = null,
        mozcDictionaryActive: Boolean = false,
    ) {
        this@KanaKanjiEngine.graphBuilder = graphBuilder
        this@KanaKanjiEngine.findPath = findPath
        this@KanaKanjiEngine.mozcSegmenter = mozcSegmenter
        this@KanaKanjiEngine.mozcNodeAttributeTable = mozcNodeAttributeTable
        this@KanaKanjiEngine.mozcDictionaryActive = mozcDictionaryActive
        this@KanaKanjiEngine.findPath.configureMozcParityProviders(
            mozcSegmenterProvider = {
                if (this@KanaKanjiEngine.isMozcParityEnabled()) {
                    this@KanaKanjiEngine.mozcSegmenter
                } else {
                    null
                }
            },
            mozcBoundaryModeProvider = { MozcBoundaryMode.ONLY_EDGE },
        )

        // System
        this@KanaKanjiEngine.connectionMatrix = connectionMatrix
        assignSystemDictionary(
            TripleDictionaryData(
                tangoTrie = systemTangoTrie,
                yomiTrie = systemYomiTrie,
                tokenArray = systemTokenArray,
                succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            )
        )

        // Single Kanji
        this@KanaKanjiEngine.singleKanjiTangoTrie = singleKanjiTangoTrie
        this@KanaKanjiEngine.singleKanjiTokenArray = singleKanjiTokenArray
        this@KanaKanjiEngine.singleKanjiYomiTrie = singleKanjiYomiTrie
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorLBSYomi =
            singleKanjiSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorIsLeafYomi =
            singleKanjiSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorTokenArray =
            singleKanjiSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorTangoLBS =
            singleKanjiSuccinctBitVectorTangoLBS

        // Emoji
        this@KanaKanjiEngine.emojiTangoTrie = emojiTangoTrie
        this@KanaKanjiEngine.emojiTokenArray = emojiTokenArray
        this@KanaKanjiEngine.emojiYomiTrie = emojiYomiTrie
        this@KanaKanjiEngine.emojiSuccinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.emojiSuccinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.emojiSuccinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.emojiSuccinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS

        /** Emoticon **/
        this@KanaKanjiEngine.emoticonTangoTrie = emoticonTangoTrie
        this@KanaKanjiEngine.emoticonTokenArray = emoticonTokenArray
        this@KanaKanjiEngine.emoticonYomiTrie = emoticonYomiTrie
        this@KanaKanjiEngine.emoticonSuccinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.emoticonSuccinctBitVectorIsLeafYomi =
            emoticonSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.emoticonSuccinctBitVectorTokenArray =
            emoticonSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.emoticonSuccinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS

        /** Symbol **/
        this@KanaKanjiEngine.symbolTangoTrie = symbolTangoTrie
        this@KanaKanjiEngine.symbolTokenArray = symbolTokenArray
        this@KanaKanjiEngine.symbolYomiTrie = symbolYomiTrie
        this@KanaKanjiEngine.symbolSuccinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.symbolSuccinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS

        /** Reading Correction **/
        this@KanaKanjiEngine.readingCorrectionTangoTrie = readingCorrectionTangoTrie
        this@KanaKanjiEngine.readingCorrectionTokenArray = readingCorrectionTokenArray
        this@KanaKanjiEngine.readingCorrectionYomiTrie = readingCorrectionYomiTrie
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorLBSYomi =
            readingCorrectionSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorIsLeafYomi =
            readingCorrectionSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorTokenArray =
            readingCorrectionSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorTangoLBS =
            readingCorrectionSuccinctBitVectorTangoLBS

        /**  Kotowaza **/
        this@KanaKanjiEngine.kotowazaTangoTrie = kotowazaTangoTrie
        this@KanaKanjiEngine.kotowazaTokenArray = kotowazaTokenArray
        this@KanaKanjiEngine.kotowazaYomiTrie = kotowazaYomiTrie
        this@KanaKanjiEngine.kotowazaSuccinctBitVectorLBSYomi = kotowazaSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.kotowazaSuccinctBitVectorIsLeafYomi =
            kotowazaSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.kotowazaSuccinctBitVectorTokenArray =
            kotowazaSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.kotowazaSuccinctBitVectorTangoLBS = kotowazaSuccinctBitVectorTangoLBS

        this@KanaKanjiEngine.graphBuilder.updateSystemUserDictionary(
            yomiTrie = null,
            tangoTrie = null,
            tokenArray = null,
            succinctBitVectorLBSYomi = null,
            succinctBitVectorIsLeafYomi = null,
            succinctBitVectorTokenArray = null,
            succinctBitVectorTangoLBS = null,
        )
        this.englishEngine = engineEngine
    }

    private fun assignSystemDictionary(data: TripleDictionaryData) {
        systemTangoTrie = data.tangoTrie
        systemYomiTrie = data.yomiTrie
        systemTokenArray = data.tokenArray
        systemSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        systemSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        systemSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        systemSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
        systemPredictionDictionary = data
    }

    private fun assignSingleKanjiDictionary(data: TripleDictionaryData) {
        singleKanjiTangoTrie = data.tangoTrie
        singleKanjiYomiTrie = data.yomiTrie
        singleKanjiTokenArray = data.tokenArray
        singleKanjiSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        singleKanjiSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        singleKanjiSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        singleKanjiSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEmojiDictionary(data: TripleDictionaryData) {
        emojiTangoTrie = data.tangoTrie
        emojiYomiTrie = data.yomiTrie
        emojiTokenArray = data.tokenArray
        emojiSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        emojiSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        emojiSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        emojiSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEmoticonDictionary(data: TripleDictionaryData) {
        emoticonTangoTrie = data.tangoTrie
        emoticonYomiTrie = data.yomiTrie
        emoticonTokenArray = data.tokenArray
        emoticonSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        emoticonSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        emoticonSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        emoticonSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignSymbolDictionary(data: TripleDictionaryData) {
        symbolTangoTrie = data.tangoTrie
        symbolYomiTrie = data.yomiTrie
        symbolTokenArray = data.tokenArray
        symbolSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        symbolSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        symbolSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        symbolSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignReadingCorrectionDictionary(data: TripleDictionaryData) {
        readingCorrectionTangoTrie = data.tangoTrie
        readingCorrectionYomiTrie = data.yomiTrie
        readingCorrectionTokenArray = data.tokenArray
        readingCorrectionSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        readingCorrectionSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        readingCorrectionSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        readingCorrectionSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignKotowazaDictionary(data: TripleDictionaryData) {
        kotowazaTangoTrie = data.tangoTrie
        kotowazaYomiTrie = data.yomiTrie
        kotowazaTokenArray = data.tokenArray
        kotowazaSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        kotowazaSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        kotowazaSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        kotowazaSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEnglishReadingDictionary(data: TripleDictionaryData?) {
        englishReadingDictionary = data
        if (!::graphBuilder.isInitialized) return
        graphBuilder.updateEnglishReadingDictionary(
            yomiTrie = data?.yomiTrie,
            tangoTrie = data?.tangoTrie,
            tokenArray = data?.tokenArray,
            succinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = data?.succinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = data?.succinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = data?.succinctBitVectorTangoLBS,
        )
    }

    fun loadSystemUserDictionaryFromFiles(context: Context) {
        val baseDir = File(context.filesDir, "system_user_dictionary")
        val yomiFile = File(baseDir, "yomi_system_user_dictionary.dat")
        val tangoFile = File(baseDir, "tango_system_user_dictionary.dat")
        val tokenFile = File(baseDir, "token_system_user_dictionary.dat")
        val posTableFile = File(baseDir, "pos_table_system_user_dictionary.dat")
        if (!yomiFile.exists() || !tangoFile.exists() || !tokenFile.exists() || !posTableFile.exists()) {
            releaseSystemUserDictionary()
            return
        }

        val tangoTrie = ObjectInputStream(BufferedInputStream(FileInputStream(tangoFile))).use {
            LOUDS().readExternalNotCompress(it)
        }
        val yomiTrie = ObjectInputStream(BufferedInputStream(FileInputStream(yomiFile))).use {
            LOUDSWithTermId().readExternalNotCompress(it)
        }
        val tokenArray = TokenArray()
        ObjectInputStream(BufferedInputStream(FileInputStream(tokenFile))).use {
            tokenArray.readExternal(it)
        }
        ObjectInputStream(BufferedInputStream(FileInputStream(posTableFile))).use {
            tokenArray.readPOSTable(it)
        }

        val dictionary = TripleDictionaryData(
            tangoTrie = tangoTrie,
            yomiTrie = yomiTrie,
            tokenArray = tokenArray,
            succinctBitVectorLBSYomi = SuccinctBitVector(yomiTrie.LBS),
            succinctBitVectorIsLeafYomi = SuccinctBitVector(yomiTrie.isLeaf),
            succinctBitVectorTokenArray = SuccinctBitVector(tokenArray.bitvector),
            succinctBitVectorTangoLBS = SuccinctBitVector(tangoTrie.LBS),
        )
        publishSystemUserDictionary(dictionary)
    }

    fun releaseSystemUserDictionary() {
        publishSystemUserDictionary(null)
    }

    @Synchronized
    private fun publishSystemUserDictionary(dictionary: TripleDictionaryData?) {
        graphBuilder.updateSystemUserDictionary(
            yomiTrie = dictionary?.yomiTrie,
            tangoTrie = dictionary?.tangoTrie,
            tokenArray = dictionary?.tokenArray,
            succinctBitVectorLBSYomi = dictionary?.succinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = dictionary?.succinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = dictionary?.succinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = dictionary?.succinctBitVectorTangoLBS,
        )
        systemUserPredictionDictionary = dictionary
    }

    fun isSystemUserDictionaryInitialized(): Boolean = systemUserPredictionDictionary != null

    fun configureLexicalEdgeScorer(scorer: LexicalEdgeScorer) {
        if (::findPath.isInitialized) {
            findPath.configureLexicalEdgeScorerProvider { scorer }
        }
    }

    /**
     * Pre-loads `libconverter_native.so` and materializes the native ConnectionMatrix handle
     * on a background thread so the very first keystroke incurs zero native setup latency.
     * Safe no-op on Lite edition where `libconverter_native.so` is absent.
     */
    fun prewarmNativeEngine() {
        val snapshot = runCatching { connectionMatrixSnapshot() }.getOrNull() ?: return
        snapshot.costTable.nativeHandle
    }

    /**
     * Runs an isolated, zero-side-effect startup warmup over the LOUDS dictionary lookup,
     * `GraphBuilder` (including omission + flick typo + tail prediction), and `FindPath` hot paths
     * so ART JIT compiles the Kotlin graph-building loops before the user's first keystroke.
     */
    suspend fun prewarmStartupHotPath() {
        prewarmNativeEngine()
        if (!::graphBuilder.isInitialized || !::findPath.isInitialized || !::connectionMatrix.isInitialized) {
            return
        }
        val connSnapshot = runCatching { connectionMatrixSnapshot() }.getOrNull() ?: return
        val warmupGraphSession = GraphBuilder.SessionState()
        val warmupFindPathSession = FindPath.SessionState()
        val warmupPredConfig = PredictionConfig(japanesePredictionEnabled = true)
        val warmupInputs = arrayOf("こんちは", "きょうはいい")
        for (sample in warmupInputs) {
            val graph = graphBuilder.constructGraph(
                str = sample,
                yomiTrie = systemYomiTrie,
                tangoTrie = systemTangoTrie,
                tokenArray = systemTokenArray,
                succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
                userDictionaryRepository = null,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = true,
                typoCorrectionOffsetScore = 3000,
                omissionSearchOffSetScore = 1900,
                graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
                mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
                beamWidth = 20,
                sessionState = warmupGraphSession,
                predictionConfig = warmupPredConfig,
                connectionMatrix = connSnapshot.costTable,
            )
            if (graph.isNotEmpty()) {
                findPath.backwardAStar(
                    graph = graph,
                    length = sample.length,
                    connectionMatrix = connSnapshot.costTable,
                    n = 4,
                    beamWidth = 20,
                    sessionState = warmupFindPathSession,
                    originalInput = sample,
                )
            }
        }
    }


    suspend fun getCandidatesOriginal(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        enableTypoCorrectionQwertyEnglish: Boolean = false,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()

        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffsetScore,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
            sessionState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
            predictionConfig = predictionConfig,
            connectionMatrix = tailConnMatrix,
        )

        val resultNBestFinalDeferred: List<Candidate> = if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000
                )
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            val rawNBest = findPath.backwardAStar(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
            if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(input, rawNBest, predictionConfig.aggressiveness, n)
            } else {
                rawNBest
            }
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                resultNBestFinalDeferred + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)
            val finalList = resultWithHankaku.sortedBy { it.score }
            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                finalList,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        Timber.d("Candidate Symbols: ${symbolListDeferred.map { it.string }}")

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrectionQwertyEnglish,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = true,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) return mergeClassifiedExactCandidates(
            input,
            resultNBestFinalDeferred.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultNBestFinalDeferred.size,
        )

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred + readingCorrectionListDeferred + predictiveSearchResult + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val resultListFinal =
            resultList.sortedWith(compareByDescending<Candidate> { it.standaloneUnigramMatched }
                .thenBy { it.score }.thenBy { it.string })

        val englishReadingDeferred = deferredEnglishReadingCandidates(input, resultList)
        return mergeClassifiedExactCandidates(
            input,
            resultListFinal + englishReadingDeferred + kotowazaListDeferred + symbolHalfWidthListDeferred + (englishDeferred + englishZenkaku).sortedBy { it.score } + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + hirakanaAndKana + yomiPartListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }

    suspend fun getCandidatesOriginalWithBunsetsu(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        enableTypoCorrectionQwertyEnglish: Boolean = false,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffsetScore,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
            sessionState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
            predictionConfig = predictionConfig,
            connectionMatrix = tailConnMatrix,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            val rawResult = findPath.backwardAStarWithBunsetsu(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
            if (predictionConfig.japanesePredictionEnabled) {
                rawResult.copy(
                    candidates = TailPredictionPromotionPolicy.apply(
                        input,
                        rawResult.candidates,
                        predictionConfig.aggressiveness,
                        n,
                    )
                )
            } else {
                rawResult
            }
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred.candidates)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)

            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultWithHankaku.splitPatterns,
                    splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        Timber.d("Candidate Symbols: ${symbolListDeferred.map { it.string }}")

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrectionQwertyEnglish,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = true,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) {
            val finalList =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
                primaryCandidateCount = resultNBestFinalDeferred.candidates.size,
            )
        }

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + predictiveSearchResult + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal =
            resultList.sortedWith(
                compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                    .thenBy { it.score }
                    .thenBy { it.string },
            ) + deferredEnglishReadingCandidates(input, resultList) + kotowazaListDeferred + symbolHalfWidthListDeferred + (englishDeferred + englishZenkaku).sortedBy { it.score } + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + hirakanaAndKana + yomiPartListDeferred + singleKanjiListDeferred

        return mergeClassifiedExactCandidates(
            input,
            BunsetsuCandidateResult(
                candidates = resultListFinal,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
                systemNgramMatchedCandidates = systemNgramMatchedCandidates,
            ),
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }

    suspend fun getCandidatesWithBunsetsuSeparation(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        enableTypoCorrectionQwertyEnglish: Boolean = false,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffsetScore,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
            sessionState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
            predictionConfig = predictionConfig,
            connectionMatrix = tailConnMatrix,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            val rawResult = findPath.backwardAStarWithBunsetsu(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
            if (predictionConfig.japanesePredictionEnabled) {
                rawResult.copy(
                    candidates = TailPredictionPromotionPolicy.apply(
                        input,
                        rawResult.candidates,
                        predictionConfig.aggressiveness,
                        n,
                    )
                )
            } else {
                rawResult
            }
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred.candidates)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)
            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultWithHankaku.splitPatterns,
                    splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrectionQwertyEnglish,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = true,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        if (input.length == 1) {
            val finalListOneLetter =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalListOneLetter,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
                primaryCandidateCount = resultNBestFinalDeferred.candidates.size,
            )
        }

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + predictiveSearchResult + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal = resultList.sortedWith(
            compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                .thenBy { it.score }
                .thenBy { it.string },
        )

        val finalList =
            resultListFinal + deferredEnglishReadingCandidates(input, resultList) + kotowazaListDeferred + (englishDeferred + englishZenkaku).sortedBy { it.score } + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + hirakanaAndKana + yomiPartListDeferred + symbolListDeferred + singleKanjiListDeferred

        return mergeClassifiedExactCandidates(
            input,
            BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
                systemNgramMatchedCandidates = systemNgramMatchedCandidates,
            ),
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }

    suspend fun getCandidates(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        enableTypoCorrectionQwertyEnglish: Boolean = false,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()

        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffsetScore,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
            sessionState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
            predictionConfig = predictionConfig,
            connectionMatrix = tailConnMatrix,
        )

        val resultNBestFinalDeferred: List<Candidate> = if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000
                )
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            val rawNBest = findPath.backwardAStar(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
            if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(input, rawNBest, predictionConfig.aggressiveness, n)
            } else {
                rawNBest
            }
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                resultNBestFinalDeferred + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)

            val finalList = resultWithHankaku.sortedBy { it.score }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                finalList,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrectionQwertyEnglish,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = true,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000
                ), Candidate(
                    string = input.replaceFirstChar { it.uppercaseChar() },
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4001
                ), Candidate(
                    string = input.uppercase(),
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4002
                ), Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        if (input.length == 1) return mergeClassifiedExactCandidates(
            input,
            resultNBestFinalDeferred.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultNBestFinalDeferred.size,
        )

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred + readingCorrectionListDeferred + predictiveSearchResult + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val resultListFinal =
            resultList.sortedWith(compareByDescending<Candidate> { it.standaloneUnigramMatched }
                .thenBy { it.score }.thenBy { it.string })

        return mergeClassifiedExactCandidates(
            input,
            resultListFinal + deferredEnglishReadingCandidates(input, resultList) + kotowazaListDeferred + (englishDeferred + englishZenkaku).sortedBy { it.score } + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + hirakanaAndKana + yomiPartListDeferred + symbolListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }

    internal data class ZenzaiDrafts(
        val candidates: List<Candidate>,
        val constrainedSearch: ConstrainedDraftSearch,
    )

    internal suspend fun prepareZenzaiDrafts(
        input: String,
        n: Int,
        userDictionaryRepository: UserDictionaryRepository,
        beamWidth: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        learnRepository: LearnRepository? = null,
    ): ZenzaiDrafts {
        val context = currentCoroutineContext()
        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            isOmissionSearchEnable = false,
            enableTypoCorrectionJapaneseFlick = false,
            typoCorrectionOffsetScore = 0,
            omissionSearchOffsetScore = 0,
            beamWidth = beamWidth,
            graphState = graphBuilder.createSessionState(),
        )
        val costs = connectionMatrixSnapshot().costTable
        // A* prunes the lists in place. Its forward scores and backpointers are not used by the
        // constrained search, so both views can share the dictionary nodes.
        val candidates = findPath.backwardAStar(
            originalInput = input,
            graph = graph.mapValuesTo(LinkedHashMap()) { (_, nodes) -> nodes.toMutableList() },
            length = input.length,
            connectionMatrix = costs,
            n = n,
            beamWidth = beamWidth,
            cancellationCheck = context::ensureActive,
            sessionState = findPath.createSessionState(),
        )
        return ZenzaiDrafts(candidates, ConstrainedDraftSearch(graph, input.length, costs))
    }

    private suspend fun buildWholeInputGraph(
        input: String,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int,
        graphState: GraphBuilder.SessionState?,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ) = graphBuilder.constructGraph(
        input,
        systemYomiTrie,
        systemTangoTrie,
        systemTokenArray,
        succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
        succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
        succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
        succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
        userDictionaryRepository = userDictionaryRepository,
        learnRepository = learnRepository,
        classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
        isOmissionSearchEnable = isOmissionSearchEnable,
        enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
        typoCorrectionOffsetScore = typoCorrectionOffsetScore,
        omissionSearchOffSetScore = omissionSearchOffsetScore,
        graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
        mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
        beamWidth = beamWidth,
        sessionState = graphState,
        spatialPriors = spatialPriors,
    )

    /**
     * Lightweight Viterbi-only N-best path search for Layer B reading verification.
     * Skips emoji, emoticon, symbol, single-kanji, English, prefix-yomi, temporal, and number
     * post-processing since [ViterbiCorrectionVerifier] only inspects exact-length lattice paths.
     */
    suspend fun getViterbiNBestOnly(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository? = null,
        typoCorrectionOffsetScore: Int = 3000,
        omissionSearchOffsetScore: Int = 1900,
        beamWidth: Int = 6,
        isOmissionSearchEnable: Boolean = false,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()
        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            beamWidth = beamWidth,
            graphState = null,
            spatialPriors = spatialPriors,
        )
        if (graph.isEmpty()) {
            return listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                )
            )
        }
        val connectionMatrix = connectionMatrixSnapshot()
        return findPath.backwardAStar(
            originalInput = input,
            graph = graph,
            length = input.length,
            connectionMatrix = connectionMatrix.costTable,
            n = n,
            beamWidth = beamWidth,
            cancellationCheck = { conversionContext.ensureActive() },
            sessionState = null,
        )
    }

    suspend fun getCandidatesWithoutPrediction(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        isOmissionSearchEnable: Boolean = false,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()

        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            beamWidth = beamWidth,
            graphState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
        )

        val resultNBestFinalDeferred: List<Candidate> = if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000
                )
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStar(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                resultNBestFinalDeferred + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)
            val finalList = resultWithHankaku.sortedBy { it.score }
            return mergeClassifiedExactCandidates(
                input,
                finalList,
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = false,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) return mergeClassifiedExactCandidates(
            input,
            resultNBestFinalDeferred.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultNBestFinalDeferred.size,
        )

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred + readingCorrectionListDeferred + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val resultListFinal =
            resultList.sortedWith(compareByDescending<Candidate> { it.standaloneUnigramMatched }
                .thenBy { it.score }.thenBy { it.string })

        return mergeClassifiedExactCandidates(
            input,
            resultListFinal + deferredEnglishReadingCandidates(input, resultList) + (englishDeferred + englishZenkaku).sortedBy { it.score } + symbolHalfWidthListDeferred + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + kotowazaListDeferred + hirakanaAndKana + yomiPartListDeferred + singleKanjiListDeferred,
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }

    suspend fun getCandidatesWithoutPredictionWithBunsetsu(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        typoCorrectionOffsetScore: Int,
        omissionSearchOffsetScore: Int,
        beamWidth: Int = 20,
        incrementalSessionState: IncrementalSessionState? = null,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
        isOmissionSearchEnable: Boolean = false,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        nBestCandidateCollector: NBestCandidateCollector? = null,
        spatialPriors: List<SpatialCharPrior?>? = null,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            classifiedDictionaries = activeClassifiedDictionaries(enabledDictionaryCategories),
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffSetScore = omissionSearchOffsetScore,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
            sessionState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                originalInput = input,
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                sessionState = incrementalSessionState?.pathState,
                candidateSegmentCollector = candidateSegmentCollector,
                chunkLatticeCollector = chunkLatticeCollector,
            )
        }
        nBestCandidateCollector?.collect(resultNBestFinalDeferred.candidates)
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val timeConversion = createCandidatesForTime(input)
            val dateConversion = createCandidatesForDateInDigit(input)

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = CANDIDATE_TYPE_KANJI_NUMBER,
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + timeConversion + dateConversion + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)

            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            // 3. Combine and return all generated candidates.
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultWithHankaku.splitPatterns,
                    splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
            )
        }

        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000),
            kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = getEnglishConversionCandidates(
            input = input,
            enablePrediction = predictionConfig.englishPredictionEnabled,
            prefixMode = false,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) {
            val finalList =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred
            return mergeClassifiedExactCandidates(
                input,
                BunsetsuCandidateResult(
                    candidates = finalList,
                    splitPatterns = resultNBestFinalDeferred.splitPatterns,
                    splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
                ),
                enabledDictionaryCategories, candidateSegmentCollector,
                primaryCandidateCount = resultNBestFinalDeferred.candidates.size,
            )
        }

        val yomiPartOfDeferred = if (input.length > 16) {
            emptyList()
        } else {
            systemYomiTrie.commonPrefixSearch(
                str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi
            ).asReversed()
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val kotowazaCommonPrefixDeferred = if (kotowazaDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.proverbEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = kotowazaYomiTrie,
                succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val yomiPartListDeferred: List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(
                    yomi,
                    systemSuccinctBitVectorLBSYomi,
                ), systemSuccinctBitVectorIsLeafYomi
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> systemTangoTrie.getLetter(
                            it.nodeId, systemSuccinctBitVectorTangoLBS
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val kotowazaListDeferred: List<Candidate> = kotowazaCommonPrefixDeferred.flatMap { yomi ->
            val termId = kotowazaYomiTrie.getTermIdShortArray(
                kotowazaYomiTrie.getNodeIndex(
                    yomi, kotowazaSuccinctBitVectorLBSYomi
                ), kotowazaSuccinctBitVectorIsLeafYomi
            )
            kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                termId, kotowazaSuccinctBitVectorTokenArray
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> kotowazaTangoTrie.getLetterShortArray(
                            it.nodeId, kotowazaSuccinctBitVectorTangoLBS
                        )
                    },
                    type = 16,
                    length = yomi.length.toUByte(),
                    score = if (yomi.length == input.length) {
                        it.wordCost.toInt()
                    } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                    },
                    leftId = kotowazaTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()]
                )
            }
        }

        val listOfDictionaryToday: List<Candidate> = createTemporalDictionaryCandidates(input)

        val convertYearToEra: List<Candidate> = when {
            input.matches(Regex("""\d{1,4}ねん""")) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        val classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + classifiedCandidates + listOfDictionaryToday + numbersDeferred + convertYearToEra

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal =
            resultList.sortedWith(
                compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                    .thenBy { it.score }
                    .thenBy { it.string },
            ) + deferredEnglishReadingCandidates(input, resultList) + (englishDeferred + englishZenkaku).sortedBy { it.score } + symbolHalfWidthListDeferred + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + kotowazaListDeferred + hirakanaAndKana + yomiPartListDeferred + singleKanjiListDeferred

        return mergeClassifiedExactCandidates(
            input,
            BunsetsuCandidateResult(
                candidates = resultListFinal,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
                systemNgramMatchedCandidates = systemNgramMatchedCandidates,
            ),
            enabledDictionaryCategories, candidateSegmentCollector,
            primaryCandidateCount = resultList.size,
        )

    }


    private fun mergeClassifiedExactCandidates(
        input: String,
        candidates: List<Candidate>,
        enabledCategories: Set<DictionaryCategory>,
        collector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int = candidates.size,
    ): List<Candidate> = ClassifiedExactCandidates.merge(
        input, candidates, classifiedDictionaries, enabledCategories,
        { findPath.scoreWholeInputCandidate(input, it, connectionMatrix, bunsetsu = false) },
        collector, primaryCandidateCount,
    )

    private fun mergeClassifiedExactCandidates(
        input: String,
        result: BunsetsuCandidateResult,
        enabledCategories: Set<DictionaryCategory>,
        collector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int = result.candidates.size,
    ): BunsetsuCandidateResult = ClassifiedExactCandidates.merge(
        input, result, classifiedDictionaries, enabledCategories,
        { findPath.scoreWholeInputCandidate(input, it, connectionMatrix, bunsetsu = true) },
        collector, primaryCandidateCount,
    )

    private fun createAsciiCaseCandidates(input: String): List<Candidate> {
        // ASCII text containing letters needs literal variants even with symbols or spaces.
        if (!input.isAllHalfWidthAscii() ||
            input.none { it in 'a'..'z' || it in 'A'..'Z' }
        ) return emptyList()

        return listOf(input, input.replaceFirstChar { it.uppercaseChar() }, input.uppercase())
            .mapIndexed { index, text ->
                Candidate(
                    string = text,
                    type = 29,
                    length = input.length.toUByte(),
                    score = 10000 + index,
                )
            }.distinctBy { it.string }
    }

    private fun getEnglishConversionCandidates(
        input: String,
        enableTypoCorrection: Boolean = false,
        enablePrediction: Boolean,
        prefixMode: Boolean,
    ): List<Candidate> {
        val legacyInput = when {
            input.isAllEnglishLetters() -> input
            input.isAllFullWidthAscii() -> input.toHankakuAlphabet()
            else -> null
        }
        val fallback = if (legacyInput == null) createAsciiCaseCandidates(input) else emptyList()
        return englishEngine.getConversionCandidates(
            input = legacyInput ?: input.toHankakuAlphabet(),
            legacyInput = legacyInput,
            enableTypoCorrection = enableTypoCorrection,
            enablePrediction = enablePrediction,
            prefixMode = prefixMode,
            fallback = fallback,
        ).ifEmpty { fallback }
    }

    private fun getEnglishCandidates(
        input: String,
        enableTypoCorrection: Boolean = false,
        enablePrediction: Boolean,
    ): List<Candidate> = if (enablePrediction) {
        englishEngine.getCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrection,
        )
    } else {
        englishEngine.getCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrection,
            enablePrediction = false,
        )
    }

    private fun kanaFormCandidate(
        input: String,
        halfWidth: Boolean,
        fallbackType: Byte,
        score: Int,
    ): Candidate {
        val text = if (halfWidth) input.toHankakuKatakana() else input.hiraToKata()
        val hasKana = if (halfWidth) {
            text.any { it in '\uFF66'..'\uFF9D' }
        } else {
            text.any { it !in '\uFF66'..'\uFF9F' && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.KATAKANA }
        }
        val type = if (!hasKana) fallbackType else if (halfWidth) {
            CANDIDATE_TYPE_HALF_WIDTH_KATAKANA
        } else {
            CANDIDATE_TYPE_KATAKANA
        }
        return Candidate(text, type, input.length.toUByte(), score)
    }

    fun getCandidatesEnglishKana(
        input: String,
        predictionConfig: PredictionConfig = PredictionConfig(),
    ): List<Candidate> {
        val inputToEnglish = input.replaceJapaneseCharactersForEnglish()
        val explicitDigitInput = input.takeIf { value ->
            value.isNotEmpty() && value.all { it in '0'..'9' || it in '０'..'９' }
        }
        val directJapaneseNumber = input.toNumber()
        val numberUnitCandidates = createCandidatesForJapaneseNumberWithUnit(input)
        val preferredNumberCandidate = when {
            numberUnitCandidates.isNotEmpty() -> numberUnitCandidates.first().string
            directJapaneseNumber != null -> directJapaneseNumber.second
            explicitDigitInput != null -> explicitDigitInput.convertFullWidthNumbersToHalfWidth()
            else -> null
        }
        val listJapaneseCandidates = buildList {
            add(Candidate(
                string = input, type = (1).toByte(), length = input.length.toUByte(), score = 3000
            ))
            add(kanaFormCandidate(input, halfWidth = false, fallbackType = 1, score = 3000))
            add(kanaFormCandidate(input, halfWidth = true, fallbackType = 1, score = 3000))
            add(Candidate(
                string = inputToEnglish,
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = inputToEnglish.replaceFirstChar { it.uppercaseChar() },
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = inputToEnglish.uppercase(),
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            if (preferredNumberCandidate != null && preferredNumberCandidate != input) {
                add(Candidate(
                    string = preferredNumberCandidate,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 3000
                ))
            }
        }

        val digitCandidates = when {
            directJapaneseNumber != null -> createDigitCandidates(
                directJapaneseNumber.second, input.length.toUByte()
            )

            numberUnitCandidates.isNotEmpty() -> emptyList()
            explicitDigitInput != null -> createDigitCandidates(
                explicitDigitInput,
                input.length.toUByte(),
            )
            else -> emptyList()
        }

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else {
            createAsciiCaseCandidates(input)
        }

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        val numbersConverted =
            digitCandidates + numberUnitCandidates + (englishDeferred + englishZenkaku).sortedBy { it.score }
        val temporalCandidates = createTemporalDictionaryCandidates(input)

        return listJapaneseCandidates + numbersConverted + temporalCandidates
    }

    private fun createTemporalDictionaryCandidates(input: String): List<Candidate> = when (input) {
        "きょう" -> {
            val today = Calendar.getInstance()
            createCandidatesForDate(today, input)
        }

        "きのう" -> {
            val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
            createCandidatesForDate(yesterday, input)
        }

        "あした" -> {
            val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
            createCandidatesForDate(tomorrow, input)
        }

        "いま" -> {
            val now = Calendar.getInstance()
            createCandidatesForTime(now, input)
        }

        "ことし" -> createCandidatesForRelativeYear(input, yearOffset = 0)
        "きょねん" -> createCandidatesForRelativeYear(input, yearOffset = -1)
        "らいねん" -> createCandidatesForRelativeYear(input, yearOffset = 1)
        else -> emptyList()
    }

    private fun createCandidatesForRelativeYear(input: String, yearOffset: Int): List<Candidate> {
        val calendar = Calendar.getInstance().apply { add(Calendar.YEAR, yearOffset) }
        val year = calendar.get(Calendar.YEAR)
        val reiwaYear = year - 2018
        val zodiac = listOf(
            "子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥"
        )[Math.floorMod(year - 4, 12)]
        val length = input.length.toUByte()

        val baseCandidates = mutableListOf(
            Candidate(
                string = "${year}年",
                type = 14,
                length = length,
                score = 7000,
                leftId = 1851,
                rightId = 1851
            ), Candidate(
                string = "${zodiac}年",
                type = 14,
                length = length,
                score = 7002,
                leftId = 1851,
                rightId = 1851
            )
        )

        if (reiwaYear > 0) {
            baseCandidates += Candidate(
                string = "令和${reiwaYear}年",
                type = 14,
                length = length,
                score = 7001,
                leftId = 1851,
                rightId = 1851
            )
            baseCandidates += Candidate(
                string = "R${reiwaYear}",
                type = 14,
                length = length,
                score = 7003,
                leftId = 1851,
                rightId = 1851
            )
        }

        return baseCandidates
    }

    private fun createDigitCandidates(inputDigits: String, inputLength: UByte): List<Candidate> {
        val halfWidthDigits = inputDigits.convertFullWidthNumbersToHalfWidth()
        val fullWidthDigits = halfWidthDigits.toFullWidthDigitsEfficient()

        val fullWidth = Candidate(
            string = fullWidthDigits,
            type = 22,
            length = inputLength,
            score = 8000,
            leftId = POS_ID_NUMBER_ARABIC,
            rightId = POS_ID_NUMBER_ARABIC
        )
        val halfWidth = Candidate(
            string = halfWidthDigits.convertFullWidthToHalfWidth(),
            type = 31,
            length = inputLength,
            score = 8000,
            leftId = POS_ID_NUMBER_ARABIC,
            rightId = POS_ID_NUMBER_ARABIC
        )
        val timeConversion = createCandidatesForTime(halfWidthDigits)
        val dateConversion = createCandidatesForDateInDigit(halfWidthDigits)

        val numberValue = halfWidthDigits.toLongOrNull()
        val numberCandidates = if (numberValue != null) {
            buildList {
                add(
                    Candidate(
                        string = numberValue.toKanji(),
                        type = CANDIDATE_TYPE_KANJI_NUMBER,
                        score = 2000,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_KANJI,
                        rightId = POS_ID_NUMBER_KANJI
                    )
                )
                add(
                    Candidate(
                        string = halfWidthDigits.addCommasToNumber(),
                        type = 19,
                        score = 8001,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_SEPARATED,
                        rightId = POS_ID_NUMBER_SEPARATED
                    )
                )
                add(
                    Candidate(
                        string = halfWidthDigits,
                        type = 18,
                        score = 8002,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_ARABIC,
                        rightId = POS_ID_NUMBER_ARABIC
                    )
                )
                add(
                    Candidate(
                        string = numberValue.convertToKanjiNotation(),
                        type = 23,
                        score = 7900,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_KANJI,
                        rightId = POS_ID_NUMBER_KANJI
                    )
                )
            }
        } else {
            emptyList()
        }

        return listOf(fullWidth, halfWidth) + timeConversion + dateConversion + numberCandidates
    }

    private fun createCandidatesForJapaneseNumberWithUnit(input: String): List<Candidate> {
        val unitMappings = listOf(
            "にん" to "人", "えん" to "円", "ぷん" to "分", "ふん" to "分", "じ" to "時"
        )

        for ((readingSuffix, unit) in unitMappings) {
            if (!input.endsWith(readingSuffix) || input.length <= readingSuffix.length) continue

            val numberReading = normalizeJapaneseNumberReadingForCounter(
                input.removeSuffix(readingSuffix),
                readingSuffix,
            ) ?: continue
            val number = numberReading.toNumber() ?: continue
            val isTimeLike = unit == "時" || unit == "分"
            val rightId = if (unit == "時") POS_ID_COUNTER_TIME else POS_ID_COUNTER_GENERIC

            return listOf(
                Candidate(
                    string = "${number.second}$unit",
                    type = if (isTimeLike) CANDIDATE_TYPE_TIME else 18,
                    length = input.length.toUByte(),
                    score = 8000,
                    leftId = POS_ID_NUMBER_ARABIC,
                    rightId = rightId
                ), Candidate(
                    string = "${number.first}$unit",
                    type = if (isTimeLike) 30 else 22,
                    length = input.length.toUByte(),
                    score = 8001,
                    leftId = POS_ID_NUMBER_ARABIC,
                    rightId = rightId
                )
            )
        }

        return emptyList()
    }

    private fun normalizeJapaneseNumberReadingForCounter(
        numberReading: String,
        counterReading: String,
    ): String? {
        fun isStandaloneOrAfterPlace(alias: String): Boolean {
            if (numberReading == alias) return true
            val prefix = numberReading.dropLast(alias.length)
            return listOf("じゅう", "ひゃく", "せん", "まん", "おく", "ちょう")
                .any(prefix::endsWith)
        }

        // 「し」は単独の四としては有効だが、現在扱っている助数詞の
        // 直前では通常語との衝突が大きい（しじ、しえん、しにん等）。
        if (numberReading.endsWith("し") && isStandaloneOrAfterPlace("し")) return null
        if (counterReading != "じ") return numberReading

        return when {
            numberReading.endsWith("よ") && isStandaloneOrAfterPlace("よ") ->
                numberReading.dropLast(1) + "よん"
            numberReading.endsWith("く") && isStandaloneOrAfterPlace("く") ->
                numberReading.dropLast(1) + "きゅう"
            else -> numberReading
        }
    }


    fun getSymbolEmojiCandidates(): List<Emoji> = emojiTokenArray.getNodeIds().map { nodeId ->
        emojiTangoTrie.getLetterShortArray(nodeId, emojiSuccinctBitVectorTangoLBS)
    }.distinct().map { symbol ->
        Emoji(
            symbol = symbol, category = categorizeEmoji(symbol)
        )
    }.sortByEmojiCategory()

    fun getSymbolEmoticonCandidates(): List<Emoticon> = emoticonTokenArray.getNodeIds().map {
        emoticonTangoTrie.getLetterShortArray(
            it, emoticonSuccinctBitVectorTangoLBS
        )
    }.distinct().map { symbol ->
        Emoticon(
            symbol = symbol, category = symbol.toEmoticonCategory()
        )
    }

    fun getSymbolCandidates(): List<Symbol> {
        // Generate the initial list of symbols
        val initialSymbols = symbolTokenArray.getNodeIds().map {
            if (it >= 0) {
                // Corrected: Restored the original 'symbolTangoTrie' variable name
                symbolTangoTrie.getLetterShortArray(
                    it, symbolSuccinctBitVectorTangoLBS
                )
            } else {
                ""
            }
        }.distinct().filterNot { it.isBlank() }

        val filteredSymbols = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            initialSymbols.filterNot { it.containsHentaigana() }
        } else {
            initialSymbols
        }

        return filteredSymbols.map { symbol ->
            Symbol(
                symbol = symbol, category = symbol.toSymbolCategory()
            )
        }
    }

    /**
     * 文字列に変体仮名が含まれているかを確認する拡張関数
     * 変体仮名のUnicode範囲: U+1B000..U+1B0FF
     */
    private fun String.containsHentaigana(): Boolean {
        return this.codePoints().anyMatch { codePoint ->
            codePoint in 0x1B000..0x1B0FF
        }
    }

    private fun createCandidatesForDate(
        calendar: Calendar, input: String
    ): List<Candidate> = DateCandidateProvider.provide(calendar, input)

    /**
     * 4桁の数字を時刻の候補に変換する。
     *
     * @param input "0000"から"2959"までの4桁の数字文字列。
     * @return 時刻の候補リスト。条件に合わない場合は空のリストを返す。
     */
    private fun createCandidatesForTime(input: String): List<Candidate> {
        // 入力が4桁の数字でない場合は早期リターン
        if (!input.matches(Regex("""\d{4}"""))) {
            return emptyList()
        }

        val number = input.toInt()

        // 全体の数値が 0 から 2959 の範囲内かチェック
        if (number !in 0..2959) {
            return emptyList()
        }

        // 下2桁（分）が 0 から 59 の範囲内かチェック
        val minutes = number % 100
        if (minutes > 59) { // Redundant 'minutes < 0' check removed
            return emptyList()
        }

        // 時間と分を2桁の文字列として取り出す
        val hoursStr = input.substring(0, 2)
        val minutesStr = input.substring(2, 4)

        val length = input.length.toUByte()

        // 2つのフォーマットの候補を作成
        val candidate1 = Candidate(
            string = "$hoursStr:$minutesStr",
            type = CANDIDATE_TYPE_TIME,
            length = length,
            score = 8000,
            leftId = 1851,
            rightId = 1851
        )

        val candidate2 = Candidate(
            string = "${hoursStr}時${minutesStr}分",
            type = CANDIDATE_TYPE_TIME,
            length = length,
            score = 8000,
            leftId = 1851,
            rightId = 1851
        )

        return listOf(candidate1, candidate2)
    }

    /**
     * 3桁または4桁の数字を月日の候補に変換する。
     *
     * @param input "101"から"1231"のような3桁または4桁の数字文字列。
     * @return 月日の候補リスト。条件に合わない場合は空のリストを返す。
     */
    private fun createCandidatesForDateInDigit(input: String): List<Candidate> {
        // 入力が3桁または4桁の数字でない場合は早期リターン
        if (!input.matches(Regex("""\d{3,4}"""))) {
            return emptyList()
        }

        // 最後の2桁を「日」、それより前を「月」として分割
        val dayStr = input.substring(input.length - 2)
        val monthStr = input.substring(0, input.length - 2)

        val month = monthStr.toInt()
        val day = dayStr.toInt()

        // 月が1から12の範囲内かチェック
        if (month !in 1..12) {
            return emptyList()
        }

        // 日が1から31の範囲内かチェック（簡略版）
        // ※より厳密にする場合は、月ごとの日数（30日、31日、閏年など）を考慮する必要があります。
        if (day !in 1..31) {
            return emptyList()
        }

        // 候補の文字列を作成（例: 5月12日）
        // .toInt()で変換しているため、"05"のような先頭のゼロは自動的に除去されます。
        val dateString = "${month}月${day}日"

        val length = input.length.toUByte()

        // 候補を作成
        val candidate = Candidate(
            string = dateString, type = CANDIDATE_TYPE_DIGIT_DATE,
            length = length, score = 8000, leftId = 1851, // 必要に応じて日付用のIDに変更
            rightId = 1851  // 必要に応じて日付用のIDに変更
        )

        return listOf(candidate)
    }

    private fun createCandidatesForEra(year: Int, input: String): List<Candidate> {
        // 元号名、開始年、終了年（null は現在まで）
        data class Era(val name: String, val start: Int, val end: Int?)

        val eras = listOf(
            Era("令和", 2019, null),    // 令和は継続中
            Era("平成", 1989, 2019),    // 平成は1989～2019
            Era("昭和", 1926, 1989),    // 昭和は1926～1989
            Era("大正", 1912, 1926),    // 大正は1912～1926
            Era("明治", 1868, 1912)     // 明治は1868～1912
        )

        val length = input.length.toUByte()

        fun formatEra(eraName: String, eraYear: Int) =
            eraName + if (eraYear == 1) "元年" else "${eraYear}年"

        return eras.filter { (_, start, end) ->
            year >= start && (end == null || year <= end)
        }.map { (name, start, _) ->
            val eraYear = year - start + 1
            Candidate(
                string = formatEra(name, eraYear),
                type = CANDIDATE_TYPE_ERA,
                length = length,
                score = 70000,
                leftId = 1851,
                rightId = 1851
            )
        }
    }

    private fun createCandidatesForTime(cal: Calendar, input: String): List<Candidate> {
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val minutePadded = minute.toString().padStart(2, '0')

        // 12時間表記と午前/午後
        val meridiem = if (hour24 < 12) "午前" else "午後"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }

        return listOf(
            // 例: "14時5分"
            Candidate(
                string = "${hour24}時${minute}分",
                type = 14,
                length = input.length.toUByte(),
                score = 7000,
                leftId = 1851,
                rightId = 1851
            ),
            // 例: "14:05"
            Candidate(
                string = "${
                    hour24.toString().padStart(2, '0')
                }:$minutePadded",
                type = 14,
                length = input.length.toUByte(),
                score = 7001,
                leftId = 1851,
                rightId = 1851
            ),
            // 例: "午後2時5分"
            Candidate(
                string = "$meridiem${hour12}時${minute}分",
                type = 14,
                length = input.length.toUByte(),
                score = 7003,
                leftId = 1851,
                rightId = 1851
            ),
            Candidate(
                string = "${hour12}時${minute}分",
                type = 14,
                length = input.length.toUByte(),
                score = 7004,
                leftId = 1851,
                rightId = 1851
            ),
            Candidate(
                string = "${
                    hour12.toString().padStart(2, '0')
                }:$minutePadded",
                type = 14,
                length = input.length.toUByte(),
                score = 7002,
                leftId = 1851,
                rightId = 1851
            ),
        )
    }

    private fun deferredFromDictionarySymbols(
        input: String,
        commonPrefixListString: List<String>,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        return commonPrefixListString.flatMap { yomi ->
            if (input.length > yomi.length) {
                return@flatMap emptyList<Candidate>()
            }
            val termIdArray = yomiTrie.getTermIdShortArray(
                yomiTrie.getNodeIndex(yomi, succinctBitVectorLBSYomi), succinctBitVectorIsLeafYomi
            )
            tokenArray.getListDictionaryByYomiTermIdShortArray(
                termIdArray, succinctBitVectorTokenArray
            ).map { entry ->
                Candidate(
                    string = when (entry.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> tangoTrie.getLetterShortArray(
                            entry.nodeId, succinctBitVectorTangoLBS
                        )
                    },
                    type = type,
                    length = yomi.length.toUByte(),
                    score = entry.wordCost.toInt() + predictionConfig.completionPenalty(
                        inputLength = input.length,
                        readingLength = yomi.length,
                        penaltyPerCharacter = 1_000,
                        longInputFlatPenalty = null,
                    ),
                    leftId = tokenArray.leftIds[entry.posTableIndex.toInt()],
                    rightId = tokenArray.rightIds[entry.posTableIndex.toInt()]
                ).withSymbolWidthType()
            }
        }
    }

    private fun predictedClassifiedCandidates(
        input: String,
        data: TripleDictionaryData,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        val selected = ArrayList<Candidate>(4)
        data.yomiTrie.forEachPredictiveMatch(
            prefix = input,
            maxReadingLength = input.length + predictionConfig.normalizedLookaheadCharacterCount,
            lbsIndex = data.succinctBitVectorLBSYomi,
            leafIndex = data.succinctBitVectorIsLeafYomi,
        ) { reading, termId ->
            if (predictionConfig.acceptsJapaneseReading(input.length, reading.length)) {
                val penalty = predictionConfig.completionPenalty(
                    inputLength = input.length,
                    readingLength = reading.length,
                    penaltyPerCharacter = 1_500,
                    longInputFlatPenalty = null,
                )
                data.tokenArray.forEachDictionaryByYomiTermId(termId, data.succinctBitVectorTokenArray) { pos, cost, node ->
                    val score = cost.toInt() + penalty
                    // Strict comparison retains the original stable sort's first-seen order on ties.
                    var insertion = selected.size
                    while (insertion > 0 && score < selected[insertion - 1].score) insertion--
                    if (insertion < 4) {
                        selected.add(insertion, Candidate(
                            string = data.surfaceFor(node, reading),
                            type = 9,
                            yomi = reading,
                            length = reading.length.toUByte(),
                            score = score,
                            leftId = data.tokenArray.leftIds[pos.toInt()],
                            rightId = data.tokenArray.rightIds[pos.toInt()],
                        ))
                        if (selected.size > 4) selected.removeAt(4)
                    }
                }
            }
        }
        return selected
    }

    private fun deferredFromDictionary(
        commonPrefixListString: List<String>,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte
    ): List<Candidate> = buildList {
        commonPrefixListString.forEach { yomi ->
            val termId = yomiTrie.getTermIdShortArray(
                yomiTrie.getNodeIndex(
                    yomi, succinctBitVectorLBSYomi
                ), succinctBitVectorIsLeafYomi
            )
            tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termId, succinctBitVectorTokenArray
            ) { posTableIndex, wordCost, nodeId ->
                add(
                    Candidate(
                        string = when (nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> tangoTrie.getLetterShortArray(
                                nodeId, succinctBitVectorTangoLBS
                            )
                        },
                        type = type,
                        length = yomi.length.toUByte(),
                        score = wordCost.toInt(),
                        leftId = tokenArray.leftIds[posTableIndex.toInt()],
                        rightId = tokenArray.rightIds[posTableIndex.toInt()]
                    ).withSymbolWidthType()
                )
            }
        }
    }

    private fun deferredEnglishReadingCandidates(
        input: String,
        existingCandidates: Iterable<Candidate>,
    ): List<Candidate> {
        val dictionary = englishReadingDictionary ?: return emptyList()
        val nodeIndex = dictionary.yomiTrie.getNodeIndex(
            input,
            dictionary.succinctBitVectorLBSYomi,
        )
        if (nodeIndex <= 0) return emptyList()
        val termId = dictionary.yomiTrie.getTermIdShortArray(
            nodeIndex,
            dictionary.succinctBitVectorIsLeafYomi,
        )
        val existingStrings = existingCandidates.asSequence().map { it.string }.toMutableSet()
        return buildList {
            fun addCandidate(candidate: Candidate) {
                if (existingStrings.add(candidate.string)) add(candidate)
            }

            fun addEnglishCaseCandidates(candidate: Candidate) {
                addCandidate(candidate)
                if (candidate.string.none { it in 'A'..'Z' || it in 'a'..'z' }) return

                val lowercase = candidate.string.lowercase(Locale.ROOT)
                val capitalized = lowercase.replaceFirstChar { char ->
                    char.uppercase(Locale.ROOT)
                }
                val uppercase = lowercase.uppercase(Locale.ROOT)
                addCandidate(candidate.withLiteralText(lowercase))
                addCandidate(
                    candidate.withLiteralText(capitalized).copy(
                        score = candidate.score + ENGLISH_READING_CAPITALIZED_SCORE_OFFSET,
                    )
                )
                addCandidate(
                    candidate.withLiteralText(uppercase).copy(
                        score = candidate.score + ENGLISH_READING_UPPERCASE_SCORE_OFFSET,
                    )
                )
            }

            dictionary.tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termId,
                dictionary.succinctBitVectorTokenArray,
            ) { posTableIndex, wordCost, nodeId ->
                val candidate = Candidate(
                    string = when (nodeId) {
                        -2 -> input
                        -1 -> input.hiraToKata()
                        else -> dictionary.tangoTrie.getLetterShortArray(
                            nodeId,
                            dictionary.succinctBitVectorTangoLBS,
                        )
                    },
                    type = 2,
                    length = input.length.toUByte(),
                    score = wordCost.toInt(),
                    leftId = dictionary.tokenArray.leftIds[posTableIndex.toInt()],
                    rightId = dictionary.tokenArray.rightIds[posTableIndex.toInt()],
                )
                addEnglishCaseCandidates(candidate)
            }
        }
    }

    private fun deferredFromDictionarySingleKanji(
        input: String,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte
    ): List<Candidate> {
        val termIdArray = yomiTrie.getTermIdShortArray(
            yomiTrie.getNodeIndex(input, succinctBitVectorLBSYomi), succinctBitVectorIsLeafYomi
        )
        return buildList {
            tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termIdArray, succinctBitVectorTokenArray
            ) { posTableIndex, wordCost, nodeId ->
                add(
                    Candidate(
                        string = when (nodeId) {
                            -2 -> input
                            -1 -> input.hiraToKata()
                            else -> tangoTrie.getLetterShortArray(
                                nodeId, succinctBitVectorTangoLBS
                            )
                        },
                        type = type,
                        length = input.length.toUByte(),
                        score = wordCost.toInt(),
                        leftId = tokenArray.leftIds[posTableIndex.toInt()],
                        rightId = tokenArray.rightIds[posTableIndex.toInt()]
                    )
                )
            }
        }
    }

    private fun deferredPrediction(
        input: String,
        yomiTrie: LOUDSWithTermId,
        succinctBitVector: SuccinctBitVector,
        predictionConfig: PredictionConfig,
    ): List<String> {
        val maxReadingLength = predictionConfig.maxJapanesePredictionReadingLength(input.length)
            ?: return emptyList()
        return yomiTrie.predictiveSearch(input, succinctBitVector, maxReadingLength)
            .filter { it.length > input.length }
    }

    private fun buildPredictiveCandidatesIncludingSystemUser(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> = predictSystemDictionaryCandidates(
        input = input,
        config = predictionConfig,
        systemDictionary = systemPredictionDictionary,
        systemUserDictionary = systemUserPredictionDictionary,
    )

    private fun deferredPredictionEmojiSymbols(
        input: String,
        yomiTrie: LOUDSWithTermId,
        succinctBitVector: SuccinctBitVector,
        predictionConfig: PredictionConfig,
        enabled: Boolean,
    ): List<String> {
        if (!enabled) return emptyList()
        if (input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH) return emptyList()
        val maxReadingLength = maxSymbolEmojiReadingLength(input.length, predictionConfig)
        return yomiTrie.predictiveSearch(input, succinctBitVector, maxReadingLength)
    }

    private fun getClassifiedCandidates(
        input: String,
        categories: Set<DictionaryCategory>,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        if (!predictionConfig.japanesePredictionEnabled || !predictionConfig.externalMozcEnabled ||
            input.length < predictionConfig.normalizedMinimumInputLength) return emptyList()
        if (input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH) return emptyList()
        return activeClassifiedDictionaries(categories).flatMap { (category, data) ->
            predictedClassifiedCandidates(input, data, predictionConfig)
                .map { it.copy(dictionaryCategories = setOf(category)) }
        }.groupBy { it.copy(dictionaryCategories = emptySet()) }.map { (_, candidates) ->
            candidates.first().copy(dictionaryCategories = candidates.flatMap { it.dictionaryCategories }.toSet())
        }
    }

    private fun generateNumberCandidates(
        input: String,
        showSymbolCandidates: Boolean = true,
    ): List<Candidate> {
        val numPair = input.toNumber()
        val expoPair = input.toNumberExponent()

        return if (numPair != null) {
            val (firstNum, secondNum) = numPair // firstNum: 全角, secondNum: 半角
            val numberAsLong = secondNum.toLongOrNull()

            // 候補リストを構築
            val candidates = mutableListOf<Candidate>()

            // 1. 伝統的な漢数字 (例: 十, 百二十三)
            if (numberAsLong != null) {
                candidates.add(
                    Candidate(
                        string = numberAsLong.toKanji(), type = CANDIDATE_TYPE_KANJI_NUMBER,
                        length = input.length.toUByte(), score = 8000, // 優先度を調整
                        leftId = POS_ID_NUMBER_KANJI, rightId = POS_ID_NUMBER_KANJI
                    )
                )
            }

            // 2. 単位付き漢数字 (例: 1億2345万)
            if (numberAsLong != null) {
                candidates.add(
                    Candidate(
                        string = numberAsLong.convertToKanjiNotation(),
                        type = 17,
                        length = input.length.toUByte(),
                        score = 8000,
                        leftId = POS_ID_NUMBER_KANJI,
                        rightId = POS_ID_NUMBER_KANJI
                    )
                )
            }

            // 3. 全角・半角数字 (例: １２３, 123)
            listOf(firstNum, secondNum).forEach {
                candidates.add(
                    Candidate(
                        string = it,
                        type = if (it == firstNum) (30).toByte() else (31).toByte(),
                        length = input.length.toUByte(),
                        score = 8002,
                        leftId = POS_ID_NUMBER_ARABIC,
                        rightId = POS_ID_NUMBER_ARABIC
                    )
                )
            }

            // 4. カンマ区切り数字 (例: 123,456)
            candidates.add(
                Candidate(
                    string = secondNum.addCommasToNumber(),
                    type = 19,
                    length = input.length.toUByte(),
                    score = 8001,
                    leftId = POS_ID_NUMBER_SEPARATED,
                    rightId = POS_ID_NUMBER_SEPARATED
                )
            )

            // 5. 指数表記 (例: 10⁸)
            if (expoPair != null) {
                candidates.add(
                    Candidate(
                        string = expoPair.first,
                        type = 20,
                        length = input.length.toUByte(),
                        score = 8003,
                        leftId = POS_ID_NUMBER_ARABIC,
                        rightId = POS_ID_NUMBER_ARABIC
                    )
                )
            }

            candidates += createJapaneseNumberValueBasedCandidates(
                input = input,
                showSymbolCandidates = showSymbolCandidates,
            )

            candidates

        } else {
            emptyList()
        }
    }

    /**
     * Candidate リストを処理し、
     * string に全角数字が含まれる場合、それを半角数字に変換した
     * 新しい Candidate をリストに追加します。
     *
     * @param originalData 元の Pair<List<Candidate>, List<Int>>
     * @return 元の候補と、半角変換された候補の両方を含む新しい Pair
     */
    private fun addHalfWidthCandidates(
        originalData: Pair<List<Candidate>, List<Int>>
    ): Pair<List<Candidate>, List<Int>> {

        val originalList = originalData.first
        val intList = originalData.second

        // flatMap を使ってリストを変換・拡張します
        val newList = originalList.flatMap { candidate ->
            // 1. string に全角数字が含まれているかチェック
            if (candidate.string.containsFullWidthNumber()) {

                // 表示・確定文字列と読み対応を一緒に変換し、辞書の出自は保持する。
                val newCandidate = candidate.transformLiteralText { it.convertFullWidthNumbersToHalfWidth() }.copy(
                    type = 31, score = candidate.score + 6000
                )

                // 4. 元の候補 (例: １８時) と、
                //    新しい候補 (例: 18時) の両方をリストとして返す
                listOf(candidate, newCandidate)

            } else {
                // 5. 全角数字を含まない場合は、元の候補だけをリストとして返す
                listOf(candidate)
            }
        }.distinct() // 最後にリスト全体の重複を除去します

        // 6. 新しく作成した候補リストと、元の Int リストで Pair を再構築して返す
        return Pair(newList, intList)
    }

    private fun addHalfWidthCandidates(
        originalData: BunsetsuCandidateResult
    ): BunsetsuCandidateResult {
        val newList = addHalfWidthCandidates(originalData.candidates)
        return BunsetsuCandidateResult(
            candidates = newList,
            splitPatterns = originalData.splitPatterns,
            splitPatternByCandidateString = originalData.splitPatternByCandidateString
        )
    }

    /**
     * Candidate リストを処理し、
     * string に全角数字が含まれる場合、それを半角数字に変換した
     * 新しい Candidate をリストに追加します。
     *
     * @param originalList 元の List<Candidate>
     * @return 元の候補と、半角変換された候補の両方を含む新しい List
     */
    private fun addHalfWidthCandidates(
        originalList: List<Candidate>
    ): List<Candidate> {

        // flatMap を使ってリストを変換・拡張します
        val newList = originalList.flatMap { candidate ->
            // 1. string に全角数字が含まれているかチェック
            if (candidate.string.containsFullWidthNumber()) {

                // 表示・確定文字列と読み対応を一緒に変換し、辞書の出自は保持する。
                val newCandidate = candidate.transformLiteralText { it.convertFullWidthAlnumToHalfWidth() }.copy(
                    type = 31, score = candidate.score + 6000
                )

                // 4. 元の候補 (例: １８時) と、
                //    新しい候補 (例: 18時) の両方をリストとして返す
                listOf(candidate, newCandidate)

            } else {
                // 5. 全角数字を含まない場合は、元の候補だけをリストとして返す
                listOf(candidate)
            }
        }.distinct() // 最後にリスト全体の重複を除去します

        // 6. 新しく作成した候補リストを返す
        return newList
    }

}
