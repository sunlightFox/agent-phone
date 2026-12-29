# 预装包

## Chrome

按用户定版，构建时将已核验的 Chrome APK 随应用包预装。`chrome/manifest.json` 已填入 Chrome 160.0.8195.60（`versionCode` 为 `819506004`）的真实核验值，JSON 字段均为字符串。APK 放在 `app/src/main/assets/preinstalled/chrome/base.apk`，应用包内对应 `preinstalled/chrome/base.apk`，文件不进入 Git。

需从来源页重新获取时，在仓库根目录运行 `bash scripts/fetch-chrome.sh`。脚本每次获取当前签名下载链接，先将文件下载到同目录的 `base.apk.tmp`，SHA-256 与清单相符后才写入 `base.apk`。下载内容不符时保留已有的 `base.apk`，清理临时文件并报错退出。镜像更新版本时，须重新核验版本、包名、签名和 ABI，并同步更新清单中的核验值。

首启时 catalog 检查以下项目。

- 清单 `appId` 为 `browser.chrome`，清单与 APK 的包名均为 `com.android.chrome`。
- APK 的 `versionName`、`versionCode` 与清单相符。
- 清单与设备均支持 `arm64-v8a`，APK 包含对应的原生库。
- APK 的 SHA-256 和签名证书的 SHA-256 均与清单相符。
- 清单 `licenseNote` 包含非空许可风险说明。

全部通过后直接进入 `READY` 并发布 Chrome 桌面项。校验失败时显示可重试的 `FAILED`，不发布 Chrome 桌面项。预装资产缺失时可回退到宿主 Chrome 引用，宿主仍须通过签名及 `arm64-v8a` 校验，版本可以与清单不同。

来源为 AndroidAPKs 第三方镜像。Chrome 是 Google 专有软件，随包预装和再分发存在许可风险。清单保留 `licenseNote`，记录用户定版和核验结果，正式分发前须完成许可审查或取得授权。

应用宝官方下载配置可放在 `assets/bootstrap/downloads.json`，当前仓库未提供该配置。适配器接受平面字符串 JSON，键名使用 `market.qqdownloader.url`、`market.qqdownloader.sha256`、`market.qqdownloader.signingCertificateSha256`、`market.qqdownloader.packageName`，URL 必须为官方 HTTPS 来源，哈希和签名须经独立可信材料核实。没有配置且宿主未安装时显示 NEEDS_USER。

dsh 运行时探针当前检查 `assets/dsh/manifest.json` 与 `assets/dsh/runtime/`。这些资源尚未提供时会显示「dsh 本地运行时资源未随包提供」，不会启动 Node/MCP 或登记 READY。
