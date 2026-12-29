plugins { `java-library` }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(17)) }

dependencies {
    implementation("com.squareup:javapoet:1.10.0")
    implementation(project(":engine:black-reflection"))
}
