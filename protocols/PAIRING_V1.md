# P0-03 Pairing Protocol v1

Applies to same-origin HTTPS pages served by the Android development build under a controlled certificate, as well as Android, macOS, iOS, Linux, and Windows clients. The device owner opens the pairing window, approves, rejects, or revokes access on Android. Clients interact with the device via the three versioned HTTP/1.1 paths below. All API requests use `POST`, an exact `Host`, a same-origin `Origin`, and an empty body. The device handles one request per connection, disables response caching, and disallows CORS.
Native clients explicitly verify the device's leaf certificate fingerprint and reuse the same request and response formats. [Android Client](../clients/android/README.md) · [macOS Client](../clients/macos/README.md) · [iOS Client](../clients/ios/README.md) · [Linux Client](../clients/linux/README.md) · [Windows Client](../clients/windows/README.md)

| Path | `Authorization` | Success Response |
| --- | --- | --- |
| `/api/v1/pairing/request` | `Pairing <pairing_code>` | `201`, containing `device_id`, `client_id`, 6-digit `verification`, and `claim` |
| `/api/v1/pairing/claim` | `Claim <claim_secret>` | `202` with `state: pending`; first claim after approval returns `200`, `token`, and `scopes` |
| `/api/v1/device/status` | `Bearer <session_token>` | `200`, containing `device_id`, session `client_id`, and `state: ready` |

Each of the three secrets is an independent 32-byte random value encoded as 43-character unpadded Base64URL. `verification` is solely for owner visual comparison and cannot be used as a credential. The browser must wait for Android approval, and a claim secret can succeed only once. The web page polls pairing status every 2 seconds, while the device accepts at most 60 API requests per minute. The pairing window lasts 120 seconds, and sessions expire after 15 minutes idle or 1 hour total lifetime. Refreshing, closing the page, or losing the claim response requires re-pairing. Previously granted authorizations must be revoked on Android. Pausing the device home page or transferring focus to another Activity stops the service and invalidates all sessions; manual stop or reboot also invalidates all sessions.

Synthetic response examples below (claim secret and bearer token omitted):

```json
{"protocol_version":1,"ok":true,"result":{"state":"pending"}}
```

```json
{"protocol_version":1,"ok":true,"result":{"device_id":"00000000-0000-4000-8000-000000000001","client_id":"00000000-0000-4000-8000-000000000002","state":"ready"}}
```

```json
{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}
```

| HTTP | Error | Typical Cause |
| --- | --- | --- |
| `400` | `INVALID_REQUEST` | Invalid request line, protocol, or body |
| `401` | `UNAUTHENTICATED`, `SESSION_EXPIRED` | Missing/wrong credential or expired session |
| `403` | `FORBIDDEN`, `REVOKED` | Invalid origin/scope or revoked authorization |
| `404` | `NOT_FOUND` | Unknown path, including unpublished versions |
| `405` | `METHOD_NOT_ALLOWED` | HTTP method does not match endpoint contract |
| `410` | `PAIRING_EXPIRED` | Pairing window expired/cancelled or claim already used |
| `429` | `RATE_LIMITED` | Request exceeded rate limit |
| `503` | `SERVICE_STOPPED` | Requests arriving during shutdown may also disconnect directly |

The device determines `client_id` from the authenticated session. The owner may approve `device:read`, or additionally grant `memory:read`, `memory:write`, and `memory:delete`. The claim response lists the actual granted scopes. See the [Memory Protocol](MEMORY_V1.md) for memory requests.
