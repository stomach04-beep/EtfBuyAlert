package com.example.etfbuyalert

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.etfbuyalert.data.model.NotificationLog
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

// 通知ヘルパー — ETFの買い時/損切り/順張りアラートと毎朝サマリを送信。
object NotificationHelper {

    private const val CHANNEL_ALERT = "etf_alert"     // 押し目・深押し・損切り・順張り（重要）
    private const val CHANNEL_SUMMARY = "etf_summary"  // 毎朝サマリ（通常）
    private const val BUNDLE_ID = 8001                 // まとめ通知の固定ID（次のまとめで置き換え）
    // 監視設定の健全性チェック（週1回）。既存IDと衝突しない番号を使う
    // （8001=まとめ / 7001=朝サマリ / 9999=テスト / 10000〜=個別 / 99001=沈黙監視）
    private const val HEALTH_ID = 8101

    /**
     * 通知タップで開く銘柄のティッカー（正規形）を載せるIntent extra。
     * 1件だけの通知は「その銘柄の話」なので、トップではなく詳細画面へ直行させる。
     */
    const val EXTRA_TICKER = "open_ticker"

    // まとめ通知用の1件ぶんのアラート（domainに依存しないよう単純な入れ物）。
    // ticker は通知タップの遷移先を決めるためだけに持つ（表示には使わない）。
    data class AlertItem(
        val category: String,
        val title: String,
        val message: String,
        val ticker: String? = null,
    )

    private const val HISTORY_FILE = "notification_history.json"
    private const val MAX_HISTORY = 100
    private val historyLock = Any()

    // 同じ内容の通知を短時間に繰り返さないための窓（分）。
    // 二重実行そのものは EtfRepository.updateLock で止めているが、
    // 「同期が途中で落ちて保存されず、次の実行が同じ新規を見つけ直す」経路が残るため、
    // 出口にも保険を置く（実機で同一通知3連発を確認したのがこの通知群）。
    // 価格チェックの最短間隔15分より短くして、正当な再通知を潰さない。
    private const val DEDUPE_WINDOW_MIN = 10

    // 通知チャンネルを作成
    fun createNotificationChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        NotificationChannel(
            CHANNEL_ALERT, "買い時・損切りアラート", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "押し目・深押し・順張り・損切りラインに到達したとき通知"
            enableVibration(true)
        }.also { manager.createNotificationChannel(it) }

