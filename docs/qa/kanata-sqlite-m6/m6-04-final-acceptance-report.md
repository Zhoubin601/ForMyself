# Kanata M6-04 最终验收报告（M6-04 / RV-01～RV-04 / R1 / M6-FR-01 终审收尾版）

## 正式终审更新（2026-12-09）

**M6-04 PASS / M6 CLOSED**。GPT-6.2 High 第五轮签核：[最终统一验收报告](m6-final-acceptance-report.md)。最终实现 [`5b02562a3936de0791ed94dfab6176ea8315ed3c`](https://github.com/Zhoubin601/ForMyself/commit/5b02562a3936de0791ed94dfab6176ea8315ed3c)，[同 SHA Quality `48256081511`](https://github.com/Zhoubin601/ForMyself/actions/runs/48256081511) 六项通过。R3-01 维持通过，Native 清理确认复验通过。下方保留先前快照，其 SHA、数值和待签状态均为历史。

<details>
<summary>历史证据快照</summary>

- **任务编号**：`M6-FR-01`（承接 `M6-FINAL-REMEDIATION-R1`、`KANATA-M6-RV-02` 与 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **阶段范围**：M6-04（主密码与本地 KEK 封装轮换、Same-DEK 不变式、Native-only Recovery Chat 权威身份绑定 `R3-01`、Native `FINALIZED` 与跨层清理完成状态解耦 `R3-02`、WAL 真实故障与 51+2 表逻辑校验和、Native Transaction Scope Fail-Closed、生物认证竞态防护、端到端 100k 全链路基准）
- **最终实现 Commit SHA**：`732e70ff1eab01b72f5e4208fb48714ce17bfd11`（前置 R1 归档基线：`0ce713419a4fc1d231fb68ec3241a648d0118bbf` / 实现基线 `8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e`）
- **权威同 SHA CI Run ID**：[`48235311649`](https://github.com/Zhoubin601/ForMyself/actions/runs/48235311649)（**6/6 Jobs `success`**；前置历史 Run：[`47281014197`](https://github.com/Zhoubin601/ForMyself/actions/runs/47281014197)、[`47028402948`](https://github.com/Zhoubin601/ForMyself/actions/runs/47028402948)）
- **开发分支 / 隔离工作树**：`m6/fr-01-remediation` / `.worktrees/kanata-m6-fr-01`
- **当前状态**：`READY_FOR_GPT62_FINAL_REVIEW`（`R3-01`、`R3-02`、`FR-01`～`FR-16`、两轮独立代码审查、全量本地回归及同 SHA 6/6 CI 已全面闭环；`M6 CLOSED` 仅由 GPT-6.2 最终裁决）

---

## 一、`M6-FR-01`（R3-01 & R3-02）终审收尾整改闭环

| 整改编号 | 第三轮终审发现与根因 | 核心整改架构与实现细节 | 权威验证锚点（Run `48235311649` + 本地真机） | 状态 |
|---|---|---|---|---|
| **R3-01：Native-only Recovery Chat 事务身份绑定** | `cleanupPasswordRotation()` 在 JS 控制记录（`slot`）缺失时无法独立从 Native 权威记录取得预绑定目标/历史 Header 摘要、Chat 身份摘要及归档密钥集合，无法排除同密码跨身份 Header 替换或篡改归档集风险。 | 1) **Native 权威身份绑定结构**：在 `KanataDurableTxControl.ControlRecord` 新增受 HMAC-SHA256 `recordDigest` 保护的 `payloadOwnerId` / `payloadEpoch`；在 `KanataM6RestoreBridgePlugin` 规范化绑定对象（`version=1`, `kind`, `scope`, `txnId`, `ownerId`, `epoch`, `chat`, `auth`, `passwords`），其中 `chat` 绑定 `hasPreviousHeader`、`previousDigest`、`previousIdentityDigest`、`previousArchiveKeys`、`hasTargetHeader`、`targetDigest`、`targetIdentityDigest`、`targetArchiveKeys`。<br>2) **双阶段 AEAD + `inputDigest` 绑定**：`GATE` 写入角色 `"rotation-gate-chat"` AEAD 负载并将 `participantBindingDigest` 通过 `computeRotationGateChatDigest(txnId, bindingDigest)` 绑定 `ControlRecord.inputDigest`（禁止空 `chat` 绑定或夹带 target 状态）；`PREPARE` 校验 `chat.previous*` 与 `GATE` 快照一致（否则 `ROTATION_CHAT_PREGATE_MISMATCH`），写入角色 `"rotation-state"` AEAD 负载并通过 `computeRotationInputDigest(txnId, prevGenId, targetGenId, recoveryVerifierDigest, participantBindingDigest)` 绑定 `inputDigest`。<br>3) **Fail-Closed 对称恢复**：`executeReadRotationRecoveryMaterial()` 强制校验非空 `txnId`/`ownerId`/`epoch > 0` 与 AEAD/Digest；`masterPasswordRotationCoordinator.js#fetchVerifiedNativeRecoverySlots()` 构建权威绑定槽位；`kanataStore.js#cleanupPasswordRotation()` 与 `auth.js#unlockWithPassword()` 对 `target`/`previous` 双向对称核验摘要、身份与归档集，缺失或失配直接 Fail-Closed 且零删档。 | Vitest `FR-01`～`FR-06`、`FR-15` + Android `m604_07_r301_nativeAuthorityChatIdentityBindingAndFailClosed`（API 24/25/33/34）+ WebView E2E `m604_03` / `m604_04` / `m604_05`（API 33/34） | **PASS** |
| **R3-02：Native `FINALIZED` 与跨层清理完成状态解耦** | 原先 Native 进入 `FINALIZED` 后直接视为 `READY`，若 JS Chat/Vault/Auth 清理失败且 `cleanupPending` 控制记录落盘同时失败，冷启动会出现 `JS=absent + Native=FINALIZED + blocked=false` 被误判为 `CLEAN`。 | 1) **Native 持久化跨层清理状态机**：`KanataDurableTxControl.ControlRecord` 新增 `cleanupStatus`（`NONE` / `PENDING` / `COMPLETE`）、`cleanupPendingParticipants`、`cleanupCompletedParticipants` 与 `confirmCleanupParticipants()`；轮换进入 `STATE_FINALIZED` 时初始化 `CLEANUP_PENDING`（含 `auth`、`passwords`、`chat`、`kanata-sqlite`），`probe()` 返回 `blocked=true`、`recoveryAction="BLOCKED_FINALIZED_CLEANUP_PENDING"`、`reasonCode="ROTATION_CLEANUP_PENDING"`。<br>2) **门禁保持关闭与受控恢复通道**：`CLEANUP_PENDING` 期间普通 Writer（Native `tryAcquireLease` / `commitSharedPreferencesUnderFence` 与 JS `writerAdmission`）保持 `CLOSED`；仅允许绑定 `txnId/ownerId/epoch` 的 `OP_EXCLUSIVE_TX_WRITE` 执行受控清理；`executeCleanupRotationRetired()` 仅确认 `kanata-sqlite`，需由 Coordinator 经 `confirmNativeCleanupProgress()` -> `executeConfirmRotationCleanup()` 持久化确认全部 JS 参与者并满足 `nextPending.isEmpty()`，方由 `CLEANUP_PENDING -> COMPLETE` 迁移并通过 `reopenAfterVerifiedFinalized()` 开放 Writer。<br>3) **跨层对账与状态隔离**：`reconcileCrossLayerRotationState()` 在 JS 缺失而 Native 为 `FINALIZED + PENDING` 时返回 `PENDING_RECOVERY`（`NATIVE_FINALIZED_TARGET_CLEANUP_PENDING` / `NATIVE_FINALIZED_PREVIOUS_CLEANUP_PENDING`），新 `STATE_GATE` 若上笔仍为 `PENDING` 则拒绝（`CAS_CLEANUP_PENDING`）且进入新 `STATE_GATE` 重置 `targetGeneration`/`inputDigest`/`payloadId`；`coordinator.recover()` 在 JS `FINALIZED` 无 `cleanupPending` 时仍无条件先调用 `authStore.unlockWithPassword()` 验证密码。 | Vitest `FR-07`～`FR-16` + Android `m604_08_r302_finalizedCleanupBarrierAndPersistentFaults` + 跨进程 SIGKILL `m604_f07`（API 24/25/33/34）+ WebView E2E `m604_03` / `m604_04` / `m604_05`（API 33/34） | **PASS** |

