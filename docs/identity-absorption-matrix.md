# 身份吸收矩阵（final28 审计修订；含 final26 新增三行）

guest 同时带着宿主 UID、虚拟 userId、guest 包名、stub 组件四种身份。系统服务只要按
其中一种校验，就会拒绝或崩溃。本表逐服务登记：guest 调用、系统按哪种身份校验、
当前处理（**吸收**=本地应答 / **改写**=改成一致身份再转发 / **原样**=直接转发 /
**未覆盖**）、证据（文件:行号，路径相对
`engine/bcore/src/main/java/top/niunaijun/blackbox/fake/service/`，另注者除外）。

判定原则：零包名特判；不伪造权限；能本地应答的吸收，必须转发的改写成宿主一致
身份再转发，平台仍做最终决定；残余 `SecurityException` 吸收为该返回类型的普通
失败值（false/0/空表/null），不穿回 guest。通用规则实现于
`IdentityAbsorptionPolicy.java:35`（包名精确改写、UID 改写、安全默认值），单测
`engine/bcore/src/test/.../IdentityAbsorptionPolicyTest.java`。

代理装入点：`../hook/HookManager.java` 的 `tryAdd(...)`（行号见各行）。
final25 整合保留 final23/24 的 isolated 注入集：Clipboard/IME 不进
`ISOLATED_INJECTORS`（isolated 子进程只装 bind 必需注入器，避免拖慢 bind），
普通 guest 进程正常装入。

## 主矩阵

