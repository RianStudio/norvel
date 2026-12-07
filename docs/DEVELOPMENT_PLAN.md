# 开发计划

## 商业版 MVP 路线（M1–M4，海外 Google Play 优先）

自 2026-12-06 起，项目正式从「双机极客原型」转向「面向海外 Google Play 大众用户的单应用商业产品」[M1 商业化决策](decisions/M1-COMMERCIAL-TRANSITION.md)。既有 Phase 0–4 双端技术积累完整复用，按以下四个里程碑推进：

| 里程碑 | 目标与核心交付 | 状态 |
| --- | --- | --- |
| **M1 · 单应用主线迁移与 Release 发布包** | 1. 同步边界文档并形成商业转型决策<br>2. 将 `debug` 下对话、模型、账号通道、语音/视觉工具迁入 `main`，仅将局域网/中继调试配对保留在 `debug`<br>3. 重整单应用消费级外壳（「对话 / 记忆 / 我的」，默认折叠高级伴侣模式）并移除受限权限 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`<br>4. 配通 `release` R8 混淆、资源压缩与签名配置，产出全功能正式 APK | **构建与静态验收通过** |
| **M2 · Rust 托管 AI Gateway 与账号闭环** | 1. 以Android 测试平板为当前主宿主与真机验收基线<br>2. `server/account` 接入流式托管模型网关（Gemini / DeepSeek / Claude / OpenAI 兼容）、日/月免费配额与计量元数据（0 明文落盘）、设备解绑/密码核验注销账号、Prometheus `/metrics`<br>3. Android 商业版默认开箱直连托管模型（0 API Key 开聊）、支持托管模型切换与配额查看、保留 BYOK 高级入口及「注销账号」弹窗 | **已完成并验收通过** |
| **M3 · E2EE 端到端加密云同步与四层人格情景记忆** | 1. 在 SQLCipher 本地库（Room `v13`）引入**四层人格情景记忆**：`persona_profile`（人格内核 + 相处默契 + 跨模型风格锚点示例，防止 Gemini / DeepSeek / Claude 切换口吻漂移）、四维 `companion_memory`、双时态 `episodes`（`event_at` / `valid_from` / `superseded_at` / `status` = `active` / `superseded`）与本地混合检索 `EpisodeRecall`（中文 bigram + ASCII 词项 + 平滑 IDF + 时间衰减 + 重要度加权）及压缩 JSON 卡片自动提炼与弹窗管理<br>2. Rust `server/account` 零知识密文同步库（`0003_m3_e2ee_sync.sql` 与 `/v1/sync/vault`、`/init`、`/pull`、`/push` 乐观锁增量端点）与 Android 端侧 `Argon2id + AES-256-GCM AAD` 加密及增量双向同步引擎（服务端 0 明文） | **已完成并验收通过** |
| **M4 · 公网部署、付费与内测** | 公网 HTTPS 集群、PostgreSQL 自动备份与监控告警、Google Play Billing 订阅接入、隐私合规文档与海外种子用户内测 | 下一步 |

### M1 验收结果（2026-12-06）

1. RianStudio 设计系统 `lint.py` 扫描 `117` 个文件结果为 `0 FAIL，0 WARN`；`:app:testDebugUnitTest`（`25` 组 `99` 项）与 `:client:testDebugUnitTest`（`13` 组 `48` 项）全部通过（`0` 失败、`0` 跳过）；`:app:lintDebug`、`:app:lintRelease` 与 `:client:lintDebug` SARIF 均为 `0` 错误、`0` 警告（AGP 9.5.1 不默认注册 `:app:testReleaseUnitTest`，共享单测位于 `src/test/` 并由 `:app:testDebugUnitTest` 执行）。
2. `:app:assembleRelease` 成功生成开启 R8 混淆与资源压缩的 `app-release-unsigned.apk`（`versionCode=1`、`versionName="0.1.0"`），经校验已打包 `assets/sherpa-mandarin/` 离线语音模型、入口 `Activity` 为 `app.rianstudio.norvel.ui.DeviceAccountActivity`，且不含调试网页资产（`assets/index.html` / `app.js`）与受限权限 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`。
3. 已连接的 `Android 测试手机`（`device-phone-demo`）当前处于锁屏状态（`mDreamingLockscreen=true`、`showing=true`），按规则跳过本轮真机 UI 仪器测试（`DeviceShellTest` 待设备解锁后补跑），且已完整保留 `.pilot` 生活试用包。

### M2 验收结果（2026-12-06）

