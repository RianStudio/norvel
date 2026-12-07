# 构建与验证指南

本文档说明如何本地复现 **Norvel** 的服务端测试、Android 单元测试、静态代码与设计系统检查、Release 构建及设备仪器回归测试。

## 1. Rust 服务端（`server/`）

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --offline
```

- `norvel-account` 单元测试与集成测试（`tests/account_api.rs`）默认使用内存实现验证注册/登录、CSRF 与限流、设备登记、托管 AI Gateway（含 Anthropic SSE 归一化、配额、`/metrics`）以及零知识 E2EE 同步库（初始化、分段拉取、乐观锁冲突、跨账号隔离、注销级联删除）。
- `pg_redis_e2e` 集成测试在提供 `TEST_DATABASE_URL` 与 `TEST_REDIS_URL` 时验证多副本 PostgreSQL + Redis 行为。

## 2. Android 单元测试、Release 混淆与 Lint

`Room` 在 Debug 与 Release 变体并行触发 KSP 可能会竞争写同一份 `schemas/` JSON 文件，建议按顺序执行：

```sh
android/ai-device/gradlew -p android/ai-device :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug :client:lintDebug --offline --no-daemon
android/ai-device/gradlew -p android/ai-device :app:assembleRelease :client:assembleRelease :app:lintRelease --offline --no-daemon
```

## 3. Android 真机仪器回归测试（`androidTest`）

调试版使用独立 `applicationIdSuffix = ".debug"`（`app.rianstudio.norvel.debug`），不会覆盖正式安装或试用包数据：

```sh
android/ai-device/gradlew -p android/ai-device :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-daemon
adb install -r -t android/ai-device/app/build/outputs/apk/debug/app-debug.apk
adb install -r -t android/ai-device/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class app.rianstudio.norvel.ui.DeviceShellTest,app.rianstudio.norvel.storage.DeviceDatabaseMigrationTest app.rianstudio.norvel.debug.test/androidx.test.runner.AndroidJUnitRunner
```

测毕可执行 `adb uninstall app.rianstudio.norvel.debug && adb uninstall app.rianstudio.norvel.debug.test` 清理测试包。
