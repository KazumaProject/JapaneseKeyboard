package com.kazumaproject.markdownhelperkeyboard.ime_service.bunsetsu_bar

/** Represents one segment displayed in the interactive bunsetsu editing bar. */
data class BunsetsuBandItem(
    val displayText: String,
    val reading: String,
    val focused: Boolean = false,
    val uncertain: Boolean = false,
    val userChosen: Boolean = false,
)

enum class BoundaryEditKind {
    MOVE,
    SPLIT,
}

enum class CharChangeRole {
    KEEP,
    MOVED,
    MERGED,
    AUTO_RESEGMENT,
    SPLIT,
}

/**
 * Constraint clause emitted when a user moves, splits, or joins segment boundaries.
 * - [Keep]: leave the segment untouched with its existing [displayText].
 * - [Forced]: force a single segment covering [reading] and re-convert it.
 * - [Auto]: allow the converter to freely re-segment [reading].
 */
sealed interface ResegmentClause {
    val reading: String

    data class Keep(
        override val reading: String,
        val displayText: String,
    ) : ResegmentClause

    data class Forced(
        override val reading: String,
    ) : ResegmentClause

    data class Auto(
        override val reading: String,
    ) : ResegmentClause
}

data class BoundaryEditOutcome(
    val isNoOp: Boolean,
    val isSplit: Boolean,
    val clauses: List<ResegmentClause>,
    val charRoles: List<CharChangeRole>,
    val joinedClauseIndex: Int = -1,
    val undoSourceStartCp: Int = -1,
    val undoSourceItems: List<BunsetsuBandItem> = emptyList(),
)

/**
 * Snapshot required to non-destructively undo a segment join while keeping edits
 * performed on surrounding segments intact.
 */
data class JoinUndoRecord(
    val joinedStartCp: Int,
    val joinedReading: String,
    val replacedFromCp: Int,
    val previousItems: List<BunsetsuBandItem>,
)

/**
 * Pure Unicode-code-point state machine for boundary moves, splits, tap-joins,
 * and slice-scoped undo in the bunsetsu editing bar.
 */
object BunsetsuBandEditor {

    fun segmentStartCodePoints(items: List<BunsetsuBandItem>): IntArray {
        val starts = IntArray(items.size)
        var cursor = 0
        for (i in items.indices) {
            starts[i] = cursor
            cursor += items[i].reading.codePointCount(0, items[i].reading.length)
        }
        return starts
    }

    fun totalReadingCodePoints(items: List<BunsetsuBandItem>): Int =
        items.sumOf { it.reading.codePointCount(0, it.reading.length) }

