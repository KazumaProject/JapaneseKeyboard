package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection

/**
 * Only promote an existing alternative that preserves more of the displayed text
 * and has the same new suffix as the current top. Compare whole nodes at a common
 * reading boundary, since one phrase can be one node in one path and several in another.
 */
internal fun continuingLiveCandidate(
    reading: String,
    candidates: List<Candidate>,
    previousReading: String,
    previousText: String,
    previousPath: List<CandidateConversionSegment>,
): Candidate? {
    val top = candidates.firstOrNull() ?: return null
    if (previousReading.length !in 2..reading.length ||
        !reading.regionMatches(0, previousReading, 0, previousReading.lastIndex) ||
        !top.isPlainConversion(reading) ||
        previousPath.isNotEmpty() &&
        resolveLiveConversionReadingBoundary(previousReading, previousText, previousPath, 0) == null
    ) return null

    var shared = 0
    while (shared < minOf(previousText.length, top.string.length) && previousText[shared] == top.string[shared]) {
        shared++
    }
    if (shared >= previousText.lastIndex) return null

    val appended = reading.length > previousReading.length && reading.startsWith(previousReading)
    return candidates.firstOrNull { candidate ->
        candidate.string.regionMatches(0, previousText, 0, shared + 1) &&
            candidate.correctionMask == top.correctionMask && candidate.isPlainConversion(reading) &&
            candidate.keepsPrefix(top, previousText, previousReading.length, previousPath, shared, appended)
    }
}

private fun Candidate.isPlainConversion(reading: String): Boolean =
    type == CANDIDATE_TYPE_CONVERSION && effectiveLength == reading.length &&
        commitText == string && presentation == null && sourceId == null &&
        !standaloneUnigramMatched && !KanaTypoUserProtection.isProtectedCandidate(this) &&
        conversionSegments.size >= 2 &&
        resolveLiveConversionReadingBoundary(reading, string, conversionSegments, 0) != null

private fun Candidate.keepsPrefix(
    top: Candidate,
    previousText: String,
    previousLength: Int,
    previousPath: List<CandidateConversionSegment>,
    shared: Int,
    appended: Boolean,
): Boolean {
    var offset = 0
    for (node in conversionSegments) {
        if (node.inputEnd > previousLength || !previousText.startsWith(node.output, offset)) break
        offset += node.output.length
        if (offset <= shared) continue
        // The former last node can be kept only when both new paths close it at the
        // old reading boundary and agree on a separate suffix. Never pin an open node.
        if (node.inputEnd == previousLength || offset == previousText.length) {
            if (!appended || node.inputEnd != previousLength || offset != previousText.length) break
        }
        val suffixLength = string.length - offset
        val topOffset = top.string.length - suffixLength
        if (!top.conversionSegments.hasBoundary(node.inputEnd, topOffset)) continue
        // A completed beam result may lack individual node offsets. In that case
        // both current paths must still agree on the reading and suffix boundary.
        if (previousPath.isNotEmpty() && !previousPath.hasBoundary(node.inputEnd, offset)) continue
        return string.regionMatches(offset, top.string, topOffset, suffixLength)
    }
    return false
}

private fun List<CandidateConversionSegment>.hasBoundary(inputEnd: Int, outputEnd: Int): Boolean {
    var offset = 0
    for (node in this) {
        offset += node.output.length
        if (offset >= outputEnd) return offset == outputEnd && node.inputEnd == inputEnd
    }
    return false
}

internal fun List<Candidate>.withLiveCandidateFirst(candidate: Candidate?): List<Candidate> {
    if (candidate == null) return this
    val index = indexOf(candidate)
    if (index <= 0) return this
    return toMutableList().apply { add(0, removeAt(index)) }
}
