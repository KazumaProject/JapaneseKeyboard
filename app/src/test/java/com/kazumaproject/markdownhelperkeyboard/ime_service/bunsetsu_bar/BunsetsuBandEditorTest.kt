package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BunsetsuBandEditorTest {

    private fun items(vararg pairs: Pair<String, String>): List<BunsetsuBandItem> =
        pairs.map { (display, reading) -> BunsetsuBandItem(displayText = display, reading = reading) }

    @Test
    fun dragLeftShrinksPreviousSegmentAndForcesNewRightBoundary() {
        val original = items(
            "ここでは" to "ここでは",
            "着物を" to "きものを",
            "脱ぐ" to "ぬぐ",
        )
        val outcome = BunsetsuBandEditor.evaluateDragOutcome(
            items = original,
            kind = BoundaryEditKind.MOVE,
            originBoundaryCp = 4,
            targetBoundaryCp = 3,
        )
        assertFalse(outcome.isNoOp)
        assertFalse(outcome.isSplit)
        assertEquals(
            listOf(
                ResegmentClause.Forced("ここで"),
                ResegmentClause.Forced("はきものを"),
                ResegmentClause.Keep("ぬぐ", "脱ぐ"),
            ),
            outcome.clauses,
        )
        assertEquals(-1, outcome.joinedClauseIndex)
        assertEquals(CharChangeRole.MOVED, outcome.charRoles[0])
        assertEquals(CharChangeRole.MOVED, outcome.charRoles[7])
        assertEquals(CharChangeRole.KEEP, outcome.charRoles[8])
    }

    @Test
    fun dragRightCrossingBoundaryMergesLeftAndAutoResegmentsRemainder() {
        val original = items(
            "ここで" to "ここで",
            "は" to "は",
            "着物を" to "きものを",
        )
        val outcome = BunsetsuBandEditor.evaluateDragOutcome(
            items = original,
            kind = BoundaryEditKind.MOVE,
            originBoundaryCp = 3,
            targetBoundaryCp = 5,
        )
        assertFalse(outcome.isNoOp)
        assertEquals(
            listOf(
                ResegmentClause.Forced("ここではき"),
                ResegmentClause.Auto("ものを"),
            ),
            outcome.clauses,
        )
        assertEquals(0, outcome.joinedClauseIndex)
        assertEquals(0, outcome.undoSourceStartCp)
        assertEquals(original, outcome.undoSourceItems)
        assertEquals(CharChangeRole.MERGED, outcome.charRoles[0])
        assertEquals(CharChangeRole.MERGED, outcome.charRoles[4])
        assertEquals(CharChangeRole.AUTO_RESEGMENT, outcome.charRoles[5])
        assertEquals(CharChangeRole.AUTO_RESEGMENT, outcome.charRoles[7])
    }

    @Test
    fun dragLeftCrossingBoundaryMarksRightJoinedWithUndoMetadata() {
        val original = items(
            "ここでは" to "ここでは",
            "き" to "き",
            "ものを" to "ものを",
        )
        val outcome = BunsetsuBandEditor.evaluateDragOutcome(
            items = original,
            kind = BoundaryEditKind.MOVE,
            originBoundaryCp = 5,
            targetBoundaryCp = 3,
        )
        assertFalse(outcome.isNoOp)
        assertEquals(
            listOf(
                ResegmentClause.Forced("ここで"),
                ResegmentClause.Forced("はきものを"),
            ),
            outcome.clauses,
        )
        assertEquals(1, outcome.joinedClauseIndex)
        assertEquals(0, outcome.undoSourceStartCp)
        assertEquals(original, outcome.undoSourceItems)
        assertEquals(CharChangeRole.MOVED, outcome.charRoles[2])
        assertEquals(CharChangeRole.MERGED, outcome.charRoles[3])
    }

    @Test
    fun dragSplitCreatesTwoForcedSegmentsAndRejectsInvalidPositions() {
        val single = items("公園であう" to "こうえんであう")
        val split = BunsetsuBandEditor.evaluateDragOutcome(
            items = single,
            kind = BoundaryEditKind.SPLIT,
            originBoundaryCp = 7,
            targetBoundaryCp = 4,
        )
        assertFalse(split.isNoOp)
        assertTrue(split.isSplit)
        assertEquals(
            listOf(
                ResegmentClause.Forced("こうえん"),
                ResegmentClause.Forced("であう"),
            ),
            split.clauses,
        )
        assertTrue(split.charRoles.all { it == CharChangeRole.SPLIT })

        assertTrue(
            BunsetsuBandEditor.evaluateDragOutcome(single, BoundaryEditKind.SPLIT, 7, 0).isNoOp,
        )
        assertTrue(
            BunsetsuBandEditor.evaluateDragOutcome(single, BoundaryEditKind.SPLIT, 7, 7).isNoOp,
        )
        val two = items("公園" to "こうえん", "であう" to "であう")
        assertTrue(
            BunsetsuBandEditor.evaluateDragOutcome(two, BoundaryEditKind.SPLIT, 7, 4).isNoOp,
        )
    }

    @Test
    fun tapJoinUndoPreservesEditsToOtherSegments() {
        val original = items(
            "公園で" to "こうえんで",
            "合う" to "あう",
            "予定" to "よてい",
        )
        val join = BunsetsuBandEditor.evaluateBoundaryTapJoin(original, rightSegmentIndex = 1)
        val undo = requireNotNull(BunsetsuBandEditor.createJoinUndoRecord(join))

        // Simulate user editing the third segment after joining segments 0 and 1.
        val afterJoinAndEdit = items(
            "公園で会う" to "こうえんであう",
            "余丁" to "よてい",
        )
        assertEquals(0, BunsetsuBandEditor.findUndoSegmentIndex(afterJoinAndEdit, undo))

        val restored = BunsetsuBandEditor.restoreJoinedSlice(afterJoinAndEdit, undo)
        assertNotNull(restored)
        assertEquals(
            items(
                "公園で" to "こうえんで",
                "合う" to "あう",
                "余丁" to "よてい",
            ),
            restored,
        )
    }

    @Test
    fun undoRestoresDragOverBoundaryAndReturnsNullWhenSliceDiverged() {
        val original = items(
            "ここで" to "ここで",
            "は" to "は",
            "着物を" to "きものを",
        )
        val drag = BunsetsuBandEditor.evaluateDragOutcome(original, BoundaryEditKind.MOVE, 3, 5)
        val undo = requireNotNull(BunsetsuBandEditor.createJoinUndoRecord(drag))

        val currentAfterDrag = items(
            "ここではき" to "ここではき",
            "ものを" to "ものを",
            "買う" to "かう",
        )
        val restored = BunsetsuBandEditor.restoreJoinedSlice(currentAfterDrag, undo)
        assertEquals(original + items("買う" to "かう"), restored)

        // Modified reading inside joined slice invalidates undo safely.
        assertNull(
            BunsetsuBandEditor.restoreJoinedSlice(
                items("ここではきものよ" to "ここではきものよ"),
                undo,
            ),
        )
        // Shifted start boundary invalidates undo safely.
        assertNull(
            BunsetsuBandEditor.restoreJoinedSlice(
                items("今日" to "きょう", "ここではきものを" to "ここではきものを"),
                undo,
            ),
        )
        // Deleted slice invalidates undo safely.
        assertNull(BunsetsuBandEditor.restoreJoinedSlice(items("ここで" to "ここで"), undo))
        assertNull(BunsetsuBandEditor.restoreJoinedSlice(emptyList(), undo))
    }

    @Test
    fun handlesSurrogatePairReadingsUsingCodePointOffsets() {
        val emoji = "\uD83D\uDE00" // 😀 (2 UTF-16 chars, 1 code point)
        val segs = items("${emoji}テスト" to "${emoji}てすと")
        assertEquals(4, BunsetsuBandEditor.totalReadingCodePoints(segs))
        val split = BunsetsuBandEditor.evaluateDragOutcome(segs, BoundaryEditKind.SPLIT, 4, 1)
        assertEquals(
            listOf(
                ResegmentClause.Forced(emoji),
                ResegmentClause.Forced("てすと"),
            ),
            split.clauses,
        )
    }

    @Test
    fun rejectsNoOpMoveAndInvalidOriginBoundary() {
        val segs = items("今日は" to "きょうは", "晴れ" to "はれ")
        assertTrue(BunsetsuBandEditor.evaluateDragOutcome(segs, BoundaryEditKind.MOVE, 4, 4).isNoOp)
        assertTrue(BunsetsuBandEditor.evaluateDragOutcome(segs, BoundaryEditKind.MOVE, 2, 4).isNoOp)
        assertTrue(BunsetsuBandEditor.evaluateBoundaryTapJoin(segs, 0).isNoOp)
        assertTrue(BunsetsuBandEditor.evaluateBoundaryTapJoin(segs, 2).isNoOp)
    }

    @Test
    fun emptyReadingSegmentReturnsNoOpAndRejectsRestore() {
        val withEmpty = items("今日は" to "きょうは", "" to "", "晴れ" to "はれ")
        assertTrue(
            BunsetsuBandEditor.evaluateDragOutcome(withEmpty, BoundaryEditKind.MOVE, 4, 2).isNoOp,
        )
        assertTrue(
            BunsetsuBandEditor.evaluateDragOutcome(withEmpty, BoundaryEditKind.SPLIT, 4, 2).isNoOp,
        )
        assertTrue(BunsetsuBandEditor.evaluateBoundaryTapJoin(withEmpty, 1).isNoOp)

        val validUndo = JoinUndoRecord(
            joinedStartCp = 0,
            joinedReading = "きょうははれ",
            replacedFromCp = 0,
            previousItems = items("今日は" to "きょうは", "晴れ" to "はれ"),
        )
        assertEquals(-1, BunsetsuBandEditor.findUndoSegmentIndex(withEmpty, validUndo))
        assertNull(BunsetsuBandEditor.restoreJoinedSlice(withEmpty, validUndo))

        val badUndo = validUndo.copy(
            previousItems = items("今日は" to "きょうは", "" to "", "晴れ" to "はれ"),
        )
        assertNull(BunsetsuBandEditor.restoreJoinedSlice(items("今日は晴れ" to "きょうははれ"), badUndo))
    }
}
