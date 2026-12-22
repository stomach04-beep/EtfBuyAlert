package com.example.etfbuyalert.data.repository

import android.content.Context
import android.util.Log
import com.example.etfbuyalert.NotificationHelper
import com.example.etfbuyalert.data.model.AppData
import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.data.model.UpdateLog
import com.example.etfbuyalert.data.network.NotionClient
import com.example.etfbuyalert.data.network.YahooFinanceClient
import com.example.etfbuyalert.domain.AlertEngine
import com.example.etfbuyalert.domain.AssetKind
import com.example.etfbuyalert.domain.ConfirmedBars
import com.example.etfbuyalert.domain.EtfCategory
import com.example.etfbuyalert.domain.HealthCheck
import com.example.etfbuyalert.domain.Holding
import com.example.etfbuyalert.domain.MarketHours
import com.example.etfbuyalert.domain.Symbol
import com.example.etfbuyalert.domain.Ma200Lines
import com.example.etfbuyalert.domain.MorningSummary
import com.example.etfbuyalert.domain.NewsWarning
import com.example.etfbuyalert.domain.ValueFlag
import com.example.etfbuyalert.domain.NotifyGroup
import com.example.etfbuyalert.domain.SellRules
import com.example.etfbuyalert.domain.WeeklyRsi
import com.example.etfbuyalert.widget.EtfWidgetProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ETF監視の中核。Notion同期 → Yahooで価格取得 → 買い時判定 → 通知 → 保存 を束ねる。
// Worker（バックグラウンド）とViewModel（手動更新）の両方から呼ばれる。
class EtfRepository(private val context: Context) {

    private val storage = JsonStorage(context)
    private val TAG = "EtfRepository"

    companion object {
        // update() の二重実行を防ぐ鍵（VBAの「処理中フラグ」と同じ役割）。
        // インスタンスではなく companion（プロセス全体で1つ）に置くのが要点で、
        // Worker と ViewModel はそれぞれ別の EtfRepository を作るため、
        // インスタンス変数だと鍵の意味がない。
        //
        // なぜ必要か（2026-08-15の不具合）:
        // update() は「前回の状態」を読んでから通知を出し、最後に保存する。
        // 同じ処理が重なって走ると、どちらも保存前の古い状態を読むので
        // 同じ「新規」「点灯」を見つけて同じ通知を全員が出してしまう
        // （実機で同一通知3連発。保存も後勝ちで先の更新ログが消えていた）。
        private val updateLock = java.util.concurrent.locks.ReentrantLock()
    }

    // MA200ラインの再計算間隔。PC版は4週ごとの月次ジョブで、200日線は1日ではほぼ動かない。
    // 毎回1年ぶんの日足を全銘柄ぶん取りに行くと通信も電池も無駄なので7日に1回までとする。
    private val MA_LINES_REFRESH_MS = 7L * 24 * 60 * 60 * 1000

    // 売り時判定の再計算の時機は SellRules.needsRefresh が単一定義（v1.49 で6時間おきから「確定足の日付が進んだら」へ）

    // 健全性チェック通知の間隔（週1回）。毎回鳴らすと無視される習慣がつくため。
    private val HEALTH_NOTIFY_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    fun load(): AppData = storage.load()

    /**
     * ブックマーク（★）を切り替える。Notionへ書き戻してからローカルJSONも更新する。
     *
     * Notionが単一の真実の源なので、書き戻しに失敗したらローカルも変えない
     * （変えてしまうと次の同期でNotionの値に戻され、「押したのに消えた」ように見える。
     *  サイレントに食い違うより、その場で失敗を伝えたほうがよい）。
     *
     * @return 成功したら切り替え後の値、失敗したら null（呼び出し側でメッセージを出す）
     */
    fun toggleBookmark(ticker: String): Boolean? {
        val data = storage.load()
        val idx = data.etfStates.indexOfFirst { it.ticker == ticker }
        if (idx < 0) return null
        val st = data.etfStates[idx]
        val next = !st.bookmarked

        val token = Settings.notionToken(context)
        val ok = NotionClient.updateBookmark(token, st.pageId, next)
        if (!ok) {
            Log.w(TAG, "${st.ticker}: ブックマークのNotion書き戻しに失敗（ローカルも変更しない）")
            return null
        }

        data.etfStates[idx] = st.copy(bookmarked = next)
        storage.save(data)
        return next
    }

    /**
     * 価格チェック1回ぶんを実行（type=MORNING_SUMMARYなら朝サマリも送る）。
     * 同期失敗時も前回値（キャッシュ）で価格判定を続ける。
     *
     * 二重実行はここで止める（同じ通知の連発防止。updateLock のコメント参照）。
     * @param waitIfBusy 実行中の同期があるとき待つか。
     *   手動更新（画面の更新ボタン）は true＝待って結果を返す（押しても無反応を避ける）。
     *   バックグラウンドのWorkerは false＝待たずに諦める（重複通知を出さないのが目的で、
     *   次の定期実行で拾えるため取りこぼしにはならない）。
     * @param force 閉場中スキップ（MarketHours）を無視して必ず取りに行くか。
     *   画面の更新ボタンは true＝「押したのに何も変わらない」を避ける。
     *   定期実行は false＝閉じている市場に190銘柄ぶんの無駄うちをしない。
     */
    fun update(type: UpdateType, waitIfBusy: Boolean = false, force: Boolean = false): Boolean {
        if (waitIfBusy) {
            updateLock.lock()
        } else if (!updateLock.tryLock()) {
            Log.w(TAG, "別の同期が実行中のためスキップ（type=$type）")
            return true   // 異常ではないので失敗扱いにしない（更新ログも汚さない）
        }
        return try {
            runUpdate(type, force)
        } finally {
            updateLock.unlock()
        }
    }

