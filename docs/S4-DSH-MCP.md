# S4 dsh 与 MCP 集成

## APK 资产组装

dsh 是手机上唯一的 Agent。arm64 运行时通过 `app/src/main/assets/dsh/` 随 APK
捆绑。构建前在仓根执行以下两步。Git 只跟踪组装脚本、seed 和资产目录说明，
`.gitignore` 排除生成的 `runtime.zip`、`manifest.json`。

```sh
python3 scripts/build-dsh-assets.py
python3 scripts/build-dsh-assets.py --verify
```

脚本只用 Python 3 标准库，源包优先使用 `--source-zip PATH`，其次取环境变量
`DSH_RUNTIME_SOURCE_ZIP`，默认查找旧容器的
`~/workspace/agent-container-v02/work/src-v107/app/src/arm64/assets/dsh-runtime.zip`。
源包 SHA-256 钉死为
`a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64`。
源包缺失或摘要不符时退出，不联网下载。`--allow-unpinned` 仅跳过源摘要钉死检查，
清单仍记录实际摘要。`--abi` 默认为 `arm64-v8a`，修改声明不会转换二进制。
`--out-dir` 可指定独立产物目录。`--verify` 只读已有产物，逐文件核对大小、摘要、
路径、执行位、必需文件、preset 依赖与 PEM 证书块，无需原始 ZIP。

固定版本 `dsh0.3.0-rc.5-node24.24.0-v7-agentphone1` 使用 Termux nodejs-lts
24.24.0（aarch64，Android bionic）、`lib/` 原生库和 dsh 0.3.0-rc.5 裁剪闭包。
源包内容按字节保留，将 `certs/ca-certificates.crt` 改名为 `ca/ca-bundle.pem`，
加入 `seed/` 与 `licenses/AGENT-PHONE-ASSETS-NOTICE.txt`。条目按目标路径排序，
固定 Unix 文件模式 0755/0644 和 1980-01-01 零点时间戳，使用 DEFLATE 等级 9。
相同输入和压缩工具链可复现。每份 arm64 资产压缩约 64 MB、展开约 188 MB，
实际体积以脚本输出为准。

Node 的 MIT 原文在 `LICENSE-node.txt`，dsh 的 MIT 原文和依赖包的 LICENSE/NOTICE
随 `node_modules/` 保留。原生库许可文本在 `licenses/`，涵盖 libc++
（Apache-2.0 WITH LLVM-exception）、OpenSSL（Apache-2.0）、c-ares（MIT）、
ICU（Unicode-3.0）、SQLite（Public Domain）和 zlib（zlib）。Mozilla 根束来自
MPL-2.0 certdata。保留上游 `licenses/NOTICE.txt` 和 `licenses/MISSING-LICENSE-TEXTS.txt`。
**UNRESOLVED** — Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属
本地无原文证据，二进制再分发义务未核，对外发版前须闭环。清单的 `source`、
`license` 及新增说明均记录这一未决项。

## 资产契约

构建侧按 ABI 提供一份 `app/src/main/assets/dsh/manifest.json` 和一份
`app/src/main/assets/dsh/runtime.zip`。ZIP 根目录与 `files[].path` 一一对应。
设备用 `Build.SUPPORTED_ABIS` 首选 ABI 核对清单，缺失或不匹配时报告
`ABI_MISMATCH`。任一随包资产缺失时报告 `RUNTIME_MISSING`。

| 清单字段 | 类型及用途 |
| --- | --- |
| `version`、`abi`、`source`、`license` | 非空字符串。锁定闭包版本、ABI、来源和许可 |
| `nodePath`、`entryPath` | 分别为 `node`、`node_modules/@deepseek-ai/dsh/lib/bin.js` |
| `files` | `[{ "path": string, "size": integer, "sha256": string }]`。大小为非负字节数，摘要为 64 位十六进制 |
| `executables` | 需要设置执行位的相对文件路径数组。Node 文件自动设置执行位 |
| `provides` | `node_modules/` 顶层含 `package.json` 的包名，保留 scope |
| `presets` | `[{ "name": string, "references": [string] }]`。每项引用须由 `provides` 声明 |

