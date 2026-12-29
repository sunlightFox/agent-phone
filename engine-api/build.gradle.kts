plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":contracts"))
    testImplementation(libs.junit)
}
