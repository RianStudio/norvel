# 系统架构

状态：P0-06 已在 Android 真机与桌面 Chrome 间完成 Phase 0 集成验收。2026-12-06 起确立面向海外 Google Play 的单应用商业架构基线（详见 [M1 商业化决策](decisions/M1-COMMERCIAL-TRANSITION.md)）。公网 TLS 反代与 FCM 生产证书仍待接入验证。 [P0-06 验收记录](VERIFICATION.md#P0-06.md)

## 商业化单应用与无状态服务架构

首版商业 MVP 以用户主力手机上的单一 Android 应用（`android/ai-device/app`，主线代码统一置于 `main` sourceSet 并通过 R8/ProGuard 打出全功能 `release` 包）配合无状态 Rust 后端服务（`server/account`，基于 Tokio / axum / SQLx PostgreSQL / Redis）构成闭环。原有独立副机客户端 [clients/android](../clients/android/README.md) 与 [server/relay](../server/relay/README.md) 保留兼容以便进阶多端联动，不再作为新用户使用前提。

- **端侧统一工作区**：主应用整合「对话 / 记忆 / 我的」三栏体验（当前商业单应用主宿主与真机验收设备为Android 测试平板），将连续对话、四维人物档案、加密笔记检索与整理、本地离线语音（`sherpa-onnx`）与视觉预览、系统复查提醒及日历/邮件外部交接全部直接服务单机主力用户；「专用设备与伴侣模式（锁屏待命/底座模式）」默认折叠于「我的 → 高级」。
- **后端与演进路径（M2–M3）**：`server/account` 在 M2 提供 SSE 流式托管 AI Gateway（`GET /v1/ai/models`、`GET /v1/ai/quota`、`POST /v1/ai/chat/completions`）、PostgreSQL 配额与用量事件表（`user_quotas` / `ai_usage_events`，严禁对话/记忆明文落盘）、自助删号与设备解绑（`DELETE /v1/account`、`DELETE /v1/account/devices/{device_id}`）及 Prometheus `/metrics` 指标出口；在 M3 引入端侧四层人格情景记忆（`persona_profile` + 双时态 `episodes` + 本地混合检索）与基于版本乐观锁的 E2EE 零知识密文同步库。

## 历史参考：宿主、客户端与云端推理

用户选择一台设备作为 Norvel 的宿主。权威身份、人格配置、长期记忆、修订版本及其派生索引归宿主管理。市场验证以专用 Android 手机实现宿主，以独立 Android 应用实现客户端。专用 iPhone 或用户自管的常开服务器是后续可选宿主，一次只有一个权威写入端。切换宿主属于显式迁移，须完成密钥与访问授权交接。中央账号服务负责账号、设备目录和密文转发；用户自管服务器作为宿主时，承担的是前述记忆与授权职责。

两端的「和 Norvel 聊天」始终只维护并读取三星 SQLCipher 库中的唯一一份持续对话状态（`companion_memory` 固定 `slot = 1`）。设备登记限定归属，单行保存修订号、完整人物与共同经历记忆摘要及近期完整问答（每轮可选记录宿主时间戳 `at`）。首次聊天以空状态开始。每轮由三星检查授权和当前版本，先预留版本，再在系统提示中注入用户所在时区当前时间（含 IANA 时区、UTC 偏移与时段，客户端连接时随 `time_zone` 传入用户当前时区）及近期对话时间参考（保持历史用户/助手原话字面不变，用于准确换算「今天/明天/周五」等相对时间）后请求云端。在宿主热切换云端模型（如 DeepSeek 与 Google AI Studio 互切）时，宿主原子替换内存中的模型实例并立即清除旧密钥，**完整继承同一行 `revision`、`summary`、`recent`（含每轮时间戳）与全部历史上下文**，不新建或重置会话，客户端同步保留全部已展示对话并提示已切换模型继续继承记忆。达到六轮，或已有至少两轮且问答正文合计超过 12 KiB 时，下一次发送会将先前摘要和较早的完整问答压缩合并为四维结构化中文人物记忆档案（`## 关于你` / `## 相处默契` / `## 重要经历与情绪` / `## 当前约定与未决事项`），保留最后一轮原话；用户亦可在启用云端对话时经「共同经历」手动发起按需压缩（`conversation.compress`），将当前全部近期问答并入摘要。成功取得完整回答或压缩结果后，一次提交摘要和近期原话；「共同经历」界面实时展示短期窗口（轮数与 UTF-8 字节占比）和长期档案字节上限，并将四维档案按 RianStudio 卡片展示，提供「分区编辑 / 原文编辑」双模式并向后兼容旧版自由文本概述；对话流中每轮已完成的回复旁展示基于宿主时区的本地时间戳。日常对话亦支持默认关闭的**单轮显式引用加密笔记**（宿主与客户端经「引用笔记」搜索候选、`memory.get` 预览确认，每轮最多 3 条且正文合计不超过 6,144 字节，提交前由宿主逐条复核修订版本，仅作本轮背景资料、不写入 `companion_memory` 且自动在后续对话/压缩中隔离，旧笔记与整理任务仍不静默混入日常对话）。对话协议同时经已解锁宿主 SQLCipher 统计当前账号到期复查数量并通过整型 `due_review_count` 桥接至统一对话顶部提醒条直达复查清单（不向云端模型传递任何提醒或任务文本）；在统一对话页将一轮对话「存为笔记」并取得已提交的 `(memory_id, revision)` 后，用户可在同一提示行点击「转为整理任务」复用既有幂等协议 `task.create`（按预生成 `task_id` 与 `(memory_id, revision)`）及可选 `task.reminder.set`（按 `reminderToken` 幂等预设复查时间）直接创建待整理任务并通过「查看任务详情」跳转至宿主 `DraftTaskActivity` 或客户端 `ClientTab.TASKS` 详情；云端模型返回限流 `Retry-After` 时经 `ChatFailure` 与协议错误字段 `retry_after_seconds` 透传至双端统一对话展示实时退避倒计时。压缩或回答失败可以重新读取上一次完成的对话。平板只在前台显示最近的问答，NAS 继续转发密文。[授权范围](SECURITY_MODEL.md)

## 职责与数据流

```text
Android 客户端（市场验证版本）
           │ 出站连接
           ▼
中央服务器（转发端到端密文）
           ▲
           │ 出站连接
Android AI Device（唯一权威节点）
  接入层 → 会话认证/权限 → 用例层 → 记忆仓储 → 本地加密数据库
                                ├→ 模型网关（开发版文字对话，可选最小上下文外发）
                                ├→ 工具审批/系统官方 API（后续）
                                └→ 设备加密导出与隔离恢复演练（P1-04）
```

两端向中央服务器登录 Norvel 自有账号。中央服务维护账号、会话和设备目录，并负责通信。长期记忆和设备私钥保存在 Android 设备上。

模型提供商会接触实际发送的上下文，与仅处理密文的中继/备份不同。客户端缓存可清除且不是权威数据；Phase 0 不持久缓存记忆。设备离线时不允许客户端自行宣布记忆写入成功。

## 目录与依赖方向

`android/ai-device/app` 为装配入口；`features/identity`、`features/memory` 组织用例；`core/security`、`core/database` 提供安全和持久化基础；`platform/device-server` 负责协议适配；`platform/android-api` 封装官方系统能力。

接入层调用用例层，用例层通过仓储接口访问存储；UI 不直接操作数据库或密钥。核心用例不依赖客户端 UI、云提供商或 Advanced。P0-02 采用一个 `app` Gradle 模块，按存储与界面包组织。其他责任目录保留给后续阶段。

`android/advanced` 独立发行与依赖图，不被普通版引用。高级适配器将来实现共同能力接口，不能绕过核心权限层。`clients/android` 是用户终端，不是 AI Device App。

## 技术方向与待决策

| 领域 | 方向 | 必须验证 |
| --- | --- | --- |
| Android | Kotlin/Compose，最低 API 28 | 已在 Android 测试手机（API 36）运行，在 API 28 模拟器验证加密存储、TLS 1.2 配对和分屏停服。Android 9 实机、API 37 局域网权限待验证。 [P2-30 验收](VERIFICATION.md#P2-30.md) |
| 本地存储 | Room + SQLCipherDriver | 已验证 v1→v2 加密迁移、身份和数据保留、WAL、错误密钥与事务回滚。系统整机迁移待单独验收 |
| 密钥保护 | Android Keystore 包装数据库随机密钥 | 目标机报告 TEE。锁屏、失效和密钥恢复路径待验证 |
| Web | 同源原生 HTML、CSS、JavaScript 模块和 Fetch，仅打包进 Android Debug | 已验证 Chrome 配对、记忆操作、刷新、撤销及离线。其他浏览器兼容性待验证 |
| 设备接入 | Netty/JSSE 同源 HTTPS，按需增加 WSS | P0-01 开发证书路径通过。生产签发、轮换、设备地址变化和浏览器引导待评估 |
| 本地检索与推理实验 | 产品对话由云端模型推理。Android 记忆正文已支持本地字面检索。LiteRT-LM 与 llama.cpp 留作设备能力对照 | 真机检索耗时、中文推理效果、权重许可和功耗 |
| 多端与媒体 | Phase 2 先验证一个原生端。Phase 3 先验证手动语音再评估 WebRTC | 中继加密边界、权限、音频焦点、回声消除、功耗与恢复 |

开发版在 Android 前台手动开启同源 HTTPS 服务，配对后按授予的作用域处理设备状态和记忆操作。Android 所有者可以撤销会话。生产浏览器接入须验证可信证书的首次引导和轮换，远程接入须验证中继只持密文。 [P0-03 技术决策](decisions/P0-03.md) · [P0-04 技术决策](decisions/P0-04.md) · [能力与开源技术调研](TECHNOLOGY_RESEARCH.md)

P1-01 的 Android 开发版原生对话页通过独立会话控制器构造人格与有限问答上下文，经 OkHttp 直接连接 DeepSeek。切换到原生对话页时，设备主页按前台策略停止局域网服务。 [P1-01 技术决策](decisions/P1-01.md)

P1-02 在所有者确认时由对话界面调用本地记忆用例。记忆管理页复用现有分页读操作，纠正时在加密事务内校验版本并更新原记录。进入记忆管理页时，设备主页按前台策略停止局域网服务。模型网关的上下文仍由对话会话独立构造。 [P1-02 技术决策](decisions/P1-02.md)

P1-03 为设备本地分页查询增加参数化的正文筛选，继续按创建时间和 ID 使用现有游标。查询从 SQLCipher 原表读取，纠正后重查当前筛选，数据库沿用 v2。 [P1-03 技术决策](decisions/P1-03.md)

P1-04 从原库一次读取记忆快照，在应用内加密后写到用户通过 Android 系统选择器新建的文件。演练先完整验证文件，从独立的 SQLCipher 内存库读回全部记录，随后销毁临时库。应用在初始化前提供演练入口。 [P1-04 技术决策](decisions/P1-04.md)

P2-01 的 Android 原生客户端作为独立应用连接同一套局域网 HTTPS 配对与设备状态接口。客户端与 AI Device 共享主题库，设备端继续持有配对决策、会话校验和权威记忆。 [P2-01 技术决策](decisions/P2-01.md)

P2-02 复用记忆协议的列表与详情操作。Android 客户端按设备提供的游标翻页，打开详情时向设备重新读取。页面只持有当前一页或当前详情。 [P2-02 技术决策](decisions/P2-02.md)

P2-03 使用同一套记忆变更回执。Android 客户端请求设备签发 ID，同一会话内以原 ID 和负载确认未返回的回执。跨会话只保留核对提示，由设备提供实际记录。 [P2-03 技术决策](decisions/P2-03.md)

P2-05 的 macOS 客户端用 Foundation 临时 HTTPS 会话连接设备，复用 v1 配对、状态及记忆读取接口。系统本地网络权限和设备所有者授权都适用于客户端。应用界面退出前台时清理会话及已读取内容。 [P2-05 技术决策](decisions/P2-05.md)

P2-06 复用 `memory.prepare` 和设备端幂等变更接口。设备在同一加密事务内提交记忆与回执。macOS 仅在当前会话保留可重试的原请求，退出后凭本地核对标记引导用户确认设备上的结果。 [P2-06 技术决策](decisions/P2-06.md)

P2-07 让 iOS 与 macOS 共用 Apple 连接层。iOS 的应用界面失去活跃状态时遮盖内容，进入后台清除连接状态和缓存。 [P2-07 技术决策](decisions/P2-07.md)

P2-08 将共用连接层的幂等写入、删除及回执核对用于 iOS。进入后台时清除原请求，单字节本机标记引导用户核对设备上的结果。 [P2-08 技术决策](decisions/P2-08.md)

P2-09 让 Android 和 Linux 共用 JVM 证书、请求与 v1 校验。Linux 通过 JDK `HttpClient` 发送请求。Swing 应用只在窗口会话中持有当前页与详情，权威数据仍由设备提供。 [P2-09 技术决策](decisions/P2-09.md)

P2-10 将 Swing 界面、桌面会话和 JDK HTTP 传输放入 Windows 与 Linux 共用源目录。两端使用各自的 Gradle 入口生成启动包，共用配对与只读操作。 [P2-10 技术决策](decisions/P2-10.md)

P2-11 用设备端幂等协议完成桌面记忆变更。原请求随会话清理，单字节本机标记引导用户核对原设备，文件锁防止桌面进程同时写入或清除标记。 [P2-11 技术决策](decisions/P2-11.md)

## Phase 0 逻辑数据模型（不是正式迁移脚本）

| 实体 | 最小字段与约束 |
| --- | --- |
| device_identity | 单行使用固定 slot 主键；device_id 是长期外部标识，另存 public_key_id、display_name、created_at |
| paired_clients | client_id 主键、认证材料引用/摘要、scopes、created_at、revoked_at |
| sessions | session_id、client_id 外键、expiry、revoked_at；不持久保存明文 bearer token |
| memories | memory_id 主键、content、source_kind、source_id、created_at、updated_at、revision |
| request_receipts | client_id + request_id 唯一、请求摘要、结果引用、过期时间 |
| audit_events | event_id、actor_id、operation、resource_id、outcome、timestamp；无正文与密钥 |

写入和删除与回执在同一个加密事务提交。变更请求 ID 由设备签发，绑定客户端和操作，24 小时内有效。历史回执仅保留摘要和提交元数据，删除后的重放只返回已删除状态。 [记忆协议](../protocols/MEMORY_V1.md)

删除同步清理索引与缓存。后续备份可能保留历史数据，需独立保留策略；恢复不得复活已撤销客户端，旧备份恢复需要用户明确选择并展示时间点。

## 后续扩展

逐步增加人格/记忆提取、模型路由、受控工具、语音/视觉、备份和中继。移动端与桌面技术栈待平台验证；不以六套空工程代替交付。后台服务、重启恢复与锁屏行为必须按目标系统和厂商测试，不把前台服务当作无限常驻保证。

恢复或迁移到新手机是显式主节点交接，使用新设备密钥并重新配对客户端；避免两个设备同时成为权威写入端。Phase 0 不实现跨设备恢复。

P2-04 的首版远程接入使用中央服务器协调两端的出站连接。设备开发版在前台主动启用后等待连接通知，沿用局域网的设备证书、配对和作用域检查。中央服务器只交换两端之间的内层 TLS 字节，设备依旧执行记忆操作。 [中继实现](../server/relay/README.md) · [接入协议](../protocols/RELAY_V1.md)

同账号记忆通信使用两端登录期间的临时公钥。中央账号服务作为身份提供方，在经过 HTTPS 验证的设备登记与客户端登录中分别绑定公钥；端点从账号服务取得目标会话的公钥。转发的消息使用 RFC 9180 HPKE Auth 模式，由接收端核验发送方。首次公钥归属依赖账号服务正确认证两端，账号服务若被攻陷可冒发身份。转发过程仅需接触密文。Android 端选用 Bouncy Castle 1.87 的轻量 API，以已有标准实现 X25519、HKDF-SHA256、AES-128-GCM 的认证加密。 [RFC 9180](https://www.rfc-editor.org/rfc/rfc9180.html) · [Bouncy Castle HPKE API](https://downloads.bouncycastle.org/java/docs/bcprov-jdk18on-javadoc/org/bouncycastle/crypto/hpke/HPKE.html)

日常 Android 手机可单独订阅一台宿主的通用复查通知。手机向账号服务发起短时查询，宿主在前台登记心跳中接收挑战，从本地加密库确认当前是否到期。账号服务短时转发匿名结果。点开通知后，客户端先向 NAS 复核当前登录，没有有效登录时先登录，再经前台端到端通道读取宿主复查清单和原任务。宿主离线时只能等待恢复。[复查通知协议](../server/account/README.md#日常手机复查通知接口)

### 前台宿主的实时取件

账号服务、浏览器页面、记忆密文转发与 WebSocket 实时取件网关统一由无状态可水平扩展的 Rust 服务（`norvel-account`，基于 Tokio / axum / tokio-rustls / SQLx PostgreSQL / Redis）承载；配对中继（`norvel-relay`）与初始化工具（`norvel-relay-init`）亦统一采用 Rust（`server/` Workspace），不再依赖 Python/Django、SQLite、Gunicorn、Nginx 或 Go 运行时。PostgreSQL 保存账号/设备/授权元数据，Redis 承担多实例共享的密文交换缓存、复查挑战、分布式限流与 WebSocket `norvel:ws:wake` Pub/Sub 跨实例唤醒；提供 `norvel-account import-sqlite` 迁移历史 SQLite 数据。网关仅传递轻信号，不触碰明文；故障时两端沿用轮询。[账号服务与网关](../server/account/README.md) · [中继实现](../server/relay/README.md) · [双真机与 NAS 实测](VERIFICATION.md#REALTIME-INBOX.md)

模型接入建议分两种模式。当前个人试用沿用三星直连提供商，自带 Key 和本轮明文由宿主保管。托管推理是后续候选，需要单独决定服务商、费用、明文可见范围及启停行为，当前不经连接网关转发模型正文。
