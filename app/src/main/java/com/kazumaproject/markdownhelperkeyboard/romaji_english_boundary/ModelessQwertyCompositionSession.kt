package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary

import java.util.Locale

data class ModelessRenderOutcome(
    val rawPrefix: String,
    val renderedPrefix: String,
    val segmentResult: BoundarySegmentResult?,
    val usedEngine: Boolean,
)

data class ModelessSessionSnapshot(
    val rawPrefix: String,
    val rawTail: String,
    val renderedPrefix: String,
    val renderedTail: String,
    val prevTailStart: Int,
    val prevTailLang: BoundarySpanLang,
    val lastResult: BoundarySegmentResult?,
)

/**
 * Holds the lossless raw ASCII buffer and hysteresis state for modeless Romaji/English typing
 * across both the software `QWERTY (Modeless)` keyboard and physical keyboard modeless mode.
 */
class ModelessQwertyCompositionSession {
    private val lock = Any()
    private var _rawPrefix: String = ""
    private var _rawTail: String = ""
    private var _renderedPrefix: String = ""
    private var _renderedTail: String = ""
    private var _lastResult: BoundarySegmentResult? = null
    private var prevTailStart: Int = -1
    private var prevTailLang: BoundarySpanLang = BoundarySpanLang.RO

    val rawPrefix: String
        get() = synchronized(lock) { _rawPrefix }
    val rawTail: String
        get() = synchronized(lock) { _rawTail }
    val renderedPrefix: String
        get() = synchronized(lock) { _renderedPrefix }
    val renderedTail: String
        get() = synchronized(lock) { _renderedTail }
    val lastResult: BoundarySegmentResult?
        get() = synchronized(lock) { _lastResult }

    fun isActive(): Boolean = synchronized(lock) { _rawPrefix.isNotEmpty() || _rawTail.isNotEmpty() }

    fun clear() = synchronized(lock) {
        clearLocked()
    }

    private fun clearLocked() {
        _rawPrefix = ""
        _rawTail = ""
        _renderedPrefix = ""
        _renderedTail = ""
        _lastResult = null
        prevTailStart = -1
        prevTailLang = BoundarySpanLang.RO
    }

    fun snapshot(): ModelessSessionSnapshot? = synchronized(lock) {
        if (_rawPrefix.isEmpty() && _rawTail.isEmpty()) return null
        ModelessSessionSnapshot(
            rawPrefix = _rawPrefix,
            rawTail = _rawTail,
            renderedPrefix = _renderedPrefix,
            renderedTail = _renderedTail,
            prevTailStart = prevTailStart,
            prevTailLang = prevTailLang,
            lastResult = _lastResult,
        )
    }

    /**
     * Returns an immutable snapshot if this session is active and still matches
     * [currentInput]/[currentTail]. Never mutates or clears session state.
     */
    fun snapshotIfMatches(currentInput: String, currentTail: String): ModelessSessionSnapshot? = synchronized(lock) {
        if (_rawPrefix.isEmpty() && _rawTail.isEmpty()) return null
        if (_renderedPrefix != currentInput || _renderedTail != currentTail) return null
        ModelessSessionSnapshot(
            rawPrefix = _rawPrefix,
            rawTail = _rawTail,
            renderedPrefix = _renderedPrefix,
            renderedTail = _renderedTail,
            prevTailStart = prevTailStart,
            prevTailLang = prevTailLang,
            lastResult = _lastResult,
        )
    }

    /**
     * Updates the cached rendered prefix after an external trailing-'n' flush while preserving
     * the lossless raw ASCII buffer and hysteresis state.
     */
    fun acceptFlushedRenderedPrefix(beforeInput: String, afterInput: String): Boolean = synchronized(lock) {
        if ((_rawPrefix.isEmpty() && _rawTail.isEmpty()) ||
            _renderedPrefix != beforeInput ||
            beforeInput == afterInput
        ) {
            return false
        }
        _renderedPrefix = afterInput
        return true
    }

    fun restore(snapshot: ModelessSessionSnapshot?) = synchronized(lock) {
        if (snapshot == null) {
            clearLocked()
            return
        }
        _rawPrefix = snapshot.rawPrefix
        _rawTail = snapshot.rawTail
        _renderedPrefix = snapshot.renderedPrefix
        _renderedTail = snapshot.renderedTail
        prevTailStart = snapshot.prevTailStart
        prevTailLang = snapshot.prevTailLang
        _lastResult = snapshot.lastResult
    }

    /**
     * Verifies that external preedit state still matches what this session last rendered.
     * Clears the session immediately on mismatch so out-of-band edits never corrupt input.
     */
    fun syncCheck(currentInput: String, currentTail: String): Boolean = synchronized(lock) {
        if (_rawPrefix.isEmpty() && _rawTail.isEmpty()) return false
        if (_renderedPrefix != currentInput || _renderedTail != currentTail) {
            clearLocked()
            return false
        }
        return true
    }

