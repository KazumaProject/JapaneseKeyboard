package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.updateKeyDataKeepingPlacement
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.AutoSizeButton
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceCustomKeyboardGuideTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private lateinit var service: IMEService
    private lateinit var binding: MainLayoutBinding

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        preferences.edit().clear().commit()
        AppPreference.init(context)
        service = IMEService().apply { appPreference = AppPreference }
        Reflect.callInstanceMethod<Unit>(service, "attachBaseContext", ClassParameter.from(Context::class.java, context))
        Reflect.setField(service, "runtimeInputSharedPreferences", preferences)
        val inflater = LayoutInflater.from(ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard))
        binding = MainLayoutBinding.inflate(inflater)
        Reflect.setField(service, "mainLayoutBinding", binding)

        val template = KeyboardDefaultLayouts.createQwertyTemplateLayout()
        val keyId = requireNotNull(template.keys.single { it.label == "q" }.keyId)
        val flickMap = mapOf(FlickDirection.TAP to FlickAction.Input("q"), FlickDirection.UP to FlickAction.Input("1"))
        val layout = template.updateKeyDataKeepingPlacement(keyId) {
            it.copy(keyType = KeyType.PETAL_FLICK, isFlickable = true, qwertyConfig = null)
        }.copy(flickKeyMaps = mapOf(keyId to listOf(flickMap)))
        val selected = CustomKeyboardLayout(
            layoutId = 1, name = "Custom QWERTY", columnCount = layout.columnCount, rowCount = layout.rowCount
        )
        service.keyboardRepository = spy(KeyboardRepository(mock())).also {
            doReturn(flowOf(layout)).whenever(it).getFullLayout(selected.layoutId)
        }
        Reflect.setField(service, "customLayouts", listOf(selected))
    }

    @After
    fun tearDown() {
        binding.keyboardViewOrNull?.cancelTenKeyScope()
        listOf("scope", "ioScope").forEach { Reflect.getField<CoroutineScope>(service, it).cancel() }
        Reflect.getField<ExecutorCoroutineDispatcher>(service, "kanaKanjiConversionDispatcher").close()
        preferences.edit().clear().commit()
        Dispatchers.resetMain()
    }

    @Test
    fun returningFromSumireRestoresCustomGuides() = runTest {
        showCustomKeyboardAlongside(KeyboardType.SUMIRE)

        service.switchNextKeyboard()
        assertMode(TenKeyQWERTYMode.Sumire)
        service.switchNextKeyboard()
        awaitCustomLayout()

        assertMode(TenKeyQWERTYMode.Custom)
        assertEquals("1", upGuide())

        AppPreference.flick_keymap_guide_layout = false
        AppPreference.sumire_keymap_guide_japanese = true
        syncRuntimeInputPreferences()
        service.switchNextKeyboard()
        service.switchNextKeyboard()
        awaitCustomLayout()
        assertNull(upGuide())
    }

    @Test
    fun returningFromQwertyRestoresCustomGuides() = runTest {
        showCustomKeyboardAlongside(KeyboardType.QWERTY)

        service.switchNextKeyboard()
        assertMode(TenKeyQWERTYMode.TenKeyQWERTY)
        service.switchNextKeyboard()
        awaitCustomLayout()
        assertEquals("1", upGuide())

        service.switchNextKeyboard()
        assertMode(TenKeyQWERTYMode.TenKeyQWERTY)
        // The IME also syncs preferences when the input view reopens on QWERTY.
        syncRuntimeInputPreferences()
        service.switchNextKeyboard()
        awaitCustomLayout()

        assertMode(TenKeyQWERTYMode.Custom)
        assertEquals("1", upGuide())
    }

    @Test
    fun guideTextSizeAndMaxCharactersSyncLiveWithoutRestartingInput() = runTest {
        showCustomKeyboardAlongside(KeyboardType.QWERTY)

        assertEquals(9f, currentGuideTextSizeSp(), 0.01f)

        AppPreference.flick_guide_text_size_sp_preference = 15
        AppPreference.flick_guide_max_characters_preference = 3
        syncRuntimeInputPreferences()

        assertEquals(15f, currentGuideTextSizeSp(), 0.01f)
        assertEquals(15f, qButtonGuideTextSizeSp(), 0.01f)
        assertEquals(3, currentGuideMaxCodePoints())

        AppPreference.flick_guide_text_size_sp_preference = 6
        syncRuntimeInputPreferences()

        assertEquals(6f, currentGuideTextSizeSp(), 0.01f)
        assertEquals(6f, qButtonGuideTextSizeSp(), 0.01f)
    }

    @Test
    fun preferenceListenerSyncsCustomGuideTextSizeAndKeyTextSizeOnFloatingSurface() = runTest {
        showCustomKeyboardAlongside(KeyboardType.QWERTY)
        val floating = com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding.inflate(
            LayoutInflater.from(ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard))
        )
        try {
            Reflect.setField(service, "floatingKeyboardBinding", floating)
            val layout = service.keyboardRepository.getFullLayout(1L).let {
                val flow = it
                var result: com.kazumaproject.custom_keyboard.data.KeyboardLayout? = null
                flow.collect { loaded -> result = loaded }
                requireNotNull(result)
            }
            Reflect.callInstanceMethod<Unit>(
                service,
                "setKeyboardWithDeleteKeyFlickPreferences",
                ClassParameter.from(com.kazumaproject.custom_keyboard.view.FlickKeyboardView::class.java, floating.customLayoutFloating),
                ClassParameter.from(com.kazumaproject.custom_keyboard.data.KeyboardLayout::class.java, layout),
                ClassParameter.from(Boolean::class.javaPrimitiveType, true)
            )

            val listener = Reflect.getField<android.content.SharedPreferences.OnSharedPreferenceChangeListener>(
                service,
                "runtimeInputPreferenceListener"
            )
            AppPreference.flick_guide_text_size_sp_preference = 13
            listener.onSharedPreferenceChanged(preferences, AppPreference.FLICK_GUIDE_TEXT_SIZE_SP_KEY)
            AppPreference.flick_key_text_size_sp = 20f
            listener.onSharedPreferenceChanged(preferences, AppPreference.FLICK_KEY_TEXT_SIZE_SP_KEY)

            assertEquals(13f, currentGuideTextSizeSp(), 0.01f)
            assertEquals(13f, Reflect.getField<Float>(floating.customLayoutFloating, "flickGuideTextSizeSp"), 0.01f)
            assertEquals(20f, Reflect.getField<Float>(binding.inflateCustomLayoutDefault(), "defaultTextSize"), 0.01f)
            assertEquals(20f, Reflect.getField<Float>(floating.customLayoutFloating, "defaultTextSize"), 0.01f)
        } finally {
            floating.keyboardViewFloating.cancelTenKeyScope()
            Reflect.setField(service, "floatingKeyboardBinding", null)
        }
    }

    @Test
    fun runtimeSyncPreservesSumirePerModeGuideSizeOverride() = runTest {
        showCustomKeyboardAlongside(KeyboardType.SUMIRE)

        AppPreference.setModeKeySize(
            "sumire",
            com.kazumaproject.custom_keyboard.data.KeyboardInputMode.HIRAGANA,
            guide = true,
            size = 14f
        )
        AppPreference.flick_guide_text_size_sp_preference = 7
        service.switchNextKeyboard()
        assertMode(TenKeyQWERTYMode.Sumire)

        syncRuntimeInputPreferences()
        assertEquals(14f, currentGuideTextSizeSp(), 0.01f)

        service.switchNextKeyboard()
        awaitCustomLayout()
        assertMode(TenKeyQWERTYMode.Custom)
        assertEquals(7f, currentGuideTextSizeSp(), 0.01f)
    }

    @Test
    fun pendingCustomLayoutDoesNotReplaceSumireAfterAnotherSwitch() = runTest {
        showCustomKeyboardAlongside(KeyboardType.SUMIRE)

        service.switchNextKeyboard()
        service.switchNextKeyboard()
        service.switchNextKeyboard()
        assertMode(TenKeyQWERTYMode.Sumire)
        val sumireKey = binding.inflateCustomLayoutDefault().getChildAt(0)

        awaitCustomLayout()
        assertSame(sumireKey, binding.inflateCustomLayoutDefault().getChildAt(0))
    }

    private suspend fun showCustomKeyboardAlongside(other: KeyboardType) {
        Reflect.setField(service, "keyboardOrder", listOf(KeyboardType.CUSTOM, other))
        Reflect.callInstanceMethod<Unit>(service, "showResolvedKeyboard",
            ClassParameter.from(KeyboardType::class.java, KeyboardType.CUSTOM))
        awaitCustomLayout()
        assertNull(upGuide())
        AppPreference.flick_keymap_guide_layout = true
        syncRuntimeInputPreferences()
        assertEquals("1", upGuide())
    }

    private fun syncRuntimeInputPreferences() =
        Reflect.callInstanceMethod<Unit>(service, "syncRuntimeInputPreferences")

    private suspend fun awaitCustomLayout() {
        Reflect.getField<Job>(service, "customKeyboardRenderJob").join()
    }

    private fun assertMode(expected: TenKeyQWERTYMode) {
        assertEquals(expected, Reflect.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value)
    }

    private fun upGuide(): String? {
        val q = qButton()
        return Reflect.getField<AutoSizeButton.FlickGuideLabels?>(q, "flickGuideLabels")?.up
    }

    private fun qButton(): AutoSizeButton {
        val keyboard = binding.inflateCustomLayoutDefault()
        return (0 until keyboard.childCount).asSequence().map { keyboard.getChildAt(it) }
            .filterIsInstance<AutoSizeButton>().single { it.text.toString() == "q" }
    }

    private fun currentGuideTextSizeSp(): Float =
        Reflect.getField(binding.inflateCustomLayoutDefault(), "flickGuideTextSizeSp")

    private fun qButtonGuideTextSizeSp(): Float =
        requireNotNull(Reflect.getField<Float?>(qButton(), "flickGuideTextSizeSp"))

    private fun currentGuideMaxCodePoints(): Int =
        Reflect.getField(binding.inflateCustomLayoutDefault(), "flickGuideMaxCodePoints")
}
