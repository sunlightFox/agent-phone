plugins {
    alias(libs.plugins.android.library)
}

// 89b5983 contains static Dobby archives, but no libblackbox.so. Do not make
// Gradle download an NDK on offline hosts. Prefer a locally installed revision.
val installedNdk = androidComponents.sdkComponents.sdkDirectory.get().asFile.resolve("ndk")
    .listFiles().orEmpty()
    .filter { it.resolve("ndk-build").isFile && it.resolve("source.properties").isFile }
    .maxByOrNull { it.name.substringBefore('.').toIntOrNull() ?: 0 }
val nativeRevision = providers.gradleProperty("bcoreNdkVersion").orNull ?: installedNdk?.name

android {
    namespace = "top.niunaijun.blackbox"
    compileSdk = 35
    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { aidl = true }
    aidlPackagedList.addAll(
        listOf(
            "android/app/IServiceConnection.aidl",
            "android/accounts/IAccountManagerResponse.aidl",
        )
    )
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (nativeRevision != null) {
        ndkVersion = nativeRevision
        externalNativeBuild {
            ndkBuild { path = file("src/main/cpp/Android.mk") }
        }
    } else if (!file("src/main/jniLibs/arm64-v8a/libblackbox.so").isFile) {
        logger.warn("Bcore: missing NDK and arm64-v8a/libblackbox.so. Guest execution unavailable.")
    }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    testImplementation(libs.junit)
    // Match the app's cached transitive artifacts for standalone library/test builds.
    constraints {
        implementation("androidx.annotation:annotation:1.8.1")
        implementation("androidx.annotation:annotation-experimental:1.4.1")
        implementation("androidx.collection:collection:1.4.4")
        implementation("androidx.concurrent:concurrent-futures:1.1.0")
        implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
        implementation("androidx.profileinstaller:profileinstaller:1.4.0")
        implementation("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    }
    implementation(project(":engine:black-reflection"))
    annotationProcessor(project(":engine:compiler"))
}
