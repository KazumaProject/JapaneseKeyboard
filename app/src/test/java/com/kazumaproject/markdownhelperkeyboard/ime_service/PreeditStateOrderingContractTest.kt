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
                line.contains("_inputString.update") || line.contains("_inputString.value =")
            if (!publishesInput) continue

            // Scan subsequent statements within the same brace block (up to 12 lines).
            var braceDepth = line.count { it == '{' } - line.count { it == '}' }
            val maxLookahead = (i + 12).coerceAtMost(lines.lastIndex)
            for (j in (i + 1)..maxLookahead) {
                val next = lines[j].trim()
                if (next.startsWith("//")) continue
                // Stop if we left the enclosing block or entered a new branch/function.
                if (braceDepth < 0) break
                if (next.startsWith("}") && braceDepth == 0) break
                if (next.startsWith("private fun ") || next.startsWith("override fun ") || next.startsWith("fun ")) break

                if (braceDepth == 0) {
                    val forbiddenAfterPublish =
                        next.contains("stringInTail.set(") ||
                            next.contains("isHenkan.set(") ||
                            next.contains("beginHenkan(")
                    if (forbiddenAfterPublish) {
                        violations.add("Line ${i + 1} publishes _inputString before line ${j + 1}: $next")
                    }
                }

                braceDepth += next.count { it == '{' } - next.count { it == '}' }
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
    }
}
