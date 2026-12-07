# Norvel for macOS

macOS 15 及以上。原生客户端从 Norvel 账号登录。用户可查看自己的设备，选择一台核对在线状态、最近联系时间和设备编号。账号会话仅在前台内存中保留。

设备在线时可在详情页请求设备确认，详情页会自动显示设备的响应时间或超时结果。

在在线设备详情中打开「查看设备记忆」，可以浏览正文和版本、新增及确认删除。若设备已提交却未收到回执，点「使用原请求确认」。失去前台后仅保留按设备区分的待核对标记。

## 构建与运行

在仓库根目录执行以下命令。输出目录需存在，应用包路径留给本轮构建。

```sh
swift test --package-path clients/macos
mkdir -p work/macos-client
NORVEL_ACCOUNT_ORIGIN=https://account.example.org clients/macos/build-app.sh work/macos-client/Norvel.app
open work/macos-client/Norvel.app
```

将示例域名换成账号服务的 HTTPS 源。打包脚本将地址写入应用的 Info.plist。未指定服务时，登录页会提示构建缺少账号服务器。应用包使用本地临时签名。 [本地网络权限](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)

## 历史局域网开发验收

开发回归可用 Swift 编译条件 `NORVEL_LEGACY_WORKSPACE` 启用原工作区。

1. 在 Android AI Device 开启局域网配对，记录地址和公开叶证书的 SHA-256 指纹。
2. 在 Mac 输入设备地址，导入对应的公开叶证书。比对设备显示的指纹后勾选确认。输入一次性配对码。
3. 核对两端显示的六位数字。设备端选择批准的权限。
4. 会话具备记忆读取权限时，Mac 显示记忆列表、下一页和详情。切换到其他应用、断开连接、设备离线或撤销时，会话及当前记忆会清除。
5. 获准写入时，填写新的记忆并点「保存到设备」。获准删除时，从详情页核对并确认删除。收到设备回执后客户端会刷新列表。
6. 回执未到达时，可在原会话手动重试同一请求。退出会话后，在原 Android 设备上核对之前的变更，再在 Mac 确认已核对。

连接失败时，界面会区分设备不可达、证书校验失败和原因未明的 TLS 失败。 [连接失败验收](../../docs/verification/P2-18.md)

首次连接如被系统的本地网络授权打断，处理系统提示后重新填写地址、导入证书并配对。可以在「系统设置 › 隐私与安全性 › 本地网络」查看 Norvel 的权限。 [配对恢复验收](../../docs/verification/P2-27.md)

[P2-05 配对验收](../../docs/verification/P2-05.md) · [P2-06 写删验收](../../docs/verification/P2-06.md)
