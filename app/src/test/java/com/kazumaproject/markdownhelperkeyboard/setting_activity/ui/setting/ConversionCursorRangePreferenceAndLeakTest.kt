package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.R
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
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import java.lang.ref.WeakReference
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversionCursorRangePreferenceAndLeakTest {

    private lateinit var context: Context
    private val key = AppPreference.CONVERSION_CURSOR_RESIZE_RANGE_KEY
    private val previewKey = ConversionCursorRangePreviewPreference.KEY

    @Before
    fun setUp() {
        context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        AppPreference.init(context)
    }

    @Test
    fun defaultsToFalseAndPersistsToSnapshotAndBackup() {
        assertFalse(AppPreference.conversion_cursor_resize_range_preference)
        assertFalse(ImePreferencesSnapshot.from(AppPreference).conversionCursorResizeRange)

        AppPreference.conversion_cursor_resize_range_preference = true
        assertTrue(AppPreference.conversion_cursor_resize_range_preference)
        assertTrue(ImePreferencesSnapshot.from(AppPreference).conversionCursorResizeRange)

        val backup = AppPreference.exportAllToJson()
        AppPreference.conversion_cursor_resize_range_preference = false
        AppPreference.importAllFromJson(backup)
        assertTrue(AppPreference.conversion_cursor_resize_range_preference)

        // Older backups without the key keep the OFF default
        AppPreference.importAllFromJson("{\"entries\":[]}")
        assertFalse(AppPreference.conversion_cursor_resize_range_preference)
    }

    @Test
    fun livesAfterKeepComposingInConversionEngineWithPreviewSibling() {
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val switchPref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(key))
        val previewPref = requireNotNull(engine.findPreference<ConversionCursorRangePreviewPreference>(previewKey))
        val parent = requireNotNull(switchPref.parent)
        assertEquals("settings_engine_conversion", parent.key)
        assertFalse(switchPref.isChecked)
        assertFalse(previewPref.isSelectable)
        assertFalse(previewPref.isPersistent)

        val siblingKeys = (0 until parent.preferenceCount).map { parent.getPreference(it).key }
        val keepIdx = siblingKeys.indexOf(AppPreference.CONVERSION_KEEP_COMPOSING_TEXT_KEY)
        assertEquals(keepIdx + 1, siblingKeys.indexOf(key))
        assertEquals(keepIdx + 2, siblingKeys.indexOf(previewKey))
    }

    @Test
    fun searchableInBothScopesWhilePreviewItemIsExcludedFromSearchResults() {
        val expected = SettingDestinationType.NavDestination(R.id.conversionEnginePreferenceFragment, key)
        for (scope in SettingSearchScope.entries) {
            val result = SettingSearchIndex.searchable(context, scope).single { it.key == key }
            assertEquals(SettingCategory.CONVERSION_ENGINE, result.category)
            assertEquals(expected, result.destination)
            if (scope == SettingSearchScope.LEGACY_TABS) {
                val target = requireNotNull(result.legacyTarget)
                assertEquals(SettingTabRegistry.TAB_CONVERSION_ENGINE, target.tabKey)
                assertEquals(R.id.conversionEnginePreferenceFragment, target.destinationId)
                assertEquals(key, target.preferenceKey)
            }
        }
        assertEquals(expected, SettingSearchIndex.destinationsForKeys(context, listOf(key)).single().destination)
        assertTrue(SettingDestinations.frequentCandidates(context).any { it.key == key })

        val jaConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.JAPANESE) }
        val jaContext = context.createConfigurationContext(jaConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(jaContext, scope)
            assertFalse(
                "Preview widget must not pollute search index ($scope)",
                index.any { it.key == previewKey },
            )
            assertTrue(SettingSearchIndex.search(jaContext, index, "Gboard").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "変換範囲").any { it.key == key })
            assertTrue(SettingSearchIndex.search(jaContext, index, "左右キー").any { it.key == key })
        }

        val legacyItem = SettingSearchIndex.searchable(jaContext, SettingSearchScope.LEGACY_TABS)
            .single { it.key == key }
        assertTrue(
            "Legacy search result should surface interactive preview alongside the switch",
            legacyItem.legacyTarget?.relatedPreferenceKeys?.contains(previewKey) == true,
        )

        val enConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val enContext = context.createConfigurationContext(enConfig)
        for (scope in listOf(SettingSearchScope.NEW_HOME, SettingSearchScope.LEGACY_TABS)) {
            val index = SettingSearchIndex.searchable(enContext, scope)
            assertTrue(SettingSearchIndex.search(enContext, index, "resize").any { it.key == key })
            assertTrue(SettingSearchIndex.search(enContext, index, "cursor").any { it.key == key })
        }
    }

    @Test
    fun dynamicSummaryReflectsBunsetsuCursorMovePriority() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val pref = requireNotNull(engine.findPreference<SwitchPreferenceCompat>(key))
        prefs.edit()
            .putBoolean("conversion_bunsetsu_separation_preference", false)
            .putBoolean("conversion_bunsetsu_cursor_move_preference", false)
            .commit()
        syncConversionCursorResizeRangeSummary(pref, prefs, context)
        assertEquals(context.getString(R.string.conversion_cursor_resize_range_summary_on), pref.summaryOn)

        // Separation ON alone does NOT override range resize
        prefs.edit().putBoolean("conversion_bunsetsu_separation_preference", true).commit()
        syncConversionCursorResizeRangeSummary(pref, prefs, context)
        assertEquals(context.getString(R.string.conversion_cursor_resize_range_summary_on), pref.summaryOn)

        // Separation + Bunsetsu cursor move both ON -> priority notice
        prefs.edit().putBoolean("conversion_bunsetsu_cursor_move_preference", true).commit()
        syncConversionCursorResizeRangeSummary(pref, prefs, context)
        assertEquals(
            context.getString(R.string.conversion_cursor_resize_range_summary_on_bunsetsu_priority),
            pref.summaryOn,
        )
    }

    @Test
    fun previewPreferenceInteractsCleanlyAndClearsReferencesWithoutLeaking() {
        val pref = ConversionCursorRangePreviewPreference(context)
        var tryClicks = 0
        pref.onTryRealKeyboard = { tryClicks += 1 }
        pref.updateOptions(
            cursorResizeRangeEnabled = false,
            keepComposingTextOnConversion = false,
            bunsetsuCursorMoveTakesPriority = false,
        )

        val itemView = LayoutInflater.from(context).inflate(
            R.layout.preference_conversion_cursor_range_preview,
            FrameLayout(context),
            false,
        )
        val holder = Reflect.callConstructor(
            PreferenceViewHolder::class.java,
            Reflect.ClassParameter.from(android.view.View::class.java, itemView),
        )
        pref.onBindViewHolder(holder)

        val previewView = requireNotNull(
            itemView.findViewById<ConversionCursorRangePreviewView>(R.id.conversion_cursor_range_preview_view),
        )
        val editorText = previewView.findViewById<TextView>(R.id.conversion_cursor_preview_editor_text)
        val leftBtn = previewView.findViewById<android.view.View>(R.id.conversion_cursor_preview_left)
        val rightBtn = previewView.findViewById<android.view.View>(R.id.conversion_cursor_preview_right)
        val confirmBtn = previewView.findViewById<android.view.View>(R.id.conversion_cursor_preview_confirm)
        val tryBtn = previewView.findViewById<android.view.View>(R.id.conversion_cursor_preview_try_real)

        // OFF mode: ▶ cycles candidates, range unchanged
        assertEquals("今日は", editorText.text.toString())
        rightBtn.performClick()
        assertEquals("きょうは", previewView.state.input)
        assertEquals(1, previewView.state.selectedCandidateIndex)

        // Switch to ON mode: ◀ shrinks range while keeping composing text
        pref.updateOptions(
            cursorResizeRangeEnabled = true,
            keepComposingTextOnConversion = false,
            bunsetsuCursorMoveTakesPriority = false,
        )
        assertEquals("きょうは", previewView.state.input)
        leftBtn.performClick()
        assertEquals("きょう", previewView.state.input)
        assertEquals("は", previewView.state.tail)
        assertTrue(editorText.text.toString().contains("今日"))
        assertTrue(editorText.text.toString().contains("は"))

        // Confirm promotes tail
        confirmBtn.performClick()
        assertEquals("今日", previewView.state.committed)
        assertEquals("は", previewView.state.input)

        // Try real keyboard callback fires while bound
        assertEquals(android.view.View.VISIBLE, tryBtn.visibility)
        tryBtn.performClick()
        assertEquals(1, tryClicks)

        // Teardown clears bound WeakReference and callbacks
        val previewRef = WeakReference(previewView)
        pref.clearPreview()
        assertNull(Reflect.getField<Any?>(pref, "boundPreviewRef"))
        assertNull(pref.onTryRealKeyboard)
        assertNull(previewView.onTryRealKeyboard)
        assertNotNull(previewRef.get())

        // Clicking try button after teardown must NOT invoke stale callback
        tryBtn.performClick()
        assertEquals(1, tryClicks)
    }

    @Test
    fun fragmentSyncsPreviewLiveUnregistersOnStopAndClearsPreviewOnDestroyView() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val manager = PreferenceManager(context)
        val engine = manager.inflateFromResource(context, R.xml.pref_conversion_engine, null)
        manager.setPreferences(engine)
        engine.onAttached()

        val fragment = spy(ConversionEnginePreferenceFragment::class.java)
        Reflect.setField(fragment, "mPreferenceManager", manager)
        doReturn(context).`when`(fragment).requireContext()
        doReturn(context).`when`(fragment).context

        val previewPref = requireNotNull(
            fragment.findPreference<ConversionCursorRangePreviewPreference>(previewKey),
        )
        previewPref.onTryRealKeyboard = {}

        fragment.onStart()
        val listener = Reflect.getField<SharedPreferences.OnSharedPreferenceChangeListener>(
            fragment,
            "dictionaryListener",
        )
        prefs.edit().putBoolean(key, true).commit()
        assertTrue(Reflect.getField(previewPref, "cursorResizeRangeEnabled"))

        fragment.onStop()
        val listenersField = prefs.javaClass.getDeclaredField("mListeners").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        assertFalse((listenersField.get(prefs) as Map<Any, Any>).containsKey(listener))

        fragment.onDestroyView()
        assertNull(Reflect.getField<Any?>(previewPref, "boundPreviewRef"))
        assertNull(previewPref.onTryRealKeyboard)
    }
}
