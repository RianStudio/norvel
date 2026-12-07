# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#コントリビュート)

**ローカル暗号化優先・ゼロ知識クラウド同期を備えた、クロスモデル連続パーソナリティ＆バイテンポラル（双時態）エピソード記憶対応 AI パートナー。**

[English](README.md) · [简体中文](README.zh-CN.md) · **日本語** · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md)

[システム設計](docs/SYSTEM_ARCHITECTURE.md) · [セキュリティモデル](docs/SECURITY_MODEL.md) · [開発計画](docs/DEVELOPMENT_PLAN.md) · [検証ガイド](docs/VERIFICATION.md)

Norvel はひとつのシンプルな考えから設計されています。クラウドの AI モデル（Gemini / DeepSeek / Claude / OpenAI）を切り替えたり機種変更したりしても、パートナーの人格がリセットされたり、これまでの共有体験が失われたり、サーバーへ記憶の平文が渡ったりしてはならない、という思想です。

---

## スクリーンショット

| クロスモデル連続対話 | 4 セクション長期記憶 | バイテンポラル記憶カード | マネージド AI＆E2EE 同期 |
| :---: | :---: | :---: | :---: |
| ![クロスモデル連続対話](docs/assets/screenshot-chat.png) | ![4 セクション長期記憶](docs/assets/screenshot-summary.png) | ![バイテンポラル記憶カード](docs/assets/screenshot-memory.png) | ![マネージド AI＆E2EE 同期](docs/assets/screenshot-mine.png) |
| Gemini 2.5 Flash へ切り替えても予定や口調をそのまま継承。 | 短期ウィンドウ・長期容量メーター付きの 4 層アーカイブ。 | 端末内 SQLCipher で「有効」と「更新済み（古い事実）」を構造管理。 | モデル切り替え・日次/月次トークン残量・ゼロ知識 E2EE 状態を表示。 |

---

## なぜ Norvel なのか？

既存の AI パートナー製品には、大きく 3 つの構造的な課題があります。

- **モデル依存と人格のドリフト**：プロバイダやモデルを切り替えると、話し方や関係性・文脈が途切れてしまう。
- **断片化されたセッション**：会話が無数のスレッドに分断され、1 つの継続的な関係として積み上がらない。
- **サーバー側の平文保持**：プロンプトや記憶、個人のタイムラインがクラウドの DB やログに平文で残る。

Norvel は **SQLCipher で暗号化された端末内ボルト** を唯一の信頼できる情報源（Single Source of Truth）とし、すべての対話を 1 本の連続したスレッド（`CompanionDialogue`）へ統合します。時間変化は **バイテンポラル（双時態）エピソードカード** として明示的にモデル化し、クラウド側は **ステートレスな AI リレー＋ゼロ知識暗号化同期ストア** としてのみ機能します。

---

## アーキテクチャ概要

```mermaid
flowchart LR
  subgraph Device["端末内暗号化ボルト (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue & RianStudio UI"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (7 言語トークナイザ + TF-IDF + 時間減衰)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["ステートレス Rust バックエンド (norvel-account · Axum)"]
    GW["マネージド AI Gateway (SSE ストリーミング + 日次/月次クォータ · プロンプト非保存)"]
    Vault["E2EE 同期ボルト (PostgreSQL + Redis · Salt・Nonce・暗号文のみ保存)"]
  end

  subgraph LLMs["動的に切り替え可能な上流 LLM"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (メモリ内通過のみ)" --> GW
  UI -. "任意のクライアント直接 BYOK" .-> Models
  GW -- "正規化済みストリーミング転送" --> Models
  Crypto -- "不透明な暗号文 + 単調増加バージョン" --> Vault
```

---

## 主な機能

- **モデルを跨いでも一貫した単一パートナー体験**
  - すべての会話が 1 本の連続したスレッド（`CompanionDialogue`）に統合されており、対話の途中でプロバイダやモデルをホットスワップしても人格と文脈が途切れません。
