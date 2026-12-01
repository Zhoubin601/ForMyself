# KANATA M6 全阶段最终验收合同 v1

- **合同编号**：`KANATA-M6-FINAL-ACCEPTANCE-2026-11-29`
- **仓库**：`Zhoubin601/ForMyself`
- **冻结分支**：`m6/03-r3-writer-barrier`
- **冻结日期**：2026-11-29
- **合同状态**：`FROZEN`
- **总目标**：完成 Kanata 便携加密备份、可靠导出、隔离恢复、主密码与密钥封装轮换，以及故障恢复和兼容性验收。
- **最终关闭标记**：`M6 CLOSED`

本文件是 M6 唯一范围基线。阶段任务书、实现分支、测试计划与 Agent 指令均不得扩大本合同范围。

---

## 1. 最终交付目标

M6 完成时，系统必须具备：

1. 使用固定格式生成可跨设备验证的加密备份。
2. 在 SQLCipher 活跃 WAL 环境下完成一致性导出。
3. 将备份恢复至隔离世代，完成完整性与业务语义验证。
4. 通过统一 RestoreCoordinator 完成安全世代切换。
5. 在崩溃、强停、并发写入、磁盘异常时确定性恢复 previous 或 target。
6. 支持主密码变更与本机 KEK 封装轮换。
7. 保留既有备份格式兼容性及原有生产存储路径。
8. 提供可独立复现的源码、测试、CI、Artifact 与故障注入证据。

M6 CLOSED 代表合成候选工程体系完成验收，不代表生产数据迁移、普通 APK SQLite 激活或正式发布已经获准。

---

## 2. 阶段状态与验收成果

### M6-00：架构审计与设计冻结

**状态：PASS，保持关闭。**

已接受成果：

- G-01～G-07 设计合同。
- B-01～B-09 风险与处置路径。
- H-01～H-06 审计处置。
- Scheme C 技术路线。
- N-01～N-06 Native 前置验证计划。

不重新设计，不重复实施。最终关账时统一核对状态记录。

### M6-01：便携加密备份 Codec

**状态：已接受，保持关闭。**

已接受成果：

- KPB1 v1 容器、Manifest、Footer 与分块 AEAD。
- `kanata-logical-v1`。
- 固定 53 表目录。
- 固定向量、认证失败、篡改、截断及 EOF 拒绝测试。
- 有界流式读取、异常清理与密钥生命周期处理。
- Synthetic 参考实现与生产路径隔离。

最终关账时统一交付报告状态，不重新开发协议。

### M6-02：SQLCipher 一致性导出

**状态：已接受，保持关闭。**

已接受成果：

- N-01～N-04 Native 前置探针。
- Scheme C Native 逻辑快照与 KPB1 导出。
- 1k、10k、100k 数据规模实验。
- A/C 对照、F02 故障矩阵。
- FIX-02、FIX-03、FIX-04 整改。
- API 24、25、30、34 对应实测记录。

固定决策：

- Scheme C 为正式采用路线。
- Scheme A 保留实验结论，不继续扩展实现。
- 既有性能数据作为基准，不重复开展无必要的容量实验。

### M6-03：隔离恢复与 RestoreCoordinator

**状态：IN PROGRESS。**

本阶段必须作为一个完整交付阶段统一验收、统一报告、统一签核。

必须关闭：

- R01：统一事务状态机。
- R02：Generation 独占与资源所有权。
- R03-01：Native SQLite Admission。
- R03-02：JS Preferences / Settings / Auth / SecureCredentials 持久写入屏障。
- R03-03：Todo / Reminder / Widget / 后台异步写入屏障。
- PREPARED 不可变绑定。
- Native 冷启动自主恢复。
- 真实 Bridge → SQLCipher 完整恢复链。

当前 R03-01 已有远端 Quality Run `46228732856` 的 4/4 证据。R03-02、R03-03 仍为阻断项。详细执行合同见：

`docs/20261129-kanata-sqlite-m6-03-final-writer-barrier-task-v1.md`

只有 M6-03 全部问题通过整体终审后才能关闭。

### M6-04：主密码与密钥轮换

**状态：NOT STARTED。**

必须完成 G-06，范围固定如下：

1. 使用现有 `changeMasterPasswordTransaction` 与 `protectedModules`。
2. 使用与恢复共用的 Native 持久写入屏障。
3. 排空旧 writer，登记 previous / target 双槽。
4. 准备新的 Auth Verifier。
5. 更新 Kanata、Vault 与已注册受保护参与者。
6. SQLite 解封旧 DEK，使用新主密码派生的新本机 KEK 重新封装**同一个 DEK**。
7. 新旧槽独立读回验证。
8. 持久化唯一不可逆决定。
9. DECISION 后只允许沿已确定方向收敛。
10. FINALIZED 后才允许退休旧槽。
11. 生物凭据刷新失败时安全禁用生物入口，保留主密码恢复能力。

必须覆盖错误密码、每个参与者部分失败、每阶段强停、PREPARED 回滚、DECISION 后定向收敛、逆序补偿、rollbackFailed 持续 blocked、重复冷启动幂等及生物凭据失败。

**固定边界：** M6-04 只轮换本机 KEK 封装并保留同一 DEK。完整 DEK 轮换不属于 M6。

性能门槛：100k 合成数据主密码变更不超过 120 秒。

### M6-05：最终故障矩阵与兼容性验收

**状态：NOT STARTED。**

必须完成 G-07、N-05、N-06 最终验收。

