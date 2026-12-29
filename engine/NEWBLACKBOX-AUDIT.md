# NewBlackbox 固定提交与 lane A 接入记录

## 来源与状态

来源是 ALEX5402/NewBlackbox 固定提交 89b59836c66f173756a4ae258cf379a957649820，Git tree 为 6be033bf6f208fc202d114cca911eccf8726f60f。旧容器是只读参考，本轮没有修改它。

用户已授权在克隆副本中开发和测试。engine/bcore、engine/black-reflection 和 engine/compiler 已按独立模块 vendoring，app 的 MainActivity.engineAdapterFor 已接入 BcoreBridge 和 NewBlackboxKernel。此前的“禁止 vendoring”状态已由开发测试授权下的本次接入取代。此状态没有完成发行许可审查，也不表示设备端可运行。

逐文件原哈希、扫描结果和源码差异记录在 [VENDORING-AUDIT.md](VENDORING-AUDIT.md)。提交背景、许可证范围和未闭环项见 [LICENSE-REVIEW.md](LICENSE-REVIEW.md) 与 [ENGINE5-REPORT.md](ENGINE5-REPORT.md)。

## 许可和组成

固定提交根 LICENSE 为 Apache-2.0，缺少 NOTICE。扫描覆盖 643 项。38 项排除，33 项相对源 blob 已修改，572 项原样。626 项没有独立版权或 SPDX 头。根许可不能证明这些文件的谱系、贡献来源或再分发权利。

| 成分 | 固定版本或来源 | 当前处理与发行状态 |
| --- | --- | --- |
| Bcore、BlackReflection、compiler | 固定提交 89b5983 | 已按源码引入并适配 Java 17。无头文件及继承来源仍需逐项核权 |
| Dobby | 两个静态归档，提交未说明独立版本 | 仅 arm64-v8a 作为 ndk-build 输入。来源、对应源码、修改和再分发待核 |
| xDL | 同提交源码，无独立版本锁定 | 以 MIT 初审，原版权与许可材料缺失，谱系待核 |
| FreeReflection | 3.2.2 | 未引入，原 Java 备用调用移除 |
| Material / AppCompat | 1.3.0 / 1.2.0 | 未引入，旧 launcher 及 UI 依赖移除 |
| toml4j | 0.7.2 | 未引入，未保留配置引用 |
| AutoService | 1.1.1 | 未引入，processor 改用标准 META-INF/services |
| JavaPoet | 1.10.0 | processor 的缓存构建依赖，Apache-2.0 初审 |
| AndroidX Core | 1.13.1 | Bcore 运行依赖，Apache-2.0 初审 |
| empty.jar | 固定提交资源 | Bcore DEX 路径依赖，版本与可重建性待核 |

当前构建缓存可用，不代表发布版许可证、NOTICE、源码和依赖闭包审查通过。仅继续开发测试。发布前需审查无头代码的 VirtualApp / VirtualAPK 谱系、Dobby 与 xDL 原件及静态库生成路径、BlackReflection 权利链、empty.jar 来源、适用 NOTICE 和全部传递依赖。

## 编译和设备限制

本地 SDK 有 Android 35 platform 和 Build Tools 35.0.0，没有 NDK，也没有 libblackbox.so。归档里的 Dobby .a 不能替代 Bcore JNI。Bcore 模块发现本地 NDK 后配置 ndk-build，当前环境因此只做 Java 与资源验证。

旧 NewBlackbox 根构建的 targetSdk 是 28。本仓 app 的 targetSdk 是 35。Android Library 没有独立运行 target，合并后由 app 决定。JNI 调用 disableHiddenApi() 是源码适配点，Android 15 和 16 上的非 SDK 接口、权限及任务行为仍未实测。

Bcore manifest 提供 50 组代理进程组件 :p0 至 :p49。原 P49 ProxyPendingActivity 错放在 :p48，已改为 :p49。BcoreBridge 的逻辑预留容量为 50，不绑定物理进程号。verifiedOnDevice 始终 false。

Gradle daemon 在当前沙箱无法绑定本机 TCP socket。离线 Gradle 重跑的沙箱外审批被自动审批器拒绝。SDK 工具和 Kotlin 编译、JUnit、androidTest 编译、app Kotlin 编译及 D8 的结果见 ENGINE5-REPORT。没有 Gradle APK assemble 结果，也没有 adb、模拟器或真机 guest 运行记录。