- **4 層パーソナリティ＆バイテンポラルエピソード記憶（`Room v13` + `SQLCipher 4.20`）**
  1. **Layer 1 · `persona_profile`**：人格の中核設定、蓄積された信頼関係（Rapport）、トーンの揺れを防ぐ最大 5 件のクロスモデル発話スタイルアンカー。
  2. **Layer 2 · `companion_memory`**：4 セクション構成の長期サマリー（*あなたについて / 関係性 / 共有した出来事と感情 / 現在の約束*）＋タイムスタンプ付き直近ターン。
  3. **Layer 3 · `episodes`**：圧縮時に自動抽出または手動管理できる構造化バイテンポラル・エピソードカード（`event_at`、`valid_from`、`superseded_at`、`status = active | superseded`、感情・トピックタグ、重要度）。古い事実と新しい事実の衝突を構造的に防ぎます。
  4. **端末内ハイブリッド想起（`EpisodeRecall`）**：7 言語対応トークナイザ（Unicode NFKC・ラテン発音区別符号/`ß` 正規化・漢字/仮名バイグラム・ハングル分割）、対数 TF・平滑化 IDF スコアリング、重要度重み付け、指数時間減衰により、厳格なバイト予算内で関連性の高いアクティブ記憶だけを注入します。
- **ゼロ知識 E2EE クラウド同期ボルト（`Argon2id` + `AES-256-GCM`）**
  - ユーザーのリカバリパスフレーズから端末側で `Argon2id`（`argon2id-v1`）により 256-bit ボルト鍵を導出。
  - 各レコード（`persona_profile`、`companion_memory`、`episodes`、`memories`）はエンティティメタデータを AAD として束縛した `AES-256-GCM` で端末暗号化してから送信します。
  - ステートレスな Rust バックエンド（`server/account`、PostgreSQL + Redis）が保存するのは Salt、KDF パラメータ、クライアント鍵検証データ、単調バージョン番号、Nonce、不透明な暗号文のみであり、サーバー側の復号能力・平文保存・平文ログ出力は一切ありません。
- **マネージド AI Gateway＋任意 BYOK**
  - OpenAI 互換／Anthropic 上流を正規化する SSE ストリーミングプロキシ（`norvel-account`）、ユーザー別の日次/月次トークンクォータ、Prometheus `/metrics` を搭載（使用回数・トークン数のみ記録し、プロンプトと応答は非保存）。Android Keystore 暗号化による自己 API キー持ち込み（BYOK）にも対応します。
- **ローカル優先ツール群と RianStudio デザインシステム**
  - ハードウェア裏付けの Android Keystore 鍵保護、7 言語対応 Android UI（`English` / `简体中文` / `日本語` / `한국어` / `Español` / `Deutsch` / `Français`）＋アプリ内言語スイッチャー＆ Android 13+ アプリ別言語対応、言語自動判定による完全オフライン TTS 再生、`sherpa-onnx` オフライン音声認識（同梱 Zipformer モデルは現在中国語対応）、明示的同意に基づく単発カメラ視覚 Q&A、ローカル復習リマインダー、外部カレンダー／メール下書きへの承認付き引き継ぎを搭載。UI は **RianStudio Design System**（`Warm Companion` パレット）と独自 Apache-2.0 ベクターアイコンで統一されています。

---

## 開発への参加・コントリビュート領域（ロードマップ）

Android、Rust、オンデバイス検索/AI、暗号技術、マルチプラットフォームクライアントなど、あらゆる分野のコントリビューターを歓迎します。

| 領域 | 技術スタック | 優先度の高い貢献アイデア |
| --- | --- | --- |
| **オンデバイス記憶・検索** | `Kotlin / AI` | `EpisodeRecall` へのローカル埋め込みベクトル＋BM25 ハイブリッドリランキング追加、7 言語トークナイザ上の形態素解析／ステミング強化、エピソードタイムライン／記憶グラフ UI。 |
| **LLM 連携＆AI Gateway** | `Rust / Kotlin` | `norvel-account` への Ollama および汎用 OpenAI 互換上流の追加、Prompt Caching ヘッダ対応、ストリーミングツール呼び出しアダプタ。 |
| **マルチプラットフォーム対応** | `Swift / JVM / Web` | `clients/ios`、`clients/macos`、Desktop JVM、`clients/web`（HPKE）を Android 版 `app.rianstudio.norvel` 相当の機能水準へ引き上げ。 |
| **音声・視覚・アクセシビリティ** | `Android / ONNX` | 多言語 `sherpa-onnx` オフライン ASR/TTS パックの追加、VAD／ウェイクワード調整、TalkBack およびタブレット／折りたたみ端末向けレイアウト改善。 |
| **ゼロ知識同期・セキュリティ** | `Rust / Crypto` | マルチデバイス競合解消 UI、クロスプラットフォーム E2EE テストベクタ公開（`Argon2id` + `AES-256-GCM` AAD）、独立セキュリティ／暗号監査。 |

