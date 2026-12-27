package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.os.bundleOf
import androidx.core.view.allViews
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentFactory
import androidx.navigation.fragment.NavHostFragment
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.view.AdaptiveCalibrationView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FitCalibrationNavigationTest {
    @Test
    fun backFromEditorReturnsToFitSettingsAfterCalibration() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        AppPreference.init(activity)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)
        val host = NavHostFragment()
        activity.supportFragmentManager.beginTransaction().add(container.id, host).commitNow()
        val fragments = host.childFragmentManager
        // Exercise the actual graph and completion callback without loading unrelated settings screens.
        fragments.fragmentFactory = object : FragmentFactory() {
            override fun instantiate(classLoader: ClassLoader, className: String): Fragment {
                return if (className == FitCalibrationFragment::class.java.name) {
                    FitCalibrationFragment().apply { ReflectionHelpers.setField(this, "injected", true) }
                } else {
                    Fragment()
                }
            }
        }
        val nav = host.navController
        val layouts = listOf(
            AdaptiveLayoutKind.TENKEY to false,
            AdaptiveLayoutKind.TENKEY to true,
            AdaptiveLayoutKind.QWERTY to true,
        )
        for ((kind, threeState) in layouts) {
            AppPreference.tenkey_use_three_state_keyboard_preference = threeState
            AppPreference.tenkey_show_language_button_preference = !threeState
            val settings = when (kind) {
                AdaptiveLayoutKind.TENKEY -> R.id.fitTenkeyPreferenceFragment
                AdaptiveLayoutKind.QWERTY -> R.id.fitQwertyPreferenceFragment
            }
            nav.graph = nav.navInflater.inflate(R.navigation.mobile_navigation).apply {
                setStartDestination(settings)
            }
            nav.navigate(R.id.fitCalibrationFragment, bundleOf(BaseFitPreferenceFragment.ARG_LAYOUT_KIND to kind.name))
            fragments.executePendingTransactions()
            val pad = host.requireView().allViews.filterIsInstance<AdaptiveCalibrationView>().single()
            pad.layout(0, 0, 1000, 800)
            val keys = pad.guideKeys.associateBy { it.id }
            if (kind == AdaptiveLayoutKind.TENKEY) {
                assertEquals(!threeState, AdaptivePresets.KEY_ID_NUMBER in keys)
                assertEquals(if (threeState) "小ﾞﾟ" else "🌐", keys.getValue(AdaptivePresets.KEY_ID_DAKUTEN).label)
            }
            repeat(requireNotNull(pad.currentStep()).total) {
                val step = requireNotNull(pad.currentStep())
                val key = keys.getValue(step.keyId)
                if (key.id == AdaptivePresets.KEY_ID_GLOBE || key.id == AdaptivePresets.KEY_ID_DAKUTEN) {
                    assertEquals(key.label, step.targetLabel)
                }
                val x = key.baseX * pad.width
                val y = key.baseY * pad.height
                val (dx, dy) = when (step.direction) {
                    AdaptiveFlickDirection.TAP -> 0f to 0f
                    AdaptiveFlickDirection.LEFT -> -80f to 0f
                    AdaptiveFlickDirection.RIGHT -> 80f to 0f
                    AdaptiveFlickDirection.TOP -> 0f to -80f
                    AdaptiveFlickDirection.BOTTOM -> 0f to 80f
                }
                pad.touch(MotionEvent.ACTION_DOWN, x, y)
                pad.touch(MotionEvent.ACTION_UP, x + dx, y + dy)
            }
            assertEquals(keys.keys, pad.recordedKeyIds())
            val prefs = AdaptivePreferences(activity)
            val profile = prefs.activeProfile(kind, AdaptivePreferences.currentOrientationSurface(activity))
            assertTrue(profile.keys.all { it.sampleCount > 0 })
            fragments.executePendingTransactions()
            assertEquals(R.id.fitLayoutEditorFragment, nav.currentDestination?.id)
            assertEquals(kind.name, nav.currentBackStackEntry?.arguments?.getString(BaseFitPreferenceFragment.ARG_LAYOUT_KIND))
            assertTrue(nav.popBackStack())
            fragments.executePendingTransactions()
            assertEquals(settings, nav.currentDestination?.id)
        }
        controller.destroy()
    }

    private fun AdaptiveCalibrationView.touch(action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, 0, action, x, y, 0)
        try {
            assertTrue(onTouchEvent(event))
        } finally {
            event.recycle()
        }
    }
}
