package com.kazumaproject.markdownhelperkeyboard.skin

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.ImageViewCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.input_mode_witch.InputModeSwitch
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.tenkey.TenKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardSkinViewLifecycleTest {
    private fun views(): List<ViewGroup> {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(),
            com.kazumaproject.markdownhelperkeyboard.R.style.Theme_MarkdownKeyboard)
        return listOf(TenKey(context, Robolectric.buildAttributeSet().build()),
            GojuonKeyboardView(context), QWERTYKeyboardView(context))
    }
    private fun apply(view: View, id: KeyboardSkinId) {
        val palette = KeyboardSkinRegistry.find(id)?.palette
        view.javaClass.methods.single { it.name == "applyKeyboardTheme" }.invoke(view,
            "custom", Configuration.UI_MODE_NIGHT_NO, false,
            palette?.background ?: 0xffabcdef.toInt(), palette?.key ?: 0xffededed.toInt(),
            palette?.specialKey ?: 0xffcccccc.toInt(), palette?.text ?: 0xff123456.toInt(),
            palette?.specialText ?: 0xff234567.toInt(), false, false, 0xff000000.toInt(), 255, 1, id)
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 640)
    }
    private fun geometry(view: View): List<Int> = buildList {
        addAll(listOf(view.id, view.left, view.top, view.right, view.bottom))
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(geometry(view.getChildAt(i)))
    }
    private fun pixels(view: View): Bitmap = Bitmap.createBitmap(1080,640,Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    @Test fun standardBubblesUseThemedNormalAndActiveColorsUnlessOverridden() {
        val views = views().filter { it is TenKey || it is GojuonKeyboardView }
        AppPreference.init(ApplicationProvider.getApplicationContext())
        AppPreference.key_popup_background_color = Color.DKGRAY
        AppPreference.key_popup_text_color = Color.CYAN
        for (id in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            val palette = requireNotNull(KeyboardSkinRegistry.find(id)).palette
            for (manual in listOf(false, true)) {
                AppPreference.key_popup_use_custom_color = manual
                for (view in views) {
                    val style = KeyboardVisualStyle.read(view.context, id)
                    style.apply(view)
                    if (view is TenKey) view.applyPopupViewStyle(requireNotNull(style.standardPopupStyle))
                    fun field(name: String) = view.javaClass.getDeclaredField(name).apply {
                        isAccessible = true
                    }.get(view)
                    val normal = field("bubbleViewLeft") as KeyWindowLayout
                    val active = field("bubbleViewActive") as KeyWindowLayout
                    assertEquals(KeyboardSkinId.DEFAULT, active.skinId)
                    assertEquals(if (manual) Color.DKGRAY else palette.key, normal.bubbleColor)
                    assertEquals(if (manual) Color.CYAN else palette.text, (field("popTextLeft") as TextView).currentTextColor)
                    assertEquals(if (manual) Color.DKGRAY else palette.selection, active.bubbleColor)
                    assertEquals(if (manual) Color.CYAN else palette.selectionText, (field("popTextActive") as TextView).currentTextColor)
                }
            }
        }
    }

    @Test fun skinCanBeAppliedOnFirstCreationBeforeAnyLegacyPopupExists() {
        views().forEach { apply(it, KeyboardSkinId.CUPERTINO_DARK) }
    }

    @Test fun enterUsesActionSurfaceAndInkAndReturnsToModifierStyle() {
        val skins = listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT,
            KeyboardSkinId.RAMUNE_GUMMY, KeyboardSkinId.CUPERTINO_LIGHT)
        for (view in views()) {
            val enter = view.findViewById<View>(when (view) {
                is TenKey -> com.kazumaproject.tenkey.R.id.key_enter
                is GojuonKeyboardView -> com.kazumaproject.gojuon_keyboard.R.id.key_enter
                else -> com.kazumaproject.qwerty_keyboard.R.id.key_return
            })
            for (id in skins) {
                apply(view, id)
                val skin = requireNotNull(KeyboardSkinRegistry.find(id))
                val role = if (id == KeyboardSkinId.CUPERTINO_LIGHT) SkinKeyRole.MODIFIER else SkinKeyRole.ACTION
                val expected = skin.keyDrawable(view.resources, qwerty = view is QWERTYKeyboardView, role = role)
                val actual = requireNotNull(enter.background)
                fun render(drawable: android.graphics.drawable.Drawable) =
                    Bitmap.createBitmap(144, 96, Bitmap.Config.ARGB_8888).also {
                        drawable.setBounds(0, 0, it.width, it.height)
                        drawable.draw(Canvas(it))
                    }
                val message = "$id ${view.javaClass.simpleName}"
                assertTrue(message, render(expected).sameAs(render(actual)))
                val ink = if (enter is ImageView) ImageViewCompat.getImageTintList(enter)?.defaultColor
                    else (enter as TextView).currentTextColor
                assertEquals(message, skin.palette.actionText, ink)
            }
        }
    }
    @Test fun roundTripPreservesKeyBoundsAndRestoresLegacyRendering() {
        views().forEach { view ->
            apply(view, KeyboardSkinId.DEFAULT)
            val before = pixels(view)
            val bounds = geometry(view)
            apply(view, KeyboardSkinId.CUPERTINO_LIGHT)
            assertEquals(view.javaClass.simpleName, bounds, geometry(view))
            apply(view, KeyboardSkinId.CUPERTINO_DARK)
            assertEquals(view.javaClass.simpleName, bounds, geometry(view))
            apply(view, KeyboardSkinId.CUPERTINO_CLASSIC)
            assertEquals(view.javaClass.simpleName, bounds, geometry(view))
            for (id in listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
                apply(view, id)
                assertEquals("$id ${view.javaClass.simpleName}", bounds, geometry(view))
            }
            apply(view, KeyboardSkinId.DEFAULT)
            assertTrue("Legacy pixels differ: ${view.javaClass.simpleName}", before.sameAs(pixels(view)))
        }
    }
    @Test fun materialDefaultRestoresIconTintsAfterColdAndWarmSkins() {
        for (cold in listOf(false, true)) {
            val view = views().first() as TenKey
            fun theme(id: KeyboardSkinId) {
                val palette = KeyboardSkinRegistry.find(id)?.palette
                view.applyKeyboardTheme(if (palette == null) "default" else "custom",
                    Configuration.UI_MODE_NIGHT_YES, true,
                    palette?.background ?: 0, palette?.key ?: 0, palette?.key ?: 0,
                    palette?.text ?: 0, palette?.text ?: 0, false, false, 0, 255, 1, id)
            }
            val button = view.findViewById<android.widget.ImageView>(com.kazumaproject.tenkey.R.id.key_delete)
            val original = androidx.core.widget.ImageViewCompat.getImageTintList(button)
            if (!cold) theme(KeyboardSkinId.DEFAULT)
            theme(KeyboardSkinId.CUPERTINO_LIGHT)
            theme(KeyboardSkinId.CUPERTINO_DARK)
            theme(KeyboardSkinId.CUPERTINO_CLASSIC)
            theme(KeyboardSkinId.DEFAULT)
            assertEquals(original, androidx.core.widget.ImageViewCompat.getImageTintList(button))
        }
    }

    @Test fun skinAppliesModeLabelRenderingToTenKeyAndGojuonAndDefaultRestoresVectors() {
        views().take(2).forEach { view ->
            val modeSwitchId = if (view is TenKey) {
                com.kazumaproject.tenkey.R.id.key_switch_key_mode
            } else {
                com.kazumaproject.gojuon_keyboard.R.id.key_switch_key_mode
            }
            val modeSwitch = view.findViewById<InputModeSwitch>(modeSwitchId)

            fun modeIconPixels(): Bitmap {
                val icon = requireNotNull(modeSwitch.drawable)
                return Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888).also {
                    val bounds = android.graphics.Rect(icon.bounds)
                    try {
                        icon.setBounds(0, 0, it.width, it.height)
                        icon.draw(Canvas(it))
                    } finally {
                        icon.bounds = bounds
                    }
                }
            }
            apply(view, KeyboardSkinId.DEFAULT)
            val original = modeIconPixels()
            apply(view, KeyboardSkinId.CUPERTINO_LIGHT)
            val skinned = modeIconPixels()
            val labelRgb = requireNotNull(KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT))
                .palette.specialText and 0x00ffffff
            val colors = IntArray(skinned.width * skinned.height)
            skinned.getPixels(colors, 0, skinned.width, 0, 0, skinned.width, skinned.height)
            assertTrue("${view.javaClass.simpleName} should draw an opaque selected label",
                colors.any { (it and 0x00ffffff) == labelRgb && Color.alpha(it) == 255 })
            assertTrue("${view.javaClass.simpleName} should draw dimmed inactive labels",
                colors.any { (it and 0x00ffffff) == labelRgb && Color.alpha(it) in 1..220 })

            apply(view, KeyboardSkinId.DEFAULT)
            assertTrue("${view.javaClass.simpleName} should restore its vector mode icon",
                original.sameAs(modeIconPixels()))
        }
    }

    @Test fun materialDefaultPixelsReturnAfterCupertinoForEveryBuiltInKeyboard() {
        views().forEach { view ->
            fun theme(id: KeyboardSkinId) {
                val palette = KeyboardSkinRegistry.find(id)?.palette
                view.javaClass.methods.single { it.name == "applyKeyboardTheme" }.invoke(view,
                    if (palette == null) "default" else "custom", Configuration.UI_MODE_NIGHT_NO, true,
                    palette?.background ?: 0, palette?.key ?: 0, palette?.key ?: 0,
                    palette?.text ?: 0, palette?.text ?: 0, false, false, 0, 255, 1, id)
                view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 1080, 640)
            }
            theme(KeyboardSkinId.DEFAULT)
            val before = pixels(view)
            theme(KeyboardSkinId.CUPERTINO_LIGHT)
            theme(KeyboardSkinId.CUPERTINO_DARK)
            theme(KeyboardSkinId.CUPERTINO_CLASSIC)
            theme(KeyboardSkinId.DEFAULT)
            val after = pixels(view)
            assertTrue("Material Default pixels differ: ${view.javaClass.simpleName}", before.sameAs(after))
        }
    }

}
