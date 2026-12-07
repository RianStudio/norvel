# Norvel for iOS

iOS 18 及以上。原生入口使用 Norvel 账号登录，展示该账号的设备、在线状态及最近联系时间。点选设备可查看编号并刷新状态。退出或应用失去前台时清理本次会话。

设备在线时可在详情页请求设备确认，详情页会自动显示设备的响应时间或超时结果。

在在线设备详情中打开「查看设备记忆」，可以浏览正文和版本、新增及确认删除。若设备已提交却未收到回执，点「使用原请求确认」。失去前台后仅保留按设备区分的待核对标记。

## 构建

在 Xcode 打开 `clients/ios/Norvel.xcodeproj`，选择 `Norvel` 方案和 iPhone 模拟器。也可以在仓库根目录运行。

```sh
xcodebuild -project clients/ios/Norvel.xcodeproj -scheme Norvel \
  -configuration Debug NORVEL_ACCOUNT_ORIGIN=https://account.example.org \
  -destination 'generic/platform=iOS Simulator' build
```

将示例地址换成实际账号服务的 HTTPS 源，构建会将地址写入 Info.plist。首次构建会下载锁定的 Swift Packages。模拟器使用 Xcode 的开发构建，实体 iPhone 需要相应的开发签名。

## 历史局域网开发验收

Swift 编译条件 `NORVEL_LEGACY_WORKSPACE` 供原有工作区回归使用。

1. 在 Android 开启局域网配对，取得设备显示的 HTTPS 地址、公开叶证书及 SHA-256 指纹。
2. 在 iOS 输入地址，从系统「文件」选取公开证书，核对指纹并勾选确认。输入一次性配对码。
3. 配对时核对两端的六位数字，由设备所有者批准。iOS 首次连接实体设备时会询问本地网络权限。
4. 设备授予记忆读取权限后，可分页浏览设备存储的记忆。应用进入后台、设备撤销授权或连接断开时，客户端会清除当前会话和记忆。
5. 获准写入时，填写正文并点击「保存到设备」。获准删除时，打开记录详情，核对正文后确认删除。界面收到设备回执后会显示结果。
6. 回执未到达时，可在原会话手动重试。退出原会话之后，在原 Android 设备上核对结果，再于 iOS 确认已核对。

连接失败时，界面会区分设备不可达、证书校验失败和原因未明的 TLS 失败。 [连接失败验收](../../docs/verification/P2-18.md)

[P2-07 配对验收](../../docs/verification/P2-07.md) · [P2-08 写删验收](../../docs/verification/P2-08.md)
