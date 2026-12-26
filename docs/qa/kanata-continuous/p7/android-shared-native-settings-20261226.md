# P7 共享产品 Settings 接入 native 备份、恢复与改密（2026-12-26）

复用现有产品 SettingsView，原生会话进入 Settings 前锁定并排空聊天 worker，按 native advisory 状态提供既有导出/准备恢复/恢复方向确认/改密原生窗口。原生验证、系统选档、恢复方向、真实 SQLite 操作仍由既有 native host 执行，renderer 不提交密码、路径或方向；无自动重试或旧存储回退。系统 picker 暂停期间不重复启动；恢复前后的 native 状态重新核对，锁定后不显示旧会话。发送尚在进行及待核对时不能切换设置。普通公开 release 未注册能力。

- 实际产品 Settings 和共享 view 专项 24/24；ESLint、两套类型检查通过。上一共享回复提交 4d1382c 的全量 Node 1253/1253（602.6s）、全量 Vue 初次 888/913；并行 CPU 负载下 4 套件超时和连锁失败，保持原 5s 门槛独立复测同 4 套件 84/84，原全量覆盖 913 个用例最终均有正向证据（不是一次无失败的全量运行）。
- 官方 SDK36/Gradle8.14.3 app、companion instrumentation 实编与 native JUnit 163/163；signed app `46124b947ad46343eb06855a086cc89ad27da10e965da188d8cd30d7b171c955`、companion `4b6dc75bc4377401ad1034afd2e9ac2df5001d6cf95d334682246ff1550ce785`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`；实际 unsigned release `c7d65730967f654e146665f7684b090b86faa43203d0281a951f9b1e09c12e8e`，四 canonical assets 一致及夹具排除通过。未签名未安装发行包。
- 既有 native 改密四阶段、备份导出、实际系统选档导入和恢复确认 UI 专项改为从共享产品 Settings 打开；复用已有拒绝错误密码、独立冷进程、HEAD/源库/目标库与密码库检查，不增加独立测试矩阵。已编译，尚无这次 Android 运行结果。

签名候选不是正式 product authority。下一步接入已认证 M6 FINALIZED/READY 活动库、实际 Auth 与独立原生 writer，仍不激活发布或真实模型网络。生产 KPB1 参数、代表性实机 N-03 和统一业务闭环待验，P7 NO-GO。
