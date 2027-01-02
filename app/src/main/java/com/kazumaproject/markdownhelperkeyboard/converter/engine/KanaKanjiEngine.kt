package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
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
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassFlags
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.PosClassTable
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

    private val activeServiceOwnerIds = HashSet<Int>(2)
    private val activeServiceOwners =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Any, Boolean>())

    fun retainServiceOwner(ownerId: Int) {
        synchronized(this) {
            activeServiceOwnerIds.add(ownerId)
        }
    }

    fun releaseServiceOwner(ownerId: Int): Boolean = synchronized(this) {
        activeServiceOwnerIds.remove(ownerId)
        activeServiceOwnerIds.isEmpty() && activeServiceOwners.isEmpty()
    }

    fun retainServiceOwner(owner: Any) {
        synchronized(this) {
            activeServiceOwners.add(owner)
        }
    }

    fun releaseServiceOwner(owner: Any): Boolean = synchronized(this) {
        activeServiceOwners.remove(owner)
        activeServiceOwnerIds.isEmpty() && activeServiceOwners.isEmpty()
    }

    private lateinit var connectionMatrix: ConnectionMatrix.CostTable

    @Volatile
    private var activeLexicalScorer: LexicalEdgeScorer = LexicalEdgeScorer.NO_OP

    private val statelessScratchSessions =
        java.util.concurrent.atomic.AtomicReferenceArray<IncrementalSessionState?>(2)

    private fun acquireStatelessScratchSessionState(): IncrementalSessionState {
        for (slot in 0 until statelessScratchSessions.length()) {
            val existing = statelessScratchSessions.getAndSet(slot, null)
            if (existing != null && !existing.isClosed) {
                return existing
            }
        }
        return createIncrementalSessionState()
    }

    private fun releaseStatelessScratchSessionState(state: IncrementalSessionState) {
        if (state.isClosed) return
        for (slot in 0 until statelessScratchSessions.length()) {
            if (statelessScratchSessions.compareAndSet(slot, null, state)) {
                return
            }
        }
        state.close()
    }

    private fun closeAllStatelessScratchSessionStates() {
        for (slot in 0 until statelessScratchSessions.length()) {
            statelessScratchSessions.getAndSet(slot, null)?.close()
        }
    }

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
            posClassTable = posClassTableForCurrentDictionary(),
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
        val posClassHandle = posClassTableForCurrentDictionary()?.nativeHandle ?: 0L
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
            existing.ngramRuleScorerIdentity === ngramScorer &&
            existing.posClassTableHandle == posClassHandle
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
        val userRev = userDictionaryRepository.conversionRevision
        val existingPreviewSession = incrementalSessionState.residentSession?.takeIf { it.isValid }
        val userEmpty: Boolean = if (existingPreviewSession != null &&
            existingPreviewSession.lastUserDictRepoRef?.get() === userDictionaryRepository &&
            existingPreviewSession.lastUserDictRevision == userRev &&
            existingPreviewSession.lastUserDictEmpty != null
        ) {
            existingPreviewSession.lastUserDictEmpty!!
        } else {
            when (userDictionaryRepository.peekEmptyStateForConversion()) {
                1 -> true
                -1 -> false
                else -> try {
                    userDictionaryRepository.isEmptyForConversionOrNull()
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                } ?: return null
            }
        }
        if (!userEmpty) {
            val hasExactUserWord = try {
                userDictionaryRepository.searchByReadingExactMatchSuspend(input).orEmpty().isNotEmpty()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                true
            }
            if (hasExactUserWord) return null
        }
        if (learnRepository != null) {
            val supported = try {
                learnRepository.isSupportedForResidentSuffix()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
            if (!supported) return null
            if (learningStrength.isEnabled) {
                val hasPinnedLearned = try {
                    learnRepository.findExactMatchesForConversion(input).orEmpty().isNotEmpty()
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    true
                }
                if (hasPinnedLearned) return null
            }
        }
        if (input == "きょう" || input == "きのう" || input == "あした" ||
            isYearNenInput(input) || input.toNumberAndExponent() != null
        ) {
            return null
        }

        if (existingPreviewSession == null) {
            bridge.ensureEngineBundlesMaterialized(this)
        }
        val session = getOrCreateResidentSession(
            state = incrementalSessionState,
            beamWidth = beamWidth,
            enableOmission = isOmissionSearchEnable,
            omissionOffsetScore = omissionSearchOffsetScore,
            useMozcSegmenter = bunsetsuSeparation,
        ) ?: return null
        if (session.lastUserDictRepoRef?.get() !== userDictionaryRepository) {
            session.lastUserDictRepoRef = java.lang.ref.WeakReference(userDictionaryRepository)
        }
        session.lastUserDictEmpty = userEmpty
        if (!syncResidentSessionWithPersonalDictionaries(
                session = session,
                input = input,
                userDictionaryRepository = userDictionaryRepository,
                userRev = userRev,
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
        // Require strict minimum-cost EOS uniqueness so lexicographic tie-breaking (.thenBy { it.string })
        // in Step-2 K-best can never pick a different rank-1 candidate.
        if ((rich.meta[4] and 8) == 0) return null

        val surface = rich.surfaces[0]
        val yomi = rich.yomis[0]
        val cost = rich.meta[0]
        if (createTemporalDictionaryCandidates(input).any { it.score <= cost }) return null
        val lr = rich.meta[1]
        val leftId = (lr shr 16).toShort()
        val rightId = (lr and 0xFFFF).toShort()
        val srcMask = rich.meta[2]
        val corrMask = rich.meta[3]
        val tailInc = (rich.meta[4] and 1) != 0
        val hasPerson = (rich.meta[4] and 16) != 0
        val cats = decodeResidentCategories(rich.candCatsFlat, 1, 0)

        val segs = ArrayList<CandidateConversionSegment>()
        val bounds = rich.segBounds
        val tangos = rich.segTangos
        if (bounds != null && tangos != null && bounds.size >= 3) {
            val uNodeCount = bounds[0]
            val s0 = bounds[1]
            val s1 = bounds[2]
            val totalSegs = s1
            val segUidBase = 3
            val uOffSpos = segUidBase + totalSegs
            val uOffEpos = uOffSpos + uNodeCount
            val uOffStrIdx = uOffSpos + uNodeCount * 3
            if (uNodeCount >= 0 && totalSegs >= 0 && bounds.size >= uOffSpos + uNodeCount * 4) {
                for (si in s0 until s1) {
                    val uid = bounds[segUidBase + si]
                    val strIdx = bounds[uOffStrIdx + uid]
                    val tango = if (strIdx in tangos.indices) tangos[strIdx] else ""
                    segs.add(CandidateConversionSegment(bounds[uOffSpos + uid], bounds[uOffEpos + uid], tango))
                }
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
            leftId = boxPosShort(leftId),
            rightId = boxPosShort(rightId),
            dictionaryOrigins = resolveResidentDictionaryOrigins(srcMask),
            dictionaryCategories = cats,
            conversionSegments = segs,
            fullLength = input.length,
            hasProperNounPerson = hasPerson,
            lexicalKanaDeletionMask = rich.lexicalKanaDeletionMasks.getOrNull(0) ?: 0L,
            initialParticleDiscount = (rich.meta[4] ushr 8) and 0xFFFF,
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
            hasLearned && hasUser -> ORIGIN_SET_BOTH
            hasLearned -> ORIGIN_SET_LEARNED
            hasUser -> ORIGIN_SET_USER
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
            return if (ord in SINGLETON_CATEGORY_SETS.indices) SINGLETON_CATEGORY_SETS[ord] else emptySet()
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
        if (pack == null || pack.size < 7) return null
        val chunkOffsets = pack[0] as? IntArray ?: return null
        val surfU16 = pack[1] as? CharArray ?: return null
        val surfOff = pack[2] as? IntArray ?: return null
        val yomiU16 = pack[3] as? CharArray ?: return null
        val yomiOff = pack[4] as? IntArray ?: return null
        val meta = pack[5] as? IntArray ?: return null
        val catsFlat = pack[6] as? IntArray
        val preBosCosts = if (pack.size > 7) pack[7] as? IntArray else null
        val preEosCosts = if (pack.size > 8) pack[8] as? IntArray else null
        val preBoundaryCosts = if (pack.size > 9) pack[9] as? Array<IntArray> else null
        val chunkCount = chunkOffsets.size - 1
        if (chunkCount < 2) return null
        val totalCands = chunkOffsets[chunkCount]
        if (surfOff.size < totalCands + 1 || yomiOff.size < totalCands + 1 || meta.size < totalCands * 5) return null

        val chunks = ArrayList<List<com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate>>(chunkCount)
        for (t in 0 until chunkCount) {
            val c0 = chunkOffsets[t]
            val c1 = chunkOffsets[t + 1]
            if (c1 <= c0) return null
            val chunkSize = c1 - c0
            var prevY0 = -1
            var prevYLen = -1
            var prevYStr = ""
            var prevS0 = -1
            var prevSLen = -1
            var prevSStr = ""
            val list = if (chunkSize == 1) null else ArrayList<com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate>(chunkSize)
            var singleCand: com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate? = null
            for (ci in c0 until c1) {
                val base = ci * 5
                val internalCost = meta[base + 0]
                val lr = meta[base + 1]
                val leftId = (lr shr 16).toShort()
                val rightId = (lr and 0xFFFF).toShort()
                val corrMask = meta[base + 2]
                val srcMask = meta[base + 3]
                val flags = meta[base + 4]
                val y0 = yomiOff[ci]
                val y1 = yomiOff[ci + 1]
                val yLen = y1 - y0
                val yomiStr = if (yLen <= 0) {
                    ""
                } else if (yLen == prevYLen && prevY0 >= 0 && charRangeEquals(yomiU16, y0, prevY0, yLen)) {
                    prevYStr
                } else {
                    String(yomiU16, y0, yLen)
                }
                prevY0 = y0
                prevYLen = yLen
                prevYStr = yomiStr

                val s0 = surfOff[ci]
                val s1 = surfOff[ci + 1]
                val sLen = s1 - s0
                val surfStr = if (sLen <= 0) {
                    ""
                } else if (sLen == yLen && charArraySliceEquals(surfU16, s0, yomiU16, y0, sLen)) {
                    yomiStr
                } else if (sLen == prevSLen && prevS0 >= 0 && charRangeEquals(surfU16, s0, prevS0, sLen)) {
                    prevSStr
                } else {
                    String(surfU16, s0, sLen)
                }
                prevS0 = s0
                prevSLen = sLen
                prevSStr = surfStr

                val cc = com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkCandidate(
                    surface = surfStr,
                    yomi = yomiStr,
                    internalCost = internalCost,
                    leftId = leftId,
                    rightId = rightId,
                    correctionMask = corrMask,
                    sourceMask = srcMask,
                    categories = decodeResidentCategories(catsFlat, totalCands, ci),
                    tailIncompleteSignal = (flags and 1) != 0,
                    isTailPred = (flags and 2) != 0,
                )
                if (list != null) list.add(cc) else singleCand = cc
            }
            chunks.add(list ?: java.util.Collections.singletonList(singleCand!!))
        }
        val firstChunk = chunks[0]
        val lastChunk = chunks[chunkCount - 1]
        val bosCosts: IntArray
        val eosCosts: IntArray
        val boundaryCosts: Array<IntArray>
        if (preBosCosts != null && preEosCosts != null && preBoundaryCosts != null &&
            preBosCosts.size == firstChunk.size &&
            preEosCosts.size == lastChunk.size &&
            preBoundaryCosts.size == chunkCount - 1
        ) {
            bosCosts = preBosCosts
            eosCosts = preEosCosts
            boundaryCosts = preBoundaryCosts
        } else {
            bosCosts = IntArray(firstChunk.size) { i -> connectionMatrix.cost(0, firstChunk[i].leftId.toInt()) }
            eosCosts = IntArray(lastChunk.size) { i -> connectionMatrix.cost(lastChunk[i].rightId.toInt(), 0) }
            boundaryCosts = Array(chunkCount - 1) { t ->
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

    // Matches String.hasNConsecutiveChars(4) which uses Regex("(.)\\1{4,}") without DOTALL:
    // counts 5+ identical Unicode code points (decoding UTF-16 surrogate pairs) excluding line terminators.
    private fun hasOmissionSkipRun(s: String): Boolean {
        var prevCp = -1
        var run = 0
        var i = 0
        val len = s.length
        while (i < len) {
            val cp = Character.codePointAt(s, i)
            i += Character.charCount(cp)
            if (cp == 0x000A || cp == 0x000D || cp == 0x0085 || cp == 0x2028 || cp == 0x2029) {
                prevCp = -1
                run = 0
                continue
            }
            if (run > 0 && cp == prevCp) {
                if (++run >= 5) return true
            } else {
                prevCp = cp
                run = 1
            }
        }
        return false
    }

    private suspend fun syncResidentSessionWithPersonalDictionaries(
        session: com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.NativeResidentSession,
        input: String,
        userDictionaryRepository: UserDictionaryRepository,
        userRev: Long,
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
        val hasLearn = learnRepository != null && learningStrength.isEnabled
        val learnRev = if (hasLearn) {
            (learnRepository!!.conversionRevision * 31L) + learningStrength.ordinal
        } else {
            -1L
        }
        val classifiedGen = classifiedStateGeneration
        val engGen = englishReadingGeneration.get()
        val engEnabled = englishReadingDictionary != null
        val sysUserGen = systemUserDictGeneration.get()
        val sysUser = systemUserPredictionDictionary

        var kdc1Mask0 = 0L
        var kdc1Mask1 = 0L
        var kdc1Mask2 = 0L
        if (enabledDictionaryCategories.isNotEmpty()) {
            for (cat in enabledDictionaryCategories) {
                val slot = slotIndexForCategory(cat)
                if (slot >= 0) {
                    when (slot ushr 6) {
                        0 -> kdc1Mask0 = kdc1Mask0 or (1L shl (slot and 63))
                        1 -> kdc1Mask1 = kdc1Mask1 or (1L shl (slot and 63))
                        2 -> kdc1Mask2 = kdc1Mask2 or (1L shl (slot and 63))
                    }
                }
            }
        }

        if (!session.setAuxiliaryDictionariesForEngine(
                engineOwner = this,
                sysUserTriple = sysUser,
                englishReadingEnabled = engEnabled,
                kdc1Mask0 = kdc1Mask0,
                kdc1Mask1 = kdc1Mask1,
                kdc1Mask2 = kdc1Mask2,
            )
        ) {
            return false
        }

        val userRepoChanged = session.lastUserDictRepoRef?.get() !== userDictionaryRepository
        val learnRepoChanged = hasLearn && session.lastLearnRepoRef?.get() !== learnRepository
        if (
            userRepoChanged ||
            learnRepoChanged ||
            session.lastUserDictRevision != userRev ||
            session.lastLearnDictRevision != learnRev ||
            session.lastHasLearnRepo != hasLearn ||
            session.lastClassifiedGeneration != classifiedGen ||
            session.lastEnglishReadingGeneration != engGen ||
            session.lastSystemUserDictGeneration != sysUserGen
        ) {
            session.reset()
            if (userRepoChanged) {
                session.lastUserDictRepoRef = java.lang.ref.WeakReference(userDictionaryRepository)
            }
            if (hasLearn && learnRepoChanged) {
                session.lastLearnRepoRef = java.lang.ref.WeakReference(learnRepository!!)
            } else if (!hasLearn) {
                session.lastLearnRepoRef = null
            }
            session.lastUserDictRevision = userRev
            session.lastLearnDictRevision = learnRev
            session.lastHasLearnRepo = hasLearn
            session.lastClassifiedGeneration = classifiedGen
            session.lastEnglishReadingGeneration = engGen
            session.lastSystemUserDictGeneration = sysUserGen
        }

        val hasTimeHint = com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseTimeNodeInjector.mayHaveTimeHint(input)
        val hasNumeralHint = com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseNumeralNodeInjector.mayHaveNumeralHint(input)
        val prevHasNumeralHint = com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseNumeralNodeInjector.mayHaveNumeralHint(session.committedInput)
        val hasPersonalDict = !userEmpty || hasLearn
        if (!hasPersonalDict && !hasTimeHint && !hasNumeralHint && !prevHasNumeralHint) {
            return if (!enableTypoCorrectionJapaneseFlick && !session.lastTypoEnabled) {
                session.syncInputOnly(input)
            } else {
                session.syncInputWithNativeFlickTypo(
                    input = input,
                    enableTypo = enableTypoCorrectionJapaneseFlick,
                    typoOffsetScore = typoCorrectionOffsetScore,
                    spatialPriors = spatialPriors,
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
            if ((hasNumeralHint || prevHasNumeralHint) &&
                com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseNumeralNodeInjector
                    .affectsReusablePrefix(prev, input, expectedReused)
            ) {
                // C++ session computes common prefix against `prev` internally and would retain
                // stale numeral nodes (prefix-extensions or lookahead tails) unless reset.
                session.reset()
                expectedReused = 0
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

        suspend fun collectPersonalNodesFrom(startEndPos: Int): List<Pair<Int, com.kazumaproject.graph.Node>>? {
            if (!hasPersonalDict || startEndPos > input.length) return null
            val learningNowMs = if (hasLearn) System.currentTimeMillis() else 0L
            val learningEventSeq = if (hasLearn) learnRepository?.currentEventSeq ?: 0L else 0L
            var collected: ArrayList<Pair<Int, com.kazumaproject.graph.Node>>? = null
            fun outList(initialCap: Int = 8): ArrayList<Pair<Int, com.kazumaproject.graph.Node>> =
                collected ?: ArrayList<Pair<Int, com.kazumaproject.graph.Node>>(initialCap).also { collected = it }

            @Suppress("UNCHECKED_CAST")
            for (endPos in startEndPos..input.length) {
                val userMatches = if (!userEmpty) {
                    try {
                        (userDictionaryRepository.exactSuffixMatchesForConversion(input, endPos) as List<Pair<Int, com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord>>?).orEmpty()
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
                        (learnRepository!!.findSuffixMatchesForConversion(input, endPos) as List<Pair<Int, com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity>>?).orEmpty()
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
            return collected
        }

        fun collectDynamicInjectedNodes(reusablePrefix: Int): List<Pair<Int, com.kazumaproject.graph.Node>>? {
            if (!hasTimeHint && !hasNumeralHint) return null
            val timePart = if (hasTimeHint) {
                com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseTimeNodeInjector.collectNodesForResident(
                    str = input,
                    reusablePrefixLength = reusablePrefix,
                    mozcAttributesFor = ::mozcAttrs,
                )
            } else {
                null
            }
            val numeralPart = if (hasNumeralHint) {
                com.kazumaproject.markdownhelperkeyboard.converter.graph.JapaneseNumeralNodeInjector.collectNodesForResident(
                    str = input,
                    reusablePrefixLength = reusablePrefix,
                    mozcAttributesFor = ::mozcAttrs,
                )
            } else {
                null
            }
            return when {
                timePart == null -> numeralPart
                numeralPart == null -> timePart
                else -> ArrayList<Pair<Int, com.kazumaproject.graph.Node>>(timePart.size + numeralPart.size).apply {
                    addAll(timePart)
                    addAll(numeralPart)
                }
            }
        }

        val personalNodes = collectPersonalNodesFrom(expectedReused + 1)
        val timeNodes = collectDynamicInjectedNodes(expectedReused)
        val actualReused = session.syncInputWithNativeFlickTypo(
            input = input,
            enableTypo = enableTypoCorrectionJapaneseFlick,
            typoOffsetScore = typoCorrectionOffsetScore,
            spatialPriors = spatialPriors,
            externalNodesWithEndPos = personalNodes,
            timeNodesWithEndPos = timeNodes,
        )
        if (actualReused < 0) return false
        if (actualReused < expectedReused) {
            session.reset()
            val fullPersonalNodes = collectPersonalNodesFrom(1)
            val fullTimeNodes = collectDynamicInjectedNodes(0)
            return session.syncInputWithNativeFlickTypo(
                input = input,
                enableTypo = enableTypoCorrectionJapaneseFlick,
                typoOffsetScore = typoCorrectionOffsetScore,
                spatialPriors = spatialPriors,
                externalNodesWithEndPos = fullPersonalNodes,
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
        standaloneOnly: Boolean = false,
    ): Boolean {
        if (dictionary.ruleCount == 0 || realNodes.isEmpty()) return false
        if (realNodes.size == 1 && dictionary.matchesStandaloneNode(realNodes[0], originalInput)) {
            return true
        }
        if (standaloneOnly) return false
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
        hasLeftContext: Boolean = false,
    ): BunsetsuCandidateResult? {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (bridge.disableResidentSessionForTest || !bridge.isAvailable) return null
        if (incrementalSessionState != null && incrementalSessionState.pathState.afterForwardDpForTest != null) return null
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
        val borrowedScratchState = if (incrementalSessionState == null) {
            acquireStatelessScratchSessionState()
        } else {
            null
        }
        val effectiveSessionState = incrementalSessionState ?: borrowedScratchState!!
        try {
            val userRev = userDictionaryRepository.conversionRevision
            val existingSession = effectiveSessionState.residentSession?.takeIf { it.isValid }
            val userEmpty: Boolean = if (existingSession != null &&
                existingSession.lastUserDictRepoRef?.get() === userDictionaryRepository &&
                existingSession.lastUserDictRevision == userRev &&
                existingSession.lastUserDictEmpty != null
            ) {
                existingSession.lastUserDictEmpty!!
            } else {
                when (userDictionaryRepository.peekEmptyStateForConversion()) {
                    1 -> true
                    -1 -> false
                    else -> try {
                        userDictionaryRepository.isEmptyForConversionOrNull()
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        null
                    } ?: return null
                }
            }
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

            // Materialize engine bundles + SystemNgram handle BEFORE getOrCreateResidentSession on
            // cold session creation so generation-bumping handle swaps never invalidate a new session.
            if (existingSession == null) {
                bridge.ensureEngineBundlesMaterialized(this)
            }
            val sysNgram = if (::findPath.isInitialized) {
                findPath.currentSystemNgramDictionary()
            } else {
                com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.current()
            }
            val hasSysNgram = sysNgram.ruleCount != 0
            val nativeSysNgramReady = hasSysNgram &&
                (bridge.isCachedSystemNgramReady(sysNgram) || bridge.getOrCreateSystemNgramHandle(sysNgram) != 0L)
            if (hasSysNgram && !nativeSysNgramReady && n >= 8 && input.length >= 4) return null

            val session = getOrCreateResidentSession(
                state = effectiveSessionState,
                beamWidth = beamWidth,
                enableOmission = isOmissionSearchEnable,
                omissionOffsetScore = omissionSearchOffsetScore,
                useMozcSegmenter = bunsetsuSeparation,
            ) ?: return null

            if (session.lastUserDictRepoRef?.get() !== userDictionaryRepository) {
                session.lastUserDictRepoRef = java.lang.ref.WeakReference(userDictionaryRepository)
            }
            session.lastUserDictEmpty = userEmpty

            if (!syncResidentSessionWithPersonalDictionaries(
                    session = session,
                    input = input,
                    userDictionaryRepository = userDictionaryRepository,
                    userRev = userRev,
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
            val runNativeTailPred =
                allowTailPrediction &&
                    predictionConfig.japanesePredictionEnabled &&
                    input.length >= 3 &&
                    ::connectionMatrix.isInitialized
            val baseSearchK = if (!hasSysNgram) n else maxOf(n * 4, 32).coerceAtMost(64)

            val wantSegments = candidateSegmentCollector != null
            val wantChunkLattice = chunkLatticeCollector != null &&
                n >= 8 &&
                input.length >= com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLatticeExtractor.MIN_INPUT_LENGTH
            val nativeHomophoneN = if (n >= 8 && input.length >= 4) n else 0
            val rich = session.solveRichAlreadySynced(
                expectedRevision = expectedRevision,
                mode = 1, // EXACT_KBEST
                nBest = baseSearchK,
                confluenceWindow = 0,
                collectSplits = bunsetsuSeparation,
                collectSegments = wantSegments || (hasSysNgram && !nativeSysNgramReady),
                tailPredRequestedN = if (runNativeTailPred) n else 0,
                systemNgramDict = if (nativeSysNgramReady) sysNgram else null,
                sysNgramReturnLimit = if (nativeSysNgramReady) n else 0,
                homophoneRequestedN = nativeHomophoneN,
                collectChunkLattice = wantChunkLattice,
                runNativeTailPred = runNativeTailPred,
                tailPredLookahead = predictionConfig.normalizedLookaheadCharacterCount,
                inputHint = input,
                hasLeftContext = hasLeftContext,
            ) ?: run {
                currentCoroutineContext().ensureActive()
                if (expectedRevision != 0L && session.lastSolveWasCancelled) {
                    throw kotlinx.coroutines.CancellationException("Resident conversion cancelled by newer revision")
                }
                return null
            }

            val tailPredActive = rich.tailPredActive
            val effectiveReturnLimit = if (tailPredActive) maxOf(n + 8, 16) else n

            val count = rich.surfaces.size
            if (count == 0) return null
            val usedNativeSysNgram = rich.usedNativeSystemNgram
            val runKotlinSysNgram = hasSysNgram && !usedNativeSysNgram
            if (runKotlinSysNgram && (rich.segBounds == null || rich.segTangos == null)) {
                return null
            }
            val candidates = ArrayList<Candidate>(count)
            val splitPatterns = ArrayList<List<Int>>(4)
            val splitPatternByCandidate = if (bunsetsuSeparation) LinkedHashMap<String, List<Int>>(count * 2) else emptyMap()
            val hasPrecomputedUniqueSplits = bunsetsuSeparation && rich.uniqueSplitsFlat != null && rich.uniqueSplitsFlat.isNotEmpty()
            val rawSplitsPerCandidate = if (bunsetsuSeparation && !hasPrecomputedUniqueSplits) ArrayList<List<Int>>(count) else null
            val systemNgramMatched = if (hasSysNgram) LinkedHashSet<String>(4) else emptySet<String>()

            val splitsFlat = rich.splitsFlat
            val segBounds = rich.segBounds
            val segTangos = rich.segTangos
            val uNodeCount = if (segBounds != null && segBounds.isNotEmpty()) segBounds[0] else 0
            val candSegOffBase = 1
            val totalSegs = if (segBounds != null && segBounds.size > candSegOffBase + count) segBounds[candSegOffBase + count] else 0
            val segUidBase = candSegOffBase + count + 1
            val uOffSpos = segUidBase + totalSegs
            val uOffEpos = uOffSpos + uNodeCount
            val uOffLr = uOffSpos + uNodeCount * 2
            val uOffStrIdx = uOffSpos + uNodeCount * 3
            val hasSegTable = segBounds != null && uNodeCount >= 0 && totalSegs >= 0 &&
                segBounds.size >= uOffSpos + uNodeCount * 4
            val uniqueSegObjs: Array<CandidateConversionSegment>? =
                if (wantSegments && hasSegTable && segTangos != null && uNodeCount > 0) {
                    Array(uNodeCount) { ui ->
                        val strIdx = segBounds!![uOffStrIdx + ui]
                        val tango = if (strIdx in segTangos.indices) segTangos[strIdx] else ""
                        CandidateConversionSegment(
                            segBounds[uOffSpos + ui],
                            segBounds[uOffEpos + ui],
                            tango,
                        )
                    }
                } else {
                    null
                }
            val uniqueNodeMap = if (runKotlinSysNgram && hasSegTable) HashMap<Long, Pair<Int, com.kazumaproject.graph.Node>>(64) else null
            var nextUniqueNodeId = 0
            val singleCheckState = if (runKotlinSysNgram && hasSegTable) ByteArray(256) else null
            val pairMayMatchCache = if (runKotlinSysNgram && hasSegTable) HashMap<Long, Boolean>(64) else null
            val scratchRealNodes = if (runKotlinSysNgram && hasSegTable) ArrayList<com.kazumaproject.graph.Node>(48) else null
            var scratchNodeIds = if (runKotlinSysNgram && hasSegTable) IntArray(48) else null

            var lastSegS0 = -1
            var lastSegLen = -1
            var lastSegList: List<CandidateConversionSegment> = emptyList()
            var lastSplitOff = -1
            var lastSplitLen = -1
            var lastSplitList: List<Int> = emptyList()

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
                val hasPerson = (metaFlags and 16) != 0

                var sysHit = usedNativeSysNgram && (metaFlags and 2) != 0
                val nativeStandaloneHit = usedNativeSysNgram && (metaFlags and 4) != 0
                if (sysHit) {
                    (systemNgramMatched as MutableSet<String>).add(surface)
                }
                if ((wantSegments || runKotlinSysNgram) && hasSegTable && segTangos != null) {
                    val s0 = segBounds!![candSegOffBase + i]
                    val s1 = segBounds[candSegOffBase + i + 1]
                    val segCount = s1 - s0
                    if (wantSegments && !runKotlinSysNgram) {
                        val segList: List<CandidateConversionSegment> = if (segCount <= 0 || uniqueSegObjs == null) {
                            emptyList()
                        } else if (segCount == lastSegLen && lastSegS0 >= 0 &&
                            intRangeEquals(segBounds, segUidBase + s0, segUidBase + lastSegS0, segCount)
                        ) {
                            lastSegList
                        } else if (segCount == 1) {
                            java.util.Collections.singletonList(uniqueSegObjs[segBounds[segUidBase + s0]]).also {
                                lastSegS0 = s0
                                lastSegLen = 1
                                lastSegList = it
                            }
                        } else {
                            val segs = ArrayList<CandidateConversionSegment>(segCount)
                            for (si in s0 until s1) {
                                segs.add(uniqueSegObjs[segBounds[segUidBase + si]])
                            }
                            lastSegS0 = s0
                            lastSegLen = segCount
                            lastSegList = segs
                            segs
                        }
                        candidateSegmentCollector!![surface] = segList
                    } else {
                        val segs = if (wantSegments) ArrayList<CandidateConversionSegment>(segCount) else null
                        val realNodes = scratchRealNodes
                        realNodes?.clear()
                        var nodeIds = scratchNodeIds
                        if (nodeIds != null && nodeIds.size < segCount) {
                            nodeIds = IntArray(segCount)
                            scratchNodeIds = nodeIds
                        }
                        for (si in s0 until s1) {
                            val uid = segBounds[segUidBase + si]
                            val sp = segBounds[uOffSpos + uid]
                            val ep = segBounds[uOffEpos + uid]
                            val strIdx = segBounds[uOffStrIdx + uid]
                            val tango = if (strIdx in segTangos.indices) segTangos[strIdx] else ""
                            if (segs != null) {
                                segs.add(uniqueSegObjs?.get(uid) ?: CandidateConversionSegment(sp, ep, tango))
                            }
                            if (realNodes != null && uniqueNodeMap != null && nodeIds != null) {
                                val segLr = segBounds[uOffLr + uid]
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
                                    val segYomi = if (segCount == 1) {
                                        yomi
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
                            if (matchResidentSystemNgram(
                                    realNodes = realNodes,
                                    nodeIds = nodeIds,
                                    originalInput = input,
                                    dictionary = sysNgram,
                                    singleState = stateBuf,
                                    pairMayMatchCache = pairMayMatchCache,
                                    standaloneOnly = !bunsetsuSeparation,
                                )
                            ) {
                                sysHit = true
                                (systemNgramMatched as MutableSet<String>).add(surface)
                            }
                        }
                    }
                }

                if (bunsetsuSeparation && splitsFlat != null && splitsFlat.size >= count + 1) {
                    val sp0 = splitsFlat[i]
                    val sp1 = splitsFlat[i + 1]
                    val spLen = sp1 - sp0
                    val basePos = count + 1
                    val posList: List<Int> = if (spLen <= 0) {
                        emptyList()
                    } else if (spLen == lastSplitLen && lastSplitOff >= 0 && intRangeEquals(splitsFlat, basePos + sp0, basePos + lastSplitOff, spLen)) {
                        lastSplitList
                    } else if (spLen == 1) {
                        java.util.Collections.singletonList(splitsFlat[basePos + sp0]).also {
                            lastSplitOff = sp0
                            lastSplitLen = 1
                            lastSplitList = it
                        }
                    } else {
                        val list = ArrayList<Int>(spLen)
                        for (si in sp0 until sp1) list.add(splitsFlat[basePos + si])
                        lastSplitOff = sp0
                        lastSplitLen = spLen
                        lastSplitList = list
                        list
                    }
                    rawSplitsPerCandidate?.add(posList)
                    (splitPatternByCandidate as MutableMap<String, List<Int>>)[surface] = posList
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
                        leftId = boxPosShort(leftId),
                        rightId = boxPosShort(rightId),
                        dictionaryOrigins = resolveResidentDictionaryOrigins(srcMask),
                        dictionaryCategories = decodeResidentCategories(rich.candCatsFlat, count, i),
                        standaloneUnigramMatched = if (usedNativeSysNgram) nativeStandaloneHit else (!bunsetsuSeparation && sysHit),
                        fullLength = input.length,
                        hasProperNounPerson = hasPerson,
                        lexicalKanaDeletionMask = rich.lexicalKanaDeletionMasks.getOrNull(i) ?: 0L,
                        initialParticleDiscount = (metaFlags ushr 8) and 0xFFFF,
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
                        val uLen = u1 - u0
                        val posList: List<Int> = when {
                            uLen <= 0 -> emptyList()
                            uLen == 1 -> java.util.Collections.singletonList(uniqueSplitsFlat[posBase + u0])
                            else -> {
                                val list = ArrayList<Int>(uLen)
                                for (si in u0 until u1) list.add(uniqueSplitsFlat[posBase + si])
                                list
                            }
                        }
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
                candidates
            } else {
                candidates.take(returnLimit)
            }
            val promoted = if (allowTailPrediction && predictionConfig.japanesePredictionEnabled && tailPredActive) {
                TailPredictionPromotionPolicy.apply(input, rankedBySystemNgram, predictionConfig.aggressiveness, n)
            } else if (rankedBySystemNgram.size > n) {
                rankedBySystemNgram.subList(0, n)
            } else {
                rankedBySystemNgram
            }

            if (effectiveSessionState.graphState.performanceProbeEnabled) {
                effectiveSessionState.graphState.lastConstructGraphNs = rich.searchNs
                effectiveSessionState.graphState.lastAppendReused = true
                effectiveSessionState.pathState.lastPenaltyNs = 0L
                effectiveSessionState.pathState.lastForwardDpNs = rich.fwdDpNs
                effectiveSessionState.pathState.lastBackwardSearchNs = rich.solveNs
                effectiveSessionState.pathState.lastForwardDpReused = true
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
        } finally {
            if (borrowedScratchState != null) {
                releaseStatelessScratchSessionState(borrowedScratchState)
            }
        }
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
            if (needsSegs) {
                val siblingSegs = candidateSegmentCollector!![sibling]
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

    private data class LazyClassifiedReaderSource(
        val reader: DictionaryBinaryReader,
        val generation: Long,
        val categories: Set<DictionaryCategory>,
    )

    @Volatile
    private var lazyClassifiedSource: LazyClassifiedReaderSource? = null

    fun loadedClassifiedCategories(): Set<DictionaryCategory> {
        val eager = classifiedDictionaries.keys
        if (eager.isNotEmpty()) return eager
        return lazyClassifiedSource?.categories ?: emptySet()
    }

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
        val readerToRelease: DictionaryBinaryReader?
        synchronized(this) {
            readerToRelease = dictionaryBinaryReader
            appliedOverrideRevision = null
            initialOptionalDictionaryStateLoaded = false
            lazyClassifiedSource = null
            classifiedDictionaries = emptyMap()
            loadedClassifiedState = LoadedClassifiedState(emptyMap(), null)
            cachedActiveClassified = null
            classifiedStateGeneration += 1L
        }
        closeAllStatelessScratchSessionStates()
        readerToRelease?.releaseClassifiedCache()
        com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            .clearEngineKdc1Bundle(this)
    }

    private fun loadClassifiedDictionaries(reader: DictionaryBinaryReader): Map<DictionaryCategory, TripleDictionaryData> =
        ClassifiedDictionaries.all.mapNotNull { spec ->
            runCatching {
                loadOptionalTripleDictionary(reader, spec.category)
            }.onFailure { error ->
                Timber.w(error, "Skipping unreadable classified dictionary: %s", spec.id)
            }.getOrNull()?.let { spec.category to it }
        }.toMap()

    private fun ensureKotlinClassifiedMaterialized() {
        if (classifiedDictionaries.isNotEmpty()) return
        val lazy = lazyClassifiedSource ?: return
        val loaded = loadClassifiedDictionaries(lazy.reader)
        val builtIndex = if (loaded.isEmpty()) {
            null
        } else {
            ClassifiedDictionarySearchIndex.build(loaded)
        }
        synchronized(this) {
            if (classifiedStateGeneration == lazy.generation &&
                lazyClassifiedSource === lazy &&
                classifiedDictionaries.isEmpty()
            ) {
                classifiedDictionaries = loaded
                loadedClassifiedState = LoadedClassifiedState(loaded, builtIndex)
                cachedActiveClassified = null
            }
        }
    }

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
            lazyClassifiedSource = null
            classifiedDictionaries = newClassified
            loadedClassifiedState = LoadedClassifiedState(newClassified, newIndex)
            cachedActiveClassified = null
            classifiedStateGeneration += 1L
        }
        configureNativeKdc1FromMap(newClassified)
    }

    internal fun activeClassifiedSnapshot(
        categories: Set<DictionaryCategory>,
        beforeCacheCommitForTesting: (() -> Unit)? = null,
    ): ActiveClassifiedSnapshot {
        if (categories.isEmpty()) return emptyActiveClassified
        if (classifiedDictionaries.isEmpty() && lazyClassifiedSource != null) {
            ensureKotlinClassifiedMaterialized()
        }
        val state = loadedClassifiedState
        val source = classifiedDictionaries
        if (source.isEmpty()) return emptyActiveClassified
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
    private var posClassTable: PosClassTable? = null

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

    internal fun posClassTableForCurrentDictionary(): PosClassTable? =
        if (mozcDictionaryActive) posClassTable else null

    fun setDictionaryBinaryReader(reader: DictionaryBinaryReader) {
        dictionaryBinaryReader = reader
        cachedReadingEstimator = null
        cachedSingleKanjiReadingMap = null
        if (::systemYomiTrie.isInitialized) {
            configureNativeKds2FromCurrentFields(reader)
        }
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
        val userMap = runCatching { userDictionaryRepository?.getSurfaceToReadingsMap() }
            .getOrNull()
            .orEmpty()
        var attempt = 0
        while (true) {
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
            try {
                return estimator.estimate(text, userSurfaceToReading = userMap)
            } catch (reloaded: ConnectionMatrix.DictionaryReloadedException) {
                synchronized(this) {
                    if (cachedReadingEstimator === estimator) {
                        cachedReadingEstimator = null
                    }
                }
                if (attempt >= 1) throw reloaded
                attempt++
            }
        }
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

        val traceClassified = activeClassifiedSnapshot(loadedClassifiedCategories())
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

        val nativeReady = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.isNativeLibraryLoaded ||
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.isAvailable
        val loadableClassifiedCategories = LinkedHashSet<DictionaryCategory>(ClassifiedDictionaries.all.size)
        for (spec in ClassifiedDictionaries.all) {
            if (reader.resolveCategoryLoadState(spec.category) in loadableOptionalStates) {
                loadableClassifiedCategories.add(spec.category)
            }
        }
        val newClassified: Map<DictionaryCategory, TripleDictionaryData>
        val newClassifiedIndex: ClassifiedDictionarySearchIndex?
        if (nativeReady) {
            newClassified = emptyMap()
            newClassifiedIndex = null
        } else {
            newClassified = loadClassifiedDictionaries(reader)
            newClassifiedIndex = if (newClassified.isEmpty()) {
                null
            } else {
                ClassifiedDictionarySearchIndex.build(newClassified)
            }
        }
        val newMozcDictionaryActive =
            reader.resolveCategoryLoadState(DictionaryCategory.SYSTEM) == DictionaryCategoryLoadState.Bundled
        val reloadedMozcSegmenter = if (newMozcDictionaryActive && mozcSegmenter == null) {
            runCatching { reader.loadBundledMozcSegmenter() }.getOrNull()
        } else {
            null
        }
        val reloadedMozcNodeAttr = if (newMozcDictionaryActive && mozcNodeAttributeTable == null) {
            runCatching { reader.loadBundledMozcNodeAttributeTable() }.getOrNull()
        } else {
            null
        }
        val reloadedPosClassTable = if (newMozcDictionaryActive && posClassTable == null) {
            runCatching { reader.loadBundledPosClassTable() }.getOrNull()
        } else {
            null
        }

        var oldConnectionMatrix: ConnectionMatrix.CostTable? = null
        val oldTriesToRelease = ArrayList<LOUDSWithTermId>(16)
        var newGen = 0L
        synchronized(this) {
            if (reader.currentRevision != revisionToApply || classifiedStateGeneration != startGeneration) {
                return
            }
            if (::connectionMatrix.isInitialized && connectionMatrix !== newConnectionMatrix) {
                oldConnectionMatrix = connectionMatrix
            }
            fun collectOldIfReplaced(oldInit: Boolean, oldProvider: () -> LOUDSWithTermId?, nextTrie: LOUDSWithTermId?) {
                if (!oldInit) return
                val old = oldProvider() ?: return
                if (old !== nextTrie) oldTriesToRelease.add(old)
            }
            collectOldIfReplaced(::systemYomiTrie.isInitialized, { systemYomiTrie }, newSystem.yomiTrie)
            collectOldIfReplaced(::singleKanjiYomiTrie.isInitialized, { singleKanjiYomiTrie }, newSingleKanji.yomiTrie)
            collectOldIfReplaced(::emojiYomiTrie.isInitialized, { emojiYomiTrie }, newEmoji.yomiTrie)
            collectOldIfReplaced(::emoticonYomiTrie.isInitialized, { emoticonYomiTrie }, newEmoticon.yomiTrie)
            collectOldIfReplaced(::symbolYomiTrie.isInitialized, { symbolYomiTrie }, newSymbol.yomiTrie)
            collectOldIfReplaced(::readingCorrectionYomiTrie.isInitialized, { readingCorrectionYomiTrie }, newReadingCorrection?.yomiTrie)
            collectOldIfReplaced(::kotowazaYomiTrie.isInitialized, { kotowazaYomiTrie }, newKotowaza?.yomiTrie)
            collectOldIfReplaced(true, { englishReadingDictionary?.yomiTrie }, newEnglishReading?.yomiTrie)
            for ((cat, oldTriple) in classifiedDictionaries) {
                if (oldTriple.yomiTrie !== newClassified[cat]?.yomiTrie) {
                    oldTriesToRelease.add(oldTriple.yomiTrie)
                }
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

            if (reloadedMozcSegmenter != null) {
                mozcSegmenter = reloadedMozcSegmenter
            }
            if (reloadedMozcNodeAttr != null) {
                mozcNodeAttributeTable = reloadedMozcNodeAttr
            }
            if (reloadedPosClassTable != null) {
                posClassTable = reloadedPosClassTable
            }

            cachedReadingEstimator = null
            cachedSingleKanjiReadingMap = null
            classifiedStateGeneration += 1L
            newGen = classifiedStateGeneration
            lazyClassifiedSource = if (nativeReady && loadableClassifiedCategories.isNotEmpty()) {
                LazyClassifiedReaderSource(reader, newGen, loadableClassifiedCategories)
            } else {
                null
            }
            classifiedDictionaries = newClassified
            loadedClassifiedState = LoadedClassifiedState(newClassified, newClassifiedIndex)
            cachedActiveClassified = null
            appliedOverrideRevision = revisionToApply
            mozcDictionaryActive = newMozcDictionaryActive
            initialOptionalDictionaryStateLoaded = true
        }
        if (nativeReady) {
            reader.releaseClassifiedCache()
        }
        configureNativeKds2FromCurrentFields(reader)
        configureNativeKdc1FromReader(reader, expectedGeneration = newGen)
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (oldTriesToRelease.isEmpty()) {
            bridge.releaseDictionaryResources(yomiTrie = null, connectionMatrix = oldConnectionMatrix)
        } else {
            oldTriesToRelease.forEachIndexed { idx, trie ->
                bridge.releaseDictionaryResources(
                    yomiTrie = trie,
                    connectionMatrix = if (idx == 0) oldConnectionMatrix else null,
                )
            }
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
        val startGeneration = synchronized(this) { classifiedStateGeneration }
        val revisionToApply = reader.currentRevision
        val nativeReady = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.isNativeLibraryLoaded ||
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.isAvailable
        val loadableClassifiedCategories = LinkedHashSet<DictionaryCategory>(ClassifiedDictionaries.all.size)
        for (spec in ClassifiedDictionaries.all) {
            if (reader.resolveCategoryLoadState(spec.category) in loadableOptionalStates) {
                loadableClassifiedCategories.add(spec.category)
            }
        }
        val newClassified: Map<DictionaryCategory, TripleDictionaryData>
        val newClassifiedIndex: ClassifiedDictionarySearchIndex?
        if (nativeReady) {
            newClassified = emptyMap()
            newClassifiedIndex = null
        } else {
            newClassified = loadClassifiedDictionaries(reader)
            newClassifiedIndex = if (newClassified.isEmpty()) {
                null
            } else {
                ClassifiedDictionarySearchIndex.build(newClassified)
            }
        }
        val newEnglishReading = loadEnglishReadingDictionary(reader)
        var newGen = 0L
        synchronized(this) {
            if (reader.currentRevision != revisionToApply || classifiedStateGeneration != startGeneration) {
                return
            }
            assignEnglishReadingDictionary(newEnglishReading)
            classifiedStateGeneration += 1L
            newGen = classifiedStateGeneration
            lazyClassifiedSource = if (nativeReady && loadableClassifiedCategories.isNotEmpty()) {
                LazyClassifiedReaderSource(reader, newGen, loadableClassifiedCategories)
            } else {
                null
            }
            classifiedDictionaries = newClassified
            loadedClassifiedState = LoadedClassifiedState(newClassified, newClassifiedIndex)
            cachedActiveClassified = null
            appliedOverrideRevision = revisionToApply
            initialOptionalDictionaryStateLoaded = true
        }
        configureNativeKds2FromCurrentFields(reader)
        configureNativeKdc1FromReader(reader, expectedGeneration = newGen)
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
        configureNativeKds2FromCurrentFields(reader)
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
        posClassTable: PosClassTable? = null,
        mozcDictionaryActive: Boolean = false,
    ) {
        this@KanaKanjiEngine.graphBuilder = graphBuilder
        this@KanaKanjiEngine.findPath = findPath
        this@KanaKanjiEngine.mozcSegmenter = mozcSegmenter
        this@KanaKanjiEngine.mozcNodeAttributeTable = mozcNodeAttributeTable
        this@KanaKanjiEngine.posClassTable = posClassTable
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
            posClassTableProvider = ::posClassTableForCurrentDictionary,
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
        configureNativeKds2FromCurrentFields(dictionaryBinaryReader)
    }

    private data class CoreTriplesSnapshot(
        val system: TripleDictionaryData,
        val singleKanji: TripleDictionaryData,
        val emoji: TripleDictionaryData,
        val emoticon: TripleDictionaryData,
        val symbol: TripleDictionaryData,
        val readingCorrection: TripleDictionaryData?,
        val kotowaza: TripleDictionaryData?,
        val englishReading: TripleDictionaryData?,
        val readingCorrectionEnabled: Boolean,
        val kotowazaEnabled: Boolean,
    )

    private fun captureCoreTriplesSnapshotOrNull(): CoreTriplesSnapshot? = synchronized(this) {
        if (!::systemYomiTrie.isInitialized ||
            !::singleKanjiYomiTrie.isInitialized ||
            !::emojiYomiTrie.isInitialized ||
            !::emoticonYomiTrie.isInitialized ||
            !::symbolYomiTrie.isInitialized
        ) {
            return null
        }
        val rc = if (::readingCorrectionYomiTrie.isInitialized) {
            TripleDictionaryData(
                tangoTrie = readingCorrectionTangoTrie,
                yomiTrie = readingCorrectionYomiTrie,
                tokenArray = readingCorrectionTokenArray,
                succinctBitVectorLBSYomi = readingCorrectionSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = readingCorrectionSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = readingCorrectionSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = readingCorrectionSuccinctBitVectorTangoLBS,
            )
        } else {
            null
        }
        val kt = if (::kotowazaYomiTrie.isInitialized) {
            TripleDictionaryData(
                tangoTrie = kotowazaTangoTrie,
                yomiTrie = kotowazaYomiTrie,
                tokenArray = kotowazaTokenArray,
                succinctBitVectorLBSYomi = kotowazaSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = kotowazaSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = kotowazaSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = kotowazaSuccinctBitVectorTangoLBS,
            )
        } else {
            null
        }
        CoreTriplesSnapshot(
            system = systemPredictionDictionary,
            singleKanji = TripleDictionaryData(
                tangoTrie = singleKanjiTangoTrie,
                yomiTrie = singleKanjiYomiTrie,
                tokenArray = singleKanjiTokenArray,
                succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            ),
            emoji = TripleDictionaryData(
                tangoTrie = emojiTangoTrie,
                yomiTrie = emojiYomiTrie,
                tokenArray = emojiTokenArray,
                succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            ),
            emoticon = TripleDictionaryData(
                tangoTrie = emoticonTangoTrie,
                yomiTrie = emoticonYomiTrie,
                tokenArray = emoticonTokenArray,
                succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            ),
            symbol = TripleDictionaryData(
                tangoTrie = symbolTangoTrie,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            ),
            readingCorrection = rc,
            kotowaza = kt,
            englishReading = englishReadingDictionary,
            readingCorrectionEnabled = readingCorrectionDictionaryEnabled && rc != null,
            kotowazaEnabled = kotowazaDictionaryEnabled && kt != null,
        )
    }

    private fun configureNativeKds2FromCurrentFields(reader: DictionaryBinaryReader?) {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        val snap = captureCoreTriplesSnapshotOrNull() ?: return
        val coreTriples = arrayOf<TripleDictionaryData?>(
            snap.system,
            snap.singleKanji,
            snap.emoji,
            snap.emoticon,
            snap.symbol,
            snap.readingCorrection,
            snap.kotowaza,
            snap.englishReading,
        )
        val coreCats = arrayOf(
            DictionaryCategory.SYSTEM,
            DictionaryCategory.SINGLE_KANJI,
            DictionaryCategory.EMOJI,
            DictionaryCategory.EMOTICON,
            DictionaryCategory.SYMBOL,
            DictionaryCategory.READING_CORRECTION,
            DictionaryCategory.KOTOWAZA,
            DictionaryCategory.ENGLISH_READING,
        )
        var disabledMask = 0
        if (!snap.readingCorrectionEnabled) disabledMask = disabledMask or (1 shl 5)
        if (!snap.kotowazaEnabled) disabledMask = disabledMask or (1 shl 6)
        if (snap.englishReading == null) disabledMask = disabledMask or (1 shl 7)

        bridge.configureEngineKds2Bundle(
            this,
            buildKds2BundleOpener(
                reader = reader,
                isMozcActive = mozcDictionaryActive,
                coreTriples = coreTriples,
                coreCats = coreCats,
                disabledMask = disabledMask,
            ),
        )
    }

    private fun configureNativeKdc1FromReader(
        reader: DictionaryBinaryReader,
        expectedGeneration: Long? = null,
    ) {
        if (expectedGeneration != null && synchronized(this) { classifiedStateGeneration != expectedGeneration }) {
            return
        }
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        val specs = ClassifiedDictionaries.all
        val numSlots = specs.size
        val slotIds = Array(numSlots) { specs[it].id }
        val slotCatOrdinals = ShortArray(numSlots) { specs[it].category.ordinal.toShort() }
        val disabledFlags = ByteArray(numSlots)
        val userOverrideTriples = arrayOfNulls<TripleDictionaryData>(numSlots)
        val litSlots = ArrayList<Int>(8)
        val litNodeIds = ArrayList<Int>(8)
        val litReadings = ArrayList<String>(8)
        val litSurfaces = ArrayList<String>(8)
        var anyActive = false

        for (i in 0 until numSlots) {
            val spec = specs[i]
            val state = reader.resolveCategoryLoadState(spec.category)
            if (state !in loadableOptionalStates) {
                disabledFlags[i] = 1
                continue
            }
            if (reader.shouldUseOverrideCategory(spec.category)) {
                val loadedOv = runCatching {
                    loadOptionalTripleDictionaryStatic(reader, spec.category, loadableOptionalStates)
                }.getOrNull()
                if (loadedOv == null) {
                    disabledFlags[i] = 1
                    continue
                }
                userOverrideTriples[i] = loadedOv
            }
            anyActive = true
            val lits = reader.loadLiteralSurfaces(spec.category)
            if (lits.isNotEmpty()) {
                for ((k, surf) in lits) {
                    val tab = k.indexOf('\t')
                    if (tab > 0) {
                        val nid = k.substring(0, tab).toIntOrNull()
                        if (nid != null) {
                            litSlots.add(i)
                            litNodeIds.add(nid)
                            litReadings.add(k.substring(tab + 1))
                            litSurfaces.add(surf)
                        }
                    }
                }
            }
        }

        if (!anyActive) {
            if (expectedGeneration != null && synchronized(this) { classifiedStateGeneration != expectedGeneration }) {
                return
            }
            bridge.clearEngineKdc1Bundle(this)
            return
        }

        val litSlotArr = if (litSlots.isEmpty()) null else litSlots.toIntArray()
        val litNidArr = if (litNodeIds.isEmpty()) null else litNodeIds.toIntArray()
        val litReadArr = if (litReadings.isEmpty()) null else litReadings.toTypedArray()
        val litSurfArr = if (litSurfaces.isEmpty()) null else litSurfaces.toTypedArray()
        if (expectedGeneration != null && synchronized(this) { classifiedStateGeneration != expectedGeneration }) {
            return
        }

        bridge.configureEngineKdc1Bundle(
            this,
            buildKdc1ReaderOpener(
                reader = reader,
                loadableStates = loadableOptionalStates,
                slotIds = slotIds,
                slotCatOrdinals = slotCatOrdinals,
                disabledFlags = disabledFlags,
                userOverrideTriples = userOverrideTriples,
                litSlotArr = litSlotArr,
                litNidArr = litNidArr,
                litReadArr = litReadArr,
                litSurfArr = litSurfArr,
            ),
        )
    }

    private fun configureNativeKdc1FromMap(
        map: Map<DictionaryCategory, TripleDictionaryData>,
    ) {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (map.isEmpty()) {
            bridge.clearEngineKdc1Bundle(this)
            return
        }
        val specs = ClassifiedDictionaries.all
        val numSlots = specs.size
        val slotIds = Array(numSlots) { specs[it].id }
        val slotCatOrdinals = ShortArray(numSlots) { specs[it].category.ordinal.toShort() }
        val disabledFlags = ByteArray(numSlots)
        val triples = arrayOfNulls<TripleDictionaryData>(numSlots)
        val litSlots = ArrayList<Int>(4)
        val litNodeIds = ArrayList<Int>(4)
        val litReadings = ArrayList<String>(4)
        val litSurfaces = ArrayList<String>(4)

        for (i in 0 until numSlots) {
            val tr = map[specs[i].category]
            if (tr == null) {
                disabledFlags[i] = 1
            } else {
                triples[i] = tr
                if (tr.literalSurfaces.isNotEmpty()) {
                    for ((k, surf) in tr.literalSurfaces) {
                        val tab = k.indexOf('\t')
                        if (tab > 0) {
                            val nid = k.substring(0, tab).toIntOrNull()
                            if (nid != null) {
                                litSlots.add(i)
                                litNodeIds.add(nid)
                                litReadings.add(k.substring(tab + 1))
                                litSurfaces.add(surf)
                            }
                        }
                    }
                }
            }
        }

        val litSlotArr = if (litSlots.isEmpty()) null else litSlots.toIntArray()
        val litNidArr = if (litNodeIds.isEmpty()) null else litNodeIds.toIntArray()
        val litReadArr = if (litReadings.isEmpty()) null else litReadings.toTypedArray()
        val litSurfArr = if (litSurfaces.isEmpty()) null else litSurfaces.toTypedArray()

        bridge.configureEngineKdc1Bundle(
            this,
            buildKdc1MapOpener(
                slotIds = slotIds,
                slotCatOrdinals = slotCatOrdinals,
                disabledFlags = disabledFlags,
                triples = triples,
                litSlotArr = litSlotArr,
                litNidArr = litNidArr,
                litReadArr = litReadArr,
                litSurfArr = litSurfArr,
            ),
        )
    }

    private val yomiPartCacheLock = Any()
    private val yomiPartPrefixCache = object : LinkedHashMap<String, List<Candidate>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Candidate>>?): Boolean = size > 128
    }
    private var lastYomiPartInput: String = ""
    private val lastYomiPartByLen: Array<List<Candidate>?> = arrayOfNulls(16)
    private var lastYomiPartPopulatedMask: Int = 0
    private var yomiPartDictGeneration: Long = 0L

    private fun clearYomiPartPrefixCache() {
        synchronized(yomiPartCacheLock) {
            yomiPartPrefixCache.clear()
            lastYomiPartInput = ""
            lastYomiPartByLen.fill(null)
            lastYomiPartPopulatedMask = 0
            yomiPartDictGeneration++
        }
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
        clearYomiPartPrefixCache()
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
        val previousTrie = systemUserPredictionDictionary?.yomiTrie?.takeIf { it !== dictionary?.yomiTrie }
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
        closeAllStatelessScratchSessionStates()
        if (previousTrie != null) {
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
                .releaseDictionaryResources(yomiTrie = previousTrie, connectionMatrix = null)
        }
    }

    fun isSystemUserDictionaryInitialized(): Boolean = systemUserPredictionDictionary != null

    fun configureLexicalEdgeScorer(scorer: LexicalEdgeScorer) {
        activeLexicalScorer = scorer
        if (::findPath.isInitialized) {
            findPath.configureLexicalEdgeScorerProvider { scorer }
        }
    }

    /**
     * Pre-loads `libconverter_native.so` and materializes native ConnectionMatrix and KDS2/KDC1
     * bundle handles on a background thread so the first keystroke incurs zero native setup latency.
     */
    fun prewarmNativeEngine() {
        val snapshot = captureNativeDictionarySnapshotOrNull() ?: return
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        bridge.withNativeReadLock {
            if (!snapshot.connectionMatrix.isNativeHandleReleased) {
                snapshot.connectionMatrix.nativeHandle
            }
        }
        bridge.getOrCreateSystemDictionaryHandle(
            yomiTrie = snapshot.yomiTrie,
            tangoTrie = snapshot.tangoTrie,
            tokenArray = snapshot.tokenArray,
            yomiLbs = snapshot.yomiLbs,
            yomiLeaf = snapshot.yomiLeaf,
            tokenBv = snapshot.tokenBv,
            tangoLbs = snapshot.tangoLbs,
        )
        bridge.ensureEngineBundlesMaterialized(this)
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeList(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.ORIGINAL,
            input = input,
            nBestCandidates = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeBunsetsu(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.ORIGINAL,
            input = input,
            nBestResult = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeBunsetsu(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.PREDICTION,
            input = input,
            nBestResult = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeList(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.PREDICTION,
            input = input,
            nBestCandidates = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeList(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.WITHOUT_PREDICTION,
            input = input,
            nBestCandidates = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = false,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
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
        hasLeftContext: Boolean = false,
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
            hasLeftContext = hasLeftContext,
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
                hasLeftContext = hasLeftContext,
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

        return assemblePostLatticeBunsetsu(
            hasLeftContext = hasLeftContext,
            variant = EntrypointVariant.WITHOUT_PREDICTION,
            input = input,
            nBestResult = resultNBestFinalDeferred,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = false,
            predictionConfig = predictionConfig,
            candidateSegmentCollector = candidateSegmentCollector,
            conversionContext = conversionContext,
        )
    }


    private enum class EntrypointVariant {
        ORIGINAL,
        PREDICTION,
        WITHOUT_PREDICTION,
    }

    private class DecodedPostLatticeGroups {
        var sysPred: ArrayList<Candidate>? = null
        var singleKanji: ArrayList<Candidate>? = null
        var emoji: ArrayList<Candidate>? = null
        var emoticon: ArrayList<Candidate>? = null
        var symbol: ArrayList<Candidate>? = null
        var halfWidthSymbol: ArrayList<Candidate>? = null
        var readingCorrection: ArrayList<Candidate>? = null
        var kotowaza: ArrayList<Candidate>? = null
        var rawEnglishReading: ArrayList<Candidate>? = null
        var classifiedPred: ArrayList<Candidate>? = null
        var classifiedExactMatches: LinkedHashMap<String, Candidate>? = null
        var classifiedExactSelectedSysNgram: HashSet<String>? = null
        var exactYomiPart: ArrayList<Candidate>? = null
        var yomiPartByLen: Array<List<Candidate>?>? = null
        var yomiPartMask: Int = 0
        var yomiPartMaxStrict: Int = 0
        var yomiPartTotalSize: Int = 0

        fun appendYomiPartTo(dst: ArrayList<Candidate>) {
            if (yomiPartTotalSize <= 0) return
            val ex = exactYomiPart
            if (!ex.isNullOrEmpty()) dst.addAll(ex)
            val byLen = yomiPartByLen
            if (byLen != null && yomiPartMask != 0) {
                for (ylen in yomiPartMaxStrict downTo 1) {
                    if ((yomiPartMask and (1 shl ylen)) != 0) {
                        val sub = byLen[ylen]
                        if (!sub.isNullOrEmpty()) dst.addAll(sub)
                    }
                }
            }
        }
    }

    private fun decodePostLatticeCategorySlice(
        catOffsets: IntArray?,
        catOrdinals: IntArray?,
        sliceIdx: Int,
    ): Set<DictionaryCategory> {
        if (sliceIdx < 0 || catOffsets == null || catOrdinals == null || sliceIdx + 1 >= catOffsets.size) {
            return emptySet()
        }
        val c0 = catOffsets[sliceIdx]
        val c1 = catOffsets[sliceIdx + 1]
        if (c1 <= c0) return emptySet()
        val allCats = DictionaryCategory.entries
        if (c1 - c0 == 1) {
            val ord = catOrdinals[c0]
            return if (ord in SINGLETON_CATEGORY_SETS.indices) SINGLETON_CATEGORY_SETS[ord] else emptySet()
        }
        val set = LinkedHashSet<DictionaryCategory>(c1 - c0)
        for (ci in c0 until c1) {
            val ord = catOrdinals[ci]
            if (ord in allCats.indices) set.add(allCats[ord])
        }
        return set
    }

    private fun tryCollectNativePostLatticeGroups(
        input: String,
        bunsetsu: Boolean,
        omitSysPred: Boolean,
        classifiedPredOnly: Boolean,
        classifiedExactOnly: Boolean,
        enabledCategories: Set<DictionaryCategory>,
        predictionConfig: PredictionConfig,
    ): DecodedPostLatticeGroups? {
        val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
        if (!bridge.isAvailable || input.isEmpty()) return null
        val sysNgram = if (::findPath.isInitialized) {
            findPath.currentSystemNgramDictionary()
        } else {
            com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime.current()
        }
        if (bridge.disableNativeSystemNgramForTest && sysNgram.ruleCount != 0 &&
            enabledCategories.isNotEmpty() && !classifiedPredOnly
        ) {
            return null
        }

        var mask0 = 0L
        var mask1 = 0L
        var mask2 = 0L
        if (enabledCategories.isNotEmpty()) {
            for (cat in enabledCategories) {
                val slot = slotIndexForCategory(cat)
                if (slot >= 0) {
                    when (slot ushr 6) {
                        0 -> mask0 = mask0 or (1L shl (slot and 63))
                        1 -> mask1 = mask1 or (1L shl (slot and 63))
                        2 -> mask2 = mask2 or (1L shl (slot and 63))
                    }
                }
            }
        }

        val hasHwSymbol = !classifiedPredOnly && !classifiedExactOnly &&
            predictionConfig.showSymbolCandidates &&
            input.all { !it.isLetterOrDigit() && !it.isWhitespace() }
        val hwSymbolChars = if (hasHwSymbol) input.convertFullWidthToHalfWidth().toCharArray() else null
        val connTable = if (::connectionMatrix.isInitialized) connectionMatrix else null
        val mozcTarget = if (bunsetsu && isMozcParityEnabled()) mozcSegmenter else null
        val fbSys = if (::systemPredictionDictionary.isInitialized) systemPredictionDictionary else null

        val useYomiPartCache = !classifiedPredOnly && !classifiedExactOnly && input.length in 2..16
        var cachedYomiMask = 0
        var cachedYomiLists: Array<List<Candidate>?>? = null
        var startYomiGen = 0L
        if (useYomiPartCache) {
            synchronized(yomiPartCacheLock) {
                startYomiGen = yomiPartDictGeneration
                val prevIn = lastYomiPartInput
                var common = 0
                val maxCommon = minOf(prevIn.length, input.length - 1, 15)
                while (common < maxCommon && prevIn[common] == input[common]) {
                    common++
                }
                val popMask = lastYomiPartPopulatedMask
                for (ylen in 1 until input.length) {
                    val hit: List<Candidate>? = if (ylen <= common && (popMask and (1 shl ylen)) != 0) {
                        lastYomiPartByLen[ylen]
                    } else {
                        yomiPartPrefixCache[input.substring(0, ylen)]
                    }
                    if (hit != null) {
                        val arr = cachedYomiLists ?: arrayOfNulls<List<Candidate>>(16).also { cachedYomiLists = it }
                        arr[ylen] = hit
                        cachedYomiMask = cachedYomiMask or (1 shl ylen)
                    }
                }
            }
        }

        var flags = 0
        if (bunsetsu) flags = flags or (1 shl 0)
        if (omitSysPred) flags = flags or (1 shl 1)
        if (classifiedPredOnly) flags = flags or (1 shl 2)
        if (classifiedExactOnly) flags = flags or (1 shl 3)
        if (predictionConfig.japanesePredictionEnabled) flags = flags or (1 shl 4)
        if (predictionConfig.systemDictionaryEnabled) flags = flags or (1 shl 5)
        if (predictionConfig.systemUserDictionaryEnabled) flags = flags or (1 shl 6)
        if (readingCorrectionDictionaryEnabled && predictionConfig.readingCorrectionEnabled) flags = flags or (1 shl 7)
        if (kotowazaDictionaryEnabled && predictionConfig.proverbEnabled) flags = flags or (1 shl 8)
        if (predictionConfig.externalMozcEnabled) flags = flags or (1 shl 9)
        if (predictionConfig.symbolEmojiEnabled) flags = flags or (1 shl 10)
        if (predictionConfig.showSymbolCandidates) flags = flags or (1 shl 11)
        if (predictionConfig.showEmojiCandidates) flags = flags or (1 shl 12)
        if (predictionConfig.showEmoticonCandidates) flags = flags or (1 shl 13)
        if (englishReadingDictionary != null && input.length >= 2) flags = flags or (1 shl 14)
        if (hasHwSymbol) flags = flags or (1 shl 15)
        if (cachedYomiMask != 0) flags = flags or ((cachedYomiMask and 0xFFFF) shl 16)

        val pack = bridge.collectPostLatticeCandidatesSafe(
            engineOwner = this,
            fallbackSysTriple = fbSys,
            sysUserTriple = systemUserPredictionDictionary,
            connectionMatrix = connTable,
            mozcSegmenter = mozcTarget,
            systemNgramDict = sysNgram,
            inputUtf16 = input.toCharArray(),
            hwSymbolUtf16 = hwSymbolChars,
            kdc1Mask0 = mask0,
            kdc1Mask1 = mask1,
            kdc1Mask2 = mask2,
            packedBoolFlags = flags,
            minInputLen = predictionConfig.normalizedMinimumInputLength,
            systemCandidateLimit = predictionConfig.normalizedSystemCandidateLimit,
            lookaheadCount = predictionConfig.normalizedLookaheadCharacterCount,
            aggressiveness = predictionConfig.aggressiveness.ordinal,
        ) ?: return null

        val meta = pack.candMeta
        if (meta.isEmpty()) return EMPTY_DECODED_POST_LATTICE_GROUPS
        val out = DecodedPostLatticeGroups()
        val count = meta.size / 6
        val matchedYomiMask = if (meta.size > count * 6) (meta[count * 6] and 0xFFFF) else 0
        val surfU16 = pack.surfaceUtf16
        val surfOff = pack.surfaceOffsets
        val yomiU16 = pack.yomiUtf16
        val yomiOff = pack.yomiOffsets
        val catOff = pack.catOffsets
        val catOrd = pack.catOrdinals

        var exactYomiPart: ArrayList<Candidate>? = null
        var missYomiByLen: Array<ArrayList<Candidate>?>? = null

        for (i in 0 until count) {
            val base = i * 6
            val groupTag = meta[base + 0]
            val packedTlf = meta[base + 1]
            val ctype = (packedTlf and 0xFF).toByte()
            val clen = ((packedTlf ushr 8) and 0xFF).toUByte()
            val cflags = (packedTlf ushr 16) and 0xFFFF
            val fullLen = meta[base + 2]
            val score = meta[base + 3]
            val packedLr = meta[base + 4]
            val lid = boxPosShort((packedLr shr 16).toShort())
            val rid = boxPosShort((packedLr and 0xFFFF).toShort())
            val catSlice = meta[base + 5]

            val s0 = surfOff[i]
            val s1 = surfOff[i + 1]
            val surface = if (s1 > s0) String(surfU16, s0, s1 - s0) else ""
            val yomi = if (groupTag == 11) {
                input
            } else if (yomiU16 != null && yomiOff != null && i + 1 < yomiOff.size) {
                val y0 = yomiOff[i]
                val y1 = yomiOff[i + 1]
                if (y1 > y0) String(yomiU16, y0, y1 - y0) else null
            } else {
                null
            }
            val cats = decodePostLatticeCategorySlice(catOff, catOrd, catSlice)
            val standalone = (cflags and 1) != 0

            val cand = Candidate(
                string = surface,
                type = ctype,
                length = clen,
                score = score,
                yomi = yomi,
                leftId = lid,
                rightId = rid,
                dictionaryCategories = cats,
                standaloneUnigramMatched = standalone,
                fullLength = fullLen,
            )

            when (groupTag) {
                0 -> (out.sysPred ?: ArrayList<Candidate>(4).also { out.sysPred = it }).add(cand)
                1 -> {
                    val ylen = clen.toInt()
                    if (ctype == 2.toByte() || !useYomiPartCache || ylen !in 1..15) {
                        (exactYomiPart ?: ArrayList<Candidate>(8).also { exactYomiPart = it }).add(cand)
                    } else {
                        val arr = missYomiByLen ?: arrayOfNulls<ArrayList<Candidate>>(16).also { missYomiByLen = it }
                        (arr[ylen] ?: ArrayList<Candidate>(16).also { arr[ylen] = it }).add(cand)
                    }
                }
                2 -> (out.singleKanji ?: ArrayList<Candidate>(8).also { out.singleKanji = it }).add(cand)
                3 -> (out.emoji ?: ArrayList<Candidate>(4).also { out.emoji = it }).add(cand)
                4 -> (out.emoticon ?: ArrayList<Candidate>(4).also { out.emoticon = it }).add(cand)
                5 -> (out.symbol ?: ArrayList<Candidate>(8).also { out.symbol = it }).add(cand)
                6 -> (out.halfWidthSymbol ?: ArrayList<Candidate>(4).also { out.halfWidthSymbol = it }).add(cand)
                7 -> (out.readingCorrection ?: ArrayList<Candidate>(4).also { out.readingCorrection = it }).add(cand)
                8 -> (out.kotowaza ?: ArrayList<Candidate>(4).also { out.kotowaza = it }).add(cand)
                9 -> (out.rawEnglishReading ?: ArrayList<Candidate>(4).also { out.rawEnglishReading = it }).add(cand)
                10 -> (out.classifiedPred ?: ArrayList<Candidate>(8).also { out.classifiedPred = it }).add(cand)
                11 -> {
                    val map = out.classifiedExactMatches ?: LinkedHashMap<String, Candidate>().also {
                        out.classifiedExactMatches = it
                    }
                    map[surface] = cand
                    if ((cflags and 2) != 0) {
                        val set = out.classifiedExactSelectedSysNgram ?: HashSet<String>().also {
                            out.classifiedExactSelectedSysNgram = it
                        }
                        set.add(surface)
                    }
                }
            }
        }

        if (useYomiPartCache) {
            val maxStrict = minOf(15, input.length - 1)
            if (matchedYomiMask != 0) {
                val arr = cachedYomiLists ?: arrayOfNulls<List<Candidate>>(16).also { cachedYomiLists = it }
                for (ylen in 1..maxStrict) {
                    if ((matchedYomiMask and (1 shl ylen)) != 0 && (cachedYomiMask and (1 shl ylen)) == 0) {
                        arr[ylen] = missYomiByLen?.get(ylen) ?: emptyList()
                    }
                }
            }
            synchronized(yomiPartCacheLock) {
                if (yomiPartDictGeneration == startYomiGen) {
                    var newPopMask = 0
                    for (ylen in 1..maxStrict) {
                        newPopMask = newPopMask or (1 shl ylen)
                        if ((matchedYomiMask and (1 shl ylen)) != 0) {
                            val list = cachedYomiLists?.get(ylen) ?: emptyList()
                            if ((cachedYomiMask and (1 shl ylen)) == 0) {
                                yomiPartPrefixCache[input.substring(0, ylen)] = list
                            }
                            lastYomiPartByLen[ylen] = list
                        } else {
                            lastYomiPartByLen[ylen] = null
                        }
                    }
                    for (ylen in (maxStrict + 1)..15) {
                        lastYomiPartByLen[ylen] = null
                    }
                    lastYomiPartInput = input
                    lastYomiPartPopulatedMask = newPopMask
                }
            }
            out.exactYomiPart = exactYomiPart
            out.yomiPartByLen = cachedYomiLists
            out.yomiPartMask = matchedYomiMask
            out.yomiPartMaxStrict = maxStrict
            var totalSize = exactYomiPart?.size ?: 0
            if (matchedYomiMask != 0) {
                for (ylen in maxStrict downTo 1) {
                    if ((matchedYomiMask and (1 shl ylen)) != 0) {
                        totalSize += cachedYomiLists?.get(ylen)?.size ?: 0
                    }
                }
            }
            out.yomiPartTotalSize = totalSize
        } else if (exactYomiPart != null) {
            out.exactYomiPart = exactYomiPart
            out.yomiPartTotalSize = exactYomiPart!!.size
        }
        return out
    }

    private fun buildEnglishZenkakuCandidates(
        input: String,
        includeHalfWidthLiteralCaseVariants: Boolean,
    ): List<Candidate> {
        if (!input.isAllHalfWidthAscii()) return emptyList()
        val fullWidthInput = input.toFullWidth()
        return if (includeHalfWidthLiteralCaseVariants) {
            listOf(
                Candidate(
                    string = input,
                    type = 1.toByte(),
                    length = input.length.toUByte(),
                    score = 4000,
                    fullLength = input.length,
                ),
                Candidate(
                    string = input.replaceFirstChar { it.uppercaseChar() },
                    type = 1.toByte(),
                    length = input.length.toUByte(),
                    score = 4001,
                    fullLength = input.length,
                ),
                Candidate(
                    string = input.uppercase(),
                    type = 1.toByte(),
                    length = input.length.toUByte(),
                    score = 4002,
                    fullLength = input.length,
                ),
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = 30.toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ),
                Candidate(
                    string = fullWidthInput.uppercase(),
                    type = 30.toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ),
            )
        } else {
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = 30.toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ),
                Candidate(
                    string = fullWidthInput.uppercase(),
                    type = 30.toByte(),
                    length = input.length.toUByte(),
                    score = 30000,
                    fullLength = input.length,
                ),
            )
        }
    }

    private fun assemblePostLatticeCore(
        hasLeftContext: Boolean,
        variant: EntrypointVariant,
        bunsetsu: Boolean,
        input: String,
        nBestCandidates: List<Candidate>,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        systemNgramMatchedCandidates: Set<String>,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        enableTypoCorrectionQwertyEnglish: Boolean,
        predictionConfig: PredictionConfig,
        conversionContext: kotlin.coroutines.CoroutineContext,
    ): Triple<List<Candidate>, Int, DecodedPostLatticeGroups?> {
        val hiraCand = Candidate(input, 3, input.length.toUByte(), 6000, fullLength = input.length)
        val zenkakuKataCand = kanaFormCandidate(input, halfWidth = false, fallbackType = 3, score = 6000)
        val hankakuKataCand = kanaFormCandidate(input, halfWidth = true, fallbackType = 3, score = 6000)

        val englishDeferred = if (variant == EntrypointVariant.WITHOUT_PREDICTION) {
            getEnglishConversionCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
                prefixMode = false,
                blockForGrammar = predictionConfig.blockForEnglishGrammar,
            )
        } else {
            getEnglishConversionCandidates(
                input = input,
                enableTypoCorrection = enableTypoCorrectionQwertyEnglish,
                enablePrediction = predictionConfig.englishPredictionEnabled,
                prefixMode = true,
                blockForGrammar = predictionConfig.blockForEnglishGrammar,
            )
        }
        val englishZenkaku = buildEnglishZenkakuCandidates(
            input = input,
            includeHalfWidthLiteralCaseVariants = (variant == EntrypointVariant.PREDICTION && !bunsetsu),
        )
        val englishCombinedSorted: List<Candidate> = when {
            englishDeferred.isEmpty() && englishZenkaku.isEmpty() -> emptyList()
            englishZenkaku.isEmpty() && englishDeferred.size <= 1 -> englishDeferred
            englishDeferred.isEmpty() && englishZenkaku.size <= 1 -> englishZenkaku
            else -> ArrayList<Candidate>(englishDeferred.size + englishZenkaku.size).apply {
                if (englishDeferred.isNotEmpty()) addAll(englishDeferred)
                if (englishZenkaku.isNotEmpty()) addAll(englishZenkaku)
                sortWith(SCORE_ASC_COMPARATOR)
            }
        }

        val nativeGroups = tryCollectNativePostLatticeGroups(
            input = input,
            bunsetsu = bunsetsu,
            omitSysPred = (variant == EntrypointVariant.WITHOUT_PREDICTION),
            classifiedPredOnly = false,
            classifiedExactOnly = false,
            enabledCategories = enabledDictionaryCategories,
            predictionConfig = predictionConfig,
        )

        val emojiList: List<Candidate>
        val emoticonList: List<Candidate>
        val symbolList: List<Candidate>
        val singleKanjiList: List<Candidate>
        val symbolHalfWidthList: List<Candidate>

        if (nativeGroups != null) {
            emojiList = nativeGroups.emoji ?: emptyList()
            emoticonList = nativeGroups.emoticon ?: emptyList()
            symbolList = nativeGroups.symbol ?: emptyList()
            singleKanjiList = nativeGroups.singleKanji ?: emptyList()
            symbolHalfWidthList = nativeGroups.halfWidthSymbol ?: emptyList()
        } else {
            val emojiPrefixes = deferredPredictionEmojiSymbols(
                input = input,
                yomiTrie = emojiYomiTrie,
                succinctBitVector = emojiSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
                enabled = predictionConfig.showEmojiCandidates,
            )
            val emoticonPrefixes = deferredPredictionEmojiSymbols(
                input = input,
                yomiTrie = emoticonYomiTrie,
                succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
                enabled = predictionConfig.showEmoticonCandidates,
            )
            val symbolPrefixes = deferredPredictionEmojiSymbols(
                input = input,
                yomiTrie = symbolYomiTrie,
                succinctBitVector = symbolSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
                enabled = predictionConfig.showSymbolCandidates,
            )
            emojiList = deferredFromDictionarySymbols(
                input = input,
                commonPrefixListString = emojiPrefixes,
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
            emoticonList = deferredFromDictionarySymbols(
                input = input,
                commonPrefixListString = emoticonPrefixes,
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
            symbolList = deferredFromDictionarySymbols(
                input = input,
                commonPrefixListString = symbolPrefixes,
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
            singleKanjiList = deferredFromDictionarySingleKanji(
                input = input,
                yomiTrie = singleKanjiYomiTrie,
                tokenArray = singleKanjiTokenArray,
                tangoTrie = singleKanjiTangoTrie,
                succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
                type = 7,
            )
            symbolHalfWidthList = deferredHalfWidthSymbolCandidates(
                input = input,
                predictionConfig = predictionConfig,
            )
        }

        if (input.length == 1) {
            val emojiEmoticonLen1: List<Candidate> = if (emojiList.isEmpty() && emoticonList.isEmpty()) {
                emptyList()
            } else if (variant == EntrypointVariant.PREDICTION) {
                ArrayList<Candidate>(emojiList.size + emoticonList.size).apply {
                    if (emojiList.isNotEmpty()) addAll(emojiList)
                    if (emoticonList.isNotEmpty()) addAll(emoticonList)
                    if (size > 1) sortWith(SCORE_ASC_COMPARATOR)
                }
            } else if (emoticonList.isEmpty()) {
                emojiList
            } else if (emojiList.isEmpty()) {
                emoticonList
            } else {
                ArrayList<Candidate>(emojiList.size + emoticonList.size).apply {
                    addAll(emojiList)
                    addAll(emoticonList)
                }
            }
            val totalLen1 = nBestCandidates.size + englishCombinedSorted.size + 3 +
                emojiEmoticonLen1.size + symbolList.size + symbolHalfWidthList.size + singleKanjiList.size
            val oneLetterList = ArrayList<Candidate>(totalLen1)
            if (nBestCandidates.isNotEmpty()) {
                oneLetterList.addAll(nBestCandidates)
                if (oneLetterList.size > 1) oneLetterList.sortWith(SCORE_ASC_COMPARATOR)
            }
            if (englishCombinedSorted.isNotEmpty()) oneLetterList.addAll(englishCombinedSorted)
            oneLetterList.add(hiraCand)
            oneLetterList.add(zenkakuKataCand)
            oneLetterList.add(hankakuKataCand)
            if (emojiEmoticonLen1.isNotEmpty()) oneLetterList.addAll(emojiEmoticonLen1)
            if (symbolList.isNotEmpty()) oneLetterList.addAll(symbolList)
            if (symbolHalfWidthList.isNotEmpty()) oneLetterList.addAll(symbolHalfWidthList)
            if (singleKanjiList.isNotEmpty()) oneLetterList.addAll(singleKanjiList)
            return Triple(oneLetterList, nBestCandidates.size, nativeGroups)
        }

        conversionContext.ensureActive()

        val predictiveSearchResult: List<Candidate>
        val yomiPartList: List<Candidate>
        val readingCorrectionList: List<Candidate>
        val kotowazaList: List<Candidate>
        val classifiedCandidates: List<Candidate>

        if (nativeGroups != null) {
            predictiveSearchResult = nativeGroups.sysPred ?: emptyList()
            yomiPartList = emptyList()
            readingCorrectionList = nativeGroups.readingCorrection ?: emptyList()
            kotowazaList = nativeGroups.kotowaza ?: emptyList()
            classifiedCandidates = nativeGroups.classifiedPred ?: emptyList()
        } else {
            val yomiPartOfDeferred = if (input.length > 16) {
                emptyList()
            } else {
                systemYomiTrie.commonPrefixSearch(
                    str = input,
                    succinctBitVector = systemSuccinctBitVectorLBSYomi,
                ).asReversed()
            }
            val rcPrefixes = if (readingCorrectionDictionaryEnabled &&
                predictionConfig.japanesePredictionEnabled &&
                predictionConfig.readingCorrectionEnabled
            ) {
                deferredPrediction(
                    input = input,
                    yomiTrie = readingCorrectionYomiTrie,
                    succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                    predictionConfig = predictionConfig,
                )
            } else {
                emptyList()
            }
            val ktPrefixes = if (kotowazaDictionaryEnabled &&
                predictionConfig.japanesePredictionEnabled &&
                predictionConfig.proverbEnabled
            ) {
                deferredPrediction(
                    input = input,
                    yomiTrie = kotowazaYomiTrie,
                    succinctBitVector = kotowazaSuccinctBitVectorLBSYomi,
                    predictionConfig = predictionConfig,
                )
            } else {
                emptyList()
            }
            predictiveSearchResult = if (variant == EntrypointVariant.WITHOUT_PREDICTION) {
                emptyList()
            } else {
                buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)
            }
            yomiPartList = buildSystemYomiPartCandidates(
                input = input,
                yomiPartOfDeferred = yomiPartOfDeferred,
            )
            readingCorrectionList = rcPrefixes.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(yomi, readingCorrectionSuccinctBitVectorLBSYomi),
                    readingCorrectionSuccinctBitVectorIsLeafYomi,
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId,
                    readingCorrectionSuccinctBitVectorTokenArray,
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId,
                                readingCorrectionSuccinctBitVectorTangoLBS,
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
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()],
                    )
                }
            }
            kotowazaList = ktPrefixes.flatMap { yomi ->
                val termId = kotowazaYomiTrie.getTermIdShortArray(
                    kotowazaYomiTrie.getNodeIndex(yomi, kotowazaSuccinctBitVectorLBSYomi),
                    kotowazaSuccinctBitVectorIsLeafYomi,
                )
                kotowazaTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId,
                    kotowazaSuccinctBitVectorTokenArray,
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> kotowazaTangoTrie.getLetterShortArray(
                                it.nodeId,
                                kotowazaSuccinctBitVectorTangoLBS,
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
                        rightId = kotowazaTokenArray.rightIds[it.posTableIndex.toInt()],
                    )
                }
            }
            classifiedCandidates = getClassifiedCandidates(input, enabledDictionaryCategories, predictionConfig)
        }

        val listOfDictionaryToday = createTemporalDictionaryCandidates(input)
        val convertYearToEra = if (input.isNotEmpty() && isYearNenInput(input)) {
            val year = input.removeSuffix("ねん").toIntOrNull()
            if (year != null) createCandidatesForEra(year, input) else emptyList()
        } else {
            emptyList()
        }
        val numbersDeferred = generateNumberCandidates(
            input = input,
            showSymbolCandidates = predictionConfig.showSymbolCandidates,
        )

        conversionContext.ensureActive()

        val includePred = (variant != EntrypointVariant.WITHOUT_PREDICTION)
        val primaryCount = nBestCandidates.size + readingCorrectionList.size +
            (if (includePred) predictiveSearchResult.size else 0) +
            classifiedCandidates.size + listOfDictionaryToday.size + numbersDeferred.size + convertYearToEra.size

        val emojiEmoticonSorted: List<Candidate> = when {
            emojiList.isEmpty() && emoticonList.isEmpty() -> emptyList()
            emoticonList.isEmpty() && emojiList.size <= 1 -> emojiList
            emojiList.isEmpty() && emoticonList.size <= 1 -> emoticonList
            else -> ArrayList<Candidate>(emojiList.size + emoticonList.size).apply {
                if (emojiList.isNotEmpty()) addAll(emojiList)
                if (emoticonList.isNotEmpty()) addAll(emoticonList)
                sortWith(SCORE_ASC_COMPARATOR)
            }
        }

        val yomiPartCount = nativeGroups?.yomiPartTotalSize ?: yomiPartList.size
        val estimatedTotal = primaryCount + kotowazaList.size + symbolHalfWidthList.size +
            englishCombinedSorted.size + emojiEmoticonSorted.size + symbolList.size +
            3 + yomiPartCount + singleKanjiList.size + 4

        val assembled = ArrayList<Candidate>(estimatedTotal)
        if (nBestCandidates.isNotEmpty()) assembled.addAll(nBestCandidates)
        if (readingCorrectionList.isNotEmpty()) assembled.addAll(readingCorrectionList)
        if (includePred && predictiveSearchResult.isNotEmpty()) assembled.addAll(predictiveSearchResult)
        if (classifiedCandidates.isNotEmpty()) assembled.addAll(classifiedCandidates)
        if (listOfDictionaryToday.isNotEmpty()) assembled.addAll(listOfDictionaryToday)
        if (numbersDeferred.isNotEmpty()) assembled.addAll(numbersDeferred)
        if (convertYearToEra.isNotEmpty()) assembled.addAll(convertYearToEra)

        if (assembled.size > 1) {
            if (bunsetsu) {
                if (systemNgramMatchedCandidates.isEmpty()) {
                    assembled.sortWith(SCORE_STRING_COMPARATOR)
                } else {
                    assembled.sortWith(
                        Comparator { a, b ->
                            val ma = a.string in systemNgramMatchedCandidates
                            val mb = b.string in systemNgramMatchedCandidates
                            if (ma != mb) return@Comparator if (ma) -1 else 1
                            val sc = a.score.compareTo(b.score)
                            if (sc != 0) sc else a.string.compareTo(b.string)
                        }
                    )
                }
            } else {
                assembled.sortWith(STANDALONE_SCORE_STRING_COMPARATOR)
            }
            if (!hasLeftContext) {
                preferIntactVerbHead(assembled, input, systemNgramMatchedCandidates)
            }
        }

        val englishReadingDeferred = if (nativeGroups != null) {
            val rawTokens = nativeGroups.rawEnglishReading
            if (rawTokens.isNullOrEmpty()) emptyList() else expandEnglishReadingRawTokens(rawTokens, assembled)
        } else {
            expandEnglishReadingRawTokens(exactEnglishReadingTokens(input), assembled)
        }

        if (englishReadingDeferred.isNotEmpty()) assembled.addAll(englishReadingDeferred)
        appendEnglishReadingBeforeParticle(
            input, zenkakuKataCand.string, nBestCandidates.firstOrNull(), assembled, candidateSegmentCollector,
        )
        when (variant) {
            EntrypointVariant.ORIGINAL -> {
                if (kotowazaList.isNotEmpty()) assembled.addAll(kotowazaList)
                if (symbolHalfWidthList.isNotEmpty()) assembled.addAll(symbolHalfWidthList)
                if (englishCombinedSorted.isNotEmpty()) assembled.addAll(englishCombinedSorted)
                if (emojiEmoticonSorted.isNotEmpty()) assembled.addAll(emojiEmoticonSorted)
                if (symbolList.isNotEmpty()) assembled.addAll(symbolList)
                assembled.add(hiraCand)
                assembled.add(zenkakuKataCand)
                assembled.add(hankakuKataCand)
                if (nativeGroups != null) nativeGroups.appendYomiPartTo(assembled) else if (yomiPartList.isNotEmpty()) assembled.addAll(yomiPartList)
                if (singleKanjiList.isNotEmpty()) assembled.addAll(singleKanjiList)
            }
            EntrypointVariant.PREDICTION -> {
                if (kotowazaList.isNotEmpty()) assembled.addAll(kotowazaList)
                if (symbolHalfWidthList.isNotEmpty()) assembled.addAll(symbolHalfWidthList)
                if (englishCombinedSorted.isNotEmpty()) assembled.addAll(englishCombinedSorted)
                if (emojiEmoticonSorted.isNotEmpty()) assembled.addAll(emojiEmoticonSorted)
                assembled.add(hiraCand)
                assembled.add(zenkakuKataCand)
                assembled.add(hankakuKataCand)
                if (nativeGroups != null) nativeGroups.appendYomiPartTo(assembled) else if (yomiPartList.isNotEmpty()) assembled.addAll(yomiPartList)
                if (symbolList.isNotEmpty()) assembled.addAll(symbolList)
                if (singleKanjiList.isNotEmpty()) assembled.addAll(singleKanjiList)
            }
            EntrypointVariant.WITHOUT_PREDICTION -> {
                if (englishCombinedSorted.isNotEmpty()) assembled.addAll(englishCombinedSorted)
                if (symbolHalfWidthList.isNotEmpty()) assembled.addAll(symbolHalfWidthList)
                if (emojiEmoticonSorted.isNotEmpty()) assembled.addAll(emojiEmoticonSorted)
                if (symbolList.isNotEmpty()) assembled.addAll(symbolList)
                if (kotowazaList.isNotEmpty()) assembled.addAll(kotowazaList)
                assembled.add(hiraCand)
                assembled.add(zenkakuKataCand)
                assembled.add(hankakuKataCand)
                if (nativeGroups != null) nativeGroups.appendYomiPartTo(assembled) else if (yomiPartList.isNotEmpty()) assembled.addAll(yomiPartList)
                if (singleKanjiList.isNotEmpty()) assembled.addAll(singleKanjiList)
            }
        }
        return Triple(assembled, primaryCount, nativeGroups)
    }

    // Both lattice backends can admit a case particle + verb in place of an
    // initial kana verb. When the rest of the phrase has spelling alternatives,
    // keep those intact readings together before the competing segmentation.
    // Only reorder adjacent system conversions, without changing search costs.
    private fun preferIntactVerbHead(
        candidates: MutableList<Candidate>,
        input: String,
        ngramMatches: Set<String>,
    ) {
        if (candidates.size < 3) return
        val table = posClassTableForCurrentDictionary() ?: return
        val first = candidates.first()
        val firstFlags = table.flagsFor(first.leftId?.toInt() ?: return)
        if (firstFlags and PosClassFlags.VERB_INDEPENDENT == 0L) return
        fun eligible(c: Candidate) = c.type == CANDIDATE_TYPE_CONVERSION && c.correctionMask == 0 &&
            c.yomi == input && c.effectiveLength == input.length && c.dictionaryOrigins.isEmpty() &&
            !c.standaloneUnigramMatched && c.string !in ngramMatches && c.rightId == first.rightId
        if (!eligible(first)) return
        val head = first.string.takeWhile { it in 'ぁ'..'ゖ' }
        if (head.isEmpty() || head.length == first.string.length || !input.startsWith(head)) return
        val tail = first.string.substring(head.length)
        var index = 1
        while (index < candidates.lastIndex) {
            val split = candidates[index]
            if (!eligible(split)) return
            if (split.leftId == first.leftId && split.string.startsWith(head)) {
                index++
                continue
            }
            val flags = table.flagsFor(split.leftId?.toInt() ?: return)
            if (flags and PosClassFlags.CASE_PARTICLE == 0L || !split.string.endsWith(tail)) return
            val boundary = split.string.commonPrefixWith(head).length
            if (boundary !in 1 until head.length || boundary >= split.string.length ||
                split.string[boundary] !in '一'..'鿿'
            ) return
            var end = index
            while (end < candidates.lastIndex) {
                val next = candidates[end + 1]
                if (!eligible(next) || next.leftId != first.leftId || !next.string.startsWith(head)) break
                candidates[end++] = next
            }
            candidates[end] = split
            return
        }
    }

    private fun assemblePostLatticeList(
        hasLeftContext: Boolean,
        variant: EntrypointVariant,
        input: String,
        nBestCandidates: List<Candidate>,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        enableTypoCorrectionQwertyEnglish: Boolean,
        predictionConfig: PredictionConfig,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        conversionContext: kotlin.coroutines.CoroutineContext,
    ): List<Candidate> {
        val (assembled, primaryCount, nativeGroups) = assemblePostLatticeCore(
            hasLeftContext = hasLeftContext,
            variant = variant,
            candidateSegmentCollector = candidateSegmentCollector,
            bunsetsu = false,
            input = input,
            nBestCandidates = nBestCandidates,
            systemNgramMatchedCandidates = emptySet(),
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            conversionContext = conversionContext,
        )
        if (nativeGroups != null) {
            val preMatches = nativeGroups.classifiedExactMatches
            if (preMatches.isNullOrEmpty()) return assembled
            return ClassifiedExactCandidates.mergePrecomputedMatches(
                input = input,
                candidates = assembled,
                finalMatches = preMatches,
                selectedNodeMatches = nativeGroups.classifiedExactSelectedSysNgram ?: emptySet(),
                candidateSegmentCollector = candidateSegmentCollector,
                primaryCandidateCount = primaryCount,
            )
        }
        return mergeClassifiedExactCandidates(
            input = input,
            candidates = assembled,
            enabledCategories = enabledDictionaryCategories,
            collector = candidateSegmentCollector,
            primaryCandidateCount = primaryCount,
        )
    }

    private fun assemblePostLatticeBunsetsu(
        hasLeftContext: Boolean,
        variant: EntrypointVariant,
        input: String,
        nBestResult: BunsetsuCandidateResult,
        enabledDictionaryCategories: Set<DictionaryCategory>,
        enableTypoCorrectionQwertyEnglish: Boolean,
        predictionConfig: PredictionConfig,
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>?,
        conversionContext: kotlin.coroutines.CoroutineContext,
    ): BunsetsuCandidateResult {
        val (assembled, primaryCount, nativeGroups) = assemblePostLatticeCore(
            hasLeftContext = hasLeftContext,
            variant = variant,
            candidateSegmentCollector = candidateSegmentCollector,
            bunsetsu = true,
            input = input,
            nBestCandidates = nBestResult.candidates,
            systemNgramMatchedCandidates = nBestResult.systemNgramMatchedCandidates,
            enabledDictionaryCategories = enabledDictionaryCategories,
            enableTypoCorrectionQwertyEnglish = enableTypoCorrectionQwertyEnglish,
            predictionConfig = predictionConfig,
            conversionContext = conversionContext,
        )
        val baseBunsetsu = if (input.length == 1) {
            BunsetsuCandidateResult(
                candidates = assembled,
                splitPatterns = nBestResult.splitPatterns,
                splitPatternByCandidateString = nBestResult.splitPatternByCandidateString,
            )
        } else {
            BunsetsuCandidateResult(
                candidates = assembled,
                splitPatterns = nBestResult.splitPatterns,
                splitPatternByCandidateString = nBestResult.splitPatternByCandidateString,
                systemNgramMatchedCandidates = nBestResult.systemNgramMatchedCandidates,
            )
        }
        if (nativeGroups != null) {
            val preMatches = nativeGroups.classifiedExactMatches
            if (preMatches.isNullOrEmpty()) return baseBunsetsu
            return ClassifiedExactCandidates.mergePrecomputedMatches(
                input = input,
                result = baseBunsetsu,
                finalMatches = preMatches,
                selectedNodeMatches = nativeGroups.classifiedExactSelectedSysNgram ?: emptySet(),
                candidateSegmentCollector = candidateSegmentCollector,
                primaryCandidateCount = primaryCount,
            )
        }
        return mergeClassifiedExactCandidates(
            input = input,
            result = baseBunsetsu,
            enabledCategories = enabledDictionaryCategories,
            collector = candidateSegmentCollector,
            primaryCandidateCount = primaryCount,
        )
    }

    private fun mergeClassifiedExactCandidates(
        input: String,
        candidates: List<Candidate>,
        enabledCategories: Set<DictionaryCategory>,
        collector: MutableMap<String, List<CandidateConversionSegment>>?,
        primaryCandidateCount: Int = candidates.size,
    ): List<Candidate> {
        if (input.isEmpty() || enabledCategories.isEmpty()) return candidates
        val nativeExact = tryCollectNativePostLatticeGroups(
            input = input,
            bunsetsu = false,
            omitSysPred = true,
            classifiedPredOnly = false,
            classifiedExactOnly = true,
            enabledCategories = enabledCategories,
            predictionConfig = DEFAULT_PREDICTION_CONFIG,
        )
        if (nativeExact != null) {
            val preMatches = nativeExact.classifiedExactMatches
            if (preMatches.isNullOrEmpty()) return candidates
            return ClassifiedExactCandidates.mergePrecomputedMatches(
                input = input,
                candidates = candidates,
                finalMatches = preMatches,
                selectedNodeMatches = nativeExact.classifiedExactSelectedSysNgram ?: emptySet(),
                candidateSegmentCollector = collector,
                primaryCandidateCount = primaryCandidateCount,
            )
        }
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
        if (input.isEmpty() || enabledCategories.isEmpty()) return result
        val nativeExact = tryCollectNativePostLatticeGroups(
            input = input,
            bunsetsu = true,
            omitSysPred = true,
            classifiedPredOnly = false,
            classifiedExactOnly = true,
            enabledCategories = enabledCategories,
            predictionConfig = DEFAULT_PREDICTION_CONFIG,
        )
        if (nativeExact != null) {
            val preMatches = nativeExact.classifiedExactMatches
            if (preMatches.isNullOrEmpty()) return result
            return ClassifiedExactCandidates.mergePrecomputedMatches(
                input = input,
                result = result,
                finalMatches = preMatches,
                selectedNodeMatches = nativeExact.classifiedExactSelectedSysNgram ?: emptySet(),
                candidateSegmentCollector = collector,
                primaryCandidateCount = primaryCandidateCount,
            )
        }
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

    private fun isGuaranteedZeroEnglishConversionInput(input: String): Boolean {
        if (input.isEmpty()) return true
        for (i in 0 until input.length) {
            val code = input[i].code
            if ((code in 0x3041..0x3096) ||
                (code in 0x30A1..0x30FA) ||
                (code in 0x4E00..0x9FFF) ||
                code == 0x30FC ||
                code == 0x3001 ||
                code == 0x3002
            ) {
                return true
            }
        }
        return false
    }

    private fun getEnglishConversionCandidates(
        input: String,
        enableTypoCorrection: Boolean = false,
        enablePrediction: Boolean,
        prefixMode: Boolean,
        blockForGrammar: Boolean = true,
    ): List<Candidate> {
        if (isGuaranteedZeroEnglishConversionInput(input) || isPureKanaWithoutAsciiOrFullWidthAscii(input)) {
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
        var hasKana = false
        if (halfWidth) {
            for (i in 0 until text.length) {
                if (text[i] in '\uFF66'..'\uFF9D') {
                    hasKana = true
                    break
                }
            }
        } else {
            for (i in 0 until text.length) {
                val c = text[i]
                if (c in '\u30A1'..'\u30FA' || c in '\u30FD'..'\u30FF' || c in '\u31F0'..'\u31FF') {
                    hasKana = true
                    break
                }
                if (c.code > 0x007F && c !in '\u3040'..'\u309F' && c !in '\uFF66'..'\uFF9F' &&
                    Character.UnicodeScript.of(c.code) == Character.UnicodeScript.KATAKANA
                ) {
                    hasKana = true
                    break
                }
            }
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

    private fun deferredHalfWidthSymbolCandidates(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        if (
            !predictionConfig.showSymbolCandidates ||
            input.isEmpty() ||
            !input.all { !it.isLetterOrDigit() && !it.isWhitespace() }
        ) {
            return emptyList()
        }
        return deferredFromDictionary(
            inputLength = input.length,
            commonPrefixListString = listOf(input.convertFullWidthToHalfWidth()),
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 21,
        )
    }

    private fun deferredFromDictionary(
        inputLength: Int,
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
                        length = inputLength.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
                        score = wordCost.toInt(),
                        leftId = tokenArray.leftIds[posTableIndex.toInt()],
                        rightId = tokenArray.rightIds[posTableIndex.toInt()],
                        fullLength = inputLength,
                    ).withSymbolWidthType()
                )
            }
        }
    }

    private fun expandEnglishReadingRawTokens(
        rawTokens: List<Candidate>,
        existingCandidates: Iterable<Candidate>,
    ): List<Candidate> {
        if (rawTokens.isEmpty()) return emptyList()
        val existingStrings = HashSet<String>(32)
        for (c in existingCandidates) existingStrings.add(c.string)
        return buildList {
            fun addCandidate(candidate: Candidate) {
                if (existingStrings.add(candidate.string)) add(candidate)
            }
            for (candidate in rawTokens) {
                addCandidate(candidate)
                if (candidate.string.none { it in 'A'..'Z' || it in 'a'..'z' }) continue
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
        }
    }

    // A costly English spelling can be beyond the N-best cutoff even when the winning
    // path is its exact katakana reading plus a particle. Keep that spelling as a
    // secondary candidate without widening the search or promoting unrelated paths.
    private fun appendEnglishReadingBeforeParticle(
        input: String,
        katakana: String,
        best: Candidate?,
        candidates: MutableList<Candidate>,
        segments: MutableMap<String, List<CandidateConversionSegment>>?,
    ) {
        if (englishReadingDictionary == null || input.length < 3 || best == null) return
        val end = input.lastIndex
        if (best.correctionMask != 0 || best.effectiveLength != input.length ||
            best.string.length != input.length || best.string.last() != input.last() ||
            best.string.first() !in 'ァ'..'ヺ' || !best.string.regionMatches(0, katakana, 0, end)
        ) return
        val rightId = best.rightId ?: return
        val flags = posClassTableForCurrentDictionary()?.flagsFor(rightId.toInt()) ?: return
        if ((flags and PosClassFlags.PARTICLE) == 0L) return

        val particle = input.last().toString()
        for (word in exactEnglishReadingTokens(input.substring(0, end))) {
            val text = word.string + particle
            if (candidates.any { it.string == text }) continue
            val parts = listOf(
                CandidateConversionSegment(0, end, word.string),
                CandidateConversionSegment(end, input.length, particle),
            )
            candidates.add(
                word.copy(
                    string = text,
                    commitText = text,
                    length = input.length.toUByte(),
                    fullLength = input.length,
                    rightId = rightId,
                    score = maxOf(word.score, best.score + 1),
                    conversionSegments = parts,
                )
            )
            segments?.put(text, parts)
        }
    }

    private fun exactEnglishReadingTokens(input: String): List<Candidate> {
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
        val rawTokens = ArrayList<Candidate>(4)
        dictionary.tokenArray.forEachDictionaryByYomiTermIdShortArray(
            termId,
            dictionary.succinctBitVectorTokenArray,
        ) { posTableIndex, wordCost, nodeId ->
            rawTokens.add(
                Candidate(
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
                    leftId = boxPosShort(dictionary.tokenArray.leftIds[posTableIndex.toInt()]),
                    rightId = boxPosShort(dictionary.tokenArray.rightIds[posTableIndex.toInt()]),
                )
            )
        }
        return rawTokens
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
            categories.isEmpty() ||
            !predictionConfig.japanesePredictionEnabled ||
            !predictionConfig.externalMozcEnabled ||
            input.length < predictionConfig.normalizedMinimumInputLength ||
            input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH
        ) return emptyList()
        val nativePred = tryCollectNativePostLatticeGroups(
            input = input,
            bunsetsu = false,
            omitSysPred = true,
            classifiedPredOnly = true,
            classifiedExactOnly = false,
            enabledCategories = categories,
            predictionConfig = predictionConfig,
        )
        if (nativePred != null) {
            return nativePred.classifiedPred ?: emptyList()
        }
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

    companion object {
        private val EMPTY_DECODED_POST_LATTICE_GROUPS = DecodedPostLatticeGroups()
        private val DEFAULT_PREDICTION_CONFIG = PredictionConfig()
        private val BOXED_POS_SHORTS: Array<Short?> = Array(4096) { it.toShort() }
        private val SINGLETON_CATEGORY_SETS: Array<Set<DictionaryCategory>> =
            Array(DictionaryCategory.entries.size) { java.util.Collections.singleton(DictionaryCategory.entries[it]) }
        private val ORIGIN_SET_LEARNED: Set<com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin> =
            java.util.Collections.singleton(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.LEARNED_DICTIONARY)
        private val ORIGIN_SET_USER: Set<com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin> =
            java.util.Collections.singleton(com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.USER_DICTIONARY)
        private val ORIGIN_SET_BOTH: Set<com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin> =
            setOf(
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.LEARNED_DICTIONARY,
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin.USER_DICTIONARY,
            )
        private val SCORE_ASC_COMPARATOR = Comparator<Candidate> { a, b -> a.score.compareTo(b.score) }
        private val SCORE_STRING_COMPARATOR = Comparator<Candidate> { a, b ->
            val sc = a.score.compareTo(b.score)
            if (sc != 0) sc else a.string.compareTo(b.string)
        }
        private val STANDALONE_SCORE_STRING_COMPARATOR = Comparator<Candidate> { a, b ->
            val sa = a.standaloneUnigramMatched
            val sb = b.standaloneUnigramMatched
            if (sa != sb) return@Comparator if (sa) -1 else 1
            val sc = a.score.compareTo(b.score)
            if (sc != 0) sc else a.string.compareTo(b.string)
        }
        private val SLOT_INDEX_BY_CATEGORY_ORDINAL: IntArray =
            IntArray(DictionaryCategory.entries.size) { -1 }.also { arr ->
                ClassifiedDictionaries.all.forEachIndexed { slotIdx, spec ->
                    arr[spec.category.ordinal] = slotIdx
                }
            }

        private fun boxPosShort(id: Short): Short? {
            val v = id.toInt()
            return if (v in 0 until 4096) BOXED_POS_SHORTS[v] else id
        }

        private fun charRangeEquals(buf: CharArray, offA: Int, offB: Int, len: Int): Boolean {
            for (k in 0 until len) {
                if (buf[offA + k] != buf[offB + k]) return false
            }
            return true
        }

        private fun charArraySliceEquals(bufA: CharArray, offA: Int, bufB: CharArray, offB: Int, len: Int): Boolean {
            for (k in 0 until len) {
                if (bufA[offA + k] != bufB[offB + k]) return false
            }
            return true
        }

        private fun intRangeEquals(buf: IntArray, offA: Int, offB: Int, len: Int): Boolean {
            for (k in 0 until len) {
                if (buf[offA + k] != buf[offB + k]) return false
            }
            return true
        }

        private fun slotIndexForCategory(category: DictionaryCategory): Int {
            val ord = category.ordinal
            return if (ord in SLOT_INDEX_BY_CATEGORY_ORDINAL.indices) {
                SLOT_INDEX_BY_CATEGORY_ORDINAL[ord]
            } else {
                -1
            }
        }

        // Static opener builders so WeakHashMap<Any, EngineBundleEntry> values NEVER capture `this: KanaKanjiEngine`.
        private fun loadTripleDictionaryStatic(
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

        private fun loadOptionalTripleDictionaryStatic(
            reader: DictionaryBinaryReader,
            category: DictionaryCategory,
            loadableStates: Set<DictionaryCategoryLoadState>,
        ): TripleDictionaryData? =
            if (reader.resolveCategoryLoadState(category) in loadableStates) {
                loadTripleDictionaryStatic(reader, category)
            } else {
                null
            }

        private fun dictHandleInWriteLock(tr: TripleDictionaryData?): Long {
            if (tr == null) return 0L
            return com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
                .getOrCreateDictHandleInWriteLock(
                    tr.yomiTrie,
                    tr.tangoTrie,
                    tr.tokenArray,
                    tr.succinctBitVectorLBSYomi,
                    tr.succinctBitVectorIsLeafYomi,
                    tr.succinctBitVectorTokenArray,
                    tr.succinctBitVectorTangoLBS,
                )
        }

        private fun buildKds2BundleOpener(
            reader: DictionaryBinaryReader?,
            isMozcActive: Boolean,
            coreTriples: Array<TripleDictionaryData?>,
            coreCats: Array<DictionaryCategory>,
            disabledMask: Int,
        ): () -> com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization = opener@{
            val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            if (reader != null && isMozcActive && reader.hasActiveBundledCoreCategory()) {
                val customPos = reader.loadCustomPosTableOverrideOrNull()
                var mappedPinned: ArrayList<Any>? = null
                var mappedEmbedded: LongArray? = null
                val mappedHandle = reader.openBundledSystemMmapDescriptor()?.use { desc ->
                    var anyOverride = false
                    val ovHandles = LongArray(8)
                    val pinned = ArrayList<Any>(4)
                    for (k in 0 until 8) {
                        if (reader.shouldUseOverrideCategory(coreCats[k])) {
                            val tr = coreTriples[k]
                            val h = dictHandleInWriteLock(tr)
                            ovHandles[k] = h
                            if (h != 0L && tr != null) {
                                anyOverride = true
                                pinned.add(tr)
                            }
                        }
                    }
                    if (anyOverride) {
                        mappedPinned = pinned
                        mappedEmbedded = ovHandles.filter { it != 0L }.toLongArray()
                    }
                    bridge.nativeCreateKds2Bundle(
                        fd = desc.fd,
                        offset = desc.offset,
                        length = desc.length,
                        overrideLeftIds = customPos?.first,
                        overrideRightIds = customPos?.second,
                        overrideHandles = if (anyOverride) ovHandles else null,
                        disabledMask = disabledMask,
                    )
                } ?: 0L
                if (mappedHandle != 0L) {
                    return@opener com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization(
                        handle = mappedHandle,
                        pinnedOwners = mappedPinned,
                        embeddedDictHandles = mappedEmbedded,
                        hasMappedPos = true,
                    )
                }
            }
            val pinned = ArrayList<Any>(8)
            val allOvHandles = LongArray(8) { k ->
                if (((disabledMask ushr k) and 1) != 0) {
                    0L
                } else {
                    val tr = coreTriples[k]
                    val h = dictHandleInWriteLock(tr)
                    if (h != 0L && tr != null) pinned.add(tr)
                    h
                }
            }
            val h = bridge.nativeCreateKds2Bundle(
                fd = -1,
                offset = 0L,
                length = 0L,
                overrideLeftIds = null,
                overrideRightIds = null,
                overrideHandles = allOvHandles,
                disabledMask = disabledMask,
            )
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization(
                handle = h,
                pinnedOwners = pinned.ifEmpty { null },
                embeddedDictHandles = allOvHandles.filter { it != 0L }.toLongArray().takeIf { it.isNotEmpty() },
            )
        }

        private fun buildKdc1ReaderOpener(
            reader: DictionaryBinaryReader,
            loadableStates: Set<DictionaryCategoryLoadState>,
            slotIds: Array<String>,
            slotCatOrdinals: ShortArray,
            disabledFlags: ByteArray,
            userOverrideTriples: Array<TripleDictionaryData?>,
            litSlotArr: IntArray?,
            litNidArr: IntArray?,
            litReadArr: Array<String>?,
            litSurfArr: Array<String>?,
        ): ((() -> com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.Kds2LiveInfo) -> com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization) = opener@{ kds2Provider ->
            val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            val specs = ClassifiedDictionaries.all
            val numSlots = slotIds.size
            val customPos = reader.loadCustomPosTableOverrideOrNull()
            var mappedPinned: ArrayList<Any>? = null
            var mappedEmbedded: LongArray? = null
            var boundKds2ForPos = 0L
            val mappedHandle = reader.openBundledClassifiedMmapDescriptor()?.use { desc ->
                var anyUserOv = false
                val ovHandles = LongArray(numSlots)
                val pinned = ArrayList<Any>(4)
                for (i in 0 until numSlots) {
                    val tr = userOverrideTriples[i]
                    if (tr != null) {
                        val h = dictHandleInWriteLock(tr)
                        ovHandles[i] = h
                        if (h != 0L) {
                            anyUserOv = true
                            pinned.add(tr)
                        }
                    }
                }
                if (anyUserOv) {
                    mappedPinned = pinned
                    mappedEmbedded = ovHandles.filter { it != 0L }.toLongArray()
                }
                // Query live KDS2 handle/hasMappedPos AFTER dictHandleInWriteLock calls complete so
                // any cache eviction/invalidation during override materialization cannot dangle kds2.
                val liveKds2 = kds2Provider()
                val useSharedKds2Pos = customPos == null && liveKds2.handle != 0L && liveKds2.hasMappedPos
                val posPair = customPos ?: if (!useSharedKds2Pos) reader.loadBundledPosTable() else null
                val effectiveKds2 = if (useSharedKds2Pos) liveKds2.handle else 0L
                boundKds2ForPos = effectiveKds2
                bridge.nativeCreateKdc1ClassifiedBundle(
                    fd = desc.fd,
                    offset = desc.offset,
                    length = desc.length,
                    kds2Handle = effectiveKds2,
                    overrideLeftIds = posPair?.first,
                    overrideRightIds = posPair?.second,
                    slotIds = slotIds,
                    slotCatOrdinals = slotCatOrdinals,
                    slotOverrideHandles = if (anyUserOv) ovHandles else null,
                    slotDisabledFlags = disabledFlags,
                    litSlotIndices = litSlotArr,
                    litNodeIds = litNidArr,
                    litReadings = litReadArr,
                    litSurfaces = litSurfArr,
                )
            } ?: 0L
            if (mappedHandle != 0L) {
                return@opener com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization(
                    handle = mappedHandle,
                    pinnedOwners = mappedPinned,
                    embeddedDictHandles = mappedEmbedded,
                    boundKds2Handle = boundKds2ForPos,
                )
            }

            val fallbackPinned = ArrayList<Any>(numSlots)
            val fallbackOvHandles = LongArray(numSlots) { i ->
                if (disabledFlags[i].toInt() != 0) {
                    0L
                } else {
                    val tr = userOverrideTriples[i] ?: runCatching {
                        loadOptionalTripleDictionaryStatic(reader, specs[i].category, loadableStates)
                    }.getOrNull()
                    val h = dictHandleInWriteLock(tr)
                    if (h != 0L && tr != null) {
                        fallbackPinned.add(tr)
                    }
                    h
                }
            }
            val fallbackHandle = bridge.nativeCreateKdc1ClassifiedBundle(
                fd = -1,
                offset = 0L,
                length = 0L,
                kds2Handle = 0L,
                overrideLeftIds = null,
                overrideRightIds = null,
                slotIds = slotIds,
                slotCatOrdinals = slotCatOrdinals,
                slotOverrideHandles = fallbackOvHandles,
                slotDisabledFlags = disabledFlags,
                litSlotIndices = litSlotArr,
                litNodeIds = litNidArr,
                litReadings = litReadArr,
                litSurfaces = litSurfArr,
            )
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization(
                handle = fallbackHandle,
                pinnedOwners = fallbackPinned.ifEmpty { null },
                embeddedDictHandles = fallbackOvHandles.filter { it != 0L }.toLongArray().takeIf { it.isNotEmpty() },
            )
        }

        private fun buildKdc1MapOpener(
            slotIds: Array<String>,
            slotCatOrdinals: ShortArray,
            disabledFlags: ByteArray,
            triples: Array<TripleDictionaryData?>,
            litSlotArr: IntArray?,
            litNidArr: IntArray?,
            litReadArr: Array<String>?,
            litSurfArr: Array<String>?,
        ): ((() -> com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.Kds2LiveInfo) -> com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization) = { _ ->
            val bridge = com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
            val numSlots = slotIds.size
            val pinned = ArrayList<Any>(numSlots)
            val ovHandles = LongArray(numSlots) { i ->
                val tr = triples[i]
                val h = dictHandleInWriteLock(tr)
                if (h != 0L && tr != null) pinned.add(tr)
                h
            }
            val h = bridge.nativeCreateKdc1ClassifiedBundle(
                fd = -1,
                offset = 0L,
                length = 0L,
                kds2Handle = 0L,
                overrideLeftIds = null,
                overrideRightIds = null,
                slotIds = slotIds,
                slotCatOrdinals = slotCatOrdinals,
                slotOverrideHandles = ovHandles,
                slotDisabledFlags = disabledFlags,
                litSlotIndices = litSlotArr,
                litNodeIds = litNidArr,
                litReadings = litReadArr,
                litSurfaces = litSurfArr,
            )
            com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge.BundleMaterialization(
                handle = h,
                pinnedOwners = pinned.ifEmpty { null },
                embeddedDictHandles = ovHandles.filter { it != 0L }.toLongArray().takeIf { it.isNotEmpty() },
            )
        }
    }

}
