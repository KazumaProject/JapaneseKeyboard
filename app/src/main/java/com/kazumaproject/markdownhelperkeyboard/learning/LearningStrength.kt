package com.kazumaproject.markdownhelperkeyboard.learning

/**
 * Controls how aggressively learned conversions, predictions, and context bigrams
 * influence candidate scoring and ranking.
 *
 * - [HIGH]: Matches the legacy learning behavior (immediate pinning, full cost discount, long decay).
 * - [MEDIUM]: Balanced default for fresh installs (only established entries pin above engine candidates,
 *   moderated cost discount, shorter decay, one-shot prediction noise suppressed).
 * - [LOW]: Context- and dictionary-first (no hard pinning except manual scores, soft tie-break boost,
 *   short decay, only high-frequency words in prediction and zero-query).
 * - [OFF]: Disables both learning writes and learned candidate lookups.
 */
enum class LearningStrength(val preferenceValue: String) {
    HIGH("high"),
    MEDIUM("medium"),
    LOW("low"),
    OFF("off");

    val isEnabled: Boolean
        get() = this != OFF

    companion object {
        val DEFAULT_FRESH_INSTALL: LearningStrength = MEDIUM

        fun fromPreference(value: String?): LearningStrength =
            when (value) {
                HIGH.preferenceValue -> HIGH
                MEDIUM.preferenceValue -> MEDIUM
                LOW.preferenceValue -> LOW
                OFF.preferenceValue -> OFF
                else -> DEFAULT_FRESH_INSTALL
            }

        /**
         * Resolves effective [LearningStrength] while preserving full backward compatibility with
         * the legacy boolean `learn_dictionary_preference`:
         * - Explicit legacy `false` always resolves to [OFF].
         * - Explicit stored strength string takes precedence otherwise.
         * - Explicit legacy `true` (or an existing non-empty preference store without the new key)
         *   resolves to [HIGH] to preserve existing users' behavior.
         * - Truly fresh installs resolve to [DEFAULT_FRESH_INSTALL] ([MEDIUM]).
         */
        fun resolve(
            storedStrength: String?,
            hasLegacyEnabledKey: Boolean,
            legacyEnabled: Boolean,
            isExistingStore: Boolean = false,
        ): LearningStrength {
            if (hasLegacyEnabledKey && !legacyEnabled) return OFF
            if (!storedStrength.isNullOrEmpty()) return fromPreference(storedStrength)
            if ((hasLegacyEnabledKey && legacyEnabled) || isExistingStore) return HIGH
            return DEFAULT_FRESH_INSTALL
        }
    }
}
