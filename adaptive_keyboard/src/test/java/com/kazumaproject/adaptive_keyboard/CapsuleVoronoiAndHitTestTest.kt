package com.kazumaproject.adaptive_keyboard

import com.kazumaproject.adaptive_keyboard.adaptation.NextCharWeightBooster
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.FieldRenderPalette
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleVoronoiAndHitTestTest {

    private val testPalette = FieldRenderPalette(
        backgroundArgb = 0xFFE0E5EC.toInt(),
        keyArgb = 0xFFF7F8FB.toInt(),
        specialKeyArgb = 0xFFD7DFEA.toInt(),
        actionKeyArgb = 0xFFC9E7FD.toInt(),
        pressedKeyArgb = 0xFFB5D4F5.toInt(),
        selectedKeyArgb = 0xFF2563EB.toInt(),
        borderArgb = 0xFFC3CDDA.toInt(),
    )

    @Test
    fun tenkeyExtremeWeightsNeverVanishAnyCell() {
        val base = AdaptivePresets.createTenkeyBase().mapIndexed { idx, k ->
            k.copy(sizeWeight = if (idx % 2 == 0) 1.45f else 0.65f)
        }
        val w = 240
        val h = 160
        val prepared = CapsuleVoronoiField.prepare(base, w, h, AdaptiveLayoutKind.TENKEY, 1f)
        val pixels = IntArray(w * h)
        val owners = ByteArray(w * h)
        CapsuleVoronoiField.renderToPixels(
            prepared = prepared,
            width = w,
            height = h,
            layoutKind = AdaptiveLayoutKind.TENKEY,
            palette = testPalette,
            gutterPx = 3f,
            cornerRadiusPx = 6f,
            pixels = pixels,
            ownerOut = owners,
        )

        val counts = IntArray(base.size)
        for (o in owners) {
            if (o >= 0) counts[o.toInt()]++
        }
        for (i in base.indices) {
            assertTrue("TenKey cell ${base[i].id} must not vanish (count=${counts[i]})", counts[i] > 20)
        }
    }

    @Test
    fun qwertyPresetRendersAll33CellsCleanly() {
        val profile = AdaptivePresets.createPresetProfile(
            kind = AdaptiveLayoutKind.QWERTY,
            gripTag = AdaptiveGripTag.TWO_HANDS,
            id = "test_qwerty",
            name = "Test",
        )
        assertEquals(35, profile.keys.size)
        assertNotNull(profile.keyById(AdaptivePresets.KEY_ID_GLOBE))
        assertNotNull(profile.keyById(AdaptivePresets.KEY_ID_SYM))
        assertNotNull(profile.keyById(AdaptivePresets.KEY_ID_TOUTEN))
        assertNotNull(profile.keyById(AdaptivePresets.KEY_ID_KUTEN))
        val w = 300
        val h = 180
        val prepared = CapsuleVoronoiField.prepare(profile.keys, w, h, AdaptiveLayoutKind.QWERTY, 1f)
        val pixels = IntArray(w * h)
        val owners = ByteArray(w * h)
        CapsuleVoronoiField.renderToPixels(
            prepared = prepared,
            width = w,
            height = h,
            layoutKind = AdaptiveLayoutKind.QWERTY,
            palette = testPalette,
            gutterPx = 2.5f,
            cornerRadiusPx = 5f,
            pixels = pixels,
            ownerOut = owners,
        )

        val counts = IntArray(profile.keys.size)
        for (o in owners) {
            if (o >= 0) counts[o.toInt()]++
        }
        for (i in profile.keys.indices) {
            assertTrue("QWERTY cell ${profile.keys[i].id} must not vanish (count=${counts[i]})", counts[i] > 10)
        }
    }

    @Test
    fun functionKeyGuardProtectsCharacterKeyBorderAgainstAccidentalDelete() {
        val keys = AdaptivePresets.createTenkeyBase()
        val sa = keys.first { it.id == "sa" }   // x = 0.70, y = 0.135
        val del = keys.first { it.id == "del" } // x = 0.90, y = 0.135
        val w = 400
        val h = 260
        // Slightly across the midpoint into Delete (0.81 > 0.80 midpoint)
        val borderX = ((sa.x + del.x) * 0.5f + 0.01f) * w
        val borderY = sa.y * h

        val guarded = AdaptiveHitTest.resolve(
            px = borderX,
            py = borderY,
            keys = keys,
            widthPx = w,
            heightPx = h,
            layoutKind = AdaptiveLayoutKind.TENKEY,
            functionKeyGuardEnabled = true,
        )
        val unguarded = AdaptiveHitTest.resolve(
            px = borderX,
            py = borderY,
            keys = keys,
            widthPx = w,
            heightPx = h,
            layoutKind = AdaptiveLayoutKind.TENKEY,
            functionKeyGuardEnabled = false,
        )

        assertNotNull(guarded)
        assertNotNull(unguarded)
        assertEquals("sa", guarded!!.key.id)
        assertTrue(guarded.guardPrevented)
        assertEquals("del", unguarded!!.key.id)
        assertFalse(unguarded.guardPrevented)
    }

    @Test
    fun nextCharWeightBoosterFavorsVowelAfterRomajiConsonant() {
        val keys = AdaptivePresets.createQwertyBase()
        val kKey = keys.first { it.id == "k" }
        val iKey = keys.first { it.id == "i" } // vowel
        val uKey = keys.first { it.id == "u" }
        val oKey = keys.first { it.id == "o" }
        val pKey = keys.first { it.id == "p" } // consonant next to o
        val w = 400
        val h = 240

        val boost = NextCharWeightBooster.computeBoostPx(
            layoutKind = AdaptiveLayoutKind.QWERTY,
            enabled = true,
            romajiMode = true,
            lastTypedChar = 'k',
            hasComposingText = true,
            keyboardWidthPx = w,
        )
        assertTrue((boost["o"] ?: 0f) > 0f)
        assertTrue((boost["i"] ?: 0f) > 0f)
        assertTrue((boost["u"] ?: 0f) > 0f)
        assertEquals(0f, boost["p"] ?: 0f, 1e-4f)

        // Tap just slightly onto P's side of the O/P border after typing 'k' -> boosted O wins!
        val midX = ((oKey.x + pKey.x) * 0.5f + 0.004f) * w
        val midY = oKey.y * h
        val boostedHit = AdaptiveHitTest.resolve(
            px = midX,
            py = midY,
            keys = keys,
            widthPx = w,
            heightPx = h,
            layoutKind = AdaptiveLayoutKind.QWERTY,
            functionKeyGuardEnabled = true,
            dynamicBoostPx = boost,
        )
        val plainHit = AdaptiveHitTest.resolve(
            px = midX,
            py = midY,
            keys = keys,
            widthPx = w,
            heightPx = h,
            layoutKind = AdaptiveLayoutKind.QWERTY,
            functionKeyGuardEnabled = true,
            dynamicBoostPx = emptyMap(),
        )
        assertEquals("o", boostedHit?.key?.id)
        assertEquals("p", plainHit?.key?.id)
        assertNotNull(kKey)
        assertNotNull(iKey)
        assertNotNull(uKey)
    }
}
