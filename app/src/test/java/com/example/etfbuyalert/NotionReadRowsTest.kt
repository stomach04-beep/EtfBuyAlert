package com.example.etfbuyalert

import com.example.etfbuyalert.data.network.NotionClient
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Notion の1ページぶんの読み取りで、読めない行を数えることの確認（v1.41）。
 * 読めない行が1つでもあれば同期を失敗にする（途中までを成功にしない）ので、その数が正しく出ることを見る
 */
class NotionReadRowsTest {
    private fun parse(json: String) = NotionClient.parse(JsonParser.parseString(json).asJsonObject)

    @Test
    fun 壊れた行は数えられ_後ろの行も読み続ける() {
        // 1行目は形が壊れている（オブジェクトでない）、2行目はプロパティが無く読み飛ばす行
        val r = parse("""{"results":["壊れた行",{"id":"p2"}]}""")
        assertEquals(1, r.failedRows)
        assertEquals(0, r.rows.size)
    }

    @Test
    fun 壊れた行が無ければ失敗は0() {
        val r = parse("""{"results":[{"id":"p1"},{"id":"p2","properties":{}}]}""")
        assertEquals(0, r.failedRows)
    }

    @Test
    fun 結果欄が無ければ0行で失敗も0() {
        val r = parse("""{}""")
        assertEquals(0, r.failedRows)
        assertEquals(0, r.rows.size)
    }
}
