# Kanata M6-04 / M6-05 全流程执行日志

- **任务编号**：`KANATA-M6-MASTER-EXECUTION-2026-11-30`
- **执行 Agent**：Neon
- **独立终审指定方**：GPT-6.2（本日志不自签终审，最终状态为 `READY_FOR_GPT62_REVIEW`）
- **目标仓库**：`Zhoubin601/ForMyself`
- **工作分支**：`m6/04-05-completion`
- **隔离工作树**：`.worktrees/kanata-m6-04-05`
- **权威基线 Commit SHA**：`b633a7d74c9b9b725c57a3396d548a9282dd4455`（`origin/m6/03-r3-writer-barrier`）
- **最终实现 Commit SHA**：`3998101c826c1e31edbcfa46b072f5bff9532978`
- **最终同 SHA 全绿 CI Run ID**：`46573842681`（6/6 Jobs `success`）

---

## 一、阶段执行轨迹（P0 → P7）

| 阶段 | 时间窗口（UTC+8） | 核心交付与动作 | 退出状态 |
|---|---|---|---|
| **P0 环境与工作区预检** | 2026-11-30 13:10 – 13:35 | 核验远端基线 `b633a7d7`；保护主工作树及 `.worktrees/kanata-m6-03-r3` 既有修改未动；新建隔离分支 `m6/04-05-completion` 与工作树 `.worktrees/kanata-m6-04-05`；执行 `npm ci`（4 项 Capacitor postinstall 补丁生效）；核验 Node `v24.14.1`、JDK `21.0.11`、`gh 2.95.0`、`ANDROID_HOME`。 | `READY` |
| **P1 主密码轮换事务协议** | 2026-11-30 13:35 – 14:15 | 扩展 `src/platform/storage/writerAdmission.js`（私有 `WeakMap` 独占事务 Token + 原生事务上下文绑定）；实现 `src/services/masterPasswordChange.js`（`OPEN → GATE → PREPARED → DECISION(target|previous) → FINALIZED → CLEANUP → OPEN`、`computeRotationPreparedDigest`、`recoverMasterPasswordRotation`）；新增 `src/application/masterPasswordRotationCoordinator.js` 与 `src/application/contracts.d.ts` / `tests/types/contracts.ts` 正负向类型契约。 | `PASS` |
| **P2 Auth / Vault / Chat / Native SQLite 接入** | 2026-11-30 14:15 – 14:40 | 接入 `auth.js`（双槽 verifier、冷启动 `DECISION(target)` 认证、生物凭据安全降级）、`vaultStore.js` / `vaultRepository.js`（双槽独立读回与稳定 ID 摘要）、`kanataStore.js` / `kanataRepository.js`（主文件 + 历史归档页 Copy-on-Write 全页独立读回验证）、`protectedModules.js` / `protectedAccess.js`、`useSecuritySettings.js`、`useAppController.js`、`main.js`；实现 Native `KanataKeyEnvelope.rewrap`、`KanataM6GenerationStore.stageSameDekRewrapGeneration`（same-DEK 不变式 + WAL 截断检查点 + txn 隔离目标 recovery verifier）、`KanataM6RestoreBridgePlugin` 旋转事务方法、`KanataM6KillableWorkerService` 独立进程 SIGKILL 注入；增加 `KanataDurableWriterCoordinator` / `KanataDurableWriterPlugin` / `ArchiveFileBatchPlugin` 经 AndroidKeyStore HMAC capability 鉴权的独占事务通道。 | `PASS` |
| **P3–P5 M6-04/05 故障矩阵、兼容、KDF 与 OS Backup 隔离** | 2026-11-30 14:40 – 15:40 | 新增 `tests/KanataM604MasterPasswordRotation.spec.js`（T01～T20 严格状态机单测）、`tests/kanataM605CompatAndKdf.test.js`（v1–v13/Kanata v1/KPB1 v1/KDF `0x0001` KAT/Schema 001–005/OS Backup）、`KanataM604PasswordRotationTest.java`（含 100k 基准与独占通道验证）、`KanataM604RotationFaultMatrixTest.java`（5 阶段跨进程 SIGKILL + 10 项 PREPARE/DECISION I/O 故障 + 并发/stale epoch/重放/篡改）、`KanataM605ComplianceAndIsolationTest.java`（Native KDF `0x0001` KAT + OS Backup 审计 + 有效签名未知版本/状态/世代 + 真实 KPB1 解析器拒绝）；新增 `backup_rules.xml` 与 `data_extraction_rules.xml` 并在 `AndroidManifest.xml` 引用；更新 `run-m6-ci.sh` 与 `.github/workflows/quality.yml`（新增 API 24/25 Native 矩阵）。 | `PASS` |
| **独立双轮代码审查与全部缺陷修复** | 2026-11-30 14:44 – 2026-12-01 10:42 | 执行两轮只读独立子代理审查（Round 1 安全/并发/持久化 + Round 2 范围/冻结边界/测试有效性），检出并 100% 根治全部 BLOCKER / MAJOR / MINOR 问题（详见第二节）。 | `PASS` |
| **P6 远端全量 CI 验证与迭代收敛** | 2026-12-01 10:42 – 12:54 | 历经 3 次干净递进提交（`90bcf192` → `b7be1a5a` → `3998101c`）在真实 Android CI 模拟器（API 24/25/33/34 + Playwright WebView）上定位并根治 4 项跨层真机缺陷；最终实现提交 **`3998101c826c1e31edbcfa46b072f5bff9532978`** 在 CI Run **`46573842681`** 达成 **6/6 Jobs 全绿**，下载核验全部 4 份 M6 Artifacts 原始 JUnit XML 与结构化 logcat。 | `PASS` |
| **P7 验收报告与机器证据归档** | 2026-12-01 12:55 – 13:15 | 撰写并校验 `m6-04-final-acceptance-report.md`、`m6-04-final-evidence.json`、`m6-05-final-acceptance-report.md`、`m6-05-final-evidence.json`、`m6-final-acceptance-report.md`、`m6-final-evidence.json` 与本执行日志，提交至 `origin/m6/04-05-completion` 等待 GPT-6.2 独立终审。 | `READY_FOR_GPT62_REVIEW` |

