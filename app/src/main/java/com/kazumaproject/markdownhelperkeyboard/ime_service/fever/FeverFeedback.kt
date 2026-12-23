package com.kazumaproject.markdownhelperkeyboard.ime_service.fever

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi
import java.io.File

internal class FeverFeedback(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val audio: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val vibratorManager: VibratorManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)
        } else {
            null
        }
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            appContext.getSystemService(Vibrator::class.java)
        } else {
            null
        }
    private val hapticAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
    private val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ready = mutableSetOf<Int>()
    private val pendingFiles = mutableMapOf<Int, File>()
    private var released = false
    private val streams = ArrayList<Int>(2)
    private val handler = Handler(Looper.getMainLooper())
    private val accents = mutableListOf<Runnable>()
    private val tick: Int
    private val chime: Int
    private val jackpot: Int
    init {
        pool.setOnLoadCompleteListener { _, sample, status ->
            pendingFiles.remove(sample)?.delete()
            if (!released && status == 0) ready.add(sample)
        }
        fun load(sample: FeverSoundSample): Int {
            // SoundPool decodes files asynchronously. Keep only a private temporary WAV until
            // decoding completes, then retain the decoded sample in memory for this session.
            val file = try { File.createTempFile("fever-", ".wav", appContext.cacheDir) }
                catch (_: java.io.IOException) { return 0 }
            return try {
                file.outputStream().buffered().use(sample::writeWave)
                pool.load(file.path, 1).also { id ->
                    if (id == 0) file.delete() else pendingFiles[id] = file
                }
            } catch (_: java.io.IOException) { file.delete(); 0 }
        }
        tick = load(FeverSoundSample.TICK)
        chime = load(FeverSoundSample.CHIME)
        jackpot = load(FeverSoundSample.JACKPOT)
    }
    fun play(award: FeverAward, settings: FeverSettings, vibrationAllowed: Boolean) =
        playEvent(FeverEvent(10, award), settings, vibrationAllowed)

    fun playEvent(event: FeverEvent, settings: FeverSettings, vibrationAllowed: Boolean) {
        val volume = settings.volume.coerceIn(0, 100) / 100f
        fun sound(sample: Int, gain: Float, pitch: Float) {
            if (released || sample !in ready || audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
            if (streams.size >= 3) pool.stop(streams.removeAt(0))
            streams.add(pool.play(sample, volume * gain, volume * gain, 1, 0, pitch))
        }
        if (settings.sound && volume > 0) {
            val pitch = when (event.cue) {
                FeverCue.DELETE -> .8f
                FeverCue.CURSOR_LEFT, FeverCue.CURSOR_RIGHT, FeverCue.CURSOR_UP, FeverCue.CURSOR_DOWN -> 1.7f
                else -> 1f + (event.combo % 10) * .055f
            }
            sound(tick, .6f, pitch)
            if (event.award != null) {
                accents.forEach(handler::removeCallbacks); accents.clear()
                // Match the visual gather, release, and sparkle rather than playing one flat bell.
                listOf(160L, 460L).forEachIndexed { index, delay ->
                    val accent = Runnable { sound(if (index == 0 && event.award == FeverAward.JACKPOT) jackpot else chime,
                        if (index == 0) .9f else .38f, if (index == 0) 1f else 1.3f) }
                    accents.add(accent); handler.postDelayed(accent, delay)
                }
            }
        }
        if (settings.vibration && vibrationAllowed && audio != null && audio.ringerMode != AudioManager.RINGER_MODE_SILENT && hasHardwareVibrator()) {
            if (event.award != null) {
                vibrateAward()
            } else if (event.cue == null) {
                vibrateComboTap()
            }
        }
    }

    private fun hasHardwareVibrator(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vibratorManager?.defaultVibrator?.hasVibrator() == true
        } else {
            vibrator?.hasVibrator() == true
        }
    }

    private fun vibrateAward() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vibratorManager?.let(Api31Payloads::vibrateAward)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.let { Api26Payloads.vibrateAward(it, hapticAudioAttributes) }
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(AWARD_TIMINGS, -1, hapticAudioAttributes)
        }
    }

    private fun vibrateComboTap() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vibratorManager?.let(Api31Payloads::vibrateComboTap)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.let { Api26Payloads.vibrateComboTap(it, hapticAudioAttributes) }
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(COMBO_TAP_DURATION_MS, hapticAudioAttributes)
        }
    }

    fun stop() {
        accents.forEach(handler::removeCallbacks); accents.clear()
        streams.forEach(pool::stop); streams.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            vibratorManager?.cancel()
        } else {
            vibrator?.cancel()
        }
    }
    fun release() {
        released = true; stop(); pool.release(); ready.clear()
        pendingFiles.values.forEach(File::delete); pendingFiles.clear()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31Payloads {
        private val touchAttributes: VibrationAttributes = VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_TOUCH)
            .build()
        private val awardCombined: CombinedVibration = CombinedVibration.createParallel(
            VibrationEffect.createWaveform(AWARD_TIMINGS, AWARD_AMPLITUDES, -1)
        )
        private val comboTapCombined: CombinedVibration = CombinedVibration.createParallel(
            VibrationEffect.createOneShot(COMBO_TAP_DURATION_MS, COMBO_TAP_AMPLITUDE)
        )

        fun vibrateAward(vm: VibratorManager) {
            vm.vibrate(awardCombined, touchAttributes)
        }

        fun vibrateComboTap(vm: VibratorManager) {
            vm.vibrate(comboTapCombined, touchAttributes)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26Payloads {
        private val awardEffect: VibrationEffect =
            VibrationEffect.createWaveform(AWARD_TIMINGS, AWARD_AMPLITUDES, -1)
        private val comboTapEffect: VibrationEffect =
            VibrationEffect.createOneShot(COMBO_TAP_DURATION_MS, COMBO_TAP_AMPLITUDE)

        fun vibrateAward(vibrator: Vibrator, attrs: AudioAttributes) {
            @Suppress("DEPRECATION")
            vibrator.vibrate(awardEffect, attrs)
        }

        fun vibrateComboTap(vibrator: Vibrator, attrs: AudioAttributes) {
            @Suppress("DEPRECATION")
            vibrator.vibrate(comboTapEffect, attrs)
        }
    }

    companion object {
        private val AWARD_TIMINGS = longArrayOf(0, 8, 145, 22, 280, 12)
        private val AWARD_AMPLITUDES = intArrayOf(0, 70, 0, 180, 0, 100)
        private const val COMBO_TAP_DURATION_MS = 5L
        private const val COMBO_TAP_AMPLITUDE = 55
    }
}
