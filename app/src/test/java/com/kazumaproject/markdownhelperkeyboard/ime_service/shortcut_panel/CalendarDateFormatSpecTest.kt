package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

class CalendarDateFormatSpecTest {

    private fun cal(
        year: Int,
        monthOneBased: Int,
        day: Int,
        hour: Int = 9,
        minute: Int = 5,
        second: Int = 7,
        millis: Int = 123,
        tzId: String = "Asia/Tokyo",
    ): GregorianCalendar = GregorianCalendar(TimeZone.getTimeZone(tzId), Locale.ROOT).apply {
        clear()
        set(year, monthOneBased - 1, day, hour, minute, second)
        set(Calendar.MILLISECOND, millis)
    }

    @Test
    fun formatsAllDateEraTimeTimezoneUnixAndCalendarTokens() {
        val sample = cal(2026, 1, 5, hour = 14, minute = 5, second = 7, millis = 45, tzId = "Asia/Tokyo")
        val now = sample.timeInMillis

        assertEquals("2026", CalendarDateFormatter.format("{yyyy}", sample, now))
        assertEquals("26", CalendarDateFormatter.format("{yy}", sample, now))
        assertEquals("令和", CalendarDateFormatter.format("{G}", sample, now))
        assertEquals("R", CalendarDateFormatter.format("{g}", sample, now))
        assertEquals("8", CalendarDateFormatter.format("{ey}", sample, now))
        assertEquals("8", CalendarDateFormatter.format("{eyg}", sample, now))
        assertEquals("08", CalendarDateFormatter.format("{ey0}", sample, now))
        assertEquals("01", CalendarDateFormatter.format("{MM}", sample, now))
        assertEquals("1", CalendarDateFormatter.format("{M}", sample, now))
        assertEquals("Jan", CalendarDateFormatter.format("{MMM}", sample, now))
        assertEquals("January", CalendarDateFormatter.format("{MMMM}", sample, now))
        assertEquals("05", CalendarDateFormatter.format("{dd}", sample, now))
        assertEquals("5", CalendarDateFormatter.format("{d}", sample, now))
        assertEquals("月", CalendarDateFormatter.format("{E}", sample, now))
        assertEquals("月曜", CalendarDateFormatter.format("{EE}", sample, now))
        assertEquals("月曜日", CalendarDateFormatter.format("{EEE}", sample, now))
        assertEquals("Mon", CalendarDateFormatter.format("{enE}", sample, now))
        assertEquals("Monday", CalendarDateFormatter.format("{enEEE}", sample, now))
        assertEquals("01", CalendarDateFormatter.format("{Q}", sample, now))
        assertEquals("1", CalendarDateFormatter.format("{q}", sample, now))
        assertEquals("02", CalendarDateFormatter.format("{ww}", sample, now))
        assertEquals("2", CalendarDateFormatter.format("{w}", sample, now))
        assertEquals("005", CalendarDateFormatter.format("{DDD}", sample, now))
        assertEquals("5", CalendarDateFormatter.format("{D}", sample, now))
        assertEquals("14", CalendarDateFormatter.format("{HH}", sample, now))
        assertEquals("14", CalendarDateFormatter.format("{H}", sample, now))
        assertEquals("02", CalendarDateFormatter.format("{hh}", sample, now))
        assertEquals("2", CalendarDateFormatter.format("{h}", sample, now))
        assertEquals("午後", CalendarDateFormatter.format("{a}", sample, now))
        assertEquals("PM", CalendarDateFormatter.format("{A}", sample, now))
        assertEquals("05", CalendarDateFormatter.format("{mm}", sample, now))
        assertEquals("5", CalendarDateFormatter.format("{m}", sample, now))
        assertEquals("07", CalendarDateFormatter.format("{ss}", sample, now))
        assertEquals("7", CalendarDateFormatter.format("{s}", sample, now))
        assertEquals("045", CalendarDateFormatter.format("{SSS}", sample, now))
        assertEquals("04", CalendarDateFormatter.format("{SS}", sample, now))
        assertEquals("0", CalendarDateFormatter.format("{S}", sample, now))
        assertEquals("+09:00", CalendarDateFormatter.format("{XXX}", sample, now))
        assertEquals("+0900", CalendarDateFormatter.format("{Z}", sample, now))
        assertEquals("JST", CalendarDateFormatter.format("{z}", sample, now))
        assertEquals((now / 1000L).toString(), CalendarDateFormatter.format("{unix}", sample, now))
        assertEquals(now.toString(), CalendarDateFormatter.format("{unix_ms}", sample, now))
    }

    @Test
    fun utcTimezoneUsesZForIsoOffsetAndRespectsEscapedBraces() {
        val utc = cal(2024, 2, 29, hour = 0, minute = 0, second = 0, millis = 999, tzId = "UTC")
        assertEquals(
            "2024-02-29T00:00:00.999Z",
            CalendarDateFormatter.format("{yyyy}-{MM}-{dd}T{HH}:{mm}:{ss}.{SSS}{XXX}", utc, utc.timeInMillis),
        )
        assertEquals(
            "{2024}/02/29",
            CalendarDateFormatter.format("{{{yyyy}}}/{MM}/{dd}", utc, utc.timeInMillis),
        )
        assertEquals("12", CalendarDateFormatter.format("{hh}", utc, utc.timeInMillis))
        assertEquals("午前", CalendarDateFormatter.format("{a}", utc, utc.timeInMillis))
    }