**故障矩阵：**

- GATE / PREPARED / DECISION / FINALIZED 各阶段强杀。
- fsync、rename、dirFsync 故障。
- ENOSPC。
- 错误密码。
- 数据损坏、截断、替换、重放。
- 写入回调丢失。
- 多任务、多 owner 并发。
- 取消与 Activity 生命周期竞争。
- 清理失败、回滚失败。
- 重复冷启动。

**兼容矩阵：**

- `formyself-full-backup` v1～v12。
- `formyself-full-backup` v13。
- 旧 `kanata-chat-backup` v1。
- KPB1 v1。
- 未知版本与未知 scope 必须安全拒绝。
- Schema 001～005 不变。

**平台矩阵：**

| 环境 | 验收范围 |
| --- | --- |
| Android API 24 | Native Crypto / SQLCipher / SAF |
| Android API 25 | Native Crypto / SQLCipher / SAF |
| Android API 33 | 完整 Synthetic 恢复 CI |
| Android API 34 | 完整 Synthetic 恢复 CI |
| Web | 完整 Web 回归 |

API 24 / 25 原厂 WebView 52 低于 Capacitor 8 要求，保留已知 Bridge 限制；Native 能力仍须独立实测。完整 Bridge 验收以符合 WebView 支持门槛的环境为准。

**发行参数：**

- 冻结生产候选 KDF Profile `0x0001`。
- 复核 UTF-8 字节语义与固定密码学向量。
- 核对 API 24 / 25 与较新支持版本的延迟、内存、取消行为。
- 使用有限代表性设备校准，不扩大为设备兼容性普查。

**系统隔离：**

- 检查合并 Manifest。
- 检查 Android OS Backup / Extraction 规则。
- 内部 spool、事务控制记录和世代材料不得进入普通系统备份。
- 旧二进制不得接管未知状态。
- Synthetic Release 必须持续被阻断。

---

## 3. 全 M6 通用验收门槛

所有阶段必须满足：

1. 源码与对应任务合同一致。
2. 所有必测用例实际执行。
3. 不删除断言、不跳过失败用例、不以模拟结果冒充实测。
4. 所有远端 CI 结果对应同一个最终代码 Commit SHA。
5. Web、Android、Synthetic API 33、Synthetic API 34 四个 Job 全部成功。
6. Android、API 33、API 34 三类 Artifact 完整、未过期、可追溯。
7. 测试数据为隔离合成数据。
8. 密码、KEK、DEK 与明文业务内容不得进入日志或非授权文件。
9. 未覆盖风险、未执行项与平台限制必须明确披露。

性能红线：

| 指标 | 上限 |
| --- | ---: |
| Android RSS | 512 MiB |
| Web RSS | 768 MiB |
| 完整主密码变更 | 120 秒 |

既有容量实验不重复执行。只有代码改动影响相应性能路径时才补测。

真实硬件物理断电不作为本轮自动化签核必需条件；必须如实披露未覆盖状态。模拟器 SIGKILL、force-stop 与明确 I/O 故障注入仍是硬性要求。

---

## 4. 不可扩充的项目边界

### 数据库与协议

- 不修改 Schema 001～005。
- 不修改 KPB1 v1 字节合同。
- 不修改历史 checksum。
- 不增加业务表。
- 不改变既有业务数据语义。

### 生产环境

- 不读取或迁移真实用户数据库。
- 不修改 `kanataCanonicalStorage='legacy'`。
- 不启用普通 APK SQLite 生产激活。
- 不删除旧 JSON、备份或恢复日志。
- 不执行真实用户数据恢复。

### 产品范围

- 不重构无关 UI。
- 不开发新的 AI 功能。
- 不扩展其他业务模块迁移。
- 不增加新的备份格式版本。
- 不实施完整 DEK 轮换。
- 不进行无关的大规模性能优化。

### 交付范围

- 不发布 APK。
- 不创建 GitHub Release。
- 不合并 main、Kanata 或 M。
- 不提前启动 M7。

---

## 5. 范围变更规则

本合同冻结后：

1. M6-00、M6-01、M6-02 原则上不重开。
2. M6-03、M6-04、M6-05 各自作为一个完整阶段交付。
3. 阶段内部允许按技术顺序安排实现、测试和整改；不拆成多个独立用户验收阶段。
4. 只有直接违反本合同安全不变量、导致数据丢失或恢复方向不确定的问题，才允许作为阻断项整改。
5. 新功能、性能优化、架构偏好和非阻断改进统一登记到 M7。
6. 真正改变 Schema、协议、生产数据路径或安全模型的事项必须另行取得用户批准。
7. 不得通过新增任务书、Agent 提示词或临时验收项绕过本合同。

---

## 6. 最终 M6 CLOSED 条件

以下条件必须全部满足：

- M6-00：PASS。
- M6-01：PASS。
- M6-02：PASS。
- M6-03：PASS。
- M6-04：PASS。
- M6-05：PASS。
- 所有冻结风险与硬门禁均有对应证据。
- 同 SHA 远端 CI 4/4 成功。
- 交付报告、机器证据、原始日志与 Artifact 完整。
- 独立终审不存在未关闭 Blocker。

最终交付唯一报告：

`KANATA M6 FINAL ACCEPTANCE REPORT`

由 GPT-6.2 进行最终独立审计并签核。只有签核后，才允许标记 `M6 CLOSED`。

**M6 CLOSED 不授权生产数据迁移、普通 APK SQLite 激活或正式发布。**
