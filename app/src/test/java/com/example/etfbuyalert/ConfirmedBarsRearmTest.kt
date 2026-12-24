package com.example.etfbuyalert

import com.example.etfbuyalert.data.model.ChartPoint
import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.domain.AlertEngine
import com.example.etfbuyalert.domain.ConfirmedBars
import com.example.etfbuyalert.domain.Ma200Lines
import com.example.etfbuyalert.domain.SellRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * v1.49（2026-12-22 仕様点検の判断待ち3件）の検証。
 *  ① 押し目・深押しの解除に24時間の待ち
 *  ② 売り時は「確定した足の日付が進んだら」再計算
 *  ③ 200日線に取引中の今日の足（途中値）を混ぜない（日本株は東京16:00・米国株はNY16:30）
 */
class ConfirmedBarsRearmTest {

    private val hour = 60L * 60 * 1000
    private val toggles = AlertEngine.Toggles(dip = true, stop = true, breakout = true, zoneChange = true)
    private val passAll: (EtfState, AlertEngine.Alert) -> Boolean = { _, _ -> true }

    // ---------- ① 24時間の待ち ----------

    // 押し目ライン100。価格の時刻は判定時刻と同じ（鮮度ガードに掛からない）
    private fun st(price: Double, at: Long, base: EtfState? = null): EtfState =
        (base ?: EtfState(pageId = "p", ticker = "AAA", name = "銘柄AAA", dipPrice = 100.0, lastZone = "NORMAL"))
            .copy(price = price, asOf = at)

    private fun step(prev: EtfState, price: Double, at: Long): Pair<EtfState, List<String>> {
        val (s, alerts) = AlertEngine.evaluateGated(st(price, at, prev), toggles, at, canPost = true, passes = passAll)
        return s to alerts.map { it.category }
    }

    @Test
    fun 割れて戻ってまた割れても24時間以内なら鳴らない() {
        val t0 = System.currentTimeMillis()
        val (s1, a1) = step(st(110.0, t0), 99.0, t0)            // 割れた → 鳴る
        assertEquals(listOf("押し目"), a1)
        assertEquals(t0, s1.dipArmedAt)
        val (s2, a2) = step(s1, 102.0, t0 + 2 * hour)           // +1%超に戻った（2時間後）
        assertTrue("24時間たつ前は印を外さない", s2.dipArmed)
        // ゾーンは据え置かない：「押し目→通常」は戻ったその回に出る（24時間遅れて夜中に鳴らない）
        assertEquals(listOf("ステージ変化"), a2)
        val (_, a3) = step(s2, 99.0, t0 + 3 * hour)             // また割れた
        // ライン通知もステージ変化（通常→押し目）も鳴らない（ゾーンも印の間は据え置く）
        assertTrue("行き来では何も鳴らない: $a3", a3.isEmpty())
    }

    @Test
    fun ラインが動いたら24時間の待ちを外す() {
        val t0 = System.currentTimeMillis()
        val armed = st(99.0, t0).copy(dipArmed = true, dipArmedAt = t0)
        val moved = AlertEngine.resetArmTimesIfLinesMoved(armed, armed.copy(dipPrice = 95.0))
        assertEquals(0L, moved.dipArmedAt)
        val same = AlertEngine.resetArmTimesIfLinesMoved(armed, armed.copy(price = 98.0))
        assertEquals(t0, same.dipArmedAt)
        // v1.50: 1%未満の小さな書き換え（自動ラインの日々の動き）では待ちを外さない
        val tiny = AlertEngine.resetArmTimesIfLinesMoved(armed, armed.copy(dipPrice = 100.5))
        assertEquals(t0, tiny.dipArmedAt)
        val removed = AlertEngine.resetArmTimesIfLinesMoved(armed, armed.copy(dipPrice = null))
        assertEquals(0L, removed.dipArmedAt)
    }

    @Test
    fun 二十四時間以内に二往復しても出口のステージ変化は最初の一回だけ() {
        // v1.50（advisor の指摘）：黙って入り直した回にゾーンを進めると、戻るたびに「押し目→通常」が鳴っていた
        val t0 = System.currentTimeMillis()
        val (s1, a1) = step(st(110.0, t0), 99.0, t0)            // 割れた → 押し目が鳴る
        assertEquals(listOf("押し目"), a1)
        val (s2, a2) = step(s1, 102.0, t0 + 1 * hour)           // 1往復目の出口 → 1回だけ鳴る
        assertEquals(listOf("ステージ変化"), a2)
        val (s3, a3) = step(s2, 99.0, t0 + 2 * hour)            // 入り直し → 黙る
        assertTrue("入り直しは黙る: $a3", a3.isEmpty())
        val (s4, a4) = step(s3, 102.0, t0 + 3 * hour)           // 2往復目の出口 → 黙る
        assertTrue("2往復目の出口は黙る: $a4", a4.isEmpty())
        val (_, a5) = step(s4, 99.0, t0 + 4 * hour)             // また入り直し → 黙る
        assertTrue("2往復目の入り直しも黙る: $a5", a5.isEmpty())
    }

