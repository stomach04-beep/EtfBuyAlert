package com.example.etfbuyalert

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import com.example.etfbuyalert.ui.kit.Fmt

/** 年をまたいでも、近い日付は曜日まで出す（LESSON-426・2027-01-01） */
class FmtYearDateTest {
    private val eve = LocalDate.of(2026, 12, 31)
    private val newYear = LocalDate.of(2027, 1, 1)

    @Test
    fun `元日に前の日の曜日が出て 大みそかに来年の日の曜日が出る`() {
        assertEquals("12/31(木)", Fmt.date(eve, newYear))
        assertEquals("1/1(金)", Fmt.date(newYear, eve))
    }

    @Test
    fun `年が違うときは180日までが曜日つきで 181日から年を書く`() {
        assertEquals("6/29(火)", Fmt.date(eve.plusDays(180), eve))
        assertEquals("2027/6/30", Fmt.date(eve.plusDays(181), eve))
        assertEquals("7/5(日)", Fmt.date(newYear.minusDays(180), newYear))
        assertEquals("2026/7/4", Fmt.date(newYear.minusDays(181), newYear))
    }

    @Test
    fun `同じ年なら遠くても曜日つき`() =
        assertEquals("12/31(金)", Fmt.date(LocalDate.of(2027, 12, 31), newYear))
}
