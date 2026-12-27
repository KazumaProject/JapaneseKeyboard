package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.extensions.toRomajiQwertyOutputChar
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.engine.EnglishEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.PersonalCandidateMerger
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.ComposingRomajiTracker
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionState
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardQwertyRomajiAndEnglishRegressionTest {

    companion object {
        private var sharedKanaKanjiEngine: KanaKanjiEngine? = null
        private var sharedEnglishEngine: EnglishEngine? = null
    }

    @Before
    fun ensureEnginesReady() {
        if (sharedKanaKanjiEngine == null) {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
            val reader = DictionaryBinaryReader(DictionarySourceResolver(context, store), store)
            val eng = EnglishEngine().apply { configureLazyDictionaryLoading(reader) }
            val kk = TestEngineFactory.create()
            KanaKanjiEngine::class.java.getDeclaredField("englishEngine").apply {
                isAccessible = true
                set(kk, eng)
            }
            sharedEnglishEngine = eng
            sharedKanaKanjiEngine = kk
        }
    }

    private val defaultHalfWidthRules: Map<String, Pair<String, Int>> =
        RomajiMapRepository(mock()).getDefaultMapData()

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
            runCatching {
                ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(svc, "kanaKanjiConversionDispatcher").close()
            }
        }
        servicesToCleanup.clear()
    }

    private fun createService(
        mode: TenKeyQWERTYMode = TenKeyQWERTYMode.Custom,
        isCustomRomajiMode: Boolean = true,
        romajiCandidatesEnabled: Boolean = false,
    ): IMEService {
        val context: Context = ApplicationProvider.getApplicationContext()
        return IMEService().also { svc ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                svc,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            servicesToCleanup.add(svc)
            svc.appPreference = mock()
            svc.englishEngine = requireNotNull(sharedEnglishEngine)
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(svc, "_tenKeyQWERTYMode").value = mode
            ReflectionHelpers.setField(svc, "currentInputModeForSession", InputMode.ModeJapanese)
            ReflectionHelpers.setField(svc, "isCustomLayoutRomajiMode", isCustomRomajiMode)
            ReflectionHelpers.setField(svc, "isDefaultRomajiHenkanMap", true)
            ReflectionHelpers.setField(svc, "romajiConverter", RomajiKanaConverter(defaultZenkakuRules))
            ReflectionHelpers.setField(svc, "customRomajiScreenConverter", null)
            ReflectionHelpers.setField(svc, "conversionCandidatesRomajiEnablePreference", romajiCandidatesEnabled)

            val emptyFlexible = KeyboardDefaultLayouts.createEmpty5x4FlexibleTemplateLayout()
            val flexibleQwertyLayout = CustomKeyboardLayout(
                layoutId = 1L,
                name = "Flexible QWERTY",
                columnCount = emptyFlexible.columnCount,
                rowCount = emptyFlexible.rowCount,
                isRomaji = true,
                isFlexiblePlacementLayout = true,
                stableId = "flexible-qwerty",
                romajiMapId = null,
            )
            ReflectionHelpers.setField(svc, "customLayouts", listOf(flexibleQwertyLayout))
            ReflectionHelpers.setField(svc, "currentCustomKeyboardStableId", "flexible-qwerty")
            svc.updateRomajiEnginesCache(
                listOf(
                    RomajiMapEntity(
                        id = 1L,
                        name = "デフォルト",
                        mapData = defaultHalfWidthRules,
                        isActive = true,
                        isDeletable = false,
                    )
                )
            )
        }
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    private fun tailRef(service: IMEService): AtomicReference<String> =
        ReflectionHelpers.getField(service, "stringInTail")

    private fun tracker(service: IMEService): ComposingRomajiTracker =
        ReflectionHelpers.getField(service, "composingRomajiTracker")

    private fun typeCustom(service: IMEService, text: String): String {
        for (ch in text) {
            val s = ch.toString()
            service.applyCustomLayoutRomajiInput(text = s, shiftedText = s, isMultiChar = false)
        }
        return inputFlow(service).value
    }

    private fun typeStandardQwerty(service: IMEService, text: String): String {
        val converter = ReflectionHelpers.getField<RomajiKanaConverter>(service, "romajiConverter")
        val preeditState = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")
        for (ch in text) {
            val before = inputFlow(service).value
            val wide = ch.toRomajiQwertyOutputChar(useHankakuNumber = false, useHankakuSymbol = false)
            val next = converter.convertQWERTYZenkaku(before + wide)
            preeditState.transition(nextInput = next) {
                tracker(service).recordTransition(before, next, ch.toString(), tailRef(service).get())
            }
        }
        return inputFlow(service).value
    }

    private suspend fun buildMergedCandidates(service: IMEService, input: String): List<Candidate> {
        val session = KanaKanjiConversionSession(requireNotNull(sharedKanaKanjiEngine), ConversionBackend.LEGACY)
        val engineCandidates = session.query(
            KanaKanjiQueryRequest(
                input = input,
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                bunsetsuSeparation = false,
                n = 10,
                userDictionaryRepository = mock<UserDictionaryRepository>(),
                learnRepository = null,
                omissionSearchEnabled = false,
                typoCorrectionJapaneseFlickEnabled = false,
                typoCorrectionQwertyEnglishEnabled = false,
                typoCorrectionOffsetScore = 0,
                omissionSearchOffsetScore = 0,
                beamWidth = 10,
            )
        ).candidates
        val romajiEnabled = ReflectionHelpers.getField<Boolean?>(service, "conversionCandidatesRomajiEnablePreference") == true
        val romajiCandidates = if (romajiEnabled) {
            ReflectionHelpers.callInstanceMethod<List<Candidate>>(
                service,
                "getRomajiCandidates",
                ClassParameter.from(String::class.java, input),
            )
        } else {
            emptyList()
        }
        val merged = PersonalCandidateMerger.merge(
            input = input,
            isPredictionMode = true,
            learnedCandidates = emptyList(),
            userTemplates = emptyList(),
            userDictionaryCandidates = emptyList(),
            engineCandidates = engineCandidates,
            romajiCandidates = romajiCandidates,
        )
        return invokeApplyMergedCandidateOrder(service, input, merged)
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun invokeApplyMergedCandidateOrder(
        service: IMEService,
        input: String,
        candidates: List<Candidate>,
    ): List<Candidate> = suspendCoroutineUninterceptedOrReturn { continuation ->
        IMEService::class.java.getDeclaredMethod(
            "applyMergedCandidateOrder",
            String::class.java,
            List::class.java,
            Map::class.java,
            Continuation::class.java,
        ).apply { isAccessible = true }.invoke(
            service,
            input,
            candidates,
            emptyMap<String, Any>(),
            continuation,
        )
    }

    private fun convertWithFunctionKey(service: IMEService, keyCode: Int): String {
        ReflectionHelpers.callInstanceMethod<Boolean>(
            service,
            "handleConversionKeyFloating",
            ClassParameter.from(Int::class.javaPrimitiveType, keyCode),
            ClassParameter.from(String::class.java, inputFlow(service).value),
        )
        return inputFlow(service).value
    }

    @Test
    fun consecutiveScriptConversionsKeepTheOriginalRomajiUntilTheSequenceEnds() {
        val service = createService()
        assertEquals("ごおgぇ", typeCustom(service, "google"))
        assertEquals("google", convertWithFunctionKey(service, KeyEvent.KEYCODE_F10))
        assertEquals("ｇｏｏｇｌｅ", convertWithFunctionKey(service, KeyEvent.KEYCODE_F9))
        convertWithFunctionKey(service, KeyEvent.KEYCODE_F7)
        assertEquals("google", convertWithFunctionKey(service, KeyEvent.KEYCODE_F10))

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "clearPreeditAndConversionState",
            ClassParameter.from(kotlin.jvm.functions.Function0::class.java, {}),
        )
        assertEquals("ごおgぇ", typeCustom(service, "googxe"))
        assertEquals("googxe", convertWithFunctionKey(service, KeyEvent.KEYCODE_F10))
    }

    @Test
    fun kanaKeyOnRomajiLayoutStillUsesReverseLookupForRomajiCandidatesAndFunctionKeys() {
        val service = createService(romajiCandidatesEnabled = true)
        assertEquals("かな", typeCustom(service, "kaな"))
        val candidates = ReflectionHelpers.callInstanceMethod<List<Candidate>>(
            service,
            "getRomajiCandidates",
            ClassParameter.from(String::class.java, "かな"),
        ).map { it.string }
        val halfWidth = convertWithFunctionKey(service, KeyEvent.KEYCODE_F10)
        assertTrue("expected kana in $candidates and F10, got $halfWidth", "kana" in candidates && halfWidth == "kana")
    }

    @Test
    fun flexibleCustomQwerty_convertsSingleNBeforeConsonantsAndPunctuationWhileProtectingLiterals() {
        val service = createService()

        assertEquals("あんこ", typeCustom(service, "anko"))

        inputFlow(service).value = ""
        assertEquals("かんた", typeCustom(service, "kanta"))

        inputFlow(service).value = ""
        assertEquals("こんばんわ", typeCustom(service, "konbanwa"))

        inputFlow(service).value = ""
        assertEquals("かん。", typeCustom(service, "kan."))

        inputFlow(service).value = ""
        assertEquals("かん、", typeCustom(service, "kan,"))

        inputFlow(service).value = ""
        assertEquals("へっぉ", typeCustom(service, "hello"))

        // Literal path ending in 'n' must stay protected even when followed by a consonant
        inputFlow(service).value = ""
        service.applyCustomLayoutRomajiInput("/usr/bin", "/usr/bin", isMultiChar = true)
        service.applyCustomLayoutRomajiInput("k", "k", isMultiChar = false)
        assertEquals("/usr/bink", inputFlow(service).value)
    }

    @Test
    fun googleOnCustomAndStandardQwerty_surfacesGoogleNeverGoogxeWithRomajiPrefOnOrOff() = runBlocking {
        for (romajiPref in listOf(false, true)) {
            val customService = createService(
                mode = TenKeyQWERTYMode.Custom,
                isCustomRomajiMode = true,
                romajiCandidatesEnabled = romajiPref,
            )
            val customInput = typeCustom(customService, "google")
            assertEquals("ごおgぇ", customInput)
            val customCandidates = buildMergedCandidates(customService, customInput).map { it.string }
            assertTrue("custom pref=$romajiPref: $customCandidates", "google" in customCandidates)
            assertTrue("custom pref=$romajiPref: $customCandidates", "Google" in customCandidates)
            assertFalse("custom pref=$romajiPref must never emit googxe: $customCandidates", "googxe" in customCandidates)
            assertTrue(
                "custom pref=$romajiPref: google should appear in top 3, was $customCandidates",
                customCandidates.indexOf("google") in 1..2,
            )

            val stdService = createService(
                mode = TenKeyQWERTYMode.TenKeyQWERTYRomaji,
                isCustomRomajiMode = false,
                romajiCandidatesEnabled = romajiPref,
            )
            val stdInput = typeStandardQwerty(stdService, "google")
            assertEquals("ごおｇぇ", stdInput)
            val stdCandidates = buildMergedCandidates(stdService, stdInput).map { it.string }
            assertTrue("std pref=$romajiPref: $stdCandidates", "google" in stdCandidates)
            assertTrue("std pref=$romajiPref: $stdCandidates", "Google" in stdCandidates)
            assertFalse("std pref=$romajiPref must never emit googxe: $stdCandidates", "googxe" in stdCandidates)
            assertTrue(
                "std pref=$romajiPref: google should appear in top 3, was $stdCandidates",
                stdCandidates.indexOf("google") in 1..2,
            )
        }
    }

    @Test
    fun otherEnglishWordsAndNormalJapaneseWords_behaveAccuratelyInJapaneseMode() = runBlocking {
        val service = createService(romajiCandidatesEnabled = false)

        for ((word, expectedSurface) in listOf(
            "apple" to "あっpぇ",
            "hello" to "へっぉ",
            "line" to "ぃね",
            "login" to "ぉぎn",
        )) {
            inputFlow(service).value = ""
            val surface = typeCustom(service, word)
            assertEquals(expectedSurface, surface)
            val candidates = buildMergedCandidates(service, surface).map { it.string }
            assertTrue("$word -> $surface must include '$word': $candidates", word in candidates)
            assertTrue("$word -> $surface must appear near top: $candidates", candidates.indexOf(word) in 1..2)
        }

        // Flushing trailing 'n' on "login" ("ぉぎn" -> "ぉぎん") preserves exact raw "login"
        ReflectionHelpers.callInstanceMethod<Unit>(service, "flushCustomScreenComposition")
        assertEquals("ぉぎん", inputFlow(service).value)
        val flushedCandidates = buildMergedCandidates(service, "ぉぎん").map { it.string }
        assertTrue("Flushed login must keep 'login': $flushedCandidates", "login" in flushedCandidates)

        // Normal Japanese "anko" stays pure Japanese when romaji candidate pref is OFF
        inputFlow(service).value = ""
        assertEquals("あんこ", typeCustom(service, "anko"))
        val ankoOff = buildMergedCandidates(service, "あんこ").map { it.string }
        assertFalse("Pure Japanese 'anko' must not inject romaji when pref=false: $ankoOff", "anko" in ankoOff)

        // When pref is ON, "anko" yields exact "anko" (not "annco")
        ReflectionHelpers.setField(service, "conversionCandidatesRomajiEnablePreference", true)
        val ankoOn = buildMergedCandidates(service, "あんこ").map { it.string }
        assertTrue("pref=true must include exact 'anko': $ankoOn", "anko" in ankoOn)
        assertFalse("pref=true must not emit 'annco': $ankoOn", "annco" in ankoOn)
    }

    @Test
    fun ngWordFilterAndEnglishInputModeAreRespected() = runBlocking {
        val service = createService(romajiCandidatesEnabled = false)
        ReflectionHelpers.setField(service, "isNgWordEnable", true)
        ReflectionHelpers.getField<MutableStateFlow<List<NgWord>>>(service, "_ngWordsList").value =
            listOf(NgWord(yomi = "ごおgぇ", tango = "google", matchMode = NgWordMatchMode.EXACT))

        assertEquals("ごおgぇ", typeCustom(service, "google"))
        val filtered = buildMergedCandidates(service, "ごおgぇ").map { it.string }
        assertFalse("NG-blocked 'google' must not be injected: $filtered", "google" in filtered)
        assertTrue("Non-blocked 'Google' remains available: $filtered", "Google" in filtered)

        // PARTIAL NG word with empty yomi also filters injected candidates
        ReflectionHelpers.getField<MutableStateFlow<List<NgWord>>>(service, "_ngWordsList").value =
            listOf(NgWord(yomi = "", tango = "Google", matchMode = NgWordMatchMode.PARTIAL))
        val partialFiltered = buildMergedCandidates(service, "ごおgぇ").map { it.string }
        assertFalse("PARTIAL NG-blocked 'Google' must not be injected: $partialFiltered", "Google" in partialFiltered)
        assertTrue("Non-blocked 'google' remains available: $partialFiltered", "google" in partialFiltered)

        // Pure ASCII CapsLock input ("GOOGLE") preserves EnglishEngine native ordering
        val capsService = createService(romajiCandidatesEnabled = false)
        assertEquals("GOOGLE", typeCustom(capsService, "GOOGLE"))
        val capsCandidates = buildMergedCandidates(capsService, "GOOGLE").map { it.string }
        assertTrue("CapsLock GOOGLE should include GOOGLE: $capsCandidates", "GOOGLE" in capsCandidates)
        assertFalse(
            "Full-width ＧＯＯＧＬＥ must not displace ASCII GOOGLE to slot 0: $capsCandidates",
            capsCandidates.firstOrNull() == "ＧＯＯＧＬＥ",
        )

        // Switching to English input mode skips Japanese-mode rescue cleanly
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeEnglish)
        val untouched = invokeApplyMergedCandidateOrder(
            service,
            "ごおgぇ",
            listOf(Candidate("ごおgぇ", 3, 4u, 6000, fullLength = 4)),
        ).map { it.string }
        assertEquals(listOf("ごおgぇ"), untouched)
    }

    @Test
    fun cursorTailUndoRedoAndLifecycleCleanup_preserveAccuracyAndNeverLeakState() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(context))
        val keyboard = mock<FlickKeyboardView>()
        whenever(keyboard.hasConfiguredAction(KeyAction.UndoLastDelete)).thenReturn(true)
        binding.lazyHolderOrNull()!!.customLayoutDefault = keyboard

        val service = createService(romajiCandidatesEnabled = true)
        whenever(service.appPreference.undo_enable_preference).thenReturn(true)
        val connection = EditText(context).onCreateInputConnection(EditorInfo())
        ReflectionHelpers.setField(service, "mStartedInputConnection", connection)
        ReflectionHelpers.setField(service, "mainLayoutBinding", binding)

        assertEquals("ごおgぇ", typeCustom(service, "google"))
        assertEquals("google", tracker(service).rawRomajiFor("ごおgぇ"))

        // Cursor shrinkLeft + extendRight preserves tail and tracked romaji
        val state = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")
        state.shrinkLeft()
        assertEquals("ごおg", inputFlow(service).value)
        assertEquals("ぇ", tailRef(service).get())
        assertEquals("goog", tracker(service).rawRomajiFor("ごおg"))
        state.extendRight()
        assertEquals("ごおgぇ", inputFlow(service).value)
        assertEquals("", tailRef(service).get())
        assertEquals("google", tracker(service).rawRomajiFor("ごおgぇ"))

        // Backspace -> Undo -> Redo -> Undo preserves tracked romaji "google"
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "handleDeleteKeyTap",
            ClassParameter.from(String::class.java, inputFlow(service).value),
            ClassParameter.from(List::class.java, emptyList<Candidate>()),
        )
        assertEquals("ごおg", inputFlow(service).value)
        assertEquals("goog", tracker(service).rawRomajiFor("ごおg"))

        ReflectionHelpers.callInstanceMethod<Unit>(service, "undoLastHistoryEntry")
        assertEquals("ごおgぇ", inputFlow(service).value)
        assertEquals("google", tracker(service).rawRomajiFor("ごおgぇ"))

        ReflectionHelpers.callInstanceMethod<Unit>(service, "redoLastHistoryEntry")
        assertEquals("ごおg", inputFlow(service).value)
        assertEquals("goog", tracker(service).rawRomajiFor("ごおg"))

        ReflectionHelpers.callInstanceMethod<Unit>(service, "undoLastHistoryEntry")
        assertEquals("google", tracker(service).rawRomajiFor("ごおgぇ"))

        // Clearing composition releases tracked spans completely
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "clearPreeditAndConversionState",
            ClassParameter.from(kotlin.jvm.functions.Function0::class.java, {}),
        )
        assertTrue(tracker(service).isEmpty())
        assertNull(tracker(service).rawRomajiFor("ごおgぇ"))

        // Verify span snapshots hold no View/Context/Activity references and release cleanly on clear
        assertEquals("ごおgぇ", typeCustom(service, "google"))
        val spanListRef = java.lang.ref.WeakReference(tracker(service).snapshot())
        assertTrue(spanListRef.get() != null)
        assertTrue(
            "Span class must only store immutable String fields",
            ComposingRomajiTracker.Span::class.java.declaredFields
                .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .all { it.type == String::class.java },
        )
        tracker(service).clear()
        assertTrue(tracker(service).isEmpty())
    }

    @Test
    fun midWordCursorInsertPromoteTailAndSyncShiftAppend_preserveTrackedRomajiAtomically() {
        val service = createService(romajiCandidatesEnabled = true)
        val state = ReflectionHelpers.getField<PreeditCompositionState>(service, "preeditState")

        // Mid-word insertion: type "gogle" -> "ごgぇ", move left 2 -> "ご" | "gぇ", insert "o", extend right -> "google"
        assertEquals("ごgぇ", typeCustom(service, "gogle"))
        state.shrinkLeft()
        state.shrinkLeft()
        assertEquals("ご", inputFlow(service).value)
        assertEquals("gぇ", tailRef(service).get())
        service.applyCustomLayoutRomajiInput("o", "o", isMultiChar = false)
        assertEquals("ごお", inputFlow(service).value)
        assertEquals("gぇ", tailRef(service).get())
        state.extendRight()
        state.extendRight()
        assertEquals("ごおgぇ", inputFlow(service).value)
        assertEquals("google", tracker(service).rawRomajiFor("ごおgぇ"))

        // promoteTail after split preserves tail raw romaji ("gle")
        state.splitAt("ごおgぇ", 2)
        assertEquals("ごお", inputFlow(service).value)
        assertEquals("gぇ", tailRef(service).get())
        state.promoteTail()
        assertEquals("gぇ", inputFlow(service).value)
        assertEquals("", tailRef(service).get())
        assertEquals("gle", tracker(service).rawRomajiFor("gぇ"))

        // Pending literal append (used by QWERTY shift-tap) updates tracker synchronously inside beforeInputStringChange
        inputFlow(service).value = ""
        assertEquals("い", typeCustom(service, "i"))
        ReflectionHelpers.setField(service, "pendingLiteralRomajiAppend", Triple("い", "いP", "P"))
        inputFlow(service).value = "いP"
        assertNull(ReflectionHelpers.getField<Any?>(service, "pendingLiteralRomajiAppend"))
        assertEquals("iP", tracker(service).rawRomajiFor("いP"))
    }
}
