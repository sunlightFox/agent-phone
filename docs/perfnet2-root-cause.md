# PerfNet2 根因与验收记录

## 当前结论

本 lane 修复了探针自身的重复连接和计时缺失，并将离屏日志写入移出调用线程，降低了 UI 树等待和预绘制的探测频率。它还阻止 `side=container` 的宿主 probe 冒充容器内网络数据。

现有代码仍没有真实 guest `GuestProbePort.networkProbe` 实现，也没有 guest 首帧/交互 callback 接入。wqf 当前不可达，ADB 也没有可用设备输出。所有性能和网络红线仍为 `INSUFFICIENT`，`claim=NOT_CLAIMED`。这份报告没有真机性能数字。

## 根因、证据与状态

| 问题 | 代码证据 | 影响方向与量化办法 | 状态 |
|---|---|---|---|
| 网络探针自身重复解析和连接，并未量化各阶段 | 修改前基线 `probe-collector/.../AndroidProbeCollector.kt` 在 `collectEndpoint` 调用处顺序传入 `resolveDns`、`httpsGet`、`tlsHandshake`，对应旧实现分别使用 `InetAddress.getAllByName`、`HttpsURLConnection` 与独立 `SSLSocket`。当前替换实现见 `probe-collector/.../AndroidProbeCollector.kt:218-278` 和 `EndpointProbe.kt:20-145` | 原路径会重复解析并做两次 TLS 建连，时延叠加也污染被测 App。现在同一 session 做 TCP、TLS、HTTP，TLS 阶段另用定时关闭 socket 的 watchdog 限制整段耗时。显式 HTTP proxy 使用 `CONNECT endpoint-host:port`，与常见 HTTPS 代理流一致；其 `dns_ms` 是设备 resolver 单独观测值，无法代表代理端实际 DNS 时延。代理侧解析和出口行为仍需在真机代理配置下核对。量化需在相同 endpoint/网络/actor 上采集至少 20 个有效 pair，比较 DNS/TCP/TLS/TTFB/total p50、p95，并保留 endpoint access log | 已修探针路径，代理侧 DNS/出口与真实网络分布待真机量化 |
| 容器网络样本原先可能实际从宿主 collector 发出 | 基线 `AndroidProbeCollector.collect` 先无条件调用 `network(request)`，之后才读取 `GuestProbePort.networkSnapshot()`。当前 `probe-collector/.../AndroidProbeCollector.kt:31-65` 对 container 只调用 guest `networkProbe`，没 wiring 时回 null 和原因。默认 API 在 `GuestProbePort.kt:9-29` | 宿主默认网络相同不等于 guest App 的 DNS/proxy/HTTP 路径已采集。现在避免了错误归属，但没有 guest 侧实测。guest 进程必须执行相同 HTTPS probe 并返回字段，按 actor/app/pair 与宿主配对 | 主机冒充已阻止，guest 接线待 engine lane |
| app probe 只解析 DNS，没有 HTTPS/TCP/TLS 完整计时 | 旧版 `app/.../AndroidProbeCollector.kt` 的 `resolve` 只有 DNS answers，且 `collect` 总等待 4 秒、DNS 等待 2 秒。当前 `app/.../AndroidProbeCollector.kt:131-183` 复用同一 runner；字段缺失原因在 `ProbeFields.kt` 所在文件 `:23-53` | 单次采集最多由 app worker 等待 4 秒，runner 自身总预算 3.5 秒。比较相同 host 和 network 的 p50/p95，保留每阶段 null/error，不把 timeout 变成零 | 已修宿主 App probe。Android API 计时边界与代理状态待真机验证 |
| 每条离屏诊断同步开关文件并格式化时间 | 基线 `OffscreenDiag.log` 为 `@Synchronized`，每行创建 `SimpleDateFormat` 并 `FileWriter(...).use`。当前 `offscreen/.../OffscreenDiag.kt:12-64` 用有界队列和独立写线程，落 `files/logs/offscreen.log` | 旧行为会在 session launch/ready/failure 阶段同步做文件 IO，并用全局锁串行。Offscreen 使用独立文件，避免与 bcore `EngineDiag` 的单独锁和 `engine.log` append/rotation 竞争。用 Perfetto 对齐 stage 和主线程 sched/fs 事件，对照冷启动分位数。队满时 logcat 与 `droppedLineCount` 暴露计数，生命周期阶段有固定 fallback slots | 已修日志调用路径，队列压力待设备观测 |
| UI bridge 预绘制每帧遍历语义树，并且 wait 重扫全树 | `GuestViewBridge.kt:49-65` 将完整 fingerprint 降到最多每 250ms；`GuestViewBridge.kt:130-190` 的 inspect 仍在 UI 线程遍历 View/accessibility tree，最多 4096 个节点；`GuestViewBridge.kt:203-218` wait 仍需要查询树 | 原 fingerprint 可能随显示刷新频率反复走全树。当前降频只针对预绘制 fingerprint，布局变更监听仍立即失效。用 Perfetto 主线程 slice 与节点数、snapshot 次数、页面复杂度比较；大树 snapshot 仍可能占 UI 时间 | 预绘制热路径已降频，snapshot 全树成本待量化 |
| readiness/status/action 等待使用 sleep 轮询 | `GuestViewBridge.kt:203-218, 285-303`、`SessionCoordinator.kt:168-175, 204-216`、`ActivityWindowRegistry.kt:132-149`、`BinderWindowProbe.kt:49-80` | 轮询间隔由固定 20/25/50ms 改为从 20/25/50ms 起、封顶 200/250ms 的退避，保留原 deadline 与中断语义。量化 Binder 调用次数、线程唤醒数、就绪发现时延和 timeout 数 | 已降频，没有改变条件信号可用性。设备数据待采 |
| dsh Node daemon 崩溃后自动重启形成 CPU 循环 | `DshSessionManager.kt:127-150` 启动一次进程；`:166-182` 每 500ms 观察一次存活状态，死亡后记录失败并 `disposeActive`。`NodeProcessLauncher.kt:84-158` 负责 launch/stop。代码没有自动 restart loop 或 restart backoff | 当前代码证据显示会报告死亡并释放进程，不会自动无限重启，因此没有增加熔断。用户再次点重试才会重新启动。用 30 分钟 `pidstat`/Perfetto 和 `PROCESS_DIED` 日志量化人工快速重试下的重启次数及 CPU | 无自动重启循环，未加改动。watch 500ms 检查开销待设备量化 |
| guest 启动前 config 写入与包身份校验为同步路径 | `BcoreBridge.kt:111-164` 复用时查 Bcore 包信息和 fingerprint，必要时 `SharedPreferences.commit()`；`:168-218` 在 guest launch 前同步 `OffscreenDisplay.writeConfig` 再运行 `launchApkStage`。`OffscreenDisplay.java:150-194` 每次刷新有 200ms cache，但超期会读完整配置文件 | 安全身份检查与 redirect-before-launch 顺序决定了可见性语义，本 lane 没有延迟或缓存持久身份校验。用 Perfetto 分开量化 source hash、Bcore package query、commit、config write、launchApkStage、window ready。配置文件体积和行数应随 trace 记录 | 未改，根因耗时需 trace 拆分 |
| guest 与 native 系统网络表现未有真实对照 | Bcore guest 内无此 lane 能调用的 network callback provider；`GuestProbePort.networkProbe` 默认明确返回 unavailable。`engine/VENDORING-AUDIT.md:528,534` 将 Bcore Connectivity/DNS fake service 排除在接入范围之外 | 没有证据证明 guest process 的系统代理、DNS resolver、ConnectivityManager callback 和 WebView/Chrome 网络状态与宿主 UI 相同。禁止猜测或模拟这些观察。需由 guest process 对默认 resolver/HTTP endpoint 做上面的同连接 probe，记录 network capabilities/link properties，并分别测试切网/VPN/Private DNS 用户配置 | 未闭环，需 engine/guest process 接点与真机回读 |
| 轮询型界面热路径 | `DshWebActivity.kt:45-62` 每 500ms 检查状态；`AndroidMarketDriver.kt:61-88` 操作期间每最多 100ms 重读树或 `availableActions` | 前者只有本地 status 读取，后者只在应用市场安装流程运行，不在 guest App steady-state。保留现有交互时限。本 lane 未改契约。分别测 UI idle wakeup 和市场流程 Binder/snapshot 次数 | 已审计，暂未改 |

