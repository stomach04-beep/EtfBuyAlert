package com.example.etfbuyalert

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test
import com.example.etfbuyalert.ui.kit.Fmt

/** 年をまたいでも、近い日時は時刻まで出す（LESSON-426・2026-12-29） */
class FmtYearTimeTest {
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun `元日の朝に前の晩の記録の時刻が出る`() =
        assertEquals("12/31(木) 23:50", Fmt.dateTime(ms(2026, 12, 31, 23, 50), ms(2027, 1, 1, 8, 0)))

    @Test
    fun `年末に来年の予定の時刻が出る`() =
        assertEquals("1/4(月) 07:00", Fmt.dateTime(ms(2027, 1, 4, 7, 0), ms(2026, 12, 31, 23, 0)))

    @Test
    fun `今日と今年とずっと前は今までどおり`() {
        val now = ms(2026, 12, 29, 12, 0)
        assertEquals("07:12", Fmt.dateTime(ms(2026, 12, 29, 7, 12), now))
        assertEquals("1/2(金) 07:12", Fmt.dateTime(ms(2026, 1, 2, 7, 12), now))
        assertEquals("2025/3/4", Fmt.dateTime(ms(2025, 3, 4, 7, 12), now))
    }
}
