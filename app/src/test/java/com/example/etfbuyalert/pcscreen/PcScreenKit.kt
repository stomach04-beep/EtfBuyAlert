package com.example.etfbuyalert.pcscreen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * PC 上の画面試験の共通部品。**原本は AndroidStudioProjects/_shared/PcScreenKit.kt.template**（アプリ側で直さない。pc_screen_setup.py で配る）。
 *スマホを使わずに画面を描き、
 *   1) 画像を app/build/pc-screens/ に保存する（Claude が目で見る）
 *   2) 文字の欠け・読めない色の疑いを文字で返す
 *   3) 部品のつぶれ・隠れ・縦割れの疑いも同じ一覧で返す（2026-12-22 から合否に使う。layoutProblems を参照）
 *
 * 字体はスマホ（Galaxy S25）から読み取った物を使う（AndroidStudioProjects の phone_font.py・2026-12-17）。
 * 文字の高さは PC のほうが少し高いことがある。判定は「疑い」で、0件でも実機の合格の証拠にはしない。
 * 拾えないもの：Canvas に描いた文字・ウィジェット・通知・意味情報を消した文字・入れ物の側で切られた文字・影。
 */
object PcScreenKit {

    private val outDir = File("build/pc-screens").apply { mkdirs() }

    /** 文字と地の明るさの比がこれ未満なら「読めない色」の疑い（WCAG の大きい文字の下限と同じ 3.0） */
    private const val MIN_CONTRAST = 3.0

    /** 文字の幅のはみ出しを何 px まで許すか（端数の丸め） */
    private const val EDGE_TOLERANCE_PX = 1.5f

    /** 2つの文字の四角が、小さいほうの面積のこの割合より多く重なれば「重なり」の疑い */
    private const val OVERLAP_SHARE = 0.3f

    /**
     * 試験用の時計を、PC の本当の時計（起動してからの時間）より先へ進めておく。画面を開く前に1回呼ぶ。
     * 進めないと、横タブ・一覧の「先読み」が追いつくまで1コマずつ空回りし、最初の1枚に約100秒かかる
     * （2026-12-18 AutoTrader Vesper で実測。100秒→2秒）
     */
    fun catchUpClock() {
        SystemClock.setCurrentTimeMillis(System.nanoTime() / 1_000_000 + 3_600_000)
    }

    /**
     * いまの画面を画像にする。
     * Compose の captureToImage は PC 上だと描き直しの合図が来ず2秒で時間切れになる（2026-12-17 実測）ので、
     * 画面の一番外側の View に直接描かせる。影（elevation）は写らないことがある。
     */
    fun capture(rule: ComposeTestRule): Bitmap {
        rule.waitForIdle()
        val root = rule.onRoot().fetchSemanticsNode().root as ViewRootForTest
        return rule.runOnUiThread {
            val view = root.view.rootView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                .also { view.draw(Canvas(it)) }
        }
    }

    /** 押せる部品の縦か横がこれ未満なら「つぶれ」の疑い（dp） */
    private const val MIN_TOUCH_DP = 16

    /** 送れない所で、部品の見えている割合がこれ未満なら「隠れ」の疑い */
    private const val VISIBLE_SHARE = 0.8f

    /** 画像を PNG で保存して、保存先を返す */
    fun save(bitmap: Bitmap, name: String): File {
        val file = File(outDir, "$name.png")
        writePng(bitmap, file)
        println("PCSCREEN ${file.absolutePath}")
        return file
    }

