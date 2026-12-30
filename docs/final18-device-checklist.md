# final18 真机自测清单（AK-1 S0+S1，小米 14，覆盖装保数据）

本版：冷启动分段探针补全 + 不可变包事实退役生成式 PM（方案 docs/KERNEL-AK1.md）。
未真机验证前不宣称达标；失败样本保留，不删异常值。

## 0. 覆盖装与首次打开（事实回填）
- 覆盖装 final18（vc18/0.1.17，固定签名），数据保留，桌面 App 不丢。
- 首次打开每个已装 guest 时允许比平时多一次事实回填开销；看
  `files/logs/coldstart.log` 出现 `seg=facts_backfill` 或 `seg=facts_build`
  （每个包只应出现一次），`files/logs/engine.log` 出现
  `stage=facts_written ... gen=1`（重装过的包 gen 递增）。
- 第二次起打开同一 App：coldstart.log 应只有 `seg=facts_load` 或无事实段，
  且 `seg=pm_generate ... facts=on`；不应再出现 `facts_build`。
  若出现 `stage=facts_stale_*`/`facts_corrupt` 后重建，记录包名与次数
  （宿主刚更新过该 App 时 stale 一次是预期行为，反复 stale 是缺陷）。

## 1. 冷启动配对（ABBA，核心判定）
对常用 App 矩阵逐个测：小红书 / 知乎 / 应用宝 / Chrome / 一个轻应用。
每个 App：宿主原生冷开与容器 guest 冷开交替（ABBA），各至少 4 次，
每次测前杀掉对应进程（guest 用容器停止/划掉，宿主用系统设置强行停止），
记录点击到首屏可交互的秒表时间，逐 App 报中位数，不混报。

guest 每次冷开后从 `files/logs/coldstart.log` 抄同一包名的一组分段
（t= 为开机时钟，可跨进程对齐）：
`bridge_launch_entry → bridge_pre_launch → process_pullup → hook_init →
bind_pm_query（providers=N）→ bind_context → bind_native_io →
bind_make_app → bind_providers → bind_app_oncreate → bind_total`，
以及 offscreen.log 的 `cold_resumed / cold_first_draw`（手动前台）或
`frame_check launchToFirstFrameMs / session_ready
launchToWindowMs+launchToContentReadyMs+launchToReadyMs`（Agent 后台）。

判定口径（AK-1 v1.1 §7：先噪声基线，后定门禁数值，不预先写死）：
- 先报噪声基线：同一 App 原生冷开重复测的 p50/p95 与极差，就是本机
  噪声地板；guest 与原生的差值小于噪声地板时不下「更慢/达标」结论。
- 轻/重应用分层报（原生冷开 <1s 为轻、≥2s 为重），不混报、不套统一百分比。
- 建税账本：coldstart.log 每行带 `tax=`（eliminable 可消除 /
  structural 结构性 / guest_own 第三方自身初始化 / unmeasured 未测复合段），
  首行 `seg=probe_env` 带设备/SDK/宿主版本。按 seg+tax 聚合每次配对样本，
  报 p50/p95、样本数、设备、版本，四类税各占多少。
- `bind_pm_query`（eliminable）应与 Provider 数解耦：Provider 多的 App
  不应比少的在该段系统性更慢；与 final17 同 App 对比该段应下降。
- 指出 eliminable 里最大一段（决定 S2/S3/S4 先后）；structural 与
  guest_own 如实列账，不承诺清零。

## 2. 常用 App 打开回归（事实投影正确性）
逐个手动前台打开：小红书 / 知乎 / 应用宝 / Chrome / 抖音 / 淘宝类，
记：能进首屏、无黑屏、无闪退、登录态保留、split/共享库类 App
（Chrome trichrome、应用宝 TBS）无 native 崩。
任一 App 打不开时：先看 engine.log 是否 `facts_*` 异常，再用回退开关
复测区分（见 §4）。

## 3. 后台读树点击回归
- dsh 发消息让 Agent 后台打开小红书：不自动切屏，snapshot 节点可见，
  点「市集」等 Tab 有回读；close 后重开连跑 3 次。
- 知乎后台点搜索框、输入关键词、进结果页回读；同会话不掉线。
- 应用宝后台搜一个 App 名；Chrome 后台查询并点击结果。
- 用户手动接管前台打开同一 App，再切走，Agent 会话状态如实。

## 4. 回退开关验证（只测一次）
- 在 agent-phone 私有 files 目录建空文件 `ak1_facts_off`
  （需能访问该目录时做；做不到则跳过并注明），等 2 秒后冷开一个
  guest：coldstart.log 应出现 `seg=pm_generate ... facts=off`，
  App 仍能打开。删掉该文件后恢复 `facts=on`。

## 5. 探针开销自检
- coldstart.log 无 `seg=probe_dropped`（有则记录 count）。
- 滑动常用 App 列表无新增卡顿感；探针只在启动段打点，帧路径无打点。

## 回报格式
逐 App：原生冷开 p50/p95（噪声基线）/ guest 冷开 p50/p95 / 差值 /
税账本表（seg、tax 类、p50、p95、样本数、设备、版本）/
facts 段出现情况 / 后台读树点击结果 / 异常日志片段。
