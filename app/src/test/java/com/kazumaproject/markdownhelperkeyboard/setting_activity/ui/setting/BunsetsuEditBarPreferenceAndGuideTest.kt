package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.allViews
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuEditBarGuideBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuEditBarPreviewBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.BunsetsuEditBarConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.ImePreferencesSnapshot
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BunsetsuEditBarPreferenceAndGuideTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsAndSnapshotConfigAreConsistent() {
        assertFalse(AppPreference.bunsetsu_edit_bar_preference)
        assertTrue(AppPreference.bunsetsu_edit_bar_hiragana_preference)
        assertTrue(AppPreference.bunsetsu_edit_bar_tap_to_split_preference)
        assertFalse(AppPreference.bunsetsu_edit_bar_hide_candidates_preference)
        assertEquals("1", AppPreference.bunsetsu_edit_bar_max_lines_preference)
        assertTrue(AppPreference.bunsetsu_edit_bar_highlight_uncertain_preference)

        val defaultConfig = ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig
        assertEquals(BunsetsuEditBarConfig(), defaultConfig)
        assertFalse(defaultConfig.enabled)
        assertFalse(defaultConfig.floating)
        assertEquals(16, defaultConfig.textSizeSp)
        assertTrue(defaultConfig.showHiragana)
        assertTrue(defaultConfig.tapToSplit)
        assertFalse(defaultConfig.hideCandidatesUntilFocus)
        assertEquals(1, defaultConfig.maxLines)
        assertTrue(defaultConfig.highlightUncertain)

        AppPreference.bunsetsu_edit_bar_preference = true
        assertFalse(ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig.hideCandidatesUntilFocus)

        AppPreference.bunsetsu_edit_bar_floating_preference = true
        AppPreference.bunsetsu_edit_bar_text_size_preference = 20
        AppPreference.bunsetsu_edit_bar_hiragana_preference = false
        AppPreference.bunsetsu_edit_bar_tap_to_split_preference = false
        AppPreference.bunsetsu_edit_bar_hide_candidates_preference = true
        AppPreference.bunsetsu_edit_bar_max_lines_preference = "2"
        AppPreference.bunsetsu_edit_bar_highlight_uncertain_preference = false

        val updated = ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig
        assertTrue(updated.enabled)
        assertTrue(updated.floating)
        assertEquals(20, updated.textSizeSp)
        assertFalse(updated.showHiragana)
        assertFalse(updated.tapToSplit)
        assertTrue(updated.hideCandidatesUntilFocus)
        assertEquals(2, updated.maxLines)
        assertFalse(updated.highlightUncertain)
    }

    @Test
    fun livesInConversionEngineWithCrossLinkInCandidateDisplayAndPreservesSiblingOrder() {
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val mainPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_KEY))
        val floatingPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_FLOATING_KEY))
        val sizePref = requireNotNull(engine.findPreference<SeekBarPreference>(AppPreference.BUNSETSU_EDIT_BAR_TEXT_SIZE_KEY))
        val hiraganaPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_HIRAGANA_KEY))
        val splitPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_TAP_TO_SPLIT_KEY))
        val hidePref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_HIDE_CANDIDATES_KEY))
        val linesPref = requireNotNull(engine.findPreference<ListPreference>(AppPreference.BUNSETSU_EDIT_BAR_MAX_LINES_KEY))
        val uncertainPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(AppPreference.BUNSETSU_EDIT_BAR_HIGHLIGHT_UNCERTAIN_KEY))

        assertEquals("settings_engine_conversion", mainPref.parent?.key)
        val preview = requireNotNull(engine.findPreference<Preference>(BunsetsuEditBarPreviewView.KEY))
        assertEquals(R.layout.view_bunsetsu_edit_bar_preview, preview.layoutResource)
        assertFalse(preview.isSelectable)
        assertFalse(preview.isPersistent)
        assertFalse(mainPref.isChecked)
        assertFalse(floatingPref.isChecked)
        assertFalse(floatingPref.isEnabled)
        assertFalse(sizePref.isEnabled)
        assertTrue(sizePref.updatesContinuously)
        assertEquals(12, sizePref.min)
        assertEquals(16, sizePref.value)
        assertEquals(24, sizePref.max)
        assertTrue(hiraganaPref.isChecked)
        assertFalse(hiraganaPref.isEnabled)
        assertTrue(splitPref.isChecked)
        assertFalse(splitPref.isEnabled)
        assertFalse(hidePref.isChecked)
        assertFalse(hidePref.isEnabled)
        assertEquals("1", linesPref.value)
        assertFalse(linesPref.isEnabled)
        assertTrue(uncertainPref.isChecked)
        assertFalse(uncertainPref.isEnabled)

        mainPref.isChecked = true
        assertTrue(floatingPref.isEnabled)
        assertTrue(sizePref.isEnabled)
        assertTrue(hiraganaPref.isEnabled)
        assertTrue(splitPref.isEnabled)
        assertTrue(hidePref.isEnabled)
        assertFalse(hidePref.isChecked)
        assertTrue(linesPref.isEnabled)
        assertTrue(uncertainPref.isEnabled)

        hiraganaPref.isChecked = false
        val convertedText = ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig
        assertFalse(convertedText.showHiragana)
        assertTrue(convertedText.tapToSplit)
        hiraganaPref.isChecked = true
        splitPref.isChecked = false
        val selectOnTap = ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig
        assertTrue(selectOnTap.showHiragana)
        assertFalse(selectOnTap.tapToSplit)

        val candidateDisplay = manager.inflateFromResource(context, R.xml.pref_candidate_display, null)
        assertNotNull(candidateDisplay.findPreference<Preference>("settings_engine_enable_bunsetsu_edit_bar_link"))
    }

    @Test
    fun searchableInBothScopesWithoutDuplicatesAndSurvivesBackup() {
        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertEquals(1, index.count { it.key == AppPreference.BUNSETSU_EDIT_BAR_FLOATING_KEY })
            val size = index.single { it.key == AppPreference.BUNSETSU_EDIT_BAR_TEXT_SIZE_KEY }
            assertFalse(index.any { it.key == BunsetsuEditBarPreviewView.KEY })
            if (scope == SettingSearchScope.LEGACY_TABS) {
                assertTrue(BunsetsuEditBarPreviewView.KEY in requireNotNull(size.legacyTarget).relatedPreferenceKeys)
            }
            assertEquals(1, index.count { it.key == AppPreference.BUNSETSU_EDIT_BAR_HIRAGANA_KEY })
            assertEquals(1, index.count { it.key == AppPreference.BUNSETSU_EDIT_BAR_TAP_TO_SPLIT_KEY })
            assertEquals(
                1,
                index.count { it.key == AppPreference.BUNSETSU_EDIT_BAR_KEY },
            )
            assertTrue(SettingSearchIndex.search(jaContext, index, "文節編集バー").any {
                it.key == AppPreference.BUNSETSU_EDIT_BAR_KEY
            })
            assertTrue(SettingSearchIndex.search(jaContext, index, "スライド").any {
                it.key == AppPreference.BUNSETSU_EDIT_BAR_KEY
            })
            assertEquals(
                0,
                index.count { it.key == "settings_engine_enable_bunsetsu_edit_bar_link" },
            )
        }

        assertTrue(
            SettingDestinations.frequentCandidates(context).any {
                it.key == AppPreference.BUNSETSU_EDIT_BAR_KEY
            },
        )

        for (enabled in listOf(false, true)) {
            AppPreference.bunsetsu_edit_bar_preference = true
            AppPreference.bunsetsu_edit_bar_hide_candidates_preference = enabled
            AppPreference.bunsetsu_edit_bar_hiragana_preference = enabled
            AppPreference.bunsetsu_edit_bar_tap_to_split_preference = !enabled
            AppPreference.bunsetsu_edit_bar_floating_preference = enabled
            AppPreference.bunsetsu_edit_bar_text_size_preference = 23
            val backup = AppPreference.exportAllToJson()
            AppPreference.bunsetsu_edit_bar_floating_preference = !enabled
            AppPreference.bunsetsu_edit_bar_text_size_preference = 12
            AppPreference.bunsetsu_edit_bar_preference = false
            AppPreference.bunsetsu_edit_bar_hide_candidates_preference = !enabled
            AppPreference.bunsetsu_edit_bar_hiragana_preference = !enabled
            AppPreference.bunsetsu_edit_bar_tap_to_split_preference = enabled
            AppPreference.importAllFromJson(backup)
            assertEquals(enabled, AppPreference.bunsetsu_edit_bar_floating_preference)
            assertEquals(23, AppPreference.bunsetsu_edit_bar_text_size_preference)
            assertTrue(AppPreference.bunsetsu_edit_bar_preference)
            assertEquals(enabled, AppPreference.bunsetsu_edit_bar_hide_candidates_preference)
            assertEquals(enabled, AppPreference.bunsetsu_edit_bar_hiragana_preference)
            assertEquals(!enabled, AppPreference.bunsetsu_edit_bar_tap_to_split_preference)
        }

        // Legacy backups without segment bar settings use the defaults.
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertEquals(BunsetsuEditBarConfig(), ImePreferencesSnapshot.from(AppPreference).bunsetsuEditBarConfig)
    }

    @Test
    fun previewTracksPlacementAndTextWhileAttachedAndRefreshesWhenRecycled() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val preview = ViewBunsetsuEditBarPreviewBinding.inflate(activity.layoutInflater, parent, true)
            val bar = preview.previewBar
            fun readingSize() = bar.allViews.filterIsInstance<TextView>().first().textSize
            val defaultSize = readingSize()
            assertFalse(bar.isEnabled)
            assertNull(bar.listener)
            assertEquals(0f, bar.elevation, 0f)

            AppPreference.bunsetsu_edit_bar_floating_preference = true
            AppPreference.bunsetsu_edit_bar_text_size_preference = 24
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(bar.elevation > 0f)
            val enlarged = readingSize()
            assertTrue(enlarged > defaultSize)

            parent.removeView(preview.root)
            AppPreference.bunsetsu_edit_bar_floating_preference = false
            AppPreference.bunsetsu_edit_bar_text_size_preference = 12
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(enlarged, readingSize(), 0f)
            parent.addView(preview.root)
            assertEquals(0f, bar.elevation, 0f)
            assertTrue(readingSize() < defaultSize)
            assertFalse(AppPreference.bunsetsu_edit_bar_preference)
        }
    }

    @Test
    fun animatedGuideTransitionsWithoutMutatingPreferencesAndClearsAnimationsOnHideAndDetach() {
        val themed = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val binding = ViewBunsetsuEditBarGuideBinding.inflate(LayoutInflater.from(themed))
        val guide = binding.root

        assertEquals(
            themed.getString(R.string.bunsetsu_edit_bar_guide_caption_before),
            binding.demoCaption.text.toString(),
        )
        assertFalse(binding.btnBefore.isEnabled)
        assertTrue(binding.btnSlideLeft.isEnabled)

        assertTrue(binding.btnSlideLeft.performClick())
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(
            themed.getString(R.string.bunsetsu_edit_bar_guide_caption_after),
            binding.demoCaption.text.toString(),
        )
        assertTrue(binding.btnBefore.isEnabled)
        assertFalse(binding.btnSlideLeft.isEnabled)

        // Hide mid-animation: animator must be cancelled and cleared.
        assertTrue(binding.btnBefore.performClick())
        guide.onVisibilityAggregated(false)
        assertNull(ReflectionHelpers.getField<Any?>(guide, "animation"))
        assertEquals(1f, binding.btnBefore.scaleX, 0.001f)
        assertEquals(1f, binding.btnSlideLeft.scaleX, 0.001f)
        assertEquals(
            themed.getString(R.string.bunsetsu_edit_bar_guide_caption_before),
            binding.demoCaption.text.toString(),
        )

        // Detach also cancels animator cleanly and guide never writes preferences.
        guide.onVisibilityAggregated(true)
        binding.btnSlideLeft.performClick()
        ReflectionHelpers.callInstanceMethod<Unit>(guide, "onDetachedFromWindow")
        assertNull(ReflectionHelpers.getField<Any?>(guide, "animation"))
        assertFalse(AppPreference.bunsetsu_edit_bar_preference)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun animatedGuideRemainsReadableOnNarrowScreensWithLargeFont() {
        for (locale in listOf(Locale.JAPANESE, Locale.ENGLISH)) {
            val config = Configuration(context.resources.configuration).apply {
                setLocale(locale)
                fontScale = 2f
            }
            val themed = ContextThemeWrapper(
                context.createConfigurationContext(config),
                R.style.Theme_MarkdownKeyboard,
            )
            val binding = ViewBunsetsuEditBarGuideBinding.inflate(LayoutInflater.from(themed))
            val width = (288 * themed.resources.displayMetrics.density).toInt()
            binding.root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            binding.root.layout(0, 0, width, binding.root.measuredHeight)
            assertTrue(binding.btnBefore.lineCount in 1..2)
            assertTrue(binding.btnSlideLeft.lineCount in 1..2)
        }
    }

    @Test
    fun demoStageYieldsVerticalScrollAndCapturesHorizontalSlide() {
        val themed = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
        val binding = ViewBunsetsuEditBarGuideBinding.inflate(LayoutInflater.from(themed))
        val guide = binding.root
        val width = (360 * themed.resources.displayMetrics.density).toInt()
        guide.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        guide.layout(0, 0, width, guide.measuredHeight)
        val stage = binding.demoStage.getChildAt(0)
        val now = SystemClock.uptimeMillis()

        // Vertical drag must yield back to parent scrolling without changing progress.
        val downV = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 200f, 100f, 0)
        assertTrue(stage.onTouchEvent(downV))
        val moveV = MotionEvent.obtain(now, now + 16, MotionEvent.ACTION_MOVE, 204f, 200f, 0)
        assertFalse(stage.onTouchEvent(moveV))
        assertEquals(0f, ReflectionHelpers.getField<Float>(guide, "progress"), 0.001f)
        downV.recycle()
        moveV.recycle()

        // Horizontal drag left must capture touch and advance progress toward 1.0.
        val downH = MotionEvent.obtain(now + 40, now + 40, MotionEvent.ACTION_DOWN, 250f, 100f, 0)
        assertTrue(stage.onTouchEvent(downH))
        val moveH = MotionEvent.obtain(now + 40, now + 60, MotionEvent.ACTION_MOVE, 120f, 102f, 0)
        assertTrue(stage.onTouchEvent(moveH))
        assertTrue(ReflectionHelpers.getField<Float>(guide, "progress") > 0.5f)
        val cancelH = MotionEvent.obtain(now + 40, now + 80, MotionEvent.ACTION_CANCEL, 120f, 102f, 0)
        assertTrue(stage.onTouchEvent(cancelH))
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertEquals(1f, ReflectionHelpers.getField<Float>(guide, "progress"), 0.001f)
        downH.recycle()
        moveH.recycle()
        cancelH.recycle()
    }
}
