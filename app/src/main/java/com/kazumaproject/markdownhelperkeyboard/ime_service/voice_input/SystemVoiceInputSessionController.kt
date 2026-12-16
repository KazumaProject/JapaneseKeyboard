package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

enum class SystemVoiceInputPhase {
    IDLE,
    PREPARING,
    LISTENING,
    SEGMENT_PAUSED,
    STOPPING,
}

data class SystemVoiceUiState(
    val phase: SystemVoiceInputPhase = SystemVoiceInputPhase.IDLE,
    val rmsNormalized: Float = 0f,
    val continuous: Boolean = false,
    val uiStyle: VoiceInputUiStyle = VoiceInputUiStyle.BAR,
) {
    val isActive: Boolean get() = phase != SystemVoiceInputPhase.IDLE
}

/**
 * Stateful controller for Android system [SpeechRecognizer] sessions.
 *
 * Supports:
 * - API 33+ [RecognizerIntent.EXTRA_SEGMENTED_SESSION] (`onSegmentResults` / `onEndOfSegmentedSession`)
 * - Graceful automatic restart fallback on API < 33 or recognizers that ignore segmented sessions
 * - Real-time smoothed RMS normalization from `onRmsChanged`
 * - Per-session generation guards so late callbacks from cancelled sessions are always ignored
 */
