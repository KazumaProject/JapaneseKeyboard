<p align="center"><a href="#english">English</a>　·　<a href="docs/keyboards.md">キーボード一覧</a>　·　<a href="docs/features.md">変換と入力補正</a>　·　<a href="CONTRIBUTING.md">貢献について</a></p>

<a href="https://github.com/user-attachments/assets/37a537d4-989f-41aa-9495-3223da8f8db3"><img src="https://github.com/user-attachments/assets/8736be87-8c75-472c-bb8e-fb6dcd043fe6" width="100%" alt="スミレ 日本語キーボード。す・み・れとフリック入力して、候補から「スミレ」を確定する様子"></a>

<p align="center"><strong>スミレは、オフラインで使える Android 向け日本語キーボードです。</strong><br><a href="https://github.com/user-attachments/assets/37a537d4-989f-41aa-9495-3223da8f8db3">「すみれ」をフリック入力する動画を見る（6秒）</a></p>

<p align="center"><a href="https://play.google.com/store/apps/details?id=com.kazumaproject.markdownhelperkeyboard"><img src="https://github.com/user-attachments/assets/21621e37-e1d4-4295-9852-27b191c0e39f" width="29%" alt="Google Play"></a>&nbsp; <a href="https://f-droid.org/packages/com.kazumaproject.markdownhelperkeyboard.lite.fdroid/"><img src="https://github.com/user-attachments/assets/f7d73b87-6819-4d50-8e79-7cde520d2174" width="29%" alt="F-Droid Lite"></a>&nbsp; <a href="https://github.com/KazumaProject/JapaneseKeyboard/releases"><img src="https://github.com/user-attachments/assets/06a4e1ba-265d-49bb-99a5-369485b30f4c" width="29%" alt="GitHub Releases"></a></p>

## はじめ方

1. **インストール**　上のリンクからスミレを入れます。F-Droid では Lite 版を配布しています。
2. **有効にする**　スミレを開き、**設定に進む** をタップして、キーボードの一覧でスミレをオンにします。
3. **入力する**　文字入力欄を開き、キーボードの切り替えボタンからスミレを選びます。

## スミレを知る

| ガイド | 内容 |
| :--- | :--- |
| [キーボード一覧](docs/keyboards.md) | 9種類のキーボードを GIF で見比べる |
| [日本語変換と入力補正](docs/features.md) | Nazuna、フリックの誤字補正、濁点・小文字の省略補正 |

<details>
<summary>数式を入力する</summary>

「設定 → 計算・単位換算候補 → 数式候補を表示」を有効にすると、入力中の簡易記法や LaTeX 数式を候補欄で組版できます。通常の候補の後、全角候補の前に同じ数式の `[文字]` と `[TeX]` を表示し、タップするとそれぞれ Unicode 文字列または `$` のない正規化 LaTeX ソースを確定します。自動確定や自動置換は行いません。

| 入力例 | `[文字]` | `[TeX]` |
|:--|:--|:--|
| `25^2` | `25²` | `25^{2}` |
| `1/2` | `½` | `\frac{1}{2}` |
| `sqrt(x^2+y^2)` | `√(x²+y²)` | `\sqrt{x^{2}+y^{2}}` |

</details>

<details>
<summary>設定一覧</summary>

「画面/操作」は設定画面を開いたり操作を実行したりする項目です。Zenz と Gemma の設定は Full 版で表示されます。

