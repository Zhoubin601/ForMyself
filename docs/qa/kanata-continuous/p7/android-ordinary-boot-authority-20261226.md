# P7 普通 Android 启动权限边界修复（2026-12-26）

## 已确认代码缺陷
旧 `main.js` 的恢复探测能够拒绝未确认的存储权限，但返回外层后仍加载旧 settings/Auth store，读取旧密码、校验器及绑定，并可能执行 `enterWithoutUnlock`；其后仍挂载旧 controller。写入屏障关闭并不等于旧数据读取入口被关闭。仅从代码确认该缺陷，未声称真实用户资料已发生泄露或修改。

本次让未确认的 Android 路由直接进入独立阻塞视图，不实例化旧 controller、不加载旧 Auth/preferences，不尝试 legacy 回退。正向确认的 legacy 恢复和已有精确合成 P7 路由保留原流程。签名普通原生演练入口的动态加载失败同样关闭界面，既不重试认证也不偷偷回退。写入保护和既有发行授权不变。

## 证据边界
- 主机入口测试 4/4；既有恢复路由 25/25、权限握手 6/6；两套类型检查、专项 ESLint、实际 Vite build 与 Capacitor sync 均成功。产物实际入口的静态导入图仅含 index、Vue reactivity、Capacitor filesystem、Rolldown runtime；没有旧 Auth 密码 key 或错误文案，没有旧 App/阻塞视图动态模块。这是产物静态核对，不是 WebView 实际执行证据。
- 官方 Android SDK 36 / Gradle 8.14.3 签名普通演练 debug 与 instrumentation 编译、native JUnit 155/155（40 XML，零失败、零跳过）、APK 构建完成。签名应用 SHA-256 `cfe7d42b8358ba96da39274deb985fe9236cac7bccf99b1ccef3a6e2a28ddcf8`，测试包 `86c9fabaff65bb73071debc04c65ad45536ffe70e34ba00aa12fe07b6595e807`；两者签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`，实际内置 schema、preset、mutation catalog 和应用自有 migration driver 资产验证通过。
- 实际正常非演练 debug 与 companion 同样由官方 SDK 编译和组装成功，package 分别为 `com.yubin.formyself` / `com.yubin.formyself.test`，两包签名校验均成功（同上证书）。应用 SHA-256 `7be163610e74d9891c2be324b83db390eb4348c8ed9ef527918163883bf2df50`，测试包 `ff1ef47c506b7046e502ec27ee3195af7944b76ae21393f9803b686d8a6a0752`。
- 未签名正式 release 也组装成功，四项规范资产与演练包一致，静态发行边界验证通过；SHA-256 `94658fa9e2f6eeb171dcc03292a378071223d1c470f4ea208972c05ccdfcecfe`。未签名、未安装、未打开正式发行。
- 新增普通 debug 非演练 instrumentation：仅限签名独占合成 emulator，制造未完成 enrollment marker 与无真实信息的旧密码夹具；实际 MainActivity 应只显示阻塞页，旧外观/Auth mount marker 不应存在，旧资料和 marker 保留，无 HEAD，普通写入仍拒绝。另设独立 CI 用真实正常 debug 包运行该测试。实际签名执行与精确 CI marker 尚未取得。
- 可选 Chromium 主机桥替身实测未运行：环境仅有启动包装器，实际 Chromium 可执行文件缺失；浏览器安装下载不可达。没有将未启动的替身计作 UI 结果。
- 前一 SHA `05e42aa` 的完整 Node 1236/1236 是该 SHA 的实测基线，不能当成这一变更后的全量复测。

## 本地软件模拟器环境阻塞（前一冻结 SHA）
云端无 KVM 的 TCG emulator 在无并行构建、独占资源的第二次有界启动中，90 次检查全部未报告系统启动完成，剩余磁盘稳定为 6365 MiB。启动日志 SHA-256 `36811029009b64595ca96b475bc232834bec34118c002adb049bdf99d694f0ce`；末尾 `ISOLATED_BOOT_WATCHDOG_NO_RUNTIME`。尚未安装 APK，没有执行新建数据库或冷激活 instrumentation，不能算作 App 测试失败或通过。保留冻结 APK，不再盲目重复相同 TCG 启动；使用 CI/其他已授权云端证据继续。

**P7 正式仍 NO-GO。** 本次修复普通启动安全，不启用生产 Auth/SQLite writer、KPB1 生产 profile、真实供应商或真机，不替代既有数据迁移、恢复、改密及代表性 ARM N-03 的验收。
