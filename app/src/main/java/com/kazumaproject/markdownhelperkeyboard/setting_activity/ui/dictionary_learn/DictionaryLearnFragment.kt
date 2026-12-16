package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.dictionary_learn

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kazumaproject.markdownhelperkeyboard.util.dismissOnDestroy
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.TextInputEditText
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentLearnDictionaryBinding
import com.kazumaproject.markdownhelperkeyboard.learning.adapter.LearnDictionaryAdapter
import com.kazumaproject.markdownhelperkeyboard.learning.backup.LearnDictionaryBackupCodec
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnUpdateResult
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.FileOutputStream
import javax.inject.Inject

@AndroidEntryPoint
class DictionaryLearnFragment : Fragment() {

    private var _binding: FragmentLearnDictionaryBinding? = null
    private val binding get() = _binding!!

    @Inject
    lateinit var learnRepository: LearnRepository

    @Inject
    lateinit var learnBigramRepository: LearnBigramRepository

    private enum class LearnViewMode {
        READING_ASC,
        RECENT_DESC,
        USAGE_DESC,
        PHRASES_ONLY,
        PINNED_ONLY,
    }

    private lateinit var learnDictionaryAdapter: LearnDictionaryAdapter
    private var allLearnItems: List<Pair<String, List<LearnEntity>>> = emptyList()
    private var learnSearchQuery: String = ""
    private var learnViewMode: LearnViewMode = LearnViewMode.READING_ASC

