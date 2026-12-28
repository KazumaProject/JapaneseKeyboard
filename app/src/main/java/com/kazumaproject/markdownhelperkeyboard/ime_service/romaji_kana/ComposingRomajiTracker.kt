package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

/**
 * Tracks the exact raw ASCII/Romaji keystrokes aligned to the active preedit (`input + tail`).
 *
 * Unlike reverse-translating converted kana (`ごおgぇ` -> `googxe`), keeping span-aligned raw
 * keystrokes preserves lossless input such as `google`, `apple`, `hello`, `line`, and `anko`
 * across incremental romaji conversion, trailing `n -> ん` flushes, Backspace, forward delete,
 * cursor moves (`shrinkLeft` / `extendRight` / `splitAt` / `promoteTail`), and Undo/Redo.
 *
 * Any edit that breaks span alignment (e.g. mid-span edit, dakuten transform, voice/flick input)
 * clears the tracker so callers safely fall back to reverse lookup instead of returning stale text.
 */
internal class ComposingRomajiTracker {
    data class Span(val surface: String, val raw: String)

    private val spans = ArrayList<Span>()
    private var totalSurfaceLength = 0

    @Synchronized
    fun isEmpty(): Boolean = spans.isEmpty()

    @Synchronized
    fun clear() {
        spans.clear()
        totalSurfaceLength = 0
    }

    @Synchronized
    fun snapshot(): List<Span>? = if (spans.isEmpty()) null else spans.toList()

    @Synchronized
    fun restore(snapshot: List<Span>?) {
        spans.clear()
        totalSurfaceLength = 0
        if (snapshot.isNullOrEmpty()) return
        var len = 0
        for (span in snapshot) {
            if (span.surface.isEmpty()) continue
            len += span.surface.length
            if (len > MAX_TRACKED_CHARS || spans.size >= MAX_TRACKED_SPANS) {
                clear()
                return
            }
            spans.add(span)
        }
        totalSurfaceLength = len
    }

    /**
     * Records a romaji conversion or literal keystroke transition on the focused [beforeInput]
     * prefix while leaving any tracked [tail] spans intact.
     */
    @Synchronized
    fun recordTransition(
        beforeInput: String,
        afterInput: String,
        rawAppended: String,
        tail: String,
    ) {
        if (rawAppended.isEmpty()) {
            onEdit(beforeInput, afterInput, tail)
            return
        }
        if (afterInput.length + tail.length > MAX_TRACKED_CHARS) {
            clear()
            return
        }
        val normalizedRaw = normalizeRawAscii(rawAppended)
        if (spans.isEmpty()) {
            if (beforeInput.isEmpty() && tail.isEmpty() && afterInput.isNotEmpty()) {
                spans.add(Span(afterInput, normalizedRaw))
                totalSurfaceLength = afterInput.length
            }
            return
        }
        if (!matches(beforeInput, tail)) {
            clear()
            return
        }
        val inputEndSpanIdx = spanIndexAtOffset(beforeInput.length)
        if (inputEndSpanIdx < 0) {
            clear()
            return
        }

        val lcp = commonPrefixLength(beforeInput, afterInput)
        var replaceStartSpanIdx = 0
        var replaceStartOffset = 0
        while (replaceStartSpanIdx < inputEndSpanIdx) {
            val nextEnd = replaceStartOffset + spans[replaceStartSpanIdx].surface.length
            if (nextEnd > lcp) break
            replaceStartOffset = nextEnd
            replaceStartSpanIdx++
        }

        val replacedRaw = buildString {
            for (idx in replaceStartSpanIdx until inputEndSpanIdx) {
                append(spans[idx].raw)
            }
        }
        val newSurface = afterInput.substring(replaceStartOffset)
        val replacement = buildReplacementSpans(
            newSurface = newSurface,
            replacedRaw = replacedRaw,
            appendedRaw = normalizedRaw,
        )
        replaceSpanRange(replaceStartSpanIdx, inputEndSpanIdx, replacement)
        if (spans.size > MAX_TRACKED_SPANS || totalSurfaceLength > MAX_TRACKED_CHARS) {
            clear()
        }
    }

