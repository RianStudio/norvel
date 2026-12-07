# Norvel Central Account Service

A unified, horizontally scalable, stateless Rust service (`norvel-account`, built on Tokio, `axum`, `tokio-rustls`, SQLx PostgreSQL, and Redis, using Argon2id for passwords by default) hosts accounts, sessions, device directories, and distributed WebSocket real-time channels (`/v1/realtime/inbox`, `/v1/realtime/reply`). PostgreSQL (`DATABASE_URL`) persists accounts and device directories, while Redis (`REDIS_URL`) handles multi-replica shared ciphertext envelope forwarding, review challenges, distributed rate limiting, and `norvel:ws:wake` Pub/Sub cross-instance wakeups. The `norvel-account import-sqlite <path>` subcommand losslessly imports legacy Django (`pbkdf2_sha256`, automatically upgraded to Argon2id on login) or early SQLite databases into PostgreSQL. Client listings return only device IDs and display names registered to the current account; memory contents remain stored on-device and end-to-end encrypted with HPKE.

Browsers can sign in directly at the service's HTTPS homepage. Web pages reuse the same authentication, rate-limiting, and device-ownership checks. When running the service, retain `clients/web/account` templates/scripts and `clients/web/assets/web` design-system assets from the repository.

Build from the repository root or `server/` using `cargo build --release --package norvel-account`. Required runtime environment variables include: high-entropy `NORVEL_ACCOUNT_SECRET` (or `NORVEL_ACCOUNT_SECRET_FILE`), comma-separated hostnames `NORVEL_ACCOUNT_HOSTS`, `DATABASE_URL` (PostgreSQL), and `REDIS_URL` (Redis). Direct TLS mode (`NORVEL_TLS_MODE=direct`, default) reads `NORVEL_TLS_CERT` and `NORVEL_TLS_KEY` (defaulting to `/run/norvel/tls.crt` and `/run/norvel/tls.key`); behind a reverse proxy or public gateway, set `NORVEL_TLS_MODE=proxy`, `NORVEL_TRUST_PROXY=true`, and `NORVEL_LOG_FORMAT=json`. Administrators create standard accounts with `norvel-account createaccount <username>` (supports `--password-stdin`). Built-in `/healthz` (liveness) and `/readyz` (PostgreSQL + Redis connectivity) probes are also exposed.

| Endpoint | Purpose |
| --- | --- |
| `GET /v1/account/session` | Fetch CSRF token and currently signed-in account |
| `POST /v1/account/login` | Submit `username` and `password`; rotates session and returns a new CSRF token on success |
| `POST /v1/account/devices` | Register local installation UUID and `name`; re-registering under the same account updates the existing record |
| `POST /v1/account/device-name` | Set local display name for the current device session; re-registration preserves the name |
| `GET /v1/account/devices/<device_id>` | View ID, name, online status, and last contact time for a device in this account; other accounts' or unknown IDs return 404 |
| `GET /v1/account/devices` | Return the device directory for the signed-in account |
| `POST /v1/account/logout` | Revoke the current session server-side |

`POST` endpoints require JSON, same-origin `Origin`, CSRF cookie, and `X-CSRFToken` header. Session cookies are sent over HTTPS only (explicitly configured when disabling TLS for local testing). Run tests with `cargo test --manifest-path server/Cargo.toml --package norvel-account`.

Signing in again successfully within an existing session immediately invalidates the prior session. A new session must re-register before issuing receipts on behalf of a device. Independent logins on other clients remain valid. Entering a wrong password preserves the current session.

After a device signs in and registers, the server assigns an isolated online presence marker for that device session. While the device account page or its local workspace (memories, chat, or backups) is visible, it sends `POST /v1/account/presence` every 20 seconds. Clients read each device's `online` flag when refreshing the directory. Returning to the system launcher stops presence renewal and closes the memory channel. Modern Android builds re-verify the prior NAS login upon returning to the foreground before rotating foreground keys. Explicit device sign-out immediately marks it offline; abnormal termination or connection loss expires presence after at most 60 seconds. Replacing a device session prevents updates or sign-outs from the old session from overwriting the new one. Re-registering the local device under the current device session preserves pending receipts. A superseded device session receives 409 (`DEVICE_SESSION_REQUIRED`) on re-registration, prompting Android to return to the login screen with the username pre-filled and request the password again.

