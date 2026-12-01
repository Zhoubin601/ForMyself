# Kanata SQLite M6-03 最终持久写入屏障与整体验收报告

- **任务编号**：`KANATA-M6-03-AI-EXECUTION-2026-11-29`
- **项目 / 仓库**：ForMyself / Kanata SQLite（`Zhoubin601/ForMyself`）
- **执行分支 / 隔离工作树**：`m6/03-r3-writer-barrier`（`.worktrees/kanata-m6-03-r3`）
- **任务基线 HEAD**：`262f6461c6e692bde6cf00690e2b4779220996f5`
- **历史 R3-01 代码基线**：`0b2b1cf86c663316548770227334abb6c2efd00b`（历史 CI Run `46228732856` 仅作 R3-01 基线参考，不冒充最终代码结果）
- **最终实现代码 Commit SHA**：`8954dd4a29cc1dcd848221c428915dca832fcda6`（本次远端 CI 的 `head_sha` 与其完全一致）
- **当前最终代码状态**：已提交并推送；实现代码由任务基线之后的 4 笔提交构成，最终实现 SHA 已通过同 SHA 远端 Quality CI 4/4
- **最终交付状态**：**`ACCEPTED / M6-03 CLOSED`**（GPT-6.2 独立终审日期：2026-11-30；本签核仅覆盖 M6-03，M6-04 / M6-05 仍为 `NOT STARTED`，M6 整体尚未关闭）

---

## 一、冻结范围守恒与基线核验

| 守恒项 | 预期要求 | 实际核验结果 | 状态 |
| --- | --- | --- | --- |
| 普通生产包 `KANATA_M2_SYNTHETIC` | `false` | `android/app/build.gradle` 保持默认 `false`；普通 APK 12/12 仪器测试通过且不建 `controlRoot`（AND-16） | PASS |
| 默认存储路由 `kanataCanonicalStorage` | `'legacy'` | 未改动，`KanataM603R3AdmissionBarrierTest` + `ArchitectureContractTest` 确认 | PASS |
| Schema 001–005 / 50 表目录 | 零修改 | 未触碰 Schema SQL 与目录脚本 | PASS |
| KPB1 v1 格式 / M6-01 / M6-02 / R01 / R02 | 零破坏 | 仅保留复用；`KanataM603R2FinalRemediationTest` 等 36/36 全通过 | PASS |
| Todo `revision` / CAS / stale-widget 语义 | 零破坏 | `TodoRepository` 仅外包 `WriterLease`，`TodoNativeTest` 4/4 与 `AND-01~03` 通过 | PASS |
| Synthetic Release 负向阻断 | 必须拒绝构建 | `-PkanataM2Synthetic=true -PkanataM6Synthetic=true :app:assembleRelease` 退出码 `1`（`Task 'assembleRelease' not found`） | PASS |
| 主工作树与用户未跟踪文件 | 严格保留不覆盖 | 全程在独立 worktree `.worktrees/kanata-m6-03-r3` 内实施，未执行 `reset`/`clean` | PASS |

---

## 二、R03-02 与 R03-03 架构实现与改动清单

### 2.1 R03-02：统一 JS 持久写入准入屏障 + Native Commit-Backed 适配器

1. **统一 JS Writer Admission Coordinator**：`src/platform/storage/writerAdmission.js`
   - 完整实现 `OPEN -> CLOSING -> CLOSED -> OPEN` 线性化状态机与不可伪造 `WeakSet` 私有令牌（`drainToken` 与 `leaseToken`）。
   - 普通写入与多步逻辑批次分别通过 `acquireLease` / `withWriteLease` / `withBatchLease` 获取租约并在 `finally` 中幂等释放；严禁通过公开参数（如 `{ recovering: true }`）伪造绕过。
   - `closeAndDrain()` 原子切入 `CLOSING`，拒绝所有新普通写入，向注册的内部 drain hook 签发当次 epoch 专属 `drainToken`，零轮询零 sleep 确定性等待在途租约归零，进入 `CLOSED`；即使处于 `CLOSED` 再次调用也单调递增 `barrierEpoch`（消除与 `reopenAfterVerifiedReady()` 的 TOCTOU 竞争，绝不回退 `CLOSED -> CLOSING`）。
   - Drain 失败或超时严格 Fail-Closed 保持 `CLOSED`，阻止建立 Native GATE。
2. **Native 持久写桥接与 Preferences 原子提交**：`src/platform/storage/nativeDurableWriter.js`、`android/app/src/main/java/com/yubin/formyself/KanataDurableWriterPlugin.java`（注册于 `MainActivity.java`）、`src/platform/storage/preferences.js`、`src/platform/storage/preferenceRepository.js`
   - Android 端 `preferenceStorage.set/remove` 优先通过 `KanataDurableWriter.setPreference/removePreference` 落盘，在 `KanataDurableWriterCoordinator` 的 `WriterLease` 与 `KanataDurableTxControl.control.lock` 持有期内完成权威 fence 核验与 `SharedPreferences("CapacitorStorage").edit()...commit()` 原子提交及返回值校验；普通未初始化 APK 保持零副作用。
   - Web 端保留 `@capacitor/preferences` 串行队列并完整受 JS `writerAdmission` 保护。
