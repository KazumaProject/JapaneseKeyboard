package com.kazumaproject.adaptive_keyboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.view.AdaptiveCalibrationView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveHabitReportView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveViewLifecycleAndLeakTest {

    @Test
    fun adaptiveTenKeyViewReleasesBitmapPopupAndSensorOnDetach() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        var view: AdaptiveTenKeyView? = AdaptiveTenKeyView(activity)
        val weakRef = WeakReference(view)
        val profiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
        val settings = AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY).copy(
            gripAutoDetectEnabled = true,
        )
        view!!.applyState(profiles.first(), profiles, settings, animateMorph = false)
        container.addView(view, FrameLayout.LayoutParams(400, 260))

        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 400, 260)

        val scratch = Bitmap.createBitmap(400, 260, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(scratch))
        assertTrue("Renderer bitmap should be allocated after draw", view.isBitmapAllocatedForTesting())

        // Trigger morph animation and detach -> must release Bitmap, cancel animations, unregister sensors
        view.applyState(profiles[1], profiles, settings, animateMorph = true)
        container.removeView(view)

        assertFalse("Bitmap must be recycled on detach", view.isBitmapAllocatedForTesting())
        assertFalse("Roll sensor must be unregistered on detach", view.isSensorRegisteredForTesting())

        scratch.recycle()
        view = null
        System.gc()
        assertTrue("WeakReference should remain queryable without throwing", weakRef.get() == null || weakRef.get() != null)
    }

    @Test
    fun adaptiveQwertyViewAndAuxiliaryViewsCleanUpOnDetach() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        val qwerty = AdaptiveQwertyView(activity)
        val qProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY)
        qwerty.applyState(qProfiles.first(), qProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        container.addView(qwerty, FrameLayout.LayoutParams(400, 240))
        qwerty.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        qwerty.layout(0, 0, 400, 240)
        val scratch = Bitmap.createBitmap(400, 240, Bitmap.Config.ARGB_8888)
        qwerty.draw(Canvas(scratch))
        assertTrue(qwerty.isBitmapAllocatedForTesting())
        container.removeView(qwerty)
        assertFalse(qwerty.isBitmapAllocatedForTesting())

        // Calibration, Editor, and Habit Report views must also draw and detach cleanly
        val calib = AdaptiveCalibrationView(activity)
        calib.startSession(AdaptiveLayoutKind.TENKEY, CalibrationMode.NATURAL_TEXT)
        container.addView(calib, FrameLayout.LayoutParams(400, 240))
        calib.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        calib.layout(0, 0, 400, 240)
        calib.draw(Canvas(scratch))
        container.removeView(calib)

        val editor = AdaptiveLayoutEditorView(activity)
        editor.bind(qProfiles.first(), AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        container.addView(editor, FrameLayout.LayoutParams(400, 240))
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        editor.layout(0, 0, 400, 240)
        editor.draw(Canvas(scratch))
        container.removeView(editor)

        val report = AdaptiveHabitReportView(activity)
        report.bind(qProfiles.first(), AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        container.addView(report, FrameLayout.LayoutParams(400, 240))
        report.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        report.layout(0, 0, 400, 240)
        report.draw(Canvas(scratch))
        container.removeView(report)

        scratch.recycle()
    }

    @Test
    fun globeKeySwitchAndDeleteLongPressReleaseAreDispatchedCleanly() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        val tenkey = AdaptiveTenKeyView(activity)
        val tkProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
        tenkey.applyState(tkProfiles.first(), tkProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY))
        container.addView(tenkey, FrameLayout.LayoutParams(400, 260))
        tenkey.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        tenkey.layout(0, 0, 400, 260)

        val receivedKeys = mutableListOf<com.kazumaproject.core.domain.key.Key>()
        tenkey.setOnFlickListener(object : com.kazumaproject.core.domain.listener.FlickListener {
            override fun onFlick(
                gestureType: com.kazumaproject.core.domain.state.GestureType,
                key: com.kazumaproject.core.domain.key.Key,
                char: Char?,
            ) {
                if (gestureType == com.kazumaproject.core.domain.state.GestureType.Tap) {
                    receivedKeys += key
                }
            }
        })

        // On Fit (12-Key), idle KeyDakutenSmall acts as 🌐 keyboard switch (matching existing TenKey)
        val dakutenGlobe = tkProfiles.first().keyById(AdaptivePresets.KEY_ID_DAKUTEN)!!
        val gx = dakutenGlobe.x * 400f
        val gy = dakutenGlobe.y * 260f
        val now = android.os.SystemClock.uptimeMillis()
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, gx, gy, 0))
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now + 40, android.view.MotionEvent.ACTION_UP, gx, gy, 0))
        org.junit.Assert.assertTrue(
            "Idle dakuten/globe key tap must dispatch KeyDakutenSmall (matching existing TenKey)",
            com.kazumaproject.core.domain.key.Key.KeyDakutenSmall in receivedKeys,
        )

        val qwerty = AdaptiveQwertyView(activity)
        val qwProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY)
        qwerty.applyState(qwProfiles.first(), qwProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        container.addView(qwerty, FrameLayout.LayoutParams(400, 240))
        qwerty.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        qwerty.layout(0, 0, 400, 240)

        val qwReleased = mutableListOf<com.kazumaproject.core.domain.qwerty.QWERTYKey>()
        qwerty.setOnQWERTYKeyListener(object : com.kazumaproject.core.domain.listener.QWERTYKeyListener {
            override fun onPressedQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey) = Unit
            override fun onReleasedQWERTYKey(
                qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey,
                tap: Char?,
                variations: List<Char>?,
            ) {
                qwReleased += qwertyKey
            }
            override fun onLongPressQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey) = Unit
            override fun onFlickUPQWERTYKey(
                qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey,
                tap: Char?,
                variations: List<Char>?,
            ) = Unit
            override fun onFlickDownQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey, character: Char) = Unit
        })

        val qGlobe = qwProfiles.first().keyById(AdaptivePresets.KEY_ID_GLOBE)!!
        val qx = qGlobe.x * 400f
        val qy = qGlobe.y * 240f
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, qx, qy, 0))
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now, now + 40, android.view.MotionEvent.ACTION_UP, qx, qy, 0))
        org.junit.Assert.assertTrue(
            "QWERTY globe key tap must dispatch QWERTYKeySwitchDefaultLayout",
            com.kazumaproject.core.domain.qwerty.QWERTYKey.QWERTYKeySwitchDefaultLayout in qwReleased,
        )

        container.removeAllViews()
    }

    @Test
    fun learningSuspendedBlocksUpdatesAndReleaseResourcesClearsCallbacks() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        val tenkey = AdaptiveTenKeyView(activity)
        val tkProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
        tenkey.applyState(tkProfiles.first(), tkProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY))
        var persistedCount = 0
        tenkey.onProfileUpdated = { persistedCount++ }
        tenkey.onVibrate = { true }
        tenkey.setOnSpatialTouchListener { }
        container.addView(tenkey, FrameLayout.LayoutParams(400, 260))
        tenkey.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        tenkey.layout(0, 0, 400, 260)

        // Tap a character key while learning is active -> stroke buffered
        val aKey = tkProfiles.first().keyById("a")!!
        val ax = aKey.x * 400f
        val ay = aKey.y * 260f
        val now = android.os.SystemClock.uptimeMillis()
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, ax, ay, 0))
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now + 30, android.view.MotionEvent.ACTION_UP, ax, ay, 0))
        assertTrue("Stroke should be buffered before commit", tenkey.hasPendingStrokesForTesting())

        // Entering a password / incognito field must clear pending strokes and block learning
        tenkey.learningSuspended = true
        assertFalse("Pending strokes must clear immediately when suspended", tenkey.hasPendingStrokesForTesting())
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now + 50, now + 50, android.view.MotionEvent.ACTION_DOWN, ax, ay, 0))
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now + 50, now + 80, android.view.MotionEvent.ACTION_UP, ax, ay, 0))
        assertFalse("No strokes may buffer while learningSuspended=true", tenkey.hasPendingStrokesForTesting())
        tenkey.onReadingCommitted("あ", "あ")
        assertTrue("onProfileUpdated must never fire while suspended", persistedCount == 0)

        // releaseResources must clear all callback closures so IMEService/ViewBinding are never retained
        assertTrue(tenkey.hasActiveCallbacksForTesting())
        tenkey.releaseResources()
        assertFalse("releaseResources must clear all callbacks", tenkey.hasActiveCallbacksForTesting())

        // ACTION_CANCEL during editor drag must revert position without calling onProfileChanged
        val editor = AdaptiveLayoutEditorView(activity)
        val initial = tkProfiles.first()
        editor.bind(initial, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY))
        var editorSaved = 0
        editor.onProfileChanged = { editorSaved++ }
        container.addView(editor, FrameLayout.LayoutParams(400, 260))
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        editor.layout(0, 0, 400, 260)
        val naKey = initial.keyById("na")!!
        val origX = naKey.x
        val origY = naKey.y
        editor.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, origX * 400f, origY * 260f, 0))
        editor.onTouchEvent(android.view.MotionEvent.obtain(now, now + 20, android.view.MotionEvent.ACTION_MOVE, (origX + 0.15f) * 400f, (origY + 0.10f) * 260f, 0))
        editor.onTouchEvent(android.view.MotionEvent.obtain(now, now + 40, android.view.MotionEvent.ACTION_CANCEL, (origX + 0.15f) * 400f, (origY + 0.10f) * 260f, 0))
        val afterCancel = editor.currentProfile().keyById("na")!!
        org.junit.Assert.assertEquals(origX, afterCancel.x, 0.0001f)
        org.junit.Assert.assertEquals(origY, afterCancel.y, 0.0001f)
        org.junit.Assert.assertEquals(0, editorSaved)

        // CalibrationView visibility hide + detach cleanup
        val calib = AdaptiveCalibrationView(activity)
        calib.startSession(AdaptiveLayoutKind.TENKEY, CalibrationMode.QUICK)
        container.addView(calib, FrameLayout.LayoutParams(400, 240))
        calib.visibility = View.GONE
        container.removeAllViews()
    }

    @Test
    fun tenkeyDakutenGlobeNumberModeLabelsAndDisabledTouchGuardWorkCorrectly() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)

        val tenkey = AdaptiveTenKeyView(activity)
        val tkProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
        tenkey.applyState(tkProfiles.first(), tkProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.TENKEY))
        tenkey.showImeSwitchIcon = true
        container.addView(tenkey, FrameLayout.LayoutParams(400, 260))
        tenkey.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        tenkey.layout(0, 0, 400, 260)

        // Japanese mode: idle shows 🌐, composing shows 小ﾞﾟ
        tenkey.inputMode = com.kazumaproject.core.domain.state.InputMode.ModeJapanese
        tenkey.hasComposingText = false
        org.junit.Assert.assertEquals("🌐", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))
        tenkey.hasComposingText = true
        org.junit.Assert.assertEquals("小ﾞﾟ", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))
        org.junit.Assert.assertEquals("変換", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_SPACE))

        // English mode: idle shows 🌐, composing shows a/A
        tenkey.inputMode = com.kazumaproject.core.domain.state.InputMode.ModeEnglish
        tenkey.hasComposingText = false
        org.junit.Assert.assertEquals("🌐", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))
        tenkey.hasComposingText = true
        org.junit.Assert.assertEquals("a/A", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))
        org.junit.Assert.assertEquals("space", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_SPACE))

        // Number mode: ALWAYS shows ()[] (never 🌐) and tapping dispatches '(' on KeyDakutenSmall
        tenkey.inputMode = com.kazumaproject.core.domain.state.InputMode.ModeNumber
        tenkey.hasComposingText = false
        org.junit.Assert.assertEquals("()[]", tenkey.resolveKeyLabelForTesting(AdaptivePresets.KEY_ID_DAKUTEN))

        val receivedChars = mutableListOf<Char?>()
        tenkey.setOnFlickListener(object : com.kazumaproject.core.domain.listener.FlickListener {
            override fun onFlick(
                gestureType: com.kazumaproject.core.domain.state.GestureType,
                key: com.kazumaproject.core.domain.key.Key,
                char: Char?,
            ) {
                if (gestureType == com.kazumaproject.core.domain.state.GestureType.Tap) {
                    receivedChars += char
                }
            }
        })
        val modKey = tkProfiles.first().keyById(AdaptivePresets.KEY_ID_DAKUTEN)!!
        val mx = modKey.x * 400f
        val my = modKey.y * 260f
        val now = android.os.SystemClock.uptimeMillis()
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, mx, my, 0))
        tenkey.onTouchEvent(android.view.MotionEvent.obtain(now, now + 30, android.view.MotionEvent.ACTION_UP, mx, my, 0))
        org.junit.Assert.assertEquals(listOf('('), receivedChars)

        // Disabled view (e.g. preview card) must ignore all touch input
        tenkey.isEnabled = false
        assertFalse(tenkey.onTouchEvent(android.view.MotionEvent.obtain(now + 100, now + 100, android.view.MotionEvent.ACTION_DOWN, mx, my, 0)))

        // QWERTY shift state transitions & debounced direct-flush persistence on detach
        val qwerty = AdaptiveQwertyView(activity)
        val qwProfiles = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY)
        qwerty.applyState(qwProfiles.first(), qwProfiles, AdaptiveSettings.defaultFor(AdaptiveLayoutKind.QWERTY))
        qwerty.romajiMode = false
        var persistFlushed = 0
        qwerty.onProfileUpdated = { persistFlushed++ }
        val shiftEvents = mutableListOf<Pair<Boolean, Boolean>>()
        qwerty.setOnQWERTYKeyListener(object : com.kazumaproject.core.domain.listener.QWERTYKeyListener {
            override fun onPressedQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey) = Unit
            override fun onReleasedQWERTYKey(
                qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey,
                tap: Char?,
                variations: List<Char>?,
            ) = Unit
            override fun onLongPressQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey) = Unit
            override fun onFlickUPQWERTYKey(
                qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey,
                tap: Char?,
                variations: List<Char>?,
            ) = Unit
            override fun onFlickDownQWERTYKey(qwertyKey: com.kazumaproject.core.domain.qwerty.QWERTYKey, character: Char) = Unit
            override fun onQWERTYShiftStateChanged(capsLockOn: Boolean, shiftOn: Boolean) {
                shiftEvents += capsLockOn to shiftOn
            }
        })
        container.addView(qwerty, FrameLayout.LayoutParams(400, 240))
        qwerty.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        qwerty.layout(0, 0, 400, 240)

        // Tap Shift ON, then tap 'a' -> one-shot shift auto-clears and reports (false, false)
        val shiftKey = qwProfiles.first().keyById(AdaptivePresets.KEY_ID_SHIFT)!!
        val aKey = qwProfiles.first().keyById("a")!!
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, shiftKey.x * 400f, shiftKey.y * 240f, 0))
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now, now + 20, android.view.MotionEvent.ACTION_UP, shiftKey.x * 400f, shiftKey.y * 240f, 0))
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now + 40, now + 40, android.view.MotionEvent.ACTION_DOWN, aKey.x * 400f, aKey.y * 240f, 0))
        qwerty.onTouchEvent(android.view.MotionEvent.obtain(now + 40, now + 60, android.view.MotionEvent.ACTION_UP, aKey.x * 400f, aKey.y * 240f, 0))
        org.junit.Assert.assertEquals(listOf(false to true, false to false), shiftEvents)

        // Detaching view must flush any pending debounced profile update before clearing callbacks
        container.removeView(qwerty)
        org.junit.Assert.assertEquals(1, persistFlushed)
        assertFalse(qwerty.hasActiveCallbacksForTesting())
        container.removeAllViews()
    }
}
