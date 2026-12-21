package com.example.etfbuyalert.pcscreen

import android.content.Context
import com.example.etfbuyalert.data.model.AppData
import com.example.etfbuyalert.data.model.ChartPoint
import com.example.etfbuyalert.data.model.ChartSeries
import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.data.model.NotificationLog
import com.example.etfbuyalert.data.model.UpdateLog
import com.example.etfbuyalert.data.repository.JsonStorage
import com.example.etfbuyalert.data.repository.Settings
import com.example.etfbuyalert.data.repository.UpdateType
import com.google.gson.Gson
import java.io.File
import java.time.LocalDate

/**
 * PC の画面試験の見本データ（2026-12-21）。銘柄名・コード・価格・通知の文は全部架空。
 * 崩れやすい形（長い名前・桁の多い円・古い価格・札が並ぶ行）をわざと集めてある。
 */
object PcSample {

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    /** 詳細を開く見本（線4本・米ドル） */
    const val US = "QQZZX"

    /** 詳細を開く見本（線4本・桁の多い円・4日前の値） */
    const val JP = "9999.T"

    const val LONG_NAME = "Sample Semiconductor Equipment and Materials International Holdings"

    /** 監視中の銘柄。now は撮るたびの今（古さの日数を固定するため） */
    private fun states(now: Long): List<EtfState> = listOf(
        // つるはし・出遅れ・深押し・ニュース警告・★（札が一番多い行）
        EtfState(pageId = "p1", ticker = US, name = LONG_NAME, lineMethod = "つるはし", pickaxeLagging = true,
            notifyGroupRaw = "つるはし候補テーマ", dipPrice = 1300.0, deepDipPrice = 1250.0, breakoutPrice = 1500.0,
            stopLossPrice = 1100.0, price = 1234.56, previousClose = 1300.0, asOf = now, isLive = true, bookmarked = true,
            newsWarning = "【要注意】架空の材料：通期の業績予想を下方修正（営業利益 12,345百万円→9,876百万円）。公募増資も同時に発表し、時間外で大きく下げています"),
        // 保有中・売り時点灯・4日前の値・場中・割安の札・損切り割れ
        EtfState(pageId = "p2", ticker = JP, name = "架空精密機器製造ホールディングス株式会社", lineMethod = "手動",
            dipPrice = 13_000.0, deepDipPrice = 12_000.0, breakoutPrice = 15_800.0, stopLossPrice = 12_400.0, purchased = true,
            price = 12_345.0, previousClose = 12_890.0, asOf = now - 4 * DAY - HOUR, isLive = true, bookmarked = true,
            valueFlag = "要確認(税引前)", valueFlagDate = "2026-12-01",
            sellArmed = true, sellDropPct = -15.3, sellTrailFired = true),
        // 7日を超えて取れていない＋押し目を下回ったまま
        EtfState(pageId = "p3", ticker = "9998.T", name = "見本化学工業", lineMethod = "ADP型",
            dipPrice = 123_450.0, stopLossPrice = 100_000.0, price = 101_234.0, previousClose = 101_000.0, asOf = now - 9 * DAY),
        // 順張り・未保有の損切り・桁の多い円
        EtfState(pageId = "p4", ticker = "9997.T", name = "テスト食品", lineMethod = "手動", dipPrice = 98_760.0,
            breakoutPrice = 123_000.0, stopLossPrice = 90_000.0, price = 123_456.0, previousClose = 120_000.0, asOf = now,
            valueFlag = "両方", valueFlagDate = "2026-12-01"),
        // ETF・週足RSI の過熱・押し目まで遠い
        EtfState(pageId = "p5", ticker = "ZZETF", name = "Sample Leveraged Semiconductor ETF", lineMethod = "MA200", category = "半導体",
            dipPrice = 45.67, deepDipPrice = 40.0, price = 88.88, previousClose = 88.88, asOf = now, rsiWatch = true, weeklyRsi = 82.3),
        // 急落優良・押し目
        EtfState(pageId = "p6", ticker = "ZZRTX", name = "Fictional Aerospace", lineMethod = "RTX自動",
            dipPrice = 210.0, price = 205.0, previousClose = 200.0, asOf = now),
        // 配当割安・押し目
        EtfState(pageId = "p7", ticker = "ZZADP", name = "Fictional Payroll Services", lineMethod = "ADP型",
            dipPrice = 310.0, deepDipPrice = 280.0, price = 305.5, previousClose = 306.0, asOf = now),
        // 値がまだ無い・線も無い・保有中なのに損切りが空（設定の抜けの警告に出る）
        EtfState(pageId = "p8", ticker = "9996.T", name = "未取得商事", purchased = true),
    )

