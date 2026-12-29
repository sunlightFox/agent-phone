# Chrome10 Native Crash Diagnosis

范围是 `dev` 5955234 / final9 `vc9/0.1.8` 的隔离副本。没有小米 14 真机，本文不把 Chrome 手动前台、`browser_open` 或页面点击写成已通过。

## 1. 根因结论

### 已证实的源码差异

1. **共享库元数据和 split 是高风险差异，修复前只保证了 dex 补入。** 旧容器 v107 的克隆说明把 `sharedLibraryFiles` 被覆盖、split 未显式注入、克隆 ABI 被 base-only 扫描列为已知缺陷（`/home/hatch/workspace/agent-container-v02/work/src-v107/app/src/main/java/com/lucian/agentcontainer/harness/CloneNativePlan.java:13-24`）。当前 `PackageManagerCompat` 重新同步共享库、split 名称、split source/public dirs 和 nativeLibraryDir（`engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/PackageManagerCompat.java:299-350`），并扫描 base 加全部 split ABI（`.../PackageManagerCompat.java:353-387`）。这是可核查的代码差异，但没有真机栈证明它就是本次 SIGSEGV 的触发点。
2. **当前实现已同时补 dex 和 native search path。** `SharedLibraryLogic.nativeLibraryPaths` 保留应用 nativeLibraryDir，并生成共享 APK 的 `lib/<abi>`、ABI 目录和 zip 候选（`engine/bcore/src/main/java/top/niunaijun/blackbox/utils/SharedLibraryLogic.java:131-165`）。bind 阶段在 guest Application 和 Chrome native 初始化前调用 dex/native 补入（`engine/bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java:712-720`）。这修复了 final9 只 addDexPath 时的机制缺口，实际 `libchrome.so` 是否从 base、split 或 trichrome zip 成功加载仍需真机日志确认。
3. **sandboxed/privileged 子进程的 Agent 和落盘 IO 已按旧路径关闭。** 旧容器的通用策略要求 `:sandboxed_processN` / `:privileged_processN` 不启动 Agent，因为 seccomp 后的周期文件 IO 会触发 SIGSYS（`/home/hatch/workspace/agent-container-v02/work/src-v107/app/src/main/java/com/lucian/agentcontainer/agent/AgentProcessPolicy.java:3-40`）。当前 `GuestActivityEvidence` 在 child 进程直接跳过 Agent（`engine/bcore/src/main/java/top/niunaijun/blackbox/app/GuestActivityEvidence.java:76-114`），Java 异常处理也只向 logcat 记录 child 崩溃（`engine/bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java:238-267`）。这不能解释已转述的主进程崩溃，但排除了 child Agent 作为同一机制的继续注入。
4. **native crash 的发现链已从“只有 Java 异常”扩展到受界限的 exit evidence。** 主进程 bind 时记录 source/split/shared/nativeLibraryDir、classloader 和 Chrome/trichrome `/proc/<pid>/maps` 行（`engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/GuestNativeCrashDiagnostics.java:33-50`）。binder death 后在 400、900、1800 ms 查询 `ApplicationExitInfo`，优先 raw ActivityManager binder，失败才走 public wrapper（`.../GuestNativeCrashDiagnostics.java:52-115`）。结果写入 reason、status、importance、PSS/RSS、timestamp、description、signal、crash thread、lib offset、lib frame 和有界 trace（`.../GuestNativeCrashDiagnostics.java:130-179`）。

### 高度嫌疑，尚未证实

