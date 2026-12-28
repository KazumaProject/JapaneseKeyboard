package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.preference.ListPreference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewCommittedPreeditGuideBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.committed_preedit.CommittedPreeditEnterBehavior
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommittedPreeditPreferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsOffAndSnapshotReflectsChanges() {
        assertFalse(AppPreference.committed_preedit_input_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig.enabled)

        AppPreference.committed_preedit_input_preference = true
        assertTrue(ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig.enabled)
    }

    @Test
    fun livesInConversionEngineCategoryWithoutBreakingExistingOrder() {
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val pref = requireNotNull(
            engine.findPreference<SwitchPreferenceCompat>(AppPreference.COMMITTED_PREEDIT_INPUT_KEY),
        )
        assertEquals("settings_engine_conversion", pref.parent?.key)
        assertFalse(pref.isChecked)
        assertTrue(pref.isEnabled)
    }

    @Test
    fun searchableInBothScopesFrequentCandidateAndBackupSafe() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertEquals(
                1,
                index.count { it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY },
            )
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "確定なし入力").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
                },
            )
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "下線なし").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
                },
            )
        }

        assertTrue(
            SettingDestinations.frequentCandidates(context).any {
                it.key == AppPreference.COMMITTED_PREEDIT_INPUT_KEY
            },
        )

        AppPreference.committed_preedit_input_preference = true
        val backup = AppPreference.exportAllToJson()
        AppPreference.committed_preedit_input_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.committed_preedit_input_preference)

        // Legacy backup missing the key must default back to OFF.
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.committed_preedit_input_preference)
    }

    @Test
    fun enterBehaviorAndHoldOnDeleteDefaultsDependenciesSearchAndBackup() {
        assertEquals("newline", AppPreference.committed_preedit_enter_behavior)
        assertFalse(AppPreference.committed_preedit_hold_on_delete_preference)
        val initialConfig = ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig
        assertEquals(CommittedPreeditEnterBehavior.NEWLINE, initialConfig.enterBehavior)
        assertFalse(initialConfig.holdOnDelete)

        AppPreference.committed_preedit_enter_behavior = "swipe"
        AppPreference.committed_preedit_hold_on_delete_preference = true
        val updatedConfig = ImePreferencesSnapshot.from(AppPreference).committedPreeditConfig
        assertEquals(CommittedPreeditEnterBehavior.SWIPE, updatedConfig.enterBehavior)
        assertTrue(updatedConfig.holdOnDelete)

        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val enterPref = requireNotNull(
            engine.findPreference<ListPreference>(AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY),
        )
        val holdPref = requireNotNull(
            engine.findPreference<SwitchPreferenceCompat>(AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY),
        )
        assertEquals("settings_engine_conversion", enterPref.parent?.key)
        assertEquals("settings_engine_conversion", holdPref.parent?.key)
        assertEquals(AppPreference.COMMITTED_PREEDIT_INPUT_KEY, enterPref.dependency)
        assertEquals(AppPreference.COMMITTED_PREEDIT_INPUT_KEY, holdPref.dependency)
        assertEquals(listOf("newline", "commit", "swipe"), enterPref.entryValues.map(CharSequence::toString))
        assertEquals(3, enterPref.entries.size)

        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertEquals(1, index.count { it.key == AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY })
            assertEquals(1, index.count { it.key == AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY })
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "下スワイプ").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY
                },
            )
            assertTrue(
                SettingSearchIndex.search(jaContext, index, "保留").any {
                    it.key == AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY
                },
            )
        }

        assertTrue(
            SettingDestinations.frequentCandidates(context).any {
                it.key == AppPreference.COMMITTED_PREEDIT_ENTER_BEHAVIOR_KEY
            },
        )
        assertTrue(
            SettingDestinations.frequentCandidates(context).any {
                it.key == AppPreference.COMMITTED_PREEDIT_HOLD_ON_DELETE_KEY
            },
        )

        val backup = AppPreference.exportAllToJson()
        AppPreference.committed_preedit_enter_behavior = "commit"
        AppPreference.committed_preedit_hold_on_delete_preference = false
        AppPreference.importAllFromJson(backup)
        assertEquals("swipe", AppPreference.committed_preedit_enter_behavior)
        assertTrue(AppPreference.committed_preedit_hold_on_delete_preference)

        // Legacy backup missing keys falls back to defaults.
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertEquals("newline", AppPreference.committed_preedit_enter_behavior)
        assertFalse(AppPreference.committed_preedit_hold_on_delete_preference)
    }

    @Test
    fun previewGuideExistsInConversionCategoryTransitionsWithoutMutatingPrefsAndReleasesAnimations() {
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        val category = requireNotNull(engine.findPreference<PreferenceCategory>("settings_engine_conversion"))
        var hasGuide = false
        for (i in 0 until category.preferenceCount) {
            if (category.getPreference(i).layoutResource == R.layout.view_committed_preedit_guide) {
                hasGuide = true
                break
            }
        }
        assertTrue("Conversion category must include committed-preedit preview guide", hasGuide)

        val themed = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val binding = ViewCommittedPreeditGuideBinding.inflate(LayoutInflater.from(themed))
        val guide = binding.root
        val main = shadowOf(Looper.getMainLooper())

        assertFalse(binding.btnStepNormal.isEnabled)
        assertTrue(binding.btnStepOpen.isEnabled)
        assertTrue(binding.btnStepReplace.isEnabled)
        assertEquals(
            themed.getString(R.string.committed_preedit_guide_caption_normal),
            binding.committedDemoCaption.text.toString(),
        )

        assertTrue(binding.btnStepOpen.performClick())
        main.idleFor(1, TimeUnit.SECONDS)
        assertTrue(binding.btnStepNormal.isEnabled)
        assertFalse(binding.btnStepOpen.isEnabled)
        assertTrue(binding.btnStepReplace.isEnabled)
        assertEquals(
            themed.getString(R.string.committed_preedit_guide_caption_open),
            binding.committedDemoCaption.text.toString(),
        )
        assertFalse(AppPreference.committed_preedit_input_preference)

        assertTrue(binding.btnStepReplace.performClick())
        main.idleFor(1, TimeUnit.SECONDS)
        assertFalse(binding.btnStepReplace.isEnabled)
        assertEquals(
            themed.getString(R.string.committed_preedit_guide_caption_replace),
            binding.committedDemoCaption.text.toString(),
        )

        // Stage tap cycles Step 2 -> Step 0.
        assertTrue(binding.committedDemoStage.getChildAt(0).performClick())
        main.idleFor(1, TimeUnit.SECONDS)
        assertFalse(binding.btnStepNormal.isEnabled)

        // Start a transition, then hide/detach and ensure animator reference is cleared.
        assertTrue(binding.btnStepOpen.performClick())
        ReflectionHelpers.callInstanceMethod<Unit>(
            guide,
            "onVisibilityAggregated",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        assertNull(ReflectionHelpers.getField<Any?>(guide, "animation"))

        assertTrue(binding.btnStepReplace.performClick())
        ReflectionHelpers.callInstanceMethod<Unit>(guide, "onDetachedFromWindow")
        assertNull(ReflectionHelpers.getField<Any?>(guide, "animation"))
        assertFalse(AppPreference.committed_preedit_input_preference)
    }
}
