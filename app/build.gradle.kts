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
        versionCode = 1
        versionName = "0.1.0"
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
    implementation(project(":contracts"))
    implementation(project(":dsh-runtime"))
    implementation(project(":mcp"))
    implementation(project(":bridge"))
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
