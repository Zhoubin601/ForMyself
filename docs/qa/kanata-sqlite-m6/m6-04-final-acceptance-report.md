# Kanata M6-04 最终验收报告（主密码与本地 KEK 轮换）

- **任务编号**：`KANATA-M6-MASTER-EXECUTION-2026-11-30`
- **阶段范围**：M6-04（主密码与本地 KEK 封装轮换，严格维持 Same-DEK 不变式）
- **最终实现 Commit SHA**：`3998101c826c1e31edbcfa46b072f5bff9532978`
- **权威同 SHA CI Run ID**：[`46573842681`](https://github.com/Zhoubin601/ForMyself/actions/runs/46573842681)（6/6 Jobs `success`）
- **开发分支 / 工作树**：`m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **执行 Agent**：Neon
- **当前状态**：`READY_FOR_GPT62_REVIEW`（M6-04 全部技术门禁、故障矩阵与性能基准均已实测通过，待 GPT-6.2 独立终审签字关闭）

---

## 一、架构与不变式核验结果

| 验收维度 | 合同要求 | 实际实现与证据 | 结论 |
|---|---|---|---|
| **Same-DEK 不变式** | 仅轮换本地 KEK 封装，禁止 SQLCipher `rekey`、禁止更换 DEK、禁止修改 Schema 001～005 | `KanataKeyEnvelope.rewrap()` + `KanataM6GenerationStore.stageSameDekRewrapGeneration()`：先解封原 32B DEK、必要时执行 `PRAGMA wal_checkpoint(TRUNCATE)`、生成保证不重复的新 salt/nonce、用新 KEK 封装同一 DEK、校验 `DEK_before == DEK_after` 与 `dbSha256Hex` 逐字节一致，并负向校验旧密码无法解封新 envelope。 | **PASS** |
| **统一事务与写入门禁** | 复用 M6-03 JS `writerAdmission` + Native `KanataDurableTxControl` + `control.lock`，禁止另建第二套门禁 | `masterPasswordChange.js` + `masterPasswordRotationCoordinator.js` 复用 `writerAdmission`（私有 `WeakMap` 独占事务 token）及 `KanataDurableTxControl`（`OPEN → GATE → PREPARED → DECISION → FINALIZED → CLEANUP → OPEN`）；Android 端通过 `KanataDurableWriterCoordinator.executeExclusiveTxWrite` 经 AndroidKeyStore HMAC `RecoveryCapability` 在 `control.lock` 内鉴权放行绑定 `(txnId, ownerId, epoch)` 的轮换写入，普通写入及伪造/过期上下文严格拒绝。 | **PASS** |
| **全参与者双槽覆盖** | 覆盖 Auth Verifier、Native Recovery Verifier、Password Vault、Kanata Chat 主文件 + 全部历史归档页、所有 `protectedModules` 与 SQLite KEK 封套 | 准备顺序按 G-06 对齐 `auth → passwords → chat(+archives) → kanata-sqlite`；补偿逆序 `kanata-sqlite → chat → passwords → auth`；每参与者独立写 target 槽并读回解密验摘要；Native 目标 verifier 按 `txnId` 哈希隔离（`recovery-verifier-target-<sha24>.json`）并在 `inputDigest` 内与 `preparedDigest` 强绑定。 | **PASS** |
| **DECISION 前后收敛规则** | DECISION 前失败逆序补偿回 `previous`（补偿失败写 `rollbackFailed` 永久阻塞并保留双槽）；DECISION(target) 后只能向前收敛 `target` 且冷启动幂等 | JS 与 Native 均已实测：GATE/PREPARED 崩溃仅向 `previous` 收敛（传新密码拒绝且不误污染为 `ROLLBACK_FAILED`）；DECISION(target)/APPLY/FINALIZED 崩溃仅向 `target` 收敛（传旧密码抛 `AUTH_FAILED`）；`useAppController.retryFullRecovery()` 与 `auth.unlockWithPassword()` 完整接通冷启动恢复无死锁。 | **PASS** |
| **生物凭据降级与 API Key 保护** | 生物凭据刷新失败时清除失效绑定、禁用生物入口、保留主密码解锁且不破坏其他安全凭据 | `auth.js` 刷新前清除 `masterPasswordBiometricBinding`（严禁调用 Android `NativeBiometric.deleteCredentials()` 以防其 `editor.clear()` 误删 `API_KEY_CREDENTIAL`）；普通 Android Playwright E2E（Job `142391279099`）实测改密冷启动后 Vault、Chat 与 API Key 全部完好保留。 | **PASS** |
| **生产隔离守恒** | `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'`、Synthetic Release 阻断 | 已由 `kanataM605CompatAndKdf.test.js` 及 CI API 33/34 `release-block-check.log`（exit 1）实测守恒。 | **PASS** |

---

## 二、JS T01～T20 与 Native 故障矩阵验收明细

### 2.1 Web / JS 完整矩阵（`tests/KanataM604MasterPasswordRotation.spec.js`，10/10 PASS）
- **T01 / T02**：错误旧密码与确认密码不一致拒绝且零写入（PASS）。
- **T03 / T04**：单飞锁拒绝并发重复提交；会话失效/过期 revision 阻断 `useSecuritySettings.changeMasterPassword()`（PASS）。
- **T05 / T06 / T07 / T08 / T09 / T11**：Auth / Vault / Chat 主文件 / Chat 4 页归档写至第 2 页 / Native recovery verifier / SQLite envelope 准备失败，在严格状态机 Native Bridge Mock 下合法从 `GATE` 收敛回 `FINALIZED(previous)`，无假性 `ROLLBACK_FAILED`，保留原 4 页归档与旧密码完好（PASS）。
- **T10**：`GATE` 与 `PREPARED` 态强杀快照，冷启动拒绝新密码（不污染为 `ROLLBACK_FAILED`）且仅向 `previous` 收敛（PASS）。
- **T12 / T13 / T14 / T17 / T18**：`DECISION(target)` 强杀、篡改 `preparedDigest` Fail-Closed、冷启动 `unlockWithPassword` 仅接受新密码、`FINALIZED` 前后重复恢复/清理幂等（PASS）。
- **T15**：逆序补偿失败写盘 `ROLLBACK_FAILED`，磁盘完整保留 `masterPasswordVerifier` + `masterPasswordVerifierTarget` 双槽材料，跨新 Pinia 冷启动持续阻断普通写入与自动恢复（PASS）。
- **T16**：Bridge 回调丢失抛错后保留 `postDecision: true`，通过幂等冷启动向前收敛至 `target`（PASS）。
- **T19**：生物凭据刷新失败安全清除 binding、不调用破坏性 `deleteCredentials()`、禁用生物入口并保持主密码解锁可用（PASS）。
- **T20**：Auth + Vault + Kanata 主文件 + 4 页历史归档 + Native SQLite 全参与者双槽轮换端到端成功，旧密码全面拒绝、新密码完整可读（PASS）。

### 2.2 Android 独立进程 SIGKILL 与 I/O 故障台账（CI Run `46573842681`，API 24/25/33/34 全通过）

以下为 API 34（Artifact `15453479040`）实测原始台账（API 24/25/33 全部 15 项同理全 PASS）：

| Fault ID | 注入类型与点位 | 强杀后盘面状态 / 抛错码 | 恢复收敛方向 | DEK 不变式 | 结论 |
|---|---|---|---|---|---|
| `G07-ROT-SIGKILL-M604_AFTER_GATE` | `:m6worker` (PID 8177) 真实 SIGKILL | `GATE`（blocked） | `previous` | `true` | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_PREPARED` | `:m6worker` (PID 8196) 真实 SIGKILL | `PREPARED`（blocked） | `previous` | `true` | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_DECISION_TARGET` | `:m6worker` (PID 8215) 真实 SIGKILL | `DECISION(target)`（blocked） | `target`（拒绝旧密码） | `true` | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_APPLY_BEFORE_FINALIZED` | `:m6worker` (PID 8234) 真实 SIGKILL | `DECISION(target)`（blocked） | `target`（拒绝旧密码） | `true` | **PASS** |
| `G07-ROT-SIGKILL-M604_AFTER_FINALIZED_BEFORE_CLEANUP` | `:m6worker` (PID 8254) 真实 SIGKILL | `FINALIZED(target)` | `target`（清理旧世代 `gen0`） | `true` | **PASS** |
| `G07-ROT-IO-write_enospc` | PREPARE `head` 写前 `ENOSPC` | `ENOSPC` | `previous` | `true` | **PASS** |
| `G07-ROT-IO-fsync` | PREPARE `head` `fsync` 失败 | `IO_FAILED` | `previous` | `true` | **PASS** |
| `G07-ROT-IO-rename` | PREPARE `head` `rename` 失败 | `IO_FAILED` | `previous` | `true` | **PASS** |
| `G07-ROT-IO-dirFsync` | PREPARE `head` `dirFsync` 失败 | `DURABILITY_UNCONFIRMED` | `previous` | `true` | **PASS** |
| `G07-ROT-IO-readback` | PREPARE `head` 读回校验失败 | `IO_FAILED` | `previous` | `true` | **PASS** |
| `G07-ROT-DECISION-IO-write_enospc` | DECISION(target) rename 前 `ENOSPC` | `ENOSPC` | `previous` | `true` | **PASS** |
| `G07-ROT-DECISION-IO-fsync` | DECISION(target) rename 前 `fsync` 失败 | `IO_FAILED` | `previous` | `true` | **PASS** |
| `G07-ROT-DECISION-IO-rename` | DECISION(target) rename 前 `rename` 失败 | `IO_FAILED` | `previous` | `true` | **PASS** |
| `G07-ROT-DECISION-IO-dirFsync` | DECISION(target) rename 后 `dirFsync` 失败 | `DURABILITY_UNCONFIRMED` | `target`（拒绝旧密码） | `true` | **PASS** |
| `G07-ROT-DECISION-IO-readback` | DECISION(target) rename 后读回失败 | `IO_FAILED` | `target`（拒绝旧密码） | `true` | **PASS** |

另含并发/CAS/重放与独占写通道实测（`KanataM604RotationFaultMatrixTest.m604_f03` + `KanataM604PasswordRotationTest.m604_04`）：
- `GATE` 期间普通 `tryAcquireLease` 返回 `null`、`executeFencedOrdinaryWrite` 抛 `RESTORE_RECOVERY_REQUIRED`；
- 伪造 owner / stale epoch 的 `exclusiveTx` 抛 `RECOVERY_CAPABILITY_BINDING_FAILED`；合法 `(txnId, ownerId, epoch)` 的 `commitSharedPreferencesForExclusiveTx` 与 `acquireExclusiveCredentialLease` 穿透放行；
- 竞争 owner / stale epoch 发起 `PREPARE` 与 `DECISION` 均被拒绝；篡改 `preparedDigest` 抛 `CAS_PREPARED_DIGEST_MISMATCH`；`FINALIZED` 后重放先前签发的 `RecoveryCapability` 抛 `RECOVERY_CAPABILITY_TX_FINALIZED`。

---

## 三、100k 合成数据集轮换性能基准（CI Run `46573842681` 实测）

**合同阈值**：100,000 条消息合成数据集总耗时 `<= 120,000 ms`，Android 峰值 RSS `<= 524,288 KiB (512 MiB)`，`DEK_before == DEK_after` 且 `dbSha256` 逐字节不变。
（披露：本基准覆盖 Native SQLite 100k 世代 same-DEK rewrap、verbatim 数据库复制、SQLCipher 独立重开校验、recovery verifier 切换及事务控制全阶段；JS 端 Vault/Chat 参与者已在 Vitest 单测与普通 Android Playwright E2E 中独立实测。）

| Android API 级别 | Cold 总耗时 (ms) | Warm 总耗时 (ms) | 其中 KEK Rewrap (ms) | 其中 DB 拷贝 (ms) | 峰值 RSS (`VmHWM`) | DEK / DB 摘要守恒 | 结论 |
|---|---|---|---|---|---|---|---|
| **API 24 (7.0 x86_64)** | **8,918** | **8,925** | 2 / 2 | 161 / 161 | **152,560 KiB (149.0 MiB)** | `true / true` | **PASS** |
| **API 25 (7.1.1 x86_64)** | **6,660** | **6,614** | 1 / 2 | 113 / 111 | **155,484 KiB (151.8 MiB)** | `true / true` | **PASS** |
| **API 33 (13 x86_64)** | **6,471** | **6,460** | 2 / 3 | 162 / 154 | **305,656 KiB (298.5 MiB)** | `true / true` | **PASS** |
| **API 34 (14 x86_64)** | **23,654** | **23,608** | 3 / 2 | 187 / 202 | **273,224 KiB (266.8 MiB)** | `true / true` | **PASS** |

全矩阵 4 个 API 级别均远低于 `120,000 ms` 耗时红线与 `512 MiB` 内存红线，其中核心 AES-GCM KEK 重封装仅耗时 **1–3 ms**，完全验证 Same-DEK 架构设计收益。
