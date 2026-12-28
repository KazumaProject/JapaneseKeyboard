package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuConversionSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuSegmentState
import kotlin.math.abs

/** Pure helper determining whether the bottom candidate strip should stay hidden. */
internal fun shouldHideCandidateStripForBunsetsuBar(
    config: BunsetsuEditBarConfig,
    barVisible: Boolean,
    focusedIndex: Int,
): Boolean = config.enabled && barVisible && config.hideCandidatesUntilFocus && focusedIndex < 0

internal data class BunsetsuBarSegment(
    val state: BunsetsuSegmentState,
    val uncertain: Boolean = false,
    val userChosen: Boolean = false,
) {
    val reading: String get() = state.reading
    val displayText: String get() = state.displayText

    fun toBandItem(focused: Boolean): BunsetsuBandItem = BunsetsuBandItem(
        displayText = state.displayText,
        reading = state.reading,
        focused = focused,
        uncertain = uncertain,
        userChosen = userChosen,
    )
}

internal data class BunsetsuEditBarUiState(
    val reading: String = "",
    val segments: List<BunsetsuBarSegment> = emptyList(),
    val focusedIndex: Int = -1,
    val undoSegmentIndex: Int = -1,
    val generation: Long = 0L,
    val manualEdited: Boolean = false,
) {
    val isActive: Boolean get() = segments.isNotEmpty()
    val canUndoJoin: Boolean get() = undoSegmentIndex in segments.indices
    val focusedSegment: BunsetsuBarSegment? get() = segments.getOrNull(focusedIndex)
    val bandItems: List<BunsetsuBandItem>
        get() = segments.mapIndexed { index, seg -> seg.toBandItem(focused = index == focusedIndex) }

    fun composedSurfaceText(): String = segments.joinToString("") { it.displayText }
}

/**
 * Coordinates segment state, constrained re-segmentation, intrinsic uncertainty
 * marking, and slice-scoped join Undo for the interactive bunsetsu edit bar.
 */
