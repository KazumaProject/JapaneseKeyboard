package com.kazumaproject.markdownhelperkeyboard.kana_typo

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.FastInputHostSession
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pixel 6 Head-to-Head Benchmark v3 Device Runner (Gboard 12-key vs Sumire Lite 12-key).
 *
 * Supports:
 *   - Mode A (`-e mode mode_a`): Exact 12-key flick replay + Gboard `∨` candidate expansion for true Top-5.
 *   - Mode B (`-e mode mode_b`): Deterministic normalized physical touch perturbations
 *     (B1_boundary_tap / B2_angled_flick / B3_short_flick / B4_fast_thumb_combo) relative to each
 *     IME's own calibrated key Rect.
 *
 * Opt-in only via `-e bench_v3_device true`.
 * Clean-room / zero-pollution: never commits any candidate; resets via EditText.setText("") + restartInput().
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class GboardVsSumireDeviceBenchmarkV3Test {

    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private val ui get() = ins.uiAutomation

    private enum class FlickDir(val dx: Float, val dy: Float) {
        CENTER(0f, 0f),
        LEFT(-1f, 0f),
        UP(0f, -1f),
        RIGHT(1f, 0f),
        DOWN(0f, 1f),
    }

    private data class KeyGesture(
        val keyGroup: String,
        val dir: FlickDir,
        val modTaps: Int = 0,
    )

    private data class PerturbEvent(
        val ch: Char,
        val rx: Float,
        val ry: Float,
        val angleDeg: Float,
        val distRatio: Float,
        val delayMs: Long,
    )

    private data class BenchCase(
        val id: String,
        val split: String,
        val category: String,
        val input: String,
        val expectedReadings: List<String>,
        val expectedSurfaces: List<String>,
        val isClean: Boolean,
        val charEvents: List<PerturbEvent>,
    )

    private data class CalibratedLayout(
        val imePackage: String,
        val keyRects: Map<String, Rect>,
        val modRect: Rect,
        val rightArrowRect: Rect?,
        val toggleMode: Boolean,
        val useRightArrowForToggle: Boolean,
    )

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd))
            .bufferedReader().use { it.readText().trim() }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: T? = null
        var failure: Throwable? = null
        ins.runOnMainSync {
            try {
                result = block()
            } catch (e: Throwable) {
                failure = e
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun findFirstEditText(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstEditText(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun injectGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        isFlick: Boolean,
        postSleepMs: Long,
    ) {
        val downTime = SystemClock.uptimeMillis()
        var ev = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        ui.injectInputEvent(ev, true)
        ev.recycle()

        if (isFlick) {
            val steps = 3
            val dx = endX - startX
            val dy = endY - startY
            for (s in 1..steps) {
                SystemClock.sleep(10)
                val t = SystemClock.uptimeMillis()
                val frac = s.toFloat() / steps
                ev = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE, startX + dx * frac, startY + dy * frac, 0)
                ev.source = InputDevice.SOURCE_TOUCHSCREEN
                ui.injectInputEvent(ev, true)
                ev.recycle()
            }
        }
        SystemClock.sleep(12)
        val upTime = SystemClock.uptimeMillis()
        ev = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, endX, endY, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        ui.injectInputEvent(ev, true)
        ev.recycle()
        if (postSleepMs > 0) SystemClock.sleep(postSleepMs)
    }

    private fun tapOrFlick(cx: Float, cy: Float, dir: FlickDir, flickDistPx: Float, postSleepMs: Long) {
        val dx = dir.dx * flickDistPx
        val dy = dir.dy * flickDistPx
        injectGesture(cx, cy, cx + dx, cy + dy, dir != FlickDir.CENTER, postSleepMs)
    }

    private fun longPress(cx: Float, cy: Float, holdMs: Long = 750L, postSleepMs: Long = 700L) {
        val downTime = SystemClock.uptimeMillis()
        var ev = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        ui.injectInputEvent(ev, true)
        ev.recycle()
        SystemClock.sleep(holdMs)
        val upTime = SystemClock.uptimeMillis()
        ev = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, cx, cy, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        ui.injectInputEvent(ev, true)
        ev.recycle()
        if (postSleepMs > 0) SystemClock.sleep(postSleepMs)
    }

    private fun sumireService(): IMEService? = onMain {
        WindowInspector.getGlobalWindowViews().asSequence()
            .flatMap { root ->
                val view = root.findViewById<View>(R.id.suggestion_recycler_view) ?: root
                generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            }
            .filterIsInstance<IMEService>()
            .firstOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun readSumireCandidates(): List<String> = onMain {
        val ime = sumireService() ?: return@onMain emptyList()
        val field = IMEService::class.java.getDeclaredField("currentCandidateStripCandidates")
            .also { it.isAccessible = true }
        val cands = (field.get(ime) as? List<Candidate>).orEmpty()
        cands.take(10).map { it.string }
    }

    private fun readGboardHeaderBoundsAndStrip(): Pair<Rect?, List<String>> {
        val headerCandPairs = ArrayList<Pair<Int, String>>()
        var foundHeaderRect: Rect? = null
        for (w in ui.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = w.root ?: continue
            if (root.packageName?.toString() != GBOARD_PACKAGE) continue

            fun findHeader(n: AccessibilityNodeInfo) {
                if (foundHeaderRect != null) return
                val rid = n.viewIdResourceName ?: ""
                if (rid.endsWith(":id/keyboard_header_view_holder")) {
                    val r = Rect().also { n.getBoundsInScreen(it) }
                    if (!r.isEmpty) foundHeaderRect = r
                    return
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { findHeader(it) }
            }
            findHeader(root)
            val hRect = foundHeaderRect ?: continue

            fun collectStrip(n: AccessibilityNodeInfo) {
                if (n.isVisibleToUser) {
                    val cls = n.className?.toString() ?: ""
                    val rid = n.viewIdResourceName ?: ""
                    val txt = n.text?.toString()?.trim() ?: ""
                    if (cls == "android.widget.TextView" && txt.isNotEmpty() && !rid.contains("key_pos_")) {
                        val r = Rect().also { n.getBoundsInScreen(it) }
                        if (!r.isEmpty && r.centerY() in hRect.top..hRect.bottom) {
                            headerCandPairs.add(r.left to txt)
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { collectStrip(it) }
            }
            collectStrip(root)
        }
        val strip = headerCandPairs.sortedBy { it.first }.map { it.second }.distinct().take(10)
        return foundHeaderRect to strip
    }

    /**
     * Reads visible candidates from Gboard's expanded candidate view (after tapping `∨`).
     * Excludes bottom action buttons and known non-candidate UI labels.
     */
    private fun readGboardExpandedCandidates(headerRect: Rect?): List<String> {
        data class CandNode(val rowBucket: Int, val left: Int, val text: String)
        val items = ArrayList<CandNode>()
        val topBound = headerRect?.top ?: 1200
        for (w in ui.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = w.root ?: continue
            if (root.packageName?.toString() != GBOARD_PACKAGE) continue

            // Find keyboard bottom / action bar boundary to exclude bottom control buttons
            val rootRect = Rect().also { root.getBoundsInScreen(it) }
            val bottomCutoff = rootRect.bottom - (90 * context.resources.displayMetrics.density).toInt()

            fun walk(n: AccessibilityNodeInfo) {
                if (n.isVisibleToUser) {
                    val cls = n.className?.toString() ?: ""
                    val rid = n.viewIdResourceName ?: ""
                    val txt = n.text?.toString()?.trim() ?: ""
                    if (cls == "android.widget.TextView" && txt.isNotEmpty() &&
                        !rid.contains("key_pos_") &&
                        txt !in GBOARD_NON_CANDIDATE_LABELS
                    ) {
                        val r = Rect().also { n.getBoundsInScreen(it) }
                        if (!r.isEmpty && r.top >= topBound && r.centerY() < bottomCutoff) {
                            // Bucket rows by 48px to preserve reading order (row-major, left-to-right)
                            items.add(CandNode(r.centerY() / 48, r.left, txt))
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it) }
            }
            walk(root)
        }
        return items
            .sortedWith(compareBy<CandNode> { it.rowBucket }.thenBy { it.left })
            .map { it.text }
            .distinct()
            .take(10)
    }

    private fun readGboardWithExpansion(strip: List<String>, headerRect: Rect?): Pair<List<String>, Boolean> {
        if (strip.size >= 5 || strip.isEmpty()) return strip to false
        val moreBtn = findNodeRectInIme { n ->
            val rid = n.viewIdResourceName ?: ""
            val desc = n.contentDescription?.toString() ?: ""
            rid.endsWith(":id/key_pos_show_more_candidates") ||
                desc.contains("その他の候補") || desc.contains("More candidates")
        } ?: return strip to false

        tapOrFlick(moreBtn.exactCenterX(), moreBtn.exactCenterY(), FlickDir.CENTER, 0f, 240)
        val expanded = readGboardExpandedCandidates(headerRect)
        // Merge preserving strip order first, then any additional expanded candidates
        val merged = LinkedHashSet<String>()
        merged.addAll(strip)
        merged.addAll(expanded)
        return merged.toList().take(10) to true
    }

    private fun readImeWindowPackage(): String? {
        for (w in ui.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val pkg = w.root?.packageName?.toString()
            if (!pkg.isNullOrBlank()) return pkg
        }
        return null
    }

    private fun findSumireKeyRect(resName: String): Rect? = onMain {
        val resourceId = context.resources.getIdentifier(resName, "id", context.packageName)
        if (resourceId == 0) return@onMain null
        WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
            val keyboard = root.findViewById<View>(R.id.keyboard_view) ?: return@firstNotNullOfOrNull null
            val view = keyboard.findViewById<View>(resourceId) ?: return@firstNotNullOfOrNull null
            if (!view.isShown || !view.getGlobalVisibleRect(Rect())) return@firstNotNullOfOrNull null
            val pos = IntArray(2)
            view.getLocationOnScreen(pos)
            Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
        }
    }

    private fun findNodeRectInIme(predicate: (AccessibilityNodeInfo) -> Boolean): Rect? {
        for (w in ui.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = w.root ?: continue
            fun walk(n: AccessibilityNodeInfo): Rect? {
                if (n.isVisibleToUser && predicate(n)) {
                    val r = Rect().also { n.getBoundsInScreen(it) }
                    if (!r.isEmpty) return r
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { walk(it)?.let { found -> return found } }
                }
                return null
            }
            walk(root)?.let { return it }
        }
        return null
    }

    private fun findNodeRectInAnyWindow(predicate: (AccessibilityNodeInfo) -> Boolean): Rect? {
        for (w in ui.windows) {
            val root = w.root ?: continue
            fun walk(n: AccessibilityNodeInfo): Rect? {
                if (n.isVisibleToUser && predicate(n)) {
                    val r = Rect().also { n.getBoundsInScreen(it) }
                    if (!r.isEmpty) return r
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { walk(it)?.let { found -> return found } }
                }
                return null
            }
            walk(root)?.let { return it }
        }
        return null
    }

    private fun calibrateSumire(): CalibratedLayout {
        val keyIdMap = mapOf(
            "あ" to "key_1", "か" to "key_2", "さ" to "key_3",
            "た" to "key_4", "な" to "key_5", "は" to "key_6",
            "ま" to "key_7", "や" to "key_8", "ら" to "key_9",
            "わ" to "key_11",
        )
        val rects = LinkedHashMap<String, Rect>()
        for ((group, resName) in keyIdMap) {
            rects[group] = findSumireKeyRect(resName)
                ?: error("Sumire 12-key calibration failed: missing $resName ($group)")
        }
        val modRect = findSumireKeyRect("key_small_letter")
            ?: error("Sumire 12-key calibration failed: missing key_small_letter")
        val rightArrow = findSumireKeyRect("key_move_cursor_right")
        return CalibratedLayout(
            imePackage = context.packageName,
            keyRects = rects,
            modRect = modRect,
            rightArrowRect = rightArrow,
            toggleMode = false,
            useRightArrowForToggle = false,
        )
    }

    private fun tryFindGboard12KeyRects(): Map<String, Rect> {
        val groups = listOf("あ", "か", "さ", "た", "な", "は", "ま", "や", "ら", "わ")
        val found = LinkedHashMap<String, Rect>()
        for (g in groups) {
            val r = findNodeRectInIme { n ->
                val txt = n.text?.toString()?.trim() ?: ""
                val desc = n.contentDescription?.toString()?.trim() ?: ""
                txt == g || desc == g || desc == "${g}行" || desc.startsWith("$g ") || desc.startsWith("${g}、")
            }
            if (r != null) found[g] = r
        }
        return found
    }

    private fun calibrateGboard(editText: EditText, flickDistPx: Float): CalibratedLayout {
        var rects = tryFindGboard12KeyRects()
        if (rects.size < 10) {
            val spaceRect = findNodeRectInIme { n ->
                val rid = n.viewIdResourceName ?: ""
                val desc = n.contentDescription?.toString() ?: ""
                rid.endsWith(":id/key_pos_space") || desc == "スペース" || desc == "Space"
            }
            if (spaceRect != null) {
                longPress(spaceRect.exactCenterX(), spaceRect.exactCenterY(), 750L, 700L)
                val twelveKeyOption = findNodeRectInAnyWindow { n ->
                    val txt = (n.text?.toString() ?: "").replace(" ", "").replace("　", "")
                    val desc = (n.contentDescription?.toString() ?: "").replace(" ", "").replace("　", "")
                    (txt.contains("12キー") || txt.contains("12-key") || desc.contains("12キー") || desc.contains("12-key")) &&
                        !txt.contains("Sumire") && !desc.contains("Sumire")
                }
                if (twelveKeyOption != null) {
                    tapOrFlick(twelveKeyOption.exactCenterX(), twelveKeyOption.exactCenterY(), FlickDir.CENTER, flickDistPx, 700)
                    rects = tryFindGboard12KeyRects()
                } else {
                    shell("input keyevent KEYCODE_BACK")
                    SystemClock.sleep(300)
                }
            }
        }
        if (rects.size < 10) {
            error("GBOARD_12KEY_NOT_FOUND: Found only ${rects.size}/10 Japanese 12-key buttons (${rects.keys}).")
        }
        val modRect = findNodeRectInIme { n ->
            val txt = n.text?.toString() ?: ""
            val desc = n.contentDescription?.toString() ?: ""
            txt.contains("゛") || txt.contains("小") ||
                desc.contains("濁点") || desc.contains("小文字") || desc.contains("大小")
        } ?: run {
            val rA = rects.getValue("あ")
            val rWa = rects.getValue("わ")
            Rect(rA.left, rWa.top, rA.right, rWa.bottom)
        }
        val rightArrow = findNodeRectInIme { n ->
            val desc = n.contentDescription?.toString() ?: ""
            val txt = n.text?.toString() ?: ""
            desc.contains("右") || desc.contains("カーソルを右") || txt == "→"
        }

        // Self-calibrate toggle mode
        clearEditor(editText)
        val rA = rects.getValue("あ")
        tapOrFlick(rA.exactCenterX(), rA.exactCenterY(), FlickDir.CENTER, flickDistPx, 55)
        tapOrFlick(rA.exactCenterX(), rA.exactCenterY(), FlickDir.CENTER, flickDistPx, 120)
        val probeText = onMain { editText.text?.toString() ?: "" }
        clearEditor(editText)
        val toggleMode = probeText != "ああ"
        var useRightArrow = false
        if (toggleMode && rightArrow != null) {
            tapOrFlick(rA.exactCenterX(), rA.exactCenterY(), FlickDir.CENTER, flickDistPx, 55)
            tapOrFlick(rightArrow.exactCenterX(), rightArrow.exactCenterY(), FlickDir.CENTER, flickDistPx, 55)
            tapOrFlick(rA.exactCenterX(), rA.exactCenterY(), FlickDir.CENTER, flickDistPx, 120)
            val probeArrow = onMain { editText.text?.toString() ?: "" }
            clearEditor(editText)
            useRightArrow = (probeArrow == "ああ")
        }

        return CalibratedLayout(
            imePackage = GBOARD_PACKAGE,
            keyRects = rects,
            modRect = modRect,
            rightArrowRect = rightArrow,
            toggleMode = toggleMode,
            useRightArrowForToggle = useRightArrow,
        )
    }

    private fun clearEditor(editText: EditText) {
        onMain {
            editText.setText("")
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.restartInput(editText)
        }
        SystemClock.sleep(170)
    }

    private fun typeModeA(input: String, layout: CalibratedLayout, flickDistPx: Float, perCharSleepMs: Long) {
        var prevKey: String? = null
        for (ch in input) {
            val g = KANA_GESTURE_MAP[ch]
                ?: error("Unsupported character in 12-key flick compiler: '$ch'")
            if (layout.toggleMode && prevKey == g.keyGroup && g.dir == FlickDir.CENTER) {
                if (layout.useRightArrowForToggle && layout.rightArrowRect != null) {
                    tapOrFlick(layout.rightArrowRect.exactCenterX(), layout.rightArrowRect.exactCenterY(), FlickDir.CENTER, flickDistPx, 45)
                } else {
                    SystemClock.sleep(1050)
                }
            }
            val keyRect = layout.keyRects.getValue(g.keyGroup)
            tapOrFlick(keyRect.exactCenterX(), keyRect.exactCenterY(), g.dir, flickDistPx, perCharSleepMs)
            repeat(g.modTaps) {
                tapOrFlick(layout.modRect.exactCenterX(), layout.modRect.exactCenterY(), FlickDir.CENTER, flickDistPx, 45)
            }
            prevKey = g.keyGroup
        }
    }

    private fun typeModeB(events: List<PerturbEvent>, layout: CalibratedLayout, baseFlickDistPx: Float) {
        var prevKey: String? = null
        for (ev in events) {
            val g = KANA_GESTURE_MAP[ev.ch]
                ?: error("Unsupported character in Mode B: '${ev.ch}'")
            if (layout.toggleMode && prevKey == g.keyGroup && g.dir == FlickDir.CENTER) {
                if (layout.useRightArrowForToggle && layout.rightArrowRect != null) {
                    tapOrFlick(layout.rightArrowRect.exactCenterX(), layout.rightArrowRect.exactCenterY(), FlickDir.CENTER, baseFlickDistPx, 45)
                } else {
                    SystemClock.sleep(1050)
                }
            }
            val r = layout.keyRects.getValue(g.keyGroup)
            val startX = r.exactCenterX() + ev.rx * r.width()
            val startY = r.exactCenterY() + ev.ry * r.height()
            val isFlick = g.dir != FlickDir.CENTER
            var endX = startX
            var endY = startY
            if (isFlick) {
                val rad = Math.toRadians(ev.angleDeg.toDouble())
                val vx = (g.dir.dx * cos(rad) - g.dir.dy * sin(rad)).toFloat()
                val vy = (g.dir.dx * sin(rad) + g.dir.dy * cos(rad)).toFloat()
                val dist = baseFlickDistPx * ev.distRatio
                endX = startX + vx * dist
                endY = startY + vy * dist
            }
            injectGesture(startX, startY, endX, endY, isFlick, ev.delayMs)
            repeat(g.modTaps) {
                tapOrFlick(layout.modRect.exactCenterX(), layout.modRect.exactCenterY(), FlickDir.CENTER, baseFlickDistPx, 45)
            }
            prevKey = g.keyGroup
        }
    }

    private fun waitForStripCandidates(
        isSumire: Boolean,
        minWaitMs: Long,
        maxWaitMs: Long,
    ): Triple<List<String>, Rect?, Long> {
        val start = SystemClock.uptimeMillis()
        SystemClock.sleep(minWaitMs)
        var headerRect: Rect? = null
        var lastCands = if (isSumire) {
            readSumireCandidates()
        } else {
            val (hr, s) = readGboardHeaderBoundsAndStrip()
            headerRect = hr
            s
        }
        var stableSince = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < maxWaitMs) {
            SystemClock.sleep(80)
            val now = if (isSumire) {
                readSumireCandidates()
            } else {
                val (hr, s) = readGboardHeaderBoundsAndStrip()
                if (hr != null) headerRect = hr
                s
            }
            if (now != lastCands) {
                lastCands = now
                stableSince = SystemClock.uptimeMillis()
            } else if (now.isNotEmpty() && SystemClock.uptimeMillis() - stableSince >= 180) {
                break
            }
        }
        return Triple(lastCands, headerRect, SystemClock.uptimeMillis() - start)
    }

    private fun loadCases(file: File, limit: Int): List<BenchCase> {
        require(file.exists()) { "Benchmark input file does not exist: ${file.absolutePath}" }
        val cases = ArrayList<BenchCase>()
        file.forEachLine { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachLine
            val obj = JSONObject(line)
            val eventsJson = obj.optJSONArray("char_events")
            val events = if (eventsJson != null) {
                (0 until eventsJson.length()).map { i ->
                    val e = eventsJson.getJSONObject(i)
                    PerturbEvent(
                        ch = e.getString("ch")[0],
                        rx = e.optDouble("rx", 0.0).toFloat(),
                        ry = e.optDouble("ry", 0.0).toFloat(),
                        angleDeg = e.optDouble("angle_deg", 0.0).toFloat(),
                        distRatio = e.optDouble("dist_ratio", 1.0).toFloat(),
                        delayMs = e.optLong("delay_ms", 55L),
                    )
                }
            } else {
                emptyList()
            }
            cases.add(
                BenchCase(
                    id = obj.getString("id"),
                    split = obj.optString("split", ""),
                    category = obj.getString("category"),
                    input = obj.getString("input"),
                    expectedReadings = obj.optJSONArray("expected_readings").toStringList(),
                    expectedSurfaces = obj.optJSONArray("expected_surfaces").toStringList(),
                    isClean = obj.optBoolean("is_clean", false),
                    charEvents = events,
                )
            )
        }
        return if (limit > 0) cases.take(limit) else cases
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { getString(it) }
    }

    @Test
    fun runBenchmarkV3Device() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("bench_v3_device") == "true")

        val mode = (args.getString("mode") ?: "mode_a").lowercase()
        require(mode == "mode_a" || mode == "mode_b") { "mode must be mode_a or mode_b" }
        val targetIme = (args.getString("target_ime") ?: "sumire").lowercase()
        require(targetIme == "sumire" || targetIme == "gboard") { "target_ime must be sumire or gboard" }
        val isSumire = targetIme == "sumire"
        val expandGboard = args.getString("expand_gboard")?.toBooleanStrictOrNull() ?: true

        val extDir = context.getExternalFilesDir(null)
            ?: error("context.getExternalFilesDir(null) returned null")
        val inputFile = File(extDir, args.getString("input_file") ?: "bench_v3_input.jsonl")
        val outputFile = File(extDir, args.getString("output_file") ?: "bench_v3_${mode}_${targetIme}.json")
        val limit = args.getString("limit")?.toIntOrNull() ?: 0
        val sumireOmission = args.getString("sumire_omission")?.toBooleanStrictOrNull() ?: true
        val sumireFlickTypo = args.getString("sumire_flick_typo")?.toBooleanStrictOrNull() ?: true

        val cases = loadCases(inputFile, limit)
        require(cases.isNotEmpty()) { "No cases loaded from ${inputFile.absolutePath}" }

        var appPrefBackup: String? = null
        if (isSumire) {
            AppPreference.init(context)
            appPrefBackup = AppPreference.exportAllToJson()
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            prefs.edit()
                .putBoolean("enable_typo_correction_japanese_flick_keyboard_preference", sumireFlickTypo)
                .putBoolean("omission_search_preference", sumireOmission)
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("learn_dictionary_preference", false)
                .commit()
        }

        val info = ui.serviceInfo
        val oldFlags = info.flags
        info.flags = oldFlags or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        ui.serviceInfo = info

        try {
            FastInputHostSession.launch(context).use { session ->
                var editTextRef: EditText? = null
                session.onActivity { activity ->
                    val edit = activity.findViewById<EditText>(android.R.id.edit)
                        ?: findFirstEditText(activity.window.decorView)
                        ?: error("No EditText found in FastInputHostActivity")
                    edit.requestFocus()
                    val imm = activity.getSystemService(InputMethodManager::class.java)
                    @Suppress("DEPRECATION")
                    imm?.showSoftInput(edit, InputMethodManager.SHOW_FORCED)
                    editTextRef = edit
                }
                val editText = editTextRef!!

                val expectedPkg = if (isSumire) context.packageName else GBOARD_PACKAGE
                var activePkg: String? = null
                val waitDeadline = SystemClock.uptimeMillis() + 8000L
                while (SystemClock.uptimeMillis() < waitDeadline) {
                    activePkg = readImeWindowPackage()
                    if (activePkg == expectedPkg) break
                    SystemClock.sleep(200)
                }
                require(activePkg == expectedPkg) {
                    "Expected IME window package '$expectedPkg' for target_ime=$targetIme, but saw '$activePkg'."
                }
                SystemClock.sleep(500)

                val flickDistPx = 48f * context.resources.displayMetrics.density
                val layout = if (isSumire) calibrateSumire() else calibrateGboard(editText, flickDistPx)

                // Warm-up dummy input (discarded)
                clearEditor(editText)
                typeModeA("あいう", layout, flickDistPx, 55)
                waitForStripCandidates(isSumire, 450, 1400)
                clearEditor(editText)

                val resultsArray = JSONArray()
                var matchCount = 0
                var expandedCount = 0
                val benchStartMs = SystemClock.uptimeMillis()

                for ((idx, c) in cases.withIndex()) {
                    clearEditor(editText)
                    val typeStart = SystemClock.uptimeMillis()
                    if (mode == "mode_b" && c.charEvents.isNotEmpty()) {
                        typeModeB(c.charEvents, layout, flickDistPx)
                    } else {
                        typeModeA(c.input, layout, flickDistPx, if (isSumire) 55 else 60)
                    }
                    val (stripCands, headerRect, waitMs) = waitForStripCandidates(
                        isSumire = isSumire,
                        minWaitMs = 260,
                        maxWaitMs = 900,
                    )
                    val (finalCands, didExpand) = if (!isSumire && expandGboard) {
                        readGboardWithExpansion(stripCands, headerRect)
                    } else {
                        stripCands to false
                    }
                    if (didExpand) expandedCount++
                    val totalMs = SystemClock.uptimeMillis() - typeStart
                    val actualComposing = onMain { editText.text?.toString() ?: "" }
                    val composingMatch = (actualComposing == c.input)
                    if (composingMatch) matchCount++

                    val row = JSONObject()
                        .put("id", c.id)
                        .put("split", c.split)
                        .put("category", c.category)
                        .put("input", c.input)
                        .put("actual_composing", actualComposing)
                        .put("composing_match", composingMatch)
                        .put("is_clean", c.isClean)
                        .put("strip_candidates", JSONArray(stripCands))
                        .put("candidates", JSONArray(finalCands))
                        .put("expanded", didExpand)
                        .put("wait_ms", waitMs)
                        .put("total_ms", totalMs)
                    resultsArray.put(row)

                    if ((idx + 1) % 20 == 0 || idx < 5 || (mode == "mode_a" && !composingMatch)) {
                        Log.i(
                            TAG,
                            "[$mode/$targetIme ${idx + 1}/${cases.size}] ${c.id} (${c.category}) " +
                                "in=[${c.input}] act=[$actualComposing] match=$composingMatch expd=$didExpand " +
                                "strip=${stripCands.take(3)} final=${finalCands.take(5)}"
                        )
                    }
                }
                clearEditor(editText)

                val totalWallMs = SystemClock.uptimeMillis() - benchStartMs
                val payload = JSONObject()
                    .put("benchmark", "Sumire Flick Typo Benchmark v3 (Device)")
                    .put("mode", mode)
                    .put("target_ime", targetIme)
                    .put("ime_package", layout.imePackage)
                    .put("toggle_mode", layout.toggleMode)
                    .put("use_right_arrow_for_toggle", layout.useRightArrowForToggle)
                    .put("expand_gboard", expandGboard)
                    .put("expanded_case_count", expandedCount)
                    .put("sumire_omission", if (isSumire) sumireOmission else JSONObject.NULL)
                    .put("sumire_flick_typo", if (isSumire) sumireFlickTypo else JSONObject.NULL)
                    .put("case_count", cases.size)
                    .put("composing_match_count", matchCount)
                    .put("total_wall_ms", totalWallMs)
                    .put("results", resultsArray)

                outputFile.writeText(payload.toString(2))
                Log.i(
                    TAG,
                    "DONE [$mode/$targetIme]: cases=${cases.size}, composing_match=$matchCount/${cases.size}, " +
                        "expanded=$expandedCount, wall=${totalWallMs}ms, out=${outputFile.absolutePath}"
                )
            }
        } finally {
            info.flags = oldFlags
            ui.serviceInfo = info
            if (isSumire && appPrefBackup != null) {
                runCatching { AppPreference.importAllFromJson(appPrefBackup) }
            }
        }
    }

    companion object {
        private const val TAG = "BENCH_V3_DEVICE"
        private const val GBOARD_PACKAGE = "com.google.android.inputmethod.latin"
        private val GBOARD_NON_CANDIDATE_LABELS = setOf(
            "あ", "か", "さ", "た", "な", "は", "ま", "や", "ら", "わ",
            "ABC", "123", "?123", "☆123", "゛゜小", "大/小", "確定", "改行", "空白",
            "日本語", "英語", "削除", "完了", "検索", "送信", "次へ",
        )

        private val KANA_GESTURE_MAP: Map<Char, KeyGesture> = mapOf(
            'あ' to KeyGesture("あ", FlickDir.CENTER),
            'い' to KeyGesture("あ", FlickDir.LEFT),
            'う' to KeyGesture("あ", FlickDir.UP),
            'え' to KeyGesture("あ", FlickDir.RIGHT),
            'お' to KeyGesture("あ", FlickDir.DOWN),
            'ぁ' to KeyGesture("あ", FlickDir.CENTER, 1),
            'ぃ' to KeyGesture("あ", FlickDir.LEFT, 1),
            'ぅ' to KeyGesture("あ", FlickDir.UP, 1),
            'ぇ' to KeyGesture("あ", FlickDir.RIGHT, 1),
            'ぉ' to KeyGesture("あ", FlickDir.DOWN, 1),
            'ゔ' to KeyGesture("あ", FlickDir.UP, 2),
            'か' to KeyGesture("か", FlickDir.CENTER),
            'き' to KeyGesture("か", FlickDir.LEFT),
            'く' to KeyGesture("か", FlickDir.UP),
            'け' to KeyGesture("か", FlickDir.RIGHT),
            'こ' to KeyGesture("か", FlickDir.DOWN),
            'が' to KeyGesture("か", FlickDir.CENTER, 1),
            'ぎ' to KeyGesture("か", FlickDir.LEFT, 1),
            'ぐ' to KeyGesture("か", FlickDir.UP, 1),
            'げ' to KeyGesture("か", FlickDir.RIGHT, 1),
            'ご' to KeyGesture("か", FlickDir.DOWN, 1),
            'さ' to KeyGesture("さ", FlickDir.CENTER),
            'し' to KeyGesture("さ", FlickDir.LEFT),
            'す' to KeyGesture("さ", FlickDir.UP),
            'せ' to KeyGesture("さ", FlickDir.RIGHT),
            'そ' to KeyGesture("さ", FlickDir.DOWN),
            'ざ' to KeyGesture("さ", FlickDir.CENTER, 1),
            'じ' to KeyGesture("さ", FlickDir.LEFT, 1),
            'ず' to KeyGesture("さ", FlickDir.UP, 1),
            'ぜ' to KeyGesture("さ", FlickDir.RIGHT, 1),
            'ぞ' to KeyGesture("さ", FlickDir.DOWN, 1),
            'た' to KeyGesture("た", FlickDir.CENTER),
            'ち' to KeyGesture("た", FlickDir.LEFT),
            'つ' to KeyGesture("た", FlickDir.UP),
            'て' to KeyGesture("た", FlickDir.RIGHT),
            'と' to KeyGesture("た", FlickDir.DOWN),
            'だ' to KeyGesture("た", FlickDir.CENTER, 1),
            'ぢ' to KeyGesture("た", FlickDir.LEFT, 1),
            'っ' to KeyGesture("た", FlickDir.UP, 1),
            'づ' to KeyGesture("た", FlickDir.UP, 2),
            'で' to KeyGesture("た", FlickDir.RIGHT, 1),
            'ど' to KeyGesture("た", FlickDir.DOWN, 1),
            'な' to KeyGesture("な", FlickDir.CENTER),
            'に' to KeyGesture("な", FlickDir.LEFT),
            'ぬ' to KeyGesture("な", FlickDir.UP),
            'ね' to KeyGesture("な", FlickDir.RIGHT),
            'の' to KeyGesture("な", FlickDir.DOWN),
            'は' to KeyGesture("は", FlickDir.CENTER),
            'ひ' to KeyGesture("は", FlickDir.LEFT),
            'ふ' to KeyGesture("は", FlickDir.UP),
            'へ' to KeyGesture("は", FlickDir.RIGHT),
            'ほ' to KeyGesture("は", FlickDir.DOWN),
            'ば' to KeyGesture("は", FlickDir.CENTER, 1),
            'び' to KeyGesture("は", FlickDir.LEFT, 1),
            'ぶ' to KeyGesture("は", FlickDir.UP, 1),
            'べ' to KeyGesture("は", FlickDir.RIGHT, 1),
            'ぼ' to KeyGesture("は", FlickDir.DOWN, 1),
            'ぱ' to KeyGesture("は", FlickDir.CENTER, 2),
            'ぴ' to KeyGesture("は", FlickDir.LEFT, 2),
            'ぷ' to KeyGesture("は", FlickDir.UP, 2),
            'ぺ' to KeyGesture("は", FlickDir.RIGHT, 2),
            'ぽ' to KeyGesture("は", FlickDir.DOWN, 2),
            'ま' to KeyGesture("ま", FlickDir.CENTER),
            'み' to KeyGesture("ま", FlickDir.LEFT),
            'む' to KeyGesture("ま", FlickDir.UP),
            'め' to KeyGesture("ま", FlickDir.RIGHT),
            'も' to KeyGesture("ま", FlickDir.DOWN),
            'や' to KeyGesture("や", FlickDir.CENTER),
            'ゆ' to KeyGesture("や", FlickDir.UP),
            'よ' to KeyGesture("や", FlickDir.DOWN),
            'ゃ' to KeyGesture("や", FlickDir.CENTER, 1),
            'ゅ' to KeyGesture("や", FlickDir.UP, 1),
            'ょ' to KeyGesture("や", FlickDir.DOWN, 1),
            'ら' to KeyGesture("ら", FlickDir.CENTER),
            'り' to KeyGesture("ら", FlickDir.LEFT),
            'る' to KeyGesture("ら", FlickDir.UP),
            'れ' to KeyGesture("ら", FlickDir.RIGHT),
            'ろ' to KeyGesture("ら", FlickDir.DOWN),
            'わ' to KeyGesture("わ", FlickDir.CENTER),
            'を' to KeyGesture("わ", FlickDir.LEFT),
            'ん' to KeyGesture("わ", FlickDir.UP),
            'ー' to KeyGesture("わ", FlickDir.RIGHT),
        )
    }
}
