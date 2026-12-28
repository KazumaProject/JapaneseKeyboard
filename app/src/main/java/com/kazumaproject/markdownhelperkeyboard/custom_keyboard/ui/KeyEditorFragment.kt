package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui

import com.kazumaproject.custom_keyboard.data.PopupKeyConfig
import com.kazumaproject.custom_keyboard.data.PopupKeyConfigCodec
import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.kazumaproject.custom_keyboard.data.CircularFlickDirection
import com.kazumaproject.custom_keyboard.data.DoubleTapBinding
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyIconBuiltInDrawable
import com.kazumaproject.custom_keyboard.data.KeyIconRef
import com.kazumaproject.custom_keyboard.data.KeyIconResolver
import com.kazumaproject.custom_keyboard.data.KeyIconType
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyTextInputBehavior
import com.kazumaproject.custom_keyboard.data.QwertyKeyConfig
import com.kazumaproject.custom_keyboard.data.QwertyKeyLayer
import com.kazumaproject.custom_keyboard.data.QwertyKeyConfigCodec
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.SpecialKeyColorStyle
import com.kazumaproject.custom_keyboard.data.VoiceInputType
import com.kazumaproject.custom_keyboard.data.automaticDoubleTapPolicy
import com.kazumaproject.custom_keyboard.data.compatibleColumnSpan
import com.kazumaproject.custom_keyboard.data.compatibleRowSpan
import com.kazumaproject.custom_keyboard.data.effectiveLongPressAction
import com.kazumaproject.custom_keyboard.data.toCircularFlickMap
import com.kazumaproject.custom_keyboard.data.toCellSpanCeilFromGridUnits
import com.kazumaproject.custom_keyboard.data.usesFlexiblePlacement
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CircularFlickSlotActionMapper
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FlickDirectionMapper
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.TwoStepMappingItem
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.CircularFlickMappingAdapter
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.CircularFlickMappingItem
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.DisplayActionUi
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.FlickLongPressMappingItem
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.FlickMappingItem
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.SpecialFlickMappingItem
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyEditorBinding
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlin.math.max

private enum class OutputEditMode {
    NORMAL,
    TOGGLE,
    LONG_PRESS
}

private data class CustomKeyboardTargetOption(
    val label: String,
    val stableId: String,
    val isValid: Boolean
)

@AndroidEntryPoint
class KeyEditorFragment : Fragment(R.layout.fragment_key_editor) {

    private companion object {
        const val STATE_EDITING_KEY = "editingKeyIdentifier"
        const val STATE_LONG_PRESS_ACTION = "longPressAction"
        const val STATE_KEY_TYPE = "editingKeyType"
        const val STATE_MIXED_FLICK = "mixedFlickDraft"
        const val STATE_SINGLE_VOICE_INPUT_TYPE = "singleVoiceInputType"
        const val STATE_DOUBLE_TAP_VOICE_INPUT_TYPE = "doubleTapVoiceInputType"
    }

    @Inject
    lateinit var keyboardRepository: KeyboardRepository

    @Inject
    lateinit var appPreference: AppPreference

    private val viewModel by lazy { findNavController().keyboardEditorViewModel(requireActivity()) }

    private var _binding: FragmentKeyEditorBinding? = null
    private val binding get() = _binding!!

    private var freeFlickDraft: PopupKeyConfig? = null
    private var restoredInputStyleId: Int? = null
    private var currentKeyData: KeyData? = null
    private var qwertyDraftInitialized = false
    private var editingKeyIdentifier: String? = null
    private var restoredEditingKeyIdentifier: String? = null
    private var savedQwertyDraft: QwertyKeyConfig? = null

    private var currentFlickItems = mutableListOf<FlickMappingItem>()
    private var currentToggleFlickItems = mutableListOf<FlickMappingItem>()
    private var currentLongPressFlickItems = mutableListOf<FlickMappingItem>()
    private var currentTwoStepItems = mutableListOf<TwoStepMappingItem>()
    private var currentTwoStepLongPressItems = mutableListOf<TwoStepMappingItem>()
    private var currentFlickLongPressItems = mutableListOf<FlickLongPressMappingItem>()
    private var currentFlickLongPressHoldItems = mutableListOf<FlickLongPressMappingItem>()
    private var currentSpecialFlickItems = mutableListOf<SpecialFlickMappingItem>()
    private var mixedFlickDraft: MixedFlickEditorState? = null
    private var updatingMixedFlickSlotType = false
    private var currentCircularFlickMaps = mutableListOf<MutableList<CircularFlickMappingItem>>()
    private var currentCircularMapIndex = 0
    private var outputEditMode: OutputEditMode = OutputEditMode.NORMAL
    private var selectedTextInputBehavior = KeyTextInputBehavior.NORMAL
    private var isUpdatingCharEditText = false

    // 現在選択中のセルモード
    private var currentCellMode: CellMode? = null

    private lateinit var keyActionOptions: List<SpecialKeyActionOption>
    private lateinit var specialFlickActionOptions: List<SpecialKeyActionOption>
    private var _customKeyboardTargetAdapter: ArrayAdapter<String>? = null
    private var _mixedFlickTargetAdapter: ArrayAdapter<String>? = null
    private var _doubleTapTargetAdapter: ArrayAdapter<String>? = null
    private var _longPressTargetAdapter: ArrayAdapter<String>? = null
    private var _voiceInputTypeAdapter: ArrayAdapter<String>? = null
    private var _mixedFlickVoiceInputTypeAdapter: ArrayAdapter<String>? = null
    private var _doubleTapVoiceInputTypeAdapter: ArrayAdapter<String>? = null
    private var _longPressVoiceInputTypeAdapter: ArrayAdapter<String>? = null
    private var _circularFlickAdapter: CircularFlickMappingAdapter? = null
    private var _circularMapAdapter: ArrayAdapter<String>? = null
    private val customKeyboardTargetAdapter get() = _customKeyboardTargetAdapter!!
    private val mixedFlickTargetAdapter get() = _mixedFlickTargetAdapter!!
    private val doubleTapTargetAdapter get() = _doubleTapTargetAdapter!!
    private val longPressTargetAdapter get() = _longPressTargetAdapter!!
    private val voiceInputTypeAdapter get() = _voiceInputTypeAdapter!!
    private val mixedFlickVoiceInputTypeAdapter get() = _mixedFlickVoiceInputTypeAdapter!!
    private val doubleTapVoiceInputTypeAdapter get() = _doubleTapVoiceInputTypeAdapter!!
    private val longPressVoiceInputTypeAdapter get() = _longPressVoiceInputTypeAdapter!!
    private val circularFlickAdapter get() = _circularFlickAdapter!!
    private val circularMapAdapter get() = _circularMapAdapter!!
    private val voiceInputTypes = VoiceInputType.entries

    // NEW: UI-friendly display actions (avoids depending on unknown internal display type)
    private lateinit var displayActions: List<DisplayActionUi>
    private lateinit var specialFlickDisplayActions: List<DisplayActionUi>
    private var customKeyboardTargets: List<CustomKeyboardLayout> = emptyList()
    private var customKeyboardTargetOptions: List<CustomKeyboardTargetOption> = emptyList()
    private var selectedTargetCustomKeyboardStableId: String? = null
    private var selectedDoubleTapTargetStableId: String? = null
    private var selectedSingleVoiceInputType: VoiceInputType = VoiceInputType.AUTO
    private var selectedDoubleTapVoiceInputType: VoiceInputType = VoiceInputType.AUTO
    private var longPressAction: KeyAction? = null
    private val isEditingSpecialKey: Boolean
        get() = _binding?.keyTypeChipGroup?.checkedChipId == R.id.chip_special
    private val selectedLongPressAction: KeyAction?
        get() = longPressAction.takeIf { isEditingSpecialKey }
    private var selectedIconRef: KeyIconRef? = null
    private var originalIconRef: KeyIconRef? = null
    private val pendingUserIconPaths = mutableSetOf<String>()
    private var didSaveKey = false

    private var currentColSpan: Int = 1
    private var currentRowSpan: Int = 1
    private var maxColSpan: Int = 1
    private var maxRowSpan: Int = 1
    private var isFlexibleSizeEditing: Boolean = false
    private var currentColumnSpanUnits: Int = 2
    private var currentRowSpanUnits: Int = 2
    private var maxColumnSpanUnits: Int = 2
    private var maxRowSpanUnits: Int = 2

    private val flickLongPressDirections: List<TfbiFlickDirection> = listOf(
        TfbiFlickDirection.TAP,
        TfbiFlickDirection.UP_LEFT,
        TfbiFlickDirection.UP,
        TfbiFlickDirection.UP_RIGHT,
        TfbiFlickDirection.LEFT,
        TfbiFlickDirection.RIGHT,
        TfbiFlickDirection.DOWN_LEFT,
        TfbiFlickDirection.DOWN,
        TfbiFlickDirection.DOWN_RIGHT
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentKeyEditorBinding.bind(view)

        binding.buttonDone.isEnabled = false
        restoredEditingKeyIdentifier = savedInstanceState?.getString(STATE_EDITING_KEY)
        savedQwertyDraft = QwertyKeyConfigCodec.decode(savedInstanceState?.getString("qwertyDraft"), requireOutput = false)
        binding.qwertyKeyEditor.onChanged = { updateDoneButtonState() }
        freeFlickDraft = PopupKeyConfigCodec.decode(savedInstanceState?.getString("freeFlickDraft")) ?: freeFlickDraft
        restoredInputStyleId = savedInstanceState?.getInt("freeFlickInputStyle")?.takeIf { it != View.NO_ID }
        childFragmentManager.setFragmentResultListener(CustomFreeFlickEditorDialog.RESULT, viewLifecycleOwner) { _, result ->
            freeFlickDraft = PopupKeyConfigCodec.decode(result.getString(CustomFreeFlickEditorDialog.ARG_CONFIG))
            updateDoneButtonState()
        }
        binding.editFreeFlickMap.setOnClickListener {
            val config = ensureFreeFlickDraft() ?: return@setOnClickListener
            CustomFreeFlickEditorDialog.create(PopupKeyConfigCodec.encode(config), binding.keyLabelEdittext.text.toString()).show(childFragmentManager, "freeFlickEditor")
        }
        setupToolbarAndMenu()
        setupGridEditor()
        setupUIListeners()
        setupInitialState(savedInstanceState)
    }

