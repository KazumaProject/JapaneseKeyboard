package com.kazumaproject.adaptive_keyboard.adaptation

import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind

/**
 * Computes invisible, zero-visual-jitter hit-radius micro-boosts (in pixels) based on
 * high-probability next-character transitions in Japanese Romaji and 12-key input.
 */
object NextCharWeightBooster {

    private val ROMAJI_VOWELS = listOf("a", "i", "u", "e", "o")
    private val MODIFIABLE_KANA = setOf(
        'あ', 'い', 'う', 'え', 'お',
        'か', 'き', 'く', 'け', 'こ',
        'さ', 'し', 'す', 'せ', 'そ',
        'た', 'ち', 'つ', 'て', 'と',
        'は', 'ひ', 'ふ', 'へ', 'ほ',
        'や', 'ゆ', 'よ', 'わ',
        'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ', 'っ', 'ゃ', 'ゅ', 'ょ', 'ゎ',
        'が', 'ぎ', 'ぐ', 'げ', 'ご', 'ざ', 'じ', 'ず', 'ぜ', 'ぞ',
        'だ', 'ぢ', 'づ', 'で', 'ど', 'ば', 'び', 'ぶ', 'べ', 'ぼ',
        'ぱ', 'ぴ', 'ぷ', 'ぺ', 'ぽ', 'ヴ',
    )

    fun computeBoostPx(
        layoutKind: AdaptiveLayoutKind,
        enabled: Boolean,
        romajiMode: Boolean,
        lastTypedChar: Char?,
        hasComposingText: Boolean,
        keyboardWidthPx: Int,
    ): Map<String, Float> {
        if (!enabled || keyboardWidthPx <= 0) return emptyMap()
        val unitPx = (keyboardWidthPx * 0.011f).coerceIn(2f, 6.5f)

        return when (layoutKind) {
            AdaptiveLayoutKind.QWERTY -> {
                if (!romajiMode || lastTypedChar == null) return emptyMap()
                val ch = lastTypedChar.lowercaseChar()
                if (ch !in 'a'..'z' || ch in "aeiou") return emptyMap()
                val out = HashMap<String, Float>(8)
                for (v in ROMAJI_VOWELS) out[v] = unitPx
                when (ch) {
                    'k', 'g', 's', 'z', 'j', 't', 'd', 'n', 'h', 'b', 'p', 'm', 'r' -> {
                        out["y"] = unitPx * 0.85f
                    }
                }
                when (ch) {
                    's', 'c', 't' -> out["h"] = unitPx * 0.9f
                    't' -> out["s"] = unitPx * 0.85f
                    'n' -> out["n"] = unitPx * 0.95f
                }
                if (ch != 'n') {
                    out[ch.toString()] = unitPx * 0.65f // sokuon geminate (kk, tt, ss, pp)
                }
                out
            }

            AdaptiveLayoutKind.TENKEY -> {
                if (!hasComposingText || lastTypedChar == null || lastTypedChar !in MODIFIABLE_KANA) {
                    // Gently suppress dakuten/small key when it cannot transform the previous char.
                    mapOf(AdaptivePresets.KEY_ID_DAKUTEN to -unitPx * 0.7f)
                } else {
                    mapOf(AdaptivePresets.KEY_ID_DAKUTEN to unitPx * 0.6f)
                }
            }
        }
    }
}
