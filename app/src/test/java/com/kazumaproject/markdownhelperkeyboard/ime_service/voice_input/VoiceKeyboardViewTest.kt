package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceKeyboardViewTest {

    private val context: Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        R.style.Theme_MarkdownKeyboard,
    )

    private class RecordingListener : VoiceKeyboardView.Listener {
        val events = mutableListOf<String>()
        override fun onMicToggleClick() { events += "mic" }
        override fun onLanguageToggleClick() { events += "lang" }
        override fun onEngineToggleClick() { events += "engine" }
        override fun onSettingsClick() { events += "settings" }
        override fun onUndoClick() { events += "undo" }
        override fun onDeleteStep() { events += "delete" }
        override fun onCursorLeftStep() { events += "left" }
        override fun onCursorRightStep() { events += "right" }
        override fun onPunctuationClick(text: String) { events += "punct:$text" }
        override fun onSpaceClick() { events += "space" }
        override fun onCancelClick() { events += "cancel" }
        override fun onEnterClick() { events += "enter" }
        override fun onSwitchKeyboardClick() { events += "switch" }
        override fun onSwitchKeyboardLongClick() { events += "switch_long" }
        override fun onRequestPermissionClick(openSettingsIfDenied: Boolean) {
            events += "perm:$openSettingsIfDenied"
        }
        override fun onSwitchToSystemEngineClick() { events += "switch_system" }
        override fun onSwitchToTextKeyboardClick() { events += "fallback_text" }
    }

    @Test
    fun readyState_dispatchesAllFiveColumnActionsAndLongPresses() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                systemState = SystemVoiceUiState(
                    phase = SystemVoiceInputPhase.LISTENING,
                    rmsNormalized = 0.7f,
                    continuous = true,
                ),
                recognitionLanguage = "ja-JP",
                engine = "system",
                canSwitchEngine = true,
                continuousListeningEnabled = true,
            ),
        )

        assertTrue(view.readyGridContainer.isVisible)
        assertFalse(view.unavailableContainer.isVisible)
        assertTrue(view.engineChip.isVisible)
        assertTrue(view.continuousBadge.isVisible)
        assertEquals(context.getString(R.string.voice_input_status_listening), view.statusText.text.toString())

        view.micButton.performClick()
        view.languageChip.performClick()
        view.engineChip.performClick()
        view.settingsButton.performClick()
        view.undoKey.performClick()
        view.commaKey.performClick()
        view.commaKey.performLongClick()
        view.periodKey.performClick()
        view.periodKey.performLongClick()
        view.switchKey.performClick()
        view.switchKey.performLongClick()
        view.cancelKey.performClick()
        view.enterKey.performClick()

        // Repeatable touch keys emit immediate step on ACTION_DOWN.
        val now = SystemClock.uptimeMillis()
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 10f, 10f, 0))
        view.cursorLeftKey.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        view.cursorLeftKey.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 10f, 10f, 0))
        view.cursorRightKey.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        view.cursorRightKey.dispatchTouchEvent(MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 10f, 10f, 0))

        assertEquals(
            listOf(
                "mic",
                "lang",
                "engine",
                "settings",
                "undo",
                "punct:、",
                "punct:？",
                "punct:。",
                "punct:！",
                "switch",
                "switch_long",
                "cancel",
                "enter",
                "delete",
                "left",
                "right",
            ),
            listener.events,
        )
    }

    @Test
    fun spaceSlideBar_tapInsertsSpaceAndHorizontalDragGlidesCursor() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.render(VoiceKeyboardRenderState(readiness = VoiceKeyboardReadiness.Ready))

        val t0 = SystemClock.uptimeMillis()
        // Tap without drag -> space
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 50f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_UP, 51f, 10f, 0))
        assertEquals(listOf("space"), listener.events)

        listener.events.clear()
        // Horizontal drag right -> multiple cursor right steps, NO space
        val t1 = t0 + 100
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 50f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 15, MotionEvent.ACTION_MOVE, 120f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 30, MotionEvent.ACTION_MOVE, 180f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 45, MotionEvent.ACTION_UP, 180f, 10f, 0))

        assertTrue("Expected right cursor steps, got ${listener.events}", listener.events.contains("right"))
        assertFalse("Glide gesture must not emit space", listener.events.contains("space"))

        listener.events.clear()
        // Horizontal drag left -> cursor left steps, NO space
        val t2 = t1 + 100
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 200f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 15, MotionEvent.ACTION_MOVE, 120f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 30, MotionEvent.ACTION_MOVE, 60f, 10f, 0))
        view.spaceSlideKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 45, MotionEvent.ACTION_UP, 60f, 10f, 0))

        assertTrue("Expected left cursor steps, got ${listener.events}", listener.events.contains("left"))
        assertFalse("Glide gesture must not emit space", listener.events.contains("space"))
    }

    @Test
    fun permissionRequiredAndUnavailableStates_renderInlineRecoveryWithTextFallback() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener

        // 1. Permission required (first time)
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = false),
            ),
        )
        assertFalse(view.readyGridContainer.isVisible)
        assertTrue(view.unavailableContainer.isVisible)
        assertEquals(
            context.getString(R.string.voice_keyboard_perm_action_allow),
            view.unavailablePrimaryButton.text.toString(),
        )
        view.unavailablePrimaryButton.performClick()
        view.unavailableFallbackButton.performClick()
        assertEquals(listOf("perm:false", "fallback_text"), listener.events)

        // 2. Permission permanently denied
        listener.events.clear()
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.PermissionRequired(permanentlyDenied = true),
            ),
        )
        assertEquals(
            context.getString(R.string.voice_keyboard_perm_action_settings),
            view.unavailablePrimaryButton.text.toString(),
        )
        view.unavailablePrimaryButton.performClick()
        assertEquals(listOf("perm:true"), listener.events)

        // 3. System recognizer unavailable
        listener.events.clear()
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.SystemRecognizerUnavailable,
            ),
        )
        view.unavailablePrimaryButton.performClick()
        assertEquals(listOf("settings"), listener.events)

        // 4. AI model missing -> switch to system + settings
        listener.events.clear()
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.AiModelNotConfigured,
            ),
        )
        assertTrue(view.unavailableSecondaryButton.isVisible)
        view.unavailablePrimaryButton.performClick()
        view.unavailableSecondaryButton.performClick()
        assertEquals(listOf("switch_system", "settings"), listener.events)
    }

    @Test
    fun dynamicThemePalettes_applyCleanlyWithoutThrowing() {
        val view = VoiceKeyboardView(context)
        val palettes = listOf(
            CandidatePanelColors(
                background = 0xFFE3E7EE.toInt(),
                candidate = 0xFFFFFFFF.toInt(),
                pressed = 0xFFD6DCE5.toInt(),
                text = 0xFF1A1C1E.toInt(),
                icon = 0xFF1A1C1E.toInt(),
                selection = 0xFF0061A4.toInt(),
                selectionText = 0xFFFFFFFF.toInt(),
            ),
            CandidatePanelColors(
                background = 0xFF111318.toInt(),
                candidate = 0xFF1E222A.toInt(),
                pressed = 0xFF2B303B.toInt(),
                text = 0xFFE2E2E9.toInt(),
                icon = 0xFFE2E2E9.toInt(),
                selection = 0xFFAEC6FF.toInt(),
                selectionText = 0xFF002E69.toInt(),
            ),
        )
        palettes.forEach { panel ->
            val palette = VoiceInputPalette.fromPanelColors(panel)
            view.applyPalette(palette)
            view.renderPreview()
            assertEquals(palette.primaryText, view.statusText.currentTextColor)
            assertEquals(palette.badgeText, view.continuousBadge.currentTextColor)
        }
    }
}
