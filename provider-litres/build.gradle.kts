plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val authQa = providers.gradleProperty("bookfetchLitresAuthQa").orNull == "true"
val combinedSearchQa = providers.gradleProperty("bookfetchCombinedSearchQa").orNull == "true"

android {
    namespace = "ru.nyxor.bookfetch.provider.litres"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
        buildConfigField("boolean", "LITRES_AUTH_QA", authQa.toString())
        buildConfigField("boolean", "LITRES_SEARCH_QA", combinedSearchQa.toString())
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":provider-api"))
    implementation(project(":core-android"))
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
