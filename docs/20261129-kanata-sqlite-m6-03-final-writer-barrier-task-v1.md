# Kanata M6-03 最终持久写入屏障整改任务书 v1

- **任务编号**：`KANATA-M6-03-WRITER-BARRIER-FINAL-2026-11-29`
- **仓库 / 分支**：`Zhoubin601/ForMyself` / `m6/03-r3-writer-barrier`
- **任务基线 SHA**：`0b2b1cf86c663316548770227334abb6c2efd00b`
- **父合同**：`docs/20261126-kanata-sqlite-m6-03-restore-coordinator-task-v1.md`、`docs/20261127-kanata-sqlite-m6-03-remediation-task-v1.md`、M6-00 G-04
- **阶段目标**：关闭 M6-03 中剩余的 R03-02（JS 持久写入）与 R03-03（Todo/Widget 后台写入）两个阻断项；与已完成的 R03-01 合并进行 M6-03 整体终审。
- **状态**：`IN_PROGRESS`；本任务书不授予 M6-03 CLOSED 权限。

---

## 1. 基线审计事实

### 1.1 R03-01 已有远端验证

Commit `0b2b1cf86c663316548770227334abb6c2efd00b` 的 Quality Run `46228732856` 已完成：

| Job | 结果 |
| --- | --- |
| Android | PASS |
| Web | PASS |
| Synthetic Android API 33 | PASS |
| Synthetic Android API 34 | PASS |

API 33、API 34 两个 Synthetic Android Job 均执行 68 项仪器测试，日志显示 0 failed、0 skipped。三个 Artifact 均已生成且未过期。该证据只证明当前 Commit 的现有套件通过，不代表 R03-02 / R03-03 已实现或通过。

### 1.2 R03-02 当前源码缺口

当前关键文件：

- `src/platform/storage/preferences.js`
- `src/platform/security/secureCredentials.js`
- `src/stores/settings.js`
- `src/stores/auth.js`
- `src/platform/storage/storePersistence.js`
- `src/composables/settings/useBackupSettings.js`

已确认事实：

1. `preferences.js` 通过 `mutationChain` 串行化 `set/remove`，但没有与 Native 持久事务控制锁建立同锁写入关系。
2. `settings.js` 另有防抖写入队列、API Key 写入队列及延迟 flush。
3. `settings.js` 的 `flushPreferenceWrite` / `flushApiKeyWrite` 在 `restoreState.blocked` 时直接返回；RestoreCoordinator 在进入 prepare 前会先设置 blocked。因此恢复前排空必须提供受限 drain 路径，不能直接复用当前默认 flush 行为。
4. `secureCredentials.js` 的 `storeApiKey` 与 `storeMasterPassword` 直接调用 NativeBiometric 写入；API Key 写入后有读回验证。
5. `auth.js` 的 verifier 写入、读回、失败补偿，以及生物凭据与 binding 的组合写入，必须作为完整在途操作计入 drain。
6. `storePersistence.js` 的各业务 Store 有独立 pending / chain；仅等待 Preferences 的 mutationChain 不足以代表应用层写入已排空。
7. `useBackupSettings.js` 同时持有 settings、todo、chat、vault 及其他普通数据 Store，可在进入 Native GATE 前统一调用其 flush 接口。

### 1.3 R03-03 当前源码缺口

当前关键文件：

- `android/app/src/main/java/com/yubin/formyself/TodoRepository.java`
- `android/app/src/main/java/com/yubin/formyself/TodoReminderReceiver.java`
- `android/app/src/main/java/com/yubin/formyself/TodoWidgetProvider.java`
- `android/app/src/main/java/com/yubin/formyself/TodoWidgetAnimation.java`
- `android/app/src/main/java/com/yubin/formyself/TodoWidgetSpacing.java`
- `android/app/src/main/java/com/yubin/formyself/TodoWidgetService.java`
- `android/app/src/main/java/com/yubin/formyself/TodoPlugin.java`

已确认事实：

1. `TodoRepository.compareAndSet`、`toggleCompleted`、`setCompleted` 已使用 `KanataDurableTxControl.executeOrdinaryWriteUnderFence`；保留其现有数据语义与 revision 规则。
2. `TodoReminderReceiver.onReceive` 仅在后台线程入口执行一次 `assertOrdinaryWriteAllowed`，后续的通知处理、`reschedule` 与 SharedPreferences 写入仍跨越该检查的生命周期。
3. `TodoReminderReceiver.reschedule` 会写入 `TodoReminders/ids`，并操作 AlarmManager / NotificationManager。
4. `TodoWidgetProvider.refresh` 会写入 `TodoWidgetDisplay` 初始化状态。
5. `TodoWidgetAnimation.startBatch/tick/forget` 会写入 Widget ratio / 状态键。
6. `TodoWidgetSpacing.forWidget/forget` 会写入尺寸基线与版本键；`TodoWidgetService.onDataSetChanged` 也会调用 `forWidget`，因此只保护 Provider 主入口不够。
7. Widget 点击完成业务数据的路径已经经由 `TodoRepository.toggleCompleted`；不得重复实现一套 Todo 写入协议。

