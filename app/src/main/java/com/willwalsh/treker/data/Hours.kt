package com.willwalsh.treker.data

import com.willwalsh.treker.I18n
import com.willwalsh.treker.tr
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

/**
 * Opening hours, in OpenStreetMap's opening_hours form, read the same way as the map builder
 * (tools/opening_hours.py): 24/7; rules separated by ";" or by "," before new days; days like Mo-Fr or
 * Sa,Su; times like 08:00-17:00, several separated by ",", past midnight like 22:00-02:00; "off".
 * Public holiday rules are skipped. Anything else isn't read, so nothing is ever said for certain that
 * might be wrong.
 */
object Hours {
    private val DAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
    private const val DAY = "(?:Mo|Tu|We|Th|Fr|Sa|Su|PH|SH)"
    private val DAYS_RE = Regex("^($DAY(?:\\s*-\\s*$DAY)?(?:\\s*,\\s*$DAY(?:\\s*-\\s*$DAY)?)*)(?:\\s+|$|(?=\\d))(.*)$")
    private val TIME_RE = Regex("^(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})$")
    private val SPLIT_RE = Regex("(?:(?<=\\d)|(?<=off)|(?<=closed)),\\s*(?=$DAY\\b)")
    /** Exceptions on dates or weeks of the month, like "Jan 1 off" or "We[3] off": skipped, like holidays. */
    private val EXCEPTION_RE = Regex("^(?:(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\b[^;]*|(?:Mo|Tu|We|Th|Fr|Sa|Su)\\[[\\d,\\-]+\\])\\s+(?:off|closed)$", RegexOption.IGNORE_CASE)

    /** One week: for each day from Monday, the open times as minutes from midnight (end past 1440 runs into the next day). */
    class Week(val days: List<List<IntRange>>) {
        val alwaysOpen get() = days.all { d -> d.any { it.first <= 0 && it.last >= 1440 } }
    }

    private fun days(spec: String): Pair<List<Int>, Boolean>? {
        val out = ArrayList<Int>(); var holiday = false
        for (part in spec.replace(" ", "").split(",")) {
            if ("-" in part) {
                val (a, b) = part.split("-")
                val i = DAYS.indexOf(a); val j = DAYS.indexOf(b)
                if (i < 0 || j < 0) return null
                var k = i
                while (true) { out.add(k); if (k == j) break; k = (k + 1) % 7 }
            } else if (part in DAYS) out.add(DAYS.indexOf(part)) else holiday = true
        }
        return out to holiday
    }

    private fun times(spec: String): List<IntRange>? {
        val s = spec.trim().lowercase()
        if (s == "off" || s == "closed") return emptyList()
        if (s == "" || s == "open") return listOf(0..1440)
        val out = ArrayList<IntRange>()
        for (t in s.split(",")) {
            val m = TIME_RE.matchEntire(t.trim()) ?: return null
            val (h1, m1, h2, m2) = m.destructured.toList().map { it.toInt() }
            if (h1 > 24 || h2 > 48 || m1 > 59 || m2 > 59) return null
            val start = h1 * 60 + m1
            var end = h2 * 60 + m2
            if (start >= 1440) return null
            if (end <= start) end += 1440
            if (end - start > 1440) return null
            out.add(start..end)
        }
        return out
    }

    fun parse(value: String?): Week? {
        if (value.isNullOrBlank()) return null
        val v = value.trim().replace('–', '-').replace('—', '-').replace('\u00a0', ' ').replace(Regex("\\s+"), " ")
        if (v == "24/7" || v == "Mo-Su 00:00-24:00" || v == "00:00-24:00") return Week(List(7) { listOf(0..1440) })
        if ("||" in v || '"' in v || '+' in v) return null
        val week = MutableList(7) { emptyList<IntRange>() }
        var seen = false
        val rules = v.split(";").flatMap { it.split(SPLIT_RE) }
        for (raw in rules) {
            val rule = raw.trim()
            if (rule.isEmpty()) continue
            if (EXCEPTION_RE.matches(rule)) continue
            val m = DAYS_RE.matchEntire(rule)
            val dayList: List<Int>; val rest: String
            if (m != null) {
                val (d, holiday) = days(m.groupValues[1]) ?: return null
                if (d.isEmpty()) { if (holiday) continue else return null }
                dayList = d; rest = m.groupValues[2]
            } else if (Regex("^\\d{1,2}:\\d{2}").containsMatchIn(rule) || rule.lowercase() in setOf("off", "closed")) {
                dayList = (0..6).toList(); rest = rule
            } else return null
            val t = times(rest) ?: return null
            for (d in dayList) week[d] = t
            seen = true
        }
        if (!seen || week.all { it.isEmpty() }) return null
        return Week(week)
    }

