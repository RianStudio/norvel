# 项目能力与开源技术调研

2026-11-20。覆盖产品需求 R01–R11 及构建、运行、发布和维护。P0-01 已验证 Kotlin/Compose、Room + SQLCipher、Android Keystore 和 Netty/JSSE。接下来的交付从单机身份和加密持久化开始，客户端、模型、媒体和工具随各自阶段验证。 [P0-01 实测](VERIFICATION.md#P0-01.md) · [开发计划](DEVELOPMENT_PLAN.md)

## 单一角色的对话记忆

2026-11-23，核对了两种采用滚动摘要的实现。

| 上游实现 | 代码怎样压缩 | 在 Norvel 中的取舍 |
| --- | --- | --- |
| LangMem 的 `RunningSummary` 与 `summarize_messages` | 超过预算后，将旧摘要与尚未处理的消息合成新摘要，通过消息编号避免重复处理。 | 复用递增更新和进度边界的做法。三星以同一行的版本提交摘要与近期对话。无需引入 Python 服务。[源代码](https://github.com/langchain-ai/langmem/blob/main/src/langmem/short_term/summarization.py) |
| Aider 的 `ChatSummary.summarize_real` | 从末尾按预算留下最近消息，在助手回复结束处切分，将较早部分概括后接回原文。 | 按完整问答保留近况，旧内容才压缩。宿主沿用既有 UTF-8 字节上限约束请求大小。压缩失败保留旧状态，不启用模型回退链。[源代码](https://github.com/Aider-AI/aider/blob/main/aider/history.py) |

这是有损的语义压缩。稳定人格单独作为指令；摘要只描述双方经历，区分用户决定、助手建议和未确定事项。用户后来更正或取消的决定以新表述为准。验收应检验「周五改到周一」能否在压缩后继续正确回答，不能仅以摘要变短判定有效。

## 能力地图

| 阶段 | 产品能力 | 技术能力与优先验证 | 验收信号 |
| --- | --- | --- | --- |
| 0 · R01–R02 | 设备身份、加密记忆 | Android 密钥、加密库、事务与迁移、可解释错误、备份排除 | 重启保持身份与记录，密钥失效时保留原库，写入提交后才回执 |
| 0 · R03–R05 | 配对、Web、重试和撤销 | 同源 HTTPS、短期会话、作用域、协议校验、幂等、连接状态 | 过期与复用配对失败，离线可见，撤销即时生效，超窗请求有确定结果 |
| 1 · R06 | 人格、文字对话、记忆纠错 | 模型适配、流式取消、上下文预算、结构化建议、检索、用户确认 | 模型切换保留身份，模型结果不能直接写入长期记忆，引用可追溯 |
| 1 · R07 | 加密导出、备份、恢复 | 一致性快照、流式认证加密、独立恢复材料、版本与完整性校验 | 断点失败保留旧快照，错误密钥拒绝，恢复先验证且不恢复授权 |
| 2 · R08 | 多端、远程连接 | 版本化协议、客户端安全存储、重连、密文中继、BLE/局域网发现候选 | 至少一个原生先导客户端得到与 Web 一致的契约结果，中继只持有密文 |
| 3 · R09 | 家庭语音、唤醒与视觉 | 音频会话、VAD/ASR/TTS、声学处理、媒体传输、CameraX、可用性与功耗 | 用户可停止和撤销采集，离线模式可复现，锁屏和网络恢复行为有真机记录 |
| 4 · R10 | 受控任务、提醒和外部集成 | 工具注册、显式审批、授权凭据、审计、取消、调度与限流 | 请求内容变更使原审批失效，未授权调用被拒绝，重试不导致重复副作用 |
| 5 · R11 | Advanced 独立发行 | 独立应用与依赖图、平台适配、权限撤销和发布校验 | 普通包无高级依赖，高级能力逐项验证且可撤销 |
| 跨阶段 | 质量、交付、日常运行 | 契约测试、真机基准、依赖清单、日志、发布检查 | 证据区分文档可行性、探针实测及产品验收，诊断无需个人内容 |

## Phase 0 构建、存储与安全接入

| 能力 | 采用或验证 | 备选与取舍 |
| --- | --- | --- |
| Android 项目结构 | Kotlin、Compose、协程、Room。先建一个应用模块，按功能包组织；参考 Now in Android 的状态流和测试方式，模块拆分等独立边界出现后再做。 | View 体系适合已有旧 UI，Compose Multiplatform 等 Phase 2 要共享实际代码时再评估。 [Now in Android](https://github.com/android/nowinandroid) · [AndroidX](https://github.com/androidx/androidx) |
| 数据库、密钥与迁移 | 延续 Room + SQLCipherDriver 与 Android Keystore。先定身份、包装密钥、加密库三者的初始化和恢复状态，覆盖进程中断、缺失、错误密钥、迁移失败和备份排除。迁移以版本化 schema 和真机回开验收。 | Zetetic 直接 API 是 Room 驱动实测出现阻塞时的回退。明文 SQLite 可用于无敏感数据的测试对照。 [SQLCipher Android](https://github.com/sqlcipher/sqlcipher-android) · [Android Keystore](https://developer.android.com/privacy-and-security/keystore) · [Room 迁移](https://developer.android.com/training/data-storage/room/migrating-db-versions) |
| 设备 HTTP 与客户端 | 继续 Netty HTTP/1.1 + Android JSSE。生产路径补 Host/Origin、边界大小/并发/超时、异常与前台生命周期。Web 用同源 Fetch，原生 JVM 客户端试 OkHttp，已有多端共享逻辑再比较 Ktor Client。 | Ktor Server 可做兼容性对照，切换前需复测 Android TLS、依赖和包体；WSS 等出现主动推送场景再试。 [Netty](https://github.com/netty/netty) · [OkHttp](https://github.com/lysine-dev/okhttp) · [Ktor](https://github.com/ktorio/ktor) |
| 浏览器证书引导 | P0 用明确导入的开发叶证书。生产候选为受控域名 + 标准可信证书，或由用户明确管理的局域网 CA。验证证书初次获得、续期、设备换 IP、时钟错误、DNS 解析与备选用户流程。 | mkcert 用于本地开发，step-ca 可评估受控环境签发和轮换。公有 CA 的 DNS-01 可验证自有域名，但域名解析与证书运维需要独立决策。页面须先通过浏览器 TLS 验证，二维码里的指纹无法让网页自行决定证书信任。 [mkcert](https://github.com/FiloSottile/mkcert) · [step-ca](https://github.com/smallstep/certificates) · [Let's Encrypt DNS-01](https://letsencrypt.org/docs/challenge-types/) |
| 配对、身份和发现 | Android 先显示可核对设备信息，以一次性邀请和设备端确认授予作用域。P0 候选为会话过期、刷新或设备重启后重新进入受设备确认的配对流程，撤销后不能借旧授权重连。重新配对若产生新的 client_id，旧会话中未确认的写入先查设备状态并由用户确认，避免跨 client_id 自动重试造成重复。可用 ZXing 在手机上生成二维码，用户也能手输地址。 | LocalSend 的发现与证书流程、PairDrop 的信令/点对点体验作参考。后续原生发现评估 Android NSD/mDNS，必要时再评估 BLE/NFC；发现结果仍须认证。Nearby Connections 可评估原生端近距离接入，须确认 Google Play 服务可用性和两端互通。稳定域名确定后再评估 WebAuthn 与平台凭据，先验证 RP ID、跨设备凭据及撤销语义。 [ZXing](https://github.com/zxing/zxing) · [LocalSend 协议](https://github.com/localsend/protocol) · [PairDrop](https://github.com/schlagmichdoch/PairDrop) · [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd) · [WebAuthn](https://www.w3.org/TR/webauthn-3/) · [Nearby Connections](https://developers.google.com/nearby/connections/overview) |
| JSON、前端及验收 | Web 用原生 DOM + TypeScript + Fetch，先用 tsc，需打包时再加 Vite；Android 比较 kotlinx.serialization 与平台 JSON。以合成正负样例约束请求结构，并在 Playwright 中测试重启、断连、重试、撤销和浏览器存储。 | 有第二种客户端时评估 JSON Schema/Ajv、OpenAPI Generator 的实质收益；契约测试可以检查生成代码与设备实际的错误语义。 [TypeScript](https://github.com/microsoft/TypeScript) · [Vite](https://github.com/vitejs/vite) · [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) · [Ajv](https://github.com/ajv-validator/ajv) · [OpenAPI Generator](https://github.com/OpenAPITools/openapi-generator) · [Playwright](https://github.com/microsoft/playwright) |

### 实施顺序

1. **P0-02**。一个 Android 入口走通身份初始化、原子写入封装文件、加密库打开、受控写入和重开。覆盖数据库存在但封装或密钥缺失、锁屏、初始化中断、迁移失败与系统备份排除。
2. **P0-03**。在开发证书环境验证正式授权。先冻结会话如何重建、撤销传播和 Wi-Fi 地址变化后的重新连接行为，再写 Web 界面。
3. **P0-04**。在同一数据库事务提交记忆和回执。正式契约要定义超窗拒绝如何实现。候选为设备签发或记录有明确期限的写入票据，或保留足以识别旧请求的设备侧登记；单靠客户端时间戳或过期后删除所有记录无法区分旧请求与新请求。
4. **P0-05/06**。验证 Web 无持久记忆或凭据、错误路径可恢复，并将 Android 17 LAN 权限、16 KiB 真机运行、真实证书引导分别列为产品兼容检查。 [Android 局域网权限](https://developer.android.com/privacy-and-security/local-network-permission) · [Android 16 KiB](https://developer.android.com/guide/practices/page-sizes)

## Phase 1 模型、记忆检索与恢复

| 能力 | 优先试验 | 备选、限制或复用边界 |
| --- | --- | --- |
| 稳定人格与对话 | 人格配置和可读版本存于设备。模型网关只接收这次生成所需上下文，支持流结束、取消、超时、结构校验及错误回退。文字流优先试 HTTP 流和带 Authorization 的 Fetch，双向推送需求出现后再比较 WSS。用合成对话验证模型切换、上下文预算和用户纠错。 | 先比较一个本地模型和一个显式启用的远程提供商，通过薄适配层控制数据与成本。Ollama 可作开发对照；LiteLLM 可作网关参考，接入前需评估运行地点、凭据、日志和数据留存。 [Ollama](https://github.com/ollama/ollama) · [LiteLLM](https://github.com/BerriAI/litellm) |
| Android 端侧推理 | 优先比较 LiteRT-LM Kotlin SDK 与 llama.cpp Android 路径，在 Android 测试手机 上记录同等效果下的首字延迟、吞吐、峰值 RSS、热降频、耗电与取消。Google AI Edge Gallery 用作本地模型体验参考。 | MLC LLM 评估 GPU 路径和编译成本，ExecuTorch 适于已有 PyTorch 导出资产，ONNX Runtime Mobile 可用于嵌入、分类或媒体，当前 GitHub 主仓查询返回 404，先以官方 Android 文档评估，纳入构建前核对工件来源。ML Kit GenAI / Gemini Nano 属设备能力可用性探测候选，按 API、地区及机型验证。生成对照可用同规模的 Qwen 小模型和平台支持的 Gemma 变体，逐款核对权重、量化版本、再分发及商用条款。 [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM/blob/main/docs/api/kotlin/getting_started.md) · [llama.cpp Android](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md) · [AI Edge Gallery](https://github.com/google-ai-edge/gallery) · [MLC LLM](https://github.com/mlc-ai/mlc-llm) · [ExecuTorch](https://github.com/pytorch/executorch) · [ONNX Runtime Mobile](https://onnxruntime.ai/docs/get-started/with-mobile.html) · [Android Gemini Nano](https://developer.android.com/ai/gemini-nano) · [Qwen3-0.6B](https://huggingface.co/Qwen/Qwen3-0.6B) · [Gemma 条款](https://gemma.ai/resources/terms/) |
| 记忆提取与纠错 | 提取结果先作为待确认建议，保留来源、时间、修订和冲突信息。Android 用例在用户动作后存储或删除。先支持精确筛选和全文搜索，先确认 SQLCipher 构建具备 FTS5。 | 中文测试覆盖短查询、专名和混写。trigram 适于子串搜索，单/双字查询需验证独立回退。检索指标不足再以 BGE small-zh 或 Qwen3-Embedding 试端侧嵌入和 sqlite-vec，派生向量随正文删除并处于同一加密边界；先验证扩展加载、ABI 和 16 KiB。Mem0、Graphiti 参考抽取/时序关系，外部检索服务不持有项目权威数据。 [SQLite FTS5](https://www.sqlite.org/fts5.html) · [sqlite-vec](https://github.com/asg017/sqlite-vec) · [Mem0](https://github.com/mem0ai/mem0) · [Graphiti](https://github.com/getzep/graphiti) · [BGE small-zh](https://huggingface.co/BAAI/bge-small-zh-v1.5) · [Qwen3-Embedding](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B) |
| 备份、导出与恢复 | 先在设备端生成一致性快照，评估 Tink Streaming AEAD，恢复密钥独立于旧手机。合成样例覆盖截断、错误密钥、旧版格式、损坏和授权不复活。先用 Android Storage Access Framework 本地导出，云端可比较 WebDAV 与 S3 兼容的密文对象存储，验证上传中断、完整性和保留期限。 | age 评估标准文件互通、Android 集成和独立恢复，restic 参考验证与保留策略。整库快照需要明确客户端授权、会话、配对和主节点身份怎样排除或重建。 [Tink Java](https://github.com/tink-crypto/tink-java) · [Tink Streaming AEAD](https://developers.google.com/tink/encrypt-large-files-or-data-streams) · [age](https://github.com/FiloSottile/age) · [restic](https://github.com/restic/restic) · [Android Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) |

P1-03 验证现有 SQLCipher 构建启用了 FTS5，确认 trigram 全文查询漏掉少于三个 Unicode 字符的子串。已采用直接读取加密原表的字面搜索，统一覆盖单字、双字和标点。 [实测与后续索引条件](VERIFICATION.md#P1-03.md)

P1-04 对有大小上限的记忆档案使用 Android 平台 AES-256-GCM，恢复演练使用同一 SQLCipher 驱动的内存库。Tink Streaming AEAD 留作更大档案候选。 [格式和取舍](decisions/P1-04.md)

## Phase 2 客户端、连通性与远程接入

| 能力 | 优先试验 | 备选、限制或复用边界 |
| --- | --- | --- |
| Web 和桌面 | 保持 Web 契约先导。一个桌面客户端验证登录、断网、撤销和安全存储。Tauri 2 可复用 Web UI，配套系统 keychain；分别评估 macOS、Windows、Linux WebView 与安装包差异。 | Compose Multiplatform Desktop 适合 Kotlin 共享，Flutter 是跨端 UI 候选，Electron 权衡 Chromium 一致性、更新与资源开销。客户端只持最少凭据和可清除状态。 [Tauri](https://github.com/tauri-apps/tauri) · [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) · [Flutter](https://github.com/flutter/flutter) · [Electron](https://github.com/electron/electron) |
| Android 与 iOS | 首先上线一种原生客户端，Android 可复用 Kotlin DTO、契约用例和授权状态机，iOS 评估 SwiftUI + Keychain。跨端共享范围清楚后用 KMP 比较共享网络与领域层；React Native 可在团队采用 TypeScript 共用 UI 时作为备选，系统钥匙串和设备发现仍需平台桥接验证。 | 普通 Android 用户端与 AI Device 分包；Apple 平台用系统权限、签名和本地网络发现规范分别验证。 [KMP](https://kotlinlang.org/docs/multiplatform/) · [React Native](https://github.com/react/react-native) · [SwiftUI](https://developer.apple.com/documentation/swiftui/) · [Apple Keychain](https://developer.apple.com/documentation/security/keychain-services) · [Apple 本地网络隐私](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) |
| 加密远程连接 | 先用 WireGuard/Tailscale 作远程拓扑和 NAT 实验，验证地址发现、中继回退、重连和撤销。Headscale 仅作为自托管控制面候选。设备级隧道与应用会话授权同时保留。 | 浏览器路径评估 WebRTC DataChannel + coturn，需独立验证信令身份绑定、TURN 中继、网络切换和长程撤销。外部 HTTPS/WSS 代理若终止设备 TLS，需要单独的端到端安全方案才能进入候选。 [WireGuard Android](https://github.com/WireGuard/wireguard-android) · [Tailscale](https://github.com/tailscale/tailscale) · [DERP](https://tailscale.com/docs/reference/derp-servers) · [Headscale](https://github.com/juanfont/headscale) · [coturn](https://github.com/coturn/coturn) · [WebRTC](https://www.w3.org/TR/webrtc/) |
| 状态同步 | 同步版本、操作结果和有限事件，设备作为唯一写入端；客户端恢复时查询设备确认。 | Matrix 和 Syncthing 可参考重连及传输，但持久复制协议不符合长期记忆权威约束。iroh 可作原生点对点备选，评估 Rust/客户端封装、浏览器互通和中继恢复。 [Matrix 规范](https://github.com/matrix-org/matrix-spec) · [Syncthing](https://github.com/syncthing/syncthing) · [iroh](https://github.com/n0-computer/iroh) |

## Phase 3 语音、视觉与设备运行

| 能力 | 优先试验 | 备选、限制或复用边界 |
| --- | --- | --- |
| 手动语音会话 | 先完成主动按键说话。比较 sherpa-onnx 流式 ASR/TTS 和 whisper.cpp 多语言 ASR。加入 VAD 端点、取消、抢话、流式转写及音频焦点，实测普通话、混写、噪声与蓝牙路由。 | Android SpeechRecognizer / TextToSpeech 适合能力比较，离线和数据路径依赖引擎或语言包，应断网实测。Silero VAD 可做阈值比较。Piper 当前上游为 GPL-3.0 项目，声音模型各有条款，评估授权可行性后再考虑集成。 [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) · [whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [Silero VAD](https://github.com/snakers4/silero-vad) · [Piper](https://github.com/OHF-Voice/piper1-gpl) · [Android SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer) |
| 局部唤醒词 | 明确启用后先试 sherpa-onnx Keyword Spotting，测普通话、远场、噪声、误唤醒、漏唤醒和连续功耗。支持一键停用及显眼的采集状态。 | openWakeWord 作模型和端点比较，代码与内置权重授权不同，内置权重标明 CC BY-NC-SA 4.0。Home Assistant / Wyoming / ESPHome 参考卫星架构和状态设计，部署独立家庭基础设施需另决策。 [sherpa-onnx KWS](https://k2-fsa.github.io/sherpa/onnx/kws/index.html) · [openWakeWord](https://github.com/dscripka/openWakeWord) · [Wyoming](https://github.com/OHF-Voice/wyoming) · [ESPHome](https://github.com/esphome/esphome) |
| 实时媒体 | 市场验证先测 Android 本机采播、焦点和中断恢复。若需要在 Android 两端之间传送实时媒体，沿用 Norvel 同账号与中央服务器架构，再评估 LiveKit Android 与中央 SFU，验证双方显式参与、端到端加密、媒体结束及撤销后的资源释放。 | LiveKit E2EE 需要会话密钥管理；信令和 API 与 E2EE 媒体采用不同保护路径，不在信令里发送记忆或媒体密钥明文。 [LiveKit Server](https://github.com/livekit/livekit) · [LiveKit Android](https://github.com/livekit/client-sdk-android) · [LiveKit E2EE](https://docs.livekit.io/transport/encryption/) |
| 视觉 | CameraX 绑定可见会话生命周期，停止、撤权、超时或离开页面即释放。先量测单帧本地处理的延迟和内存，再决定是否启用视频和多模态。 | ML Kit 可评估 OCR 和物体检测，MediaPipe Tasks 可评估端侧视觉任务，LiteRT-LM 按真机可用性验证多模态。需要云模型时由用户明确允许发送选中图像。 [CameraX](https://developer.android.com/media/camera/camerax) · [ML Kit Vision](https://developers.google.com/ml-kit/vision) · [MediaPipe](https://github.com/google-ai-edge/mediapipe) |
| 生命周期、设备健康 | 前台可视会话、网络状态、音频焦点、权限撤销及 Android 电源/热状态；记录锁屏、断电恢复、Wi-Fi 重连、低电量、温升与电池保护行为。可推迟维护工作用 WorkManager。 | 前台服务类型与启动限制要按目标 Android、厂商和传感器权限实测；系统约束决定长时运行能力。 [前台服务类型](https://developer.android.com/develop/background-work/services/fgs/service-types) · [后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) · [WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent) |

## Phase 4 与 Phase 5 安全工具和发行

| 能力 | 优先试验 | 备选、限制或复用边界 |
| --- | --- | --- |
| 工具编排 | Android 持有工具清单、schema 与确定性权限。模型只能提出候选调用，审批绑定操作者、工具、目标、规范化参数、有效期和一次执行。先从可审阅的本地草稿与提醒入手。 | MCP Kotlin SDK 可用于边界互操作；AppFunctions 用于暴露用户允许的本应用工作流，按系统和许可验证。LangGraph 参考中断/恢复。外来工具描述、网页数据与模型结果均不授予权限。 [MCP 规范](https://github.com/modelcontextprotocol/modelcontextprotocol) · [MCP Kotlin SDK](https://github.com/modelcontextprotocol/kotlin-sdk) · [Android AppFunctions](https://developer.android.com/ai/appfunctions) · [LangGraph](https://github.com/langchain-ai/langgraph) |
| 连接器与提醒 | 日历和邮件先通过系统 Intent、Calendar Provider 或官方服务 API 生成草稿，OAuth 与 scope 按连接器记录；用户可取消、撤销、设置安静时间。普通延期任务验证 WorkManager，精确提醒单独验证权限和商店适用政策。 | Home Assistant REST 适合作用户主动授权的家庭连接器；设备动作同样受确定性权限与审批层约束。 [Android 通用 Intent](https://developer.android.com/guide/components/intents-common) · [Android AlarmManager](https://developer.android.com/develop/background-work/services/alarms) · [Home Assistant REST](https://contributors.home-assistant.io/core/internals/rest-api/) |
| Advanced | 各发行包建立独立构建、签名、依赖、权限和验收清单。普通版基线采用 Android 官方 API；高级适配器先做用途与权限审查。 | 产品发布前比较分发要求，清点 SDK 与模型分发条款，评估身份验证、目标 API、数据安全申报和 16 KiB 合规。 [Google Play 目标 API](https://developer.android.com/google/play/requirements/target-sdk) · [Android 发布准备](https://developer.android.com/studio/publish/preparing) · [Android 开发者验证](https://developer.android.com/developer-verification) |

## 许可证与维护优先复核

| 候选 | 已核对的上游信息与采用条件 |
| --- | --- |
| SQLCipher Android Community | 上游 BSD 风格条款要求保留版权与许可声明。发布复核精确 AAR 内的第三方声明，Commercial/Enterprise 工件另核授权。 [SQLCipher Android LICENSE](https://github.com/sqlcipher/sqlcipher-android/blob/master/LICENSE) |
| Netty、OkHttp、Ktor | 上游代码列 Apache-2.0。OkHttp 上游现为 lysine-dev/okhttp，冻结依赖时核对仓库、Maven 坐标及发布者对应关系。 [Netty](https://github.com/netty/netty) · [OkHttp](https://github.com/lysine-dev/okhttp) · [Ktor](https://github.com/ktorio/ktor) |
| LiteRT-LM、llama.cpp、sherpa-onnx、whisper.cpp | 代码分别为 Apache-2.0、MIT、Apache-2.0、MIT。模型权重、量化文件、声音包、NPU 后端或所附运行库各自核对。 [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) · [llama.cpp](https://github.com/ggml-org/llama.cpp) · [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) · [whisper.cpp](https://github.com/ggml-org/whisper.cpp) |
| Tink、age、Tauri | Tink Java 为 Apache-2.0，age 为 BSD-3-Clause，Tauri 提供 MIT 和 Apache-2.0 授权。桌面打包时插件和系统安全存储桥各自清点。 [Tink Java](https://github.com/tink-crypto/tink-java) · [age](https://github.com/FiloSottile/age) · [Tauri](https://github.com/tauri-apps/tauri) |
| PairDrop、Piper、openWakeWord | PairDrop 与 Piper 的上游代码为 GPL-3.0。openWakeWord 代码为 Apache-2.0，内置权重含非商业限制。本轮用于对照，计划复制代码或分发权重时再核许可与发布方式。 [PairDrop](https://github.com/schlagmichdoch/PairDrop) · [Piper](https://github.com/OHF-Voice/piper1-gpl) · [openWakeWord](https://github.com/dscripka/openWakeWord#license) |
| mkcert、sqlite-vec、LiteLLM | mkcert 用作本机实验。sqlite-vec 集成前复核维护、原生库构建与发布。LiteLLM 有社区和企业能力，具体功能及部署所用版本单独核对。 [mkcert](https://github.com/FiloSottile/mkcert) · [sqlite-vec](https://github.com/asg017/sqlite-vec) · [LiteLLM](https://github.com/BerriAI/litellm) |

## 质量与技术引入条件

| 领域 | 做法与候选 |
| --- | --- |
| 端到端与安全回归 | Room 启用 schema 导出与真实迁移测试，测试假 DB 和真机 SQLCipher 分别覆盖失败行为。Playwright 覆盖设备启动、证书、浏览器状态和撤销；OWASP MASTG 用作移动端安全验收参考。 [Room 迁移测试](https://developer.android.com/training/data-storage/room/migrating-db-versions) · [Playwright](https://github.com/microsoft/playwright) · [OWASP MASTG](https://github.com/OWASP/mastg) |
| 性能与诊断 | Android Macrobenchmark 与 Perfetto 记录启动、持久化、推理首字、媒体延迟、内存和功耗；脱敏的本地事件日志记录版本、错误类型和操作结果。远程遥测单独决策。 [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview) · [Perfetto](https://github.com/google/perfetto) |
| 供应链 | 项目落地后固定依赖与校验，检查传递依赖和原生库，按发布需求生成 CycloneDX SBOM，OSV-Scanner 检查已知风险。公开源码与开放分发是两项判断，分别登记引入版本、许可证、模型权重条款、上游更新和替代方案。 [Gradle 依赖验证](https://docs.gradle.org/current/userguide/dependency_verification.html) · [CycloneDX Gradle 插件](https://github.com/CycloneDX/cyclonedx-gradle-plugin) · [OSV-Scanner](https://github.com/google/osv-scanner) |

每次接入以一个能力的本地验收为单位。比较候选时记录准确版本、SDK/ABI、许可证、额外运行服务、外发数据、性能与失败处理。当前文档结论来自上游资料及 P0-01 已有实验；Phase 1–5 候选须用合成数据补真机或跨端证据后才能定版。


## Local-AI 与 AIRI

2026-11-23 核对 smartworldarafath/Local-AI 的 `ac354f3` 与 moeru-ai/airi 的 `aecccde`。记忆侧最适合借鉴候选排序，语音侧可以直接用上游分句器为 Kotlin 实现提供预期输出。对应的两个 Android 设备端任务均待实施。[记忆相关候选](DEVELOPMENT_PLAN.md#p4-05-记忆相关候选) · [长回复按自然句朗读](DEVELOPMENT_PLAN.md#p3-04-长回复按自然句朗读)

### Local-AI 的记忆召回与语音识别

- **候选排序可参考。** `MemoryRepository` 组合关键词与向量分数，缺少向量时仍可按词检索。`MemorySearchService.memorySearchTokens` 的部分评分路径会过滤长度小于 3 的词。Norvel 应保留现有“灯”“瓷砖”等短词的字面命中，再对设备加密库中的相关候选做全库排序、分页。上游 `EmbeddingService.embedBatch` 向所选 provider 传入文本，提供商配置会决定处理地点。首轮候选在设备端计算，端侧向量模型留待召回效果实测后评估。[混合排序](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/app/src/main/java/me/rerere/rikkahub/data/repository/MemoryRepository.kt) · [查询分词](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/app/src/main/java/me/rerere/rikkahub/data/ai/MemorySearchService.kt) · [嵌入调用](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/app/src/main/java/me/rerere/rikkahub/data/ai/rag/EmbeddingService.kt)
- **上下文只借鉴预算分配。** `selectSmartMemoryContext` 先为当前请求和近期对话留空间，再选择候选。上游提示词还允许模型调用记忆增删改工具。Norvel 的候选用于用户选来源，发送草稿前仍核对勾选的编号和版本，普通聊天沿用已授权的上下文范围。Local-AI 的根许可证写 AGPL-3.0，README 标作 GPL-3.0。当前结论限于参考行为，若复制源码应先厘清授权。[上下文规划](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/app/src/main/java/me/rerere/rikkahub/data/ai/MemoryContextPlanner.kt) · [LICENSE](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/LICENSE) · [README](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/README.md)
- **独立识别工件可用于对照。** 上游 `:speech` 下载并核验官方 sherpa-onnx 1.13.4 AAR，同时依赖自身的 `:common` 和 `:ai`。将来可在独立测试包里用同一组合成 PCM 和现有 Vosk 比较数字、品牌名、出稿延迟和内存。工件、具体权重、ABI 和真机表现分别核对。这项识别器实验独立于朗读分句。[上游构建](https://github.com/smartworldarafath/Local-AI/blob/ac354f362cf6532f169d0f573170cf0f6a8e74f8/speech/build.gradle.kts) · [Norvel 现有录入](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/LocalDictation.kt)

### AIRI 的朗读与打断

- **分句器与测试输入可直接用作开发机对照。** MIT 包中的 TypeScript 类 `MarkdownSegmenter` 识别中英文句末，并保护小数、链接、代码和公式。调研在 Node 26.7.0 下逐字符调用 `push`，最后调用 `end`，比较分段数组及拼回的原文。中文含金额、含中文句号的公式、含小数的编号列表三组断言通过。此证据只覆盖上游分句。Android 的引擎长度上限、队列和听感需在 P3-04 验收。[源码](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/core-agent/src/voice/output/speech-transformation/segmenter.ts) · [测试输入与期望](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/core-agent/src/voice/output/speech-transformation/segmenter.test.ts) · [包声明](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/core-agent/package.json)
- **打断时序可参考。** 手动录入与旧播放重叠时，`SpeechInputAttempt.admitCapture` 等待播放静音回执，等待中可取消。Norvel 的 `generation` 和录入会话身份已用于拒绝迟到回调。可先在真机扬声器与蓝牙上测“打断朗读并说话”时旧尾音是否进入新录入，再决定是否增加静音等待。[输入时序](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/core-agent/src/voice/input/attempt.ts) · [停止与失败测试](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/core-agent/src/voice/output/response.test.ts) · [Norvel 语音入口](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/LocalVoiceActivity.kt)
- **记忆模块只作设计对照。** AIRI 的 `memoryRepo` 使用浏览器存储适配层、跨窗口锁、按角色归属的记录和删除标记。`memory-pgvector` 在该提交只有模块连接和退出处理，配置回调为空。Norvel 继续由 Android 设备在加密库内核对记录版本与写入回执。[实际仓储](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/stage-ui/src/database/repos/memory.repo.ts) · [pgvector 模块入口](https://github.com/moeru-ai/airi/blob/aecccdeb8568090b2150ff594c9e943e3a2b071d/packages/memory-pgvector/src/index.ts)

## DeepSeek Harness

2026-11-23 核对官方仓库的 `4b399c39a6d1479cd84ca591b4d7c88e24d38a96`。上游处于开发者预览阶段，宿主用 Node.js 和 Cordis 加载插件。Norvel 继续通过 Kotlin 适配器接入模型，采用下表中可以单独验收的设计。仓库主许可证为 MIT；本轮独立实现行为，Android 包没有新增上游代码或运行时依赖。[固定版本说明](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/README.md) · [许可证](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/LICENSE)

| 技术 | Norvel 的决定 | 验收方式 |
| --- | --- | --- |
| 提供商错误与重试策略分开 | 第一项落地。对话和整理草稿从 429 或 503 响应中提取等待时长，错误正文、请求标识和 Key 均不进入提示。重新发起计费请求由用户操作。[适配器](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm-deepseek/src/transport.ts) · [上游测试](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm-deepseek/tests/stream.spec.ts) | 用本地 HTTP 服务返回秒数、未来日期、无效和重复响应头。检查失败分类、等待时长，以及每例只收到一次 POST。 |
| 流式事件与使用量分开 | 已接入本轮对话和成功保存的任务草稿。上游 DeepSeek 适配器此处使用 Messages 事件。Norvel 按现用 Chat Completions 的结束原因帧读取实报，等到完整结束标记后显示。用量只留在当前设备前台会话。缓存命中与未命中之和等于输入总数时，展示其中的缓存命中量。[流式契约](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/llm-streaming.md) · [用量计量](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/token-meter.md) | 验证末帧计数、缺报、零值、取消、中断及异常计数。使用量与生成正文分别处理。[DeepSeek 接口定义](https://api-docs.deepseek.com/api/create-chat-completion/) |
| 流中的失败事件 | DeepSeek 发出服务端中断或推理资源不足的结束原因时，立即停止当前生成并在对话和整理页说明原因。[上游失败语义](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/llm-streaming.md) | 保持连接打开并核对失败状态，检查已显示的片段、草稿与重复请求次数。 |
| 按字节边界验收流式文本 | 采用上游逐字节拆分输入的回归方法。在 Android 现有适配器补齐流首 BOM 与三种换行，保留行长度限制，并独立核对结束标记。[上游分帧用例](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm-deepseek/tests/stream.spec.ts) | 逐字节发送中文、表情与心跳；逐段核对正文，另验超限与最后一帧缺空行。[SSE 规范](https://html.spec.whatwg.org/multipage/server-sent-events.html#event-stream-interpretation) |
| 请求上下文与长期记忆分开 | 对照上游对选定范围的压缩设计，设备对话按实际请求中的历史轮次显示带入数和略过数，覆盖未完成轮次、轮数上限和 UTF-8 字节预算。整理任务继续使用明确选定的笔记版本。若市场样本出现超长任务，先用合成数据比较保留来源与数量的准确率，再决定是否需要摘要。[上下文压缩](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/compaction.md) | 检查失败和取消轮次不进入后续请求；更正或删除来源后，旧版本不能被摘要重新带回。 |
| 审批请求、决定与执行分开 | 日历和邮件在设备上固定接收方与内容。两分钟前台预览同时核对系统日期时间与经过时长，写入批准和打开编辑器前都重查。后续连接器应把批准对应到这一份预览，沿用现有加密回执。上游按请求关联审批事件的做法可用于验收历史记录。[批准契约](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/approval.md) | 改接收方、换正文或离开前台后，旧批准不能使用；取消与成功交接可区分。 |
| 只读状态视图 | 客户端继续按同账号授权读设备任务状态，中央服务转发密文。若任务历史增长到分页成为瓶颈，可对比设备计算的摘要与逐条重读结果，再评估检查点。[状态视图](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/session-projection.md) | 比较重启、取消和删除后的列表与设备详情；撤销授权后收起旧视图。 |

本次没有引入动态第三方插件、通用终端或并行子执行器。现有采购任务的实测已经覆盖单执行器与分片的来源准确率和开销。[项目对照结果](VERIFICATION.md#P4-01.md#执行器对照)

## 开源技术栈增量评估与首批落地（2026-11-25）

在保留既有安全边界（零新增运行时权限、不自动外跳模型生成链接、`AccountApi` 脱敏与不上传云端长期记忆主库）与 RianStudio 6.2.0 设计体系的前提下，从 GitHub 与 Jetpack 官方生态筛选并接入以下 3 项已验证开源技术：

| 组件 / 仓库 | 固定版本与协议 | 接入位置与核心收益 | 安全与架构边界 |
| :--- | :--- | :--- | :--- |
| [mikepenz/multiplatform-markdown-renderer](https://github.com/mikepenz/multiplatform-markdown-renderer)（含 `-m3`） | `0.45.0`（Apache-2.0） | 经 [NorvelMarkdown.kt](../android/shared-ui/src/main/kotlin/norvel/ui/NorvelMarkdown.kt) 统一渲染 [CompanionChat.kt](../android/account/src/main/kotlin/norvel/companion/CompanionChat.kt) 助手回复与「共同经历」概述，以及 [ChatActivity.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/ChatActivity.kt) 本地调试回合，支持标题/加粗/列表/代码样式，并映射 RianStudio `MaterialTheme.colorScheme` 与 `RianType.mono`。 | 内层包装 `SelectionContainer` 保留文本复制；注入 `NoOpUriHandler` 阻断模型输出链接静默触发外部浏览器或系统 Intent；含 `[1]` 来源引用的任务草稿继续沿用 [CitedDraftText.kt](../android/shared-ui/src/main/kotlin/norvel/tasks/CitedDraftText.kt)，不作 Markdown 二次解析。 |
| [androidx.profileinstaller:profileinstaller](https://developer.android.com/topic/performance/baselineprofiles/overview) + 自定义 ART 基线配置 | `1.4.1`（Apache-2.0） | 通过 [宿主基线配置](../android/ai-device/app/src/main/baseline-prof.txt) 与 [客户端基线配置](../clients/android/src/main/baseline-prof.txt) 在编译期打包启动、Compose/RianTheme、SQLCipher、BouncyCastle、Markdown 与网络序列化热点路径供 ART 预编译；同步在 [AccountApi.kt](../clients/account-shared/src/main/kotlin/norvel/account/AccountApi.kt) 复用只读 `strictAccountGson` 实例并在 `close()` 中释放连接池与调度线程池。 | 纯启动与资源回收优化，不增加联网行为或后台保活权限；Release 构建通过 `compileReleaseArtProfile`。 |
| [google/zxing](https://github.com/google/zxing)（`core` 纯 Java 模块） | `3.5.4`（Apache-2.0） | 在宿主开发局域网配对页（[PairingQrCode.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/PairingQrCode.kt)、[DevicePairing.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/DevicePairing.kt)）本地生成离线二维码卡片 `PairingQrCard`。 | 仅限 debug 配对面板、零相机权限、不引入扫码器/SDK；[encodePairingQr](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/PairingQrCode.kt) 严格限定 `https://` 且 `<= 512` 字符的纯局域网源地址，禁止携带私钥/口令/配对码，扫描或输入后仍须人工核对证书指纹与 6 位配对码。 |
| [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) + 多域中文流式 Zipformer int8 模型 | AAR `2.0.3` / 模型 `2023-12-13`（均为 Apache-2.0） | 通过 [settings.gradle.kts](../android/ai-device/settings.gradle.kts) 与 [app/build.gradle.kts](../android/ai-device/app/build.gradle.kts) 验证双工件 SHA-256（`sherpa-onnx-static-link-onnxruntime-2.0.3.aar`: `7744a3...7b4`、`sherpa-onnx-streaming-zipformer-multi-zh-hans-int8-2023-12-13.tar.bz2`: `1a6a02...ea1`）并在构建期解包 `encoder.onnx`/`decoder.onnx`/`joiner.onnx`/`tokens.txt` 至 `sherpa-mandarin/`；驱动 [ForegroundSpeechModel.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/ForegroundSpeechModel.kt)、[LocalDictation.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/LocalDictation.kt) 与宿主统一对话按住/点击说话控制器 [CompanionDictationHost.kt](../android/ai-device/app/src/debug/java/norvel/aidevice/ui/CompanionDictationHost.kt)（经 [CompanionDictation.kt](../android/account/src/main/kotlin/norvel/companion/CompanionDictation.kt) 接入 [CompanionChat.kt](../android/account/src/main/kotlin/norvel/companion/CompanionChat.kt)）。 | 仅集成于设备端 debug（客户端保持零语音模型与零麦克风权限）；延续麦克风默认关闭、前台解锁态校验、`VoiceAudioFocus`、`MicrophoneSilenced` 静音检测、30 秒单次上限、`ON_PAUSE`/切页/失焦自动撤权释放，语音转写仅填入 2,048 字节上限的可编辑草稿，不自动发送。 |

### 后续候选技术池（暂未集成）

- **`google-ai-edge/LiteRT-LM`（`0.19.1`，Apache-2.0；已完成 `Android 测试手机` 实测暂不接入主包）**：已在Android 测试手机 用隔离评估包实测 `Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm`（`327.6 MiB`，Apache-2.0，关闭思考模式）。GPU（OpenCL）稳态推理耗时 `0.29–1.05 s`、`cancelProcess()` 响应 `1 ms`、温升 `+1.4 °C`（`thermalStatus=0`），工程通路可行；但 `GPU totalPss` 达 `1.81 GiB`（CPU `VmHWM` `1.28 GiB`），且 `0.6B` 在装修算价（将 `12.50×8+180` 算成 `1000 元`）与 4 轮「共同经历」摘要中丢失改期和商品细节，暂不适合替代云端 `gemini-3.8-flash` / `DeepSeek` 或常驻宿主；若后续引入，仅宜作独立按需下载的断网闲聊兜底并至少评估 `1.7B` 级模型准确率。[三星 Android 测试手机 实测报告](VERIFICATION.md#LITERT-LM-EVAL.md)
- **可选中英混合流式 Zipformer（`sherpa-onnx`）**：当前已落地 14,000 小时多领域简体中文流式模型；若日常试用中出现高频中英混读转写需求，可再评估切换或补充 `bilingual-zh-en` 模型并测量安装包与原生堆增量。