    /**
     * 圧縮を軽くした PNG。Bitmap.compress は試験の時間の約4割を使っていた（2026-12-22 実測。1枚0.2〜0.35秒→半分以下）。
     * 画素は同じ（半透明の画素だけ、明るさが1段階ずれることがある）
     */
    private fun writePng(bitmap: Bitmap, file: File) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        val body = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_SPEED)
        DeflaterOutputStream(body, deflater, 65_536).use { out ->
            // 1行の頭の 0 は「前の行との差を取らない」の印
            val line = ByteArray(1 + w * 3)
            for (y in 0 until h) {
                var o = 1
                for (x in 0 until w) {
                    val c = pixels[y * w + x]
                    line[o++] = (c shr 16).toByte()
                    line[o++] = (c shr 8).toByte()
                    line[o++] = c.toByte()
                }
                out.write(line)
            }
        }
        deflater.end()
        DataOutputStream(FileOutputStream(file).buffered()).use { out ->
            fun chunk(type: String, data: ByteArray) {
                val head = type.toByteArray(Charsets.US_ASCII)
                val crc = CRC32().apply { update(head); update(data) }
                out.writeInt(data.size)
                out.write(head)
                out.write(data)
                out.writeInt(crc.value.toInt())
            }
            out.writeInt(0x89504E47.toInt())
            out.writeInt(0x0D0A1A0A)
            // 8ビット・RGB
            chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array())
            chunk("IDAT", body.toByteArray())
            chunk("IEND", ByteArray(0))
        }
    }

    /**
     * スマホと同じ字体で描けているか（空なら同じ）。PC の元の字体だと、日本語 1.00・絵文字 1.25・● 1.00 になり、
     * 「やや太字」は太字で代用されて 0.39 になる（2026-12-17 実測）。
     */
    fun phoneFontProblems(): List<String> {
        fun width(text: String, size: Float, weight: Int = 400) = Paint().apply {
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        }.measureText(text) / size
        return listOf(
            Triple("日本語", width("監視", 1000f) / 2, 0.95f),
            // 絵文字は大きすぎると描き方が変わるので、小さめの字で見る
            Triple("絵文字", width("🌧", 100f), 1.172f),
            Triple("記号の●", width("●", 1000f), 0.605f),
            Triple("やや太字の-", width("-", 1000f, 600), 0.367f),
        ).filter { (_, got, want) -> abs(got - want) > 0.012f }
            .map { (name, got, want) -> "$name の幅が $got（スマホは $want）。python phone_font.py で字体を作ってから流す" }
    }

    /** 指定した文字が画面に1つ以上あることを確かめる。無ければ試験を落とす */
    fun requireTexts(rule: ComposeTestRule, vararg texts: String) {
        rule.waitForIdle()
        texts.forEach { t ->
            val n = rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().size
            check(n > 0) { "狙った状態が画面に出ていない：「$t」" }
        }
    }

    /**
     * 疑いの一覧。
     *   CUT＝「…」で省略・行が足りない・幅からはみ出し ／ SPLIT＝短い語が2行以上に割れている ／ PALE＝地の色に近くて読めない
     *   OVERLAP＝文字どうしが重なって描かれている（overlaps を参照） ／ SQUEEZED・HIDDEN・NARROW＝置き方の崩れ（layoutProblems を参照）
     * hasVisualOverflow は使わない：1行の文字では、部品が確保した幅との差まで「はみ出し」に数え、
     * 欠けていない16件が全部当たった（2026-12-17 実測）。
     */
    fun problems(rule: ComposeTestRule, bitmap: Bitmap, skip: (SemanticsNode) -> Boolean = { false }): List<String> {
        val found = mutableListOf<String>()
        eachText(rule, skip) { node, r ->
            val text = r.layoutInput.text.text
            if (text.isBlank()) return@eachText
            val ellipsized = (0 until r.lineCount).any { r.isLineEllipsized(it) }
            // 右端の位置でなく行の幅で比べる（中央寄せのタブ名は、行の始まりがずれて入っているため誤って当たる）
            // 横に送れるタブの中は幅の上限が無く、行の位置が約10億 px になって端数が丸まる（「仮想通貨」が誤って当たった・2026-12-18）。
            // 上限が無ければ幅で切れることは無いので、調べない
            val tooWide = r.layoutInput.constraints.hasBoundedWidth && (0 until r.lineCount).any {
                r.getLineRight(it) - r.getLineLeft(it) > r.size.width + EDGE_TOLERANCE_PX
            }
            when {
                ellipsized || r.didOverflowHeight || tooWide -> found += "CUT「$text」"
                text.length in 2..6 && r.lineCount > 1 && '\n' !in text ->
                    found += "SPLIT「$text」${r.lineCount}行"
            }
            // 押せないボタンはわざと薄くするので、色の判定から外す
            val ratio = if (isDisabled(node)) null else contrast(node, bitmap)
            if (ratio != null && ratio < MIN_CONTRAST) found += "PALE「$text」" + "%.1f".format(ratio)   // 文字に「%」が入っていても落ちないよう、数字だけを整える
        }
        return found + overlaps(rule, skip) + layoutProblems(rule, skip)
    }

    /**
     * 文字どうしが重なって描かれている疑い（2026-12-18 IPO Reviewer：開閉部品 InfoToggle の中の12行が同じ位置に
     * 重なっていたのを、CUT・SPLIT・PALE は1つも拾わず、画像の目視で見つけた。AnimatedVisibility の中は重ねて置かれる）。
     * 文字が実際に描かれた横幅で四角を作り、小さいほうの面積の3割以上が重なれば当たり。
     * 部品の枠で比べない（入力欄の枠は右の「消す」まで含み、誤って当たった）。
     */
    fun overlaps(rule: ComposeTestRule, skip: (SemanticsNode) -> Boolean = { false }): List<String> {
        val boxes = mutableListOf<Pair<String, Rect>>()
        eachText(rule, skip) { node, r ->
            val t = r.layoutInput.text.text
            val b = node.boundsInRoot
            if (t.isBlank() || b.width <= 0f || b.height <= 0f || r.lineCount == 0) return@eachText
            var left = (0 until r.lineCount).minOf { r.getLineLeft(it) }
            var right = (0 until r.lineCount).maxOf { r.getLineRight(it) }
            // 右寄せの文字は、行の位置が部品の幅より右に出て報告されることがある（AutoTrader Vesper の FitText で
            // 画面の幅 1080 より右の 1430 になり、隣の金額と誤って重なった・2026-12-18）。はみ出した分だけ左へ戻す
            val over = right - r.size.width
            if (over > 0f) { left -= over; right -= over }
            val h = min(b.height, r.size.height.toFloat())
            // 入力欄の文字は欄の縦の真ん中に描かれる。上端に置くと、上の枠に乗る見出し（label）と誤って重なる
            // （2026-12-18 MacroAlert の「API キー」）
            val top = if (node.config.getOrNull(SemanticsProperties.EditableText) != null) b.top + (b.height - h) / 2 else b.top
            // 横に送れる入れ物（横タブなど）で一部が外へ切り取られた文字は、見えている幅（boundsInRoot）が本来の幅より狭い。
            // そのまま本来の幅で四角を作ると、見えていない分が隣の文字へ食い込んで誤って重なる
            // （2026-12-24 AutoTrader Vesper：左端で切れた「日ごと」が隣の「手法比較」と重なった扱いになった）。
            // 切り取られているときは、見えている幅だけを四角にする
            val clipped = b.width < r.size.width - EDGE_TOLERANCE_PX
            val box = if (clipped) Rect(b.left, top, b.right, top + h) else Rect(b.left + left, top, b.left + right, top + h)
            boxes += t to box
        }
        val found = mutableListOf<String>()
        for (i in boxes.indices) for (k in i + 1 until boxes.size) {
            val (ta, a) = boxes[i]
            val (tb, b) = boxes[k]
            if (!a.overlaps(b)) continue
            val inter = a.intersect(b)
            if (inter.width * inter.height > OVERLAP_SHARE * min(a.width * a.height, b.width * b.height)) {
                found += "OVERLAP「$ta」「$tb」"
            }
        }
        return found
    }

    /**
     * 部品の置き方の疑い（2026-12-22）。
     *   SQUEEZED＝押せる部品がつぶれて押せない（Perfect Alarm の鳴動画面で「停止」が高さ0になった形）
     *   HIDDEN＝縦横に送れない所で、文字か押せる部品が画面や箱の外に出て見えない
     *   NARROW＝7字以上の文字が1行に1〜2字ずつ縦に割れている（6字までは SPLIT が見る）
     * 数えない物（全42アプリで誤報になった形）：
     *   送れば見える所に隠れた部品（切り取られて幅も高さも0になる）／中の文字が全部見えている小さいボタン（字幕の時刻）／
     *   縮めて描く部品（時計の一覧の端。元の大きさでなく、縮めた後の大きさと比べる）
     */
    fun layoutProblems(rule: ComposeTestRule, skip: (SemanticsNode) -> Boolean = { false }): List<String> {
        rule.waitForIdle()
        val found = mutableListOf<String>()
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        val screenW = root.size.width.toFloat()
        val screenH = root.size.height.toFloat()

        /** 部品の呼び名。自分に文字が無ければ中の文字を使う */
        fun label(n: SemanticsNode): String {
            val own = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
                ?: n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("")
            if (!own.isNullOrBlank()) return own
            return n.children.firstNotNullOfOrNull { c -> label(c).ifBlank { null } } ?: ""
        }

        fun layouts(n: SemanticsNode): List<TextLayoutResult> {
            val out = mutableListOf<TextLayoutResult>()
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
            return out
        }

        /** 中に文字があり、その文字が欠けずに全部入っているか（小さい文字のボタンを「つぶれ」にしない） */
        fun textFits(n: SemanticsNode): Boolean {
            val all = mutableListOf<TextLayoutResult>()
            fun collect(x: SemanticsNode) { all += layouts(x); x.children.forEach(::collect) }
            collect(n)
            return n.size.width > 0 && n.size.height > 0 && all.any { it.layoutInput.text.isNotBlank() } && all.none { r ->
                r.didOverflowHeight || r.size.height > n.size.height || r.size.width > n.size.width ||
                    (0 until r.lineCount).any { r.isLineEllipsized(it) || r.getLineRight(it) - r.getLineLeft(it) > r.size.width + EDGE_TOLERANCE_PX }
            }
        }

        /** 縮めて描く割合（横, 縦）。ふつうの部品は 1 */
        fun drawnScale(n: SemanticsNode): Pair<Float, Float> {
            val c = n.layoutInfo.coordinates
            if (!c.isAttached || c.size.width == 0 || c.size.height == 0) return 1f to 1f
            val full = root.layoutInfo.coordinates.localBoundingBoxOf(c, clipBounds = false)
            return min(1f, full.width / c.size.width) to min(1f, full.height / c.size.height)
        }

        fun walk(n: SemanticsNode, parentV: Boolean, parentH: Boolean) {
            if (!n.layoutInfo.isPlaced || skip(n)) return
            val hasText = n.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null &&
                !n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.isNullOrBlank()
            val touch = n.config.getOrNull(SemanticsActions.OnClick) != null ||
                n.config.getOrNull(SemanticsProperties.ToggleableState) != null
            val w = n.size.width
            val h = n.size.height
            if (hasText || touch) {
                val b = n.boundsInRoot
                val seenW = max(0f, min(b.right, screenW) - max(b.left, 0f))
                val seenH = max(0f, min(b.bottom, screenH) - max(b.top, 0f))
                val scrolledAway = (parentV || parentH) && (seenW <= 0f || seenH <= 0f)
                if (w > 0 && h > 0 && !scrolledAway) {
                    val (scaleW, scaleH) = drawnScale(n)
                    if (!parentV && seenH < h * scaleH * VISIBLE_SHARE) {
                        found += "HIDDEN「${label(n)}」高さ ${seenH.toInt()}/$h"
                    } else if (!parentH && seenW < w * scaleW * VISIBLE_SHARE) {
                        found += "HIDDEN「${label(n)}」幅 ${seenW.toInt()}/$w"
                    }
                }
                if (touch && (w < MIN_TOUCH_DP * density || h < MIN_TOUCH_DP * density) && !textFits(n)) {
                    found += "SQUEEZED「${label(n)}」${(w / density).toInt()}x${(h / density).toInt()}dp"
                }
            }
            if (hasText) {
                layouts(n).forEach { r ->
                    val s = r.layoutInput.text.text
                    if (s.length > 6 && '\n' !in s && r.lineCount >= 3 && s.length <= r.lineCount * 2.5f) found += "NARROW「$s」${r.lineCount}行"
                }
            }
            val scrollV = parentV || n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            val scrollH = parentH || n.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
            n.children.forEach { walk(it, scrollV, scrollH) }
        }
        rule.runOnUiThread { walk(root, false, false) }
        return found.distinct()
    }

    /** 調べた文字の数（0 なら何も調べていない＝合格にしない） */
    fun textCount(rule: ComposeTestRule, skip: (SemanticsNode) -> Boolean = { false }): Int {
        var n = 0
        eachText(rule, skip) { _, _ -> n++ }
        return n
    }

    /**
     * 画面の文字の部品を1つずつ渡す。横タブが先に作っておく隣の画面（まだ置かれていない部品）は数えない（2026-12-18）。
     * skip は、全面に重ねたページの裏に隠れた部品を外すための条件（当たった部品は、中の文字ごと外す）
     */
    fun eachText(
        rule: ComposeTestRule,
        skip: (SemanticsNode) -> Boolean = { false },
        block: (SemanticsNode, TextLayoutResult) -> Unit,
    ) {
        rule.waitForIdle()
        fun walk(node: SemanticsNode) {
            if (!node.layoutInfo.isPlaced || skip(node)) return
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            results.forEach { block(node, it) }
            node.children.forEach(::walk)
        }
        // まとめる前の木を見る（まとめた木だとボタンの中の文字が隠れる）
        val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        rule.runOnUiThread { walk(root) }
    }

    private fun isDisabled(node: SemanticsNode): Boolean =
        generateSequence(node) { it.parent }
            .any { it.config.getOrNull(SemanticsProperties.Disabled) != null }

    /** 文字の四角の中で一番多い色（＝地）と、そこから一番離れた色（＝文字）の明るさの比。見えていなければ null */
    private fun contrast(node: SemanticsNode, bitmap: Bitmap): Double? {
        val b = node.boundsInWindow
        val left = max(0, b.left.toInt())
        val top = max(0, b.top.toInt())
        val w = min(bitmap.width, b.right.toInt()) - left
        val h = min(bitmap.height, b.bottom.toInt()) - top
        // 画面の外・端で少しだけ見えている行は測らない
        if (w < 8 || h < 24) return null
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, left, top, w, h)
        val ground = luminance(px.toList().groupingBy { it }.eachCount().maxBy { it.value }.key)
        return px.distinct().maxOf {
            val l = luminance(it)
            (max(l, ground) + 0.05) / (min(l, ground) + 0.05)
        }
    }

    /** 色の明るさ（WCAG の相対輝度） */
    private fun luminance(color: Int): Double {
        fun part(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * part(Color.red(color)) + 0.7152 * part(Color.green(color)) + 0.0722 * part(Color.blue(color))
    }
}
