package com.example.etfbuyalert.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

/** 0件の画面の真ん中に置く線画（48dp）。すぐ下の文が説明なので読み上げは付けない */
@Composable
fun EmptyMark(@DrawableRes res: Int) = Icon(
    painterResource(res),
    contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(bottom = 12.dp).size(48.dp),
)

/** 文の頭に線の印を置いた1行（色つき絵文字の代わり・2026-12-25）。印は文字と同じ色で、文字の大きさに連動する */
@Composable
fun MarkedText(
    @DrawableRes res: Int,
    text: String,
    fontSize: TextUnit,
    color: Color,
    fontWeight: FontWeight = FontWeight.Normal,
) = Row {
    // 印は1行目の高さの真ん中に置く（文が2行になっても1行目にそろう）
    val lineHeight = LocalTextStyle.current.lineHeight
    val (size, line) = with(LocalDensity.current) {
        (fontSize * 1.3f).toDp() to (if (lineHeight.isSp) lineHeight else fontSize * 1.5f).toDp()
    }
    Box(Modifier.padding(end = 4.dp).height(line), contentAlignment = Alignment.Center) {
        Icon(painterResource(res), contentDescription = null, tint = color, modifier = Modifier.size(size))
    }
    Text(text, fontSize = fontSize, color = color, fontWeight = fontWeight)
}
