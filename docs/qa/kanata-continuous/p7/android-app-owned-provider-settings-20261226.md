# P7 应用自身原生模型配置（2026-12-26）

普通 product integration 现有共享聊天入口可在原生已认证、前台、无进行中/待核对发送时打开模型设置。Android 原生窗口输入 HTTPS endpoint、model 和 API Key，页面不接收 key。复用现有 AndroidKeyStore NativeBiometric fixed slot 随机 IV AES/GCM frame、opaque credentialRef 和正常 provider config revision；真实产品 native worker 以 authenticated generation、stable lock 和 Auth scope 保护配对更新。旧/新加密 frame 与 config 以 authenticated intent 持久化后按序更新，核对 exact readback 后才移除 intent；中断时 provider 拒绝调用，下一次明确原生认证的配置操作只在旧/新精确状态内收敛，不猜测覆盖。修改 prefs 后原会话撤销、重新原生认证。无自动网络调用、密钥明文或旧存储回退。

- Node scoped 73/73，Vue25/25，ESLint、两套 typecheck、实际 Vite/Cap sync 通过。
- 官方 SDK36 实际 product app + asset-free product instrumentation 构建、native165/165，零失败/错误/跳过。Product debug SHA256 `1da47d72c2c094512fda3be83660b8f5c24e1cd76e1ea07de14c6aa13e6cfebb`，product instrumentation `b47122fc3ac7574e756adebf8ace8dab5349d44d25b7bf35309b4663e983b080`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`；canonical assets 对齐、product instrumentation assets 0；公开 release 与 signed regression 待下一整合候选实编。
- 同一真实 product 首次建库/独立冷进程 lane 增加 cold 阶段原生模型配置，使用纯合成 credential 和 example.test，不发送消息、不调用外网，native frame 实际读回验证与原 Auth 再认证，原消息仍唯一。Instrumentation 已编译；CI 未开始执行，实际 Android runtime 尚待。

旧库正式迁移、正式恢复/改密、其他业务入口与真实运行证据仍需完成；公开 release 不开放，P7 NO-GO。
