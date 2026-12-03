# Kanata M6-04 / M6-05 全流程与 RV-02 整改执行日志

- **主任务编号**：`KANATA-M6-MASTER-EXECUTION-2026-11-30` → 终审整改 **`KANATA-M6-RV-02`**
- **执行 Agent**：Neon
- **独立终审指定方**：GPT-6.2（最终状态保持 **`READY_FOR_GPT62_REVIEW`**）
- **目标仓库 / 分支 / 工作树**：`Zhoubin601/ForMyself` / `m6/04-05-completion` / `.worktrees/kanata-m6-04-05`
- **初始基线 Commit SHA**：`b633a7d74c9b9b725c57a3396d548a9282dd4455`（RV-02 起点实现 `3998101c` / 归档 `dd8c2e23`）
- **最终同 SHA 全绿实现 Commit SHA**：`363743b9c83c52bea06552b96d1cb35fd57e1f07`（与已验证树 `d9c779cd5b6ca90d57ebee996ac8759eb20440d1` 完全一致，非破坏 `-s ours` 合并保留远端 `2344cccb` 历史）
- **最终权威同 SHA CI Run ID**：`47028402948`（**6/6 Jobs `success`**）

---

## 一、首轮交付与 RV-02 终审整改执行轨迹

| 阶段 | 核心交付与处理摘要 | 状态 |
|---|---|---|
| **P0–P7 首轮 M6-04/05** | 完成双槽轮换状态机、Same-DEK 封套重封装、独立进程 SIGKILL / 10 项 I/O 矩阵、KDF `0x0001`、OS Backup 隔离及 Run `46573842681`（6/6 PASS），交付 `3998101c` / `dd8c2e23`。 | 已合入历史 |
| **RV-01 跨层 DECISION 脑裂修复** | 1) 新增 `normalizeNativeRotationProbe` 与 `reconcileCrossLayerRotationState`；2) `auth.js#probeRotationAuthority()`、`unlockWithPassword()` 及 `unlockWithBiometric()` 统一经跨层仲裁判断 `ACTIVE/PREVIOUS/TARGET/BLOCKED`，阻断缺失 `targetDigest` 或 `txnId` 时回退主槽；3) `masterPasswordRotationCoordinator.js` 补齐 `commitRotationDecision` 回调异常重探、`RECOVER_TARGET_NATIVE_ONLY` 全域参与者（Auth/Vault/Chat+Archives/Native）无吞错独占租约收敛及 `reopenAfterFinalized` 前置 Native FINALIZED 核验；4) Native `KanataM6GenerationStore.verifyRecoveryPasswordForHead` 与 `KanataM6RestoreBridgePlugin` 取消 `DECISION(target)` 缺目标验证器时的 `OLD_PW` 主槽回退并在认证前强制核验绑定；5) 新增 `KanataM604WebViewRotationE2ETest#m604_01`、Vitest `RV01-01..06` 与 `KanataM604PasswordRotationTest#m604_05`。 | **PASS** |
| **RV-02 WAL 摘要与崩溃一致性** | 1) 先分析 GATE 冻结 Previous SHA → PREPARE `.wal-stage` 隔离检查点 → PREPARED `preparedDigest` 固化 → 恢复只读 `preflightExisting` 缓存沙箱完整调用链；2) 修复 `checkpointWalTruncateStrict()` 以 `OPEN_READWRITE \| ENABLE_WRITE_AHEAD_LOGGING \| NO_LOCALIZED_COLLATORS` 打开 SQLCipher 避免退回回滚日志导致 `(-1,-1)` 失败，并修正 `computeLogicalChecksumHex()` Schema 005 真实表名（`archived_message_marks`、`world_events`）；3) 新增 `m604_wal_checkpoint_crash_consistency` 在 API 24/25/33/34 全通过。 | **PASS** |
| **RV-03 100k WebView+Native 全链路基准** | 1) 在 `restoreStateQaProbe.js`、`kanataStore.js` 与 `KanataM604WebViewRotationE2ETest#m604_02` 跑通真机 `MainActivity` WebView + Coordinator `rotate()` + 100k Native SQLite + 20 Vault + 200 页 JS 归档（10,050 消息）冷/热两轮改密；2) 修复 Chromium seccomp 沙箱因 `dumpsys meminfo <pid>` 崩溃隐患，改用内核 `/proc` 动态列匹配采集 `VmRSS` / `VmHWM` 与 `peakWebRendererEffectiveKiB` 门禁检查，实测 API 33 `17.1s / 211.0 MiB`、API 34 `25.6s / 235.4 MiB`。 | **PASS** |
| **RV-04 真实历史 Fixture 替代** | 基于 `git show <commit>` 运行真实历史序列化器导出 `v01..v03, v05..v13` 与 `kanata-chat-backup/v01` 至 `docs/qa/kanata-sqlite-m6/fixtures/` 并建 `manifest.json` 登记 SHA-256，如实披露 Git 历史从未存在 `v4` 并升级 `tests/kanataM605CompatAndKdf.test.js`（7/7 PASS）。 | **PASS** |
| **独立双轮对抗审查与修复归零** | Pass 1 与 Pass 2 联合检出 `RECOVER_TARGET_NATIVE_ONLY` 吞错/漏参与者/`OLD_PW` 主槽回退、Native 缺 target verifier 回退、`RECOVER_PREVIOUS_NATIVE_ONLY` 对 `FINALIZED && blocked` 误判、`KanataM6N01CryptoProbeTest` 行 835 Java 11 `String.repeat` 破坏 API 24/25 等问题，逐项根治并补测后经独立审查员复核回复 `ALL_RESOLVED`（0 CRITICAL / 0 MAJOR 遗留）。 | **PASS** |
| **最终本地验证与远端 6/6 CI** | 本地复跑 `npm run check`、`npm run build`、`npx cap sync android`、普通 Android 隔离构建及 `Codex_Todo_WebView34` (`emulator-5564`) 12/12 真机全绿；就远端 `origin/m6/04-05-completion` 已存在 `2344ccc` 分叉先向用户报告并按授权 `merge -s ours` 正常快进推送 `363743b9`，在 CI Run `47028402948` 取得 **6/6 Jobs 全绿** 并下载核对全部 5 份官方 Artifacts。 | **`READY_FOR_GPT62_REVIEW`** |

