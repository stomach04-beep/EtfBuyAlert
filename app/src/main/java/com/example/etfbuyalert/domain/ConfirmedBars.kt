package com.example.etfbuyalert.domain

import com.example.etfbuyalert.data.model.ChartPoint
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 日足の「確定した足」を決める純関数（テスト対象・判定の単一定義）。
 *
 * 【なぜ必要か】Yahoo の日足は、取引中も今日の足を途中値で返す。
 * 200日線・売り時の判定に途中値が混ざると、場中の一時的な上下でラインや合図が動く。
 * 以前は売り時（SellRules）だけが日本株の16時基準で落としていて、
 * 200日線（Ma200Lines）は米国株も含めて途中値のまま計算していた（2026-12-22 仕様点検）。
 *
 * 【基準】その市場の現地時間で「今日の足」かつ「確定時刻より前」なら最後の足を落とす。
 *   日本株 … 東京時間 16:00（大引け 15:30＋配信の遅れ）
 *   米国株 … New York 時間 16:30（引け 16:00＋配信の遅れ）。夏時間は ZoneId が吸収する
 */
object ConfirmedBars {

    val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")
    val NEW_YORK: ZoneId = ZoneId.of("America/New_York")

    private val JP_CONFIRMED: LocalTime = LocalTime.of(16, 0)
    private val US_CONFIRMED: LocalTime = LocalTime.of(16, 30)

    /** その市場の時計（日付の区切り） */
    fun zoneOf(isJp: Boolean): ZoneId = if (isJp) TOKYO else NEW_YORK

    /** 今日の足が確定する現地時刻 */
    fun confirmedAt(isJp: Boolean): LocalTime = if (isJp) JP_CONFIRMED else US_CONFIRMED

    /**
     * 未確定の今日の足を落とした列を返す（古い順に並べ替えてから判定する）。
     * @param points 日足（順不同でよい）
     * @param isJp   日本株か（Symbol.isJp の結果）
     * @param now    判定時刻（エポックミリ秒）
     */
    fun dropUnconfirmed(points: List<ChartPoint>, isJp: Boolean, now: Long): List<ChartPoint> {
        if (points.isEmpty()) return points
        val sorted = points.sortedBy { it.t }
        val zone = zoneOf(isJp)
        val nowLocal = Instant.ofEpochMilli(now).atZone(zone)
        val lastBarDate = Instant.ofEpochSecond(sorted.last().t).atZone(zone).toLocalDate()
        val isToday = lastBarDate == nowLocal.toLocalDate()
        return if (isToday && nowLocal.toLocalTime().isBefore(confirmedAt(isJp))) {
            sorted.dropLast(1)
        } else sorted
    }

    /**
     * 今の時点で「確定しているはずの最新の立会日」（祝日は考えない＝平日だけで数える）。
     * 売り時の再計算を「確定した足の日付が進んだときだけ」にするために使う。
     * 祝日は足が来ないので、取得しても日付が進まない（呼び出し側で間隔の上限を残す）。
     */
    fun latestExpectedSession(isJp: Boolean, now: Long): LocalDate {
        val nowLocal = Instant.ofEpochMilli(now).atZone(zoneOf(isJp))
        var d = nowLocal.toLocalDate()
        // 今日の足がまだ確定していなければ前日から探す
        if (nowLocal.toLocalTime().isBefore(confirmedAt(isJp))) d = d.minusDays(1)
        // 土日は直前の金曜へ戻す
        while (d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY) d = d.minusDays(1)
        return d
    }
}
