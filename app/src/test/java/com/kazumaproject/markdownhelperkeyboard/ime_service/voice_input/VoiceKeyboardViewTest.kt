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
        var consumeDeleteHold = false
        override fun onMicToggleClick() { events += "mic" }
        override fun onLanguageToggleClick() { events += "lang" }
        override fun onLanguageSelected(languageTag: String) { events += "lang_select:$languageTag" }
        override fun onEngineToggleClick() { events += "engine" }
        override fun onSettingsClick() { events += "settings" }
        override fun onUndoClick() { events += "undo" }
        override fun onDeleteLongPress(): Boolean = consumeDeleteHold
        override fun onDeleteStep() { events += "delete" }
        override fun onDeleteLeftFlick() { events += "delete_left" }
        override fun onDeleteUpFlick() { events += "delete_up" }
        override fun onDeleteDownFlick() { events += "delete_down" }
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
        val hapticConstants = mutableListOf<Int>()
        var consumeHaptics = false
        override fun onPerformHapticFeedback(feedbackConstant: Int): Boolean {
            hapticConstants += feedbackConstant
            return consumeHaptics
        }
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

    @Test
    fun heldDeleteStopsRepeatingOnceConversionIsCancelled() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.render(VoiceKeyboardRenderState(readiness = VoiceKeyboardReadiness.Ready))

        fun holdDelete() {
            val down = SystemClock.uptimeMillis()
            fun dispatch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 10f, 10f, 0)
                view.deleteKey.dispatchTouchEvent(event)
                event.recycle()
            }
            dispatch(MotionEvent.ACTION_DOWN)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)
            dispatch(MotionEvent.ACTION_UP)
        }

        listener.consumeDeleteHold = true
        holdDelete()
        assertTrue(listener.events.isEmpty())
        listener.consumeDeleteHold = false
        holdDelete()
        assertTrue(listener.events.size > 1)
        assertTrue(listener.events.all { it == "delete" })
    }

    @Test
    fun deleteKey_leftUpDownFlicksRespectPreferencesAndDoNotEmitSingleDelete() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.setDeleteLeftFlickEnabled(true)
        view.setDeleteUpFlickEnabled(true)
        view.setDeleteDownFlickEnabled(true)
        view.render(VoiceKeyboardRenderState(readiness = VoiceKeyboardReadiness.Ready))

        // Left flick -> delete_left ONLY (no single delete!)
        val t0 = SystemClock.uptimeMillis()
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 120f, 50f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 16, MotionEvent.ACTION_MOVE, 10f, 50f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 32, MotionEvent.ACTION_UP, 10f, 50f, 0))
        assertEquals(listOf("delete_left"), listener.events)

        // Up flick -> delete_up ONLY
        listener.events.clear()
        val t1 = t0 + 100
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 60f, 120f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 16, MotionEvent.ACTION_MOVE, 60f, 10f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 32, MotionEvent.ACTION_UP, 60f, 10f, 0))
        assertEquals(listOf("delete_up"), listener.events)

        // Down flick -> delete_down ONLY
        listener.events.clear()
        val t2 = t1 + 100
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 60f, 10f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 16, MotionEvent.ACTION_MOVE, 60f, 120f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 32, MotionEvent.ACTION_UP, 60f, 120f, 0))
        assertEquals(listOf("delete_down"), listener.events)

        // When left flick is disabled, dragging left must NOT fire delete_left
        listener.events.clear()
        view.setDeleteLeftFlickEnabled(false)
        val t3 = t2 + 100
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t3, t3, MotionEvent.ACTION_DOWN, 120f, 50f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t3, t3 + 16, MotionEvent.ACTION_MOVE, 10f, 50f, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t3, t3 + 32, MotionEvent.ACTION_UP, 10f, 50f, 0))
        assertFalse("Disabled left flick must not fire delete_left", listener.events.contains("delete_left"))
    }

    @Test
    fun deleteKey_flickCrossingThresholdOnlyOnActionUpDispatchesFlickNotSingleDelete() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.setDeleteDownFlickEnabled(true)
        view.setDeleteLeftFlickEnabled(true)
        view.setDeleteUpFlickEnabled(true)
        view.setFlickSensitivityValue(100)
        view.render(VoiceKeyboardRenderState(readiness = VoiceKeyboardReadiness.Ready))

        val density = context.resources.displayMetrics.density
        val startY = 10f * density
        val t0 = SystemClock.uptimeMillis()

        // Down flick: ACTION_MOVE at 24dp (< 28dp threshold), ACTION_UP at 40dp (>= 28dp threshold) -> Undo only
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 60f * density, startY, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 16, MotionEvent.ACTION_MOVE, 60f * density, startY + 24f * density, 0))
        assertTrue("Callback must not fire during ACTION_MOVE", listener.events.isEmpty())
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 32, MotionEvent.ACTION_UP, 60f * density, startY + 40f * density, 0))
        assertEquals(listOf("delete_down"), listener.events)

        // Left flick: ACTION_MOVE at 20dp (< 28dp), ACTION_UP at 40dp -> delete_left only
        listener.events.clear()
        val startX = 120f * density
        val t1 = t0 + 100
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, startX, 50f * density, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 16, MotionEvent.ACTION_MOVE, startX - 20f * density, 50f * density, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 32, MotionEvent.ACTION_UP, startX - 40f * density, 50f * density, 0))
        assertEquals(listOf("delete_left"), listener.events)
    }

    @Test
    fun deleteKey_actionCancelAfterExceedingFlickThresholdFiresNoDeleteCallback() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.setDeleteLeftFlickEnabled(true)
        view.setDeleteUpFlickEnabled(true)
        view.setDeleteDownFlickEnabled(true)
        view.setFlickSensitivityValue(100)
        view.render(VoiceKeyboardRenderState(readiness = VoiceKeyboardReadiness.Ready))

        val density = context.resources.displayMetrics.density
        val startX = 120f * density
        val t0 = SystemClock.uptimeMillis()

        // Move left 35dp (> 28dp threshold), then ACTION_CANCEL -> must NOT fire any callback
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, startX, 50f * density, 0))
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 16, MotionEvent.ACTION_MOVE, startX - 35f * density, 50f * density, 0))
        assertTrue("Callback must not fire prematurely during ACTION_MOVE", listener.events.isEmpty())
        view.deleteKey.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 32, MotionEvent.ACTION_CANCEL, startX - 35f * density, 50f * density, 0))
        assertTrue("Cancelled flick must fire zero delete callbacks, got ${listener.events}", listener.events.isEmpty())

        // Delete icon must be restored back to baseline_backspace_24 after cancel
        val deleteIcon = view.deleteKey.getChildAt(0) as android.widget.ImageView
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_backspace_24,
            org.robolectric.Shadows.shadowOf(deleteIcon.drawable).createdFromResId,
        )
    }

    @Test
    fun specialKeyIcons_useUnifiedKeyboardDrawablesAndDynamicEnterDrawable() {
        val view = VoiceKeyboardView(context)
        val undoIcon = view.undoKey.getChildAt(0) as android.widget.ImageView
        val leftIcon = view.cursorLeftKey.getChildAt(0) as android.widget.ImageView
        val rightIcon = view.cursorRightKey.getChildAt(0) as android.widget.ImageView
        val deleteIcon = view.deleteKey.getChildAt(0) as android.widget.ImageView
        val switchIcon = view.switchKey.getChildAt(0) as android.widget.ImageView
        val enterIcon = view.enterKey.getChildAt(0) as android.widget.ImageView
        val spaceCenterIcon = view.spaceSlideKey.getChildAt(1) as android.widget.ImageView

        assertEquals(
            com.kazumaproject.core.R.drawable.undo_24px,
            org.robolectric.Shadows.shadowOf(undoIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_arrow_left_24,
            org.robolectric.Shadows.shadowOf(leftIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_arrow_right_24,
            org.robolectric.Shadows.shadowOf(rightIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_backspace_24,
            org.robolectric.Shadows.shadowOf(deleteIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.language_24dp,
            org.robolectric.Shadows.shadowOf(switchIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_space_bar_24,
            org.robolectric.Shadows.shadowOf(spaceCenterIcon.drawable).createdFromResId,
        )
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_arrow_right_alt_24,
            org.robolectric.Shadows.shadowOf(enterIcon.drawable).createdFromResId,
        )

        val searchDrawable = androidx.core.content.ContextCompat.getDrawable(
            context,
            com.kazumaproject.core.R.drawable.baseline_search_24,
        )
        view.setEnterDrawable(searchDrawable)
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_search_24,
            org.robolectric.Shadows.shadowOf(enterIcon.drawable).createdFromResId,
        )

        view.setSpaceConversionMode(true)
        assertEquals(
            com.kazumaproject.core.R.drawable.henkan,
            org.robolectric.Shadows.shadowOf(spaceCenterIcon.drawable).createdFromResId,
        )
        assertEquals(
            context.getString(R.string.voice_keyboard_convert_cd),
            view.spaceSlideKey.contentDescription.toString(),
        )

        view.setSpaceConversionMode(false)
        assertEquals(
            com.kazumaproject.core.R.drawable.baseline_space_bar_24,
            org.robolectric.Shadows.shadowOf(spaceCenterIcon.drawable).createdFromResId,
        )
        assertEquals(
            context.getString(R.string.voice_keyboard_space_slide_label),
            view.spaceSlideKey.contentDescription.toString(),
        )
    }

    @Test
    fun setKeyVibrationEnabled_gatesTapAndLongPressHapticsAndDelegatesToListener() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener().apply { consumeHaptics = true }
        view.listener = listener
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                recognitionLanguage = "ja-JP",
                engine = "system",
            ),
        )

        view.setKeyVibrationEnabled(false)
        view.micButton.performClick()
        view.commaKey.performLongClick()
        assertTrue(
            "No haptic callback should fire when keyVibrationEnabled is false",
            listener.hapticConstants.isEmpty(),
        )

        view.setKeyVibrationEnabled(true)
        view.micButton.performClick()
        view.commaKey.performLongClick()
        assertEquals(
            listOf(
                android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                android.view.HapticFeedbackConstants.LONG_PRESS,
            ),
            listener.hapticConstants,
        )
    }

    @Test
    fun optionASplitPillAndInlinePicker_workWithoutPopupOrViewGrowth() {
        val view = VoiceKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                recognitionLanguage = "ja-JP",
                quickLanguages = listOf("ja-JP", "en-US", "ko-KR"),
                showLanguageSelector = true,
            ),
        )

        assertTrue(view.languagePillContainer.isVisible)
        assertEquals("日本語", view.languageChip.text.toString())
        assertTrue(view.deckContentContainer.isVisible)
        assertFalse(view.inlineLanguagePickerContainer.isVisible)

        // Left tap cycles favorite; dropdown tap expands inline picker.
        view.languageChip.performClick()
        assertEquals(listOf("lang"), listener.events)

        view.languageDropdownButton.performClick()
        assertTrue(view.languagePickerExpanded)
        assertFalse(view.deckContentContainer.isVisible)
        assertTrue(view.inlineLanguagePickerContainer.isVisible)

        // First 3 entries in picker must be ★ favorites in order.
        val firstRow = view.languagePickerGrid.getChildAt(0) as android.widget.LinearLayout
        val secondRow = view.languagePickerGrid.getChildAt(1) as android.widget.LinearLayout
        val jaItem = firstRow.getChildAt(0) as android.widget.TextView
        val enItem = firstRow.getChildAt(1) as android.widget.TextView
        val koItem = secondRow.getChildAt(0) as android.widget.TextView
        assertTrue(jaItem.text.toString().startsWith("★ ") && jaItem.text.toString().contains("✓"))
        assertTrue(enItem.text.toString().startsWith("★ "))
        assertTrue(koItem.text.toString().startsWith("★ "))

        // Selecting a language closes picker and emits onLanguageSelected.
        koItem.performClick()
        assertFalse(view.languagePickerExpanded)
        assertTrue(view.deckContentContainer.isVisible)
        assertEquals(listOf("lang", "lang_select:ko-KR"), listener.events)

        // Long-press on languageChip opens picker; Back closes it.
        view.languageChip.performLongClick()
        assertTrue(view.languagePickerExpanded)
        view.languagePickerBackButton.performClick()
        assertFalse(view.languagePickerExpanded)

        // Edit in settings closes picker and invokes onSettingsClick.
        listener.events.clear()
        view.languageDropdownButton.performClick()
        view.languagePickerSettingsButton.performClick()
        assertFalse(view.languagePickerExpanded)
        assertEquals(listOf("settings"), listener.events)

        // Hiding selector hides pill AND auto-closes expanded picker.
        view.languageDropdownButton.performClick()
        assertTrue(view.languagePickerExpanded)
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                recognitionLanguage = "ko-KR",
                showLanguageSelector = false,
            ),
        )
        assertFalse(view.languagePillContainer.isVisible)
        assertFalse(view.languagePickerExpanded)

        // Re-enable, open picker, verify switching-language status & detach cleanup.
        view.render(
            VoiceKeyboardRenderState(
                readiness = VoiceKeyboardReadiness.Ready,
                systemState = SystemVoiceUiState(phase = SystemVoiceInputPhase.PREPARING),
                recognitionLanguage = "ko-KR",
                showLanguageSelector = true,
                isSwitchingLanguage = true,
            ),
        )
        assertEquals(
            context.getString(R.string.voice_input_status_switching_language),
            view.statusText.text.toString(),
        )
        val allTextViewsField = VoiceKeyboardView::class.java.getDeclaredField("allTextViews").apply { isAccessible = true }
        val initialStaticCount = (allTextViewsField.get(view) as List<*>).size
        repeat(5) {
            view.languageDropdownButton.performClick()
            view.render(
                VoiceKeyboardRenderState(
                    readiness = VoiceKeyboardReadiness.Ready,
                    recognitionLanguage = if (it % 2 == 0) "ja-JP" else "en-US",
                    showLanguageSelector = true,
                ),
            )
            view.languagePickerBackButton.performClick()
        }
        assertEquals(
            "Dynamic picker items must not accumulate inside allTextViews",
            initialStaticCount,
            (allTextViewsField.get(view) as List<*>).size,
        )

        view.languageDropdownButton.performClick()
        assertTrue(view.languagePickerExpanded)
        val detach = android.view.View::class.java.getDeclaredMethod("onDetachedFromWindow").apply { isAccessible = true }
        detach.invoke(view)
        assertFalse(view.languagePickerExpanded)
        assertEquals(0, view.languagePickerGrid.childCount)
    }
}
