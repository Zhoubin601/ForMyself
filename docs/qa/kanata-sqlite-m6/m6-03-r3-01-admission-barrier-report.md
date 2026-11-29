# Kanata M6-03-R3-01｜Native SQLite Admission Barrier 实施报告

- **任务编号**：KANATA-M6-03-R3-01
- **实施日期**：2026-11-29
- **仓库 / 实施分支**：`Zhoubin601/ForMyself` / `m6/03-r3-writer-barrier`
- **基线 SHA（R2 审计基线）**：`6ccef4df2ccaea9d2af4aae745d93f05572297a4`
- **基线 SHA（R2 报告回填）**：`f77b85c240ed4427b274c56c919462d6d403671e`
- **冻结边界守恒**：未修改 Schema、未修改 KPB1、未修改 M6-02、未重构 R01 事务状态机、未重构 R02 Generation 所有权体系、未修改无关 UI 或 AI 对话逻辑、未合并 `main`、未发布 APK、未启动 M6-04。

---

## 一、修改文件清单

| 文件路径 | 变更类型 | 说明 |
| --- | --- | --- |
| `android/app/src/main/java/com/yubin/formyself/KanataSqlitePlugin.java` | 修改 | 新增线性化 `AdmissionManager` 状态机（`UNINITIALIZED`/`OPEN`/`CLOSING`/`CLOSED`）、`OperationLease`/`ConnectionLease`/`TransactionLease` 生命周期追踪、所有 SQLite `@PluginMethod` 入口接入、`drainAndRevokeAllInstances` 原子关闭+排空+撤销闭环、冷启动权威初始化及 `FINALIZED` 验证后重开 |
| `docs/qa/kanata-sqlite-m6/syntheticDebug/java/com/yubin/formyself/KanataM6RestoreBridgePlugin.java` | 修改 | 重构 `beginGateAndDrain` 严格按 `closeAdmission → awaitInFlightOperationsDrained → drainAndRevokeAllInstances → probeAuthoritativeHead → verifyPreviousGeneration → prepareGateMaterials → persist GATE → 保持 CLOSED` 执行并落实 I-06 Fail-Closed；同步更新 `prepareRecoveryDecision`、`executeAuthoritativeColdStartRecovery`、`finalizeTransaction` 与 `probeState` |
| `src/platform/storage/androidKanataSqliteDriver.js` | 修改 | 在 `nativeCodes` 白名单新增 `'ADMISSION_CLOSED'`，透传 `KANATA_SQLITE_ADMISSION_CLOSED` 错误码（1 行改动） |
| `docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM603R3AdmissionBarrierTest.java` | 新增 | 新增 4 大确定性仪器测试（Test 1 GATE 前竞争测试、Test 2 生命周期与 Lease 幂等性测试、Test 3 7 项故障注入与冷启动 Fail-Closed 测试、Test 4 Legacy Clean/Conflict/Pending 兼容性测试），零 `Thread.sleep` |
| `docs/qa/kanata-sqlite-m6/run-m6-ci.sh` | 修改 | 将 `KanataM603R3AdmissionBarrierTest` 加入 CI `TEST_CLASSES` 并将 `KanataM603R3` 加入 logcat 解析 tag |
| `docs/qa/kanata-sqlite-m6/m6-03-r3-01-admission-barrier-report.md` | 新增 | 本实施与验证报告 |

---

## 二、Admission 状态机说明

状态枚举 `KanataSqlitePlugin.AdmissionState` 定义如下：

```mermaid
stateDiagram-v2
    [*] --> UNINITIALIZED : 进程冷启动（绝不默认 OPEN）
    UNINITIALIZED --> OPEN : initializeAdmissionFromAuthoritativeState() 核验 READY+活动世代路由 或 Legacy Clean
    UNINITIALIZED --> CLOSED : 权威状态为 GATE / PREPARED / DECISION / Corrupt / Legacy Conflict|Pending / 异常
    UNINITIALIZED --> CLOSING : closeAdmission()
    OPEN --> CLOSING : closeAdmission()（barrierEpoch++，拒绝所有新接入）
    CLOSING --> CLOSING : 重复 closeAdmission()（幂等） / drain 超时（Fail-Closed）
    CLOSING --> CLOSED : awaitInFlightOperationsDrained() + drainAndRevokeAllInstances() 全部归零（或关闭异常 Fail-Closed）
    CLOSED --> CLOSED : 重复 closeAdmission()（幂等不退回） / GATE 持久化失败或结果不确定（Fail-Closed）
    CLOSED --> OPEN : reopenAfterVerifiedFinalized() 核验 FINALIZED+活动世代路由；或纯只读前置 CAS 拒絶且 verifyUnchangedReady
```