    @Test
    fun 深押しから押し目へ戻った回は入り直しではないのでステージ変化が鳴る() {
        // v1.52（2026-12-24 点検）：押し目の印が立ったままでも、深い側から戻った回は黙らせない
        val t0 = System.currentTimeMillis()
        val base = EtfState(
            pageId = "p", ticker = "AAA", name = "銘柄AAA",
            dipPrice = 100.0, deepDipPrice = 90.0, lastZone = "NORMAL",
        )
        val (s1, a1) = step(st(110.0, t0, base), 99.0, t0)      // 押し目へ → 押し目が鳴る
        assertEquals(listOf("押し目"), a1)
        val (s2, a2) = step(s1, 89.0, t0 + 1 * hour)            // 深押しへ → 深押しが鳴る
        assertEquals(listOf("深押し"), a2)
        assertEquals("DEEP", s2.lastZone)
        val (s3, a3) = step(s2, 95.0, t0 + 2 * hour)            // 深押し+1%超へ戻った（押し目の印は立ったまま）
        assertTrue("押し目の印は立ったまま", s3.dipArmed)
        assertEquals(listOf("ステージ変化"), a3)
        assertEquals("記録のゾーンも押し目へ進む", "DIP", s3.lastZone)
        val (_, a4) = step(s3, 102.0, t0 + 3 * hour)            // 通常へ → 「押し目→通常」が1回
        assertEquals(listOf("ステージ変化"), a4)
    }

    @Test
    fun 二十四時間たって戻ってから割れたらまた鳴る() {
        val t0 = System.currentTimeMillis()
        val (s1, _) = step(st(110.0, t0), 99.0, t0)
        val (s2, _) = step(s1, 102.0, t0 + 25 * hour)           // 25時間後に戻った → 解除
        assertFalse(s2.dipArmed)
        assertEquals(0L, s2.dipArmedAt)
        val (_, a3) = step(s2, 99.0, t0 + 26 * hour)
        assertEquals(listOf("押し目"), a3)
    }

    @Test
    fun 割れたままなら24時間たっても鳴り直さない() {
        val t0 = System.currentTimeMillis()
        val (s1, _) = step(st(110.0, t0), 99.0, t0)
        val (_, a2) = step(s1, 98.0, t0 + 30 * hour)
        assertTrue("押し目" !in a2)
    }

    @Test
    fun 時刻の無い旧データは以前どおり価格だけで解除する() {
        val t0 = System.currentTimeMillis()
        val old = st(99.0, t0).copy(dipArmed = true, dipArmedAt = 0L)
        val (s, _) = step(old, 102.0, t0)
        assertFalse(s.dipArmed)
    }

    @Test
    fun 通知を出せない回は印も時刻も進めない() {
        val t0 = System.currentTimeMillis()
        val before = st(110.0, t0)
        val (s, alerts) = AlertEngine.evaluateGated(st(99.0, t0, before), toggles, t0, canPost = false, passes = passAll)
        assertTrue(alerts.isEmpty())
        assertFalse(s.dipArmed)
        assertEquals(0L, s.dipArmedAt)
    }

    // ---------- ③ 未確定の足 ----------

    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val ny = ZoneId.of("America/New_York")

    // 日付 d の足（Yahoo の日足と同じく、その市場の寄り付きの時刻を t にする）
    private fun bar(d: LocalDate, zone: ZoneId, close: Double): ChartPoint {
        val open = if (zone == tokyo) ZonedDateTime.of(d.atTime(9, 0), zone) else ZonedDateTime.of(d.atTime(9, 30), zone)
        return ChartPoint(open.toEpochSecond(), close)
    }

    private fun ms(z: ZonedDateTime) = z.toInstant().toEpochMilli()

    @Test
    fun 日本株は東京16時前の今日の足を落とす() {
        val d = LocalDate.of(2026, 12, 22)
        val pts = listOf(bar(d.minusDays(1), tokyo, 100.0), bar(d, tokyo, 90.0))
        assertEquals(1, ConfirmedBars.dropUnconfirmed(pts, true, ms(ZonedDateTime.of(d.atTime(15, 50), tokyo))).size)
        assertEquals(2, ConfirmedBars.dropUnconfirmed(pts, true, ms(ZonedDateTime.of(d.atTime(16, 0), tokyo))).size)
    }

