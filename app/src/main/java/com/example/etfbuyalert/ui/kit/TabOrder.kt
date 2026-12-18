package com.example.etfbuyalert.ui.kit

// 横タブの並び順を利用者が入れ替えられるようにする共通部品（2026-12-13 作成・APP_RULES.md A9）。
// 原本は AndroidStudioProjects\_shared\TabOrder.kt.template。アプリ側の写しを直接直さない
// （直すなら原本を直して _shared\distribute_tab_order.py で配り直す。lesson_lint の SHARED-COPY が見張る）。
//
// UiKit.kt とは別のファイルにしてある：UiKit はアプリごとに版が違い、配り直すと見た目の変更まで付いてくるため。
// この部品は ScreenTabs にも TabRow の直書きにも使えるよう、「並び順を返すだけ」の作りにしてある。
//
// 使い方（VBA でいうと、元の番号の配列を並べ替えた「索引の配列」を持つイメージ）：
//   val order = rememberTabOrder("main", MAIN_TABS)          // 表示の位置 → 元の番号
//   ScreenTabs(order.map { MAIN_TABS[it] }, pager.currentPage) { ... }
//   HorizontalPager(pager, key = { order[it] }) { page -> when (order[page]) { 0 -> ... } }
//   KeepTabOnReorder(pager, order)                           // 並べ替えた後も同じタブを開いたままにする
//   特定のタブへ飛ぶ所は pager.scrollToPage(order.indexOf(元の番号))
// 設定画面には TabOrderCard("main", MAIN_TABS) を置く。
// タブの列を TabOrderLongPress("main", MAIN_TABS) { ScreenTabs(...) } で包むと、タブを長押しして
// そのまま左右に動かしても並べ替えられる（2026-12-13 追加・等分の列だけ。入口は設定と長押しの2つ）。

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * 並び順の保存と読み出し。保存するのは「タブの名前（固定の目印）の並び」で、番号ではない。
 * 番号で保存すると、アプリの更新でタブが増えた・減ったときに別のタブとずれるため。
 */
object TabOrder {
    // 保存先のファイル名。設定の控え（SettingsBackup）に入れるなら、このファイル名を足す
    const val PREFS = "tab_order"

    // 名前の区切り（タブ名に出てこない文字）
    private const val SEP = "\u001F"

    // タブ列を TabOrderLongPress で包んだ画面の名前（設定のカードが「長押しでも動かせます」を出すかの目印）。
    // 主画面は設定画面より先に描かれるので、設定を開く頃には入っている
    val dragScreens: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 保存してあった並びを、今のタブの一覧に合わせて整える（画面にも端末にも触らない純粋な計算）。
     * ・今は無い名前（消した・改名したタブ）は捨てる。重複も捨てる
     * ・保存に無い名前（新しく増えたタブ）は、既定の並びでの位置に差し込む
     * 戻り値は「表示の位置 → 元の番号」の一覧。保存が空なら 0,1,2… のまま
     */
    fun normalize(saved: List<String>, ids: List<String>): List<Int> {
        val known = ids.toSet()
        val result = mutableListOf<String>()
        for (s in saved) if (s in known && s !in result) result.add(s)
        ids.forEachIndexed { i, id ->
            if (id !in result) result.add(minOf(i, result.size), id)
        }
        return result.map { ids.indexOf(it) }
    }

    /** 保存してある名前の並び（無ければ空） */
    fun loadRaw(context: Context, screen: String): List<String> =
        prefs(context).getString(screen, null)?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()

    /** 今のタブの一覧に合わせた並び（表示の位置 → 元の番号） */
    fun load(context: Context, screen: String, ids: List<String>): List<Int> =
        normalize(loadRaw(context, screen), ids)

    /** 並び（元の番号の一覧）を名前に直して保存する */
    fun save(context: Context, screen: String, ids: List<String>, order: List<Int>) {
        prefs(context).edit().putString(screen, order.joinToString(SEP) { ids[it] }).apply()
    }

    /** 既定の並びに戻す */
    fun reset(context: Context, screen: String) {
        prefs(context).edit().remove(screen).apply()
    }
}

/**
 * 今の並び順（表示の位置 → 元の番号）を返す。設定画面で並べ替えると、その場で新しい並びに変わる。
 * screen はアプリの中で画面を区別する名前（主画面なら "main"）、ids はタブの名前の一覧（既定の並び）
 */
@Composable
fun rememberTabOrder(screen: String, ids: List<String>): List<Int> {
    val context = LocalContext.current
    var order by remember(screen, ids) { mutableStateOf(TabOrder.load(context, screen, ids)) }
    DisposableEffect(screen, ids) {
        val p = TabOrder.prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // 消したとき（既定に戻す）は key が null で来る端末があるので、null でも読み直す
            if (key == null || key == screen) order = TabOrder.load(context, screen, ids)
        }
        // 見張りは弱い参照で持たれるので、変数に握ったまま登録する
        p.registerOnSharedPreferenceChangeListener(listener)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return order
}