    /**
     * Records a trailing `n`/`ｎ` -> `ん` flush so the raw keystroke `'n'` is preserved
     * (e.g. `login`: `ぉぎn` -> `ぉぎん` keeps raw `"login"`).
     */
    @Synchronized
    fun recordFlush(beforeInput: String, afterInput: String, tail: String) {
        if (spans.isEmpty() || beforeInput == afterInput) return
        if (!matches(beforeInput, tail)) {
            clear()
            return
        }
        val inputEndSpanIdx = spanIndexAtOffset(beforeInput.length)
        if (inputEndSpanIdx <= 0) {
            clear()
            return
        }
        val lastSpan = spans[inputEndSpanIdx - 1]
        if (
            afterInput.length == beforeInput.length &&
            beforeInput.regionMatches(0, afterInput, 0, beforeInput.length - 1) &&
            afterInput.endsWith('ん') &&
            (lastSpan.surface == "n" || lastSpan.surface == "ｎ")
        ) {
            spans[inputEndSpanIdx - 1] = Span("ん", lastSpan.raw)
            return
        }
        clear()
    }

    /**
     * Synchronizes tracked spans with any mutation of `_inputString` / `stringInTail`.
     * Called from `IMEService.beforeInputStringChange`.
     */
    @Synchronized
    fun onEdit(currentInput: String, nextInput: String, nextTail: String) {
        if (spans.isEmpty()) return
        if (nextInput.isEmpty() && nextTail.isEmpty()) {
            clear()
            return
        }
        // Fast path: already recorded via recordTransition/recordFlush/restore, or cursor move
        // (shrinkLeft / extendRight / splitAt) that preserves fullText = input + tail.
        if (matches(nextInput, nextTail)) return

        // Case 1: Backspace trimmed the focused input prefix while keeping tail unchanged.
        if (
            nextInput.length < currentInput.length &&
            currentInput.startsWith(nextInput) &&
            matches(currentInput, nextTail)
        ) {
            val oldInputEndIdx = spanIndexAtOffset(currentInput.length)
            val newInputEndIdx = spanIndexAtOffset(nextInput.length)
            if (oldInputEndIdx >= 0 && newInputEndIdx >= 0) {
                replaceSpanRange(newInputEndIdx, oldInputEndIdx, emptyList())
                return
            }
            clear()
            return
        }

        // Case 2: Forward delete trimmed the front of tail while keeping input unchanged.
        val expectedTailLen = totalSurfaceLength - currentInput.length
        if (nextInput == currentInput && nextTail.length < expectedTailLen) {
            val inputEndIdx = spanIndexAtOffset(currentInput.length)
            val newTailStartOffset = totalSurfaceLength - nextTail.length
            val newTailStartIdx = spanIndexAtOffset(newTailStartOffset)
            if (
                inputEndIdx >= 0 &&
                newTailStartIdx >= inputEndIdx &&
                matchesSpanRange(0, inputEndIdx, nextInput) &&
                matchesSpanRange(newTailStartIdx, spans.size, nextTail)
            ) {
                replaceSpanRange(inputEndIdx, newTailStartIdx, emptyList())
                return
            }
            clear()
            return
        }

        // Case 3: Prefix committed and remaining tail promoted into focused input.
        if (
            nextTail.isEmpty() &&
            currentInput.isNotEmpty() &&
            currentInput.length + nextInput.length == totalSurfaceLength
        ) {
            val suffixStartIdx = spanIndexAtOffset(currentInput.length)
            if (suffixStartIdx > 0 && matchesSpanRange(suffixStartIdx, spans.size, nextInput)) {
                replaceSpanRange(0, suffixStartIdx, emptyList())
                return
            }
        }

        clear()
    }

