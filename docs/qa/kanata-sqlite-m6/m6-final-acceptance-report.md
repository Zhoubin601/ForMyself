# KANATA M6 FINAL ACCEPTANCE REPORT (RV-01～RV-04 与终审整改 R1 合拢版)

- **任务编号**：`M6-FINAL-REMEDIATION-R1`（承接 `KANATA-M6-RV-02` 与 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **项目仓库**：`Zhoubin601/ForMyself`
- **执行 Agent**：Neon
- **最终审查人**：GPT-6.2
- **权威冻结验收合同**：`docs/20261129-kanata-sqlite-m6-final-acceptance-contract-v1.md`
- **工作分支 / 隔离工作树**：`m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **历史基线 Commit SHA**：`b633a7d74c9b9b725c57a3396d548a9282dd4455` → RV-02 实现 `363743b9c83c52bea06552b96d1cb35fd57e1f07` / 文档 `089f99c40840579a59a72cee31e1c0f52c5ce3e3`（Run [`47028402948`](https://github.com/Zhoubin601/ForMyself/actions/runs/47028402948)）
- **最终实现 Commit SHA**：`8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e`
- **权威同 SHA CI Run ID**：[`47281014197`](https://github.com/Zhoubin601/ForMyself/actions/runs/47281014197)（**6/6 Jobs `success`**）
- **当前交付结论**：**`READY_FOR_GPT62_FINAL_REVIEW`**（R1 全部 4 项整改缺陷、专项回归与同 SHA 6/6 CI 已全面完成并核验；不得自行签发 `M6 CLOSED`，最终关闭决定由 GPT-6.2 作出）

---

## 一、R1 终审四项整改 + RV-01～RV-04 全闭环总览

| 编号 / 整改项 | 问题背景 | 闭环实现摘要 | 权威验证锚点 | 状态 |
|---|---|---|---|---|
| **R1-1：Native-only Recovery 归档清理（P1）** | `slot = null` 下 `cleanupRetired()` 依赖内存 `stagedRotationArchiveKeys` 或空数组，无法安全确定保留集且可能漏删或虚报成功 | `kanataStore.js#cleanupPasswordRotation()` 使用已验证方向密码通过 `kanataRepository.readPrimaryStrict()` 严格读验权威 Primary/Previous Header、`digest` 与 `identityDigest`（文件存在而 Header 缺失时抛 `KANATA_PRIMARY_HEADER_MISSING`）；逐页调用 `archives.inspectAll()` + `archives.read()` 解密验证保留集后执行 `retireExcept(activeKeys)` 与二次 `readdir` 复核；`masterPasswordRotationCoordinator.js#recover()` 清理失败写入 `FINALIZED + cleanupPending + scope='master-password-rotation-v1'` 并保持 `restoreState.blocked=true` 以允许安全重试。 | `tests/KanataM604MasterPasswordRotation.spec.js` `RV01-05` / `RV01-05b` / `RV01-05c`（真实归档加解密/目录清理路径全 PASS） | **已闭环 PASS** |
| **R1-2：WAL Checkpoint 真实故障与全表逻辑校验和（P1）** | 原摘要仅覆盖部分表首尾字段且 WAL 锁竞争场景依赖 Hook 过滤，缺少独立真实 SQLite 故障对比 | 1) `KanataM6GenerationStore` 实现 `computeFullTableLogicalChecksum()`（`51` 内容表 = `45` 业务 + `5` 派生 + `data_migrations`，按主键排序、`0x00..0x04` 类型前缀流式 SHA-256），另设 `verifySchema005StructureAndJournal()` 独立核验 `sqlite_schema` 全部 `53` 表/触发器/索引/视图及 `schema_migrations`/`schema_migration_applications`（含时间戳日志不混入业务摘要，报告诚实披露边界）；2) 严格拆分 Group A 真实 SQLite 锁竞争 `m604_wal_real_sqlite_checkpoint_faults`（`realBusyTuple=[1,12,12]`、`realIncompleteTuple=[1,14,12]`，零 Hook 欺骗）与 Group B 合成 Hook `m604_wal_checkpoint_crash_consistency`（精确断言命中 Hook/阶段/异常/`prevDb` 与 `prevWal` SHA-256 不变/`sameDekPreserved=true`）。 | `m604_full_table_logical_checksum_and_schema_verification`、`m604_wal_real_sqlite_checkpoint_faults`、`m604_wal_checkpoint_crash_consistency`（API 24/25/33/34 全 PASS） | **已闭环 PASS** |
| **R1-3：Native Transaction Scope Fail-Closed（P1）** | `kind = kanata-master-password-rotation` 读取了 `scopeRes`，但缺少跨层严格 `scope = master-password-rotation-v1` 门禁 | JS（`masterPasswordChange.js`、`masterPasswordRotationCoordinator.js`）、TS（`contracts.d.ts`、`tests/types/contracts.ts#badRotationScope`）与 Native（`KanataDurableTxControl.java`、`KanataM6RestoreBridgePlugin.java`）统一强制校验 `kind` + `scope === 'master-password-rotation-v1'`，对缺失/空/不匹配/未知版本/跨层不一致全 Fail-Closed 且零改动 Head/Generation/DB/归档。 | `tests/KanataM604MasterPasswordRotation.spec.js#SC-01` + `KanataM604PasswordRotationTest#m604_06_transaction_scope_fail_closed`（API 24/25/33/34 全 PASS） | **已闭环 PASS** |
| **R1-4：生物认证历史合并审查与回归（P2）** | 历史提交 `2344cccb` 曾改变生物弹窗与原生权威检查顺序，需核实是否造成阻塞态弹窗或竞态覆盖 | 对比 `2344cccb`、`d9c779cd`、`363743b9`、`8f2dfbe` 后保留 `probeRotationAuthority()` 弹窗前拦截并补强单调尝试序号（`biometricUnlockAttemptSeq`/`biometricChangeAttemptSeq`）、单飞锁、`invalidateBiometricAttempts()`、弹窗后二次 `probeRotationAuthority()` 复核与取消可重试码保护。 | `tests/KanataM604MasterPasswordRotation.spec.js#BIO-01`（7 场景）+ `tests/ProtectedAccess.spec.js`（12/12 PASS） | **已闭环 PASS** |
| **既有 RV-01 / RV-03 / RV-04 复验** | 跨层 `DECISION` 脑裂、100k WebView+Native 全链路、真实历史 Fixture | 全部保持闭环；R1 提交 `8f2dfbe` 另通过 `quiesceWebViewBeforeClose()` 修复 API 33 Chromium WebView `109.0.5414.123` 连续销毁竞态 `SIGSEGV`。 | Vitest **19/19** + `tests/kanataM605CompatAndKdf.test.js` **7/7** + API 33/34 `m604_01`/`m604_02` PASS | **已闭环 PASS** |

