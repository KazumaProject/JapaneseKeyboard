package com.kazumaproject.markdownhelperkeyboard.ime_service.feedback

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyVibrationFeedbackControllerTest {

    private fun snapshot(
        sdkInt: Int = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        hasVibrator: Boolean = true,
        batterySaver: Boolean = false,
        vibrateOn: Int = 1,
        hapticEnabled: Int = 1,
        hapticIntensity: Int = -1,
        keyboardVibrationEnabled: Int = -1,
    ): SystemKeyVibrationSnapshot = SystemKeyVibrationSnapshot(
        sdkInt = sdkInt,
        hasVibrator = hasVibrator,
        isBatterySaverEnabled = batterySaver,
        vibrateOnSetting = vibrateOn,
        hapticFeedbackEnabledSetting = hapticEnabled,
        hapticFeedbackIntensitySetting = hapticIntensity,
        keyboardVibrationEnabledSetting = keyboardVibrationEnabled,
    )

    @Test
    fun resolveRoute_coversApi24Through37AndSkipsWhenNoVibrator() {
        assertEquals(
            KeyVibrationRoute.SKIP,
            snapshot(sdkInt = 35, hasVibrator = false).resolveRoute(hasAttachedImeWindowView = true),
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_LEGACY_DURATION_SONIFICATION,
            snapshot(sdkInt = Build.VERSION_CODES.N_MR1).resolveRoute(hasAttachedImeWindowView = true),
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_EFFECT_SONIFICATION,
            snapshot(sdkInt = Build.VERSION_CODES.O).resolveRoute(hasAttachedImeWindowView = true),
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_EFFECT_SONIFICATION,
            snapshot(sdkInt = Build.VERSION_CODES.R).resolveRoute(hasAttachedImeWindowView = true),
        )
        // API 31 (S) and API 32 (S_V2) must also use VIBRATOR_MANAGER_TOUCH (not API 33+ only).
        assertEquals(
            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH,
            snapshot(sdkInt = Build.VERSION_CODES.S).resolveRoute(hasAttachedImeWindowView = true),
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH,
            snapshot(sdkInt = Build.VERSION_CODES.TIRAMISU).resolveRoute(hasAttachedImeWindowView = true),
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH,
            snapshot(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM).resolveRoute(hasAttachedImeWindowView = true),
        )
    }

    @Test
    fun resolveRoute_rescuesViaImeWindowHapticFeedbackWhenTouchFeedbackOffAndKeyboardVibrationAllowed() {
        // Pixel / Android 14 QPR2+ & Android 15+: Touch feedback OFF, Keyboard vibration ON (or default -1)
        val touchDisabledByFlag = snapshot(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            hapticEnabled = 0,
            keyboardVibrationEnabled = 1,
        )
        assertEquals(
            KeyVibrationRoute.IME_WINDOW_HAPTIC_FEEDBACK,
            touchDisabledByFlag.resolveRoute(hasAttachedImeWindowView = true),
        )
        // Without an attached IME window view, falls back to direct VibratorManager route
        assertEquals(
            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH,
            touchDisabledByFlag.resolveRoute(hasAttachedImeWindowView = false),
        )

        val touchDisabledByIntensity = snapshot(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            hapticEnabled = 1,
            hapticIntensity = 0,
            keyboardVibrationEnabled = -1,
        )
        assertEquals(
            KeyVibrationRoute.IME_WINDOW_HAPTIC_FEEDBACK,
            touchDisabledByIntensity.resolveRoute(hasAttachedImeWindowView = true),
        )

        // When keyboard_vibration_enabled is explicitly 0 (OFF), do NOT rescue
        val bothOff = snapshot(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            hapticEnabled = 0,
            keyboardVibrationEnabled = 0,
        )
        assertEquals(
            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH,
            bothOff.resolveRoute(hasAttachedImeWindowView = true),
        )
    }

    @Test
    fun api31Payloads_specifyUsageTouchAndReuseCachedImmutableInstances() {
        val payloadsClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.feedback.KeyVibrationFeedbackController\$Api31Payloads"
        )
        val instance = payloadsClass.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val getCombined = payloadsClass.getDeclaredMethod("getTickCombinedVibration").apply { isAccessible = true }
        val getAttrs = payloadsClass.getDeclaredMethod("getTouchVibrationAttributes").apply { isAccessible = true }

        val combined1 = getCombined.invoke(instance) as CombinedVibration
        val combined2 = getCombined.invoke(instance) as CombinedVibration
        val attrs1 = getAttrs.invoke(instance) as VibrationAttributes
        val attrs2 = getAttrs.invoke(instance) as VibrationAttributes

        assertSame(combined1, combined2)
        assertSame(attrs1, attrs2)
        assertEquals(VibrationAttributes.USAGE_TOUCH, attrs1.usage)
    }

    @Test
    fun vibrateKey_cachesSystemSnapshotWithinTtlAndReloadsAfterInvalidate() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        var nowMs = 1_000L
        var loadCount = 0
        var touchEnabled = 1

        val controller = KeyVibrationFeedbackController(
            context = appContext,
            clockUptimeMs = { nowMs },
            snapshotLoader = {
                loadCount += 1
                snapshot(
                    sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                    hapticEnabled = touchEnabled,
                    keyboardVibrationEnabled = 1,
                )
            },
        )

        val directRoutes = mutableListOf<KeyVibrationRoute>()
        var imeHapticCalls = 0
        val attachedView = AttachedTestView(appContext)

        repeat(5) {
            nowMs += 100L
            controller.vibrateKey(
                imeWindowViewProvider = { attachedView },
                postBackground = { it() },
                runOnMain = { it() },
                isOnMainThread = { true },
                performImeHaptic = {
                    imeHapticCalls += 1
                    true
                },
                performDirectRoute = { route, _ -> directRoutes += route },
            )
        }

        assertEquals("Snapshot should be loaded once within 2s TTL", 1, loadCount)
        assertEquals(5, directRoutes.size)
        assertTrue(directRoutes.all { it == KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH })
        assertEquals(0, imeHapticCalls)

        // User disables OS Touch Feedback and returns to keyboard -> onStartInputView invalidates cache
        touchEnabled = 0
        controller.invalidateSnapshotCache()
        controller.vibrateKey(
            imeWindowViewProvider = { attachedView },
            postBackground = { it() },
            runOnMain = { it() },
            isOnMainThread = { true },
            performImeHaptic = {
                imeHapticCalls += 1
                true
            },
            performDirectRoute = { route, _ -> directRoutes += route },
        )

        assertEquals(2, loadCount)
        assertEquals(1, imeHapticCalls)
        assertEquals("Should not also invoke direct route when IME haptic succeeds", 5, directRoutes.size)

        // If IME window performHapticFeedback returns false, falls back to direct route cleanly
        controller.vibrateKey(
            imeWindowViewProvider = { attachedView },
            postBackground = { it() },
            runOnMain = { it() },
            isOnMainThread = { true },
            performImeHaptic = { false },
            performDirectRoute = { route, _ -> directRoutes += route },
        )
        assertEquals(6, directRoutes.size)
        assertEquals(KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH, directRoutes.last())

        // After TTL expires, snapshot reloads automatically
        nowMs += KeyVibrationFeedbackController.SNAPSHOT_CACHE_TTL_MS + 1L
        controller.currentSnapshot()
        assertEquals(3, loadCount)

        // Uptime 0ms boundary (e.g. fresh Robolectric clock) also caches atomically without false miss
        var zeroClockLoads = 0
        val zeroClockController = KeyVibrationFeedbackController(
            context = appContext,
            clockUptimeMs = { 0L },
            snapshotLoader = {
                zeroClockLoads += 1
                snapshot()
            },
        )
        zeroClockController.currentSnapshot()
        zeroClockController.currentSnapshot()
        assertEquals(1, zeroClockLoads)
    }

    @Test
    fun vibrateKey_offMainThreadResolvesViewLazilyOnMainAndRespectsDetachedView() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val controller = KeyVibrationFeedbackController(
            context = appContext,
            snapshotLoader = {
                snapshot(
                    sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                    hapticEnabled = 0,
                    keyboardVibrationEnabled = 1,
                )
            },
        )

        val queuedMainTasks = mutableListOf<() -> Unit>()
        val directRoutes = mutableListOf<KeyVibrationRoute>()
        var currentView: AttachedTestView? = AttachedTestView(appContext)
        var imeHapticCalls = 0

        controller.vibrateKey(
            imeWindowViewProvider = { currentView },
            postBackground = { it() },
            runOnMain = { queuedMainTasks += it },
            isOnMainThread = { false },
            performImeHaptic = {
                imeHapticCalls += 1
                true
            },
            performDirectRoute = { route, _ -> directRoutes += route },
        )

        // Simulate view detaching BEFORE queued main-thread runnable executes
        currentView?.attached = false
        assertEquals(1, queuedMainTasks.size)
        queuedMainTasks.removeAt(0).invoke()

        assertEquals("Detached view must not receive performHapticFeedback", 0, imeHapticCalls)
        assertEquals(listOf(KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH), directRoutes)
    }

    @Test
    fun performKeyboardTapOnImeWindowView_passesKeyboardTapAndIgnoreViewSettingFlag() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val recordingView = object : View(appContext) {
            var lastConstant = -1
            var lastFlags = -1
            override fun performHapticFeedback(feedbackConstant: Int, flags: Int): Boolean {
                lastConstant = feedbackConstant
                lastFlags = flags
                return true
            }
        }

        assertTrue(KeyVibrationFeedbackController.performKeyboardTapOnImeWindowView(recordingView))
        assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, recordingView.lastConstant)
        assertEquals(HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING, recordingView.lastFlags)
    }

    @Test
    fun detectSuppressionReason_accuratelyDistinguishesRescuedAndSuppressedStates() {
        assertNull(snapshot(hasVibrator = false, vibrateOn = 0).detectSuppressionReason())
        assertEquals(
            SystemVibrationSuppressionReason.MASTER_VIBRATION_OFF,
            snapshot(vibrateOn = 0).detectSuppressionReason(),
        )
        assertEquals(
            SystemVibrationSuppressionReason.BATTERY_SAVER_ON,
            snapshot(batterySaver = true).detectSuppressionReason(),
        )
        // Android 13 (no separate keyboard vibration setting): Touch feedback OFF -> suppressed
        assertEquals(
            SystemVibrationSuppressionReason.TOUCH_AND_KEYBOARD_HAPTICS_OFF,
            snapshot(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                hapticEnabled = 0,
                keyboardVibrationEnabled = -1,
            ).detectSuppressionReason(),
        )
        // Pixel Android 14 QPR2+ (SDK 34) with keyboard_vibration_enabled = 1: rescued -> NOT suppressed
        assertNull(
            snapshot(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hapticIntensity = 0,
                keyboardVibrationEnabled = 1,
            ).detectSuppressionReason(),
        )
        // Android 15+ (SDK 35) with default keyboard_vibration_enabled (-1) or 1: rescued -> NOT suppressed
        assertNull(
            snapshot(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                hapticIntensity = 0,
                keyboardVibrationEnabled = -1,
            ).detectSuppressionReason(),
        )
        // Android 15+ (SDK 35) with BOTH Touch feedback OFF and Keyboard vibration OFF: suppressed
        assertEquals(
            SystemVibrationSuppressionReason.TOUCH_AND_KEYBOARD_HAPTICS_OFF,
            snapshot(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                hapticIntensity = 0,
                keyboardVibrationEnabled = 0,
            ).detectSuppressionReason(),
        )
    }

    @Test
    fun inspectSystemSnapshot_readsSettingsSystemKeysSafely() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val resolver = appContext.contentResolver
        Settings.System.putInt(resolver, KeyVibrationFeedbackController.SETTING_VIBRATE_ON, 1)
        Settings.System.putInt(resolver, KeyVibrationFeedbackController.SETTING_HAPTIC_FEEDBACK_ENABLED, 0)
        Settings.System.putInt(resolver, KeyVibrationFeedbackController.SETTING_HAPTIC_FEEDBACK_INTENSITY, 0)
        Settings.System.putInt(resolver, KeyVibrationFeedbackController.SETTING_KEYBOARD_VIBRATION_ENABLED, 1)

        val snap = KeyVibrationFeedbackController.inspectSystemSnapshot(
            context = appContext,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
        )
        assertEquals(1, snap.vibrateOnSetting)
        assertEquals(0, snap.hapticFeedbackEnabledSetting)
        assertEquals(0, snap.hapticFeedbackIntensitySetting)
        assertEquals(1, snap.keyboardVibrationEnabledSetting)
        assertTrue(snap.isTouchFeedbackDisabledBySystem)
        assertFalse(snap.isKeyboardVibrationExplicitlyDisabled)
    }

    @Test
    fun memoryLeak_controllerNeverRetainsCallerContextOrTransientImeViews() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val (controller, callerContextRef) = createControllerWithTransientWrapperContext(appContext)
        forceGcUntilCleared(callerContextRef)
        assertNull("KeyVibrationFeedbackController must retain only applicationContext", callerContextRef.get())

        val viewRef = exerciseControllerWithTransientView(controller, appContext)
        forceGcUntilCleared(viewRef)
        assertNull("KeyVibrationFeedbackController must never retain transient IME View references", viewRef.get())
    }

    @Test
    fun memoryLeak_morseKeyboardClearCallbacksReleasesCapturedHostAndAnchorView() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val morseView = MorseKeyboardView(appContext)
        val (hostRef, anchorRef) = bindAndClearMorseCallbacks(morseView, appContext)

        assertNotNull(morseView)
        forceGcUntilCleared(hostRef)
        forceGcUntilCleared(anchorRef)
        assertNull("clearCallbacks() must release captured host references", hostRef.get())
        assertNull("clearCallbacks() must release guideAnchor View reference", anchorRef.get())
    }

    private fun createControllerWithTransientWrapperContext(
        appContext: Context,
    ): Pair<KeyVibrationFeedbackController, WeakReference<Context>> {
        val wrapper = object : ContextWrapper(appContext) {}
        val ref = WeakReference<Context>(wrapper)
        val controller = KeyVibrationFeedbackController(
            context = wrapper,
            snapshotLoader = { snapshot(hapticEnabled = 0, keyboardVibrationEnabled = 1) },
        )
        return controller to ref
    }

    private fun exerciseControllerWithTransientView(
        controller: KeyVibrationFeedbackController,
        appContext: Context,
    ): WeakReference<View> {
        var transientView: AttachedTestView? = AttachedTestView(appContext)
        val ref = WeakReference<View>(transientView)
        controller.vibrateKey(
            imeWindowViewProvider = { transientView },
            postBackground = { it() },
            runOnMain = { it() },
            isOnMainThread = { true },
            performImeHaptic = { true },
            performDirectRoute = { _, _ -> },
        )
        transientView = null
        return ref
    }

    private fun bindAndClearMorseCallbacks(
        morseView: MorseKeyboardView,
        appContext: Context,
    ): Pair<WeakReference<Any>, WeakReference<View>> {
        val fakeHost = Any()
        val anchor = FrameLayout(appContext)
        val hostRef = WeakReference(fakeHost)
        val anchorRef = WeakReference<View>(anchor)

        morseView.guideAnchor = anchor
        morseView.guideAvoidView = { if (fakeHost.hashCode() != 0) anchor else null }
        morseView.onVibrate = { fakeHost.hashCode() != 0 }
        morseView.onInteraction = { fakeHost.toString() }
        morseView.clearCallbacks()

        return hostRef to anchorRef
    }

    private fun forceGcUntilCleared(ref: WeakReference<*>) {
        repeat(8) {
            if (ref.get() == null) return
            System.gc()
            System.runFinalization()
            Thread.sleep(15)
        }
    }

    private class AttachedTestView(context: Context) : View(context) {
        var attached: Boolean = true
        override fun isAttachedToWindow(): Boolean = attached
    }
}
