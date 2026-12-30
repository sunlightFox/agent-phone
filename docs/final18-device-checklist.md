# final18 真机自测清单（AK-1 S0+S1，小米 14，覆盖装保数据）

本版：冷启动分段探针补全 + 不可变包事实退役生成式 PM（方案 docs/KERNEL-AK1.md）。
未真机验证前不宣称达标；失败样本保留，不删异常值。

追加（P0 切片1 证据契约 + 切片5 split/ABI/linker 通用兼容）：信号双跑 diff
五分类与 aligned_rate（§6）、五 App 矩阵与启动前校验失败码（§2、§6）、
虚拟屏闸门实验结论（§7）。Chrome 只是 split/共享库验收样本，校验为通用
机制、零包名特判。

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

## 2. 五 App 矩阵打开回归（事实投影 + split/ABI/linker 启动前校验）
五 App 矩阵逐个手动前台打开并各记一行（不混报）：

| App | 样本角色 | 必记 |
|---|---|---|
| 小红书 | 网络风控/信号 diff 主样本 | 首屏、登录页结果（不保证风控必过）、§6 diff |
| 知乎 | Cronet/特权网络 setter 样本 | 存活 ≥60s、内容加载、无连环重启 |
| 应用宝 | TBS/共享库样本 | 首屏、搜一个 App 名有结果 |
| Chrome | split + trichrome 共享库样本 | 首屏、查询并点击结果、无 native 崩 |
| 淘宝类（或抖音） | 重应用/多 split 样本 | 首屏、滑动无新增卡顿 |

每行记：能进首屏、无黑屏、无闪退、登录态保留、无 native 崩；
打不开时先看失败码是否来自启动前校验（明确原因、guest 未被拉起）：
`SPLIT_GENERATION_STALE`（同版本 split 集合变了但代次未递增，需重新装入）、
`MISSING_REQUIRED_SPLIT` / `DUPLICATE_SPLIT` / `SPLIT_APK_MISSING` /
`SPLIT_NAME_PATH_MISMATCH`、`ONLY_32BIT` / `ABI_MISMATCH` /
`ABI_SPLIT_MISSING` / `PRIMARY_ABI_MISMATCH`、
`NATIVE_LIBRARY_DIR_MISSING` / `NATIVE_LIBRARY_DIR_ABI_MISMATCH`、
`LINKER_NAMESPACE_BITNESS_MISMATCH` /
`LINKER_NAMESPACE_PATH_NOT_PERMITTED`、`SHARED_LIBRARY_MISSING`。
出现上述码时抄下 code + message + details（split 名/ABI/路径），
不要靠反复重试绕过；无校验码却 native 崩的，抄 logcat 首个
UnsatisfiedLinkError/dlopen 失败行。再看 engine.log 是否 `facts_*`
异常，用回退开关复测区分（见 §4）。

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

## 6. 信号双跑 diff 验收（证据契约，P0 切片1）
对五 App 矩阵逐个双跑：同一 pair_id、同一 generation 下，宿主原生与
容器 guest 各采一份信号快照（SignalCollector），用 SignalDiff 出报告。
双跑之间不切网络、不改 VPN/代理/权限；两次采集间隔尽量短。

契约字段必齐：`schema_version`、`pair_id`、`generation`、
`native_generation` / `guest_generation`、`native_source_generation` /
`guest_source_generation`（装入代次，未知填 null 不许编）、
`generation_aligned`。generation/pair_id/source_generation 任一不一致
即 `contract_failure`（如 `generation_mismatch`），该对证据作废重采，
不许拼凑不同轮次的快照算 diff。

五分类逐字段判定，报告必带 counts 与 unexpected_fields 清单：
- `exact`：两侧同值；
- `mapped`：仅差在已声明的确定性映射（如 guest 数据目录前缀）；
- `expected_residual`：结构性残差（包可见性、installer、容器路径等），
  逐项带 reason，不许静默丢弃；
- `unexpected`：应一致却不一致，逐字段抄 native/guest 两侧值；
- `unavailable`：任一侧采不到（api_unavailable 或字段缺失），
  不计入对齐、也不算不一致。

`aligned_rate = (exact + mapped) / (exact + mapped + unexpected)`，
分母（aligned_rate_denominator）随报告一起报；分母为 0 或契约失败时
aligned_rate 必须为 null，不许报 1.0。判定口径：先报五 App 各自的
counts + aligned_rate + unexpected 清单，再谈收敛；unexpected 里出现
网络字段（transports/validated/dns_servers/proxy/vpn_active）或身份
字段（android_id_hash/oaid_hash）即为未收敛，如实记录，不伪造信号、
不承诺第三方风控必过。

## 7. 虚拟屏闸门实验结论（AK-1 §7，先于后台路线判定）
结论：HyperOS 普通权限下 VirtualDisplay resumed 后台**未经证明**——
无特权默认路径不成立（docs/KERNEL-AK1.md §7 评审修订 1），不得把
「VD 上保持 resumed」当作已可用前提排期或验收。
闸门实验（无/有 Shizuku 两档分别跑，逐项记 pass/fail + 异常原文）：
可聚焦虚拟显示创建、任意 Activity 启动到该显示、持续输入注入、
resumed 保活（切走/锁屏/后台 15 分钟后仍 resumed 且读树可见可点）。
判定：任一档全过才允许该档走 VD resumed 后台；普通权限档不过即
**失败降原生层**（L0 原生层：宿主真身 + 最小小窗/无障碍，性能与网络
构造上对等），或明确拒绝并说明，不堆 moveTaskToBack/visibility
恢复补丁。Shizuku 档只作可选增强、不作首装前提，重启重配对摩擦明示。
本节结果与 §3 后台读树结果分开报：§3 过不等于 VD 闸门过。

## 回报格式
逐 App：原生冷开 p50/p95（噪声基线）/ guest 冷开 p50/p95 / 差值 /
税账本表（seg、tax 类、p50、p95、样本数、设备、版本）/
facts 段出现情况 / 后台读树点击结果 / 异常日志片段。
另附：五 App 矩阵表（§2，每行含启动前校验失败码或「无」）、
双跑 diff 报告（§6，counts + aligned_rate + 分母 + unexpected 清单 +
generation 契约字段）、虚拟屏闸门两档逐项结果（§7）。
