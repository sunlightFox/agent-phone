plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.agentphone.offscreen"
    compileSdk = 35
    defaultConfig {
        minSdk = 28
        testInstrumentationRunner = "dev.agentphone.offscreen.ProbeInstrumentation"
    }
    useLibrary("android.test.base")
    useLibrary("android.test.runner")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":contracts"))
    implementation(project(":bridge"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
}
