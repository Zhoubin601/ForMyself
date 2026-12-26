# P7 Android 正式内部产品目录接入与大规模旧库头部修正

非验收报告。产品 SQLite session 已使用原来固定 SQL catalog 的目录业务：创建世界、按版本重命名世界/会话、读取现行角色卡与世界角色、加入角色、创建群聊。共用 SQLite 视图新增直接功能入口；每次操作仍需当前实际 Auth/HEAD/dataset/排空 writer 原生租约，事务内核对范围和版本。没有 renderer 自由 SQL、旧库 fallback 或自动重发不确定创建。正式 app 自身角色卡导入和其他产品业务仍需接入。

十万条迁移的一个真实硬阻塞：上一产品候选虽然允许 100,000 消息与 2,500 页，但所有源文件仍被 2 MiB 加密文件限制拒绝，典型 2,000 页 descriptor 头部本身约 11 MiB。现在仅 product 主文件采用 32 MiB 加密/24 MiB 明文的有界原生 header profile，64 KiB 分块与 digest/长度确认保持。每个档案文件、签名 rehearsal、SQL query/execute 的旧界限不变。此改动不是降低验收门槛，真实 100,000 条迁移、峰值和耗时仍必须测试。

- Node 16/16（包括 M5 原有迁移及 10+ MiB 合成 100k descriptor 级精确头部传输；非 Android 迁移成功）。
- Vue 12/12（真实共用产品 UI/DTO 的创建、重命名、加入角色 host 测试，不是 Android runtime）；typecheck/lint 通过；原生 165/165、真实 SDK product app 与 instrumentation 实编，canonical 四项资产及签名核对。
- 同一产品 CI 的迁移、改密后增加实际 UI 造新世界、改名、独立冷进程对照相同 ID 与名字，待运行。产品 105 条 fixture 仍只属于测试 APK，未混入 app。
- Product app: d42fbc51a1d3f81310b90b18959846a0fad1b31223bbb96fe9387032bac8a344; product test: bafbcfbaa76ee5280e0e3896154e8707f86954837922972a1c4fbaa140bc418e.
- App 自有 migration driver SHA256: 52a10da9a8553949548616dd653e85fb00349912366a7789593984abe03d83f3.
- 先前改密 commit 42f13f6 独立 signed debug 165/165、两份 APK static checks 与默认未签名 release 成功（release ef9bf6d33bf906eea5c232a433979ba351d426df599fd53a5b158bcc6e77ca8d，product flag false）。本次 signed/release 另需同源核对。
- 代表性 ARM N-03、production KPB1 0x0001、真实 Android 业务验证仍无通过证据；P7 NO-GO，未公开发行也未并 main。
