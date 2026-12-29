plugins { alias(libs.plugins.kotlin.jvm) }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":contracts"))
    implementation(project(":bridge"))
    testImplementation(libs.junit)
}