`nodePath`、`entryPath`、`ca/ca-bundle.pem` 和 `executables` 中的每个文件都必须列入
`files`。可选种子文件列在 `seed/` 下，安装时去掉该前缀写入 `DSH_HOME`。已有用户文件
优先保留。使用独立的临时种子源执行 `linkOrCopy`，避免用户写入破坏运行时代次。硬链接后的
校验失败会删除候选文件并阻断发布。创建链接失败才走同目录校验复制。ZIP 中的 `.lock`
文件或目录跳过，清单不得声明它们。`COMPLETE` 和 `.asset-manifest` 由发布器管理。
组装阶段直接拒绝含 `.lock` 段的路径。原有执行位、Node、`.node` 原生模块及
`lib/` 下的共享库列入 `executables`。脚本读取 dsh-web-app 的 standard、chat、
minimal、ptc、cordis 等全部 `presets/*.patch.yml`，排除标有 `disabled: true` 或
`disabled: !!js` 的插件行，将插件子路径归一为包名，列出跳过的非包名值。
引用缺失时逐项报错，阻止生成新产物。

## 首启与点击

- 首启在 bootstrap 的单线程 executor 上校验并准备，使用 `filesDir/dsh`，运行时代次在
  `runtime/`，可写目录为 `home/`、`workspace/` 和 `tmp/`。首启过程不会启动 Node 或
  MCP。全量复核当前完整代次的清单指纹、文件、执行位、CA 和 preset 后可直接复用。
- 新代次先暂存压缩包，再流式展开。普通 ZIP 的默认上限为压缩 128 MiB、展开 320 MiB、
  单文件 128 MiB、清单 8 MiB、40,000 个条目。拒绝路径穿越、重复路径、未声明文件、符号
  链接及其他特殊文件。按大小、SHA-256、ABI、CA 有效期与 preset 引用依次核验，列出缺失
  的引用。目标代次复验并完成种子安装后，`AtomicGenerationPublisher` 原子更新 `current`，
  通过 `COMPLETE` 识别完整代次。失败保留旧指针并清理本次暂存和新写入的种子文件。
- dsh 使用稳定标识 `builtin.dsh`，沿用普通桌面格子和 `LaunchRequest`。路由按
  `LOCAL_RUNTIME` 分发，工作线程使用 application Context 和 `FLAG_ACTIVITY_NEW_TASK`
  打开同进程、非导出的 Activity。只接受手动桌面请求。其他 App 的启动走原有路由。
- Activity 显示通用加载状态，按需取得进程内会话管理器。管理器复核资源与 CA，生成至少
  32 字节随机 bearer，启动 MCP 并握手自检，再启动 Node 并等待带令牌的本机 Web 地址。
  `Accepted` 表示宿主页请求已受理。启动异常、Web 超时、MCP 无工具和
  `PROCESS_DIED` 各自报告，失败路径清理当轮进程与 MCP。
- WebView 开启 JavaScript 与 DOM storage，关闭文件和内容访问、混合内容。导航仅允许
  `127.0.0.1`、`localhost` 的 HTTP(S)，清单中的明文例外也仅覆盖这两个主机。返回键优先
  回退页面历史，Activity 销毁时缓存同一会话页面状态，Node 和 MCP 继续运行。进程存活且
  本机 Web 可达时复用会话。会话管理器的 `stop()` 和进程死亡监控都会关闭 MCP 并撤销凭据。
  Web 和 MCP 健康检查只证明本地服务就绪，模型状态独立为 `UNVERIFIED`，模型配置和报错
  由 dsh 上游页面负责。

## Web 启动与鉴权

Node 在 `workspace/` 下按以下参数启动。缺少 web profile 时 dsh 会直接退出。

```text
node --expose-internals <entry> --profile web --no-open --host 127.0.0.1 --port <port>
```

1. 未鉴权访问根路径会收到 401。启动器从合并的 stdout/stderr 按行识别
   `dsh web: http://127.0.0.1:<port>/?token=<进程令牌>`，只接受分配给本进程的端口。
   地址只保存在内存，日志整行脱敏，其后回显的令牌值也会被替换。错误消息及会话
   字符串不包含鉴权地址。
2. 会话管理器等待地址并用它发起 GET，禁用缓存和自动跳转。进程存活且响应为
   200–399 时返回 `Running`。宿主冷启动到监听实测约 16–18 秒，等待地址和探测
   共用 90 秒时限。未捕获或探测超时报 `WEB_TIMEOUT`，不尝试无令牌根路径。
3. WebView 首次加载同一个 `Running.webUrl`，dsh 返回 303，写入 cookie 后跳转到
   `/`。复用进程也用内存里的带令牌地址探测。进程退出后重新启动须取得新地址。

## Seed 与 MCP

