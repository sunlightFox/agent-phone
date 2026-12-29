# agent-phone final4 真机自测

当前 Bcore APK 产物由 Muse 使用 NDK r29 正式版 `29.0.14206865`，通过 Gradle `externalNativeBuild` 从 vendored 源码编译，arm64 `libblackbox.so` 为 304,168 B，SHA-256 `2b8a491a4fd04f0450a882b7024778c3dc400fbd6f724127769fb27b0bca90fa`。上游钉定的 `29.0.13846066` 是较早修订。旧 v0.4.81 预编译库（343,320 B，SHA-256 `1087b168…`）已从 `engine/bcore/src/main/jniLibs` 移除，仅留作探针回退文件，不在 APK 内。guest 真启动和 targetSdk 35 下隐藏 API 尚未真机验证，Bcore 许可核查未闭环。

目标机为小米 14 / HyperOS，覆盖安装 final4 APK。当前清单用于执行和记录验证，未验证项保持未勾选。不要清除应用数据。

## 覆盖安装和数据

- [ ] 记录升级前 agent-phone 版本、dsh 模型/服务配置和 workspace 中可保留的文件。
- [ ] 覆盖安装 final4，核对应用版本 0.1.3、versionCode 4。
- [ ] 确认原模型配置、dsh home 和 workspace 文件仍在。
- [ ] 确认桌面普通 dsh 图标点按后进入 dsh WebView。

## Node 与 nativeLibraryDir

- [ ] 启动界面不再显示 [START_FAILED] 无法启动 Node 进程。
- [ ] 实际看到 dsh web 页面，记录首次打开时间和页面截图。
- [ ] 通过 adb shell dumpsys package dev.agentphone 确认安装包版本。
- [ ] adb shell pm path dev.agentphone 可定位 base APK。可检查 APK 的 lib/arm64-v8a/ 是否含 libnode.so 及 9 个依赖库。可用 adb shell run-as dev.agentphone ls -l <nativeLibraryDir> 直接观察安装提取目录。
- [ ] 若 HyperOS 不允许 run-as 或不可列目录，使用本机 APK Analyzer 或 apkanalyzer files list <apk> 确认 APK 内原生条目，再结合错误页给出的 nativeLibraryDir 绝对路径、安装成功状态和 node 文件状态观察。记录采用的替代方法。
- [ ] 确认 JNI 名称使用无版本后缀 .so，启动时 exists=true、canExecute=true、length 非零。
- [ ] 确认 filesDir/dsh/native-links 下 7 个 SONAME 兼容链接指向当前安装路径。覆盖更新后链接目标应随安装路径重建。
- [ ] 单独观察 node_modules/@deepseek-ai/node-addon-system/bin/system.node 和 koffi 的 .node 文件是否能从 filesDir 被 Node dlopen。若有 dlopen、EACCES、SELinux denial 或 native module load error，独立记录，不要混同 Node 主进程未启动。

## dsh 页面和会话

- [ ] 使用已有模型配置发一条消息，确认出现真实回复。
- [ ] 确认配置的 MCP 工具在 dsh 页面可见。Agentphone 工具实际操作前后回读状态。
- [ ] 切换到其他应用并等待至少一分钟，再切回 dsh，确认 Web 页面和 Node 会话仍在。
- [ ] 观察启动、页面、Node 退出和 MCP 错误是否分别显示实际原因。

## final4 启动与目录自测

以下项目用于覆盖 Chrome/应用宝来源、真实图标和重启恢复。不要清除应用数据。

- [ ] 首次装入完成后退出并重新打开应用，首帧直接进入桌面。不要再次看到“dsh 准备中”“Chrome 等待中”或“应用宝等待中”，也不要重复解包、复制 Chrome 或下载应用宝。
- [ ] 桌面显示 dsh 的深色品牌图标。Chrome 和应用宝在宿主未安装同名包时仍显示其已落盘 APK 的真实图标，不能显示灰色占位块。
- [ ] 点击 Chrome 或应用宝，确认请求走 guest `MANUAL_FOREGROUND`。失败时核对完整错误对话框，不得回退到宿主应用或系统安装器。guest 真启动尚未真机验证。
- [ ] 对来源缺失、登记失败等错误打开“查看全文”或启动错误对话框。正文可滚动、可选中并复制，记录完整错误码、原因和下一步，不以 Toast 作为长错误承载。
- [ ] 删除某一款已落盘 APK 后重启，只观察该款重新装入，其他已 READY 项仍留在桌面，不显示全局初始化等待。旧记录中的 `assets://preinstalled/chrome/base.apk` 应迁移到 `filesDir/preinstalled/chrome/base.apk`。

