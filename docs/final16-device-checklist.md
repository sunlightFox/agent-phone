# final16 小窗超小化并行原型真机清单（小米 14，覆盖装保数据）

前置：系统设置→无障碍启用「agent-phone 操控服务」；允许 agent-phone 通知（结果通知）。
不需要 Shizuku。失败样本保留，不删异常值。

## 核心判定（先看这个）
- dsh 调 `host_app_open {packageName:"com.xingin.xhs", mode:"mini_window"}`：
  - 返回 `miniEffective=true` = HyperOS 真给了小窗；截图记录占屏（窗口 bounds/areaFraction 随返回）
  - `miniEffective=false` = 系统忽略 bounds 全屏打开（fullscreen_fallback），如实记录，方案在该机型不成立
  - `verified=null` = 无障碍未启用/窗口未回读，先修前置
- 同法测知乎 `com.zhihu.android`。

## 控件完整性（小窗下）
- `host_ui_snapshot {packageName}`：节点数/可见节点与全屏对比，底部 Tab（首页/市集/我）是否还在树里
- 点底部 Tab、点搜索框、输入关键词、滑动列表，各记成功/失败与回读结果（操作成功率 = 成功/尝试）
- 小窗非活动窗口时（用户同时用主屏其他 App）再 snapshot+点击一次，验证非活动窗口定位
- edge=right_half 一半探出边缘时重复点击，记录系统是否回拉、节点是否可点

## 接管与收起
- `host_mini_expand`：全屏放大接管是否顺畅
- `host_mini_close {summary:"..."}`：结果通知是否弹出；`windowStillPresent` 是否如实（普通权限可能收不掉小窗，需手动划掉——记录真实体验）
- `host_mini_status` 随时回读 bounds/areaFraction 与截图对照

## 回归
- 三预装手动打开、dsh 对话、容器 guest 打开（Tier4 不受影响）
- host_app_open foreground / background_vd 旧模式不回归

## 判定口径
- 小窗生效 + 控件完整 + 成功率 ≥ 全屏的 80% → 方案成立，进产品化（默认 mini_window）
- 小窗生效但控件塌陷 → 记录塌陷形态，评估放大一档尺寸重试
- fullscreen_fallback → HyperOS 普通权限不给小窗，方案放弃或转内置 shell
