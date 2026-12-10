package com.kazumaproject.markdownhelperkeyboard.converter.graph

/** Metadata carried only by graphs built from an incremental append or truncate. */
interface IncrementalGraphMetadata {
    val reusedThroughEndIndex: Int
    val forwardDpReusableThroughEndIndex: Int
        get() = reusedThroughEndIndex
    val conversionSignature: Int
    /** Unique identity for the backing [GraphBuilder.IncrementalGraph] instance (`0L` for test doubles). */
    val graphId: Long
        get() = 0L

    /** Records that Forward DP has completed through [length] on the current graph node lists. */
    fun markForwardDpCommitted(length: Int) {}
}
