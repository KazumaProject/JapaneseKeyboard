package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.FloatingCandidateListAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.InkTouchDispatchFrameLayout
import com.kazumaproject.markdownhelperkeyboard.repository.TextMacroRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserTemplateRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.text_macro.database.TextMacro
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ImeSelectionPopupThemeTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).apply {
        get().setTheme(R.style.Theme_MarkdownKeyboard)
    }.setup().get()
    private val appEditor = EditText(activity).apply { setText("hello"); setSelection(length()) }
    private val appConnection = appEditor.onCreateInputConnection(android.view.inputmethod.EditorInfo())
    private val root = InkTouchDispatchFrameLayout(activity)
    private val binding = mock<MainLayoutBinding>().apply {
        whenever(getRoot()).thenReturn(this@ImeSelectionPopupThemeTest.root)
        ReflectionHelpers.setField(this, "shortcutToolbarRecyclerview", androidx.recyclerview.widget.RecyclerView(activity))
        ReflectionHelpers.setField(this, "keyboardBackgroundContainer", this@ImeSelectionPopupThemeTest.root)
        ReflectionHelpers.setField(this, "suggestionViewParent", androidx.constraintlayout.widget.ConstraintLayout(activity))
        ReflectionHelpers.setField(this, "candidateTabLayout", com.google.android.material.tabs.TabLayout(activity))
    }
    private val service = spy(IMEService()).also { service ->
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "attachBaseContext",
            ClassParameter.from(Context::class.java, activity),
        )
        service.zenzRuntimeClient = mock()
        service.appPreference = mock<AppPreference>()
        service.userTemplateRepository = mock<UserTemplateRepository>()
        service.textMacroRepository = mock<TextMacroRepository>()
        ReflectionHelpers.setField(service, "mainLayoutBinding", binding)
        ReflectionHelpers.setField(service, "isInputViewActive", true)
        ReflectionHelpers.setField(service, "listAdapter", mock<FloatingCandidateListAdapter>())
        ReflectionHelpers.setField(service, "keyboardOrder", listOf(
            com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType.TENKEY,
            com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType.QWERTY,
        ))
        ReflectionHelpers.setField(service, "currentKeyboardOrder", 0)
        doReturn(Dialog(activity)).whenever(service).getWindow()
        doReturn(android.view.LayoutInflater.from(activity)).whenever(service).getLayoutInflater()
        doAnswer { appConnection }.whenever(service).getCurrentInputConnection()
        doAnswer {
            android.view.inputmethod.EditorInfo().apply {
                inputType = android.text.InputType.TYPE_CLASS_TEXT
            }
        }.whenever(service).getCurrentInputEditorInfo()
        activity.setContentView(FrameLayout(activity).apply {
            addView(appEditor)
            addView(root, FrameLayout.LayoutParams(-1, 600, Gravity.BOTTOM))
        })
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1920)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val popup get() = ReflectionHelpers.getField<PopupWindow?>(service, "keyboardSelectionPopupWindow")

    @After
    fun cleanup() {
        ReflectionHelpers.callInstanceMethod<Unit>(service, "dismissKeyboardSelectionPopups")
        listOf("scope", "ioScope").forEach {
            ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
        }
        Dispatchers.resetMain()
    }

    @Test
    fun resolveAppliesSkinsCupertinoClassicCustomBorderAndLiquidGlass() {
        val skins = listOf(
            KeyboardSkinId.SUMIRE_BLOOM,
            KeyboardSkinId.NIGHT_SAKURA,
            KeyboardSkinId.FIREFLY_NIGHT,
            KeyboardSkinId.CUPERTINO_LIGHT,
            KeyboardSkinId.CUPERTINO_DARK,
        )
        for (skinId in skins) {
            val palette = requireNotNull(KeyboardSkinRegistry.find(skinId)).palette
            val colors = ImeSelectionPopupTheme.resolve(
                CandidatePanelColors.resolve(activity, palette, null, cupertinoClassic = false),
            )
            assertEquals(palette.key, colors.containerBackground)
            assertEquals(palette.text, colors.textPrimary)
            assertEquals(palette.selection, colors.itemSelectedBackground)
            assertEquals(palette.selectionText, colors.itemSelectedText)
            assertEquals(255, Color.alpha(colors.containerBackground))
        }

        val classicPalette = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_CLASSIC)).palette
        val classicColors = ImeSelectionPopupTheme.resolve(
            CandidatePanelColors.resolve(activity, classicPalette, null, cupertinoClassic = true),
        )
        assertEquals(255, Color.alpha(classicColors.containerBackground))
        assertFalse(classicColors.isDarkSurface)

        val customPanel = CandidatePanelColors(
            background = Color.parseColor("#0F2926"),
            candidate = Color.TRANSPARENT,
            text = Color.parseColor("#E8F8F5"),
            pressed = Color.parseColor("#2E6D63"),
            selection = Color.parseColor("#4FD1C5"),
            selectionText = Color.parseColor("#0C201E"),
        )
        val borderColor = Color.parseColor("#FFCC00")
        val customColors = ImeSelectionPopupTheme.resolve(
            customPanel,
            customBorderEnabled = true,
            customBorderColor = borderColor,
            customBorderWidthPx = 4,
            liquidGlassEnabled = true,
            glassAlpha = 100,
        )
        assertEquals(210, Color.alpha(customColors.containerBackground))
        assertEquals(borderColor, customColors.borderColor)
        assertEquals(4, customColors.borderWidthPx)
        assertTrue(customColors.isDarkSurface)
        assertEquals(Color.parseColor("#0F2926"), ColorUtils.setAlphaComponent(customColors.containerBackground, 255))
    }

    @Test
    fun dateTemplateAndMacroPopupsApplySelectedSkinColorsAndHeaders() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        ReflectionHelpers.getField<CoroutineScope>(service, "ioScope").cancel()
        ReflectionHelpers.setField(
            service,
            "ioScope",
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        )
        val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.NIGHT_SAKURA))
        ReflectionHelpers.setField(service, "keyboardSkinId", KeyboardSkinId.NIGHT_SAKURA)
        whenever(service.userTemplateRepository.allTemplatesSuspend()).thenReturn(
            listOf(UserTemplate(word = "お疲れ様です", reading = "おつかれ", posIndex = 0, posScore = 0)),
        )
        whenever(service.textMacroRepository.getAllEnabled()).thenReturn(
            listOf(TextMacro(id = 1L, name = "日報", reading = "にっぽう", body = "today")),
        )

        val cases = listOf(
            "showCurrentDateListPopup" to activity.getString(R.string.shortcut_popup_title_date),
            "showUserTemplateListPopup" to activity.getString(R.string.shortcut_popup_title_template),
            "showTextMacroListPopup" to activity.getString(R.string.shortcut_popup_title_text_macro),
        )

        for ((method, expectedTitle) in cases) {
            ReflectionHelpers.callInstanceMethod<Unit>(service, method)
            advanceUntilIdle()
            val shown = requireNotNull(popup)
            val panel = (shown.contentView as FrameLayout).getChildAt(0)
            val bg = panel.background as GradientDrawable
            assertEquals(skin.palette.key, bg.color?.defaultColor)

            val header = panel.findViewById<View>(R.id.popup_header_container)
            val titleView = panel.findViewById<TextView>(R.id.popup_header_title)
            val countView = panel.findViewById<TextView>(R.id.popup_header_count)
            assertEquals(View.VISIBLE, header.visibility)
            assertEquals(expectedTitle, titleView.text.toString())
            assertEquals(skin.palette.text, titleView.currentTextColor)
            assertEquals(View.VISIBLE, countView.visibility)

            val list = panel.findViewById<ListView>(R.id.popup_listview)
            val divider = panel.findViewById<View>(R.id.popup_header_divider)
            shown.contentView.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            shown.contentView.layout(0, 0, 1080, 1920)
            assertTrue("divider must keep its 1dp height instead of expanding to AT_MOST budget", divider.measuredHeight <= 4)
            assertTrue("list must remain visible below the header", list.measuredHeight > 0)
            assertTrue("popup content must include both header and list", panel.measuredHeight > header.measuredHeight + 20)
            val row = list.adapter.getView(0, null, list)
            val rowText = row.findViewById<TextView>(android.R.id.text1)
            assertTrue(row.background is RippleDrawable)
            assertEquals(skin.palette.text, rowText.currentTextColor)
            shown.dismiss()
        }
    }

    @Test
    fun keyboardSwitchPopupHighlightsCheckedItemAndUsesCustomThemeColors() {
        val customBg = Color.parseColor("#0F2926")
        val customKey = Color.parseColor("#1A3F3A")
        val customText = Color.parseColor("#E8F8F5")
        val customAccent = Color.parseColor("#4FD1C5")
        val customOnAccent = Color.parseColor("#0C201E")

        ReflectionHelpers.setField(service, "keyboardSkinId", KeyboardSkinId.DEFAULT)
        ReflectionHelpers.setField(service, "keyboardThemeMode", "custom")
        ReflectionHelpers.setField(service, "customThemeBgColor", customBg)
        ReflectionHelpers.setField(service, "customThemeKeyColor", customKey)
        ReflectionHelpers.setField(service, "customThemeKeyTextColor", customText)
        ReflectionHelpers.setField(service, "customThemeCandidateTextColor", customText)
        ReflectionHelpers.setField(service, "customThemeSpecialKeyColor", customAccent)
        ReflectionHelpers.setField(service, "customThemeSpecialKeyTextColor", customOnAccent)

        ReflectionHelpers.callInstanceMethod<Unit>(service, "showListPopup")
        val shown = requireNotNull(popup)
        val panel = (shown.contentView as FrameLayout).getChildAt(0)
        assertEquals(customKey, (panel.background as GradientDrawable).color?.defaultColor)
        assertEquals(
            activity.getString(R.string.shortcut_popup_title_keyboard_switch),
            panel.findViewById<TextView>(R.id.popup_header_title).text.toString(),
        )

        val list = panel.findViewById<ListView>(R.id.popup_listview)
        val checkedRow = list.adapter.getView(0, null, list)
        assertEquals(customOnAccent, checkedRow.findViewById<TextView>(android.R.id.text1).currentTextColor)
        assertEquals(View.VISIBLE, checkedRow.findViewById<ImageView>(R.id.popup_item_check).visibility)

        val uncheckedRow = list.adapter.getView(1, null, list)
        assertEquals(customText, uncheckedRow.findViewById<TextView>(android.R.id.text1).currentTextColor)
        assertEquals(View.GONE, uncheckedRow.findViewById<ImageView>(R.id.popup_item_check).visibility)

        shown.dismiss()
        assertNull(popup)
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "imeSwitchPopupWindow"))
    }

    @Test
    fun dpadNavigationHighlightsTheDateThatEnterCommits() {
        val skin = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.NIGHT_SAKURA))
        ReflectionHelpers.setField(service, "keyboardSkinId", KeyboardSkinId.NIGHT_SAKURA)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "showCurrentDateListPopup")
        val list = requireNotNull(popup).contentView.findViewById<ListView>(R.id.popup_listview)
        fun press(keyCode: Int) {
            assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(
                service,
                "handleImeSwitchPopupKeyDown",
                ClassParameter.from(Int::class.javaPrimitiveType, keyCode),
            ))
            shadowOf(Looper.getMainLooper()).idle()
        }

        press(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(1, list.checkedItemPosition)
        val selected = list.adapter.getView(1, null, list) as TextView
        assertEquals(skin.palette.selectionText, selected.currentTextColor)
        val value = selected.text.toString()
        val recycled = list.adapter.getView(0, selected, list) as TextView
        assertEquals(skin.palette.text, recycled.currentTextColor)
        press(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals("hello$value", appEditor.text.toString())
        assertNull(popup)
    }

    @Test
    fun dpadNavigationUpdatesKeyboardSwitchHighlightAndCheckmark() {
        val customAccent = Color.parseColor("#4FD1C5")
        val customOnAccent = Color.parseColor("#0C201E")
        val customText = Color.parseColor("#E8F8F5")

        ReflectionHelpers.setField(service, "keyboardSkinId", KeyboardSkinId.DEFAULT)
        ReflectionHelpers.setField(service, "keyboardThemeMode", "custom")
        ReflectionHelpers.setField(service, "customThemeBgColor", Color.parseColor("#0F2926"))
        ReflectionHelpers.setField(service, "customThemeKeyColor", Color.parseColor("#1A3F3A"))
        ReflectionHelpers.setField(service, "customThemeKeyTextColor", customText)
        ReflectionHelpers.setField(service, "customThemeCandidateTextColor", customText)
        ReflectionHelpers.setField(service, "customThemeSpecialKeyColor", customAccent)
        ReflectionHelpers.setField(service, "customThemeSpecialKeyTextColor", customOnAccent)

        ReflectionHelpers.callInstanceMethod<Unit>(service, "showListPopup")
        val shown = requireNotNull(popup)
        val panel = (shown.contentView as FrameLayout).getChildAt(0)
        val list = panel.findViewById<ListView>(R.id.popup_listview)
        assertEquals(0, list.checkedItemPosition)

        val handled = ReflectionHelpers.callInstanceMethod<Boolean>(
            service,
            "handleImeSwitchPopupKeyDown",
            ClassParameter.from(Int::class.javaPrimitiveType, android.view.KeyEvent.KEYCODE_DPAD_DOWN),
        )
        assertTrue(handled)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, list.checkedItemPosition)

        val row0 = list.adapter.getView(0, null, list)
        val row1 = list.adapter.getView(1, null, list)
        assertEquals(customText, row0.findViewById<TextView>(android.R.id.text1).currentTextColor)
        assertEquals(View.GONE, row0.findViewById<ImageView>(R.id.popup_item_check).visibility)
        assertEquals(customOnAccent, row1.findViewById<TextView>(android.R.id.text1).currentTextColor)
        assertEquals(View.VISIBLE, row1.findViewById<ImageView>(R.id.popup_item_check).visibility)
        shown.dismiss()
    }

    @Test
    fun dismissedPopupsReleaseServiceReferencesWithoutLeaking() {
        ReflectionHelpers.callInstanceMethod<Unit>(service, "showCurrentDateListPopup")
        val datePopup = requireNotNull(popup)
        datePopup.dismiss()

        assertNull(popup)
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "imeSwitchPopupWindow"))
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "ngWordRegistrationPopup"))
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "clipboardEditorPopup"))
        assertTrue(
            ReflectionHelpers.getField<Set<*>>(service, "ngWordRegistrationEditors").isEmpty(),
        )
        assertFalse(
            ReflectionHelpers.getField<Boolean>(
                service,
                "isKeyboardSelectionPopupBackInvokedCallbackRegistered",
            ),
        )

        ReflectionHelpers.callInstanceMethod<Unit>(service, "showListPopup")
        val switchPopupRef = WeakReference(requireNotNull(popup))
        val switchPopup = requireNotNull(switchPopupRef.get())
        assertNotNull(ReflectionHelpers.getField<PopupWindow?>(service, "imeSwitchPopupWindow"))
        ReflectionHelpers.setField(service, "ngWordRegistrationPopup", switchPopup)
        ReflectionHelpers.setField(service, "ngWordRegistrationEditors", setOf(appEditor))
        ReflectionHelpers.setField(service, "clipboardEditorPopup", switchPopup)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "dismissKeyboardSelectionPopups")

        assertFalse(switchPopup.isShowing)
        assertNull(popup)
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "imeSwitchPopupWindow"))
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "ngWordRegistrationPopup"))
        assertNull(ReflectionHelpers.getField<PopupWindow?>(service, "clipboardEditorPopup"))
        assertTrue(
            ReflectionHelpers.getField<Set<*>>(service, "ngWordRegistrationEditors").isEmpty(),
        )
        assertFalse(
            ReflectionHelpers.getField<Boolean>(
                service,
                "isKeyboardSelectionPopupBackInvokedCallbackRegistered",
            ),
        )
    }
}
