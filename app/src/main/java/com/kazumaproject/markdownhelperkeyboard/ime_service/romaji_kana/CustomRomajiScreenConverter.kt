package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

/** Software input only. Physical input keeps using RomajiKanaConverter unchanged. */
class CustomRomajiScreenConverter(
    private val rules: Map<String, Pair<String, Int>>,
    private val autoSokuon: Boolean = true,
    private val autoN: Boolean = true,
) {
    private val maxKeyLength = rules.keys.maxOfOrNull { it.length } ?: 0
    private val multiCharRuleKeys: Set<String> = rules.keys
        .asSequence()
        .filter { it.length >= 2 }
        .toSet()
    private val multiCharRulePrefixes: Set<String> = rules.keys
        .asSequence()
        .filter { it.length >= 2 }
        .flatMap { key -> (1 until key.length).asSequence().map { key.substring(0, it) } }
        .toSet()
    private val ruleAsciiSymbols: Set<Char> = extractRuleAsciiSymbols(rules.keys)
    private val customRuleStartAsciiSymbols: Set<Char> = buildSet {
        for (key in rules.keys) {
            val first = key.firstOrNull() ?: continue
            if (
                first.code <= 0x7F &&
                !first.isWhitespace() &&
                !first.isISOControl() &&
                first !in 'a'..'z' &&
                first !in 'A'..'Z' &&
                first !in '0'..'9' &&
                first !in DEFAULT_CUSTOM_ROMAJI_PUNCTUATION_ASCII_SYMBOLS
            ) {
                add(first)
            }
        }
    }

    internal fun shouldConvertCustomMultiChar(
        text: String,
        isShiftOrCapsActive: Boolean,
        existingInput: String = "",
    ): Boolean = shouldConvertCustomMultiCharInRomajiMode(
        text = text,
        isShiftOrCapsActive = isShiftOrCapsActive,
        existingInput = existingInput,
        multiCharRuleKeys = multiCharRuleKeys,
        multiCharRulePrefixes = multiCharRulePrefixes,
        ruleAsciiSymbols = ruleAsciiSymbols,
        customRuleStartAsciiSymbols = customRuleStartAsciiSymbols,
        maxCarryLength = maxOf(maxKeyLength - 1, 1),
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
            val next = text.getOrNull(index + 1)?.asciiLetter()
            if (autoSokuon && current in SOKUON_CONSONANTS && current == next) {
                append("っ")
                index++
                continue
            }
            if (autoN && current == 'n' && next != null && next in 'a'..'z' && next !in "aiueoyn") {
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
