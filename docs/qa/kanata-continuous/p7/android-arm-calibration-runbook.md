# P7 Android ARM 真机取证：首轮操作单

状态：**待运行，不是放行**。先跑已有的切实探针，拿到代表设备上的原始证据。等候选组合和补充用例都就绪后，再测正式候选；不能把第一步当作补齐八项。

## 1. 固定同一设备、同一构建

- 用单独授权的代表性 Android ARM64 真机、隔离测试环境和合成数据。记录资源档、SDK、ARM64 主 ABI、WebView、构建 SHA、APK SHA-256、匿名运行号、时间与原始结果。不对外留设备序列号或账户数据。仅凭 ABI 或属性不能证明设备真实或资源档合格，审阅者另查。
- 构建来源用 `Kanata` 明确 SHA 的独立工作副本，例如当前已验证工具的 `1bf82b8e9132706b53bc8380f231044211e1eb41`。这两个 APK 都用于**探针**，不是 P7 普通安装包。用同一构建产物，禁止安装包覆盖已有 QA 包，禁止清数据、卸载普通包或更改真实数据库。
- 使用 Node 22、JDK 21、Android SDK 36 / build-tools 35.0.0 的现有 CI 构建配置。在独立副本执行：

```sh
npm ci
npm run build
npx cap sync android
(cd android && bash ./gradlew --no-daemon -PkanataM2Synthetic=true -PkanataM6Synthetic=true \
  :app:assembleDebug :app:assembleDebugAndroidTest)
```

