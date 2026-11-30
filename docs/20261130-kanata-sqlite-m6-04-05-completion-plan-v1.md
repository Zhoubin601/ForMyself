# Kanata SQLite M6-04 / M6-05 剩余阶段统一完成计划书 v1

- **计划编号**：`KANATA-M6-04-05-COMPLETION-PLAN-2026-11-30`
- **仓库**：`Zhoubin601/ForMyself`
- **执行分支**：`m6/03-r3-writer-barrier`
- **计划基线 HEAD**：`486be242cda43230cccdbfcf37349a0edc86828f`
- **已验收实现基线**：`8954dd4a29cc1dcd848221c428915dca832fcda6`
- **范围基线**：`docs/20261129-kanata-sqlite-m6-final-acceptance-contract-v1.md`
- **合同编号**：`KANATA-M6-FINAL-ACCEPTANCE-2026-11-29`
- **计划日期**：2026-11-30
- **计划状态**：`READY_TO_EXECUTE`
- **阶段状态**：M6-04 `NOT STARTED`；M6-05 `NOT STARTED`
- **总目标**：完成 M6-04、M6-05，取得独立终审签核，满足合同规定的 `M6 CLOSED` 条件。

---

## 1. 执行摘要

本计划将剩余 M6 工作统一排程，按合同要求保留两个独立阶段的实施、证据和验收边界：

1. **M6-04：主密码与密钥轮换**——实现可跨进程恢复的主密码事务，覆盖 Auth Verifier、所有 `protectedModules` 参与者和 Kanata SQLite 本机 KEK 封套；同一 SQLite DEK 必须保持不变。
2. **M6-05：最终故障矩阵与兼容性验收**——完成 G-07、N-05、N-06 最终验证，复核历史备份兼容、API 24/25 Native 能力、API 33/34 完整 Synthetic CI、Web 回归、发行 KDF Profile 和系统备份隔离。
3. **M6 总体关账**——所有证据绑定同一最终实现 SHA，归档原始日志与 Artifact，生成唯一的 `KANATA M6 FINAL ACCEPTANCE REPORT`，由 GPT-6.2 独立终审。

本计划是统一执行路线，不把 M6-04 与 M6-05 合并成一个验收阶段。M6-04 必须先独立通过，才能进入 M6-05 最终关账。

## 2. 当前基线与已确认缺口

### 2.1 已完成且不重开的阶段

| 阶段 | 状态 | 处理方式 |
| --- | --- | --- |
| M6-00 | PASS | 保持关闭，不重新设计 |
| M6-01 | PASS | 保持关闭，不修改 KPB1 v1 字节合同 |
| M6-02 | PASS | 保留既有 Scheme C 与容量实验结论，不重复无关实验 |
| M6-03 | ACCEPTED / CLOSED | 保持关闭，不重开 R01 / R02 / R03 |

M6-03 最终实现 SHA 为 `8954dd4a29cc1dcd848221c428915dca832fcda6`；该 SHA 的 Quality Run `46247410698` 已 4/4 Job 成功。M6-03 验收报告与机器证据已在本分支文档提交 `486be242cda43230cccdbfcf37349a0edc86828f` 中更新。

### 2.2 M6-04 源码现状与缺口

已检查的现有实现：

