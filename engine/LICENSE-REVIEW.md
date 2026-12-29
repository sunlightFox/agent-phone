# S2 依赖与 NewBlackbox 许可审查记录

本记录区分开发测试引入与发行许可结论。lane A 克隆副本开发测试已获授权，engine5 因而已经 vendor 固定提交源码并接入 Bcore API。上游发行许可、完整来源链和第三方闭包仍未审完，本记录不将 Apache-2.0 根文件外推到所有文件。

逐文件扫描与固定提交哈希见 [VENDORING-AUDIT.md](VENDORING-AUDIT.md)。提交和本仓接入状态见 [NEWBLACKBOX-AUDIT.md](NEWBLACKBOX-AUDIT.md)。

## 本仓依赖

| 声明 | 版本 | SPDX 初审 | 用途 |
| --- | --- | --- | --- |
| Android Gradle Plugin | 8.7.2 | Apache-2.0 | Android 构建插件 |
| Kotlin 插件与标准库 | 2.1.20 | Apache-2.0 | Android 与 JVM 工具链 |
| Compose BOM | 2025.03.00 | Apache-2.0 | 既有 app 依赖约束 |
| androidx.activity:activity-compose | 1.10.1 | Apache-2.0 | app Activity 与 Compose |
| androidx.compose.material3:material3 | 1.3.1 | Apache-2.0 | app UI |
| androidx.lifecycle:lifecycle-runtime-compose | 2.8.7 | Apache-2.0 | app 生命周期集成 |
| kotlinx-coroutines-android | 1.10.1 | Apache-2.0 | app 协程 |
| junit | 4.13.2 | EPL-1.0 OR GPL-2.0 WITH Classpath-exception-2.0 | JVM 单测 |
| androidx.core:core | 1.13.1 | Apache-2.0 | 新 Bcore 模块运行依赖 |
| com.squareup:javapoet | 1.10.0 | Apache-2.0 | compiler 注解处理器 |

版本目录本轮只沿用已有声明，没有修改。本机 Gradle module cache 中有 AndroidX Core 及 JavaPoet POM 和产物。本次编译没有下载新依赖。构建缓存不是发行 NOTICE 或传递许可证闭包。

## NewBlackbox 固定提交 89b5983

根 LICENSE 是 Apache-2.0，README 声明 Copyright 2022 BlackBox。固定提交没有根 NOTICE。逐文件扫描得到 643 项，38 项排除，33 项与源 blob 不同，572 项原样。11 项有 AOSP Apache-2.0 文件头，0 项有 SPDX 标识，626 项没有独立许可头。每个纳入与排除路径和 SHA-256 记录在逐文件审计中。

| 对象 | 本轮状态 | 未闭环点 |
| --- | --- | --- |
| Bcore、BlackReflection、compiler | 已 vendor 并按 Java 17 接入 | 多数无头文件的贡献历史、谱系与授权需要逐项确认 |
| Dobby | arm64-v8a 与 armeabi-v7a .a 均引入，模块只选 arm64-v8a | 静态库源映射、版本、修改、再分发和适用 NOTICE |
| xDL | 引入源码，上游 MIT 初审 | 实际版本、版权原文、LZMA 相关谱系与 MIT 许可随包方式 |
| FreeReflection 3.2.2 | 未引入，原备用分支已移除 | 本轮无其发行依赖 |
| Material 1.3.0 / AppCompat 1.2.0 | 未引入 | 旧 launcher 依赖已移除 |
| toml4j 0.7.2 | 未引入 | 未发现需要保留的配置依赖 |
| AutoService 1.1.1 | 未引入 | processor 使用标准 service descriptor |
| empty.jar | 保留固定提交资源 | 源码、生成工具和可重建性待核 |
| VirtualApp / VirtualAPK 相关文件 | 随三模块部分引入 | README Credits 和无头文件指向谱系风险，逐文件授权链未闭环 |

许可审查需要针对实际引入文件、历史、第三方代码和静态归档进行，不可从 fork 根许可证推定。Dobby 上游 Apache-2.0 与 xDL 上游 MIT 仅为初步识别。还需确定适用的许可、版权、NOTICE、修改声明、源码对应和交付方式。

## 构建与安全边界

当前 AndroidX Core 与 JavaPoet 使用缓存版本。FreeReflection、Material、AppCompat、toml4j 和 AutoService 未加入依赖图。Bcore 没有可用 NDK 构建的 JNI 共享库，也没有既存 libblackbox.so。Dobby 静态库不能当作 JNI 共享库。empty.jar 来源与可重建性未核。

上游 targetSdk 28 与本仓 app targetSdk 35 不同。library merge 使用最终 app targetSdk。JNI 隐藏 API 兼容调用已接入，但版本行为没有设备证据。无 adb、模拟器、wqf 或真机记录。

本地 SDK / Kotlin / D8 验证和 JVM 48 项测试通过。Gradle daemon socket 被沙箱拒绝，外部重跑审批也被自动审批器拒绝。没有 Gradle APK assemble 证据，详见 ENGINE5-REPORT.md。

## 发行前需要完成

1. 固定无头文件、平台桩、BlackReflection、VirtualApp / VirtualAPK 相关文件的上游出处与贡献历史，确认每项适用许可或获取书面许可。
2. 获取并核对 Dobby 与 xDL 对应版本、原许可、版权、NOTICE、静态库构建源码、ABI 和哈希。
3. 核对 empty.jar 的生成输入与可重建结果，并确认随包义务。
4. 解析发布变体的插件、AndroidX、Kotlin、native 和测试运行时传递依赖，生成可随发行交付的许可与 NOTICE 材料。
5. 在目标 Android 版本和 ABI 实测 engine 运行、network 行为、guest Activity / service、显示与控件树后再评估产品能力声明。
