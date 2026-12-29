package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class CalendarDayCell(
    val year: Int,
    val monthZeroBased: Int,
    val dayOfMonth: Int,
    val dayOfWeek: Int, // Calendar.SUNDAY..Calendar.SATURDAY
    val isCurrentMonth: Boolean,
    val isToday: Boolean,
    val isSelected: Boolean,
) {
    fun toCalendar(timeZone: TimeZone = TimeZone.getDefault()): Calendar =
        GregorianCalendar(timeZone, Locale.ROOT).apply {
            clear()
            set(year, monthZeroBased, dayOfMonth, 0, 0, 0)
        }
}

data class CalendarMonthGrid(
    val year: Int,
    val monthZeroBased: Int,
    val cells: List<CalendarDayCell>,
) {
    val monthOneBased: Int get() = monthZeroBased + 1
}

object ShortcutDateCalendarModel {
    fun buildMonthGrid(
        displayYear: Int,
        displayMonthZeroBased: Int,
        selectedDate: Calendar,
        todayDate: Calendar = Calendar.getInstance(),
    ): CalendarMonthGrid {
        val tz = selectedDate.timeZone
        val firstOfMonth = GregorianCalendar(tz, Locale.ROOT).apply {
            clear()
            set(displayYear, displayMonthZeroBased, 1, 0, 0, 0)
        }
        val leadingDays = firstOfMonth.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY
        val daysInMonth = firstOfMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
        val totalCells = if (leadingDays + daysInMonth <= 35) 35 else 42

        val cursor = firstOfMonth.clone() as GregorianCalendar
        cursor.add(Calendar.DAY_OF_MONTH, -leadingDays)

        val selY = selectedDate.get(Calendar.YEAR)
        val selM = selectedDate.get(Calendar.MONTH)
        val selD = selectedDate.get(Calendar.DAY_OF_MONTH)
        val todayY = todayDate.get(Calendar.YEAR)
        val todayM = todayDate.get(Calendar.MONTH)
        val todayD = todayDate.get(Calendar.DAY_OF_MONTH)

        val cells = ArrayList<CalendarDayCell>(totalCells)
        repeat(totalCells) {
            val y = cursor.get(Calendar.YEAR)
            val m = cursor.get(Calendar.MONTH)
            val d = cursor.get(Calendar.DAY_OF_MONTH)
            val dow = cursor.get(Calendar.DAY_OF_WEEK)
            cells += CalendarDayCell(
                year = y,
                monthZeroBased = m,
                dayOfMonth = d,
                dayOfWeek = dow,
                isCurrentMonth = y == displayYear && m == displayMonthZeroBased,
                isToday = y == todayY && m == todayM && d == todayD,
                isSelected = y == selY && m == selM && d == selD,
            )
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }
        return CalendarMonthGrid(displayYear, displayMonthZeroBased, cells)
    }

    fun shiftMonth(year: Int, monthZeroBased: Int, deltaMonths: Int): Pair<Int, Int> {
        val cal = GregorianCalendar(Locale.ROOT).apply {
            clear()
            set(year, monthZeroBased, 1, 0, 0, 0)
            add(Calendar.MONTH, deltaMonths)
        }
        return cal.get(Calendar.YEAR) to cal.get(Calendar.MONTH)
    }

    fun offsetDaysFrom(base: Calendar, deltaDays: Int): Calendar =
        (base.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, deltaDays)
        }
}