    /**
     * 見本を入れる。
     *  tab       … 開いたときに選ばれている種別の絞り込み（Settings.TAB_*）
     *  only      … 入れる銘柄を絞る（null＝全部）
     *  syncError … 同期に失敗した形にする
     *  prevZones … 前回開いたときのゾーン（印「前回 …→…」を出す見本。null＝初回）
     */
    fun fill(
        ctx: Context,
        tab: String = Settings.TAB_FIRED,
        only: ((EtfState) -> Boolean)? = null,
        syncError: Boolean = false,
        prevZones: String? = null,
        history: Boolean = true,
        muted: Set<String> = emptySet(),
    ) {
        val now = System.currentTimeMillis()
        // 前の見た目で残った物を消す（一覧の前回のゾーンは画面を離れたときに勝手に覚える）
        ctx.filesDir.listFiles()?.forEach { it.delete() }
        ctx.getSharedPreferences("uikit_last_seen", Context.MODE_PRIVATE).edit().clear().apply {
            if (prevZones != null) {
                val ids = states(now).joinToString(",") { "\"${it.pageId}\":\"$prevZones\"" }
                putString("watchlist_zones", "{$ids}")
            }
        }.commit()
        // 鍵は空のまま（＝Notion へ行かない）。電池の案内は一度断った形にして出さない
        Settings.prefs(ctx).edit().clear()
            .putString(Settings.KEY_WATCH_TAB, tab)
            .putBoolean("battery_opt_denied", true)
            .putStringSet(Settings.KEY_MUTED_GROUPS, muted)
            .commit()

        val list = states(now).filter { only?.invoke(it) ?: true }
        JsonStorage(ctx).save(
            AppData(
                etfStates = list.toMutableList(),
                // 今日の朝のまとめは済んだ形（無いと開いた瞬間に取りこぼしの回収が走る）
                updateLogs = mutableListOf(UpdateLog(LocalDate.now().toString(), "07:00", UpdateType.MORNING_SUMMARY.name, true)),
                lastSyncAt = if (list.isEmpty()) 0L else now - HOUR,
                lastSyncOk = !syncError && list.isNotEmpty(),
                lastSyncError = if (syncError) "Notion同期に失敗しました（見本：通信できませんでした。電波とトークンを確認してください）" else null,
            )
        )
        val today = LocalDate.now().toString()
        if (history) File(ctx.filesDir, "notification_history.json").writeText(Gson().toJson(listOf(
            NotificationLog(today, "10:05", "損切り", "9999 架空精密機器製造ホールディングス 損切りライン割れ", "現在 12,345円 ＜ 損切り 12,400円（保有中）"),
            NotificationLog(today, "10:00", "売り時", "9999 売り時点灯", "高値から15.3%下落（-15%ルール）"),
            NotificationLog(today, "09:30", "ニュース警告", "QQZZX ニュース警告", "架空の材料：通期の業績予想を下方修正"),
            NotificationLog(today, "09:20", "深押し", "QQZZX 深押し到達", "現在 $1,234.56 ≦ 買い増し $1,250.00"),
            NotificationLog(today, "09:10", "押し目", "ZZRTX 押し目到達", "現在 $205.00 ≦ 買い時 $210.00"),
            NotificationLog(today, "08:50", "過熱利確①", "ZZETF 週足RSI 76.1", "過熱の利確①の目安を超えました"),
            NotificationLog(today, "08:40", "順張り", "9997 順張りライン突破", "現在 123,456円 ＞ 順張り 123,000円"),
            NotificationLog(today, "08:30", "急落優良", "ZZRTX 急落優良に追加", "候補であり推奨ではありません"),
            NotificationLog(today, "08:20", "つるはし", "QQZZX 出遅れ候補", "候補であり推奨ではありません"),
            NotificationLog(today, "08:10", "ステージ変化", "4銘柄の段階が変わりました", "QQZZX 押し目→深押し"),
            NotificationLog(today, "07:00", "朝サマリ", "朝のまとめ", "監視8銘柄のうち発火中 5銘柄"),
            NotificationLog(today, "06:00", "設定チェック", "監視設定に抜けがあります", "ラインが1本も無い：1件"),
        )))
    }

    /** 詳細のグラフの見本（保存から30分以内なら取りに行かない） */
    fun chart(ctx: Context, ticker: String, base: Double) {
        val nowSec = System.currentTimeMillis() / 1000
        val points = (0 until 120).map { i ->
            ChartPoint(nowSec - (119 - i) * 86_400L, base * (1.0 + 0.08 * Math.sin(i / 9.0)))
        }
        val series = ChartSeries(ticker, "6mo", System.currentTimeMillis(), points)
        File(ctx.filesDir, "chart_cache.json").writeText(Gson().toJson(mapOf("$ticker|6mo" to series)))
    }
}
