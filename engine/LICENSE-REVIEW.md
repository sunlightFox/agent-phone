# S2 依赖许可审查记录

范围为仓内 `gradle/libs.versions.toml` 声明的全部版本与候选内核。版本来自当前基线的本仓目录。下表 SPDX 按上游通行许可列为初审值，未在本机核许可证和 NOTICE 原文，也未获取仓外候选材料。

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
| NewBlackbox/Bcore 类候选 | 未选定具体仓库和提交，许可证未核，SPDX 待定 | 固定来源与提交，核对根许可、各文件许可证、NOTICE、修改清单、再分发及源码义务 |
| 反射库、Dobby、xdl | 尚无候选依赖图，许可证和使用范围未核 | 逐项记录对应源码和版本、SPDX、许可与 NOTICE 文本、修改和分发方式。另核对公开 SDK 边界 |
| 预编译库及其他随包文件 | 尚无候选产物，无许可证或重建证据 | 记录每个 ABI 产物的源码到产物对应关系、可复现构建、哈希以及全部许可与归属材料 |
| Chrome、应用宝 | 由来源流程评估宿主引用或官方允许的取得方式 | 不随容器包分发。首次获取、用户授权、官方签名与渠道条款另行验证 |

在 NOTICE、反射库、Dobby、xdl、预编译库等依赖逐项核完前，禁止把候选上游源码或二进制 vendoring 到本仓。本次两个模块只接入仓内模块、公开 Android/JVM API 与既有 JUnit 测试依赖。

## 未闭环项

1. 逐版本核对版本目录依赖的上游 LICENSE、NOTICE、归属与第三方声明。
2. 在固定构建上解析实际插件、测试和运行时传递依赖；核对最终发布包的许可证清单、NOTICE、源码义务及随包材料。
3. 选定候选 URL 与提交后逐文件审查上游和修改，完成反射库、Dobby、xdl 及每个预编译产物审查，记录可重建来源及再分发决定。
4. 核对 Chrome、应用宝的官方取得渠道与条款，验证发布包和嵌套资源中没有第三方 APK。
