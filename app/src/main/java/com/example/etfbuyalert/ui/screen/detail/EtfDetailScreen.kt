package com.example.etfbuyalert.ui.screen.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.etfbuyalert.data.model.ChartSeries
import com.example.etfbuyalert.data.model.EtfState
import com.example.etfbuyalert.domain.AlertEngine
import com.example.etfbuyalert.domain.Freshness
import com.example.etfbuyalert.domain.Money
import com.example.etfbuyalert.ui.changeColor
import com.example.etfbuyalert.ui.kit.Fmt
import com.example.etfbuyalert.ui.kit.Panel
import com.example.etfbuyalert.ui.kit.ScreenHeader
import com.example.etfbuyalert.ui.kit.Sem
import com.example.etfbuyalert.ui.kit.Tone
import com.example.etfbuyalert.ui.kit.num
import com.example.etfbuyalert.ui.kit.scrubIndex
import java.time.Instant
import java.time.ZoneId

// ラインの色（チャートと凡例で共通＝DRY）。
// 2026-10-23 表示の決まり UiKit：直書きの緑・赤・青をやめ、意味の色に寄せる。
//  ・押し目／深押し＝買いの合図なので primary 1色（深押しは少し薄くして区別。線の横の「押」「深」でも分かる）
//  ・損切り＝危険（赤はここだけ）／順張り＝情報（青）／価格の線＝本文色
// 明暗の切替に追従させるため、Composable の中で引いて描画側へ渡す
private data class LineColors(
    val dip: Color,
    val deep: Color,
    val breakout: Color,
    val stop: Color,
    val price: Color,
    val axisLabel: Color,
)

