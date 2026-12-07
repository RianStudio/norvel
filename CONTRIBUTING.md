# Contributing to Norvel

Thank you for your interest in **Norvel**! We welcome contributions across Android (`Kotlin` / `Jetpack Compose`), the stateless Rust backend (`Axum` / `SQLx`), local AI & retrieval, cryptography, multi-platform companions (`Swift` / `JVM` / `Web`), documentation, and translations.

---

## Where to Start

Check the contribution roadmap in [README.md](README.md#where-you-can-help-roadmap--contribution-ideas) for high-impact areas, or browse open Issues labeled `good first issue` / `help wanted`.

If you plan a major architectural change or a new backend/storage/protocol surface, open an Issue or Discussion first so we can align on security boundaries before writing code.

---

## Local Development & Verification Commands

### 1. Rust Workspace (`server/account` & `server/relay`)

Requires Rust stable (`edition = "2024"`) and `clippy`:

```sh
cargo clippy --manifest-path server/Cargo.toml --workspace --all-targets -- -D warnings
cargo test --manifest-path server/Cargo.toml --workspace
```

*(Note: `pg_redis_e2e` in `server/account` is `#[ignore]` by default unless `NORVEL_TEST_DATABASE_URL` and `NORVEL_TEST_REDIS_URL` are provided against live PostgreSQL + Redis instances.)*

### 2. Android App (`app.rianstudio.norvel`)

Requires JDK 17 and Android SDK (`ANDROID_HOME` or `android/ai-device/local.properties`):

```sh
./android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
```

> **Gradle Tip**: Run debug and release KSP tasks in separate Gradle invocations (do not combine `:app:kspDebugKotlin` and `:app:kspReleaseKotlin` in one command) to avoid parallel write contention on Room schema JSON exports.

### 3. macOS Swift Package (`clients/macos`)

Requires macOS 15+ and Swift 6 toolchain:

```sh
swift test --package-path clients/macos
```

### 4. Architecture & Verification Reference

- [docs/SYSTEM_ARCHITECTURE.md](docs/SYSTEM_ARCHITECTURE.md)
- [docs/SECURITY_MODEL.md](docs/SECURITY_MODEL.md)
- [docs/VERIFICATION.md](docs/VERIFICATION.md)

---

## Non-Negotiable Architectural Invariants

All Pull Requests must preserve these four boundaries:

1. **Zero Plaintext on Backend Servers**:
   `server/account` and `server/relay` must **never** store or log user prompts, model replies, persona profiles, episodic cards, notes, or recovery keys in plaintext (PostgreSQL, Redis, or stdout/tracing logs).
2. **Official Google Play–Compliant Android APIs Only**:
   Production code under `android/ai-device/app` (`app.rianstudio.norvel`) must **not** introduce `REQUEST_IGNORE_BATTERY_OPTIMATIONS`, root, ADB, Shizuku, or accessibility-service automation workarounds.
3. **Explicit User Consent & Deterministic Tool Boundaries**:
   - Microphone and camera remain off by default and require explicit user initiation with visible active indicators.
   - Model outputs, web content, and files carry **zero** tool execution authority; side-effect tools (mail/calendar handoffs, notes, reminders) must pass through deterministic permission and user-approval gates.
4. **Non-Destructive Vault Storage & Fail-Closed Security**:
   SQLCipher/Room schema changes require explicit, non-destructive `Migration` paths and schema JSON exports under `android/ai-device/app/schemas/`. If keystore/vault keys are unavailable, fail closed with recovery guidance rather than falling back to plaintext storage.

---

## Pull Request & Code Quality Guidelines

- Keep PRs focused and scoped to one clear improvement or fix.
- Cover both happy paths and negative paths (unauthorized requests, stale versions, offline/disconnected states, persistence failures, idempotent retries).
- When modifying API contracts or wire schemas, update the corresponding specs in `protocols/`, clients, and tests together.
- Do not commit secrets, API keys, `.jks`/`.keystore`/`.pem` files, SQLite databases, or proprietary icons/assets.
- By submitting a Contribution, you agree that it is licensed under the **Apache License, Version 2.0** (Section 5). For security issues, please follow [SECURITY.md](SECURITY.md) instead of opening a public issue.
