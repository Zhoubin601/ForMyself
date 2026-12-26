# P7 Android 产品七模块生活角色分析接入

明确用户操作“使用已配置 AI 分析本模块已授权资料”才发起。Native 按 home/reports、weight、mood/savings、schedule/todo 使用既有精确 role/source admission，聚合逐项验证授权，并在同一产品 Auth/SQLite lease 下原生借用配置的 provider key。Renderer 只提供模块代码；不能自带 prompt、文件、秘密、endpoint 或 attempt/response。先持久化 scoped pending usage、再次核验源与授权、一次物理请求许可，依据原生响应结算 terminal，再核验同一源与权限后显示结果。不自动重试、不写入记忆、不发送通知；没有 provider 时在实际发起网络和 usage 写入前拒绝。

验证：相关 Node 67/67 + 新边界 2/2，Vue 13/13，最终 typecheck 通过，native165/165，真实 product 双 APK 实编、canonical 资产和签名一致。App b56db34b749d987d5a8d8f37f7361a9ca39cc1ba6999c5572fce66f83a98fd42；test eb5600cd1e33cda0aadcda865da58cabf64a8374c71d6f3c4a384a7b3fbbd30d。同一 product CI 增加已授权合成迁移库、未配置 provider 时拒绝及 usage_events 未增加的真实 Android 试验；未运行。开发期间未发送真实资料或调用真实模型。尚未完成正向 Android 真实 provider 测试，自治/事件历史/组织者/密码库/便携备份恢复等继续，P7 NO-GO。
