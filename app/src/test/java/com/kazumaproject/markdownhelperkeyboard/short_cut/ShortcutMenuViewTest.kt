package com.kazumaproject.markdownhelperkeyboard.short_cut

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortcutMenuViewTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_MarkdownKeyboard,
    )
    private var saved: List<ShortcutType>? = null
    private var action: ShortcutType? = null
    private var closed = false

    private fun menu() = ShortcutMenuView(
        context,
        ShortcutMenuOrder(listOf(ShortcutType.SETTINGS), false, false, false),
        emptySet(), CandidatePanelColors.resolve(context), context.dpToPx(360),
        onAction = { action = it }, onSave = { saved = it }, onClose = { closed = true },
    )

    private fun ShortcutMenuView.tap(resource: Int, vararg args: String) {
        val label = context.getString(resource, *args)
        val view: View = descendants.first { it.contentDescription == label && it.isClickable }
        assertTrue(view.performClick())
    }

    @Test fun unregisteredToolCanRunWithoutChangingToolbar() {
        val panel = menu()
        val target = panel.descendants.single { it.contentDescription == ShortcutType.EMOJI.menuLabel(context) }
        target.performClick()
        assertEquals(ShortcutType.EMOJI, action)
        assertNull(saved)
    }

    @Test fun editDoesNotLaunchToolsAndCanBeCancelledOrConfirmed() {
        for (cancel in listOf(true, false)) {
            val panel = menu()
            panel.tap(R.string.shortcut_menu_edit)
            panel.tap(R.string.shortcut_toolbar_add_content_description, ShortcutType.EMOJI.menuLabel(context))
            assertNull(saved)
            assertNull(action)
            if (cancel) {
                panel.tap(android.R.string.cancel)
                assertTrue(closed)
                assertNull(saved)
            } else {
                panel.tap(R.string.shortcut_menu_save)
                assertEquals(listOf(ShortcutType.EMOJI, ShortcutType.SETTINGS), saved)
            }
        }
    }
}
