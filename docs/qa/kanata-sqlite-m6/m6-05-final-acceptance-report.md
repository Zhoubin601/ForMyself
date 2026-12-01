# Kanata M6-05 最终验收报告（故障矩阵、历史兼容、KDF Profile 0x0001、全平台矩阵与系统隔离）

- **任务编号**：`KANATA-M6-MASTER-EXECUTION-2026-11-30`
- **阶段范围**：M6-05（G-07 最终故障矩阵、历史版本兼容、KDF Profile `0x0001`、Android API 24/25/33/34 + Web 全矩阵、Android OS Backup 隔离）
- **最终实现 Commit SHA**：`3998101c826c1e31edbcfa46b072f5bff9532978`
- **权威同 SHA CI Run ID**：[`46573842681`](https://github.com/Zhoubin601/ForMyself/actions/runs/46573842681)（6/6 Jobs `success`）
- **执行 Agent**：Neon
- **当前状态**：`READY_FOR_GPT62_REVIEW`（M6-05 全部实测项通过，待 GPT-6.2 独立终审签字关闭）

---

## 一、G-07 最终故障与降级矩阵汇总

在同 SHA CI Run `46573842681` 上，M6-01/02/03 既有故障套件与 M6-04/05 新增故障套件全部联合通过（API 33/34 各 **85/85 PASS, 0 fail, 0 skip**；API 24/25 各 **47/47 PASS, 0 fail, 0 skip**）：

| 故障域 | 覆盖测试类 | 实测项摘要 | 结果 |
|---|---|---|---|
| **导出 / 导入 / SAF / 零化 / 目录 fsync** | `KanataM6F02FaultMatrixTest`, `KanataM6Fix02FaultInjectionTest`, `KanataM6Fix03CommitAndLockTest`, `KanataM6Fix04StableLockTest`, `KanataM6N04SafLifecycleTest` | 写/fsync/rename/dirFsync/readback 故障、目标锁与重入锁稳定性、8 故障点敏感缓冲区零化、SAF 生命周期与取消 | **PASS** |
| **持久化恢复与写入屏障（M6-03 R01–R03）** | `KanataM603N05DurableTxControlTest`, `KanataM603EndToEndRemediationTest`, `KanataM603R2FinalRemediationTest`, `KanataM603R3AdmissionBarrierTest`, `KanataM603R3BackgroundWriterBarrierTest`, `KanataM603R3WebViewWriterBarrierE2ETest`, `KanataM603RestoreEngineAndCoordinatorTest`, `KanataM603BridgeCapabilityTest` | WebView + Native + Todo Widget/Reminder + Preferences + SecureCredentials 统一写入门禁、冷启动恢复、竞争 owner/stale epoch/capability 重放 | **PASS** |
| **主密码与 KEK 轮换故障（M6-04）** | `KanataM604PasswordRotationTest`, `KanataM604RotationFaultMatrixTest`, `tests/KanataM604MasterPasswordRotation.spec.js` | 5 阶段独立进程 `:m6worker` 真实 SIGKILL、PREPARE 5 项 + DECISION(target) 5 项 I/O 故障（rename 前回滚 `previous`，rename 后向前收敛 `target`）、独占事务写通道、并发/篡改/重放 | **PASS** |
| **旧二进制未知状态与 Keystore 失效隔离** | `KanataM605ComplianceAndIsolationTest.m605_03` | 篡改 `head.json` 阻断；**有效 HMAC 签名**的未知 `protocolVersion=999`、`state="FUTURE_UNKNOWN_STATE"`、`activeGenerationId="gen-nonexistent-999"` 全部 Fail-Closed 阻断；删除 AndroidKeyStore HMAC 密钥返回 `TX_CONTROL_KEY_UNAVAILABLE`；真实 `KanataM6StagingRestoreEngine` 解析未知 KPB1 version/profile/scope/非零 reserved 字节抛出 `UNSUPPORTED_FORMAT`。 | **PASS** |

---

## 二、历史兼容性与协议冻结矩阵

由 `tests/kanataM605CompatAndKdf.test.js`（5/5 PASS，包含于 `npm test` **825/825 PASS**）与 Android `KanataM6SchemeCInteropAndNegativeTest` 联合验证：

- **完整备份 v1 ～ v12**：逐版本归一化验证均通过；要求显式 `legacyChat: 'discard'` 确认，未确认时拒绝，确认后 `mode === 'preserve'` 且不破坏现有 Kanata 数据。
- **完整备份 v13**：`prepareKanataFullRestore` 生成 `mode === 'replace'` 并完整保留 Kanata 数据；`validateKanataRestoreSnapshot` 拒绝 `mode: 'merge'`（`INVALID_KANATA_RESTORE_MODE`）；未知未来版本 v14 抛 `UNSUPPORTED_FULL_BACKUP_VERSION`；缺失必需字段（如 `weight`）抛 `INVALID_FULL_BACKUP_WEIGHT`。
- **旧 Kanata 单备份 v1 (`kanata-chat-backup`)**：`readKanataChatBackupSnapshot` 往返无损；拒绝更老的 `formyself-chat-backup`（`LEGACY_CHAT_BACKUP_UNSUPPORTED`）、未知 version=2、未知 `taskPolicy`。
- **KPB1 v1 字节合同**：Header 固定 64B、`FORMAT_VERSION=1`、`CIPHER_SUITE=1`、`SCOPE_KANATA_SINGLE=1`、`PAYLOAD_LOGICAL_V1=1`、`FRAME_LIMIT=65536`；Web 与 Android 真实引擎均拒绝未知 version / profile / scope / 非零 reserved 字节（`UNSUPPORTED_FORMAT`）。
- **Schema 001～005 与 53 表目录**：`KANATA_SCHEMA_VERSION=5`、`application_id=0x4b4e5441`、53 表 / 50 Footer 表、指纹 `8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a` 零漂移。

---

## 三、KDF Profile `0x0001` 专项实测（Web + Android API 24 / 25 / 33 / 34）

严格遵守**禁止用 Synthetic Profile `0xff01` 冒充 Production Profile `0x0001`** 原则：两端均显式验证 `PRODUCTION_PROFILE (0x0001) != SYNTHETIC_PROFILE (0xff01)`，并在 `PBKDF2-HMAC-SHA256` 600,000 轮下通过官方 `vectors-v1.json` KAT 字节级逐位一致校验（`KPB1/KEK\0 || salt16 || backupId16` -> `baseKekHex`）：

| 平台 / API | JCA / 加密提供者 | KAT 跨端一致 | Cold 600k (ms) | Warm 600k (ms) | 取消响应延迟 (ms) | 1024B 通过 / 1025B 及孤立代理拒绝 | 6 组边界 UTF-8 Hex 一致性 | 结论 |
|---|---|---|---|---|---|---|---|---|
| **Web (Node/WebCrypto)** | Node `webcrypto.subtle` | `true` | N/A | N/A | N/A | `true` | 严格区分 NFC/NFD、BOM、NUL | **PASS** |
| **Android API 24 (7.0)** | `AndroidOpenSSL` (HMAC & GCM) | `true` | 485 | 492 | 0 | `true` | `asciiHex=05b2faa5...`, `chineseHex=fd83db5d...`, `astralHex=9b2ed4ef...`, `nfcHex=62a1ffb6...`, `nfdHex=d31cbf43...`, `bomHex=64662d24...` | **PASS** |
| **Android API 25 (7.1.1)** | `AndroidOpenSSL` (HMAC & GCM) | `true` | 367 | 385 | 0 | `true` | 与 API 24/33/34 逐字节完全一致 | **PASS** |
| **Android API 33 (13)** | `AndroidOpenSSL` (HMAC & GCM) | `true` | 289 | 293 | 0 | `true` | 与 API 24/25/34 逐字节完全一致 | **PASS** |
| **Android API 34 (14)** | `AndroidOpenSSL` (HMAC & GCM) | `true` | 2,214 | 2,205 | 2 | `true` | 与 API 24/25/33 逐字节完全一致 | **PASS** |

---

## 四、Android OS Backup / Data Extraction 隔离与生产隔离审计

1. **目录与资源规则**：
   - `KanataDurableTxControl.defaultControlRoot()` 位于 `Context.getNoBackupFilesDir()`（实测路径：`/data/data/com.yubin.formyself.m2qa/no_backup/kanata-tx-control-v1`）。
   - `AndroidManifest.xml` 已显式配置 `android:fullBackupContent="@xml/backup_rules"` 与 `android:dataExtractionRules="@xml/data_extraction_rules"`。
   - `backup_rules.xml`（Android <= 11）与 `data_extraction_rules.xml`（Android 12+ `<cloud-backup>` 与 `<device-transfer>`）均显式排除：
     - `file:formyself`
     - `file:kanata-tx-control-v1`
     - `file:spool`
     - `sharedpref:CapacitorStorage.xml`
     - `sharedpref:NativeBiometricSharedPreferences.xml`（已经实查 `@capgo/capacitor-native-biometric` 源码核实，并移除曾误写的 `NativeBiometricKey.xml`）
     - `sharedpref:.`（覆盖空名 `.xml` 与全部插件/小组件 prefs）
     - `database:.`
2. **生产隔离守恒**：
   - 普通 APK `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'`；
   - Synthetic Release 构建在 API 33 / API 34 CI 与本地均被强制阻断（exit code `1`）；
   - 全流程零真实用户数据访问、零生产存储路由变更、零 APK 发布。

---

## 五、平台限制与未覆盖项透明披露

1. **Android API 24 / 25 WebView 52 平台限制**：
   - GitHub Actions 官版 `android-24;default;x86_64` 与 `android-25;default;x86_64` 内置 AOSP WebView `52.0.2743.100`，低于 Capacitor 8 Bridge 所需的现代 WebView 最低版本。
   - 因此 API 24 / 25 运行 `MODE=native-only`（全部 12 个 Native 测试类、含 `KanataM6Fix02FaultInjectionTest` 的全部 5 个纯 Native 方法，共 **47/47 PASS, 0 fail, 0 skip**），明确排除依赖 WebView Bridge 的类与 `Fix02#p1_03`，并在 `bridge-report.json` 中机器可读披露；全部 WebView Bridge 端到端类在 API 33 与 API 34（现代 WebView 113+）上完整运行并 **85/85 PASS**。
2. **真机物理断电 / 内核崩溃**：
   - 按冻结验收合同范围声明，自动化 CI 覆盖的是真实独立 OS 进程（`:m6worker`）`SIGKILL` 与 `write/fsync/rename/dirFsync/readback` 故障注入；物理拔电池断电与硬件掉电属于合同标注的未自动化覆盖范围。
