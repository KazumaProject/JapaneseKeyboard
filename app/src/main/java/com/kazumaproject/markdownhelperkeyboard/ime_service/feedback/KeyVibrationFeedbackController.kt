package com.kazumaproject.markdownhelperkeyboard.ime_service.feedback

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi

internal enum class KeyVibrationRoute {
    SKIP,
    IME_WINDOW_HAPTIC_FEEDBACK,
    VIBRATOR_MANAGER_TOUCH,
    VIBRATOR_EFFECT_SONIFICATION,
    VIBRATOR_LEGACY_DURATION_SONIFICATION,
}

internal enum class SystemVibrationSuppressionReason {
    MASTER_VIBRATION_OFF,
    BATTERY_SAVER_ON,
    TOUCH_AND_KEYBOARD_HAPTICS_OFF,
}

internal data class SystemKeyVibrationSnapshot(
    val sdkInt: Int,
    val hasVibrator: Boolean,
    val isBatterySaverEnabled: Boolean,
    val vibrateOnSetting: Int,
    val hapticFeedbackEnabledSetting: Int,
    val hapticFeedbackIntensitySetting: Int,
    val keyboardVibrationEnabledSetting: Int,
) {
    val isMasterVibrationEnabled: Boolean
        get() = vibrateOnSetting != 0

    val isTouchFeedbackDisabledBySystem: Boolean
        get() = hapticFeedbackEnabledSetting == 0 || hapticFeedbackIntensitySetting == 0

    val isKeyboardVibrationExplicitlyDisabled: Boolean
        get() = keyboardVibrationEnabledSetting == 0

    val isKeyboardVibrationExplicitlyEnabled: Boolean
        get() = keyboardVibrationEnabledSetting > 0

    fun shouldRescueViaImeWindowHapticFeedback(): Boolean {
        return sdkInt >= Build.VERSION_CODES.S &&
            hasVibrator &&
            isTouchFeedbackDisabledBySystem &&
            !isKeyboardVibrationExplicitlyDisabled
    }

    fun resolveRoute(hasAttachedImeWindowView: Boolean): KeyVibrationRoute {
        if (!hasVibrator) return KeyVibrationRoute.SKIP
        if (shouldRescueViaImeWindowHapticFeedback() && hasAttachedImeWindowView) {
            return KeyVibrationRoute.IME_WINDOW_HAPTIC_FEEDBACK
        }
        return resolveDirectVibratorRoute(sdkInt, hasVibrator)
    }

    fun detectSuppressionReason(): SystemVibrationSuppressionReason? {
        if (!hasVibrator) return null
        if (!isMasterVibrationEnabled) {
            return SystemVibrationSuppressionReason.MASTER_VIBRATION_OFF
        }
        if (isBatterySaverEnabled) {
            return SystemVibrationSuppressionReason.BATTERY_SAVER_ON
        }
        if (isTouchFeedbackDisabledBySystem) {
            val rescuedBySeparateImeKeyboardSetting =
                isKeyboardVibrationExplicitlyEnabled ||
                    (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM && !isKeyboardVibrationExplicitlyDisabled)
            if (!rescuedBySeparateImeKeyboardSetting) {
                return SystemVibrationSuppressionReason.TOUCH_AND_KEYBOARD_HAPTICS_OFF
            }
        }
        return null
    }

    companion object {
        fun resolveDirectVibratorRoute(sdkInt: Int, hasVibrator: Boolean): KeyVibrationRoute {
            if (!hasVibrator) return KeyVibrationRoute.SKIP
            return when {
                sdkInt >= Build.VERSION_CODES.S -> KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH
                sdkInt >= Build.VERSION_CODES.O -> KeyVibrationRoute.VIBRATOR_EFFECT_SONIFICATION
                else -> KeyVibrationRoute.VIBRATOR_LEGACY_DURATION_SONIFICATION
            }
        }
    }
}

