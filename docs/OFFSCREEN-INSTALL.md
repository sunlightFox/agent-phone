# 离屏会话与「安装小红书」

本文记录代码路径和待验收项。当前生产装配注册 20 个 MCP 工具，包含 `probe_collect`、`fs_list` 和 `fs_read`。app 将 `NewBlackboxKernel(BcoreBridge)` 注入 `SingleAdapterEngine`。手动桌面请求使用 guest `MANUAL_FOREGROUND`，失败时完整报告，不回退到宿主应用或系统安装器。Muse 已安装 NDK r29 正式版 `29.0.14206865`，并通过 Gradle `externalNativeBuild` 将 vendored Bcore 源码编译为 arm64 `libblackbox.so`（304,168 B，SHA-256 `2b8a491a4fd04f0450a882b7024778c3dc400fbd6f724127769fb27b0bca90fa`），已进入 final4 APK。上游钉定的 `29.0.13846066` 是较早修订。旧 v0.4.81 预编译库（343,320 B，SHA-256 `1087b168…`）已从 `engine/bcore/src/main/jniLibs` 移除，仅留作探针回退文件，不在 APK 内。真实 guest 启动、targetSdk 35 下隐藏 API 和跨进程 UI 通道尚未在设备验证，Bcore 许可核查未闭环。

## dsh 调用时序

dsh 是唯一 Agent。桌面与本机 MCP 共享进程内的 `AppServices`，包括同一个目录、路由、窗口注册表和按需创建的引擎。仅用户手动点 dsh 才启动运行时。以下示例给出 MCP `tools/call` 的 params，操作 ID 由调用方为每个新写动作生成，示例不能用于重放其他任务。

```json
{"name":"app_install","operationId":"install-xhs-1","arguments":{"name":"小红书","timeoutMillis":120000}}
```

1. `app_install` 是 SESSION_CONTROL。可传 name、packageName 或两者。小红书对应 `com.xingin.xhs` 和 `app.com.xingin.xhs`，包名大小写原样保留。未知名称没有包名时返回 `needs_user / UNKNOWN_APP`，带明确包名和新操作 ID 重试。
2. 调度到串行安装执行器，默认预算 120 秒，上限 600 秒，含排队时间。相同包名的进行中请求共用任务。相同 operationId 按 dispatcher 缓存回放，可能一直回放最初的 `in_progress`。**用只读状态工具查询进度**，不要用另一个写请求轮询。进程退出不会续跑未确认的点击。
3. **宿主已有**时查指定包，核对包名、非空签名、原记录签名连续性、版本与设备 ABI。引擎按 HostReference 检查 base、split、当前进程 ABI 和签名，保留宿主代码路径并建立独立数据空间。来源相同且版本未变返回 `already_installed`。已引用的宿主包消失返回 `HOST_SOURCE_MISSING`，保留数据，撤下图标。
4. **宿主无包**时先查 `market.qqdownloader`。未就绪返回 `needs_user / MARKET_NOT_READY`。就绪后通过同一会话管理器离屏打开应用宝，记录可读下载目录基线。用语义树找搜索入口，点击、输入、回读，核对唯一结果行，进入详情，点「安装」或「下载」，确认目标页按钮变化和新下载信号后关闭会话。每步最多 8 秒，启动最多 15 秒，同时受剩余预算约束。遇到多候选、无目标、登录、同意或授权请求停止，返回步骤名。未知动作结果不自动重放。
5. 接管只检查应用宝 guest 的 `files/downloads` 和 `external/Download`、容器 `filesDir/downloads`、可读的公共 Download 根目录。仅考虑基线后新出现的普通 APK 文件。连续两次采样大小相同且非零、归档可解析且目标包名相符才接管。未取得目标返回 `DOWNLOAD_TIMEOUT`。校验原文件后复制到私有只读 staging，记录 SHA-256，重验私有副本，交引擎 ImportedFiles 再检查包集。失败清理本次暂存文件。
6. 引擎登记成功才持久化并发布 READY。桌面装入区显示首次 PENDING、ACQUIRING、VERIFYING、PREPARING 或带原因的阻塞状态。新条目按装入顺序排在三项内置条目之后。图标按宿主包图标、记录 APK 归档图标顺序读取，结果按包名、APK 路径和像素尺寸缓存。dsh 使用纯代码绘制的专属图标。只有两种来源都不可用时才显示占位。桌面重试按内置和动态应用分别路由。
7. 新状态文件保留前 13 行，第 14 行存 appId、排序、下载摘要、Chrome 文件戳和可选引擎登记信息。5 行和 13 行旧文件仍可读取。CatalogBootstrap 创建时同步恢复 READY 与 USER_REMOVED，首帧可直接显示桌面。重启对 dsh 只检查已发布代次标记，对 Chrome 检查稳定 APK 路径与文件戳，文件变化时复核 SHA-256，对应用宝检查稳定下载路径。复核通过不重新发布初始化状态。应用宝丢失时从官方下载配置重试下载，断网时留 WAITING_NETWORK。恢复时不启动 guest。首次打开时按需重新登记，下载包复用原引擎只读代次。

