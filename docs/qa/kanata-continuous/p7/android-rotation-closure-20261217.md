# P7 Android：改密专项证据与正式入口接线清单

状态：专项通过，产品验收仍未通过。本文只记录可追溯证据和待实施边界，不改变门槛、不启用功能。

## 已验证的范围

固定提交 `174a9a68e4ae88413a6c5118aaf146c69ffe4348`，Android API 34 云端隔离包 `com.yubin.formyself.p7qa`，合成资料，非正式 APK。

| 路径 | 实跑结果 | 日志 |
| --- | --- | --- |
| 正向改密 | 9 次独立启动。新 SQLite 回执确认后退役旧库；账号和密码库确认完成的进程仍不重开写入。之后新密码普通启动写入，独立重启读回同一条。 | [专项日志](https://github.com/Zhoubin601/ForMyself/actions/runs/49866474141/job/153664899244) |
| 回退 | 9 次独立启动。保留原凭据与原库；随后普通写入并在独立启动中读回。 | [回退日志](https://github.com/Zhoubin601/ForMyself/actions/runs/49866473777/job/153664897640) |
| 普通 Android 回归 | 同提交的普通 Android 作业通过，不等于正式 P7 SQLite 已启用。 | [普通 Android 日志](https://github.com/Zhoubin601/ForMyself/actions/runs/49866473754/job/153664895781) |

正向最后三个标记：`COLD_TARGET_CREDENTIALS_READY_FENCED`、`TARGET_ORDINARY_WRITE_VERIFIED`、`TARGET_ORDINARY_READBACK_VERIFIED`。前一次第八进程在合成密码样例格式检查失败；本次只在测试里改正样例，不放宽其校验规则。

## 正式改密的先决条件

- **先解决正式 SQLite 身份，再接入 Settings。** `KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated` 当前只接纳隔离 .p7qa、原 M2/M6 路径；正常 APK 未获 P7 SQLite 权限。保留所有现有 QA 检查。`src/composables/settings/useSecuritySettings.js` 已拒绝在非确认旧环境里走旧流程；保持该保护。`src/application/kanataP7RotationPreflight.js` 约定的桥目前未注册，且只认隔离身份；不要用伪造 `credentialRecoveryBound` 字段绕过它。新增的正式授权必须独立于 QA 标记、JavaScript 参数和旧环境，并要求正式安装身份、明确的 SQLite 路由、真实打开的已验证库和当前原生会话。禁用/不可用时不冒充成功，不为 SQLite 项目回落到旧存储改密。
- **先走非写入预检。** `KanataP7ConnectionOwnerPin` 的绑定来自 SQLite worker 的真实连接、生命周期和受验证事务头，不能让前端传来的账号 ID 充当原生租约。初始接线只返回状态或请求 ID；当前密码由原生控件收集，交给原生验证，不经桥传回。换代、后台和重启都使本次会话的许可失效。
- **把已有专项挂到真实 Settings 动作再验。** 只有当前 Auth、活动库证明、稳定事务头和两个写入门禁都满足才进入 GATE。对抢占、用户取消、区间内变化分别验证不写；对 GATE、PREPARED、DECISION、FINALIZED/cleanup 重启分别验证。要求同一正式候选包从设置入口触发，按产品正常流程新密码写入和重启读回，而不是在测试里直接调用内部方法充当验收。
- **单列敏感历史清理。** `KanataDurableTxControl.writeEncryptedPayload` 的 AEAD 按安装、事务、角色、库绑定；当前成功清理并不等于历史密文已清除。某个负载在恢复阶段仍被事务头引用时不得删除，也不能删共享 KeyStore 密钥或整个目录。应先列出各角色、写入/引用者、崩溃窗口与可重复清理条件。改动须验证“恢复所需保留、无关负载不动、重复清理不破坏 READY”。

## 正式恢复与发布证据

Android 系统 OPEN、真实 URI 授权、加密备份读取、隔离库安装与读回已经单独验证；尚须用产品设置入口接上活动库切换、强停回滚/确认后保留、独立重启读回，以及旧世界不混入。不能凭隔离恢复宣告活动库恢复完成。原 M6 测试 reader 只作参考，不赋予产品权限。发布 profile `0x0001` 仍须代表性 Android ARM 的完整参数和设备证据，不使用 x86 模拟器结果替代。
