# P7 Android 产品候选记忆与因果历史审核

实际 product native host 接入既有 L3 候选记忆的列表/分页、冲突预览、明确采用或舍弃、提交后只读核验；上帝视角候选事件确认，历史撤销和更正的完整影响预览/因果后继分页，明确处理不确定关系后才提交。使用现有逐页 opaque native ticket、精确 revision/current owner、固定 catalog 与事务，不向 renderer 授予自由 SQL；原始消息与来源保留。不确定写入不自动重发，切换会话/锁定/退出清除当前审核。

实际共享产品 UI 提供上述直接功能。验证：Vue23/23、Node57/57、typecheck、lint 0 error、native165/165、真实 product 双 APK 实编及 canonical/签名核对。App 7f0dcd94be827c8bed688bec370d2e8b52137fc5a2de4ec82b62d1ca2c4f98cb；test 8aa54691caf11cbb42cc07553df1797feb9b73227f3e17118490a3c4f58d4958。现有真实 product CI 增加合成迁移事件更正与独立冷进程精确根事件 revision/撤销确认，未运行。实际角色记忆生成、采用/拒绝正向与完整业务证据仍待，P7 NO-GO。
