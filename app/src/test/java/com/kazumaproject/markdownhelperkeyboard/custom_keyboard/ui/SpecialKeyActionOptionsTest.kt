package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.DisplayActionUi
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyEditorBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpecialKeyActionOptionsTest {
    @Test
    fun categoriesAndKeyboardActionsHavePredictableOrder() {
        val actions = KeyActionMapper.getDisplayActions(ApplicationProvider.getApplicationContext())
            .map { DisplayActionUi(it.displayName, it.action, it.iconResId) }
        val options = groupedSpecialKeyActionOptions(actions) { it.name }
        assertEquals(SpecialKeyActionCategory.entries.map { it.name },
            options.filter { it.isHeader }.map { it.label })
        val keyboardHeader = options.indexOfFirst { it.label == SpecialKeyActionCategory.KEYBOARD.name }
        val keyboardActions = options.drop(keyboardHeader + 1).takeWhile { !it.isHeader }
        assertEquals(listOf(
            KeyAction.SwitchToKanaLayout, KeyAction.SwitchToEnglishLayout,
            KeyAction.SwitchToNumberLayout, KeyAction.ShowEmojiKeyboard,
            KeyAction.MoveCustomKeyboardTab, KeyAction.MoveToCustomKeyboard(""),
            KeyAction.SwitchToNextIme
        ), keyboardActions.map { it.action?.action })
        val editHeader = options.indexOfFirst { it.label == SpecialKeyActionCategory.EDIT_AND_OTHER.name }
        assertEquals(listOf(KeyAction.Cut, KeyAction.Copy, KeyAction.Paste, KeyAction.SelectAll),
            options.drop(editHeader + 1).take(4).map { it.action?.action })
        assertEquals(KeyAction.DoNothing, options.last().action?.action)
        for (category in listOf(SpecialKeyActionCategory.INPUT,
            SpecialKeyActionCategory.DELETE_AND_CURSOR, SpecialKeyActionCategory.TEXT_AND_MODE)) {
            val header = options.indexOfFirst { it.label == category.name }
            val actual = options.drop(header + 1).takeWhile { !it.isHeader }.mapNotNull { it.action }
            assertEquals(actions.filter { it in actual }, actual)
        }
    }

    @Test
    fun everyAvailableActionAppearsOnceUnderASelectableCategory() {
        val actions = KeyActionMapper.getDisplayActions(ApplicationProvider.getApplicationContext())
            .map { DisplayActionUi(it.displayName, it.action, it.iconResId) }

        val options = groupedSpecialKeyActionOptions(actions) { it.name }

        assertEquals(actions.toSet(), options.mapNotNull { it.action }.toSet())
        assertEquals(actions.size, options.count { it.action != null })
        assertEquals(SpecialKeyActionCategory.entries.size, options.count { it.isHeader })
        assertTrue(options.first().isHeader)
        assertTrue(options.filter { it.isHeader }.all { it.action == null })
        assertFalse(options.first { it.action?.action == KeyAction.Convert }.isHeader)
    }

    @Test
    fun categoryHeaderCannotBeSelectedAsAnAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val action = DisplayActionUi("Convert", KeyAction.Convert, null)
        val options = groupedSpecialKeyActionOptions(listOf(action)) { it.name }

        val adapter = SpecialKeyActionDropdownAdapter(context, options)

        assertFalse(adapter.isEnabled(0))
        assertTrue(adapter.isEnabled(1))
        assertTrue(adapter.getItemViewType(0) != adapter.getItemViewType(1))
        assertEquals(action, options[1].action)

        val parent = FrameLayout(context)
        val header = adapter.getView(0, null, parent)
        val item = adapter.getView(1, null, parent) as TextView
        assertTrue(header is MaterialTextView)
        assertTrue((header as MaterialTextView).textSize < item.textSize)
        val indent = (16 * context.resources.displayMetrics.density).roundToInt()
        assertEquals(indent, item.paddingStart - header.paddingStart)
    }

    @Test
    fun clipboardAndSelectionActionsShareTheEditCategory() {
        val actions = KeyActionMapper.getDisplayActions(ApplicationProvider.getApplicationContext())
            .map { DisplayActionUi(it.displayName, it.action, it.iconResId) }

        val options = groupedSpecialKeyActionOptions(actions) { it.name }
        val editActions = options
            .filter { !it.isHeader && it.action?.action in setOf(
                KeyAction.Cut,
                KeyAction.Copy,
                KeyAction.Paste,
                KeyAction.SelectAll
            ) }

        assertEquals(
            setOf(KeyAction.Cut, KeyAction.Copy, KeyAction.Paste, KeyAction.SelectAll),
            editActions.mapNotNull { it.action?.action }.toSet()
        )
        assertEquals(
            setOf(SpecialKeyActionCategory.EDIT_AND_OTHER.name),
            editActions.map { selected ->
                options.takeWhile { it != selected }.last { it.isHeader }.label
            }.toSet()
        )
    }

    @Test
    fun dropdownAdapterIgnoresTextFilteringAndKeepsPositionsAligned() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val actions = KeyActionMapper.getDisplayActions(context)
            .map { DisplayActionUi(it.displayName, it.action, it.iconResId) }
        val options = listOf(SpecialKeyActionOption("None")) +
            groupedSpecialKeyActionOptions(actions) { it.name }
        val adapter = SpecialKeyActionDropdownAdapter(context, options)

        adapter.filter.filter("End")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(options.size, adapter.count)
        val parent = FrameLayout(context)
        val endIndex = options.indexOfFirst { it.action?.action == KeyAction.End }
        val cursorLeftIndex = options.indexOfFirst { it.action?.action == KeyAction.MoveCursorLeft }
        assertTrue(endIndex > 0)
        assertTrue(cursorLeftIndex > 0)
        assertEquals(options[0], adapter.optionAt(0))
        assertEquals(options[endIndex], adapter.optionAt(endIndex))
        assertEquals(options[cursorLeftIndex], adapter.optionAt(cursorLeftIndex))
        assertEquals(options[cursorLeftIndex].label, adapter.getItem(cursorLeftIndex))
        assertFalse(adapter.isEnabled(1))
        assertTrue(adapter.isEnabled(endIndex))
        assertTrue(adapter.isEnabled(cursorLeftIndex))
        assertTrue(adapter.getView(1, null, parent) is MaterialTextView)
        assertEquals(
            options[cursorLeftIndex].label,
            (adapter.getView(cursorLeftIndex, null, parent) as TextView).text.toString()
        )
    }

    @Test
    fun keyEditorRefreshTargetsDoesNotDuplicateLongPressEntriesAndOnDestroyViewClearsAdapters() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard
        )
        val binding = FragmentKeyEditorBinding.inflate(LayoutInflater.from(context))
        val fragment = KeyEditorFragment()
        val adapterFactory = {
            ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, mutableListOf<String>())
        }
        val customTargetAdapter = adapterFactory()
        val doubleTapTargetAdapter = adapterFactory()
        val mixedFlickTargetAdapter = adapterFactory()
        val longPressTargetAdapter = adapterFactory()

        val options = listOf(
            SpecialKeyActionOption("None"),
            SpecialKeyActionOption("End", DisplayActionUi("End", KeyAction.End, null))
        )
        binding.keyActionSpinner.setAdapter(SpecialKeyActionDropdownAdapter(context, options))
        binding.doubleTapActionSpinner.setAdapter(SpecialKeyActionDropdownAdapter(context, options))
        binding.longPressActionSpinner.setAdapter(SpecialKeyActionDropdownAdapter(context, options))
        binding.specialFlickMappingsRecyclerView.setAdapter(SpecialKeyActionDropdownAdapter(context, options))
        binding.customKeyboardTargetSpinner.setAdapter(customTargetAdapter)
        binding.doubleTapTargetSpinner.setAdapter(doubleTapTargetAdapter)
        binding.mixedFlickTargetSpinner.setAdapter(mixedFlickTargetAdapter)
        binding.longPressTargetSpinner.setAdapter(longPressTargetAdapter)
        binding.flickGridEditorView.onCellSelected = {}
        binding.qwertyKeyEditor.onChanged = {}

        ReflectionHelpers.setField(fragment, "_binding", binding)
        ReflectionHelpers.setField(fragment, "_customKeyboardTargetAdapter", customTargetAdapter)
        ReflectionHelpers.setField(fragment, "_doubleTapTargetAdapter", doubleTapTargetAdapter)
        ReflectionHelpers.setField(fragment, "_mixedFlickTargetAdapter", mixedFlickTargetAdapter)
        ReflectionHelpers.setField(fragment, "_longPressTargetAdapter", longPressTargetAdapter)
        ReflectionHelpers.setField(
            fragment,
            "customKeyboardTargets",
            listOf(
                CustomKeyboardLayout(
                    layoutId = 1L,
                    name = "FlexQWERTY",
                    columnCount = 10,
                    rowCount = 4,
                    isRomaji = true,
                    isDirectMode = false,
                    stableId = "flex-qwerty"
                )
            )
        )

        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "refreshCustomKeyboardTargetOptions",
            ReflectionHelpers.ClassParameter.from(String::class.java, null)
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            fragment,
            "refreshCustomKeyboardTargetOptions",
            ReflectionHelpers.ClassParameter.from(String::class.java, null)
        )
        assertEquals(1, longPressTargetAdapter.count)
        assertEquals("FlexQWERTY", longPressTargetAdapter.getItem(0))

        // Verify all dropdown adapters and view callbacks are detached in onDestroyView to avoid Context/View leaks.
        runCatching { fragment.onDestroyView() }
        assertNull(binding.keyActionSpinner.adapter)
        assertNull(binding.doubleTapActionSpinner.adapter)
        assertNull(binding.longPressActionSpinner.adapter)
        assertNull(binding.specialFlickMappingsRecyclerView.adapter)
        assertNull(binding.customKeyboardTargetSpinner.adapter)
        assertNull(binding.doubleTapTargetSpinner.adapter)
        assertNull(binding.mixedFlickTargetSpinner.adapter)
        assertNull(binding.longPressTargetSpinner.adapter)
        assertNull(binding.flickGridEditorView.onCellSelected)
        assertNull(binding.qwertyKeyEditor.onChanged)
    }
}
