package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ItemRomajiEnglishBoundaryRuleBinding
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule

class RomajiEnglishBoundaryRuleAdapter(
    private val onEdit: (RomajiEnglishBoundaryRule) -> Unit,
    private val onDelete: (RomajiEnglishBoundaryRule) -> Unit,
) : ListAdapter<RomajiEnglishBoundaryRule, RomajiEnglishBoundaryRuleAdapter.RuleViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RuleViewHolder {
        val binding = ItemRomajiEnglishBoundaryRuleBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return RuleViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RuleViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RuleViewHolder(
        private val binding: ItemRomajiEnglishBoundaryRuleBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(rule: RomajiEnglishBoundaryRule) {
            val ctx = binding.root.context
            val isEn = rule.targetLang.equals(RomajiEnglishBoundaryRule.TARGET_EN, ignoreCase = true)
            binding.textRuleWord.text = if (rule.canonicalDisplay.isNotBlank()) {
                "${rule.word}  →  ${rule.canonicalDisplay}"
            } else {
                rule.word
            }
            binding.textRuleBadge.setText(
                if (isEn) R.string.romaji_english_boundary_rule_badge_en
                else R.string.romaji_english_boundary_rule_badge_ro,
            )
            val strengthLabel = ctx.getString(
                if (rule.strength.equals(RomajiEnglishBoundaryRule.STRENGTH_SOFT, ignoreCase = true)) {
                    R.string.romaji_english_boundary_rule_strength_soft
                } else {
                    R.string.romaji_english_boundary_rule_strength_hard
                },
            )
            val scopeLabel = ctx.getString(
                when (rule.scope.uppercase()) {
                    RomajiEnglishBoundaryRule.SCOPE_EXACT_ONLY ->
                        R.string.romaji_english_boundary_rule_scope_exact
                    RomajiEnglishBoundaryRule.SCOPE_ANY_SUBSTRING ->
                        R.string.romaji_english_boundary_rule_scope_substring
                    else ->
                        R.string.romaji_english_boundary_rule_scope_boundary
                },
            )
            binding.textRuleMeta.text = "$strengthLabel · $scopeLabel"
            binding.root.setOnClickListener { onEdit(rule) }
            binding.buttonRuleDelete.setOnClickListener { onDelete(rule) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<RomajiEnglishBoundaryRule>() {
        override fun areItemsTheSame(
            oldItem: RomajiEnglishBoundaryRule,
            newItem: RomajiEnglishBoundaryRule,
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: RomajiEnglishBoundaryRule,
            newItem: RomajiEnglishBoundaryRule,
        ): Boolean = oldItem == newItem
    }
}