    // 同期1回ぶんの本体。呼び出しは必ず update() 経由（鍵を取ってから入る）。
    private fun runUpdate(type: UpdateType, force: Boolean = false): Boolean {
        val data = storage.load()

        // このチェックで出たアラートを一旦ためて、最後にまとめて1件の通知にする
        // （複数銘柄が同時に到達したとき、通知が何件も個別に飛んでこないように）。
        // ニュース警告（同期時に検知）もここに積み、価格アラートと同じまとめ通知に入れる。
        val pending = ArrayList<NotificationHelper.AlertItem>()

        // 通知グループごとのオンオフ（v1.36）。1回の同期の中では同じ値を使う
        val muted = Settings.mutedGroups(context)

        // 1) Notion同期（best-effort：失敗してもキャッシュのstatesで続行）
        syncConfigs(data, pending, muted)

        // 2) 各銘柄の価格を取得して買い時判定
        val toggles = AlertEngine.Toggles(
            dip = Settings.notifyDip(context),
            stop = Settings.notifyStop(context),
            breakout = Settings.notifyBreakout(context),
            zoneChange = Settings.notifyZoneChange(context)
        )
        val now = System.currentTimeMillis()
        // 通知を実際に出せる状態か（許可・アプリの通知ON・チャンネルON）。1回の同期の中では同じ値を使う。
        // 出せない間に届いたラインは「到達の印」を進めない＝通知を戻した次の回に鳴る
        // （印だけ進めると、戻しても同じラインは二度と鳴らない。LESSON-181）。
        val canPostAlert = NotificationHelper.canPostNotification(context)
        // 閉場中スキップの判定（市場ごとに1回だけ決める。判定は MarketHours が単一の真実の源）。
        // 立会時間外は前回と同じ終値を取り直すだけなので、190銘柄ぶんの通信と電池が丸ごと無駄になる。
        // ただし「その日のクロージング（終値）取得が未実施」なら閉場中でも1回だけ取りに行く。
        // 手動更新(force)のときは無視して必ず取りに行く（押しても何も変わらないのを避ける）。
        val nowJst = java.time.ZonedDateTime.now(MarketHours.JST)
        val jpPlan = MarketHours.decide(true, nowJst, data.jpClosingFetchedOn)
        val usPlan = MarketHours.decide(false, nowJst, data.usClosingFetchedOn)
        Log.i(TAG, "取得計画 日本株=${jpPlan.fetch}(${jpPlan.reason}) " +
                "米国株=${usPlan.fetch}(${usPlan.reason}) force=$force")

        val updated = ArrayList<EtfState>(data.etfStates.size)
        var fetchOkCount = 0    // 価格取得に成功した銘柄数（0件なら失敗としてログに残す）
        // 市場ごとの成功数。終値取得済みの印は自分の市場で1件以上取れたときだけ付ける
        // （日米合算だと、日本株が全滅・米国株だけ成功の回に日本株の終値を取り逃がす）
        var jpOkCount = 0
        var usOkCount = 0
        var attemptCount = 0    // 実際に取りに行った銘柄数（全部スキップの回を失敗と誤記録しないため）
        var skipCount = 0
        for (st in data.etfStates) {
            val plan = if (Symbol.isJp(st.ticker)) jpPlan else usPlan
            if (!force && !plan.fetch) {
                // 閉場中：通信は一切せず、前回値のまま判定だけ通す（ゾーン記録の連続性を保つ）。
                // 価格が変わらないので新たなライン到達は起きない＝誤通知にはならない。
                // 例外：通知が切られていた間に届いたラインは印を進めていないので、
                // 通知を戻した後の回は閉場中でもここで鳴る（まだラインの内側にいるときだけ）。
                skipCount++
                // v1.49: 売り時は閉場中でも「確定した足が進んだ」なら取り直す（保有中の日本株個別株だけ・
                // 判定は SellRules.needsRefresh）。以前は開場中の回でしか呼ばれず、16時台の締めで
                // 日足の取得だけ失敗した銘柄は翌朝の寄り付きまで取り直されなかった
                val stSell = refreshSellSignal(st, now)
                // 判定は済ませ（到達済みの印は進む）、オフのグループは鳴らす手前で落とす（v1.36）。
                // 通知を出せない間は印を進めない（evaluateGated 参照）
                val (kept, keptAlerts) = AlertEngine.evaluateGated(stSell, toggles, now, canPostAlert) { ns, a ->
                    NotifyGroup.shouldNotify(ns, a.category, muted)
                }
                for (a in keptAlerts) {
                    // 割安の加点があれば通知文に1行添える（v1.37。割安専用の通知は作らない）
                    pending.add(NotificationHelper.AlertItem(a.category, a.title, a.message + ValueFlag.noteLine(kept), st.ticker))
                }
                updated.add(kept)
                continue
            }
            attemptCount++
            val quote = YahooFinanceClient.fetchQuote(st.ticker)
            var s = if (quote != null) {
                fetchOkCount++
                if (Symbol.isJp(st.ticker)) jpOkCount++ else usOkCount++
                st.copy(
                    price = quote.price,
                    // 前日終値が取れなかったら古い値を持ち越さない（前日比を出さない）。
                    // 持ち越すと v1.26 までの「約5営業日前の終値」が残り続ける
                    previousClose = quote.previousClose,
                    // asOf＝最終取得成功時刻。失敗時は更新しない＝鮮度ガード(Freshness)の判定キー
                    asOf = now,
                    isLive = quote.isLive
                )
            } else st  // 取得失敗は前回値を維持（ただし鮮度ガードで無期限の持ち越しは防ぐ）

            // 週足RSI（「RSI利確監視」=ONの銘柄のみ計算。OFFの銘柄は一切触らない）。
            // 取得失敗時は前回値キャッシュで継続（価格取得と同じ流儀。weeklyRsiAsOfも更新しない）。
            if (s.rsiWatch) {
                val weekly = YahooFinanceClient.fetchWeeklyCloses(st.ticker)
                val rsiVal = weekly?.let { WeeklyRsi.calculate(it, now) }
                if (rsiVal != null) {
                    s = s.copy(weeklyRsi = rsiVal.rsi, weeklyRsiWeek = rsiVal.weekOf, weeklyRsiAsOf = now)
                }
            }

            // MA200ラインを端末内で再計算する（「ライン計算方式」=MA200 の行だけ）。
            // 以前はPCの月次ジョブが計算してNotionへ書き戻し、アプリはその固定値を読むだけ
            // だったため、PCを起動しない月はラインが古いまま止まっていた。
            // 取得失敗時は前回のライン（＝Notion値か前回計算値）を維持する＝週足RSIと同じ流儀。
            s = refreshMa200Lines(s, now).let { AlertEngine.resetArmTimesIfLinesMoved(s, it) }   // v1.49

            // 売り時シグナル（保有中の日本株個別株のみ。検証済みルール＝SellRules参照）。
            // 取得失敗時は前回値キャッシュで継続（価格取得・週足RSIと同じ流儀）。
            s = refreshSellSignal(s, now)

            // 7日超の古い価格ではライン到達判定をしない（evaluateの入口で鮮度ガード）
            // オフのグループは鳴らす手前で落とす（守りの通知は NotifyGroup が必ず通す）。
            // 通知を出せない間は印を進めない（evaluateGated 参照）
            val (newState, alerts) = AlertEngine.evaluateGated(s, toggles, now, canPostAlert) { ns, a ->
                NotifyGroup.shouldNotify(ns, a.category, muted)
            }
            s = newState
            for (a in alerts) {
                // ティッカーを添える＝1件通知をタップしたとき詳細画面へ直行できる（F2）
                // 割安の加点があれば通知文に1行添える（v1.37。割安専用の通知は作らない）
                pending.add(NotificationHelper.AlertItem(a.category, a.title, a.message + ValueFlag.noteLine(s), s.ticker))
            }
            updated.add(s)
        }
        data.etfStates.clear()
        data.etfStates.addAll(updated)

        // クロージング（終値）取得を済ませた印。次の閉場中の回はここを見てスキップする。
        // 取得に1件も成功していない回は「済んだ」ことにしない（通信断で空振りした回を
        // 済み扱いにすると、その日の終値を永久に取り逃がす）。
        if (jpOkCount > 0 && jpPlan.isClosingRun) data.jpClosingFetchedOn = jpPlan.sessionKey
        if (usOkCount > 0 && usPlan.isClosingRun) data.usClosingFetchedOn = usPlan.sessionKey

        // この回の価格取得の成否（判定は MorningSummary.fetchSucceeded の1か所。ログ・生存の印・沈黙の時計が共有）
        val fetchOk = MorningSummary.fetchSucceeded(attemptCount, fetchOkCount)

        // ためたアラートをまとめて送信（2件以上は1件のまとめ通知に集約）。
        // ニュース警告など価格に依らない知らせも混ざるので、価格を1件も取れなかった回は沈黙の時計を進めない（v1.45）
        NotificationHelper.sendAlerts(context, pending,
            record = MorningSummary.mayRecordAlive(attemptCount, fetchOkCount))

        // 3) 毎朝サマリ
        // 価格が1件も取れなかった朝もサマリは送るが、沈黙の時計は進めない（v1.45・横断点検 6-2）。
        // 進めると、取得が止まったままでもアプリ内の沈黙の見張りが「毎朝鳴っている」とみなして黙る
        if (type == UpdateType.MORNING_SUMMARY && Settings.notifyMorning(context)) {
            sendMorningSummary(data, fetchOk = fetchOk,
                recordAlive = MorningSummary.mayRecordAlive(attemptCount, fetchOkCount))
        }

        // 4) 監視設定の健全性チェック（週1回まで通知。バナーは設定画面が同じ判定で常時表示）
        notifyHealthIfNeeded(data)

        // 5) ログ記録＋保存
        // 取りに行ったのに1件も取れなかったら「失敗」として記録する
        // （成功と偽ると、更新ログから取得経路の故障に気づけないため）。
        // 全銘柄が閉場中スキップだった回（attemptCount=0）は失敗ではない（fetchOk は上で決めた値）。
        val logMessage = buildList {
            if (!fetchOk) add("価格取得0件（試行${attemptCount}銘柄すべて失敗）")
            if (skipCount > 0) add("閉場中スキップ${skipCount}銘柄")
            if (!data.lastSyncOk && data.lastSyncError != null) add("Notion同期失敗")
        }.joinToString(" / ")
        appendLog(data, type, success = fetchOk, message = logMessage)
        storage.save(data)

        // 生存の印（v1.34）：判定・通知・保存まで済んだ回だけ書く。
        // 価格が1件も取れなかった回は書かない＝外の見張り（5時間）が止まりに気づける。
        writeHeartbeatIfOk(fetchOk && data.lastSyncOk)

        // 6) ホーム画面ウィジェットを描き直す（保存の後＝必ず最新のJSONを読む）。
        // ウィジェット側の失敗で同期を落とさないよう、例外はProvider内で握りつぶしている。
        EtfWidgetProvider.refresh(context)
        return fetchOk
    }

