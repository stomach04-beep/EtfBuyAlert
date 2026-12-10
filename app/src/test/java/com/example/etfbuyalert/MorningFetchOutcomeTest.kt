package com.example.etfbuyalert

import com.example.etfbuyalert.domain.MorningSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朝サマリと沈黙の時計の関係のテスト（v1.45・横断点検 6-2）。
 * v1.44 までは価格が1件も取れなくても朝サマリが出て「最後に鳴った日」が進み、
 * アプリ内の沈黙の見張りが取得の停止に気づけなかった。
 */
class MorningFetchOutcomeTest {

    @Test
    fun 取りに行って1件も取れなかった朝は時計を進めない() {
        assertFalse(MorningSummary.fetchSucceeded(attemptCount = 120, fetchOkCount = 0))
        assertFalse(MorningSummary.mayRecordAlive(attemptCount = 120, fetchOkCount = 0))
    }

    @Test
    fun 一部でも取れた朝は時計を進める() {
        assertTrue(MorningSummary.mayRecordAlive(attemptCount = 120, fetchOkCount = 1))
    }

    @Test
    fun 全部が閉場中で取りに行かなかった回は失敗ではない() {
        // 休場日の朝など。前と同じく成功扱い（ログに「失敗」と書かない）
        assertTrue(MorningSummary.fetchSucceeded(attemptCount = 0, fetchOkCount = 0))
        assertTrue(MorningSummary.mayRecordAlive(attemptCount = 0, fetchOkCount = 0))
    }

    @Test
    fun 取れなかった朝は本文の先頭に警告を1行足す() {
        val body = "発火中 0件"
        assertEquals(MorningSummary.FETCH_FAILED_LINE + "\n" + body, MorningSummary.withFetchNote(body, fetchOk = false))
    }

    @Test
    fun 取れた朝は本文を変えない() {
        assertEquals("発火中 0件", MorningSummary.withFetchNote("発火中 0件", fetchOk = true))
    }

    @Test
    fun 警告の1行は日本語だけで英字やエラー番号を含まない() {
        assertFalse(Regex("[A-Za-z]|[0-9]{3,}").containsMatchIn(MorningSummary.FETCH_FAILED_LINE))
    }
}
