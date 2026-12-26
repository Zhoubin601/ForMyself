# P7 原生旧库迁移：跨来源页 SQL 读回分组（2026-12-26）

## 真正复现
上一步来源分块不能解决目标库查询结果的聚合大小。以真实 Node SQLite 生成 50 条 44,000 字符记录，分属两个合成加密归档；实际 AES wire 各 1,469,016 bytes（均低于现有 signed 2 MiB 源文件上界），查询 50 条的旧 `{ok:true,value:rows}` JSON 响应为 2,202,492 bytes（超出旧响应上界 2,097,152）。并非内容错误。此为真实主机 SQLite 与现有加密算法构造的独立反例，不等于 Android 运行。

整改保留小 SQL 查询快速响应；仅当固定 catalog 结果超出旧响应时，native 在同一已授权 worker、事务和 fence 下暂存有界行列表，提供独立 UUID query ticket/总行数、逐组 offset 和 count；按约 1 MiB 分组，单行因 JSON 转义可能扩大，单个查询传输组最多 4 MiB，实际 bridge 每块仍不超过 64 KiB。该界限是签名 readback 传输，不是源文件、数据量或生产验收门槛。来源仍 2 MiB/10 页/200 消息。精确字节摘要、UTF-8、规范 Base64、行数和单次 ticket 严格复核；所有组完成后才能释放 query 并继续 SQL。在未完成组时禁止新 SQL、commit、finish；失败取消/撤权、缓冲清零、已传递行引用释放。原始源和权限不改变。

## 实际证据
- 实际官方 build checkout 16/16 Node 专项：来源 4/4、查询 2/2、真实 SQLite 迁移 10/10，其中现有 app-owned migration driver 回归新增合成 52 条记录、两个各 25 条合法加密归档的完整导入与固定 SQL 真读回，强制出现 framed query、原始数据不变、精确表摘要和 seal。该实际 SQL 是主机 SQLite/native 接口替身，不是 Android SQLCipher。ESLint、类型检查、实际 Vite build 与 Capacitor sync 全部完成。
- 官方 SDK36/Gradle8.14.3 实际签名普通演练 debug/instrumentation 构建成功，native 155/155（40 XML、零失败零跳过）。应用 SHA256 `c89cf9efed37dd603ed9046cc415b2e0bb89e1776b9edd5265468cf99e1af63e`，companion `d3c0a82dc9daa4aac74871d46654891b1b7e021ebe54e04e8ec001c9481f14f9`；签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。实际 APK schema/preset/catalog 未改变，app migration driver SHA256 `8b7ccfd84412775907c26f47637c59ff7f73e45c29404899a0cb9e240104d9bf`。
- 实际未签名 release 构建和四资产静态核对成功，driver 同上，SHA256 `f12d0a58169217f4db097db9804f941eaeb63b23aafece0322ec5f141fc6a1f7`。未签名、未安装、未开启发行。
- 尚待 Android 大查询实际签名 UI stage / publish / cold 独立 PID 和精确输出 marker，不能把主机 readback 当成实际 Android。后续独立专项应证明真实大结果 native frame 已结束、原始数据留存、候选发布后独立进程比对持久 HEAD/DB。

**P7 正式仍 NO-GO**。旧库来源和跨页查询传输修复不替代生产规模验收、用户真实 Auth/SQLite、正式恢复与改密及 ARM N-03，不启用发行、不修改 main。
