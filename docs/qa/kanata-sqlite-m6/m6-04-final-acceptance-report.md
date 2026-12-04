# Kanata M6-04 最终验收报告（M6-04 / RV-01～RV-03 / 终审整改 R1 版）

- **任务编号**：`M6-FINAL-REMEDIATION-R1`（承接 `KANATA-M6-RV-02` 与 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **阶段范围**：M6-04（主密码与本地 KEK 封装轮换、Same-DEK 不变式、Native-only 归档安全清理、WAL 真实故障与全表逻辑校验和、Native Transaction Scope Fail-Closed、生物认证竞态防护、端到端 100k 全链路基准）
- **最终实现 Commit SHA**：`8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e`（R0/RV-02 实现基线：`363743b9c83c52bea06552b96d1cb35fd57e1f07`，R0 文档基线：`089f99c40840579a59a72cee31e1c0f52c5ce3e3`）
- **权威同 SHA CI Run ID**：[`47281014197`](https://github.com/Zhoubin601/ForMyself/actions/runs/47281014197)（**6/6 Jobs `success`**；历史 RV-02 Run：[`47028402948`](https://github.com/Zhoubin601/ForMyself/actions/runs/47028402948)）
- **开发分支 / 工作树**：`m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **执行 Agent**：Neon
- **最终审查人**：GPT-6.2
- **当前状态**：`READY_FOR_GPT62_FINAL_REVIEW`（全部 R1 整改项、回归测试与同 SHA 6/6 CI 已闭环；M6 CLOSED 仅由 GPT-6.2 最终裁决）

---

## 一、核心不变式与 R1 整改闭环总览

| 验收维度 | 合同 / 整改要求 | 实际实现与 Run `47281014197` 实测证据 | 结论 |
|---|---|---|---|
| **Same-DEK 不变式** | 仅轮换本地 KEK 封装，禁止 SQLCipher `rekey`、禁止更换 DEK、禁止修改 Schema 001～005 | `KanataKeyEnvelope.rewrap()` + `KanataM6GenerationStore.stageSameDekRewrapGeneration()`：先解封原 32B DEK、隔离 `.wal-stage` 检查点生成干净 target DB、用新 KEK 封装同一 DEK，校验 `DEK_before == DEK_after` 与目标 `dbSha256` / 逻辑校验和一致，负向校验旧密码无法解封新 envelope（API 24/25/33/34 `m604_01` 全通过）。 | **PASS** |
| **Native-only Recovery 归档安全清理（R1 Item 1）** | `slot = null`（或 `nativeRecoveryPlaceholder`）下 `cleanupRetired()` 禁止依赖内存 `stagedRotationArchiveKeys` 或空数组删文件；须独立读验权威 Primary/Previous Header 与全部归档页后再按 `retireExcept` 严格清理并重新枚举目录，清理失败不得吞错 | 1) `kanataStore.js#cleanupPasswordRotation()` 使用已验证方向密码经 `kanataRepository.readPrimaryStrict(activePassword)` 读取 Primary/Previous Header（缺失且 `hasAnyCanonicalCopy()` 或 `archives.hasAnyFiles()` 为真时抛 `KANATA_PRIMARY_HEADER_MISSING`），校验 `validateKanataData()`、`digest` 与 `identityDigest`；2) 先调用 `archives.inspectAll(activeDescriptors)` 与分批 `archives.read(page, activePassword, page)` 逐页解密验证保留集，全部成功后再调用 `repository.retireArchives(activeKeys)` -> `messageArchiveRepository.retireExcept(activeKeys)` 清理旧世代与无引用残留并二次 `readdir` 复核目录精确等于保留集；3) `masterPasswordRotationCoordinator.js#recover()` 清理失败时不吞错，写入 `FINALIZED + cleanupPending=true + scope='master-password-rotation-v1'` 控制记录并保持 `restoreState.blocked=true`，抛 `ROTATION_CLEANUP_FAILED` 以支持安全重试；4) Vitest `RV01-05` / `RV01-05b` / `RV01-05c` 真加密文件实测全 PASS。 | **PASS** |
| **RV-02 WAL Checkpoint 与全表逻辑校验和（R1 Item 2）** | 区分真实 SQLite WAL 故障与 Hook 合成注入；覆盖 Schema 005 业务表确定性全表校验并精确披露边界；不原位修改 Previous DB/WAL | 1) `KanataM6GenerationStore` 实现 `computeFullTableLogicalChecksum()`（`LOGICAL_CHECKSUM_SCOPE = "schema-005-full:45-business+5-derived+data_migrations(51-tables;excluding-schema-journal-timestamps)"`），按主键确定性排序与 `0x00..0x04` 无歧义类型前缀对 **51 张内容表**逐行计算 SHA-256；另设 `verifySchema005StructureAndJournal()` 独立验证 `sqlite_schema` 全部 **53 张表**、索引/触发器/视图及 `schema_migrations` (`1..5`) / `schema_migration_applications` (`1..5`)；2) 故障测试拆分 Group A 真实 SQLite 锁竞争故障（`m604_wal_real_sqlite_checkpoint_faults`：真实 `busy=[1,12,12]` 与 `incomplete=[1,14,12]`，禁用 `filterCheckpointResult` 伪造）与 Group B 合成故障（`m604_wal_checkpoint_crash_consistency`：`WalCheckpointTestHook` 严格断言命中阶段/异常码/Prev DB & WAL SHA-256 不变/`sameDekPreserved=true`），API 24/25/33/34 全通过。 | **PASS** |
| **Native Transaction Scope Fail-Closed（R1 Item 3）** | 对 `kind = kanata-master-password-rotation` 严格校验 `scope = master-password-rotation-v1`，缺失/空/不匹配/未知版本/跨层不一致全 Fail-Closed | 1) JS `masterPasswordChange.js`（`NATIVE_ROTATION_TX_SCOPE = 'master-password-rotation-v1'`）、`contracts.d.ts` 与 `tests/types/contracts.ts`（含 `badRotationScope` 负向样例）；2) Native `KanataDurableTxControl.java`（`isValidScopeForKind`、`requireValidTransactionScope`、`probe()` 置为 `BLOCKED_CORRUPT_OR_UNKNOWN / TX_CONTROL_SCOPE_INVALID`、`compareAndSetTransition` 入口守卫）及 `KanataM6RestoreBridgePlugin.java` 全轮换方法入口严格校验；3) Vitest `SC-01` + API 24/25/33/34 `KanataM604PasswordRotationTest#m604_06_transaction_scope_fail_closed` 实测 `["OMIT_SCOPE","EMPTY_SCOPE","MISMATCH_SCOPE","UNKNOWN_VERSION_SCOPE"]` 全部拒绝且 Head/Generation/DB/Archive 零修改。 | **PASS** |
| **生物认证历史合并审查与回归（R1 Item 4）** | 对比 `2344cccb`、`d9c779cd`、`363743b9`，分析调用顺序变更并补齐 7 场景回归 | 审查确认 `2344cccb` 曾提前并发调用 `secureCredentials.getMasterPassword()` 导致阻塞/轮换态仍可能弹生物窗；`d9c779cd`/`363743b9` 已正确改回弹窗前 `probeRotationAuthority()` 门禁。R1 在 `src/stores/auth.js` 进一步保留该门禁并新增 `biometricUnlockAttemptSeq` / `biometricChangeAttemptSeq` 单调序号、`activeBiometricUnlockSeq` / `activeBiometricChangeSeq` 单飞互斥、`invalidateBiometricAttempts()`、弹窗后二次 `postAuthority = await probeRotationAuthority()` 复核及取消可重试码保护；Vitest `BIO-01`（7 场景）+ `ProtectedAccess.spec.js`（12/12）全 PASS。 | **PASS** |
| **跨层 DECISION 脑裂修复与统一门禁** | Native `DECISION(target)` 不可逆且无认证/范围前门禁绕过；独立写入通道 + API Key 保护 | RV-01 全链路在 Run `47281014197` 复验 PASS（API 33/34 `m604_01`、Android Job `144866333966` Playwright E2E `passwordChangeColdStartPreservesChat=true`、`apiKeyAfterPasswordChange=true`、`passwordChangeColdStartPreservesVault=true`）。 | **PASS** |

