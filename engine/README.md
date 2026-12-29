# S2 容器装入适配器小样

基线为 `dev fc3fe24`，使用 `:contracts` 的 `AppId`。`:engine-api` 提供 JVM 契约、包集校验、数据空间布局和内存注册表。`:engine` 提供公开 SDK 的包读取、文件导入和薄适配器，面向 compileSdk 35、minSdk 28 和 JVM 17。

## 已实现的装入路径

- `SingleAdapterEngine.install` 接受指定宿主包名或用户已提供的本地文件路径。在工作线程调用；同一私有根使用一个适配器实例。宿主路径只查询目标包，用公开 PackageManager 读取当前 APK 签名、长版本号和 base/split 路径。不可见与未安装都可能表现为 `HOST_PACKAGE_NOT_FOUND`，路径不可读返回来源不可用。通过 `ZeroCopyVerifier` 以只读方式检查引用，保留原路径，装入时按目标 APK 的 ZIP 条目判断 native ABI。探针可附上装入前后的 APK/原生库文件清单核对零副本；生产装入路径不扫描私有文件树。
- 文件路径应来自调用者已获授权、可读取的原始 APK。适配器在 `filesDir/packages/<appId>/` 中创建独占 staging，写入时计算每个文件的 SHA-256。写入描述符打开后立即把文件设为只读，发布后再次检查。每个 APK 用 `getPackageArchiveInfo(GET_SIGNING_CERTIFICATES)` 读取包名、长版本和签名，从 APK 内的编译版 AndroidManifest 读取 split 身份以及显式的 `uses-split` / `configForSplit` 依赖。调用者还可传入 `requiredSplitNames`。校验后用同父目录的原子移动发布整代，失败回收本次 staging 或刚发布的代次。
- 登记按 appId 串行，同签、同包、版本不低于旧版可提交。同版本同签的显式重装可以提交新代并继续使用原数据空间。登记成功后尝试清理已退役的导入代，失败保留日志，撤销时再清理该 appId 的导入文件。数据位于 `filesDir/data-spaces/<appId>/<dataSpaceId>/`，分别建立 files、cache、databases、shared_prefs、external 与 webview。撤销只删除目标实例的数据和该 appId 的导入包文件。宿主源失效保留数据空间，重新登记时校验签名和版本。未来有内核时，打开宿主引用只复核目标包的签名、版本、路径与可读性，无轮询或 ZIP 重扫。
- `EnginePort.register` 接收调用者通过已校验来源获得的描述，复核模型、代次、ABI 和文件位置。默认 `UnavailableKernel` 返回 `ENGINE_UNAVAILABLE`，适配器仍可完成本地登记与撤销。该内核的能力均关闭，`verifiedOnDevice=false`。打开请求只允许指定 appId 和指定模式，失败立即返回。

## 证据边界与待验证项

- 宿主引用的零副本实现只到路径登记层。真实 guest、组件生命周期、类加载和资源、JNI、WebView、进程隔离、离屏、控件树、性能与网络对等均未实跑。数据目录隔离只验证布局与删除范围，guest 文件访问重定向及系统服务需要真实内核接入。
- Android 的公开 archive API 对独立 split 的签名和包字段可得性未实测。APK 清单可提供 split 身份，PackageManager 仍须返回可用的包版本及签名。返回空值或缺字段时直接拒绝，文件名不会用作 split 身份。具体 required split type 的完整闭包、资源/Dynamic Feature 依赖、签名轮换历史、ELF 及页大小都待用设备和 fixture 验证。当前版本只接受同一当前签名集合，ABI 按 ZIP 原生库目录和适配器所在进程的受支持架构判断。
- 注册表、失效状态和代次水位只在进程内保存。集成需要目录持久化、重启时装载已提交记录、已发布但未登记的代次与遗留 staging 对账，以及按包变更事件定向调用 `markHostUnavailable` 并协调停止活动会话。现有代次目录发生碰撞会拒绝发布，保留磁盘上的既有文件。进程被杀与掉电恢复未覆盖。
- 没有选定上游仓库或提交。当前模块缺少系统分享和选择器入口、包可见性声明以及启动线上的目录接线，由调用方组合。签名集合一致性也不建立首次装入的发布者信任，官方包的信任依据由来源层提供。

## 上游选型与接入

1. 记录候选仓库、固定提交、可重建产物、修改清单和依赖来源，逐项关闭 [许可审查](LICENSE-REVIEW.md)。以公开 SDK、目标 ABI、无需特权及可验证的隔离与启动开销为选型条件。
2. 在适配器内实现 `UpstreamKernel`。绑定 appId 与数据空间后才启动 guest 组件。按 base/split 依赖建立类和资源路径，验证 Application、Activity、Service、Provider、receiver、Intent、JNI 及各宿主代理槽。主进程和子进程共享相同实例映射，WebView 创建前选择数据目录后缀，换租户前退出对应进程。
3. 内核登记升级应原子替换，失败保留上一完整代次。成功前停止旧代进程和文件读取；撤销成功前停止该实例的所有进程。保持宿主引用原路径与零 APK/原生库副本。真机矩阵验证后再按证据开放对应能力。

## 与 S3 离屏的交接

S3 负责会话租约、显示和 Surface 的生命周期、输入归属、手动优先及释放顺序。集成时通过适配器内的会话协调器把 `appId / generation / session epoch / displayId` 绑定到 `AGENT_OFFSCREEN` 打开请求；当前端口尚未传递显示租约。内核必须保证初始窗口、子 Activity、Dialog 和输入归属同一离屏会话，归属不可确认时返回结构化失败。`OpenResult.Accepted` 表达内核接收请求，窗口就绪与可交互需要后续事件确认。控件桥只在目标 UI 进程和有效 Agent 租约内读写真实节点。宿主前台交互、默认网络和 resolver 保持系统路径。

## 待执行的独立验证清单

- **引用**：宿主安装带 base、至少两个 split 的受控 probe。记录原路径、大小、SHA-256、签名、版本，以及引用前后容器 APK 与 native 库文件清单。核查定向查询、原路径、可读性、不可见和卸载行为。
- **导入**：分别在 arm64-v8a 与 x86_64 设备验证独立 APK、成套 ABI/config split、JNI、包名及签名混用、缺 base/必需 split、重复项、单 32 位、错 ABI、只读文件、磁盘故障及本次回滚。记录暂存峰值与稳态文件大小，独立观察每个 split 的 PM 返回字段。
- **隔离**：两 appId 使用相同文件名、数据库键、偏好名和 WebView 站点数据。分别读回并检查宿主私有数据无复用，重启验证续用。验证第二进程与 WebView 后缀使用相同实例映射。
- **升级和撤销**：验证同签升级保留数据、失败保留上一代、同版重装、错签和降版拒绝、宿主源失效与同签恢复。删除一实例后检查其他实例及宿主包仍可用。注入杀进程和磁盘故障，核对恢复与清理。
- **运行和离屏**：绑定 probe 的真实窗口与控件树，采集主屏输入/焦点和目标显示归属。独立记录对照性能、帧和网络证据。Chrome 和应用宝应由获准来源分别验证，不随交付包分发。
