# Norvel 中央账号服务

使用统一、可水平扩展的无状态 Rust 服务（`norvel-account`，基于 Tokio、axum、tokio-rustls、SQLx PostgreSQL 与 Redis，密码默认使用 Argon2id）托管账号、会话、设备目录及分布式 WebSocket 实时通道（`/v1/realtime/inbox`、`/v1/realtime/reply`）。PostgreSQL（`DATABASE_URL`）持久化账号与设备目录，Redis（`REDIS_URL`）承担多副本共享的密文信封转发、复查挑战、分布式限流与 `norvel:ws:wake` Pub/Sub 跨实例唤醒。提供 `norvel-account import-sqlite <path>` 子命令，可将旧版 Django（含 `pbkdf2_sha256` 校验并在登录时自动升级至 Argon2id）或早期 SQLite 数据库无损导入 PostgreSQL。客户端列表只返回当前账号登记的设备 ID 和显示名称，记忆正文仍始终保存在设备端并以端到端 HPKE 加密。

浏览器可直接打开该服务的 HTTPS 首页登录。Web 页面复用同一套认证、限流和设备归属检查。运行服务时保留仓库中的 `clients/web/account` 模板与脚本和 `clients/web/assets/web` 设计系统样式。

在仓库根目录或 `server/` 使用 `cargo build --release --package norvel-account` 构建。运行时必填环境变量包括：高熵 `NORVEL_ACCOUNT_SECRET`（或 `NORVEL_ACCOUNT_SECRET_FILE`）、逗号分隔的主机名 `NORVEL_ACCOUNT_HOSTS`、`DATABASE_URL`（PostgreSQL）与 `REDIS_URL`（Redis）；直连 TLS 模式（`NORVEL_TLS_MODE=direct`，默认）读取 `NORVEL_TLS_CERT` 与 `NORVEL_TLS_KEY`（默认 `/run/norvel/tls.crt` 和 `/run/norvel/tls.key`），反向代理/公网网关后部署可设 `NORVEL_TLS_MODE=proxy`、`NORVEL_TRUST_PROXY=true` 与 `NORVEL_LOG_FORMAT=json`。管理员运行 `norvel-account createaccount 用户名`（支持 `--password-stdin`）创建普通账号。此外内置 `/healthz`（存活）与 `/readyz`（校验 PostgreSQL + Redis 连通性）探针。

| 接口 | 用途 |
| --- | --- |
| GET /v1/account/session | 取得 CSRF 令牌及当前登录账号 |
| POST /v1/account/login | 提交 username、password，成功后轮换会话并返回新 CSRF 令牌 |
| POST /v1/account/devices | 登记本机 installation UUID 与 name，同账号重复登记更新原记录 |
| POST /v1/account/device-name | 当前设备会话设置本机显示名称，重新登记保留原名 |
| GET /v1/account/devices/<设备编号> | 查看该账号指定设备的编号、名称、在线状态和最近联系时间。其他账号的编号与不存在的编号均返回 404。 |
| GET /v1/account/devices | 返回登录账号的设备目录 |
| POST /v1/account/logout | 服务端撤销当前会话 |

POST 使用 JSON、同源 Origin、CSRF cookie 和 X-CSRFToken 请求头。会话 cookie 仅经 HTTPS 发送（本地测试禁用 TLS 时需显式配置）。测试命令为 `cargo test --manifest-path server/Cargo.toml --package norvel-account`。

在现有会话中再次成功登录时，旧会话立即失效。新会话需要重新登记才能代表设备发出回执。其他客户端的独立登录继续有效。输错密码会保留当前会话。

设备登入并登记后，服务器为本次设备会话分配独立的在线标记。设备账号页、从该页打开的本机工作区或其记忆、对话与备份页可见时，每 20 秒发送 `POST /v1/account/presence`。客户端刷新目录时读取每台设备的 `online`。退到系统桌面会停止在线续期并关闭记忆通信。新版 Android 回到前台时复核原 NAS 登录，再轮换前台密钥。设备主动退出会立即离线，异常停止或失联后最多 60 秒过期。替换设备会话后，旧会话的更新和退出都不会覆盖新会话。当前设备会话重复登记本机可保留待处理回执。被替换的设备会话再次登记会收到 409（DEVICE_SESSION_REQUIRED），Android 设备端会在下次续期或登记时返回登录页，保留用户名，要求再次输入密码。

