package com.kazumaproject.markdownhelperkeyboard

import android.content.Intent
import android.graphics.PointF
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

/**
 * Physical-device end-to-end Japanese TenKey flick-to-display latency benchmark.
 *
 * Injects real Touchscreen MotionEvents (ACTION_DOWN -> ACTION_MOVE -> ACTION_UP) on the TenKey
 * layout and measures nanosecond-precision total latency from finger release (ACTION_UP) until:
 *  1) Editor composing text is updated (`EditText.doAfterTextChanged`) -> `flick_to_text_ms`
 *  2) Candidate bar RecyclerView is ready to draw (`OnPreDrawListener`) -> `flick_to_candidate_ms`
 * plus stage breakdowns (`touch->request`, `request->preview`, `request->engine`), memory (PSS),
 * and candidate ordering parity across Live Conversion ON and OFF (BEFORE vs AFTER).
 */
@RunWith(AndroidJUnit4::class)
class JapaneseFlickLatencyDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val ui get() = instrumentation.uiAutomation
    private val args get() = InstrumentationRegistry.getArguments()

    private enum class FlickDir(val dx: Float, val dy: Float) {
        CENTER(0f, 0f),
        LEFT(-110f, 0f),
        UP(0f, -110f),
        RIGHT(110f, 0f),
        DOWN(0f, 110f),
    }

    private enum class TfbiDir(val dx: Float, val dy: Float) {
        TAP(0f, 0f),
        RIGHT(150f, 0f),
        DOWN_RIGHT(180f, 126f),
        DOWN(0f, 150f),
        DOWN_LEFT(-126f, 180f),
        LEFT(-150f, 0f),
        UP_LEFT(-126f, -180f),
        UP(0f, -150f),
        UP_RIGHT(180f, -126f),
    }

    private data class SumireStep(val keyLabel: String, val first: TfbiDir, val second: TfbiDir)

    private fun sumireStepForChar(ch: Char): SumireStep = when (ch) {
        'あ' -> SumireStep("あ", TfbiDir.TAP, TfbiDir.TAP)
        'い' -> SumireStep("あ", TfbiDir.LEFT, TfbiDir.LEFT)
        'う' -> SumireStep("あ", TfbiDir.UP, TfbiDir.UP)
        'え' -> SumireStep("あ", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'お' -> SumireStep("あ", TfbiDir.DOWN, TfbiDir.DOWN)
        'ぁ' -> SumireStep("あ", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'ぃ' -> SumireStep("あ", TfbiDir.LEFT, TfbiDir.DOWN_LEFT)
        'ぅ' -> SumireStep("あ", TfbiDir.UP, TfbiDir.UP_LEFT)
        'ぇ' -> SumireStep("あ", TfbiDir.RIGHT, TfbiDir.DOWN_RIGHT)
        'ぉ' -> SumireStep("あ", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)

        'か' -> SumireStep("か", TfbiDir.TAP, TfbiDir.TAP)
        'き' -> SumireStep("か", TfbiDir.LEFT, TfbiDir.LEFT)
        'く' -> SumireStep("か", TfbiDir.UP, TfbiDir.UP)
        'け' -> SumireStep("か", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'こ' -> SumireStep("か", TfbiDir.DOWN, TfbiDir.DOWN)
        'が' -> SumireStep("か", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'ぎ' -> SumireStep("か", TfbiDir.LEFT, TfbiDir.DOWN_LEFT)
        'ぐ' -> SumireStep("か", TfbiDir.UP, TfbiDir.UP_LEFT)
        'げ' -> SumireStep("か", TfbiDir.RIGHT, TfbiDir.DOWN_RIGHT)
        'ご' -> SumireStep("か", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)

        'さ' -> SumireStep("さ", TfbiDir.TAP, TfbiDir.TAP)
        'し' -> SumireStep("さ", TfbiDir.LEFT, TfbiDir.LEFT)
        'す' -> SumireStep("さ", TfbiDir.UP, TfbiDir.UP)
        'せ' -> SumireStep("さ", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'そ' -> SumireStep("さ", TfbiDir.DOWN, TfbiDir.DOWN)
        'ざ' -> SumireStep("さ", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'じ' -> SumireStep("さ", TfbiDir.LEFT, TfbiDir.DOWN_LEFT)
        'ず' -> SumireStep("さ", TfbiDir.UP, TfbiDir.UP_LEFT)
        'ぜ' -> SumireStep("さ", TfbiDir.RIGHT, TfbiDir.DOWN_RIGHT)
        'ぞ' -> SumireStep("さ", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)

        'た' -> SumireStep("た", TfbiDir.TAP, TfbiDir.TAP)
        'ち' -> SumireStep("た", TfbiDir.LEFT, TfbiDir.LEFT)
        'つ' -> SumireStep("た", TfbiDir.UP, TfbiDir.UP)
        'て' -> SumireStep("た", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'と' -> SumireStep("た", TfbiDir.DOWN, TfbiDir.DOWN)
        'だ' -> SumireStep("た", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'ぢ' -> SumireStep("た", TfbiDir.LEFT, TfbiDir.DOWN_LEFT)
        'っ' -> SumireStep("た", TfbiDir.UP, TfbiDir.UP_RIGHT)
        'づ' -> SumireStep("た", TfbiDir.UP, TfbiDir.UP_LEFT)
        'で' -> SumireStep("た", TfbiDir.RIGHT, TfbiDir.DOWN_RIGHT)
        'ど' -> SumireStep("た", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)

        'な' -> SumireStep("な", TfbiDir.TAP, TfbiDir.TAP)
        'に' -> SumireStep("な", TfbiDir.LEFT, TfbiDir.LEFT)
        'ぬ' -> SumireStep("な", TfbiDir.UP, TfbiDir.UP)
        'ね' -> SumireStep("な", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'の' -> SumireStep("な", TfbiDir.DOWN, TfbiDir.DOWN)

        'は' -> SumireStep("は", TfbiDir.TAP, TfbiDir.TAP)
        'ひ' -> SumireStep("は", TfbiDir.LEFT, TfbiDir.LEFT)
        'ふ' -> SumireStep("は", TfbiDir.UP, TfbiDir.UP)
        'へ' -> SumireStep("は", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'ほ' -> SumireStep("は", TfbiDir.DOWN, TfbiDir.DOWN)
        'ば' -> SumireStep("は", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'び' -> SumireStep("は", TfbiDir.LEFT, TfbiDir.DOWN_LEFT)
        'ぶ' -> SumireStep("は", TfbiDir.UP, TfbiDir.UP_LEFT)
        'べ' -> SumireStep("は", TfbiDir.RIGHT, TfbiDir.DOWN_RIGHT)
        'ぼ' -> SumireStep("は", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)
        'ぱ' -> SumireStep("は", TfbiDir.UP_LEFT, TfbiDir.UP_LEFT)
        'ぴ' -> SumireStep("は", TfbiDir.LEFT, TfbiDir.UP_LEFT)
        'ぷ' -> SumireStep("は", TfbiDir.UP, TfbiDir.UP_RIGHT)
        'ぺ' -> SumireStep("は", TfbiDir.RIGHT, TfbiDir.UP_RIGHT)
        'ぽ' -> SumireStep("は", TfbiDir.DOWN, TfbiDir.DOWN_LEFT)

        'ま' -> SumireStep("ま", TfbiDir.TAP, TfbiDir.TAP)
        'み' -> SumireStep("ま", TfbiDir.LEFT, TfbiDir.LEFT)
        'む' -> SumireStep("ま", TfbiDir.UP, TfbiDir.UP)
        'め' -> SumireStep("ま", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'も' -> SumireStep("ま", TfbiDir.DOWN, TfbiDir.DOWN)

        'や' -> SumireStep("や", TfbiDir.TAP, TfbiDir.TAP)
        'ゆ' -> SumireStep("や", TfbiDir.UP, TfbiDir.UP)
        'よ' -> SumireStep("や", TfbiDir.DOWN, TfbiDir.DOWN)
        'ゃ' -> SumireStep("や", TfbiDir.UP_RIGHT, TfbiDir.UP_RIGHT)
        'ゅ' -> SumireStep("や", TfbiDir.UP, TfbiDir.UP_LEFT)
        'ょ' -> SumireStep("や", TfbiDir.DOWN, TfbiDir.DOWN_RIGHT)

        'ら' -> SumireStep("ら", TfbiDir.TAP, TfbiDir.TAP)
        'り' -> SumireStep("ら", TfbiDir.LEFT, TfbiDir.LEFT)
        'る' -> SumireStep("ら", TfbiDir.UP, TfbiDir.UP)
        'れ' -> SumireStep("ら", TfbiDir.RIGHT, TfbiDir.RIGHT)
        'ろ' -> SumireStep("ら", TfbiDir.DOWN, TfbiDir.DOWN)

        'わ' -> SumireStep("わ", TfbiDir.TAP, TfbiDir.TAP)
        'を' -> SumireStep("わ", TfbiDir.LEFT, TfbiDir.LEFT)
        'ん' -> SumireStep("わ", TfbiDir.UP, TfbiDir.UP)
        'ー' -> SumireStep("わ", TfbiDir.RIGHT, TfbiDir.RIGHT)
        else -> error("Unsupported hiragana char for Sumire TFBI flick: $ch")
    }

    private fun romajiTokensForUnifiedPhrase(): List<Pair<String, Int>> {
        // Exact 72-char pure-hiragana sentence:
        // "にほんごにゅうりょくのへんかんそくどをちょうぶんでもみりびょうではなくなのびょうれべるまでひきあげるためのきばんこうぞうをけんしょうしています"
        val pairs = listOf(
            "ni" to 1, "ho" to 1, "nn" to 1, "go" to 1,
            "nyu" to 2, "u" to 1, "ryo" to 2, "ku" to 1, "no" to 1,
            "he" to 1, "nn" to 1, "ka" to 1, "nn" to 1, "so" to 1, "ku" to 1, "do" to 1, "wo" to 1,
            "cho" to 2, "u" to 1, "bu" to 1, "nn" to 1, "de" to 1, "mo" to 1,
            "mi" to 1, "ri" to 1, "byo" to 2, "u" to 1, "de" to 1, "ha" to 1, "na" to 1, "ku" to 1,
            "na" to 1, "no" to 1, "byo" to 2, "u" to 1, "re" to 1, "be" to 1, "ru" to 1, "ma" to 1, "de" to 1,
            "hi" to 1, "ki" to 1, "a" to 1, "ge" to 1, "ru" to 1, "ta" to 1, "me" to 1, "no" to 1,
            "ki" to 1, "ba" to 1, "nn" to 1, "ko" to 1, "u" to 1, "zo" to 1, "u" to 1, "wo" to 1,
            "ke" to 1, "nn" to 1, "sho" to 2, "u" to 1, "si" to 1, "te" to 1, "i" to 1, "ma" to 1, "su" to 1,
        )
        var acc = 0
        return pairs.map { (romaji, delta) ->
            acc += delta
            romaji to acc
        }
    }

    private data class FlickStep(val keyId: String, val dir: FlickDir)

    private fun flickStepsForChar(ch: Char): List<FlickStep> {
        val base = when (ch) {
            'あ' -> FlickStep("key_1", FlickDir.CENTER)
            'い' -> FlickStep("key_1", FlickDir.LEFT)
            'う' -> FlickStep("key_1", FlickDir.UP)
            'え' -> FlickStep("key_1", FlickDir.RIGHT)
            'お' -> FlickStep("key_1", FlickDir.DOWN)
            'ぁ' -> return listOf(FlickStep("key_1", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぃ' -> return listOf(FlickStep("key_1", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぅ' -> return listOf(FlickStep("key_1", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぇ' -> return listOf(FlickStep("key_1", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぉ' -> return listOf(FlickStep("key_1", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))

            'か' -> FlickStep("key_2", FlickDir.CENTER)
            'き' -> FlickStep("key_2", FlickDir.LEFT)
            'く' -> FlickStep("key_2", FlickDir.UP)
            'け' -> FlickStep("key_2", FlickDir.RIGHT)
            'こ' -> FlickStep("key_2", FlickDir.DOWN)
            'が' -> return listOf(FlickStep("key_2", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぎ' -> return listOf(FlickStep("key_2", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぐ' -> return listOf(FlickStep("key_2", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'げ' -> return listOf(FlickStep("key_2", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ご' -> return listOf(FlickStep("key_2", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))

            'さ' -> FlickStep("key_3", FlickDir.CENTER)
            'し' -> FlickStep("key_3", FlickDir.LEFT)
            'す' -> FlickStep("key_3", FlickDir.UP)
            'せ' -> FlickStep("key_3", FlickDir.RIGHT)
            'そ' -> FlickStep("key_3", FlickDir.DOWN)
            'ざ' -> return listOf(FlickStep("key_3", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'じ' -> return listOf(FlickStep("key_3", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ず' -> return listOf(FlickStep("key_3", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぜ' -> return listOf(FlickStep("key_3", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぞ' -> return listOf(FlickStep("key_3", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))

            'た' -> FlickStep("key_4", FlickDir.CENTER)
            'ち' -> FlickStep("key_4", FlickDir.LEFT)
            'つ' -> FlickStep("key_4", FlickDir.UP)
            'て' -> FlickStep("key_4", FlickDir.RIGHT)
            'と' -> FlickStep("key_4", FlickDir.DOWN)
            'だ' -> return listOf(FlickStep("key_4", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぢ' -> return listOf(FlickStep("key_4", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER))
            'っ' -> return listOf(FlickStep("key_4", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'づ' -> return listOf(FlickStep("key_4", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'で' -> return listOf(FlickStep("key_4", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ど' -> return listOf(FlickStep("key_4", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))

            'な' -> FlickStep("key_5", FlickDir.CENTER)
            'に' -> FlickStep("key_5", FlickDir.LEFT)
            'ぬ' -> FlickStep("key_5", FlickDir.UP)
            'ね' -> FlickStep("key_5", FlickDir.RIGHT)
            'の' -> FlickStep("key_5", FlickDir.DOWN)

            'は' -> FlickStep("key_6", FlickDir.CENTER)
            'ひ' -> FlickStep("key_6", FlickDir.LEFT)
            'ふ' -> FlickStep("key_6", FlickDir.UP)
            'へ' -> FlickStep("key_6", FlickDir.RIGHT)
            'ほ' -> FlickStep("key_6", FlickDir.DOWN)
            'ば' -> return listOf(FlickStep("key_6", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'び' -> return listOf(FlickStep("key_6", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぶ' -> return listOf(FlickStep("key_6", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'べ' -> return listOf(FlickStep("key_6", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぼ' -> return listOf(FlickStep("key_6", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぱ' -> return listOf(FlickStep("key_6", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぴ' -> return listOf(FlickStep("key_6", FlickDir.LEFT), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぷ' -> return listOf(FlickStep("key_6", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぺ' -> return listOf(FlickStep("key_6", FlickDir.RIGHT), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ぽ' -> return listOf(FlickStep("key_6", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))

            'ま' -> FlickStep("key_7", FlickDir.CENTER)
            'み' -> FlickStep("key_7", FlickDir.LEFT)
            'む' -> FlickStep("key_7", FlickDir.UP)
            'め' -> FlickStep("key_7", FlickDir.RIGHT)
            'も' -> FlickStep("key_7", FlickDir.DOWN)

            'や' -> FlickStep("key_8", FlickDir.CENTER)
            'ゆ' -> FlickStep("key_8", FlickDir.UP)
            'よ' -> FlickStep("key_8", FlickDir.DOWN)
            'ゃ' -> return listOf(FlickStep("key_8", FlickDir.CENTER), FlickStep("key_small_letter", FlickDir.CENTER))
            'ゅ' -> return listOf(FlickStep("key_8", FlickDir.UP), FlickStep("key_small_letter", FlickDir.CENTER))
            'ょ' -> return listOf(FlickStep("key_8", FlickDir.DOWN), FlickStep("key_small_letter", FlickDir.CENTER))

            'ら' -> FlickStep("key_9", FlickDir.CENTER)
            'り' -> FlickStep("key_9", FlickDir.LEFT)
            'る' -> FlickStep("key_9", FlickDir.UP)
            'れ' -> FlickStep("key_9", FlickDir.RIGHT)
            'ろ' -> FlickStep("key_9", FlickDir.DOWN)

            'わ' -> FlickStep("key_11", FlickDir.CENTER)
            'を' -> FlickStep("key_11", FlickDir.LEFT)
            'ん' -> FlickStep("key_11", FlickDir.UP)
            'ー' -> FlickStep("key_11", FlickDir.RIGHT)
            else -> error("Unsupported hiragana char for TenKey flick: $ch")
        }
        return listOf(base)
    }

    private data class KeySample(
        val charLen: Int,
        val flickToTextNs: Long,
        val flickToCandidateNs: Long,
        val flickToRequestNs: Long,
        val requestToPreviewNs: Long,
        val requestToEngineNs: Long,
        val best1CoreNs: Long,
        val sessionQueryNs: Long,
        val residentExactHit: Boolean,
    )

    private data class ScenarioRun(
        val samples: List<KeySample>,
        val finalEditorText: String,
        val finalCandidates: List<String>,
        val totalPssKb: Int,
        val privateDirtyKb: Int,
        val rewriteCount: Int = 0,
    )

    private enum class BenchKeyboard(val prefOrder: String, val label: String) {
        TENKEY("[\"TENKEY\"]", "TENKEY"),
        SUMIRE("[\"SUMIRE\"]", "SUMIRE_BETA_TFBI"),
        ROMAJI("[\"ROMAJI\"]", "QWERTY_ROMAJI"),
    }

    @Test
    fun measureThreeKeyboardsDefaultSettingsEndToEnd() {
        assumeTrue(args.getString("three_keyboards_bench") == "true")

        val unifiedPhrase =
            "にほんごにゅうりょくのへんかんそくどをちょうぶんでもみりびょうではなくなのびょうれべるまでひきあげるためのきばんこうぞうをけんしょうしています"
        val rounds = args.getString("bench_rounds")?.toIntOrNull() ?: 2
        val keyboardFilter = args.getString("bench_keyboard")?.uppercase()
        val keyboards = BenchKeyboard.entries.filter {
            keyboardFilter.isNullOrBlank() || it.name == keyboardFilter || it.label == keyboardFilter
        }
        val target = "${context.packageName}/${IMEService::class.java.name}"
        val previousIme = shell("settings get secure default_input_method")
        val wasEnabled = shell("ime list -s").lines().any { it.startsWith(context.packageName + "/") }

        val report = StringBuilder()
        report.appendLine("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} API ${android.os.Build.VERSION.SDK_INT}")
        report.appendLine("profile=REAL_DEFAULT_SETTINGS_ON (systemNgram=true, prediction=true, learn=true, userDict=true, bunsetsu=true)")
        report.appendLine("phraseLen=${unifiedPhrase.length} phrase=$unifiedPhrase")
        report.appendLine("rounds=$rounds keyboards=${keyboards.map { it.label }}")

        try {
            shell("input keyevent WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")
            check(shell("settings get secure default_input_method").startsWith(context.packageName + "/"))

            for (kb in keyboards) {
                for (liveConversion in listOf(true, false)) {
                    val modeLabel = "${kb.label} | ${if (liveConversion) "LIVE_ON" else "LIVE_OFF"}"
                    report.appendLine()
                    report.appendLine("======================================================================")
                    report.appendLine("BENCH: $modeLabel")
                    report.appendLine("======================================================================")

                    configurePreferencesForKeyboard(
                        keyboard = kb,
                        liveConversion = liveConversion,
                        realDefaultSettings = true,
                    )
                    ConverterNativeBridge.disableResidentSessionForTest = true
                    ConverterNativeBridge.disableNativeBunsetsuForTest = true
                    val beforeRun = runKeyboardMeasurement(kb, unifiedPhrase, rounds, liveConversion)

                    ConverterNativeBridge.disableResidentSessionForTest = false
                    ConverterNativeBridge.disableNativeBunsetsuForTest = false
                    val afterRun = runKeyboardMeasurement(kb, unifiedPhrase, rounds, liveConversion)

                    report.appendLine(formatSummary("BEFORE(Legacy) ", beforeRun, liveConversion))
                    report.appendLine(formatSummary("AFTER (New)    ", afterRun, liveConversion))

                    val beforeTail = beforeRun.samples.filter { it.charLen >= 30 }
                    val afterTail = afterRun.samples.filter { it.charLen >= 30 }
                    if (beforeTail.isNotEmpty() && afterTail.isNotEmpty()) {
                        val bTextP50 = p50(beforeTail.map { it.flickToTextNs }) / 1_000_000.0
                        val aTextP50 = p50(afterTail.map { it.flickToTextNs }) / 1_000_000.0
                        val bCandP50 = p50(beforeTail.map { it.flickToCandidateNs }) / 1_000_000.0
                        val aCandP50 = p50(afterTail.map { it.flickToCandidateNs }) / 1_000_000.0
                        val bEngP50 = p50(beforeTail.map { it.requestToEngineNs }) / 1_000_000.0
                        val aEngP50 = p50(afterTail.map { it.requestToEngineNs }) / 1_000_000.0
                        report.appendLine(
                            String.format(
                                "DELTA(len>=30): text %.2fms -> %.2fms (%.2fx) | cand %.2fms -> %.2fms (%.2fx) | engine %.2fms -> %.2fms (%.2fx)",
                                bTextP50, aTextP50, if (aTextP50 > 0) bTextP50 / aTextP50 else 0.0,
                                bCandP50, aCandP50, if (aCandP50 > 0) bCandP50 / aCandP50 else 0.0,
                                bEngP50, aEngP50, if (aEngP50 > 0) bEngP50 / aEngP50 else 0.0,
                            )
                        )
                    }

                    val top8Before = beforeRun.finalCandidates.take(8)
                    val top8After = afterRun.finalCandidates.take(8)
                    val orderExact = top8Before == top8After
                    report.appendLine("REWRITE_COUNT: before=${beforeRun.rewriteCount} after=${afterRun.rewriteCount}")
                    report.appendLine("FINAL_EDITOR_BEFORE=${beforeRun.finalEditorText}")
                    report.appendLine("FINAL_EDITOR_AFTER =${afterRun.finalEditorText}")
                    report.appendLine("TOP8_ORDER_EXACT=$orderExact")
                    report.appendLine("TOP8_BEFORE=$top8Before")
                    report.appendLine("TOP8_AFTER =$top8After")
                    report.appendLine("MEMORY_BEFORE: totalPssKb=${beforeRun.totalPssKb} privateDirtyKb=${beforeRun.privateDirtyKb}")
                    report.appendLine("MEMORY_AFTER : totalPssKb=${afterRun.totalPssKb} privateDirtyKb=${afterRun.privateDirtyKb}")

                    assertTrue("Expected non-empty candidates in $modeLabel", top8After.isNotEmpty())
                    assertEquals("Top-1 must match exactly in $modeLabel", top8Before.firstOrNull(), top8After.firstOrNull())
                    assertEquals("Top-8 candidate order must match exactly in $modeLabel", top8Before, top8After)
                    assertEquals("Final editor text must match exactly in $modeLabel", beforeRun.finalEditorText, afterRun.finalEditorText)
                    if (liveConversion && kb != BenchKeyboard.ROMAJI) {
                        assertEquals("Zero post-display rewrites required in $modeLabel", 0, afterRun.rewriteCount)
                    }
                }
            }
        } finally {
            ConverterNativeBridge.disableResidentSessionForTest = false
            ConverterNativeBridge.disableNativeBunsetsuForTest = false
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            if (!wasEnabled) shell("ime disable $target")
        }

        val text = report.toString()
        File(context.filesDir, "conversion-perf").apply { mkdirs() }
            .resolve("three-keyboards-latency.txt")
            .writeText(text)
        println(text)
    }

    private fun configurePreferencesForKeyboard(
        keyboard: BenchKeyboard,
        liveConversion: Boolean,
        realDefaultSettings: Boolean,
    ) {
        check(
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString("keyboard_order_preference", keyboard.prefOrder)
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("keyboard_floating_preference", false)
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("live_conversion_preference", liveConversion)
                .putInt("live_conversion_start_length_preference", 1)
                .putBoolean("incremental_conversion_session_preference", true)
                .putBoolean("conversion_bunsetsu_separation_preference", args.getString("bunsetsu_sep")?.toBoolean() ?: true)
                .putBoolean("omission_search_preference", false)
                .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", false)
                .putBoolean("learn_dictionary_preference", realDefaultSettings)
                .putBoolean("user_dictionary_preference", realDefaultSettings)
                .putBoolean("zero_query_suggestion_preference", false)
                .putBoolean("candidate_tab_visibility_preference", false)
                .putBoolean("japanese_prediction_enable_preference", realDefaultSettings)
                .putBoolean("system_ngram_dictionary_enable_preference", realDefaultSettings)
                .putBoolean("zenz_enable_state_preference", false)
                .putBoolean("zenz_rerank_preference", false)
                .putBoolean("enable_joint_ime_reranker_preference", false)
                .putBoolean("qwerty_show_popup_window_preference", true)
                .putString("qwerty_romaji_initial_input_mode_preference", "japanese")
                .putString("sumire_keyboard_style_preference", "second-flick")
                .putBoolean("sumire_show_flick_popup_preference", true)
                .putString("sumire_flick_rotation_preference", "default")
                .putInt("n_best_preference", 4)
                .commit()
        )
    }

    private fun runKeyboardMeasurement(
        keyboard: BenchKeyboard,
        phrase: String,
        rounds: Int,
        liveConversion: Boolean,
    ): ScenarioRun = when (keyboard) {
        BenchKeyboard.TENKEY -> runMeasurement(phrase, rounds, liveConversion)
        BenchKeyboard.SUMIRE -> runSumireMeasurement(phrase, rounds, liveConversion)
        BenchKeyboard.ROMAJI -> runQwertyMeasurement(rounds, liveConversion)
    }

    private fun runSumireMeasurement(phrase: String, rounds: Int, liveConversion: Boolean): ScenarioRun {
        val allSamples = ArrayList<KeySample>(phrase.length * rounds)
        var finalText = ""
        var finalCands: List<String> = emptyList()
        var rewriteCount = 0
        val neededLabels = setOf("あ", "か", "さ", "た", "な", "は", "ま", "や", "ら", "わ")

        ActivityScenario.launch<FastInputHostActivity>(Intent(context, FastInputHostActivity::class.java)).use { scenario ->
            for (round in 0..rounds) {
                scenario.onActivity { it.restartEditorInput(clearText = true) }
                SystemClock.sleep(200)

                val keys = mutableMapOf<String, PointF>()
                lateinit var recycler: RecyclerView
                lateinit var adapter: SuggestionAdapter
                await("Sumire FlickKeyboardView keys and SuggestionAdapter") {
                    instrumentation.runOnMainSync {
                        val roots = WindowInspector.getGlobalWindowViews()
                        val list = roots.firstNotNullOfOrNull { it.findViewById<RecyclerView>(R.id.suggestion_recycler_view) }
                        val suggestions = list?.adapter as? SuggestionAdapter
                        if (list == null || suggestions == null) return@runOnMainSync
                        recycler = list
                        adapter = suggestions
                        keys.clear()
                        for (root in roots) {
                            collectFlickKeyCenters(root, neededLabels, keys)
                        }
                    }
                    keys.size == neededLabels.size
                }

                val textEventSeq = AtomicInteger(0)
                val lastTextNs = AtomicLong(0L)
                val lastEditorStr = AtomicReference("")
                val candEventSeq = AtomicInteger(0)
                val lastCandNs = AtomicLong(0L)
                val lastSuggestionsRef = AtomicReference<List<String>>(emptyList())
                var prevAdapterList: Any? = null

                val preDraw = ViewTreeObserver.OnPreDrawListener {
                    val curList = adapter.suggestions
                    if (curList !== prevAdapterList && curList.isNotEmpty()) {
                        prevAdapterList = curList
                        lastCandNs.set(System.nanoTime())
                        lastSuggestionsRef.set(curList.map { it.string })
                        candEventSeq.incrementAndGet()
                    }
                    true
                }
                val watcher = checkNotNull(scenario.withEditor { editor ->
                    recycler.viewTreeObserver.addOnPreDrawListener(preDraw)
                    editor.doAfterTextChanged { editable ->
                        lastTextNs.set(System.nanoTime())
                        lastEditorStr.set(editable?.toString().orEmpty())
                        textEventSeq.incrementAndGet()
                    }
                })

                try {
                    for (idx in phrase.indices) {
                        val ch = phrase[idx]
                        val step = sumireStepForChar(ch)
                        val expectedLen = idx + 1
                        val beforeTextSeq = textEventSeq.get()
                        val beforeCandSeq = candEventSeq.get()
                        val prevReqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                        val prevPrevNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                        val prevEngNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs

                        val pt = keys.getValue(step.keyLabel)
                        val releaseNs = injectTfbiFlick(pt, step.first, step.second)

                        await("Sumire editor & candidates for char #$expectedLen ($ch)") {
                            textEventSeq.get() > beforeTextSeq &&
                                candEventSeq.get() > beforeCandSeq &&
                                IMEService.FlickLatencyTelemetry.lastEngineDoneNs > prevEngNs
                        }

                        if (round >= 1) {
                            if (liveConversion && (textEventSeq.get() - beforeTextSeq) > 1) {
                                rewriteCount++
                            }
                            val textNs = (lastTextNs.get() - releaseNs).coerceAtLeast(0L)
                            val candNs = (lastCandNs.get() - releaseNs).coerceAtLeast(0L)
                            val reqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                            val engNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs
                            val previewNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                            val flickToReq = if (reqNs > releaseNs) reqNs - releaseNs else 0L
                            val reqToEng = if (engNs > reqNs && reqNs > prevReqNs) engNs - reqNs else 0L
                            val reqToPrev = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) previewNs - reqNs else 0L
                            val best1Core = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) IMEService.FlickLatencyTelemetry.lastBest1CoreNs else 0L
                            allSamples.add(
                                KeySample(
                                    charLen = expectedLen,
                                    flickToTextNs = textNs,
                                    flickToCandidateNs = candNs,
                                    flickToRequestNs = flickToReq,
                                    requestToPreviewNs = reqToPrev,
                                    requestToEngineNs = reqToEng,
                                    best1CoreNs = best1Core,
                                    sessionQueryNs = IMEService.FlickLatencyTelemetry.lastSessionQueryNs,
                                    residentExactHit = IMEService.FlickLatencyTelemetry.lastResidentExactHit,
                                )
                            )
                        }
                    }
                    finalText = lastEditorStr.get()
                    finalCands = lastSuggestionsRef.get()
                } finally {
                    scenario.onActivity {
                        it.editText.removeTextChangedListener(watcher)
                        recycler.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                }
            }
        }

        Runtime.getRuntime().gc()
        SystemClock.sleep(100)
        val mem = Debug.MemoryInfo()
        Debug.getMemoryInfo(mem)
        return ScenarioRun(
            samples = allSamples,
            finalEditorText = finalText,
            finalCandidates = finalCands,
            totalPssKb = mem.totalPss,
            privateDirtyKb = mem.totalPrivateDirty,
            rewriteCount = rewriteCount,
        )
    }

    private fun runQwertyMeasurement(rounds: Int, liveConversion: Boolean): ScenarioRun {
        val tokens = romajiTokensForUnifiedPhrase()
        val allSamples = ArrayList<KeySample>(tokens.size * rounds)
        var finalText = ""
        var finalCands: List<String> = emptyList()
        var rewriteCount = 0
        val neededLetters = tokens.flatMap { it.first.toList() }.toSet()

        ActivityScenario.launch<FastInputHostActivity>(Intent(context, FastInputHostActivity::class.java)).use { scenario ->
            for (round in 0..rounds) {
                scenario.onActivity { it.restartEditorInput(clearText = true) }
                SystemClock.sleep(200)

                val keys = mutableMapOf<Char, PointF>()
                lateinit var recycler: RecyclerView
                lateinit var adapter: SuggestionAdapter
                await("QWERTY keys and SuggestionAdapter") {
                    instrumentation.runOnMainSync {
                        val roots = WindowInspector.getGlobalWindowViews()
                        val list = roots.firstNotNullOfOrNull { it.findViewById<RecyclerView>(R.id.suggestion_recycler_view) }
                        val suggestions = list?.adapter as? SuggestionAdapter
                        if (list == null || suggestions == null) return@runOnMainSync
                        recycler = list
                        adapter = suggestions
                        for (ch in neededLetters) {
                            val id = context.resources.getIdentifier("key_$ch", "id", context.packageName)
                            val v = roots.firstNotNullOfOrNull { it.findViewById<View>(id)?.takeIf(View::isShown) } ?: continue
                            val loc = IntArray(2)
                            v.getLocationOnScreen(loc)
                            keys[ch] = PointF(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
                        }
                    }
                    keys.size == neededLetters.size
                }

                val textEventSeq = AtomicInteger(0)
                val lastTextNs = AtomicLong(0L)
                val lastEditorStr = AtomicReference("")
                val candEventSeq = AtomicInteger(0)
                val lastCandNs = AtomicLong(0L)
                val lastSuggestionsRef = AtomicReference<List<String>>(emptyList())
                var prevAdapterList: Any? = null

                val preDraw = ViewTreeObserver.OnPreDrawListener {
                    val curList = adapter.suggestions
                    if (curList !== prevAdapterList && curList.isNotEmpty()) {
                        prevAdapterList = curList
                        lastCandNs.set(System.nanoTime())
                        lastSuggestionsRef.set(curList.map { it.string })
                        candEventSeq.incrementAndGet()
                    }
                    true
                }
                val watcher = checkNotNull(scenario.withEditor { editor ->
                    recycler.viewTreeObserver.addOnPreDrawListener(preDraw)
                    editor.doAfterTextChanged { editable ->
                        lastTextNs.set(System.nanoTime())
                        lastEditorStr.set(editable?.toString().orEmpty())
                        textEventSeq.incrementAndGet()
                    }
                })

                try {
                    for ((romaji, expectedKanaLen) in tokens) {
                        for (ci in romaji.indices) {
                            val letter = romaji[ci]
                            val isCompletingKey = (ci == romaji.lastIndex)
                            val beforeTextSeq = textEventSeq.get()
                            val beforeCandSeq = candEventSeq.get()
                            val prevReqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                            val prevPrevNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                            val prevEngNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs

                            val pt = keys.getValue(letter)
                            val releaseNs = injectFlick(pt, FlickDir.CENTER)

                            await("QWERTY key '$letter' in '$romaji' (kanaLen=$expectedKanaLen)") {
                                IMEService.FlickLatencyTelemetry.lastEngineDoneNs > prevEngNs &&
                                    candEventSeq.get() > beforeCandSeq &&
                                    (!isCompletingKey || textEventSeq.get() > beforeTextSeq)
                            }

                            if (isCompletingKey && round >= 1) {
                                if (liveConversion && (textEventSeq.get() - beforeTextSeq) > 1) {
                                    rewriteCount++
                                }
                                val textNs = (lastTextNs.get() - releaseNs).coerceAtLeast(0L)
                                val candNs = (lastCandNs.get() - releaseNs).coerceAtLeast(0L)
                                val reqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                                val engNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs
                                val previewNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                                val flickToReq = if (reqNs > releaseNs) reqNs - releaseNs else 0L
                                val reqToEng = if (engNs > reqNs && reqNs > prevReqNs) engNs - reqNs else 0L
                                val reqToPrev = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) previewNs - reqNs else 0L
                                val best1Core = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) IMEService.FlickLatencyTelemetry.lastBest1CoreNs else 0L
                                allSamples.add(
                                    KeySample(
                                        charLen = expectedKanaLen,
                                        flickToTextNs = textNs,
                                        flickToCandidateNs = candNs,
                                        flickToRequestNs = flickToReq,
                                        requestToPreviewNs = reqToPrev,
                                        requestToEngineNs = reqToEng,
                                        best1CoreNs = best1Core,
                                        sessionQueryNs = IMEService.FlickLatencyTelemetry.lastSessionQueryNs,
                                        residentExactHit = IMEService.FlickLatencyTelemetry.lastResidentExactHit,
                                    )
                                )
                            }
                        }
                    }
                    finalText = lastEditorStr.get()
                    finalCands = lastSuggestionsRef.get()
                } finally {
                    scenario.onActivity {
                        it.editText.removeTextChangedListener(watcher)
                        recycler.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                }
            }
        }

        Runtime.getRuntime().gc()
        SystemClock.sleep(100)
        val mem = Debug.MemoryInfo()
        Debug.getMemoryInfo(mem)
        return ScenarioRun(
            samples = allSamples,
            finalEditorText = finalText,
            finalCandidates = finalCands,
            totalPssKb = mem.totalPss,
            privateDirtyKb = mem.totalPrivateDirty,
            rewriteCount = rewriteCount,
        )
    }

    private fun collectFlickKeyCenters(
        view: View,
        neededLabels: Set<String>,
        out: MutableMap<String, PointF>,
        insideFlickKeyboard: Boolean = false,
    ) {
        val inFlick = insideFlickKeyboard || view.javaClass.name.endsWith("FlickKeyboardView")
        if (inFlick && view is TextView && view.isShown) {
            val label = view.text?.toString()?.trim()
            if (label != null && label in neededLabels && label !in out) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                out[label] = PointF(loc[0] + view.width / 2f, loc[1] + view.height / 2f)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectFlickKeyCenters(view.getChildAt(i), neededLabels, out, inFlick)
            }
        }
    }

    private fun injectTfbiFlick(center: PointF, first: TfbiDir, second: TfbiDir): Long {
        val downTime = SystemClock.uptimeMillis()
        injectMotion(MotionEvent.ACTION_DOWN, downTime, downTime, center.x, center.y)
        var x = center.x
        var y = center.y
        if (first != TfbiDir.TAP) {
            SystemClock.sleep(12)
            x += first.dx
            y += first.dy
            injectMotion(MotionEvent.ACTION_MOVE, downTime, SystemClock.uptimeMillis(), x, y)
            if (second != first && second != TfbiDir.TAP) {
                SystemClock.sleep(12)
                x += second.dx
                y += second.dy
                injectMotion(MotionEvent.ACTION_MOVE, downTime, SystemClock.uptimeMillis(), x, y)
            }
            SystemClock.sleep(12)
        } else {
            SystemClock.sleep(10)
        }
        val upTime = SystemClock.uptimeMillis()
        val upNs = System.nanoTime()
        injectMotion(MotionEvent.ACTION_UP, downTime, upTime, x, y)
        return upNs
    }

    @Test
    fun measureJapaneseFlickToDisplayEndToEnd() {
        assumeTrue(args.getString("japanese_flick_latency") == "true")

        // 35-char natural long sentence + 70-char very-long sentence
        val phrase = args.getString("flick_phrase")
            ?: "にほんごにゅうりょくのへんかんそくどをちょうぶんでもみりびょうではなくなのびょうれべるまでひきあげるためのあーきてくちゃをけんしょうしています"
        val rounds = args.getString("flick_rounds")?.toIntOrNull() ?: 2
        val target = "${context.packageName}/${IMEService::class.java.name}"
        val previousIme = shell("settings get secure default_input_method")
        val wasEnabled = shell("ime list -s").lines().any { it.startsWith(context.packageName + "/") }

        val report = StringBuilder()
        report.appendLine("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} API ${android.os.Build.VERSION.SDK_INT}")
        report.appendLine("phraseLen=${phrase.length} phrase=$phrase")
        report.appendLine("rounds=$rounds")

        try {
            shell("input keyevent WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")
            check(shell("settings get secure default_input_method").startsWith(context.packageName + "/"))

            for (liveConversion in listOf(true, false)) {
                val modeLabel = if (liveConversion) "LIVE_CONVERSION_ON" else "LIVE_CONVERSION_OFF"
                report.appendLine()
                report.appendLine("======================================================================")
                report.appendLine("MODE: $modeLabel")
                report.appendLine("======================================================================")

                // BEFORE (current Sumire: disable Phase 1 native bunsetsu + Phase 2/3 resident session)
                configurePreferences(liveConversion = liveConversion)
                ConverterNativeBridge.disableResidentSessionForTest = true
                ConverterNativeBridge.disableNativeBunsetsuForTest = true
                val beforeRun = runMeasurement(phrase, rounds, liveConversion)

                // AFTER (Phase 1+2+3 enabled: NativeMozcSegmenter + NativeResidentSession + Timer-Free Live ON/OFF)
                ConverterNativeBridge.disableResidentSessionForTest = false
                ConverterNativeBridge.disableNativeBunsetsuForTest = false
                val afterRun = runMeasurement(phrase, rounds, liveConversion)

                report.appendLine(formatSummary("BEFORE(Current)", beforeRun, liveConversion))
                report.appendLine(formatSummary("AFTER (New)    ", afterRun, liveConversion))

                val beforeTail = beforeRun.samples.filter { it.charLen >= 30 }
                val afterTail = afterRun.samples.filter { it.charLen >= 30 }
                if (beforeTail.isNotEmpty() && afterTail.isNotEmpty()) {
                    val bTextP50 = p50(beforeTail.map { it.flickToTextNs }) / 1_000_000.0
                    val aTextP50 = p50(afterTail.map { it.flickToTextNs }) / 1_000_000.0
                    val bCandP50 = p50(beforeTail.map { it.flickToCandidateNs }) / 1_000_000.0
                    val aCandP50 = p50(afterTail.map { it.flickToCandidateNs }) / 1_000_000.0
                    val bEngP50 = p50(beforeTail.map { it.requestToEngineNs }) / 1_000_000.0
                    val aEngP50 = p50(afterTail.map { it.requestToEngineNs }) / 1_000_000.0
                    report.appendLine(
                        String.format(
                            "DELTA(len>=30): text %.2fms -> %.2fms (%.2fx) | cand %.2fms -> %.2fms (%.2fx) | engine %.2fms -> %.2fms (%.2fx)",
                            bTextP50, aTextP50, if (aTextP50 > 0) bTextP50 / aTextP50 else 0.0,
                            bCandP50, aCandP50, if (aCandP50 > 0) bCandP50 / aCandP50 else 0.0,
                            bEngP50, aEngP50, if (aEngP50 > 0) bEngP50 / aEngP50 else 0.0,
                        )
                    )
                }

                val top8Before = beforeRun.finalCandidates.take(8)
                val top8After = afterRun.finalCandidates.take(8)
                val orderExact = top8Before == top8After
                report.appendLine("FINAL_EDITOR_BEFORE=${beforeRun.finalEditorText}")
                report.appendLine("FINAL_EDITOR_AFTER =${afterRun.finalEditorText}")
                report.appendLine("TOP8_ORDER_EXACT=$orderExact")
                report.appendLine("TOP8_BEFORE=$top8Before")
                report.appendLine("TOP8_AFTER =$top8After")
                report.appendLine("MEMORY_BEFORE: totalPssKb=${beforeRun.totalPssKb} privateDirtyKb=${beforeRun.privateDirtyKb}")
                report.appendLine("MEMORY_AFTER : totalPssKb=${afterRun.totalPssKb} privateDirtyKb=${afterRun.privateDirtyKb}")

                assertTrue("Expected non-empty candidates", top8After.isNotEmpty())
                assertEquals("Top-1 must match exactly in $modeLabel", top8Before.firstOrNull(), top8After.firstOrNull())
                assertEquals("Top-8 candidate order must match exactly in $modeLabel", top8Before, top8After)
            }
        } finally {
            ConverterNativeBridge.disableResidentSessionForTest = false
            ConverterNativeBridge.disableNativeBunsetsuForTest = false
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            if (!wasEnabled) shell("ime disable $target")
        }

        val text = report.toString()
        File(context.filesDir, "conversion-perf").apply { mkdirs() }
            .resolve("japanese-flick-latency.txt")
            .writeText(text)
        println(text)
    }

    private fun configurePreferences(liveConversion: Boolean) {
        check(
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString("keyboard_order_preference", "[\"TENKEY\"]")
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("keyboard_floating_preference", false)
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("live_conversion_preference", liveConversion)
                .putInt("live_conversion_start_length_preference", 1)
                .putBoolean("incremental_conversion_session_preference", true)
                .putBoolean("conversion_bunsetsu_separation_preference", args.getString("bunsetsu_sep")?.toBoolean() ?: true)
                .putBoolean("omission_search_preference", false)
                .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", false)
                .putBoolean("learn_dictionary_preference", false)
                .putBoolean("zero_query_suggestion_preference", false)
                .putBoolean("candidate_tab_visibility_preference", false)
                .putBoolean("japanese_prediction_enable_preference", false)
                .putBoolean("system_ngram_dictionary_enable_preference", false)
                .putBoolean("zenz_enable_state_preference", false)
                .putBoolean("zenz_rerank_preference", false)
                .putBoolean("enable_joint_ime_reranker_preference", false)
                .putInt("n_best_preference", 4)
                .commit()
        )
    }

    private fun runMeasurement(phrase: String, rounds: Int, liveConversion: Boolean): ScenarioRun {
        val allSamples = ArrayList<KeySample>(phrase.length * rounds)
        var finalText = ""
        var finalCands: List<String> = emptyList()
        var rewriteCount = 0

        ActivityScenario.launch<FastInputHostActivity>(Intent(context, FastInputHostActivity::class.java)).use { scenario ->
            // Warmup + measured rounds (round 0 = warmup if rounds > 1)
            for (round in 0..rounds) {
                scenario.onActivity { it.restartEditorInput(clearText = true) }
                SystemClock.sleep(150)

                val keys = mutableMapOf<String, PointF>()
                lateinit var recycler: RecyclerView
                lateinit var adapter: SuggestionAdapter
                val neededKeys = listOf("key_1", "key_2", "key_3", "key_4", "key_5", "key_6", "key_7", "key_8", "key_9", "key_11", "key_small_letter")
                await("TenKey keys and SuggestionAdapter") {
                    instrumentation.runOnMainSync {
                        val roots = WindowInspector.getGlobalWindowViews()
                        val list = roots.firstNotNullOfOrNull { it.findViewById<RecyclerView>(R.id.suggestion_recycler_view) }
                        val suggestions = list?.adapter as? SuggestionAdapter
                        if (list == null || suggestions == null) return@runOnMainSync
                        recycler = list
                        adapter = suggestions
                        for (k in neededKeys) {
                            val id = context.resources.getIdentifier(k, "id", context.packageName)
                            val v = roots.firstNotNullOfOrNull { it.findViewById<View>(id)?.takeIf(View::isShown) } ?: continue
                            val loc = IntArray(2)
                            v.getLocationOnScreen(loc)
                            keys[k] = PointF(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
                        }
                    }
                    keys.size == neededKeys.size
                }

                val textEventSeq = AtomicInteger(0)
                val lastTextNs = AtomicLong(0L)
                val lastEditorStr = AtomicReference("")
                val candEventSeq = AtomicInteger(0)
                val lastCandNs = AtomicLong(0L)
                val lastSuggestionsRef = AtomicReference<List<String>>(emptyList())
                var prevAdapterList: Any? = null

                val preDraw = ViewTreeObserver.OnPreDrawListener {
                    val curList = adapter.suggestions
                    if (curList !== prevAdapterList && curList.isNotEmpty()) {
                        prevAdapterList = curList
                        lastCandNs.set(System.nanoTime())
                        lastSuggestionsRef.set(curList.map { it.string })
                        candEventSeq.incrementAndGet()
                    }
                    true
                }
                val watcher = checkNotNull(scenario.withEditor { editor ->
                    recycler.viewTreeObserver.addOnPreDrawListener(preDraw)
                    editor.doAfterTextChanged { editable ->
                        lastTextNs.set(System.nanoTime())
                        lastEditorStr.set(editable?.toString().orEmpty())
                        textEventSeq.incrementAndGet()
                    }
                })

                try {
                    for (idx in phrase.indices) {
                        val ch = phrase[idx]
                        val steps = flickStepsForChar(ch)
                        val expectedLen = idx + 1
                        var releaseNs = 0L

                        for ((si, step) in steps.withIndex()) {
                            val isLastStep = (si == steps.lastIndex)
                            val beforeTextSeq = textEventSeq.get()
                            val beforeCandSeq = candEventSeq.get()
                            val prevReqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                            val prevPrevNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                            val prevEngNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs

                            val pt = keys.getValue(step.keyId)
                            releaseNs = injectFlick(pt, step.dir)

                            // Wait for editor text update AND candidate bar draw for this step
                            await("editor & candidates for char #$expectedLen ($ch) step $si") {
                                textEventSeq.get() > beforeTextSeq &&
                                    candEventSeq.get() > beforeCandSeq &&
                                    IMEService.FlickLatencyTelemetry.lastEngineDoneNs > prevEngNs
                            }

                            if (isLastStep && round >= 1) {
                                if (liveConversion && (textEventSeq.get() - beforeTextSeq) > 1) {
                                    rewriteCount++
                                }
                                val textNs = (lastTextNs.get() - releaseNs).coerceAtLeast(0L)
                                val candNs = (lastCandNs.get() - releaseNs).coerceAtLeast(0L)
                                val reqNs = IMEService.FlickLatencyTelemetry.lastRequestPublishedNs
                                val engNs = IMEService.FlickLatencyTelemetry.lastEngineDoneNs
                                val previewNs = IMEService.FlickLatencyTelemetry.lastLivePreviewDoneNs
                                val flickToReq = if (reqNs > releaseNs) reqNs - releaseNs else 0L
                                val reqToEng = if (engNs > reqNs && reqNs > prevReqNs) engNs - reqNs else 0L
                                val reqToPrev = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) previewNs - reqNs else 0L
                                val best1Core = if (liveConversion && previewNs > reqNs && previewNs > prevPrevNs) IMEService.FlickLatencyTelemetry.lastBest1CoreNs else 0L
                                val sessionQuery = IMEService.FlickLatencyTelemetry.lastSessionQueryNs
                                val residentHit = IMEService.FlickLatencyTelemetry.lastResidentExactHit
                                allSamples.add(
                                    KeySample(
                                        charLen = expectedLen,
                                        flickToTextNs = textNs,
                                        flickToCandidateNs = candNs,
                                        flickToRequestNs = flickToReq,
                                        requestToPreviewNs = reqToPrev,
                                        requestToEngineNs = reqToEng,
                                        best1CoreNs = best1Core,
                                        sessionQueryNs = sessionQuery,
                                        residentExactHit = residentHit,
                                    )
                                )
                            }
                        }
                    }
                    finalText = lastEditorStr.get()
                    finalCands = lastSuggestionsRef.get()
                } finally {
                    scenario.onActivity {
                        it.editText.removeTextChangedListener(watcher)
                        recycler.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    }
                }
            }
        }

        Runtime.getRuntime().gc()
        SystemClock.sleep(100)
        val mem = Debug.MemoryInfo()
        Debug.getMemoryInfo(mem)
        return ScenarioRun(
            samples = allSamples,
            finalEditorText = finalText,
            finalCandidates = finalCands,
            totalPssKb = mem.totalPss,
            privateDirtyKb = mem.totalPrivateDirty,
            rewriteCount = rewriteCount,
        )
    }

    private fun injectFlick(center: PointF, dir: FlickDir): Long {
        val downTime = SystemClock.uptimeMillis()
        injectMotion(MotionEvent.ACTION_DOWN, downTime, downTime, center.x, center.y)
        if (dir != FlickDir.CENTER) {
            SystemClock.sleep(12)
            val moveTime = SystemClock.uptimeMillis()
            injectMotion(MotionEvent.ACTION_MOVE, downTime, moveTime, center.x + dir.dx, center.y + dir.dy)
            SystemClock.sleep(12)
        } else {
            SystemClock.sleep(10)
        }
        val upTime = SystemClock.uptimeMillis()
        val upNs = System.nanoTime()
        injectMotion(MotionEvent.ACTION_UP, downTime, upTime, center.x + dir.dx, center.y + dir.dy)
        return upNs
    }

    private fun injectMotion(action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        val ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            check(ui.injectInputEvent(ev, false))
        } finally {
            ev.recycle()
        }
    }

    private fun formatSummary(label: String, run: ScenarioRun, liveConversion: Boolean): String {
        val all = run.samples
        val tail = all.filter { it.charLen >= 30 }.ifEmpty { all }
        fun ms(ns: Long) = ns / 1_000_000.0
        val prevPart = if (liveConversion) {
            String.format(
                " | preview_p50=%.3fms (best1_core=%.3fms)",
                ms(p50(tail.map { it.requestToPreviewNs })),
                ms(p50(tail.map { it.best1CoreNs })),
            )
        } else {
            ""
        }
        val hitPct = if (tail.isEmpty()) 0.0 else 100.0 * tail.count { it.residentExactHit } / tail.size
        return String.format(
            "%s [len>=30, n=%d, resHit=%.0f%%] | flick->text p50=%.2fms p95=%.2fms | flick->cand p50=%.2fms p95=%.2fms | touch->req=%.2fms | engine_p50=%.3fms (query_p50=%.3fms)%s",
            label,
            tail.size,
            hitPct,
            ms(p50(tail.map { it.flickToTextNs })),
            ms(p95(tail.map { it.flickToTextNs })),
            ms(p50(tail.map { it.flickToCandidateNs })),
            ms(p95(tail.map { it.flickToCandidateNs })),
            ms(p50(tail.map { it.flickToRequestNs })),
            ms(p50(tail.map { it.requestToEngineNs })),
            ms(p50(tail.map { it.sessionQueryNs })),
            prevPart,
        )
    }

    private fun p50(values: List<Long>): Long = percentile(values, 0.50)
    private fun p95(values: List<Long>): Long = percentile(values, 0.95)
    private fun percentile(values: List<Long>, fraction: Double): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val idx = (ceil(sorted.size * fraction).toInt() - 1).coerceIn(sorted.indices)
        return sorted[idx]
    }

    private fun <T> ActivityScenario<FastInputHostActivity>.withEditor(action: (android.widget.EditText) -> T): T? {
        var result: T? = null
        onActivity { result = action(it.editText) }
        return result
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(2)
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }
}
