package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.content.SharedPreferences
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.TfbiFlickRotation
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.TfbiFlickDirection
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.adaptive.AdaptivePreferences
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditTarget
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardController
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardSelection
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitSlot
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewSelection
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceSumireFlickRotationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences get() = PreferenceManager.getDefaultSharedPreferences(context)
    private lateinit var service: IMEService

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
        AppPreference.init(context)
        service = IMEService().apply { appPreference = AppPreference }
        ReflectionHelpers.callInstanceMethod<Unit>(service, "attachBaseContext",
            ClassParameter.from(Context::class.java, context))
    }

    @After
    fun clearPreferences() {
        preferences.edit().clear().commit()
    }

    @Test
    fun rotationPreferenceListenerUpdatesBothBuiltInTfbiStyles() {
        for (style in listOf("second-flick")) {
            AppPreference.sumire_keyboard_style = style
            ReflectionHelpers.setField(service, "sumireInputStyle", style)
            for ((rotation, direction) in listOf(
                TfbiFlickRotation.DEFAULT to TfbiFlickDirection.DOWN_LEFT,
                TfbiFlickRotation.CLOCKWISE to TfbiFlickDirection.UP_LEFT,
                TfbiFlickRotation.COUNTERCLOCKWISE to TfbiFlickDirection.DOWN_LEFT,
            )) {
                AppPreference.sumire_flick_rotation_preference = rotation
                notifyPreferenceChanged()
                val layout = ReflectionHelpers.callInstanceMethod<KeyboardLayout>(
                    service, "createSumireKeyboardLayout")
                val input = layout.twoStepFlickKeyMaps.getValue("か")
                        .getValue(TfbiFlickDirection.LEFT).getValue(direction)
                assertEquals("$style $rotation", "ぎ", input)
            }
        }
    }

    @Test
    fun unknownRestoredRotationReturnsRuntimeLayoutToDefault() {
        AppPreference.sumire_keyboard_style = "second-flick"
        ReflectionHelpers.setField(service, "sumireInputStyle", "second-flick")
        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()
        preferences.edit().putString(AppPreference.SUMIRE_FLICK_ROTATION_KEY, "unknown").commit()
        notifyPreferenceChanged()
        val layout = ReflectionHelpers.callInstanceMethod<KeyboardLayout>(
            service, "createSumireKeyboardLayout")
        assertEquals("ぎ", layout.twoStepFlickKeyMaps.getValue("か")
            .getValue(TfbiFlickDirection.LEFT).getValue(TfbiFlickDirection.DOWN_LEFT))
    }





    @Test
    fun switchingBetweenSumireAndFitKeepsTheFlickMapAndChangesOnlyTheFitSurface() {
        preferences.edit().putString(AdaptivePreferences.KEY_INPUT_METHOD, "sumire").commit()
        val (main, floating) = installSumireSurfaces()
        val docked = main.inflateCustomLayoutDefault()
        ReflectionHelpers.setField(service, "runtimeInputSharedPreferences", preferences)
        ReflectionHelpers.setField(service, "isKeyboardFloatingMode", true)
        ReflectionHelpers.setField(service, "keyboardOrder", listOf(KeyboardType.SUMIRE, KeyboardType.ADAPTIVE_TENKEY))
        fun sizeTarget() = ReflectionHelpers.callInstanceMethod<KeyboardLayoutEditTarget>(
            service, "sizeEditTarget", ClassParameter.from(TenKeyQWERTYMode::class.java, TenKeyQWERTYMode.Sumire))

        service.switchNextKeyboard()
        assertEquals(KeyboardType.ADAPTIVE_TENKEY, KeyboardPreviewSelection.current.value?.type)
        assertEquals(KeyboardLayoutEditTarget.AdaptiveTenKey, sizeTarget())
        assertNotNull(docked.keySurface)
        assertNotNull(floating.customLayoutFloating.keySurface)
        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()
        assertKaIColumn(docked, TfbiFlickDirection.UP_LEFT)
        assertKaIColumn(floating.customLayoutFloating, TfbiFlickDirection.UP_LEFT)

        service.switchNextKeyboard()
        assertEquals(KeyboardType.SUMIRE, KeyboardPreviewSelection.current.value?.type)
        assertEquals(KeyboardLayoutEditTarget.Sumire, sizeTarget())
        assertNull(docked.keySurface)
        assertNull(floating.customLayoutFloating.keySurface)
        assertKaIColumn(docked, TfbiFlickDirection.UP_LEFT)
    }

    @Test
    fun splitRotationRefreshKeepsFitGeometryOnJustTheSelectedPane() {
        preferences.edit().putString(AdaptivePreferences.KEY_INPUT_METHOD, "sumire").commit()
        val (main, fit) = installSumireSurfaces()
        val themed = main.root.context
        val regular = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(themed))
        ReflectionHelpers.setField(service, "splitController",
            SplitKeyboardController(themed, View(themed), {}, {}, {}))
        installSplitInput(SplitSlot.MAIN, fit, KeyboardType.ADAPTIVE_TENKEY)
        installSplitInput(SplitSlot.SUB, regular, KeyboardType.SUMIRE)
        ReflectionHelpers.setField(service, "activeSplitSlot", SplitSlot.MAIN)

        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()
        assertKaIColumn(fit.customLayoutFloating, TfbiFlickDirection.UP_LEFT)
        assertKaIColumn(regular.customLayoutFloating, TfbiFlickDirection.UP_LEFT)
        assertNotNull(fit.customLayoutFloating.keySurface)
        assertNull(regular.customLayoutFloating.keySurface)
    }

    @Test
    fun fitRestartUsesOnlyTheSelectedInputMethodsSavedMode() {
        val fit = KeyboardType.ADAPTIVE_TENKEY
        ReflectionHelpers.setField(service, "keyboardOrder", listOf(fit))
        ReflectionHelpers.setField(service, "tenkeyRestoreInputModeOnRestart", true)
        ReflectionHelpers.setField(service, "sumireRestoreInputModeOnRestart", true)
        AppPreference.tenkey_restore_input_mode_on_restart_preference = true
        AppPreference.sumire_restore_input_mode_on_restart_preference = true
        AppPreference.tenkey_last_input_mode_preference = "english"
        AppPreference.sumire_last_input_mode_preference = "number"
        fun restored() = ReflectionHelpers.callInstanceMethod<RestartInputModeState>(
            service, "resolveRestoredRestartInputModeState", ClassParameter.from(KeyboardType::class.java, fit))

        assertEquals(InputMode.ModeEnglish, restored().inputMode)
        preferences.edit().putString(AdaptivePreferences.KEY_INPUT_METHOD, "sumire").commit()
        assertEquals(InputMode.ModeNumber, restored().inputMode)
        setPresentedMode(TenKeyQWERTYMode.Sumire)
        ReflectionHelpers.setField(service, "currentInputModeForSession", InputMode.ModeJapanese)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "persistCurrentTenkeyOrSumireInputModeIfEnabled")
        assertEquals("japanese", AppPreference.sumire_last_input_mode_preference)
        assertEquals("english", AppPreference.tenkey_last_input_mode_preference)
        preferences.edit().putString(AdaptivePreferences.KEY_INPUT_METHOD, "tenkey").commit()
        assertEquals(InputMode.ModeEnglish, restored().inputMode)
    }

    @Test
    fun changingRotationOnFloatingSumireAlsoUpdatesCachedDockedLayout() {
        val (main, floating) = installSumireSurfaces()
        assertKaIColumn(main.inflateCustomLayoutDefault(), TfbiFlickDirection.DOWN_LEFT)
        assertKaIColumn(floating.customLayoutFloating, TfbiFlickDirection.DOWN_LEFT)
        ReflectionHelpers.setField(service, "isKeyboardFloatingMode", true)

        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()
        assertKaIColumn(floating.customLayoutFloating, TfbiFlickDirection.UP_LEFT)

        // Floating mode OFF renders the cached main surface without generating a new layout.
        ReflectionHelpers.setField(service, "isKeyboardFloatingMode", false)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "renderCurrentKeyboardSurface")
        assertKaIColumn(main.inflateCustomLayoutDefault(), TfbiFlickDirection.UP_LEFT)
    }

    @Test
    fun changingRotationDoesNotReplaceAnActiveCustomLayout() {
        val (main, floating) = installSumireSurfaces()
        setPresentedMode(TenKeyQWERTYMode.Custom)
        main.inflateCustomLayoutDefault().setKeyboard(KeyboardDefaultLayouts.defaultLayout())
        floating.customLayoutFloating.setKeyboard(KeyboardDefaultLayouts.defaultLayout())
        val mainLayout = layoutOf(main.inflateCustomLayoutDefault())
        val floatingLayout = layoutOf(floating.customLayoutFloating)

        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()

        assertSame(mainLayout, layoutOf(main.inflateCustomLayoutDefault()))
        assertSame(floatingLayout, layoutOf(floating.customLayoutFloating))
    }

    @Test
    fun splitRotationRefreshDefersTouchingKanaPaneAndKeepsOtherPaneAndInputSource() {
        val (main, floating) = installSumireSurfaces()
        val themed = main.root.context
        val kana = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(themed))
        setSumireLayout(kana.customLayoutFloating)
        floating.customLayoutFloating.setKeyboard(KeyboardDefaultLayouts.defaultLayout())
        ReflectionHelpers.setField(service, "splitController",
            SplitKeyboardController(themed, View(themed), {}, {}, {}))
        val kanaState = installSplitInput(SplitSlot.MAIN, kana, KeyboardType.SUMIRE)
        val customState = installSplitInput(SplitSlot.SUB, floating, KeyboardType.CUSTOM)
        ReflectionHelpers.setField(kanaState, "touching", true)
        ReflectionHelpers.setField(customState, "mode", TenKeyQWERTYMode.Custom)
        ReflectionHelpers.setField(customState, "presentedMode", TenKeyQWERTYMode.Custom)
        ReflectionHelpers.setField(service, "activeSplitSlot", SplitSlot.SUB)
        ReflectionHelpers.setField(service, "floatingKeyboardBinding", floating)
        setPresentedMode(TenKeyQWERTYMode.Custom)
        val customLayout = layoutOf(floating.customLayoutFloating)
        val dockedLayout = layoutOf(main.inflateCustomLayoutDefault())

        AppPreference.sumire_flick_rotation_preference = TfbiFlickRotation.CLOCKWISE
        notifyPreferenceChanged()

        assertKaIColumn(kana.customLayoutFloating, TfbiFlickDirection.DOWN_LEFT)
        val pending = ReflectionHelpers.getField<(() -> Unit)?>(kanaState, "pendingLayout")
        assertNotNull(pending)
        ReflectionHelpers.setField(kanaState, "touching", false)
        pending!!.invoke()
        assertKaIColumn(kana.customLayoutFloating, TfbiFlickDirection.UP_LEFT)
        assertSame(customLayout, layoutOf(floating.customLayoutFloating))
        assertSame(dockedLayout, layoutOf(main.inflateCustomLayoutDefault()))
        assertEquals(SplitSlot.SUB, ReflectionHelpers.getField<SplitSlot>(service, "activeSplitSlot"))
    }





    private fun installSumireSurfaces(
        style: String = "second-flick"
    ): Pair<MainLayoutBinding, FloatingKeyboardLayoutBinding> {
        val themed = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val main = MainLayoutBinding.inflate(LayoutInflater.from(themed))
        val floating = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(themed))
        ReflectionHelpers.setField(service, "mainLayoutBinding", main)
        ReflectionHelpers.setField(service, "floatingKeyboardBinding", floating)
        AppPreference.sumire_keyboard_style = style
        ReflectionHelpers.setField(service, "sumireInputStyle", style)
        setPresentedMode(TenKeyQWERTYMode.Sumire)
        setSumireLayout(main.inflateCustomLayoutDefault())
        setSumireLayout(floating.customLayoutFloating)
        return main to floating
    }

    private fun setPresentedMode(mode: TenKeyQWERTYMode) {
        ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(
            service, "_tenKeyQWERTYMode").value = mode
    }

    private fun setSumireLayout(view: FlickKeyboardView) {
        ReflectionHelpers.callInstanceMethod<Unit>(service, "setSumireLayoutTo",
            ClassParameter.from(FlickKeyboardView::class.java, view))
    }

    private fun layoutOf(view: FlickKeyboardView): KeyboardLayout =
        ReflectionHelpers.getField(view, "currentLayout")

    private fun assertKaIColumn(view: FlickKeyboardView, direction: TfbiFlickDirection) {
        assertEquals("ぎ", layoutOf(view).twoStepFlickKeyMaps.getValue("か")
            .getValue(TfbiFlickDirection.LEFT).getValue(direction))
    }

    private fun installSplitInput(
        slot: SplitSlot,
        binding: FloatingKeyboardLayoutBinding,
        type: KeyboardType
    ): Any {
        val stateType = Class.forName(IMEService::class.java.name + "\$SplitInputState")
        val constructor = stateType.declaredConstructors.single {
            it.parameterTypes.last().name.endsWith("DefaultConstructorMarker")
        }.apply { isAccessible = true }
        val args = constructor.parameterTypes.map<Class<*>, Any?> {
            when (it) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }.toTypedArray()
        arrayOf(slot, SplitKeyboardSelection(type), binding, SuggestionAdapter(),
            TenKeyQWERTYMode.Sumire, InputMode.ModeJapanese, false).copyInto(args)
        args[args.lastIndex - 1] = -128
        return constructor.newInstance(*args).also { state ->
            ReflectionHelpers.getField<MutableMap<SplitSlot, Any>>(service, "splitInputs")[slot] = state
        }
    }



    private fun notifyPreferenceChanged(key: String = AppPreference.SUMIRE_FLICK_ROTATION_KEY) {
        val listener = ReflectionHelpers.getField<SharedPreferences.OnSharedPreferenceChangeListener>(
            service, "runtimeInputPreferenceListener")
        listener.onSharedPreferenceChanged(preferences, key)
    }
}
