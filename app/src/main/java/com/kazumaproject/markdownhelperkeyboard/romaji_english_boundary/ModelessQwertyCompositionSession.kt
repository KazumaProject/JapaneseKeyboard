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
    var rawPrefix: String = ""
        private set
    var rawTail: String = ""
        private set
    var renderedPrefix: String = ""
        private set
    var renderedTail: String = ""
        private set
    var lastResult: BoundarySegmentResult? = null
        private set
    private var prevTailStart: Int = -1
    private var prevTailLang: BoundarySpanLang = BoundarySpanLang.RO

    fun isActive(): Boolean = rawPrefix.isNotEmpty() || rawTail.isNotEmpty()

    fun clear() {
        rawPrefix = ""
        rawTail = ""
        renderedPrefix = ""
        renderedTail = ""
        lastResult = null
        prevTailStart = -1
        prevTailLang = BoundarySpanLang.RO
    }

    fun snapshot(): ModelessSessionSnapshot? {
        if (!isActive()) return null
        return ModelessSessionSnapshot(
            rawPrefix = rawPrefix,
            rawTail = rawTail,
            renderedPrefix = renderedPrefix,
            renderedTail = renderedTail,
            prevTailStart = prevTailStart,
            prevTailLang = prevTailLang,
            lastResult = lastResult,
        )
    }

    fun restore(snapshot: ModelessSessionSnapshot?) {
        if (snapshot == null) {
            clear()
            return
        }
        rawPrefix = snapshot.rawPrefix
        rawTail = snapshot.rawTail
        renderedPrefix = snapshot.renderedPrefix
        renderedTail = snapshot.renderedTail
        prevTailStart = snapshot.prevTailStart
        prevTailLang = snapshot.prevTailLang
        lastResult = snapshot.lastResult
    }

    /**
     * Verifies that external preedit state still matches what this session last rendered.
     * Clears the session immediately on mismatch so out-of-band edits never corrupt input.
     */
    fun syncCheck(currentInput: String, currentTail: String): Boolean {
        if (!isActive()) return false
        if (renderedPrefix != currentInput || renderedTail != currentTail) {
            clear()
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
    ): ModelessRenderOutcome {
        if (currentInput.isEmpty() && currentTail.isEmpty()) {
            clear()
        } else if (isActive() && (renderedPrefix != currentInput || renderedTail != currentTail)) {
            clear()
        }
        val nextRaw = rawPrefix + ch
        return recompute(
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
    ): ModelessRenderOutcome? {
        if (rawPrefix.isEmpty()) {
            clear()
            return null
        }
        val nextRaw = rawPrefix.dropLast(1)
        if (nextRaw.isEmpty()) {
            clear()
            return ModelessRenderOutcome("", "", null, usedEngine = true)
        }
        return recompute(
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
    ): ModelessRenderOutcome? {
        if (rawPrefix.isEmpty()) return null
        return recompute(
            nextRaw = rawPrefix,
            leftContext = leftContext,
            engine = engine,
            romajiToKana = romajiToKana,
            canonicalCasingEnabled = canonicalCasingEnabled,
            halfWidthNumber = halfWidthNumber,
            halfWidthSymbol = halfWidthSymbol,
        )
    }

    private fun recompute(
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
        rawPrefix = nextRaw
        lastResult = result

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
        renderedPrefix = rendered
        return ModelessRenderOutcome(
            rawPrefix = nextRaw,
            renderedPrefix = rendered,
            segmentResult = result,
            usedEngine = result != null,
        )
    }

    fun isHighConfidencePureEnglish(smartSpaceMarginOverride: Float? = null, engine: RomajiEnglishBoundaryEngine? = null): Boolean {
        val res = lastResult ?: return false
        if (res.top1Spans.isEmpty()) return false
        if (res.top1Spans.any { it.lang == BoundarySpanLang.RO }) return false
        if (res.top1Spans.none { it.lang == BoundarySpanLang.EN }) return false
        val threshold = smartSpaceMarginOverride ?: engine?.thresholds?.smartSpaceMargin ?: 1.5f
        return res.calibratedMargin >= threshold
    }

    /**
     * Returns the English/Romaji token at the end or within [rawPrefix] suitable for quick
     * dynamic rule registration from a candidate long-press menu.
     */
    fun primaryAsciiRuleCandidate(): Pair<String, BoundarySpanLang>? {
        val res = lastResult ?: return null
        val enSpan = res.top1Spans.lastOrNull { it.lang == BoundarySpanLang.EN }
        if (enSpan != null && enSpan.end > enSpan.start) {
            val word = rawPrefix.substring(enSpan.start, enSpan.end)
            if (RomajiEnglishBoundaryRuleRepository.normalizeWordKey(word) != null) {
                return word to BoundarySpanLang.EN
            }
        }
        val roSpan = res.top1Spans.lastOrNull { it.lang == BoundarySpanLang.RO }
        if (roSpan != null && roSpan.end > roSpan.start) {
            val word = rawPrefix.substring(roSpan.start, roSpan.end)
            if (RomajiEnglishBoundaryRuleRepository.normalizeWordKey(word) != null) {
                return word to BoundarySpanLang.RO
            }
        }
        return null
    }

    companion object {
        private const val MAX_NATIVE_INPUT_LEN = 256

        fun isAsciiPrintable(text: String): Boolean =
            text.all { it.code in 0x20..0x7E }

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
                        val nextPieceFirst = if (!isLast) raw.getOrNull(spans[i + 1].start)?.lowercaseChar() else null
                        val flushN = if (isLast) {
                            finalizeTrailingSpan
                        } else {
                            nextPieceFirst == null || nextPieceFirst !in "aiueoyn"
                        }
                        sb.append(romajiToKana(piece, flushN))
                    }

                    BoundarySpanLang.EN -> {
                        val allowCanon = canonicalCasingEnabled && (!isLast || finalizeTrailingSpan)
                        if (allowCanon && piece.all { it in 'a'..'z' || it in '0'..'9' }) {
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
