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

## 普通首装验收用例（待实现，隔离专项不可替代）

在实际普通 Android 安装入口上使用全新的受控测试数据；旧安装和中断用例分别重新准备测试环境，不通过清理把失败现场变回空库。

| 初始条件或中断点 | 必须观察到的结果 |
| --- | --- |
| 发行策略不允许、包身份错误，或用户已退到后台 | 不登记凭据，不发布 HEAD，不打开新旧写入通道作为回退。 |
| 有实际旧数据，或旧存储盘点结果无法确认 | 拒绝 fresh-only，不建立新权威；原有数据、账号与配置保持不变。已有数据另走迁移验收。 |
| 旧凭据写者或 SQLite worker 已入队但未退出 | 先关两侧准入，在最终发布锁之外等待并排空；无法确认已排空就不发布 HEAD。排空后重新核对锁、盘点和原生 Auth，早先快照不作证据。 |
| 安装事务已进入持久化在途状态，HEAD 尚未发布时强停 | 重开不回退到旧设置写路径，不自动当成空库；只允许按经过认证的事务记录继续或停在待处理状态。 |
| HEAD 已发布，原进程尚未交回成功时强停 | 冷启动使用同一安装与 generation；原生凭据验证后实际重开数据库，读回同一份测试记录，不再首装，不重复建立第二个 owner。 |
| 首装和冷重开通过，正常会话再进入后台 | 原会话租约不再用于授权；再次进入前台需重新核对会话、Auth、HEAD 与 worker 后才恢复写入。 |

本表只验普通首装和重开。正式活跃库恢复、改密中断恢复和代表性 ARM 设备校准仍各自需要独立证据。

`KanataSqlitePlugin.requireOrdinaryFreshPreferences` 是普通首装待接入的严格偏好文件检查：拒绝已有账号、密码库及聊天遗留键，也拒绝中断提交标记。它不授予首装权限，不代替两侧写入排空、稳定锁和完整磁盘盘点；现有 QA/旧版调用口径不变。

## 2026-12-20：下一阶段实现边界