    /**
     * Returns the exact raw typed string corresponding to [focusedInput] if it aligns with
     * the leading spans of the tracked preedit, or `null` otherwise.
     */
    @Synchronized
    fun rawRomajiFor(focusedInput: String): String? {
        if (spans.isEmpty() || focusedInput.isEmpty() || focusedInput.length > totalSurfaceLength) {
            return null
        }
        var offset = 0
        val raw = StringBuilder()
        for (span in spans) {
            val surface = span.surface
            if (offset + surface.length > focusedInput.length) return null
            if (!focusedInput.regionMatches(offset, surface, 0, surface.length)) return null
            // A direct kana key on a romaji layout is already a reading, not a romaji key.
            // Let callers reverse-convert it, but keep earlier spans available after Backspace.
            if (span.raw.any { it !in ' '..'~' }) return null
            raw.append(span.raw)
            offset += surface.length
            if (offset == focusedInput.length) return raw.toString()
        }
        return null
    }

    private fun buildReplacementSpans(
        newSurface: String,
        replacedRaw: String,
        appendedRaw: String,
    ): List<Span> {
        if (newSurface.isEmpty()) return emptyList()
        if (newSurface.length == 2 && replacedRaw.length == 1 && appendedRaw.length == 1) {
            // Sokuon carry ("p" + "p" -> "っp" / "っｐ") keeps each char in its own span
            // so Backspace or subsequent syllable completion stays span-aligned.
            if (
                newSurface[0] == 'っ' &&
                newSurface[1].toHalfWidthAscii() == appendedRaw[0]
            ) {
                return listOf(
                    Span("っ", replacedRaw),
                    Span(newSurface.substring(1), appendedRaw),
                )
            }
            // Auto-n carry ("n" + "k" -> "んk", "n" + "." -> "ん。") keeps 'ん' and the
            // following char in separate spans.
            if (newSurface[0] == 'ん' && replacedRaw == "n") {
                return listOf(
                    Span("ん", replacedRaw),
                    Span(newSurface.substring(1), appendedRaw),
                )
            }
        }
        return listOf(Span(newSurface, replacedRaw + appendedRaw))
    }

    private fun replaceSpanRange(startIdx: Int, endIdx: Int, replacement: List<Span>) {
        var removedLen = 0
        for (idx in startIdx until endIdx) {
            removedLen += spans[idx].surface.length
        }
        var addedLen = 0
        for (span in replacement) {
            addedLen += span.surface.length
        }
        spans.subList(startIdx, endIdx).clear()
        if (replacement.isNotEmpty()) {
            spans.addAll(startIdx, replacement)
        }
        totalSurfaceLength += addedLen - removedLen
    }

    private fun spanIndexAtOffset(targetOffset: Int): Int {
        if (targetOffset == 0) return 0
        if (targetOffset == totalSurfaceLength) return spans.size
        var offset = 0
        for (i in spans.indices) {
            offset += spans[i].surface.length
            if (offset == targetOffset) return i + 1
            if (offset > targetOffset) return -1
        }
        return -1
    }

    private fun matches(input: String, tail: String): Boolean {
        if (input.length + tail.length != totalSurfaceLength) return false
        var offset = 0
        val inputLen = input.length
        for (span in spans) {
            val surface = span.surface
            for (j in 0 until surface.length) {
                val expected = if (offset < inputLen) input[offset] else tail[offset - inputLen]
                if (surface[j] != expected) return false
                offset++
            }
        }
        return true
    }

    private fun matchesSpanRange(startIdx: Int, endIdx: Int, expected: String): Boolean {
        var offset = 0
        for (idx in startIdx until endIdx) {
            val surface = spans[idx].surface
            if (offset + surface.length > expected.length) return false
            if (!expected.regionMatches(offset, surface, 0, surface.length)) return false
            offset += surface.length
        }
        return offset == expected.length
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }

    private fun normalizeRawAscii(text: String): String = buildString(text.length) {
        for (ch in text) append(ch.toHalfWidthAscii())
    }

    private fun Char.toHalfWidthAscii(): Char =
        if (this in '！'..'～') (code - 0xFEE0).toChar() else this

    private companion object {
        const val MAX_TRACKED_SPANS = 256
        const val MAX_TRACKED_CHARS = 512
    }
}
