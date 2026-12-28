package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity

import android.content.Context
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.flick.FlickGestureProfile
import com.kazumaproject.core.domain.flick.FlickSensitivityPreset
import com.kazumaproject.core.domain.flick.FlickSurfaceSettings
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding.OnboardingFlickSensitivity
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding.OnboardingOption
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding.UsabilityOnboardingApplier
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding.UsabilityOnboardingDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickSensitivityStudioTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        context = ContextThemeWrapper(base, R.style.Theme_MarkdownKeyboard)
        PreferenceManager.getDefaultSharedPreferences(base).edit().clear().commit()
        base.getSharedPreferences("dictionary_override_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        AppPreference.init(base)
    }

    @Test
    fun allStudioAndPresetStringsAreBrandFree() {
        val forbidden = listOf("gboard", "ios", "apple", "google", "iphone")
        val stringResIds = listOf(
            R.string.flick_sensitivity_studio_title,
            R.string.flick_sensitivity_studio_summary,
            R.string.flick_studio_open_button,
            R.string.flick_studio_compare_classic,
            R.string.flick_studio_preset_balanced_light,
            R.string.flick_studio_preset_smooth_standard,
            R.string.flick_studio_preset_classic_default,
            R.string.flick_studio_preset_ultra_light_fast,
            R.string.flick_studio_preset_stable_anti_misclick,
            R.string.flick_studio_preset_right_thumb,
            R.string.flick_studio_preset_left_thumb,
            R.string.flick_studio_preset_custom,
            R.string.flick_studio_slider_title,
            R.string.flick_studio_advanced_toggle,
            R.string.flick_studio_legend_classic,
            R.string.flick_studio_surface_qwerty,
            R.string.flick_studio_scope_shared,
            R.string.flick_studio_scope_qwerty,
            R.string.qwerty_flick_sensitivity_studio_title,
            R.string.qwerty_flick_sensitivity_studio_summary,
            R.string.qwerty_flick_sensitivity_title,
            R.string.qwerty_flick_threshold_shape_title,
            R.string.onboarding_qwerty_flick_sensitivity_title,
            R.string.flick_studio_qwerty_dir_up,
            R.string.flick_studio_qwerty_dir_down,
            R.string.flick_studio_qwerty_dir_left,
            R.string.flick_studio_qwerty_dir_right,
        )
        for (resId in stringResIds) {
            val text = context.getString(resId).lowercase()
            for (word in forbidden) {
                assertFalse("String ${context.resources.getResourceEntryName(resId)} must not contain '$word': $text", text.contains(word))
            }
        }
    }

    @Test
    fun bothNewAndLegacySettingsXmlsIncludeStudioPreviewAndControls() {
        for (xmlRes in listOf(R.xml.pref_input_flick, R.xml.pref_common_legacy)) {
            val manager = PreferenceManager(context)
            val screen = manager.inflateFromResource(context, xmlRes, null)
            assertNotNull("Missing studio preview in $xmlRes", screen.findPreference("flick_sensitivity_studio_preference"))
            assertNotNull("Missing seekbar in $xmlRes", screen.findPreference("flick_sensitivity_preference"))
            assertNotNull("Missing shape selector in $xmlRes", screen.findPreference("flick_threshold_shape_preference"))
        }
        val qwertyManager = PreferenceManager(context)
        val qwertyScreen = qwertyManager.inflateFromResource(context, R.xml.pref_qwerty, null)
        assertNotNull(qwertyScreen.findPreference(FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE))
        assertNotNull(qwertyScreen.findPreference(AppPreference.QWERTY_FLICK_SENSITIVITY_KEY))
        assertNotNull(qwertyScreen.findPreference(AppPreference.QWERTY_FLICK_THRESHOLD_SHAPE_KEY))
    }

    @Test
    fun appPreferencePersistsAndNormalizesFlickGestureProfile() {
        val raw = FlickGestureProfile(
            upScalePercent = 10,
            downScalePercent = 75,
            leftScalePercent = 250,
            rightScalePercent = 95,
            tiltAngleDegrees = -35,
            horizontalSectorDegrees = 120,
            returnHysteresisPercent = 40,
            directionLockDegrees = 25,
            fastFlickAssistEnabled = true,
        )
        AppPreference.flickGestureProfile = raw
        val loaded = AppPreference.flickGestureProfile
        assertEquals(FlickGestureProfile.MIN_SCALE_PERCENT, loaded.upScalePercent)
        assertEquals(75, loaded.downScalePercent)
        assertEquals(FlickGestureProfile.MAX_SCALE_PERCENT, loaded.leftScalePercent)
        assertEquals(95, loaded.rightScalePercent)
        assertEquals(FlickGestureProfile.MIN_TILT_DEGREES, loaded.tiltAngleDegrees)
        assertEquals(FlickGestureProfile.MAX_HORIZONTAL_SECTOR_DEGREES, loaded.horizontalSectorDegrees)
        assertEquals(FlickGestureProfile.MIN_HYSTERESIS_PERCENT, loaded.returnHysteresisPercent)
        assertEquals(FlickGestureProfile.MAX_DIRECTION_LOCK_DEGREES, loaded.directionLockDegrees)
        assertTrue(loaded.fastFlickAssistEnabled)
    }

    @Test
    fun onboardingRoundTripsAndRollsBackFlickCustomization() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(base)
        val store = DictionaryOverrideStore(base, DictionaryOverrideValidator())
        val applier = UsabilityOnboardingApplier(AppPreference, prefs, store)

        AppPreference.flick_sensitivity_preference = 100
        AppPreference.flick_threshold_shape_preference = FlickThresholdShape.Radial.preferenceValue
        AppPreference.flickGestureProfile = FlickGestureProfile.DEFAULT
        val snapshot = applier.captureSnapshot()

        val preset = FlickSensitivityPreset.RIGHT_THUMB
        val draft = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = true)
            .editing(OnboardingOption.FLICK_SENSITIVITY)
            .editing(OnboardingOption.FLICK_CUSTOMIZATION)
            .copy(
                flickSensitivity = OnboardingFlickSensitivity.fromPreferenceValue(preset.sensitivity),
                flickSensitivityValue = preset.sensitivity,
                flickThresholdShape = preset.shape,
                flickGestureProfile = preset.profile,
            )
        val restored = UsabilityOnboardingDraft.fromBundle(draft.toBundle(), isTablet = false, isNightMode = false)
        assertEquals(preset.sensitivity, restored.effectiveFlickSensitivity())
        assertEquals(preset.shape, restored.flickThresholdShape)
        assertEquals(preset.profile, restored.flickGestureProfile)

        applier.applyDraft(restored, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertEquals(preset.sensitivity, AppPreference.flick_sensitivity_preference)
        assertEquals(preset.shape.preferenceValue, AppPreference.flick_threshold_shape_preference)
        assertEquals(preset.profile, AppPreference.flickGestureProfile)

        applier.restoreSnapshot(snapshot)
        assertEquals(100, AppPreference.flick_sensitivity_preference)
        assertEquals(FlickThresholdShape.Radial.preferenceValue, AppPreference.flick_threshold_shape_preference)
        assertEquals(FlickGestureProfile.DEFAULT, AppPreference.flickGestureProfile)
    }

    @Test
    fun studioViewHandlesNonMultipleValuesWithoutCrashing() {
        val studio = FlickSensitivityStudioView(context)
        val custom = FlickGestureProfile(
            upScalePercent = 73,
            downScalePercent = 117,
            leftScalePercent = 88,
            rightScalePercent = 141,
            tiltAngleDegrees = -13,
            horizontalSectorDegrees = 97,
            returnHysteresisPercent = 67,
            directionLockDegrees = 7,
            fastFlickAssistEnabled = true,
        )
        studio.bindState(sensitivity = 43, shape = FlickThresholdShape.Elliptical, profile = custom)
        assertEquals(43, studio.radarView.sensitivity)
        assertEquals(FlickThresholdShape.Elliptical, studio.radarView.thresholdShape)
        assertEquals(custom, studio.radarView.gestureProfile)
        studio.setAdvancedExpanded(true)
        assertTrue(studio.radarView.directEditEnabled)
        studio.clearCallbacks()
        assertNull(studio.onStateChanged)
        assertNull(studio.radarView.onProfileDragged)
    }

    @Test
    fun previewPreferenceAndStudioReleaseCallbackReferencesCleanly() {
        val studio = FlickSensitivityStudioView(context)
        var target: Any? = Any()
        val targetRef = WeakReference(target)
        studio.onStateChanged = { target.hashCode() }
        studio.radarView.onGestureSample = { _, _ -> target.hashCode() }
        studio.clearCallbacks()
        target = null
        System.gc()
        assertNull(studio.onStateChanged)
        assertNull(studio.radarView.onGestureSample)
        assertNull(studio.radarView.onGestureCommitted)
        assertNull(studio.radarView.onProfileDragged)

        val pref = FlickSensitivityPreviewPreference(context)
        val root = LayoutInflater.from(context).inflate(
            R.layout.flick_sensitivity_preview_preference,
            FrameLayout(context),
            false,
        )
        pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(root))
        var openHolder: Any? = Any()
        pref.onOpenStudio = { openHolder.hashCode() }
        pref.onDetached()
        openHolder = null
        System.gc()
        assertNull(pref.onOpenStudio)
        val radar = root.findViewById<FlickSensitivityRadarView>(R.id.flick_preview_radar)
        assertNull(radar.onGestureSample)
        assertNull(radar.onGestureCommitted)
        assertNull(radar.onProfileDragged)
        // Touching the targetRef suppresses unused-warning while verifying reference drop semantics.
        targetRef.get()
    }

    @Test
    fun unlinkedDirectionalAdjustmentPromotesRadialToElliptical() {
        val studio = FlickSensitivityStudioView(context)
        var lastState: FlickStudioState? = null
        studio.onStateChanged = { lastState = it }
        studio.bindState(100, FlickThresholdShape.Radial, FlickGestureProfile.DEFAULT)
        studio.setAdvancedExpanded(true)

        val applyMethod = FlickSensitivityStudioView::class.java.declaredMethods
            .first { it.name == "applyDirectionScale" }
        applyMethod.isAccessible = true
        val axisClass = FlickSensitivityStudioView::class.java.declaredClasses
            .first { it.simpleName == "DirectionAxis" }
        val downAxis = axisClass.enumConstants!!.first { (it as Enum<*>).name == "DOWN" }
        applyMethod.invoke(studio, downAxis, 75)

        assertEquals(FlickThresholdShape.Elliptical, studio.radarView.thresholdShape)
        assertEquals(75, studio.radarView.gestureProfile.downScalePercent)
        assertEquals(100, studio.radarView.gestureProfile.upScalePercent)
        assertEquals(FlickThresholdShape.Elliptical, lastState?.shape)
        assertEquals(75, lastState?.profile?.downScalePercent)
        studio.clearCallbacks()
    }

    @Test
    fun previewPreferenceRebindClearsPreviousChipAndRadarListeners() {
        val pref = FlickSensitivityPreviewPreference(context)
        val firstRoot = LayoutInflater.from(context).inflate(
            R.layout.flick_sensitivity_preview_preference,
            FrameLayout(context),
            false,
        )
        pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(firstRoot))
        val firstRadar = firstRoot.findViewById<FlickSensitivityRadarView>(R.id.flick_preview_radar)
        val firstGroup = firstRoot.findViewById<com.google.android.material.chip.ChipGroup>(R.id.flick_preview_presets)
        val firstChip = firstGroup.getChildAt(0)
        assertTrue(firstChip.hasOnClickListeners())
        assertNotNull(firstRadar.onGestureSample)

        val secondRoot = LayoutInflater.from(context).inflate(
            R.layout.flick_sensitivity_preview_preference,
            FrameLayout(context),
            false,
        )
        pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(secondRoot))
        assertFalse(firstChip.hasOnClickListeners())
        assertNull(firstRadar.onGestureSample)

        pref.onDetached()
        val secondGroup = secondRoot.findViewById<com.google.android.material.chip.ChipGroup>(R.id.flick_preview_presets)
        assertFalse(secondGroup.getChildAt(0).hasOnClickListeners())
    }

    @Test
    fun qwertyFlickSettingsPersistIndependentlyFromSharedFlickSettings() {
        AppPreference.flick_sensitivity_preference = 55
        AppPreference.flick_threshold_shape_preference = FlickThresholdShape.Elliptical.preferenceValue
        AppPreference.flickGestureProfile = FlickGestureProfile(downScalePercent = 80)

        val qwertySettings = FlickSurfaceSettings(
            sensitivity = 140,
            thresholdShape = FlickThresholdShape.Diamond,
            profile = FlickGestureProfile(
                upScalePercent = 120,
                downScalePercent = 70,
                tiltAngleDegrees = -12,
                fastFlickAssistEnabled = true,
            ),
        )
        AppPreference.qwertyFlickSettings = qwertySettings

        assertEquals(55, AppPreference.flick_sensitivity_preference)
        assertEquals(FlickThresholdShape.Elliptical.preferenceValue, AppPreference.flick_threshold_shape_preference)
        assertEquals(80, AppPreference.flickGestureProfile.downScalePercent)
        assertEquals(qwertySettings, AppPreference.qwertyFlickSettings)
    }

    @Test
    fun studioSwitchesSurfacesAndClearsOnSurfaceChangedCallback() {
        val studio = FlickSensitivityStudioView(context)
        val tenkeyDp = studio.radarView.currentBaseThresholdDp()
        var reportedSurface: FlickPreviewSurface? = null
        var holder: Any? = Any()
        val ref = WeakReference(holder)
        studio.onSurfaceChanged = {
            holder.hashCode()
            reportedSurface = it
        }
        studio.setSurface(FlickPreviewSurface.QWERTY, notify = true)
        assertEquals(FlickPreviewSurface.QWERTY, studio.currentSurface)
        assertEquals(FlickPreviewSurface.QWERTY, reportedSurface)
        val qwertyDp = studio.radarView.currentBaseThresholdDp()
        assertTrue("QWERTY base threshold ($qwertyDp) should be shorter than TenKey ($tenkeyDp)", qwertyDp < tenkeyDp)

        studio.clearCallbacks()
        holder = null
        System.gc()
        assertNull(studio.onSurfaceChanged)
        ref.get()

        val qwertyOnly = FlickSensitivityStudioView(
            context = context,
            availableSurfaces = listOf(FlickPreviewSurface.QWERTY),
        )
        assertEquals(FlickPreviewSurface.QWERTY, qwertyOnly.currentSurface)
        val surfaceGroupField = FlickSensitivityStudioView::class.java.getDeclaredField("surfaceGroup")
        surfaceGroupField.isAccessible = true
        val group = surfaceGroupField.get(qwertyOnly) as android.view.View
        assertEquals(android.view.View.GONE, group.visibility)
    }

    @Test
    fun previewPreferenceQwertyModeWritesOnlyQwertyPreferences() {
        AppPreference.flick_sensitivity_preference = 100
        AppPreference.qwertyFlickSettings = FlickSurfaceSettings.DEFAULT
        val pref = FlickSensitivityPreviewPreference(context).apply {
            key = FlickSensitivityStudioFragment.KEY_QWERTY_STUDIO_PREFERENCE
        }
        val root = LayoutInflater.from(context).inflate(
            R.layout.flick_sensitivity_preview_preference,
            FrameLayout(context),
            false,
        )
        pref.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(root))
        val radar = root.findViewById<FlickSensitivityRadarView>(R.id.flick_preview_radar)
        assertEquals(FlickPreviewSurface.QWERTY, radar.surface)

        val group = root.findViewById<com.google.android.material.chip.ChipGroup>(R.id.flick_preview_presets)
        group.getChildAt(0).performClick() // BALANCED_LIGHT
        assertEquals(100, AppPreference.flick_sensitivity_preference)
        assertEquals(FlickSensitivityPreset.BALANCED_LIGHT.sensitivity, AppPreference.qwerty_flick_sensitivity_preference)
        assertEquals(FlickSensitivityPreset.BALANCED_LIGHT.shape, AppPreference.qwertyFlickSettings.thresholdShape)
        pref.onDetached()
    }

    @Test
    fun onboardingRoundTripsAndRollsBackQwertyFlickSettingsIndependently() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(base)
        val store = DictionaryOverrideStore(base, DictionaryOverrideValidator())
        val applier = UsabilityOnboardingApplier(AppPreference, prefs, store)

        AppPreference.flick_sensitivity_preference = 100
        AppPreference.qwertyFlickSettings = FlickSurfaceSettings.DEFAULT
        val snapshot = applier.captureSnapshot()

        val targetQwerty = FlickSurfaceSettings(
            sensitivity = 45,
            thresholdShape = FlickThresholdShape.Elliptical,
            profile = FlickGestureProfile(upScalePercent = 115, downScalePercent = 75, fastFlickAssistEnabled = true),
        )
        val draft = applier.readCurrentDraft(isTablet = false, isNightMode = false, isRerankerSupported = true)
            .editing(OnboardingOption.QWERTY_FLICK_SENSITIVITY)
            .copy(qwertyFlickSettings = targetQwerty)
        val restored = UsabilityOnboardingDraft.fromBundle(draft.toBundle(), isTablet = false, isNightMode = false)
        assertEquals(targetQwerty, restored.qwertyFlickSettings)

        applier.applyDraft(restored, isTablet = false, isRerankerSupported = true, markCompleted = false)
        assertEquals(100, AppPreference.flick_sensitivity_preference)
        assertEquals(targetQwerty, AppPreference.qwertyFlickSettings)

        applier.restoreSnapshot(snapshot)
        assertEquals(FlickSurfaceSettings.DEFAULT, AppPreference.qwertyFlickSettings)
    }
}
