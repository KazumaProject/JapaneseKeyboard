package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Architectural guard ensuring that IMEService never mutates `stringInTail` or `isHenkan`
 * immediately AFTER publishing to `_inputString`, which would cause synchronous
 * `Dispatchers.Main.immediate` collectors to observe stale tail/conversion state.
 */
class PreeditStateOrderingContractTest {

    private fun resolveImeServiceFile(): File {
        val candidates = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        )
        return candidates.first { it.exists() }
    }

    @Test
    fun imeServiceNeverMutatesTailOrHenkanImmediatelyAfterInputStringPublish() {
        val lines = resolveImeServiceFile().readLines()
        val violations = mutableListOf<String>()

        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.startsWith("//")) continue
            val publishesInput =
                line.contains("_inputString.update") ||
                    line.contains("_inputString.value =") ||
                    line.contains("preeditState.transition") ||
                    line.contains("preeditState.clear") ||
                    line.contains("preeditState.shrinkLeft") ||
                    line.contains("preeditState.extendRight") ||
                    line.contains("preeditState.splitAt") ||
                    line.contains("preeditState.promoteTail") ||
                    line.contains("clearPreeditAndConversionState(")
            if (!publishesInput) continue

            // Scan subsequent statements within the same enclosing block (including nested `if` blocks,
            // up to 12 lines), stopping when leaving the block or entering a sibling branch (`else` / `->`).
            var braceDepth = line.count { it == '{' } - line.count { it == '}' }
            var insideUpdateLambda = braceDepth > 0
            val maxLookahead = (i + 12).coerceAtMost(lines.lastIndex)
            for (j in (i + 1)..maxLookahead) {
                val next = lines[j].trim()
                if (next.startsWith("//")) continue
                if (braceDepth < 0) break
                if (braceDepth == 0) {
                    if (
                        next.startsWith("}") ||
                        next.startsWith("else") ||
                        next.startsWith("catch") ||
                        next.startsWith("finally") ||
                        next.contains("->") ||
                        next.startsWith("private fun ") ||
                        next.startsWith("override fun ") ||
                        next.startsWith("fun ") ||
                        next.startsWith("return")
                    ) {
                        break
                    }
                }

                if (!insideUpdateLambda && braceDepth >= 0) {
                    val forbiddenAfterPublish =
                        next.contains("stringInTail.set(") ||
                            next.contains("isHenkan.set(") ||
                            next.contains("beginHenkan(")
                    if (forbiddenAfterPublish) {
                        violations.add("Line ${i + 1} publishes _inputString before line ${j + 1}: $next")
                    }
                }

                braceDepth += next.count { it == '{' } - next.count { it == '}' }
                if (insideUpdateLambda && braceDepth <= 0) {
                    insideUpdateLambda = false
                }
            }
        }

        assertTrue(
            "Found _inputString writes followed by tail/henkan mutations in IMEService.kt " +
                "(use preeditState.transition/clear/extendRight/shrinkLeft/splitAt/promoteTail instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun rangeResizeAndTailPromotionUsePreeditCompositionState() {
        val source = resolveImeServiceFile().readText()
        assertTrue(
            "IMEService must own a PreeditCompositionState coordinator",
            source.contains("private val preeditState = PreeditCompositionState("),
        )
        assertTrue(
            "Right-key non-henkan expansion must delegate to preeditState.extendRight",
            source.contains("preeditState.extendRight(insertString)"),
        )
        assertTrue(
            "Left-key shrinking must delegate to preeditState.shrinkLeft",
            source.contains("preeditState.shrinkLeft(insertString)"),
        )
        assertTrue(
            "onUpdateSelection tail promotion must delegate to preeditState.promoteTail",
            source.contains("preeditState.promoteTail()"),
        )
        assertTrue(
            "floatingCandidateEnterPressed must atomically clear tail before promoting remaining reading",
            source.contains("preeditState.transition(nextInput = subString, nextTail = \"\")"),
        )
        assertTrue(
            "applyEditorSelectionUpdate must gate tail promotion on pendingTailPromotionAfterCommit",
            source.contains("val shouldPromoteTail = pendingTailPromotionAfterCommit &&"),
        )

        // Structural disjointness invariant: candidate preview must NEVER mutate stringInTail
        val previewStart = source.indexOf("private fun setSuggestionComposingText(")
        assertTrue("Missing setSuggestionComposingText", previewStart >= 0)
        val previewEnd = source.indexOf("private fun applyComposingText(", previewStart)
        assertTrue("Missing applyComposingText after setSuggestionComposingText", previewEnd > previewStart)
        val previewBody = source.substring(previewStart, previewEnd)
        assertTrue(
            "setSuggestionComposingText must never mutate stringInTail (keep input and tail strictly disjoint)",
            !previewBody.contains("stringInTail.set("),
        )

        // Legacy floating preview must also keep input and tail strictly disjoint
        val hwPreviewStart = source.indexOf("private fun displayComposingTextInHardwareKeyboardConnected(")
        assertTrue("Missing displayComposingTextInHardwareKeyboardConnected", hwPreviewStart >= 0)
        val hwPreviewEnd = source.indexOf("private fun floatingCandidateEnterPressed(", hwPreviewStart)
        assertTrue("Missing floatingCandidateEnterPressed", hwPreviewEnd > hwPreviewStart)
        val hwPreviewBody = source.substring(hwPreviewStart, hwPreviewEnd)
        assertTrue(
            "displayComposingTextInHardwareKeyboardConnected must never mutate stringInTail",
            !hwPreviewBody.contains("stringInTail.set("),
        )

        // Physical candidate session preview & teardown must NEVER mutate stringInTail
        val physClearStart = source.indexOf("private fun clearPhysicalCandidateCompositionSession(")
        assertTrue("Missing clearPhysicalCandidateCompositionSession", physClearStart >= 0)
        val physClearEnd = source.indexOf("private fun beginPhysicalCandidateCompositionSession(", physClearStart)
        assertTrue("Missing beginPhysicalCandidateCompositionSession", physClearEnd > physClearStart)
        assertTrue(
            "clearPhysicalCandidateCompositionSession must never mutate/resurrect stringInTail",
            !source.substring(physClearStart, physClearEnd).contains("stringInTail.set("),
        )

        val physResolveStart = source.indexOf("private fun resolvePhysicalCandidateComposition(")
        assertTrue("Missing resolvePhysicalCandidateComposition", physResolveStart >= 0)
        val physResolveEnd = source.indexOf("private fun commitPhysicalCandidate(", physResolveStart)
        assertTrue("Missing commitPhysicalCandidate", physResolveEnd > physResolveStart)
        assertTrue(
            "resolvePhysicalCandidateComposition must never mutate stringInTail during preview",
            !source.substring(physResolveStart, physResolveEnd).contains("stringInTail.set("),
        )

        // Delete-after-cursor-until-symbol must guard TAIL_ONLY state
        val delAfterStart = source.indexOf("private fun deleteWordOrSymbolsAfterCursor(")
        assertTrue("Missing deleteWordOrSymbolsAfterCursor", delAfterStart >= 0)
        val delAfterEnd = source.indexOf("private fun deleteLongPress(", delAfterStart)
        assertTrue("Missing deleteLongPress after deleteWordOrSymbolsAfterCursor", delAfterEnd > delAfterStart)
        assertTrue(
            "deleteWordOrSymbolsAfterCursor must guard stringInTail.get().isNotEmpty()",
            source.substring(delAfterStart, delAfterEnd).contains("stringInTail.get().isNotEmpty()"),
        )
    }
}
