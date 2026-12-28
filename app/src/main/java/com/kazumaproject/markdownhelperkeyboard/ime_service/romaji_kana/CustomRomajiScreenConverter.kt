package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

import java.util.BitSet

/** Software input only. Physical input keeps using RomajiKanaConverter unchanged. */
class CustomRomajiScreenConverter(
    private val rules: Map<String, Pair<String, Int>>,
    private val autoSokuon: Boolean = true,
    private val autoN: Boolean = true,
) {
    private val maxKeyLength = rules.keys.maxOfOrNull { it.length } ?: 0
    private val multiCharRulePrefixes: Set<String> = rules.keys
        .asSequence()
        .filter { it.length >= 2 }
        .flatMap { key -> (1 until key.length).asSequence().map { key.substring(0, it) } }
        .toSet()
    private val ruleStartChars: Set<Char> = rules.keys
        .asSequence()
        .filter { it.isNotEmpty() }
        .map { it[0] }
        .toSet()

    internal fun shouldConvertCustomMultiChar(
        text: String,
        isShiftOrCapsActive: Boolean,
        existingInput: String = "",
    ): Boolean = shouldConvertCustomMultiCharInRomajiMode(
        text = text,
        isShiftOrCapsActive = isShiftOrCapsActive,
        existingInput = existingInput,
        rules = rules,
        multiCharRulePrefixes = multiCharRulePrefixes,
        ruleStartChars = ruleStartChars,
        maxCarryLength = maxOf(maxKeyLength - 1, 1),
        maxKeyLength = maxKeyLength,
        allowAutoSokuon = autoSokuon,
        allowAutoN = autoN,
        autoNMode = CustomMultiCharAutoNMode.CUSTOM_SCREEN,
        normalizeFullWidthLowercase = false,
    )

    fun convertAppend(existingInput: String, newText: String): String {
        if (existingInput.isEmpty()) return convert(newText)
        if (newText.isEmpty()) return existingInput

        val maxCarry = minOf(existingInput.length, maxOf(maxKeyLength - 1, 1))
        var carryLength = 0
        for (len in maxCarry downTo 1) {
            val suffix = existingInput.substring(existingInput.length - len)
            val singleAscii = if (len == 1) suffix[0].asciiLetter() else null
            if (
                suffix in multiCharRulePrefixes ||
                (singleAscii != null && (
                    (autoSokuon && singleAscii in SOKUON_CONSONANTS) ||
                    (autoN && singleAscii == 'n')
                ))
            ) {
                carryLength = len
                break
            }
        }
        val preservedPrefix = existingInput.dropLast(carryLength)
        val activeSegment = existingInput.takeLast(carryLength) + newText
        return preservedPrefix + convert(activeSegment)
    }

    fun convert(text: String): String = buildString {
        var index = 0
        while (index < text.length) {
            val current = text[index].asciiLetter()
            val rawNext = text.getOrNull(index + 1)
            val next = rawNext?.asciiLetter()
            if (autoSokuon && current in SOKUON_CONSONANTS && current == next) {
                append("っ")
                index++
                continue
            }
            val isAutoNTarget = rawNext != null && next != null && (
                (next in 'a'..'z' && next !in "aiueoyn") ||
                ((rawNext in 'A'..'Z' || rawNext in 'Ａ'..'Ｚ') &&
                    rawNext in ruleStartChars &&
                    !hasPendingOrMatchingCustomRomajiRuleAt(
                        text = text,
                        index = index,
                        rules = rules,
                        multiCharRulePrefixes = multiCharRulePrefixes,
                        maxKeyLength = maxKeyLength,
                    ))
            )
            if (autoN && current == 'n' && isAutoNTarget) {
                append("ん")
                index++
                continue
            }
            var matched = false
            for (length in minOf(maxKeyLength, text.length - index) downTo 1) {
                val rule = rules[text.substring(index, index + length)] ?: continue
                append(rule.first)
                // Legacy imports can contain invalid consumption values. Always make progress.
                index += rule.second.coerceIn(1, text.length - index)
                matched = true
                break
            }
            if (!matched) append(text[index++])
        }
    }

    fun flush(text: String): String =
        if (autoN && text.lastOrNull()?.asciiLetter() == 'n') text.dropLast(1) + "ん" else text

    private fun Char.asciiLetter(): Char =
        if (this in 'ａ'..'ｚ') (code - 0xfee0).toChar() else this

    private companion object {
        // Same set as the default software QWERTY converter; n is deliberately excluded.
        const val SOKUON_CONSONANTS = "kstcpbdfghljmqrvwxyz"
    }
}

/**
 * Literal key positions in the complete preedit (input + tail), without retaining editor text.
 * A cursor move changes the split but keeps the positions. An edit shifts the remaining tail.
 */
internal class CustomRomajiLiterals {
    private val positions = BitSet()
    private var length = 0

    fun endBefore(cursor: Int): Int = positions.previousSetBit(cursor - 1) + 1

    // History owns a copy. Subsequent edits must not change an undo or redo entry.
    fun snapshot(): BitSet? = if (positions.isEmpty) null else positions.clone() as BitSet

    fun restore(snapshot: BitSet?, textLength: Int) {
        positions.clear()
        if (snapshot != null) positions.or(snapshot)
        length = textLength
    }

    fun insert(start: Int, end: Int, tailLength: Int) {
        resize(end, tailLength)
        positions.set(start, end)
    }

    fun onEdit(current: String, next: String, tailLength: Int) {
        if (positions.isEmpty) return
        val prefix = minOf(current.length, next.length, endBefore(current.length))
        if (!current.regionMatches(0, next, 0, prefix)) {
            positions.clear()
            return
        }
        resize(next.length, tailLength)
    }

    private fun resize(cursor: Int, tailLength: Int) {
        val nextLength = cursor + tailLength
        if (length == nextLength) return
        if (!positions.isEmpty) {
            val oldTail = (length - tailLength).coerceAtLeast(0)
            val tail = if (tailLength > 0) positions.get(oldTail, length) else null
            positions.clear(minOf(cursor, oldTail), length)
            if (tail != null) {
                var index = tail.nextSetBit(0)
                while (index >= 0) {
                    positions.set(cursor + index)
                    index = tail.nextSetBit(index + 1)
                }
            }
        }
        length = nextLength
    }
}
