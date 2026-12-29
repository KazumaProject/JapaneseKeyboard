package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import com.kazumaproject.markdownhelperkeyboard.text_macro.CompiledTextMacroPart
import com.kazumaproject.markdownhelperkeyboard.text_macro.TextMacroCompiler
import com.kazumaproject.markdownhelperkeyboard.text_macro.TextMacroContextRequirement
import com.kazumaproject.markdownhelperkeyboard.text_macro.TextMacroSyntaxException

enum class MacroFilterKey {
    ALL,
    DIRECT,
    CONTEXT_REQUIRED,
}

enum class MacroTokenBadge {
    DATE,
    TIME,
    SELECTION,
    CLIPBOARD,
    NEWLINE,
    CURSOR,
}

data class ShortcutMacroEntry(
    val id: Long,
    val name: String,
    val reading: String?,
    val requiresContext: Boolean,
    val requiresSelection: Boolean,
    val requiresClipboard: Boolean,
    val badges: List<MacroTokenBadge>,
    val isValidSyntax: Boolean,
)

object ShortcutMacroClassifier {
    /**
     * Classifies a text macro using [TextMacroCompiler] without ever logging or returning its body
     * or any editor/clipboard context content.
     */
    fun classify(
        id: Long,
        name: String,
        reading: String?,
        body: String,
    ): ShortcutMacroEntry {
        val compiled = try {
            TextMacroCompiler.compile(body)
        } catch (_: TextMacroSyntaxException) {
            return ShortcutMacroEntry(
                id = id,
                name = name,
                reading = reading,
                requiresContext = false,
                requiresSelection = false,
                requiresClipboard = false,
                badges = emptyList(),
                isValidSyntax = false,
            )
        }
        val badges = linkedSetOf<MacroTokenBadge>()
        compiled.parts.forEach { part ->
            when (part) {
                is CompiledTextMacroPart.Cursor -> badges += MacroTokenBadge.CURSOR
                is CompiledTextMacroPart.Variable -> when (part.name) {
                    "date" -> badges += MacroTokenBadge.DATE
                    "time" -> badges += MacroTokenBadge.TIME
                    "selection" -> badges += MacroTokenBadge.SELECTION
                    "clipboard" -> badges += MacroTokenBadge.CLIPBOARD
                    "newline" -> badges += MacroTokenBadge.NEWLINE
                }
                is CompiledTextMacroPart.Literal -> Unit
            }
        }
        val requiresSelection = TextMacroContextRequirement.SELECTION in compiled.requirements
        val requiresClipboard = TextMacroContextRequirement.CLIPBOARD in compiled.requirements
        return ShortcutMacroEntry(
            id = id,
            name = name,
            reading = reading,
            requiresContext = requiresSelection || requiresClipboard,
            requiresSelection = requiresSelection,
            requiresClipboard = requiresClipboard,
            badges = badges.toList(),
            isValidSyntax = true,
        )
    }

    fun filter(
        entries: List<ShortcutMacroEntry>,
        selectedFilter: MacroFilterKey,
    ): List<ShortcutMacroEntry> = when (selectedFilter) {
        MacroFilterKey.ALL -> entries
        MacroFilterKey.DIRECT -> entries.filter { !it.requiresContext }
        MacroFilterKey.CONTEXT_REQUIRED -> entries.filter { it.requiresContext }
    }
}