---

## 二、既有核心不变式与 R1 复验总览（Run `48235311649` 全通过）

| 验收维度 | 核心验证点与 Run `48235311649` 复验结果 | 结论 |
|---|---|---|
| **Same-DEK 不变式** | 仅轮换本地 KEK 封装，禁止 SQLCipher `rekey` 与修改 Schema 001～005；API 24/25/33/34 `m604_01` 全通过。 | **PASS** |
| **WAL Checkpoint 真实故障 vs 合成注入与 51+2 表逻辑校验和** | Group A 真实 SQLite 锁竞争 `m604_wal_real_sqlite_checkpoint_faults`（`realBusyTuple=[1,12,12]`、`realIncompleteTuple=[1,14,12]`、`sameDekPreserved=true`）与 Group B `m604_wal_checkpoint_crash_consistency` + 51 内容表 / 53 表结构与迁移日志独立核验在 API 24/25/33/34 全通过。 | **PASS** |
| **Native Transaction Scope Fail-Closed** | `kind="kanata-master-password-rotation"` 强制校验 `scope="master-password-rotation-v1"`，缺失/空/不匹配/未知版本全 Fail-Closed；Vitest `SC-01` + API 24/25/33/34 `m604_06_transaction_scope_fail_closed` PASS。 | **PASS** |
| **生物认证竞态与常规 E2E** | Vitest `BIO-01`（7 场景）+ `ProtectedAccess.spec.js`（12/12）+ `KanataM604MasterPasswordRotation.spec.js`（19/19）全 PASS；Android Job `148068814889` Playwright API 34 E2E（`passwordChangeColdStartPreservesChat=true`、`apiKeyAfterPasswordChange=true`、`passwordChangeColdStartPreservesVault=true`）PASS。 | **PASS** |

