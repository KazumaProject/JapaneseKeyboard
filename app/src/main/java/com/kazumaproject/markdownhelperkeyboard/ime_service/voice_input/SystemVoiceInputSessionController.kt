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
    val activeLanguage: String = VoiceInputLanguage.DEFAULT_TAG,
    val quickLanguages: List<String> = VoiceInputLanguage.DEFAULT_QUICK_TAGS,
    val showLanguageSelector: Boolean = true,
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
    private val recreateRecognizer: () -> Unit = {},
    private val releaseRecognizer: () -> Unit = {},
    private val isInputViewActive: () -> Boolean,
    private val canAutoRestart: () -> Boolean,
    private val onStateChanged: (SystemVoiceUiState) -> Unit,
    private val onPartialText: (text: String) -> Unit,
    private val onCommitDirectSeparatorForPartial: (separator: String) -> Boolean = { false },
    private val onCommitPendingSegment: (expectedText: String, separator: String) -> Unit,
    private val onSegmentFinalized: (primaryText: String, allMatches: List<String>, language: String, settings: VoiceInputSettings) -> Boolean,
    private val onErrorMessage: (errorCode: Int) -> Unit,
    private val onListeningFlagChanged: (Boolean) -> Unit,
    private val onUtteranceBoundaryEnded: () -> Unit = {},
    private val diagnostics: VoiceSessionDiagnosticsLogger = VoiceSessionDiagnosticsLogger(
        clockMsProvider = clockMsProvider,
        sink = {},
    ),
    private val environmentInfoProvider: () -> VoiceRecognitionEnvironmentInfo? = { null },
) {
    companion object {
        const val MAX_VOICE_RESULTS = 8
        const val SEGMENT_MINIMUM_LENGTH_MS = 300_000
        const val SEGMENT_COMPLETE_SILENCE_MS = 10_000
        const val SEGMENT_POSSIBLY_COMPLETE_SILENCE_MS = 5_000
        const val RESTART_AFTER_RESULT_DELAY_MS = 150L
        const val BUSY_RETRY_DELAY_MS = 600L
        const val SERVER_DISCONNECT_RETRY_DELAY_MS = 500L
        const val LANGUAGE_SWITCH_RESTART_DELAY_MS = 250L
        const val POST_CANCEL_COOLDOWN_MS = 250L
        const val STOP_TIMEOUT_MS = 2_000L
        const val MAX_IDLE_SILENCE_ERROR_RETRIES = 2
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
                // GoogleTTSRecognitionService reads time extras with Intent.getIntExtra() and
                // caps EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS at 10s, whereas
                // EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS (Int) holds a single segmented session
                // for up to 5 minutes while still delivering each utterance promptly via onSegmentResults.
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                    SEGMENT_MINIMUM_LENGTH_MS,
                )
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                )
            }
        }

        internal fun normalizeSegmentRawText(raw: String, hasPreviousSegment: Boolean): String =
            if (hasPreviousSegment) raw.trimStart(' ') else raw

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
    private var hasObservedSegmentedCallback: Boolean = false
    private var pendingFinalizedSegment: String? = null
    private var lastDirectCommittedSegment: String? = null
    private var inFlightPartialActive: Boolean = false
    private var suppressCurrentInFlightUtterance: Boolean = false
    private var consecutiveSilenceRetries: Int = 0
    private var consecutiveNetworkErrors: Int = 0
    private var consecutiveBusyErrors: Int = 0
    private var consecutiveServerDisconnects: Int = 0
    private var lastActivityMs: Long = 0L
    private var cancelScheduledRestart: (() -> Unit)? = null
    private var cancelStopTimeout: (() -> Unit)? = null
    private var attemptSequence: Long = 0L
    private var currentAttemptId: Long = 0L
    private var lastRecognizerTeardownMs: Long = -1L
    private var recognizerReleased: Boolean = false
    private var lastPartialRawHash: Int? = null
    private var lastPartialRawLen: Int = -1
    private var lastPartialTransformed: String? = null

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
        hasObservedSegmentedCallback = false
        pendingFinalizedSegment = null
        lastDirectCommittedSegment = null
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        onUtteranceBoundaryEnded()
        resetRetryCounters()
        lastPartialRawHash = null
        lastPartialRawLen = -1
        lastPartialTransformed = null
        val nowMs = clockMsProvider()
        lastActivityMs = nowMs
        val token = ++sessionId
        val attempt = ++attemptSequence
        currentAttemptId = attempt
        val sdkInt = sdkIntProvider()
        val intent = buildRecognitionIntent(language, settings, sdkInt)
        val env = environmentInfoProvider()
        diagnostics.markSessionStarted(nowMs)
        diagnostics.log(
            event = "sessionStart",
            sessionId = token,
            attemptId = attempt,
            latestAttemptId = currentAttemptId,
            details = mapOf(
                "continuous" to settings.continuousListening,
                "lang" to language,
                "sdk" to sdkInt,
                "defaultService" to env?.defaultService,
                "services" to env?.availableServices?.joinToString(","),
                "onDeviceAvail" to env?.onDeviceAvailable,
                "intentSegmented" to (intent.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION) ?: "none"),
                "intentMinLengthMs" to intent.getIntExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                    -1,
                ),
            ),
        )
        val cooldownMs = remainingTeardownCooldownMs(nowMs)
        if (cooldownMs > 0L) {
            updateState(
                SystemVoiceUiState(
                    phase = SystemVoiceInputPhase.PREPARING,
                    rmsNormalized = 0f,
                    continuous = settings.continuousListening,
                    uiStyle = settings.uiStyle,
                    activeLanguage = language,
                ),
            )
            onListeningFlagChanged(true)
            scheduleRestart(
                token = token,
                delayMs = cooldownMs,
                language = language,
                settings = settings,
                trigger = "postCancelCooldown",
            )
            return true
        }
        return try {
            updateState(
                SystemVoiceUiState(
                    phase = SystemVoiceInputPhase.PREPARING,
                    rmsNormalized = 0f,
                    continuous = settings.continuousListening,
                    uiStyle = settings.uiStyle,
                    activeLanguage = language,
                ),
            )
            onListeningFlagChanged(true)
            diagnostics.markStartListening(clockMsProvider())
            diagnostics.log(
                event = "startListening",
                sessionId = token,
                attemptId = attempt,
                latestAttemptId = currentAttemptId,
                details = mapOf("reason" to "initial"),
            )
            recognizerReleased = false
            startRecognizerListening(intent, createListener(token, attemptId = attempt))
            true
        } catch (e: SecurityException) {
            diagnostics.log(
                event = "startListeningError",
                sessionId = token,
                attemptId = attempt,
                latestAttemptId = currentAttemptId,
                details = mapOf("exception" to e.javaClass.simpleName),
            )
            releaseRecognizerOnce()
            transitionToIdle()
            onErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            false
        } catch (e: Exception) {
            diagnostics.log(
                event = "startListeningError",
                sessionId = token,
                attemptId = attempt,
                latestAttemptId = currentAttemptId,
                details = mapOf("exception" to e.javaClass.simpleName),
            )
            releaseRecognizerOnce()
            transitionToIdle()
            onErrorMessage(SpeechRecognizer.ERROR_CLIENT)
            false
        }
    }

    fun restartForLanguageChange(
        language: String,
        settings: VoiceInputSettings,
        delayMs: Long = LANGUAGE_SWITCH_RESTART_DELAY_MS,
    ): Boolean {
        val prevSid = sessionId
        val prevLang = activeLanguage
        val prevPhase = uiState.phase
        diagnostics.log(
            event = "languageSwitchRestart",
            sessionId = prevSid,
            attemptId = currentAttemptId,
            latestAttemptId = currentAttemptId,
            details = mapOf(
                "fromLang" to prevLang,
                "toLang" to language,
                "phase" to prevPhase,
                "delayMs" to delayMs,
            ),
        )
        clearTimers()
        sessionId += 1L
        invalidateCurrentAttempt()
        teardownRecognizer()
        activeLanguage = language
        activeSettings = settings
        userRequestedStop = false
        hasReceivedAnySegmentInSession = false
        hasObservedSegmentedCallback = false
        pendingFinalizedSegment = null
        lastDirectCommittedSegment = null
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        onUtteranceBoundaryEnded()
        resetRetryCounters()
        lastPartialRawHash = null
        lastPartialRawLen = -1
        lastPartialTransformed = null
        val nowMs = clockMsProvider()
        lastActivityMs = nowMs
        diagnostics.markSessionStarted(nowMs)
        val token = ++sessionId
        updateState(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.PREPARING,
                rmsNormalized = 0f,
                continuous = settings.continuousListening,
                uiStyle = settings.uiStyle,
                activeLanguage = language,
            ),
        )
        onListeningFlagChanged(true)
        scheduleRestart(
            token = token,
            delayMs = delayMs.coerceAtLeast(0L),
            language = language,
            settings = settings,
            trigger = "languageSwitch",
        )
        return true
    }

    fun stop() {
        if (!isActive) return
        val hasPendingRestart = cancelScheduledRestart != null
        diagnostics.log(
            event = "stop",
            sessionId = sessionId,
            attemptId = currentAttemptId,
            latestAttemptId = currentAttemptId,
            details = mapOf(
                "phase" to uiState.phase,
                "pendingRestart" to hasPendingRestart,
            ),
        )
        userRequestedStop = true
        clearTimers()
        when (uiState.phase) {
            SystemVoiceInputPhase.PREPARING,
            SystemVoiceInputPhase.SEGMENT_PAUSED,
            SystemVoiceInputPhase.STOPPING,
            -> {
                sessionId += 1L
                invalidateCurrentAttempt()
                teardownRecognizer()
                // Keep pendingFinalizedSegment in editor so user can pick candidates
                pendingFinalizedSegment = null
                lastDirectCommittedSegment = null
                transitionToIdle()
            }

            SystemVoiceInputPhase.LISTENING -> {
                if (hasPendingRestart || currentAttemptId < 0L) {
                    sessionId += 1L
                    invalidateCurrentAttempt()
                    teardownRecognizer()
                    pendingFinalizedSegment = null
                    lastDirectCommittedSegment = null
                    transitionToIdle()
                } else {
                    val token = sessionId
                    updateState(uiState.copy(phase = SystemVoiceInputPhase.STOPPING, rmsNormalized = 0f))
                    runCatching { stopRecognizerListening() }
                    cancelStopTimeout = scheduleDelayed(STOP_TIMEOUT_MS) {
                        if (sessionId == token && uiState.phase == SystemVoiceInputPhase.STOPPING) {
                            diagnostics.log(
                                event = "stopTimeout",
                                sessionId = token,
                                attemptId = currentAttemptId,
                                latestAttemptId = currentAttemptId,
                            )
                            sessionId += 1L
                            invalidateCurrentAttempt()
                            teardownRecognizer()
                            pendingFinalizedSegment = null
                            lastDirectCommittedSegment = null
                            transitionToIdle()
                        }
                    }
                }
            }

            SystemVoiceInputPhase.IDLE -> Unit
        }
    }

    fun cancel() {
        cancel(reason = "unspecified")
    }

    fun cancel(reason: String) {
        val wasActive = isActive
        val prevSid = sessionId
        if (wasActive || prevSid > 0L) {
            diagnostics.log(
                event = "cancel",
                sessionId = prevSid,
                attemptId = currentAttemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "wasActive" to wasActive,
                    "phase" to uiState.phase,
                    "reason" to reason,
                ),
            )
        }
        sessionId += 1L
        userRequestedStop = true
        pendingFinalizedSegment = null
        lastDirectCommittedSegment = null
        inFlightPartialActive = false
        suppressCurrentInFlightUtterance = false
        clearTimers()
        transitionToIdle()
        if (wasActive) {
            teardownRecognizer()
        }
    }

    fun notifyEditorMutatedByUser() {
        pendingFinalizedSegment = null
        lastDirectCommittedSegment = null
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
        attemptId: Long = 0L,
    ): RecognitionListener = object : RecognitionListener {
        private fun isStale(requireListening: Boolean = false): Boolean =
            token != readSessionId() ||
                (attemptId > 0L && attemptId != currentAttemptId) ||
                (token > 0L && (!isInputViewActive() || (requireListening && !readListeningFlag())))

        override fun onReadyForSpeech(params: Bundle?) {
            val stale = isStale(requireListening = true)
            diagnostics.log(
                event = "onReadyForSpeech",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "phase" to uiState.phase,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(),
                ),
            )
            if (stale || uiState.phase == SystemVoiceInputPhase.STOPPING) return
            // Do not reset consecutiveServerDisconnects / consecutiveNetworkErrors /
            // consecutiveBusyErrors here: recognizers can invoke onReadyForSpeech on every retry
            // immediately before failing again without producing any recognition result.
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
                    activeLanguage = readLanguage(),
                ),
            )
        }

        override fun onBeginningOfSpeech() {
            val stale = isStale(requireListening = true)
            diagnostics.log(
                event = "onBeginningOfSpeech",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "phase" to uiState.phase,
                    "retryCountBefore" to consecutiveSilenceRetries,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(),
                ),
            )
            if (stale) return
            // Do not reset consecutiveSilenceRetries or lastActivityMs here; ambient noise or
            // earcons can fire onBeginningOfSpeech without producing any recognized text.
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
            val stale = isStale()
            diagnostics.log(
                event = "onEndOfSpeech",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "phase" to uiState.phase,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(),
                ),
            )
            if (stale) return
            if (uiState.phase == SystemVoiceInputPhase.LISTENING) {
                updateState(uiState.copy(rmsNormalized = 0f))
            }
        }

        override fun onError(error: Int) {
            val stale = isStale()
            val nowMs = clockMsProvider()
            val elapsedSinceActivity = (nowMs - lastActivityMs).coerceAtLeast(0L)
            diagnostics.log(
                event = "onError",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "code" to error,
                    "name" to VoiceInputDiagnostics.errorCodeName(error),
                    "phase" to uiState.phase,
                    "retryCount" to consecutiveSilenceRetries,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(nowMs),
                    "sinceActivityMs" to elapsedSinceActivity,
                    "sinceResultMs" to diagnostics.elapsedSinceLastResultMs(nowMs),
                ),
            )
            if (stale) return
            clearTimers()
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            lastPartialRawHash = null
            lastPartialRawLen = -1
            lastPartialTransformed = null
            onUtteranceBoundaryEnded()
            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING) {
                if (error != SpeechRecognizer.ERROR_NO_MATCH &&
                    error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                ) {
                    releaseRecognizerOnce()
                }
                pendingFinalizedSegment = null
                transitionToIdle()
                return
            }
            val settings = readSettings()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                -> {
                    if (settings.continuousListening && canAutoRestart()) {
                        val elapsed = clockMsProvider() - lastActivityMs
                        val retryBudget = if (hasReceivedAnySegmentInSession || hasObservedSegmentedCallback) {
                            MAX_CONSECUTIVE_SILENCE_RETRIES
                        } else {
                            MAX_IDLE_SILENCE_ERROR_RETRIES
                        }
                        if (consecutiveSilenceRetries < retryBudget &&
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
                            scheduleRestart(
                                token = token,
                                delayMs = delayMs,
                                language = readLanguage(),
                                settings = settings,
                                trigger = VoiceInputDiagnostics.errorCodeName(error),
                            )
                            return
                        }
                    }
                    pendingFinalizedSegment = null
                    transitionToIdle()
                    return
                }

                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    consecutiveBusyErrors += 1
                    if (canAutoRestart() && consecutiveBusyErrors == 1) {
                        // Invalidate current attempt before teardown so any synchronous/asynchronous
                        // ERROR_CLIENT emitted by cancel() cannot wipe the scheduled backoff retry.
                        invalidateCurrentAttempt()
                        teardownRecognizer()
                        val pausedPhase = if (hasReceivedAnySegmentInSession) {
                            SystemVoiceInputPhase.SEGMENT_PAUSED
                        } else {
                            SystemVoiceInputPhase.PREPARING
                        }
                        updateState(uiState.copy(phase = pausedPhase, rmsNormalized = 0f))
                        scheduleRestart(
                            token = token,
                            delayMs = BUSY_RETRY_DELAY_MS,
                            language = readLanguage(),
                            settings = settings,
                            trigger = VoiceInputDiagnostics.errorCodeName(error),
                        )
                        return
                    }
                }

                SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> {
                    consecutiveServerDisconnects += 1
                    if (settings.continuousListening && canAutoRestart() && consecutiveServerDisconnects == 1) {
                        invalidateCurrentAttempt()
                        runCatching { recreateRecognizer() }
                        if (canAutoRestart()) {
                            val pausedPhase = if (hasReceivedAnySegmentInSession) {
                                SystemVoiceInputPhase.SEGMENT_PAUSED
                            } else {
                                SystemVoiceInputPhase.LISTENING
                            }
                            updateState(uiState.copy(phase = pausedPhase, rmsNormalized = 0f))
                            scheduleRestart(
                                token = token,
                                delayMs = SERVER_DISCONNECT_RETRY_DELAY_MS,
                                language = readLanguage(),
                                settings = settings,
                                trigger = VoiceInputDiagnostics.errorCodeName(error),
                            )
                            return
                        }
                    }
                }

                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                -> {
                    consecutiveNetworkErrors += 1
                    if (settings.continuousListening && canAutoRestart() && consecutiveNetworkErrors == 1) {
                        val pausedPhase = if (hasReceivedAnySegmentInSession) {
                            SystemVoiceInputPhase.SEGMENT_PAUSED
                        } else {
                            SystemVoiceInputPhase.LISTENING
                        }
                        updateState(uiState.copy(phase = pausedPhase, rmsNormalized = 0f))
                        scheduleRestart(
                            token = token,
                            delayMs = 500L,
                            language = readLanguage(),
                            settings = settings,
                            trigger = VoiceInputDiagnostics.errorCodeName(error),
                        )
                        return
                    }
                }

                SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                -> {
                    // Never auto-restart on throttling, permission denial, or unsupported language.
                }
            }
            when (error) {
                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_SERVER,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
                SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
                -> {
                    releaseRecognizerOnce()
                }
            }
            pendingFinalizedSegment = null
            transitionToIdle()
            onErrorMessage(error)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val stale = isStale(requireListening = true) || uiState.phase == SystemVoiceInputPhase.STOPPING
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val raw = matches?.firstOrNull()
            val rawLen = raw?.length ?: 0
            val rawHash = raw?.hashCode()
            val changed = rawLen > 0 && (rawHash != lastPartialRawHash || rawLen != lastPartialRawLen)
            diagnostics.log(
                event = "onPartialResults",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "len" to rawLen,
                    "changed" to changed,
                    "suppressed" to suppressCurrentInFlightUtterance,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(),
                ),
            )
            if (stale) return
            if (raw.isNullOrBlank()) return
            lastPartialRawHash = rawHash
            lastPartialRawLen = rawLen
            if (suppressCurrentInFlightUtterance) {
                return
            }
            val language = readLanguage()
            val settings = readSettings()
            val normalized = normalizeSegmentRawText(raw, hasReceivedAnySegmentInSession)
            if (normalized.isBlank()) return
            val transformed = settings.transform(normalized, language)
            if (transformed.isEmpty()) return
            if (transformed != lastPartialTransformed) {
                lastPartialTransformed = transformed
                val nowMs = clockMsProvider()
                lastActivityMs = nowMs
                diagnostics.markResultReceived(nowMs)
                resetRetryCounters()
            }
            commitPendingSegmentIfPresent(language, settings)
            val directSeparator = pendingDirectSeparator(
                previousSegment = lastDirectCommittedSegment,
                nextSegment = transformed,
                language = language,
                settings = settings,
            )
            if (directSeparator.isNotEmpty() && onCommitDirectSeparatorForPartial(directSeparator)) {
                lastDirectCommittedSegment = null
            }
            inFlightPartialActive = true
            if (uiState.phase == SystemVoiceInputPhase.SEGMENT_PAUSED) {
                updateState(uiState.copy(phase = SystemVoiceInputPhase.LISTENING))
            }
            onPartialText(transformed)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            val stale = isStale()
            val rawMatches = segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val rawCount = rawMatches?.size ?: 0
            val rawPrimaryLen = rawMatches?.firstOrNull()?.length ?: 0
            diagnostics.log(
                event = "onSegmentResults",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "count" to rawCount,
                    "primaryLen" to rawPrimaryLen,
                    "suppressed" to suppressCurrentInFlightUtterance,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(),
                ),
            )
            if (stale) return
            hasObservedSegmentedCallback = true
            val wasSuppressed = suppressCurrentInFlightUtterance
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            lastPartialRawHash = null
            lastPartialRawLen = -1
            lastPartialTransformed = null
            val language = readLanguage()
            val settings = readSettings()
            val transformedMatches = extractTransformedMatches(
                bundle = segmentResults,
                language = language,
                settings = settings,
                trimLeadingSegmentSpace = hasReceivedAnySegmentInSession,
            )
            if (transformedMatches.isEmpty()) {
                onUtteranceBoundaryEnded()
                if (!userRequestedStop && uiState.phase != SystemVoiceInputPhase.STOPPING) {
                    val idlePhase = if (hasReceivedAnySegmentInSession) {
                        SystemVoiceInputPhase.SEGMENT_PAUSED
                    } else {
                        SystemVoiceInputPhase.LISTENING
                    }
                    updateState(uiState.copy(phase = idlePhase, rmsNormalized = 0f))
                }
                return
            }
            val nowMs = clockMsProvider()
            lastActivityMs = nowMs
            diagnostics.markResultReceived(nowMs)
            resetRetryCounters()
            hasReceivedAnySegmentInSession = true
            if (!wasSuppressed) {
                commitPendingSegmentIfPresent(language, settings)
                val primary = transformedMatches.first()
                val directSeparator = pendingDirectSeparator(
                    previousSegment = lastDirectCommittedSegment,
                    nextSegment = primary,
                    language = language,
                    settings = settings,
                )
                if (directSeparator.isNotEmpty()) {
                    onCommitPendingSegment("", directSeparator)
                }
                val keptAsComposing = onSegmentFinalized(primary, transformedMatches, language, settings)
                pendingFinalizedSegment = if (keptAsComposing) primary else null
                lastDirectCommittedSegment = if (keptAsComposing) null else primary
            } else {
                pendingFinalizedSegment = null
                lastDirectCommittedSegment = null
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
            val stale = isStale()
            val nowMs = clockMsProvider()
            diagnostics.log(
                event = "onEndOfSegmentedSession",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "retryCount" to consecutiveSilenceRetries,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(nowMs),
                    "sinceActivityMs" to (nowMs - lastActivityMs).coerceAtLeast(0L),
                    "sinceResultMs" to diagnostics.elapsedSinceLastResultMs(nowMs),
                ),
            )
            if (stale) return
            hasObservedSegmentedCallback = true
            clearTimers()
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            lastPartialRawHash = null
            lastPartialRawLen = -1
            lastPartialTransformed = null
            onUtteranceBoundaryEnded()
            val settings = readSettings()
            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING ||
                !settings.continuousListening || !canAutoRestart()
            ) {
                releaseRecognizerOnce()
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
                scheduleRestart(
                    token = token,
                    delayMs = RESTART_AFTER_RESULT_DELAY_MS,
                    language = readLanguage(),
                    settings = settings,
                    trigger = "onEndOfSegmentedSession",
                )
            } else {
                pendingFinalizedSegment = null
                transitionToIdle()
            }
        }

        override fun onResults(results: Bundle?) {
            val stale = isStale()
            val nowMs = clockMsProvider()
            val rawMatches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val rawCount = rawMatches?.size ?: 0
            val rawPrimaryLen = rawMatches?.firstOrNull()?.length ?: 0
            diagnostics.log(
                event = "onResults",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf(
                    "stale" to stale,
                    "count" to rawCount,
                    "primaryLen" to rawPrimaryLen,
                    "retryCount" to consecutiveSilenceRetries,
                    "sinceStartMs" to diagnostics.elapsedSinceStartListeningMs(nowMs),
                    "sinceActivityMs" to (nowMs - lastActivityMs).coerceAtLeast(0L),
                    "sinceResultMs" to diagnostics.elapsedSinceLastResultMs(nowMs),
                ),
            )
            if (stale) return
            clearTimers()
            val wasSuppressed = suppressCurrentInFlightUtterance
            inFlightPartialActive = false
            suppressCurrentInFlightUtterance = false
            lastPartialRawHash = null
            lastPartialRawLen = -1
            lastPartialTransformed = null
            val language = readLanguage()
            val settings = readSettings()
            val transformedMatches = extractTransformedMatches(
                bundle = results,
                language = language,
                settings = settings,
                trimLeadingSegmentSpace = hasReceivedAnySegmentInSession,
            )
            if (transformedMatches.isNotEmpty()) {
                val resultNowMs = clockMsProvider()
                lastActivityMs = resultNowMs
                diagnostics.markResultReceived(resultNowMs)
                resetRetryCounters()
                hasReceivedAnySegmentInSession = true
                if (!wasSuppressed) {
                    commitPendingSegmentIfPresent(language, settings)
                    val primary = transformedMatches.first()
                    val directSeparator = pendingDirectSeparator(
                        previousSegment = lastDirectCommittedSegment,
                        nextSegment = primary,
                        language = language,
                        settings = settings,
                    )
                    if (directSeparator.isNotEmpty()) {
                        onCommitPendingSegment("", directSeparator)
                    }
                    val keptAsComposing = onSegmentFinalized(primary, transformedMatches, language, settings)
                    pendingFinalizedSegment = if (keptAsComposing) primary else null
                    lastDirectCommittedSegment = if (keptAsComposing) null else primary
                } else {
                    pendingFinalizedSegment = null
                    lastDirectCommittedSegment = null
                    onUtteranceBoundaryEnded()
                }
            } else {
                onUtteranceBoundaryEnded()
            }

            if (userRequestedStop || uiState.phase == SystemVoiceInputPhase.STOPPING ||
                !settings.continuousListening || !canAutoRestart()
            ) {
                releaseRecognizerOnce()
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
            scheduleRestart(
                token = token,
                delayMs = RESTART_AFTER_RESULT_DELAY_MS,
                language = language,
                settings = settings,
                trigger = if (transformedMatches.isEmpty()) "onResultsEmpty" else "onResults",
            )
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            diagnostics.log(
                event = "onEvent",
                sessionId = token,
                attemptId = attemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf("stale" to isStale(), "eventType" to eventType),
            )
        }
    }

    private fun extractTransformedMatches(
        bundle: Bundle?,
        language: String,
        settings: VoiceInputSettings,
        trimLeadingSegmentSpace: Boolean = false,
    ): List<String> {
        val rawMatches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return emptyList()
        val seen = LinkedHashSet<String>(rawMatches.size)
        for (raw in rawMatches) {
            if (raw.isNullOrBlank()) continue
            val normalized = normalizeSegmentRawText(raw, trimLeadingSegmentSpace)
            if (normalized.isBlank()) continue
            val transformed = settings.transform(normalized, language)
            if (transformed.isNotEmpty()) {
                seen.add(transformed)
            }
        }
        return seen.toList()
    }

    private fun resetRetryCounters() {
        consecutiveSilenceRetries = 0
        consecutiveNetworkErrors = 0
        consecutiveBusyErrors = 0
        consecutiveServerDisconnects = 0
    }

    private fun pendingDirectSeparator(
        previousSegment: String?,
        nextSegment: String,
        language: String,
        settings: VoiceInputSettings,
    ): String {
        if (previousSegment.isNullOrEmpty() || nextSegment.isEmpty()) return ""
        val separator = settings.segmentSeparator(language)
        if (separator.isEmpty()) return ""
        if (previousSegment.endsWith(separator) || nextSegment.startsWith(separator)) return ""
        if (separator == " " && (previousSegment.last().isWhitespace() || nextSegment.first().isWhitespace())) {
            return ""
        }
        return separator
    }

    private fun commitPendingSegmentIfPresent(language: String, settings: VoiceInputSettings) {
        val pending = pendingFinalizedSegment ?: return
        pendingFinalizedSegment = null
        if (pending.isEmpty()) return
        val separator = settings.segmentSeparator(language)
        onCommitPendingSegment(pending, separator)
    }

    private fun invalidateCurrentAttempt() {
        // Clear active attempt ID while waiting for restart so late callbacks from the
        // just-ended attempt (e.g. ERROR_CLIENT after cancel()) are rejected as stale.
        currentAttemptId = -1L
    }

    private fun scheduleRestart(
        token: Long,
        delayMs: Long,
        language: String,
        settings: VoiceInputSettings,
        trigger: String,
    ) {
        val nowMs = clockMsProvider()
        val fromAttempt = currentAttemptId
        invalidateCurrentAttempt()
        diagnostics.log(
            event = "scheduleRestart",
            sessionId = token,
            attemptId = fromAttempt,
            latestAttemptId = currentAttemptId,
            details = mapOf(
                "trigger" to trigger,
                "delayMs" to delayMs,
                "retryCount" to consecutiveSilenceRetries,
                "netErrs" to consecutiveNetworkErrors,
                "busyErrs" to consecutiveBusyErrors,
                "discErrs" to consecutiveServerDisconnects,
                "sinceActivityMs" to (nowMs - lastActivityMs).coerceAtLeast(0L),
            ),
        )
        cancelScheduledRestart?.invoke()
        cancelScheduledRestart = scheduleDelayed(delayMs) {
            cancelScheduledRestart = null
            if (token != sessionId || userRequestedStop || !isInputViewActive() || !canAutoRestart()) {
                diagnostics.log(
                    event = "restartSkipped",
                    sessionId = token,
                    attemptId = currentAttemptId,
                    latestAttemptId = currentAttemptId,
                    details = mapOf(
                        "trigger" to trigger,
                        "tokenMatch" to (token == sessionId),
                        "userStop" to userRequestedStop,
                        "viewActive" to isInputViewActive(),
                        "canRestart" to canAutoRestart(),
                    ),
                )
                if (token == sessionId && !userRequestedStop && isActive) {
                    pendingFinalizedSegment = null
                    transitionToIdle()
                }
                return@scheduleDelayed
            }
            val attempt = ++attemptSequence
            currentAttemptId = attempt
            val intent = buildRecognitionIntent(language, settings, sdkIntProvider())
            try {
                diagnostics.markStartListening(clockMsProvider())
                diagnostics.log(
                    event = "startListening",
                    sessionId = token,
                    attemptId = attempt,
                    latestAttemptId = currentAttemptId,
                    details = mapOf(
                        "reason" to "restart",
                        "trigger" to trigger,
                        "retryCount" to consecutiveSilenceRetries,
                    ),
                )
                recognizerReleased = false
                startRecognizerListening(intent, createListener(token, attemptId = attempt))
            } catch (e: Exception) {
                diagnostics.log(
                    event = "startListeningError",
                    sessionId = token,
                    attemptId = attempt,
                    latestAttemptId = currentAttemptId,
                    details = mapOf(
                        "reason" to "restart",
                        "exception" to e.javaClass.simpleName,
                    ),
                )
                releaseRecognizerOnce()
                pendingFinalizedSegment = null
                transitionToIdle()
                onErrorMessage(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun releaseRecognizerOnce() {
        if (recognizerReleased) return
        recognizerReleased = true
        runCatching { releaseRecognizer() }
        lastRecognizerTeardownMs = clockMsProvider()
    }

    private fun teardownRecognizer() {
        if (!recognizerReleased) {
            runCatching { cancelRecognizer() }
            releaseRecognizerOnce()
        }
    }

    private fun remainingTeardownCooldownMs(nowMs: Long): Long {
        if (lastRecognizerTeardownMs < 0L) return 0L
        val elapsed = (nowMs - lastRecognizerTeardownMs).coerceAtLeast(0L)
        return (POST_CANCEL_COOLDOWN_MS - elapsed).coerceAtLeast(0L)
    }

    private fun clearTimers() {
        cancelScheduledRestart?.invoke()
        cancelScheduledRestart = null
        cancelStopTimeout?.invoke()
        cancelStopTimeout = null
    }

    private fun transitionToIdle() {
        clearTimers()
        invalidateCurrentAttempt()
        lastDirectCommittedSegment = null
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
        val prevPhase = uiState.phase
        uiState = next
        if (prevPhase != next.phase) {
            diagnostics.log(
                event = "phaseChange",
                sessionId = sessionId,
                attemptId = currentAttemptId,
                latestAttemptId = currentAttemptId,
                details = mapOf("from" to prevPhase, "to" to next.phase),
            )
        }
        onStateChanged(next)
    }
}