- `src/services/masterPasswordChange.js`：已有 `changeMasterPasswordTransaction`，按顺序调用 reencryptors，失败后按逆序用旧密码补偿；当前实现主要依赖进程内流程，尚无完整持久化的 GATE / PREPARED / DECISION / FINALIZED 轮换协议。
- `src/application/protectedModules.js`：受保护参与者当前为 `passwords` 与 `chat`，Registry 已提供 resolve、load、reencrypt、flush、release、suspendPersistence。
- `src/composables/settings/useSecuritySettings.js`：现有 UI 已调用 `protectedAccess.runOperation`、`protectedAccess.reencryptors()`、`changeMasterPasswordTransaction` 和 `authStore.commitPasswordChange`，可保留既有入口，不重做 UI。
- `src/stores/auth.js`：已有新 Verifier 写入/读回和生物凭据更新；需要补齐可恢复的 previous / target Verifier 槽、Native recovery verifier 协调及 DECISION 后的收敛语义。
- `src/features/vault/vaultStore.js` 与 `src/features/chat/kanataStore.js`：当前 `reencrypt` 会更新各自现有持久化材料；需要增加可准备、验证、切换、回滚、最终清理的双槽能力，避免进程中断后只留下混合密码状态。
- `android/app/src/main/java/com/yubin/formyself/KanataKeyEnvelope.java`：已有 v1 AES-256-GCM DEK 封套、读回验证与 AtomicFile 写入；需要补充使用调用方提供的原 DEK 生成新封套的安全 rewrap 路径。
- `src/platform/security/kanataSqliteKek.js` 与 `KanataM6GenerationStore.deriveLocalKek`：现有 KEK 派生采用固定域分离、严格 UTF-8、PBKDF2-HMAC-SHA256 600000 次；保持既有 v1 派生语义。
- `KanataM6GenerationStore.stageKpb1IntoGeneration` 当前为新恢复世代生成新 DEK。M6-04 必须新增独立的同 DEK rewrap 路径，不能把恢复时生成新 DEK 的逻辑误用为主密码轮换。

### 2.3 M6-05 已知基线与缺口

- `KanataM603N05DurableTxControlTest` 已覆盖 Native CAS、不可逆方向、未知协议版本、Keystore 持久性、ENOSPC、文件 fsync、rename、目录 fsync、读回和独立进程 SIGKILL 等恢复控制基础；M6-05 需要把这些既有证据与 M6-04 轮换事务专属场景组合验收，不重复制造平行状态机。
- 当前 Quality workflow 有 Web、普通 Android、Synthetic API 33、Synthetic API 34 四个主要 Job。M6-05 还需对 API 24 / 25 的 Native Crypto、SQLCipher、SAF 能力进行最终 SHA 复测。
- M6-02 历史证据中 API 24 / 25 的 Native N-01 / N-02 / N-04 曾通过；原厂 WebView 52.0.2743.100 低于 Capacitor 8 支持门槛，N-03 Bridge 在 API 24 / 25 保持已知 BLOCKED。M6-05 必须重新实测 Native 能力，并如实保留该 Bridge 限制。
- `KanataM6PortableCrypto` 已定义生产候选 Profile `0x0001` 和隔离 Synthetic Profile `0xff01`。最终冻结 `0x0001` 前必须有 API 24 / 25 与较新支持版本的字节向量、延迟、内存和取消证据。
- 当前 Android Manifest 设置 `android:allowBackup="true"`，未见显式 `fullBackupContent` / `dataExtractionRules` 引用。Native control root 已位于 `getNoBackupFilesDir()`；仍需逐项审计 spool、旧恢复材料、Preferences 与生成世代路径，确认均不会进入 OS cloud backup 或 device transfer。

## 3. 总体执行顺序

| 顺序 | 工作包 | 归属 | 退出条件 |
| --- | --- | --- | --- |
| P0 | 分支、CI、工作树与冻结合同预检 | 通用 | 当前文档提交 CI 结束；确认 HEAD、干净 worktree、无未知修改 |
| P1 | 主密码轮换协议与双槽设计落地 | M6-04 | Native 与 JS 共享同一事务身份、参与者清单和状态方向 |
| P2 | 受保护参与者、Auth 与 SQLite DEK 同值 rewrap | M6-04 | previous / target 双槽均可独立读回；同一 DEK 指纹一致 |
| P3 | 轮换故障测试、100k 性能与 M6-04 独立验收 | M6-04 | 全部强制用例通过，100k 合成数据改密不超过 120 秒，独立签核 PASS |
| P4 | 全阶段故障矩阵与兼容性回归 | M6-05 | G-07、N-05、N-06 证据完整，旧格式和未知输入行为明确 |
| P5 | API 24 / 25、API 33 / 34、Web 与系统隔离终验 | M6-05 | 平台矩阵、KDF Profile、Manifest / OS Backup 证据完成 |
| P6 | 同 SHA 最终 CI、Artifact 与机器证据收口 | M6-05 / 总体 | 所有必要 Job 对应同一最终实现 SHA，Artifact 可读取且未过期 |
| P7 | 最终独立审计与 M6 总体关账 | 总体 | M6-04、M6-05 均 PASS；GPT-6.2 签核后才标记 M6 CLOSED |

