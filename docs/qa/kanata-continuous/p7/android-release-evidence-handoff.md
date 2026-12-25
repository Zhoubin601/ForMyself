# P7 Android 验收交接：正式入口尚未签核

证据基线：`f9c7c861f1ba983a171314fff787897d9bcc4a88`（Kanata，2026-12-17）。**结论：NO-GO。** 下列结果是 Android API 34 的隔离验收证据，不是普通安装包验收；不覆盖 Web，也不改变已经独立归档的 M7 结论。

## 已验证

| 场景 | 通过的证据 | 不证明 |
| --- | --- | --- |
| Android 设置页选档与暂存 | [原生复验专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50022308648)：真实系统选档、选档后的再次原生认证、隔离 SQLCipher 暂存与读回；当前库不变 | 普通安装包可以导入，或可以替换当前库 |
| 恢复选择与强停重启 | [隔离恢复回归](https://github.com/Zhoubin601/ForMyself/actions/runs/50022308633)：在隔离根下持久化决定，强停后新进程按既定方向恢复；新库和原库分别完成读回 | 正式设置发起切库、真实设备断电、正式安装接入 |
| 改密方向与冷读回 | [使用新密码](https://github.com/Zhoubin601/ForMyself/actions/runs/50022308506)、[保留旧密码](https://github.com/Zhoubin601/ForMyself/actions/runs/50022308608)、[冷启动写入屏障](https://github.com/Zhoubin601/ForMyself/actions/runs/50022308444)：验收包专项命中正常写入、另一个进程读回 | 普通设置入口、全部登录与生物识别状态、偶发开库问题已根治 |

更新：固定 `1772682ea656d522ce62872e543605310b4a876b` 的[原生复验](https://github.com/Zhoubin601/ForMyself/actions/runs/50037589060/job/154251121724) 已核对同一系统选档绑定到暂存，且不会提交到活动库。固定 `9bc667d5f003556808702bd967815c31ff7626bb` 的[独立选档恢复](https://github.com/Zhoubin601/ForMyself/actions/runs/50035058596/job/154242404470) 已证明隔离暂存复核只能消费一次。这两条均不授权普通安装包切库。

## 正式安装包放行需要的最小证据

1. **恢复到活动库。** 用代表性 Android 设备和普通安装包的正式设置入口，创建有效的 KPB1 备份，验证系统创建与打开、原生授权、暂存读回，再通过同一账户与当前库绑定的确认入口切库。用互不相同的原库与备份标记检查切库前后数据；加入预提交取消/强停及提交后强停，独立冷启动检查适当回退或继续、最终活动库数据及普通写入。未验到当前库切换或新进程读回，不计通过。已有 `SettingsView.vue` 的测试入口不具备提交权；旧安装/旧测试协调器不提供 P7 授权。
2. **正式设置改密。** 从普通设置的正式原生入口改密，分别在决定前与决定后强停。选定方向必须同时覆盖账号验证、密码库和 SQLite；错误密码或取消不得推进事务。只有三者一致、独立冷启动和普通写入读回成功，才算恢复写入；隔离测试里直接调用恢复步骤不算正式入口通过。
3. **代表性 Android ARM 设备与 KPB1 参数。** 保留当前对正式 `0x0001` 的拒绝，按 [ARM 真机取证操作单](./android-arm-calibration-runbook.md) 收集适用的 N-01/N-03 证据，按冻结合同审核代表设备与参数。报告固定构建 SHA/APK 标识、设备与 ABI、证据版本及每项结果。不得用模拟器、合成 `0xff01` 参数或未审核候选值替代。

每条单独标注“未运行 / 通过 / 不通过”，附固定构建与原始证据。只有全部正式验收通过才可把结论改为 PASS；CI 变绿不自动改变结论。未正式放行之前，不写真实用户库、不启用生产权限、不更改门槛。

## 2026-12-18 00:10（北京时间）续验

**正式签核仍为 NO-GO。** 以下证据只使用云端隔离合成数据，没有读取或修改个人设备/正式库，也没有批准 KPB1 `0x0001`。

| 已通过 | 固定提交与原始记录 | 限制 |
| --- | --- | --- |
| 原生首次设置：凭据不经 WebView，和首个库一起封存，缺凭据拒绝 | `bb2a1e070cd69e50f4bc8419ec96a18c38e6368f` [真实安全对话框、原生 SQLCipher 读回及缺凭据拒绝](https://github.com/Zhoubin601/ForMyself/actions/runs/50086510331/job/154420936010) | 独立测试根；普通包主根和 Web 登录不变 |
| 同一安装的认证绑定、选档到隔离恢复、同一稳定控制锁 | `1af8b4081c1c1f9a06edb0d49d6e26b0a97acf02` [真实设置页、持久 Auth 后建锁、inode 核对、隔离换库读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50094584313/job/154449601844) | 不授权普通活动库替换；不跳过事务写入保护 |
| 改密两种真实设置布局、冷启及无密码条目 | `bb2a1e070cd69e50f4bc8419ec96a18c38e6368f` [已有记录及仅默认分类的真实设置页重测](https://github.com/Zhoubin601/ForMyself/actions/runs/50086509946/job/154436422537)；`1af8b4081c1c1f9a06edb0d49d6e26b0a97acf02` [首次无密码库和冷启动](https://github.com/Zhoubin601/ForMyself/actions/runs/50094584235) | 不是正式设置验收；`1af8b40` 最新 UI 复跑曾在页面操作回调超时，不能把老版本的通过覆盖到该失败记录 |
| Windows 真机操作单的主机演练 | `566d4657f293ae83d4fe6121f5b0ec50fb3d4ffa` [PowerShell 5.1、离线工件校验及假 ADB](https://github.com/Zhoubin601/ForMyself/actions/runs/50074913243/job/154379884873) | 验证预检、部分安装失败与拒绝覆盖、4 项测试/5 条结果的采集；没有任何真机数据 |

仍须完成两类工作：

- **软件：** 普通 App 的原生首次设置与 Web 登录需共用同一个经认证的安装和活动 SQLite 状态；不能把 Web 写入的旧凭据或测试桥当作原生所有者。接通后还要复验正式恢复切活动库和正式改密的完整重启与普通写入，普通包和生产开关目前保持关闭。
- **硬件：** 代表性 ARM 真机未运行。获准后先执行 N-01/N-03；首轮只产出设备/资源证据，不能代替软件验收或冻结参数审核。


## 2026-12-18 01:45（北京时间）：冷启动复测与共享开库工作器

- 固定 `a53a543e0d8dcdf5bab3d7bf963a03a4f3fb4213`：两组此前中断的冷启动在新增仅测试阶段标记后重跑通过。[原库回退读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50104681549/job/154485271644) 和 [新库读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50104681607/job/154485272040) 均完成正常写入后再起独立进程读回。原始中断记录继续保留，不推断其根因。
- 固定 `ebef854121839640afb3bf89b09b50aa65329b65`：原生输入组件及共享开库工作器通过 [Android 构建](https://github.com/Zhoubin601/ForMyself/actions/runs/50108082361/job/154497389571)、[选档与隔离库读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50108082237/job/154497388753) 和 [改密回退独立读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50108082261/job/154497392889)。这里的共享工作器不是新的正式登录入口。
- **仍未接通：** Android 普通包需要原生验证与当前库绑定的 Auth 修订，认证材料不得经 WebView。首次开库与会话失效后的重新连接必须使用同一套原生认证；后者不能回退到页面密码、旧密码库或旧恢复入口。先验证错误密码、取消、后台、切库或会话变更必须拒绝，再验证正式设置触发的恢复与改密、强停后的读回和普通写入。
- 代表性 ARM 真机尚未执行；首轮 N-01/N-03 仍只提供设备校准证据。**P7 仍为 NO-GO，不是只剩真机。**


## 2026-12-18 03:15（北京时间）：跨进程原生读库与两条冷启动复测

- [原生跨进程读库](https://github.com/Zhoubin601/ForMyself/actions/runs/50123837507/job/154552784031)，固定 `1592131446a1f7a6d49513ce47a6daa685b27431`：强停前后 PID 不同；同一隔离库的正确密码读回通过，错密码、缺失加密凭据和异常信封备份均拒绝。异常备份未被自动恢复或删除；测试只删除自己创建的备份后再次读回。
- 固定 `2cf2f1bd1ec783cb052509df896c7391b5c94320`：[回退到原库](https://github.com/Zhoubin601/ForMyself/actions/runs/50129874085/job/154573987634)、[冷启写入屏障与读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50129874332/job/154573990999) 和 [新库写入读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50129874119/job/154573987596) 均通过。新版测试只在点击聊天前观察两类写入门槛及原生授权是否真实就绪，不主动打开门槛或重放点击。本轮通过不代表旧运行的偶发故障已从产品修复。
- [聊天会话边界的 Node 测试](https://github.com/Zhoubin601/ForMyself/actions/runs/50118458533/job/154533908304) 五项通过，使用注入的模拟原生端，不证明普通 Android 安装包已接通。

下一步仍须在普通版连接原生权威。事务不得用最近一次 Web 密码或首次建库记录代替当前凭据：对后续改密，选择并认证整个「库代次、Auth 修订、密码库修订」；恢复到活动库时，除非有单独批准的迁移协议，沿用此安装的当前凭据修订。旧数据迁移、新库、取消/强停和新进程写入回读分别取证。**正式签核仍为 NO-GO。**


## 2026-12-18 10:45（北京时间）：凭据持久化与隔离复验

| 已核验 | 证据 | 限制 |
| --- | --- | --- |
| 冷启动首次建库：缺凭据拒绝、独立进程重新验证并读回 | [`6322b0a` 的三段测试](https://github.com/Zhoubin601/ForMyself/actions/runs/50195230232/job/154802391932)，[`60e221c` 复验](https://github.com/Zhoubin601/ForMyself/actions/runs/50207861738) | 早先仍有进程退出记录，不能只凭复验确定根因；这里不是普通安装根。 |
| 凭据密文：落盘中断后认回同一文件；冲突文件不覆盖 | [`570c1a4` 的 Android 专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50190640149/job/154786770021) | 文件操作在约定的同一稳定锁和私有目录内，不是跨进程授权。 |
| 原生密钥：拒绝不同安装、凭据或 SQLite 库代次；成对校验 v3 凭据引用 | [`1d37cdf` AndroidKeyStore 专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50199535375/job/154817074480)，[`60e221c` v3 配对专项](https://github.com/Zhoubin601/ForMyself/actions/runs/50207861644/job/154844734642) | 只证明受限测试的写读边界；普通控制状态仍不接受 v3，没有发布正式凭据代次。 |
| 改密冷启动：原库和新库路径复测 | [`60e221c` 原库](https://github.com/Zhoubin601/ForMyself/actions/runs/50207861709)、[新库](https://github.com/Zhoubin601/ForMyself/actions/runs/50207861688)、[冷启动写入屏障](https://github.com/Zhoubin601/ForMyself/actions/runs/50207861740) | 保留 [`1d37cdf` 在认证阶段的进程崩溃](https://github.com/Zhoubin601/ForMyself/actions/runs/50199535383/job/154817075334)。同版本复跑通过不是根因结论；另一次首轮密码库测试的模拟器启动错误已独立复跑通过。 |

**普通版尚未验收。** 先在同一稳定锁内验证「密文已持久化 → 经认证的不可变记录 → 原子发布当前指针」的顺序及中断恢复，再接普通版原生会话，不允许回用 Web 密码或测试桥。正式恢复切到活动库和正式改密各须强停后重启、读回并验证普通写入。ARM 真机校准仍未执行。以上缺口不改为性能例外，P7 保持 NO-GO。


## 2026-12-18 12:32（北京时间）：首台 ARM 真机取证未完成

已授权的 USB 备用机：iQOO Neo9S Pro+，Android 17 / SDK 37，ARM64。固定 [校准工件](https://github.com/Zhoubin601/ForMyself/actions/runs/50041991539/artifacts/17109556957) 来自 `d723b4bcf5db14cea0c6e9f3b9c73499e3cf4024`；ZIP、APK 清单及 APK 哈希均已复核。USB 无中断，仅安装两份隔离 `.m2qa` 测试 APK，正式包与数据不动。跨用户包查询被系统拒绝后，只核验并在当前用户下以禁止替换模式安装，未改其他用户权限。

| 运行 | 结果 | 保留的部分证据 |
| --- | --- | --- |
| N-01/N-03 合跑 | 未完成。N-01 第 1 项在 12 分钟限时停止，后续三项未执行。 | 最后仅有 `JCA_PBKDF2` 记录，无环境、性能或取消结论。 |
| N-03 单跑 | 未完成。仍在第 1 项长字段／分配前拒绝时到 6 分钟限时，桥接/WebView 项未执行。 | 启动与首项记录有，结构化探针记录为空。 |

两轮均已停止，无完整校准证据。原始取证保留在授权主机，不上传设备标识、系统完整日志或任何个人数据。超时不能归为性能不达标，也不能靠另一个设备或模拟器结果改判为本机通过。云端当前准备留阶段标签的隔离诊断包，`0x0001` 与普通包仍未放行。


## 2026-12-18 13:20（北京时间）：真机诊断复测

同一已授权的 ARM64 备用机，使用只包含测试诊断阶段标记的 [诊断工件](https://github.com/Zhoubin601/ForMyself/actions/runs/50224983975/artifacts/17195266698)，构建 `9983c77a2fbde3cac8a87a4da530596f44b8df00`。经确认仅更换两份隔离 APK，在手机上再次核对两份 APK 哈希，不改普通应用及数据。两项分开启动，各限时五分钟。

| 运行 | 最后可核验的阶段 | 判定 |
| --- | --- | --- |
| N-01 | 已输出 `BYTE_SAFE_SHORT`、`ZERO_ALLOC_SHORT`，最后是 `ZERO_ALLOC_600K_COLD`；未到向量验证 | 超时，缺完成及性能证据；不是性能门槛判定 |
| N-03 | 已输出 `LOAD_SQLCIPHER`、`LOAD_CATALOG`、`CREATE_SYNTHETIC_KEYS`，最后是 `OPEN_SYNTHETIC_SQLCIPHER` | 超时，缺长字段测试及 WebView 测试证明；最后阶段标记不等于已证明具体调用卡死 |

两次隔离测试均确认停止；原始文件保留在授权主机，不上传。本次未获得完整校准证据，不再重复同一诊断包。优先在云端缩小等待范围，再决定是否另开真机短测。P7 正式入口与正式参数仍保持 NO-GO。


## 2026-12-18 13:45（北京时间）：原生凭据与数据库绑定专项

- [独立 Android 测试](https://github.com/Zhoubin601/ForMyself/actions/runs/50230940859/job/154920536127) 已通过，构建 `4341b7f057f69be20720b3125b083d00f35f63dd`。发布前中断保留旧状态，发布后应答中断能按已认证版本读回；同一原生凭据重开被固定的 SQLCipher 代次并做完整性检查。异常信封备份、错误密码或错误代次仍拒绝。这是隔离真实读库，不是普通安装包开库授权。
- [同提交新密码冷启动](https://github.com/Zhoubin601/ForMyself/actions/runs/50230940814/job/154920535977) 仍未过：密钥与库状态走完持久阶段，普通聊天页在解析运行时得到 `KANATA_P7_RUNTIME_UNAVAILABLE / STORE_NOT_READY`，未成功写入。这轮不计通过，不放宽界面或原生准入断言。
- [同一真机诊断源码在云端的 API34 x86 回归](https://github.com/Zhoubin601/ForMyself/actions/runs/50224984002/job/154901257172) 通过；它不能代替真机 ARM 两次未完成的结果，也不足以断言真机超时原因。

下一步分开修冷启动的运行时选择及正式恢复会话的绑定。未开启普通包的 v3 准入、正式切库或 `0x0001`，仍为 NO-GO。

## 2026-12-18 14:45（北京时间）：冷启动回归与隔离包首次建库

- [改密后新密码冷启动](https://github.com/Zhoubin601/ForMyself/actions/runs/50234992653/job/154933740995)，固定构建 `3a7ea63e788575295d3eeb948c6a0324a3442662`：普通聊天界面写入合成记录，并在独立进程读回。活动库准入检查与状态清单现在共用同一写锁，区分写入过程的临时备份与持久异常备份；后者仍拒绝。本次通过不覆盖上节的旧构建失败。
- 固定构建 `b435f8c99959ef4cc6a3472e1e0f39ef7962eebf`：[首次建库三阶段](https://github.com/Zhoubin601/ForMyself/actions/runs/50238497582/job/154945135443) 和 [原生后继凭据独立冷读](https://github.com/Zhoubin601/ForMyself/actions/runs/50238497582/job/154945135082) 均通过。首次建库使用具备 Android 生命周期的隔离原生窗口，不依赖 WebView；普通生产安装与发布权限未变。
- 恢复预检与提交仍分开：选档状态不是提交许可。普通 Android 设置需绑定同一安装的原生认证与当前会话，再取正式恢复切库、改密、重开与普通写入的证据；不能借用旧 M6 桥。ARM 校准仍未完成。**正式 P7 保持 NO-GO。**

## 2026-12-18 17:15（北京时间）：选档、冷恢复与改密复验

- [从设置选档到隔离库读回](https://github.com/Zhoubin601/ForMyself/actions/runs/50250706886/job/154985110205)，固定构建 `86cf1f619016a433b1d10e929faf56fcfef9b75c`：系统选档须绑定当时的原生会话，返回后独立重验身份，才可读取隔离测试文件、暂存和验证。普通活动库未切换。
- [隔离恢复的独立进程证据](https://github.com/Zhoubin601/ForMyself/actions/runs/50255090543/job/154999551467)，固定 `fdac30f146736174ccebbe86b3d80984c245a2db`：确认目标后读回新库、回退后读回原库、未发出确认时不发布新库，三条分开记录。这不是从生产 App 选档到切换当前库的整条链路。
- 同一 `fdac30f` 的改密设置在首次登录动作等不到回执；目标链在首次写入检查点成功后中断，未取得后续冷启动证据。保留这两次未完成记录；不据此判定产品逻辑失败，也不推断两者同一根因。[改密设置复测](https://github.com/Zhoubin601/ForMyself/actions/runs/50259645913) 与 [目标冷启动复测](https://github.com/Zhoubin601/ForMyself/actions/runs/50259646038) 在仅改云端测试驱动的 `2a3e6f1fe3228e05b3c05eab104e5462864ab7c2` 均通过；进程退出必须有远端确认。

普通 App 的下一关是：新原生身份验证必须返回由本机核实的会话，而非 Web 的旧密码状态。恢复和改密须分别使用这个会话绑定活动库代次，保持写入屏障，验证中断恢复及重启后的普通写入。不要让隔离设置插件或旧 M6 授权充当生产入口。ARM 校准仍未完成；生产权和 `0x0001` 保持关闭。**P7 正式 NO-GO。**

## 2026-12-20 17:15（北京时间）：ARM 导入与普通包验收仍分开

| 范围 | 已有证据 | 尚缺 |
| --- | --- | --- |
| N-03 云端隔离专项 | [固定构建 `1a25ebc` 的 Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/50595356950) 6 个要求执行的任务通过。Android API 33、34 的专项均完成导出、导入和读取验证，且日志均出现首次读取、打开暂存库前后及建表共四个新增点。 | 这是模拟器结果，不能替代代表性 ARM 真机。 |
| N-03 代表性 ARM 隔离专项 | 最新真机运行使用 `35b9373`：[对应隔离包构建](https://github.com/Zhoubin601/ForMyself/actions/runs/50587514809)。导出约 4 秒完成；导入文件已打开，等近 10 分钟仍没有暂存事务开始、导入完成或回读的证据。测试进程已停止。 | 不判定卡死或仅性能不足。带四个导入初段标记的 [`1a25ebc` ARM 构建](https://github.com/Zhoubin601/ForMyself/actions/runs/50595356972) 已校验，但尚未上真机。 |
| 普通 Android App | 首装前盘点和写入拒绝已验证；与隔离包的认证、重开证据分开看。 | 先按[普通安装纳管合同](android-ordinary-enrollment-contract.md)验证新装正式入口：两侧写者排空，发布前中断不回退，发布后独立冷重开同一库并验证真实普通写入。已有数据迁移、活跃库恢复和改密分别验收。 |

不以等待时间单独判定功能成败，也不把诊断包通过记为正式签核。生产发布及 `0x0001` 保持关闭；**P7 仍为 NO-GO**。

## 2026-12-20 22:15（北京时间）：隔离改密后实写与跨进程读回

基线 `1da29ce067f6f24e396047741e6b8430a011fb05`。此提交只改测试脚本：单独要求写入和读回的成功标记，不以流程退出代替数据证据。

- [切换到新库](https://github.com/Zhoubin601/ForMyself/actions/runs/50633040705/job/156235998917)：实际写入一条合成消息，另起进程后从同一库读回。
- [终止改密、回退原库](https://github.com/Zhoubin601/ForMyself/actions/runs/50633040738/job/156235998896)：实际写入并跨进程读回同一条合成消息。
- [改密中断、冷启动恢复原库](https://github.com/Zhoubin601/ForMyself/actions/runs/50633040690/job/156235999554)：实际写入并跨进程读回同一条合成消息。

三条均为 API 34 模拟器的隔离 QA 包。不能替代普通 Android 安装包的 Auth 到写入链路、普通包上的活动库恢复及改密验收，或 N-03 ARM 真机导入读回。


## 2026-12-24 06:45（北京时间）：普通包云端演练连续三轮 80/80

正式结论仍为 **NO-GO**。这里的「普通包」是 `com.yubin.formyself` 在 API 34 专用云端模拟器上使用签名匹配的 debug 演练开关运行，不是面向真实用户的 release 包。未接触用户 PC/手机或个人资料，未开放生产写权、KPB1 `0x0001` 或旧 M6 桥。

| 固定提交 | 原始 Android 日志 | 实际新增证据 |
| --- | --- | --- |
| `76c5faa4a672cd2957de16fbe5f0e1c8a499896d` | [78/78](https://github.com/Zhoubin601/ForMyself/actions/runs/51446112386/job/158975561536) | 普通 debug 实际设置页的原生备份/恢复，原生对话框、系统 CREATE/OPEN、决定后冷读及恢复正常消息写入。 |
| `09827ad50b93b91de1448609e79cf9c5e4b1970a` | [78/78](https://github.com/Zhoubin601/ForMyself/actions/runs/51446182876/job/158975800746) | 55 条旧数据（2 活跃、53 归档）逐条真实 SQLite 读回，不再只核对固定样例。 |
| `41484b2b3748eb98e634423c7dc7e8f2535bd42c` | [80/80](https://github.com/Zhoubin601/ForMyself/actions/runs/51451154672/job/158992656572) | 原生从认证源独立计算 50 张表行数；105 条迁移与独立冷重启 PID 14537/14650，未发布，旧源保持。 |
| `57e7bd2ae47d63872d70675f1881aa1a921356e4` | [80/80](https://github.com/Zhoubin601/ForMyself/actions/runs/51451577045/job/158994082387) | 固定命令目录覆盖先前空的可选领域：记忆链接、关系事件、社交任务参与者、事件替换；105 条富样例 PID 14614/14727。 |
| `b798c78eec4f4593279cff938160e28e128ea687` | [80/80](https://github.com/Zhoubin601/ForMyself/actions/runs/51452046259/job/158995670665) | 105 条富样例迁移与独立冷重启 PID 14677/14787；每条消息扩展 JSON 和生活来源字段逐项核对。行数不变时篡改扩展和生活来源必须被拒绝、回滚再读回。 |

主机实际 SQLite 导入 55、105、1000 条的 50 表行数已核对；1000 条是主机测试，不是 Android 真机规模证据。原生迁移目录中的 55/105 两份合成数据在构建时另走一次固定 SQL 目录验证，无任意 SQL 或用户密码由页面传入。

**兼容回归：** `76c5faa` 的 [Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51446112201) 六个要求运行任务通过；`09827ad` 的 [M6 API34](https://github.com/Zhoubin601/ForMyself/actions/runs/51446182927/job/158975802101) 仍保留两项失败（系统分享接收报告未生成、系统 CREATE 选档操作超时），未证明为业务数据逻辑失败，也未证明根因。后续 Quality 需独立复核，不用 P7 80/80 覆盖该失败。

### 未关闭的项目

- [ ] 普通 release 安装管理与正式 Auth/SQLite 会话、旧安装全量迁移正式授权；当前演练仍受 debug 与写入屏障保护。
- [ ] 普通正式改密、活跃库恢复、反复恢复/改密和重启后全功能业务验收。云端一次性恢复及实写已证明，但不覆盖正式入口及所有边界。
- [ ] 原生完整聊天回复（实际模型、上下文、角色、历史/记忆/事件/生活来源、群聊和回复来源）。`eae6a0cbd8a3fc6c3e2d5e14f127b65d78419995` 仅新增原生私聊固定合成回复的准备、一次提交和冷读回演练，84 项云端复验尚待结果；不计作真实 AI 或正式签核。
- [ ] 代表性 Android ARM N-03 真机导入、独立读回及正式参数合同。12 月 21 日真机只到导入文件头/等待阶段，无完成证据；云端 x86/翻译 ARM 通过不能替代。待用户再次开放真机后再执行实际计划。

不以重复轮数代替功能覆盖，不通过降低性能门槛或跳过原始失败记录改变签核。正式 release 与 `0x0001` 继续拒绝。


## 2026-12-24 07:33（北京时间）：原生私聊回复与完整上下文推进

- 固定 `eae6a0cbd8a3fc6c3e2d5e14f127b65d78419995`：[普通 Android 84/84](https://github.com/Zhoubin601/ForMyself/actions/runs/51457246037/job/159013292768)。两个恢复方向分别完成原生私聊合成回复提交与独立进程冷读（PID 11030/11079、15192/15242），同时拒绝旧来源计划、伪造计划、重复提交与错误密码；原库旧文件和未选择代次保持不变。仅固定合成输出，不是模型、群聊或完整上下文写入验收。
- M6 兼容：`41484b2` [Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51451155056)、`57e7bd2` [Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51451577042)、`eae6a0c` [Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51457246058) 六个要求执行任务全通过。此前系统选档、分享失败记录仍保留，不能反推其根因。未修改 M6 测试门槛。
- `5de6ddc777c02184d7a1b4317a4ea7bcd5ab55cb` [88 项云端复验](https://github.com/Zhoubin601/ForMyself/actions/runs/51462072409) 仍运行：实际 debug 聊天界面只传原生不透明的一次性回复票据，旧票据后台后必须失效，合成助手数据独立冷读。主机 JS 15 项、组件 6 项、类型检查和构建通过，不替代 Android 结果。
- `29a1400df2e7106e458314e5bbea365e9c264019` 将 M5 真实角色、历史、授权知识、事件、关系与生活来源的上下文构建提取成复用模块，绑定完整提示及来源指纹；`73e7a306140c71cf70756484660a14be933cc03c` [92 项 Android 复验](https://github.com/Zhoubin601/ForMyself/actions/runs/51463299454) 仍运行。签名隔离 WebView 仅执行既有只读命令目录，在原生稳定锁和 SQLCipher 只读连接中重建完整提示；合成许可设定、记忆、事件必须进入提示，跨世界设定不得进入，独立不同 PID 的指纹必须一致，前后 DB 哈希必须相同。Java/JS 解析、主机真实 SQLite 两次只读包校验均通过（77 条固定查询，许可事件和记忆各 1 条）。这些仍是合成数据，未实际接入模型。
- `db54f1e92b12fba214c0e88c6d1ceaa1180d7c66` 抽取同一真实 M5 回复批次提交，从当前会话重新核对完整上下文后才允许来源关联和原子写入；主机 SQLite 11 项通过（含变更后的生活来源使旧指纹拒绝、合成助手成功写入及归一化来源、重复提交拒绝），后续原生签名隔离写入尚待验收。

**当前正式结论仍为 NO-GO。** 上述证据不替代 release 登录与活动库管理、实际模型接入/完整业务验收、正式改密及恢复的全边界、代表性 ARM N-03 与正式 `0x0001` 参数批准。生产权和 main 保持不变。


## 2026-12-25 00:15（北京时间）：原生密码库修订与真实 UI/SAF 云端证据

全部在专用云端模拟器、签名匹配的普通 debug 演练包及合成数据执行。没有使用用户电脑或手机，未改变正式 release 准入。

| 固定提交 | 验证结果 | 证据范围 |
| --- | --- | --- |
| `0d26553a0a0e3fc5393e087032c85e9734ef9de9` | 普通包 300/300（详见后续 308 项原始日志） | 初始与恢复后的原生改密对话框、选择两个方向、单独冷启、原生聊天读写、实际 Android SAF；仍是受控演练。 |
| `9f0decdb8b992d59528e43a69c3d189f890e0e24` | [普通包 308/308](https://github.com/Zhoubin601/ForMyself/actions/runs/51613739167)，[Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51613739169) | 首次库两个方向各 34、恢复目标 51、恢复回退 47、旧安装合成演练 142。独立密码库密文、原生 Auth 与 SQLite 改密选定方向一致，独立冷进程读回。 |
| `8b61ad2c65708c14e819913d78d1a97c33fc6cdb` | [首次目标 34](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139857/job/159546950241)、[首次回退 34](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139857/job/159546950255)、[恢复目标 51](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139857/job/159546950314)、[恢复回退 47](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139857/job/159546950278) | 166/166；密码库先连续追加密文修订，再冷启、改密和读回修改后的条目；错误密码、过期修订、未认证孤立文件及旧指针拒绝。旧安装套件与兼容回归在记录时尚运行中。 |

同一 `8b61ad2` [AOSP 双方向](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139808) 18/18、[重新认证](https://github.com/Zhoubin601/ForMyself/actions/runs/51618139843) 6/6；保留既往偶发失败及未证实的根因。M6 修改仅为系统文件选择器测试驱动，[afc4048 Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51608489173)。

仍未关闭：正式 release 的原生 Auth/SQLite 与完整业务、任意普通密码库编辑及中断恢复、反复改密/恢复后的编辑、实际模型接入、代表性 ARM 真机 N-03 与正式 KPB1 参数批准。上述初始密码库修订上限是合成演练边界，不是生产容量限制；不以 CPU、模拟器或重复测试代替真机。**P7 正式 NO-GO。**


## 2026-12-25 02:15（北京时间）：原生密码库发布中断、实际编辑与改密后选定凭据

| 固定提交 | 原始云端证据 | 实际覆盖 |
| --- | --- | --- |
| `b3bdc09313c057719e495836058928c7b302333a` | [普通包 328/328](https://github.com/Zhoubin601/ForMyself/actions/runs/51623200505)，[Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51623200523) | 原生密码库编辑的意图、密文、指针、完成、独立进程冷启五阶段；错误凭据和旧/孤立修订不能被采用。 |
| `3768de306447fbeb5e4ca32213f781c4fd82d84b` | [普通包 328/328](https://github.com/Zhoubin601/ForMyself/actions/runs/51628051520)，[Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51628051800) | 真实业务字段、记录增删改、收藏、分类和扩展字段；错误批次不写入，改密后冷读一致。 |
| `7c885427796f7f490d692753e8de47396e2beb3f` | [普通包 336/336](https://github.com/Zhoubin601/ForMyself/actions/runs/51632967030) | 真实原生新增表单、取消、错误主密码拒绝、成功保存与独立进程读回；页面不接收凭据或记录内容。 |
| `4680d5c975a0768f66b5694720c600779ed292ad` | [首次改密目标 44/44](https://github.com/Zhoubin601/ForMyself/actions/runs/51637639539/job/159612180444)、[首次回退 44/44](https://github.com/Zhoubin601/ForMyself/actions/runs/51637639539/job/159612179904) | 改密后按选定 Auth/库代次打开独立密码库修订，旧凭据拒绝；待处理编辑期间拒绝密码库及 SQLite，续接并冷读成功后恢复实际会话。旧初始及选定/未选定的不可变密文不覆写。其他普通包行在记录时仍运行。 |

`7c88542` [普通 Android Quality 失败记录](https://github.com/Zhoubin601/ForMyself/actions/runs/51632967078/job/159596578140) 为新专用验收测试缺少普通构建跳过条件（预期 true，实际无验收参数），不是业务数据断言。已在 `4680d5c` 按同类测试限定验收身份；[普通 Android 回归](https://github.com/Zhoubin601/ForMyself/actions/runs/51637639405/job/159612180670) 正确跳过该专用测试并通过。仍保留失败原始日志。

全部属于专用云端普通 debug 演练，不是 release 放行；反复恢复、正式 Auth/SQLite/业务权限、真实模型、密码库原生全部界面与迁移、代表性 ARM N-03 及正式 KPB1 参数仍需独立证据。**P7 正式 NO-GO。**


## 2026-12-25 05:17（北京时间）：再次恢复、原生会话与密码库独立修订

以下全部为签名匹配的普通 debug 专用 API34 云端模拟器、合成数据演练。普通 release 准入、KPB1 0x0001 和 main 均未开放。

| 固定提交 | 原始云端证据 | 实际覆盖 |
| --- | --- | --- |
| `350ddbc6b054b3e43833c616e17bce099acb3ad9` | [普通演练 384/384](https://github.com/Zhoubin601/ForMyself/actions/runs/51651280765) | 已改密或回退后实际备份再次导入，两个恢复选择，持久决定、独立确认、冷读；保留当前 Auth 和密码库修订。 |
| `0609374206fe018b830f573dd57c639190bb0640` | [普通演练 392/392](https://github.com/Zhoubin601/ForMyself/actions/runs/51655637953)，[Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51655638547) | 再次恢复选定 SQLCipher 代次后新消息及原生合成回复实际写入，独立进程读回精确 ID 和 DB 哈希；未选定副本、历史库、现有密码库不变。 |
| `98f8eb8287ec9b5ccfcf4e611e429ff019f13812` | [普通演练 404/404](https://github.com/Zhoubin601/ForMyself/actions/runs/51659995988)，[Quality 6/6](https://github.com/Zhoubin601/ForMyself/actions/runs/51659996040) | 再次恢复后独立密码库修订意图、完成、冷启；待处理期间拒绝旧会话，冷读三条合成密码记录，旧密码库密文与聊天 DB 不变。 |
| `f7598e54449bfebbcfe14853cd8891a2fe75de5c` | [恢复目标 77/77](https://github.com/Zhoubin601/ForMyself/actions/runs/51664323925/job/159700929953)、[首次回退 60/60](https://github.com/Zhoubin601/ForMyself/actions/runs/51664323925/job/159700930157) | 实际 Android 原生主密码弹窗、错误密码拒绝、聊天页保存、密码记录原生新增及独立冷读。其他三条套件在记录时仍运行，不算全过。 |

`f7598e5` 的 [API24 安装失败](https://github.com/Zhoubin601/ForMyself/actions/runs/51664323910/job/159700930452) 与 [API25 安装失败](https://github.com/Zhoubin601/ForMyself/actions/runs/51664323910/job/159700930320) 均为 APK install-write 阶段退出，保留原始失败；本提交普通 Android、web 回归已过，M6 API33/34 待完成。不将安装失败或前轮通过写成当前全通过。

下一复验是再次恢复后实际 SAF 系统创建、错主密码拒绝无写入、正确凭据导出，再由独立进程使用独立 SQLCipher 目标验证 50 项 footer 与聊天语义；密码库不属于此次聊天备份内容，单独核对其不变。**正式 P7 仍 NO-GO**：release Auth/SQLite 权威及完整业务、真实模型和正式迁移/恢复/改密连接、代表性 ARM N-03 和正式参数批准仍需独立证据。已有专用演练不能当作正式 release 或真机签核。


## 2026-12-25 06:15 CST：二次恢复后的导出与密码记录管理

- `15e1c4b3e0a998a61e8169601be5bfce0d03c4d1` [实际界面回归，首次库回退分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51672800568/job/159729060850) 65/65：真实 Android 系统 CREATE 后再次原生认证正确通过；独立冷进程解码并核对选定 HEAD 与聊天数据，`ordinaryRepeatExportUiVerified=true`、`ordinaryRepeatExportSemanticVerified=true`，选择绑定摘要一致；原有记录通过原生安全窗口修改密码、删除，第三个独立冷进程确认同一最终修订。其余分片尚未结束。前一提交 `5203012` 的四个有数据分片仍保留失败证据（选档后误走旧凭据验证），不可覆盖。
- 停止扩展合成恢复次数，转向实际业务功能：原生世界/会话改名事务适配器按现有 SQLite schema 保留其他字段、校验精确 revision、世界归属和归档标记，失败或写前/提交前撤销时事务回滚。主机实际 SQLite schema 与打包目录复验通过；Android 原生连接/正式 UI 尚待接入，不新增正式入口，不改变发行权限。
- 仍为 **NO-GO**：普通发行版权限、完整真实业务与代表性 ARM N-03 尚未签核。


## 2026-12-25 06:45 CST：四个恢复分片全部完成

- 固定 `15e1c4b3e0a998a61e8169601be5bfce0d03c4d1` 的 [普通 Android 验收矩阵](https://github.com/Zhoubin601/ForMyself/actions/runs/51672800568) **432/432**（首次目标 65、首次回退 65、恢复目标 82、恢复回退 78、已有旧数据 142）。四个有数据分片实际 SAF 选档和再次认证、独立冷进程读回、已有密码修改/删除与冷重开均通过；[Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51672800549) 六个适用作业全部通过。仅签名一次性普通验收包，不是 release 签核。
- `4b3441936e77e08c581dc641089da67c17c5a766` [Quality Android](https://github.com/Zhoubin601/ForMyself/actions/runs/51677055543/job/159743076435) 的新目录事务 host 回归通过，APK 编译通过；旧 P6 普通 UI 在聊天首次初始化等待 120s 超时，未得出产品根因，保留原始失败，不算整组成功。后续新增世界/会话改名通过已有原生 Auth/worker、固定 SQL 和修订 CAS 接入签名验收界面，实际 Android 冷读回尚待本轮执行，不开放正式发行权限。


## 2026-12-25 07:15 CST：改名复验启动参数修正及新建世界事务

- 固定 `0cb91128f2f9dc76d2bd91b21ed1a1165b285a3a` [首次回退](https://github.com/Zhoubin601/ForMyself/actions/runs/51681011610/job/159756181083) 65/65、[恢复回退](https://github.com/Zhoubin601/ForMyself/actions/runs/51681011610/job/159756181206) 78/78 完成此前用例，新增改名专项启动前 adb / Activity Manager 返回 `Invalid userId -2`；未执行改名断言。新增脚本初始传入三个空 `-e` 参数，而 adb shell 拼接参数会丢失空字符串，改为明确非空占位（冷进程仍必须核对首轮真实修订和消息 ID）。保留原失败和复验标准。当前 [Quality Android](https://github.com/Zhoubin601/ForMyself/actions/runs/51681011641/job/159756181273) 与 API24/25、Web 通过，上轮普通 UI 超时未复现；上轮 API33 系统选档回调超时另保留。
- 新建空白世界复用既有 M6 SQL 插入和 schema 触发器，所有者只从现有数据库 dataset_metadata 获取；原生生成世界与身份 UUID，核对默认字段、身份、用户 participant 和全局实体注册。实际完整 SQLite schema host 复验通过（正确写入、重复 ID、身份写入故障、提交前撤销、读回故障时回滚，既有消息/会话不变）。目前事务适配器尚未接入新建业务界面；不新增 release 授权，不改正式 P7 NO-GO。


## 2026-12-25 07:45 CST：改名冷重开与短业务验收分片

- 固定 `6dd7cd673c2bd7778fe118687984bb09b33b373d` 的 [首次目标分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51684954768/job/159769135640) 67/67 与 [恢复目标分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51684954768/job/159769135633) 84/84：修正参数后真实世界/会话改名通过，首次修订号均为 2；两个独立 PID 对同一库摘要、原有消息 ID、改名后的读回相同。其余分片进行中，不能提前合计 PASS。[Quality Android](https://github.com/Zhoubin601/ForMyself/actions/runs/51684954652/job/159769135093) 实际完整 schema 新建世界事务 host 通过，普通 Android UI 回归成功。
- 空白世界创建接入同一原生认证会话、固定 catalog 和事务守卫（JS 仅可提供名称，不可选择 owner、UUID、时区或提交任意 SQL）。未知结果须重新解锁核对，不自动重试。新增 `directory-create` 短分片，先真实 fresh 纳管与既有消息读回，然后实际 UI 创建、确认无会话、旧消息不变、独立冷进程验证同一个新世界 ID、名称、修订号与库摘要；不重复备份/改密的整个流程。仅签名验收包，未开放 release；实际 Android 短分片待验证。


## 2026-12-25 08:15 CST：改名矩阵及新建世界短分片实际闭环

- 固定 `6dd7cd673c2bd7778fe118687984bb09b33b373d` [普通 Android 验收](https://github.com/Zhoubin601/ForMyself/actions/runs/51684954768) 五分片 **440/440**（67、67、84、80、142），四个实际改名分片均在不同 PID 独立冷进程核对相同世界/会话 revision、原消息 ID 及数据库摘要。[Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51684954652) 六项适用作业全部通过。
- 固定 `3cc9e7acdc29a7f853b31ce09ef18425604a2017` [新建空白世界短分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51688924238/job/159782271327) **13/13**，真实操作与独立 PID 6924、7104 冷读回相同新世界 UUID、旧聊天消息 ID 及数据库摘要；无会话的新世界不会误用原世界上下文。正式普通 release 未被授权。
- 下一业务为把现有全局角色卡的当前版本加入指定世界：复用 M6 既有角色实例、私聊和成员 SQL，原生派生该世界身份，四次写入同一事务并逐步守卫，读回核对角色、用户与角色两名成员、全局登记及空消息。完整真实 SQLite schema host 通过，包括失效版本/归档拒绝、重复 ID、第二个成员写入失败回滚、最后守卫拒绝回滚、既有角色卡与历史不变；有界全局卡名称/版本列表验证，不读取角色原始定义给界面。原生业务界面与实际 Android 冷读回尚待接入，正式签核仍为 NO-GO。


## 2026-12-25 08:45 CST：新建世界复验及角色加入界面

- 固定 `3cc9e7acdc29a7f853b31ce09ef18425604a2017` [普通 Android 复验](https://github.com/Zhoubin601/ForMyself/actions/runs/51688924238) 五个完整分片 440/440、独立新建世界短分片 13/13；[Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51688924279) 适用六项全部通过。固定 `40705f808132d70d51c71814a7d2ee1d2a35bc90` [Quality Android](https://github.com/Zhoubin601/ForMyself/actions/runs/51692782799/job/159795033678) 新增角色加入事务及全局卡有界查询 host 通过，普通界面回归通过；[短分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51692782801/job/159795033603) 通过，其余完整分片与 M6 现代平台复验未完成。
- 全局卡只投影当前非归档卡的名称、ID、版本，原生会话明确选择世界及精确版本。实际 Vue 验收页选择并确认，原生事务生成角色和私聊、验证空历史，回执绑定世界/角色/会话；失败须重新认证核对，不重放。扩展 `directory-create` 短分片，在此前空白世界冷启动后实际加入角色、写入首条消息并生成合成回复，独立冷进程核对聊天与原世界隔离。JS 桥接新增用例通过；新的 Android 运行尚待执行，不是正式 release/真实模型/ARM 证据。


## 2026-12-25 09:15 CST：角色加入、隔离私聊实际闭环及群聊事务

- 固定 `92684f39e14d4696a8e6bf600bf1ff8d6fa17df0` [短业务分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51696600847/job/159807676938) **15/15**：实际从卡库加入角色、生成新私聊、保存首条消息及合成回复，两个独立 PID 7588 / 7763 核对同一新世界、会话、用户消息、回复和数据库摘要，原世界消息保持一致。此为离线合成回复，不等同真实模型。完整分片尚在运行。
- `40705f808132d70d51c71814a7d2ee1d2a35bc90` [完整验收](https://github.com/Zhoubin601/ForMyself/actions/runs/51692782801) 440/440 + 短分片13/13，Quality [API34 M6 原有设置恢复专项](https://github.com/Zhoubin601/ForMyself/actions/runs/51692782799/job/159795033910) 在等待系统选档结果时超时，原生 trace 只有 probeState。此前 API33 偶发同表现；尚未确定实际原因。为选档入口增加固定阶段标签及失败诊断（身份返回、路由拒绝、选档、重校验、视图撤销等），不记录密码、URI、文件名或用户 ID，不改变门槛、路由和等待时间。既有 UI 三组 29 项 host 回归通过。下轮如再失败可分清失败发生在何阶段，不能把超时直接标为环境问题或已修复。
- 群聊事务复用既有 M6 会话/membership SQL，在已认证活动世界内验证至少两名互异的角色及实际用户身份，按选择顺序加入，固定 SQL 读回每位成员/空历史，逐阶段守卫。完整实际 SQLite schema 主机通过（异世界/用户 ID/重复或不足成员、第三次成员写失败与最终守卫回滚，历史不变、外键完整）和世界内有界角色标签查询通过。尚未注册群聊实际界面入口；正式 P7 NO-GO。


## 2026-12-25 09:45 CST：私聊完整复验与群聊实际入口

- 固定 `92684f39e14d4696a8e6bf600bf1ff8d6fa17df0` [完整验收](https://github.com/Zhoubin601/ForMyself/actions/runs/51696600847) 六分片全部通过，既有矩阵440/440及独立角色加入私聊短分片15/15；[Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51696600836) 六项适用全部成功。固定 `585ad9b8c7b084a0ffbb7cc2cbc7911845294db9` [Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51700712928) API33与其他四项适用成功，API34仍在运行；旧选档超时的原因仍未证实。
- 群聊已接同一签名原生会话：选定世界、获取该世界角色有界列表、选择互异角色与标题、事务验证身份和成员后建群。原生会话种类查询严格按世界/会话，群聊只开放用户消息保存，明确不显示私聊合成/完整上下文回复控制，不冒充多角色模型回复。桥接21/21，完整 schema 事务与类型查询 host 通过。短分片新增真实选第二角色、拒绝跨世界成员、建群、保存用户消息、独立冷进程核对群/私聊/旧世界数据；Android 遥测待新提交运行。仍只为签名验收，不改变正式 NO-GO。


## 2026-12-25 10:15 CST：群聊实际数据闭环与共享多角色规划

- 固定 `acd2887a7dfeda644146ec32aaa1e62219d5524d` [短分片](https://github.com/Zhoubin601/ForMyself/actions/runs/51704339249/job/159833038314) **17/17**：真实选择第二角色、拒绝跨世界成员、建立群聊及用户消息保存，两个独立 PID 7896/8075 核对同一群聊 ID/消息/数据库摘要，原私聊和旧世界消息不变。群聊回复仍未开放。完整分片未全部结束。
- [该提交 Web 回归](https://github.com/Zhoubin601/ForMyself/actions/runs/51704339309/job/159833038475) 的 6 个旧 mock 用例未模拟新增的实际会话种类查询，导致界面按设计拒绝继续。已更新两个测试文件的精确模拟回执，新增群聊不显示私聊回复按钮和跨世界回执拒绝两项；本地主机 10/10。未移除正向 kind 核对或放开旧路由。新 CI 验证待运行。
- 多角色回复开始复用已存在 M6 SQLite 发言者选择策略：抽出同一有界分页选择函数（原运行时和未来原生计划共用），读取新鲜群聊源、会话 revision、当前发言角色、现有消息及回复限额，生成仅 ID/版本/摘要的计划，不直接写入或调用模型。不同角色分别使用既有 M5 完整上下文/可见性证明；部分提交后不可自动重选。实际完整 SQLite schema 测试确认两名提及角色、每位源消息/上下文、稳定计划摘要及跨世界/过期/撤销拒绝且零写入。未接 group reply UI、真实模型或 production。正式 P7 NO-GO。
- 固定 `585ad9b8c7b084a0ffbb7cc2cbc7911845294db9` [完整验收](https://github.com/Zhoubin601/ForMyself/actions/runs/51700712818) 五分片440/440加短15/15全部通过，[Quality](https://github.com/Zhoubin601/ForMyself/actions/runs/51700712928) 6/6；诊断版 API33/34 均未再次出现原偶发 M6 选档超时，不推断旧失败根因。