    // Notionの設定をstatesへマージ。成功時のみstatesを置き換え（price/armedは引き継ぐ）。
    /**
     * MA200方式かつ端末内で計算済みなら、その値を返す（Notion値で巻き戻さないため）。
     * それ以外は null を返し、呼び出し側で Notion の値にフォールバックさせる。
     */
    private inline fun keepLocal(
        lineMethod: String?,
        prev: EtfState?,
        pick: () -> Double?,
    ): Double? =
        if (lineMethod == Ma200Lines.METHOD && (prev?.maLinesAsOf ?: 0L) > 0L) pick() else null

    /**
     * 「ライン計算方式」=MA200 の銘柄について、200日線ベースのラインを端末内で再計算する。
     *
     * PC版は4週ごとの月次ジョブだった（200日線は1日ではほとんど動かない）ので、
     * ここも7日に1回までに絞る。毎回1年ぶんの日足を全銘柄取りに行くと通信も電池も無駄。
     * 取得・計算に失敗したら既存のラインをそのまま残す（0やダミーで上書きすると
     * 誤ったラインで通知が飛ぶため）。
     */
    private fun refreshMa200Lines(st: EtfState, now: Long): EtfState {
        if (st.lineMethod != Ma200Lines.METHOD) return st          // 担当外の行は一切触らない
        val elapsed = now - st.maLinesAsOf
        // 再計算の間隔内。ただし前回「書き戻しだけ」失敗した分が残っていればここで再試行する
        if (st.maLinesAsOf > 0L && elapsed < MA_LINES_REFRESH_MS) return retryLineWriteBack(st)

        val hist = YahooFinanceClient.fetchHistory(st.ticker, "1y") ?: return retryLineWriteBack(st)
        // 取引中の今日の足（途中値）は落として計算する（2026-12-22。市場ごとの確定時刻は ConfirmedBars）
        val lines = Ma200Lines.compute(hist, isJp = Symbol.isJp(st.ticker), now = now) ?: run {
            Log.w(TAG, "${st.ticker}: MA200ライン計算に必要なデータが不足（既存ラインを維持）")
            return retryLineWriteBack(st)
        }
        if (lines.isSubstituteWindow) {
            // 上場が浅い等で200日ぶん無い場合。黙って代用せずログに残す（PC版と同じ方針）
            Log.w(TAG, "${st.ticker}: 終値が${lines.maWindowUsed}日ぶんしかなく${lines.maWindowUsed}日線で代用")
        }

        // Notionへ書き戻す。これをしないとNotion側の数値がPCの最終書き込み時点で凍結し、
        // 「アプリは新しい値・Notionは古い値」で同じラインが2つ存在することになる。
        // 書き戻しに失敗しても通知はローカル計算値で動くので、処理そのものは続行する。
        //
        // 【計算と書き戻しの成否を分ける（v1.23）】
        // 以前は書き戻しの成否にかかわらず maLinesAsOf=now としていたため、通信エラーで
        // 書き戻しに失敗すると次の再計算まで7日間そのまま凍結し、Notion側だけが古い値で
        // 放置されていた（Notionを読むPC側ジョブへ古い値が伝播する）。
        // 計算値はそのまま採用しつつ maLinesDirty=true を立て、書き戻しだけを次回同期で再試行する。
        val wroteBack = writeLinesToNotion(
            st.pageId, st.ticker, lines.dip, lines.deepDip, lines.breakout, lines.stopLoss
        )

        return st.copy(
            dipPrice = lines.dip,
            deepDipPrice = lines.deepDip,
            breakoutPrice = lines.breakout,
            stopLossPrice = lines.stopLoss,
            maLinesAsOf = now,
            maWindowUsed = lines.maWindowUsed,
            maLinesDirty = !wroteBack,
        )
    }

