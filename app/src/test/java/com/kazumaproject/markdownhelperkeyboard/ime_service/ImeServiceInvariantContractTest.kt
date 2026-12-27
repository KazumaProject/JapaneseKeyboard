package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fast static architectural contract tests (< 1s, no Robolectric required) that block
 * known high-severity IME regression patterns from being reintroduced into IMEService
 * and FlickKeyboardView:
 *
 * 1. Destructive `setComposingText("", 0)` immediately after `finishComposingText()` or
 *    inside Enter-key handlers (erases composing text after conversion-range edits).
 * 2. Windowed `ExtractedText` cursor/selection math missing `startOffset` / `partialStartOffset`
 *    guards (causes long-text cursor jumps in editors like Google Keep).
 * 3. Coordinate-based `getExtractedText` / `setSelection` inside English/number Space commit.
 * 4. Removal of orphaned-composing cleanup / echo suppression guards in `onUpdateSelection`
 *    and IME lifecycle callbacks.
 * 5. Mutual recursion between `handleSpaceKeyClickInQWERTY` and `handleSpaceKeyClick`.
 * 6. Multi-touch pointer tracking regressions in `FlickKeyboardView` cursor mode.
 */
class ImeServiceInvariantContractTest {

    private fun resolveFile(relativeFromRepoRoot: String): File {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("../$relativeFromRepoRoot"),
            File(relativeFromRepoRoot.removePrefix("app/")),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativeFromRepoRoot from working dir ${File(".").absolutePath}")
    }

