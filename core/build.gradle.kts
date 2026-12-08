plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":provider-api"))
    // Android supplies org.json at runtime; app JVM tests already supply this artifact.
    compileOnly("org.json:json:20240303")
}