```json
{"name":"app_install_status","arguments":{"packageName":"com.xingin.xhs"}}
```

状态也可按 appId 查。两工具返回 `status`、`phase`、`appId`、`displayName`、`packageName`、`versionName`、`versionCode`、`code`、`message`、`retryable` 和 `desktopEntryVisible`。可见性来自当次目录快照 entries。仅 `installed` 或 `already_installed` 且图标可见才进入打开步骤。`failed` 和 `needs_user` 要向用户报告。装入成功仅证明完成来源和引擎登记，窗口和控件另验。

```json
{"name":"app_open","operationId":"open-xhs-1","arguments":{"appId":"app.com.xingin.xhs","timeoutMillis":15000}}
```

`apps_list` 仅列 READY 且非 dsh 的条目。等 `app_open` 返回 READY，取实际 `sessionId`、`epoch`、`windowId` 调用 `ui_inspect`。核对目标节点和 `treeRevision`，截断时用 `continuationCursor` 作为下一页 cursor。树过期须重新读，动作后须回读目标变化。结束时带新 operationId、sessionId、epoch 调 `session_close`。浏览器专用端口尚未装配。

## 显示与租约

- 一次一个会话，STARTING 和 READY 时第二次打开返回 USER_ACTIVE。虚拟显示按宿主当次 displayMetrics 创建，限制为 OWN_CONTENT_ONLY，ImageReader 只消费并关闭缓冲。
- 管理器在启动前登记期望 appId 和 SessionLease。路由确认装入代次后构造 `DisplayLease(appId, generation, displayId, leaseEpoch)`。后三者必须为正，0 是禁止的默认屏。引擎在调用 kernel 前核对实例和已登记代次。手动请求带租约或离屏请求缺少正确租约都返回 UNSUPPORTED_MODE。
- Accepted 只说明引擎受理。合作式代理加载真实内容后检查 intent、epoch 和 decor 所在屏。注册表绑定当前应用、代次和窗口，等待附着、有效布局及正确 displayId。桥每次按租约重新解析活动窗口，在 UI 线程再次核对窗口、屏幕、树版本和句柄。旧固定窗口构造只为已有 instrumentation 探针保留。
- Agent 用户接管、超时、启动拒绝、错屏或显示撤销后先阻断输入，再卸监听、关目标窗口、释放显示。Agent 请求绝不改用宿主前台重试。手动桌面也通过 guest `MANUAL_FOREGROUND` 请求打开，失败时保留完整错误。控件语义不可用时如实失败，无图像或坐标兜底。

## probe_collect 证据口径

只读调用可指定受控 host。调用方最多等待 4 秒，默认 resolver 最多等待 2 秒。每个无数据的字段为 null，在 `unavailable` 中按字段名附原因。整体恒为 `claim=NOT_CLAIMED`、`evidenceLevel=UNKNOWN`。

| 组 | 字段 | 来源与限制 |
| --- | --- | --- |
| network | networkId、transports、validated、metered、roaming、vpn | 容器主进程活动网络和 NetworkCapabilities，networkId 使用 networkHandle |
| network | dnsServers、privateDnsMode、privateDnsHostname、httpProxy | LinkProperties 的活动情况。strict 表示有指定主机，opportunistic 表示活动且无指定主机，inactive 表示当前未激活。仅拿到链路且没有代理时记 DIRECT |
| network | host、dnsAnswers | InetAddress 系统默认解析，未指定 host 不发查询。无自定义 DNS、代理和 UA |
| performance | launchToWindowReadyMillis、consumed、dropped | 单调时钟从调用 launcher 到确认目标窗。统计最近一次显示的实际消费次数和空取或失败次数。dropped 不能用于推算 FrameTimeline 逾期帧率 |
| performance | crashCount、anrCount | API 30+ 本包系统保留的历史退出记录，含 Java 和 native crash。历史为空、接口不可用或旧系统都留空，无法推断特定 guest 的 30 分钟稳定性 |

