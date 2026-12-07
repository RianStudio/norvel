# System Architecture

Status: P0-06 completed Phase 0 integration acceptance between a physical Android device and desktop Chrome. As of 2026-12-06, a single-app commercial architecture baseline targeting overseas Google Play is established (see [M1 Commercial Transition Decision](decisions/M1-COMMERCIAL-TRANSITION.md)). Public TLS reverse proxy and production FCM credentials remain pending integration verification. [P0-06 Verification](VERIFICATION.md)

## Commercial Single-App and Stateless Service Architecture

The first commercial MVP pairs a single Android app on the user's primary phone (`android/ai-device/app`, with mainline code unified in the `main` sourceSet and packaged into a full-featured `release` APK via R8/ProGuard) with a stateless Rust backend service (`server/account`, built on Tokio / axum / SQLx PostgreSQL / Redis). Existing standalone companion clients ([clients/android](../clients/android/README.md)) and [server/relay](../server/relay/README.md) remain compatible for advanced multi-device workflows, but are no longer prerequisites for new users.

- **On-Device Unified Workspace**: The primary app integrates a three-tab experience ("Chat / Memory / Me", with the current commercial single-app primary host and physical verification device fixed as the Android test tablet), directly serving single-device primary users with continuous dialogue, a four-dimensional persona archive, encrypted note search and curation, local offline speech (`sherpa-onnx`) and vision preview, OS review reminders, and external calendar/email handoffs. "Dedicated Device & Companion Mode (Lock-Screen Standby / Dock Mode)" is collapsed by default under "Me -> Advanced".
- **Backend & Evolution Path (M2-M3)**: In M2, `server/account` provides an SSE streaming managed AI Gateway (`GET /v1/ai/models`, `GET /v1/ai/quota`, `POST /v1/ai/chat/completions`), PostgreSQL quota and usage event tables (`user_quotas` / `ai_usage_events`, strictly forbidding plaintext dialogue/memory persistence), self-service account deletion and device unbinding (`DELETE /v1/account`, `DELETE /v1/account/devices/{device_id}`), and a Prometheus `/metrics` endpoint. In M3, it introduces an on-device four-layer persona and episodic memory store (`persona_profile` + bitemporal `episodes` + local hybrid recall `EpisodeRecall`) and a zero-knowledge E2EE ciphertext sync vault using optimistic version locking.

## Historical Reference: Host, Client, and Cloud Inference

The user designates one device as Norvel's host. Authoritative identity, persona config, long-term memories, revisions, and derived indexes are managed by the host. Market validation implemented the host on a dedicated Android phone and the client as a standalone Android app. A dedicated iPhone or user-managed always-on server is a future optional host, with only one authoritative writer at a time. Switching hosts is an explicit migration requiring key and access authorization handoff. The central account service handles accounts, device directories, and ciphertext forwarding; when a user self-hosts a server as host, it assumes those memory and authorization responsibilities.

On both ends, "Chat with Norvel" always maintains and reads a single continuous dialogue state inside the host's SQLCipher database (`companion_memory` fixed at `slot = 1`). Device registration scopes ownership; the single row stores revision number, full persona and shared-history summary, and recent complete Q&A turns (each optionally recording host timestamp `at`). Initial chat starts empty. Each turn, the host verifies authorization and current revision, reserves the revision first, injects the user's current local time (IANA timezone, UTC offset, and time of day, passed via `time_zone` on client connection) and recent turn timestamps into the system prompt (preserving historical user/assistant turns verbatim so relative times like "today/tomorrow/Friday" resolve accurately), and calls the cloud provider. On hot-switching cloud models on the host (e.g., between DeepSeek and Google AI Studio), the host atomically swaps the in-memory model instance and immediately clears the old key, **preserving the exact `revision`, `summary`, `recent` (with timestamps), and full historical context** without starting or resetting the session; the client retains all displayed turns and notes the model switch with inherited memory. Upon reaching 6 turns—or at least 2 turns totaling over 12 KiB—the next send compacts the prior summary and older full Q&A turns into a structured four-dimensional persona memory archive ("About You" / "Rapport & Preferences" / "Key Experiences & Emotions" / "Current Commitments & Open Items"), retaining the latest turn verbatim; users can also trigger on-demand compression (`conversation.compress`) via "Shared History" when cloud dialogue is enabled, folding all recent turns into the summary. After receiving a complete reply or compression result, summary and recent turns commit atomically. The "Shared History" UI displays live short-term window usage (turns and UTF-8 byte share), long-term archive byte cap, and RianStudio cards for the four dimensions with a "Section Edit / Raw Edit" toggle backward-compatible with legacy freeform text summaries; completed turns in the chat stream display local timestamps based on host timezone. Daily chat also supports opt-in (off by default) **single-turn explicit encrypted note citations**: host and client search candidates via "Cite Notes", preview via `memory.get` (up to 3 notes totaling <= 6,144 bytes per turn), and the host re-verifies each revision before sending; cited text serves solely as current-turn background, is never written to `companion_memory`, and is automatically excluded from subsequent turns and compression, while legacy notes and curation tasks are never silently mixed into daily chat. The dialogue protocol also counts due reviews for the current account inside the unlocked host SQLCipher DB and bridges an integer `due_review_count` to the unified chat top banner linking directly to the review checklist (without passing any reminder or task text to the cloud model). After saving a chat turn via "Save as Note" to obtain a committed `(memory_id, revision)`, the user can tap "Convert to Curation Task" on the same banner, reusing idempotent `task.create` (with pre-generated `task_id` and `(memory_id, revision)`) and optional `task.reminder.set` (idempotent via `reminderToken`) to jump straight to `DraftTaskActivity` on the host or `ClientTab.TASKS` details on the client. When a cloud model returns rate-limit `Retry-After`, `ChatFailure` and protocol error field `retry_after_seconds` drive a live backoff countdown in both unified chat UIs. On compression or reply failure, the last completed state remains readable; the tablet displays recent turns in foreground memory only while the NAS forwards ciphertext. [Authorization Scopes](SECURITY_MODEL.md)