---

## 二、最终代码变更清单（RV-02 `dd8c2e2..363743b9`）与验证快照

- **新增（15 项）**：`KanataM604WebViewRotationE2ETest.java`、`docs/qa/kanata-sqlite-m6/fixtures/manifest.json` 及 13 份历史备份脱敏 Fixture（`full-backup/v01..v03, v05..v13.json`、`kanata-chat-backup/v01.json`）。
- **修改（21 项）**：`KanataDurableTxControl.java`、`KanataSqlitePlugin.java`、`KanataM6GenerationStore.java`、`KanataM6KillableWorkerService.java`、`KanataM6RestoreBridgePlugin.java`、`KanataM604PasswordRotationTest.java`、`KanataM604RotationFaultMatrixTest.java`、`KanataM6N01CryptoProbeTest.java`、`docs/qa/kanata-sqlite-m6/run-m6-ci.sh`、`src/application/contracts.d.ts`、`src/application/masterPasswordRotationCoordinator.js`、`src/composables/useAppController.js`、`src/features/chat/kanataStore.js`、`src/main.js`、`src/platform/storage/restoreStateQaProbe.js`、`src/services/masterPasswordChange.js`、`src/stores/auth.js`、`tests/KanataM604MasterPasswordRotation.spec.js`、`tests/ProtectedAccess.spec.js`、`tests/kanataM605CompatAndKdf.test.js`、`tests/types/contracts.ts`。
- **最终同 SHA 验证（`363743b9` · Run `47028402948`）**：
  - `npm run lint`: 0 errors（60 既有警告）
  - `npm test`: **827/827 PASS**
  - `npm run test:component`: **50 files / 482/482 PASS**
  - `npm run typecheck` & `vite build`: PASS
  - `android` Job: 普通 Debug 单测/编译 + API 34 Playwright E2E PASS（15 tests: 0 fail, 1 skipped `TodoWidgetHarness#launcherFixture`）
  - `m6-native-legacy-android (24 / 25)`: **49/49 PASS**（0 fail, 0 skip）
  - `m6-synthetic-android (33 / 34)`: **89/89 PASS**（0 fail, 0 skip）+ Synthetic Release Block PASS
