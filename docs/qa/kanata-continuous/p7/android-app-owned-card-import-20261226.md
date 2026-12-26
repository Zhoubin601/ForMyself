# P7 Android 正式内部产品原生角色卡导入

实际产品入口已接通：在当前会话锁定后原生认证，授权系统 DocumentsUI 选择本地 JSON/PNG 角色卡，再次认证当前主密码，锁内对比 picker 前 HEAD 与 DB hash，采用既有应用自有角色卡解析器、固定 SQL catalog 事务保存。没有 renderer 文件路径、密码或 SQL 输入；签名演练路径及其专用文件名限制保持。产品允许符合长度、扩展名和 MIME 限定的普通文件名；现阶段仅已核对的系统 Downloads provider。单次授权不可重放，取消、错密、失效、数据库发生变化均保持拒绝。

产品 UI 显示导入按钮并在操作完成后要求重新解锁，加入角色/群聊使用前一提交真实目录。既有实际 product Android CI 增加合成 JSON 从系统选择器导入、两次密码认证、独立冷进程角色读取；未实际运行，不能作为签核证据。

验证：Vue 26/26、typecheck 通过、lint 0 error（既有模板空格 warning），真实 Android product native 165/165 和 product app/companion APK 实编、canonical 资产比对、签名验证。App 4840f65d7f49db5c0fb4846d420220fbd6fb0bd703a8eb67ae58be0295d6a587；test 948e5febb6aff3cc1b8fdefe497c059cf60fe9e03b96a3dffee02cf15874d704。正式 P7 NO-GO，下一步完整消息/群聊、角色与生活功能、便携备份恢复和统一 Android/代表性设备验收。
