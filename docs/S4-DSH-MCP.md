# S4 dsh 与 MCP 集成

## APK 资产组装

dsh 是手机上唯一的 Agent。JS 闭包由 app/src/main/assets/dsh 随 APK 捆绑。构建前在仓根离线执行：

    python3 scripts/build-dsh-assets.py
    python3 scripts/build-dsh-assets.py --verify

Git 只跟踪组装脚本、seed 和资产目录说明。gitignore 排除生成的 runtime.zip、manifest.json 和 app/src/main/jniLibs/arm64-v8a/*.so。

源包优先使用 --source-zip PATH，其次取环境变量 DSH_RUNTIME_SOURCE_ZIP，默认查找旧容器的 ~/workspace/agent-container-v02/work/src-v107/app/src/arm64/assets/dsh-runtime.zip。源包 SHA-256 钉死为 a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64。脚本只使用 Python 3 标准库。源包缺失或摘要不符时退出，不联网下载。--allow-unpinned 仅跳过源 ZIP 摘要检查，Node 和依赖的摘要仍需匹配脚本固定值。--verify 无需源 ZIP，可复核 ZIP、manifest 与 JNI 文件数量、位置和 SHA-256。

固定版本 dsh0.3.0-rc.5-node24.24.0-v7-agentphone2 使用 Termux nodejs-lts 24.24.0（aarch64，Android bionic）和 dsh 0.3.0-rc.5 裁剪闭包。脚本把 node 和 9 个共享库从 runtime.zip 提出为 jniLibs 原生文件，源字节不变。将 certs/ca-certificates.crt 映射为 ca/ca-bundle.pem，保留 licenses，加入 seed 和资产说明。条目排序，固定时间戳和文件模式。旧 ZIP 压缩约 64 MB、展开约 188 MB，Node 与 9 库原始合计 94,732,608 B（约 94.7 MB）。最终 runtime.zip、JNI 与 APK 体积以 Muse 运行脚本输出为准，不能声称该预估是实测新体积。

Node MIT 原文在 LICENSE-node.txt，dsh 的 MIT 原文和依赖包 LICENSE/NOTICE 随 node_modules 保留。原生库许可文本在 licenses/，包括 libc++、OpenSSL、c-ares、ICU、SQLite 和 zlib。Mozilla 根束来自 MPL-2.0 certdata。UNRESOLVED：Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属本地无原文证据，二进制再分发义务未核，对外发版前须闭环。清单 source、license 和包内说明记录该风险。

## final2 原生文件契约

按 arm64-v8a 生成 manifest.json、runtime.zip 和 app/src/main/jniLibs/arm64-v8a/ 下的 10 个普通文件：libnode.so、libc++_shared.so、libcares.so、libcrypto.so、libicudata.so、libicui18n.so、libicuuc.so、libsqlite3.so、libssl.so、libz.so。ZIP 中不含 Node 或 lib/。manifest 的 nodePath 是 libnode.so，entryPath 是 node_modules/@deepseek-ai/dsh/lib/bin.js。entryPath、CA、executables 和其他闭包文件按路径、长度、SHA-256 记录在 ZIP 清单里。JNI 文件在 build-dsh-assets.py 固定十个摘要表中独立校验，避免生成清单用自身 SHA 证明自身正确。exec 位仅适用于 ZIP 内执行程序和 .node 原生模块。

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

从仓根离线运行上述两条 Python 命令。第一条从固定 SHA 源 ZIP 生成 app/src/main/assets/dsh/runtime.zip、manifest.json 和 app/src/main/jniLibs/arm64-v8a 下 10 个文件。第二条复核落位与摘要。预期生成 libnode.so 和 9 个 *.so，不应出现 *.so.4 或 *.so.79 文件名；runtime.zip 中不应含 node 或 lib/。二进制原始字节应只进入 jniLibs，不进入 ZIP。Muse 负责运行脚本、独立构建测试并检查最终资产数字。资产说明见 app/src/main/assets/dsh/README.md。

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
