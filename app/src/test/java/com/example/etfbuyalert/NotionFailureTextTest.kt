package com.example.etfbuyalert

import com.example.etfbuyalert.data.network.NotionClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Notion 取得の失敗理由を画面用の日本語にする関数の確認（v1.44・APP_RULES.md H1）。
 * 例外の英語の文やエラー番号が監視タブのバナーに出ないことを固定する
 */
class NotionFailureTextTest {

    /** 「Notion」の語を除いたあとに英字・数字が残っていないか（画面に生の文・番号が混ざっていないか） */
    private fun assertNoRawText(s: String) {
        val rest = s.replace("Notion", "")
        assertFalse("英字か数字が混ざっている: $s", rest.any { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' })
    }

    @Test
    fun 知らない例外は固定文で_生の文を含まない() {
        val raw = "unexpected end of stream on https://api.notion.com/..."
        val s = NotionClient.failureText(IllegalStateException(raw))
        assertEquals(NotionClient.FAILURE_FALLBACK, s)
        assertFalse(s.contains(raw))
        assertNoRawText(s)
    }

    @Test
    fun ただのIOExceptionも固定文() {
        assertEquals(NotionClient.FAILURE_FALLBACK, NotionClient.failureText(IOException("Broken pipe")))
    }

    @Test
    fun よくある通信の例外は日本語で言い分ける() {
        val host = NotionClient.failureText(UnknownHostException("Unable to resolve host \"api.notion.com\""))
        val conn = NotionClient.failureText(ConnectException("Failed to connect"))
        val timeout = NotionClient.failureText(SocketTimeoutException("timeout"))
        // 圏外系の2つは同じ案内、時間切れは別の案内（どれも固定文とは違う）
        assertEquals(host, conn)
        assertTrue(host != NotionClient.FAILURE_FALLBACK && timeout != NotionClient.FAILURE_FALLBACK && timeout != host)
        listOf(host, conn, timeout).forEach { assertNoRawText(it) }
    }

    @Test
    fun 設定で直せるHTTPの失敗は従来の案内のまま() {
        assertEquals("Notionトークンが無効です（設定を確認してください）", NotionClient.friendlyError(401))
        assertTrue(NotionClient.friendlyError(403).startsWith("DBにアクセスできません"))
        assertEquals(NotionClient.friendlyError(403), NotionClient.friendlyError(404))
    }

    @Test
    fun それ以外のHTTPの失敗は番号を出さない() {
        listOf(429, 500, 502, 503).forEach { code ->
            val s = NotionClient.friendlyError(code)
            assertEquals(NotionClient.FAILURE_FALLBACK, s)
            assertFalse(s.contains("HTTP"))
            assertFalse(s.contains(code.toString()))
        }
    }
}
