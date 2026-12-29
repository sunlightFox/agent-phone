# final4 集成记录

## 改动文件

- `app/src/main/java/dev/agentphone/app/AndroidDshSessions.kt` 导入 `registerFsTools`，在 MCP registry 注册 `registry.registerFsTools(context.filesDir)`。
- `app/build.gradle.kts` 将 `versionCode` 更新为 4，`versionName` 更新为 `0.1.3`。app 已声明 `implementation(project(":engine"))`，满足 `MainActivity` 对 Bcore 类型的依赖。
- `docs/S4-DSH-MCP.md` 更新生产工具装配与预期数量，加入 `fs_list`、`fs_read` 工具表行，并修正内核与手动打开口径。
- `docs/DEVICE-SELFTEST.md` 更新为 final4、版本和 20 工具检查，加入 BcoreProbe、手动打开 Chrome/应用宝、容器文件读写和 seed 覆盖更新检查。
- `docs/OFFSCREEN-INSTALL.md` 更新为 20 工具、BcoreBridge 注入及 guest `MANUAL_FOREGROUND` 失败口径，记录跨进程接线与真机验证未闭环。
- `README.md` 更新手动打开目标和 final4 当前进度，并标明 Bcore 二进制的来源核查状态。

## 工具数核对

最终生产 registry 预期 **20 个工具**。核对方法是对照 `docs/S4-DSH-MCP.md` 的工具表：原有 17 个 `ToolRegistry.builtIns` 工具，加 `probe_collect` 共 18 个，再由 app 注册 `fs_list` 和 `fs_read` 两个工具，共 20 个。app 接线使用 `ToolRegistry` 的真实 registry 实例。全仓搜索写死的 18 工具预期后，已更新 S4 文档和设备自测清单；未发现代码或测试中的 18 工具断言。

## 版本

- `versionCode`: 4
- `versionName`: `0.1.3`

## 未闭环

- `GuestUiChannel` 尚无真实 Binder 或等价跨进程 app adapter，app 生产组装未调用 `attachGuestUiChannel`。现有同进程 `GuestViewBridge` 不代表跨进程 IPC 已接通，也没有用 `InProcessGuestUiChannel` 冒充生产 IPC。
- Bcore guest 真启动和语义交互未经真机验证。`BcoreProbe`、手动点 Chrome/应用宝走 guest、fs 工具读取实际容器目录及 seed 覆盖更新后的 `AGENTS.md` 均列入真机自测。
- Muse 已安装 NDK r29 正式版 `29.0.14206865`。vendored Bcore 源码经 Gradle `externalNativeBuild` 编出 arm64 `libblackbox.so`，大小 304,168 B，SHA-256 `2b8a491a4fd04f0450a882b7024778c3dc400fbd6f724127769fb27b0bca90fa`，并已进入 final4 APK。上游钉定的 `29.0.13846066` 是较早修订。
- 旧 v0.4.81 预编译库（343,320 B，SHA-256 `1087b168…`）已从 `engine/bcore/src/main/jniLibs` 移除，仅作为探针回退文件保留，不在 APK 内。
- guest 真启动尚未真机验证，targetSdk 35 下隐藏 API 尚未验证，Bcore 许可核查未闭环。
