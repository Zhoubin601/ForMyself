# 普通 Android 安装的 P7 原生纳管合同（未放行）

当前普通安装包没有 P7 首装注册，也没有普通 Auth 到 SQLite 所有者的可签发证明。本页区分「有顺序的后续实现」和「已验证行为」；没有开放正式备份参数或活动库切换。

## 现有证据

- `MainActivity` 只在准确的隔离包身份下注册 `KanataP7FirstInstallPlugin`。该插件还会从 JS 收入 KEK；普通包的原生注册不能直接复用它。
- `KanataSqliteActivationPolicy.isSqliteBridgeDispatchActivated` 仅批准 M2/M6 或 P7 QA。普通 `getSettingsStorageRoute` 的 `LEGACY` 是尚未发现 SQLite 权威的路由，不是已批准迁移，更不是已绑定账号的 SQLite 证明。
- P7 QA 已实测原位首装：保留真实 `control.lock` inode，在已认证安装记录落盘后、发布 HEAD 前放置已验证的 generation；该窗口故障后保持拒绝。普通旧包也可能有只含 `control.lock` 的目录，不能为复用测试代码而移除或绕开它。
- 隔离原生后继凭据已在 [Android API 34 CI](https://github.com/Zhoubin601/ForMyself/actions/runs/50341478981/job/155294921664) 通过重开验证：凭据框架与认证 HEAD/记录配对，使用同一隔离 generation 实际打开 SQLCipher，检查加密页与 SQLite 结构，并在返回前重新核对锁、代次和会话。该调用交回布尔结果，关闭数据库；**不产生可用于普通 Auth 或 Settings 的连接租约**。
- `KanataP7PersistedAuthProbe` 可在同包同凭据加密存储中核对独立验证观察；`KanataSqlitePlugin` 上的 P7 主机所有者仍只属于 QA。普通包的主密码槽是本 App 的单一验证记录，不存在可直接拿来信任的 JS 用户 ID。
- 独立的正式 KPB1 `0x0001` 参数审核不因普通首装成功而放行。

## 先实施普通 fresh-only，再单独做有数据迁移

1. 从受核准的普通 `MainActivity` 实例创建原生设置操作，确认安装版本、包身份、前台会话与本次原生用户动作。只有独立发行批准策略可启用；缺失、未知或 QA 一律拒绝。不得给 JS 密码、路径或可复用令牌。
2. 建立同一个稳定的本机纳管锁和**明确的持久化在途状态**，固定真实 `control.lock` inode；在现有目录里发布时保留 inode，不移动或删除整个目录。重新取锁确认没有历史 SQLite、暂存冲突、恢复/改密记录、证据不全的偏好文件。检查失败保持旧配置；发现旧 JSON 数据则交给独立的迁移流程，不把它当成 fresh，也不静默忽略旧数据。
3. 使用批准的普通包 schema/catalog 构建私有的新 SQLCipher generation，由原生凭据登记得到 KEK；读回 schema、加密封套、数据库和目录。只有真实报告、安装身份和精确 Auth 验证记录均通过时，才可分配同一认证安装序号的 owner 记录。记录需绑定 package/installation ID、当前 generation/head 版本、凭据存储域和 Auth 槽版本；不从浏览器 owner 参数或未验证偏好推导。
4. 在同一持久事务下保护 Auth 及 SQLite 两侧写者，写入并同步已认证的 generation、安装与 Auth 绑定记录，最后发布 HEAD，并验证独立重开匹配。中断后只允许按认证记录恢复；未决状态必须拒绝旧设置写，而不能重新猜测是否 fresh。改密时把新 Auth 版本、加密封套和同一持久决定一起推进，禁止跨 epoch 混用。
5. 真实 SQLite worker 只能在匹配安装、签名/认证 HEAD、当前打开的 generation、连接/写准入租约及独立原生 Auth 验证时提供本次设置操作的 owner。再接正式原生选档、暂存和后续提交，不借用 QA 或 M6 的许可；首装不等于给正式恢复/改密授权。

本轮可执行的普通包改动仅是安全拒绝：控制根尚未发布时，如果私有 no_backup 已有保留的 P7 发布锁或暂存项，设置路由也不再判为 LEGACY。不接手、读取内容、清理或恢复这些材料。该拒绝不是进程间写入屏障，也不替代后续事务设计。
