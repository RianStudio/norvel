# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#参与贡献与工程边界)

**本地加密优先、零知识云同步的私人数字伙伴（支持跨模型连续人格与双时态情景记忆）。**

[English](README.md) · **简体中文** · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md)

[系统架构](docs/SYSTEM_ARCHITECTURE.md) · [安全模型](docs/SECURITY_MODEL.md) · [贡献指南](CONTRIBUTING.md) · [安全政策](SECURITY.md) · [开发路线图](docs/DEVELOPMENT_PLAN.md) · [验证指南](docs/VERIFICATION.md)

Norvel 围绕一个核心理念构建：无论底层切换哪家云端大模型（Gemini / DeepSeek / Claude / OpenAI）或更换主力手机，你的伙伴始终保持同一个人格与一段持续演进的关系，而且服务器永远看不到你的任何对话或记忆明文。

---

## 界面预览

| 跨模型连续对话 | 四维长期人物档案 | 双时态情景记忆卡片 | 托管模型配额与 E2EE 同步 |
| :---: | :---: | :---: | :---: |
| ![跨模型连续对话](docs/assets/screenshot-chat.png) | ![四维长期人物档案](docs/assets/screenshot-summary.png) | ![双时态情景记忆卡片](docs/assets/screenshot-memory.png) | ![托管模型配额与 E2EE 同步](docs/assets/screenshot-mine.png) |
| 切换至 Gemini 2.5 Flash 后自然续聊并保留周末改期约定。 | 四维长期记忆与短期/长期容量仪表，随时查看、编辑与按需压缩。 | 端侧 SQLCipher 维护有效与已过时情景卡片，防止新旧事实冲突。 | 托管多模型切换、日月配额透传与零知识 E2EE 云同步状态一览。 |

---

## 为什么做 Norvel？

现有 AI 伴侣产品普遍存在三个结构性痛点：

- **模型绑定与人格失忆**：更换底层模型或服务商后，原本培养的说话风格与相处默契立刻清零。
- **碎片化多会话**：对话被迫拆成无数独立窗口，无法沉淀成一段连续演进的共同经历。
- **服务端明文沉淀**：用户的提示词、个人经历与隐私笔记常被平台落盘留存甚至写入日志。

Norvel 选择以 **设备端 SQLCipher 加密数据库** 为唯一权威状态载体，将全部日常交互统一在单一持续对话流（`CompanionDialogue`）中，通过**双时态情景记忆卡片**处理事实更迭，并让云端仅承担**无状态 AI 中继 + 零知识密文同步库**职责。

---

## 架构一览

```mermaid
flowchart LR
  subgraph Device["设备端加密库 (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue 与 RianStudio 界面"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall 本地混合召回 (7 语种分词 + TF-IDF + 时间衰减)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["无状态 Rust 后端 (norvel-account · Axum)"]
    GW["托管 AI Gateway (SSE 流式代理 + 日月配额 · 对话零落盘)"]
    Vault["E2EE 同步库 (PostgreSQL + Redis · 仅存盐值、Nonce 与密文)"]
  end

  subgraph LLMs["可随时热切换的上游大模型"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (内存透传，不落盘)" --> GW
  UI -. "可选客户端直连 BYOK" .-> Models
  GW -- "统一格式流式转发" --> Models
  Crypto -- "不透明密文 + 单调版本号" --> Vault
```

---

## 核心特性

- **单一持续对话与跨模型人格不漂移**
  - 不拆碎片化多会话；热切换底层云端模型时保留同一段共同经历与对话现场。
- **四层人格情景记忆（SQLCipher 4.20 + Room v13）**
  1. `persona_profile`：人格核心设定、相处默契及 3–5 组跨模型说话风格锚点。
  2. `companion_memory`：四维长期档案（关于你 / 相处默契 / 重要经历与情绪 / 当前约定）+ 带时间戳近期轮次。
  3. `episodes`：双时态情景记忆卡片（`event_at` / `valid_from` / `superseded_at`，区分 `active` 与 `superseded` 状态避免过期事实冲突），支持压缩自动提炼与界面手动管理。
  4. `EpisodeRecall` 本地混合检索：支持 7 语种端侧分词（Unicode NFKC、拉丁重音及 `ß` 折叠、中日文字符/假名二元切分、韩文音节分词）结合对数 TF/平滑 IDF、指数时间衰减与重要度加权，在严格字节预算内只注入相关度达标的活跃记忆。