---

## 三、`FR-01`～`FR-16` 与真实持久化/故障注入证据矩阵

### 3.1 JS 真实磁盘 I/O 与故障注入矩阵（`tests/KanataM6FR01Remediation.spec.js` · 13/13 PASS）

所有测试均在隔离临时目录通过真实 `node:fs/promises` + `fd.sync()` +原子临时文件 `fs.rename()` 执行读写与故障注入（未以内存 mock 替代磁盘持久化边界）：

| 用例编号 | 验证场景与注入故障 | 实测结果与断言重点 |
|---|---|---|
| `FR-01` | JS `slot` 丢失下 Target Native-only Recovery | 从 `readRotationRecoveryMaterial` 验证完整 `txnId/ownerId/epoch`、Chat Header/Identity/Archive Keys 与 Auth/Vault 绑定，完成磁盘恢复并收敛 CLEAN |
| `FR-02` | JS `slot` 丢失下 Previous Native-only Recovery | 对称检验 Previous 权威 Header/Identity/Archive Keys，安全退役目标残留并零误删全部历史归档 |
| `FR-03` | Target Header 替换为同密码（`NEW_PWD`）但不同身份的有效 Header | `KANATA_ACTIVE_TARGET_IDENTITY_MISMATCH` / `DIGEST_MISMATCH` Fail-Closed，目标与历史归档零删除 |
| `FR-04` | Previous Header 替换为同密码（`OLD_PWD`）但错误身份的有效 Header | Fail-Closed 拒绝恢复且零误删历史归档 |
| `FR-05` | Native 身份摘要缺失、损坏、`owner`/`epoch` 不匹配与 `nativeRecoveryPlaceholder` | 全部 Fail-Closed 拒绝并保持阻塞 |
| `FR-06` | Archive Keys 被篡改或出现未授权归档引用 | `archive` 校验拒绝并 Fail-Closed，磁盘归档零误删 |
| `FR-07 & FR-08` | JS Chat 清理失败（写/删盘故障）且 JS `cleanupPending` 控制记录写入失败（`ENOSPC`） | Native 仍保留 `CLEANUP_PENDING` 与 `blocked=true`，冷启动不可误判为 `CLEAN` |
| `FR-09 & FR-10` | `CLEANUP_PENDING` 后模拟 JS 进程失活，并同时删除 JS `slot` 与 `cleanupPending` 控制记录 | 仅凭 Native 权威状态与加密恢复材料仍完成冷启动驱动恢复 |
| `FR-11` | `chat` 清理完成但 `passwords`（Vault）清理失败 | Native 持久化记录 `chat` 已完成而 `passwords` 仍待清理，不得解除最终阻塞 |
| `FR-12` | 全部参与者清理完成但在最终 `confirmRotationCleanup`（`write`/`fsync`/`readback` 故障）确认前退出 | Native 保持 `PENDING` 与关闭状态；重开冷启动幂等再次收敛后放行 |
| `FR-13 & FR-14` | 部分清理删掉半数旧归档后触发写/删盘故障，解除故障后对 `Target` 与 `Previous` 双向重复恢复 | 不重复误删仍有效归档，恢复收敛后多次重复冷启动均识别为 `CLEAN` |
| `FR-15`（审查 Regression） | `STATE_GATE` 崩溃（保留与丢失 JS 记录）及缺参 / 无 `chat` preGate 绑定 | 零 `epoch` 漂移恢复 `previous`；空参数或缺失 `chat` 绑定 Fail-Closed |
| `FR-16`（审查 Regression） | JS 保留无 `cleanupPending` 的 `FINALIZED` 记录时使用错密调用 `recover()` | 无条件触发 `authStore.unlockWithPassword()` 返回 `AUTH_FAILED`，零破坏目标槽位 |

