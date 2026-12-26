# P7 Android 应用自身改密接入候选（2026-12-26）

不是签核。正式内部产品构建现在可从原生 Settings 发起改密；复用 M6 持久化 GATE → PREPARED → DECISION → FINALIZED/cleanup 和现有 Auth/Vault/SQLCipher 凭据处理，不调用旧 Web 存储、不使用测试伴侣授予 product authority。

- 活动会话撤销、原生主密码认证、SQLite 与持久写入双门排空，冻结 DB/envelope/HEAD 与旧凭据绑定后才进入 GATE。旧密码不通过不进入事务。
- 原生新密码双确认；复制既有加密库并 rewrap，核验新旧 KEK 与源 DB 摘要；已决方向不可逆置。未决事务独立重启后要求旧密码回退，已决事务用对应密码继续，并在 Auth/Vault 与选择世代核验后才清理与重新允许读取。主密码不经过 WebView。
- 原有签名演练身份保持；额外 product authority 仅显式内部 debug，公开发行仍不注册产品写入权限。没有真实用户密码或数据操作。
- 同一既有 Android product UI CI 增加迁移后改密、错旧密码拒绝、正确新密码以及独立冷进程 Auth/Vault/SQLite 105 条读回和原始旧源哈希核对。此运行尚未取得结果；不能认定改密/中断恢复实际 Android 已通过。
- 验证：Node 58/58；Vue 5 套件 89/89；类型检查通过；ESLint 0 error、4 个已有模板空格 warning；真实 Android SDK product app/test 实编与 native 165/165；APK canonical 资产核对成功，product companion 仅包含 synthetic 105 fixture。普通 signed 及默认 release 完整回归另行进行。
- Product app SHA256: 57a4fe16d4dec9d4ef3106b66f965eedf5a427035c7dc7acd58a30753c4d64c0
- Product test SHA256: db1768236d097df8dde694714d0c1579809790f97f5a49c12a6cc6fbb650bceb
- 仍需实际运行证据、正式便携备份/恢复接入（KPB1 production profile 0x0001 仍未批准，N-03 代表性 ARM 未通过）、全部正式业务场景与统一冻结验收。P7 NO-GO，Kanata 不并入 main。
