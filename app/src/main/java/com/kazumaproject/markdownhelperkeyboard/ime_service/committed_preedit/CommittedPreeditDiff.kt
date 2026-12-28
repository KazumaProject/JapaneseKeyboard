package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

/** Minimal editor edit describing how to transform an open committed-preedit sentence. */
sealed interface PreeditDiffOp {
    data object NoOp : PreeditDiffOp

    data class PureInsert(
        val offset: Int,
        val text: String,
    ) : PreeditDiffOp

    data class ReplaceRange(
        val start: Int,
        val end: Int,
        val text: String,
    ) : PreeditDiffOp
}

/**
 * Computes a UTF-16 surrogate-pair-safe minimal common-prefix/common-suffix diff
 * between two strings so editor updates rewrite only the changed slice.
 */
object CommittedPreeditDiff {

    fun compute(previous: String, next: String): PreeditDiffOp {
        if (previous == next) return PreeditDiffOp.NoOp

        val minLen = minOf(previous.length, next.length)
        var prefix = 0
        while (prefix < minLen && previous[prefix] == next[prefix]) {
            prefix++
        }
        if (prefix > 0 && Character.isHighSurrogate(previous[prefix - 1])) {
            prefix--
        }

        val remaining = minLen - prefix
        var suffix = 0
        while (
            suffix < remaining &&
            previous[previous.length - 1 - suffix] == next[next.length - 1 - suffix]
        ) {
            suffix++
        }
        if (suffix > 0 && Character.isLowSurrogate(previous[previous.length - suffix])) {
            suffix--
        }

        val diffEnd = previous.length - suffix
        val replacement = next.substring(prefix, next.length - suffix)
        return if (prefix == diffEnd) {
            PreeditDiffOp.PureInsert(offset = prefix, text = replacement)
        } else {
            PreeditDiffOp.ReplaceRange(start = prefix, end = diffEnd, text = replacement)
        }
    }
}