    fun appendChar(
        ch: Char,
        leftContext: String,
        engine: RomajiEnglishBoundaryEngine?,
        romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
        canonicalCasingEnabled: Boolean,
        halfWidthNumber: Boolean,
        halfWidthSymbol: Boolean,
        currentInput: String,
        currentTail: String,
    ): ModelessRenderOutcome = synchronized(lock) {
        val active = _rawPrefix.isNotEmpty() || _rawTail.isNotEmpty()
        if (currentInput.isEmpty() && currentTail.isEmpty()) {
            clearLocked()
        } else if (active && (_renderedPrefix != currentInput || _renderedTail != currentTail)) {
            clearLocked()
        }
        val nextRaw = _rawPrefix + ch
        recomputeLocked(
            nextRaw = nextRaw,
            leftContext = leftContext,
            engine = engine,
            romajiToKana = romajiToKana,
            canonicalCasingEnabled = canonicalCasingEnabled,
            halfWidthNumber = halfWidthNumber,
            halfWidthSymbol = halfWidthSymbol,
        )
    }

    fun deleteLastChar(
        leftContext: String,
        engine: RomajiEnglishBoundaryEngine?,
        romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
        canonicalCasingEnabled: Boolean,
        halfWidthNumber: Boolean,
        halfWidthSymbol: Boolean,
    ): ModelessRenderOutcome? = synchronized(lock) {
        if (_rawPrefix.isEmpty()) {
            clearLocked()
            return null
        }
        val nextRaw = _rawPrefix.dropLast(1)
        if (nextRaw.isEmpty()) {
            clearLocked()
            return ModelessRenderOutcome("", "", null, usedEngine = true)
        }
        recomputeLocked(
            nextRaw = nextRaw,
            leftContext = leftContext,
            engine = engine,
            romajiToKana = romajiToKana,
            canonicalCasingEnabled = canonicalCasingEnabled,
            halfWidthNumber = halfWidthNumber,
            halfWidthSymbol = halfWidthSymbol,
        )
    }

    fun resegmentCurrent(
        leftContext: String,
        engine: RomajiEnglishBoundaryEngine?,
        romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
        canonicalCasingEnabled: Boolean,
        halfWidthNumber: Boolean,
        halfWidthSymbol: Boolean,
    ): ModelessRenderOutcome? = synchronized(lock) {
        if (_rawPrefix.isEmpty()) return null
        recomputeLocked(
            nextRaw = _rawPrefix,
            leftContext = leftContext,
            engine = engine,
            romajiToKana = romajiToKana,
            canonicalCasingEnabled = canonicalCasingEnabled,
            halfWidthNumber = halfWidthNumber,
            halfWidthSymbol = halfWidthSymbol,
        )
    }

    private fun recomputeLocked(
        nextRaw: String,
        leftContext: String,
        engine: RomajiEnglishBoundaryEngine?,
        romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
        canonicalCasingEnabled: Boolean,
        halfWidthNumber: Boolean,
        halfWidthSymbol: Boolean,
    ): ModelessRenderOutcome {
        val loadedEngine = engine?.takeIf { it.isLoaded }
        val result = if (loadedEngine != null && nextRaw.length <= MAX_NATIVE_INPUT_LEN && isAsciiPrintable(nextRaw)) {
            loadedEngine.segment(
                leftCtx = leftContext,
                rawAscii = nextRaw,
                prevTailStart = prevTailStart,
                prevTailLang = prevTailLang,
                stickyBonus = loadedEngine.thresholds.hysteresisMargin,
                computeTop2 = true,
            )
        } else {
            null
        }
        _rawPrefix = nextRaw
        _lastResult = result

        val rendered = if (result != null && result.top1Spans.isNotEmpty()) {
            val tailSpan = result.top1Spans.last()
            prevTailStart = tailSpan.start
            prevTailLang = tailSpan.lang
            renderSpans(
                raw = nextRaw,
                spans = result.top1Spans,
                engine = loadedEngine,
                romajiToKana = romajiToKana,
                canonicalCasingEnabled = canonicalCasingEnabled,
                halfWidthNumber = halfWidthNumber,
                halfWidthSymbol = halfWidthSymbol,
                finalizeTrailingSpan = false,
            )
        } else {
            prevTailStart = -1
            prevTailLang = BoundarySpanLang.RO
            romajiToKana(nextRaw, false)
        }
        _renderedPrefix = rendered
        return ModelessRenderOutcome(
            rawPrefix = nextRaw,
            renderedPrefix = rendered,
            segmentResult = result,
            usedEngine = result != null,
        )
    }