---

## 二、M6 全里程碑与冻结边界核查

| 阶段 | 核心能力与状态 |
|---|---|
| **M6-00 / M6-01 / M6-02 / M6-03 (R01–R03)** | 已验收（未重新打开 M6-03 签核文件；Run `47281014197` 全量回归 PASS） |
| **M6-04 / M6-05** | **`READY_FOR_GPT62_FINAL_REVIEW`**（Run `47281014197` 6/6 PASS） |

**不可突破工程边界全项守恒**：
- 普通 APK `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'`；
- Synthetic Release 构建在本地及 CI API 33 / API 34 均强制阻断（`BUILD FAILED in 9s`）；
- Schema 001～005（指纹 `8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a`、53 表 / 50 Footer 表）、KPB1 v1 与 Same-DEK 合同零修改；
- 全程在隔离工作树 `.worktrees/kanata-m6-04-05`（分支 `m6/04-05-completion`）交付，未修改主工作树，未提交任何真实密码/API Key/私人数据，未执行强推、分支合并或自行签发 `M6 CLOSED`。

---

## 三、同 SHA 全量 CI 证据矩阵（Commit `8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e` · Run `47281014197`）

### 3.1 全部 6 个 Jobs 执行记录

| Job 名称 | Job ID | 结果 | 时间窗口 (UTC) | 实测结果摘要 |
|---|---|---|---|---|
| `web` | `144866333708` | **success** | `06:24:03Z → 06:26:22Z` | `eslint` 0 errors（60 既有警告）、`npm test` **827/827**、`vitest` **50 files / 486/486**、`typecheck` 0 errors、`vite build` PASS (`763ms`) |
| `android` | `144866333966` | **success** | `06:24:03Z → 06:29:01Z` | 普通 Debug 单元测试 & 编译 + API 34 Instrumentation（`7` 类、`15 tests: 0 fail, 1 skipped TodoWidgetHarness#launcherFixture`）+ API 34 WebView `113.0.5672.136` Playwright E2E（`passwordChangeColdStartPreservesChat=true`, `apiKeyAfterPasswordChange=true`, `passwordChangeColdStartPreservesVault=true`）PASS |
| `m6-native-legacy-android (24)` | `144866334072` | **success** | `06:24:03Z → 06:32:00Z` | API 24 `native-only`：12 类 **52/52 PASS** (`312.15s`)；100k Native cold `33,873 ms` / warm `32,842 ms` / RSS `161,956 KiB`；真实 WAL 故障 + 51+2 校验和 + Scope PASS；KDF `0x0001` cold `388 ms` |
| `m6-native-legacy-android (25)` | `144866333983` | **success** | `06:24:03Z → 06:35:26Z` | API 25 `native-only`：12 类 **52/52 PASS** (`492.944s`)；100k Native cold `42,173 ms` / warm `40,806 ms` / RSS `176,404 KiB`；真实 WAL 故障 + 51+2 校验和 + Scope PASS；KDF `0x0001` cold `757 ms` |
| `m6-synthetic-android (33)` | `144866334133` | **success** | `06:24:03Z → 06:49:32Z` | API 33 `full`：23 类 **92/92 PASS** (`1,240.215s`) + Release 阻断 (`BUILD FAILED in 9s`) PASS；WebView+Native 100k cold `39,255 ms` / warm `38,815 ms`（Android `293,756 KiB`, WebView Renderer `218,404 KiB`）；RV-01 E2E & RV-02 真实/合成 WAL PASS |
| `m6-synthetic-android (34)` | `144866333873` | **success** | `06:24:04Z → 07:02:32Z` | API 34 `full`：23 类 **92/92 PASS** (`2,067.799s`) + Release 阻断 (`BUILD FAILED in 9s`) PASS；WebView+Native 100k cold `52,045 ms` / warm `52,256 ms`（Android `326,060 KiB`, WebView Renderer `238,532 KiB`）；RV-01 E2E & RV-02 真实/合成 WAL PASS |