    /** Open times across two weeks from Monday, as minutes, joined where one runs straight into the next. */
    private fun spans(w: Week): List<IntRange> {
        val all = ArrayList<IntRange>()
        for (rep in 0..1) for ((d, list) in w.days.withIndex()) for (r in list) {
            val base = rep * 10080 + d * 1440
            all.add((base + r.first)..(base + r.last))
        }
        all.sortBy { it.first }
        val out = ArrayList<IntRange>()
        for (r in all) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last) out[out.size - 1] = last.first..maxOf(last.last, r.last) else out.add(r)
        }
        return out
    }

    fun timeWords(minutes: Int): String {
        val t = LocalTime.of((minutes / 60) % 24, minutes % 60)
        return if (I18n.lang == "en") {
            if (t.minute == 0) t.format(DateTimeFormatter.ofPattern("h a", I18n.locale)) else t.format(DateTimeFormatter.ofPattern("h:mm a", I18n.locale))
        } else t.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(I18n.locale))
    }

    private fun dayName(d: Int) = DayOfWeek.of(d % 7 + 1).getDisplayName(TextStyle.FULL, I18n.locale)

    /** Whether it's open now and until when, like "Open now, closes at 9 PM", or null when the hours aren't known. */
    fun status(value: String?, now: LocalDateTime = LocalDateTime.now()): String? {
        val w = parse(value) ?: return null
        if (w.alwaysOpen) return tr("Open 24 hours")
        val today = now.dayOfWeek.value - 1
        // Minutes from Monday of the first week; one week on too, for hours that began late Sunday.
        val m = today * 1440 + now.hour * 60 + now.minute + 10080
        val sp = spans(w)
        val open = sp.firstOrNull { m in it.first until it.last } ?: sp.firstOrNull { (m - 10080) in it.first until it.last }
        if (open != null) {
            val end = if (m in open.first until open.last) open.last else open.last + 10080
            val days = (end / 1440) - (m / 1440)
            val at = timeWords(end % 1440)
            return when {
                end - m > 6 * 1440 -> tr("Open 24 hours")
                days == 0 || end % 1440 == 0 && days == 1 -> tr("Open now, closes at %1\$s", at)
                days == 1 -> tr("Open now, closes tomorrow at %1\$s", at)
                else -> tr("Open now, closes %1\$s at %2\$s", dayName(end / 1440), at)
            }
        }
        val next = (sp.map { it.first } + sp.map { it.first + 10080 }).filter { it > m }.minOrNull() ?: return tr("Closed")
        val days = (next / 1440) - (m / 1440)
        val at = timeWords(next % 1440)
        return when (days) {
            0 -> tr("Closed, opens at %1\$s", at)
            1 -> tr("Closed, opens tomorrow at %1\$s", at)
            else -> tr("Closed, opens %1\$s at %2\$s", dayName(next / 1440), at)
        }
    }

    /** Every day's hours, one line each, like "Monday: 8 AM to 9 PM". */
    fun week(value: String?): List<String>? {
        val w = parse(value) ?: return null
        return w.days.mapIndexed { d, list ->
            val name = dayName(d)
            when {
                list.isEmpty() -> tr("%1\$s: closed", name)
                list.any { it.first <= 0 && it.last >= 1440 } -> tr("%1\$s: open 24 hours", name)
                else -> tr("%1\$s: %2\$s", name, list.joinToString(", ") { tr("%1\$s to %2\$s", timeWords(it.first), timeWords(it.last % 1440)) })
            }
        }
    }
}