3. **SecureCredentials 双层全生命周期租约**：`src/platform/security/secureCredentials.js`
   - `storeApiKey()` 与 `storeMasterPassword()` 同时申请 JS `WriteLease` 与 Native `KanataDurableWriter.acquireCredentialWriteLease`（绑定权威 `(ownerId, scope, activeGenerationId, epoch)` 且带 TTL 防孤儿租约永久死锁），覆盖 `setCredentials` 到 `getCredentials` 读回验证全过程，在 `finally` 中幂等释放；失败/读回不一致不伪造成功。
4. **应用层 Store 与持久化仓库全打通**：
   - `src/platform/storage/storePersistence.js`：接入 `writerAdmission` 租约与实例级 drain hook，保留失败待写数据与错误状态。
   - `src/stores/settings.js`：保留公开 API 在 `restoreState.blocked` 下的阻断语义；通过内部注册的 `drainToken` 路径在 `CLOSING` 阶段排空已接受的防抖 preference 与 `pendingApiKey` 队列（且在失败时保留待写值与重试语义）；`updateRequireAppUnlock`、`loadAiSettings` 迁移与 `restoreBackupSnapshot` 纳入 `withBatchLease`。
   - `src/stores/auth.js`：`saveVerifier`、`provisionBiometricCredential`、`finalizeLegacyMigration`、`commitPasswordChange` 及 `unlockWithBiometric` 的 binding 清理与失败补偿全部受 `withBatchLease` 约束，禁止 `CLOSED` 后越界补偿写入。
   - `src/features/vault/vaultStore.js`：先获 `writerAdmission.acquireLease` 再入 `pendingSaves`（堵住 `CLOSING` 期间偷渡入队），`restoreRecords`/`reencrypt` 纳入 `withBatchLease`，watcher 同时校验 `!restoreState.blocked && writerAdmission.isOpen()`，并注册 `store:passwordVault` 内部 drain hook。
   - `src/features/todo/todoRepository.js`、`src/features/chat/storage/kanataRepository.js`、`src/features/chat/kanataStore.js`：全部接入 `writerAdmission` 租约与 `drainToken` 传递。
   - `src/composables/settings/useBackupSettings.js`、`src/application/kanataSyntheticRestoreWiring.js`、`src/main.js`：
     - 严格按序执行：`restoreState.blocked = true` → `writerAdmission.closeAndDrain()`（含 `drainLoadedApplicationStores(drainToken)`）→ 失败则中止不建 GATE 且维持 Fail-Closed（含 `restoreState.blocked = true`）→ Native `beginGateAndDrain` → `PREPARED` → `DECISION` → `Apply/Verify` → `FINALIZED` → 复核 Native 权威 `FINALIZED + READY + activeGenerationId + legacyInventory.clean + unconfirmed.length === 0 + KanataDurableWriter.state === 'OPEN'` → `writerAdmission.reopenAfterVerifiedReady()` → 派生同步。
     - 预建 GATE 失败仅对白名单只读 CAS 错误（`CAS_SEQUENCE_MISMATCH`/`CAS_DIGEST_MISMATCH`/`CAS_OWNER_OR_EPOCH_MISMATCH`/`CAS_TXN_MISMATCH`/`CAS_EPOCH_STALE`）在复核盘面未变 READY 且 Native Writer 已重开后允许重开；`WRITER_DRAIN_TIMEOUT` 或 I/O 异常严格保持 `CLOSED` 与 `blocked = true`。
     - `main.js` 冷启动 `probeRecovery` 区分 Synthetic Native 控制面（blocked 时保持 `writerAdmission` `CLOSED`）与普通生产包/Web 传统 JSON 恢复（`restoreState.blocked = true` 阻断普通 UI 写，同时放行 `RestoreCoordinator.recover()` 重放避免死锁）。
5. **契约与类型同步**：更新 `src/application/contracts.d.ts` 与 `tests/types/contracts.ts`，通过 `vue-tsc` 与 `tsc -p tsconfig.contracts.json` 零错误检查。

### 2.2 R03-03：Android 后台与 Widget 全路径持久写入屏障

1. **进程级 Native Writer Admission Coordinator**：`android/app/src/main/java/com/yubin/formyself/KanataDurableWriterCoordinator.java`
   - 严格无环锁序（DAG）：`L1 (KanataM6RestoreBridgePlugin.WORKER)` → `L2 (TodoReminderReceiver.LOCK / TodoRepository.LOCK)` → `L3 (KanataDurableTxControl.control.lock)` → `L4 (KanataDurableWriterCoordinator.STATE_LOCK 叶子锁)`；绝不在 `STATE_LOCK` 内持有 `control.lock`、做磁盘/Keystore I/O 或调用外部回调。
   - `UNINITIALIZED / OPEN / CLOSING / CLOSED` 四态；冷启动首次写按权威磁盘状态惰性初始化（普通未初始化 APK 不建 `controlRoot` 零副作用；存在 GATE/PREPARED/DECISION/损坏/旧日志冲突时立即转 `CLOSED`）。
   - `closeAdmission()` 与 `markClosed()` 无条件递增 `barrierEpoch`；`awaitInFlightWritersDrained()` 使用 `Condition.awaitNanos` 确定性等待（零 `Thread.sleep`），支持对带 `ttlMs > 0` 的孤儿凭据租约自动清理同时保持普通写入租约（`ttlMs == 0`）确定性超时 Fail-Closed（`WRITER_DRAIN_TIMEOUT`）。
   - 包级私有 `executeWithExistingLeaseUnderFence(WriterLease, ...)` 与 `commitSharedPreferencesWithExistingLease(WriterLease, ...)` 在 `STATE_LOCK` 内强制校验调用方持有未释放的活跃 `WriterLease`，防止绕过。