### P0：预检

1. 等待当前文档提交 SHA `486be242cda43230cccdbfcf37349a0edc86828f` 对应的 Quality Run `46351213313` 完成，并核对全部 Job 结论。
2. 同步远端分支并核对 HEAD；禁止 reset、clean、force-push。
3. 在独立 worktree `.worktrees/kanata-m6-04-05` 工作，先确认没有用户未提交文件或未知修改。
4. 复核冻结合同和 M6-03 最终报告；M6-00～M6-03 只读复用。

## 4. M6-04：主密码与密钥轮换实施计划

### 4.1 事务协议

复用 M6-03 已接受的 JS Writer Admission 与 Native Durable Writer / `control.lock`，不新增第二套 writer fence。

目标事务流程：

1. 验证旧主密码或已授权的生物认证，并完成新密码输入校验；错误密码不得创建事务或写入目标槽。
2. 置应用恢复阻断状态，关闭 JS Writer Admission，flush 已接受的 Store 队列并等待在途 lease 归零。
3. 关闭 Native writer admission，排空原生 writer；在同一 Native durable control 下建立轮换 GATE。
4. 登记固定的 previous / target 槽、事务 ID、owner、epoch、参与者清单、协议版本和输入摘要。
5. 生成 target Auth Verifier、Native recovery verifier、受保护模块 target 密文材料，以及 SQLite target generation / envelope。
6. 对每个 target 参与者执行独立读回和业务身份校验；验证旧槽仍可读、target 槽可由新密码读取。
7. 持久化 PREPARED 及不可变 digest；PREPARED 后禁止替换参与者、previous / target 引用或输入摘要。
8. 所有 target 材料验证通过后，只持久化一次 DECISION(target)；该决定是唯一不可逆线性化点。
9. DECISION(target) 后只允许向 target 收敛：更新权威活动槽、验证 Auth / recovery verifier / 参与者 / SQLite active route，最后推进 FINALIZED。
10. FINALIZED 且权威 head 与 active route 读回成功后，才允许退休 previous 槽并重开普通 writer。
11. 任何状态不明、持久性未确认、回滚失败或控制记录损坏均保持 blocked，保留 previous / target 材料，不自动删除。

PREPARED 前或 DECISION 前失败：按固定逆序补偿已准备参与者；补偿失败设置 `rollbackFailed` 并保持 blocked。DECISION 后严禁反向回滚，必须按已持久化方向幂等收敛。

### 4.2 参与者与目标改动