    /**
     * 前回「書き戻しだけ」失敗して残っている行について、計算済みの値をそのままNotionへ送り直す。
     * 日足の再取得も再計算もしない（通信は書き戻し1回だけ）ので毎回の同期で試しても軽い。
     * 成功したら印を下ろし、まだ失敗するなら印を残して次回また試す。
     */
    private fun retryLineWriteBack(st: EtfState): EtfState {
        if (!st.maLinesDirty) return st
        val dip = st.dipPrice
        val deep = st.deepDipPrice
        val breakout = st.breakoutPrice
        val stop = st.stopLossPrice
        if (dip == null || deep == null || breakout == null || stop == null) {
            // 送るべき値が揃っていない（データ全消去後など）。無限に試しても意味がないので印を下ろす
            return st.copy(maLinesDirty = false)
        }
        val ok = writeLinesToNotion(st.pageId, st.ticker, dip, deep, breakout, stop)
        if (ok) Log.i(TAG, "${st.ticker}: 保留していたライン書き戻しに成功")
        return st.copy(maLinesDirty = !ok)
    }

    /** Notionへのライン書き戻し1回ぶん（成功なら true）。呼び出し口をここ1か所に集約する。 */
    private fun writeLinesToNotion(
        pageId: String, ticker: String,
        dip: Double, deepDip: Double, breakout: Double, stopLoss: Double,
    ): Boolean {
        val ok = NotionClient.updateLines(
            token = Settings.notionToken(context),
            pageId = pageId,
            dip = dip,
            deepDip = deepDip,
            breakout = breakout,
            stopLoss = stopLoss,
        )
        if (!ok) {
            Log.w(TAG, "$ticker: Notionへのライン書き戻しに失敗（アプリ内の値は更新済み・次回同期で再試行）")
        }
        return ok
    }