## 通用 guest 启动链

BcoreBridge 从 SingleAdapterEngine 收到通用 InstalledPackage。HostReference 先按包名从系统 PackageManager 读取 sourceDir 和 splitSourceDirs，再校验登记的只读路径并调用 Bcore host install。Bcore 解析已安装宿主包集，不复制 APK。ImportedFiles 经 engine 导入校验后只接受一个独立 APK，交给 Bcore 文件安装并复制到 Bcore 私有目录。上游单文件安装 API 不接受这里的 split 文件集合。

手动前台路径调用 Bcore launchApk(package, user 0, null)，并显式请求默认显示。离屏路径把有效租约 displayId 传给 launchApk。Bcore ActivityStack 检查离屏显示有效且为 private，再将 ActivityOptions 传给系统。已有任务在另一显示时失败关闭，同显示任务可以复用。launch 返回 Accepted 只表示 Bcore 受理了启动请求。

close 调用 Bcore stopPackage，revoke 在 stop 后卸载虚拟 user 0 中的 package。bridge 维护包名与 appId / dataSpaceId 的一对一持久绑定，防止多个引擎实例互相覆盖同一 Bcore package。

能力字段来自源码入口。host reference 可用，安装宿主 split cluster 的代码路径存在，Bcore 虚拟进程映射代码存在，指定私有 display 的调用已接线。离屏子窗口、设备权限、所有 guest 版本兼容性以及网络相同体验没有验证。没有 .so 时所有内核能力会报告不可用。

## Probe 证据

新增 BcoreProbeInstrumentation 可接受 pkg 或 apk 参数。它记录 starting、installed、accepted 和 observed JSON 行。只有 Binder 连续两次返回同一 guest PID、进程、Activity、displayId 和 resume 时间，才记为 observed。探针 finally 执行 close 和 revoke。编译成功并不代表已运行。

设备端示例命令如下，先按 APK 实际包名确认 test instrumentation 路径。宿主已安装包可以分别运行 Chrome、应用宝和小红书：

    adb shell am instrument -w -e pkg com.android.chrome dev.agentphone.engine.test/dev.agentphone.engine.guest.BcoreProbeInstrumentation

    adb shell am instrument -w -e pkg com.tencent.android.qqdownloader dev.agentphone.engine.test/dev.agentphone.engine.guest.BcoreProbeInstrumentation

    adb shell am instrument -w -e pkg com.xingin.xhs dev.agentphone.engine.test/dev.agentphone.engine.guest.BcoreProbeInstrumentation

给定 APK 的路径必须可被测试进程读取。离屏测试还需传入本机真实 private display 的 displayId：

    adb shell am instrument -w -e apk /可读路径/guest.apk -e displayId 7 dev.agentphone.engine.test/dev.agentphone.engine.guest.BcoreProbeInstrumentation

本轮环境 adb 未安装，以上均未实跑。不得把受理阶段记为 guest 窗口就绪。

## 进程与控件树边界

Bcore 使用 :black 服务进程保存 package 与 activity manager state，guest 主进程由 :pN ContentProvider 初始化。宿主预热异步进行，不把首次 JNI 加载放在 desktop 首帧主线程。bridge 的计时日志记录预热、安装和 launch 请求耗时。Bcore 自身仍有 ActivityManager 进程枚举和任务同步代码，须通过真机进一步观察启动和热路径开销。

GuestActivityEvidence 在 Bcore guest Activity resumed 并且 decor view attached 后保存 package、process、PID、Activity 类名、displayId 和时间戳。BActivityManagerService 在 Binder 返回时对照 package、process 和 PID。它证明设计了 guest 生命周期证据出口，不能证明本轮设备上出口已返回数据。

GuestWindowHooks 与 GuestViewBridge 当前管理协作 guest 的进程内 Activity。Bcore guest 位于 :pN，lane A 尚无读取其 View 树的跨进程 IPC。离屏 lease 的窗口注册、child window 和语义节点读取需要后续 engine / offscreen 集成与设备验证。