    private fun extractFunctionBody(source: String, signaturePrefix: String): String {
        val start = source.indexOf(signaturePrefix)
        assertTrue("Expected function signature not found: $signaturePrefix", start >= 0)
        val openBrace = source.indexOf('{', start)
        assertTrue("Expected opening brace for $signaturePrefix", openBrace > start)
        var depth = 0
        var inString = false
        var escape = false
        for (i in openBrace until source.length) {
            val c = source[i]
            if (inString) {
                if (escape) {
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(start, i + 1)
                    }
                }
            }
        }
        error("Unclosed function body for $signaturePrefix")
    }

    @Test
    fun finishComposingTextIsNeverFollowedByDestructiveEmptySetComposingText() {
        val lines = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readLines()
        val violations = mutableListOf<String>()

        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.startsWith("//")) continue
            if (!line.contains("finishComposingText()")) continue
            if (line.startsWith("override fun finishComposingText")) continue

            var braceDepth = line.count { it == '{' } - line.count { it == '}' }
            val maxLookahead = (i + 6).coerceAtMost(lines.lastIndex)
            for (j in (i + 1)..maxLookahead) {
                val next = lines[j].trim()
                if (next.startsWith("//")) continue
                if (braceDepth < 0) break
                if (braceDepth == 0 && (
                    next.startsWith("}") ||
                        next.startsWith("else") ||
                        next.startsWith("return") ||
                        next.contains("->")
                    )
                ) {
                    break
                }
                if (next.contains("setComposingText(\"\", 0)")) {
                    violations.add(
                        "Line ${i + 1} calls finishComposingText() followed by destructive " +
                            "setComposingText(\"\", 0) on line ${j + 1}",
                    )
                }
                braceDepth += next.count { it == '{' } - next.count { it == '}' }
            }
        }

        assertTrue(
            "Found destructive setComposingText(\"\", 0) after finishComposingText() in IMEService.kt:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun enterKeyHandlersNeverCallDestructiveEmptySetComposingText() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val enterMethods = listOf(
            "private fun finishInputEnterKey(",
            "private fun handleEmptyInputEnterKey(",
            "private fun handleEmptyInputEnterKeyFloating(",
            "private fun forceNewLine(",
            "private fun finishActiveComposingAndClearPreedit(\n        clearComposingAfterFinish: Boolean,\n",
        )
        for (sig in enterMethods) {
            val body = extractFunctionBody(source, sig)
            assertFalse(
                "$sig must never call setComposingText(\"\", 0) (destroys composing text after range edits)",
                body.contains("setComposingText(\"\", 0)"),
            )
        }

        val finishEnterBody = extractFunctionBody(source, "private fun finishInputEnterKey(")
        assertTrue(
            "finishInputEnterKey must clear preedit atomically via clearPreeditAndConversionState()",
            finishEnterBody.contains("clearPreeditAndConversionState()"),
        )
        assertTrue(
            "finishInputEnterKey must commit unwritten promoted tail or deferred live text",
            finishEnterBody.contains("pendingUnwrittenTail") &&
                finishEnterBody.contains("commitText(committedText + tail, 1)"),
        )
    }

    @Test
    fun windowedExtractedTextCursorAndSelectionHelpersApplyStartOffsetAndPartialGuard() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val fullWindowGuardedMethods = listOf(
            "private fun moveCursorLeftBySelection(",
            "private fun extendOrShrinkLeftOneChar(",
            "private fun extendOrShrinkSelectionRight(",
            "private fun selectAllText(",
        )
        for (sig in fullWindowGuardedMethods) {
            val body = extractFunctionBody(source, sig)
            assertTrue(
                "$sig must account for ExtractedText.startOffset for long-text editors",
                body.contains("extracted.startOffset"),
            )
            assertTrue(
                "$sig must guard ExtractedText.partialStartOffset against partial-update windows",
                body.contains("extracted.partialStartOffset"),
            )
        }

        val clearSelectionBody = extractFunctionBody(source, "private fun clearSelection(")
        assertTrue(
            "clearSelection must offset selectionEnd by extracted.startOffset",
            clearSelectionBody.contains("extracted.startOffset") &&
                clearSelectionBody.contains("base + collapsePos"),
        )

        val spaceEnglishBody = extractFunctionBody(
            source,
            "private fun setSpaceKeyActionEnglishAndNumberNotEmpty(",
        )
        assertFalse(
            "setSpaceKeyActionEnglishAndNumberNotEmpty must remain coordinate-free (no getExtractedText)",
            spaceEnglishBody.contains("getExtractedText("),
        )
        assertFalse(
            "setSpaceKeyActionEnglishAndNumberNotEmpty must remain coordinate-free (no setSelection)",
            spaceEnglishBody.contains("setSelection("),
        )
        assertTrue(
            "setSpaceKeyActionEnglishAndNumberNotEmpty must preserve tail via commitText(tail, 0)",
            spaceEnglishBody.contains("commitText(tail, 0)"),
        )
    }

    @Test
    fun orphanedComposingAndStaleCommitEchoGuardsRemainIntact() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val onUpdateBody = extractFunctionBody(source, "override fun onUpdateSelection(")
        assertTrue(
            "onUpdateSelection must guard delayed orphan-finish IPC echoes via pendingOrphanFinishEcho",
            onUpdateBody.contains("pendingOrphanFinishEcho"),
        )
        assertTrue(
            "onUpdateSelection must guard delayed commit selection echoes via staleCommitMinPostComposingStart",
            onUpdateBody.contains("staleCommitMinPostComposingStart"),
        )

        val lifecycleMethods = listOf(
            "override fun onStartInput(",
            "override fun onFinishInputView(",
            "override fun onWindowHidden(",
        )
        for (sig in lifecycleMethods) {
            val body = extractFunctionBody(source, sig)
            assertTrue(
                "$sig must inspect hasAnyActiveEditorComposing() to prevent orphaned SPAN_COMPOSING",
                body.contains("hasAnyActiveEditorComposing()"),
            )
        }
        val onFinishInputBody = extractFunctionBody(source, "override fun onFinishInput(")
        assertTrue(
            "onFinishInput must finish active composing text and clear preedit",
            onFinishInputBody.contains("finishActiveComposingAndClearPreedit()"),
        )
    }

    @Test
    fun qwertySpaceHandlerNeverRecursesBackIntoGenericSpaceHandler() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val body = extractFunctionBody(source, "private fun handleSpaceKeyClickInQWERTY(")
        assertFalse(
            "handleSpaceKeyClickInQWERTY must never call handleSpaceKeyClick(...) " +
                "(causes StackOverflowError on blank Custom Romaji input)",
            body.contains("handleSpaceKeyClick("),
        )
    }

    @Test
    fun flickKeyboardViewTracksCursorPointerIdAndSeedsInitialCoordinates() {
        val source = resolveFile(
            "custom_keyboard/src/main/java/com/kazumaproject/custom_keyboard/view/FlickKeyboardView.kt",
        ).readText()

        val setCursorModeBody = extractFunctionBody(source, "fun setCursorMode(enabled: Boolean)")
        assertTrue(
            "setCursorMode must seed cursorPointerId from active touch pointer",
            setCursorModeBody.contains("cursorPointerId = lastNonIndependentPointerId"),
        )
        assertTrue(
            "setCursorMode must seed cursorInitialX/Y to avoid initial jump on first move",
            setCursorModeBody.contains("cursorInitialX = lastNonIndependentTouchX") &&
                setCursorModeBody.contains("cursorInitialY = lastNonIndependentTouchY"),
        )
        assertTrue(
            "FlickKeyboardView must ignore non-active pointer UP events during cursor mode",
            source.contains("pointerId != cursorPointerId") &&
                source.contains("event.getPointerId(event.actionIndex) != cursorPointerId"),
        )
        val cancelTrackedBody = extractFunctionBody(source, "private fun cancelTrackedTouchState()")
        assertTrue(
            "cancelTrackedTouchState must reset isCursorMode and cursorPointerId on hide/detach",
            cancelTrackedBody.contains("isCursorMode = false") &&
                cancelTrackedBody.contains("cursorPointerId = null"),
        )
    }

    @Test
    fun bunsetsuAndNativeCancelRevisionAndPasswordInvariantsHold() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val queryCoreBody = extractFunctionBody(source, "private suspend fun queryKanaKanjiCore(")
        assertTrue(
            "queryKanaKanjiCore must use currentConversionCancelRevision() so advanceCancelRevision() never causes self-cancellation",
            queryCoreBody.contains("currentConversionCancelRevision()") &&
                !queryCoreBody.contains("candidateRefreshCoordinator.requests.value.cancelRevision"),
        )

        val livePreviewBody = extractFunctionBody(source, "private suspend fun tryApplyInstantLiveConversionPreview(")
        assertTrue(
            "tryApplyInstantLiveConversionPreview must use currentConversionCancelRevision()",
            livePreviewBody.contains("currentConversionCancelRevision()") &&
                !livePreviewBody.contains("candidateRefreshCoordinator.requests.value.cancelRevision"),
        )

        val shouldUseBunsetsuBody = extractFunctionBody(source, "private fun shouldUseBunsetsuCursorMoveSession()")
        assertTrue(
            "shouldUseBunsetsuCursorMoveSession must respect suppressSuggestions and passwordTypes",
            shouldUseBunsetsuBody.contains("!suppressSuggestions") &&
                shouldUseBunsetsuBody.contains("currentInputType !in passwordTypes"),
        )

        val onWindowHiddenBody = extractFunctionBody(source, "override fun onWindowHidden()")
        assertTrue(
            "onWindowHidden must use finishActiveComposingAndClearPreedit to preserve deferred live text and unwritten tail",
            onWindowHiddenBody.contains("finishActiveComposingAndClearPreedit(") &&
                onWindowHiddenBody.contains("clearStaleCommitSelectionSuppression()"),
        )

        val setSuggestionComposingBody = extractFunctionBody(source, "private fun setSuggestionComposingText(")
        assertFalse(
            "setSuggestionComposingText must never commit or clear preedit/tail via finishInputEnterKey()",
            setSuggestionComposingBody.contains("finishInputEnterKey("),
        )
    }

    @Test
    fun fullscreenCandidateExpansionNeverHidesTopSuggestionRecyclerView() {
        val source = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()

        val syncVoiceBarBody = extractFunctionBody(source, "private fun syncVoiceBarSuggestionVisibility()")
        assertTrue(
            "syncVoiceBarSuggestionVisibility must delegate strip visibility to shouldShowSuggestionRecyclerView",
            syncVoiceBarBody.contains("shouldShowSuggestionRecyclerView(") &&
                syncVoiceBarBody.contains("shouldHideCandidateStripForVoiceBar("),
        )
        assertFalse(
            "syncVoiceBarSuggestionVisibility must never read suggestionViewStatus.value to gate suggestionRecyclerView visibility (false means fullscreen expanded)",
            Regex("""(?<!_)suggestionViewStatus\.value""").containsMatchIn(syncVoiceBarBody),
        )
        assertFalse(
            "IMEService must never directly bind suggestionRecyclerView.isVisible to suggestionViewStatus.value",
            source.contains("suggestionRecyclerView.isVisible = suggestionViewStatus.value"),
        )
    }

    @Test
    fun keyVibrationNeverCallsUnattributedVibratorManagerAndClearsFeedbackCallbacksOnTeardown() {
        val imeSource = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()
        val controllerSource = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/feedback/KeyVibrationFeedbackController.kt",
        ).readText()
        val feverSource = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/fever/FeverFeedback.kt",
        ).readText()

        val unattributedCallRegex = Regex("""\.vibrate\(\s*[A-Za-z0-9_]+\s*\)""")
        assertFalse(
            "IMEService.kt must not call 1-arg unattributed VibratorManager/Vibrator.vibrate(effect)",
            unattributedCallRegex.containsMatchIn(imeSource),
        )
        assertFalse(
            "KeyVibrationFeedbackController.kt must always pass explicit VibrationAttributes/AudioAttributes",
            unattributedCallRegex.containsMatchIn(controllerSource),
        )
        assertFalse(
            "FeverFeedback.kt must always pass explicit VibrationAttributes/AudioAttributes",
            unattributedCallRegex.containsMatchIn(feverSource),
        )
        assertTrue(
            "KeyVibrationFeedbackController must specify VibrationAttributes.USAGE_TOUCH across API 31+ (Build.VERSION_CODES.S)",
            controllerSource.contains("VibrationAttributes.USAGE_TOUCH") &&
                controllerSource.contains("Build.VERSION_CODES.S"),
        )

        val teardownBody = extractFunctionBody(imeSource, "private fun teardownKeyboardViews(")
        assertTrue(
            "teardownKeyboardViews must clear voiceView listeners and morseView callbacks to prevent IMEService/View leaks",
            teardownBody.contains("voiceViewOrNull?.listener = null") &&
                teardownBody.contains("voiceViewFloating.listener = null") &&
                teardownBody.contains("morseViewOrNull?.clearCallbacks()") &&
                teardownBody.contains("morseViewFloating.clearCallbacks()"),
        )

        val onWindowShownBody = extractFunctionBody(imeSource, "override fun onWindowShown()")
        assertTrue(
            "onWindowShown must invalidate keyVibrationFeedbackController snapshot cache for Quick Settings changes",
            onWindowShownBody.contains("keyVibrationFeedbackController.invalidateSnapshotCache()"),
        )

        val stopSplitBody = extractFunctionBody(imeSource, "private fun stopSplitKeyboard(")
        assertTrue(
            "stopSplitKeyboard must clear split voiceView listeners and morseView callbacks",
            stopSplitBody.contains("it.binding.voiceViewFloating.listener = null") &&
                stopSplitBody.contains("it.binding.morseViewFloating.clearCallbacks()"),
        )
    }

    @Test
    fun cursorLongPressFlagsAreAlwaysSetBeforeLaunchingRepeatLoops() {
        val lines = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readLines()
        val violations = mutableListOf<String>()

        for (i in 0 until lines.lastIndex) {
            val current = lines[i].trim()
            val next = lines[i + 1].trim()
            if (current == "handleLeftLongPress()" && next == "leftCursorKeyLongKeyPressed.set(true)") {
                violations.add("Line ${i + 1}: handleLeftLongPress() called before leftCursorKeyLongKeyPressed.set(true)")
            }
            if (current == "handleRightLongPress()" && next == "rightCursorKeyLongKeyPressed.set(true)") {
                violations.add("Line ${i + 1}: handleRightLongPress() called before rightCursorKeyLongKeyPressed.set(true)")
            }
        }

        assertTrue(
            "Found cursor long-press handlers launching async loop before arming press flag:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
