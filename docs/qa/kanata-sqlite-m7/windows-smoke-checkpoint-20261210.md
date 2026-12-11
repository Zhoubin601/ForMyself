# Kanata M7 Android 本机补证阶段检查点索引（2026-12-10）

- 结论状态：**NO-GO**（按用户指令在 1k 冒烟全通后收尾推送；**尚未完成** `1k / 10k / 100k × 5` 独立轮次正式采集与全量 Android 回归，不构成 `READY_FOR_INDEPENDENT_REVIEW`）
- 仓库与分支：`Zhoubin601/ForMyself` / `m6/fr-01-remediation`
- 固定基线提交：`c4424630353c988424ecf962d767fe912af0f6c2`（tree `f73fac4c148479c0a9bbd23387a4b57bd372ed8b`）
- 实际受测候选项说明：本检查点 `m7-smoke-run7` 使用工作树内基线 `c4424630353c988424ecf962d767fe912af0f6c2` 叠加未提交的 QA/AndroidTest 工具代码与临时生成探针构建执行（生产源码 `src/`、`android/app/src/main/`、`docs/qa/kanata-sqlite-m7/run-android-ci.sh` 未修改）；随后本提交将 QA 工具链与本索引文档固定入版本库。如需继续正式五轮压测，应以推送后的最新分支 HEAD 重新全量构建单候选项并重跑完整流程。
- 证据归档包（不入库）：[`20261210-kanata-m7-android-smoke-checkpoint-v1.zip`](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/output/20261210-kanata-m7-android-smoke-checkpoint-v1.zip)
  - 文件数：`315`（包含 `m7-smoke-run1` 至 `m7-smoke-run7` 的元数据、日志、JUnit XML 与逐帧记录；不含 `.apk`、`.db`、`.kpb1` 二进制）
  - 大小：`13024437` 字节
  - SHA-256：`e7392deb8d693208b22ba135e79d8bee6fcc38fdae9a3c0fab39c3a843d85c83`

## 1. 固定目标环境与候选项哈希（`m7-smoke-run7` 实测）

- 宿主与工具链：Windows、`OpenJDK 21.0.11+10-LTS`、`Gradle 8.14.3`、`Node v24.14.1`、`npm 11.11.0`、`Python 3.13.5`
- 隔离 AVD：`KanataM7Synthetic34`（目录 `E:\Android\kanata-m7-avd-5584`，ADB 序列号 `emulator-5584`）
- 模拟器与镜像：Android Emulator `36.5.11.0 (build_id 15261927)`，`WHPX` 已确认，图形后端 `gfxstream`，系统镜像 `system-images/android-34/google_apis/x86_64`（`Pkg.Revision=14`）
- 有效硬件与 Guest 实测：
  - `hardware-qemu.ini`：`hw.ramSize = 2048`、`hw.cpu.ncore = 4`
  - Guest：Android `14` / API `34`、`ABI=x86_64`、指纹 `google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys`
  - `MemTotal: 2021096 kB`（约 `1973.7 MiB`，满足 2048 MiB 区间）
  - `cpu_online: 0-3`、`nproc: 4`、`CLK_TCK: 100`、`su 2000: SU2000_OK`、`pm list packages -3: []`（除合成受测包外无无关第三方应用）
- 单候选项构建产物（`m7-smoke-run7`）：
  - `:app:testDebugUnitTest`：通过（`unitTestPassed: true`）
  - `:app:assembleRelease`（带合成标志）：被阻断（`releaseGuardBlocked: true`）
  - `app-debug.apk` SHA-256：`b9d7bb3048c539dff3ecec5056b4b95d6ee19f6c216a05a2705d3e189ffe3b84`（已与设备 `pm path` 读回 SHA-256 核对一致）
  - `app-debug-androidTest.apk` SHA-256：`4d952c329bde252997751e9d7c81124a860863010ab90b2ac8b52f9217e93992`（已与设备读回核对一致）

> 注：Windows 默认 `core.autocrlf=true` 会将 `docs/qa/kanata-sqlite-m6/fixtures/full-backup/*.json` 检出为 CRLF 导致 `tests/kanataM605CompatAndKdf.test.js` 失败；本工作树已按 LF 重新检出夹具，使 `npm run check` 完整通过。

