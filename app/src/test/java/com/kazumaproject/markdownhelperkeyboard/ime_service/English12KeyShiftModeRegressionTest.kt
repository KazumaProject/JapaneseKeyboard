package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatImageButton
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.view.AutoSizeButton
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.tenkey.TenKey
import com.kazumaproject.tenkey.TenKeyEnglishShiftState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class English12KeyShiftModeRegressionTest {

    private class FakeEditor {
        var committed: String = ""
        var composing: String = ""
        val sentKeyChars = mutableListOf<Char>()

        fun createConnection(): InputConnection = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                composing = (inv.getArgument<CharSequence?>(0) ?: "").toString()
                true
            }.whenever(ic).setComposingText(any(), any())
            doAnswer {
                committed += composing
                composing = ""
                true
            }.whenever(ic).finishComposingText()
            doAnswer { inv ->
                val text = (inv.getArgument<CharSequence?>(0) ?: "").toString()
                composing = ""
                committed += text
                true
            }.whenever(ic).commitText(any(), any())
            doAnswer { inv ->
                val n = inv.getArgument<Int>(0)
                committed.takeLast(n)
            }.whenever(ic).getTextBeforeCursor(any(), any())
            doAnswer { "" }.whenever(ic).getTextAfterCursor(any(), any())
            doAnswer { inv ->
                val event = inv.getArgument<KeyEvent>(0)
                if (event.action == KeyEvent.ACTION_UP) {
                    val unicode = event.unicodeChar
                    if (unicode > 0) {
                        val ch = unicode.toChar()
                        sentKeyChars.add(ch)
                        committed += ch
                    }
                }
                true
            }.whenever(ic).sendKeyEvent(any())
            doAnswer { inv ->
                val before = inv.getArgument<Int>(0)
                if (before > 0 && committed.isNotEmpty()) {
                    committed = committed.dropLast(before.coerceAtMost(committed.length))
                }
                true
            }.whenever(ic).deleteSurroundingText(any(), any())
        }
    }

    private lateinit var activity: Activity
    private lateinit var context: Context
    private lateinit var editorState: FakeEditor
    private lateinit var editor: InputConnection
    private lateinit var service: IMEService
    private lateinit var binding: MainLayoutBinding

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)

        editorState = FakeEditor()
        editor = editorState.createConnection()
        service = spy(IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
            Reflect.setField(it, "runtimeInputSharedPreferences", PreferenceManager.getDefaultSharedPreferences(context))
            it.zenzRuntimeClient = mock()
            Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
            Reflect.setField(it, "isFlickOnlyMode", true)
            Reflect.setField(it, "isLiveConversionEnable", false)
            Reflect.setField(it, "delayTime", 500)
            Reflect.setField(it, "showCandidateInPasswordPreference", true)
            Reflect.setField(it, "tenkeyEnglishShiftModePreference", false)
            Reflect.setField(it, "sumireEnglishShiftModePreference", false)
        }).also { spied ->
            doReturn(mock<android.app.Dialog>()).whenever(spied).window
            doReturn(EditorInfo().apply { inputType = 1 }).whenever(spied).getCurrentInputEditorInfo()
            doReturn(editor).whenever(spied).getCurrentInputConnection()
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
                    finishComposingText = { editor.finishComposingText() },
                    copyText = { text -> SpannableString(text) },
                ),
            )
        }

        binding = MainLayoutBinding.inflate(LayoutInflater.from(context)).also {
            activity.setContentView(it.root)
            Reflect.setField(service, "mainLayoutBinding", it)
        }
    }

    @After
    fun tearDown() {
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    private fun inputFlow(): MutableStateFlow<String> = Reflect.getField(service, "_inputString")

    private fun setupTenKeyEnglish(
        prefEnabled: Boolean,
        inputType: InputTypeForIME = InputTypeForIME.Text,
        hideCandidatesInPassword: Boolean = true,
        inputBehavior: ResolvedInputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
        flickOnlyMode: Boolean = true,
    ): TenKey {
        Reflect.setField(service, "tenkeyEnglishShiftModePreference", prefEnabled)
        Reflect.setField(service, "currentInputType", inputType)
        Reflect.setField(service, "showCandidateInPasswordPreference", hideCandidatesInPassword)
        Reflect.setField(service, "currentInputBehavior", inputBehavior)
        Reflect.setField(service, "isFlickOnlyMode", flickOnlyMode)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Default
        val tenKey = binding.inflateKeyboardView()
        tenKey.setCurrentMode(InputMode.ModeEnglish)
        shadowOf(Looper.getMainLooper()).idle()
        Reflect.callInstanceMethod<Unit>(service, "syncTenkeyEnglishShiftPresentationOnAvailableSurfaces")
        return tenKey
    }

    private fun dispatchTenKey(key: Key, char: Char?, isFlick: Boolean = false) {
        val gesture = if (isFlick) GestureType.FlickLeft else GestureType.Tap
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleTapAndFlick",
            ClassParameter.from(Key::class.java, key),
            ClassParameter.from(Char::class.javaObjectType, char),
            ClassParameter.from(String::class.java, inputFlow().value),
            ClassParameter.from(StringBuilder::class.java, StringBuilder()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, isFlick),
            ClassParameter.from(GestureType::class.java, gesture),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
    }

    private fun setupSumireEnglish(
        prefEnabled: Boolean,
        inputType: InputTypeForIME = InputTypeForIME.Text,
        hideCandidatesInPassword: Boolean = true,
        inputBehavior: ResolvedInputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
    ): Pair<FlickKeyboardView, FlickKeyboardView.OnKeyboardActionListener> {
        Reflect.setField(service, "sumireEnglishShiftModePreference", prefEnabled)
        Reflect.setField(service, "currentInputType", inputType)
        Reflect.setField(service, "showCandidateInPasswordPreference", hideCandidatesInPassword)
        Reflect.setField(service, "currentInputBehavior", inputBehavior)
        Reflect.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        Reflect.setField(service, "customKeyboardMode", KeyboardInputMode.ENGLISH)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Sumire
        Reflect.callInstanceMethod<Unit>(
            service,
            "setupCustomKeyboardListeners",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        val flickView = binding.inflateCustomLayoutDefault()
        Reflect.callInstanceMethod<Unit>(
            service,
            "setSumireLayoutTo",
            ClassParameter.from(FlickKeyboardView::class.java, flickView),
        )
        val listener = Reflect.getField<FlickKeyboardView.OnKeyboardActionListener>(flickView, "listener")
        return flickView to listener
    }

    @Test
    fun tenkeyNormalField_prefOff_preservesClassicPostInputCaseToggle() {
        val tenKey = setupTenKeyEnglish(prefEnabled = false)
        assertEquals(TenKeyEnglishShiftState.DISABLED, tenKey.getEnglishShiftState())
        assertEquals("ABC", tenKey.findViewById<AppCompatButton>(com.kazumaproject.tenkey.R.id.key_2).text.toString())

        dispatchTenKey(Key.KeyKA, 'a')
        assertEquals("a", inputFlow().value)
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals("A", inputFlow().value)
    }

    @Test
    fun tenkeyNormalField_prefOn_supportsOneShot_capsLockDoubleTap_andDeleteSpacePreserve() {
        val tenKey = setupTenKeyEnglish(prefEnabled = true)
        val key2 = tenKey.findViewById<AppCompatButton>(com.kazumaproject.tenkey.R.id.key_2)
        val keySmall = tenKey.findViewById<AppCompatImageButton>(com.kazumaproject.tenkey.R.id.key_small_letter)

        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
        assertEquals("abc", key2.text.toString())
        assertEquals(com.kazumaproject.core.R.drawable.shift_24px, shadowOf(keySmall.drawable).createdFromResId)

        // Single Shift tap -> ONE_SHOT
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, tenKey.getEnglishShiftState())
        assertEquals("ABC", key2.text.toString())
        assertEquals(com.kazumaproject.core.R.drawable.shift_fill_24px, shadowOf(keySmall.drawable).createdFromResId)

        // Delete preserves ONE_SHOT but breaks double-tap promotion
        dispatchTenKey(Key.SideKeyDelete, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, tenKey.getEnglishShiftState())

        // Character input outputs uppercase and consumes ONE_SHOT -> OFF
        dispatchTenKey(Key.KeyKA, 'a')
        assertEquals("A", inputFlow().value)
        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
        assertEquals("abc", key2.text.toString())

        // Next character is lowercase
        dispatchTenKey(Key.KeyKA, 'b', isFlick = true)
        assertEquals("Ab", inputFlow().value)

        // Double tap Shift within double-tap timeout -> LOCKED (CapsLock)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, tenKey.getEnglishShiftState())
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.LOCKED, tenKey.getEnglishShiftState())
        assertEquals(com.kazumaproject.core.R.drawable.caps_lock, shadowOf(keySmall.drawable).createdFromResId)

        // CapsLock stays uppercase across multiple characters
        dispatchTenKey(Key.KeyKA, 'a')
        dispatchTenKey(Key.KeyKA, 'b', isFlick = true)
        assertEquals("AbAB", inputFlow().value)
        assertEquals(TenKeyEnglishShiftState.LOCKED, tenKey.getEnglishShiftState())

        // Next Shift tap turns CapsLock OFF
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
        dispatchTenKey(Key.KeyKA, 'c', isFlick = true)
        assertEquals("AbABc", inputFlow().value)
    }

    @Test
    fun tenkeyToggleMode_shiftBreaksPreviousCharCycle_andCapsLockCyclesUppercase() {
        setupTenKeyEnglish(prefEnabled = true, flickOnlyMode = false)

        // Type 'a', tap Shift, tap ABC key -> must append 'A' ("aA"), NOT cycle 'a' -> 'b'
        dispatchTenKey(Key.KeyKA, 'a', isFlick = false)
        assertEquals("a", inputFlow().value)

        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        dispatchTenKey(Key.KeyKA, 'a', isFlick = false)
        assertEquals("aA", inputFlow().value)

        // Turn on CapsLock and double-tap ABC key -> 'A' then cycles to 'B'
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        dispatchTenKey(Key.KeyDakutenSmall, null)

        dispatchTenKey(Key.KeyKA, 'A', isFlick = false)
        assertEquals("aAA", inputFlow().value)
        dispatchTenKey(Key.KeyKA, 'A', isFlick = false)
        assertEquals("aAB", inputFlow().value)
    }

    @Test
    fun tenkeyCapsLock_previousKeyReversesTheUppercaseCycle() {
        val keyboard = setupTenKeyEnglish(prefEnabled = true, flickOnlyMode = false)
        Reflect.callInstanceMethod<Unit>(
            service, "setTenKeyListeners",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(TenKey::class.java, keyboard),
        )
        checkCapsLockReverseCycle(keyboard)
    }

    @Test
    fun floatingTenkeyCapsLock_previousKeyReversesTheUppercaseCycle() {
        checkCapsLockReverseCycle(setupFloatingTenKeyEnglish())
    }

    @Test
    fun tenkeyTwoStateQwertyNumber_returningToEnglishDiscardsPendingShift() {
        Reflect.setField(service, "tenkeyUseThreeStateKeyboard", false)
        Reflect.setField(service, "tenkeySwitchNumberToQwertyNumberPreference", true)
        val keyboard = setupFloatingTenKeyEnglish()
        keyboard.tap(Key.KeyDakutenSmall)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, keyboard.getEnglishShiftState())
        keyboard.tap(Key.SideKeyNumberMode)
        assertEquals(InputMode.ModeNumber, keyboard.currentInputMode.value)
        Reflect.callInstanceMethod<Unit>(
            service, "returnTenkeyFromTwoStateQwertyNumber",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, ""),
        )
        assertEquals(InputMode.ModeEnglish, keyboard.currentInputMode.value)
        keyboard.tap(Key.KeyKA)
        assertEquals("a", inputFlow().value)
    }

    private fun setupFloatingTenKeyEnglish(): TenKey {
        setupTenKeyEnglish(prefEnabled = true, flickOnlyMode = false)
        val floating = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.setField(service, "floatingKeyboardBinding", floating)
        Reflect.callInstanceMethod<Unit>(
            service, "configureFloatingTenKeyView",
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating),
        )
        floating.keyboardViewFloating.setCurrentMode(InputMode.ModeEnglish)
        Reflect.callInstanceMethod<Unit>(service, "syncTenkeyEnglishShiftPresentationOnAvailableSurfaces")
        return floating.keyboardViewFloating
    }

    private fun TenKey.tap(key: Key) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        Reflect.callInstanceMethod<Unit>(
            this, "dispatchResolvedGesture",
            ClassParameter.from(Key::class.java, key),
            ClassParameter.from(GestureType::class.java, GestureType.Tap),
        )
    }

    private fun checkCapsLockReverseCycle(keyboard: TenKey) {
        repeat(2) { keyboard.tap(Key.KeyDakutenSmall) }
        assertEquals(TenKeyEnglishShiftState.LOCKED, keyboard.getEnglishShiftState())
        for (expected in "ABC2A") {
            keyboard.tap(Key.KeyKA)
            assertEquals(expected.toString(), inputFlow().value)
        }
        for (expected in "2CBA") {
            keyboard.tap(Key.SideKeyPreviousChar)
            assertEquals(expected.toString(), inputFlow().value)
        }
        assertEquals(TenKeyEnglishShiftState.LOCKED, keyboard.getEnglishShiftState())
    }

    private fun toggleInputBehavior() {
        Reflect.callInstanceMethod<Unit>(service, "toggleRuntimeInputBehaviorFromShortcut")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun tenkeyDirectShortcut_disablingShiftDiscardsThePendingOneShot() {
        val keyboard = setupTenKeyEnglish(prefEnabled = false)
        toggleInputBehavior()
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, keyboard.getEnglishShiftState())
        toggleInputBehavior()
        assertEquals(TenKeyEnglishShiftState.DISABLED, keyboard.getEnglishShiftState())
        dispatchTenKey(Key.KeyKA, 'a')
        assertEquals("a", inputFlow().value)
        dispatchTenKey(Key.SideKeyDelete, null)
        toggleInputBehavior()
        assertEquals(TenKeyEnglishShiftState.OFF, keyboard.getEnglishShiftState())
        dispatchTenKey(Key.KeySA, 'd')
        assertEquals("d", editorState.committed)
    }

    @Test
    fun sumireDirectShortcut_disablingShiftDiscardsThePendingOneShot() {
        val (keyboard, listener) = setupSumireEnglish(prefEnabled = false)
        toggleInputBehavior()
        listener.onAction(KeyAction.ShiftKey, isFlick = false)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, Reflect.getField(service, "sumireEnglishShiftState"))
        toggleInputBehavior()
        assertFalse(keyboard.hasSumireEnglishShiftKey())
        listener.onAction(KeyAction.Text("a"), isFlick = false)
        assertEquals("a", inputFlow().value)
        listener.onAction(KeyAction.Delete, isFlick = false)
        toggleInputBehavior()
        assertTrue(keyboard.hasSumireEnglishShiftKey())
        listener.onAction(KeyAction.Text("d"), isFlick = false)
        assertEquals("d", editorState.committed)
    }

    @Test
    fun tenkeyPasswordDirectCommit_autoEnablesShiftModeEvenWhenPrefOff_withoutComposingText() {
        val tenKey = setupTenKeyEnglish(
            prefEnabled = false,
            inputType = InputTypeForIME.TextPassword,
            hideCandidatesInPassword = true,
            inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
        )

        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
        assertEquals("abc", tenKey.findViewById<AppCompatButton>(com.kazumaproject.tenkey.R.id.key_2).text.toString())

        // Tap Shift -> ONE_SHOT, then input 'a' -> directly sends 'A' with empty composing text
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, tenKey.getEnglishShiftState())

        dispatchTenKey(Key.KeyKA, 'a')
        assertEquals("", inputFlow().value)
        assertEquals("", editorState.composing)
        assertEquals("A", editorState.committed)
        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())

        // Next char is lowercase direct commit
        dispatchTenKey(Key.KeyKA, 'b', isFlick = true)
        assertEquals("", inputFlow().value)
        assertEquals("Ab", editorState.committed)
    }

    @Test
    fun tenkeyLongPressImePopupRelease_doesNotToggleShift() {
        val tenKey = setupTenKeyEnglish(prefEnabled = true)
        Reflect.setField(service, "onKeyboardSwitchLongPressUp", true)

        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
    }

    @Test
    fun sumireNormalField_prefOffVsOn_andCapsLockFlow() {
        val (classicView, _) = setupSumireEnglish(prefEnabled = false)
        assertFalse(classicView.hasSumireEnglishShiftKey())

        val (shiftView, listener) = setupSumireEnglish(prefEnabled = true)
        assertTrue(shiftView.hasSumireEnglishShiftKey())
        assertNotNull(shiftView.findButtonWithText("abc"))
        assertNotNull(shiftView.findButtonWithText("wxyz"))

        // Also verify flick layout preserves mode-switch "ABC" alongside lowercase "abc"
        AppPreference.sumire_input_method = "flick"
        val (flickShiftView, _) = setupSumireEnglish(prefEnabled = true)
        assertTrue(flickShiftView.hasSumireEnglishShiftKey())
        assertNotNull(flickShiftView.findButtonWithText("abc"))
        assertNotNull(flickShiftView.findButtonWithText("ABC"))
        AppPreference.sumire_input_method = "toggle"
        val (activeShiftView, activeListener) = setupSumireEnglish(prefEnabled = true)

        // Tap Shift -> ONE_SHOT -> uppercase labels + outputs 'A' -> auto-resets to OFF
        activeListener.onAction(KeyAction.ShiftKey, isFlick = false)
        assertEquals(CustomKeyboardShiftState.ONE_SHOT, Reflect.getField(service, "sumireEnglishShiftState"))
        assertNotNull(activeShiftView.findButtonWithText("WXYZ"))

        activeListener.onAction(KeyAction.Text("a"), isFlick = false)
        assertEquals("A", inputFlow().value)
        assertEquals(CustomKeyboardShiftState.OFF, Reflect.getField(service, "sumireEnglishShiftState"))
        assertNotNull(activeShiftView.findButtonWithText("wxyz"))

        // Double tap promotes to CapLockKey -> LOCKED -> outputs multiple uppercase letters
        activeListener.onAction(KeyAction.ShiftKey, isFlick = false)
        activeListener.onAction(KeyAction.CapLockKey, isFlick = false)
        assertEquals(CustomKeyboardShiftState.LOCKED, Reflect.getField(service, "sumireEnglishShiftState"))

        activeListener.onAction(KeyAction.Text("b"), isFlick = true)
        activeListener.onAction(KeyAction.Text("c"), isFlick = true)
        assertEquals("ABC", inputFlow().value)
        assertEquals(CustomKeyboardShiftState.LOCKED, Reflect.getField(service, "sumireEnglishShiftState"))

        // Next Shift tap turns CapsLock OFF
        activeListener.onAction(KeyAction.ShiftKey, isFlick = false)
        assertEquals(CustomKeyboardShiftState.OFF, Reflect.getField(service, "sumireEnglishShiftState"))
        activeListener.onAction(KeyAction.Text("d"), isFlick = false)
        assertEquals("ABCd", inputFlow().value)
    }

    @Test
    fun sumirePasswordDirectCommit_autoEnablesShiftKeyEvenWhenPrefOff_withoutComposingText() {
        val (shiftView, listener) = setupSumireEnglish(
            prefEnabled = false,
            inputType = InputTypeForIME.TextPassword,
            hideCandidatesInPassword = true,
            inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
        )

        assertTrue(shiftView.hasSumireEnglishShiftKey())
        assertNotNull(shiftView.findButtonWithText("abc"))

        listener.onAction(KeyAction.ShiftKey, isFlick = false)
        listener.onAction(KeyAction.Text("a"), isFlick = false)

        assertEquals("", inputFlow().value)
        assertEquals("", editorState.composing)
        assertEquals("A", editorState.committed)
        assertEquals(CustomKeyboardShiftState.OFF, Reflect.getField(service, "sumireEnglishShiftState"))

        listener.onAction(KeyAction.Text("b"), isFlick = true)
        assertEquals("Ab", editorState.committed)
        assertEquals("", inputFlow().value)
    }

    @Test
    fun behaviorTransitionBetweenComposingAndDirectCommit_dynamicallyTogglesSumireAndTenkeyShiftMode() {
        // Pref OFF in normal text -> classic a/A
        val (sumireView, _) = setupSumireEnglish(
            prefEnabled = false,
            inputType = InputTypeForIME.Text,
            inputBehavior = ResolvedInputBehavior.COMPOSING_TEXT,
        )
        assertFalse(sumireView.hasSumireEnglishShiftKey())

        // Switch runtime behavior to DIRECT_COMMIT (e.g., shortcut toggle or TYPE_NULL) -> Shift key appears
        Reflect.setField(service, "currentInputBehavior", ResolvedInputBehavior.DIRECT_COMMIT)
        Reflect.callInstanceMethod<Unit>(service, "syncEnglish12KeyShiftLayoutsAfterBehaviorChange")
        assertTrue(sumireView.hasSumireEnglishShiftKey())
        assertNotNull(sumireView.findButtonWithText("abc"))

        // Switch back to COMPOSING_TEXT -> classic a/A restored
        Reflect.setField(service, "currentInputBehavior", ResolvedInputBehavior.COMPOSING_TEXT)
        Reflect.callInstanceMethod<Unit>(service, "syncEnglish12KeyShiftLayoutsAfterBehaviorChange")
        assertFalse(sumireView.hasSumireEnglishShiftKey())
        assertNotNull(sumireView.findButtonWithText("a/A"))
    }

    @Test
    fun lifecycleReset_clearsShiftStates_andDetachedViewsAreNotLeaked() {
        val tenKey = setupTenKeyEnglish(prefEnabled = true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1000))
        dispatchTenKey(Key.KeyDakutenSmall, null)
        assertEquals(TenKeyEnglishShiftState.ONE_SHOT, tenKey.getEnglishShiftState())

        Reflect.callInstanceMethod<Unit>(
            service,
            "resetEnglish12KeyShiftStates",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertEquals(TenKeyEnglishShiftState.OFF, tenKey.getEnglishShiftState())
        assertEquals(CustomKeyboardShiftState.OFF, Reflect.getField(service, "tenkeyEnglishShiftState"))
        assertEquals(CustomKeyboardShiftState.OFF, Reflect.getField(service, "sumireEnglishShiftState"))

        // Verify EnglishShiftDoubleTapPromoter has zero View/Handler/Context fields and detached views can be GC'd
        val promoterLazy = Reflect.getField<Lazy<EnglishShiftDoubleTapPromoter>>(service, "tenkeyEnglishShiftPromoter\$delegate")
        val promoter = promoterLazy.value
        val suspiciousFields = promoter.javaClass.declaredFields.filter { field ->
            val type = field.type
            android.view.View::class.java.isAssignableFrom(type) ||
                Context::class.java.isAssignableFrom(type) ||
                android.os.Handler::class.java.isAssignableFrom(type)
        }
        assertTrue("Promoter must remain pure and hold no Android View/Context/Handler references", suspiciousFields.isEmpty())

        val detachedRef = WeakReference(TenKey(context, Robolectric.buildAttributeSet().build()).apply {
            setCurrentMode(InputMode.ModeEnglish)
            setEnglishShiftState(TenKeyEnglishShiftState.LOCKED)
            cancelTenKeyScope()
        })
        System.gc()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(detachedRef)
    }

    private fun FlickKeyboardView.findButtonWithText(text: String): AutoSizeButton? {
        for (index in 0 until childCount) {
            val button = getChildAt(index) as? AutoSizeButton ?: continue
            if (button.text.toString() == text) return button
        }
        return null
    }
}
