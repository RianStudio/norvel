# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#contributing)

**A local-first, zero-knowledge AI companion with cross-model persona continuity and bi-temporal episodic memory.**

**English** · [简体中文](README.zh-CN.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md)

[Architecture](docs/SYSTEM_ARCHITECTURE.md) · [Security Model](docs/SECURITY_MODEL.md) · [Contributing](CONTRIBUTING.md) · [Security Policy](SECURITY.md) · [Development Plan](docs/DEVELOPMENT_PLAN.md) · [Verification](docs/VERIFICATION.md)

Norvel is built around one simple idea: switching between cloud AI models (Gemini, DeepSeek, Claude, OpenAI) or changing phones should never reset your companion's personality, lose what happened together, or hand over plaintext memories to a server.

---

## Screenshots

| Continuous Cross-Model Chat | 4-Section Living Memory | Bi-Temporal Episodic Vault | Managed AI & E2EE Sync |
| :---: | :---: | :---: | :---: |
| ![Continuous Cross-Model Chat](docs/assets/screenshot-chat.png) | ![4-Section Living Memory](docs/assets/screenshot-summary.png) | ![Bi-Temporal Episodic Vault](docs/assets/screenshot-memory.png) | ![Managed AI & E2EE Sync](docs/assets/screenshot-mine.png) |
| Single-thread dialogue seamlessly switching to Gemini 2.5 Flash while keeping shared plans. | Compact 4-section archive with short-term & long-term memory budget meters. | Active & superseded bi-temporal episode cards stored in on-device SQLCipher. | Multi-model switching, daily/monthly token quotas & zero-knowledge E2EE vault status. |

---

## Why Norvel?

Most AI companions suffer from three structural trade-offs:

- **Model lock-in & persona drift**: Switching providers resets tone, rapport, and shared context.
- **Fragmented sessions**: Chats are chopped into disconnected threads instead of one evolving relationship.
- **Server-side plaintext exposure**: Providers retain prompts, memories, and personal timelines in cloud databases and logs.

Norvel keeps your **SQLCipher-encrypted on-device vault** as the single source of truth, unifies every interaction into one continuous thread (`CompanionDialogue`), models time explicitly with **bi-temporal episodic cards**, and treats the cloud strictly as a **stateless AI relay + zero-knowledge encrypted sync store**.

---

## Architecture at a Glance

```mermaid
flowchart LR
  subgraph Device["On-Device Vault (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue & RianStudio UI"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (7-Language Tokenizer + TF-IDF + Time Decay)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["Stateless Rust Backend (norvel-account · Axum)"]
    GW["Managed AI Gateway (SSE Stream + Daily/Monthly Quotas · Zero Prompt Logs)"]
    Vault["E2EE Sync Vault (PostgreSQL + Redis · Salt, Nonce & Ciphertext Only)"]
  end

  subgraph LLMs["Swappable Upstream Models"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (Prompts in RAM Only)" --> GW
  UI -. "Optional Direct BYOK" .-> Models
  GW -- "Normalized Streaming Request" --> Models
  Crypto -- "Opaque Ciphertext + Monotonic Version" --> Vault
```

---

## Key Capabilities

- **One Continuous Companion Across Models**
  - All conversations live in a single continuous thread (`CompanionDialogue`), preserving identity and context even when you hot-swap providers or models mid-relationship.
