package com.kazumaproject.markdownhelperkeyboard

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.widget.PopupWindow
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Pixel-exact popup position & reuse verification across QWERTY (default + Cupertino skin),
 * Sumire 入力β (TFBI), and TenKey on a real Android device.
 */
@RunWith(AndroidJUnit4::class)
class PopupPositionVerificationDeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private val ui get() = ins.uiAutomation

    private data class PopupSnapshot(
        val rect: Rect,
        val padLeft: Int,
        val padTop: Int,
        val padRight: Int,
        val padBottom: Int,
        val text: String,
        val popupIdentity: Int,
    )

    @Test
    fun verifyQwertyDefaultPopupPositionsOnReuse() {
        assumeFalse(
            "QWERTY key preview popups are disabled on tablets (sw600dp+)",
            context.resources.getBoolean(com.kazumaproject.core.R.bool.isTablet),
        )
        val target = "${context.packageName}/${IMEService::class.java.name}"
        val previousIme = shell("settings get secure default_input_method")
        val wasEnabled = shell("ime list -s").lines().any { it.startsWith(context.packageName + "/") }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val savedPrefs = snapshotPreferences(prefs)

        try {
            shell("input keyevent WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")
            check(
                prefs.edit()
                    .putString("keyboard_order_preference", "[\"ROMAJI\"]")
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("keyboard_floating_preference", false)
                    .putBoolean("qwerty_show_popup_window_preference", true)
                    .putString("qwerty_romaji_initial_input_mode_preference", "japanese")
                    .putBoolean("enable_joint_ime_reranker_preference", false)
                    .putBoolean("zenz_enable_state_preference", false)
                    .putBoolean("zenz_rerank_preference", false)
                    .commit()
            )

            ActivityScenario.launch<FastInputHostActivity>(Intent(context, FastInputHostActivity::class.java)).use { scenario ->
                var hostDecorView: View? = null
                scenario.onActivity {
                    hostDecorView = it.window.decorView
                    it.restartEditorInput(clearText = true)
                }

                val qwertyView = waitForImeViewReady(
                    viewClassName = "QWERTYKeyboardView",
                    requiredKeyLabels = listOf("q", "g", "a", "p", "m", "w", "l"),
                    hostDecorView = hostDecorView,
                )
                verifyQwertyPopupOnView(qwertyView, skin = null)
            }
        } finally {
            restorePreferences(prefs, savedPrefs)
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            if (!wasEnabled) shell("ime disable $target")
        }
    }

    @Test
    fun verifyQwertyCupertinoSkinPopupPositionsOnReuse() {
        assumeFalse(
            "QWERTY key preview popups are disabled on tablets (sw600dp+)",
            context.resources.getBoolean(com.kazumaproject.core.R.bool.isTablet),
        )
        val intent = Intent(context, SkinTestHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("keyboard", "qwerty")
            .putExtra("dark", false)
            .putExtra("skin", "cupertino")

        val host = launchSkinHost(intent)
        try {
            SystemClock.sleep(500)
            verifyQwertyPopupOnView(host.keyboard, skin = "cupertino")
        } finally {
            ins.runOnMainSync { host.finish() }
            SystemClock.sleep(200)
        }
    }

    private fun verifyQwertyPopupOnView(kbView: View, skin: String?) {
        // Exercise left edge (q, a), center descender (g), center non-descender (w), right edge (p, l), bottom (m)
        val keySequence = listOf("q", "g", "a", "p", "m", "w", "l")
        val firstPass = LinkedHashMap<String, PopupSnapshot>()
        val secondPass = LinkedHashMap<String, PopupSnapshot>()
        val keyRects = LinkedHashMap<String, Rect>()

        fun tapAndInspect(passLabel: String, keyLabel: String): PopupSnapshot {
            lateinit var keyView: TextView
            val keyRect = Rect()
            ins.runOnMainSync {
                keyView = requireNotNull(findTextViewByLabel(kbView, keyLabel)) {
                    "Key '$keyLabel' not found in QWERTYKeyboardView"
                }
                val loc = IntArray(2)
                keyView.getLocationOnScreen(loc)
                keyRect.set(loc[0], loc[1], loc[0] + keyView.width, loc[1] + keyView.height)
                keyRects[keyLabel] = keyRect
            }

            val cx = keyRect.exactCenterX()
            val cy = keyRect.exactCenterY()
            val down = SystemClock.uptimeMillis()
            injectTouch(MotionEvent.ACTION_DOWN, down, down, cx, cy)

            var snapshot: PopupSnapshot? = null
            try {
                await("showing popup for key '$keyLabel' ($passLabel, skin=$skin)") {
                    ins.runOnMainSync {
                        val field = kbView.javaClass.getDeclaredField("keyPreviewPopups").apply { isAccessible = true }
                        @Suppress("UNCHECKED_CAST")
                        val popups = field.get(kbView) as Map<Int, PopupWindow>
                        val popup = popups.values.firstOrNull()
                        if (popup != null && popup.isShowing) {
                            val content = popup.contentView
                            if (isPopupContentReady(content)) {
                                val loc = IntArray(2)
                                content.getLocationOnScreen(loc)
                                val tv = if (content is TextView) content else content.findViewById(com.kazumaproject.qwerty_keyboard.R.id.preview_text)
                                snapshot = PopupSnapshot(
                                    rect = Rect(loc[0], loc[1], loc[0] + content.width, loc[1] + content.height),
                                    padLeft = tv?.paddingLeft ?: 0,
                                    padTop = tv?.paddingTop ?: 0,
                                    padRight = tv?.paddingRight ?: 0,
                                    padBottom = tv?.paddingBottom ?: 0,
                                    text = tv?.text?.toString().orEmpty(),
                                    popupIdentity = System.identityHashCode(popup),
                                )
                            }
                        }
                    }
                    snapshot != null
                }
            } finally {
                injectTouch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), cx, cy)
            }

            await("popup dismissal for key '$keyLabel' ($passLabel)") {
                var dismissed = false
                ins.runOnMainSync {
                    val f1 = kbView.javaClass.getDeclaredField("keyPreviewPopups").apply { isAccessible = true }
                    val f2 = kbView.javaClass.getDeclaredField("deferredPopupDismissals").apply { isAccessible = true }
                    dismissed = (f1.get(kbView) as Map<*, *>).isEmpty() &&
                        (f2.get(kbView) as Map<*, *>).isEmpty()
                }
                dismissed
            }
            return requireNotNull(snapshot)
        }

        // Pass 1 (fresh / initial pool warmup)
        for (k in keySequence) {
            firstPass[k] = tapAndInspect("pass1", k)
        }
        // Pass 2 (reverse order so every key reuses a PopupWindow previously used by a DIFFERENT key,
        // including descender <-> non-descender and left-edge <-> right-edge transitions!)
        for (k in keySequence.reversed()) {
            secondPass[k] = tapAndInspect("pass2", k)
        }

        val allIdentities = (firstPass.values + secondPass.values).map { it.popupIdentity }.toSet()
        println("QWERTY(skin=$skin) unique PopupWindow instances across 14 taps = ${allIdentities.size}")
        assertTrue(
            "Expected PopupWindow pooling to reuse instances (got ${allIdentities.size} unique for 14 taps)",
            allIdentities.size <= 3,
        )

        for (k in keySequence) {
            val s1 = firstPass.getValue(k)
            val s2 = secondPass.getValue(k)
            val kr = keyRects.getValue(k)
            println("QWERTY(skin=$skin) key='$k' keyRect=$kr | pass1=${s1.rect} pad=(${s1.padLeft},${s1.padTop},${s1.padRight}) text='${s1.text}' | pass2=${s2.rect} pad=(${s2.padLeft},${s2.padTop},${s2.padRight}) text='${s2.text}'")

            assertEquals("Popup rect shifted on reuse for key '$k' (skin=$skin)", s1.rect, s2.rect)
            assertEquals("Popup paddingLeft shifted on reuse for key '$k' (skin=$skin)", s1.padLeft, s2.padLeft)
            assertEquals("Popup paddingTop shifted on reuse for key '$k' (skin=$skin)", s1.padTop, s2.padTop)
            assertEquals("Popup paddingRight shifted on reuse for key '$k' (skin=$skin)", s1.padRight, s2.padRight)
            assertEquals("Popup text mismatch on reuse for key '$k' (skin=$skin)", s1.text, s2.text)
            assertTrue("Popup text should match key '$k' case-insensitively", s2.text.equals(k, ignoreCase = true))

            assertTrue("Popup top (${s2.rect.top}) must be above key top (${kr.top}) for '$k'", s2.rect.top < kr.top)
            if (k in setOf("g", "w", "m")) {
                val centerDiff = abs(s2.rect.centerX() - kr.centerX())
                assertTrue(
                    "Center key '$k' popup centerX=${s2.rect.centerX()} drifted from key centerX=${kr.centerX()} (diff=$centerDiff)",
                    centerDiff <= 2,
                )
            }
        }

        if (skin == "cupertino") {
            val gPadTop = secondPass.getValue("g").padTop
            val aPadTop = secondPass.getValue("a").padTop
            assertTrue(
                "Cupertino descender 'g' padTop ($gPadTop) should be smaller than non-descender 'a' padTop ($aPadTop)",
                gPadTop < aPadTop,
            )
        }
    }

    @Test
    fun verifySumireBetaTfbiPopupPositionsOnReuse() {
        val target = "${context.packageName}/${IMEService::class.java.name}"
        val previousIme = shell("settings get secure default_input_method")
        val wasEnabled = shell("ime list -s").lines().any { it.startsWith(context.packageName + "/") }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val savedPrefs = snapshotPreferences(prefs)

        try {
            shell("input keyevent WAKEUP")
            shell("wm dismiss-keyguard")
            shell("ime enable $target")
            shell("ime set $target")
            check(
                prefs.edit()
                    .putString("keyboard_order_preference", "[\"SUMIRE\"]")
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("keyboard_floating_preference", false)
                    .putString("sumire_keyboard_style_preference", "second-flick")
                    .putBoolean("sumire_show_flick_popup_preference", true)
                    .putString("sumire_flick_rotation_preference", "default")
                    .putBoolean("enable_joint_ime_reranker_preference", false)
                    .putBoolean("zenz_enable_state_preference", false)
                    .putBoolean("zenz_rerank_preference", false)
                    .commit()
            )

            ActivityScenario.launch<FastInputHostActivity>(Intent(context, FastInputHostActivity::class.java)).use { scenario ->
                var hostDecorView: View? = null
                scenario.onActivity {
                    hostDecorView = it.window.decorView
                    it.restartEditorInput(clearText = true)
                }

                val keyLabels = listOf("あ", "か", "さ", "た", "な", "わ")
                val flickView = waitForImeViewReady(
                    viewClassName = "FlickKeyboardView",
                    requiredKeyLabels = keyLabels,
                    hostDecorView = hostDecorView,
                )
                val keyRects = LinkedHashMap<String, Rect>()
                ins.runOnMainSync {
                    for (lbl in keyLabels) {
                        val tv = requireNotNull(findTextViewByLabel(flickView, lbl)) {
                            "Key '$lbl' not found in FlickKeyboardView"
                        }
                        val loc = IntArray(2)
                        tv.getLocationOnScreen(loc)
                        keyRects[lbl] = Rect(loc[0], loc[1], loc[0] + tv.width, loc[1] + tv.height)
                    }
                }

                fun findShowingTfbiPopup(): PopupWindow? {
                    val controllers = buildList<Any> {
                        for (fieldName in listOf("tfbiControllers", "stickyTfbiControllers")) {
                            val f = flickView.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }
                            @Suppress("UNCHECKED_CAST")
                            addAll(f.get(flickView) as List<Any>)
                        }
                    }
                    for (ctrl in controllers) {
                        val pwField = ctrl.javaClass.getDeclaredField("popupWindow").apply { isAccessible = true }
                        val pw = pwField.get(ctrl) as? PopupWindow
                        if (pw != null && pw.isShowing) {
                            return pw
                        }
                    }
                    return null
                }

                fun pressAndCaptureTfbiPopup(label: String): PopupSnapshot {
                    val kr = keyRects.getValue(label)
                    val cx = kr.exactCenterX()
                    val cy = kr.exactCenterY()
                    val down = SystemClock.uptimeMillis()
                    injectTouch(MotionEvent.ACTION_DOWN, down, down, cx, cy)
                    var snap: PopupSnapshot? = null
                    try {
                        SystemClock.sleep(60)
                        // Move left to stage 1 ('い'/'き'/'し'...) so popup shows 2nd-stage petals too
                        injectTouch(MotionEvent.ACTION_MOVE, down, SystemClock.uptimeMillis(), cx - 140f, cy)

                        await("showing TFBI PopupWindow for key '$label'") {
                            ins.runOnMainSync {
                                val showingPopup = findShowingTfbiPopup()
                                val cv = showingPopup?.contentView
                                if (showingPopup != null && isPopupContentReady(cv)) {
                                    val loc = IntArray(2)
                                    cv!!.getLocationOnScreen(loc)
                                    snap = PopupSnapshot(
                                        rect = Rect(loc[0], loc[1], loc[0] + cv.width, loc[1] + cv.height),
                                        padLeft = 0, padTop = 0, padRight = 0, padBottom = 0,
                                        text = label,
                                        popupIdentity = System.identityHashCode(showingPopup),
                                    )
                                }
                            }
                            snap != null
                        }
                    } finally {
                        injectTouch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), cx - 140f, cy)
                    }

                    await("TFBI PopupWindow dismissal for key '$label'") {
                        var dismissed = false
                        ins.runOnMainSync {
                            dismissed = findShowingTfbiPopup() == null
                        }
                        dismissed
                    }
                    return requireNotNull(snap)
                }

                val pass1 = LinkedHashMap<String, PopupSnapshot>()
                val pass2 = LinkedHashMap<String, PopupSnapshot>()
                for (lbl in keyLabels) pass1[lbl] = pressAndCaptureTfbiPopup(lbl)
                for (lbl in keyLabels.reversed()) pass2[lbl] = pressAndCaptureTfbiPopup(lbl)

                for (lbl in keyLabels) {
                    val s1 = pass1.getValue(lbl)
                    val s2 = pass2.getValue(lbl)
                    val kr = keyRects.getValue(lbl)
                    println("SUMIRE_TFBI key='$lbl' keyRect=$kr | pass1=${s1.rect} id=${s1.popupIdentity} | pass2=${s2.rect} id=${s2.popupIdentity}")

                    // Same PopupWindow reused per controller!
                    assertEquals("TFBI PopupWindow should be reused for key '$lbl'", s1.popupIdentity, s2.popupIdentity)
                    // Exact 0px drift between 1st show and reused show!
                    assertEquals("TFBI popup rect shifted on reuse for key '$lbl'", s1.rect, s2.rect)
                    // Centered over the anchor key!
                    val dx = abs(s2.rect.centerX() - kr.centerX())
                    val dy = abs(s2.rect.centerY() - kr.centerY())
                    assertTrue("TFBI popup X center drifted from key '$lbl': popup=${s2.rect} key=$kr (dx=$dx)", dx <= 2)
                    assertTrue("TFBI popup Y center drifted from key '$lbl': popup=${s2.rect} key=$kr (dy=$dy)", dy <= 2)
                }
            }
        } finally {
            restorePreferences(prefs, savedPrefs)
            if (previousIme.isNotBlank() && previousIme != "null") shell("ime set $previousIme")
            if (!wasEnabled) shell("ime disable $target")
        }
    }

    private fun isPopupContentReady(content: View?): Boolean {
        if (content == null) return false
        val root = content.rootView ?: return false
        return content.isAttachedToWindow &&
            content.isLaidOut &&
            !content.isLayoutRequested &&
            root.isAttachedToWindow &&
            root.isLaidOut &&
            !root.isLayoutRequested &&
            content.width > 0 &&
            content.height > 0
    }

    private fun waitForImeViewReady(
        viewClassName: String,
        requiredKeyLabels: List<String>,
        hostDecorView: View?,
    ): View {
        var matchedView: View? = null
        var lastSnapshot: Pair<Rect, List<Rect>>? = null
        var stableSinceMs = 0L

        await("$viewClassName ready and settled in IME") {
            var currentView: View? = null
            var currentSnapshot: Pair<Rect, List<Rect>>? = null
            ins.runOnMainSync {
                val imeVisible = hostDecorView == null ||
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
                    hostDecorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                if (!imeVisible) return@runOnMainSync

                val roots = WindowInspector.getGlobalWindowViews()
                for (root in roots) {
                    val v = findViewByClassName(root, viewClassName)
                    if (v != null && v.isShown && v.isAttachedToWindow && v.width > 0 && v.height > 0) {
                        val vLoc = IntArray(2)
                        v.getLocationOnScreen(vLoc)
                        val viewRect = Rect(vLoc[0], vLoc[1], vLoc[0] + v.width, vLoc[1] + v.height)
                        val keyRects = ArrayList<Rect>(requiredKeyLabels.size)
                        for (label in requiredKeyLabels) {
                            val tv = findTextViewByLabel(v, label) ?: break
                            val kLoc = IntArray(2)
                            tv.getLocationOnScreen(kLoc)
                            keyRects.add(Rect(kLoc[0], kLoc[1], kLoc[0] + tv.width, kLoc[1] + tv.height))
                        }
                        if (keyRects.size == requiredKeyLabels.size) {
                            currentView = v
                            currentSnapshot = viewRect to keyRects
                            break
                        }
                    }
                }
            }

            val now = SystemClock.uptimeMillis()
            if (currentView != null && currentSnapshot != null) {
                if (currentSnapshot == lastSnapshot) {
                    if (now - stableSinceMs >= 250L) {
                        matchedView = currentView
                        return@await true
                    }
                } else {
                    lastSnapshot = currentSnapshot
                    stableSinceMs = now
                }
            } else {
                lastSnapshot = null
                stableSinceMs = 0L
            }
            false
        }
        return requireNotNull(matchedView)
    }

    private fun snapshotPreferences(prefs: SharedPreferences): Map<String, Any?> {
        val snapshot = LinkedHashMap<String, Any?>()
        for ((key, value) in prefs.all) {
            snapshot[key] = when (value) {
                is Set<*> -> value.filterIsInstance<String>().toSet()
                else -> value
            }
        }
        return snapshot
    }

    private fun restorePreferences(prefs: SharedPreferences, snapshot: Map<String, Any?>) {
        val editor = prefs.edit().clear()
        for ((key, value) in snapshot) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        check(editor.commit())
    }

    private fun launchSkinHost(intent: Intent): SkinTestHostActivity {
        ins.runOnMainSync { context.startActivity(intent) }
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            var host: SkinTestHostActivity? = null
            ins.runOnMainSync {
                host = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<SkinTestHostActivity>()
                    .firstOrNull()
            }
            if (host != null) return host!!
            SystemClock.sleep(50)
        }
        error("SkinTestHostActivity did not resume")
    }

    private fun findTextViewByLabel(view: View, label: String): TextView? {
        if (view is TextView && view.isShown && view.width > 0 && view.text?.toString()?.trim().equals(label, ignoreCase = true)) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findTextViewByLabel(view.getChildAt(i), label)?.let { return it }
            }
        }
        return null
    }

    private fun findViewByClassName(view: View, simpleName: String): View? {
        if (view.javaClass.simpleName == simpleName) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findViewByClassName(view.getChildAt(i), simpleName)?.let { return it }
            }
        }
        return null
    }

    private fun injectTouch(action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        val ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            check(ui.injectInputEvent(ev, false))
        } finally {
            ev.recycle()
        }
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(20)
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }
}
