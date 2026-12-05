package com.kazumaproject.markdownhelperkeyboard.learning.session

/**
 * Tracks the most recent learned commit so that an immediate full deletion followed by
 * recommitting a different output for the same reading triggers implicit negative feedback.
 */
class LastLearnedCommitGuard(
    private val windowMs: Long = DEFAULT_CORRECTION_WINDOW_MS,
) {
    data class RecordedEntry(
        val input: String,
        val output: String,
        val wasNewEntry: Boolean,
    )

    data class RollbackPlan(
        val toDelete: List<Pair<String, String>>,
        val toPenalize: List<Pair<String, String>>,
    ) {
        val isEmpty: Boolean
            get() = toDelete.isEmpty() && toPenalize.isEmpty()
    }

    private data class PendingCommit(
        val committedAtMs: Long,
        val originalReading: String,
        val committedText: String,
        val entries: List<RecordedEntry>,
        var deletedCharsSinceCommit: Int = 0,
    )

    private var pending: PendingCommit? = null

    fun onLearnedCommit(
        originalReading: String,
        committedText: String,
        entries: List<RecordedEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (originalReading.isEmpty() || committedText.isEmpty() || entries.isEmpty()) {
            pending = null
            return
        }
        pending = PendingCommit(
            committedAtMs = nowMs,
            originalReading = originalReading,
            committedText = committedText,
            entries = entries,
        )
    }

    fun onDeletion(deletedChars: Int, nowMs: Long = System.currentTimeMillis()) {
        val current = pending ?: return
        if (deletedChars <= 0) return
        if (nowMs - current.committedAtMs > windowMs) {
            pending = null
            return
        }
        current.deletedCharsSinceCommit += deletedChars
    }

    fun consumeRollbackIfCorrected(
        newReading: String,
        newOutput: String,
        nowMs: Long = System.currentTimeMillis(),
    ): RollbackPlan? {
        val current = pending ?: return null
        if (nowMs - current.committedAtMs > windowMs) {
            pending = null
            return null
        }
        if (current.deletedCharsSinceCommit < current.committedText.length) {
            return null
        }
        val readingsRelated = newReading.isNotEmpty() && (
            newReading == current.originalReading ||
                current.originalReading.startsWith(newReading) ||
                newReading.startsWith(current.originalReading)
            )
        if (!readingsRelated || newOutput.isEmpty() || newOutput == current.committedText) {
            return null
        }

        pending = null
        val toDelete = mutableListOf<Pair<String, String>>()
        val toPenalize = mutableListOf<Pair<String, String>>()
        for (entry in current.entries) {
            if (entry.output == newOutput && entry.input == newReading) continue
            if (entry.wasNewEntry) {
                toDelete += entry.input to entry.output
            } else {
                toPenalize += entry.input to entry.output
            }
        }
        val plan = RollbackPlan(toDelete = toDelete, toPenalize = toPenalize)
        return if (plan.isEmpty) null else plan
    }

    fun clear() {
        pending = null
    }

    companion object {
        const val DEFAULT_CORRECTION_WINDOW_MS = 10_000L
    }
}