| 参与者 | 主要代码落点 | 计划改造 |
| --- | --- | --- |
| 事务编排 | `src/services/masterPasswordChange.js` | 扩展现有 helper，支持 durable rotation driver、prepare / verify / decide / recover / finalize；保留逆序补偿和 rollbackFailed 语义 |
| 受保护模块注册 | `src/application/protectedModules.js`、`src/stores/protectedAccess.js` | Registry 提供稳定参与者 ID 与轮换适配器；保持 `passwords`、`chat` 的现有加载/释放/flush 契约 |
| 密码库 | `src/features/vault/vaultStore.js` | target 加密数据与类别材料先写入独立槽并读回验证；DECISION 后切换；FINALIZED 后清理旧槽 |
| Kanata legacy 数据与历史页 | `src/features/chat/kanataStore.js`、`src/features/chat/storage/kanataRepository.js`、`src/features/chat/storage/messageArchiveRepository.js` | target 主密文与归档页 copy-on-write；旧页在 FINALIZED 前保留；用稳定 ID、页索引、摘要和内容校验完整性 |
| Auth / 生物凭据 | `src/stores/auth.js`、`src/platform/security/secureCredentials.js`、`src/composables/settings/useSecuritySettings.js` | Auth Verifier 与 Native recovery verifier 双槽；DECISION 后刷新生物凭据；刷新失败安全清除 binding 并禁用生物入口，主密码恢复能力保持有效 |
| SQLite KEK / DEK | `android/app/src/main/java/com/yubin/formyself/KanataKeyEnvelope.java`、`docs/qa/kanata-sqlite-m6/syntheticDebug/java/com/yubin/formyself/KanataM6GenerationStore.java` | 新增 same-DEK rewrap：旧 KEK 解封 DEK，新 KEK + 新 salt / nonce 封装同一 DEK；target generation 独立封存和读回 |
| Native 事务 Bridge | `docs/qa/kanata-sqlite-m6/syntheticDebug/java/com/yubin/formyself/KanataM6RestoreBridgePlugin.java` 或独立 rotation plugin | 复用 DurableTxControl CAS、owner / epoch、同一 control.lock、恢复能力和冷启动恢复；不暴露明文密钥或密码日志 |

### 4.3 SQLite same-DEK 不变量

- 轮换前后 `dekFingerprintHex` 必须完全相同。
- 轮换前后 SQLCipher DB 内容摘要、Schema 001～005、application_id、user_version、业务数据身份与计数保持一致。
- 新封套必须使用新 KEK 派生材料和新随机 salt / nonce；不得复用 AES-GCM nonce。
- old KEK 只能解封 previous envelope；new KEK 必须独立解封 target envelope。
- 不执行 SQLCipher `rekey`，不生成新 DEK，不修改 KPB1 v1，不修改 Schema 或 checksum。
- 所有 KEK、DEK、raw SQLCipher key、密码和明文缓冲在 finally 中清零；不进入日志、普通 Preferences 或 Artifact。

### 4.4 M6-04 必测矩阵

1. 错误旧密码、错误新密码确认、重复提交、取消与 Activity 生命周期竞争。
2. `passwords`、`chat`、Auth Verifier、Native recovery verifier、SQLite envelope 各参与者单独失败与组合部分失败。
3. PREPARED 前后每个持久写点的强杀；DECISION 前失败的逆序补偿。
4. DECISION(target) 后在切换、读回、FINALIZED、旧槽退休前分别强杀；重启只能向 target 收敛。
5. `rollbackFailed` 后 JS 与 Native 普通 writer 持续 blocked，previous / target 材料均保留。
6. 丢失 Bridge 回调、重复冷启动、重复 finalize、重复 cleanup，必须幂等。
7. old / new Verifier、Vault、Kanata 主数据、归档页与 SQLite target slot 分别独立读回；完成后旧密码拒绝、新密码成功。
8. 生物凭据更新失败：生物入口安全禁用，主密码仍能解锁所有目标参与者。
9. 100k 合成数据完整主密码变更耗时不超过 **120 秒**；记录冷/热运行、KDF、各参与者耗时、峰值 RSS / Native Heap / Java Heap。
10. Android RSS 不超过 **512 MiB**；不因改密路径变化而触发 Web RSS 超过 **768 MiB**。

建议新增或扩展：
- `tests/masterPasswordSecurity.test.js` 与 `tests/ProtectedAccess.spec.js`：事务与 Registry 单测。
- `docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM604PasswordRotationTest.java`：Native 双槽、same-DEK、控制状态与冷启动。
- `docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM604RotationFaultMatrixTest.java`：强杀、故障注入、回滚和幂等。
- 将新测试纳入 `run-m6-ci.sh` 的 API 33 / API 34 完整 Synthetic 套件。