## 计时字段

probe-collector JSON 使用 snake_case。app 的既有 `probe_collect` 风格用 camelCase。`claim` 始终是 `NOT_CLAIMED`。

| JSON 字段 | app 字段 | 含义 |
|---|---|---|
| `dns_ms` | `dnsMs` | 系统 resolver 完成时间 |
| `tcp_connect_ms` | `tcpConnectMs` | socket TCP 连接，包括显式 HTTP proxy CONNECT |
| `tls_handshake_ms` | `tlsHandshakeMs` | 同一 socket 的 TLS handshake |
| `https_ttfb_ms` | `httpsTtfbMs` | GET 发出到首个 response byte |
| `https_total_ms` | `httpsTotalMs` | GET 发出到读取最多 64 KiB response body |
| `total_ms` | `totalMs` | DNS 到 bounded HTTP response 完成 |
| `server_observed_ip` | `exitIp` | endpoint response JSON echo 的出口 IP。没有 echo 时是 null，并保留 reason |
| `network_type` | `networkType` | 活动网络 transport 标签 |
| `transports`, `dns_servers`, `proxy`, `private_dns_mode`, `private_dns_hostname` | `transports`, `dnsServers`, `httpProxy`, `privateDnsMode`, `privateDnsHostname` | Android 当前 network/link observations |