关键不变量：
- **I-01（原子关闭）**：状态变更与 `OperationLease`/`ConnectionLease`/`TransactionLease` 登记全部受同一 `ReentrantLock stateLock` 保护，绝不依赖 `foreground` 或普通 `epoch` 替代屏障。
- **I-04 & I-05（GATE 前后持续关闭）**：`closeAdmission()` 严格发生在排空与 `drainAndRevokeAllInstances()` 之前；排空后保持 `CLOSED` 直至 `previousGeneration` 核验、GATE 持久化、恢复方向决定、选定世代核验、`FINALIZED` 持久化且活动世代路由核验全部完成。
- **I-06（Fail-Closed）**：`drain` 超时、`drain` 异常（`closeStorage`/`ROLLBACK_FAILED`/`CLOSE_FAILED`）、GATE 写入失败或持久化结果不确定（`afterRenameBeforeReadback`）一律保持非 `OPEN`（`CLOSING`/`CLOSED`）；仅对未触发写入的纯只读前置 CAS 冲突且经磁盘读回证明仍为原 `(expectedSeq, expectedDigest)` `READY` + 路由完好的场景允许安全恢复。
- **I-07（冷启动一致性）**：静态初始状态固定为 `UNINITIALIZED`；`load()`（仅 `activated() == true`）与首次 `dispatch()` 在放行任何请求前均必须经 `initializeAdmissionFromAuthoritativeState()` 读盘核验；`GATE`/`PREPARED`/`DECISION`/损坏/Legacy Conflict/Pending 均直接进入 `CLOSED`。

---

## 三、Lease 生命周期说明

`AdmissionManager` 维护三类具唯一标识且释放绝对幂等（`AtomicBoolean.compareAndSet(false, true)`）的 Lease：

1. **`OperationLease`（单次 Bridge 操作租约）**
   - **获取**：`dispatch()` 入口在向 `worker` 提交任务前，经 `tryAcquireOperationLease(context, operationName)` 在 `stateLock` 下原子验证 `state == OPEN` 后签发，绑定 `acquiredBarrierEpoch` 并登记至 `activeOperations`。若非 `OPEN` 直接返回 `null` 并拒绝 `KANATA_SQLITE_ADMISSION_CLOSED`（立即清理 `kek`），绝不进入 `worker`。
   - **排空**：`awaitInFlightOperationsDrained()` 通过 `drainedCondition.awaitNanos(...)` 等待 `activeOperations` 归零（零 `Thread.sleep`）。已在 `OPEN` 时取得 Lease 的在途操作可正常完成；新请求全部被拒。
   - **释放**：在 `worker` 的 `finally` 中严格早于 `call.resolve()` / `call.reject()` 调用 `opLease.release()`（`RejectedExecutionException` 路径亦同步释放），确保调用方收到回调瞬间计数准确归零；多次重复 `release()` 幂等无副作用。
2. **`ConnectionLease`（跨 Bridge SQLCipher 实例连接租约）**
   - **获取**：`unlock()` 在 `openStorage()` 打开 SQLCipher 前，在 `stateLock` 下验证 `state == OPEN && barrierEpoch == opLease.acquiredBarrierEpoch` 后登记至 `activeConnections`；打开后再次确认 epoch 未变，否则立刻 `closeStorage()` 撤销。
   - **释放**：`closeStorage()`（`close()`、`revoke()`、`handleOnDestroy()`、`drainAndRevokeAllInstances()`、`unlock()` 失败回滚）在 `finally` 中幂等释放。
3. **`TransactionLease`（跨 Bridge SQLite 事务租约）**
   - **获取**：`begin()` 在 `database.beginTransactionNonExclusive()` 前，在 `stateLock` 下验证 `state == OPEN && barrierEpoch == opLease.acquiredBarrierEpoch` 后以 `txId` 登记至 `activeTransactions`（`beginTransactionNonExclusive` 失败时立即释放）。
   - **释放**：`commit()`、`rollback()`/`endRollback()` 或 `closeStorage()`（安全回滚未提交事务）在 `finally` 中幂等释放。`markClosedAfterDrain(false)` 强制校验 `activeOperations == 0 && activeConnections == 0 && activeTransactions == 0` 后方允许进入 `CLOSED`。

