package com.kazumaproject.markdownhelperkeyboard

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.BaseInputConnection
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device / emulator end-to-end verification covering:
 * 1. Multi-bunsetsu conversion with `conversion_bunsetsu_separation_preference=true`
 *    for BOTH `conversion_bunsetsu_cursor_move_preference=true` and `false`,
 *    and BOTH `live_conversion_preference=false` and `true`.
 * 2. Conversion range shrink (left) & extend (right) without tail duplication.
 * 3. Conversion range shrink + Enter committing without erasing composing text.
 *
 * Opt in with `-e bunsetsu_device_test true`.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class BunsetsuAndConversionRangeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation
    private val context get() = instrumentation.targetContext

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command),
    ).bufferedReader().use { it.readText().trim() }

    private fun await(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        error(message)
    }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        var result: T? = null
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun findKey(node: AccessibilityNodeInfo?, id: String): Rect? {
        node ?: return null
        if (node.viewIdResourceName?.endsWith(":id/$id") == true) {
            return Rect().also(node::getBoundsInScreen).takeUnless { it.isEmpty }
        }
        for (i in 0 until node.childCount) {
            findKey(node.getChild(i), id)?.let { return it }
        }
        return null
    }

    private fun keyRect(id: String): Rect? =
        automation.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .firstNotNullOfOrNull { findKey(it.root, id) }
            ?: automation.windows.firstNotNullOfOrNull { findKey(it.root, id) }

    private fun tapKey(id: String, settleMs: Long = 220) {
        var rect: Rect? = null
        await("Missing IME key $id") { keyRect(id).also { rect = it } != null }
        val x = rect!!.centerX().toFloat()
        val y = rect!!.centerY().toFloat()
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
            SystemClock.sleep(30)
        }
        SystemClock.sleep(settleMs)
    }

    private fun flickKey(id: String, dx: Int = 0, dy: Int = 0, settleMs: Long = 160) {
        var rect: Rect? = null
        await("Missing IME key $id") { keyRect(id).also { rect = it } != null }
        val x = rect!!.centerX().toFloat()
        val y = rect!!.centerY().toFloat()
        val distance = 48 * context.resources.displayMetrics.density
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                action,
                x + if (action == MotionEvent.ACTION_DOWN) 0f else dx * distance,
                y + if (action == MotionEvent.ACTION_DOWN) 0f else dy * distance,
                0,
            )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
            SystemClock.sleep(30)
        }
        SystemClock.sleep(settleMs)
    }

    private fun editorText(host: CandidateHeightTestHostActivity): String = onMain {
        host.editor.text.toString()
    }

    private fun composingRange(host: CandidateHeightTestHostActivity): Pair<Int, Int> = onMain {
        val editable = host.editor.text
        BaseInputConnection.getComposingSpanStart(editable) to BaseInputConnection.getComposingSpanEnd(editable)
    }

    private fun visibleCandidateTexts(): List<String> = onMain {
        val recycler = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull {
            it.findViewById<RecyclerView>(R.id.suggestion_recycler_view)
                ?.takeIf { view -> view.isShown && view.width > 0 && view.height > 0 }
        } ?: return@onMain emptyList()
        val texts = mutableListOf<String>()
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            val tv = child.findViewById<TextView>(R.id.suggestion_item_text_view)
            val label = tv?.text?.toString()?.trim()
            if (!label.isNullOrEmpty()) {
                texts.add(label)
            }
        }
        texts
    }

    /** TenKey Japanese flick helpers: key_1=あ, key_2=か, key_3=さ, key_4=た, key_5=な, key_6=は, key_7=ま, key_8=や, key_9=ら, key_10=わ, key_small_letter=゛゜小 */
    private fun typeAiueo() {
        tapKey("key_1", settleMs = 150)          // あ
        flickKey("key_1", dx = -1)               // い
        flickKey("key_1", dy = -1)               // う
        flickKey("key_1", dx = 1)                // え
        flickKey("key_1", dy = 1)                // お
    }

    /** Types "きょうはいいてんきです" (multi-bunsetsu) via TenKey flicks. */
    private fun typeKyouHaIiTenki() {
        flickKey("key_2", dx = -1)               // き
        flickKey("key_8", dy = 1)                // よ
        tapKey("key_small_letter", settleMs = 150) // ょ
        flickKey("key_1", dy = -1)               // う
        tapKey("key_6", settleMs = 150)          // は
        flickKey("key_1", dx = -1)               // い
        flickKey("key_1", dx = -1)               // い
        flickKey("key_4", dx = 1)                // て
        flickKey("key_11", dy = -1)              // ん
        flickKey("key_2", dx = -1)               // き
        flickKey("key_4", dx = 1)                // て
        tapKey("key_small_letter", settleMs = 150) // で
        flickKey("key_3", dy = -1)               // す
    }

    @Test
    fun bunsetsuSeparationAndConversionRangeWorkEndToEndOnRealDevice() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bunsetsu_device_test") == "true")
        AppPreference.init(context)
        val backup = AppPreference.exportAllToJson()
        val oldIme = shell("settings get secure default_input_method")
        val target = ComponentName(context, IMEService::class.java).flattenToShortString()
        val originallyEnabled = shell("ime list -s").lineSequence().any { it.trim() == target }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val info = automation.serviceInfo
        val oldFlags = info.flags
        info.flags = info.flags or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        var host: CandidateHeightTestHostActivity? = null

        fun resetEditor(
            bunsetsuSeparation: Boolean,
            bunsetsuCursorMove: Boolean,
            liveConversion: Boolean,
            floating: Boolean = false,
        ) {
            check(
                prefs.edit().clear()
                    .putString("keyboard_order_preference", "[\"TENKEY\"]")
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("keyboard_floating_preference", floating)
                    .putBoolean("landscape_force_qwerty_preference", false)
                    .putBoolean("landscape_force_qwerty_romaji_preference", false)
                    .putBoolean("allow_fullscreen_mode_preference", false)
                    .putBoolean("conversion_bunsetsu_separation_preference", bunsetsuSeparation)
                    .putBoolean("conversion_bunsetsu_cursor_move_preference", bunsetsuCursorMove)
                    .putBoolean("live_conversion_preference", liveConversion)
                    .putBoolean("learn_dictionary_preference", false)
                    .putBoolean("inline_suggestion_enabled_preference", false)
                    .putBoolean("clipboard_preview_enable_preference", false)
                    .putBoolean("zenz_enable_state_preference", false)
                    .commit(),
            )
            if (host == null) {
                context.startActivity(
                    Intent(context, CandidateHeightTestHostActivity::class.java)
                        .putExtra("landscape", false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                await("Editor activity did not start") {
                    CandidateHeightTestHostActivity.current.get()?.also { host = it }?.hasWindowFocus() == true
                }
            } else {
                onMain { host!!.restartEditor() }
            }
            await("Keyboard not ready (floating=$floating)") {
                keyRect("key_1") != null && editorText(host!!).isEmpty()
            }
            SystemClock.sleep(350)
        }

        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")

            // ============================================================
            // 1. Bunsetsu separation + cursor move ON (live=false & true)
            // ============================================================
            for (live in listOf(false, true)) {
                resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = live)
                typeKyouHaIiTenki()
                await("Initial candidates not shown (cursorMove=true, live=$live)") {
                    visibleCandidateTexts().isNotEmpty()
                }
                // Tap 変換キー to activate bunsetsu conversion session
                tapKey("key_space", settleMs = 800)
                // Critical regression check: CandidateShowFlag.Idle MUST NOT wipe candidates after activation!
                val candsAfterActivate = visibleCandidateTexts()
                val textAfterActivate = editorText(host!!)
                assertTrue(
                    "Bunsetsu cursor-move activation wiped candidate strip (live=$live)! text=$textAfterActivate",
                    candsAfterActivate.isNotEmpty(),
                )
                assertTrue(
                    "Bunsetsu cursor-move activation must keep composing text (live=$live), got=$textAfterActivate",
                    textAfterActivate.isNotEmpty() && composingRange(host!!).first >= 0,
                )
                // Press 変換キー again to cycle focused segment candidate
                tapKey("key_space", settleMs = 400)
                val candsAfterCycle = visibleCandidateTexts()
                assertTrue(
                    "Candidate strip must stay visible when cycling bunsetsu candidate (live=$live)",
                    candsAfterCycle.isNotEmpty(),
                )
                // Move segment focus right then left
                tapKey("key_move_cursor_right", settleMs = 400)
                assertTrue(
                    "Candidate strip must show focused segment candidates after moving right (live=$live)",
                    visibleCandidateTexts().isNotEmpty(),
                )
                tapKey("key_soft_left", settleMs = 400)
                assertTrue(
                    "Candidate strip must show focused segment candidates after moving left (live=$live)",
                    visibleCandidateTexts().isNotEmpty(),
                )
                // Commit with Enter
                tapKey("key_enter", settleMs = 400)
                val committed = editorText(host!!)
                assertTrue("Committed bunsetsu text must not be empty (live=$live)", committed.isNotEmpty())
                assertEquals("Composing span must clear on Enter (live=$live)", -1 to -1, composingRange(host!!))
                println("PASS bunsetsuCursorMove=true live=$live committed=$committed")
            }

            // ============================================================
            // 2. Bunsetsu separation ON + cursor move OFF (live=false & true)
            // ============================================================
            for (live in listOf(false, true)) {
                resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = false, liveConversion = live)
                typeKyouHaIiTenki()
                await("Initial candidates not shown (cursorMove=false, live=$live)") {
                    visibleCandidateTexts().isNotEmpty()
                }
                // Tap 変換キー -> splits first bunsetsu ("きょうは") and puts "いいてんき" in tail
                tapKey("key_space", settleMs = 700)
                val candsAfterSplit = visibleCandidateTexts()
                val textAfterSplit = editorText(host!!)
                assertTrue(
                    "Candidate strip must show candidates for first bunsetsu after split (live=$live), text=$textAfterSplit",
                    candsAfterSplit.isNotEmpty(),
                )
                assertTrue(
                    "Split composing text must keep tail 'いいてんきです' (live=$live), got=$textAfterSplit",
                    textAfterSplit.endsWith("いいてんきです"),
                )
                // Tap 変換キー again -> cycles candidate on first bunsetsu
                tapKey("key_space", settleMs = 400)
                assertTrue(
                    "Tail must remain intact after cycling first bunsetsu (live=$live), got=${editorText(host!!)}",
                    editorText(host!!).endsWith("いいてんきです"),
                )
                // Commit first bunsetsu with Enter -> remaining tail promotes and converts cleanly
                tapKey("key_enter", settleMs = 700)
                val afterFirstCommit = editorText(host!!)
                assertTrue(
                    "After first bunsetsu commit, remaining text must still be present (live=$live), got=$afterFirstCommit",
                    afterFirstCommit.length >= 5,
                )
                // Convert remaining bunsetsu with Space then commit with Enter
                tapKey("key_space", settleMs = 500)
                assertTrue(
                    "Candidate strip must show candidates for promoted second bunsetsu (live=$live)",
                    visibleCandidateTexts().isNotEmpty(),
                )
                var safety = 0
                while (composingRange(host!!).first >= 0 && safety < 5) {
                    tapKey("key_enter", settleMs = 500)
                    safety++
                }
                val finalCommitted = editorText(host!!)
                assertEquals("Composing span must clear after finishing all bunsetsu (live=$live)", -1 to -1, composingRange(host!!))
                assertTrue("Final committed text must not be truncated (live=$live), got=$finalCommitted", finalCommitted.length >= 5)
                println("PASS bunsetsuCursorMove=false live=$live finalCommitted=$finalCommitted")
            }

            // ============================================================
            // 3. Conversion range shrink (left) & extend (right) — NO duplication
            // ============================================================
            for (bunsetsu in listOf(false, true)) {
                resetEditor(bunsetsuSeparation = bunsetsu, bunsetsuCursorMove = false, liveConversion = false)
                typeAiueo()
                await("Expected あいうえお") { editorText(host!!) == "あいうえお" }
                tapKey("key_soft_left", settleMs = 250)
                tapKey("key_soft_left", settleMs = 250)
                assertEquals("あいうえお", editorText(host!!))
                tapKey("key_move_cursor_right", settleMs = 250)
                assertEquals("Right extend 1 must never duplicate tail char (bunsetsu=$bunsetsu)", "あいうえお", editorText(host!!))
                tapKey("key_move_cursor_right", settleMs = 250)
                assertEquals("Right extend 2 must never duplicate tail char (bunsetsu=$bunsetsu)", "あいうえお", editorText(host!!))
                tapKey("key_enter", settleMs = 350)
                assertEquals("あいうえお", editorText(host!!))
                assertEquals(-1 to -1, composingRange(host!!))
                println("PASS rangeExtend bunsetsu=$bunsetsu")
            }

            // ============================================================
            // 4. Conversion range shrink + Enter — composingText MUST NOT disappear
            // ============================================================
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = false)
            typeAiueo()
            await("Expected あいうえお") { editorText(host!!) == "あいうえお" }
            // Mid-range shrink + Enter
            tapKey("key_soft_left", settleMs = 250)
            tapKey("key_soft_left", settleMs = 250)
            tapKey("key_enter", settleMs = 350)
            assertEquals("Mid-range shrink + Enter must commit あいうえお without erasing", "あいうえお", editorText(host!!))
            assertEquals(-1 to -1, composingRange(host!!))

            // Shrink all the way to start (tail-only) + Enter
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = false)
            typeAiueo()
            await("Expected あいうえお") { editorText(host!!) == "あいうえお" }
            repeat(5) { tapKey("key_soft_left", settleMs = 200) }
            tapKey("key_enter", settleMs = 350)
            assertEquals("Full-left tail-only + Enter must commit あいうえお without erasing", "あいうえお", editorText(host!!))
            assertEquals(-1 to -1, composingRange(host!!))
            println("PASS rangeShrinkEnterBothCases")

            // ============================================================
            // 5. Floating keyboard + bunsetsu cursor move ON
            // ============================================================
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = false, floating = true)
            typeKyouHaIiTenki()
            await("Floating initial candidates not shown") { visibleCandidateTexts().isNotEmpty() }
            tapKey("key_space", settleMs = 800)
            assertTrue(
                "Floating bunsetsu activation must keep candidate strip visible",
                visibleCandidateTexts().isNotEmpty(),
            )
            val floatingConverted = editorText(host!!)
            assertNotEquals("Floating bunsetsu conversion must remain in editor", "", floatingConverted)
            tapKey("key_enter", settleMs = 400)
            assertEquals(-1 to -1, composingRange(host!!))
            assertTrue("Floating bunsetsu Enter must commit non-empty text", editorText(host!!).isNotEmpty())
            println("PASS floating bunsetsuCursorMove=true committed=${editorText(host!!)}")
        } finally {
            onMain { host?.finish() }
            AppPreference.importAllFromJson(backup)
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!originallyEnabled) shell("ime disable $target")
            info.flags = oldFlags
            automation.serviceInfo = info
        }
    }
}