    @Test
    fun 米国株はNY時間16時30分前の今日の足を落とす_夏時間も() {
        // 夏時間（7月）と冬時間（12月）の両方。日本時間ではなく NY 時間で判定する
        for (d in listOf(LocalDate.of(2026, 7, 15), LocalDate.of(2026, 12, 16))) {
            val pts = listOf(bar(d.minusDays(1), ny, 100.0), bar(d, ny, 90.0))
            assertEquals(1, ConfirmedBars.dropUnconfirmed(pts, false, ms(ZonedDateTime.of(d.atTime(12, 0), ny))).size)
            assertEquals(2, ConfirmedBars.dropUnconfirmed(pts, false, ms(ZonedDateTime.of(d.atTime(17, 0), ny))).size)
        }
    }

    @Test
    fun 二百日線は場中の途中値を使わない() {
        val d = LocalDate.of(2026, 12, 22)
        // 100円が80本、最後に今日の途中値 10円（急落の途中）
        val pts = (80 downTo 1).map { bar(d.minusDays(it.toLong()), tokyo, 100.0) } + bar(d, tokyo, 10.0)
        val during = Ma200Lines.compute(pts, isJp = true, now = ms(ZonedDateTime.of(d.atTime(11, 0), tokyo)))!!
        assertEquals(100.0, during.dip, 0.001)                  // 途中値は混ざらない
        assertEquals(80, during.maWindowUsed)
        val after = Ma200Lines.compute(pts, isJp = true, now = ms(ZonedDateTime.of(d.atTime(16, 5), tokyo)))!!
        assertEquals(81, after.maWindowUsed)                    // 確定後は今日の足も使う
    }

    @Test
    fun 場中に上がっている回に再計算しても順張りラインは現値より上() {
        val d = LocalDate.of(2026, 12, 22)
        // 確定値は100が80本、今日の途中値が105（+5%）
        val pts = (80 downTo 1).map { bar(d.minusDays(it.toLong()), tokyo, 100.0) } + bar(d, tokyo, 105.0)
        val l = Ma200Lines.compute(pts, isJp = true, now = ms(ZonedDateTime.of(d.atTime(11, 0), tokyo)))!!
        assertEquals(100.0, l.dip, 0.001)                       // 200日線は確定値だけ
        assertTrue("順張りは途中値105より上: ${l.breakout}", l.breakout > 105.0)
    }

    // ---------- ② 売り時の再計算の時機 ----------

    private fun jstMs(d: LocalDate, h: Int, m: Int = 0) = ms(ZonedDateTime.of(d.atTime(h, m), tokyo))

    @Test
    fun 売り時は16時の確定をまたいだらすぐ取り直す() {
        val tue = LocalDate.of(2026, 12, 22)                    // 火曜
        val asOf = jstMs(tue, 15, 10)                           // 昼に月曜の足で計算済み
        // 15:50 はまだ月曜が最新 → 取り直さない
        assertFalse(SellRules.needsRefresh(asOf, "2026-12-21", "2026-12-21", jstMs(tue, 15, 50)))
        // 16:05 は火曜の足が確定 → 6時間待たずに取り直す
        assertTrue(SellRules.needsRefresh(asOf, "2026-12-21", "2026-12-21", jstMs(tue, 16, 5)))
    }

    @Test
    fun 祝日で足が来ない日は6時間おき() {
        val holiday = LocalDate.of(2026, 11, 3)                 // 火曜・文化の日
        val asOf = jstMs(holiday, 16, 5)                        // 16:05 に取り直したが月曜の足のまま
        assertFalse(SellRules.needsRefresh(asOf, "2026-11-02", "2026-11-03", jstMs(holiday, 17, 5)))
        assertTrue(SellRules.needsRefresh(asOf, "2026-11-02", "2026-11-03", jstMs(holiday, 22, 10)))
    }

    @Test
    fun 取得に失敗した回も6時間空ける() {
        // 上場の浅い銘柄など。試した記録だけ進む（sellBarDate は前のまま＝null）
        val tue = LocalDate.of(2026, 12, 22)
        val tried = jstMs(tue, 16, 5)
        assertFalse(SellRules.needsRefresh(tried, null, "2026-12-22", jstMs(tue, 21, 0)))
        assertTrue(SellRules.needsRefresh(tried, null, "2026-12-22", jstMs(tue, 22, 10)))
    }

    @Test
    fun 旧データと週末の扱い() {
        val sat = LocalDate.of(2026, 12, 26)
        assertTrue("記録の無い旧データは1回取り直す", SellRules.needsRefresh(123L, null, null, jstMs(sat, 10)))
        // 土曜は金曜の足が最新 → 金曜の足で計算済みなら取り直さない
        assertFalse(SellRules.needsRefresh(jstMs(sat, 9), "2026-12-25", "2026-12-25", jstMs(sat, 10)))
    }
}
