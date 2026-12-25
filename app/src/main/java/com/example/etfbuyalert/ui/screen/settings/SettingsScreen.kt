package com.example.etfbuyalert.ui.screen.settings

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.etfbuyalert.R
import com.example.etfbuyalert.ui.MarkedText
import com.example.etfbuyalert.ui.NoBreak
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.data.repository.Settings
import com.example.etfbuyalert.domain.HealthCheck
import com.example.etfbuyalert.domain.NotifyGroup
import com.example.etfbuyalert.ui.kit.ScreenHeader
import com.example.etfbuyalert.ui.kit.SwipeToConfirm
import com.example.etfbuyalert.ui.kit.TabOrderCard
import com.example.etfbuyalert.ui.navigation.MAIN_TABS
import com.example.etfbuyalert.ui.theme.ThemePrefs

// 設定画面（2026-10-25 APP_RULES.md A5：タブから外し、主画面の見出し右の歯車から開く）
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    notionToken: String,
    notionDb: String,
    intervalMin: Int,
    morningHour: Int,
    morningMin: Int,
    notifyDip: Boolean,
    notifyStop: Boolean,
    notifyBreakout: Boolean,
    notifyMorning: Boolean,
    notifyZoneChange: Boolean,
    // 監視中の全銘柄。健全性チェック（F1）のバナーをここから毎回計算する。
    // 件数を別に保存すると画面と実データがズレるので、状態そのものを受け取る（DRY）
    etfStates: List<EtfState>,
    onNotionTokenChange: (String) -> Unit,
    onNotionDbChange: (String) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onMorningTimeChange: (Int, Int) -> Unit,
    onNotifyDipToggle: (Boolean) -> Unit,
    onNotifyStopToggle: (Boolean) -> Unit,
    onNotifyBreakoutToggle: (Boolean) -> Unit,
    onNotifyMorningToggle: (Boolean) -> Unit,
    onNotifyZoneChangeToggle: (Boolean) -> Unit,
    onTestNotification: () -> Unit,
    onClearData: () -> Unit,
    // 戻る矢印・端末の戻るで主画面（直前のタブ）へ戻る
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scroll = rememberScrollState()

    // 入力中の一時状態（フォーカスが外れたら確定保存）
    var tokenInput by remember(notionToken) { mutableStateOf(notionToken) }
    var dbInput by remember(notionDb) { mutableStateOf(notionDb) }
    var tokenVisible by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    // 2026-10-25 APP_RULES.md A5：歯車から開く1段深い画面。端末の戻るでも直前のタブへ戻す
    BackHandler { onBack() }

    // 2026-10-25 APP_RULES.md A1・A5：TopAppBar をやめ ScreenHeader＋戻る矢印に（下の線は ScreenHeader が引く）。
    // システムのバーの余白は外側（AppNavigation）の Scaffold が1回だけ入れる
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "設定", onBack = onBack)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // ===== 監視設定の健全性チェック（F1）=====
            // 「保有中なのに損切りラインが空」「ラインが1本も無い」＝その銘柄だけ
            // 静かに監視されない状態を、設定を開いたときに必ず目に入る位置で知らせる
            HealthBanner(etfStates)

            // ===== Notion連携 =====
            Section("Notion連携") {
                Text(
                    "Notionの「内部インテグレーション」トークンを入力し、" +
                    "「投資ウォッチリスト」DBにそのインテグレーションを接続してください。" +
                    "アプリ監視＝ONの銘柄が同期されます。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text("Notionトークン (secret_...)") },
                    singleLine = true,
                    visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    // 鍵を予測変換に覚えさせない（LESSON-403）
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        IconButton(onClick = { tokenVisible = !tokenVisible }) {
                            Icon(
                                if (tokenVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = "表示切替"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = dbInput,
                    onValueChange = { dbInput = it },
                    label = { Text("データベースID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        onNotionTokenChange(tokenInput)
                        onNotionDbChange(dbInput)
                    },
                    modifier = Modifier.align(Alignment.End)
                ) { Text("保存") }
            }

            // ===== チェック間隔 =====
            Section("価格チェック間隔") {
                Text("この間隔ごとに価格を取得し、ライン到達を判定します。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val options = listOf(30 to "30分", 60 to "1時間", 120 to "2時間", 240 to "4時間")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (min, label) ->
                        FilterChip(
                            selected = intervalMin == min,
                            onClick = { onIntervalChange(min) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            // ===== 電池最適化の除外（時間どおりに動かすための必須設定）=====
            BatteryOptimizationSection()

            // ===== 毎朝サマリ時刻 =====
            Section("毎朝サマリの時刻") {
                Text("米国市場が閉じたあとの確認に。指定時刻に全監視ETFの終値と各ラインまでの距離を1通で通知します。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    Modifier.fillMaxWidth().clickable {
                        TimePickerDialog(ctx, { _, h, m -> onMorningTimeChange(h, m) },
                            morningHour, morningMin, true).show()
                    }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("通知時刻")
                    Text(String.format("%02d:%02d", morningHour, morningMin), fontWeight = FontWeight.Bold)
                }
            }

            // ===== 通知ON/OFF =====
            Section("通知の種類") {
                ToggleRow("押し目・深押し到達", "買い時ラインまで下がったら通知", notifyDip, onNotifyDipToggle)
                ToggleRow("損切りライン割れ", "保有中の銘柄が損切り価格を割れたら警告", notifyStop, onNotifyStopToggle)
                ToggleRow("順張りライン突破", "上抜けの追加検討ラインを超えたら通知", notifyBreakout, onNotifyBreakoutToggle)
                ToggleRow("ステージ変化", "通常/押し目/深押し/順張り/損切りの段階が切り替わったら通知", notifyZoneChange, onNotifyZoneChangeToggle)
                ToggleRow("毎朝サマリ", "毎朝の値まとめ通知", notifyMorning, onNotifyMorningToggle)
                OutlinedButton(onClick = onTestNotification, modifier = Modifier.padding(top = 4.dp)) {
                    Text("テスト通知を送る")
                }
            }

            // ===== グループ別の通知（v1.36）=====
            NotifyGroupSection(etfStates)

            // ===== テーマ =====
            Section("テーマ") {
                var mode by remember { mutableStateOf(ThemePrefs.get(ctx)) }
                val modes = listOf(
                    ThemePrefs.MODE_SYSTEM to "システムに従う",
                    ThemePrefs.MODE_LIGHT to "ライト",
                    ThemePrefs.MODE_DARK to "ダーク"
                )
                modes.forEach { (value, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            mode = value; ThemePrefs.set(ctx, value)
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = mode == value, onClick = {
                            mode = value; ThemePrefs.set(ctx, value)
                        })
                        Spacer(Modifier.width(8.dp))
                        Text(label)
                    }
                }
            }

            // ===== データ =====
            Section("データ") {
                OutlinedButton(
                    onClick = { showClearDialog = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("監視データ・通知履歴を全消去") }
            }

            // ===== 主画面の横タブの並び順（2026-12-13 v1.46・APP_RULES.md A9）=====
            TabOrderCard("main", MAIN_TABS)

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("全消去しますか？") },
            text = {
                Column {
                    Text("監視中ETFのキャッシュと通知履歴を消去します。次回の同期でNotionから再取得されます。")
                    Spacer(Modifier.height(12.dp))
                    // 通知履歴は取り消せないので、押し間違いで消えないよう「右端まで滑らせたときだけ」実行する
                    SwipeToConfirm(text = "滑らせて全消去", onConfirm = { onClearData(); showClearDialog = false })
                }
            },
            // 消去ボタンは置かない（実行は上のスワイプ確定だけ）
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("キャンセル") } }
        )
    }
}

/**
 * 監視設定の健全性バナー（F1）。
 *
 * 判定・文言とも domain.HealthCheck が単一の真実の源で、週1回の通知と同じ結果を出す
 * （画面とお知らせで数が食い違うと、どちらが本当か分からなくなる）。
 * 問題が無いときは1行だけ出す＝「チェックが動いている」ことも見えるようにする。
 */
@Composable
private fun HealthBanner(states: List<EtfState>) {
    // 監視が0件のとき（初回・全消去後）は判定材料が無いので何も出さない
    if (states.isEmpty()) return
    val report = remember(states) { HealthCheck.inspect(states) }
    if (!report.hasIssue) {
        MarkedText(
            R.drawable.ic_ill_check,
            "監視設定の抜けはありません（${states.size}銘柄を点検）",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.primary
        )
        return
    }
    val message = HealthCheck.message(report) ?: return
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "⚠ 監視設定に抜けがあります" + NoBreak.keep("（${report.total}件）"),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                message,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

/**
 * 電池最適化の除外セクション。
 *
 * 除外していないと、Android の省電力（Doze）が価格チェックを何時間も後回しにする。
 * 2026-08-16に実機ログで測ったところ最大13時間24分チェックが飛んでおり、
 * 東京市場の立会時間が丸ごと抜けた日もあった（他の自作アプリは除外済みで定刻に動いていた）。
 * 状態を毎回画面に出し、未除外ならその場でシステムのダイアログを出せるようにする。
 */
@Composable
private fun BatteryOptimizationSection() {
    val ctx = LocalContext.current
    // 画面に戻ってきたとき（設定から帰還時）に状態を読み直すためのきっかけ
    var refreshKey by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val exempted = remember(refreshKey) {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    Section("電池最適化の除外") {
        if (exempted) {
            MarkedText(R.drawable.ic_ill_check, "除外済みです。価格チェックが設定した間隔どおりに動きます。",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        } else {
            Text("⚠ 未除外です。このままでは端末の省電力機能が価格チェックを数時間後回しにし、" +
                    "ライン到達の通知が遅れます（実測で最大13時間の空白）。",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            Button(onClick = {
                // 「制限しない」を選ぶダイアログを直接出す。端末が拒否したら設定一覧へ誘導
                val direct = Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${ctx.packageName}")
                )
                try {
                    ctx.startActivity(direct)
                } catch (e: Exception) {
                    try {
                        ctx.startActivity(
                            Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        )
                    } catch (_: Exception) { }
                }
            }) { Text("電池最適化から除外する") }
        }
    }
}

/**
 * 通知グループごとのオンオフ（v1.36）。
 *
 * 一覧は監視中の銘柄から毎回作る（NotifyGroup.countsOf）＝語彙をここに固定で持たない。
 * Notionの「通知グループ」列に新しい名前を入れれば、次の同期で自動的にスイッチが増える（既定オン）。
 * 保存は Settings（端末内）に直接書く。判定は通知の全出口で NotifyGroup.shouldNotify が読む。
 */
@Composable
private fun NotifyGroupSection(states: List<EtfState>) {
    val ctx = LocalContext.current
    // 監視0件（初回・全消去後）は並べるものが無い
    if (states.isEmpty()) return
    val counts = remember(states) { NotifyGroup.countsOf(states) }
    var muted by remember { mutableStateOf(Settings.mutedGroups(ctx)) }
    Section("グループ別の通知") {
        Text(
            "銘柄の型（タグ）ごとに通知を止められます。オフでもライン到達の判定は続け、" +
                "一覧の表示も変わりません。保有中の銘柄の損切り・売り時・過熱利確・ニュース警告はオフでも鳴ります。" +
                "グループはNotionの「通知グループ」列で手で付け替えられます（空なら自動で決まります）。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // オフのまま該当0件になったグループも末尾に残す（消えるとオンに戻せず、
        // 次に新しい行が登録されたときの知らせが黙って落ちる）
        val zero = muted.filter { m -> counts.none { it.first == m } }.sorted().map { it to 0 }
        (counts + zero).forEach { (group, n) ->
            ToggleRow(
                title = "$group（${n}銘柄）",
                subtitle = NotifyGroup.describe(group),
                checked = group !in muted,
                onToggle = { on ->
                    Settings.setGroupMuted(ctx, group, muted = !on)
                    muted = Settings.mutedGroups(ctx)   // 保存した値を読み直して画面とずらさない
                }
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))   // v1.48：説明文の終わりがスイッチにくっつかないように
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}
