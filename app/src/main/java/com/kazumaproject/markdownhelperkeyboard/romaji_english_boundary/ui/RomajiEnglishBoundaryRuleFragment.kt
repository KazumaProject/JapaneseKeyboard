package com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.DialogRomajiEnglishBoundaryRuleBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentRomajiEnglishBoundaryRuleBinding
import com.kazumaproject.markdownhelperkeyboard.romaji_english_boundary.database.RomajiEnglishBoundaryRule
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class RomajiEnglishBoundaryRuleFragment : Fragment() {
    private var _binding: FragmentRomajiEnglishBoundaryRuleBinding? = null
    private val binding get() = _binding!!

    private val viewModel: RomajiEnglishBoundaryRuleViewModel by viewModels()
    private var adapter: RomajiEnglishBoundaryRuleAdapter? = null
    private var activeDialog: AlertDialog? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentRomajiEnglishBoundaryRuleBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ResponsiveSettingsLayout.applyCenteredMaxWidth(binding.root)

        val ruleAdapter = RomajiEnglishBoundaryRuleAdapter(
            onEdit = { rule -> showRuleDialog(existing = rule) },
            onDelete = { rule -> confirmDelete(rule) },
        )
        adapter = ruleAdapter
        binding.recyclerBoundaryRules.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerBoundaryRules.adapter = ruleAdapter
        binding.recyclerBoundaryRules.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL),
        )
        binding.fabAddBoundaryRule.setOnClickListener { showRuleDialog(existing = null) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.rules.collect { list ->
                    ruleAdapter.submitList(list)
                    binding.textBoundaryRulesEmpty.isVisible = list.isEmpty()
                    binding.recyclerBoundaryRules.isVisible = list.isNotEmpty()
                }
            }
        }
    }

    private fun showRuleDialog(existing: RomajiEnglishBoundaryRule?) {
        if (!isAdded || context == null) return
        activeDialog?.dismiss()
        val ctx = requireContext()
        val dialogBinding = DialogRomajiEnglishBoundaryRuleBinding.inflate(layoutInflater)

        val targetValues = listOf(
            RomajiEnglishBoundaryRule.TARGET_EN,
            RomajiEnglishBoundaryRule.TARGET_RO,
        )
        val targetLabels = listOf(
            getString(R.string.romaji_english_boundary_rule_target_en),
            getString(R.string.romaji_english_boundary_rule_target_ro),
        )
        dialogBinding.spinnerRuleTarget.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            targetLabels,
        )

        val strengthValues = listOf(
            RomajiEnglishBoundaryRule.STRENGTH_HARD,
            RomajiEnglishBoundaryRule.STRENGTH_SOFT,
        )
        val strengthLabels = listOf(
            getString(R.string.romaji_english_boundary_rule_strength_hard),
            getString(R.string.romaji_english_boundary_rule_strength_soft),
        )
        dialogBinding.spinnerRuleStrength.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            strengthLabels,
        )

        val scopeValues = listOf(
            RomajiEnglishBoundaryRule.SCOPE_SEGMENT_BOUNDARY,
            RomajiEnglishBoundaryRule.SCOPE_EXACT_ONLY,
            RomajiEnglishBoundaryRule.SCOPE_ANY_SUBSTRING,
        )
        val scopeLabels = listOf(
            getString(R.string.romaji_english_boundary_rule_scope_boundary),
            getString(R.string.romaji_english_boundary_rule_scope_exact),
            getString(R.string.romaji_english_boundary_rule_scope_substring),
        )
        dialogBinding.spinnerRuleScope.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            scopeLabels,
        )

        if (existing != null) {
            dialogBinding.editRuleWord.setText(existing.word)
            dialogBinding.editRuleDisplay.setText(existing.canonicalDisplay)
            dialogBinding.spinnerRuleTarget.setSelection(
                targetValues.indexOf(existing.targetLang).coerceAtLeast(0),
            )
            dialogBinding.spinnerRuleStrength.setSelection(
                strengthValues.indexOf(existing.strength).coerceAtLeast(0),
            )
            dialogBinding.spinnerRuleScope.setSelection(
                scopeValues.indexOf(existing.scope).coerceAtLeast(0),
            )
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(
                if (existing == null) R.string.romaji_english_boundary_rule_add
                else R.string.romaji_english_boundary_rule_edit,
            )
            .setView(dialogBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val word = dialogBinding.editRuleWord.text?.toString().orEmpty()
                val display = dialogBinding.editRuleDisplay.text?.toString().orEmpty()
                val target = targetValues.getOrElse(dialogBinding.spinnerRuleTarget.selectedItemPosition) {
                    RomajiEnglishBoundaryRule.TARGET_EN
                }
                val strength = strengthValues.getOrElse(dialogBinding.spinnerRuleStrength.selectedItemPosition) {
                    RomajiEnglishBoundaryRule.STRENGTH_HARD
                }
                val scope = scopeValues.getOrElse(dialogBinding.spinnerRuleScope.selectedItemPosition) {
                    RomajiEnglishBoundaryRule.SCOPE_SEGMENT_BOUNDARY
                }
                viewModel.saveRule(
                    word = word,
                    targetLang = target,
                    strength = strength,
                    scope = scope,
                    canonicalDisplay = display,
                    existingId = existing?.id ?: 0L,
                ) { ok ->
                    if (!isAdded || context == null) return@saveRule
                    if (ok) {
                        val badge = getString(
                            if (target == RomajiEnglishBoundaryRule.TARGET_RO) {
                                R.string.romaji_english_boundary_rule_badge_ro
                            } else {
                                R.string.romaji_english_boundary_rule_badge_en
                            },
                        )
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.romaji_english_boundary_rule_saved, word.trim().lowercase(), badge),
                            Toast.LENGTH_SHORT,
                        ).show()
                        dialog.dismiss()
                    } else {
                        dialogBinding.editRuleWord.error = getString(R.string.romaji_english_boundary_rule_invalid_word)
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    private fun confirmDelete(rule: RomajiEnglishBoundaryRule) {
        if (!isAdded || context == null) return
        activeDialog?.dismiss()
        val dialog = AlertDialog.Builder(requireContext())
            .setMessage(getString(R.string.romaji_english_boundary_rule_delete_confirm, rule.word))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewModel.deleteRule(rule.id)
            }
            .create()
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    override fun onDestroyView() {
        activeDialog?.dismiss()
        activeDialog = null
        ResponsiveSettingsLayout.detach(_binding?.root)
        _binding?.recyclerBoundaryRules?.adapter = null
        adapter = null
        _binding = null
        super.onDestroyView()
    }
}