---

## 二、独立代码审查发现与闭环整改清单

### Round 1（安全、并发、持久化与恢复）与 Round 2（范围、冻结边界与测试有效性）合并整改记录

| 编号 | 级别 | 问题摘要 | 根治措施 | 回归验证 |
|---|---|---|---|---|
| **R1-B1** | BLOCKER | Android `GATE` 关闭 Native 门禁后，JS 写 `masterPasswordRotationTx`/双槽/归档页会被 `KanataDurableWriterPlugin` / `ArchiveFileBatchPlugin` 拦截 | 在 `KanataDurableWriterCoordinator` 增加经 AndroidKeyStore HMAC `RecoveryCapability` 在 `control.lock` 内鉴权的 `executeExclusiveTxWrite` / `commitSharedPreferencesForExclusiveTx` / `acquireExclusiveCredentialLease`，由 JS 私有 `WeakMap` 透传 `(txnId, ownerId, epoch)`；普通写入及伪造/过期上下文仍 100% 拒绝。 | `KanataM604PasswordRotationTest.m604_04`（API 24/25/33/34 全绿） |
| **R1-B2 / R2-B2** | BLOCKER | OS Backup XML 排除了不存在的 `NativeBiometricKey.xml`，漏排真实生物凭据文件 `NativeBiometricSharedPreferences.xml` 及 `.xml` | 修正 `backup_rules.xml` 与 `data_extraction_rules.xml`：移除不存在文件名，显式排除 `NativeBiometricSharedPreferences.xml`、`CapacitorStorage.xml` 并以 `<exclude domain="sharedpref" path="." />` 兜底。 | `kanataM605CompatAndKdf.test.js` + `KanataM605ComplianceAndIsolationTest.m605_02` |
| **R1-B3** | BLOCKER | Native `recovery-verifier-target.json` 全局共享易被竞争者覆写、`applyRotationTarget` 锁外替换且忽略入参 `txnId`、`cleanup` 信任外部 `direction` | 目标 verifier 按 `txnId` 哈希隔离为 `recovery-verifier-target-<sha24>.json`；`PREPARE` 前严格校验 `txnId/ownerId/epoch/seq/digest`；`DECISION(target)` 与 `APPLY` 在 `control.lock` 内重验 `inputDigest` 绑定；`cleanup` 仅信任持久化 `fin.decisionDirection`。 | `KanataM604RotationFaultMatrixTest.m604_f03` |
| **R1-B4 / R2-B3** | BLOCKER | `rollbackPasswordRotation` 提前删 target 槽破坏 `ROLLBACK_FAILED` 双槽保留；前置参与者失败对 Native `STATE_GATE` 调 `finalize` 触发假性 `ROLLBACK_FAILED`；跨层 `DECISION` 脑裂窗口 | 将 target 槽清理统一移至 `FINALIZED(previous)` 后 `cleanupPasswordRotation`；`previous` 收敛通过 `recoverRotationAuthoritative` 处理 Native `GATE/PREPARED`；Native `DECISION(target)` 落盘后若 JS 写盘失败强制标记 `postDecision: true` 禁止回滚；补齐 `recover()` 联合探测与 `probeState()` 校验。 | `KanataM604MasterPasswordRotation.spec.js`（严格状态机 Bridge Mock，10/10 PASS） |
| **R2-B1** | BLOCKER | `KanataM604RotationFaultMatrixTest` 使用 Java 11 `String.repeat(32)` 在 API 24/25 必抛 `NoSuchMethodError` | 替换为显式 64 字符 `"0000...0000"` 常量。 | API 24 & API 25 全绿 |
| **R2-B4** | BLOCKER | `useAppController.retryFullRecovery()` 未接入中断改密恢复，冷启动后永久死锁 | 在 `useAppController.js:retryFullRecovery()` 优先探测 `probeMasterPasswordRotation()` 并接入 `getSharedMasterPasswordRotationCoordinator().recover()`；在 `auth.js:unlockWithPassword()` 支持 `DECISION(target)` 态凭目标 verifier 验新密码。 | `KanataM604MasterPasswordRotation.spec.js` T12/T13 |
| **R1-M1** | MAJOR | `stageSameDekRewrapGeneration` 拷贝 `kanata.db` 前未对非空 `-wal` 做截断检查点 | 增加 `checkpointWalTruncateIfPresent(prevDb, dek)`，存在非空 `-wal` 时执行 `PRAGMA wal_checkpoint(TRUNCATE)` 并确认清空后再哈希与拷贝。 | `KanataM604PasswordRotationTest` |
| **R1-M2 / R1-M3** | MAJOR | `issueExclusiveTxToken` 并发覆盖、`reopenAfterVerifiedReady` 竞态、`kanataStore` 归档页未走 `writerAdmission`、`recover()` 缺单飞锁与 `preparedDigest` 校验 | 全部加固；并发现修复冷启动恢复输错密码误写 `ROLLBACK_FAILED` 的深层缺陷（恢复前先按权威方向验证密码，错误抛 `AUTH_FAILED`）。 | `KanataM604MasterPasswordRotation.spec.js` T10/T12 |
| **R2-M1..M5** | MAJOR | 假函数 `isValidKpb1HeaderPrefix`、T04 空转、漏测 `DECISION` 点 I/O 故障、漏测 stale epoch/capability 重放、RSS 读取失败静默跳过、READY 分支遗留旧世代目录 | 全部替换为真实 `KanataM6StagingRestoreEngine` 解析、真实 5 项 `DECISION` 点 I/O 故障、真实 stale epoch/capability 重放、强制 `assertTrue(peakRssKiB > 0)` 及 `READY` 分支退休旧世代目录清理。 | CI Run `46573842681` 6/6 PASS |

