package com.kazumaproject.markdownhelperkeyboard.clipboard_history.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentClipboardHistoryBinding
import com.kazumaproject.symbol_keyboard.ClipboardUiColors
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import com.kazumaproject.symbol_keyboard.R as SymR

@AndroidEntryPoint
class ClipboardHistoryFragment : Fragment() {

    private val viewModel: ClipboardHistoryViewModel by viewModels()
    private var _binding: FragmentClipboardHistoryBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: ClipboardHistoryAdapter
    private lateinit var layoutManager: StaggeredGridLayoutManager
    private var uiColors: ClipboardUiColors = ClipboardUiColors.defaultLight()
    private var latestFilteredItems: List<ClipboardHistoryItem> = emptyList()
    private var activeDialog: AlertDialog? = null
    private var activeDialogLoadJob: Job? = null
    private var activeSnackbar: Snackbar? = null
    private var searchWatcher: TextWatcher? = null

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri -> exportHistory(uri) }
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                result.data?.data?.let { uri -> importHistory(uri) }
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentClipboardHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        resolveColors()
        setupMenu()
        setupControls()
        setupRecyclerView()
        applySelectionBarTheme()
        observeViewModel()
    }

    private fun resolveColors() {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        uiColors = if (isNight) ClipboardUiColors.defaultDark() else ClipboardUiColors.defaultLight()
    }

    private fun setupMenu() {
        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.clipboard_history_menu, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    R.id.action_export_clipboard -> {
                        launchExportFilePicker()
                        true
                    }

                    R.id.action_import_clipboard -> {
                        launchImportFilePicker()
                        true
                    }

                    R.id.action_delete_all_clipboard -> {
                        showDeleteAllConfirmationDialog()
                        true
                    }

                    android.R.id.home -> {
                        findNavController().popBackStack()
                        true
                    }

                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun setupControls() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                viewModel.setSearchQuery(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        }
        searchWatcher = watcher
        binding.editTextClipboardSearch.addTextChangedListener(watcher)

        binding.chipGroupClipboardFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val filter = when (checkedIds.firstOrNull()) {
                R.id.chip_filter_pinned -> ClipboardHistoryFilter.PINNED
                R.id.chip_filter_text -> ClipboardHistoryFilter.TEXT
                R.id.chip_filter_image -> ClipboardHistoryFilter.IMAGE
                else -> ClipboardHistoryFilter.ALL
            }
            viewModel.setFilter(filter)
        }

        binding.fabAddClipboardItem.setOnClickListener {
            showAddTextDialog()
        }

        binding.buttonSelectionClose.setOnClickListener {
            viewModel.exitSelectionMode()
        }
        binding.buttonSelectionSelectAll.setOnClickListener {
            viewModel.toggleSelectAll(latestFilteredItems.map { it.id })
        }
        binding.buttonSelectionPin.setOnClickListener {
            val selectedItems = latestFilteredItems.filter { viewModel.selectedIds.value.contains(it.id) }
            if (selectedItems.isEmpty()) return@setOnClickListener
            val targetPinned = !selectedItems.all { it.isPinned }
            viewModel.setPinnedByIds(selectedItems.map { it.id }, targetPinned)
            viewModel.exitSelectionMode()
        }
        binding.buttonSelectionDelete.setOnClickListener {
            val selectedItems = latestFilteredItems.filter { viewModel.selectedIds.value.contains(it.id) }
            if (selectedItems.isEmpty()) return@setOnClickListener
            viewModel.exitSelectionMode()
            deleteItemsWithUndoSnackbar(selectedItems)
        }
    }

    private fun applySelectionBarTheme() {
        val density = resources.displayMetrics.density
        binding.clipboardSelectionBar.setBackgroundColor(uiColors.headerBackground)
        binding.textSelectionCount.setTextColor(uiColors.textPrimary)
        val circleBg = { bg: Int ->
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bg)
            }
        }
        binding.buttonSelectionClose.background = circleBg(uiColors.keySurface)
        ImageViewCompat.setImageTintList(
            binding.buttonSelectionClose,
            ColorStateList.valueOf(uiColors.iconPrimary),
        )
        binding.buttonSelectionPin.background = circleBg(uiColors.keySurface)
        ImageViewCompat.setImageTintList(
            binding.buttonSelectionPin,
            ColorStateList.valueOf(uiColors.iconPrimary),
        )
        binding.buttonSelectionDelete.background = circleBg(uiColors.dangerBackground)
        ImageViewCompat.setImageTintList(
            binding.buttonSelectionDelete,
            ColorStateList.valueOf(uiColors.dangerText),
        )
        ImageViewCompat.setImageTintList(
            binding.imageEmptyIcon,
            ColorStateList.valueOf(uiColors.iconMuted),
        )
        binding.textEmptyTitle.setTextColor(uiColors.textPrimary)
        binding.textEmptyMessage.setTextColor(uiColors.textSecondary)
        binding.fabAddClipboardItem.backgroundTintList = ColorStateList.valueOf(uiColors.accent)
        binding.fabAddClipboardItem.imageTintList = ColorStateList.valueOf(uiColors.onAccent)
        binding.buttonSelectionSelectAll.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(uiColors.keySurface)
        }
        binding.buttonSelectionSelectAll.setTextColor(uiColors.textPrimary)
    }

    private fun setupRecyclerView() {
        val spanCount = if (
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            resources.configuration.smallestScreenWidthDp >= 600
        ) 3 else 2
        layoutManager = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
        }
        adapter = ClipboardHistoryAdapter(
            onItemClicked = { item ->
                if (viewModel.isSelectionMode.value) {
                    viewModel.toggleSelection(item.id)
                } else {
                    when (item.itemType) {
                        ItemType.TEXT -> showEditTextDialog(item)
                        ItemType.IMAGE -> showImageDialog(item)
                    }
                }
            },
            onItemLongClicked = { item ->
                if (viewModel.isSelectionMode.value) {
                    viewModel.toggleSelection(item.id)
                } else {
                    viewModel.enterSelectionMode(item.id)
                }
            },
            onPinToggleClicked = { item ->
                viewModel.setPinned(item.id, !item.isPinned)
            },
        )
        adapter.setThemeColors(uiColors)
        binding.recyclerViewClipboard.layoutManager = layoutManager
        binding.recyclerViewClipboard.adapter = adapter
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.filteredItems,
                        viewModel.allHistory,
                        viewModel.searchQuery,
                        viewModel.activeFilter,
                    ) { filtered, all, query, filter ->
                        Triple(filtered, all.isEmpty(), query.isNotBlank() || filter != ClipboardHistoryFilter.ALL)
                    }.collect { (filtered, isAllEmpty, hasActiveFilter) ->
                        latestFilteredItems = filtered
                        viewModel.pruneSelection(filtered)
                        if (filtered.isEmpty()) {
                            binding.recyclerViewClipboard.visibility = View.GONE
                            binding.clipboardEmptyState.visibility = View.VISIBLE
                            if (!isAllEmpty && hasActiveFilter) {
                                binding.textEmptyTitle.setText(R.string.clipboard_history_no_results_title)
                                binding.textEmptyMessage.setText(R.string.clipboard_history_no_results_message)
                            } else {
                                binding.textEmptyTitle.setText(R.string.clipboard_history_empty_title)
                                binding.textEmptyMessage.setText(R.string.clipboard_history_empty_message)
                            }
                            adapter.submitList(emptyList())
                        } else {
                            binding.clipboardEmptyState.visibility = View.GONE
                            binding.recyclerViewClipboard.visibility = View.VISIBLE
                            adapter.submitList(ClipboardHistoryViewModel.buildSectionedList(filtered))
                            layoutManager.invalidateSpanAssignments()
                        }
                    }
                }

                launch {
                    combine(
                        viewModel.isSelectionMode,
                        viewModel.selectedIds,
                    ) { selectionMode, selectedIds ->
                        selectionMode to selectedIds
                    }.collect { (selectionMode, selectedIds) ->
                        binding.clipboardSelectionBar.visibility = if (selectionMode) View.VISIBLE else View.GONE
                        val selectedCount = selectedIds.size
                        val hasSelection = selectedCount > 0
                        val allSelected = latestFilteredItems.isNotEmpty() && selectedCount == latestFilteredItems.size
                        binding.textSelectionCount.text = getString(
                            SymR.string.symbol_clipboard_selected_count,
                            selectedCount,
                        )
                        binding.buttonSelectionSelectAll.setText(
                            if (allSelected) SymR.string.symbol_clipboard_clear_selection
                            else SymR.string.symbol_clipboard_select_all
                        )
                        binding.buttonSelectionSelectAll.setTextColor(
                            if (allSelected) uiColors.accentSoftInk else uiColors.textPrimary
                        )
                        binding.buttonSelectionSelectAll.background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = TypedValue.applyDimension(
                                TypedValue.COMPLEX_UNIT_DIP, 999f, resources.displayMetrics
                            )
                            setColor(if (allSelected) uiColors.accentSoft else uiColors.keySurface)
                        }
                        binding.buttonSelectionPin.isEnabled = hasSelection
                        binding.buttonSelectionPin.alpha = if (hasSelection) 1f else 0.4f
                        binding.buttonSelectionDelete.isEnabled = hasSelection
                        binding.buttonSelectionDelete.alpha = if (hasSelection) 1f else 0.4f
                        adapter.setSelectionState(selectionMode, selectedIds)
                    }
                }
            }
        }
    }

    private fun deleteItemsWithUndoSnackbar(items: List<ClipboardHistoryItem>) {
        viewModel.deleteWithUndo(items) { deletedCount ->
            val root = _binding?.root ?: run {
                viewModel.discardUndoBuffer()
                return@deleteWithUndo
            }
            if (deletedCount == 0) {
                Toast.makeText(root.context, R.string.update_failed, Toast.LENGTH_SHORT).show()
                return@deleteWithUndo
            }
            val msg = if (deletedCount == 1) {
                getString(R.string.clipboard_history_deleted_single)
            } else {
                getString(R.string.clipboard_history_deleted_multiple, deletedCount)
            }
            val snackbar = Snackbar.make(root, msg, Snackbar.LENGTH_LONG)
                .setAnchorView(binding.fabAddClipboardItem)
            snackbar.setAction(R.string.clipboard_history_undo) {
                if (activeSnackbar === snackbar) viewModel.undoLastDeletion()
            }
            snackbar.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    // Material dismisses the previous bar asynchronously when showing a new one.
                    if (activeSnackbar !== snackbar) return
                    activeSnackbar = null
                    if (event != DISMISS_EVENT_ACTION) viewModel.discardUndoBuffer()
                }
            })
            activeSnackbar = snackbar
            snackbar.show()
        }
    }

    private fun showAddTextDialog() {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_edit_text, null)
        val editText = dialogView.findViewById<EditText>(R.id.edit_text_clipboard_content)
        val pinCheck = dialogView.findViewById<CheckBox>(R.id.checkbox_clipboard_pin)

        activeDialog?.dismiss()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.clipboard_history_add_title))
            .setView(dialogView)
            .setPositiveButton(getString(R.string.save_string), null)
            .setNegativeButton(getString(R.string.cancel_string), null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = editText.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    editText.error = getString(R.string.clipboard_history_empty_error)
                    return@setOnClickListener
                }
                viewModel.insertNewText(text, pinCheck.isChecked)
                Toast.makeText(context, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    private fun showEditTextDialog(item: ClipboardHistoryItem) {
        activeDialogLoadJob?.cancel()
        activeDialogLoadJob = viewLifecycleOwner.lifecycleScope.launch {
            val fullText = withContext(Dispatchers.IO) {
                viewModel.getFullText(item)
            }
            if (!isAdded || _binding == null) return@launch

            val dialogView =
                LayoutInflater.from(requireContext()).inflate(R.layout.dialog_edit_text, null)
            val editText = dialogView.findViewById<EditText>(R.id.edit_text_clipboard_content)
            val pinCheck = dialogView.findViewById<CheckBox>(R.id.checkbox_clipboard_pin)
            editText.setText(fullText)
            editText.setSelection(fullText.length)
            pinCheck.isChecked = item.isPinned

            activeDialog?.dismiss()
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.edit_word_title))
                .setView(dialogView)
                .setPositiveButton(getString(R.string.save_string), null)
                .setNegativeButton(getString(R.string.cancel_string), null)
                .setNeutralButton(getString(R.string.delete_string)) { _, _ ->
                    deleteItemsWithUndoSnackbar(listOf(item))
                }
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val updatedText = editText.text?.toString()?.trim().orEmpty()
                    if (updatedText.isEmpty()) {
                        editText.error = getString(R.string.clipboard_history_empty_error)
                        return@setOnClickListener
                    }
                    viewModel.updateTextContent(item, updatedText, pinCheck.isChecked)
                    Toast.makeText(context, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            dialog.setOnDismissListener {
                if (activeDialog === dialog) activeDialog = null
            }
            activeDialog = dialog
            dialog.show()
        }
    }

    private fun showImageDialog(item: ClipboardHistoryItem) {
        activeDialogLoadJob?.cancel()
        activeDialogLoadJob = viewLifecycleOwner.lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                viewModel.getFullImage(item)
            }
            if (!isAdded || _binding == null) {
                if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                return@launch
            }
            val dialogView =
                LayoutInflater.from(requireContext()).inflate(R.layout.dialog_show_image, null)
            val imageView = dialogView.findViewById<ImageView>(R.id.image_view_dialog)
            if (bitmap != null && !bitmap.isRecycled) {
                imageView.setImageBitmap(bitmap)
            }

            activeDialog?.dismiss()
            val dialog = AlertDialog.Builder(requireContext())
                .setView(dialogView)
                .setNegativeButton(getString(R.string.close), null)
                .setNeutralButton(getString(R.string.delete_string)) { _, _ ->
                    deleteItemsWithUndoSnackbar(listOf(item))
                }
                .setPositiveButton(getString(R.string.share)) { _, _ ->
                    bitmap?.takeUnless { it.isRecycled }?.let {
                        shareImage(it)
                    } ?: Toast.makeText(context, getString(R.string.failed_share), Toast.LENGTH_SHORT)
                        .show()
                }
                .create()
            dialog.setOnDismissListener {
                imageView.setImageDrawable(null)
                if (activeDialog === dialog) activeDialog = null
            }
            activeDialog = dialog
            dialog.show()
        }
    }

    private fun shareImage(bitmap: Bitmap) {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val cachePath = File(requireContext().cacheDir, "images")
                cachePath.mkdirs()
                val file = File(cachePath, "shared_image.png")
                FileOutputStream(file).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }

                val authority = "${requireContext().packageName}.fileprovider"
                val contentUri = FileProvider.getUriForFile(requireContext(), authority, file)

                withContext(Dispatchers.Main) {
                    if (!isAdded) return@withContext
                    val shareIntent = Intent().apply {
                        action = Intent.ACTION_SEND
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        setDataAndType(
                            contentUri,
                            requireContext().contentResolver.getType(contentUri)
                        )
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                    }
                    startActivity(
                        Intent.createChooser(
                            shareIntent,
                            getString(R.string.share_image)
                        )
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (isAdded) {
                        Toast.makeText(context, getString(R.string.failed_share), Toast.LENGTH_SHORT)
                            .show()
                    }
                }
            }
        }
    }

    private fun launchExportFilePicker() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "clipboard_history_backup.json")
        }
        exportLauncher.launch(intent)
    }

    private fun launchImportFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        importLauncher.launch(intent)
    }

    private fun exportHistory(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val jsonString = viewModel.exportToJson()
                withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openFileDescriptor(uri, "w")?.use {
                        FileOutputStream(it.fileDescriptor).use { fos ->
                            fos.write(jsonString.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                Toast.makeText(
                    context,
                    getString(R.string.success_to_export_string),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    getString(R.string.fail_to_export_string),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun importHistory(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val jsonString = withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openInputStream(uri)?.use {
                        it.reader(Charsets.UTF_8).readText()
                    }
                }
                if (jsonString != null) {
                    val count = viewModel.importFromJson(jsonString)
                    Toast.makeText(
                        context,
                        "${count}${getString(R.string.import_item_string)}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    getString(R.string.fail_to_import_string),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showDeleteAllConfirmationDialog() {
        activeDialog?.dismiss()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.confirm_all_delete_title))
            .setMessage(getString(R.string.delete_all_clipboard_history))
            .setPositiveButton(getString(R.string.delete_all)) { _, _ ->
                viewModel.deleteAll()
                Toast.makeText(context, getString(R.string.deleted_string), Toast.LENGTH_SHORT)
                    .show()
            }
            .setNegativeButton(getString(R.string.cancel_string), null)
            .create()
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    override fun onDestroyView() {
        activeDialogLoadJob?.cancel()
        activeDialogLoadJob = null
        activeDialog?.dismiss()
        activeDialog = null
        activeSnackbar?.dismiss()
        if (activeSnackbar != null) viewModel.discardUndoBuffer()
        activeSnackbar = null
        searchWatcher?.let { binding.editTextClipboardSearch.removeTextChangedListener(it) }
        searchWatcher = null
        binding.recyclerViewClipboard.adapter = null
        if (::adapter.isInitialized) {
            adapter.clearCache()
        }
        super.onDestroyView()
        _binding = null
    }
}
