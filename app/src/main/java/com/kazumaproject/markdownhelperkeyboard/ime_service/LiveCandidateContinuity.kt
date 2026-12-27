package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_CONVERSION
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ConversionCorrection
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.ChunkLatticeExtractor
import com.kazumaproject.markdownhelperkeyboard.kana_typo.KanaTypoUserProtection

/**
 * Keep the displayed prefix through the last common reading boundary. A node that
 * spans that boundary is still being typed and must be allowed to change.
 */
internal fun continuingLiveCandidate(
    reading: String,
    candidates: List<Candidate>,
    previousReading: String,
    previousText: String,
    previousPath: List<CandidateConversionSegment>,
    previousCandidate: Candidate? = null,
): Candidate? {
    val top = candidates.firstOrNull() ?: return null
    if (previousReading.length !in 2..reading.length || previousReading == reading ||
        !reading.regionMatches(0, previousReading, 0, previousReading.lastIndex) ||
        top.string.startsWith(previousText) || !top.isPlainConversion(reading) ||
        previousPath.isNotEmpty() &&
        resolveLiveConversionReadingBoundary(previousReading, previousText, previousPath, 0) == null
    ) return null

    // In a longer phrase an append can start exactly at the old end. Keep the
    // final node open for short words, kana replacements and predicted endings.
    val multiChunk = reading.length >= ChunkLatticeExtractor.MIN_INPUT_LENGTH
    val extendsEnd = multiChunk && reading.startsWith(previousReading) &&
        previousCandidate?.correctionMask != ConversionCorrection.TAIL_PREDICTION
    val limit = if (extendsEnd) previousReading.length else previousReading.lastIndex
    if (previousPath.isEmpty()) {
        // A beam result may lack offsets. Require two current paths to agree.
        return candidates.firstOrNull { candidate ->
            candidate.correctionMask == top.correctionMask && candidate.isPlainConversion(reading) &&
                candidate.keepsPrefix(top, previousText, limit)
        }
    }

    var oldIndex = previousPath.lastIndex
    var newIndex = top.conversionSegments.lastIndex - 1
    var oldEnd = previousText.length
    var newEnd = top.string.length - top.conversionSegments.last().output.length
    while (oldIndex >= 0 && newIndex >= 0) {
        val old = previousPath[oldIndex]
        val new = top.conversionSegments[newIndex]
        if (old.inputEnd > limit || old.inputEnd > new.inputEnd) {
            oldEnd -= old.output.length
            oldIndex--
        } else if (old.inputEnd < new.inputEnd) {
            newEnd -= new.output.length
            newIndex--
        } else {
            if (newEnd == oldEnd && top.string.regionMatches(0, previousText, 0, oldEnd)) return null
            val text = previousText.substring(0, oldEnd) + top.string.substring(newEnd)
            val existing = candidates.firstOrNull { it.string == text }
            if (existing != null) {
                return existing.takeIf {
                    it.correctionMask == top.correctionMask && it.isPlainConversion(reading) &&
                        it.conversionSegments.hasBoundary(old.inputEnd, oldEnd)
                }
            }
            // The matching path can fall out of the candidate pool. A tail
            // prediction is confined to the last node, which comes from top.
            // Other corrections cannot be attributed to a particular node.
            if (!multiChunk || previousCandidate == null || previousCandidate.string != previousText ||
                !previousCandidate.isOrdinaryConversion(previousReading) ||
                !previousCandidate.hasExactPrefix() || !top.hasExactPrefix()
            ) return null
            return Candidate(
                string = text,
                type = CANDIDATE_TYPE_CONVERSION,
                length = reading.length.toUByte(),
                fullLength = reading.length,
                score = top.score,
                yomi = reading,
                leftId = previousCandidate.leftId,
                rightId = top.rightId,
                correctionMask = top.correctionMask,
                tailIncompleteSignal = top.tailIncompleteSignal,
                conversionSegments = previousPath.take(oldIndex + 1) + top.conversionSegments.drop(newIndex + 1),
            )
        }
    }
    return null
}

private fun Candidate.hasExactPrefix(): Boolean =
    correctionMask == ConversionCorrection.NONE || correctionMask == ConversionCorrection.TAIL_PREDICTION

private fun Candidate.isOrdinaryConversion(reading: String): Boolean =
    type == CANDIDATE_TYPE_CONVERSION && effectiveLength == reading.length &&
        commitText == string && presentation == null && sourceId == null &&
        !standaloneUnigramMatched && !KanaTypoUserProtection.isProtectedCandidate(this)

internal fun Candidate.isPlainConversion(reading: String): Boolean =
    isOrdinaryConversion(reading) && conversionSegments.size >= 2 &&
        resolveLiveConversionReadingBoundary(reading, string, conversionSegments, 0) != null

private fun Candidate.keepsPrefix(top: Candidate, previousText: String, limit: Int): Boolean {
    var offset = 0
    for (node in conversionSegments) {
        if (node.inputEnd > limit || !previousText.startsWith(node.output, offset)) break
        offset += node.output.length
        if (top.string.regionMatches(0, previousText, 0, offset)) continue
        val suffixLength = string.length - offset
        val topOffset = top.string.length - suffixLength
        if (top.conversionSegments.hasBoundary(node.inputEnd, topOffset) &&
            string.regionMatches(offset, top.string, topOffset, suffixLength)
        ) return true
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
    val index = indexOfFirst { it.string == candidate.string && it.commitText == candidate.commitText }
    if (index == 0) return this
    if (index < 0) return listOf(candidate) + this
    return toMutableList().apply { add(0, removeAt(index)) }
}
