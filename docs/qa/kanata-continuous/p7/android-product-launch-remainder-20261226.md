# P7 Android 正式产品进入条件与尚未打通的能力（2026-12-26）

本表是开发和验收剩余工作，不是签核报告。以 Kanata 05e42aa 软件候选为基线；该版实际 SDK 编译、155/155 原生单测、77/77 组件、1236/1236 Node、两份签名 APK 与普通 unsigned release 四项资产静态比对通过。真正 Android 业务运行、代表性 ARM N-03 与发行权限尚不能据此认定通过。

## 1. 正式 App 的真实 Auth 与 SQLite 路由

目前已完成的 signed rehearsal 首次双确认建库、原生空库启用、旧库封存/发布/启用和迁移后 105 消息重开，都使用受限演练身份：

- MainActivity.java 注册 KanataP7NativeChatPlugin 的条件仍是 rehearsalBuild；正式发行 APK 不注册该路由。
- KanataP7NativeChatPlugin.java 的 signedTestAssets 与 KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity 仍要求签名测试伴侣及指定模拟器。
- KanataDurableTxControl 的 P7_ORDINARY_*_VETO 是永久普通写入拒绝证据，不是生产 READY。普通产品不可通过改文字、删除 veto、复用 M2 bridge 或忽略旧源把它变成 READY。
- src/main.js 当前普通产品走原有启动流程，native-chat-rehearsal 专属界面是独立路径。

落地顺序：构建默认关闭的独立产品 native authority（不借用 QA 标志）；由 App 自有 canonical 资产、原生用户主密码、安装/世代/dataset/HEAD 的稳定锁和 writer drain 共同建立且持有 native lease。逐步将共用 native business 逻辑从 signed companion 校验中拆出，让 companion 仅证明签名演练、不充当产品业务数据源。正式 release 在真实验收结果和明确发布决策前仍拒绝引入产品写权限。对 lock/pause/expiry/恢复中断、错误密码、跨数据集、重复请求均保持 fail closed。

## 2. 旧库规模：100k 与 signed migration 不能混为一谈

固定档案描述由 messageArchiveRepository.js 生成，ARCHIVE_PAGE_SIZE=50，index=4096 bits 对应 1024 hex chars，每条 descriptor message 含 id、revision、createdAt。独立纯 metadata 估算（合成 UUID、统一 13 位毫秒时间戳、50 条/页、compact JSON，不含消息正文/额外世界或其他实体、不含加密及编码膨胀）：

| 档案条数 | 页数 | descriptor JSON 字节 | MiB |
| ---: | ---: | ---: | ---: |
| 1,000 | 20 | 110,081 | 0.105 |
| 10,000 | 200 | 1,100,801 | 1.050 |
| 100,000 | 2,000 | 11,008,001 | 10.498 |

当前 signed 严格边界是 2 MiB/单源、10 档案页、200 消息，这是隔离候选证明，不是生产容量。100k metadata 本身即可超出 signed header limit；不能用 105 条通过证明它。

产品迁移需明确分开 primary/header 与 archive 限制、完整 GCM/Auth/source pin 验证、分块传递 header 至独立离线执行器并复核字节 digest/长度，以及按页读取、journal checkpoint、失败回滚和原源不修改。避免不加控制地扩大内存上限或永久明文落盘；大规模代表设备应测峰值、耗时与实际读取成功，纯性能门槛仅在功能全过后议定。先从真实格式合成 1k/10k/100k 各跑一轮，发现功能失败先修，不是重复矩阵掩盖。

## 3. 真实 provider、备份恢复与正式权限

- Native provider request plan、现有 AndroidKeyStore secure slot、bounded OkHttp transport 和同一 native SQLite owner 已有隔离候选。当前实际 signed UI 使用固定不可联网的 .invalid 合成端口，不应把本地 TLS/协议测试当作真实模型调用。生产 owner 应只借用当前已核验的用户配置，非真实用户租约不得发起网络。
- 正式备份/恢复、密码轮换必须绑定同一真正的 product Auth 和活动世代，与 signed replay 证据区分。KPB1 production profile 0x0001 和代表性 ARM N-03 仍需设备校准与相应发布决策。

## 4. 统一候选实际验收与停止条件

所有十五场景在同一冻结 candidate 上实际运行、核对 cold PID/真实 SQLite/HEAD/receipt 和负例；历史 host tests、编译、静态 APK、队列中的 GitHub Actions、未 boot 的 TCG 环境不算 Android 实际功能通过。单项成功不重写总验收签核。M7 的历史例外结案独立保留。P7 仍 NO-GO，Kanata 仍独立于 main。

## 5. 已发现的普通 App 启动泄漏及修复候选（尚待重新构建）

此前 main.js 在 Android authority 为 blocked 时退出 recovery probe，但外层无条件继续实例化旧 Auth/settings/controller，loadAuthData 会读取历史 verifier/legacy 主密码槽/biometric binding，并可能执行 enterWithoutUnlock。写入 veto 并不等价于阻止旧资料加载。此候选将普通入口改为先确认 storage route：未知/失败/blocked 只挂载独立阻塞页，旧 App/Auth/settings/restoreJournal 延迟 import，未确认路由不得进入。已确认的 Web/legacy 授权恢复与 exact isolated P7 测试路由保持原有处理；signed native ordinary rehearsal 使用自己的独立界面，不降级。四个 host 测试覆盖 blocked、unknown/rejected、明确旧路由/隔离 P7 和失败 loader 不重试。新增独立普通 debug API34 CI 小项（未执行）验证 synthetic sentinel 保留、没有 legacy Auth appearance-ready mark、无 HEAD 和无旧界面，正式 release 不因此注册 signed plugin。