### 4.5 M6-04 交付与关闭门槛

- M6-04 专项实现报告与机器证据 JSON。
- 参与者清单、槽摘要、same-DEK 指纹对照、测试 XML、原始 logcat、性能样本。
- Web、普通 Android、Synthetic API 33、Synthetic API 34 同 SHA 通过。
- 必测用例无失败、无未解释跳过；生物失败与 rollbackFailed 的安全行为有单独证据。
- GPT-6.2 独立审查无未关闭 Blocker 后，M6-04 才能标记 `PASS / CLOSED`。

## 5. M6-05：最终故障矩阵与兼容性验收计划

### 5.1 G-07 故障矩阵

将 M6-03 已接受的恢复故障证据作为基线，并新增 M6-04 轮换事务场景。所有故障点都必须记录注入位置、原始错误、权威 head、恢复方向、材料保留情况及重启结果。

| 故障域 | 必测场景 |
| --- | --- |
| 事务状态 | GATE / PREPARED / DECISION / FINALIZED 各阶段 SIGKILL、force-stop、重复冷启动 |
| 文件耐久 | 文件 write、fsync、rename、parent dir fsync、readback 失败；ENOSPC |
| 密码学 | 错误密码、错误 KEK、封套篡改、密文截断、替换、重放、未知 Profile |
| 回调与生命周期 | Bridge callback 丢失、取消、Activity pause/resume、进程死亡后恢复 |
| 并发与所有权 | 多任务、多 owner、旧 epoch、重复 lease release、旧事务能力重放 |
| 回滚与清理 | 参与者逆序补偿、rollbackFailed、旧槽清理失败、孤儿材料、重复 finalize |
| 数据完整性 | Schema / application_id / user_version / DB digest / DEK fingerprint / 业务稳定 ID |

真实硬件物理断电不作为本轮自动化签核必需条件；必须保留模拟器独立进程 SIGKILL、force-stop 和明确 I/O 故障注入证据。

### 5.2 兼容矩阵

逐项使用仓库内历史 fixture 与真实解析入口，不以新建的等价样本替代原 fixture：

- `formyself-full-backup` v1～v12：逐版本验证核心记录、旧版缺字段默认值与旧聊天隔离语义。
- `formyself-full-backup` v13：验证 Kanata 产品组合及既有恢复语义。
- 旧 `kanata-chat-backup` v1：验证旧单项备份读取与不支持合并的既有规则。
- KPB1 v1：固定向量、跨实现字节互操作、完整 EOF、认证失败、损坏、截断、乱序、重复帧、错误密码。
- 未知备份版本、未知 scope、未知必需字段、未知协议版本：必须安全拒绝，不能返回部分新数据或回退到宽松解析。
- Schema 001～005：校验源 SQL、目录、历史 checksum、application_id、user_version 均无变化。

现有 `tests/fullBackup.test.js`、`tests/kanataBackup.test.js`、`tests/kanataPortableBackupCodec.test.js` 为复用入口；仅补足缺少的原始 fixture 与断言，不重复造一套兼容解析器。

### 5.3 平台矩阵与 KDF Profile

| 平台 | M6-05 最终验收范围 | 说明 |
| --- | --- | --- |
| Android API 24 | Native Crypto / SQLCipher / SAF / same-DEK rewrap / durable control | N-03 Capacitor Bridge 受原厂 WebView 52 限制，按合同披露 |
| Android API 25 | Native Crypto / SQLCipher / SAF / same-DEK rewrap / durable control | 同 API 24 |
| Android API 33 | 完整 Synthetic 恢复、改密、故障矩阵 | 必须 0 failed、0 skipped |
| Android API 34 | 完整 Synthetic 恢复、改密、故障矩阵 | 必须 0 failed、0 skipped |
| Web | `npm run check` 完整回归 | 兼容旧备份和密码变更事务 |

