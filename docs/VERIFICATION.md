# Build and Verification Guide

This document explains how to reproduce **Norvel** server tests, Android unit tests, static code and design-system checks, Release builds, and on-device instrumentation regression tests locally.

## 1. Rust Server (`server/`)

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --offline
```

- `norvel-account` unit and integration tests (`tests/account_api.rs`) use in-memory implementations by default to verify sign-up/login, CSRF and rate limiting, device registration, the managed AI Gateway (including Anthropic SSE normalization, quotas, and `/metrics`), and the zero-knowledge E2EE sync vault (initialization, paginated pull, optimistic-lock conflicts, cross-account isolation, and cascading deletion on account closure).
- The `pg_redis_e2e` integration test verifies multi-replica PostgreSQL + Redis behavior when `TEST_DATABASE_URL` and `TEST_REDIS_URL` are provided.

## 2. Android Unit Tests, Release Obfuscation, and Lint

Running KSP concurrently across Debug and Release variants in `Room` can race on writing the same `schemas/` JSON file; sequential execution is recommended:

```sh
android/ai-device/gradlew -p android/ai-device :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug :client:lintDebug --offline --no-daemon
android/ai-device/gradlew -p android/ai-device :app:assembleRelease :client:assembleRelease :app:lintRelease --offline --no-daemon
```

## 3. Android Physical-Device Instrumentation Regression (`androidTest`)

Debug builds use an isolated `applicationIdSuffix = ".debug"` (`app.rianstudio.norvel.debug`) and do not overwrite production or trial package data:

```sh
android/ai-device/gradlew -p android/ai-device :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon
adb install -r -t android/ai-device/app/build/outputs/apk/debug/app-debug.apk
adb install -r -t android/ai-device/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class app.rianstudio.norvel.ui.DeviceShellTest,app.rianstudio.norvel.storage.DeviceDatabaseMigrationTest app.rianstudio.norvel.debug.test/androidx.test.runner.AndroidJUnitRunner
```

After testing, run `adb uninstall app.rianstudio.norvel.debug && adb uninstall app.rianstudio.norvel.debug.test` to clean up test packages.