| # | 服务 | guest 典型调用 | 身份校验方式 | 处理 | 证据 |
|---|---|---|---|---|---|
| 1 | UserManager (`IUserManager`) | `getApplicationRestrictions*`、`hasUserRestriction*`、`getUserInfo/isUserUnlocked/getProfileIds(虚拟userId)`、`getUsers` | other-user/app 检查：非系统不得查其他 user/app 的限制；跨 user 查询需 INTERACT_ACROSS_USERS | 限制查询**吸收**（空 Bundle/false，无托管限制的真实答案）；`getUsers` 吸收空表、`getProfileParent` 本地虚拟 UserInfo；其余**原样**转发，final25 新增 invoke 级 SE **吸收**（false/0/空表/null） | `IUserManagerProxy.java:70`（SE 吸收）、`:88`、`:97`、`:106`、`:115`；策略 `UserRestrictionsPolicy.java:27`；装入 HookManager:118 |
| 2 | RestrictionsManager (`IRestrictionsManager`) | `getApplicationRestrictions(pkg)` | 同上 other-user/app 检查（final19 Chrome 崩） | **吸收**空 Bundle | `context/RestrictionsManagerStub.java:36`；装入 HookManager:119 |
| 3 | DevicePolicy (`IDevicePolicyManager`) | `getApplicationRestrictions`、`isDeviceOwnerApp(pkg)`、`getProfileOwner*`、`getPasswordQuality`、`isAdminActive(ComponentName)`、`getStorageEncryptionStatus` | 包名须属 calling UID；多项要求 device/profile owner 身份 | 限制**吸收**空 Bundle；`getStorageEncryptionStatus` 包名**改写**转发；final25 新增 invoke 级通用包名**改写**+SE **吸收**覆盖未 hook 查询；`ComponentName` 型 admin 参数不改写，`isAdminActive(guest组件)` 真实答 false（部分覆盖） | `IDevicePolicyManagerProxy.java:52`（通用改写/吸收）、`:69`、`:106`；装入 HookManager:143 |
| 4 | JobScheduler (`IJobScheduler`) | `schedule/enqueue(JobInfo)`、`cancel*`、`getPendingJob(s)` | job 组件包名须属 calling UID，否则 IllegalArgumentException（final21 native FATAL） | 全部 guest job 调用**吸收**（RESULT_SUCCESS/true/空表，job 不在容器内触发）；不泄露宿主 job | `IJobSchedulerProxy.java:47`、`:61`；装入 HookManager:169 |
| 5 | LocaleManager (`ILocaleManager`) | `getApplicationLocales(pkg)`、`setApplicationLocales(pkg,...)` | 读他包 locale 需 READ_APP_SPECIFIC_LOCALES，guest 包名+宿主 UID 被拒 SE | 包名**改写**为宿主包转发（读真实宿主 locale）；残余 SE **吸收** | `ILocaleManagerProxy.java:47`；装入 HookManager:172 |
| 6 | ActivityManager / ActivityTaskManager (`IActivityManager`/`IActivityTaskManager`) | `bindService/bindIsolatedService/bindServiceInstance`、`startActivity/startActivities`、`startService/stopService`、`registerReceiver`、`getIntentSender`、`checkPermission` | callingPackage/组件包名须属 calling UID；isolated bind 校验 instance name 与 stub 类型；startActivity 校验 calling uid 与 source uid 一致（ams_-5） | bind：guest 目标走 stub **改写**转发（callingPackage 改宿主、isolated instance name 保留/普通 stub 丢弃），无 stub 时**吸收**为 0 不绑，绝不原样送系统；startActivity：callingPackage **改写**，guest 目标经虚拟 AMS 转发，外部目标原样；invoke 级 SE **吸收**为普通失败值。**未闭环**：HOME 后重开 ams_-5（final22）仍待真机/物理机一趟验收证明，矩阵不宣称已修 | `IActivityManagerProxy.java:105`（SE 吸收）、`:517`（bind）、`BindServicePolicy.java`；`ActivityManagerCommonProxy.java:31`、`:35`、`:102`；装入 HookManager:108 |
| 7 | AppOps (`IAppOpsService`) | `checkOperation/noteOperation/startOperation(op, uid, pkg, AttributionSource)` | op 的 uid/pkg/AttributionSource 须与 calling UID 一致 | guest 包名/虚拟 UID/AttributionSource **改写**为宿主身份转发，平台按宿主真实授权决定；故意不做 SE 吸收（int 默认 0=MODE_ALLOWED 会伪造放行） | `IAppOpsManagerProxy.java:58`、`:69`；装入 HookManager:112 |
| 8 | PackageManager (`IPackageManager`) | `getPackageInfo/getApplicationInfo/resolve*`（guest 包）、`checkPermission(perm,pkg)`、`getPackagesForUid`、`getPackageUid`、`canRequestPackageInstalls` | 包可见性按 calling UID 的 <queries>；权限按包所属 UID | guest 包由虚拟 PM **本地应答**；系统包真实透传（受宿主可见性约束）；`checkPermission` 收敛为「guest 声明且宿主 UID 真持有」；`getPackageUid/canRequestPackageInstalls` 包名**改写**转发。未 hook 方法**原样**（部分覆盖，NameNotFound 语义保留、不做 SE 吸收） | `IPackageManagerProxy.java:265` 起各 hook、`:338`、`:557`、`:664`；装入 HookManager:109 |
| 9 | NotificationManager (`INotificationManager`) | `enqueueNotificationWithTag`、渠道增删查、`areNotificationsEnabled(pkg,uid)`、`canUseFullScreenIntent(pkg,uid)`、`getImportance` | pkg+uid 须与 calling UID 一致 | 通知/渠道本地虚拟管理（**吸收**）；invoke 级包名**改写**；final25 新增命名方法（areNotificationsEnabled 等 9 个）的虚拟 UID/appId **改写**为宿主 UID（限定方法名，通知 id 不会被误改）+SE **吸收** | `INotificationManagerProxy.java:47`、`:76`、`:120`；UID 方法集 `IdentityAbsorptionPolicy.java:44`；装入 HookManager:113 |
| 10 | Clipboard (`IClipboard`) | `getPrimaryClip/setPrimaryClip/hasPrimaryClip/getPrimaryClipDescription/addPrimaryClipChangedListener(pkg,...)` | callingPackage 须属 calling UID；读剪贴板另有 OP_READ_CLIPBOARD + 前台焦点门禁 | final25 前**未覆盖**（无代理，guest 包名+宿主 UID 必被拒）；现新增代理：包名**改写**为宿主包转发（同 user 真实共享剪贴板，平台焦点/app-op 门禁仍生效），残余 SE **吸收**（null/false） | `IClipboardProxy.java:59`；装入 HookManager:170 |
| 11 | WindowManager / WindowSession (`IWindowManager`/`IWindowSession`) | `openSession`、`addToDisplay/addToDisplayAsUser`、`relayout`、`remove` | 窗口 token 归属 UID（stub activity 为宿主 UID，一致）；display 归属 | `openSession` 换入 session 代理；addToDisplay/relayout 做 display **改写**（离屏重定向）；其余 WM 方法**原样**（身份本就一致）。不做 SE 吸收（窗口返回值语义复杂，吸收会掩盖真错误） | `IWindowManagerProxy.java:38`；`IWindowSessionProxy.java:176`、`:284`、`:352`；装入 HookManager:117 |
| 12 | InputMethodManager (`IInputMethodManager`) | `startInputOrWindowGainedFocus`、`showSoftInput/hideSoftInput` | 窗口 token 归属 UID；新版 AttributionSource 的 pkg/uid 须与 caller 一致 | final25 前**未覆盖**（代理类存在但未装入 HookManager 且 getWho 返回原始 Binder，hook 永不运行）；现修复 getWho 反射取接口并装入：包名+AttributionSource **改写**转发，残余 SE **吸收**（false=未显示输入法） | `IInputMethodManagerProxy.java:56`；装入 HookManager:171 |
| 13 | InputManager (`IInputManager`, "input") | `injectInputEvent`、`getInputDeviceIds/getInputDevice` | inject 需 INJECT_EVENTS 特权（真实拒绝即正确行为）；设备枚举无包身份校验 | **未覆盖**（低风险：无 guest 包名/UID 参数，拒绝是平台真实权限决定，不伪造注入能力） | 无代理类（`fake/service/` 下无 IInputManagerProxy） |
| 14 | AlarmManager (`IAlarmManager`) | `set(...)`（全部 set* 汇入）、`canScheduleExactAlarms(pkg,userId)`、`getNextAlarmClock`、`remove` | 包名须属 calling UID；exact alarm 按包授权 | `set` **吸收**（闹钟不在容器内触发）；final25 新增 invoke 级包名**改写**+SE **吸收**覆盖 canScheduleExactAlarms 等查询（按宿主真实 exact-alarm 授权答） | `IAlarmManagerProxy.java:33`、`:49`；装入 HookManager:114 |
| 15 | AccountManager (`IAccountManager`) | `getAccounts*`、`getAuthToken*`、`addAccount*`、可见性查询 | 账户归属按 calling UID/包可见性校验，guest 包名+宿主 UID 不一致被拒 | **部分覆盖**：既有逐方法 hook 本地虚拟账户语义；final26 新增 invoke 级 SE **吸收**为普通失败值，不穿回 guest。缺口：未 hook 方法仍**原样**转发，SE 吸收只防崩——回调型方法（`addAccount/getAuthToken` 等）被吸收时回调不触发、数组/Map 型返回吸收为 null（`safeDefault` 只给 List 空表），guest 可能等待或 NPE；账户可见性语义未逐方法审计 | `IAccountManagerProxy.java:48`（SE 吸收）；装入 HookManager:144 |
| 16 | LauncherApps (`ILauncherApps`) | `getActivityList/getApplicationInfo/startMainActivity(pkg,user)`、shortcut 查询 | 包名+user 校验，跨 user 需权限 | **部分覆盖**：首个已装包名字符串参数**改写**为宿主包转发（`replaceFirstAppPkg`）；final26 新增 invoke 级 SE **吸收**。缺口：`ComponentName/UserHandle`/shortcut 内包名与虚拟 user 不改写；改写后查询答的是宿主包视角而非 guest 目录，只保证不崩、不保证语义等价 | `ILauncherAppsProxy.java:40`；装入 HookManager:140 |
| 17 | LocationManager (`ILocationManager`) | `getLastLocation/requestLocationUpdates*`、provider 查询 | AttributionSource pkg/uid 与 AppOps 校验，权限按 calling UID | **部分覆盖**：首个已装包名字符串参数**改写**转发，平台权限/AppOps 仍决定；final26 新增 invoke 级 SE **吸收**；final28 清除文件内既有 GMS 包名特判，全部包走同一通用路径（逐方法 hook 的 SE 吸收本就覆盖 `getLastLocation/requestLocationUpdates`）。缺口：`AttributionSource` 对象内 pkg/uid 不改写、非首个包名参数不改写，定位语义未逐方法审计 | `ILocationManagerProxy.java:49`；装入 HookManager:138 |


