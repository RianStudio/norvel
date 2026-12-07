# Norvel

**本地加密优先、零知识云同步的私人数字伙伴（支持跨模型连续人格与双时态情景记忆）。**

[English README](README.md) · [系统架构](docs/SYSTEM_ARCHITECTURE.md) · [安全模型](docs/SECURITY_MODEL.md) · [开发路线图](docs/DEVELOPMENT_PLAN.md) · [验证指南](docs/VERIFICATION.md)

Norvel 围绕一个核心理念构建：无论底层切换哪家云端大模型（Gemini / DeepSeek / Claude / OpenAI）或更换主力手机，你的伙伴始终保持同一个人格与一段持续演进的关系，而且服务器永远看不到你的任何对话或记忆明文。

---

## 核心特性

- **单一持续对话与跨模型人格不漂移**
  - 不拆碎片化多会话；热切换底层云端模型时保留同一段共同经历与对话现场。
- **四层人格情景记忆（SQLCipher 4.20 + Room v13）**
  1. `persona_profile`：人格核心设定、相处默契及 3–5 组跨模型说话风格锚点。
  2. `companion_memory`：四维长期档案（关于你 / 相处默契 / 重要经历与情绪 / 当前约定）+ 带时间戳近期轮次。
  3. `episodes`：双时态情景记忆卡片（`event_at` / `valid_from` / `superseded_at`，区分 `active` 与 `superseded` 状态避免过期事实冲突），支持压缩自动提炼与界面手动管理。
  4. `EpisodeRecall` 本地混合检索：中文二元分词 + ASCII 词项 + 对数 TF/平滑 IDF + 指数时间衰减 + 重要度加权，在严格字节预算内只注入相关度达标的活跃记忆。
- **零知识 E2EE 端到端加密云同步库（Argon2id + AES-256-GCM）**
  - 用户恢复口令仅在本机经 `Argon2id` 派生 256 位主密钥；各实体绑定 AAD 后使用 `AES-256-GCM` 在端侧加密，再经增量版本锁 `/v1/sync/push` / `/v1/sync/pull` 同步。
  - 无状态 Rust 服务端（PostgreSQL + Redis）仅存盐值、参数、校验密文、单调版本号与密文块，绝不接触口令、密钥与明文。
- **托管 AI Gateway（无明文落盘）与 BYOK 并存**
  - Rust 服务内置流式 SSE 代理、日/月 token 配额计量与 Prometheus `/metrics`，仅记次数与 token 用量元数据；亦保留本机 Android Keystore 加密自填 Key（BYOK）入口。
- **本机优先工具链与 RianStudio 设计系统**
  - 集成 `sherpa-onnx` 离线中文语音输入、本机离线朗读、显式单次视觉提问、本地复查提醒及日历/邮件外部编辑器审阅交接；界面采用 RianStudio Warm Companion 主题与 Apache-2.0 矢量图标。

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

## 开源协议与署名要求

本项目采用 **Apache License 2.0** 开源（见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)）。

允许商业使用、修改与分发，但须完整保留版权声明与 `NOTICE` 署名说明；`Norvel` 与 `RianStudio` 品牌标识归 **RianStudio** 所有，不随源码许可一并授权。