    @Test
    fun japaneseEraBoundariesAreExact() {
        val lastHeisei = cal(2019, 4, 30)
        assertEquals("平成31年4月30日", CalendarDateFormatter.format("{G}{eyg}年{M}月{d}日", lastHeisei, lastHeisei.timeInMillis))

        val firstReiwa = cal(2019, 5, 1)
        assertEquals("令和元年5月1日", CalendarDateFormatter.format("{G}{eyg}年{M}月{d}日", firstReiwa, firstReiwa.timeInMillis))
        assertEquals("R01", CalendarDateFormatter.format("{g}{ey0}", firstReiwa, firstReiwa.timeInMillis))

        val lastShowa = cal(1989, 1, 7)
        assertEquals("昭和64", CalendarDateFormatter.format("{G}{ey}", lastShowa, lastShowa.timeInMillis))
        val firstHeisei = cal(1989, 1, 8)
        assertEquals("平成元", CalendarDateFormatter.format("{G}{eyg}", firstHeisei, firstHeisei.timeInMillis))

        val firstShowa = cal(1926, 12, 25)
        assertEquals("昭和元", CalendarDateFormatter.format("{G}{eyg}", firstShowa, firstShowa.timeInMillis))

        val firstTaisho = cal(1912, 7, 30)
        assertEquals("大正元", CalendarDateFormatter.format("{G}{eyg}", firstTaisho, firstTaisho.timeInMillis))

        val firstMeiji = cal(1868, 1, 25)
        assertEquals("明治元", CalendarDateFormatter.format("{G}{eyg}", firstMeiji, firstMeiji.timeInMillis))
    }

    @Test
    fun selectedDateCombinesWithLiveClockTime() {
        val selected = cal(2026, 12, 31, hour = 0, minute = 0, second = 0, millis = 0, tzId = "Asia/Tokyo")
        val now = cal(2026, 12, 29, hour = 21, minute = 34, second = 56, millis = 789, tzId = "Asia/Tokyo")
        assertEquals(
            "2026-12-31 21:34:56.789",
            CalendarDateFormatter.format("{yyyy}-{MM}-{dd} {HH}:{mm}:{ss}.{SSS}", selected, now.timeInMillis),
        )
        assertEquals(
            cal(2026, 12, 31, hour = 21, minute = 34, second = 56, millis = 789, tzId = "Asia/Tokyo").timeInMillis.toString(),
            CalendarDateFormatter.format("{unix_ms}", selected, now.timeInMillis),
        )
    }

    @Test
    fun usesLiveClockAndValidationBehaveCorrectly() {
        assertFalse(CalendarDateFormatter.usesLiveClock("{yyyy}/{MM}/{dd}"))
        assertTrue(CalendarDateFormatter.usesLiveClock("{HH}:{mm}:{ss}.{SSS}"))
        assertTrue(CalendarDateFormatter.usesLiveClock("{unix}"))
        assertTrue(CalendarDateFormatter.usesLiveClock("{XXX}"))

        assertEquals(CalendarPatternValidation.Valid, CalendarDateFormatter.validatePattern("[{HH}:{mm}:{ss}.{SSS}]"))
        assertEquals(CalendarPatternValidation.Valid, CalendarDateFormatter.validatePattern("{{literal}} {yyyy}"))
        assertEquals(CalendarPatternValidation.Blank, CalendarDateFormatter.validatePattern("   "))
        assertEquals(CalendarPatternValidation.UnclosedBrace, CalendarDateFormatter.validatePattern("{yyyy"))
        assertEquals(CalendarPatternValidation.UnexpectedClosingBrace, CalendarDateFormatter.validatePattern("yyyy}"))
        assertEquals(CalendarPatternValidation.UnknownToken("foo"), CalendarDateFormatter.validatePattern("{foo}"))
    }

    @Test
    fun jsonRoundTripPreservesOrderCustomAndMergesMissingDefaults() {
        val defaultConfig = CalendarDateFormatConfig()
        assertEquals(24, defaultConfig.items.size)
        assertEquals(8, defaultConfig.enabledItems.size)

        val custom = CalendarDateFormatItem(
            id = "custom_1",
            label = "ログ \"時刻\"",
            pattern = "[{yyyy}-{MM}-{dd} {HH}:{mm}:{ss}.{SSS}]",
            enabled = true,
            isCustom = true,
        )
        val reordered = CalendarDateFormatConfig(listOf(custom, defaultConfig.items[1].copy(enabled = false)))
        val restored = CalendarDateFormatConfig.fromJson(reordered.toJson())

        assertEquals("custom_1", restored.items[0].id)
        assertEquals("ログ \"時刻\"", restored.items[0].label)
        assertTrue(restored.items[0].isCustom)
        assertTrue(restored.items[0].enabled)
        assertEquals(defaultConfig.items[1].id, restored.items[1].id)
        assertFalse(restored.items[1].enabled)
        // Missing built-in presets are appended back so upgrades never lose presets.
        assertEquals(25, restored.items.size)

        // Corrupted JSON falls back cleanly to defaults.
        assertEquals(defaultConfig.items, CalendarDateFormatConfig.fromJson("{not json").items)
        assertEquals(defaultConfig.items, CalendarDateFormatConfig.fromJson("").items)
        assertEquals(defaultConfig.items, CalendarDateFormatConfig.fromJson(null).items)
    }
}
