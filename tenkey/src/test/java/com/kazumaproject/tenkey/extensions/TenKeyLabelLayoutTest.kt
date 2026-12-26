package com.kazumaproject.tenkey.extensions

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatButton
import com.kazumaproject.tenkey.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TenKeyLabelLayoutTest {
    private fun button(): AppCompatButton {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(
            activity, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
        )
        return AppCompatButton(context).apply {
            id = R.id.key_2
            layoutParams = ViewGroup.LayoutParams(0, 0)
        }
    }

    @Test
    fun restoringUnchangedJapaneseTapDoesNotRequestLayout() {
        val key = button()
        key.setTenKeyTextJapanese(key.id, 0, "default", 0)
        val size = View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY)
        key.measure(size, size)
        key.layout(0, 0, 180, 180)
        assertFalse(key.isLayoutRequested)

        key.setTenKeyTextJapanese(key.id, 0, "default", 0)
        assertFalse(key.isLayoutRequested)
        assertEquals("か", key.text.toString())
    }

    @Test
    @Config(sdk = [24, 35])
    fun restoresChangedTapAndGuideLabelsAcrossModeChanges() {
        val key = button()
        key.setTenKeyTextJapanese(key.id, 0, "default", 0)
        key.setTenKeyTextWhenTapJapanese(key.id)
        assertTrue(key.text.length > 1)
        key.setTenKeyTextJapanese(key.id, 0, "default", 0)
        assertEquals("か", key.text.toString())
        key.setTenKeyTextJapaneseWithFlickGuide(key.id, 0, "default", 0)
        assertEquals(3, key.maxLines)
        assertEquals(3, key.text.lines().size)
        key.setTenKeyTextEnglish(key.id, 0, "default", 0)
        assertEquals(1, key.maxLines)
        assertEquals("ABC", key.text.toString())
        key.setTenKeyTextJapanese(key.id, 0, "default", 0)
        assertEquals(1, key.maxLines)
        assertEquals("か", key.text.toString())
    }
}