## Responsibilities and Data Flow

```text
Android Client (Market Validation Build)
           | outbound connection
           v
Central Server (forwards E2EE ciphertext)
           ^
           | outbound connection
Android AI Device (Sole Authoritative Node)
  Ingress Layer -> Session Auth/Scopes -> Use Cases -> Memory Repo -> Local Encrypted DB
                                        |-> Model Gateway (dev text chat, optional minimal egress)
                                        |-> Tool Approval / Official System APIs (subsequent)
                                        \-> Encrypted Device Export & Isolated Restore Drill (P1-04)
```

Both ends sign in to Norvel accounts on the central server, which manages accounts, sessions, device directories, and message routing. Long-term memories and device private keys remain on the Android device.

Model providers see the actual context sent to them—unlike the relay/backup, which handle ciphertext only. Client caches are clearable and non-authoritative; Phase 0 never caches memories persistently. When the device is offline, clients may never unilaterally declare memory writes succeeded.

## Directory Structure and Dependency Direction

`android/ai-device/app` is the assembly root; `features/identity` and `features/memory` organize use cases; `core/security` and `core/database` provide security and persistence primitives; `platform/device-server` handles protocol adapters; `platform/android-api` wraps official OS capabilities.

Ingress calls use cases, and use cases access storage via repository interfaces; UI never touches databases or keys directly. Core use cases have no dependency on client UI, cloud providers, or Advanced. P0-02 uses a single `app` Gradle module organized by storage and UI packages, with remaining directories reserved for subsequent phases.

`android/advanced` maintains an independent distribution and dependency graph and is never referenced by the standard edition. Advanced adapters will implement common capability interfaces without bypassing the core permission layer. `clients/android` is the user terminal, not the AI Device App.

## Technical Direction and Open Decisions

| Domain | Direction | Required Verification |
| --- | --- | --- |
| Android | Kotlin/Compose, minSdk API 28 | Verified on Android test phone (API 36), and on API 28 emulator for encrypted storage, TLS 1.2 pairing, and split-screen stop; physical Android 9 and API 37 LAN permissions pending verification [P2-30 Verification](VERIFICATION.md) |
| Local Storage | Room + SQLCipherDriver | Verified v1->v2 encrypted migration, identity/data retention, WAL, wrong-key rejection, and transaction rollback; OS full-device backup/transfer pending separate verification |
| Key Protection | Android Keystore wrapping random DB key | Target device reports TEE; lock-screen, invalidation, and key recovery paths pending full matrix verification |
| Web | Same-origin vanilla HTML, CSS, JS modules, and Fetch; packaged in Android Debug only | Verified Chrome pairing, memory ops, refresh, revocation, and offline; cross-browser compatibility pending |
| Device Ingress | Netty/JSSE same-origin HTTPS, WSS added as needed | P0-01 dev cert path passed; production issuance, rotation, device IP changes, and browser trust onboarding pending evaluation |
| Local Search & Inference Experiments | Product dialogue runs on cloud models; Android supports local literal memory search; LiteRT-LM and `llama.cpp` kept as device benchmarks | Physical-device search latency, Chinese inference quality, weight licensing, and power draw |
| Multi-Device & Media | Phase 2 validates one native client first; Phase 3 validates push-to-talk before WebRTC | Relay encryption boundaries, permissions, audio focus, AEC, power draw, and recovery |

