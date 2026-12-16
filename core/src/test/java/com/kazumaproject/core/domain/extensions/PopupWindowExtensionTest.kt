package com.kazumaproject.core.domain.extensions

import android.transition.Fade
import android.view.View
import android.widget.PopupWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35], application = android.app.Application::class)
class PopupWindowExtensionTest {

    @Test
    fun disableAnimationsClearsAnimationStyleAndTransitions() {
        val context = RuntimeEnvironment.getApplication()
        val popup = PopupWindow(View(context), 100, 100, false).apply {
            animationStyle = android.R.style.Animation_Dialog
            enterTransition = Fade()
            exitTransition = Fade()
        }

        popup.disableAnimations()

        assertEquals(0, popup.animationStyle)
        assertNull(popup.enterTransition)
        assertNull(popup.exitTransition)
    }
}