### 3.2 Android Native、跨进程 SIGKILL 与真机 WebView E2E 专项实测（Run `48235311649`）

1. **`KanataM604PasswordRotationTest`（API 24/25/33/34 全 PASS，8/8）**：
   - `m604_07_r301_nativeAuthorityChatIdentityBindingAndFailClosed`：验证 `GATE` 拒绝夹带 target（`ROTATION_CHAT_BINDING_INVALID`）、缺失 chat 绑定（`ROTATION_CHAT_BINDING_REQUIRED`）；`PREPARE` 校验 `chat.previous*` 漂移（`ROTATION_CHAT_PREGATE_MISMATCH`）；`executeReadRotationRecoveryMaterial` 拒绝空或错误的 `txnId`/`ownerId`/`epoch <= 0`；owner takeover 后仍保留原 `payloadOwnerId`/`payloadEpoch` 且可读取完整材料；磁盘 `.aead.json` 密文篡改后 Fail-Closed。
   - `m604_08_r302_finalizedCleanupBarrierAndPersistentFaults`：验证 `FINALIZED` 后 `cleanupStatus="PENDING"`、`tryAcquireLease == null`、普通 `SharedPreferences` 写入报 `RESTORE_RECOVERY_REQUIRED` 而绑定 `OP_EXCLUSIVE_TX_WRITE` 成功；`executeCleanupRotationRetired` 仅确认 `kanata-sqlite`；部分确认 `chat`/`auth` 保持 `AdmissionState.CLOSED`；对最终 `confirmRotationCleanup(["passwords"])` 真实注入 Native `write` / `fsync` / `rename` 故障均保持 `BLOCKED_FINALIZED_CLEANUP_PENDING`；故障解除后重试收敛为 `COMPLETE` 与 `OPEN`。
2. **`KanataM604RotationFaultMatrixTest`（API 24/25/33/34 全 PASS，7/7）**：
   - `m604_f07_crossProcessSigkillFinalizedCleanupPendingFourParticipants`：在独立 `:m6worker` 进程（`KanataM6KillableWorkerService`）进入 `AFTER_FINALIZED_BEFORE_CLEANUP` 后执行真实 `Process.killProcess(workerPid)` SIGKILL；新进程冷启动 `probe()` 保持 `STATE_FINALIZED` + `CLEANUP_PENDING` + `BLOCKED_FINALIZED_CLEANUP_PENDING` 且普通写入关闭；`executeRecoverRotationAuthoritative` 仅完成 `kanata-sqlite` 仍保持 `blocked=true`；分步确认 `["chat","auth"]` 与 `["passwords"]` 后方进入 `COMPLETE` 与 `OPEN`。
   - 既有 `m604_f01`（5 阶段跨进程 SIGKILL：API 24 PIDs `3385..3451`、API 25 PIDs `3446..3514`、API 33 PIDs `9478..9548`、API 34 PIDs `8998..9073`）、`m604_f02`（10 项 PREPARE/DECISION I/O 故障）、`m604_f03`、`m604_full_table_logical_checksum_and_schema_verification`、`m604_wal_real_sqlite_checkpoint_faults` 与 `m604_wal_checkpoint_crash_consistency` 在 4 个 API 全通过。
