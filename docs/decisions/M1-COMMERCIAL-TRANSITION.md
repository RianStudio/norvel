# M1 决策：C 端商业化转型与单应用 Android 发布基线

状态：已由用户确认，进入 M1 实施（2026-12-06）。

## 背景与问题

前期 Phase 0–4 围绕「专用闲置 Android 手机作为唯一宿主 + 另一台主力手机作为客户端 + 用户自备 API Key（BYOK）」验证了端到端加密通信、四维人物共同经历与安全任务/编辑交接。但面向普通大众商业化时，双机前置与自填 API Key 带来过高的使用门槛。

为实现可规模化留存与订阅付费的商业目标，用户于 2026-12-06 明确确认转向面向海外 Google Play 市场的 C 端单应用商业产品路线（`M1 → M4`）。

## 决策

1. **核心产品定位**：情感陪伴 + 轻生活落地（连续不失忆对话、记住约定、复查提醒、加密笔记与整理草稿、外部日历/邮件编辑器交接）。
2. **首版目标市场与平台**：优先打磨海外 Google Play 单一 Android 商业应用（`app.rianstudio.norvel`，正式展示名 `Norvel`），以邮箱 / Google 登录、FCM 推送、Google Play Billing 订阅与托管模型（Gemini / DeepSeek / Claude）作为商业闭环；验证留存与付费转化后再推进 iOS / Web。原有独立副机客户端 [clients/android](../../clients/android/README.md) 与 [server/relay](../../server/relay/README.md) 保留在仓库中作为进阶技术资产，不再作为首版入场前提。
3. **存储与跨端同步边界**：维持**本机优先的 SQLCipher 加密存储**，并在 M3 引入**零知识端到端加密云同步库（E2EE Cloud Sync Vault）**（由用户设定独立恢复口令/恢复码在端侧派生密钥并仅上传密文与版本元数据），替代“必须在抽屉里 24 小时挂一台旧手机”的前提。原“闲置手机宿主/底座待命模式”收纳至「我的 → 高级 · 专用设备与伴侣模式」（默认折叠），仅供有需求的高级用户使用。
4. **推理与计费边界**：在 M2 于 [server/account](../../server/account/README.md) 落地托管 AI Gateway 与免费额度/订阅配额体系，使用户注册即可开箱对话并支持跨模型无缝切换与记忆继承；AI Gateway **严禁将对话、提示词或记忆正文落盘至数据库或日志**。原有 BYOK（自备 Key）继续保留在模型配置高级选项中。
5. **Android `main` 整合与上架合规（M1 本轮范围）**：
   - 将原置于 `android/ai-device/app/src/debug/` 的核心对话、模型管理、账号通道、语音/视觉工具与界面外壳迁入 `main` sourceSet，仅将局域网调试配对服务（`PairingServer` / `OutboundRelay` / `DevicePairing` / Web 调试资源）留在 `debug`。
   - 为用户将主壳重整为「对话 / 记忆 / 我的」三栏单应用架构，默认折叠「专用设备与伴侣模式」。
   - 从正式清单与代码中移除 Google Play 受限权限 `android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 及 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 请求，保留符合商店规范的引导说明；开启 `release` 变体的 R8 混淆与资源压缩、正式签名钩子（由构建环境注入 keystore，严禁提交仓库）并产出全功能 `release` APK。

## 里程碑规划

- **M1（已完成构建与静态验收）**：边界文档更新 + Android 单应用 `main` 迁移、单应用 UI 收拢、合规清理与 `release` 包构建验证。
- **M2（进行中，Android 测试平板为主宿主）**：`server/account` 托管 AI Gateway（流式 SSE，仅记 token/次数元数据、0 明文落盘）、`user_quotas`/`ai_usage_events` 配额校验、自助删号与设备解绑、Prometheus `/metrics`；Android 默认开箱直连托管模型（0 API Key），保留 BYOK 高级配置。
- **M3**：**四层人格情景记忆演进 + E2EE 端到端加密云同步库**：
  - 本地 SQLCipher 增设 `persona_profile`（固定人格内核、相处默契及 3–5 组跨模型风格锚点示例，防止模型切换口吻漂移）与结构化双时态情景记忆 `episodes`（时间戳、情绪/话题标签、`active`/`superseded` 状态防止旧决定冲突），结合 `FTS5` 与轻量向量（`sqlite-vec`）及时间衰减实现低开销本地混合召回。
  - 端侧恢复密钥驱动上述人格、四维档案、情景卡片、笔记与任务的增量认证加密同步（服务端 0 明文）。
- **M4**：公网生产集群部署（HTTPS 反代、PG 自动备份与告警）、Google Play Billing 付费接入、隐私合规文档与海外种子内测。

## 安全与兼容性影响

- **隐私与零知识**：云端账号库（PostgreSQL）与实时总线（Redis）在任何阶段均不得保存明文用户记忆、笔记或对话正文；M2 托管模型网关仅做流式转发与 token 配额记账；M3 同步库仅存认证加密后的密文块。
- **既有实机与生活试用兼容**：`app.rianstudio.norvel.pilot` 与已有 `app.rianstudio.norvel` 本地 SQLCipher 数据库结构（Version 6）与 `device_id`、`companion_memory` 均保持完全兼容，不修改数据库迁移版本或删除用户数据。
- **调试能力回退**：局域网 HTTPS/中继配对调试工具保留在 `debug` 变体，`:app:assembleDebug` 继续支持全套开发期跨端调试与仪器测试。