    // Export
    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    exportLearnedData(uri)
                }
            }
        }

    // Import
    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri ->
                    importLearnedData(uri)
                }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLearnDictionaryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        learnDictionaryAdapter = LearnDictionaryAdapter()

        setupMenu()
        setupRecyclerView()
        setupSearch()
        observeDictionaryData()
    }

    private fun setupMenu() {
        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.learn_dictionary_menu, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    R.id.action_sort_filter_learn -> {
                        showSortFilterDialog()
                        true
                    }

                    R.id.action_export_learn -> {
                        launchExportFilePicker()
                        true
                    }

                    R.id.action_import_learn -> {
                        launchImportFilePicker()
                        true
                    }

                    R.id.action_delete_all_learn -> {
                        showDeleteAllConfirmationDialog()
                        true
                    }

                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun setupRecyclerView() {
        binding.learnDictionaryRecyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = learnDictionaryAdapter
        }
        binding.learnDictionaryFastScroller.attachToRecyclerView(binding.learnDictionaryRecyclerView)

        learnDictionaryAdapter.setOnItemChildrenClickListener { input, output ->
            showEditDeleteDialog(input, output)
        }

        learnDictionaryAdapter.setOnItemLongClickListener { input ->
            showConfirmationDialog(
                message = buildSpannableMessage(getString(R.string.yomi_edit_text_title), input),
                positiveAction = { deleteByInput(input) })
        }

        learnDictionaryAdapter.setOnItemChildrenLongClickListener { input, output ->
            showConfirmationDialog(
                message = buildSpannableMessage(getString(R.string.word_edit_text_title), output),
                positiveAction = { deleteByInputAndOutput(input, output) })
        }
    }

    private fun setupSearch() {
        binding.editTextSearchLearnDictionary.addTextChangedListener { text ->
            learnSearchQuery = text?.toString().orEmpty()
            applyLearnDictionaryFilter()
        }
    }

    private fun observeDictionaryData() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                learnRepository.all().collectLatest { data ->
                    allLearnItems = data.groupBy { it.input }.toSortedMap(compareBy { it })
                        .map { (key, value) ->
                            key to value.sortedWith(
                                compareByDescending<LearnEntity> { it.isPhrase }
                                    .thenBy { it.score }
                                    .thenByDescending { it.lastUsedAt }
                            )
                        }
                    applyLearnDictionaryFilter()
                }
            }
        }
    }

    private fun showSortFilterDialog() {
        val modes = LearnViewMode.entries
        val labels = arrayOf(
            getString(R.string.learn_dictionary_mode_reading),
            getString(R.string.learn_dictionary_mode_recent),
            getString(R.string.learn_dictionary_mode_usage),
            getString(R.string.learn_dictionary_mode_phrases),
            getString(R.string.learn_dictionary_mode_pinned),
        )
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.learn_dictionary_sort_filter_menu))
            .setSingleChoiceItems(labels, modes.indexOf(learnViewMode)) { dialog, which ->
                learnViewMode = modes.getOrElse(which) { LearnViewMode.READING_ASC }
                applyLearnDictionaryFilter()
                dialog.dismiss()
            }
            .setNegativeButton(getString(R.string.cancel_string), null)
            .show()
            .dismissOnDestroy(viewLifecycleOwner)
    }

    private fun applyLearnDictionaryFilter() {
        val binding = _binding ?: return
        val query = learnSearchQuery.trim()
        val modeFiltered = when (learnViewMode) {
            LearnViewMode.PHRASES_ONLY -> allLearnItems.mapNotNull { (input, outputs) ->
                val phrases = outputs.filter { it.isPhrase }
                if (phrases.isEmpty()) null else input to phrases
            }

            LearnViewMode.PINNED_ONLY -> allLearnItems.mapNotNull { (input, outputs) ->
                val pinned = outputs.filter { it.isManualScore }
                if (pinned.isEmpty()) null else input to pinned
            }

            else -> allLearnItems
        }
        val queryFiltered = if (query.isEmpty()) {
            modeFiltered
        } else {
            modeFiltered
                .filter { (input, outputs) ->
                    input.contains(query, ignoreCase = true) ||
                        outputs.any { it.out.contains(query, ignoreCase = true) }
                }
        }
        learnDictionaryAdapter.learnDataList = if (query.isNotEmpty()) {
            queryFiltered.sortedWith(
                compareBy<Pair<String, List<LearnEntity>>> {
                    learnDictionarySearchRank(it, query)
                }.thenBy {
                    learnDictionaryMatchedLength(it, query)
                }.thenBy {
                    it.first
                }
            )
        } else {
            when (learnViewMode) {
                LearnViewMode.RECENT_DESC -> queryFiltered.sortedByDescending { (_, outputs) ->
                    outputs.maxOfOrNull { it.lastUsedAt } ?: 0L
                }

                LearnViewMode.USAGE_DESC -> queryFiltered.sortedByDescending { (_, outputs) ->
                    outputs.maxOfOrNull { it.usageCount } ?: 0
                }

                else -> queryFiltered
            }
        }
        binding.learnDictionaryRecyclerView.post {
            _binding?.learnDictionaryFastScroller?.invalidate()
        }
    }

    private fun learnDictionarySearchRank(
        item: Pair<String, List<LearnEntity>>,
        query: String,
    ): Int {
        val (input, outputs) = item
        return when {
            input.equals(query, ignoreCase = true) ||
                outputs.any { it.out.equals(query, ignoreCase = true) } -> 0

            input.startsWith(query, ignoreCase = true) ||
                outputs.any { it.out.startsWith(query, ignoreCase = true) } -> 1

            input.contains(query, ignoreCase = true) ||
                outputs.any { it.out.contains(query, ignoreCase = true) } -> 2

            else -> 3
        }
    }

    private fun learnDictionaryMatchedLength(
        item: Pair<String, List<LearnEntity>>,
        query: String
    ): Int {
        val (input, outputs) = item
        return sequenceOf(input)
            .plus(outputs.asSequence().map { it.out })
            .filter { it.contains(query, ignoreCase = true) }
            .minOfOrNull { it.length } ?: Int.MAX_VALUE
    }

    private fun launchExportFilePicker() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "learned_dictionary_backup.json")
        }
        exportLauncher.launch(intent)
    }

    private fun launchImportFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        importLauncher.launch(intent)
    }

    private fun showDeleteAllConfirmationDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.reset_learning_dictionary_dialog_title))
            .setMessage(getString(R.string.reset_learning_dictionary_dialog_message))
            .setPositiveButton(getString(R.string.delete_all)) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch { deleteAll() }
            }
            .setNegativeButton(getString(R.string.cancel_string), null)
            .show()
            .dismissOnDestroy(viewLifecycleOwner)
    }

    private fun exportLearnedData(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            _binding?.progressBarLearnDictionaryFragment?.isVisible = true
            val wordsToExport = learnRepository.all().first()
            if (wordsToExport.isEmpty()) {
                Toast.makeText(context, "エクスポートする単語がありません", Toast.LENGTH_SHORT)
                    .show()
                _binding?.progressBarLearnDictionaryFragment?.isVisible = false
                return@launch
            }
            try {
                val currentEventSeq = learnRepository.getCurrentEventSeq()
                val jsonString = LearnDictionaryBackupCodec.encode(
                    entries = wordsToExport,
                    lastEventSeq = currentEventSeq,
                )
                requireContext().contentResolver.openFileDescriptor(uri, "w")?.use {
                    FileOutputStream(it.fileDescriptor).use { fos ->
                        fos.write(jsonString.toByteArray(Charsets.UTF_8))
                    }
                }
                Toast.makeText(
                    context,
                    getString(R.string.success_to_export_string),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(
                    context,
                    getString(R.string.fail_to_export_string),
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                _binding?.progressBarLearnDictionaryFragment?.isVisible = false
            }
        }
    }

    private fun importLearnedData(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            _binding?.progressBarLearnDictionaryFragment?.isVisible = true
            try {
                val jsonString = requireContext().contentResolver.openInputStream(uri)?.use {
                    it.reader(Charsets.UTF_8).readText()
                }

                if (jsonString != null) {
                    val payload = LearnDictionaryBackupCodec.decode(jsonString)
                    learnRepository.mergeImportedEntries(
                        learnDataList = payload.entries,
                        importedEventSeqBaseline = payload.lastEventSeq,
                    )
                    Toast.makeText(
                        context,
                        "${payload.entries.size}${getString(R.string.import_text_string)}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(
                    context,
                    getString(R.string.fail_to_import_string),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                _binding?.progressBarLearnDictionaryFragment?.isVisible = false
            }
        }
    }

    private fun showEditDeleteDialog(input: String, output: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val entity = learnRepository.findLearnDataByInputAndOutput(input, output)
            if (entity == null) {
                Toast.makeText(
                    context,
                    getString(R.string.data_not_found_string),
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val context = requireContext()
            val dialogView =
                LayoutInflater.from(context).inflate(R.layout.dialog_edit_learn_entry, null)
            val editTextYomi = dialogView.findViewById<TextInputEditText>(R.id.edit_text_input)
            val editTextTango = dialogView.findViewById<TextInputEditText>(R.id.edit_text_output)
            val editTextScore = dialogView.findViewById<TextInputEditText>(R.id.edit_text_score)
            val checkboxLockScore = dialogView.findViewById<MaterialCheckBox>(R.id.checkbox_lock_score)

            editTextYomi.setText(entity.input)
            editTextTango.setText(entity.out)
            editTextScore.setText(entity.score.toString())
            checkboxLockScore.isChecked = entity.isManualScore
            val initialScoreText = entity.score.toString()
            editTextScore.addTextChangedListener { text ->
                if (text?.toString() != initialScoreText) {
                    checkboxLockScore.isChecked = true
                }
            }

            val dialog = AlertDialog.Builder(context)
                .setTitle(getString(R.string.learn_dictionary_edit_dialog_title))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save_string)) { _, _ ->
                    val newInput = editTextYomi.text.toString()
                    val newOutput = editTextTango.text.toString()
                    val newScore = editTextScore.text.toString().toIntOrNull() ?: entity.score
                    val isManualScore = checkboxLockScore.isChecked

                    if (newInput.isNotBlank() && newOutput.isNotBlank()) {
                        updateLearnData(entity, newInput, newOutput, newScore, isManualScore)
                    }
                }
                .setNegativeButton(getString(R.string.cancel_string), null)
                .setNeutralButton(getString(R.string.delete_string)) { _, _ ->
                    showConfirmationDialog(
                        message = buildSpannableMessage(
                            getString(R.string.word_edit_text_title),
                            output
                        ),
                        positiveAction = { deleteByInputAndOutput(input, output) }
                    )
                }
                .show()
                .dismissOnDestroy(viewLifecycleOwner)

            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setTextColor(
                    ContextCompat.getColor(
                        context,
                        com.kazumaproject.core.R.color.enter_key_bg
                    )
                )
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                .setTextColor(
                    ContextCompat.getColor(
                        context,
                        com.kazumaproject.core.R.color.main_text_color
                    )
                )
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setTextColor(
                    ContextCompat.getColor(
                        context,
                        com.kazumaproject.core.R.color.main_text_color
                    )
                )
        }
    }

    private fun updateLearnData(
        originalEntity: LearnEntity,
        newInput: String,
        newOutput: String,
        newScore: Int,
        isManualScore: Boolean,
    ) {
        viewLifecycleOwner.lifecycleScope.launch {
            _binding?.progressBarLearnDictionaryFragment?.isVisible = true
            try {
                val updatedEntity = originalEntity.copy(
                    input = newInput,
                    out = newOutput,
                    score = newScore,
                    isManualScore = isManualScore,
                )
                when (learnRepository.updateSafely(updatedEntity)) {
                    LearnUpdateResult.Updated -> {
                        Toast.makeText(context, getString(R.string.updated_string), Toast.LENGTH_SHORT)
                            .show()
                    }

                    LearnUpdateResult.Duplicate -> {
                        Toast.makeText(
                            context,
                            getString(R.string.duplicate_item_exists),
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                    LearnUpdateResult.Error -> {
                        Toast.makeText(context, getString(R.string.update_failed), Toast.LENGTH_SHORT)
                            .show()
                    }
                }
            } finally {
                _binding?.progressBarLearnDictionaryFragment?.isVisible = false
            }
        }
    }

    private fun showConfirmationDialog(
        message: CharSequence, positiveAction: suspend () -> Unit
    ) {
        val dialog =
            AlertDialog.Builder(requireContext()).setTitle(getString(R.string.confirm_delete_title))
                .setMessage(message)
                .setPositiveButton(getString(R.string.yes_string)) { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        _binding?.progressBarLearnDictionaryFragment?.isVisible = true
                        try {
                            positiveAction()
                        } finally {
                            _binding?.progressBarLearnDictionaryFragment?.isVisible = false
                        }
                    }
                }.setNegativeButton(getString(R.string.no_string), null)
                .show()
                .dismissOnDestroy(viewLifecycleOwner)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    com.kazumaproject.core.R.color.enter_key_bg
                )
            )
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            .setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    com.kazumaproject.core.R.color.main_text_color
                )
            )
    }

    private fun buildSpannableMessage(prefix: String, content: String): SpannableStringBuilder {
        return SpannableStringBuilder().append(prefix).append(
            content, ForegroundColorSpan(
                ContextCompat.getColor(
                    requireContext(),
                    com.kazumaproject.core.R.color.enter_key_bg
                )
            ), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        ).append(getString(R.string.confirm_delete_message))
    }

    private suspend fun deleteByInput(input: String) {
        learnRepository.deleteByInput(input)
    }

    private suspend fun deleteByInputAndOutput(input: String, output: String) {
        learnRepository.deleteByInputAndOutput(input = input, output = output)
    }

    private suspend fun deleteAll() {
        learnRepository.deleteAll()
        learnBigramRepository.deleteAll()
    }

    override fun onDestroyView() {
        binding.learnDictionaryFastScroller.detachFromRecyclerView()
        binding.learnDictionaryRecyclerView.adapter = null
        super.onDestroyView()
        _binding = null
    }
}
