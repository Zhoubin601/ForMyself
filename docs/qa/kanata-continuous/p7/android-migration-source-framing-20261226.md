# P7 原生旧库迁移：签名来源分块传输（2026-12-26）

## 问题与整改
应用自有离线 WebView 迁移 driver 原先通过一个 JavascriptInterface JSON 响应返回已经认证的来源 JSON 文本，再次 JSON 转义可能把合法来源放大超过响应上界。实测合成约 1.4 MB 的转义密集 UTF-8 JSON 本身低于 2 MiB，旧嵌套响应却超过 2 MiB；不是源文件损坏，而是传输格式不一致。

整改不扩大已存在的签名来源 2 MiB/10 页/200 条限制，不变动原始资料、验收门槛、源指纹或者 SQL catalog。原生 worker 持有单一已认证临时来源字节缓冲，使用一次性 UUID ticket、严格按序的 64 KiB 以内块、实际字节长度和 SHA-256 核验；来源仍由 native pin/fence 验证。JS 按字节精确重组，UTF-8 fatal 解码、规范 Base64、长度、请求 key、offset 和 digest 校验，完整后关闭，失败取消并保持原生撤权。原生缓冲/分片及 JS Uint8Array 均清零，且不通过 WebView 返回密码、路径、authority 或任意 SQL；不增加持久化明文。

## 证据
- 正式源代码实际专项 14/14：4 个 framing 正负例（含旧响应溢出、超界、错 offset/摘要/长度、非规范 Base64、非法 UTF-8、不同 archive key），10 个真实主机 SQLite 迁移专项（守恒、回滚、续接、源 revision 拒绝、固定 catalog、精确封存）。ESLint、两套类型检查、Web build、Capacitor sync 成功。
- 官方 SDK36/Gradle8.14.3 签名普通演练 debug、instrumentation 编译和 APK 构建成功，native JUnit 155/155（40 XML、零失败零跳过）。应用 SHA256 `d4cf3321236accc2f90cfd8ae976c1e5d83be2ac50a93d6951c7e8f2ded2c99c`，companion `9c625d6c1112b64c2ff234306ae134628dde382fe09948e64ec6e36aa2445d46`，证书同 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。
- 未签名 release 实际组装，SHA256 `4d8ebaab808f0931b0eaad1a580c4b1c7814812b6489edd30d34dcd754a5c1c5`。签名和 unsigned release 的 schema/preset/canonical SQL catalog 均与上阶段一致；应用自有 driver 新 SHA256 `4e55475491b9d5e1f5ef426a03d9d0da62a7469f87ad019327bed307659cd212`，二者比对通过。未签名、未装 release、更未开放生产权。

## 尚待核验
实际 Android WebView/SQLCipher 签名迁移运行尚待 CI。分块仅解决已认证来源单次复杂 JSON 的传输问题，不代表生产 100k 容量。固定 SQL 的验证查询也可能跨多个合法源页，因此单次查询响应的聚合大小仍须单独验证；不能把本次源 framing 当作所有大结果已通过。P7 正式仍 NO-GO，代表性 ARM N-03、真实生产 Auth/SQLite writer、正式恢复改密及统一验收仍需证据。
