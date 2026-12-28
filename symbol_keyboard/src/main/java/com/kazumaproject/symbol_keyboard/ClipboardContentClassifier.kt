package com.kazumaproject.symbol_keyboard

import com.kazumaproject.core.data.clipboard.ClipboardItem

enum class ClipboardContentType {
    URL,
    EMAIL,
    PHONE,
    COMMAND,
    IMAGE,
    TEXT,
}

object ClipboardContentClassifier {
    private val URL_REGEX = Regex("^(https?://\\S+|www\\.\\S+\\.\\S+)$", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")
    private val PHONE_ALLOWED_REGEX = Regex("^[+\\d][\\d\\s\\-()]*\\d$")
    private val DATE_LIKE_REGEX = Regex("^\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}$")
    private val COMMAND_PREFIXES = listOf(
        "./",
        "git ",
        "adb ",
        "npm ",
        "pnpm ",
        "yarn ",
        "python ",
        "python3 ",
        "pip ",
        "curl ",
        "docker ",
        "kubectl ",
        "sudo ",
        "ssh ",
        "gradle ",
        "gradlew ",
    )

    fun classify(item: ClipboardItem): ClipboardContentType {
        return when (item) {
            is ClipboardItem.Image -> ClipboardContentType.IMAGE
            is ClipboardItem.Text -> classifyText(item.text)
            ClipboardItem.Empty -> ClipboardContentType.TEXT
        }
    }

    fun classifyText(raw: String): ClipboardContentType {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ClipboardContentType.TEXT
        val isSingleLine = !trimmed.contains('\n') && !trimmed.contains('\r')
        if (isSingleLine) {
            if (URL_REGEX.matches(trimmed)) return ClipboardContentType.URL
            if (EMAIL_REGEX.matches(trimmed)) return ClipboardContentType.EMAIL
            if (PHONE_ALLOWED_REGEX.matches(trimmed) && !DATE_LIKE_REGEX.matches(trimmed)) {
                val digitCount = trimmed.count { it.isDigit() }
                if (digitCount in 8..15) return ClipboardContentType.PHONE
            }
        }
        if (COMMAND_PREFIXES.any { trimmed.startsWith(it) }) {
            return ClipboardContentType.COMMAND
        }
        return ClipboardContentType.TEXT
    }
}
