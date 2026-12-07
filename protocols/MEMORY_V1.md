# Phase 0 Memory Protocol v1

After [pairing](PAIRING_V1.md), the development build accepts `POST /api/v1/memory`. Requests must send a same-origin `Origin`, `Authorization: Bearer ...`, and `Content-Type: application/json`. The UTF-8 request body must have an explicit `Content-Length` capped at 16 KiB. Responses are non-cacheable, and the device determines client ID and permissions from the session.

## Requests and Responses

Requests contain four fields: `protocol_version`, `request_id`, `operation`, and `payload`. The version is integer `1`, and the ID is a canonical lowercase UUID. Each operation validates all fields and types; duplicate fields, extra fields, and unknown operations return errors. Responses contain `protocol_version`, `ok`, and either `result` or `error.code`. A valid, parsed `request_id` is echoed in the response.

Success responses must echo the current request ID. When an error response carries `request_id`, the client verifies its type and value before handling the error code. If the field is `null`, has the wrong type, or belongs to a different request, the current operation's outcome remains pending confirmation. Errors returned before the device parses the request ID—such as a revoked session—may omit that field.

| Operation | Scope | `payload` | Success Result |
| --- | --- | --- | --- |
| `memory.prepare` | Target operation's scope | `operation` set to `memory.create` or `memory.delete` | `mutation_request_id`, `expires_at` |
| `memory.create` | `memory:write` | `content` string | `memory_id`, `revision`, `committed_at`, `state: present` |
| `memory.get` | `memory:read` | `memory_id` | Single record |
| `memory.list` | `memory:read` | Optional `limit` and `cursor` | `items`, `next_cursor` (`null` on last page) |
| `memory.delete` | `memory:delete` | `memory_id` | `memory_id`, `revision`, `committed_at`, `state: deleted` |

Query and prepare operations use a client-generated request ID. Create and delete operations use the `mutation_request_id` returned by the device from `memory.prepare` as their `request_id`. Trimmed `content` must be non-empty and at most 4096 UTF-8 bytes. Records contain `memory_id`, `content`, `source_kind`, `source_id`, `created_at`, `updated_at`, and `revision`. Timestamps are device UTC milliseconds. Records saved locally on the device have `source_kind` `device`; those saved via this API have `client`. Lists are ordered by creation time and ID descending, defaulting to 20 items (allowed range 1 to 50). Pass the device-returned cursor verbatim for the next page.

## Retries and Deletion

1. Only sessions holding the corresponding write or delete permission may prepare mutations. Device-issued IDs are bound to the client identity and operation and remain valid for 24 hours.
2. If a receipt is lost, retry within the same session using the same ID and identical payload. If already committed, the device returns the original ID, revision, and commit timestamp without duplicating work. Changing the payload or operation returns a conflict.
3. After deletion, old creation receipts return `state: deleted` along with creation metadata, and old deletion receipts return the original deletion result. Deleted content cannot be read via receipts.
4. Expired, unissued, or prior-pairing IDs cannot execute. After re-pairing, receipt expiration, or ambiguous outcomes, query the device to check status before initiating a new mutation.

The device owner may amend memories locally on Android. After amendment, `memory.get` and `memory.list` return the same record ID, original source, and creation time alongside the updated content, update time, and revision. Existing creation receipts continue to reflect the creation-time revision, while queries return the current revision.

## Errors

Assuming the current mutation ID is `10000000-0000-4000-8000-000000000001`, the device may return the following conflict receipt with HTTP 409. If the ID in the receipt differs, retain the original mutation for user verification.

```json
{"protocol_version":1,"ok":false,"request_id":"10000000-0000-4000-8000-000000000001","error":{"code":"CONFLICT"}}
```

| HTTP | Error Codes |
| --- | --- |
| `400` | `INVALID_REQUEST`, `UNSUPPORTED_VERSION`, `UNKNOWN_OPERATION` |
| `401` | `UNAUTHENTICATED`, `SESSION_EXPIRED` |
| `403` | `FORBIDDEN`, `REVOKED` |
| `404` | `NOT_FOUND` |
| `409` | `CONFLICT` |
| `410` | `REQUEST_EXPIRED` |
| `413` | `PAYLOAD_TOO_LARGE` |
| `415` | `UNSUPPORTED_MEDIA_TYPE` |
| `423` | `DEVICE_LOCKED` |
| `429` | `RATE_LIMITED`, `RECEIPT_LIMIT` |
| `503` | `KEY_UNAVAILABLE`, `STORAGE_UNAVAILABLE`, `SERVICE_STOPPED` |

