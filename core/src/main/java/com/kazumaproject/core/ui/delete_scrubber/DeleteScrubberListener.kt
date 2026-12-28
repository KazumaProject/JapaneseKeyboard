package com.kazumaproject.core.ui.delete_scrubber

/**
 * Metadata returned when a delete-key scrubber session starts.
 *
 * [maxDeletableCount] may be updated asynchronously later via
 * `updateDeleteScrubberMaxCount(...)` once editor text has been read off-main.
 */
data class DeleteScrubberStartInfo(
    val maxDeletableCount: Int,
    val unitStepPx: Float = 0f,
    val anchorCountKnown: Boolean = true,
)

/**
 * Callbacks emitted by keyboard views hosting a [DeleteScrubberOverlayController].
 */
interface DeleteScrubberListener {
    /**
     * Called when long-press on the delete key transitions into scrubber mode.
     * Return `null` to decline entering scrubber mode (e.g., no InputConnection or unsupported state).
     */
    fun onDeleteScrubberStart(): DeleteScrubberStartInfo?

    /** Called whenever the pending deletion count changes while dragging or auto-scrolling. */
    fun onDeleteScrubberUpdate(deleteCount: Int)

    /** Called when the user releases the pointer to commit [deleteCount] units (0 means cancel). */
    fun onDeleteScrubberCommit(deleteCount: Int)

    /** Called when the scrubber session is cancelled without deleting text. */
    fun onDeleteScrubberCancel()

    /** Called on each step change for optional haptic / sound feedback. */
    fun onDeleteScrubberTick() {}
}