---

## 二、R1 核心整改细节与实测证据（Run `47281014197` · `8f2dfbe`）

### 2.1 WAL 真实故障 vs 合成注入与 51+2 表逻辑校验和（API 24/25/33/34 全 PASS）

1. **全表逻辑校验和精确覆盖口径**：
   - **内容数据校验和（`computeFullTableLogicalChecksum()`）**：覆盖 Schema 005 全部 **51 张内容表**（45 张业务表 + 5 张派生表 `archived_message_marks` / `world_events` / `world_snapshots` / `entity_vectors` / `effect_array_order` + `data_migrations`），使用 `LOGICAL_CHECKSUM_SCOPE = "schema-005-full:45-business+5-derived+data_migrations(51-tables;excluding-schema-journal-timestamps)"`。
   - **Schema DDL 与迁移日志独立校验（`verifySchema005StructureAndJournal()`）**：`schema_migrations` 与 `schema_migration_applications` 包含非确定性迁移安装时间（`applied_at`），故不直接混入内容 SHA-256，而是通过 `sqlite_schema` 验证全部 **53 张表**、索引/触发器/视图集合生成 `schemaDigestHex`，并校验迁移版本 `1..5` 记录完整存在。
   - **Schema 005 约束真实变体验证**：`m604_full_table_logical_checksum_and_schema_verification` 验证消息修改遵守 `messages_edit_revision` 触发器（`revision = revision + 1`）、`memories.content`、`data_migrations.imported_count`、`relationships.trust/revision` 与 `world_effects` 触发链（`effect_array_order` / `entity_ids`）每项变更均必然翻转摘要，在 API 24 / 25 / 33 / 34 全通过。
