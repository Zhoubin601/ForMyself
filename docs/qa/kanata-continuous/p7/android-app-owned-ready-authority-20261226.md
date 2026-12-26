# P7 应用自身正式 M6 READY 活动库接入候选（2026-12-26）

实现新的普通应用自身原生业务接入，不再以签名测试 companion 或 REHEARSAL_VETO 作为该路径的业务权限。显式内部普通 debug 构建 `-PkanataProductIntegration=true`，与任何 QA/rehearsal flags 互斥，禁用 release variant，默认公开发行关闭。原生 mode 选择实际产品 view，不依赖 URL 参数；旧存储、未知 HEAD、未完成迁移/恢复/改密、签名验收 veto 均不允许进入。

原生会话必须从真正 authenticated M6 `initialized && !blocked && READY && FINALIZED` 对应活动 generation 进入；正常 Auth verifier 经 Android 原生密码认证，绑定 authenticated installation/HEAD/active generation、数据库/信封文件身份、实际 SQLCipher 数据集与稳定 control lock、既有 writer fence epochs。每次读写复核当前 Auth、锁、文件与代际，复用已有固定 catalog 查询、源消息预留与实际 SQL 事务及 durable hint；不传 renderer 密码/密钥/SQL，不回退旧存储。当前支持读取及源保存；正式产品回复、备份恢复改密、首次建库/迁移及其他域尚需接入，不把编译当真实运行结果。

- Node 主机 boot/source/hint 专项 9/9、Vue 已有共享聊天/Settings 专项 24/24、ESLint、两套 typecheck、实际 Vite 与 Cap sync 通过。
- 官方 SDK36/Gradle8.14.3 **普通 app-owned product integration** 实编：native 165/165，零失败/错误/跳过；debug APK SHA256 `e1a2762c0163b38f4533eba77c238da20cedfdd9bb5239b7fa3bef36fdb41c3d`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`，BuildConfig PRODUCT_INTEGRATION=true 而 M2/P7_SYNTHETIC/ORDINARY_ENROLLMENT_REHEARSAL=false。四 canonical assets 与前一签名包一致，测试 fixture 排除静态核对通过；这是 debug APK，不是 release。
- 当前这版签名 companion 回归和公开 unsigned release 实编待下一实际整合版本；不能把上一版 APK 当本版证据。没有连接用户真机、安装该内部包、验证真实 M6 数据或模型网络。真实普通 Android 运行、统一业务闭环、代表 ARM N-03 与 KPB1 production 参数仍待。P7 NO-GO。