`scripts/dsh-seed/AGENTS.md` 要求唯一的手机 Agent 通过 agent-phone MCP 操作其他
App，以 `tools/list` 为准，动作后回读验证，失败如实报告。
`profiles/web/cordis.patch.yml` 沿用旧容器的裁剪配置，禁用 `otel`、
`session-telemetry-otel`、`office-kit`、`ui-sidebar-documentpreview`、
`desktop-product-telemetry`、`tool-bash`、`bash-sandbox`、`pwsh-sandbox`、
`sandbox`、`terminal-controller`、`ui-sidebar-terminal`、`tool-fs-search` 和
`subprocess`。仍可能看到 cli-account、ptc-runtime、open-in-app、ui-deliverables、
workspace-changes 等待 subprocess 的 5 条 pending 警告。旧容器和宿主实测中页面
与 MCP 可用，保留这些插件。

同一 patch 插入 `mcp-server-agent-phone`，用 `@deepseek-ai/dsh-mcp-manager/server`
连接名为 `agent-phone` 的 Streamable HTTP 服务。URL 取 `!!js process.env.MCP_ENDPOINT`，
Authorization 取 `'Bearer ${credential:MCP_TOKEN}'`。宿主 Node 配真闭包实测确认
dsh 凭据层从环境解析 `MCP_TOKEN`，无需写入 `.credentials.yaml` 或固定端口。

MCP 独立于 Web 端口，监听 `127.0.0.1`。自检通过本机 HTTP POST 依次调用
`initialize`、`notifications/initialized`、`tools/list`，验证协议版本、会话头和工具数。
服务仍采用单会话模型，自检结束后重置会话，再启动 Node，让 dsh 正式客户端重新建立会话。
协议支持 `2025-03-26` 和 `2024-11-05`。工具调用通过 `ToolDispatcher`，工具表由
`ToolRegistry` 提供。当前 app 注册实际就绪目录的只读 `apps_list`，排除 dsh 自身；
离屏、控件树和浏览器端口尚未接入，工具表据实降级。

宿主真闭包与同语义 stub 的实测时序如下。dsh 先用 `2026-07-28` 探测
`server/discover`，收到 `-32600 Not initialized` 后回退，发起 `2025-11-25`
的 `initialize` 并接受服务端的 `2025-03-26`。随后带 `Mcp-Session-Id` 发出
`notifications/initialized`，容忍 `GET /mcp` 返回 404，继续带会话头调用
`tools/list`。沿用现有 MCP 协议。宿主自检的工具数只反映本机服务就绪，
真机验收还要核对 dsh 正式客户端的握手和工具清单。

## 子进程环境与日志

`MCP_ENDPOINT` 和 `MCP_TOKEN` 只通过 Node 环境传递，bearer 也用于 MCP HTTP
`Authorization`。MCP 凭据不进入命令参数、URL、页面或错误。每轮截断旧日志，
单轮最多写 1 MiB，在写入 `logs/node.log` 前脱敏 MCP 和 Web 令牌。超长行整行丢弃，
日志满后继续排空输出并捕获地址。收到停止请求后先正常终止，超时后强制终止。

`DSH_HOME` 与 `HOME` 指向可写 `home/`，`TMPDIR` 指向 `tmp/`。
`NODE_EXTRA_CA_CERTS` 与 `SSL_CERT_FILE` 指向同一份已校验的 `ca/ca-bundle.pem`。
Termux 共享 OpenSSL 的默认 CA 路径依赖原安装前缀，显式指定证书束可避免模型
HTTPS 报 `UNABLE_TO_GET_ISSUER_CERT_LOCALLY`。保持 TLS 校验开启，禁止
`NODE_TLS_REJECT_UNAUTHORIZED=0`。`DSH_PERMISSION_MODE=danger-full-access`
沿用手机端权限预设，允许选择 permissionPresets 并免去危险确认。手机端未提供
shell 服务，工具范围由 MCP 实际注册项决定。
未显式提供时，Node 子进程的 `PATH` 默认为 Node 所在目录和运行时代次的 `bin`，
`LD_LIBRARY_PATH` 默认为运行时代次的 `lib` 和 Node 所在目录，路径按布局组装且无需探测目录。

## 交付与真机验收

Muse 独立组装和复核真实资产、构建 APK 并运行单测。真机仍须验证以下行为。

- 首启只解包，桌面点击后在 arm64 上真实启动 Node，检查 targetSdk 35 下从
  `filesDir` 执行的 W^X 限制、HyperOS 和原生库加载。执行失败按 Android 返回值报告。
- WebView 完成 303 鉴权、页面呈现及复用，dsh 正式握手并调用 `apps_list`。
- 模型配置、模型 HTTPS 的实际 CA 证书链和请求结果单独验收。

独立 `:dsh` 进程、按任务活跃度退出、真实离屏工具往返、网页断开后的上游服务端任务
续跑和升级占用仍待验证。对外分发前须完成上述 Termux 许可核查。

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
