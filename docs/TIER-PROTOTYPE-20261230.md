# 混合分层原型（vc13 / 0.1.12，2026-12-30）

依据 `~/workspace/agent-phone-arch-review/ARCH-REVIEW-20261230.md` 路线 G。
用户未答三取舍，按推荐默认推进，假设如下（报告标注）：

1. 默认层接受前台/分屏操控（Tier1），真后台为增强模式（Tier2）；
2. Tier2 定位高级选项，onboarding 引导但不强制；
3. 隔离/多账号非刚需，Tier3 先做检测，Tier4 Bcore 保留回退。

## 本版实现

| 层 | 实现 | MCP 工具 |
|---|---|---|
| Tier1 宿主原生+无障碍（默认） | `AgentAccessibilityService` 读交互窗口控件树、节点动作+手势兜底；宿主 Intent 前台启动 | `host_app_open(mode=foreground)`、`host_ui_snapshot/click/input/scroll/back` |
| Tier2 Shizuku/shell+VirtualDisplay | Shizuku API 13.1.5 + UserService（shell uid 执行 `am start --display`/`input -d`/`am display move-stack`）；自建 PUBLIC 虚拟屏 | `host_app_open(mode=background_vd)`、`host_takeover`、`tier_status` |
| Tier3 Work Profile | 检测托管资料（含小米双开）与资料内应用数，仅检测不操控 | `tier_status.tier3` |
| Tier4 Bcore 容器（回退保留） | 现有引擎不变，契约标注 `tier4_container` | `app_open`/`ui_*`（session 返回 tier/mode） |

契约变更：`apps_list` 每行新增 `tier/availableTiers/hostInstalled`
（宿主已装 → 默认 `tier1_host_native`，容器登记保留回退）；
session 返回新增 `tier/mode`。桌面保留不变，固定签名不变（证书
`8874f3d8…162d`），vc12 → vc13 可覆盖装。

诚实边界：

- 无障碍只能读交互窗口：Tier1 目标不在前台/分屏时 `host_ui_snapshot`
  返回明确原因，不返回空树；Tier2 虚拟屏窗口是否被无障碍枚举为交互
  窗口需真机验证（本版按 displayId 过滤，失败时如实 NOT_READY）。
- Tier2 需用户安装 Shizuku、无线调试配对、授权；重启手机后需重新
  启动 Shizuku 服务（无 root 平台规则）。无线调试开启状态可能被部分
  App 观测，登录风控需真机实测，不保证。
- Play 无障碍自主 Agent 政策受限，本原型面向国内分发/侧载。

## 真机验收清单（小米 14，覆盖装 vc13）

前置：系统设置→无障碍启用「agent-phone 操控服务」。

1. `tier_status`：tier1.accessibilityEnabled=true；tier2 显示 Shizuku
   真实状态与 nextStep；tier3 显示托管资料检测结果。
2. Tier1 知乎（宿主版）：`host_app_open(com.zhihu.android)` 前台打开 →
   `host_ui_snapshot` 有文本/按钮节点 → 点搜索框 → `host_ui_input`
   输入「咖啡」→ 回读结果页。存活与流畅度与手动打开对照。
3. Tier1 小红书（宿主版）：同上点底部 Tab；手动登录一次记录是否还报
   「当前网络存在风险」（宿主原生登录，预期与容器外一致，不保证风控）。
4. Tier2（装 Shizuku 并配对授权后）：`host_app_open(com.xingin.xhs,
   mode=background_vd)` → 用户前台用其他 App 不被切屏 →
   `host_ui_snapshot(packageName, displayId)` 读后台树 → 点击回读 →
   `host_takeover` 移回主屏页面状态不丢。连续 3 次。
5. 回归：桌面三图标手动打开、dsh 页面与模型回复、Tier4 `app_open`
   小红书离屏链不退化；`apps_list` tier 标注与宿主安装状态一致。
6. 重启手机后：Tier1 无障碍仍可用；Tier2 需重新启动 Shizuku，
   `tier_status` 如实提示。

失败时回传：`tier_status` 全文、失败工具返回、截图。物理机 wqf
本轮 SSH 未通（主机在 tailnet、445 通、22 关闭，sshd 未启动），
未做物理机冒烟。