没有原生配对、服务端出口、TLS 或系统帧时间线证据。正式判定沿用 `docs/ACCEPTANCE.md` 和原有 probes 离线工具。

## 小米 14 自测清单

1. 记录构建 SHA、HyperOS、API、ABI、屏幕与网络配置。普通安装，检查三项首次装入和 dsh MCP 工具列表。
2. 宿主已装官方小红书时发「安装小红书」。保存装入阶段、包版本和引用路径，核对真实图标、重启恢复、同版本重复请求和卸载来源后的失败。
3. 使用独立干净数据轮，宿主无小红书且应用宝 READY。重复指令，记录应用宝控件树、下载落点、签名、SHA-256、引擎登记和图标。另测错包、换签、断网、超时和授权。失败样本原样归档。
4. 两条路径分别在用户切往宿主草稿页持续输入后才发起离屏冷开，留存外部录像、输入计数、焦点和 IME 记录、目标显示编号以及 ui_inspect 原始回包。错屏、抢焦点、丢字或无法确认都停止。验证第二会话受阻、手动接管及 close 后旧句柄失效。
5. 在 Wi-Fi、蜂窝和用户已有 VPN 或私人 DNS 设置下分别执行 probe_collect。由测试人员留存返回真值的截图及原始 JSON，核对设备实际状态和缺失原因。正式轮次与原生配对另按验收文档执行。

## final4 真机反馈复测清单

1. 三个桌面图标都要留屏幕截图。dsh 应显示蓝底白色鲸形绘制图标，Chrome 和应用宝应来自宿主包或已校验 APK 归档图标，不应是灰色占位。若资产缺失或归档读取失败，记录目录路径和弹窗全文。
2. 手动点击 Chrome 与应用宝，分别记录 guest `MANUAL_FOREGROUND` 的实际结果。失败时核对完整错误和无宿主/安装器回退。真实 guest 启动未经真机验证。
3. Agent 请求走离屏引擎路径，手动请求走 guest 前台路径，两者都禁止宿主和安装器回退。
4. 杀进程再启动，录屏桌面首帧，确认持久化 READY 时不闪装入区。清数据后首次启动应显示正常装入过程。
5. 分别断网和移除一个已记录 APK 文件，再点击重试或启动应用。确认错误弹窗包含应用名、错误码、完整多行 message、appId、source、baseApkPath 与包名，长文案可选中，并通过「复制错误」粘贴核对。NotReady 与 Unsupported 同样检查完整显示。

当前工作区缺少 Chrome APK 资产和 dsh 运行时清单/包体。代码复测尚不能替代含这些受信任资产的 Muse 独立构建与真机截图。

## 未闭环与风险

- `BcoreBridge` 已注入真实 Bcore 内核桥，但真实 `:guest0` 和 `:guest1` 的启动、跨进程 IPC 登记、窗口归属校验和语义桥未闭环。现有 app 使用同进程 `GuestViewBridge`，尚未接入真实 `GuestUiChannel`，没有以 `InProcessGuestUiChannel` 冒充跨进程实现。系统后台启动策略、后继窗口及焦点仍需实机验证。
- 当前仓库工作树没有 `app/src/main/assets/preinstalled/chrome/base.apk`，也没有 dsh runtime manifest/zip。Chrome 预装落盘与 dsh 首次装入需要 Muse 打包时带入受信任资产。应用宝真实文案、搜索触发方式和下载开始信号未真机核验。关闭窗口后下载能否继续、scoped storage 可读范围与实际落点均待确认。下载接管只处理单 APK，缺必需 split 会拒绝。应用宝 CDN 的 Android UA 与官方详情页 Referer 已恢复，仍待真机复测。
- 小红书没有钉死官方签名，只检查签名存在和历史连续性。首次信任和外部可读目录中文件的来源归属仍有风险。需要账号、许可或系统交互时不绕过。
- 引擎登记与目录文件各自发布，进程在两次写入间被杀可能留下未关联文件。未完成任务没有跨进程自动续跑保证。性能、稳定性和网络对等均未测。