    fun evaluateDragOutcome(
        items: List<BunsetsuBandItem>,
        kind: BoundaryEditKind,
        originBoundaryCp: Int,
        targetBoundaryCp: Int,
    ): BoundaryEditOutcome {
        if (items.isEmpty()) return noOpOutcome(0)
        if (items.any { it.reading.isEmpty() }) return noOpOutcome(totalReadingCodePoints(items))
        val readingCps = concatReadingCodePoints(items)
        val total = readingCps.size
        if (total == 0 || targetBoundaryCp !in 0..total) return noOpOutcome(total)

        val starts = segmentStartCodePoints(items)
        val innerBoundaries = HashSet<Int>(maxOf(0, items.size - 1))
        for (i in 1 until starts.size) innerBoundaries.add(starts[i])

        fun endOf(index: Int): Int = if (index + 1 < starts.size) starts[index + 1] else total
        fun indexAtBoundary(cp: Int): Int {
            if (cp >= total) return items.size
            for (i in starts.indices) {
                if (starts[i] == cp) return i
            }
            return items.size
        }
        fun segmentContaining(cp: Int): Int {
            var i = 0
            while (i + 1 < starts.size && starts[i + 1] <= cp) i++
            return i
        }
        fun sliceReading(fromCp: Int, toCp: Int): String =
            if (toCp <= fromCp) "" else String(readingCps, fromCp, toCp - fromCp)

        val roles = MutableList(total) { CharChangeRole.KEEP }
        val clauses = ArrayList<ResegmentClause>()

        fun keepRange(fromIdx: Int, toIdx: Int) {
            for (i in fromIdx until toIdx) {
                clauses.add(ResegmentClause.Keep(items[i].reading, items[i].displayText))
            }
        }
        fun collectSourceItems(fromCp: Int, toCp: Int): List<BunsetsuBandItem> =
            items.indices.mapNotNull { i ->
                if (starts[i] >= fromCp && endOf(i) <= toCp) items[i] else null
            }

        if (kind == BoundaryEditKind.SPLIT) {
            if (targetBoundaryCp !in 1 until total || targetBoundaryCp in innerBoundaries) {
                return noOpOutcome(total)
            }
            val segIdx = segmentContaining(targetBoundaryCp)
            val segStart = starts[segIdx]
            val segEnd = endOf(segIdx)
            keepRange(0, segIdx)
            clauses.add(ResegmentClause.Forced(sliceReading(segStart, targetBoundaryCp)))
            clauses.add(ResegmentClause.Forced(sliceReading(targetBoundaryCp, segEnd)))
            keepRange(segIdx + 1, items.size)
            for (j in segStart until segEnd) roles[j] = CharChangeRole.SPLIT
            return BoundaryEditOutcome(
                isNoOp = false,
                isSplit = true,
                clauses = clauses,
                charRoles = roles,
            )
        }

        // MOVE
        if (targetBoundaryCp == originBoundaryCp || originBoundaryCp !in innerBoundaries) {
            return noOpOutcome(total)
        }

        if (targetBoundaryCp > originBoundaryCp) {
            var leftStart = 0
            var crossed = 0
            for (i in 1 until starts.size) {
                val b = starts[i]
                if (b < originBoundaryCp) leftStart = b
                if (b > originBoundaryCp && b <= targetBoundaryCp) crossed++
            }
            val leftJoined = crossed > 0 || targetBoundaryCp == total
            keepRange(0, indexAtBoundary(leftStart))
            val joinedIdx = clauses.size
            clauses.add(ResegmentClause.Forced(sliceReading(leftStart, targetBoundaryCp)))
            val leftRole = if (leftJoined) CharChangeRole.MERGED else CharChangeRole.MOVED
            for (j in leftStart until targetBoundaryCp) roles[j] = leftRole

            var affectedEnd = targetBoundaryCp
            if (targetBoundaryCp < total) {
                if (targetBoundaryCp in innerBoundaries) {
                    keepRange(indexAtBoundary(targetBoundaryCp), items.size)
                } else {
                    var rightEnd = total
                    for (i in 1 until starts.size) {
                        if (starts[i] > targetBoundaryCp) {
                            rightEnd = starts[i]
                            break
                        }
                    }
                    affectedEnd = rightEnd
                    clauses.add(ResegmentClause.Auto(sliceReading(targetBoundaryCp, rightEnd)))
                    for (j in targetBoundaryCp until rightEnd) roles[j] = CharChangeRole.AUTO_RESEGMENT
                    keepRange(indexAtBoundary(rightEnd), items.size)
                }
            }
            return BoundaryEditOutcome(
                isNoOp = false,
                isSplit = false,
                clauses = clauses,
                charRoles = roles,
                joinedClauseIndex = if (leftJoined) joinedIdx else -1,
                undoSourceStartCp = if (leftJoined) leftStart else -1,
                undoSourceItems = if (leftJoined) collectSourceItems(leftStart, affectedEnd) else emptyList(),
            )
        }

        // MOVE left: targetBoundaryCp < originBoundaryCp
        var rightEnd = total
        var crossed = 0
        for (i in 1 until starts.size) {
            val b = starts[i]
            if (b > originBoundaryCp) {
                rightEnd = b
                break
            }
        }
        for (i in 1 until starts.size) {
            val b = starts[i]
            if (b >= targetBoundaryCp && b < originBoundaryCp) crossed++
        }

        val undoFromCp: Int
        if (targetBoundaryCp == 0 || targetBoundaryCp in innerBoundaries) {
            keepRange(0, indexAtBoundary(targetBoundaryCp))
            undoFromCp = targetBoundaryCp
        } else {
            var leftStart = 0
            for (i in 1 until starts.size) {
                if (starts[i] < targetBoundaryCp) leftStart = starts[i]
            }
            keepRange(0, indexAtBoundary(leftStart))
            clauses.add(ResegmentClause.Forced(sliceReading(leftStart, targetBoundaryCp)))
            for (j in leftStart until targetBoundaryCp) roles[j] = CharChangeRole.MOVED
            undoFromCp = leftStart
        }

        val rightJoined = crossed > 0 || targetBoundaryCp == 0
        val joinedIdx = clauses.size
        clauses.add(ResegmentClause.Forced(sliceReading(targetBoundaryCp, rightEnd)))
        val rightRole = if (rightJoined) CharChangeRole.MERGED else CharChangeRole.MOVED
        for (j in targetBoundaryCp until rightEnd) roles[j] = rightRole
        keepRange(indexAtBoundary(rightEnd), items.size)

        return BoundaryEditOutcome(
            isNoOp = false,
            isSplit = false,
            clauses = clauses,
            charRoles = roles,
            joinedClauseIndex = if (rightJoined) joinedIdx else -1,
            undoSourceStartCp = if (rightJoined) undoFromCp else -1,
            undoSourceItems = if (rightJoined) collectSourceItems(undoFromCp, rightEnd) else emptyList(),
        )
    }

