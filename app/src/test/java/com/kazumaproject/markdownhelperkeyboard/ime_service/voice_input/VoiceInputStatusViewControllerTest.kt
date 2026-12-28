package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceInputStatusViewControllerTest {

    private val context: Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        R.style.Theme_MarkdownKeyboard,
    )

    @Test
    fun barAndOverlayOptionCStrip_renderFavoritesActiveLanguageAndCallbacks() {
        val barHost = FrameLayout(context)
        val overlayHost = FrameLayout(context)
        val selectedLanguages = mutableListOf<String>()
        var addClicks = 0
        val controller = VoiceInputStatusViewController(
            context = context,
            onStopClick = {},
            onCancelClick = {},
            onLanguageSelected = { selectedLanguages += it },
            onAddLanguageClick = { addClicks++ },
        )
        controller.attachHosts(barHost, overlayHost)

        // Bar mode with active language NOT in favorites -> active language prepended & checked.
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                rmsNormalized = 0.3f,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
                activeLanguage = "fr-FR",
                quickLanguages = listOf("ja-JP", "en-US", "ko-KR"),
                showLanguageSelector = true,
            ),
        )
        val barRoot = barHost.getChildAt(0) as LinearLayout
        val barStripScroll = barRoot.getChildAt(2) as HorizontalScrollView
        val barStripRow = barStripScroll.getChildAt(0) as LinearLayout
        assertTrue(barStripScroll.isVisible)
        assertEquals(5, barStripRow.childCount) // FR ✓, 日本語, EN, 한국어, ＋
        assertEquals("FR ✓", (barStripRow.getChildAt(0) as TextView).text.toString())
        assertEquals("日本語", (barStripRow.getChildAt(1) as TextView).text.toString())
        assertEquals("EN", (barStripRow.getChildAt(2) as TextView).text.toString())
        assertEquals("한국어", (barStripRow.getChildAt(3) as TextView).text.toString())
        assertEquals("＋", (barStripRow.getChildAt(4) as TextView).text.toString())

        barStripRow.getChildAt(3).performClick()
        barStripRow.getChildAt(4).performClick()
        assertEquals(listOf("ko-KR"), selectedLanguages)
        assertEquals(1, addClicks)

        // RMS updates MUST NOT rebuild chip TextView instances.
        val cachedChipRef = barStripRow.getChildAt(0)
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                rmsNormalized = 0.85f,
                continuous = true,
                uiStyle = VoiceInputUiStyle.BAR,
                activeLanguage = "fr-FR",
                quickLanguages = listOf("ja-JP", "en-US", "ko-KR"),
                showLanguageSelector = true,
            ),
        )
        assertSame(cachedChipRef, barStripRow.getChildAt(0))

        // Overlay mode with selector visible.
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                rmsNormalized = 0.4f,
                uiStyle = VoiceInputUiStyle.OVERLAY,
                activeLanguage = "en-US",
                quickLanguages = listOf("ja-JP", "en-US"),
                showLanguageSelector = true,
            ),
        )
        val overlayRoot = overlayHost.getChildAt(0) as LinearLayout
        val overlayStripScroll = overlayRoot.getChildAt(0) as HorizontalScrollView
        val overlayStripRow = overlayStripScroll.getChildAt(0) as LinearLayout
        assertTrue(overlayStripScroll.isVisible)
        assertEquals(3, overlayStripRow.childCount) // 日本語, EN ✓, ＋
        assertEquals("EN ✓", (overlayStripRow.getChildAt(1) as TextView).text.toString())
        overlayStripRow.getChildAt(0).performClick()
        overlayStripRow.getChildAt(2).performClick()
        assertEquals(listOf("ko-KR", "ja-JP"), selectedLanguages)
        assertEquals(2, addClicks)

        // Hiding selector hides strip on BOTH bar and overlay, and shrinks bar height.
        val barHeightVisible = controller.resolveBarHeightPx(barHost, 1080, showLanguageSelector = true)
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                uiStyle = VoiceInputUiStyle.BAR,
                activeLanguage = "ja-JP",
                quickLanguages = listOf("ja-JP", "en-US"),
                showLanguageSelector = false,
            ),
        )
        assertFalse(barStripScroll.isVisible)
        val barHeightHidden = controller.resolveBarHeightPx(barHost, 1080, showLanguageSelector = false)
        assertTrue(
            "Bar height with selector ($barHeightVisible) must be taller than hidden ($barHeightHidden)",
            barHeightVisible > barHeightHidden,
        )

        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                uiStyle = VoiceInputUiStyle.OVERLAY,
                showLanguageSelector = false,
            ),
        )
        assertFalse(overlayStripScroll.isVisible)
    }

    @Test
    fun applyPaletteUpdatesChipsAndDestroyClearsViewsAndListeners() {
        val barHost = FrameLayout(context)
        val overlayHost = FrameLayout(context)
        val controller = VoiceInputStatusViewController(context, {}, {})
        controller.attachHosts(barHost, overlayHost)
        controller.render(
            SystemVoiceUiState(
                phase = SystemVoiceInputPhase.LISTENING,
                uiStyle = VoiceInputUiStyle.BAR,
                activeLanguage = "ja-JP",
                quickLanguages = listOf("ja-JP", "en-US"),
                showLanguageSelector = true,
            ),
        )
        val barRoot = barHost.getChildAt(0) as LinearLayout
        val barStripRow = (barRoot.getChildAt(2) as HorizontalScrollView).getChildAt(0) as LinearLayout
        val chip = barStripRow.getChildAt(0) as TextView
        val chips = List(barStripRow.childCount) { barStripRow.getChildAt(it) }
        val lightColor = chip.currentTextColor

        controller.applyPalette(
            VoiceInputPalette.fromPanelColors(
                CandidatePanelColors(
                    background = 0xFF141218.toInt(),
                    candidate = 0xFF211F26.toInt(),
                    text = 0xFFE6E0E9.toInt(),
                    pressed = 0xFF332D41.toInt(),
                    selection = 0xFFD0BCFF.toInt(),
                    selectionText = Color.BLACK,
                ),
            ),
        )
        assertTrue(lightColor != chip.currentTextColor)
        assertEquals(3, chips.size) // Two languages and the add button.
        chips.forEach { assertTrue(it.hasOnClickListeners()) }

        controller.destroy()
        assertEquals(0, barHost.childCount)
        assertEquals(0, overlayHost.childCount)
        assertEquals(0, barStripRow.childCount)
        chips.forEach {
            assertNull(it.parent)
            assertFalse("Chip click listener must be cleared on destroy", it.hasOnClickListeners())
        }
    }
}