/**
 * 並べ替えた後も、開いていたタブを開いたままにする（HorizontalPager を使う画面用）。
 * これが無いと、並べ替えた直後に「同じ番号の別のタブ」が出る
 */
@Composable
fun KeepTabOnReorder(pager: PagerState, order: List<Int>) {
    var prev by remember { mutableStateOf(order) }
    // 今開いているタブの元の番号。並びが変わっていない間だけ書き換える。
    // 並べ替えの後に pager.currentPage から逆算しない：主画面が見えたまま並びが変わると（長押しの小窓）、
    // Pager が key を手がかりに自分で同じタブへ移っているので、逆算すると二重に動いて別のタブになる
    // （2026-12-13 通勤みはり v1.26 の実機で発見。設定画面から戻る形では主画面が隠れていて起きなかった）
    var openTab by remember { mutableStateOf(order.getOrNull(pager.currentPage)) }
    LaunchedEffect(pager, order, prev) {
        if (prev == order) snapshotFlow { pager.currentPage }.collect { openTab = order.getOrNull(it) }
    }
    LaunchedEffect(order) {
        if (prev != order) {
            val target = openTab?.let { order.indexOf(it) }?.coerceAtLeast(0) ?: 0
            prev = order
            // Pager が自分で移っていれば同じ位置なので何もしない（設定画面から戻る形ではここで動かす）
            if (target != pager.currentPage) pager.scrollToPage(target)
        }
    }
}

/**
 * 設定画面に置く「タブの並び順」のカード。行を押して選び、下の固定の「上へ」「下へ」で1つずつ動かす。
 * 押した瞬間に保存する。
 * ・行ごとに矢印を付けない：動かすと指の下に別の行が来て、続けて押すと別のタブを動かしてしまう
 *   （LESSON-150 の並べ替えの事故と同じ型。Fable の指摘 2026-12-13）。ボタンを固定し、選んだタブを追いかける
 * ・ドラッグにしない：タブは2〜6枚なので押す回数が少なく、ライブラリも要らない
 * title はカードの見出し。タブの列が2つある画面では「日本株のタブの並び順」のように分ける
 * longPressHint は説明に「タブの長押しでも動かせます」を足すか。null（既定）なら、この画面のタブ列が
 * TabOrderLongPress で包まれているときだけ足す（包んでいないアプリで、効かない操作を教えないため）。
 * 長押しは画面を見ても気づけないので、設定のカードで教える
 */
