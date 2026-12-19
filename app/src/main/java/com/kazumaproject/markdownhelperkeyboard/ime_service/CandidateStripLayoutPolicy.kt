package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent

object CandidateStripLayoutPolicy {

    fun usesNormalZeroQueryHeight(content: CandidateStripContent): Boolean = when (content) {
        is CandidateStripContent.ZeroQuerySuggestions ->
            content.useNormalCandidateStyle && content.candidates.isNotEmpty()
        is CandidateStripContent.EmptyState ->
            content.showZeroQueryToggle && content.useNormalZeroQueryToggleIcon
        else -> false
    }

    fun shouldUseLinearHorizontalLayout(content: CandidateStripContent): Boolean {
        return content is CandidateStripContent.SelectionActions ||
            content is CandidateStripContent.EmptyState ||
            content is CandidateStripContent.ExpandedShortcutEntry ||
            (content is CandidateStripContent.ZeroQuerySuggestions && !content.useNormalCandidateStyle)
    }
}
