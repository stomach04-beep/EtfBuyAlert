package com.example.etfbuyalert.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/**
 * 横タブ（HorizontalPager）の中に置いた横スクロールの列で、端まで送った余りの横の動きを受け止める（v1.44）。
 * これが無いと、絞り込みの札の列を端まで送った指の動きが Pager に流れ、隣のタブ（監視⇔履歴）へ移ってしまう。
 * 横の余りだけ使い切り、縦は親（一覧・引っぱって更新）へ残す。
 *
 * 使い方：Modifier.nestedScroll(rememberConsumeHorizontalOverscroll()).horizontalScroll(state)
 * （nestedScroll を horizontalScroll より前に付ける。IpoReview の BrokerFilterRow と同じ形）
 */
@Composable
fun rememberConsumeHorizontalOverscroll(): NestedScrollConnection = remember {
    object : NestedScrollConnection {
        // 列が送りきれなかった残りのうち、横（x）は全部ここで消費した扱いにする
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            available.copy(y = 0f)

        // はじいた勢いの余りも同じく横だけ受け止める
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
            available.copy(y = 0f)
    }
}
