# 固定签名（final12 起）

## 问题
final11 及以前没有 signingConfig，用各构建环境自动生成的 Android Debug 证书，
每版证书 SHA-256 都不同（final8 98319eed…、final9 1637487b…、final10 1b2c26f6…、
final11 f89c2a69…），真机每版须卸载旧包才能装，数据保不住。

## 固定方案
- keystore：仓外持久目录 `~/workspace/agent-phone-signing/agent-phone.keystore`
  （目录 700、文件 600，不进 git、不外发；密码只在同目录 `signing.properties` 600）。
- 证书：CN=agent-phone，SHA-256 `8874f3d828b4e546d67d132ad0ca23cc5a0835676633fcacd60bcc0472de162d`，
  有效期至 2054 年。
- `app/build.gradle.kts` 默认读该目录的 signing.properties（可用环境变量
  `AGENT_PHONE_SIGNING_PROPERTIES` 指向同一份），debug/release 都用此固定签名；
  配置缺失时构建直接失败，禁止回退 debug 证书打包。
- lane 副本在同一机器构建自动共用同一 keystore；换机器必须把该目录安全迁移过去，
  重新生成 keystore 会再次造成签名变化。keystore 丢失则无法覆盖装，只能卸载重装，
  须离线备份（备份不进 git、不进聊天）。

## 安装说明
- final12 是固定签名第一版，与 final11 签名不同，**首次需卸载旧包一次**（数据会清）。
- final12 起后续每版同签名，可直接覆盖装保数据。
- 每版交付报告须带 apksigner 证书 SHA-256 并与上值核对一致。
