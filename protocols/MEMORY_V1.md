# Phase 0 记忆协议 v1

开发版在 [配对](PAIRING_V1.md) 后接受 `POST /api/v1/memory`。发送与设备同源的 `Origin`、`Authorization: Bearer …` 和 `Content-Type: application/json`。UTF-8 请求体必须有明确的 `Content-Length`，上限 16 KiB。响应禁缓存，设备根据会话确定客户端 ID 与权限。

## 请求与响应

请求包含 `protocol_version`、`request_id`、`operation`、`payload` 四个字段。版本是整数 `1`，ID 是规范小写 UUID。每个操作校验所有字段及类型。重复字段、额外字段和未知操作会返回错误。响应含 `protocol_version`、`ok` 及 `result` 或 `error.code`。合法且已解析的 `request_id` 随响应返回。

成功响应必须回传当前请求的 ID。错误响应携带 `request_id` 时，客户端先核对其类型和值，再处理错误码。字段值为 `null`、类型错误或属于其他请求时，当前操作的结果仍待确认。设备在取得请求 ID 前返回的错误可以省略该字段，例如会话已撤销。

| 操作 | 作用域 | `payload` | 成功结果 |
| --- | --- | --- | --- |
| `memory.prepare` | 目标操作的作用域 | `operation` 为 `memory.create` 或 `memory.delete` | `mutation_request_id`、`expires_at` |
| `memory.create` | `memory:write` | `content` 字符串 | `memory_id`、`revision`、`committed_at`、`state: present` |
| `memory.get` | `memory:read` | `memory_id` | 单条记录 |
| `memory.list` | `memory:read` | 可选 `limit` 和 `cursor` | `items`、`next_cursor`，末页时游标为 `null` |
| `memory.delete` | `memory:delete` | `memory_id` | `memory_id`、`revision`、`committed_at`、`state: deleted` |

查询或准备操作使用客户端生成的请求 ID。创建和删除使用设备在 `memory.prepare` 返回的 `mutation_request_id` 作为 `request_id`。正文去除首尾空白后必须非空且至多 4096 UTF-8 字节。记录包含 `memory_id`、`content`、`source_kind`、`source_id`、`created_at`、`updated_at` 和 `revision`。时间以设备 UTC 毫秒表示。设备本地保存记录的来源为 `device`，经此接口保存的来源为 `client`。列表按创建时间与 ID 降序排列，默认 20 条，允许 1 至 50 条。将设备返回的游标原样用于下一页。

## 重试与删除

1. 只有持有对应写入或删除权限的会话才能准备变更。设备签发的 ID 与客户端身份和操作绑定，24 小时内有效。
2. 如果收到的回执丢失，当前会话内使用同一个 ID 和相同负载重试。设备已提交时会回传原有 ID、版本及提交时间，不重复执行。变更负载或操作返回冲突。
3. 删除后，旧创建回执返回 `state: deleted` 和创建时的元数据。旧删除回执返回原删除结果。已删除正文无法通过回执读取。
4. 过期、未签发及属于旧配对身份的 ID 无法执行。重新配对、超过回执期限或结果不明确时，先查询设备确认状态，再决定是否发起新变更。

设备所有者可在 Android 本地纠正记忆。纠正后，`memory.get` 和 `memory.list` 返回同一记录 ID、原始来源与创建时间，以及新的正文、更新时间与版本。已有创建回执继续反映创建时的版本，查询可获得当前版本。

## 错误

假设当前变更的 ID 为 `10000000-0000-4000-8000-000000000001`，设备可在 HTTP 409 中返回以下冲突回执。若回执中的 ID 不同，应保留原变更供用户核对。

```json
{"protocol_version":1,"ok":false,"request_id":"10000000-0000-4000-8000-000000000001","error":{"code":"CONFLICT"}}
```

| HTTP | 错误码 |
| --- | --- |
| `400` | `INVALID_REQUEST`、`UNSUPPORTED_VERSION`、`UNKNOWN_OPERATION` |
| `401` | `UNAUTHENTICATED`、`SESSION_EXPIRED` |
| `403` | `FORBIDDEN`、`REVOKED` |
| `404` | `NOT_FOUND` |
| `409` | `CONFLICT` |
| `410` | `REQUEST_EXPIRED` |
| `413` | `PAYLOAD_TOO_LARGE` |
| `415` | `UNSUPPORTED_MEDIA_TYPE` |
| `423` | `DEVICE_LOCKED` |
| `429` | `RATE_LIMITED`、`RECEIPT_LIMIT` |
| `503` | `KEY_UNAVAILABLE`、`STORAGE_UNAVAILABLE`、`SERVICE_STOPPED` |