## MCP 扩展版离屏自测

以下步骤针对包含本次改动的 APK。记录每步可见的工具调用、返回状态和错误码。升级会保留已有 workspace 指引，核对实际加载的 seed。不要为更新指引清空用户数据。

- [ ] 在 dsh 里要求“列出 agent-phone 提供的工具，再查容器应用和装入状态”。核对握手和 `tools/list` 共 20 个名称，逐项对照 [S4 工具表](S4-DSH-MCP.md#容器-mcp-工具)。`apps_list` 包含应用宝、Chrome 的真实阶段和标记 isSelf 的 dsh。未就绪项不应出现在桌面图标中。
- [ ] 要求“把小红书装入容器，先查目录。缺少时按 com.xingin.xhs 查询宿主来源，告诉我做到了哪一步”。观察 `apps_list → app_install`。自动补 operationId 后写工具应能执行。记录 installId，用 `app_install_status` 查询，in_progress 时继续查询，勿重复装入。
- [ ] 宿主已安装且包可见时，只有引擎登记和目录核实成功才应得到 installed。复查 `apps_list` 的 appId、版本、source=host_reference 和桌面图标。要求 guest 打开时记录实际结果。若来源或 guest 启动失败，记录完整错误，不能报告成功。
- [ ] 宿主包不可见或未安装时，或要求“只按名称在应用宝搜索小红书”，核对 `needs_ui_action`、targetAppId=market.qqdownloader 和 nextSteps。guest 启动未经真机验证。若应用宝尚未就绪应先看到 NOT_READY 或具体来源错误。没有真实文件时不得声称已下载或已装入。
- [ ] 手动点击 Chrome 和应用宝，确认走 guest `MANUAL_FOREGROUND`，并核对失败时没有宿主或安装器回退。另要求“在容器后台打开应用宝，不要切换我的屏幕”，检查 `apps_list → app_open` 不启动宿主应用宝。guest 真启动未经真机验证。另测 `browser_open`，不得唤起系统浏览器。
- [ ] 发出请求后在其他宿主应用持续输入，检查焦点、键盘和画面始终归用户。出现任何抢屏立即停止并记录。对已授权的测试包可另测本地 APK、停止与撤销，核对 app_stop 的关闭说明和 app_uninstall 后目录移除、宿主包保留。不要删除用户实际应用数据。
- [ ] 真内核及 guest 窗口注册接通后再验 `app_open → ui_snapshot → 按 handle 点击/滑动/输入/返回 → ui_wait 或 ui_snapshot 回读 → session_close`。验证旧版本返回 STALE_TREE、密码 text 为 null、关闭回读 CLOSED。未接通前此项保持未验证。
- [ ] 核对 `probe_collect` 返回的 BcoreProbe 探针维度与 unavailable 原因，保存原始 JSON。探针结果不能代替真实 guest 窗口验证。
- [ ] 调用 `fs_list` 从容器 `files/` 根目录逐层列目录，再用 `fs_read` 读取已列出的容器文件。确认拒绝绝对路径、`..` 和符号链接。
- [ ] 覆盖更新后确认用户 workspace 指引保留，并读取实际生效的 `dsh/home/AGENTS.md`，确认 seed 更新已生效。

## 失败时证据

若仍失败，保留整屏截图，确保可读到错误码、异常类和原始 message。Node 启动失败截图还应包含 Node 绝对路径、exists、canExecute、length 和 errno。不要只截 Toast，也不要隐藏 linker 或权限输出。

进程退出错误页应含退出码或 node.log 末尾若干行。确认 MCP bearer 和 Web URL token 都已脱敏，截图和日志不含可用凭据。另行记录时间、Android/HyperOS 版本、安装包 SHA-256 和复现步骤。

## 结果

- 日期与时间：
- 机型 / HyperOS：
- APK SHA-256：
- 覆盖安装与数据保留：
- nativeLibraryDir 路径及观察方式：
- Node 和 Web 页：
- 模型消息与 MCP：
- MCP 工具数、装入来源、installId 状态与离屏阻碍码：
- 宿主屏幕、焦点和键盘观察：
- 切出 / 切回：
- .node addon 观察：
- 失败截图或日志位置：
- 尚未通过的项目：
