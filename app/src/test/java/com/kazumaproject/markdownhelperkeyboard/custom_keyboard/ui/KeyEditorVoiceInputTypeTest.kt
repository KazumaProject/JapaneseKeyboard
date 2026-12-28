package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.AutoCompleteTextView
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentHostCallback
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.VoiceInputType
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.adapter.SpecialFlickMappingItem
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyEditorBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyEditorVoiceInputTypeTest {

    @Test
    fun singleSpecialDoubleTapLongPressAndSpecialFlickShowAndUpdateVoiceType() {
        val (fragment, binding) = createEditor()
        val ctx = binding.root.context
        val voiceLabel = KeyActionMapper.getDisplayActions(ctx)
            .first { it.action is KeyAction.VoiceInput }.displayName
        val deleteLabel = KeyActionMapper.getDisplayActions(ctx)
            .first { it.action == KeyAction.Delete }.displayName
        val jaLabel = KeyActionMapper.displayNameForVoiceInputType(ctx, VoiceInputType.JAPANESE)
        val enLabel = KeyActionMapper.displayNameForVoiceInputType(ctx, VoiceInputType.ENGLISH)

        // Single special key
        binding.keyActionSpinner.setText(voiceLabel, false)
        assertTrue(binding.voiceInputTypeLayout.isVisible)
        binding.voiceInputTypeSpinner.select(jaLabel)
        assertEquals(
            VoiceInputType.JAPANESE,
            ReflectionHelpers.getField(fragment, "selectedSingleVoiceInputType")
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.settings_voice_ja_24px,
            ReflectionHelpers.callInstanceMethod<Int?>(fragment, "currentSpecialKeyActionFallbackIconResId")
        )

        // Switching away hides voice type selector
        binding.keyActionSpinner.setText(deleteLabel, false)
        assertFalse(binding.voiceInputTypeLayout.isVisible)
        binding.keyActionSpinner.setText(voiceLabel, false)
        assertTrue(binding.voiceInputTypeLayout.isVisible)

        // Double tap
        binding.doubleTapActionSpinner.setText(voiceLabel, false)
        assertTrue(binding.doubleTapVoiceInputTypeLayout.isVisible)
        binding.doubleTapVoiceInputTypeSpinner.select(enLabel)
        assertEquals(
            VoiceInputType.ENGLISH,
            ReflectionHelpers.getField(fragment, "selectedDoubleTapVoiceInputType")
        )
        binding.doubleTapActionSpinner.setText(deleteLabel, false)
        assertFalse(binding.doubleTapVoiceInputTypeLayout.isVisible)

        // Long press
        binding.longPressActionSpinner.select(voiceLabel)
        assertTrue(binding.longPressVoiceInputTypeLayout.isVisible)
        binding.longPressVoiceInputTypeSpinner.select(enLabel)
        assertEquals(
            KeyAction.VoiceInput(VoiceInputType.ENGLISH),
            ReflectionHelpers.getField(fragment, "longPressAction")
        )
        binding.longPressActionSpinner.select(deleteLabel)
        assertFalse(binding.longPressVoiceInputTypeLayout.isVisible)

        // Save instance state preserves single & double-tap voice types
        val saved = Bundle()
        ReflectionHelpers.setField(fragment, "editingKeyIdentifier", "voice-key")
        fragment.onSaveInstanceState(saved)
        assertEquals(VoiceInputType.JAPANESE.name, saved.getString("singleVoiceInputType"))
        assertEquals(VoiceInputType.ENGLISH.name, saved.getString("doubleTapVoiceInputType"))

        // Special flick: per-direction voice types shown directly below the flick action dropdown
        binding.specialCategoryChipGroup.check(R.id.chip_special_flick)
        binding.flickGridEditorView.onCellSelected?.invoke(CellMode.SpecialFlick(FlickDirection.TAP))
        binding.specialFlickMappingsRecyclerView.select(voiceLabel)
        assertFalse(binding.voiceInputTypeLayout.isVisible)
        assertTrue(binding.mixedFlickVoiceInputTypeLayout.isVisible)
        binding.mixedFlickVoiceInputTypeSpinner.select(jaLabel)

        binding.flickGridEditorView.onCellSelected?.invoke(CellMode.SpecialFlick(FlickDirection.UP))
        binding.specialFlickMappingsRecyclerView.select(voiceLabel)
        assertFalse(binding.voiceInputTypeLayout.isVisible)
        assertTrue(binding.mixedFlickVoiceInputTypeLayout.isVisible)
        binding.mixedFlickVoiceInputTypeSpinner.select(enLabel)

        @Suppress("UNCHECKED_CAST")
        val items = ReflectionHelpers.getField<List<SpecialFlickMappingItem>>(fragment, "currentSpecialFlickItems")
        assertEquals(VoiceInputType.JAPANESE, items.voiceInputTypeForDirection(FlickDirection.TAP))
        assertEquals(VoiceInputType.ENGLISH, items.voiceInputTypeForDirection(FlickDirection.UP))
        assertEquals(
            com.kazumaproject.core.R.drawable.settings_voice_ja_24px,
            ReflectionHelpers.callInstanceMethod<Int?>(fragment, "currentSpecialKeyActionFallbackIconResId")
        )
    }

    @Test
    fun onDestroyViewClearsAllVoiceTypeSpinnerAdapters() {
        val (fragment, binding) = createEditor()
        val mockViewModel = org.mockito.Mockito.mock(KeyboardEditorViewModel::class.java)
        ReflectionHelpers.setField(
            fragment,
            "viewModel\$delegate",
            lazy { mockViewModel }
        )

        fragment.onDestroyView()

        assertNull(binding.voiceInputTypeSpinner.adapter)
        assertNull(binding.mixedFlickVoiceInputTypeSpinner.adapter)
        assertNull(binding.doubleTapVoiceInputTypeSpinner.adapter)
        assertNull(binding.longPressVoiceInputTypeSpinner.adapter)
        assertNull(ReflectionHelpers.getField(fragment, "_voiceInputTypeAdapter"))
        assertNull(ReflectionHelpers.getField(fragment, "_mixedFlickVoiceInputTypeAdapter"))
        assertNull(ReflectionHelpers.getField(fragment, "_doubleTapVoiceInputTypeAdapter"))
        assertNull(ReflectionHelpers.getField(fragment, "_longPressVoiceInputTypeAdapter"))
        assertNull(binding.voiceInputTypeSpinner.onItemClickListener)
        assertNull(binding.mixedFlickVoiceInputTypeSpinner.onItemClickListener)
        assertNull(binding.doubleTapVoiceInputTypeSpinner.onItemClickListener)
        assertNull(binding.longPressVoiceInputTypeSpinner.onItemClickListener)
    }

    private fun createEditor(): Pair<KeyEditorFragment, FragmentKeyEditorBinding> {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val binding = FragmentKeyEditorBinding.inflate(LayoutInflater.from(context))
        val fragment = KeyEditorFragment()
        val host = object : FragmentHostCallback<Any>(context, Handler(Looper.getMainLooper()), 0) {
            override fun onGetHost(): Any = this
        }
        ReflectionHelpers.setField(fragment, "mHost", host)
        ReflectionHelpers.setField(fragment, "_binding", binding)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "setupGridEditor")
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "setupUIListeners")
        binding.keyTypeChipGroup.check(R.id.chip_special)
        binding.specialCategoryChipGroup.check(R.id.chip_special_single)
        return fragment to binding
    }

    private fun AutoCompleteTextView.select(label: String) {
        val position = (0 until adapter.count).first { adapter.getItem(it) == label }
        onItemClickListener.onItemClick(null, null, position, position.toLong())
    }
}