连接中断时可能收不到响应。客户端应把未确认的变更显示为待确认。可用 [合成请求示例](examples/memory-v1.json) 复现流程。示例中的设备签发 ID 和记录 ID 应替换为本次请求实际返回的数据。

## Android 同账号密文封装

双方经中央账号服务验证同一账号与选中设备，按登录及授权编号获取对方的 32 字节 X25519 公钥。设备对每项操作复核当前授权。授权编号在本次设备会话内充当记忆协议的客户端编号，使变更回执限定于该授权。

采用 RFC 9180 Auth 模式，DHKEM(X25519, HKDF-SHA256)、HKDF-SHA256、AES-128-GCM。每条消息单独封装，二进制格式为 32 字节 encapsulated key 后接 HPKE 密文，AAD 为空。HPKE info 为 UTF-8 字符串 `norvel-account-memory-v1/<device_id>/<access_id>/<exchange_id>/<direction>`，UUID 为小写带连字符形式，方向为 `request` 或 `response`。请求明文是原记忆协议 JSON，响应明文是两字节大端状态码后接原协议响应 JSON。客户端同时校验请求编号与设备回执。 [账号接口](../server/account/README.md) · [RFC 9180](https://www.rfc-editor.org/rfc/rfc9180.html)

#### 追问的流式回执

Android 客户端在用户点发送后，为 `conversation.send` 请求声明 `X-Norvel-Stream: 1`。支持分段的服务在设备 GET 请求信封时返回同名头。未声明此能力时只返回完整回执。

宿主立即发布首段。首次收到含句号、问号或叹号（中英文）的文本时，允许提前发布一帧，使首句及时可读。其余有新文本的帧间隔至少 250 毫秒。每次发布前核对授权和宿主状态。每帧是截至当时的完整 UTF-8 文本前缀，最长 8192 字节。使用双方已绑定的公钥单独做 HPKE Auth 封装，info 的方向为 `progress/<序号>`。序号从 1 连续递增，上限 256。宿主对设备交换地址的 `/progress` 子路径 POST 密文，并在 `X-Norvel-Sequence` 里标出序号。相同序号与相同密文可以重传，冲突或跳号会被拒绝。

平板 GET 原交换地址，在 `X-Norvel-Sequence` 中提交最近验证的序号，初值为 0。等待时返回 202。有更新时返回 200、最新序号和前缀密文。服务仅暂存最新前缀，旧帧可跳过。客户端核对 HPKE 上下文、序号和前缀连续性，再替换屏幕文本。最终回执优先返回，沿用 `response` 上下文，不携带序号。成功回执必须含匹配的请求编号和覆盖已显示前缀的完整回答。模型截断、失去连接、等待超时或回执验证失败均不得显示完成；重新生成须由用户再次确认。

平板可以在流式请求同时声明 `X-Norvel-Reply-Wake: 1`。仅在 202 响应也含同名值 `1` 时订阅。以下为握手与取件的合成样例，编号对应同一轮交换：

```http
GET /v1/realtime/reply HTTP/1.1
Upgrade: websocket
Connection: Upgrade
X-Norvel-Access: 10000000-0000-4000-8000-000000000001
X-Norvel-Exchange: 10000000-0000-4000-8000-000000000002
```

握手由 WebSocket 库补齐标准头并携带同源登录 Cookie。合法通知为文本 `reply`。每次接收后，按已验证的序号 GET 原交换地址；同轮信号可合并。完成状态仍由匹配请求编号的认证密文终态确定。通知缺失时定时核对，通知链路断开时改为原轮询；继续读取原交换不会重新发起生成。[网关接入说明](../server/realtime/README.md)

浏览器同一登录只为同一设备保留一个活动页面身份。原客户端以 `POST /v1/account/memory-access/<授权编号>/release`、同源 CSRF 和空 JSON 对象结束自己的授权。设备对旧编号的后续核验返回 404。重新打开时产生新的授权编号和端点公钥。页面遇到仍在使用的旧身份时，须由用户显式选择结束旧授权。

### 账号客户端搜索笔记

通过账号密文通道调用 `memory.list` 时，支持正文搜索的设备在结果中附 `supports_search: true`；支持整理任务来源相关候选检索的设备同时附 `supports_source_search: true`。客户端可在后续 `payload` 中传入字符串 `query`，与 `limit`、`cursor` 合用。搜索词最多 256 个 UTF-8 字节，须含非空白字符，禁止 NUL。设备去掉首尾空白，按正文的字面子串匹配，ASCII 字母忽略大小写，百分号及下划线均按字面匹配。先筛选再按原顺序分页，记录格式和读取授权与普通列表相同。

翻页时保留原查询，切换或清除查询时从首页开始。客户端只在设备声明此能力时发送查询词；当设备同时声明 `supports_source_search: true` 时，「从笔记创建整理任务」优先调用 `task.source.search` 进行相关候选检索，遇到旧设备省略该标记或返回 `UNKNOWN_OPERATION` 时自动回退到 `memory.list`。创建整理任务始终只传选中的记录编号和版本。

### 已归入账号的整理任务

Android 客户端沿用上述密文封装、请求编号和错误格式。设备验证活动账号授权及读取权限，按本机配置的账号服务源及授权中的设备登记编号过滤任务。对未归入、归入其他账号和不存在的编号，详情统一返回 404 `NOT_FOUND`。局域网配对入口对这些操作返回 `UNKNOWN_OPERATION`。

| 操作 | payload | result |
| --- | --- | --- |
| `task.create` | `task_id`、`instruction`、`sources`（1–16 项，每项含 `memory_id` 和所见 `revision`） | 新任务的摘要，由设备绑定当前账号登记。原编号及相同创建内容重试时返回该任务当前摘要 |
| `task.source.search` | 可选 `query`、`offset`（默认 `0`）与 `limit`（默认 `10`，上限 `50`） | `items`（每项含 `memory_id`、`revision`、`excerpt`、`related`）及 `next_offset`（无下一页时为 null） |
| `task.list` | 首次可传空对象。支持检索时可传 `query`，翻页时保留原查询并带 `cursor` | `items` 和 `next_cursor`。每页至多 10 项，创建时间、编号降序。每项含 `task_id`、`instruction`、`instruction_revision`、`state`（`pending` 或 `cancelled`），以及可选的 `summary_status` |
| `task.get` | `task_id` | 同样的任务字段、`sources`、可选的 `draft`、`progress` 和 `reminder`。每项含 `memory_id`、选中时的 `revision`、`current_revision`、`content`。版本改变时正文为 null，删除后当前版本和正文均为 null |
| `conversation.get` | 空对象 | `revision`、`enabled`、`summary`、近期完整问答 `recent`（每轮含 `id`、`question`、`answer`，以及可选宿主时间戳 `at`）、可选 `provider_label`（启用时附带），以及可选能力标记 `supports_references`、`supports_time_zone`、`supports_images` |
| `conversation.send` | `revision`、`question`、可选 `sources`、可选 `time_zone`（IANA 时区标识，仅当宿主声明 `supports_time_zone` 时发送，省略时沿用宿主当前时区），以及可选单轮图片对象 `image`（`mime_type` 与≤320 KiB 原始字节的 Base64 `data`，经扩展至 512 KiB 的密文信封单轮送达；仅内存传给支持多模态的云端模型，不写入 `companion_memory`）。信封的 `request_id` 标识本轮 | 与读取相同。末轮含本次完整回答，最多 8192 UTF-8 字节；实际发起推理并收到提供商回执时另可附带 `usage` |
| `conversation.summary.update` | `revision` 和 `summary`（最多 4096 UTF-8 字节） | 与读取相同，返回更新后的 `summary` 和递增的 `revision` |
| `conversation.compress` | `revision` 与可选 `time_zone`（同 `conversation.send`） | 与读取相同，将全部近期问答合并进 `summary`、清空 `recent` 并递增 `revision`；实际收到提供商回执时另可附带 `usage` |
| `task.generation.stop` | `task_id`、`run_id` | 返回原 `run_id` 和 `status`，值为 `stop_requested` 或 `inactive` |
| `task.revise` | `task_id`、`expected_revision`、`instruction` | 更新后的任务摘要。整理要求为去除首尾空白的 1–4096 UTF-8 字节 |
| `task.reminder.list` | 可选 `cursor` | `items` 含 `task_id`、`instruction`、`due_at`，每页最多 10 项。末页 `next_cursor` 为 null |
| `task.reminder.set` | `task_id`、`expected_revision`、`due_at`，覆盖时附 `previous_id`，所见提醒已结束时另附 `previous_closed_at` | `reminder_id`、`due_at`、`closed_at`，创建时用信封请求编号作为新提醒编号 |
| `task.reminder.close` | `task_id`、`expected_revision`、`reminder_id` | 同一提醒与首次结束时间 |
| `task.save` | `task_id`、用户审阅的 `content`。请求信封的 `request_id` 必须使用所见 `draft_id` | 设备记忆回执，含 `memory_id`、`revision`、`committed_at`、`state` |
| `task.cancel` | `task_id`、`expected_revision` | 状态为 `cancelled` 的任务摘要 |
| `device.status` | 空对象 `{}` | 宿主硬件与运行状态快照（`sampled_at`、`battery`、`network`、`storage`、`memory`、`thermal`、`system`）；要求账号通道与 `device:read` 权限，仅读系统接口（不采集 Wi-Fi SSID/BSSID/MAC），即使宿主锁屏待命亦可返回；局域网配对入口返回 `UNKNOWN_OPERATION` |

创建同时要求读写权限，设备在单个事务中核对来源版本、登记和会话。重复来源返回 400，版本已变返回 409，来源不存在或任务编号属于其他归属返回 404。

持续对话限已解锁的同账号登记宿主。读取要求记忆读权限；发送还要求写权限及宿主的前台云端对话授权。问题最多 2048 UTF-8 字节。宿主对修订号做比较并预留，生成中返回 `CONVERSATION_BUSY`；不匹配返回 `CONFLICT`。近期已完成的编号配合同一问题可重读。失败后先读取宿主状态，重新生成由用户发起。旧客户端见到 `task.get.followup_enabled=false`。回执现另含当前压缩后的共同经历概述 `summary`（兼容旧宿主省略时默认为空串）、能力标记 `supports_references` 与 `supports_time_zone`（宿主声明 `supports_time_zone` 时，`conversation.send` 与 `conversation.compress` 可选传入用户所在 IANA 时区 `time_zone`，省略时回退至宿主当前时区）；宿主启用云端对话时另可附带 `provider_label`（去除首尾空白后非空且最多 128 UTF-8 字节，旧宿主或停用时省略）。`conversation.send` 与 `conversation.compress` 在实际完成云端请求且模型回传统计时可附带瞬时 `usage` 对象（含非负整数 `input_tokens`、`output_tokens`，及可选非负整数 `cached_input_tokens` 且不超过 `input_tokens`）；幂等重放、失败后重新读取、触发自动压缩但任一步未上报统计以及停用云端对话时均省略 `usage`（向后兼容旧版宿主与客户端）。通过 `conversation.summary.update` 可按 `revision` 在开启或停用云端对话时纠正或清空 `summary`（去除首尾空白后最多 4096 UTF-8 字节，要求记忆读写权限）；同一 `revision + 1` 与相同概述的重试保持幂等，并发写或生成中分别返回 `CONFLICT` 或 `CONVERSATION_BUSY`。通过 `conversation.compress` 可在宿主启用云端对话且 `recent` 非空时按 `revision` 触发按需压缩（要求记忆读写权限）：宿主先预留 `revision + 1`，再将当前 `summary` 与全部 `recent` 原话交由模型合并为新的 `summary`（最多 4096 UTF-8 字节，否则返回 `SUMMARY_TOO_LONG`）、清空 `recent` 并提交 `revision + 2`；未启用云端对话返回 `FOLLOWUP_DISABLED`，`recent` 为空返回 `NOTHING_TO_COMPRESS`，并发或版本不匹配分别返回 `CONVERSATION_BUSY` 或 `CONFLICT`。

变更另需写入权限及逐项任务归属。要求版本从 1 开始，仅当要求实际改变时递增。同一旧版本和相同新要求在刚提交后可重试；竞争修改或对已取消任务修改要求返回 409。取消检查用户所见版本，重复取消保留首次取消时间。取消后来源引用继续可读。旧设备返回的摘要若缺少要求版本，客户端只提供浏览。

详情的 `progress` 为 `pending`、`generating`、`source_changed`、`draft_ready`、`saved` 或 `cancelled`。Android 客户端在打开的详情报告 `generating` 时按间隔重读同一任务，直至设备返回下一状态或用户离开。客户端兼容旧设备省略进度字段。

设备可在 `generating` 时返回本次生成的 UUID 字段 `run_id`。每次重新生成都有独立编号。仅持有当前设备登记的已授权账号会话，且同时具备记忆读写权限时，才能请求停止。设备在写草稿时使用的同一把锁内核对任务、来源、草稿与生成编号。匹配时返回 `stop_requested` 并取消模型流。生成已结束、快照已变化或编号过期时返回 `inactive`。两种结果都允许用原生成编号重试。客户端重新读取详情以显示设备状态。已发生的提供商用量按提供商规则计费。旧设备省略编号时，客户端只显示进度。

有可用草稿时，`task.get` 的 `draft` 包含 `draft_id`（UUID）及 `content`（最多 4096 UTF-8 字节）。草稿行末的 `[1]` 或 `[1,2]` 引用本次返回的 `sources`，从 1 编号，按来源编号升序排列。支持审阅保存的设备另返回 `saved_memory_id`，首次确认保存前为 null。保存要求读写权限及当前账号归属。设备本机的任务审阅与账号客户端共用草稿保存回执，记忆的来源为首先确认写入的一端。设备将最终正文、任务与幂等回执绑定；同一草稿、相同正文在 24 小时内重试返回同一记录编号。竞争正文或过时草稿返回 409，回执到期返回 410。已删除的记忆不会因重试重新出现。无草稿时返回 null。客户端兼容旧设备省略该字段。修改整理要求、纠正或删除任一来源、取消任务均使旧草稿失效。

支持跨端复查的设备在详情中返回 `reminder` 对象，未设置时返回 null。旧设备省略该字段。时间为 Unix 毫秒。新设置的时间必须晚于设备当前时间；同一请求编号和时间可在交付或撤销后核对。任务要求、提醒编号或所见结束状态变化时拒绝过时的修改。提醒只可随当前账号的设备任务读取，变更另要求写权限。系统通知授权和安静时段保留在设备本地。

合成变更负载（置于 `task.revise` 请求的 `payload` 中）：

```json
{"task_id":"20000000-0000-4000-8000-000000000002","expected_revision":1,"instruction":"按房间分组"}
```

合成详情请求示例：

```json
{"protocol_version":1,"request_id":"10000000-0000-4000-8000-000000000001","operation":"task.get","payload":{"task_id":"20000000-0000-4000-8000-000000000002"}}
```


支持按整理要求搜索的设备在 `task.list` 结果中返回 `supports_search: true`。客户端先用无搜索词的请求读取此标记，旧设备省略时可继续分页。搜索时传入字符串 `query`（非空白、有效 UTF-8、最多 256 字节且无 NUL），后续页原样带回搜索词与游标。设备在当前账号登记范围内对当前整理要求执行字面子串匹配，ASCII 大小写等价，匹配后再按原顺序分页。支持编号检索时另带 `supports_task_id_search: true`。同一搜索词也会与完整任务编号匹配，编号中的 ASCII 字母不区分大小写。已取消任务仍可检索。空结果以空数组及空游标返回。中央服务只传递加密请求。

任务列表每一行可含 `summary_status`，取值为 `no_draft`（尚无已提交草稿）、`draft_ready`（草稿待审阅）、`saved`（草稿曾存为记忆）、`source_changed`（所选来源已更改或删除）或 `cancelled`。取消优先于来源变化。列表读取时若同版本任务和原草稿仍在生成，可另带布尔字段 `generating: true`。该字段与已提交草稿的状态独立，缺省时客户端只展示已提交状态。查看正文、最新生成进度和本次运行编号使用 `task.get`。旧设备省略此字段时仍可打开详情。

设备确认曾保存的目标记忆已删除时，列表项保留 `summary_status: "saved"`，并附加 `saved_memory_deleted: true`；`task.get` 的 `draft` 对象同时保留原 `saved_memory_id` 并附加同名标志。该标志只描述读取时的设备状态。旧设备可能省略它，客户端仍可凭原编号重新查询。删除草稿生成的记忆不会重新开放同一草稿的保存操作。

支持账号复查清单的设备在 `task.list` 结果中返回 `supports_reminder_list: true`。省略时客户端通过原有任务详情查看提醒。清单要求当前账号读取权限，设备按服务源及设备登记归属过滤，排除取消任务与结束提醒后再分页。排序使用到期毫秒及任务 UUID 升序。下一页传回上一页的 `next_cursor`，格式为到期毫秒、冒号、任务 UUID。刷新时从首页重新读取。请求不得指定账号或登记编号。

账号通道的 `task.source.search` 要求 `memory:read` 权限与已解锁宿主（局域网配对入口统一返回 `UNKNOWN_OPERATION`）。可选 `query` 为非空白、有效 UTF-8、最多 256 字节且无 NUL 的搜索词（缺省时返回全库按创建时间、编号降序排列的来源片段）；`offset` 范围为 `0` 至 `Int.MAX_VALUE - 50`，`limit` 范围为 `1` 至 `50`。设备在 SQLCipher 加密库中对全部记忆完成排序后再按偏移量分页：正文包含完整查询词的字面命中排在前面并标记 `related: false`；其余按中文词边界提取的非整词命中项数量及创建时间、记忆编号降序排列并标记 `related: true`。`excerpt` 仅截取引自命中位置附近的原文片段，创建任务前仍须通过 `memory.get` 核对所选版本的完整正文。
