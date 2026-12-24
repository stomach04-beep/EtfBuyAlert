package com.example.etfbuyalert.pcscreen

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import com.example.etfbuyalert.MainViewModel
import com.example.etfbuyalert.NotificationHelper
import com.example.etfbuyalert.data.model.ChartPoint
import com.example.etfbuyalert.data.network.YahooFinanceClient
import com.example.etfbuyalert.data.repository.Settings
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.etfbuyalert.MainActivity
import com.example.etfbuyalert.ui.theme.ThemePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * 本物の MainActivity を PC 上で起動して画面を描く（2026-12-21。手本は NotiSweeper の同じ名前の試験）。
 * 見本データ（PcSample・全部架空）は試験の中だけの保存領域に入れる。スマホにも本物の Notion・Yahoo にも触らない。
 *
 *  1) application = Application::class … 本物の EtfBuyAlertApp（時刻の予約・取りこぼしの回収）を動かさない
 *  2) 画面を開くと裏の仕事が頼まれる → 試験用 WorkManager の工場で「何もせず成功」に差し替える
 *  3) Notion の鍵は空・グラフは今さっき保存した見本・それでも出る通信は使われていない宛先へ
 *  4) 株価の取得係は NoYahoo に差し替え、待たずに失敗させる
 * 更新・★・保存・テスト通知・全消去は押さない（★は Notion へ書きに行く）。
 * 試験に入っていない状態：全消去の確認・時刻を選ぶ窓・★の保存に失敗した知らせ・グラフの中の文字の判定（絵で見る）・
 * ウィジェット・通知。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, shadows = [NoYahoo::class], qualifiers = "ja-rJP-w360dp-h780dp-xxhdpi")
class PcScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** 明暗 × 文字の大きさ（1.15 は利用者のスマホ、1.3 は余裕を見た大きめ） */
    private data class Look(val dark: Boolean, val scale: Float) {
        val tag get() = (if (dark) "dark" else "light") + "_" + (scale * 100).toInt()
    }

    private val looks = listOf(false, true).flatMap { d -> listOf(1.0f, 1.15f, 1.3f).map { Look(d, it) } }

    /** 分かっていて許す疑い（「画面 疑い」の形・全部の見た目に効く）。増やすときは理由を書く。10件を超えたら試験か画面を作り直す */
    private val allowed = setOf<String>()

    /** 裏の仕事の代わり（何もせず成功で終わる） */
    class NoopWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result = Result.success()
    }

    @Before
    fun prepare() {
        forgetViewModelFactory()
        PcScreenKit.catchUpClock()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(object : WorkerFactory() {
                    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                        NoopWorker(appContext, workerParameters)
                })
                .build(),
        )
        battery(true)
        // 通知の許可を求める画面を出さない
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // 4) それでも出ていく通信は、使われていない宛先へ向けてすぐ失敗させる
        for (p in listOf("http", "https")) {
            System.setProperty("$p.proxyHost", "127.0.0.1")
            System.setProperty("$p.proxyPort", "9")
        }
    }

    /** 電池の最適化から除外済みか（未除外だと開いた瞬間に許可の画面へ飛ぶ） */
    private fun battery(exempted: Boolean) =
        shadowOf(context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .setIgnoringBatteryOptimizations(context.packageName, exempted)

    /**
     * AndroidViewModel の既定の工場は JVM に1個だけ作られ、最初に渡された Application を握り続ける。
     * 試験は1本ごとに Application と保存場所が替わるので、2本目以降の MainViewModel が前の試験の
     * 保存場所（見本の無い所）を読み、画面が「データがありません」になる（2026-12-18 バーゲン指標チェッカーで発見）。
     * 版で名前が変わるので、型が AndroidViewModelFactory の static をすべて空に戻す
     */
    private fun forgetViewModelFactory() {
        val factory = ViewModelProvider.AndroidViewModelFactory::class.java
        val holders = listOf(factory) + factory.declaredClasses.toList()
        for (holder in holders) for (f in holder.declaredFields) {
            if (java.lang.reflect.Modifier.isStatic(f.modifiers) && factory.isAssignableFrom(f.type)) {
                f.isAccessible = true
                f.set(null, null)
            }
        }
        // companion に置かれている版（static でない欄を Companion の1個が持つ）も空にする
        for (holder in factory.declaredClasses) {
            val companion = factory.declaredFields.firstOrNull { it.type == holder && java.lang.reflect.Modifier.isStatic(it.modifiers) }
                ?.apply { isAccessible = true }?.get(null) ?: continue
            for (f in holder.declaredFields) if (factory.isAssignableFrom(f.type) && !java.lang.reflect.Modifier.isStatic(f.modifiers)) {
                f.isAccessible = true
                f.set(companion, null)
            }
        }
    }

    /** 小窓は別の窓なので、共通部品の onRoot をその窓の一番外側へ向ける（手本は AppManager の同じ名前の部品） */
    private class WindowRule(private val base: ComposeTestRule, private val window: SemanticsMatcher) : ComposeTestRule by base {
        override fun onNode(matcher: SemanticsMatcher, useUnmergedTree: Boolean): SemanticsNodeInteraction =
            base.onNode(matcher.and(window), useUnmergedTree)
    }

    private val dialog = hasAnyDescendant(isDialog())

    // ---- 撮って調べる ----

    /**
     * 全部の見た目（明暗×文字の大きさ）で撮り、疑いをまとめて返す。
     * 画面は開いたときに保存データを読む＝ ready が出るまで待つ
     */
    private fun shootAll(
        screen: String,
        mustShow: List<String>,
        tall: Int = 780,
        waitMs: Long = 20_000,
        ready: String = mustShow.first(),
        window: SemanticsMatcher? = null,
        seed: () -> Unit,
        navigate: () -> Unit = {},
    ): List<String> = looks.flatMap { look ->
        RuntimeEnvironment.setQualifiers("+h${tall}dp")
        RuntimeEnvironment.setFontScale(look.scale)
        seed()
        ThemePrefs.set(context, if (look.dark) ThemePrefs.MODE_DARK else ThemePrefs.MODE_LIGHT)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val vm = ViewModelProvider(a)[MainViewModel::class.java]
                check(vm.getApplication<Application>() === a.application) { "ViewModel が前の試験の保存場所を見ている" }
            }
            rule.waitForIdle()
            waitText(ready, waitMs)
            navigate()
            // 先に撮る（狙った文字が無くて止まったときも、何が出ていたかを画像で見られる）
            val target = if (window == null) rule else WindowRule(rule, window)
            val bitmap = PcScreenKit.capture(target)
            PcScreenKit.save(bitmap, "${screen}_${look.tag}")
            PcScreenKit.requireTexts(rule, *mustShow.toTypedArray())
            val skip = { _: SemanticsNode -> false }
            val count = PcScreenKit.textCount(target, skip)
            assertTrue("文字を1つも調べていない：$screen ${look.tag}", count > 0)
            val bad = PcScreenKit.problems(target, bitmap, skip) + brokenNumbers(skip, target)
            println("PCTEXT ${screen}_${look.tag} 調べた文字=$count 疑い=$bad")
            bad.map { b -> "${screen}_${look.tag} $b" }
        }
    }

    /** 文字（部分一致）が画面に出るまで待つ。出なければそのまま進み、requireTexts が止める */
    private fun waitText(text: String, ms: Long) {
        runCatching {
            rule.waitUntil(ms) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
        rule.waitForIdle()
    }

    /** 数字の途中・数字と単位の間で行が折れている文字（共通の判定 CUT・SPLIT では見つからない） */
    private fun brokenNumbers(skip: (SemanticsNode) -> Boolean = { false }, target: ComposeTestRule = rule): List<String> {
        val found = mutableListOf<String>()
        PcScreenKit.eachText(target, skip) { _, r ->
            val t = r.layoutInput.text.text
            val broken = (0 until r.lineCount - 1).any { line ->
                val end = r.getLineEnd(line)
                // 長い説明文（60字超）の「1／件」は読めるので見ない。桁の途中（「12,3／45」）は長さに関係なく拾う
                val tail = if (t.length > 60) NUM_DIGIT else NUM_TAIL
                end in 1 until t.length && t[end - 1] in NUM_HEAD && t[end] in tail
            }
            if (broken) found += "NUMBREAK「$t」"
        }
        return found
    }

    private fun assertClean(all: List<String>) {
        val bad = all.filter {
            val key = it.replaceFirst(Regex("_(light|dark)_\\d+ "), " ")
            key !in allowed && "* " + key.substringAfter(' ') !in allowed
        }
        assertTrue("文字の欠け・読めない色の疑い：\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** 画面に置かれている部品だけ（横タブが先に作る隣のタブの同じ文字を掴まない） */
    private val placed = SemanticsMatcher("画面に置かれている") { it.layoutInfo.isPlaced }

    /** 文字を押す（縦に送れる中なら見える所まで送ってから） */
    private fun tap(text: String, sub: Boolean = false) {
        val node = rule.onAllNodesWithText(text, substring = sub).filter(placed).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    private fun desc(d: String) {
        rule.onNodeWithContentDescription(d).performClick()
        rule.waitForIdle()
    }

    // ---- 監視タブ（種別の絞り込みは保存した値で選ぶ） ----

    @Test
    fun watch_fired() = assertClean(
        shootAll("watch_fired", listOf("発火中", PcSample.LONG_NAME, "カードの見方"), tall = 3000, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context) }) { tap("カードの見方", sub = true) })

    /** 前回開いたときからゾーンが変わった印が全部の行に出る */
    @Test
    fun watch_changed() = assertClean(
        shootAll("watch_changed", listOf("前回 通常"), tall = 3000, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context, prevZones = "通常") }))

    /** 日本株＝古い値・7日超の取得失敗・桁の多い円。同期の失敗の帯も出す */
    @Test
    fun watch_jp_error() = assertClean(
        shootAll("watch_jp_error", listOf("（失敗）", "価格取得が7日以上失敗", "9997"), tall = 3000, ready = "見本化学工業",
            seed = { PcSample.fill(context, tab = Settings.TAB_JP, syncError = true) }))

    @Test
    fun watch_etf() = assertClean(
        shootAll("watch_etf", listOf("週足RSI 82.3"), tall = 1200, ready = "Leveraged",
            seed = { PcSample.fill(context, tab = Settings.TAB_ETF) }))

    /** 検知が無い種別（一番長い案内） */
    @Test
    fun watch_none() = assertClean(
        shootAll("watch_none", listOf("つるはし候補（テーマ過熱×出遅れ）の検知はいまありません"), tall = 1000, ready = "つるはし候補（テーマ",
            seed = { PcSample.fill(context, tab = Settings.TAB_PICKAXE, only = { it.lineMethod != "つるはし" }) }))

    /** 使い始め（銘柄が無い） */
    @Test
    fun watch_empty() = assertClean(
        shootAll("watch_empty", listOf("監視中の銘柄がありません", "未同期"), ready = "監視中の銘柄がありません",
            seed = { PcSample.fill(context, only = { false }) }))

    @Test
    fun search() = assertClean(
        shootAll("search", listOf("に一致"), tall = 2400, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context) }) { type("架空") })

    @Test
    fun search_none() = assertClean(
        shootAll("search_none", listOf("に一致する銘柄はありません"), tall = 1000, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context) }) { type("ありえない名前") })

    private fun type(text: String) {
        rule.onNode(hasSetTextAction()).performTextInput(text)
        rule.waitForIdle()
    }

    // ---- 履歴 ----

    @Test
    fun history() = assertClean(
        shootAll("history", listOf("ステージ変化", "設定チェック"), tall = 2400, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context) }) { tap("履歴"); waitText("設定チェック", 5_000) })

    @Test
    fun history_empty() = assertClean(
        shootAll("history_empty", listOf("通知履歴はまだありません"), ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context, history = false) }) { tap("履歴") })

    /** 確認のつまみを、溝の幅の to の割合の所まで滑らせる（1f で右端） */
    private fun slide(to: Float) {
        rule.onNodeWithContentDescription("滑らせて削除", substring = true).performTouchInput {
            swipe(Offset(30.dp.toPx(), centerY), Offset(width * to - 1f, centerY), 400)
        }
        rule.waitForIdle()
    }

    /** 履歴を消す前の確認 */
    @Test
    fun dialog_clear_history() = assertClean(
        shootAll("dialog_clear_history", listOf("通知履歴をクリア", "すべての種類", "滑らせて削除", "キャンセル"),
            ready = PcSample.LONG_NAME, window = dialog,
            seed = { PcSample.fill(context) }) { tap("履歴"); waitText("設定チェック", 5_000); tap("クリア") })

    /** クリアを押しただけ・キャンセル・途中まででは消えず、右端まで滑らせたときだけ消える */
    @Test
    fun clear_history_needs_full_slide() {
        PcSample.fill(context)
        val before = NotificationHelper.loadHistory(context).size
        assertTrue("見本の履歴が無い", before > 0)
        ActivityScenario.launch(MainActivity::class.java).use {
            waitText(PcSample.LONG_NAME, 20_000)
            tap("履歴"); waitText("設定チェック", 5_000); tap("クリア")
            assertEquals(before, NotificationHelper.loadHistory(context).size)
            tap("キャンセル")
            assertEquals(before, NotificationHelper.loadHistory(context).size)
            tap("クリア"); slide(0.5f)
            assertEquals(before, NotificationHelper.loadHistory(context).size)
            slide(1f)
            assertEquals(0, NotificationHelper.loadHistory(context).size)
            PcScreenKit.requireTexts(rule, "通知履歴はまだありません")
        }
    }

    // ---- 詳細 ----

    @Test
    fun detail_us() = assertClean(
        shootAll("detail_us", listOf("順張り(上抜け)", "長押ししてから"), tall = 1000, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context); PcSample.chart(context, PcSample.US, 1300.0) }) {
            tap(PcSample.LONG_NAME); waitText("長押ししてから", 5_000)
        })

    /** 桁の多い円・4日前の値 */
    @Test
    fun detail_jp() = assertClean(
        shootAll("detail_jp", listOf("買い増し(深押し)", "日前の値"), tall = 1000, ready = "架空精密機器",
            seed = { PcSample.fill(context, tab = Settings.TAB_JP); PcSample.chart(context, PcSample.JP, 13_000.0) }) {
            tap("架空精密機器", sub = true); waitText("長押ししてから", 5_000)
        })

    /** グラフが取れなかった・7日超の古い値 */
    @Test
    fun detail_failed() = assertClean(
        shootAll("detail_failed", listOf("チャートを取得できませんでした"), tall = 2200, ready = "見本化学工業",
            seed = { NoYahoo.calls.set(0); PcSample.fill(context, tab = Settings.TAB_JP) }) {
            tap("見本化学工業"); waitText("チャートを取得できませんでした", 30_000)
            assertTrue("差し替えた取得係が使われていない", NoYahoo.calls.get() > 0)
        })

    // ---- 設定 ----

    /** 抜けの警告・電池が未除外・消した種類（該当0銘柄）も残る形 */
    @Test
    fun settings() = assertClean(
        shootAll("settings", listOf("監視設定に抜けがあります", "未除外です", "（0銘柄）"), tall = 4200, ready = PcSample.LONG_NAME,
            seed = { battery(false); PcSample.fill(context, muted = setOf("宇宙防衛テーマ")) }) { desc("設定") })

    /** 抜けなし・除外済み */
    @Test
    fun settings_ok() = assertClean(
        shootAll("settings_ok", listOf("監視設定の抜けはありません", "除外済みです"), tall = 4200, ready = PcSample.LONG_NAME,
            seed = { PcSample.fill(context, only = { it.pageId != "p8" }) }) { desc("設定") })

    /** スマホと同じ字体で描けているか（確かめ方は共通部品にある） */
    @Test
    fun uses_phone_font() = assertEquals(emptyList<String>(), PcScreenKit.phoneFontProblems())

    // ---- 陽性対照：わざと壊した見本を見つけられるか、正しい見本を見逃してよいか ----

    @Test
    fun control_finds_broken_texts() {
        PcSample.fill(context)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    Column(Modifier.background(Color.White)) {
                        Text("ソーシャル", Modifier.width(40.dp), fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text("256件", Modifier.width(30.dp), fontSize = 14.sp)
                        Text("横に切れる金額", Modifier.width(60.dp), fontSize = 14.sp, softWrap = false)
                        Text("下が切れる文字", Modifier.height(8.dp), fontSize = 14.sp)
                        Text("地に溶けた文字", color = Color(0xFFE0E0E0), fontSize = 14.sp)
                        Text("▲+1,234,567円", Modifier.width(50.dp), fontSize = 14.sp)
                        // 重ねて置く箱に2行を入れた見本（縦に並べる枠を忘れた形）
                        Box { Text("重なる上の行", fontSize = 14.sp); Text("重なる下の行", fontSize = 14.sp) }
                        // 正しい見本。これが当たったら見つけすぎ
                        Text("正しい1行", fontSize = 14.sp)
                        Text("累計の説明 12,345円", Modifier.width(90.dp), fontSize = 14.sp)
                    }
                }
            }
            rule.waitForIdle()
            val bitmap = PcScreenKit.capture(rule)
            PcScreenKit.save(bitmap, "control")
            val found = (PcScreenKit.problems(rule, bitmap) + brokenNumbers()).map { it.substringBefore("」") + "」" }.sorted()
            println("PCCONTROL $found")
            assertEquals(
                listOf("CUT「ソーシャル」", "CUT「下が切れる文字」", "CUT「横に切れる金額」", "NUMBREAK「256件」", "NUMBREAK「▲+1,234,567円」",
                    "OVERLAP「重なる上の行」", "PALE「地に溶けた文字」", "SPLIT「256件」").sorted(),
                found.filterNot { it == "PALE「下が切れる文字」" },
            )
        }
    }

    private companion object {
        /** 行の最後がこの字で、次の行の頭が NUM_TAIL なら、数字の途中で折れている */
        val NUM_HEAD = "0123456789,.▲▼+-−±".toSet()
        val NUM_DIGIT = "0123456789,.".toSet()
        val NUM_TAIL = "0123456789,.円%％件本日回票億倍pt銘分時".toSet()
    }
}

/**
 * 株価の取得係の代わり。本物は失敗のたびに 0.8秒→1.6秒→2.4秒 待って取り直すので、失敗の画面を6枚撮るだけで約30秒かかっていた（2026-12-22）。
 * 待たずに「取れなかった」を返す。失敗した後の画面の動きは本物のコードを通る
 */
@Implements(value = YahooFinanceClient::class, isInAndroidSdk = false)
class NoYahoo {
    @Implementation
    fun fetchQuote(ticker: String): YahooFinanceClient.Quote? = failed()

    @Implementation
    fun fetchHistory(ticker: String, range: String): List<ChartPoint>? = failed()

    @Implementation
    fun fetchWeeklyCloses(ticker: String): List<ChartPoint>? = failed()

    private fun <T> failed(): T? {
        calls.incrementAndGet()
        return null
    }

    companion object {
        /** 呼ばれた回数（差し替えが効いているかを試験で確かめる） */
        val calls = java.util.concurrent.atomic.AtomicInteger()
    }
}
