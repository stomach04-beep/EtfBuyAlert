package com.example.etfbuyalert.domain

import com.example.etfbuyalert.data.model.EtfState

// 買い時アラートの判定エンジン（純粋ロジック）。
// 「現在価格」と「Notion同期の各ライン」を比べ、ラインを跨いだ瞬間にだけ
// 通知を出す（armedフラグで重複防止）。UI用のゾーン判定もここに集約（DRY）。
object AlertEngine {

    // 再arm・ゾーン退出のヒステリシス幅（ラインの1%）。
    // ラインちょうど近辺で価格が小刻みに上下すると、跨ぐたびに
    // 「到達→解除→再到達」で通知が連発してしまう。到達判定はライン即時のまま、
    // 解除（再arm）だけは「ラインから1%離れて戻る」ことを条件にして連発を防ぐ。
    private const val REARM = 0.01

    // --- 週足RSI過熱利確の閾値（単一の真実の源。表示側＝WatchListScreenもここを参照）---
    // レバレッジETF等の利確規律「週足RSI(14)>75で1/3利確 → >80でさらに1/3」
    // （バックテスト検証済みルール）。対象はNotionの「RSI利確監視」checkbox=ONの銘柄のみ。
    const val RSI_TAKE1 = 75.0   // 過熱利確①：1/3利確を検討
    const val RSI_TAKE2 = 80.0   // 過熱利確②：さらに1/3利確を検討
    // RSIの再arm幅：閾値-2を下回ったら再arm（例: 75の再armは73未満）。
    // 価格ラインのREARM=1%と同じ発想のヒステリシスで、閾値ちょうど近辺の連発を防ぐ。
    const val RSI_REARM = 2.0

    // 発火する1件のアラート
    data class Alert(
        val category: String,  // 押し目 / 深押し / 順張り / 損切り
        val title: String,
        val message: String
    )

    // 通知ON/OFF（設定から渡す）
    data class Toggles(
        val dip: Boolean,
        val stop: Boolean,
        val breakout: Boolean,
        val zoneChange: Boolean
    )

