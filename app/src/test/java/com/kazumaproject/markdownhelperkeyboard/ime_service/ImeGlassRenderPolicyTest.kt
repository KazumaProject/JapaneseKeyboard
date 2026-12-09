package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImeGlassRenderPolicyTest {

    @Test
    fun glassUsesTheSelectedBackgroundAlpha() {
        for (alpha in listOf(0, 128, 220, 255)) {
            assertEquals(alpha, ImeGlassRenderPolicy.backgroundAlpha(true, alpha))
        }
    }

    @Test
    fun backgroundAlphaIsClampedAndGlassOffLeavesTheThemeDrawableAlone() {
        assertEquals(0, ImeGlassRenderPolicy.backgroundAlpha(true, -1))
        assertEquals(255, ImeGlassRenderPolicy.backgroundAlpha(true, 256))
        assertNull(ImeGlassRenderPolicy.backgroundAlpha(false, 0))
    }

    @Test
    fun supportedBlurWindowUsesSystemBlur() {
        for (sdk in listOf(31, 36)) {
            assertEquals(ImeGlassRenderPolicy.SYSTEM_BLUR_RADIUS, blurRadius(sdkInt = sdk))
        }
    }

    @Test
    fun unavailableBlurIsDisabled() {
        assertEquals(0, blurRadius(sdkInt = 30))
        assertEquals(0, blurRadius(sdkInt = 37))
        assertEquals(0, blurRadius(crossWindowBlurEnabled = false))
    }

    @Test
    fun glassOffAndNonDockedModesDisableWindowBlur() {
        assertEquals(0, blurRadius(glassEnabled = false))
        assertEquals(0, blurRadius(floatingMode = true))
        assertEquals(0, blurRadius(physicalKeyboardEnabled = true))
        assertEquals(0, blurRadius(hardwareKeyboardConnected = true))
    }

    private fun blurRadius(
        sdkInt: Int = 36,
        glassEnabled: Boolean = true,
        floatingMode: Boolean = false,
        physicalKeyboardEnabled: Boolean = false,
        hardwareKeyboardConnected: Boolean = false,
        crossWindowBlurEnabled: Boolean = true,
    ) = ImeGlassRenderPolicy.windowBlurRadius(
        sdkInt = sdkInt,
        glassEnabled = glassEnabled,
        floatingMode = floatingMode,
        physicalKeyboardEnabled = physicalKeyboardEnabled,
        hardwareKeyboardConnected = hardwareKeyboardConnected,
        crossWindowBlurEnabled = crossWindowBlurEnabled,
    )
}
