# NewBlackbox 固定提交审计与接入门禁

## 范围与结论

本轮审计对象为 ALEX5402/NewBlackbox，固定提交 89b5983（Merge PR #54 from ALEX5402/dev）。旧容器已跑通副本据核验即此提交。第三方 CloneX 亦固定 89b59836 构建 Bcore AAR。此处记录来源与候选选择事实，不代表本仓已取得、执行、构建或验证上游代码。

**当前结论：禁止 vendoring 和执行上游源码。** 仓内仅增加本地 API 桥接缝、反射探测失败关闭骨架和静态代理槽声明。没有复制上游代码、AAR 或 native 二进制，没有加入编译依赖。ReflectiveBlackBoxBridge 默认不加载上游类，入口类名须由调用方显式注入，且必须对固定提交原文和实际 API 完成核对后才能绑定。

## 谱系与许可证据表

“已核”只表示表中列出的事实有本轮已核材料支持，不把分支根文件结论扩展到全仓。原件逐文件扫描及依赖闭包仍按状态说明处理。

| 对象 | 当前记录 | 状态 | 接入前动作 |
| --- | --- | --- | --- |
| ALEX5402/NewBlackbox 提交 | 固定短提交 89b5983，标题为 Merge PR #54 from ALEX5402/dev。旧容器跑通副本对应此提交。CloneX 固定 89b59836 构建 Bcore AAR | 已核（提交选择事实）；本地副本原文、提交对象与归档哈希未在本轮复核 | 记录规范 URL、完整 SHA、获取来源、提交树与归档哈希，确认旧副本来源链 |
| 项目 README 声称 | Android 5.0~14.0+；ARM64/ARMv7/x86；Credits 为 VirtualApp/VirtualAPK；Native Hooks 为 Dobby+xDL；Reflection 为 BlackReflection+FreeReflection | 已核（README 声称）；不代表当前提交每项已实测或均属于运行依赖 | 保存固定提交 README 原文并逐项比对 build graph、源码及产物 |
| 根 LICENSE 与版权声称 | README 许可段称 Copyright 2022 BlackBox、Apache-2.0；根 LICENSE 是 Apache-2.0 文本 | 已核（所给事实）；固定提交逐文件许可未核 | 固定提交核根文件、历史、逐文件头部/SPDX、子目录及 vendored 内容 |
| NOTICE | 根目录清单未发现 NOTICE 文件 | 已核（文件存在性）；不说明无 NOTICE 义务 | 核固定提交子项目和依赖通知，并判断适用 NOTICE 与归属义务 |
| Dobby | 上游许可为 Apache-2.0 | 已核（上游许可事实）；本提交副本、版本、修改和 NOTICE 未核 | 核固定源码/子模块/二进制来源，许可证原文、哈希、改动、ABI 与再分发材料 |
| xDL | 上游许可为 MIT | 已核（上游许可事实）；本提交副本、版本、修改未核 | 核同上，并记录 MIT 版权与许可文本如何随发行包提供 |
| BlackReflection | README 提及 | 阻塞：实际来源、版本、许可、NOTICE、文件归属均未核 | 先从固定提交依赖图和源码确定身份，逐项取原文审查 |
| FreeReflection | README 提及 | 阻塞：实际来源、版本、许可、NOTICE、文件归属均未核 | 先确定是否为本提交的真实依赖，再逐项取原文审查 |
| VirtualApp / VirtualAPK 谱系 | README Credits 提及；VirtualApp 谱系有 GPL-3.0 历史与商业授权主张 | 已核（谱系风险事实）；本提交具体文件来源和授权链未核 | 逐文件追踪引入版本、贡献史、许可文本、书面授权及衍生修改；不能从 fork 根 LICENSE 推定 |
| fork 间许可差异 | 部分 fork 有商业授权引流、个别 fork 根 LICENSE 被识别为 MIT、衍生项目有 GPL-3.0 | 已核（风险事实）；不能据其他 fork 为本提交定性 | 只以固定提交文件、历史和实际纳入闭包下结论 |
| CloneX Bcore AAR | CloneX pin 89b59836 构建 Bcore AAR | 已核（固定引用事实）；AAR 本身、哈希、构建产物映射及可重建性未核 | 取得 AAR、核 ABI 和哈希，映射源码与构建环境，确认产物闭包可审计且可重建 |
| 设备/运行验证 | 旧容器副本跑通这一背景事实不等于本仓当前构建或本轮设备验证 | 未核（本仓）；本轮 verifiedOnDevice=false | 由独立构建和模拟器/物理机探针产生可复核记录 |

### Vendoring 前置门禁

所有门禁完成前，源码、资源、补丁、AAR 和 native 二进制均不得 vendoring 或进入发行包。

1. 固定规范仓库 URL、完整提交 ID、提交树与归档哈希，保存来源、获取时间和可复核记录。
2. 对固定提交做全文件清单，覆盖根 LICENSE、NOTICE、逐文件 SPDX/版权头、历史来源、子模块、vendored 代码、资源、脚本及生成文件。出现许可冲突、来源不明或权利链中断时排除文件或取得书面授权。
3. 对 Dobby、xDL、BlackReflection、FreeReflection、VirtualApp/VirtualAPK 谱系及实际依赖逐项记录精确版本/提交、原文许可证、NOTICE、版权、修改、链接方式、ABI 与来源。不能用 README 名称或上游许可替代本地副本核验。
4. 对每个预编译物建立源码到产物映射、构建脚本/工具链、ABI、哈希、依赖闭包和可重建日志。不可定位源码或无法解释的产物不得分发。
5. 审核 Apache-2.0、MIT、GPL-3.0、商业授权主张的兼容性及最终发行义务，确定许可证、版权、NOTICE、修改说明和对应源码如何随目标发行物提供。
6. 清点 hook 与隐藏 API 行为，逐项核安全和公开 SDK 边界。不得引入 root、系统签名或额外权限来弥补运行失败。
7. 许可与安全门禁通过后，再审查 AAR 接入和真机结果。门禁通过之前反射骨架只能返回不可用。