    // 価格チェック1回ぶんの判定。
    // 戻り値: 更新後の状態（armedフラグ更新済み）と、出すべきアラート一覧。
    fun evaluate(state: EtfState, t: Toggles, now: Long = System.currentTimeMillis()): Pair<EtfState, List<Alert>> {
        // 鮮度ガード：7日超の古い価格では判定しない（古い値でのライン到達誤通知を防ぐ）。
        // armedフラグ・lastZoneは現状維持し、取得が復活したら次回から通常判定に戻る。
        if (Freshness.isInvalid(state.asOf, now)) return state to emptyList()
        val price = state.price ?: return state to emptyList() // 価格未取得なら判定不可
        val alerts = mutableListOf<Alert>()
        var s = state

        // --- 押し目（下抜けで通知）---
        // v1.49: 解除は「ライン+1%に戻った かつ 印が立ってから24時間」（ライン近辺の行き来で1日に何度も鳴るのを防ぐ）
        val (dipA, dipAt) = evalTimedLine(
            fire = state.dipPrice != null && price <= state.dipPrice,
            releaseByPrice = state.dipPrice == null || price > state.dipPrice * (1 + REARM),
            armed = state.dipArmed, armedAt = state.dipArmedAt, enabled = t.dip, now = now
        ) {
            alerts += Alert("押し目", "🟢 ${Symbol.display(state.ticker)} 押し目ライン到達",
                "${state.name}\n現在値 ${Money.format(state.ticker, price)}（押し目 ${Money.format(state.ticker, state.dipPrice)} 以下）。" +
                    reason(state, "買い時の押し目ゾーンです。"))
        }
        s = s.copy(dipArmed = dipA, dipArmedAt = dipAt)

        // --- 深押し（さらに下・買い増し）---
        val (deepA, deepAt) = evalTimedLine(
            fire = state.deepDipPrice != null && price <= state.deepDipPrice,
            releaseByPrice = state.deepDipPrice == null || price > state.deepDipPrice * (1 + REARM),
            armed = state.deepArmed, armedAt = state.deepArmedAt, enabled = t.dip, now = now
        ) {
            alerts += Alert("深押し", "🟢 ${Symbol.display(state.ticker)} 深押しライン到達",
                "${state.name}\n現在値 ${Money.format(state.ticker, price)}（深押し ${Money.format(state.ticker, state.deepDipPrice)} 以下）。" +
                    reason(state, "買い増し検討ゾーンです。"))
        }
        s = s.copy(deepArmed = deepA, deepArmedAt = deepAt)

        // --- 順張り（上抜けで通知）---
        s = s.copy(breakoutArmed = evalLine(
            fire = state.breakoutPrice != null && price >= state.breakoutPrice,
            release = state.breakoutPrice == null || price < state.breakoutPrice * (1 - REARM),
            armed = state.breakoutArmed, enabled = t.breakout
        ) {
            alerts += Alert("順張り", "🔵 ${state.ticker} 順張りライン突破",
                "${state.name}\n現在値 ${Money.format(state.ticker, price)}（順張り ${Money.format(state.ticker, state.breakoutPrice)} 以上）。上抜け・追加検討ゾーンです。")
        })

        // --- 損切り（保有中のみ・価格が損切りライン割れ）---
        s = s.copy(stopArmed = evalLine(
            fire = state.purchased && state.stopLossPrice != null && price < state.stopLossPrice,
            release = !state.purchased || state.stopLossPrice == null || price >= state.stopLossPrice * (1 + REARM),
            armed = state.stopArmed, enabled = t.stop
        ) {
            alerts += Alert("損切り", "🔴 ${state.ticker} 損切りライン割れ",
                "${state.name}\n現在値 ${Money.format(state.ticker, price)}（損切り ${Money.format(state.ticker, state.stopLossPrice)} 割れ）。撤退・損切りの検討を。")
        })

        // --- 週足RSI過熱利確（「RSI利確監視」=ONの銘柄のみ。利確規律のシグナル）---
        // RSIは週足の確定終値から計算した値（EtfState.weeklyRsi にキャッシュ済み）。
        // 判定・再armとも既存のラインと同じ armed フラグ方式。RSI未計算(null)なら現状維持。
        // 初回同期で既に閾値超えの場合も、既存ライン系と同じくその場で1回通知する
        // （armed=false始まりのfire即通知＝押し目ライン等の初回挙動に準拠）。
        if (state.rsiWatch) {
            val rsi = state.weeklyRsi
            // 過熱利確①：RSI>75 で1/3利確を検討
            s = s.copy(rsiTake1Armed = evalLine(
                fire = rsi != null && rsi > RSI_TAKE1,
                release = rsi != null && rsi < RSI_TAKE1 - RSI_REARM,
                armed = state.rsiTake1Armed, enabled = true
            ) {
                alerts += Alert("過熱利確①", "${Symbol.display(state.ticker)} 週足RSI過熱（利確①）",
                    "${state.name}\n週足RSI ${String.format("%.1f", rsi)} が ${RSI_TAKE1.toInt()} を超過。" +
                        "1/3利確を検討（週足RSI利確規律）。")
            })
            // 過熱利確②：RSI>80 でさらに1/3利確を検討
            s = s.copy(rsiTake2Armed = evalLine(
                fire = rsi != null && rsi > RSI_TAKE2,
                release = rsi != null && rsi < RSI_TAKE2 - RSI_REARM,
                armed = state.rsiTake2Armed, enabled = true
            ) {
                alerts += Alert("過熱利確②", "${Symbol.display(state.ticker)} 週足RSI過熱（利確②）",
                    "${state.name}\n週足RSI ${String.format("%.1f", rsi)} が ${RSI_TAKE2.toInt()} を超過。" +
                        "さらに1/3利確を検討（週足RSI利確規律）。")
            })
        }

        // --- 売り時点灯（保有中の日本株個別株のみ。ルールと根拠は SellRules 参照）---
        // 判定値（trailFired/ma50Fired）は日足の確定終値ベースでEtfRepositoryが計算済み。
        // ここでは armed フラグ方式で「点灯した瞬間だけ」通知する。
        // 解除（再arm）は SellRules のヒステリシス値で判定：
        //   ① トレール … 高値から-13%より浅く戻ったら解除（-15%↔-13%の間は現状維持）
        //   ② 50日線   … 終値が線+1%より上に戻ったら解除
        if (state.sellArmed && !state.sellExcluded && state.purchased) {
            val drop = state.sellDropPct
            // 直近確定終値（peakと下落率から復元。表示用）
            val lastPx = state.sellPeak?.let { p -> p * (1 + (drop ?: 0.0) / 100) }
            // ① トレール-15%
            s = s.copy(sellTrailArmed = evalLine(
                fire = state.sellTrailFired,
                release = drop != null && drop > -SellRules.TRAIL_REARM_PCT * 100.0,
                armed = state.sellTrailArmed, enabled = true
            ) {
                alerts += Alert("売り時", "🟠 ${Symbol.display(state.ticker)} 売り時サイン（高値-15%）",
                    "${state.name}\n急騰後の最高値 ${Money.format(state.ticker, state.sellPeak)} から " +
                        String.format("%.1f%%", drop ?: 0.0) + " 下落（終値 ${Money.format(state.ticker, lastPx)}）。\n" +
                        "検証（日本株1,837事象）では、上がりきった銘柄を持ち続けると中央値0.80倍、" +
                        "このサインで売ると1.06倍・勝率70%でした。売却か縮小の検討を。")
            })
            // ② 50日線割れ
            val ma = state.sellMa50
            s = s.copy(sellMa50Armed = evalLine(
                fire = state.sellMa50Fired,
                release = ma != null && lastPx != null && lastPx > ma * (1 + SellRules.MA_REARM),
                armed = state.sellMa50Armed, enabled = true
            ) {
                alerts += Alert("売り時", "🟠 ${Symbol.display(state.ticker)} 売り時サイン（50日線割れ）",
                    "${state.name}\n終値が50日移動平均 ${Money.format(state.ticker, ma)} を下回りました。\n" +
                        "急騰後の銘柄がトレンドを失ったサインです（検証：勝率71.5%）。売却か縮小の検討を。")
            })
            // 同時点灯の整理：一気に両方点いたら、より深刻な「高値-15%」だけ残す
            if (alerts.count { it.category == "売り時" } >= 2) {
                val trail = alerts.first { it.category == "売り時" && it.title.contains("高値-15%") }
                alerts.removeAll { it.category == "売り時" && it !== trail }
            }
        }

        // --- 同時発火の整理 ---
        // 一気に深押しラインまで下げた場合、「押し目」と「深押し」が同時に発火して
        // 内容が重複する。より深い「深押し」だけ残す。
        if (alerts.any { it.category == "深押し" }) {
            alerts.removeAll { it.category == "押し目" }
        }
        // RSIも同様：一気に80超えまで上げた場合は①②が同時発火するので、より強い「②」だけ残す。
        if (alerts.any { it.category == "過熱利確②" }) {
            alerts.removeAll { it.category == "過熱利確①" }
        }

        // --- ステージ(ゾーン)変化 ---
        // 現在のゾーンが前回と変わったら、その遷移を1回通知する。
        // 初回(lastZone未設定)やデータ無しでは通知せず記録だけ更新する。
        // 退出側に1%のヒステリシスをかけ、ライン境界での行き来による連発を防ぐ。
        // ライン到達/割れの通知が同時に出ているときは内容が重複するので出さない（記録だけ更新）。
        val prevZone = zoneOf(state.lastZone)
        val newZone = zoneForNotify(s, prevZone)
        if (newZone != Zone.NODATA) {
            // v1.49: 押し目・深押しの印が立ったまま（24時間の待ちの間）同じゾーンへ入り直した回は鳴らさない。
            // 鳴らすと、黙らせたライン通知の代わりに「通常→押し目」が鳴る（Fable の指摘）。
            // ゾーンそのものは据え置かない（据え置くと「押し目→通常」が最大24時間遅れて夜中に鳴る・点検役の指摘）
            // v1.52: 「入り直し」は浅い側から下がって入った回だけ（Zone は深刻な順に並ぶので ordinal が小さくなる向き）。
            // 深押し→押し目・損切り→深押しのように深い側から戻った回は、印が立ったままでも入り直しではない。
            // 黙らせると「深押し→押し目」が鳴らず、記録が深押しのまま残って次に「深押し→通常」と出る（2026-12-24 点検）
            val enteredFromShallower = prevZone == null || newZone.ordinal < prevZone.ordinal
            val reentryWhileArmed = enteredFromShallower &&
                ((newZone == Zone.DIP && state.dipArmed) || (newZone == Zone.DEEP && state.deepArmed))
            if (prevZone != null && prevZone != newZone && t.zoneChange && alerts.isEmpty() && !reentryWhileArmed) {
                alerts += Alert(
                    "ステージ変化",
                    "🔄 ${state.ticker} ステージ変化: ${prevZone.label} → ${newZone.label}",
                    "${state.name}\n現在値 ${Money.format(state.ticker, price)}\n${prevZone.label} → ${newZone.label} にステージが変わりました。"
                )
            }
            // v1.50: 黙って入り直した回は記録のゾーンを進めない（advisor の指摘）。
            // 進めると、次に +1% へ戻るたびに「押し目→通常」が往復ごとに鳴る。
            // 据え置くのは入り直しの回だけなので、最初に戻った回の「押し目→通常」はその場で1回鳴る（遅れない）
            val keepZone = reentryWhileArmed && prevZone != null
            s = s.copy(lastZone = if (keepZone) prevZone!!.name else newZone.name)
        }

        return s to alerts
    }

