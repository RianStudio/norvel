# 通信协议规划

Phase 0 开发版协议包含 [配对、会话与设备状态](PAIRING_V1.md) 和 [记忆命令](MEMORY_V1.md)。 [记忆请求示例](examples/memory-v1.json)

## 边界

客户端通过同源 HTTPS 与 Android 权威设备交互。设备负责配对、授权、记忆事务和回执。客户端通过协议查询数据和提交命令。

## 消息契约

记忆请求包含 `protocol_version`、`request_id`、`operation` 和 `payload`。认证凭据通过 `Authorization` 发送。设备根据已认证会话确定客户端身份。

响应包含 `protocol_version`、`ok` 和 `result` 或 `error`，记忆接口回传已解析的 `request_id`。数据库事务提交后才回复成功，变更回执包含 `memory_id`、`revision` 和 `committed_at`。

| 操作 | 权限 | 结果 |
| --- | --- | --- |
| device.status | device:read | 身份、服务状态、协议版本；不暴露密钥 |
| memory.prepare | 目标变更的权限 | 设备签发有期限的请求 ID |
| memory.create | memory:write | ID、版本、提交时间 |
| memory.get / memory.list | memory:read | 有限分页的内容、来源、版本 |
| memory.delete | memory:delete | 删除结果与版本 |

配对开始/确认和撤销是独立管理流程：确认和撤销的权威入口在 Android 所有者界面，不允许任意远程客户端自我授权。

错误码和请求边界见各协议。连接中断时，由客户端把未获回执的变更显示为待确认。

设备签发绑定客户端和操作的变更请求 ID。相同 ID 和负载返回已提交结果，负载变化返回冲突。旧回执提供提交元数据。删除后，旧创建回执会标记已删除。回执期限和分页规则见 [记忆协议](MEMORY_V1.md)。

未来若引入流式事件，再定义事件顺序、断线恢复和去重。