3. **`KanataM604WebViewRotationE2ETest`（API 33/34 全 PASS，5/5）**：
   - `m604_01_e2e_sigkillAfterNativeDecisionBeforeJsDecision`：API 33（`txnId=rot-1796795104639-623875ed`）与 API 34（`txnId=rot-1796796134378-af0314bc`）均实现 `sqliteMessages=40`、`jsMessages=220`、`idempotentSecondColdStart=true` PASS。
   - `m604_03_fr01_r301_webviewNativeOnlyRecoveryAndTamperFailClosed`：真机 `MainActivity` + SQLCipher + 4 页加密归档在 `beforeCleanup` 暂停后清除 JS 控制键、用同密码 rogue Header 替换 `kanata-v1.rotation-target.enc` 后冷启动 Fail-Closed 保留 8 份归档文件；恢复合法 target header 后（JS 仍缺失）通过 `RECOVER_TARGET_NATIVE_ONLY` 收敛并在重复冷启动识别 `CLEAN`（220 JS + 40 Native 消息全完整）。
   - `m604_04_fr02_r302_webviewCleanupBarrierPartialAndPreviousE2E`：真机 `beforeDecision` 暂停后清除 JS 控制键并替换 `kanata-v1.enc` / `.bak` 验证 Previous 身份校验 Fail-Closed；恢复合法文件并注入 `confirmRotationCleanup` `fsync` 故障后保持 `PENDING_RECOVERY` + `CLOSED`；清除故障再次冷启动幂等收敛为 `CLEAN` & `OPEN`（4 份归档、220 条消息）。
   - `m604_05_fr01_r302_webviewGateCrash4ParticipantAndFinalizedAuthE2E`：Part A 验证 `afterGate` 4 参与者崩溃冷启动以原 `gateEpoch` 恢复至 `CLEAN`；Part B 验证 `beforeCleanup`（JS 存无 `cleanupPending` 的 `FINALIZED`）下错密 `recover` 严格拒为 `AUTH_FAILED` 且不破坏任何 target 槽位与 8 份归档，随后正确 `NEW_PW` 收敛至 `CLEAN` & `OPEN`。

---

## 四、同 SHA 全量 CI 证据矩阵（Commit `732e70ff1eab01b72f5e4208fb48714ce17bfd11` · Run `48235311649`）

### 4.1 全部 6 个 Jobs 执行记录（6/6 `success` · `2026-12-09T05:20:51Z → 06:07:05Z`）

