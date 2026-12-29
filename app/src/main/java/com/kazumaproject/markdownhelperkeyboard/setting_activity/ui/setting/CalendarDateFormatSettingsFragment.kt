package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.DialogEditCalendarDateFormatBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentCalendarDateFormatSettingsBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ListItemCalendarDateFormatBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarDateFormatConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarDateFormatItem
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarDateFormatter
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarPatternValidation
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.CalendarTokenCategory
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

@AndroidEntryPoint
class CalendarDateFormatSettingsFragment : Fragment() {
    private var binding: FragmentCalendarDateFormatSettingsBinding? = null
    private var touchHelper: ItemTouchHelper? = null
    private var activeDialog: AlertDialog? = null
    private var previewHandler: Handler? = null
    private var previewTick: Runnable? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val viewBinding = FragmentCalendarDateFormatSettingsBinding.inflate(inflater, container, false)
        binding = viewBinding
        val adapter = FormatAdapter(AppPreference.calendar_date_format_config)
        viewBinding.calendarFormatList.layoutManager = LinearLayoutManager(requireContext())
        viewBinding.calendarFormatList.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean = adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
            override fun isLongPressDragEnabled(): Boolean = false
        }).also { it.attachToRecyclerView(viewBinding.calendarFormatList) }

        viewBinding.calendarFormatAdd.setOnClickListener {
            showEditorDialog(existing = null) { item ->
                adapter.addOrUpdate(item)
            }
        }
        viewBinding.calendarFormatReset.setOnClickListener {
            activeDialog?.dismiss()
            activeDialog = AlertDialog.Builder(requireContext())
                .setTitle(R.string.calendar_date_format_reset)
                .setMessage(R.string.calendar_date_format_reset_confirm)
                .setNegativeButton(R.string.cancel_string, null)
                .setPositiveButton(R.string.calendar_date_format_reset) { _, _ ->
                    val defaults = CalendarDateFormatConfig()
                    AppPreference.calendar_date_format_config = defaults
                    adapter.replace(defaults)
                }
                .show()
        }
        return viewBinding.root
    }

    override fun onDestroyView() {
        stopPreviewTicker()
        activeDialog?.dismiss()
        activeDialog = null
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        binding?.calendarFormatList?.adapter = null
        binding = null
        super.onDestroyView()
    }

    private fun stopPreviewTicker() {
        previewTick?.let { previewHandler?.removeCallbacks(it) }
        previewTick = null
        previewHandler = null
    }

    private fun showEditorDialog(
        existing: CalendarDateFormatItem?,
        onSave: (CalendarDateFormatItem) -> Unit,
    ) {
        stopPreviewTicker()
        activeDialog?.dismiss()
        val dialogBinding = DialogEditCalendarDateFormatBinding.inflate(layoutInflater)
        dialogBinding.dialogFormatLabelInput.setText(existing?.label.orEmpty())
        dialogBinding.dialogFormatPatternInput.setText(existing?.pattern.orEmpty())

        val handler = Handler(Looper.getMainLooper())
        previewHandler = handler

        fun updatePreview() {
            val pattern = dialogBinding.dialogFormatPatternInput.text?.toString().orEmpty()
            val validation = CalendarDateFormatter.validatePattern(pattern)
            val errorText = when (validation) {
                CalendarPatternValidation.Valid -> null
                CalendarPatternValidation.Blank -> getString(R.string.calendar_date_format_error_blank)
                CalendarPatternValidation.UnclosedBrace -> getString(R.string.calendar_date_format_error_unclosed)
                CalendarPatternValidation.UnexpectedClosingBrace ->
                    getString(R.string.calendar_date_format_error_unexpected_close)
                is CalendarPatternValidation.UnknownToken ->
                    getString(R.string.calendar_date_format_error_unknown_token, validation.token)
            }
            dialogBinding.dialogFormatPatternLayout.error = errorText
            dialogBinding.dialogFormatPreview.text = if (pattern.isBlank()) {
                "—"
            } else {
                CalendarDateFormatter.format(pattern, Calendar.getInstance(), System.currentTimeMillis())
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updatePreview()
        }
        dialogBinding.dialogFormatPatternInput.addTextChangedListener(watcher)
        buildTokenChips(dialogBinding.dialogFormatTokenContainer, dialogBinding.dialogFormatPatternInput)
        updatePreview()

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(
                if (existing == null) R.string.calendar_date_format_add_title
                else R.string.calendar_date_format_edit_title,
            )
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel_string, null)
            .setPositiveButton(R.string.save_string, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val pattern = dialogBinding.dialogFormatPatternInput.text?.toString().orEmpty().trim()
                val validation = CalendarDateFormatter.validatePattern(pattern)
                if (validation != CalendarPatternValidation.Valid) {
                    updatePreview()
                    return@setOnClickListener
                }
                val label = dialogBinding.dialogFormatLabelInput.text?.toString().orEmpty().trim()
                val id = existing?.id ?: "custom_${System.currentTimeMillis()}"
                val item = CalendarDateFormatItem(
                    id = id,
                    label = label.ifBlank { pattern },
                    pattern = pattern,
                    enabled = existing?.enabled ?: true,
                    isCustom = existing?.isCustom ?: true,
                )
                onSave(item)
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            dialogBinding.dialogFormatPatternInput.removeTextChangedListener(watcher)
            stopPreviewTicker()
            if (activeDialog === dialog) activeDialog = null
        }

        val tick = object : Runnable {
            override fun run() {
                if (activeDialog !== dialog || !dialog.isShowing) return
                val pattern = dialogBinding.dialogFormatPatternInput.text?.toString().orEmpty()
                if (CalendarDateFormatter.usesLiveClock(pattern)) {
                    updatePreview()
                }
                handler.postDelayed(this, 250L)
            }
        }
        previewTick = tick
        activeDialog = dialog
        dialog.show()
        handler.postDelayed(tick, 250L)
    }

    private fun buildTokenChips(container: LinearLayout, target: android.widget.EditText) {
        val grouped = CalendarDateFormatter.ALL_TOKEN_CHIPS.groupBy { it.category }
        val categoryTitles = listOf(
            CalendarTokenCategory.DATE to R.string.calendar_token_category_date,
            CalendarTokenCategory.ERA to R.string.calendar_token_category_era,
            CalendarTokenCategory.TIME to R.string.calendar_token_category_time,
            CalendarTokenCategory.TIMEZONE to R.string.calendar_token_category_timezone,
            CalendarTokenCategory.UNIX to R.string.calendar_token_category_unix,
            CalendarTokenCategory.CALENDAR to R.string.calendar_token_category_calendar,
        )
        val density = resources.displayMetrics.density
        categoryTitles.forEach { (category, titleRes) ->
            val tokens = grouped[category].orEmpty()
            if (tokens.isEmpty()) return@forEach
            val header = TextView(requireContext()).apply {
                setText(titleRes)
                textSize = 12f
                setPadding(0, (8 * density).toInt(), 0, (4 * density).toInt())
            }
            container.addView(header)
            val group = ChipGroup(requireContext()).apply {
                isSingleLine = false
                chipSpacingHorizontal = (6 * density).toInt()
                chipSpacingVertical = (2 * density).toInt()
            }
            tokens.forEach { chipSpec ->
                val chip = Chip(requireContext()).apply {
                    text = "${chipSpec.token} (${chipSpec.sampleHint})"
                    isCheckable = false
                    setOnClickListener {
                        val editable = target.text ?: return@setOnClickListener
                        val start = target.selectionStart.coerceAtLeast(0)
                        val end = target.selectionEnd.coerceAtLeast(start)
                        editable.replace(start, end, chipSpec.token)
                        target.setSelection((start + chipSpec.token.length).coerceAtMost(editable.length))
                    }
                }
                group.addView(chip)
            }
            container.addView(group)
        }
    }

    private inner class FormatAdapter(config: CalendarDateFormatConfig) :
        RecyclerView.Adapter<FormatHolder>() {
        private val items = config.normalized().items.toMutableList()
        private val previewCal = GregorianCalendar(Locale.ROOT).apply {
            clear()
            set(2026, Calendar.JANUARY, 5, 9, 5, 7)
            set(Calendar.MILLISECOND, 123)
        }

        init {
            setHasStableIds(true)
        }

        override fun getItemCount(): Int = items.size
        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FormatHolder = FormatHolder(
            ListItemCalendarDateFormatBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        )

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: FormatHolder, position: Int) {
            val item = items[position]
            val example = CalendarDateFormatter.format(item.pattern, previewCal, previewCal.timeInMillis)
            val subtitle = if (item.label.isNotBlank() && item.label != item.pattern) {
                "${item.label}  •  ${item.pattern}"
            } else {
                item.pattern
            }
            with(holder.row) {
                calendarFormatExample.text = example
                calendarFormatPattern.text = subtitle
                calendarFormatEnabled.contentDescription = item.label.ifBlank { item.pattern }
                calendarFormatEnabled.setOnCheckedChangeListener(null)
                calendarFormatEnabled.isChecked = item.enabled
                calendarFormatEnabled.setOnCheckedChangeListener { _, checked ->
                    val idx = holder.bindingAdapterPosition
                    if (idx in items.indices) {
                        items[idx] = items[idx].copy(enabled = checked)
                        save()
                    }
                }
                calendarFormatDelete.isVisible = item.isCustom
                calendarFormatDelete.setOnClickListener {
                    val idx = holder.bindingAdapterPosition
                    if (idx in items.indices && items[idx].isCustom) {
                        items.removeAt(idx)
                        notifyItemRemoved(idx)
                        save()
                    }
                }
                calendarFormatTextContainer.setOnClickListener {
                    val idx = holder.bindingAdapterPosition
                    if (idx in items.indices) {
                        showEditorDialog(items[idx]) { updated ->
                            addOrUpdate(updated)
                        }
                    }
                }
                calendarFormatDragHandle.contentDescription =
                    getString(R.string.date_candidate_drag_handle, item.label.ifBlank { item.pattern })
                ViewCompat.setAccessibilityDelegate(calendarFormatDragHandle, object : AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfoCompat,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        val currentPos = holder.bindingAdapterPosition
                        if (currentPos > 0) {
                            info.addAction(
                                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                    R.id.calendar_date_format_action_move_up,
                                    getString(R.string.date_candidate_move_up, item.label.ifBlank { item.pattern }),
                                ),
                            )
                        }
                        if (currentPos in 0 until items.lastIndex) {
                            info.addAction(
                                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                                    R.id.calendar_date_format_action_move_down,
                                    getString(R.string.date_candidate_move_down, item.label.ifBlank { item.pattern }),
                                ),
                            )
                        }
                    }

                    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                        val from = holder.bindingAdapterPosition
                        return when (action) {
                            R.id.calendar_date_format_action_move_up -> move(from, from - 1)
                            R.id.calendar_date_format_action_move_down -> move(from, from + 1)
                            else -> super.performAccessibilityAction(host, action, args)
                        }
                    }
                })
                calendarFormatDragHandle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        touchHelper?.startDrag(holder)
                        true
                    } else {
                        false
                    }
                }
            }
        }

        fun move(from: Int, to: Int): Boolean {
            if (from !in items.indices || to !in items.indices || from == to) return false
            items.add(to, items.removeAt(from))
            notifyItemMoved(from, to)
            val first = minOf(from, to)
            notifyItemRangeChanged(first, maxOf(from, to) - first + 1)
            save()
            return true
        }

        fun addOrUpdate(item: CalendarDateFormatItem) {
            val existingIdx = items.indexOfFirst { it.id == item.id }
            if (existingIdx >= 0) {
                items[existingIdx] = item
                notifyItemChanged(existingIdx)
            } else {
                items.add(0, item)
                notifyItemInserted(0)
                binding?.calendarFormatList?.scrollToPosition(0)
            }
            save()
        }

        @SuppressLint("NotifyDataSetChanged")
        fun replace(config: CalendarDateFormatConfig) {
            items.clear()
            items.addAll(config.normalized().items)
            notifyDataSetChanged()
        }

        private fun save() {
            AppPreference.calendar_date_format_config = CalendarDateFormatConfig(items.toList())
        }
    }

    private class FormatHolder(val row: ListItemCalendarDateFormatBinding) :
        RecyclerView.ViewHolder(row.root)
}
