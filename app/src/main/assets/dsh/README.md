# dsh 随包运行时

在仓根执行 `python3 scripts/build-dsh-assets.py`，将旧容器的 arm64 闭包组装为
本目录下的 `runtime.zip` 和 `manifest.json`。构建 APK 前用
`python3 scripts/build-dsh-assets.py --verify` 复核。两份产物均不进 Git。
任一文件缺失时首启报告 `RUNTIME_MISSING`。

脚本按 `--source-zip`、`DSH_RUNTIME_SOURCE_ZIP`、本机旧容器路径
`~/workspace/agent-container-v02/work/src-v107/app/src/arm64/assets/dsh-runtime.zip`
查找本地源包，默认钉死 SHA-256
`a599544240b7354c7d9e3bdb957b3da064666a22758c3e1fb7863bace3554e64`。

Node 和 dsh 的 MIT 原文随包保留。**UNRESOLVED** — Termux 打包体系与各包
Android 补丁（尤其 Node/ICU）许可归属缺少本地原文证据，二进制再分发义务未核。
详见包内 `licenses/NOTICE.txt` 和 `licenses/AGENT-PHONE-ASSETS-NOTICE.txt`，
对外发版前须完成核查。
