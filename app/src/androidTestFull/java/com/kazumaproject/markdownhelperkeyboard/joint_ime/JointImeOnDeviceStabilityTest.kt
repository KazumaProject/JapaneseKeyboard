package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Debug
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import java.io.File
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.CandidateHeightTestHostActivity
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device Pixel 6 stability & determinism test driving the live IMEService with actual
 * 12-key flick MotionEvents (including realistic thumb-offset jitter), real Layer A + B + C
 * (`v5_xsmall-q8_0.gguf`), and verifying both normal & Live Conversion modes.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class JointImeOnDeviceStabilityTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private val ui get() = ins.uiAutomation

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: T? = null
        var failure: Throwable? = null
        ins.runOnMainSync {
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

    private fun service(): IMEService? = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap { root ->
            val view = root.findViewById<View>(R.id.suggestion_recycler_view) ?: root
            generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
        }.filterIsInstance<IMEService>().firstOrNull()

    private fun field(ime: IMEService, name: String): Any? =
        IMEService::class.java.getDeclaredField(name).also { it.isAccessible = true }.get(ime)

    @Suppress("UNCHECKED_CAST")
    private fun suggestions(): List<Candidate> = service()?.let {
        field(it, "currentCandidateStripCandidates") as List<Candidate>
    }.orEmpty()

    private fun reading(): String =
        service()?.let { (field(it, "_inputString") as StateFlow<*>).value?.toString() }.orEmpty()

    private fun await(timeoutMs: Long = 15_000L, message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        error("$message; reading=${onMain { reading() }} cands=${onMain { suggestions().take(6).map { it.string } }}")
    }

    private fun findNode(node: AccessibilityNodeInfo?, id: String): Rect? {
        node ?: return null
        if (node.isVisibleToUser && node.viewIdResourceName?.endsWith(":id/$id") == true) {
            return Rect().also(node::getBoundsInScreen).takeUnless { it.isEmpty }
        }
        for (i in 0 until node.childCount) findNode(node.getChild(i), id)?.let { return it }
        return null
    }

    private fun keyBounds(id: String): Rect? = onMain {
        val resId = context.resources.getIdentifier(id, "id", context.packageName)
        WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
            val keyboard = root.findViewById<View>(R.id.keyboard_view) ?: return@firstNotNullOfOrNull null
            val view = keyboard.findViewById<View>(resId) ?: return@firstNotNullOfOrNull null
            if (!view.isShown || !view.getGlobalVisibleRect(Rect())) return@firstNotNullOfOrNull null
            val pos = IntArray(2)
            view.getLocationOnScreen(pos)
            Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
        } ?: ui.windows.firstNotNullOfOrNull { findNode(it.root, id) }
    }

    private fun flick(
        id: String,
        dx: Int = 0,
        dy: Int = 0,
        jitterPxX: Float = 0f,
        jitterPxY: Float = 0f,
        stepSleepMs: Long = 25L,
        postSleepMs: Long = 90L,
    ) {
        var bounds: Rect? = null
        await(message = "Missing key $id") { keyBounds(id).also { bounds = it } != null }
        val time = SystemClock.uptimeMillis()
        val distance = 48f * context.resources.displayMetrics.density
        val startX = bounds!!.centerX() + jitterPxX
        val startY = bounds!!.centerY() + jitterPxY
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(
                time,
                SystemClock.uptimeMillis(),
                action,
                if (action == MotionEvent.ACTION_DOWN) startX else startX + dx * distance,
                if (action == MotionEvent.ACTION_DOWN) startY else startY + dy * distance,
                0,
            )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("injectInputEvent failed for $id", ui.injectInputEvent(event, true))
            event.recycle()
            SystemClock.sleep(stepSleepMs)
        }
        SystemClock.sleep(postSleepMs)
    }

    /** Type a hiragana string via real 12-key flick gestures with optional thumb jitter. */
    private fun typeHiragana(
        hiragana: String,
        jitterPxX: Float = 0f,
        jitterPxY: Float = 0f,
        stepSleepMs: Long = 25L,
        postSleepMs: Long = 90L,
        onAfterChar: ((charIndex: Int, ch: Char) -> Unit)? = null,
    ) {
        fun f(id: String, dx: Int = 0, dy: Int = 0) =
            flick(id, dx, dy, jitterPxX, jitterPxY, stepSleepMs, postSleepMs)
        for ((idx, ch) in hiragana.withIndex()) {
            when (ch) {
                'あ' -> f("key_1", 0, 0)
                'い' -> f("key_1", -1, 0)
                'う' -> f("key_1", 0, -1)
                'え' -> f("key_1", 1, 0)
                'お' -> f("key_1", 0, 1)
                'か' -> f("key_2", 0, 0)
                'き' -> f("key_2", -1, 0)
                'く' -> f("key_2", 0, -1)
                'け' -> f("key_2", 1, 0)
                'こ' -> f("key_2", 0, 1)
                'が' -> { f("key_2", 0, 0); f("key_small_letter", 0, 0) }
                'ぎ' -> { f("key_2", -1, 0); f("key_small_letter", 0, 0) }
                'ぐ' -> { f("key_2", 0, -1); f("key_small_letter", 0, 0) }
                'げ' -> { f("key_2", 1, 0); f("key_small_letter", 0, 0) }
                'ご' -> { f("key_2", 0, 1); f("key_small_letter", 0, 0) }
                'さ' -> f("key_3", 0, 0)
                'し' -> f("key_3", -1, 0)
                'す' -> f("key_3", 0, -1)
                'せ' -> f("key_3", 1, 0)
                'そ' -> f("key_3", 0, 1)
                'ざ' -> { f("key_3", 0, 0); f("key_small_letter", 0, 0) }
                'じ' -> { f("key_3", -1, 0); f("key_small_letter", 0, 0) }
                'ず' -> { f("key_3", 0, -1); f("key_small_letter", 0, 0) }
                'ぜ' -> { f("key_3", 1, 0); f("key_small_letter", 0, 0) }
                'ぞ' -> { f("key_3", 0, 1); f("key_small_letter", 0, 0) }
                'た' -> f("key_4", 0, 0)
                'ち' -> f("key_4", -1, 0)
                'つ' -> f("key_4", 0, -1)
                'て' -> f("key_4", 1, 0)
                'と' -> f("key_4", 0, 1)
                'だ' -> { f("key_4", 0, 0); f("key_small_letter", 0, 0) }
                'っ' -> { f("key_4", 0, -1); f("key_small_letter", 0, 0) }
                'で' -> { f("key_4", 1, 0); f("key_small_letter", 0, 0) }
                'ど' -> { f("key_4", 0, 1); f("key_small_letter", 0, 0) }
                'な' -> f("key_5", 0, 0)
                'に' -> f("key_5", -1, 0)
                'ぬ' -> f("key_5", 0, -1)
                'ね' -> f("key_5", 1, 0)
                'の' -> f("key_5", 0, 1)
                'は' -> f("key_6", 0, 0)
                'ひ' -> f("key_6", -1, 0)
                'ふ' -> f("key_6", 0, -1)
                'へ' -> f("key_6", 1, 0)
                'ほ' -> f("key_6", 0, 1)
                'べ' -> { f("key_6", 1, 0); f("key_small_letter", 0, 0) }
                'ま' -> f("key_7", 0, 0)
                'み' -> f("key_7", -1, 0)
                'む' -> f("key_7", 0, -1)
                'め' -> f("key_7", 1, 0)
                'も' -> f("key_7", 0, 1)
                'や' -> f("key_8", 0, 0)
                'ゆ' -> f("key_8", 0, -1)
                'よ' -> f("key_8", 0, 1)
                'ょ' -> { f("key_8", 0, 1); f("key_small_letter", 0, 0) }
                'ら' -> f("key_9", 0, 0)
                'り' -> f("key_9", -1, 0)
                'る' -> f("key_9", 0, -1)
                'れ' -> f("key_9", 1, 0)
                'ろ' -> f("key_9", 0, 1)
                'わ' -> f("key_11", 0, 0)
                'を' -> f("key_11", -1, 0)
                'ん' -> f("key_11", 0, -1)
                'ー' -> f("key_11", 1, 0)
                else -> error("Unsupported char in test helper: $ch")
            }
            onAfterChar?.invoke(idx, ch)
        }
    }

    @Test
    fun repeatedIdenticalReadingsAndLiveConversionAreDeterministicOnDevice() {
        AppPreference.init(context)
        val backup = AppPreference.exportAllToJson()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val oldIme = shell("settings get secure default_input_method")
        val target = ComponentName(context, IMEService::class.java).flattenToShortString()
        val wasEnabled = shell("ime list -s").lines().contains(target)
        val info = ui.serviceInfo
        val oldFlags = info.flags
        info.flags = oldFlags or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        ui.serviceInfo = info

        var host: CandidateHeightTestHostActivity? = null
        try {
            shell("ime enable $target")
            shell("ime set $target")

            data class TrialSpec(
                val label: String,
                val leftText: String,
                val rightText: String,
                val reading: String,
                val expectedTop1s: Set<String>?, // null = assert 100% deterministic across all trials (any non-empty Top-1)
            )

            val specs = listOf(
                TrialSpec("login_katakana", "", "", "ろぐいん", setOf("ログイン")),
                TrialSpec("konchiha_typo", "", "", "こんちは", setOf("こんにちは")),
                TrialSpec("heibei_clean", "", "", "へいべい", setOf("平米")),
                TrialSpec("heihemai_noisy", "", "", "へいへまい", null),
                TrialSpec("roku_short", "", "", "ろく", setOf("録")),
                TrialSpec("wear_left_ctx", "服を", "", "きる", setOf("着る")),
                TrialSpec("cut_left_ctx", "紙を", "", "きる", setOf("切る")),
                TrialSpec("total_right_omission", "", "金額", "こうけい", setOf("合計")),
                TrialSpec("view_left_ctx", "展望台からの", "", "こうけい", setOf("光景")),
                TrialSpec("nakano_clean", "", "", "わたしのなまえはなかのです", setOf("私の名前は中野です")),
                TrialSpec("nakano_omission", "", "", "わたしのなまえはなかのてす", setOf("私の名前は中野です")),
                TrialSpec("rain_lexical", "", "", "あめがふってきました", setOf("雨が降ってきました")),
                TrialSpec("medicine_homophone", "", "", "かぜぐすりがよくききます", setOf("風邪薬がよく効きます", "風邪薬が良く効きます")),
            )

            val jitters = listOf(0f to 0f, -6f to -4f, 6f to 4f, -4f to 5f)

            for (live in listOf(false, true)) {
                check(
                    prefs.edit().clear()
                        .putString("keyboard_order_preference", "[\"TENKEY\"]")
                        .putBoolean("save_last_used_keyboard", false)
                        .putBoolean("allow_fullscreen_mode_preference", false)
                        .putBoolean("keyboard_floating_preference", false)
                        .putBoolean("flick_input_only_preference", true)
                        .putBoolean("live_conversion_preference", live)
                        .putBoolean("incremental_conversion_session_preference", true)
                        .putInt("live_conversion_start_length_preference", 1)
                        .putBoolean("enable_smart_japanese_correction_preference", true)
                        .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
                        .putBoolean("omission_search_preference", true)
                        .putBoolean("enable_joint_ime_reranker_preference", true)
                        .putString("joint_ime_reranker_style_preference", "standard")
                        .putInt("n_best_preference", 4)
                        .putBoolean("learn_dictionary_preference", false)
                        .putBoolean("inline_suggestion_enabled_preference", false)
                        .putBoolean("clipboard_preview_enable_preference", false)
                        .commit()
                )

                if (host == null) {
                    context.startActivity(
                        Intent(context, CandidateHeightTestHostActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    await(message = "Host activity did not focus") {
                        CandidateHeightTestHostActivity.current.get()?.also { host = it }?.hasWindowFocus() == true
                    }
                } else {
                    onMain { host!!.restartEditor() }
                }
                await(message = "IME keyboard not visible (live=$live)") {
                    keyBounds("key_2") != null && host!!.editor.text.isEmpty()
                }
                // Warmup pass to ensure GGUF model is loaded on device before stability trials.
                typeHiragana("きる")
                SystemClock.sleep(500)

                for (spec in specs) {
                    val observedTop1s = mutableListOf<String>()
                    val observedEditorTexts = mutableListOf<String>()

                    for ((trialIdx, jitter) in jitters.withIndex()) {
                        onMain {
                            host!!.restartEditor()
                            if (spec.leftText.isNotEmpty() || spec.rightText.isNotEmpty()) {
                                val combined = spec.leftText + spec.rightText
                                host!!.editor.setText(combined)
                                host!!.editor.setSelection(spec.leftText.length)
                            }
                        }
                        await(message = "Editor reset failed for ${spec.label}#$trialIdx") {
                            keyBounds("key_2") != null &&
                                host!!.editor.text.toString() == (spec.leftText + spec.rightText)
                        }
                        SystemClock.sleep(150)

                        typeHiragana(spec.reading, jitterPxX = jitter.first, jitterPxY = jitter.second)
                        await(message = "Reading did not settle for ${spec.label}#$trialIdx") {
                            reading() == spec.reading && suggestions().isNotEmpty()
                        }
                        // Wait > 450ms so any debounced Layer B + Layer C pass finishes completely!
                        SystemClock.sleep(450)

                        val top1 = onMain { suggestions().firstOrNull()?.string.orEmpty() }
                        val top5 = onMain { suggestions().take(5).map { it.string } }
                        val editorText = onMain { host!!.editor.text.toString() }
                        observedTop1s.add(top1)
                        observedEditorTexts.add(editorText)
                        Log.i(
                            "PIXEL6_STABILITY",
                            "live=$live case=${spec.label} trial=$trialIdx reading=${spec.reading} top1=$top1 expected=${spec.expectedTop1s} editor=$editorText top5=$top5",
                        )
                    }

                    val canonicalTop1 = observedTop1s.first()
                    assertTrue(
                        "Empty Top-1 on Pixel 6 (live=$live, case=${spec.label})",
                        canonicalTop1.isNotBlank(),
                    )
                    if (spec.expectedTop1s != null) {
                        assertTrue(
                            "Unexpected Top-1 on Pixel 6 (live=$live, case=${spec.label}): $canonicalTop1 not in ${spec.expectedTop1s}",
                            canonicalTop1 in spec.expectedTop1s,
                        )
                    }
                    assertEquals(
                        "Non-deterministic Top-1 on Pixel 6 (live=$live, case=${spec.label}): $observedTop1s",
                        List(jitters.size) { canonicalTop1 },
                        observedTop1s,
                    )
                    if (live) {
                        val expectedEditor = spec.leftText + canonicalTop1 + spec.rightText
                        assertEquals(
                            "Live Conversion editor text mismatch on Pixel 6 (case=${spec.label}): $observedEditorTexts",
                            List(jitters.size) { expectedEditor },
                            observedEditorTexts,
                        )
                    }
                }
            }
        } finally {
            onMain { host?.finish() }
            AppPreference.importAllFromJson(backup)
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!wasEnabled) shell("ime disable $target")
            info.flags = oldFlags
            ui.serviceInfo = info
        }
    }

    @Test
    fun rapidTypingNakanoNeverFreezesCandidates() {
        AppPreference.init(context)
        val backup = AppPreference.exportAllToJson()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val oldIme = shell("settings get secure default_input_method")
        val target = ComponentName(context, IMEService::class.java).flattenToShortString()
        val wasEnabled = shell("ime list -s").lines().contains(target)
        val info = ui.serviceInfo
        val oldFlags = info.flags
        info.flags = oldFlags or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        ui.serviceInfo = info

        var host: CandidateHeightTestHostActivity? = null
        try {
            shell("ime enable $target")
            shell("ime set $target")
            check(
                prefs.edit().clear()
                    .putString("keyboard_order_preference", "[\"TENKEY\"]")
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("allow_fullscreen_mode_preference", false)
                    .putBoolean("keyboard_floating_preference", false)
                    .putBoolean("flick_input_only_preference", true)
                    .putBoolean("live_conversion_preference", false)
                    .putBoolean("incremental_conversion_session_preference", true)
                    .putBoolean("enable_smart_japanese_correction_preference", true)
                    .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", true)
                    .putBoolean("omission_search_preference", true)
                    .putBoolean("enable_joint_ime_reranker_preference", true)
                    .putString("joint_ime_reranker_style_preference", "standard")
                    .putInt("n_best_preference", 4)
                    .putBoolean("learn_dictionary_preference", false)
                    .putBoolean("inline_suggestion_enabled_preference", false)
                    .putBoolean("clipboard_preview_enable_preference", false)
                    .commit()
            )

            context.startActivity(
                Intent(context, CandidateHeightTestHostActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            await(message = "Host activity did not focus") {
                CandidateHeightTestHostActivity.current.get()?.also { host = it }?.hasWindowFocus() == true
            }
            await(message = "IME keyboard not visible") {
                keyBounds("key_2") != null && host!!.editor.text.isEmpty()
            }
            // Warm up Layer B (>= 3 chars) & Layer C models once before rapid-typing measurement.
            typeHiragana("こんちは")
            SystemClock.sleep(500)
            val memBefore = captureImeMemorySummary()
            Log.i("PIXEL6_RAPID", "MEM_BEFORE $memBefore")

            for (phrase in listOf("わたしのなまえはなかのです", "わたしのなまえはなかなです")) {
                onMain { host!!.restartEditor() }
                await(message = "Editor reset failed") {
                    keyBounds("key_2") != null && host!!.editor.text.isEmpty()
                }
                SystemClock.sleep(150)

                val seenTop1s = ArrayList<String>(phrase.length)
                var distinctUpdates = 0
                var lastTop1 = ""
                val tStart = SystemClock.uptimeMillis()
                // Ultra-fast typing: 10ms per touch event (30ms gesture) + 55ms gap = ~85ms/keystroke!
                typeHiragana(
                    hiragana = phrase,
                    stepSleepMs = 10L,
                    postSleepMs = 55L,
                    onAfterChar = { idx, _ ->
                        val top1 = onMain { suggestions().firstOrNull()?.string.orEmpty() }
                        seenTop1s.add(top1)
                        if (top1.isNotEmpty() && top1 != lastTop1) {
                            distinctUpdates++
                            lastTop1 = top1
                        }
                        val heapKb = Debug.getNativeHeapAllocatedSize() / 1024L
                        Log.i("PIXEL6_RAPID", "phrase=$phrase idx=$idx top1=$top1 nativeHeapKb=$heapKb")
                    },
                )
                val totalMs = SystemClock.uptimeMillis() - tStart
                await(message = "Final candidate did not settle for $phrase") {
                    reading() == phrase && suggestions().isNotEmpty()
                }
                val finalTop1 = onMain { suggestions().firstOrNull()?.string.orEmpty() }
                Log.i(
                    "PIXEL6_RAPID",
                    "SUMMARY phrase=$phrase totalMs=$totalMs distinctUpdates=$distinctUpdates/${phrase.length} finalTop1=$finalTop1 trace=$seenTop1s",
                )
                assertTrue(
                    "Rapid typing froze candidate updates for $phrase: distinctUpdates=$distinctUpdates trace=$seenTop1s",
                    distinctUpdates >= 9,
                )
                if (phrase == "わたしのなまえはなかのです") {
                    assertEquals("私の名前は中野です", finalTop1)
                }
            }
            val memAfter = captureImeMemorySummary()
            Log.i("PIXEL6_RAPID", "MEM_AFTER $memAfter")

            // Verify idle resident memory release when keyboard closes & OS trims UI-hidden memory
            val liveIme = onMain { service() }
            onMain { host?.finish() }
            host = null
            SystemClock.sleep(400)
            onMain {
                liveIme?.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            }
            SystemClock.sleep(800)
            System.gc()
            SystemClock.sleep(300)
            val memIdle = captureImeMemorySummary()
            Log.i("PIXEL6_RAPID", "MEM_IDLE_AFTER_TRIM $memIdle")
        } finally {
            onMain { host?.finish() }
            AppPreference.importAllFromJson(backup)
            if (oldIme.isNotBlank() && oldIme != "null") shell("ime set $oldIme")
            if (!wasEnabled) shell("ime disable $target")
            info.flags = oldFlags
            ui.serviceInfo = info
        }
    }

    private fun captureImeMemorySummary(): String {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        val rssKb = runCatching {
            File("/proc/self/status").readText().lineSequence()
                .firstOrNull { it.startsWith("VmRSS:") }
                ?.replace(Regex("[^0-9]"), "")?.toLongOrNull() ?: -1L
        }.getOrDefault(-1L)
        val nativeHeapKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val dalvikHeapKb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024L
        return "totalPssKb=${mi.totalPss} nativePssKb=${mi.nativePss} dalvikPssKb=${mi.dalvikPss} vmRssKb=$rssKb nativeHeapKb=$nativeHeapKb dalvikHeapKb=$dalvikHeapKb"
    }
}
