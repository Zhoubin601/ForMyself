# KANATA M6 FINAL ACCEPTANCE REPORT (RV-01～RV-04 / R1 / M6-FR-01 最终收尾版)

- **任务编号**：`M6-FR-01`（承接 `M6-FINAL-REMEDIATION-R1`、`KANATA-M6-RV-02` 与 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **项目仓库**：`Zhoubin601/ForMyself`
- **权威冻结验收合同**：`docs/20261129-kanata-sqlite-m6-final-acceptance-contract-v1.md`
- **工作分支 / 隔离工作树**：`m6/fr-01-remediation` / `.worktrees/kanata-m6-fr-01`
- **基线演进链**：`b633a7d7` → `363743b9` / `089f99c4`（Run `47028402948`）→ `8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e` / `0ce71341`（Run `47281014197`）→ **`732e70ff1eab01b72f5e4208fb48714ce17bfd11`**
- **权威同 SHA CI Run ID**：[`48235311649`](https://github.com/Zhoubin601/ForMyself/actions/runs/48235311649)（**6/6 Jobs `success`**）
- **最终审查人**：GPT-6.2
- **当前交付结论**：**`READY_FOR_GPT62_FINAL_REVIEW`**（`R3-01`、`R3-02`、`FR-01`～`FR-16`、两轮代码审查与同 SHA 6/6 CI 已全面闭环；未自行签署 `M6 CLOSED`，等待 GPT-6.2 最终裁决）

---

## 一、`M6-FR-01` 第三轮终审整改与 M6 全闭环总览

| 编号 / 整改项 | 问题背景 | 闭环实现摘要 | 权威验证锚点（Run `48235311649`） | 状态 |
|---|---|---|---|---|
| **R3-01：Native-only Recovery Chat 身份绑定** | `slot = null` 路径在 JS 控制记录丢失时缺乏由 Native 权威持久化的 Chat/Auth/Vault 身份及归档集约束 | `KanataDurableTxControl.ControlRecord` 绑定 `payloadOwnerId` / `payloadEpoch` 与 HMAC `inputDigest`；`KanataM6RestoreBridgePlugin` 双阶段 AEAD（`rotation-gate-chat` + `rotation-state`）绑定 Chat 双槽 Header 摘要、身份摘要与排序归档 Keys、`PREPARE` 对 `GATE` 一致性核验、`executeReadRotationRecoveryMaterial` 强校验；JS Coordinator（`fetchVerifiedNativeRecoverySlots`）、`kanataStore.cleanupPasswordRotation()` 与 `auth.unlockWithPassword()` 对 `target`/`previous` 双向对称 Fail-Closed，严禁无预期摘要跳过校验或误删历史归档 | Vitest `tests/KanataM6FR01Remediation.spec.js` `FR-01`～`FR-06`/`FR-15` + Android `m604_07`（API 24/25/33/34）+ WebView E2E `m604_03` / `m604_04` / `m604_05`（API 33/34） | **已闭环 PASS** |
| **R3-02：Native `FINALIZED` 与跨层清理完成状态解耦** | JS 清理与 `cleanupPending` 写入双失败时，`JS=absent + Native=FINALIZED + blocked=false` 存在冷启动误判 `CLEAN` 风险 | `KanataDurableTxControl.ControlRecord` 新增持久化 `cleanupStatus`（`NONE`/`PENDING`/`COMPLETE`）与 `cleanupPendingParticipants`/`cleanupCompletedParticipants`；`FINALIZED` 后返回 `BLOCKED_FINALIZED_CLEANUP_PENDING`，保持普通 Native/JS Writer 关闭；仅允许绑定 `txnId/ownerId/epoch` 的 `OP_EXCLUSIVE_TX_WRITE` 执行受控清理；需 `auth`、`passwords`、`chat`、`kanata-sqlite` 全部通过 `confirmCleanupParticipants()` / `executeConfirmRotationCleanup()` 持久化确认后方转为 `COMPLETE` 并重开 Writer | Vitest `FR-07`～`FR-16` + Android `m604_08` & `:m6worker` 真实 SIGKILL `m604_f07`（API 24/25/33/34）+ WebView E2E `m604_03` / `m604_04` / `m604_05`（API 33/34） | **已闭环 PASS** |
| **R1-1 ～ R1-4 & RV-01 ～ RV-04** | Same-DEK 轮换、WAL 真实锁竞争与 51+2 表逻辑校验和、Scope Fail-Closed、生物认证竞态、API 33 WebView 109 teardown | 全部在新实现 `732e70f` 上保留且零退化回归；`M6-05`（历史备份 v1–v13、KDF `0x0001`、OS Backup 隔离与旧二进制 Fail-Closed）未改动验收边界 | `npm test` **827/827** + `vitest` **499/499** + API 24/25 (**55/55**) + API 33/34 (**98/98**) | **已闭环 PASS** |

---

## 二、Native 权威身份绑定结构与跨层清理状态机

1. **Native 权威身份绑定（R3-01）**：
   - `ControlRecord`：`txnId`、`kind="kanata-master-password-rotation"`、`scope="master-password-rotation-v1"`、`ownerId`、`epoch`、`payloadId`、`payloadOwnerId`、`payloadEpoch`、`inputDigest`、`recordDigest`（AndroidKeyStore HMAC-SHA256 认证）。
   - AEAD `"rotation-gate-chat"` / `"rotation-state"` 负载：包含 `chat`（`hasPreviousHeader`、`previousDigest`、`previousIdentityDigest`、`previousArchiveKeys`、`hasTargetHeader`、`targetDigest`、`targetIdentityDigest`、`targetArchiveKeys`）、`auth`、`passwords` 与 canonical `participantBindingDigest`；分别通过 `computeRotationGateChatDigest` 与 `computeRotationInputDigest` 写入 `ControlRecord.inputDigest`。
2. **跨层清理状态机（R3-02）**：
   - `STATE_PREPARED / STATE_DECISION` → `CLEANUP_NONE`；
   - `executeFinalizeRotationTransaction` 进入 `STATE_FINALIZED` → 初始化 `CLEANUP_PENDING`（4 参与者：`auth`、`passwords`、`chat`、`kanata-sqlite`），`probe()` 返回 `blocked=true`、`recoveryAction="BLOCKED_FINALIZED_CLEANUP_PENDING"`；
   - `executeCleanupRotationRetired` 仅将 `kanata-sqlite` 迁入 `cleanupCompletedParticipants`；JS 各参与者完成本地磁盘/存储清理后调用 `confirmNativeCleanupProgress()` → `executeConfirmRotationCleanup()` → `confirmCleanupParticipants()` 原子确认；
   - 当且仅当 `cleanupPendingParticipants.isEmpty()` 时转入 `CLEANUP_COMPLETE`，随后通过 `reopenAfterVerifiedFinalized()` 开放 Writer 门禁；若上笔仍为 `CLEANUP_PENDING`，禁止开启新 `STATE_GATE`（`CAS_CLEANUP_PENDING`）。

---

## 三、M6 全里程碑与同 SHA CI 证据矩阵（Commit `732e70ff1eab01b72f5e4208fb48714ce17bfd11` · Run `48235311649`）

| 阶段 | 核心能力与状态 |
|---|---|
| **M6-00 / M6-01 / M6-02 / M6-03 (R01–R03)** | 已验收（Run `48235311649` 全量回归 PASS） |
| **M6-04** | **`READY_FOR_GPT62_FINAL_REVIEW`**（R3-01 / R3-02 已于 `732e70f` & Run `48235311649` 6/6 PASS 闭环） |
| **M6-05** | **`READY_FOR_GPT62_FINAL_REVIEW`**（`M6-FR-01` 未改动 M6-05 验收边界，沿用 `8f2dfbe` / Run `47281014197` 验收档案；且 Run `48235311649` `KanataM605ComplianceAndIsolationTest` 3/3 跨 4 API 与 `tests/kanataM605CompatAndKdf.test.js` 7/7 全部复验 PASS） |

### 3.1 全部 6 个 Jobs 与 5 份 Artifacts（Run `48235311649` · `2026-12-09T05:20:51Z → 06:07:05Z`）

| Job 名称 | Job ID | Artifact ID | 结果 | 实测摘要 |
|---|---|---|---|---|
| `web` | `148068815251` | `—` | **success** | ESLint `0` errors（60 警告）、Node **827/827**、Vitest **51 files / 499/499**（含 `tests/KanataM6FR01Remediation.spec.js` `13/13`）、TS `0` errors、Vite Build PASS |
| `android` | `148068814889` | `16251503272` | **success** | Debug 单测与构建 + API 34 Connected（`7` 类 `15 tests: 0 fail, 1 skipped TodoWidgetHarness#launcherFixture`）+ Playwright API 34 E2E PASS |
| `m6-native-legacy-android (24)` | `148068815209` | `16251418961` | **success** | API 24 `native-only`：12 类 **55/55 PASS**（`328.077s`）；100k Native cold `34,213 ms` / warm `34,677 ms` / RSS `161,776 KiB`；KDF `0x0001` cold `383 ms` |
| `m6-native-legacy-android (25)` | `148068815405` | `16251524133` | **success** | API 25 `native-only`：12 类 **55/55 PASS**（`456.807s`）；100k Native cold `51,190 ms` / warm `51,476 ms` / RSS `177,064 KiB`；KDF `0x0001` cold `590 ms` |
| `m6-synthetic-android (33)` | `148068815299` | `16254200192` | **success** | API 33 `full`：23 类 **98/98 PASS**（`1,291.788s`）+ Release 阻断；100k WebView+Native cold `39,266 ms` / warm `39,163 ms`（Android `305,168 KiB`, WebView `217,716 KiB`） |
| `m6-synthetic-android (34)` | `148068815063` | `16253818987` | **success** | API 34 `full`：23 类 **98/98 PASS**（`2,432.430s`）+ Release 阻断（`BUILD FAILED in 42s`）；100k WebView+Native cold `51,827 ms` / warm `51,748 ms`（Android `321,328 KiB`, WebView `231,280 KiB`） |

---

## 四、两轮审查结论、未覆盖边界与剩余风险

1. **两轮审查**：首轮检出 6 项 P1/P2 已于 `732e70f` 全部修复验证；第二轮独立对抗审查（`1ec66598-e689-4430-a18c-23a30ebd40a7`）返回 **`GO`**（0 遗留 P0/P1/P2；1 条 `KanataDurableTxControl.java#L1588` `abortOnly` 重置的非阻塞代码卫生提示已核安全）。
2. **本地与 CI 边界**：本地 Windows 缺少 API 33 镜像（已由 CI Run `48235311649` API 33 `98/98 PASS` 完整补齐）；本地 API 25 在 2 vCPU 并发宿主虚拟化竞争下曾录得 `122,339 ms` > `120s`，调整至 4 vCPU 本地（`71,079 ms` / `70,380 ms`）及 GitHub CI 干净 2 vCPU KVM（`51,190 ms` / `51,476 ms`）均稳定 PASS。
3. **既有披露保留**：API 24/25 `native-only`（WebView `52.0.2743.100`）、常规 `android` `TodoWidgetHarness#launcherFixture` 跳过、`FULL_BACKUP_VERSION = 4` Git 历史缺失、物理掉电及最终 `M6 CLOSED` 签发保留给 GPT-6.2。