[普通包冷进程拒绝用例](https://github.com/Zhoubin601/ForMyself/actions/runs/50617946858/job/156188866412) 已在一次性 API 34 模拟器分别跑完准备与冷重开，两次为不同进程。确认在只有稳定锁和首装在途记录、没有 HEAD 时，冷进程仍拒绝旧写入并保留记录。这只关闭上表的拒绝路径缺口，不验证恢复在途安装。

下一阶段应先做**隔离的正向交接验收**，不增加普通版可调用入口：

1. **区分身份和磁盘前置条件。** `observeOrdinaryFreshInputsLocked` 只检查输入、锁和已排空的双写者。它返回真不是发行授权；未获授权的正常包仍不能创建在途记录。隔离正向测试使用自己的安装、目录和数据。
2. **先证明同一个库能在新进程打开。** 隔离首装中的 `KanataP7FirstGenerationPublisher` 与 `KanataP7NativeFreshEnrollmentRehearsal` 可提供对照证据，但不能直接注册到普通包。必须分别验证发布前中断保持拒绝、发布后确认丢失不建第二个库、重开读回原测试记录。
3. **接真实的写入租约，再做普通版资格验收。** `KanataP7ConnectionOwnerPin` 核对的是实际打开的库和租约，不替调用者签发租约。正向报告须通过同一个 worker 验证写入、退后台使旧租约失效、返回前台重新验证后写入，以及独立冷重开读回。不能把隔离读回的布尔值复用成普通会话。
4. **普通首装与数据迁移分开收口。** 先在一次性普通安装上完成验收；旧数据迁移、活动库恢复和改密各提交独立证据。没有经核定的发行授权，正式入口与 `0x0001` 继续关闭。

本节是实施与验收顺序，不是新增功能通过证明。

## 2026-12-21：隔离首装流程的两种冷重开证据

[隔离 App UI 专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50655377003/job/156306003810)（`58d40d9`）先从正常界面初始化，再在准备数据之前结束进程。新进程识别出原有的空库并走已就绪路由，没有再次初始化。之后，测试工具仅准备世界和会话，正常聊天界面实际写入一条消息，另起进程独立读回一次。该流程使用隔离包的 UI、路由和权限，**不同于** [分离目录中的原生凭据首装与同库只读验证](https://github.com/Zhoubin601/ForMyself/actions/runs/50626879331/job/156216690813)。不能把两条路径拼成一份普通包原生写入证据。

普通包接入时，要在一条连续路径上核对这几个交接点：已认证的普通安装及 HEAD、原生 Auth 记录、SQLite worker 实际已打开的 generation、当前前台与写入租约。已有的 JS `createKanataP7NativeChatSession` 只消费原生回执，不能成为签发方；原生 `KanataP7ConnectionOwnerPin` 也只绑定并核对已存在的实际连接。验收仍要覆盖一次真实写入、独立进程读回，外加退后台后旧租约拒绝和重新验证后的新租约；普通包放行仍待独立授权。

## 2026-12-21：同一提交的云端闭环

隔离测试提交 `e3e0678` 的 [Android API 34 云端专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50793392088) 完成 15/15。新增三个独立用例均有实际仪器测试通过：

- [首次建库、独立冷重开](https://github.com/Zhoubin601/ForMyself/actions/runs/50793392088/job/156749036075)：同一已发布 generation 和 HEAD 在新进程读回，且独立的缺失 Auth 用例保持拒绝。
- [凭据更新后重开](https://github.com/Zhoubin601/ForMyself/actions/runs/50793392088/job/156749035281)：隔离更新凭据后用已登记密码读回原库；对未完成发布的候选不放行。
- [首次改密保留未创建的密码库](https://github.com/Zhoubin601/ForMyself/actions/runs/50793392088/job/156749035864)：改密后原本不存在的密码库仍保持未创建。工作流中该项名称为 `first-run-empty-reopen`，实际运行的是 `nativeFirstRunRotationPreservesAbsentVaultThroughPromotion`；它不证明普通首装后的聊天写入。

同一回合的 [改密回退](https://github.com/Zhoubin601/ForMyself/actions/runs/50793392088/job/156752584415) 也通过。曾失败的测试把 30 秒恢复凭证跨独立用例复用；改为各用例独立申请后，本轮正向与拒绝断言通过，产品时限未改。

这些是隔离包证据。普通 App 仍须在一条连续路径上验证原生 Auth、当前库与同一写入连接，执行一次真实写入并由独立冷进程读回；还须验证后台旧租约失效。N‑03 真机导入未取得最终读回，模拟器结果不替代该证据。

## 2026-12-21：原生聊天接入的下一段

[隔离 App 复验](https://github.com/Zhoubin601/ForMyself/actions/runs/50831734848/job/156880419381) 已验证：原消息写入后重建 Activity，新会话读回原文；系统选档取消使旧授权失效，重新验证后可从普通聊天界面再写一条，同一隔离库最终为两条。这里的「普通聊天界面」仍属于隔离安装，使用现有测试路由，不是正式 App 改用原生 Auth 的证据。

源码中目前有三段，尚不能串成正式路径：

| 已有实现 | 尚缺的连接 |
| --- | --- |
| `kanataP7SqliteChatStore.js` 的 `loadSession` 使用隔离候选与现有密码入口，实际查询由消息仓库执行 | 普通包不复用这个入口，不让页面代交密码或数据库密钥。 |
| `KanataSqlitePlugin` 的 `withP7CredentialWorkerLease` 在已验证的隔离连接上提供短时只读凭据观察 | 该观察不是聊天权限，也不能持锁执行聊天写入。聊天操作需自己的原生租约，并在同一连接上验证会话和范围。 |
| `KanataP7NativeChatCommand` 与 `kanataP7NativeChatSession.js` 定义了未注册的有限命令与回执 | 当前没有把普通原生 Auth、活动 generation 与实际 SQLite 操作连在同一宿主。浏览器传入的 ID 不是授权。 |

下一步先实现未注册的、隔离验证用的原生最近消息读路径，再接写入。读路径应复用消息仓库和调用视图各自的语义。`recentTranscript` 固定双范围，用 `(created_at,id)` 倒序并提供限量预览；它与过滤删除行的历史搜索、过滤归档及生命周期授权的角色上下文是不同查询，不能互换。面向聊天界面的原生结果必须保留适用的删除和可见性处理，不把原始正文直接交给页面。验收要在同一真实连接上确认不同世界下的相同会话 ID 不串库、后台旧会话被拒绝，以及新会话重验证后独立读回。写入要保留既有消息事务、副作用和数据一致性，不把测试种子或独立裸 SQL 插入计作普通写入。暂停、超时或回执丢失不能触发自动重发。

[同次迭代的转新库复验](https://github.com/Zhoubin601/ForMyself/actions/runs/50831734876/job/156880423959) 最终读回已通过；上一轮在冷重启阶段的进程退出未复现，根因未确认。不要因此把正式恢复、正式改密或真机 N‑03 标为通过。

云端主机使用原有 `recentTranscript` 查询在临时 SQLite 上验证了双范围和同时间排序。还确认了一个接入缺口：SQLite 的 `substr(...,1,4096)` 按 Unicode 字符截断，而聊天桥按 UTF-16 单元限长。同一条含补充平面字符的合法预览可以为 4096 个字符、8192 个 UTF-16 单元，直接转交会被拒绝。原生回复投影须遵守单字段与总预算，按完整字符边界处理并明确截断语义；不放宽接收限制，不更改存储。此验证只使用合成临时 SQLite 与未注册的接收端，不是 Android 原生会话证据。

## 2026-12-22：同一隔离连接的类型化读回

提交 `4539072` 的 [Android API 34 原生复验](https://github.com/Zhoubin601/ForMyself/actions/runs/50855955523/job/156964829480) 通过三个仪器测试。在选档取消、重新验证并从聊天界面提交第二条消息后，当前 SQLite worker 使用固定查询读回两条预期原文，最新一条在前；对另一个世界查询同一会话 ID 返回空。独立只读连接的消息计数也为二。这里只证明隔离 worker 的原生读路径，写入仍走现有隔离入口。

此后的 CI 将同时要求服务于该证据的两条标记：前台读回通过，以及同一宿主退到后台时拒绝预览。普通原生 Auth 到 SQLite 写连接仍须独立接入和验证；N‑03 真机导入没有最终读回。

[后台拒绝与再次读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50861597200/job/156984597409) 均已经过仪器测试。同一提交的[转新库冷重启](https://github.com/Zhoubin601/ForMyself/actions/runs/50861597193/job/156984598167) 在密码库阶段标记后、最终读回前退出。Android 精确匹配该次进程的退出记录为 `DEPENDENCY_DIED`；尚无证据指认具体依赖，也不能据此解释真机 N‑03。诊断只增补系统明确报告的已知依赖类别，不公开原始退出记录，不重跑失败用例以替换结论，也不改变验收判断。

[隔离冷进程读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50878395093/job/157043262010) 已通过。确认旧进程退出，新进程启动于同一已发布库，拒绝未核验 Auth 的查询；独立核验后，从同一 generation 读回两条已写消息，HEAD 不变。旧入口仍是隔离版，未验证普通包的原生登录或写入能力。

正式发送不能用裸 SQL 的单条 INSERT 替代。现有 SQLite 聊天通过 `createKanataTurnRepository.save` 在同一事务内核对会话版本、写入用户消息、验证该消息仍是最新的有效来源，并同步取消或安排待处理回复。接原生写入时须保留这些规则和双范围，单独验证事务失败时不留下半条消息或错误的待处理回复。Android COMMIT 的回执丢失不能当作确认回滚；应先读回核对，再决定是否重发。

隔离发送界面可手动核对当前会话。只有回读到本次尝试生成的精确消息 ID 才确认已保存；相同正文、查询失败或有限页面未命中都不能证明回滚。核对只读，不自动重发；如果用户已编辑另一份草稿，确认后保留该草稿。

### 云端冷启动故障拆分

提交 `f42b605` 的[转新库冷启动](https://github.com/Zhoubin601/ForMyself/actions/runs/50895282537/job/157101568855)在启动阶段退出；Android 为本次 PID 记录了 Google Play 服务内容提供程序依赖死亡。该证据能确认本次退出原因类别，不能解释服务为何退出，也不能推出之前的真机 N‑03 是同一原因。同提交的[另一条回退后写入用例](https://github.com/Zhoubin601/ForMyself/actions/runs/50895282535/job/157101568168)是进程存活但界面报聊天读取失败，另行保留，不判为同一故障。

新建的 AOSP 对照在同 API 34、x86_64、同提交上运行原转新库用例；核对系统不含 Google Play 服务且使用 AOSP WebView。它不覆盖原 Google APIs 失败记录、不替代真实设备，也不能单凭通过证明 Google Play 服务是所有冷启动问题的根因。

提交 `26d7b3b` 的[无 Play 服务转新库对照](https://github.com/Zhoubin601/ForMyself/actions/runs/50900972214/job/157121050191)与[有 Play 服务基线](https://github.com/Zhoubin601/ForMyself/actions/runs/50900971507/job/157121046695)均抵达 `TARGET_ORDINARY_READBACK_VERIFIED`。随后 `3e6d67d` 的[冷启动防写门](https://github.com/Zhoubin601/ForMyself/actions/runs/50906742551/job/157140762829)又在进入测试后、返回宿主前被系统终止，匹配到另一笔 Google Play 服务内容提供程序依赖死亡。这次加入同 API 的防写门对照，测试动作和断言不变。另一起活进程聊天读取失败未归因；该判定与真机 N‑03 无关。

提交 `260ef87` 的[无 Play 服务防写门对照](https://github.com/Zhoubin601/ForMyself/actions/runs/50912282837/job/157159729698)和[常规镜像基线](https://github.com/Zhoubin601/ForMyself/actions/runs/50912282826/job/157159729101)均验证了冷启动防写条件及最终读回，没有撤销此前的进程退出记录。同提交的[汇总重认证](https://github.com/Zhoubin601/ForMyself/actions/runs/50912282850/job/157159729855)失败时进程仍可响应，SQLite 路由报告 READY，但新进程打开聊天收到 `KANATA_SQLITE_BRIDGE_FAILED`；[独立重认证](https://github.com/Zhoubin601/ForMyself/actions/runs/50912282845/job/157159728293)同提交通过，因此保持为间歇故障。调用阶段仅记录固定标签，并保留桥原本就会返回的两个已审查拒绝码。没有证据把这两种拒绝或 Play 服务认作本次聊天失败的原因。

提交 `bcf887e` 的[全新安装后仅有分类的密码库用例](https://github.com/Zhoubin601/ForMyself/actions/runs/50917804368/job/157178572663)在开始准备首库时被拒。报告 ZIP 中该次顺序为 `BEGIN_ELIGIBLE` → `COMMIT_ENTERED` → `COMMIT_PRE_STAGE_CHECK` → `PREFS_BACKUP_PRESENT`，在建库前停止；不是改密本身失败，也不是旧库冷重连故障。整改沿用首次安装已有的短暂只读等待，在持有首库写入锁且同一申请仍有效时重新检查完整清单。持久存在的备份、旧库、未完事务、异常路径与过期申请一律拒绝，最终发布护栏保持原样。是否可完整跑通以新提交的 Android 复验为准。
