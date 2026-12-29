# 预装包暂存约定

catalog 读取 `chrome/manifest.json`，字段对应 `PreinstalledPackageManifest`：`appId`、`packageName`、`versionName`、`versionCode`、`abi`、`assetPath`、`sha256`、`signingCertificateSha256`、`sourceUrl`、`licenseNote`。JSON 字段均为字符串。APK 资产必须能通过 `assetPath` 打开，摘要与 APK 包名、APK 签名、arm64 ABI 和非空许可风险说明均需匹配后才会 READY。

当前目录只有 `.gitkeep`，没有清单或 APK。Chrome 宿主引用也需要该清单提供可比对的签名身份。缺少清单/资产或任一校验不符时显示可重试失败，不会发布占位图标。不得填写未经核实的哈希、版本或 URL，也不得把 Chrome APK 放入应用包，除非分发授权与许可审查完成。

应用宝官方下载配置可放在 `assets/bootstrap/downloads.json`，当前仓库未提供该配置。适配器接受平面字符串 JSON，键名使用 `market.qqdownloader.url`、`market.qqdownloader.sha256`、`market.qqdownloader.signingCertificateSha256`、`market.qqdownloader.packageName`，URL 必须为官方 HTTPS 来源，哈希和签名须经独立可信材料核实。没有配置且宿主未安装时显示 NEEDS_USER。

dsh 运行时探针当前检查 `assets/dsh/manifest.json` 与 `assets/dsh/runtime/`。这些资源尚未提供时会显示「dsh 本地运行时资源未随包提供」，不会启动 Node/MCP 或登记 READY。