2. **后台与 Widget 全部写入入口整改**：
   - `TodoRepository.java`：普通写入（`compareAndSet`/`toggleCompleted`/`setCompleted`）统一先获 `WriterLease` 再进入 `executeOrdinaryWriteUnderFence`，完整保留 `revision`/CAS/`TODO_STALE_WIDGET` 语义。
   - `TodoReminderReceiver.java`：删除单次 `assertOrdinaryWriteAllowed()`；`onReceive` 与 `reschedule` 全程持有 `WriterLease`；`TodoReminders/ids` 在 `control.lock` 内通过 `commitEditorChecked` 原子提交校验，仅成功后在锁外执行 AlarmManager/NotificationManager 派生同步，绝不无锁回退。
   - `TodoWidgetProvider.java`：`refreshWithFence` 在 `TodoWidgetService.publish(items)` 与 `RemoteViews` 更新**之前**通过已持 `WriterLease` 在 `control.lock` 内核验 fence；`TodoWidgetDisplay` 的 `initialized-*`/`layout-version-*` 采用 `commit()` 严格校验；`onDeleted` 持 `WriterLease` 统一清理。
   - `TodoWidgetAnimation.java`：注册 `ON_CLOSING_LISTENERS` 在 `CLOSING` 时立即取消挂起帧；`startBatch`、`executeTickOnce`、`forget` 全部在修改 `displayed`/推送 `partiallyUpdateAppWidget` 之前于 `control.lock` 内核验 fence 并用 `commit()` 校验写入。
   - `TodoWidgetSpacing.java` & `TodoWidgetService.java`：`forWidget`、`forWidgetChecked`、`forget` 均走 `KanataDurableWriterCoordinator` + `commit()` 校验；被 fence 拒绝时绝不落盘，仅安全返回纯内存布局。
   - `ArchiveFileBatchPlugin.java`：变更类批量操作接入 `KanataDurableWriterCoordinator.executeFencedOrdinaryWrite(...)`，纳入进程级租约排空与 fence 保护。
   - `KanataM6RestoreBridgePlugin.java`：`executeBeginGateAndDrain`、`prepareRecoveryDecision`、`executeAuthoritativeColdStartRecovery`、`finalizeTransaction` 全部联动关闭/排空/核验重开 `KanataDurableWriterCoordinator`，并显式检查 `reopenAfterVerifiedFinalized` 布尔返回值（失败抛 `WRITER_ADMISSION_REOPEN_FAILED`）。
3. **CI 门禁脚本更新**：`docs/qa/kanata-sqlite-m6/run-m6-ci.sh`
   - 保留原有全部 17 个 `TEST_CLASSES`，新增 `KanataM603R3BackgroundWriterBarrierTest` 与 `KanataM603R3WebViewWriterBarrierE2ETest`（共 19 个类），并补充日志采集 tag `KanataM603R3Bg`、`KanataM603R3E2E`。

---

## 三、两轮独立代码审查及整改闭环

在首轮实现与测试通过后，按任务书要求由两轮独立审查子代理分别执行深度审计，全部 BLOCKER 与 MAJOR 问题均已修复并补齐自动化回归测试：