KDF Profile `0x0001` 冻结前必须完成：

1. 严格 UTF-8 字节语义：ASCII、中文、辅助平面、组合字符、前导 BOM、非法 surrogate 和 1024 字节边界。
2. 固定 KAT 向量与 Web / Native 派生字节完全一致。
3. API 24、25、33、34 记录实际 provider、派生耗时、峰值内存、取消响应与错误分类。
4. 确认 Synthetic Profile `0xff01` 与生产候选 Profile `0x0001` 隔离；CI 不得把 Synthetic Profile 结果冒充生产 Profile 通过。
5. 只有所有平台门槛通过，才把 `0x0001` 标记为已冻结；否则记录阻断原因并保持未冻结，不能降低门槛换取 PASS。

API 24 / 25 的低版本平台 Job 只执行 Native 可独立验证的用例；不得把 WebView 52 的 Bridge 不可用改写成通过或跳过。完整真实 Bridge 路径在 API 33 / 34 及满足 Capacitor WebView 门槛的环境验收。

### 5.4 OS Backup 与旧二进制隔离

1. 审计 `KanataDurableTxControl.defaultControlRoot`、spool、staging、generation、旧恢复文件和 Preferences 的真实落盘目录。
2. 检查最终 merged Manifest、`allowBackup`、Android 12+ `dataExtractionRules`、旧版 `fullBackupContent` 与 cloud backup / device transfer 两种路径。
3. 证明 transaction head、records、payloads、generation DB、envelope、manifest、spool、临时文件及恢复材料均不会进入普通系统备份。
4. 若发现任一敏感路径可被备份，只增加最小必要排除规则；不得扩大成无关数据清理或改变自定义备份格式。
5. 使用旧协议版本、未知状态、未知 generation、缺失 Keystore key、控制记录损坏等样本验证旧二进制/旧路径不能接管未知状态，必须 Fail-Closed。
6. Synthetic Release 必须继续被 Gradle 阻断；普通 APK `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'` 保持不变。

### 5.5 M6-05 交付与关闭门槛

- G-07 / N-05 / N-06 逐项验收账本。
- v1～v13、旧 Kanata v1、KPB1 v1 的兼容矩阵和未知输入拒绝证据。
- API 24 / 25 Native 原始日志、API 33 / 34 Synthetic JUnit XML、Web 测试结果。
- KDF Profile `0x0001` 字节向量、provider、耗时、内存与取消报告。
- merged Manifest、OS backup / extraction rules 检查结果。
- 所有必要测试与 Artifact 均可追溯；M6-05 独立审查无未关闭 Blocker 后标记 `PASS / CLOSED`。

## 6. CI 与证据归档策略

### 6.1 必需 CI

保留合同规定的四个主门禁：

1. Web：`npm run check`。
2. 普通 Android：Debug build、unit tests、Instrumentation、WebView Playwright。
3. Synthetic Android API 33：全量 M6 测试。
4. Synthetic Android API 34：全量 M6 测试。

增加 API 24 / API 25 Native-only 兼容验证 Job 或等价可复现设备运行；低版本 Job 不替代四个主门禁。

所有结果必须绑定同一个最终实现 Commit SHA。文档签核提交可以单独触发 CI，但不得拿文档提交的 CI 冒充实现 SHA 的验证。

### 6.2 Artifact

至少保留：

- `android-test-reports`
- `m6-synthetic-api33-reports`
- `m6-synthetic-api34-reports`
- `m6-native-api24-reports`
- `m6-native-api25-reports`

每份 Artifact 记录 ID、名称、大小、创建时间、过期时间、SHA 对应关系与原始 XML / 日志位置。未上传、已过期、无法读取或缺少原始计数的 Artifact 不得记为完整。

