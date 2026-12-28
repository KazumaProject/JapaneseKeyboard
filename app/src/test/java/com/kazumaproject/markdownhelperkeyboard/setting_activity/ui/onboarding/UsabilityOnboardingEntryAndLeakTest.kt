package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavOptions
import androidx.navigation.Navigation
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuCursorGuideBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuEditBarGuideBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewCommittedPreeditGuideBinding
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardPreviewView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizePreferences
import com.kazumaproject.markdownhelperkeyboard.setting_activity.keyboard_size.KeyboardSurfaceSizeTarget
import com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation.SettingsNavigationStore
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.enable_keyboard_setting.EnableKeyboardFragment
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.BunsetsuCursorGuideView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.BunsetsuEditBarGuideView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.CommittedPreeditGuideView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsLoadDiagnostics
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsLoadStage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsabilityOnboardingEntryAndLeakTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun onboardingRouteIsDiscoverableFromHomeSearchAndNavigationCatalog() {
        val routeKey = "setting_route_usability_onboarding"
        assertEquals(R.id.usabilityOnboardingFragment, SettingDestinations.routeDestinationId(routeKey))

        val homeCategories = SettingDestinations.homeCategories(context)
        assertTrue(homeCategories.any { it.key == routeKey })

        val categories = SettingDestinations.categories(context)
        assertTrue(categories.any { it.key == routeKey })

        val searchable = SettingSearchIndex.searchable(context)
        val searchMatches = searchable.filter { it.key == routeKey }
        assertEquals("Search index must contain onboarding route exactly once", 1, searchMatches.size)
        assertEquals(
            R.id.usabilityOnboardingFragment,
            SettingDestinations.destinationId(searchMatches.single().destination),
        )

        val navStore = SettingsNavigationStore(context)
        assertTrue(navStore.catalog.any { it.destination == R.id.usabilityOnboardingFragment })
    }

    @Test
    fun allStepsRenderAndTeardownClearsBindingAnimatorsJobsListenersAndPreviewReferences() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)

        val fragment = UsabilityOnboardingFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            appPreference = AppPreference
            dictionaryOverrideStoreProvider = Provider {
                DictionaryOverrideStore(activity, DictionaryOverrideValidator())
            }
        }
        val manager = activity.supportFragmentManager
        manager.beginTransaction().add(container.id, fragment, "onboarding").commitNow()
        fragment.awaitJob("initJob")

        val rootViewRef = WeakReference(requireNotNull(fragment.view))
        val contentView = requireNotNull(fragment.view?.findViewById<View>(R.id.onboarding_content))
        assertEquals(true, contentView.getTag(R.id.responsive_settings_layout_listener_tag))

        val goToStepMethod = UsabilityOnboardingFragment::class.java
            .getDeclaredMethod("goToStep", OnboardingStep::class.java)
            .apply { isAccessible = true }
        val triggerToggleMethod = UsabilityOnboardingFragment::class.java
            .getDeclaredMethod("triggerMiniToggleTap", View::class.java)
            .apply { isAccessible = true }

        val animatorField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("toggleBarAnimator")
            .apply { isAccessible = true }
        val toggleJobField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("toggleTestJob")
            .apply { isAccessible = true }
        val activePreviewField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("activePreviewView")
            .apply { isAccessible = true }
        val cursorRangePreviewField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("conversionCursorRangePreviewView")
            .apply { isAccessible = true }
        val bindingField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("_binding")
            .apply { isAccessible = true }

        // Render every single step without errors.
        OnboardingStep.entries.forEach { step ->
            goToStepMethod.invoke(fragment, step)
            shadowOf(Looper.getMainLooper()).idle()
            val stepContainer = fragment.view?.findViewById<android.view.ViewGroup>(R.id.onboarding_step_container)
            assertNotNull("Step $step must have step container", stepContainer)
            assertTrue("Step $step must render child views", (stepContainer?.childCount ?: 0) > 0)
            if (step == OnboardingStep.CONVERSION) {
                assertNotNull(
                    "CONVERSION step must mount ConversionCursorRangePreviewView",
                    cursorRangePreviewField.get(fragment),
                )
            } else {
                assertNull(
                    "Non-CONVERSION step $step must release conversionCursorRangePreviewView",
                    cursorRangePreviewField.get(fragment),
                )
            }
        }

        // Go back to INPUT_FEEL and start the interactive toggle tester animator + coroutine.
        goToStepMethod.invoke(fragment, OnboardingStep.INPUT_FEEL)
        shadowOf(Looper.getMainLooper()).idle()
        triggerToggleMethod.invoke(fragment, contentView)

        val activeAnimator = animatorField.get(fragment) as? android.animation.ValueAnimator
        assertNotNull("Toggle countdown animator should be active during test", activeAnimator)
        assertTrue("Toggle countdown animator should be started", activeAnimator!!.isStarted)
        assertNotNull("Toggle commit coroutine should be active during test", toggleJobField.get(fragment))

        // Switch to FINISH_AND_TRY (attaches KeyboardPreviewView) and confirm toggle tester cleaned up
        // AND pending character was committed cleanly (no phantom pending state on return).
        goToStepMethod.invoke(fragment, OnboardingStep.FINISH_AND_TRY)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("Switching away from INPUT_FEEL must clear toggleBarAnimator", animatorField.get(fragment))
        assertFalse("Cancelled toggle animator must not keep running", activeAnimator.isRunning)
        assertNull("Switching away from INPUT_FEEL must clear toggleTestJob", toggleJobField.get(fragment))
        assertEquals(
            "Pending toggle character must be cleared on step transition",
            "",
            ReflectionHelpers.getField<String>(fragment, "miniTogglePending"),
        )
        assertEquals(
            "Pending toggle character should be committed rather than stuck",
            "あ",
            ReflectionHelpers.getField<String>(fragment, "miniToggleCommitted"),
        )
        assertNotNull("FINISH_AND_TRY should mount KeyboardPreviewView", activePreviewField.get(fragment))

        val previewRef = WeakReference(activePreviewField.get(fragment))

        // Mutate candidateColumns before back-stack replace and verify both step AND draft edits survive popBackStack.
        val draftField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("draft")
            .apply { isAccessible = true }
        val editedBeforeBackStack = (draftField.get(fragment) as UsabilityOnboardingDraft)
            .copy(candidateColumns = 3)
        draftField.set(fragment, editedBeforeBackStack)

        // Exercise back-stack replace (onDestroyView) and pop (onCreateView) round-trip.
        manager.beginTransaction().replace(container.id, Fragment()).addToBackStack(null).commit()
        manager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("Binding must be cleared on onDestroyView", bindingField.get(fragment))
        assertNull("Preview view reference must be cleared on onDestroyView", activePreviewField.get(fragment))
        assertNull("Conversion cursor preview reference must be cleared on onDestroyView", cursorRangePreviewField.get(fragment))
        assertNull("Toggle animator must be cleared on onDestroyView", animatorField.get(fragment))
        assertNull("Toggle job must be cleared on onDestroyView", toggleJobField.get(fragment))
        assertNull(
            "ResponsiveSettingsLayout listener tag must be detached on onDestroyView",
            contentView.getTag(R.id.responsive_settings_layout_listener_tag),
        )

        manager.popBackStackImmediate()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("Binding must be restored on popBackStack", bindingField.get(fragment))
        assertEquals(
            "Returning from back stack must preserve currentStep instead of resetting to PRESET",
            OnboardingStep.FINISH_AND_TRY,
            ReflectionHelpers.getField<OnboardingStep>(fragment, "currentStep"),
        )
        assertEquals(
            "Returning from back stack must preserve draft edits instead of resetting to STANDARD",
            3,
            (draftField.get(fragment) as UsabilityOnboardingDraft).candidateColumns,
        )

        // Final removal cleanup.
        manager.beginTransaction().remove(fragment).commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("Binding must be cleared after removal", bindingField.get(fragment))
        assertNull("Preview must be cleared after removal", activePreviewField.get(fragment))
        assertNull("Fragment.view must be null after removal", fragment.view)
        assertNotNull(rootViewRef)
        assertNotNull(previewRef)
        controller.destroy()
    }

    @Test
    fun trialExitDialogIsDismissedAndClearedOnDestroyViewAndSnapshotSurvivesViewRecreation() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)

        val fragment = UsabilityOnboardingFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            appPreference = AppPreference
            dictionaryOverrideStoreProvider = Provider {
                DictionaryOverrideStore(activity, DictionaryOverrideValidator())
            }
        }
        val manager = activity.supportFragmentManager
        manager.beginTransaction().add(container.id, fragment, "onboarding").commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val vm = ViewModelProvider(fragment, ViewModelProvider.NewInstanceFactory())[UsabilityOnboardingViewModel::class.java]
        val originalSnapshot = OnboardingSnapshot(Bundle().apply { putBoolean("live_conversion_preference", false) })
        vm.initialSnapshot = originalSnapshot
        ReflectionHelpers.setField(fragment, "appliedForTrial", true)

        // Trigger Skip while appliedForTrial == true: must open confirmation dialog instead of silently leaving.
        val handleSkipMethod = UsabilityOnboardingFragment::class.java
            .getDeclaredMethod("handleSkip")
            .apply { isAccessible = true }
        handleSkipMethod.invoke(fragment)
        shadowOf(Looper.getMainLooper()).idle()

        val activeDialogField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("activeExitDialog")
            .apply { isAccessible = true }
        val pillRunnableField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("pendingPillScrollRunnable")
            .apply { isAccessible = true }

        val dialog = activeDialogField.get(fragment) as? AlertDialog
        assertNotNull("Exit confirmation dialog must be shown after trial apply", dialog)
        assertTrue("Exit confirmation dialog should be showing", dialog!!.isShowing)

        // Destroy view via back-stack replace and verify dialog + posted runnable are cleaned up.
        manager.beginTransaction().replace(container.id, Fragment()).addToBackStack(null).commit()
        manager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("activeExitDialog reference must be cleared on onDestroyView", activeDialogField.get(fragment))
        assertFalse("Exit confirmation dialog must be dismissed on onDestroyView", dialog.isShowing)
        assertNull("pendingPillScrollRunnable must be cleared on onDestroyView", pillRunnableField.get(fragment))

        // Restore view and ensure ViewModel still holds the original pre-trial snapshot (not overwritten).
        manager.popBackStackImmediate()
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(
            "Pre-trial snapshot must survive view recreation in ViewModel",
            originalSnapshot,
            ViewModelProvider(fragment, ViewModelProvider.NewInstanceFactory())[UsabilityOnboardingViewModel::class.java].initialSnapshot,
        )

        controller.destroy()
    }

    @Test
    fun userEditPreventsAsyncInitialLoadFromOverwritingDraftAndCustomSkinSummaryRendersSafely() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)

        val fragment = UsabilityOnboardingFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            appPreference = AppPreference
            dictionaryOverrideStoreProvider = Provider {
                DictionaryOverrideStore(activity, DictionaryOverrideValidator())
            }
        }
        val manager = activity.supportFragmentManager
        manager.beginTransaction().add(container.id, fragment, "onboarding").commitNow()

        // Immediately simulate user tapping LIVE_FAST before background load completes.
        val selectPresetMethod = UsabilityOnboardingFragment::class.java
            .getDeclaredMethod("selectPreset", OnboardingPresetId::class.java)
            .apply { isAccessible = true }
        selectPresetMethod.invoke(fragment, OnboardingPresetId.LIVE_FAST)
        shadowOf(Looper.getMainLooper()).idle()

        val vm = ViewModelProvider(fragment, ViewModelProvider.NewInstanceFactory())[UsabilityOnboardingViewModel::class.java]
        assertTrue("User edit flag must be set after preset selection", vm.userEditedDraft)
        val draftField = UsabilityOnboardingFragment::class.java
            .getDeclaredField("draft")
            .apply { isAccessible = true }
        val currentDraft = draftField.get(fragment) as UsabilityOnboardingDraft
        assertEquals(OnboardingPresetId.LIVE_FAST, currentDraft.selectedPreset)

        // Verify non-tenkey + non-catalog skin + extra custom layout render cleanly.
        draftField.set(
            fragment,
            currentDraft.copy(
                keyboards = listOf(KeyboardType.QWERTY, KeyboardType.CUSTOM),
                skinId = KeyboardSkinId.NIGHT_SAKURA,
            ),
        )
        val goToStepMethod = UsabilityOnboardingFragment::class.java
            .getDeclaredMethod("goToStep", OnboardingStep::class.java)
            .apply { isAccessible = true }
        goToStepMethod.invoke(fragment, OnboardingStep.KEYBOARDS)
        shadowOf(Looper.getMainLooper()).idle()
        val stepTextsKeyboards = collectTexts(requireNotNull(fragment.view?.findViewById(R.id.onboarding_step_container)))
        assertTrue(
            "Step 1 should reassure user that extra custom/Morse layouts are preserved",
            stepTextsKeyboards.any { it.contains(activity.getString(R.string.onboarding_extra_keyboards_preserved_note)) },
        )

        goToStepMethod.invoke(fragment, OnboardingStep.FINISH_AND_TRY)
        shadowOf(Looper.getMainLooper()).idle()
        val stepTextsFinish = collectTexts(requireNotNull(fragment.view?.findViewById(R.id.onboarding_step_container)))
        assertTrue(
            "Step 6 should explain preserved non-catalog skin",
            stepTextsFinish.any { it.contains(activity.getString(R.string.onboarding_skin_current_other_note)) },
        )

        goToStepMethod.invoke(fragment, OnboardingStep.COMPLETE)
        shadowOf(Looper.getMainLooper()).idle()
        val stepTextsComplete = collectTexts(requireNotNull(fragment.view?.findViewById(R.id.onboarding_step_container)))
        assertTrue(
            "Summary should display preserved skin label instead of Standard",
            stepTextsComplete.any { it.contains(activity.getString(R.string.onboarding_skin_current_other)) },
        )
        assertTrue(
            "Summary should display full-keyboard input mode when no 12-key is selected",
            stepTextsComplete.any {
                it.contains(activity.getString(R.string.onboarding_summary_qwerty_glide_on)) ||
                    it.contains(activity.getString(R.string.onboarding_summary_qwerty_glide_off))
            },
        )

        controller.destroy()
    }

    @Test
    fun enableKeyboardFragmentRoutesFirstRunToOnboardingAndReturningUsersToHome() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val container = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(container)

        val navController = Mockito.mock(NavController::class.java)
        val enableDest = Mockito.mock(NavDestination::class.java).apply {
            Mockito.`when`(id).thenReturn(R.id.enableKeyboardFragment)
        }
        Mockito.`when`(navController.currentDestination).thenReturn(enableDest)
        Navigation.setViewNavController(container, navController)

        val fragment = EnableKeyboardFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            appPreference = AppPreference
        }
        activity.supportFragmentManager.beginTransaction().add(container.id, fragment, "enable").commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val navigateMethod = EnableKeyboardFragment::class.java
            .getDeclaredMethod("navigateAfterKeyboardEnabled")
            .apply { isAccessible = true }

        // First-run (onboarding not completed) -> usabilityOnboardingFragment with ARG_FROM_FIRST_RUN = true
        AppPreference.usability_onboarding_completed_preference = false
        assertEquals(true, navigateMethod.invoke(fragment))
        val argsCaptor = org.mockito.ArgumentCaptor.forClass(Bundle::class.java)
        Mockito.verify(navController).navigate(
            Mockito.eq(R.id.usabilityOnboardingFragment),
            argsCaptor.capture(),
            Mockito.any(NavOptions::class.java),
        )
        assertTrue(argsCaptor.value.getBoolean(UsabilityOnboardingFragment.ARG_FROM_FIRST_RUN, false))

        // Already completed + new home -> navigation_setting
        Mockito.reset(navController)
        Mockito.`when`(navController.currentDestination).thenReturn(enableDest)
        AppPreference.usability_onboarding_completed_preference = true
        AppPreference.setting_use_new_home_screen_preference = true
        assertEquals(true, navigateMethod.invoke(fragment))
        Mockito.verify(navController).navigate(
            Mockito.eq(R.id.navigation_setting),
            Mockito.isNull(),
            Mockito.any(NavOptions::class.java),
        )

        // Already completed + legacy home -> settingMainFragment
        Mockito.reset(navController)
        Mockito.`when`(navController.currentDestination).thenReturn(enableDest)
        AppPreference.setting_use_new_home_screen_preference = false
        assertEquals(true, navigateMethod.invoke(fragment))
        Mockito.verify(navController).navigate(
            Mockito.eq(R.id.settingMainFragment),
            Mockito.isNull(),
            Mockito.any(NavOptions::class.java),
        )

        // Guard: if NavController already navigated away, do not double-navigate.
        Mockito.reset(navController)
        val otherDest = Mockito.mock(NavDestination::class.java).apply {
            Mockito.`when`(id).thenReturn(R.id.usabilityOnboardingFragment)
        }
        Mockito.`when`(navController.currentDestination).thenReturn(otherDest)
        assertEquals(false, navigateMethod.invoke(fragment))
        Mockito.verify(navController, Mockito.never()).navigate(
            Mockito.anyInt(),
            Mockito.any(),
            Mockito.any(NavOptions::class.java),
        )

        controller.destroy()
    }

    @Test
    fun conversionGuideComparesCandidatesAndSegmentsWithoutChangingSettings() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val root = fragment.requireView()
            val pills = root.findViewById<ViewGroup>(R.id.onboarding_step_pills)
            pills.getChildAt(OnboardingStep.CONVERSION.ordinal).performClick()
            val guide = ViewBunsetsuCursorGuideBinding.bind(
                root.allViews.filterIsInstance<BunsetsuCursorGuideView>().single(),
            )
            val off = guide.examples.getChildAt(0)
            val on = guide.examples.getChildAt(1)
            val main = shadowOf(Looper.getMainLooper())
            assertTrue(guide.next.performClick())
            main.idleFor(5, TimeUnit.SECONDS)
            // Manual input must take precedence over the automatic return to the first segment.
            assertTrue("箸を" in collectTexts(off))
            assertTrue("橋を" in collectTexts(on))
            assertTrue(on.contentDescription.contains("わたる"))
            assertTrue(guide.previous.performClick())
            main.idleFor(1, TimeUnit.SECONDS)
            // The preference list can dispatch visibility again when a row is laid out.
            guide.root.onVisibilityAggregated(true)
            main.idleFor(2, TimeUnit.SECONDS)
            assertTrue("橋を" in collectTexts(off))
            assertTrue(on.contentDescription.contains("橋を"))
            assertFalse(AppPreference.bunsetsu_separation_preference)
            assertFalse(AppPreference.bunsetsu_cursor_move_preference)
        }
    }

    @Test
    fun editingAnotherConversionOptionKeepsTheManuallySelectedGuideExample() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val root = fragment.requireView()
            val pills = root.findViewById<ViewGroup>(R.id.onboarding_step_pills)
            pills.getChildAt(OnboardingStep.CONVERSION.ordinal).performClick()
            fun guide() = ViewBunsetsuCursorGuideBinding.bind(
                root.allViews.filterIsInstance<BunsetsuCursorGuideView>().single(),
            )
            val main = shadowOf(Looper.getMainLooper())
            assertTrue(guide().next.performClick())
            main.idleFor(1, TimeUnit.SECONDS)
            assertTrue("箸を" in collectTexts(guide().examples))

            fragment.clickOption(R.string.onboarding_zero_query_title)
            main.idleFor(5, TimeUnit.SECONDS)
            assertTrue("箸を" in collectTexts(guide().examples))
            assertTrue(guide().previous.isEnabled)
            assertFalse(guide().next.isEnabled)

            // A rebuild can detach the card before the first frame of a manual key press.
            assertTrue(guide().previous.performClick())
            guide().root.onVisibilityAggregated(false)
            fragment.clickOption(R.string.onboarding_zero_query_title)
            guide().root.onVisibilityAggregated(true)
            main.idleFor(1, TimeUnit.SECONDS)
            val examples = guide().examples
            val off = collectTexts(examples.getChildAt(0))
            assertTrue("Expected 橋を after tapping left, got $off", "橋を" in off)
            assertTrue(examples.getChildAt(1).contentDescription.contains("橋を"))
            assertFalse(guide().previous.isEnabled)
            assertTrue(guide().next.isEnabled)
        }
    }

    @Test
    fun bunsetsuEditBarGuideRendersPreservesManualStateAndNeverMutatesPrefs() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val root = fragment.requireView()
            val pills = root.findViewById<ViewGroup>(R.id.onboarding_step_pills)
            pills.getChildAt(OnboardingStep.CONVERSION.ordinal).performClick()

            fun editBarGuide() = ViewBunsetsuEditBarGuideBinding.bind(
                root.allViews.filterIsInstance<BunsetsuEditBarGuideView>().single(),
            )
            val main = shadowOf(Looper.getMainLooper())
            assertTrue(editBarGuide().btnSlideLeft.performClick())
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(
                fragment.getString(R.string.bunsetsu_edit_bar_guide_caption_after),
                editBarGuide().demoCaption.text.toString(),
            )

            // Rebuilding conversion step via another option must preserve the edit bar guide state.
            fragment.clickOption(R.string.onboarding_zero_query_title)
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(
                fragment.getString(R.string.bunsetsu_edit_bar_guide_caption_after),
                editBarGuide().demoCaption.text.toString(),
            )
            assertTrue(editBarGuide().btnBefore.isEnabled)
            assertFalse(editBarGuide().btnSlideLeft.isEnabled)
            assertFalse(AppPreference.bunsetsu_edit_bar_preference)

            // Toggling the onboarding switch updates draft without saving prematurely.
            fragment.clickOption(R.string.onboarding_bunsetsu_edit_bar_title)
            val draft = ReflectionHelpers.getField<UsabilityOnboardingDraft>(fragment, "draft")
            assertTrue(draft.bunsetsuEditBar)
            assertFalse(AppPreference.bunsetsu_edit_bar_preference)

            fragment.clickOption(R.string.onboarding_committed_preedit_title)
            val updatedDraft = ReflectionHelpers.getField<UsabilityOnboardingDraft>(fragment, "draft")
            assertTrue(updatedDraft.committedPreeditInput)
            assertFalse(AppPreference.committed_preedit_input_preference)

            fun committedGuide() = ViewCommittedPreeditGuideBinding.bind(
                root.allViews.filterIsInstance<CommittedPreeditGuideView>().single(),
            )
            assertTrue(committedGuide().btnStepReplace.performClick())
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(
                fragment.getString(R.string.committed_preedit_guide_caption_replace),
                committedGuide().committedDemoCaption.text.toString(),
            )

            // Rebuilding conversion step preserves the committed-preedit preview selection.
            fragment.clickOption(R.string.onboarding_zero_query_title)
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(
                fragment.getString(R.string.committed_preedit_guide_caption_replace),
                committedGuide().committedDemoCaption.text.toString(),
            )
            assertFalse(committedGuide().btnStepReplace.isEnabled)
            assertFalse(AppPreference.committed_preedit_input_preference)
            assertFalse(AppPreference.committed_preedit_input_preference)

            // Leaving view destroys and cancels running animator on guide cleanly.
            val runningGuide = editBarGuide().root
            editBarGuide().btnBefore.performClick()
            controller.destroy()
            assertNull(ReflectionHelpers.getField<Any?>(runningGuide, "animation"))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun conversionGuideKeepsModeLabelsReadableOnNarrowScreensWithLargeText() {
        for (locale in listOf(Locale.JAPANESE, Locale.ENGLISH)) {
            val config = Configuration(context.resources.configuration).apply {
                setLocale(locale)
                fontScale = 2f
            }
            val themed = ContextThemeWrapper(
                context.createConfigurationContext(config), R.style.Theme_MarkdownKeyboard,
            )
            val guide = ViewBunsetsuCursorGuideBinding.inflate(LayoutInflater.from(themed))
            // A 320dp window with a 16dp outer margin on each side.
            val width = (288 * themed.resources.displayMetrics.density).toInt()
            guide.root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            guide.root.layout(0, 0, width, guide.root.measuredHeight)
            for (index in 0..1) {
                val row = guide.examples.getChildAt(index)
                val label = row.allViews.filterIsInstance<TextView>().first()
                assertTrue("${label.text} wrapped to ${label.lineCount} lines", label.lineCount in 1..2)
            }
            if (locale == Locale.ENGLISH) {
                assertEquals(1, guide.previous.lineCount)
                assertEquals(1, guide.next.lineCount)
            }
        }
    }

    @Test
    fun trialDefersDialogUntilActivityResumesAfterStateSave() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            delayPreferenceRead { entered, resume ->
                fragment.startStandardTrial()
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                controller.pause().stop().saveInstanceState(Bundle())
                assertTrue(fragment.childFragmentManager.isStateSaved)
                resume.complete(Unit)
                fragment.awaitJob("applyJob")
                assertNull(fragment.childFragmentManager.findFragmentByTag("keyboard-trial"))
                controller.restart().start().resume()
                shadowOf(Looper.getMainLooper()).idle()
                assertNotNull(fragment.childFragmentManager.findFragmentByTag("keyboard-trial"))
            }
        }
    }

    @Test
    fun quickTryWaitsForCurrentSettingsBeforeAllowingIndividualEdits() {
        AppPreference.live_conversion_preference = true
        AppPreference.candidate_column_preference = "3"
        AppPreference.vibration_preference = true
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            delayPreferenceRead { entered, resume ->
                val fragment = attachWizard(controller.get())
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val root = fragment.requireView()
                root.findViewById<View>(R.id.btn_onboarding_secondary).performClick()
                val title = fragment.getString(R.string.onboarding_vibration_title)
                assertFalse(title in collectTexts(root))
                resume.complete(Unit)
                fragment.awaitJob("initJob")

                var tile: View = root.allViews.filterIsInstance<TextView>().first { it.text.toString() == title }
                while (!tile.isClickable) tile = tile.parent as View
                assertTrue(tile.performClick())
                val pills = root.findViewById<ViewGroup>(R.id.onboarding_step_pills)
                pills.getChildAt(OnboardingStep.COMPLETE.ordinal).performClick()
                root.findViewById<View>(R.id.btn_onboarding_primary).performClick()
                fragment.awaitJob("applyJob")
                assertEquals(false, AppPreference.vibration_preference)
                assertEquals(true, AppPreference.live_conversion_preference)
                assertEquals("3", AppPreference.candidate_column_preference)
            }
        }
    }

    @Test
    fun restoringBeforeInitialReadCompletesReloadsUserSettingsInsteadOfSavingPlaceholder() {
        AppPreference.live_conversion_preference = true
        AppPreference.candidate_column_preference = "3"
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            delayPreferenceRead { entered, resume ->
                val original = attachWizard(controller.get())
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val restored = original.restoreInNewFragment()
                resume.complete(Unit)
                restored.awaitJob("initJob")
                val draft = ReflectionHelpers.getField<UsabilityOnboardingDraft>(restored, "draft")
                assertTrue(draft.liveConversion)
                assertEquals(3, draft.candidateColumns)

                val pills = restored.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
                pills.getChildAt(OnboardingStep.COMPLETE.ordinal).performClick()
                restored.requireView().findViewById<View>(R.id.btn_onboarding_primary).performClick()
                restored.awaitJob("applyJob")
                assertEquals(true, AppPreference.live_conversion_preference)
                assertEquals("3", AppPreference.candidate_column_preference)
            }
        }
    }

    @Test
    fun trialRestoreSurvivesNewViewModelAndRestoresOnlyWizardPreferencesIncludingAbsentKeys() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE, false)
        AppPreference.candidate_column_preference = "3"
        AppPreference.keyboardSkin = KeyboardSkinId.INDIGO_INK
        AppPreference.voice_input_space_custom_text = "private".repeat(20000)
        assertFalse(prefs.contains("live_conversion_preference"))
        val before = prefs.all - AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            fragment.startStandardTrial()
            fragment.awaitJob("applyJob")
            (fragment.childFragmentManager.findFragmentByTag("keyboard-trial") as DialogFragment).dismissNow()
            assertEquals("1", AppPreference.candidate_column_preference)
            assertTrue(prefs.contains("live_conversion_preference"))
            assertTrue(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE))

            val restored = fragment.restoreInNewFragment()
            restored.awaitJob("initJob")
            val vm = ViewModelProvider(restored, ViewModelProvider.NewInstanceFactory())[UsabilityOnboardingViewModel::class.java]
            val snapshot = requireNotNull(vm.initialSnapshot).state
            assertFalse(snapshot.containsKey(AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY))
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(snapshot)
                assertTrue("Trial state must stay compact", parcel.dataSize() < 32 * 1024)
            } finally {
                parcel.recycle()
            }
            AppPreference.voice_input_space_custom_text = "updated"
            assertTrue(restored.getString(R.string.onboarding_action_restore_previous) in collectTexts(restored.requireView()))
            restored.requireView().findViewById<View>(R.id.btn_onboarding_skip).performClick()
            val dialog = ReflectionHelpers.getField<AlertDialog>(restored, "activeExitDialog")
            assertTrue(dialog.isShowing)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            restored.awaitJob("applyJob")
            assertEquals(before, prefs.all - AppPreference.VOICE_INPUT_SPACE_CUSTOM_TEXT_KEY)
            assertEquals("updated", AppPreference.voice_input_space_custom_text)
            assertFalse(store.isOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PLACE))
        }
    }

    private fun UsabilityOnboardingFragment.clickOption(title: Int) {
        var target: View = requireView().allViews.filterIsInstance<TextView>()
            .first { it.text.toString() == getString(title) }
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
    }

    @Test
    fun qwertyNumberRowFollowsTheDraftBeforeApplyingSettings() {
        AppPreference.keyboard_order = listOf(KeyboardType.QWERTY)
        AppPreference.qwerty_show_number_buttons = false
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val pills = fragment.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
            fun toggleAndMeasure(): Int {
                pills.getChildAt(OnboardingStep.INPUT_FEEL.ordinal).performClick()
                fragment.clickOption(R.string.onboarding_qwerty_number_row_title)
                pills.getChildAt(OnboardingStep.FINISH_AND_TRY.ordinal).performClick()
                val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
                waitUntil("keyboard preview") { preview.ready || !preview.loading }
                assertTrue(preview.ready)
                val body = requireNotNull(preview.nativeBody)
                // A VISIBLE number key can still be constrained to zero height.
                body.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(660, View.MeasureSpec.EXACTLY),
                )
                body.layout(0, 0, 1080, 660)
                assertTrue(body.findViewById<View>(com.kazumaproject.qwerty_keyboard.R.id.key_q).height > 0)
                val number = body.findViewById<View>(com.kazumaproject.qwerty_keyboard.R.id.key_1)
                return if (number.visibility == View.VISIBLE) number.height else 0
            }
            assertTrue(toggleAndMeasure() > 0)
            assertEquals(0, toggleAndMeasure())
            assertEquals(false, AppPreference.qwerty_show_number_buttons)
        }
    }

    @Test
    fun separateShortcutToolbarIsVisibleBeforeApplyingDraft() {
        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY)
        AppPreference.shortcut_toolbar_visibility_preference = false
        AppPreference.shortcut_toolbar_integrated_in_suggestion_preference = false
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val root = fragment.requireView()
            val pills = root.findViewById<ViewGroup>(R.id.onboarding_step_pills)
            pills.getChildAt(OnboardingStep.CANDIDATE_BAR.ordinal).performClick()
            fragment.clickOption(R.string.onboarding_toolbar_title)
            fragment.clickOption(R.string.onboarding_toolbar_separate_title)
            pills.getChildAt(OnboardingStep.FINISH_AND_TRY.ordinal).performClick()
            val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
            waitUntil("keyboard preview") { preview.ready || !preview.loading }
            assertTrue(preview.ready)
            val bar = preview.findViewById<View>(R.id.shortcut_toolbar_recyclerview)
            assertEquals(View.VISIBLE, bar.visibility)
            assertTrue(bar.layoutParams.height > 0)
            assertFalse(AppPreference.shortcut_toolbar_visibility_preference)
        }
    }

    @Test
    fun fitTenkeyPreviewTracksTheDraftFlickGuideBeforeAndAfterEachTrial() {
        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY)
        AppPreference.tenkey_keymap_guide_layout = false
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val pills = fragment.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
            fragment.clickOption(R.string.fit_tenkey_title)
            fun guide(): Pair<Boolean, Float?> {
                val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
                waitUntil("Fit preview") { preview.ready || !preview.loading }
                assertTrue(preview.ready)
                val appearance = (preview.nativeBody as AdaptiveTenKeyView).keyAppearance
                return appearance.showFlickGuide to appearance.keyTextSizeSp
            }
            for (enabled in listOf(true, false)) {
                pills.getChildAt(OnboardingStep.INPUT_FEEL.ordinal).performClick()
                fragment.clickOption(R.string.onboarding_keymap_guide_title)
                pills.getChildAt(OnboardingStep.FINISH_AND_TRY.ordinal).performClick()
                val before = guide()
                assertEquals(!enabled, AppPreference.tenkey_keymap_guide_layout)
                fragment.clickOption(R.string.onboarding_action_apply_and_try)
                fragment.awaitJob("applyJob")
                (fragment.childFragmentManager.findFragmentByTag("keyboard-trial") as DialogFragment).dismissNow()
                assertEquals(enabled, AppPreference.tenkey_keymap_guide_layout)
                val after = guide()
                assertEquals(enabled, after.first)
                assertEquals(after, before)
            }
        }
    }

    @Test
    fun fitTenkeyPreviewUsesItsSavedHeight() =
        checkFitPreviewSize(R.string.fit_tenkey_title, KeyboardSurfaceSizeTarget.ADAPTIVE_TENKEY, 187)

    @Test
    fun fitQwertyPreviewUsesItsSavedHeight() =
        checkFitPreviewSize(R.string.fit_qwerty_title, KeyboardSurfaceSizeTarget.ADAPTIVE_QWERTY, 257)

    private fun checkFitPreviewSize(title: Int, type: KeyboardSurfaceSizeTarget, heightDp: Int) {
        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY)
        val sizes = KeyboardSurfaceSizePreferences(PreferenceManager.getDefaultSharedPreferences(context))
        val saved = sizes.read(type, false).copy(heightDp = heightDp, widthPercent = 80)
        sizes.save(type, false, saved)
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            fun selectFit() {
                fragment.clickOption(title)
                fragment.requireView().findViewById<View>(R.id.btn_onboarding_secondary).performClick()
            }
            fun applyTrial() {
                fragment.clickOption(R.string.onboarding_action_apply_and_try)
                fragment.awaitJob("applyJob")
                (fragment.childFragmentManager.findFragmentByTag("keyboard-trial") as DialogFragment).dismissNow()
            }
            fun checkPreview(expectedHeight: Int) {
                val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
                waitUntil("Fit preview") { preview.ready || !preview.loading }
                assertTrue(preview.ready)
                val body = requireNotNull(preview.nativeBody).layoutParams
                val widthPx = preview.logicalScreenWidth().toInt() * saved.widthPercent / 100
                val heightPx = (expectedHeight * fragment.resources.displayMetrics.density).toInt()
                assertEquals(widthPx to heightPx, body.width to body.height)
            }
            selectFit()
            checkPreview(heightDp)
            applyTrial()
            assertEquals(saved, sizes.read(type, false))
            fragment.clickOption(R.string.onboarding_height_normal)
            checkPreview(OnboardingHeightPreset.NORMAL.heightDp)
            assertEquals(saved, sizes.read(type, false))
            applyTrial()
            assertEquals(saved.copy(heightDp = OnboardingHeightPreset.NORMAL.heightDp), sizes.read(type, false))

            // Re-selecting the partial preset discards the previous trial's explicit height.
            fragment.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
                .getChildAt(OnboardingStep.PRESET.ordinal).performClick()
            selectFit()
            checkPreview(heightDp)
            applyTrial()
            assertEquals(saved, sizes.read(type, false))
        }
    }

    @Test
    fun bothFitStylesCanBePreviewedAndToggledWithoutApplyingAnyChanges() {
        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY)
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val pills = fragment.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
            for ((title, type) in listOf(
                R.string.fit_tenkey_title to KeyboardType.ADAPTIVE_TENKEY,
                R.string.fit_qwerty_title to KeyboardType.ADAPTIVE_QWERTY,
            )) {
                fragment.clickOption(title)
                fragment.requireView().findViewById<View>(R.id.btn_onboarding_secondary).performClick()
                val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
                waitUntil("Fit preview") { preview.ready || !preview.loading }
                assertTrue(preview.ready)
                assertEquals(type, preview.visualType)
                val note = fragment.getString(
                    R.string.onboarding_fit_trial_note,
                    fragment.getString(title),
                    fragment.getString(R.string.fit_settings_start_calibration),
                )
                assertTrue(note in collectTexts(fragment.requireView()))
                pills.getChildAt(OnboardingStep.KEYBOARDS.ordinal).performClick()
                fragment.clickOption(title)
                val draft = ReflectionHelpers.getField<UsabilityOnboardingDraft>(fragment, "draft")
                assertFalse(type in draft.keyboards)
                assertEquals(listOf(KeyboardType.TENKEY), AppPreference.keyboard_order)
                pills.getChildAt(OnboardingStep.PRESET.ordinal).performClick()
            }
        }
    }

    @Test
    fun kanaPresetPreviewsUseDraftLayoutAndStyleWithoutChangingSavedSettings() {
        AppPreference.keyboard_order = listOf(KeyboardType.TENKEY)
        AppPreference.sumire_input_method = "toggle"
        AppPreference.sumire_keyboard_style = "circle"
        Robolectric.buildActivity(FragmentActivity::class.java).setup().use { controller ->
            val fragment = attachWizard(controller.get())
            fragment.awaitJob("initJob")
            val pills = fragment.requireView().findViewById<ViewGroup>(R.id.onboarding_step_pills)
            for (preset in listOf(OnboardingPresetId.CURSOR_KANA, OnboardingPresetId.AZOOKEY)) {
                fragment.clickOption(preset.titleRes)
                pills.getChildAt(OnboardingStep.FINISH_AND_TRY.ordinal).performClick()
                val preview = ReflectionHelpers.getField<KeyboardPreviewView>(fragment, "activePreviewView")
                waitUntil("kana preview") { preview.ready || !preview.loading }
                assertTrue(preview.ready)
                assertEquals(KeyboardType.SUMIRE, preview.visualType)
                val keys = requireNotNull(preview.resolvedLayout).keys
                assertEquals(KeyType.PETAL_FLICK, keys.single { it.label == "あ" }.keyType)
                if (preset == OnboardingPresetId.CURSOR_KANA) {
                    assertEquals(KeyAction.MoveCursorLeft, keys.single { it.row == 1 && it.column == 0 }.action)
                    assertEquals(KeyAction.MoveCursorRight, keys.single { it.row == 1 && it.column == 4 }.action)
                } else {
                    assertEquals(KeyAction.SwitchToNumberLayout, keys.single { it.row == 0 && it.column == 0 }.action)
                    assertEquals(KeyAction.SwitchToEnglishLayout, keys.single { it.row == 1 && it.column == 0 }.action)
                    assertEquals(true, preview.shortcutToolbarIntegratedOverride)
                    assertEquals(true, preview.shortcutToolbarVisibleOverride)
                    assertEquals(View.GONE, preview.findViewById<View>(R.id.shortcut_toolbar_recyclerview).visibility)
                }
                assertEquals(listOf(KeyboardType.TENKEY), AppPreference.keyboard_order)
                assertEquals("toggle", AppPreference.sumire_input_method)
                assertEquals("circle", AppPreference.sumire_keyboard_style)
                pills.getChildAt(OnboardingStep.PRESET.ordinal).performClick()
            }
        }
    }

    private fun attachWizard(
        activity: FragmentActivity,
        saved: Fragment.SavedState? = null,
    ): UsabilityOnboardingFragment {
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val host = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(host)
        val fragment = UsabilityOnboardingFragment().apply {
            ReflectionHelpers.setField(this, "injected", true)
            appPreference = AppPreference
            dictionaryOverrideStoreProvider = Provider { DictionaryOverrideStore(activity.applicationContext, DictionaryOverrideValidator()) }
            setInitialSavedState(saved)
        }
        activity.supportFragmentManager.beginTransaction().add(host.id, fragment).commitNow()
        return fragment
    }

    private fun UsabilityOnboardingFragment.restoreInNewFragment(): UsabilityOnboardingFragment {
        val activity = requireActivity()
        val manager = parentFragmentManager
        val saved = requireNotNull(manager.saveFragmentInstanceState(this))
        manager.beginTransaction().remove(this).commitNow()
        return attachWizard(activity, saved)
    }

    private fun UsabilityOnboardingFragment.startStandardTrial() {
        val root = requireView()
        val title = getString(R.string.onboarding_preset_standard_title)
        root.allViews.first { it.contentDescription?.startsWith(title) == true }.performClick()
        root.findViewById<View>(R.id.btn_onboarding_secondary).performClick()
        root.allViews.filterIsInstance<TextView>()
            .first { it.text.toString() == getString(R.string.onboarding_action_apply_and_try) }
            .performClick()
    }

    private fun delayPreferenceRead(block: (CountDownLatch, CompletableDeferred<Unit>) -> Unit) {
        val entered = CountDownLatch(1)
        val resume = CompletableDeferred<Unit>()
        val previous = SettingsLoadDiagnostics.beforeLoad
        SettingsLoadDiagnostics.beforeLoad = { stage ->
            if (stage == SettingsLoadStage.PREFERENCES) {
                entered.countDown()
                resume.await()
            }
        }
        try {
            block(entered, resume)
        } finally {
            SettingsLoadDiagnostics.beforeLoad = previous
            resume.complete(Unit)
        }
    }

    private fun UsabilityOnboardingFragment.awaitJob(field: String) {
        val job = ReflectionHelpers.getField<Job?>(this, field) ?: return
        waitUntil(field) { job.isCompleted }
        assertFalse("$field failed or was cancelled", job.isCancelled)
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        error("Timed out waiting for $description")
    }

    private fun collectTexts(root: View): List<String> {
        val result = mutableListOf<String>()
        if (root is TextView) {
            result += root.text?.toString().orEmpty()
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                result += collectTexts(root.getChildAt(i))
            }
        }
        return result
    }
}