单阶段失败时该阶段的毫秒值为空，同时有阶段错误。runner 不会在总预算耗尽后发起后续阶段。Android adapter 对 DNS 和 HTTP 设置 deadline，并在 TLS 阶段预算到期时关闭同一 socket。显式代理下的 `dns_ms` 只表示设备 resolver 对 endpoint host 的单独观测，代理端解析时间无法取得。IP literal 的 `sni` 保持 null，TLS hostname verification 仍使用 endpoint host。JVM runner 测试覆盖传入预算封顶、阶段超时后不继续调用后续阶段和 IP literal 跳过 SNI。Python reader 接受 probe-collector 的 `sample`/`sample_json` envelope，也接受 app 工具的嵌套 camelCase `network`；app 工具本身未带 `pairId` 等配对字段，wrapper 只能附加其真实调用上下文，不能自行补造。Android adapter 本身还需 Android JVM/真机编译与慢速 TLS endpoint 验证。

## 示例数据与同表格式

以下整行是**合成示例**，全部 IP 使用文档保留地址，不能用作真机证据。

```json
{"synthetic":true,"app_id":"synthetic.reader","actor":"agent","native_cold_p50_ms":null,"container_cold_p50_ms":null,"native_drop_rate_percent":null,"container_drop_rate_percent":null,"native_dns_ms_p50":12,"container_dns_ms_p50":13,"dns_diff_ms":1,"native_https_ttfb_ms_p50":31,"container_https_ttfb_ms_p50":32,"egress_ip_consistent":"INSUFFICIENT","network_type_consistent":true,"redline_verdict":"INSUFFICIENT"}
```

`collect_report.py` 的 `paired_comparison_table` 每行是 `(app_id, actor)`。manual 和 agent 永不拼组。表包含 native/container 冷启动 p50、掉帧率、DNS p50、HTTPS TTFB p50、差值与差率、出口 IP/network type 一致性、30 分钟零 crash/ANR 和判定。缺值显示 `INSUFFICIENT`。网络延迟 delta 是描述数据，本 lane 没有新增一个无证据的网络数值阈值。出口 IP、network type 等配对身份差异沿用 network probe 判定。

旧 JSONL 没有新增 timing 字段时可解析，计时仍为 null，pair 与同表保持 `INSUFFICIENT`。perf CSV 的网络 timing 列可选，旧 CSV 继续读入，不能用空格冒充 0。

## 真机验收方法

设备准备、Chrome 查询按钮、App 查资料、ADB preflight、logcat tag、失败留证和采样次数见 `probes/docs/perfnet-device-checklist.md`。wqf wrapper 是 `scripts/perfnet-wqf.sh`。`--dry-run` 仅打印确切命令。真跑前必须 `adb get-state=device`，两侧 `pm path` 成功并记录 package version。网络 JSONL 需要由真实配对的 app/guest endpoint probe 产生。ADB 的 `am start -W` 与 `gfxinfo` 不冒充 guest interactive launch 或 FrameTimeline。

红线仍是 cold p50/p95 slowdown 均不超过 20%，frame drop 差不超过 5pp，每个常用容器 App 有一段连续 30min、crash=0、ANR=0 的证据。配对不足、guest ownership 不明、计时不可用、温控/刷新率条件不匹配和无 endpoint echo 均不通过证据门槛。未达到证据门槛时 claim 保持 `NOT_CLAIMED`。
