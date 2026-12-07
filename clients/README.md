# 用户客户端

市场验证阶段使用独立 Android 客户端。用户登录 Norvel 账号，选中已登记的 Android 设备，即可查看状态、读取记忆和确认写入。 [Android 客户端](android/README.md)

## 历史客户端原型

其他平台的开发与验收待市场验证完成后再安排。Web 提供安全配对、连接状态与显式记忆保存、读取和删除。 [Web 客户端](web/README.md)

iOS、macOS、Windows、Linux 沿用同一协议边界。Android AI Device 保有权威记忆库，交互端只保留可清除的会话状态。

Linux 桌面开发版共用 Android 客户端的 JVM 连接层，提供配对、状态及只读记忆。 [Linux 客户端](linux/README.md)

Windows 开发版与 Linux 共用桌面实现，提供独立便携 ZIP。 [Windows 客户端](windows/README.md)

两种桌面开发版复用设备的写入、确认删除和回执核对契约。 [P2-11 技术决策](../docs/decisions/P2-11.md)