    /**
     * 通知を出せるかどうかを踏まえた判定（EtfRepository の2か所の判定はここを通す）。
     *
     * 通知が切られている間（canPost=false）に「鳴らすはずのアラート」が出た銘柄は、
     * 新しく立つはずだった到達の印（各 armed）を立てず、lastZone も据え置いて返す（印の解除は通す）。
     * 印を進めてしまうと、通知を戻しても同じラインは二度と鳴らない（LESSON-181）。
     * 設定で通知種別をオフにしたとき（evalLine の enabled=false）に印を進めないのと同じ考え方。
     *
     * やり直しの副作用（決めたこと）:
     *  ・通知OFFの間は毎回の判定で同じアラートが出ては捨てられる。判定は計算だけで通信も履歴の追記も
     *    しないので負荷は増えない（その間、履歴タブにライン到達は残らない）。
     *  ・通知を戻した次の回は「その時点の価格」で判定し直す。まだラインの内側なら鳴り、
     *    すでに戻っていれば鳴らない＝古い出来事が遅れて鳴ることはない。
     *  ・印（armed・lastZone）は画面の表示には使っていない（バッジは currentZone の生判定）。
     *
     * @param canPost 通知を実際に出せる状態か（NotificationHelper.canPostNotification の結果）
     * @param passes  通知グループのオンオフなど、鳴らしてよいアラートかの絞り込み。
     *                ここで落ちるもの（設定でオフのグループ）は従来どおり印を進める
     * @return 保存する状態と、実際に通知へ回すアラート
     */
    fun evaluateGated(
        state: EtfState,
        t: Toggles,
        now: Long,
        canPost: Boolean,
        passes: (EtfState, Alert) -> Boolean,
    ): Pair<EtfState, List<Alert>> {
        val (newState, alerts) = evaluate(state, t, now)
        val deliver = alerts.filter { passes(newState, it) }
        if (deliver.isEmpty() || canPost) return newState to deliver
        // 鳴らすものがあるのに出せない → 「新しく立った印」だけ戻す。印の解除（ラインから離れた）は通す。
        // 丸ごと判定前へ戻すと解除まで巻き戻り、鳴らし済みの銘柄がいったん戻って再びラインへ落ちたときに
        // 印が立ったままで、通知を戻しても鳴らない（点検役の指摘・2026-12-10）。
        // lastZone は据え置く（進めると、通知を戻した回に「ステージ変化」が出なくなる）。
        // evaluate が書き換えるのは下の8つの印・押し目/深押しの印の時刻・lastZone だけ（印を足したらここにも足す）
        val heldDip = state.dipArmed && newState.dipArmed
        val heldDeep = state.deepArmed && newState.deepArmed
        val held = newState.copy(
            dipArmed = heldDip,
            deepArmed = heldDeep,
            // 新しく立った印を戻したときは時刻も判定前へ戻す（解除はそのまま通す）
            dipArmedAt = if (heldDip == newState.dipArmed) newState.dipArmedAt else state.dipArmedAt,
            deepArmedAt = if (heldDeep == newState.deepArmed) newState.deepArmedAt else state.deepArmedAt,
            breakoutArmed = state.breakoutArmed && newState.breakoutArmed,
            stopArmed = state.stopArmed && newState.stopArmed,
            rsiTake1Armed = state.rsiTake1Armed && newState.rsiTake1Armed,
            rsiTake2Armed = state.rsiTake2Armed && newState.rsiTake2Armed,
            sellTrailArmed = state.sellTrailArmed && newState.sellTrailArmed,
            sellMa50Armed = state.sellMa50Armed && newState.sellMa50Armed,
            lastZone = state.lastZone,
        )
        return held to emptyList()
    }

