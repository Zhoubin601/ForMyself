# KANATA M6 FINAL ACCEPTANCE REPORT

**M6 CLOSED** · 2026-12-09 · GPT-6.2 High 第五轮独立签核 · 剩余合同阻断：0

- 仓库与分支：`Zhoubin601/ForMyself` / `m6/fr-01-remediation`
- 最终实现：[5b02562a3936de0791ed94dfab6176ea8315ed3c](https://github.com/Zhoubin601/ForMyself/commit/5b02562a3936de0791ed94dfab6176ea8315ed3c)，文件树 `5e14641dda7c5257e698da7b7f25b538f47178da`。与 Codex 本地验证提交 `80c67adf7336e4b3e99c85fe3b7f55f8749026d2` 同父同树，仅提交元数据不同。
- 权威同 SHA 证据：[Quality 48256081511](https://github.com/Zhoubin601/ForMyself/actions/runs/48256081511) 6/6；五份 ZIP 已逐一校验 GitHub SHA-256、ZIP CRC 与原始 JUnit。
- [独立签核对话](https://chatgpt.com/g/g-p-6afffbb538a081918b58e6365cca1377-kanatashen-he-yu-kai-fa/c/6b0d0ab2-797c-83ec-aee9-7a7691a1101d)（第五轮，审核回复 `617b119c-38b3-4bd3-9db4-0cd1e1e887d1`） · [机器证据](m6-final-evidence.json) · [前次归档](https://github.com/Zhoubin601/ForMyself/commit/53287be6e5ee5e2165cd8719114aa1690e3c4417)（仅历史，不作当前同 SHA 证据）。

| 阶段 | 终审 |
|---|---|
| M6-00 设计冻结 | PASS |
| M6-01 便携加密备份 | PASS |
| M6-02 SQLCipher 一致性导出 | PASS |
| M6-03 隔离恢复、写入屏障 | PASS |
| M6-04 主密码及同 DEK 的本机 KEK 轮换 | PASS |
| M6-05 故障、兼容性与发行隔离 | PASS |
| M6-FR-01 最终整改 | PASS，R3-01 维持已过 |

## 两项独立复验

1. **旧版 Native 隔离 PASS。** 未完成的合成轮换由受认证的 v2 head 隔离；旧 R1 读取器拒绝它。新版接管已存在的候选状态时保留事务身份和已确定恢复方向。完整清理持久化后，才原子恢复旧版可读的 v1 head。安装记录、不可变事务记录、KPB1 v1 和 Schema 未因本次授权改变。
2. **Native 清理确认 PASS。** Native 清理成功并持久化才认可 Native 参与者；跨层确认仅限登记的 JS 参与者，不能接管所有权。精确校验事务身份与状态；部分失败、重启和持久化故障保持写入阻断。合法恢复与幂等通过。

## 本提交实测

| 作业 | 结果 | 原始工件 ID |
|---|---|---|
| Web | Node 827/827、Vitest 500/500，含 FR-01 13/13 | CI 日志 |
| Android | 14 PASS / 1 既有 Skip，Playwright WebView 通过 | 16260894650 |
| API 24 Native | 55/55 | 16260703664 |
| API 25 Native | 55/55 | 16260344245 |
| API 33 Synthetic | 98/98；Synthetic Release 按预期被阻断 | 16261593464 |
| API 34 Synthetic | 98/98；Synthetic Release 按预期被阻断 | 16263267673 |

Native 100k 改密最大 46.091 秒。全链路 100k 改密最大 53.017 秒（含独立读回 53.274 秒）；Android 最大记录峰值 326,632 KiB，WebView 渲染进程最大记录峰值 221,512 KiB，低于 120 秒、512 MiB、768 MiB。Same-DEK 与数据库摘要守恒。M6-05 的兼容性、KDF、OS Backup 与隔离回归在本轮再次通过。

## 保留的限制

- API 24/25 只验证 Native，完整的 WebView/Bridge 由 33/34 覆盖；普通 Android 保留 `TodoWidgetHarness#launcherFixture` 跳过。
- 物理断电未测试；保留进程强停和 I/O 故障注入证据。Git 历史没有 `FULL_BACKUP_VERSION=4` fixture。
- 旧 R1 隔离依据其真实解析源码和新版实际落盘回归；本轮没有安装旧 APK 动态降级，也没有独立重编译。硬化版首次成功接管前，早期合成候选的未清理 v1 记录不能被追溯保护；不应直接降级这种未完成候选。
- 本次仅为 M6 关账，不授权生产 SQLite 激活、真实数据迁移、合并或 APK 发布。
