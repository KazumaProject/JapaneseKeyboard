package com.kazumaproject.markdownhelperkeyboard.ime_service.state

enum class KeyboardType {
    TENKEY, ADAPTIVE_TENKEY, GOJUON, SUMIRE, QWERTY, ROMAJI, QWERTY_MODELESS, ADAPTIVE_QWERTY, CUSTOM, SPLIT, MORSE, VOICE
}

val KeyboardType.isTenKeyFamily: Boolean
    get() = when (this) {
        KeyboardType.MORSE,
        KeyboardType.TENKEY,
        KeyboardType.ADAPTIVE_TENKEY,
        KeyboardType.GOJUON,
        KeyboardType.SUMIRE,
        KeyboardType.CUSTOM -> true

        KeyboardType.QWERTY,
        KeyboardType.ROMAJI,
        KeyboardType.QWERTY_MODELESS,
        KeyboardType.ADAPTIVE_QWERTY,
        KeyboardType.SPLIT,
        KeyboardType.VOICE -> false
    }
