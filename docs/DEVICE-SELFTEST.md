# agent-phone final2 真机自测

目标机为小米 14 / HyperOS，覆盖安装 final1 生成的 final2 APK。当前清单用于执行和记录验证，未验证项保持未勾选。不要清除应用数据。

## 覆盖安装和数据

- [ ] 记录升级前 agent-phone 版本、dsh 模型/服务配置和 workspace 中可保留的文件。
- [ ] 覆盖安装 final2，核对应用版本 0.1.1、versionCode 2。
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
- 切出 / 切回：
- .node addon 观察：
- 失败截图或日志位置：
- 尚未通过的项目：