    fun isHighConfidencePureEnglish(
        smartSpaceMarginOverride: Float? = null,
        engine: RomajiEnglishBoundaryEngine? = null,
    ): Boolean = synchronized(lock) {
        val res = _lastResult ?: return false
        if (res.top1Spans.isEmpty()) return false
        if (res.top1Spans.any { it.lang == BoundarySpanLang.RO }) return false
        if (res.top1Spans.none { it.lang == BoundarySpanLang.EN }) return false
        val threshold = smartSpaceMarginOverride ?: engine?.thresholds?.smartSpaceMargin ?: 1.5f
        res.calibratedMargin >= threshold
    }

    /**
     * Returns the English/Romaji token at the end or within [rawPrefix] suitable for quick
     * dynamic rule registration from a candidate long-press menu.
     */
    fun primaryAsciiRuleCandidate(): Pair<String, BoundarySpanLang>? = synchronized(lock) {
        val res = _lastResult ?: return null
        val enSpan = res.top1Spans.lastOrNull { it.lang == BoundarySpanLang.EN }
        if (enSpan != null && enSpan.end > enSpan.start) {
            val word = _rawPrefix.substring(enSpan.start, enSpan.end)
            if (RomajiEnglishBoundaryRuleRepository.normalizeWordKey(word) != null) {
                return word to BoundarySpanLang.EN
            }
        }
        val roSpan = res.top1Spans.lastOrNull { it.lang == BoundarySpanLang.RO }
        if (roSpan != null && roSpan.end > roSpan.start) {
            val word = _rawPrefix.substring(roSpan.start, roSpan.end)
            if (RomajiEnglishBoundaryRuleRepository.normalizeWordKey(word) != null) {
                return word to BoundarySpanLang.RO
            }
        }
        null
    }

    companion object {
        private const val MAX_NATIVE_INPUT_LEN = 256

        fun isAsciiPrintable(text: String): Boolean =
            text.all { it.code in 0x20..0x7E }

        fun isModelessInputChar(ch: Char): Boolean =
            ch.code in 0x21..0x7E

        fun normalizeLeftContext(raw: String, maxChars: Int = 16): String {
            val currentLine = raw.substringAfterLast('\n').substringAfterLast('\r')
            return if (currentLine.length > maxChars) currentLine.takeLast(maxChars) else currentLine
        }

        fun renderSpans(
            raw: String,
            spans: List<BoundarySpan>,
            engine: RomajiEnglishBoundaryEngine?,
            romajiToKana: (romaji: String, flushTrailingN: Boolean) -> String,
            canonicalCasingEnabled: Boolean,
            halfWidthNumber: Boolean,
            halfWidthSymbol: Boolean,
            finalizeTrailingSpan: Boolean,
        ): String {
            if (spans.isEmpty()) return romajiToKana(raw, finalizeTrailingSpan)
            val sb = StringBuilder(raw.length * 2)
            for (i in spans.indices) {
                val span = spans[i]
                if (span.start < 0 || span.end > raw.length || span.end <= span.start) continue
                val piece = raw.substring(span.start, span.end)
                val isLast = (i == spans.lastIndex)
                when (span.lang) {
                    BoundarySpanLang.RO -> {
                        val flushN = !isLast || finalizeTrailingSpan
                        sb.append(romajiToKana(piece, flushN))
                    }

                    BoundarySpanLang.EN -> {
                        val allowCanon = canonicalCasingEnabled && (!isLast || finalizeTrailingSpan)
                        if (allowCanon && piece.none { it in 'A'..'Z' }) {
                            val lower = piece.lowercase(Locale.ROOT)
                            val canon = engine?.canonicalForEnWord(lower)
                            sb.append(canon ?: piece)
                        } else {
                            sb.append(piece)
                        }
                    }

                    BoundarySpanLang.SYM -> {
                        val adjEn = (i > 0 && spans[i - 1].lang == BoundarySpanLang.EN) ||
                            (!isLast && spans[i + 1].lang == BoundarySpanLang.EN)
                        if (adjEn) {
                            sb.append(piece)
                        } else {
                            sb.append(formatSymbolSpan(piece, halfWidthNumber, halfWidthSymbol))
                        }
                    }
                }
            }
            return sb.toString()
        }

        private fun formatSymbolSpan(
            piece: String,
            halfWidthNumber: Boolean,
            halfWidthSymbol: Boolean,
        ): String = buildString(piece.length) {
            for (c in piece) {
                when {
                    c == ' ' -> append(c)
                    c in '0'..'9' -> append(if (halfWidthNumber) c else (c.code + 0xFEE0).toChar())
                    !halfWidthSymbol && c == ',' -> append('、')
                    !halfWidthSymbol && c == '.' -> append('。')
                    !halfWidthSymbol && c == '-' -> append('ー')
                    c in '!'..'~' -> append(if (halfWidthSymbol) c else (c.code + 0xFEE0).toChar())
                    else -> append(c)
                }
            }
        }
    }
}
