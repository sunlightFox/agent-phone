# final25 干净 profile 全生命周期验收清单（wqf AVD test34 x64）

一句话：卸载重装的干净 profile 下，bootstrap 三预装 READY、Chrome guest
过 Welcome 加载 example.com、HOME 重开无 `ams_-5`、后台 snapshot 可见可点、
close 重开 3 次、第二 guest 等价步骤、全程 `engine.log` 无 FATAL。

配套脚本：`scripts/lifecycle-smoke.sh`（adb 驱动，可复跑，失败保留日志）。
本清单是判定口径；脚本是执行器。脚本里标注为 proxy 的两项（后台 snapshot、
close）以本清单的 MCP 伴随步骤为权威判定，脚本 PASS 不冒充 MCP 已验。

## 0. 环境与前置

- [ ] 物理机 wqf 上 AVD test34（x86_64）已启动，`adb get-state` = `device`，
  `ro.product.cpu.abi` = `x86_64`。脚本 preflight 会核并把 props 落
  `logs/device.txt`；ABI 不对直接 FAIL（`--allow-non-x64` 才放行）。
- [ ] 待测包为 x64 debug 变体（`./gradlew :app:assembleX64Debug`，见
  `docs/X64-EMULATOR.md`）。必须是 debug 包：脚本靠 `run-as dev.agentphone`
  读 `files/catalog/*.state` 与 `files/logs/*.log`，release 包读不到会如实
  FAIL 并保留 `logs/*.stderr`，不许改判。
- [ ] 宿主已装同 ABI（x86_64）Chrome：x64 包不带 arm64 Chrome 预装包，
  Chrome guest 在模拟器上走 host_reference（`docs/X64-EMULATOR.md`）。
  宿主无 Chrome 时 bootstrap Chrome 不会 READY，本轮不成立，先补宿主 Chrome。
- [ ] 第二 guest 选型：默认应用宝（`market.qqdownloader`）。应用宝官方包为
  arm64，x64 模拟器上 bootstrap 如实报 `ABI_MISMATCH`——此时二选一：
  ① 换一个 x86_64 / 纯 Java guest，用 `--second-label/--second-state/
  --second-expect` 指定，跑满等价步骤（正式验收走这条）；
  ② 临时冒烟可加 `--allow-second-abi-skip`，第二 guest 记 SKIP，
  报告必须写明未验，不许写 PASS。
- [ ] 网络可达 example.com（guest 网络与宿主一致的前提下验证加载链路）。

## 1. 运行方式

```bash
# 正式一轮（干净 profile）
scripts/lifecycle-smoke.sh --serial <test34-serial> \
  --apk app/build/outputs/apk/x64/debug/<...>.apk \
  --second-label <第二guest桌面名> --second-state <appId_下划线>.state \
  --second-expect '<首屏文案正则>'

# 先看计划不连设备
scripts/lifecycle-smoke.sh --apk <apk> --dry-run
```

- 可复跑：每轮先 `adb uninstall dev.agentphone` 再 install，证据落新的
  `/tmp/agent-phone-lifecycle-<UTC时间戳>/`（或 `--out-dir` 指定），
  不依赖上一轮状态；连跑两轮结论应一致，不一致本身就是缺陷样本，保留两份。
- 失败保留日志：无论 PASS/FAIL/中途退出，trap 都收集
  `logs/{engine.log,engine.log.1,offscreen.log,coldstart.log,logcat.txt,
  dumpsys-*.txt,*.state}`、`steps/`（每步 UI dump XML + 截图）、
  `summary.tsv` / `summary.md` / `run.log`。退出码 0=PASS、1=有 FAIL、
  2=用法/preflight 错误。
- `--skip-reinstall` 只用于调试当前安装，不是干净 profile，summary 会记
  SKIP 并注明，不得作为本清单验收轮次。

## 2. 逐步判定（与 summary.tsv 的 step 名一一对应）

