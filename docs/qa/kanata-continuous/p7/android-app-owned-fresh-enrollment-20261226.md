# P7 应用自身首次建库与默认世界（2026-12-26）

真实 product integration 路径复用现有原生双次密码确认、canonical app-owned schema、M6 durable control genesis。仅在正向确认无旧数据、无遗留 Auth/控制面冲突且两个 writer gate 已排空时准备新库。正式 installation/HEAD 使用普通真实 alias；正常 Auth verifier 与 installation/active generation/dataset/envelope 精确域绑定进入 authenticated genesis，native sentinel 先于发布。Auth commit、真实 SQLCipher 验证与持久化复核之后才精确移除 sentinel 并 fsync；HEAD 后中断须原生正确密码重新验证完成，不猜测、不重建损坏或未知旧数据。实际 Auth verifier 现有 XML 磁盘绑定、无备份/迁移槽、同一原生 session 重查。产品首次空库可明确二次确认初始化 app-owned canonical 默认世界，native 仍验证精确已认证的新 genesis、真空库、固定表及 SQL 行，无测试 companion 或 renderer SQL；非首次库不可冒用。

- Node 专项 31/31、Vue 25/25、ESLint、两套 typecheck、实际 Vite/Cap sync 通过。官方 SDK36/Gradle8.14.3 product debug 与 product-specific instrumentation 实编，native165/165 零失败/错误/跳过。
- 实际 product app SHA256 `5de1de369935a9376d862d64b6613b0b99bdc8c29d4b809551d4059fbd6e2ff8`；独立非权限来源的 product instrumentation APK `8fe98c8d2bbdc919d18f214abe7fc5353ab7503fc85f44e53cb18511622876bb`（assets 0），两签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`，canonical app assets 四 hash 对齐、无测试夹具。当前只实际 build，公开 release 及 signed 回归待下一整合版本实编。
- 在既有 ordinary-authority CI 增加一条实际 product app UI lane：系统原生首次建库、错误密码拒绝、明确确认默认世界、实际源消息写入（未配置 provider 时不发网络/不制造回复）、独立 PID 冷重开并精确读回同一消息 ID。仅 CI disposable API34 emulator，实际 product 不依赖 companion；脚本 syntax 与实际 instrumentation 已编译，运行结果尚待。

首次建库、默认世界现为实际产品候选代码；未实际设备执行，不算功能签核。普通产品模型配置写入、真实旧库迁移、恢复/改密及完整业务闭环、代表性 ARM N-03/KPB1 production 参数仍待。公开 release 不开放，P7 NO-GO。