---

## 四、锁顺序、死锁分析与 Android 进程边界

### 4.1 同步资源与严格偏序（DAG）

涉及 4 类同步/执行单元：
- `L1`：`KanataM6RestoreBridgePlugin.WORKER`（单线程恢复编排器）
- `L2`：`KanataDurableTxControl.control.lock`（进程内 `ReentrantLock` + 跨进程 `FileChannel.lock()`）
- `L3`：`KanataSqlitePlugin.worker`（每实例单线程 SQLite/SQLCipher 执行器）
- `L4`：`KanataSqlitePlugin.AdmissionManager.stateLock`（叶子内存锁 + `drainedCondition`）

严格规则：
1. **`L4 (stateLock)` 永远是叶子锁**：持 `L4` 期间绝不获取 `L2`、绝不执行磁盘/Keystore I/O、绝不调用外部回调/测试 Hook、绝不等待 `L3` 的 `CountDownLatch`/`awaitTermination`。
2. **`awaitInFlightOperationsDrained()` 不阻塞 Lease 释放**：`drainedCondition.awaitNanos(...)` 挂起时原子释放 `L4`，工作线程 `L3` 随时可获取 `L4` 释放 `OperationLease` 并 `signalAll()`。
3. **等待 `L3` 时不持 `L4` 也不持 `L2`**：`drainAndRevokeAllInstances()` 在不持有任何锁的前提下向各 `L3` 投递 `closeStorage()` 并等待完成；`L3` 释放 `TransactionLease`/`ConnectionLease` 时仅短持 `L4`。
4. **`L4` 与 `L2` 零嵌套**：`initializeFromAuthoritativeState` / `reopenAfterVerifiedFinalized` / `reopenIfVerifiedUnchangedReady` 均先在 `L4` 读取 `observedEpoch` 后立即释放 `L4`，再在无 `L4` 下执行 `KanataDurableTxControl.probe()`（内部获取/释放 `L2`），最后重获 `L4` 做 `observedEpoch` CAS 更新（若期间发生并发 `closeAdmission()` 则严格放弃开放）。
5. **等待图无环**：`L4` 出度为 0、`L2` 出度为 0、`L3 → {L2, L4}`、`L1 → L3` 且 `L1 → {L2, L4}`，构成严格 DAG，不存在循环等待死锁可能。

### 4.2 多进程边界审查（结合 AndroidManifest）

- `android/app/src/main/AndroidManifest.xml`：全部生产组件（`MainActivity`、各 Widget Provider/Service、`TodoReminderReceiver`、`FileProvider`）均运行于默认主进程，且仅 `MainActivity` 注册并承载 `KanataSqlitePlugin`。Todo Widget / Reminder 访问 SharedPreferences，已由 `KanataDurableTxControl` + 跨进程 `control.lock` 保护，不打开 SQLite DB。
- `docs/qa/kanata-sqlite-m6/syntheticDebug/AndroidManifest.xml`（仅 isolated synthetic debug）：
  - `:m6sharerecv`（`KanataM6ShareReceiverActivity`）：仅读取 `ACTION_SEND` 流计算 SHA-256，不访问 SQLite。
  - `:m6worker`（`KanataM6KillableWorkerService`）：仅用于测试模拟跨进程 exporter/importer/CAS/SIGKILL，不承载 `KanataSqlitePlugin`。
- **双层跨进程防护**：进程内静态 `AdmissionManager` 线性化封闭单主进程内 drain→GATE 竞争窗口；跨进程与进程重启冷启动由磁盘持久化权威 `head.json` + 跨进程 `control.lock` + 冷启动 `UNINITIALIZED` 读盘初始化共同兜底，不单独依赖内存静态变量。

---

## 五、SQLite 入口覆盖清单（`KanataSqlitePlugin.java`）

