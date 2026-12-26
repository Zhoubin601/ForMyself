# P7 真 Android 合成大查询验收链（2026-12-26）

## 独立验收设计
为前一版跨页 SQL 结果传输修复提供实际原生运行入口。新增只属于签名测试 companion 的可重建合成加密 fixture：2 条 active、50 条 archive，两个独立 25 条的归档页，消息均为虚构长文本。用已有 messageArchiveRepository/legacy 加密格式生成真实 wire；不是用户资料。两个 encrypted page 各 1,481,920 与 1,481,196 bytes，均小于既有 2 MiB signed 单源边界。合计查询能触发原生 query framing。真实测试在专用 API34 x86_64 emulator 上运行普通签名演练包：原生错误/正确密码、未发表 candidate、精确 app PID 的 P7_MIGRATION_QUERY_FRAMED_READBACK rows=50、独立 publish、第三进程 cold 重新认证、source/receipt/HEAD/DB digest 一致。仅固定过程计数，不记录正文。现有 55/105 条 fixture 保持默认生成行为；不增加真实资料处理或发行权限。

## 实际完整回归与构建
- **Node 1245/1245**，395.025s，零失败、取消、跳过。**Vue/Vitest 903/903**，43.00s。类型检查两套、专项 Lint、实际 Vite build 和 Capacitor sync 均通过。
- 真实 SDK36 / Gradle8.14.3 签名普通 debug、instrumentation 编译及 APK 组装通过，native JUnit 155/155（40 XML，零失败和跳过）。应用 SHA256 `d5dde5f8d51c10fa8507545729536a1a8a532bc9c469ff82f799e0670ae3c1d3`，companion `9d892d3a1f93247865b03dcf70b58529295b1d694717508210b7c52e857a7d1c`；签名证书与上一版本一致 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。
- 实际 APK ZIP 核对：3,238,335 byte 大查询夹具只出现于 companion（唯一成员），SHA256 `2f51865045028f5d9966ee66bbd08753870f110947c7eb11d8ee1bf1f6e67fbb`；普通签名 app 未含该成员。静态解包核查 active2、archived50、两个单独有界加密 wire 大小与生成证据一致。
- 未签名 release 实际组装，SHA256 `6d973479126d7f7e0af5bf1908639338857280a27844ae66c2227ccfe5d5ac0a`；schema/preset/catalog 和 app driver 四资产与 debug 一致，driver `8b7ccfd84412775907c26f47637c59ff7f73e45c29404899a0cb9e240104d9bf`，静态 release 夹具排除通过，未签名或安装。
- 专用实际 Android CI 已编写和签名测试源实际编译，脚本语法及 YAML 解析通过；尚未取得实际 Android 三阶段输出，不能把 APK 生成或 host tests 当成运行 PASS。

仍保留原有 signed 2 MiB/10 页/200 消息、写入屏障、源文件 pin 和正式发行 veto。此测试只为大查询边界提供强证据，不代表十万条生产迁移完成、不替代真实 ARM N-03 或其它 P7 正式业务场景。正式 P7 仍 NO-GO。