## 2. 本单新增与调整的 QA/AndroidTest 工具文件

- [KanataM7ProcessProfiler.java](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM7ProcessProfiler.java)：按 `(pid, starttimeTicks)` 分别采集主进程与每个 WebView 隔离 `sandboxed_process*` 渲染进程的 `VmHWM`、`VmRSS`、CPU（`/proc/<pid>/stat`）、启停与退出生命周期、`ART GC` 及 100ms DB/WAL 采样。
- [KanataM7FullCoverageTest.java](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM7FullCoverageTest.java)：第 1–4 组全覆盖 AndroidTest 入口，输出 `M7_FULL_V1=` 带 SHA-256 分片证据帧。
- [full-coverage-probe.mjs](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m7/full-coverage-probe.mjs) 与 [build-full-coverage-probe.mjs](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m7/build-full-coverage-probe.mjs)：真实 Vue/JS 仓储、ChatRuntime、DataMigrator、全量备份及双已填充世界隔离探针与打包器。
- [KanataM6PortableCatalog.java](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m6/syntheticDebug/java/com/yubin/formyself/KanataM6PortableCatalog.java) 与 [KanataM6SyntheticDataset.java](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM6SyntheticDataset.java)：向后兼容新增 `checksumOverrides` 重载，原有调用路径行为零变更，供 `group1Seed` 写入官方 `schema_migrations` 校验和。
- [run_windows_full_m7.py](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m7/run_windows_full_m7.py)、[windows_m7_aggregate.py](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m7/windows_m7_aggregate.py) 与 [test_windows_m7_aggregate.py](file:///d:/2026Autumn%20Semester%20File/GitHub/formyself-app/.worktrees/kanata-m7-android/docs/qa/kanata-sqlite-m7/test_windows_m7_aggregate.py)：Windows 隔离编排器、无损分片聚合门槛校验器及 5 项单元测试。

## 3. 冒烟排障记录（保留首次及中间全部失败）

| 轮次 | 状态 | 主要问题定位与处置 |
| --- | --- | --- |
| `m7-smoke-run1` | 失败 | (1) 上游预编译残留 `tests/fixtures/m7-*.js` 被 ESLint 扫描导致 `npm run check` 失败；(2) `UiAutomation.executeShellCommand` 不经过 `sh -c`，导致 `;` 拼接 `cat /proc/<pid>/stat` 未执行、WebView 渲染进程未检出；(3) `assertWorld2Untouched` 嵌套锁死锁；(4) `batchSize=500` 超出 `MAX_ARCHIVE_PAGE_SIZE=50`；(5) `finally` 掩盖冷读原始异常。 |
| `m7-smoke-run2` | 部分失败 | `npm run check`、`group2_two_worlds`、`group3_backup`、`group3_restore`、`group3_rotation` 与渲染进程跟踪通过；暴露 `group1ColdAndReads` `KANATA_SCHEMA_JOURNAL_MISMATCH`、`events.managedEvents` API 误用、`group2Migrator` 缺少 `pragma_*` 业务查询映射；同时识别出 `.m2qa.test` 进程误并入 `upperBoundSumKiB`。 |
| `m7-smoke-run3` | 部分失败 | `group2_migrator` 通过；暴露 Schema 005 禁止 `UPDATE schema_migrations` 触发器（改为建表直写官方校验和）以及 `characters.getInstance` 应与库内读回基线比对。 |
| `m7-smoke-run4` | 部分失败 | `group1_seed` 与冷读首读通过；暴露 `#app` 与独立探针双 `@vue/reactivity` 实例导致锁屏 `watch` 未触发（同步联动双端 `auth` 解决）及群聊多角色需 `@星野 @白子` 显式触发。 |
| `m7-smoke-run5` | 部分失败 | `group1_cold_and_reads` 通过；暴露 `batch128` 测试时间戳晚于流式写入导致 `recent(50)` 首位排序不一致，及前置 `ActivityScenario` 关闭时渲染进程退出竞态。 |
| `m7-smoke-run6` | 8/9 通过 | `group2Writes` 推进至 `revoke`，暴露生产撤回接口为 `openRevocation + confirmRevocation` 两阶段。 |
| `m7-smoke-run7` | **9/9 全通（仅 1k 冒烟）** | `group1_seed`、`group1_cold_and_reads`、`group2_writes`、`group2_migrator`、`group2_two_worlds`、`group3_backup`、`group3_restore`、`group3_rotation` 及 `KanataM5CipherTest` 全部 `ok=True`（注意：冒烟轮次 `round=0` 不计入正式五轮）。 |

## 4. `m7-smoke-run7`（`1k, round=0`）实测摘要（仅供冒烟对照，不替代正式五轮）

- 第 1 组：独立进程冷启动（`seedPid=25370` != `coldPid=25586`，宿主已 `force-stop`），冷启动至可读总壁钟 `4193 ms`（`unlockAndFirstReadMs=1069 ms`）；同进程热恢复（`warmPid=25586`）`1280 ms`；`recent50Reopen=781.9 ms` / `recent50Warm=95.1 ms`、`older50Reopen=651.5 ms` / `older50Warm=118.0 ms`、`locate50Reopen=745.9 ms` / `locate50Warm=134.8 ms`、`scopeCountAndIsolation=399.5 ms`、`memorySourceLookup=320.8 ms`、`indexedSearchRecent=595.3 ms`、`indexedSearchDeep=730.2 ms`（全部经 `EXPLAIN QUERY PLAN` 命中索引且无 `TEMP B-TREE`）；主进程峰值 `298700 KiB`（`291.7 MiB`），WebView 渲染单 PID 峰值 `234900 KiB`（`229.4 MiB`）。
- 第 2 组：`singleInsertRepo=53.5 ms`、`streamSegmentedRepo=1484.8 ms`、`groupMultiSpeakerRepo=1629.2 ms`（2 角色 4 条）、`batch128RepositoryCommit=2422.4 ms`（1 事务 128 条）、`ordinaryEventsRepo=1175.6 ms`（`move`/`support`/`rest`/`conflict`/`revoke` 全通且均经重开读回与 World 2 隔离校验）、`editDeleteDependentsRepo=478.1 ms`（联动验证 `reply:stopped`/`memory:stale`/`event:needsReview`/`effect:rebuilt`/`audit:redacted`）、`batchImportMigratorRepo=12971.3 ms`（50 表校验通过，147 事务）、`twoPopulatedWorldsIsolation=511.1 ms`（World 2 保持 1001 条不变）；各场景主进程峰值 `275388–278228 KiB`，渲染单 PID 峰值 `211012–211288 KiB`。
- 第 3 组：App 协调器全量备份 `4073.6 ms`（含本地导出 `129.1 ms` + `.kpb1` 导出 `3944.5 ms`，读回复核 `4637 ms`；主进程 `309608 KiB`、渲染单 PID `234296 KiB`）；Settings UI 到 `RestoreCoordinator` 完整恢复 `17100.2 ms`（含阶段导入/切换/重开读回；主进程 `258168 KiB`、渲染单 PID `168788 KiB`）；完整改密与重开复核 `25127.1 ms`（旧密在 JS 与 Native 均被拒，DEK 指纹与逻辑校验和不变；主进程 `254528 KiB`、渲染单 PID `185948 KiB`）。

## 5. 未完成项（后续继续补齐可终审所需项目）

1. 按同一锁定最终提交 SHA 全量构建一次，并在 `emulator-5584` 执行 `run_windows_full_m7.py --phase full`：补齐 `1000 / 10000 / 100000` 三档各 **5 个独立有效轮次** 的第 1–4 组实测，产出 P50 / 最近秩 P95（= 5 轮最大值）及逐轮原始值。
2. 在同一候选 APK 上执行全部已有 M5/M6/App/M7-CI 原生及故障注入回归测试套件（`REGRESSION_CLASSES`、3 档 `KanataM7WriteCapacityTest` 与 `KanataM7RepositoryCapacityTest`）。
3. 使用 `windows_m7_aggregate.py` 生成最终定量门槛核验报告与复算表，完成两轮自检并归档推送，由独立 GPT Chat 执行终审。
