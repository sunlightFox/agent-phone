# S4 dsh 与 MCP 集成

## APK 资产组装

dsh 是手机上唯一的 Agent。JS 闭包由 app/src/arm64/assets/dsh（x64 模拟器为 app/src/x64/assets/dsh，见 docs/X64-EMULATOR.md） 随 APK 捆绑。构建前在仓根离线执行：

    python3 scripts/build-dsh-assets.py
    python3 scripts/build-dsh-assets.py --verify

Git 只跟踪组装脚本、seed 和资产目录说明。gitignore 排除生成的 runtime.zip、manifest.json 和 app/src/arm64/jniLibs/arm64-v8a/*.so。

源包优先使用 --source-zip PATH，其次取环境变量 DSH_RUNTIME_SOURCE_ZIP，默认查找旧容器的 ~/workspace/agent-container-v02/work/src-v107/app/src/arm64/assets/dsh-runtime.zip。源包 SHA-256 钉死为 a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64。脚本只使用 Python 3 标准库。源包缺失或摘要不符时退出，不联网下载。--allow-unpinned 仅跳过源 ZIP 摘要检查，Node 和依赖的摘要仍需匹配脚本固定值。--verify 无需源 ZIP，可复核 ZIP、manifest 与 JNI 文件数量、位置和 SHA-256。

固定版本 dsh0.3.0-rc.5-node24.24.0-v7-agentphone2 使用 Termux nodejs-lts 24.24.0（aarch64，Android bionic）和 dsh 0.3.0-rc.5 裁剪闭包。脚本把 node 和 9 个共享库从 runtime.zip 提出为 jniLibs 原生文件，源字节不变。将 certs/ca-certificates.crt 映射为 ca/ca-bundle.pem，保留 licenses，加入 seed 和资产说明。条目排序，固定时间戳和文件模式。旧 ZIP 压缩约 64 MB、展开约 188 MB，Node 与 9 库原始合计 94,732,608 B（约 94.7 MB）。最终 runtime.zip、JNI 与 APK 体积以 Muse 运行脚本输出为准，不能声称该预估是实测新体积。

Node MIT 原文在 LICENSE-node.txt，dsh 的 MIT 原文和依赖包 LICENSE/NOTICE 随 node_modules 保留。原生库许可文本在 licenses/，包括 libc++、OpenSSL、c-ares、ICU、SQLite 和 zlib。Mozilla 根束来自 MPL-2.0 certdata。UNRESOLVED：Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属本地无原文证据，二进制再分发义务未核，对外发版前须闭环。清单 source、license 和包内说明记录该风险。

## final2 原生文件契约

按 arm64-v8a 生成 manifest.json、runtime.zip 和 app/src/arm64/jniLibs/arm64-v8a/ 下的 10 个普通文件：libnode.so、libc++_shared.so、libcares.so、libcrypto.so、libicudata.so、libicui18n.so、libicuuc.so、libsqlite3.so、libssl.so、libz.so。ZIP 中不含 Node 或 lib/。manifest 的 nodePath 是 libnode.so，entryPath 是 node_modules/@deepseek-ai/dsh/lib/bin.js。entryPath、CA、executables 和其他闭包文件按路径、长度、SHA-256 记录在 ZIP 清单里。JNI 文件在 build-dsh-assets.py 固定十个摘要表中独立校验，避免生成清单用自身 SHA 证明自身正确。exec 位仅适用于 ZIP 内执行程序和 .node 原生模块。

Node ELF 及依赖保留旧容器的原始 ELF 字节。原始 DT_NEEDED 包含 libcrypto.so.4、libssl.so.4、libicudata.so.79、libicui18n.so.79、libicuuc.so.79 和 libz.so.1。另在 filesDir/dsh/native-links 建这 7 个名称到 nativeLibraryDir 内文件的符号链接，其中 node 指向 libnode.so。其余 JNI 库本身已是无版本后缀名称。LD_LIBRARY_PATH 包含 nativeLibraryDir 和 native-links，PATH 包含这两个目录以及代次 bin。创建或核实任何链接失败都中止准备并带出路径和异常。

app/build.gradle.kts 设置 jniLibs.useLegacyPackaging=true，Manifest 显式设置 android:extractNativeLibs=true。运行时读取 applicationInfo.nativeLibraryDir，校验 10 个真实文件的存在、可读性和非零长度，以及 Node 执行位。若安装 APK 没有提取真实文件，返回 nativeLibraryDir 的绝对路径、exists、canExecute、length 和提取配置提示，不尝试执行 filesDir 中的旧 Node。Node entry 文件仍位于已校验的运行时代次内。DSH_WEB_HOST、DSH_WEB_PORT、SSL_CERT_FILE 和 MCP 环境变量语义保持。

## 选型记录

final2 保持 targetSdk 35，通过 Android 安装的 nativeLibraryDir 执行原生 Node，不依赖私有数据目录的可执行位。降至 targetSdk 28 虽可回避本次 filesDir 执行限制，却会带来 Play target API 要求、Android target 行为变化和后续版本兼容代价，不能解决 16 KB 页设备兼容性，也不符合旧容器引擎偏好 target 28 的目标约束。nativeLibraryDir 与 JNI 提取同时解决 Node 和九个 DT_NEEDED 依赖落位；单搬 Node 会留下 linker 找不到依赖的问题。这里用符号链接保留已验证 ELF 内容，避免无 patchelf 环境下改写 dynstr、SONAME 或 DT_NEEDED，也不假设 AGP 能打包 .so.4 / .so.79。代价和待验证项是安装后 JNI 提取、HyperOS 链接策略以及 filesDir 中 .node addon 的 dlopen 行为。

## 首启和升级

AndroidCatalog 把 applicationInfo.nativeLibraryDir 传给 RuntimePreparer。代次仍在 filesDir/dsh/runtime，home、workspace、tmp 仍为可写数据。final1 的代次含 node 与 lib/，不满足 final2 的 manifest 摘要、nodePath 和文件树契约，识别为过期后发布新代次。旧代次不删除。home 和 workspace 不迁移、不清理，既有 seed 文件优先保留。每次 prepare 都重新检查 nativeLibraryDir，并将覆盖安装后路径改变的旧符号链接重新指向新安装目录。

新代次先暂存 ZIP 再流式展开。默认上限为压缩 128 MiB、展开 320 MiB、单文件 128 MiB、清单 8 MiB、40,000 个条目。拒绝路径穿越、重复路径、未声明文件、符号链接和特殊文件。按大小、SHA-256、ABI、CA 有效期和 preset 引用核验，再原子更新 current。失败保留旧指针与用户目录，清理本次临时目录。

## 会话、环境和诊断

dsh 以普通桌面图标打开同进程的非导出 Web Activity。会话管理器复核运行时和 CA，生成随机 bearer，启动 MCP 并完成握手，然后使用 nativeLibraryDir 中的 Node 启动 web profile，等待带令牌的本机 URL。只接受 loopback Web URL。MCP/Web bearer 仅经 Node 环境传递，日志和错误均脱敏。PATH 默认包含 nativeLibraryDir、native-links、generation/bin，LD_LIBRARY_PATH 包含 nativeLibraryDir、native-links。HOME、DSH_HOME、TMPDIR、NODE_EXTRA_CA_CERTS、SSL_CERT_FILE、MCP_ENDPOINT、MCP_TOKEN 和 DSH_WEB_* 继续使用原语义，TLS 校验保持开启。

任意阶段异常显示异常类名和真实 message，并经现有 Redaction 脱敏。START_FAILED 还显示 Node 绝对路径、exists、canExecute、length。errno 13 / EACCES 会补充 W^X、SELinux 与提取提示。进程提前退出时显示 exitCode 及本进程 node.log 尾部至多六行、总长受限且已脱敏。长报错页支持滚动。失败必须如实呈现，不伪报成功。

## Muse 构建前步骤

从仓根离线运行上述两条 Python 命令。第一条从固定 SHA 源 ZIP 生成 app/src/arm64/assets/dsh（x64 模拟器为 app/src/x64/assets/dsh，见 docs/X64-EMULATOR.md）/runtime.zip、manifest.json 和 app/src/arm64/jniLibs/arm64-v8a 下 10 个文件。第二条复核落位与摘要。预期生成 libnode.so 和 9 个 *.so，不应出现 *.so.4 或 *.so.79 文件名；runtime.zip 中不应含 node 或 lib/。二进制原始字节应只进入 jniLibs，不进入 ZIP。Muse 负责运行脚本、独立构建测试并检查最终资产数字。资产说明见 app/src/arm64/assets/dsh（x64 模拟器为 app/src/x64/assets/dsh，见 docs/X64-EMULATOR.md）/README.md。

## 真机验收

Muse 构建 APK 后覆盖安装到小米 14，检查原有配置与 workspace 保留、点 dsh 不再 START_FAILED、Node 实际启动并显示 web 页面。使用已有模型配置发消息，确认真实回复；切出再切回，确认会话没有关闭。检查 nativeLibraryDir 文件及符号链接。若 run-as 不可用，按 DEVICE-SELFTEST.md 的 APK 路径和 APK Analyzer 观察步骤替代。包内 node-addon-system 和 koffi 的 .node 插件在 filesDir 的 dlopen 是否失败需单列记录。若失败，截图保留错误码、errno、路径和文件状态。

独立 :dsh 进程、按任务活跃度退出、真实离屏工具往返、网页断开后的上游任务续跑和升级占用仍待验证。对外分发前须完成 Termux 许可核查。

## MCP HTTP 与 JSON-RPC 边界

`:mcp` 是纯 Kotlin JVM 适配层，只把 `bridge` 的 `ToolRegistry` 和 `ToolDispatcher`
暴露为本机 MCP，不参与推理、调度或 UI。`StreamableHttpCore` 接收 method、path、headers
和 body，返回纯数据 `HttpResponse`。服务端只绑定 `127.0.0.1`，请求需要 bearer token，
比较使用常量时间算法。缺少 `Origin` 允许本机原生客户端，只允许 loopback Origin，其他来源拒绝。

协议支持 `2025-03-26` 与 `2024-11-05`，未知版本回退到最新并如实返回，initialize
生成 `Mcp-Session-Id`，后续请求校验会话。支持 `notifications/initialized`、`ping`、
`tools/list` 和 `tools/call`，工具调用透传 `operationId`。解析失败、非法请求、未知方法或
工具、参数错误分别返回 JSON-RPC `-32700`、`-32600`、`-32601`、`-32602`。未知通知
（无 `id`）返回 HTTP 202 和空正文。工具参数错误按 `isError` 与 `content.code` 识别，
其他执行错误保留结构化结果。

HTTP 按 `Content-Length` 读满字节后解码 UTF-8，状态行使用对应原因短语，拒绝含 CR 或
LF 的请求头值和响应头值。JSON 限制深度与字节数，拒绝尾随垃圾和重复键（含首值为
null）。MCP token 无公开读取接口，不写日志或错误消息。

## 容器 MCP 工具

生产 `AndroidDshSessions` 给 `ToolRegistry.builtIns` 传齐目录、应用管理、会话、控件桥和浏览器端口，并注册 `probe_collect`、`fs_list` 和 `fs_read`。文件工具根目录是应用 `filesDir`，路径均相对该目录。自检仍走 `VerifiedLoopbackMcp.verifyTools()` 的真实回环握手，预期返回 **20**。工具列表说明可请求的操作。能否执行由调用时的目录、引擎和真实窗口决定。自检结束会释放握手会话，dsh 客户端另行初始化。

`tools/call` 的 `result.structuredContent` 和 `result.content[0].text` 中的 JSON 内容相同。执行错误带 `isError=true` 和 `code`，包括带阻碍码的 `needs_ui_action`。拿到安装结果即保存 `installId`。参数无效仍返回 JSON-RPC `-32602`。写请求可在 params 或 arguments 传非空 `operationId`，两处同时提供时必须一致。缺省时服务端按请求生成 UUID。相同工具和显式 ID 在本轮分发器最近 512 条写结果内复用第一次结果，包括未知结果。新动作须换 ID，RPC id 不能代替操作 ID。自动生成的 ID 不提供跨请求去重。已返回的 `in_progress` 要用状态工具续查。

下表中“租约”指 `sessionId, epoch`，“动作引用”指租约加 `windowId, treeRevision, handle`。除 `apps_list` 外均接受可选 `timeoutMillis`，默认 10000 毫秒，限制在 100–60000 毫秒。表中列常见错误，实际引擎错误码原样保留。等待写结果超时且无法断定是否已执行时返回 `UNKNOWN_OUTCOME`，不要重放。

| 工具 | 输入 | 主要输出 | 常见错误码 | 副作用 |
| --- | --- | --- | --- | --- |
| `apps_list` | 无 | `apps[]` 含未就绪项和标记自身的 dsh | 目录读取异常时 `UNKNOWN_OUTCOME` | 只读 |
| `app_install` | `packageName?`、`appName?`、`source?`、`apkPaths?` | 安装结果和 `installId` | `HOST_PACKAGE_NOT_FOUND`、`INVALID_PACKAGE`、`SOURCE_UNAVAILABLE`、`SIGNING_MISMATCH`、`ENGINE_UNAVAILABLE` | 引用或导入并发布目录，下载分支尝试离屏打开来源 |
| `app_install_status` | `installId` | 同一请求的最新安装结果 | 未知 ID 为 `NOT_READY`，保留原装入错误 | 只读 |
| `app_uninstall` | `appId` | `uninstalled`，回读目录已移除 | `NEEDS_USER`、`NOT_INSTALLED`、`IO_FAILURE` | 关闭会话，撤销容器实例及数据，内置项记录用户删除 |
| `app_stop` | `appId` | `stopped` 或 `already_stopped` 及说明 | `NOT_INSTALLED`、`ENGINE_UNAVAILABLE`、`UNKNOWN_OUTCOME` | 关闭离屏会话和引擎实例，保留登记 |
| `app_open` | `appId` 或 `packageName` 二选一 | READY 的 `session` | `NOT_INSTALLED`、`NOT_READY`、`USER_ACTIVE`、`ENGINE_UNAVAILABLE`、`DISPLAY_REJECTED`、`TIMEOUT` | 按需登记，只离屏启动 |
| `session_status` | 租约 | `session` | `SESSION_EXPIRED` | 只读 |
| `session_close` | 租约 | `closed=true`、CLOSED 的 `session` | `SESSION_EXPIRED`、`UNKNOWN_OUTCOME` | 撤销租约、关闭目标窗口、释放显示，回读状态 |
| `ui_snapshot` | 租约、`windowId?`、`cursor?`、`maxNodes?` | `snapshot` | `ENGINE_UNAVAILABLE`、`SESSION_EXPIRED`、`STALE_TREE` | 只读语义树 |
| `ui_inspect` | 同 `ui_snapshot` | 同 `ui_snapshot`，兼容旧名 | 同 `ui_snapshot` | 只读 |
| `ui_wait` | 租约，`text`、`resourceId`、`role` 至少一项 | `matched=true` 和命中页 `snapshot` | `TIMEOUT`、`AMBIGUOUS_NODE`、`ENGINE_UNAVAILABLE` | 只读，条件同时精确匹配 |
| `ui_click` | 动作引用 | 动作结果 | `STALE_TREE`、`UNSUPPORTED_SEMANTICS` | 点击目标控件 |
| `ui_scroll` | 动作引用、`direction?` 为 forward 或 backward，兼容旧 `forward` 布尔量 | 动作结果 | `STALE_TREE`、`UNSUPPORTED_SEMANTICS` | 语义滚动，默认向前 |
| `ui_input` | 动作引用、`text` | 动作结果，密码不回显 | `STALE_TREE`、`UNSUPPORTED_SEMANTICS` | 设置目标文本 |
| `ui_back` | 动作引用，handle 可省 | 动作结果 | `STALE_TREE`、`SESSION_EXPIRED` | 仅在目标窗口派发返回 |
| `browser_open` | 无必填参数 | Chrome 离屏 `session` | `NOT_READY`、`SOURCE_UNAVAILABLE`、`ENGINE_UNAVAILABLE` | 与 `app_open` 同一路径 |
| `browser_navigate` | Chrome 租约和 HTTP(S) `url` | 需核验最终地址才可返回 verified 和 url | 当前为 `NOT_READY` | 导航语义尚未接入，当前不派发 |
| `probe_collect` | `host?` | 网络、DNS、代理和最近离屏统计，`claim=NOT_CLAIMED` | 字段不可用时带 reason | 只读真数据采集 |
| `fs_list` | `path?`、`recursive?`、`maxDepth?`、`offset?` | `entries[]`、总数、截断标志和续页 offset | `PATH_DENIED`、`NOT_FOUND`、`NOT_DIRECTORY`、`IO_ERROR` | 只读容器 files 目录 |
| `fs_read` | `path`、`offset?`、`limit?` | UTF-8 文本页、文件大小、截断标志和续读 offset | `PATH_DENIED`、`NOT_FOUND`、`NOT_FILE`、`BINARY_FILE`、`INVALID_RANGE`、`IO_ERROR` | 只读容器 files 目录 |

### 返回字段与续点

- `apps[]` 含 appId、displayName、packageName、ready、source、versionName、versionCode、state、errorCode、errorMessage、isSelf。未获得的字段为 null。state 是目录装入阶段，ready 要求记录可用且阶段为 READY。桌面仍只发布就绪项。已删除项不出现在列表，`builtin.dsh` 标记 `isSelf=true`，禁止 Agent 打开、停止或撤销自身。
- `session` 含 sessionId、epoch、appId、state、windowId、displayId。`snapshot` 含 sessionId、epoch、windowId、treeRevision、nodes、truncated、continuationCursor。默认每页 256 个节点，上限 512。truncated 时把 continuationCursor 原样传给下一次 cursor。节点含 handle、parentHandle、role、className、text、contentDescription、resourceId、bounds（left/top/right/bottom）、visible、enabled、editable、checked、selected、focused、availableActions、password。密码节点 text 恒为 null。
- 动作结果给出 status、evidence 或 detail、code、treeRevision、nextStep。时间允许时追加 readback（窗口、回读页节点数、截断标记），没有新版本证据时 treeRevision 为 null。`verified` 只证明 evidence 描述的回读变化，仍要用 `ui_snapshot` 核对业务目标。`dispatched_unverified` 不能判成功。`rejected` 看 code，`STALE_TREE` 重读再选句柄。`unknown_outcome` 查会话和页面，禁止自动重放。所有 ui 工具都可能因无 guest Activity 返回 `ENGINE_UNAVAILABLE`，失效租约返回 `SESSION_EXPIRED`。
- 安装结果给出 installId、status、appId、code、message、nextSteps。目录及登记回读成功才有 `installed`。等待超过请求上限或 1500 毫秒中较短者时返回 `in_progress`，工作队列继续执行。同步和异步结果都可查。`failed` 看错误码。`needs_ui_action` 另有来源 `targetAppId`，离屏打开成功才附 session。下载和后续装入由 dsh 分步发起，旧 ID 不会自动跟踪新请求。

### 装入小红书示例

1. `apps_list` 查目录。缺少时请求 `app_install {"packageName":"com.xingin.xhs","source":"auto"}`。auto 优先通过 PackageManager 按包名查可见宿主包，host_reference 只查宿主。未安装与 Android 包可见性限制可能无法区分。宿主引用交给引擎 HostReference，保留宿主原包。
2. auto 未找到宿主包时尝试离屏打开应用宝。只有名称时可传 `{"appName":"小红书","source":"yingyongbao"}`。工具不维护名称到包名的映射。也可显式选 chrome。先看 needs_ui_action 的 code。市场或 Chrome 尚未装好时先处理 NOT_READY，内核不可用时报告 ENGINE_UNAVAILABLE 并停止。不得声称已下载。
3. 内核和窗口接通后，复用返回的 session，或先 `app_open` 打开 market.qqdownloader 或 browser.chrome。用 `ui_snapshot` 找搜索框，按句柄输入包名或「小红书」，点击、回读并确认官方来源和下载结果。系统安装、授权、选择器需要用户处理时停止，不代为确认。
4. 实际取得可读 APK 后用 `app_install` 传 `source=apk_path` 和 `apkPaths`，数组首项为 base，后续为 split。检查绝对路径、普通文件、可读性和 .apk 后缀，复用 AndroidHostPackageProbe.inspect 解析 base，交给 ImportedFiles 校验和导入。若用户已在宿主安装，也可改用 host_reference 复查。查询新 installId 并回读 `apps_list`。结束或换目标前 `session_close`。

### 当前生产边界

桌面和 MCP 共用同一惰性 SingleAdapterEngine、启动路由和串行工作队列。普通包以 `guest.` 加区分大小写的包名稳定派生 appId（大写字母转为短横线加小写），Chrome 与应用宝保留原 ID。装入核对引擎 AVAILABLE 登记的包身份、来源和代次，并核对目录可见性。契约尚无文件导入专用 BootstrapSource，落盘文件沿用 PREINSTALLED_PACKAGE 的文件路由，MCP 标明 apk_path。目录与引擎未实现跨模块事务。撤销失败或回读仍登记时保留目录。撤销成功才删除目录或写内置删除标记，后续回读不符时报 UNKNOWN_OUTCOME。app_stop 核实 close 返回和会话关闭，未登记且无会话时直接报告未运行。EngineStatus 只能查登记，无法独立证明进程退出。

应用通过 `NewBlackboxKernel(BcoreBridge)` 注入 Bcore 引擎桥，不再使用 SingleAdapterEngine 的默认 `UnavailableKernel`。来源缺失、校验失败、未就绪等更早的失败优先原样报告。引擎即使 Accepted 也要等待私有 VirtualDisplay 上真实目标窗口通过核验。当前 app 有同进程 `GuestViewBridge` 和窗口注册路径，但没有真实 Binder 或等价跨进程 `GuestUiChannel`，也没有完成 `attachGuestUiChannel` 的生产接线；`:guestN` 真实 guest 启动和语义操作尚未闭环。Chrome 还缺可核实提交与重定向最终 URL 的导航语义。全路径禁止宿主启动、默认屏回退、截图识别和伪造结果。

installId 记录、引擎 registry 和非内置目录是进程内状态。Android 进程重启后非内置应用需重新登记，文件留存不能证明登记仍有效。BootstrapPersistence 只管理内置项，内置宿主引用可恢复，MCP 显式导入的 APK 目录变更也只在进程内。升级保留已有 workspace 和 seed 文件，真机要分别核对实际加载的指引与实时 tools/list。


## final4 来源、图标与重启边界

Chrome 预装 APK 首次校验时流式复制到 `filesDir/preinstalled/chrome/base.apk`，同时核对清单 SHA-256、包名、签名、版本和 ABI，并把真实路径、长度和校验收据持久化。以后只做文件存在、长度和清单收据的廉价校验。旧 `assets://` 记录会在下一次启动时迁移，路由仍保留 `assets://` 拒绝作为防御分支。应用宝下载文件使用 `filesDir/bootstrap/com.tencent.android.qqdownloader-<versionCode>.apk`，已有文件和记录有效时直接恢复 READY。

CatalogBootstrap 在创建时同步读取三款记录。有效 READY 和 USER_REMOVED 会先种入 CatalogStore，再为缺失或廉价校验失败的单项提交异步工作。因此首帧快照可以完整，dsh READY 不执行 runtime prepare，Chrome 不重复复制/哈希，应用宝不重复下载。缺失一款不会把其他 READY 项打回 PENDING。

桌面图标由记录来源选择。已落盘 APK 使用 `ApkIcon`，desktop 在线程池中通过归档 `ApplicationInfo` 读取图标并按路径、修改时间缓存。宿主引用使用 `PackageIcon`。dsh 使用深色品牌块。Chrome 和应用宝点击会登记 `ImportedFiles` 并调用 `MANUAL_FOREGROUND`，guest 启动失败时完整报告失败，不回退宿主应用或系统安装器。guest 真启动未经真机验证。Bcore `libblackbox.so` 当前是从旧 v0.4.81 包提取的预编译文件，尚未证明与 vendored 源码同源，待 NDK 正式重编，许可核查未闭环。

为覆盖进程重启后首次手动点击，engine 的导入代次会读取 `filesDir/packages/<appId>` 中已发布的最高代次再递增，避免内存 registry 清空后撞上旧目录。这只解决登记目录冲突，不代表内核已经可用。
