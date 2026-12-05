package com.appgrowstack.notices

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

public enum class NoticeCardStyle {
    SHEET, MODAL;

    public companion object {
        public fun of(notice: Notice): NoticeCardStyle =
            if (notice.kind == NoticeKind.MAINTENANCE || notice.image == null) MODAL else SHEET
    }
}

public sealed interface NoticeDateLabel {
    public data class Time(val text: String) : NoticeDateLabel
    public data object Yesterday : NoticeDateLabel
    public data class Weekday(val text: String) : NoticeDateLabel
    public data class MonthDay(val text: String) : NoticeDateLabel
}

public object NoticeFormat {
    public fun badge(count: Int): String? = when {
        count <= 0 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }

    public fun excerpt(body: String): String {
        val line = body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        return line
            .replace(Regex("""\[([^\]]*)\]\([^)]*\)"""), "$1")
            .replace(Regex("""[*_`~]+"""), "")
            .replace(Regex("""^([-+]|\d+\.)\s+"""), "")
            .trim()
    }

    public fun date(publishedAt: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): NoticeDateLabel {
        val date = Instant.ofEpochMilli(publishedAt).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone)
        val days = ChronoUnit.DAYS.between(date.toLocalDate(), today.toLocalDate())
        return when {
            days <= 0L -> NoticeDateLabel.Time(date.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)))
            days == 1L -> NoticeDateLabel.Yesterday
            days < 7L -> NoticeDateLabel.Weekday(date.dayOfWeek.getDisplayName(TextStyle.FULL, locale))
            else -> NoticeDateLabel.MonthDay("${date.monthValue}/${date.dayOfMonth}(${date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)})")
        }
    }
}
