# NewBlackbox 逐文件引入审计

2026-12-29，开发测试副本。来源为 [ALEX5402/NewBlackbox](https://github.com/ALEX5402/NewBlackbox) 的本地只读副本
`~/workspace/agent-container-v02/work/NewBlackbox`。以下每行均为 **89b5983**。

- 完整提交 `89b59836c66f173756a4ae258cf379a957649820`
- Git tree `6be033bf6f208fc202d114cca911eccf8726f60f`
- `git archive 89b59836c66f173756a4ae258cf379a957649820` 的 tar SHA-256 为 `9225880ad9f60e2b843112420095ce74dbfa2318436b4769520431a0a6af5e9e`
- 从仓根运行 `python3 engine/audit-vendor.py ~/workspace/agent-container-v02/work/NewBlackbox` 复核原始哈希及工作副本差异。2026-12-29 复核为 {'排除': 38, '原样': 572, '已修改': 33}，本地适配差异按原始 Git blob 哈希标成“已修改”。仅首次空目录提取用 `--extract`。
- 扫描三个模块全部 Git 文件和根 LICENSE，共 643 项。{'排除': 38, '原样': 572, '已修改': 33}。全文匹配版权、SPDX 和许可关键字，AOSP 行保留年份。SPDX 标识 0 项。统计为 {'无头待核': 626, 'AOSP Apache-2.0': 11, '二进制待核': 5, 'Apache-2.0 原文': 1}。
- 路径映射为 `Bcore/** → engine/bcore/**`、`black-reflection/** → engine/black-reflection/**`、`compiler/** → engine/compiler/**`、`LICENSE → engine/bcore/LICENSE`。旧 app、Gradle wrapper、示例与其 AAR 均未引入。自写构建文件和服务注册文件不属于上游清单。
- 已适配源码仍以原始 blob 哈希作为基线，改动清单见各行状态和 [ENGINE5 报告](ENGINE5-REPORT.md)。该清单是来源与代码状态审计，不是逐文件权利链证明。

## 许可与依赖

根 LICENSE 为 Apache-2.0，README 声明 Copyright 2022 BlackBox。该树无 NOTICE 或子许可原件。
**无头待核** 表示只找到项目级许可，逐文件来源、贡献史及权利链不确定，含 VirtualApp / VirtualAPK 谱系、平台桩、BlackReflection、native 代码等。保留原有头和根许可，记录改动。未获得发行许可结论。再分发前需确认各文件谱系、GPL 或商业条款、补齐适用版权、许可证和 NOTICE、对应源码与构建证明。

| 成分 | 固定版本或标识 | 许可初核及使用方式 |
| --- | --- | --- |
| Dobby | 89b5983 的 arm64-v8a 与 armeabi-v7a 静态归档和头，无独立版本证据 | 上游 Apache-2.0 初审，静态链接，二进制来源、构建对应关系和再分发仍待核。当前模块 ABI filter 仅 arm64-v8a |
| xDL | 89b5983 内 xdl.h 和 xdl/，未锁独立版本 | 上游 MIT，源码静态链接，缺原版权与许可文本，含 LZMA 的谱系待查 |
| BlackReflection 和 compiler | 同提交源码，无独立发布版本 | 根 Apache-2.0 声明，单独授权待核。运行库与编译期处理器分开 |
| FreeReflection | com.github.tiann:FreeReflection:3.2.2 | 上游 Apache-2.0 初审，未缓存，移除 Java 备用分支，未引入 |
| Material / AppCompat | 1.3.0 / 1.2.0 | Apache-2.0 初审，移除旧 launcher 布局和样式后均不需引入 |
| toml4j | 0.7.2 | MIT 初审，无源码引用，未引入 |
| AutoService | 1.1.1 | Apache-2.0，改用标准服务描述文件，未引入 |
| JavaPoet | 1.13.0 → 1.10.0 | Apache-2.0，缓存版，仅用于 processor |
| AndroidX Core | 1.13.1 | Apache-2.0，缓存版，替代经 UI 库传入的依赖 |
| AndroidX Core / Lifecycle 解析约束 | annotation 1.8.1、annotation-experimental 1.4.1、collection 1.4.4、concurrent-futures 1.1.0、lifecycle-runtime 2.8.7、profileinstaller 1.4.0、interpolator 1.0.0、versionedparcelable 1.1.1 | AndroidX Apache-2.0。Bcore 对使用的传递版本施加缓存约束 |
| Kotlin 与 kotlinx.coroutines 解析约束 | kotlin-stdlib 2.1.20、kotlinx-coroutines-core / android 1.10.1 | Apache-2.0。Bcore 对使用的传递版本施加缓存约束 |
| empty.jar | 同提交必需的 DEX 资源 | 无版本和源码证明，限开发测试，发行前需重建或替换 |
| junit.jar / 图标 | 同提交，版本未知 | 来源不明，排除。与本仓单测 JUnit 无关 |

## 预编译物

三个模块中 **.so 为 0**，没有现成的 libblackbox.so。ARM ABI 由原路径标明，.a 不可充当 JNI 共享库。以下哈希均为源 Git 对象内容的 SHA-256。未引入外部 APK、CloneX AAR 或外部 .so。

| 来源与 ABI | 状态 | SHA-256 |
| --- | --- | --- |
| `Bcore/src/main/assets/empty.jar` | 原样 | `5edb86404046babcb37b8d68b894d9cf2aadcbf67d2c7304038f8de121fde1a6` |
| `Bcore/src/main/assets/junit.jar` | 排除 无用资源或来历待核 | `38407cd965efa9a588a128d7aca8c867fdfc513f6686f9187abf458d13260533` |
| `Bcore/src/main/cpp/Dobby/arm64-v8a/libdobby.a` | 原样 | `b0128fe5e30b5401859c389703e0515c499e0af5db9d1e4b5e8face672d61cdc` |
| `Bcore/src/main/cpp/Dobby/armeabi-v7a/libdobby.a` | 原样 | `d019b4e0015743d7a2d345ef4458537efde678ee36c7b897209870b65ed9dba5` |
| `Bcore/src/main/res/drawable/ic_launcher.png` | 排除 无用资源或来历待核 | `01cec2d4d6cc59f250e4bbfa445042c3a3b9ebf9788b9f34796e85c0af874da4` |

两份 Dobby 静态归档的来源路径标明 ABI。当前归档没有任何 .so，也没有可加载的 libblackbox.so。开发机没有 NDK。模块仅在发现本机 NDK 或显式提供 bcoreNdkVersion 时配置 ndk-build，不会为离线构建主动下载 NDK。

## 逐文件清单

| 89b5983 相对路径 | 处理 | 头部及风险 | 原文件 SHA-256 |
| --- | --- | --- | --- |
| `Bcore/.gitignore` | 排除 未采用构建文件 | 无头待核 | `7f5cd1eb554663e6fbdc80bcca54d54f3570644089d8fa065d9a6fb662b12c0c` |
| `Bcore/build.gradle` | 排除 未采用构建文件 | 无头待核 | `b7caca7391171aff8857132c639d076c99b4381eb1aac60e24a8f68448ae191c` |
| `Bcore/consumer-rules.pro` | 原样 | 无头待核 | `eaa12ac2a6731e27ded0ea7860e53644640d2d77473cf2ba2039048c18c3c0de` |
| `Bcore/proguard-rules.pro` | 排除 未采用构建文件 | 无头待核 | `ac589c5b466262383838fe0d65792e19015400202d0d32c584e082b5048c1996` |
| `Bcore/src/main/AndroidManifest.xml` | 已修改 | 无头待核 | `4ce3a91ff6c513fc48e30c5abd8661c74ce6902efd2fb4d82a16be2721c41d4e` |
| `Bcore/src/main/aidl/android/accounts/IAccountAuthenticator.aidl` | 原样 | AOSP Apache-2.0 2009 | `9491c74e7d485fc29611de6fabd0f82979853988e26b212388a60c528cdf64bd` |
| `Bcore/src/main/aidl/android/accounts/IAccountAuthenticatorResponse.aidl` | 原样 | AOSP Apache-2.0 2009 | `ec3dbbd4d5f4fecf2cac881f31e14af2001a2e8b03a53e20e395f5f75ccccfcf` |
| `Bcore/src/main/aidl/android/accounts/IAccountManagerResponse.aidl` | 原样 | 无头待核 | `26480c8755a6d1e5ff3395e49467fbb3bbc805634e8a62d294834c0a7c94005c` |
| `Bcore/src/main/aidl/android/app/IActivityManager/ContentProviderHolder.aidl` | 原样 | 无头待核 | `138e338defbe1967707faa58dcdc3fb720da2eb6163a80cbdc7fc1d18b1ddb58` |
| `Bcore/src/main/aidl/android/app/IServiceConnection.aidl` | 原样 | AOSP Apache-2.0 2007 | `97efd7ab600cfa6a1483f5f3ddcadcda3ccec9a5d70ee06f60a6ea93d99c4c37` |
| `Bcore/src/main/aidl/android/app/IStopUserCallback.aidl` | 原样 | AOSP Apache-2.0 2012 | `b39815b04cbfe825c9659d7e6bdb86a42f32a22ef3545c72816ab30e39c1ca02` |
| `Bcore/src/main/aidl/android/app/IWallpaperManagerCallback.aidl` | 原样 | AOSP Apache-2.0 2007 | `88fc018bb1a06769eaf0b34bacf490eabc8848afd145ec7f008475114694972f` |
| `Bcore/src/main/aidl/android/app/job/IJobCallback.aidl` | 原样 | AOSP Apache-2.0 2014 | `c0c4eb1add0db6737d91f82a313ea2eb36ce93dd42aae4dd5566685ee737aba9` |
| `Bcore/src/main/aidl/android/app/job/IJobService.aidl` | 原样 | 无头待核 | `c4919f7dcf278cb71633e151b8f5a4dd4ae6b418e6166bed0e009dc339c08b4d` |
| `Bcore/src/main/aidl/android/app/job/JobWorkItem.aidl` | 原样 | 无头待核 | `6ab683c25c095862614ab2a9282bec62b1b172bd03d5798789aa2f531dfcad5d` |
| `Bcore/src/main/aidl/android/content/IIntentReceiver.aidl` | 原样 | AOSP Apache-2.0 2006 | `f595913d1584bcaa41d0ef4f2752f74f89e21e5f9276cb120a71b3f8b07e0bb4` |
| `Bcore/src/main/aidl/android/content/ISyncAdapter.aidl` | 原样 | AOSP Apache-2.0 2008 | `f0b10b2001e1fa85298bcd7bf5d2942de6db11ed603bf7b742b21668d9a9713b` |
| `Bcore/src/main/aidl/android/content/ISyncContext.aidl` | 原样 | AOSP Apache-2.0 2008 | `7ebd85737ada7d758c5da8821517c2b79115e26462d660d1c05d8a2d4ba9816e` |
| `Bcore/src/main/aidl/android/content/ISyncStatusObserver.aidl` | 原样 | 无头待核 | `39604dbdaaf064c2476d4e28d64f6dcb266eaa40fb51f41c93aa4b1777d0aae1` |
| `Bcore/src/main/aidl/android/content/SyncStatusInfo.aidl` | 原样 | 无头待核 | `6061909504930288628ff3111191aa71b953f1425f0b64b2866811a8e0963a6c` |
| `Bcore/src/main/aidl/android/content/pm/IPackageDataObserver.aidl` | 原样 | 无头待核 | `c20000a78ed3f20f3207ab6d7df3280475713df2e0e66e4f74959d7959f1ca05` |
| `Bcore/src/main/aidl/android/content/pm/IPackageDeleteObserver2.aidl` | 原样 | AOSP Apache-2.0 2014 | `e1c18cc2097cf41f103f15481ec79c1dc4731fef06c2e9af081324d84dc71dcd` |
| `Bcore/src/main/aidl/android/content/pm/IPackageInstallObserver.aidl` | 原样 | 无头待核 | `cc6339dc66c6a1b6b047a75295bd981ab6319131f671398006281b2ad92778be` |
| `Bcore/src/main/aidl/android/content/pm/IPackageInstallObserver2.aidl` | 原样 | AOSP Apache-2.0 2014 | `a19b8169390099181764e25f684db22dad50ae1c33816b073a2f07c98f0cd3ca` |
| `Bcore/src/main/aidl/android/content/pm/IPackageInstallerCallback.aidl` | 原样 | 无头待核 | `bcc57937fad67ea6d678bd1fcb15ba631ba70c3abd76717cf03314ab8440765b` |
| `Bcore/src/main/aidl/android/content/pm/IPackageInstallerSession.aidl` | 原样 | 无头待核 | `f04bbba7881d5f0ae5fd02b91a076a1fdd16503c01af32a4d1b6c40ee804d5f2` |
| `Bcore/src/main/aidl/android/database/IContentObserver.aidl` | 原样 | 无头待核 | `feae011a3fecbd7986002961cd02893bcb8720d185f72b29b0778fad03b13306` |
| `Bcore/src/main/aidl/android/location/ILocationListener.aidl` | 原样 | 无头待核 | `6100b67cafa07c61216536ae30d0c1a146b03b3d41de703cbcd70741759ceec5` |
| `Bcore/src/main/aidl/android/net/IConnectivityManager.aidl` | 原样 | 无头待核 | `b8c648087b74604ae922fe9db8618e79c5f4eb090090e48aca397e6681804bf3` |
| `Bcore/src/main/aidl/android/net/wifi/IWifiScanner.aidl` | 原样 | 无头待核 | `c41f5e744fb67039261f93ddba88c1568c34756a8d6606015cc5d41140e058b7` |
| `Bcore/src/main/aidl/android/os/ISystemUpdateManager.aidl` | 原样 | 无头待核 | `757264e08854eba66059adea7ace343eb03a377e12b2c6d1006588d9af26c473` |
| `Bcore/src/main/aidl/com/android/internal/widget/ILockSettings.aidl` | 原样 | 无头待核 | `42686522e17439f53ee673ff63bfd646c8c524a85087763ee330be3bf1aefd4f` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/IBActivityThread.aidl` | 已修改 | 无头待核 | `120a3b27896da1cfecd73688c620056ea94ac5ae305a96ef72680fa118c73ed1` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/IEmpty.aidl` | 原样 | 无头待核 | `298a4a3c960211f6bbf99c19bd5b63a7e73a264115ad30e949965c5cc0f4e912` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/accounts/IBAccountManagerService.aidl` | 原样 | 无头待核 | `eb9beef8ac0a866099085f72f96e1abd269fb4a7221474b1b7fc1e5a794edca5` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/am/IBActivityManagerService.aidl` | 已修改 | 无头待核 | `bbb9aaf8384bbe883599d218394fabfb97f74d311af728b9e84f26df24d16041` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/am/IBJobManagerService.aidl` | 原样 | 无头待核 | `51a23a4f3a1f85fd5517896192787a8cfe7d2e686c0bd28c05a106118c0de2b3` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/location/IBLocationManagerService.aidl` | 原样 | 无头待核 | `019c04b25a62db665985a1aa7fd4ba3e6a8bb3180e501bdf0b45d991807f6a1d` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/notification/IBNotificationManagerService.aidl` | 原样 | 无头待核 | `7f0cde42f0ab1bef8c9edc59703c0d3c4868ce9af839d0d0c1b1645f7a32aee7` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/os/IBStorageManagerService.aidl` | 原样 | 无头待核 | `2ccf2c978a6a8d49d5200c667aea0e739b7081880e54c00e028f3bceffbfb0be` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/pm/BPackageSettings.aidl` | 原样 | 无头待核 | `f5cd164fb675eb97fc055a7167e6fa0e1aa9e5fc457345d5fb87622dd2955fe0` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/pm/IBPackageInstallerService.aidl` | 原样 | 无头待核 | `b87c4213a922fb000e54bbe128527441b217903ce7239d2fed06684d52fc559c` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/pm/IBPackageManagerService.aidl` | 原样 | 无头待核 | `ef8b97be7dd78ec777a76f00ea9e98c4ab79afccaa437fbf560518fe3105e0cf` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/user/BUserInfo.aidl` | 原样 | 无头待核 | `6edc745a5b2b6cb88935c1fdd111c0fd5dda18c31529a8bd20e2ea9a55770a61` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/core/system/user/IBUserManagerService.aidl` | 原样 | 无头待核 | `636879231f92630b8a281159309aa61cc56c5990fd8d72759fabe25347bb6cba` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/AppConfig.aidl` | 原样 | 无头待核 | `d946c68013ba29748b300360dc75db39e6c413fbf21df7720b5663ca57b78ab8` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/JobRecord.aidl` | 原样 | 无头待核 | `d69e68cfdb6337c9885488aa140eeba6a1fa9633a137aeaa867d8dc1c53bf2a3` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/UnbindRecord.aidl` | 原样 | 无头待核 | `442fd38404a072f7b63a0e7f1d036724172341a49eba90f70b552b34cd0ad743` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/am/PendingResultData.aidl` | 原样 | 无头待核 | `79160130a1932ea1ce44ecdacc52ec8a9c50e9e5bff72b8fa2402f59b3134814` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/am/ReceiverData.aidl` | 原样 | 无头待核 | `6fffc8a1820271549effe936b13d3a981ce781772e6203af53ee68708073bdb9` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/am/RunningAppProcessInfo.aidl` | 原样 | 无头待核 | `65cbec8c021a440fb37afc1d2aeedf263ab9cbddabb4dec673abf90a2bf0b1c3` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/am/RunningServiceInfo.aidl` | 原样 | 无头待核 | `80af8fe6f74871fa736c89e080b3ebee908903f752536e5679c0a198b2279878` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/location/BCell.aidl` | 原样 | 无头待核 | `36609b69b2826e48909d3d21a222b28c5f9412bc64064d355537ba082c450330` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/location/BLocation.aidl` | 原样 | 无头待核 | `34023e9ddeae37e0842723e250ee8c694d476dc9d355c285626d1ec2765135a2` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/location/BLocationConfig.aidl` | 原样 | 无头待核 | `cdfcf8b2319e734e07acea4a23877d3e267d2dfe0e16c50c2d3941a3d3041155` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/pm/InstallOption.aidl` | 原样 | 无头待核 | `14e43150c7380c3262f01c3f25cad995b27444bd08f3bbc3119d45298b04c580` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/pm/InstallResult.aidl` | 原样 | 无头待核 | `90576e3363204d2df372e0563145526559a50c445343b4555f3276b8e00a3945` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/pm/InstalledModule.aidl` | 原样 | 无头待核 | `898399d412a56a3ec2ee70e14ac6a86a44b645480cdc386a7a2894c317ab1238` |
| `Bcore/src/main/aidl/top/niunaijun/blackbox/entity/pm/InstalledPackage.aidl` | 原样 | 无头待核 | `012c9c05a5a979a294d20fa89cf9d40ac333a348b9712b32ba81f888fe3d96dc` |
| `Bcore/src/main/assets/empty.jar` | 原样 | 二进制待核 | `5edb86404046babcb37b8d68b894d9cf2aadcbf67d2c7304038f8de121fde1a6` |
| `Bcore/src/main/assets/junit.jar` | 排除 无用资源或来历待核 | 二进制待核 | `38407cd965efa9a588a128d7aca8c867fdfc513f6686f9187abf458d13260533` |
| `Bcore/src/main/cpp/Android.mk` | 已修改 | 无头待核 | `73592652bd16c09ca2a6a0091e3d10c11f02a88d6678a0519493f513e9d6b88b` |
| `Bcore/src/main/cpp/Application.mk` | 已修改 | 无头待核 | `e5382f60a204faa5ee9455aa41a7ee6612ee6f5cf15c6a4e458ebf4a88de3442` |
| `Bcore/src/main/cpp/BoxCore.cpp` | 已修改 | 无头待核 | `fc50b5433b5abb68fdf0032411daae89c0473860d12329f681b3dec20a088e74` |
| `Bcore/src/main/cpp/BoxCore.h` | 原样 | 无头待核 | `c4eb60509844467ba1ceb18bd24eedd8f191a45c925c067985f139ff27921687` |
| `Bcore/src/main/cpp/Dobby/arm64-v8a/libdobby.a` | 原样 | 二进制待核 | `b0128fe5e30b5401859c389703e0515c499e0af5db9d1e4b5e8face672d61cdc` |
| `Bcore/src/main/cpp/Dobby/armeabi-v7a/libdobby.a` | 原样 | 二进制待核 | `d019b4e0015743d7a2d345ef4458537efde678ee36c7b897209870b65ed9dba5` |
| `Bcore/src/main/cpp/Dobby/dobby.h` | 原样 | 无头待核 | `0cbb3bb6aff4c4bc37c610da8acabcbdc137c17eb261c9b80ccc46178a9d87e7` |
| `Bcore/src/main/cpp/Hook/BaseHook.cpp` | 原样 | 无头待核 | `d1e918361ec4aef61bfda4818913c954b7e3412923b1224cbb0dcac57bcc99a2` |
| `Bcore/src/main/cpp/Hook/BaseHook.h` | 原样 | 无头待核 | `117f3d983a3f315eed026447ac0d2348f39b8c65fbe19e31c681e29c89ab2445` |
| `Bcore/src/main/cpp/Hook/BinderHook.cpp` | 原样 | 无头待核 | `505d22f6b0e2b30b8dac6780e335380a9b89821e3d1face10845d7fd38e48708` |
| `Bcore/src/main/cpp/Hook/BinderHook.h` | 原样 | 无头待核 | `4488e9e5b8551c9d303280ac181a6296b813622128bfe679859f6c22f90ba9dd` |
| `Bcore/src/main/cpp/Hook/DexFileHook.cpp` | 原样 | 无头待核 | `8b9d4b53d67b62b0f8b7dd55323653e9456968986e8d4f2cdcce96bd671c4376` |
| `Bcore/src/main/cpp/Hook/DexFileHook.h` | 原样 | 无头待核 | `19c36aa3fd226f97e803441341106a20c7cec60437acdac175b69dbf5ddd01e9` |
| `Bcore/src/main/cpp/Hook/FileSystemHook.cpp` | 原样 | 无头待核 | `08c30203dcfe803e4f7c4c211ccb44792e64580c1fa1f0ec0f270537c595d700` |
| `Bcore/src/main/cpp/Hook/FileSystemHook.h` | 原样 | 无头待核 | `bd18c9ba6856902fec1bfb1ae76be097a78bfe01ffd56e5544c7c64e06b170e5` |
| `Bcore/src/main/cpp/Hook/RuntimeHook.cpp` | 原样 | 无头待核 | `1148fd8814dfe378a0e5d4a8023ef4a0712ebce1ce653bc656cdd9864a019167` |
| `Bcore/src/main/cpp/Hook/RuntimeHook.h` | 原样 | 无头待核 | `530e4bdfd84dc5d5a9095e007137984227ccfc61c6dc0ac17af8aa9315b6d3c4` |
| `Bcore/src/main/cpp/Hook/UnixFileSystemHook.cpp` | 原样 | 无头待核 | `f097d927a4f7b2f9a95d5ba9ad481ad30534244e638b3ec5cbcff71d8916045e` |
| `Bcore/src/main/cpp/Hook/UnixFileSystemHook.h` | 原样 | 无头待核 | `a78108e2b7d1ee05904868964d297d63a25ae793e00e3f6203dd5ea6a2818e05` |
| `Bcore/src/main/cpp/Hook/VMClassLoaderHook.cpp` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `21814b92fe46178a8d05f82269b628947a542b0b3ee46d5012bf6baeb644804a` |
| `Bcore/src/main/cpp/Hook/VMClassLoaderHook.h` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `c2400a0282aedb656bf5726be3c90dc4b1e63a5f6b5eee606c4f8bb0bc001c97` |
| `Bcore/src/main/cpp/IO.cpp` | 原样 | 无头待核 | `bc2e3516e9529db3dc53f5cc25afc73f6118202efba881f4ad5a0ab528f62c7d` |
| `Bcore/src/main/cpp/IO.h` | 原样 | 无头待核 | `aa31772149c9869efad09db78228f71064cfd699611c7a0db8b2e3985e187568` |
| `Bcore/src/main/cpp/JniHook/ArtMethod.h` | 原样 | 无头待核 | `603135b4158704c4bde30e4c3f1d75899eb16b3582b4e6b17c48019f298021bd` |
| `Bcore/src/main/cpp/JniHook/JniHook.cpp` | 原样 | 无头待核 | `3b7b7a1b3d19d1c296aab5f3f480322d04bf4bea321990579d6f38da05237a71` |
| `Bcore/src/main/cpp/JniHook/JniHook.h` | 原样 | 无头待核 | `89139c3f32e58e83f2d8ee306b4e740034cf97e11ddeb19f33414703382b4a28` |
| `Bcore/src/main/cpp/Log.h` | 原样 | 无头待核 | `283f392c4341c85198f5168d597cbf9e07deac2544d9e037fd7b9a1e204b5538` |
| `Bcore/src/main/cpp/Utils/AntiDetection.cpp` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `8d28092a2514443d0a14f9d76a07fc4ad44a9d08685c2ee7b047176b7cd9f6ad` |
| `Bcore/src/main/cpp/Utils/HexDump.cpp` | 原样 | 无头待核 | `e2936809cbd83d68c5482b2a6001a2783476fb340361685cd2893fc4daa6d839` |
| `Bcore/src/main/cpp/Utils/HexDump.h` | 原样 | 无头待核 | `7685104bd429e04f786be0d87165c703d7b960088ab87acdc453254291d80f63` |
| `Bcore/src/main/cpp/Utils/VirtualSpoof.cpp` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `fab78ed364b3c7ad7a85414436dbd0fd2c701c51030c9711365d4933bf98400e` |
| `Bcore/src/main/cpp/Utils/elf_util.cpp` | 原样 | 无头待核 | `f2cc0a0fe43d952c0ba3818cf11d0b3c4a410833fab0dd29746d4086ac26c2f7` |
| `Bcore/src/main/cpp/Utils/elf_util.h` | 原样 | 无头待核 | `9ca8e3841f7c24c61612d1138e74625f1542598e338ea9c9fd97fe57f9b676b9` |
| `Bcore/src/main/cpp/hidden_api.cpp` | 原样 | 无头待核 | `aff94fe2eca9568bcab24811bc7009922ac2d6fa7ff2c149a385ea25976d3d5c` |
| `Bcore/src/main/cpp/hidden_api.h` | 原样 | 无头待核 | `0c6835b6af3d4bad4bd1cf196a1a586837fdf505e521fc10bd2934f5e53533bb` |
| `Bcore/src/main/cpp/xdl.h` | 原样 | 无头待核 | `f0cbc731062c8709b6772a15c665a298689bb68b8784e9c29a00773f74b4fab2` |
| `Bcore/src/main/cpp/xdl/xdl.c` | 原样 | 无头待核 | `762b27e9d29fc2dd082cc9c2069ae2ff930abb95a22b350c23eb9a69cc72824b` |
| `Bcore/src/main/cpp/xdl/xdl.map.txt` | 原样 | 无头待核 | `884ac5187347cd1400522d02aa11fd1c85571d71943e8d9d7feda7dab995d9e2` |
| `Bcore/src/main/cpp/xdl/xdl_iterate.c` | 原样 | 无头待核 | `16028548367f9d149d3a61ed0b3e22044dff1f7c9647157dd1b2038cbd2c85ab` |
| `Bcore/src/main/cpp/xdl/xdl_iterate.h` | 原样 | 无头待核 | `dd39caa93d6e517d18ec35c5728e5839e3f09968f2f28f03fda7223b3c3bfce6` |
| `Bcore/src/main/cpp/xdl/xdl_linker.c` | 原样 | 无头待核 | `792cb5d6988b16b3817635eff131fb1c98fbc192a15e0c3dbd3b891d0d6c539a` |
| `Bcore/src/main/cpp/xdl/xdl_linker.h` | 原样 | 无头待核 | `56bed90360000edf4bd7b5ef536f57e0cd31e7eb094d6d34e05f215438330fcd` |
| `Bcore/src/main/cpp/xdl/xdl_lzma.c` | 原样 | 无头待核 | `676d71c89b8c8e0ac389c601cbf417386fd89ef75096596c1c7cd7e40c6965cf` |
| `Bcore/src/main/cpp/xdl/xdl_lzma.h` | 原样 | 无头待核 | `5a01ca72d24f412350ccba1d9a764421ad1e2593727f06a87d5c87857324c7e6` |
| `Bcore/src/main/cpp/xdl/xdl_util.c` | 原样 | 无头待核 | `47fdc398051699052f6b4b64b463cc58df1a2cf520534056f1bc884f45f0a8f0` |
| `Bcore/src/main/cpp/xdl/xdl_util.h` | 原样 | 无头待核 | `99b2189227cd66790bcf3a12b040248c3653b3f49b5db7faf8537c5ca25a9e93` |
| `Bcore/src/main/java/android/app/ActivityThread.java` | 原样 | 无头待核 | `7a5fbc3cb37bd8fdc84af4e98f774ed9aa81e9464cf8d148e2c7de466843dccd` |
| `Bcore/src/main/java/android/app/ContentProviderHolder.java` | 原样 | 无头待核 | `77af216a000329904b71005e918ed8142c6d19e830d4cd6a725b1c0b49ce0b6f` |
| `Bcore/src/main/java/android/content/IContentProvider.java` | 原样 | 无头待核 | `1b4dd20708d79753b573f9226616b2ffa231efbb05a0d964f1f20e57c6a4590e` |
| `Bcore/src/main/java/android/content/SyncInfo.java` | 原样 | 无头待核 | `c83d25de125c54c8789db95e978ac444f104d2527a192786069c5f7ab3ce5a3c` |
| `Bcore/src/main/java/android/content/SyncStatusInfo.java` | 原样 | 无头待核 | `35740349e796c91bec5fb0aee96990af011d1392a2fdb15b492aff223660630e` |
| `Bcore/src/main/java/android/content/pm/ManifestDigest.java` | 原样 | 无头待核 | `d9531c60b374e637b5a50d7985a4b180b0ebacec3b21de7a12a24c9ff8f6e173` |
| `Bcore/src/main/java/android/content/pm/PackageParser.java` | 原样 | 无头待核 | `b03f9eda3ed25466a3d8d4c880e2a58f497221ab927efa8bdea8b045bc8e4c0d` |
| `Bcore/src/main/java/android/content/pm/PackageUserState.java` | 原样 | 无头待核 | `365184a4b5d817dbae1e771ae8c3589d96c15ac58d31c7088f9eb5e285c998cc` |
| `Bcore/src/main/java/android/content/pm/VerifierInfo.java` | 原样 | 无头待核 | `b28c10eb407bab45e01c3486928c2d746937055f776fa0a8164dea91ffba2d47` |
| `Bcore/src/main/java/android/location/LocationRequest.java` | 原样 | 无头待核 | `59fe9a26e44b1c80602e9ee33b219af267aa39c19d5dc3b56648351891c8b3ef` |
| `Bcore/src/main/java/android/os/ParcelableException.java` | 原样 | 无头待核 | `5b2607e75bff6490da5c983ef30e48ff0f0d69a717ebbc86b837ddef7ea6b9ff` |
| `Bcore/src/main/java/android/os/SELinux.java` | 原样 | 无头待核 | `95f304afedc194e5bb73ebfb7df60a74a71c5fcf4d6536a8b5900de3e65ae26e` |
| `Bcore/src/main/java/android/os/ServiceManager.java` | 原样 | 无头待核 | `cee94f9ee0eeffb108371a7e1d2f2048db79ad0b684ce7fb9131109a0221aa52` |
| `Bcore/src/main/java/black/android/accounts/IAccountManager.java` | 原样 | 无头待核 | `a39aa4bee61a18d984b99f29c71dc6e2f550a61585e444b5427f640ca6c7c3ae` |
| `Bcore/src/main/java/black/android/app/Activity.java` | 原样 | 无头待核 | `97a12de793e805a1a0518129084517d60d7908b1be6534dda85cbdf2781b22fe` |
| `Bcore/src/main/java/black/android/app/ActivityClient.java` | 原样 | 无头待核 | `aa2baea656705140cb984d5afa7aa4082ef4528cb56973eb14add32534c68b06` |
| `Bcore/src/main/java/black/android/app/ActivityManager.java` | 原样 | 无头待核 | `70ce910834a48ca38e03dd74c04465f845823808cc617b8ccf9c1d2ec7870393` |
| `Bcore/src/main/java/black/android/app/ActivityManagerNative.java` | 原样 | 无头待核 | `1b9ffc684420e00c6463323604de15ad4a8b7cb1d29aa0680d9dbf9e348b77b3` |
| `Bcore/src/main/java/black/android/app/ActivityManagerOreo.java` | 原样 | 无头待核 | `5c2811b28d18333f0cae4546a28078c6a7d6961c0d2437169574922f63d72155` |
| `Bcore/src/main/java/black/android/app/ActivityTaskManager.java` | 原样 | 无头待核 | `338753dda80f2d40d6542ca594409abf6f9e5d4e27b0bff05f5cc08317cda21a` |
| `Bcore/src/main/java/black/android/app/ActivityThread.java` | 原样 | 无头待核 | `4eaf10c39e24727710a5a204db071cd9bbebb63ddbb14261fe6598d1ae7ba9d3` |
| `Bcore/src/main/java/black/android/app/ActivityThreadNMR1.java` | 原样 | 无头待核 | `d656611550aa229e2945494cfa2ab6c1ebc8748b7626bc94f177a1540c6bed77` |
| `Bcore/src/main/java/black/android/app/ActivityThreadQ.java` | 原样 | 无头待核 | `d302bf7099952ebb412f48164be910a8321e64bcaaf065f22465ab0b1a92567d` |
| `Bcore/src/main/java/black/android/app/AlarmManager.java` | 原样 | 无头待核 | `0db9e7457cd22b016d04a7633d0505011f87b8890c2881b074ed970a5e586cb9` |
| `Bcore/src/main/java/black/android/app/AppOpsManager.java` | 原样 | 无头待核 | `c66b84ecdef23decf916580f360e35251a23590d89e1523ee0f9fc2f2dcce747` |
| `Bcore/src/main/java/black/android/app/ApplicationThreadNative.java` | 原样 | 无头待核 | `c00cfe4cd3a343a6c0f07db5b7a704895b7ae840bfa13dfbcc6a5c8fc9d8f0cc` |
| `Bcore/src/main/java/black/android/app/ClientTransactionHandler.java` | 原样 | 无头待核 | `ff061c2cda0ff578987443b563893ff2d110d05def0b390610fdba518fba9fe9` |
| `Bcore/src/main/java/black/android/app/ContextImpl.java` | 原样 | 无头待核 | `fab10bfdb2bfbc4cbeff1e716858905f0105b03c9277ec88e2d294e15e159911` |
| `Bcore/src/main/java/black/android/app/ContextImplICS.java` | 原样 | 无头待核 | `9d1eca86d196eba6ff06953ed7f12a5d1265875296f8ac9c3e3bd037a53969c0` |
| `Bcore/src/main/java/black/android/app/ContextImplKitkat.java` | 原样 | 无头待核 | `fef1c616de7d0eb5b8517d8f4cb1a65f042255b78dbbd631a942912f749d3881` |
| `Bcore/src/main/java/black/android/app/IActivityManager.java` | 原样 | 无头待核 | `65768efa1b4a21176459f344935dd94071a5a43a1f0c24c99a4f07541c476859` |
| `Bcore/src/main/java/black/android/app/IActivityManagerL.java` | 原样 | 无头待核 | `d65a99d46a2da9e0e9ff533e7892cb084f740c1acd7e559b6db09606dd14c3a3` |
| `Bcore/src/main/java/black/android/app/IActivityManagerN.java` | 原样 | 无头待核 | `3ac0d2d8d55f0bd61975e43f557dbdd45032b6d89b1e27f8f8b6344d7db2c0f3` |
| `Bcore/src/main/java/black/android/app/IActivityTaskManager.java` | 原样 | 无头待核 | `b834d1a9f8a9086290c9663c63665f40e6cb69e4ad82a9ee2361133c50807794` |
| `Bcore/src/main/java/black/android/app/IAlarmManager.java` | 原样 | 无头待核 | `3dca5a005255d6c966fa99b4e2a68e046ea125b1ff871f63dc42f72846369e84` |
| `Bcore/src/main/java/black/android/app/IApplicationThread.java` | 原样 | 无头待核 | `864e407a4bd30714340d135676f7e335e93ae059124156bcf9f5ac8d995b84a5` |
| `Bcore/src/main/java/black/android/app/IApplicationThreadOreo.java` | 原样 | 无头待核 | `3d8107485a4b5030c100a66d78eb6e31cfef8cdeaf8c0f7102799762775d5dff` |
| `Bcore/src/main/java/black/android/app/ISearchManager.java` | 原样 | 无头待核 | `68741f40978374f5eeffbe329c9e172569d09103830ccc1787b09ab0a31a5da4` |
| `Bcore/src/main/java/black/android/app/IServiceConnectionO.java` | 原样 | 无头待核 | `7f6795b1befd4720226b3c6aba5a359f943299c525fa4976eef431a437083807` |
| `Bcore/src/main/java/black/android/app/IUsageStatsManager.java` | 原样 | 无头待核 | `2658dc2fb104bf2545adaaa3d4f729a6d11559e20df68b8b3ff9c6578f4cb5b8` |
| `Bcore/src/main/java/black/android/app/IWallpaperManager.java` | 原样 | 无头待核 | `a8eb0bb56fd0c434fbd42f2053ab33f536a1f0ef65ffae9d90eb75564f7c2c22` |
| `Bcore/src/main/java/black/android/app/Instrumentation.java` | 原样 | 无头待核 | `21920f797fd518f2019b54213e8aeb665aab42a634780c894b92c05f154f2885` |
| `Bcore/src/main/java/black/android/app/LoadedApk.java` | 原样 | 无头待核 | `2c873e86884f710650abeefcaa20a622087562e29d8547a877ec63aa163fe7ed` |
| `Bcore/src/main/java/black/android/app/LoadedApkHuaWei.java` | 原样 | 无头待核 | `92135250c64110cf43404decef8819ff347ce0ac908ffc199c391f38dc02b11c` |
| `Bcore/src/main/java/black/android/app/LoadedApkICS.java` | 原样 | 无头待核 | `56211e3072331b7148c6ed6a3c2bde3c761a43b1386d6f0879d1e75425aa1d3b` |
| `Bcore/src/main/java/black/android/app/LoadedApkKitkat.java` | 原样 | 无头待核 | `1053c2059761fa2fdf111d3110d66e3475e7c2306442d10797d888ebca4e500a` |
| `Bcore/src/main/java/black/android/app/Notification.java` | 原样 | 无头待核 | `a862043b7e5b419114bc69c159c76050f647a416bafc700d6b4d96325f56604f` |
| `Bcore/src/main/java/black/android/app/NotificationChannel.java` | 原样 | 无头待核 | `532eabc464c09b2f087b33d98b32029446c9dd5c665c8efb3d7bc39e9dd97b7a` |
| `Bcore/src/main/java/black/android/app/NotificationChannelGroup.java` | 原样 | 无头待核 | `cd26fa1b25723b5a3e2507914ff279ce01e604295aaeeea3744aa5352110cf48` |
| `Bcore/src/main/java/black/android/app/NotificationL.java` | 原样 | 无头待核 | `32102fe0b0b1abe3e8c914cb5b66d839fe2111fcdf17685c8e099e8f06365bfb` |
| `Bcore/src/main/java/black/android/app/NotificationM.java` | 原样 | 无头待核 | `528857d12268ce3ffd151c29397bbd57a029cd47beaa6b8099183e26108e259c` |
| `Bcore/src/main/java/black/android/app/NotificationManager.java` | 原样 | 无头待核 | `992ca6c9cfb8935268d01e71133da606602759bdc71f69d520965eab1dc806c3` |
| `Bcore/src/main/java/black/android/app/NotificationO.java` | 原样 | 无头待核 | `24ec1dabb979350b43253ff3bb764c025f39a913c11de657c02f2e5c2616f9a4` |
| `Bcore/src/main/java/black/android/app/PendingIntentJBMR2.java` | 原样 | 无头待核 | `953bcba0d97c0337dd9d345654f7a7c9d3fd9a4f821afd8033b073d67451c8c9` |
| `Bcore/src/main/java/black/android/app/PendingIntentO.java` | 原样 | 无头待核 | `c21274a836766dd3432ee61b6ab026130fc488274647b603122c006b25030593` |
| `Bcore/src/main/java/black/android/app/Service.java` | 原样 | 无头待核 | `c8b57ec3067d324d0facb2ad211f848a7035d906ecf44fcea9b40ff7762016f1` |
| `Bcore/src/main/java/black/android/app/ServiceStartArgs.java` | 原样 | 无头待核 | `aad85bae91adedb70c0169d385bc4862d93b1c7c8f7468a6785959da36c38e85` |
| `Bcore/src/main/java/black/android/app/SharedPreferencesImpl.java` | 原样 | 无头待核 | `43075caaeddc9470d353ef36aea6ad87a5a4e6497398f194062176c1b54669e8` |
| `Bcore/src/main/java/black/android/app/WallpaperManager.java` | 原样 | 无头待核 | `750af8c6f1b877dc36e104188b83a08644c3dd5f90a2037461e8ea428798806f` |
| `Bcore/src/main/java/black/android/app/admin/IDevicePolicyManager.java` | 原样 | 无头待核 | `901d572e53310653bb13b72873e1c5dae6096f1bef8b08fd5edd8319479678e7` |
| `Bcore/src/main/java/black/android/app/backup/IBackupManager.java` | 原样 | 无头待核 | `082f1a99aa577c12bb8b2f181ff3c963294b78a46365d1c0c82a68a04fd9276c` |
| `Bcore/src/main/java/black/android/app/job/IJobScheduler.java` | 原样 | 无头待核 | `b55918af2e5a0645c82abbf34baad4737448da893d9f0df32ecf2ba45d56e769` |
| `Bcore/src/main/java/black/android/app/job/JobInfo.java` | 原样 | 无头待核 | `62a3488555460ac5e68e7c3832b986813c2205d048388a44966c61f846986dbf` |
| `Bcore/src/main/java/black/android/app/job/JobParameters.java` | 原样 | 无头待核 | `eef1563f06e2f9609c31d410798a82828f6be65a6f031bb8a98b9498e710f75e` |
| `Bcore/src/main/java/black/android/app/job/JobWorkItem.java` | 原样 | 无头待核 | `d6f453736d31d96a78caad9befc1d2159b3dd3f74713444eba237bc99ecb4030` |
| `Bcore/src/main/java/black/android/app/role/IRoleManager.java` | 原样 | 无头待核 | `3fec10761094669a62f7527068401f7fb921265b1cc03bccd395ecea51406457` |
| `Bcore/src/main/java/black/android/app/servertransaction/ActivityLifecycleItem.java` | 原样 | 无头待核 | `f2350bc39a5fe6acacdfd3d9e9a20f1e75d924ffe6bad9d582c1df4fccd201be` |
| `Bcore/src/main/java/black/android/app/servertransaction/ActivityResultItem.java` | 原样 | 无头待核 | `8c7037ce2bd20a7ba0e74418ce99bb3a0450756b8549658392ccdae5d2457b2b` |
| `Bcore/src/main/java/black/android/app/servertransaction/ClientTransaction.java` | 原样 | 无头待核 | `1767f5b70c82b1c65f9f5128308fe8f6e76af9fd827f0288d09b442712a7fb83` |
| `Bcore/src/main/java/black/android/app/servertransaction/LaunchActivityItem.java` | 原样 | 无头待核 | `af1a2fe127e2282fa52676c8c7d088dbdecc5f7972a84902d8674d512c3b0ae4` |
| `Bcore/src/main/java/black/android/app/servertransaction/TopResumedActivityChangeItem.java` | 原样 | 无头待核 | `25d4f6f0ebff8413cac04e43880f67aaf28eb1a733a9613054905b48cf4465d2` |
| `Bcore/src/main/java/black/android/app/usage/IStorageStatsManager.java` | 原样 | 无头待核 | `3584ace06542f27452ce1b8e9cb21988d8a745e2d522acab54cad73641467cf0` |
| `Bcore/src/main/java/black/android/app/usage/StorageStats.java` | 原样 | 无头待核 | `be0e7487ed9d717b7332b14cb60160f6c79b5b68a2d3c218dd3fec6314e94556` |
| `Bcore/src/main/java/black/android/content/AttributionSource.java` | 原样 | 无头待核 | `7c44f017c501253cfa39bbb0b13eb1ae145c3666997be29fd552124902007f27` |
| `Bcore/src/main/java/black/android/content/AttributionSourceState.java` | 原样 | 无头待核 | `3a3ac8da545d562a962005da4e0d274c1a0ef30b6f5a8b4b407093df25c3294e` |
| `Bcore/src/main/java/black/android/content/BroadcastReceiver.java` | 原样 | 无头待核 | `9113925f869845108a4d7d8ea6ff098647ad6df3bb1238f99df1f7f888c8b390` |
| `Bcore/src/main/java/black/android/content/ClipboardManager.java` | 原样 | 无头待核 | `8f30699bb51923abd4d803fa758301c9dfc13bf7170ec9b2d5c1f6cf7e3a8882` |
| `Bcore/src/main/java/black/android/content/ClipboardManagerOreo.java` | 原样 | 无头待核 | `b0cfdebb2bb62fba7394bd9ec40ba8512eba545dc116be250d1dc73ba1dc1241` |
| `Bcore/src/main/java/black/android/content/ContentProviderClient.java` | 原样 | 无头待核 | `8dfa464ed2ed3f59d00a99c50274470933c1ee9670fb8973b9f1f4cabf1e7c93` |
| `Bcore/src/main/java/black/android/content/ContentProviderClientQ.java` | 原样 | 无头待核 | `71ee2d24bb1038488ea49f0037d3e222dbc16e8ed667d28ffecb26bdb7d789c9` |
| `Bcore/src/main/java/black/android/content/ContentProviderHolderOreo.java` | 原样 | 无头待核 | `67ae2409444203eb2e187ba388e9be316c971130a1104555752a4f6b6eb6a717` |
| `Bcore/src/main/java/black/android/content/ContentProviderNative.java` | 原样 | 无头待核 | `64b22260aa6c9992e30ff75417753e11c804046c737bc610610a89a50851bb53` |
| `Bcore/src/main/java/black/android/content/ContentResolver.java` | 原样 | 无头待核 | `d5d06f698fd3dc11cb4a95a3b8b1245e68c20f8ec62aebd9d7f7f109bee12859` |
| `Bcore/src/main/java/black/android/content/IClipboard.java` | 原样 | 无头待核 | `0b8e904bed3e97267624d65df0129381262943953cd19474d1fcb8a0afacb80b` |
| `Bcore/src/main/java/black/android/content/IContentProvider.java` | 原样 | 无头待核 | `0edf9f889a329a49687ce9f15f2abfe4c896a1d701bc65b66cafb0bf6a8b40e4` |
| `Bcore/src/main/java/black/android/content/IContentService.java` | 原样 | 无头待核 | `06a12d7a5895702a06eaa0b4636cad39e9fd531c37427e10cc4559ed5ed3bfe8` |
| `Bcore/src/main/java/black/android/content/IIntentReceiver.java` | 原样 | 无头待核 | `eb0199f30b74a0256bde0c39f5409778eb6aefb20cb00c69013b4d7e39993a6c` |
| `Bcore/src/main/java/black/android/content/IRestrictionsManager.java` | 原样 | 无头待核 | `6256802944070d2499c494aea5cd2ac9d2b1fb67ced6fdd975364ed3ef0374eb` |
| `Bcore/src/main/java/black/android/content/IntentFilter.java` | 原样 | 无头待核 | `ce95d0f69a878bf210476447fe6a3d2f26b39b2c86e0139bf86bce76c4b45e74` |
| `Bcore/src/main/java/black/android/content/IntentSender.java` | 原样 | 无头待核 | `3296c07a614d11e30566e2f2de404d5be4b5791222c1e2bda2b38972ea9f9694` |
| `Bcore/src/main/java/black/android/content/PeriodicSync.java` | 原样 | 无头待核 | `462978ba0877fabae8a58a9a48f09b7b651a2e78aed9176c206dfb0a125c79ef` |
| `Bcore/src/main/java/black/android/content/SyncAdapterType.java` | 原样 | 无头待核 | `162fa126fecd0c26ff73b3138a500a0c304dd0439f7df553863499988270569d` |
| `Bcore/src/main/java/black/android/content/SyncAdapterTypeN.java` | 原样 | 无头待核 | `daace556dc1a98e7e98b84de420c3be73465fa06e247573257513666fcc6f7d3` |
| `Bcore/src/main/java/black/android/content/SyncInfo.java` | 原样 | 无头待核 | `8718ffa20352aa1ec5a901ebdce06fbb3f465ae631859bd8cba7299ab1bf731c` |
| `Bcore/src/main/java/black/android/content/SyncRequest.java` | 原样 | 无头待核 | `e0a23059624603be666f9a65d66cd72ed01f554c8e5e6d1e55465736a7a84db5` |
| `Bcore/src/main/java/black/android/content/pm/ApplicationInfoL.java` | 原样 | 无头待核 | `1b79896788d114c150f03bae74c7de33d8d8cca8dc156cd4fb1fdf0ffcbda88e` |
| `Bcore/src/main/java/black/android/content/pm/ApplicationInfoN.java` | 原样 | 无头待核 | `fc77cd7f07a2b7032b33e4e4499a478b8c63195c62a3cba15fa70a625bc6bb54` |
| `Bcore/src/main/java/black/android/content/pm/ApplicationInfoP.java` | 原样 | 无头待核 | `3291711b9cc0ced81bf7caa2d87413cbe913800d6bcb97c09e217a6849e989bb` |
| `Bcore/src/main/java/black/android/content/pm/ILauncherApps.java` | 原样 | 无头待核 | `96218ffeba71346308a85a0e4b98fec83bdf2e5a58b00b165aa4e70de1e6b403` |
| `Bcore/src/main/java/black/android/content/pm/IShortcutService.java` | 原样 | 无头待核 | `a0613f43e3001229b3024f28dd2c7cbf62b2136b4ee5d423b818700dd2a383ea` |
| `Bcore/src/main/java/black/android/content/pm/LauncherApps.java` | 原样 | 无头待核 | `4a5cc46f716077d70652225395c7974a602fb51656de0cbe94e5c122ee1490dc` |
| `Bcore/src/main/java/black/android/content/pm/PackageInstaller.java` | 原样 | 无头待核 | `4ea78505a4c1e54680ab93eae30687a77427cc34757cb09cec6d65d5909d9a37` |
| `Bcore/src/main/java/black/android/content/pm/PackageManager.java` | 原样 | 无头待核 | `a7847053445cc5539dd8cec5d0b00fe2737e2e6a7eced6efc312c313fa29f014` |
| `Bcore/src/main/java/black/android/content/pm/PackageParser.java` | 原样 | 无头待核 | `d670496d96e2f9d2630b765207281d189e2ce478eff263d3df7064eec6b73414` |
| `Bcore/src/main/java/black/android/content/pm/PackageParserLollipop.java` | 原样 | 无头待核 | `b67f05c7d8600cb1eadee8ae18495617a205cbfa8e2c8b6fc65a19e1c936b970` |
| `Bcore/src/main/java/black/android/content/pm/PackageParserLollipop22.java` | 原样 | 无头待核 | `96de5da6e8d46b9656e29008b0729304ecd2d93f1f161a09ee8490c552488d54` |
| `Bcore/src/main/java/black/android/content/pm/PackageParserMarshmallow.java` | 原样 | 无头待核 | `689a72753caa3e3dd36e7632d710558009dc4badd39cf7d6ea3e0a3a55a418f2` |
| `Bcore/src/main/java/black/android/content/pm/PackageParserNougat.java` | 原样 | 无头待核 | `f563dddbf5c2b45230355d0cf0df5c32698109b3e52011211d8575b60c1ec5e2` |
| `Bcore/src/main/java/black/android/content/pm/PackageParserPie.java` | 原样 | 无头待核 | `efd1e31d8dab2ec72ea61e611e10abe36574de97408124fa3354c6103d4e7569` |
| `Bcore/src/main/java/black/android/content/pm/PackageUserState.java` | 原样 | 无头待核 | `c5ab417bd872e12b4ed0adeb640384e4e15e0565946d957d07a3934583363905` |
| `Bcore/src/main/java/black/android/content/pm/ParceledListSlice.java` | 原样 | 无头待核 | `a6c698373e510b48a7ff63f35904a561f5f5e02f08884b049f777a06b169cd3f` |
| `Bcore/src/main/java/black/android/content/pm/SigningInfo.java` | 原样 | 无头待核 | `7da31277a8a9e6fadb36d8c86bc256a5d5cc49db7ae8a3d2b2ac994d98079ce6` |
| `Bcore/src/main/java/black/android/content/pm/UserInfo.java` | 原样 | 无头待核 | `647256140e6c7ec89dd840504a0102bf39bd2d6f6dcf661ff58fefaf4d54af7f` |
| `Bcore/src/main/java/black/android/content/res/AssetManager.java` | 原样 | 无头待核 | `71e1ad434421cd2cb0e4b3967843d18a861864a9459494a47997ec20ff16f239` |
| `Bcore/src/main/java/black/android/content/res/CompatibilityInfo.java` | 原样 | 无头待核 | `757fc5c32f5c6367c75f343a5b8536584d3207883c765626aa6a845f6b0f589a` |
| `Bcore/src/main/java/black/android/ddm/DdmHandleAppName.java` | 原样 | 无头待核 | `a0f018fb42b0d36496ac3ff49ec15ce883dfbc67568ada4f5c7c402a58c3fd77` |
| `Bcore/src/main/java/black/android/graphics/Compatibility.java` | 原样 | 无头待核 | `d48777b005fcd5ea6a1df2797af977fa5ad87b2c3760ed646dd0eb67945318f0` |
| `Bcore/src/main/java/black/android/hardware/display/DisplayManagerGlobal.java` | 原样 | 无头待核 | `06c5a7a5d9a51956a6d5156298def3d3d91bca11e9de8809700fdd3f48636277` |
| `Bcore/src/main/java/black/android/hardware/display/IDisplayManager.java` | 原样 | 无头待核 | `b2f36b59847e6a0a57d8f6e85a4fd8911a964184ff6fd3bb9d68c265f6ca35d4` |
| `Bcore/src/main/java/black/android/hardware/location/IContextHubService.java` | 原样 | 无头待核 | `0dcc8f9ef5c20f5d9a48a5fa6bbc667da199af5e01cb5ba483a12f2dea515984` |
| `Bcore/src/main/java/black/android/location/GpsStatus.java` | 原样 | 无头待核 | `8f4af1164d85f50a1ff06af481d1e9c6de8ab3c146069d188809e5a9abf899ee` |
| `Bcore/src/main/java/black/android/location/GpsStatusL.java` | 原样 | 无头待核 | `7bbab18363f8cf46d5341ac3b0f1df14b2f08e3db939d4ec76d5af60c0fd4cb0` |
| `Bcore/src/main/java/black/android/location/ILocationListener.java` | 原样 | 无头待核 | `8ab6ea156ad4b225687f01933cf9cdb65e73971b347a75f9da8abe37e9d2d158` |
| `Bcore/src/main/java/black/android/location/ILocationManager.java` | 原样 | 无头待核 | `9dce8f9c14d4b5d22aaab5a3573a53c09883fbda72f00db4bae98552b727c82a` |
| `Bcore/src/main/java/black/android/location/LocationManager.java` | 原样 | 无头待核 | `65ce380ea8d1d55837cda2a3a33a80621acd948384f2e471a0a9180523f0244b` |
| `Bcore/src/main/java/black/android/location/LocationManagerQ.java` | 原样 | 无头待核 | `3497c0f2aa00fe600c883a3dd0cf4b4f454a8c1c57a56f858cdb47e75e0bf6de` |
| `Bcore/src/main/java/black/android/location/LocationRequestL.java` | 原样 | 无头待核 | `4d992d3154e23090ae2c0f99eac2d480f12dd06c1508b369ea1f492c883029f1` |
| `Bcore/src/main/java/black/android/location/provider/ProviderProperties.java` | 原样 | 无头待核 | `e467342c10cad16ac593239f4a0eba0f513c4f2b29d21881611bd89805104ba8` |
| `Bcore/src/main/java/black/android/media/AudioManager.java` | 原样 | 无头待核 | `93f7556beb3f28c102422c75891a09551eca4d63ee61727bcf9be14b4f9fd0e3` |
| `Bcore/src/main/java/black/android/media/IAudioService.java` | 原样 | 无头待核 | `bea88d0ed6801623a5de717e9bd11d024ce0311bfdf850245dc087c5f2a90b2f` |
| `Bcore/src/main/java/black/android/media/IMediaRouterService.java` | 原样 | 无头待核 | `a1599431c5fe48391927d903c062b7da76e1adac878756020c77f83dd065b516` |
| `Bcore/src/main/java/black/android/media/MediaRouter.java` | 原样 | 无头待核 | `2c5cf0cdf0bf69c00af5de142e1407f3dc44e44c6cfe93d6763eabc6657664c7` |
| `Bcore/src/main/java/black/android/media/session/ISessionManager.java` | 原样 | 无头待核 | `cb9b92203deddf9f7135e3d7e8ddbe4d5a795782f40bbb713edb614904522b6e` |
| `Bcore/src/main/java/black/android/net/IConnectivityManager.java` | 原样 | 无头待核 | `12d1fb669927a4e893a65ad79cc45852c3276690dab6ee71db0b7bd8b7ea3ce2` |
| `Bcore/src/main/java/black/android/net/IVpnManager.java` | 原样 | 无头待核 | `f8f26af9e6793d1a50fa7bbb27d17ebf366c9b6f76072405eb2dc277ff081e36` |
| `Bcore/src/main/java/black/android/net/NetworkInfo.java` | 原样 | 无头待核 | `4a29413ca383966bcd9ccf23d1aa8175613ddb3d722cbd6cb492e1658a158ac3` |
| `Bcore/src/main/java/black/android/net/wifi/IWifiManager.java` | 原样 | 无头待核 | `3843c9fd4d0fac7208806f359711cc5f3b0ecdd022230d50a2da8544935a7ace` |
| `Bcore/src/main/java/black/android/net/wifi/WifiInfo.java` | 原样 | 无头待核 | `75a0de079035dcd386bab7ff82b051e799f0b72bfd5aa85eadb05a91c1377f17` |
| `Bcore/src/main/java/black/android/net/wifi/WifiManager.java` | 原样 | 无头待核 | `fd2614187f5aed26485d817170cf9bf5c496b914e5f209b3050ce7815acd08eb` |
| `Bcore/src/main/java/black/android/net/wifi/WifiScanner.java` | 原样 | 无头待核 | `6ff0a97c592c576a2bad27ac588a2a4661f75178ce55c20d285507149e34e934` |
| `Bcore/src/main/java/black/android/net/wifi/WifiSsid.java` | 原样 | 无头待核 | `845c7e76ab9364e7e36439e1287a37a23d67348aa4a42ac76abb5d1696f3c85b` |
| `Bcore/src/main/java/black/android/nfc/INfcAdapter.java` | 原样 | 无头待核 | `a6e1c2fefcab8e903cc7762a13ee2569794f9f0f95830d87017f3f72285eedb8` |
| `Bcore/src/main/java/black/android/os/BaseBundle.java` | 原样 | 无头待核 | `1f5a22d8969373842f30f0489e57bc9e948ea6f37267b28013bba275b8cdec1e` |
| `Bcore/src/main/java/black/android/os/Build.java` | 原样 | 无头待核 | `bfe37f3ae3389dd251d463b4bca45c6f00087cfa0a9e4404ac6c2c5f7f055c52` |
| `Bcore/src/main/java/black/android/os/Bundle.java` | 原样 | 无头待核 | `bbe35a579eb9beb810dd66fa5b69684f2b60fc9449a3ddfe103ef6a74db5dfc0` |
| `Bcore/src/main/java/black/android/os/BundleICS.java` | 原样 | 无头待核 | `e85d5ca9a8a51952d437e9f8486811beb39c20a49186efaaf0ee45a4da196101` |
| `Bcore/src/main/java/black/android/os/DropBoxManager.java` | 原样 | 无头待核 | `8c71dbcbbe5cc6bb87f0575216a3e2abdb7a2b85d70705ad792e7841f4283dc9` |
| `Bcore/src/main/java/black/android/os/Handler.java` | 原样 | 无头待核 | `8513039cdfd111a45264e47e18c83ba58b7f5177bd6aa5e8f4b9f1a06c7d03f9` |
| `Bcore/src/main/java/black/android/os/IDeviceIdentifiersPolicyService.java` | 原样 | 无头待核 | `cf3f4ec03fc2ae28c85954d5c885bc242347df31ae0848824f58bb5cf7a79f27` |
| `Bcore/src/main/java/black/android/os/INetworkManagementService.java` | 原样 | 无头待核 | `ebf0d0f5bd293576a87ef5747208a2d78ba129f19fabb41e2132c1c762d6f2dc` |
| `Bcore/src/main/java/black/android/os/IPowerManager.java` | 原样 | 无头待核 | `204f899cd4952df4ea69637af7fe55292403a7b316f8d47ed6871f2cc33e6f82` |
| `Bcore/src/main/java/black/android/os/IUserManager.java` | 原样 | 无头待核 | `1c83d36dfd6e375dda6f54d1d3c67a952bfb38faac3daa99751306063c938dd0` |
| `Bcore/src/main/java/black/android/os/IVibratorManagerService.java` | 原样 | 无头待核 | `4365c26a0b72b564fc5529b9639e7e8c06932b7775052e8111ee1f98bfaa2c85` |
| `Bcore/src/main/java/black/android/os/MemoryFile.java` | 原样 | 无头待核 | `ce03efb75df7ca9718cd24e33b9dea4955cfadef1b4732f2d733a72bdbd67d8a` |
| `Bcore/src/main/java/black/android/os/Message.java` | 原样 | 无头待核 | `a9fafb3af6a687ba0d77d9ab5ede1dd92bf425f5c60d5bbb96732b25fffb2830` |
| `Bcore/src/main/java/black/android/os/Parcel.java` | 原样 | 无头待核 | `cac7330e2b0fb0a597169aefd78eff0893f25fbe8f3363ab08c8ce2cdeecab60` |
| `Bcore/src/main/java/black/android/os/Process.java` | 原样 | 无头待核 | `98b3bd705a5c32f6056945c7e9e467b57de8bdab002e5fd20f9345156b50c705` |
| `Bcore/src/main/java/black/android/os/ServiceManager.java` | 原样 | 无头待核 | `41bac1207f4a16e75c08d59968b620ab41963bf97dcad0f71ff8951f18ad8471` |
| `Bcore/src/main/java/black/android/os/StrictMode.java` | 原样 | 无头待核 | `e7bd67e4ec341e69edf8200a2eeac940a363eb2f79312547999a744cb3c1396d` |
| `Bcore/src/main/java/black/android/os/UserHandle.java` | 原样 | 无头待核 | `71ec685680935dfc6267a1a738be2cbef2538af88457dda7a84b1dd45e8d0e97` |
| `Bcore/src/main/java/black/android/os/health/SystemHealthManager.java` | 原样 | 无头待核 | `0a323909dc4b89dc967603f848b48a5d9fe97921cd9f4ac4ad5144805b6893a7` |
| `Bcore/src/main/java/black/android/os/mount/IMountService.java` | 原样 | 无头待核 | `78127ab092be532613d66dc11d6697680c73a9e8742abd94177e4683ef1a4f65` |
| `Bcore/src/main/java/black/android/os/storage/IStorageManager.java` | 原样 | 无头待核 | `b83fa8850797a4e6b5b6126f78a982f59c4a6b9f0048f20956894da26da1584f` |
| `Bcore/src/main/java/black/android/os/storage/StorageManager.java` | 原样 | 无头待核 | `349b1108d88eb2eb4984b98784579c8c03337911513812749d9b88b3503d95e0` |
| `Bcore/src/main/java/black/android/os/storage/StorageVolume.java` | 原样 | 无头待核 | `2a3108e280ce7466f3f6520c6ed17b1ff4013fdba18ceb01d207145a99b8d030` |
| `Bcore/src/main/java/black/android/permission/IPermissionManager.java` | 原样 | 无头待核 | `33ebe41b6946306d933aa33a0a0752a0ac4cfb865022897eca622c291cc56af1` |
| `Bcore/src/main/java/black/android/providers/Settings.java` | 原样 | 无头待核 | `1f88a5ed83d9ff545f46a14822cfe10c88389e6b52ea50eb8d565c9fc87cab52` |
| `Bcore/src/main/java/black/android/renderscript/RenderScriptCacheDir.java` | 原样 | 无头待核 | `f46bfb0bcf37dd197b834253dc2f38ee4b6711d80750e3006bd1526bce92b9c2` |
| `Bcore/src/main/java/black/android/rms/HwSysResImplP.java` | 原样 | 无头待核 | `b7ce3d397609de90a0eb0f8b693904ada062a88a736064aaee79749d3c5c65b7` |
| `Bcore/src/main/java/black/android/rms/resource/ReceiverResourceLP.java` | 原样 | 无头待核 | `c0ee29438e2b22f96aa2fabadb913881aafcf8ee48b2f03f8247e3afc79977b5` |
| `Bcore/src/main/java/black/android/rms/resource/ReceiverResourceM.java` | 原样 | 无头待核 | `4122f40e61080857eb00ead8b52c34fef1fcbde8fa91ffc64bbd8ed27fd46fb1` |
| `Bcore/src/main/java/black/android/rms/resource/ReceiverResourceN.java` | 原样 | 无头待核 | `0aa5097157fd181c96fc66b0f6b262d54a9da10919de4a36e1534828f6d61d5e` |
| `Bcore/src/main/java/black/android/rms/resource/ReceiverResourceO.java` | 原样 | 无头待核 | `2c873f700740e3cf4b3e343e3f5e0f233d334feabbfcf72fb4718231adede946` |
| `Bcore/src/main/java/black/android/security/net/config/NetworkSecurityConfigProvider.java` | 原样 | 无头待核 | `7767bee42cd1b6a3626b1c130e3b70265beab5aa2c4f6ad3132fb2dde4f00b89` |
| `Bcore/src/main/java/black/android/service/notification/StatusBarNotification.java` | 原样 | 无头待核 | `df6a646301b659444921305e6a317cae38ab24eba6f449be3678a84980687625` |
| `Bcore/src/main/java/black/android/service/persistentdata/IPersistentDataBlockService.java` | 原样 | 无头待核 | `593fab88bf7dffe5f5e4fa199b98fb1f6f8e3695db903f740a2869c12fb5b69d` |
| `Bcore/src/main/java/black/android/telephony/CellIdentityCdma.java` | 原样 | 无头待核 | `5a6e5c9f5fa3e2441742884b2fc7d16e3a3e2b5e39125466d37ee78a3bc3df5c` |
| `Bcore/src/main/java/black/android/telephony/CellIdentityGsm.java` | 原样 | 无头待核 | `91e73ac9655df6c2532d102d92451e597066866b0d0025d1c780f9ff7cea2c0c` |
| `Bcore/src/main/java/black/android/telephony/CellInfoCdma.java` | 原样 | 无头待核 | `36f816f3aa04b4d87761cf436776d5fa8967757c09322a35ede5dae1e35ba8f7` |
| `Bcore/src/main/java/black/android/telephony/CellInfoGsm.java` | 原样 | 无头待核 | `da3b362286fcd834043ce2beef13ce1346228d05e8541db250ee16bf69149292` |
| `Bcore/src/main/java/black/android/telephony/CellSignalStrengthCdma.java` | 原样 | 无头待核 | `f234c0d259290cc2682d5b28326ee093642a629d3c94f649586bef4b063a892b` |
| `Bcore/src/main/java/black/android/telephony/CellSignalStrengthGsm.java` | 原样 | 无头待核 | `d3637061e8055b4bdd9d55f21c051d73dcda7927c1c91e7417d3ee8da493ec3a` |
| `Bcore/src/main/java/black/android/telephony/NeighboringCellInfo.java` | 原样 | 无头待核 | `002f400429df88f362831370c66b7545b16cabdc2b70e6baf262e58cc9eff220` |
| `Bcore/src/main/java/black/android/telephony/SmsManager.java` | 原样 | 无头待核 | `99796b669534c0d161e787b700a442f510d54f25dec0017df908db7e2ad47562` |
| `Bcore/src/main/java/black/android/telephony/TelephonyManager.java` | 原样 | 无头待核 | `31a6dca3b513a37ac99b2d34dff2a046bb6d692272100a07ddb167db5f07798d` |
| `Bcore/src/main/java/black/android/util/Singleton.java` | 原样 | 无头待核 | `faf7b54b15a3959f7368a2b4d5a24a803d76e1108c3a23bdbb94d0185f89a0d6` |
| `Bcore/src/main/java/black/android/view/CompatibilityInfoHolder.java` | 原样 | 无头待核 | `803818b80db42fa841cfbafe270c2f3ae9e1e5feab3452b0cab76bfd7c651995` |
| `Bcore/src/main/java/black/android/view/Display.java` | 原样 | 无头待核 | `3bac105079136c13f01846f077aa4548bb8d4523f1707fb1f3d5655bf01f6aa4` |
| `Bcore/src/main/java/black/android/view/DisplayAdjustments.java` | 原样 | 无头待核 | `7459337b89a8499bbcbeaf18856cfe6ffc988e78617f1ca6c2f0a50ead85f2b8` |
| `Bcore/src/main/java/black/android/view/HardwareRenderer.java` | 原样 | 无头待核 | `36435c280433eedb70bbf5a1b14f90b60146c617af4d6ad165cef09790aaf758` |
| `Bcore/src/main/java/black/android/view/IAutoFillManager.java` | 原样 | 无头待核 | `09213312b9eaa96d6cd22ced1fac8cd42c77dd706de97b51213d652dc89e91f0` |
| `Bcore/src/main/java/black/android/view/IGraphicsStats.java` | 原样 | 无头待核 | `fc6b258bd01a44cd7e4a0e3da9d2b42ae88ab76558599d84d3d8ceb8e909b4b4` |
| `Bcore/src/main/java/black/android/view/IWindowManager.java` | 原样 | 无头待核 | `f731d748cd79b31f9dfd82c70f1f483cf189aadfb7c04cb0db3386bf91458832` |
| `Bcore/src/main/java/black/android/view/RenderScript.java` | 原样 | 无头待核 | `0939faca606e12d567c5a2a0ceb800ccd595dd10a1f4b679f31702d395721852` |
| `Bcore/src/main/java/black/android/view/SurfaceControl.java` | 原样 | 无头待核 | `35dea97aa3b81e5cbb6eaee0b6cbceb20642426b1e5a24983e21b7532c11903b` |
| `Bcore/src/main/java/black/android/view/ThreadedRenderer.java` | 原样 | 无头待核 | `4b38693ccefcdc8a6f7b7c8766690ccd9b424d30cd2ef80582b6cc439ad7f916` |
| `Bcore/src/main/java/black/android/view/WindowManagerGlobal.java` | 原样 | 无头待核 | `141647cd0bc9e181c8e1aafa25c418d7242ab5b64fd3d09d060a0775bac57c34` |
| `Bcore/src/main/java/black/android/view/accessibility/IAccessibilityManager.java` | 原样 | 无头待核 | `61423530b1b7720d66f373b0ae6195260c403ed700aab44cacb5c8bd665d9df1` |
| `Bcore/src/main/java/black/android/webkit/IWebViewUpdateService.java` | 原样 | 无头待核 | `fd41559a92345c7ad5bf5084d568a18e6171f79e2ec4228678cb603f66e91f46` |
| `Bcore/src/main/java/black/android/webkit/WebViewFactory.java` | 原样 | 无头待核 | `35c5a884189dfe9d3e537900cac14f9b27e08850a185c1854256d9d68df00979` |
| `Bcore/src/main/java/black/android/widget/RemoteViews.java` | 原样 | 无头待核 | `e9e86ca576936ba7f2bc2b3e35ef9e4cb78d546a0084d7109188ff81cc2f15b8` |
| `Bcore/src/main/java/black/android/widget/Toast.java` | 原样 | 无头待核 | `4e3a28b2b251a47ae7d5c6e44ac2ab4f01053777239a17afda187453f62a4ebd` |
| `Bcore/src/main/java/black/com/android/internal/R.java` | 原样 | 无头待核 | `487fb853eeb0fcbdbf7f97c40f173b6adb04dfc746193f0d40224a56ffe8e606` |
| `Bcore/src/main/java/black/com/android/internal/app/IAppOpsService.java` | 原样 | 无头待核 | `d4c25575ee1d0d9c213b1429ed5db346c025cd43586641fc9825b1c951945078` |
| `Bcore/src/main/java/black/com/android/internal/app/IBatteryStats.java` | 原样 | 无头待核 | `7e86bee0cebb7581f36abab9be0816fda73aa8059a16347b22274c354bae1c74` |
| `Bcore/src/main/java/black/com/android/internal/app/ISmtOpsService.java` | 原样 | 无头待核 | `96bf0efa3b5b723d83e68fad30c76c4fcbb2489e935e835ae0b7692290b06dce` |
| `Bcore/src/main/java/black/com/android/internal/appwidget/IAppWidgetService.java` | 原样 | 无头待核 | `41ec44502fa35f25e1d3708f29c58a9b449d4bd598d5a8cf7c367e5e0cab779e` |
| `Bcore/src/main/java/black/com/android/internal/content/NativeLibraryHelper.java` | 原样 | 无头待核 | `946c16d49e1bf5138f44ae4733fa4398c46af3b0cb4aab9082d4c3c7026527ed` |
| `Bcore/src/main/java/black/com/android/internal/content/ReferrerIntent.java` | 原样 | 无头待核 | `39b492278ad7c4e60c0464af21e98461922d43635fdc255dd9d5a8326249c981` |
| `Bcore/src/main/java/black/com/android/internal/net/VpnConfig.java` | 原样 | 无头待核 | `08b751e987791e404668bcb3e0cee12bbfb27e27bb80c1ff0fc9bf3ca4c5d1e3` |
| `Bcore/src/main/java/black/com/android/internal/os/IDropBoxManagerService.java` | 原样 | 无头待核 | `0b6703ca95221ce4f2303bf845d05fc82afff448fa25522d30ea8527ca89d201` |
| `Bcore/src/main/java/black/com/android/internal/os/IVibratorService.java` | 原样 | 无头待核 | `c4c31bc41ca27fe4bb0a3909f95e5dee665c366fab1607d7fb98463d02e8c680` |
| `Bcore/src/main/java/black/com/android/internal/os/UserManager.java` | 原样 | 无头待核 | `51fb3f8c7587011553b5155e219d3d385552b117560012b32e12195be5de8698` |
| `Bcore/src/main/java/black/com/android/internal/policy/PhoneWindow.java` | 原样 | 无头待核 | `1bffffbbcf0065b9d362752475c6918da97f6707b6636356f77fe170521425c9` |
| `Bcore/src/main/java/black/com/android/internal/telecom/ITelecomService.java` | 原样 | 无头待核 | `9484dc39288041867cb70dd933fcd919cf87a61f7a253d0e5d19fa7b6971738c` |
| `Bcore/src/main/java/black/com/android/internal/telephony/IMms.java` | 原样 | 无头待核 | `f4b7e8daad08b14516fc7a2109349d3877ec3a8724d9e80331e7652fda8f78ae` |
| `Bcore/src/main/java/black/com/android/internal/telephony/IPhoneSubInfo.java` | 原样 | 无头待核 | `4dc2876d95b0aa4f268e0b0f9b97501aae63f2a2842792d9a1eaf5d9c003b8d0` |
| `Bcore/src/main/java/black/com/android/internal/telephony/ISms.java` | 原样 | 无头待核 | `70604ff6e3b8142c8ea700c99d7d5dd398b93730ca9bd83255cc78ec804e128d` |
| `Bcore/src/main/java/black/com/android/internal/telephony/ISub.java` | 原样 | 无头待核 | `3f16894a9f87a5d64dbe75f9d8df03dacc269d628266da8b223a8c6b7b28bc93` |
| `Bcore/src/main/java/black/com/android/internal/telephony/ITelephony.java` | 原样 | 无头待核 | `8db218edfa0fbd3b68d97951df2194e7cf79a2ba030d70454b4e617792be564a` |
| `Bcore/src/main/java/black/com/android/internal/telephony/ITelephonyRegistry.java` | 原样 | 无头待核 | `fd019681e0a1aa9f675368578d03de8e9ac4d2e65dd21784987153e3549f769f` |
| `Bcore/src/main/java/black/com/android/internal/telephony/PhoneConstantsMtk.java` | 原样 | 无头待核 | `ecd0c4312f684b00ce3a5fa4ab259faad8aa9275ed1b2670586198068c797585` |
| `Bcore/src/main/java/black/com/android/internal/view/IInputMethodManager.java` | 原样 | 无头待核 | `31f7cf361d4d0d41b2e6b5c456a030a2b070929247615ed0abdbf6e92ba79b4c` |
| `Bcore/src/main/java/black/com/android/internal/view/inputmethod/InputMethodManager.java` | 原样 | 无头待核 | `739717f97695faf84d7495538e13fa2eafcc2e490a9c17d2217e5109a74ef1e2` |
| `Bcore/src/main/java/black/dalvik/system/VMRuntime.java` | 原样 | 无头待核 | `e9251e8c36abf8780bec91e1f11244ec4592b03452ccf7626d1645b647215cb7` |
| `Bcore/src/main/java/black/java/io/File.java` | 原样 | 无头待核 | `c29266d9431655fefe00bdb28300f33bf18585fb4823d9b40d46b22704e366da` |
| `Bcore/src/main/java/black/java/io/FileSystem.java` | 原样 | 无头待核 | `f83c52f552e7a779ea7186fb7894dc95953f75c4aad5ad9fcd9986369b4e480b` |
| `Bcore/src/main/java/black/java/io/UnixFileSystem.java` | 原样 | 无头待核 | `d290deb4f49d4d22a43301826678959c029796ba5623f7e23995cc525461e587` |
| `Bcore/src/main/java/black/java/lang/ThreadGroup.java` | 原样 | 无头待核 | `fb38441c319f3c951ff582b472464cf42680c6be3222056c32539eb5f3c07eaf` |
| `Bcore/src/main/java/black/java/lang/ThreadGroupN.java` | 原样 | 无头待核 | `b993f63807f2125c810d7ba6ee33d41b489ec6e825cacbc616faaf7d2b656f6e` |
| `Bcore/src/main/java/black/libcore/io/ForwardingOs.java` | 原样 | 无头待核 | `3ef107ee808fc9c3f039d6e8976c2b0ac48cb9fc774b5a49ba0c90d6f0ace79a` |
| `Bcore/src/main/java/black/libcore/io/Libcore.java` | 原样 | 无头待核 | `47322b0e467a2b992628071d00894fe6630e825c97db405c8f880d10b0db520d` |
| `Bcore/src/main/java/black/libcore/io/Os.java` | 原样 | 无头待核 | `ee740122877f2bbcd8798f7836ca421ec80d95f545f504ed54772b07cae62174` |
| `Bcore/src/main/java/top/niunaijun/blackbox/BlackBoxCore.java` | 已修改 | 无头待核 | `41566905bfe2d87b0bee8d10f022d141367e7f730473e6d4210f7fc23dca0875` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/BActivityThread.java` | 已修改 | 无头待核 | `12cf3899198fc8e19cc97d9793fdf78eeb929177124769f272d4b274d67b40f5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/LauncherActivity.java` | 排除 无用资源或来历待核 | 无头待核 | `6522bd912043d6d0d949b2a513c2f4697ad887b0fcb6fa7b09239aebc2b55e6b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/configuration/AppLifecycleCallback.java` | 原样 | 无头待核 | `cb894ff449027f2c5ed9adeed2c5602a16db60a64db2fb89bb38efed847d285a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/configuration/ClientConfiguration.java` | 已修改 | 无头待核 | `77f0c02cbb0ef8428d465ab31b22acc91c98aad323799623bbab9d7a507e1029` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/dispatcher/AppJobServiceDispatcher.java` | 原样 | 无头待核 | `c57a5e408a151a8596ac321cdae2eb4e0d52300bd4eb02e24bc59846ff861a9d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/app/dispatcher/AppServiceDispatcher.java` | 原样 | 无头待核 | `4400ca1ea81ccb94b6c13ee40e1ec48d6f3dcea3dbde7a7d0d09f04e810decbf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/closecode/Entry.java` | 排除 指定包加载额外库的演示 | 无头待核 | `225df91c6d4f0ec0fcfc1b408c4ce3ff80e8ce17777fb73781983c495bd64011` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/CrashHandler.java` | 排除 不接入 Bcore guest 全局异常处理器 | 无头待核 | `90ecf8d93152f346d77b9e7622b0efe95b6bbc6ebe9cad7ad541f3e3ff4537bb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/GmsCore.java` | 原样 | 无头待核 | `fcf97dc0e5ba20caef77e5e2b1efcc4d0962423317efda9308f56afb22765205` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/IOCore.java` | 原样 | 无头待核 | `b06032e60b39ab359ded76d2e0e6d096ede0552701e03238f9b4140148f0f739` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/NativeCore.java` | 已修改 | 无头待核 | `4535b49ad9e16bfe7f11b7d65e1b7821de7abd98a345a6f9759da9b818f7f38b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/env/AppSystemEnv.java` | 原样 | 无头待核 | `2f0d75581b5743281cfed0a662414651bae044878714ad3918977a98b5538297` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/env/BEnvironment.java` | 原样 | 无头待核 | `c45715cb7f95ecb0e43021aead6f3c25f46987c6cd8fe005edf35621c6206a53` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/env/VirtualRuntime.java` | 原样 | 无头待核 | `332d0b850a90972c8271cbadea612c6e592c18c5946e3fe449e2204cc1281cd5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/BProcessManagerService.java` | 已修改 | 无头待核 | `7cfb3c53afa1281e9a75779a397abf3db1e67e4e0680dd060c9948281bc66f98` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/BlackBoxSystem.java` | 已修改 | 无头待核 | `e619e73f8f7c3a5e4983d1cc7321ae5a48757e9b9920e11301215c4c57ca654a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/DaemonService.java` | 原样 | 无头待核 | `e122ffd80b92c8ee6cca58113d5a152a0170b06fecc7f9a441ce79302ec37e71` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/ISystemService.java` | 原样 | 无头待核 | `e90deb10db1f2bb647f768d00afa0e9bdf82ccea37eb15c9c1f7c1596f004e14` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/JarConfig.java` | 已修改 | 无头待核 | `28a8f611f78db09478d932cdec77e09fb4af9e6ee213cb9f981eb77d8980c69e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/JarManager.java` | 原样 | 无头待核 | `0b7aad8b1d882fec2a388e0d6f786a16c290261f7e382b97699557a2f36e092f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/JarManagerTest.java` | 排除 无用资源或来历待核 | 无头待核 | `81d4725ff7527c217d5328645d2531333057f3624568ebc025d6b48e50a6ca24` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/ProcessRecord.java` | 原样 | 无头待核 | `b3f8b47976f784556c74ef2e3baba876fe6cb1c57bd8ac4ac0a5b32767c3b11e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/ServiceManager.java` | 原样 | 无头待核 | `e6093d9f60942c50f7b8b8de6845240ccf541129f5a32b5cf2affe9d3d4aceab` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/SystemCallProvider.java` | 已修改 | 无头待核 | `842bb3f48b21bf0b4038675e91638359bf9b971667ca18514ae699c039535b8c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/accounts/BAccount.java` | 原样 | 无头待核 | `bedb82b475e0e434e43456550e026721adaccff0648ede30c63ed27e205ce009` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/accounts/BAccountManagerService.java` | 原样 | 无头待核 | `7cd88b74ceee14b31a130a586dc4f19e4442012c0572d5ea044a758bedfd876e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/accounts/BUserAccounts.java` | 原样 | 无头待核 | `9dd1f13cc919392940886abd4fa04ba2c517ff37d6a75cf20b7f0d4b5e138f05` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/accounts/RegisteredServicesParser.java` | 原样 | 无头待核 | `457f1018fb84c81f75a7030db0b4ab1deffddf9d87d5f2585b980cb8d226401b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/accounts/TokenCache.java` | 原样 | 无头待核 | `968dfccb6fe77ad3fc620dc7e4481e838b3a73dbe1bf3f3b1f4814ccfb315c6d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/ActiveServices.java` | 原样 | 无头待核 | `b263663b08f1a07d1b2715e7a68ff64f895bf5191b51d3f2a190a84e47a8083b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/ActivityRecord.java` | 已修改 | 无头待核 | `cbcb8629f8d2590c5b444d89e7b0e3a54854c57bd741d7ad999940e0c22356fa` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/ActivityStack.java` | 已修改 | 无头待核 | `bad3643c1ec9d2c5303f270ae94f5d61d271f4dd89814565dd625a148da6b41f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/BActivityManagerService.java` | 已修改 | 无头待核 | `70c338775e4da6c83012b8105361eb55b7ec4eaa0db79840e60411e4094dc0fd` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/BJobManagerService.java` | 原样 | 无头待核 | `58409d76dd20a4e95f7566e3248fddb53398f47febd57f726ad5ee203e388e47` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/BroadcastManager.java` | 已修改 | 无头待核 | `49ae73105544fef345160659c8f6021f5b636c910ffbc5b683be5f1492fd8afe` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/PendingIntentRecord.java` | 原样 | 无头待核 | `b2b1fde19996ced5d3096c38bbcc6bad0c8537220770482394dcf2e248119101` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/TaskRecord.java` | 已修改 | 无头待核 | `9ea919cedd1dc1c3b15f2bf205a9d491f05c5669bbce3be1dd265f92aed469eb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/UserSpace.java` | 原样 | 无头待核 | `9b31c3f738c1459537b1c13dae4062856489c1d16994d736e722f81761b5d722` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/location/BLocationManagerService.java` | 原样 | 无头待核 | `3bde05eab11f235650a642432cb7770ebf7e04cb1bb8cc2dcf179b62ca4e4b99` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/location/LocationRecord.java` | 原样 | 无头待核 | `f5cf62b12a8da0490582b132334d3eb3bde6cb1cb728d8f23721ddd9db6527e4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/BNotificationManagerService.java` | 已修改 | 无头待核 | `40f4903c60401bdaad8f617ef787f31775991c5f3d21ddba2ae579a7c4017664` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/NotificationChannelManager.java` | 原样 | 无头待核 | `e936f32a3d55d0d0e6d6ca256537bb3156d7ed2d0c78d01f89ec4aa48d0fc7a6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/NotificationRecord.java` | 原样 | 无头待核 | `999e2f44eed1583c5be688862da41f0274a9b3867450355ea51387a3732bdaaf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/os/BStorageManagerService.java` | 原样 | 无头待核 | `be867a3ba14f3556d585d5d58f1fd36dc23a6d0f285af65c979fa3d82a186106` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/permission/XiaomiPermissionManager.java` | 原样 | 无头待核 | `ff6779fa5c11fd6f9fc85618fb0c2579d738d5daa315791c59d1d7b651aa31bf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackage.java` | 原样 | 无头待核 | `23c9064f147691ec577018f5d9323a194d5850d0d25b7cbc0d481c29c0bba088` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackageInstallerService.java` | 原样 | 无头待核 | `6c3b175adfd854490eef13c1116563107b753d0666924169d739b5508ed5cae0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackageManagerService.java` | 已修改 | 无头待核 | `9b3ba72be34e1d90621ce22bcf7865c05b4fbdd3a70fdf50db93a6eab071cad9` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackageSettings.java` | 原样 | 无头待核 | `bb6a7997a8d3fd3d358d397e199ab933ffdef0e1598155d033c9d853e6e18d04` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/BPackageUserState.java` | 原样 | 无头待核 | `23c869adb879df7823ca083d2161c108adef4b40f93dbc10b6d07c2de0df2829` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/ComponentResolver.java` | 原样 | 无头待核 | `ddf917722c398464aa911a7604be2dc0b4f361075b0d6f8f5c0bbacd140e73d3` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/FastImmutableArraySet.java` | 原样 | 无头待核 | `b0b88f51eead26e5e1a612acf7be8ca37585c010a4b4c446da9f74d2aa0d1aaf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/IntentResolver.java` | 原样 | 无头待核 | `a5a988ed8a095efa2a8a6322ac8cafbbdd300c43b840e0a54da9f842c0b0396d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/PackageManagerCompat.java` | 已修改 | 无头待核 | `a6cfc51058c451b3d7045854b21709918f85a4e5e644ab3e255899fc6bd73713` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/PackageMonitor.java` | 原样 | 无头待核 | `8fa3d85a7f4edd10880af5f60b354529b2a0adba4f3a01b23f8f9ca5189e8fd2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/Settings.java` | 已修改 | 无头待核 | `bdd7931bdebc775bb2663608d6270257e170a86f5201927362481f246e4013ad` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/SharedUserSetting.java` | 原样 | 无头待核 | `1cec632348dd9586cc68a8401fe6aef99675f5464d25c08582ac7082d3b1aefd` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/CopyExecutor.java` | 已修改 | 无头待核 | `b719bbcb876ab6a9fd7a592cbf705098e3528e11a90e6366a03ddf8ed46384cb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/CreatePackageExecutor.java` | 原样 | 无头待核 | `ee202311f7626dce793fb5c995cdff950cc674e874d4e5c96ee02358ed427a2b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/CreateUserExecutor.java` | 原样 | 无头待核 | `7743035e64acc5d5a1d3b19d6e77f5d0277b2423a363cff484aa900cb7555f2f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/Executor.java` | 原样 | 无头待核 | `efcb3bfc7b97025c69094e455cc8894390d34fc57ac63d0f89906e652014b7d1` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/RemoveAppExecutor.java` | 已修改 | 无头待核 | `f31c7c11030843a721ebb29d6b649c6cd27d40c8168166c9c292c8ecf367a6c1` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/pm/installer/RemoveUserExecutor.java` | 已修改 | 无头待核 | `a2e444a21efa9e3735ac8e9e140068ed52b8a914f90dd594da6a6b68f333122e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/user/BUserHandle.java` | 原样 | 无头待核 | `779c9a7689fe76b8523c81904c0ae4bd1f7a6a2d6c413a5d53cc7ce008a7b1a2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/user/BUserInfo.java` | 原样 | 无头待核 | `3667d4b9794440208a605a2ec9d2b9aea192ccc2a539a2424150afc31917478a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/user/BUserManagerService.java` | 原样 | 无头待核 | `54fe90944a23665dad41661f3b2edbf93f220d5e8726ec0a4b396a6b31ff8f55` |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/user/BUserStatus.java` | 原样 | 无头待核 | `423a89a83b15d019d8dfb50b35c4940d614204b0de54703568a55278e2639754` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/AppConfig.java` | 原样 | 无头待核 | `7f7121b4350eb31114b0dc4a7c3196e3699046db01a67108fe1b891af23d7e90` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/JobRecord.java` | 原样 | 无头待核 | `7547ae9e250fd8ca8f1a9cb750e9d7555a9be46fba03f9e464799af59170d769` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/ServiceRecord.java` | 原样 | 无头待核 | `29e5a1b4798867b408f9c11c86c182dd676b3cb784216d8441b96e036a986f4d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/UnbindRecord.java` | 原样 | 无头待核 | `0cbdfc4381070df80557da1eb77e275695fc7019131defae057af0fa44471a5a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/am/PendingResultData.java` | 原样 | 无头待核 | `4802cdf23c635578ad69fb1d497f9c9945ba43456297e4d254290dbb1b34036c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/am/ReceiverData.java` | 原样 | 无头待核 | `781df02557029c68c7e03a27e65ce423bd5a3d38a7dfaed125ff81a40279bf03` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/am/RunningAppProcessInfo.java` | 原样 | 无头待核 | `fc60fa5123ab292799ac0ab0c6e18c2ae436660a23f2e471543dec5ebe4906c8` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/am/RunningServiceInfo.java` | 原样 | 无头待核 | `fc2cfe41a85e7d0bcbd14eabe5cc9c55a4117121b51f60da0ff1741877059f27` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/location/BCell.java` | 原样 | 无头待核 | `781087187e64a9b86836f57feb0ae492cd8ad6399b0460cb19c6d423664a6f27` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/location/BLocation.java` | 原样 | 无头待核 | `ddc79afbfe339b4f78796a92d3ae56ecfe6c2170af5f19b7076c9cbb02f43682` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/location/BLocationConfig.java` | 原样 | 无头待核 | `213de2ca35cc943a48d4d792a82204cb4139598e859cb7feeb04b76554e8f55e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/pm/InstallOption.java` | 原样 | 无头待核 | `b9094dd379b2395522ed42c3960042827a734cc2dcaa733bc8a2d0e43f30d117` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/pm/InstallResult.java` | 原样 | 无头待核 | `0e70c897df5d8d09a30dea68312c404c7a22f78c77a12059cc1de64094f368b6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/entity/pm/InstalledPackage.java` | 原样 | 无头待核 | `66678a86682207e0aa6d2be22c5fbba0bffd4fc06d2c0696213b2efbacde3575` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/FakeCore.java` | 原样 | 无头待核 | `ccd44deeb8a40634ba047f4305972b94e52a403215350b44c907b909f94c867b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/AppInstrumentation.java` | 原样 | 无头待核 | `023c82454faec41bdd9e25c9d8be13a7bec8b3006db6a76d7710e142a5a5d9ce` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/BaseInstrumentationDelegate.java` | 原样 | 无头待核 | `2e1c5b398f03b917ea976bbeeb47cc5ba77c33d3c7735d5c997c485aa02f33ad` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/ContentProviderDelegate.java` | 原样 | 无头待核 | `97fc979c8f63cca4355bf8dac43315abe53206dd51fc5c96d1e2d2e6396f72ab` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/InnerReceiverDelegate.java` | 原样 | 无头待核 | `d8e858b209f86208f96ca5393bb39142bc631e76d06e015163c7d9cc5c8e63e0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/ServiceConnectionDelegate.java` | 原样 | 无头待核 | `3e8c3eb726f31b76153255f502e84764ebaf2a38af99d1b496e50cf9cfcc5ac5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BAccountManager.java` | 原样 | 无头待核 | `af5c36e39576872e2773b9b6eaf567efd9f18bcb355f981d6f34aa74700aba3d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BActivityManager.java` | 原样 | 无头待核 | `d90a733ad2a8ac7fe6262d95b03b12f804087ebb6f556772dbe05776e49c5044` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BJobManager.java` | 原样 | 无头待核 | `a962ac001d6616bf5db5f972b1bbf2b04e34c7250d4a176b75b70f1e797347d6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BLocationManager.java` | 原样 | 无头待核 | `3a45361b2247c4992f9c9570d923a79947fafad358ae7eb7f34e989bd28d3eab` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BNotificationManager.java` | 原样 | 无头待核 | `e37e8a3fc331b668e5a60d5e6c38385cd2b7d2c9af91610b851e43cff1400a33` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BPackageManager.java` | 已修改 | 无头待核 | `5020e0112dff4f707a21d3d27ce12c15b04d088074a532b91076175d67c1c44b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BResourcesManager.java` | 原样 | 无头待核 | `6fe0e8e88371854f2a18bc7ee5e3db92f9cd44b10f1ddce2df6e38fb0de28039` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BStorageManager.java` | 原样 | 无头待核 | `5ecf329e8ba2e132ac9110d1728cb1e87c3046264335096117a659151c460c9f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BUserManager.java` | 原样 | 无头待核 | `fbac4542f842f91a059cecad65657510aee4da3102706f72ffd5e39abf985b86` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/frameworks/BlackManager.java` | 已修改 | 无头待核 | `d753bf691d954ca0ccc7643872e631c1e1a7dd1e0c5f553fa7aa53ed5e2637ef` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/BinderInvocationStub.java` | 原样 | 无头待核 | `a45db63055233d4968fb2e3f4797d321beb814aedbc0403d3a5df4b57f1991da` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/ClassInvocationStub.java` | 原样 | 无头待核 | `795f0efc9ee7a39785dd0ffb6cafb47835fe514b1db1d796d3634ce8fc54c942` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/HookManager.java` | 已修改 | 无头待核 | `d89fc9b60705886b18c813931011a463498e47e08e0d665835fbf4a535567387` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/IInjectHook.java` | 原样 | 无头待核 | `ac27ff5fda3a11a7052824a8a8dd7e47ad96c46158da8f75b6b01c41a633bc94` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/MethodHook.java` | 原样 | 无头待核 | `af7fa9952154daad16567db2cf16c185eb9d12541b6033d097ed26ceba855052` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/ProxyMethod.java` | 原样 | 无头待核 | `25f28b61e701c5615ca2add595166ba4411e137244eff20826044a178f66b073` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/ProxyMethods.java` | 原样 | 无头待核 | `f598ce8df9c642f2bdb21e41ae89add5691c5e99057e4854db7fdc327d75a90a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/hook/ScanClass.java` | 原样 | 无头待核 | `6470065c0a7faddacd3126a886ff09b4eba07a226f321ef99ae3730754b6193e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/provider/FileProvider.java` | 原样 | 无头待核 | `9488e44c5305c51693cefb58911018ac9254246924a99a1d0fcdd789ef0a7608` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/provider/FileProviderHandler.java` | 原样 | 无头待核 | `8a8a0dc981ec70dd03060949f95970dbbe64f19ae17111da5d4b4714ed588a00` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ActivityManagerCommonProxy.java` | 原样 | 无头待核 | `f2775a0b1c9eda4d55556bade5e36929dad0f2633b27b9190e7e5cbbba9aa2c3` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/AndroidIdProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `1e45830ade99b0899f262589f5f96277efba02e53555ef671851259d37167fb3` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/AntiVirtualDetectProxy.java` | 原样 | 无头待核 | `85330addf8148fecd2ad662e3b12667916fe896c954509ce1ad4fdc58551802e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ApkAssetsProxy.java` | 原样 | 无头待核 | `0ad40e3f62997df184c07dcad566adf9e7f8d7dcff952b8b90b36830a6644aef` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/AudioPermissionProxy.java` | 原样 | 无头待核 | `82d6af518f2b4b1a9e3ae0e2b0969667cf156141c7cb38186a1961626aeb9e9c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/AudioRecordProxy.java` | 原样 | 无头待核 | `2a162d35e55f321dfb68bdf6588a00f1a68a537cf435c7c6b08ae79990276085` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/AuthenticationProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `ac66b6713916101f0995c68ad88c18dbd4bf8476ac061380862c8bc946c06907` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/BrowserEngineProxy.java` | 原样 | 无头待核 | `e93d13feaecda8568dd667ff050d86d77b69e3f3751f373c55e8eaf488b6f3b8` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ClassLoaderProxy.java` | 原样 | 无头待核 | `33a9fdd70651bd4579bb786ffcc6dd4758dd12970b280fa7ca9ea531df9ab099` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ContentResolverProxy.java` | 原样 | 无头待核 | `3b52ccbd2d97a795f5384884f2f9e2ff8d1251c0ba9e94dae9f698bd04c3060f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/DeviceIdProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `656628b6fddb8556ccab6ac42d724e52b5b9f72a05fce8b072b77c3090c5fdcb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/FeatureFlagUtilsProxy.java` | 原样 | 无头待核 | `1b0935cacf86626094c45ac74c271a9d57c32da21d784802447b3af9e198d3a6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/FileSystemProxy.java` | 原样 | 无头待核 | `2335ea7f8e4035222927998a456031756b6389c09fac48ca819d80323003e48b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/GmsProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `1669898109baeed82952c8c0bc7eaf10e91b9b72042107f605e032fd02155a48` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/GoogleAccountManagerProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `58ea20f7154d50fc33cf381dc1db1f18f1fd1ddac66f9e1f2c17e9f897eb1ce8` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/HCallbackProxy.java` | 原样 | 无头待核 | `e494f72e6c19ee52f6a6accaf0b14ca52c08cb711a3b20e333bd60eb75e2b8ab` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAccessibilityManagerProxy.java` | 原样 | 无头待核 | `9d4f6b6e208cc2e4c9206094d0ae9fa783feced4cc5f291a47f85a0b11d5cdda` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAccountManagerProxy.java` | 原样 | 无头待核 | `df0b480673f683f8fa7f5a6e2f90af2511918ab6a85f168bd644949fac49f69a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IActivityClientProxy.java` | 原样 | 无头待核 | `3cf3595bb161d0a1daa5dd27d978fc86942557d15ffb2b5505d40b0dd2a235f3` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IActivityManagerProxy.java` | 原样 | 无头待核 | `b81df7e5ace36864b5e006b4603a2562dc86452224699f6f8b3a46815ae553a2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IActivityTaskManagerProxy.java` | 原样 | 无头待核 | `44ed370153034f63cead4af9309997b6456b5e908b5f19285624ed959016d890` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAlarmManagerProxy.java` | 原样 | 无头待核 | `5af2196941be4a7ad27038339b1ecd491002b7449a63feb811f2e031cb7e566c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAppOpsManagerProxy.java` | 原样 | 无头待核 | `5d45f9d2a52ef75290f1031019327d1855fcab24df595f985b1d8bde454ec5e3` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAppWidgetManagerProxy.java` | 原样 | 无头待核 | `0ee46ae381821d5f8e3b6a68e64e00a06fca51080af3d40b4cf9389d1e8d42a8` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAttributionSourceProxy.java` | 原样 | 无头待核 | `4ee56c33cea129555fddf237565a5a8e4683329f7824026da7a6af7f3c070b73` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAudioServiceProxy.java` | 原样 | 无头待核 | `baddb1f389d6033750fd76de247693544228e642515d10060fcb5f2dfbed29b2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IAutofillManagerProxy.java` | 原样 | 无头待核 | `1c0d8a396db90e13b593f8dcff1cb5afc16d5e9ac8d2c1b8ea41d4d634ef5ce2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IConnectivityManagerProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `9ad1dae4ec7ccb39f91903fe5db852a84a85948c5d0e95176c7f0a48bc0a8948` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IContentProviderProxy.java` | 原样 | 无头待核 | `94554d973cb62b72e18f1a308c3618aa9bf279159cac50c6eff7c85c0d5f48c7` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IContextHubServiceProxy.java` | 原样 | 无头待核 | `f35441c4fea41bec284e28c88a7fc74b8760eb2b83ab73f30e263c6de0e71dde` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IDeviceIdentifiersPolicyProxy.java` | 原样 | 无头待核 | `e438e83b7b36a3b2eaed432b552c752373955c049317700d6e9b30fc60bf0a27` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IDevicePolicyManagerProxy.java` | 原样 | 无头待核 | `6cc45edc029ae215d83a8354866fe4da1050482c8316016aa9dbee7af588bbd6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IDisplayManagerProxy.java` | 原样 | 无头待核 | `0a152c6eef56e7739ac43db4dfcd14457865278bcfe621935a53e3a5e5ef267d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IDnsResolverProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `2de4d4a0b699e4986681060aa9e1a92d489acf54e7f4c03698f260c0df3b1665` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IFingerprintManagerProxy.java` | 原样 | 无头待核 | `976ee08e2de1323f6c24d1127e5afba84f71d8a9e96d4c5528742612e49f7f0c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IGraphicsStatsProxy.java` | 原样 | 无头待核 | `db56bf07085718083aadd3b5b3a6720b2b5b0f21a8dff53784c014cf78b9c0bc` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IInputMethodManagerProxy.java` | 原样 | 无头待核 | `5c2117f084f94a1cd889c7dd37d4ef43232e4ce91bd4620120388a0aaa6f4f8b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IJobServiceProxy.java` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `cb707f0ba47e1828a33252f2f487e4c5bb6456ffd22fbd9be2af5f995ad3831d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ILauncherAppsProxy.java` | 原样 | 无头待核 | `c73b1502c31fa2e6e2169485f37b9a01a6e4abb8a957d57b5f82018736187456` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ILocationManagerProxy.java` | 原样 | 无头待核 | `8f1b21bde760f3eecc8fba55545b3f63271277124e50df6948f60bcf141073fa` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IMediaRouterServiceProxy.java` | 原样 | 无头待核 | `9219348c1dc04a2aeade56b5c7f454f844bbb8ac0bb7595572a3b5eca52708c2` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IMediaSessionManagerProxy.java` | 原样 | 无头待核 | `89864003a516f91d5b4aa194cb9e0ffbf56d67da5ffb61483f1954dd83a149f7` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IMiuiSecurityManagerProxy.java` | 原样 | 无头待核 | `3c4cc5e37c994d3f923ac17bab7b22a3fc06a5b11007badebd73e1e742113b2d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/INetworkManagementServiceProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `55f61c5bd99d958d9d789f1450c236b5d0b169df6606ba0cb469209b65685eb6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/INotificationManagerProxy.java` | 原样 | 无头待核 | `252b4db722136380d7e9b834cd377334bce89adf64d5459926a719a79cf2bca5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPackageManagerProxy.java` | 原样 | 无头待核 | `1ee7036e810d8db9dbaa88473028a47196af0f5d46ead524eac1ea0f8d9b3c33` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPermissionManagerProxy.java` | 原样 | 无头待核 | `af46af9dda14147357ee85ac4ceda425672e999df3f44173328bee260b0f8c7f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPersistentDataBlockServiceProxy.java` | 原样 | 无头待核 | `c33585caa686959c666220fb04e423b423f943693e7a3aa3369841bcc7c2582c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPhoneSubInfoProxy.java` | 原样 | 无头待核 | `01a14646050f9d9d447a70edbceb3e9e1298c01205612c1f15f735b15572d8ba` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IPowerManagerProxy.java` | 原样 | 无头待核 | `76bffe9d61617ea71859637905cd6d5f0fd648faee797f1b90d2143b1753d3fa` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISensitiveContentProtectionManagerProxy.java` | 原样 | 无头待核 | `415c5733a163a98286c2e21a58cbc5260678190307a3d2347108d04022c0637d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISensorPrivacyManagerProxy.java` | 原样 | 无头待核 | `6347743b42e20dbaa2d01115ec175f010b2848288e4f4f4de3289441946b9888` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISettingsProviderProxy.java` | 原样 | 无头待核 | `36405e08a190f5506383b271f442665e28add0f6b245ded589c4441262b7e8f4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISettingsSystemProxy.java` | 原样 | 无头待核 | `953d9db8da0262bde35054333255d7345cd892d796276a98c06beb6239f0e41a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IShortcutManagerProxy.java` | 原样 | 无头待核 | `df6191e41d546126ba8805db46b3ba575f5952f29ffbd16d138739260cb28c47` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IStorageManagerProxy.java` | 原样 | 无头待核 | `d1b5f4c7fc132309d3c6eb3fb79ef6298a5ec8002e311c5a4021f67f976af6b9` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IStorageStatsManagerProxy.java` | 原样 | 无头待核 | `c08ad984f05e87859d3c8655d3d5337f41a9bd6c0af438f26bd399152e7d8b97` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISystemSensorManagerProxy.java` | 原样 | 无头待核 | `50e80b4b263c1263ee07eebc0c655cb0cb955ab3d06d69b4adf902be3a17c3cd` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ISystemUpdateProxy.java` | 原样 | 无头待核 | `2bc5588fd5bfe6482d6f7bb0ffdd9642fce73bacac2aea66480910d00cfe432d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ITelephonyManagerProxy.java` | 原样 | 无头待核 | `d2a0853a2e7ff9c363eb44e3946937ba690119eaf250f4059df3dcb0860681c4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ITelephonyRegistryProxy.java` | 原样 | 无头待核 | `ff4b413e9599f6f5f76f97c0c3a5f233920b8389d0cd0dba4befe4b4482021c4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IUserManagerProxy.java` | 原样 | 无头待核 | `7e5ee35b0366c9a519ff1c142dc54a923188eb8a00a81943d2d52cc110e3d53a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IVibratorServiceProxy.java` | 原样 | 无头待核 | `b42de95ae907d028d4ddeb6402bc76aa0949947c9c6a77e86b564688426a0c2f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IVpnManagerProxy.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `a9d4a1d592ab0f11117a2dd733d9cd96326ea366d956bc8655654031ccb023a6` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IWebViewUpdateServiceProxy.java` | 原样 | 无头待核 | `3566e0e59bae3da67e48625bb8209a6132ee21126165df94443ccd4d1f0ed1ba` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IWifiManagerProxy.java` | 原样 | 无头待核 | `61bf2a44a317f896dafe93cadc85ec867292edf5cf8397c11315b48009df31da` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IWifiScannerProxy.java` | 原样 | 无头待核 | `7e2111e220023e8f83bde1f689e252be419db4e2061a6b25af16ad06beb25455` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IWindowManagerProxy.java` | 原样 | 无头待核 | `3d85a74e0d17ebc4fb9019e6bbd4ed5789ba6f8d938c330dcb6b4b758c164a1c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IWindowSessionProxy.java` | 原样 | 无头待核 | `d4763935fba903793c296becce6ba074afe6f4dac5e7adf2a6a24e16cc7578b8` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IXiaomiAttributionSourceProxy.java` | 原样 | 无头待核 | `7f662a245ab6ecac79e2918b23a130d937ba430e0e832d2a72f1ed8fc09c01ce` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IXiaomiMiuiServicesProxy.java` | 原样 | 无头待核 | `07ec8c9c335b56d91b9c3ec7b1959485a87e2c22ad55ab11e068dd8a031718a7` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/IXiaomiSettingsProxy.java` | 原样 | 无头待核 | `30dbeffd55927fb5fc24509c5528297d6c678f4bd54b95b2841899fc25735ad0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/LevelDbProxy.java` | 原样 | 无头待核 | `a52b06069d404cc95bea6d739f79518e4909db35eb8e3d6c53fde1c914ed52e7` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/MediaRecorderClassProxy.java` | 原样 | 无头待核 | `71edb639681da06b0daba6c19065f600256a69b41c1b6c9dff96912bc5f1bb41` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/MediaRecorderProxy.java` | 原样 | 无头待核 | `dd7e9118dc2aabf21041266abd2365917da5275267b96ebb074866e4dad0cd35` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/NetworkPermissionCompat.java` | 排除 不接入模拟身份、认证和网络代理 | 无头待核 | `77798ba2af14ef393c9e781d8f71bb9cf4376d595214de82085a9f7f94d84050` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ReLinkerProxy.java` | 原样 | 无头待核 | `d12820e3db665024eda5218f0831f909abf8f1f331b36dc6d429ad26eec5a013` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/ResourcesManagerProxy.java` | 原样 | 无头待核 | `ad990d1dc34d6c14c777dabd524f7d89e91942b35b3aedaf1ebc99b4eec8671f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/SQLiteDatabaseProxy.java` | 原样 | 无头待核 | `ca4012d5d22d2efdb4f75893b0885740f38e7085a31d59a6b1c26774ae0737ca` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/StubHelper.java` | 原样 | 无头待核 | `557c36b5956f70c26cd13c02c90b642c431e35b4b940ca1f3da370815bcdbec4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/SystemLibraryProxy.java` | 原样 | 无头待核 | `4c48859d60f76be18d5cce304bf44ed28d78cf77d91cd7cc44fd31b59ad5f4aa` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/VpnCommonProxy.java` | 原样 | 无头待核 | `e788a5cf2c8fff8858301e079dbf4bb5f814836f10db1c6bcefb58b390f9f239` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/WebViewFactoryProxy.java` | 原样 | 无头待核 | `52f31aa40570655326c430e3e21ab78b3a74d65bb430885d65133501493ff2e5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/WebViewProxy.java` | 原样 | 无头待核 | `7af0f8398bff6d867b86fbe4420c4d8069f2658c6617a782a2ee616a01e8085e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/WorkManagerProxy.java` | 原样 | 无头待核 | `6d014273266de146cec593008caeffd20029b6ce8e9520f55beb9cf311e3102b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/base/PkgMethodProxy.java` | 原样 | 无头待核 | `cdf43c5303272c36cbdb7a99f3f363fc507b8370571d63b3fb06e9e4c10cfa5d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/base/UidMethodProxy.java` | 原样 | 无头待核 | `f51e3a4babd7dd2ce10b50231fe39d71077ed526d31bf4f553410e51bcb60b11` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/base/ValueMethodProxy.java` | 原样 | 无头待核 | `ee4b3240d651524af91f0cc2ed56c36556c69feccae06e8cef5abf9f9956c441` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/ContentServiceStub.java` | 原样 | 无头待核 | `914785435ec5c3be5c4d1a6039fe0ffa3afea47860d03730a8b31d62ff5f5aee` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/RestrictionsManagerStub.java` | 原样 | 无头待核 | `bc46906b36cba8995588d32b308cf7425694528f0fb2d985ed5cd23cd0bdcc38` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/BContentProvider.java` | 原样 | 无头待核 | `6f054e4a44a79f03cfcc60a7e845bee4f363486e8d8789dc1c2661a4bcba92dd` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/ContentProviderStub.java` | 原样 | 无头待核 | `a6479e47d792c8dd9f810b74e37315f2500e3f281336c9b1e7c23349225dfbb9` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/context/providers/SystemProviderStub.java` | 原样 | 无头待核 | `c30b87701c9b5650401790906de71002e057551415679b3d5edb993e93a8a761` |
| `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/libcore/OsStub.java` | 原样 | 无头待核 | `4ac815d5759627a803c154b4086b5f6f48f76187413ff3b65415e405d6827c3d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyActivity.java` | 已修改 | 无头待核 | `ca6f48e6c7e5a2b4d54c7fbd887c14ecc9a65bbe3152bc2a9e0822a71c34976a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyBroadcastReceiver.java` | 原样 | 无头待核 | `3ef7a2aebab1f8270ecc69862efaa7de06dbf1675705b688a900223787b77e59` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyContentProvider.java` | 已修改 | 无头待核 | `63336afa7db05657ad5ad04180b003fb18d309fd20e2017d47542f47d3fd4a1e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyJobService.java` | 原样 | 无头待核 | `1d92f88e151125e44a95789fd27f9e55e36f208fc990e794228c0c0059408a5c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyManifest.java` | 原样 | 无头待核 | `f4762fb0028270ef877229cfe14594cea5f340f883262dc1b7aaf1e65a35665a` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyPendingActivity.java` | 原样 | 无头待核 | `8a3079954b34c2e9360d94f6ac22f5dbf6a2681ae9ea797634053362f42f8c04` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyService.java` | 原样 | 无头待核 | `519103ef1d072e6449fad2dd1a89163ae03534a09477179246cadde6b0d4d4ee` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyVpnService.java` | 原样 | 无头待核 | `a2db942b34e990e0b008ce633f3928eec18f8c1809a5e9c0dd1d239aadf34952` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/TransparentProxyActivity.java` | 原样 | 无头待核 | `1e20101f25da4bcd629a3b887342c815469179bc36ab764fe969c4b17aca3abb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/record/ProxyActivityRecord.java` | 原样 | 无头待核 | `da55b02f1a5857bad61b2684a0c1528a9a8ebf5d888b3087003c0069d1c5fc21` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/record/ProxyBroadcastRecord.java` | 原样 | 无头待核 | `404ff45157d1e31233e3641c436534b8ff75246a8cbc45ba7014ae23cdcea6ff` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/record/ProxyPendingRecord.java` | 原样 | 无头待核 | `9aef06006bdaea1fd37498a475edf1e2a8fb80e493df5ac244067a496beb124b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/proxy/record/ProxyServiceRecord.java` | 原样 | 无头待核 | `451d39d6ef13abd34e8006ceaa1768f87abfd52dd92f2019a342e818e1ef1d09` |
| `Bcore/src/main/java/top/niunaijun/blackbox/util/XiaomiDeviceDetector.java` | 原样 | 无头待核 | `e373fa6e7fce29d922089e044289a7528afa709defefe8ac33cb3134837a1256` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/AbiUtils.java` | 原样 | 无头待核 | `181f5aee376c330b09c5165af21046667c8c4fc6da0aadfe2ece2a3748598f6f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/ArrayUtils.java` | 原样 | 无头待核 | `9d0f5cc6ea9702e376312608b1e3b3610b9be41f85b11a1c602b9d8ea3beea5b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/AttributionSourceUtils.java` | 原样 | 无头待核 | `a56e8e0634016f62a43461257ea04a8e43d5a6ceaa8d6a98a50e059de5fc28c0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/CloseUtils.java` | 原样 | 无头待核 | `c69d2e610e442479c817ac9bf59dea80a65ba5b7a485382c877658c09699adfe` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/ComponentUtils.java` | 原样 | 无头待核 | `417a57d2ef78decf7762ed4e618122b26102bad7b20f198689f54150dbee9fc0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/ContextWrapperHook.java` | 原样 | 无头待核 | `d913422808ea65d5c5bde4dbe6e7e878c3d31bd5ac70bd75853c23579646713e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/CrashMonitor.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `9e67b94c0e31e492a3c87eb563524f2154007902ac0181a245355708318cca9d` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/DexCrashPrevention.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `70a342341fb916f36dac7fe6119a12379d639563597326223df17890617acd81` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/DexFileRecovery.java` | 原样 | 无头待核 | `3c981c9ebe599b5128247b2f1714c6774e3c0078ba35c855e8cb18a48e6c1681` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/DrawableUtils.java` | 原样 | 无头待核 | `4ff118cb40a4c5a73c0351f4682d9e245ca1d17bcbff9fcccc4207b0e38bee05` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/FileUtils.java` | 原样 | 无头待核 | `1dd6a8ea4ba8a0b0d6b3d675c07f477ba8f98b6139454657868782fe07d011bb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/GlobalContextWrapper.java` | 原样 | 无头待核 | `4acb2b07fcdd18dbed815ac95a2084323689938008fce1ab59c4348ccb2fcc70` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/HackAppUtils.java` | 原样 | 无头待核 | `2c484de08d16b6eb0856db3378fc2b37cf0176ffd215315acd1aadc451a4e984` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/JarUtils.java` | 原样 | 无头待核 | `158615128e6f394060c35312a154f56c6e83fe51550be7ece5ad0643f6551cd4` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/LogSender.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `ceacf51fe53877f83f3f7aa2ef6c058e86229c8d2a344623be7353462f4308cf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/Md5Utils.java` | 原样 | 无头待核 | `e7e16b4ded39222825f2683d7e42b3f94d1584928056e4a229a0de28e6c335fc` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/MethodParameterUtils.java` | 原样 | 无头待核 | `3a14617d3190fd5bf5b0dd8f9b301984716c81e481fffbe90ac64d05317270d5` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/NativeCrashPrevention.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `65e08559a008b2bec38d9bf7dbda58ea580312c81845485f20e7be661b36cc67` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/NativeUtils.java` | 原样 | 无头待核 | `7ad31b04c2bffee81727dd14c56e1563a2cb145661b4650f78a971ef85ac1788` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/QQUtils.java` | 原样 | 无头待核 | `2e03bf851e8f973a9b2c87c353df8991f9f49010fc76acc56711e464e1a3e165` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/ReflectionClass.java` | 原样 | 无头待核 | `039e504c0b66bd05e4fc1c9b88d613fdaaa5965f007c96bb8bc91e5a3c07f921` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/Reflector.java` | 原样 | 无头待核 | `543bd17db22bee7a0e990ff0c5c760aa645d7faa38b80b5483ccda27673accb9` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/SafeContextWrapper.java` | 原样 | 无头待核 | `9b298ef09c9fb67e528c2705b1fdc73ed8744ee97a949a29ddcc54db2dd33410` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/ShellUtils.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `81186d0acbf8bf05892b6e28d3f494697c6c8e572a839e9d4f395e7d66e4428c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/SimpleCrashFix.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `f897669e1572340d4796869adbc32769d5a0db750ed6e8d474b92628f4a44968` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/Slog.java` | 原样 | 无头待核 | `6881eb24f018de97eb6402f352418cb50840badd22ddd32bc7ffaf352da05930` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/SocialMediaAppCrashPrevention.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `21580c797262f9540452020d59e3a87da36ed969d478b8cef4920b0deae21b24` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/StackTraceFilter.java` | 排除 不接入日志上传、全局崩溃处理和 shell | 无头待核 | `0ae0e45d9dfda4b06dd3986d476eb6fbebbe0333ce41a1e0a4419033fcd8b44c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/StoragePermissionHelper.java` | 原样 | 无头待核 | `f6008161c6e8ef88f63a6854c40874673a4d4d9351de305d11c3855217967667` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/SystemHookManager.java` | 原样 | 无头待核 | `bce82d31b6264facdd13c75f13e12c9e30807aa18de0dba1a5f2a3f49f42961f` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/TransactionThrottler.java` | 原样 | 无头待核 | `01251ce26707aa67f8ec7d0a1f41a3a8a7381d308c99effba197425a6bf2c97e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/TrieTree.java` | 原样 | 无头待核 | `a2de70c21fd26ea5ec74ce97c8d23e6205d7192a945659c46630ec12044bda9b` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/UIDSpoofingHelper.java` | 排除 不接入隐藏环境、伪装和任务代理 | 无头待核 | `edf4ffb1b5911f0c72c5bea29ebfd0948d052c3c28f48bf2354d821214e0f0c0` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/AccountManagerCompat.java` | 原样 | 无头待核 | `fdaf3d7773c6685d116287e5e3e7474bd81c7d7a8258b8c41fbd2b10476de17c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ActivityCompat.java` | 原样 | 无头待核 | `d7cceea62516baa9288f653ea982fc91b8ff67cb9985b41172e4940ad6c501b7` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ActivityManagerCompat.java` | 原样 | 无头待核 | `2567a5f485aaecdaac612d00d0e55c514d771a3372214b084767c5833750cd0c` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ApplicationThreadCompat.java` | 原样 | 无头待核 | `7a29c421307b7e7743c6238cedc709210ec6dd2713cb6e229b3e4a008d153dbf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/BuildCompat.java` | 原样 | 无头待核 | `822447031a5dd76e02fd56c7100c25670b927d48a068dd5d09c864cdfd7a8944` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/BundleCompat.java` | 原样 | 无头待核 | `4b61fd9501848d5db380d457f43425b86dd68931848d4d8a560ed0ffe7862712` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ContentProviderCompat.java` | 原样 | 无头待核 | `f900c051d73fa7719d6bac19f3346e5708fd9e275cda72adb03a28ab91f370cf` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ContextCompat.java` | 原样 | 无头待核 | `48bb63609fe19e4521a7f3dbef1fafe67f72d7ae860bf7066be26d28bce96298` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/DexFileCompat.java` | 原样 | 无头待核 | `bff604762b4e0b69b23bbd66c8050fd4aec572adac4da0fc8a51190e7203fb26` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/PackageParserCompat.java` | 原样 | 无头待核 | `16c90e9ae2e9d635f504b4f2d67769866c40571353ef5e57de71ccb4b9ad2e35` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/ParceledListSliceCompat.java` | 原样 | 无头待核 | `5415032d4cb89c0346e36a2c789f5a6c1ad0e4fceb56250bd684d68bd3f12bab` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/StartActivityCompat.java` | 原样 | 无头待核 | `779dab67567a24aa10a017adb3860a6f08aef4ae288b2608a0777f797a9f553e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/StrictModeCompat.java` | 原样 | 无头待核 | `6f926dbe4b5bee9ad6ff1d2fb82e540e8a488d38fa06884538bbda6e3e1fdcbb` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/SystemPropertiesCompat.java` | 原样 | 无头待核 | `56247b91eb738cea4d75ec8c865793e1cf090df89df79caf08b6521c3fc5225e` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/compat/TaskDescriptionCompat.java` | 原样 | 无头待核 | `c9242ddc126f01a4844c1982ebdef9add5240e591b0f6af7ba09b8ca72317d81` |
| `Bcore/src/main/java/top/niunaijun/blackbox/utils/provider/ProviderCall.java` | 原样 | 无头待核 | `4c9a8e36c944c6c6f0d598e3fba4240789999c2657f9cb2ae3b589c30c6cf555` |
| `Bcore/src/main/java/top/niunaijun/jnihook/MethodUtils.java` | 原样 | 无头待核 | `d9938ebbf8d75545f346f3403ce0a3f26e4a56c6024c3c57d764fed29d4efbc1` |
| `Bcore/src/main/java/top/niunaijun/jnihook/ReflectCore.java` | 原样 | 无头待核 | `0cfa6ae5959657e994f9cd42fa2a222f6ad341c4a7642e4925d5feb39ea42518` |
| `Bcore/src/main/java/top/niunaijun/jnihook/jni/JniHook.java` | 原样 | 无头待核 | `236e54e25d85913ce1c6f37472d3b26568e5d3bd8c0f5c72b2931ebac17c1ace` |
| `Bcore/src/main/res/drawable/ic_launcher.png` | 排除 无用资源或来历待核 | 二进制待核 | `01cec2d4d6cc59f250e4bbfa445042c3a3b9ebf9788b9f34796e85c0af874da4` |
| `Bcore/src/main/res/layout/activity_launcher.xml` | 排除 无用资源或来历待核 | 无头待核 | `7ea64c9b648fd7dfda1e5f9f96925e1f23d96e740cd5132240cd5ca94f548e28` |
| `Bcore/src/main/res/values/strings.xml` | 原样 | 无头待核 | `6e181e5d69e9150d11ca7d681bcd706305e837c5d08e3ef3b6807cb38372c9c4` |
| `Bcore/src/main/res/values/styles.xml` | 已修改 | 无头待核 | `5eec8c88a1411db0019c7fe480c2b940449ab253ba075a5f9e393a22d6a8ace8` |
| `Bcore/src/main/res/xml/filepath.xml` | 原样 | 无头待核 | `39996fc134aa167fd182248a4eeed8f84bcd63d413106b295ed161b10a9e48dc` |
| `LICENSE` | 原样 | Apache-2.0 原文 | `50e6751797c50dedd75ef1b8a0d9e42f5f8472e9fbce91f34718e9f97b0c780a` |
| `black-reflection/.gitignore` | 排除 未采用构建文件 | 无头待核 | `5c3174b74edc6f2b9e0743594b8bd3c7f31e4f4405758cc9872b3fe1de1d28b4` |
| `black-reflection/build.gradle.kts` | 排除 未采用构建文件 | 无头待核 | `d7892e1b77a06d10d4a54006ebe66fd145db51195d2c318eb2571242ee841ed8` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/BlackNullPointerException.java` | 原样 | 无头待核 | `fda6a1efd0e81d66f02c7d46a1f2fa4fc119f899c9cdff7063e7d7614688ad69` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/BlackReflection.java` | 原样 | 无头待核 | `157694741af9a3ae207f1614211680e0a97a474fcf30002675e050528673d239` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BClass.java` | 原样 | 无头待核 | `ed4be3945af8a34e4c190d77c7f44b6f09712af4bb9fb10ef8e9bcee4aab2e41` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BClassName.java` | 原样 | 无头待核 | `1de6e5ae53f02bafc94d6ddd137251c9a4f51c98e5fc4a6e914aa0be8c6288ce` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BClassNameNotProcess.java` | 原样 | 无头待核 | `8e7774bc97f50ab467feaad61606a8587beff0a41a1da40466421b1235c3ec04` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BConstructor.java` | 原样 | 无头待核 | `186aa11909439a53b1c37435557190a3b53d68fb53f934d94e4ac91fc210d2ee` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BConstructorNotProcess.java` | 原样 | 无头待核 | `79b33efddf6c3e45e9ef76903596fa2eaae568c191048d1630981e3e59f06bb8` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BField.java` | 原样 | 无头待核 | `263c205bdb528f0c719e0d76d3d5ac1f8d3d1c4114f2756b00e25831ec9cff07` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BFieldCheckNotProcess.java` | 原样 | 无头待核 | `0b16f525ef733f2189ab22e5c47419073fdf83a7f992ee66a45e0d4b0835660c` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BFieldNotProcess.java` | 原样 | 无头待核 | `40304ed57c07f201681d52013387a37c6aee30d2ea51b389205a1e4eeb090860` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BFieldSetNotProcess.java` | 原样 | 无头待核 | `ca89002679d0e52df1cd1a5d5f0f9ab42390db34bd2b52f7c21b09914b55867e` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BMethod.java` | 原样 | 无头待核 | `44927c26b03e8538cedb9cbee00d04a2ef34b3fc834707c6f68dd8e82fcd1d70` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BMethodCheckNotProcess.java` | 原样 | 无头待核 | `68b88595e15a388a9ecdb6e40660e173d37b6968d0e829f47f033507fa2504fc` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BParamClass.java` | 原样 | 无头待核 | `642b5e5840f7918b45e560c64bfe30b3bcfcd8f664476bdf79d5d96df255b2f6` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BParamClassName.java` | 原样 | 无头待核 | `d7285ebe44c5296350f85ac26492b191dff8b0a0c02a7f6fe66d5bfb483aa4d5` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BStaticField.java` | 原样 | 无头待核 | `5b1d094966c1c8d01cf9188540520bb9b2e44f8e70e696b58151bfc1f46f191d` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/annotation/BStaticMethod.java` | 原样 | 无头待核 | `2a14cf8c7ac5dc7a5e7de808ac496e4797d4eafc873105396e74a083fdc4d3e9` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/utils/ClassUtil.java` | 原样 | 无头待核 | `ef19b488e96aa67483217995517df5cf495b5a0906ba8e1bffda8f4078e0b40c` |
| `black-reflection/src/main/java/top/niunaijun/blackreflection/utils/Reflector.java` | 原样 | 无头待核 | `e0df3450ee3f75e296c1a136283496961a904885c89734765453308cf988cb49` |
| `compiler/.gitignore` | 排除 未采用构建文件 | 无头待核 | `5c3174b74edc6f2b9e0743594b8bd3c7f31e4f4405758cc9872b3fe1de1d28b4` |
| `compiler/build.gradle.kts` | 排除 未采用构建文件 | 无头待核 | `081572f3f414279d43e1ab026eb6528c5dbb36ebd384fda5c983e4a9d3b38396` |
| `compiler/src/main/java/top/niunaijun/blackreflection/BlackReflectionInfo.java` | 原样 | 无头待核 | `01d5b7d653e8467879a3d9aa922b4f20a7258813c9b834ccc9da2539e629d650` |
| `compiler/src/main/java/top/niunaijun/blackreflection/BlackReflectionInterfaceInfo.java` | 原样 | 无头待核 | `8c28485dbc18c85ac9c187000eaecb1139dd17cd4420e127bf807b4b2db3447c` |
| `compiler/src/main/java/top/niunaijun/blackreflection/BlackReflectionProcessor.java` | 已修改 | 无头待核 | `e42f6ab66b78e0e289a926deaa84d6ab5842dbd305c582ba217ec19be939c859` |
| `compiler/src/main/java/top/niunaijun/blackreflection/proxy/BlackReflectionInterfaceProxy.java` | 原样 | 无头待核 | `eb4c8acd67d11d64b0d5258ea0793e3154a0896471b22fb064161715b1b76e5f` |
| `compiler/src/main/java/top/niunaijun/blackreflection/proxy/BlackReflectionProxy.java` | 原样 | 无头待核 | `add3f19d2f64dcc3d2b67b6a56495e5cc107d1f9c90a3a2caac06a4d8a646b28` |
| `compiler/src/main/java/top/niunaijun/blackreflection/utils/ClassUtils.java` | 原样 | 无头待核 | `16e7ebce73cb79861b81c9339135acdf27a1b4a2e56c4b20517174ee799d7206` |