internal class BunsetsuEditBarSessionController(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private var state: BunsetsuEditBarUiState = BunsetsuEditBarUiState()
    private var activeJoinUndo: JoinUndoRecord? = null
    private var undoExpiresAtMs: Long = 0L
    private var nextGeneration: Long = 1L

    fun currentState(): BunsetsuEditBarUiState {
        expireUndoIfNeeded()
        return state
    }

    fun currentGeneration(): Long = state.generation

    fun undoRemainingMs(): Long {
        if (activeJoinUndo == null) return 0L
        return (undoExpiresAtMs - clockMs()).coerceAtLeast(0L)
    }

    /**
     * Replaces the bar segments from a fresh whole-input conversion unless the user
     * has manually edited boundaries/candidates for the exact same [reading].
     */
    fun updateFromConversion(
        reading: String,
        segments: List<BunsetsuSegmentState>,
        snapshot: BunsetsuConversionSnapshot?,
        displayText: (Candidate) -> String = { it.string },
    ): BunsetsuEditBarUiState {
        if (reading.isEmpty() || segments.isEmpty()) {
            return clear()
        }
        if (state.manualEdited && state.reading == reading && state.segments.isNotEmpty()) {
            expireUndoIfNeeded()
            return state
        }
        val barSegments = buildBarSegmentsWithUncertainty(segments, snapshot, displayText)
        val preservedFocus = if (state.reading == reading && state.focusedIndex in barSegments.indices) {
            state.focusedIndex
        } else {
            -1
        }
        if (state.reading != reading) {
            activeJoinUndo = null
            undoExpiresAtMs = 0L
        }
        state = BunsetsuEditBarUiState(
            reading = reading,
            segments = barSegments,
            focusedIndex = preservedFocus,
            undoSegmentIndex = findUndoIndex(barSegments),
            generation = nextGeneration++,
            manualEdited = false,
        )
        return state
    }

    fun toggleFocus(segmentIndex: Int): BunsetsuEditBarUiState {
        expireUndoIfNeeded()
        if (segmentIndex !in state.segments.indices) {
            return unfocus()
        }
        val nextFocus = if (state.focusedIndex == segmentIndex) -1 else segmentIndex
        state = state.copy(
            focusedIndex = nextFocus,
            undoSegmentIndex = findUndoIndex(state.segments),
        )
        return state
    }

    fun unfocus(): BunsetsuEditBarUiState {
        expireUndoIfNeeded()
        if (state.focusedIndex == -1) return state
        state = state.copy(
            focusedIndex = -1,
            undoSegmentIndex = findUndoIndex(state.segments),
        )
        return state
    }

    fun replaceSegmentCandidates(
        expectedGeneration: Long,
        segmentIndex: Int,
        updatedState: BunsetsuSegmentState,
        displayText: (Candidate) -> String = { it.string },
    ): BunsetsuEditBarUiState? {
        if (state.generation != expectedGeneration || segmentIndex !in state.segments.indices) {
            return null
        }
        val existing = state.segments[segmentIndex]
        val uncertain = if (existing.userChosen) {
            false
        } else {
            isSegmentUncertainFromCandidates(updatedState, displayText)
        }
        val nextSegments = state.segments.toMutableList()
        nextSegments[segmentIndex] = existing.copy(state = updatedState, uncertain = uncertain)
        state = state.copy(segments = nextSegments)
        return state
    }

    fun selectCandidateForFocusedSegment(
        candidate: Candidate,
        candidateIndex: Int,
        displayText: String,
        hideCandidatesAfterSelect: Boolean,
    ): BunsetsuEditBarUiState? {
        expireUndoIfNeeded()
        val focusedIndex = state.focusedIndex
        if (focusedIndex !in state.segments.indices) return null
        val target = state.segments[focusedIndex]
        val nextSegments = state.segments.toMutableList()
        nextSegments[focusedIndex] = target.copy(
            state = target.state.copy(
                displayText = displayText,
                selectedIndex = candidateIndex.coerceAtLeast(0),
                overrideDisplayCandidate = candidate,
                hasConvertedDisplay = true,
            ),
            uncertain = false,
            userChosen = true,
        )
        val nextFocus = if (hideCandidatesAfterSelect) -1 else focusedIndex
        state = state.copy(
            segments = nextSegments,
            focusedIndex = nextFocus,
            undoSegmentIndex = findUndoIndex(nextSegments),
            manualEdited = true,
        )
        return state
    }

    fun prepareBoundaryTapJoin(rightSegmentIndex: Int): Pair<Long, BoundaryEditOutcome>? {
        expireUndoIfNeeded()
        val outcome = BunsetsuBandEditor.evaluateBoundaryTapJoin(state.bandItems, rightSegmentIndex)
        if (outcome.isNoOp) return null
        return state.generation to outcome
    }

    suspend fun applyBoundaryEdit(
        expectedGeneration: Long,
        outcome: BoundaryEditOutcome,
        convertForcedSegment: suspend (reading: String) -> BunsetsuSegmentState,
        convertAutoSpan: suspend (reading: String) -> List<BunsetsuSegmentState>,
        displayText: (Candidate) -> String = { it.string },
    ): BunsetsuEditBarUiState? {
        if (outcome.isNoOp || state.generation != expectedGeneration) return null

        val sourceSnapshot = state.segments
        val keepPool = HashMap<String, ArrayDeque<BunsetsuBarSegment>>()
        for (seg in sourceSnapshot) {
            keepPool.getOrPut(seg.reading + "\u0000" + seg.displayText) { ArrayDeque() }.addLast(seg)
        }

        val rebuilt = ArrayList<BunsetsuBarSegment>(outcome.clauses.size)
        for (clause in outcome.clauses) {
            when (clause) {
                is ResegmentClause.Keep -> {
                    val key = clause.reading + "\u0000" + clause.displayText
                    val kept = keepPool[key]?.removeFirstOrNull()
                        ?: BunsetsuBarSegment(
                            state = BunsetsuSegmentState(
                                reading = clause.reading,
                                displayText = clause.displayText,
                                hasConvertedDisplay = true,
                            ),
                            uncertain = false,
                            userChosen = false,
                        )
                    rebuilt.add(kept)
                }

                is ResegmentClause.Forced -> {
                    val converted = convertForcedSegment(clause.reading)
                    rebuilt.add(
                        BunsetsuBarSegment(
                            state = converted,
                            uncertain = isSegmentUncertainFromCandidates(converted, displayText),
                            userChosen = false,
                        ),
                    )
                }

                is ResegmentClause.Auto -> {
                    val autoSegments = convertAutoSpan(clause.reading)
                    if (autoSegments.isEmpty()) {
                        val fallback = convertForcedSegment(clause.reading)
                        rebuilt.add(
                            BunsetsuBarSegment(
                                state = fallback,
                                uncertain = isSegmentUncertainFromCandidates(fallback, displayText),
                                userChosen = false,
                            ),
                        )
                    } else {
                        for (seg in autoSegments) {
                            rebuilt.add(
                                BunsetsuBarSegment(
                                    state = seg,
                                    uncertain = isSegmentUncertainFromCandidates(seg, displayText),
                                    userChosen = false,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // Reject stale result if the user typed/cleared/edited while suspending.
        if (state.generation != expectedGeneration) return null
        if (rebuilt.isEmpty()) return null

        val undoRecord = BunsetsuBandEditor.createJoinUndoRecord(outcome)
        if (undoRecord != null) {
            activeJoinUndo = undoRecord
            undoExpiresAtMs = clockMs() + UNDO_TTL_MS
        } else {
            activeJoinUndo = null
            undoExpiresAtMs = 0L
        }

        val undoIdx = findUndoIndex(rebuilt)
        state = BunsetsuEditBarUiState(
            reading = rebuilt.joinToString("") { it.reading },
            segments = rebuilt,
            focusedIndex = -1,
            undoSegmentIndex = undoIdx,
            generation = nextGeneration++,
            manualEdited = true,
        )
        return state
    }

    fun undoJoin(): BunsetsuEditBarUiState? {
        expireUndoIfNeeded()
        val undo = activeJoinUndo ?: return null
        val restoredBand = BunsetsuBandEditor.restoreJoinedSlice(state.bandItems, undo) ?: run {
            activeJoinUndo = null
            undoExpiresAtMs = 0L
            state = state.copy(undoSegmentIndex = -1)
            return null
        }

        val pool = HashMap<String, ArrayDeque<BunsetsuBarSegment>>()
        for (seg in state.segments) {
            pool.getOrPut(seg.reading + "\u0000" + seg.displayText) { ArrayDeque() }.addLast(seg)
        }
        val restoredSegments = restoredBand.map { item ->
            val key = item.reading + "\u0000" + item.displayText
            pool[key]?.removeFirstOrNull() ?: BunsetsuBarSegment(
                state = BunsetsuSegmentState(
                    reading = item.reading,
                    displayText = item.displayText,
                    hasConvertedDisplay = true,
                ),
                uncertain = item.uncertain,
                userChosen = item.userChosen,
            )
        }

        activeJoinUndo = null
        undoExpiresAtMs = 0L
        state = BunsetsuEditBarUiState(
            reading = restoredSegments.joinToString("") { it.reading },
            segments = restoredSegments,
            focusedIndex = -1,
            undoSegmentIndex = -1,
            generation = nextGeneration++,
            manualEdited = true,
        )
        return state
    }

    fun expireUndoIfNeeded(): BunsetsuEditBarUiState {
        if (activeJoinUndo != null && clockMs() >= undoExpiresAtMs) {
            activeJoinUndo = null
            undoExpiresAtMs = 0L
            if (state.undoSegmentIndex != -1) {
                state = state.copy(undoSegmentIndex = -1)
            }
        }
        return state
    }

    fun clear(): BunsetsuEditBarUiState {
        activeJoinUndo = null
        undoExpiresAtMs = 0L
        state = BunsetsuEditBarUiState(generation = nextGeneration++)
        return state
    }

    private fun findUndoIndex(segments: List<BunsetsuBarSegment>): Int {
        val undo = activeJoinUndo ?: return -1
        if (clockMs() >= undoExpiresAtMs) {
            activeJoinUndo = null
            undoExpiresAtMs = 0L
            return -1
        }
        val items = segments.map { it.toBandItem(focused = false) }
        return BunsetsuBandEditor.findUndoSegmentIndex(items, undo)
    }

    private fun buildBarSegmentsWithUncertainty(
        segments: List<BunsetsuSegmentState>,
        snapshot: BunsetsuConversionSnapshot?,
        displayText: (Candidate) -> String,
    ): List<BunsetsuBarSegment> {
        var offset = 0
        return segments.map { seg ->
            val start = offset
            val end = start + seg.reading.length
            offset = end
            val uncertain = seg.reading.length >= 2 && (
                isSegmentUncertainFromCandidates(seg, displayText) ||
                    hasPathDisagreement(snapshot, start, end, seg.displayText)
                )
            BunsetsuBarSegment(state = seg, uncertain = uncertain, userChosen = false)
        }
    }

    private fun hasPathDisagreement(
        snapshot: BunsetsuConversionSnapshot?,
        start: Int,
        end: Int,
        chosenSurface: String,
    ): Boolean {
        val current = snapshot ?: return false
        var examined = 0
        for (candidate in current.candidates) {
            val path = current.paths[candidate.string] ?: continue
            val coversExact = path.any { it.inputStart == start } && path.any { it.inputEnd == end }
            if (!coversExact) continue
            val surface = path
                .filter { it.inputStart >= start && it.inputEnd <= end }
                .joinToString("") { it.output }
            if (surface.isNotEmpty() && surface != chosenSurface) {
                return true
            }
            examined++
            if (examined >= MAX_NBEST_DISAGREEMENT_PATHS) break
        }
        return false
    }

    companion object {
        const val UNDO_TTL_MS = 4_000L
        internal const val UNCERTAIN_SCORE_DELTA = 400
        private const val MAX_NBEST_DISAGREEMENT_PATHS = 4

        internal fun isSegmentUncertainFromCandidates(
            segment: BunsetsuSegmentState,
            displayText: (Candidate) -> String = { it.string },
        ): Boolean {
            if (segment.reading.length < 2 || segment.candidates.size < 2) return false
            val distinctTop = ArrayList<Pair<String, Int>>(2)
            for (cand in segment.candidates) {
                val text = displayText(cand)
                if (distinctTop.none { it.first == text }) {
                    distinctTop.add(text to cand.score)
                    if (distinctTop.size == 2) break
                }
            }
            if (distinctTop.size < 2) return false
            return abs(distinctTop[1].second - distinctTop[0].second) <= UNCERTAIN_SCORE_DELTA
        }
    }
}
