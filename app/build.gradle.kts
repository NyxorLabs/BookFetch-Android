plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "ru.nyxor.bookfetch"
    compileSdk = 36
    defaultConfig {
        applicationId = "ru.nyxor.bookfetch"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0-alpha.2"
    }
    val signingFile = System.getenv("BOOKFETCH_SIGNING_FILE")
    if (!signingFile.isNullOrBlank()) {
        signingConfigs.create("distribution") {
            storeFile = file(signingFile)
            storePassword = requireNotNull(System.getenv("BOOKFETCH_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("BOOKFETCH_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("BOOKFETCH_KEY_PASSWORD"))
        }
        buildTypes.getByName("release") {
            signingConfig = signingConfigs.getByName("distribution")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
ksp { arg("room.schemaLocation", "${projectDir}/schemas") }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