    fun evaluateBoundaryTapJoin(
        items: List<BunsetsuBandItem>,
        rightSegmentIndex: Int,
    ): BoundaryEditOutcome {
        val total = totalReadingCodePoints(items)
        if (items.any { it.reading.isEmpty() }) return noOpOutcome(total)
        if (rightSegmentIndex !in 1 until items.size) return noOpOutcome(total)

        val starts = segmentStartCodePoints(items)
        val leftIdx = rightSegmentIndex - 1
        val left = items[leftIdx]
        val right = items[rightSegmentIndex]
        val fromCp = starts[leftIdx]
        val toCp = if (rightSegmentIndex + 1 < starts.size) starts[rightSegmentIndex + 1] else total

        val clauses = ArrayList<ResegmentClause>(items.size - 1)
        for (i in 0 until leftIdx) {
            clauses.add(ResegmentClause.Keep(items[i].reading, items[i].displayText))
        }
        val joinedClauseIdx = clauses.size
        clauses.add(ResegmentClause.Forced(left.reading + right.reading))
        for (i in rightSegmentIndex + 1 until items.size) {
            clauses.add(ResegmentClause.Keep(items[i].reading, items[i].displayText))
        }

        val roles = MutableList(total) { CharChangeRole.KEEP }
        for (j in fromCp until toCp) roles[j] = CharChangeRole.MERGED

        return BoundaryEditOutcome(
            isNoOp = false,
            isSplit = false,
            clauses = clauses,
            charRoles = roles,
            joinedClauseIndex = joinedClauseIdx,
            undoSourceStartCp = fromCp,
            undoSourceItems = listOf(left, right),
        )
    }

    fun createJoinUndoRecord(outcome: BoundaryEditOutcome): JoinUndoRecord? {
        if (outcome.isNoOp || outcome.joinedClauseIndex !in outcome.clauses.indices) return null
        if (outcome.undoSourceStartCp < 0 || outcome.undoSourceItems.isEmpty()) return null

        var joinedStartCp = 0
        for (i in 0 until outcome.joinedClauseIndex) {
            val r = outcome.clauses[i].reading
            joinedStartCp += r.codePointCount(0, r.length)
        }
        val joinedReading = outcome.clauses[outcome.joinedClauseIndex].reading
        return JoinUndoRecord(
            joinedStartCp = joinedStartCp,
            joinedReading = joinedReading,
            replacedFromCp = outcome.undoSourceStartCp,
            previousItems = outcome.undoSourceItems,
        )
    }

    fun findUndoSegmentIndex(
        items: List<BunsetsuBandItem>,
        undo: JoinUndoRecord?,
    ): Int {
        undo ?: return -1
        if (items.any { it.reading.isEmpty() }) return -1
        var cursor = 0
        for (i in items.indices) {
            val item = items[i]
            if (cursor == undo.joinedStartCp && item.reading == undo.joinedReading) {
                return if (restoreJoinedSlice(items, undo) != null) i else -1
            }
            cursor += item.reading.codePointCount(0, item.reading.length)
        }
        return -1
    }

    /**
     * Restores only the joined slice recorded in [undo] if its boundaries and reading
     * still match verbatim, preserving edits applied to unrelated segments.
     */
    fun restoreJoinedSlice(
        items: List<BunsetsuBandItem>,
        undo: JoinUndoRecord,
    ): List<BunsetsuBandItem>? {
        if (items.any { it.reading.isEmpty() } || undo.previousItems.any { it.reading.isEmpty() }) {
            return null
        }
        val expectedReading = undo.previousItems.joinToString("") { it.reading }
        if (expectedReading.isEmpty()) return null

        val out = ArrayList<BunsetsuBandItem>(items.size + undo.previousItems.size)
        val matched = StringBuilder()
        var cursor = 0
        var restored = false

        for (item in items) {
            if (cursor < undo.replacedFromCp || restored) {
                out.add(item)
            } else {
                if (matched.isEmpty() && cursor != undo.replacedFromCp) return null
                matched.append(item.reading)
                if (!expectedReading.startsWith(matched)) return null
                if (matched.length == expectedReading.length) {
                    out.addAll(undo.previousItems)
                    restored = true
                }
            }
            cursor += item.reading.codePointCount(0, item.reading.length)
        }
        return if (restored) out else null
    }

    private fun noOpOutcome(total: Int): BoundaryEditOutcome = BoundaryEditOutcome(
        isNoOp = true,
        isSplit = false,
        clauses = emptyList(),
        charRoles = List(total) { CharChangeRole.KEEP },
    )

    private fun concatReadingCodePoints(items: List<BunsetsuBandItem>): IntArray {
        val total = totalReadingCodePoints(items)
        val out = IntArray(total)
        var outIndex = 0
        for (item in items) {
            val r = item.reading
            var offset = 0
            while (offset < r.length) {
                val cp = r.codePointAt(offset)
                out[outIndex++] = cp
                offset += Character.charCount(cp)
            }
        }
        return out
    }
}
