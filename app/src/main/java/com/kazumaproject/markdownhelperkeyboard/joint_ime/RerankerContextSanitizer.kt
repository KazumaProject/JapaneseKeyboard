package com.kazumaproject.markdownhelperkeyboard.joint_ime

/**
 * Sanitizes left/right editor text read from Android [android.view.inputmethod.InputConnection]
 * before passing it to Layer C reranking and context guards.
 *
 * Rich-text web editors (Chrome / WebView `contenteditable`, Lexical, ProseMirror, Slate, etc.)
 * frequently keep invisible sentinels (`U+200B` ZWSP, `U+FEFF` BOM, `U+FFFC` object replacement)
 * or non-breaking spaces (`U+00A0`) on empty lines. Kotlin's `String.isNotBlank()` treats those
 * characters as non-blank text, which can falsely activate contextual reranking or `hasRightContext`
 * guards on an otherwise empty first line.
 */
object RerankerContextSanitizer {

    /**
     * Removes invisible editor sentinel / format / control characters (while keeping line breaks
     * and tabs) and normalizes non-breaking / narrow Unicode space separators to ASCII `' '`.
     *
     * Returns [text] unchanged with zero allocation when no character requires sanitization.
     */
    fun sanitize(text: String): String {
        if (text.isEmpty()) return text
        var firstChangeIdx = -1
        for (i in text.indices) {
            val ch = text[i]
            if (isInvisibleContextSentinel(ch) || isNonStandardSpace(ch)) {
                firstChangeIdx = i
                break
            }
        }
        if (firstChangeIdx < 0) return text

        val sb = StringBuilder(text.length)
        if (firstChangeIdx > 0) {
            sb.append(text, 0, firstChangeIdx)
        }
        for (i in firstChangeIdx until text.length) {
            val ch = text[i]
            when {
                isInvisibleContextSentinel(ch) -> Unit
                isNonStandardSpace(ch) -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Extracts sanitized single-line `(leftContext, rightContext)` from raw `InputConnection`
     * strings, stripping the active composing suffix from [leftRaw] (including fallback matching
     * against [recentComposingCandidates] for async/lagging editors) and stripping any active
     * unconverted [tailText] prefix from [rightRaw] after removing invisible sentinels.
     * Blank-only lines collapse to `""`.
     */
    fun extractContext(
        leftRaw: String,
        rightRaw: String,
        insertString: String,
        activeComposing: String? = null,
        writtenComposing: String? = null,
        recentComposingCandidates: List<String> = emptyList(),
        tailText: String = "",
    ): Pair<String, String> {
        val sanitizedLeft = sanitize(leftRaw)
        val stripCandidates = buildList {
            if (insertString.isNotEmpty()) add(insertString)
            activeComposing?.let(::sanitize)?.takeIf { it.isNotEmpty() }?.let(::add)
            writtenComposing?.let(::sanitize)?.takeIf { it.isNotEmpty() }?.let(::add)
            for (recent in recentComposingCandidates) {
                val clean = sanitize(recent)
                if (clean.isNotEmpty()) add(clean)
            }
            if (insertString.length > 1) {
                add(insertString.dropLast(1))
            }
        }
        // Prefer the longest matching composing suffix so partial overlaps cannot leave stale
        // fragments behind (e.g. `れんぶんせつ` vs `れんぶんせ` or live-converted `連分せ`).
        val matchedSuffix = stripCandidates
            .asSequence()
            .filter { sanitizedLeft.endsWith(it) }
            .maxByOrNull { it.length }
        val strippedLeft = if (matchedSuffix != null) {
            sanitizedLeft.dropLast(matchedSuffix.length)
        } else {
            sanitizedLeft
        }
        val leftLine = substringAfterLastLineBreak(strippedLeft)
        val leftContext = if (leftLine.isBlank()) "" else leftLine

        val sanitizedRightRaw = sanitize(rightRaw)
        val sanitizedTail = sanitize(tailText)
        val strippedRight = if (sanitizedTail.isNotEmpty() && sanitizedRightRaw.startsWith(sanitizedTail)) {
            sanitizedRightRaw.substring(sanitizedTail.length)
        } else {
            sanitizedRightRaw
        }
        val rightLine = substringBeforeFirstLineBreak(strippedRight)
        val rightContext = if (rightLine.isBlank()) "" else rightLine

        return leftContext to rightContext
    }

    /**
     * Advances a previously captured single-line `(leftContext, rightContext)` anchor after
     * committing [committedText], clipping to [maxLeftChars] without needing an extra IPC read.
     */
    fun advanceAnchorAfterCommit(
        anchor: Pair<String, String>,
        committedText: CharSequence?,
        maxLeftChars: Int = CandidateReranker.MAX_LEFT_CONTEXT_CHARS,
    ): Pair<String, String> {
        val committed = sanitize(committedText?.toString().orEmpty())
        if (committed.isEmpty()) return anchor
        val combined = anchor.first + committed
        val line = substringAfterLastLineBreak(combined)
        val nextLeft = when {
            line.isBlank() -> ""
            line.length <= maxLeftChars -> line
            else -> line.substring(line.length - maxLeftChars)
        }
        return nextLeft to anchor.second
    }

    /**
     * Sanitizes an already-extracted single-line context fragment (used by [CandidateReranker]
     * clipping helpers so direct callers are protected against invisible sentinels as well).
     */
    fun sanitizeFragment(text: String): String {
        if (text.isEmpty()) return ""
        val sanitized = sanitize(text)
        return if (sanitized.isBlank()) "" else sanitized
    }

    private fun substringAfterLastLineBreak(text: String): String {
        for (i in text.length - 1 downTo 0) {
            if (isLineBreak(text[i])) {
                return text.substring(i + 1)
            }
        }
        return text
    }

    private fun substringBeforeFirstLineBreak(text: String): String {
        for (i in text.indices) {
            if (isLineBreak(text[i])) {
                return text.substring(0, i)
            }
        }
        return text
    }

    private fun isLineBreak(ch: Char): Boolean =
        ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029'

    private fun isNonStandardSpace(ch: Char): Boolean = when (ch) {
        '\u00A0', // NO-BREAK SPACE
        '\u1680', // OGHAM SPACE MARK
        '\u202F', // NARROW NO-BREAK SPACE
        '\u205F', // MEDIUM MATHEMATICAL SPACE
        -> true
        in '\u2000'..'\u200A' -> true // EN/EM/THIN/HAIR spaces
        else -> false
    }

    private fun isInvisibleContextSentinel(ch: Char): Boolean = when (ch) {
        '\u00AD', // SOFT HYPHEN
        '\u200B', // ZERO WIDTH SPACE
        '\u200C', // ZERO WIDTH NON-JOINER
        '\u200E', // LEFT-TO-RIGHT MARK
        '\u200F', // RIGHT-TO-LEFT MARK
        '\uFEFF', // ZERO WIDTH NO-BREAK SPACE / BOM
        '\uFFFC', // OBJECT REPLACEMENT CHARACTER
        -> true
        in '\u202A'..'\u202E', // Bidi embeddings / overrides
        in '\u2060'..'\u2069', // Word joiner / invisible operators / bidi isolates
        -> true
        else -> ch != '\n' && ch != '\r' && ch != '\t' && ch.category == CharCategory.CONTROL
    }
}
