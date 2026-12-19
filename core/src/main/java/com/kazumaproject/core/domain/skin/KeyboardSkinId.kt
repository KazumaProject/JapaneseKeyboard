package com.kazumaproject.core.domain.skin

/** Stored separately from the legacy color theme, so selecting a skin never destroys it. */
enum class KeyboardSkinId(val preferenceValue: String) {
    DEFAULT("default"),
    CUPERTINO_LIGHT("cupertino_light"),
    CUPERTINO_DARK("cupertino_dark"),
    CUPERTINO_CLASSIC("cupertino_classic"),
    FEVER("fever"),
    SUMIRE_BLOOM("sumire_bloom"),
    FIREFLY_NIGHT("firefly_night"),
    RAMUNE_GUMMY("ramune_gummy"),
    INDIGO_INK("indigo_ink"),
    NIGHT_SAKURA("night_sakura"),
    JADE_INK("jade_ink"),
    INK_CUSTOM("ink_custom");

    val isInk: Boolean
        get() = this == INDIGO_INK || this == NIGHT_SAKURA || this == JADE_INK || this == INK_CUSTOM

    val hasFlow: Boolean
        get() = isInk || this == SUMIRE_BLOOM || this == FIREFLY_NIGHT || this == RAMUNE_GUMMY

    /** Illustrated keyboards keep the normal popup renderer and its user settings. */
    val popupSkinId: KeyboardSkinId get() = if (hasFlow) DEFAULT else this

    companion object {
        const val PREFERENCE_KEY = "keyboard_skin_preference"

        /** Old installs and removed/future skin IDs retain the existing keyboard. */
        fun fromPreference(value: String?): KeyboardSkinId =
            entries.firstOrNull { it.preferenceValue == value } ?: DEFAULT
    }
}
