package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Dialog
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.preference.PreferenceManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardInputModeState
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayoutWithInputMode
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FullKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.database.KeyboardLayoutDao
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewTarget
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardRomajiModeLifecycleRegressionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private lateinit var db: AppDatabase
    private lateinit var repository: KeyboardRepository
    private lateinit var service: IMEService
    private lateinit var binding: MainLayoutBinding

    private class GatedFullLayoutDao(
        private val delegate: KeyboardLayoutDao,
        private val gatedLayoutId: Long,
        private val gate: CompletableDeferred<Unit>,
    ) : KeyboardLayoutDao by delegate {
        override fun getFullLayoutById(id: Long): Flow<FullKeyboardLayout> {
            if (id != gatedLayoutId) return delegate.getFullLayoutById(id)
            return flow {
                gate.await()
                emit(delegate.getFullLayoutById(id).first())
            }
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        preferences.edit().clear().commit()
        AppPreference.init(context)
        AppPreference.remember_custom_keyboard_input_mode_preference = true

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = KeyboardRepository(db.keyboardLayoutDao())

        val inflater = LayoutInflater.from(ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard))
        binding = MainLayoutBinding.inflate(inflater)

        service = spy(
            IMEService().apply {
                appPreference = AppPreference
                keyboardRepository = repository
                Reflect.callInstanceMethod<Unit>(
                    this,
                    "attachBaseContext",
                    ClassParameter.from(Context::class.java, context)
                )
                Reflect.setField(this, "runtimeInputSharedPreferences", preferences)
                Reflect.setField(this, "listAdapter", FloatingCandidateListAdapter(10))
                Reflect.setField(this, "mainLayoutBinding", binding)
            }
        ).also { spied ->
            doReturn(mock<Dialog>()).whenever(spied).window
        }
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        if (::binding.isInitialized) {
            binding.keyboardViewOrNull?.cancelTenKeyScope()
        }
        if (::service.isInitialized) {
            listOf("scope", "ioScope", "localFontScope").forEach {
                Reflect.getField<CoroutineScope>(service, it).cancel()
            }
            Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        }
        if (::db.isInitialized) {
            db.close()
        }
        preferences.edit().clear().commit()
        Dispatchers.resetMain()
    }

    @Test
    fun closingInputViewBeforeAsyncRenderCompletesNeverPersistsFalseRomajiMode() = runTest {
        val gate = CompletableDeferred<Unit>()
        val romajiTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val layoutId = repository.saveLayout(romajiTemplate, "My Romaji", null)
        val savedLayout = repository.getLayoutsNotFlow().single { it.layoutId == layoutId }

        service.keyboardRepository = KeyboardRepository(
            GatedFullLayoutDao(db.keyboardLayoutDao(), layoutId, gate)
        )

        Reflect.setField(service, "customLayouts", listOf(savedLayout))
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))

        // Cold-start initial field value is false before selection.
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))

        // Selecting CUSTOM determines romaji mode synchronously without waiting for IO.
        Reflect.callInstanceMethod<Unit>(
            service,
            "showResolvedKeyboard",
            ClassParameter.from(KeyboardType::class.java, KeyboardType.CUSTOM)
        )
        assertEquals(TenKeyQWERTYMode.Custom, currentMode())
        assertTrue(
            "isCustomLayoutRomajiMode must be true immediately upon layout selection",
            Reflect.getField(service, "isCustomLayoutRomajiMode")
        )

        // Closing the IME view while full layout IO is still suspended must never persist false.
        service.onFinishInputView(true)
        assertNull(repository.getInputModeStateOneShot(layoutId))

        gate.complete(Unit)
        Reflect.getField<Job?>(service, "customKeyboardRenderJob")?.join()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(repository.getInputModeStateOneShot(layoutId))
    }

    @Test
    fun switchingFromNonRomajiToRomajiAndClosingBeforeIoNeverLeaksFalseToRomajiLayout() = runTest {
        val gate = CompletableDeferred<Unit>()
        val kanaTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = false,
            isDirectMode = true
        )
        val romajiTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val kanaId = repository.saveLayout(kanaTemplate, "Kana Direct", null)
        val romajiId = repository.saveLayout(romajiTemplate, "Romaji Normal", null)
        val layouts = repository.getLayoutsNotFlow()
        val kanaIndex = layouts.indexOfFirst { it.layoutId == kanaId }
        val romajiIndex = layouts.indexOfFirst { it.layoutId == romajiId }

        service.keyboardRepository = KeyboardRepository(
            GatedFullLayoutDao(db.keyboardLayoutDao(), romajiId, gate)
        )

        Reflect.setField(service, "customLayouts", layouts)
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Custom

        // Start on non-romaji direct layout.
        selectCustomTab(kanaIndex, CustomKeyboardSelectionReason.UserTabClick)
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertTrue(Reflect.getField(service, "isCustomLayoutDirectMode"))

        // Switch to romaji layout while its full layout IO is still blocked.
        selectCustomTab(romajiIndex, CustomKeyboardSelectionReason.UserTabClick)
        assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertFalse(Reflect.getField(service, "isCustomLayoutDirectMode"))

        // Closing before IO completes must not write kana's (false, true) to romaji layout.
        service.onFinishInputView(true)
        assertNull(repository.getInputModeStateOneShot(romajiId))

        gate.complete(Unit)
        Reflect.getField<Job?>(service, "customKeyboardRenderJob")?.join()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(repository.getInputModeStateOneShot(romajiId))
    }

    @Test
    fun explicitTogglePersistsInFifoOrderRestoresAndResetsAfterEditorSave() = runTest {
        val romajiTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val layoutId = repository.saveLayout(romajiTemplate, "Toggleable Romaji", null)
        val layout = repository.getLayoutsNotFlow().single { it.layoutId == layoutId }

        Reflect.setField(service, "customLayouts", listOf(layout))
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))
        Reflect.callInstanceMethod<Unit>(
            service,
            "showResolvedKeyboard",
            ClassParameter.from(KeyboardType::class.java, KeyboardType.CUSTOM)
        )
        assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))

        // Rapid toggles: true -> false -> true -> false; FIFO queue must persist final false.
        toggleRomaji()
        toggleRomaji()
        toggleRomaji()
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        awaitPendingModeWrites()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        val afterToggle = repository.getInputModeStateOneShot(layoutId)
        assertEquals(false, afterToggle?.lastRomajiMode)
        assertNull("Toggling romaji must not touch direct mode", afterToggle?.lastDirectMode)

        // Re-selecting with remember enabled restores persisted false.
        syncModesSnapshotFromDb()
        selectCustomTab(0, CustomKeyboardSelectionReason.InitialRestore)
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))

        // Toggling direct only writes direct and keeps romaji intact.
        toggleDirect()
        awaitPendingModeWrites()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        val afterDirect = repository.getInputModeStateOneShot(layoutId)
        assertEquals(false, afterDirect?.lastRomajiMode)
        assertEquals(true, afterDirect?.lastDirectMode)

        // Re-rendering the current layout (e.g., preference refresh) must not overwrite active session toggles.
        val flickView = binding.inflateCustomLayoutDefault()
        Reflect.callInstanceMethod<Unit>(
            service,
            "setCurrentCustomLayoutTo",
            ClassParameter.from(flickView::class.java, flickView)
        )
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertTrue(Reflect.getField(service, "isCustomLayoutDirectMode"))

        // Saving in editor resets persisted overrides so layout.isRomaji = true takes effect again.
        repository.saveLayout(romajiTemplate.copy(isRomaji = true, isDirectMode = false), "Toggleable Romaji", layoutId)
        val reloaded = repository.getLayoutsWithInputModesNotFlow()
        assertNull(reloaded.single().savedRomajiMode)
        assertNull(reloaded.single().savedDirectMode)

        Reflect.callInstanceMethod<Unit>(
            service,
            "mergeCustomKeyboardInputModesSnapshot",
            ClassParameter.from(List::class.java, reloaded)
        )
        Reflect.callInstanceMethod<Unit>(
            service,
            "onCustomKeyboardLayoutsChanged",
            ClassParameter.from(List::class.java, reloaded.map { it.layout })
        )
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertFalse(Reflect.getField(service, "isCustomLayoutDirectMode"))
    }

    @Test
    fun editorSaveSupersedesQueuedTogglesForTheSameLayout() = runTest {
        val template = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true, isDirectMode = false
        )
        val id = repository.saveLayout(template, "Queued toggles", null)
        val layouts = repository.getLayoutsNotFlow()
        Reflect.setField(service, "customLayouts", layouts)
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Custom
        selectCustomTab(0, CustomKeyboardSelectionReason.UserTabClick)

        // Hold the IO worker until the editor has committed a save with the same layout ID.
        val originalScope = Reflect.getField<CoroutineScope>(service, "ioScope")
        val queuedScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        Reflect.setField(service, "ioScope", queuedScope)
        try {
            toggleRomaji()
            toggleDirect()
            assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))
            assertTrue(Reflect.getField(service, "isCustomLayoutDirectMode"))
            runBlocking {
                repository.saveLayout(template, "Queued toggles", id)
                assertNull(repository.getInputModeStateOneShot(id))
                syncModesSnapshotFromDb()
            }
            awaitPendingModeWrites()
            assertNull(
                "Editor save must supersede older queued toggles",
                repository.getInputModeStateOneShot(id)
            )
            assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))
            assertFalse(Reflect.getField(service, "isCustomLayoutDirectMode"))

            // A later toggle remains valid even if a different layout is edited.
            val otherId = repository.saveLayout(template, "Other", null)
            toggleRomaji()
            runBlocking { repository.saveLayout(template, "Other", otherId) }
            awaitPendingModeWrites()
            assertEquals(false, repository.getInputModeStateOneShot(id)?.lastRomajiMode)
            assertNull(repository.getInputModeStateOneShot(id)?.lastDirectMode)
        } finally {
            queuedScope.cancel()
            Reflect.setField(service, "ioScope", originalScope)
        }
    }

    @Test
    fun toggleDoesNotPersistWhenRememberPreferenceIsOffOrDuringKeyboardTrial() = runTest {
        val romajiTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val layoutId = repository.saveLayout(romajiTemplate, "No Persist", null)
        val layout = repository.getLayoutsNotFlow().single { it.layoutId == layoutId }

        Reflect.setField(service, "customLayouts", listOf(layout))
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))
        Reflect.callInstanceMethod<Unit>(
            service,
            "showResolvedKeyboard",
            ClassParameter.from(KeyboardType::class.java, KeyboardType.CUSTOM)
        )

        // 1) Remember OFF -> toggle must not write to DB.
        AppPreference.remember_custom_keyboard_input_mode_preference = false
        toggleRomaji()
        awaitPendingModeWrites()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertNull(repository.getInputModeStateOneShot(layoutId))

        // 2) Remember ON but keyboardTrialTarget active -> toggle must not write to DB.
        AppPreference.remember_custom_keyboard_input_mode_preference = true
        Reflect.setField(
            service,
            "keyboardTrialTarget",
            KeyboardPreviewTarget(KeyboardType.CUSTOM, layout.stableId, layout.layoutId)
        )
        toggleRomaji()
        awaitPendingModeWrites()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        assertNull(repository.getInputModeStateOneShot(layoutId))
    }

    @Test
    fun unrelatedLayoutModeSnapshotUpdateDoesNotRevertActiveSessionToggle() = runTest {
        val templateA = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val templateB = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val idA = repository.saveLayout(templateA, "Layout A", null)
        val idB = repository.saveLayout(templateB, "Layout B", null)
        val layouts = repository.getLayoutsNotFlow()
        val indexA = layouts.indexOfFirst { it.layoutId == idA }

        Reflect.setField(service, "customLayouts", layouts)
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM))
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Custom

        // Remember OFF -> toggling A is temporary for the active session.
        AppPreference.remember_custom_keyboard_input_mode_preference = false
        selectCustomTab(indexA, CustomKeyboardSelectionReason.UserTabClick)
        assertTrue(Reflect.getField(service, "isCustomLayoutRomajiMode"))
        toggleRomaji()
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))

        // Updating another layout's persisted mode must NOT revert A's temporary toggle.
        repository.updateLastRomajiMode(idB, false)
        val beforeModes = Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(
            service,
            "customKeyboardInputModesByLayoutId"
        )
        syncModesSnapshotFromDb()
        val afterModes = Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(
            service,
            "customKeyboardInputModesByLayoutId"
        )
        service.syncActiveCustomKeyboardModesAfterSnapshotChange(beforeModes, afterModes)
        assertFalse(
            "Unrelated layout B mode change must not overwrite active layout A session toggle",
            Reflect.getField(service, "isCustomLayoutRomajiMode")
        )

        // When remember is ON and layout A's own saved mode is cleared (e.g., key-only editor save),
        // syncing the snapshot must restore layout A's default isRomaji=true.
        AppPreference.remember_custom_keyboard_input_mode_preference = true
        repository.updateLastRomajiMode(idA, false)
        syncModesSnapshotFromDb()
        selectCustomTab(indexA, CustomKeyboardSelectionReason.InitialRestore)
        assertFalse(Reflect.getField(service, "isCustomLayoutRomajiMode"))

        val beforeReset = Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(
            service,
            "customKeyboardInputModesByLayoutId"
        )
        repository.saveLayout(templateA, "Layout A", idA)
        syncModesSnapshotFromDb()
        val afterReset = Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(
            service,
            "customKeyboardInputModesByLayoutId"
        )
        service.syncActiveCustomKeyboardModesAfterSnapshotChange(beforeReset, afterReset)
        assertTrue(
            "Clearing layout A's saved mode on editor save must restore layout A's default isRomaji=true",
            Reflect.getField(service, "isCustomLayoutRomajiMode")
        )
    }

    @Test
    fun teardownClearsPendingModeWriteQueuesCacheAndCancelsWorker(): Unit = runBlocking {
        val romajiTemplate = KeyboardDefaultLayouts.createQwertyTemplateLayout().copy(
            isRomaji = true,
            isDirectMode = false
        )
        val layoutId = repository.saveLayout(romajiTemplate, "Teardown Check", null)

        val stateObj = CustomKeyboardInputModeState(layoutId, lastRomajiMode = false)
        val weakState = WeakReference(stateObj)
        Reflect.setField(service, "customKeyboardInputModesByLayoutId", mapOf(layoutId to stateObj))
        Reflect.getField<MutableMap<Long, Long>>(service, "pendingCustomKeyboardModeWriteTokens")[layoutId] = 1L

        val fakeJob = Job()
        Reflect.setField(service, "customKeyboardInputModePersistJob", fakeJob)

        service.clearCustomKeyboardInputModePersistenceState()

        assertTrue(fakeJob.isCancelled)
        assertNull(Reflect.getField<Job?>(service, "customKeyboardInputModePersistJob"))
        assertTrue(
            Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(service, "customKeyboardInputModesByLayoutId").isEmpty()
        )
        assertTrue(
            Reflect.getField<Map<Long, Long>>(service, "pendingCustomKeyboardModeWriteTokens").isEmpty()
        )
        assertTrue(
            Reflect.getField<Collection<*>>(service, "pendingCustomKeyboardModeWrites").isEmpty()
        )
        assertNull(
            Reflect.getField<Map<Long, CustomKeyboardInputModeState>>(service, "customKeyboardInputModesByLayoutId")[layoutId]
        )
        assertTrue(weakState.get() == null || weakState.get() === stateObj)
    }

    private fun currentMode(): TenKeyQWERTYMode =
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value

    private fun selectCustomTab(index: Int, reason: CustomKeyboardSelectionReason) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "selectCustomKeyboardTab",
            ClassParameter.from(Int::class.javaPrimitiveType, index),
            ClassParameter.from(CustomKeyboardSelectionReason::class.java, reason)
        )
    }

    private fun toggleRomaji() {
        Reflect.callInstanceMethod<Unit>(service, "toggleCustomKeyboardRomajiMode")
    }

    private fun toggleDirect() {
        Reflect.callInstanceMethod<Unit>(service, "toggleCustomKeyboardDirectMode")
    }

    private suspend fun awaitPendingModeWrites() {
        while (true) {
            val job = Reflect.getField<Job?>(service, "customKeyboardInputModePersistJob") ?: break
            job.join()
        }
    }

    private suspend fun syncModesSnapshotFromDb() {
        val snapshot: List<CustomKeyboardLayoutWithInputMode> = repository.getLayoutsWithInputModesNotFlow()
        Reflect.callInstanceMethod<Unit>(
            service,
            "mergeCustomKeyboardInputModesSnapshot",
            ClassParameter.from(List::class.java, snapshot)
        )
    }
}
