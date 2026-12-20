package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Looper
import android.text.SpannableString
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.learning.LearningStrength
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PasswordComposingInputRegressionTest {

    private class FakeEditorState {
        var beforeCursor: String = ""
        var afterCursor: String = ""
        var composing: CharSequence = ""
        val sentKeyEvents = mutableListOf<KeyEvent>()

        fun fullText(): String = beforeCursor + composing.toString() + afterCursor

        fun createConnection(): InputConnection = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                composing = inv.getArgument<CharSequence?>(0) ?: ""
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                beforeCursor += composing.toString()
                composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                val newCursorPos = inv.getArgument<Int>(1)
                composing = ""
                if (newCursorPos > 0) {
                    beforeCursor += text.toString()
                } else {
                    afterCursor = text.toString() + afterCursor
                }
                true
            }.whenever(ic).commitText(any(), any())
            doAnswer { inv ->
                val event = inv.getArgument<KeyEvent>(0)
                sentKeyEvents.add(event)
                if (event.action == KeyEvent.ACTION_UP && event.unicodeChar != 0) {
                    beforeCursor += event.unicodeChar.toChar()
                }
                true
            }.whenever(ic).sendKeyEvent(any())
            doAnswer { inv ->
                beforeCursor.takeLast(inv.getArgument<Int>(0))
            }.whenever(ic).getTextBeforeCursor(any(), any())
            doAnswer { inv ->
                afterCursor.take(inv.getArgument<Int>(0))
            }.whenever(ic).getTextAfterCursor(any(), any())
        }
    }

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
    private val editorState = FakeEditorState()
    private val editor = editorState.createConnection()

    private val service = spy(IMEService().also {
        Reflect.callInstanceMethod<Unit>(
            it,
            "attachBaseContext",
            ClassParameter.from(Context::class.java, context),
        )
        AppPreference.init(context)
        it.appPreference = AppPreference
        it.zenzRuntimeClient = mock()
        Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
        Reflect.setField(it, "isLiveConversionEnable", false)
        Reflect.setField(it, "tenkeyShowIMEButtonPreference", true)
        Reflect.setField(it, "delayTime", 500)
    }).also { spied ->
        doReturn(mock<android.app.Dialog>()).whenever(spied).window
        doReturn(EditorInfo().apply { inputType = 1 }).`when`(spied).getCurrentInputEditorInfo()
        doReturn(editor).`when`(spied).getCurrentInputConnection()
        Reflect.setField(
            spied,
            "composingTextArbiter",
            ComposingTextArbiter(
                writeComposingText = { text, cursorPosition ->
                    Reflect.callInstanceMethod<Boolean>(
                        spied,
                        "writeTrackedComposingText",
                        ClassParameter.from(CharSequence::class.java, text),
                        ClassParameter.from(Int::class.javaPrimitiveType, cursorPosition),
                    )
                },
                finishComposingText = {
                    val finished = editor.finishComposingText()
                    if (finished) Reflect.setField(spied, "cursorWrittenComposing", null)
                    finished
                },
                copyText = { text -> SpannableString(text) },
            ),
        )
    }

    private val binding = MainLayoutBinding.inflate(LayoutInflater.from(context)).also {
        activity.setContentView(it.root)
        Reflect.setField(service, "mainLayoutBinding", it)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Default
    }

    private val tenKey = binding.inflateKeyboardView().also { it.isVisible = true }

    private fun drawableResId(drawable: Drawable?): Int = when (drawable) {
        is KeyboardFontGlyphDrawable -> drawable.resourceId
        null -> 0
        else -> shadowOf(drawable).createdFromResId
    }

    private val inputFlow: MutableStateFlow<String> = Reflect.getField(service, "_inputString")
    private val tailRef: AtomicReference<String> = Reflect.getField(service, "stringInTail")
    private var collectorScope: CoroutineScope? = null

    @After
    fun tearDown() {
        collectorScope?.cancel()
        collectorScope = null
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    private fun startImmediateInputCollector() {
        collectorScope?.cancel()
        collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            scope.launch {
                inputFlow.collect { string ->
                    Reflect.callInstanceMethod<Unit>(
                        service,
                        "processInputString",
                        ClassParameter.from(String::class.java, string),
                        ClassParameter.from(MainLayoutBinding::class.java, binding),
                    )
                }
            }
        }
    }

    private fun configurePasswordSession(
        inputType: InputTypeForIME = InputTypeForIME.TextPassword,
        hideCandidates: Boolean = true,
        allowCompose: Boolean = true,
        flickOnly: Boolean = true,
        inputMode: InputMode = InputMode.ModeEnglish,
    ) {
        Reflect.setField(service, "currentInputType", inputType)
        Reflect.setField(service, "showCandidateInPasswordPreference", hideCandidates)
        Reflect.setField(service, "passwordComposePreference", allowCompose)
        Reflect.setField(service, "suppressSuggestions", hideCandidates)
        Reflect.setField(service, "isFlickOnlyMode", flickOnly)
        Reflect.setField(service, "currentInputModeForSession", inputMode)
        Reflect.getField<AtomicBoolean>(service, "isContinuousTapInputEnabled").set(false)
        Reflect.getField<AtomicBoolean>(service, "lastFlickConvertedNextHiragana").set(false)
        Reflect.getField<MutableStateFlow<InputMode>>(tenKey, "_currentInputMode").value = inputMode
    }

    private fun sendTap(c: Char) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "sendCharTap",
            ClassParameter.from(Char::class.javaPrimitiveType, c),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
        )
    }

    private fun sendFlick(c: Char) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "sendCharFlick",
            ClassParameter.from(Char::class.javaPrimitiveType, c),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
        )
    }

    private fun handleFlickChar(c: Char) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleFlick",
            ClassParameter.from(Char::class.javaObjectType, c),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
    }

    private fun handleTapChar(c: Char) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTap",
            ClassParameter.from(Char::class.javaObjectType, c),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
    }

    private fun tapEnglishCaseToggle() {
        Reflect.callInstanceMethod<Unit>(
            service,
            "smallBigLetterConversionEnglish",
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(String::class.java, inputFlow.value),
        )
    }

    private fun smallLetterButton(): AppCompatImageButton =
        tenKey.findViewById(com.kazumaproject.tenkey.R.id.key_small_letter)

    private fun spaceButton(): AppCompatImageButton =
        tenKey.findViewById(com.kazumaproject.tenkey.R.id.key_space)

    private fun enterButton(): AppCompatImageButton =
        tenKey.findViewById(com.kazumaproject.tenkey.R.id.key_enter)

    @Test
    fun passwordComposeEnabledAllowsUppercaseCaseToggleAndUpdatesTenkeyIconsWhileHidingCandidates() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = true,
            inputMode = InputMode.ModeEnglish,
        )

        sendTap('a')
        assertEquals("a", inputFlow.value)
        assertEquals("a", editorState.composing.toString())
        assertEquals(com.kazumaproject.core.R.drawable.english_small, drawableResId(smallLetterButton().drawable))
        assertEquals(com.kazumaproject.core.R.drawable.baseline_keyboard_return_24, drawableResId(enterButton().drawable))
        assertEquals(com.kazumaproject.core.R.drawable.baseline_space_bar_24, drawableResId(spaceButton().drawable))

        tapEnglishCaseToggle()
        assertEquals("A", inputFlow.value)
        assertEquals("A", editorState.composing.toString())
        assertEquals(com.kazumaproject.core.R.drawable.english_small, drawableResId(smallLetterButton().drawable))

        sendFlick('b')
        assertEquals("Ab", inputFlow.value)
        assertEquals("Ab", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("", inputFlow.value)
        assertEquals("", editorState.composing.toString())
        assertEquals("Ab", editorState.fullText())
        assertEquals(com.kazumaproject.core.R.drawable.language_24dp, drawableResId(smallLetterButton().drawable))
        assertTrue(Reflect.getField<Boolean>(service, "suppressSuggestions"))
        assertNull(Reflect.getField<String?>(service, "pendingZeroQueryKeyAfterCommit"))
    }

    @Test
    fun passwordComposeEnabledSupportsMultiTapToggleAndRightCursorBoundary() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextWebPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )

        // Multi-tap cycling on the ABC key: a -> b -> c -> A
        sendTap('a')
        assertEquals("a", inputFlow.value)
        sendTap('a')
        assertEquals("b", inputFlow.value)
        sendTap('a')
        assertEquals("c", inputFlow.value)
        sendTap('a')
        assertEquals("A", inputFlow.value)
        assertEquals("A", editorState.composing.toString())

        // Right cursor advances toggle boundary so tapping 'a' again appends instead of cycling.
        Reflect.callInstanceMethod<Unit>(
            service,
            "actionInRightKeyPressed",
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        sendTap('a')
        assertEquals("Aa", inputFlow.value)
        tapEnglishCaseToggle()
        assertEquals("AA", inputFlow.value)

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("AA", editorState.fullText())
    }

    @Test
    fun passwordComposeEnabledSupportsJapaneseDakutenWithoutShowingConvertSpaceIcon() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextVisiblePassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeJapanese,
        )

        sendTap('か')
        assertEquals("か", inputFlow.value)
        assertEquals(com.kazumaproject.core.R.drawable.kana_small, drawableResId(smallLetterButton().drawable))
        assertEquals(com.kazumaproject.core.R.drawable.baseline_space_bar_24, drawableResId(spaceButton().drawable))
        assertEquals(com.kazumaproject.core.R.drawable.baseline_keyboard_return_24, drawableResId(enterButton().drawable))

        Reflect.callInstanceMethod<Unit>(
            service,
            "dakutenSmallLetter",
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(String::class.java, inputFlow.value),
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
        )
        assertEquals("が", inputFlow.value)
        assertEquals("が", editorState.composing.toString())
        assertEquals(com.kazumaproject.core.R.drawable.baseline_space_bar_24, drawableResId(spaceButton().drawable))
    }

    @Test
    fun passwordComposeDisabledKeepsDirectCommitBehaviorForTapAndFlick() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = false,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )

        sendTap('a')
        sendFlick('b')
        assertEquals("", inputFlow.value)
        assertEquals("", editorState.composing.toString())
        assertEquals("ab", editorState.fullText())
    }

    @Test
    fun numberPasswordRemainsDirectCommitEvenWhenPasswordComposeIsEnabled() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.NumberPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeNumber,
        )

        sendTap('1')
        sendFlick('2')
        assertEquals("", inputFlow.value)
        assertEquals("", editorState.composing.toString())
        assertTrue(editorState.sentKeyEvents.any { it.keyCode == KeyEvent.KEYCODE_1 })
        assertTrue(editorState.sentKeyEvents.any { it.keyCode == KeyEvent.KEYCODE_2 })
    }

    @Test
    fun showingPasswordCandidatesIgnoresChildComposeSettingAndSupportsMultiTapToggle() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = false,
            allowCompose = false,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )

        sendTap('a')
        sendTap('a')
        sendTap('a')
        sendTap('a')
        assertEquals("A", inputFlow.value)
        assertFalse(Reflect.getField<Boolean>(service, "suppressSuggestions"))
    }

    @Test
    fun sumirePasswordComposeAllowsCaseToggleAndUpdatesEnterKeyToConfirm() {
        startImmediateInputCollector()
        val customView = binding.inflateCustomLayoutDefault().also { it.isVisible = true }
        tenKey.isVisible = false
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )

        Reflect.callInstanceMethod<Unit>(
            service,
            "handleOnKeyForSumire",
            ClassParameter.from(String::class.java, "a"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertEquals("a", inputFlow.value)
        assertEquals(5, Reflect.getField<Int>(service, "currentEnterKeyIndex"))
        assertTrue(customView.isVisible)

        Reflect.callInstanceMethod<Unit>(service, "dakutenSmallActionForSumire")
        assertEquals("A", inputFlow.value)
        assertEquals("A", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("A", editorState.fullText())
        assertEquals("", inputFlow.value)
        assertEquals(
            Reflect.callInstanceMethod<Int>(service, "editorEnterKeyStateIndex"),
            Reflect.getField<Int>(service, "currentEnterKeyIndex"),
        )
    }

    @Test
    fun flickOnlyPasswordComposeNeverTogglesRepeatedTapsOrFlicks() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = true,
            inputMode = InputMode.ModeEnglish,
        )

        handleTapChar('a')
        handleTapChar('a')
        assertEquals("aa", inputFlow.value)

        handleFlickChar('b')
        handleFlickChar('b')
        assertEquals("aabb", inputFlow.value)

        tapEnglishCaseToggle()
        assertEquals("aabB", inputFlow.value)

        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("aabB", editorState.fullText())
    }

    @Test
    fun toggleModeFlickInputDoesNotTogglePreviousOrNextTapInPasswordField() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )

        // Flicking 'b' then tapping 'a' must append "ba" rather than toggling 'b' to 'c'.
        handleFlickChar('b')
        assertEquals("b", inputFlow.value)
        handleTapChar('a')
        assertEquals("ba", inputFlow.value)

        // Flicking 'b' twice must always append rather than toggle.
        handleFlickChar('b')
        handleFlickChar('b')
        assertEquals("babb", inputFlow.value)

        // Flicking 'b' -> a/A ('B') -> tapping 'a' must also append "Ba" without toggling 'B'.
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        handleFlickChar('b')
        tapEnglishCaseToggle()
        assertEquals("B", inputFlow.value)
        handleTapChar('a')
        assertEquals("Ba", inputFlow.value)
    }

    @Test
    fun deferredDeleteLongPressInPasswordRestoresEnglishSmallLetterIcon() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = true,
            inputMode = InputMode.ModeEnglish,
        )

        handleTapChar('a')
        handleTapChar('b')
        handleFlickChar('1')
        assertEquals("ab1", inputFlow.value)
        assertEquals(com.kazumaproject.core.R.drawable.language_24dp, drawableResId(smallLetterButton().drawable))

        // Simulate deferred delete long-press removing '1' so the trailing char becomes 'b'.
        val gate = Reflect.getField<Any>(service, "deleteLongPressConversionGate")
        Reflect.callInstanceMethod<Boolean>(gate, "beginRepeat")
        Reflect.callInstanceMethod<Unit>(
            service,
            "deleteStringCommon",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
        assertEquals("ab", inputFlow.value)
        assertEquals("ab", editorState.composing.toString())
        assertEquals(com.kazumaproject.core.R.drawable.english_small, drawableResId(smallLetterButton().drawable))
        Reflect.callInstanceMethod<Any?>(
            gate,
            "finishRepeat",
            ClassParameter.from(String::class.java, inputFlow.value),
        )
    }

    @Test
    fun passwordFieldsNeverRecordLearningZeroQueryOrDeleteUndoHistory() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = false,
            inputMode = InputMode.ModeEnglish,
        )
        Reflect.setField(service, "isLearnDictionaryMode", true)
        Reflect.setField(service, "learningStrength", LearningStrength.DEFAULT_FRESH_INSTALL)
        Reflect.setField(service, "isPrivateMode", false)
        Reflect.setField(service, "learningPausedForSession", false)
        AppPreference.undo_enable_preference = true

        assertFalse(Reflect.callInstanceMethod<Boolean>(service, "isLearningWriteEnabled"))

        sendTap('a')
        sendFlick('b')
        Reflect.callInstanceMethod<Unit>(service, "finishInputEnterKey")
        assertEquals("ab", editorState.fullText())

        // Deleting committed text in a password field must not record into EditHistoryBuffer.
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, ""),
            ClassParameter.from(List::class.java, emptyList<Any>()),
        )
        val deletedBuffer = Reflect.getField<Any>(service, "deletedBuffer")
        assertFalse(Reflect.callInstanceMethod<Boolean>(deletedBuffer, "isNotEmpty"))
        assertNull(Reflect.getField<String?>(service, "pendingZeroQueryKeyAfterCommit"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", tailRef.get())
    }

    @Test
    fun runtimePreferenceToggleToDirectCommitSafelyFinishesActivePasswordComposition() {
        startImmediateInputCollector()
        configurePasswordSession(
            inputType = InputTypeForIME.TextPassword,
            hideCandidates = true,
            allowCompose = true,
            flickOnly = true,
            inputMode = InputMode.ModeEnglish,
        )
        AppPreference.show_candidates_password = true
        AppPreference.show_candidates_password_compose = true

        handleTapChar('a')
        tapEnglishCaseToggle()
        assertEquals("A", inputFlow.value)
        assertEquals("A", editorState.composing.toString())

        // User disables password_compose_preference while a password composition is active.
        AppPreference.show_candidates_password_compose = false
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")

        assertEquals("", inputFlow.value)
        assertEquals("", editorState.composing.toString())
        assertEquals("A", editorState.fullText())

        // Subsequent input commits directly without re-entering composing.
        handleTapChar('b')
        assertEquals("", inputFlow.value)
        assertEquals("", editorState.composing.toString())
        assertEquals("Ab", editorState.fullText())
    }
}
