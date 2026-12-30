# agent-phone 新虚拟内核 AK-1 方案

2026-12-30 ｜ 基线 dev `e9ebce9`（final17+x64emu）｜ 目标设备小米 14 / HyperOS / arm64
依据：A 论文性能、B 开源内核、C Android 官方机制、D 代码审计四路研究（同目录）。
用户定版：开箱即用、和宿主机使用 App 一样丝滑、网络同步、可前台后台；通用机制零包名特判；每版推 dev 不动 main。

## 0. 一句话结论

没有现成内核可换上就丝滑，官方也没有普通 App 离屏操控任意 App 的路。
AK-1 = **三层运行时共用一套控件契约**：原生层保丝滑与网络（构造上对等），
自研 guest 内核重写热路径保后台离屏与隔离多开，Shizuku 只作可选增强档。
guest 内核的胜负手不是再加拦截，而是**清零五层串行税**：
stub 拉起握手、71 injector 全量装+反射代理、生成式 PM、窗口 relayout 改写状态机、
Agent 轮询全树遍历；再修三个语义错位：身份不一致、moveTaskToBack 与后台需求相反、
网络同路由但 UID/策略/信号不同源。

诚实边界：guest 稳态开销论文量级个位数百分比，可逼近原生；冷启动与兼容是主战场；
任意第三方 App 风控必过不承诺、不伪造设备/SIM 信号、不绕风控，只做真实透传与一致性。

## 1. 验收门禁（先钉死，后开发）

| 维度 | 门禁 | 证据 |
|---|---|---|
| 冷启动 | 常用 App 矩阵（小红书/知乎/应用宝/Chrome/淘宝类）guest vs 宿主 ABBA 配对，中位差 ≤20% 为达标线，逐 App 报数不混报 | 分段探针 + 真机配对表 |
| 热启动/切回 | 中位差 ≤10%，接管前台不重建 Activity | 探针 + 录屏/日志 |
| 滑动帧率 | 掉帧率差 ≤5pp，帧路径零 IO/零锁/零同步日志 | gfxinfo 对照 |
| 稳态 CPU | 同任务 CPU 差 ≤3pp（论文预算） | top/perfetto |
| 后台可操作 | 后台读树可见可点、点击输入回读、close 重开连跑 3 次、会话不掉线自愈 | MCP 真调日志 |
| 前台接管 | 用户随时接管、Agent 暂停不抢、切走恢复、状态回读真实不假 READY | 真机清单 |
| 网络同步 | 同默认网络、无自有 VPN、DNS/出口/能力信号宿主 vs guest diff 为空或逐项解释 | guest 侧探针 diff |
| 稳定 | 常用 App 30 分钟零闪退，崩溃熔断退避不连环重启 | 长稳日志 |
| 通用性 | 零包名特判，多 App 矩阵证明 | 代码审计 grep |

未达如实记录差距，不称最终；中间版只发用户真机，不发 lucian。

## 2. 三层运行时

### L0 原生层（默认，丝滑与网络的保证）
宿主已装 App 以真实身份运行：前台/系统最小小窗 + AccessibilityService 读树、
performAction、dispatchGesture；FGS specialUse 保活；BAL 豁免走无障碍绑定等正规路径。
性能与网络构造上与宿主一致，零干预。代价：操作占屏可见——用最小小窗+边缘停靠+
干完收起降到一角（final16 原型续做）。

### L1 Profile 层（可选隔离）
Work Profile（Island/Insular 设计参考，Apache-2.0）承担需数据隔离的主流 App，
原生性能网络；全机仅一个空间、需用户 provisioning，只作可选档不作首装前提。

### L2 Guest 内核 AK-1（自研重写，本方案主体）
宿主没装、多开、真后台离屏走这里。与现 Bcore 并行 A/B，feature flag 切换，
达标前 Bcore 保留回退，达标后退役。Shizuku/shell 虚拟屏作 L2.5 增强档
（宿主真身后台，原生丝滑；重启重配对摩擦明示，不作开箱前提）。

路由原则：能原生不 guest，能 profile 不 guest；guest 只承担它不可替代的
（静默装入、隔离多开、不占屏后台）。路由结果在 MCP 返回如实标注 tier，不假报。

## 3. Guest 内核重写设计（清零五层税）

### 3.1 不可变包事实（退役生成式 PM）
安装时一次性解析：包名/版本/签名/split/ABI/组件/Provider/权限/能力集，
落二进制事实文件（带签名+代次校验），启动只 mmap 读。
`PackageManagerCompat` 每 Provider 生成 ApplicationInfo+宿主 PM 反查整类删除；
C2 缓存键无签名问题随之消失。冷服务 N 包扫描写回（Settings）一并退役。

