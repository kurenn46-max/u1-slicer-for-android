# NIGHT PRINT ポーちゃん A1 mini専用アプリ アーキテクチャ判断

作成: ポーちゃん / 2026-12-27

## 結論

**QA4派生（Snapmaker Orca JNIエンジン再利用）＋ A1 mini専用テストビルド** を採用する。
新規スライサーエンジンは書かない。コンパニオン単体にもしない。

## 比較

| 案 | 長所 | 短所 | 判定 |
|---|---|---|---|
| A. QA4派生・別ビルド型 | Orca JNI、NPJOB、レシピ契約、G-code監査、A1 mini経路が既にある。実スライス実績あり（V3: 2時間26分・37.18g） | 本体が大きく、MainActivity/ViewModelが巨大。ビルドはCI依存 | **採用** |
| B. 新規アプリ＋エンジン再利用 | UIをA1 mini専用に最適化できる | JNI連携・設定Composer・監査を再実装する工数が大きく、既存の安全ゲートを失う | 不採用 |
| C. コンパニオンアプリ | 小さく安全。リンク起動とレポート表示に特化できる | 自前でスライスできず、結局QA4操作が残る。ポーちゃんが自分でテストできない | 不採用 |
| D. エンジン新規開発 | 自由度最大 | 最高品質に最速で到達しない。検証資産ゼロからになる | 不採用 |

## 採用形

- ビルド型 `pochan`（applicationIdSuffix `.pochanpurin`）でQA4・安定版と併存。
- 入口は `PochanTestActivity` のみ。`src/pochan` マニフェストで MainActivity を
  非公開にし、印刷・アップロード・プリンター接続UIへ到達できない。
- deep link `pochan-purin://slice?url=<https>&sha256=<64hex>&mode=slice_only`
  → CEO確認1回 → ダウンロード＋ハッシュ検証 → NPJOB取込 →
  既存 `openNightPrintJob(autoSlice=true)` → 既存監査/レシピ契約ゲート →
  JSONレポート＋G-code保存/共有。
- 材料プロファイルは `PochanProfiles` に根拠・未検証付きで定義。
- 印刷経路は本アプリに持たない。推奨は「送信のみ→実機画面でCEO開始」または
  microSD。詳細は PRINT_ROUTES.md。自動印刷は実装しない。
  アクセスコード等の認証情報は入力・保存・送信しない。

## 既知の統合課題（実機ビルド前に要対応）

1. `openNightPrintJob` は登録済みBambu LAN A1 miniを要求する。
   pochanビルドでは認証情報なしの「オフラインA1 mini」仮想プリンターを
   初期投入し、スライス専用で通す必要がある。LAN登録を強制しないことが
   A1 mini専用化の要点。
2. APKビルドはAndroid SDK＋ネイティブライブラリが必要で、このVMでは未実施。
   CI（既存GitHub Actions）で pochan ビルド型を追加して検証する。
3. QA4画面の安全監査停止は、実命令250℃がある経路では意図的HOLD（PR #9）。
   コメント内テンプレートのみの場合は監査コード上は実命令として扱われない
   （`substringBefore(';')`）ため、実機で再現条件を切り分ける。
4. 署名鍵固定。CIの使い捨て鍵で上書きインストールできない問題を避ける。