1. **共享 APK 的 native namespace 仍是首要嫌疑。** 之前只有 `sharedLibraryFiles` 加 dex 的证据，不能证明 `DexPathList.nativeLibraryPathElements` 含 trichrome。当前反射优先调用 `addNativePath`，传入目录和 APK zip 候选（`BActivityThread.java:390-413`），失败时再改 `nativeLibraryDirectories`（`.../BActivityThread.java:415-457`）。如果目标 ROM 的 hidden API 或 classloader 实现拒绝反射，日志会有 `stage=shared_lib_native_failed`，但只有真机才能确认 Chrome 实际加载路径和失败点。
2. **IOCore 的 guest 数据目录和 cmdline 重定向可能改变 Chrome 的 native 观察结果。** 当前规则把 `/data/data/<guest>/lib`、数据目录和 `/proc/self/cmdline` 重定向到 guest 路径（`engine/bcore/src/main/java/top/niunaijun/blackbox/core/IOCore.java:107-181`）。旧容器同样使用这组规则（`/home/hatch/workspace/agent-container-v02/work/src-v107/Bcore/src/main/java/top/niunaijun/blackbox/core/IOCore.java:107-181`），所以它是需要真机验证的共同风险，不是 final9 已证实回归。`cmdline` 文件由 `BProcessManagerService.createProc` 写入 guest processName（`engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/BProcessManagerService.java:442-455`），必须用 tombstone 或 `/proc` 证实 Chrome native 看到的 process type。
3. **Chrome 主进程仍会看到整套 Java service hooks。** 当前 BAppClient attach 即调用 `HookManager.init()`（`engine/bcore/src/main/java/top/niunaijun/blackbox/BlackBoxCore.java:206-219`），其中包括 Activity、Package、Window、ClassLoader、FileSystem 等代理（`engine/bcore/src/main/java/top/niunaijun/blackbox/fake/hook/HookManager.java:97-199`）。旧容器也在 BAppClient attach 后初始化 HookManager（`/home/hatch/workspace/agent-container-v02/work/src-v107/Bcore/src/main/java/top/niunaijun/blackbox/BlackBoxCore.java:860-875,960-963`），没有证据表明这是 final9 新增回归。本 lane 没有为 Chrome 主进程发明包名特判。

### 已排除或不能归因的说法

1. **“现有 C++ 已经 PLT hook 了 Chrome 的 `open`/`dlopen`/`mmap`”没有源码证据。** `NativeCore.enableIO` 调用 `nativeHook`，其内容只有 UnixFileSystem JNI、FileSystem 符号解析、Binder JNI 和 DexFile JNI（`engine/bcore/src/main/cpp/BoxCore.cpp:73-108`）。`FileSystemHook::init` 只解析 libc 的 `open/open64` 地址，没有 Dobby/PLT 安装（`engine/bcore/src/main/cpp/Hook/FileSystemHook.cpp:66-95`），`RuntimeHook::init` 仅定义且没有被 `nativeHook` 调用（`engine/bcore/src/main/cpp/Hook/RuntimeHook.cpp:26-38`）。因此不能把 `dlopen/mmap/open` 被改写写成已证实根因。
2. **`WebView.setDataDirectorySuffix` 不是 child 注入来源。** 当前只对非 Chromium child 调用（`engine/bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java:703-710`）。Chrome 本体主进程仍保留历史 suffix 行为，是否影响 Chrome 本体需要设备证据，不在本报告中猜测。
3. **zygote、GPU/Vulkan/ANGLE、首启 profile、SELinux/extractNativeLibs 不能由本副本源码确认。** 这些要看设备上的 Chrome command-line、manifest、实际 `/proc/<pid>/maps`、文件权限/标签和 tombstone。display/offscreen、cronet、`IActivityManagerProxy.java` 的系统服务兼容段是禁区，本 lane 没有修改。

## 2. 旧 vs 新对照表摘要

