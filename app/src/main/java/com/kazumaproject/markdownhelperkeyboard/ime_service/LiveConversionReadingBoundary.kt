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

/**
 * Resolves a caret move inside a live-converted prefix to a reading boundary.
 *
 * Uses [resolveLiveConversionReadingBoundary] when a complete conversion path is available,
 * shrinks inside the final converted segment when the caret moves strictly inside it, and falls
 * back to common-affix / proportional mapping when segments are unavailable (e.g. learned,
 * user-dictionary, prediction, or AI live candidates).
 */
internal fun resolveLiveConversionEditorBoundary(
    reading: String,
    display: String,
    segments: List<CandidateConversionSegment>,
    displayOffset: Int,
    isCharacterBoundary: (Int) -> Boolean = { true },
): Int? {
    if (reading.isEmpty() || displayOffset !in 0..display.length) return null
    if (displayOffset == 0) return 0
    if (displayOffset == display.length) return reading.length

    val mapped = resolveLiveConversionReadingBoundary(reading, display, segments, displayOffset)
    if (mapped != null) {
        if (mapped < reading.length) {
            return snapBoundary(mapped, reading.length, 0, reading.length, isCharacterBoundary)
        }
        val lastSegment = segments.last()
        val segDisplayStart = display.length - lastSegment.output.length
        val segDisplayLen = lastSegment.output.length
        val segInputStart = lastSegment.inputStart
        val segInputLen = lastSegment.inputEnd - segInputStart
        if (segInputLen <= 1 || segDisplayLen <= 1) {
            return snapBoundary(
                segInputStart,
                reading.length,
                0,
                reading.length - 1,
                isCharacterBoundary,
            )
        }
        val localOffset = (displayOffset - segDisplayStart).coerceIn(1, segDisplayLen - 1)
        val target = segInputStart +
            ((localOffset.toLong() * segInputLen) / segDisplayLen).toInt()
                .coerceIn(1, segInputLen - 1)
        return snapBoundary(
            target,
            reading.length,
            segInputStart,
            reading.length - 1,
            isCharacterBoundary,
        )
    }

    if (display.isEmpty()) return null
    var prefixLen = 0
    val maxPrefix = minOf(reading.length, display.length)
    while (prefixLen < maxPrefix && reading[prefixLen] == display[prefixLen]) {
        prefixLen++
    }
    var suffixLen = 0
    val maxSuffix = minOf(reading.length - prefixLen, display.length - prefixLen)
    while (suffixLen < maxSuffix &&
        reading[reading.length - 1 - suffixLen] == display[display.length - 1 - suffixLen]
    ) {
        suffixLen++
    }

    if (displayOffset <= prefixLen) {
        return snapBoundary(
            displayOffset,
            reading.length,
            0,
            reading.length - 1,
            isCharacterBoundary,
        )
    }
    if (displayOffset >= display.length - suffixLen) {
        val exact = reading.length - (display.length - displayOffset)
        return snapBoundary(
            exact,
            reading.length,
            0,
            reading.length - 1,
            isCharacterBoundary,
        )
    }

    val midReadingLen = reading.length - prefixLen - suffixLen
    val midDisplayLen = display.length - prefixLen - suffixLen
    if (midReadingLen <= 1 || midDisplayLen <= 1) {
        return snapBoundary(
            prefixLen,
            reading.length,
            0,
            reading.length - 1,
            isCharacterBoundary,
        )
    }
    val localOffset = (displayOffset - prefixLen).coerceIn(1, midDisplayLen - 1)
    val target = prefixLen +
        ((localOffset.toLong() * midReadingLen) / midDisplayLen).toInt()
            .coerceIn(1, midReadingLen - 1)
    return snapBoundary(
        target,
        reading.length,
        prefixLen,
        reading.length - suffixLen - 1,
        isCharacterBoundary,
    )
}

private fun snapBoundary(
    target: Int,
    length: Int,
    minBoundary: Int,
    maxBoundary: Int,
    isCharacterBoundary: (Int) -> Boolean,
): Int? {
    val lower = minBoundary.coerceIn(0, length)
    val upper = maxBoundary.coerceIn(lower, length)
    val clamped = target.coerceIn(lower, upper)
    if (isCharacterBoundary(clamped)) return clamped
    val maxDelta = maxOf(clamped - lower, upper - clamped)
    for (delta in 1..maxDelta) {
        val left = clamped - delta
        if (left >= lower && isCharacterBoundary(left)) return left
        val right = clamped + delta
        if (right <= upper && isCharacterBoundary(right)) return right
    }
    return null
}
