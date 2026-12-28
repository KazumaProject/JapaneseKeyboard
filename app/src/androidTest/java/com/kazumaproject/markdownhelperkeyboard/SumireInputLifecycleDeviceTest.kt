package com.kazumaproject.markdownhelperkeyboard

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.os.bundleOf
import androidx.navigation.fragment.NavHostFragment
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.BaseInputConnection
import androidx.preference.PreferenceManager
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.MainActivity
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.KeyboardEditorViewModel
import com.kazumaproject.markdownhelperkeyboard.ime_service.di.AppModule
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run with investigation/custom-toggle.init.gradle and surface=normal, floating, or split.
 * Use keyboard=ADAPTIVE_TENKEY to exercise Sumire under Fit (12-key).
 * The deletion regression also accepts keyboard=TENKEY, GOJUON, SUMIRE, or CUSTOM.
 */
@RunWith(AndroidJUnit4::class)
class SumireInputLifecycleDeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val automation get() = ins.uiAutomation
    private val context get() = ins.targetContext
    private val surface = InstrumentationRegistry.getArguments().getString("surface", "normal")
    private val keyboard = InstrumentationRegistry.getArguments().getString("keyboard", "SUMIRE")
    private val sumireType = if (keyboard == "ADAPTIVE_TENKEY") keyboard else "SUMIRE"
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    @Test fun deletingKanaRestoresTheRemainingCharactersDakutenAction() = runBlocking {
        assumeTrue("Use investigation/custom-toggle.init.gradle",
            context.packageName.startsWith("com.kazumaproject.customtoggletest"))
        check(keyboard in listOf("TENKEY", "GOJUON", "SUMIRE", "ADAPTIVE_TENKEY", "CUSTOM"))
        check(surface in listOf("normal", "floating", "split"))
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == target }
        val database = if (keyboard == "CUSTOM") AppModule.providesLearnDatabase(context) else null
        val repository = database?.let { KeyboardRepository(it.keyboardLayoutDao()) }
        val layoutId = repository?.let {
            val editor = KeyboardEditorViewModel(it)
            editor.applyTemplate(KeyboardDefaultLayouts.createToggleKanaTemplateLayout())
            it.saveLayout(editor.uiState.value.layout, "Dakuten deletion regression", null)
        }
        val customStableId = repository?.getLayoutsNotFlow()?.firstOrNull { it.layoutId == layoutId }?.stableId.orEmpty()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        try {
            check(prefs.edit().clear()
                .putString("keyboard_order_preference", "[\"${if (surface == "split") "SPLIT" else keyboard}\"]")
                .putString("fit_tenkey_input_method", "sumire".takeIf { keyboard == "ADAPTIVE_TENKEY" })
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("gojuon_keyboard_type_migrated_v1", true)
                .putBoolean("keyboard_floating_preference", surface == "floating")
                .putString("sumire_input_method_preference", InstrumentationRegistry.getArguments().getString("inputStyle", "toggle"))
                .putString("sumire_keyboard_style_preference", "default")
                .putBoolean("sumire_restore_input_mode_on_restart_preference", false)
                .putBoolean("tenkey_restore_input_mode_on_restart_preference", false)
                .putBoolean("landscape_force_qwerty_preference", false)
                .putBoolean("live_conversion_preference", false)
                .putBoolean("learn_dictionary_preference", false)
                .putBoolean("flick_editor_preview_preference", false)
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("key_sound_preference", false)
                .putString("split_keyboard_main_type", keyboard)
                .putString("split_keyboard_sub_type", keyboard)
                .putString("split_keyboard_main_custom", customStableId)
                .putString("split_keyboard_sub_custom", customStableId)
                .putFloat("split_keyboard_main_portrait_width", 170f)
                .putFloat("split_keyboard_sub_portrait_width", 170f)
                .putFloat("split_keyboard_main_portrait_height", 200f)
                .putFloat("split_keyboard_sub_portrait_height", 200f)
                .commit())
            shell("ime enable $target")
            shell("ime set $target")
            shell("am start -n ${context.packageName}/${FastInputHostActivity::class.java.name}")
            awaitHost()
            editor { it.restartEditorInput(clearText = true) }
            key("あ")
            SystemClock.sleep(500)
            fun delete() = press(if (keyboard in listOf("SUMIRE", "ADAPTIVE_TENKEY", "CUSTOM")) key("Del") else keyById("key_delete"))
            fun dakuten() = press(when (keyboard) {
                "TENKEY" -> keyById("key_small_letter")
                "GOJUON" -> keyById("key_10")
                // Keep the position even if the stale dynamic key still shows ^_^.
                else -> Rect(key("あ")).apply { offset(0, 3 * (key("た").centerY() - centerY())) }
            })
            for ((kana, expected) in listOf("か" to "が", "は" to "ば", "や" to "ゃ")) {
                editor { it.restartEditorInput(clearText = true) }
                press(key("あ")); press(key(kana)); press(key("な"))
                awaitText("あ${kana}な")
                delete()
                awaitText("あ$kana")
                editor { assertTrue(BaseInputConnection.getComposingSpanStart(it.editText.text) >= 0) }
                dakuten()
                awaitText("あ$expected")
                if (kana == "は") {
                    dakuten()
                    awaitText("あぱ")
                }
                delete(); delete()
                awaitText("")
            }
        } finally {
            ins.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<FastInputHostActivity>().forEach { it.finish() }
            }
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!wasEnabled) shell("ime disable $target")
            if (layoutId != null) repository.deleteLayout(layoutId)
            database?.close()
        }
    }

    @Test fun firstModeSwitchAndInputSurviveReopenSettingsAndRotation() {
        assumeTrue("Use the isolated application ID from investigation/custom-toggle.init.gradle",
            context.packageName.startsWith("com.kazumaproject.customtoggletest"))
        check(surface in listOf("normal", "floating", "split"))
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == target }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        try {
            check(prefs.edit().clear()
                .putString("keyboard_order_preference", if (surface == "split") "[\"SPLIT\",\"QWERTY\"]" else "[\"$sumireType\",\"QWERTY\"]")
                .putString("fit_tenkey_input_method", "sumire".takeIf { keyboard == "ADAPTIVE_TENKEY" })
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("gojuon_keyboard_type_migrated_v1", true)
                .putBoolean("keyboard_floating_preference", surface == "floating")
                .putString("sumire_input_method_preference", "toggle")
                .putString("sumire_keyboard_style_preference", "default")
                .putBoolean("sumire_english_qwerty_preference", false)
                .putBoolean("sumire_restore_input_mode_on_restart_preference", false)
                .putBoolean("landscape_force_qwerty_preference", false)
                .putBoolean("live_conversion_preference", false)
                .putBoolean("learn_dictionary_preference", false)
                .putBoolean("flick_editor_preview_preference", false)
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("independent_multi_touch_preference", true)
                .putBoolean("key_sound_preference", false)
                .putInt("long_press_timeout_preference", 300)
                .putString("split_keyboard_main_type", sumireType)
                .putString("split_keyboard_sub_type", sumireType)
                .putFloat("split_keyboard_main_portrait_width", 170f)
                .putFloat("split_keyboard_sub_portrait_width", 170f)
                .putFloat("split_keyboard_main_portrait_height", 200f)
                .putFloat("split_keyboard_sub_portrait_height", 200f)
                .commit())
            shell("ime enable $target")
            shell("ime set $target")
            // Launch through the system: waitForIdleSync can stall while an IME is rendering.
            shell("am start -n ${context.packageName}/${FastInputHostActivity::class.java.name}")
            awaitHost()
            try {
                key("あ")
                cycleAndType()
                if (surface == "split") {
                    // Each pane must preserve its own mode, including the first action in the other pane.
                    press(key("モード", rightmost = true))
                    key("ABC", rightmost = true)
                    press(key("ABC", rightmost = true))
                    awaitText("あa")
                }
                editor { it.restartEditorInput(clearText = true) }
                key("あ")
                press(key("モード"), holdMillis = 450)
                key("ABC")
                press(key("モード"))
                key("1") // A long press must advance once, and keep the next tap functional.
                press(key("モード"))
                key("あ")

                // Hide and show the same input hierarchy without editing any preferences.
                editor {
                    androidx.core.view.WindowCompat.getInsetsController(it.window, it.editText)
                        .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
                }
                SystemClock.sleep(300)
                editor { it.requestImeForEditor() }
                key("あ")
                cycleAndType()

                shell("am start -n ${context.packageName}/${MainActivity::class.java.name}")
                val deadline = SystemClock.uptimeMillis() + 15000
                var settings: MainActivity? = null
                while (settings == null && SystemClock.uptimeMillis() < deadline) {
                    ins.runOnMainSync {
                        settings = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<MainActivity>().firstOrNull()
                    }
                    SystemClock.sleep(50)
                }
                checkNotNull(settings) { "Settings did not resume" }
                ins.runOnMainSync { settings!!.finish() }
                awaitHost()
                editor { it.restartEditorInput(clearText = true) }
                key("あ")
                cycleAndType()

                if (surface != "split") {
                    editor { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                    key("あ")
                    editor { it.restartEditorInput(clearText = true) }
                    key("あ")
                    cycleAndType()
                    editor { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                    key("あ")
                    editor { it.restartEditorInput(clearText = true) }
                    key("あ")
                }
                editor { it.restartEditorInput(clearText = true) }
                key("あ")
                // The globe action switches to QWERTY and returns to Sumire (or its split panes).
                val mode = key("モード")
                val a = key("あ"); val ta = key("た")
                press(Rect(mode).apply { offset(0, ta.centerY() - a.centerY()) })
                press(keyById("key_switch_default"))
                key("あ")
                cycleAndType()
                convertAndCommitJapanese()
            } finally {
                ins.runOnMainSync {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<FastInputHostActivity>().forEach { it.finish() }
                }
            }
        } finally {
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!wasEnabled) shell("ime disable $target")
        }
    }

    @Test
    fun configuredHiraganaActionReturnsFromEnglishAndNumbers() {
        assumeTrue("Use investigation/custom-toggle.init.gradle",
            context.packageName.startsWith("com.kazumaproject.customtoggletest"))
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == target }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        check(prefs.edit().clear()
            .putString("keyboard_order_preference", "[\"$sumireType\",\"QWERTY\"]")
            .putString("fit_tenkey_input_method", "sumire".takeIf { keyboard == "ADAPTIVE_TENKEY" })
            .putBoolean("save_last_used_keyboard", false)
            .putBoolean("gojuon_keyboard_type_migrated_v1", true)
            .putString("sumire_input_method_preference", "toggle")
            .putString("sumire_keyboard_style_preference", "default")
            .putBoolean("sumire_english_qwerty_preference", false)
            .putBoolean("sumire_restore_input_mode_on_restart_preference", false)
            .putBoolean("landscape_force_qwerty_preference", false)
            .putBoolean("flick_input_only_preference", true)
            .putBoolean("independent_multi_touch_preference", true)
            .putBoolean("learn_dictionary_preference", false)
            .putBoolean("live_conversion_preference", false)
            .putBoolean("flick_editor_preview_preference", false)
            .putBoolean("key_sound_preference", false).commit())
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        shell("ime enable $target")
        shell("ime set $target")
        try {
            for ((mode, switchCount) in listOf("ENGLISH" to 1, "SYMBOLS" to 2)) {
                configureHiraganaOverride(mode)
                try {
                    shell("am start -n ${context.packageName}/${FastInputHostActivity::class.java.name}")
                    awaitHost()
                    editor { it.restartEditorInput(clearText = true) }
                    key("あ")
                    SystemClock.sleep(300)
                    repeat(switchCount) { press(key("モード")) }
                    key(if (mode == "ENGLISH") "ABC" else "1")
                    // Runtime mode icons use the short accessibility label; the override is on the right.
                    press(key("あいう", rightmost = true))
                    key("あ")
                    press(key("あ"))
                    awaitText("あ")
                    ins.runOnMainSync {
                        androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED).filterIsInstance<FastInputHostActivity>()
                            .forEach { it.finish() }
                    }
                } finally {
                    configureHiraganaOverride(mode, useDefault = true)
                }
            }
        } finally {
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!wasEnabled) shell("ime disable $target")
        }
    }

    private fun configureHiraganaOverride(mode: String, useDefault: Boolean = false) {
        val label = context.getString(com.kazumaproject.custom_keyboard.R.string.action_switch_to_hiragana_mode)
        val activity = ins.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val deadline = SystemClock.uptimeMillis() + 15000
            var opened = false
            while (!opened && SystemClock.uptimeMillis() < deadline) {
                ins.runOnMainSync {
                    val host = activity.supportFragmentManager.findFragmentById(
                        R.id.nav_host_fragment_activity_main) as? NavHostFragment
                    if (host?.navController?.currentDestination != null) {
                        host.navController.navigate(R.id.sumireSpecialKeyActionEditorFragment,
                            bundleOf("layoutType" to "toggle", "inputMode" to mode, "keyId" to "enter_key"))
                        opened = true
                    }
                }
                if (!opened) SystemClock.sleep(50)
            }
            assertTrue(opened)
            ins.waitForIdleSync()
            ins.runOnMainSync {
                if (useDefault) {
                    activity.findViewById<View>(R.id.reset_key_button).performClick()
                    return@runOnMainSync
                }
                activity.findViewById<LinearLayout>(R.id.action_rows_container).getChildAt(0).performClick()
                fun descendants(view: View): List<View> = listOf(view) +
                    if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
                    else emptyList()
                val list = WindowInspector.getGlobalWindowViews().flatMap(::descendants)
                    .filterIsInstance<ListView>().single()
                val position = (0 until list.adapter.count).single { list.adapter.getItem(it) == label }
                list.performItemClick(list.adapter.getView(position, null, list), position,
                    list.adapter.getItemId(position))
                activity.findViewById<View>(R.id.save_button).performClick()
            }
            ins.waitForIdleSync()
            SystemClock.sleep(300)
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private fun cycleAndType() {
        press(key("モード"))
        press(key("ABC"))
        awaitText("a")
        press(key("Del"))
        awaitText("")
        press(key("ABC"))
        press(key("確定"))
        awaitText("a")
        press(key("CursorMoveLeft"))
        press(key("空白"))
        awaitText(" a")
        press(key("Del"))
        awaitText("a")
        press(key("モード"))
        press(key("1"))
        awaitText("1a")
        press(key("モード"))
        key("あ")
        editor { it.restartEditorInput(clearText = true) }
        SystemClock.sleep(200)
        press(key("あ"))
        awaitText("あ")
    }

    private fun convertAndCommitJapanese() {
        editor { it.restartEditorInput(clearText = true) }
        key("か")
        SystemClock.sleep(200)
        press(key("か"))
        press(key("な"))
        awaitText("かな")
        press(key("変換"))
        SystemClock.sleep(500)
        var first = ""
        editor { first = it.editText.text.toString() }
        press(key("変換"))
        SystemClock.sleep(300)
        var second = ""
        editor { second = it.editText.text.toString() }
        assertTrue("$surface conversion has output", second.isNotEmpty())
        assertNotEquals("$surface conversion key advances the candidate", first, second)
        press(key("確定"))
        awaitText(second)
        editor { assertEquals(-1, BaseInputConnection.getComposingSpanStart(it.editText.text)) }
    }

    private fun awaitHost() {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            var resumed = false
            ins.runOnMainSync {
                resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .any { it is FastInputHostActivity }
            }
            if (resumed) return
            SystemClock.sleep(50)
        }
        error("Editor did not resume")
    }
    private fun editor(action: (FastInputHostActivity) -> Unit) {
        awaitHost()
        ins.runOnMainSync {
            val host = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<FastInputHostActivity>().single()
            action(host)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result += node
            repeat(node.childCount) { node.getChild(it)?.let(::visit) }
        }
        automation.windows.forEach { it.root?.let(::visit) }
        return result.filter { it.packageName?.toString() == context.packageName && it.isVisibleToUser && it.isClickable }
    }
    private fun key(label: String, rightmost: Boolean = false): Rect = awaitKey {
        val labels = if (label == "モード") setOf("ABC", "123", "あいう") else setOf(label)
        val candidates = nodes().filter {
            it.text?.toString()?.lineSequence()?.firstOrNull()?.trim() in labels || it.contentDescription?.toString() in labels
        }.map { Rect().also(it::getBoundsInScreen) }.filter { !it.isEmpty }
        // The English character key is on the first row; the mode switch can now also say ABC.
        val inputCandidates = if (label == "ABC") candidates.filter { it.centerY() == candidates.minOfOrNull(Rect::centerY) } else candidates
        val ordered = inputCandidates.sortedBy { it.centerX() }
        if (rightmost) ordered.lastOrNull() else ordered.firstOrNull()
    }
    private fun keyById(id: String): Rect = awaitKey {
        nodes().firstOrNull { it.viewIdResourceName?.endsWith("/$id") == true }?.let { Rect().also(it::getBoundsInScreen) }
    }
    private fun awaitKey(find: () -> Rect?): Rect {
        val until = SystemClock.uptimeMillis() + 15000
        // Accessibility can expose off-screen keys while the IME is sliding into view.
        var previous: Rect? = null
        while (SystemClock.uptimeMillis() < until) {
            val bounds = find()
            val display = context.resources.displayMetrics
            if (bounds != null && bounds == previous &&
                bounds.centerX() in 0 until display.widthPixels &&
                bounds.centerY() in 0 until display.heightPixels
            ) return bounds
            previous = bounds
            SystemClock.sleep(100)
        }
        error("Missing key on $surface: " + nodes().joinToString { "${it.text}/${it.contentDescription}/${it.viewIdResourceName}" })
    }
    private fun press(bounds: Rect, holdMillis: Long = 25) {
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(automation.injectInputEvent(event, true))
            event.recycle()
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(holdMillis)
        }
        SystemClock.sleep(180)
    }
    private fun awaitText(expected: String) {
        var actual = ""
        val until = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < until) {
            editor { actual = it.editText.text.toString() }
            if (actual == expected) return
            SystemClock.sleep(50)
        }
        assertEquals("surface=$surface", expected, actual)
    }
}