## 覆盖统计（主矩阵 17 行，三档口径）

统计口径（final28 审计修订）：**已覆盖**=登记的典型调用已有吸收和/或改写转发
机制且无已知部分缺口（不等于已真机证明）；**部分覆盖**=有机制但登记了明确
缺口（未 hook 方法原样转发、参数形态未改写、语义不等价或未闭环项），不计入
已覆盖；**未覆盖**=无代理/无机制。此前「16/17（94.1%）」把部分覆盖行计入
已覆盖，口径作废、与下表不可比。

- 已覆盖：9/17（52.9%）— UserManager、RestrictionsManager、JobScheduler、
  LocaleManager、AppOps、NotificationManager、Clipboard、InputMethodManager、
  AlarmManager
- 部分覆盖：7/17（41.2%）— DevicePolicy（ComponentName 型查询）、
  ActivityManager（ams_-5 未闭环）、PackageManager（未 hook 方法）、
  WindowManager（未 hook 方法）、AccountManager、LauncherApps、
  LocationManager（后三行为 final26 新增登记，缺口见各行；invoke 级 SE
  吸收只保证不穿回 guest 崩溃，不等于语义覆盖）
- 未覆盖：1/17（5.9%）— InputManager（低风险，见上；不默认安全，显式登记）
- final26 新增登记：Account/LauncherApps/Location 三行，invoke 级 SE 吸收补齐
  防崩层，按上口径均只算部分覆盖
