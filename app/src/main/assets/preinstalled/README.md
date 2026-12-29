# 预装包暂存约定

bootstrap lane 将可信来源下载并完成校验的 Chrome APK 或 split APK 放入 `chrome/`。此目录当前仅为占位，不包含可安装包或已验证的清单数据。

每个预装包以 `PreinstalledPackageManifest` 描述，至少记录 `appId`、`packageName`、`versionName`、`versionCode`、`abi`、包内相对 `assetPath`、APK `sha256`、签名证书 `signingCertificateSha256`、可信 `sourceUrl` 和 `licenseNote`。Chrome 的包名须为 `com.android.chrome`，签名须经校验为 Google 签名，ABI 须匹配 arm64。摘要为 64 位小写十六进制。实际版本和摘要只在 bootstrap lane 下载并校验后填写，不能在占位阶段编造。

`licenseNote` 用于记录随应用分发 Chrome 的许可风险和审查状态。该字段本身不代表已取得分发许可。打包时需计入 APK/split 文件对应用包体积及下载体积的影响。

在 APK 与清单都尚未就绪的占位阶段，不得将 Chrome 标记为 `READY`，也不得通过占位桌面图标伪装成已装入。首启校验通过后可直接报告 `READY`，校验失败应保留为可重试的 `FAILED`。
