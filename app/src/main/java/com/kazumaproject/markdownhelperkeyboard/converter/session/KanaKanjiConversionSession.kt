package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NBestCandidateCollector
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_PARTIAL
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateComposer
import com.kazumaproject.markdownhelperkeyboard.converter.date.DateCandidateConfig
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLattice
import com.kazumaproject.markdownhelperkeyboard.kana_typo.SpatialCharPrior
import com.kazumaproject.markdownhelperkeyboard.kana_typo.TypedPredicateBoundary
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ConversionBackend {
    LEGACY,
    INCREMENTAL_SESSION,
}

enum class CandidateQueryMode {
    NO_TAB_DEFAULT,
    PREDICTION,
    CONVERSION,
    EISUKANA,
}

data class KanaKanjiQueryRequest(
    val input: String,
    val mode: CandidateQueryMode,
    val bunsetsuSeparation: Boolean,
    val n: Int,
    val enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
    val userDictionaryRepository: UserDictionaryRepository,
    val learnRepository: LearnRepository?,
    val omissionSearchEnabled: Boolean,
    val typoCorrectionJapaneseFlickEnabled: Boolean,
    val typoCorrectionQwertyEnglishEnabled: Boolean,
    val typoCorrectionOffsetScore: Int,
    val omissionSearchOffsetScore: Int,
    val beamWidth: Int,
    val predictionConfig: PredictionConfig = PredictionConfig(),
    val collectCandidateSegments: Boolean = false,
    val collectChunkLattice: Boolean = false,
    val dateCandidateConfig: DateCandidateConfig = DateCandidateConfig(),
    val spatialPriors: List<SpatialCharPrior?>? = null,
    val expectedRevision: Long = 0L,
    val learningStrength: LearningStrength = LearningStrength.HIGH,
    val hasLeftContext: Boolean = false,
)

data class KanaKanjiQueryResult(
    val candidates: List<Candidate>,
    val bunsetsuResult: BunsetsuCandidateResult? = null,
    val candidateSegmentsByString: Map<String, List<CandidateConversionSegment>> = emptyMap(),
    val bestNBestCandidate: Candidate? = null,
    val nBestSelectionNs: Long? = null,
    val chunkLattice: ChunkLattice? = null,
)

/**
 * Owns mutable lattice/forward-DP state for one InputConnection session.
 *
 * Requests are serialized because GraphBuilder and FindPath mutate the graph nodes while searching.
 * The legacy backend deliberately supplies no session state and therefore keeps the previous engine
 * path.  The incremental backend supplies isolated state that survives candidate-mode changes.
 */