    /**
     * 通知文の締めの一言。ラインの根拠が方式ごとに違うので、何を意味する到達なのかを添える。
     *   ADP型 … 配当王・貴族の個別株プール。ラインは「相対利回り＋高値からの下落率」から逆算した価格で、
     *           到達＝質は落ちていないのに叩き売られている状態（＝待ち構えていた場面）。
     *   MA200 … ETFの200日移動平均ベース。従来どおりの押し目。
     */
    private fun reason(state: EtfState, fallback: String): String = when (state.lineMethod) {
        AssetKind.METHOD_ADP ->
            "質ゲート通過の増配株が、平常より高い利回り水準まで売られています（配当割安の待ち構え）。減配・業績悪化が無いかだけ確認を。"
        else -> fallback
    }

    // 保存済みのゾーン名(Zone.name)を Zone へ。未設定・未知の値は null。
    private fun zoneOf(name: String): Zone? =
        if (name.isEmpty()) null else try { Zone.valueOf(name) } catch (e: Exception) { null }

    // 1ラインぶんの判定。
    // fire=true（ライン到達）かつ未通知 かつ 通知ON → onFire()して armed=true を返す。
    // release=true（ラインから1%以上離れて戻った）→ armed=false（次回また通知できる）。
    // どちらでもない（ラインとバッファの間）→ 現状維持（境界の小刻みな上下で連発させない）。
    // 押し目・深押しの解除に要る待ち時間（v1.49・2026-12-22 利用者決定「解除に24時間の待ち」）
    const val REARM_WAIT_MS = 24L * 60 * 60 * 1000

