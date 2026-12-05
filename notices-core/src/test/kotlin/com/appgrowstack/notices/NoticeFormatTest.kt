package com.appgrowstack.notices

import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoticeFormatTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val now = 1_765_000_000_000L
    private val day = 86_400_000L

    @Test
    fun badgeCapsAtNinetyNine() {
        assertNull(NoticeFormat.badge(0))
        assertEquals("7", NoticeFormat.badge(7))
        assertEquals("99", NoticeFormat.badge(99))
        assertEquals("99+", NoticeFormat.badge(100))
    }

    @Test
    fun datesGoFromTimeToYesterdayToWeekdayToMonthDay() {
        assertTrue(NoticeFormat.date(now - 60_000, now, tokyo, Locale.JAPAN) is NoticeDateLabel.Time)
        assertEquals(NoticeDateLabel.Yesterday, NoticeFormat.date(now - day, now, tokyo, Locale.JAPAN))
        assertEquals(NoticeDateLabel.Weekday("火曜日"), NoticeFormat.date(now - 4 * day, now, tokyo, Locale.JAPAN))
        assertEquals(NoticeDateLabel.MonthDay("11/16(日)"), NoticeFormat.date(now - 20 * day, now, tokyo, Locale.JAPAN))
    }

    @Test
    fun excerptIsTheFirstPlainLine() {
        assertEquals("週の終わりに、まとめます。", NoticeFormat.excerpt("\n**週の終わり**に、まとめます。\n\n設定から見られます。"))
        assertEquals("設定から見る", NoticeFormat.excerpt("[設定](https://example.com)から見る"))
        assertEquals("", NoticeFormat.excerpt(""))
    }

    @Test
    fun cardStyleFollowsKindAndImage() {
        val image = NoticeImage("https://example.com/a.png", 4, 3)
        fun n(kind: NoticeKind, img: NoticeImage?) = Notice("x", kind, NoticeImportance.IMPORTANT, "t", "b", img, null, 0, 1)
        assertEquals(NoticeCardStyle.SHEET, NoticeCardStyle.of(n(NoticeKind.FEATURE, image)))
        assertEquals(NoticeCardStyle.MODAL, NoticeCardStyle.of(n(NoticeKind.FEATURE, null)))
        assertEquals(NoticeCardStyle.MODAL, NoticeCardStyle.of(n(NoticeKind.MAINTENANCE, image)))
    }
}
