package com.example.etfbuyalert.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * 固定の色を「文字の色」に使うときに、地の色に対して読める濃さへ寄せる（v1.48。投資家カレンダーから写した）。
 *
 * 履歴の種類の札の色は暗い配色に合わせて選んであり、明るい配色では「過熱利確」が比1.3 と地に溶けていた
 * （PC の画面試験で発見）。色合いは保ったまま、明るい地なら黒へ、暗い地なら白へ少しずつ寄せて止める。
 *
 * @param base      札を置いている面の色
 * @param tintAlpha 文字の後ろに同じ色を薄く敷いているときの濃さ。0 なら敷いていない
 */
fun readableOn(color: Color, base: Color, tintAlpha: Float = 0f, minRatio: Double = 4.5): Color {
    // 札の地＝カテゴリの色を薄く重ねた面の色
    val bg = if (tintAlpha > 0f) color.copy(alpha = tintAlpha).compositeOver(base) else base
    val toward = if (bg.luminance() > 0.4f) Color.Black else Color.White
    var step = 0f
    var fg = color
    while (contrast(fg, bg) < minRatio && step < 1f) {
        step += 0.05f
        fg = lerp(color, toward, step)
    }
    return fg
}

/** WCAG のコントラスト比（1〜21） */
private fun contrast(a: Color, b: Color): Double {
    val la = a.luminance() + 0.05
    val lb = b.luminance() + 0.05
    return if (la > lb) la / lb else lb / la
}