### 3.2 分层服务代理（71 injector → 按需子集）
- 能力分析：安装时按 manifest 声明与组件类型算出该 guest 需要的 injector 子集，
  不再全量装 71 个。
- L0 直通：与身份无关的服务不代理，Binder 直达系统（快调用零多跳，论文：多一跳数十~数百 µs）。
- L1 本地应答：静态事实类查询（包信息、组件、资源 id 表）本地缓存应答，不跨进程。
- L2 改写：身份相关调用签名分派改写（编译期分派表，禁反射热路径）。
- L3 吸收：特权 setter（netpolicy 等约 80 个清单以数据迁入）吸收且返回值语义与真实系统一致，
  修 Cronet 类崩溃的根因而非逐个打补丁。
- 服务引用缓存：ServiceManager 路径缓存（论文约 2 倍），失效事件驱动不轮询。

### 3.3 温进程池（仿 USAP）
预启 2–4 个 stub 槽进程并预热框架类/资源，guest 分配即 bindApplication，
省 fork+框架初始化。freezer 感知：活跃会话持 FGS lease，空闲槽允许冻结回收，
不常驻耗电。进程复用防连环重启，崩溃熔断退避。

### 3.4 冷启动四件套
- dexopt：安装时尝试为 guest dex 生成 oat/使用 Baseline Profile；私有目录 oat 行为
  列真机必验未知项，无产物时以类预加载清单补偿。
- IO 预取：学习每次启动文件访问序（IORap 仿制），下次 readahead 预取；
  阻塞 IO 占头部 App 启动 10%+，预取收益论文 5–26%。
- 资源：ApkAssets 实例缓存 + name→id 预建表（getIdentifier 约 120µs/次）。
- 少加载：启动期延迟非首屏组件/Provider（AppStarscream 中位快 10.9–20% 思路，
  只延迟 guest 自身非必需初始化，不改其语义）。

### 3.5 窗口/显示状态机（最关键重写）
- 后台 = 虚拟屏上保持 resumed、display 隔离，**废弃 moveTaskToBack**；
  不再强改 decor visibility、不再 reveal 恢复环、不再固定 sleep、不再轮询全树。
- 单一事实源：窗口 lease 由引擎事件推送（创建/迁移/销毁/焦点），Agent 订阅事件，
  状态回读与真实进程对齐，READY 只在 content-ready 后报。
- 图形零拷贝：BufferQueue/HardwareBuffer 直通，禁截屏拷贝中转；
  relayout 热路径无文件 IO、无 synchronized 主线程阻塞（final14 缓存再进一层：状态内存化）。
- 前后台迁移：同一 Activity 实例在主屏↔虚拟屏迁移不 recreate；迁移失败有界回退并明示，
  shadow starting window 与主窗口同源防黑屏错位。
- 停止条件：若 VD resumed 路线被 HyperOS 系统拒绝，重评底座，不再堆恢复补丁。

### 3.6 IO 映射（真装 hook，补死代码）
现 native FileSystemHook 从未安装（DobbyHook 零调用），路径一致性只是 Java 半覆盖。
AK-1：最小 PLT hook 集（open/openat/stat/access 等）+ 共享内存路径改写表，
只改 guest 数据路径前缀，热路径查表无锁；/proc cmdline/maps 等只做真实一致性呈现，
不伪造。Java 层别名与 native 表同源生成，防双轨不一致。

### 3.7 网络同步
- 传输同源：guest 走宿主默认网络，不启自有 VPN（ProxyVpnService 空壳删除），
  DNS 同解析器、出口同 IP、连接不借池但同路由同策略。
- 信号同源：Connectivity 代理返回宿主真实 NetworkCapabilities/LinkProperties；
  Android ID/OAID/包可见性/权限/AppOps 真实透传（现 P1 续补全）；
  特权 setter 吸收返回值一致。
- 可定位：guest 侧网络探针（DNS/TCP/TLS/TTFB/出口）与宿主同刻对照落盘 diff，
  风控命中时能分清断网/信号/服务端判定；不承诺必过。

### 3.8 诊断与自愈
异步环形日志（bcore 侧同步全局锁 append 退役），探针分段计时默认开销可忽略；
Binder 死亡退避自愈、会话 TTL 心跳、close 重开可靠（final10 成果迁入）；
CrashFuse 熔断 + 明确失败原因，不静默拒绝。

## 4. 复用与重写清单

