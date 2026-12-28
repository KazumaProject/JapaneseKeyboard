package com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit

import android.os.Handler
import android.os.Looper
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommittedPreeditIntegrationAndLeakTest {

    private class FakeEditorInputConnection(
        initialText: String = "",
        initialCursor: Int = initialText.length,
        var windowStartOffset: Int = 0,
        var partialStartOffset: Int = -1,
        var returnNullExtracted: Boolean = false,
    ) : InputConnectionWrapper(null, true) {
        val buffer = StringBuilder(initialText)
        var selStart = initialCursor
        var selEnd = initialCursor
        var composingStart = -1
        var composingEnd = -1
        var setComposingTextCalls = 0
        var commitCalls = 0
        var batchDepth = 0

        override fun beginBatchEdit(): Boolean {
            batchDepth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            if (batchDepth > 0) batchDepth--
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            setComposingTextCalls++
            return true
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            val s = minOf(start, end).coerceIn(0, buffer.length)
            val e = maxOf(start, end).coerceIn(0, buffer.length)
            composingStart = s
            composingEnd = e
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            commitCalls++
            val replacement = text?.toString().orEmpty()
            val start: Int
            val end: Int
            if (composingStart >= 0 && composingEnd >= composingStart) {
                start = composingStart.coerceIn(0, buffer.length)
                end = composingEnd.coerceIn(start, buffer.length)
                composingStart = -1
                composingEnd = -1
            } else {
                start = minOf(selStart, selEnd).coerceIn(0, buffer.length)
                end = maxOf(selStart, selEnd).coerceIn(start, buffer.length)
            }
            buffer.replace(start, end, replacement)
            val cursor = if (newCursorPosition > 0) {
                start + replacement.length + newCursorPosition - 1
            } else {
                start + newCursorPosition
            }.coerceIn(0, buffer.length)
            selStart = cursor
            selEnd = cursor
            return true
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            selStart = start.coerceIn(0, buffer.length)
            selEnd = end.coerceIn(0, buffer.length)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val start = (minOf(selStart, selEnd) - beforeLength).coerceAtLeast(0)
            val end = (maxOf(selStart, selEnd) + afterLength).coerceAtMost(buffer.length)
            buffer.delete(start, end)
            selStart = start
            selEnd = start
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
            val cursor = minOf(selStart, selEnd).coerceIn(0, buffer.length)
            return buffer.substring((cursor - n).coerceAtLeast(0), cursor)
        }

        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
            val cursor = maxOf(selStart, selEnd).coerceIn(0, buffer.length)
            return buffer.substring(cursor, (cursor + n).coerceAtMost(buffer.length))
        }

        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
            if (returnNullExtracted) return null
            val windowText = buffer.substring(windowStartOffset.coerceIn(0, buffer.length))
            return ExtractedText().apply {
                text = windowText
                startOffset = windowStartOffset
                partialStartOffset = this@FakeEditorInputConnection.partialStartOffset
                selectionStart = selStart - windowStartOffset
                selectionEnd = selEnd - windowStartOffset
            }
        }
    }

    @Test
    fun bridgeValidatesWindowedExtractedTextAndHandlesNullConnection() {
        var active: FakeEditorInputConnection? = null
        val bridge = InputConnectionCommittedPreeditBridge { active }
        assertNull(bridge.getExtractedCursorRange())

        val editor = FakeEditorInputConnection(
            initialText = "0123456789あいう",
            initialCursor = 12,
            windowStartOffset = 5,
        )
        active = editor
        assertEquals(EditorCursorRange(12, 12), bridge.getExtractedCursorRange())

        // Reversed selection normalizes cleanly.
        editor.selStart = 13
        editor.selEnd = 10
        assertEquals(EditorCursorRange(10, 13), bridge.getExtractedCursorRange())

        // Partial window must be rejected.
        editor.partialStartOffset = 0
        assertNull(bridge.getExtractedCursorRange())
        editor.partialStartOffset = -1

        // Out-of-bounds selection inside window must be rejected.
        editor.selStart = 2
        editor.selEnd = 2
        assertNull(bridge.getExtractedCursorRange())

        // Missing startOffset (-1) must be rejected.
        editor.windowStartOffset = -1
        editor.selStart = 0
        editor.selEnd = 0
        assertNull(bridge.getExtractedCursorRange())
    }

    @Test
    fun schedulerCancelRemovesPendingRunnablesAndPreventsLeak() {
        val handler = Handler(Looper.getMainLooper())
        val scheduler = HandlerCommittedPreeditScheduler(handler)
        var fired = 0
        val handle = scheduler.postDelayed(1_000L) { fired++ }
        handle.cancel()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(0, fired)

        var nowMs = 100L
        val coordinator = CommittedPreeditCoordinator(clockMs = { nowMs }, scheduler = scheduler)
        val editor = FakeEditorInputConnection(initialText = "あいう", initialCursor = 3)
        val bridge = InputConnectionCommittedPreeditBridge { editor }

        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "ここでは", 4))
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "ここで", 3))
        // Simulate intermediate echo at prefix cursor to schedule keep-cursor task.
        coordinator.onSelectionUpdated(bridge, 3, 3, -1, -1)
        // Resetting for a new editor must cancel every scheduled runnable before it fires.
        coordinator.resetForNewEditor()
        val beforeCalls = editor.selStart
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals(beforeCalls, editor.selStart)
        assertFalse(coordinator.isOpen)
    }

    @Test
    fun endToEndTypingCandidateReplaceMidTapExternalCloseAndFallback() {
        var nowMs = 1_000L
        val handler = Handler(Looper.getMainLooper())
        val coordinator = CommittedPreeditCoordinator(
            clockMs = { nowMs },
            scheduler = HandlerCommittedPreeditScheduler(handler),
        )
        val editor = FakeEditorInputConnection(initialText = "前文。", initialCursor = 3)
        val bridge = InputConnectionCommittedPreeditBridge { editor }

        // 1. Live underline-free typing + candidate replacement (no duplication, zero setComposingText).
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "ここではきものをぬぐ"))
        assertEquals("前文。ここではきものをぬぐ", editor.buffer.toString())
        assertEquals(0, editor.setComposingTextCalls)

        coordinator.closeAndCommit(bridge, "ここで履物を脱ぐ")
        assertEquals("前文。ここで履物を脱ぐ", editor.buffer.toString())
        assertFalse(coordinator.isOpen)
        assertEquals(11, editor.selStart)

        // 2. Partial commit with remaining tail leaves cursor right after committed head.
        nowMs += 500L
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "きのうきょう", desiredCursorInText = 3))
        assertEquals("前文。ここで履物を脱ぐきのうきょう", editor.buffer.toString())
        val tap = coordinator.onSelectionUpdated(bridge, 14, 14, -1, -1)
        assertTrue(tap is SelectionEventResult.TapInsideOpenRange || tap is SelectionEventResult.IgnoredOwnEcho)
        coordinator.closeAndCommit(bridge, "昨日", cursorOffsetInFinal = 2)
        assertEquals("前文。ここで履物を脱ぐ昨日", editor.buffer.toString())
        assertEquals(13, editor.selStart)

        // 3. External tap outside open range closes quietly without erasing text.
        nowMs += 500L
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "てすと"))
        val outside = coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)
        assertTrue(outside is SelectionEventResult.ClosedByExternalSelection)
        assertEquals("前文。ここで履物を脱ぐ昨日てすと", editor.buffer.toString())
        assertFalse(coordinator.isOpen)

        // 4. Null ExtractedText triggers automatic fallback to native composing.
        editor.returnNullExtracted = true
        coordinator.resetForNewEditor()
        assertEquals(PreeditWriteResult.FallbackToNative, coordinator.updateOpenPreedit(bridge, "かな"))
        assertTrue(coordinator.fallbackToNative)

        // 5. External composing region (reconversion) forces fallback cleanly.
        editor.returnNullExtracted = false
        coordinator.resetForNewEditor()
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "かな"))
        coordinator.onExternalComposingRegionRequested()
        assertFalse(coordinator.isOpen)
        assertTrue(coordinator.fallbackToNative)
    }

    @Test
    fun sameLengthDakutenReplacementsAndCandidateReplacePreserveExactTextFromEmptyAndMidText() {
        val steps = listOf(
            "こ",
            "ここ",
            "ここて",
            "ここで",
            "ここでは",
            "ここではき",
            "ここではきも",
            "ここではきもの",
            "ここではきものを",
            "ここではきものをぬ",
            "ここではきものをぬく",
            "ここではきものをぬぐ",
        )
        val candidates = listOf("個々で履物を脱ぐ", "ここで履物を脱ぐ")

        // Case 1: Starting from an empty editor.
        for (candidate in candidates) {
            val handler = Handler(Looper.getMainLooper())
            val coordinator = CommittedPreeditCoordinator(
                clockMs = { 1_000L },
                scheduler = HandlerCommittedPreeditScheduler(handler),
            )
            val editor = FakeEditorInputConnection(initialText = "", initialCursor = 0)
            val bridge = InputConnectionCommittedPreeditBridge { editor }
            coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

            for (step in steps) {
                assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, step))
                assertEquals(step, editor.buffer.toString())
                assertEquals(step.length, editor.selStart)
                coordinator.onSelectionUpdated(bridge, editor.selStart, editor.selEnd, -1, -1)
            }
            coordinator.closeAndCommit(bridge, candidate)
            assertEquals(candidate, editor.buffer.toString())
            assertEquals(candidate.length, editor.selStart)
            assertEquals(0, editor.setComposingTextCalls)
            assertFalse(coordinator.isOpen)
        }

        // Case 2: Inserting at caret 0 before existing text "で履物を脱".
        val handler = Handler(Looper.getMainLooper())
        val coordinator = CommittedPreeditCoordinator(
            clockMs = { 1_000L },
            scheduler = HandlerCommittedPreeditScheduler(handler),
        )
        val suffix = "で履物を脱"
        val editor = FakeEditorInputConnection(initialText = suffix, initialCursor = 0)
        val bridge = InputConnectionCommittedPreeditBridge { editor }
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        for (step in steps) {
            assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, step))
            assertEquals(step + suffix, editor.buffer.toString())
            assertEquals(step.length, editor.selStart)
            coordinator.onSelectionUpdated(bridge, editor.selStart, editor.selEnd, -1, -1)
        }
        val chosen = "ここで履物を脱ぐ"
        coordinator.closeAndCommit(bridge, chosen)
        assertEquals(chosen + suffix, editor.buffer.toString())
        assertEquals(chosen.length, editor.selStart)
        assertEquals(0, editor.setComposingTextCalls)
        assertFalse(coordinator.isOpen)
    }

    @Test
    fun imeServiceLifecycleAndPreferenceContractGuardsAreWired() {
        val candidates = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("../app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        )
        val source = candidates.first { it.exists() }.readText()
        assertNotNull(InputConnection::class.java)
        assertTrue(source.contains("AppPreference.COMMITTED_PREEDIT_INPUT_KEY"))
        assertTrue(source.contains("committedPreeditCoordinator.resetForNewEditor()"))
        assertTrue(source.contains("committedPreeditCoordinator.cancelAllPending()"))
        assertTrue(source.contains("committedPreeditCoordinator.closeWithoutRewrite()"))
        assertTrue(source.contains("committedPreeditCoordinator.isOpen"))
        assertTrue(source.contains("wasCommittedPreeditOpen"))
        assertTrue(source.contains("committedPreeditCoordinator.onExternalComposingRegionRequested()"))
        assertFalse(source.contains("!(cursorPreviewGesture != null && !committedPreeditCoordinator.isOpen)"))
        assertTrue(source.contains("!(cursorNativeComposingRange != null && !committedPreeditCoordinator.isOpen)"))
        assertTrue(source.contains("followPreeditBoundary && !composingTextArbiter.isPreviewVisible() && !isHenkan.get()"))
        assertTrue(source.contains("AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY"))
        assertTrue(source.contains("AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY"))
        assertTrue(source.contains("CommittedPreeditEnterPolicy.shouldDispatchEditorEnterAfterCommit("))
        assertTrue(source.contains("CommittedPreeditEnterPolicy.shouldUseEditorEnterPresentationWhileOpen("))
        assertTrue(source.contains("qwertyViewOrNull?.setOnReturnDownFlickListener(null)"))
        assertTrue(source.contains("qwertyViewFloating.setOnReturnDownFlickListener(null)"))
        assertTrue(source.contains("committedPreeditDeleteHoldActive"))
        assertTrue(source.contains("refreshActiveEnterKeyPresentation()"))
        assertTrue(source.contains("useEditorEnterWhileComposing"))
        val deleteLongPressSection = source.substringAfter("private fun deleteLongPress()")
            .substringBefore("private fun requestFinalDeleteLongPressRefresh()")
        assertTrue(deleteLongPressSection.contains("shouldArmCommittedPreeditDeleteHold()"))
        assertTrue(deleteLongPressSection.contains("committedPreeditDeleteHoldActive = true"))
    }

    @Test
    fun adaptiveAndSplitEnterPresentationRespectEditorEnterWhileComposing() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

        val adaptiveQwerty = com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView(context)
        adaptiveQwerty.romajiMode = true
        adaptiveQwerty.editorEnterLabel = "検索"
        adaptiveQwerty.hasComposingText = true
        adaptiveQwerty.useEditorEnterWhileComposing = true
        assertEquals(
            "検索",
            adaptiveQwerty.resolveKeyLabelForTesting(
                com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets.KEY_ID_ENTER,
            ),
        )
        adaptiveQwerty.useEditorEnterWhileComposing = false
        assertEquals(
            "確定",
            adaptiveQwerty.resolveKeyLabelForTesting(
                com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets.KEY_ID_ENTER,
            ),
        )
        adaptiveQwerty.releaseResources()

        val adaptiveTenKey = com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView(context)
        adaptiveTenKey.hasComposingText = true
        adaptiveTenKey.useEditorEnterWhileComposing = true
        assertEquals(
            "↵",
            adaptiveTenKey.resolveKeyLabelForTesting(
                com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets.KEY_ID_ENTER,
            ),
        )
        adaptiveTenKey.useEditorEnterWhileComposing = false
        assertEquals(
            "確定",
            adaptiveTenKey.resolveKeyLabelForTesting(
                com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets.KEY_ID_ENTER,
            ),
        )
        adaptiveTenKey.releaseResources()

        val editorEnterState = 3
        val withEditorEnter = com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardPresentation.resolve(
            mode = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Sumire,
            inputMode = com.kazumaproject.core.domain.state.InputMode.ModeJapanese,
            text = "あいう",
            hasTail = false,
            converting = false,
            showIme = true,
            editorEnter = editorEnterState,
            useEditorEnterWhileComposing = true,
        )
        assertEquals(editorEnterState, withEditorEnter.enter)
        assertTrue(withEditorEnter.useEditorEnterWhileComposing)

        val withConfirmEnter = com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardPresentation.resolve(
            mode = com.kazumaproject.core.domain.state.TenKeyQWERTYMode.Sumire,
            inputMode = com.kazumaproject.core.domain.state.InputMode.ModeJapanese,
            text = "あいう",
            hasTail = false,
            converting = false,
            showIme = true,
            editorEnter = editorEnterState,
            useEditorEnterWhileComposing = false,
        )
        assertEquals(5, withConfirmEnter.enter)
        assertFalse(withConfirmEnter.useEditorEnterWhileComposing)
    }

    @Test
    fun qwertyAndAdaptiveReturnDownFlickListenersClearCleanlyOnTeardown() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val qwerty = com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView(context)
        var fired = 0
        qwerty.setReturnDownFlickEnabled(true)
        qwerty.setOnReturnDownFlickListener { fired++ }
        val field = com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView::class.java
            .getDeclaredField("onReturnDownFlickListener").apply { isAccessible = true }
        assertNotNull(field.get(qwerty))
        qwerty.setOnReturnDownFlickListener(null)
        assertNull(field.get(qwerty))

        val adaptive = com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView(context)
        adaptive.setReturnDownFlickEnabled(true)
        adaptive.setOnReturnDownFlickListener { fired++ }
        val adaptiveField = com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView::class.java
            .getDeclaredField("onReturnDownFlickListener").apply { isAccessible = true }
        assertNotNull(adaptiveField.get(adaptive))
        adaptive.releaseResources()
        assertNull(adaptiveField.get(adaptive))
        assertEquals(0, fired)
    }

    @Test
    fun midSentenceTypingBeforeTailPreservesCaretWithoutJumpingPastTail() {
        val handler = Handler(Looper.getMainLooper())
        val coordinator = CommittedPreeditCoordinator(
            clockMs = { 1_000L },
            scheduler = HandlerCommittedPreeditScheduler(handler),
        )
        val editor = FakeEditorInputConnection(initialText = "", initialCursor = 0)
        val bridge = InputConnectionCommittedPreeditBridge { editor }
        coordinator.onSelectionUpdated(bridge, 0, 0, -1, -1)

        // Initial sentence, then tap mid-sentence before tail "ぬぐ".
        assertEquals(PreeditWriteResult.Applied, coordinator.updateOpenPreedit(bridge, "ここではきものをぬぐ"))
        coordinator.onSelectionUpdated(bridge, editor.selStart, editor.selEnd, -1, -1)
        editor.selStart = 8
        editor.selEnd = 8
        assertEquals(
            SelectionEventResult.TapInsideOpenRange(8),
            coordinator.onSelectionUpdated(bridge, 8, 8, -1, -1),
        )

        // Typing "あ" before tail "ぬぐ" must place caret at 9 (right before "ぬぐ"), not 11.
        assertEquals(
            PreeditWriteResult.Applied,
            coordinator.updateOpenPreedit(bridge, "ここではきものをあぬぐ", desiredCursorInText = 9),
        )
        assertEquals("ここではきものをあぬぐ", editor.buffer.toString())
        assertEquals(9, editor.selStart)
        assertEquals(0, editor.setComposingTextCalls)
    }
}
