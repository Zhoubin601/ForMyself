# Kanata M6-05 最终验收报告（故障矩阵、真实历史 Fixture 兼容、KDF Profile 0x0001 与系统隔离 · 终审整改 R1 版）

## 正式终审更新（2026-12-09）

**M6-05 PASS / M6 CLOSED**。GPT-6.2 High 第五轮签核：[最终统一验收报告](m6-final-acceptance-report.md)。最终实现 [`5b02562a3936de0791ed94dfab6176ea8315ed3c`](https://github.com/Zhoubin601/ForMyself/commit/5b02562a3936de0791ed94dfab6176ea8315ed3c)，[同 SHA Quality `48256081511`](https://github.com/Zhoubin601/ForMyself/actions/runs/48256081511) 六项通过。旧版隔离复验通过，KDF/OS Backup/兼容性在同 SHA 回归通过。下方保留先前快照，其 SHA、数值和待签状态均为历史。

<details>
<summary>历史证据快照</summary>

- **任务编号**：`M6-FINAL-REMEDIATION-R1`（承接 `KANATA-M6-RV-02` 与 `KANATA-M6-MASTER-EXECUTION-2026-11-30`）
- **阶段范围**：M6-05（G-07 最终故障矩阵、真实历史版本 Fixture 兼容、KDF Profile `0x0001`、Android API 24/25/33/34 + Web 全矩阵、Android OS Backup 隔离）
- **最终实现 Commit SHA**：`8f2dfbe156b2667fe7c2bbcb92c4a36f3db1df5e`（R0/RV-02 实现基线：`363743b9c83c52bea06552b96d1cb35fd57e1f07`）
- **权威同 SHA CI Run ID**：[`47281014197`](https://github.com/Zhoubin601/ForMyself/actions/runs/47281014197)（**6/6 Jobs `success`**；历史 RV-02 Run：[`47028402948`](https://github.com/Zhoubin601/ForMyself/actions/runs/47028402948)）
- **开发分支 / 工作树**：`m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **执行 Agent**：Neon
- **最终审查人**：GPT-6.2
- **当前状态**：`READY_FOR_GPT62_FINAL_REVIEW`（M6-05 全部故障矩阵、RV-04 真实历史 Fixture、KDF Profile `0x0001` 与 OS 隔离复验通过；M6 CLOSED 仅由 GPT-6.2 裁决）

---

## 一、G-07 最终故障与降级矩阵汇总

在同 SHA CI Run `47281014197` 上，M6-01/02/03 既有故障套件与 M6-04/05 全部新增及 R1 整改回归套件联合通过（API 33/34 各 **92/92 PASS, 0 fail, 0 skip**；API 24/25 各 **52/52 PASS, 0 fail, 0 skip**）：

| 故障域 | 覆盖测试类 | 实测项摘要 | 结果 |
|---|---|---|---|
| **导出 / 导入 / SAF / 零化 / 目录 fsync** | `KanataM6F02FaultMatrixTest`, `KanataM6Fix02FaultInjectionTest`, `KanataM6Fix03CommitAndLockTest`, `KanataM6Fix04StableLockTest`, `KanataM6N04SafLifecycleTest` | 写/fsync/rename/dirFsync/readback 故障、目标锁与重入锁稳定性、8 故障点敏感缓冲区零化、SAF 生命周期与取消 | **PASS** |
| **持久化恢复与写入屏障（M6-03 R01–R03）** | `KanataM603N05DurableTxControlTest`, `KanataM603EndToEndRemediationTest`, `KanataM603R2FinalRemediationTest`, `KanataM603R3AdmissionBarrierTest`, `KanataM603R3BackgroundWriterBarrierTest`, `KanataM603R3WebViewWriterBarrierE2ETest`, `KanataM603RestoreEngineAndCoordinatorTest`, `KanataM603BridgeCapabilityTest` | WebView + Native + Todo Widget/Reminder + Preferences + SecureCredentials 统一写入门禁、冷启动恢复、竞争 owner/stale epoch/capability 重放 | **PASS** |
| **主密码与 KEK 轮换故障（M6-04 / RV-01 / RV-02 / R1）** | `KanataM604PasswordRotationTest`, `KanataM604RotationFaultMatrixTest`, `KanataM604WebViewRotationE2ETest`, `tests/KanataM604MasterPasswordRotation.spec.js` (19/19 PASS) | 5 阶段跨进程 SIGKILL、PREPARE 5 项 + DECISION(target) 5 项 I/O 故障、Group A 真实 SQLite WAL 锁竞争故障（`busy=[1,12,12]` / `incomplete=[1,14,12]`）与 Group B Hook 合成崩溃一致性、51 表逻辑校验和 + 53 表 Schema 005/迁移日志独立验证、Transaction Scope `master-password-rotation-v1` Fail-Closed、Native-only 归档校验清理与可重试恢复、生物认证 7 场景竞态防护、真机 WebView E2E | **PASS** |
| **旧二进制未知状态与 Keystore 失效隔离** | `KanataM605ComplianceAndIsolationTest.m605_03` | 篡改 `head.json` 阻断；**有效 HMAC 签名**的未知 `protocolVersion=999`、`state="FUTURE_UNKNOWN_STATE"`、`activeGenerationId="gen-nonexistent-999"` 全部 Fail-Closed 阻断；删除 AndroidKeyStore HMAC 密钥返回 `TX_CONTROL_KEY_UNAVAILABLE`；真实 `KanataM6StagingRestoreEngine` 解析未知 KPB1 version/profile/scope/非零 reserved 字节抛出 `UNSUPPORTED_FORMAT`。 | **PASS** |

---

## 二、RV-04 真实历史 Fixture 溯源与兼容性矩阵

由 `tests/kanataM605CompatAndKdf.test.js`（**7/7 PASS**，包含于 `npm test` **827/827 PASS**）、`docs/qa/kanata-sqlite-m6/fixtures/manifest.json` 13 份脱敏真实历史 Fixture 与 Android `KanataM6SchemeCInteropAndNegativeTest` 联合验证：

1. **Git 历史真实导出的脱敏样本清单**（精确由各历史提交的真实 `src/services/fullBackup.js` 与 `src/features/chat/backup/kanataBackup.js` 生成，SHA-256 逐一登记于 `manifest.json`）：
   - **`formyself-full-backup` v1 ～ v3、v5 ～ v12**（`v01.json` 源自 `204698e1`，`v02.json` 源自 `f5c21832`，`v03.json` 源自 `97728383`，`v05.json` 源自 `fca39e9b`，`v06.json` 源自 `694f16ba`，`v07.json` 源自 `b4d58552`，`v08.json` 源自 `c8fc2983`，`v09.json` 源自 `fa9461a2`，`v10.json` 源自 `b2d4fdf0`，`v11.json` 源自 `e6f788d3`，`v12.json` 源自 `ceda70f1`）：全部通过 `normalizeFullBackup`、`validateBackupData` 与 `prepareKanataFullRestore` 严格校验（保留旧记录、不越权篡改 Kanata；未传 `legacyChat: 'discard'` 拒绝）。
   - **关于 `FULL_BACKUP_VERSION = 4` 的诚实披露**：Git 历史从 `97728383` (`v3`) 直接跳至 `fca39e9b` (`v5`)，仓库历史中**从未提交过 `FULL_BACKUP_VERSION = 4`**，已在 `manifest.json` 如实标记为 `NOT_PRESENT_IN_GIT_HISTORY`，并保留独立构造的外部结构型 `v4` 兼容读测例覆盖解析兼容，不伪造“来自 Git 历史”标签。
   - **`formyself-full-backup` v13**（含结构完整的合成 Kanata snapshot）与 **`kanata-chat-backup` v1**（`ddd3f10e2daf`）：均原位读回并通过 `prepareKanataFullRestore` / `readKanataChatBackupSnapshot` / `validateKanataRestoreSnapshot`；拒绝 `mode: 'merge'`、拒绝 `formyself-chat-backup`、拒绝未知版本 v14 与未知 `taskPolicy`。
2. **KPB1 v1 与 Schema 001～005**：Header 64B、`FORMAT_VERSION=1`、`CIPHER_SUITE=1`、`KANATA_SCHEMA_VERSION=5`、`application_id=0x4b4e5441`、53 表 / 50 Footer 表、指纹 `8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a` 零漂移（已通过 R1 独立 `verifySchema005StructureAndJournal()` 与 51 内容表全表逻辑校验和验证）。

---

## 三、KDF Profile `0x0001` 专项实测（Web + Android API 24 / 25 / 33 / 34 · Run `47281014197`）

严格遵守 `PRODUCTION_PROFILE (0x0001) != SYNTHETIC_PROFILE (0xff01)`，在 `PBKDF2-HMAC-SHA256` 600,000 轮下通过官方 `vectors-v1.json` KAT 字节级一致校验（`KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc`），4 个 API 实测结果如下：

| 平台 / API | JCA 提供者 | KAT 跨端一致 | Cold 600k (ms) | Warm 600k (ms) | 取消延迟 (ms) | 1024B / 1025B / 孤立代理 | 6 组 UTF-8 Hex | 结论 |
|---|---|---|---|---|---|---|---|---|
| **Web (Node/WebCrypto)** | Node `webcrypto.subtle` | `true` | N/A | N/A | N/A | `true` | 严格区分 NFC/NFD、BOM、NUL | **PASS** |
| **Android API 24 (7.0)** | `AndroidOpenSSL` | `true` | 388 | 395 | 0 | `true` | `asciiHex=05b2faa5...` 等 6 组与他端逐字节一致 | **PASS** |
| **Android API 25 (7.1.1)** | `AndroidOpenSSL` | `true` | 757 | 769 | 0 | `true` | 与全平台逐字节完全一致 | **PASS** |
| **Android API 33 (13)** | `AndroidOpenSSL` | `true` | 511 | 465 | 0 | `true` | 与全平台逐字节完全一致 | **PASS** |
| **Android API 34 (14)** | `AndroidOpenSSL` | `true` | 1,549 | 1,334 | 0 | `true` | 与全平台逐字节完全一致 | **PASS** |

---

## 四、Android OS Backup / Data Extraction 隔离与平台披露

1. `KanataDurableTxControl.defaultControlRoot()` 位于 `Context.getNoBackupFilesDir()`（实测 `/data/data/com.yubin.formyself.m2qa/no_backup/kanata-tx-control-v1`）。
2. `AndroidManifest.xml` 已引用 `backup_rules.xml` 与 `data_extraction_rules.xml`，覆盖排除 `file:formyself`、`file:kanata-tx-control-v1`、`file:spool`、`sharedpref:CapacitorStorage.xml`、`sharedpref:NativeBiometricSharedPreferences.xml`、`sharedpref:.`、`database:.`。
3. **API 24/25 平台限制**：自带 WebView `52.0.2743.100` 低于 Capacitor 8 Bridge 最低版本要求，执行 `native-only`（12 类 **52/52 PASS**，显式排除 WebView Bridge 类与 `Fix02#p1_03`）；WebView Bridge 全量端到端（含 RV-01/RV-03 真机 `KanataM604WebViewRotationE2ETest`）在 API 33/34（WebView `109+`/`113+`）完整通过（各 **92/92 PASS**）。
4. **物理断电与独立终审边界**：物理拔电池掉电不在模拟器 CI 自动化范围内；当前状态为 **`READY_FOR_GPT62_FINAL_REVIEW`**，仅由 GPT-6.2 作出最终关闭决定。

</details>
