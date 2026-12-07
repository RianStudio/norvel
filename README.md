# Norvel

**A local-first, zero-knowledge AI companion with cross-model persona continuity and bi-temporal episodic memory.**

[中文说明](README.zh-CN.md) · [Architecture](docs/SYSTEM_ARCHITECTURE.md) · [Security Model](docs/SECURITY_MODEL.md) · [Development Plan](docs/DEVELOPMENT_PLAN.md) · [Verification](docs/VERIFICATION.md)

Norvel is built around one simple idea: switching between cloud AI models (Gemini, DeepSeek, Claude, OpenAI) or changing phones should never reset your companion's personality, lose what happened together, or hand over plaintext memories to a server.

---

## Key Capabilities

- **One Continuous Companion Across Models**
  - All conversations live in a single continuous thread (`CompanionDialogue`), preserving identity and context even when you hot-swap providers or models mid-relationship.
- **4-Layer Persona & Bi-Temporal Episodic Memory (`Room v13` + `SQLCipher 4.20`)**
  1. **Layer 1 · `persona_profile`**: Core personality, evolving rapport, and up to 5 cross-model style anchors to prevent tone drift.
  2. **Layer 2 · `companion_memory`**: Compact 4-section living summary (*About You / Rapport / Shared Episodes & Emotions / Current Commitments*) + recent timestamped turns.
  3. **Layer 3 · `episodes`**: Structured bi-temporal episodic cards (`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, emotion & topic tags, importance) automatically distilled during compression or curated manually.
  4. **Local Hybrid Recall (`EpisodeRecall`)**: On-device CJK bigram + ASCII tokenizer, sublinear TF & smoothed IDF scoring, importance weighting, and exponential time decay—injecting only relevant active episodes within strict byte budgets.
- **Zero-Knowledge E2EE Cloud Sync Vault (`Argon2id` + `AES-256-GCM`)**
  - Your recovery passphrase derives a 256-bit vault key client-side via `Argon2id` (`argon2id-v1`).
  - Records (`persona_profile`, `companion_memory`, `episodes`, `memories`) are sealed with `AES-256-GCM` binding entity metadata as AAD before leaving your device.
  - The stateless Rust backend (`server/account`, PostgreSQL + Redis) stores **only** salt, KDF parameters, client key-check verifier, monotonic version numbers, nonces, and opaque ciphertext—with zero server-side decryption capability and zero plaintext logged or persisted.
- **Managed AI Gateway + Optional BYOK**
  - Streamed SSE proxy (`norvel-account`) supporting OpenAI-compatible & Anthropic upstream normalization with per-user daily/monthly token quotas and Prometheus `/metrics`—storing usage counts only, never prompts or replies.
- **Local-First Android Tools & Companion Assets**
  - Hardware-backed Android Keystore wrapping, offline Mandarin ASR (`sherpa-onnx`), offline local TTS playback, explicit-consent camera Q&A, local review reminders, and audited external calendar/mail draft handoffs.
  - Designed with the **RianStudio Design System** (`Warm Companion` theme palette) and clean Apache-2.0 vector icons.

---

## Repository Layout

| Directory | Description |
| --- | --- |
| `android/ai-device` | Primary consumer Android app (`app.rianstudio.norvel`) built with Kotlin, Jetpack Compose, Room + SQLCipher |
| `android/rian-theme` | Shared RianStudio Material 3 Expressive theme tokens, Roboto Flex typography & Apache-2.0 UI icons |
| `android/shared-ui` | Adaptive navigation scaffold, markdown renderer & shared Jetpack Compose primitives |
| `android/account` | Unified companion chat UI, account sign-in/self-service & Keystore session persistence |
| `server/account` | Stateless Rust backend (`norvel-account`): Axum, SQLx PostgreSQL, Redis, Managed AI Gateway & E2EE Sync Vault |
| `server/relay` | Optional end-to-end TLS Rust relay (`norvel-relay`) for peer companion mode |
| `clients/*` | Multi-platform companion clients (Android, Desktop JVM, iOS, macOS, Web HPKE) & shared modules |
| `protocols/` | Signed exchange, pairing, memory & relay protocol specs (`MEMORY_V1.md`, `PAIRING_V1.md`, `RELAY_V1.md`) |
| `docs/` | Vision, PRD, architecture, security boundaries, roadmap & ADRs |

---

## Quick Start

### 1. Rust Account, Managed AI Gateway & E2EE Sync Server

```sh
cd server
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

For Docker Compose deployment (`PostgreSQL 17` + `Redis 7` + `norvel-account`), see [server/account/README.md](server/account/README.md) and [server/account/compose.yaml](server/account/compose.yaml).

### 2. Android App (`app.rianstudio.norvel`)

Build unit tests, debug APK, release APK (R8 minified), and Android Lint (requires Android SDK configured in `local.properties` or `ANDROID_HOME`):

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## Security & Privacy Commitments

- Plaintext prompts, chat replies, persona profiles, episodic cards, and notes are **never** stored in PostgreSQL or Redis or emitted to server logs.
- No `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, root, ADB, Shizuku, or accessibility-service workarounds are used in the production app.
- Microphone and camera remain off unless explicitly started by user action with visible indicators.
- External side effects (mail/calendar handoff, note creation, task reminders) require deterministic user approval; model outputs carry zero tool authority.

---

## License & Attribution

Licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Commercial use, modification, and distribution are permitted provided you retain the copyright notices and the attribution in `NOTICE`. The `Norvel` and `RianStudio` names and brand emblems remain trademarks of **RianStudio**.