1. **Rust 后端**：`cargo clippy --manifest-path server/Cargo.toml --workspace --all-targets --offline -- -D warnings` 0 警告通过；`cargo test --manifest-path server/Cargo.toml --workspace --offline` 全部通过（`norvel-account` 1 项单元 + 6 项集成测试，含 `managed_ai_gateway_streaming_quotas_metrics_and_anthropic_translation` 与 `self_service_device_removal_and_account_deletion`；`norvel-relay` 5 项集成测试；`pg_redis_e2e` 因离线未配置实时 PG/Redis 实例而按预期忽略）；`cargo build --release --offline` 编译通过。
2. **Android 构建与静态检查**：RianStudio `lint.py` 扫描 `118` 个文件为 `0 FAIL，0 WARN`；`:app:testDebugUnitTest`（`26` 组 `102` 项，含 `ManagedGatewayChatTest`）与 `:client:testDebugUnitTest`（`13` 组 `48` 项）全部通过；`:app:assembleRelease`、`:client:assembleRelease`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest` 全部成功；`:app:lintDebug`、`:app:lintRelease` 与 `:client:lintDebug` SARIF 均 `0` 错误、`0` 警告。
3. **Android 测试平板真机回归**：已安装独立 `.debug` 测试包并运行 `DeviceShellTest`，`OK (8 tests)`（`26.507 s`）全部通过（覆盖三栏消费级外壳、托管模型筛选切换、额度刷新与注销账号弹窗取消流程），测试后已卸载 `.debug` 与 `.debug.test` 测试包并完整保留 `.pilot` 生活试用包。

### M3 验收结果（2026-12-06）

1. **Rust 后端**：`cargo clippy --workspace --all-targets --offline -- -D warnings` `0` 警告通过；`cargo test --workspace --offline` 全部通过（`norvel-account` 1 项单元 + 7 项集成测试，新增 `e2ee_sync_vault_lifecycle_conflicts_and_isolation` 覆盖同步库初始化、分段拉取、乐观锁版本冲突、跨账号隔离与注销级联清理；`norvel-relay` 5 项集成测试；`pg_redis_e2e` 因无实时容器而忽略）；`cargo build --workspace --release --offline` 通过。
2. **Android 构建与静态检查**：RianStudio `lint.py` 扫描 `125` 个文件结果为 `0 FAIL，0 WARN`；`:app:testDebugUnitTest`（`29` 组 `111` 项，新增 `EpisodeRecallTest`、`SyncCryptoTest`、`E2eeSyncEngineTest`）与 `:client:testDebugUnitTest`（`13` 组 `48` 项）全数通过；`:app:assembleRelease`（含 R8 混淆与资源压缩）、`:client:assembleRelease`、`:app:assembleDebug`、`:app:assembleDebugAndroidTest` 全部成功；`:app:lintDebug`、`:app:lintRelease` 与 `:client:lintDebug` SARIF 均 `0` 错误。
3. **Android 测试平板真机回归**：使用隔离 `.debug` 测试包通过 `DeviceShellTest` 与 `DeviceDatabaseMigrationTest` 共 `OK (9 tests)`（`34.585 s`），在真实硬件 Keystore + SQLCipher 4.20.0 上实测通过 v12 → v13 非破坏式迁移保留旧记忆、人格锚点与双时态情景记忆取代、`Argon2id + KeystoreAesGcm` 本机缓存加解密及「人格与情景记忆 / E2EE 加密云同步」导航入口，测毕已卸载 `.debug` 与 `.debug.test` 并完整保留 `.pilot` 生活试用包。

---

## 历史基线归档（Phase 0–4 双机验证阶段）

截至 2026-11-23，Phase 0 已结项。Android 双端已通过同账号访问设备记忆与整理任务的验收，当前在 Phase 4 验证草稿生成、复查提醒和设备端的外部编辑器交接。

市场验证期间只开发和验收 Android AI Device 与独立 Android 客户端。中央服务器管理 Norvel 自有账号、设备登记和密文转发。其他平台的设备端，以及 Web、iOS、macOS、Windows 和 Linux 客户端的后续开发与验收，均在市场验证完成后再排期。Windows 原生窗口验收随 Windows 客户端延期。

## 让 Norvel 陪我过一天

**首版开发与验收主线：已通过单套数据全时段压缩串联验收，自然 24 小时跨夜实测待执行。** 先选两件普通的小事串起一天：一封需要下午再回复的工作邮件，以及晚饭后想散步放松的生活约定。使用合成邮件和生活记录。在专用 Android 手机上承载 Norvel，在日常 Android 客户端验证离开宿主后能做什么。下表按交付顺序推进。

**当前生活试用。** 三星保管唯一对话状态，荣耀选择三星后直接聊天。用同一段对话先说“周五回信”，回来改成“周一”，中途可以聊晚饭和散步，再问“我最后决定什么时候回信”。两台实体机经正式 NAS 已实测通过真实 DeepSeek 的七轮对话与压缩更正语义理解，宿主亦已接入 Google AI Studio（`gemini-3.8-flash`）并走通双端对话、草稿引用与压缩串联；自然跨 24 小时待机和整日可用性仍需跨时段实测。[双真机试用入口](VERIFICATION.md#PERSONAL-TRIAL.md) · [Gemini 接入实测](VERIFICATION.md#GEMINI-PROVIDER.md)

| 顺序 | 先交付什么 | 从用户入口怎样验收 |
| --- | --- | --- |
| 1 · 早上交代，离开后再接上 | 三星保存一份共同经历，平板重开同一聊天；已于单套数据串联走通退回桌面免密接续、改期周一与 Google AI Studio 按需压缩后召回。 | 从平板发送早上的安排，退出后回来更正。压缩后再问最终约定。核对最近原话、摘要承接、故障后原状态可读；重复请求不产生第二次回答。 |
| 2 · 白天带来材料，一起做事 | 三星宿主已走通交期说明与早上决定的整理；已接入 Google AI Studio 并实测草稿生成中停留在 `DraftTaskActivity` 时荣耀实时读出「`草稿待审阅`」、入库记忆及安全核对本机邮件编辑器。[白天真机走查](VERIFICATION.md#DAY-MAIL.md) | 输入合成交期说明和一条无关资料。选定来源后，草稿中的交期应能追到所选版本。用户可改正文，也可在邮件编辑器中放弃。保存草稿、交给编辑器和实际发送分别核对。[整理任务](VERIFICATION.md#P4-01.md) · [邮件交接](VERIFICATION.md#P4-04.md) |
| 3 · 下午按约出现 | 已在正式 NAS 与双实体手机（三星宿主、荣耀平板）走通后台自然通知投递（含整日串联下 MagicOS `HN_USER_EXPERIENCE` 释放后自然投递 `VISIBILITY_SECRET` 通知）→ 冷启或深链回到宿主原任务和交期说明，以及安静时段、改期、撤销和全撤销授权。后台通知独立授权，默认关闭；自然跨夜与 24 小时整日投递仍待验收。[下午走查](VERIFICATION.md#AFTERNOON-REVIEW.md) | 约下午复查，离开宿主，在日常手机上观察是否收到通用提醒、打开后能否认出早上的同一件事。分别试改期、撤销和安静时段；旧约定不得重复打扰。记录约定与实际投递时刻，漏掉通知时仍能从清单接续。仅手动刷到清单时，主动提醒项记为未通过。[提醒现状](decisions/P4-02.md) |
| 4 · 晚上可以换个话题 | 已在同一套数据与连续对话下通过 Google AI Studio 实测晚上散步谈心、守住今晚不发决定且不产生提醒或邮件副作用。 | 说“先不发了，我有点累，晚饭后想散步”，稍后谈起原邮件。回复应顾及最新意愿。对话本身不得发送邮件、创建提醒或打开编辑器。 |

**三星生成，荣耀平板边收边读。** 两台真机已在隔离账号环境验收完整回复与中途断网。使用三秒轮询时，首句在 5.591 秒可见，全文在 8.515 秒完成。启用 Rust 实时取件、首句提前发布后，同题一次真实生成在 2.884 秒可读首句，5.480 秒完成。第二轮断开平板测试链路后 234 毫秒显示「回答中断」。平板端现已按本轮交换订阅新片段；双真机可控对照中，每轮空查询从 19 次降到 2 次，网关中途停机后原回答仍可收完。NAS 与两端生活试用包已原位升级，新生活账号从平板完成一次零引用的真实追问。[生活试用部署验收](VERIFICATION.md#PERSONAL-TRIAL.md#nas-正式部署与生活试用包验收) · [流式追问真机记录](VERIFICATION.md#STREAMING-FOLLOWUP.md)

**连续对话的双端走查与 UI 重构。** 三星曾离线时，荣耀现在会在所选设备详情页复查在线状态。使用两台真机、独立账号和本地可控回复，已从荣耀交代回信、改期、聊散步，再跨过一次压缩读回最终约定。聊天填满屏幕后，发新消息会定位到新的一轮。随后使用正式 NAS 与真实 DeepSeek 在双实体机走通七轮对话与一次压缩，最终回答准确说出“下周一。”且未产生长期记忆、任务、提醒或邮件交接副作用。统一对话界面现已支持按原请求编号和最新版本号「重试本轮」、「放回输入框」、流式中「停止」并核对宿主状态，以及 2,048 字节输入超限提示；顶部「共同经历」入口支持在开启或停用云推理时查看与按版本号纠正压缩后的共同经历概述（4,096 字节上限），并在宿主启用云端对话时提供带二次确认的按需压缩（`conversation.compress`）与覆盖锁屏/存储/授权/模型故障的结构化错误指引（宿主 52 项、客户端 22 项 JVM 单测，以及三星 7 项、荣耀 8 项真机可控用例通过）。双端 `.pilot` 生活试用包亦已原位升级至 `2e41c55`，并在测试账号 `demo-account` 实网通过正式 NAS 与真实 DeepSeek 的「共同经历」改写召回及「按需压缩 → 清空近期对话 → 压缩后回忆接续」端到端验收（NAS 账号库与三容器均 `0` 明文命中）；随后进一步原位升级至 `fccf054`（纳入宿主草稿连续性、复查通知竞态修复与 Google AI Studio `gemini-3.8-flash` 支持，保留 NAS 登记与本机数据，待所有者重登一次后开展真实跨夜试用）。此后统一对话页又补充了宿主云端模型/型号透明展示、发信与压缩真实 token 用量回传（刷新/中断/失败自动清除）及 `SelectionContainer` 文本复制能力（宿主 `64` 项与客户端 `24` 项 JVM 单测、三星 `6` 项与荣耀 `9` 项仪器用例、以及正式 NAS + `gemini-3.8-flash` 实网与隐私审计均通过），并进一步在对话气泡旁补充受用户预览确认与幂等回执保护的「存为笔记」直接入库能力（客户端 `25` 项 JVM 单测、荣耀 `10` 项仪器用例以及双端经正式 NAS + `gemini-3.8-flash` 存为加密笔记并直接用于整理任务来源的实网与隐私审计均通过），并在统一对话页两端同步接入仅使用本机离线中文音色、随锁屏/音频中断/切页/发送自动停止的 P3-04 自然句「朗读」播报。2026-11-25 已进一步按 RianStudio Design System 6.2.0 完成 **Android 宿主端（「对话 / 工作台 / 宿主」）与 Android 客户端（「对话 / 任务 / 设备」）** 的全面页面架构与自适应平板双栏重构，并接入全局深浅主题与 Apache-2.0 矢量图标体系（RianStudio lint `0 FAIL, 0 WARN`、`:app` `64` 项/`:client` `28` 项单测与 Lint `0` 错误、以及隔离 `.uiredesign` 双真机正式 NAS + `gemini-3.8-flash` UI/布局/双栏/200% 字号/隐私/锁屏全回归通过，当前 `.pilot` 曾暂留 `fccf054`，现已原位升级至 `3eff264`）。随后完成首批 GitHub 开源组件与性能优化接入（`mikepenz/multiplatform-markdown-renderer 0.45.0` 安全富文本排版、`androidx.profileinstaller 1.4.1` ART 基线配置与 `AccountApi` 资源释放、`google/zxing:core 3.5.4` 纯源地址离线配对二维码；RianStudio lint `27` 个文件 `0 FAIL, 0 WARN`，`:app` `66` 项/`:client` `28` 项单测与 Release/Lint 通过，双机 `.debug` 仪器回归与 `.techcheck` 正式 NAS + `gemini-3.8-flash` 实网 Markdown/离线朗读/冷启动 `638 ms`/`664 ms` 及隐私清理全通），继而将设备端离线转写从 Vosk + JNA 升级至 `sherpa-onnx 2.0.3` 多域中文流式 Zipformer，并在宿主 Tab 1 统一对话接入按需离线「语音输入」草稿录入与双端 `markdownToSpokenText` 朗读清洗（`lint.py` `30` 文件 `0 FAIL, 0 WARN`，`:app` `68` 项/`:client` `28` 项单测与 Release/Lint 通过，三星 `OK (20 tests)` 实测离线合成语音转写与语音输入切页停录、荣耀 `OK (14 tests)` 全通）。同日进一步完成**唯一持续会话与跨模型完整人物记忆继承**：宿主移除工作台「经典对话工具」第二会话入口并将本地语音锁定为 `LOCAL_TOOLS` 纯工具，新增云端模型热切换（「切换模型」原子替换 `CompanionModel` 并清除旧 Key，不重置 `companion_memory`），升级 `CompanionDialogue` 为「关于你 / 相处默契 / 重要经历与情绪 / 当前约定与未决事项」四维长期记忆档案及跨模型连续性指令，统一对话页在切换模型后保留全部对话与草稿并提示继承。随后进一步补齐**对话时间感知与四维人物档案体验**：为每轮对话记录宿主时间戳 `at`（随跨模型热切换与 V3 加密备份无损继承、向后兼容 V1/V2 归档），向云端回复与压缩提供宿主本机时间及近期时间线参考（保持原话字面不变），并在「共同经历」与统一对话页展示单轮本地时间、短期记忆窗口/长期档案容量及按 RianStudio 卡片组织的「分区编辑 / 原文编辑」双模式编辑器（`lint.py` 26 文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `33` 项单测与 Release/Lint 全过，Android 测试手机 `OK (15 tests)` 与隔离客户端 AVD `OK (14 tests)` 回归全通）。在此基础上又将 P1-05 的**受授权单轮显式引用加密笔记**融入统一持续对话：宿主与客户端默认关闭该能力且仅限前台内存，经「引用笔记」复用加密库排序搜索（`task.source.search`）与 `memory.get` 预览确认，每轮最多 3 条、合计不超过 6,144 字节；发送前由宿主逐条核验 `memory:read`、锁屏与最新版本号（变体或删除以 `409 REFERENCE_STALE` 拒发），且引用正文仅用于当轮答复、不持久化至 `companion_memory` 也不随后续对话或压缩延续（`lint.py` 26 文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `34` 项单测与 Release/Lint 全过，Android 测试手机 `OK (16 tests)` 与隔离客户端 AVD `OK (15 tests)` 回归全通）。紧接其后已完成统一对话到期复查计数桥接（`due_review_count` 仅传整型计数、零提醒正文入云端提示词并支持双端直达复查清单）与模型限流 `Retry-After`（`retry_after_seconds` 严格解析与非自动重发退避倒计时）闭环（`lint.py` `26` 文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `35` 项单测与 Release/SARIF `0` 错误全过，Android 测试手机 `OK (18 tests)` 与隔离 `Pixel Tablet` AVD `OK (19 tests)` 回归全通）。随后进一步打通统一对话「存为笔记 → 转为整理任务（含可选 15 分钟/1 小时/3 小时/明天复查时间预设与分步幂等重试）→ 直达宿主或客户端任务详情」闭环（`lint.py` `26` 文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `36` 项单测与 Release/SARIF `0` 错误全过，Android 测试手机 `OK (20 tests)` 与隔离 `Pixel Tablet` AVD `OK (21 tests)` 回归全通）。此后双端已于同日进一步补齐「记忆与笔记 / 旧笔记」页**直接新建加密笔记**入口（宿主 `MemoryActivity` 新增「新建笔记」复用 `MemoryReviewTicket` / `confirmMemory`，客户端 `DeviceMemoryBrowser` 开放「写入记忆」并保留待核对锁定保护与 `ON_STOP` 状态清理；`lint.py` `26` 文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `36` 项单测与 Release/SARIF `0` 错误全过，双实体机解锁下隔离 `.debug` 回归通过Android 测试手机 `OK (8 tests)` 与Android 测试平板 `OK (22 tests)`；当前双端 `.pilot` 生活试用包暂保留在 `3eff264`）。同日进一步完成 **Android 双端 UI 视觉重设计与体验深化**：基于 RianStudio 6.2.0 在共享层新增 `NorvelBrandMark`、`NorvelStatusPill`、`NorvelEmptyStateCard` 并替换已弃用 `ListItem`；统一对话页重设计为品牌欢迎卡、带头像抬头的非对称聊天气泡、`24.dp` 一体化圆角输入坞及含 `RianSegmentMeter`/`RianRuler` 仪表的四维共同经历卡（编辑态折叠概览卡保障动作可见）；登录页、宿主壳及客户端空态与离线引导同步升级（`lint.py` `98` 个主/调试文件 `0 FAIL, 0 WARN`，`:app` `69` 项/`:client` `36` 项单测与 Release/SARIF `0` 错误全过；已解锁Android 测试手机 通过宿主 `OK (8 tests)` 及客户端 `OK (21 tests)`，因Android 测试平板 锁屏且无本地 AVD 系统镜像，平板 `>= 600dp` 双栏用例未于本轮复跑）。随后双端生活试用包（`app.rianstudio.norvel.pilot` / `app.rianstudio.norvel.client.pilot`）已按原签名原位覆盖升级至 `474071f` 并通过双机冷温启 `0` 崩溃核验。自然 24 小时宿主与网络跨夜可达性仍待整日验收。[可控七轮走查](VERIFICATION.md#PERSONAL-TRIAL.md#从离线宿主接回七轮对话) · [真实模型七轮实测](VERIFICATION.md#PERSONAL-TRIAL.md#真实-deepseek-七轮对话与压缩更正2026-11-24) · [中断恢复与停止验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话页中断恢复与停止接收验收2026-11-24) · [共同经历概述查看与纠正](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话共同经历概述查看与纠正验收2026-11-24) · [按需压缩与结构化错误提示](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话按需压缩与结构化错误提示验收2026-11-24) · [实网按需压缩验证](VERIFICATION.md#PERSONAL-TRIAL.md#2026-11-24-demo-account-实网-nas-与真实-deepseek-按需压缩验证) · [生活试用升级至 fccf054](VERIFICATION.md#PERSONAL-TRIAL.md#2026-11-24-生活试用包原位升级至-fccf054) · [模型展示、用量与复制验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话模型透明展示真实用量与文本复制验收2026-11-24) · [对话存为笔记验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话页存为笔记与幂等写入验收2026-11-24) · [对话离线朗读验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话页离线自然句朗读与焦点停播验收2026-11-24) · [双 Android 端 UI 重构验收](VERIFICATION.md#PERSONAL-TRIAL.md#双-android-端-rianstudio-620-页面架构重构与实机回归验收2026-11-25) · [开源技术接入验收](VERIFICATION.md#PERSONAL-TRIAL.md#开源技术栈集成与双端性能安全验收2026-11-25) · [sherpa-onnx 与语音输入验收](VERIFICATION.md#PERSONAL-TRIAL.md#sherpa-onnx-203-离线语音升级宿主统一语音输入与朗读清洗验收2026-11-25) · [唯一会话与跨模型记忆继承验收](VERIFICATION.md#PERSONAL-TRIAL.md#唯一持续会话云端模型热切换与完整人物记忆继承验收2026-11-25) · [对话时间感知与四维人物档案验收](VERIFICATION.md#PERSONAL-TRIAL.md#对话时间感知v3-备份兼容与四维人物档案编辑器验收2026-11-25) · [统一对话显式引用笔记验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话单轮显式引用加密笔记验收2026-11-25) · [对话到期复查桥接与退避验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话到期复查桥接与模型限流退避倒计时验收2026-11-25) · [对话存为笔记转任务验收](VERIFICATION.md#PERSONAL-TRIAL.md#统一对话存为笔记直转整理任务与复查提醒验收2026-11-25) · [生活试用升级至 3eff264](VERIFICATION.md#PERSONAL-TRIAL.md#2026-11-25-生活试用包原位升级至-3eff264) · [双端笔记页直接新建验收](VERIFICATION.md#PERSONAL-TRIAL.md#双端记忆与笔记页直接新建加密笔记验收2026-11-25) · [双端 UI 视觉重设计验收](VERIFICATION.md#PERSONAL-TRIAL.md#android-双端-ui-视觉重设计与体验深化验收2026-11-25) · [生活试用升级至 474071f](VERIFICATION.md#PERSONAL-TRIAL.md#2026-11-25-生活试用包原位升级至-474071f) · [技术调研记录](TECHNOLOGY_RESEARCH.md#开源技术栈增量评估与首批落地2026-11-25) · [设计系统接入](decisions/DESIGN_SYSTEM.md)

**历史验收。** 下列任务内逐条预览和来源引用属于旧版，当前日常聊天采用上面的持续对话验收。

**日常手机上的接续（历史分段对照）。** 早期曾用三星客户端分别走通下午选笔记追问与晚上不引用笔记谈心（宿主开启跨端追问、每轮预览并确认）。当前已用同一套合成数据、任务草稿、记忆与复查提醒在双实体机串起全部四个时段及次晨同页接续。[下午追问](VERIFICATION.md#TASK-FOLLOWUP.md) · [晚上谈心](VERIFICATION.md#EVENING-WALK.md) · [整日压缩串联真机记录](VERIFICATION.md#FULLDAY-COMPRESSED.md)

**整日真机验收。** 安排一次从早晨到次日同一时刻的 24 小时走查，按真实时段跑上述四段。开发时可先压缩间隔联调。准备独立测试包和合成数据，记录两端机型、系统、供电、网络、通知授权及安静时段。每个时段写下用户在哪台设备操作、预期、实际时间、是否需要走回宿主或重述背景，以及能否找到同一条记录。将工作场景的可核对事实与谈心场景中用户是否保有决定权分开判断。

期间实际执行锁屏、断网、宿主应用进程结束再打开，次晨从日常手机重新进入。核对锁屏时拒绝读取、离线时提示最后确认的状态、恢复后重新验证会话并读回同一份记忆和约定。已提交操作仅生效一次，已取消提醒不复活。记录中断起止和人工恢复步骤，未观察时段标为未知。四段体验、按约提醒、次晨接续和故障恢复都有真机证据，才可标记首版整日验收通过；发现缺口时下一项优先修复最早打断用户的一步。

**两台生活试用设备的短时锁屏恢复。** 三星与荣耀都已在真实锁屏后恢复原账号，免输密码。客户端重新向宿主获取记忆，模型授权按前台会话重新开启。断网重试、服务端撤销和主动退出也已用隔离账号走查。[恢复验收](VERIFICATION.md#PERSONAL-TRIAL.md#回到前台沿用原账号)

**次晨恢复与单套数据压缩全链路走查。** 早期已在 NAS Docker 宿主完成单次强制停止后手机原页刷新接回同一草稿与已关闭提醒的校验；2026-11-24 已进一步在Android 测试手机 宿主、Android 测试平板 客户端与正式局域网 NAS 上，使用 Google AI Studio（`gemini-3.8-flash`）、隔离 `.fullday` 测试包和同一份合成数据集连续走通 1–4 全部四个时段、MagicOS 自然调度通知投递、锁屏拒绝与解锁恢复、客户端断网恢复、宿主强杀离线恢复、次晨原页免重登核对（晚上对话 + 早晨压缩概述 + 同编号草稿记忆与空复查清单）以及全撤销通知授权，且 NAS 库、三容器与双端 `logcat` 均无明文及密钥泄露（`0` 崩溃）。**下一步缺口**：不人为保持亮屏的**真实 24 小时自然跨时段与跨夜走查**（真机熄屏跨夜待机后次晨续接）仍待执行。[次晨真机记录](VERIFICATION.md#NEXT-MORNING.md) · [整日压缩串联真机记录](VERIFICATION.md#FULLDAY-COMPRESSED.md)

**延后条件。** 单帧 OCR、向量召回、朗读分句、自动浏览网页、邮箱接入和视频解析，等走查指出具体障碍再排入主线。例如用户能用粘贴字幕顺利接续对话，就先验收接续；若实际多次因找不到已保存笔记而中断，再比较检索方案。

## 同账号访问设备记忆

Android 两端已通过同账号登录、选择设备和记忆读写验收。设备已登录但尚未登记时，可以在原会话重试登记。选定在线设备即可访问记忆与任务，概览页另提供可选的“检查设备响应”。同名设备在账号列表中显示各自的登记编号，可与设备端账号页核对。在两个 API 34 模拟器上，客户端读到了设备纠正后的同一条记录；设备提交写入后丢失回执时，客户端以原请求重试，只生成一条记录。三星真机另行验证了锁屏拒绝读取。 [Android 同账号验收记录](VERIFICATION.md#P2-04.md#android-同账号跨端读取闭环)

1. 在设备端本机工作区保存一条合成记忆。客户端登录同一账号，选择该设备。设备端按获准的范围逐请求检查 `memory:read`，在本地加密库执行 `memory.list` 和 `memory.get`。验收时比对客户端详情中的记录编号、正文与本机记录，再在设备端纠正正文，客户端刷新后应读到新版本。 [记忆协议](../protocols/MEMORY_V1.md)
2. 覆盖另一账号、缺少读取权限、设备离线和会话撤销。退出账号或切换设备后，客户端清除上一设备的正文与游标。中央服务器转发端到端密文，验收需检查账号库、转发数据及日志中均无合成正文。开发时须明确两端首次如何认证对方的加密身份，以及更换身份后旧会话如何失效。 [安全模型](SECURITY_MODEL.md)
3. 在独立 Android 客户端与 Android 设备端核对同一条记录。写入和删除按已确认的完整记忆权限接入，沿用设备签发的变更请求编号与幂等回执。设备端逐请求检查当前账号会话、目标设备和操作范围。

此前各平台的验证环境、已验证行为和待测项目见[历史跨端验收记录](VERIFICATION.md#P2-04.md)。

## Phase 0：首个可验证闭环

目标：在一部真实 Android 手机与一个桌面浏览器之间，完成身份初始化 → 安全配对 → 本地加密记忆写入/读取 → 重启后持久化 → 删除与撤销。无模型、无云端、无 Root、无传感器。

| 任务 | 依赖 | 最小交付 | 验收证据 |
| --- | --- | --- | --- |
| P0-01 环境与关键可行性 | 无 | 已完成独立探针构建、真机加密存储和浏览器 HTTPS 验证 | [实测结果与命令](VERIFICATION.md#P0-01.md)、[技术决策](decisions/P0-01.md) |
| P0-02 身份和加密持久化 | 01 | 已完成 Android 本地初始化、稳定 device_id 和显式加密记忆存储 | [实测结果与命令](VERIFICATION.md#P0-02.md)，覆盖 A01 及 A07、A08 的 Android 本地部分 |
| P0-03 配对和访问控制 | 01、02 | 已验证开发版受控 HTTPS、一次性配对、设备确认、短期会话、撤销和 `device:read` | [技术决策](decisions/P0-03.md) · [验证记录](VERIFICATION.md#P0-03.md)，覆盖 A02 及 A05 的会话控制。A05 记忆读写随 P0-04 验收 |
| P0-04 协议与记忆用例 | 02、03 | 已实现版本化请求、加密事务、幂等、读取删除和结构化错误 | [技术决策](decisions/P0-04.md) · [验证记录](VERIFICATION.md#P0-04.md)，覆盖对应 JVM 与 Android 模拟器路径 |
| P0-05 Web 最小交互 | 03、04 | 已实现配对、连接状态、写入读取删除和待确认回执 | [技术决策](decisions/P0-05.md) · [验证记录](VERIFICATION.md#P0-05.md)，覆盖 Chrome 至真机完整记忆流程和 A06 |
| P0-06 集成验收与交接 | 01–05 | 已在三星真机和桌面 Chrome 通过 A01–A11，补充存储故障回归与交接步骤 | [A01–A11 验收与交接](VERIFICATION.md#P0-06.md) |

任务按依赖推进，不因目录已存在就宣称对应模块完成。P0-01 的前期实验使用合成数据，尚未完成配对的实验服务不能作为可用产品对外开放。

### 退出门槛

- 一台记录型号/系统的真机和一个记录版本的桌面浏览器完成 PRD 全部验收。
- 身份与记忆跨应用重启保持；未经授权及撤销访问被拒绝。
- 数据库加密与失败关闭有证据，不能仅凭代码配置判定通过。
- Web 无长期记忆副本；设备离线显示不可用，不启动云端替代实例。
- README 提供真实构建、运行、测试命令；验收记录说明网络拓扑、已知限制和未验证系统。
- 模拟器结果仅作为补充；无真机时 Phase 0 保持未完成。

## 后续阶段

下表保留各能力的阶段依赖和已有验证记录。首版的开发顺序与退出条件见[让 Norvel 陪我过一天](#让-norvel-陪我过一天)。技术候选、平台约束及引入条件见[能力与开源技术调研](TECHNOLOGY_RESEARCH.md)。

| 阶段 | 交付顺序 | 退出标准 |
| --- | --- | --- |
| Phase 1 AI 核心 | 人格和可取消的文字对话 → 用户确认与纠错 → 本地文本检索 → 加密导出及恢复演练 | 可解释记忆来源；关掉云推理仍能访问本地记忆；新设备恢复演练成功 |
| Phase 2 Android 两端互通 | 同账号选择 Android 设备 → 中央服务转发密文 → 独立 Android 客户端读写与回执验收 | 共享同一设备身份与数据；离线/撤销行为一致；中继无明文 |
| Phase 3 家庭交互 | 按键说话和本地识别/合成 → 音频恢复与功耗 → 可选唤醒词、跨端媒体、显式视觉 | 采集可见且可关闭；权限撤销即停止；按机型记录功耗与后台限制 |
| Phase 4 受控任务 | 确定性审批与审计 → 从选中记忆生成带来源的草稿（P4-01）→ 提醒 → 逐个接入外部连接器 | 副作用有授权和审计；可取消；频率与安静时间可控 |
| Phase 5 Advanced | 独立发行、高级能力适配器 | 普通版无高级依赖；授权可撤销；分开测试与发布 |

P1-01 在 Android 开发版交付版本化人格、逐会话启用 DeepSeek 和流式生成取消。设备所有者已确认真实服务的完整回复和生成中停止。 [P1-01 技术决策](decisions/P1-01.md) · [P1-01 验证记录](VERIFICATION.md#P1-01.md)

P1-02 提供对话消息的本地草稿确认和设备记忆纠正。 [P1-02 技术决策](decisions/P1-02.md) · [P1-02 验证记录](VERIFICATION.md#P1-02.md)

P1-03 在设备「管理记忆」和同账号 Android 客户端「查看设备记忆」中分页检索设备上的加密正文。设备页随已提交的变更重读；同账号客户端确认删除正在本机纠正的记录时，设备收起该编辑框。 [P1-03 技术决策](decisions/P1-03.md) · [P1-03 验证记录](VERIFICATION.md#P1-03.md)

P1-04 在 Samsung 真机通过系统文件选择器导出及打开备份，并在初始化前读回 Android 14 源实例的两条合成记忆；2026-11-24 已升级至兼容 V1 的 V2 加密格式，纳入统一对话状态（`revision`、概述和最近原话），并在已解锁 Android 测试手机 真机完成压缩后对话与记忆的隔离演练（仍不含账号源、登记编号、身份与密钥）。主节点切换与云备份需要单独决策。 [P1-04 技术决策](decisions/P1-04.md) · [P1-04 验证记录](VERIFICATION.md#P1-04.md)

P2-01 让独立 Android 客户端通过既有协议从 Samsung 真机读取设备状态。 [P2-01 技术决策](decisions/P2-01.md) · [P2-01 验证记录](VERIFICATION.md#P2-01.md)

P2-02 接入已授权的记忆列表、分页和详情。 [P2-02 技术决策](decisions/P2-02.md) · [P2-02 验证记录](VERIFICATION.md#P2-02.md)

P2-03 完成获授权的写入、删除与待确认回执。 [P2-03 技术决策](decisions/P2-03.md) · [P2-03 验证记录](VERIFICATION.md#P2-03.md)

P2-04 已通过 Mac、NAS Docker 网关和三星真机之间的 WireGuard 与端到端 TLS 验证。局域网验收工具可在新连接上自动切换直连和私有 DERP。Android 原生客户端在隔离模拟器中复用这条路径，已验证同一会话读写、证书拒绝和设备撤销。Android 9 和 14 已用系统 VPN 夹具验证指定网络连接、路由核对与断开后句柄失效。Android 设备开发版和原生客户端已接入中央密文中继，保留局域网直连。已通过本机中继验证三星设备审批与撤销，以及两个模拟器之间的设备记忆写入、幂等重试、读取和删除。设备更换地址后，可用「仅远程配对」继续接入；Android 9 客户端已验证模拟 Wi-Fi 与蜂窝切换时沿用原会话核对记忆回执。已实测设备提交写入后中继重启，原会话可显式重试原请求并取回同一记录回执。中继已提供 amd64、arm64 两种 NAS 离线 Docker 包，在两种架构的 Linux 虚拟机完成容器验收。管理员可离线生成首条路由的服务端摘要、设备配置和 Android 客户端配置；已用生成的文件完成三星设备与模拟客户端的配对、授权及撤销。已定位到熄屏测试中设备确认及内层 TLS 回包延迟；Android 客户端在中继握手超时后可用原请求核对待确认变更。中继支持在重启前离线预检路由表、TLS 密钥对、证书有效期，以及叶证书是否覆盖两端使用的 HTTPS 地址。Android 两端已通过 IPv6 字面地址的中继配对与撤销验收，覆盖地址的压缩与完整写法。实体 NAS 部署、运营商公网和实体手机切网仍待验证。 [P2-04 技术决策](decisions/P2-04.md) · [P2-04 验证记录](VERIFICATION.md#P2-04.md)

P2-05 实现 macOS 原生客户端的配对、设备状态与记忆读取。与隔离 Android 设备模拟器通过分页、详情和清理验收，三星锁屏时验证了设备拒绝读记忆。P2-22 补充 Mac 到已解锁三星的局域网配对和读取验收。 [P2-05 技术决策](decisions/P2-05.md) · [P2-05 验收记录](VERIFICATION.md#P2-05.md)

P2-06 增加 macOS 授权写入、确认删除和结果不明时的核对。Mac 与隔离 Android 模拟器通过完整流程，三星真机验证锁屏时同时拒绝准备写入和删除。P2-22 补充解锁后的写删和回执核对。 [P2-06 技术决策](decisions/P2-06.md) · [P2-06 验收记录](VERIFICATION.md#P2-06.md)

P2-07 提供 iOS 开发版配对、状态和只读记忆。独立 iPhone 模拟器通过与 Android 设备服务的证书校验、授权、分页、详情和撤销检查。P2-24 补充 iPhone 模拟器到三星的直接连接。首次局域网授权提示和实体设备互联待验证。 [P2-07 技术决策](decisions/P2-07.md) · [P2-07 验收记录](VERIFICATION.md#P2-07.md)

P2-08 增加 iOS 授权写入、确认删除和回执核对。双模拟器通过原请求重试、切换后台和重启核对，三星真机通过锁屏拒绝变更检查。P2-24 在 iPhone 模拟器与已解锁三星之间复验写删。实体 iPhone 仍待验证。 [P2-08 技术决策](decisions/P2-08.md) · [P2-08 验收记录](VERIFICATION.md#P2-08.md)

P2-09 提供 Linux 配对、设备状态和只读记忆。NAS 上的 Debian/Xvfb 验证了证书拒绝、分页、详情、撤销、失焦和断连。P2-23 补充 Linux 到已解锁三星的直接连接验收。 [P2-09 技术决策](decisions/P2-09.md) · [P2-09 验收记录](VERIFICATION.md#P2-09.md)

P2-10 提供 Windows 便携开发包。Wine 下的 Windows JVM 验证了批处理启动、证书与授权、读取、中文字体回退和会话清理。P2-25 补充 Wine 环境与已解锁三星的端到端连接。Windows 系统级体验待验收。 [P2-10 技术决策](decisions/P2-10.md) · [P2-10 验收记录](VERIFICATION.md#P2-10.md)

P2-11 增加 Linux 与 Windows 授权写删和回执核对。Linux JVM 与 Wine 下的 Windows JVM 通过原请求重试、跨进程加锁和重新配对核对。三星锁屏时验证拒绝准备变更。P2-23 和 P2-25 分别验证 Linux 桌面及 Wine 下 Windows 桌面到已解锁三星的写删与核对。 [P2-11 技术决策](decisions/P2-11.md) · [P2-11 验收记录](VERIFICATION.md#P2-11.md)

P2-12 修复开发版 Android 设备端配对启动失败后无法重试。Android 14 模拟器与 Android 16 三星通过启动回归，模拟器通过修复配置、重新配对及停服撤销的端到端验收。 [P2-12 技术决策](decisions/P2-12.md) · [P2-12 验收记录](VERIFICATION.md#P2-12.md)

P2-13 让 Android 原生客户端在失去操作焦点时结束本地会话。双模拟器通过可见页面的正文与草稿清理、取消配对轮询及重新配对。P2-29 用三星内置屏幕的真实分屏复验。 [P2-13 技术决策](decisions/P2-13.md) · [P2-13 验收记录](VERIFICATION.md#P2-13.md)

P2-14 验证 Android 原生客户端与 Chrome 共用同一设备身份和记忆。实测跨端读取、删除与重新写入、设备进程重启后的数据一致性，以及撤销与离线时的清理。Web 的来源标签与设备协议一致。P2-26 用已解锁三星重复跨端全流程。 [P2-14 技术决策](decisions/P2-14.md) · [P2-14 验收记录](VERIFICATION.md#P2-14.md)

P2-15 让 Android 设备主页失去顶层操作焦点时停止局域网服务。模拟器验证了页面仍可见时关闭监听和已建立连接、拒绝旧凭据，以及回到原主页后手动重新配对。P2-28 在三星内置屏幕的真实分屏复验。 [P2-15 技术决策](decisions/P2-15.md) · [P2-15 验收记录](VERIFICATION.md#P2-15.md)

P2-16 让 Android 客户端区分 TLS 握手期间的网络中断、叶证书校验失败及原因未明的安全连接失败。三星和模拟器通过真实 TLS 回归，模拟器验证三类界面提示。 [P2-16 技术决策](decisions/P2-16.md) · [P2-16 验收记录](VERIFICATION.md#P2-16.md)

P2-17 让 Linux、Windows 和 Android 共用 TLS 失败分类。Debian OpenJDK、Wine 中的 Windows JRE 与三星真机分别通过真实连接回归。 [P2-17 技术决策](decisions/P2-17.md) · [P2-17 验收记录](VERIFICATION.md#P2-17.md)

P2-18 让 macOS 和 iOS 区分设备不可达、证书失败与原因未明的 TLS 失败。macOS 和 iPhone 模拟器各通过 5 项实际连接检查。 [P2-18 技术决策](decisions/P2-18.md) · [P2-18 验收记录](VERIFICATION.md#P2-18.md)

P2-19 验证独立私有 DERP 地址。在 NAS 的两条隔离网段中移除直连网关后，客户端经 DERP 保持设备身份与会话并核对原回执。直连恢复后，两条路径均拒绝被撤销的令牌。 [P2-19 技术决策](decisions/P2-19.md) · [P2-19 验收记录](VERIFICATION.md#P2-19.md)

P2-20 在三星真机与 NAS 验证直连 UDP 端口在写入期间变化。原 HTTPS 连接收到已提交回执，原请求重试结果一致，设备仍执行会话撤销。 [P2-20 技术决策](decisions/P2-20.md) · [P2-20 验收记录](VERIFICATION.md#P2-20.md)

P2-21 在三星真机与 NAS 验证设备提交后直连中断。原连接未收到回执，客户端经 DERP 用原请求 ID 取回回执，设备只保留一条记录。两条路径均拒绝已撤销的令牌。 [P2-21 技术决策](decisions/P2-21.md) · [P2-21 验收记录](VERIFICATION.md#P2-21.md)

P2-22 在 Mac 与已解锁三星之间验证局域网配对、授权读取、确认写删与不确定回执核对。手动重试原请求只保存一条记录，重新启动并配对后可从三星核对写入结果。 [P2-22 技术决策](decisions/P2-22.md) · [P2-22 验收记录](VERIFICATION.md#P2-22.md)

P2-23 通过 NAS 上 Debian/Xvfb 的真实 Linux 桌面窗口直连三星，验证状态授权、写删回执、原请求重试、跨进程保护和重新配对核对。 [P2-23 技术决策](decisions/P2-23.md) · [P2-23 验收记录](VERIFICATION.md#P2-23.md)

P2-24 让独立 iPhone 模拟器直连三星，复验权限、写删回执、原请求重试及切后台和重启核对。 [P2-24 技术决策](decisions/P2-24.md) · [P2-24 验收记录](VERIFICATION.md#P2-24.md)

P2-25 在 NAS 的 Wine 兼容环境运行 Windows 便携包，直接连接三星验证授权、写删回执、原请求重试和重启核对。 [P2-25 技术决策](decisions/P2-25.md) · [P2-25 验收记录](VERIFICATION.md#P2-25.md)

P2-26 通过已解锁三星验证 Android 原生端和 Chrome 的双向记忆读写。两个客户端核对记录、来源和版本；重启三星设备进程后仍读到 Chrome 写入的记录，已删除的记录保持不可见。 [P2-26 技术决策](decisions/P2-26.md) · [P2-26 验收记录](VERIFICATION.md#P2-26.md)

P2-27 在 macOS 原生窗口复现本地网络策略阻止配对。增加局域网权限设置和重新配对指引，复验窗口清除失焦时的配对输入。选择系统授权及授权后窗口读写仍待验收。 [P2-27 技术决策](decisions/P2-27.md) · [P2-27 验收记录](VERIFICATION.md#P2-27.md)

P2-28 在三星真机的实际分屏中验证，设备主页保持可见且 resumed 时，失去顶部操作焦点会关闭 HTTPS 监听和活动连接。切回同一主页仍须手动配对，旧令牌和旧配对码均失效。 [P2-28 技术决策](decisions/P2-28.md) · [P2-28 验收记录](VERIFICATION.md#P2-28.md)

P2-29 在三星分屏验证 Android 客户端失焦时清除已读详情、未发送草稿及配对轮询。验收发现输入法会生成大写 HTTPS 和全角分隔符，JVM 客户端现将等价输入规范为原设备地址。 [P2-29 技术决策](decisions/P2-29.md) · [P2-29 验收记录](VERIFICATION.md#P2-29.md)

P2-30 修复 Android 9 设备端可以监听却无法完成 TLS 握手的问题。在 API 28 模拟器验证 TLS 1.2 配对、状态授权、系统分屏失焦停服及旧令牌失效。 [P2-30 技术决策](decisions/P2-30.md) · [P2-30 验收记录](VERIFICATION.md#P2-30.md)

P2-31 在两个独立的 API 28 模拟器上验证 Android 9 原生客户端与设备端的配对、写入、读取、确认删除和撤销。设备进程重启后，客户端重新配对并分别核对了已保存与已删除的记录。 [P2-31 技术决策](decisions/P2-31.md) · [P2-31 验收记录](VERIFICATION.md#P2-31.md)

P2-32 让 Android 原生客户端沿用 JVM 桌面客户端的 8 秒整次请求时限。在三星通过分段交付的合成 HTTPS 回执验证超时、显式原请求重试及回执解析。 [P2-32 技术决策](decisions/P2-32.md) · [P2-32 验收记录](VERIFICATION.md#P2-32.md)

P2-33 修正 JVM 和 Apple 原生客户端对记忆错误回执的请求 ID 核对。三星真机用例验证收到其他请求的冲突后，显式重试仍能发出相同的变更请求。 [P2-33 技术决策](decisions/P2-33.md) · [P2-33 验收记录](VERIFICATION.md#P2-33.md)

P3-01 已在 Android 设备开发版工作区提供「本地语音」入口，支持主动开始、结束输入、离线中文转写与本地朗读。三星真机通过合成语音转写，静音模拟器通过前台麦克风启动、主动停止和离开页面验收。三星已通过本地朗读的音频焦点抢占和手动恢复；连续转写复用权重的进程 CPU 时间平均下降约 31%。三星独立供电、亮屏五分钟内完成 60 次合成语音转写，整机放电 23.985 mAh，扣除前后空闲基线后约 12 mAh。Android 14 模拟器已验证录入中关闭系统麦克风访问后结束录入，恢复访问后需要手动重启录入。三星实体 A2DP 朗读已验证手机端断开后停止、手动点击恢复播放。 [技术决策](decisions/P3-01.md) · [验证记录](VERIFICATION.md#P3-01.md)

P3-02 已在设备开发版提供显式后置摄像头预览。隔离模拟器通过手动停止、60 秒超时、退到后台、初次授权及采集中撤权验收。三星已在测试图上验证手动停止、超时、切后台及撤权释放。1320 × 2153 预览的十帧读回中位耗时 55.85 ms，逐行亮度处理中位耗时 28.35 ms。 [技术决策](decisions/P3-02.md) · [验证记录](VERIFICATION.md#P3-02.md)

P3-03 已在三星真机和 Android 模拟器评估本地唤醒词。25 组合成文件的双端结果逐项一致。三星另用同一段 48 秒音频对照连续和逐句检测，两种方式各命中 3/4 个目标，漏检的句子不同，4 个对照句均未触发。约 1 米室内实测时，手机旁可听清，4 个目标全部漏检，4 个对照句均未触发。同次拾音复测中，原始输入命中 0/4，固定 8 倍增益命中 1/4。三星亮屏持续监听五分钟整机放电 14.391 mAh，前后空闲各 9.594 mAh，差值约为一个电荷计步长。市场验证版继续使用按键说话，唤醒词保留在独立实验包。跨端实时媒体保留中央服务架构，当前产品使用本机音频及预览。 [候选与范围](decisions/P3-03.md) · [验证记录](VERIFICATION.md#P3-03.md)

### P4-01 从选中记忆生成带来源的草稿（Android 开发版首轮验收通过）

用户在一部 Android 手机上的客户端选中几条装修笔记，请 Norvel 整理成采购清单。关闭应用后，用户可在另一部 Android 手机上登录同一账号，打开同一任务，补充“按房间分组”，查看每项引用的笔记，编辑并确认保存。首版使用一个执行器，复用 Phase 1 的记忆检索与可取消对话，以及 Phase 2 的账号、密文转发和设备回执。设计参考 DeepSeek Super-agent 研究原型中独立于会话的任务和按范围授权的做法。[任务模型](https://github.com/deepseek-ai/dsh-superagent-prototype/blob/main/docs/001-domain.md) · [授权设计](https://github.com/deepseek-ai/dsh-superagent-prototype/blob/main/docs/002-authorization.md)

设备端「管理记忆 → 整理任务」可按正文搜索并跨页选择来源版本、保存整理要求、在应用重启后查看来源版本及取消任务。三星真机已验证从设备账号页逐个确认本机任务的归属。归入前可展开所选版本的来源；要求版本变化后，设备保留未归入状态，持有人可重新核对后确认。设备和同账号 Android 客户端均可按当前整理要求或完整任务编号搜索任务，从列表区分待审阅、已保存或来源变化的草稿。同账号客户端的列表可同时显示读取时正在生成，以及上一份草稿的提交状态。客户端支持按原搜索条件逐页返回任务。客户端从设备读取已归入的任务与版本化来源。两端均可修改整理要求，按打开编辑框时的版本核对；未归入账号的任务可在设备本机修改。设备和客户端均在取消前显示整理要求，确认所见版本后才清除草稿并结束提醒。设备端生成页可按当前整理要求或完整任务编号搜索本账号来源仍有效的任务，显示任务编号、来源数量及首次生成或替换状态，选择已过期时可重新读取。设备端已完成真实 DeepSeek 草稿生成，同账号 Android 客户端已通过 NAS 读回草稿和来源。客户端可在创建时按正文搜索，跨页选择所见版本的笔记创建任务，重新登录后继续读取。两端创建前均可核对已选来源，查看所选版本仍一致的笔记正文、单独移除不再需要的来源或采用更正版本，并保留当前搜索条件。在设备端新建任务时，另一端删除笔记会从候选和已打开的来源核对窗口撤下旧正文；已选版本须由持有人重新核对。两个 Android 端可从草稿行末打开所引笔记并核对版本。设备前台详情在来源变更时重读任务，撤下失效草稿及审阅正文。三星真机已验证同账号客户端经 NAS 取消删除时保留审阅，确认删除后撤下旧正文。设备和客户端均可审阅、修改并确认将草稿存为记忆，两个入口共享同一保存回执。两端都可以从任务详情打开保存的记忆并刷新到设备当前版本。保存的记忆后来被删除时，两端的任务列表和详情会在读取后标明删除，并保留原保存编号。另一端打开详情后可查看生成进度，生成中的详情会自动更新到最终草稿；生成期间经 NAS 确认取消后，设备终止模型流。客户端也可单独停止所见的一次生成，保留任务和来源，以便稍后重新生成。[技术决策](decisions/P4-01.md) · [设备端验收](VERIFICATION.md#P4-01.md)

**实现与验收**

1. **跨端接续。** Android AI Device 在本机加密保存任务编号、整理要求、选中记录的编号与版本、进度和草稿。用两个独立登录的 Android 客户端核对同一任务和来源。设备离线时显示“等待设备”，恢复连接并重新验证账号和设备后再读取进度。另一账号或已撤销的会话应被拒绝。用户可随时查看进度，仅在需要决定、遇到需用户处理的阻碍或结果可用时提醒。
2. **限定读取和外发。** 设备逐项核对选中范围，笔记与模型输出只作为数据。扩大读取范围须由用户确认。设备持有人已授权自动调用 DeepSeek。前台账号会话启用后，选择生成某个任务的草稿即发送该任务要求和选中版本的笔记正文。用选中和未选中的合成笔记核对实际请求，关闭云推理时应无模型请求，中央账号库和日志均不得出现笔记或草稿正文。[现有云推理边界](SECURITY_MODEL.md)
3. **取消与保存。** 生成期间从另一端取消，设备确认取消后，迟到的模型结果不得写入记忆。用户确认最终草稿后，设备按现有幂等协议保存。验收时在设备提交后丢弃一次回执，再用原请求核对，两端应看到相同的记录编号，设备只新增一条记忆。向外部接收方发送草稿须另行批准接收方及内容。[记忆协议](../protocols/MEMORY_V1.md)

Android 双端已通过选笔记、修改要求、真实生成、客户端编辑保存、设备核对同一记忆编号的完整采购场景。[端到端验收](VERIFICATION.md#P4-01.md#从客户端选笔记到设备保存真实采购草稿)

三组合成任务的真实模型对照已完成。Android 首版保留单执行器，两路并行分片在更正与合计场景降低了来源准确性且增加了用量。[执行器对照](VERIFICATION.md#P4-01.md#执行器对照)

从 DeepSeek Harness 采用提供商等待时长与重试策略分开的做法，用于文字对话和任务草稿。设备端对话和成功生成的任务草稿可显示 DeepSeek 实报的输入、输出 token，以及可核对的输入缓存命中数。缺报、中断或用户停止时保留未报告状态。DeepSeek 明确报告服务端中断或推理资源不足时，两个生成入口立即显示对应原因。当本次请求略过设备前台保留的部分对话时，界面显示实际带入及略过的历史轮数。上下文压缩与任务视图检查点按实测需要评估。[调研与采用条件](TECHNOLOGY_RESEARCH.md#deepseek-harness)

### P4-02 任务复查提醒（Android 两端首轮验收通过）

设备端已支持设置、撤销、到期查看和受权限、安静时段与频率限制的通用系统通知。Android 14 模拟器已验证休眠中到期的提醒在退出 Doze 后投递一次。同账号客户端已通过实体 NAS 设置、修改、重新登录并结束同一设备记录。两端支持指定日期与分钟并按到期时间查看复查清单，清单及详情在停留期间自动显示到期状态。客户端切换时区后仍能核对设备保存的同一时刻。[实施决策](decisions/P4-02.md)

### P4-03 外部日历草稿（Android 设备端首轮验收通过）

首项连接器为设备上的日历编辑器。用户选择已有复查时间的任务，核对接收应用和时段后打开草稿。复查时间到达时，设备收起尚未确认的日历窗口；日历或邮件的最终预览超过两分钟时须重新核对。设备同时核对系统时间和本次预览的实际经过时长。已批准的交接保留加密回执。Android 9 已用 Fossify Calendar 核对跨午夜的标题与时段并丢弃草稿。三星真机已向独立日历编辑器交接并丢弃合成草稿。客户端、中央服务器及模型均不能代为确认。[实施决策](decisions/P4-03.md) · [验收记录](VERIFICATION.md#P4-03.md)

### P4-04 外部邮件草稿（Android 设备端首轮验收通过）

API 28、34 及三星真机 API 36 已用独立接收组件验证邮件编辑交接与字段保真。断网 API 28 上，官方 Thunderbird 25.0 已通过配置前不可选、配置后接收删改正文并放弃邮件的验收。设备任务详情可选择邮件应用，在本机删改此次邮件正文，逐次核对收件地址和最终全文，预览中可返回修改；在设备加密库记录一次批准后打开编辑器。任务详情支持按页核对历次邮件批准，任务取消后仍可查看。[实施决策](decisions/P4-04.md) · [验收记录](VERIFICATION.md#P4-04.md)

同一任务可分别批准日历与邮件交接。任务取消后，设备仍可核对两种回执，已确认保存的记忆仍可读取。Android 9、14 和三星 Android 16 已通过联测。[两种交接同时存在的验收](VERIFICATION.md#P4-04.md#同一任务取消后核对日历与邮件批准)

### P1-05 日常对话回想相关记忆

本节保留早期方案和当时的验收记录。现行交付及验收以上方「让 Norvel 陪我过一天」为准。

**已接入 Android 设备开发版的「本机工作区 → 文字对话」。** 早上确认保存，离开前台后，用户可在新会话的问题旁点「回想本机记忆」，核对要发给模型的正文，再追问同一件事。实测步骤与范围见[真机走查](VERIFICATION.md#P1-05.md)。EchoVessel 的 `retrieve` 按人格与用户查找记忆，随后由独立模块组装当轮提示。Norvel 借鉴这两个步骤的分工，在检索与请求组装之间加入由用户操作的本轮预览。先复用 P1-03 已有本地检索；后续可共享 P4-05 的排序。本任务可独立于整理任务交付。[EchoVessel 检索](https://github.com/AlanY1an/echovessel/blob/8a1a9a172d06ed84940685346df768a9f09c1028/src/echovessel/memory/retrieve/core.py) · [单轮组装](https://github.com/AlanY1an/echovessel/blob/8a1a9a172d06ed84940685346df768a9f09c1028/src/echovessel/runtime/turn/prompt_assembly.py)

| 交付与接入位置 | 用户操作与数据边界 | 通过条件（均用合成记忆） |
| --- | --- | --- |
| 1. 对话输入区增加「回想本机记忆」。由设备端 `ChatActivity` 打开受保护的来源选择页，经 `DeviceStore` 查询当前已解锁宿主的已确认记忆。 | 每次新会话默认关闭。开启后按本轮问题在本机查找，允许调整搜索词。候选默认未选，逐条展示来源、所见版本和拟发送的完整片段。用户可取消勾选、清空选择，或仅发送普通对话。 | 保存“南向那套临街太吵”、一条南向备选笔记和一条无关笔记。输入含“南向”的问题，核对前两条、勾选其中一条。查询、勾选、取消及无匹配全过程模型请求数为零；云推理停用时仍可查看本机记录。 |
| 2. 在「发送给 DeepSeek」旁显示「本轮引用 N 条」，点开即可核对。由 `Conversation.send/requestContext` 把经版本复核的选择交给 `DeepSeekChat`。 | 本轮只增加用户勾选且与最终预览一致的文本片段，可附本轮顺序号。来源、设备内编号与版本只用于本机核对。片段作为资料处理，模型没有记忆写入或工具审批权。改变问题、片段或版本后重新核对；超出上下文预算时提示减少选择。 | 用本地测试接收端检查实际请求体。给三条笔记加不同标记，核对新增的记忆资料仅出现选中标记，片段逐字等于预览，且无设备内编号、单独输入的检索词或未预览的笔记正文。超预算、所选记忆被更正或删除、锁屏或密钥不可用时，旧预览不能发起请求。 |
| 3. 在本轮回复旁提供「查看本轮引用」，输入区提供「关闭回想」。请求与预览限于当前前台会话。 | 发送后可核对本轮提交的引用，界面区分已尝试发送与已收到回答。若来源发生变化，标出所引版本已失效。关闭即清空候选和待发引用，取消尚在传输的本轮；界面说明已发出的片段可能已被提供商接收。下轮须重新勾选。 | 在发送前关闭，再发普通消息，请求中没有记忆片段。生成中关闭或断网后无后台重试。另用回显选中标记的测试回答完成一轮，再发第二轮：上下文应略过上一条含引用的问答，选中标记也不能由历史回复带出。清空会话或离开前台后重新进入，回想关闭且旧预览不可见；中央服务库和日志均无笔记正文。 |

请求仍包含普通对话中用户可见范围内的人格、有限历史及本轮消息。用户手动写入输入框的文字按本轮消息发送。验收分别记录实际引用数、因预算或引用边界略过的历史轮次，以及取消后观察到的请求次数。[对话界面](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/ChatActivity.kt) · [上下文组装](../android/ai-device/app/src/debug/java/norvel/aidevice/chat/Conversation.kt) · [模型请求](../android/ai-device/app/src/debug/java/norvel/aidevice/chat/DeepSeekChat.kt) · [安全模型](SECURITY_MODEL.md#p1-01-云推理外发)

### P4-05 记忆相关候选（Android 设备端与同账号客户端已完成协议、接口与隔离仪器验收）

**已接入设备端 `DraftTaskActivity` 新建整理任务来源选择页，并扩展至同账号 Android 客户端 [CreateAccountTask.kt](../clients/android/src/main/java/norvel/client/CreateAccountTask.kt)。** 用户在设备端「管理记忆 → 整理任务 → 新建整理任务」或客户端「任务 → 从笔记创建整理任务」搜索复合词时，优先展示字面匹配，再按中文词边界命中数排序展示带原文片段的相关笔记（「相关笔记」），保留单字与短词字面检索；整理任务列表「加载更多」同步修正为锚定新增页首行。跨端路径由账号通道 `memory.list` 声明 `supports_source_search: true` 并调用宿主 `task.source.search` 完成加密库全库排序与 `offset`/`next_offset` 分页，遇到旧宿主或 `UNKNOWN_OPERATION` 时自动回退到带词 `memory.list`。离线 API 34 模拟器已通过全库排序、翻页去重、跨页勾选换词、客户端变更后拒建并核对、零外发未选候选与零日志泄漏共 5 项仪器用例；锁屏三星 Android 测试手机 真机已验证拒绝读取候选正文；已解锁三星 Android 测试手机 真机亦已通过跨页搜索勾选界面与候选排序核对（2 项全部通过）；2026-11-25 因三星暂未连接且荣耀平板锁屏，在离线 `android-34/aosp_atd/arm64-v8a` 模拟器补跑宿主 `MemoryApi` `task.source.search` 全库排序/越权撤销 3 项（`OK (3 tests)`）及客户端 `CreateAccountTaskTest` + `ClientShellTest` 4 项（`OK (4 tests)`，`logcat` 0 泄漏），锁屏 `Android 测试手机` `423` 与解锁双真机经正式 NAS 联测待复核。[实施决策](decisions/P4-05.md) · [验收记录](VERIFICATION.md#P4-05.md) · [调研依据](TECHNOLOGY_RESEARCH.md#local-ai-与-airi)

**接入位置。** 设备端在 `DraftTaskActivity` 的来源选择页接入本地候选查询，沿用 `DeviceStore.listLocalMemories` 的短词字面匹配与加密读取边界；跨端在 `DeviceStore.accountTaskSources` 与 `MemoryApi` 暴露账号通道专属 `task.source.search`（局域网入口返回 `400 UNKNOWN_OPERATION`），由 `AccountMemoryCommands.taskSources` / `taskSourcePage` 与客户端 `CreateAccountTask` 消费。相关结果在分页前计算稳定顺序，同一记忆按 ID 去重。勾选结果沿用 `SelectedVersion(memoryId, revision)` 与 `createLocalTask`/`task.create`。归入账号并生成时，由 `generateAssignedDraft` 复核任务与来源，按 `draftPreview` 组装实际请求。[选择页](../android/ai-device/app/src/main/java/norvel/aidevice/ui/DraftTaskActivity.kt) · [客户端创建页](../clients/android/src/main/java/norvel/client/CreateAccountTask.kt) · [设备仓储](../android/ai-device/app/src/main/java/norvel/aidevice/storage/DeviceStore.kt) · [草稿生成入口](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/AccountDraftGeneration.kt)

**验收标准**

1. 用超过一页的合成笔记，将「客厅筒灯报价」放在原列表第二页，另放「客厅照明预算」和无关笔记「浴室瓷砖」。搜“客厅照明”时，字面命中可见，相关候选能找到筒灯报价并展示其原文片段；无关笔记不列入该查询结果。分别搜“灯”“瓷砖”仍能找到字面命中。固定数据集重复查询和翻页，核对全量预期 ID、顺序和去重结果。
2. 跨页勾选两条，换词后核对原选择。用同账号客户端更正其中一条、删除另一条，设备撤下失效正文，拒绝按旧版本创建任务。用户采用新版本并移除已删除项后，重开任务只能读到最终选定的 ID 与版本。
3. 在断网且设备已解锁时完成候选搜索和本机任务创建，搜索阶段模型请求数为零。恢复账号连接并归入任务后，用本地测试接收端核对生成请求，只包含整理要求和勾选版本的笔记正文。用唯一合成标记检验未选候选不进入请求、账号库或日志。设备锁屏后不得重读候选正文。

### P3-04 长回复按自然句朗读（Android 设备开发版已通过断网真机验收）

**已接入 `LocalVoiceActivity.speak` 的自然句分块与队列调度。** 在 Android 设备开发版的本地语音对话中，向离线普通话引擎提交朗读队列前由 `SpeechChunks.kt` 优先按自然句边界拆分，保护小数、闭引号、编号列表、代码、公式与 URL 内部标点；单句超出引擎 UTF-16 上限时按代理对安全切分。JVM 单测覆盖小上限边界、无标点超长回退、空串、代理对与 `SpeechQueueRunner` 队列顺序及旧 `generation` 回调隔离；断网三星 Android 测试手机（Android 16，离线音色 `zh-CN-SMTl02`）已通过 6 块自然句中途停止、打断并触发权限检查、失焦停播、2 块完整播完及音频焦点抢占回归。[实施决策](decisions/P3-04.md) · [验收记录](VERIFICATION.md#P3-04.md) · [调研依据](TECHNOLOGY_RESEARCH.md#airi-的朗读与打断)

**接入位置。** 在 `LocalVoiceActivity.speak` 向系统 TTS 排队前调整 `speechChunks(content, limit)`。优先在完整句末分块，遇到单句过长时才按 UTF-16 长度上限安全切分。沿用当前离线音色、音频焦点、队列顺序和 `generation` 回调核对。分块仅作用于朗读队列。[设备端朗读](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/LocalVoiceActivity.kt) · [音频焦点](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/VoiceAudioFocus.kt)

**验收标准**

1. 以可控的小上限验证边界。例如上限 9 时，「价格12.50元。还有灯泡！」分成「价格12.50元。」和「还有灯泡！」。另测中英文句末、闭引号、列表序号、代码和公式内的句号；能容纳这些片段时，内部标点不得被当作句末。各组非空输入均须满足每块非空、长度不超限、拼接逐字等于原文。
2. 用无标点超长单句、上限前后的表情和空字符串验证回退。检查代理对完整、字符无遗漏或重复；空串不提交朗读。对已完成长回复检查队列顺序及最后一块的完成状态，并核对页面正文和来源引用。
3. 在装有离线普通话音色的三星真机断网朗读多块合成回复。分别在中途点停止、点「打断朗读并说话」、让页面失焦。旧队列结束后不再续播，迟到回调不覆盖新会话状态；停止或失焦后麦克风保持关闭，手动录入仍遵循原权限与焦点检查。记录系统、音色、分块结果和实际中断表现。

## 待决策与验证记录

在 `docs/decisions/` 逐项记录：状态、问题、候选、决定、理由、安全影响、验证证据、回退方案。首先记录目标硬件/SDK、依赖版本、浏览器 TLS 信任引导、配对机制、凭据生命周期、幂等窗口和负载限制。不要把旧聊天中的库版本、Android 8+ 或排期直接当作承诺。

在 `docs/VERIFICATION.md#` 记录环境、步骤、期望、实际结果、日志位置与未通过项。只使用合成数据，截图/日志先脱敏。实现阶段再添加针对关键行为的测试，当前骨架不添加空测试。

## Codex 起始提示

> 按 AGENTS.md 阅读项目文档并检查 Git 状态，从本页「让 Norvel 陪我过一天」中最早尚未走通的已授权环节接续。每个纵向增量通过验收后提交、推送并核对远端，再进入下一项已授权任务。涉及设备记忆时，按 SECURITY_MODEL.md 保留设备端的授权与加密存储边界。