复用：contracts/bridge 契约、catalog 安装侧事实提取、desktop/dsh/mcp、
树遍历与线协议、探针方法论、兼容策略表（setter 清单/Chromium 处理以数据迁入）、
final14 四放大器、final15/17 通用修复、x64emu 变体。
摘补丁（Apache-2.0，保留声明）：ZiTanIOI Android 16 启动链+WebView 断网修复、
Black00Z IME/Credential/split/WebView 隔离增补；agent-vscreen（MIT）接管/权限模型；
Island DPC 设计。不摘：GPL 代码、device/SIM 伪造、闭源引擎。
重写：进程管理、服务代理层、PM、窗口/显示状态机、IO 映射、诊断、身份信号层。

## 5. 开发切片（每片可验、可回退、推 dev）

- S0 计时分段探针补全（1–2 天）：冷启动全链分段、帧路径标记、ABBA 配对脚本。
- S1 不可变包事实（3–6 天）：事实文件生成/读取、生成式 PM 退役、单测+矩阵回归。
- S2 分层代理骨架（5–8 天）：能力分析、L0–L3 分派、injector 子集、引用缓存。
- S3 窗口状态机 v0（6–11 天）：lease 事件推送、VD resumed 后台、无轮询无 sleep、迁移不 recreate。
- S4 温进程池+冷启动四件套（并行）：预热槽、dexopt 验证、IO 预取、资源表。
- S5 IO 映射 native 真装 + 网络信号同源 + guest 探针 diff。
- S6 真机 ABBA 配对验收（小米 14）：多 App 矩阵、30 分钟长稳、门禁逐项判定；
  达标切默认 guest 引擎为 AK-1，Bcore 降回退；未达按税构成继续消融。

第一版开发（本轮立即开工）：S0+S1 合并为 final18——探针分段 + 不可变包事实退役生成式 PM，
固定签名覆盖装，推 dev，出包真机清单。理由：税构成先量清、最大可消除税先清，
且不依赖 VD 路线未知项，风险最低收益可测。

## 6. 风险与未知（真机必验）
1. 私有目录 dexopt 产物生成行为；2. HyperOS 对 VD resumed 后台的策略；
3. 温进程池与 cached freezer/后台杀进程的相互作用；4. native PLT hook 在
HyperOS 上的稳定性与 SELinux；5. 小红书类风控信号 diff 能否收敛到可解释；
6. Bcore/Termux/Chrome 许可未闭环，仅内部测不对外分发。

## 7. Codex 交叉评审修订（v1.1，2026-12-30，97,519 tokens）

评审总判定：方向对，7 节部分成立、2 节证据不足（VD resumed 无特权默认路径、
私有目录 dexopt），无全盘推翻。以下修订覆盖前文冲突处：

1. L2 改「能力探测后可用」：先做无/有 Shizuku 的 VD 可行性闸门
   （可聚焦显示、任意 Activity 启动、持续输入、resumed 保活），
   失败自动降 L0/L1 或明确拒绝，不堆恢复补丁。
2. 五层税建账本：可消除/不可消除/未测三类，p50/p95、样本、设备、版本齐全；
   删「清零」措辞，预热缓存消不掉真冷启动与兼容长尾。
3. 温进程池限定自有 stub 体验优化：普通应用控不了 freezer/cgroup/oom，
   不依赖冻结控制保正确性；跨 guest 复用须隔离污染测试。
4. dexopt 降实验性候选，不进保证与验收；冷启动主线为类预热/readahead/资源缓存。
5. L0 直通加身份审查：身份相关服务禁止直通（防泄露宿主包/UID/用户语义），
   直通清单逐服务评审。
6. 网络信号拆三类：传输同源/系统可观察/不可同源，逐字段标记
   真实透传/宿主归因/局部生成/unavailable。
7. native hook 覆盖写实测清单并明示残余（直接 syscall/非 PLT/vendor 库可绕过），
   未覆盖保留真实错误不静默伪造。
8. 门禁拆分：HyperOS 可行性门禁与性能验收独立；红线先测小米 14 噪声基线、
   轻重应用分层，再定数值，不预先写死 ≤20%。
9. 原生宿主真身虚拟屏、Work Profile、AppFunctions 探测升正式替代路径。

最可能翻车假设与最小验证：①HyperOS VD resumed 无特权可行性（闸门实验先行）；
②温进程池跨 guest 污染与 freezer 回收；③私有目录 dexopt 产物。
final18（S0 探针+S1 包事实）不受修订影响，探针须产出税账本格式数据。
