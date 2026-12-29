plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.agentphone.engine"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        testInstrumentationRunner = "dev.agentphone.engine.guest.ProbeInstrumentation"
    }

    useLibrary("android.test.base")
    useLibrary("android.test.runner")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":engine-api"))
    implementation(project(":engine:bcore"))
    implementation(project(":contracts"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
}
