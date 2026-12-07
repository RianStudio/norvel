# Norvel for Windows

Windows 桌面开发版默认使用 Norvel 账号。登录后可选择本账号已登记的 Android 设备，查看设备编号、在线状态和最近联系时间。退出、窗口失焦或关闭会清除本地会话。

设备在线时，详情页可以「请求设备确认」。提交后，详情页自动显示设备的响应时间或超时结果。

选择在线设备后，可通过「查看设备记忆」读取 Android 上的列表、正文、记录编号和版本。可以在列表中新增记忆，在详情中确认删除。未收到回执时可用原请求核对；离开窗口后请在原设备核对未确认的变更。窗口失焦或账号授权失效时会清空当前记忆视图。

## 构建

在 Windows 的仓库根目录以 PowerShell 运行。

```powershell
.\android\ai-device\gradlew.bat -p clients\windows -PnorvelAccountOrigin=https://accounts.example.test test distZip
```

从 macOS 或 Linux 构建同一个便携 ZIP。

```sh
android/ai-device/gradlew -p clients/windows -PnorvelAccountOrigin=https://accounts.example.test test distZip
```

输出位于 `clients/windows/build/distributions/norvel-windows.zip`。将 ZIP 解压，在解压得到的 `norvel-windows` 目录运行 `bin\norvel-windows.bat`。启动脚本使用 `JAVA_HOME` 或 `PATH` 中的 Java 17。构建和运行均独立于 Android SDK。

构建时将示例域名替换为设备端使用的中央账号服务 HTTPS 域名。

## Windows 原生窗口验收

使用两个隔离测试账号。在 Android 测试包中用第一个账号登记设备，在本机工作区保存一条合成记忆，记下正文、记录 ID 和版本。第二个账号保留空设备目录。Windows 和手机均须能访问构建时指定的 HTTPS 账号服务。

1. 在 Windows 解压上述 ZIP，双击 `bin\norvel-windows.bat`，看到「登录 Norvel 账号」。登录第一个账号，选择在线的 Android 设备，打开「查看设备记忆」。在详情中逐项比对手机上的正文、记录 ID 和版本。
2. 返回列表，输入另一条合成记忆并点击「保存到设备」。验收回执中断时，让隔离服务在设备完成写入后，对客户端的下一次回执查询返回一次 503。保持窗口在前台，点击「使用原请求确认」。应取得版本 1，列表中只新增一条记录。
3. 打开新增记录，点击「删除记忆」后先选「取消删除」，确认原编号仍可读。再次操作并选「确认删除」，应取得版本 2，列表中仅余手机预置的记录。
4. 打开剩余记录，将焦点切换到其他窗口再返回。Norvel 应显示登录页。登录第二个账号，应看到「此账号尚未登记设备」。

在验收记录中写明 Windows 版本、Java 版本、ZIP 对应的提交，以及各步实际结果。若环境无法注入回执中断，将该项记为待测。各平台已有结果见[账号记忆验收记录](../../docs/verification/P2-04.md)。

## 历史配对验收

下面的流程仅适用于以 `--legacy-workspace` 参数启动的开发工作区。

1. 在 Android 开启局域网配对，取得设备地址、公开叶证书及 SHA-256 指纹。
2. 在 Windows 输入地址并导入证书。核对显示的指纹，输入设备的一次性配对码并请求配对。
3. 核对两端的配对数字，由设备所有者批准。具有 `memory:read` 的会话可以分页浏览并查看详情。
4. 离线、撤销、退出或窗口失焦会清除会话与已读内容。再次连接时重新配对。
5. 获准写入后，填写正文并点击「保存到设备」。要删除时，在详情页核对记录并点击「确认删除」。
6. 如果未收到回执，可在同一前台会话重试原请求。离开会话后，先到原 Android 设备核对结果，再于桌面确认已核对。

无法到达设备时显示网络提示。证书校验失败时提示核对证书；原因未明的 TLS 失败会提示同时检查网络、设备服务和证书。 [连接失败验收](../../docs/verification/P2-17.md)

[配对验收](../../docs/verification/P2-10.md) · [写删验收](../../docs/verification/P2-11.md)
