# P7 Android 正式内部产品生活角色授权、活动配置、用量与事件查询

实际应用内 native product worker 接入七个生活模块的角色绑定、独立 read/remember/share 授权、世界与角色活动开关、每日场数/补算上限/静默时间/自由度/交流方式以及安装与数据集用量统计。采用既有固定 catalog 事务/版本校验及读取核对，普通产品 release 仍关闭。实际共享产品视图提供上述设置；角色日程 CRUD 与普通/上帝活动查询的固定 native 命令也进入 product worker，尚需完整用户 UI 和运行验收。不擅自开始自主运行、发送模型或通知；本次只接入用户明确操作的设置和读取。

验证：Vue 14/14（包括 native binding 与独立开关版本/读回 DTO），typecheck/lint 通过，native165/165，真实 product app 与 companion 实编、canonical 资产相同及签名确认。App afa5e274b359d238edf2328a6a78ae9b39e7d98e0ec3101af13e39da084377a3；test 319ff3cec8fb7135467923dfccbb3f518c25043bbca2dcacf759e1ac77b59dc2。既有真实 product CI 增加已迁移/改密后的角色授权和零场世界活动策略独立重开核对；尚未取得实际 Android runtime 结果。仍需完成生活 AI 原生 provider、自治/历史/记忆、正式便携备份恢复与 ARM N-03，P7 NO-GO。
