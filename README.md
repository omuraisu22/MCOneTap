# ワンタップ鯖 (MCOneTap)

Android スマホ単体で Minecraft Java版サーバーを立てるアプリ。

> ## ⚠️ v0.7 以前を使っている人へ
> v0.8 から、アプリの「署名」（作った人を証明する印）が新しくなりました。
> そのため、古い版の上にそのまま上書きインストールすることはできません。
> 古い版をアンインストールすると、**ワールドなどのデータも一緒に消えます。** 次の順番で進めてください。
>
> 1. アプリでサーバーを停止する
> 2. スマホの `Android/data/com.onetap.mcserver/files/server/` フォルダを、まるごと別の場所へコピーする
>    （Android 11 以降はスマホのファイルアプリからこのフォルダを開けないことが多いです。PC に USB でつないで、PC 側にコピーするのが確実です）
> 3. 古いワンタップ鯖をアンインストールする
> 4. 新しい APK をインストールする（**まだ起動ボタンは押さない**。押すと新しいワールドが作られ、戻したワールドと混ざってしまいます）
> 5. コピーしておいた `server` フォルダを、`Android/data/com.onetap.mcserver/files/` の中に戻す（`com.onetap.mcserver` や `files` のフォルダがなければ、同じ名前で作る）
> 6. アプリの起動ボタンを押す
>
> 古い版の署名鍵は公開されてしまったため、今後「古い版のアップデート」と称する APK が配られても、
> このリポジトリの Releases ページ以外から入手したものは入れないでください。

## 使い方
1. `MCOneTap.apk` をスマホに入れる（「提供元不明のアプリ」を許可）
2. 「Minecraft EULA に同意する」にチェック（長押しでEULAを表示）
3. 緑の「起動」ボタンをタップ → 以降は毎回ワンタップ
   - 初回のみ Java(TermuxのOpenJDK 25、約110MB) とサーバー本体を自動ダウンロード（Wi-Fi推奨、空き容量400MB程度必要）
4. 「稼働中」になったら表示された IP に、同じ Wi-Fi の PC から接続

- 統合版(スマホ/Switch/Xbox/PS)から参加: 「統合版からも参加OK」にチェック（Paperのみ）。Geyser + Floodgate + ViaVersion を自動導入し、同じIPのポート 19132 で入れます。同じWi-Fiならフレンドタブの「LANゲーム」にも表示されます
- 停止: 赤ボタン or 通知の「停止」（ワールドは自動保存）
- コマンド: 下の欄に `op 名前` などを入力
- 詳細設定: 停止中に起動ボタンを長押し（Java再取得 / JRE URL手動指定 / ワールド初期化）
- ワールド等の保存先: `Android/data/com.onetap.mcserver/files/server/`

## ビルド
```
./gradlew assembleDebug
```
※ targetSdk 28 にしているのは、Android 10 以降でアプリ内に展開した Java を実行するため（Playストアには出せません。直接インストール用）。

## 仕組み
- Java: Termux の OpenJDK 25 (Android/bionic 向けビルド) と依存ライブラリを初回起動時にダウンロード
- 起動: `native/launcher.c` (jniLibs に `libjavalauncher.so` として同梱) が `libjli.so` の `JLI_Launch` を呼ぶ
- サーバー本体: PaperMC Fill API (v3) → 旧 v2 API → Mojang 公式 (Vanilla) の順に取得

## ネイティブランチャーの再ビルド
```
NDK=$ANDROID_HOME/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin
$NDK/aarch64-linux-android26-clang -O2 -fPIE -pie -o app/src/main/jniLibs/arm64-v8a/libjavalauncher.so native/launcher.c -ldl
```

## ダウンロードしたものの確認（ハッシュ照合）
アプリがダウンロードするものは、配布元が公開している「ハッシュ」（ファイルの指紋のような値）と照合し、
一致したものだけを展開・実行します。一致しなければファイルを捨ててエラーにします。

| ダウンロードするもの | 照合に使う値 |
| --- | --- |
| Java とライブラリ（Termux の .deb） | Termux の索引ファイル（Packages）の `SHA256` と `Size` |
| Paper（サーバー本体） | PaperMC Fill API の `checksums.sha256` と `size`（予備の旧 v2 API では `sha256`） |
| Vanilla（サーバー本体） | Mojang のバージョン情報の `sha1` と `size`（バージョン情報そのものも一覧の `sha1` で照合） |
| Geyser / Floodgate（統合版用） | GeyserMC のダウンロード API の `sha256` |
| ViaVersion（統合版用） | Hangar API の `sha256Hash` と `sizeBytes` |

できないこと・対象外のもの:
- 索引ファイルや API の返事は HTTPS（暗号化された通信）を信頼して受け取っています。配布元やミラーが丸ごと乗っ取られて、
  索引とファイルの両方を書き換えられた場合は、この照合では防げません。防げるのは、転送中の破損や、索引と中身が食い違う改ざんです。
  （Termux の索引の GPG 署名の検証まではしていません）
- 詳細設定で自分で指定した Java の URL は、照合相手のハッシュがないので照合できません。信頼できる配布元のものだけを使ってください。
- サーバーが起動した後に、サーバーやプラグインが自分でダウンロードするもの（Paper が初回起動時に取りに行く Mojang 公式の jar など）は、
  このアプリの照合の対象外です（Paper はこの jar を自分でハッシュ確認しています）。

## リリース（署名とビルド）
`v` で始まるタグを push すると、GitHub Actions がリリース用の鍵で署名した APK をビルドして Releases に公開します。
```
git tag v0.8 && git push origin v0.8
```
- リリース用の署名鍵とパスワードは、リポジトリには置きません。GitHub の Secrets から受け取ります
  （`RELEASE_KEYSTORE_BASE64` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`）。
  1つでも欠けているとワークフローは失敗して止まります。
- 自分の PC でリリース版を作るときは、リポジトリ直下に `keystore.properties` を作ります（Git には入りません）。
  ```
  storeFile=../mconetap-release.keystore
  storePassword=（鍵ファイルのパスワード）
  keyAlias=mconetap
  keyPassword=（鍵のパスワード）
  ```
  そのうえで `./gradlew assembleRelease` を実行します。ファイルがなければ、分かりやすいエラーで止まります。
- 普段の動作確認用の `./gradlew assembleDebug` は、鍵がなくてもビルドできます（PC ごとの標準のデバッグ鍵で署名されます）。
  デバッグ版はリリース版と署名が違うので、リリース版の上に上書きインストールはできません。
- v0.7 までは、テスト用の鍵をリポジトリに公開して使っていました。この鍵は「漏れたもの」として扱い、v0.8 から新しい鍵に切り替えています。
  古い鍵は過去のコミット履歴に残っていますが、もう使っていません。
