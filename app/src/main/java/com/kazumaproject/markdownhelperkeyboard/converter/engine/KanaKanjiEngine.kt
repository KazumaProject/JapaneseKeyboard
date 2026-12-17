package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NBestCandidateCollector
import android.content.Context
import android.os.Build
import androidx.core.text.isDigitsOnly
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.convertFullWidthToHalfWidth
import com.kazumaproject.core.domain.extensions.isAllFullWidthNumericSymbol
import com.kazumaproject.core.domain.extensions.isAllHalfWidthNumericSymbol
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
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NumeralCounterOrthography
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
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.EstimatedReadingResult
import com.kazumaproject.markdownhelperkeyboard.converter.reverse.JapaneseReadingEstimator
import com.kazumaproject.markdownhelperkeyboard.converter.trace.BoundaryTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.CandidateTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ConversionTrace
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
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
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumberAndExponent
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
private val YEAR_NEN_REGEX = Regex("""\d{1,4}ねん""")

private fun isYearNenInput(input: String): Boolean =
    input.length in 3..6 && input[0] in '0'..'9' && input.endsWith("ねん") && YEAR_NEN_REGEX.matches(input)

private fun isPureKanaWithoutAsciiOrFullWidthAscii(input: String): Boolean {
    for (i in 0 until input.length) {
        val c = input[i]
        if (c in ' '..'~' || c in 'Ａ'..'Ｚ' || c in 'ａ'..'ｚ' || c in '０'..'９' || c == '’' || c == '\t') {
            return false
        }
    }
    return true
}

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
    return createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
    ) : AutoCloseable {
        private val residentSessionLock = Any()

        @Volatile
        internal var isClosed: Boolean = false
            private set

        @Volatile
        internal var residentSession: com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession? = null

        private val latestCancelRevision = java.util.concurrent.atomic.AtomicLong(0L)

        internal fun setCancelRevision(revision: Long) {
            if (revision == 0L) return
            var prev = latestCancelRevision.get()
            while (prev < revision && !latestCancelRevision.compareAndSet(prev, revision)) {
                prev = latestCancelRevision.get()
            }
            val monotonicRev = maxOf(prev, revision)
            residentSession?.setCancelRevision(monotonicRev)
        }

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
            residentSession?.reset()
        }

        internal fun closeResidentSession() {
            val s = synchronized(residentSessionLock) {
                val current = residentSession
                residentSession = null
                current
            }
            s?.close()
        }

        internal fun installResidentSession(
            created: com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession?,
        ): com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession? {
            if (created == null) return null
            var rejected = false
            var seededRev = 0L
            val displaced = synchronized(residentSessionLock) {
                if (isClosed) {
                    rejected = true
                    null
                } else {
                    seededRev = latestCancelRevision.get()
                    if (seededRev != 0L) {
                        created.setCancelRevision(seededRev)
                    }
                    val previous = residentSession
                    residentSession = created
                    previous
                }
            }
            if (!rejected) {
                val postRev = latestCancelRevision.get()
                if (postRev > seededRev) {
                    created.setCancelRevision(postRev)
                }
            }
            if (rejected) {
                created.close()
                return null
            }
            if (displaced !== created) {
                displaced?.close()
            }
            return created
        }

        override fun close() {
            val s = synchronized(residentSessionLock) {
                isClosed = true
                val current = residentSession
                residentSession = null
                current
            }
            s?.close()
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

    @Volatile
    private var activeLexicalScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP

    fun createIncrementalSessionState(): IncrementalSessionState = IncrementalSessionState(
        graphState = graphBuilder.createSessionState(),
        pathState = findPath.createSessionState(),
    )

    private data class NativeDictionarySnapshot(
        val yomiTrie: LOUDSWithTermId,
        val tangoTrie: LOUDS,
        val tokenArray: TokenArray,
        val yomiLbs: SuccinctBitVector,
        val yomiLeaf: SuccinctBitVector,
        val tokenBv: SuccinctBitVector,
        val tangoLbs: SuccinctBitVector,
        val connectionMatrix: ConnectionMatrix.CostTable,
    )

    private fun captureNativeDictionarySnapshotOrNull(): NativeDictionarySnapshot? = synchronized(this) {
        if (
            !::connectionMatrix.isInitialized ||
            !::systemYomiTrie.isInitialized ||
            !::systemTangoTrie.isInitialized ||
            !::systemTokenArray.isInitialized
        ) {
            return null
        }
        NativeDictionarySnapshot(
            yomiTrie = systemYomiTrie,
            tangoTrie = systemTangoTrie,
            tokenArray = systemTokenArray,
            yomiLbs = systemSuccinctBitVectorLBSYomi,
            yomiLeaf = systemSuccinctBitVectorIsLeafYomi,
            tokenBv = systemSuccinctBitVectorTokenArray,
            tangoLbs = systemSuccinctBitVectorTangoLBS,
            connectionMatrix = connectionMatrix,
        )
    }

    fun createNativeResidentSession(
        beamWidth: Int = 20,
        enableOmission: Boolean = false,
        omissionOffsetScore: Int = 1900,
        useMozcSegmenter: Boolean = isMozcParityEnabled(),
    ): com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession? {
        val snapshot = captureNativeDictionarySnapshotOrNull() ?: return null
        val scorer = if (::findPath.isInitialized) findPath.currentLexicalEdgeScorer() else activeLexicalScorer
        val ngramScorer = if (::findPath.isInitialized) findPath.currentNgramRuleScorer() else null
        val mozcEnabled = useMozcSegmenter && isMozcParityEnabled()
        val mozcTarget = if (mozcEnabled) mozcSegmenter else null
        val mozcMode = if (mozcTarget != null) 3 else 0 // ONLY_EDGE = 3
        val keepAllNodes = isMozcParityEnabled()
        return com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.createResidentSession(
            yomiTrie = snapshot.yomiTrie,
            tangoTrie = snapshot.tangoTrie,
            tokenArray = snapshot.tokenArray,
            yomiLbs = snapshot.yomiLbs,
            yomiLeaf = snapshot.yomiLeaf,
            tokenBv = snapshot.tokenBv,
            tangoLbs = snapshot.tangoLbs,
            connectionMatrix = snapshot.connectionMatrix,
            mozcBoundaryMode = mozcMode,
            beamWidth = beamWidth,
            enableOmission = enableOmission,
            omissionOffsetScore = omissionOffsetScore,
            keepAllNodes = keepAllNodes,
            ngramRuleScorer = ngramScorer,
            lexicalScorer = scorer,
            mozcSegmenter = mozcTarget,
        )
    }

    private fun getOrCreateResidentSession(
        state: IncrementalSessionState,
        beamWidth: Int,
        enableOmission: Boolean,
        omissionOffsetScore: Int,
        useMozcSegmenter: Boolean,
    ): com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession? {
        if (state.isClosed) return null
        val scorer = if (::findPath.isInitialized) findPath.currentLexicalEdgeScorer() else activeLexicalScorer
        val ngramScorer = if (::findPath.isInitialized) findPath.currentNgramRuleScorer() else null
        val mozcEnabled = useMozcSegmenter && isMozcParityEnabled()
        val mozcHandle = if (mozcEnabled) mozcSegmenter?.nativeHandle ?: 0L else 0L
        val mozcMode = if (mozcEnabled && mozcHandle != 0L) 3 else 0
        val keepAllNodes = isMozcParityEnabled()
        val existing = state.residentSession
        if (
            existing != null &&
            existing.isValid &&
            existing.beamWidth == beamWidth &&
            existing.enableOmission == enableOmission &&
            existing.omissionOffsetScore == omissionOffsetScore &&
            existing.mozcSegmenterHandle == mozcHandle &&
            existing.mozcBoundaryMode == mozcMode &&
            existing.keepAllNodes == keepAllNodes &&
            existing.lexHandle == scorer.nativeHandle &&
            existing.vocabHandle == scorer.nativeVocabHandle &&
            existing.ngramRuleScorerIdentity === ngramScorer
        ) {
            return existing
        }
        state.closeResidentSession()
        if (state.isClosed) return null
        val created = createNativeResidentSession(
            beamWidth = beamWidth,
            enableOmission = enableOmission,
            omissionOffsetScore = omissionOffsetScore,
            useMozcSegmenter = useMozcSegmenter,
        )
        return state.installResidentSession(created)
    }

    private fun isResidentSessionInputLengthValid(input: String): Boolean =
        input.isNotEmpty() && input.length <= 4095

    /** Pure Japanese kana/kanji check used ONLY for Step-1 speculative Best1 preview (Single-Paint). */
    private fun isPureJapaneseForBest1Preview(input: String): Boolean {
        if (input.isEmpty() || input.length > 255) return false
        for (i in 0 until input.length) {
            val code = input[i].code
            val isJapaneseKanaOrMark =
                (code in 0x3041..0x3096) ||
                    (code in 0x30A1..0x30FA) ||
                    code == 0x30FC ||
                    code == 0x3001 ||
                    code == 0x3002
            if (!isJapaneseKanaOrMark) return false
        }
        return true
    }

    private fun isAsciiAlphaChar(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z')

    /**
     * Phase 3 timer-free Live Conversion ON Step 1 (Single-Paint guaranteed):
     * Only runs when Best1 is mathematically guaranteed 100% identical to final Exact K-Best[0]
     * (SystemNgram disabled, TailPrediction inactive, JointReranker inactive) so the editor text
     * is NEVER rewritten after display.
     */
    internal suspend fun queryBest1LivePreview(
        input: String,
        incrementalSessionState: IncrementalSessionState?,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int = 3000,
        omissionSearchOffsetScore: Int,
        beamWidth: Int,
        bunsetsuSeparation: Boolean = false,
        predictionConfig: PredictionConfig = PredictionConfig(),
        spatialPriors: List<SpatialCharPrior?>? = null,
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): Candidate? {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (bridge.disableResidentSessionForTest || !bridge.isAvailable) return null
        if (incrementalSessionState == null) return null
        // Strict zero-rewrite single-paint guarantee: never emit unverified Best1 when SystemNgram
        // or TailPredictionPromotionPolicy could promote a different candidate to rank 1.
        val activeSysNgram = if (::findPath.isInitialized) {
            findPath.currentSystemNgramDictionary()
        } else {
            com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.current()
        }
        if (activeSysNgram.ruleCount != 0) return null
        if (enabledDictionaryCategories.isNotEmpty()) return null
        if (predictionConfig.japanesePredictionEnabled && input.length >= 2) return null
        if (!isPureJapaneseForBest1Preview(input)) return null
        val userEmpty = try {
            userDictionaryRepository.isEmptyForConversionOrNull()
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        } ?: return null
        if (learnRepository != null) {
            val supported = try {
                learnRepository.isSupportedForResidentSuffix()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
            if (!supported) return null
        }

        val session = getOrCreateResidentSession(
            state = incrementalSessionState,
            beamWidth = beamWidth,
            enableOmission = isOmissionSearchEnable,
            omissionOffsetScore = omissionSearchOffsetScore,
            useMozcSegmenter = bunsetsuSeparation,
        ) ?: return null
        if (!syncResidentSessionWithPersonalDictionaries(
                session = session,
                input = input,
                userDictionaryRepository = userDictionaryRepository,
                userEmpty = userEmpty,
                learnRepository = learnRepository,
                learningStrength = learningStrength,
                enabledDictionaryCategories = enabledDictionaryCategories,
                isOmissionSearchEnable = isOmissionSearchEnable,
                omissionSearchOffsetScore = omissionSearchOffsetScore,
                enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                spatialPriors = spatialPriors,
            )
        ) return null
        session.clearEphemeralTail()
        val rich = session.solveRichAlreadySynced(
            expectedRevision = expectedRevision,
            mode = 0, // BEST1_PREVIEW
            nBest = 1,
            confluenceWindow = 0,
            collectSplits = false,
            collectSegments = true,
        ) ?: return null
        if (rich.surfaces.isEmpty()) return null

        val surface = rich.surfaces[0]
        val yomi = rich.yomis[0]
        val cost = rich.meta[0]
        val lr = rich.meta[1]
        val leftId = (lr shr 16).toShort()
        val rightId = (lr and 0xFFFF).toShort()
        val srcMask = rich.meta[2]
        val corrMask = rich.meta[3]
        val tailInc = (rich.meta[4] and 1) != 0
        val cats = decodeResidentCategories(rich.candCatsFlat, 1, 0)

        val segs = ArrayList<CandidateConversionSegment>()
        val bounds = rich.segBounds
        val tangos = rich.segTangos
        if (bounds != null && tangos != null && bounds.size >= 2) {
            val s0 = bounds[0]
            val s1 = bounds[1]
            val totalSegs = tangos.size
            val offSpos = 2
            val offEpos = 2 + totalSegs
            for (si in s0 until s1) {
                segs.add(CandidateConversionSegment(bounds[offSpos + si], bounds[offEpos + si], tangos[si]))
            }
        }
        val base = Candidate(
            string = surface,
            type = resolveResidentCandidateType(surface, srcMask),
            length = input.length.toUByte(),
            score = cost,
            yomi = yomi,
            correctionMask = corrMask,
            tailIncompleteSignal = tailInc,
            leftId = leftId,
            rightId = rightId,
            dictionaryOrigins = resolveResidentDictionaryOrigins(srcMask),
            dictionaryCategories = cats,
            conversionSegments = segs,
            fullLength = input.length,
        )
        return NumeralCounterOrthography.normalize(input, listOf(base)).firstOrNull() ?: base
    }

    private fun resolveResidentCandidateType(surface: String, srcMask: Int): Byte = when {
        (srcMask and 8) != 0 -> com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
        (srcMask and 4) != 0 -> com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
        surface.isAllFullWidthNumericSymbol() -> 30.toByte()
        surface.isAllHalfWidthNumericSymbol() -> 31.toByte()
        else -> 1.toByte()
    }

    private fun resolveResidentDictionaryOrigins(srcMask: Int): Set<com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin> {
        val hasLearned = (srcMask and 8) != 0
        val hasUser = (srcMask and 4) != 0
        return when {
            hasLearned && hasUser -> setOf(
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.LEARNED_DICTIONARY,
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.USER_DICTIONARY,
            )
            hasLearned -> setOf(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.LEARNED_DICTIONARY)
            hasUser -> setOf(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.USER_DICTIONARY)
            else -> emptySet()
        }
    }

    private fun decodeResidentCategories(
        candCatsFlat: IntArray?,
        count: Int,
        index: Int,
    ): Set<DictionaryCategory> {
        if (candCatsFlat == null || candCatsFlat.size <= count) return emptySet()
        val c0 = candCatsFlat[index]
        val c1 = candCatsFlat[index + 1]
        if (c1 <= c0) return emptySet()
        val allCats = DictionaryCategory.entries
        val base = count + 1
        if (c1 - c0 == 1) {
            val ord = candCatsFlat[base + c0]
            return if (ord in allCats.indices) setOf(allCats[ord]) else emptySet()
        }
        val set = LinkedHashSet<DictionaryCategory>(c1 - c0)
        for (ci in c0 until c1) {
            val ord = candCatsFlat[base + ci]
            if (ord in allCats.indices) set.add(allCats[ord])
        }
        return set
    }

    @Suppress("UNCHECKED_CAST")
    private fun reconstructChunkLatticeFromNative(
        pack: Array<Any?>?,
        length: Int,
        tailPredActive: Boolean,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): ChunkLattice? {
        if (pack == null || pack.size < 5) return null
        val chunkOffsets = pack[0] as? IntArray ?: return null
        val surfaces = pack[1] as? Array<String> ?: return null
        val yomis = pack[2] as? Array<String> ?: return null
        val meta = pack[3] as? IntArray ?: return null
        val catsFlat = pack[4] as? IntArray
        val chunkCount = chunkOffsets.size - 1
        if (chunkCount < 2) return null
        val totalCands = chunkOffsets[chunkCount]
        if (surfaces.size < totalCands || yomis.size < totalCands || meta.size < totalCands * 5) return null

        val chunks = ArrayList<List<com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate>>(chunkCount)
        for (t in 0 until chunkCount) {
            val c0 = chunkOffsets[t]
            val c1 = chunkOffsets[t + 1]
            if (c1 <= c0) return null
            val list = ArrayList<com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate>(c1 - c0)
            for (ci in c0 until c1) {
                val base = ci * 5
                val internalCost = meta[base + 0]
                val lr = meta[base + 1]
                val leftId = (lr shr 16).toShort()
                val rightId = (lr and 0xFFFF).toShort()
                val corrMask = meta[base + 2]
                val srcMask = meta[base + 3]
                val flags = meta[base + 4]
                list.add(
                    com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate(
                        surface = surfaces[ci],
                        yomi = yomis[ci],
                        internalCost = internalCost,
                        leftId = leftId,
                        rightId = rightId,
                        correctionMask = corrMask,
                        sourceMask = srcMask,
                        categories = decodeResidentCategories(catsFlat, totalCands, ci),
                        tailIncompleteSignal = (flags and 1) != 0,
                        isTailPred = (flags and 2) != 0,
                    )
                )
            }
            chunks.add(list)
        }
        val firstChunk = chunks.first()
        val lastChunk = chunks.last()
        val bosCosts = IntArray(firstChunk.size) { i -> connectionMatrix.cost(0, firstChunk[i].leftId.toInt()) }
        val eosCosts = IntArray(lastChunk.size) { i -> connectionMatrix.cost(lastChunk[i].rightId.toInt(), 0) }
        val boundaryCosts = Array(chunkCount - 1) { t ->
            val prev = chunks[t]
            val next = chunks[t + 1]
            val table = IntArray(prev.size * next.size)
            for (i in prev.indices) {
                val rid = prev[i].rightId.toInt()
                val rowOffset = i * next.size
                for (j in next.indices) {
                    table[rowOffset + j] = connectionMatrix.cost(rid, next[j].leftId.toInt())
                }
            }
            table
        }
        val lattice = ChunkLattice(
            length = length,
            tailPredActive = tailPredActive,
            chunks = chunks,
            bosCosts = bosCosts,
            eosCosts = eosCosts,
            boundaryCosts = boundaryCosts,
        )
        return if (lattice.hasMultiChunkAmbiguity()) lattice else null
    }

    // Matches String.hasNConsecutiveChars(4) which uses Regex("(.)\\1{4,}") -> 5+ identical chars.
    private fun hasOmissionSkipRun(s: String): Boolean {
        var run = 1
        for (i in 1 until s.length) {
            if (s[i] == s[i - 1]) {
                if (++run >= 5) return true
            } else {
                run = 1
            }
        }
        return false
    }

    private suspend fun syncResidentSessionWithPersonalDictionaries(
        session: com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession,
        input: String,
        userDictionaryRepository: UserDictionaryRepository,
        userEmpty: Boolean,
        learnRepository: LearnRepository?,
        learningStrength: LearningStrength = LearningStrength.HIGH,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        isOmissionSearchEnable: Boolean = false,
        omissionSearchOffsetScore: Int = 1900,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        typoCorrectionOffsetScore: Int = 3000,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ): Boolean {
        val userRev = userDictionaryRepository.conversionRevision
        val hasLearn = learnRepository != null && learningStrength.isEnabled
        val learnRev = if (hasLearn) {
            (learnRepository!!.conversionRevision * 31L) + learningStrength.ordinal
        } else {
            -1L
        }
        val classifiedGen = classifiedStateGeneration
        val classifiedIndex = if (enabledDictionaryCategories.isNotEmpty()) {
            activeClassifiedSnapshot(enabledDictionaryCategories).index
        } else {
            null
        }
        val engGen = englishReadingGeneration.get()
        val engReading = englishReadingDictionary
        val sysUserGen = systemUserDictGeneration.get()
        val sysUser = systemUserPredictionDictionary
        if (
            session.lastUserDictRevision != userRev ||
            session.lastLearnDictRevision != learnRev ||
            session.lastHasLearnRepo != hasLearn ||
            session.lastClassifiedGeneration != classifiedGen ||
            session.lastClassifiedCategories != enabledDictionaryCategories ||
            session.lastEnglishReadingGeneration != engGen ||
            session.lastSystemUserDictGeneration != sysUserGen
        ) {
            session.reset()
            session.lastUserDictRevision = userRev
            session.lastLearnDictRevision = learnRev
            session.lastHasLearnRepo = hasLearn
            session.lastClassifiedGeneration = classifiedGen
            session.lastClassifiedCategories = if (enabledDictionaryCategories.isEmpty()) emptySet() else enabledDictionaryCategories.toSet()
            session.lastEnglishReadingGeneration = engGen
            session.lastSystemUserDictGeneration = sysUserGen
        }

        val typoPacked = if (enableTypoCorrectionJapaneseFlick && input.length >= 2) {
            systemYomiTrie.packEffectiveTypoCandidatesForNative(
                str = input,
                allowOmissionCombo = isOmissionSearchEnable,
                spatialPriors = spatialPriors,
            )
        } else {
            null
        }

        val hasTimeHint = com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseTimeNodeInjector.mayHaveTimeHint(input)
        val hasAnyAuxDict = !userEmpty || hasLearn || classifiedIndex != null || engReading != null || sysUser != null
        if (!hasAnyAuxDict && !hasTimeHint) {
            return if (!enableTypoCorrectionJapaneseFlick && !session.lastTypoEnabled) {
                session.syncInputOnly(input)
            } else {
                session.syncInputWithFlickTypo(
                    input = input,
                    enableTypo = enableTypoCorrectionJapaneseFlick,
                    typoOffsetScore = typoCorrectionOffsetScore,
                    typoOffsets = typoPacked?.first,
                    typoCh = typoPacked?.second,
                    typoPacked = typoPacked?.third,
                ) >= 0
            }
        }

        val prev = session.committedInput
        var common = 0
        val minLen = minOf(prev.length, input.length)
        while (common < minLen && prev[common] == input[common]) {
            common++
        }
        val omissionRunChanged = isOmissionSearchEnable && (
            hasOmissionSkipRun(prev) || hasOmissionSkipRun(input)
        )
        var expectedReused = if (omissionRunChanged) {
            0
        } else if (!enableTypoCorrectionJapaneseFlick && !session.lastTypoEnabled) {
            common
        } else if (
            enableTypoCorrectionJapaneseFlick &&
            session.lastTypoEnabled &&
            session.lastTypoOffsetScore == typoCorrectionOffsetScore
        ) {
            val exactHit = prev.length == input.length && common == input.length
            val sameGe5 = prev.length >= 5 && input.length >= 5
            val trunc23 = prev.length in 2..3 && input.length in 2..3 && common == input.length
            if (exactHit || sameGe5 || trunc23) common else 0
        } else {
            0
        }
        if (expectedReused > 0) {
            val appendSplitsAlpha = expectedReused < input.length &&
                isAsciiAlphaChar(input[expectedReused - 1]) && isAsciiAlphaChar(input[expectedReused])
            val truncSplitsAlpha = expectedReused < prev.length &&
                isAsciiAlphaChar(prev[expectedReused - 1]) && isAsciiAlphaChar(prev[expectedReused])
            if (appendSplitsAlpha || truncSplitsAlpha) {
                while (expectedReused > 0 && isAsciiAlphaChar(input[expectedReused - 1])) {
                    expectedReused--
                }
            }
        }

        if (!omissionRunChanged && !enableTypoCorrectionJapaneseFlick && !session.lastTypoEnabled &&
            expectedReused == input.length && prev.length == input.length
        ) {
            return true
        }

        val attrTable = mozcNodeAttributeTableForCurrentDictionary()
        fun mozcAttrs(lid: Short): Int =
            attrTable?.attributesFor(lid.toInt()) ?: com.kazumaproject.graph.MozcNodeAttributes.NONE

        suspend fun collectAuxNodesFrom(startEndPos: Int): List<Pair<Int, com.kazumaproject.graph.Node>>? {
            if (startEndPos > input.length) return null
            val learningNowMs = if (hasLearn) System.currentTimeMillis() else 0L
            val learningEventSeq = if (hasLearn) learnRepository?.currentEventSeq ?: 0L else 0L
            var collected: ArrayList<Pair<Int, com.kazumaproject.graph.Node>>? = null
            fun outList(initialCap: Int = 8): ArrayList<Pair<Int, com.kazumaproject.graph.Node>> =
                collected ?: ArrayList<Pair<Int, com.kazumaproject.graph.Node>>(initialCap).also { collected = it }

            // 1. User + Learned dictionary nodes (must precede Classified nodes so C++ attaches labels to matching personal nodes)
            if (!userEmpty || hasLearn) {
                for (endPos in startEndPos..input.length) {
                    val userMatches = if (!userEmpty) {
                        try {
                            userDictionaryRepository.exactSuffixMatchesForConversion(input, endPos)
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    } else {
                        emptyList()
                    }
                    val learnMatches = if (hasLearn) {
                        try {
                            learnRepository!!.findSuffixMatchesForConversion(input, endPos)
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    } else {
                        emptyList()
                    }
                    if (userMatches.isEmpty() && learnMatches.isEmpty()) continue
                    val list = outList(userMatches.size + learnMatches.size)
                    for ((sPos, userWord) in userMatches) {
                        val contextId = com.kazumaproject.markdownhelperkeyboard.user_dictionary.PosMapper.getContextIdForPos(userWord.posIndex)
                        list.add(
                            endPos to com.kazumaproject.graph.Node(
                                l = contextId,
                                r = contextId,
                                score = userWord.posScore,
                                f = userWord.posScore,
                                g = userWord.posScore,
                                tango = userWord.word,
                                yomiUsed = userWord.reading,
                                len = userWord.reading.length.toShort(),
                                sPos = sPos,
                                mozcAttributes = mozcAttrs(contextId),
                                candidateSource = com.kazumaproject.graph.CandidateSource.USER_DICTIONARY,
                            )
                        )
                    }
                    for ((sPos, learnedWord) in learnMatches) {
                        val dynamicScore = com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy.effectiveCost(learnedWord, learningNowMs, learningStrength, learningEventSeq)
                        val source = if (com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy.isStrongLearned(learnedWord, learningStrength)) {
                            com.kazumaproject.graph.CandidateSource.LEARNED_DICTIONARY
                        } else {
                            com.kazumaproject.graph.CandidateSource.WEAK_LEARNED_DICTIONARY
                        }
                        val lid = learnedWord.leftId ?: 1851.toShort()
                        val rid = learnedWord.rightId ?: 1851.toShort()
                        list.add(
                            endPos to com.kazumaproject.graph.Node(
                                l = lid,
                                r = rid,
                                score = dynamicScore,
                                f = dynamicScore,
                                g = dynamicScore,
                                tango = learnedWord.out,
                                yomiUsed = learnedWord.input,
                                len = learnedWord.input.length.toShort(),
                                sPos = sPos,
                                mozcAttributes = mozcAttrs(lid),
                                candidateSource = source,
                            )
                        )
                    }
                }
            }

            // 2. English Reading Dictionary (exact prefix search, matches GraphBuilder.kt:1285-1356)
            if (engReading != null) {
                for (i in 0 until input.length) {
                    val prefixes = engReading.yomiTrie.commonPrefixSearchWithNodeIndex(
                        str = input,
                        start = i,
                        succinctBitVector = engReading.succinctBitVectorLBSYomi,
                    )
                    for (pr in prefixes) {
                        val endPos = i + pr.yomi.length
                        if (endPos < startEndPos || pr.nodeIndex <= 0) continue
                        val termId = engReading.yomiTrie.getTermId(pr.nodeIndex, engReading.succinctBitVectorIsLeafYomi)
                        engReading.tokenArray.forEachDictionaryByYomiTermId(termId, engReading.succinctBitVectorTokenArray) { posIdx, wordCost, tokenNodeId ->
                            val lid = engReading.tokenArray.leftIds[posIdx.toInt()]
                            val cost = wordCost.toInt()
                            outList().add(
                                endPos to com.kazumaproject.graph.Node(
                                    l = lid,
                                    r = engReading.tokenArray.rightIds[posIdx.toInt()],
                                    score = cost,
                                    f = cost,
                                    g = cost,
                                    tango = engReading.surfaceFor(tokenNodeId, pr.yomi),
                                    yomiUsed = pr.yomi,
                                    len = pr.yomi.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttrs(lid),
                                )
                            )
                        }
                    }
                }
            }

            // 3. System User Prediction Dictionary (exact + flick typo + omission, matches GraphBuilder.kt:1014-1228)
            if (sysUser != null) {
                val typoTopScratch = IntArray(8)
                val allowTailSingleGrammar = input.length >= 4
                for (i in 0 until input.length) {
                    val exactPrefixes = sysUser.yomiTrie.commonPrefixSearchWithNodeIndex(
                        str = input,
                        start = i,
                        succinctBitVector = sysUser.succinctBitVectorLBSYomi,
                    )
                    for (pr in exactPrefixes) {
                        val endPos = i + pr.yomi.length
                        if (endPos < startEndPos || pr.nodeIndex <= 0) continue
                        val termId = sysUser.yomiTrie.getTermId(pr.nodeIndex, sysUser.succinctBitVectorIsLeafYomi)
                        sysUser.tokenArray.forEachDictionaryByYomiTermId(termId, sysUser.succinctBitVectorTokenArray) { posIdx, wordCost, tokenNodeId ->
                            val lid = sysUser.tokenArray.leftIds[posIdx.toInt()]
                            val cost = wordCost.toInt()
                            outList().add(
                                endPos to com.kazumaproject.graph.Node(
                                    l = lid,
                                    r = sysUser.tokenArray.rightIds[posIdx.toInt()],
                                    score = cost,
                                    f = cost,
                                    g = cost,
                                    tango = sysUser.surfaceFor(tokenNodeId, pr.yomi),
                                    yomiUsed = pr.yomi,
                                    len = pr.yomi.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttrs(lid),
                                )
                            )
                        }
                    }
                    val remLen = input.length - i
                    if (enableTypoCorrectionJapaneseFlick && (remLen >= 2 || (input.length >= 5 && remLen == 1))) {
                        val typoProgress = sysUser.yomiTrie.commonPrefixSearchWithTypoCorrectionProgress(
                            str = input,
                            startIndex = i,
                            succinctBitVector = sysUser.succinctBitVectorLBSYomi,
                            maxResults = LOUDSWithTermId.DEFAULT_MAX_TYPO_RESULTS_PER_DEPTH,
                            maxLen = 12,
                            allowOmissionCombo = isOmissionSearchEnable,
                            spatialPriors = spatialPriors,
                            allowSingleCharGrammar = allowTailSingleGrammar,
                        )
                        for (typo in typoProgress.results) {
                            if (typo.penaltyUsed == 0) continue
                            if (typo.slipPenalty == 0 && isOmissionSearchEnable) continue
                            if (typo.nodeIndex <= 0) continue
                            val endPos = i + typo.yomi.length
                            if (endPos < startEndPos) continue
                            val termId = sysUser.yomiTrie.getTermId(typo.nodeIndex, sysUser.succinctBitVectorIsLeafYomi)
                            val penalty = graphBuilder.computeScaledTypoPenalty(
                                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                                omissionSearchOffsetScore = omissionSearchOffsetScore,
                                omissionCount = typo.omissionCount,
                                slipPenalty = typo.slipPenalty,
                                yomiLength = typo.yomi.length,
                            )
                            sysUser.tokenArray.forEachLowestCostDictionaryByYomiTermId(
                                nodeId = termId,
                                succinctBitVector = sysUser.succinctBitVectorTokenArray,
                                scratchIndices = typoTopScratch,
                            ) { posIdx, wordCost, tokenNodeId ->
                                val lid = sysUser.tokenArray.leftIds[posIdx.toInt()]
                                val cost = wordCost.toInt() + penalty
                                outList().add(
                                    endPos to com.kazumaproject.graph.Node(
                                        correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.JAPANESE_FLICK,
                                        l = lid,
                                        r = sysUser.tokenArray.rightIds[posIdx.toInt()],
                                        score = cost,
                                        f = cost,
                                        g = cost,
                                        tango = sysUser.surfaceFor(tokenNodeId, typo.yomi),
                                        yomiUsed = typo.yomi,
                                        len = typo.yomi.length.toShort(),
                                        sPos = i,
                                        mozcAttributes = mozcAttrs(lid),
                                    )
                                )
                            }
                        }
                    }
                    if (isOmissionSearchEnable && !hasOmissionSkipRun(input.substring(i))) {
                        val omProgress = sysUser.yomiTrie.commonPrefixSearchWithOmissionProgress(
                            str = input,
                            startIndex = i,
                            succinctBitVector = sysUser.succinctBitVectorLBSYomi,
                        )
                        for (om in omProgress.results) {
                            if (!om.omissionOccurred) continue
                            val endPos = i + om.yomi.length
                            if (endPos < startEndPos) continue
                            val nodeIndex = sysUser.yomiTrie.getNodeIndex(om.yomi, sysUser.succinctBitVectorLBSYomi)
                            if (nodeIndex <= 0) continue
                            val termId = sysUser.yomiTrie.getTermId(nodeIndex, sysUser.succinctBitVectorIsLeafYomi)
                            val listToken = sysUser.tokenArray.getListDictionaryByYomiTermId(
                                termId,
                                sysUser.succinctBitVectorTokenArray,
                            )
                            listToken.sortedBy { it.wordCost }.take(12).forEach { token ->
                                val lid = sysUser.tokenArray.leftIds[token.posTableIndex.toInt()]
                                val cost = token.wordCost.toInt() + omissionSearchOffsetScore
                                outList().add(
                                    endPos to com.kazumaproject.graph.Node(
                                        correctionMask = com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection.OMISSION,
                                        l = lid,
                                        r = sysUser.tokenArray.rightIds[token.posTableIndex.toInt()],
                                        score = cost,
                                        f = cost,
                                        g = cost,
                                        tango = sysUser.surfaceFor(token.nodeId, om.yomi),
                                        yomiUsed = om.yomi,
                                        len = om.yomi.length.toShort(),
                                        sPos = i,
                                        mozcAttributes = mozcAttrs(lid),
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // 4. Classified Dictionaries (Bloom filter + depth-1 buckets, matches GraphBuilder.kt:1510-1576)
            if (classifiedIndex != null) {
                val entries = classifiedIndex.entries
                for (i in 0 until input.length) {
                    val bucket = classifiedIndex.bucketFor(input[i]) ?: continue
                    val hasNext = i + 1 < input.length
                    val w1: Int
                    val m1: Long
                    val w2: Int
                    val m2: Long
                    if (hasNext) {
                        val h1 = ClassifiedDictionarySearchIndex.bloomHash1(input[i], input[i + 1])
                        val h2 = ClassifiedDictionarySearchIndex.bloomHash2(input[i], input[i + 1])
                        w1 = h1 ushr 6
                        m1 = 1L shl (h1 and 63)
                        w2 = h2 ushr 6
                        m2 = 1L shl (h2 and 63)
                    } else {
                        w1 = 0; m1 = 0L; w2 = 0; m2 = 0L
                    }
                    fun emitClassified(
                        entry: ClassifiedDictionarySearchIndex.Entry,
                        endPos: Int,
                        nodeIndex: Int,
                    ) {
                        if (nodeIndex <= 0 || endPos < startEndPos) return
                        val data = entry.data
                        val yomiStr = input.substring(i, endPos)
                        val termId = data.yomiTrie.getTermId(nodeIndex, data.succinctBitVectorIsLeafYomi)
                        data.tokenArray.forEachDictionaryByYomiTermId(termId, data.succinctBitVectorTokenArray) { posIdx, cost, tokenNodeId ->
                            val lid = data.tokenArray.leftIds[posIdx.toInt()]
                            val c = cost.toInt()
                            outList().add(
                                endPos to com.kazumaproject.graph.Node(
                                    l = lid,
                                    r = data.tokenArray.rightIds[posIdx.toInt()],
                                    score = c,
                                    f = c,
                                    g = c,
                                    tango = data.surfaceFor(tokenNodeId, yomiStr),
                                    yomiUsed = yomiStr,
                                    len = yomiStr.length.toShort(),
                                    sPos = i,
                                    mozcAttributes = mozcAttrs(lid),
                                    dictionaryCategories = entry.categoryLabels,
                                )
                            )
                        }
                    }
                    var k = 0
                    while (k < bucket.size) {
                        val entry = entries[bucket[k]]
                        val d1Node = bucket[k + 1]
                        val d1Leaf = bucket[k + 2] != 0
                        k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
                        if (d1Leaf) {
                            emitClassified(entry, i + 1, d1Node)
                        }
                        if (hasNext && entry.mayHavePrefix2(w1, m1, w2, m2)) {
                            entry.data.yomiTrie.commonPrefixSearchFromDepth1(
                                depth1NodePos = d1Node,
                                input = input,
                                start = i,
                                succinctBitVector = entry.data.succinctBitVectorLBSYomi,
                            ) { endPos, nodeIndex ->
                                emitClassified(entry, endPos, nodeIndex)
                            }
                        }
                    }
                }
            }

            return collected
        }

        fun collectTimeNodes(reusablePrefix: Int): List<Pair<Int, com.kazumaproject.graph.Node>>? {
            if (!hasTimeHint) return null
            return com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseTimeNodeInjector.collectNodesForResident(
                str = input,
                reusablePrefixLength = reusablePrefix,
                mozcAttributesFor = ::mozcAttrs,
            )
        }

        val auxNodes = if (hasAnyAuxDict) collectAuxNodesFrom(expectedReused + 1) else null
        val timeNodes = collectTimeNodes(expectedReused)
        val actualReused = session.syncInputWithFlickTypo(
            input = input,
            enableTypo = enableTypoCorrectionJapaneseFlick,
            typoOffsetScore = typoCorrectionOffsetScore,
            typoOffsets = typoPacked?.first,
            typoCh = typoPacked?.second,
            typoPacked = typoPacked?.third,
            externalNodesWithEndPos = auxNodes,
            timeNodesWithEndPos = timeNodes,
        )
        if (actualReused < 0) return false
        if (actualReused < expectedReused) {
            // Spatial priors or prefix mismatch invalidated 0 until expectedReused: re-sync cleanly
            // covering 1..input.length so no user/learned/classified/system-user/time node is dropped.
            session.reset()
            val fullAuxNodes = if (hasAnyAuxDict) collectAuxNodesFrom(1) else null
            val fullTimeNodes = collectTimeNodes(0)
            return session.syncInputWithFlickTypo(
                input = input,
                enableTypo = enableTypoCorrectionJapaneseFlick,
                typoOffsetScore = typoCorrectionOffsetScore,
                typoOffsets = typoPacked?.first,
                typoCh = typoPacked?.second,
                typoPacked = typoPacked?.third,
                externalNodesWithEndPos = fullAuxNodes,
                timeNodesWithEndPos = fullTimeNodes,
            ) >= 0
        }
        return true
    }

    private fun matchResidentSystemNgram(
        realNodes: List<com.kazumaproject.graph.Node>,
        nodeIds: IntArray,
        originalInput: String,
        dictionary: com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary,
        singleState: ByteArray,
        pairMayMatchCache: HashMap<Long, Boolean>,
    ): Boolean {
        if (dictionary.ruleCount == 0 || realNodes.isEmpty()) return false
        if (realNodes.size == 1 && dictionary.matchesStandaloneNode(realNodes[0], originalInput)) {
            return true
        }
        val size = realNodes.size
        for (i in 0 until size) {
            val n0 = realNodes[i]
            val id0 = nodeIds[i]
            val st = if (id0 in singleState.indices) singleState[id0].toInt() else 0
            val singleHit = when (st) {
                2 -> true
                1 -> false
                else -> {
                    val hit = dictionary.mayMatchFirstNode(n0) && dictionary.matchesSingleNode(n0)
                    if (id0 in singleState.indices) {
                        singleState[id0] = if (hit) 2.toByte() else 1.toByte()
                    }
                    hit
                }
            }
            if (singleHit) return true
            if (i + 1 >= size) return false
            val n1 = realNodes[i + 1]
            val id1 = nodeIds[i + 1]
            val pairKey = (id0.toLong() shl 32) or (id1.toLong() and 0xFFFFFFFFL)
            val pairMayMatch = pairMayMatchCache[pairKey] ?: run {
                val may = dictionary.mayMatchFirstPair(n0, n1)
                pairMayMatchCache[pairKey] = may
                may
            }
            if (pairMayMatch && dictionary.matches(
                    node0 = n0,
                    node1 = n1,
                    node2 = if (i + 2 < size) realNodes[i + 2] else null,
                    node3 = if (i + 3 < size) realNodes[i + 3] else null,
                    node4 = if (i + 4 < size) realNodes[i + 4] else null,
                )
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Phase 2 + Default-Settings-Full C++ Resident Session Exact K-Best fast path.
     * Supports SystemDict, UserDict, LearnDict, TailLatticePredictor (Japanese prediction),
     * and SystemNgramRuntime with zero Java lattice construction and 100% ordering parity.
     */
    private suspend fun trySolveResidentExactBunsetsu(
        input: String,
        n: Int,
        beamWidth: Int,
        bunsetsuSeparation: Boolean,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        isOmissionSearchEnable: Boolean,
        enableTypoCorrectionJapaneseFlick: Boolean,
        typoCorrectionOffsetScore: Int = 3000,
        omissionSearchOffsetScore: Int,
        predictionConfig: PredictionConfig,
        incrementalSessionState: IncrementalSessionState?,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        spatialPriors: List<SpatialCharPrior?>?,
        chunkLatticeCollector: ((ChunkLattice) -> Unit)?,
        expectedRevision: Long = 0L,
        normalizeNumeralCounter: Boolean = true,
        allowTailPrediction: Boolean = true,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): BunsetsuCandidateResult? {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (bridge.disableResidentSessionForTest || !bridge.isAvailable) return null
        if (incrementalSessionState == null || incrementalSessionState.pathState.afterForwardDpForTest != null) return null
        if (!isResidentSessionInputLengthValid(input)) return null
        if (input.isAllHalfWidthAscii()) {
            lastResidentExactHit = true
            return BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = 1.toByte(),
                        length = input.length.toUByte(),
                        score = 4000,
                        fullLength = input.length,
                    )
                ),
                splitPatterns = emptyList(),
                splitPatternByCandidateString = emptyMap(),
                systemNgramMatchedCandidates = emptySet(),
            )
        }
        val userEmpty = try {
            userDictionaryRepository.isEmptyForConversionOrNull()
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        } ?: return null
        if (learnRepository != null) {
            val supported = try {
                learnRepository.isSupportedForResidentSuffix()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
            if (!supported) return null
        }

        // Resolve SystemNgram handle BEFORE getOrCreateResidentSession: swapping a SystemNgram
        // dictionary increments systemDictGeneration, which would otherwise invalidate a session
        // created earlier in this call.
        val sysNgram = if (::findPath.isInitialized) {
            findPath.currentSystemNgramDictionary()
        } else {
            com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.current()
        }
        val hasSysNgram = sysNgram.ruleCount != 0
        val nativeSysNgramReady = hasSysNgram && bridge.getOrCreateSystemNgramHandle(sysNgram) != 0L
        if (hasSysNgram && !nativeSysNgramReady && n >= 8 && input.length >= 4) return null

        val session = getOrCreateResidentSession(
            state = incrementalSessionState,
            beamWidth = beamWidth,
            enableOmission = isOmissionSearchEnable,
            omissionOffsetScore = omissionSearchOffsetScore,
            useMozcSegmenter = bunsetsuSeparation,
        ) ?: return null

        if (!syncResidentSessionWithPersonalDictionaries(
                session = session,
                input = input,
                userDictionaryRepository = userDictionaryRepository,
                userEmpty = userEmpty,
                learnRepository = learnRepository,
                learningStrength = learningStrength,
                enabledDictionaryCategories = enabledDictionaryCategories,
                isOmissionSearchEnable = isOmissionSearchEnable,
                omissionSearchOffsetScore = omissionSearchOffsetScore,
                enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                spatialPriors = spatialPriors,
            )
        ) return null

        // Ephemeral TailLatticePredictor injection (Japanese Prediction ON)
        var tailPredActive = false
        if (allowTailPrediction && predictionConfig.japanesePredictionEnabled && input.length >= 3 && ::connectionMatrix.isInitialized) {
            val nonUnknownMask = session.nonUnknownTailMask(16)
            val tailNodes = com.kazumaproject.markdownhelperkeyboard.converter.graph.TailLatticePredictor.collectTailPredictionNodes(
                str = input,
                yomiTrie = systemYomiTrie,
                tangoTrie = systemTangoTrie,
                tokenArray = systemTokenArray,
                succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
                connectionMatrix = connectionMatrixSnapshot().costTable,
                predictionConfig = predictionConfig,
                isOmissionSearchEnable = isOmissionSearchEnable,
                enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                omissionSearchOffsetScore = omissionSearchOffsetScore,
                mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
                spatialPriors = spatialPriors,
                hasValidPredecessor = { pos ->
                    val d = input.length - pos
                    pos == 0 || (d in 1..16 && ((nonUnknownMask ushr (d - 1)) and 1) != 0)
                },
            )
            if (tailNodes.isNotEmpty()) {
                val orderedTailNodes = if (tailNodes.size > 1) {
                    tailNodes.sortedWith(
                        compareBy<com.kazumaproject.graph.Node> { it.yomiUsed }
                            .thenBy { it.tango }
                            .thenBy { it.l }
                            .thenBy { it.r }
                            .thenBy { it.score }
                    )
                } else {
                    tailNodes
                }
                session.injectExternalNodes(endPos = input.length, nodes = orderedTailNodes, ephemeral = true)
                tailPredActive = true
            } else {
                session.clearEphemeralTail()
            }
        } else {
            session.clearEphemeralTail()
        }

        val effectiveReturnLimit = if (tailPredActive) maxOf(n + 8, 16) else n
        val baseSearchK = if (!hasSysNgram) n else maxOf(n * 4, 32).coerceAtMost(64)
        val searchK = if (tailPredActive) maxOf(baseSearchK, n + 8, 16) else baseSearchK

        val wantSegments = candidateSegmentCollector != null
        val wantChunkLattice = chunkLatticeCollector != null &&
            n >= 8 &&
            input.length >= com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLatticeExtractor.MIN_INPUT_LENGTH
        val nativeHomophoneN = if (n >= 8 && input.length >= 4) n else 0
        val rich = session.solveRichAlreadySynced(
            expectedRevision = expectedRevision,
            mode = 1, // EXACT_KBEST
            nBest = searchK,
            confluenceWindow = 0,
            collectSplits = bunsetsuSeparation,
            collectSegments = wantSegments || (hasSysNgram && !nativeSysNgramReady),
            tailPredRequestedN = if (tailPredActive) n else 0,
            systemNgramDict = if (nativeSysNgramReady) sysNgram else null,
            sysNgramReturnLimit = if (nativeSysNgramReady) effectiveReturnLimit else 0,
            homophoneRequestedN = nativeHomophoneN,
            collectChunkLattice = wantChunkLattice,
        ) ?: run {
            currentCoroutineContext().ensureActive()
            if (expectedRevision != 0L && session.lastSolveWasCancelled) {
                throw kotlinx.coroutines.CancellationException("Resident conversion cancelled by newer revision")
            }
            return null
        }

        val count = rich.surfaces.size
        if (count == 0) return null
        val usedNativeSysNgram = rich.usedNativeSystemNgram
        val runKotlinSysNgram = hasSysNgram && !usedNativeSysNgram
        if (runKotlinSysNgram && (rich.segBounds == null || rich.segTangos == null)) {
            return null
        }
        val candidates = ArrayList<Candidate>(count)
        val splitPatterns = ArrayList<List<Int>>(4)
        val splitPatternByCandidate = LinkedHashMap<String, List<Int>>(count * 2)
        val rawSplitsPerCandidate = if (bunsetsuSeparation) ArrayList<List<Int>>(count) else null
        val systemNgramMatched = if (hasSysNgram) LinkedHashSet<String>(4) else emptySet<String>()

        val splitsFlat = rich.splitsFlat
        val segBounds = rich.segBounds
        val segTangos = rich.segTangos
        val totalSegs = segTangos?.size ?: 0
        val segOffSpos = count + 1
        val segOffEpos = count + 1 + totalSegs
        val segOffLr = count + 1 + totalSegs * 2
        val hasSegLr = segBounds != null && segBounds.size >= count + 1 + totalSegs * 3
        val uniqueNodeMap = if (runKotlinSysNgram && hasSegLr) HashMap<Long, Pair<Int, com.kazumaproject.graph.Node>>(64) else null
        var nextUniqueNodeId = 0
        val singleCheckState = if (runKotlinSysNgram && hasSegLr) ByteArray(256) else null
        val pairMayMatchCache = if (runKotlinSysNgram && hasSegLr) HashMap<Long, Boolean>(64) else null
        val scratchRealNodes = if (runKotlinSysNgram && hasSegLr) ArrayList<com.kazumaproject.graph.Node>(48) else null
        var scratchNodeIds = if (runKotlinSysNgram && hasSegLr) IntArray(48) else null

        for (i in 0 until count) {
            val surface = rich.surfaces[i]
            val yomi = rich.yomis[i]
            val cost = rich.meta[i * 5 + 0]
            val lr = rich.meta[i * 5 + 1]
            val leftId = (lr shr 16).toShort()
            val rightId = (lr and 0xFFFF).toShort()
            val srcMask = rich.meta[i * 5 + 2]
            val corrMask = rich.meta[i * 5 + 3]
            val metaFlags = rich.meta[i * 5 + 4]
            val tailInc = (metaFlags and 1) != 0

            var sysHit = usedNativeSysNgram && (metaFlags and 2) != 0
            val nativeStandaloneHit = usedNativeSysNgram && (metaFlags and 4) != 0
            if (sysHit) {
                (systemNgramMatched as MutableSet<String>).add(surface)
            }
            if ((wantSegments || runKotlinSysNgram) && segBounds != null && segTangos != null) {
                val s0 = segBounds[i]
                val s1 = segBounds[i + 1]
                val segCount = s1 - s0
                val segs = if (wantSegments) ArrayList<CandidateConversionSegment>(segCount) else null
                val realNodes = scratchRealNodes
                realNodes?.clear()
                var nodeIds = scratchNodeIds
                if (nodeIds != null && nodeIds.size < segCount) {
                    nodeIds = IntArray(segCount)
                    scratchNodeIds = nodeIds
                }
                for (si in s0 until s1) {
                    val sp = segBounds[segOffSpos + si]
                    val ep = segBounds[segOffEpos + si]
                    val tango = segTangos[si]
                    segs?.add(CandidateConversionSegment(sp, ep, tango))
                    if (realNodes != null && uniqueNodeMap != null && nodeIds != null) {
                        val segLr = segBounds[segOffLr + si]
                        val sl = (segLr shr 16).toShort()
                        val sr = (segLr and 0xFFFF).toShort()
                        val localIdx = si - s0
                        val cacheKey = (sp.toLong() shl 48) xor
                            (ep.toLong() shl 32) xor
                            (segLr.toLong() and 0xFFFFFFFFL) xor
                            (tango.hashCode().toLong() shl 16)
                        val cached = if (segCount > 1) uniqueNodeMap[cacheKey] else null
                        if (cached != null &&
                            cached.second.sPos == sp &&
                            cached.second.len.toInt() == (ep - sp) &&
                            cached.second.l == sl &&
                            cached.second.r == sr &&
                            cached.second.tango == tango
                        ) {
                            realNodes.add(cached.second)
                            nodeIds[localIdx] = cached.first
                        } else {
                            val segYomi = if (segCount == 1 && sp >= 0 && ep <= input.length && sp <= ep) {
                                input.substring(sp, ep)
                            } else {
                                ""
                            }
                            val node = com.kazumaproject.graph.Node(
                                l = sl,
                                r = sr,
                                score = 0,
                                f = 0,
                                g = 0,
                                tango = tango,
                                len = (ep - sp).toShort(),
                                yomiUsed = segYomi,
                                sPos = sp,
                            )
                            val assignedId = nextUniqueNodeId++
                            if (segCount > 1) {
                                uniqueNodeMap[cacheKey] = assignedId to node
                            }
                            realNodes.add(node)
                            nodeIds[localIdx] = assignedId
                        }
                    }
                }
                if (segs != null) {
                    candidateSegmentCollector!![surface] = segs
                }
                if (realNodes != null && nodeIds != null && singleCheckState != null && pairMayMatchCache != null) {
                    val stateBuf = if (nextUniqueNodeId <= singleCheckState.size) {
                        singleCheckState
                    } else {
                        ByteArray(nextUniqueNodeId)
                    }
                    if (matchResidentSystemNgram(realNodes, nodeIds, input, sysNgram, stateBuf, pairMayMatchCache)) {
                        sysHit = true
                        (systemNgramMatched as MutableSet<String>).add(surface)
                    }
                }
            }

            if (bunsetsuSeparation && splitsFlat != null && splitsFlat.size >= count + 1) {
                val sp0 = splitsFlat[i]
                val sp1 = splitsFlat[i + 1]
                val posList = ArrayList<Int>(sp1 - sp0)
                val basePos = count + 1
                for (si in sp0 until sp1) posList.add(splitsFlat[basePos + si])
                rawSplitsPerCandidate?.add(posList)
                splitPatternByCandidate[surface] = posList
            }

            candidates.add(
                Candidate(
                    string = surface,
                    type = resolveResidentCandidateType(surface, srcMask),
                    length = input.length.toUByte(),
                    score = cost,
                    yomi = yomi,
                    correctionMask = corrMask,
                    tailIncompleteSignal = tailInc,
                    leftId = leftId,
                    rightId = rightId,
                    dictionaryOrigins = resolveResidentDictionaryOrigins(srcMask),
                    dictionaryCategories = decodeResidentCategories(rich.candCatsFlat, count, i),
                    standaloneUnigramMatched = if (usedNativeSysNgram) nativeStandaloneHit else (!bunsetsuSeparation && sysHit),
                    fullLength = input.length,
                )
            )
        }

        if (wantChunkLattice && rich.chunkLatticePack != null && ::connectionMatrix.isInitialized) {
            reconstructChunkLatticeFromNative(
                pack = rich.chunkLatticePack,
                length = input.length,
                tailPredActive = tailPredActive,
                connectionMatrix = connectionMatrixSnapshot().costTable,
            )?.let(chunkLatticeCollector!!)
        }

        val uniqueSplitsFlat = rich.uniqueSplitsFlat
        if (bunsetsuSeparation && uniqueSplitsFlat != null && uniqueSplitsFlat.isNotEmpty()) {
            val uCount = uniqueSplitsFlat[0]
            val offBase = 1
            val posBase = 1 + uCount + 1
            if (uCount > 0 && uniqueSplitsFlat.size >= posBase) {
                for (ui in 0 until uCount) {
                    val u0 = uniqueSplitsFlat[offBase + ui]
                    val u1 = uniqueSplitsFlat[offBase + ui + 1]
                    val posList = ArrayList<Int>(u1 - u0)
                    for (si in u0 until u1) posList.add(uniqueSplitsFlat[posBase + si])
                    splitPatterns.add(posList)
                }
            }
        } else if (rawSplitsPerCandidate != null) {
            for (i in 0 until rawSplitsPerCandidate.size) {
                val posList = rawSplitsPerCandidate[i]
                if (splitPatterns.none { it == posList } && splitPatterns.size < 4) {
                    splitPatterns.add(posList)
                }
            }
        }

        val returnLimit = effectiveReturnLimit
        val rankedBySystemNgram = if (runKotlinSysNgram && systemNgramMatched.isNotEmpty()) {
            candidates.sortedWith(
                compareByDescending<Candidate> { it.string in systemNgramMatched }.thenBy { it.score }
            ).take(returnLimit)
        } else if (usedNativeSysNgram || nativeHomophoneN > 0) {
            // C++ solveRich already enforced effectiveReturnLimit on base paths and appended
            // homophone alternatives (exact parity with FindPath.kt:2028-2048).
            candidates
        } else {
            candidates.take(returnLimit)
        }
        val promoted = if (allowTailPrediction && predictionConfig.japanesePredictionEnabled) {
            TailPredictionPromotionPolicy.apply(input, rankedBySystemNgram, predictionConfig.aggressiveness, n)
        } else {
            rankedBySystemNgram
        }

        if (incrementalSessionState.graphState.performanceProbeEnabled) {
            incrementalSessionState.graphState.lastConstructGraphNs = rich.searchNs
            incrementalSessionState.graphState.lastAppendReused = true
            incrementalSessionState.pathState.lastPenaltyNs = 0L
            incrementalSessionState.pathState.lastForwardDpNs = rich.fwdDpNs
            incrementalSessionState.pathState.lastBackwardSearchNs = rich.solveNs
            incrementalSessionState.pathState.lastForwardDpReused = true
        }
        lastResidentExactHit = true

        val normalizedResult = normalizeNumeralBunsetsuCandidates(
            input = input,
            candidates = promoted,
            splitPatternByCandidateString = splitPatternByCandidate,
            candidateSegmentCollector = candidateSegmentCollector,
            normalizeNumeralCounter = normalizeNumeralCounter,
        )
        return BunsetsuCandidateResult(
            candidates = normalizedResult.first,
            splitPatterns = splitPatterns,
            splitPatternByCandidateString = normalizedResult.second,
            systemNgramMatchedCandidates = systemNgramMatched,
        )
    }

    private fun normalizeNumeralBunsetsuCandidates(
        input: String,
        candidates: List<Candidate>,
        splitPatternByCandidateString: Map<String, List<Int>>,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        normalizeNumeralCounter: Boolean = true,
    ): Pair<List<Candidate>, Map<String, List<Int>>> {
        if (!normalizeNumeralCounter || candidates.isEmpty()) {
            return candidates to splitPatternByCandidateString
        }
        val normalized = NumeralCounterOrthography.normalize(input, candidates)
        if (normalized === candidates && splitPatternByCandidateString.isEmpty() && candidateSegmentCollector.isNullOrEmpty()) {
            return normalized to splitPatternByCandidateString
        }
        var updatedSplits: MutableMap<String, List<Int>>? = null
        for (cand in normalized) {
            val surface = cand.string
            val needsSplit = splitPatternByCandidateString.isNotEmpty() && surface !in splitPatternByCandidateString
            val needsSegs = candidateSegmentCollector != null && surface !in candidateSegmentCollector
            if (!needsSplit && !needsSegs) continue
            if (!NumeralCounterOrthography.mayContainNumeralChar(surface)) continue
            val forms = NumeralCounterOrthography.extractNumeralForms(
                text = surface,
                reading = cand.yomi?.takeIf { it.isNotEmpty() } ?: input,
            ) ?: continue
            val sibling = when (surface) {
                forms.arabic -> forms.kanji
                forms.kanji -> forms.arabic
                else -> continue
            }
            var projectedSegs: List<CandidateConversionSegment>? = null
            if (needsSegs && candidateSegmentCollector != null) {
                val siblingSegs = candidateSegmentCollector[sibling]
                if (siblingSegs != null) {
                    val projected = NumeralCounterOrthography.projectSegmentsToSurface(
                        siblingSurface = sibling,
                        siblingSegments = siblingSegs,
                        targetSurface = surface,
                        reading = cand.yomi?.takeIf { it.isNotEmpty() } ?: input,
                    )
                    if (projected != null) {
                        candidateSegmentCollector[surface] = projected
                        projectedSegs = projected
                    }
                }
            }
            if (needsSplit) {
                val siblingSplits = splitPatternByCandidateString[sibling]
                if (siblingSplits != null) {
                    val targetSegs = projectedSegs ?: candidateSegmentCollector?.get(surface)
                    val filteredSplits = if (targetSegs != null) {
                        val validEnds = targetSegs.mapTo(HashSet(targetSegs.size * 2)) { it.inputEnd }
                        siblingSplits.filter { it in validEnds }
                    } else {
                        siblingSplits
                    }
                    val map = updatedSplits ?: LinkedHashMap(splitPatternByCandidateString).also { updatedSplits = it }
                    map.putIfAbsent(surface, filteredSplits)
                }
            }
        }
        return normalized to (updatedSplits ?: splitPatternByCandidateString)
    }

    @Volatile
    internal var lastResidentExactHit: Boolean = false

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
    @Volatile private var classifiedStateGeneration: Long = 0L
    private val englishReadingGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val systemUserDictGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    fun ensureCurrentDictionaryState(context: Context) {
        if (appliedOverrideRevision != dictionaryReader(context).currentRevision) applyDictionaryOverrideState(context)
    }

    private data class LoadedClassifiedState(
        val dictionaries: Map<DictionaryCategory, TripleDictionaryData>,
        val fullIndex: ClassifiedDictionarySearchIndex?,
    )

    internal data class ActiveClassifiedSnapshot(
        val source: Map<DictionaryCategory, TripleDictionaryData>,
        val requested: Set<DictionaryCategory>,
        val active: Map<DictionaryCategory, TripleDictionaryData>,
        val index: ClassifiedDictionarySearchIndex?,
    )

    private val emptyActiveClassified =
        ActiveClassifiedSnapshot(emptyMap(), emptySet(), emptyMap(), null)

    @Volatile
    private var loadedClassifiedState: LoadedClassifiedState =
        LoadedClassifiedState(emptyMap(), null)

    fun releaseClassifiedDictionaries() {
        synchronized(this) {
            appliedOverrideRevision = null
            classifiedDictionaries = emptyMap()
            loadedClassifiedState = LoadedClassifiedState(emptyMap(), null)
            cachedActiveClassified = null
            classifiedStateGeneration += 1L
        }
    }

    private fun loadClassifiedDictionaries(reader: DictionaryBinaryReader): Map<DictionaryCategory, TripleDictionaryData> =
        ClassifiedDictionaries.all.mapNotNull { spec ->
            runCatching {
                loadOptionalTripleDictionary(reader, spec.category)
            }.onFailure { error ->
                Timber.w(error, "Skipping unreadable classified dictionary: %s", spec.id)
            }.getOrNull()?.let { spec.category to it }
        }.toMap()

    @Volatile
    private var cachedActiveClassified: ActiveClassifiedSnapshot? = null

    internal fun cachedActiveClassifiedForTesting(): ActiveClassifiedSnapshot? =
        cachedActiveClassified

    internal fun loadedClassifiedIndexForTesting(): ClassifiedDictionarySearchIndex? =
        loadedClassifiedState.fullIndex

    internal fun installClassifiedDictionariesForTesting(
        newClassified: Map<DictionaryCategory, TripleDictionaryData>,
    ) {
        val newIndex = if (newClassified.isEmpty()) {
            null
        } else {
            ClassifiedDictionarySearchIndex.build(newClassified)
        }
        synchronized(this) {
            classifiedDictionaries = newClassified
            loadedClassifiedState = LoadedClassifiedState(newClassified, newIndex)
            cachedActiveClassified = null
            classifiedStateGeneration += 1L
        }
    }

    internal fun activeClassifiedSnapshot(
        categories: Set<DictionaryCategory>,
        beforeCacheCommitForTesting: (() -> Unit)? = null,
    ): ActiveClassifiedSnapshot {
        val state = loadedClassifiedState
        val source = classifiedDictionaries
        if (source.isEmpty() || categories.isEmpty()) return emptyActiveClassified
        cachedActiveClassified?.let { cached ->
            if (cached.source === source && cached.requested == categories) return cached
        }
        val snapshot = categories.toSet()
        val isFullMatch = source.size == snapshot.size && source.keys.all { it in snapshot }
        val active = if (isFullMatch) {
            source
        } else {
            source.filterKeys { it in snapshot }
        }
        val index = when {
            active.isEmpty() -> null
            isFullMatch && state.dictionaries === source && state.fullIndex != null -> state.fullIndex
            else -> ClassifiedDictionarySearchIndex.build(active)
        }
        beforeCacheCommitForTesting?.invoke()
        val result = ActiveClassifiedSnapshot(source, snapshot, active, index)
        synchronized(this) {
            if (classifiedDictionaries === source) {
                cachedActiveClassified = result
            }
        }
        return result
    }

    private fun activeClassifiedDictionaries(
        categories: Set<DictionaryCategory>,
    ): Map<DictionaryCategory, TripleDictionaryData> =
        activeClassifiedSnapshot(categories).active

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
        cachedReadingEstimator = null
        cachedSingleKanjiReadingMap = null
    }

    @Volatile
    private var cachedReadingEstimator: JapaneseReadingEstimator? = null

    @Volatile
    private var cachedSingleKanjiReadingMap: Map<Char, String>? = null

    private fun resolveSingleKanjiFallbackReading(
        ch: Char,
        reader: DictionaryBinaryReader,
    ): String? {
        if (!JapaneseReadingEstimator.isKanji(ch)) return null
        val map = cachedSingleKanjiReadingMap ?: synchronized(this) {
            cachedSingleKanjiReadingMap ?: buildSingleKanjiReadingMap(
                reader.loadBundledSingleKanjiTripleForReadingEstimation(),
            ).also { cachedSingleKanjiReadingMap = it }
        }
        return map[ch]
    }

    private fun buildSingleKanjiReadingMap(
        singleKanjiTriple: com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactDictionaryTriple?,
    ): Map<Char, String> {
        if (singleKanjiTriple == null) return emptyMap()
        val tokenArray = singleKanjiTriple.tokenArray
        val tokenIndex = singleKanjiTriple.tokenIndex
        val yomiTrie = singleKanjiTriple.yomiTrie
        val yomiLbs = singleKanjiTriple.yomiLbsIndex
        val yomiLeaf = singleKanjiTriple.yomiLeafIndex
        val tangoTrie = singleKanjiTriple.tangoTrie
        val tangoLbs = singleKanjiTriple.tangoLbsIndex
        val tokenCount = tokenArray.tokenCountTotal()
        val bestReadings = HashMap<Char, String>(4096)
        val bestCosts = HashMap<Char, Int>(4096)
        for (tokenIdx in 0 until tokenCount) {
            val nodeId = tokenArray.tokenNodeIdAt(tokenIdx)
            if (nodeId < 0) continue
            val surface = runCatching { tangoTrie.getLetterShortArray(nodeId, tangoLbs) }.getOrNull()
                ?: continue
            if (surface.length != 1) continue
            val kanji = surface[0]
            if (!JapaneseReadingEstimator.isKanji(kanji)) continue
            val bitPos = tokenIndex.select1(tokenIdx + 1)
            if (bitPos < 0) continue
            val yomiTermId = bitPos - tokenIdx
            val reading = runCatching { yomiTrie.getLetterByTermId(yomiTermId, yomiLbs, yomiLeaf) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            val cost = tokenArray.tokenWordCostAt(tokenIdx).toInt()
            val prevCost = bestCosts[kanji]
            if (prevCost == null || cost < prevCost) {
                bestCosts[kanji] = cost
                bestReadings[kanji] = reading
            }
        }
        return bestReadings
    }

    suspend fun estimateReadingFromSurface(
        text: String,
        userDictionaryRepository: UserDictionaryRepository? = null,
    ): EstimatedReadingResult? {
        if (text.isEmpty()) return null
        val estimator = cachedReadingEstimator ?: synchronized(this) {
            cachedReadingEstimator ?: run {
                val reader = dictionaryBinaryReader ?: return null
                val sysTriple = reader.loadBundledSystemTripleForReadingEstimation() ?: return null
                val reverseIdx = reader.loadBundledReverseSystemIndexForReadingEstimation()
                val costTable = if (::connectionMatrix.isInitialized) {
                    connectionMatrixSnapshot().costTable
                } else {
                    null
                }
                JapaneseReadingEstimator(
                    systemDict = sysTriple,
                    reverseIndex = reverseIdx,
                    connectionCostTable = costTable,
                    singleKanjiFallback = { ch -> resolveSingleKanjiFallbackReading(ch, reader) },
                ).also { cachedReadingEstimator = it }
            }
        }
        val userMap = runCatching { userDictionaryRepository?.getSurfaceToReadingsMap() }
            .getOrNull()
            .orEmpty()
        return estimator.estimate(text, userSurfaceToReading = userMap)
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

        val traceClassified = activeClassifiedSnapshot(classifiedDictionaries.keys)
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
            classifiedDictionaries = traceClassified.active,
            classifiedIndex = traceClassified.index,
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
        val startGeneration = synchronized(this) { classifiedStateGeneration }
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
        val newClassifiedIndex = if (newClassified.isEmpty()) {
            null
        } else {
            ClassifiedDictionarySearchIndex.build(newClassified)
        }
        val newMozcDictionaryActive =
            reader.resolveCategoryLoadState(DictionaryCategory.SYSTEM) == DictionaryCategoryLoadState.Bundled

        var oldConnectionMatrix: ConnectionMatrix.CostTable? = null
        var oldSystemYomiTrie: LOUDSWithTermId? = null
        synchronized(this) {
            if (reader.currentRevision != revisionToApply || classifiedStateGeneration != startGeneration) {
                return
            }
            if (::connectionMatrix.isInitialized) {
                oldConnectionMatrix = connectionMatrix
            }
            if (::systemYomiTrie.isInitialized) {
                oldSystemYomiTrie = systemYomiTrie
            }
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
            loadedClassifiedState = LoadedClassifiedState(newClassified, newClassifiedIndex)
            cachedActiveClassified = null
            appliedOverrideRevision = revisionToApply
            mozcDictionaryActive = newMozcDictionaryActive
            initialOptionalDictionaryStateLoaded = true
            classifiedStateGeneration += 1L
        }
        com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            .releaseDictionaryResources(
                yomiTrie = oldSystemYomiTrie?.takeIf { it !== newSystem.yomiTrie },
                connectionMatrix = oldConnectionMatrix?.takeIf { it !== newConnectionMatrix },
            )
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
        val startGeneration = synchronized(this) { classifiedStateGeneration }
        val revisionToApply = reader.currentRevision
        val newClassified = loadClassifiedDictionaries(reader)
        val newClassifiedIndex = if (newClassified.isEmpty()) {
            null
        } else {
            ClassifiedDictionarySearchIndex.build(newClassified)
        }
        val newEnglishReading = loadEnglishReadingDictionary(reader)
        synchronized(this) {
            if (reader.currentRevision != revisionToApply || classifiedStateGeneration != startGeneration) {
                return
            }
            assignEnglishReadingDictionary(newEnglishReading)
            classifiedDictionaries = newClassified
            loadedClassifiedState = LoadedClassifiedState(newClassified, newClassifiedIndex)
            cachedActiveClassified = null
            appliedOverrideRevision = revisionToApply
            initialOptionalDictionaryStateLoaded = true
            classifiedStateGeneration += 1L
        }
    }

    /**
     * Loads only `english_reading` (which lives inside the already-mapped `system.compact.kdict`)
     * without touching `classified.compact.kdict`. Used on cold start when the compressed
     * classified pack is not yet extracted on disk so first Japanese candidates are never blocked
     * on 16 MiB archive decompression.
     */
    fun initializeEnglishReadingStateFromCurrentSources() {
        val reader = checkNotNull(dictionaryBinaryReader) {
            "DictionaryBinaryReader must be configured before optional dictionaries"
        }
        val newEnglishReading = loadEnglishReadingDictionary(reader)
        synchronized(this) {
            assignEnglishReadingDictionary(newEnglishReading)
        }
    }

    fun isInitialOptionalDictionaryStateLoaded(): Boolean =
        initialOptionalDictionaryStateLoaded

    fun currentAppliedOverrideRevision(): Long? =
        appliedOverrideRevision

    fun isEnglishReadingDictionaryLoaded(): Boolean =
        englishReadingDictionary != null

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
            runCatching {
                loadTripleDictionary(reader, DictionaryCategory.ENGLISH_READING)
            }.onFailure { error ->
                Timber.w(error, "Skipping unreadable english_reading dictionary")
            }.getOrNull()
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
        emoticonSurfaces = readEmoticonSurfaces()

        /** Symbol **/
        this@KanaKanjiEngine.symbolTangoTrie = symbolTangoTrie
        this@KanaKanjiEngine.symbolTokenArray = symbolTokenArray
        this@KanaKanjiEngine.symbolYomiTrie = symbolYomiTrie
        this@KanaKanjiEngine.symbolSuccinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.symbolSuccinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS
        symbolReadings = readSymbolReadings()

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
        emoticonSurfaces = readEmoticonSurfaces()
    }

    private fun assignSymbolDictionary(data: TripleDictionaryData) {
        symbolTangoTrie = data.tangoTrie
        symbolYomiTrie = data.yomiTrie
        symbolTokenArray = data.tokenArray
        symbolSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        symbolSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        symbolSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        symbolSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
        symbolReadings = readSymbolReadings()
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
        englishReadingGeneration.incrementAndGet()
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
        systemUserDictGeneration.incrementAndGet()
    }

    fun isSystemUserDictionaryInitialized(): Boolean = systemUserPredictionDictionary != null

    fun configureLexicalEdgeScorer(scorer: LexicalEdgeScorer) {
        activeLexicalScorer = scorer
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
        val snapshot = captureNativeDictionarySnapshotOrNull() ?: return
        com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            .withNativeReadLock {
                if (!snapshot.connectionMatrix.isNativeHandleReleased) {
                    snapshot.connectionMatrix.nativeHandle
                }
            }
        com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            .getOrCreateSystemDictionaryHandle(
                yomiTrie = snapshot.yomiTrie,
                tangoTrie = snapshot.tangoTrie,
                tokenArray = snapshot.tokenArray,
                yomiLbs = snapshot.yomiLbs,
                yomiLeaf = snapshot.yomiLeaf,
                tokenBv = snapshot.tokenBv,
                tangoLbs = snapshot.tangoLbs,
            )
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastCandidates = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = false,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
            normalizeNumeralCounter = true,
        )?.candidates
        val resultNBestFinalDeferred: List<Candidate> = residentFastCandidates ?: run {
        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val classified = activeClassifiedSnapshot(enabledDictionaryCategories)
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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

        if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                    fullLength = input.length,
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
            val promotedNBest = if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(input, rawNBest, predictionConfig.aggressiveness, n)
            } else {
                rawNBest
            }
            normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = promotedNBest,
                splitPatternByCandidateString = emptyMap(),
                candidateSegmentCollector = candidateSegmentCollector,
            ).first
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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

        if (Timber.treeCount > 0) {
            Timber.d("Candidate Symbols: ${symbolListDeferred.map { it.string }}")
        }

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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        conversionContext.ensureActive()
        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastResult = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = true,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
        )
        val resultNBestFinalDeferred: BunsetsuCandidateResult = residentFastResult ?: run {
        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val classified = activeClassifiedSnapshot(enabledDictionaryCategories)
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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

        if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000,
                        fullLength = input.length,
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
            val promotedCandidates = if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(
                    input,
                    rawResult.candidates,
                    predictionConfig.aggressiveness,
                    n,
                )
            } else {
                rawResult.candidates
            }
            val (normalizedCandidates, normalizedSplits) = normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = promotedCandidates,
                splitPatternByCandidateString = rawResult.splitPatternByCandidateString,
                candidateSegmentCollector = candidateSegmentCollector,
            )
            rawResult.copy(
                candidates = normalizedCandidates,
                splitPatternByCandidateString = normalizedSplits,
            )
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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

        if (Timber.treeCount > 0) {
            Timber.d("Candidate Symbols: ${symbolListDeferred.map { it.string }}")
        }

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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        conversionContext.ensureActive()
        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastResult = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = true,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
        )
        val resultNBestFinalDeferred: BunsetsuCandidateResult = residentFastResult ?: run {
        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val classified = activeClassifiedSnapshot(enabledDictionaryCategories)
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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

        if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000,
                        fullLength = input.length,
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
            val promotedCandidates = if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(
                    input,
                    rawResult.candidates,
                    predictionConfig.aggressiveness,
                    n,
                )
            } else {
                rawResult.candidates
            }
            val (normalizedCandidates, normalizedSplits) = normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = promotedCandidates,
                splitPatternByCandidateString = rawResult.splitPatternByCandidateString,
                candidateSegmentCollector = candidateSegmentCollector,
            )
            rawResult.copy(
                candidates = normalizedCandidates,
                splitPatternByCandidateString = normalizedSplits,
            )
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        conversionContext.ensureActive()
        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastCandidates = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = false,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
            normalizeNumeralCounter = true,
        )?.candidates
        val resultNBestFinalDeferred: List<Candidate> = residentFastCandidates ?: run {
        val tailConnMatrix = if (predictionConfig.japanesePredictionEnabled && ::connectionMatrix.isInitialized) {
            connectionMatrixSnapshot().costTable
        } else {
            null
        }
        val classified = activeClassifiedSnapshot(enabledDictionaryCategories)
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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

        if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                    fullLength = input.length,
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
            val promotedNBest = if (predictionConfig.japanesePredictionEnabled) {
                TailPredictionPromotionPolicy.apply(input, rawNBest, predictionConfig.aggressiveness, n)
            } else {
                rawNBest
            }
            normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = promotedNBest,
                splitPatternByCandidateString = emptyMap(),
                candidateSegmentCollector = candidateSegmentCollector,
            ).first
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                    fullLength = input.length,
                ), Candidate(
                    string = input.replaceFirstChar { it.uppercaseChar() },
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4001,
                    fullLength = input.length,
                ), Candidate(
                    string = input.uppercase(),
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4002,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        conversionContext.ensureActive()
        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): ZenzaiDrafts {
        val context = currentCoroutineContext()
        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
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
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ) = activeClassifiedSnapshot(enabledDictionaryCategories).let { classified ->
        graphBuilder.constructGraph(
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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
    }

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
        learningStrength: LearningStrength = LearningStrength.HIGH,
        incrementalSessionState: IncrementalSessionState? = null,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false
        val residentResult = if (incrementalSessionState != null) {
            trySolveResidentExactBunsetsu(
                input = input,
                n = n,
                beamWidth = beamWidth,
                bunsetsuSeparation = false,
                enabledDictionaryCategories = enabledDictionaryCategories,
                userDictionaryRepository = userDictionaryRepository,
                learnRepository = learnRepository,
                learningStrength = learningStrength,
                isOmissionSearchEnable = isOmissionSearchEnable,
                enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                omissionSearchOffsetScore = omissionSearchOffsetScore,
                predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                incrementalSessionState = incrementalSessionState,
                candidateSegmentCollector = null,
                spatialPriors = spatialPriors,
                chunkLatticeCollector = null,
                normalizeNumeralCounter = false,
                allowTailPrediction = false,
            )?.candidates
        } else {
            createIncrementalSessionState().use { tempState ->
                trySolveResidentExactBunsetsu(
                    input = input,
                    n = n,
                    beamWidth = beamWidth,
                    bunsetsuSeparation = false,
                    enabledDictionaryCategories = enabledDictionaryCategories,
                    userDictionaryRepository = userDictionaryRepository,
                    learnRepository = learnRepository,
                    learningStrength = learningStrength,
                    isOmissionSearchEnable = isOmissionSearchEnable,
                    enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                    typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                    omissionSearchOffsetScore = omissionSearchOffsetScore,
                    predictionConfig = PredictionConfig(japanesePredictionEnabled = false),
                    incrementalSessionState = tempState,
                    candidateSegmentCollector = null,
                    spatialPriors = spatialPriors,
                    chunkLatticeCollector = null,
                    normalizeNumeralCounter = false,
                    allowTailPrediction = false,
                )?.candidates
            }
        }
        if (residentResult != null) return residentResult
        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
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
                    fullLength = input.length,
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): List<Candidate> {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastCandidates = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = false,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
            normalizeNumeralCounter = true,
            allowTailPrediction = false,
        )?.candidates
        val resultNBestFinalDeferred: List<Candidate> = residentFastCandidates ?: run {
        val graph = buildWholeInputGraph(
            input = input,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            beamWidth = beamWidth,
            graphState = incrementalSessionState?.graphState,
            spatialPriors = spatialPriors,
        )

        if (graph.isEmpty()) {
            listOf(
                Candidate(
                    string = input,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                    fullLength = input.length,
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
            normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = rawNBest,
                splitPatternByCandidateString = emptyMap(),
                candidateSegmentCollector = candidateSegmentCollector,
            ).first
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
        expectedRevision: Long = 0L,
        learningStrength: LearningStrength = LearningStrength.HIGH,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()
        lastResidentExactHit = false

        val residentFastResult = trySolveResidentExactBunsetsu(
            input = input,
            n = n,
            beamWidth = beamWidth,
            bunsetsuSeparation = true,
            enabledDictionaryCategories = enabledDictionaryCategories,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            learningStrength = learningStrength,
            isOmissionSearchEnable = isOmissionSearchEnable,
            enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
            typoCorrectionOffsetScore = typoCorrectionOffsetScore,
            omissionSearchOffsetScore = omissionSearchOffsetScore,
            predictionConfig = predictionConfig,
            incrementalSessionState = incrementalSessionState,
            candidateSegmentCollector = candidateSegmentCollector,
            spatialPriors = spatialPriors,
            chunkLatticeCollector = chunkLatticeCollector,
            expectedRevision = expectedRevision,
            allowTailPrediction = false,
        )
        val resultNBestFinalDeferred: BunsetsuCandidateResult = residentFastResult ?: run {
        val classified = activeClassifiedSnapshot(enabledDictionaryCategories)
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
            learningStrength = learningStrength,
            classifiedDictionaries = classified.active,
            classifiedIndex = classified.index,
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

        if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000,
                        fullLength = input.length,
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
            val (normalizedCandidates, normalizedSplits) = normalizeNumeralBunsetsuCandidates(
                input = input,
                candidates = rawResult.candidates,
                splitPatternByCandidateString = rawResult.splitPatternByCandidateString,
                candidateSegmentCollector = candidateSegmentCollector,
            )
            rawResult.copy(
                candidates = normalizedCandidates,
                splitPatternByCandidateString = normalizedSplits,
            )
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
                rightId = 2040,
                fullLength = input.length,
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                            rightId = 2040,
                            fullLength = input.length,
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
                rightId = 2040,
                fullLength = input.length,
            ).withSymbolWidthType()

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040,
                fullLength = input.length,
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte(), fullLength = input.length)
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
            Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length),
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
            blockForGrammar = predictionConfig.blockForEnglishGrammar,
        )

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

        val yomiPartListDeferred: List<Candidate> = buildSystemYomiPartCandidates(
            input = input,
            yomiPartOfDeferred = yomiPartOfDeferred,
        )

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
            input.isNotEmpty() && isYearNenInput(input) -> {
                val year = input.removeSuffix("ねん").toIntOrNull()
                if (year != null) createCandidatesForEra(year, input) else emptyList()
            }

            else -> emptyList()
        }

        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()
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
    ): List<Candidate> {
        val classified = activeClassifiedSnapshot(enabledCategories)
        return ClassifiedExactCandidates.merge(
            input, candidates, classified.active, enabledCategories,
            { findPath.scoreWholeInputCandidate(input, it, connectionMatrix, bunsetsu = false) },
            collector, primaryCandidateCount, classified.index,
        )
    }

    private fun mergeClassifiedExactCandidates(
        input: String,
        result: BunsetsuCandidateResult,
        enabledCategories: Set<DictionaryCategory>,
        collector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int = result.candidates.size,
    ): BunsetsuCandidateResult {
        val classified = activeClassifiedSnapshot(enabledCategories)
        return ClassifiedExactCandidates.merge(
            input, result, classified.active, enabledCategories,
            { findPath.scoreWholeInputCandidate(input, it, connectionMatrix, bunsetsu = true) },
            collector, primaryCandidateCount, classified.index,
        )
    }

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
                    fullLength = input.length,
                )
            }.distinctBy { it.string }
    }

    private fun getEnglishConversionCandidates(
        input: String,
        enableTypoCorrection: Boolean = false,
        enablePrediction: Boolean,
        prefixMode: Boolean,
        blockForGrammar: Boolean = true,
    ): List<Candidate> {
        if (input.isEmpty() || isPureKanaWithoutAsciiOrFullWidthAscii(input)) {
            return emptyList()
        }
        val legacyInput = when {
            input.isAllEnglishLetters() -> input
            input.isAllFullWidthAscii() -> input.toHankakuAlphabet()
            else -> null
        }
        val fallback = if (legacyInput == null) createAsciiCaseCandidates(input) else emptyList()
        val converted = if (blockForGrammar) {
            englishEngine.getConversionCandidates(
                input = legacyInput ?: input.toHankakuAlphabet(),
                legacyInput = legacyInput,
                enableTypoCorrection = enableTypoCorrection,
                enablePrediction = enablePrediction,
                prefixMode = prefixMode,
                fallback = fallback,
            )
        } else {
            englishEngine.getConversionCandidates(
                input = legacyInput ?: input.toHankakuAlphabet(),
                legacyInput = legacyInput,
                enableTypoCorrection = enableTypoCorrection,
                enablePrediction = enablePrediction,
                prefixMode = prefixMode,
                fallback = fallback,
                blockForGrammar = false,
            )
        }
        return converted.ifEmpty { fallback }
    }

    private fun getEnglishCandidates(
        input: String,
        enableTypoCorrection: Boolean = false,
        enablePrediction: Boolean,
        blockForGrammar: Boolean = true,
    ): List<Candidate> = when {
        !blockForGrammar -> englishEngine.getCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrection,
            enablePrediction = enablePrediction,
            blockForGrammar = false,
        )
        enablePrediction -> englishEngine.getCandidates(
            input = input,
            enableTypoCorrection = enableTypoCorrection,
        )
        else -> englishEngine.getCandidates(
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
        return Candidate(text, type, input.length.toUByte(), score, fullLength = input.length)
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
                string = input, type = (1).toByte(), length = input.length.toUByte(), score = 3000,
                fullLength = input.length,
            ))
            add(kanaFormCandidate(input, halfWidth = false, fallbackType = 1, score = 3000))
            add(kanaFormCandidate(input, halfWidth = true, fallbackType = 1, score = 3000))
            add(Candidate(
                string = inputToEnglish,
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000,
                fullLength = input.length,
            ))
            add(Candidate(
                string = inputToEnglish.replaceFirstChar { it.uppercaseChar() },
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000,
                fullLength = input.length,
            ))
            add(Candidate(
                string = inputToEnglish.uppercase(),
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000,
                fullLength = input.length,
            ))
            if (preferredNumberCandidate != null && preferredNumberCandidate != input) {
                add(Candidate(
                    string = preferredNumberCandidate,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 3000,
                    fullLength = input.length,
                ))
            }
        }

        val digitCandidates = when {
            directJapaneseNumber != null -> createDigitCandidates(
                directJapaneseNumber.second,
                input.length.toUByte(),
                fullLength = input.length,
            )

            numberUnitCandidates.isNotEmpty() -> emptyList()
            explicitDigitInput != null -> createDigitCandidates(
                explicitDigitInput,
                input.length.toUByte(),
                fullLength = input.length,
            )
            else -> emptyList()
        }

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
                blockForGrammar = predictionConfig.blockForEnglishGrammar,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
                blockForGrammar = predictionConfig.blockForEnglishGrammar,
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
                    score = 30000,
                    fullLength = input.length,
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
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

    private fun createTemporalDictionaryCandidates(input: String): List<Candidate> {
        if (input.length !in 2..4) return emptyList()
        return when (input) {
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

    private fun createDigitCandidates(
        inputDigits: String,
        inputLength: UByte,
        fullLength: Int = inputLength.toInt(),
    ): List<Candidate> {
        val halfWidthDigits = inputDigits.convertFullWidthNumbersToHalfWidth()
        val fullWidthDigits = halfWidthDigits.toFullWidthDigitsEfficient()

        val fullWidth = Candidate(
            string = fullWidthDigits,
            type = 22,
            length = inputLength,
            score = 8000,
            leftId = POS_ID_NUMBER_ARABIC,
            rightId = POS_ID_NUMBER_ARABIC,
            fullLength = fullLength,
        )
        val halfWidth = Candidate(
            string = halfWidthDigits.convertFullWidthToHalfWidth(),
            type = 31,
            length = inputLength,
            score = 8000,
            leftId = POS_ID_NUMBER_ARABIC,
            rightId = POS_ID_NUMBER_ARABIC,
            fullLength = fullLength,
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
                        rightId = POS_ID_NUMBER_KANJI,
                        fullLength = fullLength,
                    )
                )
                add(
                    Candidate(
                        string = halfWidthDigits.addCommasToNumber(),
                        type = 19,
                        score = 8001,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_SEPARATED,
                        rightId = POS_ID_NUMBER_SEPARATED,
                        fullLength = fullLength,
                    )
                )
                add(
                    Candidate(
                        string = halfWidthDigits,
                        type = 18,
                        score = 8002,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_ARABIC,
                        rightId = POS_ID_NUMBER_ARABIC,
                        fullLength = fullLength,
                    )
                )
                add(
                    Candidate(
                        string = numberValue.convertToKanjiNotation(),
                        type = 23,
                        score = 7900,
                        length = inputLength,
                        leftId = POS_ID_NUMBER_KANJI,
                        rightId = POS_ID_NUMBER_KANJI,
                        fullLength = fullLength,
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

    // The category map covers only some dictionary entries. Keep the active surfaces, including
    // uncategorized faces, so learned candidates can be recognized after losing their source ID.
    @Volatile
    internal var emoticonSurfaces: Set<String> = emptySet()
        private set

    private fun readEmoticonSurfaces(): Set<String> =
        emoticonTokenArray.getNodeIds().mapTo(linkedSetOf()) {
            emoticonTangoTrie.getLetterShortArray(it, emoticonSuccinctBitVectorTangoLBS)
        }

    fun getSymbolEmoticonCandidates(): List<Emoticon> = emoticonSurfaces.map { symbol ->
        Emoticon(
            symbol = symbol, category = symbol.toEmoticonCategory()
        )
    }

    // Some symbol surfaces are also ordinary words or emoji. Index the actual reading
    // pairs on dictionary load, including replacements, outside the IME commit path.
    @Volatile
    internal var symbolReadings: Map<String, Set<String>> = emptyMap()
        private set

    private fun readSymbolReadings(): Map<String, Set<String>> {
        val readings = mutableMapOf<String, MutableSet<String>>()
        symbolYomiTrie.forEachPredictiveMatch(
            "", Int.MAX_VALUE, symbolSuccinctBitVectorLBSYomi, symbolSuccinctBitVectorIsLeafYomi,
        ) { reading, termId ->
            symbolTokenArray.forEachDictionaryByYomiTermId(
                termId, symbolSuccinctBitVectorTokenArray,
            ) { _, _, nodeId ->
                val surface = when (nodeId) {
                    -2 -> reading
                    -1 -> reading.hiraToKata()
                    else -> symbolTangoTrie.getLetterShortArray(nodeId, symbolSuccinctBitVectorTangoLBS)
                }
                readings.getOrPut(surface) { mutableSetOf() }.add(reading)
            }
        }
        return readings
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
                    yomi = yomi.takeIf { it.length > input.length },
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

    private fun predictedClassifiedCandidatesFromDepth1(
        input: String,
        depth1NodePos: Int,
        data: TripleDictionaryData,
        predictionConfig: PredictionConfig,
        categoryLabels: Set<DictionaryCategory>,
    ): List<Candidate> {
        val selected = ArrayList<Candidate>(4)
        data.yomiTrie.forEachPredictiveMatchFromDepth1(
            depth1NodePos = depth1NodePos,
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
                            dictionaryCategories = categoryLabels,
                        ))
                        if (selected.size > 4) selected.removeAt(4)
                    }
                }
            }
        }
        return selected
    }

    internal fun getClassifiedCandidatesBruteForceForTesting(
        input: String,
        categories: Set<DictionaryCategory>,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        if (input.isEmpty() || !predictionConfig.japanesePredictionEnabled || !predictionConfig.externalMozcEnabled ||
            input.length < predictionConfig.normalizedMinimumInputLength) return emptyList()
        if (input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH) return emptyList()
        return activeClassifiedDictionaries(categories).flatMap { (category, data) ->
            predictedClassifiedCandidates(input, data, predictionConfig)
                .map { it.copy(dictionaryCategories = setOf(category)) }
        }.groupBy { it.copy(dictionaryCategories = emptySet()) }.map { (_, candidates) ->
            candidates.first().copy(dictionaryCategories = candidates.flatMap { it.dictionaryCategories }.toSet())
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

    private fun buildSystemYomiPartCandidates(
        input: String,
        yomiPartOfDeferred: List<String>,
    ): List<Candidate> = yomiPartOfDeferred.flatMap { yomi ->
        val termId = systemYomiTrie.getTermId(
            systemYomiTrie.getNodeIndex(
                yomi,
                systemSuccinctBitVectorLBSYomi,
            ),
            systemSuccinctBitVectorIsLeafYomi,
        )
        systemTokenArray.getListDictionaryByYomiTermId(
            termId,
            succinctBitVector = systemSuccinctBitVectorTokenArray,
        ).mapNotNull { token ->
            val pos = token.posTableIndex.toInt()
            val leftId = systemTokenArray.leftIds[pos]
            val rightId = systemTokenArray.rightIds[pos]
            val surface = when (token.nodeId) {
                -2 -> yomi
                -1 -> yomi.hiraToKata()
                else -> systemTangoTrie.getLetter(
                    token.nodeId,
                    systemSuccinctBitVectorTangoLBS,
                )
            }
            if (GraphBuilder.isTruncatedPos1924NoFragment(leftId, rightId, surface, yomi)) {
                return@mapNotNull null
            }
            Candidate(
                string = surface,
                type = if (yomi.length == input.length) 2 else 5,
                length = yomi.length.toUByte(),
                score = token.wordCost.toInt(),
                leftId = leftId,
                rightId = rightId,
            )
        }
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

    @JvmName("getClassifiedCandidates")
    internal fun getClassifiedCandidates(
        input: String,
        categories: Set<DictionaryCategory>,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        if (input.isEmpty() ||
            !predictionConfig.japanesePredictionEnabled ||
            !predictionConfig.externalMozcEnabled ||
            input.length < predictionConfig.normalizedMinimumInputLength ||
            input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH
        ) return emptyList()
        val snapshot = activeClassifiedSnapshot(categories)
        val index = snapshot.index
            ?: return getClassifiedCandidatesBruteForceForTesting(input, categories, predictionConfig)
        val bucket = index.bucketFor(input[0]) ?: return emptyList()
        val hasTwoChars = input.length >= 2
        val h1 = if (hasTwoChars) ClassifiedDictionarySearchIndex.bloomHash1(input[0], input[1]) else 0
        val h2 = if (hasTwoChars) ClassifiedDictionarySearchIndex.bloomHash2(input[0], input[1]) else 0
        val w1 = h1 ushr 6
        val m1 = 1L shl (h1 and 63)
        val w2 = h2 ushr 6
        val m2 = 1L shl (h2 and 63)
        val raw = ArrayList<Candidate>()
        var k = 0
        while (k < bucket.size) {
            val entry = index.entries[bucket[k]]
            val depth1NodePos = bucket[k + 1]
            k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
            if (hasTwoChars && !entry.mayHavePrefix2(w1, m1, w2, m2)) continue
            val predicted = predictedClassifiedCandidatesFromDepth1(
                input = input,
                depth1NodePos = depth1NodePos,
                data = entry.data,
                predictionConfig = predictionConfig,
                categoryLabels = entry.categoryLabels,
            )
            if (predicted.isNotEmpty()) {
                raw.addAll(predicted)
            }
        }
        if (raw.isEmpty()) return emptyList()
        if (raw.size == 1) return raw
        return raw.groupBy { it.copy(dictionaryCategories = emptySet()) }.map { (_, candidates) ->
            if (candidates.size == 1) {
                candidates[0]
            } else {
                candidates[0].copy(dictionaryCategories = candidates.flatMap { it.dictionaryCategories }.toSet())
            }
        }
    }

    private fun generateNumberCandidates(
        input: String,
        showSymbolCandidates: Boolean = true,
    ): List<Candidate> {
        val parsed = input.toNumberAndExponent()
        val numPair = parsed?.first
        val expoPair = parsed?.second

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
