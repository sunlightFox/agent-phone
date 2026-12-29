# Engine 5 / lane A 交付记录

日期为 2026-12-29。工作副本基线为 14943ad。没有提交或推送。

## 结论

Bcore 已作为独立 Gradle 子模块引入。Kotlin bridge 直接调用安装、启动、停止和卸载 API。宿主包引用与 APK 文件导入接入安装入口。手动前台启动调用 Bcore launch 并显式请求默认显示。离屏启动把租约 displayId 传入 Bcore，并检查显示存在、有效且为 private display。

这轮没有可用 NDK、没有上游 libblackbox.so、没有 adb，也没有模拟器或真机运行证据。因此真实 guest 目前不能运行，三款目标应用都没有完成装入或启动实测。源码与 API 编译证据不能替代设备运行证据。Bridge 对缺失 JNI 失败关闭，并报告缺少 libblackbox.so。

功能未闭环项如下。

- Chrome、应用宝和小红书均未实测。离屏 displayId 只通过源码检查和未运行的 probe 入口。
- Bcore 实际启动、前后台焦点保持、子 Activity 和弹窗显示归属、进程及 Activity 存活探针均未实跑。
- 既有 GuestWindowHooks 和 GuestViewBridge 是合作式 guest 的进程内路径。本轮没有为 Bcore 的 :pN guest 增加跨进程控件树 IPC，因此 MCP 控件树仍不能据此宣称支持真实 Bcore guest。
- app targetSdk 保持 35。旧 NewBlackbox app targetSdk 是 28。隐藏 API 适配通过 JNI 调用 disableHiddenApi()，但 Android 15 与 16 上的反射、任务和权限行为未验证。
- Bcore 源码声明 50 组 :p0 到 :p49 代理进程。逻辑槽容量同步为 50。它按 AppId 预留容量，不绑定 Bcore 的实际进程号。
- verifiedOnDevice=false。能力字段说明源码路径存在，不表示设备安装、网络或窗口验证成功。

## 改动文件

### app 接线

- app/src/main/java/dev/agentphone/app/MainActivity.kt 的公共 engineAdapterFor 现在创建 NewBlackboxKernel(BcoreBridge(applicationContext))。桌面手动打开与 MCP 共用该 adapter。
- app targetSdk 35 和现有 ARM64 APK packaging 配置未修改。

### settings 与 engine 构建

- settings.gradle.kts 加入 :engine:bcore、:engine:black-reflection、:engine:compiler。
- engine/build.gradle.kts 依赖 Bcore。新增三个模块构建文件，均使用 Java 17。Bcore 使用 compileSdk 35、minSdk 28、AIDL、AndroidX Core 1.13.1 和缓存中的 JavaPoet 1.10.0。
- Bcore 仅配置 arm64-v8a。发现本机 NDK 时使用本机版本，也可用 bcoreNdkVersion 明确选择。无 NDK 且无 jniLibs 时发出缺库警告，运行会失败关闭。
- engine/bcore、engine/black-reflection、engine/compiler 按审计清单引入固定提交代码。逐文件哈希与适配状态见 [VENDORING-AUDIT.md](VENDORING-AUDIT.md)。

### bridge 和测试

- 新增 engine/src/main/kotlin/dev/agentphone/engine/blackbox/BcoreBridge.kt。它执行宿主来源校验、单 APK 文件导入、Bcore 安装状态回读、启动 displayId 透传、停止和卸载。Bcore 按虚拟 user 0 保存一包一 AppId 的持久绑定，避免覆盖或撤销其他实例。
- 更新 BlackBoxBridge.kt、NewBlackboxKernel.kt、ProxySlotPlan.kt。Bridge 异步预热 Bcore，实际操作在工作线程等待预热结果。Bridge 不可用时返回具体 JNI 或初始化失败原因。
- engine/bcore 的主要适配涉及清单、BcoreRuntime.java、包安装与 split 解析、BProcessManagerService.java、ActivityStack.java、BActivityManagerService.java、SystemCallProvider.java、ProxyContentProvider.java、BroadcastManager.java、PackageManagerCompat.java 和 HookManager.java。适配点包括宿主 APK 集群路径、仅允许 private display 的启动参数、guest PID 回读、Binder 存活检查及旧进程死亡清理。P49 待启动 Activity 的进程名已修正。
- 去掉上游日志外发、全局崩溃处理、隐藏环境与身份伪装、指定包额外库注入、旧 launcher、VPN 配置和无用 UI 依赖。网络代理伪装不接入。普通网络连通性与三种目标 App 网络行为仍未设备验证。
- 新增 BcoreProbeInstrumentation。探针接受 pkg 或 apk，记录 JSON 阶段日志，并要求从 guest Binder 回读 PID、进程、Activity、显示和 resume 时间。启动受理不作为存活证据。探针目标包与现有 ProbeInstrumentation 一致，为 dev.agentphone.engine。

## 许可审计