### 选中设备的响应确认

Web 在设备详情点「请求设备确认」后等待当前 Android 设备会话回执。等待页每 4 秒刷新，收到回执或超时后停止刷新。旧版设备可以继续更新在线状态；缺少本次回执时页面在 45 秒后显示超时。

| 接口 | 行为 |
| --- | --- |
| POST /v1/account/devices/<设备编号>/confirm | 本账号对当前在线设备提交空 JSON 对象，返回详情及 confirmation。45 秒内的重复请求沿用同一次确认。已离线返回 409，其他账号或未知设备返回 404。 |
| POST /v1/account/presence | 设备续期时，若有待答复的请求，在响应里收到 confirmation_id。 |
| POST /v1/account/presence/confirm | 当前设备会话以 confirmation_id 回执。过期、重复及不匹配的编号不会更新确认时间。 |
| GET /v1/account/devices/<设备编号> | 用 can_request_confirmation 表示当前可否发起新请求。若本次设备会话收到过确认请求，额外返回 confirmation，其中含 state（pending、confirmed、expired）、requested_at、confirmed_at。 |

服务端只保存每台设备最近一次检查。退出或更换设备会话会清除本次检查。回执表示设备应用响应了这次请求。记忆访问仍遵循设备端授权。

## 在 Docker 上运行中央账号服务

此配置在 NAS 上以 Docker Compose 一键拉起 `postgres:17-alpine`、`redis:7-alpine` 与 `norvel-account`（公网多副本反代部署模板见 [compose.prod.yaml](compose.prod.yaml)）。`norvel-account` 二进制通过 `tokio-rustls`（或 `NORVEL_TLS_MODE=proxy`）为浏览器、原生 REST 客户端与 WebSocket 实时客户端提供服务。Docker 命名卷 `postgres-data` 保存 PostgreSQL 账号、会话和设备目录；Redis 仅作无持久化缓存。容器使用 UID/GID 65532、只读根文件系统和临时目录。

在仓库外创建私有配置目录，放入以下三个文件。此目录需要允许容器的 65532 用户读取；限制其他用户访问私钥和账号密钥。

| 文件 | 内容 |
| --- | --- |
| account-secret | 首次安装生成的高熵随机值，可用 `openssl rand -hex 48` 生成。重建容器时使用原文件。 |
| tls.crt | 客户端信任的服务证书链，须覆盖客户端实际使用的域名。 |
| tls.key | 对应的 PEM 私钥。 |

在仓库根目录配置服务并创建普通账号。示例使用 8443 端口，可通过 `NORVEL_ACCOUNT_PORT` 调整。设备和客户端使用同一 HTTPS 源，包含实际的对外端口。

```sh
export NORVEL_ACCOUNT_HOSTS=accounts.example.org
export NORVEL_ACCOUNT_CONFIG=/path/to/private/norvel-account
docker compose -f server/account/compose.yaml up -d --build
docker compose -f server/account/compose.yaml run --rm account createaccount owner
```

服务启动时自动执行内置 PostgreSQL SQL 迁移；如需迁移历史 SQLite 数据，可执行 `norvel-account import-sqlite /path/to/accounts.sqlite3`。会话滑动续期按 15 分钟节流写入，后台每 10 分钟清理过期会话，收到 `SIGTERM`/`SIGINT` 后先停止接新连接并优雅排空在途请求（默认等待 `NORVEL_SHUTDOWN_GRACE_SECS=15` 秒）。

### 同账号设备记忆授权

已登录客户端对所选在线设备发送 `POST /v1/account/devices/<设备编号>/memory-access`，请求体为 `{}`。同一次客户端登录和设备登记会话重复请求会得到相同的 `id`、`device_id` 和 `scopes`。三个作用域为 `memory:read`、`memory:write`、`memory:delete`。

设备通过自己的登录请求 `GET /v1/account/device/memory-access/<授权编号>` 核验这次授权。服务器检查设备归属、当前登记、在线有效期和发起端登录。授权编号只用于定位记录；退出客户端登录、替换设备登记或向另一台设备提交该编号，核验均返回 404。两个接口仅处理账号授权元数据。

设备当前登录以 `POST /v1/account/device/memory-key` 提交 `{"key":"…"}`，客户端按同样格式向 `POST /v1/account/memory-access/<授权编号>/key` 提交自己的公钥。字段采用无填充 Base64URL 编码的 32 字节 X25519 公钥。绑定成功的授权同时返回 `device_key` 和 `client_key`，已绑定的一方重复提交相同公钥可重试。更换设备登录会清除原设备公钥，同一授权内替换公钥返回 409。

