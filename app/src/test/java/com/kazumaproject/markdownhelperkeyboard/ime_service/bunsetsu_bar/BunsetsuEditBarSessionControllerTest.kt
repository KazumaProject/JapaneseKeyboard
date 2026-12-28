package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuConversionSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuSegmentState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BunsetsuEditBarSessionControllerTest {

    private fun cand(text: String, reading: String, score: Int = 3000): Candidate = Candidate(
        string = text,
        type = 1,
        length = reading.length.coerceAtMost(UByte.MAX_VALUE.toInt()).toUByte(),
        score = score,
        yomi = reading,
        fullLength = reading.length,
    )

    private fun seg(display: String, reading: String, vararg cands: Candidate): BunsetsuSegmentState =
        BunsetsuSegmentState(
            reading = reading,
            displayText = display,
            candidates = cands.toList(),
            hasConvertedDisplay = true,
            candidatesLoaded = cands.isNotEmpty(),
        )

    @Test
    fun shouldHideCandidateStripOnlyWhenEnabledVisibleHideOnAndUnfocused() {
        val enabledHide = BunsetsuEditBarConfig(enabled = true, hideCandidatesUntilFocus = true)
        assertTrue(shouldHideCandidateStripForBunsetsuBar(enabledHide, barVisible = true, focusedIndex = -1))
        assertFalse(shouldHideCandidateStripForBunsetsuBar(enabledHide, barVisible = true, focusedIndex = 0))
        assertFalse(shouldHideCandidateStripForBunsetsuBar(enabledHide, barVisible = false, focusedIndex = -1))
        assertFalse(
            shouldHideCandidateStripForBunsetsuBar(
                enabledHide.copy(hideCandidatesUntilFocus = false),
                barVisible = true,
                focusedIndex = -1,
            ),
        )
        assertFalse(
            shouldHideCandidateStripForBunsetsuBar(
                enabledHide.copy(enabled = false),
                barVisible = true,
                focusedIndex = -1,
            ),
        )
    }

    @Test
    fun uncertaintyMarksNarrowScoreDeltaAndClearsAfterUserSelection() {
        val controller = BunsetsuEditBarSessionController()
        val ambiguous = seg(
            "橋を",
            "はしを",
            cand("橋を", "はしを", score = 3000),
            cand("箸を", "はしを", score = 3250),
        )
        val clear = seg(
            "渡る",
            "わたる",
            cand("渡る", "わたる", score = 2000),
            cand("亘る", "わたる", score = 3200),
        )
        val state = controller.updateFromConversion("はしをわたる", listOf(ambiguous, clear), snapshot = null)
        assertTrue(state.segments[0].uncertain)
        assertFalse(state.segments[1].uncertain)

        controller.toggleFocus(0)
        val afterSelect = requireNotNull(
            controller.selectCandidateForFocusedSegment(
                candidate = cand("箸を", "はしを", score = 3250),
                candidateIndex = 1,
                displayText = "箸を",
                hideCandidatesAfterSelect = true,
            ),
        )
        assertEquals("箸を", afterSelect.segments[0].displayText)
        assertEquals("渡る", afterSelect.segments[1].displayText)
        assertTrue(afterSelect.segments[0].userChosen)
        assertFalse(afterSelect.segments[0].uncertain)
        assertEquals(-1, afterSelect.focusedIndex)
    }

    @Test
    fun pathDisagreementMarksSegmentUncertain() {
        val controller = BunsetsuEditBarSessionController()
        val snap = BunsetsuConversionSnapshot(
            input = "はしをわたる",
            candidates = listOf(cand("橋を渡る", "はしをわたる"), cand("箸を渡る", "はしをわたる")),
            paths = mapOf(
                "橋を渡る" to listOf(
                    CandidateConversionSegment(0, 3, "橋を"),
                    CandidateConversionSegment(3, 6, "渡る"),
                ),
                "箸を渡る" to listOf(
                    CandidateConversionSegment(0, 3, "箸を"),
                    CandidateConversionSegment(3, 6, "渡る"),
                ),
            ),
            initialSplitPositions = listOf(3),
        )
        val state = controller.updateFromConversion(
            reading = "はしをわたる",
            segments = listOf(seg("橋を", "はしを"), seg("渡る", "わたる")),
            snapshot = snap,
        )
        assertTrue(state.segments[0].uncertain)
        assertFalse(state.segments[1].uncertain)
    }

    @Test
    fun boundaryJoinPreservesSiblingEditsAndUndoExpiresAfterFourSeconds() = runBlocking {
        var now = 1_000L
        val controller = BunsetsuEditBarSessionController(clockMs = { now })
        controller.updateFromConversion(
            reading = "こうえんであうよてい",
            segments = listOf(seg("公園で", "こうえんで"), seg("会う", "あう"), seg("予定", "よてい")),
            snapshot = null,
        )
        // User manually picks a different candidate for segment 2.
        controller.toggleFocus(2)
        controller.selectCandidateForFocusedSegment(cand("余丁", "よてい"), 1, "余丁", hideCandidatesAfterSelect = true)

        val (gen, outcome) = requireNotNull(controller.prepareBoundaryTapJoin(rightSegmentIndex = 1))
        val afterJoin = requireNotNull(
            controller.applyBoundaryEdit(
                expectedGeneration = gen,
                outcome = outcome,
                convertForcedSegment = { r -> seg("公園で合う", r) },
                convertAutoSpan = { r -> listOf(seg(r, r)) },
            ),
        )
        assertEquals(2, afterJoin.segments.size)
        assertEquals("公園で合う", afterJoin.segments[0].displayText)
        assertEquals("余丁", afterJoin.segments[1].displayText)
        assertEquals(0, afterJoin.undoSegmentIndex)
        assertTrue(afterJoin.canUndoJoin)

        // Undo within 4s restores joined slice while keeping manual edit on segment 2 ("余丁").
        now += 2_000L
        val restored = requireNotNull(controller.undoJoin())
        assertEquals(listOf("公園で", "会う", "余丁"), restored.segments.map { it.displayText })
        assertFalse(restored.canUndoJoin)

        // Join again and verify expiry after 4s.
        val (gen2, outcome2) = requireNotNull(controller.prepareBoundaryTapJoin(rightSegmentIndex = 1))
        controller.applyBoundaryEdit(
            expectedGeneration = gen2,
            outcome = outcome2,
            convertForcedSegment = { r -> seg("公園で合う", r) },
            convertAutoSpan = { r -> listOf(seg(r, r)) },
        )
        now += BunsetsuEditBarSessionController.UNDO_TTL_MS
        assertFalse(controller.currentState().canUndoJoin)
        assertNull(controller.undoJoin())
    }

    @Test
    fun staleGenerationResultIsRejectedWithoutMutatingState() = runBlocking {
        val controller = BunsetsuEditBarSessionController()
        val initial = controller.updateFromConversion(
            reading = "ここではきものをぬぐ",
            segments = listOf(seg("ここでは", "ここでは"), seg("着物を", "きものを"), seg("脱ぐ", "ぬぐ")),
            snapshot = null,
        )
        val outcome = BunsetsuBandEditor.evaluateDragOutcome(initial.bandItems, BoundaryEditKind.MOVE, 4, 3)
        val staleGen = initial.generation

        val result = controller.applyBoundaryEdit(
            expectedGeneration = staleGen,
            outcome = outcome,
            convertForcedSegment = { r ->
                // Simulate user clearing/retyping while conversion coroutine was suspended.
                controller.clear()
                seg(r, r)
            },
            convertAutoSpan = { emptyList() },
        )
        assertNull(result)
        assertFalse(controller.currentState().isActive)
        assertNotNull(controller.currentState())
    }
}
