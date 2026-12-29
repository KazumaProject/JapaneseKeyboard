package com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class CalendarDateFormatItem(
    val id: String,
    val label: String,
    val pattern: String,
    val enabled: Boolean = true,
    val isCustom: Boolean = false,
)

enum class CalendarTokenCategory {
    DATE,
    ERA,
    TIME,
    TIMEZONE,
    UNIX,
    CALENDAR,
}

data class CalendarTokenChip(
    val token: String,
    val category: CalendarTokenCategory,
    val sampleHint: String,
)

sealed interface CalendarPatternValidation {
    data object Valid : CalendarPatternValidation
    data object Blank : CalendarPatternValidation
    data object UnclosedBrace : CalendarPatternValidation
    data object UnexpectedClosingBrace : CalendarPatternValidation
    data class UnknownToken(val token: String) : CalendarPatternValidation
}

data class CalendarDateFormatConfig(
    val items: List<CalendarDateFormatItem> = DEFAULT_ITEMS,
) {
    val enabledItems: List<CalendarDateFormatItem>
        get() = items.filter { it.enabled }

    fun normalized(): CalendarDateFormatConfig {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<CalendarDateFormatItem>()
        items.forEach { item ->
            if (item.id.isNotBlank() && item.pattern.isNotBlank() && seen.add(item.id)) {
                result += item
            }
        }
        DEFAULT_ITEMS.forEach { defaultItem ->
            if (seen.add(defaultItem.id)) {
                result += defaultItem
            }
        }
        return CalendarDateFormatConfig(result)
    }

    fun toJson(): String {
        val sb = StringBuilder()
        sb.append('[')
        items.forEachIndexed { index, item ->
            if (index > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":\"").append(jsonEscape(item.id)).append("\",")
            sb.append("\"label\":\"").append(jsonEscape(item.label)).append("\",")
            sb.append("\"pattern\":\"").append(jsonEscape(item.pattern)).append("\",")
            sb.append("\"enabled\":").append(if (item.enabled) "true" else "false").append(',')
            sb.append("\"isCustom\":").append(if (item.isCustom) "true" else "false")
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    companion object {
        val DEFAULT_ITEMS: List<CalendarDateFormatItem> = listOf(
            // Enabled by default (8)
            CalendarDateFormatItem("ymd_slash", "YYYY/MM/DD", "{yyyy}/{MM}/{dd}", enabled = true),
            CalendarDateFormatItem("ymd_iso", "ISO 日付", "{yyyy}-{MM}-{dd}", enabled = true),
            CalendarDateFormatItem("md_slash", "M/D", "{M}/{d}", enabled = true),
            CalendarDateFormatItem("md_jp_dow", "M月D日(曜)", "{M}月{d}日({E})", enabled = true),
            CalendarDateFormatItem("era_jp", "和暦", "{G}{ey}年{M}月{d}日", enabled = true),
            CalendarDateFormatItem("time_hm", "時刻 (HH:mm)", "{HH}:{mm}", enabled = true),
            CalendarDateFormatItem("time_hms_ms", "時刻 (ミリ秒)", "{HH}:{mm}:{ss}.{SSS}", enabled = true),
            CalendarDateFormatItem(
                "iso_full_ms",
                "ISO 日時 (ミリ秒・TZ)",
                "{yyyy}-{MM}-{dd}T{HH}:{mm}:{ss}.{SSS}{XXX}",
                enabled = true,
            ),
            // Disabled by default (16)
            CalendarDateFormatItem("ymd_jp_dow", "YYYY年M月D日(曜)", "{yyyy}年{M}月{d}日({E})", enabled = false),
            CalendarDateFormatItem("era_short", "和暦短縮", "{g}{ey0}/{MM}/{dd}", enabled = false),
            CalendarDateFormatItem("ymd_compact", "8桁日付", "{yyyy}{MM}{dd}", enabled = false),
            CalendarDateFormatItem("ymd_dot", "ドット区切り", "{yyyy}.{MM}.{dd}", enabled = false),
            CalendarDateFormatItem("time_hms", "時刻 (秒まで)", "{HH}:{mm}:{ss}", enabled = false),
            CalendarDateFormatItem("time_12h_jp", "午前/午後 時刻", "{a}{h}:{mm}", enabled = false),
            CalendarDateFormatItem("ymd_time_hm", "日時 (HH:mm)", "{yyyy}/{MM}/{dd} {HH}:{mm}", enabled = false),
            CalendarDateFormatItem("en_date", "英語表記", "{MMM} {d}, {yyyy} ({enE})", enabled = false),
            CalendarDateFormatItem("unix_sec", "UNIX 秒", "{unix}", enabled = false),
            CalendarDateFormatItem("unix_ms", "UNIX ミリ秒", "{unix_ms}", enabled = false),
            CalendarDateFormatItem("unit_year", "年のみ", "{yyyy}年", enabled = false),
            CalendarDateFormatItem("unit_month", "月のみ", "{M}月", enabled = false),
            CalendarDateFormatItem("unit_day", "日のみ", "{d}日", enabled = false),
            CalendarDateFormatItem("unit_weekday", "曜日のみ", "{EEE}", enabled = false),
            CalendarDateFormatItem("unit_ms", "ミリ秒のみ", "{SSS}", enabled = false),
            CalendarDateFormatItem("unit_quarter_week", "四半期・週", "Q{q} W{ww}", enabled = false),
        )

        private val DEFAULT_BY_ID: Map<String, CalendarDateFormatItem> =
            DEFAULT_ITEMS.associateBy { it.id }

        fun fromJson(raw: String?): CalendarDateFormatConfig {
            if (raw.isNullOrBlank()) return CalendarDateFormatConfig()
            val parsed = runCatching { parseJsonArray(raw) }.getOrNull()
                ?: return CalendarDateFormatConfig()
            if (parsed.isEmpty()) return CalendarDateFormatConfig()

            val items = mutableListOf<CalendarDateFormatItem>()
            val seen = mutableSetOf<String>()
            parsed.forEach { obj ->
                val id = obj["id"] as? String ?: return@forEach
                val pattern = obj["pattern"] as? String ?: return@forEach
                if (id.isBlank() || pattern.isBlank() || !seen.add(id)) return@forEach
                val builtIn = DEFAULT_BY_ID[id]
                val isCustom = (obj["isCustom"] as? Boolean) ?: (builtIn == null)
                val label = (obj["label"] as? String).orEmpty().ifBlank { builtIn?.label.orEmpty() }
                val enabled = (obj["enabled"] as? Boolean) ?: builtIn?.enabled ?: true
                items += CalendarDateFormatItem(
                    id = id,
                    label = label,
                    pattern = pattern,
                    enabled = enabled,
                    isCustom = isCustom,
                )
            }
            if (items.isEmpty()) return CalendarDateFormatConfig()
            return CalendarDateFormatConfig(items).normalized()
        }

        private fun jsonEscape(value: String): String = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) {
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }

        private fun parseJsonArray(json: String): List<Map<String, Any?>> {
            val parser = SimpleJsonParser(json)
            return parser.parseArray()
        }

        private class SimpleJsonParser(private val input: String) {
            private var pos = 0

            fun parseArray(): List<Map<String, Any?>> {
                skipWhitespace()
                expect('[')
                skipWhitespace()
                val result = mutableListOf<Map<String, Any?>>()
                if (peek() == ']') {
                    pos++
                    return result
                }
                while (pos < input.length) {
                    skipWhitespace()
                    result += parseObject()
                    skipWhitespace()
                    when (peek()) {
                        ',' -> pos++
                        ']' -> {
                            pos++
                            skipWhitespace()
                            if (pos != input.length) error("Trailing characters")
                            return result
                        }
                        else -> error("Expected ',' or ']' at $pos")
                    }
                }
                error("Unterminated array")
            }

            private fun parseObject(): Map<String, Any?> {
                expect('{')
                skipWhitespace()
                val map = linkedMapOf<String, Any?>()
                if (peek() == '}') {
                    pos++
                    return map
                }
                while (pos < input.length) {
                    skipWhitespace()
                    val key = parseString()
                    skipWhitespace()
                    expect(':')
                    skipWhitespace()
                    val value = parseValue()
                    map[key] = value
                    skipWhitespace()
                    when (peek()) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            return map
                        }
                        else -> error("Expected ',' or '}' at $pos")
                    }
                }
                error("Unterminated object")
            }

            private fun parseValue(): Any? = when (peek()) {
                '"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                else -> error("Unexpected value at $pos")
            }

            private fun parseString(): String {
                expect('"')
                val sb = StringBuilder()
                while (pos < input.length) {
                    val ch = input[pos++]
                    when (ch) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (pos >= input.length) error("Unterminated escape")
                            when (val esc = input[pos++]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (pos + 4 > input.length) error("Short unicode escape")
                                    val hex = input.substring(pos, pos + 4)
                                    sb.append(hex.toInt(16).toChar())
                                    pos += 4
                                }
                                else -> error("Invalid escape \\$esc")
                            }
                        }
                        else -> sb.append(ch)
                    }
                }
                error("Unterminated string")
            }

            private fun expect(expected: Char) {
                if (pos >= input.length || input[pos] != expected) {
                    error("Expected '$expected' at $pos")
                }
                pos++
            }

            private fun expectLiteral(literal: String) {
                if (!input.startsWith(literal, pos)) error("Expected '$literal' at $pos")
                pos += literal.length
            }

            private fun peek(): Char = if (pos < input.length) input[pos] else '\u0000'

            private fun skipWhitespace() {
                while (pos < input.length && input[pos].isWhitespace()) pos++
            }
        }
    }
}

