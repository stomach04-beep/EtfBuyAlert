import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.etfbuyalert"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.etfbuyalert"
        minSdk = 31
        targetSdk = 36
        // 2026-07-29: グループ表示→月次ライン→判定見直し→まとめ通知→週足RSI→MA200端末内計算
        // →4タブ化→★ブックマーク と8回の機能追加を経て 1.0 のままだったので実態へ。
        versionCode = 56
        // 2026-08-16: 価格チェックの遅延（最大13時間の空白）を修正
        // ＝アラーム自己連鎖へ移行・ネットワーク制約の撤去・電池最適化除外の導線を設定画面へ
        // 2026-08-20 v1.22: 履歴の頑健化（分配金調整済みを優先・偽の値飛びを除去）。
        // 売り時判定とNotionへ書き戻すMA200線の土台なので汚染がPC側へ伝播していた
        // 2026-08-29 v1.23: 値飛び除去を「単発スパイクのみ」へ修正（本物の水準シフト以降の
        // 履歴が黙って打ち切られていた）／ライン書き戻し失敗の分離リトライ／朝サマリの要約化
        // （5,120字上限で先頭しか読めなかった）／監視タブに検索／設定の健全性チェック／
        // 通知タップで銘柄へ直行／閉場中スキップ／ホーム画面ウィジェット（2x2）
        // 2026-09-25 v1.24: 読めない保存ファイルを日時付きの別名へ退避（固定名.bakの上書きで元データが消えるのを防ぐ）
        // 2026-09-25 v1.25: 沈黙警告は通知を出せたときだけ「警告済み」と履歴に記録
        // 2026-10-23 v1.28: 監視タブと詳細画面の見た目を表示の決まり（UiKit）へ（機能は不変）
        // 2026-10-24 v1.29: 前日比の色（プラス＝緑・マイナス＝赤）を v1.27 までの仕様に戻した（ユーザー指示）
        // 2026-10-24 v1.30: 見出し（アプリ名など上の部分）と中身の境目に1本の線を入れた（ユーザー指示・機能は変更なし）
        // 2026-10-25 v1.31: 下タブと監視の中のタブの2段をやめ見出し下の横タブ（監視／履歴）1段＋設定は歯車に。前日比の色を＋赤・−青に（APP_RULES.md A2・A4・A5・B3）
        // 2026-11-01 v1.33: 見出しの左にアプリアイコン、見出しとタブの後ろに Gemini で描いた絵を敷いた（案3-3・UiKit の HeaderBackdrop／HeaderAppIcon）
        // 2026-11-26 v1.37: 割安の加点（Notion「割安加点」列・PC の value-screen/notify_value が書く）を監視カードの札と通知文の1行に出す
        // 2026-11-29 v1.38: UiKit を配り直し（7章 小さな動き）、全消去は滑らせて確定・★の切替でぽんと膨らむ
        // 2026-11-29 v1.39: 監視の一覧を下に引いて更新（標準の PullToRefreshBox・更新ボタンと同じ処理）
        // 2026-11-29 v1.40: UiKit 8章を監視と詳細に（ゾーンが前回から変わった印・価格が変わると一瞬光る・チャートを長押しでなぞって終値を読む）
        // 2026-12-10 v1.44: Notion 取得の失敗文から例外の英語・HTTP番号を消した（H1）／絞り込みの札の列を端まで送っても隣のタブへ移らない／次回アラームを取得の前に予約
        // 2026-12-10 v1.45: 価格が1件も取れなかった朝は、朝サマリを送っても沈黙の時計を進めない（本文の先頭に警告の1行）。
        //                   進めると取得が止まったままでもアプリ内の沈黙の見張りが黙っていた（横断点検 6-2）
        // 2026-12-13 v1.46: 主画面のタブの並び順を設定画面で入れ替えられるようにした（共通部品 TabOrder・APP_RULES.md A9）
        // 2026-12-21 v1.48: PC の画面試験を足し、文字の欠け・薄い札を直した（監視カードの札と名前・履歴の札の色・詳細の一言）
        // 2026-12-22 v1.49: 仕様点検の判断待ち3件。押し目・深押しの解除に24時間の待ち／売り時は確定足の日付が進んだら再計算
        //                   （日本株の締めは16時台から）／200日線に取引中の今日の足を混ぜない（共通部品 ConfirmedBars）
        // 2026-12-22 v1.50: 24時間の待ちの間に押し目を2往復すると出口の「押し目→通常」が毎回鳴った穴を直す
        //                   （黙って入り直した回はゾーンの記録を進めない）／ラインの1%未満の書き換えでは待ちを外さない
        // 2026-12-24 v1.51: 通知履歴の「クリア」に確認を付けた（押すと確認なしで全部消えていた）
        // 2026-12-24 v1.52: 深押しから押し目へ戻った回の「深押し→押し目」が鳴らず、記録が深押しのまま残る穴を直す
        //                   （「入り直し」は浅い側から下がって入った回だけに絞る）
        // 2026-12-24 v1.53: Notion トークンの保存ファイルを端末のバックアップと機種変更の転送から外し、入力欄をパスワード用のキーボードにした（LESSON-403）
        // 2026-12-25 v1.54: 履歴0件・検索0件の画面に線画。売り時点灯の橙の丸と設定の緑のチェックを、文字と同じ色の線の印に替えた（表示だけ）
        // 2026-12-29 v1.54.1: 年をまたいでも前後180日以内は日時の時刻を出す（元日の前の晩の記録・年末の来年の予定。表示だけ）
        // 2027-01-01 v1.54.2: 年をまたいでも、前後180日以内の日付は曜日つきで出す（元日に見る前の日が「2026/12/31」となり曜日が消えていた。LESSON-426）。表示だけの変更
        versionName = "1.54.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    // 単体試験で android.util.Log などを呼んでも落ちないようにする（NotionReadRowsTest・v1.41）
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    // Navigation Compose
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // WorkManager
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // OkHttp (network)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Gson (JSON parsing + data persistence)
    implementation("com.google.code.gson:gson:2.10.1")

    // Material Icons Extended
    implementation("androidx.compose.material:material-icons-extended")

    // ViewModel Compose
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.6.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.6.1")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// ---- PC の画面試験の土台（AndroidStudioProjects の pc_screen_setup.py が入れた。スマホに入る物は変わらない） ----
android {
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // この PC は空きメモリが少ないので上限を決める。固まったときは10分で打ち切る
                it.maxHeapSize = "1024m"
                it.maxParallelForks = 1
                // スマホと同じ字体で描く（字体は phone_font.py が作る）
                val phoneFonts = File(System.getProperty("user.home"), ".pc-screen-fonts")
                if (File(phoneFonts, "fonts").isDirectory) it.classpath = files(phoneFonts) + it.classpath
                it.timeout.set(Duration.ofMinutes(10))
                // 試験で本当に動いた部品の記録。変えた画面が試験に入っているかを quiet_install.py が見る
                it.jvmArgs("-Xlog:class+load=info:file=build/pc-classes.log")
            }
        }
    }
}

dependencies {
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.work:work-testing:2.10.0")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