| 面 | 旧容器做法 | 新仓现状 | 差异是否致命 | 证据文件行 |
|---|---|---|---|---|
| trichrome 共享库保全 | 克隆时保留宿主 `sharedLibraryFiles`、split source dirs、nativeLibraryDir，文件装入扫描 base+split ABI | `PackageManagerCompat` 重新同步这些字段，`SharedLibraryLogic` 保序合并 uses-library，bind 同时补 dex 和 native search path。zip-backed native 的真实加载仍未验 | 修前 native search path 缺失是高度嫌疑，当前补丁机制已覆盖但未真机证实 | 旧 `CloneNativePlan.java:13-24`、旧 `PackageManagerCompat.java:326-420`、新 `PackageManagerCompat.java:299-405`、新 `SharedLibraryLogic.java:107-165`、新 `BActivityThread.java:289-457` |
| guest 进程注入面 | attach 时 HookManager 仍广泛安装，bind 后补共享库 dex，Agent 在 bind 后按 processName 准入 | HookManager attach 行为保持，child 关闭 Agent/child 崩溃落盘，WebView suffix 只跳过 child。IOCore 规则与旧容器相同 | 主进程 native 根因未证实，child Agent 风险已修 | 旧 `AgentProcessPolicy.java:25-40`、旧 `BActivityThread.java:432-509`、新 `BlackBoxCore.java:206-219`、新 `GuestActivityEvidence.java:76-114`、新 `IOCore.java:107-181` |
| sandboxed/privileged | 后缀判定通用，child 不启动 Agent，seccomp 后不做周期文件 IO | `ChromiumProcessPolicy` 识别两类后缀，GuestActivityEvidence 和 child crash handler 均跳过 Agent/文件落盘 | 对 child 是致命级安全约束，当前已对齐。它不能解释主进程 SIGSEGV | 旧 `AgentProcessPolicy.java:3-40`、新 `ChromiumProcessPolicy.java:6-24`、新 `GuestActivityEvidence.java:83-114`、新 `BActivityThread.java:238-275` |
| zygote/进程模型 | stub 进程在 bind 后获得 guest processName，旧容器同样在 BAppClient attach 装 HookManager | 复用仅在 init 完成、binder alive 且 slot 匹配时发生，其他情况记录 reuse_rejected 并停止旧记录 | 脏进程复用没有被源码证实，当前有拒绝/重挂载诊断；Chrome 是否需要独占新鲜进程需真机 | 新 `BProcessManagerService.java:74-104`、`...:297-315`、旧 `BlackBoxCore.java:860-875,960-963` |
| GPU/渲染 | 旧容器的 Chrome bridge 有 `enable-vulkan@2` 关闭 Vulkan 回 GL 的记录和 GPU 进程崩溃说明 | 本 lane 未改 display/GPU，当前仓没有对应 Bcore `--disable-gpu`、Vulkan 或 ANGLE 开关注入 | 未知，不能作为根因或修复结论 | 旧 `/home/hatch/workspace/agent-container-v02/work/src-v107/app/src/main/java/com/lucian/agentcontainer/agent/GuestBridge.java:1496-1548`；当前仓 `rg` 无对应 Bcore 注入；需设备 `cmdline`/logcat |
| 数据目录/首启 | 旧 CloneNativePlan 要求 host native dir 可读，否则复制/解压 base+split 并记录警告，profile/data 独立 | 当前 clone 保留 host nativeLibraryDir，file install 指向 BEnvironment lib dir。是否存在实际 `.so`、权限/SELinux 标签、坏 profile 未验证 | 高度嫌疑但无当前设备证据。尤其 `extractNativeLibs=false` 的 host dir 可为空 | 旧 `CloneNativePlan.java:152-176`、新 `PackageManagerCompat.java:320-333,384-405`、新 `IOCore.java:115-132` |
| 崩溃采集链 | Java CrashHandler/guest_crash 为主，native 依靠系统 debuggerd 和 binder death，exit history 代理可能返回空 | bind 前 maps + binder death 延迟查询 `ApplicationExitInfo`，raw binder 绕过 guest proxy，trace 最多 48 KiB，child 不文件 IO | 采集机制已补，tombstone/debuggerd 是否可读以及 trace 是否含 PC 仍需真机 | 新 `GuestNativeCrashDiagnostics.java:33-179`、新 `NativeCrashEvidence.java:23-111`、新 `BProcessManagerService.java:297-315,458-465`、禁区 `IActivityManagerProxy.java:425-455` |

## 3. 改动文件清单与根因对应