    private fun setupGridEditor() {
        // Convert KeyActionMapper display actions into stable UI list
        val raw = KeyActionMapper.getDisplayActions(requireContext())
        displayActions = raw.map { DisplayActionUi(it.displayName, it.action, it.iconResId) }
        specialFlickDisplayActions = displayActions

        keyActionOptions = groupedSpecialKeyActionOptions(displayActions) {
            getString(it.titleResId)
        }
        specialFlickActionOptions = listOf(SpecialKeyActionOption("")) + keyActionOptions
        binding.keyActionSpinner.setAdapter(
            SpecialKeyActionDropdownAdapter(requireContext(), keyActionOptions)
        )

        binding.doubleTapActionSpinner.setAdapter(
            SpecialKeyActionDropdownAdapter(
                requireContext(),
                listOf(SpecialKeyActionOption(getString(R.string.double_tap_disabled))) + keyActionOptions
            )
        )
        binding.doubleTapActionSpinner.setText(
            getString(R.string.double_tap_disabled),
            false
        )

        val longPressActionOptions =
            listOf(SpecialKeyActionOption(getString(R.string.custom_key_long_press_disabled))) + keyActionOptions
        val longPressActionAdapter = SpecialKeyActionDropdownAdapter(requireContext(), longPressActionOptions)
        binding.longPressActionSpinner.setAdapter(longPressActionAdapter)
        binding.longPressActionSpinner.setOnItemClickListener { _, _, position, _ ->
            val option = longPressActionAdapter.optionAt(position)
                ?.takeUnless { it.isHeader }
                ?: return@setOnItemClickListener
            val selectedAction = option.action?.action
            updateLongPressAction(
                when (selectedAction) {
                    is KeyAction.MoveToCustomKeyboard -> longPressAction as? KeyAction.MoveToCustomKeyboard
                        ?: KeyAction.MoveToCustomKeyboard(customKeyboardTargets.firstOrNull()?.stableId.orEmpty())
                    is KeyAction.VoiceInput -> longPressAction as? KeyAction.VoiceInput
                        ?: KeyAction.VoiceInput()
                    else -> selectedAction
                }
            )
        }

        // 特殊フリック用アクションスピナー（セル選択後に表示）
        val specialFlickActionAdapter =
            SpecialKeyActionDropdownAdapter(requireContext(), specialFlickActionOptions)
        binding.specialFlickMappingsRecyclerView.setAdapter(specialFlickActionAdapter)

        _customKeyboardTargetAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            mutableListOf<String>()
        )
        binding.customKeyboardTargetSpinner.setAdapter(customKeyboardTargetAdapter)
        _mixedFlickTargetAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            mutableListOf<String>()
        )
        binding.mixedFlickTargetSpinner.setAdapter(mixedFlickTargetAdapter)
        _doubleTapTargetAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            mutableListOf<String>()
        )
        binding.doubleTapTargetSpinner.setAdapter(doubleTapTargetAdapter)
        _longPressTargetAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            mutableListOf<String>()
        )
        binding.longPressTargetSpinner.setAdapter(longPressTargetAdapter)
        binding.longPressTargetSpinner.setOnItemClickListener { _, _, position, _ ->
            customKeyboardTargetOptions.getOrNull(position)
                ?.takeIf { it.isValid }
                ?.let { target ->
                    updateLongPressAction(KeyAction.MoveToCustomKeyboard(target.stableId))
                }
        }
        val voiceInputTypeLabels = voiceInputTypes.map(::voiceInputTypeLabel)
        _voiceInputTypeAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            voiceInputTypeLabels
        )
        binding.voiceInputTypeSpinner.setAdapter(voiceInputTypeAdapter)
        binding.voiceInputTypeSpinner.setText(voiceInputTypeLabel(VoiceInputType.AUTO), false)
        _mixedFlickVoiceInputTypeAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            voiceInputTypeLabels
        )
        binding.mixedFlickVoiceInputTypeSpinner.setAdapter(mixedFlickVoiceInputTypeAdapter)
        _doubleTapVoiceInputTypeAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            voiceInputTypeLabels
        )
        binding.doubleTapVoiceInputTypeSpinner.setAdapter(doubleTapVoiceInputTypeAdapter)
        binding.doubleTapVoiceInputTypeSpinner.setText(voiceInputTypeLabel(VoiceInputType.AUTO), false)
        _longPressVoiceInputTypeAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            voiceInputTypeLabels
        )
        binding.longPressVoiceInputTypeSpinner.setAdapter(longPressVoiceInputTypeAdapter)
        binding.longPressVoiceInputTypeSpinner.setText(voiceInputTypeLabel(VoiceInputType.AUTO), false)
        binding.longPressVoiceInputTypeSpinner.setOnItemClickListener { _, _, position, _ ->
            voiceInputTypes.getOrNull(position)?.let { type ->
                updateLongPressAction(KeyAction.VoiceInput(type))
            }
        }

        _circularFlickAdapter = CircularFlickMappingAdapter { updated ->
            val currentMap = currentCircularFlickMaps.getOrNull(currentCircularMapIndex)
                ?: return@CircularFlickMappingAdapter
            val idx = currentMap.indexOfFirst { it.direction == updated.direction }
            if (idx != -1) {
                currentMap[idx] = updated
                updateDoneButtonState()
            }
        }
        binding.circularFlickMappingsRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = circularFlickAdapter
        }
        _circularMapAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            mutableListOf<String>()
        )
        binding.spinnerCircularMap.adapter = circularMapAdapter

        // グリッドのセル選択コールバック
        binding.flickGridEditorView.onCellSelected = { mode ->
            currentCellMode = mode
            showEditorForMode(mode)
        }

        // 文字入力欄の変更コールバック
        binding.textCharEdittext.doAfterTextChanged { editable ->
            if (isUpdatingCharEditText) return@doAfterTextChanged
            val mode = currentCellMode ?: return@doAfterTextChanged
            val text = editable?.toString() ?: ""
            when (mode) {
                is CellMode.Petal -> {
                    val items = currentPetalItems()
                    val idx = items.indexOfFirst { it.direction == mode.direction }
                    if (idx != -1) items[idx] = items[idx].copy(output = text)
                    binding.flickGridEditorView.updateCellLabel(mode, text)
                    updateDoneButtonState()
                }
                is CellMode.TwoStepFirst -> {
                    val items = currentTwoStepItemsForOutputMode()
                    updateTwoStepOutput(items, mode.first, mode.first, text)
                    binding.flickGridEditorView.refreshTwoStepLabels(items.toList())
                    updateDoneButtonState()
                }
                is CellMode.TwoStepSecond -> {
                    val items = currentTwoStepItemsForOutputMode()
                    updateTwoStepOutput(items, mode.first, mode.second, text)
                    binding.flickGridEditorView.refreshTwoStepLabels(items.toList())
                    updateDoneButtonState()
                }
                is CellMode.FlickLongPress -> {
                    val items = currentFlickLongPressItemsForOutputMode()
                    updateFlickLongPressOutput(items, mode.direction, text)
                    binding.flickGridEditorView.updateCellLabel(mode, text)
                    updateDoneButtonState()
                }
                is CellMode.SpecialFlick -> {
                    if (isEditingMixedFlick() && mixedFlickDraft?.slots?.get(mode.direction) is MixedFlickSlot.Text) {
                        setMixedFlickSlot(mode, MixedFlickSlot.Text(text))
                    }
                }
            }
        }

        // 特殊フリック用アクション選択コールバック
        binding.specialFlickMappingsRecyclerView.setOnItemClickListener { _, _, idx, _ ->
            val mode = currentCellMode as? CellMode.SpecialFlick ?: return@setOnItemClickListener
            val option = specialFlickActionAdapter.optionAt(idx)
                ?.takeUnless { it.isHeader }
                ?: return@setOnItemClickListener
            if (isEditingMixedFlick()) {
                val currentSlot = selectedMixedActionSlot()
                val action = resolveSpecialFlickSelectedAction(
                    selectedAction = option.action?.action,
                    currentAction = currentSlot?.action,
                    selectedTargetStableId = null,
                    validTargetStableIds = validTargetStableIds()
                )
                setMixedFlickSlot(
                    mode,
                    currentSlot?.takeIf { it.action == action } ?: MixedFlickSlot.Action(action)
                )
                showMixedFlickSlot(mode)
                return@setOnItemClickListener
            }
            val item = currentSpecialFlickItems.firstOrNull { it.direction == mode.direction }
            val selectedAction = option.action?.let {
                resolveSpecialFlickSelectedAction(
                    selectedAction = it.action,
                    currentAction = item?.action,
                    selectedTargetStableId = selectedTargetCustomKeyboardStableId,
                    validTargetStableIds = validTargetStableIds()
                )
            }
            val itemIdx = currentSpecialFlickItems.indexOfFirst { it.direction == mode.direction }
            if (itemIdx != -1) {
                currentSpecialFlickItems[itemIdx] = currentSpecialFlickItems[itemIdx].copy(action = selectedAction)
                val displayAction = selectedAction?.let { act -> displayActionForAction(act) }
                binding.flickGridEditorView.updateCellIcon(
                    mode,
                    selectedAction?.let(KeyActionMapper::iconResIdForAction) ?: displayAction?.iconResId,
                    displayAction?.displayName ?: "",
                    selectedAction
                )
                if (mode.direction == FlickDirection.TAP) {
                    refreshIconPreview()
                }
                updateCustomKeyboardTargetVisibility()
                updateVoiceInputTypeVisibility()
                updateDoneButtonState()
            }
        }
    }

    private fun setupUIListeners() {
        binding.buttonDone.setOnClickListener { onDone() }

        binding.keyTypeChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            updateLongPressControlsVisibility()
            val selectedChipId = checkedIds.firstOrNull()
            if (selectedChipId == null) {
                updateDoneButtonState()
            } else {
                showKeyTypeEditor(selectedChipId)
            }
        }

        binding.mixedFlickSlotTypeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingMixedFlickSlotType || !isEditingMixedFlick()) return@setOnCheckedStateChangeListener
            val mode = currentCellMode as? CellMode.SpecialFlick ?: return@setOnCheckedStateChangeListener
            val slot = when (checkedIds.firstOrNull()) {
                R.id.chip_mixed_text -> MixedFlickSlot.Text()
                R.id.chip_mixed_action -> MixedFlickSlot.Action()
                R.id.chip_mixed_unassigned -> MixedFlickSlot.Unassigned
                else -> return@setOnCheckedStateChangeListener
            }
            setMixedFlickSlot(mode, slot)
            showMixedFlickSlot(mode)
        }

        binding.mixedKeyLabelEdittext.doAfterTextChanged { text ->
            mixedFlickDraft?.label = text?.toString().orEmpty()
        }

        binding.mixedFlickTargetSpinner.setOnItemClickListener { _, _, position, _ ->
            if (!isEditingMixedFlick()) return@setOnItemClickListener
            val mode = currentCellMode as? CellMode.SpecialFlick ?: return@setOnItemClickListener
            val target = customKeyboardTargetOptions.getOrNull(position)
                ?.takeIf { it.isValid } ?: return@setOnItemClickListener
            val slot = selectedMixedActionSlot() ?: return@setOnItemClickListener
            setMixedFlickSlot(mode, slot.copy(action = KeyAction.MoveToCustomKeyboard(target.stableId)))
            showMixedFlickSlot(mode)
        }
        binding.mixedFlickVoiceInputTypeSpinner.setOnItemClickListener { _, _, position, _ ->
            val type = voiceInputTypes.getOrNull(position) ?: return@setOnItemClickListener
            val mode = currentCellMode as? CellMode.SpecialFlick ?: return@setOnItemClickListener
            if (isEditingMixedFlick()) {
                val slot = selectedMixedActionSlot() ?: return@setOnItemClickListener
                setMixedFlickSlot(mode, slot.copy(action = KeyAction.VoiceInput(type)))
                showMixedFlickSlot(mode)
            } else if (
                binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick
            ) {
                currentSpecialFlickItems = currentSpecialFlickItems
                    .withVoiceInputTypeForDirection(mode.direction, type)
                    .toMutableList()
                val updatedAction = currentSpecialFlickItems
                    .firstOrNull { it.direction == mode.direction }
                    ?.action
                if (updatedAction != null) {
                    val displayAction = displayActionForAction(updatedAction)
                    binding.flickGridEditorView.updateCellIcon(
                        mode,
                        KeyActionMapper.iconResIdForAction(updatedAction) ?: displayAction?.iconResId,
                        displayAction?.displayName.orEmpty(),
                        updatedAction
                    )
                }
                if (mode.direction == FlickDirection.TAP) {
                    refreshIconPreview()
                }
                updateDoneButtonState()
            }
        }

        // NEW: category change for special key
        binding.specialCategoryChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isEmpty() || binding.keyTypeChipGroup.checkedChipId != R.id.chip_special) {
                return@setOnCheckedStateChangeListener
            }
            handleSpecialCategoryUi()
            updateDoneButtonState()
        }

        binding.inputStyleChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isEmpty() || binding.keyTypeChipGroup.checkedChipId != R.id.chip_normal) {
                return@setOnCheckedStateChangeListener
            }
            val isPetal = checkedIds.first() == R.id.chip_petal_flick
            binding.chipToggleOutput.isEnabled = isPetal
            if (!isPetal && outputEditMode == OutputEditMode.TOGGLE) {
                binding.outputModeChipGroup.check(R.id.chip_normal_output)
            }
            handleInputStyleUi()
            updateDoneButtonState()
        }

        binding.spinnerCircularMap.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == currentCircularMapIndex) return
                currentCircularMapIndex = position
                refreshCircularEditor()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.btnCircularMapAdd.setOnClickListener {
            currentCircularFlickMaps.add(createDefaultCircularItems())
            currentCircularMapIndex = currentCircularFlickMaps.lastIndex
            refreshCircularMapSelector()
            refreshCircularEditor()
            updateDoneButtonState()
        }

        binding.btnCircularMapDuplicate.setOnClickListener {
            val source = currentCircularFlickMaps.getOrNull(currentCircularMapIndex)
                ?: createDefaultCircularItems()
            currentCircularFlickMaps.add(source.map { it.copy(id = java.util.UUID.randomUUID().toString()) }.toMutableList())
            currentCircularMapIndex = currentCircularFlickMaps.lastIndex
            refreshCircularMapSelector()
            refreshCircularEditor()
            updateDoneButtonState()
        }

        binding.btnCircularMapDelete.setOnClickListener {
            if (currentCircularFlickMaps.size <= 1) return@setOnClickListener
            currentCircularFlickMaps.removeAt(currentCircularMapIndex)
            currentCircularMapIndex = currentCircularMapIndex.coerceAtMost(currentCircularFlickMaps.lastIndex)
            refreshCircularMapSelector()
            refreshCircularEditor()
            updateDoneButtonState()
        }

        binding.outputModeChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isEmpty() || binding.keyTypeChipGroup.checkedChipId != R.id.chip_normal) {
                return@setOnCheckedStateChangeListener
            }
            outputEditMode = when (checkedIds.first()) {
                R.id.chip_toggle_output -> OutputEditMode.TOGGLE
                R.id.chip_long_press_output -> OutputEditMode.LONG_PRESS
                else -> OutputEditMode.NORMAL
            }
            when (outputEditMode) {
                OutputEditMode.NORMAL -> selectedTextInputBehavior = KeyTextInputBehavior.NORMAL
                OutputEditMode.TOGGLE -> selectedTextInputBehavior = KeyTextInputBehavior.TOGGLE
                OutputEditMode.LONG_PRESS -> Unit
            }
            handleInputStyleUi()
            updateDoneButtonState()
        }

        binding.keyLabelEdittext.doAfterTextChanged { text ->
            updateDoneButtonState()
            // ペタルフリックの中央セルラベルをリアルタイム更新
            if (binding.inputStyleChipGroup.checkedChipId == R.id.chip_petal_flick && outputEditMode == OutputEditMode.NORMAL) {
                val label = text?.toString() ?: ""
                val tapOutput = currentFlickItems.firstOrNull { it.direction == FlickDirection.TAP }?.output ?: ""
                binding.flickGridEditorView.updateCellLabel(
                    CellMode.Petal(FlickDirection.TAP),
                    label.ifEmpty { tapOutput }
                )
            }
        }

        binding.keyActionSpinner.doAfterTextChanged {
            updateCustomKeyboardTargetVisibility()
            updateVoiceInputTypeVisibility()
            refreshIconPreview()
            updateDoneButtonState()
        }
        binding.keyActionSpinner.setOnItemClickListener { _, _, position, _ ->
            val selectedOption =
                (binding.keyActionSpinner.adapter as? SpecialKeyActionDropdownAdapter)
                    ?.optionAt(position)
                    ?: keyActionOptions.getOrNull(position)
            if (
                selectedOption?.action?.action == KeyAction.ShiftKey &&
                selectedDoubleTapDisplayAction() == null
            ) {
                displayActionForAction(KeyAction.CapLockKey)?.let { capLock ->
                    binding.doubleTapActionSpinner.setText(capLock.displayName, false)
                    updateDoubleTapControlsVisibility()
                }
            }
        }

        binding.doubleTapActionSpinner.doAfterTextChanged {
            updateDoubleTapControlsVisibility()
            updateDoneButtonState()
        }

        binding.customKeyboardTargetSpinner.setOnItemClickListener { _, _, position, _ ->
            val option = customKeyboardTargetOptions.getOrNull(position)
            selectedTargetCustomKeyboardStableId = option
                ?.takeIf { it.isValid }
                ?.stableId
            val mode = currentCellMode as? CellMode.SpecialFlick
            val stableId = selectedTargetCustomKeyboardStableId
            if (
                binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick &&
                mode != null &&
                stableId != null
            ) {
                currentSpecialFlickItems = currentSpecialFlickItems
                    .withMoveToCustomKeyboardTargetForDirection(
                        direction = mode.direction,
                        stableId = stableId,
                        validTargetStableIds = validTargetStableIds()
                    )
                    .toMutableList()
                updateDoneButtonState()
            }
            updateDoneButtonState()
        }

        binding.doubleTapTargetSpinner.setOnItemClickListener { _, _, position, _ ->
            selectedDoubleTapTargetStableId = customKeyboardTargetOptions
                .getOrNull(position)
                ?.takeIf { it.isValid }
                ?.stableId
            updateDoneButtonState()
        }
        binding.voiceInputTypeSpinner.setOnItemClickListener { _, _, position, _ ->
            val type = voiceInputTypes.getOrNull(position) ?: return@setOnItemClickListener
            selectedSingleVoiceInputType = type
            refreshIconPreview()
            updateDoneButtonState()
        }
        binding.doubleTapVoiceInputTypeSpinner.setOnItemClickListener { _, _, position, _ ->
            selectedDoubleTapVoiceInputType = voiceInputTypes.getOrNull(position) ?: return@setOnItemClickListener
            updateDoneButtonState()
        }

        binding.buttonChooseBuiltinIcon.setOnClickListener {
            showBuiltInIconPicker()
        }
        binding.buttonChooseImageIcon.setOnClickListener {
            pickImageIcon.launch("image/*")
        }
        binding.buttonClearIconOverride.setOnClickListener {
            replaceSelectedIcon(null)
        }

        binding.btnColPlus.setOnClickListener {
            if (isFlexibleSizeEditing) {
                if (currentColumnSpanUnits < maxColumnSpanUnits) {
                    currentColumnSpanUnits++
                    updateSizeDisplay()
                }
            } else if (currentColSpan < maxColSpan) {
                currentColSpan++
                updateSizeDisplay()
            }
        }
        binding.btnColMinus.setOnClickListener {
            if (isFlexibleSizeEditing) {
                if (currentColumnSpanUnits > 1) {
                    currentColumnSpanUnits--
                    updateSizeDisplay()
                }
            } else if (currentColSpan > 1) {
                currentColSpan--
                updateSizeDisplay()
            }
        }
        binding.btnRowPlus.setOnClickListener {
            if (isFlexibleSizeEditing) {
                if (currentRowSpanUnits < maxRowSpanUnits) {
                    currentRowSpanUnits++
                    updateSizeDisplay()
                }
            } else if (currentRowSpan < maxRowSpan) {
                currentRowSpan++
                updateSizeDisplay()
            }
        }
        binding.btnRowMinus.setOnClickListener {
            if (isFlexibleSizeEditing) {
                if (currentRowSpanUnits > 1) {
                    currentRowSpanUnits--
                    updateSizeDisplay()
                }
            } else if (currentRowSpan > 1) {
                currentRowSpan--
                updateSizeDisplay()
            }
        }
    }

    private fun showKeyTypeEditor(chipId: Int) {
        val isNormal = chipId == R.id.chip_normal
        val isSpecial = chipId == R.id.chip_special
        val isMixed = chipId == R.id.chip_mixed
        binding.textSpecialCategoryTitle.isVisible = isSpecial
        binding.specialCategoryChipGroup.isVisible = isSpecial
        updateSpecialKeyColorStyleVisibility(isSpecial)

        binding.textInputStyleTitle.isVisible = isNormal
        binding.inputStyleChipGroup.isVisible = isNormal
        binding.textOutputModeTitle.isVisible = isNormal
        binding.outputModeChipGroup.isVisible = isNormal

        binding.mixedKeyLabelLayout.isVisible = isMixed
        binding.mixedFlickSlotTypeGroup.isVisible = isMixed
        binding.mixedFlickTargetLayout.isVisible = false
        binding.mixedFlickVoiceInputTypeLayout.isVisible = false
        binding.textCharEdittext.isSaveEnabled = !isMixed
        binding.specialFlickMappingsRecyclerView.isSaveEnabled = !isMixed

        binding.keyActionLayout.isVisible = false
        binding.customKeyboardTargetLayout.isVisible = false
        binding.voiceInputTypeLayout.isVisible = false
        binding.specialFlickEditorGroup.isVisible = false
        binding.circularFlickEditorGroup.isVisible = false
        binding.editFreeFlickMap.isVisible = false

        when (chipId) {
            R.id.chip_normal -> handleInputStyleUi()
            R.id.chip_special -> {
                if (binding.specialCategoryChipGroup.checkedChipId == View.NO_ID) {
                    binding.specialCategoryChipGroup.check(R.id.chip_special_single)
                }
                handleSpecialCategoryUi()
            }
            R.id.chip_mixed -> showMixedFlickEditor()
        }

        updateDoubleTapControlsVisibility()
        updateDoneButtonState()
    }

    private fun isEditingMixedFlick(): Boolean =
        binding.keyTypeChipGroup.checkedChipId == R.id.chip_mixed

    private fun showMixedFlickEditor() {
        val draft = mixedFlickDraft ?: return
        binding.qwertyKeyEditor.isVisible = false
        binding.keyLabelLayout.isVisible = false
        binding.flickGridEditorView.isVisible = true

        binding.mixedKeyLabelEdittext.setText(draft.label)
        binding.flickGridEditorView.setSpecialFlickContent(emptyList(), specialFlickDisplayActions)
        draft.slots.forEach { (direction, slot) ->
            updateMixedFlickCell(CellMode.SpecialFlick(direction), slot)
        }
        val mode = CellMode.SpecialFlick(draft.selectedDirection)
        binding.flickGridEditorView.setSelectedMode(mode)
        currentCellMode = mode
        showEditorForMode(mode)
    }

    private fun showMixedFlickSlot(mode: CellMode.SpecialFlick) {
        val draft = mixedFlickDraft ?: return
        draft.selectedDirection = mode.direction
        val slot = draft.slots[mode.direction] ?: MixedFlickSlot.Unassigned
        updatingMixedFlickSlotType = true
        binding.mixedFlickSlotTypeGroup.check(
            when (slot) {
                MixedFlickSlot.Unassigned -> R.id.chip_mixed_unassigned
                is MixedFlickSlot.Text -> R.id.chip_mixed_text
                is MixedFlickSlot.Action -> R.id.chip_mixed_action
            }
        )
        updatingMixedFlickSlotType = false

        binding.textCharInputLayout.isVisible = slot is MixedFlickSlot.Text
        binding.textCharInputLayout.hint = getString(R.string.two_step_output_label)
        binding.specialFlickEditorGroup.isVisible = slot is MixedFlickSlot.Action
        if (slot is MixedFlickSlot.Text) setCharEditorValue(slot.output)

        val action = (slot as? MixedFlickSlot.Action)?.action
        val actionLabel = action?.let(::displayActionForAction)?.displayName.orEmpty()
        binding.specialFlickMappingsRecyclerView.setText(actionLabel, false)

        val targetId = (action as? KeyAction.MoveToCustomKeyboard)?.stableId
        binding.mixedFlickTargetLayout.isVisible = targetId != null
        val targetLabel = targetId?.takeIf(String::isNotEmpty)?.let { id ->
            customKeyboardTargetOptions.firstOrNull { it.stableId == id }?.label
                ?: getString(R.string.deleted_custom_keyboard_target)
        }
        binding.mixedFlickTargetSpinner.setText(targetLabel.orEmpty(), false)
        val voiceType = (action as? KeyAction.VoiceInput)?.type
        binding.mixedFlickVoiceInputTypeLayout.isVisible = voiceType != null
        binding.mixedFlickVoiceInputTypeSpinner.setText(
            voiceType?.let(::voiceInputTypeLabel).orEmpty(),
            false
        )
        updateIconOverrideVisibility()
    }

    private fun selectedMixedActionSlot(): MixedFlickSlot.Action? {
        val mode = currentCellMode as? CellMode.SpecialFlick ?: return null
        return mixedFlickDraft?.slots?.get(mode.direction) as? MixedFlickSlot.Action
    }

    private fun setMixedFlickSlot(mode: CellMode.SpecialFlick, slot: MixedFlickSlot) {
        mixedFlickDraft?.slots?.set(mode.direction, slot)
        updateMixedFlickCell(mode, slot)
        updateDoneButtonState()
    }

    private fun updateMixedFlickCell(mode: CellMode.SpecialFlick, slot: MixedFlickSlot) {
        val actionSlot = slot as? MixedFlickSlot.Action
        val displayAction = actionSlot?.action?.let(::displayActionForAction)
        val overrideResId = KeyIconBuiltInDrawable.resolve(actionSlot?.iconResourceName)
        val label = (slot as? MixedFlickSlot.Text)?.output ?: displayAction?.displayName.orEmpty()
        binding.flickGridEditorView.updateCellIcon(
            mode,
            overrideResId ?: actionSlot?.action?.let(KeyActionMapper::iconResIdForAction) ?: displayAction?.iconResId,
            label
        )
    }

    private fun handleSpecialCategoryUi() {
        binding.qwertyKeyEditor.isVisible = false
        val isFlick = binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick

        binding.keyLabelLayout.isVisible = false
        binding.keyActionLayout.isVisible = !isFlick
        binding.customKeyboardTargetLayout.isVisible = false
        binding.voiceInputTypeLayout.isVisible = false
        binding.mixedFlickVoiceInputTypeLayout.isVisible = false
        binding.flickGridEditorView.isVisible = isFlick
        binding.specialFlickEditorGroup.isVisible = false
        binding.textSelectedDirection.isVisible = false
        binding.textCharInputLayout.isVisible = false
        currentCellMode = null
        updateIconOverrideVisibility()

        if (isFlick) {
            if (currentSpecialFlickItems.isEmpty()) {
                currentSpecialFlickItems = specialFlickDirections
                    .map { dir -> SpecialFlickMappingItem(direction = dir, action = null) }
                    .toMutableList()
            }
            binding.flickGridEditorView.setSpecialFlickContent(
                currentSpecialFlickItems.toList(),
                specialFlickDisplayActions
            )
            refreshIconPreview()
            binding.flickGridEditorView.selectInitialCell()
        } else {
            updateCustomKeyboardTargetVisibility()
            updateVoiceInputTypeVisibility()
        }
    }

    private fun ensureFreeFlickDraft(): PopupKeyConfig? {
        val key = currentKeyData ?: return null
        if (freeFlickDraft == null) {
            val tap = currentFlickItems.firstOrNull { it.direction == FlickDirection.TAP }?.output
                ?.takeIf { it.isNotEmpty() } ?: textOutputFromAction(key.action).ifEmpty { key.label }
            freeFlickDraft = key.popupMapConfig ?: PopupKeyConfigCodec.create(key.keyId ?: return null, tap)
        }
        return freeFlickDraft
    }

    private fun handleInputStyleUi() {
        val selectedStyle = binding.inputStyleChipGroup.checkedChipId
        val isFreeFlick = selectedStyle == R.id.chip_free_flick
        binding.editFreeFlickMap.isVisible = isFreeFlick
        if (isFreeFlick) {
            ensureFreeFlickDraft()
            binding.qwertyKeyEditor.isVisible = false
            binding.keyLabelLayout.isVisible = true
            binding.flickGridEditorView.isVisible = false
            binding.circularFlickEditorGroup.isVisible = false
            binding.specialFlickEditorGroup.isVisible = false
            binding.textSelectedDirection.isVisible = false
            binding.textCharInputLayout.isVisible = false
            binding.textOutputModeTitle.isVisible = false
            binding.outputModeChipGroup.isVisible = false
            binding.customKeyboardTargetLayout.isVisible = false
            binding.voiceInputTypeLayout.isVisible = false
            binding.mixedFlickVoiceInputTypeLayout.isVisible = false
            currentCellMode = null
            updateIconOverrideVisibility()
            return
        }
        val isQwerty = selectedStyle == R.id.chip_qwerty
        binding.qwertyKeyEditor.isVisible = isQwerty
        if (isQwerty) {
            binding.keyLabelLayout.isVisible = false
            binding.flickGridEditorView.isVisible = false
            binding.circularFlickEditorGroup.isVisible = false
            binding.specialFlickEditorGroup.isVisible = false
            binding.textSelectedDirection.isVisible = false
            binding.textCharInputLayout.isVisible = false
            binding.textOutputModeTitle.isVisible = false
            binding.outputModeChipGroup.isVisible = false
            binding.customKeyboardTargetLayout.isVisible = false
            binding.voiceInputTypeLayout.isVisible = false
            binding.mixedFlickVoiceInputTypeLayout.isVisible = false
            currentCellMode = null
            if (!qwertyDraftInitialized) {
                qwertyDraftInitialized = true
                val key = currentKeyData
                binding.qwertyKeyEditor.setConfig(savedQwertyDraft ?: key?.qwertyConfig ?: QwertyKeyConfig(
                    QwertyKeyLayer(output = textOutputFromAction(key?.action)
                        .ifEmpty { key?.label.orEmpty() }, label = key?.label.orEmpty())
                ))
            }
            updateIconOverrideVisibility()
            return
        }

        val isTwoStep = selectedStyle == R.id.chip_two_step_flick
        val isCircular = selectedStyle == R.id.chip_circular_flick
        val isFlickLongPress = selectedStyle == R.id.chip_flick_long_press
        binding.chipToggleOutput.isEnabled = selectedStyle == R.id.chip_petal_flick

        if (binding.outputModeChipGroup.checkedChipId == View.NO_ID) {
            binding.outputModeChipGroup.check(R.id.chip_normal_output)
        }

        binding.textOutputModeTitle.isVisible = true
        binding.outputModeChipGroup.isVisible = true
        binding.keyLabelLayout.isVisible = true
        binding.customKeyboardTargetLayout.isVisible = false
        binding.voiceInputTypeLayout.isVisible = false
        binding.mixedFlickVoiceInputTypeLayout.isVisible = false
        binding.flickGridEditorView.isVisible = true
        binding.circularFlickEditorGroup.isVisible = false
        binding.textSelectedDirection.isVisible = false
        binding.textCharInputLayout.isVisible = false
        binding.specialFlickEditorGroup.isVisible = false
        updateIconOverrideVisibility()
        currentCellMode = null

        if (isCircular) {
            binding.flickGridEditorView.isVisible = false
            binding.textSelectedDirection.isVisible = false
            binding.textCharInputLayout.isVisible = false
            binding.circularFlickEditorGroup.isVisible = true
            if (currentCircularFlickMaps.isEmpty()) {
                currentCircularFlickMaps.add(createDefaultCircularItems())
            }
            refreshCircularMapSelector()
            refreshCircularEditor()
        } else if (isFlickLongPress) {
            if (currentFlickLongPressItems.isEmpty()) {
                currentFlickLongPressItems = createDefaultFlickLongPressItems(
                    initialFlickLongPressNormalOutputs()
                )
            }
            if (currentFlickLongPressHoldItems.isEmpty()) {
                currentFlickLongPressHoldItems = createDefaultFlickLongPressItems()
            }
            binding.flickGridEditorView.setFlickLongPressContent(
                currentFlickLongPressItemsForOutputMode().toList()
            )
        } else if (!isTwoStep) {
            if (currentFlickItems.isEmpty()) {
                currentFlickItems = FlickDirectionMapper.allowedDirections.map { direction ->
                    FlickMappingItem(direction = direction, output = "")
                }.toMutableList()
            }
            if (currentLongPressFlickItems.isEmpty()) {
                currentLongPressFlickItems = FlickDirectionMapper.allowedDirections.map { direction ->
                    FlickMappingItem(direction = direction, output = "")
                }.toMutableList()
            }
            if (currentToggleFlickItems.isEmpty()) {
                currentToggleFlickItems = FlickDirectionMapper.allowedDirections.map { direction ->
                    FlickMappingItem(direction = direction, output = "")
                }.toMutableList()
            }
            val keyLabel = binding.keyLabelEdittext.text.toString()
            val centerLabel = if (outputEditMode == OutputEditMode.NORMAL) keyLabel else ""
            binding.flickGridEditorView.setPetalContent(
                currentPetalItems().toList(),
                displayActions,
                centerLabel
            )
        } else {
            if (currentTwoStepItems.isEmpty()) {
                currentTwoStepItems = createDefaultTwoStepItems()
            }
            if (currentTwoStepLongPressItems.isEmpty()) {
                currentTwoStepLongPressItems = createDefaultTwoStepItems()
            }
            binding.flickGridEditorView.setTwoStepContent(
                currentTwoStepItemsForOutputMode().toList(),
                displayActions
            )
        }

        if (!isCircular) {
            binding.flickGridEditorView.selectInitialCell()
        }
    }

    private fun createDefaultCircularItems(
        source: Map<CircularFlickDirection, FlickAction> = emptyMap()
    ): MutableList<CircularFlickMappingItem> {
        val directions = listOf(CircularFlickDirection.TAP) +
            CircularFlickDirection.slots(appPreference.circularFlickDirectionCount)
        return directions.map { direction ->
            val (actionType, output) = CircularFlickSlotActionMapper.fromFlickAction(
                direction = direction,
                action = source[direction]
            )
            CircularFlickMappingItem(
                direction = direction,
                actionType = actionType,
                output = output
            )
        }.toMutableList()
    }

    private fun refreshCircularMapSelector() {
        circularMapAdapter.clear()
        circularMapAdapter.addAll(currentCircularFlickMaps.indices.map { "Map ${it + 1}" })
        circularMapAdapter.notifyDataSetChanged()
        if (currentCircularFlickMaps.isNotEmpty()) {
            binding.spinnerCircularMap.setSelection(currentCircularMapIndex, false)
        }
        binding.btnCircularMapDelete.isEnabled = currentCircularFlickMaps.size > 1
    }

    private fun refreshCircularEditor() {
        val currentItems = currentCircularFlickMaps
            .getOrNull(currentCircularMapIndex)
            ?: createDefaultCircularItems().also { currentCircularFlickMaps.add(it) }

        val visibleDirections = (listOf(CircularFlickDirection.TAP) +
            CircularFlickDirection.slots(appPreference.circularFlickDirectionCount)).toSet()
        val normalizedItems = currentItems
            .filter { visibleDirections.contains(it.direction) }
        circularFlickAdapter.submitList(normalizedItems)
    }

    /**
     * セル選択時に入力欄を表示し、現在の値をセットする
     */
    private fun showEditorForMode(mode: CellMode) {
        val directionLabel = when (mode) {
            is CellMode.Petal -> FlickDirectionMapper.toDisplayName(mode.direction, requireContext())
            is CellMode.SpecialFlick -> FlickDirectionMapper.toDisplayName(mode.direction, requireContext())
            is CellMode.TwoStepFirst -> FlickDirectionMapper.toDisplayName(mode.first, requireContext())
            is CellMode.TwoStepSecond -> "${FlickDirectionMapper.toDisplayName(mode.first, requireContext())} → ${
                FlickDirectionMapper.toDisplayName(mode.second, requireContext())
            }"
            is CellMode.FlickLongPress -> tfbiToDisplayName(mode.direction)
        }

        binding.textSelectedDirection.text = if (isLongPressOutputMode() && mode !is CellMode.SpecialFlick) {
            "長押し: $directionLabel"
        } else {
            getString(R.string.direction_action_label, directionLabel)
        }
        binding.textSelectedDirection.isVisible = true

        when (mode) {
            is CellMode.Petal -> {
                val value = currentPetalItems().firstOrNull { it.direction == mode.direction }?.output ?: ""
                binding.textCharInputLayout.hint = if (isLongPressOutputMode()) {
                    "長押し時の出力"
                } else if (outputEditMode == OutputEditMode.TOGGLE) {
                    "トグル時の1文字"
                } else {
                    getString(R.string.two_step_output_label)
                }
                binding.textCharInputLayout.isVisible = true
                binding.specialFlickEditorGroup.isVisible = false
                setCharEditorValue(value)
            }
            is CellMode.TwoStepFirst -> {
                val value = currentTwoStepItemsForOutputMode().firstOrNull {
                    it.first == mode.first && it.second == mode.first
                }?.output ?: ""
                binding.textCharInputLayout.hint = if (isLongPressOutputMode()) {
                    "長押し時の出力"
                } else {
                    getString(R.string.two_step_output_label)
                }
                binding.textCharInputLayout.isVisible = true
                binding.specialFlickEditorGroup.isVisible = false
                setCharEditorValue(value)
            }
            is CellMode.TwoStepSecond -> {
                val value = currentTwoStepItemsForOutputMode().firstOrNull {
                    it.first == mode.first && it.second == mode.second
                }?.output ?: ""
                binding.textCharInputLayout.hint = if (isLongPressOutputMode()) {
                    "長押し時の出力"
                } else {
                    getString(R.string.two_step_output_label)
                }
                binding.textCharInputLayout.isVisible = true
                binding.specialFlickEditorGroup.isVisible = false
                setCharEditorValue(value)
            }
            is CellMode.FlickLongPress -> {
                val value = currentFlickLongPressItemsForOutputMode()
                    .firstOrNull { it.direction == mode.direction }
                    ?.output
                    .orEmpty()
                binding.textCharInputLayout.hint = if (isLongPressOutputMode()) {
                    "フリック後に長押しした時の出力"
                } else {
                    getString(R.string.two_step_output_label)
                }
                binding.textCharInputLayout.isVisible = true
                binding.specialFlickEditorGroup.isVisible = false
                setCharEditorValue(value)
            }
            is CellMode.SpecialFlick -> {
                if (isEditingMixedFlick()) {
                    showMixedFlickSlot(mode)
                    return
                }
                val currentAction = currentSpecialFlickItems
                    .firstOrNull { it.direction == mode.direction }?.action
                val currentName = currentAction?.let { act ->
                    specialFlickDisplayActions.displayActionFor(act)?.displayName
                }.orEmpty()
                binding.textCharInputLayout.isVisible = false
                binding.specialFlickEditorGroup.isVisible = true
                binding.specialFlickMappingsRecyclerView.setText(currentName, false)
                updateCustomKeyboardTargetVisibility()
                updateVoiceInputTypeVisibility()
            }
        }
    }

    private fun isLongPressOutputMode(): Boolean =
        outputEditMode == OutputEditMode.LONG_PRESS &&
                binding.outputModeChipGroup.checkedChipId == R.id.chip_long_press_output

    private fun currentPetalItems(): MutableList<FlickMappingItem> =
        when (outputEditMode) {
            OutputEditMode.NORMAL -> currentFlickItems
            OutputEditMode.TOGGLE -> currentToggleFlickItems
            OutputEditMode.LONG_PRESS -> currentLongPressFlickItems
        }

    private fun currentTwoStepItemsForOutputMode(): MutableList<TwoStepMappingItem> =
        if (isLongPressOutputMode()) currentTwoStepLongPressItems else currentTwoStepItems

    private fun currentFlickLongPressItemsForOutputMode(): MutableList<FlickLongPressMappingItem> =
        if (isLongPressOutputMode()) currentFlickLongPressHoldItems else currentFlickLongPressItems

    private fun updateTwoStepOutput(
        items: MutableList<TwoStepMappingItem>,
        first: TfbiFlickDirection,
        second: TfbiFlickDirection,
        output: String
    ) {
        val idx = items.indexOfFirst { it.first == first && it.second == second }
        if (idx != -1) {
            items[idx] = items[idx].copy(output = output)
        }
    }

    private fun updateFlickLongPressOutput(
        items: MutableList<FlickLongPressMappingItem>,
        direction: TfbiFlickDirection,
        output: String
    ) {
        val idx = items.indexOfFirst { it.direction == direction }
        if (idx != -1) {
            items[idx] = items[idx].copy(output = output)
        }
    }

    private fun setCharEditorValue(value: String) {
        val editText = binding.textCharEdittext
        if (editText.text.toString() == value) return

        isUpdatingCharEditText = true
        editText.setText(value)
        editText.setSelection(value.length)
        isUpdatingCharEditText = false
    }

    private fun textOutputFromAction(action: KeyAction?): String {
        return when (action) {
            is KeyAction.Text -> action.text
            is KeyAction.InputText -> action.text
            else -> ""
        }
    }

    private fun tfbiToDisplayName(dir: TfbiFlickDirection): String =
        FlickDirectionMapper.toDisplayName(dir, requireContext())

    private fun updateSizeDisplay() {
        if (isFlexibleSizeEditing) {
            binding.textColSpan.text = formatGridUnitsAsCells(currentColumnSpanUnits)
            binding.textRowSpan.text = formatGridUnitsAsCells(currentRowSpanUnits)

            binding.btnColPlus.isEnabled = currentColumnSpanUnits < maxColumnSpanUnits
            binding.btnColMinus.isEnabled = currentColumnSpanUnits > 1
            binding.btnRowPlus.isEnabled = currentRowSpanUnits < maxRowSpanUnits
            binding.btnRowMinus.isEnabled = currentRowSpanUnits > 1
            return
        }

        binding.textColSpan.text = currentColSpan.toString()
        binding.textRowSpan.text = currentRowSpan.toString()

        binding.btnColPlus.isEnabled = currentColSpan < maxColSpan
        binding.btnColMinus.isEnabled = currentColSpan > 1
        binding.btnRowPlus.isEnabled = currentRowSpan < maxRowSpan
        binding.btnRowMinus.isEnabled = currentRowSpan > 1
    }

    private fun formatGridUnitsAsCells(units: Int): String =
        if (units % 2 == 0) {
            (units / 2).toString()
        } else {
            "${units / 2}.5"
        }

    private fun setupToolbarAndMenu() {
        (activity as? AppCompatActivity)?.supportActionBar?.apply {
            title = getString(R.string.edit_key)
            setDisplayHomeAsUpEnabled(true)
        }

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    android.R.id.home -> {
                        findNavController().popBackStack()
                        true
                    }

                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun displayActionForAction(action: KeyAction): DisplayActionUi? {
        return displayActions.displayActionFor(action)
    }

    private fun selectedSingleDisplayAction(): DisplayActionUi? {
        val selectedText = binding.keyActionSpinner.text.toString()
        return displayActions.firstOrNull { it.displayName == selectedText }
    }

    private fun selectedDoubleTapDisplayAction(): DisplayActionUi? {
        val selectedText = binding.doubleTapActionSpinner.text.toString()
        return displayActions.firstOrNull { it.displayName == selectedText }
    }

    private fun isMoveToCustomKeyboardSelected(): Boolean {
        return selectedSingleDisplayAction()?.action is KeyAction.MoveToCustomKeyboard
    }

    private fun isVoiceInputSelected(): Boolean {
        return selectedSingleDisplayAction()?.action is KeyAction.VoiceInput
    }

    private fun voiceInputTypeLabel(type: VoiceInputType): String =
        KeyActionMapper.displayNameForVoiceInputType(requireContext(), type)

    private fun validTargetStableIds(): Set<String> =
        customKeyboardTargets.map { it.stableId }.toSet()

    private fun buildTargetOptions(
        targets: List<CustomKeyboardLayout>,
        deletedStableId: String? = null
    ): List<CustomKeyboardTargetOption> {
        val totalByName = targets.groupingBy { it.name }.eachCount()
        val seenByName = mutableMapOf<String, Int>()
        val validOptions = targets.map { layout ->
            val seenCount = (seenByName[layout.name] ?: 0) + 1
            seenByName[layout.name] = seenCount
            val label = if ((totalByName[layout.name] ?: 0) > 1) {
                "${layout.name} ($seenCount)"
            } else {
                layout.name
            }
            CustomKeyboardTargetOption(
                label = label,
                stableId = layout.stableId,
                isValid = true
            )
        }

        val deletedOption = deletedStableId
            ?.takeIf { it.isNotBlank() && validOptions.none { option -> option.stableId == it } }
            ?.let {
                CustomKeyboardTargetOption(
                    label = getString(R.string.deleted_custom_keyboard_target),
                    stableId = it,
                    isValid = false
                )
            }

        return if (deletedOption != null) validOptions + deletedOption else validOptions
    }

    private suspend fun loadCustomKeyboardTargets() {
        customKeyboardTargets = keyboardRepository.getLayoutsNotFlowEnsuringStableIds()
        refreshCustomKeyboardTargetOptions()
    }

    private fun refreshCustomKeyboardTargetOptions(deletedStableId: String? = null) {
        customKeyboardTargetOptions = buildTargetOptions(customKeyboardTargets, deletedStableId)
        val labels = customKeyboardTargetOptions.map { it.label }
        for (adapter in listOf(
            customKeyboardTargetAdapter,
            doubleTapTargetAdapter,
            mixedFlickTargetAdapter,
            longPressTargetAdapter
        )) {
            adapter.clear()
            adapter.addAll(labels)
            adapter.notifyDataSetChanged()
        }
    }

    private fun updateLongPressAction(action: KeyAction?) {
        longPressAction = action
        val actionLabel = action?.let {
            displayActionForAction(it)?.displayName ?: KeyActionMapper.fromKeyAction(it)
        }
        binding.longPressActionSpinner.setText(
            actionLabel ?: getString(R.string.custom_key_long_press_disabled), false
        )
        binding.longPressActionLayout.helperText = action?.let {
            getString(R.string.custom_key_long_press_priority)
        }
        val targetId = (action as? KeyAction.MoveToCustomKeyboard)?.stableId
        val targetLabel = targetId?.takeIf { it.isNotBlank() }?.let { id ->
            var option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
            if (option == null) {
                refreshCustomKeyboardTargetOptions(deletedStableId = id)
                option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
            }
            option?.label ?: getString(R.string.deleted_custom_keyboard_target)
        }
        binding.longPressTargetSpinner.setText(targetLabel.orEmpty(), false)
        val voiceType = (action as? KeyAction.VoiceInput)?.type
        binding.longPressVoiceInputTypeSpinner.setText(
            voiceType?.let(::voiceInputTypeLabel).orEmpty(),
            false
        )
        updateLongPressControlsVisibility()
        updateDoneButtonState()
    }

    private fun updateLongPressControlsVisibility() {
        binding.longPressActionLayout.isVisible = isEditingSpecialKey
        binding.longPressTargetLayout.isVisible = selectedLongPressAction is KeyAction.MoveToCustomKeyboard
        binding.longPressVoiceInputTypeLayout.isVisible = selectedLongPressAction is KeyAction.VoiceInput
    }

    private fun selectTargetCustomKeyboard(stableId: String?) {
        val id = stableId.orEmpty()
        if (id.isBlank()) {
            selectedTargetCustomKeyboardStableId = null
            binding.customKeyboardTargetSpinner.setText("", false)
            return
        }

        var option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
        if (option == null) {
            refreshCustomKeyboardTargetOptions(deletedStableId = id)
            option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
        }

        selectedTargetCustomKeyboardStableId = option
            ?.takeIf { it.isValid }
            ?.stableId
        binding.customKeyboardTargetSpinner.setText(option?.label.orEmpty(), false)
    }

    private fun selectDoubleTapTargetCustomKeyboard(stableId: String?) {
        val id = stableId.orEmpty()
        if (id.isBlank()) {
            selectedDoubleTapTargetStableId = null
            binding.doubleTapTargetSpinner.setText("", false)
            return
        }

        var option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
        if (option == null) {
            refreshCustomKeyboardTargetOptions(deletedStableId = id)
            option = customKeyboardTargetOptions.firstOrNull { it.stableId == id }
        }

        selectedDoubleTapTargetStableId = option
            ?.takeIf { it.isValid }
            ?.stableId
        binding.doubleTapTargetSpinner.setText(option?.label.orEmpty(), false)
    }

    private fun updateDoubleTapControlsVisibility() {
        val supportsDoubleTap =
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_special
        binding.doubleTapActionLayout.isVisible = supportsDoubleTap
        val selected = selectedDoubleTapDisplayAction()
        val isMoveToCustomKeyboard = selected?.action is KeyAction.MoveToCustomKeyboard
        binding.doubleTapTargetLayout.isVisible = supportsDoubleTap && isMoveToCustomKeyboard
        if (isMoveToCustomKeyboard && selectedDoubleTapTargetStableId.isNullOrBlank()) {
            customKeyboardTargetOptions.firstOrNull { it.isValid }?.let {
                selectedDoubleTapTargetStableId = it.stableId
                binding.doubleTapTargetSpinner.setText(it.label, false)
            }
        }
        val isVoiceInput = selected?.action is KeyAction.VoiceInput
        binding.doubleTapVoiceInputTypeLayout.isVisible = supportsDoubleTap && isVoiceInput
        if (isVoiceInput) {
            binding.doubleTapVoiceInputTypeSpinner.setText(
                voiceInputTypeLabel(selectedDoubleTapVoiceInputType),
                false
            )
        }
    }

    private fun updateVoiceInputTypeVisibility() {
        val isSpecialSingleVoice =
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_single &&
                isVoiceInputSelected()
        val specialFlickMode = currentCellMode as? CellMode.SpecialFlick
        val specialFlickVoiceAction = specialFlickMode
            ?.let { mode ->
                currentSpecialFlickItems.firstOrNull { it.direction == mode.direction }?.action
            } as? KeyAction.VoiceInput
        val isSpecialFlickVoice =
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick &&
                specialFlickVoiceAction != null
        binding.voiceInputTypeLayout.isVisible = isSpecialSingleVoice
        if (isSpecialSingleVoice) {
            binding.voiceInputTypeSpinner.setText(
                voiceInputTypeLabel(selectedSingleVoiceInputType),
                false
            )
        }
        if (isEditingMixedFlick()) {
            return
        }
        binding.mixedFlickVoiceInputTypeLayout.isVisible = isSpecialFlickVoice
        if (isSpecialFlickVoice && specialFlickVoiceAction != null) {
            binding.mixedFlickVoiceInputTypeSpinner.setText(
                voiceInputTypeLabel(specialFlickVoiceAction.type),
                false
            )
        }
    }

    private fun updateCustomKeyboardTargetVisibility() {
        val isSpecialSingleMoveTo =
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                    binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_single &&
                    isMoveToCustomKeyboardSelected()
        val specialFlickMode = currentCellMode as? CellMode.SpecialFlick
        val specialFlickAction = specialFlickMode
            ?.let { mode ->
                currentSpecialFlickItems.firstOrNull { it.direction == mode.direction }?.action
            } as? KeyAction.MoveToCustomKeyboard
        val isSpecialFlickMoveTo =
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_special &&
                    binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick &&
                    specialFlickAction != null
        val shouldShow = isSpecialSingleMoveTo || isSpecialFlickMoveTo

        binding.customKeyboardTargetLayout.isVisible = shouldShow
        if (!shouldShow) {
            return
        }

        if (isSpecialFlickMoveTo && specialFlickMode != null && specialFlickAction != null) {
            if (specialFlickAction.stableId.isBlank()) {
                val firstValid = customKeyboardTargetOptions.firstOrNull { it.isValid }
                if (firstValid == null) {
                    selectTargetCustomKeyboard(null)
                    return
                }

                currentSpecialFlickItems = currentSpecialFlickItems
                    .withActionForDirection(
                        specialFlickMode.direction,
                        KeyAction.MoveToCustomKeyboard(firstValid.stableId)
                    )
                    .toMutableList()
                selectedTargetCustomKeyboardStableId = firstValid.stableId
                binding.customKeyboardTargetSpinner.setText(firstValid.label, false)
                return
            }

            selectTargetCustomKeyboard(specialFlickAction.stableId)
            return
        }

        if (isSpecialSingleMoveTo && selectedTargetCustomKeyboardStableId.isNullOrBlank()) {
            val firstValid = customKeyboardTargetOptions.firstOrNull { it.isValid }
            if (firstValid != null && binding.customKeyboardTargetSpinner.text.isNullOrEmpty()) {
                selectedTargetCustomKeyboardStableId = firstValid.stableId
                binding.customKeyboardTargetSpinner.setText(firstValid.label, false)
            }
        }
    }

    private fun updateDoneButtonState() {
        if (outputEditMode != OutputEditMode.TOGGLE || isEditingMixedFlick()) {
            binding.textCharInputLayout.error = null
        }
        if (!selectedLongPressAction.isValidMoveToCustomKeyboardTarget(validTargetStableIds())) {
            binding.buttonDone.isEnabled = false
            return
        }
        if (binding.keyTypeChipGroup.checkedChipId == R.id.chip_normal &&
            binding.inputStyleChipGroup.checkedChipId == R.id.chip_free_flick) {
            binding.buttonDone.isEnabled = ensureFreeFlickDraft()?.let { config ->
                com.kazumaproject.custom_keyboard.data.PopupMapValidator.conflicts(config).isEmpty() &&
                    config.maps.any { map -> map.tapText.isNotEmpty() || map.regions.any { it.action.text.isNotEmpty() } }
            } == true
            return
        }
        if (binding.keyTypeChipGroup.checkedChipId == R.id.chip_normal &&
            binding.inputStyleChipGroup.checkedChipId == R.id.chip_qwerty) {
            binding.buttonDone.isEnabled = binding.qwertyKeyEditor.isInputValid
            return
        }
        val isEnabled = when (binding.keyTypeChipGroup.checkedChipId) {
            R.id.chip_mixed -> mixedFlickDraft?.canSave(validTargetStableIds()) == true

            R.id.chip_special -> {
                val isFlick =
                    binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick
                if (!isFlick) {
                    if (isMoveToCustomKeyboardSelected()) {
                        selectedTargetCustomKeyboardStableId
                            ?.takeIf { stableId ->
                                customKeyboardTargets.any { it.stableId == stableId }
                            }
                            ?.isNotBlank() == true
                    } else {
                        binding.keyActionSpinner.text.isNotEmpty()
                    }
                } else {
                    // Special flick: TAP must be selected
                    val tapAction = currentSpecialFlickItems
                        .firstOrNull { it.direction == FlickDirection.TAP }
                        ?.action
                    tapAction != null &&
                            currentSpecialFlickItems.hasOnlyValidMoveToCustomKeyboardTargets(
                                validTargetStableIds()
                            )
                }
            }

            R.id.chip_normal -> {
                val isTwoStep =
                    binding.inputStyleChipGroup.checkedChipId == R.id.chip_two_step_flick
                val isFlickLongPress =
                    binding.inputStyleChipGroup.checkedChipId == R.id.chip_flick_long_press
                if (isTwoStep) {
                    // TwoStep: base (TAP->TAP) must be filled
                    val base = currentTwoStepItems
                        .firstOrNull { it.first == TfbiFlickDirection.TAP && it.second == TfbiFlickDirection.TAP }
                        ?.output
                    !base.isNullOrEmpty()
                } else if (isFlickLongPress) {
                    val tapOutput = currentFlickLongPressItems
                        .firstOrNull { it.direction == TfbiFlickDirection.TAP }
                        ?.output
                    val hasAnyOutput =
                        currentFlickLongPressItems.any { it.output.isNotEmpty() } ||
                                currentFlickLongPressHoldItems.any { it.output.isNotEmpty() }
                    !tapOutput.isNullOrEmpty() ||
                            (binding.keyLabelEdittext.text.toString().isNotEmpty() && hasAnyOutput)
                } else {
                    // Petal: label must be filled
                    val hasToggleCenter = currentToggleFlickItems.any {
                        it.direction == FlickDirection.TAP && it.output.isNotEmpty()
                    }
                    val toggleOutputsAreValid = selectedTextInputBehavior != KeyTextInputBehavior.TOGGLE ||
                        (hasToggleCenter &&
                            currentToggleFlickItems.all {
                                it.output.isEmpty() || it.output.length == 1
                            })
                    binding.textCharInputLayout.error = if (toggleOutputsAreValid) {
                        null
                    } else if (!hasToggleCenter &&
                        selectedTextInputBehavior == KeyTextInputBehavior.TOGGLE
                    ) {
                        "中央のトグル出力を設定してください"
                    } else {
                        "トグル出力は1文字で設定してください"
                    }
                    binding.keyLabelEdittext.text.toString().isNotEmpty() && toggleOutputsAreValid
                }
            }

            else -> false
        }
        val doubleTapAction = selectedDoubleTapDisplayAction()
            ?.action
            ?.takeIf { binding.keyTypeChipGroup.checkedChipId == R.id.chip_special }
        val isDoubleTapValid = if (doubleTapAction is KeyAction.MoveToCustomKeyboard) {
            selectedDoubleTapTargetStableId
                ?.let { target -> customKeyboardTargets.any { it.stableId == target } }
                ?: false
        } else {
            true
        }
        binding.buttonDone.isEnabled = isEnabled && isDoubleTapValid
    }

    private fun setupInitialState(savedInstanceState: Bundle?) {
        viewLifecycleOwner.lifecycleScope.launch {
            loadCustomKeyboardTargets()
            val state = viewModel.uiState.filterNotNull().first()

            // Resolve the editing target by both KeyboardLayoutItem.id and the
            // legacy KeyData.keyId. selectedKeyIdentifier carries item.id for
            // flexible layouts (so half-cell keys and editor-created keys
            // resolve correctly even when keyData.keyId is null/blank).
            val selectedId = state.selectedKeyIdentifier ?: restoredEditingKeyIdentifier
            editingKeyIdentifier = selectedId
            val selectedKeyItem = selectedId?.let { id ->
                state.layout.items
                    .filterIsInstance<KeyItem>()
                    .firstOrNull { it.id == id || it.keyData.keyId == id }
            }
            currentKeyData = if (selectedId == null) {
                null
            } else {
                selectedKeyItem?.keyData
                    ?: state.layout.keys.firstOrNull { it.keyId == selectedId }
            }

            if (currentKeyData == null) {
                findNavController().popBackStack()
                return@launch
            }

            val key = currentKeyData!!
            val savedKeyState = savedInstanceState?.takeIf { selectedId == restoredEditingKeyIdentifier }
            val savedLongPress = savedKeyState?.takeIf {
                key.isSpecialKey && it.containsKey(STATE_LONG_PRESS_ACTION)
            }
            val flickMapForMixed = state.layout.flickKeyMaps[key.keyId]?.firstOrNull()
                ?: state.layout.flickKeyMaps[key.label]?.firstOrNull().orEmpty()
            mixedFlickDraft = savedKeyState?.getBundle(STATE_MIXED_FLICK)?.let(MixedFlickEditorState::fromBundle)
                ?: MixedFlickEditorState.fromKey(key, flickMapForMixed)
            val savedAction = savedLongPress?.getString(STATE_LONG_PRESS_ACTION)
            updateLongPressAction(
                when {
                    savedLongPress == null -> key.effectiveLongPressAction
                    savedAction == "" -> KeyAction.MoveToCustomKeyboard("")
                    else -> KeyActionMapper.toKeyAction(savedAction)
                }
            )
            selectedIconRef = key.icon?.takeIf { it.isOverride() }
            originalIconRef = selectedIconRef
            selectedDoubleTapVoiceInputType = savedKeyState?.getString(STATE_DOUBLE_TAP_VOICE_INPUT_TYPE)
                ?.let { runCatching { VoiceInputType.valueOf(it) }.getOrNull() }
                ?: (key.doubleTapBinding?.takeIf { key.isSpecialKey }?.action as? KeyAction.VoiceInput)?.type
                ?: VoiceInputType.AUTO
            selectedSingleVoiceInputType = savedKeyState?.getString(STATE_SINGLE_VOICE_INPUT_TYPE)
                ?.let { runCatching { VoiceInputType.valueOf(it) }.getOrNull() }
                ?: (key.action?.takeIf { key.isSpecialKey } as? KeyAction.VoiceInput)?.type
                ?: VoiceInputType.AUTO
            key.doubleTapBinding
                ?.takeIf { key.isSpecialKey }
                ?.let { doubleTap ->
                val doubleTapAction = doubleTap.action
                displayActionForAction(doubleTapAction)?.let { display ->
                    binding.doubleTapActionSpinner.setText(display.displayName, false)
                }
                if (doubleTapAction is KeyAction.MoveToCustomKeyboard) {
                    selectDoubleTapTargetCustomKeyboard(doubleTapAction.stableId)
                }
            }
            updateDoubleTapControlsVisibility()

            isFlexibleSizeEditing = state.layout.usesFlexiblePlacement() && selectedKeyItem != null
            if (isFlexibleSizeEditing) {
                val placement = selectedKeyItem!!.placement
                currentColumnSpanUnits = placement.columnSpanUnits.coerceAtLeast(1)
                currentRowSpanUnits = placement.rowSpanUnits.coerceAtLeast(1)
                maxColumnSpanUnits =
                    (state.layout.columnUnitCount - placement.columnUnits).coerceAtLeast(1)
                maxRowSpanUnits =
                    (state.layout.rowUnitCount - placement.rowUnits).coerceAtLeast(1)
                currentColSpan = placement.compatibleColumnSpan()
                currentRowSpan = placement.compatibleRowSpan()
                maxColSpan = maxColumnSpanUnits.toCellSpanCeilFromGridUnits()
                maxRowSpan = maxRowSpanUnits.toCellSpanCeilFromGridUnits()
            } else {
                currentColSpan = key.colSpan
                currentRowSpan = key.rowSpan
                maxColSpan = state.layout.columnCount - key.column
                maxRowSpan = state.layout.rowCount - key.row
            }
            updateSizeDisplay()

            // Key type: special / normal
            if (key.isSpecialKey) {
                binding.keyTypeChipGroup.check(R.id.chip_special)
                setSelectedSpecialKeyColorStyle(key.specialKeyColorStyle)
                updateSpecialKeyColorStyleVisibility(true)

                // Decide category: SINGLE or FLICK
                val flickMap = state.layout.flickKeyMaps[key.keyId]?.firstOrNull() ?: emptyMap()
                val isSpecialFlick = (key.keyType == KeyType.CROSS_FLICK) ||
                        flickMap.values.any { it is FlickAction.Action }

                // show category UI
                binding.textSpecialCategoryTitle.isVisible = true
                binding.specialCategoryChipGroup.isVisible = true
                binding.textOutputModeTitle.isVisible = false
                binding.outputModeChipGroup.isVisible = false

                if (isSpecialFlick) {
                    binding.specialCategoryChipGroup.check(R.id.chip_special_flick)

                    currentSpecialFlickItems = specialFlickDirections.map { dir ->
                        val saved = flickMap[dir] as? FlickAction.Action
                        SpecialFlickMappingItem(direction = dir, action = saved?.action)
                    }.toMutableList()

                    handleSpecialCategoryUi()
                } else {
                    binding.specialCategoryChipGroup.check(R.id.chip_special_single)
                    handleSpecialCategoryUi()

                    key.action?.let { currentAction ->
                        val displayAction = displayActionForAction(currentAction)
                        if (displayAction != null) {
                            binding.keyActionSpinner.setText(displayAction.displayName, false)
                        }
                        if (currentAction is KeyAction.MoveToCustomKeyboard) {
                            selectTargetCustomKeyboard(currentAction.stableId)
                        }
                        updateCustomKeyboardTargetVisibility()
                        updateVoiceInputTypeVisibility()
                    }
                }

                // hide normal editors for special
                binding.keyLabelLayout.isVisible = false
                binding.flickGridEditorView.isVisible =
                    (binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick)
            } else {
                binding.keyTypeChipGroup.check(R.id.chip_normal)
                setSelectedSpecialKeyColorStyle(SpecialKeyColorStyle.SPECIAL)
                updateSpecialKeyColorStyleVisibility(false)

                // hide special UI
                binding.textSpecialCategoryTitle.isVisible = false
                binding.specialCategoryChipGroup.isVisible = false
                binding.keyActionLayout.isVisible = false
                binding.textOutputModeTitle.isVisible = true
                binding.outputModeChipGroup.isVisible = true
                binding.outputModeChipGroup.check(R.id.chip_normal_output)
                outputEditMode = OutputEditMode.NORMAL

                // Restore the supported editor.
                if (freeFlickDraft != null && restoredInputStyleId != null) {
                    binding.inputStyleChipGroup.check(restoredInputStyleId!!)
                } else if (key.keyType == KeyType.FREE_FLICK) {
                    freeFlickDraft = freeFlickDraft ?: key.popupMapConfig
                    binding.inputStyleChipGroup.check(R.id.chip_free_flick)
                } else if (key.keyType == KeyType.QWERTY || savedQwertyDraft != null) {
                    binding.inputStyleChipGroup.check(R.id.chip_qwerty)
                } else if (key.keyType == KeyType.TWO_STEP_FLICK) {
                    binding.inputStyleChipGroup.check(R.id.chip_two_step_flick)
                } else if (key.keyType == KeyType.FLICK_LONG_PRESS) {
                    binding.inputStyleChipGroup.check(R.id.chip_flick_long_press)
                } else if (key.keyType == KeyType.CIRCULAR_FLICK) {
                    binding.inputStyleChipGroup.check(R.id.chip_circular_flick)
                } else {
                    binding.inputStyleChipGroup.check(R.id.chip_petal_flick)
                }

                // Restore editors
                if (key.keyType == KeyType.TWO_STEP_FLICK) {
                    binding.keyLabelEdittext.setText(key.label)

                    // Restore from layout.twoStepFlickKeyMaps
                    val map = state.layout.twoStepFlickKeyMaps[key.keyId] ?: emptyMap()
                    currentTwoStepItems = createDefaultTwoStepItems()
                    applyTwoStepOutputs(currentTwoStepItems, map)

                    val longPressMap = state.layout.twoStepLongPressKeyMaps[key.keyId] ?: emptyMap()
                    currentTwoStepLongPressItems = createDefaultTwoStepItems()
                    applyTwoStepOutputs(currentTwoStepLongPressItems, longPressMap)

                    // グリッドはhandleInputStyleUi()で更新
                } else if (key.keyType == KeyType.FLICK_LONG_PRESS) {
                    binding.keyLabelEdittext.setText(key.label)

                    val map = state.layout.twoStepFlickKeyMaps[key.keyId] ?: emptyMap()
                    val mapWithTapFallback = extractFlickLongPressOutputs(map).toMutableMap()
                    if (mapWithTapFallback[TfbiFlickDirection.TAP].orEmpty().isEmpty()) {
                        textOutputFromAction(key.action)
                            .takeIf { it.isNotEmpty() }
                            ?.let { mapWithTapFallback[TfbiFlickDirection.TAP] = it }
                    }
                    currentFlickLongPressItems = createDefaultFlickLongPressItems(mapWithTapFallback)

                    val longPressMap = state.layout.twoStepLongPressKeyMaps[key.keyId] ?: emptyMap()
                    currentFlickLongPressHoldItems = createDefaultFlickLongPressItems(
                        extractFlickLongPressOutputs(longPressMap)
                    )
                } else if (key.keyType == KeyType.CIRCULAR_FLICK) {
                    binding.keyLabelEdittext.setText(key.label)
                    val circularMaps = state.layout.circularFlickKeyMaps[key.keyId]
                        ?: state.layout.flickKeyMaps[key.keyId]?.map { it.toCircularFlickMap() }
                        ?: listOf(emptyMap())
                    currentCircularFlickMaps = circularMaps
                        .map { createDefaultCircularItems(it) }
                        .toMutableList()
                    currentCircularMapIndex = 0
                } else {
                    binding.keyLabelEdittext.setText(key.label)

                    val flickMap = state.layout.flickKeyMaps[key.keyId]?.firstOrNull() ?: emptyMap()
                    val restoredItems = FlickDirectionMapper.allowedDirections.map { direction ->
                        val savedAction = flickMap[direction]
                        val output = if (savedAction is FlickAction.Input) {
                            savedAction.char
                        } else if (direction == FlickDirection.TAP) {
                            textOutputFromAction(key.action)
                        } else {
                            ""
                        }
                        FlickMappingItem(direction = direction, output = output)
                    }.toMutableList()
                    val emptyItems = FlickDirectionMapper.allowedDirections.map { direction ->
                        FlickMappingItem(direction = direction, output = "")
                    }.toMutableList()
                    if (key.textInputBehavior == KeyTextInputBehavior.TOGGLE) {
                        currentToggleFlickItems = restoredItems
                        currentFlickItems = emptyItems
                        outputEditMode = OutputEditMode.TOGGLE
                        selectedTextInputBehavior = KeyTextInputBehavior.TOGGLE
                        binding.outputModeChipGroup.check(R.id.chip_toggle_output)
                    } else {
                        currentFlickItems = restoredItems
                        currentToggleFlickItems = emptyItems
                        selectedTextInputBehavior = KeyTextInputBehavior.NORMAL
                    }

                    val longPressFlickMap = state.layout.longPressFlickKeyMaps[key.keyId] ?: emptyMap()
                    currentLongPressFlickItems = FlickDirectionMapper.allowedDirections.map { direction ->
                        FlickMappingItem(
                            direction = direction,
                            output = longPressFlickMap[direction].orEmpty()
                        )
                    }.toMutableList()
                }

                handleInputStyleUi()
            }

            val restoredType = savedKeyState?.getInt(STATE_KEY_TYPE, View.NO_ID) ?: View.NO_ID
            val desiredType = when {
                restoredType == R.id.chip_mixed -> restoredType
                key.keyType == KeyType.MIXED_FLICK && restoredType in listOf(R.id.chip_normal, R.id.chip_special) ->
                    restoredType
                key.keyType == KeyType.MIXED_FLICK -> R.id.chip_mixed
                else -> binding.keyTypeChipGroup.checkedChipId
            }
            if (desiredType != binding.keyTypeChipGroup.checkedChipId) {
                binding.keyTypeChipGroup.check(desiredType)
            }
            updateDoneButtonState()
        }
    }

    private fun createDefaultTwoStepItems(): MutableList<TwoStepMappingItem> {
        return TwoStepMappingItem.ALLOWED_TWO_STEP_PAIRS.map { (first, second) ->
            TwoStepMappingItem(first = first, second = second, output = "")
        }.toMutableList()
    }

    private fun createDefaultFlickLongPressItems(
        source: Map<TfbiFlickDirection, String> = emptyMap()
    ): MutableList<FlickLongPressMappingItem> {
        return flickLongPressDirections.map { direction ->
            FlickLongPressMappingItem(
                direction = direction,
                output = source[direction].orEmpty()
            )
        }.toMutableList()
    }

    private fun initialFlickLongPressNormalOutputs(): Map<TfbiFlickDirection, String> {
        val tapOutput = currentFlickItems
            .firstOrNull { it.direction == FlickDirection.TAP }
            ?.output
            .orEmpty()
            .ifEmpty {
                currentTwoStepItems
                    .firstOrNull {
                        it.first == TfbiFlickDirection.TAP &&
                                it.second == TfbiFlickDirection.TAP
                    }
                    ?.output
                    .orEmpty()
            }
            .ifEmpty {
                currentCircularFlickMaps
                    .getOrNull(currentCircularMapIndex)
                    ?.firstOrNull { it.direction == CircularFlickDirection.TAP }
                    ?.output
                    .orEmpty()
            }
            .ifEmpty {
                textOutputFromAction(currentKeyData?.action)
            }
            .ifEmpty {
                binding.keyLabelEdittext.text.toString()
            }

        return tapOutput
            .takeIf { it.isNotEmpty() }
            ?.let { mapOf(TfbiFlickDirection.TAP to it) }
            ?: emptyMap()
    }

    private fun applyTwoStepOutputs(
        items: MutableList<TwoStepMappingItem>,
        outputs: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>
    ) {
        TwoStepMappingItem.ALLOWED_TWO_STEP_PAIRS.forEach { (first, second) ->
            val value = outputs[first]?.get(second).orEmpty()
            if (value.isNotEmpty()) {
                updateTwoStepOutput(items, first, second, value)
            }
        }
    }

    private fun extractFlickLongPressOutputs(
        outputs: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>
    ): Map<TfbiFlickDirection, String> {
        return flickLongPressDirections.mapNotNull { direction ->
            outputs[direction]
                ?.get(direction)
                ?.takeIf { it.isNotEmpty() }
                ?.let { output -> direction to output }
        }.toMap()
    }

    private fun buildTwoStepOutputMap(
        items: List<TwoStepMappingItem>,
        includeBaseFallback: Boolean
    ): Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>> {
        val firstMap = mutableMapOf<TfbiFlickDirection, MutableMap<TfbiFlickDirection, String>>()
        val base = items.firstOrNull {
            it.first == TfbiFlickDirection.TAP && it.second == TfbiFlickDirection.TAP
        }?.output.orEmpty()

        items
            .filter { it.output.isNotEmpty() }
            .forEach { item ->
                val inner = firstMap.getOrPut(item.first) { mutableMapOf() }
                if (includeBaseFallback &&
                    item.first != TfbiFlickDirection.TAP &&
                    item.second != TfbiFlickDirection.TAP &&
                    base.isNotEmpty()
                ) {
                    inner[TfbiFlickDirection.TAP] = base
                }
                inner[item.second] = item.output
            }

        return firstMap.mapValues { it.value.toMap() }
    }

    private fun buildFlickLongPressOutputMap(
        items: List<FlickLongPressMappingItem>
    ): Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>> {
        return items
            .filter { it.output.isNotEmpty() }
            .associate { item ->
                item.direction to mapOf(item.direction to item.output)
            }
    }

    private val requestRecordAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->

        }

    private val pickImageIcon =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                saveUserImageIcon(uri)
            }
        }

    private fun updateIconOverrideVisibility() {
        val isSpecial = binding.keyTypeChipGroup.checkedChipId == R.id.chip_special
        val isMixed = isEditingMixedFlick()
        val isMixedAction = isMixed && selectedMixedActionSlot()?.action != null
        binding.keyIconOverrideGroup.isVisible = isSpecial || isMixedAction
        binding.keyIconOverrideTitle.setText(
            if (isMixed) R.string.mixed_flick_action_icon else R.string.custom_key_icon_title
        )
        binding.buttonChooseImageIcon.isVisible = isSpecial
        if (binding.keyIconOverrideGroup.isVisible) refreshIconPreview()
    }

    private fun updateSpecialKeyColorStyleVisibility(isSpecial: Boolean) {
        binding.textSpecialKeyColorStyleTitle.isVisible = isSpecial
        binding.specialKeyColorStyleChipGroup.isVisible = isSpecial
        if (isSpecial && binding.specialKeyColorStyleChipGroup.checkedChipId == View.NO_ID) {
            binding.specialKeyColorStyleChipGroup.check(R.id.chip_special_key_color_style_special)
        }
    }

    private fun setSelectedSpecialKeyColorStyle(style: SpecialKeyColorStyle) {
        binding.specialKeyColorStyleChipGroup.check(
            when (style) {
                SpecialKeyColorStyle.SPECIAL -> R.id.chip_special_key_color_style_special
                SpecialKeyColorStyle.NORMAL -> R.id.chip_special_key_color_style_normal
            }
        )
    }

    private fun selectedSpecialKeyColorStyle(): SpecialKeyColorStyle =
        when (binding.specialKeyColorStyleChipGroup.checkedChipId) {
            R.id.chip_special_key_color_style_normal -> SpecialKeyColorStyle.NORMAL
            else -> SpecialKeyColorStyle.SPECIAL
        }

    private fun replaceSelectedIcon(newIcon: KeyIconRef?) {
        if (isEditingMixedFlick()) {
            val mode = currentCellMode as? CellMode.SpecialFlick ?: return
            val slot = selectedMixedActionSlot()?.takeIf { it.action != null } ?: return
            setMixedFlickSlot(mode, slot.copy(iconResourceName = newIcon?.value))
        } else {
            selectedIconRef = newIcon
        }
        refreshIconPreview()
        updateDoneButtonState()
    }

    private fun refreshIconPreview() {
        val isMixed = isEditingMixedFlick()
        val mixedSlot = selectedMixedActionSlot().takeIf { isMixed }
        val icon = if (isMixed) mixedSlot?.icon else selectedIconRef
        val fallback = if (isMixed) {
            mixedSlot?.action?.let(KeyActionMapper::iconResIdForAction)
        } else {
            currentSpecialKeyActionFallbackIconResId()
        }
        val previewKey = KeyData(
            label = "",
            row = 0,
            column = 0,
            isFlickable = false,
            isSpecialKey = true,
            drawableResId = fallback,
            icon = icon
        )
        KeyIconResolver.setImage(binding.keyIconPreview, previewKey)
        binding.keyIconStatus.text = when (icon?.type) {
            KeyIconType.DRAWABLE_RESOURCE_NAME ->
                getString(R.string.custom_key_icon_builtin, icon.value.orEmpty())
            KeyIconType.USER_IMAGE_FILE -> getString(R.string.custom_key_icon_user_image)
            KeyIconType.ACTION_DEFAULT,
            null -> getString(R.string.custom_key_icon_action_default)
        }
    }

    private fun currentSpecialKeyActionFallbackIconResId(): Int? {
        if (binding.keyTypeChipGroup.checkedChipId != R.id.chip_special) return null
        return when (binding.specialCategoryChipGroup.checkedChipId) {
            R.id.chip_special_flick -> currentSpecialFlickItems
                .firstOrNull { it.direction == FlickDirection.TAP }
                ?.action
                ?.let { KeyActionMapper.iconResIdForAction(it) ?: displayActionForAction(it)?.iconResId }

            else -> {
                val selected = selectedSingleDisplayAction()
                if (selected?.action is KeyAction.VoiceInput) {
                    KeyActionMapper.iconResIdForAction(KeyAction.VoiceInput(selectedSingleVoiceInputType))
                } else {
                    selected?.iconResId
                }
            }
        }
    }

    private fun showBuiltInIconPicker() {
        val icons = KeyIconBuiltInDrawable.allowList
        val adapter = object : ArrayAdapter<com.kazumaproject.custom_keyboard.data.BuiltInKeyIcon>(
            requireContext(),
            android.R.layout.simple_list_item_1,
            mutableListOf<com.kazumaproject.custom_keyboard.data.BuiltInKeyIcon>()
        ) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val context = parent.context
                val row = (convertView as? android.widget.LinearLayout) ?: android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(24, 16, 24, 16)
                    addView(ImageView(context).apply {
                        id = android.R.id.icon
                        layoutParams = android.widget.LinearLayout.LayoutParams(48, 48)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    })
                    addView(TextView(context).apply {
                        id = android.R.id.text1
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            0,
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply { marginStart = 24 }
                    })
                }
                val item = getItem(position)!!
                row.findViewById<ImageView>(android.R.id.icon).setImageResource(item.resId)
                row.findViewById<TextView>(android.R.id.text1).text = item.resourceName
                return row
            }
        }
        val searchEditText = android.widget.EditText(requireContext()).apply {
            hint = getString(R.string.custom_key_icon_builtin_search_hint)
            isSingleLine = true
            setPadding(24, 16, 24, 16)
        }
        val listView = android.widget.ListView(requireContext()).apply {
            this.adapter = adapter
            dividerHeight = 0
        }
        val contentView = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(
                searchEditText,
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                listView,
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
        }
        fun updateIconList(query: String) {
            val normalized = query.trim()
            val filtered = if (normalized.isEmpty()) {
                icons
            } else {
                icons.filter { icon ->
                    icon.resourceName.contains(normalized, ignoreCase = true) ||
                            icon.resourceName.replace('_', ' ')
                                .contains(normalized, ignoreCase = true)
                }
            }
            adapter.clear()
            adapter.addAll(filtered)
            adapter.notifyDataSetChanged()
        }
        updateIconList("")

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.custom_key_icon_builtin_dialog_title)
            .setView(contentView)
            .setNegativeButton(R.string.close, null)
            .create()
        searchEditText.doAfterTextChanged { text ->
            updateIconList(text?.toString().orEmpty())
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = adapter.getItem(position) ?: return@setOnItemClickListener
            replaceSelectedIcon(KeyIconRef(KeyIconType.DRAWABLE_RESOURCE_NAME, item.resourceName))
            dialog.dismiss()
        }
        dialog.setOnShowListener {
            listView.layoutParams = listView.layoutParams.apply {
                height = resources.displayMetrics.heightPixels / 2
            }
        }
        dialog.show()
    }

    private fun saveUserImageIcon(uri: Uri) {
        val context = requireContext()
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("not an image")
            val maxSourceSize = 2048
            var sample = 1
            while (bounds.outWidth / sample > maxSourceSize || bounds.outHeight / sample > maxSourceSize) {
                sample *= 2
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(
                    it,
                    null,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } ?: error("decode failed")
            val oriented = decoded.applyExifOrientation(uri)
            val normalized = oriented.scaleToIconBitmap(maxSize = 128)
            val directory = File(context.filesDir, KeyIconResolver.USER_ICON_DIRECTORY).apply {
                mkdirs()
            }
            val file = File(directory, "${UUID.randomUUID()}.png")
            file.outputStream().use { out ->
                normalized.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val relativePath = "${KeyIconResolver.USER_ICON_DIRECTORY}/${file.name}"
            pendingUserIconPaths += relativePath
            if (decoded !== oriented) decoded.recycle()
            if (oriented !== normalized) oriented.recycle()
            replaceSelectedIcon(
                KeyIconRef(
                    KeyIconType.USER_IMAGE_FILE,
                    relativePath
                )
            )
        }.onFailure { error ->
            Timber.w(error, "Failed to save custom key icon")
            Toast.makeText(context, R.string.custom_key_icon_image_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun Bitmap.applyExifOrientation(uri: Uri): Bitmap {
        val orientation = requireContext().contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return this
        return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees) }, true)
    }

    private fun Bitmap.scaleToIconBitmap(maxSize: Int): Bitmap {
        val longest = max(width, height)
        if (longest <= maxSize) return this
        val scale = maxSize.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            this,
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun deleteUserIconFile(relativePath: String?) {
        relativePath
            ?.takeIf { it.startsWith("${KeyIconResolver.USER_ICON_DIRECTORY}/") && !it.contains("..") }
            ?.let { File(requireContext().filesDir, it) }
            ?.takeIf { it.isFile }
            ?.delete()
    }

    private fun onDone() {
        val originalKey = currentKeyData ?: return
        val newLongPressAction = selectedLongPressAction
        if (!newLongPressAction.isValidMoveToCustomKeyboardTarget(validTargetStableIds())) return

        if (
            binding.keyTypeChipGroup.checkedChipId == R.id.chip_normal &&
            binding.inputStyleChipGroup.checkedChipId == R.id.chip_petal_flick &&
            selectedTextInputBehavior == KeyTextInputBehavior.TOGGLE &&
            currentToggleFlickItems.none {
                it.direction == FlickDirection.TAP && it.output.isNotEmpty()
            }
        ) {
            return
        }

        var newQwertyConfig: QwertyKeyConfig? = null
        val newLabel: String
        val newKeyType: KeyType
        val isSpecial: Boolean
        var newAction: KeyAction?
        var newFlickMap: Map<FlickDirection, FlickAction> = emptyMap()
        var newCircularFlickMaps: List<Map<CircularFlickDirection, FlickAction>> = emptyList()
        var newTwoStepMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>> = emptyMap()
        val newLongPressFlickMap: Map<FlickDirection, String>
        val newTwoStepLongPressMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>
        val newDrawableResId: Int?

        when (binding.keyTypeChipGroup.checkedChipId) {
            R.id.chip_mixed -> {
                val draft = mixedFlickDraft ?: return
                if (!draft.canSave(validTargetStableIds())) return
                newKeyType = KeyType.MIXED_FLICK
                isSpecial = false
                newLabel = draft.label.trim()
                newFlickMap = draft.slots.mapNotNull { (direction, slot) ->
                    slot.toFlickAction()?.let { direction to it }
                }.toMap()
                newAction = when (val tap = newFlickMap.getValue(FlickDirection.TAP)) {
                    is FlickAction.Input -> KeyAction.Text(tap.char)
                    is FlickAction.Action -> tap.action
                }
                newDrawableResId = null
                newLongPressFlickMap = emptyMap()
                newTwoStepLongPressMap = emptyMap()
            }

            R.id.chip_special -> {
                val isFlick =
                    binding.specialCategoryChipGroup.checkedChipId == R.id.chip_special_flick

                isSpecial = true

                if (!isFlick) {
                    // Special: SINGLE (existing behavior)
                    newKeyType = KeyType.NORMAL

                    val selectedDisplayAction = selectedSingleDisplayAction()

                    newAction = when (selectedDisplayAction?.action) {
                        is KeyAction.MoveToCustomKeyboard -> {
                            val stableId = selectedTargetCustomKeyboardStableId
                                ?.takeIf { id -> customKeyboardTargets.any { it.stableId == id } }
                                ?: return
                            KeyAction.MoveToCustomKeyboard(stableId)
                        }
                        is KeyAction.VoiceInput -> KeyAction.VoiceInput(selectedSingleVoiceInputType)
                        else -> selectedDisplayAction?.action
                    }
                    newDrawableResId = if (newAction is KeyAction.VoiceInput) {
                        KeyActionMapper.iconResIdForAction(newAction)
                    } else {
                        selectedDisplayAction?.iconResId
                    }
                    newLabel =
                        if (newDrawableResId != null) "" else selectedDisplayAction?.displayName
                            ?: "ACTION"

                    newFlickMap = emptyMap()
                    newTwoStepMap = emptyMap()
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = emptyMap()
                } else {
                    // Special: FLICK (NEW) -> KeyType.CROSS_FLICK + store KeyAction as FlickAction.Action
                    newKeyType = KeyType.CROSS_FLICK

                    val tapAction = currentSpecialFlickItems
                        .firstOrNull { it.direction == FlickDirection.TAP }
                        ?.action

                    if (
                        tapAction == null ||
                        !currentSpecialFlickItems.hasOnlyValidMoveToCustomKeyboardTargets(
                            validTargetStableIds()
                        )
                    ) {
                        return
                    }

                    newAction = tapAction

                    val tapDisplay = displayActionForAction(newAction)
                    newDrawableResId = if (newAction is KeyAction.VoiceInput) {
                        KeyActionMapper.iconResIdForAction(newAction)
                    } else {
                        tapDisplay?.iconResId
                    }

                    Timber.d("KeyEditorFragment onDone: [$newAction] [$newDrawableResId]")
                    newLabel = KeyActionMapper.fromKeyAction(newAction) ?: newAction.toString()

                    // Build flick map from 5 items (save only non-null)
                    newFlickMap = currentSpecialFlickItems
                        .mapNotNull { item ->
                            val act = item.action ?: return@mapNotNull null
                            val display = displayActionForAction(act)
                            val iconRes = if (act is KeyAction.VoiceInput) {
                                KeyActionMapper.iconResIdForAction(act)
                            } else {
                                display?.iconResId
                            }

                            Timber.d("KeyEditorFragment onDone: act=$act, iconFromDisplayActions=$iconRes [${item.direction}]")

                            item.direction to FlickAction.Action(
                                action = act,
                                label = null,
                                drawableResId = iconRes
                            )
                        }
                        .toMap()

                    newTwoStepMap = emptyMap()
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = emptyMap()
                }
            }

            else -> {
                isSpecial = false
                newDrawableResId = null

                val isTwoStep =
                    binding.inputStyleChipGroup.checkedChipId == R.id.chip_two_step_flick
                val isCircular =
                    binding.inputStyleChipGroup.checkedChipId == R.id.chip_circular_flick
                val isFlickLongPress =
                    binding.inputStyleChipGroup.checkedChipId == R.id.chip_flick_long_press

                if (binding.inputStyleChipGroup.checkedChipId == R.id.chip_free_flick) {
                    val config = ensureFreeFlickDraft() ?: return
                    if (!binding.buttonDone.isEnabled) return
                    newKeyType = KeyType.FREE_FLICK
                    newLabel = binding.keyLabelEdittext.text.toString().ifEmpty { config.map(config.startMapId)!!.tapText }
                    newAction = KeyAction.Text(config.map(config.startMapId)!!.tapText)
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = emptyMap()
                } else if (binding.inputStyleChipGroup.checkedChipId == R.id.chip_qwerty) {
                    if (!binding.qwertyKeyEditor.isInputValid) return
                    newQwertyConfig = binding.qwertyKeyEditor.config
                    newKeyType = KeyType.QWERTY
                    newLabel = newQwertyConfig.normal.displayLabel
                    newAction = KeyAction.Text(newQwertyConfig.normal.output)
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = emptyMap()
                } else if (isCircular) {
                    newKeyType = KeyType.CIRCULAR_FLICK
                    newLabel = binding.keyLabelEdittext.text.toString()
                    val tapOutput = currentCircularFlickMaps
                        .firstOrNull()
                        ?.firstOrNull { it.direction == CircularFlickDirection.TAP }
                        ?.output
                        .orEmpty()
                    newAction = tapOutput
                        .takeIf { it.isNotBlank() }
                        ?.let { KeyAction.Text(it) }
                    newCircularFlickMaps = currentCircularFlickMaps.map { items ->
                        items
                            .mapNotNull { item ->
                                val action = CircularFlickSlotActionMapper.toFlickAction(
                                    actionType = item.actionType,
                                    output = item.output
                                ) ?: return@mapNotNull null
                                item.direction to action
                            }
                            .toMap()
                    }.ifEmpty {
                        listOf(emptyMap())
                    }
                    newFlickMap = emptyMap()
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = emptyMap()
                } else if (isFlickLongPress) {
                    newKeyType = KeyType.FLICK_LONG_PRESS

                    val tapOutput = currentFlickLongPressItems
                        .firstOrNull { it.direction == TfbiFlickDirection.TAP }
                        ?.output
                        .orEmpty()
                    val configuredLabel = binding.keyLabelEdittext.text.toString().trim()
                    newLabel = configuredLabel.ifEmpty { tapOutput }
                    newAction = tapOutput
                        .takeIf { it.isNotBlank() }
                        ?.let { KeyAction.Text(it) }

                    newFlickMap = emptyMap()
                    newTwoStepMap = buildFlickLongPressOutputMap(currentFlickLongPressItems)
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = buildFlickLongPressOutputMap(
                        currentFlickLongPressHoldItems
                    )
                } else if (!isTwoStep) {
                    newLabel = binding.keyLabelEdittext.text.toString()
                    val activeFlickItems = if (selectedTextInputBehavior == KeyTextInputBehavior.TOGGLE) {
                        currentToggleFlickItems
                    } else {
                        currentFlickItems
                    }
                    if (selectedTextInputBehavior == KeyTextInputBehavior.TOGGLE &&
                        activeFlickItems.any { it.output.isNotEmpty() && it.output.length != 1 }
                    ) return
                    val tapOutput = activeFlickItems
                        .firstOrNull { it.direction == FlickDirection.TAP }
                        ?.output
                        .orEmpty()
                    val nonTapFlickItems = activeFlickItems
                        .filter { it.direction != FlickDirection.TAP && it.output.isNotEmpty() }
                    newKeyType = if (
                        selectedTextInputBehavior != KeyTextInputBehavior.TOGGLE &&
                        originalKey.keyType == KeyType.NORMAL &&
                        nonTapFlickItems.isEmpty() &&
                        currentLongPressFlickItems.none { it.output.isNotEmpty() }
                    ) {
                        KeyType.NORMAL
                    } else {
                        KeyType.PETAL_FLICK
                    }
                    newAction = tapOutput
                        .takeIf { it.isNotBlank() }
                        ?.let { KeyAction.Text(it) }
                    newFlickMap = if (newKeyType == KeyType.NORMAL) {
                        emptyMap()
                    } else {
                        activeFlickItems
                        .filter { it.output.isNotEmpty() }
                        .associate { it.direction to FlickAction.Input(it.output) }
                    }
                    newLongPressFlickMap = currentLongPressFlickItems
                        .filter { it.output.isNotEmpty() }
                        .associate { it.direction to it.output }
                    newTwoStepLongPressMap = emptyMap()
                } else {
                    newKeyType = KeyType.TWO_STEP_FLICK

                    // Build nested map from 17 items
                    val base =
                        currentTwoStepItems.firstOrNull { it.first == TfbiFlickDirection.TAP && it.second == TfbiFlickDirection.TAP }
                            ?.output.orEmpty()
                    val configuredLabel = binding.keyLabelEdittext.text.toString().trim()
                    newLabel = configuredLabel.ifEmpty { base }
                    newAction = base
                        .takeIf { it.isNotBlank() }
                        ?.let { KeyAction.Text(it) }

                    newTwoStepMap = buildTwoStepOutputMap(
                        items = currentTwoStepItems,
                        includeBaseFallback = true
                    )
                    newLongPressFlickMap = emptyMap()
                    newTwoStepLongPressMap = buildTwoStepOutputMap(
                        items = currentTwoStepLongPressItems,
                        includeBaseFallback = false
                    )
                }
            }
        }

        val selectedDoubleTapAction = selectedDoubleTapDisplayAction()
            ?.action
            ?.takeIf { isSpecial }
        val resolvedDoubleTapAction = when (selectedDoubleTapAction) {
            is KeyAction.MoveToCustomKeyboard -> {
                val stableId = selectedDoubleTapTargetStableId
                    ?.takeIf { id -> customKeyboardTargets.any { it.stableId == id } }
                    ?: return
                KeyAction.MoveToCustomKeyboard(stableId)
            }
            is KeyAction.VoiceInput -> KeyAction.VoiceInput(selectedDoubleTapVoiceInputType)
            else -> selectedDoubleTapAction
        }
        val newDoubleTapBinding = resolvedDoubleTapAction
            ?.takeIf { isSpecial }
            ?.let {
            DoubleTapBinding(
                action = it,
                policy = automaticDoubleTapPolicy(
                    normalAction = newAction,
                    doubleTapAction = it
                )
            )
        }
        if (newAction is KeyAction.VoiceInput || newDoubleTapBinding?.action is KeyAction.VoiceInput ||
            newLongPressAction is KeyAction.VoiceInput ||
            (newKeyType in setOf(KeyType.MIXED_FLICK, KeyType.CROSS_FLICK) && newFlickMap.values.any {
                (it as? FlickAction.Action)?.action is KeyAction.VoiceInput
            })
        ) {
            val hasPermission = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                requestRecordAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        val savedIconRef = selectedIconRef?.takeIf { isSpecial }
        val updatedKey = originalKey.copy(
            label = newLabel,
            keyType = newKeyType,
            isSpecialKey = isSpecial,
            action = newAction,
            // IMPORTANT: special flick should still be flickable (KeyType != NORMAL)
            isFlickable = newKeyType !in setOf(KeyType.NORMAL, KeyType.QWERTY),
            qwertyConfig = newQwertyConfig,
            popupMapConfig = freeFlickDraft?.takeIf { newKeyType == KeyType.FREE_FLICK },
            drawableResId = newDrawableResId,
            icon = savedIconRef,
            rowSpan = if (isFlexibleSizeEditing) {
                currentRowSpanUnits.toCellSpanCeilFromGridUnits()
            } else {
                currentRowSpan
            },
            colSpan = if (isFlexibleSizeEditing) {
                currentColumnSpanUnits.toCellSpanCeilFromGridUnits()
            } else {
                currentColSpan
            },
            specialKeyColorStyle = if (isSpecial) {
                selectedSpecialKeyColorStyle()
            } else {
                SpecialKeyColorStyle.SPECIAL
            },
            doubleTapBinding = newDoubleTapBinding,
            longPressAction = newLongPressAction,
            textInputBehavior = if (
                !isSpecial &&
                newKeyType == KeyType.PETAL_FLICK &&
                selectedTextInputBehavior == KeyTextInputBehavior.TOGGLE
            ) {
                KeyTextInputBehavior.TOGGLE
            } else {
                KeyTextInputBehavior.NORMAL
            }
        )

        val updated = viewModel.updateKeyAndMappings(
            updatedKey,
            newFlickMap,
            newTwoStepMap,
            newLongPressFlickMap,
            newTwoStepLongPressMap,
            newCircularFlickMaps,
            flexibleRowSpanUnits = currentRowSpanUnits.takeIf { isFlexibleSizeEditing },
            flexibleColumnSpanUnits = currentColumnSpanUnits.takeIf { isFlexibleSizeEditing }
        )
        if (updated) {
            didSaveKey = true
            val selectedUserPath = savedIconRef
                ?.takeIf { it.type == KeyIconType.USER_IMAGE_FILE }
                ?.value
            if (originalIconRef?.type == KeyIconType.USER_IMAGE_FILE &&
                originalIconRef?.value != selectedUserPath
            ) {
                deleteUserIconFile(originalIconRef?.value)
            }
            pendingUserIconPaths
                .filter { it != selectedUserPath }
                .forEach { deleteUserIconFile(it) }
            pendingUserIconPaths.clear()
            findNavController().popBackStack()
        }
    }


    override fun onSaveInstanceState(outState: Bundle) {
        editingKeyIdentifier?.let {
            outState.putString(STATE_EDITING_KEY, it)
            if (isEditingSpecialKey) {
                outState.putString(
                    STATE_LONG_PRESS_ACTION,
                    KeyActionMapper.fromKeyAction(longPressAction)
                        ?: (longPressAction as? KeyAction.MoveToCustomKeyboard)?.stableId
                )
                outState.putString(STATE_SINGLE_VOICE_INPUT_TYPE, selectedSingleVoiceInputType.name)
                outState.putString(STATE_DOUBLE_TAP_VOICE_INPUT_TYPE, selectedDoubleTapVoiceInputType.name)
            }
        }
        freeFlickDraft?.let { outState.putString("freeFlickDraft", PopupKeyConfigCodec.encode(it)) }
        if (_binding != null) {
            outState.putInt(STATE_KEY_TYPE, binding.keyTypeChipGroup.checkedChipId)
            mixedFlickDraft?.let { outState.putBundle(STATE_MIXED_FLICK, it.toBundle()) }
        }
        if (_binding != null && freeFlickDraft != null) {
            outState.putInt("freeFlickInputStyle", binding.inputStyleChipGroup.checkedChipId)
        }
        if (_binding != null && binding.keyTypeChipGroup.checkedChipId == R.id.chip_normal &&
            binding.inputStyleChipGroup.checkedChipId == R.id.chip_qwerty) {
            outState.putString("qwertyDraft", QwertyKeyConfigCodec.encode(binding.qwertyKeyEditor.config))
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        _binding?.apply {
            flickGridEditorView.onCellSelected = null
            qwertyKeyEditor.onChanged = null
            circularFlickMappingsRecyclerView.adapter = null
            spinnerCircularMap.adapter = null
            keyActionSpinner.setAdapter(null)
            doubleTapActionSpinner.setAdapter(null)
            longPressActionSpinner.setAdapter(null)
            specialFlickMappingsRecyclerView.setAdapter(null)
            customKeyboardTargetSpinner.setAdapter(null)
            mixedFlickTargetSpinner.setAdapter(null)
            doubleTapTargetSpinner.setAdapter(null)
            longPressTargetSpinner.setAdapter(null)
            voiceInputTypeSpinner.setAdapter(null)
            mixedFlickVoiceInputTypeSpinner.setAdapter(null)
            doubleTapVoiceInputTypeSpinner.setAdapter(null)
            longPressVoiceInputTypeSpinner.setAdapter(null)
            voiceInputTypeSpinner.onItemClickListener = null
            mixedFlickVoiceInputTypeSpinner.onItemClickListener = null
            doubleTapVoiceInputTypeSpinner.onItemClickListener = null
            longPressVoiceInputTypeSpinner.onItemClickListener = null
        }
        _customKeyboardTargetAdapter = null
        _mixedFlickTargetAdapter = null
        _doubleTapTargetAdapter = null
        _longPressTargetAdapter = null
        _voiceInputTypeAdapter = null
        _mixedFlickVoiceInputTypeAdapter = null
        _doubleTapVoiceInputTypeAdapter = null
        _longPressVoiceInputTypeAdapter = null
        _circularFlickAdapter = null
        _circularMapAdapter = null
        super.onDestroyView()
        if (!didSaveKey) {
            pendingUserIconPaths.forEach { deleteUserIconFile(it) }
            pendingUserIconPaths.clear()
        }
        viewModel.doneNavigatingToKeyEditor()

        qwertyDraftInitialized = false
        _binding = null
    }
}