@Composable
private fun lineColors(): LineColors {
    val primary = MaterialTheme.colorScheme.primary
    return LineColors(
        dip = primary,
        deep = primary.copy(alpha = 0.6f),
        breakout = Sem.fg(Tone.INFO),
        stop = Sem.fg(Tone.CRIT),
        price = MaterialTheme.colorScheme.onSurface,
        axisLabel = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EtfDetailScreen(
    state: EtfState?,
    chart: ChartSeries?,
    chartLoading: Boolean,
    range: String,
    onRangeChange: (String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    if (state == null) {
        // 想定外（一覧から消えた等）。戻る。
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val colors = lineColors()

    // 2026-10-25 APP_RULES.md A1：TopAppBar をやめ ScreenHeader＋戻る矢印に（1行・下の線は ScreenHeader が引く）。
    // システムのバーの余白は外側（AppNavigation）の Scaffold が1回だけ入れる
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "${state.ticker} チャート", onBack = onBack)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 銘柄名・現在値
            Text(state.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // 鮮度ガード：7日超の古い価格は「現在値」として出さない（判定・文言はdomain.Freshnessが単一の真実の源）
            if (Freshness.isInvalid(state.asOf)) {
                // 赤は損切り専用にするため警戒の色（2026-10-23 表示の決まり UiKit）
                Text(Freshness.INVALID_TEXT, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    color = Sem.fg(Tone.WARN))
            } else Row(verticalAlignment = Alignment.Bottom) {
                // この画面の主役の数字（等幅・桁区切りは Money が単一定義）
                Text(Money.format(state.ticker, state.price), fontWeight = FontWeight.Bold, fontSize = 24.sp,
                    style = TextStyle.Default.num())
                // 3日超は「（◯日前の値）」を添えて、最新値と誤解させない
                val staleNote = Freshness.staleSuffix(state.asOf)
                if (staleNote.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    Text(staleNote, fontSize = 12.sp, color = Sem.fg(Tone.WARN),
                        modifier = Modifier.padding(bottom = 3.dp))
                }
                Spacer(Modifier.width(8.dp))
                if (state.previousClose != null && state.price != null && state.previousClose != 0.0) {
                    val diff = (state.price - state.previousClose) / state.previousClose * 100.0
                    // 前日比は ▲▼ の記号と色（＋＝赤・−＝青。2026-10-25 APP_RULES.md B3。色は changeColor の1か所で決める）。
                    // Fmt.change は 0 のとき「変わらず」なので % を付けない
                    val delta = Fmt.change(diff, 2)
                    Text("前日比 " + if (diff == 0.0) delta else "$delta%", fontSize = 12.sp,
                        style = TextStyle.Default.num(),
                        color = changeColor(diff),
                        modifier = Modifier.padding(bottom = 3.dp))
                }
            }

            // 期間切替（上場来＝Yahooのmax。長期は週足で表示）
            val ranges = listOf("3mo" to "3ヶ月", "6mo" to "6ヶ月", "1y" to "1年", "5y" to "5年", "max" to "上場来")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ranges.forEach { (value, label) ->
                    FilterChip(selected = range == value, onClick = { onRangeChange(value) },
                        label = { Text(label) })
                }
            }

            // チャート本体（2026-10-23 表示の決まり UiKit：Card の1段上の地をやめ、影・枠なしの面 Panel に）
            // v1.40：グラフを長押ししてからなぞると、その日の終値を読める（UiKit 19 の scrubIndex）。
            // 期間を切り替えたら（chart が替わったら）なぞり中の位置は捨てる
            var scrub by remember(chart) { mutableStateOf<Int?>(null) }
            val canDraw = chart != null && chart.points.size >= 2
            Panel(modifier = Modifier.fillMaxWidth()) {
              Column(Modifier.fillMaxWidth()) {
                // v1.40：なぞっている所の「日付　値」（なぞっていないときは使い方の一言）。
                // 高さを固定して、表示が替わっても下のグラフが上下に動かないようにする
                // （読み込み中・取得失敗でも24dpの行は残し、凡例より下が読み込みのたびに跳ねないようにする）
                // v1.48：高さは文字の大きさに合わせて伸ばす（24dp固定だと文字1.15倍から下が欠けた）
                Box(
                    Modifier.fillMaxWidth().height(with(LocalDensity.current) { 26.sp.toDp() }).padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (canDraw && chart != null) {
                        val i = scrub?.takeIf { it in chart.points.indices }
                        if (i == null) {
                            Text("長押ししてから横になぞると値が出ます", fontSize = 12.sp, lineHeight = 20.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            val pt = chart.points[i]
                            Text("${fmtDate(pt.t)}　${Money.format(state.ticker, pt.close)}",
                                fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                                style = TextStyle.Default.num(), maxLines = 1)
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().height(280.dp).padding(8.dp), contentAlignment = Alignment.Center) {
                    when {
                        canDraw && chart != null ->
                            PriceChart(chart, state, colors, scrub) { scrub = it }
                        chartLoading ->
                            CircularProgressIndicator()
                        else ->
                            Text("チャートを取得できませんでした", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
              }
            }

            // 凡例
            Legend(state, colors)

            // ラインの値一覧（面 Panel で区切る）
            Panel(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // 通貨判定のためティッカーを引き回す
                    LineValue(state.ticker, "買い時(押し目)", state.dipPrice, colors.dip)
                    LineValue(state.ticker, "買い増し(深押し)", state.deepDipPrice, colors.deep)
                    LineValue(state.ticker, "順張り(上抜け)", state.breakoutPrice, colors.breakout)
                    LineValue(state.ticker, "損切り", state.stopLossPrice, colors.stop)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// 右側のライン値ラベル（押・深・順・損）の余白（px）。描画と「なぞる範囲」で同じ値を使う（v1.40：1か所に定義）
private const val CHART_RIGHT_PAD_PX = 96f

// 価格チャート（折れ線＋各ラインの水平線）
// v1.40：scrub＝なぞっている点の番号（null＝なぞっていない）。onScrub へ指の位置の点の番号を返す
@Composable
private fun PriceChart(
    chart: ChartSeries,
    state: EtfState,
    colors: LineColors,
    scrub: Int?,
    onScrub: (Int?) -> Unit
) {
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    // 軸ラベルの色（直書きの LTGRAY だとライトテーマで読めないため補足色に）
    val axisArgb = colors.axisLabel.toArgb()
    // v1.40：なぞったときの縦線の色（補足色の60%）
    val guide = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    // v1.40：なぞる範囲＝折れ線の描かれている幅（右のラベル余白を除く）。scrubIndex は受け取った幅を
    // 左端〜右端の等間隔とみなすので、余白を外した箱に付けると下の x(i) と点の位置がそろう
    val rightPadDp = with(LocalDensity.current) { CHART_RIGHT_PAD_PX.toDp() }
    // scrubIndex は点の数が同じ間は最初の関数を持ち続けるので、いつも最新の onScrub を呼ぶようにする
    // （同じ点の数のまま chart が取り直されると、古い状態へ書いてしまうのを防ぐ）
    val onScrubLatest by rememberUpdatedState(onScrub)

    Box(Modifier.fillMaxSize()) {
    Canvas(Modifier.fillMaxSize()) {
        val pts = chart.points
        val closes = pts.map { it.close }
        // Y範囲：短期は売買ラインも含めて全部収める。長期(5年・上場来)はライン値を外し、
        // 価格カーブが潰れないようにする（短期ラインは長期では意味が薄いため）。
        val longRange = chart.range == "5y" || chart.range == "max"
        val candidates = ArrayList<Double>(closes)
        if (!longRange) {
            state.dipPrice?.let { candidates.add(it) }
            state.deepDipPrice?.let { candidates.add(it) }
            state.breakoutPrice?.let { candidates.add(it) }
            state.stopLossPrice?.let { candidates.add(it) }
        }
        var minV = candidates.minOrNull() ?: 0.0
        var maxV = candidates.maxOrNull() ?: 1.0
        if (maxV == minV) { maxV += 1; minV -= 1 }
        val padV = (maxV - minV) * 0.06
        minV -= padV; maxV += padV

        val leftPad = 0f
        val rightPad = CHART_RIGHT_PAD_PX   // 右側にライン値ラベルの余白
        // v1.48：グラフの中の文字は画面の文字の設定に合わせる（24px固定は約8spで小さすぎた）
        val axisText = 10.sp.toPx()
        // 最大値は上の線の上・最小値は下の線の下に置く（線の内側だと売買ラインの破線が文字に重なる）
        val topPad = axisText + 8f
        val bottomPad = axisText * 2.2f + 10f  // 下に最小値と日付の2行
        val w = size.width - leftPad - rightPad
        val h = size.height - topPad - bottomPad

        fun x(i: Int) = leftPad + w * i / (pts.size - 1).coerceAtLeast(1)
        fun y(v: Double) = topPad + (h * (maxV - v) / (maxV - minV)).toFloat()

        // 水平の補助線（最大・最小）
        drawLine(gridColor, Offset(leftPad, topPad), Offset(leftPad + w, topPad), 1f)
        drawLine(gridColor, Offset(leftPad, topPad + h), Offset(leftPad + w, topPad + h), 1f)

        // 各ラインの水平線（破線）
        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
        fun hline(v: Double?, c: Color, label: String) {
            if (v == null || v < minV || v > maxV) return
            val yy = y(v)
            drawLine(c, Offset(leftPad, yy), Offset(leftPad + w, yy), 2f, pathEffect = dash)
            drawContext.canvas.nativeCanvas.apply {
                val p = android.graphics.Paint().apply {
                    color = c.toArgb()
                    textSize = 11.sp.toPx(); isAntiAlias = true
                }
                drawText(label, leftPad + w + 6f, yy + 9f, p)
            }
        }
        hline(state.dipPrice, colors.dip, "押" )
        hline(state.deepDipPrice, colors.deep, "深")
        hline(state.breakoutPrice, colors.breakout, "順")
        hline(state.stopLossPrice, colors.stop, "損")

        // 価格の折れ線
        val path = Path()
        pts.forEachIndexed { i, pt ->
            val px = x(i); val py = y(pt.close)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, colors.price, style = Stroke(width = 3f))

        // 直近の点に丸
        val lastX = x(pts.size - 1); val lastY = y(pts.last().close)
        drawCircle(colors.price, 6f, Offset(lastX, lastY))

        // 軸ラベル（最大・最小・日付）
        drawContext.canvas.nativeCanvas.apply {
            val tp = android.graphics.Paint().apply {
                color = axisArgb; textSize = axisText; isAntiAlias = true
            }
            // Y軸ラベルも通貨対応（円建ては桁が大きいがそのまま表示）
            drawText(Money.format(state.ticker, maxV), leftPad + 4f, topPad - 6f, tp)
            drawText(Money.format(state.ticker, minV), leftPad + 4f, topPad + h + axisText, tp)
            drawText(fmtDate(pts.first().t), leftPad + 4f, size.height - 4f, tp)
            val endLabel = fmtDate(pts.last().t)
            drawText(endLabel, leftPad + w - tp.measureText(endLabel), size.height - 4f, tp)
        }

        // v1.40：なぞっている点に縦線（補足色60%・1dp）と点（線の色・半径5dp）。なぞっていないときは何も足さない
        val si = scrub
        if (si != null && si in pts.indices) {
            val sx = x(si)
            drawLine(guide, Offset(sx, topPad), Offset(sx, topPad + h), strokeWidth = 1.dp.toPx())
            drawCircle(colors.price, radius = 5.dp.toPx(), center = Offset(sx, y(pts[si].close)))
        }
    }
    // v1.40：長押し→なぞる指を受ける透明な箱（折れ線の幅だけ）。見た目は何も描かない
    Box(Modifier.fillMaxSize().padding(end = rightPadDp).scrubIndex(count = chart.points.size) { onScrubLatest(it) })
    }
}

// v1.48：5つ並ぶので、入りきらなければ次の行へ送る
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(state: EtfState, colors: LineColors) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LegendDot("価格", colors.price)
        if (state.dipPrice != null) LegendDot("押し目", colors.dip)
        if (state.deepDipPrice != null) LegendDot("深押し", colors.deep)
        if (state.breakoutPrice != null) LegendDot("順張り", colors.breakout)
        if (state.stopLossPrice != null) LegendDot("損切り", colors.stop)
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).padding(0.dp)) {
            Canvas(Modifier.fillMaxSize()) { drawCircle(color) }
        }
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 12.sp)
    }
}

// ticker は通貨（円/ドル）判定用
@Composable
private fun LineValue(ticker: String, label: String, v: Double?, color: Color) {
    // 左のラベル側に weight を付け、右の値（右寄せ・等幅数字）が押し出されないようにする
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp)) { Canvas(Modifier.fillMaxSize()) { drawCircle(color) } }
            Spacer(Modifier.width(6.dp))
            Text(label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(Money.format(ticker, v), fontSize = 14.sp, fontWeight = FontWeight.Bold,
            style = TextStyle.Default.num())
    }
}

// チャートの日付ラベル。2026-10-23 表示の決まり UiKit：書き方を Fmt.date に統一（今年 10/22(水)／以前 2025/3/4）
private fun fmtDate(epochSec: Long): String =
    Fmt.date(Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).toLocalDate())