class SystemVoiceInputSessionController(
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val clockMsProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val scheduleDelayed: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val startRecognizerListening: (intent: Intent, listener: RecognitionListener) -> Unit,
    private val stopRecognizerListening: () -> Unit,
    private val cancelRecognizer: () -> Unit,
    private val isInputViewActive: () -> Boolean,
    private val canAutoRestart: () -> Boolean,
    private val onStateChanged: (SystemVoiceUiState) -> Unit,
    private val onPartialText: (text: String) -> Unit,
    private val onCommitPendingSegment: (expectedText: String, separator: String) -> Unit,
    private val onSegmentFinalized: (primaryText: String, allMatches: List<String>, language: String, settings: VoiceInputSettings) -> Boolean,
    private val onErrorMessage: (errorCode: Int) -> Unit,
    private val onListeningFlagChanged: (Boolean) -> Unit,
    private val onUtteranceBoundaryEnded: () -> Unit = {},
) {
    companion object {
        const val MAX_VOICE_RESULTS = 8
        const val SEGMENT_COMPLETE_SILENCE_MS = 15_000L
        const val SEGMENT_POSSIBLY_COMPLETE_SILENCE_MS = 5_000L
        const val RESTART_AFTER_RESULT_DELAY_MS = 150L
        const val STOP_TIMEOUT_MS = 2_000L
        const val MAX_CONSECUTIVE_SILENCE_RETRIES = 6
        const val MAX_SILENCE_WINDOW_MS = 60_000L
        private const val RMS_MIN_DB = -2f
        private const val RMS_SPAN_DB = 12f
        private const val RMS_ALPHA_RISE = 0.45f
        private const val RMS_ALPHA_FALL = 0.20f

        fun buildRecognitionIntent(
            language: String,
            settings: VoiceInputSettings,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (settings.readingCandidatesEnabled) {
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_VOICE_RESULTS)
            }
            if (settings.continuousListening && sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    SEGMENT_COMPLETE_SILENCE_MS,
                )
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    SEGMENT_POSSIBLY_COMPLETE_SILENCE_MS,
                )
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                )
            }
        }

        fun normalizeRms(rmsdB: Float): Float {
            if (!rmsdB.isFinite()) return 0f
            return ((rmsdB - RMS_MIN_DB) / RMS_SPAN_DB).coerceIn(0f, 1f)
        }
    }

    var uiState: SystemVoiceUiState = SystemVoiceUiState()
        private set

    var sessionId: Long = 0L
        internal set

    var activeLanguage: String = ""
        internal set

    var activeSettings: VoiceInputSettings = VoiceInputSettings()
        internal set

    private var userRequestedStop: Boolean = false
    private var hasReceivedAnySegmentInSession: Boolean = false
    private var pendingFinalizedSegment: String? = null
    private var inFlightPartialActive: Boolean = false
    private var suppressCurrentInFlightUtterance: Boolean = false
    private var consecutiveSilenceRetries: Int = 0
    private var consecutiveNetworkErrors: Int = 0
    private var lastActivityMs: Long = 0L
    private var cancelScheduledRestart: (() -> Unit)? = null
    private var cancelStopTimeout: (() -> Unit)? = null

    val isActive: Boolean
        get() = uiState.isActive

    fun start(language: String, settings: VoiceInputSettings): Boolean {
        if (isActive) {
            stop()
            return false
        }
        clearTimers()
        activeLanguage = language
        activeSettings = settings
        userRequestedStop = false
        hasReceivedAnySegmentInSession = false
        pendingFinalizedSegment = null
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        onUtteranceBoundaryEnded()
        consecutiveSilenceRetries = 0
        consecutiveNetworkErrors = 0
        lastActivityMs = clockMsProvider()
        val token = ++sessionId
        val intent = buildRecognitionIntent(language, settings, sdkIntProvider())
        return try {
            updateState(
                SystemVoiceUiState(
                    phase = SystemVoiceInputPhase.PREPARING,
                    rmsNormalized = 0f,
                    continuous = settings.continuousListening,
                    uiStyle = settings.uiStyle,
                ),
            )
            onListeningFlagChanged(true)
            startRecognizerListening(intent, createListener(token))
            true
        } catch (e: SecurityException) {
            transitionToIdle()
            onErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            false
        } catch (_: Exception) {
            transitionToIdle()
            onErrorMessage(SpeechRecognizer.ERROR_CLIENT)
            false
        }
    }

    fun stop() {
        if (!isActive) return
        userRequestedStop = true
        clearTimers()
        when (uiState.phase) {
            SystemVoiceInputPhase.PREPARING,
            SystemVoiceInputPhase.SEGMENT_PAUSED,
            SystemVoiceInputPhase.STOPPING,
            -> {
                sessionId += 1L
                runCatching { cancelRecognizer() }
                // Keep pendingFinalizedSegment in editor so user can pick candidates
                pendingFinalizedSegment = null
                transitionToIdle()
            }

            SystemVoiceInputPhase.LISTENING -> {
                val token = sessionId
                updateState(uiState.copy(phase = SystemVoiceInputPhase.STOPPING, rmsNormalized = 0f))
                runCatching { stopRecognizerListening() }
                cancelStopTimeout = scheduleDelayed(STOP_TIMEOUT_MS) {
                    if (sessionId == token && uiState.phase == SystemVoiceInputPhase.STOPPING) {
                        sessionId += 1L
                        runCatching { cancelRecognizer() }
                        pendingFinalizedSegment = null
                        transitionToIdle()
                    }
                }
            }

            SystemVoiceInputPhase.IDLE -> Unit
        }
    }

    fun cancel() {
        sessionId += 1L
        userRequestedStop = true
        pendingFinalizedSegment = null
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        clearTimers()
        val wasActive = isActive
        transitionToIdle()
        if (wasActive) {
            runCatching { cancelRecognizer() }
        }
    }

    fun notifyEditorMutatedByUser() {
        pendingFinalizedSegment = null
        if (inFlightPartialActive) {
            suppressCurrentInFlightUtterance = true
        }
    }

    fun createListener(
        token: Long,
        readSessionId: () -> Long = { sessionId },
        readListeningFlag: () -> Boolean = { isActive },
        readLanguage: () -> String = { activeLanguage },
        readSettings: () -> VoiceInputSettings = { activeSettings },
    ): RecognitionListener = object : RecognitionListener {
        private fun isStale(requireListening: Boolean = false): Boolean =
            token != readSessionId() ||
                (token > 0L && (!isInputViewActive() || (requireListening && !readListeningFlag())))

        override fun onReadyForSpeech(params: Bundle?) {
            if (isStale(requireListening = true)) return
            consecutiveNetworkErrors = 0
            val nextPhase = if (hasReceivedAnySegmentInSession) {
                SystemVoiceInputPhase.SEGMENT_PAUSED
            } else {
                SystemVoiceInputPhase.LISTENING
            }
            updateState(
                SystemVoiceUiState(
                    phase = nextPhase,
                    rmsNormalized = 0f,
                    continuous = readSettings().continuousListening,
                    uiStyle = readSettings().uiStyle,
                ),
            )
        }

        override fun onBeginningOfSpeech() {
            if (isStale(requireListening = true)) return
            lastActivityMs = clockMsProvider()
            consecutiveSilenceRetries = 0
            if (uiState.phase != SystemVoiceInputPhase.STOPPING) {
                updateState(uiState.copy(phase = SystemVoiceInputPhase.LISTENING))
            }
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (isStale(requireListening = true)) return
            if (uiState.phase == SystemVoiceInputPhase.STOPPING) return
            val target = normalizeRms(rmsdB)
            val prev = uiState.rmsNormalized
            val alpha = if (target > prev) RMS_ALPHA_RISE else RMS_ALPHA_FALL
            val smoothed = (prev + alpha * (target - prev)).coerceIn(0f, 1f)
            if (kotlin.math.abs(smoothed - prev) >= 0.01f) {
                updateState(uiState.copy(rmsNormalized = smoothed))
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (isStale()) return
            if (uiState.phase == SystemVoiceInputPhase.LISTENING) {
                updateState(uiState.copy(rmsNormalized = 0f))
            }
        }

        override fun onError(error: Int) {
            if (isStale()) return
            clearTimers()
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            onUtteranceBoundaryEnded()
            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING) {
                pendingFinalizedSegment = null
                transitionToIdle()
                return
            }
            val settings = readSettings()
            val recoverableSilence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && consecutiveSilenceRetries == 0)
            if (settings.continuousListening && canAutoRestart() && recoverableSilence) {
                val elapsed = clockMsProvider() - lastActivityMs
                if (consecutiveSilenceRetries < MAX_CONSECUTIVE_SILENCE_RETRIES &&
                    elapsed < MAX_SILENCE_WINDOW_MS
                ) {
                    consecutiveSilenceRetries += 1
                    val delayMs = (250L * consecutiveSilenceRetries).coerceAtMost(1_000L)
                    val pausedPhase = if (hasReceivedAnySegmentInSession) {
                        SystemVoiceInputPhase.SEGMENT_PAUSED
                    } else {
                        SystemVoiceInputPhase.LISTENING
                    }
                    updateState(uiState.copy(phase = pausedPhase, rmsNormalized = 0f))
                    scheduleRestart(token, delayMs, readLanguage(), settings)
                    return
                }
            }
            if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                consecutiveNetworkErrors += 1
                if (settings.continuousListening && canAutoRestart() && consecutiveNetworkErrors == 1) {
                    scheduleRestart(token, 500L, readLanguage(), settings)
                    return
                }
            }
            pendingFinalizedSegment = null
            transitionToIdle()
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                onErrorMessage(error)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (isStale(requireListening = true)) return
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val raw = matches?.firstOrNull() ?: return
            if (raw.isEmpty()) return
            lastActivityMs = clockMsProvider()
            consecutiveSilenceRetries = 0
            if (suppressCurrentInFlightUtterance) {
                return
            }
            val language = readLanguage()
            val settings = readSettings()
            val transformed = settings.transform(raw, language)
            if (transformed.isEmpty()) return
            commitPendingSegmentIfPresent(language, settings)
            inFlightPartialActive = true
            if (uiState.phase == SystemVoiceInputPhase.SEGMENT_PAUSED) {
                updateState(uiState.copy(phase = SystemVoiceInputPhase.LISTENING))
            }
            onPartialText(transformed)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (isStale()) return
            val wasSuppressed = suppressCurrentInFlightUtterance
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            val language = readLanguage()
            val settings = readSettings()
            val transformedMatches = extractTransformedMatches(segmentResults, language, settings)
            if (transformedMatches.isEmpty()) {
                onUtteranceBoundaryEnded()
                return
            }
            lastActivityMs = clockMsProvider()
            consecutiveSilenceRetries = 0
            hasReceivedAnySegmentInSession = true
            if (!wasSuppressed) {
                commitPendingSegmentIfPresent(language, settings)
                val primary = transformedMatches.first()
                val keptAsComposing = onSegmentFinalized(primary, transformedMatches, language, settings)
                pendingFinalizedSegment = if (keptAsComposing) primary else null
            } else {
                pendingFinalizedSegment = null
                onUtteranceBoundaryEnded()
            }
            if (!userRequestedStop && uiState.phase != SystemVoiceInputPhase.STOPPING) {
                updateState(
                    uiState.copy(
                        phase = SystemVoiceInputPhase.SEGMENT_PAUSED,
                        rmsNormalized = 0f,
                    ),
                )
            }
        }

        override fun onEndOfSegmentedSession() {
            if (isStale()) return
            clearTimers()
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            onUtteranceBoundaryEnded()
            val settings = readSettings()
            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING ||
                !settings.continuousListening || !canAutoRestart()
            ) {
                pendingFinalizedSegment = null
                transitionToIdle()
                return
            }
            val elapsed = clockMsProvider() - lastActivityMs
            if (consecutiveSilenceRetries < MAX_CONSECUTIVE_SILENCE_RETRIES &&
                elapsed < MAX_SILENCE_WINDOW_MS
            ) {
                consecutiveSilenceRetries += 1
                updateState(uiState.copy(phase = SystemVoiceInputPhase.SEGMENT_PAUSED, rmsNormalized = 0f))
                scheduleRestart(token, RESTART_AFTER_RESULT_DELAY_MS, readLanguage(), settings)
            } else {
                pendingFinalizedSegment = null
                transitionToIdle()
            }
        }

        override fun onResults(results: Bundle?) {
            if (isStale()) return
            clearTimers()
            val wasSuppressed = suppressCurrentInFlightUtterance
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            val language = readLanguage()
            val settings = readSettings()
            val transformedMatches = extractTransformedMatches(results, language, settings)
            if (transformedMatches.isNotEmpty()) {
                lastActivityMs = clockMsProvider()
                consecutiveSilenceRetries = 0
                hasReceivedAnySegmentInSession = true
                if (!wasSuppressed) {
                    commitPendingSegmentIfPresent(language, settings)
                    val primary = transformedMatches.first()
                    val keptAsComposing = onSegmentFinalized(primary, transformedMatches, language, settings)
                    pendingFinalizedSegment = if (keptAsComposing) primary else null
                } else {
                    pendingFinalizedSegment = null
                    onUtteranceBoundaryEnded()
                }
            } else {
                onUtteranceBoundaryEnded()
            }

            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING ||
                !settings.continuousListening || !canAutoRestart()
            ) {
                pendingFinalizedSegment = null
                transitionToIdle()
                return
            }

            if (transformedMatches.isEmpty()) {
                val elapsed = clockMsProvider() - lastActivityMs
                if (consecutiveSilenceRetries < MAX_CONSECUTIVE_SILENCE_RETRIES &&
                    elapsed < MAX_SILENCE_WINDOW_MS
                ) {
                    consecutiveSilenceRetries += 1
                } else {
                    pendingFinalizedSegment = null
                    transitionToIdle()
                    return
                }
            }

            // Fallback continuous listening when recognizer returned onResults instead of segmented session.
            updateState(
                uiState.copy(
                    phase = SystemVoiceInputPhase.SEGMENT_PAUSED,
                    rmsNormalized = 0f,
                ),
            )
            scheduleRestart(token, RESTART_AFTER_RESULT_DELAY_MS, language, settings)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun extractTransformedMatches(
        bundle: Bundle?,
        language: String,
        settings: VoiceInputSettings,
    ): List<String> {
        val rawMatches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return emptyList()
        val seen = LinkedHashSet<String>(rawMatches.size)
        for (raw in rawMatches) {
            if (raw.isNullOrBlank()) continue
            val transformed = settings.transform(raw, language)
            if (transformed.isNotEmpty()) {
                seen.add(transformed)
            }
        }
        return seen.toList()
    }

    private fun commitPendingSegmentIfPresent(language: String, settings: VoiceInputSettings) {
        val pending = pendingFinalizedSegment ?: return
        pendingFinalizedSegment = null
        if (pending.isEmpty()) return
        val separator = settings.segmentSeparator(language)
        onCommitPendingSegment(pending, separator)
    }

    private fun scheduleRestart(
        token: Long,
        delayMs: Long,
        language: String,
        settings: VoiceInputSettings,
    ) {
        cancelScheduledRestart?.invoke()
        cancelScheduledRestart = scheduleDelayed(delayMs) {
            cancelScheduledRestart = null
            if (token != sessionId || userRequestedStop || !isInputViewActive() || !canAutoRestart()) {
                return@scheduleDelayed
            }
            val intent = buildRecognitionIntent(language, settings, sdkIntProvider())
            try {
                startRecognizerListening(intent, createListener(token))
            } catch (_: Exception) {
                pendingFinalizedSegment = null
                transitionToIdle()
                onErrorMessage(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun clearTimers() {
        cancelScheduledRestart?.invoke()
        cancelScheduledRestart = null
        cancelStopTimeout?.invoke()
        cancelStopTimeout = null
    }

    private fun transitionToIdle() {
        clearTimers()
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        onUtteranceBoundaryEnded()
        onListeningFlagChanged(false)
        updateState(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.IDLE,
                rmsNormalized = 0f,
                continuous = false,
                uiStyle = activeSettings.uiStyle,
            ),
        )
    }

    private fun updateState(next: SystemVoiceUiState) {
        if (uiState == next) return
        uiState = next
        onStateChanged(next)
    }
}
