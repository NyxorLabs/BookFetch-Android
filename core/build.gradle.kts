plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":provider-api"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    // Android supplies org.json at runtime; app JVM tests already supply this artifact.
    compileOnly("org.json:json:20240303")
}