2. **WAL Fault 分组对比（Run `47281014197` 结构化 logcat 一致通过）**：
   - **Group A — 真实 SQLite 故障（`m604_wal_real_sqlite_checkpoint_faults`，零 `filterCheckpointResult` 拦截）**：
     - 真实 WAL Busy：独立连接开启写锁使 `PRAGMA wal_checkpoint(TRUNCATE)` 返回 `busy=1, logFrames=12, checkpointedFrames=12`（`realBusyTuple=[1,12,12]`），系统抛出 `WAL_CHECKPOINT_BUSY`；
     - 真实 WAL Incomplete：独立只读事务持老快照阻止尾部页截断，返回 `busy=1, logFrames=14, checkpointedFrames=12`（`realIncompleteTuple=[1,14,12]`），系统抛出 `WAL_CHECKPOINT_INCOMPLETE`；
     - 两条均有 `sameDekPreserved=true` 且 Previous Generation 原始 DB / WAL SHA-256 完全不变。
   - **Group B — 合成故障注入（`m604_wal_checkpoint_crash_consistency`）**：
     - 通过 `KanataM6GenerationStore.WalCheckpointTestHook` 注入 `SYNTHETIC_WAL_CHECKPOINT_BUSY`、`SYNTHETIC_WAL_CHECKPOINT_INCOMPLETE`、`WAL_POST_CKPT_CRASH`、`BEFORE_PREPARED_RECORD` 及 `:m6worker` 真实 `SIGKILL`，每条明确断言触发 Hook、预期阶段、抛出异常码与 `prevDb` / `prevWal` SHA-256 零篡改；恢复与目标收敛后 `committedMessagesPreserved=40`、`coveredTableCount=51`、`fullLogicalChecksumMatched=true`、`preCheckpointPrevShaPreserved=true`、`sameDekPreserved=true`，无任何 `GENERATION_DB_MISMATCH`。

### 2.2 JS 全矩阵与跨层对抗回归（`tests/KanataM604MasterPasswordRotation.spec.js`，19/19 PASS）

- **T01～T20（核心状态机与回滚）**：错密拒改、单飞锁与 `sessionRevision` 竞争、全参与者双槽提交与失败回滚、GATE/PREPARED/DECISION/FINALIZED 强杀收敛、Bridge 回调丢失幂等恢复、T19 生物凭据清理降级。
- **RV01-01 / RV01-02 / RV01-03 / RV01-05 / RV01-06**：跨层 `DECISION` 脑裂封堵、冲突与重放 Fail-Closed、`RECOVER_TARGET_NATIVE_ONLY` 全域收敛与缺目标槽拒绝。
- **RV01-05b / RV01-05c（R1 新增，真实文件/AES-GCM 路径）**：`RECOVER_TARGET_NATIVE_ONLY` 清理失败保留 `FINALIZED + cleanupPending` 恢复锁且不吞错、Header/Archive 未验真绝不删除、重试清理成功收敛；`RECOVER_PREVIOUS_NATIVE_ONLY` 对称清理目标归档与无引用残留并保留旧世代归档、多次冷启动幂等。
- **SC-01（R1 新增）**：Native Transaction Scope 缺失/空/不匹配/未知版本/跨层不一致全部 Fail-Closed 且不改动控制面与数据。
- **BIO-01（R1 新增）**：覆盖生物认证正常解锁、期间 `sessionRevision` 变化、期间主密码轮换、期间 Native 进入阻塞态、取消可重试、旧认证 Promise 延迟返回防覆盖、重复触发防重入 7 项生命周期回归。

