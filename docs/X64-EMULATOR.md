# x64 模拟器变体（物理机 wqf AVD test34 冒烟）

product flavor `abi`：`arm64` 真机正式包 / `x64` 模拟器冒烟包
（versionNameSuffix `-x64emu`，同固定签名、同 versionCode）。

构建：`./gradlew :app:assembleX64Debug`（arm64 为 `assembleArm64Debug`）。

资产（均 gitignore 大文件，构建前须在位）：
- dsh：`python3 scripts/build-dsh-assets.py --abi x86_64 --out-dir app/src/x64/assets/dsh`
  借旧容器 v0.4.81 x64 闭包（钉死 SHA-256 55c7b73e…ed714），Node x86_64。
- libblackbox.so：借旧容器 v0.4.81 x64 预编译（378,856 B，SHA-256
  7470a419…45893），放 `app/src/x64/jniLibs/x86_64/`。无 x86_64 Dobby
  静态库，本地 NDK 编不了；与当前 bcore Java 层 JNI 类名一致，兼容性以
  模拟器冒烟为准。
- Chrome 预装 base.apk（arm64，293MB）不随 x64 包；bootstrap 如实报
  ABI_MISMATCH，宿主同 ABI Chrome 可走 host_reference。
- 应用宝官方下载包为 arm64，模拟器上装入如实报 ABI_MISMATCH；
  guest 链路冒烟用 x86_64/纯 Java guest 或宿主引用包验证。

冒烟口径：桌面启动、dsh 本地运行时启动（ABI 不再 MISMATCH）、
guest 打开/snapshot 尽量通；Chrome/应用宝 arm64 限制不算失败。
