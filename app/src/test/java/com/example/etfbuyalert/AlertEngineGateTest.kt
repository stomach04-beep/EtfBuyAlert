package com.example.etfbuyalert

import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.domain.AlertEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知を出せない間は「到達の印」を進めないこと（LESSON-181）の検証。
 * 印だけ進むと、通知を戻しても同じラインは二度と鳴らない。
 * 判定は本物の AlertEngine.evaluate を通して確かめる。
 */
class AlertEngineGateTest {

    // 実時刻を使う（ゾーン判定の鮮度ガードが内部で現在時刻を見るため、固定の日時だと将来落ちる）
    private val now = System.currentTimeMillis()
    private val toggles = AlertEngine.Toggles(dip = true, stop = true, breakout = true, zoneChange = true)

    // 押し目ライン100に対して、現在値を指定した銘柄（価格は取りたて＝鮮度ガードに掛からない）
    private fun state(price: Double, lastZone: String = "NORMAL") = EtfState(
        pageId = "p_AAA",
        ticker = "AAA",
        name = "銘柄AAA",
        dipPrice = 100.0,
        price = price,
        asOf = now,
        lastZone = lastZone,
    )

    private val passAll: (EtfState, AlertEngine.Alert) -> Boolean = { _, _ -> true }
    private val passNone: (EtfState, AlertEngine.Alert) -> Boolean = { _, _ -> false }

    @Test
    fun 出せるときは従来どおり印が進みアラートが返る() {
        val (s, alerts) = AlertEngine.evaluateGated(state(99.0), toggles, now, canPost = true, passes = passAll)
        assertTrue(s.dipArmed)
        assertEquals("DIP", s.lastZone)
        assertEquals(listOf("押し目"), alerts.map { it.category })
    }

    @Test
    fun 出せないときは印を進めず通知を戻した次の回に鳴る() {
        val before = state(99.0)
        val (blocked, none) = AlertEngine.evaluateGated(before, toggles, now, canPost = false, passes = passAll)
        assertTrue(none.isEmpty())
        assertFalse(blocked.dipArmed)
        assertEquals("NORMAL", blocked.lastZone)
        assertEquals(before, blocked)

        // 通知を戻した次の回：まだラインの内側なので鳴り、印が進む
        val (after, alerts) = AlertEngine.evaluateGated(blocked, toggles, now, canPost = true, passes = passAll)
        assertEquals(listOf("押し目"), alerts.map { it.category })
        assertTrue(after.dipArmed)

        // その次の回は鳴らない（重複しない）
        val (_, again) = AlertEngine.evaluateGated(after, toggles, now, canPost = true, passes = passAll)
        assertTrue(again.isEmpty())
    }

    @Test
    fun 出せない間に価格が戻っていたら通知を戻しても鳴らない() {
        val (blocked, _) = AlertEngine.evaluateGated(state(99.0), toggles, now, canPost = false, passes = passAll)
        // ラインより上へ戻った後に通知を戻す → 古い出来事は鳴らない（ステージ変化も出ない）
        val recovered = blocked.copy(price = 105.0)
        val (_, alerts) = AlertEngine.evaluateGated(recovered, toggles, now, canPost = true, passes = passAll)
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun 出せない間でも印の解除は通り再びラインへ落ちたら通知を戻した後に鳴る() {
        // 鳴らし済み（印あり・押し目ゾーン）の銘柄が、通知OFFの間にラインの上へ戻る
        val rung = state(99.0, lastZone = "DIP").copy(dipArmed = true)
        val (off1, a1) = AlertEngine.evaluateGated(rung.copy(price = 105.0), toggles, now, canPost = false, passes = passAll)
        assertTrue(a1.isEmpty())
        // 解除は通る（丸ごと巻き戻すと印が立ったまま残り、次の到達が鳴らない）
        assertFalse(off1.dipArmed)

        // 通知OFFのまま再びラインへ落ちる → 鳴らせないので印は立てない
        val (off2, a2) = AlertEngine.evaluateGated(off1.copy(price = 99.0), toggles, now, canPost = false, passes = passAll)
        assertTrue(a2.isEmpty())
        assertFalse(off2.dipArmed)

        // 通知を戻した次の回：ラインの内側なので鳴る
        val (on, a3) = AlertEngine.evaluateGated(off2, toggles, now, canPost = true, passes = passAll)
        assertTrue(a3.any { it.category == "押し目" })
        assertTrue(on.dipArmed)
    }

    @Test
    fun 設定でオフのグループは出せないときでも印が進む() {
        // 絞り込みで落ちるアラートは「鳴らすもの」ではないので、従来どおり印を進める
        val (s, alerts) = AlertEngine.evaluateGated(state(99.0), toggles, now, canPost = false, passes = passNone)
        assertTrue(alerts.isEmpty())
        assertTrue(s.dipArmed)
        assertEquals("DIP", s.lastZone)
    }

    @Test
    fun アラートが無い回は出せないときでも状態が進む() {
        // 初回（lastZone 未設定）は通知なしでゾーンの記録だけ進む。通知の可否に左右されない
        val (s, alerts) = AlertEngine.evaluateGated(state(120.0, lastZone = ""), toggles, now, canPost = false, passes = passAll)
        assertTrue(alerts.isEmpty())
        assertEquals("NORMAL", s.lastZone)
    }
}
