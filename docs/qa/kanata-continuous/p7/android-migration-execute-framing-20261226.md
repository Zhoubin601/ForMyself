# P7 签名旧库迁移：复杂字段的固定 SQL 写入传输（2026-12-26）

## 实际缺陷与修复
通过已有 archive 加密格式及实际 kanataMigrationMessageCommands 对一条虚构消息扩展字段进行映射：plain 1,400,732 bytes、encrypted wire 1,867,672 bytes，合法低于现有 2 MiB signed 单源限制；由于未知扩展进入 extensions_json 后再次转义，旧 execute 请求竟达 2,800,354 bytes，超过 JS interface 2 MiB 输入限制。此前来源及查询结果 framing 并不能处理这个反例。

保留普通小写入原快通道；只对过大且已经固定 catalog 绑定的单一 write 发起独立有界参数传输。Native 在分配前要求实际事务、固定 write ID（不接受 DDL、query 或任意 SQL）；单个规范化参数 frame 最多 4 MiB（不是单源容量或生产门槛）、实际 bridge 块 64 KiB，一次性 UUID ticket，offset、长度、规范 Base64、完整 SHA256 和 strict UTF8/JSON array 检验。完整后仅执行一次既有固定 catalog SQL，原 arity、类型、owner/fence 和事务检查保持。传输未结束禁止新 SQL/commit；失败撤权/取消/清零，执行阶段不持有传输 monitor。原始资料和现有 2 MiB/10 页/200 消息 signed 源限制保持。

## 实际证据
- 正式 source checkout 专项 **18/18**：来源4/4、查询2/2、execute2/2、真实主机 SQLite 迁移10/10（实际 app driver native 接口替身还完成了 52 条大查询与 3 条含上述复杂扩展的完整迁移，强制 framed execute 和 framed readback，完整 digest、封存和原源不变）。ESLint、类型检查、Vite build、Capacitor sync 通过。上一步完整 Node1245/1245及组件903/903属于 8d78c42，非本轮全量结果。
- 官方 SDK36 / Gradle8.14.3 signed 普通演练 app/instrumentation 构建成功，native JUnit 155/155（40 XML、零失败零跳过）。实际 APK SHA256 应用 `5fff4cb9e891b4357e98d809961b8987067f4e826287641dfe4e2da7ae9d0f19`，companion `7c2e8b2cd7fd6f34a260bfb99a8b5c0fc967b6b8ad2875a3e2bc34a7f4ea1235`，证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。
- 实际 APK ZIP 检查两种夹具均仅在签名测试 companion：52 条查询夹具 3,238,335 bytes，两个 archive wire 1,481,920/1,481,196，SHA `a80baf0e8d5b11fd0c3186a23af1c9f99809761346a371b93dd8224cb187be52`；复杂写入 3 条夹具 2,125,122 bytes，单 archive wire 1,867,800，SHA `09bd87431d0958cb9010f68a71e47983263d33038d40401f95ac2beb965e3249`。普通 app 不含两成员。
- 未签名 release 实际组装 SHA `29e767c50788450d685ef51274a5427ac12df56995ad19c37214a21404a06106`，静态夹具排除及四项 canonical asset 验证通过，app-owned driver 新摘要 `ae97986ccaf1475483c6795aafaab75b3c6785ce192014cbed3e1432829f69ca`；其余 schema/preset/SQL catalog 保持不变。未签名、未安装、未打开正式发行。
- 专用真实 Android CI 改为 query / write 两个独立隔离 lane；实际三个过程需验证固定 PID 的 50 行查询或 1 行 framed execute + 3 行 readback，严格 source/receipt/HEAD/DB 守恒。两个 signed test 源已实际编译，CI 运行尚未确认。

此证据只修复传输缺陷、提升隔离候选可靠性；不降低门槛、不中途删除旧资料、不启用生产 Auth/SQLite 权限和 KPB1 0x0001，不替代 ARM N-03 与统一 P7 全场景，**P7 正式仍 NO-GO**。