### 3.2 全部 5 份 CI Artifacts 清单（Run `47281014197` · 到期时间：`2027-03-04T06:24:01Z`）

| Artifact 名称 | Artifact ID | 大小 (Bytes) | SHA-256 Digest |
|---|---|---|---|
| `android-test-reports` | `15815193104` | `15,339,947` | `sha256:c417532bbe7fca3acc75ea6f0d3fb808ba1ffe491a1332deebc3aa631bc3baf5` |
| `m6-native-api24-reports` | `15814819142` | `163,457` | `sha256:095b1f5c3a02f4246bc68f938bcbcecdae0c0448d0189fd4171720445c3b7236` |
| `m6-native-api25-reports` | `15816403247` | `165,855` | `sha256:2d69bea82987724505e3d6d7021fd9bd48cdf98a2cf1d5e39f3960f1c1a6e0b2` |
| `m6-synthetic-api33-reports` | `15816631691` | `1,452,163` | `sha256:eb2e25c533c992b61e6f3400bda1a084b4180ef24481802d85262185b9ccfda6` |
| `m6-synthetic-api34-reports` | `15816553683` | `1,440,186` | `sha256:717ba0f4562703d8840bf640e7343dce43c76a8f50e97abd559fb7ef831c0071` |

### 3.3 中间 CI 失败与修复过程透明记录

- **Run [`47270864115`](https://github.com/Zhoubin601/ForMyself/actions/runs/47270864115)（Commit `99f1b23f`，结论 `cancelled`）**：`web` 与 `android` PASS，API 24/25/33 检出新增测例 `m604_full_table_logical_checksum_and_schema_verification` 对 Schema 005 表的合成 SQL 变更违反触发器 `KANATA_MESSAGE_REVISION_REQUIRED`、引用不存在列 `memories.summary` 等问题；由 `fd965300` 按 Schema 005 真实触发器与列名修复后先在 `node --input-type=module` 实库验证通过。
- **Run [`47275035118`](https://github.com/Zhoubin601/ForMyself/actions/runs/47275035118)（Commit `fd965300`，结论 `failure`）**：`web`、`android`、API 24 (`52/52`)、API 25 (`52/52`)、API 34 (`92/92`) 全绿；API 33 在 `m604_01` 第 3 个 `ActivityScenario.close()` 触发 WebView `109.0.5414.123` 销毁期竞态 `SIGSEGV`（`libmonochrome_64.so!Java_J_N_MayS5i9E` / Capacitor `Handler on a dead thread`）。由 `8f2dfbe` 新增 `quiesceWebViewBeforeClose()` 后在 Run `47281014197` 一次性取得 **6/6 Jobs `success`**。

---

## 四、已知限制、透明披露与待 GPT-6.2 最终裁决

1. **全表逻辑校验和精确口径（R1 披露）**：`computeFullTableLogicalChecksum()` 确定性逐行计算 **51 张内容表**（45 张业务表 + 5 张派生表 + `data_migrations`）的 SHA-256；含时间戳的迁移日志表 `schema_migrations` 与 `schema_migration_applications` 以及全部 **53 张表**结构、触发器、索引与视图由 `verifySchema005StructureAndJournal()` 独立验证。
2. **API 24 / 25 WebView 52 平台限制**：运行 12 个纯 Native 测试类（**52/52 PASS**, `0 skipped`），WebView Bridge E2E（含 RV-01/RV-03 真机类）在 API 33 / 34 全量实测 PASS（**92/92 PASS**, `0 skipped`）。
3. **普通 `android` Instrumentation 唯一跳过项**：`TodoWidgetHarness#launcherFixture` 在常规套件中被显式跳过（`15 tests: 0 fail, 1 skipped`），属于既定 Launcher Widget Fixture 约束，已在报告与 JSON 诚实列出。
4. **RV-03 JS 归档页规模 & RV-04 `v4` 缺口 & 物理断电**：真机 `m604_02` 保持 Native SQLite `100,000` 条消息 + JS `200` 页加密归档（`10,050` JS 消息）+ `20` Vault + Auth；Git 历史从未存在 `FULL_BACKUP_VERSION = 4`；物理拔电池掉电不在模拟器 CI 范围内。
5. **待签发状态**：当前状态严格标记为 **`READY_FOR_GPT62_FINAL_REVIEW`**，仅待 GPT-6.2 终审裁决 `M6 CLOSED`。