| # | step | 动作 | PASS 判定 | FAIL 时先看 |
|---|---|---|---|---|
| 1 | `preflight` | get-state、ABI、props、宿主 Chrome 路径 | device + x86_64 | `logs/device.txt` |
| 2 | `clean_reinstall` | uninstall → install -g → dumpsys 版本 | install Success，版本落 summary | `steps/install.txt` |
| 3 | `bootstrap_dsh_ready` / `bootstrap_chrome_ready` / `bootstrap_second_ready` | 首启桌面，轮询 `files/catalog/{builtin_dsh,browser_chrome,<second>}.state` 首行 phase（默认预算 600s） | 三者 phase=`READY`，桌面无「装入失败」 | `logs/*.state(.stderr)`、`steps/bootstrap-desktop.xml` 里的错误码（如 `ABI_MISMATCH`） |
| 4 | `chrome_open` | 点桌面 Chrome 图标（按文案找节点坐标，不猜坐标） | 进入 guest | `steps/chrome-open.xml/.png` |
| 5 | `chrome_welcome` | 等 Welcome，点 `Use without an account` | 干净 profile 必须出现并点掉；缺席即 FAIL（`--allow-no-welcome` 仅调试，记 SKIP） | `steps/chrome-welcome.*` |
| 6 | `chrome_example_com` | 点地址栏输 `example.com` 回车（顺带点掉 No thanks/Got it 类提示） | dump 出现 `Example Domain` | `steps/chrome-example.*`、网络 |
| 7 | `chrome_home_reopen` + `chrome_home_no_ams` | HOME → 重开桌面 → 点 Chrome | 内容恢复，且 `engine.log`/logcat 无 `ams_-5`（含 `ams=-5` 变体） | `logs/engine.log` 搜 `ams` |
| 8 | `chrome_background_snapshot` | HOME 后台 → dumpsys 留证 → 重开 → dump 数可见 clickable 节点 | clickable 数 > 0（adb proxy）+ §3 MCP 伴随步骤过 | `steps/chrome-bg-snapshot.xml` |
| 9 | `chrome_close_reopen_1..3` + `chrome_cycles_no_ams` | BACK 退回容器桌面（dev.agentphone 节点+图标标签精确匹配，桌面无「搜索应用」文案）→ 重开，×3 | 每轮内容恢复、无 `ams_-5`；权威 close 见 §3 | `steps/chrome-cycle*.*` |
| 10 | `second_*`（open/first_screen/home_reopen/home_no_ams/background_snapshot/close_reopen_1..3/cycles_no_ams） | 第二 guest 重复 4、7、8、9 的等价步骤（首屏文案用 `--second-expect`） | 同 Chrome 口径；ABI 跳过只许记 SKIP | `steps/second-*.*` |
| 11 | `engine_log_no_fatal` + `final_no_ams` | 全程日志终检 | `engine.log`(+.1、offscreen) 与 logcat 无 `FATAL`、无 `ams_-5` | `logs/engine.log`、`logs/logcat.txt` |

判定纪律：

- 任一 required step FAIL = 本轮 FAIL，不删异常样本、不靠重试到过为止；
  重跑是新一轮，旧证据目录保留并在报告里引用。
- SKIP 只出现在三处且必须写明原因：`--skip-reinstall`（非干净 profile）、
  `--allow-no-welcome`、第二 guest ABI 跳过。正式验收轮次三者都不应出现。
- bootstrap READY 以 state 文件 phase 为准，不以桌面图标出现为准
  （图标在装入中也会显示）；phase=`FAILED/NEEDS_USER` 立即判 FAIL 并抄错误码。

## 3. MCP 伴随步骤（后台 snapshot / close 的权威判定）

adb 只能代理「后台后重开仍可见可点」；真正的后台 snapshot 是 dsh 经 MCP
在 guest 不切前台时读树点击。脚本轮次之后（或并行另一轮干净 profile），
在 dsh 里对 Chrome 与第二 guest 各做一遍，逐项记结果：

- [ ] `apps_list`：目标 App `ready=true`，状态与 state 文件一致。
- [ ] `app_open` 后台打开（不自动切屏，用户仍停留在原界面），记
  sessionId/epoch/windowId，状态 READY。
- [ ] `ui_snapshot`：节点 `visible=true` 且有可点 handle（不是整树
  visible=false 的框架节点）；Chrome 点地址栏或页面链接、第二 guest 点
  一个 Tab/搜索入口，`ui_click` 后再 `ui_snapshot` 回读到页面变化。
- [ ] `session_close` 后 `app_open` 重开，连跑 3 次，每次 snapshot 可见可点、
  无 `UNKNOWN_OUTCOME`/超时、无会话掉线（`SESSION_EXPIRED`/`STALE_TREE`/
  Binder died 出现即 FAIL 并抄原文）。
- [ ] 全程 `apps_list` 状态与真实会话一致（不许会话已死仍报 READY）。

## 4. 回报格式

一轮报告至少含：APK 文件名+版本（versionName/versionCode）、test34 serial
与 ABI、证据目录路径、`summary.tsv` 全文、第二 guest 是谁（或 ABI SKIP
声明）、MCP 伴随步骤逐项结果、`engine.log` 中 FATAL/ams 搜索结论。
未跑满的项写「未验」及原因，不用脚本 proxy PASS 顶替 MCP 结论，
不用模拟器结论顶替小米 14 真机结论。
