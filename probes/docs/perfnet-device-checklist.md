# PerfNet 真机验收清单

本清单用于小米 14 和 wqf 设备。当前 lane 没有连通 wqf，SSH 曾重置且 adb 状态为 offline。不得据此填写真机结论。

## 设备准备

- 记录设备型号、HyperOS/Android 版本、fingerprint、ABI、刷新率、电池温度和供电状态。
- 固定 native/container 两侧 App 版本、签名、账号、权限、缓存状态、安装来源和测试网络。任何变化都另开一组 pair。
- wqf 先确认 `adb -s SERIAL get-state` 返回 `device`。脚本会核对两侧包路径、`versionName`、`versionCode`，再保存 fingerprint、型号、ABI、SDK 和 logcat。
- `scripts/perfnet-wqf.sh --dry-run` 只打印命令和 MCP 场景步骤。真跑时输出写到 `probes/collect/results/`，offline/未授权设备明确退出。
- `UNKNOWN` 是脚本默认 evidence level。只有有设备身份和保留的原始采集证据时，才由采集者选择更高等级。MCP 场景回读不能单独证明设备等级。

## Agent 离屏操作场景

### Chrome 数据查询按钮

1. `apps_list` 读取真实 appId/packageName/ready/state。确认本次 target 是容器 Chrome，保留真实 `appId`。
2. `app_open` 打开该 app。只在返回 READY 后继续，保存 `sessionId`、`epoch`、`windowId`。
3. `browser_open` 在该 session 打开容器浏览器。`browser_navigate` 导航到团队控制的查询页面。
4. `ui_snapshot` 读取控件树，找到可见、启用的查询按钮和当前 `treeRevision`。只用回读的 handle。
5. `ui_click` 后立刻 `ui_snapshot`。记录按钮状态、结果标题、结果值、错误提示和新的 `treeRevision`。没出现结果就记失败，不重放未知结果的写操作。
6. `probe_collect` 对 endpoint 做 network 采集时，native/container 使用同一 endpoint、actor、pairId 和 60 秒以内的时间间隔。原始 endpoint 日志与 JSONL 一起保存。
7. 关闭 session 并通过 `session_status` 确认 CLOSED。

### 容器 App 查资料

1. `apps_list` 确认目标 App 已登记且可打开。`app_open` 必须回读真实 READY session。
2. `ui_snapshot` 找可见可编辑搜索框，使用 `ui_input` 输入固定查询文本，再 snapshot 回读输入值。
3. 从当前树选择可见、启用的搜索按钮 handle，调用 `ui_click`，随后 snapshot 核实结果列表或明确错误。
4. 记录页面加载完成状态、结果数量/可读结果、session/window/treeRevision 和耗时起止点。不得以固定 sleep 代替完成回读。
5. session close 后确认 CLOSED。用同一查询和网络条件在 native App 做对照。

如果 MCP 未返回真实节点、控件不可见/禁用、session 不是 READY 或出现 NEEDS_USER/USER_ACTIVE，停止该轮并保留错误码。ADB 只用于 preflight、日志和性能诊断，不用坐标点击代替控件树证据。

## 采集矩阵

| 项目 | 小米 14 | wqf | 合格采集要求 |
|---|---|---|---|
| 冷启动 | 每个常用 App、`cold_all` 与可证明的 `cold_guest` 分开 | 相同 | 每种 launch type 至少 20 个完整 native/container pair，ABBA 顺序，失败也保留 |
| 掉帧 | 同 refresh rate 的目标窗口 FrameMetrics 或合规 frame source | 相同 | 至少 5 对，每侧持续真实滚动 60 秒，来源/范围一致 |
| 稳定性 | 每个常用容器 App 连续保持 30 分钟 | 相同 | 保留起止时间、进程身份、crash/ANR 证据。历史退出记录单独不足以证明连续运行 |
| 网络 | Wi-Fi、蜂窝、网络切换，用户配置 VPN/Private DNS 各自成组 | 相同 | 同一受控 HTTPS echo endpoint，两侧 60 秒内配对。保存 DNS、TCP、TLS、TTFB、total、出口回读和 endpoint access log |
| 业务任务 | Chrome 查询按钮、目标 App 查资料 | 相同 | MCP 语义 handle 操作，动作后 snapshot 回读，actor=agent 与 actor=manual 分开 |

`adb_collect.py` 的 `am start -W` 只测系统启动 dispatch，guest ownership 是 `unverified_by_adb`。`gfxinfo Janky frames` 也不是 FrameTimeline 等价源。两者可帮助排查，不能填补 launch callback 或 guest surface 的缺口。

## 红线判定

- 冷启动 native/container p50 和 p95 slowdown 都不得超过 20%。少于 20 个完整 pair、dispatch-only、失败或交互时间 unavailable 都是 `INSUFFICIENT`。
- 掉帧率差按 container 减 native，最多 5 个百分点。少于 5 个完整 60 秒 pair、refresh rate 不同或来源不一致是 `INSUFFICIENT`。
- 每个常用容器 App 连续 30 分钟 crash=0、ANR=0。任一崩溃/ANR 为 FAIL。明确为零的真实计数与 unavailable 必须区分。
- 网络表记录 DNS/TTFB p50、差值和差率。网络时延没有在本 lane 另造数值阈值。出口 IP、network type、DNS、proxy、Private DNS、TLS、证书和 HTTP 状态按同一 pair 对照。出口或网络类型不一致为 FAIL，缺少新计时或 endpoint echo 为 INSUFFICIENT。
- 未收集真实设备证据或 evidence gate 未通过，claim 固定 `NOT_CLAIMED`。

## 失败留证

- 保留 `perf.csv`、network JSONL、combined JSON/Markdown、`meta.json`、endpoint 服务端 access log、原始 package dump 和 `package-versions.txt`。
- 保存 `AgentPhoneOffscreen`、`AgentPhoneBcore`、`DshSession` logcat。另收集 `dumpsys activity exit-info PACKAGE`、`dumpsys gfxinfo PACKAGE`、`dumpsys connectivity`、`dumpsys display`、`dumpsys battery`。
- wrapper 会尝试 `run-as dev.agentphone` 留存 `files/logs/engine.log*` 和 `files/logs/offscreen.log*`，并记录抓取是否可用。Offscreen queue 使用独立 `offscreen.log`，避免与 bcore `EngineDiag` 的同步 append/rotation 竞争。
- 失败报告带 pairId、actor、side、设备时钟、订单号、session/epoch/window/treeRevision、可复现步骤、错误码和完整采集来源。保留原失败行，重测另建 pair ID。
- Perfetto/atrace 建议同时收 `sched`、`freq`、`idle`、`gfx`、`view`、`am`、`wm`、`binder_driver`。启动路径可用 `BcoreBridge` 与 `OffscreenDiag` stage 时间对齐。先在同一版本同一设备做 native/container ABBA，再计算 p50/p95 和掉帧差。

## 脚本

```sh
scripts/perfnet-wqf.sh --dry-run --serial SERIAL --app-id APP_ID \
  --native-package NATIVE_PACKAGE --container-package CONTAINER_PACKAGE
scripts/perfnet-wqf.sh --serial SERIAL --app-id APP_ID \
  --native-package NATIVE_PACKAGE --container-package CONTAINER_PACKAGE \
  --actor agent --kind cold_launch --rounds 20 --evidence-level UNKNOWN
```

脚本的 ABBA ADB 采集不是 offscreen 所有权证明。Agent 业务动作按上面的 MCP 步骤执行并保存回读记录。任何网络字段缺失都按 unavailable 留空，不写 0。
