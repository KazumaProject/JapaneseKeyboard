package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import java.util.Locale

enum class VoiceInputLanguageMode(val preferenceValue: String) {
    FOLLOW_KEYBOARD_MODE("follow_keyboard"),
    FIXED_VOICE_LANGUAGE("fixed");

    companion object {
        fun fromPreference(value: String?): VoiceInputLanguageMode =
            entries.firstOrNull { it.preferenceValue == value } ?: FOLLOW_KEYBOARD_MODE
    }
}

enum class VoiceInputLanguage(
    val bcp47Tag: String,
    val shortChipLabel: String,
    val nativeName: String,
    val japaneseName: String,
    val englishName: String,
    val promptLanguageName: String,
    val usesSpaceBetweenSegments: Boolean,
) {
    JAPANESE("ja-JP", "日本語", "日本語", "日本語", "Japanese", "Japanese", false),
    ENGLISH_US("en-US", "EN", "English (US)", "英語（アメリカ）", "English (US)", "English", true),
    ENGLISH_GB("en-GB", "EN(UK)", "English (UK)", "英語（イギリス）", "English (UK)", "English", true),
    ENGLISH_AU("en-AU", "EN(AU)", "English (AU)", "英語（オーストラリア）", "English (Australia)", "English", true),
    ENGLISH_CA("en-CA", "EN(CA)", "English (CA)", "英語（カナダ）", "English (Canada)", "English", true),
    KOREAN("ko-KR", "한국어", "한국어", "韓国語", "Korean", "Korean", true),
    CHINESE_SIMPLIFIED("zh-CN", "中文(简)", "中文(简体)", "中国語（簡体）", "Chinese (Simplified)", "Simplified Chinese", false),
    CHINESE_TRADITIONAL("zh-TW", "中文(繁)", "中文(繁體)", "中国語（繁体）", "Chinese (Traditional)", "Traditional Chinese", false),
    SPANISH("es-ES", "ES", "Español", "スペイン語", "Spanish", "Spanish", true),
    FRENCH("fr-FR", "FR", "Français", "フランス語", "French", "French", true),
    GERMAN("de-DE", "DE", "Deutsch", "ドイツ語", "German", "German", true),
    ITALIAN("it-IT", "IT", "Italiano", "イタリア語", "Italian", "Italian", true),
    PORTUGUESE_BR("pt-BR", "PT", "Português", "ポルトガル語", "Portuguese", "Portuguese", true),
    RUSSIAN("ru-RU", "RU", "Русский", "ロシア語", "Russian", "Russian", true),
    ARABIC("ar-SA", "AR", "العربية", "アラビア語", "Arabic", "Arabic", true),
    HINDI("hi-IN", "HI", "हिन्दी", "ヒンディー語", "Hindi", "Hindi", true),
    INDONESIAN("id-ID", "ID", "Bahasa Indonesia", "インドネシア語", "Indonesian", "Indonesian", true),
    THAI("th-TH", "TH", "ไทย", "タイ語", "Thai", "Thai", false),
    VIETNAMESE("vi-VN", "VI", "Tiếng Việt", "ベトナム語", "Vietnamese", "Vietnamese", true);

    companion object {
        const val DEFAULT_TAG = "ja-JP"
        const val DEFAULT_ENGLISH_TAG = "en-US"
        val DEFAULT_QUICK_TAGS: List<String> = listOf("ja-JP", "en-US")
        const val DEFAULT_QUICK_TAGS_RAW = "ja-JP,en-US"

        fun fromExactTag(tag: String?): VoiceInputLanguage? {
            val normalized = tag?.trim()?.replace('_', '-').orEmpty()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.bcp47Tag.equals(normalized, ignoreCase = true) }
        }

        fun fromTag(tag: String?): VoiceInputLanguage? {
            val exact = fromExactTag(tag)
            if (exact != null) return exact
            val primary = tag?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase(Locale.ROOT).orEmpty()
            if (primary.isEmpty()) return null
            return entries.firstOrNull {
                it.bcp47Tag.substringBefore('-').equals(primary, ignoreCase = true)
            }
        }

        fun fromTagOrFallback(tag: String?): VoiceInputLanguage =
            fromTag(tag) ?: JAPANESE

        fun normalizeTag(tag: String?): String {
            val cleaned = tag?.trim()?.replace('_', '-').orEmpty()
            if (cleaned.isEmpty()) return DEFAULT_TAG
            return fromExactTag(cleaned)?.bcp47Tag ?: cleaned
        }

        fun shortLabelFor(tag: String): String {
            fromExactTag(tag)?.let { return it.shortChipLabel }
            fromTag(tag)?.let { return it.shortChipLabel }
            val primary = tag.trim().replace('_', '-').substringBefore('-')
            return primary.uppercase(Locale.ROOT).ifEmpty { JAPANESE.shortChipLabel }
        }

        fun displayNameFor(tag: String, isJapaneseLocale: Boolean): String {
            val entry = fromExactTag(tag) ?: fromTag(tag) ?: return tag.ifBlank { DEFAULT_TAG }
            return if (isJapaneseLocale) {
                if (entry == JAPANESE) {
                    "${entry.japaneseName} (${entry.bcp47Tag})"
                } else {
                    "${entry.japaneseName} / ${entry.nativeName}"
                }
            } else {
                "${entry.englishName} (${entry.bcp47Tag})"
            }
        }

        fun pickerLabelFor(tag: String): String {
            val entry = fromExactTag(tag) ?: fromTag(tag) ?: return tag.ifBlank { DEFAULT_TAG }
            return entry.nativeName
        }

        fun promptLanguageNameFor(tag: String): String {
            fromTag(tag)?.let { return it.promptLanguageName }
            val primary = tag.trim().replace('_', '-').substringBefore('-').lowercase(Locale.ROOT)
            return if (primary.isEmpty()) "English" else Locale.forLanguageTag(primary).getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        }

        fun usesSpaceBetweenSegments(tag: String): Boolean {
            fromTag(tag)?.let { return it.usesSpaceBetweenSegments }
            val primary = tag.trim().replace('_', '-').substringBefore('-').lowercase(Locale.ROOT)
            return primary != "ja" && primary != "zh" && primary != "th"
        }

        fun parseQuickLanguages(raw: String?): List<String> {
            val parsed = raw
                ?.split(',')
                ?.mapNotNull { token ->
                    val cleaned = token.trim().replace('_', '-')
                    if (cleaned.isEmpty()) null else normalizeTag(cleaned)
                }
                ?.distinctBy { it.lowercase(Locale.ROOT) }
                .orEmpty()
            return parsed.ifEmpty { DEFAULT_QUICK_TAGS }
        }

        fun serializeQuickLanguages(tags: List<String>): String {
            val normalized = tags
                .mapNotNull { token ->
                    val cleaned = token.trim().replace('_', '-')
                    if (cleaned.isEmpty()) null else normalizeTag(cleaned)
                }
                .distinctBy { it.lowercase(Locale.ROOT) }
            return if (normalized.isEmpty()) DEFAULT_QUICK_TAGS_RAW else normalized.joinToString(",")
        }

        fun nextQuickLanguage(currentTag: String, quickLanguages: List<String>): String {
            val normalizedList = serializeQuickLanguages(quickLanguages).split(',')
            val currentNormalized = normalizeTag(currentTag)
            if (normalizedList.size == 1) {
                return normalizedList.first()
            }
            val currentIndex = normalizedList.indexOfFirst { it.equals(currentNormalized, ignoreCase = true) }
            return if (currentIndex < 0) {
                normalizedList.first()
            } else {
                normalizedList[(currentIndex + 1) % normalizedList.size]
            }
        }

        fun resolvePreferredEnglishTag(preferredLanguage: String, quickLanguages: List<String>): String {
            val normalizedPreferred = normalizeTag(preferredLanguage)
            if (normalizedPreferred.substringBefore('-').equals("en", ignoreCase = true)) {
                return normalizedPreferred
            }
            val firstQuickEnglish = parseQuickLanguages(serializeQuickLanguages(quickLanguages))
                .firstOrNull { it.substringBefore('-').equals("en", ignoreCase = true) }
            return firstQuickEnglish ?: DEFAULT_ENGLISH_TAG
        }
    }
}