- **零知识 E2EE 端到端加密云同步库（Argon2id + AES-256-GCM）**
  - 用户恢复口令仅在本机经 `Argon2id` 派生 256 位主密钥；各实体绑定 AAD 后使用 `AES-256-GCM` 在端侧加密，再经增量版本锁 `/v1/sync/push` / `/v1/sync/pull` 同步。
  - 无状态 Rust 服务端（PostgreSQL + Redis）仅存盐值、参数、校验密文、单调版本号与密文块，绝不接触口令、密钥与明文。
- **托管 AI Gateway（无明文落盘）与 BYOK 并存**
  - Rust 服务内置流式 SSE 代理、日/月 token 配额计量与 Prometheus `/metrics`，仅记次数与 token 用量元数据；亦保留本机 Android Keystore 加密自填 Key（BYOK）入口。
- **本机优先工具链与 RianStudio 设计系统**
  - 支持 7 种语言 Android 界面（`English`、`简体中文`、`日本語`、`한국어`、`Español`、`Deutsch`、`Français`）、应用内语言即时切换及 Android 13+ 分应用语言配置；按语种自动匹配的本机严格离线 TTS 朗读、离线语音识别（`sherpa-onnx`；当前内置 Zipformer 模型为中文）、显式单次视觉提问、本地复查提醒及日历/邮件外部编辑器审阅交接；界面采用 RianStudio Warm Companion 主题与 Apache-2.0 矢量图标。

---

## 欢迎参与贡献（路线图与可认领方向）

无论你擅长 Android 客户端、Rust 后端、端侧检索/AI、密码学还是桌面/Apple 端开发，都非常欢迎加入完善 Norvel：

| 方向 | 技术栈 | 可优先切入的贡献点 |
| --- | --- | --- |
| **端侧记忆与检索** | `Kotlin / AI` | 为 `EpisodeRecall` 增加本地向量 + BM25 混合重排、在现有 7 语种分词之上补充词形还原，以及情景时间线/记忆关系可视化界面。 |
| **模型接入与 AI Gateway** | `Rust / Kotlin` | 在 `norvel-account` 中扩展 Ollama 及更多 OpenAI 兼容上游、支持 Prompt Caching 透传与流式工具调用适配。 |
| **多端客户端补齐** | `Swift / JVM / Web` | 将 `clients/ios`、`clients/macos`、Desktop JVM 与 `clients/web`（HPKE）推进至与 Android 主端 `app.rianstudio.norvel` 能力对齐。 |
| **语音、视觉与无障碍** | `Android / ONNX` | 补充多语种 `sherpa-onnx` 离线语音模型包、优化 VAD/唤醒词灵敏度，并打磨 TalkBack 及平板/折叠屏多窗体验。 |
| **零知识同步与安全审计** | `Rust / Crypto` | 实现多端同步冲突可视化解决界面、输出跨平台 E2EE 加解密测试向量（`Argon2id` + `AES-256-GCM` AAD）及独立安全审计。 |

---

## 快速构建与测试

### Rust 服务端（`norvel-account` / `norvel-relay`）

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --offline
```

### Android 主应用（`app.rianstudio.norvel`）

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## 参与贡献与工程边界

欢迎通过 GitHub Issues、Discussions 提出想法或直接提交 Pull Request。在提交改动前，请务必守住以下三条不可妥协的系统边界：

1. **服务端绝不明文落盘**：不得在 `server/account` 的数据库、缓存或日志中保存用户提示词、回复、人格档案、情景卡片或笔记明文。
2. **仅使用合乎 Google Play 规范的官方 API**：不得在普通发行版 `app.rianstudio.norvel` 中引入 Root、ADB、Shizuku、无障碍绕过或 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 等受限权限。
3. **显式音视频授权与确定性工具审批**：麦克风与摄像头默认关闭且须有清晰可见的采集指示；所有外部副作用操作必须经过确定性用户审批层，模型输出本身不具备工具执行授权权力。

提交 PR 前请先跑通对应端单元测试与 Lint 检查；详细协作约定见 [CONTRIBUTING.md](CONTRIBUTING.md)，安全漏洞私密披露请通过 [SECURITY.md](SECURITY.md)，完整验证指令与数据库迁移核验说明见 [docs/VERIFICATION.md](docs/VERIFICATION.md)。

---

## 开源协议与署名要求

本项目采用 **Apache License 2.0** 开源（见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)）。

允许商业使用、修改与分发，但须完整保留版权声明与 `NOTICE` 署名说明；`Norvel` 与 `RianStudio` 品牌标识归 **RianStudio** 所有，不随源码许可一并授权。