    // 時間待ちつきの1ラインぶんの判定（押し目・深押し用）。戻り値は (印, 印が立った時刻)。
    //   到達かつ未通知かつ通知ON → onFire() して (true, now)
    //   価格がライン+1%に戻り、かつ印から24時間たった → (false, 0)＝次にまた割れたら鳴らせる
    //   24時間たつ前に戻った → 印は立ったまま（行き来しても鳴らない）
    //   印の時刻が無い旧データ（0）は、以前どおり価格だけで解除する
    private inline fun evalTimedLine(
        fire: Boolean, releaseByPrice: Boolean, armed: Boolean, armedAt: Long,
        enabled: Boolean, now: Long, onFire: () -> Unit,
    ): Pair<Boolean, Long> {
        // 時計が戻って差が負になったときも待ち済みとみなす（印が外れないまま固まるのを防ぐ）
        val waited = armedAt <= 0L || now < armedAt || now - armedAt >= REARM_WAIT_MS
        return when {
            fire -> if (!armed && enabled) { onFire(); true to now } else armed to armedAt
            releaseByPrice && waited -> false to 0L
            else -> armed to armedAt
        }
    }

    /**
     * ラインの値が変わった銘柄は、押し目・深押しの24時間の待ちを外す【純関数・テスト対象】（v1.49）。
     * 待ちは「同じラインの行き来」を黙らせるためのもの。Notion の同期や200日線の再計算でラインが動いたのに
     * 前のラインの待ちを引き継ぐと、新しいラインへの到達が最大24時間鳴らない。
     * 印（armed）そのものは今までどおり価格で解除される（時刻を 0 にすると価格だけの解除に戻る）。
     */
    fun resetArmTimesIfLinesMoved(old: EtfState?, new: EtfState): EtfState {
        if (old == null) return new
        // v1.50: 1%未満の小さな動きは「同じライン」とみなす（自動ラインが毎日少しずつ書き換わっても待ちが外れないように）
        val dipAt = if (sameLine(old.dipPrice, new.dipPrice)) new.dipArmedAt else 0L
        val deepAt = if (sameLine(old.deepDipPrice, new.deepDipPrice)) new.deepArmedAt else 0L
        return if (dipAt == new.dipArmedAt && deepAt == new.deepArmedAt) new
        else new.copy(dipArmedAt = dipAt, deepArmedAt = deepAt)
    }

