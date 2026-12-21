package com.example.etfbuyalert.ui

/**
 * v1.48：行の折り返しで（損切りvs爆益メーターから写した）、数字と単位（「（2／件）」「−15／%ルール」など）が別の行に分かれないようにする小道具。
 * 間に「改行させない印」U+2060（WORD JOINER・幅0で見えない）を入れる。PC の画面試験で見つかった崩れの直し。
 * 画面に出す直前の文字だけに使う（判定・保存・試験で比べる文字には入れない）。
 */
object NoBreak {
    /** 改行させない印（見えない・幅0） */
    const val WJ = '\u2060'

    private const val DIGITS = "0123456789"

    /** 数字の前に付いて離れてほしくない字（▲▼と符号） */
    private const val SIGNS = "▲▼+-−±"

    /** 数字の後に付いて離れてほしくない字（単位・区切り） */
    private const val UNITS = "0123456789,.円%％件本日回票億倍万"

    /**
     * 数字のかたまり（符号・桁区切り・小数点・単位まで）の中で折れないようにする。
     * 例「計 1424票」の「1424票」、「（1.05～1.37倍）」の「1.37倍」、「▼−30%未満」の「▼−30%」
     */
    fun numbers(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length + 8)
        for (i in text.indices) {
            val c = text[i]
            if (i > 0) {
                val p = text[i - 1]
                // 数字（または桁区切り・小数点の後の数字）の後ろに単位・数字が続く／符号の後ろに数字が続く
                val inNumber = (p in DIGITS || p == ',' || p == '.') && c in UNITS &&
                    // 「1,000」の「,」の後ろは数字のときだけ（「、」代わりの「,」で文をつながない）
                    !((p == ',' || p == '.') && c !in DIGITS)
                // 「▼−30」のように符号が2つ続く間も離さない
                val signed = p in SIGNS && (c in DIGITS || c in SIGNS)
                if (inNumber || signed) sb.append(WJ)
            }
            sb.append(c)
        }
        return sb.toString()
    }

    /** 文字全体を1つのかたまりにする（入らなければ丸ごと次の行へ送る。短い札・締切の文字だけに使う）。絵文字は割らない */
    fun keep(text: String): String {
        val parts = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val n = Character.charCount(text.codePointAt(i))
            parts += text.substring(i, i + n)
            i += n
        }
        return parts.joinToString(WJ.toString())
    }
}
