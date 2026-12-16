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
            RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
            intent33.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION),
        )
        assertEquals(
            SystemVoiceInputSessionController.SEGMENT_COMPLETE_SILENCE_MS,
            intent33.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L),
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

    private fun bundleOf(vararg matches: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, ArrayList(matches.toList()))
    }

    private class TestHarness(sdkInt: Int) {
        var nowMs = 1_000L
        var isListening = false
        var startCount = 0
        var stopCount = 0
        var cancelCount = 0
        var lastIntent: Intent? = null
        var lastListener: RecognitionListener? = null
        val partials = mutableListOf<String>()
        val committedPending = mutableListOf<String>()
        val finalized = mutableListOf<Pair<String, List<String>>>()
        val errors = mutableListOf<Int>()
        val pendingTasks = ArrayDeque<Pair<Long, () -> Unit>>()
        var utteranceBoundaryEndCount = 0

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
            cancelRecognizer = { cancelCount += 1 },
            isInputViewActive = { true },
            canAutoRestart = { true },
            onStateChanged = {},
            onPartialText = { partials.add(it) },
            onCommitPendingSegment = { expectedText, separator -> committedPending.add(expectedText + separator) },
            onSegmentFinalized = { primary, all, _, _ ->
                finalized.add(primary to all)
                true
            },
            onErrorMessage = { errors.add(it) },
            onListeningFlagChanged = { isListening = it },
            onUtteranceBoundaryEnded = { utteranceBoundaryEndCount += 1 },
        )

        fun runNextScheduled() {
            val (delay, action) = pendingTasks.removeFirst()
            nowMs += delay
            action()
        }
    }
}
