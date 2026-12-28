package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemVoiceInputSessionControllerTest {

    @Test
    fun buildRecognitionIntentSetsSegmentedSessionOnApi33AndOmitsOnApi32OrSingleShot() {
        val continuous = VoiceInputSettings(continuousListening = true, readingCandidatesEnabled = true)
        val intent33 = SystemVoiceInputSessionController.buildRecognitionIntent(
            language = "ja-JP",
            settings = continuous,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        assertEquals(
            RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
            intent33.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION),
        )
        assertEquals(
            SystemVoiceInputSessionController.SEGMENT_MINIMUM_LENGTH_MS,
            intent33.getIntExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, -1),
        )
        @Suppress("DEPRECATION")
        assertTrue(
            "EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS must be Int (Long causes ClassCastException in GoogleTTS)",
            intent33.extras?.get(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS) is Int,
        )
        assertFalse(
            "COMPLETE_SILENCE extra must not cap MINIMUM_LENGTH segmented session at 10s",
            intent33.hasExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS),
        )
        assertEquals(
            SystemVoiceInputSessionController.MAX_VOICE_RESULTS,
            intent33.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, -1),
        )

        val intent32 = SystemVoiceInputSessionController.buildRecognitionIntent(
            language = "ja-JP",
            settings = continuous,
            sdkInt = Build.VERSION_CODES.S_V2,
        )
        assertNull(intent32.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION))

        val singleShot = VoiceInputSettings(continuousListening = false, readingCandidatesEnabled = false)
        val intentSingle = SystemVoiceInputSessionController.buildRecognitionIntent(
            language = "ja-JP",
            settings = singleShot,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        assertNull(intentSingle.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION))
        assertEquals(-1, intentSingle.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, -1))
    }

    @Test
    fun segmentedSessionCommitsPreviousSegmentOnNextPartialAndPreservesLastSegmentOnStop() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val settings = VoiceInputSettings(
            enabled = true,
            replacement = VoiceInputSpaceReplacement.COMMA,
            continuousListening = true,
            readingCandidatesEnabled = true,
            uiStyle = VoiceInputUiStyle.BAR,
        )

        assertTrue(harness.controller.start("ja-JP", settings))
        assertEquals(SystemVoiceInputPhase.PREPARING, harness.controller.uiState.phase)
        val listener = harness.lastListener!!

        listener.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)

        listener.onRmsChanged(8f)
        assertTrue(harness.controller.uiState.rmsNormalized > 0.3f)

        // First segment partial & finalized
        listener.onPartialResults(bundleOf("あしたの"))
        assertEquals(listOf("あしたの"), harness.partials)

        listener.onSegmentResults(bundleOf("明日の会議は", "明日の買い木は"))
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)
        assertEquals(1, harness.finalized.size)
        assertEquals("明日の会議は", harness.finalized[0].first)
        assertEquals(listOf("明日の会議は", "明日の買い木は"), harness.finalized[0].second)
        assertTrue(harness.committedPending.isEmpty())

        // User pauses and then starts speaking second segment -> auto-commits first segment with comma separator
        listener.onBeginningOfSpeech()
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)
        listener.onPartialResults(bundleOf("かがくを"))
        assertEquals(listOf("明日の会議は、"), harness.committedPending)
        assertEquals("かがくを", harness.partials.last())

        listener.onSegmentResults(bundleOf("科学を学ぶ", "化学を学ぶ"))
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)
        assertEquals("科学を学ぶ", harness.finalized.last().first)

        // Tapping mic again while active stops gracefully from SEGMENT_PAUSED without discarding last segment
        assertFalse(harness.controller.start("ja-JP", settings))
        assertEquals(SystemVoiceInputPhase.IDLE, harness.controller.uiState.phase)
        assertFalse(harness.isListening)
        assertEquals(1, harness.cancelCount)
    }

    @Test
    fun fallbackRestartsOnApi32ResultsAndRecoversFromSilenceUntilStopped() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
        val settings = VoiceInputSettings(continuousListening = true)

        assertTrue(harness.controller.start("ja-JP", settings))
        assertEquals(1, harness.startCount)
        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onResults(bundleOf("最初の文"))

        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)
        assertEquals(1, harness.pendingTasks.size)

        // Execute scheduled restart
        harness.runNextScheduled()
        assertEquals(2, harness.startCount)
        assertTrue(harness.isListening)

        // Silence timeout retries without terminating session
        harness.lastListener!!.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(harness.controller.isActive)
        assertEquals(1, harness.pendingTasks.size)
        harness.runNextScheduled()
        assertEquals(3, harness.startCount)

        // Fatal audio error stops session and reports error
        harness.lastListener!!.onError(SpeechRecognizer.ERROR_AUDIO)
        assertEquals(SystemVoiceInputPhase.IDLE, harness.controller.uiState.phase)
        assertEquals(listOf(SpeechRecognizer.ERROR_AUDIO), harness.errors)
    }

    @Test
    fun notifyEditorMutatedByUserPreventsDuplicateCommitOfAlreadySelectedCandidate() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val settings = VoiceInputSettings(continuousListening = true)
        harness.controller.start("ja-JP", settings)
        val listener = harness.lastListener!!
        listener.onReadyForSpeech(null)
        listener.onSegmentResults(bundleOf("科学を学ぶ", "化学を学ぶ"))

        // User taps candidate -> IME commits and notifies controller
        harness.controller.notifyEditorMutatedByUser()

        // Next speech segment arrives -> must NOT commit "科学を学ぶ" again
        listener.onPartialResults(bundleOf("つぎの"))
        assertTrue(harness.committedPending.isEmpty())
    }

    @Test
    fun stopDuringListeningTransitionsToStoppingAndTimesOutSafely() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.TIRAMISU)
        harness.controller.start("ja-JP", VoiceInputSettings(continuousListening = true))
        harness.lastListener!!.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)

        harness.controller.stop()
        assertEquals(SystemVoiceInputPhase.STOPPING, harness.controller.uiState.phase)
        assertEquals(1, harness.stopCount)
        assertEquals(1, harness.pendingTasks.size)

        // Recognizer never replies -> safety timeout forces IDLE
        harness.runNextScheduled()
        assertEquals(SystemVoiceInputPhase.IDLE, harness.controller.uiState.phase)
        assertFalse(harness.isListening)
    }

    @Test
    fun normalizeRmsClampsAndHandlesNonFiniteValues() {
        assertEquals(0f, SystemVoiceInputSessionController.normalizeRms(Float.NaN), 0.001f)
        assertEquals(0f, SystemVoiceInputSessionController.normalizeRms(-10f), 0.001f)
        assertEquals(1f, SystemVoiceInputSessionController.normalizeRms(20f), 0.001f)
        assertEquals(0.5f, SystemVoiceInputSessionController.normalizeRms(4f), 0.001f)
    }

    @Test
    fun emptyOnResultsRespectsRetryLimitAndSilenceWindow() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))

        // Repeat empty onResults beyond MAX_CONSECUTIVE_SILENCE_RETRIES -> must stop instead of looping forever.
        repeat(SystemVoiceInputSessionController.MAX_CONSECUTIVE_SILENCE_RETRIES) {
            harness.lastListener!!.onResults(Bundle())
            assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)
            assertEquals(1, harness.pendingTasks.size)
            harness.runNextScheduled()
        }
        // One more empty result exceeds retry budget -> IDLE with no scheduled restart.
        harness.lastListener!!.onResults(Bundle())
        assertEquals(SystemVoiceInputPhase.IDLE, harness.controller.uiState.phase)
        assertTrue(harness.pendingTasks.isEmpty())

        // Silence window exceeded on empty onResults -> IDLE immediately.
        val windowHarness = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
        assertTrue(windowHarness.controller.start("ja-JP", settings))
        windowHarness.nowMs += SystemVoiceInputSessionController.MAX_SILENCE_WINDOW_MS + 1_000L
        windowHarness.lastListener!!.onResults(Bundle())
        assertEquals(SystemVoiceInputPhase.IDLE, windowHarness.controller.uiState.phase)
        assertTrue(windowHarness.pendingTasks.isEmpty())
    }

    @Test
    fun userEditDuringInFlightPartialSuppressesRemainderOfSameUtteranceWithoutBlockingNext() {
        // 1. Segmented session (API 33+)
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val listener = harness.lastListener!!
        listener.onReadyForSpeech(null)

        listener.onPartialResults(bundleOf("こんにちは"))
        assertEquals(listOf("こんにちは"), harness.partials)

        // User edits in-flight partial -> controller suppresses late partials + segment final for same utterance
        harness.controller.notifyEditorMutatedByUser()
        listener.onPartialResults(bundleOf("こんにちは。"))
        listener.onSegmentResults(bundleOf("こんにちは"))
        assertEquals(listOf("こんにちは"), harness.partials)
        assertTrue(harness.finalized.isEmpty())
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)

        // Next utterance resumes normally
        listener.onPartialResults(bundleOf("世界"))
        assertEquals(listOf("こんにちは", "世界"), harness.partials)
        listener.onSegmentResults(bundleOf("世界"))
        assertEquals(listOf("世界"), harness.finalized.map { it.first })

        // 2. Fallback onResults path (API 32)
        val fallback = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
        assertTrue(fallback.controller.start("ja-JP", settings))
        fallback.lastListener!!.onReadyForSpeech(null)
        fallback.lastListener!!.onPartialResults(bundleOf("こんにちは"))
        fallback.controller.notifyEditorMutatedByUser()
        fallback.lastListener!!.onResults(bundleOf("こんにちは"))
        assertTrue(fallback.finalized.isEmpty())
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, fallback.controller.uiState.phase)
        assertEquals(1, fallback.pendingTasks.size)

        fallback.runNextScheduled()
        fallback.lastListener!!.onReadyForSpeech(null)
        fallback.lastListener!!.onPartialResults(bundleOf("世界"))
        assertEquals(listOf("こんにちは", "世界"), fallback.partials)
    }

    @Test
    fun utteranceBoundaryEndedFiresOnRecoverableErrorEmptyResultsAndSegmentedSessionEnd() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val baseline = harness.utteranceBoundaryEndCount

        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onPartialResults(bundleOf("途中"))
        harness.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(baseline + 1, harness.utteranceBoundaryEndCount)

        harness.runNextScheduled()
        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onPartialResults(bundleOf("途中2"))
        harness.lastListener!!.onEndOfSegmentedSession()
        assertEquals(baseline + 2, harness.utteranceBoundaryEndCount)

        harness.runNextScheduled()
        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onPartialResults(bundleOf("途中3"))
        harness.lastListener!!.onResults(Bundle())
        assertEquals(baseline + 3, harness.utteranceBoundaryEndCount)

        harness.runNextScheduled()
        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onPartialResults(bundleOf("途中4"))
        harness.lastListener!!.onSegmentResults(Bundle())
        assertEquals(baseline + 4, harness.utteranceBoundaryEndCount)
    }

    @Test
    fun diagnosticsLogsSessionTimelineAndAttemptsWithoutLeakingRecognizedText() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)

        assertTrue(harness.controller.start("ja-JP", settings))
        val firstListener = harness.lastListener!!
        harness.nowMs += 120L
        firstListener.onReadyForSpeech(null)
        harness.nowMs += 300L
        firstListener.onBeginningOfSpeech()
        harness.nowMs += 400L
        firstListener.onPartialResults(bundleOf("秘密のフレーズ"))
        harness.nowMs += 200L
        firstListener.onPartialResults(bundleOf("秘密のフレーズ"))
        harness.nowMs += 500L
        firstListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        harness.runNextScheduled()
        val secondListener = harness.lastListener!!
        harness.nowMs += 100L
        secondListener.onReadyForSpeech(null)
        // Late callback from first listener still logs its older attemptId alongside latestAid.
        firstListener.onEndOfSpeech()
        harness.controller.cancel(reason = "testDone")

        val logs = harness.diagLogs
        assertTrue(logs.any { it.contains("event=sessionStart") && it.contains("defaultService=test.pkg/.FakeService") })
        assertTrue(logs.any { it.contains("event=startListening") && it.contains("aid=1") && it.contains("reason=initial") })
        assertTrue(logs.any { it.contains("event=onPartialResults") && it.contains("changed=true") })
        assertTrue(logs.any { it.contains("event=onPartialResults") && it.contains("changed=false") })
        assertTrue(logs.any { it.contains("event=onError") && it.contains("name=ERROR_SPEECH_TIMEOUT") })
        assertTrue(logs.any { it.contains("event=scheduleRestart") && it.contains("trigger=ERROR_SPEECH_TIMEOUT") })
        assertTrue(logs.any { it.contains("event=startListening") && it.contains("aid=2") && it.contains("reason=restart") })
        assertTrue(logs.any { it.contains("event=onEndOfSpeech") && it.contains("aid=1") && it.contains("latestAid=2") && it.contains("stale=true") })
        assertTrue(logs.any { it.contains("event=cancel") && it.contains("reason=testDone") })
        // Privacy guarantee: recognized text must never appear in diagnostic output.
        assertFalse(logs.any { it.contains("秘密") || it.contains("フレーズ") })
    }

    @Test
    fun subsequentSegmentedResultsTrimLeadingSpaceToAvoidDuplicateSeparators() {
        // 1. Japanese with space replacement enabled (comma): leading space on 2nd/3rd segments must not become "、、".
        val commaHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val commaSettings = VoiceInputSettings(
            enabled = true,
            replacement = VoiceInputSpaceReplacement.COMMA,
            continuousListening = true,
        )
        assertTrue(commaHarness.controller.start("ja-JP", commaSettings))
        val listener = commaHarness.lastListener!!
        listener.onReadyForSpeech(null)
        listener.onSegmentResults(bundleOf("おはようございます 今日はいい天気ですね"))
        assertEquals("おはようございます、今日はいい天気ですね", commaHarness.finalized.last().first)

        // GoogleTTS prefixes subsequent segmented results/partials with a leading ASCII space.
        listener.onPartialResults(bundleOf(" 次の文章も"))
        assertEquals(listOf("おはようございます、今日はいい天気ですね、"), commaHarness.committedPending)
        assertEquals("次の文章も", commaHarness.partials.last())

        listener.onSegmentResults(bundleOf(" 次の文章も続けて入力できます"))
        assertEquals("次の文章も続けて入力できます", commaHarness.finalized.last().first)

        // 2. Japanese with space replacement disabled: leading space on 2nd segment must not remain.
        val rawHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val rawSettings = VoiceInputSettings(enabled = false, continuousListening = true)
        assertTrue(rawHarness.controller.start("ja-JP", rawSettings))
        val rawListener = rawHarness.lastListener!!
        rawListener.onReadyForSpeech(null)
        rawListener.onSegmentResults(bundleOf("最初の文"))
        rawListener.onSegmentResults(bundleOf(" 次の文"))
        assertEquals(listOf("最初の文", "次の文"), rawHarness.finalized.map { it.first })
        assertEquals(listOf("最初の文"), rawHarness.committedPending)

        // 3. English: segmentSeparator already adds " ", so leading space on 2nd segment must be trimmed.
        val enHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(enHarness.controller.start("en-US", rawSettings))
        val enListener = enHarness.lastListener!!
        enListener.onReadyForSpeech(null)
        enListener.onSegmentResults(bundleOf("hello world"))
        enListener.onSegmentResults(bundleOf(" next sentence"))
        assertEquals(listOf("hello world "), enHarness.committedPending)
        assertEquals("next sentence", enHarness.finalized.last().first)
    }

    @Test
    fun staleAttemptCallbacksAfterRestartAreIgnoredEvenWithinSameUserSession() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val attempt1Listener = harness.lastListener!!
        attempt1Listener.onReadyForSpeech(null)
        attempt1Listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(1, harness.pendingTasks.size)

        // Restart launches attempt 2 inside the same user session.
        harness.runNextScheduled()
        val attempt2Listener = harness.lastListener!!
        attempt2Listener.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)

        // Late callbacks from attempt 1 must be ignored and must not disrupt attempt 2.
        attempt1Listener.onError(SpeechRecognizer.ERROR_AUDIO)
        attempt1Listener.onEndOfSegmentedSession()
        attempt1Listener.onResults(bundleOf("古い結果"))
        attempt1Listener.onPartialResults(bundleOf("古い途中"))

        assertTrue(harness.controller.isActive)
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)
        assertTrue(harness.errors.isEmpty())
        assertTrue(harness.partials.isEmpty())
        assertTrue(harness.finalized.isEmpty())
        assertTrue(harness.pendingTasks.isEmpty())

        // Attempt 2 continues functioning normally.
        attempt2Listener.onPartialResults(bundleOf("新しい発話"))
        assertEquals(listOf("新しい発話"), harness.partials)
    }

    @Test
    fun onBeginningOfSpeechAndDuplicatePartialsDoNotResetSilenceRetryBudget() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))

        // Idle session with no recognized text is capped at MAX_IDLE_SILENCE_ERROR_RETRIES.
        repeat(SystemVoiceInputSessionController.MAX_IDLE_SILENCE_ERROR_RETRIES) {
            harness.lastListener!!.onReadyForSpeech(null)
            // Spurious onBeginningOfSpeech (e.g. ambient noise / earcon) must NOT reset retry budget.
            harness.lastListener!!.onBeginningOfSpeech()
            harness.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertTrue(harness.controller.isActive)
            assertEquals(1, harness.pendingTasks.size)
            harness.runNextScheduled()
        }
        // Next NO_MATCH exceeds idle budget and terminates cleanly without looping forever.
        harness.lastListener!!.onReadyForSpeech(null)
        harness.lastListener!!.onBeginningOfSpeech()
        harness.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(SystemVoiceInputPhase.IDLE, harness.controller.uiState.phase)
        assertTrue(harness.pendingTasks.isEmpty())

        // Duplicate identical partials must not reset silence retry budget either.
        val dupHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(dupHarness.controller.start("ja-JP", settings))
        dupHarness.lastListener!!.onReadyForSpeech(null)
        dupHarness.lastListener!!.onPartialResults(bundleOf("テスト"))
        dupHarness.nowMs += SystemVoiceInputSessionController.MAX_SILENCE_WINDOW_MS + 1_000L
        // Exact duplicate partial after window expiry must NOT refresh lastActivityMs.
        dupHarness.lastListener!!.onPartialResults(bundleOf("テスト"))
        dupHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(SystemVoiceInputPhase.IDLE, dupHarness.controller.uiState.phase)
        assertTrue(dupHarness.pendingTasks.isEmpty())
    }

    @Test
    fun errorSpecificPoliciesHandleBusyDisconnectThrottleAndUnsupportedLanguage() {
        val settings = VoiceInputSettings(continuousListening = true)

        // 1. ERROR_RECOGNIZER_BUSY cancels recognizer and retries once with backoff, then stops on 2nd busy.
        val busyHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(busyHarness.controller.start("ja-JP", settings))
        busyHarness.lastListener!!.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(1, busyHarness.cancelCount)
        assertEquals(1, busyHarness.pendingTasks.size)
        assertEquals(SystemVoiceInputSessionController.BUSY_RETRY_DELAY_MS, busyHarness.pendingTasks.first().first)
        busyHarness.runNextScheduled()
        busyHarness.lastListener!!.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(SystemVoiceInputPhase.IDLE, busyHarness.controller.uiState.phase)
        assertEquals(listOf(SpeechRecognizer.ERROR_RECOGNIZER_BUSY), busyHarness.errors)

        // 2. ERROR_SERVER_DISCONNECTED recreates recognizer and retries once, then stops on 2nd disconnect.
        val discHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(discHarness.controller.start("ja-JP", settings))
        discHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(1, discHarness.recreateCount)
        assertEquals(1, discHarness.pendingTasks.size)
        assertEquals(SystemVoiceInputSessionController.SERVER_DISCONNECT_RETRY_DELAY_MS, discHarness.pendingTasks.first().first)
        discHarness.runNextScheduled()
        discHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(SystemVoiceInputPhase.IDLE, discHarness.controller.uiState.phase)
        assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), discHarness.errors)

        // 3. ERROR_TOO_MANY_REQUESTS and ERROR_LANGUAGE_UNAVAILABLE never auto-restart.
        for (fatalCode in listOf(
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        )) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            assertTrue(h.controller.start("ja-JP", settings))
            h.lastListener!!.onError(fatalCode)
            assertEquals(SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertTrue(h.pendingTasks.isEmpty())
            assertEquals(listOf(fatalCode), h.errors)
        }
    }

    @Test
    fun singleShotLanguageSwitchAllowsOneInitialTransientRetry() {
        val singleShot = VoiceInputSettings(continuousListening = false)

        // Normal single-shot starts do not retry a disconnect. Busy always has its own retry.
        val normal = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(normal.controller.start("en-US", singleShot))
        normal.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(SystemVoiceInputPhase.IDLE, normal.controller.uiState.phase)
        assertTrue(normal.pendingTasks.isEmpty())
        assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), normal.errors)

        // After a language switch recreate, single-shot allows one transient retry and reaches LISTENING
        for (code in listOf(
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
        )) {
            val switched = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            assertTrue(switched.controller.start("ja-JP", singleShot))
            assertTrue(switched.controller.restartForLanguageChange("en-US", singleShot))
            switched.runNextScheduled()
            switched.lastListener!!.onError(code)
            assertEquals(1, switched.pendingTasks.size)
            switched.runNextScheduled()
            switched.lastListener!!.onReadyForSpeech(Bundle())
            assertEquals(SystemVoiceInputPhase.LISTENING, switched.controller.uiState.phase)
            assertTrue(switched.errors.isEmpty())
            switched.lastListener!!.onError(code)
            assertEquals(SystemVoiceInputPhase.IDLE, switched.controller.uiState.phase)
            assertEquals(listOf(code), switched.errors)
            assertTrue(switched.pendingTasks.isEmpty())
        }
    }

    @Test
    fun emptyOnSegmentResultsRestoresPausedPhaseAfterPreviousSegment() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val listener = harness.lastListener!!
        listener.onReadyForSpeech(null)
        listener.onSegmentResults(bundleOf("最初の文"))
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)

        listener.onBeginningOfSpeech()
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)

        // Empty segment result must return UI phase back to SEGMENT_PAUSED instead of staying stuck in LISTENING.
        listener.onSegmentResults(bundleOf(""))
        assertEquals(SystemVoiceInputPhase.SEGMENT_PAUSED, harness.controller.uiState.phase)
    }

    @Test
    fun cancelTriggeredErrorDuringBusyBackoffDoesNotWipeScheduledRetry() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val attempt1Listener = harness.lastListener!!

        // Simulate recognizer emitting synchronous/asynchronous ERROR_CLIENT right after cancel().
        harness.onCancelAction = { attempt1Listener.onError(SpeechRecognizer.ERROR_CLIENT) }
        attempt1Listener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)

        // Backoff retry must still be scheduled and active; ERROR_CLIENT must not force IDLE.
        assertTrue(harness.controller.isActive)
        assertTrue(harness.errors.isEmpty())
        assertEquals(1, harness.pendingTasks.size)

        // A late callback arriving during the 600ms wait window must also be rejected as stale.
        attempt1Listener.onError(SpeechRecognizer.ERROR_AUDIO)
        assertTrue(harness.controller.isActive)
        assertTrue(harness.errors.isEmpty())
        assertEquals(1, harness.pendingTasks.size)

        harness.runNextScheduled()
        assertEquals(2, harness.startCount)
    }

    @Test
    fun failedRecognizerRecreateOrLostRestartCapabilityTransitionsCleanlyToIdle() {
        val settings = VoiceInputSettings(continuousListening = true)

        // 1. recreateRecognizer() fails to allocate a new recognizer -> transitions to IDLE & reports error.
        val h1 = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        h1.onRecreateAction = { h1.canRestart = false }
        assertTrue(h1.controller.start("ja-JP", settings))
        h1.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(SystemVoiceInputPhase.IDLE, h1.controller.uiState.phase)
        assertTrue(h1.pendingTasks.isEmpty())
        assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), h1.errors)

        // 2. canAutoRestart becomes false while restart timer is pending -> timer transitions to IDLE instead of leaking active state.
        val h2 = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(h2.controller.start("ja-JP", settings))
        h2.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(1, h2.pendingTasks.size)
        h2.canRestart = false
        h2.runNextScheduled()
        assertEquals(SystemVoiceInputPhase.IDLE, h2.controller.uiState.phase)
        assertFalse(h2.isListening)
    }

    @Test
    fun stopDuringPendingRestartBackoffTransitionsImmediatelyToIdleWithoutStopTimeout() {
        val settings = VoiceInputSettings(continuousListening = true)

        // 1. Pre-segment ERROR_NO_MATCH leaves phase=LISTENING with a pending restart timer.
        // Calling stop() must transition immediately to IDLE instead of hanging in STOPPING for 2s.
        val h1 = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(h1.controller.start("ja-JP", settings))
        h1.lastListener!!.onReadyForSpeech(null)
        h1.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(SystemVoiceInputPhase.LISTENING, h1.controller.uiState.phase)
        assertEquals(1, h1.pendingTasks.size)

        h1.controller.stop()
        assertEquals(SystemVoiceInputPhase.IDLE, h1.controller.uiState.phase)
        assertFalse(h1.isListening)
        assertEquals(0, h1.stopCount)
        assertTrue(h1.pendingTasks.isEmpty())

        // 2. ERROR_RECOGNIZER_BUSY backoff + stop() -> immediate IDLE.
        val h2 = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(h2.controller.start("ja-JP", settings))
        h2.lastListener!!.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(1, h2.pendingTasks.size)

        h2.controller.stop()
        assertEquals(SystemVoiceInputPhase.IDLE, h2.controller.uiState.phase)
        assertFalse(h2.isListening)
        assertEquals(0, h2.stopCount)
        assertTrue(h2.pendingTasks.isEmpty())

        // 3. ERROR_NETWORK backoff resets RMS to 0f and stop() transitions immediately to IDLE.
        val h3 = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(h3.controller.start("ja-JP", settings))
        h3.lastListener!!.onReadyForSpeech(null)
        h3.lastListener!!.onRmsChanged(10f)
        assertTrue(h3.controller.uiState.rmsNormalized > 0f)
        h3.lastListener!!.onError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals(0f, h3.controller.uiState.rmsNormalized, 0.001f)
        assertEquals(1, h3.pendingTasks.size)

        h3.controller.stop()
        assertEquals(SystemVoiceInputPhase.IDLE, h3.controller.uiState.phase)
        assertFalse(h3.isListening)
        assertEquals(0, h3.stopCount)
        assertTrue(h3.pendingTasks.isEmpty())
    }

    @Test
    fun directCommitContinuousListeningPreservesSeparatorAcrossUtterances() {
        val enSettings = VoiceInputSettings(enabled = false, continuousListening = true)

        // 1. English direct commit (segmented): "hello world" then " next sentence" -> "hello world next sentence".
        val enHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, keepFinalizedAsComposing = false)
        assertTrue(enHarness.controller.start("en-US", enSettings))
        val enListener = enHarness.lastListener!!
        enListener.onReadyForSpeech(null)
        enListener.onSegmentResults(bundleOf("hello world"))
        assertEquals("hello world", enHarness.directOutput.toString())

        // In-flight partial must not emit a premature space before finalization.
        enListener.onPartialResults(bundleOf(" next"))
        assertEquals("hello world", enHarness.directOutput.toString())

        enListener.onSegmentResults(bundleOf(" next sentence"))
        assertEquals("hello world next sentence", enHarness.directOutput.toString())

        // 3rd segment without leading space still gets separated cleanly.
        enListener.onSegmentResults(bundleOf("third sentence"))
        assertEquals("hello world next sentence third sentence", enHarness.directOutput.toString())

        // Manual user edit clears automatic separator for the next utterance.
        enHarness.controller.notifyEditorMutatedByUser()
        enListener.onSegmentResults(bundleOf(" fourth"))
        assertEquals("hello world next sentence third sentencefourth", enHarness.directOutput.toString())

        // 2. Partial followed by ERROR_NO_MATCH in direct commit must never leave a stray trailing space.
        val noMatchHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, keepFinalizedAsComposing = false)
        assertTrue(noMatchHarness.controller.start("en-US", enSettings))
        noMatchHarness.lastListener!!.onReadyForSpeech(null)
        noMatchHarness.lastListener!!.onSegmentResults(bundleOf("hello world"))
        noMatchHarness.lastListener!!.onPartialResults(bundleOf(" partial"))
        noMatchHarness.lastListener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("hello world", noMatchHarness.directOutput.toString())
        // After automatic silence restart, the next finalized utterance still gets separated by " ".
        noMatchHarness.runNextScheduled()
        noMatchHarness.lastListener!!.onReadyForSpeech(null)
        noMatchHarness.lastListener!!.onSegmentResults(bundleOf("next sentence"))
        assertEquals("hello world next sentence", noMatchHarness.directOutput.toString())

        // 3. Fallback onResults path (API 32) in English direct commit also inserts inter-utterance space.
        val fallbackHarness = TestHarness(sdkInt = Build.VERSION_CODES.S_V2, keepFinalizedAsComposing = false)
        assertTrue(fallbackHarness.controller.start("en-US", enSettings))
        fallbackHarness.lastListener!!.onReadyForSpeech(null)
        fallbackHarness.lastListener!!.onResults(bundleOf("hello world"))
        fallbackHarness.runNextScheduled()
        fallbackHarness.lastListener!!.onReadyForSpeech(null)
        fallbackHarness.lastListener!!.onResults(bundleOf("next sentence"))
        assertEquals("hello world next sentence", fallbackHarness.directOutput.toString())

        // 4. Duplicate separator avoidance when previous direct segment already ends with space.
        val trailingSpaceHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, keepFinalizedAsComposing = false)
        assertTrue(trailingSpaceHarness.controller.start("en-US", enSettings))
        trailingSpaceHarness.lastListener!!.onReadyForSpeech(null)
        trailingSpaceHarness.lastListener!!.onSegmentResults(bundleOf("hello "))
        trailingSpaceHarness.lastListener!!.onSegmentResults(bundleOf(" world"))
        assertEquals("hello world", trailingSpaceHarness.directOutput.toString())

        // 5. Japanese direct commit respects segmentSeparator (COMMA vs disabled).
        val jaCommaSettings = VoiceInputSettings(
            enabled = true,
            replacement = VoiceInputSpaceReplacement.COMMA,
            continuousListening = true,
        )
        val jaCommaHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, keepFinalizedAsComposing = false)
        assertTrue(jaCommaHarness.controller.start("ja-JP", jaCommaSettings))
        jaCommaHarness.lastListener!!.onReadyForSpeech(null)
        jaCommaHarness.lastListener!!.onSegmentResults(bundleOf("おはよう"))
        jaCommaHarness.lastListener!!.onSegmentResults(bundleOf(" こんにちは"))
        assertEquals("おはよう、こんにちは", jaCommaHarness.directOutput.toString())

        val jaPlainHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM, keepFinalizedAsComposing = false)
        assertTrue(jaPlainHarness.controller.start("ja-JP", enSettings))
        jaPlainHarness.lastListener!!.onReadyForSpeech(null)
        jaPlainHarness.lastListener!!.onSegmentResults(bundleOf("おはよう"))
        jaPlainHarness.lastListener!!.onSegmentResults(bundleOf(" こんにちは"))
        assertEquals("おはようこんにちは", jaPlainHarness.directOutput.toString())

        // 6. Direct-commit -> composing mode switch with partial + empty final preserves separator before next utterance.
        val editor = StringBuilder()
        var activeComposing = ""
        var keepAsComposing = false
        lateinit var switchListener: RecognitionListener
        val switchController = SystemVoiceInputSessionController(
            sdkIntProvider = { Build.VERSION_CODES.VANILLA_ICE_CREAM },
            scheduleDelayed = { _, _ -> {} },
            startRecognizerListening = { _, listener -> switchListener = listener },
            stopRecognizerListening = {},
            cancelRecognizer = {},
            isInputViewActive = { true },
            canAutoRestart = { true },
            onStateChanged = {},
            onPartialText = { text ->
                if (keepAsComposing) {
                    activeComposing = text
                }
            },
            onCommitDirectSeparatorForPartial = { separator ->
                if (!keepAsComposing) {
                    false
                } else {
                    editor.append(separator)
                    true
                }
            },
            onCommitPendingSegment = { expectedText, separator ->
                editor.append(expectedText).append(separator)
                activeComposing = ""
            },
            onSegmentFinalized = { primary, _, _, _ ->
                if (keepAsComposing) {
                    if (activeComposing.isNotEmpty() && activeComposing != primary) {
                        editor.append(activeComposing).append(" ")
                    }
                    activeComposing = primary
                    true
                } else {
                    editor.append(primary)
                    false
                }
            },
            onErrorMessage = {},
            onListeningFlagChanged = {},
        )
        assertTrue(switchController.start("en-US", enSettings))
        switchListener.onReadyForSpeech(null)
        switchListener.onSegmentResults(bundleOf("hello world"))
        assertEquals("hello world", editor.toString())

        // Switch to composing mode -> partial " next" -> empty final -> "third sentence".
        keepAsComposing = true
        switchListener.onPartialResults(bundleOf(" next"))
        assertEquals("hello world ", editor.toString())
        assertEquals("next", activeComposing)
        switchListener.onSegmentResults(bundleOf(""))
        switchListener.onSegmentResults(bundleOf("third sentence"))
        assertEquals("hello world next third sentence", editor.toString() + activeComposing)
    }

    @Test
    fun errorRetryLimitsHoldEvenWhenOnReadyForSpeechFiresBeforeEachFailure() {
        val settings = VoiceInputSettings(continuousListening = true)

        // 1. ERROR_SERVER_DISCONNECTED: onReadyForSpeech -> disconnect -> 1 retry -> onReadyForSpeech -> disconnect -> IDLE.
        val discHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(discHarness.controller.start("ja-JP", settings))
        discHarness.lastListener!!.onReadyForSpeech(null)
        discHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(1, discHarness.recreateCount)
        assertEquals(1, discHarness.pendingTasks.size)
        assertTrue(discHarness.controller.isActive)

        discHarness.runNextScheduled()
        assertEquals(2, discHarness.startCount)
        discHarness.lastListener!!.onReadyForSpeech(null)
        discHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(SystemVoiceInputPhase.IDLE, discHarness.controller.uiState.phase)
        assertTrue(discHarness.pendingTasks.isEmpty())
        assertEquals(1, discHarness.recreateCount)
        assertEquals(2, discHarness.startCount)
        assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), discHarness.errors)

        // 2. After a real recognition result, server-disconnect retry budget recovers once again.
        val recoveryHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(recoveryHarness.controller.start("ja-JP", settings))
        recoveryHarness.lastListener!!.onReadyForSpeech(null)
        recoveryHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        recoveryHarness.runNextScheduled()
        recoveryHarness.lastListener!!.onReadyForSpeech(null)
        recoveryHarness.lastListener!!.onSegmentResults(bundleOf("復旧成功"))
        // Later disconnect after successful recognition is allowed one retry again.
        recoveryHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertTrue(recoveryHarness.controller.isActive)
        assertEquals(2, recoveryHarness.recreateCount)
        assertEquals(1, recoveryHarness.pendingTasks.size)
        recoveryHarness.runNextScheduled()
        recoveryHarness.lastListener!!.onReadyForSpeech(null)
        recoveryHarness.lastListener!!.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        assertEquals(SystemVoiceInputPhase.IDLE, recoveryHarness.controller.uiState.phase)
        assertEquals(listOf(SpeechRecognizer.ERROR_SERVER_DISCONNECTED), recoveryHarness.errors)

        // 3. ERROR_NETWORK and ERROR_RECOGNIZER_BUSY also stop after 1 retry when onReadyForSpeech precedes each error.
        for (errorCode in listOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            assertTrue(h.controller.start("ja-JP", settings))
            h.lastListener!!.onReadyForSpeech(null)
            h.lastListener!!.onError(errorCode)
            assertTrue("Expected first retry for $errorCode", h.controller.isActive)
            assertEquals(1, h.pendingTasks.size)
            h.runNextScheduled()
            h.lastListener!!.onReadyForSpeech(null)
            // Whitespace-only partial must not reset retry counters or emit blank partials.
            h.lastListener!!.onPartialResults(bundleOf("   "))
            assertTrue(h.partials.isEmpty())
            h.lastListener!!.onError(errorCode)
            assertEquals("Expected IDLE after 2nd consecutive $errorCode", SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertTrue(h.pendingTasks.isEmpty())
            assertEquals(listOf(errorCode), h.errors)
        }
    }

    @Test
    fun latePartialResultsDuringStoppingAreIgnored() {
        val h = TestHarness(sdkInt = 35, keepFinalizedAsComposing = false, commitDirectSeparatorForPartial = true)
        h.controller.start("en-US", VoiceInputSettings(continuousListening = true))
        h.lastListener!!.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, h.controller.uiState.phase)

        // Direct-commit a segment, then start another listening turn and tap Stop -> STOPPING.
        h.lastListener!!.onSegmentResults(bundleOf("hello"))
        h.lastListener!!.onBeginningOfSpeech()
        assertEquals(SystemVoiceInputPhase.LISTENING, h.controller.uiState.phase)

        h.controller.stop()
        assertEquals(SystemVoiceInputPhase.STOPPING, h.controller.uiState.phase)

        // Late partial during STOPPING must not emit partial text, pending commits, or direct separator.
        h.lastListener!!.onPartialResults(bundleOf("late partial"))
        assertTrue("Late partial during STOPPING must be ignored", h.partials.isEmpty())
        assertTrue("Late partial during STOPPING must not emit direct separator", h.directSeparatorsForPartial.isEmpty())
        assertTrue(h.committedPending.isEmpty())
        assertEquals(SystemVoiceInputPhase.STOPPING, h.controller.uiState.phase)
    }

    @Test
    fun restartForLanguageChangeTearsDownRecognizerAndDelaysRestartWithNewLanguage() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        val oldListener = harness.lastListener!!
        oldListener.onReadyForSpeech(null)
        assertEquals(SystemVoiceInputPhase.LISTENING, harness.controller.uiState.phase)

        // Simulate switching language while listening: must cancel + release old recognizer,
        // stay in PREPARING, and NOT call startListening immediately at 0ms.
        assertTrue(harness.controller.restartForLanguageChange("en-US", settings))
        assertEquals(1, harness.cancelCount)
        assertEquals(1, harness.releaseCount)
        assertEquals(1, harness.startCount)
        assertEquals(SystemVoiceInputPhase.PREPARING, harness.controller.uiState.phase)
        assertEquals(1, harness.pendingTasks.size)
        assertEquals(
            SystemVoiceInputSessionController.LANGUAGE_SWITCH_RESTART_DELAY_MS,
            harness.pendingTasks.first().first,
        )

        // Late callbacks from old listener during cooldown must be completely ignored.
        oldListener.onError(SpeechRecognizer.ERROR_CLIENT)
        oldListener.onEndOfSegmentedSession()
        assertTrue(harness.controller.isActive)
        assertEquals(SystemVoiceInputPhase.PREPARING, harness.controller.uiState.phase)
        assertTrue(harness.errors.isEmpty())
        assertEquals(1, harness.pendingTasks.size)

        // After 250ms cooldown, starts fresh listener with the new language.
        harness.runNextScheduled()
        assertEquals(2, harness.startCount)
        assertEquals("en-US", harness.lastIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertEquals("en-US", harness.controller.activeLanguage)
        assertTrue(harness.isListening)
    }

    @Test
    fun rapidLanguageToggleDebouncesToLatestLanguageWithSingleRestart() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        harness.lastListener!!.onReadyForSpeech(null)

        assertTrue(harness.controller.restartForLanguageChange("en-US", settings))
        harness.nowMs += 50L
        assertTrue(harness.controller.restartForLanguageChange("ja-JP", settings))
        harness.nowMs += 50L
        assertTrue(harness.controller.restartForLanguageChange("en-US", settings))

        assertEquals(1, harness.pendingTasks.size)
        assertEquals(1, harness.startCount)
        assertEquals(1, harness.cancelCount)
        assertEquals(1, harness.releaseCount)

        harness.runNextScheduled()
        assertEquals(2, harness.startCount)
        assertEquals("en-US", harness.lastIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test
    fun languageSelectionIsPublishedImmediatelyEvenWhilePreparing() {
        val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(h.controller.start("ja-JP", settings))
        h.lastListener!!.onReadyForSpeech(null)
        h.controller.restartForLanguageChange("en-US", settings)
        h.nowMs += 50L
        h.controller.restartForLanguageChange("ko-KR", settings)

        assertEquals(1, h.startCount)
        assertEquals(1, h.pendingTasks.size)
        assertEquals(
            listOf("ja-JP", "en-US", "ko-KR"),
            h.states.filter { it.phase == SystemVoiceInputPhase.PREPARING }.map { it.activeLanguage },
        )
        h.runNextScheduled()
        h.lastListener!!.onReadyForSpeech(null)
        assertEquals("ko-KR", h.states.last().activeLanguage)
        assertEquals("ko-KR", h.lastIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test
    fun stopOrCancelDuringLanguageSwitchCooldownAbortsPendingRestart() {
        val settings = VoiceInputSettings(continuousListening = true)

        val hStop = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(hStop.controller.start("ja-JP", settings))
        hStop.lastListener!!.onReadyForSpeech(null)
        assertTrue(hStop.controller.restartForLanguageChange("en-US", settings))
        assertEquals(1, hStop.pendingTasks.size)
        hStop.controller.stop()
        assertEquals(SystemVoiceInputPhase.IDLE, hStop.controller.uiState.phase)
        assertFalse(hStop.isListening)
        assertTrue(hStop.pendingTasks.isEmpty())
        assertEquals(1, hStop.startCount)

        val hCancel = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(hCancel.controller.start("ja-JP", settings))
        hCancel.lastListener!!.onReadyForSpeech(null)
        assertTrue(hCancel.controller.restartForLanguageChange("en-US", settings))
        hCancel.controller.cancel(reason = "onFinishInputView")
        assertEquals(SystemVoiceInputPhase.IDLE, hCancel.controller.uiState.phase)
        assertFalse(hCancel.isListening)
        assertTrue(hCancel.pendingTasks.isEmpty())
        assertEquals(1, hCancel.startCount)
    }

    @Test
    fun immediateStartAfterCancelAppliesPostCancelCooldownAndRebuilds() {
        val harness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(harness.controller.start("ja-JP", settings))
        harness.stopOrCancelImmediately()
        assertEquals(1, harness.releaseCount)

        // Starting again 80ms later must wait the remaining 170ms instead of firing 0ms startListening.
        harness.nowMs += 80L
        assertTrue(harness.controller.start("en-US", settings))
        assertEquals(1, harness.startCount)
        assertEquals(SystemVoiceInputPhase.PREPARING, harness.controller.uiState.phase)
        assertEquals(1, harness.pendingTasks.size)
        assertEquals(
            SystemVoiceInputSessionController.POST_CANCEL_COOLDOWN_MS - 80L,
            harness.pendingTasks.first().first,
        )
        harness.runNextScheduled()
        assertEquals(2, harness.startCount)
        assertEquals("en-US", harness.lastIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))

        // After >= POST_CANCEL_COOLDOWN_MS has elapsed, start fires immediately with zero delay.
        harness.controller.cancel("reset")
        harness.nowMs += SystemVoiceInputSessionController.POST_CANCEL_COOLDOWN_MS
        assertTrue(harness.controller.start("ja-JP", settings))
        assertEquals(3, harness.startCount)
        assertTrue(harness.pendingTasks.isEmpty())
    }

    @Test
    fun busyAndFatalRecognizerErrorsReleaseBrokenRecognizer() {
        // 1. Single-shot mode ERROR_RECOGNIZER_BUSY tears down recognizer and retries once.
        val singleShot = VoiceInputSettings(continuousListening = false)
        val busySingle = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(busySingle.controller.start("ja-JP", singleShot))
        busySingle.lastListener!!.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(1, busySingle.cancelCount)
        assertEquals(1, busySingle.releaseCount)
        assertEquals(SystemVoiceInputPhase.PREPARING, busySingle.controller.uiState.phase)
        assertEquals(1, busySingle.pendingTasks.size)
        busySingle.runNextScheduled()
        busySingle.lastListener!!.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(SystemVoiceInputPhase.IDLE, busySingle.controller.uiState.phase)
        assertEquals(2, busySingle.releaseCount)
        assertEquals(listOf(SpeechRecognizer.ERROR_RECOGNIZER_BUSY), busySingle.errors)

        // 2. Fatal recognizer errors release the broken instance before returning to IDLE.
        val continuous = VoiceInputSettings(continuousListening = true)
        for (errorCode in listOf(
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
        )) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            assertTrue(h.controller.start("ja-JP", continuous))
            h.lastListener!!.onError(errorCode)
            assertEquals("Expected IDLE for $errorCode", SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertEquals("Expected releaseRecognizer for $errorCode", 1, h.releaseCount)
            assertEquals(listOf(errorCode), h.errors)
        }

        // 3. Stop timeout also tears down and releases the hung recognizer.
        val timeoutHarness = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        assertTrue(timeoutHarness.controller.start("ja-JP", continuous))
        timeoutHarness.lastListener!!.onReadyForSpeech(null)
        timeoutHarness.controller.stop()
        assertEquals(SystemVoiceInputPhase.STOPPING, timeoutHarness.controller.uiState.phase)
        timeoutHarness.runNextScheduled()
        assertEquals(SystemVoiceInputPhase.IDLE, timeoutHarness.controller.uiState.phase)
        assertEquals(1, timeoutHarness.releaseCount)
    }

    @Test
    fun gracefulStopEndReleasesRecognizerAndProtectsImmediateRestart() {
        // 1. Graceful stop completing via onEndOfSegmentedSession releases recognizer and applies cooldown.
        val seg = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        val settings = VoiceInputSettings(continuousListening = true)
        assertTrue(seg.controller.start("ja-JP", settings))
        seg.lastListener!!.onReadyForSpeech(null)
        seg.controller.stop()
        seg.lastListener!!.onEndOfSegmentedSession()
        assertEquals(SystemVoiceInputPhase.IDLE, seg.controller.uiState.phase)
        assertEquals(1, seg.releaseCount)

        seg.nowMs += 50L
        assertTrue(seg.controller.start("en-US", settings))
        assertEquals(1, seg.startCount)
        assertEquals(1, seg.pendingTasks.size)
        assertEquals(
            SystemVoiceInputSessionController.POST_CANCEL_COOLDOWN_MS - 50L,
            seg.pendingTasks.first().first,
        )
        seg.runNextScheduled()
        assertEquals(2, seg.startCount)

        // 2. Graceful stop completing via onResults releases recognizer too.
        val res = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
        assertTrue(res.controller.start("ja-JP", settings))
        res.lastListener!!.onReadyForSpeech(null)
        res.controller.stop()
        res.lastListener!!.onResults(bundleOf("完了"))
        assertEquals(SystemVoiceInputPhase.IDLE, res.controller.uiState.phase)
        assertEquals(1, res.releaseCount)
    }

    @Test
    fun stoppingWithoutSpeechReleasesRecognizerBeforeAnImmediateRestart() {
        for (error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            val settings = VoiceInputSettings(continuousListening = true)
            assertTrue(h.controller.start("ja-JP", settings))
            val previous = h.lastListener!!
            previous.onReadyForSpeech(null)
            h.controller.stop()
            previous.onError(error)
            assertEquals(SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertTrue(h.errors.isEmpty())
            assertTrue(h.controller.start("en-US", settings))
            assertEquals("Recognizer restarted immediately after error $error", 1, h.startCount)
            assertEquals(1, h.releaseCount)
            assertEquals(SystemVoiceInputSessionController.POST_CANCEL_COOLDOWN_MS, h.pendingTasks.single().first)
            previous.onError(SpeechRecognizer.ERROR_CLIENT)
            h.runNextScheduled()
            assertEquals(2, h.startCount)
            assertEquals("en-US", h.lastIntent!!.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        }
    }

    @Test
    fun silentSessionEndsReleaseTheRecognizerWithoutRestarting() {
        for (error in listOf(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH)) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.S_V2)
            assertTrue(h.controller.start("ja-JP", VoiceInputSettings(continuousListening = false)))
            h.lastListener!!.onError(error)
            assertEquals(SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertTrue(h.pendingTasks.isEmpty())
            assertEquals(1, h.releaseCount)
        }
    }

    @Test
    fun exhaustedSilenceBudgetReleasesRecognizerOnce() {
        for (end in listOf<(RecognitionListener) -> Unit>(
            { it.onError(SpeechRecognizer.ERROR_NO_MATCH) },
            { it.onResults(bundleOf()) },
            { it.onEndOfSegmentedSession() },
        )) {
            val h = TestHarness(sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM)
            assertTrue(h.controller.start("ja-JP", VoiceInputSettings(continuousListening = true)))
            h.nowMs += SystemVoiceInputSessionController.MAX_SILENCE_WINDOW_MS
            end(h.lastListener!!)
            assertEquals(SystemVoiceInputPhase.IDLE, h.controller.uiState.phase)
            assertEquals(1, h.releaseCount)
            assertTrue(h.pendingTasks.isEmpty())
        }
    }

    private fun bundleOf(vararg matches: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, ArrayList(matches.toList()))
    }

    private class TestHarness(
        sdkInt: Int,
        private val keepFinalizedAsComposing: Boolean = true,
        private val commitDirectSeparatorForPartial: Boolean = false,
    ) {
        var nowMs = 1_000L
        var isListening = false
        var startCount = 0
        var stopCount = 0
        var cancelCount = 0
        var recreateCount = 0
        var releaseCount = 0
        var canRestart = true
        var onCancelAction: (() -> Unit)? = null
        var onRecreateAction: (() -> Unit)? = null
        var onReleaseAction: (() -> Unit)? = null
        var lastIntent: Intent? = null
        var lastListener: RecognitionListener? = null
        val partials = mutableListOf<String>()
        val directSeparatorsForPartial = mutableListOf<String>()
        val committedPending = mutableListOf<String>()
        val finalized = mutableListOf<Pair<String, List<String>>>()
        val directOutput = StringBuilder()
        val errors = mutableListOf<Int>()
        val pendingTasks = ArrayDeque<Pair<Long, () -> Unit>>()
        var utteranceBoundaryEndCount = 0
        val states = mutableListOf<SystemVoiceUiState>()
        val diagLogs = mutableListOf<String>()
        val diagnostics = VoiceSessionDiagnosticsLogger(
            clockMsProvider = { nowMs },
            sink = { diagLogs.add(it) },
        )

        val controller = SystemVoiceInputSessionController(
            sdkIntProvider = { sdkInt },
            clockMsProvider = { nowMs },
            scheduleDelayed = { delayMs, action ->
                val item = delayMs to action
                pendingTasks.addLast(item)
                val cancel: () -> Unit = { pendingTasks.remove(item) }
                cancel
            },
            startRecognizerListening = { intent, listener ->
                startCount += 1
                lastIntent = intent
                lastListener = listener
            },
            stopRecognizerListening = { stopCount += 1 },
            cancelRecognizer = {
                cancelCount += 1
                onCancelAction?.invoke()
            },
            recreateRecognizer = {
                recreateCount += 1
                onRecreateAction?.invoke()
            },
            releaseRecognizer = {
                releaseCount += 1
                onReleaseAction?.invoke()
            },
            isInputViewActive = { true },
            canAutoRestart = { canRestart },
            onStateChanged = { states.add(it) },
            onPartialText = { partials.add(it) },
            onCommitDirectSeparatorForPartial = { separator ->
                if (commitDirectSeparatorForPartial) {
                    directSeparatorsForPartial.add(separator)
                    true
                } else {
                    false
                }
            },
            onCommitPendingSegment = { expectedText, separator ->
                committedPending.add(expectedText + separator)
                if (!keepFinalizedAsComposing) {
                    directOutput.append(expectedText).append(separator)
                }
            },
            onSegmentFinalized = { primary, all, _, _ ->
                finalized.add(primary to all)
                if (!keepFinalizedAsComposing) {
                    directOutput.append(primary)
                }
                keepFinalizedAsComposing
            },
            onErrorMessage = { errors.add(it) },
            onListeningFlagChanged = { isListening = it },
            onUtteranceBoundaryEnded = { utteranceBoundaryEndCount += 1 },
            diagnostics = diagnostics,
            environmentInfoProvider = {
                VoiceRecognitionEnvironmentInfo(
                    sdkInt = sdkInt,
                    defaultService = "test.pkg/.FakeService",
                    availableServices = listOf("test.pkg/.FakeService"),
                    onDeviceAvailable = true,
                )
            },
        )

        fun stopOrCancelImmediately() {
            controller.stop()
        }

        fun runNextScheduled() {
            val (delay, action) = pendingTasks.removeFirst()
            nowMs += delay
            action()
        }
    }
}