---

## 三、远端 CI 迭代记录与最终实测结果

| Commit SHA | CI Run ID | 结果 | 关键发现与处置 |
|---|---|---|---|
| `90bcf192783522d6bb270ef76d79c0f345532446` | `46563149393` | `web` PASS；其余 5 Jobs 暴露 4 项真机根因 | 1) `@capgo/capacitor-native-biometric` 的 `deleteCredentials()` 在 Android 会调用 `editor.clear()` 清空整个共享 `NativeBiometricSharedPreferences`，导致 `apiKeyAfterPasswordChange: false` -> 移除该调用，仅清除 `masterPasswordBiometricBinding`；2) `KanataDurableWriterCoordinator.reopenAfterVerifiedFinalized` 在 `UNINITIALIZED` 态返回 `false` + `executeAuthoritativeColdStartRecovery` 旋转分派顺序滞后 -> 已修；3) `m605_03` 修改了外层 JSON 未命中 `canonical` 封套 -> 下一轮修正；4) API 24/25 `Fix02#p1_03` 依赖 WebView Bridge -> 在 `native-only` 清单排除 `p1_03` 并显式披露。 |
| `b7be1a5a34df5926f09529a17a306fb406a3811b` | `46568024655` | `web` PASS、`android`（Playwright E2E）PASS；API 24/25 `46/47`、API 33/34 `84/85` | 仅剩 `m605_03` 1 项：`KanataDurableTxControl` 认证封套格式为 `{"canonical": base64, "macHex": hex}`。升级 `m605_03` 构造**真实有效 HMAC 签名**的未知 `protocolVersion=999`、`state="FUTURE_UNKNOWN_STATE"`、`activeGenerationId="gen-nonexistent-999"` 验证旧二进制 Fail-Closed 拒绝。 |
| **`3998101c826c1e31edbcfa46b072f5bff9532978`** | **`46573842681`** | **6/6 Jobs ALL `success`** | `web` PASS；`android` PASS；API 24 `47/47`（0 fail, 0 skip）；API 25 `47/47`（0 fail, 0 skip）；API 33 `85/85`（0 fail, 0 skip，Release 阻断 PASS）；API 34 `85/85`（0 fail, 0 skip，Release 阻断 PASS）。 |

---

## 四、本地验证原始命令与结果（对应最终实现基线）

- `npm run lint`: PASS（0 errors，60 pre-existing warnings，新增/修改文件 0 warning）
- `npm test`: PASS（**825/825** passed, 0 failed, 0 skipped）
- `npm run test:component`: PASS（**50/50** files, **477/477** passed, 0 failed）
- `npm run typecheck`: PASS（`vue-tsc --noEmit -p tsconfig.json && tsc --noEmit -p tsconfig.contracts.json`，0 errors）
- `npm run build` + `npx cap sync android`: PASS
- Ordinary Android `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`: BUILD SUCCESSFUL
- Synthetic Android `-PkanataM2Synthetic=true -PkanataM6Synthetic=true :app:assembleDebug :app:assembleDebugAndroidTest`: BUILD SUCCESSFUL
- Synthetic Release Block `-PkanataM2Synthetic=true -PkanataM6Synthetic=true :app:assembleRelease`: PASS（Exit Code `1`，`Task 'assembleRelease' not found in project ':app'`）