#### 共通

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| 言語 | 設定で表示する言語 | OFF |
| 設定のバックアップ | 設定をエクスポート | 画面/操作 |
| 設定のバックアップ | 設定をインポート | 画面/操作 |
| キーボード | キーボードの選択 | 画面/操作 |
| キーボード | 位置とサイズの設定(縦画面) | 画面/操作 |
| キーボード | 位置とサイズの設定(横画面) | 画面/操作 |
| キーボード | 横画面で全画面入力を許可 | 通常端末: OFF / small端末: ON |
| キーボード | キー・変換候補の文字サイズ | 画面/操作 |
| キーボード | キーボード背景画像 | 画面/操作 |
| キーボード | 背景画像の表示方法 | フィット |
| キーボード | キーボード背景画像を解除 | 画面/操作 |
| キーボード | キーボード背景動画 | 画面/操作 |
| キーボード | 背景動画の画質 | 高画質 |
| キーボード | キーボード背景動画を解除 | 画面/操作 |
| 変換候補 | N-Best | 4 |
| 変換候補 | 変換キーで文節を分割 | OFF |
| 変換候補 | 左右キーで文節を移動 | OFF |
| 変換候補 | ショートカットツールバー | OFF |
| 変換候補 | 変換候補タブ | OFF |
| 変換候補 | 候補タブの並び順 | 画面/操作 |
| 変換候補 | 変換欄の高さ | 画面/操作 |
| 変換候補 | 変換欄の高さ(横画面) | 画面/操作 |
| 変換候補 | 変換候補の列数 | 1 |
| 変換候補 | 変換候補の列数(横画面) | 1 |
| 変換候補 | パスワード入力時の変換候補 | ON |
| 変換候補 | 候補ハイライト時の削除キー動作 | ON |
| 変換候補 | ローマ字変換候補を表示 | OFF |
| 変換候補 > タイピングミス補正 | フリック（日本語） | OFF |
| 変換候補 > タイピングミス補正 | タイピングミス補正のしきい値 | 3000 |
| 変換候補 > タイピングミス補正 | QWERTY（英語） | OFF |
| 機能 | フリック・トグル入力 | OFF |
| 機能 | 削除キーの左フリック | ON |
| 機能 | 元に戻す機能 | OFF |
| 機能 | クリップボードの内容を変換欄に表示 | ON |
| 機能 | クリップボード タップで候補から削除 | OFF |
| 機能 | 半角スペースの利用 | OFF |
| 機能 | ライブ変換 β | OFF |
| 機能 | 修飾キー省略入力 | OFF |
| 機能 | 修飾キー省略入力のしきい値 | 1900 |
| 機能 | 変換キー長押しで AI 変換候補を追加する | OFF |
| 機能 | スペース長押しでカーソル移動 | OFF |
| 機能 | 最後に使ったキーボードを表示 | OFF |
| 機能 | フリック入力の感度 | 100 |
| ショートカットツールバー | ショートカットツールバーのカスタマイズ | 画面/操作 |
| 記号キーボード | 記号キーボードの初期画面 | 絵文字 |
| クリップボードの履歴 | クリップボードの履歴 | 画面/操作 |
| 操作 | 入力待機時間 | 1000 |
| バイブレーション | バイブレーションの有無 | ON |
| バイブレーション | キー押下音の有無 | OFF |
| バイブレーション | キー押下音の音量 | 0 |
| バイブレーション | バイブレーションのタイミング | 両方 |
| バイブレーション | 長押し時間 | 300 |
| ローマ字変換 | ローマ字変換のカスタマイズ | 画面/操作 |
| アプリについて | 使用した Open Source のライブラリ | 画面/操作 |
| アプリについて | アプリのバージョン | 画面/操作 |

#### かな入力

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| かな入力 レイアウトの設定 | 文字のサイズ | 画面/操作 |
| かな入力 レイアウトの設定 | IME 切り替えボタン | ON |
| かな入力 レイアウトの設定 | 英字入力は QWERTY | OFF |
| かな入力 レイアウトの設定 | キーガイドの表示 | OFF |

#### スミレ入力

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| スミレ入力キーボード | 文字サイズ | 画面/操作 |
| スミレ入力キーボード | キーの配置 | トグル入力 |
| スミレ入力キーボード | 入力スタイル | 通常入力 |
| スミレ入力キーボード | 英字入力は QWERTY | OFF |
| スミレ入力キーボード | フリックガイドの表示 | OFF |
| スミレ入力キーボード | ドーナツ入力の設定 | 画面/操作 |

#### QWERTY

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| QWERTY キーボード | キーのサイズ | 画面/操作 |
| QWERTY キーボード | パスワード入力時 | OFF |
| QWERTY キーボード | 上フリックを有効にする | OFF |
| QWERTY キーボード | 下フリックを有効にする | OFF |
| QWERTY キーボード | ローマ字キーボードの全角スペース | OFF |
| QWERTY キーボード | ポップアップウィンドウの表示 | ON |
| QWERTY キーボード | カーソルボタン | OFF |
| QWERTY キーボード | 句読点ボタン | OFF |
| QWERTY キーボード | 数字キー | OFF |
| QWERTY キーボード | IME 切り替えボタン | ON |
| QWERTY キーボード | 記号キーマップの表示 | OFF |
| QWERTY キーボード | ローマ字/英語切り替えキー | ON |
| QWERTY キーボード | Shift直後の1文字だけ大文字 | OFF |
| QWERTY キーボード | 数字キーボード切り替え時の入力モード | OFF |

#### カスタム

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| カスタムキーボード | 文字サイズ | 画面/操作 |
| カスタムキーボード | ２文字以上の出力を自動で確定 | ON |
| カスタムキーボード | 未入力時の表示 | ON |
| カスタムキーボード | カスタムローマ字での全角nの動作 | ON |
| カスタムキーボード | フリックガイドの表示 | OFF |

#### タブレット

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| タブレット | タブレットのレイアウト | ON |

