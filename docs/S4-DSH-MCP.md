# S4 dsh 与 MCP 地基

## 边界

`:mcp` 是纯 Kotlin JVM 适配层。它只把 `bridge` 的 `ToolRegistry`、`ToolDispatcher` 暴露为本机 MCP，不参与推理、调度或 UI。`:dsh-runtime` 只描述 DeepSeek Harness 的普通桌面条目、资源闭包、进程生命周期和工作区。两个模块都依赖 JDK 与 `:contracts`，没有 Android 或第三方 JSON 依赖。

## 启动时序

首次准备只创建并校验 `DSH_HOME`、运行时资产、CA 和工作区，不启动 Node 或 MCP。用户点击普通 dsh 图标后才申请 loopback 临时端口、生成本轮 bearer token、启动 Node/Web/MCP，并以 `sessionId` 连接本机 dsh web。切到其他页面不会停止任务。再次点击会复用仍健康的实例。无任务空闲可以停止，进程死亡会撤销旧连接并报告 `PROCESS_DIED`。模型状态单独报告，未配置模型不会伪装为离线可用。

## MCP 协议面

`StreamableHttpCore` 接收 method、path、headers、body 并返回纯数据 `HttpResponse`。服务端只绑定 `127.0.0.1`，请求必须带 bearer token，比较使用常量时间算法。`Origin` 缺失允许本机原生客户端，允许 loopback Origin，其他来源拒绝。initialize 支持 `2025-03-26` 与 `2024-11-05`，未知版本回退到最新并如实返回，生成 `Mcp-Session-Id`。后续请求校验会话。支持 `notifications/initialized`、`ping`、`tools/list` 和 `tools/call`，工具清单直接来自 `ToolRegistry`，调用通过 `ToolDispatcher` 并透传 operationId。解析失败、非法请求、未知方法或工具、参数错误分别返回 JSON-RPC `-32700`、`-32600`、`-32601`、`-32602`。未知通知（无 `id`）返回 HTTP 202，正文为空。工具参数错误按 `isError` 和 `content.code` 识别，其他执行错误保留结构化结果。

HTTP 按 `Content-Length` 读满字节后解码 UTF-8，状态行使用对应原因短语，拒绝含 CR 或 LF 的请求头值和响应头值。JSON 限制深度与字节数，拒绝尾随垃圾和重复键（含首值为 null）。token 无公开读取接口，不写 URL、日志或错误。脱敏密钥为空时只遮盖 `Authorization`。

## 运行时安全与已知坑

清单逐文件校验 ABI、存在性、大小和 SHA-256，缺失或哈希错误逐项报告，必需边缺失阻断。发布时先校验暂存目录，再复验带唯一后缀的目标代次，成功才写 `COMPLETE` 并原子替换 `current`。无法创建符号链接时改用记录代次路径的指针文件，统一由 `currentGeneration()` 读取，发布失败保留上一代。

启动前先对 `runtime/ca/ca-bundle.pem` 调用 `validateCa`，通过后再调用 `buildEnvironment`。后者只注入 CA 路径，不检查证书文件，只接受主机为 `127.0.0.1`、`localhost` 或 `[::1]` 的 HTTP(S) endpoint，禁止 `NODE_TLS_REJECT_UNAUTHORIZED=0`。工作区拒绝含 `/`、`\` 或 `..` 的会话 ID。

硬链接成功后也要校验，失败删除目标并抛出 `IOException`。仅创建链接失败时走同目录临时复制、校验和原子替换，`.lock` 不链接也不复制。permissionPresets 与 tool-document 引用先解析校验，再生成提供/消费同步计划。迁移链有缺口时在执行前返回失败，执行失败回滚，成功后删除备份。loopback 端口分配支持冲突重试。

## 集成点与未闭环

- `:app`/`:desktop` 继续使用普通 `DesktopEntry` 与 `LaunchRequest`，dsh 没有角标、特殊入口或桌面特判，只有启动路由识别 dsh web。
- `:bootstrap` 在首帧后调用 runtime prepare，发布闭包代次和就绪状态。
- `:bridge` 的 12 个工具由 MCP 读取，`:offscreen` 继续负责真实会话和 UI 结果。
- S3 的目录、会话和宿主外观契约保持不变，MCP 不直接触碰 Activity 或屏幕。

尚未闭环的内容包括真实 Node/dsh 闭包资产与许可审查、Android `:dsh` 进程与 WebView 宿主页、真实进程健康探针、app 路由/bootstrap 的接线，以及真机上的离屏、CA、ABI、性能和升级验证。Muse 必须独立运行构建产物和完整场景验收。
