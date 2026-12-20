package com.kazumaproject.core.domain.skin

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardSkinIdTest {
    @Test fun illustratedAndGestureSkinsShareDefaultPopups() {
        val illustrated = setOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY,
            KeyboardSkinId.INDIGO_INK, KeyboardSkinId.NIGHT_SAKURA, KeyboardSkinId.JADE_INK,
            KeyboardSkinId.INK_CUSTOM)
        for (id in KeyboardSkinId.entries) {
            assertEquals(id in illustrated, id.hasFlow)
            val gesture = id == KeyboardSkinId.ISSEN || id == KeyboardSkinId.HIKIAME
            assertEquals(gesture, id.isKeyGesture)
            assertEquals(if (id in illustrated || gesture) KeyboardSkinId.DEFAULT else id, id.popupSkinId)
        }
    }

    @Test fun missingOrUnavailableSkinKeepsLegacyKeyboard() {
        listOf(null, "", "removed_skin", "custom", "CUPERTINO_LIGHT").forEach {
            assertEquals(KeyboardSkinId.DEFAULT, KeyboardSkinId.fromPreference(it))
        }
    }

    @Test fun storedIdsRoundTripWithoutUsingEnumNamesOrOrdinals() {
        KeyboardSkinId.entries.forEach {
            assertEquals(it, KeyboardSkinId.fromPreference(it.preferenceValue))
        }
        assertEquals(KeyboardSkinId.entries.size, KeyboardSkinId.entries.map { it.preferenceValue }.toSet().size)
    }
}
