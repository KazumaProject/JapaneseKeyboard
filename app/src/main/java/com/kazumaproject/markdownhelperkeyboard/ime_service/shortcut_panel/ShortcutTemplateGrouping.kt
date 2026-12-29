package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate

enum class TemplateGroupKey(val labelJa: String) {
    ALL("すべて"),
    PINNED("ピン"),
    A("あ"),
    KA("か"),
    SA("さ"),
    TA("た"),
    NA("な"),
    HA("は"),
    MA("ま"),
    YA("や"),
    RA("ら"),
    WA("わ"),
    OTHER("他"),
}

data class ShortcutTemplateEntry(
    val template: UserTemplate,
    val group: TemplateGroupKey,
    val isPinned: Boolean,
)

object ShortcutTemplateGrouping {
    fun classifyReading(reading: String): TemplateGroupKey {
        val ch = reading.trim().firstOrNull() ?: return TemplateGroupKey.OTHER
        val hiragana = when (ch) {
            in '\u30A1'..'\u30F6' -> (ch.code - 0x60).toChar()
            else -> ch
        }
        return when (hiragana) {
            'あ', 'い', 'う', 'え', 'お', 'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ', 'ゔ' -> TemplateGroupKey.A
            'か', 'き', 'く', 'け', 'こ', 'が', 'ぎ', 'ぐ', 'げ', 'ご', 'ゕ', 'ゖ' -> TemplateGroupKey.KA
            'さ', 'し', 'す', 'せ', 'そ', 'ざ', 'じ', 'ず', 'ぜ', 'ぞ' -> TemplateGroupKey.SA
            'た', 'ち', 'つ', 'て', 'と', 'だ', 'ぢ', 'づ', 'で', 'ど', 'っ' -> TemplateGroupKey.TA
            'な', 'に', 'ぬ', 'ね', 'の' -> TemplateGroupKey.NA
            'は', 'ひ', 'ふ', 'へ', 'ほ', 'ば', 'び', 'ぶ', 'べ', 'ぼ', 'ぱ', 'ぴ', 'ぷ', 'ぺ', 'ぽ' -> TemplateGroupKey.HA
            'ま', 'み', 'む', 'め', 'も' -> TemplateGroupKey.MA
            'や', 'ゆ', 'よ', 'ゃ', 'ゅ', 'ょ' -> TemplateGroupKey.YA
            'ら', 'り', 'る', 'れ', 'ろ' -> TemplateGroupKey.RA
            'わ', 'ゐ', 'ゑ', 'を', 'ん', 'ゎ' -> TemplateGroupKey.WA
            else -> TemplateGroupKey.OTHER
        }
    }

    fun buildEntries(
        templates: List<UserTemplate>,
        pinnedIds: Set<String>,
    ): List<ShortcutTemplateEntry> {
        val entries = templates.map { item ->
            ShortcutTemplateEntry(
                template = item,
                group = classifyReading(item.reading),
                isPinned = item.id.toString() in pinnedIds,
            )
        }
        // Keep pinned entries first while preserving original database order within each bucket.
        return entries.sortedByDescending { it.isPinned }
    }

    fun availableGroups(entries: List<ShortcutTemplateEntry>): List<TemplateGroupKey> {
        val present = entries.mapTo(mutableSetOf()) { it.group }
        val hasPinned = entries.any { it.isPinned }
        return buildList {
            add(TemplateGroupKey.ALL)
            if (hasPinned) add(TemplateGroupKey.PINNED)
            listOf(
                TemplateGroupKey.A,
                TemplateGroupKey.KA,
                TemplateGroupKey.SA,
                TemplateGroupKey.TA,
                TemplateGroupKey.NA,
                TemplateGroupKey.HA,
                TemplateGroupKey.MA,
                TemplateGroupKey.YA,
                TemplateGroupKey.RA,
                TemplateGroupKey.WA,
                TemplateGroupKey.OTHER,
            ).forEach { key ->
                if (key in present) add(key)
            }
        }
    }

    fun filter(
        entries: List<ShortcutTemplateEntry>,
        selectedGroup: TemplateGroupKey,
    ): List<ShortcutTemplateEntry> = when (selectedGroup) {
        TemplateGroupKey.ALL -> entries
        TemplateGroupKey.PINNED -> entries.filter { it.isPinned }
        else -> entries.filter { it.group == selectedGroup }
    }
}