### Response Confirmation for Selected Devices

After clicking "Request Device Confirmation" on a device detail page in Web, the browser waits for a receipt from the current Android device session. The waiting page refreshes every 4 seconds and stops upon receiving a receipt or timing out. Older devices can continue renewing presence; if the confirmation receipt is absent, the page shows a timeout after 45 seconds.

| Endpoint | Behavior |
| --- | --- |
| `POST /v1/account/devices/<device_id>/confirm` | Submits `{}` for an online device in this account and returns details plus `confirmation`. Repeated requests within 45 seconds reuse the same confirmation. Offline devices return 409; other accounts or unknown devices return 404 |
| `POST /v1/account/presence` | During device renewal, includes `confirmation_id` in the response if a confirmation request is pending |
| `POST /v1/account/presence/confirm` | Current device session acknowledges with `confirmation_id`. Expired, duplicate, or mismatched IDs do not update the confirmation timestamp |
| `GET /v1/account/devices/<device_id>` | Indicates via `can_request_confirmation` whether a new request can be issued. If this device session received a confirmation request, returns `confirmation` with `state` (`pending`, `confirmed`, `expired`), `requested_at`, and `confirmed_at` |

The server retains only the most recent check per device. Signing out or replacing the device session clears the check. A receipt indicates that the device app responded to the check; memory access still obeys device-side authorization.

## Running the Central Account Service on Docker

This setup brings up `postgres:17-alpine`, `redis:7-alpine`, and `norvel-account` via Docker Compose on a NAS (see [compose.prod.yaml](compose.prod.yaml) for a multi-replica public reverse-proxy template). The `norvel-account` binary serves browser, native REST, and WebSocket real-time clients via `tokio-rustls` (or `NORVEL_TLS_MODE=proxy`). The named Docker volume `postgres-data` stores PostgreSQL accounts, sessions, and the device directory; Redis serves strictly as non-persistent cache. The container runs as UID/GID 65532 with a read-only root filesystem and tmpfs.

Create a private config directory outside the repository containing the three files below. Allow container user 65532 read access to this directory and restrict other users from reading the private key and account secret.

| File | Contents |
| --- | --- |
| `account-secret` | High-entropy random value generated at initial setup, e.g. `openssl rand -hex 48`. Reuse the same file when recreating the container |
| `tls.crt` | Server certificate chain trusted by clients, covering the domains clients actually connect to |
| `tls.key` | Corresponding PEM private key |

Configure the service and create a standard account from the repository root. The example uses port 8443, configurable via `NORVEL_ACCOUNT_PORT`. Both devices and clients use the same HTTPS origin including the external port.

```sh
export NORVEL_ACCOUNT_HOSTS=accounts.example.org
export NORVEL_ACCOUNT_CONFIG=/path/to/private/norvel-account
docker compose -f server/account/compose.yaml up -d --build
docker compose -f server/account/compose.yaml run --rm account createaccount owner
```

Built-in PostgreSQL SQL migrations run automatically at startup; to migrate legacy SQLite data, run `norvel-account import-sqlite /path/to/accounts.sqlite3`. Sliding session extension writes are throttled to 15-minute intervals, a background job purges expired sessions every 10 minutes, and on `SIGTERM`/`SIGINT` the server stops accepting new connections and drains in-flight requests gracefully (default wait `NORVEL_SHUTDOWN_GRACE_SECS=15` seconds).

### Same-Account Device Memory Access

A signed-in client sends `POST /v1/account/devices/<device_id>/memory-access` with body `{}` for a selected online device. Repeated requests within the same client login and device registration session return the same `id`, `device_id`, and `scopes`. The three scopes are `memory:read`, `memory:write`, and `memory:delete`.

The device verifies this authorization using its own login via `GET /v1/account/device/memory-access/<access_id>`. The server validates device ownership, active registration, online validity, and the initiating client login. `access_id` serves solely as a record lookup key; signing out of the client, replacing the device registration, or querying that ID from another device returns 404. Both endpoints handle account authorization metadata only.

The device submits `{"key":"..."}` using its current login to `POST /v1/account/device/memory-key`, and the client submits its public key in the same format to `POST /v1/account/memory-access/<access_id>/key`. Fields use unpadded Base64URL encoding of 32-byte X25519 public keys. Bound authorizations return both `device_key` and `client_key`; re-submitting the identical public key is idempotent for retries. Replacing the device login clears the prior device key, while attempting to replace a key within the same authorization returns 409.

