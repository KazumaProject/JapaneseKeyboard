package com.kazumaproject.markdownhelperkeyboard

import android.content.ComponentName
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.descendants
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.ShortcutPanelMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.ShortcutPanelState
import com.kazumaproject.markdownhelperkeyboard.repository.ShortcutRepository
import com.kazumaproject.markdownhelperkeyboard.repository.TextMacroRepository
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacro
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Use an isolated debug applicationIdSuffix such as ".shortcutqa" on an unlocked device. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ShortcutToolbarReentryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val template = UserTemplate(word = "文節テスト定型文Ａ", reading = "とうきょうに", posIndex = 0, posScore = 100)
    private val macro = TextMacro(name = "IME Popup QA Macro", body = "popup-qa-macro")
    private val panelState by lazy {
        IMEService::class.java.getDeclaredField("shortcutPanelState").apply { isAccessible = true }
    }

    @Test fun separateToolbarWorksAfterRestartWithPanelOpen() = verifyRestarts(integrated = false)

    @Test fun candidateRowShortcutsWorkAfterRestartWithPanelOpen() = verifyRestarts(integrated = true)

    private fun verifyRestarts(integrated: Boolean) {
        assumeTrue(
            "Requires an isolated shortcut QA application ID",
            context.packageName.matches(Regex("""com\.kazumaproject\.markdownhelperkeyboard(?:\.lite)?\.(?:shortcutqa|dverify\d+)"""))
        )
        val toolbar = if (integrated) R.id.suggestion_recycler_view else R.id.shortcut_toolbar_recyclerview
        withRegisteredShortcuts {
            withTestIme(integrated) {
                FastInputHostSession.launch(context).use { host ->
                    host.onActivity {
                        it.editText.setSingleLine(true)
                        it.editText.imeOptions = EditorInfo.IME_ACTION_NEXT
                        it.editText.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                        it.restartEditorInput(clearText = false)
                    }
                    var expected = ""
                    for (shortcut in listOf(ShortcutType.TEMPLATE, ShortcutType.TEXT_MACRO)) {
                        val isTemplate = shortcut == ShortcutType.TEMPLATE
                        val mode = if (isTemplate) ShortcutPanelMode.TEMPLATE else ShortcutPanelMode.TEXT_MACRO
                        val card = if (isTemplate) template.word else macro.name
                        repeat(2) { pass ->
                            // Tap the real shortcut again after restart. A visible but inert row must fail.
                            tap(host.awaitTarget("toolbar $shortcut, pass $pass", expected, null, toolbar) {
                                it.contentDescription == shortcut.description && it.isClickable
                            })
                            tap(host.awaitTarget("card $shortcut", expected, mode, R.id.shortcut_integrated_panel) {
                                it is TextView && it.text.toString() == card
                            })
                            expected += if (isTemplate) template.word else macro.body
                            // Auto-return is off. Do not close the panel, change focus or show the IME again.
                            host.awaitTarget("commit $shortcut", expected, mode, R.id.shortcut_integrated_panel) {
                                it is TextView && it.text.toString() == card
                            }
                            host.onActivity {
                                it.getSystemService(InputMethodManager::class.java).restartInput(it.editText)
                            }
                        }
                    }
                    host.awaitTarget("final toolbar", expected, null, toolbar) {
                        it.contentDescription == ShortcutType.TEMPLATE.description && it.isClickable
                    }
                }
            }
        }
    }

    /** Check the served editor, logical panel mode and on-screen bounds in the same UI frame. */
    private fun FastInputHostSession.awaitTarget(
        step: String,
        expected: String,
        mode: ShortcutPanelMode?,
        containerId: Int,
        matches: (View) -> Boolean,
    ): Rect {
        val deadline = SystemClock.uptimeMillis() + 15_000
        var previous: Rect? = null
        var stationarySince = 0L
        var last = "no active IME"
        do {
            var bounds: Rect? = null
            onActivity { host ->
                val row = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {
                    it.findViewById<View>(R.id.suggestion_recycler_view)?.takeIf { view ->
                        view.isAttachedToWindow && view.windowVisibility == View.VISIBLE
                    }
                } ?: return@onActivity
                val ime = generateSequence(row.context) { (it as? ContextWrapper)?.baseContext }
                    .filterIsInstance<IMEService>().firstOrNull() ?: return@onActivity
                val root = row.rootView
                val editor = host.editText
                val state = (panelState.get(ime) as StateFlow<*>).value as ShortcutPanelState
                val panelShown = root.findViewById<View>(R.id.shortcut_integrated_panel)?.isShown == true
                val keyboardShown = root.findViewById<View>(R.id.keyboard_view)?.isShown == true
                val container = root.findViewById<ViewGroup>(containerId)
                last = "mode=${state.mode} panel=$panelShown keyboard=$keyboardShown " +
                    "container=${container?.isShown} editorLength=${editor.length()}"
                if (!editor.hasFocus() || !ime.isInputViewShown || ime.currentInputEditorInfo?.fieldId != editor.id ||
                    editor.text.toString() != expected || BaseInputConnection.getComposingSpanStart(editor.text) != -1 ||
                    state.mode != mode || panelShown != (mode != null) || (mode == null && !keyboardShown)
                ) return@onActivity
                val target = container?.descendants?.firstOrNull { it.isShown && it.isEnabled && matches(it) }
                    ?: return@onActivity
                val rect = Rect()
                if (!target.getLocalVisibleRect(rect) || rect.isEmpty) return@onActivity
                val origin = IntArray(2).also(target::getLocationOnScreen)
                rect.offset(origin[0], origin[1])
                bounds = rect
            }
            // WindowManager can still be sliding the IME onto the screen even after
            // getLocationOnScreen has reported its final position. Wait for the first
            // presentation to settle before tapping the icon, including on a cold start.
            val now = SystemClock.uptimeMillis()
            if (bounds == null || bounds != previous) stationarySince = now
            val stableMillis = if (expected.isEmpty() && mode == null) 600L else 160L
            if (bounds != null && now - stationarySince >= stableMillis) return requireNotNull(bounds)
            previous = bounds
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out at $step ($last)")
    }

    private fun tap(rect: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, rect.exactCenterX(), rect.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun withRegisteredShortcuts(block: () -> Unit) = runBlocking {
        val entry = EntryPointAccessors.fromApplication(context.applicationContext, BunsetsuTestDatabaseEntryPoint::class.java)
        val db = entry.database()
        val templates = entry.userTemplateRepository()
        val macros = TextMacroRepository(db.textMacroDao())
        val shortcuts = ShortcutRepository(db.shortcutDao())
        val original = db.shortcutDao().getAllShortcuts()
        val existingMacro = db.textMacroDao().getByName(macro.name)
        check(existingMacro == null || existingMacro.copy(id = 0) == macro) { "Conflicting test macro" }
        var addedTemplate: Int? = null
        var addedMacro: Long? = null
        try {
            if (!templates.existsDuplicateForUpdate(template.word, template.reading, excludeId = 0)) {
                templates.insertStrict(template)
                addedTemplate = templates.searchByReading(template.reading, Int.MAX_VALUE).single { it.word == template.word }.id
            }
            if (existingMacro == null) addedMacro = macros.save(macro)
            shortcuts.updateShortcuts(listOf(ShortcutType.TEMPLATE, ShortcutType.TEXT_MACRO))
            block()
        } finally {
            db.shortcutDao().replaceAll(original)
            addedMacro?.let { macros.deleteById(it) }
            addedTemplate?.let { templates.delete(it) }
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }

    private fun withTestIme(integrated: Boolean, block: () -> Unit) {
        val target = ComponentName(context, IMEService::class.java).flattenToShortString()
        val original = shell("settings get secure default_input_method")
        check(ComponentName.unflattenFromString(original) != null)
        val enabled = target in shell("ime list -s").lines()
        val hardware = shell("settings get secure show_ime_with_hard_keyboard")
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val overrides = mapOf(
            "keyboard_order_preference" to """["TENKEY"]""",
            "save_last_used_keyboard" to false,
            "keyboard_floating_preference" to false,
            "shortcut_toolbar_visibility_preference" to true,
            "shortcut_toolbar_integrated_in_suggestion_preference" to integrated,
            "shortcut_toolbar_integrated_panel_preference" to true,
            "shortcut_panel_auto_return_preference" to false,
            "clipboard_preview_enable_preference" to false,
            "zero_query_suggestion_preference" to false,
            "learn_dictionary_preference" to false,
        )
        val saved = prefs.all
        fun apply(values: Map<String, *>) {
            val edit = prefs.edit()
            for (key in overrides.keys) when (val value = values[key]) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                is String -> edit.putString(key, value)
                else -> error("Unexpected preference type for $key")
            }
            check(edit.commit())
        }
        try {
            apply(overrides)
            shell("settings put secure show_ime_with_hard_keyboard 1")
            shell("ime enable $target")
            shell("ime set $target")
            assertEquals(target, shell("settings get secure default_input_method"))
            block()
        } finally {
            shell("ime set $original")
            if (!enabled && target != original) shell("ime disable $target")
            if (hardware == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $hardware")
            apply(saved)
            assertEquals(original, shell("settings get secure default_input_method"))
        }
    }
}
