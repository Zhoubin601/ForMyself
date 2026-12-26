# P7 Android 产品原文摘要和 L3 候选整理接入

实际共享产品会话新增用户显式“用已配置 AI 整理摘要/提取候选记忆”。Native 已有 organizer task/lease/typed prompt、持久 pending、dispatch receipt、结果 settlement、commit/outcome 与独立原文/权限检查继续复用。产品仅 SUMMARY、SUMMARY_AUTO、MEMORY 路由使用真实当前配置 provider；当前 UI 仅显式 SUMMARY/MEMORY。没有 renderer prompt、密钥、时钟、usage 或模型响应权威；真实 native 物理响应独立核验并记录实际用量，失败保持原文，未确认不重发。原 signed fixture 路径保持隔离，未触发真实模型或真实资料于本次开发。

验证：Vue13/13、Node51/51、typecheck/lint、native165/165、真实 product 双 APK 实编，canonical/签名核验。App 6511c70f7a655710506da50eb7801b6359bc07b96494a0cfc19bd980b4675565；test 87042404b639d4617bdaa2e384f89b21e66c94ca3f223ad66e88f9b833a6e593。实际 product CI 增加合成迁移库无 provider 时整理拒绝/原文及 usage 总数保留，尚未运行。候选记忆审核和事件历史更正、自动正向社会互动/通知、真实产品备份恢复及代表性 ARM N-03 仍待。P7 NO-GO。
