# S2 依赖许可审查记录

范围为仓内 `gradle/libs.versions.toml` 声明的版本与候选内核。版本来自当前基线的本仓目录。下表 SPDX 按上游通行许可列为初审值，未在本机核许可证和 NOTICE 原文，也未获取仓外候选材料。NewBlackbox 固定提交 89b5983 的逐文件许可和依赖门禁见 [NEWBLACKBOX-AUDIT.md](NEWBLACKBOX-AUDIT.md)。该候选尚未放行，本仓未 vendoring 上游代码或二进制。

| 声明 | 版本 | SPDX 初审 | 用途 | 再分发义务 |
| --- | --- | --- | --- | --- |
| Android Gradle Plugin，application / library | 8.7.2 | Apache-2.0 | Android 模块构建插件，engine 使用 library | 转发插件或其受覆盖部分时保留许可、归属与适用 NOTICE，标明修改 |
| Kotlin，Android / JVM / Compose 插件 | 2.1.20 | Apache-2.0 | Kotlin 工具链和 Compose 编译插件，engine 使用 Android，engine-api 使用 JVM | 再分发受覆盖产物时附许可、保留归属与适用 NOTICE，标明修改。由最终构建确认标准库等运行时闭包 |
| Compose BOM | 2025.03.00 | Apache-2.0 | 既有 Compose 依赖的版本约束 | 分发 BOM 受覆盖材料时保留许可、归属及适用 NOTICE。被解析的各组件按自身许可审查 |
| androidx.activity:activity-compose | 1.10.1 | Apache-2.0 | 既有 Activity 与 Compose 集成 | 随应用分发时附许可、保留归属与适用 NOTICE，标明修改 |
| androidx.compose.material3:material3 | 1.3.1 | Apache-2.0 | 既有 Material3 UI 组件 | 随应用分发时附许可、保留归属与适用 NOTICE，标明修改 |
| androidx.lifecycle:lifecycle-runtime-compose | 2.8.7 | Apache-2.0 | 既有 Compose 生命周期绑定 | 随应用分发时附许可、保留归属与适用 NOTICE，标明修改 |
| org.jetbrains.kotlinx:kotlinx-coroutines-android | 1.10.1 | Apache-2.0 | 既有 Android 协程调度 | 随应用分发时附许可、保留归属与适用 NOTICE，标明修改 |
| junit:junit | 4.13.2 | EPL-1.0 OR GPL-2.0 WITH Classpath-exception-2.0 | JVM 单测，两个新模块仅在 test 配置引用 | 分发受覆盖源码时保留许可和通知。分发受覆盖二进制时保留归属，满足对象代码条款并说明如何合理获取对应源码。核对测试产物的传递依赖 |

## 候选内核与其他应用

| 对象 | 当前状态 | 引入前需要的证据 |
| --- | --- | --- |
| ALEX5402/NewBlackbox，89b5983 | 固定候选；README 声称 Apache-2.0 且根 LICENSE 为 Apache-2.0 文本。逐文件许可、NOTICE 义务、完整源码来源链和再分发义务未闭环，禁止 vendoring | 按 [NEWBLACKBOX-AUDIT.md](NEWBLACKBOX-AUDIT.md) 固定完整提交与哈希，逐文件核对根许可、NOTICE、谱系来源、依赖许可、产物重建和再分发义务 |
| BlackReflection、FreeReflection | README 提及；实际依赖、许可证和使用范围未核 | 从固定提交确定实际来源和版本，再逐项核原文许可、NOTICE、修改和分发方式 |
| Dobby、xDL | 上游许可证分别为 Apache-2.0、MIT；固定提交内的版本、副本、修改和 NOTICE 未核 | 核对固定提交依赖图、源码/二进制原文、哈希、修改及再分发材料 |
| VirtualApp / VirtualAPK 谱系 | README Credits 提及；谱系有 GPL-3.0 历史与商业授权主张，具体继承文件和权利链未核 | 追踪每个实际纳入文件的来源、历史、许可和授权；不从 fork 根 LICENSE 推定 |
| 预编译库及其他随包文件 | 尚无候选产物，无许可证或重建证据 | 记录每个 ABI 产物的源码到产物对应关系、可复现构建、哈希以及全部许可与归属材料 |
| Chrome、应用宝 | 由来源流程评估宿主引用或官方允许的取得方式 | 不随容器包分发。首次获取、用户授权、官方签名与渠道条款另行验证 |

在 NOTICE、反射库、Dobby、xDL、VirtualApp 谱系文件和预编译物等依赖逐项核完前，禁止把候选上游源码或二进制 vendoring 到本仓。当前反射桥只是未执行上游代码的失败关闭接口骨架。详细提交、状态、前置门禁及退出条件见 [NEWBLACKBOX-AUDIT.md](NEWBLACKBOX-AUDIT.md)。

## 未闭环项

1. 逐版本核对版本目录依赖的上游 LICENSE、NOTICE、归属与第三方声明。
2. 在固定构建上解析实际插件、测试和运行时传递依赖；核对最终发布包的许可证清单、NOTICE、源码义务及随包材料。
3. 对 ALEX5402/NewBlackbox 89b5983 固定完整来源后逐文件审查上游和修改，完成 BlackReflection、FreeReflection、Dobby、xDL、VirtualApp 谱系及每个预编译物审查，记录可重建来源和再分发决定。
4. 核对 Chrome、应用宝的官方取得渠道与条款，验证发布包和嵌套资源中没有第三方 APK。
