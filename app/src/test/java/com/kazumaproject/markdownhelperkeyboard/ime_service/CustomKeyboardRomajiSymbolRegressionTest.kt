package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.flick.RuntimeGestureSettingsSource
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.controller.FlickLongPressInputController
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.CustomRomajiScreenConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionState
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardRomajiSymbolRegressionTest {
    private val defaultHalfWidthRules: Map<String, Pair<String, Int>> =
        JsonParser.parseString(javaClass.getResource("/romaji/default-312.json")!!.readText())
            .asJsonObject
            .entrySet()
            .associate { (key, value) ->
                key to (value.asJsonArray[0].asString to value.asJsonArray[1].asInt)
            }

    private val defaultZenkakuRules: Map<String, Pair<String, Int>> =
        defaultHalfWidthRules.mapKeys { (key, _) ->
            buildString(key.length) { for (ch in key) append(ch.toZenkaku()) }
        }

    private val servicesToCleanup = mutableListOf<IMEService>()

    @After
    fun tearDown() {
        servicesToCleanup.forEach { svc ->
            listOf("scope", "ioScope").forEach { field ->
                runCatching { ReflectionHelpers.getField<CoroutineScope>(svc, field).cancel() }
            }
        }
        servicesToCleanup.clear()
    }

    private fun createService(isDefaultMap: Boolean = true): IMEService {
        val context: Context = ApplicationProvider.getApplicationContext()
        return IMEService().also { svc ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                svc,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            servicesToCleanup.add(svc)
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(svc, "_tenKeyQWERTYMode").value =
                TenKeyQWERTYMode.Custom
            ReflectionHelpers.setField(svc, "isCustomLayoutRomajiMode", true)
            ReflectionHelpers.setField(svc, "isDefaultRomajiHenkanMap", isDefaultMap)
            ReflectionHelpers.setField(svc, "romajiConverter", RomajiKanaConverter(defaultZenkakuRules))
            ReflectionHelpers.setField(
                svc,
                "customRomajiScreenConverter",
                if (isDefaultMap) null else CustomRomajiScreenConverter(defaultHalfWidthRules),
            )
        }
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    private fun withDeleteHistory(test: IMEService.() -> Unit) {
        // Backspace needs a configured undo key, and history updates refresh the candidate strip.
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(context))
        val keyboard = mock<FlickKeyboardView>()
        whenever(keyboard.hasConfiguredAction(KeyAction.UndoLastDelete)).thenReturn(true)
        binding.lazyHolderOrNull()!!.customLayoutDefault = keyboard
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap)
            service.appPreference = mock()
            whenever(service.appPreference.undo_enable_preference).thenReturn(true)
            val connection = EditText(context).onCreateInputConnection(EditorInfo())
            ReflectionHelpers.setField(service, "mStartedInputConnection", connection)
            ReflectionHelpers.setField(service, "mainLayoutBinding", binding)
            service.test()
        }
    }

    private fun IMEService.backspace() = ReflectionHelpers.callInstanceMethod<Unit>(
        this, "handleDeleteKeyTap",
        ClassParameter.from(String::class.java, inputFlow(this).value),
        ClassParameter.from(List::class.java, emptyList<Candidate>()),
    )

    private fun IMEService.undoDelete() = ReflectionHelpers.callInstanceMethod<Unit>(this, "undoLastDeleteEntry")

    @Test
    fun singleCharSymbols_remainIntactAsComposingTextInDefaultRomajiMode() {
        val service = createService(isDefaultMap = true)
        for (symbol in listOf("…", "：", "！", "？", "ｰ", "‥")) {
            inputFlow(service).value = ""
            service.applyCustomLayoutRomajiInput(text = symbol, shiftedText = symbol, isMultiChar = false)
            assertEquals("Symbol [$symbol] must not be corrupted", symbol, inputFlow(service).value)
        }
    }

    @Test
    fun multiCharMarkdownAndBracketKeys_remainIntactAndSurviveSubsequentRomajiInput() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            for (multiChar in listOf("- ", "ｰ ", "* ", "+ ", "……", "（）", "「」")) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(
                    text = multiChar,
                    shiftedText = multiChar,
                    isMultiChar = true,
                )
                assertEquals(
                    "defaultMap=$isDefaultMap: [$multiChar] must stay literal",
                    multiChar,
                    inputFlow(service).value,
                )

                // Subsequent romaji keystrokes must not retroactively rewrite the preceding symbol
                service.applyCustomLayoutRomajiInput(text = "k", shiftedText = "k", isMultiChar = false)
                service.applyCustomLayoutRomajiInput(text = "a", shiftedText = "a", isMultiChar = false)
                assertEquals(
                    "defaultMap=$isDefaultMap: [$multiChar] followed by ka",
                    "${multiChar}か",
                    inputFlow(service).value,
                )
            }
        }
    }

    @Test
    fun shiftedHyphenFollowedByUnshiftedRomaji_preservesLiteralHyphen() {
        val service = createService(isDefaultMap = true)
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "-", shiftedText = "-", isMultiChar = false)
        assertEquals("-", inputFlow(service).value)

        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)
        service.applyCustomLayoutRomajiInput(text = "a", shiftedText = "a", isMultiChar = false)
        assertEquals("-あ", inputFlow(service).value)
    }

    @Test
    fun multiCharLowercaseRomajiKey_convertsWhenUnshiftedAndStaysLiteralWhenShifted() {
        val service = createService(isDefaultMap = true)
        service.applyCustomLayoutRomajiInput(text = "shi", shiftedText = "shi", isMultiChar = true)
        assertEquals("し", inputFlow(service).value)

        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "shi", shiftedText = "SHI", isMultiChar = true)
        assertEquals("SHI", inputFlow(service).value)
    }

    @Test
    fun pendingLatinInputDetection_coversFullWidthLowercaseAndExcludesSymbols() {
        val service = createService(isDefaultMap = true)
        assertTrue(service.isCustomRomajiPendingLatinInput("k"))
        assertTrue(service.isCustomRomajiPendingLatinInput("C"))
        assertTrue(service.isCustomRomajiPendingLatinInput("かｋ"))
        assertTrue(service.isCustomRomajiPendingLatinInput("かｎ"))
        assertTrue(service.isCustomRomajiPendingLatinInput("Ｃ"))
        assertTrue(service.isCustomRomajiPendingLatinInput("かＡ"))
        assertFalse(service.isCustomRomajiPendingLatinInput("…"))
        assertFalse(service.isCustomRomajiPendingLatinInput("："))
        assertFalse(service.isCustomRomajiPendingLatinInput("- "))
        assertFalse(service.isCustomRomajiPendingLatinInput("ｰ "))
    }

    @Test
    fun insertingSymbolsWithNonEmptyTail_preservesStringInTail() {
        val service = createService(isDefaultMap = true)
        val tail = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")
        inputFlow(service).value = "あ"
        tail.set("い")

        service.applyCustomLayoutRomajiInput(text = "…", shiftedText = "…", isMultiChar = false)
        assertEquals("あ…", inputFlow(service).value)
        assertEquals("い", tail.get())

        service.applyCustomLayoutRomajiInput(text = "- ", shiftedText = "- ", isMultiChar = true)
        assertEquals("あ…- ", inputFlow(service).value)
        assertEquals("い", tail.get())
    }

    @Test
    fun nullRomajiConverterFallback_neverDropsInputCharacters() {
        val defaultService = createService(isDefaultMap = true)
        ReflectionHelpers.setField(defaultService, "romajiConverter", null)

        defaultService.applyCustomLayoutRomajiInput(text = "…", shiftedText = "…", isMultiChar = false)
        assertEquals("…", inputFlow(defaultService).value)

        defaultService.applyCustomLayoutRomajiInput(text = "a", shiftedText = "a", isMultiChar = false)
        assertEquals("…a", inputFlow(defaultService).value)

        defaultService.applyCustomLayoutRomajiInput(text = "aっ", shiftedText = "aっ", isMultiChar = true)
        assertEquals("…aaっ", inputFlow(defaultService).value)

        val customService = createService(isDefaultMap = false)
        ReflectionHelpers.setField(customService, "customRomajiScreenConverter", null)
        customService.applyCustomLayoutRomajiInput(text = "aっ", shiftedText = "aっ", isMultiChar = true)
        assertEquals("aっ", inputFlow(customService).value)
    }

    @Test
    fun godAzikIssue1616Sentence_convertsMultiCharVowelChordsInDefaultAndCustomMaps() {
        // Exact GodAZIK.json key sequence for 「あっ、スーパーカーじゃん」
        val keySequence = listOf("aっ", "、", "s", "uー", "p", "aー", "k", "aー", "j", "aん")
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            for (keyText in keySequence) {
                service.applyCustomLayoutRomajiInput(
                    text = keyText,
                    shiftedText = keyText,
                    isMultiChar = keyText.length > 1,
                )
            }
            assertEquals(
                "defaultMap=$isDefaultMap: GodAZIK sentence must convert to kana without leaving Latin letters",
                "あっ、すーぱーかーじゃん",
                inputFlow(service).value,
            )
            assertFalse(
                "defaultMap=$isDefaultMap: completed GodAZIK sentence must not hold pending Latin state",
                service.isCustomRomajiPendingLatinInput(inputFlow(service).value),
            )
        }
    }

    @Test
    fun godAzikAllMultiCharKeys_behaveConsistentlyAcrossConversionShiftTailAndPendingState() {
        val vowelChordPairs = listOf(
            "ai" to "あい", "aっ" to "あっ", "aー" to "あー", "aん" to "あん",
            "ii" to "いい", "iっ" to "いっ", "iー" to "いー", "iん" to "いん",
            "uu" to "うう", "uっ" to "うっ", "uー" to "うー", "uん" to "うん",
            "ei" to "えい", "eっ" to "えっ", "eー" to "えー", "eん" to "えん",
            "ou" to "おう", "oっ" to "おっ", "oー" to "おー", "oん" to "おん",
        )
        val literalGodAzikKeys = listOf("です", "ます", "（）", "「」")

        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            for ((input, expected) in vowelChordPairs) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(text = input, shiftedText = input, isMultiChar = true)
                assertEquals("defaultMap=$isDefaultMap: [$input]", expected, inputFlow(service).value)
            }
            for (literal in literalGodAzikKeys) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(text = literal, shiftedText = literal, isMultiChar = true)
                assertEquals("defaultMap=$isDefaultMap: literal [$literal]", literal, inputFlow(service).value)
            }

            // Shift bypasses conversion on GodAZIK multi-char chords
            inputFlow(service).value = ""
            ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
            service.applyCustomLayoutRomajiInput(text = "aっ", shiftedText = "Aっ", isMultiChar = true)
            assertEquals("Aっ", inputFlow(service).value)
            ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)

            // Mid-preedit insertion preserves stringInTail untouched and updates pending Latin state properly
            val tail = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")
            inputFlow(service).value = "あっ、"
            tail.set("です")
            service.applyCustomLayoutRomajiInput(text = "s", shiftedText = "s", isMultiChar = false)
            assertTrue(service.isCustomRomajiPendingLatinInput(inputFlow(service).value))
            service.applyCustomLayoutRomajiInput(text = "uー", shiftedText = "uー", isMultiChar = true)
            assertEquals("あっ、すー", inputFlow(service).value)
            assertEquals("です", tail.get())
            assertFalse(service.isCustomRomajiPendingLatinInput(inputFlow(service).value))
            tail.set("")
        }
    }

    @Test
    fun markdownSymbolsAndGodAzikChords_coexistWithoutCorruptingEachOther() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            val inputs = listOf("- ", "aっ", "、", "s", "uー", "p", "aー", "（）")
            for (keyText in inputs) {
                service.applyCustomLayoutRomajiInput(
                    text = keyText,
                    shiftedText = keyText,
                    isMultiChar = keyText.length > 1,
                )
            }
            assertEquals(
                "defaultMap=$isDefaultMap: Markdown prefix stays literal while GodAZIK chords convert",
                "- あっ、すーぱー（）",
                inputFlow(service).value,
            )
        }
    }

    @Test
    fun symbolContainingRomajiRulesAndNonRomajiLiterals_followExpectedBoundaries() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)

            val romajiMultiCharCases = listOf(
                "t'i" to "てぃ",
                "d'yu" to "でゅ",
                "z." to "…",
                "z-" to "〜",
                "a-" to "あー",
                "a," to "あ、",
                "a." to "あ。",
            )
            for ((input, expected) in romajiMultiCharCases) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(text = input, shiftedText = input, isMultiChar = true)
                assertEquals("defaultMap=$isDefaultMap: [$input]", expected, inputFlow(service).value)
            }

            // Prefix continuation with leading apostrophe: "d" + "'yu" -> "でゅ"
            inputFlow(service).value = ""
            service.applyCustomLayoutRomajiInput(text = "d", shiftedText = "d", isMultiChar = false)
            service.applyCustomLayoutRomajiInput(text = "'yu", shiftedText = "'yu", isMultiChar = true)
            assertEquals("defaultMap=$isDefaultMap: d + 'yu", "でゅ", inputFlow(service).value)

            val literals = listOf(
                "-a", "--help", ".git", "[a]", "/usr/bin", "@gmail.com", "https://", "- [x] ",
                "www.example.com", "（＾o＾）",
            )
            for (literal in literals) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(text = literal, shiftedText = literal, isMultiChar = true)
                assertEquals("defaultMap=$isDefaultMap: literal [$literal]", literal, inputFlow(service).value)
            }
        }
    }

    @Test
    fun godAzikVowelChords_preserveLiteralEndingsAndCombineWithPendingConsonants() {
        val cases = listOf(
            Triple("@gmail.com", "aっ", "@gmail.comあっ"),
            Triple("m", "aっ", "まっ"),
            Triple(".git", "aー", ".gitあー"),
            Triple("t", "aー", "たー"),
        )
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            val input = inputFlow(service)
            for ((prefix, chord, expected) in cases) {
                input.value = ""
                service.applyCustomLayoutRomajiInput(prefix, prefix, isMultiChar = prefix.length > 1)
                assertEquals(prefix, input.value)
                service.applyCustomLayoutRomajiInput(chord, chord, isMultiChar = true)
                assertEquals("defaultMap=$isDefaultMap: [$prefix] + [$chord]", expected, input.value)
            }
        }
    }

    @Test
    fun literalBoundary_survivesPendingInputAndDeletionAndResetsOnClear() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap)
            val input = inputFlow(service)
            fun key(text: String) = service.applyCustomLayoutRomajiInput(text, text, text.length > 1)

            key("@gmail.com")
            key("y")
            key("aっ")
            assertEquals("@gmail.comやっ", input.value)

            input.value = input.value.dropLast(2)
            key("a")
            assertEquals("@gmail.comあ", input.value)

            input.value = ""
            key("m")
            key("a")
            assertEquals("ま", input.value)
        }
    }

    @Test
    fun movingAcrossLiteralOrDeletingIt_restoresTheRightPendingConsonant() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap)
            val input = inputFlow(service)
            val state = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")
            fun key(text: String) = service.applyCustomLayoutRomajiInput(text, text, text.length > 1)

            key("@gmail.com")
            state.shrinkLeft()
            state.extendRight()
            key("aっ")
            assertEquals("@gmail.comあっ", input.value)

            state.clear()
            key("m")
            key("- ")
            input.value = input.value.dropLast(2)
            key("a")
            assertEquals("ま", input.value)
        }
    }

    @Test
    fun undoBackspace_preservesLiteralEndingBeforeVowelChord() = withDeleteHistory {
        applyCustomLayoutRomajiInput("@gmail.com", "@gmail.com", isMultiChar = true)
        backspace()
        assertEquals("@gmail.co", inputFlow(this).value)
        undoDelete()
        assertEquals("@gmail.com", inputFlow(this).value)
        applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals("@gmail.comあっ", inputFlow(this).value)
    }

    @Test
    fun undoBackspace_preservesLiteralFinalNOnFlush() = withDeleteHistory {
        applyCustomLayoutRomajiInput("/usr/bin", "/usr/bin", isMultiChar = true)
        backspace()
        assertEquals("/usr/bi", inputFlow(this).value)
        undoDelete()
        ReflectionHelpers.callInstanceMethod<Unit>(this, "flushCustomScreenComposition")
        assertEquals("/usr/bin", inputFlow(this).value)
    }

    @Test
    fun undoForwardDelete_preservesLiteralBeforeCursorAndRestoresTail() = withDeleteHistory {
        val state = ReflectionHelpers.getField<PreeditCompositionState>(this, "preeditState")
        applyCustomLayoutRomajiInput(".git", ".git", isMultiChar = true)
        repeat(2) { state.shrinkLeft() }
        val before = state.snapshot()
        ReflectionHelpers.callInstanceMethod<Unit>(this, "handleDeleteAfterCursor")
        assertEquals("t", state.snapshot().tail)
        undoDelete()
        assertEquals(before, state.snapshot())
        applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals(".gあっ", state.snapshot().input)
        assertEquals("it", state.snapshot().tail)
        repeat(2) { state.extendRight() }
        applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals(".gあっitあっ", state.snapshot().input)
    }

    @Test
    fun undoWordDelete_restoresLiteralAfterClearingComposition() = withDeleteHistory {
        applyCustomLayoutRomajiInput("@gmail.com", "@gmail.com", isMultiChar = true)
        ReflectionHelpers.callInstanceMethod<Unit>(
            this, "deleteWordOrSymbolsBeforeCursor",
            ClassParameter.from(String::class.java, inputFlow(this).value),
        )
        assertEquals("", inputFlow(this).value)
        undoDelete()
        assertEquals("@gmail.com", inputFlow(this).value)
        applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals("@gmail.comあっ", inputFlow(this).value)
    }

    @Test
    fun redoAfterTwoUndos_preservesLiteralWhenDeletingPendingConsonant() = withDeleteHistory {
        applyCustomLayoutRomajiInput("@gmail.com", "@gmail.com", isMultiChar = true)
        applyCustomLayoutRomajiInput("y", "y", isMultiChar = false)
        repeat(2) { backspace() }
        assertEquals("@gmail.co", inputFlow(this).value)
        repeat(2) { undoDelete() }
        assertEquals("@gmail.comy", inputFlow(this).value)
        ReflectionHelpers.callInstanceMethod<Unit>(this, "redoLastHistoryEntry")
        assertEquals("@gmail.com", inputFlow(this).value)
        applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals("@gmail.comあっ", inputFlow(this).value)
    }

    @Test
    fun clearingWithOnlyATail_doesNotProtectTheNextComposition() {
        val service = createService()
        val state = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")
        service.applyCustomLayoutRomajiInput(".git", ".git", isMultiChar = true)
        repeat(4) { state.shrinkLeft() }
        assertEquals(".git", state.snapshot().tail)
        state.clear()
        service.applyCustomLayoutRomajiInput("m", "m", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals("まっ", inputFlow(service).value)
    }

    @Test
    fun leadingPeriodInLiteral_isNotAContinuationOfPendingZ() {
        val service = createService()
        service.applyCustomLayoutRomajiInput("z", "z", isMultiChar = false)
        service.applyCustomLayoutRomajiInput(".git", ".git", isMultiChar = true)
        assertEquals("z.git", inputFlow(service).value)
    }

    @Test
    fun forwardDeleteBeforePendingM_keepsItAvailableForConversion() {
        val service = createService()
        service.appPreference = mock()
        val state = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")
        service.applyCustomLayoutRomajiInput(".git", ".git", isMultiChar = true)
        service.applyCustomLayoutRomajiInput("m", "m", isMultiChar = false)
        repeat(2) { state.shrinkLeft() }
        val before = state.snapshot()
        assertEquals("tm", before.tail)
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "deleteAfterCursorInComposition",
            ClassParameter.from(String::class.java, before.input),
            ClassParameter.from(String::class.java, before.tail),
        )
        assertEquals("m", state.snapshot().tail)
        state.extendRight()
        service.applyCustomLayoutRomajiInput("aっ", "aっ", isMultiChar = true)
        assertEquals(".giまっ", inputFlow(service).value)
    }

    @Test
    fun flushCustomScreenComposition_preservesLiteralFinalN() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap)
            service.applyCustomLayoutRomajiInput("/usr/bin", "/usr/bin", isMultiChar = true)
            ReflectionHelpers.callInstanceMethod<Unit>(service, "flushCustomScreenComposition")
            assertEquals("/usr/bin", inputFlow(service).value)
        }
    }

    @Test
    fun shiftedLiteralHyphenAndCapsLock_interoperateSafelyWithGodAzikChords() {
        val service = createService(isDefaultMap = true)

        // Shifted literal "-" followed by unshifted GodAZIK "aっ" must keep "-" literal and convert "aっ"
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "-", shiftedText = "-", isMultiChar = false)
        assertEquals("-", inputFlow(service).value)

        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)
        service.applyCustomLayoutRomajiInput(text = "aっ", shiftedText = "aっ", isMultiChar = true)
        assertEquals("-あっ", inputFlow(service).value)

        // CapsLock keeps multi-char chord literal; turning it off restores GodAZIK conversion
        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.LOCKED)
        service.applyCustomLayoutRomajiInput(text = "aっ", shiftedText = "Aっ", isMultiChar = true)
        assertEquals("Aっ", inputFlow(service).value)

        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)
        service.applyCustomLayoutRomajiInput(text = "s", shiftedText = "s", isMultiChar = false)
        service.applyCustomLayoutRomajiInput(text = "uー", shiftedText = "uー", isMultiChar = true)
        assertEquals("Aっすー", inputFlow(service).value)

        // Pre-resolved uppercase multi-char text (e.g. from onResolvedText) stays literal even when shift is OFF
        inputFlow(service).value = ""
        service.applyCustomLayoutRomajiInput(text = "Aっ", shiftedText = "Aっ", isMultiChar = true)
        assertEquals("Aっ", inputFlow(service).value)
    }

    @Test
    fun customAzikMap_convertsCustomSymbolRulesAndGodAzikChordsWhilePreservingMarkdown() {
        val service = createService(isDefaultMap = false)
        val azikRules = defaultHalfWidthRules + mapOf(
            ";" to ("っ" to 1),
            "k;" to ("きん" to 2),
            "--" to ("―" to 2),
        )
        ReflectionHelpers.setField(
            service,
            "customRomajiScreenConverter",
            CustomRomajiScreenConverter(azikRules, autoSokuon = true, autoN = true),
        )

        for (keyText in listOf("- ", "k;", "a;", ";a", "--", "s", "uー")) {
            service.applyCustomLayoutRomajiInput(
                text = keyText,
                shiftedText = keyText,
                isMultiChar = keyText.length > 1,
            )
        }
        assertEquals("- きんあっっあ―すー", inputFlow(service).value)
    }

    @Test
    fun overlappingUppercaseRulesDoNotPartiallyConvertAnUnmappedSnippet() {
        val service = createService(isDefaultMap = false)
        val rules = mapOf("A" to ("や" to 1), "AP" to ("あ" to 2), "PI" to ("ぴ" to 2))
        ReflectionHelpers.setField(service, "customRomajiScreenConverter", CustomRomajiScreenConverter(rules))

        // A + PI is possible only by skipping the converter's longest match AP, which leaves I unmapped.
        service.applyCustomLayoutRomajiInput("API", "API", isMultiChar = true)
        assertEquals("API", inputFlow(service).value)

        // The same longest match followed by another valid key must still convert.
        service.applyCustomLayoutRomajiInput("APPI", "APPI", isMultiChar = true)
        assertEquals("APIあぴ", inputFlow(service).value)

        // With a pending 'c', cAP wins over the otherwise valid standalone A + PI.
        val prefixed = rules - "AP" + ("cAP" to ("きゃ" to 3))
        ReflectionHelpers.setField(service, "customRomajiScreenConverter", CustomRomajiScreenConverter(prefixed))
        inputFlow(service).value = ""
        service.applyCustomLayoutRomajiInput("c", "c", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("API", "API", isMultiChar = true)
        assertEquals("cAPI", inputFlow(service).value)
    }

    @Test
    fun customUppercaseRomajiMap_convertsFlickLongPressAxStandaloneAndAfterCWhilePreservingTailAndShift() {
        val service = createService(isDefaultMap = false)
        val customRules = defaultHalfWidthRules + mapOf(
            "A" to ("や" to 1),
            "x" to ("っ" to 1),
            "ca" to ("か" to 2),
            "cA" to ("きゃ" to 2),
        )
        ReflectionHelpers.setField(
            service,
            "customRomajiScreenConverter",
            CustomRomajiScreenConverter(customRules, autoSokuon = true, autoN = true),
        )

        val input = inputFlow(service)
        val tail = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")

        // 1) Standalone "Ax" -> "やっ"
        service.applyCustomLayoutRomajiInput(text = "Ax", shiftedText = "Ax", isMultiChar = true)
        assertEquals("やっ", input.value)
        assertFalse(service.isCustomRomajiPendingLatinInput(input.value))

        // 2) "c" -> "Ax" -> "きゃっ" (with non-empty stringInTail preserved)
        input.value = ""
        tail.set("です")
        service.applyCustomLayoutRomajiInput(text = "c", shiftedText = "c", isMultiChar = false)
        assertEquals("c", input.value)
        assertTrue(service.isCustomRomajiPendingLatinInput(input.value))
        service.applyCustomLayoutRomajiInput(text = "Ax", shiftedText = "Ax", isMultiChar = true)
        assertEquals("きゃっ", input.value)
        assertEquals("です", tail.get())
        assertFalse(service.isCustomRomajiPendingLatinInput(input.value))
        tail.set("")

        // 3) Preceding literal "@gmail.com" + "c" -> "Ax" preserves literal boundary
        input.value = ""
        service.applyCustomLayoutRomajiInput("@gmail.com", "@gmail.com", isMultiChar = true)
        service.applyCustomLayoutRomajiInput("c", "c", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("Ax", "Ax", isMultiChar = true)
        assertEquals("@gmail.comきゃっ", input.value)

        // 4) Shift/CapsLock still bypasses conversion even for mapped "Ax"
        input.value = ""
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "Ax", shiftedText = "AX", isMultiChar = true)
        assertEquals("AX", input.value)
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)

        // 5) End-to-end FlickLongPressInputController gesture -> IMEService romaji conversion
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        val root = FrameLayout(themed)
        activity.setContentView(root)
        val keyView = Button(themed)
        root.addView(keyView, FrameLayout.LayoutParams(240, 240))
        keyView.layout(0, 0, 240, 240)
        shadowOf(Looper.getMainLooper()).idle()

        val controller = FlickLongPressInputController(
            themed,
            GestureSessionConfigSource {
                GestureSessionConfig(
                    settingsRevision = 1L,
                    flickSensitivity = 100,
                    flickThresholdPx = 30f,
                    longPressTimeoutMillis = 300L,
                )
            }
        ).apply {
            listener = object : FlickLongPressInputController.Listener {
                override fun onPress(character: String) = Unit
                override fun onCommit(character: String, isFlick: Boolean) {
                    service.applyCustomLayoutRomajiInput(
                        text = character,
                        shiftedText = character,
                        isMultiChar = character.length > 1,
                    )
                }
            }
            attach(
                view = keyView,
                normalMap = mapOf(
                    TfbiFlickDirection.TAP to "a",
                    TfbiFlickDirection.LEFT to "ax",
                ),
                longPressMap = mapOf(
                    TfbiFlickDirection.TAP to "A",
                    TfbiFlickDirection.LEFT to "Ax",
                ),
            )
        }

        fun sendTouch(downTime: Long, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                keyView.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        try {
            // Standalone left flick + long press ("Ax") -> "やっ"
            input.value = ""
            var downTime = SystemClock.uptimeMillis()
            sendTouch(downTime, MotionEvent.ACTION_DOWN, 120f, 120f)
            sendTouch(downTime, MotionEvent.ACTION_MOVE, 20f, 120f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            sendTouch(downTime, MotionEvent.ACTION_UP, 20f, 120f)
            assertEquals("やっ", input.value)

            // "c" then left flick + long press ("Ax") -> "きゃっ"
            input.value = ""
            service.applyCustomLayoutRomajiInput("c", "c", isMultiChar = false)
            downTime = SystemClock.uptimeMillis()
            sendTouch(downTime, MotionEvent.ACTION_DOWN, 120f, 120f)
            sendTouch(downTime, MotionEvent.ACTION_MOVE, 20f, 120f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            sendTouch(downTime, MotionEvent.ACTION_UP, 20f, 120f)
            assertEquals("きゃっ", input.value)

            // Quick left flick ("ax") after "c" -> "かっ"
            input.value = ""
            service.applyCustomLayoutRomajiInput("c", "c", isMultiChar = false)
            downTime = SystemClock.uptimeMillis()
            sendTouch(downTime, MotionEvent.ACTION_DOWN, 120f, 120f)
            sendTouch(downTime, MotionEvent.ACTION_MOVE, 20f, 120f)
            sendTouch(downTime, MotionEvent.ACTION_UP, 20f, 120f)
            assertEquals("かっ", input.value)

            // Tap long press ("A") after "c" -> "きゃ"
            input.value = ""
            service.applyCustomLayoutRomajiInput("c", "c", isMultiChar = false)
            downTime = SystemClock.uptimeMillis()
            sendTouch(downTime, MotionEvent.ACTION_DOWN, 120f, 120f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            sendTouch(downTime, MotionEvent.ACTION_UP, 120f, 120f)
            assertEquals("きゃ", input.value)
        } finally {
            controller.cancel()
            activity.finish()
        }
    }

    @Test
    fun customFlickKeyboardView_flickLongPressUppercaseRomajiEndToEndAndLifecycleCleanup() {
        val service = createService(isDefaultMap = false)
        val customRules = defaultHalfWidthRules + mapOf(
            "A" to ("や" to 1),
            "x" to ("っ" to 1),
            "ca" to ("か" to 2),
            "cA" to ("きゃ" to 2),
        )
        ReflectionHelpers.setField(
            service,
            "customRomajiScreenConverter",
            CustomRomajiScreenConverter(customRules, autoSokuon = true, autoN = true),
        )
        ReflectionHelpers.setField(service, "isCustomKeyboardTwoWordsOutputEnable", false)

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
        val root = FrameLayout(themed)
        activity.setContentView(root)
        activity.window.decorView.layout(0, 0, 1080, 2400)

        val flickKeyboardView = FlickKeyboardView(themed)
        val mainBinding = MainLayoutBinding.inflate(LayoutInflater.from(themed))
        AppPreference.init(themed)
        service.appPreference = AppPreference
        ReflectionHelpers.setField(service, "mainLayoutBinding", mainBinding)
        val inputConnection = EditText(themed).onCreateInputConnection(EditorInfo())
        ReflectionHelpers.setField(service, "mStartedInputConnection", inputConnection)

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "configureFlickKeyboardView",
            ClassParameter.from(FlickKeyboardView::class.java, flickKeyboardView),
            ClassParameter.from(MainLayoutBinding::class.java, mainBinding),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        flickKeyboardView.bindRuntimeGestureSettings(
            RuntimeGestureSettingsSource {
                RuntimeGestureSettings(
                    flickSensitivity = 30,
                    longPressTimeoutMillis = 300L,
                    revision = 1L,
                )
            }
        )

        val dbLayout = KeyboardLayout(
            keys = listOf(
                KeyData(
                    label = "c",
                    row = 0,
                    column = 0,
                    isFlickable = false,
                    action = KeyAction.Text("c"),
                    keyType = KeyType.NORMAL,
                    keyId = "key-c",
                ),
                KeyData(
                    label = "n",
                    row = 0,
                    column = 1,
                    isFlickable = false,
                    action = KeyAction.Text("n"),
                    keyType = KeyType.NORMAL,
                    keyId = "key-n",
                ),
                KeyData(
                    label = "a",
                    row = 0,
                    column = 2,
                    isFlickable = true,
                    action = KeyAction.Text("a"),
                    keyType = KeyType.FLICK_LONG_PRESS,
                    keyId = "key-a",
                ),
                KeyData(
                    label = "x",
                    row = 0,
                    column = 3,
                    isFlickable = false,
                    action = KeyAction.Text("x"),
                    keyType = KeyType.NORMAL,
                    keyId = "key-x",
                ),
            ),
            flickKeyMaps = emptyMap(),
            columnCount = 4,
            rowCount = 1,
            isRomaji = true,
            twoStepFlickKeyMaps = mapOf(
                "key-a" to mapOf(
                    TfbiFlickDirection.TAP to mapOf(TfbiFlickDirection.TAP to "a"),
                    TfbiFlickDirection.LEFT to mapOf(TfbiFlickDirection.LEFT to "ax"),
                )
            ),
            twoStepLongPressKeyMaps = mapOf(
                "key-a" to mapOf(
                    TfbiFlickDirection.TAP to mapOf(TfbiFlickDirection.TAP to "A"),
                    TfbiFlickDirection.LEFT to mapOf(TfbiFlickDirection.LEFT to "Ax"),
                    TfbiFlickDirection.RIGHT to mapOf(TfbiFlickDirection.RIGHT to "Ax-"),
                )
            ),
        )
        val repository = KeyboardRepository(mock())
        val convertedLayout = repository.convertLayout(dbLayout)

        root.addView(flickKeyboardView, FrameLayout.LayoutParams(800, 200))
        flickKeyboardView.setKeyboard(convertedLayout)
        val widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY)
        val heightSpec = android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY)
        root.measure(widthSpec, heightSpec)
        root.layout(0, 0, 800, 200)
        shadowOf(Looper.getMainLooper()).idle()

        fun findKeyView(label: String): android.view.View {
            for (i in 0 until flickKeyboardView.childCount) {
                val child = flickKeyboardView.getChildAt(i)
                if (child is Button && child.text?.toString() == label) return child
            }
            error("Key view [$label] not found in FlickKeyboardView")
        }

        val cKey = findKeyView("c")
        val nKey = findKeyView("n")
        val aKey = findKeyView("a")

        fun dispatchOn(target: android.view.View, downTime: Long, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                target.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        fun tap(target: android.view.View) {
            val cx = target.width / 2f
            val cy = target.height / 2f
            val down = SystemClock.uptimeMillis()
            dispatchOn(target, down, MotionEvent.ACTION_DOWN, cx, cy)
            dispatchOn(target, down, MotionEvent.ACTION_UP, cx, cy)
        }

        fun flickHold(target: android.view.View, dx: Float, holdMillis: Long) {
            val cx = target.width / 2f
            val cy = target.height / 2f
            val down = SystemClock.uptimeMillis()
            dispatchOn(target, down, MotionEvent.ACTION_DOWN, cx, cy)
            if (dx != 0f) {
                dispatchOn(target, down, MotionEvent.ACTION_MOVE, cx + dx, cy)
            }
            if (holdMillis > 0L) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(holdMillis))
            }
            dispatchOn(target, down, MotionEvent.ACTION_UP, cx + dx, cy)
        }

        val input = inputFlow(service)
        val tail = ReflectionHelpers.getField<AtomicReference<String>>(service, "stringInTail")
        val controllers = ReflectionHelpers.getField<MutableList<FlickLongPressInputController>>(
            flickKeyboardView,
            "flickLongPressControllers",
        )
        assertEquals(1, controllers.size)
        val controllerRef = controllers.first()

        try {
            // Standalone left flick + long press ("Ax") -> "やっ"
            input.value = ""
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("やっ", input.value)

            // "c" -> left flick + long press ("Ax") -> "きゃっ" with tail preserved
            input.value = ""
            tail.set("です")
            tap(cKey)
            assertEquals("c", input.value)
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("きゃっ", input.value)
            assertEquals("です", tail.get())
            tail.set("")

            // "n" -> tap + long press ("A") -> "んや"
            input.value = ""
            tap(nKey)
            flickHold(aKey, dx = 0f, holdMillis = 350L)
            assertEquals("んや", input.value)

            // "n" -> left flick + long press ("Ax") -> "んやっ" (raw romaji tracked cleanly)
            input.value = ""
            tap(nKey)
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("んやっ", input.value)
            val romajiTracker = ReflectionHelpers.getField<com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.ComposingRomajiTracker>(
                service,
                "composingRomajiTracker",
            )
            assertEquals("nAx", romajiTracker.rawRomajiFor("んやっ"))

            // "c" -> right flick + long press ("Ax-") -> "きゃっー"
            input.value = ""
            tap(cKey)
            flickHold(aKey, dx = 80f, holdMillis = 350L)
            assertEquals("きゃっー", input.value)

            // Quick left flick ("ax") standalone and after "c"
            input.value = ""
            flickHold(aKey, dx = -80f, holdMillis = 0L)
            assertEquals("あっ", input.value)
            input.value = ""
            tap(cKey)
            flickHold(aKey, dx = -80f, holdMillis = 0L)
            assertEquals("かっ", input.value)

            // One-shot shift bypasses conversion on "Ax" and resets cleanly for subsequent input
            input.value = ""
            ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("AX", input.value)
            input.value = ""
            tap(cKey)
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("きゃっ", input.value)

            // Detaching FlickKeyboardView cancels controller and clears all retained view/service references
            root.removeView(flickKeyboardView)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controllers.isEmpty())
            assertNull(ReflectionHelpers.getField<Any?>(controllerRef, "attachedView"))
            assertNull(controllerRef.listener)
            assertNull(ReflectionHelpers.getField<Any?>(controllerRef, "popupWindowAnchorProvider"))
            assertNull(ReflectionHelpers.getField<Any?>(controllerRef, "popupWindow"))
            assertNull(ReflectionHelpers.getField<Any?>(controllerRef, "popupView"))

            // Re-attaching FlickKeyboardView restores controllers cleanly and preserves conversion
            root.addView(flickKeyboardView, FrameLayout.LayoutParams(800, 200))
            root.measure(widthSpec, heightSpec)
            root.layout(0, 0, 800, 200)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, controllers.size)
            input.value = ""
            tap(cKey)
            flickHold(aKey, dx = -80f, holdMillis = 350L)
            assertEquals("きゃっ", input.value)
        } finally {
            if (flickKeyboardView.parent != null) {
                root.removeView(flickKeyboardView)
            }
            activity.finish()
        }
    }
}