- **4-Layer Persona & Bi-Temporal Episodic Memory (`Room v13` + `SQLCipher 4.20`)**
  1. **Layer 1 · `persona_profile`**: Core personality, evolving rapport, and up to 5 cross-model style anchors to prevent tone drift.
  2. **Layer 2 · `companion_memory`**: Compact 4-section living summary (*About You / Rapport / Shared Episodes & Emotions / Current Commitments*) + recent timestamped turns.
  3. **Layer 3 · `episodes`**: Structured bi-temporal episodic cards (`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, emotion & topic tags, importance) automatically distilled during compression or curated manually.
  4. **Local Hybrid Recall (`EpisodeRecall`)**: On-device 7-language tokenizer (Unicode NFKC, Latin diacritic/`ß` folding, Han/Kana bigrams, Hangul tokenization) paired with sublinear TF & smoothed IDF scoring, importance weighting, and exponential time decay—injecting only relevant active episodes within strict byte budgets.
- **Zero-Knowledge E2EE Cloud Sync Vault (`Argon2id` + `AES-256-GCM`)**
  - Your recovery passphrase derives a 256-bit vault key client-side via `Argon2id` (`argon2id-v1`).
  - Records (`persona_profile`, `companion_memory`, `episodes`, `memories`) are sealed with `AES-256-GCM` binding entity metadata as AAD before leaving your device.
  - The stateless Rust backend (`server/account`, PostgreSQL + Redis) stores **only** salt, KDF parameters, client key-check verifier, monotonic version numbers, nonces, and opaque ciphertext—with zero server-side decryption capability and zero plaintext logged or persisted.
- **Managed AI Gateway + Optional BYOK**
  - Streamed SSE proxy (`norvel-account`) supporting OpenAI-compatible & Anthropic upstream normalization with per-user daily/monthly token quotas and Prometheus `/metrics`—storing usage counts only, never prompts or replies.
- **Local-First Android Tools & Companion Assets**
  - Hardware-backed Android Keystore wrapping, 7-language Android UI (`English`, `简体中文`, `日本語`, `한국어`, `Español`, `Deutsch`, `Français`) with in-app language switcher & Android 13+ per-app locale support, language-aware strictly-offline TTS playback, offline ASR (`sherpa-onnx`; bundled Zipformer model is currently Mandarin), explicit-consent camera Q&A, local review reminders, and audited external calendar/mail draft handoffs.
  - Designed with the **RianStudio Design System** (`Warm Companion` theme palette) and clean Apache-2.0 vector icons.

---

## Where You Can Help (Roadmap & Contribution Ideas)

We are actively welcoming contributors across Android, Rust, local AI/IR, cryptography, and multi-platform clients:

| Area | Stack | High-Impact Contribution Ideas |
| --- | --- | --- |
| **On-Device Memory & Retrieval** | `Kotlin / AI` | Add hybrid local embeddings + BM25 reranking on `EpisodeRecall`, morphological stemming/lemmatization across the 7 supported languages, and build an episodic timeline / memory graph UI. |
| **LLM Providers & AI Gateway** | `Rust / Kotlin` | Add Ollama & custom OpenAI-compatible upstreams in `norvel-account`, prompt-caching headers, and streaming tool-use adapters. |
| **Multi-Platform Companions** | `Swift / JVM / Web` | Bring `clients/ios`, `clients/macos`, Desktop JVM, and `clients/web` (HPKE) to feature parity with Android `app.rianstudio.norvel`. |
| **Voice, Vision & Accessibility** | `Android / ONNX` | Integrate multilingual `sherpa-onnx` offline ASR/TTS voice packs, tune VAD/wake-word detection, and polish TalkBack & tablet/foldable layouts. |
| **Zero-Knowledge Sync & Security** | `Rust / Crypto` | Build a multi-device conflict resolution UI, publish cross-platform E2EE test vectors (`Argon2id` + `AES-256-GCM` AAD), and conduct independent security/crypto audits. |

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
cargo clippy --workspace --all-targets --offline -- -D warnings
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

## Contributing

Issues, Discussions, architecture proposals, bug reports, and Pull Requests are all warmly welcome.

Before submitting a PR, please keep these three non-negotiable architectural invariants intact:

1. **Zero plaintext on server**: Never persist or log user prompts, replies, persona profiles, episodic cards, or notes in `server/account` databases or logs.
2. **Official Google Play–compliant Android APIs only**: Do not introduce root, ADB, Shizuku, accessibility-service automation, or restricted permissions such as `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` into `app.rianstudio.norvel`.
3. **Explicit user consent & deterministic tool boundaries**: Keep mic/camera off by default with visible active indicators, and route side-effect actions through deterministic approval gates rather than raw model output.

Run the workspace verification suites before opening a PR (`cargo test --workspace --offline`, Android unit tests & lint, and Swift tests where applicable). See [CONTRIBUTING.md](CONTRIBUTING.md) for contributor guidelines, [SECURITY.md](SECURITY.md) for responsible disclosure, and [docs/VERIFICATION.md](docs/VERIFICATION.md) for full verification steps and schema migration details.

---

## License & Attribution

Licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Commercial use, modification, and distribution are permitted provided you retain the copyright notices and the attribution in `NOTICE`. The `Norvel` and `RianStudio` names and brand emblems remain trademarks of **RianStudio**.
