# P7 共享发送：原生持久化恢复记录（2026-12-26）

同一共享产品 composer 和 native 预留/提交协议继续使用。将原 renderer localStorage 提示替换为原生认证恢复记录：固定 noBackup 路径、HMAC 认证、安装标识/HEAD/代际/数据集与精确消息 ID 绑定、限长规范化、文件身份和 NOFOLLOW 检查、控制锁、原子持久化及读回；先记录再进行既有锁保护的 SQL 写入，仅在精确原生正向读回后清除。没有正文、密码、SQL 密钥或新写入权限。重载首次无 renderer 记录，重新原生认证后读取未核对状态；不能自动重发或覆盖既有记录。无真正模型调用。

- Node 55/55、Vue 专项 13/13，ESLint、类型检查、实际 Vite/Capacitor 同步成功。
- 官方 SDK36 / Gradle8.14.3 实际编译普通签名 app、instrumentation 和 JUnit，native 160/160，失败/错误/跳过均为 0。两 APK 真实构建 SHA256：app `8a6a172aa37f58d9ad02e92869c4bbae13d77b53c08e29a8b35454f459883b13`，companion `f8325b316e228247f21a6c68d620f0831f4dc2e46c71adeaf43825ee6ffadf58`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。
- 已纠正 Android Os.unlink API 不存在，以及 host JSONObject stub 导致的两个单测错误；Map 纯验证与 Android JSON 层使用同一校验，非伪造 Android HMAC 运行证据。
- 未签名 release 组装 `453cbad0034de8f23841cafb013b458305122b33ce6031bff8b0db9c9b781b3b`；四 canonical assets 与 signed app 一致，夹具隔离静态检查通过，未签名未安装。
- 既有签名大迁移/source lane 真实 instrumentation 更新：真实 SQL commit 后丢回执，页面重载无 localStorage hint；新原生认证恢复同一 ID，精确核对，独立冷进程验证 106 条、新源仅一次。脚本和 instrumentation 已编译，未取得实际 Android 运行 marker。

P7 仍 NO-GO；正式 provider、普通发行 Auth/活动存储权限、正式恢复改密、统一业务验收及真机 ARM N-03 未完成。不把 signed 候选当真实发行。
