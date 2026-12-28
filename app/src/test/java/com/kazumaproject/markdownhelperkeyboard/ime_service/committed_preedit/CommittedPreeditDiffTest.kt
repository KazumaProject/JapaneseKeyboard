package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

import org.junit.Assert.assertEquals
import org.junit.Test

class CommittedPreeditDiffTest {

    @Test
    fun returnsNoOpWhenStringsAreEqual() {
        assertEquals(PreeditDiffOp.NoOp, CommittedPreeditDiff.compute("吉田製作所", "吉田製作所"))
        assertEquals(PreeditDiffOp.NoOp, CommittedPreeditDiff.compute("", ""))
    }

    @Test
    fun computesPureInsertForAppendAndMiddleInsert() {
        assertEquals(
            PreeditDiffOp.PureInsert(offset = 3, text = "所"),
            CommittedPreeditDiff.compute("吉田製", "吉田製所"),
        )
        assertEquals(
            PreeditDiffOp.PureInsert(offset = 3, text = "カメラを"),
            CommittedPreeditDiff.compute("今日は買った", "今日はカメラを買った"),
        )
    }

    @Test
    fun computesMinimalReplaceRangeForPrefixSuffixMiddleAndFullChanges() {
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 0, end = 2, text = "汽車"),
            CommittedPreeditDiff.compute("記者の運行予定", "汽車の運行予定"),
        )
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 2, end = 4, text = "製作"),
            CommittedPreeditDiff.compute("吉田清佐", "吉田製作"),
        )
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 2, end = 3, text = "清佐"),
            CommittedPreeditDiff.compute("吉田製", "吉田清佐"),
        )
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 0, end = 2, text = "吉田"),
            CommittedPreeditDiff.compute("よし", "吉田"),
        )
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 0, end = 3, text = ""),
            CommittedPreeditDiff.compute("テスト", ""),
        )
    }

    @Test
    fun neverSplitsUtf16SurrogatePairs() {
        val smile = "\uD83D\uDE00" // 😀
        val wink = "\uD83D\uDE09"  // 😉
        // Both emojis share the high surrogate 0xD83D. Diff must start at index 0, never index 1.
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 0, end = 2, text = wink),
            CommittedPreeditDiff.compute(smile, wink),
        )

        val grinning = "\uD83D\uDE04" // 😄 (shares high surrogate 0xD83D)
        val ok = "ok"
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 0, end = 2, text = grinning),
            CommittedPreeditDiff.compute("$smile$ok", "$grinning$ok"),
        )

        // Suffix sharing a low surrogate must not split the surrogate pair either.
        val cjkA = "\uD842\uDF9F"
        val cjkB = "\uD843\uDF9F"
        assertEquals(
            PreeditDiffOp.ReplaceRange(start = 1, end = 3, text = cjkB),
            CommittedPreeditDiff.compute("あ${cjkA}い", "あ${cjkB}い"),
        )
    }
}
