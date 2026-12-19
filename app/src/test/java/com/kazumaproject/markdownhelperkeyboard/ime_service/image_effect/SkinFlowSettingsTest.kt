package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkinFlowSettingsTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("flow", Context.MODE_PRIVATE)

    @Test fun optionsAreIndependentAndOutsideStartsEnabled() {
        for (id in KeyboardSkinId.entries.filter { it.hasFlow }) {
            val defaults = SkinFlowSettings.read(prefs, id)
            assertTrue(defaults.enabled && defaults.inside && defaults.outside)
            val changed = defaults.copy(inside = false, motion = 2, strength = 0)
            changed.save(prefs)
            assertEquals(changed, SkinFlowSettings.read(prefs, id))
            assertFalse(changed.copy(outside = false).enabled)
        }
        assertFalse(SkinFlowSettings.read(prefs, KeyboardSkinId.DEFAULT).enabled)
    }
}