#### 辞書

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| システムユーザー辞書 | システムユーザー辞書の作成 | 画面/操作 |
| N-gram | N-gram補正 | 画面/操作 |
| NG ワード | NG ワードを有効にする | ON |
| NG ワード | 非表示にする単語の一覧 | 画面/操作 |
| 学習辞書 | 学習辞書 | ON |
| 学習辞書 | 先頭の変換候補を学習 | OFF |
| 学習辞書 | 学習辞書で予測変換 | OFF |
| 学習辞書 | 予測変換 | 2 |
| ユーザー辞書 | ユーザー辞書 | ON |
| ユーザー辞書 | 予測変換 | 2 |
| 定型文 | 定型文 | ON |
| 分類辞書 | 収録カテゴリをグループ表示・個別に切替 | 初期OFF（既存の選択は保持） |

同梱する分類辞書の版・カテゴリ・出典は[辞書ライセンス一覧](docs/licenses/DICTIONARIES.md)を参照してください。「辞書」設定の「分類別辞書」でグループを展開し、各辞書を個別にON/OFFできます。開閉状態を保存し、設定検索からは対象のグループを自動展開します。新規カテゴリは初期OFFで、既存カテゴリの選択は保持します。外部辞書画面とも有効状態を共有します。候補ラベルは設定に従って表示します。

#### Zenz

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| zenz の設定 | AI による予測変換を有効にする | OFF |
| zenz の設定 | タイピング修正を有効にする | OFF |
| zenz の設定 | zenz で変換候補を並び替える | OFF |
| zenz の設定 | モデルの読み込み元 | 画面/操作 |
| zenz の設定 | zenz で使用するプロフィールの設定 | 空 |
| zenz の設定 | 右側の文脈を利用する | OFF |
| zenz の設定 | zenz の連続推論の待ち時間（デバウンス） | 300 |
| zenz の設定 | zenz の変換コンテキストの上限 | 32 |
| zenz の設定 | zenz の最大のコンテキスト数 | 512 |
| zenz の設定 | zenz が使用するスレッド数 | 4 |

#### Gemma

| カテゴリ | 設定 | 初期値 |
|:--|:--|:--|
| Gemma 翻訳 | Gemma 4 を有効にする | OFF |
| Gemma 翻訳 | Gemma 実行バックエンド | CPU のみ |
| Gemma 翻訳 | 翻訳先の言語 | 英語 |
| Gemma 翻訳 | Gemma 4 モデルの読み込み | 画面/操作 |
| Gemma 翻訳 | Gemma プロンプト管理 | 画面/操作 |

</details>

## フィードバック

**現在、プルリクエスト（PR）は受け付けていません。**

