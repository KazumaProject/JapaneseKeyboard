package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import timber.log.Timber

data class VoiceRecognitionEnvironmentInfo(
    val sdkInt: Int,
    val defaultService: String,
    val availableServices: List<String>,
    val onDeviceAvailable: Boolean?,
)

object VoiceInputDiagnostics {
    const val TAG = "VoiceSessionDiag"

    fun resolveEnvironment(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): VoiceRecognitionEnvironmentInfo {
        val defaultService = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        }.getOrNull().orEmpty().ifBlank { "unset" }

        val availableServices = runCatching {
            val resolved = context.packageManager.queryIntentServices(
                Intent(RecognitionService.SERVICE_INTERFACE),
                0,
            )
            resolved.mapNotNull { info ->
                val serviceInfo = info.serviceInfo ?: return@mapNotNull null
                "${serviceInfo.packageName}/${serviceInfo.name}"
            }.distinct()
        }.getOrDefault(emptyList())

        val onDeviceAvailable = if (sdkInt >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrNull()
        } else {
            null
        }

        return VoiceRecognitionEnvironmentInfo(
            sdkInt = sdkInt,
            defaultService = defaultService,
            availableServices = availableServices,
            onDeviceAvailable = onDeviceAvailable,
        )
    }

    fun errorCodeName(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "ERROR_TOO_MANY_REQUESTS"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "ERROR_SERVER_DISCONNECTED"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "ERROR_LANGUAGE_NOT_SUPPORTED"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "ERROR_LANGUAGE_UNAVAILABLE"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "ERROR_CANNOT_CHECK_SUPPORT"
        SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> "ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "ERROR_UNKNOWN($errorCode)"
    }
}

/**
 * Privacy-safe diagnostic logger for Phase 0 voice input investigation.
 *
 * Intentionally never accepts or logs recognized text or raw audio data; only session/attempt IDs,
 * timestamps, durations, phases, counts, error codes, and recognizer service component names.
 */
class VoiceSessionDiagnosticsLogger(
    private val clockMsProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val maxBufferedEntries: Int = 200,
    private val sink: (String) -> Unit = { line -> Timber.tag(VoiceInputDiagnostics.TAG).i(line) },
) {
    private val buffer = ArrayDeque<String>()
    private var sessionStartMs: Long = 0L
    private var lastEventMs: Long = 0L
    private var lastStartListeningMs: Long = 0L
    private var lastResultMs: Long = 0L

    fun markSessionStarted(nowMs: Long = clockMsProvider()) {
        sessionStartMs = nowMs
        lastEventMs = nowMs
        lastStartListeningMs = 0L
        lastResultMs = 0L
    }

    fun markStartListening(nowMs: Long = clockMsProvider()) {
        lastStartListeningMs = nowMs
    }

    fun markResultReceived(nowMs: Long = clockMsProvider()) {
        lastResultMs = nowMs
    }

    fun elapsedSinceStartListeningMs(nowMs: Long = clockMsProvider()): Long =
        if (lastStartListeningMs > 0L) (nowMs - lastStartListeningMs).coerceAtLeast(0L) else -1L

    fun elapsedSinceLastResultMs(nowMs: Long = clockMsProvider()): Long =
        if (lastResultMs > 0L) (nowMs - lastResultMs).coerceAtLeast(0L) else -1L

    fun log(
        event: String,
        sessionId: Long = -1L,
        attemptId: Long = -1L,
        latestAttemptId: Long = -1L,
        details: Map<String, Any?> = emptyMap(),
    ) {
        val nowMs = clockMsProvider()
        val tMs = if (sessionStartMs > 0L) (nowMs - sessionStartMs).coerceAtLeast(0L) else 0L
        val dtMs = if (lastEventMs > 0L) (nowMs - lastEventMs).coerceAtLeast(0L) else 0L
        lastEventMs = nowMs

        val line = buildString {
            append("event=").append(event)
            append(" t=").append(tMs).append("ms")
            append(" dt=").append(dtMs).append("ms")
            if (sessionId >= 0L) append(" sid=").append(sessionId)
            if (attemptId >= 0L) append(" aid=").append(attemptId)
            if (latestAttemptId >= 0L && latestAttemptId != attemptId) {
                append(" latestAid=").append(latestAttemptId)
            }
            for ((k, v) in details) {
                if (v != null) {
                    append(' ').append(k).append('=').append(v)
                }
            }
        }
        if (maxBufferedEntries > 0) {
            while (buffer.size >= maxBufferedEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(line)
        }
        sink(line)
    }

    fun recentEvents(): List<String> = buffer.toList()
}