    /**
     * 売り時シグナルを再計算する（つるはし銘柄の売り時検証 2026-08-13 の実装）。
     *
     * 対象＝保有中(purchased)の日本株個別株で「売りルール除外」がOFFの銘柄のみ。
     *   ・日本株のみ … 検証エビデンス（J-Quants 1,837事象・8年全勝）が日本株だけのため
     *   ・保有中のみ … 売りサインは持っていない銘柄には意味がなく、3年ぶんの日足取得を
     *                  全90銘柄でやると通信も電池も無駄なため（損切り通知と同じ考え方）
     * 判定は日足の確定終値ベース（SellRulesが当日未確定バーを落とす）。再計算の時機は SellRules.needsRefresh
     * （確定した足の日付が進んだら・v1.49）。失敗時は前回のシグナルを維持し、取り直しは6時間空ける。
     */
    private fun refreshSellSignal(st: EtfState, now: Long): EtfState {
        if (st.sellExcluded || !st.purchased) return clearIfStale(st)
        if (!SellRules.isEligible(st.ticker, st.name)) return st
        // v1.49: 「確定した足の日付が進んだら」再計算する（以前は6時間おきで、確定から最大6時間遅れた）
        if (!SellRules.needsRefresh(st.sellAsOf, st.sellBarDate, st.sellCheckedFor, now)) return st
        val expected = ConfirmedBars.latestExpectedSession(isJp = true, now = now).toString()

        // 失敗した回は前回のシグナルを維持し、「この立会日のために試した」記録だけ進めて6時間空ける
        // （進めないと、上場の浅い銘柄や取得失敗が続く銘柄で、夜間・週末も毎時3年分を取りに行く・点検役の指摘）
        val triedOnly = st.copy(sellCheckedFor = expected, sellAsOf = now)
        // 3年の日足（アーム判定に12M+アーム窓24Mが要るため）
        val hist = YahooFinanceClient.fetchHistory(st.ticker, "3y") ?: return triedOnly
        val sig = SellRules.calculate(hist, now) ?: run {
            Log.w(TAG, "${st.ticker}: 売り時判定に必要な日足が不足（前回値を維持）")
            return triedOnly
        }
        return st.copy(
            sellBarDate = sig.lastDate,
            sellCheckedFor = expected,
            sellArmed = sig.armed,
            sellArmDate = sig.armDate,
            sellPeak = sig.peak,
            sellDropPct = sig.dropPct,
            sellMa50 = sig.ma50,
            sellTrailFired = sig.trailFired,
            sellMa50Fired = sig.ma50Fired,
            sellAsOf = now,
        )
    }

    // 除外ON・売却済みに変わった銘柄はシグナル表示を消す（通知フラグも寝かせる）
    private fun clearIfStale(st: EtfState): EtfState =
        if (st.sellArmed) st.copy(
            sellArmed = false, sellTrailFired = false, sellMa50Fired = false,
            sellTrailArmed = false, sellMa50Armed = false,
            // v1.49: 再計算の記録も消す（残すと除外OFF・買い直しの後、次の確定足まで取り直されない）
            sellBarDate = null, sellCheckedFor = null,
        ) else st

    // 同期で見つけた生存監視の行（_APP_HEARTBEAT）のページID。同期に失敗した回は前回の値のまま
    @Volatile private var heartbeatPageId: String? = null

    // 生存の印を Notion の「アプリ最終同期」へ書く。runUpdate の最後（保存の後）からだけ呼ぶ
    private fun writeHeartbeatIfOk(ok: Boolean) {
        val pageId = heartbeatPageId ?: return
        if (!ok) {
            Log.w(TAG, "価格取得かNotion同期が失敗した回なので生存の印は書かない")
            return
        }
        val hbOk = NotionClient.updateHeartbeat(Settings.notionToken(context), pageId)
        if (!hbOk) Log.w(TAG, "ハートビート書き込みに失敗（監視動作は継続）")
    }

