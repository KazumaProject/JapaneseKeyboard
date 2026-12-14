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

    private var activeFloatingMode: Boolean = false
    private var activeQwertyMode: Boolean = false

    private fun keyRect(id: String): Rect? {
        val fromWindow = onMain {
            val resId = context.resources.getIdentifier(id, "id", context.packageName)
            if (resId == 0) return@onMain null
            val containerId = when {
                activeFloatingMode -> R.id.keyboard_view_floating
                activeQwertyMode -> R.id.qwerty_view
                else -> R.id.keyboard_view
            }
            val views = android.view.inspector.WindowInspector.getGlobalWindowViews()
            val candidate = views.asReversed().firstNotNullOfOrNull { root ->
                val container = root.findViewById<android.view.View>(containerId)
                    ?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
                    ?: return@firstNotNullOfOrNull null
                container.findViewById<android.view.View>(resId)
                    ?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            } ?: return@onMain null
            val loc = IntArray(2)
            candidate.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + candidate.width, loc[1] + candidate.height)
                .takeUnless { it.isEmpty }
        }
        return fromWindow ?: automation.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .asReversed()
            .firstNotNullOfOrNull { findKey(it.root, id) }
            ?: automation.windows.asReversed().firstNotNullOfOrNull { findKey(it.root, id) }
    }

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

    /** Types "てがいたい" (short 1-char first bunsetsu "て" + "がいたい") via TenKey flicks. */
    private fun typeTeGaItai() {
        flickKey("key_4", dx = 1)                // て
        tapKey("key_2", settleMs = 150)          // か
        tapKey("key_small_letter", settleMs = 150) // が
        flickKey("key_1", dx = -1)               // い
        tapKey("key_4", settleMs = 150)          // た
        flickKey("key_1", dx = -1)               // い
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

    /** Types "よじごふんにおきる" via TenKey flicks. */
    private fun typeYoJiGoFunNiOkiru() {
        flickKey("key_8", dy = 1)                // よ
        flickKey("key_3", dx = -1)               // し
        tapKey("key_small_letter", settleMs = 150) // じ
        flickKey("key_2", dy = 1)                // こ
        tapKey("key_small_letter", settleMs = 150) // ご
        flickKey("key_6", dy = -1)               // ふ
        flickKey("key_11", dy = -1)              // ん
        flickKey("key_5", dx = -1)               // に
        flickKey("key_1", dy = 1)                // お
        flickKey("key_2", dx = -1)               // き
        flickKey("key_9", dy = -1)               // る
    }

    /** Types "よじにいきます" via TenKey flicks. */
    private fun typeYoJiNiIkimasu() {
        flickKey("key_8", dy = 1)                // よ
        flickKey("key_3", dx = -1)               // し
        tapKey("key_small_letter", settleMs = 150) // じ
        flickKey("key_5", dx = -1)               // に
        flickKey("key_1", dx = -1)               // い
        flickKey("key_2", dx = -1)               // き
        tapKey("key_7", settleMs = 150)          // ま
        flickKey("key_3", dy = -1)               // す
    }

    /** Types "いっしゅうかんまえ" via TenKey flicks. */
    private fun typeIsshuukanMae() {
        flickKey("key_1", dx = -1)               // い
        flickKey("key_4", dy = -1)               // つ
        tapKey("key_small_letter", settleMs = 150) // っ
        flickKey("key_3", dx = -1)               // し
        flickKey("key_8", dy = -1)               // ゆ
        tapKey("key_small_letter", settleMs = 150) // ゅ
        flickKey("key_1", dy = -1)               // う
        tapKey("key_2", settleMs = 150)          // か
        flickKey("key_11", dy = -1)              // ん
        tapKey("key_7", settleMs = 150)          // ま
        flickKey("key_1", dx = 1)                // え
    }

    /** Types "にしゅうかんかかります" via TenKey flicks. */
    private fun typeNishuukanKakarimasu() {
        flickKey("key_5", dx = -1)               // に
        flickKey("key_3", dx = -1)               // し
        flickKey("key_8", dy = -1)               // ゆ
        tapKey("key_small_letter", settleMs = 150) // ゅ
        flickKey("key_1", dy = -1)               // う
        tapKey("key_2", settleMs = 150)          // か
        flickKey("key_11", dy = -1)              // ん
        tapKey("key_2", settleMs = 150)          // か
        tapKey("key_move_cursor_right", settleMs = 150) // commit か before 2nd か in toggle mode
        tapKey("key_2", settleMs = 150)          // か
        flickKey("key_9", dx = -1)               // り
        tapKey("key_7", settleMs = 150)          // ま
        flickKey("key_3", dy = -1)               // す
    }

    /** Types "じゅうにねんまえ" (2-digit multi-node numeral -> 12年前) via TenKey flicks. */
    private fun typeJuuniNenMae() {
        flickKey("key_3", dx = -1)               // し
        tapKey("key_small_letter", settleMs = 150) // じ
        flickKey("key_8", dy = -1)               // ゆ
        tapKey("key_small_letter", settleMs = 150) // ゅ
        flickKey("key_1", dy = -1)               // う
        flickKey("key_5", dx = -1)               // に
        flickKey("key_5", dx = 1)                // ね
        flickKey("key_11", dy = -1)              // ん
        tapKey("key_7", settleMs = 150)          // ま
        flickKey("key_1", dx = 1)                // え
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
            incrementalSession: Boolean = false,
            qwertyRomaji: Boolean = false,
        ) {
            activeFloatingMode = floating
            activeQwertyMode = qwertyRomaji
            val keyboardOrder = if (qwertyRomaji) "[\"ROMAJI\"]" else "[\"TENKEY\"]"
            val readyKeyId = if (qwertyRomaji) "key_n" else "key_1"
            check(
                prefs.edit().clear()
                    .putString("keyboard_order_preference", keyboardOrder)
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("keyboard_floating_preference", floating)
                    .putBoolean("landscape_force_qwerty_preference", false)
                    .putBoolean("landscape_force_qwerty_romaji_preference", false)
                    .putBoolean("allow_fullscreen_mode_preference", false)
                    .putBoolean("conversion_bunsetsu_separation_preference", bunsetsuSeparation)
                    .putBoolean("conversion_bunsetsu_cursor_move_preference", bunsetsuCursorMove)
                    .putBoolean("live_conversion_preference", liveConversion)
                    .putBoolean("incremental_conversion_session_preference", incrementalSession)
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
            await("Keyboard not ready (floating=$floating, qwertyRomaji=$qwertyRomaji)") {
                keyRect(readyKeyId) != null && editorText(host!!).isEmpty()
            }
            SystemClock.sleep(350)
        }

        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")

            // ============================================================
            // 1. Bunsetsu separation + cursor move ON:
            //    - live=false (legacy & incremental)
            //    - live=true (immediate Convert tap & post-live-delay Convert tap)
            // ============================================================
            data class CursorMoveCase(
                val live: Boolean,
                val incremental: Boolean,
                val preConvertWaitMs: Long,
            )
            val cursorMoveCases = listOf(
                CursorMoveCase(live = false, incremental = false, preConvertWaitMs = 0L),
                CursorMoveCase(live = false, incremental = true, preConvertWaitMs = 0L),
                CursorMoveCase(live = true, incremental = false, preConvertWaitMs = 0L),
                CursorMoveCase(live = true, incremental = false, preConvertWaitMs = 1300L),
            )
            for (c in cursorMoveCases) {
                resetEditor(
                    bunsetsuSeparation = true,
                    bunsetsuCursorMove = true,
                    liveConversion = c.live,
                    incrementalSession = c.incremental,
                )
                typeKyouHaIiTenki()
                await("Initial candidates not shown ($c)") {
                    visibleCandidateTexts().isNotEmpty()
                }
                if (c.preConvertWaitMs > 0L) {
                    SystemClock.sleep(c.preConvertWaitMs)
                }
                val candsBeforeActivate = visibleCandidateTexts()
                // Tap 変換キー to activate bunsetsu conversion session
                tapKey("key_space", settleMs = 900)
                val candsAfterActivate = visibleCandidateTexts()
                val textAfterActivate = editorText(host!!)
                println("DEBUG $c before=$candsBeforeActivate after=$candsAfterActivate text=$textAfterActivate")
                assertTrue(
                    "Bunsetsu cursor-move activation wiped candidate strip ($c)! text=$textAfterActivate",
                    candsAfterActivate.isNotEmpty(),
                )
                assertTrue(
                    "Bunsetsu cursor-move activation did NOT split into segment candidates ($c)! " +
                        "before=$candsBeforeActivate after=$candsAfterActivate text=$textAfterActivate",
                    candsAfterActivate.first().length <= 5 && candsAfterActivate != candsBeforeActivate,
                )
                assertTrue(
                    "Bunsetsu cursor-move activation must keep composing text ($c), got=$textAfterActivate",
                    textAfterActivate.isNotEmpty() && composingRange(host!!).first >= 0,
                )
                // Press 変換キー again to cycle focused segment candidate
                tapKey("key_space", settleMs = 400)
                val candsAfterCycle = visibleCandidateTexts()
                assertTrue(
                    "Candidate strip must stay visible when cycling bunsetsu candidate ($c)",
                    candsAfterCycle.isNotEmpty(),
                )
                // Move segment focus right then left and verify segment candidates actually change!
                tapKey("key_move_cursor_right", settleMs = 450)
                val candsAfterRight = visibleCandidateTexts()
                assertTrue(
                    "Candidate strip must show different 2nd-segment candidates after moving right ($c): " +
                        "seg0=$candsAfterActivate seg1=$candsAfterRight",
                    candsAfterRight.isNotEmpty() && candsAfterRight != candsAfterActivate,
                )
                tapKey("key_soft_left", settleMs = 450)
                val candsAfterLeft = visibleCandidateTexts()
                assertTrue(
                    "Candidate strip must return to 1st-segment candidates after moving left ($c): " +
                        "seg0=$candsAfterActivate seg1=$candsAfterRight afterLeft=$candsAfterLeft",
                    candsAfterLeft.isNotEmpty() &&
                        candsAfterLeft != candsAfterRight &&
                        candsAfterLeft.first() == candsAfterActivate.first(),
                )
                // Commit with Enter
                tapKey("key_enter", settleMs = 400)
                val committed = editorText(host!!)
                assertTrue("Committed bunsetsu text must not be empty ($c)", committed.isNotEmpty())
                assertEquals("Composing span must clear on Enter ($c)", -1 to -1, composingRange(host!!))
                println("PASS bunsetsuCursorMove=true $c committed=$committed")
            }

            // ============================================================
            // 1b. Delete/Cancel during active bunsetsu cursor-move session + re-convert (live=true)
            // ============================================================
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = true)
            typeKyouHaIiTenki()
            await("Initial candidates not shown (delete/cancel)") { visibleCandidateTexts().isNotEmpty() }
            tapKey("key_space", settleMs = 700)
            val segCands1 = visibleCandidateTexts()
            assertTrue("Expected segment candidates before delete cancel: $segCands1", segCands1.isNotEmpty() && segCands1.first().length <= 5)
            tapKey("key_delete", settleMs = 500)
            assertEquals("Delete during bunsetsu session must restore raw reading", "きょうはいいてんきです", editorText(host!!))
            // Re-converting must split again cleanly
            tapKey("key_space", settleMs = 700)
            val segCands2 = visibleCandidateTexts()
            assertTrue("Re-converting after cancel must split into segment candidates: $segCands2", segCands2.isNotEmpty() && segCands2.first().length <= 5)
            tapKey("key_enter", settleMs = 400)
            assertEquals(-1 to -1, composingRange(host!!))
            println("PASS bunsetsuDeleteCancelReconvert committed=${editorText(host!!)}")

            // ============================================================
            // 1c. Mode switch (あ -> A) during active bunsetsu cursor-move session
            // ============================================================
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = true)
            typeKyouHaIiTenki()
            await("Initial candidates not shown (mode switch)") { visibleCandidateTexts().isNotEmpty() }
            tapKey("key_space", settleMs = 700)
            assertTrue("Expected active bunsetsu candidates before mode switch", visibleCandidateTexts().first().length <= 5)
            tapKey("key_switch_key_mode", settleMs = 400)
            assertEquals("Mode switch during bunsetsu session must commit composing span", -1 to -1, composingRange(host!!))
            val committedBeforeSpace = editorText(host!!)
            assertTrue("Mode switch must preserve committed bunsetsu text", committedBeforeSpace.isNotEmpty())
            tapKey("key_space", settleMs = 300)
            assertEquals(
                "Space in English mode after mode switch must insert space instead of cycling stale bunsetsu",
                "$committedBeforeSpace ",
                editorText(host!!),
            )
            println("PASS bunsetsuModeSwitch committed=${editorText(host!!)}")

            // ============================================================
            // 2b. Short first bunsetsu ("てがいたい" -> head "てが" < liveConversionStartLength=3)
            //     with cursorMove=OFF + live=ON: must convert IMMEDIATELY without 1s delay or dead-zone
            // ============================================================
            resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = false, liveConversion = true)
            check(prefs.edit().putInt("live_conversion_start_length_preference", 3).commit())
            onMain { host!!.restartEditor() }
            await("Keyboard not ready (short bunsetsu)") { keyRect("key_1") != null && editorText(host!!).isEmpty() }
            SystemClock.sleep(300)
            typeTeGaItai()
            await("Initial candidates not shown (short bunsetsu)") { visibleCandidateTexts().isNotEmpty() }
            tapKey("key_space", settleMs = 450)
            val shortBunsetsuText = editorText(host!!)
            assertTrue(
                "Short first bunsetsu 'てが' must keep tail 'いたい' after split, got=$shortBunsetsuText",
                shortBunsetsuText.endsWith("いたい"),
            )
            assertNotEquals(
                "Short first bunsetsu 'てが' must convert immediately instead of staying unconverted raw kana while isHenkan=true",
                "てがいたい",
                shortBunsetsuText,
            )
            var shortSafety = 0
            while (composingRange(host!!).first >= 0 && shortSafety < 5) {
                tapKey("key_enter", settleMs = 500)
                shortSafety++
            }
            assertEquals(-1 to -1, composingRange(host!!))
            println("PASS shortFirstBunsetsuLiveOn committed=${editorText(host!!)}")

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
            // 5. Floating keyboard + bunsetsu cursor move ON (live=false & true)
            // ============================================================
            for (live in listOf(false, true)) {
                resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = live, floating = true)
                typeKyouHaIiTenki()
                await("Floating initial candidates not shown (live=$live)") { visibleCandidateTexts().isNotEmpty() }
                val floatBefore = visibleCandidateTexts()
                tapKey("key_space", settleMs = 900)
                val floatAfter = visibleCandidateTexts()
                assertTrue(
                    "Floating bunsetsu activation must split into segment candidates (live=$live): before=$floatBefore after=$floatAfter",
                    floatAfter.isNotEmpty() && floatAfter.first().length <= 5 && floatAfter != floatBefore,
                )
                val floatingConverted = editorText(host!!)
                assertNotEquals("Floating bunsetsu conversion must remain in editor (live=$live)", "", floatingConverted)
                tapKey("key_enter", settleMs = 400)
                assertEquals(-1 to -1, composingRange(host!!))
                assertTrue("Floating bunsetsu Enter must commit non-empty text (live=$live)", editorText(host!!).isNotEmpty())
                println("PASS floating bunsetsuCursorMove=true live=$live committed=${editorText(host!!)}")
            }

            // ============================================================
            // 6. Arabic numeral orthography MUST be preserved on bunsetsu Space -> Enter
            //    (bunsetsuCursorMove=ON, liveConversion=OFF)
            // ============================================================
            val numeralCases = listOf(
                Triple("よじごふんにおきる", "4時5分に起きる") { typeYoJiGoFunNiOkiru() },
                Triple("よじにいきます", "4時に行きます") { typeYoJiNiIkimasu() },
                Triple("いっしゅうかんまえ", "1週間前") { typeIsshuukanMae() },
                Triple("にしゅうかんかかります", "2週間かかります") { typeNishuukanKakarimasu() },
                Triple("じゅうにねんまえ", "12年前") { typeJuuniNenMae() },
            )
            for ((reading, expectedArabic, typer) in numeralCases) {
                resetEditor(bunsetsuSeparation = true, bunsetsuCursorMove = true, liveConversion = false)
                typer()
                await("Expected reading $reading") { editorText(host!!) == reading }
                await("Expected Arabic top candidate $expectedArabic before Space") {
                    visibleCandidateTexts().firstOrNull() == expectedArabic
                }
                tapKey("key_space", settleMs = 900)
                val segCandsAfterSpace = visibleCandidateTexts()
                assertTrue(
                    "Bunsetsu conversion for $reading must keep active composing span, range=${composingRange(host!!)}",
                    composingRange(host!!).first >= 0,
                )
                assertTrue(
                    "Bunsetsu conversion for $reading must split into segment candidates, got=$segCandsAfterSpace",
                    segCandsAfterSpace.isNotEmpty() && segCandsAfterSpace.first().length < expectedArabic.length,
                )
                assertEquals(
                    "Bunsetsu conversion for $reading must keep composing text with Arabic numerals",
                    expectedArabic,
                    editorText(host!!),
                )
                tapKey("key_enter", settleMs = 400)
                assertEquals(
                    "Bunsetsu Space -> Enter must preserve Arabic numeral orthography for $reading",
                    expectedArabic,
                    editorText(host!!),
                )
                assertEquals(-1 to -1, composingRange(host!!))
                println("PASS numeralBunsetsu reading=$reading committed=${editorText(host!!)} seg0=${segCandsAfterSpace.first()}")
            }

            // ============================================================
            // 7. QWERTY Romaji trailing 'n' -> immediate Space MUST convert on 1st Space
            //    (liveConversion=OFF, bunsetsuSeparation=OFF)
            // ============================================================
            resetEditor(
                bunsetsuSeparation = false,
                bunsetsuCursorMove = false,
                liveConversion = false,
                qwertyRomaji = true,
            )
            for (trial in 1..5) {
                onMain { host!!.restartEditor() }
                await("QWERTY Romaji not ready (n trial $trial)") {
                    keyRect("key_n") != null && editorText(host!!).isEmpty()
                }
                SystemClock.sleep(200)
                // Tap 'n' with ZERO settle delay so candidates are still unpublished (strip=null, items=0),
                // then IMMEDIATELY tap Space to flush 'ｎ' -> 'ん' and enter conversion on 1st Space!
                tapKey("key_n", settleMs = 0)
                tapKey("key_space", settleMs = 600)
                await("Candidates for flushed 'ん' not visible (trial $trial)") {
                    visibleCandidateTexts().isNotEmpty()
                }
                val afterFirstSpace = editorText(host!!)
                assertEquals("Trial $trial: 1st Space after 'n' must flush to 'ん'", "ん", afterFirstSpace)
                // If 1st Space entered henkan (selected index 0 = "ん"), a 2nd Space advances to candidate #1 (!= "ん").
                // If 1st Space was dropped (henkan=false), 2nd Space would only select candidate #0 ("ん")!
                tapKey("key_space", settleMs = 350)
                val afterSecondSpace = editorText(host!!)
                assertTrue(
                    "Trial $trial: 2nd Space must keep non-empty active composing text, got='$afterSecondSpace' range=${composingRange(host!!)}",
                    afterSecondSpace.isNotEmpty() && composingRange(host!!).first >= 0,
                )
                assertNotEquals(
                    "Trial $trial: 1st Space after trailing 'n' was dropped! 2nd Space stayed on 'ん' instead of cycling to candidate #1 (cands=${visibleCandidateTexts()})",
                    "ん",
                    afterSecondSpace,
                )
                tapKey("key_return", settleMs = 300)
                assertEquals(-1 to -1, composingRange(host!!))
                println("PASS qwertyTrailingN trial=$trial secondCandidate=$afterSecondSpace")
            }

            // Also verify multi-char word ending with trailing 'n' ("kan" -> "かん" -> immediate Space converts on 1st Space)
            for (trial in 1..3) {
                onMain { host!!.restartEditor() }
                await("QWERTY Romaji not ready (kan trial $trial)") {
                    keyRect("key_k") != null && editorText(host!!).isEmpty()
                }
                SystemClock.sleep(200)
                tapKey("key_k", settleMs = 40)
                tapKey("key_a", settleMs = 40)
                tapKey("key_n", settleMs = 0)
                tapKey("key_space", settleMs = 600)
                val convertedOnFirstSpace = editorText(host!!)
                assertTrue(
                    "Trial $trial: 'kan' + immediate Space must keep non-empty active composing text, got='$convertedOnFirstSpace' range=${composingRange(host!!)}",
                    convertedOnFirstSpace.isNotEmpty() && composingRange(host!!).first >= 0,
                )
                assertNotEquals(
                    "Trial $trial: 'kan' + immediate Space must convert on 1st Space instead of staying 'かん'",
                    "かん",
                    convertedOnFirstSpace,
                )
                assertNotEquals(
                    "Trial $trial: 'kan' + immediate Space must flush trailing 'ｎ'",
                    "かｎ",
                    convertedOnFirstSpace,
                )
                tapKey("key_return", settleMs = 300)
                assertEquals(-1 to -1, composingRange(host!!))
                println("PASS qwertyTrailingKan trial=$trial converted=$convertedOnFirstSpace")
            }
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
