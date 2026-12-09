package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui

import android.app.Activity
import android.content.DialogInterface
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.checkbox.MaterialCheckBox
import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.SpacerItem
import com.kazumaproject.custom_keyboard.data.deletedKeySlot
import com.kazumaproject.custom_keyboard.data.isDeletedKeySlot
import com.kazumaproject.custom_keyboard.data.usesFlexiblePlacement
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.database.KeyboardLayoutDao
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.placement.GridSpan
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.placement.InsertionPolicy
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.placement.InsertionTarget
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.view.EditableFlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyboardEditorBinding
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardEditorFragmentUiRobolectricTest {

    @Test
    fun tenKeyTemplateUiVisibility_hidesFlexibleControlsAndShowsGridControls() {
        val binding = inflateBinding()
        val layout = KeyboardDefaultLayouts.createNumberTemplateLayout()

        applyKeyboardEditorCapabilityVisibility(binding, keyboardEditorCapabilities(layout))

        assertFalse(binding.placementSizeControlsGroup.isVisible)
        assertFalse(binding.insertDirectionPanel.isVisible)
        assertTrue(binding.rowControlsGroup.isVisible)
        assertTrue(binding.columnControlsGroup.isVisible)
    }

    @Test
    fun tenKeyWithSpacerUiVisibility_isNotTreatedAsQwertyFlexibleUi() {
        val binding = inflateBinding()
        val tenKey = KeyboardDefaultLayouts.createNumberTemplateLayout()
        val layout = tenKey.copy(
            items = tenKey.items + SpacerItem("number_template_spacer", GridPlacement(8, 0, 2, 2)),
            rowUnitCount = 10,
            rowCount = 5
        )
        assertTrue(layout.usesFlexiblePlacement())

        applyKeyboardEditorCapabilityVisibility(binding, keyboardEditorCapabilities(layout))

        assertFalse(binding.placementSizeControlsGroup.isVisible)
        assertFalse(binding.insertDirectionPanel.isVisible)
        assertTrue(binding.rowControlsGroup.isVisible)
        assertTrue(binding.columnControlsGroup.isVisible)
    }

    @Test
    fun qwertyTemplateUiVisibility_showsFlexibleControlsAndHidesGridControls() {
        val binding = inflateBinding()
        val layout = KeyboardDefaultLayouts.createQwertyTemplateLayout()

        applyKeyboardEditorCapabilityVisibility(binding, keyboardEditorCapabilities(layout))

        assertTrue(binding.placementSizeControlsGroup.isVisible)
        assertTrue(binding.insertDirectionPanel.isVisible)
        assertFalse(binding.rowControlsGroup.isVisible)
        assertFalse(binding.columnControlsGroup.isVisible)
    }

    @Test
    fun deleteSelectedButtonState_keyAndSpacerSelectionEnableDeletion() {
        val binding = inflateBinding()
        val viewModel = viewModel()
        viewModel.applyTemplate(KeyboardDefaultLayouts.createQwertyTemplateLayout())

        assertFalse(viewModel.onKeyTappedForSelectionOrEdit("qwerty_key_q"))
        val keyState = viewModel.uiState.value
        applyKeyboardEditorDeleteSelectionState(binding, keyState, isPlacementMode = false)
        assertEquals("qwerty_key_q", keyState.selectedItemId)
        assertTrue(keyState.hasDeletableSelection())
        assertTrue(binding.buttonDeleteSelectedItem.isEnabled)

        val spacer = keyState.layout.items.filterIsInstance<SpacerItem>().first()
        viewModel.onSpacerTapped(spacer.id)
        val spacerState = viewModel.uiState.value
        applyKeyboardEditorDeleteSelectionState(binding, spacerState, isPlacementMode = false)
        assertEquals(spacer.id, spacerState.selectedItemId)
        assertTrue(spacerState.hasDeletableSelection())
        assertTrue(binding.buttonDeleteSelectedItem.isEnabled)
    }

    @Test
    fun editorLayout_hasNoUndoDeleteControlThatCanShiftButtons() {
        val binding = inflateBinding()

        val undoControlId = binding.root.resources.getIdentifier(
            "button_undo_delete",
            "id",
            binding.root.context.packageName
        )
        assertEquals(0, undoControlId)
    }

    @Test
    fun deletedKeySlotUi_showsAddButtonAtEmptyPosition() {
        val binding = inflateBinding()
        val listener = mock(EditableFlickKeyboardView.OnKeyEditListener::class.java)
        binding.flickKeyboardView.setOnKeyEditListener(listener)
        val slot = deletedKeySlot("slot", GridPlacement(0, 0, 2, 2))
        val layout = KeyboardDefaultLayouts.createNumberTemplateLayout().copy(
            keys = emptyList(),
            items = listOf(slot),
            columnCount = 1,
            rowCount = 1,
            columnUnitCount = 2,
            rowUnitCount = 2
        )
        assertFalse(layout.usesFlexiblePlacement())

        binding.flickKeyboardView.setKeyboard(layout)

        val addButton = binding.flickKeyboardView.findViewWithTag<View>("deleted-key-slot:${slot.id}")
        assertEquals(View.VISIBLE, addButton.visibility)
        assertEquals(
            binding.root.context.getString(R.string.editor_add_key_to_empty_slot),
            addButton.contentDescription
        )
        assertTrue(addButton.performClick())
        verify(listener).onDeletedKeySlotSelected(slot.id)
    }

    @Test
    fun qwertyKeyTap_usesVacatedEnterPositionBesideDeletedSpace() {
        assertPlacementAtDeletedEnter(InsertionPolicy.PreferHorizontal, isKey = true)
    }

    @Test
    fun qwertySpacerTap_usesVacatedEnterPositionBesideDeletedSpace() {
        assertPlacementAtDeletedEnter(InsertionPolicy.PreferVertical, isKey = false)
    }

    private fun assertPlacementAtDeletedEnter(policy: InsertionPolicy, isKey: Boolean) {
        val editor = viewModel()
        editor.applyTemplate(KeyboardDefaultLayouts.createQwertyTemplateLayout())
        for (id in listOf("qwerty_space", "qwerty_enter")) {
            editor.selectItem(id)
            assertTrue(editor.deleteSelectedItem())
        }
        val deleted = editor.uiState.value.layout
        val slots = deleted.items.filterIsInstance<SpacerItem>().filter { it.isDeletedKeySlot() }
        assertEquals(2, slots.size)
        val enter = slots.single { it.placement.columnUnits == 16 }
        if (isKey) {
            editor.enterNewKeyPlacementMode(GridSpan(2, 2), policy)
        } else {
            editor.enterSpacerPlacementMode(GridSpan(2, 2), policy)
        }

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val binding = inflateBinding()
        activity.setContentView(binding.root)
        val grid = binding.flickKeyboardView
        val unusedCallbacks = mock(EditableFlickKeyboardView.OnKeyEditListener::class.java)
        grid.setOnKeyEditListener(object : EditableFlickKeyboardView.OnKeyEditListener by unusedCallbacks {
            override fun onPlacementTapTarget(target: InsertionTarget) = editor.holdPlacementCursorFromTap(target)
        })
        grid.setKeyboard(deleted, placementMode = true, insertionPolicy = policy)
        val button = grid.findViewWithTag<View>("deleted-key-slot:${enter.id}")
        button.layout(0, 0, 100, 50)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 1, action, 2f, 25f, 0)
            button.dispatchTouchEvent(event)
            event.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(deleted, editor.uiState.value.layout)
        val insertedId = editor.uiState.value.previewInsertedItemId
        assertTrue(editor.confirmPlacementPreview())
        val placed = editor.uiState.value.layout
        val inserted = placed.items.single { it.id == insertedId }
        assertEquals(GridPlacement(6, 16, 2, 2), inserted.placement)
        assertEquals(isKey, inserted is KeyItem)
        assertEquals(deleted.items.toSet() - enter, placed.items.toSet() - inserted)
        assertEquals(deleted.columnUnitCount, placed.columnUnitCount)
        assertEquals(deleted.rowUnitCount, placed.rowUnitCount)
    }

    @Test
    fun tappingUnusedPartOfWideSlot_keepsTargetWhenPreviewIsDrawn() {
        val editor = viewModel()
        editor.applyTemplate(KeyboardDefaultLayouts.createQwertyTemplateLayout())
        editor.selectItem("qwerty_space")
        assertTrue(editor.deleteSelectedItem())
        editor.enterOneKeyPlacementMode()
        editor.holdPlacementCursorFromTap(InsertionTarget.AfterItem("qwerty_switch_next_ime"))
        assertTrue(editor.confirmPlacementPreview())
        editor.enterSpacerPlacementMode(GridSpan(2, 2))

        val grid = EditableFlickKeyboardView(themedContext())
        fun render() {
            val state = editor.uiState.value
            grid.setKeyboard(
                state.layout, placementMode = true, placementCursor = state.placementCursor,
                placementSpan = state.placementSpan, previewLayout = state.previewLayout
            )
            grid.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY)
            )
            grid.layout(0, 0, 400, 160)
        }
        val unusedCallbacks = mock(EditableFlickKeyboardView.OnKeyEditListener::class.java)
        grid.setOnKeyEditListener(object : EditableFlickKeyboardView.OnKeyEditListener by unusedCallbacks {
            override fun onPlacementPointerTarget(target: InsertionTarget) {
                editor.updatePlacementCursorFromPointer(target)
                render()
            }
            override fun onPlacementTapTarget(target: InsertionTarget) = editor.holdPlacementCursorFromTap(target)
        })
        render()
        // Near the upper edge of the vacant bottom row, where hitting the preview
        // instead of the committed layout would request insertion of a whole row.
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 1, action, 102f, 122f, 0)
            grid.dispatchTouchEvent(event)
            event.recycle()
        }
        val insertedId = editor.uiState.value.previewInsertedItemId
        assertTrue(editor.confirmPlacementPreview())
        val layout = editor.uiState.value.layout
        assertEquals(GridPlacement(6, 5, 2, 2), layout.items.single { it.id == insertedId }.placement)
        assertEquals(8, layout.rowUnitCount)
    }

    @Test
    fun deletionDialogSpecs_warnForEveryTargetAndOnlyButtonHasSessionOptOut() {
        val rowSpec = keyboardEditorDeletionDialogSpec(KeyboardEditorDeletionTarget.ROW)
        val columnSpec = keyboardEditorDeletionDialogSpec(KeyboardEditorDeletionTarget.COLUMN)
        val buttonSpec = keyboardEditorDeletionDialogSpec(KeyboardEditorDeletionTarget.BUTTON)

        assertEquals(R.string.editor_delete_row_confirmation_title, rowSpec.titleRes)
        assertEquals(R.string.editor_delete_column_confirmation_title, columnSpec.titleRes)
        assertEquals(R.string.editor_delete_button_confirmation_title, buttonSpec.titleRes)
        assertFalse(rowSpec.showsButtonWarningOptOut)
        assertFalse(columnSpec.showsButtonWarningOptOut)
        assertTrue(buttonSpec.showsButtonWarningOptOut)
    }

    @Test
    fun buttonDeletionDialog_showsSessionOptOutAndAppliesItOnlyWhenConfirmed() {
        var deletionConfirmed = false
        var warningSuppressed = false
        val dialog = showKeyboardEditorDeletionConfirmationDialog(
            context = themedContext(),
            target = KeyboardEditorDeletionTarget.BUTTON,
            onDeletionConfirmed = { deletionConfirmed = true },
            onButtonWarningSuppressed = { warningSuppressed = true }
        )
        val optOut = dialog.window?.decorView
            ?.findViewWithTag<MaterialCheckBox>(BUTTON_DELETION_WARNING_OPT_OUT_TAG)

        assertEquals(
            themedContext().getString(R.string.editor_hide_button_delete_warning_during_editing),
            optOut?.text
        )
        requireNotNull(optOut).isChecked = true
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(deletionConfirmed)
        assertTrue(warningSuppressed)
    }

    @Test
    fun rowAndColumnDeletionDialogs_doNotShowButtonWarningOptOut() {
        listOf(
            KeyboardEditorDeletionTarget.ROW,
            KeyboardEditorDeletionTarget.COLUMN
        ).forEach { target ->
            val dialog = showKeyboardEditorDeletionConfirmationDialog(
                context = themedContext(),
                target = target,
                onDeletionConfirmed = {},
                onButtonWarningSuppressed = {}
            )

            assertNull(
                dialog.window?.decorView
                    ?.findViewWithTag<View>(BUTTON_DELETION_WARNING_OPT_OUT_TAG)
            )
            dialog.dismiss()
        }
    }

    private fun inflateBinding(): FragmentKeyboardEditorBinding {
        return FragmentKeyboardEditorBinding.inflate(LayoutInflater.from(themedContext()))
    }

    private fun themedContext(): ContextThemeWrapper =
        ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard
        )

    private fun viewModel(): KeyboardEditorViewModel =
        KeyboardEditorViewModel(KeyboardRepository(mock(KeyboardLayoutDao::class.java)))
}
