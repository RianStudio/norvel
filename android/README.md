# Android

`ai-device/` 是唯一权威 AI 主节点的 Kotlin/Compose 工程。当前用单一 `app` 模块提供设备身份与本地加密记忆。构建、真机启动和负面路径见 [P0-02 验证记录](../docs/verification/P0-02.md)。

`advanced/` 是后续独立发行的扩展边界，普通版不得引用其实现或依赖。官方 API 能力适配位于 `ai-device/platform/android-api/`。

用户的 Android 客户端位于 `../clients/android/`。工具链沿用 P0-01；正式支持的最低系统版本待独立验证。
