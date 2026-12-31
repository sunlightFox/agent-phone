import java.io.FileInputStream
import java.util.Properties

// 固定签名：keystore 在仓外持久目录（~/workspace/agent-phone-signing/，600 权限，
// 不进 git、不外发）。缺失时直接失败，禁止回退到各构建环境自动生成的 debug 证书，
// 否则每版签名不同、真机无法覆盖装。可用 AGENT_PHONE_SIGNING_PROPERTIES 指向同一份配置。
val signingCandidates = listOfNotNull(
    System.getenv("AGENT_PHONE_SIGNING_PROPERTIES")?.let { File(it) },
    System.getenv("HOME")?.let { File(it, "workspace/agent-phone-signing/signing.properties") },
    File("/home/hatch/workspace/agent-phone-signing/signing.properties"),
    File(System.getProperty("user.home"), "workspace/agent-phone-signing/signing.properties")
)
val signingPropsFile = signingCandidates.firstOrNull { it.isFile } ?: signingCandidates.first()
if (!signingPropsFile.isFile) {
    throw GradleException(
        "缺少固定签名配置: $signingPropsFile 。请恢复仓外 agent-phone-signing 目录" +
            "（keystore+signing.properties），不要用 debug 证书打包，否则签名变化无法覆盖装。"
    )
}
val signingProps = Properties().apply { FileInputStream(signingPropsFile).use { load(it) } }

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.agentphone.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.agentphone"
        minSdk = 28
        targetSdk = 35
        versionCode = 20
        versionName = "0.1.19"
    }

    // ABI flavor：arm64 真机正式包（dsh/Chrome 预装/libblackbox 均 arm64）；
    // x64 模拟器冒烟包（x86_64 dsh 闭包借旧容器 v0.4.81 x64，libblackbox 借旧 x64
    // 预编译，Chrome 预装 base.apk 不随包、应用宝下载包为 arm64 均如实报 ABI_MISMATCH）。
    flavorDimensions += "abi"
    productFlavors {
        create("arm64") {
            dimension = "abi"
            ndk { abiFilters += "arm64-v8a" }
        }
        create("x64") {
            dimension = "abi"
            ndk { abiFilters += "x86_64" }
            versionNameSuffix = "-x64emu"
        }
    }

    packaging {
        jniLibs {
            // ProcessBuilder 需要安装时提取的真实文件。保留钉死的 Node PIE 与依赖库原字节。
            useLegacyPackaging = true
            keepDebugSymbols += "**/arm64-v8a/*.so"
            keepDebugSymbols += "**/x86_64/*.so"
        }
    }

    signingConfigs {
        create("fixed") {
            storeFile = File(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    buildFeatures {
        compose = true
        // Tier2 Shizuku UserService AIDL
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":desktop"))
    implementation(project(":catalog"))
    implementation(project(":engine"))
    implementation(project(":engine:bcore"))
    implementation(project(":contracts"))
    implementation(project(":dsh-runtime"))
    implementation(project(":mcp"))
    implementation(project(":bridge"))
    implementation(project(":offscreen"))
    implementation(project(":probe-collector"))
    // Tier2 Shizuku shell 权限桥（用户配对授权后启用，未授权时仅检测状态）
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)

    // 对齐 Activity 和 Compose 的传递依赖，使用离线工具链可解析的版本。
    constraints {
        implementation(libs.androidx.lifecycle.runtime.compose)
        implementation(libs.kotlinx.coroutines.android)
    }

    testImplementation(libs.junit)
}
