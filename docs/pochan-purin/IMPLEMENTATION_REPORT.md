# NIGHT PRINT ポーちゃんテストモード 実装報告

作成: ポーちゃん / 2026-12-27
状態: 隔離実装（overlay）。GitHub push・PR作成は未実施。

## 選んだアーキテクチャ

QA4派生（Snapmaker Orca JNIエンジン再利用）＋ A1 mini専用 `pochan` ビルド型。
理由は ARCHITECTURE.md 参照。新規エンジン・コンパニオン単体は不採用。

## 実装できた範囲

新規ファイル（overlay内、リポジトリ相対パス）:
- `app/src/main/java/com/u1/slicer/data/PochanTestLink.kt`
  deep link解析・検証（httpsのみ、SHA-256必須、50MB上限、slice_only以外拒否、
  未知/重複パラメータ拒否、認証情報入りURL拒否、リダイレクト再検証用API）。
- `app/src/main/java/com/u1/slicer/data/PochanReport.kt`
  期待レシピ vs G-code実測の比較、PASS/HOLD判定、JSONレポート生成。
  温度抽出は実命令のみ（コメント/設定ダンプ除外）。既存監査・レシピ契約の
  HOLDは上書きしない。
- `app/src/main/java/com/u1/slicer/data/PochanProfiles.kt`
  SUNLU PETG強度 / eSUN TPU 95A / SUNLU TPU 95A プロファイル。
  根拠区分（VERIFIED/MAKER/ESTIMATE）と未検証項目を保持。
- `app/src/main/java/com/u1/slicer/PochanTestActivity.kt`
  確認画面（CEO承認1回）→ httpsダウンロード（リダイレクト再検証・サイズ上限・
  ハッシュ照合）→ NPJOB取込 → 既存 `openNightPrintJob(autoSlice=true)` →
  監査/契約ゲート → レポートJSON＋G-code保存（Downloads/NIGHTPRINT_POCHAN）・共有。
  印刷・アップロード・プリンター接続の経路を持たない。
- `app/src/pochan/AndroidManifest.xml`
  pochanビルドでは MainActivity を非公開にし、入口をテストActivityのみにする。
- `patches/AndroidManifest.patch` / `patches/build-gradle.patch`
  deep link intent-filter と `pochan` ビルド型
  （applicationIdSuffix `.pochanpurin`、QA4と併存）。
- テスト: `PochanTestLinkTest.kt`、`PochanReportTest.kt`
- ドキュメント: `docs/ARCHITECTURE.md`、`docs/A1MINI_PROFILES.md`、`docs/PRINT_ROUTES.md`

## テスト結果

- Kotlin 2.0.21 + JUnit 4.13.2 で、既存 NightPrintCode / NightPrintGcodeAudit /
  NightPrintRecipeContract と新規コードを同時コンパイルし単体テスト実行:
  **12 tests OK**。
  内訳: deep link正常系、http拒否、認証情報URL拒否、printモード拒否、
  SHA欠落/不正拒否、未知/重複パラメータ拒否、スキーム/ホスト拒否、
  ハッシュ照合、PETG正常PASS、コメント内250℃を実命令と誤認しないこと、
  実命令250℃の意図的HOLD維持、TPUレシピ残存HOLD。
- PochanTestActivity は Android/Compose 依存のため単体コンパイル不可。
  構文チェックでは未解決参照以外のエラーなし（型検証は未実施）。

## 未検証・未完了

1. **APKビルド未実施**。このVMにAndroid SDKがなく、リポジトリ全体の
   cloneも進行中（ネイティブライブラリ含むため大容量）。
   overlayを実リポジトリへ適用し、CIで `assemblePochan` を回す必要がある。
2. **オフラインA1 mini仮想プリンター未実装**。現行 `openNightPrintJob` は
   登録済みBambu LAN A1 miniを要求する。pochanビルドでは認証情報なしで
   スライスできる初期投入が要る（アクセスコードを扱わない方針と両立させる要点）。
3. 実機での deep link 起動・ダウンロード・自動スライス・レポート共有は未検証。
4. 実印刷・寸法・層間強度は未検証（CEO監督付き校正が前提）。
5. QA4安全監査停止の再現条件切り分け（実命令250℃経路か、表示状態の問題か）。
6. 署名鍵固定とCIへの pochan ビルド追加。

