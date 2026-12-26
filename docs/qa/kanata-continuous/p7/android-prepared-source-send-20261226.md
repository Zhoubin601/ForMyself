# P7 原生源消息预留与失联精确核对（2026-12-26）

## 问题和候选
原先 native send 只在实际插入事务内生成源消息 ID。收到结果正常，但如果 commit 后 renderer/transport 丢失确认，此前 renderer 没有可独立核对的准确 ID；按文本匹配或盲目重送都不能证明原操作。新增签名普通 native owner 的显式 prepareSourceSend / commitSourceSend / cancelSourceSend / inspectSourceSend：
- prepare 只在已认证原生只读事务读取精确 world/conversation/sender/revision，并由 native 生成 UUID source ID、ticket、时间及固定 Turn，不接受 renderer source ID/clock/authority，返回不含正文的精确 ID/ticket。预留期限由 worker 持有；同时最多一个未完成预留。
- commit 严格同一 scope 与 ticket，一次性消费后才开始固定 SQL；既有全局 ID 唯一、会话 revision、当前 sender、消息次序、原生 Auth、writer/fence 与完整事务保存检查均保留。断开或取消不得重复提交旧 plan；有效期内由 worker 独立核对。没有把真实模型调用混入 source save。
- inspect 仅在当前 native Auth、精确复合查询、当前身份和原生 ID 下给 present 或 unconfirmed；缺失、失效、已删除或不可核验不能被当作回滚，更不能自动重发。renderer 可以保留预留 ID，失联后重新独立核对。

该协议仅接现有签名普通原生 host，正式 release 未开放该 bridge；后续共享产品发送 UI 必须接入 exact acknowledgement 与异常提示，尚不能因此宣称普通生产 writer 或真实 provider 已完成。

## 证据
- Node 48/48（含新的精确 prepare/commit/inspect DTO，模拟丢失 commit receipt 时不自动重试，后续独立 native adoption 精确 ID 核对，伪造 ID / scope 拒绝）；lint/typecheck/build/Cap sync 通过。早期类型收窄/Java 资格符修复后再次实际构建通过。
- Native JUnit **158/158**（41 XML、零失败/跳过），新增3/3：只读预留没有任何 mutation、提交一次 ID 不变且重复拒绝、改变会话 revision 未写入、wrong-world/renderer-forged ID 拒绝。SDK36/Gradle8.14.3 实际 signed 普通 app、instrumentation 编译与 APK 组装成功。
- 实际 signed app SHA256 `bfa012224fe8c6304dc66e3126ba111a7e9741ebdb2cf2e0edd7df6c0e199e61`，companion `03c8cd8fdad02dec86b43105af4e487abc2ba34692ea1d92cbd5f802efd05ace`；证书一致 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`，四 canonical assets 仍与前一版一致。
- 未签名 release 实际组装 SHA256 `d393d037710293ab88b535cfaa2dbe486a6be35c82304e4f92d4e083265846cb`，四项 canonical assets、发行夹具排除静态验证通过，未签名、安装或激活。
- 实际 Android native send/reconcile UI、进程分离和真实 SQLCipher readback 尚待新增专项及 CI；上述 Node/JUnit 是 host，不是实际 Android runtime。

P7 仍 NO-GO，正式生产 authority/真实供应商/代表性 ARM N-03 不改变、不代签核、不并 main。
