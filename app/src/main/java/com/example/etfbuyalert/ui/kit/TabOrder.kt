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

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 並び順の保存と読み出し。保存するのは「タブの名前（固定の目印）の並び」で、番号ではない。
 * 番号で保存すると、アプリの更新でタブが増えた・減ったときに別のタブとずれるため。
 */
object TabOrder {
    // 保存先のファイル名。設定の控え（SettingsBackup）に入れるなら、このファイル名を足す
    const val PREFS = "tab_order"

    // 名前の区切り（タブ名に出てこない文字）
    private const val SEP = "\u001F"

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
    LaunchedEffect(order) {
        if (prev != order) {
            val logical = prev.getOrNull(pager.currentPage)
            val target = if (logical == null) 0 else order.indexOf(logical).coerceAtLeast(0)
            prev = order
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
 */
@Composable
fun TabOrderCard(
    screen: String,
    ids: List<String>,
    modifier: Modifier = Modifier,
    title: String = "タブの並び順",
) {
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
                "タブを押して選び、「上へ」「下へ」で動かします。一番上が左端のタブです。すぐに主画面へ反映されます。",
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
                OutlinedButton(onClick = { move(-1) }, enabled = pos > 0) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null)
                    Text("上へ")
                }
                OutlinedButton(onClick = { move(1) }, enabled = pos in 0 until order.lastIndex) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                    Text("下へ")
                }
                Spacer(Modifier.weight(1f))
                // 既定の並びのときは押しても変わらないので出さない
                if (order != ids.indices.toList()) {
                    TextButton(onClick = { TabOrder.reset(context, screen) }) { Text("元に戻す") }
                }
            }
        }
    }
}