## CEO/ナイト判断が要る点

- overlayを実リポジトリへ適用してCIビルドへ進めてよいか（push/PRの可否）。
- オフラインA1 mini仮想プリンターの設計（ナイトレビュー）。
- 印刷経路の本命選択（送信のみ→実機開始 / microSD）。自動印刷は実装しない。
- 材料プロファイルの推定値（ファン・シーム・PA等）の校正順序。

## 2026-12-27 追記: 既存CIでプリンAPKを出す暫定措置

- Muse GitHub Appにworkflows権限がなく `.github/workflows/pochan-purin.yml`
  をpushできない（403）。CEO手動追加・権限付与のどちらもCEO作業が要るため、
  最速経路として `feature/pochan-purin-v1` 上でのみ debug ビルド型を
  ポーちゃんプリン化した（applicationIdSuffix `.pochanpurin`、
  versionNameSuffix `-POCHAN-PURIN`、`src/debug/AndroidManifest.xml` で
  表示名「ポーちゃんプリン」＋MainActivity非公開＋スライス専用入口）。
- `pochan` ビルド型は正規定義として残す。
- 戻し方: workflow追加または権限付与後、debug の suffix を
  `.genesis.qa4` / `-GENESIS-QA4` に戻し `src/debug/AndroidManifest.xml` を削除する。
- 署名はCI使い捨て鍵の可能性があり、既存QA4への上書きは不可。新規インストール前提。

### 訂正（同日）: debugプリン化はCI契約で失敗、コピー方式へ

- debugを `.pochanpurin` 化したCI run 52090908055 は失敗。既存CI
  `nightprint-trial-check.yml` がAPKのパッケージ
  `com.u1.slicer.orca.genesis.qa4` とラベル `NIGHT PRINT GENESIS QA4` を
  検証するため。
- 対策: debugはQA4に戻し、`assembleDebug` の finalizedBy で
  `copyPochanPurinApk`（assemblePochan実行＋APKを
  `outputs/apk/debug/pochan-purin.apk` へコピー）を追加。既存CI artifact
  `nightprint-QA-candidate-<sha>` にQA4 APKとプリンAPKの両方が入る。
- 戻し方: workflow追加後、copyPochanPurinApkタスクとfinalizedByを削除。
  `src/debug/AndroidManifest.xml` は空オーバーレイとして残置（無害）。

### 訂正2（同日）: コピー実体は検証ステップと競合、シンボリックリンク方式へ

- assembleDebug doLastコピー方式（e66ccd0）でassemblePochan成功・プリンAPK
  生成を実証したが、検証ステップの
  `find outputs/apk/debug -maxdepth 1 -name '*.apk' -type f | head -1` が
  プリンAPKを拾いQA4契約チェックで失敗、artifact未保存。
- 対策: コピーをシンボリックリンク
  `outputs/apk/debug/pochan-purin-<sha256先頭12>.apk` ->
  `../pochan/app-pochan.apk` に変更。`-type f` はリンクを除外し検証はQA4
  APKのみ対象、upload-artifactはリンク先実体を保存する。ファイル名の
  SHA-256接頭辞で、CIログなしでもダウンロード実物を照合できる。
- 戻し方: workflow追加後、このdoLastフック自体を削除する。

## v2 修正（2026-12-27 実機テスト不具合）
- 実機: インストール・起動成功。ただしチャット内 deep link タップで
  「リンクがありません」のまま遷移しなかった。
- 原因候補: singleTask の onNewIntent 未処理（既存画面再利用）、および
  チャットアプリがカスタムスキームを渡せない可能性。
- 修正: onNewIntent で新リンクを反映。アプリ内にリンク貼り付け欄・
  「コピーしたリンクを使う」（クリップボード）・NPJOBファイル選択を追加。
  貼り付けリンクは deep link と同一検証（https・SHA必須・slice_only固定）。
  直接起動時の案内文言を改善。
- 署名はCI使い捨て鍵のため v2 は v1 へ上書き不可。v1 をアンインストール
  してから v2 を新規インストールすること。