- final25 新增/补强：6 个服务 — Clipboard（新建代理）、InputMethodManager（修复并
  装入）、DevicePolicy / AlarmManager / UserManager（invoke 级通用改写/SE 吸收）、
  NotificationManager（UID 改写+SE 吸收）

## 已装代理但未逐方法审计（不默认安全）

HookManager 还装入了 Shortcut、Power、Audio、MediaSession、Storage、Wifi、
Telephony、Accessibility、Autofill、Fingerprint、AppWidget、ContentProvider、
Settings 等代理（HookManager:104–209）。这些不在主矩阵逐方法审计范围内，状态为
**未审计**：有代理 ≠ 身份校验已覆盖，不计入上表任何一档。下一轮按同一四列格式
逐个登记，Shortcut（包名+user 校验）优先。AccountManager、LauncherApps、
LocationManager 已于 final26 登记为第 15–17 行（部分覆盖，见各行缺口），
不再列入未审计。

## 既有偏差（审计发现，未在本轮改动，待清理）

- `IActivityManagerProxy.checkPermission`（:883）对若干权限直接答
  PERMISSION_GRANTED（ACCOUNT_MANAGER/SEND_SMS/音频/存储媒体类），与「不伪造
  权限」原则冲突；`checkUriPermission`（:928）恒答 GRANTED。
- `IDevicePolicyManagerProxy.getDeviceOwnerName/getProfileOwnerName`（:88/:97）
  答 "BlackBox"、`getDeviceOwnerComponent`（:79）答空 ComponentName、
  `isDeviceProvisioned`（:116）恒 true：属本地编造的设备管理状态。
- `IUserManagerProxy.getUsers`（:115）答空表，与 `getProfileParent` 的虚拟
  UserInfo 不一致（guest 看到的 user 集合自相矛盾）。

以上三项是既有行为，改动会影响 guest 兼容面，单独立项处理，不在本轮矩阵补强内
顺手改。

## 验收（一趟跑完，干净 profile）

沿用身份矩阵验收序列：卸载重装 → Chrome FRE「Use without an account」→ 过通知/
搜索引擎页 → example.com 真加载 → HOME 后台存活 → 重开无 ams_-5 → 后台 snapshot
可点、close 重开连跑 3 次 → 第二个 guest App 等价重复 → 全程 engine.log 无 FATAL。
final25 新增项的等价点测：guest 内复制/粘贴文本（Clipboard）、点输入框弹键盘并
输入（IME）、`areNotificationsEnabled` 与宿主通知开关一致、exact-alarm 查询不崩。
任一步 FAIL，定位到本表哪一行缺失，补行而不是只补这一次崩溃。