---

## リポジトリ構成

| ディレクトリ | 説明 |
| --- | --- |
| `android/ai-device` | コンシューマー向け Android メインアプリ（`app.rianstudio.norvel`、Kotlin / Jetpack Compose / Room + SQLCipher） |
| `android/rian-theme` | RianStudio Material 3 Expressive テーマトークン、Roboto Flex タイポグラフィ＆Apache-2.0 アイコン |
| `android/shared-ui` | アダプティブナビゲーション足場、Markdown レンダラー＆共通 Jetpack Compose コンポーネント |
| `android/account` | 統合コンパニオンチャット UI、アカウントログイン／セルフサービス＆Keystore セッション永続化 |
| `server/account` | ステートレス Rust バックエンド（`norvel-account`）：Axum、SQLx PostgreSQL、Redis、マネージド AI Gateway＆E2EE 同期ボルト |
| `server/relay` | ピア連携モード向けの任意 E2E TLS Rust リレー（`norvel-relay`） |
| `clients/*` | マルチプラットフォームクライアント（Android、Desktop JVM、iOS、macOS、Web HPKE）と共通モジュール |
| `protocols/` | 署名付き交換・ペアリング・メモリ・リレープロトコル仕様（`MEMORY_V1.md`、`PAIRING_V1.md`、`RELAY_V1.md`） |
| `docs/` | プロダクトビジョン、PRD、システム設計、セキュリティ境界、ロードマップ＆ADR |

---

## クイックスタート

### 1. Rust アカウント・マネージド AI Gateway・E2EE 同期サーバー

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

Docker Compose デプロイ（`PostgreSQL 17` + `Redis 7` + `norvel-account`）の詳細は [server/account/README.md](server/account/README.md) と [server/account/compose.yaml](server/account/compose.yaml) を参照してください。

### 2. Android アプリ（`app.rianstudio.norvel`）

ユニットテスト、デバッグ／リリース APK（R8 難読化・圧縮有効）、Android Lint をビルドします（`local.properties` または `ANDROID_HOME` で Android SDK 設定が必要）：

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## セキュリティとプライバシーの約束

- プロンプト、チャット応答、パーソナリティプロファイル、エピソードカード、ノートの平文が PostgreSQL・Redis・サーバーログへ保存／出力されることは**決して**ありません。
- 本番アプリでは `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、Root、ADB、Shizuku、ユーザー補助サービスによる制約回避を一切使用しません。
- マイクおよびカメラはデフォルトで無効であり、ユーザーの明示的操作と視覚的インジケータ付きでのみ稼働します。
- 外部副作用（メール／カレンダー引き継ぎ、ノート作成、タスク通知）には確定的なユーザー承認が必須であり、モデル出力にツール実行権限は与えられません。

---

## コントリビュート

Issue、Discussion、設計提案、バグ報告、Pull Request を心より歓迎します。

PR を提出する際は、以下の 3 つの譲れないアーキテクチャ原則を必ず維持してください。

1. **サーバー側ゼロ平文**：`server/account` のデータベース、キャッシュ、ログにユーザーのプロンプト・応答・パーソナリティ・エピソード・ノートの平文を一切保存・記録しないこと。
2. **Google Play 準拠の公式 Android API のみ使用**：`app.rianstudio.norvel` に Root、ADB、Shizuku、アクセシビリティサービス自動化、または `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 等の制限対象権限を導入しないこと。
3. **明示的同意と確定的ツール承認境界**：マイク／カメラはデフォルトオフ＋可視インジケータを維持し、副作用アクションはモデル生出力ではなく確定的な承認ゲートを経由させること。

PR 作成前には関連テストスイート（`cargo test --workspace --offline`、Android ユニットテスト＆Lint、対象時は Swift テスト）の通過をご確認ください。詳細な検証手順とスキーマ移行確認は [docs/VERIFICATION.md](docs/VERIFICATION.md) に記載されています。

---

## ライセンスと著作権表示

本プロジェクトは **Apache License, Version 2.0** のもとで公開されています（詳細は [LICENSE](LICENSE) および [NOTICE](NOTICE) を参照）。

著作権表示および `NOTICE` 内の帰属表示を保持する限り、商用利用・改変・再配布が許可されます。`Norvel` および `RianStudio` の名称・ブランドロゴの商標権は **RianStudio** に帰属し、ソースコードライセンスには含まれません。
