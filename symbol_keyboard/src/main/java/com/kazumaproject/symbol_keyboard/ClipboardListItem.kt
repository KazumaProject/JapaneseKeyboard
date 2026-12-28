package com.kazumaproject.symbol_keyboard

import com.kazumaproject.core.data.clipboard.ClipboardItem

sealed class ClipboardListItem {
    enum class HeaderKind {
        PINNED,
        RECENT,
    }

    data class Header(
        val kind: HeaderKind,
        val title: String,
        val count: Int,
        val subtitle: String? = null,
    ) : ClipboardListItem()

    data class Content(val item: ClipboardItem) : ClipboardListItem()
}
