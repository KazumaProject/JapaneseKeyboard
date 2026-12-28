package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.graphics.Color
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceInputThemePaletteTest {

    @Test
    fun paletteMaintainsReadableContrastAcrossLightDarkCustomSkinsAndAdversarialColors() {
        val ctx = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val cases = mutableListOf(
            "default" to CandidatePanelColors.resolve(ctx),
            "dark_custom" to CandidatePanelColors(
                background = 0xFF141218.toInt(),
                candidate = 0xFF211F26.toInt(),
                text = 0xFFE6E0E9.toInt(),
                pressed = 0xFF332D41.toInt(),
                selection = 0xFFD0BCFF.toInt(),
                selectionText = 0xFF381E72.toInt(),
                icon = 0xFFCAC4D0.toInt(),
            ),
            "light_custom" to CandidatePanelColors(
                background = 0xFFFFF8F0.toInt(),
                candidate = 0xFFFFFFFF.toInt(),
                text = 0xFF241A10.toInt(),
                pressed = 0xFFF2E5D5.toInt(),
                selection = 0xFF8C4A00.toInt(),
                selectionText = Color.WHITE,
                icon = 0xFF52443A.toInt(),
            ),
            "cupertino_transparent_candidate" to CandidatePanelColors.resolve(ctx, cupertinoClassic = true),
            // Adversarial custom theme where user picked identical bg/text colors -> contrast guard must intervene
            "adversarial_same_color" to CandidatePanelColors(
                background = 0xFF111111.toInt(),
                candidate = 0xFF111111.toInt(),
                text = 0xFF151515.toInt(),
                pressed = 0xFF111111.toInt(),
                selection = 0xFF121212.toInt(),
                selectionText = 0xFF131313.toInt(),
                icon = 0xFF141414.toInt(),
            ),
        )
        for (skinId in KeyboardSkinId.entries) {
            val palette = KeyboardSkinRegistry.find(skinId)?.palette ?: continue
            cases.add("skin_${skinId.name}" to CandidatePanelColors.resolve(ctx, skin = palette))
        }

        for ((name, panelColors) in cases) {
            val vp = VoiceInputPalette.fromPanelColors(panelColors)
            val textContrast = ColorUtils.calculateContrast(
                ColorUtils.setAlphaComponent(vp.primaryText, 255),
                ColorUtils.setAlphaComponent(vp.barBackground, 255),
            )
            assertTrue("$name primaryText contrast too low: $textContrast", textContrast >= 4.5)

            val stopContrast = ColorUtils.calculateContrast(
                ColorUtils.setAlphaComponent(vp.primaryButtonText, 255),
                ColorUtils.setAlphaComponent(vp.primaryButtonBg, 255),
            )
            assertTrue("$name stopButton contrast too low: $stopContrast", stopContrast >= 4.0)

            val cancelContrast = ColorUtils.calculateContrast(
                ColorUtils.setAlphaComponent(vp.secondaryButtonIcon, 255),
                ColorUtils.setAlphaComponent(vp.secondaryButtonBg, 255),
            )
            assertTrue("$name cancelButton contrast too low: $cancelContrast", cancelContrast >= 4.0)

            val badgeContrast = ColorUtils.calculateContrast(
                ColorUtils.setAlphaComponent(vp.badgeText, 255),
                ColorUtils.setAlphaComponent(vp.badgeBg, 255),
            )
            assertTrue("$name badge contrast too low: $badgeContrast", badgeContrast >= 4.0)
        }
    }

    @Test
    fun applyPaletteUpdatesAlreadyInflatedBarAndOverlayInPlace() {
        val ctx = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val barHost = FrameLayout(ctx)
        val overlayHost = FrameLayout(ctx)
        val controller = VoiceInputStatusViewController(ctx, {}, {})
        controller.attachHosts(barHost, overlayHost)

        val lightPalette = VoiceInputPalette.fromPanelColors(
            CandidatePanelColors(
                background = 0xFFE0E5EC.toInt(),
                candidate = 0xFFF0F0F3.toInt(),
                text = 0xFF2E484F.toInt(),
                pressed = 0xFFD1D9E6.toInt(),
                selection = 0xFF0061A4.toInt(),
                selectionText = Color.WHITE,
            ),
        )
        val darkPalette = VoiceInputPalette.fromPanelColors(
            CandidatePanelColors(
                background = 0xFF141218.toInt(),
                candidate = 0xFF211F26.toInt(),
                text = 0xFFE6E0E9.toInt(),
                pressed = 0xFF332D41.toInt(),
                selection = 0xFFD0BCFF.toInt(),
                selectionText = 0xFF381E72.toInt(),
            ),
        )

        controller.applyPalette(lightPalette)
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                rmsNormalized = 0.6f,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
            ),
        )
        val barRoot = barHost.getChildAt(0) as LinearLayout
        val lightTitleColor = findFirstTextView(barRoot)!!.currentTextColor

        controller.applyPalette(darkPalette)
        val darkTitleColor = findFirstTextView(barRoot)!!.currentTextColor
        assertNotEquals("Bar text color must update dynamically on theme switch", lightTitleColor, darkTitleColor)

        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                rmsNormalized = 0.6f,
                continuous = true,
                uiStyle = VoiceInputUiStyle.OVERLAY,
            ),
        )
        val overlayRoot = overlayHost.getChildAt(0) as LinearLayout
        val overlayDarkText = findFirstTextView(overlayRoot)!!.currentTextColor
        controller.applyPalette(lightPalette)
        val overlayLightText = findFirstTextView(overlayRoot)!!.currentTextColor
        assertNotEquals("Overlay text color must update dynamically on theme switch", overlayDarkText, overlayLightText)
    }

    @Test
    fun statusControllerDisplaysLanguageBadgeAndClearsViewsOnDestroy() {
        val ctx = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)
        val barHost = FrameLayout(ctx)
        val overlayHost = FrameLayout(ctx)
        val controller = VoiceInputStatusViewController(ctx, {}, {})
        controller.attachHosts(barHost, overlayHost)

        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.PREPARING,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
                showLanguageSelector = false,
                activeLanguage = "ja-JP",
            ),
        )
        val barRoot = barHost.getChildAt(0) as LinearLayout
        val barTitle = findFirstTextView(barRoot)!!
        val barTitleParams = barTitle.layoutParams as LinearLayout.LayoutParams
        assertEquals(0, barTitleParams.width)
        assertEquals(1f, barTitleParams.weight, 0.001f)
        assertTrue(findTextViews(barRoot).any { it.text.toString() == ctx.getString(R.string.voice_keyboard_lang_ja) && it.visibility == android.view.View.VISIBLE })

        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                continuous = true,
                uiStyle = VoiceInputUiStyle.OVERLAY,
                showLanguageSelector = false,
                activeLanguage = "en-US",
            ),
        )
        val overlayRoot = overlayHost.getChildAt(0) as LinearLayout
        assertTrue(findTextViews(overlayRoot).any { it.text.toString() == ctx.getString(R.string.voice_keyboard_lang_en) && it.visibility == android.view.View.VISIBLE })
        val badge = findTextViews(overlayRoot).single { it.text.toString() == "EN" }
        val korean = SystemVoiceUiState(
            phase = SystemVoiceInputPhase.LISTENING,
            uiStyle = VoiceInputUiStyle.OVERLAY,
            activeLanguage = "ko-KR",
            showLanguageSelector = false,
        )
        controller.render(korean)
        assertEquals("한국어", badge.text.toString())
        controller.render(korean.copy(showLanguageSelector = true))
        assertEquals(android.view.View.GONE, badge.visibility)

        val barViewsObj = org.robolectric.util.ReflectionHelpers.getField<Any>(controller, "barViews")
        val overlayViewsObj = org.robolectric.util.ReflectionHelpers.getField<Any>(controller, "overlayViews")
        val barStop = org.robolectric.util.ReflectionHelpers.getField<android.view.View>(barViewsObj, "stopButton")
        val barCancel = org.robolectric.util.ReflectionHelpers.getField<android.view.View>(barViewsObj, "cancelButton")
        val overlayMic = org.robolectric.util.ReflectionHelpers.getField<android.view.View>(overlayViewsObj, "micButton")
        val overlayStop = org.robolectric.util.ReflectionHelpers.getField<android.view.View>(overlayViewsObj, "stopButton")
        val overlayCancel = org.robolectric.util.ReflectionHelpers.getField<android.view.View>(overlayViewsObj, "cancelButton")
        assertTrue(barStop.hasOnClickListeners())
        assertTrue(overlayStop.hasOnClickListeners())

        controller.destroy()
        assertEquals(0, barHost.childCount)
        assertEquals(0, overlayHost.childCount)
        assertEquals(false, barStop.hasOnClickListeners())
        assertEquals(false, barCancel.hasOnClickListeners())
        assertEquals(false, overlayMic.hasOnClickListeners())
        assertEquals(false, overlayStop.hasOnClickListeners())
        assertEquals(false, overlayCancel.hasOnClickListeners())
        org.junit.Assert.assertNull(org.robolectric.util.ReflectionHelpers.getField(controller, "barViews"))
        org.junit.Assert.assertNull(org.robolectric.util.ReflectionHelpers.getField(controller, "overlayViews"))
        org.junit.Assert.assertNull(org.robolectric.util.ReflectionHelpers.getField(controller, "currentBarHost"))
        org.junit.Assert.assertNull(org.robolectric.util.ReflectionHelpers.getField(controller, "currentOverlayHost"))
    }

    private fun findTextViews(group: LinearLayout): List<TextView> = buildList {
        for (i in 0 until group.childCount) {
            when (val child = group.getChildAt(i)) {
                is TextView -> add(child)
                is LinearLayout -> addAll(findTextViews(child))
            }
        }
    }

    private fun findFirstTextView(group: LinearLayout): TextView? {
        for (i in 0 until group.childCount) {
            when (val child = group.getChildAt(i)) {
                is TextView -> return child
                is LinearLayout -> findFirstTextView(child)?.let { return it }
            }
        }
        return null
    }
}