    // pending: 同期中に気づいたアラート（ニュース警告の新規・変化）を積む先。
    // 呼び出し元 update() が価格アラートと合わせて最後にまとめて通知する。
    // muted: 設定でオフにした通知グループ（v1.36）。新規追加・出遅れ・ニュース警告の通知もこれで絞る。
    private fun syncConfigs(
        data: AppData,
        pending: MutableList<NotificationHelper.AlertItem>,
        muted: Set<String> = emptySet()
    ) {
        val token = Settings.notionToken(context)
        val db = Settings.notionDbId(context)
        val res = NotionClient.fetchWatchedEtfs(token, db)
        if (!res.ok) {
            data.lastSyncOk = false
            data.lastSyncError = res.error
            Log.w(TAG, "Notion同期失敗（キャッシュ継続）: ${res.error}")
            return
        }
        // 生存監視用の特別行を先に抜き取る（銘柄ではないので価格取得も通知も監視一覧入りもしない）。
        // 同期が成功したこの瞬間だけ「アプリ最終同期」に現在時刻を書き、外部の見張りジョブが
        // アプリの停止（Doze・電池最適化・force-stop・トークン失効）に気づけるようにする。
        // v1.34: 書くのはここでなく runUpdate の保存の後（writeHeartbeatIfOk）。
        // 価格取得の前に書くと、取得が詰まって途中で止められた回でも外からは「元気」に見えた。
        val heartbeatRow = res.items.find { it.ticker == NotionClient.HEARTBEAT_TICKER }
        heartbeatPageId = heartbeatRow?.pageId
        // 見送り・資料の行は監視から外す（v1.34。買わないと決めた行の押し目到達は雑音）。
        // アプリ監視 ON のまま残っている行は PC 側の line-audit が「F矛盾」として毎月知らせる。
        val silenced = res.items.count { Holding.isSilenced(it.selectionStatus) }
        if (silenced > 0) Log.i(TAG, "見送り・資料の${silenced}行は監視しない")
        val items = res.items.filter {
            it.ticker != NotionClient.HEARTBEAT_TICKER && !Holding.isSilenced(it.selectionStatus)
        }

        val merged = items.map { n ->
            // Notionのティッカー表記はゆれている（ETFは"1540.T"、ADP型日本株は"1925"）ので、
            // ここ＝同期の入口で正規形に直す。以降のYahoo取得も通貨表示もこの値だけを見る（Symbol参照）。
            // これをしないと日本株はYahooが404を返し価格が取れず、円建てもドル表示になる。
            val ticker = Symbol.normalize(n.ticker, n.market)
            // 既存状態を pageId（無ければ正規化後ticker）で引き継ぐ
            val prev = data.etfStates.find { it.pageId == n.pageId }
                ?: data.etfStates.find { it.ticker == ticker }
            EtfState(
                pageId = n.pageId,
                ticker = ticker,
                name = n.name,
                market = n.market,
                // 分類：Notionの「カテゴリ」列 → 「業種」列 → アプリ内対応表 の順で補完
                category = n.category?.takeIf { it.isNotBlank() }
                    ?: n.sector?.takeIf { it.isNotBlank() }
                    ?: EtfCategory.of(ticker),
                sector = n.sector,
                lineMethod = n.lineMethod,
                // 通知グループの材料（v1.36）。Notionの生の値だけを持ち、判定は NotifyGroup.of
                notifyGroupRaw = n.notifyGroupRaw,
                tags = n.tags,
                favoritePage = n.favoritePage,
                // 割安の加点（v1.37）。Notion の値をそのまま持つ（判定はPC側・表示は ValueFlag）
                valueFlag = n.valueFlag,
                valueFlagDate = n.valueFlagDate,
                purpose = n.purpose,
                // ライン計算方式=MA200 の行は、端末内で計算した値を優先する。
                // 通常は書き戻し済みでNotionと同値だが、書き戻しが失敗した回や、
                // 移行直後にNotionへまだ反映されていない間は、Notion側が古い。
                // そこで巻き戻さないよう端末計算値を優先する。
                // 未計算(maLinesAsOf=0)のうちはNotionの値を使う＝初回や移行直後も動く。
                dipPrice = keepLocal(n.lineMethod, prev) { prev?.dipPrice } ?: n.dipPrice,
                deepDipPrice = keepLocal(n.lineMethod, prev) { prev?.deepDipPrice } ?: n.deepDipPrice,
                breakoutPrice = keepLocal(n.lineMethod, prev) { prev?.breakoutPrice } ?: n.breakoutPrice,
                stopLossPrice = keepLocal(n.lineMethod, prev) { prev?.stopLossPrice } ?: n.stopLossPrice,
                maLinesAsOf = if (n.lineMethod == Ma200Lines.METHOD) prev?.maLinesAsOf ?: 0L else 0L,
                maWindowUsed = if (n.lineMethod == Ma200Lines.METHOD) prev?.maWindowUsed ?: 0 else 0,
                // 書き戻し保留の印も引き継ぐ（ここで落とすと再試行の機会ごと消える）
                maLinesDirty = n.lineMethod == Ma200Lines.METHOD && (prev?.maLinesDirty ?: false),
                purchased = n.purchased,
                price = prev?.price,
                previousClose = prev?.previousClose,
                asOf = prev?.asOf ?: 0L,
                isLive = prev?.isLive ?: false,
                // 週足RSI：ON/OFFはNotionが真実の源、計算値・通知済みフラグは前回状態を引き継ぐ
                rsiWatch = n.rsiWatch,
                // ブックマーク（★）もNotionが真実の源。PC側（Claude）で方針を決めて
                // Notionの「ブックマーク」にチェックを入れれば、次の同期で★タブに出る。
                // アプリで押した分はその場でNotionへ書き戻しているので値は一致する。
                bookmarked = n.bookmarked,
                // ニュース警告はNotionが単一の真実の源（PC側ジョブが書き、アプリは読むだけ）
                newsWarning = n.newsWarning,
                // つるはし出遅れ候補もNotionが真実の源（pickaxe-radarが書き、アプリは読むだけ）
                pickaxeLagging = n.pickaxeLagging,
                weeklyRsi = prev?.weeklyRsi,
                weeklyRsiWeek = prev?.weeklyRsiWeek,
                weeklyRsiAsOf = prev?.weeklyRsiAsOf ?: 0L,
                // 売り時点灯：除外ON/OFFはNotionが真実の源、計算値・通知済みフラグは前回を引き継ぐ
                sellExcluded = n.sellExcluded,
                sellArmed = prev?.sellArmed ?: false,
                sellArmDate = prev?.sellArmDate,
                sellPeak = prev?.sellPeak,
                sellDropPct = prev?.sellDropPct,
                sellMa50 = prev?.sellMa50,
                sellTrailFired = prev?.sellTrailFired ?: false,
                sellMa50Fired = prev?.sellMa50Fired ?: false,
                sellAsOf = prev?.sellAsOf ?: 0L,
                sellBarDate = prev?.sellBarDate,
                sellCheckedFor = prev?.sellCheckedFor,
                dipArmed = prev?.dipArmed ?: false,
                deepArmed = prev?.deepArmed ?: false,
                dipArmedAt = prev?.dipArmedAt ?: 0L,
                deepArmedAt = prev?.deepArmedAt ?: 0L,
                breakoutArmed = prev?.breakoutArmed ?: false,
                stopArmed = prev?.stopArmed ?: false,
                rsiTake1Armed = prev?.rsiTake1Armed ?: false,
                rsiTake2Armed = prev?.rsiTake2Armed ?: false,
                sellTrailArmed = prev?.sellTrailArmed ?: false,
                sellMa50Armed = prev?.sellMa50Armed ?: false,
                lastZone = prev?.lastZone ?: ""
            ).let { AlertEngine.resetArmTimesIfLinesMoved(prev, it) }   // v1.49: ラインが動いたら24時間の待ちを外す
        }
        // 急落優良（RTX自動）行の新規追加を1回だけ通知する。
        // reversal-screener のRTX型検知ジョブがNotionへ登録した銘柄に「気づく」ための通知で、
        // 価格ライン到達の通知（AlertEngine）とは別物。
        // 初回同期（既存stateが空）は全行が"新規"になり大量通知になるため出さない。
        if (data.etfStates.isNotEmpty()) {
            val prevRtxIds = data.etfStates
                .filter { it.lineMethod == AssetKind.METHOD_RTX }
                .map { it.pageId }.toSet()
            val newRtx = merged.filter {
                it.lineMethod == AssetKind.METHOD_RTX && it.pageId !in prevRtxIds &&
                        NotifyGroup.shouldNotify(it, "急落優良", muted)   // オフのグループは鳴らさない
            }
            if (newRtx.isNotEmpty()) {
                // 銘柄名＋記号の組み立ては Symbol.label に集約（名前に既に記号が入っていても二重にしない）
                val body = newRtx.joinToString("\n") { "・${Symbol.label(it.name, it.ticker)}" } +
                        "\nイベント急落型として検知。候補であり推奨ではありません（急落優良タブ参照）"
                NotificationHelper.sendAlert(
                    context, "急落優良",
                    "急落優良に新規 ${newRtx.size}件", body,
                    // Notion の内容だけで出す知らせ＝価格を取れている証拠ではないので沈黙の時計を進めない（v1.45）
                    record = false
                )
            }

            // つるはし候補の新規追加も同じ流儀で1回だけ通知する。
            // pickaxe-radar（PC側ジョブ）が「テーマの本命が急騰したのに道具側が
            // 出遅れている」銘柄をNotionへ登録した行（ライン計算方式=つるはし）に気づくための通知。
            // 買い側ルールは検証70(2026-08-27)で棄却。文言は必ず「候補」に留める（有効なのは売り側だけ）。
            val prevPickaxeIds = data.etfStates
                .filter { it.lineMethod == AssetKind.METHOD_PICKAXE }
                .map { it.pageId }.toSet()
            val newPickaxe = merged.filter {
                it.lineMethod == AssetKind.METHOD_PICKAXE && it.pageId !in prevPickaxeIds &&
                        NotifyGroup.shouldNotify(it, "つるはし", muted)   // オフのグループは鳴らさない
            }
            if (newPickaxe.isNotEmpty()) {
                // カタログ一括同期の直後は数十件まとめて増えるので、多いときは件数だけに要約する
                // （100行の箇条書き通知は読めない。個別銘柄はつるはしタブで見れば足りる）
                val body = if (newPickaxe.size > 10) {
                    "つるはしタブに${newPickaxe.size}銘柄が追加されました（マスタ由来のカタログ）。" +
                            "一覧はつるはしタブで確認してください"
                } else {
                    newPickaxe.joinToString("\n") { "・${Symbol.label(it.name, it.ticker)}" } +
                            "\nつるはしマスタから追加。候補であり買い推奨ではありません（つるはしタブ参照）"
                }
                NotificationHelper.sendAlert(
                    context, "つるはし",
                    "⛏ つるはしに新規 ${newPickaxe.size}件", body,
                    record = false   // Notion 由来（上の急落優良と同じ理由・v1.45）
                )
            }

            // 出遅れ候補の点灯（OFF→ON遷移だけ通知。pickaxe-radarがNotionのcheckboxを毎日更新）。
            // 「テーマの本命が過熱しているのに、この道具株がまだ出遅れている」という候補提示。
            // 買い側ルールは検証70(2026-08-27)で棄却。文言は必ず「候補」に留める。
            val prevLagging = data.etfStates
                .filter { it.pickaxeLagging }.map { it.pageId }.toSet()
            val newLagging = merged.filter {
                it.lineMethod == AssetKind.METHOD_PICKAXE &&
                        it.pickaxeLagging && it.pageId !in prevLagging &&
                        NotifyGroup.shouldNotify(it, "つるはし", muted)   // オフのグループは鳴らさない
            }
            if (newLagging.isNotEmpty()) {
                val body = newLagging.joinToString("\n") { "・${Symbol.label(it.name, it.ticker)}" } +
                        "\nテーマ過熱×出遅れを検知。候補であり買い推奨ではありません（詳細はカードのメモ参照）"
                NotificationHelper.sendAlert(
                    context, "つるはし",
                    "⛏ 出遅れ候補が点灯 ${newLagging.size}件", body,
                    record = false   // Notion 由来（上の急落優良と同じ理由・v1.45）
                )
            }
        }

        // ニュース警告の新規・変化をアプリから通知する（以前はPC側ジョブがLINEで送っていた分）。
        // 比較は【要注意】部分の本文だけで行う（NewsWarning.criticalPart）。
        // 警告文の先頭には照合日が付き、ジョブが走るたび日付だけが変わるため、
        // 全文比較だと内容が同じでも毎日鳴ってしまう。
        // 初回同期（既存stateが空＝インストール直後）は既存の警告が全部「新規」に見えて
        // 大量通知になるので出さない（急落優良の新規通知と同じ流儀）。
        if (data.etfStates.isNotEmpty()) {
            val prevByPage = data.etfStates.associateBy { it.pageId }
            for (m in merged) {
                val sig = NewsWarning.criticalPart(m.newsWarning)
                if (sig.isEmpty()) continue  // 【要注意】無し（該当なし・参考のみ）は通知しない
                val prevSig = NewsWarning.criticalPart(prevByPage[m.pageId]?.newsWarning)
                if (sig == prevSig) continue // 内容が前回と同じなら鳴らさない
                // オフのグループは鳴らさない（保有中の行の警告は守りとして NotifyGroup が通す）
                if (!NotifyGroup.shouldNotify(m, "ニュース警告", muted)) continue
                pending.add(NotificationHelper.AlertItem(
                    category = "ニュース警告",
                    // Notionの銘柄名に既にティッカーが入っている行があるため Symbol.label で二重表示を防ぐ
                    title = "⚠ ${Symbol.label(m.name, m.ticker)}に警告",
                    // 1件だけならタップでこの銘柄の詳細画面へ直行する（F2）
                    ticker = m.ticker,
                    message = "発火中ですが一時的な下落と言い切れない材料があります。\n" +
                            "$sig\nラインに触れただけで買わず、内容を確認してください。"
                ))
            }
        }

        data.etfStates.clear()
        data.etfStates.addAll(merged)
        data.lastSyncOk = true
        data.lastSyncError = null
        data.lastSyncAt = System.currentTimeMillis()
    }