也可下载 [P7 ARM probe APK handoff](https://github.com/Zhoubin601/ForMyself/actions/workflows/p7-arm-probe-apks.yml) 成功作业的 `p7-arm-probe-apks`，先用附带的源码 SHA、APK 哈希核对，再把 APK 放到下面命令引用的位置。该工件仅完成构建和身份检查，未在设备运行。

产物分别为 `android/app/build/outputs/apk/debug/app-debug.apk` 与
`android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`。
先检查两个 APK 的身份与测试目标，保留 APK 哈希，再下载或转交 APK。下列步骤只面向获准的测试真机，并且必须显式指定测试设备，不使用 adb 默认设备。

## 2. 首轮只运行 N-01 / N-03

以下 Bash 在项目根目录执行，要求已设置 `SERIAL` 为本次获准的测试设备、`ANDROID_SDK_ROOT` 为 SDK 路径。输出目录必须尚不存在。不要上传带序列号的完整 adb 日志；这里只保留两个探针标签的原始记录和本次测试结果。

```bash
set -euo pipefail
: "${SERIAL:?set the approved test device serial locally}"
: "${ANDROID_SDK_ROOT:?set the SDK path}"
app=android/app/build/outputs/apk/debug/app-debug.apk
tests=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
tool="$ANDROID_SDK_ROOT/build-tools/35.0.0/aapt"
package=com.yubin.formyself.m2qa
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
d() { adb -s "$SERIAL" "$@"; }

app_badging=$("$tool" dump badging "$app")
tests_badging=$("$tool" dump badging "$tests")
tests_manifest=$("$tool" dump xmltree "$tests" AndroidManifest.xml)
grep -Fq "package: name='$package'" <<< "$app_badging"
grep -Fq "package: name='$package.test'" <<< "$tests_badging"
grep -Eq 'A: android:targetPackage[^=]*="com\.yubin\.formyself\.m2qa"([[:space:]]|$)' <<< "$tests_manifest"
test "$(d shell getprop ro.product.cpu.abi | tr -d '\r')" = arm64-v8a
test "$(d shell getprop ro.kernel.qemu | tr -d '\r')" != 1
list=$(d shell pm list packages "$package" | tr -d '\r')
test -z "$list" # 不覆盖设备上已有的任何同名前缀 QA 包
out=p7-arm-probe-output
mkdir "$out"
git rev-parse HEAD > "$out/source-sha.txt"
sha256sum "$app" "$tests" > "$out/apk-sha256.txt"
d install "$app" | tee "$out/install-app.txt"
d install -t "$tests" | tee "$out/install-test.txt"
d logcat -v raw -T 1 -s KanataM6N01:I KanataM6N03:I '*:S' > "$out/probe-log.txt" &
log_pid=$!
trap 'kill "$log_pid" 2>/dev/null || true; wait "$log_pid" 2>/dev/null || true' EXIT
classes=com.yubin.formyself.KanataM6N01CryptoProbeTest,com.yubin.formyself.KanataM6N03BoundedMemoryTest
d shell am instrument -w -r -e class "$classes" "$runner" | tee "$out/instrumentation.txt"
grep -Eq 'OK \(4 tests\)' "$out/instrumentation.txt"
for key in ENV_AND_PROVIDERS PERF_AND_CANCEL F08_STD_VECTORS_AND_WIPE N03_LONG_FIELDS_AND_BOUNDED_MEMORY N03_BRIDGE_AND_WEBVIEW; do
  grep -Eq "^${key}=" "$out/probe-log.txt" || { echo "Missing record: $key" >&2; exit 1; }
done
```

签收经人工核对的两份原始报告：N-01 是 600k 的冷／热／取消测量；N-03 使用合成 profile，历史 `appPlusWebViewVm*` 只代表被采样进程，不是 WebView renderer 或总内存。若缺任一记录、不是 4 项通过、桥接失败或部署身份不符，报告实际失败，不改判。

### Windows 的三步检查

固定工件：[p7-arm-probe-apks.zip](https://github.com/Zhoubin601/ForMyself/actions/runs/50041991539/artifacts/17109556957)。[Windows 脚本](./run-arm-probes-windows.ps1) 固定源码、ZIP 和两份 APK 的 SHA-256。不要手动解压后绕过整包校验，也不要把 ADB 序列号或包含序列号的错误日志放进 Chat、邮件或 GitHub。

1. 先离线执行 `./run-arm-probes-windows.ps1 -ArtifactZip <ZIP路径> -EvidenceDirectory <新目录>`，这一步不会调用 ADB。
2. 先用 `Get-Command adb.exe -CommandType Application` 和 `adb version` 确认 PATH 解析到你认可的 Android SDK `platform-tools`；找不到则先在本机配置路径，不联网、不自动装 SDK。设备和电脑获得分别授权后，插线并由设备操作者确认 **仅这台电脑** 的 USB 调试提示。用新的输出目录，追加 `-CheckDevice -Serial <本地显示的测试设备标识>`。ARM64、系统版本或包冲突有问题就停，不装、不覆盖。
3. 第二步通过后才用新的输出目录换成 `-Run -Serial <本地标识>`。它仅在隔离 QA 包里运行这两个类；四项和五种原始记录齐全才报本次成功。12 分钟仍未结束会标记未完成并只停止该次隔离 App。不自动重跑、不卸载、不清数据。测试完由设备操作者决定是否关闭 USB 调试和移除隔离包。`*.local.txt` 不属于上传证据。

如第二个 APK 安装失败或连接中断，第一包可能保留；再次运行会按原规则拒绝已有 QA 包。保留本次证据目录，不自动重跑或清理。只由获准的设备操作者用 `adb -s <本地标识> shell pm list packages com.yubin.formyself.m2qa` 核对；在确认可丢弃这些隔离合成数据并另行批准后，才可手动移除准确出现的 `com.yubin.formyself.m2qa.test`、`com.yubin.formyself.m2qa` 两个 QA 包。不得清数据、覆盖 APK、移除 `com.yubin.formyself` 或其他包。重新通过 `-CheckDevice` 并使用新证据目录后才重试；发现不明包或不愿清理则停止，不绕过检测。

Windows CI 另用模拟 `adb.exe` 演练无安装预检、第二包失败后的拒绝和四项五记录成功路径。这是主机脚本演练，不连接设备，不是 ARM 真机证据；真正的设备预检和测试仍要在获准真机执行。

真机运行完毕后，不修改两份原始日志。可在任意装有 Node 22 的机器离线核对其中是否只有一轮四项通过的记录和五种不重复、可解析的探针数据：

```sh
node docs/qa/kanata-continuous/p7/verify-arm-first-probes.mjs <Windows证据目录>
```

检查只输出固定字段名和两份原始文件的 SHA-256，不输出探针内容。不得拿这一结果替代设备来源、同一测量条件、补充证据或发布批准。文件检查无需再次连接真机。

### 单项超时时的定位（不纳入签核）

[隔离诊断工件](https://github.com/Zhoubin601/ForMyself/actions/runs/50279000053/artifacts/17218243480) 源码 `a939a112388eb61bd1c202fafc100c955d8c5012`，工件 ZIP 摘要 `2930d66e70b2ca0346fc910be125d4b4f0be431c20fbad4e4ad3033ef4a9fe36`。此构建只补阶段标记，和上文 Windows 正式首轮脚本固定的是不同工件；不能把新工件送入旧固定脚本、跳过校验或把部分结果报为通过。重新连接或替换已装的两个隔离包需按本轮范围另行授权；本节不触发设备操作。

| 探针 | 阶段标记 | 能说明什么 |
| --- | --- | --- |
| N-01 | `ZERO_ALLOC_600K_COLD` → `ZERO_ALLOC_600K_COLD_RETURNED` → `FIRST_VECTOR` | 第一条只有开始；第二条才证明冷 KDF 调用返回；第三条也不是向量测试通过。 |
| N-03 | `OPEN_SYNTHETIC_SQLCIPHER` → `SYNTHETIC_SQLCIPHER_OPENED` → `SYNTHETIC_SCHEMA_READY` → `SYNTHETIC_INSERT_BEGIN` → `SYNTHETIC_INSERT_COMMITTED` | 分清开库、建表和插入是否返回；插入返回不等于长字段、内存或 WebView 判定通过。 |

如果安排短诊断，只跑一个能区分阶段的单项，时间上限与结束处理事先定好；只保留该次标签、退出状态和构建标识。不能从最后一个开始标记推断是死锁、设备故障或性能门槛不达标。没有明确新假设时，不在同一设备反复运行相同包。

## 3. 第一轮以外还需补什么

| 候选证据 | 现有证据能重用到哪 | 正式候选仍缺 |
| --- | --- | --- |
| 边界与 +1、最坏合法业务行 | N-03 已测合成长字段及分配前拒绝 | 同一经审阅的候选各上限、合法最坏行和越界拒绝的实测 |
| 暂存核对与重开 | 隔离回归已实测 50 表及重启读回 | 同候选包、同代表真机上的绑定、校验与读回 |
| 低空间、高 WAL、短读 | 已有隔离引擎及有界读取路径，不能当作本次测量 | 分开记录准确证据，验证失败不发布新库 |
| 候选 KDF 与取消 | N-01 已有 Android 实现及 600k 探针 | 核实与实际候选完全一致；不一致则补测，不外推时间 |
| App 与 renderer 内存 | 过去有局部进程采样，不能互相代替 | 在同一候选操作期间分别量峰值并记录采样边界 |

取得八份原始补充文件后，按[校准工具说明](../../kanata-sqlite-m6/calibration/README.md)组装同一次候选的材料并复核哈希；工具通过仍需人工验证来源、参数、判定和真机代表性。直到独立审阅通过，`0x0001` 保持拒绝。普通安装包活动库恢复与改密另有正式验收项，不属于探针成功的结论。

## 2026-12-21：N‑03 云端 ARM64 转译对照

[云端对照](https://github.com/Zhoubin601/ForMyself/actions/runs/50803751442/job/156784991348) 使用 `5c863b2` 的隔离 APK 对（构建产物 ID `17439132752`）。宿主和 Android 14 模拟器仍是 x86_64；通过系统原生转译安装 ARM64 版本，并从系统包记录确认 `primaryCpuAbi=arm64-v8a`。未使用实体设备。

实际用例 `probeCursorWindowLongFieldsAndPreAllocRejection` 通过（48.871 秒为整条云端用例耗时，不是导入性能门槛）。已单独校验诊断产物 ID `17440245110` 和 APK 对的摘要。一次导入的固定标记从输入读取、包头、打开导入封装的开始与返回，依序走到暂存事务提交和最终目标库读回。报告仅记诊断，不生成校准回执。

此前 iQOO 的最后可见阶段是包头已验收；当时的测试包没有打开封装的开始/返回标记，因此不能判定是进入该调用前停滞还是未从调用返回。云端转译未复现这一现象，也不能排除设备系统、原生运行环境或测试执行差异。正式 ARM 仍未通过。

仅在设备持有人主动提供并明确允许使用后，运行一次同口径 N‑03。先核对 APK 对与隔离包名、收集固定阶段时间；如再次停滞，先确认最后阶段和进程是否还有推进，保留证据，不靠延长时限或重复跑判为通过。以同一次运行的暂存提交、实际目标库读回与仪器用例通过共同作为功能证据。

## 2026-12-26：把包头后的 KDF／HKDF 间隙进一步拆开（诊断，不是签核）

源码复核：旧真机最后 IMPORT_HEADER_ACCEPTED 与 IMPORT_ENVELOPE_OPEN_BEGIN 之间实际包含 600,000 次合成 profile PBKDF2（既有 zero-allocation 实现）及 wrap-key HKDF。旧日志无法区分到底哪个调用前后停滞。新版仅在专用 N-03 测试注册观测，不改变算法、参数、认证、取消、内存或超时门槛：

- IMPORT_KDF_BEGIN，固定第 131072、262144、393216、524288 次的 Q1–Q4，IMPORT_KDF_RETURNED；
- IMPORT_WRAP_KEY_BEGIN / RETURNED，然后原 envelope 开始/返回、暂存及读回。
- 只记录固定阶段、合成迭代数、单调 wall 与当前线程 CPU 毫秒（不可得则 -1），不记录密码、盐、密钥、header 内容或真实数据，诊断报告不输出 PID/TID。线程 CPU 与 wall 是定位线索，不是故障根因或性能验收。
- v2 trace 解析按同一进程及线程分组，正常/部分/重复/交错/跨进程及跨线程不拼接；保留最后阶段和已观测 checkpoint。ARM64 转译 CI 需一次完整顺序、完整计时与原始仪器通过；旧报告保持原结论，不重新签核。

主机独立 KDF 观察测试使用原 600k 实现，与无观察以及 JCE 结果一致；四个阶段（585 个原有 1024 回调）、中途取消及输出全零验证通过。此结果仅云端 Java，不证明 iQOO 或 ARM 性能，更不能开放 0x0001。新的真机诊断需要用户另行主动开放；没有实际设备，保持真机 N-03 未通过。

## 2026-12-26 17:46 CST：最新同源码隔离 APK 已准备（未使用用户真机）

源码 Kanata d939ba65d6239d9cddbdd5bffa0038160df5c9e5。云端本地实际构建 M2+M6 隔离主包与测试包，核对真实包标识、instrumentation target、arm64-v8a、同证书以及 N-03 单项方法和 KDF/HKDF 阶段标记。没有安装、连接或运行物理设备。

| 工件 | SHA-256 |
| --- | --- |
| app-debug.apk | 68de11b4f2e1d9d4e7a8867d3b44f36c2d87f0b5c11de60b0812a894398f45b3 |
| app-debug-androidTest.apk | 78cd2e38f909be360b809c9fc95dcd18fc4e58d11ae6da3930dcb57e2033bc94 |
| kanata-n03-d939ba6-arm-probe.zip（含身份核对与两包 SHA） | 42912c15704245328a52d6d906a551b80aa464e1496e26eb3027a0cc1582e31b |

两包证书 SHA-256 均为 81e2d835a2af81de8e32959c5fb821063a2ff82a38da30a88ebcbac5836dd1e2。主包 com.yubin.formyself.m2qa，测试包 com.yubin.formyself.m2qa.test，测试目标仅主隔离包。禁止使用此对 APK 覆盖普通 com.yubin.formyself。若已有不同签名隔离包，没有新一轮明确卸载/重装授权则不得替换。

下次用户主动开放设备并授权相应范围后，只执行约定单项：
com.yubin.formyself.KanataM6N03BoundedMemoryTest#probeCursorWindowLongFieldsAndPreAllocRejection
保留 threadtime 原始固定标记（同一 PID/TID），使用 n03_import_trace.py v2 校验同次输入、KDF Q1-Q4/返回、wrap-key、envelope、暂存事务、最终目标读回及仪器通过。不可把局部进展或云端主机 parity 当成 N-03 真机通过；同一设备无新假设不盲重跑。代表真机与独立审阅批准完整参数之后才可登记 0x0001。
