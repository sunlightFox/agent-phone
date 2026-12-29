# dsh 随包运行时

在仓根离线执行 python3 scripts/build-dsh-assets.py，从固定 SHA-256 的旧容器 arm64 ZIP 生成本目录下 runtime.zip 与 manifest.json，以及 app/src/main/jniLibs/arm64-v8a/ 下 Node 和 9 个原生依赖。生成后执行 python3 scripts/build-dsh-assets.py --verify，复核 ZIP、清单及 JNI 文件哈希。生成的资产由 .gitignore 排除，不提交。

源包可通过 --source-zip、DSH_RUNTIME_SOURCE_ZIP 或本机旧容器路径指定。默认钉死 SHA-256 为 a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64。

Node 和 dsh 的 MIT 原文随包保留。UNRESOLVED：Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属缺少本地原文证据，二进制再分发义务未核。详见包内 licenses/NOTICE.txt 和 licenses/AGENT-PHONE-ASSETS-NOTICE.txt，对外发版前须完成核查。
