package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.widget.Button
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinationType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QwertyEnglishJapaneseKeyLabelsTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard
    )
    private lateinit var service: IMEService
    private lateinit var main: MainLayoutBinding

    @Before
    fun setUp() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().clear().commit()
        AppPreference.init(context)
        service = spy(IMEService().also {
            Reflect.callInstanceMethod<Unit>(
                it,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context)
            )
            it.appPreference = AppPreference
            it.englishEngine = mock()
            Reflect.setField(it, "listAdapter", mock<FloatingCandidateListAdapter>())
            Reflect.setField(it, "runtimeInputSharedPreferences", preferences)
        })
        doReturn(EditorInfo().apply { inputType = 1 }).whenever(service).getCurrentInputEditorInfo()
        main = MainLayoutBinding.inflate(LayoutInflater.from(context))
        Reflect.setField(service, "mainLayoutBinding", main)
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.ROMAJI, KeyboardType.QWERTY))
        Reflect.setField(service, "qwertyShowSwitchRomajiEnglishPreference", true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "setQWERTYKeyboard",
            ClassParameter.from(MainLayoutBinding::class.java, main)
        )
    }

    @After
    fun tearDown() {
        main.keyboardViewOrNull?.cancelTenKeyScope()
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    @Test
    fun preferenceDefaultsOffPersistsAndAppearsInSearchAndFavorites() {
        assertFalse(AppPreference.qwerty_english_japanese_key_labels_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).qwertyEnglishJapaneseKeyLabelsPreference)

        val key = AppPreference.QWERTY_ENGLISH_JAPANESE_KEY_LABELS_KEY
        val modern = SettingSearchIndex.searchable(context).single { it.key == key }
        val toggle = modern.destination as SettingDestinationType.SwitchPreference
        assertFalse(toggle.defaultValue)
        for (items in listOf(SettingSearchIndex.searchable(context), SettingSearchIndex.legacySearchable(context))) {
            val item = items.single { it.key == key }
            assertEquals(R.id.qwertyEnglishPreferenceFragment, SettingDestinations.destinationId(item.destination))
        }
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })

        AppPreference.qwerty_english_japanese_key_labels_preference = true
        AppPreference.init(context)
        assertTrue(AppPreference.qwerty_english_japanese_key_labels_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).qwertyEnglishJapaneseKeyLabelsPreference)
    }

    @Test
    fun qwertyViewUsesJapaneseLabelsInEnglishWhenEnabledWithoutBreakingRomajiOrPunctuation() {
        val view = main.inflateQwertyView()
        view.resetQWERTYKeyboard()
        assertEquals("space", view.snapshotUiState().spaceKeyText)
        assertEquals("return", view.snapshotUiState().enterKeyText)

        view.setUseJapaneseKeyLabelsInEnglish(true)
        assertEquals("空白", view.snapshotUiState().spaceKeyText)

        view.resetQWERTYKeyboard()
        view.renderUiState(view.snapshotUiState())
        assertEquals("空白", view.snapshotUiState().spaceKeyText)
        assertEquals("改行", view.snapshotUiState().enterKeyText)
        assertEquals(".", view.findViewById<Button>(com.kazumaproject.qwerty_keyboard.R.id.key_kuten).text.toString())
        assertEquals(",", view.findViewById<Button>(com.kazumaproject.qwerty_keyboard.R.id.key_touten).text.toString())

        view.setNumberView()
        assertEquals("空白", view.snapshotUiState().spaceKeyText)

        view.setCursorMode(true)
        assertEquals("", view.snapshotUiState().spaceKeyText)
        view.setCursorMode(false)
        assertEquals("空白", view.snapshotUiState().spaceKeyText)

        // Romaji composing label ("変換") must not be clobbered when toggling the English setting.
        view.setRomajiKeyboard("改行")
        view.setSpaceKeyText("変換")
        view.setUseJapaneseKeyLabelsInEnglish(false)
        assertEquals("変換", view.snapshotUiState().spaceKeyText)
    }

    @Test
    fun englishQwertyAndEditorActionsRespectJapaneseKeyLabelsSetting() {
        val cases = listOf(
            EditorInfo.IME_ACTION_NONE to ("return" to "改行"),
            EditorInfo.IME_ACTION_GO to ("go" to "実行"),
            EditorInfo.IME_ACTION_SEARCH to ("search" to "検索"),
            EditorInfo.IME_ACTION_SEND to ("send" to "送信"),
            EditorInfo.IME_ACTION_NEXT to ("next" to "次へ"),
            EditorInfo.IME_ACTION_PREVIOUS to ("previous" to "前へ"),
            EditorInfo.IME_ACTION_DONE to ("done" to "完了"),
        )

        for ((action, labels) in cases) {
            doReturn(EditorInfo().apply {
                inputType = 1
                imeOptions = action
            }).whenever(service).getCurrentInputEditorInfo()

            setJapaneseKeyLabelsEnabled(false)
            show(KeyboardType.QWERTY)
            val offState = main.inflateQwertyView().snapshotUiState()
            assertEquals("space", offState.spaceKeyText)
            assertEquals(labels.first, offState.enterKeyText)

            setJapaneseKeyLabelsEnabled(true)
            show(KeyboardType.QWERTY)
            val onState = main.inflateQwertyView().snapshotUiState()
            assertEquals("空白", onState.spaceKeyText)
            assertEquals(labels.second, onState.enterKeyText)
        }
    }

    @Test
    fun romajiToEnglishSwitchAndLiveRuntimeSyncUpdateLabelsImmediately() {
        doReturn(EditorInfo().apply {
            inputType = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }).whenever(service).getCurrentInputEditorInfo()

        setJapaneseKeyLabelsEnabled(false)
        show(KeyboardType.ROMAJI)
        assertEquals("空白", main.inflateQwertyView().snapshotUiState().spaceKeyText)
        assertEquals("検索", main.inflateQwertyView().snapshotUiState().enterKeyText)

        val listener = Reflect.getField<QWERTYKeyListener>(main.inflateQwertyView(), "qwertyKeyListener")
        listener.onReleasedQWERTYKey(QWERTYKey.QWERTYKeySwitchRomajiEnglish, null, null)
        assertEquals(InputMode.ModeEnglish, Reflect.getField<InputMode>(service, "currentInputModeForSession"))
        assertEquals("search", main.inflateQwertyView().snapshotUiState().enterKeyText)

        // Enabling preference live updates the already-displayed English QWERTY immediately.
        setJapaneseKeyLabelsEnabled(true)
        assertEquals("空白", main.inflateQwertyView().snapshotUiState().spaceKeyText)
        assertEquals("検索", main.inflateQwertyView().snapshotUiState().enterKeyText)

        // Disabling preference live reverts Space and Return labels back to English.
        setJapaneseKeyLabelsEnabled(false)
        assertEquals("space", main.inflateQwertyView().snapshotUiState().spaceKeyText)
        assertEquals("search", main.inflateQwertyView().snapshotUiState().enterKeyText)
    }

    @Test
    fun floatingDismissalRecomputesSpaceAndReturnLabelsAfterPreferenceChange() {
        doReturn(EditorInfo().apply {
            inputType = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }).whenever(service).getCurrentInputEditorInfo()

        setJapaneseKeyLabelsEnabled(false)
        show(KeyboardType.QWERTY)
        val mainQwerty = main.inflateQwertyView()
        assertEquals("space", mainQwerty.snapshotUiState().spaceKeyText)
        assertEquals("search", mainQwerty.snapshotUiState().enterKeyText)

        val floating = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(context))
        Reflect.setField(service, "floatingKeyboardBinding", floating)
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorMainQwertyStateToFloating",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        assertEquals("space", floating.qwertyViewFloating.snapshotUiState().spaceKeyText)
        assertEquals("search", floating.qwertyViewFloating.snapshotUiState().enterKeyText)

        // Change preference while floating is active, then dismiss floating back to main.
        setJapaneseKeyLabelsEnabled(true)
        assertEquals("空白", floating.qwertyViewFloating.snapshotUiState().spaceKeyText)
        assertEquals("検索", floating.qwertyViewFloating.snapshotUiState().enterKeyText)

        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorFloatingQwertyStateToMain",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        Reflect.setField(service, "isKeyboardFloatingMode", false)
        assertEquals("空白", mainQwerty.snapshotUiState().spaceKeyText)
        assertEquals("検索", mainQwerty.snapshotUiState().enterKeyText)

        // Reverse toggle while floating and verify composing label recalculation too.
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorMainQwertyStateToFloating",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        setJapaneseKeyLabelsEnabled(false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorFloatingQwertyStateToMain",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        Reflect.setField(service, "isKeyboardFloatingMode", false)
        assertEquals("space", mainQwerty.snapshotUiState().spaceKeyText)
        assertEquals("search", mainQwerty.snapshotUiState().enterKeyText)

        // Composing text while floating + enabling Japanese labels recomputes to 空白 / 確定 on return.
        Reflect.setField(service, "isKeyboardFloatingMode", true)
        Reflect.getField<MutableStateFlow<String>>(service, "_inputString").value = "hello"
        setJapaneseKeyLabelsEnabled(true)
        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorFloatingQwertyStateToMain",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        Reflect.setField(service, "isKeyboardFloatingMode", false)
        assertEquals("空白", mainQwerty.snapshotUiState().spaceKeyText)
        assertEquals("確定", mainQwerty.snapshotUiState().enterKeyText)

        setJapaneseKeyLabelsEnabled(false)
        Reflect.callInstanceMethod<Unit>(
            service,
            "mirrorFloatingQwertyStateToMain",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        assertEquals("space", mainQwerty.snapshotUiState().spaceKeyText)
        assertEquals("done", mainQwerty.snapshotUiState().enterKeyText)
        Reflect.getField<MutableStateFlow<String>>(service, "_inputString").value = ""
    }

    @Test
    fun romajiEnglishSwitchWithEnglishDirectInputUpdatesReturnLabelAfterBehaviorRefresh() {
        doReturn(EditorInfo().apply {
            inputType = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }).whenever(service).getCurrentInputEditorInfo()
        Reflect.setField(service, "qwertyEnglishDirectInputPreference", true)

        val listener = Reflect.getField<QWERTYKeyListener>(main.inflateQwertyView(), "qwertyKeyListener")
        for (japaneseLabelsInEnglish in listOf(false, true)) {
            setJapaneseKeyLabelsEnabled(japaneseLabelsInEnglish)
            show(KeyboardType.ROMAJI)
            Reflect.callInstanceMethod<Unit>(
                service,
                "refreshBaselineInputBehaviorForCurrentKeyboard",
                ClassParameter.from(String::class.java, "test init")
            )
            assertEquals("検索", main.inflateQwertyView().snapshotUiState().enterKeyText)

            // Switching to English forces DIRECT_COMMIT, so Enter acts as Enter (not IME_ACTION_SEARCH).
            listener.onReleasedQWERTYKey(QWERTYKey.QWERTYKeySwitchRomajiEnglish, null, null)
            assertEquals(InputMode.ModeEnglish, Reflect.getField<InputMode>(service, "currentInputModeForSession"))
            assertEquals(
                if (japaneseLabelsInEnglish) "改行" else "return",
                main.inflateQwertyView().snapshotUiState().enterKeyText
            )

            // Switching back to Japanese Romaji restores COMPOSING, so Enter returns to IME_ACTION_SEARCH.
            listener.onReleasedQWERTYKey(QWERTYKey.QWERTYKeySwitchRomajiEnglish, null, null)
            assertEquals(InputMode.ModeJapanese, Reflect.getField<InputMode>(service, "currentInputModeForSession"))
            assertEquals("検索", main.inflateQwertyView().snapshotUiState().enterKeyText)
        }
    }

    private fun setJapaneseKeyLabelsEnabled(enabled: Boolean) {
        AppPreference.qwerty_english_japanese_key_labels_preference = enabled
        Reflect.callInstanceMethod<Unit>(service, "syncQwertyEnglishJapaneseKeyLabelsPreference")
    }

    private fun show(type: KeyboardType) = Reflect.callInstanceMethod<Unit>(
        service,
        "showResolvedKeyboard",
        ClassParameter.from(KeyboardType::class.java, type)
    )
}
