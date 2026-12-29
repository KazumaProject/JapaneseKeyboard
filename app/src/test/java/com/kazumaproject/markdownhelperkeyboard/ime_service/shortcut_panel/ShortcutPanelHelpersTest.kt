package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.user_template.database.UserTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.ref.WeakReference
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShortcutPanelHelpersTest {

    @Test
    fun templateGroupingNormalizesKanaDakutenAndKeepsPinnedFirst() {
        val templates = listOf(
            UserTemplate(id = 1, word = "ありがとうございます", reading = "ありがとう", posIndex = 0, posScore = 0),
            UserTemplate(id = 2, word = "がんばります", reading = "がんばる", posIndex = 0, posScore = 0),
            UserTemplate(id = 3, word = "ペン", reading = "ペン", posIndex = 0, posScore = 0),
            UserTemplate(id = 4, word = "Thanks!", reading = "thanks", posIndex = 0, posScore = 0),
            UserTemplate(id = 5, word = "了解です", reading = "りょうかい", posIndex = 0, posScore = 0),
        )
        assertEquals(TemplateGroupKey.A, ShortcutTemplateGrouping.classifyReading("ありがとう"))
        assertEquals(TemplateGroupKey.KA, ShortcutTemplateGrouping.classifyReading("がんばる"))
        assertEquals(TemplateGroupKey.HA, ShortcutTemplateGrouping.classifyReading("ペン"))
        assertEquals(TemplateGroupKey.OTHER, ShortcutTemplateGrouping.classifyReading("thanks"))

        val entries = ShortcutTemplateGrouping.buildEntries(templates, pinnedIds = setOf("5", "2"))
        assertEquals(listOf(2, 5, 1, 3, 4), entries.map { it.template.id })

        val groups = ShortcutTemplateGrouping.availableGroups(entries)
        assertEquals(
            listOf(
                TemplateGroupKey.ALL,
                TemplateGroupKey.PINNED,
                TemplateGroupKey.A,
                TemplateGroupKey.KA,
                TemplateGroupKey.HA,
                TemplateGroupKey.RA,
                TemplateGroupKey.OTHER,
            ),
            groups,
        )
        assertEquals(listOf(2, 5), ShortcutTemplateGrouping.filter(entries, TemplateGroupKey.PINNED).map { it.template.id })
        assertEquals(listOf(2), ShortcutTemplateGrouping.filter(entries, TemplateGroupKey.KA).map { it.template.id })
    }

    @Test
    fun macroClassifierSeparatesDirectContextAndInvalidSyntax() {
        val direct = ShortcutMacroClassifier.classify(1L, "Stamp", "s", "{date:yyyy/MM/dd} {time:HH:mm}")
        assertTrue(direct.isValidSyntax)
        assertFalse(direct.requiresContext)
        assertEquals(listOf(MacroTokenBadge.DATE, MacroTokenBadge.TIME), direct.badges)

        val clip = ShortcutMacroClassifier.classify(2L, "Paste", "p", "「{clipboard}」{newline}{cursor}")
        assertTrue(clip.isValidSyntax)
        assertTrue(clip.requiresContext)
        assertTrue(clip.requiresClipboard)
        assertFalse(clip.requiresSelection)

        val sel = ShortcutMacroClassifier.classify(3L, "Quote", "q", "> {selection}")
        assertTrue(sel.requiresSelection)
        assertTrue(sel.requiresContext)

        val invalid = ShortcutMacroClassifier.classify(4L, "Broken", null, "{unknown_token}")
        assertFalse(invalid.isValidSyntax)
        assertFalse(invalid.requiresContext)

        val all = listOf(direct, clip, sel, invalid)
        assertEquals(listOf(1L, 4L), ShortcutMacroClassifier.filter(all, MacroFilterKey.DIRECT).map { it.id })
        assertEquals(listOf(2L, 3L), ShortcutMacroClassifier.filter(all, MacroFilterKey.CONTEXT_REQUIRED).map { it.id })
    }

    @Test
    fun calendarGridHandlesLeapYearsThirtyFiveVsFortyTwoCellsAndMonthShift() {
        // Feb 2024 starts Thursday (4 leading days) + 29 days = 33 <= 35
        val feb2024 = GregorianCalendar(Locale.ROOT).apply {
            clear()
            set(2024, Calendar.FEBRUARY, 29, 0, 0, 0)
        }
        val grid2024 = ShortcutDateCalendarModel.buildMonthGrid(2024, Calendar.FEBRUARY, feb2024, feb2024)
        assertEquals(35, grid2024.cells.size)
        assertEquals(29, grid2024.cells.count { it.isCurrentMonth })
        assertEquals(1, grid2024.cells.count { it.isSelected && it.dayOfMonth == 29 })
        assertEquals(Calendar.SUNDAY, grid2024.cells.first().dayOfWeek)

        // Aug 2026 starts Saturday (6 leading days) + 31 days = 37 -> 42 cells
        val aug2026 = GregorianCalendar(Locale.ROOT).apply {
            clear()
            set(2026, Calendar.AUGUST, 10, 0, 0, 0)
        }
        val gridAug2026 = ShortcutDateCalendarModel.buildMonthGrid(2026, Calendar.AUGUST, aug2026, aug2026)
        assertEquals(42, gridAug2026.cells.size)
        assertEquals(31, gridAug2026.cells.count { it.isCurrentMonth })

        assertEquals(2027 to Calendar.JANUARY, ShortcutDateCalendarModel.shiftMonth(2026, Calendar.DECEMBER, 1))
        assertEquals(2025 to Calendar.DECEMBER, ShortcutDateCalendarModel.shiftMonth(2026, Calendar.JANUARY, -1))

        val nextWeek = ShortcutDateCalendarModel.offsetDaysFrom(feb2024, 7)
        assertEquals(Calendar.MARCH, nextWeek.get(Calendar.MONTH))
        assertEquals(7, nextWeek.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun appPreferenceDefaultsEnableIntegratedPanelAndDisableAutoReturn() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppPreference.init(context)
        context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        assertTrue(AppPreference.shortcut_toolbar_integrated_panel_preference)
        assertFalse(AppPreference.shortcut_panel_auto_return_preference)
        assertEquals(24, AppPreference.calendar_date_format_config.items.size)
    }

    @Test
    fun panelReleaseAndDetachCancelTimersDismissPopupsAndClearReferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = FrameLayout(context)
        val panel = ShortcutIntegratedPanelView(context)
        host.addView(panel, FrameLayout.LayoutParams(1080, 768))

        val callbackOwner = Any()
        val ownerRef = WeakReference(callbackOwner)
        panel.setCallbacks(
            onTemplateSelected = { _ -> callbackOwner.hashCode() },
            onToggleTemplatePin = { _ -> callbackOwner.hashCode() },
            onOpenTemplateSettings = { callbackOwner.hashCode() },
            onMacroSelected = { _ -> callbackOwner.hashCode() },
            onOpenMacroSettings = { callbackOwner.hashCode() },
            onDateTextSelected = { _ -> callbackOwner.hashCode() },
            onOpenCalendarFormatSettings = { callbackOwner.hashCode() },
            onSwitchMode = { _ -> callbackOwner.hashCode() },
            onSwitchToClipboard = { callbackOwner.hashCode() },
            onReturnRequested = { callbackOwner.hashCode() },
            onBackspaceRequested = { callbackOwner.hashCode() },
        )
        panel.updateTemplates(
            listOf(UserTemplate(id = 1, word = "Hello", reading = "へろー", posIndex = 0, posScore = 0)),
            pinnedIds = emptySet(),
        )
        panel.setMode(ShortcutPanelMode.DATE_PICKER)
        panel.updateCalendarFormats(CalendarDateFormatConfig())
        panel.visibility = View.VISIBLE
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(768, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, 1080, 768)

        // Simulate active popup & repeating delete runnable
        val fakePopup = PopupWindow(View(context), 100, 100, false)
        ReflectionHelpers.setField(panel, "activeActionPopup", fakePopup)
        val clockRunnable = Runnable {}
        ReflectionHelpers.setField(panel, "clockRunnable", clockRunnable)
        val deleteRunnable = Runnable {}
        ReflectionHelpers.setField(panel, "deleteRepeatRunnable", deleteRunnable)
        val clockHandler = ReflectionHelpers.getField<Handler>(panel, "clockHandler")
        val deleteHandler = ReflectionHelpers.getField<Handler>(panel, "deleteHandler")
        clockHandler.postDelayed(clockRunnable, 10_000L)
        deleteHandler.postDelayed(deleteRunnable, 10_000L)

        // Release clears every callback, runnable, popup, chip, and adapter.
        panel.release()
        assertNull(ReflectionHelpers.getField<PopupWindow?>(panel, "activeActionPopup"))
        assertNull(ReflectionHelpers.getField<Runnable?>(panel, "clockRunnable"))
        assertNull(ReflectionHelpers.getField<Runnable?>(panel, "deleteRepeatRunnable"))
        assertNull(ReflectionHelpers.getField<RecyclerView>(panel, "templateRecycler").adapter)
        assertNull(ReflectionHelpers.getField<RecyclerView>(panel, "macroRecycler").adapter)
        assertNull(ReflectionHelpers.getField<RecyclerView>(panel, "calendarFormatRecycler").adapter)
        assertEquals(0, ReflectionHelpers.getField<LinearLayout>(panel, "headerChipContainer").childCount)
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onTemplateSelected"))
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onMacroSelected"))
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onDateTextSelected"))
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onSwitchToClipboard"))
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onReturnRequested"))
        assertNull(ReflectionHelpers.getField<Any?>(panel, "onBackspaceRequested"))
        assertFalse(clockHandler.hasCallbacks(clockRunnable))
        assertFalse(deleteHandler.hasCallbacks(deleteRunnable))
        assertNotNull(ownerRef.get()) // local var still in scope until cleared

        host.removeAllViews()
    }
}
