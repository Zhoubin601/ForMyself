# Kanata M6-04 最终验收报告（主密码与本地 KEK 轮换 · RV-01/RV-02/RV-03 整改合拢版）

- **任务编号**：`KANATA-M6-RV-02`（承接 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **阶段范围**：M6-04（主密码与本地 KEK 封装轮换、Same-DEK 不变式、跨层 `DECISION` 脑裂修复、WAL 一致性与端到端 100k 全链路基准）
- **最终实现 Commit SHA**：`363743b9c83c52bea06552b96d1cb35fd57e1f07`（与本地完整验证代码树 `d9c779cd5b6ca90d57ebee996ac8759eb20440d1` 逐字节一致）
- **权威同 SHA CI Run ID**：[`47028402948`](https://github.com/Zhoubin601/ForMyself/actions/runs/47028402948)（**6/6 Jobs `success`**）
- **开发分支 / 工作树**：`m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **执行 Agent**：Neon
- **当前状态**：`READY_FOR_GPT62_REVIEW`（M6-04 全部 P0/P1 阻断项、两轮独立对抗审查遗留及同 SHA 6/6 CI 已全面闭环，待 GPT-6.2 独立终审签字关闭）

---

## 一、架构与不变式核验结果

| 验收维度 | 合同要求 | 实际实现与证据 | 结论 |
|---|---|---|---|
| **Same-DEK 不变式** | 仅轮换本地 KEK 封装，禁止 SQLCipher `rekey`、禁止更换 DEK、禁止修改 Schema 001～005 | `KanataKeyEnvelope.rewrap()` + `KanataM6GenerationStore.stageSameDekRewrapGeneration()`：先解封原 32B DEK、隔离 `.wal-stage` 截断检查点生成 clean target DB、用新 KEK 封装同一 DEK、校验 `DEK_before == DEK_after` 与目标逻辑校验和 / `dbSha256` 一致，并负向校验旧密码无法解封新 envelope。 | **PASS** |
| **RV-01 跨层 DECISION 脑裂修复** | Native 一旦持久化 `DECISION(target)`，无论 Bridge 回调丢失、JS 停留在 `PREPARED` 或 JS 控制记录缺失，都必须拒绝旧密码并收敛至 `target`；冲突或身份失配 Fail-Closed | 1) `masterPasswordChange.js` 实现 `normalizeNativeRotationProbe()` 与 `reconcileCrossLayerRotationState()` 联合校验 `txnId/ownerId/epoch/kind/recordDigest/preparedDigest/state/decisionDirection`；2) `auth.js#probeRotationAuthority()`、`unlockWithPassword()` 与 `unlockWithBiometric()` 统一经跨层仲裁决定 `ACTIVE / PREVIOUS / TARGET / BLOCKED`（缺失 `targetDigest` 或 `targetRaw.transactionId` 严格拒绝，不回退主槽放行 `OLD_PW`）；3) `masterPasswordRotationCoordinator.js` 的 `commitRotationDecision` 异常后重探 Native 状态，`recover()` 对 `RECONCILE_TARGET_FROM_NATIVE` 与 `RECOVER_TARGET_NATIVE_ONLY` 完整提交 Auth + Vault + Chat/Archives + Native 并以独占租约校验后解锁；4) Native `verifyRecoveryPasswordForHead` 在 `DECISION(target)` 缺目标验证文件时不再回退 `OLD_PW`，且 `verifyTargetRecoveryVerifierBinding` 在认证及 CAS 前无条件执行。 | **PASS** |
| **RV-02 WAL Checkpoint 崩溃一致性** | Non-empty WAL 场景下绝不原位修改 Previous Generation DB/WAL，不得引发 `GENERATION_DB_MISMATCH` | `KanataM6GenerationStore.stageSameDekRewrapGeneration()` 仅将 `prevDb` 与 `prevWal` 复制到目标世代 `.wal-stage` 临时目录，校验原始摘要后在副本执行 `OPEN_READWRITE | ENABLE_WRITE_AHEAD_LOGGING` + `PRAGMA wal_checkpoint(TRUNCATE)` 并核对 `busy == 0 && checkpointedFrames == logFrames`；原 `prevDb` / `prevWal` 摘要全程零篡改。`KanataSqlitePlugin.preflightExisting()` 遇非空 `-wal` 时同样复制至私有缓存沙箱预检查，不触碰原库文件。 | **PASS** |
| **统一事务与写入门禁** | 复用 M6-03 JS `writerAdmission` + Native `KanataDurableTxControl` + `control.lock` | `masterPasswordRotationCoordinator` 通过 `issueExclusiveTxToken` 绑定 `(txnId, ownerId, epoch)`，Android 端通过 AndroidKeyStore HMAC `RecoveryCapability` 在 `control.lock` 内鉴权放行；普通写入、过期 epoch 与伪造上下文严格拒绝。 | **PASS** |
| **生物凭据降级与 API Key 保护** | 生物凭据刷新失败安全清除绑定并保全 API Key | `auth.js` 仅移除 `masterPasswordBiometricBinding`，严禁调用清除整份共享 prefs 的 `deleteCredentials()`；普通 Android Playwright E2E（Job `143986943492`）实测改密冷启动后 Chat、Vault 与 API Key 全部完好保留。 | **PASS** |
| **生产隔离守恒** | `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'`、Synthetic Release 阻断 | 已由 `kanataM605CompatAndKdf.test.js`、`ordinary assembleDebug` 检查及 CI API 33/34 Release Block 日志（exit code 1）实测守恒。 | **PASS** |

---

## 二、RV-02 WAL Checkpoint 崩溃一致性分析与恢复组合

1. **实际调用链（GATE → PREPARE → PREPARED → 回滚/恢复）**：
   - `beginRotationGateAndDrain()` 通过 `KanataDurableTxControl.compareAndSetTransition` 锁定当前 `activeGeneration` 为 `previousGeneration`，并在 `control.lock` 下固化 `previous.dbSha256`、`previous.walSha256`、`previous.metadataSha256`。
   - `prepareRotationTransaction()` 调用 `stageSameDekRewrapGeneration()`：先重新校验 `previousGeneration` 在盘 SHA-256；若存在非空 `-wal`，仅向目标世代 `.wal-stage/` 拷入 `kanata.db` 与 `kanata.db-wal` 执行 `wal_checkpoint(TRUNCATE)` 与 strict header checks，随后原子重命名到 `targetDir/kanata.db` 并再次校验 `prevDb` / `prevWal` 字节与摘要完全未变化，最后才原子写入 `recovery-verifier-target-<sha24>.json` 与 Native `PREPARED`（含 `preparedDigest`）。
   - **强杀组合与恢复路径**：
     - `.wal-stage` 拷贝或 `wal_checkpoint(TRUNCATE)` 期间强杀：head 仍停在 `GATE`，原 `previousGeneration` 原封未动；冷启动恢复走 `previous` 并清理无主 `.wal-stage` / target 目录。
     - `targetDir` 落盘后、`PREPARED` 前强杀：head 仍为 `GATE`；冷启动恢复按原 `prevDbSha` / `prevWalSha` 校验并清理未提交 target 世代。
     - 恢复读回阶段 `KanataSqlitePlugin.preflightExisting()` 遇非空 `-wal` 时先拷贝到 `cacheDir/kanata-preflight-*` 只读验证后再安全删除沙箱目录，杜绝原位修改触发 `GENERATION_DB_MISMATCH`。
   - **实测结果（`m604_wal_checkpoint_crash_consistency`）**：API 24 / 25 / 33 / 34 全通过，40 条已提交 WAL 记录完整迁移入 Target，原 Previous Generation 预 checkpoint SHA-256 保持不变且 DEK 不变。

---

## 三、JS 矩阵与 Android 故障 / 真机 WebView 端到端实测

### 3.1 JS 单元测试与跨层对抗回归（`tests/KanataM604MasterPasswordRotation.spec.js`，15/15 PASS）
- **T01～T20（核心状态机与故障回滚）**：覆盖错密拒改、单飞锁与 sessionRevision 竞争、Auth/Vault/Kanata 主文件+4 页归档/SQLite PREPARE 失败回滚、GATE/PREPARED 强杀回滚、DECISION 强杀收敛、ROLLBACK_FAILED 双槽永久阻塞、Bridge 回调丢失与生物凭据刷新失败降级。
- **RV01-01**：真实模拟 Native `DECISION(target)` 落盘后 JS 写盘失败（`SIGKILL_AFTER_NATIVE_DECISION_BEFORE_JS_DECISION`），冷启动拒旧密码与生物认证、凭目标 verifier 接受新密码、协调 JS `DECISION(target)` 并端到端收敛 Auth/Vault/Chat/Archives/Native，二次冷启动严格幂等。
- **RV01-02 / RV01-03**：覆盖 Bridge 回调异常重探区分（已决禁止回滚 vs 未决精确停在 PREPARED）及 `txnId / ownerId / epoch / preparedDigest / kind` 冲突与重放旧事务全 Fail-Closed。
- **RV01-05 / RV01-06**：覆盖 `RECOVER_TARGET_NATIVE_ONLY`（JS 控制记录丢失但 Native 已 `DECISION(target)`）严禁回退主槽放行 `OLD_PW`、拒绝缺 `transactionId` 目标验证器、对 Vault 缺目标槽拒绝解锁门禁并保持阻塞、`NATIVE_FINALIZED_BLOCKED`、`FINALIZED(target)` 缺 `preparedDigest` 及 cross-layer `kanata-sqlite` 缺 `nativePreparedDigest` 全 Fail-Closed。

### 3.2 真机 MainActivity WebView `SIGKILL_AFTER_NATIVE_DECISION_BEFORE_JS_DECISION` E2E（CI Run `47028402948`）
- API 33（Job `143986942937`）：`PASS`（`txnId=rot-1796270340225-ace6ec9d`, `sqliteMessages=40`, `jsMessages=220`, `idempotentSecondColdStart=true`）。
- API 34（Job `143986943264`）：`PASS`（`txnId=rot-1796271235689-f3ee59b3`, `sqliteMessages=40`, `jsMessages=220`, `idempotentSecondColdStart=true`）。

### 3.3 Android 跨进程 SIGKILL / I/O / WAL 与 CAS 防护（CI Run `47028402948`，API 24/25/33/34 全通过）

以下为 API 34（Artifact `15686025402`）实测记录（API 24/25/33 同理全部 PASS）：

| 类别 / ID | 注入点 / 验证内容 | 实测强杀或异常表现 | 恢复方向 / 状态 | 结论 |
|---|---|---|---|---|
| `G07-ROT-SIGKILL-M604_AFTER_GATE` | `:m6worker` (PID `8679`) 真实 SIGKILL | `GATE` | `previous` (`dekUnchanged=true`) | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_PREPARED` | `:m6worker` (PID `8698`) 真实 SIGKILL | `PREPARED` | `previous` (`dekUnchanged=true`) | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_DECISION_TARGET` | `:m6worker` (PID `8717`) 真实 SIGKILL | `DECISION(target)` | `target`（拒绝旧密码） | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_APPLY_BEFORE_FINALIZED` | `:m6worker` (PID `8736`) 真实 SIGKILL | `DECISION(target)` | `target`（拒绝旧密码） | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_FINALIZED_BEFORE_CLEANUP` | `:m6worker` (PID `8754`) 真实 SIGKILL | `FINALIZED(target)` | `target`（清理旧世代） | **PASS** |
| PREPARE 5 项 I/O 故障 | `write_enospc / fsync / rename / dirFsync / readback` | 对应故障码 | 全收敛回 `previous` | **PASS** |
| DECISION(target) 5 项 I/O 故障 | `decision_write_enospc / fsync / rename / dirFsync / readback` | 对应故障码 | rename 前 `previous`；rename 后 `target` | **PASS** |
| `M604_WAL_CHECKPOINT_CONSISTENCY` | 非空 `-wal` 上执行改密 PREPARE/rollback 与 target 收敛 | 40 条 WAL 保留 + preCheckpoint SHA 未变 | `PASS` | **PASS** |
| `m604_05_missingTargetVerifierInDecisionTarget...` | `DECISION(target)` 删除 `recovery-verifier-target` | 拒绝 `OLD_PW` 与 `NEW_PW`，抛 `RECOVERY_VERIFIER_TARGET_MISSING` | 未篡改 `head.json` `owner/epoch` | **PASS** |
| `m604_f03` & `m604_04` | 并发 owner / stale epoch / `preparedDigest` 篡改 / capability 重放 / 独占写通道 | 全部拒绝或按合同放行合法绑定事务 | `previousGenRetired=true` | **PASS** |

---

## 四、100k 性能基准实测（RV-03 全链路 WebView + Native 与 Native 专项 · CI Run `47028402948`）

**合同阈值**：总耗时 `<= 120,000 ms`，Android 峰值 RSS `<= 524,288 KiB (512 MiB)`，真实 WebView Renderer OS 峰值 RSS/HWM `<= 786,432 KiB (768 MiB)`，`DEK_before == DEK_after` 且 SQLite DB SHA-256 / 逻辑校验和保持一致。

### 4.1 真实 `MainActivity` WebView + Coordinator + Native 100k 全链路改密基准（`m604_02_100kFullMasterPasswordRotationBenchmark`）
> **规模说明**：在真机 `MainActivity` WebView 与 SQLCipher 上通过生产 `getSharedMasterPasswordRotationCoordinator().rotate()` 串联 `Auth` + `Vault`（20 条记录）+ `Chat + Archive`（**200 页历史归档共 10,000 条 + 50 条活跃 = 10,050 条 JS 加密消息**）+ **Native SQLite 100,000 条合成消息**。WebView Renderer 进程峰值通过内核 `/proc`（`ps` 动态列匹配 + `/proc/<pid>/status` `VmRSS`/`VmHWM`）采样（规避向隔离渲染进程发 Binder `dumpsys meminfo` 触发 Chromium seccomp `SIGSEGV`）。

| Android API | Cold / Warm Coordinator (ms) | Cold / Warm Wall+Readback (ms) | Android 峰值 RSS (`VmHWM`) | WebView Renderer RSS / `VmHWM` | DEK / DB SHA / 逻辑校验和守恒 | 结论 |
|---|---|---|---|---|---|---|
| **API 33 (13 x86_64)** | **17,077** / **17,114** | **17,474** / **17,473** | **317,544 KiB (310.1 MiB)** | 209,168 / **216,076 KiB (211.0 MiB)** (`pid=9904`, 33 samples) | `true / true / true` | **PASS** |
| **API 34 (14 x86_64)** | **25,571** / **25,447** | **25,820** / **25,730** | **312,716 KiB (305.4 MiB)** | 229,244 / **241,092 KiB (235.4 MiB)** (`pid=8974`, 48 samples) | `true / true / true` | **PASS** |

### 4.2 Native SQLite 100k 专项轮换基准（`m604_03_100kSyntheticDatasetRotationPerformanceBenchmark` · 4 API 全矩阵）

| Android API 级别 | Cold 总耗时 (ms) | Warm 总耗时 (ms) | KEK Rewrap Cold/Warm (ms) | DB 拷贝 Cold/Warm (ms) | 峰值 RSS (`VmHWM`) | DEK / DB SHA 守恒 | 结论 |
|---|---|---|---|---|---|---|---|
| **API 24 (7.0 x86_64)** | **12,011** | **11,935** | 2 / 3 | 270 / 269 | **153,504 KiB (149.9 MiB)** | `true / true` | **PASS** |
| **API 25 (7.1.1 x86_64)** | **9,709** | **9,711** | 2 / 1 | 233 / 234 | **152,868 KiB (149.3 MiB)** | `true / true` | **PASS** |
| **API 33 (13 x86_64)** | **10,571** | **10,544** | 2 / 2 | 319 / 311 | **317,544 KiB (310.1 MiB)** | `true / true` | **PASS** |
| **API 34 (14 x86_64)** | **19,786** | **19,837** | 2 / 2 | 274 / 272 | **283,620 KiB (277.0 MiB)** | `true / true` | **PASS** |