| 入口 / 方法 | 覆盖方式 | Admission 非 OPEN 行为 |
| --- | --- | --- |
| `load()` | 注册至 `ACTIVE_INSTANCES`；仅 `activated()` 时执行 `initializeAdmissionFromAuthoritativeState()` | 普通 APK 零副作用；非 READY 态保持 `CLOSED` |
| `handleOnResume()` | 仅设置 `foreground = true`，绝不修改 Admission 状态 | 保持原状态（无法绕过） |
| `handleOnPause()` / `handleOnDestroy()` | 撤销并异步 `closeStorage()` 释放连接/事务 Lease；销毁待关闭完成后移除实例，drain 中若 worker 已关闭则 `awaitTermination` 等待彻底结束 | 保持 Fail-Closed，确保无泄漏连接 |
| `dispatch(...)` | 所有 `@PluginMethod` 统一入口，提交 `worker` 前原子获取 `OperationLease`；执行完毕先 `opLease.release()` 与清理 `kek` 再 `call.resolve/reject` | 立即拒绝 `KANATA_SQLITE_ADMISSION_CLOSED`，不进入 `worker` |
| `@PluginMethod prepare` | 经 `dispatch` + 内部二次 `isStillOpenForEpoch` 校验 | 拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod unlock` | 经 `dispatch` + `isStillOpenForEpoch` + `tryRegisterConnectionLease` + `openStorage` 后再检 epoch（失败 `closeStorage` 释放连接） | 拒绝新连接 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod completeOpen` | 经 `dispatch` + 双次 `isStillOpenForEpoch`（保护 `inspect()` 与删除 `creation.pending`） | 拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod begin` | 经 `dispatch` + `isStillOpenForEpoch` + `verifyPinnedAuthoritativeRoute` + `tryRegisterTransactionLease` | 拒绝新事务 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod query` | 经 `dispatch`（在途已获 Lease 的读操作可正常完成并被排空等待） | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod execute` | 经 `dispatch` + `verifyPinnedAuthoritativeRoute`（在途操作纳入排空） | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod commit` | 经 `dispatch` + `executeOrdinaryWriteUnderFence` + `finally` 释放 `TransactionLease` | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod rollback` | 经 `dispatch` + `endRollback()` `finally` 释放 `TransactionLease` | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod health` | 经 `dispatch`（`inspect()` 内部事务受 `OperationLease` 排空管理） | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED` |
| `@PluginMethod close` | 经 `dispatch`（仅成功获 Lease 后递增 `epoch` 并执行 `closeStorage()`） | 新请求拒绝 `KANATA_SQLITE_ADMISSION_CLOSED`（由 drain 接管关闭） |

---

## 六、所有 drain 调用点清单

| 调用点 | 文件位置 | 完整行为 |
| --- | --- | --- |
| `KanataSqlitePlugin.drainAndRevokeAllInstances()` | `KanataSqlitePlugin.java` | 定义：内部强制先 `closeAdmission()` → `awaitInFlightOperationsDrained()` → 逐实例递增 `epoch` 并等待 `closeStorage()`（含销毁中实例 `awaitTermination`） → 校验三类 Lease 全 0 后置 `CLOSED`（异常时 Fail-Closed） |
| `KanataM6RestoreBridgePlugin.executeBeginGateAndDrain(...)` / `beginGateAndDrain(...)` | `KanataM6RestoreBridgePlugin.java` | `closeAdmission` → `awaitInFlightOperationsDrained` → `drainAndRevokeAllInstances` → `probe` → 核验 `previousGeneration` → 持久化 `STATE_GATE` → 保持 `CLOSED`（I-06 Fail-Closed） |
| `KanataM6RestoreBridgePlugin.prepareRecoveryDecision(...)` | `KanataM6RestoreBridgePlugin.java` | 不可收敛时 `closeAdmission()`；已 `READY` 时 `reopenAfterVerifiedFinalized()`；恢复路径先 `closeAdmission()` → 验证密码 → `awaitInFlightOperationsDrained()` → `drainAndRevokeAllInstances()` → 推进至 `STATE_DECISION` 并保持 `CLOSED` |
| `KanataM6RestoreBridgePlugin.executeAuthoritativeColdStartRecovery(...)` | `KanataM6RestoreBridgePlugin.java` | 不可收敛时 `closeAdmission()`；已 `READY` 时 `reopenAfterVerifiedFinalized()`；恢复路径先 `closeAdmission()` → 验证密码 → `awaitInFlightOperationsDrained()` → `drainAndRevokeAllInstances()` → 收敛至 `STATE_FINALIZED` → `reopenAfterVerifiedFinalized()` → 退役世代 GC |
| `KanataM603R2FinalRemediationTest.r03_authoritativeRoutingAndFullNativeFenceEnforcement()` | `KanataM603R2FinalRemediationTest.java` | R2 回归测试调用点（内部自动执行关闭+排空+撤销，测试隔离时重置） |

---

## 七、测试执行与诚实覆盖矩阵

### 7.1 本地已执行测试结果

| 类别 | 实际执行环境 | 测试套件 / 命令 | 结果 | 耗时 / 统计 |
| --- | --- | --- | --- | --- |
| Web 全量门禁 | 本地 Windows (Node v24.14.1) | `npm run check`（ESLint + Node + Vitest + `vue-tsc` + `tsc -p tsconfig.contracts.json` + Vite Build） | **PASS** | 0 error（含 `tests/RestoreCoordinator.spec.js`、`tests/KanataM603R2UnifiedCoordinator.spec.js`、`tests/kanataSqliteDriver.test.js`） |
| 普通 Android 构建与单测 | 本地 Windows (JDK 21 / Gradle 8.14.3) | `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` | **PASS** | 0 failed |
| Synthetic Release 阻断 | 本地 Windows (Gradle 8.14.3) | `.\gradlew.bat -PkanataM2Synthetic=true -PkanataM6Synthetic=true :app:assembleRelease` | **PASS（按预期阻断）** | Exit Code `1` (`assembleRelease not found`) |
| **R3-01 新增确定性套件** | **本地 Android API 34**（`Codex_Todo_WebView34` / `emulator-5558`） | `KanataM603R3AdmissionBarrierTest`（Test 1–4） | **PASS (4/4)** | `137.942s`（0 failed, 0 skipped） |
| **R2 及受影响全量回归** | **本地 Android API 34**（`Codex_Todo_WebView34` / `emulator-5558`） | `KanataM603R2FinalRemediationTest` (6/6) + `KanataM603N05DurableTxControlTest` (6/6) + `KanataM603EndToEndRemediationTest` (6/6) + `KanataSqliteTransactionTest` (1/1) | **PASS (19/19)** | `507.796s`（0 failed, 0 skipped） |

### 7.2 R3-01 测试明细分项（API 34 实测日志）

```text
11-29 04:50:04.958  7252  7276 I KanataM603R3: R3_TEST02_LIFECYCLE_AND_LEASES=PASS        (49.233s)
11-29 04:50:32.424  7252  7276 I KanataM603R3: R3_TEST01_PRE_GATE_ADMISSION_RACE=PASS     (26.966s)
11-29 04:51:26.130  7252  7276 I KanataM603R3: R3_TEST03_FAILURES_AND_COLD_START=PASS     (53.567s)
11-29 04:51:31.371  7252  7276 I KanataM603R3: R3_TEST04_LEGACY_COMPATIBILITY=PASS        (5.187s)
```

### 7.3 本地尚未执行项

- **Android API 24 / 25 测试**：本次 R3-01 本地未重跑。保留此前 M6-02 的 API 24/25 兼容性证据；R3-01 新增 Admission 仪器套件未在 API 24/25 单独执行。不得把 API 33/34 结果外推为 API 24/25 的 R3-01 实测。

### 7.4 远端 Quality CI 补充证据（2026-11-29）

R3-01 推送后，GitHub Actions Quality Run `46228732856` 已在代码 Commit `0b2b1cf86c663316548770227334abb6c2efd00b` 上完成：

| Job | 结果 | 备注 |
| --- | --- | --- |
| `android` | **PASS** | 普通 Android Debug 构建与仪器回归成功 |
| `web` | **PASS** | Web 全量门禁成功 |
| `m6-synthetic-android (33)` | **PASS** | 68/68 仪器测试完成，0 failed，0 skipped |
| `m6-synthetic-android (34)` | **PASS** | 68/68 仪器测试完成，0 failed，0 skipped |

**远端 Job 日志：**

- API 33 Job ID：`141239522945`；Gradle `BUILD SUCCESSFUL`。
- API 34 Job ID：`141239523231`；Gradle `BUILD SUCCESSFUL`。
- 两个 Synthetic Job 日志均显示 68 项测试完成，0 failed、0 skipped。
- Synthetic Release 阻断检查按预期失败，属于负向门禁；后续仪器测试与 Job 最终结果均成功。

**Artifacts：**

| Artifact | ID | 大小 | 状态 |
| --- | ---: | ---: | --- |
| `m6-synthetic-api33-reports` | `15297711814` | 905,976 bytes | 未过期 |
| `m6-synthetic-api34-reports` | `15297239394` | 1,157,789 bytes | 未过期 |
| `android-test-reports` | `15296907386` | 15,288,556 bytes | 未过期 |

[Quality Run 46228732856](https://github.com/Zhoubin601/ForMyself/actions/runs/46228732856)

本补充只更新 R3-01 的远端验证事实。它不关闭 R03-02 / R03-03，也不构成 M6-03 最终签核。