---

## 2. 冻结实施范围

### R03-02：JS 持久写入屏障

必须覆盖：

- 所有经 `preferenceStorage.set/remove` 发起的写入。
- Settings 的 debounce / pending Preference 队列。
- API Key 写入与读回验证。
- Master Password 凭据写入。
- Auth Verifier、旧凭据迁移及失败补偿。
- `restoreBackupSnapshot` 等已有批量设置写入。
- `storePersistence` 与各 Store 的已接受 pending 写入。
- 进入 Native GATE 前的统一 flush 与 in-flight drain。

强制语义：

1. 建立单一 JS Writer Admission Coordinator，状态至少包括 OPEN、CLOSING、CLOSED。
2. 每个普通写入和应用级批量写入都必须登记 in-flight；异常、拒绝、取消路径必须在 finally 中释放。
3. 进入恢复 prepare 后，先阻止新的普通 UI 写入，再 flush 已接受的 Store pending 队列，最后等待全部 JS in-flight 写入归零。
4. 不得用固定延时、只检查队列长度或只等待 Preferences mutationChain 代替完整 drain。
5. Native 持久写入许可必须在同一 Native control.lock 持有期内完成状态核验与实际写入；仅在 JS 层加锁不合格。
6. Preferences 的 Native 写入必须等到真实持久提交完成后才向 JS resolve；若底层 `apply()` 不能提供所需提交确认，必须采用 commit-backed Native adapter。
7. SecureCredentials 的 Native 写入租约必须覆盖真实凭据写入及其读回验证，并在成功、失败、取消时可靠释放。
8. 写入许可绑定 Native 产生的 owner、scope、active generation 与 epoch；调用方不得自行伪造恢复权限。
9. GATE 持久化后，新普通 JS 写入必须拒绝；DECISION / FINALIZED 前不得提前重开。
10. 只有 Native 权威状态证明 FINALIZED、active generation 路由有效且无待处理恢复状态后，才允许重新 OPEN。
11. 若 Native GATE 建立前失败，只能在 Native 权威读回证明原状态仍为 READY / FINALIZED 后重开；状态不明或已持久化 GATE 时必须保持 CLOSED。
12. 恢复专用写入必须走已有 Native recovery capability，不得通过普通写入 API、JS recovering 标记或绕过 Writer Coordinator 获得权限。

### R03-03：Todo / Widget / Reminder 后台写入屏障

必须覆盖：

- TodoRepository 的普通 CAS 与 Widget 完成状态写入。
- TodoReminderReceiver 的完整异步接收生命周期。
- reschedule 的 SharedPreferences、AlarmManager 与通知派生操作。
- TodoWidgetProvider 的异步 refresh 与初始化状态。
- TodoWidgetAnimation 的 ratio / forget 持久化。
- TodoWidgetSpacing 的尺寸基线 / forget 持久化。
- TodoWidgetService 异步加载路径触发的尺寸持久化。

强制语义：

1. 删除“入口 assert 一次就视为整个后台操作受保护”的做法。
2. 每个实际持久写入必须在 Native control.lock 内完成 fence 核验与写入。
3. 需要保护完整异步批次时，使用统一 writer lease / drain 机制；不得只保护启动线程而放任后续 Runnable、Handler 或 Worker。
4. `reschedule` 与其调用方不得产生嵌套 control.lock；必要时拆分 locked / unlocked 内部实现，明确锁所有权。
5. SharedPreferences 写入必须检查提交结果；不得在提交失败时继续报告该写入成功。
6. Widget 的派生状态可以在恢复后重建；在 GATE 期间禁止普通派生写入污染被恢复状态。
7. 后台工作遇到 fence 拒绝时应安全退出或记录稳定错误，不得静默回退到无锁写入。
8. 冷启动时即使 JS 尚未运行，Receiver / Widget 的普通写入也必须尊重 Native 持久 fence。
9. 保留 Todo 现有 revision / CAS / stale-widget 语义。

---

## 3. 恢复协调顺序

统一顺序固定为：

1. RestoreCoordinator 将恢复状态置为 blocked。
2. 调用应用层 drain hook，flush Settings、Todo、Chat、Vault 与其他已加载 Store 的 pending 写入。
3. 关闭 JS Writer Admission，等待所有已登记的 JS 写入与批次归零。
4. Native 建立持久 GATE。
5. Native SQLite Admission 关闭新接入、排空操作、关闭连接与事务。
6. Capture previous、PREPARED、DECISION、apply、验证、FINALIZED。
7. Native 复核权威 head 与 active generation 路由。
8. JS Writer Admission 仅在 Native FINALIZED 验证成功后重开。
9. 派生提醒 / Widget / 通知同步在 FINALIZED 后执行；失败保留独立 syncError 并允许重试，不得重导入业务数据。

