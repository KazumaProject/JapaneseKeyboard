package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.text.SpannableString
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitSlot
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeepComposingTextOnConversionRegressionTest {

    private class FakeEditorState {
        var beforeCursor: String = ""
        var afterCursor: String = ""
        var composing: CharSequence = ""
        var composingSetCount: Int = 0
        val composingHistory = mutableListOf<String>()

        fun createConnection(): InputConnection = mock<InputConnection>().also { ic ->
            doAnswer { true }.whenever(ic).beginBatchEdit()
            doAnswer { true }.whenever(ic).endBatchEdit()
            doAnswer { inv ->
                val text = inv.getArgument<CharSequence?>(0) ?: ""
                composing = text
                composingSetCount += 1
                composingHistory.add(text.toString())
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
                val n = inv.getArgument<Int>(0)
                beforeCursor.takeLast(n)
            }.whenever(ic).getTextBeforeCursor(any(), any())
            doAnswer { inv ->
                val n = inv.getArgument<Int>(0)
                afterCursor.take(n)
            }.whenever(ic).getTextAfterCursor(any(), any())
        }
    }

    private lateinit var activity: Activity
    private lateinit var context: Context
    private lateinit var editorState: FakeEditorState
    private lateinit var editor: InputConnection
    private lateinit var service: IMEService
    private lateinit var binding: MainLayoutBinding
    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var collectorScope: CoroutineScope

    private val inputFlow get() = Reflect.getField<MutableStateFlow<String>>(service, "_inputString")
    private val tailRef get() = Reflect.getField<AtomicReference<String>>(service, "stringInTail")
    private val isHenkanRef get() = Reflect.getField<AtomicBoolean>(service, "isHenkan")
    private fun highlightedPos(adapter: SuggestionAdapter = suggestionAdapter): Int =
        Reflect.getField(adapter, "highlightedPosition")

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
        editorState = FakeEditorState()
        editor = editorState.createConnection()

        service = spy(IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            it.appPreference = AppPreference
            it.zenzRuntimeClient = mock()
            Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
            Reflect.setField(it, "isFlickOnlyMode", true)
            Reflect.setField(it, "isLiveConversionEnable", false)
            Reflect.setField(it, "bunsetsuSeparation", false)
            Reflect.setField(it, "bunsetsuCursorMove", false)
            Reflect.setField(it, "keepComposingTextOnConversion", false)
            Reflect.setField(it, "delayTime", 500)
            Reflect.setField(it, "isLearnDictionaryMode", false)
            Reflect.setField(
                it,
                "runtimeInputSharedPreferences",
                PreferenceManager.getDefaultSharedPreferences(context),
            )
        }).also { spied ->
            doReturn(mock<android.app.Dialog>()).whenever(spied).window
            doReturn(EditorInfo().apply { inputType = 1 }).`when`(spied).getCurrentInputEditorInfo()
            doReturn(editor).`when`(spied).getCurrentInputConnection()
            Reflect.setField(
                spied,
                "composingTextArbiter",
                com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter(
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

        binding = MainLayoutBinding.inflate(LayoutInflater.from(context)).also {
            activity.setContentView(it.root)
            Reflect.setField(service, "mainLayoutBinding", it)
            Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
                TenKeyQWERTYMode.Default
            Reflect.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        }

        suggestionAdapter = SuggestionAdapter()
        Reflect.setField(service, "suggestionAdapter", suggestionAdapter)
        binding.suggestionRecyclerView.adapter = suggestionAdapter

        collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
    }

    private fun seedPreeditWithCandidates(
        input: String,
        candidates: List<Candidate>,
        tail: String = "",
    ) {
        tailRef.set(tail)
        inputFlow.value = input
        editor.setComposingText(input + tail, 1)
        Reflect.setField(service, "currentCandidateStripInput", input)
        Reflect.setField(service, "currentCandidateStripCandidates", candidates)
        Reflect.setField(service, "currentCandidateStripContent", CandidateStripContent.Candidates(candidates))
        suggestionAdapter.submitContent(CandidateStripContent.Candidates(candidates))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pressSpace(candidates: List<Candidate>, input: String, fromPhysicalKeyboard: Boolean = false) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClick",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(String::class.java, input),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(Boolean::class.javaPrimitiveType, fromPhysicalKeyboard),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pressEnter(candidates: List<Candidate>, input: String) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleNonEmptyInputEnterKey",
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, input),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pressDeleteTap(candidates: List<Candidate>, input: String) {
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, input),
            ClassParameter.from(List::class.java, candidates),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun defaultOffUpdatesComposingTextOnConvertKey() {
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)
        val initialSetCount = editorState.composingSetCount

        pressSpace(candidates, "あさ")

        assertTrue(isHenkanRef.get())
        assertEquals("朝", editorState.composing.toString())
        assertEquals("朝", Reflect.getField<String?>(service, "lastCandidate"))
        assertEquals(initialSetCount + 1, editorState.composingSetCount)
        assertEquals(0, highlightedPos())
    }

    @Test
    fun enabledKeepsComposingTextUnchangedAcrossConvertWrapAndCommitsHighlightedCandidateOnEnter() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
            Candidate(string = "朝まで", type = 9, length = 4u, score = 300),
        )
        seedPreeditWithCandidates("あさ", candidates)
        val initialSetCount = editorState.composingSetCount

        // 1st Convert -> highlights "朝", composingText remains "あさ"
        pressSpace(candidates, "あさ")
        assertTrue(isHenkanRef.get())
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(0, highlightedPos())
        assertEquals("", Reflect.getField<String?>(service, "lastCandidate"))

        // 2nd Convert -> highlights "麻", composingText remains "あさ"
        pressSpace(candidates, "あさ")
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(1, highlightedPos())

        // 3rd Convert -> highlights longer prediction "朝まで", composingText remains "あさ"
        pressSpace(candidates, "あさ")
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(2, highlightedPos())

        // 4th Convert -> wraps around to "朝", composingText still unchanged
        pressSpace(candidates, "あさ")
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(0, highlightedPos())

        // Move back to "朝まで" (2 more presses) and press Enter -> commits "朝まで"
        pressSpace(candidates, "あさ")
        pressSpace(candidates, "あさ")
        assertEquals(2, highlightedPos())

        pressEnter(candidates, "あさ")
        assertEquals("朝まで", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertFalse(isHenkanRef.get())
        assertEquals(RecyclerView.NO_POSITION, highlightedPos())
    }

    @Test
    fun enabledCommitsPartialCandidateAndPreservesRemainingTail() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
        )
        seedPreeditWithCandidates(input = "あさから", candidates = candidates, tail = "です")
        val initialSetCount = editorState.composingSetCount

        pressSpace(candidates, "あさから")
        assertEquals("あさからです", editorState.composing.toString())
        assertEquals("です", tailRef.get())
        assertEquals(initialSetCount, editorState.composingSetCount)

        pressEnter(candidates, "あさから")
        assertEquals("朝", editorState.beforeCursor)
        assertEquals("からです", tailRef.get())
    }

    @Test
    fun enabledCommitsHighlightedCandidateOnNextCharacterAutoCommit() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        pressSpace(candidates, "あさ")
        pressSpace(candidates, "あさ")
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(1, highlightedPos())

        Reflect.callInstanceMethod<Unit>(service, "commitCurrentHenkanForNewInput")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("麻", editorState.beforeCursor)
        assertFalse(isHenkanRef.get())
    }

    @Test
    fun customMultiCharacterAutoCommitUsesSelectionAndKeepsSuffixAndTail() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        Reflect.setField(service, "isCustomKeyboardTwoWordsOutputEnable", true)
        Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value =
            TenKeyQWERTYMode.Custom
        Reflect.callInstanceMethod<Unit>(
            service, "setupCustomKeyboardListeners", ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        val listener = Reflect.getField<FlickKeyboardView.OnKeyboardActionListener>(
            binding.inflateCustomLayoutDefault(), "listener",
        )
        val candidates = listOf(
            Candidate("麻", 5, 2u, 100),
            Candidate("朝", 5, 2u, 200),
        )
        seedPreeditWithCandidates("あさから", candidates, tail = "です")
        repeat(2) { listener.onAction(KeyAction.Convert, false) }
        assertEquals(1, highlightedPos())
        assertEquals("あさからです", editorState.composing.toString())

        listener.onAction(KeyAction.Text("！！"), false)

        assertEquals("朝からです！！", editorState.beforeCursor)
        assertEquals("", inputFlow.value)
        assertEquals("", tailRef.get())
        assertFalse(isHenkanRef.get())
    }

    @Test
    fun nextCharacterPreservesTheRemainingReadingOfAShortConversionCandidate() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(Candidate("朝", 1, 2u, 100))
        seedPreeditWithCandidates("あさから", candidates, tail = "です")
        pressSpace(candidates, "あさから")
        Reflect.callInstanceMethod<Unit>(service, "commitCurrentHenkanForNewInput")
        assertEquals("朝からです", editorState.beforeCursor)
    }

    @Test
    fun floatingEnterAfterSwitchToEnglishCommitsHighlightedJapaneseCandidate() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val floating = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        floating.suggestionRecyclerView.adapter = suggestionAdapter
        Reflect.setField(service, "floatingKeyboardBinding", floating)
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.setField(service, "tenkeyQWERTYSwitchNumber", false)
        Reflect.callInstanceMethod<Unit>(
            service, "configureFloatingTenKeyView",
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating),
        )
        fun tap(key: Key) {
            Reflect.callInstanceMethod<Unit>(
                floating.keyboardViewFloating, "dispatchResolvedGesture",
                ClassParameter.from(Key::class.java, key),
                ClassParameter.from(GestureType::class.java, GestureType.Tap),
            )
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            seedPreeditWithCandidates("あさ", listOf(Candidate("朝", 1, 2u, 100), Candidate("麻", 1, 2u, 200)))
            repeat(2) { tap(Key.SideKeySpace) }
            tap(Key.SideKeyInputMode)
            assertEquals(InputMode.ModeEnglish, floating.keyboardViewFloating.currentInputMode.value)
            assertEquals(1, highlightedPos())
            tap(Key.SideKeyEnter)
            assertEquals("麻", editorState.beforeCursor)
            assertFalse(isHenkanRef.get())
        } finally {
            floating.keyboardViewFloating.cancelTenKeyScope()
        }
    }

    @Test
    fun physicalSpaceWhileWaitingForCandidatesStillPreviewsTheResult() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        Reflect.setField(service, "isInputViewActive", true)
        Reflect.setField(service, "isDefaultRomajiHenkanMap", true)
        val defaultMap = RomajiMapRepository(mock()).getDefaultMapData().mapKeys { (key, _) -> key.toZenkaku() }
        Reflect.setField(service, "romajiConverter", RomajiKanaConverter(defaultMap))
        inputFlow.value = "あさ"
        Reflect.callInstanceMethod<Unit>(
            service, "processInputString",
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
        )
        val strip = Reflect.getField<CandidateStripContent>(service, "currentCandidateStripContent")
        assertTrue(strip is CandidateStripContent.AwaitingCandidates)
        val space = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)
        assertTrue(service.onKeyDown(space.keyCode, space))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isHenkanRef.get())
        val candidates = listOf(Candidate("朝", 1, 2u, 100))
        Reflect.callInstanceMethod<Unit>(
            service, "publishSuggestionCandidates",
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(80))
        assertEquals(0, highlightedPos())
        assertEquals("朝", editorState.composing.toString())
    }

    @Test
    fun enabledRespectsExistingDeleteKeyActionsDuringConversion() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)
        val initialSetCount = editorState.composingSetCount

        // henkan_delete_tap_action = previous -> steps highlight back without touching composingText
        Reflect.setField(service, "deleteKeyHighLight", true)
        pressSpace(candidates, "あさ")
        pressSpace(candidates, "あさ")
        assertEquals(1, highlightedPos())

        pressDeleteTap(candidates, "あさ")
        assertTrue(isHenkanRef.get())
        assertEquals(0, highlightedPos())
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)

        // henkan_delete_tap_action = cancel -> cancels conversion and clears highlight
        Reflect.setField(service, "deleteKeyHighLight", false)
        pressDeleteTap(candidates, "あさ")
        assertFalse(isHenkanRef.get())
        assertEquals(RecyclerView.NO_POSITION, highlightedPos())
        assertEquals("あさ", editorState.composing.toString())
    }

    @Test
    fun existingLiveConversionTakesPriorityOverKeepComposingText() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        Reflect.setField(service, "isLiveConversionEnable", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        pressSpace(candidates, "あさ")
        assertEquals("朝", editorState.composing.toString())

        pressSpace(candidates, "あさ")
        assertEquals("麻", editorState.composing.toString())
    }

    @Test
    fun existingBunsetsuSeparationTakesPriorityOverKeepComposingText() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        Reflect.setField(service, "bunsetsuSeparation", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        pressSpace(candidates, "あさ")
        assertEquals("朝", editorState.composing.toString())
    }

    @Test
    fun existingPhysicalKeyboardTakesPriorityOverKeepComposingText() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        // Physical Space routed through handleSpaceKeyClick(..., fromPhysicalKeyboard = true)
        pressSpace(candidates, "あさ", fromPhysicalKeyboard = true)
        assertEquals("朝", editorState.composing.toString())

        // Reset and test with physicalKeyboardEnable = true
        Reflect.callInstanceMethod<Unit>(
            service,
            "resetPreeditConversionFlags",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        Reflect.getField<MutableSharedFlow<Boolean>>(service, "_physicalKeyboardEnable").tryEmit(true)
        seedPreeditWithCandidates("あさ", candidates)

        pressSpace(candidates, "あさ", fromPhysicalKeyboard = false)
        assertEquals("朝", editorState.composing.toString())
    }

    @Test
    fun existingPhysicalKeyboardPreviousCandidateTakesPriorityOverKeepComposingText() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        // Enter conversion via software Space (composingText remains "あさ")
        pressSpace(candidates, "あさ")
        pressSpace(candidates, "あさ")
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(1, highlightedPos())

        // Physical previous-candidate shortcut takes priority -> updates composingText to "朝"
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyInHenkan",
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, highlightedPos())
        assertEquals("朝", editorState.composing.toString())
    }

    @Test
    fun enabledCommitsReadingCorrectionCandidateType15WithoutChangingComposingBeforeEnter() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "雰囲気\tふんいき", type = 15, length = 4u, score = 100),
        )
        seedPreeditWithCandidates("ふいんき", candidates)
        val initialSetCount = editorState.composingSetCount

        pressSpace(candidates, "ふいんき")
        assertEquals("ふいんき", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(0, highlightedPos())

        pressEnter(candidates, "ふいんき")
        assertEquals("雰囲気", editorState.beforeCursor)
        assertFalse(isHenkanRef.get())
    }

    @Test
    fun enabledFocusLossCommitsReadingWithoutErasingComposingText() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
        )
        seedPreeditWithCandidates("あさ", candidates)

        pressSpace(candidates, "あさ")
        assertTrue(isHenkanRef.get())
        assertEquals("あさ", editorState.composing.toString())

        Reflect.callInstanceMethod<Unit>(
            service,
            "finishActiveComposingAndClearPreedit",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(Function0::class.java, { Unit }),
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("あさ", editorState.beforeCursor)
        assertEquals("", editorState.composing.toString())
        assertFalse(isHenkanRef.get())
        assertEquals(RecyclerView.NO_POSITION, highlightedPos())
    }

    @Test
    fun syncRuntimeInputPreferencesUpdatesKeepComposingTextImmediately() {
        AppPreference.conversion_keep_composing_text_preference = true
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")
        assertTrue(Reflect.getField<Boolean>(service, "keepComposingTextOnConversion"))

        AppPreference.conversion_keep_composing_text_preference = false
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")
        assertFalse(Reflect.getField<Boolean>(service, "keepComposingTextOnConversion"))
    }

    @Test
    fun splitCandidateHighlightSyncsAcrossConvertAndClearsOnEnterWithoutCrashingOnEmptyAdapter() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)

        val splitBinding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        val splitAdapter = SuggestionAdapter()
        splitBinding.suggestionRecyclerView.adapter = splitAdapter

        val splitStateClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$SplitInputState"
        )
        val splitState = org.mockito.Mockito.mock(splitStateClass)
        val getBinding = splitStateClass.getDeclaredMethod("getBinding").apply { isAccessible = true }
        val getAdapter = splitStateClass.getDeclaredMethod("getAdapter").apply { isAccessible = true }
        doReturn(splitBinding).`when`(splitState).let { getBinding.invoke(it) }
        doReturn(splitAdapter).`when`(splitState).let { getAdapter.invoke(it) }
        @Suppress("UNCHECKED_CAST")
        val splitInputs = Reflect.getField<MutableMap<SplitSlot, Any>>(service, "splitInputs")
        splitInputs[SplitSlot.entries.first()] = splitState

        try {
            // Empty splitAdapter must not throw on smoothScrollToPosition while still mirroring highlight.
            pressSpace(candidates, "あさ")
            assertEquals("あさ", editorState.composing.toString())
            assertEquals(0, highlightedPos())
            assertEquals(0, highlightedPos(splitAdapter))

            // Populate splitAdapter and cycle to candidate #1 -> both adapters highlight 1.
            splitAdapter.submitContent(CandidateStripContent.Candidates(candidates))
            shadowOf(Looper.getMainLooper()).idle()
            pressSpace(candidates, "あさ")
            assertEquals("あさ", editorState.composing.toString())
            assertEquals(1, highlightedPos())
            assertEquals(1, highlightedPos(splitAdapter))

            // Commit on Enter -> both main and split highlights clear cleanly.
            pressEnter(candidates, "あさ")
            assertEquals("麻", editorState.beforeCursor)
            assertEquals(RecyclerView.NO_POSITION, highlightedPos())
            assertEquals(RecyclerView.NO_POSITION, highlightedPos(splitAdapter))
        } finally {
            splitInputs.clear()
            splitAdapter.release()
        }
    }

    @Test
    fun floatingModeConvertAndPreviousStepKeepComposingTextWhilePhysicalShortcutTakesPriority() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val floatingBinding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        floatingBinding.suggestionRecyclerView.adapter = suggestionAdapter
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.setField(service, "floatingKeyboardBinding", floatingBinding)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)
        val initialSetCount = editorState.composingSetCount

        try {
            // Floating software Space twice -> highlights "麻", composingText stays "あさ"
            repeat(2) {
                Reflect.callInstanceMethod<Unit>(
                    service,
                    "handleJapaneseModeSpaceKeyFloating",
                    ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floatingBinding),
                    ClassParameter.from(List::class.java, candidates),
                    ClassParameter.from(String::class.java, "あさ"),
                )
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals("あさ", editorState.composing.toString())
            assertEquals(initialSetCount, editorState.composingSetCount)
            assertEquals(1, highlightedPos())

            // Floating software previous-candidate step -> highlights "朝", composingText stays "あさ"
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleDeleteKeyInHenkan",
                ClassParameter.from(List::class.java, candidates),
                ClassParameter.from(String::class.java, "あさ"),
                ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("あさ", editorState.composing.toString())
            assertEquals(initialSetCount, editorState.composingSetCount)
            assertEquals(0, highlightedPos())

            // Advance back to #1 and use physical previous-candidate shortcut -> existing physical priority applies
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleJapaneseModeSpaceKeyFloating",
                ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floatingBinding),
                ClassParameter.from(List::class.java, candidates),
                ClassParameter.from(String::class.java, "あさ"),
            )
            Reflect.callInstanceMethod<Unit>(
                service,
                "handleDeleteKeyInHenkan",
                ClassParameter.from(List::class.java, candidates),
                ClassParameter.from(String::class.java, "あさ"),
                ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, highlightedPos())
            assertEquals("朝", editorState.composing.toString())
        } finally {
            Reflect.setField(service, "floatingKeyboardBinding", null)
            Reflect.setField(service, "isKeyboardFloatingMode", false)
        }
    }

    @Test
    fun qwertySoftwareSpaceKeepsComposingTextWhilePhysicalConvertNextAndSpaceTakePriority() {
        Reflect.setField(service, "keepComposingTextOnConversion", true)
        val candidates = listOf(
            Candidate(string = "朝", type = 1, length = 2u, score = 100),
            Candidate(string = "麻", type = 1, length = 2u, score = 200),
        )
        seedPreeditWithCandidates("あさ", candidates)
        val initialSetCount = editorState.composingSetCount

        // Software QWERTY Space -> keeps composingText unchanged and highlights candidate #0
        Reflect.callInstanceMethod<Unit>(
            service,
            "handleSpaceKeyClickInQWERTY",
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(List::class.java, candidates),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("あさ", editorState.composing.toString())
        assertEquals(initialSetCount, editorState.composingSetCount)
        assertEquals(0, highlightedPos())

        // Physical keyboard CONVERT_NEXT shortcut (even when physicalKeyboardEnable is false) -> takes priority
        Reflect.callInstanceMethod<Boolean>(
            service,
            "executePhysicalKeyboardShortcutAction",
            ClassParameter.from(
                com.kazumaproject.markdownhelperkeyboard.physical_keyboard.shortcut.PhysicalKeyboardShortcutAction::class.java,
                com.kazumaproject.markdownhelperkeyboard.physical_keyboard.shortcut.PhysicalKeyboardShortcutAction.CONVERT_NEXT,
            ),
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(List::class.java, emptyList<Any>()),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, highlightedPos())
        assertEquals("麻", editorState.composing.toString())

        // Reset and test physical keyboard Space routed via handleJapaneseSpaceFloating -> takes priority
        Reflect.callInstanceMethod<Unit>(
            service,
            "resetPreeditConversionFlags",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        seedPreeditWithCandidates("あさ", candidates)
        Reflect.callInstanceMethod<Boolean>(
            service,
            "handleJapaneseSpaceFloating",
            ClassParameter.from(MainLayoutBinding::class.java, binding),
            ClassParameter.from(String::class.java, "あさ"),
            ClassParameter.from(List::class.java, emptyList<Any>()),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, highlightedPos())
        assertEquals("朝", editorState.composing.toString())
    }
}
