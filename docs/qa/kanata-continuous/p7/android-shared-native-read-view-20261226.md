# P7 现有 SQLite 产品视图接入签名原生只读会话（2026-12-26）

## 软件候选
不另写一套聊天列表。将原有 KanataP7SqliteView 的世界、会话、近期消息读取绑定到现有原生 session DTO：原生密码窗口、授权 receipt/epoch、复合 world/conversation scope、有限 preview，锁定、后台、原生拒绝立即清空旧视图，异步旧答复不复活新会话；读操作串行且先核验当前 UI scope，原生 transport 仍独立核验。未确认 Auth、恢复状态、旧资料和正式写入不回退到 legacy。仅有 native 读绑定时不呈现发送或摘要功能；截断内容、部分消息明确显示为预览。

签名普通演练包增加显式共享视图入口 p7NativeSharedRead=1，依赖既有 Android 签名 bridge 正向注册，普通 release 未注册，URL 参数不能凭空打开 native 权限。界面没有旧 Auth/settings store、不加载 legacy 文件，主动 revoke 后须新原生密码认证。正式生产写入、真实模型网络和发行 authority 未开放。

## 实际证据
- Node 51/51（原生 session/boot scoped），Vue 39/39（含3个新的实际共享 Vue component + native DTO 替身案例：认证前不读、世界/会话/消息预览、跨生命周期清除、陈旧 scope 拒绝、原生拒绝不自动试；既有 shared send/summary、启动权限不退回），无失败。两套 typecheck，源码 ESLint 无错误（新组件格式 warning 已修并重验清零），实际 Vite build / Capacitor sync 成功。
- 真 SDK36/Gradle8.14.3 signed ordinary debug + instrumentation 构建通过，native 155/155（40 XML，零失败零跳过）。APK SHA256 应用 `fa2fcb54da1ed6a7b98f68dee17df4c32025340f74324de35f6e905a9e5c9a69`，companion `2358878ead342f422b16675775047711d4a23daccb005d3e2d20a4e4cc076c7f`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。
- 实际 Vite built 入口静态图只含 index、Vue reactivity、Capacitor filesystem、Rolldown runtime；没有旧 Auth key/错误文案、旧 App 或新的共享 native view 的未条件静态导入。新的 view chunk 确实存在 `KanataP7NativeSharedReadView-CI6CvY_F.js`。这是静态产物证据，不是浏览器或 Android 运行。
- 未签名 release 实际组装 SHA256 `8f1491603acc7e959b720cc1611ed4c02872e735328abbadb42053b729394110`，与 signed app 的四 canonical assets 一致，app-owned migration driver `ae97986ccaf1475483c6795aafaab75b3c6785ce192014cbed3e1432829f69ca`；静态发行夹具排除通过，未签名、安装或激活。
- 现有签名 105 条旧库迁移启用后的独立 cold Android test 新增共享视图验收：先从原生受控实际 SQLite 精确读取已知合成消息 ID/内容，重新原生登录现有产品视图，选择同一世界/会话，读取同一 ID/内容，不显示发送入口，主动锁定清除界面，固定 marker ordinaryAppLegacyActivationSharedRead=true；现有 CI script 必须取得该 marker。仅实际 instrumentation 编译，尚未收到 Android runtime 证据。

## 下一步
原生产品入口至今只在签名验收身份存在；共享 read-only UI 是复用产品路线而不是正式 writer。需为源消息增加原生预留 ID/一用票据、实际提交后精确核对，避免网络或进程失联后重复发送，再接真实配置、正式账户与生命周期。上一个完整 Node1245/1245/Vue903/903 属于 8d78c42，并非这次全量复测。正式 P7 仍 NO-GO，不降低门槛、不碰用户资料、0x0001 或 main。