### 记忆密文转发

客户端对 `/v1/account/memory-access/<授权编号>/exchange/<请求编号>` POST 二进制请求，随后 GET 同一路径取回二进制回执。等待时返回 202。设备 GET `/v1/account/device/memory-inbox` 取得编号，再对 `/v1/account/device/memory-access/<授权编号>/exchange/<请求编号>` GET 请求、POST 回执。每次取件都核对登录和当前设备。二进制 POST 使用 application/octet-stream 和账号 CSRF 头。

流式追问沿用同一交换。客户端请求时声明 `X-Norvel-Stream: 1`，宿主按序写入已加密的文本前缀，平板携带最近读到的序号取件。内存中只保留最新一帧，收到终态后立即用最终回执取代它。Rust 网关可通知宿主取件，也可按本轮交换通知平板读取新片段和最终回执。账号服务每次读取均核验原授权，正文密文由账号 HTTPS 接口转发。旧版本继续读取整份回执。[分段与终态契约](../../protocols/MEMORY_V1.md#追问的流式回执)

每台设备同时处理一个请求。页面显式结束授权后，新页面可以立即提交请求，无需等待设备再次轮询。其他仍有效的授权若有待处理请求，新请求返回 409。相同编号和内容可以安全重传，内容冲突返回 409。密文与登录限流均托管在分布式 Redis 中，TTL 为 90 秒；多副本部署时任一节点收到的请求与回复均可即时跨实例唤醒目标端。设备数据库里的变更仍按记忆协议的请求编号核对。

客户端 GET `/v1/account/memory-access/<授权编号>` 可核对自己当前登录绑定的设备与公钥。Android 客户端展示记忆期间会定期复核，访问失效时清除当前页。

Web 账号记忆页通过本服务提供的同源模块在浏览器内加密、解密。随源码附有固定版本的 HPKE 模块与许可证。更新模块时在 `clients/web/crypto-build` 执行 `npm ci && npm run build`。日常运行 Python 服务和构建容器直接使用仓库内的模块。网页失去可见性时清空本页密钥与正文，并尝试结束本登录的授权。另一个页面若仍占用该设备授权，会提示用户显式结束旧页访问。 [记忆协议](../../protocols/MEMORY_V1.md)

设备账号页通过 `GET /v1/account/device/registration` 核对当前登记。有效设备会话可取得服务端确认的用户名、该账号的设备登记编号和本机安装编号。匿名为 401，普通客户端会话或被替换的设备登记为 409。Android 在逐项确认本机整理任务的归属前复查这个接口。请求和响应均不包含任务正文。

### Android 恢复前台账号会话

两端在解锁后使用原 Cookie 向 `GET /v1/account/session` 核对账号。普通客户端调用 `POST /v1/account/foreground/retire-client-key`，使用 `key` 移除同一登录下绑定旧公钥的记忆授权。设备先用当前登录登记并续期，再从 `GET /v1/account/device/foreground-key` 读取已绑定的公钥，以 `previous` 和 `key` 向同一路径 POST。服务端在同一事务中更新本登记的公钥并废弃旧通道；已成功的同键重试保留新授权。其他登录无法轮换该设备的公钥。已有前台绑定端点继续支持旧版 Android。普通登录默认有效期为 365 天并随请求滑动续期（可通过 NORVEL_SESSION_COOKIE_AGE 调整），主动退出或会话被替换后立即失效。

## 自助注册与修改密码

`GET /v1/account/session` 会返回 `signup_enabled` 与 `invite_required` 两个能力标志，客户端据此决定是否展示注册入口及邀请码输入框。

| 环境变量 / 接口 | 默认值与说明 |
| --- | --- |
| `NORVEL_ALLOW_SIGNUP` | 默认开启（`true`）；设为 `false`/`0` 关闭公开自助注册。 |
| `NORVEL_INVITE_CODE` | 可选邀请码；配置后注册须携带匹配的 `invite_code`。 |
| `POST /v1/account/register` | 匿名提交 `{"username","password","invite_code":""}`；校验用户名（`3–32` 位字母/数字/._-）、12 位以上强密码及同 IP 限流（每 5 分钟 10 次），成功后建号并直接登录返回 `201`。 |
| `POST /v1/account/password` | 已登录用户提交 `{"current_password","new_password"}`；校验原密码、新密码强度与每用户限流，更新后保留当前设备/客户端会话并自动使其他已登录会话失效。 |
| `DELETE /v1/account` | 已登录用户提交 `{"password"}` 核验当前密码后永久注销账号并级联删除名下会话、设备、通知订阅与配额用量记录（需同源 + CSRF）。 |
| `DELETE /v1/account/devices/<设备编号>` | 删除名下指定设备登记记录（他人的或未知编号返回 `404`；需同源 + CSRF）。 |

## 托管 AI Gateway（M2）与 Prometheus 指标

服务支持零明文落盘的流式托管推理代理与配额计量（`user_quotas` / `ai_usage_events`）：仅当通过环境变量配置至少一个上游供应商 Key（`NORVEL_AI_GEMINI_API_KEY`、`NORVEL_AI_DEEPSEEK_API_KEY`、`NORVEL_AI_ANTHROPIC_API_KEY`、`NORVEL_AI_OPENAI_API_KEY`）时开启。支持可选 `NORVEL_AI_DEFAULT_MODEL`、`NORVEL_AI_FREE_DAILY_REQUESTS`（默认 `30`）与 `NORVEL_AI_FREE_MONTHLY_TOKENS`（默认 `150000`）。

| 接口 | 用途 |
| --- | --- |
| `GET /v1/ai/models` | 返回当前可用的托管模型列表、默认模型及账号当日/当月配额用量；`GET /v1/account/session` 同步返回 `ai_gateway_enabled` 标志。 |
| `GET /v1/ai/quota` | 返回账号当前套餐与实时已用次数/Token 数。 |
| `POST /v1/ai/chat/completions` | 已登录同源流式 SSE 对话接口（支持 OpenAI 兼容与 Anthropic 上游归一化），核验限流与配额（超限返回 `402 QUOTA_EXCEEDED`，限流转发 `429` + `Retry-After`），仅保存 token/次数元数据，严禁落盘提示词或回复正文。 |
| `GET /metrics` | Prometheus 文本格式运行时指标（WS 活跃连接、HTTP 计数、AI 请求结果与 token 汇总）；设置 `NORVEL_METRICS_TOKEN` 后须携带 `Authorization: Bearer <token>`。 |

## 零知识 E2EE 云同步库（M3）

服务端仅保存端侧派生的盐值、参数、口令校验密文及由 AES-256-GCM 加密的密文信封（`sync_vault_meta` / `sync_records`），严禁接收或存储恢复口令、密钥与任何人格/对话/情景/记忆明文。

| 接口 | 用途 |
| --- | --- |
| `GET /v1/sync/vault` | 查询当前账号同步库是否已初始化及 KDF 盐值、参数、校验块与最新版本号。 |
| `POST /v1/sync/vault/init` | 原子初始化当前账号同步库（`argon2id-v1` + 客户端 `key_check`）；重复初始化返回 `409 VAULT_ALREADY_INITIALIZED`。 |
| `GET /v1/sync/pull` | 按 `since_version` 与 `limit`（最大 `200`）增量拉取加密记录，返回 `latest_version`、`has_more` 与密文列表。 |
| `POST /v1/sync/push` | 批量上传加密记录或墓碑（单批最多 `100` 条、单条密文上限 `64 KiB`），按 `base_version` 执行乐观锁冲突检测并返回已应用版本与冲突记录；注销账号时级联清理。 |

## 局域网 NAS 与 Android 开发包

本项目的局域网私有部署示例使用 `https://accounts.example.com:8443`。Compose 配置位于部署用户的 `~/norvel-account/compose.yaml`，账号数据库位于命名卷 `norvel-account_account-data`。服务配置目录与签发密钥保存在宿主机；容器仅以只读方式挂载运行所需的证书和密钥。

管理员可在 NAS 终端为实际使用者创建普通账号，按提示输入密码。

```sh
docker exec -it norvel-account start-account createaccount 用户名
```

两个 Android 开发包可使用部署专用 CA。通过已验证的 SSH 连接从 NAS 复制公开的 `~/norvel-account/public/ca.crt`，比对 SHA-256 指纹，再在仓库根目录构建。初始化脚本仅配置 Debug，对指定账号主机验证证书链和主机名。常规构建继续使用平台信任链。

```sh
android/ai-device/gradlew -p android/ai-device \
  -I "$PWD/server/account/android-lan.gradle" \
  -PnorvelAccountOrigin=https://accounts.example.com:8443 \
  "-PnorvelAccountCa=$PWD/work/nas-account/lan-ca.crt" \
  :app:assembleDebug :client:assembleDebug
```

当前服务证书的有效期可用 `openssl s_client -connect accounts.example.com:8443 -CAfile work/nas-account/lan-ca.crt -verify_return_error </dev/null` 核对。续签服务证书时保持相同 CA；轮换 CA 后需重新构建分发相应开发包。

## 日常手机复查通知接口

以下路径相对于 `/v1/account/`，沿用 HTTPS。所有者在前台会话以原有 CSRF 防护调用 `POST devices/<id>/review-listeners`，提交手机生成的专用 bearer 的 SHA-256 十六进制摘要 `{"digest":"<64 hex>"}`。重复提交同一绑定可重试。只有设备所属账号能登记或调用 `POST devices/<id>/review-listeners/revoke`（空对象）撤销该设备的全部通知订阅。

| 调用方与操作 | 结果 |
| --- | --- |
| 手机凭独立 bearer 调用 `GET review-notice` | 返回当前设备登记会话的随机挑战。无授权为 403，宿主离线为 409。并发查询共享最多 36 秒的待处理挑战。 |
| 在线宿主调用原有 `POST presence` | 有查询时响应增加可选字段 `review_challenge`。宿主核对本机当前账号的未结束复查、锁屏和安静时段。 |
| 已登记宿主调用 `POST device/review-notice` | 提交 `{"challenge":"<uuid>","signal":""}` 或以匿名 UUID 表示有到期复查。挑战过期或重复确认为 409。 |
| 手机凭 bearer 调用 `GET review-notice/<challenge>` | 未确认时为 202，已确认为 200，响应只有 `signal`。确认在内存保留 8 秒。每次查询重新校验授权及在线登记。 |
| 手机凭 bearer 调用 `DELETE review-notice/self` | 仅注销自身订阅，成功为 200。授权已失效时为 403，可清除本地凭据。 |

## GMS 远程唤醒接口（FCM HTTP v1）

若运行环境通过环境变量 `NORVEL_FCM_SERVICE_ACCOUNT` 提供 Firebase 服务账号 JSON 路径（服务端直接使用 `rsa` 与 `pkcs8` crate 在进程内签发 RS256 OAuth2 凭证，并通过 `reqwest` + `rustls` 访问 Google OAuth2 / FCM HTTP v1 API，无需外部 `openssl` 子进程），GMS 宿主与同账号客户端可使用以下接口在宿主离线时触发一次高优先级纯数据唤醒：

| 接口 | 用途与边界 |
| --- | --- |
| `POST /v1/account/device/push-token` | 仅限当前有效宿主设备会话调用。提交 `{"provider":"fcm","token":"..."}` 登记或提交双空串清空推送令牌；新登录或退登自动清空。 |
| `GET /v1/account/devices/<设备编号>` | 离线且宿主已登记有效 FCM 令牌、且服务端已配置服务账号时返回 `"can_wake": true`。 |
| `POST /v1/account/devices/<设备编号>/wake` | 仅限同账号客户端调用，请求体为 `{}`。宿主已在线返回 200（`already_online`）；无令牌返回 409；服务端未配置返回 503；15 秒冷却期内返回 429（含 `retry_after_seconds`）；下发成功返回 202（`wake_sent`）。下发载荷仅含 `type="norvel_wake"`、`device_id`、`requested_at` 与 `android.priority="HIGH"`，不含任何记忆、对话或密钥。 |

服务支持多副本无状态水平扩展：在途复查挑战（36 秒 TTL）和确认信号（8 秒 TTL）存放在 Redis 中，PostgreSQL 中的通知表仅含设备外键和摘要，无任何任务或记忆明文。

前台宿主与客户端可选用 `/v1/realtime/inbox` 与 `/v1/realtime/reply` WebSocket 通道接收轻信号（单节点默认 `NORVEL_WS_MAX_CONNS=4096`、300 秒连接上限、严格拒绝携带 `Origin` 头的跨域握手，并通过 Redis Pub/Sub 广播唤醒路由）；网关不可用时两端仍自动回退至原有 HTTP 轮询与流式交换接口。
