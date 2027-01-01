package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.RomajiEnglishBoundaryRuleRepository
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RomajiEnglishBoundaryRuleViewModel @Inject constructor(
    private val repository: RomajiEnglishBoundaryRuleRepository,
) : ViewModel() {
    val rules: StateFlow<List<RomajiEnglishBoundaryRule>> = repository.getAllFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    fun saveRule(
        word: String,
        targetLang: String,
        strength: String,
        scope: String,
        canonicalDisplay: String,
        existingId: Long = 0L,
        onResult: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val saved = repository.upsertRule(
                word = word,
                targetLang = targetLang,
                strength = strength,
                scope = scope,
                softDelta = if (strength == RomajiEnglishBoundaryRule.STRENGTH_SOFT) 2.5f else 0f,
                canonicalDisplay = canonicalDisplay,
                existingId = existingId,
            )
            onResult(saved)
        }
    }

    fun deleteRule(id: Long) {
        viewModelScope.launch {
            repository.deleteById(id)
        }
    }
}