来源是本地只读副本 ~/workspace/agent-container-v02/work/NewBlackbox 的固定提交 89b59836c66f173756a4ae258cf379a957649820，Git tree 为 6be033bf6f208fc202d114cca911eccf8726f60f。audit-vendor.py 使用固定 revision 的 Git archive 扫描三个引入模块和根 LICENSE。最后扫描 643 项，38 项排除，33 项与原 blob 不同，572 项原样。11 项带 AOSP Apache-2.0 文件头，0 项带 SPDX 标识，其余无逐文件许可头或为二进制。

根 LICENSE 是 Apache-2.0。它没有解决 VirtualApp / VirtualAPK 谱系、BlackReflection、平台桩和其他无头文件的来源与授权链问题。Dobby 上游许可初审为 Apache-2.0，xDL 为 MIT，但归档版本、版权、NOTICE、静态库源映射和发行义务仍待核。FreeReflection 3.2.2、Material 1.3.0、AppCompat 1.2.0、toml4j 0.7.2 没有引入。processor 使用 JavaPoet 1.10.0，Bcore 使用 AndroidX Core 1.13.1。构建缓存中存在对应 POM 和 AAR/JAR，这没有替代发布材料审查。

归档有两份 Dobby 静态 .a，分别为 arm64-v8a 和 armeabi-v7a。没有 .so。开发环境的 ANDROID_HOME/ndk 不存在。empty.jar 作为 Bcore 所需 DEX 资源保留，来源版本与可重建性待核。许可和发行状态详见 [LICENSE-REVIEW.md](LICENSE-REVIEW.md) 与 [NEWBLACKBOX-AUDIT.md](NEWBLACKBOX-AUDIT.md)。当前仅按已授权克隆副本开发和测试，发行许可尚未闭环。

## 编译与测试

执行环境使用 source ~/workspace/tools/jdk-gradle/env.sh，仓内 SDK Platform 35、Build Tools 35.0.0 和 JDK 17。

独立 SDK 与 Kotlin 编译检查的最终日志在 /tmp/engine5-final3.log。流程包括 Android 35 AIDL 生成、资源 aapt2 编译与链接、BlackReflection 注解处理器、Bcore Java 17 编译、engine 和 engine-api Kotlin 编译、JUnit JVM 单测、androidTest Kotlin 编译、Bcore D8 转换及 app Kotlin / Compose 编译。最终结果为 Bcore Java 17 编译通过、49 项 JVM 测试通过、androidTest Kotlin 编译通过、Bcore D8 转换通过、app Kotlin / Compose 编译通过。完整 Gradle APK assemble 仍未通过或完成。

新增的 launch 异常回归测试首次执行时发现测试桩在抛异常前没有记录调用，导致调用断言自身误报。测试桩调整为先记录 launch 尝试再抛异常，最终 49 项全部通过。

Gradle 验证尝试命令为：

    ./gradlew --offline --max-workers=1 --no-daemon :engine:testDebugUnitTest :engine-api:test :engine:assembleDebugAndroidTest :app:assembleDebug

Gradle daemon 在沙箱内因 java.net.SocketException: Operation not permitted 无法创建本机 TCP socket，以上任务没有执行。请求在沙箱外以离线缓存重跑时，自动审批返回 Rejected("approval request failed")。相关 daemon 日志在 /tmp/engine5-gradle-final.log，早期尝试日志在 /tmp/engine5-base.log、/tmp/engine5-base2.log 和 /tmp/engine5-build.log。因此没有 APK assemble 证据，Gradle 任务不能标成通过。

自动探针没有运行。环境中 adb 不存在，未启动模拟器，也未连接 wqf 或真机。

## 集成说明与后续阻塞

- settings.gradle.kts 已包含三个独立模块，engine/build.gradle.kts 已连接 Bcore。app 接入点只有 MainActivity.engineAdapterFor。
- 最终 app targetSdk 35。旧 app targetSdk 28 的行为差异须在目标 Android 版本核验。lane A 没有降低 app targetSdk。
- 本机没有 NDK。构建 JNI 需要兼容 NDK 编译出 Bcore arm64-v8a libblackbox.so。上游静态 .a 不能替代 JNI 共享库。
- 需要在 emulator、wqf 或真机运行 Chrome、应用宝和小红书的通用探针，保存设备 ABI、Android build、结构化阶段日志、PID 和 Activity displayId。
- Bcore guest Activity 和 Service 能力没有经过 Android 35 实机核验。离屏 lease 需要进一步证实焦点不变、目标与子窗口均留在 leased display，租约撤销后进程与窗口能收敛。
- MCP 真 guest 控件树仍需跨进程 AIDL 或 Binder 语义读取实现和测试。当前 probe 只编码了生命周期与显示归属数据出口，未证明 MCP 能读取 Bcore guest View 树。
- 发布前应核对无头文件谱系、Dobby 与 xDL 许可和源码映射、empty.jar 可重建性、NOTICE 及传递依赖许可证，并重新生成发布依赖报告。