| Job 名称 | Job ID | 结果 | 时间窗口 (UTC) | 实测结果摘要 |
|---|---|---|---|---|
| `web` | `148068815251` | **success** | `05:20:54Z → 05:24:33Z` | `eslint` 0 errors（60 既有警告）、`npm test` **827/827**（0 fail, 0 skip）、`vitest` **51 files / 499/499**（`42.38s`）、`typecheck` 0 errors、`vite build`（`2027 modules`, `1.09s`）PASS |
| `android` | `148068814889` | **success** | `05:20:53Z → 05:27:26Z` | `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`（`2m 17s`）+ API 34 Connected Instrumentation（`7` 类、`15 tests: 0 fail, 1 skipped TodoWidgetHarness#launcherFixture`）+ Playwright API 34 WebView `113.0.5672.136` E2E PASS |
| `m6-native-legacy-android (24)` | `148068815209` | **success** | `05:20:53Z → 05:30:06Z` | API 24 `native-only`：12 类 **55/55 PASS**（`328.077s`）；100k Native cold `34,213 ms` / warm `34,677 ms` / peak RSS `161,776 KiB`；R3-01/R3-02 (`m604_07`/`m604_08`/`m604_f07`) + WAL + 51+2 校验和 + Scope + KDF `0x0001`（cold `383 ms`）PASS |
| `m6-native-legacy-android (25)` | `148068815405` | **success** | `05:20:54Z → 05:33:05Z` | API 25 `native-only`：12 类 **55/55 PASS**（`456.807s`）；100k Native cold `51,190 ms` / warm `51,476 ms` / peak RSS `177,064 KiB`；R3-01/R3-02 (`m604_07`/`m604_08`/`m604_f07`) + WAL + 51+2 校验和 + Scope + KDF `0x0001`（cold `590 ms`）PASS |
| `m6-synthetic-android (33)` | `148068815299` | **success** | `05:20:54Z → 05:48:24Z` | API 33 `full`：23 类 **98/98 PASS**（`1,291.788s`）+ Synthetic Release Block PASS；WebView+Native 100k cold `39,266 ms` / warm `39,163 ms`（Android `305,168 KiB`, WebView Renderer `217,716 KiB`）；R3-01/R3-02 Native & WebView E2E (`m604_03`～`m604_05`) PASS |
| `m6-synthetic-android (34)` | `148068815063` | **success** | `05:20:54Z → 06:07:05Z` | API 34 `full`：23 类 **98/98 PASS**（`2,432.430s`）+ Synthetic Release Block（`BUILD FAILED in 42s`）PASS；WebView+Native 100k cold `51,827 ms` / warm `51,748 ms`（Android `321,328 KiB`, WebView Renderer `231,280 KiB`）；R3-01/R3-02 Native & WebView E2E (`m604_03`～`m604_05`) PASS |

### 4.2 全部 5 份 CI Artifacts 清单（Run `48235311649` · 到期时间：`2027-03-09T05:20:51Z`）

| Artifact 名称 | Artifact ID | 大小 (Bytes) | SHA-256 Digest |
|---|---|---|---|
| `android-test-reports` | `16251503272` | `15,353,002` | `sha256:f225270851125c983a143187181ae4602f370edb02d18b93222aa02cf111dd38` |
| `m6-native-api24-reports` | `16251418961` | `166,244` | `sha256:f08aff9dc641803038784cab7b8e57becd68dc92ae8e402cf7fd49c4b734b1b8` |
| `m6-native-api25-reports` | `16251524133` | `169,770` | `sha256:49a422ced7f2ff464b20ef022a2476ff5495dfb8c7c895965aa8ed495bbb46f4` |
| `m6-synthetic-api33-reports` | `16254200192` | `1,348,671` | `sha256:caf59560e6da6af3eb1f671ec55e22dfc706c5bda4cfb6f7d34ae5763786d9e7` |
| `m6-synthetic-api34-reports` | `16253818987` | `1,698,244` | `sha256:8867d3cfecfa0d76003151cae5f68841113ec7ed5547b59f55ac84c43a4b9e50` |

### 4.3 100k 性能基准实测（Run `48235311649` · `732e70f`）

**合同阈值**：总耗时 `<= 120,000 ms`，Android 峰值 RSS `<= 524,288 KiB (512 MiB)`，WebView Renderer 峰值 RSS/HWM `<= 786,432 KiB (768 MiB)`。

#### （1）真机 `MainActivity` WebView + Coordinator + Native 100k 全链路（`m604_02`）

| Android API | Cold / Warm Coordinator (ms) | Cold / Warm Wall+Verify (ms) | Android 峰值 RSS (`VmHWM`) | WebView Renderer RSS / `VmHWM` | 51 表逻辑校验和 / DEK / DB SHA | 结论 |
|---|---|---|---|---|---|---|
| **API 33 (13 x86_64)** | **39,266** / **39,163** | **39,534** / **39,379** | **305,168 KiB** | 209,912 / **217,716 KiB** (`pid=9918`, 75/75 samples) | `9db88129...0479d` / `true / true / true` | **PASS** |
| **API 34 (14 x86_64)** | **51,827** / **51,748** | **52,150** / **52,097** | **321,328 KiB** | 204,272 / **231,280 KiB** (`pid=9350`, 97/96 samples) | `9db88129...0479d` / `true / true / true` | **PASS** |