### Round 1（独立安全与并发正确性审查）
| 编号 | 级别 | 发现摘要 | 修复状态与验证 |
| --- | --- | --- | --- |
| R1-B1 | BLOCKER | `vaultStore.js` 在获取 lease 前写入 `pendingSaves` 且 watcher 未检 `writerAdmission.isOpen()`，存在 `CLOSING` 偷渡写入风险 | 已修复：`acquireLease` 前置于 `pendingSaves.set`，watcher 校验 `isOpen()`，`restoreRecords`/`reencrypt` 走 `withBatchLease`；`REG-01` 验证通过 |
| R1-B2 | BLOCKER | `useBackupSettings.js` 在 `drainLoadedApplicationStores` 中重复无 token 调用 `vaultStore.flush()` | 已修复：移除重复调用，统一由 `store:passwordVault` drain hook 使用 `drainToken` 排空 |
| R1-B3 | BLOCKER | `kanataSyntheticRestoreWiring.js` 在 `WRITER_DRAIN_TIMEOUT` 后错误尝试重开 JS Admission，导致 JS OPEN / Native CLOSED 脑裂且 `state.blocked` 被误清 | 已修复：仅对预持久化只读 CAS 错误白名单且确认 `KanataDurableWriter.state === 'OPEN'` 才允许重开，且 `nativeControlJournal.inspect/abortPrepared` 在 `!writerAdmission.isOpen()` 时保持 `state.blocked = true`；`REG-02` 验证通过 |
| R1-B4 | BLOCKER | JS `writerAdmission.js` 与 Java `KanataDurableWriterCoordinator.java` 在已处于 `CLOSED` 时再调 `close*` 未递增 `barrierEpoch`，且 JS 存在 `CLOSED -> CLOSING` 风险 | 已修复：两端 `close*`/`markClosed` 无条件递增 `barrierEpoch`，禁止 `CLOSED -> CLOSING` 回退；`JS-17` & `REG-03` 验证通过 |
| R1-B5 | BLOCKER | `kanataRepository.js` 与 Android `ArchiveFileBatchPlugin.java` 未接入统一 `WriterAdmission` 租约与 drain | 已修复：两端完整接入 `writerAdmission`（含 `drainToken` 传递）与 `KanataDurableWriterCoordinator.executeFencedOrdinaryWrite`；`REG-04` 与 `ArchiveFileBatchTest` 4/4 验证通过 |
| R1-B6 | BLOCKER | `settings.js` 在途无 token 写失败时授权 drain 未兜底重试 | 已修复：`isAuthorizedSettingsToken` 同时接受 `drainToken` 与有效 `WriterLease`，授权 drain 捕获旧无 token 失败并重排 pending |
| R1-M1 | MAJOR | Native 凭据租约 `ttlMs` 未在 `awaitInFlightWritersDrained` 中过期清理 | 已修复：`pruneExpiredLeasesAndComputeNextExpiryNanosLocked()` 自动清理 `ttlMs > 0` 过期租约，保留 `ttlMs == 0` 确定性超时语义 |
| R1-M2 | MAJOR | `activeNativeTx.localMasterPassword` 异常路径清理不彻底 | 已修复：全部异常与 `finally` 路径主动清空密码字符串引用 |
| R1-M3 | MAJOR | `main.js` 与 `verifyNativeReadyForReopen` 未校验 `unconfirmed.length > 0` | 已修复：均增加 `Array.isArray(unconfirmed) && unconfirmed.length > 0` 门禁 |
| R1-M4 | MAJOR | `TodoWidgetProvider.refreshWithFence` 与 `TodoWidgetAnimation.executeTickOnce` 在核验 fence 前修改静态缓存/内存态 | 已修复：在 `publish`/`displayed.put`/`partiallyUpdateAppWidget` 之前在 `control.lock` 内核验 fence |
| R1-M5 | MAJOR | `*WithExistingLease*` 为 `public` 且未校验调用方持有有效 `WriterLease` | 已修复：收窄为 package-private 并强制传入并在 `STATE_LOCK` 内验证活跃 `WriterLease` |
| R1-M6 | MAJOR | `KanataM6RestoreBridgePlugin` 忽略 `reopenAfterVerifiedFinalized` 布尔返回值且 drain 超时未将双协调器同步置 `CLOSED` | 已修复：校验返回值（失败抛 `WRITER_ADMISSION_REOPEN_FAILED`），drain 失败调用 `markClosed()` |

### Round 2（独立范围、冻结边界与回归测试审查）
| 编号 | 级别 | 发现摘要 | 修复状态与验证 |
| --- | --- | --- | --- |
| R2-B1 | BLOCKER | 普通生产包/Web 冷启动若存在旧版 `restore-v1.enc`，`main.js` 保持 `writerAdmission` `CLOSED` 会导致传统 `RestoreCoordinator.recover()` 在 `apply(target)` 处死锁 | 已修复：`main.js` 仅在 Synthetic Native 控制面存在时将冷启动 blocked 锁定至 `writerAdmission=CLOSED`；普通生产包/Web 保持 `restoreState.blocked=true` 阻断 UI 写并允许 `RestoreCoordinator.recover()` 顺利完成；`REG-05` 验证通过 |
| R2-M1 | MAJOR | `useBackupSettings.js` 重复 `vaultStore.flush()`（同 R1-B2） | 已修复 |
| R2-M2 | MAJOR | `KanataM603R3BackgroundWriterBarrierTest` 中 AND-07（`active` 为空）与 AND-09（`AppWidgetOptions` 空 Bundle）存在弱断言假阳性风险 | 已修复：AND-09 先在 `OPEN` 态用真实有效 `Bundle` 正向验证落盘，再在 `GATE` 态验证拦截；AND-07 注入真实活跃 transition 后验证 `executeTickOnce` 被 fence 拦截且清空 `active`、零落盘 |
| R2-m1/m2 | MINOR | E2E 脚本残留无效 `waitFor` 行；未显式断言防抖 `themeSettings` 在 GATE 前落盘 | 已修复：清理残留代码，并在 `setTestAfterDrainBeforeGateHook` 显式校验 `my_theme_settings` 包含 `"peach"` |

---

## 四、实际测试执行记录与结果汇总