In the debug build, the owner manually starts same-origin HTTPS in the foreground on Android, handling `device:read` and memory operations per granted scopes after pairing, with owner-side revocation. Production browser access must verify trusted certificate onboarding and rotation, and remote access must confirm the relay handles ciphertext only. [P0-03 Decision](decisions/P0-03.md) · [P0-04 Decision](decisions/P0-04.md) · [Capability & Open-Source Research](TECHNOLOGY_RESEARCH.md)

P1-01's native chat screen in the Android debug build uses an independent session controller to assemble persona and bounded Q&A context, connecting directly to DeepSeek via OkHttp. Navigating to native chat stops the LAN server per foreground policy. [P1-01 Decision](decisions/P1-01.md)

P1-02 invokes local memory use cases from the chat UI upon owner confirmation. Memory management reuses paginated reads and checks revisions inside an encrypted transaction during amendments. Entering memory management stops the LAN server per foreground policy. Model gateway context remains independently constructed by the dialogue session. [P1-02 Decision](decisions/P1-02.md)

P1-03 adds parameterized content filtering to local paginated queries using existing creation-time and ID cursors. Queries read directly from the SQLCipher base table and re-query active filters after amendments, staying on DB v2. [P1-03 Decision](decisions/P1-03.md)

P1-04 reads a consistent snapshot from the primary database, encrypts it in-app, and writes to a file created via Android's system document picker. The restore drill validates the complete file, reads back all records in an isolated in-memory SQLCipher database, and destroys the temporary database; a drill entry point is available prior to initialization. [P1-04 Decision](decisions/P1-04.md)

P2-01 introduces the standalone Android native client connecting to the same LAN HTTPS pairing and device status endpoints. Client and AI Device share the theme library, while the device retains pairing decisions, session verification, and authoritative memories. [P2-01 Decision](decisions/P2-01.md)

P2-02 reuses memory protocol list and detail operations. The Android client pages using device-provided cursors and re-fetches from the device when opening details, retaining only the active page or detail in memory. [P2-02 Decision](decisions/P2-02.md)

P2-03 uses the same memory mutation receipts. The Android client requests device-issued IDs and retries unacknowledged requests within the same session with the original ID and payload; across sessions, only a verification prompt is kept while the device supplies ground truth. [P2-03 Decision](decisions/P2-03.md)

P2-05 implements the macOS client with an ephemeral Foundation HTTPS session reusing v1 pairing, status, and memory read endpoints. System Local Network permission and device owner approval both apply; exiting foreground clears session and loaded content. [P2-05 Decision](decisions/P2-05.md)

P2-06 reuses `memory.prepare` and device-side idempotent mutations. The device commits memories and receipts in a single encrypted transaction. macOS retains retryable requests only in the active session and uses a local verification marker after exit to prompt checking the original device. [P2-06 Decision](decisions/P2-06.md)

P2-07 shares the Apple connection layer between iOS and macOS. iOS obscures content when inactive and clears connection state and caches upon entering the background. [P2-07 Decision](decisions/P2-07.md)

P2-08 brings shared-layer idempotent writes, deletes, and receipt checks to iOS. Backgrounding clears pending requests while a 1-byte local marker guides the user to verify on the original device. [P2-08 Decision](decisions/P2-08.md)

P2-09 shares JVM certificate validation, requests, and v1 checks between Android and Linux. Linux uses JDK `HttpClient`; the Swing app retains only the current page and detail in window session memory while the device holds authoritative data. [P2-09 Decision](decisions/P2-09.md)

P2-10 places Swing UI, desktop session management, and JDK HTTP transport into a source directory shared by Windows and Linux. Each platform uses its own Gradle entry point to build launcher bundles sharing pairing and read-only operations. [P2-10 Decision](decisions/P2-10.md)

P2-11 completes desktop memory mutations via the device's idempotent protocol. Original requests clear with the session, a 1-byte local marker guides verification on the original device, and file locks prevent concurrent desktop writes or clears. [P2-11 Decision](decisions/P2-11.md)

## Phase 0 Logical Data Model (Not a Production Migration Script)

