# dsh 随包运行时

按 ABI flavor 分目录随包：`app/src/arm64/assets/dsh/`（真机）与
`app/src/x64/assets/dsh/`（x86_64 模拟器冒烟），原生库分别在
`app/src/arm64/jniLibs/arm64-v8a/`、`app/src/x64/jniLibs/x86_64/`。

在仓根离线执行：

    python3 scripts/build-dsh-assets.py --abi arm64-v8a --out-dir app/src/arm64/assets/dsh
    python3 scripts/build-dsh-assets.py --abi x86_64 --out-dir app/src/x64/assets/dsh

从固定 SHA-256 的旧容器对应 ABI ZIP 生成 runtime.zip 与 manifest.json，以及
Node 和 9 个原生依赖。生成后加 `--verify` 复核 ZIP、清单及 JNI 文件哈希。
生成的资产由 .gitignore 排除，不提交。x64 的 libblackbox.so 借旧容器
v0.4.81 x64 预编译（无 x86_64 Dobby 静态库无法本地编），同目录随包。

源包可通过 --source-zip、DSH_RUNTIME_SOURCE_ZIP 或本机旧容器路径指定。
钉死 SHA-256：arm64 a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64；
x86_64 55c7b73e9f0565b2646f48eb2abe7a576298795338aef5a4d3741ae25baed714。

Node 和 dsh 的 MIT 原文随包保留。UNRESOLVED：Termux 打包体系与各包 Android 补丁（尤其 Node/ICU）许可归属缺少本地原文证据，二进制再分发义务未核。详见包内 licenses/NOTICE.txt 和 licenses/AGENT-PHONE-ASSETS-NOTICE.txt，对外发版前须完成核查。