### 4.1 Web / JS / TypeScript 全量检查（本地最终代码）

| 命令 | 结果 | 明细 |
| --- | --- | --- |
| `npm run lint` | **PASS** | 0 errors（60 条项目既有 warning，本次改动零新增 error） |
| `npm test` | **PASS** | **820 / 820** passed（0 failed，0 skipped） |
| `npm run test:component`（Vitest） | **PASS** | **49 / 49** 测试文件，**467 / 467** 用例通过（含 `tests/KanataM603R3WriterBarrier.spec.js` **23 / 23**：JS-01～JS-18 + REG-01～REG-05） |
| `npm run typecheck` | **PASS** | `vue-tsc --noEmit -p tsconfig.json` + `tsc --noEmit -p tsconfig.contracts.json` 0 errors |
| `npm run build` + `npx cap sync android` | **PASS** | Vite 生产构建成功（800ms），Web 资产同步至 Android 工程成功 |

### 4.2 Android 构建、单测、负向门禁与 API 34 真机/模拟器测试（本地最终代码）

运行环境：Android API 34（Android 14，AVD `Codex_Todo_WebView34`，fingerprint `google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys`，WebView `com.google.android.webview 113.0.5672.136`）。

| 测试项 / 命令 | 环境与构建配置 | 实际结果 | 关键证据 |
| --- | --- | --- | --- |
| 普通 APK 单测与构建（`:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`） | 普通包（`KANATA_M2_SYNTHETIC=false`） | **PASS** | `BUILD SUCCESSFUL` |
| Synthetic Release 负向阻断（`-PkanataM2Synthetic=true -PkanataM6Synthetic=true :app:assembleRelease`） | Synthetic 阻断门禁 | **PASS**（按预期拒绝） | 退出码 `1`，`Task 'assembleRelease' not found in project ':app'` |
| 普通 APK 仪器回归（`TodoNativeTest`, `ArchitectureContractTest`, `ArchiveFileBatchTest`, `KanataEventActionCompatibilityTest`） | API 34 模拟器（`com.yubin.formyself`，安装后授予 `POST_NOTIFICATIONS`） | **PASS（12 / 12，0 failed，0 skipped）** | `OK (12 tests)` |
| Synthetic R3 + R2 跨用例串联回归（`KanataM603R3BackgroundWriterBarrierTest` 6 + `KanataM603R3WebViewWriterBarrierE2ETest` 1 + `KanataM603R3AdmissionBarrierTest` 4 + `KanataM603R2FinalRemediationTest` 6） | API 34 模拟器（`com.yubin.formyself.m2qa`） | **PASS（17 / 17，0 failed，0 skipped）** | `docs/qa/kanata-sqlite-m6/local-api34-evidence/r3-and-r2-post-review-logcat.txt`：`AND01_02_03=PASS` ～ `AND16_17_18=PASS`、`R3_WEBVIEW_WRITER_BARRIER_E2E={"part1Messages":42,"part2Messages":55,"status":"PASS"}`、`R3_TEST01..04=PASS`、`R01_R03_REAL_APP_WEBVIEW_E2E`（75 msgs）等全部 PASS |
| Synthetic M6-03 其余 5 个测试类回归（`KanataM603N05DurableTxControlTest` 6 + `KanataM603EndToEndRemediationTest` 6 + `KanataM603RestoreEngineAndCoordinatorTest` 5 + `KanataM603BridgeCapabilityTest` 1 + `KanataSqliteTransactionTest` 1） | API 34 模拟器（`com.yubin.formyself.m2qa`） | **PASS（19 / 19，0 failed，0 skipped）** | `docs/qa/kanata-sqlite-m6/local-api34-evidence/m603-r3-post-review-logcat.txt`：`N05_01..06`、`E2E_01..06`、`M603_01..05`、`M603_BRIDGE_CAPABILITY` 全部 PASS |

> **说明（历史 R3-01 与最终代码 CI 分开记账）**
> - 历史 GitHub Actions Run `46228732856`（代码 SHA `0b2b1cf86c663316548770227334abb6c2efd00b`）仅作为 R3-01 历史基线，不替代本次最终代码证据。
> - 本节的最终 CI 直接绑定实现代码 SHA `8954dd4a29cc1dcd848221c428915dca832fcda6`；此前的待推送占位状态均已由本次终审回填。

### 4.3 最终实现代码 SHA 的远端 GitHub Actions 验证

