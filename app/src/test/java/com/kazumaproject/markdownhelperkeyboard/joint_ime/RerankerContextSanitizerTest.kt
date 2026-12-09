package com.kazumaproject.markdownhelperkeyboard.joint_ime

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RerankerContextSanitizerTest {

    @Test
    fun stripsInvisibleWebEditorSentinelsAndBlankSpacesOnEmptyFirstLine() {
        // Chrome / WebView rich-text contenteditable with ZWSP before or after cursor.
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "\u200Bはい",
                rightRaw = "",
                insertString = "はい",
            ),
        )
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "はい\u200B",
                rightRaw = "\u200B",
                insertString = "はい",
            ),
        )
        // NBSP, BOM, and object replacement characters must also collapse to empty context.
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "\u00A0\uFEFF\uFFFCはい",
                rightRaw = "\u00A0\u200B\uFFFC",
                insertString = "はい",
            ),
        )
        // Whitespace-only lines collapse to empty strings.
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "   \u3000はい",
                rightRaw = "  \u00A0 ",
                insertString = "はい",
            ),
        )
    }

    @Test
    fun preservesRealLeftAndRightContextWhileStrippingEmbeddedSentinels() {
        assertEquals(
            "右の" to "が痛い",
            RerankerContextSanitizer.extractContext(
                leftRaw = "右の\u200Bはい",
                rightRaw = "\u200Bが痛い",
                insertString = "はい",
            ),
        )
        // Trailing space after real text is preserved (not treated as blank-only).
        assertEquals(
            "後、 " to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "後、\u00A0はい",
                rightRaw = "",
                insertString = "はい",
            ),
        )
    }

    @Test
    fun splitsLinesOnCarriageReturnAndUnicodeLineSeparators() {
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "前の行\rはい",
                rightRaw = "\r次の行",
                insertString = "はい",
            ),
        )
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "前の行\u2028はい",
                rightRaw = "\u2029次の行",
                insertString = "はい",
            ),
        )
    }

    @Test
    fun stripsWrittenComposingTextWhenActiveComposingIsNotSet() {
        assertEquals(
            "" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "\u200B東京",
                rightRaw = "",
                insertString = "とうきょう",
                activeComposing = null,
                writtenComposing = "東京",
            ),
        )
    }

    @Test
    fun rerankerTreatsSentinelOnlyContextsAsZeroContextForHai() = runBlocking {
        val hai = RerankCandidateInput(
            candidate = Candidate("はい", 1, 2u, 5281, yomi = "はい"),
            surface = "はい",
            reading = "はい",
            viterbiCost = 5281,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        val lung = RerankCandidateInput(
            candidate = Candidate("肺", 1, 2u, 6142, yomi = "はい"),
            surface = "肺",
            reading = "はい",
            viterbiCost = 6142,
            typoChannelCost = 0f,
            predictedExtraChars = 0,
            isUserOrLearnedExact = false,
            isStandaloneUnigram = false,
        )
        var capturedLeft: String? = null
        var capturedRight: String? = null
        val scorer = object : ProseLmScorer {
            override val isLoaded: Boolean = true
            override suspend fun scoreCandidates(
                leftContext: String,
                rightContext: String,
                rawInput: String,
                candidates: List<String>,
                style: String,
                timeoutMs: Long,
            ): ProseScoreResult {
                capturedLeft = leftContext
                capturedRight = rightContext
                // Give 肺 a moderate +1.53 nats LM bump (would flip with context, blocked at zero context).
                return ProseScoreResult(
                    scores = floatArrayOf(-9.45f, -7.92f),
                    elapsedMs = 3.0,
                    timedOut = false,
                )
            }
        }
        val reranker = ProseBayesianCandidateReranker(scorer)
        val result = reranker.rerank(
            leftContext = "\u200B",
            rightContext = "\u00A0\u200B",
            rawInput = "はい",
            candidates = listOf(hai, lung),
        )
        assertEquals("", capturedLeft)
        assertEquals("", capturedRight)
        assertEquals("はい", result?.first()?.string)
    }

    @Test
    fun stripsLaggingComposingHistoryAndTailTextFromAsyncEditors() {
        // Async editor lags 1 char behind raw input (`れんぶんせつ` still in editor when `を` typed).
        assertEquals(
            "だから複数のフレームにすれば" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "だから複数のフレームにすればれんぶんせつ",
                rightRaw = "",
                insertString = "れんぶんせつを",
                writtenComposing = "れんぶんせつを",
                recentComposingCandidates = listOf("れんぶんせ", "れんぶんせつ"),
            ),
        )
        // Live conversion 1-keystroke-lagging text (`連分せ` / `レン分せ`) must not leak into leftContext.
        assertEquals(
            "だから複数のフレームにすれば" to "",
            RerankerContextSanitizer.extractContext(
                leftRaw = "だから複数のフレームにすれば連分せ",
                rightRaw = "",
                insertString = "れんぶんせつ",
                activeComposing = null,
                writtenComposing = "れんぶんせつ",
                recentComposingCandidates = listOf("連分", "連分せ"),
            ),
        )
        // Unconverted `stringInTail` prefix must be stripped from rightContext.
        assertEquals(
            "だから" to "です",
            RerankerContextSanitizer.extractContext(
                leftRaw = "だかられんぶん",
                rightRaw = "せつをです",
                insertString = "れんぶん",
                tailText = "せつを",
            ),
        )
    }

    @Test
    fun advancesAnchorAfterCommitAndResetsOnNewline() {
        val anchor = "" to "。"
        val afterFirst = RerankerContextSanitizer.advanceAnchorAfterCommit(anchor, "だから複数のフレームにすれば")
        assertEquals("だから複数のフレームにすれば" to "。", afterFirst)

        val afterNewline = RerankerContextSanitizer.advanceAnchorAfterCommit(afterFirst, "\n次の行")
        assertEquals("次の行" to "。", afterNewline)

        val afterBlankNewline = RerankerContextSanitizer.advanceAnchorAfterCommit(afterNewline, "\n")
        assertEquals("" to "。", afterBlankNewline)
    }
}