- `engine/bcore/src/main/java/top/niunaijun/blackbox/utils/SharedLibraryLogic.java`。保序合并 shared APK dex，并计算应用目录、共享 APK extracted/zip native 候选，针对面 1。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/utils/AbiUtils.java`。精确扫描 `lib/<abi>`，支持 arm、x86 和 riscv64，针对面 1、6。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/utils/ChromiumPackagePolicy.java`。split 名称、clone ABI 和 secondary ABI 位宽规则，针对面 1、4、6。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/utils/ChromiumProcessPolicy.java`。通用 sandboxed/privileged 后缀判定，针对面 3。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/PackageManagerCompat.java`。刷新 clone shared/split 元数据，扫描 base+split ABI，保留资源路径和 shared APK，针对面 1、6。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java`。bind 前补 dex/native namespace，child 不调用 WebView suffix 和重复 HCallback hook，记录 bind native context，针对面 1、2、3、7。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/app/GuestActivityEvidence.java`。Chromium child 不加载 offscreen GuestProcessAgent，针对面 3。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/BProcessManagerService.java`。binder death 后转入延迟 exit evidence，针对面 4、7。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/core/system/GuestNativeCrashDiagnostics.java`。maps、ApplicationExitInfo、trace 和分类落盘，针对面 7。
- `engine/bcore/src/main/java/top/niunaijun/blackbox/utils/NativeCrashEvidence.java`。无副作用解析 signal、native 分类、崩溃线程、PC token 和 bounded trace，针对面 7。
- `engine/src/test/kotlin/dev/agentphone/engine/blackbox/SharedLibraryLogicTest.kt`、`ChromiumPackagePolicyTest.kt`、`ChromiumProcessPolicyTest.kt`、`NativeCrashEvidenceTest.kt`。覆盖共享库候选、ABI/split、进程后缀和 native evidence 解析。

未修改 `offscreen/`、display、cronet、`IActivityManagerProxy.java`、版本字段和主仓目录。

## 4. 诊断落盘新增字段与真机抓取步骤

### 新字段

- `stage=native_context`。`pkg`、`process`、`pid`、`nativeLibraryDir`、`sourceDir`、`splitSourceDirs`、`sharedLibraryFiles`、classloader 类型、最多 8 行含 `libchrome`/`libmonochrome`/`trichrome` 的 maps。
- `stage=exit_reason`。`kind=main_native|child_native|other_exit`、`reason`、`status`、`importance`、`pssKb`、`rssKb`、`timestamp`、`description`、`signal`、`crash_thread`、`lib_offset`、`lib_frame` 和最多 48 KiB 读取后再压缩的 `trace`。
- `stage=exit_reason ... reason=unavailable attempts=3`。API 不支持、权限不足、raw binder 和 public wrapper 都没有记录时的明确结果。
- `stage=shared_lib_native` 或 `stage=shared_lib_native_failed`。记录 ABI、shared APK 候选、实际传给 classloader 的路径、目录和反射失败异常。

### 抓取步骤

1. 覆盖安装 Muse 构建的 APK，不清理容器数据。先读取 `files/logs/engine.log`，确认手动前台启动前有 `stage=native_context` 和 `stage=shared_lib_native`。
2. 手动前台打开 Chrome，等待至少 3 秒。若崩溃，立即保留 `engine.log`、`logcat -b main -b system -b crash -v threadtime`，以及设备生成的 debuggerd/tombstone 文件。重点回传同一 `pid` 的 `native_context`、`process_died`、`exit_reason` 行和 `libchrome`/`trichrome` maps 行。
3. 重新启动容器后调用 `browser_open`，再做一次 `ui_snapshot`、查询和点击。每次失败都回传 `stage=launch`、`stage=process_died`、`stage=exit_reason`、`stage=guest_crash`、`stage=shared_lib_*` 的完整行，不只回传 `GUEST_CRASHED`。
4. 若 `exit_reason` 有 `reason=crash_native` 或 `reason=signaled`，重点看 `signal`、`crash_thread`、`lib_offset`、`lib_frame`、`trace`。若字段是 `unavailable`，回传对应的 logcat/debuggerd 原文，不能用“无字段”推断无信号。
5. 同时采集 `adb shell cat /proc/<pid>/cmdline`（进程存活时）和 `adb shell cat /proc/<pid>/maps | grep -Ei 'chrome|monochrome|trichrome'`。若 pid 已退出，以 `native_context` 的预崩溃 maps 为准。

