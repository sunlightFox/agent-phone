"""Inventory the pinned Git archive, optionally extracting the selected files once."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
import subprocess
import tarfile

REV = '89b59836c66f173756a4ae258cf379a957649820'
ROOT = Path(__file__).resolve().parent
MODULES = {'Bcore': 'bcore', 'black-reflection': 'black-reflection', 'compiler': 'compiler'}
EXCLUDE = {
    '未采用构建文件': {'.gitignore', 'build.gradle', 'build.gradle.kts', 'proguard-rules.pro'},
    '无用资源或来历待核': {'ic_launcher.png', 'junit.jar', 'activity_launcher.xml', 'LauncherActivity.java', 'JarManagerTest.java'},
    '指定包加载额外库的演示': {'Entry.java'},
    '不接入 Bcore guest 全局异常处理器': {'CrashHandler.java'},
    '不接入模拟身份、认证和网络代理': {
        'AuthenticationProxy.java', 'GmsProxy.java', 'GoogleAccountManagerProxy.java',
        'AndroidIdProxy.java', 'DeviceIdProxy.java', 'NetworkPermissionCompat.java',
        'IDnsResolverProxy.java', 'IVpnManagerProxy.java', 'IConnectivityManagerProxy.java',
        'INetworkManagementServiceProxy.java'},
    '不接入日志上传、全局崩溃处理和 shell': {
        'LogSender.java', 'CrashMonitor.java', 'NativeCrashPrevention.java', 'SocialMediaAppCrashPrevention.java',
        'DexCrashPrevention.java', 'SimpleCrashFix.java', 'StackTraceFilter.java', 'ShellUtils.java'},
    '不接入隐藏环境、伪装和任务代理': {
        'VMClassLoaderHook.cpp', 'VMClassLoaderHook.h', 'AntiDetection.cpp', 'VirtualSpoof.cpp',
        'UIDSpoofingHelper.java', 'IJobServiceProxy.java'},
}
parser = argparse.ArgumentParser()
parser.add_argument('source', type=Path)
parser.add_argument('--extract', action='store_true', help='only for an empty destination')
args = parser.parse_args()


def git(*argv):
    return subprocess.check_output(['git', '-C', str(args.source), *argv])


def digest(data):
    return sha256(data).hexdigest()


def header(path, data):
    if path == 'LICENSE':
        return 'Apache-2.0 原文'
    if b'\0' in data:
        return '二进制待核'
    text = data.decode('utf8', errors='replace')
    matches = re.findall(r'(?im)^.*(?:SPDX-License-Identifier:|copyright\b|licensed under|general public license|MIT License).*$', text)
    if 'The Android Open Source Project' in text and 'Licensed under the Apache License, Version 2.0' in text:
        return 'AOSP Apache-2.0 ' + re.search(r'20\d\d', text).group()
    return ' / '.join(line.strip().replace('|', '\\|') for line in matches) or '无头待核'


archive = git('archive', REV)
tree = git('rev-parse', REV + '^{tree}').decode().strip()
counts = Counter()
states = Counter()
rows = []
binary = []
with tarfile.open(fileobj=BytesIO(archive)) as tar:
    for entry in tar:
        path = Path(entry.name)
        if not entry.isfile() or (path.parts[0] not in MODULES and entry.name != 'LICENSE'):
            continue
        data = tar.extractfile(entry).read()
        label = header(entry.name, data)
        counts['AOSP Apache-2.0' if label.startswith('AOSP ') else label] += 1
        if b'SPDX-License-Identifier:' in data:
            counts['SPDX'] += 1
        reason = next((why for why, files in EXCLUDE.items() if path.name in files), None)
        if reason:
            state = '排除 ' + reason
        else:
            dest = ROOT / MODULES.get(path.parts[0], 'bcore') / (path.relative_to(path.parts[0]) if len(path.parts) > 1 else path)
            if args.extract:
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open('xb') as f:
                    f.write(data)
            state = '待引入' if not dest.is_file() else ('原样' if dest.read_bytes() == data else '已修改')
        states[state.split()[0]] += 1
        if label == '二进制待核':
            binary.append(f'| `{entry.name}` | {state} | `{digest(data)}` |')
        rows.append(f'| `{entry.name}` | {state} | {label} | `{digest(data)}` |')

report = f"""# NewBlackbox 逐文件引入审计

2026-12-29，开发测试副本。来源为 [ALEX5402/NewBlackbox](https://github.com/ALEX5402/NewBlackbox) 的本地只读副本
`~/workspace/agent-container-v02/work/NewBlackbox`。以下每行均为 **89b5983**。

- 完整提交 `{REV}`
- Git tree `{tree}`
- `git archive {REV}` 的 tar SHA-256 为 `{digest(archive)}`
- 从仓根运行 `python3 engine/audit-vendor.py ~/workspace/agent-container-v02/work/NewBlackbox` 复核原始哈希及工作副本差异。2026-12-29 复核为 {dict(states)}，本地适配差异按原始 Git blob 哈希标成“已修改”。仅首次空目录提取用 `--extract`。
- 扫描三个模块全部 Git 文件和根 LICENSE，共 {len(rows)} 项。{dict(states)}。全文匹配版权、SPDX 和许可关键字，AOSP 行保留年份。SPDX 标识 {counts['SPDX']} 项。统计为 {dict(counts)}。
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
""" + '\n'.join(binary) + """

两份 Dobby 静态归档的来源路径标明 ABI。当前归档没有任何 .so，也没有可加载的 libblackbox.so。开发机没有 NDK。模块仅在发现本机 NDK 或显式提供 bcoreNdkVersion 时配置 ndk-build，不会为离线构建主动下载 NDK。

## 逐文件清单

| 89b5983 相对路径 | 处理 | 头部及风险 | 原文件 SHA-256 |
| --- | --- | --- | --- |
""" + '\n'.join(rows) + '\n'
(ROOT / 'VENDORING-AUDIT.md').write_text(report)
print(len(rows), states, counts)
