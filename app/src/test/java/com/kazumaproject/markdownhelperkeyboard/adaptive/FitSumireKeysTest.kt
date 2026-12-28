package com.kazumaproject.markdownhelperkeyboard.adaptive

import com.kazumaproject.adaptive_keyboard.adaptation.CalibrationMode
import com.kazumaproject.adaptive_keyboard.adaptation.NaturalTextCalibrator
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.swapKeyPlacements
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FitSumireKeysTest {
    private val kind = AdaptiveLayoutKind.TENKEY
    private val profiles = AdaptivePresets.builtInProfiles(kind)
    private val grid = profiles.single { it.gripTag == AdaptiveGripTag.STANDARD }
    private val toggle = KeyboardDefaultLayouts.createFinalLayout(
        KeyboardInputMode.HIRAGANA, emptyMap(), "toggle", "default",
    )

    @Test
    fun eachSumireChildKeepsItsTouchTargetAndLabelInAllThreeModes() {
        for (type in listOf("toggle", "flick", "switch-mode-effective")) {
            for (mode in KeyboardInputMode.entries) {
                val layout = KeyboardDefaultLayouts.createFinalLayout(
                    mode, mapOf("enter_key" to 1), type, "second-flick", useEnglishShiftKey = true,
                )
                assertTrue(layout.items.all { it is KeyItem })
                for (profile in profiles) {
                    val keys = fitSumireKeys(layout, profile)
                    val description = "$type/$mode/${profile.id}"
                    assertEquals(description, layout.items.size, keys.map { it.id }.distinct().size)
                    assertEquals(description, layout.keys.map { it.label }, keys.map { it.label })
                    assertEquals(AdaptiveKeyRole.ACTION, keys[layout.keys.indexOfFirst { it.keyId == "enter_key" }].role)
                    for (key in keys) {
                        val hit = AdaptiveHitTest.resolve(key.x * 1080, key.y * 660, keys, 1080, 660, kind)
                        assertEquals(description, key.id, hit?.key?.id)
                    }
                }
            }
        }
    }

    @Test
    fun swappedSpecialKeysFollowFinalPlacementIncludingTheTwoRowSlot() {
        val swapped = toggle.swapKeyPlacements("delete_key", "enter_key")
        val keys = fitSumireKeys(swapped, grid)
        val enter = keys[swapped.keys.indexOfFirst { it.keyId == "enter_key" }]
        val delete = keys[swapped.keys.indexOfFirst { it.keyId == "delete_key" }]
        assertEquals(AdaptivePresets.KEY_ID_DELETE, enter.id)
        assertEquals(AdaptiveKeyRole.ACTION, enter.role)
        assertEquals(0f, enter.halfSegY, 0f)
        assertEquals(AdaptiveKeyRole.SPECIAL, delete.role)
        assertEquals(AdaptivePresets.KEY_ID_ENTER, delete.id)
        assertTrue(delete.halfSegY > 0f)
        for (slot in listOf(AdaptivePresets.KEY_ID_SPACE, AdaptivePresets.KEY_ID_ENTER)) {
            val center = requireNotNull(grid.keyById(slot))
            val hit = AdaptiveHitTest.resolve(center.x * 1080, center.y * 660, keys, 1080, 660, kind)
            assertEquals(delete.id, hit?.key?.id)
        }
    }

    @Test
    fun guidesShareFinalSpecialKeysAndKeepTheExistingCalibrationSequence() {
        val swapped = toggle.swapKeyPlacements("delete_key", "enter_key")
        val guide = FitSumireGuide(swapped, emptyMap())
        val displayed = guide.display(grid)
        assertEquals(grid.habitSummary, displayed.habitSummary)
        assertEquals(swapped.keys.size, displayed.keys.size)
        val delete = swapped.keys.single { it.keyId == "delete_key" }
        val lower = requireNotNull(displayed.keyById(AdaptivePresets.KEY_ID_ENTER))
        assertEquals(delete.label, lower.label)
        assertEquals(delete.drawableResId, guide.icon(lower))
        for (id in listOf(AdaptivePresets.KEY_ID_SPACE, AdaptivePresets.KEY_ID_ENTER)) {
            val slot = guide.calibrationKeys.single { it.id == id }
            assertEquals(lower.label, slot.label)
            assertEquals(guide.icon(lower), guide.icon(slot))
        }
        for (mode in CalibrationMode.entries) {
            val original = NaturalTextCalibrator.buildSteps(kind, mode)
            val guided = NaturalTextCalibrator.buildSteps(kind, mode, guide.calibrationKeys)
            assertEquals(original.map { it.keyId to it.direction }, guided.map { it.keyId to it.direction })
            assertEquals(original.map { it.promptSentence }, guided.map { it.promptSentence })
        }
    }

    @Test
    fun savingProjectedEditsKeepsCanonicalSlotsWithoutApplyingTheSpanOffsetTwice() {
        val before = fitSumireKeys(toggle, grid)
        val edited = before.map {
            when (it.id) {
                "a" -> it.copy(x = 0.35f, baseX = 0.35f, flickScale = 1.25f)
                AdaptivePresets.KEY_ID_ENTER -> it.copy(y = 0.7f, baseY = 0.7f, sizeWeight = 1.15f)
                else -> it
            }
        }
        val saved = grid.withSumireEdits(before, grid.copy(keys = edited))
        assertEquals(grid.keys.map { it.id }, saved.keys.map { it.id })
        assertEquals(grid.keys.map { it.label }, saved.keys.map { it.label })
        assertEquals(grid.keyById(AdaptivePresets.KEY_ID_SPACE), saved.keyById(AdaptivePresets.KEY_ID_SPACE))
        val reloaded = fitSumireKeys(toggle, saved)
        val enter = reloaded.single { it.id == AdaptivePresets.KEY_ID_ENTER }
        assertEquals(0.7f, enter.y, 0.0001f)
        assertEquals(0.7f, enter.baseY, 0.0001f)
        assertEquals(1.15f, enter.sizeWeight, 0f)
        assertEquals(0.35f, reloaded.single { it.id == "a" }.x, 0.0001f)
        assertEquals(1.25f, reloaded.single { it.id == "a" }.flickScale, 0f)
    }
}
