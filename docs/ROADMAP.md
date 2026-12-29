# agent-phone 分片路线

当前状态是设计完成、工程未建立。按用户 07:41 定版，Codex 能多子代理并发就多子代理，尽量展开可独立开发的工作。六个 S 切片保留为交付与验收里程碑，实际实现按下列 lane 在隔离副本并发推进。依赖约束真实联调和验收关闭，独立模块、契约实现与探针可以提前开工。任何系统边界失败都停住受影响路径并收集证据，其他无依赖 lane 继续，不把未验证能力算作完成。开发与缺陷修复由 Codex 负责，Muse 测试侧同步并发独立核验，不提交产品代码。

**工作量估算**沿用每片的首轮人日区间，不含设备排队和上游审查等待。各 lane 并发后日历工期由依赖关键路径、可用代理与设备、集成和返工决定，不能把人日直接相加作为串行排期，也不能简单除以代理数承诺完工日。宿主外观适配、首次装入、显示系统能力、引擎兼容和 dsh 运行时须按实测重估。切片只有 Muse 验收证据可复现并由 Codex 复核后才关闭。

| 切片 | 目标 | 首轮工作量 | 联调与关闭依赖 |
| --- | --- | ---: | --- |
| [S1 地基与桌面 UI](#s1-地基与桌面-ui) | 可编译多模块工程、宿主外观同步与动态行列分页、普通图标路由及首次装入进度模型 | 3–5 人日 | 当前设计及本地 JDK17、Gradle 8.9、API 35 SDK |
| [S2 容器装 App](#s2-容器装-app) | 可审计内核、宿主引用与 APK/split、隔离数据和目录、三款 App 首次装入调度 | 8–15 人日 | S1 契约，一个可重建的候选引擎及许可证据。dsh 真资源接入在 S4 关闭 |
| [S3 离屏打开与控件操作闭环](#s3-离屏打开与控件操作闭环) | 用户切走后开真实 guest，树读取、点击、滚动、输入并回读 | 10–20 人日 | S2 真实引擎与目标来源，显示系统探针，普通权限可用 |
| [S4 dsh + MCP](#s4-dsh--mcp) | dsh 首次自动装入与普通图标进入本地 web，运行时/MCP/Chrome 真实闭环 | 10–18 人日 | S1、S2 装入接口、S3，dsh web/Node/ABI 依赖和许可清单 |
| [S5 性能与网络对等](#s5-性能与网络对等) | 逐 App A/B、宿主并行负载、真实网络验证和修复，探针可提前开发 | 10–18 人日 | S2–S4 功能闭环后关闭，锁定测试 App 版本 |
| [S6 集成与出包](#s6-集成与出包) | 多 ABI 集成、首次装入及升级故障回归、签名构建与交付证据 | 5–10 人日 | S1–S5 全部关闭，许可及分发路径审查完成。构建与集成工作全程推进 |

实机被拒或候选引擎不可用时先做独立可行性复核，不沿原估算默默堆出一套全新通用引擎。并发方式不改变各片的真实交付物、红线、证据层级和退出门槛。

## 多 Codex 并发 lane 与统一集成

接口冻结由 Codex 集成负责人先完成最小版本，包含 appId/目录快照、宿主外观快照、动态行列分页、装入状态与重试、引擎/显示能力、会话租约、节点及动作结果、MCP schema、错误码与 trace 字段。先冻结共享接口再展开实现，后续契约变更经 owner 审阅并版本化，通知全部消费者后再统一集成。冻结服务于并行协作，不要求所有上游功能先完成。

| lane | 隔离副本的文件/模块所有权 | 交付物与联调边界 | Muse 同步并发核验 |
| --- | --- | --- | --- |
| 桌面 UI | `desktop/**`、约定的桌面 UI 测试文件 | 宿主外观读取、默认四列与宿主可读网格、动态行列分页、普通图标路由、临时装入进度视图。依赖冻结的快照与回调，归 S1 | 独立布局模型、宿主读取成功/拒绝、行/页边界、字体与壁纸主题测试，按红线 5、6 关闭 |
| 容器引擎 | `engine-api/**`、`engine-adapter/**` | 可审计上游、base/split 引用与加载、组件/JNI/多进程、实例数据边界。对装入和显示仅按接口交接，归 S2 | 独立 probe、许可与来源、零副本、ABI/签名和数据隔离，按红线 7、8 关闭 |
| 离屏与会话 | `session/**`、`display/**` | 租约/代次/接管、私有显示、Surface 消费、后台冷开与释放，可先做系统探针，归 S3 | 自有显示及前台输入探针、错屏/焦点、死亡撤销，与桥 lane 联调后按红线 1 关闭 |
| 控件桥 | `guest-bridge/**` | 真窗口与树来源、节点句柄/动作/回读、无语义与过期拒绝，可先用受控窗口开发，归 S3 | Muse 自建随机 token/重排/Dialog/Compose fixture，按红线 4 关闭 |
| dsh + MCP | `dsh-runtime/**`、`tools/**`、`mcp/**` | ABI 运行时闭包、本机 web 生命周期、真实 MCP、取消与结果核验。向装入 lane 提供资源准备接口，归 S4 | 两 ABI 空白 home、缺件/断线、普通图标与真实 App/Chrome 工具闭环，按红线 5 关闭 |
| 首次装入与来源 | `bootstrap/**`、`catalog/**` | 三款 App 首次自动装入、本地 dsh 准备调度、Chrome/应用宝宿主引用或合法官方取得、签名与体积、离线/重试/删除标记。不修改 dsh 运行时内部，归 S2 与 S4 集成 | 干净安装、下载/引用证据、三款可用图标、失败单项重试、离线及删除后不重装，按红线 5、6、8 关闭 |
| 性能与网络探针 | 独立原生 probe、性能/网络测试工程及各自脚本目录 | 配对采样、trace/CSV、服务器出口/DNS/Network、计算口径。工具与原生基线提前做，真实容器全轮在 S5 | Muse 同步开发独立采集/重算脚本，功能稳定后按红线 2、3 完成真机门槛 |
| 统一集成 | 根 Gradle/版本目录、`contracts/**`、`app/**`、共享 manifest、CI 与发行配置 | 维护冻结契约和文件分工，接收各 lane 补丁，统一合并与构建，持续做依赖/路由冒烟，归 S1–S6 | Muse 对固定构建哈希交叉复测，S6 干净发布包全量回归 |

- 每个 Codex 子代理从同一基线建立独立工作副本，领取模块与文件清单后并发实现和修复。共享根配置、契约、应用组装与 manifest 只有集成负责人写入，其他 lane 提交变更需求和补丁，不并发覆盖同一文件。同一模块需再拆时先按文件与接口明确子任务 owner，尽量展开当前可执行工作。
- 各 lane 交付包含变更文件清单、基线与接口版本、实现和测试、来源/许可影响、未验证项及可复现证据。测试替身只用于模块开发与测试，不进入生产目录，也不计作真实引擎、首次装入或 MCP 闭环已通过。依赖未就绪时继续模块单测、故障注入与探针，保留真实联调待办。
- 集成负责人逐批核对文件所有权与契约兼容，统一应用补丁，跑编译、契约、模块回归和跨模块冒烟后发布候选。冲突由相关 owner 协调后在集成副本解决，再同步新基线给所有 lane，禁止子代理直接覆盖集成文件或自行改共享接口。
- Muse 测试侧按 lane 在独立测试副本、模拟器/设备并发准备 fixture、执行验收和复核修复，证据按 lane、切片、构建哈希与设备归档。Muse 使用自己采集的结果。同台真机的正式性能/网络对照轮避开其他负载，避免并发测试污染数据。单 lane 通过后仍须完成跨 lane 联调与 S6 全量回归，原验收门槛不因并发降低。

## S1 地基与桌面 UI

S1 暂不含 guest 功能，先确定工程边界、启动、宿主外观读取和动态分页。默认每行四个，能读到宿主每行个数、图标大小、网格行列、壁纸、主题、深浅色、字体缩放就完全跟随，读取与降级按架构第 8 节。dsh 与普通 App 同尺寸、仅显示图标与名称、走同一点击委派。此片不造 dsh 专页、Agent 标签、控制台或图标运行装饰。打开请求交给通用路由，后端未接好只在测试中记录并如实报告未实现。首次装入的临时进度/失败重试 UI 使用冻结模型测试，生产桌面不发布未装好的可点击假图标。

**直接开工的工程结构**

    settings.gradle.kts
    build.gradle.kts
    gradle.properties
    gradle/libs.versions.toml
    gradle/wrapper/gradle-wrapper.properties
    gradlew
    gradlew.bat
    gradle/wrapper/gradle-wrapper.jar
    app/
      build.gradle.kts
      src/main/AndroidManifest.xml
      src/main/java/dev/agentphone/app/AgentPhoneApplication.kt
      src/main/java/dev/agentphone/app/MainActivity.kt
      src/main/java/dev/agentphone/app/AndroidDesktopEntryRouter.kt
      src/main/java/dev/agentphone/app/theme/AgentPhoneTheme.kt
      src/main/res/values/styles.xml
    desktop/
      build.gradle.kts
      src/main/java/dev/agentphone/desktop/DesktopScreen.kt
      src/main/java/dev/agentphone/desktop/DesktopPager.kt
      src/main/java/dev/agentphone/desktop/DesktopAppCell.kt
      src/main/java/dev/agentphone/desktop/SystemWallpaperHost.kt
      src/main/java/dev/agentphone/desktop/HostAppearanceReader.kt
      src/main/java/dev/agentphone/desktop/BootstrapProgress.kt
      src/test/java/dev/agentphone/desktop/PageLayoutTest.kt
      src/androidTest/java/dev/agentphone/desktop/DesktopPagerTest.kt
    contracts/
      build.gradle.kts
      src/main/java/dev/agentphone/contracts/AppId.kt
      src/main/java/dev/agentphone/contracts/DesktopEntry.kt
      src/main/java/dev/agentphone/contracts/LaunchRequest.kt
      src/main/java/dev/agentphone/contracts/DesktopAppearance.kt
      src/main/java/dev/agentphone/contracts/BootstrapState.kt
    catalog/
      build.gradle.kts
      src/main/java/dev/agentphone/catalog/DesktopCatalog.kt
      src/main/java/dev/agentphone/catalog/BuiltInEntries.kt

| 文件/模块 | 首片职责和边界 |
| --- | --- |
| settings.gradle.kts | 通过 Google、Maven Central 解析插件与库，锁定仓库来源，include :app、:desktop、:contracts、:catalog |
| root build.gradle.kts | 声明版本目录所提供的 Android app/library、Kotlin Android/JVM、Kotlin Compose 插件，均 apply false |
| gradle/libs.versions.toml | 集中 AGP 8.7.2、Kotlin 2.1.20、Compose BOM 2025.03.00、AndroidX Activity 1.10.1、Material3 1.3.1、JUnit 4.13.2 和插件别名 |
| gradle.properties | AndroidX、Kotlin style、合理 Gradle heap，不塞 signing secret、机器绝对路径或运行时配置 |
| Android 工程配置 | 本地工具链 Gradle 8.9/JDK 17，compile/target API 35，首片 minSdk 28（首台设备 Android 14，在容器引擎开工时复核最低 API）。Java/Kotlin target 17，Compose compiler 2.1.20。版本均须通过本地构建实证 |
| :contracts | 无 Android 依赖的稳定 appId、显示名、图标来源、启动请求、宿主外观来源/降级与行列值、首次装入阶段/错误/重试值对象，由集成 owner 维护 |
| :catalog | 首片定义 dsh、Chrome、应用宝的稳定 ID、默认来源及排序，发布已就绪项与装入状态的不可变快照。尚未装入的三款不伪装为可用项，S1 不扫描宿主包 |
| :desktop | Compose 透明桌面、宿主外观读取和逐项降级，默认四列且行数自适应，宿主网格可读则完全跟随。HorizontalPager 容量为列数乘行数。图标与名称为唯一格内内容，长文本省略，临时装入进度区仅在首次装入/失败待重试时出现 |
| :app | 单一 MAIN/LAUNCHER Activity、应用主题与系统壁纸，订阅目录/外观/装入状态，把点击和重试交通用回调。router 不按 dsh 特殊画 UI，S2 接入首帧后的异步装入调度 |
| S1 测试依赖 | JVM 页数、排序与行列模型单测。设列数 C、行数 R、容量 K=C×R，Compose UI fixture 覆盖 0、1、C−1、C、C+1、K−1、K、K+1、2K、2K+1 个条目并去重，测点击 appId、动态配置、宿主读取成功/拒绝、深浅色、字体缩放与辅助语义 |

模块依赖固定为 contracts 无 Android 依赖，desktop 只依赖 contracts，catalog 只依赖 contracts，app 依赖 desktop 和 catalog。添加 Compose UI test runner 与 debug manifest fixture，生产依赖不得引用测试 fixture。

页面合成使用宿主系统壁纸，公共配置和允许读取的 HyperOS 设置按架构第 8 节逐项取值，不可见的用户配置不从系统私有区读取。边界条目与装入状态 fixture 只用于单测或测试构建，不进入可交付桌面目录。默认列数与宿主五列/六列、至少两种高度/行数都要覆盖，不固定每页容量。

**Muse 独立验收**先分别取记录 SHA-256 的 release APK 和含测试 fixture 的 S1 测试 APK，在干净 Android 14 x86_64 模拟器安装启动。验证 release launcher 仅一个 Activity，平时桌面无额外菜单与说明。切深浅色、壁纸、主题、网格与字体缩放后复核可读属性跟随，读不到的逐项记录降级。测试 APK 上录屏点 dsh 和 fixture item，确认同一通用回调，长按无特殊菜单。独立 JVM/UI 测试按上述 C/R/K 边界集合覆盖翻页与点击，包含改列数、旋转、删除末页以及装入进度区出现/撤去后的重新分页。模拟装入、失败与重试，完成后仅剩图标和名称。证据按 test-evidence/S1/{build-sha}/ 收纳两个 APK 的哈希、测试命令输出、设备/API/ABI、Muse 录屏、宿主设置读值/降级和结果表。Muse 不复用 Codex 截图作为结果，S1 的模型路由与装入 fixture 不计作 dsh 或三款 App 已可用。

**退出条件是** Debug assemble 和 JVM/UI 测试通过，默认四列且宿主可读布局完全跟随，行数与页容量按配置/空间计算，图标文本、宿主外观、分页和手动点击回调符合设计，首次装入状态 UI 及失败重试模型通过。S1 主进程启动不创建 Node、MCP、引擎或常驻服务。S2 起首帧后的自动装入可按需调用引擎，仍不启动 Node/MCP 或自动打开应用窗口。

## S2 容器装 App

**目标与交付物**包括选一款有源码、提交、许可证及重建说明的 NewBlackbox/Bcore 类上游，做薄 engine-api/adapter 并把候选升级写入依赖台账。真实安装受控 probe App，按 appId 引用宿主 base+split 零复制，再以用户文件导入完整 APK 和 ABI split。建立独立数据空间、图标、签名/version 代次和撤销。验证 Application/Activity、Provider、进程、JNI、分享 intent、包可见性、卸载、升级和回滚。引擎 lane 与装入 lane 并发，后者新增 `:bootstrap`，依赖 `:contracts`、目录和引擎抽象，应用组装接通首帧后的首次装入。调度三款默认 App，Chrome/应用宝优先宿主官方包，否则仅按各自官方允许方式取得，不随包带第三方 APK。dsh 的资源准备接口此片接通，真实闭包在 S4 联调，此片不运行 Node/MCP。

**Muse 独立验收**从测试机安装独立版 host probe，检查容器引用路径与宿主 base/split 的实际哈希/文件数没有新增副本，再导入签名、缺 split、错 ABI、混签及完整包。覆盖 arm64-v8a 和 x86_64 对口设备，结果导入后启动、读写自身数据，重启后保留。对两 appId 写同名数据，相互不可读。升级与卸载源包后容器要么保留已知可运行版，要么明确标不可用，不能错装到系统同名包。Muse 用自己打包的 probe fixture 和证据命令，检查目录快照、进程名、安装时间线、测试前后文件列表及日志。装入测试并发覆盖官方来源/签名、断网/磁盘不足/杀进程、单项进度与重试、成功后图标出现、用户删除标记和幂等。模块 fixture 先验调度，Chrome/应用宝最终须以真实官方包运行取证，不把 fixture 成绩代填。

**联调依赖** S1 契约和组装，工作量 8–15 人日，加上候选审查等待。上游许可证未核、只支持改包或无法在目标 SDK 运行时，停止受影响引擎路径并记录退出条件。**退出门槛是** 常规独立 APK/split 可导入启动，数据空间隔离语义正确，引用路径真实不复制，appId 路由稳定，无跨到宿主同名 App 的隐式 fallback。Chrome/应用宝首次自动装入、校验、进度/失败重试、离线降级及删除后不重装符合架构 4.1，三款最终集成门槛在 S4/S6 完成。

## S3 离屏打开与控件操作闭环

**目标与交付物**包括实现会话、租约、代次和撤销，由用户先在宿主应用中活动，再让 probe App 的目标进程保持未启动并离屏冷开。尝试私有 VirtualDisplay 上的代理 Activity，采集 Surface 只消费、不解码像素，核对 BAL、显示 ID、焦点与系统输入法。guest bridge 在目标窗口读取 View/可访问的虚拟节点，绑定 treeRevision，支持 inspect/click/scroll/input/back/re-read。不支持时明确拒绝。

**Muse 独立验收**由 Muse 自带只含可测节点的 probe App，以唯一随机串做读控件、点击、滚动、输入和回读，各至少 10 轮，页面重排后旧 handle 必须拒绝。冷开时屏幕另一边录制宿主 App，持续输入，叠加目标 App 跳 Activity/Dialog/弹窗场景，任何一帧回落、焦点切走、系统键盘被目标替代都失败。输入结果须在 guest 新页面读取并一致，图片/OCR 路径的进程/依赖不允许存在。Display revoke、Binder death、操作超时分别故障注入，接管后旧租约全部无效。

**联调依赖** S2 真实引擎，工作量 10–20 人日，含 Android 14 emulator 和小米 14 验证，不含完整性能轮。离屏与控件桥 lane 先基于冻结契约和受控窗口并发实现，再联调真实 guest。先证明系统后台显示允许，前台服务申报适用。如果无受支持路径，停住对应路径，不申请 root、ADB 特权、无障碍或宿主屏幕触摸作替代。**退出门槛是** S3 一次完整打开、节点操作及回读闭环在真实运行设备通过，显示、输入与前台干扰 0 违规。

## S4 dsh + MCP

**目标与交付物**包括做 ABI 对应的本地 Node/dsh 闭包生成、许可台账、依赖图、完整性清单和首启/升级生命周期。与装入 lane 接通容器首次启动自动核验、准备 dsh 本地资源，成功后登记普通图标。点击已装入的 dsh 才启动 Node/MCP 并加载本机 web，离开页面后服务只为任务常驻，返回复用原会话。定义版本化 MCP tools/list/call 及 S3 能力映射，提供 App/Chrome 操作，取消、限制时间、断线查询和结果核验。依赖齐全的干净 home 在无模型密钥或无网络时仍可打开本机 web，缺必需组件则准确失败。每类必需 CA、preset、service/plugin 缺件都有静态加动态验证。

**Muse 独立验收**干净安装后先不点任何 App，确认首次启动容器就开始三款装入，dsh 离线资源准备成功且未启动 Node/MCP，Chrome/应用宝按合法可用来源完成后出现可用图标。再以 Muse 的本地测试 dsh profile、审阅过的 APK 和受控模型配置登录，直接点普通 dsh 图标进入 web，不经过额外按钮。通过真实 dsh 调 MCP，完成 probe App 五轮“打开 → 读节点 → 输入 → 保存/点击 → 重新读取结果”及真实 Chrome 中受控网页五轮，WebView 对照不能代替 Chrome 成绩。掐断和恢复 WebView、MCP、Node 分别检查在途操作唯一状态和可读结果。清空容器数据后重测完整首次装入，缺 CA、错 ELF ABI、坏闭包哈希、preset 引用缺失、EACCES/hardlink 不可用及端口冲突均须给出准确阶段和原因，不得报虚假成功。启动与工具调用使用端口绑定、进程树、日志证明是本地 dsh，且手动打开 guest 不启动它。

**联调依赖** S1、S2 装入接口与 S3，工作量 10–18 人日。运行时闭包构建、空白 home 和 MCP 协议测试可在 S3 关闭前并发完成。旧 Node ZIP 仅保留为前稿候选记录，本次不读取仓外材料，其许可和 targetSdk 35 冷启动未证实，若不合格要评估 JNI libnode 或另一个合法本机来源。**退出门槛是** 两目标 ABI 构建存在且各自测试机启动，dsh web、MCP 和真正 guest UI 操作闭环通过，所有必需运行服务都有版本与 hash/来源记录，首次启动三款自动装入集成与普通图标可用性通过。

## S5 性能与网络对等

**目标与交付物**包括锁定 App/版本/ABI/测试页和系统镜像，逐 App 冷开/热开、帧、输入、宿主影响、稳定性、耗能与网络探针配对采样。按 trace 分解目录、bind、虚拟化、渲染、树读写、dsh/Node、服务争用增量。优化热路径并保留每轮原始数据，不合并机型和网络组。

**Muse 独立验收**从干净设备重装同版本，用固定脚本随机交替原生/容器操作，至少每 App 冷开 20 次、热开 30 次，帧样本和 CPU/PSS 采样方式一致，独立重算 p50/p95、冷启差与掉帧 pp。每个列入“常用”的 App 各跑 30 分钟，故障、ANR、错误页面和无操作响应均计入。前台并行场景对齐实际后台完成量。原生/容器探针在固定受控域名成对发起，留服务器出口记录、DNS、Network、TLS 和 Android 网络回调证据。Muse 重新解析数据，不引用 Codex 汇总数代替原始记录。

**正式全轮依赖** S2–S4 功能闭环，工作量 10–18 人日，按 App 与温控复测可延长。原生基线、采集工具、网络 endpoint 和计算单测提前并发开发。首次装入耗时、下载与存储开销另报，正式原生/容器性能配对轮须在装入及下载结束后执行。**退出门槛是** 每个 app 单独冷启动差 ≤20%、掉帧率差 ≤5pp、30 分钟零闪退，网络取真实链路且可读信号无改写，前台其他 App 在离屏重叠任务中不被抢输入或切屏。任一未达时留在此片修复，不对外宣称性能相同。

## S6 集成与出包

**目标与交付物**包括固定 app 版本、MCP 契约与 dsh web/runtime 版本。构建 arm64-v8a 和 x86_64、调试和发布类型，复测安装、更新、保留数据、降级拒绝、清理、进程回收、无空间和权限缺失。签名、依赖许可、NOTICE、SBOM/组件台账、ABI 运行时 hash、已知限制、用户可重现实测报告及发行包逐个配对。

**Muse 独立验收**只拿候选发布 APK 和公开测试说明，在清洁设备安装，不借 debug 口令和 Codex 开发目录。以 SHA-256 固定构建，重复完整冒烟、三款首次自动装入/离线失败/重试、dsh MCP 与 Chrome 闭环、宿主外观和行列分页、冷启动对比和 30 分钟稳定轮。升级安装后核对 App 数据、目录版本及用户删除标记，错误 ABI、哈希失败、存储不足不应留下半成品。审计 APK 与全部资源确认未捆绑 Chrome/应用宝等第三方 APK。验证权限清单不含设计未授权的 root、MediaProjection 或全局无障碍。确认 debug 工具和测试 fixture 不进入 release 包。

**关闭依赖** S1–S5，工作量 5–10 人日，不含许可持有人回信或应用市场审核。统一集成 lane 从契约冻结开始持续工作，不等待最后一片才合并。**退出门槛是** Muse 清洁安装报告全绿，发布物哈希与源构建记录一致，所有未测设备和能力明确标注。无签名资格或闭包许可时只保留本地验证包。
