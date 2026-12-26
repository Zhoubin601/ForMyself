# P7 应用自身旧库迁移、正式 HEAD 与启用候选（2026-12-26）

普通 product integration 复用已有实际旧源读取、M5 domain importer、固定 catalog、分块 transport、逐消息/归档/生存数据校验。应用 own APK canonical assets 与原生普通 Auth，不要求签名测试 companion。实际 product staging root 与 HMAC candidate format 区别签名验收；明确 native 认证分三步：封存候选、另一次原生确认发布、独立原生确认并核验原始源/复制目标后启用。发布使用正常 M6 control 别名和真实 FINALIZED genesis，authenticated digest 绑定实际 source/auth/installation/generation/dataset/envelope，持久 sentinel 正确启用前禁止实际 writer。源归档和密码库原文不删除、不覆盖、不回退旧 writer；失败时保持待核验状态。Native product 读取支持 M5 数据版本1/2（保留同一 session dataset 版本）。内部产品迁移目标最多100000条、2500个归档页，保留既有2MiB逐文件/帧协议边界，长任务采用 product 单独 deadline；签名原有200条/10页/180秒不放宽。10万条实际产品运行尚未验证，不是容量通过。

- Node scoped 初次16/17：原签名 bounds 静态断言未匹配分支表达式；保持原签名 bounds 显式独立分支，既有17/17 PASS。Vue25/25、ESLint、typecheck、Vite/Cap sync通过。首次 Android instrumentation 编译有4个测试 harness Java API/import 错误，改用 Android 支持的 Files.write/readAllBytes 和 Context import，实际 product app + instrumentation 实编，native165/165。
- 实际 product debug SHA256 `d4162085960963e9b7cc6c7520458928f2719e0cc914105b8eb530e3ae1fe516`；product test APK `918516cbbe5d14e859916cccacf2b6e23cb0ef73e333d388f0cd7aa792da789b`，签名证书 `81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2`。Canonical app assets 一致，产品 APK 无夹具；test APK 仅1份105条旧源合成输入 fixture，不作为任何 app业务权限或 asset来源。当前普通公开 unsigned release 与 signed regression 待下一整合实编。
- 同一个 actual product CI lane 增加一次旧源105条原生 UI 封存/发布/启用，独立冷进程核对实际 SQLCipher 数据集、完整条数、旧归档哈希和密码库原文。实际 instrumentation 已编译，CI队列尚无运行结果。

正式产品改密、便携备份恢复、完整业务一致性与 ARM N-03 生产参数仍未通过；公开发行保持关闭。P7 NO-GO。