### Memory Ciphertext Forwarding

The client POSTs a binary request to `/v1/account/memory-access/<access_id>/exchange/<request_id>` and then GETs the same path to retrieve the binary receipt, receiving 202 while waiting. The device GETs `/v1/account/device/memory-inbox` to obtain IDs, then GETs the request and POSTs the receipt at `/v1/account/device/memory-access/<access_id>/exchange/<request_id>`. Every fetch verifies login and active device status. Binary POSTs use `application/octet-stream` and the account CSRF header.

Streaming follow-ups reuse the same exchange path. The client sets `X-Norvel-Stream: 1`, the host writes encrypted text prefixes in sequence, and the tablet passes its latest verified sequence number when fetching. Only the latest frame is buffered in memory, and it is immediately replaced by the final receipt upon completion. The Rust gateway can notify the host to pick up envelopes and notify the tablet to read new chunks or final receipts for that exchange round. The account service re-verifies the original authorization on every read, forwarding payload ciphertext over account HTTPS endpoints. Older versions continue reading the single full receipt. [Streaming & Terminal Contract](../../protocols/MEMORY_V1.md#streaming-receipts-for-follow-ups)

Each device processes one request at a time. Once a page explicitly releases its authorization, a new page can submit requests immediately without waiting for another device poll. If another still-valid authorization has a pending request, new requests return 409. Identical request IDs and payloads retry safely; payload conflicts return 409. Ciphertext exchanges and login rate limits live in distributed Redis with a 90-second TTL; in multi-replica deployments, requests or replies received by any node wake the target endpoint across instances in real time. Device database mutations remain deduplicated by memory protocol request IDs.

Clients can `GET /v1/account/memory-access/<access_id>` to verify the device and public key bound to their current login. Android clients re-verify periodically while displaying memories and clear the view if access becomes invalid.

The Web account memory page encrypts and decrypts locally in the browser using a same-origin module served by this service, bundling pinned HPKE dependencies and licenses in source. To rebuild the module, run `npm ci && npm run build` in `clients/web/crypto-build`. Normal service runs and container builds use the prebuilt bundle in the repository. When the web page loses visibility, it clears its in-memory keys and content and attempts to release its login's authorization. If another page still holds access to that device, the user is prompted to explicitly close the old page's access. [Memory Protocol](../../protocols/MEMORY_V1.md)

The device account page checks active registration via `GET /v1/account/device/registration`. A valid device session obtains the server-confirmed username, the account's device registration ID, and the local installation ID. Anonymous callers receive 401; standard client sessions or superseded device registrations receive 409. Android re-verifies this endpoint before individually confirming ownership of local curation tasks. Neither requests nor responses contain task contents.

### Restoring Foreground Account Sessions on Android

After unlock, both ends verify the account using their existing cookie via `GET /v1/account/session`. Standard clients call `POST /v1/account/foreground/retire-client-key` with `key` to remove memory authorizations bound to the old public key under that login. The device registers and renews with its current login first, reads its bound public key from `GET /v1/account/device/foreground-key`, and POSTs `previous` and `key` to the same path. The server atomically updates the registration's public key and retires old channels in one transaction; retrying with the same new key preserves the new authorization. Other logins cannot rotate that device's public key. Legacy foreground-binding endpoints remain supported for older Android builds. Standard logins default to a 365-day sliding lifetime (configurable via `NORVEL_SESSION_COOKIE_AGE`) and invalidate immediately upon explicit sign-out or session replacement.

## Self-Service Registration and Password Changes

`GET /v1/account/session` returns two capability flags—`signup_enabled` and `invite_required`—controlling whether clients display the registration flow and invite-code field.

| Env Var / Endpoint | Default & Behavior |
| --- | --- |
| `NORVEL_ALLOW_SIGNUP` | Enabled by default (`true`); set to `false`/`0` to disable public self-service sign-up |
| `NORVEL_INVITE_CODE` | Optional invite code; when configured, registration must supply a matching `invite_code` |
| `POST /v1/account/register` | Anonymous submission of `{"username","password","invite_code":""}`; validates username (`3-32` chars `[A-Za-z0-9._-]`), >=12-char strong password, and per-IP rate limit (10 per 5 minutes), creating the account and signing in with `201` |
| `POST /v1/account/password` | Signed-in user submits `{"current_password","new_password"}`; verifies current password, password strength, and per-user rate limit, keeps the current device/client session, and invalidates all other active sessions |
| `DELETE /v1/account` | Signed-in user submits `{"password"}` to verify current password and permanently delete the account, cascading across sessions, devices, notification subscriptions, and quota usage records (requires same-origin + CSRF) |
| `DELETE /v1/account/devices/<device_id>` | Removes the specified device registration owned by this account (others' or unknown IDs return `404`; requires same-origin + CSRF) |

## Managed AI Gateway (M2) and Prometheus Metrics

The service supports a zero-plaintext-persistence streaming managed inference proxy and quota metering (`user_quotas` / `ai_usage_events`), enabled whenever at least one upstream provider key is configured (`NORVEL_AI_GEMINI_API_KEY`, `NORVEL_AI_DEEPSEEK_API_KEY`, `NORVEL_AI_ANTHROPIC_API_KEY`, `NORVEL_AI_OPENAI_API_KEY`). Optional settings include `NORVEL_AI_DEFAULT_MODEL`, `NORVEL_AI_FREE_DAILY_REQUESTS` (default `30`), and `NORVEL_AI_FREE_MONTHLY_TOKENS` (default `150000`).

| Endpoint | Purpose |
| --- | --- |
| `GET /v1/ai/models` | Returns available managed models, default model, and the account's daily/monthly quota usage; `GET /v1/account/session` also returns `ai_gateway_enabled` |
| `GET /v1/ai/quota` | Returns the account's current plan and live request/token usage |
| `POST /v1/ai/chat/completions` | Signed-in same-origin streaming SSE chat endpoint (normalizing OpenAI-compatible and Anthropic upstreams), enforcing rate limits and quotas (exceeding quota returns `402 QUOTA_EXCEEDED`; upstream throttling forwards `429` + `Retry-After`), persisting only token/request count metadata and strictly prohibiting persisting prompts or reply text |
| `GET /metrics` | Prometheus text-format runtime metrics (active WS connections, HTTP counts, AI request outcomes, and token totals); requires `Authorization: Bearer <token>` when `NORVEL_METRICS_TOKEN` is set |

## Zero-Knowledge E2EE Cloud Sync Vault (M3)

The server stores only client-derived salt, KDF parameters, passphrase check ciphertext, and AES-256-GCM ciphertext envelopes (`sync_vault_meta` / `sync_records`), strictly never receiving or storing recovery passphrases, encryption keys, or any persona, dialogue, episode, or memory plaintext.

| Endpoint | Purpose |
| --- | --- |
| `GET /v1/sync/vault` | Queries whether the current account's sync vault is initialized along with KDF salt, parameters, key check block, and latest version |
| `POST /v1/sync/vault/init` | Atomically initializes the current account's sync vault (`argon2id-v1` + client `key_check`); duplicate initialization returns `409 VAULT_ALREADY_INITIALIZED` |
| `GET /v1/sync/pull` | Incrementally pulls encrypted records by `since_version` and `limit` (max `200`), returning `latest_version`, `has_more`, and ciphertext records |
| `POST /v1/sync/push` | Batch-uploads encrypted records or tombstones (max `100` per batch, max `64 KiB` ciphertext per record), enforces optimistic-lock conflict detection via `base_version`, returns applied version and conflicts, and cascades on account deletion |

## LAN NAS and Android Debug Packages

The project's private LAN deployment example uses `https://accounts.example.com:8443`. Compose configuration lives in the deploy user's `~/norvel-account/compose.yaml`, and the account database lives in named volume `norvel-account_account-data`. The service config directory and signing keys remain on the host; the container mounts required certificates and keys read-only.

Administrators create standard user accounts in the NAS terminal, entering the password when prompted:

```sh
docker exec -it norvel-account start-account createaccount <username>
```

Both Android debug builds can trust a deployment-specific CA. Copy the public `~/norvel-account/public/ca.crt` from the NAS over a verified SSH connection, compare its SHA-256 fingerprint, and build from the repository root. The init script configures Debug builds only to validate the certificate chain and hostname against the specified account host; regular builds continue using the platform trust store.

```sh
android/ai-device/gradlew -p android/ai-device \
  -I "$PWD/server/account/android-lan.gradle" \
  -PnorvelAccountOrigin=https://accounts.example.com:8443 \
  "-PnorvelAccountCa=$PWD/work/nas-account/lan-ca.crt" \
  :app:assembleDebug :client:assembleDebug
```

Verify the active server certificate's validity using `openssl s_client -connect accounts.example.com:8443 -CAfile work/nas-account/lan-ca.crt -verify_return_error </dev/null`. Keep the same CA when renewing the server certificate; rotating the CA requires rebuilding and redistributing the corresponding debug packages.

## Daily Phone Review Notification Endpoints

Paths below are relative to `/v1/account/` over HTTPS. In a foreground session with standard CSRF protection, the owner calls `POST devices/<id>/review-listeners` with the SHA-256 hex digest of a phone-generated dedicated bearer token: `{"digest":"<64 hex>"}`. Re-submitting the same binding is idempotent. Only the owning account can register listeners or call `POST devices/<id>/review-listeners/revoke` (`{}`) to revoke all notification subscriptions for that device.

| Caller & Action | Outcome |
| --- | --- |
| Phone calls `GET review-notice` with dedicated bearer | Returns a random challenge for the device's current registration session. Unauthorized returns 403; offline host returns 409. Concurrent polls share a pending challenge for up to 36 seconds |
| Online host calls existing `POST presence` | Adds optional `review_challenge` when a poll is waiting. The host checks unfinished reviews for the current account, lock screen state, and quiet hours locally |
| Registered host calls `POST device/review-notice` | Submits `{"challenge":"<uuid>","signal":""}` or an anonymous UUID indicating due reviews. Expired challenges or duplicate confirmations return 409 |
| Phone calls `GET review-notice/<challenge>` with bearer | Returns 202 while unconfirmed, or 200 with only `signal` once confirmed. Confirmation stays in memory for 8 seconds. Every poll re-verifies authorization and online registration |
| Phone calls `DELETE review-notice/self` with bearer | Unregisters only its own subscription, returning 200 on success. Expired authorization returns 403, allowing local credential cleanup |

## GMS Remote Wakeup Endpoints (FCM HTTP v1)

When the runtime environment provides a Firebase service account JSON path via `NORVEL_FCM_SERVICE_ACCOUNT` (the server uses `rsa` and `pkcs8` crates in-process to sign RS256 OAuth2 assertions and calls Google OAuth2 / FCM HTTP v1 APIs via `reqwest` + `rustls`, with no external `openssl` subprocess), GMS hosts and same-account clients can trigger a high-priority data-only wakeup when the host is offline:

| Endpoint | Purpose & Boundary |
| --- | --- |
| `POST /v1/account/device/push-token` | Restricted to the current valid host device session. Submits `{"provider":"fcm","token":"..."}` to register or empty strings to clear; cleared automatically on new login or logout |
| `GET /v1/account/devices/<device_id>` | Returns `"can_wake": true` when the host is offline, has a valid FCM token registered, and the server has a service account configured |
| `POST /v1/account/devices/<device_id>/wake` | Restricted to same-account clients with `{}`. Returns 200 (`already_online`) if online; 409 if no token; 503 if unconfigured; 429 (`retry_after_seconds`) within the 15-second cooldown; 202 (`wake_sent`) on dispatch. Payload carries only `type="norvel_wake"`, `device_id`, `requested_at`, and `android.priority="HIGH"`, with zero memories, conversations, or keys |

The service supports stateless horizontal scaling across replicas: in-flight review challenges (36-second TTL) and confirmation signals (8-second TTL) reside in Redis, while PostgreSQL notification tables store only device foreign keys and digests, with zero task or memory plaintext.

Foreground hosts and clients may optionally use the `/v1/realtime/inbox` and `/v1/realtime/reply` WebSocket channels for lightweight wakeup signals (per-node defaults `NORVEL_WS_MAX_CONNS=4096`, 300-second connection cap, strictly rejecting cross-origin handshakes carrying an `Origin` header, and broadcasting wakeup routes over Redis Pub/Sub); when the gateway is unavailable, both ends automatically fall back to HTTP polling and streaming exchange endpoints.