        NotificationChannel(
            CHANNEL_SUMMARY, "毎朝サマリ", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "米国市場が閉じたあと、監視ETFの終値と各ラインまでの距離を通知"
        }.also { manager.createNotificationChannel(it) }
    }

    // 買い時/損切り/順張りアラートを1件送信
    // record: 沈黙の時計（最後に鳴った日）を進めるか。Notion の内容だけで出す知らせ
    // （急落優良・つるはし・出遅れ）は価格を取れている証拠にならないので false で呼ぶ（v1.45）
    fun sendAlert(context: Context, category: String, title: String, message: String, record: Boolean = true) {
        // 直前に同じ内容を出していたら鳴らさない（重複通知の保険）
        if (isRecentDuplicate(context, category, title, message)) return
        // ticker+category で安定した通知ID（銘柄ごと・種別ごとに別通知）
        val notifyId = 10000 + abs((title + category).hashCode() % 80000)
        notifyNow(context, CHANNEL_ALERT, title, message, notifyId, category,
            NotificationCompat.PRIORITY_HIGH, record = record)
    }

    // 複数アラートをまとめて送信。
    // 1つの価格チェックで複数銘柄が同時にライン到達すると通知が何件も飛んでくるため、
    // 2件以上なら「まとめ通知1件」に集約する（1件だけなら従来どおり個別通知）。
    // 履歴タブでは銘柄別に見たいので、履歴には各件を個別に残す。
    // record: 沈黙の時計を進めるか（その回に価格を1件も取れなかったら false・v1.45）
    fun sendAlerts(context: Context, alerts: List<AlertItem>, record: Boolean = true) {
        // 直前に同じ内容を出したものは落とす（重複通知の保険。isRecentDuplicate参照）
        val items = alerts.filterNot { isRecentDuplicate(context, it.category, it.title, it.message) }
        if (items.isEmpty()) return

        // 履歴は1件ずつ追記（通知はまとめても履歴は銘柄別に残す）
        for (it in items) appendHistory(context, it.category, it.title, it.message)

        if (items.size == 1) {
            // 1件だけなら従来どおり個別通知（ticker+categoryごとの安定ID）。
            // その通知は1銘柄の話なので、タップでその銘柄の詳細画面へ直行させる（F2）。
            val it = items[0]
            val notifyId = 10000 + abs((it.title + it.category).hashCode() % 80000)
            postNotification(context, CHANNEL_ALERT, it.title, it.message, notifyId,
                NotificationCompat.PRIORITY_HIGH, record = record, ticker = it.ticker)
            return
        }

        // 2件以上は1件のまとめ通知に集約
        // （深刻な順＝損切り→売り時→ニュース警告→深押し→押し目→過熱利確②→過熱利確①→順張り→他。
        //  ニュース警告は「発火していても買ってはいけないかもしれない」印なので押し目より上に置く。
        //  売り時は保有銘柄の撤退サインなので損切りの次に置く）
        val order = listOf("損切り", "売り時", "ニュース警告", "深押し", "押し目", "過熱利確②", "過熱利確①", "順張り", "ステージ変化")
        val sorted = items.sortedBy { order.indexOf(it.category).let { i -> if (i < 0) order.size else i } }
        val title = "買い時アラート ${items.size}件"
        // 割安の加点がある項目には「💹割安」を添える（v1.37。本文の加点の行は ValueFlag.noteLine が作る）
        val body = sorted.joinToString("\n") { "・${it.title}" + com.example.etfbuyalert.domain.ValueFlag.bundleMark(it.message) }
        postNotification(context, CHANNEL_ALERT, title, body, BUNDLE_ID,
            NotificationCompat.PRIORITY_HIGH, record = record)
    }

    // 毎朝サマリを送信
    // recordAlive=false：価格が1件も取れなかった朝。サマリは出すが沈黙の時計は進めない（v1.45）
    fun sendMorningSummary(context: Context, title: String, message: String, recordAlive: Boolean = true) {
        // 同じサマリを短時間に二度出さない（重複通知の保険）
        if (isRecentDuplicate(context, "朝サマリ", title, message)) return
        notifyNow(context, CHANNEL_SUMMARY, title, message, 7001, "朝サマリ",
            NotificationCompat.PRIORITY_DEFAULT, record = recordAlive)
    }

    // テスト通知（設定画面から）
    fun sendTestNotification(context: Context) {
        notifyNow(context, CHANNEL_ALERT, "テスト通知",
            "ETF買い時アラートの通知は正常に動作しています", 9999, "テスト",
            NotificationCompat.PRIORITY_HIGH)
    }

    // 通知発行の共通処理（履歴追記 + notify）
    private fun notifyNow(
        context: Context, channel: String, title: String, message: String,
        notifyId: Int, category: String, priority: Int, record: Boolean = true
    ) {
        appendHistory(context, category, title, message)
        postNotification(context, channel, title, message, notifyId, priority, record = record)
    }

    /**
     * 監視設定の健全性チェック（F1）の警告を送る。週1回までのガードは呼び出し側（EtfRepository）。
     *
     * 沈黙監視と同じく record=false で出す：この警告は「アプリが動いている証拠」ではあるが、
     * これで沈黙時計をリセットすると、価格の通知が止まっていることを隠してしまうため。
     *
     * 戻り値: 実際に出せたら true。出せなければ履歴にも残さず false
     * （呼び出し側は「鳴らした」印を書かない＝通知を戻した次の回にもう一度試せる）
     */
    fun sendHealthWarning(context: Context, title: String, message: String): Boolean {
        // 送り先は毎朝サマリのチャンネル（既定の引数はアラート用なので必ず指定する）
        if (!canPostNotification(context, CHANNEL_SUMMARY)) return false
        appendHistory(context, "設定チェック", title, message)
        postNotification(context, CHANNEL_SUMMARY, title, message, HEALTH_ID,
            NotificationCompat.PRIORITY_DEFAULT, record = false)
        return true
    }

    // 沈黙監視の警告を送る。
    // 別ID・記録なしで出す：警告自身が「最後に鳴った日」を更新すると
    // 沈黙時計がリセットされ、経過日数の表示が狂うため。
    // 戻り値: 実際に出せたら true。出せなければ履歴にも残さず false（呼び出し側は「警告済み」を記録しない）
    fun sendSilenceWarning(context: Context, title: String, message: String): Boolean {
        if (!canPostNotification(context, CHANNEL_ALERT)) return false
        appendHistory(context, "沈黙監視", title, message)
        postNotification(context, CHANNEL_ALERT, title, message,
            SilenceWatch.WARN_NOTIFICATION_ID, NotificationCompat.PRIORITY_DEFAULT,
            record = false)
        return true
    }

    /**
     * 通知を実際に出せる状態かを判定する（アプリ内の判定はこの1か所だけ）。
     * Android 13+ の実行時許可・アプリ全体の通知ON/OFF・チャンネルのON/OFFを見る。
     * チャンネルがまだ無ければ出せる扱い（作成前はOFFにされようがないため）。
     */
    fun canPostNotification(context: Context, channelId: String = CHANNEL_ALERT): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(channelId)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    // 通知の発行だけを行う（履歴追記はしない）。まとめ通知は履歴を別途1件ずつ残すため分離。
    //
    // record: 「最後に鳴った日」（沈黙監視の起点）を更新するか。
    // このアプリは毎朝サマリ（設定ON時）もここを通るので、記録は実質「生存信号」になる。
    // 　→ 朝サマリが出続ける限り警告なし＝アプリ健全
    // 　→ サマリごと止まったら14日後に AlarmHealthWorker（別経路のWorkManager）が警告
    // 買い時ライン到達は14日以上無いのが普通なので、アラートだけを記録対象にすると誤報になる。
    private fun postNotification(
        context: Context, channel: String, title: String, message: String,
        notifyId: Int, priority: Int, record: Boolean = true, ticker: String? = null
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            // 1銘柄の通知はタップでその銘柄の詳細画面へ直行させる（受け取りは MainActivity）
            if (!ticker.isNullOrBlank()) putExtra(EXTRA_TICKER, ticker)
        }
        // FLAG_UPDATE_CURRENT が要る：同じ requestCode の PendingIntent が残っていると、
        // 付け替えたはずの extra（＝開く銘柄）が古いまま再利用され、別銘柄の画面が開く。
        val pendingIntent = PendingIntent.getActivity(
            context, notifyId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_buy_ladder)
            // setColor は付けない（常駐通知以外では効かず、色の決まりとも合わない。APP_RULES D4・v1.41）
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(priority)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        context.getSystemService(NotificationManager::class.java).notify(notifyId, notification)
        // 「最後に鳴った日」を記録する（沈黙監視の起点。上のコメント参照）
        // 出せない状態で捨てられた通知では時計を進めない（進めると、戻した後の沈黙警告が遅れる）
        if (record && canPostNotification(context, channel)) SilenceWatch.recordNotified(context)
    }

    // 通知を履歴ファイルへ追記（先頭=最新、上限100件）
    private fun appendHistory(context: Context, category: String, title: String, message: String) {
        synchronized(historyLock) {
            try {
                val file = File(context.filesDir, HISTORY_FILE)
                val gson = Gson()
                val type = object : TypeToken<MutableList<NotificationLog>>() {}.type
                val list: MutableList<NotificationLog> =
                    if (file.exists()) gson.fromJson(file.readText(), type) ?: mutableListOf()
                    else mutableListOf()
                val now = Date()
                list.add(0, NotificationLog(
                    date = SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN).format(now),
                    time = SimpleDateFormat("HH:mm", Locale.JAPAN).format(now),
                    category = category, title = title, message = message
                ))
                while (list.size > MAX_HISTORY) list.removeAt(list.size - 1)
                file.writeText(gson.toJson(list))
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    /**
     * 「同じ通知をつい今さっき出したか」を履歴で判定する（重複通知の最終防波堤）。
     * 種別・タイトル・本文が完全に一致し、かつ DEDUPE_WINDOW_MIN 分以内なら true。
     * 履歴は date("yyyy-MM-dd") + time("HH:mm") の分単位なので、判定も分単位で足りる。
     */
    private fun isRecentDuplicate(
        context: Context, category: String, title: String, message: String
    ): Boolean {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN)
        val now = System.currentTimeMillis()
        // 先頭が最新なので、窓の外に出たところで打ち切る（100件を毎回全部見ない）
        for (log in loadHistory(context)) {
            val at = try { fmt.parse("${log.date} ${log.time}")?.time ?: continue }
                     catch (e: Exception) { continue }
            if (now - at > DEDUPE_WINDOW_MIN * 60_000L) return false
            if (log.category == category && log.title == title && log.message == message) return true
        }
        return false
    }

    // 履歴を読み込む（履歴タブ用）
    fun loadHistory(context: Context): List<NotificationLog> {
        synchronized(historyLock) {
            return try {
                val file = File(context.filesDir, HISTORY_FILE)
                if (!file.exists()) emptyList()
                else {
                    val type = object : TypeToken<MutableList<NotificationLog>>() {}.type
                    Gson().fromJson(file.readText(), type) ?: emptyList()
                }
            } catch (e: Exception) { emptyList() }
        }
    }

    // 履歴をクリア
    fun clearHistory(context: Context) {
        synchronized(historyLock) {
            try { File(context.filesDir, HISTORY_FILE).delete() } catch (_: Exception) {}
        }
    }
}