| Entity | Minimal Fields & Constraints |
| --- | --- |
| `device_identity` | Single row with fixed slot PK; `device_id` as durable external ID, plus `public_key_id`, `display_name`, `created_at` |
| `paired_clients` | `client_id` PK, auth material ref/digest, `scopes`, `created_at`, `revoked_at` |
| `sessions` | `session_id`, `client_id` FK, `expiry`, `revoked_at`; never persists plaintext bearer tokens |
| `memories` | `memory_id` PK, `content`, `source_kind`, `source_id`, `created_at`, `updated_at`, `revision` |
| `request_receipts` | Unique `(client_id, request_id)`, request digest, result ref, expiration |
| `audit_events` | `event_id`, `actor_id`, `operation`, `resource_id`, `outcome`, `timestamp`; no content or keys |

Writes, deletes, and receipts commit in the same encrypted transaction. Mutation request IDs are device-issued, bound to client and operation, and valid for 24 hours. Historical receipts store only digests and commit metadata; replays after deletion return only the deleted state. [Memory Protocol](../protocols/MEMORY_V1.md)

Deletion cleans derived indexes and caches. Future backups may retain historical states under separate retention policies; restoration must never resurrect revoked clients, and restoring older backups must require explicit user selection displaying the snapshot timestamp.

## Subsequent Extensions

Incrementally add persona/memory extraction, model routing, controlled tools, voice/vision, backups, and relay. Mobile and desktop stacks remain subject to platform verification rather than scaffolding six empty projects. Background services, reboot recovery, and lock-screen behavior must be tested per target OS and OEM rather than assuming foreground services provide unconditional uptime.

Restoring or migrating to a new phone is an explicit primary-node handoff using new device keys and re-paired clients, avoiding dual authoritative writers. Cross-device restore is not implemented in Phase 0.

P2-04's initial remote access uses a central server to coordinate outbound connections from both sides. Enabled in the foreground on the debug device, it awaits connection notifications while preserving LAN device certificate checks, pairing, and scope enforcement. The central server forwards only inner TLS bytes while the device executes memory operations. [Relay Implementation](../server/relay/README.md) · [Wire Protocol](../protocols/RELAY_V1.md)

Same-account memory communication uses ephemeral public keys bound during active logins. The central account service acts as identity provider, binding public keys during HTTPS-verified device registration and client login so endpoints can fetch the peer session's key. Forwarded payloads use RFC 9180 HPKE Auth mode so receivers verify senders. Initial key ownership trusts the account service to authenticate both parties; a compromised account service could impersonate endpoints. Forwarding touches ciphertext only. Android uses Bouncy Castle 1.87 lightweight APIs for standards-compliant X25519, HKDF-SHA256, and AES-128-GCM authenticated encryption. [RFC 9180](https://www.rfc-editor.org/rfc/rfc9180.html) · [Bouncy Castle HPKE API](https://downloads.bouncycastle.org/java/docs/bcprov-jdk18on-javadoc/org/bouncycastle/crypto/hpke/HPKE.html)

A daily Android phone can subscribe independently to generic review notifications from a single host. The phone polls the account service with short-lived requests, while the host receives challenges in foreground presence heartbeats and checks locally whether reviews are due in its encrypted DB. The account service briefly relays anonymous signals. Tapping a notification re-verifies the active login against the NAS (prompting sign-in if expired) and fetches the host's review checklist and original tasks over the foreground E2EE channel; if the host is offline, the user waits for recovery. [Review Notification Protocol](../server/account/README.md#daily-phone-review-notification-endpoints)

### Real-Time Pickup for Foreground Hosts

Account service, browser UI, memory ciphertext forwarding, and the WebSocket real-time pickup gateway are unified in a stateless, horizontally scalable Rust service (`norvel-account`, built on Tokio / axum / tokio-rustls / SQLx PostgreSQL / Redis). Pairing relay (`norvel-relay`) and init tooling (`norvel-relay-init`) likewise use Rust (`server/` Workspace), removing any dependency on Python/Django, SQLite, Gunicorn, Nginx, or Go runtimes. PostgreSQL stores account/device/access metadata, while Redis handles multi-instance shared ciphertext exchange buffers, review challenges, distributed rate limiting, and `norvel:ws:wake` Pub/Sub cross-instance wakeups; `norvel-account import-sqlite` migrates legacy SQLite data. The gateway carries lightweight signals only without touching plaintext, falling back to polling on failure. [Account Service & Gateway](../server/account/README.md) · [Relay Implementation](../server/relay/README.md) · [Dual-Device & NAS Testing](VERIFICATION.md)

Model access supports two modes. Current personal trials connect directly from the host to providers, keeping BYOK keys and current-turn plaintext on the host. Managed inference is a subsequent commercial capability requiring explicit decisions on providers, pricing, plaintext visibility, and enable/disable controls; the connection gateway never relays model plaintext.