任何一步状态不明：保持 blocked / CLOSED，保留事务材料。

---

## 4. 必须新增的测试证据

### 4.1 JS 单元与集成测试

至少覆盖：

- OPEN 状态写入成功并登记 in-flight。
- close 开始后拒绝新的普通写入。
- close 等待已接受的异步凭据写入完成。
- close 等待 Settings debounce 队列被 flush。
- close 等待 Store pending / chain 被 flush。
- 批量写入执行期间开始 close，必须等整个批次结束。
- Native 写入失败、读回失败、取消时 lease 均释放。
- flush 失败时不得建立 GATE。
- GATE 已建立后，普通写入持续拒绝。
- pre-GATE 失败只有经 Native READY 读回后才允许重开。
- FINALIZED + 路由验证通过后才允许重开。
- DECISION / 持久化结果未知 / 恢复失败时保持 CLOSED。

### 4.2 Android 仪器测试

至少覆盖：

- 普通 Native writer 与 GATE 建立的确定性竞争：已获 lease 的写入先完成，GATE 随后持久化。
- GATE 持久化后 TodoRepository 普通写拒绝且 revision / 数据不变。
- Receiver 的 reschedule 在途时启动 GATE，必须排空或被安全拒绝。
- Widget Provider、Animation、Spacing 的异步写入与 GATE 竞争。
- TodoWidgetService 异步路径不能绕过 fence。
- 后台写入失败时没有无锁 fallback。
- 冷启动读到 GATE / PREPARED / DECISION 时 Receiver / Widget 普通写入拒绝。
- 重复释放 writer lease 幂等。
- drain 超时保持 Fail-Closed。
- 原有 TodoNativeTest、Widget Harness、M6-03 R2 / R3-01 回归继续通过。

### 4.3 真实 WebView 集成

至少完成一条真实 MainActivity WebView 路径：

- 挂起一个真实 Settings Preference / API Key 写入。
- 开始便携恢复。
- 证明 Native GATE 不会越过尚未完成的已接受写入。
- GATE 后触发新的普通 JS / Todo / Widget 写入，全部拒绝。
- FINALIZED 后验证正常写入恢复。
- 在 DECISION 阶段强杀并冷启动，证明 JS 与后台普通写入仍被 Native fence 阻断。

### 4.4 CI

- `npm run check` 全绿。
- 普通 Android Debug 构建 / 单测全绿。
- Android API 33 Synthetic 全量仪器测试全绿。
- Android API 34 Synthetic 全量仪器测试全绿。
- Web Job 全绿。
- 所有 Job 必须对应同一个最终代码 Commit SHA。
- 归档 Android、API 33、API 34 三类 Artifact，保留原始日志与测试 XML。
- 失败用例、跳过用例均必须为 0；确有平台无法执行项必须明确披露，不得改写成 PASS。

---

## 5. 明确不做的事项

- 不修改 Schema 001～005。
- 不修改 KPB1 v1 字节合同、密码学向量或 M6-01。
- 不重做 M6-02 容量基准或 Scheme A/C 评估。
- 不重构已接受的 R01 事务状态机。
- 不重构已接受的 R02 Generation 所有权体系。
- 不重写 TodoRepository 业务模型或 revision 协议。
- 不重构 ForMyselfWidgetProvider / ScheduleWidgetProvider 等非本次已冻结参与者。
- 不增加新的业务模块、UI、备份格式、数据库表或产品功能。
- 不启用普通 APK SQLite 生产激活；继续保持 `KANATA_M2_SYNTHETIC=false`、`kanataCanonicalStorage='legacy'`。
- 不发布 APK、不合并 main / Kanata / M、不启动 M6-04。
- 任何非阻断优化登记 M7。

---

## 6. M6-03 阶段关闭条件

必须同时满足：

- R03-01：代码审计与同 SHA 远端证据通过。
- R03-02：JS 持久写入屏障全部测试通过。
- R03-03：后台 / Widget 写入屏障全部测试通过。
- R01、R02 原有验收结果保持有效。
- 原始 F03-01～F03-10 无未关闭 Blocker。
- M6-03 全量回归 CI 4/4 PASS，Artifact 完整。
- 最终报告逐项列出实际执行、未执行与限制。
- GPT-6.2 独立终审签核后，才允许标记 M6-03 CLOSED。

**本任务只完成 M6-03 的既定缺口，不得扩展 M6 总范围。**