### 6.3 最终证据文件

建议交付：

- `docs/qa/kanata-sqlite-m6/m6-04-final-acceptance-report.md`
- `docs/qa/kanata-sqlite-m6/m6-04-final-evidence.json`
- `docs/qa/kanata-sqlite-m6/m6-05-final-acceptance-report.md`
- `docs/qa/kanata-sqlite-m6/m6-05-final-evidence.json`
- `docs/qa/kanata-sqlite-m6/m6-final-acceptance-report.md`
- `docs/qa/kanata-sqlite-m6/m6-final-evidence.json`

机器证据必须列出完整变更文件清单、最终实现 SHA、合同 SHA、测试计数、跳过项、CI Run、Job ID、Artifact ID、平台限制、未执行项和最终审查结论。

## 7. Git、工作区与安全边界

- 在 `m6/03-r3-writer-barrier` 分支按普通 fast-forward 提交；不 force-push、不 reset、不 clean、不覆盖用户文件。
- 在独立 worktree `.worktrees/kanata-m6-04-05` 实施，提交前核对完整 diff 与未跟踪文件。
- 不合并 `main`、`Kanata` 或 `M`，不发布 APK、不创建 GitHub Release。
- 不读取、复制、迁移、恢复或删除真实用户数据库、真实备份、旧 JSON 或恢复日志。
- 不修改 Schema 001～005、历史 checksum、KPB1 v1 字节合同或既有业务语义。
- 不执行完整 DEK 轮换；只允许同一 DEK 的本机 KEK 封装轮换。
- 不启用普通 APK SQLite 生产激活，不修改 `kanataCanonicalStorage='legacy'` 或 `KANATA_M2_SYNTHETIC=false`。
- 不启动 M7，不做无关 UI、性能或业务重构。
- 若实现需要修改 Schema、KPB1 字节合同、生产 canonical 路径或安全模型，立即停止并单独请求用户批准。

## 8. 最终 M6 CLOSED 签核清单

以下条件必须全部满足：

- [ ] M6-00 / M6-01 / M6-02 / M6-03 保持既有 PASS。
- [ ] M6-04：主密码事务、所有受保护参与者、Auth / recovery verifier、same-DEK KEK rewrap、双槽、强杀恢复、生物凭据失败与 100k 性能门槛全部通过。
- [ ] M6-05：G-07、N-05、N-06、兼容矩阵、API 24 / 25 Native、API 33 / 34 Synthetic、Web、KDF Profile 与 OS Backup 隔离全部有证据。
- [ ] 所有必测用例实际执行；失败为 0；未解释跳过为 0。
- [ ] 同一最终实现 SHA 的四个主 CI Job 全部成功，API 24 / 25 Native 兼容证据完整。
- [ ] Android、API 24、API 25、API 33、API 34 对应 Artifact 完整、未过期、可读取。
- [ ] Android RSS ≤ 512 MiB；Web RSS ≤ 768 MiB；100k 完整改密 ≤ 120 秒。
- [ ] Schema / KPB1 / 生产隔离 / Synthetic Release 门禁无回归。
- [ ] M6-04 与 M6-05 各自独立报告和机器证据完成。
- [ ] 最终报告与机器证据、原始日志、Artifact、变更清单一致。
- [ ] GPT-6.2 独立终审无未关闭 Blocker 并签核。

全部满足后，唯一允许的总体状态更新为 **`M6 CLOSED`**。

**M6 CLOSED 仍不授权真实用户数据迁移、普通 APK SQLite 激活、APK 发布或分支合并。**

---

## 9. 本计划的执行起点

当前先完成 P0：等待文档提交 Quality Run `46351213313` 结束并核对，再从 M6-04 开始实施。M6-04 独立通过后立即进入 M6-05；不重新打开 M6-00～M6-03。

本计划只组织合同内工作，不改变冻结合同，也不把尚未执行的项目写成 PASS。
