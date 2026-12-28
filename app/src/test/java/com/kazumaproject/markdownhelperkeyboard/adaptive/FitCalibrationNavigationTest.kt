package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.ViewAnimator
import androidx.core.os.bundleOf
import androidx.core.view.allViews
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentFactory
import androidx.navigation.fragment.NavHostFragment
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.view.AdaptiveCalibrationView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FitCalibrationNavigationTest {
    @Test
    fun backFromEditorReturnsToFitSettingsAfterCalibration() = verifyCalibration(precise = false)

    @Test
    fun preciseCalibrationSavesOnlyCorrectGesturesAndReturnsToFitSettings() = verifyCalibration(precise = true)

    @Test
    @Config(qualifiers = "port")
    fun landscapeCalibrationKeepsPortraitMeasurementsForBothLayouts() {
        val prefs = AdaptivePreferences(RuntimeEnvironment.getApplication())
        verifyCalibration(precise = false)
        val portrait = AdaptiveLayoutKind.entries.associateWith { prefs.activeProfile(it, AdaptiveSurfaceKey.PORTRAIT) }
        RuntimeEnvironment.setQualifiers("+land")
        verifyCalibration(precise = true, expectedSuffix = "_landscape")
        for ((kind, original) in portrait) {
            val landscape = prefs.activeProfile(kind, AdaptiveSurfaceKey.LANDSCAPE)
            assertEquals(original, prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT))
            assertNotEquals(original.id, landscape.id)
            assertNotEquals(original.name, landscape.name)
        }
    }

    @Test
    @Config(qualifiers = "land")
    fun disablingSeparationStillUsesTheOriginalSharedCalibrationSlot() {
        val prefs = AdaptivePreferences(RuntimeEnvironment.getApplication())
        for (kind in AdaptiveLayoutKind.entries) {
            prefs.saveSettings(kind, prefs.settings(kind).copy(separateBySurface = false))
        }
        verifyCalibration(precise = false)
        for (kind in AdaptiveLayoutKind.entries) {
            val portrait = prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT)
            assertEquals(portrait, prefs.activeProfile(kind, AdaptiveSurfaceKey.LANDSCAPE))
            assertEquals(portrait, prefs.activeProfile(kind, AdaptiveSurfaceKey.FLOATING))
        }
    }

    @Test
    @Config(qualifiers = "port")
    fun legacyCalibrationAtCapacityCanOnlyBeReusedByItsCurrentOwner() {
        val prefs = AdaptivePreferences(RuntimeEnvironment.getApplication())
        val kind = AdaptiveLayoutKind.QWERTY
        verifyCalibration(precise = false)
        val legacy = prefs.activeProfile(kind, AdaptiveSurfaceKey.PORTRAIT)
        val remaining = AdaptivePreferences.MAX_CUSTOM_PROFILES - prefs.allProfiles(kind).count { !it.builtIn }
        repeat(remaining) { prefs.createCustomProfile(kind, "Custom $it") }
        fun canCalibrate(surface: AdaptiveSurfaceKey) =
            prefs.canSaveCalibration(kind, prefs.calibrationProfileId(kind, surface))
        assertTrue(canCalibrate(AdaptiveSurfaceKey.PORTRAIT))
        assertFalse(canCalibrate(AdaptiveSurfaceKey.LANDSCAPE))
        prefs.setActiveProfileId(kind, AdaptiveSurfaceKey.LANDSCAPE, legacy.id)
        assertFalse(canCalibrate(AdaptiveSurfaceKey.PORTRAIT))
        assertFalse(canCalibrate(AdaptiveSurfaceKey.LANDSCAPE))
        prefs.setActiveProfileId(kind, AdaptiveSurfaceKey.PORTRAIT, prefs.allProfiles(kind).first().id)
        assertTrue(canCalibrate(AdaptiveSurfaceKey.LANDSCAPE))
        assertEquals(legacy, prefs.activeProfile(kind, AdaptiveSurfaceKey.LANDSCAPE))
    }

    @Test
    fun fullCustomProfileListProtectsUnrelatedLayoutsBeforeTheFirstStep() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        AppPreference.init(activity)
        val kind = AdaptiveLayoutKind.TENKEY
        val prefs = AdaptivePreferences(activity)
        repeat(AdaptivePreferences.MAX_CUSTOM_PROFILES) { prefs.createCustomProfile(kind, "Custom $it") }
        val existing = prefs.allProfiles(kind)
        val fragment = FitCalibrationFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            arguments = bundleOf(BaseFitPreferenceFragment.ARG_LAYOUT_KIND to kind.name)
        }
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        assertEquals(
            activity.getString(R.string.fit_calibration_capacity, AdaptivePreferences.MAX_CUSTOM_PROFILES),
            (fragment.requireView() as TextView).text.toString(),
        )
        assertEquals(existing, prefs.allProfiles(kind))
        controller.destroy()
    }

    private fun verifyCalibration(precise: Boolean, expectedSuffix: String = "") {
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
            val prefs = AdaptivePreferences(activity)
            val unrelated = prefs.createCustomProfile(kind, "Custom")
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
            val preciseLabel = activity.getString(
                if (kind == AdaptiveLayoutKind.TENKEY) R.string.fit_calibration_mode_precise_tenkey
                else R.string.fit_calibration_mode_precise_qwerty,
            )
            val buttons = host.requireView().allViews.filterIsInstance<Button>()
            assertTrue(buttons.single { it.text.toString() == activity.getString(R.string.fit_calibration_mode_quick) }.isSelected)
            if (precise) buttons.single { it.text.toString() == preciseLabel }.performClick()
            val first = requireNotNull(pad.currentStep())
            assertEquals(precise, first.promptSentence != null)
            val banner = host.requireView().allViews.filterIsInstance<ViewAnimator>().single()
            fun measureBanner(): Int {
                banner.measure(
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                return banner.measuredHeight
            }
            val promptHeight = if (precise) measureBanner() else 0
            assertEquals(if (precise) View.VISIBLE else View.GONE, banner.visibility)
            val keys = pad.guideKeys.associateBy { it.id }
            if (kind == AdaptiveLayoutKind.TENKEY) {
                assertEquals(!threeState, AdaptivePresets.KEY_ID_NUMBER in keys)
                assertEquals(if (threeState) "小ﾞﾟ" else "🌐", keys.getValue(AdaptivePresets.KEY_ID_DAKUTEN).label)
            }
            val wrong = keys.values.first { it.id != first.keyId }
            pad.touch(MotionEvent.ACTION_DOWN, wrong.baseX * pad.width, wrong.baseY * pad.height)
            pad.touch(MotionEvent.ACTION_UP, wrong.baseX * pad.width, wrong.baseY * pad.height)
            assertEquals(first, pad.currentStep())
            assertTrue(pad.recordedKeyIds().isEmpty())

            repeat(first.total) {
                val step = requireNotNull(pad.currentStep())
                val key = keys.getValue(step.keyId)
                if (key.id == AdaptivePresets.KEY_ID_GLOBE || key.id == AdaptivePresets.KEY_ID_DAKUTEN) {
                    assertEquals(if (step.promptSentence != null) "小ﾞﾟ" else key.label, step.targetLabel)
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
                if (step.index == 0) {
                    pad.touch(MotionEvent.ACTION_DOWN, x, y)
                    pad.touch(MotionEvent.ACTION_UP, x + 80f, y)
                    assertEquals(step, pad.currentStep())
                    assertTrue(pad.recordedKeyIds().isEmpty())
                }
                pad.touch(MotionEvent.ACTION_DOWN, x, y)
                pad.touch(MotionEvent.ACTION_UP, x + dx, y + dy)
                if (precise && step.index + 1 == pad.promptStepCount) {
                    assertEquals(
                        activity.getString(R.string.fit_calibration_remaining_keys),
                        (banner.currentView as TextView).text.toString(),
                    )
                    assertEquals(promptHeight, measureBanner())
                    assertTrue(pad.undoStep())
                    assertEquals(first.promptSentence, (banner.currentView as TextView).text.toString())
                    assertEquals(promptHeight, measureBanner())
                    pad.touch(MotionEvent.ACTION_DOWN, x, y)
                    pad.touch(MotionEvent.ACTION_UP, x + dx, y + dy)
                }
            }
            assertEquals(keys.keys, pad.recordedKeyIds())
            val profile = prefs.activeProfile(kind, AdaptivePreferences.currentOrientationSurface(activity))
            assertEquals("custom_calibrated_${kind.name.lowercase()}$expectedSuffix", profile.id)
            assertEquals(unrelated, prefs.allProfiles(kind).single { it.id == unrelated.id })
            assertEquals(first.total, profile.habitSummary.totalSamples)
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
