package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/** Maps a caret in a complete conversion path to the end of the selected reading. */
internal fun resolveLiveConversionReadingBoundary(
    reading: String,
    display: String,
    segments: List<CandidateConversionSegment>,
    displayOffset: Int,
): Int? {
    if (segments.isEmpty() || displayOffset !in 0..display.length) return null
    var inputEnd = 0
    var displayEnd = 0
    var boundary = if (displayOffset == 0) 0 else null
    for (segment in segments) {
        if (segment.inputStart != inputEnd || segment.inputEnd <= inputEnd ||
            segment.inputEnd > reading.length || segment.output.isEmpty() ||
            !display.startsWith(segment.output, displayEnd)
        ) return null

        val nextDisplayEnd = displayEnd + segment.output.length
        if (displayOffset > displayEnd && displayOffset <= nextDisplayEnd) {
            // Literal text can be split at the caret. Use the end of a converted node
            // when the path has no finer correspondence inside it.
            val unchanged = segment.inputEnd - inputEnd == segment.output.length &&
                reading.regionMatches(inputEnd, segment.output, 0, segment.output.length)
            boundary = if (unchanged) inputEnd + (displayOffset - displayEnd) else segment.inputEnd
        }
        inputEnd = segment.inputEnd
        displayEnd = nextDisplayEnd
    }
    return boundary.takeIf { inputEnd == reading.length && displayEnd == display.length }
}
