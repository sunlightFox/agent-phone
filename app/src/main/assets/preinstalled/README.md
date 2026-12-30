# 预装包

## Chrome

按用户定版，构建时将已核验的 Chrome APK 随应用包预装。`chrome/manifest.json` 已填入 Chrome 160.0.8195.60（`versionCode` 为 `819506004`）的真实核验值，JSON 字段均为字符串。APK 放在 `app/src/arm64/assets/preinstalled/chrome/base.apk`（仅 arm64 flavor），应用包内对应 `preinstalled/chrome/base.apk`，文件不进入 Git。

需从来源页重新获取时，在仓库根目录运行 `bash scripts/fetch-chrome.sh`。脚本每次获取当前签名下载链接，先将文件下载到同目录的 `base.apk.tmp`，SHA-256 与清单相符后才写入 `base.apk`。下载内容不符时保留已有的 `base.apk`，清理临时文件并报错退出。镜像更新版本时，须重新核验版本、包名、签名和 ABI，并同步更新清单中的核验值。

首启时 catalog 检查以下项目。

- 清单 `appId` 为 `browser.chrome`，清单与 APK 的包名均为 `com.android.chrome`。
- APK 的 `versionName`、`versionCode` 与清单相符。
- 清单 ABI 与设备支持匹配（arm64 真机；x64 模拟器包不含 Chrome 预装 base.apk，如实报 ABI_MISMATCH，宿主同 ABI Chrome 可引用），APK 包含对应的原生库。
- APK 的 SHA-256 和签名证书的 SHA-256 均与清单相符。
- 清单 `licenseNote` 包含非空许可风险说明。

全部通过后直接进入 `READY` 并发布 Chrome 桌面项。校验失败时显示可重试的 `FAILED`，不发布 Chrome 桌面项。预装资产缺失时可回退到宿主 Chrome 引用，宿主仍须通过签名及设备 ABI 校验，版本可以与清单不同。

来源为 AndroidAPKs 第三方镜像。Chrome 是 Google 专有软件，随包预装和再分发存在许可风险。清单保留 `licenseNote`，记录用户定版和核验结果，正式分发前须完成许可审查或取得授权。

应用宝不随包捆绑 APK。`assets/bootstrap/downloads.json` 已填入应用宝 9.3.2 的核验配置，包名为 `com.tencent.android.qqdownloader`，下载地址使用腾讯官方 `imtt2.dd.qq.com` HTTPS CDN。来源页面是 `sj.qq.com` 的应用宝详情页，从页面 `__NEXT_DATA__` 的 `YYBAppInfo` 读取 `md_5`、`apk_size` 和 `download_url`。先用 Muse 实测 MD5 和大小与页面一致，再对同一文件计算 SHA-256，并用 `apksigner` 核对腾讯签名证书 SHA-256，最后把 URL、SHA-256、证书指纹和包名写入配置。

更新配置时须重新执行上述核验步骤，并确认 URL 仍是 `https://imtt*.dd.qq.com/...`。裸请求可能返回 EdgeOne 网络校验页，所以下载器带有浏览器 User-Agent 和应用详情页 Referer。下载结果文件头不是 `PK` 或长度小于 1024 字节时会明确失败为非安装包，删除临时文件并提示重试。

适配器接受平面字符串 JSON，键名使用 `market.qqdownloader.url`、`market.qqdownloader.sha256`、`market.qqdownloader.signingCertificateSha256`、`market.qqdownloader.packageName`。有有效配置时，宿主应用宝只有在签名证书匹配时才会被引用，否则走官方下载。配置存在但无效时报告可重试的 `FAILED` 和 `DOWNLOAD_CONFIG_INVALID`。配置缺失且宿主未安装时进入 `NEEDS_USER`，缺失配置不会再被当作可直接下载的来源。

dsh 运行时探针检查 assets/dsh/manifest.json、assets/dsh/runtime.zip 和已提取的
nativeLibraryDir 原生文件。这些资源尚未提供时会报告具体缺项，不会启动 Node/MCP 或登记 READY。