当前没有 in-process native signal handler，也不能保证 Android 会把完整 tombstone 交给 `ApplicationExitInfo.getTraceInputStream()`。本补丁能保证在权限和系统 exit history 可用时把证据落到 engine.log，不能伪造缺失的 signal、offset 或 tombstone。

## 5. 定向编译和单测

手工 JVM 定向编译及测试命令如下，未下载依赖：

```bash
JDK=/home/hatch/workspace/tools/jdk-gradle/jdk-17.0.21.1+2/bin
OUT=.tmp/chrome10-test-classes2
mkdir -p "$OUT"
CP=/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/junit-4.13.2.jar:/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/hamcrest-core-1.3.jar
"$JDK/javac" -d "$OUT" \
  engine/bcore/src/main/java/top/niunaijun/blackbox/utils/SharedLibraryLogic.java \
  engine/bcore/src/main/java/top/niunaijun/blackbox/utils/ChromiumProcessPolicy.java \
  engine/bcore/src/main/java/top/niunaijun/blackbox/utils/ChromiumPackagePolicy.java \
  engine/bcore/src/main/java/top/niunaijun/blackbox/utils/NativeCrashEvidence.java
"$JDK/java" -cp /home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/kotlin-compiler-embeddable-1.9.23.jar:/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar:/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/trove4j-1.0.20200330.jar \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -classpath "$OUT:$CP:/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar" -d "$OUT" \
  engine/src/test/kotlin/dev/agentphone/engine/blackbox/{SharedLibraryLogicTest,ChromiumProcessPolicyTest,ChromiumPackagePolicyTest,NativeCrashEvidenceTest}.kt
"$JDK/java" -cp "$OUT:$CP:/home/hatch/workspace/tools/jdk-gradle/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar" \
  org.junit.runner.JUnitCore \
  dev.agentphone.engine.blackbox.SharedLibraryLogicTest \
  dev.agentphone.engine.blackbox.ChromiumProcessPolicyTest \
  dev.agentphone.engine.blackbox.ChromiumPackagePolicyTest \
  dev.agentphone.engine.blackbox.NativeCrashEvidenceTest
```

结果是 `OK (10 tests)`。Gradle 定向编译未完成。`./gradlew --offline` 需要 wrapper distribution 时被禁止网络访问，直接使用本地 Gradle 8.9 仍在 sandbox 中因 Gradle daemon loopback socket `Operation not permitted` 失败。没有运行全量 assemble，也没有下载任何东西。

## 6. 未闭环和需其他 lane 配合

- 小米 14 真机未验收，不能宣称 Chrome 已修好，也没有声称手动前台或后台查询点击已经通过。
- 需要真机确认 shared APK native zip/目录的实际加载来源、`libchrome.so`/`libmonochrome.so` 的 maps、native signal、崩溃线程和 PC offset。
- 需要真机核对 Chrome 的 `/proc/<pid>/cmdline`、command-line 文件、variations/seed、GPU process/Vulkan/ANGLE 状态。GPU/display 相关改动属于其他 lane。
- 需要真机核对首启 profile、shared_prefs、覆盖装后的旧数据、`extractNativeLibs`、nativeLibraryDir 中 `.so` 权限和 SELinux 标签。当前没有做解压或禁用 seccomp 的规避。
- `IActivityManagerProxy.java` 的 `getHistoricalProcessExitReasons` 兼容段和 isolated service 代理在禁区，本 lane 只用 raw ActivityManager binder 绕过空列表，未改禁区文件。集成侧仍需决定是否修复该代理的通用返回策略。
- 当前无 in-process native signal handler，`ApplicationExitInfo`/debuggerd trace 可能受 ROM 权限和保留策略限制。若真机仍只给 `GUEST_CRASHED` 且 exit history unavailable，需要系统侧 tombstone 采集配合，不能在 guest child 中增加文件 IO。