@Composable
fun TabOrderCard(
    screen: String,
    ids: List<String>,
    modifier: Modifier = Modifier,
    title: String = "タブの並び順",
    longPressHint: Boolean? = null,
) {
    val showHint = longPressHint ?: (screen in TabOrder.dragScreens)
    val context = LocalContext.current
    val order = rememberTabOrder(screen, ids)
    // 選んでいるタブ（元の番号で持つ＝動かしても同じタブを選んだまま）。null は未選択
    var picked by remember(screen) { mutableStateOf<Int?>(null) }
    val pos = picked?.let { order.indexOf(it) } ?: -1
    // 選んだタブを step（-1＝上へ／+1＝下へ）だけ動かして保存する（保存すると rememberTabOrder の見張りが新しい並びを返す）
    fun move(step: Int) {
        val to = pos + step
        if (pos < 0 || to !in order.indices) return
        val next = order.toMutableList()
        next.add(to, next.removeAt(pos))
        TabOrder.save(context, screen, ids, next)
    }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                "タブを押して選び、「上へ」「下へ」で動かします。一番上が左端のタブです。すぐに主画面へ反映されます。" +
                    if (showHint) "画面のタブを長押しして、そのまま左右に動かしても並べ替えられます。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            order.forEachIndexed { i, original ->
                val selected = picked == original
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        // 選んでいる行は地の色を変えて分かるようにする（もう一度押すと選ぶのをやめる）
                        .background(
                            if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        )
                        .selectable(selected = selected, onClick = { picked = if (selected) null else original })
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${i + 1}. ${ids[original]}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // 動かすボタンは行の外に固定する（押しても指の下のボタンが入れ替わらない）
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左右の余白を既定の 24dp から 12dp に詰める（長押しの小窓は設定画面より狭く、
                // 既定のままだと「元に戻す」が2行に折れた。2026-12-13 実機）
                val btnPad = PaddingValues(horizontal = 12.dp)
                OutlinedButton(onClick = { move(-1) }, enabled = pos > 0, contentPadding = btnPad) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null)
                    Text("上へ", maxLines = 1)
                }
                OutlinedButton(onClick = { move(1) }, enabled = pos in 0 until order.lastIndex, contentPadding = btnPad) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                    Text("下へ", maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                // 既定の並びのときは押しても変わらないので出さない
                if (order != ids.indices.toList()) {
                    TextButton(onClick = { TabOrder.reset(context, screen) }, contentPadding = btnPad) {
                        Text("元に戻す", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/**
 * タブの列を包み、タブを長押ししてそのまま左右に動かすと並びを入れ替える（MacroAlert のウィジェット設定の
 * 並べ替えと同じ手ざわり。2026-12-13 利用者の依頼）。
 * 例（等分の列）：TabOrderLongPress("main", MAIN_TABS) { ScreenTabs(order.map { MAIN_TABS[it] }, ...) }
 * 例（横に送れる列）：TabOrderLongPress("main", MAIN_TABS) { slot -> ScreenTabs(..., tabModifier = slot) { ... } }
 * ・列の外側で、子より先に指の動きを見る。どのタブをつかんだかは次のどちらかで決める：
 *   - 等分の列（ScreenTabs の4枚以下・TabRow）：指の位置÷1枚の幅（タブには手を入れない）
 *   - 5枚以上の横に送れる列（ScrollableTabRow）：タブの幅と送り量が外から分からないので、各タブに slot(位置) の
 *     Modifier を付けて、実際の位置を知らせてもらう（ScreenTabs の tabModifier・TabRow 直書きなら Tab の modifier）。
 *     このときは指を列の端（24dp）まで動かすと、隠れている端の位置へ動かせる
 * ・普通のタップ・横に流すスクロールは子へそのまま渡す（長押しの時間より前に離した／動かしたら手を引く）
 * ・長押しが決まったら、指を離すまでの動きを子に渡る前に食べる＝離してもタブが押された扱いにならない
 * ・指が隣の枠に入るたびに保存する（保存すると rememberTabOrder の見張りで本物のタブがその場で並び替わる）。
 *   つかんだタブは「元の番号」で持つ（位置で持つと、並び替わった後に別のタブを動かしてしまう）。
 *   動かさずに離したら何も変わらない
 * ・本物のタブは浮かせられないので、つかんだタブの名前の札を指の位置に重ねて描き、元の枠は薄く抜いて見せる
 * ignoreEnd は右端の幅（タブの列の右端に歯車などを置いているとき 48.dp を渡す。そこは長押しを受けず、枠の計算からも外す）
 */
@Composable
fun TabOrderLongPress(
    screen: String,
    ids: List<String>,
    modifier: Modifier = Modifier,
    ignoreEnd: Dp = 0.dp,
    // slot(表示の位置) は、そのタブの実際の位置を知らせる Modifier（横に送れる列で使う。等分の列は使わなくてよい）
    content: @Composable (slot: (Int) -> Modifier) -> Unit,
) {
    val context = LocalContext.current
    val order = rememberTabOrder(screen, ids)
    // 手の動きを見る処理は1回の指の間ずっと続くので、最新の並びはこの入れ物から読む
    val latestOrder by rememberUpdatedState(order)
    // 設定のカードに「長押しでも動かせます」を出すための印（この画面のタブ列を包んだ）
    SideEffect { TabOrder.dragScreens.add(screen) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val ignoreEndPx = with(density) { ignoreEnd.toPx() }
    // つかんでいるタブ（元の番号）と指の横位置。null＝つかんでいない
    var dragTab by remember { mutableStateOf<Int?>(null) }
    var fingerX by remember { mutableStateOf(0f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    // 各タブの実際の位置（表示の位置 → 列の中の矩形）。slot を付けたタブだけが入る
    val slots = remember { mutableStateMapOf<Int, Rect>() }
    // 列そのものの座標（タブの位置を列の中の位置に直すのに使う。描き直しの合図には要らないので状態にしない）
    val boxCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val slotModifier: (Int) -> Modifier = remember {
        { i ->
            Modifier.onGloballyPositioned { c ->
                val b = boxCoords[0]
                if (b != null && b.isAttached && c.isAttached) slots[i] = b.localBoundingBoxOf(c, clipBounds = false)
            }
        }
    }
    // 今の枚数ぶん位置がそろっていれば、その矩形の一覧（そろっていなければ null＝等分として扱う）
    fun measured(n: Int): List<Rect>? =
        if ((0 until n).all { it in slots }) (0 until n).map { slots.getValue(it) } else null
    Box(
        modifier
            .onSizeChanged { boxSize = it }
            .onGloballyPositioned { boxCoords[0] = it }
            .pointerInput(ignoreEndPx, ids) {
            awaitEachGesture {
                // Initial＝子（タブ）より先に見る段。ここでは押し始めを食べない（タップは子へ届く）
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val usable = size.width - ignoreEndPx
                if (ids.size < 2 || down.position.x >= usable) return@awaitEachGesture
                val slop = viewConfiguration.touchSlop
                // 長押しの時間まで「離した／指が動いた」を見張る。時間切れで戻る（null）＝長押し
                val gaveUp = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var stop = false
                    while (!stop) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id }
                        stop = c == null || !c.pressed || (c.position - down.position).getDistance() > slop
                    }
                    true
                }
                if (gaveUp != null) return@awaitEachGesture
                val n = latestOrder.size
                val slot = usable / n
                val edge = 24.dp.toPx()
                // 横位置 → 何番目の枠か。位置を知らせてもらっていればそれで（入っている枠、無ければ中心が一番近い枠）、
                // 無ければ等分の割り算で決める
                fun posAt(x: Float): Int {
                    val m = measured(n) ?: return (x / slot).toInt().coerceIn(0, n - 1)
                    val hit = m.indexOfFirst { x >= it.left && x < it.right }
                    return if (hit >= 0) hit else m.indices.minByOrNull { kotlin.math.abs(m[it].center.x - x) } ?: 0
                }
                // 動かしている間だけ：横に送れる列で、押した所からその端の方へ動かして指が端に来たら、隠れている端の位置へ。
                // 押した所から動かしていなければ端の規則は効かない（端にかかったタブを長押しして離しただけで飛ばないように）
                fun edgeTarget(x: Float): Int? {
                    if (measured(n) == null) return null
                    if (x <= edge && x < down.position.x - slop) return 0
                    if (x >= usable - edge && x > down.position.x + slop) return n - 1
                    return null
                }
                // 幅の違うタブの境目で行ったり来たりしないための確かめ：動かした後も、つかんだタブの枠が指を含むときだけ動かす
                // （等幅なら常に通る＝等分の列の動きは変わらない）
                fun settles(x: Float, from: Int, to: Int): Boolean {
                    val m = measured(n) ?: return true
                    val w = m[from].width
                    return if (to > from) x >= m[to].right - w else x <= m[to].left + w
                }
                val picked = latestOrder[posAt(down.position.x)]
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                dragTab = picked
                fingerX = down.position.x
                // 指を離すまで：動きを子に渡る前に食べ（タブの切り替え・列の送りを起こさない）、指が入った枠へ動かす
                var anyPressed = true
                while (anyPressed) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val c = ev.changes.firstOrNull { it.id == down.id }
                    ev.changes.forEach { it.consume() }
                    if (c != null && c.pressed) {
                        fingerX = c.position.x.coerceIn(0f, usable)
                        val now = latestOrder
                        val from = now.indexOf(picked)
                        val edgeTo = edgeTarget(fingerX)
                        val to = edgeTo ?: posAt(fingerX)
                        if (from >= 0 && to != from && (edgeTo != null || settles(fingerX, from, to))) {
                            val next = now.toMutableList()
                            next.add(to, next.removeAt(from))
                            // 見張りが並びを読み直すまでの間に同じ計算をしても、同じ並びを保存するだけ（害はない）
                            TabOrder.save(context, screen, ids, next)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    anyPressed = ev.changes.any { it.pressed }
                }
                dragTab = null
            }
        },
    ) {
        content(slotModifier)
        val t = dragTab
        if (t != null && boxSize.width > 0 && t in ids.indices) {
            val usableW = boxSize.width - ignoreEndPx
            val pos = order.indexOf(t).coerceAtLeast(0)
            // 元の枠の左端と幅：位置を知らせてもらっていればその矩形、無ければ等分
            val m = measured(order.size)
            val slotW = m?.get(pos)?.width ?: (usableW / order.size)
            val frameX = m?.get(pos)?.left ?: (pos * slotW)
            val slotDp = with(density) { slotW.toDp() }
            val shape = RoundedCornerShape(8.dp)
            // 列の外（隠れているタブの位置）には描かない
            Box(Modifier.matchParentSize().clipToBounds()) {
                // 元の枠：地の色で薄く抜き、枠線で「ここに入る」を見せる
                Box(
                    Modifier
                        .offset { IntOffset(frameX.roundToInt(), 0) }
                        .width(slotDp)
                        .fillMaxHeight()
                        .padding(4.dp)
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f), shape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, shape),
                )
                // 指についてくる名前の札（列の外へははみ出さない）
                val ghostX = (fingerX - slotW / 2f).coerceIn(0f, (usableW - slotW).coerceAtLeast(0f))
                Surface(
                    modifier = Modifier
                        .offset { IntOffset(ghostX.roundToInt(), 0) }
                        .width(slotDp)
                        .fillMaxHeight()
                        .padding(vertical = 4.dp),
                    shape = shape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 8.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            ids[t],
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