- **Workflow Run**：[Quality #46247410698](https://github.com/Zhoubin601/ForMyself/actions/runs/46247410698)
- **触发事件**：`push`
- **最终实现代码 SHA**：`8954dd4a29cc1dcd848221c428915dca832fcda6`
- **Run 结果**：`completed / success`
- **运行时间**：`2026-11-29T09:26:22Z` ～ `2026-11-29T12:35:58Z`
- **Job 汇总**：4/4 成功，四个 Job 的 `head_sha` 均对应同一最终实现代码。

| Job | Job ID | 结果 | 原始执行证据 |
| --- | ---: | --- | --- |
| `android` | `141341067576` | **PASS** | 普通 APK 单测与 Debug / AndroidTest APK 构建成功；Android instrumentation + WebView Playwright 步骤成功 |
| `web` | `141341067216` | **PASS** | `npm run check` 成功；Node **820/820**，Vitest **49/49 文件、467/467 用例**通过 |
| `m6-synthetic-android (33)` | `141341067633` | **PASS** | 19 个测试类、**75/75** 通过，0 failed、0 skipped；Synthetic Release 阻断检查成功 |
| `m6-synthetic-android (34)` | `141341066186` | **PASS** | 19 个测试类、**75/75** 通过，0 failed、0 skipped；Synthetic Release 阻断检查成功 |

**普通 Android 包的跳过项说明：**

Android Test XML 共记录 15 项：14 passed、0 failed、1 skipped。唯一跳过项为 `com.yubin.formyself.TodoWidgetHarness#launcherFixture`。该 Harness 通过 `Assume.assumeTrue(action != null)` 实现显式 opt-in；本次标准 CI 未传入 `todoQaAction` 参数，因此按设计跳过。它不属于 M6 Synthetic 19 类 / 75 项强制回归集合；API 33 与 API 34 的强制集合均为 0 skipped。

**CI 日志说明：** Android Emulator / ADB 日志中出现短暂的 daemon 连接、ColorBuffer 等诊断行；对应 Runner 步骤最终成功完成，两个 Synthetic Artifact 的 JUnit XML 均确认 75 项全通过。API 33 的 Synthetic Release 负向检查中出现预期的构建拒绝，门禁步骤本身结论为 success。

**最终 CI Artifact（均未过期）：**

| 用途 | Artifact ID | 名称 | 过期时间 |
| --- | ---: | --- | --- |
| 普通 Android / Playwright 报告 | `15304941272` | `android-test-reports` | `2027-02-27T09:26:22Z` |
| Synthetic API 33 | `15305310878` | `m6-synthetic-api33-reports` | `2027-02-27T09:26:22Z` |
| Synthetic API 34（最终成功 Job） | `15304804770` | `m6-synthetic-api34-reports` | `2027-02-27T09:26:22Z` |

以上 Artifact 的原始 XML 已实际读取核对：API 33 为 75 tests / 19 classes / 0 failures / 0 skipped；API 34 同样为 75 tests / 19 classes / 0 failures / 0 skipped。

---

## 五、F03-01～F03-10 整体验收核对账本

| 编号 | 核对要点 | 权威源码位置 | 对应测试类与方法 | 执行环境 | 结果与证据 |
| --- | --- | --- | --- | --- | --- |
| **F03-01** | 写门禁、Todo/Widget 在途 CAS 排空、GATE 前后普通写入（JS + Android + SQLite） | `writerAdmission.js`, `preferences.js`, `settings.js`, `auth.js`, `secureCredentials.js`, `vaultStore.js`, `kanataRepository.js`, `todoRepository.js`, `KanataDurableWriterCoordinator.java`, `KanataDurableWriterPlugin.java`, `TodoRepository.java`, `TodoReminderReceiver.java`, `TodoWidgetProvider.java`, `TodoWidgetAnimation.java`, `TodoWidgetSpacing.java`, `TodoWidgetService.java`, `ArchiveFileBatchPlugin.java` | `KanataM603R3WriterBarrier.spec.js` (JS-01~18, REG-01~05); `KanataM603R3BackgroundWriterBarrierTest` (AND-01~18); `KanataM603R3WebViewWriterBarrierE2ETest`; `KanataM603R3AdmissionBarrierTest` | 本地 Vitest + API 34 模拟器 | **PASS**（23/23 JS + 11/11 R3 Android，`r3-and-r2-post-review-logcat.txt`） |
| **F03-02** | 恢复专用认证、Vault/Kanata/Settings 损坏绕过、长字段（120k chars）与有界内存 | `KanataM6GenerationStore.java`, `KanataM6RestoreBridgePlugin.java`, `KanataM6StagingRestoreEngine.java` | `KanataM603EndToEndRemediationTest.e2e03_damagedModulesBypassedByRecoveryAuth`, `e2e05_longFieldBoundedMemory` | API 34 模拟器 | **PASS**（`E2E_03_DAMAGED_MODULES_RECOVERY_AUTH`, `E2E_05_LONG_FIELD_BOUNDED` `peakRssKiB=253912`） |
| **F03-03** | SQLite pointer、Todo、Settings/API Key、Vault 部分 Apply 与补偿写入屏障 | `settings.js`, `auth.js`, `secureCredentials.js`, `vaultStore.js`, `kanataSyntheticRestoreWiring.js` | `KanataM603R3WriterBarrier.spec.js` (JS-06/07/08/10/18, REG-01); `KanataM603RemediationF03F04F05.spec.js` (7/7) | 本地 Vitest | **PASS** |
| **F03-04** | GATE / PREPARED / fsync / rename / DECISION / FINALIZED 强杀与冷启动阻断 | `KanataDurableTxControl.java`, `KanataM6RestoreBridgePlugin.java`, `KanataDurableWriterCoordinator.java` | `KanataM603N05DurableTxControlTest.n05_06_sigkillColdStart`, `KanataM603EndToEndRemediationTest.e2e02_sigkillAutonomousRecovery`, `KanataM603R3BackgroundWriterBarrierTest.and13_14_15_*`, `KanataM603R3WebViewWriterBarrierE2ETest` (`:m6worker` DECISION SIGKILL) | API 34 模拟器 | **PASS**（`N05_06_SIGKILL_COLD_START`, `E2E_02_SIGKILL_AUTONOMOUS_RECOVERY`, `AND13_14_15=PASS`, `R3_WEBVIEW_WRITER_BARRIER_E2E`） |
| **F03-05** | 清理中断、FINALIZED 后清理失败与派生同步独立重试、验证路由后再重开 | `kanataPortableRestoreCoordinator.js`, `kanataSyntheticRestoreWiring.js`, `KanataM6RestoreBridgePlugin.java` | `KanataM603R3WriterBarrier.spec.js` (JS-14); `KanataM603R2FinalRemediationTest.r01_realAppWebViewEndToEnd*`; `KanataM603RestoreEngineAndCoordinatorTest.m603_03_*` | 本地 Vitest + API 34 模拟器 | **PASS** |
| **F03-06** | `rollbackFailed` / `WRITER_DRAIN_TIMEOUT` / post-DECISION 持续 blocked 与材料保留 | `restoreCoordinator.js`, `kanataSyntheticRestoreWiring.js`, `KanataDurableWriterCoordinator.java` | `KanataM603R3WriterBarrier.spec.js` (JS-11/13/15/16, REG-02); `KanataM603R3BackgroundWriterBarrierTest.and10_11_12_*`; `KanataM603R3AdmissionBarrierTest.test03_*` | 本地 Vitest + API 34 模拟器 | **PASS** |
| **F03-07** | H-04 / H-05 五路径旧日志只读盘点、冲突、损坏、重放、ENOSPC、fsync 失败 | `KanataDurableTxControl.java`, `main.js`, `KanataDurableWriterCoordinator.java` | `KanataM603N05DurableTxControlTest.n05_03_*`, `n05_04_*`; `KanataM603EndToEndRemediationTest.e2e06_*`; `KanataM603R2FinalRemediationTest.r03_readOnlyFivePath*` | API 34 模拟器 | **PASS** |
| **F03-08** | 多次冷启动幂等、未知版本阻断、禁止扫描猜测权威 head | `KanataDurableTxControl.java`, `KanataDurableWriterCoordinator.java` | `KanataM603N05DurableTxControlTest.n05_01_*`, `n05_03_*`; `KanataM603EndToEndRemediationTest.e2e02_*`; `KanataM603R3AdmissionBarrierTest.test03_*` | API 34 模拟器 | **PASS** |
| **F03-09** | 多 owner、双进程 CAS、取消、响应丢失、恢复能力与内部 `drainToken` 不可伪造 | `KanataDurableTxControl.java`, `writerAdmission.js`, `settings.js`, `KanataDurableWriterCoordinator.java` | `KanataM603R2FinalRemediationTest.r02_exclusiveOwnership*`, `r03_preparedImmutableCas*`; `KanataM603N05DurableTxControlTest.n05_05_*`; `KanataM603R3WriterBarrier.spec.js` (JS-02, REG-03) | 本地 Vitest + API 34 模拟器 | **PASS** |
| **F03-10** | 跨隔离目标独立 DEK、旧备份 v1–v12/v13/单项兼容、普通 APK 零副作用与 legacy 隔离 | `main.js`, `KanataDurableWriterCoordinator.java`, `KanataM6GenerationStore.java` | `npm test` (820/820 含 v1–v12 兼容); `KanataM603R3WriterBarrier.spec.js` (REG-05); `KanataM603EndToEndRemediationTest.e2e04_*`; `KanataM603R3BackgroundWriterBarrierTest.and16_17_18_*`; 普通 APK 12/12 | 本地 Node/Vitest + API 34 模拟器 | **PASS** |

---

## 六、未覆盖项、残余风险与 M7 延后事项

### 6.1 本轮未覆盖项与明确披露

1. **真实硬件物理断电**：本轮未执行真实设备物理断电。M6 最终验收合同明确规定该项不属于自动化签核必需条件；模拟器独立进程 SIGKILL、force-stop、I/O 故障注入与冷启动恢复均已执行。
2. **Android API 24 / 25 本轮复测**：本轮 M6-03 未重复执行 API 24 / 25 的 Native Crypto / SQLCipher / SAF 完整兼容矩阵。M6-02 已接受的历史平台证据保持有效；最终平台矩阵仍由 M6-05 按冻结合同执行。
3. **生产数据迁移与普通 APK SQLite 激活**：本轮未执行，也未获授权；继续保持合同禁止边界。

### 6.2 残余风险与 M7 延后项（超出 M6-03 冻结合同范围）

1. **TodoWidgetProvider 主线程 `refreshWithFence` 同步 I/O（M7 延后）**：`TodoWidgetProvider.updateAll` / `update` 保持现有 `TodoWidgetAnimation.MAIN.post(...)` 串行渲染契约以兼容既有 `TodoNativeTest`；后续可在 M7 将 `TodoRepository.read` 与 `control.lock` 文件锁操作剥离到专用后台单线程后，再切回主线程更新 `RemoteViews`。
2. **WebView 崩溃后原生凭据租约清理**：当前通过 `DEFAULT_CREDENTIAL_LEASE_TTL_MS = 60_000L` 与 `pruneExpiredLeasesAndComputeNextExpiryNanosLocked()` 避免永久阻塞；M7 可进一步绑定 `MainActivity` / WebView `RenderProcessGone` 生命周期即时释放。
3. **非 Kanata 传统 JSON 全量备份（普通生产包）的统一 WriterAdmission 协调**：本次保持普通生产包 `RestoreCoordinator` + `restoreState.blocked` 既有稳定路径零回归（见 R2-B1 修复与 `REG-05`）；若 M7 统一将普通生产包迁移至 SQLite 控制面，再一并收口。

### 6.3 M6 阶段边界

| 阶段 | 状态 | 本次签核影响 |
| --- | --- | --- |
| M6-00 | PASS，保持关闭 | 不重开 |
| M6-01 | PASS，保持关闭 | 不重开 |
| M6-02 | PASS，保持关闭 | 不重开 |
| M6-03 | **ACCEPTED / CLOSED** | 本报告签核范围 |
| M6-04 | NOT STARTED | 不属于本次签核 |
| M6-05 | NOT STARTED | 不属于本次签核 |
| M6 整体 | **IN PROGRESS / NOT CLOSED** | 不得标记 M6 CLOSED |

---

## 七、结论

- R01、R02、R03-01、R03-02、R03-03 与 F03-01～F03-10 均通过本轮复核。
- 最终实现代码 SHA `8954dd4a29cc1dcd848221c428915dca832fcda6` 对应的远端 GitHub Actions Quality Run `46247410698` 为 **4/4 Job PASS**。
- API 33 / API 34 Synthetic 回归分别为 **19 类、75/75、0 failed、0 skipped**；Web 的 `npm run check` 成功。
- 机器证据、远端 CI、Artifact、代码差异清单与本报告已完成一致性回填。
- **M6-03 最终裁定：`ACCEPT`；阶段状态：`M6-03 CLOSED`。**
- M6-04 / M6-05 仍未启动；M6 整体保持 `IN PROGRESS`。本签核不授权合并 main、发布 APK、生产数据迁移或普通 APK SQLite 激活。

---

## 八、GPT-6.2 独立终审签核

| 签核字段 | 记录 |
| --- | --- |
| 审查者 | GPT-6.2 |
| 终审日期 | 2026-11-30 |
| 审查对象 | `m6/03-r3-writer-barrier` 最终实现代码 `8954dd4a29cc1dcd848221c428915dca832fcda6` |
| 验收合同 | `KANATA-M6-FINAL-ACCEPTANCE-2026-11-29`（冻结版本 v1） |
| 远端 CI | Quality Run `46247410698`，4/4 Job success |
| 变更清单 | 基线 `262f6461c6e692bde6cf00690e2b4779220996f5` 至最终实现 SHA：4 commits、39 files（26 modified、13 added、0 removed） |
| 未关闭 Blocker | **0** |
| 最终裁定 | **ACCEPT** |
| 阶段状态 | **M6-03 CLOSED** |

### 终审检查记录

1. 复核最终实现代码与 R03 Writer Admission / Native commit-backed writer 的关键实现，重点检查线性化准入、租约排空、`control.lock` 下 fence 核验与持久化提交、Fail-Closed、FINALIZED 后权威核验重开。
2. 复核真实 MainActivity WebView + Native Bridge + SQLCipher 的 R03 E2E 测试，以及 Android 后台 Writer Barrier 确定性并发测试。
3. 复核 R01 / R02 保持项、PREPARED 不可变绑定、旧日志五路径门禁、冷启动恢复与生产隔离边界。
4. 直接核对 GitHub Actions 四个 Job、对应最终实现 SHA、三份主要 Artifact 的有效期及 JUnit XML 原始计数。
5. 对比基线与最终实现的完整 39 文件差异，补齐原机器证据漏记的 `docs/qa/architecture-20261026/native/verify.mjs`（modified）与 `src/platform/storage/restoreStateQaProbe.js`（added），并将 39 个变更路径全部写入机器证据清单。
6. 将普通 Android 测试中的 opt-in `TodoWidgetHarness#launcherFixture` 单项跳过明确披露；API 33 / API 34 强制 Synthetic 测试集合均无跳过。
7. 明确保留真实硬件物理断电未执行、API 24 / 25 本轮未复测及 M7 延后项，不将其包装成已完成测试，也不将合同外事项扩大为 M6-03 阻断项。

### 签核结论

**GPT-6.2：ACCEPT。M6-03 正式关闭。**

本签核仅关闭 M6-03。M6-04、M6-05 仍为 `NOT STARTED`，M6 整体不得标记为 `M6 CLOSED`。本签核不授予生产发布、APK 发布、分支合并或真实用户数据迁移权限。
