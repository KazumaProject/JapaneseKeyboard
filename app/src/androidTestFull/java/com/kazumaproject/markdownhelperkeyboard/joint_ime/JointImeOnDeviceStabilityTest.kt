package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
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

    private fun flick(id: String, dx: Int = 0, dy: Int = 0, jitterPxX: Float = 0f, jitterPxY: Float = 0f) {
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
            SystemClock.sleep(25)
        }
        SystemClock.sleep(90)
    }

    /** Type a hiragana string via real 12-key flick gestures with optional thumb jitter. */
    private fun typeHiragana(hiragana: String, jitterPxX: Float = 0f, jitterPxY: Float = 0f) {
        for (ch in hiragana) {
            when (ch) {
                'あ' -> flick("key_1", 0, 0, jitterPxX, jitterPxY)
                'い' -> flick("key_1", -1, 0, jitterPxX, jitterPxY)
                'う' -> flick("key_1", 0, -1, jitterPxX, jitterPxY)
                'え' -> flick("key_1", 1, 0, jitterPxX, jitterPxY)
                'お' -> flick("key_1", 0, 1, jitterPxX, jitterPxY)
                'か' -> flick("key_2", 0, 0, jitterPxX, jitterPxY)
                'き' -> flick("key_2", -1, 0, jitterPxX, jitterPxY)
                'く' -> flick("key_2", 0, -1, jitterPxX, jitterPxY)
                'け' -> flick("key_2", 1, 0, jitterPxX, jitterPxY)
                'こ' -> flick("key_2", 0, 1, jitterPxX, jitterPxY)
                'が' -> { flick("key_2", 0, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ぎ' -> { flick("key_2", -1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ぐ' -> { flick("key_2", 0, -1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'げ' -> { flick("key_2", 1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ご' -> { flick("key_2", 0, 1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'さ' -> flick("key_3", 0, 0, jitterPxX, jitterPxY)
                'し' -> flick("key_3", -1, 0, jitterPxX, jitterPxY)
                'す' -> flick("key_3", 0, -1, jitterPxX, jitterPxY)
                'せ' -> flick("key_3", 1, 0, jitterPxX, jitterPxY)
                'そ' -> flick("key_3", 0, 1, jitterPxX, jitterPxY)
                'ざ' -> { flick("key_3", 0, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'じ' -> { flick("key_3", -1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ず' -> { flick("key_3", 0, -1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ぜ' -> { flick("key_3", 1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ぞ' -> { flick("key_3", 0, 1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'た' -> flick("key_4", 0, 0, jitterPxX, jitterPxY)
                'ち' -> flick("key_4", -1, 0, jitterPxX, jitterPxY)
                'つ' -> flick("key_4", 0, -1, jitterPxX, jitterPxY)
                'て' -> flick("key_4", 1, 0, jitterPxX, jitterPxY)
                'と' -> flick("key_4", 0, 1, jitterPxX, jitterPxY)
                'だ' -> { flick("key_4", 0, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'っ' -> { flick("key_4", 0, -1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'で' -> { flick("key_4", 1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ど' -> { flick("key_4", 0, 1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'な' -> flick("key_5", 0, 0, jitterPxX, jitterPxY)
                'に' -> flick("key_5", -1, 0, jitterPxX, jitterPxY)
                'ぬ' -> flick("key_5", 0, -1, jitterPxX, jitterPxY)
                'ね' -> flick("key_5", 1, 0, jitterPxX, jitterPxY)
                'の' -> flick("key_5", 0, 1, jitterPxX, jitterPxY)
                'は' -> flick("key_6", 0, 0, jitterPxX, jitterPxY)
                'ひ' -> flick("key_6", -1, 0, jitterPxX, jitterPxY)
                'ふ' -> flick("key_6", 0, -1, jitterPxX, jitterPxY)
                'へ' -> flick("key_6", 1, 0, jitterPxX, jitterPxY)
                'ほ' -> flick("key_6", 0, 1, jitterPxX, jitterPxY)
                'べ' -> { flick("key_6", 1, 0, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ま' -> flick("key_7", 0, 0, jitterPxX, jitterPxY)
                'み' -> flick("key_7", -1, 0, jitterPxX, jitterPxY)
                'む' -> flick("key_7", 0, -1, jitterPxX, jitterPxY)
                'め' -> flick("key_7", 1, 0, jitterPxX, jitterPxY)
                'も' -> flick("key_7", 0, 1, jitterPxX, jitterPxY)
                'や' -> flick("key_8", 0, 0, jitterPxX, jitterPxY)
                'ゆ' -> flick("key_8", 0, -1, jitterPxX, jitterPxY)
                'よ' -> flick("key_8", 0, 1, jitterPxX, jitterPxY)
                'ょ' -> { flick("key_8", 0, 1, jitterPxX, jitterPxY); flick("key_small_letter", 0, 0) }
                'ら' -> flick("key_9", 0, 0, jitterPxX, jitterPxY)
                'り' -> flick("key_9", -1, 0, jitterPxX, jitterPxY)
                'る' -> flick("key_9", 0, -1, jitterPxX, jitterPxY)
                'れ' -> flick("key_9", 1, 0, jitterPxX, jitterPxY)
                'ろ' -> flick("key_9", 0, 1, jitterPxX, jitterPxY)
                'わ' -> flick("key_11", 0, 0, jitterPxX, jitterPxY)
                'を' -> flick("key_11", -1, 0, jitterPxX, jitterPxY)
                'ん' -> flick("key_11", 0, -1, jitterPxX, jitterPxY)
                'ー' -> flick("key_11", 1, 0, jitterPxX, jitterPxY)
                else -> error("Unsupported char in test helper: $ch")
            }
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
}
