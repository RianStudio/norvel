# Norvel for Linux

Linux 桌面开发版默认使用 Norvel 账号。登录后可选择本账号已登记的 Android 设备，查看设备编号、在线状态和最近联系时间。退出、窗口失焦或关闭会清除本地会话。

设备在线时，详情页可以「请求设备确认」。提交后，详情页自动显示设备的响应时间或超时结果。

选择在线设备后，可通过「查看设备记忆」读取 Android 上的列表、正文、记录编号和版本。可以在列表中新增记忆，在详情中确认删除。未收到回执时可用原请求核对；离开窗口后请在原设备核对未确认的变更。窗口失焦或账号授权失效时会清空当前记忆视图。

## 构建与运行

需要 JDK 17、图形桌面及支持中文的系统字体。在仓库根目录构建并运行。

```sh
android/ai-device/gradlew -p clients/linux -PnorvelAccountOrigin=https://accounts.example.test installDist
clients/linux/build/install/norvel-linux/bin/norvel-linux
```

Gradle wrapper 与 Android 共用。Linux 应用构建独立于 Android SDK。`installDist` 输出启动脚本和运行所需的依赖。

构建时将示例域名替换为设备端使用的中央账号服务 HTTPS 域名。

## 历史配对验收

下面的流程仅适用于以 `--legacy-workspace` 参数启动的开发工作区。

1. 在 Android 开启局域网配对并取得 HTTPS 地址、设备公开叶证书和 SHA-256 指纹。
2. 在 Linux 填写地址并导入证书。核对软件显示的指纹，输入一次性配对码并请求配对。
3. 对照两端的六位数字，由设备所有者批准。仅状态授权下只显示设备状态。记忆读取授权允许查看列表、下一页和详情。
4. 断开、撤销授权、失联、窗口失焦或最小化时清除当前会话和记忆。返回窗口后需重新配对。
5. 获准写入后，填写正文并点击「保存到设备」。要删除时，在详情页核对记录并点击「确认删除」。
6. 如果未收到回执，可在同一前台会话重试原请求。离开会话后，先到原 Android 设备核对结果，再于桌面确认已核对。

无法到达设备时显示网络提示。证书校验失败时提示核对证书；原因未明的 TLS 失败会提示同时检查网络、设备服务和证书。 [连接失败验收](../../docs/verification/P2-17.md)

[配对验收](../../docs/verification/P2-09.md) · [写删验收](../../docs/verification/P2-11.md)