#### （2）Native SQLite 100k 专项轮换基准（`m604_03` · 4 API 全矩阵）

| Android API 级别 | Cold 总耗时 (ms) | Warm 总耗时 (ms) | KEK Rewrap Cold/Warm (ms) | DB 拷贝 Cold/Warm (ms) | Verify Cold/Warm (ms) | 峰值 RSS (`VmHWM`) | DEK / DB SHA 守恒 | 结论 |
|---|---|---|---|---|---|---|---|---|
| **API 24 (7.0 x86_64)** | **34,213** | **34,677** | 2 / 2 | 199 / 201 | 15,356 / 16,145 | **161,776 KiB** | `true / true` | **PASS** |
| **API 25 (7.1.1 x86_64)** | **51,190** | **51,476** | 2 / 3 | 326 / 324 | 23,675 / 23,836 | **177,064 KiB** | `true / true` | **PASS** |
| **API 33 (13 x86_64)** | **33,248** | **33,264** | 1 / 1 | 265 / 280 | 15,068 / 15,108 | **305,168 KiB** | `true / true` | **PASS** |
| **API 34 (14 x86_64)** | **45,090** | **45,191** | 2 / 2 | 290 / 280 | 18,247 / 18,269 | **337,984 KiB** | `true / true` | **PASS** |

---

## 五、两轮代码审查与已知限制 / 剩余风险披露

1. **两轮代码审查闭环**：第一轮实现者自查 + 第二轮独立对抗审查子代理（会话 `1ec66598-e689-4430-a18c-23a30ebd40a7`）检出 `Finding 1`～`Finding 6`（含 `STATE_GATE` 崩溃恢复 `needTakeover`/状态继承隔离、`FINALIZED` 无 `cleanupPending` 时 `recover()` 错密未先校验、空参数或 `GATE` 缺 `chat` 绑定边界、`StableControlLock` 重入异常解锁保护及 `KanataM6FR01Remediation.spec.js` `FR-15`/`FR-16` 回归）；修复合入 `732e70f` 后二轮独立复审明确给出 **`GO`**（0 遗留 P0/P1/P2；仅在 `KanataDurableTxControl.java#L1588` 留有 1 条关于 `abortOnly` 重置的非阻塞代码卫生提示，已核查所有读取路径安全）。
2. **本地 vs CI 环境差异透明披露**：本地 Android SDK 缺少 `android-33` 系统镜像，API 33 未能本地运行但已在权威 CI Run `48235311649` 完整通过 **98/98 PASS**；本地 API 25 模拟器在并发运行宿主 `MuMuVMMHeadless` 且配置为 2 vCPU 时（`task-1238`）曾出现 1 例 `m604_03` warm 耗时 `122,339 ms` 超限失败，分配 4 vCPU / 3072 MB 后（`task-1256`）及 GitHub CI 2 vCPU 干净 KVM 环境（Run `48235311649`：cold `51,190 ms` / warm `51,476 ms`）均在零调整断言下全量 PASS。
3. **既有平台与校验边界保持不变**：
   - 全表逻辑校验和覆盖 `51` 张内容表，含时间戳的 `schema_migrations` / `schema_migration_applications` 与全 `53` 表结构/触发器/视图由 `verifySchema005StructureAndJournal()` 独立验证；
   - API 24/25 自带 WebView `52.0.2743.100` 执行 12 类 `native-only`（**55/55 PASS**, `0 skipped`），WebView Bridge 端到端由 API 33/34 全量覆盖（**98/98 PASS**, `0 skipped`）；
   - 常规 `android` Instrumentation 跳过 `TodoWidgetHarness#launcherFixture`（`15 tests: 0 fail, 1 skipped`）；
   - 仓库 Git 历史从未存在 `FULL_BACKUP_VERSION = 4`；物理拔电池掉电不在模拟器 CI 自动化范围内；
   - 本次状态为 **`READY_FOR_GPT62_FINAL_REVIEW`**，仅由 GPT-6.2 裁决是否签署 `M6 CLOSED`。

</details>
