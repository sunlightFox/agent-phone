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
        versionCode = 11
        versionName = "0.1.10"
    }

    packaging {
        jniLibs {
            // ProcessBuilder 需要安装时提取的真实文件。保留钉死的 Node PIE 与依赖库原字节。
            useLegacyPackaging = true
            keepDebugSymbols += "**/arm64-v8a/*.so"
        }
    }

    buildFeatures {
        compose = true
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