### 代理槽清单

ProxySlotPlan 是纯逻辑计划，当前静态槽位为两组。每一组的 Activity、Service、Provider、Receiver 数量均为 2，依次映射 :guest0、:guest1。

| 类型 | 槽 0 | 槽 1 | 进程名规则 |
| --- | --- | --- | --- |
| Activity | GuestSlotActivity0 | GuestSlotActivity1 | :guestN |
| Service | GuestSlotService0 | GuestSlotService1 | :guestN |
| Provider | GuestSlotProvider0 | GuestSlotProvider1 | :guestN |
| Receiver | GuestSlotReceiver0 | GuestSlotReceiver1 | :guestN |

槽位与 appId + generation 绑定。同 appId 同代请求复用其槽位；不同代须先完成清理释放，不能悄悄复用旧代；用尽时返回失败，不启动宿主 App、不跨槽抢占。manifest 项均 exported=false、无权限门槛；组件目前是静态惰性声明，不实现上游转发。常量在 ProxySlotPlan 中，数量应与 manifest 保持一致。该计划不是已验证的 NewBlackbox 实际代理组件布局，待固定提交源码核对后更新。

## guest 启动链与证据边界

目标场景为 Chrome 和应用宝。期望链路是 **装入登记 → bridge install → 离屏 launch → 控件树回读**。以下状态区分本仓已有通用能力、合作式测试代码和真实上游内核结果。

| 步骤 | 当前已实现 | 真内核待办 |
| --- | --- | --- |
| Chrome/应用宝来源和装入登记 | SingleAdapterEngine 可登记已提供的包描述、执行宿主引用/导入校验；没有这两款应用的来源或登记实跑记录 | 对合法官方包集验证身份、split/ABI、只读引用或导入和数据空间，不把 APK 随包带入 |
| NewBlackboxKernel.register → bridge.install | 本地接口和调用次序已写；默认 ReflectiveBlackBoxBridge 不可用并返回 ENGINE_UNAVAILABLE | 审查放行后，绑定固定提交真实入口，验证注册代次、组件/进程槽和回滚 |
| AGENT_OFFSCREEN → 指定显示 | 合作式 guest 有私有 VirtualDisplay 探针实现。新内核要求租约 provider 给出有效非默认 displayId；无租约直接失败 | 在真实 Bcore 中证明冷启动、所有窗口使用租约显示、无前台回退、系统拒绝后收敛 |
| 目标控件树回读 | 合作式 guest 测试代码可读其 View 树并点击/读回随机值 | 真实 Chrome 和应用宝窗口内的 bridge 注册、真实 Activity/弹窗树和节点读回均待实现并实测 |

不得把合作式 guest、旧容器的跑通背景或 CloneX 的 AAR 构建引用写作本仓真内核通过。当前无真实 Chrome/应用宝 guest 探针成功记录。

## 离屏 instrumentation 实跑

先将独立构建产物安装到 Android 模拟器或物理机，确认 adb devices -l 中设备在线。以下命令是供构建方执行的探针命令，本轮未执行。dev.agentphone.engine.test 为现有测试 APK 的 instrumentation 包名，若独立构建配置不同，应以产物实际包名替换。

模拟器：

    adb -e shell am instrument -w dev.agentphone.engine.test/dev.agentphone.engine.guest.ProbeInstrumentation

物理设备：

    adb -d shell am instrument -w dev.agentphone.engine.test/dev.agentphone.engine.guest.ProbeInstrumentation

多设备时将 -e 或 -d 换成 -s <serial>。现有合作式离屏探针创建 OWN_CONTENT_ONLY VirtualDisplay，检查 Activity displayId、帧消费和控件树交互。本轮新增 fail-closed 用例通过默认反射桥打开，预期 ENGINE_UNAVAILABLE 且没有代理 Activity 启动。其命令运行成功只证明该失败路径，不证明 guest 内核可用。

真正内核探针入口保留 TODO。Bcore 接入并通过许可/安全门禁后，另行启用 Chrome/应用宝从登记、桥安装、离屏冷开到树回读的真实 guest 用例；在此之前不得将该用例标绿。模拟器和物理机分别记录设备标识、系统构建、ABI、目标 SDK、提交/产物哈希、显示归属、焦点观测、失败类别和日志。

## 退出条件

- 固定提交来源、提交树或产物不可复核时，停止该候选接入。
- 任一源码/资源/预编译物无明确许可与来源，NOTICE 或商业授权链有未闭环冲突时，维持禁止 vendoring，排除相关项或停止候选。
- 需要未授权特权、隐藏 API 才能满足基本启动，或无法绑定目标 UI 进程/实例数据时，停止对应能力。
- 槽位数量与上游静态清单不匹配，或用尽后无法结构化失败时，不开放多实例能力。
- 离屏启动被系统拒绝、窗口/子窗口可能落到默认屏、无法证明用户焦点不变时，离屏路径必须关闭且 fail-closed。
- Chrome/应用宝控件树没有在真实 guest UI 进程内读回时，不宣称真 guest 链跑通。
- 无法获得可重建 AAR/源码映射、或许可门禁未通过时，不加依赖、不将反射入口接通。候选全部失败时保留明确边界并退出通用第三方内核路径。