    /** 2つのラインが「同じ」か（どちらも無い・または差が1%未満）。null と値の組は別のラインとみなす */
    internal fun sameLine(a: Double?, b: Double?): Boolean = when {
        a == null || b == null -> a == b
        a == b -> true
        else -> kotlin.math.abs(a - b) < kotlin.math.abs(a) * 0.01
    }

    private inline fun evalLine(fire: Boolean, release: Boolean, armed: Boolean, enabled: Boolean, onFire: () -> Unit): Boolean {
        return when {
            fire -> if (!armed && enabled) { onFire(); true } else armed
            release -> false
            else -> armed
        }
    }

    // UI用：現在のゾーン（バッジ表示）。深刻な順に判定。
    enum class Zone(val label: String) {
        STOP("損切り"), DEEP("深押し"), DIP("押し目"), BREAKOUT("順張り"), NORMAL("通常"), NODATA("—")
    }

    fun currentZone(state: EtfState, now: Long = System.currentTimeMillis()): Zone {
        val price = state.price ?: return Zone.NODATA
        // 鮮度ガード：7日超の古い価格ではゾーンを判定しない（バッジは「—」になる）
        if (Freshness.isInvalid(state.asOf, now)) return Zone.NODATA
        if (state.purchased && state.stopLossPrice != null && price < state.stopLossPrice) return Zone.STOP
        if (state.deepDipPrice != null && price <= state.deepDipPrice) return Zone.DEEP
        if (state.dipPrice != null && price <= state.dipPrice) return Zone.DIP
        if (state.breakoutPrice != null && price >= state.breakoutPrice) return Zone.BREAKOUT
        return Zone.NORMAL
    }

    /**
     * 押し目ラインまであと何%か（一覧の並べ替えと表示の単一の真実の源＝DRY）。
     *   0未満 … 既に押し目を下回っている（＝発火中。数値が小さいほど深い）
     *   0以上 … あと何%下がれば押し目に届くか
     *   null  … 価格かラインが無くて判定できない（並べ替えでは最後に置く）
     * 監視対象が90行規模になり「今見るべき銘柄」が埋もれるため、この距離で並べる。
     */
    fun dipGapPercent(state: EtfState, now: Long = System.currentTimeMillis()): Double? {
        val price = state.price ?: return null
        // 鮮度ガード：7日超の古い価格では距離を出さない（並べ替えでは末尾に置かれる）
        if (Freshness.isInvalid(state.asOf, now)) return null
        val dip = state.dipPrice ?: return null
        if (dip <= 0) return null
        return (price - dip) / dip * 100.0
    }

    /** 押し目（または深押し）に到達しているか＝発火中。タブの絞り込みに使う。 */
    fun isFired(state: EtfState): Boolean =
        currentZone(state).let { it == Zone.DIP || it == Zone.DEEP }

    // 通知・記録用のゾーン判定（退出側に1%ヒステリシス）。
    // 悪化方向（より深刻なゾーンへ落ちる）は即時反映。
    // 改善方向は、前ゾーンの境界ラインから1%離れるまで前ゾーンを維持して、
    // 境界ぴったりの価格で「押し目⇄通常」の変化通知が連発するのを防ぐ。
    // ※UIバッジの currentZone はヒステリシス無しの生判定のまま（表示は常に最新の実態）。
    private fun zoneForNotify(state: EtfState, prev: Zone?): Zone {
        val raw = currentZone(state)
        if (prev == null || prev == raw || raw == Zone.NODATA) return raw
        if (raw.ordinal < prev.ordinal) return raw  // 悪化（STOPが最も深刻）は遅らせない
        val price = state.price ?: return raw
        val stay = when (prev) {
            Zone.STOP -> state.purchased && state.stopLossPrice != null && price < state.stopLossPrice * (1 + REARM)
            Zone.DEEP -> state.deepDipPrice != null && price <= state.deepDipPrice * (1 + REARM)
            Zone.DIP -> state.dipPrice != null && price <= state.dipPrice * (1 + REARM)
            Zone.BREAKOUT -> state.breakoutPrice != null && price >= state.breakoutPrice * (1 - REARM)
            else -> false
        }
        return if (stay) prev else raw
    }
}