object CalendarDateFormatter {
    private val JP_WEEKDAYS_SHORT = arrayOf("", "日", "月", "火", "水", "木", "金", "土")
    private val JP_WEEKDAYS_MED = arrayOf("", "日曜", "月曜", "火曜", "水曜", "木曜", "金曜", "土曜")
    private val JP_WEEKDAYS_LONG = arrayOf("", "日曜日", "月曜日", "火曜日", "水曜日", "木曜日", "金曜日", "土曜日")
    private val EN_WEEKDAYS_SHORT = arrayOf("", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    private val EN_WEEKDAYS_LONG = arrayOf("", "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private val EN_MONTHS_SHORT = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    )
    private val EN_MONTHS_LONG = arrayOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    private val LIVE_CLOCK_TOKENS = setOf(
        "HH", "H", "hh", "h", "a", "A", "mm", "m", "ss", "s", "SSS", "SS", "S",
        "XXX", "Z", "z", "unix", "unix_ms",
    )

    val SUPPORTED_TOKENS: Set<String> = setOf(
        "yyyy", "yy",
        "G", "g", "ey", "eyg", "ey0",
        "MM", "M", "MMM", "MMMM",
        "dd", "d",
        "E", "EE", "EEE", "enE", "enEEE",
        "Q", "q", "ww", "w", "DDD", "D",
        "HH", "H", "hh", "h", "a", "A",
        "mm", "m", "ss", "s", "SSS", "SS", "S",
        "XXX", "Z", "z",
        "unix", "unix_ms",
    )

    val ALL_TOKEN_CHIPS: List<CalendarTokenChip> = listOf(
        // Date
        CalendarTokenChip("{yyyy}", CalendarTokenCategory.DATE, "2026"),
        CalendarTokenChip("{yy}", CalendarTokenCategory.DATE, "26"),
        CalendarTokenChip("{MM}", CalendarTokenCategory.DATE, "01"),
        CalendarTokenChip("{M}", CalendarTokenCategory.DATE, "1"),
        CalendarTokenChip("{MMM}", CalendarTokenCategory.DATE, "Jan"),
        CalendarTokenChip("{MMMM}", CalendarTokenCategory.DATE, "January"),
        CalendarTokenChip("{dd}", CalendarTokenCategory.DATE, "05"),
        CalendarTokenChip("{d}", CalendarTokenCategory.DATE, "5"),
        CalendarTokenChip("{E}", CalendarTokenCategory.DATE, "月"),
        CalendarTokenChip("{EE}", CalendarTokenCategory.DATE, "月曜"),
        CalendarTokenChip("{EEE}", CalendarTokenCategory.DATE, "月曜日"),
        CalendarTokenChip("{enE}", CalendarTokenCategory.DATE, "Mon"),
        CalendarTokenChip("{enEEE}", CalendarTokenCategory.DATE, "Monday"),
        // Japanese Era
        CalendarTokenChip("{G}", CalendarTokenCategory.ERA, "令和"),
        CalendarTokenChip("{g}", CalendarTokenCategory.ERA, "R"),
        CalendarTokenChip("{ey}", CalendarTokenCategory.ERA, "8"),
        CalendarTokenChip("{eyg}", CalendarTokenCategory.ERA, "元/8"),
        CalendarTokenChip("{ey0}", CalendarTokenCategory.ERA, "08"),
        // Time
        CalendarTokenChip("{HH}", CalendarTokenCategory.TIME, "09"),
        CalendarTokenChip("{H}", CalendarTokenCategory.TIME, "9"),
        CalendarTokenChip("{hh}", CalendarTokenCategory.TIME, "09"),
        CalendarTokenChip("{h}", CalendarTokenCategory.TIME, "9"),
        CalendarTokenChip("{a}", CalendarTokenCategory.TIME, "午前"),
        CalendarTokenChip("{A}", CalendarTokenCategory.TIME, "AM"),
        CalendarTokenChip("{mm}", CalendarTokenCategory.TIME, "05"),
        CalendarTokenChip("{m}", CalendarTokenCategory.TIME, "5"),
        CalendarTokenChip("{ss}", CalendarTokenCategory.TIME, "07"),
        CalendarTokenChip("{s}", CalendarTokenCategory.TIME, "7"),
        CalendarTokenChip("{SSS}", CalendarTokenCategory.TIME, "123"),
        CalendarTokenChip("{SS}", CalendarTokenCategory.TIME, "12"),
        CalendarTokenChip("{S}", CalendarTokenCategory.TIME, "1"),
        // Timezone
        CalendarTokenChip("{XXX}", CalendarTokenCategory.TIMEZONE, "+09:00"),
        CalendarTokenChip("{Z}", CalendarTokenCategory.TIMEZONE, "+0900"),
        CalendarTokenChip("{z}", CalendarTokenCategory.TIMEZONE, "JST"),
        // UNIX
        CalendarTokenChip("{unix}", CalendarTokenCategory.UNIX, "秒"),
        CalendarTokenChip("{unix_ms}", CalendarTokenCategory.UNIX, "ミリ秒"),
        // Calendar
        CalendarTokenChip("{Q}", CalendarTokenCategory.CALENDAR, "01"),
        CalendarTokenChip("{q}", CalendarTokenCategory.CALENDAR, "1"),
        CalendarTokenChip("{ww}", CalendarTokenCategory.CALENDAR, "01"),
        CalendarTokenChip("{w}", CalendarTokenCategory.CALENDAR, "1"),
        CalendarTokenChip("{DDD}", CalendarTokenCategory.CALENDAR, "005"),
        CalendarTokenChip("{D}", CalendarTokenCategory.CALENDAR, "5"),
    )

    private data class EraSpec(
        val startYear: Int,
        val startMonth: Int, // 1-based
        val startDay: Int,
        val nameJa: String,
        val shortCode: String,
    )

    private val ERAS = listOf(
        EraSpec(2019, 5, 1, "令和", "R"),
        EraSpec(1989, 1, 8, "平成", "H"),
        EraSpec(1926, 12, 25, "昭和", "S"),
        EraSpec(1912, 7, 30, "大正", "T"),
        EraSpec(1868, 1, 25, "明治", "M"),
    )

    fun usesLiveClock(pattern: String): Boolean {
        var i = 0
        while (i < pattern.length) {
            when {
                pattern.startsWith("{{", i) || pattern.startsWith("}}", i) -> i += 2
                pattern[i] == '{' -> {
                    val close = pattern.indexOf('}', i + 1)
                    if (close < 0) return false
                    val token = pattern.substring(i + 1, close)
                    if (token in LIVE_CLOCK_TOKENS) return true
                    i = close + 1
                }
                else -> i++
            }
        }
        return false
    }

    fun validatePattern(pattern: String): CalendarPatternValidation {
        if (pattern.isBlank()) return CalendarPatternValidation.Blank
        var i = 0
        while (i < pattern.length) {
            when {
                pattern.startsWith("{{", i) || pattern.startsWith("}}", i) -> i += 2
                pattern[i] == '}' -> return CalendarPatternValidation.UnexpectedClosingBrace
                pattern[i] == '{' -> {
                    val close = pattern.indexOf('}', i + 1)
                    if (close < 0) return CalendarPatternValidation.UnclosedBrace
                    val token = pattern.substring(i + 1, close)
                    if (token !in SUPPORTED_TOKENS) {
                        return CalendarPatternValidation.UnknownToken(token)
                    }
                    i = close + 1
                }
                else -> i++
            }
        }
        return CalendarPatternValidation.Valid
    }

    fun format(
        pattern: String,
        selectedDate: Calendar,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val tz: TimeZone = selectedDate.timeZone
        val nowCal = GregorianCalendar(tz, Locale.ROOT).apply { timeInMillis = nowMillis }
        val selYear = selectedDate.get(Calendar.YEAR)
        val selMonth = selectedDate.get(Calendar.MONTH)
        val selDay = selectedDate.get(Calendar.DAY_OF_MONTH)
        val isToday = selYear == nowCal.get(Calendar.YEAR) &&
            selMonth == nowCal.get(Calendar.MONTH) &&
            selDay == nowCal.get(Calendar.DAY_OF_MONTH)

        val merged = GregorianCalendar(tz, Locale.ROOT).apply {
            clear()
            set(
                selYear,
                selMonth,
                selDay,
                nowCal.get(Calendar.HOUR_OF_DAY),
                nowCal.get(Calendar.MINUTE),
                nowCal.get(Calendar.SECOND),
            )
            set(Calendar.MILLISECOND, nowCal.get(Calendar.MILLISECOND))
        }
        val effectiveMillis = if (isToday) nowMillis else merged.timeInMillis

        val year = merged.get(Calendar.YEAR)
        val monthZeroBased = merged.get(Calendar.MONTH)
        val month = monthZeroBased + 1
        val day = merged.get(Calendar.DAY_OF_MONTH)
        val dow = merged.get(Calendar.DAY_OF_WEEK)
        val quarter = (monthZeroBased / 3) + 1
        val dayOfYear = merged.get(Calendar.DAY_OF_YEAR)
        val hour24 = merged.get(Calendar.HOUR_OF_DAY)
        val hour12Raw = merged.get(Calendar.HOUR)
        val hour12 = if (hour12Raw == 0) 12 else hour12Raw
        val isPm = merged.get(Calendar.AM_PM) == Calendar.PM
        val minute = merged.get(Calendar.MINUTE)
        val second = merged.get(Calendar.SECOND)
        val millis = merged.get(Calendar.MILLISECOND)

        val isoWeekCal = GregorianCalendar(tz, Locale.ROOT).apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
            timeInMillis = merged.timeInMillis
        }
        val isoWeek = isoWeekCal.get(Calendar.WEEK_OF_YEAR)

        val offsetMillis = tz.getOffset(effectiveMillis)
        val (eraName, eraShort, eraYear) = resolveEra(year, month, day)

        val sb = StringBuilder(pattern.length + 16)
        var i = 0
        while (i < pattern.length) {
            when {
                pattern.startsWith("{{", i) -> {
                    sb.append('{')
                    i += 2
                }
                pattern.startsWith("}}", i) -> {
                    sb.append('}')
                    i += 2
                }
                pattern[i] == '{' -> {
                    val close = pattern.indexOf('}', i + 1)
                    if (close < 0) {
                        sb.append(pattern.substring(i))
                        break
                    }
                    val token = pattern.substring(i + 1, close)
                    val resolved = when (token) {
                        "yyyy" -> year.toString().padStart(4, '0')
                        "yy" -> (year % 100).let { if (it < 0) it + 100 else it }.toString().padStart(2, '0')
                        "G" -> eraName
                        "g" -> eraShort
                        "ey" -> eraYear.toString()
                        "eyg" -> if (eraYear == 1 && eraName != "西暦") "元" else eraYear.toString()
                        "ey0" -> eraYear.toString().padStart(2, '0')
                        "MM" -> month.toString().padStart(2, '0')
                        "M" -> month.toString()
                        "MMM" -> EN_MONTHS_SHORT[monthZeroBased]
                        "MMMM" -> EN_MONTHS_LONG[monthZeroBased]
                        "dd" -> day.toString().padStart(2, '0')
                        "d" -> day.toString()
                        "E" -> JP_WEEKDAYS_SHORT[dow]
                        "EE" -> JP_WEEKDAYS_MED[dow]
                        "EEE" -> JP_WEEKDAYS_LONG[dow]
                        "enE" -> EN_WEEKDAYS_SHORT[dow]
                        "enEEE" -> EN_WEEKDAYS_LONG[dow]
                        "Q" -> quarter.toString().padStart(2, '0')
                        "q" -> quarter.toString()
                        "ww" -> isoWeek.toString().padStart(2, '0')
                        "w" -> isoWeek.toString()
                        "DDD" -> dayOfYear.toString().padStart(3, '0')
                        "D" -> dayOfYear.toString()
                        "HH" -> hour24.toString().padStart(2, '0')
                        "H" -> hour24.toString()
                        "hh" -> hour12.toString().padStart(2, '0')
                        "h" -> hour12.toString()
                        "a" -> if (isPm) "午後" else "午前"
                        "A" -> if (isPm) "PM" else "AM"
                        "mm" -> minute.toString().padStart(2, '0')
                        "m" -> minute.toString()
                        "ss" -> second.toString().padStart(2, '0')
                        "s" -> second.toString()
                        "SSS" -> millis.toString().padStart(3, '0')
                        "SS" -> (millis / 10).toString().padStart(2, '0')
                        "S" -> (millis / 100).toString()
                        "XXX" -> formatOffsetIso(offsetMillis)
                        "Z" -> formatOffsetCompact(offsetMillis)
                        "z" -> tz.getDisplayName(tz.inDaylightTime(merged.time), TimeZone.SHORT, Locale.US)
                        "unix" -> (effectiveMillis / 1000L).toString()
                        "unix_ms" -> effectiveMillis.toString()
                        else -> pattern.substring(i, close + 1)
                    }
                    sb.append(resolved)
                    i = close + 1
                }
                else -> {
                    sb.append(pattern[i])
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun resolveEra(year: Int, month: Int, day: Int): Triple<String, String, Int> {
        val ymd = year * 10000 + month * 100 + day
        for (era in ERAS) {
            val eraYmd = era.startYear * 10000 + era.startMonth * 100 + era.startDay
            if (ymd >= eraYmd) {
                return Triple(era.nameJa, era.shortCode, year - era.startYear + 1)
            }
        }
        return Triple("西暦", "AD", year)
    }

    private fun formatOffsetIso(offsetMillis: Int): String {
        if (offsetMillis == 0) return "Z"
        val sign = if (offsetMillis >= 0) '+' else '-'
        val totalMinutes = kotlin.math.abs(offsetMillis) / 60_000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return "${sign}${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
    }

    private fun formatOffsetCompact(offsetMillis: Int): String {
        val sign = if (offsetMillis >= 0) '+' else '-'
        val totalMinutes = kotlin.math.abs(offsetMillis) / 60_000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return "${sign}${hours.toString().padStart(2, '0')}${minutes.toString().padStart(2, '0')}"
    }
}
