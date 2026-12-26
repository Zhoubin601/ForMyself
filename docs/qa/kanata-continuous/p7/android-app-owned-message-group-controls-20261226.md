# P7 Android 正式内部产品消息修订与群聊限制

发现真实群聊回复路径仍经 KanataP7NativeGroupLimits.read 的旧签名演练构建限制，会拒绝实际内部 product worker。现在只新增明确 product debug + 已持有原生 Auth/HEAD/dataset/fence 的本机事务路径，普通发行保持关闭；原有 signed 路径保持。消息编辑/删除复用既有固定 native 执行器、消息所属世界和会话/用户角色/版本验证，先核对版本，禁止重放未确认的写入；群聊最大角色/消息数通过现有固定 catalog 版本更新。共享产品 UI 直接提供消息修改/删除确认与群聊设置，不使用旧 storage。

验证：Vue 13/13、typecheck/lint、native 165/165、真实 SDK product app/test 实编成功，canonical 资产和签名核对。实际 product runtime 增加已迁移、改密、导入角色卡之后的消息更新/群聊限制、不同 PID 冷读同一 ID 和 revision；尚未执行。App 3812d2d37cecfb4853ed1ff0103dd9bd9467d8349ce749a8da5061397fb12f1c；test 7457e511f9d691eec7e3c82008490a496b70d608185402519e9efd933115d3bc。真实配置模型未调用；生活授权及自主、记忆/事件、正式 portable 路径及代表性 ARM 仍待。P7 NO-GO。
