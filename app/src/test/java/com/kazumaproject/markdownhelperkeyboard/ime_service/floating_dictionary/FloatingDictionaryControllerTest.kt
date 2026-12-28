package com.kazumaproject.markdownhelperkeyboard.ime_service.floating_dictionary

import android.app.Activity
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.runBlocking
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowPausedLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FloatingDictionaryControllerTest {
    @Test fun closeButtonAndToolbarShareVisibilityAndHiddenDraftSurvivesUntilSessionEnds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = mock<FloatingDictionaryStore>()
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, {}, {})
        try {
            DictionaryKind.entries.forEach(controller::toggle)
            assertEquals(3, controller.activeShortcuts.size)
            val root = root(controller, DictionaryKind.USER)
            descendants(root).filterIsInstance<TextView>().first { it.text == activity.getString(R.string.floating_dictionary_add) }.performClick()
            val reading = descendants(root).filterIsInstance<EditText>().first { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
            reading.setText("未保存の読み")
            descendants(root).first { it.contentDescription == activity.getString(R.string.floating_dictionary_hide) }.performClick()
            assertFalse(DictionaryKind.USER.shortcut in controller.activeShortcuts)
            assertEquals(2, controller.activeShortcuts.size)
            controller.toggle(DictionaryKind.USER)
            assertEquals("未保存の読み", reading.text.toString())
            assertEquals(3, controller.activeShortcuts.size)
            controller.detach()
            assertEquals(3, controller.activeShortcuts.size)
            val oldPanel = panel(controller, DictionaryKind.USER)
            controller.endSession()
            // Delayed window/gesture callbacks must not resurrect a finished session.
            assertFalse(oldPanel.javaClass.getDeclaredField("visible").apply { isAccessible = true }.getBoolean(oldPanel))
            assertTrue(controller.activeShortcuts.isEmpty())
            controller.toggle(DictionaryKind.USER)
            assertNotSame(root, root(controller, DictionaryKind.USER))
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    @Test fun readingAndWordKeepIndependentTextWhenSwitchingInputTargets() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = mock<FloatingDictionaryStore>()
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        var target: EditText? = null
        var selectionEditor: EditText? = null
        var selection = -1 to -1
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, { target = it }, {},
            { editor, start, end -> selectionEditor = editor; selection = start to end })
        try {
            for (kind in DictionaryKind.entries) {
                controller.toggle(kind)
                val root = root(controller, kind)
                descendants(root).filterIsInstance<TextView>().first { it.text == activity.getString(R.string.floating_dictionary_add) }.performClick()
                val editors = descendants(root).filterIsInstance<EditText>().toList()
                val reading = editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
                val word = editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_word) }
                assertSame(reading, target)
                target!!.onCreateInputConnection(EditorInfo()).commitText("かな", 1)
                word.requestFocus()
                assertSame(word, target)
                target!!.onCreateInputConnection(EditorInfo()).commitText("仮名", 1)
                reading.requestFocus()
                assertSame(reading, target)
                assertEquals("かな", reading.text.toString())
                assertEquals("仮名", word.text.toString())
                reading.setSelection(0, 1)
                assertSame(reading, selectionEditor)
                assertEquals(0 to 1, selection)
                word.setSelection(1)
                assertSame(word, selectionEditor)
                assertEquals(1 to 1, selection)
                controller.toggle(kind)
                assertNull(target)
            }
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    @Test fun userWordsAndTemplatesReadWhitespaceSettingAtSaveForAdditionAndEditing() {
        for (kind in listOf(DictionaryKind.USER, DictionaryKind.TEMPLATE)) {
            for (adding in listOf(true, false)) {
                for (preserve in listOf(false, true)) {
                    withSaveForm(kind, adding) { activity, root, saved ->
                        // Change the preference after the form was opened.
                        PreferenceManager.getDefaultSharedPreferences(activity).edit()
                            .putBoolean(AppPreference.PRESERVE_DICTIONARY_WORD_WHITESPACE_KEY, preserve)
                            .commit()
                        fillAndSave(activity, root, "　き ", " き　")
                        val result = requireNotNull(saved.poll(5, TimeUnit.SECONDS))
                        assertEquals(if (preserve) "　き " else "き", result.first.word)
                        assertEquals("き", result.first.reading)
                        assertEquals(if (adding) 0 else 7, result.first.id)
                        assertEquals(adding, result.second)
                    }
                }
            }
        }
    }

    @Test fun whitespaceOnlyWordsAndReadingsAreRejected() {
        for (kind in listOf(DictionaryKind.USER, DictionaryKind.TEMPLATE)) {
            for (adding in listOf(true, false)) {
                for (preserve in listOf(false, true)) {
                    withSaveForm(kind, adding) { activity, root, saved ->
                        PreferenceManager.getDefaultSharedPreferences(activity).edit()
                            .putBoolean(AppPreference.PRESERVE_DICTIONARY_WORD_WHITESPACE_KEY, preserve)
                            .commit()
                        for ((word, reading) in listOf("　 " to "き", "" to "き", "き" to "　 ")) {
                            fillAndSave(activity, root, word, reading)
                            assertTrue(saved.isEmpty())
                            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                                it.text.toString() == activity.getString(R.string.floating_dictionary_invalid) &&
                                    it.visibility == View.VISIBLE
                            })
                        }
                    }
                }
            }
        }
    }

    @Test fun learningDictionaryKeepsWhitespaceRegardlessOfTheSetting() {
        for (preserve in listOf(false, true)) {
            withSaveForm(DictionaryKind.LEARN, true) { activity, root, saved ->
                PreferenceManager.getDefaultSharedPreferences(activity).edit()
                    .putBoolean(AppPreference.PRESERVE_DICTIONARY_WORD_WHITESPACE_KEY, preserve)
                    .commit()
                fillAndSave(activity, root, "　き ", " き　")
                assertEquals("　き ", requireNotNull(saved.poll(5, TimeUnit.SECONDS)).first.word)
            }
        }
    }

    @Test fun inlineRegistrationPreservesHiddenToolbarDraftOnCancelAndHide() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = mock<FloatingDictionaryStore>()
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, {}, {})
        try {
            controller.toggle(DictionaryKind.USER)
            val root = root(controller, DictionaryKind.USER)
            fun clickText(id: Int) = descendants(root).filterIsInstance<TextView>()
                .first { it.text == activity.getString(id) }.performClick()
            fun reading() = descendants(root).filterIsInstance<EditText>()
                .firstOrNull { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
            clickText(R.string.floating_dictionary_add)
            requireNotNull(reading()).setText("みほぞん")
            for (cancel in listOf(true, false)) {
                controller.toggle(DictionaryKind.USER)
                assertTrue(controller.openAddForm(DictionaryKind.USER, "きもの", "着物", closeOnDone = true))
                assertEquals("きもの", reading()?.text.toString())
                if (cancel) clickText(R.string.cancel_string) else controller.toggle(DictionaryKind.USER)
                assertFalse(DictionaryKind.USER.shortcut in controller.activeShortcuts)
                controller.toggle(DictionaryKind.USER)
                assertEquals("みほぞん", reading()?.text?.toString())
            }
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    @LooperMode(LooperMode.Mode.PAUSED)
    @Test fun openAddFormPrefillsFieldsFocusesWordOmitsDeleteAndClosesOnSave() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        PreferenceManager.getDefaultSharedPreferences(activity).edit().clear().commit()
        val store = mock<FloatingDictionaryStore>()
        val saved = LinkedBlockingQueue<Pair<DictionaryEntry, Boolean>>()
        val callbackEntries = mutableListOf<DictionaryEntry>()
        var target: EditText? = null
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        runBlocking {
            whenever(store.save(any(), any(), any())).thenAnswer {
                saved.add(it.getArgument<DictionaryEntry>(1) to it.getArgument<Boolean>(2))
                Unit
            }
        }
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, { target = it }, {})
        try {
            val opened = controller.openAddForm(
                kind = DictionaryKind.USER,
                initialReading = "きものを",
                initialWord = "着物を",
                closeOnDone = true,
                onSaved = { callbackEntries.add(it) },
            )
            assertTrue(opened)
            assertTrue(DictionaryKind.USER.shortcut in controller.activeShortcuts)

            val root = root(controller, DictionaryKind.USER)
            val editors = descendants(root).filterIsInstance<EditText>().toList()
            val reading = editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
            val word = editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_word) }
            assertEquals("きものを", reading.text.toString())
            assertEquals("着物を", word.text.toString())
            assertSame(word, target)
            assertFalse(descendants(root).filterIsInstance<TextView>().any {
                it.text == activity.getString(R.string.delete_string)
            })

            descendants(root).filterIsInstance<TextView>()
                .first { it.text == activity.getString(R.string.save_string) }.performClick()
            val persisted = requireNotNull(saved.poll(5, TimeUnit.SECONDS))
            // The mock reports the write on IO before the save coroutine resumes on Main.
            val main = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (callbackEntries.isEmpty()) {
                val remaining = deadline - System.nanoTime()
                assertTrue("Timed out waiting for onSaved", remaining > 0)
                main.poll(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1))
                main.idle()
            }
            assertEquals(true, persisted.second)
            assertEquals("きものを", persisted.first.reading)
            assertEquals("着物を", persisted.first.word)
            assertEquals(1, callbackEntries.size)
            assertEquals("着物を", callbackEntries.first().word)
            assertFalse(DictionaryKind.USER.shortcut in controller.activeShortcuts)
            assertNull(target)

            // Re-opening via toolbar toggle must show the list page, not the closed inline form.
            controller.toggle(DictionaryKind.USER)
            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text == activity.getString(R.string.floating_dictionary_add)
            })
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    @Test fun openAddFormBlankReadingFocusesReadingAndCancelOrHideResetsToList() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        PreferenceManager.getDefaultSharedPreferences(activity).edit().clear().commit()
        val store = mock<FloatingDictionaryStore>()
        var target: EditText? = null
        var callbackCount = 0
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, { target = it }, {})
        try {
            // Blank reading focuses reading editor; cancel hides and resets to list.
            assertTrue(
                controller.openAddForm(
                    kind = DictionaryKind.USER,
                    initialReading = "",
                    initialWord = "",
                    closeOnDone = true,
                    onSaved = { callbackCount++ },
                ),
            )
            val root = root(controller, DictionaryKind.USER)
            val reading = descendants(root).filterIsInstance<EditText>()
                .first { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
            assertSame(reading, target)
            descendants(root).filterIsInstance<TextView>()
                .first { it.text == activity.getString(R.string.cancel_string) }.performClick()
            assertFalse(DictionaryKind.USER.shortcut in controller.activeShortcuts)
            assertNull(target)
            assertEquals(0, callbackCount)

            controller.toggle(DictionaryKind.USER)
            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text == activity.getString(R.string.floating_dictionary_add)
            })
            controller.toggle(DictionaryKind.USER)

            // Hide (×) during inline form resets to list and clears pending callback.
            assertTrue(
                controller.openAddForm(
                    kind = DictionaryKind.USER,
                    initialReading = "はきものを",
                    initialWord = "履物を",
                    closeOnDone = true,
                    onSaved = { callbackCount++ },
                ),
            )
            descendants(root).first { it.contentDescription == activity.getString(R.string.floating_dictionary_hide) }.performClick()
            assertFalse(DictionaryKind.USER.shortcut in controller.activeShortcuts)
            assertNull(target)
            assertEquals(0, callbackCount)

            controller.toggle(DictionaryKind.USER)
            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text == activity.getString(R.string.floating_dictionary_add)
            })
            val panel = panel(controller, DictionaryKind.USER)
            assertNull(panel.javaClass.getDeclaredField("pendingOnSaved").apply { isAccessible = true }.get(panel))
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    private fun withSaveForm(
        kind: DictionaryKind,
        adding: Boolean,
        test: (Activity, View, LinkedBlockingQueue<Pair<DictionaryEntry, Boolean>>) -> Unit,
    ) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        PreferenceManager.getDefaultSharedPreferences(activity).edit().clear().commit()
        val store = mock<FloatingDictionaryStore>()
        val saved = LinkedBlockingQueue<Pair<DictionaryEntry, Boolean>>()
        DictionaryKind.entries.forEach { whenever(store.observe(it)).thenReturn(flowOf(emptyList())) }
        runBlocking {
            whenever(store.save(any(), any(), any())).thenAnswer {
                saved.add(it.getArgument<DictionaryEntry>(1) to it.getArgument<Boolean>(2))
                Unit
            }
        }
        val controller = FloatingDictionaryController(activity, store,
            { CandidatePanelColors(-1, -1, -16777216, -1, -16777216, -1) }, {}, {})
        try {
            controller.toggle(kind)
            val panel = panel(controller, kind)
            panel.javaClass.getDeclaredMethod("showForm", DictionaryEntry::class.java)
                .apply { isAccessible = true }
                .invoke(panel, if (adding) null else DictionaryEntry(7, "き", "き ", 4000))
            test(activity, root(controller, kind), saved)
        } finally {
            controller.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            activity.finish()
        }
    }

    private fun fillAndSave(activity: Activity, root: View, word: String, reading: String) {
        val editors = descendants(root).filterIsInstance<EditText>().toList()
        editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_word) }
            .setText(word)
        editors.first { it.contentDescription == activity.getString(R.string.floating_dictionary_reading) }
            .setText(reading)
        descendants(root).filterIsInstance<TextView>()
            .first { it.text == activity.getString(R.string.save_string) }.performClick()
    }

    private fun root(controller: FloatingDictionaryController, kind: DictionaryKind): View {
        val panel = panel(controller, kind)
        return panel.javaClass.getDeclaredField("root").apply { isAccessible = true }.get(panel) as View
    }
    private fun panel(controller: FloatingDictionaryController, kind: DictionaryKind): Any {
        val panels = controller.javaClass.getDeclaredField("panels").apply { isAccessible = true }.get(controller) as Map<*, *>
        return panels[kind]!!
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }
}
