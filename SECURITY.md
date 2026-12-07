# Security Policy

Norvel is built around local-first encrypted storage and zero-knowledge end-to-end encryption. We take security reports seriously and appreciate responsible disclosure.

## Supported Scope

Security reports are accepted for all components in this repository:

- **Android Consumer & Companion Apps** (`android/ai-device`, `android/account`, `clients/android`)
- **Stateless Rust Account, AI Gateway & E2EE Sync Server** (`server/account`)
- **End-to-End TLS Rust Relay** (`server/relay`)
- **Multi-Platform Clients & Cryptographic Modules** (`clients/ios`, `clients/macos`, `clients/web`, `clients/account-shared`)
- **Wire & Vault Protocol Specifications** (`protocols/*`)

## Reporting a Vulnerability

**Please do NOT open a public GitHub Issue for suspected security vulnerabilities.**

Instead, report vulnerabilities privately through GitHub Security Advisories:

- **Report privately**: https://github.com/RianStudio/norvel/security/advisories/new

Please include as much of the following as possible:

1. Affected component, file paths, and version/commit hash.
2. Security impact and threat scenario (e.g., plaintext leakage, key/AAD binding bypass, auth/ownership bypass, intent redirection, replay).
3. Minimal reproduction steps, failing test case, or proof-of-concept.
4. Suggested remediation, if you have one.

## Threat Model Highlights

- **On-Device Vault**: Sensitive user data resides locally in SQLCipher (`Room v13`), wrapped with Android Keystore where supported, failing closed when unlock keys are unavailable.
- **Zero-Knowledge Sync (`server/account`)**: Recovery passphrases never leave the device; keys are derived via `Argon2id` (`argon2id-v1`) and records are encrypted client-side with `AES-256-GCM` binding entity metadata as AAD.
- **Stateless AI Gateway**: Prompts and model responses pass through RAM only for streaming proxy and token quota accounting—they must never be persisted to PostgreSQL, Redis, or logs.

## Disclosure Process

Maintainers review advisory reports on a best-effort basis and will work with you to validate, patch, and coordinate disclosure once a fix is ready.
