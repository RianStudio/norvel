# P0-03 配对协议 v1

适用于 Android 开发版在受控证书下提供的同源 HTTPS 页面，以及 Android、macOS、iOS、Linux 和 Windows 客户端。设备所有者在 Android 上开启窗口、批准、拒绝或撤销。客户端通过下列三个版本化 HTTP/1.1 路径与设备交互。所有 API 请求使用 `POST`、精确的 `Host` 和同源 `Origin`，请求体为空。设备每条连接只处理一次请求，禁止缓存响应，不启用跨域访问。
原生客户端明确核对设备的叶证书指纹，复用相同的请求和响应格式。 [Android 客户端](../clients/android/README.md) · [macOS 客户端](../clients/macos/README.md) · [iOS 客户端](../clients/ios/README.md) · [Linux 客户端](../clients/linux/README.md) · [Windows 客户端](../clients/windows/README.md)

| 路径 | `Authorization` | 成功响应 |
| --- | --- | --- |
| `/api/v1/pairing/request` | `Pairing <配对码>` | `201`，包含 `device_id`、`client_id`、六位 `verification` 和 `claim` |
| `/api/v1/pairing/claim` | `Claim <领取凭据>` | `202` 表示 `state: pending`，批准后首次领取返回 `200`、`token` 和 `scopes` |
| `/api/v1/device/status` | `Bearer <会话凭据>` | `200`，包含 `device_id`、会话对应的 `client_id` 和 `state: ready` |

三种凭据各是独立的 32 字节随机值，以 43 字符无填充 Base64URL 表示。`verification` 只用于所有者对照，不能用作凭据。浏览器必须等待 Android 批准，同一凭据只能成功领取一次。网页每两秒查询配对结果，设备最多接受每分钟 60 个 API 请求。窗口期 120 秒，会话空闲 15 分钟或累计存续 1 小时到期。网页刷新、关闭或丢失领取响应后需重新配对。旧授权仍存在时须在 Android 撤销。设备主页暂停或将操作焦点交给另一 Activity 时会停止服务，所有会话失效。手动停服或重启也会使所有会话失效。

以下为合成响应示例。领取凭据和 bearer 已省略。

```json
{"protocol_version":1,"ok":true,"result":{"state":"pending"}}
```

```json
{"protocol_version":1,"ok":true,"result":{"device_id":"00000000-0000-4000-8000-000000000001","client_id":"00000000-0000-4000-8000-000000000002","state":"ready"}}
```

```json
{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}
```

| HTTP | 错误 | 典型场景 |
| --- | --- | --- |
| `400` | `INVALID_REQUEST` | 请求行、协议或请求体无效 |
| `401` | `UNAUTHENTICATED`, `SESSION_EXPIRED` | 凭据缺失、错误或会话到期 |
| `403` | `FORBIDDEN`, `REVOKED` | 来源、作用域或已撤销的授权 |
| `404` | `NOT_FOUND` | 路径未知，包括未发布的版本 |
| `405` | `METHOD_NOT_ALLOWED` | 方法与接口约定不符 |
| `410` | `PAIRING_EXPIRED` | 配对窗口失效、被取消或凭据已使用 |
| `429` | `RATE_LIMITED` | 请求超过速率限制 |
| `503` | `SERVICE_STOPPED` | 在服务关闭期间到达的请求也可能直接断开 |

设备根据已验证的会话确认 `client_id`。所有者可批准 `device:read`，或同时授予 `memory:read`、`memory:write` 和 `memory:delete`。领取响应会列出实际授予的作用域。记忆请求见 [记忆协议](MEMORY_V1.md)。
