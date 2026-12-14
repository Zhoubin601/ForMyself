# P7 Android 云端检查点（2026-12-15，北京时间）

这份记录是 Android `.p7qa` 专用包的合成测试证据，不是 P7 签核，也不是 M7 矩阵复测。没有使用用户数据库、真机、外部 AI 或 Web 端。

| 证据 | 云端执行 | 结果 |
| --- | --- | --- |
| 首次空库启动、种入合成会话、从界面发送一条消息、停止应用再重开读回 | [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49329096727)，`4ad063b` | 四段完成，输出 `stored-and-reopened`。仅证明用户消息持久化，不涉及 AI 回复。 |
| 上一轮首次空库启动与合成种入 | [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49328732852)，`33689a0` | 种入后在重连 WebView、核对 APK 身份时中断，尚未发送；不能判定写入失败。 |
| 十万条合成消息，通过应用界面读取最近 50 条 | [API 34 read diagnostic](https://github.com/Zhoubin601/ForMyself/actions/runs/49328733155)，`33689a0` | 重开后首次约 447 ms；五次热读约 228–267 ms，中位数约 232 ms。 |

查询计时从主机点击会话到 UI 显示，不含造数、登录、启动或进入世界；包含 CDP、受保护的仓储查询和渲染。首次是应用进程重开后，不代表设备页缓存冷启动。不能据此推出完整 10 万条写入、恢复、改密或 Windows 性能通过。一次间歇性 WebView 失败仍应保留在记录里。

下一步验证 Android 系统新建文档、同一 URI 的定长写入和摘要读回，先用与 KPB1 无关的合成字节隔离传输层。完整 P7 的生产 KPB1 读写与释放范围、真实备份与恢复、改密及故障恢复仍未关闭。

## Android 系统文件保存诊断

[API 34 synthetic SAF output](https://github.com/Zhoubin601/ForMyself/actions/runs/49337833116)，`5cc0875`：有界 I/O 7/7、取消和错误选择回调 2/2、真实系统选择器 1/1。正向用例经 Android DocumentsUI 只在专用测试目录新建文件，取得实际跨 UID 权限，将固定合成字节写入一次，再由同一 URI 读回校验长度、SHA-256 和 EOF。该证据确认文件保存传输，不包括加密 KPB1、SQLite 导出一致性、生产设置页、恢复或改密。

## 01:35（北京时间）复验

- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49342100188)，`0b02da9`：首次启动、种入、UI 明示发送、重开读回都成功。
- [API 34 十万条只读诊断](https://github.com/Zhoubin601/ForMyself/actions/runs/49345384842)，`1622459`：再次成功读取最近 50 条。首读约 456 ms，五次热读 225–264 ms（中位数 264 ms）。造数约 123 s，单列且不计入读耗时。此前停在造数的记录没有执行查询。
- 同版另一次 [scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49345384648) 在发送前失去 WebView。独立 ADB 检查仍在线、原应用 PID 和 WebView socket 已不在，转发仍在。可确认不是单纯页面选择器超时，但还不知退出原因；未执行发送，也未做重试。

## 02:15（北京时间）复验

- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49354837122)，`4a38276`：21 项 Android 原生用例通过；首次启动、种入、UI 明示发送、重开读回成功。
- 同版 [API 34 synthetic SAF output](https://github.com/Zhoubin601/ForMyself/actions/runs/49354837125)：文件系统采样 1/1、有界 I/O 7/7、负向回调 2/2、真实系统选择器 1/1。新增的已解锁 SQLite 容量采样用例没有观察到登录后的导航，未调用原生容量方法；不能由此判断方法是否正常。下一轮只改专用测试的表单驱动，仍使用应用原有初始化按钮，不改应用或验收门槛。

## 02:32（北京时间）复验

- [API 34 synthetic SAF output](https://github.com/Zhoubin601/ForMyself/actions/runs/49358147694)，`56002c2`：12 项通过。第五组实际走完原应用的建库表单并进入 SQLite 视图：前台容量参考有值，切到后台不返回容量。这证实上一版的新用例卡在测试操作，不是原生容量断言失败。
- 同版 [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49358147562)：21 项 Android 原生断言通过，应用界面发送一条消息后，重开可读回。
- 下一项合成诊断在现有应用连接写入时，单独用只读事务固定此前的 SQLite 状态，再用新连接读取提交后的结果。它只校验旧视图与新视图是否一致，不执行正式导出、密钥交接、恢复或签核。

## 02:46（北京时间）复验

- [API 34 synthetic SAF output](https://github.com/Zhoubin601/ForMyself/actions/runs/49361089428)，`f61b6bb`：12 项通过。普通界面发送时，已固定的只读事务仍看到 0 条，新只读连接看到提交后的 1 条；退后台后容量仍拒绝返回。使用的是独立测试连接，不证明生产备份能取用活跃会话授权。
- 同版 [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49361089576)：21 项 Android 原生断言通过；第二次登录后、发送前原进程和 WebView 消失，ADB 在线，未执行发送，不能据此判定写入失败。上版已有两次发送和重开通过记录。
- 下一项诊断只通过 Android 系统文件选择器打开专用公开头部夹具；无完整备份、数据或密码。原生输入路径应拒绝启用尚未批准的生产参数，并拒绝同一次选择的重复回调。

## 03:08（北京时间）复验

- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49365623516)，`e5353ee`：21 项原生断言与 UI 发送、重开读回通过。
- 同版 [SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49365624169) 确认系统选择器已显示专用目录和公开头夹具，但测试没有发出打开动作，也没有执行原生头部读取。保留该结果。后续只改测试：从系统节点确认的夹具范围内轻触一次，不改应用的文件入口或拒绝规则。

## 03:23（北京时间）复验

- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49368675782)，`2a4f595`：21 项原生断言及界面发送、重开读回再次通过。
- 同版 [SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49368675577) 的三个原生组通过；文件选择器已定位并接收一次触摸，但未返回打开结果。未执行头部读取。后续把这个用例移至末尾，避免它阻断已经独立验证的保存、快照和生命周期检查。
- 新一轮让测试包在真实已解锁会话的原生 worker 上，用该会话的本地密钥短暂打开独立只读连接，只读取合成消息数；后台必须拒绝。没有新界面或 JS 接口，不持有可跨操作使用的快照、授权或密钥。生产备份仍需另行接入与验收。

## 03:44（北京时间）复验

- [API 34 SAF 与 SQLite](https://github.com/Zhoubin601/ForMyself/actions/runs/49373085567)，`b1d6ab7`：系统保存与同进程专项分开通过。实际会话的原生密钥在同一 worker 内开启独立只读连接，发送前读 0、发送后读 1，后台再试被拒；之前的快照和容量断言也通过。仅末尾的独立打开文件用例没有返回系统回调，未开始读头部。
- 同版 [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49373085535)：21 项原生断言和真实 UI 发送、重开读回再次通过。
- 下一轮把只读快照也交由真实会话的同一原生 worker 持有：保留旧视图期间允许正常发送，新读者应可见提交，退后台必须关闭旧读者并废弃测试令牌。它仍只在专用合成包运行，不能用来签核生产备份、恢复或改密。

## 03:58（北京时间）复验

- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49375896860)，`1b87cb9`：21 项 Android 原生断言通过，真实界面发送、重开读回通过。
- 同版 [SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49375896802) 的 11 项传输/容量文件系统检查通过。下一组在尝试固定原生快照时收到拒绝，未执行该组的发送。检查发现原用例点会话后立即发起快照，但点会话会先取最近消息。下一版等会话列表渲染后、点会话前固定快照，保留原生的互斥与授权检查。成功前不算该组通过。末尾的打开文件测试在无回调时只记录已知选中、焦点及回调等状态，不增加点击。

## 04:13（北京时间）复验

- [API 34 SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49378924291)，`6dbddac`：前五组共 12 项通过，包括系统保存和同一会话的原生长持只读快照。后者在真实 UI 发送后旧读者仍见 0、新读者见 1，退后台关闭快照并拒绝后续访问。仅证明专用包在该会话内的行为，不证明跨进程保留或已接入生产备份。
- 同版最后一组仍未收到打开回调：专用夹具可见、选择器和宿主仍活跃，夹具未选中、没有输入焦点或打开按钮，回调数为 0。下一版改为确认该文件行实际获得输入焦点才按一次 Enter（[AOSP 键盘激活路径](https://android.googlesource.com/platform/packages/apps/DocumentsUI/+/1021350f456f6cf5050c469a9045c11d356e248b/src/com/android/documentsui/dirlist/UserInputHandler.java)），无坐标回退，完全保留系统 URI 回调、授权和应用拒绝检查。
- 同版 [scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49378924379) 21 项原生断言和种库通过，界面发消息输入合成密码前，原进程和 WebView 连接消失，本次没有覆盖发送或重开。保留前一版的通过和本版的失败，不据此推断产品根因。

## 原生封存文件交接

- 将测试生成字节与文档传输分开。原生传输只接收已由调用方获准、持有的输入流及独立封存的大小和 SHA-256。定长分块传输，源必须无尾随字节，关闭输出和源以后，再通过原有的同一文件 URI 读取并验证长度、SHA-256 和 EOF。所有结果都不授予生产导出权限；非成功也不能推断目标从未被写入，不自动尝试删除目标。
- 合成测试系统保存改为从应用私有暂存文件读取预先固定摘要的测试字节，安全检查、单次回调和文件选择约束不变。JDK 21 本机运行传输断言 11/11，通过短读、源修改/截断/尾随、目标短写/读回差错、关闭失败及取消。Android APK 编译与设备运行是不同证据；生产 KPB1 导出/恢复和改密未签核。

## 04:30（北京时间）复验

- [API 34 Android SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49383143235)，`c2df0d3`：前五组 **16 项**通过，其中传输断言 11 项，真实系统保存从应用私有合成暂存文件读入，对同一 URI 验证大小、摘要、EOF；长持只读快照和后台撤销亦通过。最后一组失败，整条 SAF lane **不是通过**。
- 独立打开在 [键盘版](https://github.com/Zhoubin601/ForMyself/actions/runs/49382780656) 和 [交接版](https://github.com/Zhoubin601/ForMyself/actions/runs/49383143235) 都找到精确的目录和文件，但系统界面没有提供可确认输入焦点的文件行。没有发送 Enter，也没有取得打开回调，因而两次均未执行头部读取。停止更换点击方式；将这项保留为 Android 打开证据缺口，而不是判断产品读取逻辑失败。
- [API 34 scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49383143000)，`c2df0d3`：21 项原生断言通过，真实 UI 发送、重开并读回通过。本次种库约 3.81 秒，并非 P7 正式性能成绩。
- 签核边界：上述结果只覆盖隔离 Android 合成包。生产导出仍需原生所有者授权、真实 KPB1 生成及到 SAF 的交接；生产恢复仍需读取、验证和安全切换；改密仍需在新凭据下重开并验证失败回退。生产资源配置的标定没有被合成测试替代。P7 保持未签核。

## 04:52（北京时间）改密暂存复验

- [API 34 Scoped](https://github.com/Zhoubin601/ForMyself/actions/runs/49387181515)，`503ef1c`：22 项原生通过，包括新加的 SQLite 改密参与方暂存测试。原数据库和新凭据重封装副本分别重开、读回同一数据集；不同凭据被拒，未发布新代或修改真实 HEAD。Auth、Vault 与 SQLite 的共同提交和恢复未覆盖。
- 同次界面流程在种库后、等待解锁回主页时丢失 WebView。Android 将原进程退出分类为 `DEPENDENCY_DIED`；无法由这条记录确定是哪个依赖退出。此轮不算发送、重开通过，不能用来否定上一版的实测通过。
- 下一轮只把真实系统保存的测试件换成已固定长度和摘要的 M6 合成加密 KPB1 互操作文件。仍写入和读回同一个 DocumentsUI URI，并读公开头验证合成配置不能启用生产导入；不改变尚无回调的独立系统打开用例。

## 05:05（北京时间）收敛点

- [API 34 SAF](https://github.com/Zhoubin601/ForMyself/actions/runs/49389754104)，`370c992`：前五组 **16 项**通过。已在真实 DocumentsUI 保存固定合成 KPB1；同一文档读回长度、SHA-256 和 EOF 均一致，公开头被识别为测试配置并明确拒绝启用。最后的独立 ACTION_OPEN 测试没取得文件行焦点，没有发出打开动作；SAF lane 仍为失败，不能据此判断正式导入逻辑。
- 同版 [scoped smoke](https://github.com/Zhoubin601/ForMyself/actions/runs/49389753781)：**22 项原生通过**，真实界面首启、建库、发送、重开读回也通过。它证明这一次完整合成流程能跑通，不抹掉前版 `DEPENDENCY_DIED` 记录，不算生产改密或正式性能验收。

### 正式验收还缺什么

| 顺序 | 下一步 | 完成判据 |
| --- | --- | --- |
| 1 | 打通原生凭据与当前 SQLite 会话的授权 | 只在原生采集和验证；确认同一用户、活跃会话及代际，退出或切换后拒绝继续；密码和候选密钥不经过 JS 桥 |
| 2 | 接通正式 KPB1 导出和恢复 | 按 [M6-01 格式任务](../../../20261120-kanata-sqlite-m6-01-portable-backup-format-task-v1.md) 的 N-01/N-03 评审和标定要求确认生产配置，不能照搬测试配置。导出须生成正式加密容器再交接，恢复须通过独立系统打开、完整认证与暂存验证后才发布，并验证失败时旧库仍可打开 |
| 3 | 接通正式改密和中断恢复 | Auth、Vault、SQLite 共享可恢复的决定，复测提交前后中断：旧凭据或新凭据须与所选版本一致，消息不丢、不混用；不能拿暂存封套重开代替整条链路 |

不用重跑已完成的 M7 矩阵。先做一次正式目标环境端到端再考虑性能矩阵；P7 未签核，`main` 保持不变。
