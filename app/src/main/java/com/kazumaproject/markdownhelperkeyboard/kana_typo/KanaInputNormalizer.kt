package com.kazumaproject.markdownhelperkeyboard.kana_typo

import java.text.Normalizer

/**
 * Normalizer matching `scripts/kana_typo_utils.py#normalize_kana_input`.
 *
 * - Strips invisible/control/whitespace characters.
 * - Converts full-width ASCII digits/letters (`０-９`, `Ａ-Ｚ`, `ａ-ｚ`) and uppercase `A-Z` to half-width lowercase.
 * - Converts full-width tilde `～` (`\uFF5E`) -> wave dash `〜` (`\u301C`).
 * - Converts katakana (`ァ..ヶ`, `ヴ`) -> hiragana (`ぁ..ゖ`, `ゔ`).
 * - Applies Unicode NFC normalization.
 */
object KanaInputNormalizer {

    private val RE_CTRL_WS = Regex(
        "[\u0000-\u0020\u007F-\u009F\u00A0\u1680\u2000-\u200F\u202A-\u202E\u2060-\u206F\u3000\uFEFF]"
    )

    fun normalize(text: String): String {
        if (text.isEmpty()) return ""
        val stripped = RE_CTRL_WS.replace(text, "")
        if (stripped.isEmpty()) return ""

        val sb = StringBuilder(stripped.length)
        for (i in stripped.indices) {
            val ch = stripped[i]
            val code = ch.code
            val mapped = when {
                code in 0xFF10..0xFF19 -> (code - 0xFF10 + 0x30).toChar()
                code in 0xFF21..0xFF3A -> (code - 0xFF21 + 0x61).toChar()
                code in 0xFF41..0xFF5A -> (code - 0xFF41 + 0x61).toChar()
                code in 0x41..0x5A -> (code + 0x20).toChar()
                ch == '\uFF5E' -> '\u301C'
                code in 0x30A1..0x30F6 -> (code - 0x60).toChar()
                ch == 'ヴ' -> 'ゔ'
                else -> ch
            }
            sb.append(mapped)
        }
        return Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
    }

    fun digitsSignature(text: String): String {
        val sb = StringBuilder()
        for (i in text.indices) {
            val c = text[i]
            if (c in '0'..'9') {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    /**
     * Returns a separator-delimited signature of contiguous digit spans (e.g. `ごぜん9じ45ふん` -> `9|45`).
     * Unlike [digitsSignature], this catches `$SWAP_NEXT` or `$APPEND` edits that split a multi-digit
     * number (such as `45ふん` -> `4ふ5ん`, which produces `9|4|5`).
     */
    fun digitSpansSignature(text: String): String {
        val sb = StringBuilder()
        var inDigits = false
        for (i in text.indices) {
            val c = text[i]
            if (c in '0'..'9') {
                if (!inDigits && sb.isNotEmpty()) {
                    sb.append('|')
                }
                sb.append(c)
                inDigits = true
            } else {
                inDigits = false
            }
        }
        return sb.toString()
    }
}
