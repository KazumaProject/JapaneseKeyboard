package com.kazumaproject.core.ui.skin

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class NaturePopupTest {
    private val skins = listOf(KeyboardSkinId.SUMIRE_BLOOM, KeyboardSkinId.FIREFLY_NIGHT,
        KeyboardSkinId.RAMUNE_GUMMY).map { requireNotNull(KeyboardSkinRegistry.find(it)) }

    @Test fun guideStaysAboveKeyAndDropsSelectionAndMotionWhenReused() {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val activity = host.get()
            val anchor = View(activity)
            activity.setContentView(anchor)
            activity.window.decorView.layout(0, 0, 400, 800)
            anchor.layout(0, 500, 80, 554)
            val popup = SkinGuidePopup(activity)
            val labels = mapOf(PopupDirection.CENTER to "か", PopupDirection.TOP to "く")
            for (skin in skins) {
                val guide = popup.show(anchor, skin, labels) as FrameLayout
                assertEquals(guide.width, guide.height)
                assertTrue(guide.left >= 0)
                assertTrue(guide.bottom <= anchor.top)
                assertEquals(80, anchor.width)
                val cells = (0 until guide.childCount).map { guide.getChildAt(it) as KeyWindowLayout }
                val center = cells.single { it.skinDirection == PopupDirection.CENTER }
                val up = cells.single { it.skinDirection == PopupDirection.TOP }
                assertTrue(center.skinSelected)
                popup.select(PopupDirection.TOP)
                assertFalse(center.skinSelected)
                assertTrue(up.skinSelected)
                assertEquals(skin.palette.selectionText, (up.getChildAt(0) as TextView).currentTextColor)
                val orbit = guide.background as? FireflyGuideBackground
                if (skin.id == KeyboardSkinId.FIREFLY_NIGHT) assertEquals(PopupDirection.TOP, orbit?.direction)
                else assertNull(orbit)
                popup.select(PopupDirection.LEFT)
                assertFalse(cells.any { it.skinSelected })
                assertNull(orbit?.direction)
                popup.dismiss()
                assertFalse(popup.isShowing)
                for (cell in cells) {
                    assertEquals(1f, cell.scaleX)
                    assertEquals(1f, cell.scaleY)
                    assertEquals(0f, cell.translationX)
                    assertEquals(0f, cell.translationY)
                }
            }
        }
    }

    @Test fun standaloneFlickUsesSelectedTextAndCenteredCellWithoutArrowInset() {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val activity = host.get()
            val anchor = View(activity)
            activity.setContentView(anchor)
            activity.window.decorView.layout(0, 0, 400, 800)
            anchor.layout(160, 500, 240, 554)
            for (skin in skins) {
                val bubble = KeyWindowLayout(activity).apply { skinId = skin.id }
                val label = TextView(activity).apply { text = "き" }
                bubble.addView(label)
                val window = PopupWindow(bubble, 80, 54, false)
                SkinPopupPlacement.show(window, bubble, anchor, PopupDirection.LEFT, true)
                assertTrue(bubble.skinSelected)
                assertEquals(skin.palette.selectionText, label.currentTextColor)
                assertEquals(0, bubble.paddingRight)
                assertFalse(window.isTouchable)
                window.dismiss()
            }
        }
    }
}
