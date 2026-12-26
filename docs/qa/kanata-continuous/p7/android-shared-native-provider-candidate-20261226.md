# P7 共享产品 composer 原生回复接入（2026-12-26）

不新增聊天 composer：在既有 native source prepare/commit/exact inspect 得到已保存源 ID 后，按原生会话类型使用既有 full/group reply、原生 usage 记录与 dispatch fence、实际回复事务和独立 ID/正文读回。回复不确定时保持已确认源消息，撤销会话，不重复提交源或回复。原生配置 owner 复用现有 credential source、固定 native request、worker exchange；独立解析实际响应字节并校验终态 usage、finish reason、正文，再允许终态与回复事务。离线签名 fixture 只提供合成响应且沿用同一 native owner；本候选未实际调用真实模型。

- Node 专项 31/31，Vue 专项 73/73（共享 view 10 与既有原生回复 UI 63），ESLint、两套 typecheck，Vite/Cap sync 通过。
- 实际 SDK36/Gradle8.14.3 app、instrumentation、JUnit 构建成功；native 163/163，零失败/错误/跳过。signed app SHA256 `5d358a2ee324580f0ce163b826147ec6ce0a2c90a24b87071e2b4ab09f4cfbee`、companion `82c35b2782b82a84fc7b934b66b4a9eec09f049654cbb0842db8ebbc8c26ae19`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`；unsigned release `ad4c1f2da1f21e2aaac46c56a318f9877937259c6302c79368210c10930af6c5`，四 canonical assets 相同、夹具排除通过，未签名未安装。
- 既有签名普通 native-provider UI/cold 专项替换为共享产品 composer 单次发送，仍使用已有离线 native credential fixture；独立 PID 的原生 SQL 精确源消息/回复/turn/usage 校验不削弱，不新增冗余 CI lane。已实编，运行 marker 待 CI。
- 全量 Node 当前仍运行。首次并行 Vue 全量 888/913；5秒用例超时引起后续旧 M6 CLOSED barrier 连锁失败，另有 3 个套件失败，保留失败记录并待独立同门槛复测，不计为全量通过。

仍未接通正式发行的原生 Auth/SQLite writer authority、真实配置模型的网络入口及代表 ARM 实机。P7 NO-GO，未降低门槛或开放 release。
