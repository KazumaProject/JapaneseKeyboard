package com.kazumaproject.markdownhelperkeyboard.skin

import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme.KeyboardThemeCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class KeyboardThemeCatalogTest {
    @Test fun everyStoredThemeIsSelectableAndHasARenderer() {
        val options = KeyboardThemeCatalog.options
        assertEquals(options.toSet(), KeyboardSkinId.entries.map(KeyboardThemeCatalog::find).toSet())
        assertEquals(1, options.count { it.id.isInk })
        assertEquals(options.size, options.map { it.id }.distinct().size)
        KeyboardSkinId.entries.filterNot { it == KeyboardSkinId.DEFAULT }.forEach {
            assertEquals(if (it.isInk) KeyboardSkinId.INDIGO_INK else it, KeyboardThemeCatalog.find(it).id)
            assertNotNull(KeyboardSkinRegistry.find(it))
        }
    }
}