Connection drops may prevent receiving a response. Clients should display unacknowledged mutations as pending confirmation. Use [synthetic request examples](examples/memory-v1.json) to reproduce the flow, replacing the sample device-issued IDs and record IDs with actual values returned for the current run.

## Android Same-Account Ciphertext Encapsulation

Both parties verify the same account and selected device via the central account service and fetch each other's 32-byte X25519 public keys by login and access ID. The device re-verifies the active authorization for every operation. Within that device session, the access ID acts as the memory protocol's `client_id`, scoping mutation receipts to that authorization.

Encryption uses RFC 9180 Auth mode with DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, and AES-128-GCM. Each message is encapsulated individually in binary format: a 32-byte encapsulated key followed by the HPKE ciphertext, with empty AAD. HPKE `info` is the UTF-8 string `norvel-account-memory-v1/<device_id>/<access_id>/<exchange_id>/<direction>`, using lowercase hyphenated UUIDs and direction `request` or `response`. Request plaintext is the raw memory protocol JSON; response plaintext is a 2-byte big-endian HTTP status code followed by the raw protocol response JSON. The client verifies both the request ID and the device receipt. [Account API](../server/account/README.md) · [RFC 9180](https://www.rfc-editor.org/rfc/rfc9180.html)

#### Streaming Receipts for Follow-Ups

After the user taps send on the Android client, it sets `X-Norvel-Stream: 1` on `conversation.send`. Services supporting chunked delivery echo the same header when the device GETs the request envelope. Without this header, only the complete final receipt is returned.

The host publishes the first segment immediately. When text containing sentence-ending punctuation (period, question mark, or exclamation mark in CJK or English) is first received, an early frame may be published so the opening sentence is readable promptly. Subsequent frames with new text are spaced at least 250 ms apart. Authorization and host state are checked before each publication. Each frame is the full UTF-8 text prefix so far, up to 8192 bytes, individually encapsulated with HPKE Auth mode using the bound public keys and `info` direction `progress/<sequence>`. Sequence numbers increment contiguously from 1 up to 256. The host POSTs ciphertext to the `/progress` subpath of the device exchange URL with the sequence number in `X-Norvel-Sequence`. Retransmitting identical sequence + identical ciphertext is allowed; conflicts or skipped sequence numbers are rejected.

The tablet GETs the exchange URL, passing the latest verified sequence number in `X-Norvel-Sequence` (initially 0). It receives 202 while waiting, or 200 with the latest sequence number and prefix ciphertext when updated. The service buffers only the latest prefix, so intermediate frames may be skipped. The client verifies the HPKE context, sequence number, and prefix continuity before updating on-screen text. The final receipt takes precedence, uses the `response` context, and carries no sequence number. A success receipt must contain a matching request ID and the complete reply covering the already-displayed prefix. Model truncation, disconnection, timeout, or receipt verification failure must never show completion; regeneration requires explicit user confirmation.

The tablet may also declare `X-Norvel-Reply-Wake: 1` alongside a streaming request, subscribing only if the 202 response also returns `1` for that header. Synthetic example for handshake and fetch (IDs match the same exchange round):

```http
GET /v1/realtime/reply HTTP/1.1
Upgrade: websocket
Connection: Upgrade
X-Norvel-Access: 10000000-0000-4000-8000-000000000001
X-Norvel-Exchange: 10000000-0000-4000-8000-000000000002
```

Standard WebSocket headers and the same-origin login cookie are supplied by the WebSocket library. Valid notifications carry text `reply`. On each notification, the client GETs the exchange URL with the latest verified sequence; coalesced signals in the same round are allowed. Completion status is still determined solely by the authenticated ciphertext terminal receipt matching the request ID. Poll periodically if notifications are missed, and fall back to polling if the notification channel disconnects; continuing to read the exchange URL never restarts generation. [Gateway Integration Notes](../server/account/README.md)

Within a single browser login, only one active page identity is kept per device. The original client releases its authorization via `POST /v1/account/memory-access/<access_id>/release` with same-origin CSRF and an empty JSON object; subsequent checks for the old ID on the device return 404. Reopening generates a new access ID and endpoint public key. If a page encounters an active legacy identity still in use, the user must explicitly choose to terminate the old authorization.

### Account Client Note Search

When calling `memory.list` over the account ciphertext channel, devices supporting content search include `supports_search: true` in the result; devices supporting candidate retrieval for curation task sources also include `supports_source_search: true`. Clients may pass a `query` string in `payload` alongside `limit` and `cursor`. Search queries may be at most 256 UTF-8 bytes, must contain non-whitespace characters, and must not contain NUL. The device trims leading/trailing whitespace and performs literal substring matching against content (ASCII case-insensitive; `%` and `_` matched literally). Filtering occurs before standard ordering and pagination, using the same record schema and read authorization as standard listing.

Preserve `query` when paging forward, and restart from the first page when changing or clearing the query. Clients send `query` only when the device advertises this capability; when the device also advertises `supports_source_search: true`, "Create Curation Task from Notes" prefers `task.source.search` for relevant candidate retrieval and automatically falls back to `memory.list` for older devices that omit the flag or return `UNKNOWN_OPERATION`. Creating a curation task always sends only the selected record IDs and revisions.

### Account-Assigned Curation Tasks

The Android client reuses the ciphertext encapsulation, request IDs, and error format described above. The device verifies the active account authorization and read permission, filtering tasks by the locally configured account service origin and the access's device registration ID. For unassigned tasks, tasks assigned to other accounts, and non-existent IDs, detail queries uniformly return 404 `NOT_FOUND`. The LAN pairing endpoint returns `UNKNOWN_OPERATION` for these operations.

| Operation | `payload` | `result` |
| --- | --- | --- |
| `task.create` | `task_id`, `instruction`, `sources` (1-16 items, each with `memory_id` and observed `revision`) | Summary of the new task, registered by the device under the current account. Retrying with the same ID and creation payload returns the task's current summary |
| `task.source.search` | Optional `query`, `offset` (default `0`), and `limit` (default `10`, max `50`) | `items` (each with `memory_id`, `revision`, `excerpt`, `related`) and `next_offset` (`null` if no next page) |
| `task.list` | Initial call may pass `{}`. When search is supported, pass `query`; preserve `query` with `cursor` when paging | `items` and `next_cursor`. Max 10 items per page, ordered by creation time and ID descending. Each item has `task_id`, `instruction`, `instruction_revision`, `state` (`pending` or `cancelled`), and optional `summary_status` |
| `task.get` | `task_id` | Same task fields plus `sources`, optional `draft`, `progress`, and `reminder`. Each source item has `memory_id`, selected `revision`, `current_revision`, and `content`. Content is `null` if the revision changed; both `current_revision` and `content` are `null` if deleted |
| `conversation.get` | Empty object `{}` | `revision`, `enabled`, `summary`, recent full Q&A turns `recent` (each with `id`, `question`, `answer`, and optional host timestamp `at`), optional `provider_label` (when enabled), and optional capability flags `supports_references`, `supports_time_zone`, `supports_images` |
| `conversation.send` | `revision`, `question`, optional `sources`, optional `time_zone` (IANA timezone ID, sent only when the host advertises `supports_time_zone`; defaults to the host's current timezone if omitted), and optional single-turn `image` object (`mime_type` and Base64 `data` for <= 320 KiB raw bytes delivered via an envelope extended to 512 KiB; passed in memory only to multimodal cloud models and never written to `companion_memory`). The envelope's `request_id` identifies the turn | Same shape as `conversation.get`. Final turn contains the complete reply (max 8192 UTF-8 bytes); transient `usage` may also be included when inference ran and the provider returned usage |
| `conversation.summary.update` | `revision` and `summary` (max 4096 UTF-8 bytes) | Same shape as `conversation.get`, returning the updated `summary` and incremented `revision` |
| `conversation.compress` | `revision` and optional `time_zone` (same as `conversation.send`) | Same shape as `conversation.get`, merging all `recent` turns into `summary`, clearing `recent`, and incrementing `revision`; transient `usage` may be included when reported by the provider |
| `task.generation.stop` | `task_id`, `run_id` | Original `run_id` and `status` (`stop_requested` or `inactive`) |
| `task.revise` | `task_id`, `expected_revision`, `instruction` | Updated task summary. Trimmed instruction must be 1-4096 UTF-8 bytes |
| `task.reminder.list` | Optional `cursor` | `items` containing `task_id`, `instruction`, `due_at` (max 10 per page; `next_cursor` is `null` on last page) |
| `task.reminder.set` | `task_id`, `expected_revision`, `due_at`, plus `previous_id` when overwriting and `previous_closed_at` if the observed reminder was already closed | `reminder_id`, `due_at`, `closed_at` (creation uses the envelope `request_id` as the new reminder ID) |
| `task.reminder.close` | `task_id`, `expected_revision`, `reminder_id` | Same reminder and initial `closed_at` timestamp |
| `task.save` | `task_id`, user-reviewed `content`. Envelope `request_id` must match the observed `draft_id` | Device memory receipt containing `memory_id`, `revision`, `committed_at`, `state` |
| `task.cancel` | `task_id`, `expected_revision` | Task summary with `state` set to `cancelled` |
| `device.status` | Empty object `{}` | Host hardware and runtime snapshot (`sampled_at`, `battery`, `network`, `storage`, `memory`, `thermal`, `system`); requires account channel and `device:read`, reads system APIs only (never collects Wi-Fi SSID/BSSID/MAC), and works even when the host screen is locked; LAN pairing returns `UNKNOWN_OPERATION` |

Creation requires both read and write permissions; the device verifies source revisions, registration, and session within a single transaction. Duplicate sources return 400, changed revisions return 409, and missing sources or task IDs belonging to another owner return 404.

Continuous conversation requires an unlocked host registered under the same account. Reading requires `memory:read`; sending also requires `memory:write` and foreground cloud dialogue authorization on the host. Questions are capped at 2048 UTF-8 bytes. The host performs compare-and-reserve on `revision`, returning `CONVERSATION_BUSY` if a generation is in progress or `CONFLICT` on mismatch. Recently completed request IDs with the same question may be re-read idempotently. After failure, read host state first; regeneration is initiated by the user. Legacy clients see `task.get.followup_enabled=false`. Receipts now also carry the compressed shared-history `summary` (defaulting to an empty string when omitted by older hosts) and capability flags `supports_references` and `supports_time_zone` (when `supports_time_zone` is advertised, `conversation.send` and `conversation.compress` may pass the user's IANA `time_zone`, falling back to the host timezone if omitted); when cloud dialogue is enabled, the host may also include `provider_label` (trimmed, non-empty, max 128 UTF-8 bytes; omitted on older hosts or when disabled). When a cloud request completes with provider statistics, `conversation.send` and `conversation.compress` may attach a transient `usage` object (`input_tokens`, `output_tokens` as non-negative integers, plus optional non-negative `cached_input_tokens <= input_tokens`); `usage` is omitted on idempotent replays, post-failure re-reads, auto-compression steps lacking reported stats, or when cloud dialogue is disabled (backward-compatible with older hosts and clients). `conversation.summary.update` corrects or clears `summary` by `revision` regardless of whether cloud dialogue is enabled (trimmed max 4096 UTF-8 bytes; requires `memory:read` + `memory:write`); retries with `revision + 1` and the same summary remain idempotent, while concurrent writes or active generation return `CONFLICT` or `CONVERSATION_BUSY`. `conversation.compress` triggers on-demand compression by `revision` when cloud dialogue is enabled and `recent` is non-empty (requires `memory:read` + `memory:write`): the host reserves `revision + 1`, merges `summary` and all `recent` turns via the model into a new `summary` (max 4096 UTF-8 bytes, otherwise `SUMMARY_TOO_LONG`), clears `recent`, and commits `revision + 2`; disabled cloud dialogue returns `FOLLOWUP_DISABLED`, empty `recent` returns `NOTHING_TO_COMPRESS`, and concurrency or revision mismatch returns `CONVERSATION_BUSY` or `CONFLICT`.

Instruction revisions additionally require write permission and per-task ownership. `instruction_revision` starts at 1 and increments only when the instruction actually changes. Immediately after committing, retrying with the same prior revision and identical new instruction succeeds idempotently; concurrent modifications or modifying a cancelled task return 409. Cancellation checks the revision observed by the user, and repeated cancellations preserve the initial cancellation timestamp. Source citations remain readable after cancellation. If an older device omits `instruction_revision`, the client renders the task read-only.

Detail `progress` values are `pending`, `generating`, `source_changed`, `draft_ready`, `saved`, or `cancelled`. While an open detail view reports `generating`, the Android client polls the same task at intervals until the device transitions or the user leaves. Clients tolerate older devices omitting `progress`.

During `generating`, the device may return a UUID `run_id` for the current generation run. Each regeneration receives a distinct `run_id`. Only an authorized account session for the registered device holding both `memory:read` and `memory:write` may request stopping. The device checks task, sources, draft, and `run_id` under the same lock used when writing drafts. Matching `run_id` returns `stop_requested` and cancels the model stream; finished runs, changed snapshots, or stale IDs return `inactive`. Both outcomes allow retrying with the same `run_id`. Clients re-read task details to display current device state. Provider usage already incurred is billed per provider rules. If an older device omits `run_id`, the client shows progress only.

When a draft is available, `task.get`'s `draft` object includes `draft_id` (UUID) and `content` (max 4096 UTF-8 bytes). Line-end citations `[1]` or `[1,2]` reference the returned `sources`, 1-indexed in ascending source order. Devices supporting review-and-save also return `saved_memory_id`, which is `null` before first confirmed save. Saving requires `memory:read` + `memory:write` and current account ownership. Local task review on the device and the account client share the draft-save receipt, with `source_kind` attributed to whichever side confirmed first. The device binds final content, task, and idempotent receipt; retrying with the same `draft_id` and content within 24 hours returns the same `memory_id`. Conflicting content or a stale draft returns 409, and an expired receipt returns 410. Deleted memories are never resurrected by retries. When no draft exists, `draft` is `null`; clients tolerate older devices omitting the field. Modifying the instruction, amending or deleting any source, or cancelling the task invalidates prior drafts.

Devices supporting cross-device review return a `reminder` object in `task.get`, or `null` if unset; older devices omit the field. Timestamps are Unix milliseconds. Newly set reminder times must be later than the device's current time; the same request ID and timestamp can be verified after delivery or revocation. Stale edits are rejected if the instruction, reminder ID, or observed closed state changed. Reminders can only be read alongside tasks owned by the current account on the device, and mutations require write permission. OS notification permissions and quiet hours remain local to the device.

Synthetic revision payload (placed in `payload` of a `task.revise` request):

```json
{"task_id":"20000000-0000-4000-8000-000000000002","expected_revision":1,"instruction":"Group by room"}
```

Synthetic detail request example:

```json
{"protocol_version":1,"request_id":"10000000-0000-4000-8000-000000000001","operation":"task.get","payload":{"task_id":"20000000-0000-4000-8000-000000000002"}}
```

Devices supporting instruction search return `supports_search: true` in `task.list` results. Clients read this flag using an unfiltered initial request and continue regular pagination on older devices that omit it. When searching, pass `query` (non-whitespace, valid UTF-8, max 256 bytes, no NUL) and carry both `query` and `cursor` forward on subsequent pages. Within the current account registration scope, the device performs literal substring matching against current instructions (ASCII case-insensitive) before applying original ordering and pagination. Devices supporting ID search also return `supports_task_id_search: true`, matching the same `query` against full task IDs (ASCII letters case-insensitive). Cancelled tasks remain searchable. Empty results return an empty array and `null` cursor. The central service forwards encrypted requests only.

Each row in `task.list` may include `summary_status` with values `no_draft` (no committed draft yet), `draft_ready` (draft awaiting review), `saved` (draft previously saved as memory), `source_changed` (a selected source was amended or deleted), or `cancelled`. Cancellation takes precedence over source changes. When a draft is actively generating for the same task revision and prior draft state during list fetch, the row may also include `generating: true`. This boolean is independent of committed draft status; when omitted, clients display committed status only. Use `task.get` to inspect content, live progress, and `run_id`. Clients can still open details when older devices omit these fields.

When the device confirms that a previously saved target memory has been deleted, list rows retain `summary_status: "saved"` and add `saved_memory_deleted: true`, while `task.get`'s `draft` object preserves `saved_memory_id` and adds the same flag. This flag describes device state at read time only; older devices may omit it, and clients can still query by the original ID. Deleting the memory saved from a draft does not re-open saving for that same draft.

Devices supporting an account review checklist return `supports_reminder_list: true` in `task.list` results. When omitted, clients inspect reminders through individual task details. Listing requires current account read permission; the device filters by service origin and device registration ownership, excluding cancelled tasks and closed reminders before pagination. Results are sorted ascending by `due_at` milliseconds then task UUID. Pass `next_cursor` (formatted as `<due_at_ms>:<task_uuid>`) to fetch the next page, and restart from the first page on refresh. Requests must not specify an account or registration ID.

On the account channel, `task.source.search` requires `memory:read` permission and an unlocked host (LAN pairing uniformly returns `UNKNOWN_OPERATION`). Optional `query` must be non-whitespace valid UTF-8, max 256 bytes, no NUL (when omitted, returns excerpts ordered by creation time and ID descending); `offset` ranges from `0` to `Int.MAX_VALUE - 50`, and `limit` ranges from `1` to `50`. The device sorts all memories inside the SQLCipher database before applying offset pagination: literal full-query matches rank first with `related: false`; remaining entries are ranked by count of partial-term hits extracted along Chinese word boundaries, then creation time and memory ID descending, marked `related: true`. `excerpt` captures a short snippet around the match location; clients must still verify the full content of the selected revision via `memory.get` before creating a task.