internal class KeyVibrationFeedbackController(
    context: Context,
    private val clockUptimeMs: () -> Long = SystemClock::uptimeMillis,
    private val snapshotLoader: (Context) -> SystemKeyVibrationSnapshot = ::inspectSystemSnapshot,
) {
    private val appContext: Context = context.applicationContext ?: context

    private val vibratorManager: VibratorManager? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        } else {
            null
        }
    }

    private val legacyVibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } else {
            null
        }
    }

    private val sonificationAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .build()
    }

    private data class CachedSnapshot(
        val snapshot: SystemKeyVibrationSnapshot,
        val loadedAtUptimeMs: Long,
    )

    @Volatile
    private var cachedEntry: CachedSnapshot? = null

    fun invalidateSnapshotCache() {
        cachedEntry = null
    }

    fun currentSnapshot(): SystemKeyVibrationSnapshot {
        val now = clockUptimeMs()
        val existing = cachedEntry
        if (existing != null && now - existing.loadedAtUptimeMs in 0 until SNAPSHOT_CACHE_TTL_MS) {
            return existing.snapshot
        }
        return snapshotLoader(appContext).also { loaded ->
            cachedEntry = CachedSnapshot(snapshot = loaded, loadedAtUptimeMs = now)
        }
    }

    fun vibrateKey(
        imeWindowViewProvider: () -> View?,
        postBackground: (() -> Unit) -> Unit,
        runOnMain: (() -> Unit) -> Unit,
        isOnMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() },
        performImeHaptic: (View) -> Boolean = ::performKeyboardTapOnImeWindowView,
        performDirectRoute: (KeyVibrationRoute, (() -> Unit) -> Unit) -> Unit = ::executeDirectRoute,
    ) {
        val snapshot = currentSnapshot()
        if (!snapshot.hasVibrator) return

        if (snapshot.shouldRescueViaImeWindowHapticFeedback()) {
            if (isOnMainThread()) {
                val imeView = imeWindowViewProvider()?.takeIf { it.isAttachedToWindow }
                if (imeView != null && performImeHaptic(imeView)) {
                    return
                }
                val fallbackRoute = SystemKeyVibrationSnapshot.resolveDirectVibratorRoute(
                    sdkInt = snapshot.sdkInt,
                    hasVibrator = true,
                )
                performDirectRoute(fallbackRoute, postBackground)
                return
            }
            // Do not capture any View reference across threads; resolve lazily on the main thread.
            runOnMain {
                val imeView = imeWindowViewProvider()?.takeIf { it.isAttachedToWindow }
                if (imeView != null && performImeHaptic(imeView)) {
                    return@runOnMain
                }
                val fallbackRoute = SystemKeyVibrationSnapshot.resolveDirectVibratorRoute(
                    sdkInt = snapshot.sdkInt,
                    hasVibrator = true,
                )
                performDirectRoute(fallbackRoute, postBackground)
            }
            return
        }

        val directRoute = SystemKeyVibrationSnapshot.resolveDirectVibratorRoute(
            sdkInt = snapshot.sdkInt,
            hasVibrator = true,
        )
        performDirectRoute(directRoute, postBackground)
    }

    private fun executeDirectRoute(
        route: KeyVibrationRoute,
        postBackground: (() -> Unit) -> Unit,
    ) {
        when (route) {
            KeyVibrationRoute.SKIP,
            KeyVibrationRoute.IME_WINDOW_HAPTIC_FEEDBACK -> Unit

            KeyVibrationRoute.VIBRATOR_MANAGER_TOUCH -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = vibratorManager ?: return
                    postBackground {
                        Api31Payloads.vibrateTouch(vm)
                    }
                }
            }

            KeyVibrationRoute.VIBRATOR_EFFECT_SONIFICATION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val v = legacyVibrator ?: return
                    val attrs = sonificationAudioAttributes
                    postBackground {
                        Api26Payloads.vibrateSonification(v, attrs)
                    }
                }
            }

            KeyVibrationRoute.VIBRATOR_LEGACY_DURATION_SONIFICATION -> {
                val v = legacyVibrator ?: return
                val attrs = sonificationAudioAttributes
                postBackground {
                    @Suppress("DEPRECATION")
                    v.vibrate(LEGACY_DURATION_MS, attrs)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31Payloads {
        val tickCombinedVibration: CombinedVibration = CombinedVibration.createParallel(
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        )
        val touchVibrationAttributes: VibrationAttributes = VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_TOUCH)
            .build()

        fun vibrateTouch(vm: VibratorManager) {
            vm.vibrate(tickCombinedVibration, touchVibrationAttributes)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26Payloads {
        val shortOneShotEffect: VibrationEffect = VibrationEffect.createOneShot(
            LEGACY_DURATION_MS,
            VibrationEffect.DEFAULT_AMPLITUDE,
        )

        fun vibrateSonification(vibrator: Vibrator, audioAttributes: AudioAttributes) {
            @Suppress("DEPRECATION")
            vibrator.vibrate(shortOneShotEffect, audioAttributes)
        }
    }

    companion object {
        internal const val SNAPSHOT_CACHE_TTL_MS = 2_000L
        private const val LEGACY_DURATION_MS = 2L

        internal const val SETTING_VIBRATE_ON = "vibrate_on"
        @Suppress("DEPRECATION")
        internal const val SETTING_HAPTIC_FEEDBACK_ENABLED = Settings.System.HAPTIC_FEEDBACK_ENABLED
        internal const val SETTING_HAPTIC_FEEDBACK_INTENSITY = "haptic_feedback_intensity"
        internal const val SETTING_KEYBOARD_VIBRATION_ENABLED = "keyboard_vibration_enabled"

        fun performKeyboardTapOnImeWindowView(view: View): Boolean {
            return runCatching {
                view.performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                )
            }.getOrDefault(false)
        }

        fun inspectSystemSnapshot(
            context: Context,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): SystemKeyVibrationSnapshot {
            val appCtx = context.applicationContext ?: context
            val hasVibrator = runCatching {
                if (sdkInt >= Build.VERSION_CODES.S) {
                    (appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                        ?.defaultVibrator
                        ?.hasVibrator() == true
                } else {
                    @Suppress("DEPRECATION")
                    (appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
                        ?.hasVibrator() == true
                }
            }.getOrDefault(false)

            val isBatterySaverEnabled = runCatching {
                (appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
            }.getOrDefault(false)

            val resolver = appCtx.contentResolver
            val vibrateOn = readSystemIntSetting(resolver, SETTING_VIBRATE_ON, defaultValue = 1)
            val hapticEnabled = readSystemIntSetting(
                resolver,
                SETTING_HAPTIC_FEEDBACK_ENABLED,
                defaultValue = 1,
            )
            val hapticIntensity = readSystemIntSetting(
                resolver,
                SETTING_HAPTIC_FEEDBACK_INTENSITY,
                defaultValue = -1,
            )
            val keyboardVibrationEnabled = readSystemIntSetting(
                resolver,
                SETTING_KEYBOARD_VIBRATION_ENABLED,
                defaultValue = -1,
            )

            return SystemKeyVibrationSnapshot(
                sdkInt = sdkInt,
                hasVibrator = hasVibrator,
                isBatterySaverEnabled = isBatterySaverEnabled,
                vibrateOnSetting = vibrateOn,
                hapticFeedbackEnabledSetting = hapticEnabled,
                hapticFeedbackIntensitySetting = hapticIntensity,
                keyboardVibrationEnabledSetting = keyboardVibrationEnabled,
            )
        }

        private fun readSystemIntSetting(
            resolver: android.content.ContentResolver?,
            key: String,
            defaultValue: Int,
        ): Int {
            if (resolver == null) return defaultValue
            return runCatching {
                Settings.System.getInt(resolver, key, defaultValue)
            }.getOrDefault(defaultValue)
        }
    }
}
