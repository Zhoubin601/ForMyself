# P7 现有共享发送视图：实际原生源保存及失联核对候选（2026-12-26）

## 候选行为
在上一版共享产品只读视图及 native 预留协议上新增明确 signed-only 源保存模式，不重复制作另一套消息 composer。只有已经注册的普通签名验收 bridge 可以进入，普通 release 不注册。先 native 预留随机 ID/票据，renderer 只在签名候选记录非内容的 opaque {worldId,conversationId,messageId} 恢复提示并读回验证，再进行一次实际 native commit。提示失效、已存在、存储失败即不发；原生 reply 丢失后锁定、保留提示、禁止重发，重新认证只能按精确 ID 检查；不同提示绝不覆盖或删除，只有正向 native present 后才能清除。提示只作 UI 核对助记，不包含正文、凭据、SQL 或写入 authority；正式生产仍需原生 durable receipt（不能把这个 signed LocalStorage 提示当做真实生产权限或聊天存储）。当前只保存源消息，明确不发模型、不生成假回复。

## 证据
- 实际正式 source checkout Node 53/53、Vue 44/44（8个共享 view 独立签名候选例，含实际既有 composer、次序、失联跨新 controller、非内容提示、精确核对、存储失败及不同 hint 防覆盖），零失败。专项 ESLint、两套类型检查、实际 Vite build 和 Capacitor sync 成功。
- 官方 SDK36/Gradle8.14.3 signed ordinary debug、instrumentation 编译及 APK 组装，native 158/158（41 XML，零失败零跳过）。实际 signed app SHA256 `d704ec15d056e3b2740fc81688f0412842b5b914be68e2619c64f451dcf9ba31`，companion `6dc9265b83aea96d5c6e65c1db80e22c598bb061967458563c495efcbdd640e3`，签名证书与前一阶段一致。
- 未签名 release 实际组装 SHA256 `c6e008a72f4e0fca76cc158715f289d583c44fbe4ee7194975ebdf2a1163a034`，四 canonical assets 与 signed app 一致、发行夹具排除通过，未签名、未安装。
- 新真实 Android 专项为专用签名普通 emulator 的独立 105 条旧库 migrate/stage/publish/cold/activate：共享视图提交一条虚构源消息，signed-only 只在 native **实际 commit 后**丢掉 renderer 确认（非伪造写成功），检查只保留不含正文的 opaque ID，重载、原生再认证、独立核对 exact ID、显示真实消息，再以另一 PID 冷进程验证 106 条且新源仅一条、原 source/HEAD 不变、真实 DB hash 一致。CI matrix 第三个 prepared-source lane，前两 query/write lane 保留；只扩大 CI job time budget，不改变功能/原生期限。脚本 syntax/YAML 与实际 signed instrumentation 编译通过；实际 Android运行和丢确认 marker 尚未取得。

仍禁止 ordinary release 注册、生产 writer/真实模型/0x0001，真实 ARM N-03 与全 P7 场景均未代验收。正式 P7 仍 NO-GO。