    /**
     * 監視設定の健全性チェック（F1）。
     *
     * 「保有中なのに損切りラインが空」「ラインが1本も無い」＝その銘柄だけ静かに
     * 監視されていない状態を、週1回だけ通知で知らせる（設定画面のバナーは常時表示）。
     * 毎回鳴らすと無視される習慣がつくので、通知は7日に1回まで（SilenceWatchと同じ考え方）。
     * 問題が解消したら、次に問題が起きたときはすぐ鳴るよう記録を消す。
     */
    private fun notifyHealthIfNeeded(data: AppData) {
        val report = HealthCheck.inspect(data.etfStates)
        val prefs = Settings.prefs(context)
        if (!report.hasIssue) {
            // 直っているのに「前に鳴らした」記録が残っていると、再発時に最大7日鳴らない
            prefs.edit().remove(Settings.KEY_HEALTH_NOTIFIED_AT).apply()
            return
        }
        val now = System.currentTimeMillis()
        val last = prefs.getLong(Settings.KEY_HEALTH_NOTIFIED_AT, 0L)
        if (last > 0L && now - last < HEALTH_NOTIFY_INTERVAL_MS) return   // 週1回ガード
        val message = HealthCheck.message(report) ?: return
        // 出せたときだけ「鳴らした」印を書く（出せないのに書くと、通知を戻しても7日黙る）。
        // 通知OFFの間は毎回ここまで来るが、判定は計算だけ（通信なし）で履歴にも残さない。
        // 抜けは続いている状態の知らせなので、通知を戻した次の回に鳴ってよい（古い出来事にはならない）。
        val posted = NotificationHelper.sendHealthWarning(
            context,
            "⚙ 監視設定に抜けがあります（${report.total}件）",
            message
        )
        if (posted) prefs.edit().putLong(Settings.KEY_HEALTH_NOTIFIED_AT, now).apply()
    }