class KanaKanjiConversionSession(
    private val engine: KanaKanjiEngine,
    val backend: ConversionBackend,
) : AutoCloseable {
    private val mutex = Mutex()
    private val verifierMutex = Mutex()
    private val verifierStateLock = Any()
    private var sessionClosed = false
    private var viterbiVerifierState: KanaKanjiEngine.IncrementalSessionState? = null
    private val incrementalState = if (backend == ConversionBackend.INCREMENTAL_SESSION) {
        engine.createIncrementalSessionState()
    } else {
        null
    }

    private var measureNBestSelection = false

    @Volatile
    private var closed: Boolean = false

    val isClosed: Boolean
        get() = closed

    override fun close() {
        closed = true
        val verifierToClose = synchronized(verifierStateLock) {
            sessionClosed = true
            val existing = viterbiVerifierState
            viterbiVerifierState = null
            existing
        }
        verifierToClose?.close()
        incrementalState?.close()
    }

    /**
     * Runs Viterbi N-best verification using an isolated, session-owned [KanaKanjiEngine.IncrementalSessionState]
     * so Layer B reading candidates reuse C++ resident session prefix state without polluting the main
     * typing lattice and are deterministically closed with this session (zero native handle leaks).
     */
    suspend fun queryViterbiNBestOnly(
        input: String,
        n: Int,
        enabledDictionaryCategories: Set<DictionaryCategory> = emptySet(),
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        learningStrength: LearningStrength = LearningStrength.HIGH,
        isOmissionSearchEnable: Boolean = false,
        enableTypoCorrectionJapaneseFlick: Boolean = false,
        typoCorrectionOffsetScore: Int = 3000,
        omissionSearchOffsetScore: Int = 1900,
        beamWidth: Int = 20,
        spatialPriors: List<SpatialCharPrior?>? = null,
    ): List<Candidate> = verifierMutex.withLock {
        val state = synchronized(verifierStateLock) {
            if (sessionClosed) {
                return@withLock emptyList()
            } else {
                viterbiVerifierState ?: engine.createIncrementalSessionState().also {
                    viterbiVerifierState = it
                }
            }
        }
        try {
            for (attempt in 0..1) {
                try {
                    return@withLock engine.getViterbiNBestOnly(
                        input = input,
                        n = n,
                        enabledDictionaryCategories = enabledDictionaryCategories,
                        userDictionaryRepository = userDictionaryRepository,
                        learnRepository = learnRepository,
                        learningStrength = learningStrength,
                        isOmissionSearchEnable = isOmissionSearchEnable,
                        enableTypoCorrectionJapaneseFlick = enableTypoCorrectionJapaneseFlick,
                        typoCorrectionOffsetScore = typoCorrectionOffsetScore,
                        omissionSearchOffsetScore = omissionSearchOffsetScore,
                        beamWidth = beamWidth,
                        spatialPriors = spatialPriors,
                        incrementalSessionState = state,
                    )
                } catch (reloaded: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.DictionaryReloadedException) {
                    state.reset()
                    currentCoroutineContext().ensureActive()
                    if (synchronized(verifierStateLock) { sessionClosed } || attempt >= 1) {
                        throw reloaded
                    }
                }
            }
            emptyList()
        } finally {
            // If close() raced while getViterbiNBestOnly created a native resident session inside `state`,
            // ensure it is closed even on CancellationException/exception so no native handle leaks.
            val closedDuringCall = synchronized(verifierStateLock) { sessionClosed }
            if (closedDuringCall && state != null) {
                state.close()
            }
        }
    }

    internal fun enablePerformanceProbe() {
        measureNBestSelection = true
        incrementalState?.enablePerformanceProbe()
    }

    internal fun performanceSnapshot(): KanaKanjiEngine.IncrementalPerformanceSnapshot? =
        incrementalState?.performanceSnapshot()

    internal fun committedInput(): String? = incrementalState?.committedInput()

    internal fun lastResidentExactHit(): Boolean = engine.lastResidentExactHit

    internal fun lastResidentMemoryBytes(): Long = incrementalState?.residentSession?.lastResidentMemoryBytes ?: 0L

    /** Lock-free cooperative cancellation signal into C++ Backward A* (~10 ns). */
    fun setCancelRevision(revision: Long) {
        incrementalState?.setCancelRevision(revision)
    }

    /** Phase 3 timer-free Live Conversion ON Step 1 (~27 us): returns 1-best Candidate + segments. */
    suspend fun queryBest1LivePreview(request: KanaKanjiQueryRequest): Candidate? = mutex.withLock {
        currentCoroutineContext().ensureActive()
        if (closed) return@withLock null
        for (attempt in 0..1) {
            try {
                return@withLock engine.queryBest1LivePreview(
                    input = request.input,
                    incrementalSessionState = incrementalState,
                    userDictionaryRepository = request.userDictionaryRepository,
                    learnRepository = request.learnRepository,
                    learningStrength = request.learningStrength,
                    enabledDictionaryCategories = request.enabledDictionaryCategories,
                    isOmissionSearchEnable = request.omissionSearchEnabled,
                    enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                    typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                    omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                    beamWidth = request.beamWidth,
                    bunsetsuSeparation = request.bunsetsuSeparation,
                    predictionConfig = request.predictionConfig,
                    spatialPriors = request.spatialPriors,
                    expectedRevision = request.expectedRevision,
                )
            } catch (_: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.DictionaryReloadedException) {
                incrementalState?.reset()
                currentCoroutineContext().ensureActive()
                if (closed || attempt >= 1) {
                    return@withLock null
                }
            }
        }
        null
    }

    internal fun setAfterForwardDpForTest(callback: (() -> Unit)?) {
        incrementalState?.pathState?.afterForwardDpForTest = callback
    }

    suspend fun query(request: KanaKanjiQueryRequest): KanaKanjiQueryResult = mutex.withLock {
        currentCoroutineContext().ensureActive()
        if (closed) return@withLock KanaKanjiQueryResult(candidates = emptyList())
        var attempt = 0
        while (true) {
            incrementalState?.beginQueryTransaction()
            try {
                val nBestCollector = NBestCandidateCollector(measureNBestSelection)
                val result = when (request.mode) {
                    CandidateQueryMode.EISUKANA -> KanaKanjiQueryResult(
                        candidates = engine.getCandidatesEnglishKana(
                            input = request.input,
                            predictionConfig = request.predictionConfig,
                        ),
                    )

                    CandidateQueryMode.NO_TAB_DEFAULT -> queryOriginal(request, nBestCollector)
                    CandidateQueryMode.PREDICTION -> queryPrediction(request, nBestCollector)
                    CandidateQueryMode.CONVERSION -> queryConversion(request, nBestCollector)
                }
                val manualOutputs = resolveManualLearnedOutputs(request)
                val composedCandidates = annotateManualLearnedScores(
                    request.input,
                    DateCandidateComposer.compose(
                        request.input,
                        result.candidates,
                        request.dateCandidateConfig,
                    ),
                    manualOutputs,
                )
                val ordered = if (request.typoCorrectionJapaneseFlickEnabled &&
                    request.spatialPriors.isNullOrEmpty() && !request.bunsetsuSeparation && result.bunsetsuResult == null &&
                    request.mode != CandidateQueryMode.EISUKANA
                ) {
                    TypedPredicateBoundary.preferLiteral(request.input, composedCandidates, request.typoCorrectionOffsetScore)
                } else composedCandidates
                val composedBunsetsu = result.bunsetsuResult?.let { bunsetsuResult ->
                    val bCandidates = if (bunsetsuResult.candidates === result.candidates) {
                        composedCandidates
                    } else {
                        annotateManualLearnedScores(
                            request.input,
                            DateCandidateComposer.compose(
                                request.input,
                                bunsetsuResult.candidates,
                                request.dateCandidateConfig,
                            ),
                            manualOutputs,
                        )
                    }
                    if (bCandidates === bunsetsuResult.candidates) bunsetsuResult else bunsetsuResult.copy(candidates = bCandidates)
                }
                val bestAnnotated = nBestCollector.best?.let { best ->
                    if (manualOutputs.isEmpty()) {
                        best
                    } else {
                        annotateManualLearnedScores(request.input, listOf(best), manualOutputs).first()
                    }
                }
                val composedResult = result.copy(
                    bestNBestCandidate = bestAnnotated,
                    nBestSelectionNs = nBestCollector.selectionNs,
                    candidates = ordered,
                    bunsetsuResult = composedBunsetsu,
                )
                incrementalState?.commitQueryTransaction()
                return@withLock composedResult
            } catch (reloaded: com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix.DictionaryReloadedException) {
                // Dictionary override swapped the ConnectionMatrix mid-query without cancelling the
                // caller coroutine: reset incremental state and retry once against the new snapshot.
                // Must precede catch (CancellationException) since DictionaryReloadedException extends it.
                incrementalState?.reset()
                currentCoroutineContext().ensureActive()
                if (closed || attempt >= 1) {
                    throw reloaded
                }
                attempt++
            } catch (cancellation: CancellationException) {
                // A completed graph has its own staged commit. Keep that newest frontier when only the
                // later path search was cancelled; an incomplete append still rolls back entirely.
                incrementalState?.rollbackQueryTransaction()
                throw cancellation
            } catch (throwable: Throwable) {
                // Unexpected engine/repository failures may violate invariants outside the tracked
                // append delta. Prefer a clean rebuild for those rare failures.
                incrementalState?.reset()
                throw throwable
            }
        }
        @Suppress("UNREACHABLE_CODE")
        KanaKanjiQueryResult(candidates = emptyList())
    }

    private suspend fun queryOriginal(request: KanaKanjiQueryRequest, nBestCollector: NBestCandidateCollector): KanaKanjiQueryResult {
        val segmentCollector = request.newCandidateSegmentCollector()
        var capturedLattice: ChunkLattice? = null
        val latticeCollector: ((ChunkLattice) -> Unit)? = if (request.collectChunkLattice) {
            { capturedLattice = it }
        } else {
            null
        }
        return if (request.bunsetsuSeparation) {
            engine.getCandidatesOriginalWithBunsetsu(
                input = request.input,
                n = request.n,
                enabledDictionaryCategories = request.enabledDictionaryCategories,
                userDictionaryRepository = request.userDictionaryRepository,
                learnRepository = request.learnRepository,
                learningStrength = request.learningStrength,
                isOmissionSearchEnable = request.omissionSearchEnabled,
                enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                enableTypoCorrectionQwertyEnglish = request.typoCorrectionQwertyEnglishEnabled,
                typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                beamWidth = request.beamWidth,
                incrementalSessionState = incrementalState,
                predictionConfig = request.predictionConfig,
                candidateSegmentCollector = segmentCollector,
                nBestCandidateCollector = nBestCollector,
                spatialPriors = request.spatialPriors,
                chunkLatticeCollector = latticeCollector,
                expectedRevision = request.expectedRevision,
                hasLeftContext = request.hasLeftContext,
            ).asQueryResult(segmentCollector, capturedLattice)
        } else {
            KanaKanjiQueryResult(
                candidates = engine.getCandidatesOriginal(
                    input = request.input,
                    n = request.n,
                    enabledDictionaryCategories = request.enabledDictionaryCategories,
                    userDictionaryRepository = request.userDictionaryRepository,
                    learnRepository = request.learnRepository,
                    learningStrength = request.learningStrength,
                    isOmissionSearchEnable = request.omissionSearchEnabled,
                    enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                    enableTypoCorrectionQwertyEnglish = request.typoCorrectionQwertyEnglishEnabled,
                    typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                    omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                    beamWidth = request.beamWidth,
                    incrementalSessionState = incrementalState,
                    predictionConfig = request.predictionConfig,
                    candidateSegmentCollector = segmentCollector,
                    nBestCandidateCollector = nBestCollector,
                    spatialPriors = request.spatialPriors,
                    chunkLatticeCollector = latticeCollector,
                    expectedRevision = request.expectedRevision,
                    hasLeftContext = request.hasLeftContext,
                ),
                candidateSegmentsByString = segmentCollector.orEmpty(),
                chunkLattice = capturedLattice,
            )
        }
    }

    private suspend fun queryPrediction(request: KanaKanjiQueryRequest, nBestCollector: NBestCandidateCollector): KanaKanjiQueryResult {
        val segmentCollector = request.newCandidateSegmentCollector()
        var capturedLattice: ChunkLattice? = null
        val latticeCollector: ((ChunkLattice) -> Unit)? = if (request.collectChunkLattice) {
            { capturedLattice = it }
        } else {
            null
        }
        return if (request.bunsetsuSeparation) {
            engine.getCandidatesWithBunsetsuSeparation(
                input = request.input,
                n = request.n,
                enabledDictionaryCategories = request.enabledDictionaryCategories,
                userDictionaryRepository = request.userDictionaryRepository,
                learnRepository = request.learnRepository,
                learningStrength = request.learningStrength,
                isOmissionSearchEnable = request.omissionSearchEnabled,
                enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                enableTypoCorrectionQwertyEnglish = request.typoCorrectionQwertyEnglishEnabled,
                typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                beamWidth = request.beamWidth,
                incrementalSessionState = incrementalState,
                predictionConfig = request.predictionConfig,
                candidateSegmentCollector = segmentCollector,
                nBestCandidateCollector = nBestCollector,
                spatialPriors = request.spatialPriors,
                chunkLatticeCollector = latticeCollector,
                expectedRevision = request.expectedRevision,
                hasLeftContext = request.hasLeftContext,
            ).asQueryResult(segmentCollector, capturedLattice)
        } else {
            KanaKanjiQueryResult(
                candidates = engine.getCandidates(
                    input = request.input,
                    n = request.n,
                    enabledDictionaryCategories = request.enabledDictionaryCategories,
                    userDictionaryRepository = request.userDictionaryRepository,
                    learnRepository = request.learnRepository,
                    learningStrength = request.learningStrength,
                    isOmissionSearchEnable = request.omissionSearchEnabled,
                    enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                    enableTypoCorrectionQwertyEnglish = request.typoCorrectionQwertyEnglishEnabled,
                    typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                    omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                    beamWidth = request.beamWidth,
                    incrementalSessionState = incrementalState,
                    predictionConfig = request.predictionConfig,
                    candidateSegmentCollector = segmentCollector,
                    nBestCandidateCollector = nBestCollector,
                    spatialPriors = request.spatialPriors,
                    chunkLatticeCollector = latticeCollector,
                    expectedRevision = request.expectedRevision,
                    hasLeftContext = request.hasLeftContext,
                ),
                candidateSegmentsByString = segmentCollector.orEmpty(),
                chunkLattice = capturedLattice,
            )
        }
    }

    private suspend fun queryConversion(request: KanaKanjiQueryRequest, nBestCollector: NBestCandidateCollector): KanaKanjiQueryResult {
        val segmentCollector = request.newCandidateSegmentCollector()
        var capturedLattice: ChunkLattice? = null
        val latticeCollector: ((ChunkLattice) -> Unit)? = if (request.collectChunkLattice) {
            { capturedLattice = it }
        } else {
            null
        }
        return if (request.bunsetsuSeparation) {
            engine.getCandidatesWithoutPredictionWithBunsetsu(
                input = request.input,
                n = request.n,
                enabledDictionaryCategories = request.enabledDictionaryCategories,
                userDictionaryRepository = request.userDictionaryRepository,
                learnRepository = request.learnRepository,
                learningStrength = request.learningStrength,
                isOmissionSearchEnable = request.omissionSearchEnabled,
                enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                beamWidth = request.beamWidth,
                incrementalSessionState = incrementalState,
                predictionConfig = request.predictionConfig.copy(japanesePredictionEnabled = false),
                candidateSegmentCollector = segmentCollector,
                nBestCandidateCollector = nBestCollector,
                spatialPriors = request.spatialPriors,
                chunkLatticeCollector = latticeCollector,
                expectedRevision = request.expectedRevision,
                hasLeftContext = request.hasLeftContext,
            ).asQueryResult(segmentCollector, capturedLattice)
        } else {
            KanaKanjiQueryResult(
                candidates = engine.getCandidatesWithoutPrediction(
                    input = request.input,
                    n = request.n,
                    enabledDictionaryCategories = request.enabledDictionaryCategories,
                    userDictionaryRepository = request.userDictionaryRepository,
                    learnRepository = request.learnRepository,
                    learningStrength = request.learningStrength,
                    isOmissionSearchEnable = request.omissionSearchEnabled,
                    enableTypoCorrectionJapaneseFlick = request.typoCorrectionJapaneseFlickEnabled,
                    typoCorrectionOffsetScore = request.typoCorrectionOffsetScore,
                    omissionSearchOffsetScore = request.omissionSearchOffsetScore,
                    beamWidth = request.beamWidth,
                    incrementalSessionState = incrementalState,
                    predictionConfig = request.predictionConfig.copy(japanesePredictionEnabled = false),
                    candidateSegmentCollector = segmentCollector,
                    nBestCandidateCollector = nBestCollector,
                    spatialPriors = request.spatialPriors,
                    chunkLatticeCollector = latticeCollector,
                    expectedRevision = request.expectedRevision,
                    hasLeftContext = request.hasLeftContext,
                ),
                candidateSegmentsByString = segmentCollector.orEmpty(),
                chunkLattice = capturedLattice,
            )
        }
    }

    private fun KanaKanjiQueryRequest.newCandidateSegmentCollector():
        MutableMap<String, List<CandidateConversionSegment>>? =
        if (collectCandidateSegments) LinkedHashMap(24) else null

    private fun BunsetsuCandidateResult.asQueryResult(
        segmentCollector: Map<String, List<CandidateConversionSegment>>?,
        chunkLattice: ChunkLattice? = null,
    ): KanaKanjiQueryResult = KanaKanjiQueryResult(
        candidates = candidates,
        bunsetsuResult = this,
        candidateSegmentsByString = segmentCollector.orEmpty(),
        chunkLattice = chunkLattice,
    )

    private suspend fun resolveManualLearnedOutputs(request: KanaKanjiQueryRequest): Set<String> {
        if (!request.learningStrength.isEnabled || request.input.isEmpty()) return emptySet()
        val repo = request.learnRepository ?: return emptySet()
        val matches = try {
            repo.findExactMatchesForConversion(request.input)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            emptyList()
        }
        if (matches.isEmpty()) return emptySet()
        var result: HashSet<String>? = null
        for (entry in matches) {
            if (entry.isManualScore) {
                (result ?: HashSet<String>().also { result = it }).add(entry.out)
            }
        }
        return result ?: emptySet()
    }

    private fun annotateManualLearnedScores(
        input: String,
        candidates: List<Candidate>,
        manualOutputs: Set<String>,
    ): List<Candidate> {
        if (manualOutputs.isEmpty() || candidates.isEmpty()) return candidates
        return candidates.map { candidate ->
            if (
                !candidate.isManualLearnedScore &&
                candidate.type != CANDIDATE_TYPE_PARTIAL &&
                candidate.string in manualOutputs &&
                candidate.effectiveLength == input.length &&
                (candidate.yomi.isNullOrEmpty() || candidate.yomi == input)
            ) {
                candidate.copy(isManualLearnedScore = true)
            } else {
                candidate
            }
        }
    }
}
