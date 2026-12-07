# M1 Decision: Consumer Commercial Transition & Single-App Android Release Baseline

Status: Confirmed by user; M1 implementation underway (2026-12-06).

## Context & Problem

Earlier Phases 0–4 validated end-to-end encrypted communication, four-dimensional shared story, and secure task/editor handoffs around a "dedicated idle Android phone as sole host + a second daily phone as client + user-supplied API Key (BYOK)" topology. However, requiring two devices and manual API key entry creates too high an onboarding barrier for mainstream consumer commercialization.

To achieve scalable retention and paid subscription conversion, the user explicitly confirmed on 2026-12-06 a pivot toward a single-app B2C commercial product roadmap targeting the overseas Google Play market (`M1 -> M4`).

## Decision

1. **Core Product Positioning**: Emotional companionship + lightweight life execution (continuous non-amnesic dialogue, remembering commitments, review reminders, encrypted notes and curation drafts, external calendar/email editor handoffs).
2. **Initial Target Market & Platform**: Focus first on polishing the single commercial Android app (`app.rianstudio.norvel`, display name `Norvel`) for overseas Google Play, establishing a commercial loop with email / Google Sign-In, FCM push, Google Play Billing subscriptions, and managed models (Gemini / DeepSeek / Claude); pursue iOS / Web after retention and paid conversion are validated. The existing standalone secondary client [clients/android](../../clients/android/README.md) and [server/relay](../../server/relay/README.md) remain in the repository as advanced technical assets rather than v1 onboarding prerequisites.
3. **Storage & Cross-Device Sync Boundary**: Retain **local-first SQLCipher encrypted storage**, and introduce a **zero-knowledge E2EE Cloud Sync Vault** in M3 (deriving keys client-side from a user-set independent recovery passphrase/code and uploading only ciphertext blocks and version metadata), replacing the requirement to "keep an old phone plugged in 24/7 in a drawer." The legacy "idle phone host / dock standby mode" moves under "Me -> Advanced · Dedicated Device & Companion Mode" (collapsed by default) for advanced users who want it.
4. **Inference & Billing Boundary**: Implement a managed AI Gateway and free-tier / subscription quota system in [server/account](../../server/account/README.md) during M2 so users can chat out of the box upon registration with seamless cross-model switching and memory continuity; the AI Gateway **must never persist dialogue, prompts, or memory plaintext to databases or logs**. Legacy BYOK (Bring Your Own Key) remains available under advanced model settings.
5. **Android `main` Consolidation & Store Compliance (M1 Scope)**:
   - Migrate core dialogue, model management, account channel, voice/vision tools, and shell UI previously under `android/ai-device/app/src/debug/` into the `main` sourceSet, leaving only LAN debug pairing services (`PairingServer` / `OutboundRelay` / `DevicePairing` / Web debug assets) in `debug`.
   - Reorganize the main shell into a "Chat / Memory / Me" three-tab single-app architecture, collapsing "Dedicated Device & Companion Mode" by default.
   - Remove the Google Play restricted permission `android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` prompts from the production manifest and code, retaining store-compliant guidance; enable R8 obfuscation, resource shrinking, and release signing hooks (keystore injected by build environment, never committed to repo) for the `release` variant and produce a full-featured `release` APK.

## Milestone Roadmap

- **M1 (Build & static verification complete)**: Boundary documentation updates + Android single-app `main` migration, single-app UI consolidation, compliance cleanup, and `release` APK build verification.
- **M2 (In progress, Android test tablet as primary host)**: `server/account` managed AI Gateway (streaming SSE, recording only token/request count metadata with 0 plaintext persistence), `user_quotas`/`ai_usage_events` quota enforcement, self-service account deletion and device unbinding, Prometheus `/metrics`; Android defaults to out-of-the-box managed models (0 API Key) while preserving BYOK advanced configuration.
- **M3**: **Four-Layer Persona & Episodic Memory Evolution + E2EE Cloud Sync Vault**:
  - Local SQLCipher adds `persona_profile` (immutable persona core, rapport conventions, and 3–5 cross-model style anchor examples to prevent tone drift across model switches) and structured bitemporal episodic memory `episodes` (timestamps, emotion/topic tags, `active`/`superseded` status to prevent conflicting stale decisions), combined with `FTS5`, lightweight vectors (`sqlite-vec`), and time decay for low-overhead local hybrid recall.
  - Client-side recovery keys drive incremental authenticated-encrypted sync of persona, four-dimensional profile, episode cards, notes, and tasks (0 server plaintext).
- **M4**: Public production cluster deployment (HTTPS reverse proxy, automated PG backups and alerting), Google Play Billing integration, privacy compliance documentation, and overseas seed beta.

## Security & Compatibility Impact

- **Privacy & Zero Knowledge**: Cloud account DB (PostgreSQL) and realtime bus (Redis) must never store plaintext user memories, notes, or dialogue bodies at any stage; the M2 managed model gateway performs only streaming forwarding and token quota accounting; the M3 sync vault stores only authenticated-encrypted ciphertext blocks.
- **Compatibility with Existing Devices & Pilot Trial**: Local SQLCipher schema (Version 6), `device_id`, and `companion_memory` on `app.rianstudio.norvel.pilot` and existing `app.rianstudio.norvel` installs remain 100% compatible without altering DB migration versions or deleting user data.
- **Debug Fallback**: LAN HTTPS / relay pairing debug tools remain in the `debug` variant, and `:app:assembleDebug` continues to support the full suite of cross-device development debugging and instrumentation tests.