    /**
     * 毎朝サマリ通知を組み立てて送信する。
     *
     * 本文の組み立ては純関数 MorningSummary（テスト対象）に集約し、ここでは送るだけ。
     * 全銘柄を流し込む旧方式は、監視が約190銘柄になったことで通知の5,120字上限に切られ、
     * ティッカーが若い先頭しか読めなくなっていた（v1.23で要約形式へ変更）。
     */
    // fetchOk: 今朝の価格取得の成否（失敗なら本文の先頭に警告の1行）
    // recordAlive: 出したことで沈黙の時計を進めてよいか（取れなかった朝は false）
    private fun sendMorningSummary(data: AppData, fetchOk: Boolean, recordAlive: Boolean) {
        // 通知オフのグループの銘柄（保有中は除く）はサマリからも外す（v1.36）。
        // ただし消したことを忘れないよう「通知オフ中 N銘柄」を最後に1行だけ残す（戻し忘れ対策）。
        val muted = Settings.mutedGroups(context)
        val (silent, shown) = data.etfStates.partition { NotifyGroup.isMuted(it, muted) }
        // 実際に外した銘柄のグループ名だけを並べる（保有中しか無いグループ・0件のグループは出さない）
        val silentLine = if (silent.isEmpty()) null else
            "🔕 通知オフ中のグループ: ${silent.map { NotifyGroup.of(it) }.distinct().sorted().joinToString("・")}" +
                    "（${silent.size}銘柄）"
        val summary = MorningSummary.build(shown, System.currentTimeMillis())
        if (summary == null) {
            // 全部オフ（かつ保有0件）でも、戻し忘れに気づけるよう「オフ中」の1行だけは毎朝送る
            silentLine?.let {
                NotificationHelper.sendMorningSummary(context, "☀ 朝サマリ（全グループ通知オフ中）",
                    MorningSummary.withFetchNote(it, fetchOk), recordAlive)
            }
            return
        }
        val body = if (silentLine == null) summary.body else summary.body + "\n" + silentLine
        NotificationHelper.sendMorningSummary(context, summary.title,
            MorningSummary.withFetchNote(body, fetchOk), recordAlive)
    }

    // 更新ログを追記（直近50件だけ残す）
    private fun appendLog(data: AppData, type: UpdateType, success: Boolean, message: String = "") {
        val now = Date()
        data.updateLogs.add(0, UpdateLog(
            date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now),
            time = SimpleDateFormat("HH:mm", Locale.JAPAN).format(now),
            updateType = type.name,
            success = success,
            message = message
        ))
        while (data.updateLogs.size > 50) data.updateLogs.removeAt(data.updateLogs.size - 1)
    }
}
