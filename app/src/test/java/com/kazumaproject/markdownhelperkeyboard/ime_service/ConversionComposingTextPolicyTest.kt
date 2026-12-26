package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionComposingTextPolicyTest {

    @Test
    fun returnsFalseWhenSettingIsDisabled() {
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = false,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = false,
            )
        )
    }

    @Test
    fun returnsTrueWhenEnabledAndNoHigherPriorityFeatureIsActive() {
        assertTrue(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = false,
            )
        )
    }

    @Test
    fun liveConversionTakesPriorityOverKeepComposingText() {
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = true,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = false,
            )
        )
    }

    @Test
    fun bunsetsuSeparationAndSessionTakePriorityOverKeepComposingText() {
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = true,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = false,
            )
        )
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = true,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = false,
            )
        )
    }

    @Test
    fun physicalKeyboardTakesPriorityOverKeepComposingText() {
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = true,
                fromPhysicalKeyboard = false,
            )
        )
        assertFalse(
            ConversionComposingTextPolicy.shouldPreserveComposingText(
                keepComposingTextOnConversion = true,
                isLiveConversionEnabled = false,
                isBunsetsuSeparationEnabled = false,
                isBunsetsuSessionActive = false,
                isPhysicalKeyboardActive = false,
                fromPhysicalKeyboard = true,
            )
        )
    }
}
