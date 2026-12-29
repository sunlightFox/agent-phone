# agent-phone final9（vc9/0.1.8）真机验收清单（小米 14）

覆盖装 final9 后逐项验，失败保留 `logs/engine.log` + `logs/offscreen.log` 全文回传。
wqf 物理机不可达（已实测），本清单为真机人工验收，未跑项不算通过。

## A. 离屏保活 + 窗口跟随（offscreen5）
1. `app_open` 有 Splash→Main 的 App（如应用宝/抖音），拿 READY + windowId(W1)，用户屏幕恢复、guest 不切屏。
2. 间隔 >2s 用 W1 调两次 `ui_snapshot`：节点 `visible=true` 占多数、bounds 非空（不再全 invisible）。日志：`stage=background_keepalive attached=true decorShown=false`、`stage=snapshot_visibility backgrounded=true visible=<多数>`。
3. 用第二次 snapshot 的 handle+treeRevision+windowId `ui_click` 可点节点：dispatched/verified，页面有变化；日志 `stage=perform_dispatch backgrounded=true dispatched=true`。全程用户可同时用手机其他 App。
4. Splash→Main 后用旧 W1（无 cursor）`ui_snapshot`：直接返回新 windowId(W2) 的树，日志 `stage=window_follow`，不 STALE 死循环。
5. W1+旧 handle `ui_click`：rejected STALE_TREE 且带 `currentWindowId=W2`，不误点；W2 重 snapshot 后点击成功。
6. `session_status` 返回 W2/READY；换窗瞬间连调，间隙期 NOT_READY（带 lastWindow）而非 SESSION_EXPIRED，会话不被 revoke。
7. 分页 cursor 恰逢换窗：STALE_TREE 带 currentWindowId，从头 snapshot 成功。
8. 回归：backgrounded 态 `ui_input/ui_scroll/ui_back` 可用；`session_close` 后手动打开 guest 正常。

## B. 应用宝/Chrome 兼容（compat2）
1. 应用宝打开后 daemon 不再循环崩溃；engine.log 有 `stage=shared_lib_dex pkg=com.tencent.android.qqdownloader process=..daemon.. added=[/system/framework/org.apache.http.legacy.jar]`，无 `NoClassDefFoundError org.apache.http...`。
2. `browser_open` Chrome：engine.log 有 `stage=bind_instance_name_dropped instanceName=0`，trichrome 在 shared_lib_dex added 列表；Chrome 页面可 snapshot/点击。
3. 若 Chrome 仍崩：应在数秒内返回 `GUEST_CRASHED`（含崩溃行）而非 20s UNKNOWN_OUTCOME，按 exit_reason 归因回传。
4. 若 shared_lib_dex 的 failed 含 `addDexPath_unreachable`，如实回传（hidden API 拦截，需另走 namespace/native 路线）。

## C. 状态一致性（status2 + PAUSED 适配）
1. `app_install`（yingyongbao 搜美团）拿 needs_ui_action + session；再发一次同请求：复用同一 session，不报 USER_ACTIVE+session=null。
2. 换窗后 `app_install_status`：session.windowId 跟随新窗口。
3. `session_close` 后两个 installId 的 `app_install_status` 均报 SESSION_CLOSED、session.state=CLOSED、windowId=null、下一步为重新 app_install/app_open；旧 session 不可再操作。
4. 下载接管装入（apk_path/host_reference）成功后，旧 needs_ui_action 的 installId 回读为 installed + appId。
5. 接管暂停期（见 D）查 `app_install_status`：返回 code=PAUSED_USER_TAKEOVER、session.state=PAUSED_USER_TAKEOVER、windowId 保留、下一步为等待 READY——**不得**报 SESSION_CLOSED；用户切走恢复后同一 installId 回到 READY 继续。

## D. 切后台 + 随时接管（takeover2）
1. Agent 离屏操作中，用户点桌面图标进同一 guest：guest 前台真可见可触摸，用户全自主，Agent 不自动切屏抢回。
2. 接管期 `ui_snapshot/ui_click` 返回 PAUSED_USER_TAKEOVER，不派发；`session_status` 返回 PAUSED_USER_TAKEOVER + 最近 windowId。日志 `takeover_pause`。
3. 最近任务/通知切回 guest 同样触发暂停；用户真实触摸触发暂停，但 Agent 自己的点击（语义/触摸派发）不误判接管。
4. 用户切走（回桌面/切其他 App）后调 `session_status`：自动恢复 READY（新 windowId），不丢 session、不抢屏；重新 snapshot 后 Agent 可继续操作。日志 `resume_ready`。
5. 暂停期 `app_open` 其他 App 返回 USER_ACTIVE 提示，不抢；暂停期 `session_close` 可用且关闭后不可恢复。
6. 手动打开其他 App 不影响当前 session；STARTING 期接管不 background、不抢屏。
7. recreate 后页面状态保留程度（滚动位置/未保存表单）单独记录。

## E. 性能 + 网络探针（perfnet2）
1. `probe_collect` 宿主侧：返回 dnsMs/tcpConnectMs/tlsHandshakeMs/httpsTtfbMs/exitIp/networkType 等分段字段，总耗时 ≤ 约 4s。
2. `probe_collect` side=container：当前 guest networkProbe 未接线，应如实返回 `guest_kernel_not_wired` + 空计时（不冒充宿主数据）——此项为已知未闭环，不算通过项。
3. 日志双抓：`logs/engine.log` 与 `logs/offscreen.log` 均存在且持续写入。
4. 性能红线（冷启动差 ≤20%、掉帧差 ≤5pp、30 分钟零闪退）本版无真数据，按 `probes/docs/perfnet-device-checklist.md` 采集（manual/agent 各 ≥20 对），判定 INSUFFICIENT 前不宣称达标。

## F. 通用回归
1. dsh 图标打开、配模型、发消息、调 MCP 工具正常；切出切回不关。
2. 桌面一行 4 图标、左右滑分页、跟随宿主机主题/壁纸。
3. 小红书登录网络风险：记录结果（环境信号真实透传，不保证风控通过，不做绕过）。
4. 覆盖装保数据；版本号显示 0.1.8。