不具合の報告や機能の提案は [Issues](https://github.com/KazumaProject/JapaneseKeyboard/issues) へお寄せください。[投稿ガイドを読む →](CONTRIBUTING.md)

## プロジェクト情報

<details>
<summary>ビルド手順と配布版の違い</summary>

#### ビルド環境

| Tool           | Version                    |
|:---------------|:---------------------------|
| Android Studio | Rabbit 1 (2026.2.1) or newer |
| Gradle Plugin  | 9.4.1                      |
| Gradle         | 9.6.0                      |
| Android SDK    | API 37 (Android 17)        |
| Gradle JDK     | JetBrains Runtime 25 (Android Studio) |

SDK Manager で Android 17（API 37）の SDK Platform をインストールしてください。
Kotlin は AGP の組み込みサポートを使用します。Java/Kotlin のコンパイル対象は 17 です。
ABI ごとのバージョン番号と APK ファイル名を維持するため、現在は
`android.newDsl=false` で旧 Variant API を使用しています。AGP 10 への更新前に移行が必要です。

#### ビルド手順

```bash
# 1. リポジトリをクローン
git clone https://github.com/KazumaProject/JapaneseKeyboard.git
cd JapaneseKeyboard

# 2. USBデバッグを有効にしたデバイス/エミュレータでビルド & インストール
./gradlew installDebug
```

#### Zenz モデルをビルド時に生成する

`zenz` モジュールは、開発機のビルド時に Hugging Face から量子化済みのGGUFモデルを取得し、APK/AAB に同梱します。アプリ実行時には通信しないため、`INTERNET` 権限は不要です。

```bash
./gradlew installDebug
```

必要に応じて以下も上書きできます。

```properties
# local.properties
zenzModelRepo=Miwa-Keita/zenz-v3.2-xsmall-gguf
zenzModelRevision=4f5423f0fad41a73b1242eb96fe5c12ae4fdca83
zenzModelQuantization=Q5_K_M
zenzModelAssetName=ggml-model-Q5_K_M.gguf
# 公開モデルなので通常は不要
# zenzModelHfToken=hf_xxx
```

このモードではモデルを `zenz/build/generated/assets/zenzModel/main/ggml-model-Q5_K_M.gguf` に出力して APK/AAB に同梱します。Python 3 が必要で、初回は `huggingface_hub` を自動で入れます。

#### 配布バリアント

このプロジェクトでは `edition` と `channel` の 2 軸で APK を出し分けます。

- `fullStandard`: 既定の全部入り版。Nazuna、Zenz、Gemma を含みます
- `liteStandard`: 軽量版。Nazuna、Zenz、Gemma を含みません
- `liteFdroid`: F-Droid 向け軽量版。Nazuna、Zenz、Gemma を含みません

`fullFdroid` は意図的に無効化しています。

各バリアントの `applicationId` は次の通りです。

- `fullStandard`: `com.kazumaproject.markdownhelperkeyboard`
- `liteStandard`: `com.kazumaproject.markdownhelperkeyboard.lite`
- `liteFdroid`: `com.kazumaproject.markdownhelperkeyboard.lite.fdroid`

ローカルで unsigned release APK を作る場合は次を使います。

```bash
./gradlew assembleFullStandardReleaseUnsigned
./gradlew assembleLiteStandardReleaseUnsigned
./gradlew assembleLiteFdroidReleaseUnsigned
```

署名付き release APK を作る場合は `local.properties` に署名情報を設定したうえで次を使います。

```bash
./gradlew assembleFullStandardRelease
./gradlew assembleLiteStandardRelease
./gradlew assembleLiteFdroidRelease
```

生成物は `app/build/outputs/apk/<variant>/...` に出力されます。GitHub Actions の release workflow でも同じ 3 バリアントを tag push 時にビルドします。

</details>

<details>
<summary>変換の仕組み</summary>

キー入力から候補表示までの処理フローは以下の通りです。コアな変換ロジックは、LOUDSトライ木辞書とN-gram言語モデルに基づいています。

```text
+----------------------+      +----------------------+
|   Input (Key Event)  | ---> |  Candidate Generation|
+----------------------+      |  (LOUDS Dictionary)  |
                               +-----------+----------+
                                           |
+----------------------+      +----------+-----------+
| Suggestion Rendering | <--- |   Ranking (N-gram)   |
+----------------------+      +----------------------+
```

詳細は[DeepWikiの技術ドキュメント](https://deepwiki.com/KazumaProject/JapaneseKeyboard)をご参照ください。

</details>

<details>
<summary>プライバシーとセキュリティ</summary>

スミレは Android の `INTERNET` 権限を要求しません。端末の音声認識を使う場合はマイク権限を使用します。脆弱性の報告先は[セキュリティポリシー](SECURITY.md)をご覧ください。

</details>

<details>
<summary>謝辞とライセンス</summary>

本プロジェクトは、以下の素晴らしい技術や資料に支えられています。

* **Mozc Project**: [google/mozc](https://github.com/google/mozc) (BSD-3-Clause)
* **Classified dictionaries / 分類辞書**: Source-specific terms for the bundled categories. See [dictionary notices / 辞書ライセンス](THIRD-PARTY-NOTICES.md).
* 書籍『[日本語入力を支える技術](https://www.amazon.co.jp/dp/4774149934)』
* その他多数のオープンソースライブラリ

### ライセンス

ライセンス・出典・通知原文の一覧は [ライセンス情報ドキュメント](docs/licenses/README.md) を参照してください。

**MIT License** © 2024 Kazuma Naka — 詳細は [`LICENSE`](LICENSE) ファイルをご覧ください。

</details>

---

## English

**Sumire is an offline Japanese keyboard for Android.** Type kana with flick gestures or use a QWERTY layout for romaji. Japanese text conversion runs on your device.

### Get started

1. Install Sumire from [Google Play](https://play.google.com/store/apps/details?id=com.kazumaproject.markdownhelperkeyboard), [F-Droid (Lite)](https://f-droid.org/packages/com.kazumaproject.markdownhelperkeyboard.lite.fdroid/), or [GitHub Releases](https://github.com/KazumaProject/JapaneseKeyboard/releases).
2. Open Sumire and follow the prompt to enable it in Android’s keyboard settings.
3. Tap a text field and choose Sumire from the keyboard switcher.

Save names in your personal dictionary, assign shortcuts to snippets, or create a custom layout. You can also move the floating keyboard within easy reach.

[Keyboard demos (Japanese)](docs/keyboards.md) · [Nazuna and input correction (Japanese)](docs/features.md)

### Feedback

**We are currently not accepting pull requests.** Please use [Issues](https://github.com/KazumaProject/JapaneseKeyboard/issues) for bug reports and feature requests. [Read the posting guide →](CONTRIBUTING.md)

Sumire does not request the Android `INTERNET` permission. The device speech recognizer requires microphone access. For security issues, follow the [security policy](SECURITY.md).

[Build instructions (Japanese)](#プロジェクト情報) · [MIT License](LICENSE) · [Credits and notices](docs/licenses/README.md)
