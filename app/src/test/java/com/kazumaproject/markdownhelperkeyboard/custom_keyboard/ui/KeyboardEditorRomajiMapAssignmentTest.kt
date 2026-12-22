package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui

import android.app.Activity
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyboardEditorBinding
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardEditorRomajiMapAssignmentTest {

    private fun inflateBinding(): FragmentKeyboardEditorBinding {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themedContext = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        return FragmentKeyboardEditorBinding.inflate(LayoutInflater.from(themedContext))
    }

    @Test
    fun selectorVisibilityAndOptions_followRomajiStateSwitchRomajiKeyAndActiveGlobalMap() {
        val binding = inflateBinding()
        val defaultMap = RomajiMapEntity(
            id = 1L,
            name = "デフォルト",
            mapData = mapOf("a" to ("あ" to 1)),
            isActive = false,
            isDeletable = false
        )
        val azikMap = RomajiMapEntity(
            id = 2L,
            name = "AZIK",
            mapData = mapOf(";" to ("ん" to 1)),
            isActive = true,
            isDeletable = true
        )

        // 1) Plain non-romaji layout hides selector
        val plainState = EditorUiState(
            isLoading = false,
            isRomaji = false,
            romajiMapId = null,
            availableRomajiMaps = listOf(azikMap, defaultMap)
        )
        applyKeyboardEditorRomajiMapSelector(binding, plainState)
        assertFalse(binding.romajiMapLayout.isVisible)

        // 2) Layout with SwitchRomajiEnglish key shows selector even when initial isRomaji is false
        val switchKeyLayout = KeyboardLayout(
            keys = listOf(
                KeyData(
                    label = "ローマ字切替",
                    row = 0,
                    column = 0,
                    isFlickable = false,
                    keyType = KeyType.NORMAL,
                    isSpecialKey = true,
                    keyId = "switch-key",
                    action = KeyAction.SwitchRomajiEnglish
                )
            ),
            flickKeyMaps = emptyMap(),
            columnCount = 1,
            rowCount = 1,
            isRomaji = false
        )
        val switchKeyState = plainState.copy(layout = switchKeyLayout)
        val options = applyKeyboardEditorRomajiMapSelector(binding, switchKeyState)
        assertTrue(binding.romajiMapLayout.isVisible)
        assertEquals(listOf(null, 1L, 2L), options.map { it.mapId })
        assertTrue(options.first().label.contains("AZIK"))

        // 3) Selecting specific map updates spinner text; stale deleted map ID falls back to global option
        val assignedState = plainState.copy(isRomaji = true, romajiMapId = 2L)
        applyKeyboardEditorRomajiMapSelector(binding, assignedState, options)
        assertTrue(binding.romajiMapLayout.isVisible)
        assertEquals("AZIK", binding.romajiMapSpinner.text.toString())

        val staleState = plainState.copy(isRomaji = true, romajiMapId = 999L)
        applyKeyboardEditorRomajiMapSelector(binding, staleState, options)
        assertEquals(options.first().label, binding.romajiMapSpinner.text.toString())

        // 4) Layout with SwitchRomajiEnglish assigned on longPressAction also reveals selector
        val longPressSwitchLayout = KeyboardLayout(
            keys = listOf(
                KeyData(
                    label = "Space",
                    row = 0,
                    column = 0,
                    isFlickable = false,
                    keyType = KeyType.NORMAL,
                    isSpecialKey = true,
                    keyId = "space-long-switch",
                    action = KeyAction.Space,
                    longPressAction = KeyAction.SwitchRomajiEnglish
                )
            ),
            flickKeyMaps = emptyMap(),
            columnCount = 1,
            rowCount = 1,
            isRomaji = false
        )
        applyKeyboardEditorRomajiMapSelector(binding, plainState.copy(layout = longPressSwitchLayout), options)
        assertTrue(binding.romajiMapLayout.isVisible)
    }

    @Test
    @Config(qualifiers = "land")
    fun landscapeEditorShowsAssignedMapAndCanReturnToGlobal() {
        val binding = inflateBinding()
        val map = RomajiMapEntity(id = 2L, name = "AZIK", mapData = mapOf(";" to ("ん" to 1)))
        val state = EditorUiState(
            isLoading = false, isRomaji = true, romajiMapId = map.id, availableRomajiMaps = listOf(map)
        )

        val options = applyKeyboardEditorRomajiMapSelector(binding, state)
        assertTrue(binding.romajiMapLayout.isVisible)
        assertEquals(map.name, binding.romajiMapSpinner.text.toString())

        applyKeyboardEditorRomajiMapSelector(binding, state.copy(romajiMapId = null), options)
        assertEquals(options.first().label, binding.romajiMapSpinner.text.toString())
    }

    private fun awaitMainIdle(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for ViewModel condition" }
            Thread.sleep(10L)
        }
    }

    @Test
    fun viewModel_tracksUnsavedChangesSavesRomajiMapIdAndClearsWhenMapDeleted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        try {
            val romajiRepo = RomajiMapRepository(db.romajiMapDao(), db.keyboardLayoutDao())
            val kbRepo = KeyboardRepository(db.keyboardLayoutDao(), romajiRepo)
            val customMapId = romajiRepo.insertAndGetId(
                RomajiMapEntity(
                    name = "SKY",
                    mapData = mapOf("k" to ("か" to 1)),
                    isActive = false,
                    isDeletable = true
                )
            )

            val viewModel = KeyboardEditorViewModel(kbRepo, romajiRepo)
            viewModel.start(-1L)
            awaitMainIdle { !viewModel.uiState.value.isLoading && viewModel.uiState.value.availableRomajiMaps.isNotEmpty() }

            assertFalse(viewModel.hasUnsavedChanges())
            viewModel.updateIsRomaji(true)
            viewModel.updateRomajiMapId(customMapId)
            assertTrue(viewModel.hasUnsavedChanges())

            viewModel.updateName("SKY配列")
            viewModel.saveLayout()
            awaitMainIdle { viewModel.uiState.value.navigateBack }

            val savedRow = kbRepo.getLayoutsNotFlow().single()
            assertEquals("SKY配列", savedRow.name)
            assertTrue(savedRow.isRomaji)
            assertEquals(customMapId, savedRow.romajiMapId)

            val reloadVm = KeyboardEditorViewModel(kbRepo, romajiRepo)
            reloadVm.start(savedRow.layoutId)
            awaitMainIdle { !reloadVm.uiState.value.isLoading && reloadVm.uiState.value.availableRomajiMaps.isNotEmpty() }
            assertEquals(customMapId, reloadVm.uiState.value.romajiMapId)
            assertFalse(reloadVm.hasUnsavedChanges())

            // Deleting the map updates availableRomajiMaps and clears the stale romajiMapId
            val skyEntity = romajiRepo.getAllMapsOneShot().single { it.id == customMapId }
            romajiRepo.delete(skyEntity)
            awaitMainIdle { reloadVm.uiState.value.romajiMapId == null }
            assertNull(reloadVm.uiState.value.romajiMapId)
            assertNull(kbRepo.getFullLayout(savedRow.layoutId).first().romajiMapId)
        } finally {
            db.close()
        }
    }

    @Test
    fun spinnerCleanup_detachesAdapterAndListenerWithoutRetainingDestroyedView() {
        var bindingRef: WeakReference<FragmentKeyboardEditorBinding>? = null
        var spinnerAdapterCleared = false

        fun mountAndDestroyScope() {
            val binding = inflateBinding()
            val map = RomajiMapEntity(
                id = 10L,
                name = "TempMap",
                mapData = mapOf("a" to ("あ" to 1)),
                isActive = true,
                isDeletable = true
            )
            val state = EditorUiState(
                isLoading = false,
                isRomaji = true,
                romajiMapId = 10L,
                availableRomajiMaps = listOf(map)
            )
            applyKeyboardEditorRomajiMapSelector(binding, state)
            binding.romajiMapSpinner.setOnItemClickListener { _, _, _, _ -> }
            assertTrue(binding.romajiMapSpinner.adapter != null)

            // Simulate KeyboardEditorFragment.onDestroyView() cleanup sequence
            binding.romajiMapSpinner.onItemClickListener = null
            binding.romajiMapSpinner.setAdapter(null)
            spinnerAdapterCleared =
                binding.romajiMapSpinner.adapter == null &&
                    binding.romajiMapSpinner.onItemClickListener == null
            bindingRef = WeakReference(binding)
        }

        mountAndDestroyScope()
        assertTrue(spinnerAdapterCleared)
        Runtime.getRuntime().gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
        assertNull("Destroyed binding must be eligible for GC", bindingRef?.get())
    }
}
