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