### 2.3 真机 `MainActivity` WebView E2E 与 `API 33` WebView 109 Teardown 修复

- **API 33 Teardown SIGSEGV 根因与修复**：中间 Run [`47275035118`](https://github.com/Zhoubin601/ForMyself/actions/runs/47275035118)（`fd965300`）中 API 33 `m604_01` 在连续关闭 `MainActivity` `ActivityScenario` 时偶发 Chromium WebView `109.0.5414.123` `SIGSEGV`（`libmonochrome_64.so!Java_J_N_MayS5i9E` 及 Capacitor `Handler on a dead thread`）。提交 `8f2dfbe` 在 `KanataM604WebViewRotationE2ETest.java` 新增 `quiesceWebViewBeforeClose(scenario)`（先 `stopLoading()` 并导航 `about:blank` 触发 `Bridge.reset()` 清理插件监听，等待就绪后 `onPause()`、`waitForIdleSync()` 与 250ms 缓冲），并在随后 Run `47281014197` 中验证 API 33 全套件 **92/92 PASS（0 SIGSEGV）**。
- **RV-01 WebView `SIGKILL_AFTER_NATIVE_DECISION_BEFORE_JS_DECISION` E2E（Run `47281014197`）**：
  - API 33（Job `144866334133`）：`PASS`（`txnId=rot-1796366820993-8ef64484`, `convergedGenerationId=gen-rot-rot-1796366820993-8ef64484`, `sqliteMessages=40`, `jsMessages=220`, `idempotentSecondColdStart=true`）。
  - API 34（Job `144866333873`）：`PASS`（`txnId=rot-1796367557554-5536c604`, `convergedGenerationId=gen-rot-rot-1796367557554-5536c604`, `sqliteMessages=40`, `jsMessages=220`, `idempotentSecondColdStart=true`）。

### 2.4 Android 跨进程 SIGKILL / I/O / Scope / CAS 矩阵（Run `47281014197`，API 24/25/33/34 全 PASS）

以下为 API 34（Artifact `15816553683`）实测摘要（API 24/25/33 同理全部 PASS；API 24 PIDs `3411..3477`，API 25 PIDs `3424..3488`，API 33 PIDs `9609..9678`）：

| 类别 / ID | 注入点 / 验证内容 | 实测强杀或异常表现 | 恢复方向 / 状态 | 结论 |
|---|---|---|---|---|
| `G07-ROT-SIGKILL-M604_AFTER_GATE` | `:m6worker` (PID `8625`) 真实 SIGKILL | `GATE` | `previous` (`dekUnchanged=true`) | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_PREPARED` | `:m6worker` (PID `8643`) 真实 SIGKILL | `PREPARED` | `previous` (`dekUnchanged=true`) | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_DECISION_TARGET` | `:m6worker` (PID `8662`) 真实 SIGKILL | `DECISION` | `target`（拒绝旧密码） | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_APPLY_BEFORE_FINALIZED` | `:m6worker` (PID `8682`) 真实 SIGKILL | `DECISION` | `target`（拒绝旧密码） | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_FINALIZED_BEFORE_CLEANUP` | `:m6worker` (PID `8701`) 真实 SIGKILL | `FINALIZED` | `target`（清理旧世代） | **PASS** |
| PREPARE 5 项 I/O 故障 | `write_enospc / fsync / rename / dirFsync / readback` | `ENOSPC / IO_FAILED / DURABILITY_UNCONFIRMED` | 全收敛回 `previous` | **PASS** |
| DECISION(target) 5 项 I/O 故障 | `decision_write_enospc / fsync / rename / dirFsync / readback` | 同上 | rename 前 `previous`；rename 后 `target` | **PASS** |
| `M604_WAL_REAL_SQLITE_FAULTS` | 真实 SQLite 锁竞争制造 `BUSY` 与 `INCOMPLETE` | `realBusyTuple=[1,12,12]`, `realIncompleteTuple=[1,14,12]` | `previous` / `sameDekPreserved=true` | **PASS** |
| `M604_WAL_CHECKPOINT_CONSISTENCY` | 合成 Hook（`BUSY`/`INCOMPLETE`/`POST_CKPT_CRASH`/`BEFORE_PREPARED`）+ 40 条 WAL 迁移 | `coveredTableCount=51`, `fullLogicalChecksumMatched=true` | `preCheckpointPrevShaPreserved=true` | **PASS** |
| `m604_full_table_logical_checksum_and_schema_verification` | 53 表 DDL/触发器/迁移日志 + 51 表 Schema 005 合规变更 | 每类数据表变更均翻转摘要 | `PASS`（4 API） | **PASS** |
| `m604_06_transaction_scope_fail_closed` | 缺失/空/不匹配/未知版本 `scope` Fail-Closed | `rejectedModes=["OMIT_SCOPE","EMPTY_SCOPE","MISMATCH_SCOPE","UNKNOWN_VERSION_SCOPE"]` | Head/Generation/DB/Archive 零篡改 | **PASS** |
| `m604_05` / `m604_f03` / `m604_04` | 缺目标 verifier、并发 owner、stale epoch、篡改 digest、capability 重放 | 全部拒绝并保护 `head.json` | `previousGenRetired=true` | **PASS** |

---

## 三、100k 性能基准实测（Run `47281014197` · `8f2dfbe`）

**合同阈值**：总耗时 `<= 120,000 ms`，Android 峰值 RSS `<= 524,288 KiB (512 MiB)`，WebView Renderer OS 峰值 RSS/HWM `<= 786,432 KiB (768 MiB)`，`DEK_before == DEK_after` 且 SQLite DB SHA-256 / 51 表逻辑校验和不变。

### 3.1 真实 `MainActivity` WebView + Coordinator + Native 100k 全链路改密基准（`m604_02`）

> **规模说明**：在真机 `MainActivity` WebView 与 SQLCipher 上通过生产 `getSharedMasterPasswordRotationCoordinator().rotate()` 串联 `Auth` + `Vault`（20 条记录）+ `Chat + Archive`（**200 页历史归档共 10,000 条 + 50 条活跃 = 10,050 条 JS 加密消息**）+ **Native SQLite 100,000 条合成消息**。WebView Renderer 峰值通过内核 `/proc/<pid>/status` `VmRSS`/`VmHWM` 采样，并核验 `51` 表全表逻辑校验和 `9db88129f6d400a5c35bcc69bc5afbf3a30ae3a40589553887e19b4da4e0479d` 轮换前后零偏差。

| Android API | Cold / Warm Coordinator (ms) | Cold / Warm Wall+Readback (ms) | Android 峰值 RSS (`VmHWM`) | WebView Renderer RSS / `VmHWM` | DEK / DB SHA / 逻辑校验和守恒 | 结论 |
|---|---|---|---|---|---|---|
| **API 33 (13 x86_64)** | **39,255** / **38,815** | **39,607** / **39,195** | **293,756 KiB (286.9 MiB)** | 207,744 / **218,404 KiB (213.3 MiB)** (`pid=10108`, 75/74 samples) | `true / true / true` | **PASS** |
| **API 34 (14 x86_64)** | **52,045** / **52,256** | **52,401** / **52,556** | **326,060 KiB (318.4 MiB)** | 206,536 / **238,532 KiB (232.9 MiB)** (`pid=8935`, 94/95 samples) | `true / true / true` | **PASS** |

### 3.2 Native SQLite 100k 专项轮换基准（`m604_03` · 4 API 全矩阵）

*(注：Run `47281014197` 全表逻辑校验和扩展至 51 表并执行冷/热两次只读核验后，Verify 阶段约 `15–20s`，总耗时仍稳定在 `32.8s–45.8s`，远低于 `120s` 上限。)*

| Android API 级别 | Cold 总耗时 (ms) | Warm 总耗时 (ms) | KEK Rewrap Cold/Warm (ms) | DB 拷贝 Cold/Warm (ms) | Verify Cold/Warm (ms) | 峰值 RSS (`VmHWM`) | DEK / DB SHA 守恒 | 结论 |
|---|---|---|---|---|---|---|---|---|
| **API 24 (7.0 x86_64)** | **33,873** | **32,842** | 2 / 2 | 196 / 195 | 15,660 / 15,949 | **161,956 KiB (158.2 MiB)** | `true / true` | **PASS** |
| **API 25 (7.1.1 x86_64)** | **42,173** | **40,806** | 3 / 2 | 277 / 272 | 18,899 / 18,242 | **176,404 KiB (172.3 MiB)** | `true / true` | **PASS** |
| **API 33 (13 x86_64)** | **33,116** | **33,170** | 2 / 1 | 279 / 275 | 15,056 / 15,109 | **320,804 KiB (313.3 MiB)** | `true / true` | **PASS** |
| **API 34 (14 x86_64)** | **45,651** | **45,793** | 2 / 2 | 305 / 308 | 19,584 / 19,543 | **308,164 KiB (300.9 MiB)** | `true / true` | **PASS** |
